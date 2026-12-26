package com.dxrkfuture.usbhuskplayer.Utils

import com.dxrkfuture.usbhuskplayer.computeFastScrollerBubbleOffsetY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryGroupingUtilsTest {

    @Test
    fun `parseArtists handles multi-artist separators without breaking AC-DC`() {
        assertEquals(
            listOf("Artist A", "Artist B", "Artist C"),
            LibraryGroupingUtils.parseArtists("Artist A, Artist B feat. Artist C", "Unknown Artist")
        )
        assertEquals(
            listOf("AC/DC", "Guest"),
            LibraryGroupingUtils.parseArtists("AC/DC; Guest", "Unknown Artist")
        )
        assertEquals(
            listOf("Artist One", "Artist Two"),
            LibraryGroupingUtils.parseArtists("Artist One / Artist Two", "Unknown Artist")
        )
        assertEquals(
            listOf("Unknown Artist"),
            LibraryGroupingUtils.parseArtists("Неизвестный исполнитель", "Unknown Artist")
        )
    }

    @Test
    fun `buildAlbumGroups separates same album title by artist and sorts tracks by disc and track number`() {
        val tracks = listOf(
            AudioFile(
                name = "B Track 2",
                path = "/m/b2.flac",
                extension = "flac",
                metadata = mapOf("album" to "Greatest Hits", "artist" to "Band One", "disc" to "1", "track" to "2")
            ),
            AudioFile(
                name = "A Track 1",
                path = "/m/a1.flac",
                extension = "flac",
                metadata = mapOf("album" to "Greatest Hits", "artist" to "Band One", "disc" to "1", "track" to "1")
            ),
            AudioFile(
                name = "Other Band Hit",
                path = "/m/other.flac",
                extension = "flac",
                metadata = mapOf("album" to "Greatest Hits", "artist" to "Band Two", "track" to "1")
            )
        )

        val albums = LibraryGroupingUtils.buildAlbumGroups(tracks, "Unknown Album", "Unknown Artist")
        assertEquals(2, albums.size)
        assertEquals("Band One", albums[0].artist)
        assertEquals(listOf("/m/a1.flac", "/m/b2.flac"), albums[0].tracks.map { it.path })
        assertEquals("Band Two", albums[1].artist)
    }

    @Test
    fun `buildArtistGroups maps collaborative tracks and their albums to every artist`() {
        val collab = AudioFile(
            name = "Collab Song",
            path = "/m/collab.flac",
            extension = "flac",
            metadata = mapOf("album" to "Joint EP", "artist" to "Alpha, Beta")
        )
        val solo = AudioFile(
            name = "Solo Song",
            path = "/m/solo.flac",
            extension = "flac",
            metadata = mapOf("album" to "Alpha LP", "artist" to "Alpha")
        )

        val artists = LibraryGroupingUtils.buildArtistGroups(
            listOf(collab, solo),
            "Unknown Album",
            "Unknown Artist"
        )
        assertEquals(listOf("Alpha", "Beta"), artists.map { it.name })
        assertEquals(2, artists[0].tracks.size)
        assertEquals(2, artists[0].albums.size)
        assertEquals(1, artists[1].tracks.size)
        assertEquals(1, artists[1].albums.size)
    }

    @Test
    fun `fast scroller bubble always stays above thumb clamped to track bounds`() {
        val nearTopBubbleY = computeFastScrollerBubbleOffsetY(
            thumbOffsetPx = 40,
            bubbleSizePx = 140,
            bubbleGapPx = 24,
            trackHeightPx = 1600,
            bottomPadPx = 160
        )
        assertEquals(0, nearTopBubbleY)

        val midBubbleY = computeFastScrollerBubbleOffsetY(
            thumbOffsetPx = 300,
            bubbleSizePx = 140,
            bubbleGapPx = 24,
            trackHeightPx = 1600,
            bottomPadPx = 160
        )
        assertEquals(136, midBubbleY)

        val bottomBubbleY = computeFastScrollerBubbleOffsetY(
            thumbOffsetPx = 1100,
            bubbleSizePx = 140,
            bubbleGapPx = 24,
            trackHeightPx = 1600,
            bottomPadPx = 160
        )
        assertTrue("Expected bubble above thumb (1100), got $bottomBubbleY", bottomBubbleY < 1100)
    }
}
