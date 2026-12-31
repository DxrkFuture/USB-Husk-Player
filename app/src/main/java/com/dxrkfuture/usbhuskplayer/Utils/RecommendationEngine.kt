package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

enum class MixKind {
    RECENTLY_PLAYED,
    MOST_PLAYED,
    SIMILAR_NOW,
    ENERGETIC,
    PHONK_BASS,
    CHILL,
    NIGHT_VIBE,
    HIRES_DYNAMIC,
    REDISCOVER,
    GENRE
}

data class RecommendationMix(
    val id: String,
    val kind: MixKind,
    val customLabel: String? = null,
    val tracks: List<AudioFile>,
    val accentHex: Long,
    val isAcousticDriven: Boolean
)

data class TrackRecommendationProfile(
    val track: AudioFile,
    val genres: Set<String>,
    val moods: Set<String>,
    val artists: Set<String>,
    val year: Int,
    val bpm: Float?,
    val lufs: Float?,
    val lra: Float?,
    val bassRatio: Float?,
    val midRatio: Float?,
    val highRatio: Float?,
    val crestDb: Float?,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val playCount: Int,
    val skipCount: Int,
    val listenedMs: Long,
    val lastPlayedAt: Long,
    val isFavorite: Boolean
) {
    val hasAcousticProfile: Boolean
        get() = bassRatio != null && midRatio != null && highRatio != null
}

object RecommendationEngine {

    private val ENERGETIC_KEYWORDS = listOf(
        "rock", "metal", "electronic", "dance", "edm", "techno", "dnb", "drum",
        "energetic", "workout", "hyperpop", "punk", "hard", "rave", "house"
    )
    private val PHONK_BASS_KEYWORDS = listOf(
        "phonk", "фонк", "bass", "бас", "trap", "dubstep", "grime", "drift", "memphis", "808"
    )
    private val CHILL_KEYWORDS = listOf(
        "chill", "ambient", "lofi", "lo-fi", "acoustic", "jazz", "classical", "soul",
        "piano", "downtempo", "relax", "indie", "folk", "instrumental"
    )
    private val NIGHT_KEYWORDS = listOf(
        "night", "synthwave", "dark", "r&b", "rnb", "trip-hop", "triphop", "wave", "post-punk", "shoegaze"
    )

    internal fun parseTagTokens(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(',', ';', '/', '|')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it != "unknown" && it != "other" }
            .toSet()
    }

    internal fun buildProfiles(
        tracks: List<AudioFile>,
        metadataByPath: Map<String, AudioMetadataEntity>,
        stats: List<MonthlyListeningStatEntity>,
        favoritePaths: Set<String>
    ): List<TrackRecommendationProfile> {
        val statsByPath = stats.groupBy { it.trackPath }
        return tracks.map { track ->
            val meta = metadataByPath[track.path]
            val trackStats = statsByPath[track.path].orEmpty()
            val rawArtist = meta?.artist?.takeIf { it.isNotBlank() } ?: track.metadata["artist"]
            val artists = LibraryGroupingUtils.parseArtists(rawArtist, "")
                .map { it.lowercase() }
                .filter { it.isNotBlank() }
                .toSet()
            val genres = parseTagTokens(meta?.genre?.takeIf { it.isNotBlank() } ?: track.metadata["genre"])
            val moods = parseTagTokens(meta?.mood?.takeIf { it.isNotBlank() } ?: track.metadata["mood"])
            val year = meta?.year?.takeIf { it > 0 }
                ?: track.metadata["year"]?.toIntOrNull()
                ?: 0
            val sr = meta?.sampleRate?.takeIf { it > 0 }
                ?: track.metadata["sampleRate"]?.toIntOrNull()
                ?: 44100
            val bits = meta?.bitsPerSample?.takeIf { it > 0 }
                ?: track.metadata["bitsPerSample"]?.toIntOrNull()
                ?: 16

            TrackRecommendationProfile(
                track = track,
                genres = genres,
                moods = moods,
                artists = artists,
                year = year,
                bpm = meta?.bpm?.takeIf { it > 0f },
                lufs = meta?.integratedLufs,
                lra = meta?.loudnessRange,
                bassRatio = meta?.bassRatio,
                midRatio = meta?.midRatio,
                highRatio = meta?.highRatio,
                crestDb = meta?.crestDb,
                sampleRate = sr,
                bitsPerSample = bits,
                playCount = trackStats.sumOf { it.playCount },
                skipCount = trackStats.sumOf { it.skipCount },
                listenedMs = trackStats.sumOf { it.listenedMs },
                lastPlayedAt = trackStats.maxOfOrNull { it.lastPlayedAt } ?: 0L,
                isFavorite = track.path in favoritePaths
            )
        }
    }

    internal fun scoreSimilarity(
        seed: TrackRecommendationProfile,
        candidate: TrackRecommendationProfile
    ): Float {
        if (seed.track.path == candidate.track.path) return -1f
        var score = 0f

        // 1. Acoustic structure (C++ analysis)
        if (seed.hasAcousticProfile && candidate.hasAcousticProfile) {
            val sb = seed.bassRatio ?: 0.34f
            val sm = seed.midRatio ?: 0.33f
            val sh = seed.highRatio ?: 0.33f
            val cb = candidate.bassRatio ?: 0.34f
            val cm = candidate.midRatio ?: 0.33f
            val ch = candidate.highRatio ?: 0.33f
            val dot = sb * cb + sm * cm + sh * ch
            val normS = sqrt(sb * sb + sm * sm + sh * sh).coerceAtLeast(1e-4f)
            val normC = sqrt(cb * cb + cm * cm + ch * ch).coerceAtLeast(1e-4f)
            val spectralCos = (dot / (normS * normC)).coerceIn(0f, 1f)
            score += spectralCos * 0.40f

            val sBpm = seed.bpm
            val cBpm = candidate.bpm
            if (sBpm != null && cBpm != null && sBpm > 0f && cBpm > 0f) {
                val directDiff = abs(sBpm - cBpm) / sBpm
                val halfDiff = abs(sBpm - cBpm * 2f) / sBpm
                val doubleDiff = abs(sBpm * 2f - cBpm) / (sBpm * 2f)
                val bestTempoDiff = minOf(directDiff, halfDiff * 1.15f, doubleDiff * 1.15f)
                val tempoSim = exp(-8.0 * bestTempoDiff * bestTempoDiff).toFloat()
                score += tempoSim * 0.25f
            }

            var dynSum = 0f
            var dynCount = 0
            if (seed.lufs != null && candidate.lufs != null) {
                val lufsDiff = abs(seed.lufs - candidate.lufs)
                dynSum += (1f - (lufsDiff / 14f).coerceIn(0f, 1f))
                dynCount++
            }
            if (seed.lra != null && candidate.lra != null) {
                val lraDiff = abs(seed.lra - candidate.lra)
                dynSum += (1f - (lraDiff / 12f).coerceIn(0f, 1f))
                dynCount++
            }
            if (seed.crestDb != null && candidate.crestDb != null) {
                val crestDiff = abs(seed.crestDb - candidate.crestDb)
                dynSum += (1f - (crestDiff / 12f).coerceIn(0f, 1f))
                dynCount++
            }
            if (dynCount > 0) {
                score += (dynSum / dynCount) * 0.20f
            }
        }

        // 2. Tags & metadata
        val genreOverlap = jaccard(seed.genres, candidate.genres)
        val moodOverlap = jaccard(seed.moods, candidate.moods)
        val tagWeight = if (seed.hasAcousticProfile && candidate.hasAcousticProfile) 0.28f else 0.55f
        score += (genreOverlap * 0.7f + moodOverlap * 0.3f) * tagWeight

        if (seed.artists.isNotEmpty() && candidate.artists.any { it in seed.artists }) {
            score += 0.18f
        }
        if (seed.year > 0 && candidate.year > 0 && abs(seed.year - candidate.year) <= 5) {
            score += 0.06f
        }

        // 3. Behavioral quality
        if (candidate.isFavorite) score += 0.06f
        if (candidate.skipCount > candidate.playCount + 1) score -= 0.25f

        return score
    }

    internal fun buildSimilarTracks(
        seed: TrackRecommendationProfile,
        allProfiles: List<TrackRecommendationProfile>,
        limit: Int = 25
    ): List<AudioFile> {
        val scored = allProfiles
            .asSequence()
            .filter { it.track.path != seed.track.path }
            .map { it to scoreSimilarity(seed, it) }
            .filter { it.second > 0.08f }
            .sortedByDescending { it.second }
            .toList()

        // Diversity pass: avoid clumping many tracks by the same primary artist consecutively
        val picked = mutableListOf<AudioFile>()
        val artistCounts = mutableMapOf<String, Int>()
        val remaining = scored.toMutableList()
        while (picked.size < limit && remaining.isNotEmpty()) {
            var bestIdx = 0
            var bestAdjScore = Float.NEGATIVE_INFINITY
            val scanCap = minOf(remaining.size, 30)
            for (i in 0 until scanCap) {
                val (prof, baseScore) = remaining[i]
                val primaryArtist = prof.artists.firstOrNull().orEmpty()
                val usedCount = if (primaryArtist.isNotEmpty()) artistCounts[primaryArtist] ?: 0 else 0
                val adjScore = baseScore - usedCount * 0.14f
                if (adjScore > bestAdjScore) {
                    bestAdjScore = adjScore
                    bestIdx = i
                }
            }
            val (chosen, _) = remaining.removeAt(bestIdx)
            picked.add(chosen.track)
            val primaryArtist = chosen.artists.firstOrNull().orEmpty()
            if (primaryArtist.isNotEmpty()) {
                artistCounts[primaryArtist] = (artistCounts[primaryArtist] ?: 0) + 1
            }
        }
        return picked
    }

    internal fun buildMixes(
        tracks: List<AudioFile>,
        metadataByPath: Map<String, AudioMetadataEntity>,
        stats: List<MonthlyListeningStatEntity>,
        favoritePaths: Set<String>,
        currentTrack: AudioFile?,
        daySeed: Long = LocalDate.now().toEpochDay()
    ): List<RecommendationMix> {
        if (tracks.isEmpty()) return emptyList()
        val profiles = buildProfiles(tracks, metadataByPath, stats, favoritePaths)
        val mixes = mutableListOf<RecommendationMix>()

        // 1. Recently Played (single or more listens, sorted by most recent)
        val recentlyPlayed = profiles
            .filter { it.lastPlayedAt > 0L && (it.playCount >= 1 || it.listenedMs >= 20_000L) }
            .sortedByDescending { it.lastPlayedAt }
            .take(25)
            .map { it.track }
        if (recentlyPlayed.size >= 2) {
            mixes.add(
                RecommendationMix(
                    id = "mix_recently_played",
                    kind = MixKind.RECENTLY_PLAYED,
                    tracks = recentlyPlayed,
                    accentHex = 0xFF6B9AC4,
                    isAcousticDriven = false
                )
            )
        }

        // 2. Most Played (only tracks played multiple times, >= 2 plays)
        val mostPlayed = profiles
            .filter { it.playCount >= 2 }
            .sortedWith(
                compareByDescending<TrackRecommendationProfile> { it.playCount }
                    .thenByDescending { it.listenedMs }
                    .thenByDescending { it.lastPlayedAt }
            )
            .take(25)
            .map { it.track }
        if (mostPlayed.size >= 2) {
            mixes.add(
                RecommendationMix(
                    id = "mix_most_played",
                    kind = MixKind.MOST_PLAYED,
                    tracks = mostPlayed,
                    accentHex = 0xFFC5A267,
                    isAcousticDriven = false
                )
            )
        }

        // 3. More Like Now Playing (or Top Played)
        val seedProfile = currentTrack?.let { cur -> profiles.firstOrNull { it.track.path == cur.path } }
            ?: profiles.filter { it.playCount >= 2 }.maxByOrNull { it.playCount }
            ?: profiles.filter { it.playCount > 0 }.maxByOrNull { it.lastPlayedAt }
        if (seedProfile != null) {
            val similar = buildSimilarTracks(seedProfile, profiles, limit = 24)
            if (similar.size >= 3) {
                mixes.add(
                    RecommendationMix(
                        id = "mix_similar_now",
                        kind = MixKind.SIMILAR_NOW,
                        tracks = listOf(seedProfile.track) + similar,
                        accentHex = 0xFF5B8DEF,
                        isAcousticDriven = seedProfile.hasAcousticProfile
                    )
                )
            }
        }

        // 4. Energetic (C++ BPM/LUFS + tags; strict threshold avoids filling with unrelated songs)
        val energetic = rankMixBy(profiles, daySeed) { p ->
            val hasTag = containsAnyKeyword(p, ENERGETIC_KEYWORDS) && (p.bpm == null || p.bpm >= 102f)
            val acousticDrive = p.bpm != null && p.bpm >= 122f && p.lufs != null && p.lufs >= -13.0f
            if (!hasTag && !acousticDrive) return@rankMixBy null
            var s = 0f
            if (hasTag) s += 1.25f
            p.bpm?.let { if (it >= 120f) s += 0.75f + ((it - 120f) / 60f).coerceAtMost(0.5f) }
            p.lufs?.let { if (it >= -12.5f) s += 0.45f }
            if (p.skipCount > p.playCount + 1) s -= 0.9f
            s.takeIf { it >= 1.0f }
        }
        if (energetic.size >= 3) {
            mixes.add(
                RecommendationMix(
                    id = "mix_energetic",
                    kind = MixKind.ENERGETIC,
                    tracks = energetic.take(25),
                    accentHex = 0xFFE06C75,
                    isAcousticDriven = true
                )
            )
        }

        // 5. Phonk & Bass (explicit phonk/bass tags OR real sub-bass dominance)
        val phonkBass = rankMixBy(profiles, daySeed) { p ->
            val hasTag = containsAnyKeyword(p, PHONK_BASS_KEYWORDS)
            val acousticBass = p.bassRatio != null && p.bassRatio >= 0.44f &&
                (p.midRatio ?: 0.35f) <= 0.42f &&
                (p.bpm == null || p.bpm in 90f..170f)
            if (!hasTag && !acousticBass) return@rankMixBy null
            var s = 0f
            if (hasTag) s += 1.4f
            p.bassRatio?.let { if (it >= 0.42f) s += 0.9f + ((it - 0.42f) * 2.5f).coerceAtMost(0.7f) }
            p.bpm?.let { if (it in 95f..160f) s += 0.25f }
            if (p.skipCount > p.playCount + 1) s -= 0.9f
            s.takeIf { it >= 1.0f }
        }
        if (phonkBass.size >= 3) {
            mixes.add(
                RecommendationMix(
                    id = "mix_phonk_bass",
                    kind = MixKind.PHONK_BASS,
                    tracks = phonkBass.take(25),
                    accentHex = 0xFF9E6BCE,
                    isAcousticDriven = true
                )
            )
        }

        // 6. Chill / Relaxed (lower tempo + dynamic range + tags)
        val chill = rankMixBy(profiles, daySeed) { p ->
            val hasTag = containsAnyKeyword(p, CHILL_KEYWORDS) && (p.bpm == null || p.bpm <= 116f)
            val acousticChill = p.bpm != null && p.bpm in 40f..98f &&
                (p.lra ?: 0f) >= 6.5f && (p.lufs ?: 0f) <= -13.0f
            if (!hasTag && !acousticChill) return@rankMixBy null
            var s = 0f
            if (hasTag) s += 1.3f
            if (p.bpm != null && p.bpm in 40f..100f) s += 0.7f
            if (p.lra != null && p.lra >= 6.5f) s += 0.45f
            if (p.lufs != null && p.lufs <= -13.0f) s += 0.35f
            if (p.skipCount > p.playCount + 1) s -= 0.9f
            s.takeIf { it >= 1.0f }
        }
        if (chill.size >= 3) {
            mixes.add(
                RecommendationMix(
                    id = "mix_chill",
                    kind = MixKind.CHILL,
                    tracks = chill.take(25),
                    accentHex = 0xFF4BB89A,
                    isAcousticDriven = true
                )
            )
        }

        // 7. Night Vibe (darker warm spectrum + mid-tempo + tags)
        val nightVibe = rankMixBy(profiles, daySeed) { p ->
            val hasTag = containsAnyKeyword(p, NIGHT_KEYWORDS)
            val acousticNight = p.highRatio != null && p.highRatio <= 0.21f &&
                (p.bassRatio ?: 0f) >= 0.28f &&
                p.bpm != null && p.bpm in 74f..118f &&
                (p.lufs ?: -12f) <= -10.5f
            if (!hasTag && !acousticNight) return@rankMixBy null
            var s = 0f
            if (hasTag) s += 1.3f
            if (p.highRatio != null && p.highRatio <= 0.21f) s += 0.75f
            if (p.bpm != null && p.bpm in 74f..120f) s += 0.35f
            if (p.skipCount > p.playCount + 1) s -= 0.9f
            s.takeIf { it >= 1.0f }
        }
        if (nightVibe.size >= 3) {
            mixes.add(
                RecommendationMix(
                    id = "mix_night",
                    kind = MixKind.NIGHT_VIBE,
                    tracks = nightVibe.take(25),
                    accentHex = 0xFF5674A6,
                    isAcousticDriven = true
                )
            )
        }

        // 8. Hi-Res & Dynamic
        val hiRes = rankMixBy(profiles, daySeed) { p ->
            var s = 0f
            val isHiRes = (p.bitsPerSample >= 24 && p.sampleRate >= 48000) ||
                p.track.extension.equals("dsf", true) ||
                p.track.extension.equals("dff", true)
            if (isHiRes) s += 1.1f
            p.lra?.let { if (it >= 7.0f) s += 0.65f }
            p.crestDb?.let { if (it >= 12.5f) s += 0.45f }
            s.takeIf { it >= 1.1f }
        }
        if (hiRes.size >= 3) {
            mixes.add(
                RecommendationMix(
                    id = "mix_hires_dynamic",
                    kind = MixKind.HIRES_DYNAMIC,
                    tracks = hiRes.take(25),
                    accentHex = 0xFFD4AE6A,
                    isAcousticDriven = true
                )
            )
        }

        // 8. Rediscover (rarely played / forgotten tracks, rotated daily)
        val rediscover = profiles
            .filter { it.playCount <= 1 && it.skipCount == 0 }
            .sortedBy { (it.track.path.hashCode().toLong() xor daySeed) }
            .take(25)
            .map { it.track }
        if (rediscover.size >= 4) {
            mixes.add(
                RecommendationMix(
                    id = "mix_rediscover",
                    kind = MixKind.REDISCOVER,
                    tracks = rediscover,
                    accentHex = 0xFF6B8E9B,
                    isAcousticDriven = false
                )
            )
        }

        // 9. Top dynamic genres present in library
        val genreCounts = mutableMapOf<String, MutableList<TrackRecommendationProfile>>()
        profiles.forEach { p ->
            p.genres.forEach { g ->
                genreCounts.getOrPut(g) { mutableListOf() }.add(p)
            }
        }
        genreCounts.entries
            .filter { it.value.size >= 4 }
            .sortedByDescending { it.value.size }
            .take(4)
            .forEachIndexed { idx, (genreKey, groupProfiles) ->
                val label = genreKey.replaceFirstChar { it.uppercaseChar() }
                val sorted = groupProfiles
                    .sortedWith(
                        compareByDescending<TrackRecommendationProfile> { it.isFavorite }
                            .thenByDescending { it.playCount }
                            .thenBy { it.track.name.lowercase() }
                    )
                    .take(30)
                    .map { it.track }
                val palette = listOf(0xFF7B68EE, 0xFF3E9E8C, 0xFFC77D63, 0xFF5C82B6)
                mixes.add(
                    RecommendationMix(
                        id = "mix_genre_$genreKey",
                        kind = MixKind.GENRE,
                        customLabel = label,
                        tracks = sorted,
                        accentHex = palette[idx % palette.size],
                        isAcousticDriven = false
                    )
                )
            }

        return mixes
    }

    private fun rankMixBy(
        profiles: List<TrackRecommendationProfile>,
        daySeed: Long = 0L,
        scorer: (TrackRecommendationProfile) -> Float?
    ): List<AudioFile> = profiles
        .mapNotNull { p -> scorer(p)?.let { p to it } }
        .sortedWith(
            compareByDescending<Pair<TrackRecommendationProfile, Float>> { it.second }
                .thenByDescending { it.first.playCount }
                .thenByDescending { it.first.isFavorite }
                .thenBy { it.first.track.path.hashCode().toLong() xor daySeed }
        )
        .map { it.first.track }

    private fun containsAnyKeyword(p: TrackRecommendationProfile, keywords: List<String>): Boolean {
        val haystack = (p.genres + p.moods).joinToString(" ")
        if (haystack.isBlank()) return false
        return keywords.any { haystack.contains(it) }
    }

    private fun jaccard(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val intersection = a.count { it in b }
        if (intersection == 0) return 0f
        val union = a.size + b.size - intersection
        return intersection.toFloat() / union.toFloat()
    }

    suspend fun loadMixes(
        context: Context,
        tracks: List<AudioFile>,
        favoritePaths: Set<String>,
        currentTrack: AudioFile?
    ): List<RecommendationMix> = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context.applicationContext)
        val metaMap = db.audioMetadataDao().getAll().associateBy { it.path }
        val stats = db.monthlyListeningStatDao().getAll()
        buildMixes(
            tracks = tracks,
            metadataByPath = metaMap,
            stats = stats,
            favoritePaths = favoritePaths,
            currentTrack = currentTrack
        )
    }

    suspend fun buildSimilarQueueForTrack(
        context: Context,
        seedTrack: AudioFile,
        tracks: List<AudioFile>,
        favoritePaths: Set<String>
    ): List<AudioFile> = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context.applicationContext)
        val metaMap = db.audioMetadataDao().getAll().associateBy { it.path }
        val stats = db.monthlyListeningStatDao().getAll()
        val combined = (tracks + seedTrack).distinctBy { it.path }
        val profiles = buildProfiles(combined, metaMap, stats, favoritePaths)
        val seedProfile = profiles.firstOrNull { it.track.path == seedTrack.path }
            ?: return@withContext listOf(seedTrack)
        listOf(seedTrack) + buildSimilarTracks(seedProfile, profiles, limit = 29)
    }

    suspend fun pickNextSimilarTrack(
        context: Context,
        seedTrack: AudioFile,
        tracks: List<AudioFile>,
        excludePaths: Set<String>,
        favoritePaths: Set<String>
    ): AudioFile? = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context.applicationContext)
        val metaMap = db.audioMetadataDao().getAll().associateBy { it.path }
        val stats = db.monthlyListeningStatDao().getAll()
        val combined = (tracks + seedTrack).distinctBy { it.path }
        val profiles = buildProfiles(combined, metaMap, stats, favoritePaths)
        val seedProfile = profiles.firstOrNull { it.track.path == seedTrack.path }
            ?: return@withContext null
        val ranked = buildSimilarTracks(
            seed = seedProfile,
            allProfiles = profiles,
            limit = profiles.size.coerceAtLeast(50)
        )
        ranked.firstOrNull { candidate ->
            candidate.path !in excludePaths &&
                !RadioHistoryManager.isLiveRadioTrack(candidate)
        }
    }
}
