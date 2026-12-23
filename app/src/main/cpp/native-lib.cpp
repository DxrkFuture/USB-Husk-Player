#include <jni.h>
#include <memory>
#include <vector>
#include <string>
#include <map>
#include <android/log.h>
#include <sys/stat.h>
#include <fstream>
#include <cstring>
#include <algorithm>
#include "AudioDecoder.h"
#include "AudioOutput.h"
#include "AudioFilter.h"
#include "AudioMetadata.h"
#include "StreamBridgeJni.h"
#include "config.h"

#ifdef USE_LIBUSB
#include <libusb.h>
#endif

#define LOG_TAG "NativeAudio"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)

// ─────────────────────────────────────────────────────────────────────────────
// g_native_mutex — сериализует nativeInit / nativeStop / nativeCleanup.
//
// ПРИЧИНА КРАША (SIGSEGV fault addr 0x8, libusb_submit_transfer+756):
//   Два потока одновременно вызывали nativeInit:
//     - HuskAudioThread: start() → libusb_submit_transfer(transfers_[i])
//     - DefaultDispatch: nativeInit → setup_transfers → free_transfers()
//                         → libusb_free_transfer(transfers_[i]) ← USE-AFTER-FREE
//   fault addr 0x8 = offset поля `flags` в struct libusb_transfer,
//   либо libusb_device_handle->field при dev_handle=NULL.
//
//   DefaultDispatch появлялся когда PlayerController или другой coroutine
//   вызывал nativePlayer.initialize() без playbackMutex — bypass Kotlin-мьютекса.
//
// ИСПРАВЛЕНИЕ: std::mutex сериализует все критические секции на C++-уровне
//   независимо от того, с какого Kotlin-потока они вызваны.
// ─────────────────────────────────────────────────────────────────────────────
#include <mutex>
static std::mutex g_native_mutex;

// ─────────────────────────────────────────────────────────────────────────────
// FIX #7: Кэшированные JNI глобальные ссылки.
// FindClass() + GetMethodID() — дорогие операции. При сканировании 1000+ треков
// вызываются тысячи раз, что исчерпывает JNI local reference table (лимит 512).
// Кэшируем в JNI_OnLoad() один раз и используем во всех nativeGet* функциях.
// ─────────────────────────────────────────────────────────────────────────────
static jclass     g_Integer_class   = nullptr;
static jmethodID  g_Integer_init    = nullptr;
static jclass     g_Long_class      = nullptr;
static jmethodID  g_Long_init       = nullptr;
static jclass     g_HashMap_class   = nullptr;
static jmethodID  g_HashMap_init    = nullptr;
static jmethodID  g_HashMap_put     = nullptr;

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }

    // FFmpeg по умолчанию печатает в logcat очень много служебного шума.
    av_log_set_level(AV_LOG_ERROR);

// Создаём глобальные ссылки — они живут всё время жизни .so
    auto findAndRef = [&](const char* cls) -> jclass {
        jclass local = env->FindClass(cls);
        if (!local) return nullptr;
        jclass global = static_cast<jclass>(env->NewGlobalRef(local));
        env->DeleteLocalRef(local);
        return global;
    };

    // При любой ошибке освобождаем уже созданные глобальные ссылки,
    // иначе они утекают до выгрузки библиотеки.
    auto cleanupAndFail = [&]() -> jint {
        if (g_Integer_class) { env->DeleteGlobalRef(g_Integer_class); g_Integer_class = nullptr; }
        if (g_Long_class)    { env->DeleteGlobalRef(g_Long_class);    g_Long_class    = nullptr; }
        if (g_HashMap_class) { env->DeleteGlobalRef(g_HashMap_class); g_HashMap_class = nullptr; }
        g_Integer_init = nullptr;
        g_Long_init    = nullptr;
        g_HashMap_init = nullptr;
        g_HashMap_put  = nullptr;
        LOGE("JNI_OnLoad: failed to cache JNI refs");
        return JNI_ERR;
    };

    g_Integer_class = findAndRef("java/lang/Integer");
    g_Long_class    = findAndRef("java/lang/Long");
    g_HashMap_class = findAndRef("java/util/HashMap");

    if (!g_Integer_class || !g_Long_class || !g_HashMap_class) {
        return cleanupAndFail();
    }

    g_Integer_init = env->GetMethodID(g_Integer_class, "<init>", "(I)V");
    g_Long_init    = env->GetMethodID(g_Long_class,    "<init>", "(J)V");
    g_HashMap_init = env->GetMethodID(g_HashMap_class, "<init>", "()V");
    g_HashMap_put  = env->GetMethodID(g_HashMap_class, "put",
                                      "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");

    if (!g_Integer_init || !g_Long_init || !g_HashMap_init || !g_HashMap_put) {
        return cleanupAndFail();
    }

    stream_jni_init(vm, env);

    LOGI("JNI_OnLoad: global refs cached OK");
    return JNI_VERSION_1_6;
}

// ─────────────────────────────────────────────────────────────────────────────
// Глобальные объекты
//
// FIX: unique_ptr → shared_ptr. nativeDecodeAndPlay() runs on the decode/playback
// thread and is NOT (and, to avoid deadlocking nativeStop(), should not be) held
// under g_native_mutex for its full duration — it does a blocking write. But
// nativeInit()/nativeCleanup() DO run under g_native_mutex and reset these globals.
// Without shared_ptr, a decode call already dereferencing g_decoder/g_output when
// nativeInit()/nativeCleanup() resets them races straight into a use-after-free.
// With shared_ptr, nativeDecodeAndPlay grabs a local copy under a brief lock (just
// long enough to bump refcounts) and that local copy keeps the object alive for the
// rest of the call, even if the global is reset out from under it in the meantime.
// ─────────────────────────────────────────────────────────────────────────────
std::shared_ptr<AudioDecoder> g_decoder;
std::shared_ptr<AudioOutput>  g_output;
std::shared_ptr<AudioFilter>  g_filter;

// USB-устройства, открытые через nativeOpenUsbDevice. Ключ — handle из Java.
// shared_ptr (а не unique_ptr): nativeWriteUsbAudio/nativeSetUsbVolume берут
// локальную копию под мьютексом и работают с ней без блокировки, пока
// nativeCloseUsbDevice может параллельно удалить запись из map.
std::map<jlong, std::shared_ptr<AudioOutput>> usbOutputs;
static std::mutex g_usb_outputs_mutex;
jlong nextUsbHandle = 1;
std::atomic<bool> g_stop_requested{false};

static std::shared_ptr<AudioOutput> find_usb_output(jlong handle) {
    std::lock_guard<std::mutex> ul(g_usb_outputs_mutex);
    auto it = usbOutputs.find(handle);
    return (it != usbOutputs.end()) ? it->second : nullptr;
}

std::string g_currentFilePath;

static std::mutex    g_decoder_op_mutex;
std::atomic<bool>    g_seek_requested{false};
std::atomic<int64_t> g_seek_position_ms{0};

std::atomic<int> g_pending_volume{100};
std::atomic<int> g_buffer_ms{0};

static std::mutex g_dsp_mutex;
static DspConfig      g_dsp_config;
static DspChainConfig g_dsp_chain;
static std::map<int64_t, std::pair<std::string, std::vector<EqBandConfig>>> g_eq_node_bands;

static void apply_dsp_to_active_filter() {
    DspConfig cfgCopy;
    DspChainConfig chainCopy;
    {
        std::lock_guard<std::mutex> dl(g_dsp_mutex);
        cfgCopy   = g_dsp_config;
        chainCopy = g_dsp_chain;
    }
    cfgCopy.volumePercent = g_pending_volume.load(std::memory_order_relaxed);

    std::shared_ptr<AudioFilter> filter;
    {
        std::lock_guard<std::mutex> nl(g_native_mutex);
        filter = g_filter;
    }
    if (filter) {
        filter->setDspConfig(cfgCopy);
        filter->setDspChain(chainCopy);
    }
}

// FIX #2: флаг конвертации S32→S24_3LE.
// SWR не поддерживает AV_SAMPLE_FMT_S24_3LE нативно.
// Когда DAC хочет S24_3LE, SWR выдаёт S32, фильтр обрабатывает как S32,
// а затем мы конвертируем S32→S24_3LE вручную перед записью в ring_buf.
static std::atomic<bool> g_need_s24_3le_pack{false};

// Live pipeline snapshot — updated in nativeInit, read by nativeGetPipelineInfo.
// Защищено отдельным мьютексом: nativeGetPipelineInfo читает снимок, не удерживая
// g_native_mutex (иначе он бы блокировал остановку/инициализацию плеера).
static std::mutex g_pipe_mutex;
static int  g_pipe_file_rate     = 0;
static int  g_pipe_file_bits     = 0;
static int  g_pipe_file_channels = 0;
static int  g_pipe_dac_rate      = 0;
static int  g_pipe_dac_bits      = 0;
static int  g_pipe_dac_channels  = 0;
static bool g_pipe_swr_active    = false;
static int64_t g_pipe_duration_ms = 0;
static bool g_pipe_is_live       = false;
static char g_pipe_file_fmt[32]  = {};
static char g_pipe_dac_fmt[64]   = {};
static char g_pipe_dac_name[96]  = {};

static void update_pipe_dac_snapshot(const UsbAudioFormat* actualFmt,
                                     AVSampleFormat dacFmt, int dacCh, bool swrActive) {
    if (!actualFmt) return;
    std::lock_guard<std::mutex> pl(g_pipe_mutex);
    g_pipe_dac_rate = actualFmt->sample_rate;
    g_pipe_dac_bits = actualFmt->bit_depth;
    g_pipe_dac_channels = dacCh;
    g_pipe_swr_active = swrActive;
    const char* dn = av_get_sample_fmt_name(dacFmt);
    if (dn) {
        strncpy(g_pipe_dac_fmt, dn, sizeof(g_pipe_dac_fmt) - 1);
        g_pipe_dac_fmt[sizeof(g_pipe_dac_fmt) - 1] = '\0';
    } else {
        g_pipe_dac_fmt[0] = '\0';
    }
    strncpy(g_pipe_dac_name, actualFmt->name.c_str(), sizeof(g_pipe_dac_name) - 1);
    g_pipe_dac_name[sizeof(g_pipe_dac_name) - 1] = '\0';
}

// FD «ожидающего» USB-устройства. Atomic, потому что nativeSetPendingUsbFd()
// вызывается с Java-потока, а читается в nativeInit() под g_native_mutex.
static std::atomic<int> g_pendingUsbFd{-1};

// ─────────────────────────────────────────────────────────────────────────────
// FIX #2: конвертация S32 (AV_SAMPLE_FMT_S32) → S24_3LE (USB wire format).
// Вызывается из nativeDecodeAndPlay когда g_need_s24_3le_pack == true.
// S32: 32-bit signed LE, данные в старших битах (бит 31..8 — аудио, 7..0 — ноль).
// S24_3LE: 24-bit signed LE, 3 байта/сэмпл (USB DAC native wire format).
// Конвертация: сдвигаем S32 вправо на 8, берём младшие 3 байта.
// ─────────────────────────────────────────────────────────────────────────────
static void convert_s32_to_s24_3le(const std::vector<uint8_t>& src,
                                   std::vector<uint8_t>& dst) {
    if (src.size() % 4 != 0) {
        dst = src;  // некорректный размер — passthrough
        return;
    }
    size_t frames = src.size() / 4;
    dst.resize(frames * 3);
    const int32_t* s = reinterpret_cast<const int32_t*>(src.data());
    uint8_t*       d = dst.data();
    for (size_t i = 0; i < frames; ++i, ++s, d += 3) {
        // S32 → S24: отбрасываем младший байт
        int32_t v = *s >> 8;
        d[0] = (uint8_t)( v        & 0xFF);
        d[1] = (uint8_t)((v >>  8) & 0xFF);
        d[2] = (uint8_t)((v >> 16) & 0xFF);
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// JNI helpers — используют кэшированные глобальные ссылки (FIX #7)
// ─────────────────────────────────────────────────────────────────────────────

// NewStringUTF() не принимает nullptr и бросает исключение на не-UTF8 тексте
// (а теги из файлов далеко не всегда валидный UTF-8). Возвращаем nullptr и
// снимаем исключение, чтобы не оставлять его висеть в JNI-окружении.
static jstring jni_new_string_safe(JNIEnv* env, const char* str) {
    return jni_utf8_to_jstring(env, str);
}

static void jni_put_string(JNIEnv* env, jobject map,
                           const char* key, const char* value) {
    if (!map || !key || !value || value[0] == '\0') return;
    jstring jKey = jni_new_string_safe(env, key);
    if (!jKey) return;
    jstring jValue = jni_new_string_safe(env, value);
    if (!jValue) {
        env->DeleteLocalRef(jKey);
        return;
    }
    env->CallObjectMethod(map, g_HashMap_put, jKey, jValue);
    env->DeleteLocalRef(jKey);
    env->DeleteLocalRef(jValue);
}

static void jni_put_string(JNIEnv* env, jobject map,
                           const char* key, const std::string& value) {
    if (value.empty()) return;
    jni_put_string(env, map, key, value.c_str());
}

static void jni_put_int(JNIEnv* env, jobject map, const char* key, int value) {
    if (!map || !key || !g_Integer_class || !g_Integer_init || !g_HashMap_put) return;
    jstring jKey   = jni_new_string_safe(env, key);
    jobject jValue = env->NewObject(g_Integer_class, g_Integer_init, (jint)value);
    if (!jKey || !jValue) {
        if (jKey)   env->DeleteLocalRef(jKey);
        if (jValue) env->DeleteLocalRef(jValue);
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    env->CallObjectMethod(map, g_HashMap_put, jKey, jValue);
    env->DeleteLocalRef(jKey);
    env->DeleteLocalRef(jValue);
}

static void jni_put_long(JNIEnv* env, jobject map, const char* key, int64_t value) {
    if (!map || !key || !g_Long_class || !g_Long_init || !g_HashMap_put) return;
    jstring jKey   = jni_new_string_safe(env, key);
    jobject jValue = env->NewObject(g_Long_class, g_Long_init, (jlong)value);
    if (!jKey || !jValue) {
        if (jKey)   env->DeleteLocalRef(jKey);
        if (jValue) env->DeleteLocalRef(jValue);
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    env->CallObjectMethod(map, g_HashMap_put, jKey, jValue);
    env->DeleteLocalRef(jKey);
    env->DeleteLocalRef(jValue);
}

static jobject jni_new_hashmap(JNIEnv* env) {
    if (!g_HashMap_class || !g_HashMap_init) return nullptr;
    jobject map = env->NewObject(g_HashMap_class, g_HashMap_init);
    if (!map && env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    return map;
}

// ─────────────────────────────────────────────────────────────────────────────
// nativeSetPendingUsbFd
// ─────────────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetPendingUsbFd(
        JNIEnv* /*env*/, jclass /*clazz*/, jint fd) {
    g_pendingUsbFd.store((int)fd, std::memory_order_release);
    LOGD("nativeSetPendingUsbFd: fd=%d", (int)fd);
}

// ─────────────────────────────────────────────────────────────────────────────
// nativeInit
// ─────────────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeInit(
        JNIEnv* env, jobject /*thiz*/,
        jstring jFilePath, jstring jDevice,
        jint sampleRate, jint channels, jint bitDepth,
        jlong startPositionMs) {

    g_stop_requested.store(false, std::memory_order_relaxed);
    g_need_s24_3le_pack.store(false, std::memory_order_release);  // сбрасываем флаг конвертации
    g_seek_requested.store(false, std::memory_order_relaxed);     // FIX: reset seek flag

    std::lock_guard<std::mutex> _lock(g_native_mutex);

    if (!jFilePath || !jDevice) return JNI_FALSE;
    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    const char* device   = env->GetStringUTFChars(jDevice, nullptr);
    if (!filepath || !device) {
        if (filepath) env->ReleaseStringUTFChars(jFilePath, filepath);
        if (device)   env->ReleaseStringUTFChars(jDevice, device);
        return JNI_FALSE;
    }

    const std::string safePath = redact_url_for_log(filepath);
    LOGD("nativeInit: file=%s, device=%s, rate=%d, ch=%d, bits=%d, startPositionMs=%lld",
         safePath.c_str(), device, sampleRate, channels, bitDepth, (long long)startPositionMs);

    g_currentFilePath = filepath;

    g_decoder = std::make_shared<AudioDecoder>();
    if (!g_decoder->openFile(filepath)) {
        LOGE("Failed to open audio file: %s", safePath.c_str());
        env->ReleaseStringUTFChars(jFilePath, filepath);
        env->ReleaseStringUTFChars(jDevice, device);
        return JNI_FALSE;
    }

    if (startPositionMs > 0 && !g_decoder->isLiveStream()) {
        if (!g_decoder->seekTo(startPositionMs)) {
            LOGW("nativeInit: seek to %lld ms failed, starting from 0", (long long)startPositionMs);
        }
    }

    auto info = g_decoder->getStreamInfo();
    LOGD("Audio stream info: rate=%d, channels=%d, bits=%d, duration=%ld",
         info.sampleRate, info.channels, info.bitDepth, info.durationMs);

    {
        std::lock_guard<std::mutex> pl(g_pipe_mutex);
        g_pipe_file_rate = info.sampleRate;
        g_pipe_file_bits = info.bitDepth;
        g_pipe_file_channels = info.channels;
        g_pipe_duration_ms = info.durationMs;
        g_pipe_is_live = g_decoder->isLiveStream();
        {
            const char* fn = av_get_sample_fmt_name(info.format);
            if (fn) {
                strncpy(g_pipe_file_fmt, fn, sizeof(g_pipe_file_fmt) - 1);
                g_pipe_file_fmt[sizeof(g_pipe_file_fmt) - 1] = '\0';
            } else {
                g_pipe_file_fmt[0] = '\0';
            }
        }
        g_pipe_dac_rate = 0;
        g_pipe_dac_bits = 0;
        g_pipe_dac_channels = 0;
        g_pipe_swr_active = false;
        g_pipe_dac_fmt[0] = g_pipe_dac_name[0] = '\0';
    }

    AudioOutputConfig outputConfig;

    std::string deviceStr(device);
    if (deviceStr.find("usb_") == 0) {
        outputConfig.mode = OutputMode::MODE_LIBUSB;

        unsigned int vid = 0, pid = 0;
        if (sscanf(device, "usb_%x_%x", &vid, &pid) == 2) {
            outputConfig.usbParams.vid = static_cast<int>(vid);
            outputConfig.usbParams.pid = static_cast<int>(pid);
        } else {
            outputConfig.usbParams.vid = 0x1234;
            outputConfig.usbParams.pid = 0x5678;
        }

        if (g_pendingUsbFd > 0) {
            outputConfig.usbParams.fd = g_pendingUsbFd;
            outputConfig.usbParams.useAndroidFd = true;
            g_pendingUsbFd = -1;
        } else {
            if (!g_output) {
                LOGE("nativeInit: USB mode, no pending fd. Call nativeSetPendingUsbFd() first.");
                env->ReleaseStringUTFChars(jFilePath, filepath);
                env->ReleaseStringUTFChars(jDevice, device);
                return JNI_FALSE;
            }
            LOGD("No pending USB fd — reusing existing AudioOutput");
        }
    } else {
        outputConfig.mode = OutputMode::MODE_AAUDIO;
    }

    outputConfig.deviceName   = device;
    outputConfig.sampleRate   = (sampleRate > 0) ? sampleRate : info.sampleRate;
    outputConfig.channels     = (channels > 0)   ? channels   : info.channels;
    outputConfig.bitsPerSample = (bitDepth > 0)  ? bitDepth   : info.bitDepth;
    if (g_decoder->isNetworkStream()) {
        outputConfig.bufferMs = std::max(g_buffer_ms.load(std::memory_order_relaxed), 2000);
        outputConfig.prebufferMs = 400;
    } else {
        outputConfig.bufferMs = g_buffer_ms.load(std::memory_order_relaxed);
        outputConfig.prebufferMs = 0;
    }

    if (!g_output) {
        g_output = std::make_shared<AudioOutput>();
    }

    if (!g_output->open(outputConfig)) {
        LOGE("Failed to open audio output");
        g_decoder->close();
        env->ReleaseStringUTFChars(jFilePath, filepath);
        env->ReleaseStringUTFChars(jDevice, device);
        return JNI_FALSE;
    }

    // Создаём g_filter до блока actualFmt, а init() вызываем после определения dacRate / dacCh / dacFmt
    g_filter = std::make_shared<AudioFilter>();

    int filterRate = info.sampleRate;
    int filterCh   = info.channels;
    AVSampleFormat filterAvFmt = av_get_packed_sample_fmt(info.format);

    // ── Настройка SWR и rawFormat ─────────────────────────────────────────────
    {
        const UsbAudioFormat* actualFmt = g_output->getActualFormat();
        if (actualFmt) {
            int dacRate = actualFmt->sample_rate;
            int dacCh   = (actualFmt->channels > 0) ? actualFmt->channels : info.channels;
            AVSampleFormat dacFmt = AV_SAMPLE_FMT_NONE;

            switch (actualFmt->format_type) {
                case UsbAudioFormatType::PCM_S16_LE:
                    dacFmt = AV_SAMPLE_FMT_S16;
                    g_need_s24_3le_pack.store(false, std::memory_order_release);
                    break;
                case UsbAudioFormatType::PCM_S24_3LE:
                    dacFmt = AV_SAMPLE_FMT_S32;
                    g_need_s24_3le_pack.store(true, std::memory_order_release);
                    LOGI("nativeInit: S24_3LE DAC — SWR→S32, post-filter S32→S24_3LE conversion enabled");
                    break;
                case UsbAudioFormatType::PCM_S24_LE:
                case UsbAudioFormatType::PCM_S32_LE:
                    dacFmt = AV_SAMPLE_FMT_S32;
                    g_need_s24_3le_pack.store(false, std::memory_order_release);
                    break;
                case UsbAudioFormatType::PCM_F32:
                    dacFmt = AV_SAMPLE_FMT_FLT;
                    g_need_s24_3le_pack.store(false, std::memory_order_release);
                    break;
                default:
                    dacFmt = av_get_packed_sample_fmt(info.format);
                    g_need_s24_3le_pack.store(false, std::memory_order_release);
                    break;
            }

            if (g_filter) {
                RawSampleFormat rawFmt = RawSampleFormat::UNKNOWN;
                switch (actualFmt->format_type) {
                    case UsbAudioFormatType::PCM_S16_LE:
                        rawFmt = RawSampleFormat::S16_LE;
                        break;
                    case UsbAudioFormatType::PCM_S24_3LE:
                    case UsbAudioFormatType::PCM_S24_LE:
                    case UsbAudioFormatType::PCM_S32_LE:
                        rawFmt = RawSampleFormat::S32_LE;
                        break;
                    case UsbAudioFormatType::PCM_F32:
                        rawFmt = RawSampleFormat::F32;
                        break;
                    default:
                        break;
                }
                if (rawFmt != RawSampleFormat::UNKNOWN) {
                    g_filter->setRawFormat(rawFmt);
                }
            }

            bool needsResample = (dacRate != info.sampleRate) ||
                                 (dacFmt  != info.format)     ||
                                 (dacCh   != info.channels)   ||
                                 av_sample_fmt_is_planar(info.format);
            bool swrActive = false;
            if (needsResample && dacFmt != AV_SAMPLE_FMT_NONE) {
                if (!g_decoder->setOutputFormat(dacRate, dacCh, dacFmt)) {
                    LOGE("setOutputFormat failed — audio will play at wrong speed!");
                    swrActive = false;
                } else {
                    swrActive = true;
                    filterRate  = dacRate;
                    filterCh    = dacCh;
                    filterAvFmt = dacFmt;
                    LOGI("SWR configured: file %d Hz %s → DAC %d Hz %s%s",
                         info.sampleRate, av_get_sample_fmt_name(info.format),
                         dacRate,         av_get_sample_fmt_name(dacFmt),
                         g_need_s24_3le_pack.load(std::memory_order_acquire) ? " (+S32→S24_3LE)" : "");
                }
            } else {
                swrActive = false;
                filterRate  = dacRate;
                filterCh    = dacCh;
                filterAvFmt = dacFmt;
                LOGI("Bit-perfect path: file matches DAC (%d Hz)", dacRate);
            }

            update_pipe_dac_snapshot(actualFmt, dacFmt, dacCh, swrActive);
        }
    }

    if (g_filter) {
        g_filter->init(filterRate, filterCh, filterAvFmt);
        DspConfig cfgCopy;
        DspChainConfig chainCopy;
        {
            std::lock_guard<std::mutex> dl(g_dsp_mutex);
            cfgCopy   = g_dsp_config;
            chainCopy = g_dsp_chain;
        }
        cfgCopy.volumePercent = g_pending_volume.load(std::memory_order_relaxed);
        g_filter->setDspConfig(cfgCopy);
        g_filter->setDspChain(chainCopy);
    }

    env->ReleaseStringUTFChars(jFilePath, filepath);
    env->ReleaseStringUTFChars(jDevice, device);
    LOGD("Native audio player initialized successfully");
    return JNI_TRUE;
}

// ─────────────────────────────────────────────────────────────────────────────
// nativeDecodeAndPlay
// ─────────────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jint JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeDecodeAndPlay(
        JNIEnv* /*env*/, jobject /*thiz*/, jint /*bufferSize*/) {

    // FIX: snapshot the globals into local shared_ptrs under a brief lock instead of
    // dereferencing g_decoder/g_output/g_filter directly for the whole function.
    // nativeInit()/nativeCleanup() run under g_native_mutex and can reset those globals
    // concurrently with this call. Grabbing local copies (which bump the refcount) means
    // the underlying objects stay alive for the rest of this call even if the globals get
    // reset out from under us the instant we release the lock. We deliberately do NOT hold
    // g_native_mutex for the whole function — output->write() below can block for a while,
    // and nativeStop() needs the same mutex to set running_=false, which is exactly what
    // unblocks that write. Holding the lock across the write would deadlock nativeStop().
    std::shared_ptr<AudioDecoder> decoder;
    std::shared_ptr<AudioOutput>  output;
    std::shared_ptr<AudioFilter>  filter;
    {
        std::lock_guard<std::mutex> _lock(g_native_mutex);
        if (!g_decoder || !g_output) {
            LOGE("Player not initialized");
            return -1;
        }
        decoder = g_decoder;
        output  = g_output;
        filter  = g_filter; // may legitimately be null (filter is optional)
    }

    if (g_stop_requested.load(std::memory_order_relaxed)) {
        return -4;
    }

    // ── Seek ─────────────────────────────────────────────────────────────────
    if (g_seek_requested.load(std::memory_order_acquire)) {
        int64_t seekMs = g_seek_position_ms.load(std::memory_order_relaxed);
        g_seek_requested.store(false, std::memory_order_release);

        bool seekOk = false;
        {
            std::lock_guard<std::mutex> decLock(g_decoder_op_mutex);
            seekOk = decoder->seekTo(seekMs);
        }
        if (seekOk) {
            output->flushRingBuffer();
            LOGD("Seek to %ld ms complete, ring buffer flushed", seekMs);
        } else {
            LOGE("Seek to %ld ms failed", seekMs);
        }
        return 0;
    }

    // ── Decode ───────────────────────────────────────────────────────────────
    std::vector<uint8_t> decodedBuffer;
    bool decodedOk = false;
    {
        std::lock_guard<std::mutex> decLock(g_decoder_op_mutex);
        decodedOk = decoder->decodePacket(decodedBuffer);
    }
    if (!decodedOk) {
        LOGD("End of file reached — draining ring buffer before finishing");
        // Доигрываем оставшуюся в ring_buf_ секунду музыки до конца,
        // если нас не прервали кнопкой Stop/Pause/Next!
        if (!g_stop_requested.load(std::memory_order_relaxed) &&
            !g_seek_requested.load(std::memory_order_relaxed)) {
            output->drainAndMute();
        }
        return -2;
    }

    // ── Filter (volume) ──────────────────────────────────────────────────────
    std::vector<uint8_t> filteredBuffer;
    if (filter) {
        if (!filter->process(decodedBuffer.data(), decodedBuffer.size(), filteredBuffer)) {
            filteredBuffer = std::move(decodedBuffer);
        }
    } else {
        filteredBuffer = std::move(decodedBuffer);
    }

    // FIX #2: конвертация S32→S24_3LE после фильтра.
    // Выполняется только когда DAC хочет S24_3LE (g_need_s24_3le_pack == true).
    // Фильтр обработал данные как S32 (корректно), теперь упаковываем в wire-формат.
    if (g_need_s24_3le_pack.load(std::memory_order_acquire) && !filteredBuffer.empty()) {
        std::vector<uint8_t> packed;
        convert_s32_to_s24_3le(filteredBuffer, packed);
        filteredBuffer = std::move(packed);
    }

    // ── Write to ring buffer (blocking) ──────────────────────────────────────
    ssize_t written = output->write(filteredBuffer.data(), filteredBuffer.size());
    if (written < 0) {
        return -4;
    }

    if (output->consumeFormatChanged()) {
        const UsbAudioFormat* actualFmt = output->getActualFormat();
        if (actualFmt && actualFmt->sample_rate > 0) {
            auto info = decoder->getStreamInfo();
            int dacRate = actualFmt->sample_rate;
            int dacCh   = (actualFmt->channels > 0) ? actualFmt->channels : info.channels;
            AVSampleFormat dacFmt = (actualFmt->format_type == UsbAudioFormatType::PCM_F32)
                                    ? AV_SAMPLE_FMT_FLT : AV_SAMPLE_FMT_S16;
            RawSampleFormat rawFmt = (dacFmt == AV_SAMPLE_FMT_FLT)
                                     ? RawSampleFormat::F32 : RawSampleFormat::S16_LE;
            g_need_s24_3le_pack.store(false, std::memory_order_release);

            bool swrActive = (dacRate != info.sampleRate) ||
                             (dacFmt  != info.format)     ||
                             (dacCh   != info.channels)   ||
                             av_sample_fmt_is_planar(info.format);
            {
                std::lock_guard<std::mutex> decLock(g_decoder_op_mutex);
                if (!decoder->setOutputFormat(dacRate, dacCh, dacFmt)) {
                    swrActive = false;
                }
            }
            if (filter) {
                filter->setRawFormat(rawFmt);
                filter->init(dacRate, dacCh, dacFmt);
            }
            update_pipe_dac_snapshot(actualFmt, dacFmt, dacCh, swrActive);
        }
    }

    return 0;
}

// ─────────────────────────────────────────────────────────────────────────────
// nativeSeek
// ─────────────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSeek(
        JNIEnv* /*env*/, jobject /*thiz*/, jlong positionMs) {
    std::shared_ptr<AudioDecoder> decoder;
    std::shared_ptr<AudioOutput>  output;
    {
        std::lock_guard<std::mutex> _lock(g_native_mutex);
        decoder = g_decoder;
        output  = g_output;
    }

    if (!decoder) {
        LOGE("Decoder not initialized");
        return JNI_FALSE;
    }
    if (decoder->isLiveStream()) {
        return JNI_FALSE;
    }

    LOGD("Seek requested: %ld ms", positionMs);

    if (output && output->isOpen()) {
        g_seek_position_ms.store(positionMs, std::memory_order_relaxed);
        g_seek_requested.store(true, std::memory_order_release);
        return JNI_TRUE;
    }

    g_seek_requested.store(false, std::memory_order_release);
    g_seek_position_ms.store(positionMs, std::memory_order_relaxed);
    std::lock_guard<std::mutex> decLock(g_decoder_op_mutex);
    return decoder->seekTo(positionMs) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeFlushRingBuffer(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> _lock(g_native_mutex);
    if (g_output) {
        g_output->flushRingBuffer();
        LOGD("nativeFlushRingBuffer: ring buffer flushed successfully");
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeResetFade(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> _lock(g_native_mutex);
    if (g_output) {
        g_output->resetFade();
        LOGD("nativeResetFade: fade and ring buffer reset");
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeMute(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> _lock(g_native_mutex);
    LOGD("nativeMute: fading to silence, output pipeline stays alive");
    if (g_decoder && g_decoder->isNetworkStream()) {
        g_decoder->abortStream();
    }
    if (g_output) {
        g_output->mute();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeStop(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> _lock(g_native_mutex);
    LOGD("nativeStop: stopping ISO transfers");
    g_stop_requested.store(true, std::memory_order_relaxed);
    g_seek_requested.store(false, std::memory_order_relaxed);  // FIX: reset seek flag
    if (g_decoder) {
        g_decoder->abortStream();
    }
    if (g_output) {
        g_output->stopTransfers();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeCleanup(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> _lock(g_native_mutex);
    LOGD("nativeCleanup: releasing all resources");
    g_stop_requested.store(false, std::memory_order_relaxed);
    g_need_s24_3le_pack.store(false, std::memory_order_release);
    g_seek_requested.store(false, std::memory_order_relaxed);   // FIX: reset seek flag
    g_pendingUsbFd.store(-1, std::memory_order_release);
    {
        std::lock_guard<std::mutex> pl(g_pipe_mutex);
        g_pipe_file_rate = g_pipe_file_bits = g_pipe_file_channels = 0;
        g_pipe_dac_rate = g_pipe_dac_bits = g_pipe_dac_channels = 0;
        g_pipe_swr_active = false;
        g_pipe_duration_ms = 0;
        g_pipe_is_live = false;
        g_pipe_file_fmt[0] = g_pipe_dac_fmt[0] = g_pipe_dac_name[0] = '\0';
    }

    if (g_output) {
        if (g_output->isOpen()) g_output->close();
        g_output.reset();
    }
    if (g_decoder) { g_decoder->close(); g_decoder.reset(); }
    if (g_filter)  { g_filter.reset(); }

    g_currentFilePath.clear();
    LOGD("nativeCleanup: done");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetVolume(
        JNIEnv* env, jobject /*thiz*/, jstring jDevice, jint volumePercent) {
    const char* device = env->GetStringUTFChars(jDevice, nullptr);
    if (!device) return JNI_FALSE;
    bool result = false;

    std::shared_ptr<AudioOutput> activeOutput;
    {
        std::lock_guard<std::mutex> _lock(g_native_mutex);
        activeOutput = g_output;
    }
    std::string deviceStr(device);
    if (activeOutput && activeOutput->isOpen()) {
        result = activeOutput->setVolume(deviceStr, volumePercent);
    }

    if (deviceStr.find("usb_") == 0) {
        std::shared_ptr<AudioOutput> usbOut;
        {
            std::lock_guard<std::mutex> ul(g_usb_outputs_mutex);
            for (const auto& [handle, output] : usbOutputs) {
                if (output && output->isOpen()) {
                    usbOut = output;
                    break;
                }
            }
        }
        if (usbOut) {
            result = usbOut->setVolume(deviceStr, volumePercent);
        }
    }

    env->ReleaseStringUTFChars(jDevice, device);
    return result ? JNI_TRUE : JNI_FALSE;
}

// ─────────────────────────────────────────────────────────────────────────────
// USB device functions
// ─────────────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jlong JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeOpenUsbDevice(
        JNIEnv* /*env*/, jobject /*thiz*/,
        jint vid, jint pid, jint fd,
        jint busNumber, jint deviceAddress,
        jint sampleRate, jint channels, jint bitDepth) {

    LOGD("Opening USB device: VID=0x%04X, PID=0x%04X, fd=%d", vid, pid, fd);

    AudioOutputConfig config;
    config.mode = OutputMode::MODE_LIBUSB;
    config.sampleRate    = sampleRate;
    config.channels      = channels;
    config.bitsPerSample = bitDepth;
    config.deviceName    = "usb_audio";
    config.usbParams.vid            = vid;
    config.usbParams.pid            = pid;
    config.usbParams.fd             = fd;
    config.usbParams.busNumber      = busNumber;
    config.usbParams.deviceAddress  = deviceAddress;
    config.usbParams.useAndroidFd   = (fd > 0);

    auto output = std::make_shared<AudioOutput>();
    if (output->open(config)) {
        std::lock_guard<std::mutex> ul(g_usb_outputs_mutex);
        jlong handle = nextUsbHandle++;
        usbOutputs[handle] = std::move(output);
        return handle;
    }
    LOGE("Failed to open USB device");
    return 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeWriteUsbAudio(
        JNIEnv* env, jobject /*thiz*/,
        jlong handle, jbyteArray audioData, jint size) {

    std::shared_ptr<AudioOutput> output = find_usb_output(handle);
    if (!output) {
        LOGE("Invalid USB handle: %ld", handle);
        return JNI_FALSE;
    }

    jbyte* data = env->GetByteArrayElements(audioData, nullptr);
    ssize_t written = output->write(reinterpret_cast<uint8_t*>(data), size);
// FIX #8: JNI_ABORT — не копировать данные обратно в JVM (мы их не меняли).
// Флаг 0 (старый): JVM копирует байты обратно даже при чтении → лишняя работа GC.
    env->ReleaseByteArrayElements(audioData, data, JNI_ABORT);

    return (written == size) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeCloseUsbDevice(
        JNIEnv* /*env*/, jobject /*thiz*/, jlong handle) {
    std::shared_ptr<AudioOutput> output;
    {
        std::lock_guard<std::mutex> ul(g_usb_outputs_mutex);
        auto it = usbOutputs.find(handle);
        if (it != usbOutputs.end()) {
            output = std::move(it->second);
            usbOutputs.erase(it);
        }
    }
    if (output) {
        output->close();
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetUsbSupportedFormats(
        JNIEnv* env, jobject /*thiz*/, jlong /*handle*/) {
    jclass stringClass = env->FindClass("java/lang/String");
    if (!stringClass) return nullptr;
    jobjectArray result = env->NewObjectArray(1, stringClass, nullptr);
    jstring format = env->NewStringUTF("S16_LE");
    env->SetObjectArrayElement(result, 0, format);
    env->DeleteLocalRef(format);
    env->DeleteLocalRef(stringClass);
    return result;
}

// ─────────────────────────────────────────────────────────────────────────────
// nativeGetMetadata — использует кэшированные jclass (FIX #7)
// ─────────────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jobject JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetMetadata(
        JNIEnv* env, jobject /*thiz*/, jstring jFilePath) {

    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    if (!filepath) return nullptr;

    struct stat fileStat;
    if (stat(filepath, &fileStat) != 0 || fileStat.st_size == 0) {
        LOGE("File does not exist or empty: %s", filepath);
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    }

    av_log_set_level(AV_LOG_ERROR);
    AudioMetadataScanner scanner;
    AudioMetadataNative metadata;

    try {
        metadata = scanner.scanFile(filepath);
    } catch (...) {
        LOGE("Exception during metadata scan");
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    }

    env->ReleaseStringUTFChars(jFilePath, filepath);

// Используем кэшированные глобальные ссылки (FIX #7)
    jobject hashMap = jni_new_hashmap(env);
    if (!hashMap) return nullptr;

// Вычисляем имя файла без расширения
    std::string nameOnly = metadata.path;
    size_t sl = nameOnly.find_last_of("/\\");
    if (sl != std::string::npos) nameOnly = nameOnly.substr(sl + 1);
    size_t dot = nameOnly.find_last_of('.');
    if (dot != std::string::npos) nameOnly = nameOnly.substr(0, dot);

    jni_put_string(env, hashMap, "path",   metadata.path);
    jni_put_string(env, hashMap, "title",  !metadata.title.empty()  ? metadata.title  : nameOnly);
    jni_put_string(env, hashMap, "artist", !metadata.artist.empty() ? metadata.artist : "Unknown Artist");
    jni_put_string(env, hashMap, "album",  !metadata.album.empty()  ? metadata.album  : "Unknown Album");
    jni_put_string(env, hashMap, "genre",    metadata.genre);
    jni_put_string(env, hashMap, "comment",  metadata.comment);
    jni_put_string(env, hashMap, "composer", metadata.composer);
    jni_put_string(env, hashMap, "year",     metadata.year);
    jni_put_string(env, hashMap, "track",    metadata.track);
    jni_put_string(env, hashMap, "disc",     metadata.disc);
    jni_put_string(env, hashMap, "album_artist", metadata.album_artist);
    jni_put_string(env, hashMap, "isrc",    metadata.isrc);
    jni_put_string(env, hashMap, "encoder", metadata.encoder);
    jni_put_string(env, hashMap, "mood",    metadata.mood);
    jni_put_string(env, hashMap, "lyrics",  metadata.lyrics);
    jni_put_string(env, hashMap, "codec",   metadata.codec);
    jni_put_string(env, hashMap, "format",  metadata.format);

    jni_put_int (env, hashMap, "sampleRate", metadata.sampleRate);
    jni_put_int (env, hashMap, "channels",   metadata.channels);
    jni_put_int (env, hashMap, "bitDepth",   metadata.bitDepth);
    jni_put_long(env, hashMap, "durationMs", metadata.durationMs);
    jni_put_long(env, hashMap, "bitRate",    metadata.bitRate);
    jni_put_long(env, hashMap, "fileSize",   metadata.fileSize);
    jni_put_long(env, hashMap, "lastModified", metadata.lastModified);
    jni_put_int (env, hashMap, "coverWidth",  metadata.coverWidth);
    jni_put_int (env, hashMap, "coverHeight", metadata.coverHeight);

    if (!metadata.coverData.empty()) {
        jbyteArray coverArray = env->NewByteArray((jsize)metadata.coverData.size());
        env->SetByteArrayRegion(coverArray, 0, (jsize)metadata.coverData.size(),
                                reinterpret_cast<const jbyte*>(metadata.coverData.data()));
        jstring jKey = env->NewStringUTF("coverData");
        env->CallObjectMethod(hashMap, g_HashMap_put, jKey, coverArray);
        env->DeleteLocalRef(jKey);
        env->DeleteLocalRef(coverArray);
        jni_put_string(env, hashMap, "coverMimeType", metadata.coverMimeType);
    }

    for (const auto& tag : metadata.extraTags) {
        jni_put_string(env, hashMap, tag.first.c_str(), tag.second);
    }

    return hashMap;
}

// ─────────────────────────────────────────────────────────────────────────────
// nativeGetCoverArt / nativeHasCoverArt
// ─────────────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetCoverArt(
        JNIEnv* env, jobject /*thiz*/, jstring jFilePath) {
    if (!jFilePath) return nullptr;
    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    if (!filepath) return nullptr;
    AudioMetadataScanner scanner;
    auto coverData = scanner.extractCover(filepath);
    env->ReleaseStringUTFChars(jFilePath, filepath);
    if (coverData.empty()) return nullptr;
    jbyteArray result = env->NewByteArray((jsize)coverData.size());
    if (!result) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return nullptr;
    }
    env->SetByteArrayRegion(result, 0, (jsize)coverData.size(),
                            reinterpret_cast<const jbyte*>(coverData.data()));
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeHasCoverArt(
        JNIEnv* env, jobject /*thiz*/, jstring jFilePath) {
    if (!jFilePath) return JNI_FALSE;
    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    if (!filepath) return JNI_FALSE;
    AudioMetadataScanner scanner;
    auto coverData = scanner.extractCover(filepath);
    env->ReleaseStringUTFChars(jFilePath, filepath);
    return coverData.empty() ? JNI_FALSE : JNI_TRUE;
}

// ─────────────────────────────────────────────────────────────────────────────
// nativeGetFileInfo — использует кэшированные jclass (FIX #7)
// ─────────────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jobject JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetFileInfo(
        JNIEnv* env, jobject /*thiz*/, jstring jFilePath) {
    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    if (!filepath) return nullptr;

    auto decoder = std::make_unique<AudioDecoder>();
    if (!decoder->openFile(filepath)) {
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    }

    auto info = decoder->getStreamInfo();
    decoder->close();
    env->ReleaseStringUTFChars(jFilePath, filepath);

    jobject hashMap = jni_new_hashmap(env);
    if (!hashMap) return nullptr;

    jni_put_int (env, hashMap, "sampleRate",   info.sampleRate);
    jni_put_int (env, hashMap, "channels",     info.channels);
    jni_put_long(env, hashMap, "channelLayout",info.channelLayout);
    jni_put_int (env, hashMap, "format",       (int)info.format);
    jni_put_long(env, hashMap, "durationMs",   info.durationMs);
    jni_put_int (env, hashMap, "bitDepth",     info.bitDepth);

    return hashMap;
}

// ─────────────────────────────────────────────────────────────────────────────
// Volume control
// ─────────────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetFilterVolume(
        JNIEnv* /*env*/, jobject /*thiz*/, jint volumePercent) {
    int clamped = (volumePercent < 0) ? 0 : (volumePercent > 200 ? 200 : (int)volumePercent);
    g_pending_volume.store(clamped, std::memory_order_relaxed);
    std::shared_ptr<AudioFilter> filter;
    {
        std::lock_guard<std::mutex> _lock(g_native_mutex);
        filter = g_filter;
    }
    if (!filter) return JNI_FALSE;
    filter->setVolume(clamped);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetPreampDb(
        JNIEnv* /*env*/, jclass /*clazz*/, jfloat preampDb) {
    {
        std::lock_guard<std::mutex> dl(g_dsp_mutex);
        g_dsp_config.preampDb = (float)preampDb;
    }
    apply_dsp_to_active_filter();
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetEqualizer(
        JNIEnv* env, jclass /*clazz*/,
        jboolean enabled, jstring jProfileName,
        jfloatArray jFreqs, jfloatArray jGainsDb, jfloatArray jQs, jintArray jTypes) {

    std::string profileName;
    if (jProfileName) {
        const char* s = env->GetStringUTFChars(jProfileName, nullptr);
        if (s) {
            profileName = s;
            env->ReleaseStringUTFChars(jProfileName, s);
        }
    }

    std::vector<EqBandConfig> bands;
    if (jFreqs && jGainsDb && jQs && jTypes) {
        jsize n = env->GetArrayLength(jFreqs);
        if (n > 0 &&
            env->GetArrayLength(jGainsDb) == n &&
            env->GetArrayLength(jQs)      == n &&
            env->GetArrayLength(jTypes)   == n)
        {
            jfloat* freqs = env->GetFloatArrayElements(jFreqs,   nullptr);
            jfloat* gains = env->GetFloatArrayElements(jGainsDb, nullptr);
            jfloat* qs    = env->GetFloatArrayElements(jQs,      nullptr);
            jint*   types = env->GetIntArrayElements(jTypes,     nullptr);

            bands.reserve((size_t)n);
            for (jsize i = 0; i < n; ++i) {
                EqBandConfig b;
                b.enabled   = true;
                b.frequency = freqs[i];
                b.gainDb    = gains[i];
                b.q         = qs[i];
                int t = types[i];
                b.type = (t == 1) ? BiquadType::LOW_SHELF
                                  : (t == 2) ? BiquadType::HIGH_SHELF
                                             : BiquadType::PEAKING;
                bands.push_back(b);
            }

            env->ReleaseFloatArrayElements(jFreqs,   freqs, JNI_ABORT);
            env->ReleaseFloatArrayElements(jGainsDb, gains, JNI_ABORT);
            env->ReleaseFloatArrayElements(jQs,      qs,    JNI_ABORT);
            env->ReleaseIntArrayElements(jTypes,     types, JNI_ABORT);
        }
    }

    {
        std::lock_guard<std::mutex> dl(g_dsp_mutex);
        g_dsp_config.eqEnabled     = (enabled == JNI_TRUE);
        g_dsp_config.eqProfileName = profileName;
        g_dsp_config.eqBands       = std::move(bands);
    }
    apply_dsp_to_active_filter();
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetAudioEffects(
        JNIEnv* /*env*/, jclass /*clazz*/,
        jboolean monoMode, jfloat balance, jfloat stereoWidth,
        jboolean crossfeedEnabled, jfloat crossfeedLevel,
        jboolean reverbEnabled, jfloat roomSize, jfloat damping, jfloat wet) {
    {
        std::lock_guard<std::mutex> dl(g_dsp_mutex);
        g_dsp_config.monoMode         = (monoMode == JNI_TRUE);
        g_dsp_config.balance          = (float)balance;
        g_dsp_config.stereoWidth      = (float)stereoWidth;
        g_dsp_config.crossfeedEnabled = (crossfeedEnabled == JNI_TRUE);
        g_dsp_config.crossfeedLevel   = (float)crossfeedLevel;
        g_dsp_config.reverbEnabled    = (reverbEnabled == JNI_TRUE);
        g_dsp_config.reverbRoomSize   = (float)roomSize;
        g_dsp_config.reverbDamping    = (float)damping;
        g_dsp_config.reverbWet        = (float)wet;
    }
    apply_dsp_to_active_filter();
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetLimiter(
        JNIEnv* /*env*/, jclass /*clazz*/,
        jboolean enabled, jfloat thresholdDb, jfloat releaseMs) {
    {
        std::lock_guard<std::mutex> dl(g_dsp_mutex);
        g_dsp_config.limiterEnabled     = (enabled == JNI_TRUE);
        g_dsp_config.limiterThresholdDb = (float)thresholdDb;
        g_dsp_config.limiterReleaseMs   = (float)releaseMs;
    }
    apply_dsp_to_active_filter();
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetDspChain(
        JNIEnv* env, jclass /*clazz*/,
        jboolean masterEnabled,
        jlongArray jIds, jintArray jTypes,
        jbooleanArray jEnabled, jfloatArray jParams) {

    std::vector<DspNodeConfig> nodes;
    if (jIds && jTypes && jEnabled && jParams) {
        jsize n = env->GetArrayLength(jIds);
        if (n > 0 &&
            env->GetArrayLength(jTypes)   == n &&
            env->GetArrayLength(jEnabled) == n &&
            env->GetArrayLength(jParams)  == n * DspNodeConfig::kMaxParams)
        {
            jlong*    ids     = env->GetLongArrayElements(jIds, nullptr);
            jint*     types   = env->GetIntArrayElements(jTypes, nullptr);
            jboolean* enabled = env->GetBooleanArrayElements(jEnabled, nullptr);
            jfloat*   params  = env->GetFloatArrayElements(jParams, nullptr);

            nodes.reserve((size_t)n);
            for (jsize i = 0; i < n; ++i) {
                DspNodeConfig nc;
                nc.id      = (int64_t)ids[i];
                nc.type    = static_cast<DspNodeType>(types[i]);
                nc.enabled = (enabled[i] == JNI_TRUE);
                for (int k = 0; k < DspNodeConfig::kMaxParams; ++k) {
                    nc.p[k] = params[i * DspNodeConfig::kMaxParams + k];
                }
                nodes.push_back(std::move(nc));
            }

            env->ReleaseLongArrayElements(jIds, ids, JNI_ABORT);
            env->ReleaseIntArrayElements(jTypes, types, JNI_ABORT);
            env->ReleaseBooleanArrayElements(jEnabled, enabled, JNI_ABORT);
            env->ReleaseFloatArrayElements(jParams, params, JNI_ABORT);
        }
    }

    {
        std::lock_guard<std::mutex> dl(g_dsp_mutex);
        // Подставляем ранее переданные полосы EQ для PARAMETRIC_EQ узлов
        for (size_t i = 0; i < nodes.size(); ++i) {
            if (nodes[i].type == DspNodeType::PARAMETRIC_EQ) {
                auto it = g_eq_node_bands.find(nodes[i].id);
                if (it != g_eq_node_bands.end()) {
                    nodes[i].eqProfileName = it->second.first;
                    nodes[i].eqBands       = it->second.second;
                }
            }
        }
        g_dsp_chain.active        = true;
        g_dsp_chain.masterEnabled = (masterEnabled == JNI_TRUE);
        g_dsp_chain.nodes         = std::move(nodes);
    }
    apply_dsp_to_active_filter();
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetEqNodeBands(
        JNIEnv* env, jclass /*clazz*/,
        jlong nodeId, jstring jProfileName,
        jfloatArray jFreqs, jfloatArray jGainsDb,
        jfloatArray jQs, jintArray jTypes) {

    std::string profileName;
    if (jProfileName) {
        const char* s = env->GetStringUTFChars(jProfileName, nullptr);
        if (s) {
            profileName = s;
            env->ReleaseStringUTFChars(jProfileName, s);
        }
    }

    std::vector<EqBandConfig> bands;
    if (jFreqs && jGainsDb && jQs && jTypes) {
        jsize n = env->GetArrayLength(jFreqs);
        if (n > 0 &&
            env->GetArrayLength(jGainsDb) == n &&
            env->GetArrayLength(jQs)      == n &&
            env->GetArrayLength(jTypes)   == n)
        {
            jfloat* freqs = env->GetFloatArrayElements(jFreqs, nullptr);
            jfloat* gains = env->GetFloatArrayElements(jGainsDb, nullptr);
            jfloat* qs    = env->GetFloatArrayElements(jQs, nullptr);
            jint*   types = env->GetIntArrayElements(jTypes, nullptr);

            bands.reserve((size_t)n);
            for (jsize i = 0; i < n; ++i) {
                EqBandConfig b;
                b.enabled   = true;
                b.frequency = freqs[i];
                b.gainDb    = gains[i];
                b.q         = qs[i];
                b.type      = (types[i] == 1) ? BiquadType::LOW_SHELF
                                              : (types[i] == 2) ? BiquadType::HIGH_SHELF
                                                                : BiquadType::PEAKING;
                bands.push_back(b);
            }

            env->ReleaseFloatArrayElements(jFreqs, freqs, JNI_ABORT);
            env->ReleaseFloatArrayElements(jGainsDb, gains, JNI_ABORT);
            env->ReleaseFloatArrayElements(jQs, qs, JNI_ABORT);
            env->ReleaseIntArrayElements(jTypes, types, JNI_ABORT);
        }
    }

    {
        std::lock_guard<std::mutex> dl(g_dsp_mutex);
        g_eq_node_bands[(int64_t)nodeId] = std::make_pair(profileName, bands);
        for (size_t i = 0; i < g_dsp_chain.nodes.size(); ++i) {
            if (g_dsp_chain.nodes[i].id == (int64_t)nodeId) {
                g_dsp_chain.nodes[i].eqProfileName = profileName;
                g_dsp_chain.nodes[i].eqBands       = bands;
            }
        }
    }
    apply_dsp_to_active_filter();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetAAudioDeviceId(
        JNIEnv* /*env*/, jclass /*clazz*/) {
    std::lock_guard<std::mutex> _lock(g_native_mutex);
    return g_output ? (jint)g_output->getAAudioDeviceId() : 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetAAudioSessionId(
        JNIEnv* /*env*/, jclass /*clazz*/) {
    std::lock_guard<std::mutex> _lock(g_native_mutex);
    return g_output ? (jint)g_output->getAAudioSessionId() : 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetFilterVolume(
        JNIEnv* /*env*/, jobject /*thiz*/) {
    std::shared_ptr<AudioFilter> filter;
    {
        std::lock_guard<std::mutex> _lock(g_native_mutex);
        filter = g_filter;
    }
    if (!filter) return g_pending_volume.load(std::memory_order_relaxed);
    return (jint)filter->getVolume();
}

extern "C" JNIEXPORT void JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetBufferMs(
        JNIEnv* /*env*/, jobject /*thiz*/, jint bufferMs) {
    int clamped = bufferMs < 50 ? 50 : (bufferMs > 2000 ? 2000 : (int)bufferMs);
    g_buffer_ms.store(clamped, std::memory_order_relaxed);
    LOGD("nativeSetBufferMs: %d ms", clamped);
}

// Live pipeline: file → (optional SWR) → DAC. Safe to call anytime.
extern "C" JNIEXPORT jobject JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetPipelineInfo(
        JNIEnv* env, jobject /*thiz*/) {
    int     fileRate = 0, fileBits = 0, fileCh = 0;
    int     dacRate  = 0, dacBits  = 0, dacCh  = 0;
    bool    swrActive = false, isLive = false;
    int64_t durationMs = 0;
    char    fileFmt[32]  = {};
    char    dacFmt[64]   = {};
    char    dacName[96]  = {};
    {
        std::lock_guard<std::mutex> pl(g_pipe_mutex);
        fileRate   = g_pipe_file_rate;
        fileBits   = g_pipe_file_bits;
        fileCh     = g_pipe_file_channels;
        durationMs = g_pipe_duration_ms;
        isLive     = g_pipe_is_live;
        swrActive  = g_pipe_swr_active;
        dacRate    = g_pipe_dac_rate;
        dacBits    = g_pipe_dac_bits;
        dacCh      = g_pipe_dac_channels;
        strncpy(fileFmt, g_pipe_file_fmt, sizeof(fileFmt) - 1);
        fileFmt[sizeof(fileFmt) - 1] = '\0';
        strncpy(dacFmt, g_pipe_dac_fmt, sizeof(dacFmt) - 1);
        dacFmt[sizeof(dacFmt) - 1] = '\0';
        strncpy(dacName, g_pipe_dac_name, sizeof(dacName) - 1);
        dacName[sizeof(dacName) - 1] = '\0';
    }

    std::unique_lock<std::mutex> _lock(g_native_mutex, std::try_to_lock);

    if (_lock.owns_lock() && g_output) {
        const UsbAudioFormat* live = g_output->getActualFormat();
        if (live && live->sample_rate > 0) {
            dacRate = live->sample_rate;
            dacBits = live->bit_depth;
            dacCh   = live->channels;
            strncpy(dacName, live->name.c_str(), sizeof(dacName) - 1);
            dacName[sizeof(dacName) - 1] = '\0';
        }
    }

    jobject map = jni_new_hashmap(env);
    if (!map) return nullptr;

    jni_put_int(env, map, "fileSampleRate", fileRate);
    jni_put_int(env, map, "fileBitDepth",   fileBits);
    jni_put_int(env, map, "fileChannels",   fileCh);
    jni_put_string(env, map, "fileFormat",  fileFmt);
    jni_put_long(env, map, "durationMs",    durationMs);
    jni_put_int(env, map, "isLive",         isLive ? 1 : 0);

    jni_put_int(env, map, "dacSampleRate", dacRate);
    jni_put_int(env, map, "dacBitDepth",   dacBits);
    jni_put_int(env, map, "dacChannels",   dacCh);
    jni_put_string(env, map, "dacFormat",  dacFmt);
    jni_put_string(env, map, "dacName",    dacName);

    jni_put_int(env, map, "swrActive", swrActive ? 1 : 0);
    jni_put_int(env, map, "s24Pack",   g_need_s24_3le_pack.load(std::memory_order_acquire) ? 1 : 0);

    // Rates the DAC actually advertised (unique, sorted) — explains unexpected SWR
    if (_lock.owns_lock() && g_output) {
        const std::vector<UsbAudioFormat> *fmts = g_output->getAvailableFormats();
        if (fmts && !fmts->empty()) {
            std::vector<int> rates;
            for (const auto &f: *fmts) {
                if (f.is_dsd) continue;
                if (std::find(rates.begin(), rates.end(), f.sample_rate) == rates.end())
                    rates.push_back(f.sample_rate);
            }
            std::sort(rates.begin(), rates.end());
            std::string list;
            for (size_t i = 0; i < rates.size(); ++i) {
                if (i) list += ", ";
                char buf[24];
                if (rates[i] % 1000 == 0)
                    snprintf(buf, sizeof(buf), "%dk", rates[i] / 1000);
                else
                    snprintf(buf, sizeof(buf), "%.1fk", rates[i] / 1000.0);
                list += buf;
            }
            jni_put_string(env, map, "availableFormats", list);
        }
    }
    {
        DspConfig snap;
        DspChainConfig chainSnap;
        {
            std::lock_guard<std::mutex> dl(g_dsp_mutex);
            snap      = g_dsp_config;
            chainSnap = g_dsp_chain;
        }
        snap.volumePercent = g_pending_volume.load(std::memory_order_relaxed);

        bool bypass = chainSnap.active
                      ? (snap.volumePercent == 100 && !chainSnap.hasActiveNodes())
                      : snap.isBypass();
        jni_put_int(env, map, "dspBypass", bypass ? 1 : 0);
        jni_put_int(env, map, "chainActive", chainSnap.active ? 1 : 0);

        if (chainSnap.active && chainSnap.masterEnabled) {
            std::string chainStr;
            for (size_t i = 0; i < chainSnap.nodes.size(); ++i) {
                if (!chainSnap.nodes[i].enabled) continue;
                if (!chainStr.empty()) chainStr += " → ";
                switch (chainSnap.nodes[i].type) {
                    case DspNodeType::PREAMP:          chainStr += "Preamp"; break;
                    case DspNodeType::PARAMETRIC_EQ:   chainStr += chainSnap.nodes[i].eqProfileName.empty() ? "EQ" : chainSnap.nodes[i].eqProfileName; break;
                    case DspNodeType::SUBSONIC_HPF:    chainStr += "HPF"; break;
                    case DspNodeType::HARMONIC_BASS:   chainStr += "Bass Harmonics"; break;
                    case DspNodeType::SPEAKER_CLARITY: chainStr += "Clarity"; break;
                    case DspNodeType::STEREO_STAGE:    chainStr += "Stereo"; break;
                    case DspNodeType::CROSSFEED:       chainStr += "Crossfeed"; break;
                    case DspNodeType::REVERB:          chainStr += "Reverb"; break;
                    case DspNodeType::TUBE_WARMTH:     chainStr += "Tube"; break;
                    case DspNodeType::LIMITER:         chainStr += "Limiter"; break;
                }
            }
            jni_put_string(env, map, "chainSummary", chainStr);
        }
        jni_put_int(env, map, "volumePercent", snap.volumePercent);
        jni_put_int(env, map, "preampDbX10", (int)std::lround(snap.preampDb * 10.0f));

        jni_put_int(env, map, "eqEnabled", snap.eqEnabled ? 1 : 0);
        jni_put_string(env, map, "eqProfileName", snap.eqProfileName);
        jni_put_int(env, map, "eqBandCount", (int)snap.eqBands.size());

        jni_put_int(env, map, "monoEnabled", snap.monoMode ? 1 : 0);
        jni_put_int(env, map, "balancePct", (int)std::lround(snap.balance * 100.0f));
        jni_put_int(env, map, "stereoWidthPct", (int)std::lround(snap.stereoWidth * 100.0f));
        jni_put_int(env, map, "crossfeedEnabled", snap.crossfeedEnabled ? 1 : 0);
        jni_put_int(env, map, "crossfeedPct", (int)std::lround(snap.crossfeedLevel * 100.0f));
        jni_put_int(env, map, "reverbEnabled", snap.reverbEnabled ? 1 : 0);
        jni_put_int(env, map, "reverbWetPct", (int)std::lround(snap.reverbWet * 100.0f));

        jni_put_int(env, map, "limiterEnabled", snap.limiterEnabled ? 1 : 0);
        jni_put_int(env, map, "limiterThresholdDbX10", (int)std::lround(snap.limiterThresholdDb * 10.0f));
    }

    return map;
}

// ─────────────────────────────────────────────────────────────────────────────
// USB volume helpers
// ─────────────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeSetUsbVolume(
        JNIEnv* env, jobject /*thiz*/,
        jlong handle, jstring jControlName, jstring jChannel, jint volumePercent) {

    std::shared_ptr<AudioOutput> output = find_usb_output(handle);
    if (!output) return JNI_FALSE;
    libusb_device_handle* usbHandle = output->getUsbHandle();
    if (!usbHandle) return JNI_FALSE;

    const char* controlName = env->GetStringUTFChars(jControlName, nullptr);
    const char* channel     = env->GetStringUTFChars(jChannel, nullptr);
    if (!controlName || !channel) {
        if (controlName) env->ReleaseStringUTFChars(jControlName, controlName);
        if (channel)     env->ReleaseStringUTFChars(jChannel, channel);
        return JNI_FALSE;
    }

    uint16_t volumeValue = (uint16_t)((volumePercent * 65535) / 100);
    uint8_t  data[2] = {(uint8_t)(volumeValue & 0xFF), (uint8_t)(volumeValue >> 8)};
    uint16_t value = 0x0200, index = 0x0100;

    if (strcmp(controlName, "Master") == 0) {
        if      (strcmp(channel, "Left")  == 0) value = 0x0202;
        else if (strcmp(channel, "Right") == 0) value = 0x0203;
        else                                     value = 0x0201;
    } else if (strcmp(controlName, "Headphone") == 0) {
        index = 0x0200;
        if      (strcmp(channel, "Left")  == 0) value = 0x0202;
        else if (strcmp(channel, "Right") == 0) value = 0x0203;
        else                                     value = 0x0201;
    } else if (strcmp(controlName, "Speaker") == 0) {
        index = 0x0300; value = 0x0201;
    }

    int ret = libusb_control_transfer(usbHandle,
                                      0x21, 0x01, value, index, data, 2, 1000);

    env->ReleaseStringUTFChars(jControlName, controlName);
    env->ReleaseStringUTFChars(jChannel, channel);
    return (ret == 2) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetUsbVolume(
        JNIEnv* env, jobject /*thiz*/,
        jlong handle, jstring jControlName, jstring jChannel) {

    std::shared_ptr<AudioOutput> output = find_usb_output(handle);
    if (!output) return 0;
    libusb_device_handle* usbHandle = output->getUsbHandle();
    if (!usbHandle) return 0;

    const char* controlName = env->GetStringUTFChars(jControlName, nullptr);
    const char* channel     = env->GetStringUTFChars(jChannel, nullptr);
    if (!controlName || !channel) {
        if (controlName) env->ReleaseStringUTFChars(jControlName, controlName);
        if (channel)     env->ReleaseStringUTFChars(jChannel, channel);
        return 0;
    }

    uint16_t value = 0x0201, index = 0x0100;
    if (strcmp(controlName, "Master") == 0) {
        if      (strcmp(channel, "Left")  == 0) value = 0x0202;
        else if (strcmp(channel, "Right") == 0) value = 0x0203;
    } else if (strcmp(controlName, "Headphone") == 0) {
        index = 0x0200;
        if      (strcmp(channel, "Left")  == 0) value = 0x0202;
        else if (strcmp(channel, "Right") == 0) value = 0x0203;
    } else if (strcmp(controlName, "Speaker") == 0) {
        index = 0x0300; value = 0x0201;
    }

    uint8_t data[2] = {0, 0};
    int ret = libusb_control_transfer(usbHandle,
                                      0xA1, 0x81, value, index, data, 2, 1000);

    env->ReleaseStringUTFChars(jControlName, controlName);
    env->ReleaseStringUTFChars(jChannel, channel);

    if (ret == 2) {
        uint16_t vol = (uint16_t)(data[0] | (data[1] << 8));
        return (int)((vol * 100) / 65535);
    }
    return 50;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeGetUsbVolumeChannels(
        JNIEnv* env, jobject /*thiz*/, jlong handle) {

    std::shared_ptr<AudioOutput> output = find_usb_output(handle);
    if (!output) return nullptr;
    libusb_device_handle* usbHandle = output->getUsbHandle();
    if (!usbHandle) return nullptr;

    auto queryVol = [&](uint16_t wValue, uint16_t wIndex) -> int {
        uint8_t data[2] = {0, 0};
        int r = libusb_control_transfer(usbHandle, 0xA1, 0x81, wValue, wIndex, data, 2, 1000);
        if (r != 2) return 50;
        uint16_t vol = (uint16_t)(data[0] | (data[1] << 8));
        return (int)((vol * 100) / 65535);
    };

    jobject result = jni_new_hashmap(env);
    jobject masterChannels = jni_new_hashmap(env);

    struct { const char* name; uint16_t wValue; } channels[] = {
            {"Left", 0x0202}, {"Right", 0x0203}
    };
    for (auto& ch : channels) {
        int pct = queryVol(ch.wValue, 0x0100);
        jni_put_int(env, masterChannels, ch.name, pct);
    }

    jstring masterKey = env->NewStringUTF("Master");
    env->CallObjectMethod(result, g_HashMap_put, masterKey, masterChannels);
    env->DeleteLocalRef(masterKey);
    env->DeleteLocalRef(masterChannels);

    return result;
}

// ─────────────────────────────────────────────────────────────────────────────
// Test functions
// ─────────────────────────────────────────────────────────────────────────────
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeTestDecodeFile(
        JNIEnv* env, jobject /*thiz*/, jstring jFilePath, jint /*maxSamples*/) {
    const char* filepath = env->GetStringUTFChars(jFilePath, nullptr);
    if (!filepath) return nullptr;

    auto decoder = std::make_unique<AudioDecoder>();
    if (!decoder->openFile(filepath)) {
        env->ReleaseStringUTFChars(jFilePath, filepath);
        return nullptr;
    }

    std::vector<uint8_t> rawAudioData;
    for (int i = 0; i < 5; i++) {
        std::vector<uint8_t> buf;
        if (!decoder->decodePacket(buf)) break;
        rawAudioData.insert(rawAudioData.end(), buf.begin(), buf.end());
    }
    decoder->close();
    env->ReleaseStringUTFChars(jFilePath, filepath);

    if (rawAudioData.empty()) return nullptr;
    jbyteArray result = env->NewByteArray((jsize)rawAudioData.size());
    env->SetByteArrayRegion(result, 0, (jsize)rawAudioData.size(),
                            reinterpret_cast<const jbyte*>(rawAudioData.data()));
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dxrkfuture_usbhuskplayer_Utils_NativeAudioPlayer_nativeDumpRawAudio(
        JNIEnv* env, jobject /*thiz*/, jstring jFilePath, jstring jOutputPath) {
    const char* filepath   = env->GetStringUTFChars(jFilePath, nullptr);
    const char* outputpath = env->GetStringUTFChars(jOutputPath, nullptr);
    if (!filepath || !outputpath) {
        if (filepath)   env->ReleaseStringUTFChars(jFilePath, filepath);
        if (outputpath) env->ReleaseStringUTFChars(jOutputPath, outputpath);
        return JNI_FALSE;
    }

    auto decoder = std::make_unique<AudioDecoder>();
    bool ok = false;
    if (decoder->openFile(filepath)) {
        std::ofstream outFile(outputpath, std::ios::binary);
        if (outFile.is_open()) {
            for (int i = 0; i < 100; i++) {
                std::vector<uint8_t> buf;
                if (!decoder->decodePacket(buf)) break;
                outFile.write(reinterpret_cast<const char*>(buf.data()), (std::streamsize)buf.size());
            }
            ok = true;
        }
        decoder->close();
    }
    env->ReleaseStringUTFChars(jFilePath, filepath);
    env->ReleaseStringUTFChars(jOutputPath, outputpath);
    return ok ? JNI_TRUE : JNI_FALSE;
}