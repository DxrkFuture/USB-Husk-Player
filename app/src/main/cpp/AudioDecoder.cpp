#include "AudioDecoder.h"
#include "AudioMetadata.h"
#include "StreamBridgeJni.h"
#include <algorithm>
#include <cctype>
#include <cstring>
#include <android/log.h>

extern "C" {
#include <libavutil/dict.h>
}

#define LOG_TAG "AudioDecoder"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGD(...) ((void)0)

namespace {
bool startsWithIgnoreCase(const std::string& s, const char* prefix) {
    size_t n = std::strlen(prefix);
    if (s.size() < n) return false;
    for (size_t i = 0; i < n; ++i) {
        if (std::tolower(static_cast<unsigned char>(s[i])) !=
            std::tolower(static_cast<unsigned char>(prefix[i]))) {
            return false;
        }
    }
    return true;
}

std::string extractProbeFilenameHint(const std::string& url) {
    std::string noQuery = url.substr(0, url.find('?'));
    size_t slash = noQuery.find_last_of('/');
    if (slash == std::string::npos || slash + 1 >= noQuery.size()) {
        return "";
    }
    std::string tail = noQuery.substr(slash + 1);
    if (tail.find('.') == std::string::npos) {
        return "";
    }
    return tail;
}

std::string getDictValueCI(AVDictionary* dict, const char* key) {
    if (!dict) return "";
    AVDictionaryEntry* entry = av_dict_get(dict, key, nullptr, 0);
    if (entry && entry->value) return std::string(entry->value);
    return "";
}
} // namespace

AudioDecoder::AudioDecoder() : formatCtx_(nullptr), avioCtx_(nullptr), codecCtx_(nullptr),
                               packet_(nullptr), frame_(nullptr), swrCtx_(nullptr),
                               audioStreamIndex_(-1), currentPts_(0) {}

AudioDecoder::~AudioDecoder() {
    close();
}

bool AudioDecoder::isNetworkUrl(const std::string& filepath) {
    return startsWithIgnoreCase(filepath, "http://") ||
           startsWithIgnoreCase(filepath, "https://") ||
           startsWithIgnoreCase(filepath, "ftp://");
}

void AudioDecoder::abortStream() {
    int64_t handle = streamHandle_.load(std::memory_order_acquire);
    if (handle > 0) {
        stream_abort(handle);
    }
}

int AudioDecoder::avioReadPacket(void* opaque, uint8_t* buf, int bufSize) {
    auto* self = static_cast<AudioDecoder*>(opaque);
    if (!self) return AVERROR(EINVAL);
    int64_t handle = self->streamHandle_.load(std::memory_order_acquire);
    if (handle <= 0) return AVERROR_EOF;

    int n = stream_read(handle, buf, bufSize);
    if (n > 0) return n;
    if (n == 0) return AVERROR_EOF;
    return AVERROR(EIO);
}

int64_t AudioDecoder::avioSeek(void* opaque, int64_t offset, int whence) {
    auto* self = static_cast<AudioDecoder*>(opaque);
    if (!self) return -1;
    int64_t handle = self->streamHandle_.load(std::memory_order_acquire);
    if (handle <= 0) return -1;
    return stream_seek(handle, offset, whence);
}

bool AudioDecoder::openFile(const std::string& filepath) {
    close();

    const bool net = isNetworkUrl(filepath);
    isNetworkStream_ = net;

    if (net) {
        int64_t handle = stream_open(filepath);
        if (handle <= 0) {
            LOGE("Cannot open network stream: %s", redact_url_for_log(filepath).c_str());
            close();
            return false;
        }
        streamHandle_.store(handle, std::memory_order_release);

        formatCtx_ = avformat_alloc_context();
        if (!formatCtx_) {
            LOGE("Cannot allocate AVFormatContext");
            close();
            return false;
        }

        constexpr int kAvioBufferSize = 64 * 1024;
        auto* avioBuf = static_cast<uint8_t*>(av_malloc(kAvioBufferSize));
        if (!avioBuf) {
            LOGE("Cannot allocate AVIO buffer");
            close();
            return false;
        }

        avioCtx_ = avio_alloc_context(
                avioBuf, kAvioBufferSize, 0, this,
                &AudioDecoder::avioReadPacket, nullptr, &AudioDecoder::avioSeek);
        if (!avioCtx_) {
            av_free(avioBuf);
            LOGE("Cannot allocate AVIOContext");
            close();
            return false;
        }
        avioCtx_->seekable = stream_is_seekable(handle) ? AVIO_SEEKABLE_NORMAL : 0;
        formatCtx_->pb = avioCtx_;
        formatCtx_->flags |= AVFMT_FLAG_CUSTOM_IO;

        AVDictionary* opts = nullptr;
        av_dict_set(&opts, "icy", "1", 0);
        av_dict_set(&opts, "rw_timeout", "5000000", 0);
        av_dict_set(&opts, "reconnect", "1", 0);
        av_dict_set(&opts, "reconnect_streamed", "1", 0);
        av_dict_set(&opts, "reconnect_delay_max", "5", 0);

        std::string hint = extractProbeFilenameHint(filepath);
        const char* hintPtr = hint.empty() ? nullptr : hint.c_str();
        int openRet = avformat_open_input(&formatCtx_, hintPtr, nullptr, &opts);
        av_dict_free(&opts);

        if (openRet < 0) {
            LOGE("Cannot open network stream input (%s): %s",
                 av_err2str(openRet), redact_url_for_log(filepath).c_str());
            close();
            return false;
        }
    } else {
        if (avformat_open_input(&formatCtx_, filepath.c_str(), nullptr, nullptr) < 0) {
            LOGE("Cannot open file: %s", filepath.c_str());
            return false;
        }
    }

    if (avformat_find_stream_info(formatCtx_, nullptr) < 0) {
        LOGE("Cannot find stream info");
        close();
        return false;
    }

    for (unsigned int i = 0; i < formatCtx_->nb_streams; i++) {
        if (formatCtx_->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_AUDIO) {
            audioStreamIndex_ = i;
            break;
        }
    }

    if (audioStreamIndex_ == -1) {
        LOGE("No audio stream found");
        close();
        return false;
    }

    const AVCodec* codec = avcodec_find_decoder(
            formatCtx_->streams[audioStreamIndex_]->codecpar->codec_id);
    if (!codec) {
        LOGE("Unsupported codec");
        close();
        return false;
    }

    codecCtx_ = avcodec_alloc_context3(codec);
    if (!codecCtx_) {
        LOGE("Cannot allocate codec context");
        close();
        return false;
    }

    if (avcodec_parameters_to_context(codecCtx_,
                                      formatCtx_->streams[audioStreamIndex_]->codecpar) < 0) {
        LOGE("Cannot copy codec parameters");
        close();
        return false;
    }

    if (avcodec_open2(codecCtx_, codec, nullptr) < 0) {
        LOGE("Cannot open codec");
        close();
        return false;
    }

    packet_ = av_packet_alloc();
    frame_  = av_frame_alloc();

    if (!packet_ || !frame_) {
        LOGE("Cannot allocate packet or frame");
        close();
        return false;
    }

    streamInfo_.sampleRate = codecCtx_->sample_rate;
    streamInfo_.channels   = codecCtx_->ch_layout.nb_channels;
    if (codecCtx_->ch_layout.order == AV_CHANNEL_ORDER_NATIVE) {
        streamInfo_.channelLayout = codecCtx_->ch_layout.u.mask;
    } else {
        streamInfo_.channelLayout = 0;
    }
    streamInfo_.format     = codecCtx_->sample_fmt;
    streamInfo_.durationMs = (formatCtx_->duration != AV_NOPTS_VALUE) ?
                           (formatCtx_->duration * 1000LL) / AV_TIME_BASE : -1;
    isLiveStream_ = (streamInfo_.durationMs <= 0);

    if (codecCtx_->bits_per_raw_sample > 0) {
        streamInfo_.bitDepth = codecCtx_->bits_per_raw_sample;
    } else {
        streamInfo_.bitDepth = av_get_bytes_per_sample(codecCtx_->sample_fmt) * 8;
    }

    if (isNetworkStream_) {
        checkAndEmitStreamMetadata();
    }
    replayGain_ = AudioMetadataScanner::extractReplayGainFromFormat(
            formatCtx_, audioStreamIndex_, net ? "" : filepath);

    LOGI("Stream opened: %s, net=%d, live=%d, rate=%d, channels=%d, format=%d, bitDepth=%d (raw=%d)",
         redact_url_for_log(filepath).c_str(), net ? 1 : 0, isLiveStream_ ? 1 : 0, streamInfo_.sampleRate,
         streamInfo_.channels, streamInfo_.format,
         streamInfo_.bitDepth, codecCtx_->bits_per_raw_sample);

    return true;
}

void AudioDecoder::close() {
    if (swrCtx_) {
        swr_free(&swrCtx_);
        swrCtx_ = nullptr;
    }
    if (frame_) {
        av_frame_free(&frame_);
        frame_ = nullptr;
    }
    if (packet_) {
        av_packet_free(&packet_);
        packet_ = nullptr;
    }
    if (codecCtx_) {
        avcodec_free_context(&codecCtx_);
        codecCtx_ = nullptr;
    }
    if (formatCtx_) {
        avformat_close_input(&formatCtx_);
        formatCtx_ = nullptr;
    }
    if (avioCtx_) {
        av_freep(&avioCtx_->buffer);
        avio_context_free(&avioCtx_);
        avioCtx_ = nullptr;
    }
    int64_t handle = streamHandle_.exchange(-1, std::memory_order_acq_rel);
    if (handle > 0) {
        stream_close(handle);
    }
    audioStreamIndex_ = -1;
    currentPts_ = 0;
    eofSent_ = false;
    isNetworkStream_ = false;
    isLiveStream_ = false;
    replayGain_ = {};
    lastMetaTitle_.clear();
    lastMetaArtist_.clear();
}

AudioStreamInfo AudioDecoder::getStreamInfo() const {
    return streamInfo_;
}

void AudioDecoder::checkAndEmitStreamMetadata() {
    if (!formatCtx_) return;

    AVDictionary* fmtMeta = formatCtx_->metadata;
    AVDictionary* stmMeta = (audioStreamIndex_ >= 0 &&
                             static_cast<unsigned int>(audioStreamIndex_) < formatCtx_->nb_streams)
                            ? formatCtx_->streams[audioStreamIndex_]->metadata
                            : nullptr;

    auto readKey = [&](const char* k1, const char* k2 = nullptr) -> std::string {
        std::string v = getDictValueCI(fmtMeta, k1);
        if (v.empty() && k2) v = getDictValueCI(fmtMeta, k2);
        if (v.empty()) v = getDictValueCI(stmMeta, k1);
        if (v.empty() && k2) v = getDictValueCI(stmMeta, k2);
        return v;
    };

    std::string streamTitle = readKey("StreamTitle", "streamtitle");
    std::string title;
    std::string artist;

    if (!streamTitle.empty()) {
        size_t sep = streamTitle.find(" - ");
        if (sep != std::string::npos && sep + 3 < streamTitle.size()) {
            artist = streamTitle.substr(0, sep);
            title = streamTitle.substr(sep + 3);
        } else {
            title = streamTitle;
            artist = readKey("icy-name", "ICY-NAME");
        }
    } else {
        title = readKey("TITLE", "title");
        artist = readKey("ARTIST", "artist");
        if (artist.empty()) {
            artist = readKey("icy-name", "ICY-NAME");
        }
    }

    if (title.empty() && artist.empty()) return;
    if (title == lastMetaTitle_ && artist == lastMetaArtist_) return;

    lastMetaTitle_ = title;
    lastMetaArtist_ = artist;
    stream_emit_metadata(title, artist);
}

bool AudioDecoder::decodePacket(std::vector<uint8_t>& outputBuffer) {
    int ret;

    while (true) {
        ret = avcodec_receive_frame(codecCtx_, frame_);

        if (ret == 0) {
            break;
        }

        if (ret == AVERROR_EOF) {
            LOGD("Codec EOF: fully drained");
            return false;
        }

        if (ret != AVERROR(EAGAIN)) {
            LOGE("Error during decoding: %s", av_err2str(ret));
            return false;
        }

        if (eofSent_) {
            return false;
        }

        ret = av_read_frame(formatCtx_, packet_);
        if (ret < 0) {
            if (ret == AVERROR_EOF) {
                LOGI("Container EOF — flushing decoder for any buffered frames");
                int flushRet = avcodec_send_packet(codecCtx_, nullptr);
                eofSent_ = true;
                if (flushRet < 0 && flushRet != AVERROR_EOF) {
                    LOGE("Error flushing decoder: %s", av_err2str(flushRet));
                    return false;
                }
                continue;
            } else {
                LOGE("Error reading frame: %s", av_err2str(ret));
                return false;
            }
        }

        if (isNetworkStream_) {
            checkAndEmitStreamMetadata();
        }

        if (packet_->stream_index != audioStreamIndex_) {
            av_packet_unref(packet_);
            continue;
        }

        int sendRet = avcodec_send_packet(codecCtx_, packet_);
        av_packet_unref(packet_);

        if (sendRet < 0 && sendRet != AVERROR(EAGAIN)) {
            LOGE("Error sending packet to decoder: %s", av_err2str(sendRet));
            return false;
        }
        continue;
    }

    bool isDsd = codecCtx_->codec_id == AV_CODEC_ID_DSD_LSBF ||
                 codecCtx_->codec_id == AV_CODEC_ID_DSD_MSBF ||
                 codecCtx_->codec_id == AV_CODEC_ID_DSD_LSBF_PLANAR ||
                 codecCtx_->codec_id == AV_CODEC_ID_DSD_MSBF_PLANAR;

    if (isDsd) {
        LOGE("DSD format not supported");
        av_frame_unref(frame_);
        return false;
    }

    int    channels         = frame_->ch_layout.nb_channels;
    int    bytes_per_sample = av_get_bytes_per_sample(codecCtx_->sample_fmt);
    size_t frameSize        = (size_t)bytes_per_sample * channels * frame_->nb_samples;

    if (swrCtx_) {
        int outCh  = (outputChannels_ > 0) ? outputChannels_ : channels;
        int outBps = av_get_bytes_per_sample(outputFormat_);
        int64_t maxOut = av_rescale_rnd(
                swr_get_delay(swrCtx_, codecCtx_->sample_rate) + frame_->nb_samples,
                outputSampleRate_, codecCtx_->sample_rate, AV_ROUND_UP);

        outputBuffer.resize((size_t)(maxOut * outCh * outBps));
        uint8_t* outPtr = outputBuffer.data();

        int converted = swr_convert(swrCtx_,
                                    &outPtr, (int)maxOut,
                                    (const uint8_t**)frame_->data, frame_->nb_samples);
        if (converted < 0) {
            LOGE("swr_convert failed: %s", av_err2str(converted));
            av_frame_unref(frame_);
            return false;
        }
        outputBuffer.resize((size_t)(converted * outCh * outBps));
    } else {
        outputBuffer.resize(frameSize);
        const int bps = av_get_bytes_per_sample(codecCtx_->sample_fmt);
        uint8_t* dst  = outputBuffer.data();

        if (av_sample_fmt_is_planar(codecCtx_->sample_fmt)) {
            for (int i = 0; i < frame_->nb_samples; ++i) {
                for (int ch = 0; ch < channels; ++ch) {
                    const uint8_t* src = frame_->data[ch] + i * bps;
                    std::memcpy(dst, src, bps);
                    dst += bps;
                }
            }
        } else {
            std::memcpy(dst, frame_->data[0], frameSize);
        }
    }

    currentPts_ = frame_->pts;
    av_frame_unref(frame_);
    return true;
}

bool AudioDecoder::seekTo(int64_t positionMs) {
    if (!formatCtx_ || audioStreamIndex_ < 0) {
        return false;
    }
    if (isLiveStream_ || streamInfo_.durationMs <= 0) {
        return false;
    }

    AVRational ms_tb = {1, 1000};
    int64_t target_ts = av_rescale_q(positionMs, ms_tb,
                                     formatCtx_->streams[audioStreamIndex_]->time_base);

    if (av_seek_frame(formatCtx_, audioStreamIndex_, target_ts, AVSEEK_FLAG_BACKWARD) < 0) {
        return false;
    }

    avcodec_flush_buffers(codecCtx_);
    if (swrCtx_) {
        initSwrContext();
    }
    eofSent_ = false;
    currentPts_ = AV_NOPTS_VALUE;
    return true;
}

int64_t AudioDecoder::getCurrentPosition() const {
    return currentPts_;
}

bool AudioDecoder::initSwrContext() {
    if (swrCtx_) {
        swr_free(&swrCtx_);
        swrCtx_ = nullptr;
    }

    if (!codecCtx_) return false;
    if (outputSampleRate_ <= 0 || outputFormat_ == AV_SAMPLE_FMT_NONE) return false;

    bool need_swr = (outputSampleRate_ != codecCtx_->sample_rate) ||
                    (outputChannels_   != codecCtx_->ch_layout.nb_channels) ||
                    (outputFormat_     != codecCtx_->sample_fmt) ||
                    (av_sample_fmt_is_planar(codecCtx_->sample_fmt) &&
                     !av_sample_fmt_is_planar(outputFormat_));

    if (!need_swr) {
        LOGI("No resampling needed (source matches target)");
        return true;
    }

    AVChannelLayout out_layout = {};
    if (outputChannels_ == 1) {
        out_layout = AV_CHANNEL_LAYOUT_MONO;
    } else if (outputChannels_ == 2) {
        out_layout = AV_CHANNEL_LAYOUT_STEREO;
    } else {
        av_channel_layout_default(&out_layout, outputChannels_);
    }

    int ret = swr_alloc_set_opts2(&swrCtx_,
                                  &out_layout,           outputFormat_,     outputSampleRate_,
                                  &codecCtx_->ch_layout, codecCtx_->sample_fmt, codecCtx_->sample_rate,
                                  0, nullptr);
    if (ret < 0) {
        LOGE("swr_alloc_set_opts2 failed: %s", av_err2str(ret));
        return false;
    }

    ret = swr_init(swrCtx_);
    if (ret < 0) {
        LOGE("swr_init failed: %s", av_err2str(ret));
        swr_free(&swrCtx_);
        swrCtx_ = nullptr;
        return false;
    }

    LOGI("SWR resampler ready: %d Hz %s %dch  →  %d Hz %s %dch",
         codecCtx_->sample_rate, av_get_sample_fmt_name(codecCtx_->sample_fmt),
         codecCtx_->ch_layout.nb_channels,
         outputSampleRate_, av_get_sample_fmt_name(outputFormat_),
         outputChannels_);
    return true;
}

bool AudioDecoder::setOutputFormat(int sampleRate, int channels, AVSampleFormat fmt) {
    outputSampleRate_ = sampleRate;
    outputChannels_   = channels;
    outputFormat_     = fmt;
    if (codecCtx_) return initSwrContext();
    return true;
}
