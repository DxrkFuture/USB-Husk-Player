#include "DspChain.h"
#include <algorithm>
#include <cmath>
#include <cstring>

constexpr int DspChainEngine::kMaxChannels;
constexpr int DspNodeConfig::kMaxParams;

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

namespace {

    inline float clampf(float v, float lo, float hi) {
        return (v < lo) ? lo : ((v > hi) ? hi : v);
    }

    inline double clampd(double v, double lo, double hi) {
        return (v < lo) ? lo : ((v > hi) ? hi : v);
    }

    struct Biquad {
        double b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0;
        double z1[DspChainEngine::kMaxChannels] = {};
        double z2[DspChainEngine::kMaxChannels] = {};

        void reset() {
            for (int c = 0; c < DspChainEngine::kMaxChannels; ++c) {
                z1[c] = 0.0;
                z2[c] = 0.0;
            }
        }

        void setBypass() {
            b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0;
        }

        inline double tick(double x, int ch) {
            double y = b0 * x + z1[ch];
            z1[ch] = b1 * x - a1 * y + z2[ch];
            z2[ch] = b2 * x - a2 * y;
            return y;
        }

        void setHPF(double fc, double q, int fs) {
            double w0 = 2.0 * M_PI * clampd(fc, 10.0, 0.45 * fs) / (double)fs;
            double cs = std::cos(w0), sn = std::sin(w0);
            double alpha = sn / (2.0 * std::max(0.1, q));
            double invA0 = 1.0 / (1.0 + alpha);
            b0 =  ((1.0 + cs) * 0.5) * invA0;
            b1 = -(1.0 + cs)         * invA0;
            b2 =  ((1.0 + cs) * 0.5) * invA0;
            a1 = (-2.0 * cs)         * invA0;
            a2 = (1.0 - alpha)       * invA0;
        }

        void setLPF(double fc, double q, int fs) {
            double w0 = 2.0 * M_PI * clampd(fc, 10.0, 0.45 * fs) / (double)fs;
            double cs = std::cos(w0), sn = std::sin(w0);
            double alpha = sn / (2.0 * std::max(0.1, q));
            double invA0 = 1.0 / (1.0 + alpha);
            b0 = ((1.0 - cs) * 0.5) * invA0;
            b1 =  (1.0 - cs)        * invA0;
            b2 = ((1.0 - cs) * 0.5) * invA0;
            a1 = (-2.0 * cs)        * invA0;
            a2 = (1.0 - alpha)      * invA0;
        }

        void setEqBand(const EqBandConfig& band, int fs) {
            if (!band.enabled ||
                std::abs(band.gainDb) < 0.01f ||
                band.frequency <= 5.0f ||
                band.frequency >= 0.495f * (float)fs) {
                setBypass();
                return;
            }
            double fc = (double)band.frequency;
            double q  = std::max(0.1, (double)band.q);
            double A  = std::pow(10.0, (double)band.gainDb / 40.0);
            double w0 = 2.0 * M_PI * fc / (double)fs;
            double cs = std::cos(w0), sn = std::sin(w0);
            double alpha = sn / (2.0 * q);
            double tb0 = 1.0, tb1 = 0.0, tb2 = 0.0, ta0 = 1.0, ta1 = 0.0, ta2 = 0.0;

            switch (band.type) {
                case BiquadType::PEAKING:
                    tb0 = 1.0 + alpha * A;
                    tb1 = -2.0 * cs;
                    tb2 = 1.0 - alpha * A;
                    ta0 = 1.0 + alpha / A;
                    ta1 = -2.0 * cs;
                    ta2 = 1.0 - alpha / A;
                    break;
                case BiquadType::LOW_SHELF: {
                    double sq = 2.0 * std::sqrt(A) * alpha;
                    tb0 = A * ((A + 1.0) - (A - 1.0) * cs + sq);
                    tb1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * cs);
                    tb2 = A * ((A + 1.0) - (A - 1.0) * cs - sq);
                    ta0 = (A + 1.0) + (A - 1.0) * cs + sq;
                    ta1 = -2.0 * ((A - 1.0) + (A + 1.0) * cs);
                    ta2 = (A + 1.0) + (A - 1.0) * cs - sq;
                    break;
                }
                case BiquadType::HIGH_SHELF: {
                    double sq = 2.0 * std::sqrt(A) * alpha;
                    tb0 = A * ((A + 1.0) + (A - 1.0) * cs + sq);
                    tb1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cs);
                    tb2 = A * ((A + 1.0) + (A - 1.0) * cs - sq);
                    ta0 = (A + 1.0) - (A - 1.0) * cs + sq;
                    ta1 = 2.0 * ((A - 1.0) - (A + 1.0) * cs);
                    ta2 = (A + 1.0) - (A - 1.0) * cs - sq;
                    break;
                }
            }
            double inv = 1.0 / ta0;
            b0 = tb0 * inv; b1 = tb1 * inv; b2 = tb2 * inv;
            a1 = ta1 * inv; a2 = ta2 * inv;
        }
    };

// ── 0. PREAMP ────────────────────────────────────────────────────────────────
    class PreampModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::PREAMP; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            double db = clampd((double)cfg.p[0], -18.0, 18.0);
            targetGain_ = std::pow(10.0, db / 20.0);
            smoothCoef_ = 1.0 - std::exp(-1.0 / (0.005 * std::max(8000, sr)));
            if (reset || !inited_) {
                currentGain_ = targetGain_;
                inited_ = true;
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            for (size_t f = 0; f < numFrames; ++f) {
                currentGain_ += smoothCoef_ * (targetGain_ - currentGain_);
                double* frame = data + f * (size_t)ch;
                for (int c = 0; c < ch; ++c) frame[c] *= currentGain_;
            }
        }
    private:
        bool   inited_      = false;
        double currentGain_ = 1.0;
        double targetGain_  = 1.0;
        double smoothCoef_  = 0.01;
    };

// ── 1. PARAMETRIC EQ ─────────────────────────────────────────────────────────
    class ParametricEqModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::PARAMETRIC_EQ; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            int safeSr = (sr > 0) ? sr : 44100;
            bool resized = (biquads_.size() != cfg.eqBands.size()) || (preparedRate_ != safeSr);
            if (reset || resized) {
                biquads_.resize(cfg.eqBands.size());
                for (size_t i = 0; i < biquads_.size(); ++i) biquads_[i].reset();
                preparedRate_ = safeSr;
            }
            for (size_t i = 0; i < cfg.eqBands.size(); ++i) {
                biquads_[i].setEqBand(cfg.eqBands[i], safeSr);
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            if (biquads_.empty()) return;
            const int safeCh = std::min(ch, DspChainEngine::kMaxChannels);
            for (size_t f = 0; f < numFrames; ++f) {
                double* frame = data + f * (size_t)ch;
                for (int c = 0; c < safeCh; ++c) {
                    double x = frame[c];
                    for (size_t b = 0; b < biquads_.size(); ++b) {
                        x = biquads_[b].tick(x, c);
                    }
                    frame[c] = x;
                }
            }
        }
    private:
        int                 preparedRate_ = 0;
        std::vector<Biquad> biquads_;
    };

// ── 2. SUBSONIC HPF (12 / 24 дБ/окт) ─────────────────────────────────────────
    class SubsonicHpfModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::SUBSONIC_HPF; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            int safeSr = (sr > 0) ? sr : 44100;
            double fc = clampd((double)cfg.p[0], 30.0, 220.0);
            slope24_  = (cfg.p[1] >= 0.5f);
            stage1_.setHPF(fc, 0.70710678, safeSr);
            stage2_.setHPF(fc, 0.70710678, safeSr);
            if (reset || preparedRate_ != safeSr) {
                stage1_.reset();
                stage2_.reset();
                preparedRate_ = safeSr;
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            const int safeCh = std::min(ch, DspChainEngine::kMaxChannels);
            for (size_t f = 0; f < numFrames; ++f) {
                double* frame = data + f * (size_t)ch;
                for (int c = 0; c < safeCh; ++c) {
                    double x = stage1_.tick(frame[c], c);
                    if (slope24_) x = stage2_.tick(x, c);
                    frame[c] = x;
                }
            }
        }
    private:
        int    preparedRate_ = 0;
        bool   slope24_      = true;
        Biquad stage1_;
        Biquad stage2_;
    };

// ── 3. HARMONIC BASS (психоакустический бас для динамиков / малых наушников) ─
    class HarmonicBassModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::HARMONIC_BASS; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            int safeSr = (sr > 0) ? sr : 44100;
            amount_ = clampf(cfg.p[0], 0.0f, 1.0f);
            double fc = clampd((double)(cfg.p[1] > 10.0f ? cfg.p[1] : 115.0f), 65.0, 170.0);
            warmth_ = clampf(cfg.p[2], 0.0f, 1.0f);

            extractHpf_.setHPF(38.0, 0.7071, safeSr);
            extractLpf_.setLPF(fc, 0.7071, safeSr);
            cleanHpf_.setHPF(fc * 0.95, 0.7071, safeSr);
            cleanLpf_.setLPF(std::min(380.0, fc * 2.8), 0.7071, safeSr);

            envAtk_ = std::exp(-1.0 / (0.005 * (double)safeSr));
            envRel_ = std::exp(-1.0 / (0.060 * (double)safeSr));

            if (reset || preparedRate_ != safeSr) {
                extractHpf_.reset();
                extractLpf_.reset();
                cleanHpf_.reset();
                cleanLpf_.reset();
                env_ = 0.0;
                preparedRate_ = safeSr;
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            if (amount_ <= 0.005f || ch < 1) return;
            const double w3 = 0.15 + 0.45 * (double)warmth_;
            const double w2 = 1.0 - w3;
            const double mixGain = (double)amount_ * 1.35;

            for (size_t f = 0; f < numFrames; ++f) {
                double* frame = data + f * (size_t)ch;
                double mono = (ch >= 2) ? 0.5 * (frame[0] + frame[1]) : frame[0];
                double sub  = extractLpf_.tick(extractHpf_.tick(mono, 0), 0);

                double mag = std::abs(sub);
                double coef = (mag > env_) ? envAtk_ : envRel_;
                env_ = mag + coef * (env_ - mag);

                double norm = clampd(sub / (env_ + 0.025), -1.0, 1.0);
                double h2 = norm * norm;
                double h3 = std::tanh(2.4 * norm) - norm;
                double shaped = (w2 * h2 + w3 * h3) * env_;
                double harm = cleanLpf_.tick(cleanHpf_.tick(shaped, 0), 0) * mixGain;

                frame[0] += harm;
                if (ch >= 2) frame[1] += harm;
            }
        }
    private:
        int    preparedRate_ = 0;
        float  amount_       = 0.45f;
        float  warmth_       = 0.35f;
        double env_          = 0.0;
        double envAtk_       = 0.0;
        double envRel_       = 0.0;
        Biquad extractHpf_, extractLpf_, cleanHpf_, cleanLpf_;
    };

// ── 4. SPEAKER CLARITY (анти-коробочность ~950 Гц + воздух 7.5 кГц) ─────────
    class SpeakerClarityModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::SPEAKER_CLARITY; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            int safeSr = (sr > 0) ? sr : 44100;
            double antiBox = clampd((double)cfg.p[0], 0.0, 1.0);
            double air     = clampd((double)cfg.p[1], 0.0, 1.0);

            EqBandConfig dipBand;
            dipBand.enabled   = (antiBox > 0.01);
            dipBand.type      = BiquadType::PEAKING;
            dipBand.frequency = 950.0f;
            dipBand.q         = 1.4f;
            dipBand.gainDb    = (float)(-3.5 * antiBox);

            EqBandConfig airBand;
            airBand.enabled   = (air > 0.01);
            airBand.type      = BiquadType::HIGH_SHELF;
            airBand.frequency = 7500.0f;
            airBand.q         = 0.7071f;
            airBand.gainDb    = (float)(+3.5 * air);

            dip_.setEqBand(dipBand, safeSr);
            air_.setEqBand(airBand, safeSr);

            if (reset || preparedRate_ != safeSr) {
                dip_.reset();
                air_.reset();
                preparedRate_ = safeSr;
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            const int safeCh = std::min(ch, DspChainEngine::kMaxChannels);
            for (size_t f = 0; f < numFrames; ++f) {
                double* frame = data + f * (size_t)ch;
                for (int c = 0; c < safeCh; ++c) {
                    frame[c] = air_.tick(dip_.tick(frame[c], c), c);
                }
            }
        }
    private:
        int    preparedRate_ = 0;
        Biquad dip_;
        Biquad air_;
    };

// ── 5. STEREO STAGE (Split-Band Width / Mono Bass / Balance / Mono) ─────────
    class StereoStageModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::STEREO_STAGE; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            int safeSr = (sr > 0) ? sr : 44100;
            width_       = clampf(cfg.p[0], 0.0f, 2.0f);
            monoBelowHz_ = clampf(cfg.p[1], 0.0f, 450.0f);
            balance_     = clampf(cfg.p[2], -1.0f, 1.0f);
            monoMode_    = (cfg.p[3] >= 0.5f);

            balL_ = (balance_ > 0.0f) ? (1.0 - (double)balance_) : 1.0;
            balR_ = (balance_ < 0.0f) ? (1.0 + (double)balance_) : 1.0;

            if (monoBelowHz_ > 15.0f) {
                splitCoef_ = 1.0 - std::exp(-2.0 * M_PI * (double)monoBelowHz_ / (double)safeSr);
            } else {
                splitCoef_ = 0.0;
            }
            if (reset || preparedRate_ != safeSr) {
                lpL_ = 0.0;
                lpR_ = 0.0;
                preparedRate_ = safeSr;
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            if (ch != 2) return;
            const bool doSplit   = !monoMode_ && (splitCoef_ > 0.0);
            const bool doWidth   = !monoMode_ && (std::abs(width_ - 1.0f) > 0.005f);
            const bool doBalance = (std::abs(balance_) > 0.005f);

            for (size_t f = 0; f < numFrames; ++f) {
                double* frame = data + f * 2;
                double l = frame[0];
                double r = frame[1];

                if (monoMode_) {
                    double m = 0.5 * (l + r);
                    l = m; r = m;
                } else if (doSplit) {
                    lpL_ += splitCoef_ * (l - lpL_);
                    lpR_ += splitCoef_ * (r - lpR_);
                    double hpL = l - lpL_;
                    double hpR = r - lpR_;
                    double lowMono = 0.5 * (lpL_ + lpR_);
                    double midHi   = 0.5 * (hpL + hpR);
                    double sideHi  = 0.5 * (hpL - hpR) * (double)width_;
                    l = lowMono + midHi + sideHi;
                    r = lowMono + midHi - sideHi;
                } else if (doWidth) {
                    double mid  = 0.5 * (l + r);
                    double side = 0.5 * (l - r) * (double)width_;
                    l = mid + side;
                    r = mid - side;
                }

                if (doBalance) {
                    l *= balL_;
                    r *= balR_;
                }
                frame[0] = l;
                frame[1] = r;
            }
        }
    private:
        int    preparedRate_ = 0;
        float  width_        = 1.0f;
        float  monoBelowHz_  = 0.0f;
        float  balance_      = 0.0f;
        bool   monoMode_     = false;
        double balL_ = 1.0, balR_ = 1.0;
        double lpL_  = 0.0, lpR_  = 0.0;
        double splitCoef_ = 0.0;
    };

// ── 6. CROSSFEED (Meier/Bauer для наушников) ─────────────────────────────────
    class CrossfeedModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::CROSSFEED; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            int safeSr = (sr > 0) ? sr : 44100;
            level_ = clampf(cfg.p[0], 0.0f, 1.0f);
            if (reset || preparedRate_ != safeSr || delayL_.empty()) {
                int delaySamples = std::max(1, (int)std::lround(0.00028 * (double)safeSr));
                delayL_.assign((size_t)delaySamples, 0.0f);
                delayR_.assign((size_t)delaySamples, 0.0f);
                pos_ = 0;
                lpfL_ = 0.0;
                lpfR_ = 0.0;
                lpfCoef_ = 1.0 - std::exp(-2.0 * M_PI * 700.0 / (double)safeSr);
                preparedRate_ = safeSr;
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            if (ch != 2 || level_ <= 0.001f || delayL_.empty()) return;
            const double crossGain  = 0.42 * (double)level_;
            const double directGain = 1.0 - 0.25 * (double)level_;
            const int sz = (int)delayL_.size();

            for (size_t f = 0; f < numFrames; ++f) {
                double* frame = data + f * 2;
                double l = frame[0], r = frame[1];
                lpfL_ += lpfCoef_ * (l - lpfL_);
                lpfR_ += lpfCoef_ * (r - lpfR_);
                float dL = delayL_[pos_];
                float dR = delayR_[pos_];
                delayL_[pos_] = (float)lpfL_;
                delayR_[pos_] = (float)lpfR_;
                if (++pos_ >= sz) pos_ = 0;
                frame[0] = directGain * l + crossGain * (double)dR;
                frame[1] = directGain * r + crossGain * (double)dL;
            }
        }
    private:
        int                preparedRate_ = 0;
        float              level_        = 0.35f;
        std::vector<float> delayL_, delayR_;
        int                pos_     = 0;
        double             lpfL_    = 0.0, lpfR_ = 0.0;
        double             lpfCoef_ = 0.1;
    };

// ── 7. REVERB (Freeverb) ─────────────────────────────────────────────────────
    class ReverbModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::REVERB; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            int safeSr = (sr > 0) ? sr : 44100;
            roomSize_ = clampf(cfg.p[0], 0.0f, 1.0f);
            damping_  = clampf(cfg.p[1], 0.0f, 1.0f);
            wet_      = clampf(cfg.p[2], 0.0f, 1.0f);

            if (reset || preparedRate_ != safeSr) {
                static const int kComb[kNumCombs] = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
                static const int kAllp[kNumAllp]  = {556, 441, 341, 225};
                double scale = (double)safeSr / 44100.0;
                for (int i = 0; i < kNumCombs; ++i) {
                    comb_[0][i].resize(std::max(8, (int)std::lround(kComb[i] * scale)));
                    comb_[1][i].resize(std::max(8, (int)std::lround((kComb[i] + 23) * scale)));
                }
                for (int i = 0; i < kNumAllp; ++i) {
                    allp_[0][i].resize(std::max(8, (int)std::lround(kAllp[i] * scale)));
                    allp_[1][i].resize(std::max(8, (int)std::lround((kAllp[i] + 23) * scale)));
                }
                preparedRate_ = safeSr;
            }

            float fb = 0.70f + roomSize_ * 0.28f;
            float d1 = damping_ * 0.40f;
            float d2 = 1.0f - d1;
            for (int c = 0; c < 2; ++c) {
                for (int i = 0; i < kNumCombs; ++i) {
                    comb_[c][i].feedback = fb;
                    comb_[c][i].damp1    = d1;
                    comb_[c][i].damp2    = d2;
                }
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            if (ch != 2 || wet_ <= 0.001f) return;
            const double dryGain = 1.0 - 0.35 * (double)wet_;
            const double wetGain = 0.70 * (double)wet_;
            for (size_t f = 0; f < numFrames; ++f) {
                double* frame = data + f * 2;
                float monoIn = (float)((frame[0] + frame[1]) * 0.5 * 0.015);
                float outL = 0.0f, outR = 0.0f;
                for (int i = 0; i < kNumCombs; ++i) {
                    outL += comb_[0][i].process(monoIn);
                    outR += comb_[1][i].process(monoIn);
                }
                for (int i = 0; i < kNumAllp; ++i) {
                    outL = allp_[0][i].process(outL);
                    outR = allp_[1][i].process(outR);
                }
                frame[0] = frame[0] * dryGain + (double)outL * wetGain;
                frame[1] = frame[1] * dryGain + (double)outR * wetGain;
            }
        }
    private:
        static constexpr int kNumCombs = 8;
        static constexpr int kNumAllp  = 4;
        struct Comb {
            std::vector<float> buf; int pos = 0; float store = 0.0f, feedback = 0.5f, damp1 = 0.5f, damp2 = 0.5f;
            void resize(int n) { buf.assign(n > 1 ? n : 1, 0.0f); pos = 0; store = 0.0f; }
            inline float process(float in) {
                float out = buf[pos];
                store = out * damp2 + store * damp1;
                buf[pos] = in + store * feedback;
                if (++pos >= (int)buf.size()) pos = 0;
                return out;
            }
        };
        struct Allp {
            std::vector<float> buf; int pos = 0;
            void resize(int n) { buf.assign(n > 1 ? n : 1, 0.0f); pos = 0; }
            inline float process(float in) {
                float b = buf[pos];
                float out = -in + b;
                buf[pos] = in + b * 0.5f;
                if (++pos >= (int)buf.size()) pos = 0;
                return out;
            }
        };
        int   preparedRate_ = 0;
        float roomSize_ = 0.5f, damping_ = 0.5f, wet_ = 0.25f;
        Comb  comb_[2][kNumCombs];
        Allp  allp_[2][kNumAllp];
    };

// ── 8. TUBE WARMTH (мягкое асимметричное насыщение + DC-блокер) ──────────────
    class TubeWarmthModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::TUBE_WARMTH; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            int safeSr = (sr > 0) ? sr : 44100;
            drive_ = clampf(cfg.p[0], 0.0f, 1.0f);
            mix_   = clampf(cfg.p[1], 0.0f, 1.0f);
            dcR_   = 1.0 - (2.0 * M_PI * 15.0 / (double)safeSr);
            if (reset || preparedRate_ != safeSr) {
                std::memset(prevX_, 0, sizeof(prevX_));
                std::memset(prevY_, 0, sizeof(prevY_));
                preparedRate_ = safeSr;
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            if (drive_ <= 0.005f || mix_ <= 0.005f) return;
            const int safeCh = std::min(ch, DspChainEngine::kMaxChannels);
            const double k    = 1.0 + 3.2 * (double)drive_;
            const double bias = 0.14 * (double)drive_;
            const double biasOffset = std::tanh(bias);
            const double invNorm    = 1.0 / std::tanh(k);
            const double wet = (double)mix_;
            const double dry = 1.0 - wet;

            for (size_t f = 0; f < numFrames; ++f) {
                double* frame = data + f * (size_t)ch;
                for (int c = 0; c < safeCh; ++c) {
                    double x = frame[c];
                    double sat = (std::tanh(k * x + bias) - biasOffset) * invNorm;
                    // DC-блокер для удаления постоянной составляющей от асимметрии
                    double y = sat - prevX_[c] + dcR_ * prevY_[c];
                    prevX_[c] = sat;
                    prevY_[c] = y;
                    frame[c] = dry * x + wet * y;
                }
            }
        }
    private:
        int    preparedRate_ = 0;
        float  drive_ = 0.35f;
        float  mix_   = 0.50f;
        double dcR_   = 0.998;
        double prevX_[DspChainEngine::kMaxChannels] = {};
        double prevY_[DspChainEngine::kMaxChannels] = {};
    };

// ── 9. LIMITER (пик-лимитер + опциональный soft-knee клиппер) ────────────────
    class LimiterModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::LIMITER; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            int safeSr = (sr > 0) ? sr : 44100;
            double thrDb = clampd((double)cfg.p[0], -18.0, 0.0);
            double relMs = clampd((double)(cfg.p[1] > 1.0f ? cfg.p[1] : 80.0f), 10.0, 500.0);
            softKnee_    = (cfg.p[2] >= 0.5f);

            threshLin_ = std::pow(10.0, thrDb / 20.0);
            relCoef_   = std::exp(-1.0 / ((relMs / 1000.0) * (double)safeSr));
            if (reset || preparedRate_ != safeSr) {
                envGain_ = 1.0;
                preparedRate_ = safeSr;
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            for (size_t f = 0; f < numFrames; ++f) {
                double* frame = data + f * (size_t)ch;
                double peak = 0.0;
                for (int c = 0; c < ch; ++c) {
                    double a = std::abs(frame[c]);
                    if (a > peak) peak = a;
                }
                double target = (peak > threshLin_) ? (threshLin_ / peak) : 1.0;
                if (target < envGain_) {
                    envGain_ = target;
                } else {
                    envGain_ = target + relCoef_ * (envGain_ - target);
                }
                for (int c = 0; c < ch; ++c) {
                    double y = frame[c] * envGain_;
                    if (softKnee_) {
                        const double knee = threshLin_ * 0.85;
                        const double ay = std::abs(y);
                        if (ay > knee && threshLin_ > knee) {
                            double over = (ay - knee) / (threshLin_ - knee);
                            double s = knee + (threshLin_ - knee) * std::tanh(over);
                            y = (y >= 0.0) ? s : -s;
                        }
                    }
                    frame[c] = y;
                }
            }
        }
    private:
        int    preparedRate_ = 0;
        bool   softKnee_     = true;
        double threshLin_    = 0.944;
        double relCoef_      = 0.999;
        double envGain_      = 1.0;
    };

// ── 10. LOUDNESS_NORM (динамическая RMS-нормализация с anti-clipping и гейтом) ─
    class LoudnessNormModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::LOUDNESS_NORM; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            int safeSr = (sr > 0) ? sr : 44100;
            double targetDb   = clampd((double)cfg.p[0], -24.0, -6.0);
            double maxBoostDb = clampd((double)cfg.p[1], 0.0, 18.0);
            double speed      = clampd((double)cfg.p[2], 0.0, 1.0);

            targetRms_ = std::pow(10.0, targetDb / 20.0);
            maxGain_   = std::pow(10.0, maxBoostDb / 20.0);
            minGain_   = std::pow(10.0, -24.0 / 20.0);

            double rmsTau = 0.65 - 0.40 * speed;
            double attTau = 0.16 - 0.10 * speed;
            double relTau = 2.60 - 2.15 * speed;

            rmsCoef_  = std::exp(-1.0 / (rmsTau * (double)safeSr));
            attCoef_  = std::exp(-1.0 / (attTau * (double)safeSr));
            relCoef_  = std::exp(-1.0 / (relTau * (double)safeSr));
            idleCoef_ = std::exp(-1.0 / (4.0 * (double)safeSr));

            if (reset || preparedRate_ != safeSr) {
                rmsSq_        = targetRms_ * targetRms_;
                curGain_      = 1.0;
                preparedRate_ = safeSr;
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            if (ch <= 0) return;
            constexpr double kGateSq  = 6.31e-6; // -52 dBFS
            constexpr double kCeiling = 0.944;   // -0.5 dBFS защита от клиппинга
            const double invCh = 1.0 / (double)ch;

            for (size_t f = 0; f < numFrames; ++f) {
                double* frame = data + f * (size_t)ch;
                double sumSq = 0.0;
                double peak  = 0.0;
                for (int c = 0; c < ch; ++c) {
                    double x = frame[c];
                    sumSq += x * x;
                    double ax = std::abs(x);
                    if (ax > peak) peak = ax;
                }
                double meanSq = sumSq * invCh;
                rmsSq_ = rmsCoef_ * rmsSq_ + (1.0 - rmsCoef_) * meanSq;

                if (rmsSq_ > kGateSq) {
                    double rms = std::sqrt(rmsSq_);
                    double desired = clampd(targetRms_ / std::max(rms, 1e-6), minGain_, maxGain_);
                    double coef = (desired < curGain_) ? attCoef_ : relCoef_;
                    curGain_ = desired + coef * (curGain_ - desired);
                } else {
                    curGain_ = 1.0 + idleCoef_ * (curGain_ - 1.0);
                }

                if (peak * curGain_ > kCeiling && peak > 1e-9) {
                    double safeGain = kCeiling / peak;
                    if (safeGain < curGain_) curGain_ = safeGain;
                }

                for (int c = 0; c < ch; ++c) {
                    frame[c] *= curGain_;
                }
            }
        }
    private:
        int    preparedRate_ = 0;
        double targetRms_    = 0.1995; // -14 dBFS
        double maxGain_      = 2.818;  // +9 dB
        double minGain_      = 0.0631; // -24 dB
        double rmsCoef_      = 0.9999;
        double attCoef_      = 0.9998;
        double relCoef_      = 0.99998;
        double idleCoef_     = 0.99999;
        double rmsSq_        = 0.0398;
        double curGain_      = 1.0;
    };

// ── 11. REPLAYGAIN (применение тегов ReplayGain с выбором Track/Album, преампом и защитой от клиппинга)
    class ReplayGainModule final : public IDspModule {
    public:
        DspNodeType type() const override { return DspNodeType::REPLAYGAIN; }
        void configure(const DspNodeConfig& cfg, int sr, int, bool reset) override {
            const bool albumMode       = (cfg.p[0] >= 0.5f);
            const double preampDb      = clampd((double)cfg.p[1], -15.0, 15.0);
            const bool preventClipping = (cfg.p[2] >= 0.5f);
            const ReplayGainTags& rg   = cfg.replayGain;

            bool hasGain = false;
            double tagGainDb = 0.0;
            bool hasPeak = false;
            double peak = 1.0;

            if (albumMode && rg.hasAlbumGain) {
                hasGain   = true;
                tagGainDb = (double)rg.albumGainDb;
                if (rg.hasAlbumPeak && rg.albumPeak > 0.0f) {
                    hasPeak = true;
                    peak    = (double)rg.albumPeak;
                } else if (rg.hasTrackPeak && rg.trackPeak > 0.0f) {
                    hasPeak = true;
                    peak    = (double)rg.trackPeak;
                }
            } else if (rg.hasTrackGain) {
                hasGain   = true;
                tagGainDb = (double)rg.trackGainDb;
                if (rg.hasTrackPeak && rg.trackPeak > 0.0f) {
                    hasPeak = true;
                    peak    = (double)rg.trackPeak;
                }
            } else if (!albumMode && rg.hasAlbumGain) {
                hasGain   = true;
                tagGainDb = (double)rg.albumGainDb;
                if (rg.hasAlbumPeak && rg.albumPeak > 0.0f) {
                    hasPeak = true;
                    peak    = (double)rg.albumPeak;
                }
            }

            double gainLinear = 1.0;
            if (hasGain) {
                gainLinear = std::pow(10.0, (tagGainDb + preampDb) / 20.0);
                if (preventClipping && hasPeak && peak > 0.0 && (gainLinear * peak) > 1.0) {
                    gainLinear = 1.0 / peak;
                }
            }

            targetGain_ = gainLinear;
            smoothCoef_ = 1.0 - std::exp(-1.0 / (0.005 * std::max(8000, sr)));
            if (reset || !inited_) {
                currentGain_ = targetGain_;
                inited_ = true;
            }
        }
        void process(double* data, size_t numFrames, int ch) override {
            if (std::abs(currentGain_ - 1.0) < 1e-7 && std::abs(targetGain_ - 1.0) < 1e-7) {
                return;
            }
            for (size_t f = 0; f < numFrames; ++f) {
                currentGain_ += smoothCoef_ * (targetGain_ - currentGain_);
                double* frame = data + f * (size_t)ch;
                for (int c = 0; c < ch; ++c) frame[c] *= currentGain_;
            }
        }
    private:
        bool   inited_      = false;
        double currentGain_ = 1.0;
        double targetGain_  = 1.0;
        double smoothCoef_  = 0.01;
    };

} // namespace

// ─────────────────────────────────────────────────────────────────────────────
// DspChainEngine
// ─────────────────────────────────────────────────────────────────────────────

std::unique_ptr<IDspModule> DspChainEngine::createModule(DspNodeType type) {
    switch (type) {
        case DspNodeType::PREAMP:          return std::make_unique<PreampModule>();
        case DspNodeType::PARAMETRIC_EQ:   return std::make_unique<ParametricEqModule>();
        case DspNodeType::SUBSONIC_HPF:    return std::make_unique<SubsonicHpfModule>();
        case DspNodeType::HARMONIC_BASS:   return std::make_unique<HarmonicBassModule>();
        case DspNodeType::SPEAKER_CLARITY: return std::make_unique<SpeakerClarityModule>();
        case DspNodeType::STEREO_STAGE:    return std::make_unique<StereoStageModule>();
        case DspNodeType::CROSSFEED:       return std::make_unique<CrossfeedModule>();
        case DspNodeType::REVERB:          return std::make_unique<ReverbModule>();
        case DspNodeType::TUBE_WARMTH:     return std::make_unique<TubeWarmthModule>();
        case DspNodeType::LIMITER:         return std::make_unique<LimiterModule>();
        case DspNodeType::LOUDNESS_NORM:   return std::make_unique<LoudnessNormModule>();
        case DspNodeType::REPLAYGAIN:      return std::make_unique<ReplayGainModule>();
        default:                           return nullptr;
    }
}

void DspChainEngine::sync(const DspChainConfig& cfg,
                          int sampleRate, int channels, bool forceReset) {
    masterEnabled_ = cfg.masterEnabled;

    std::vector<ActiveSlot> nextSlots;
    nextSlots.reserve(cfg.nodes.size());

    for (size_t i = 0; i < cfg.nodes.size(); ++i) {
        const DspNodeConfig& nc = cfg.nodes[i];
        std::unique_ptr<IDspModule> reused;

        // Ищем существующий модуль с тем же id и типом, чтобы сохранить состояние фильтров
        for (size_t j = 0; j < slots_.size(); ++j) {
            if (slots_[j].module && slots_[j].id == nc.id && slots_[j].type == nc.type) {
                reused = std::move(slots_[j].module);
                break;
            }
        }

        bool isNew = !reused;
        if (isNew) {
            reused = createModule(nc.type);
        }
        if (!reused) continue;

        if (nc.type == DspNodeType::REPLAYGAIN) {
            DspNodeConfig rgCfg = nc;
            rgCfg.replayGain = cfg.replayGain;
            reused->configure(rgCfg, sampleRate, channels, forceReset || isNew);
        } else {
            reused->configure(nc, sampleRate, channels, forceReset || isNew);
        }

        ActiveSlot slot;
        slot.id      = nc.id;
        slot.type    = nc.type;
        slot.enabled = nc.enabled;
        slot.module  = std::move(reused);
        nextSlots.push_back(std::move(slot));
    }

    slots_ = std::move(nextSlots);
}

void DspChainEngine::process(double* data, size_t numFrames, int channels) {
    if (!masterEnabled_) return;
    for (size_t i = 0; i < slots_.size(); ++i) {
        if (slots_[i].enabled && slots_[i].module) {
            slots_[i].module->process(data, numFrames, channels);
        }
    }
}

bool DspChainEngine::isEmptyOrBypass() const {
    if (!masterEnabled_) return true;
    for (size_t i = 0; i < slots_.size(); ++i) {
        if (slots_[i].enabled && slots_[i].module) return false;
    }
    return true;
}