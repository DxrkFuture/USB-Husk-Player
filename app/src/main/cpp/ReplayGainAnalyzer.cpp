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

namespace {
constexpr double kReplayGainReferenceLufs = -18.0;
constexpr double kMinGainDb = -30.0;
constexpr double kMaxGainDb = 30.0;
constexpr double kTwoPi = 6.283185307179586;
constexpr size_t kMaxEnvelopeFrames = 18000; // 180s at 100 Hz

struct EburStateDeleter {
    void operator()(ebur128_state* state) const {
        if (state) {
            ebur128_destroy(&state);
        }
    }
};

using EburStatePtr = std::unique_ptr<ebur128_state, EburStateDeleter>;

float estimateBpmFromEnvelope(const std::vector<float>& env) {
    if (env.size() < 400) return 0.0f; // need >= 4 seconds

    const size_t windowSize = std::min<size_t>(env.size(), 9000); // up to 90s from middle
    const size_t startIdx = (env.size() - windowSize) / 2;
    const size_t n = windowSize;

    std::vector<float> onset(n, 0.0f);
    double meanOnset = 0.0;
    for (size_t i = 1; i < n; ++i) {
        const float diff = env[startIdx + i] - env[startIdx + i - 1];
        if (diff > 0.0f) {
            onset[i] = diff;
            meanOnset += diff;
        }
    }
    meanOnset /= static_cast<double>(n);
    if (meanOnset <= 1e-7) return 0.0f;

    for (size_t i = 0; i < n; ++i) {
        onset[i] = static_cast<float>(onset[i] - meanOnset * 0.5);
    }

    // 100 Hz frame rate -> lag 32..100 corresponds to ~187.5..60 BPM
    double bestScore = 0.0;
    int bestLag = 0;
    for (int lag = 32; lag <= 100; ++lag) {
        double corr = 0.0;
        const size_t limit = n - static_cast<size_t>(lag);
        for (size_t i = 0; i < limit; ++i) {
            corr += static_cast<double>(onset[i]) * static_cast<double>(onset[i + lag]);
        }
        if (corr <= 0.0) continue;
        const double candidateBpm = 6000.0 / static_cast<double>(lag);
        // Gentle prior around 115 BPM to reduce half/double-tempo ambiguity
        const double logDist = std::log2(candidateBpm / 115.0);
        const double weight = std::exp(-0.35 * logDist * logDist);
        const double score = (corr / static_cast<double>(limit)) * weight;
        if (score > bestScore) {
            bestScore = score;
            bestLag = lag;
        }
    }

    if (bestLag <= 0) return 0.0f;
    return static_cast<float>(6000.0 / static_cast<double>(bestLag));
}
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
            EBUR128_MODE_I | EBUR128_MODE_LRA | EBUR128_MODE_SAMPLE_PEAK | EBUR128_MODE_HISTOGRAM));
    if (!state) {
        LOGW("ebur128_init failed for %s", filepath.c_str());
        return result;
    }

    if (targetChannels == 1) {
        ebur128_set_channel(state.get(), 0, EBUR128_DUAL_MONO);
    }

    // Single-pass 3-band spectral split (<=250Hz, 250-3000Hz, >3000Hz) + 100Hz envelope
    const double alphaLow = 1.0 - std::exp(-kTwoPi * std::min(250.0, targetRate * 0.45) / targetRate);
    const double alphaMid = 1.0 - std::exp(-kTwoPi * std::min(3000.0, targetRate * 0.45) / targetRate);
    double lpLow = 0.0;
    double lpMid = 0.0;
    double sumLowSq = 0.0;
    double sumMidSq = 0.0;
    double sumHighSq = 0.0;
    double sumTotalSq = 0.0;

    const size_t hopFrames = static_cast<size_t>(std::max(1, targetRate / 100));
    double envAcc = 0.0;
    size_t envCount = 0;
    std::vector<float> envelope;
    envelope.reserve(6000);

    std::vector<uint8_t> pcmBuffer;
    const size_t bytesPerFrame = static_cast<size_t>(targetChannels) * sizeof(float);
    size_t totalFrames = 0;
    const float invChannels = 1.0f / static_cast<float>(targetChannels);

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

        for (size_t f = 0; f < frames; ++f) {
            const float* framePtr = floatData + f * targetChannels;
            double mono = 0.0;
            for (int c = 0; c < targetChannels; ++c) {
                mono += framePtr[c];
            }
            mono *= invChannels;
            if (!std::isfinite(mono)) mono = 0.0;

            lpLow += alphaLow * (mono - lpLow);
            lpMid += alphaMid * (mono - lpMid);
            const double low = lpLow;
            const double mid = lpMid - lpLow;
            const double high = mono - lpMid;

            sumLowSq += low * low;
            sumMidSq += mid * mid;
            sumHighSq += high * high;
            const double sq = mono * mono;
            sumTotalSq += sq;

            if (envelope.size() < kMaxEnvelopeFrames) {
                envAcc += sq;
                envCount++;
                if (envCount >= hopFrames) {
                    envelope.push_back(static_cast<float>(std::sqrt(envAcc / static_cast<double>(envCount))));
                    envAcc = 0.0;
                    envCount = 0;
                }
            }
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

    double loudnessRange = 0.0;
    if (ebur128_loudness_range(state.get(), &loudnessRange) != EBUR128_SUCCESS || !std::isfinite(loudnessRange)) {
        loudnessRange = 0.0;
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

    const double bandSum = sumLowSq + sumMidSq + sumHighSq;
    float bassRatio = 0.34f;
    float midRatio = 0.33f;
    float highRatio = 0.33f;
    if (bandSum > 1e-12 && std::isfinite(bandSum)) {
        bassRatio = static_cast<float>(sumLowSq / bandSum);
        midRatio = static_cast<float>(sumMidSq / bandSum);
        highRatio = static_cast<float>(sumHighSq / bandSum);
    }

    const double rms = std::sqrt(sumTotalSq / static_cast<double>(totalFrames));
    float crestDb = 0.0f;
    if (maxPeak > 1e-9 && rms > 1e-9 && std::isfinite(rms)) {
        const double rawCrest = 20.0 * std::log10(maxPeak / rms);
        crestDb = static_cast<float>(std::max(0.0, std::min(40.0, rawCrest)));
    }

    result.valid = true;
    result.trackGainDb = static_cast<float>(gainDb);
    result.trackPeak = static_cast<float>(std::max(0.0, maxPeak));
    result.integratedLufs = lufsOut;
    result.bpm = estimateBpmFromEnvelope(envelope);
    result.loudnessRange = static_cast<float>(std::max(0.0, std::min(40.0, loudnessRange)));
    result.bassRatio = bassRatio;
    result.midRatio = midRatio;
    result.highRatio = highRatio;
    result.crestDb = crestDb;
    return result;
}

} // namespace ReplayGainAnalyzer
