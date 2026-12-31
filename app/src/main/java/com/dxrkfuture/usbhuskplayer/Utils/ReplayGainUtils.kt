package com.dxrkfuture.usbhuskplayer.Utils

import java.util.Locale

internal data class FallbackReplayGain(
    val gainDb: Float,
    val peak: Float,
    val lufs: Float,
    val bpm: Float? = null,
    val loudnessRange: Float? = null,
    val bassRatio: Float? = null,
    val midRatio: Float? = null,
    val highRatio: Float? = null,
    val crestDb: Float? = null
)

internal object ReplayGainUtils {
    const val REPLAYGAIN_REFERENCE_LUFS = -18.0f
    const val MIN_GAIN_DB = -30.0f
    const val MAX_GAIN_DB = 30.0f

    private val NON_PCM_EXTENSIONS = setOf("dsf", "dff", "iso")

    fun supportsLoudnessAnalysis(path: String): Boolean {
        if (path.isBlank()) return false
        if (com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl(path)) return false
        val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext.isNotEmpty() && ext !in NON_PCM_EXTENSIONS
    }

    fun lufsToTrackGainDb(integratedLufs: Float): Float {
        if (!integratedLufs.isFinite()) return 0f
        return (REPLAYGAIN_REFERENCE_LUFS - integratedLufs).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
    }

    fun parseNativeAnalysis(values: FloatArray?): FallbackReplayGain? {
        if (values == null || values.size < 3) return null
        val gainDb = values[0]
        val peak = values[1]
        val lufs = values[2]
        if (!gainDb.isFinite() || !peak.isFinite() || !lufs.isFinite()) return null

        fun finiteOrNull(idx: Int): Float? =
            if (idx < values.size && values[idx].isFinite()) values[idx] else null

        return FallbackReplayGain(
            gainDb = gainDb.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB),
            peak = peak.coerceAtLeast(0f),
            lufs = lufs,
            bpm = finiteOrNull(3)?.takeIf { it > 0f },
            loudnessRange = finiteOrNull(4)?.coerceIn(0f, 40f),
            bassRatio = finiteOrNull(5)?.coerceIn(0f, 1f),
            midRatio = finiteOrNull(6)?.coerceIn(0f, 1f),
            highRatio = finiteOrNull(7)?.coerceIn(0f, 1f),
            crestDb = finiteOrNull(8)?.coerceIn(0f, 40f)
        )
    }

    fun filterPendingAnalysisPaths(
        missingPaths: List<String>,
        allowedPaths: Set<String>?
    ): List<String> {
        return missingPaths.filter { path ->
            (allowedPaths == null || path in allowedPaths) && supportsLoudnessAnalysis(path)
        }
    }
}
