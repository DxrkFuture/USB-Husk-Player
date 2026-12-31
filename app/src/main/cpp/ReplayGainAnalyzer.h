#pragma once

#include <string>

struct ReplayGainAnalysisResult {
    bool valid = false;
    float trackGainDb = 0.0f;
    float trackPeak = 0.0f;
    float integratedLufs = 0.0f;
    float bpm = 0.0f;
    float loudnessRange = 0.0f;
    float bassRatio = 0.0f;
    float midRatio = 0.0f;
    float highRatio = 0.0f;
    float crestDb = 0.0f;
};

namespace ReplayGainAnalyzer {
ReplayGainAnalysisResult analyzeFile(const std::string& filepath);
} // namespace ReplayGainAnalyzer
