package com.dxrkfuture.usbhuskplayer

import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity
import com.dxrkfuture.usbhuskplayer.Utils.MixKind
import com.dxrkfuture.usbhuskplayer.Utils.MonthlyListeningStatEntity
import com.dxrkfuture.usbhuskplayer.Utils.RecommendationEngine
import com.dxrkfuture.usbhuskplayer.Utils.ReplayGainUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationEngineTest {

    @Test
    fun `parseNativeAnalysis parses 9-float acoustic array and legacy 3-float array`() {
        val legacy = ReplayGainUtils.parseNativeAnalysis(floatArrayOf(-4.5f, 0.95f, -13.5f))
        assertNotNull(legacy)
        assertEquals(-4.5f, legacy!!.gainDb, 0.001f)

        val full = ReplayGainUtils.parseNativeAnalysis(
            floatArrayOf(-6.0f, 0.98f, -12.0f, 132.0f, 4.5f, 0.48f, 0.34f, 0.18f, 9.2f)
        )
        assertNotNull(full)
        assertEquals(132.0f, full!!.bpm!!, 0.01f)
        assertEquals(4.5f, full.loudnessRange!!, 0.01f)
        assertEquals(0.48f, full.bassRatio!!, 0.01f)
        assertEquals(9.2f, full.crestDb!!, 0.01f)
    }

    @Test
    fun `buildSimilarTracks ranks acoustically similar track higher even without genre tags`() {
        val seed = AudioFile(name = "Seed Phonk", path = "/m/seed.flac", extension = "flac")
        val similarBass = AudioFile(name = "Bass Twin", path = "/m/twin.flac", extension = "flac")
        val slowAcoustic = AudioFile(name = "Slow Piano", path = "/m/piano.flac", extension = "flac")

        val metaMap = mapOf(
            seed.path to AudioMetadataEntity(
                path = seed.path, title = "Seed Phonk", artist = "Artist A",
                bpm = 130f, integratedLufs = -10f, loudnessRange = 4f,
                bassRatio = 0.50f, midRatio = 0.32f, highRatio = 0.18f, crestDb = 8f
            ),
            similarBass.path to AudioMetadataEntity(
                path = similarBass.path, title = "Bass Twin", artist = "Artist B",
                bpm = 132f, integratedLufs = -10.5f, loudnessRange = 4.2f,
                bassRatio = 0.48f, midRatio = 0.33f, highRatio = 0.19f, crestDb = 8.5f
            ),
            slowAcoustic.path to AudioMetadataEntity(
                path = slowAcoustic.path, title = "Slow Piano", artist = "Artist C",
                bpm = 72f, integratedLufs = -20f, loudnessRange = 12f,
                bassRatio = 0.18f, midRatio = 0.55f, highRatio = 0.27f, crestDb = 16f
            )
        )

        val profiles = RecommendationEngine.buildProfiles(
            tracks = listOf(seed, similarBass, slowAcoustic),
            metadataByPath = metaMap,
            stats = emptyList(),
            favoritePaths = emptySet()
        )
        val queue = RecommendationEngine.buildSimilarTracks(profiles.first(), profiles, limit = 5)
        assertEquals(similarBass.path, queue.first().path)
    }

    @Test
    fun `buildMixes separates recently played from truly frequent and stops stuffing hiphop into phonk`() {
        val tracks = (1..4).map { i ->
            AudioFile(name = "Phonk $i", path = "/m/p$i.flac", extension = "flac")
        } + (1..4).map { i ->
            AudioFile(name = "Chill $i", path = "/m/c$i.flac", extension = "flac")
        } + (1..3).map { i ->
            AudioFile(name = "Rap $i", path = "/m/r$i.flac", extension = "flac")
        }

        val metaMap = tracks.associate { tr ->
            when {
                tr.path.contains("/p") -> tr.path to AudioMetadataEntity(
                    path = tr.path, title = tr.name, artist = "Phonk Artist", genre = "Phonk",
                    bpm = 136f, integratedLufs = -9.5f, loudnessRange = 3.8f,
                    bassRatio = 0.47f, midRatio = 0.35f, highRatio = 0.18f, crestDb = 7.5f
                )
                tr.path.contains("/r") -> tr.path to AudioMetadataEntity(
                    path = tr.path, title = tr.name, artist = "Rap Artist", genre = "Hip-Hop",
                    bpm = 92f, integratedLufs = -10.5f, loudnessRange = 5.0f,
                    bassRatio = 0.33f, midRatio = 0.46f, highRatio = 0.21f, crestDb = 9.0f
                )
                else -> tr.path to AudioMetadataEntity(
                    path = tr.path, title = tr.name, artist = "Chill Artist", genre = "Ambient",
                    bpm = 82f, integratedLufs = -17f, loudnessRange = 9.0f,
                    bassRatio = 0.20f, midRatio = 0.52f, highRatio = 0.28f, crestDb = 14.5f
                )
            }
        }

        val stats = listOf(
            MonthlyListeningStatEntity(
                yearMonth = 202612, trackPath = "/m/p1.flac",
                trackTitle = "Phonk 1", artist = "Phonk Artist", playCount = 8, listenedMs = 900_000L, lastPlayedAt = 300L
            ),
            MonthlyListeningStatEntity(
                yearMonth = 202612, trackPath = "/m/p2.flac",
                trackTitle = "Phonk 2", artist = "Phonk Artist", playCount = 5, listenedMs = 600_000L, lastPlayedAt = 200L
            ),
            MonthlyListeningStatEntity(
                yearMonth = 202612, trackPath = "/m/r1.flac",
                trackTitle = "Rap 1", artist = "Rap Artist", playCount = 1, listenedMs = 180_000L, lastPlayedAt = 500L
            )
        )

        val mixes = RecommendationEngine.buildMixes(
            tracks = tracks,
            metadataByPath = metaMap,
            stats = stats,
            favoritePaths = emptySet(),
            currentTrack = tracks.first()
        )

        val kinds = mixes.map { it.kind }.toSet()
        assertTrue(MixKind.RECENTLY_PLAYED in kinds)
        assertTrue(MixKind.MOST_PLAYED in kinds)
        assertTrue(MixKind.PHONK_BASS in kinds)
        assertTrue(MixKind.ENERGETIC in kinds)
        assertTrue(MixKind.CHILL in kinds)
        assertTrue(MixKind.GENRE in kinds)

        val mostPlayedPaths = mixes.first { it.kind == MixKind.MOST_PLAYED }.tracks.map { it.path }.toSet()
        assertTrue("/m/p1.flac" in mostPlayedPaths)
        assertTrue("/m/p2.flac" in mostPlayedPaths)
        assertTrue("/m/r1.flac" !in mostPlayedPaths)

        val recentPaths = mixes.first { it.kind == MixKind.RECENTLY_PLAYED }.tracks.map { it.path }
        assertEquals("/m/r1.flac", recentPaths.first())

        val phonkPaths = mixes.first { it.kind == MixKind.PHONK_BASS }.tracks.map { it.path }.toSet()
        assertTrue(phonkPaths.none { it.contains("/r") })
    }
}
