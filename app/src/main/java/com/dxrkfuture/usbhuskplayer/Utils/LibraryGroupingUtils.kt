package com.dxrkfuture.usbhuskplayer.Utils

import java.util.Locale

data class AlbumGroup(
    val key: String,
    val title: String,
    val artist: String,
    val year: Int,
    val coverTrackPath: String,
    val coverPath: String?,
    val tracks: List<AudioFile>
)

data class ArtistGroup(
    val name: String,
    val tracks: List<AudioFile>,
    val albums: List<AlbumGroup>
)

object LibraryGroupingUtils {
    private val ARTIST_SPLIT_REGEX = Regex(
        """\s*(?:;|,|\s/\s|\s+(?:feat\.?|ft\.?|featuring)\s+)\s*""",
        RegexOption.IGNORE_CASE
    )

    fun isUnknownArtist(raw: String?): Boolean =
        raw.isNullOrBlank() ||
            raw.equals("Unknown Artist", ignoreCase = true) ||
            raw.equals("Неизвестный", ignoreCase = true) ||
            raw.equals("Неизвестный исполнитель", ignoreCase = true)

    fun isUnknownAlbum(raw: String?): Boolean =
        raw.isNullOrBlank() ||
            raw.equals("Unknown Album", ignoreCase = true) ||
            raw.equals("Неизвестный альбом", ignoreCase = true)

    fun parseArtists(rawArtist: String?, unknownArtistLabel: String): List<String> {
        if (isUnknownArtist(rawArtist)) return listOf(unknownArtistLabel)
        val parsed = rawArtist!!.split(ARTIST_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isUnknownArtist(it) }
            .distinctBy { it.lowercase(Locale.ROOT) }
        return if (parsed.isEmpty()) listOf(unknownArtistLabel) else parsed
    }

    fun sortAlbumTracks(tracks: List<AudioFile>): List<AudioFile> {
        return tracks.sortedWith(
            compareBy<AudioFile>(
                { (it.metadata["disc"]?.toIntOrNull() ?: 1).coerceAtLeast(1) },
                { it.metadata["track"]?.toIntOrNull()?.takeIf { num -> num > 0 } ?: Int.MAX_VALUE },
                { it.name.lowercase(Locale.ROOT) }
            )
        )
    }

    fun buildAlbumGroups(
        tracks: List<AudioFile>,
        unknownAlbumLabel: String,
        unknownArtistLabel: String
    ): List<AlbumGroup> {
        if (tracks.isEmpty()) return emptyList()

        val grouped = LinkedHashMap<String, MutableList<AudioFile>>()
        val albumTitles = HashMap<String, String>()
        val albumArtists = HashMap<String, String>()

        for (track in tracks) {
            val rawAlbum = track.metadata["album"]
            val albumIsUnknown = isUnknownAlbum(rawAlbum)
            val title = if (albumIsUnknown) unknownAlbumLabel else rawAlbum!!.trim()
            val primaryArtist = track.metadata["albumArtist"]?.takeIf { !isUnknownArtist(it) }?.trim()
                ?: parseArtists(track.metadata["artist"], unknownArtistLabel).firstOrNull()
                ?: unknownArtistLabel

            val key = if (albumIsUnknown) {
                "__unknown_album__"
            } else {
                "${title.lowercase(Locale.ROOT)}|${primaryArtist.lowercase(Locale.ROOT)}"
            }
            grouped.getOrPut(key) { mutableListOf() }.add(track)
            albumTitles.putIfAbsent(key, title)
            albumArtists.putIfAbsent(
                key,
                if (albumIsUnknown) unknownArtistLabel else primaryArtist
            )
        }

        return grouped.entries.map { (key, list) ->
            val sortedTracks = sortAlbumTracks(list)
            val coverSource = sortedTracks.firstOrNull { !it.metadata["coverPath"].isNullOrBlank() }
                ?: sortedTracks.first()
            val year = sortedTracks.mapNotNull { it.metadata["year"]?.toIntOrNull() }
                .firstOrNull { it > 0 } ?: 0
            AlbumGroup(
                key = key,
                title = albumTitles[key] ?: unknownAlbumLabel,
                artist = albumArtists[key] ?: unknownArtistLabel,
                year = year,
                coverTrackPath = coverSource.path,
                coverPath = coverSource.metadata["coverPath"],
                tracks = sortedTracks
            )
        }.sortedWith(
            compareBy<AlbumGroup>(
                { it.key == "__unknown_album__" },
                { it.title.lowercase(Locale.ROOT) },
                { it.artist.lowercase(Locale.ROOT) }
            )
        )
    }

    fun buildArtistGroups(
        tracks: List<AudioFile>,
        unknownAlbumLabel: String,
        unknownArtistLabel: String
    ): List<ArtistGroup> {
        if (tracks.isEmpty()) return emptyList()

        val displayNames = HashMap<String, String>()
        val byArtist = HashMap<String, MutableList<AudioFile>>()

        for (track in tracks) {
            val artists = parseArtists(track.metadata["artist"], unknownArtistLabel)
            for (artist in artists) {
                val key = artist.lowercase(Locale.ROOT)
                displayNames.putIfAbsent(key, artist)
                byArtist.getOrPut(key) { mutableListOf() }.add(track)
            }
        }

        val unknownKey = unknownArtistLabel.lowercase(Locale.ROOT)
        return byArtist.entries.map { (key, list) ->
            val name = displayNames[key] ?: unknownArtistLabel
            val dedupedTracks = list.distinctBy { it.path }.sortedBy { it.name.lowercase(Locale.ROOT) }
            val albums = buildAlbumGroups(dedupedTracks, unknownAlbumLabel, unknownArtistLabel)
            ArtistGroup(
                name = name,
                tracks = dedupedTracks,
                albums = albums
            )
        }.sortedWith(
            compareBy<ArtistGroup>(
                { it.name.lowercase(Locale.ROOT) == unknownKey },
                { it.name.lowercase(Locale.ROOT) }
            )
        )
    }
}
