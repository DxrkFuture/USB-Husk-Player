#pragma once
#include <vector>
#include <string>
#include <memory>
#include <cstdint>

// Общие типы EQ (вынесены сюда, чтобы избежать циклического include с AudioFilter.h)
enum class BiquadType : int {
    PEAKING    = 0,  // PK
    LOW_SHELF  = 1,  // LSC
    HIGH_SHELF = 2   // HSC
};

struct EqBandConfig {
    bool       enabled   = true;
    BiquadType type      = BiquadType::PEAKING;
    float      frequency = 1000.0f;
    float      gainDb    = 0.0f;
    float      q         = 1.41f;
};

enum class DspNodeType : int {
    PREAMP          = 0, // p[0]: gainDb [-18..+18]
    PARAMETRIC_EQ   = 1, // eqBands[]
    SUBSONIC_HPF    = 2, // p[0]: cutoffHz [40..200], p[1]: slope (0=12dB, 1=24dB)
    HARMONIC_BASS   = 3, // p[0]: amount [0..1], p[1]: cutoffHz [70..160], p[2]: warmth [0..1]
    SPEAKER_CLARITY = 4, // p[0]: antiBoxiness [0..1], p[1]: airBoost [0..1]
    STEREO_STAGE    = 5, // p[0]: width [0..2], p[1]: monoBelowHz [0..400], p[2]: balance [-1..+1], p[3]: mono (0/1)
    CROSSFEED       = 6, // p[0]: level [0..1]
    REVERB          = 7, // p[0]: roomSize [0..1], p[1]: damping [0..1], p[2]: wet [0..1]
    TUBE_WARMTH     = 8,  // p[0]: drive [0..1], p[1]: mix [0..1]
    LIMITER         = 9,  // p[0]: thresholdDb [-18..0], p[1]: releaseMs [10..500], p[2]: softKnee (0/1)
    LOUDNESS_NORM   = 10, // p[0]: targetDb [-24..-6], p[1]: maxBoostDb [0..18], p[2]: speed [0..1]
    REPLAYGAIN      = 11  // p[0]: mode (0=track, 1=album), p[1]: preampDb [-15..+15], p[2]: preventClipping (0/1)
};

struct ReplayGainTags {
    bool  hasTrackGain = false;
    float trackGainDb  = 0.0f;
    bool  hasTrackPeak = false;
    float trackPeak    = 1.0f;

    bool  hasAlbumGain = false;
    float albumGainDb  = 0.0f;
    bool  hasAlbumPeak = false;
    float albumPeak    = 1.0f;
};

struct DspNodeConfig {
    static constexpr int kMaxParams = 6;

    int64_t     id      = 0;
    DspNodeType type    = DspNodeType::PREAMP;
    bool        enabled = true;
    float       p[kMaxParams] = {0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f};

    // Только для PARAMETRIC_EQ
    std::string               eqProfileName;
    std::vector<EqBandConfig> eqBands;

    // Только для REPLAYGAIN
    ReplayGainTags            replayGain;
};

struct DspChainConfig {
    bool                       active        = false; // true = используется цепочка вместо legacy DspConfig
    bool                       masterEnabled = true;
    std::vector<DspNodeConfig> nodes;
    ReplayGainTags             replayGain;

    bool hasActiveNodes() const {
        if (!masterEnabled) return false;
        for (size_t i = 0; i < nodes.size(); ++i) {
            if (nodes[i].enabled) return true;
        }
        return false;
    }
};

class IDspModule {
public:
    virtual ~IDspModule() = default;
    virtual DspNodeType type() const = 0;
    virtual void configure(const DspNodeConfig& cfg,
                           int sampleRate, int channels,
                           bool resetState) = 0;
    virtual void process(double* data, size_t numFrames, int channels) = 0;
};

class DspChainEngine {
public:
    static constexpr int kMaxChannels = 8;

    void sync(const DspChainConfig& cfg, int sampleRate, int channels, bool forceReset);
    void process(double* data, size_t numFrames, int channels);
    bool isEmptyOrBypass() const;

    static std::unique_ptr<IDspModule> createModule(DspNodeType type);

private:
    struct ActiveSlot {
        int64_t                     id      = 0;
        DspNodeType                 type    = DspNodeType::PREAMP;
        bool                        enabled = false;
        std::unique_ptr<IDspModule> module;
    };

    bool                    masterEnabled_ = true;
    std::vector<ActiveSlot> slots_;
};