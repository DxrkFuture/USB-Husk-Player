#include "ReplayGainAnalyzer.h"
#include "AudioDecoder.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <memory>
#include <vector>
#include <android/log.h>

extern "C" {
#include "ebur128.h"
}

#define LOG_TAG "ReplayGainAnalyzer"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {
constexpr double kReplayGainReferenceLufs = -18.0;
constexpr double kMinGainDb = -30.0;
constexpr double kMaxGainDb = 30.0;

struct EburStateDeleter {
    void operator()(ebur128_state* state) const {
        if (state) {
            ebur128_destroy(&state);
        }
    }
};

using EburStatePtr = std::unique_ptr<ebur128_state, EburStateDeleter>;
} // namespace

namespace ReplayGainAnalyzer {

ReplayGainAnalysisResult analyzeFile(const std::string& filepath) {
    ReplayGainAnalysisResult result;
    if (filepath.empty() || AudioDecoder::isNetworkUrl(filepath)) {
        return result;
    }

    AudioDecoder decoder;
    if (!decoder.openFile(filepath)) {
        return result;
    }

    const AudioStreamInfo info = decoder.getStreamInfo();
    if (info.sampleRate < 16 || info.channels < 1) {
        return result;
    }

    const int targetChannels = (info.channels > 6) ? 2 : info.channels;
    const int targetRate = std::min(std::max(info.sampleRate, 16), 384000);
    if (!decoder.setOutputFormat(targetRate, targetChannels, AV_SAMPLE_FMT_FLT)) {
        LOGW("setOutputFormat failed for %s", filepath.c_str());
        return result;
    }

    EburStatePtr state(ebur128_init(
            static_cast<unsigned int>(targetChannels),
            static_cast<unsigned long>(targetRate),
            EBUR128_MODE_I | EBUR128_MODE_SAMPLE_PEAK | EBUR128_MODE_HISTOGRAM));
    if (!state) {
        LOGW("ebur128_init failed for %s", filepath.c_str());
        return result;
    }

    if (targetChannels == 1) {
        ebur128_set_channel(state.get(), 0, EBUR128_DUAL_MONO);
    }

    std::vector<uint8_t> pcmBuffer;
    const size_t bytesPerFrame = static_cast<size_t>(targetChannels) * sizeof(float);
    size_t totalFrames = 0;

    while (decoder.decodePacket(pcmBuffer)) {
        if (pcmBuffer.empty() || (pcmBuffer.size() % bytesPerFrame) != 0) {
            continue;
        }
        const size_t frames = pcmBuffer.size() / bytesPerFrame;
        if (frames == 0) {
            continue;
        }
        const auto* floatData = reinterpret_cast<const float*>(pcmBuffer.data());
        if (ebur128_add_frames_float(state.get(), floatData, frames) != EBUR128_SUCCESS) {
            LOGW("ebur128_add_frames_float failed for %s", filepath.c_str());
            return result;
        }
        totalFrames += frames;
    }

    if (totalFrames == 0) {
        return result;
    }

    double integratedLufs = 0.0;
    if (ebur128_loudness_global(state.get(), &integratedLufs) != EBUR128_SUCCESS) {
        LOGW("ebur128_loudness_global failed for %s", filepath.c_str());
        return result;
    }

    double maxPeak = 0.0;
    for (int ch = 0; ch < targetChannels; ++ch) {
        double chPeak = 0.0;
        if (ebur128_sample_peak(state.get(), static_cast<unsigned int>(ch), &chPeak) == EBUR128_SUCCESS) {
            if (std::isfinite(chPeak) && chPeak > maxPeak) {
                maxPeak = chPeak;
            }
        }
    }

    double gainDb = 0.0;
    float lufsOut = -70.0f;
    if (std::isfinite(integratedLufs)) {
        gainDb = std::max(kMinGainDb, std::min(kMaxGainDb, kReplayGainReferenceLufs - integratedLufs));
        lufsOut = static_cast<float>(integratedLufs);
    }

    result.valid = true;
    result.trackGainDb = static_cast<float>(gainDb);
    result.trackPeak = static_cast<float>(std::max(0.0, maxPeak));
    result.integratedLufs = lufsOut;
    return result;
}

} // namespace ReplayGainAnalyzer
