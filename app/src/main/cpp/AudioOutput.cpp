#include "AudioOutput.h"
#include <android/log.h>
#include <algorithm>
#include <cstring>
#include <dlfcn.h>
#include <time.h>
#include "config.h"

#define LOG_TAG "AudioOutput"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)

static constexpr int kFormatChangeSettleMs = 120;

static void aaudio_sleep_ms(long ms) {
    if (ms <= 0) return;
    struct timespec ts;
    ts.tv_sec  = ms / 1000;
    ts.tv_nsec = (ms % 1000) * 1000000L;
    nanosleep(&ts, nullptr);
}

static inline float smooth_fade(float t) {
    if (t <= 0.0f) return 0.0f;
    if (t >= 1.0f) return 1.0f;
    return t * t * (3.0f - 2.0f * t);
}

static inline void scale_aaudio_frame(uint8_t* frame_ptr, int bps, int ch, float scale) {
    if (bps == 4) {
        float* p = reinterpret_cast<float*>(frame_ptr);
        for (int c = 0; c < ch; ++c) p[c] *= scale;
    } else if (bps == 2) {
        int16_t* p = reinterpret_cast<int16_t*>(frame_ptr);
        for (int c = 0; c < ch; ++c) p[c] = (int16_t)((float)p[c] * scale);
    }
}

AudioOutput::AudioOutput()
        : isOpen_(false)
        , currentMode_(OutputMode::MODE_LIBUSB)
{}

AudioOutput::~AudioOutput() {
    close();
}

bool AudioOutput::open(const AudioOutputConfig& config) {
    config_      = config;
    currentMode_.store(config.mode, std::memory_order_release);

    bool result = false;
    switch (currentMode_.load(std::memory_order_acquire)) {
        case OutputMode::MODE_LIBUSB:
            closeAAudio();
            result = openLibUsb();
            break;
        case OutputMode::MODE_AAUDIO:
            closeLibUsb();
            result = openAAudio();
            break;
        default:
            LOGE("Unsupported output mode");
            return false;
    }

    isOpen_.store(result, std::memory_order_release);
    return result;
}

void AudioOutput::close() {
    if (!isOpen_.load(std::memory_order_acquire) && !usbDriver_ && !usbContext_ && !aaudioStream_) return;

    closeLibUsb();
    closeAAudio();
    isOpen_.store(false, std::memory_order_release);
}

void AudioOutput::stopTransfers() {
    if (usbDriver_) {
        usbDriver_->stop();
        LOGD("stopTransfers: USB transfer thread stopped, libusb context kept alive");
    }
    if (aaudioStream_) {
        closeAAudio();
        LOGD("stopTransfers: AAudio stream closed");
    }
    isOpen_.store(false, std::memory_order_release);
}

ssize_t AudioOutput::write(const uint8_t* data, size_t size) {
    if (!isOpen_.load(std::memory_order_acquire)) return -1;

    switch (currentMode_.load(std::memory_order_acquire)) {
        case OutputMode::MODE_LIBUSB:
            return writeLibUsb(data, size);
        case OutputMode::MODE_AAUDIO:
            return writeAAudio(data, size);
        default:
            LOGE("Unsupported output mode in write()");
            return -1;
    }
}

bool AudioOutput::isOpen() const {
    return isOpen_.load(std::memory_order_acquire);
}

void AudioOutput::flushRingBuffer() {
    if (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_LIBUSB && usbDriver_) {
        usbDriver_->flush_ring_buffer();
    } else if (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_AAUDIO) {
        aaudioSeekInterrupt_.store(true, std::memory_order_release);
        aaudioFlushPending_.store(true, std::memory_order_release);
        const int ch = std::max(1, aaudioFormat_.channels);
        const size_t thr = (size_t)std::max(8000, aaudioFormat_.sample_rate)
                           * (size_t)ch * (size_t)std::max(1, aaudioFormat_.bytes_per_sample) * 20 / 1000;
        aaudioPrebufferBytes_.store(thr, std::memory_order_relaxed);
    }
}

void AudioOutput::resetFade() {
    if (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_LIBUSB && usbDriver_) {
        usbDriver_->fade_in_remaining_.store(0, std::memory_order_relaxed);
        usbDriver_->fade_in_total_.store(0, std::memory_order_relaxed);
        usbDriver_->fade_out_remaining_.store(0, std::memory_order_relaxed);
        usbDriver_->fade_out_total_.store(0, std::memory_order_relaxed);
        usbDriver_->flush_ring_buffer();
    } else if (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_AAUDIO) {
        aaudioFadeInRemaining_.store(0, std::memory_order_relaxed);
        aaudioFadeInTotal_.store(0, std::memory_order_relaxed);
        aaudioFadeOutRemaining_.store(0, std::memory_order_relaxed);
        aaudioFadeOutTotal_.store(0, std::memory_order_relaxed);
        flushRingBuffer();
    }
}

void AudioOutput::mute() {
    if (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_LIBUSB && usbDriver_) {
        usbDriver_->mute();
    } else if (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_AAUDIO) {
        muteAAudio();
    }
}

void AudioOutput::drainAndMute() {
    if (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_LIBUSB && usbDriver_) {
        usbDriver_->drain_and_mute();
    } else if (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_AAUDIO) {
        drainAndMuteAAudio();
    }
}

libusb_device_handle* AudioOutput::getUsbHandle() const {
    return usbDriver_ ? usbDriver_->get_handle() : nullptr;
}

const std::vector<UsbAudioFormat>* AudioOutput::getAvailableFormats() const {
    return (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_LIBUSB && usbDriver_)
           ? &usbDriver_->get_available_formats()
           : nullptr;
}

const UsbAudioFormat* AudioOutput::getActualFormat() const {
    if (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_AAUDIO) {
        return (aaudioStream_ && aaudioFormat_.sample_rate > 0) ? &aaudioFormat_ : nullptr;
    }
    if (!usbDriver_) return nullptr;
    const UsbAudioFormat& fmt = usbDriver_->get_current_format();
    return (fmt.sample_rate > 0) ? &fmt : nullptr;
}

bool AudioOutput::setVolume(const std::string& /*device*/, int volumePercent) {
    if (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_LIBUSB && usbDriver_) {
        return usbDriver_->set_volume(volumePercent);
    }
    return false;
}

int AudioOutput::getVolume(const std::string& /*device*/) {
    if (currentMode_.load(std::memory_order_acquire) == OutputMode::MODE_LIBUSB && usbDriver_) {
        return usbDriver_->get_volume();
    }
    return 100;
}

libusb_device_handle* AudioOutput::wrapSysDevice(intptr_t fd) {
    libusb_device_handle* hdl = nullptr;
    int r = libusb_wrap_sys_device(usbContext_, fd, &hdl);
    if (r == 0 && hdl) {
        LOGI("wrapSysDevice: success, handle=%p", hdl);
        return hdl;
    }
    LOGW("wrapSysDevice: failed with %d (%s)", r, libusb_error_name(r));
    return nullptr;
}

// ─────────────────────────────────────────────────────────────────────────────
// LIBUSB path
// ─────────────────────────────────────────────────────────────────────────────

bool AudioOutput::ensureLibUsbDriverOpen(int vid, int pid, int fd, bool useAndroidFd) {
    if (usbContext_ != nullptr &&
        usbDriver_  != nullptr &&
        usbDriver_->get_handle() != nullptr) {
        return true;
    }

    if (usbContext_ != nullptr || usbDriver_ != nullptr) {
        LOGE("ensureLibUsbDriverOpen: stale libusb state — forcing full reinit");
        closeLibUsb();
    }

    libusb_init_option opts = {};
    opts.option = LIBUSB_OPTION_NO_DEVICE_DISCOVERY;

    int ret = libusb_init_context(&usbContext_, &opts, 1);
    if (ret < 0) {
        LOGE("libusb_init_context failed: %s", libusb_error_name(ret));
        usbContext_ = nullptr;
        return false;
    }

    libusb_set_option(usbContext_, LIBUSB_OPTION_LOG_LEVEL, LIBUSB_LOG_LEVEL_DEBUG);
    LOGI("libusb initialised with NO_DEVICE_DISCOVERY");

    usbDriver_.reset(new UsbAudioEnhancedDriver());

    bool opened = usbDriver_->open(usbContext_, vid, pid, fd, useAndroidFd);
    if (!opened) {
        LOGE("UsbAudioEnhancedDriver::open failed");
        usbDriver_.reset();
        libusb_exit(usbContext_);
        usbContext_ = nullptr;
        return false;
    }
    return true;
}

bool AudioOutput::attachLibUsbOnly(int vid, int pid, int fd) {
    if (fd <= 0) return false;
    closeAAudio();
    currentMode_.store(OutputMode::MODE_LIBUSB, std::memory_order_release);
    bool ok = ensureLibUsbDriverOpen(vid, pid, fd, true);
    if (ok) {
        LOGI("attachLibUsbOnly: USB DAC claimed via fd=%d (VID=0x%04X PID=0x%04X)", fd, vid, pid);
    }
    return ok;
}

bool AudioOutput::openLibUsb() {
    bool reusingContext = (usbContext_ != nullptr &&
                           usbDriver_  != nullptr &&
                           usbDriver_->get_handle() != nullptr);

    if (reusingContext) {
        LOGI("openLibUsb: reusing existing libusb context and driver (fd stays valid)");
        goto restart_transfers;
    }

    if (!ensureLibUsbDriverOpen(
            config_.usbParams.vid,
            config_.usbParams.pid,
            config_.usbParams.fd,
            config_.usbParams.useAndroidFd)) {
        return false;
    }

    restart_transfers:
    bool format_switched = false;

    {
        bool want_dsd = false;
        const bool pipe_is_running = reusingContext && usbDriver_->is_running();

        const UsbAudioFormat* fmt = usbDriver_->find_best_format(
                config_.sampleRate, config_.bitsPerSample, want_dsd);

        const UsbAudioFormat& cur = usbDriver_->get_current_format();
        const bool same_format = usbDriver_->is_format_configured() && fmt &&
                                 fmt->alt_setting == cur.alt_setting &&
                                 fmt->sample_rate == cur.sample_rate &&
                                 fmt->bit_depth   == cur.bit_depth &&
                                 fmt->format_type == cur.format_type;

        if (pipe_is_running && same_format) {
            LOGI("openLibUsb: pipe already running, format unchanged (alt=%d, %d Hz)",
                 fmt->alt_setting, fmt->sample_rate);
            usbDriver_->setPrebufferMs(config_.prebufferMs > 0 ? config_.prebufferMs : 40);
            if (usbDriver_->unmute()) {
                return true;
            }
            LOGW("openLibUsb: unmute failed/timed out — stopping ISO pipe to guarantee clean ring buffer");
            usbDriver_->stop();
        }

        if (same_format) {
            LOGI("openLibUsb: device already configured for %s (alt=%d, %d Hz)",
                 fmt->name.c_str(), fmt->alt_setting, fmt->sample_rate);
        } else {
            if (pipe_is_running) {
                LOGI("openLibUsb: format changed while running — stopping ISO pipe before re-negotiating");
                usbDriver_->stop();
            }

            if (!fmt) {
                for (const auto& f : usbDriver_->get_available_formats()) {
                    if (!f.is_dsd) { fmt = &f; break; }
                }
            }

            if (!fmt) {
                LOGE("No usable audio format found on device");
                if (!reusingContext) {
                    usbDriver_.reset();
                    libusb_exit(usbContext_);
                    usbContext_ = nullptr;
                }
                return false;
            }

            if (!usbDriver_->set_audio_format(*fmt)) {
                LOGE("set_audio_format failed");
                if (!reusingContext) {
                    usbDriver_.reset();
                    libusb_exit(usbContext_);
                    usbContext_ = nullptr;
                }
                return false;
            }
            format_switched = true;
        }
    }

    if (config_.bufferMs > 0) {
        usbDriver_->setBufferMs(config_.bufferMs);
    }
    usbDriver_->setPrebufferMs(config_.prebufferMs > 0 ? config_.prebufferMs : 40);

    if (!usbDriver_->setup_transfers()) {
        LOGE("setup_transfers failed");
        if (!reusingContext) {
            usbDriver_.reset();
            libusb_exit(usbContext_);
            usbContext_ = nullptr;
        }
        return false;
    }

    if (!usbDriver_->setup_feedback()) {
        LOGW("setup_feedback failed — continuing without adaptive rate");
    }

    usbDriver_->ensure_hw_unmuted_and_unity();

    if (format_switched) {
        usbDriver_->arm_settle(kFormatChangeSettleMs);
    }
    usbDriver_->start();
    return true;
}

void AudioOutput::closeLibUsb() {
    if (usbDriver_) {
        usbDriver_->stop();
        usbDriver_->close();
        usbDriver_.reset();
    }
    if (usbContext_) {
        libusb_exit(usbContext_);
        usbContext_ = nullptr;
    }
}

ssize_t AudioOutput::writeLibUsb(const uint8_t* data, size_t size) {
    if (!usbDriver_ || !usbDriver_->is_running()) {
        LOGE("writeLibUsb: driver not running");
        return -1;
    }
    return usbDriver_->push_audio_blocking(data, size);
}

// ─────────────────────────────────────────────────────────────────────────────
// AAudio path (Динамики / Bluetooth / системный вывод)
// ─────────────────────────────────────────────────────────────────────────────

using FnAAudioBuilderSetInt = void (*)(AAudioStreamBuilder*, int32_t);
using FnAAudioStreamGetInt  = int32_t (*)(AAudioStream*);

static void configureAAudioMusicMetadata(AAudioStreamBuilder* builder) {
    if (auto fn = reinterpret_cast<FnAAudioBuilderSetInt>(
            dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setUsage"))) {
        fn(builder, 1 /* AAUDIO_USAGE_MEDIA */);
    }
    if (auto fn = reinterpret_cast<FnAAudioBuilderSetInt>(
            dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setContentType"))) {
        fn(builder, 2 /* AAUDIO_CONTENT_TYPE_MUSIC */);
    }
    if (auto fn = reinterpret_cast<FnAAudioBuilderSetInt>(
            dlsym(RTLD_DEFAULT, "AAudioStreamBuilder_setSessionId"))) {
        fn(builder, 0 /* AAUDIO_SESSION_ID_ALLOCATE */);
    }
}

bool AudioOutput::createAAudioStream(int reqRate, int reqCh, aaudio_format_t reqFmt) {

    AAudioStreamBuilder* builder = nullptr;
    aaudio_result_t r = AAudio_createStreamBuilder(&builder);
    if (r != AAUDIO_OK || !builder) {
        LOGE("AAudio_createStreamBuilder failed: %s", AAudio_convertResultToText(r));
        return false;
    }

    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    configureAAudioMusicMetadata(builder);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_NONE);
    AAudioStreamBuilder_setSampleRate(builder, reqRate);
    AAudioStreamBuilder_setChannelCount(builder, reqCh);
    AAudioStreamBuilder_setFormat(builder, reqFmt);
    AAudioStreamBuilder_setDataCallback(builder, aaudioDataCallback, this);
    AAudioStreamBuilder_setErrorCallback(builder, aaudioErrorCallback, this);

    r = AAudioStreamBuilder_openStream(builder, &aaudioStream_);
    if (r != AAUDIO_OK && reqFmt == AAUDIO_FORMAT_PCM_FLOAT) {
        LOGW("AAudio float stream failed (%s), falling back to PCM_I16",
             AAudio_convertResultToText(r));
        AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
        r = AAudioStreamBuilder_openStream(builder, &aaudioStream_);
    }
    if (r != AAUDIO_OK && reqRate != AAUDIO_UNSPECIFIED) {
        LOGW("AAudio rate %d failed (%s), falling back to device native rate",
             reqRate, AAudio_convertResultToText(r));
        AAudioStreamBuilder_setSampleRate(builder, AAUDIO_UNSPECIFIED);
        r = AAudioStreamBuilder_openStream(builder, &aaudioStream_);
    }

    AAudioStreamBuilder_delete(builder);

    if (r != AAUDIO_OK || !aaudioStream_) {
        LOGE("AAudioStreamBuilder_openStream failed: %s", AAudio_convertResultToText(r));
        aaudioStream_ = nullptr;
        return false;
    }

    int actualRate = AAudioStream_getSampleRate(aaudioStream_);
    int actualCh   = AAudioStream_getChannelCount(aaudioStream_);
    aaudio_format_t actualFmt = AAudioStream_getFormat(aaudioStream_);

    aaudioFormat_ = {};
    aaudioFormat_.sample_rate = (actualRate > 0) ? actualRate : 48000;
    aaudioFormat_.channels    = (actualCh > 0) ? actualCh : 2;
    aaudioFormat_.is_dsd      = false;
    if (actualFmt == AAUDIO_FORMAT_PCM_FLOAT) {
        aaudioFormat_.format_type      = UsbAudioFormatType::PCM_F32;
        aaudioFormat_.bytes_per_sample = 4;
        aaudioFormat_.bit_depth        = 32;
        aaudioFormat_.name             = "Android Audio (Float32)";
    } else {
        aaudioFormat_.format_type      = UsbAudioFormatType::PCM_S16_LE;
        aaudioFormat_.bytes_per_sample = 2;
        aaudioFormat_.bit_depth        = 16;
        aaudioFormat_.name             = "Android Audio (PCM16)";
    }

    aaudioDeviceId_.store(AAudioStream_getDeviceId(aaudioStream_), std::memory_order_release);
    int sessId = 0;
    if (auto fn = reinterpret_cast<FnAAudioStreamGetInt>(
            dlsym(RTLD_DEFAULT, "AAudioStream_getSessionId"))) {
        sessId = fn(aaudioStream_);
    }
    aaudioSessionId_.store(sessId, std::memory_order_release);

    return true;
}

void AudioOutput::initAAudioRingAndFade() {
    int bufMs = (config_.bufferMs > 0) ? std::max(50, std::min(4000, config_.bufferMs)) : 500;
    const size_t frameBytes = (size_t)aaudioFormat_.bytes_per_sample * (size_t)aaudioFormat_.channels;
    const uint64_t raw64 = (uint64_t)aaudioFormat_.sample_rate * (uint64_t)frameBytes * (uint64_t)bufMs / 1000ULL;
    const size_t raw = (size_t)std::min<uint64_t>(raw64, 64ULL * 1024ULL * 1024ULL);
    const size_t block = frameBytes * 256;
    const size_t ringSz = ((raw + block - 1) / block) * block;
    // Вызывается только до старта AAudio-потока или после AAudioStream_requestStop/close.
    aaudioRingBuf_ = std::make_unique<AudioRingBuffer>(ringSz);

    aaudioMuted_.store(false, std::memory_order_relaxed);
    aaudioFlushPending_.store(false, std::memory_order_relaxed);
    aaudioSeekInterrupt_.store(false, std::memory_order_relaxed);
    aaudioDisconnected_.store(false, std::memory_order_relaxed);
    aaudioAudible_.store(false, std::memory_order_relaxed);

    int fadeSamples = std::max(1024, aaudioFormat_.sample_rate / 30);
    aaudioFadeInRemaining_.store(fadeSamples, std::memory_order_relaxed);
    aaudioFadeInTotal_.store(fadeSamples, std::memory_order_relaxed);
    aaudioFadeOutRemaining_.store(0, std::memory_order_relaxed);
    aaudioFadeOutTotal_.store(0, std::memory_order_relaxed);

    int prebufMs = (config_.prebufferMs > 0) ? std::max(20, std::min(1500, config_.prebufferMs)) : 20;
    const uint64_t pre64 = (uint64_t)aaudioFormat_.sample_rate * (uint64_t)frameBytes * (uint64_t)prebufMs / 1000ULL;
    aaudioPrebufferBytes_.store((size_t)std::min<uint64_t>(pre64, 16ULL * 1024ULL * 1024ULL), std::memory_order_relaxed);
}

bool AudioOutput::openAAudio() {
    int reqCh = (config_.channels > 0) ? std::min(config_.channels, 2) : 2;

    if (aaudioStream_ != nullptr &&
        !aaudioDisconnected_.load(std::memory_order_acquire) &&
        aaudioRunning_.load(std::memory_order_acquire) &&
        aaudioFormat_.sample_rate > 0 &&
        aaudioFormat_.channels == reqCh)
    {
        LOGI("openAAudio: reusing live AAudio stream (%d Hz, %dch)",
             aaudioFormat_.sample_rate, reqCh);
        if (unmuteAAudio()) {
            return true;
        }
        LOGW("openAAudio: unmute/flush timed out — recreating AAudio stream to guarantee clean buffer");
    }

    closeAAudio();

    if (!createAAudioStream(AAUDIO_UNSPECIFIED, reqCh, AAUDIO_FORMAT_PCM_FLOAT)) {
        return false;
    }

    initAAudioRingAndFade();
    aaudioFormatChanged_.store(false, std::memory_order_relaxed);

    aaudioRunning_.store(true, std::memory_order_release);
    aaudio_result_t sr = AAudioStream_requestStart(aaudioStream_);
    if (sr != AAUDIO_OK) {
        LOGE("AAudioStream_requestStart failed: %s", AAudio_convertResultToText(sr));
        closeAAudio();
        return false;
    }

    LOGI("AAudio stream started: %d Hz, %dch, %s",
         aaudioFormat_.sample_rate, aaudioFormat_.channels,
         aaudioFormat_.name.c_str());
    return true;
}

bool AudioOutput::reopenAAudioOnRouteChange() {
    LOGI("AAudio route changed — attempting seamless stream reopen");
    int savedRate = aaudioFormat_.sample_rate;
    int savedCh   = aaudioFormat_.channels;
    UsbAudioFormatType savedType = aaudioFormat_.format_type;
    aaudio_format_t savedFmt = (savedType == UsbAudioFormatType::PCM_F32)
                               ? AAUDIO_FORMAT_PCM_FLOAT
                               : AAUDIO_FORMAT_PCM_I16;

    if (aaudioStream_) {
        AAudioStream_requestStop(aaudioStream_);
        AAudioStream_close(aaudioStream_);
        aaudioStream_ = nullptr;
    }
    aaudioDisconnected_.store(false, std::memory_order_release);

    if (!createAAudioStream(savedRate, savedCh, savedFmt)) {
        return false;
    }

    if (aaudioFormat_.sample_rate != savedRate ||
        aaudioFormat_.channels != savedCh ||
        aaudioFormat_.format_type != savedType) {
        LOGI("AAudio new route changed format (%d Hz/%dch -> %d Hz/%dch) — reinitializing ring",
             savedRate, savedCh, aaudioFormat_.sample_rate, aaudioFormat_.channels);
        initAAudioRingAndFade();
        aaudioFormatChanged_.store(true, std::memory_order_release);
    }

    aaudioRunning_.store(true, std::memory_order_release);
    aaudio_result_t sr = AAudioStream_requestStart(aaudioStream_);
    if (sr != AAUDIO_OK) {
        LOGE("AAudioStream_requestStart on route change failed: %s",
             AAudio_convertResultToText(sr));
        closeAAudio();
        return false;
    }
    return true;
}

void AudioOutput::closeAAudio() {
    aaudioRunning_.store(false, std::memory_order_release);
    if (aaudioStream_) {
        AAudioStream_requestStop(aaudioStream_);
        AAudioStream_close(aaudioStream_);
        aaudioStream_ = nullptr;
    }
    aaudioRingBuf_.reset();
    aaudioFormat_ = {};

    aaudioDeviceId_.store(0, std::memory_order_release);
    aaudioSessionId_.store(0, std::memory_order_release);

    aaudioDisconnected_.store(false, std::memory_order_relaxed);
    aaudioMuted_.store(false, std::memory_order_relaxed);
    aaudioSeekInterrupt_.store(false, std::memory_order_relaxed);
    aaudioFlushPending_.store(false, std::memory_order_relaxed);
    aaudioFormatChanged_.store(false, std::memory_order_relaxed);
}

void AudioOutput::muteAAudio() {
    if (!aaudioRunning_.load(std::memory_order_relaxed)) return;
    if (aaudioMuted_.load(std::memory_order_relaxed)) return;

    int fadeSamples = std::max(512, aaudioFormat_.sample_rate / 40);
    aaudioFadeOutRemaining_.store(fadeSamples, std::memory_order_relaxed);
    aaudioFadeOutTotal_.store(fadeSamples, std::memory_order_relaxed);
    aaudioMuted_.store(true, std::memory_order_release);
    aaudioSeekInterrupt_.store(true, std::memory_order_release);
}

bool AudioOutput::unmuteAAudio() {
    if (!aaudioRunning_.load(std::memory_order_relaxed)) return false;

    for (int i = 0; i < 40; ++i) {
        if (aaudioFadeOutRemaining_.load(std::memory_order_relaxed) <= 0) break;
        aaudio_sleep_ms(1);
    }
    // Сбрасываем буфер через SPSC-флаг на стороне аудио-колбэка без мьютекса.
    aaudioFlushPending_.store(true, std::memory_order_release);
    for (int i = 0; i < 150; ++i) {
        if (!aaudioFlushPending_.load(std::memory_order_acquire)) {
            break;
        }
        if (!aaudioRunning_.load(std::memory_order_acquire) ||
            aaudioDisconnected_.load(std::memory_order_acquire)) {
            return false;
        }
        aaudio_sleep_ms(1);
    }
    if (aaudioFlushPending_.load(std::memory_order_acquire)) {
        LOGW("unmuteAAudio: timed out waiting for AAudio callback to flush ring buffer");
        return false;
    }

    aaudioFadeOutRemaining_.store(0, std::memory_order_relaxed);
    aaudioFadeOutTotal_.store(0, std::memory_order_relaxed);
    aaudioSeekInterrupt_.store(false, std::memory_order_release);
    aaudioFlushPending_.store(false, std::memory_order_release);
    aaudioAudible_.store(false, std::memory_order_relaxed);
    aaudioMuted_.store(false, std::memory_order_release);

    int fadeSamples = std::max(1024, aaudioFormat_.sample_rate / 30);
    aaudioFadeInRemaining_.store(fadeSamples, std::memory_order_relaxed);
    aaudioFadeInTotal_.store(fadeSamples, std::memory_order_relaxed);

    const size_t frameBytes = (size_t)std::max(1, aaudioFormat_.bytes_per_sample)
                              * (size_t)std::max(1, aaudioFormat_.channels);
    aaudioPrebufferBytes_.store(
            (size_t)std::max(8000, aaudioFormat_.sample_rate) * frameBytes * 20 / 1000,
            std::memory_order_relaxed);
    return true;
}

void AudioOutput::drainAndMuteAAudio() {
    if (!aaudioRunning_.load(std::memory_order_acquire)) return;
    const size_t frameBytes = (size_t)std::max(1, aaudioFormat_.bytes_per_sample)
                              * (size_t)std::max(1, aaudioFormat_.channels);
    const size_t fadeBytes = (size_t)(std::max(8000, aaudioFormat_.sample_rate) / 35) * frameBytes;

    int waited = 0;
    while (aaudioRunning_.load(std::memory_order_acquire) &&
           !aaudioSeekInterrupt_.load(std::memory_order_acquire) &&
           waited < 1500)
    {
        if (!aaudioRingBuf_) return;
        size_t buffered = aaudioRingBuf_->size();
        if (buffered <= fadeBytes) break;
        aaudio_sleep_ms(5);
        waited += 5;
    }
    muteAAudio();
}

ssize_t AudioOutput::writeAAudio(const uint8_t* data, size_t size) {
    if (!data || size == 0) return 0;

    size_t written = 0;
    while (written < size) {
        if (aaudioDisconnected_.load(std::memory_order_acquire)) {
            if (!reopenAAudioOnRouteChange()) {
                return -1;
            }
            if (aaudioFormatChanged_.load(std::memory_order_acquire)) {
                return (ssize_t)size;
            }
        }
        if (!aaudioRunning_.load(std::memory_order_acquire)) {
            return -1;
        }
        if (aaudioSeekInterrupt_.load(std::memory_order_acquire)) {
            return (ssize_t)size;
        }
        size_t pushed = aaudioRingBuf_
                        ? aaudioRingBuf_->write(data + written, size - written)
                        : 0;
        written += pushed;
        if (written < size) {
            struct timespec ts = {0, 8000000L};
            nanosleep(&ts, nullptr);
        }
    }
    return (ssize_t)written;
}

aaudio_data_callback_result_t AudioOutput::aaudioDataCallback(
        AAudioStream* /*stream*/, void* userData, void* audioData, int32_t numFrames)
{
    auto* self = static_cast<AudioOutput*>(userData);
    if (!self || !audioData || numFrames <= 0) return AAUDIO_CALLBACK_RESULT_STOP;

    const int ch  = std::max(1, self->aaudioFormat_.channels);
    const int bps = std::max(1, self->aaudioFormat_.bytes_per_sample);
    const size_t frameBytes = (size_t)ch * (size_t)bps;
    const size_t totalBytes = (size_t)numFrames * frameBytes;
    uint8_t* out = static_cast<uint8_t*>(audioData);

    if (!self->aaudioRunning_.load(std::memory_order_acquire)) {
        std::memset(out, 0, totalBytes);
        return AAUDIO_CALLBACK_RESULT_STOP;
    }

    if (self->aaudioFlushPending_.exchange(false, std::memory_order_acq_rel)) {
        self->aaudioSeekInterrupt_.store(false, std::memory_order_release);
        if (self->aaudioRingBuf_) self->aaudioRingBuf_->reset();
        self->aaudioAudible_.store(false, std::memory_order_relaxed);
        std::memset(out, 0, totalBytes);
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }

    if (self->aaudioMuted_.load(std::memory_order_relaxed)) {
        if (self->aaudioFadeOutRemaining_.load(std::memory_order_relaxed) == 0) {
            self->aaudioAudible_.store(false, std::memory_order_relaxed);
            std::memset(out, 0, totalBytes);
            return AAUDIO_CALLBACK_RESULT_CONTINUE;
        }
    }

    size_t got = 0;
    size_t prebuf = self->aaudioPrebufferBytes_.load(std::memory_order_relaxed);
    if (prebuf > 0 && self->aaudioRingBuf_) {
        if (self->aaudioRingBuf_->size() < prebuf) {
            std::memset(out, 0, totalBytes);
            return AAUDIO_CALLBACK_RESULT_CONTINUE;
        }
        self->aaudioPrebufferBytes_.store(0, std::memory_order_relaxed);
    }

    if (self->aaudioRingBuf_) {
        got = self->aaudioRingBuf_->read(out, totalBytes);
    }
    if (got < totalBytes) {
        std::memset(out + got, 0, totalBytes - got);
    }
    const int framesGot = (got > 0) ? (int)(got / frameBytes) : 0;

    int foLeft  = self->aaudioFadeOutRemaining_.load(std::memory_order_relaxed);
    int foTotal = self->aaudioFadeOutTotal_.load(std::memory_order_relaxed);
    if (foLeft > 0) {
        if (framesGot == 0 || foTotal <= 0) {
            self->aaudioFadeOutRemaining_.store(0, std::memory_order_relaxed);
            std::memset(out, 0, totalBytes);
            return AAUDIO_CALLBACK_RESULT_CONTINUE;
        }
        int apply = std::min(foLeft, framesGot);
        int base  = foTotal - foLeft;
        float inv = 1.0f / (float)foTotal;
        for (int i = 0; i < apply; ++i) {
            float sc = 1.0f - smooth_fade((float)(base + i) * inv);
            scale_aaudio_frame(out + (size_t)i * frameBytes, bps, ch, sc);
        }
        if (apply < numFrames) {
            std::memset(out + (size_t)apply * frameBytes, 0,
                        totalBytes - (size_t)apply * frameBytes);
        }
        int leftAfter = foLeft - apply;
        self->aaudioFadeOutRemaining_.store(std::max(0, leftAfter), std::memory_order_relaxed);
    }

    int fiLeft  = self->aaudioFadeInRemaining_.load(std::memory_order_relaxed);
    int fiTotal = self->aaudioFadeInTotal_.load(std::memory_order_relaxed);
    if (fiLeft > 0 && framesGot > 0 && foLeft == 0 && fiTotal > 0) {
        int apply = std::min(fiLeft, framesGot);
        int base  = fiTotal - fiLeft;
        float inv = 1.0f / (float)fiTotal;
        for (int i = 0; i < apply; ++i) {
            float sc = smooth_fade((float)(base + i) * inv);
            scale_aaudio_frame(out + (size_t)i * frameBytes, bps, ch, sc);
        }
        self->aaudioFadeInRemaining_.store(std::max(0, fiLeft - apply), std::memory_order_relaxed);
    }

    if (got > 0 && self->aaudioFadeInRemaining_.load(std::memory_order_relaxed) <= 0) {
        self->aaudioAudible_.store(true, std::memory_order_relaxed);
    }

    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

void AudioOutput::aaudioErrorCallback(
        AAudioStream* /*stream*/, void* userData, aaudio_result_t error)
{
    auto* self = static_cast<AudioOutput*>(userData);
    LOGW("AAudio errorCallback: %s", AAudio_convertResultToText(error));
    if (self && error == AAUDIO_ERROR_DISCONNECTED) {
        self->aaudioDisconnected_.store(true, std::memory_order_release);
    }
}