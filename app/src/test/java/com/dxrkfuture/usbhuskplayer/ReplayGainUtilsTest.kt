package com.dxrkfuture.usbhuskplayer.Utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayGainUtilsTest {

    @Test
    fun `lufsToTrackGainDb computes -18 LUFS reference gain and clamps bounds`() {
        assertEquals(-6.0f, ReplayGainUtils.lufsToTrackGainDb(-12.0f), 0.001f)
        assertEquals(4.5f, ReplayGainUtils.lufsToTrackGainDb(-22.5f), 0.001f)
        assertEquals(0.0f, ReplayGainUtils.lufsToTrackGainDb(-18.0f), 0.001f)
        assertEquals(30.0f, ReplayGainUtils.lufsToTrackGainDb(-65.0f), 0.001f)
        assertEquals(-30.0f, ReplayGainUtils.lufsToTrackGainDb(20.0f), 0.001f)
        assertEquals(0.0f, ReplayGainUtils.lufsToTrackGainDb(Float.NEGATIVE_INFINITY), 0.001f)
    }

    @Test
    fun `parseNativeAnalysis validates array shape and finiteness`() {
        assertNull(ReplayGainUtils.parseNativeAnalysis(null))
        assertNull(ReplayGainUtils.parseNativeAnalysis(floatArrayOf(-5f, 0.9f)))
        assertNull(ReplayGainUtils.parseNativeAnalysis(floatArrayOf(Float.NaN, 0.9f, -13f)))

        val parsed = ReplayGainUtils.parseNativeAnalysis(floatArrayOf(-5.25f, 0.91f, -12.75f))
        assertEquals(-5.25f, parsed!!.gainDb, 0.001f)
        assertEquals(0.91f, parsed.peak, 0.001f)
        assertEquals(-12.75f, parsed.lufs, 0.001f)
    }

    @Test
    fun `supportsLoudnessAnalysis accepts PCM formats and skips DSD and network streams`() {
        assertTrue(ReplayGainUtils.supportsLoudnessAnalysis("/music/track.flac"))
        assertTrue(ReplayGainUtils.supportsLoudnessAnalysis("/music/track.MP3"))
        assertTrue(ReplayGainUtils.supportsLoudnessAnalysis("/music/track.m4a"))
        assertFalse(ReplayGainUtils.supportsLoudnessAnalysis("/music/track.dsf"))
        assertFalse(ReplayGainUtils.supportsLoudnessAnalysis("/music/track.DFF"))
        assertFalse(ReplayGainUtils.supportsLoudnessAnalysis("https://example.com/song.flac"))
        assertFalse(ReplayGainUtils.supportsLoudnessAnalysis(""))
    }

    @Test
    fun `filterPendingAnalysisPaths preserves only scanned PCM tracks missing ReplayGain`() {
        val missing = listOf(
            "/music/a.flac",
            "/music/b.dsf",
            "/music/orphaned.mp3",
            "http://stream.local/live.aac"
        )
        val scanned = setOf("/music/a.flac", "/music/b.dsf")
        assertEquals(
            listOf("/music/a.flac"),
            ReplayGainUtils.filterPendingAnalysisPaths(missing, scanned)
        )
    }
}
