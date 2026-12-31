package com.dxrkfuture.usbhuskplayer

import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity
import com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryEntity
import com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager
import com.dxrkfuture.usbhuskplayer.Utils.RecommendationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioHistoryAndAutoQueueTest {

    @Test
    fun `formatRadioCopyText formats artist and title cleanly`() {
        assertEquals(
            "Horus - Завтра наступает вчера",
            RadioHistoryManager.formatRadioCopyText(" Horus ", " Завтра наступает вчера ")
        )
        assertEquals(
            "Nightcall",
            RadioHistoryManager.formatRadioCopyText("   ", "Nightcall")
        )
        assertEquals(
            "Daft Punk",
            RadioHistoryManager.formatRadioCopyText("Daft Punk", "")
        )
    }

    @Test
    fun `isMeaningfulRadioTrack skips station placeholder and generic label`() {
        assertFalse(
            RadioHistoryManager.isMeaningfulRadioTrack(
                stationName = "SomaFM Groove Salad",
                artist = "SomaFM Groove Salad",
                title = "SomaFM Groove Salad",
                fallbackRadioLabel = "Интернет-радио"
            )
        )
        assertFalse(
            RadioHistoryManager.isMeaningfulRadioTrack(
                stationName = "Nightwave Plaza",
                artist = "Интернет-радио",
                title = "Интернет-радио",
                fallbackRadioLabel = "Интернет-радио"
            )
        )
        assertTrue(
            RadioHistoryManager.isMeaningfulRadioTrack(
                stationName = "Nightwave Plaza",
                artist = "Macintosh Plus",
                title = "Lisa Frank 420",
                fallbackRadioLabel = "Интернет-радио"
            )
        )
    }

    @Test
    fun `isLiveRadioTrack distinguishes live radio from remote tracks with duration and local files`() {
        val radioStream = AudioFile(
            name = "Midnight City",
            path = "https://stream.example.com/live.mp3",
            extension = "mp3",
            metadata = mapOf("isLiveStream" to "true", "duration" to "0")
        )
        val radioUrlNoDuration = AudioFile(
            name = "Live Feed",
            path = "http://radio.example.org/aac",
            extension = "aac"
        )
        val subsonicRemoteTrack = AudioFile(
            name = "Time",
            path = "https://subsonic.example.com/rest/stream?id=42",
            extension = "flac",
            metadata = mapOf("duration" to "253000")
        )
        val localFile = AudioFile(
            name = "Track.flac",
            path = "/storage/emulated/0/Music/Track.flac",
            extension = "flac"
        )

        assertTrue(RadioHistoryManager.isLiveRadioTrack(radioStream))
        assertTrue(RadioHistoryManager.isLiveRadioTrack(radioUrlNoDuration))
        assertFalse(RadioHistoryManager.isLiveRadioTrack(subsonicRemoteTrack))
        assertFalse(RadioHistoryManager.isLiveRadioTrack(localFile))
    }

    @Test
    fun `matchSavedRadioToLocalTracks matches only saved entries to downloaded local files`() {
        val savedEntry = RadioHistoryEntity(
            id = 1L,
            artist = "Kavinsky",
            title = "Nightcall",
            stationName = "Synthwave FM",
            streamUrl = "https://synth.fm/stream",
            isSaved = true
        )
        val unsavedEntry = RadioHistoryEntity(
            id = 2L,
            artist = "Perturbator",
            title = "Future Club",
            stationName = "Synthwave FM",
            streamUrl = "https://synth.fm/stream",
            isSaved = false
        )

        val localNightcall = AudioFile(
            name = "Kavinsky - Nightcall.flac",
            path = "/storage/Music/Kavinsky - Nightcall.flac",
            extension = "flac",
            metadata = mapOf("title" to "Nightcall", "artist" to "Kavinsky")
        )
        val localPerturbator = AudioFile(
            name = "Future Club.flac",
            path = "/storage/Music/Future Club.flac",
            extension = "flac",
            metadata = mapOf("title" to "Future Club", "artist" to "Perturbator")
        )
        val remoteStreamSameTitle = AudioFile(
            name = "Nightcall",
            path = "https://cdn.example.com/nightcall.mp3",
            extension = "mp3",
            metadata = mapOf("title" to "Nightcall", "artist" to "Kavinsky")
        )

        val matches = RadioHistoryManager.matchSavedRadioToLocalTracks(
            savedRadio = listOf(savedEntry, unsavedEntry),
            localTracks = listOf(remoteStreamSameTitle, localNightcall, localPerturbator)
        )

        assertEquals(1, matches.size)
        assertEquals(localNightcall.path, matches.first().localTrack.path)
        assertEquals(savedEntry.id, matches.first().radioEntry.id)
    }

    @Test
    fun `similar ranking skips already queued paths cleanly`() {
        val seed = AudioFile(name = "Seed", path = "/m/seed.flac", extension = "flac")
        val t1 = AudioFile(name = "Close 1", path = "/m/close1.flac", extension = "flac")
        val t2 = AudioFile(name = "Close 2", path = "/m/close2.flac", extension = "flac")

        val metaMap = mapOf(
            seed.path to AudioMetadataEntity(path = seed.path, artist = "A", genre = "Phonk", bpm = 128f),
            t1.path to AudioMetadataEntity(path = t1.path, artist = "A", genre = "Phonk", bpm = 129f),
            t2.path to AudioMetadataEntity(path = t2.path, artist = "B", genre = "Phonk", bpm = 126f)
        )
        val profiles = RecommendationEngine.buildProfiles(
            tracks = listOf(seed, t1, t2),
            metadataByPath = metaMap,
            stats = emptyList(),
            favoritePaths = emptySet()
        )
        val seedProfile = profiles.first { it.track.path == seed.path }
        val ranked = RecommendationEngine.buildSimilarTracks(seedProfile, profiles, limit = profiles.size)
        val excludePaths = setOf(seed.path, t1.path)
        val next = ranked.firstOrNull { it.path !in excludePaths }

        assertNotEquals(t1.path, next?.path)
        assertEquals(t2.path, next?.path)
    }
}
