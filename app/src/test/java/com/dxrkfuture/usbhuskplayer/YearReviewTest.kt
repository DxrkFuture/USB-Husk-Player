package com.dxrkfuture.usbhuskplayer

import com.dxrkfuture.usbhuskplayer.Utils.ListeningStatsManager
import com.dxrkfuture.usbhuskplayer.Utils.MonthlyListeningStatEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class YearReviewTest {

    @Test
    fun `resolveYearReviewWindow active only Dec 20 through Jan 10`() {
        val beforeWindow = ListeningStatsManager.resolveYearReviewWindow(LocalDate.of(2026, 12, 19))
        assertFalse(beforeWindow.isSeasonalWindow)

        val decStart = ListeningStatsManager.resolveYearReviewWindow(LocalDate.of(2026, 12, 20))
        assertTrue(decStart.isSeasonalWindow)
        assertEquals(2026, decStart.reviewYear)

        val decEnd = ListeningStatsManager.resolveYearReviewWindow(LocalDate.of(2026, 12, 31))
        assertTrue(decEnd.isSeasonalWindow)
        assertEquals(2026, decEnd.reviewYear)

        val janStart = ListeningStatsManager.resolveYearReviewWindow(LocalDate.of(2027, 1, 1))
        assertTrue(janStart.isSeasonalWindow)
        assertEquals(2026, janStart.reviewYear)

        val janEnd = ListeningStatsManager.resolveYearReviewWindow(LocalDate.of(2027, 1, 10))
        assertTrue(janEnd.isSeasonalWindow)
        assertEquals(2026, janEnd.reviewYear)

        val afterWindow = ListeningStatsManager.resolveYearReviewWindow(LocalDate.of(2027, 1, 11))
        assertFalse(afterWindow.isSeasonalWindow)
    }

    @Test
    fun `buildYearReviewSummary aggregates monthly favorite track and artists`() {
        val rows = listOf(
            MonthlyListeningStatEntity(
                yearMonth = 202603,
                trackPath = "/m/t1.flac",
                trackTitle = "Track One",
                artist = "HORUS, Зараза",
                playCount = 4,
                listenedMs = 800_000L
            ),
            MonthlyListeningStatEntity(
                yearMonth = 202603,
                trackPath = "/m/t2.flac",
                trackTitle = "Track Two",
                artist = "HORUS",
                playCount = 7,
                listenedMs = 1_400_000L
            ),
            MonthlyListeningStatEntity(
                yearMonth = 202612,
                trackPath = "/m/t1.flac",
                trackTitle = "Track One",
                artist = "HORUS, Зараза",
                playCount = 5,
                listenedMs = 1_000_000L
            )
        )

        val summary = ListeningStatsManager.buildYearReviewSummary(
            year = 2026,
            stats = rows,
            unknownArtist = "Unknown Artist",
            unknownTrack = "Unknown"
        )

        assertTrue(ListeningStatsManager.hasEnoughListeningForYearReview(summary))
        assertEquals(16, summary.totalPlays)
        assertEquals(2, summary.uniqueTracksCount)
        assertEquals("/m/t1.flac", summary.topTracks.first().path)
        assertEquals("HORUS", summary.topArtists.first().name)
        assertEquals(16, summary.topArtists.first().playCount)

        val march = summary.months.first { it.month == 3 }
        assertEquals("/m/t2.flac", march.favoriteTrack?.path)
        assertEquals("HORUS", march.favoriteArtists.first().name)
        assertEquals(11, march.favoriteArtists.first().playCount)

        val april = summary.months.first { it.month == 4 }
        assertNull(april.favoriteTrack)
        assertTrue(april.favoriteArtists.isEmpty())
    }

    @Test
    fun `hasEnoughListeningForYearReview requires threshold`() {
        val sparseRows = listOf(
            MonthlyListeningStatEntity(
                yearMonth = 202612,
                trackPath = "/m/t1.flac",
                trackTitle = "Track One",
                artist = "Artist",
                playCount = 3,
                listenedMs = 500_000L
            )
        )
        val summary = ListeningStatsManager.buildYearReviewSummary(
            year = 2026,
            stats = sparseRows,
            unknownArtist = "Unknown Artist",
            unknownTrack = "Unknown"
        )
        assertFalse(ListeningStatsManager.hasEnoughListeningForYearReview(summary))
    }

    @Test
    fun `computeSessionDeltas skips play count for live radio and resumed segments`() {
        assertEquals(
            Triple(0, 0, 0),
            ListeningStatsManager.computeSessionDeltas(
                isLiveRadio = true,
                startedAtMs = 0L,
                listenedMs = 95_000L,
                completedNaturally = false,
                durationMs = 0L
            )
        )
        assertEquals(
            Triple(0, 0, 0),
            ListeningStatsManager.computeSessionDeltas(
                isLiveRadio = false,
                startedAtMs = 45_000L,
                listenedMs = 30_000L,
                completedNaturally = false,
                durationMs = 180_000L
            )
        )
        assertEquals(
            Triple(1, 0, 0),
            ListeningStatsManager.computeSessionDeltas(
                isLiveRadio = false,
                startedAtMs = 0L,
                listenedMs = 25_000L,
                completedNaturally = false,
                durationMs = 180_000L
            )
        )
    }

    @Test
    fun `buildYearReviewSummary keeps radio time but prevents radio restarts from winning favorite track`() {
        val radioUrl = "https://stream.radio.example/live.mp3"
        val rows = listOf(
            MonthlyListeningStatEntity(
                yearMonth = 202612,
                trackPath = radioUrl,
                trackTitle = "poster boy",
                artist = "2HOLLIS",
                playCount = 4,
                listenedMs = 360_000L
            ),
            MonthlyListeningStatEntity(
                yearMonth = 202612,
                trackPath = "/m/real.flac",
                trackTitle = "Real Song",
                artist = "Horus",
                playCount = 2,
                listenedMs = 300_000L
            )
        )

        val summary = ListeningStatsManager.buildYearReviewSummary(
            year = 2026,
            stats = rows,
            unknownArtist = "Unknown Artist",
            unknownTrack = "Unknown",
            liveRadioUrls = setOf(radioUrl)
        )

        assertEquals(660_000L, summary.totalListenedMs)
        assertEquals(2, summary.totalPlays)
        assertEquals("/m/real.flac", summary.topTracks.first().path)
        assertEquals("Horus", summary.topArtists.first().name)
    }
}
