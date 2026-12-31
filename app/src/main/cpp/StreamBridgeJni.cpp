#include "StreamBridgeJni.h"
#include <android/log.h>
#include <algorithm>
#include <cstring>
#include <vector>

#define LOG_TAG "StreamBridgeJni"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)

namespace {
JavaVM*   g_jvm               = nullptr;
jclass    g_bridgeClass       = nullptr;
jmethodID g_openStream        = nullptr;
jmethodID g_isSeekable        = nullptr;
jmethodID g_readStream        = nullptr;
jmethodID g_seekStream        = nullptr;
jmethodID g_abortStream       = nullptr;
jmethodID g_closeStream       = nullptr;
jmethodID g_onMetadata        = nullptr;

class JniEnvScope {
public:
    JniEnvScope() {
        if (!g_jvm) return;
        jint status = g_jvm->GetEnv(reinterpret_cast<void**>(&env_), JNI_VERSION_1_6);
        if (status == JNI_EDETACHED) {
            if (g_jvm->AttachCurrentThread(&env_, nullptr) == JNI_OK) {
                attached_ = true;
            } else {
                env_ = nullptr;
            }
        } else if (status != JNI_OK) {
            env_ = nullptr;
        }
    }

    ~JniEnvScope() {
        if (attached_ && g_jvm) {
            g_jvm->DetachCurrentThread();
        }
    }

    JNIEnv* get() const { return env_; }

private:
    JNIEnv* env_ = nullptr;
    bool attached_ = false;
};

jstring new_utf_safe(JNIEnv* env, const std::string& s) {
    return jni_utf8_to_jstring(env, s.c_str());
}
} // namespace

jstring jni_utf8_to_jstring(JNIEnv* env, const char* str) {
    if (!env || !str) return nullptr;
    std::vector<jchar> utf16;
    const unsigned char* p = reinterpret_cast<const unsigned char*>(str);
    while (*p) {
        unsigned char b0 = *p++;
        if (b0 < 0x80) {
            utf16.push_back(static_cast<jchar>(b0));
        } else if ((b0 & 0xE0) == 0xC0) {
            unsigned char b1 = p[0];
            if ((b1 & 0xC0) == 0x80) {
                ++p;
                uint32_t cp = ((b0 & 0x1Fu) << 6) | (b1 & 0x3Fu);
                utf16.push_back(cp >= 0x80u ? static_cast<jchar>(cp) : static_cast<jchar>(0xFFFD));
            } else {
                utf16.push_back(static_cast<jchar>(0xFFFD));
            }
        } else if ((b0 & 0xF0) == 0xE0) {
            unsigned char b1 = p[0];
            unsigned char b2 = (b1 != 0) ? p[1] : 0;
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80) {
                p += 2;
                uint32_t cp = ((b0 & 0x0Fu) << 12) | ((b1 & 0x3Fu) << 6) | (b2 & 0x3Fu);
                if (cp >= 0x800u && (cp < 0xD800u || cp > 0xDFFFu)) {
                    utf16.push_back(static_cast<jchar>(cp));
                } else {
                    utf16.push_back(static_cast<jchar>(0xFFFD));
                }
            } else {
                utf16.push_back(static_cast<jchar>(0xFFFD));
            }
        } else if ((b0 & 0xF8) == 0xF0) {
            unsigned char b1 = p[0];
            unsigned char b2 = (b1 != 0) ? p[1] : 0;
            unsigned char b3 = (b2 != 0) ? p[2] : 0;
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80 && (b3 & 0xC0) == 0x80) {
                p += 3;
                uint32_t cp = ((b0 & 0x07u) << 18) | ((b1 & 0x3Fu) << 12) |
                              ((b2 & 0x3Fu) << 6) | (b3 & 0x3Fu);
                if (cp >= 0x10000u && cp <= 0x10FFFFu) {
                    uint32_t u = cp - 0x10000u;
                    utf16.push_back(static_cast<jchar>(0xD800u + (u >> 10)));
                    utf16.push_back(static_cast<jchar>(0xDC00u + (u & 0x3FFu)));
                } else {
                    utf16.push_back(static_cast<jchar>(0xFFFD));
                }
            } else {
                utf16.push_back(static_cast<jchar>(0xFFFD));
            }
        } else {
            utf16.push_back(static_cast<jchar>(0xFFFD));
        }
    }

    jstring js = env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
    if (!js && env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    return js;
}

std::string redact_url_for_log(const std::string& raw) {
    size_t schemePos = raw.find("://");
    if (schemePos == std::string::npos) return raw;
    size_t authStart = schemePos + 3;
    size_t pathStart = raw.find_first_of("/?#", authStart);
    size_t atPos = raw.find('@', authStart);
    std::string out;
    if (atPos != std::string::npos && (pathStart == std::string::npos || atPos < pathStart)) {
        out = raw.substr(0, authStart) + "***@" + raw.substr(atPos + 1);
    } else {
        out = raw;
    }
    size_t qPos = out.find('?', authStart);
    if (qPos != std::string::npos) {
        out.replace(qPos, out.size() - qPos, "?<redacted>");
    }
    return out;
}

void stream_jni_init(JavaVM* vm, JNIEnv* env) {
    g_jvm = vm;
    if (!env) return;

    jclass localCls = env->FindClass("com/dxrkfuture/usbhuskplayer/streaming/NetworkStreamBridge");
    if (!localCls) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        LOGE("Failed to find NetworkStreamBridge class");
        return;
    }

    g_bridgeClass = static_cast<jclass>(env->NewGlobalRef(localCls));
    env->DeleteLocalRef(localCls);
    if (!g_bridgeClass) return;

    g_openStream  = env->GetStaticMethodID(g_bridgeClass, "openStream", "(Ljava/lang/String;)J");
    g_isSeekable  = env->GetStaticMethodID(g_bridgeClass, "isStreamSeekable", "(J)Z");
    g_readStream  = env->GetStaticMethodID(g_bridgeClass, "readStream", "(JLjava/nio/ByteBuffer;I)I");
    g_seekStream  = env->GetStaticMethodID(g_bridgeClass, "seekStream", "(JJI)J");
    g_abortStream = env->GetStaticMethodID(g_bridgeClass, "abortStream", "(J)V");
    g_closeStream = env->GetStaticMethodID(g_bridgeClass, "closeStream", "(J)V");
    g_onMetadata  = env->GetStaticMethodID(g_bridgeClass, "onNativeStreamMetadata", "(Ljava/lang/String;Ljava/lang/String;)V");

    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        LOGE("Failed to resolve NetworkStreamBridge static methods");
        stream_jni_shutdown(env);
    }
}

void stream_jni_shutdown(JNIEnv* env) {
    if (g_bridgeClass && env) {
        env->DeleteGlobalRef(g_bridgeClass);
    }
    g_bridgeClass = nullptr;
    g_openStream = g_isSeekable = g_readStream = g_seekStream = g_abortStream = g_closeStream = g_onMetadata = nullptr;
}

int64_t stream_open(const std::string& url) {
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_openStream) return -1;

    jstring jUrl = new_utf_safe(env, url);
    if (!jUrl) return -1;

    jlong handle = env->CallStaticLongMethod(g_bridgeClass, g_openStream, jUrl);
    env->DeleteLocalRef(jUrl);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -1;
    }
    return static_cast<int64_t>(handle);
}

bool stream_is_seekable(int64_t handle) {
    if (handle <= 0) return false;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_isSeekable) return false;

    jboolean res = env->CallStaticBooleanMethod(g_bridgeClass, g_isSeekable, static_cast<jlong>(handle));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    return res == JNI_TRUE;
}

int stream_read(int64_t handle, uint8_t* dst, int size) {
    if (handle <= 0 || !dst || size <= 0) return -1;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_readStream) return -1;

    jobject jBuf = env->NewDirectByteBuffer(dst, static_cast<jlong>(size));
    if (!jBuf) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return -1;
    }

    jint n = env->CallStaticIntMethod(g_bridgeClass, g_readStream, static_cast<jlong>(handle), jBuf, static_cast<jint>(size));
    env->DeleteLocalRef(jBuf);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -1;
    }

    if (n > 0) {
        return static_cast<int>(std::min<jint>(n, static_cast<jint>(size)));
    }
    return static_cast<int>(n);
}

int64_t stream_seek(int64_t handle, int64_t offset, int whence) {
    if (handle <= 0) return -1;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_seekStream) return -1;

    jlong res = env->CallStaticLongMethod(
            g_bridgeClass, g_seekStream,
            static_cast<jlong>(handle),
            static_cast<jlong>(offset),
            static_cast<jint>(whence));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -1;
    }
    return static_cast<int64_t>(res);
}

void stream_abort(int64_t handle) {
    if (handle <= 0) return;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_abortStream) return;

    env->CallStaticVoidMethod(g_bridgeClass, g_abortStream, static_cast<jlong>(handle));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}

void stream_close(int64_t handle) {
    if (handle <= 0) return;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_closeStream) return;

    env->CallStaticVoidMethod(g_bridgeClass, g_closeStream, static_cast<jlong>(handle));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}

void stream_emit_metadata(const std::string& title, const std::string& artist) {
    if (title.empty() && artist.empty()) return;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_onMetadata) return;

    jstring jTitle = new_utf_safe(env, title);
    jstring jArtist = new_utf_safe(env, artist);
    if (!jTitle || !jArtist) {
        if (jTitle) env->DeleteLocalRef(jTitle);
        if (jArtist) env->DeleteLocalRef(jArtist);
        return;
    }
    env->CallStaticVoidMethod(g_bridgeClass, g_onMetadata, jTitle, jArtist);
    env->DeleteLocalRef(jTitle);
    env->DeleteLocalRef(jArtist);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}
