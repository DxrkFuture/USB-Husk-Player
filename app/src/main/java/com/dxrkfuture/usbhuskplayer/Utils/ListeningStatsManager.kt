package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.Month

data class YearReviewWindow(
    val isSeasonalWindow: Boolean,
    val reviewYear: Int
)

data class TrackStatSummary(
    val path: String,
    val title: String,
    val artist: String,
    val coverPath: String?,
    val playCount: Int,
    val listenedMs: Long
)

data class ArtistStatSummary(
    val name: String,
    val playCount: Int,
    val listenedMs: Long
)

data class MonthReviewSummary(
    val month: Int, // 1..12
    val totalPlays: Int,
    val totalListenedMs: Long,
    val favoriteTrack: TrackStatSummary?,
    val favoriteArtists: List<ArtistStatSummary>
)

data class YearReviewSummary(
    val year: Int,
    val totalPlays: Int,
    val totalListenedMs: Long,
    val uniqueTracksCount: Int,
    val uniqueArtistsCount: Int,
    val topTracks: List<TrackStatSummary>,
    val topArtists: List<ArtistStatSummary>,
    val months: List<MonthReviewSummary>
)

object ListeningStatsManager {
    private const val PREFS_NAME = "husk_year_review_prefs"
    private const val KEY_DISMISSED_YEAR = "dismissed_review_year"

    const val MIN_YEAR_REVIEW_PLAYS = 10
    const val MIN_YEAR_REVIEW_LISTENED_MS = 30L * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _statsRevision = MutableStateFlow(0)
    val statsRevision: StateFlow<Int> = _statsRevision.asStateFlow()

    fun resolveYearReviewWindow(today: LocalDate = LocalDate.now()): YearReviewWindow = when {
        today.month == Month.DECEMBER && today.dayOfMonth >= 20 ->
            YearReviewWindow(isSeasonalWindow = true, reviewYear = today.year)
        today.month == Month.JANUARY && today.dayOfMonth <= 10 ->
            YearReviewWindow(isSeasonalWindow = true, reviewYear = today.year - 1)
        else ->
            YearReviewWindow(isSeasonalWindow = false, reviewYear = today.year)
    }

    fun hasEnoughListeningForYearReview(summary: YearReviewSummary): Boolean {
        val hasAnyTrack = summary.months.any { it.favoriteTrack != null }
        if (!hasAnyTrack) return false
        return summary.totalPlays >= MIN_YEAR_REVIEW_PLAYS ||
            summary.totalListenedMs >= MIN_YEAR_REVIEW_LISTENED_MS
    }

    fun buildYearReviewSummary(
        year: Int,
        stats: List<MonthlyListeningStatEntity>,
        unknownArtist: String,
        unknownTrack: String,
        liveRadioUrls: Set<String> = emptySet()
    ): YearReviewSummary {
        val fromYm = year * 100 + 1
        val toYm = year * 100 + 12
        val rawYearRows = stats.filter { it.yearMonth in fromYm..toYm && (it.playCount > 0 || it.listenedMs > 0L) }
        val yearRows = if (liveRadioUrls.isEmpty()) {
            rawYearRows
        } else {
            rawYearRows.map { row ->
                if (row.trackPath in liveRadioUrls) row.copy(playCount = 0, completedCount = 0) else row
            }
        }

        val byMonth = yearRows.groupBy { it.yearMonth % 100 }
        val months = (1..12).map { month ->
            val rows = byMonth[month].orEmpty()
            val playableRows = rows.filter { it.playCount > 0 }
            val favTrackRow = playableRows.maxWithOrNull(
                compareBy<MonthlyListeningStatEntity> { it.playCount }
                    .thenBy { it.listenedMs }
                    .thenBy { it.completedCount }
            )
            val favTrack = favTrackRow?.let {
                TrackStatSummary(
                    path = it.trackPath,
                    title = it.trackTitle.ifBlank { unknownTrack },
                    artist = it.artist.ifBlank { unknownArtist },
                    coverPath = it.coverPath,
                    playCount = it.playCount,
                    listenedMs = it.listenedMs
                )
            }
            val monthArtists = aggregateArtists(playableRows, unknownArtist).take(3)
            MonthReviewSummary(
                month = month,
                totalPlays = playableRows.sumOf { it.playCount },
                totalListenedMs = rows.sumOf { it.listenedMs },
                favoriteTrack = favTrack,
                favoriteArtists = monthArtists
            )
        }

        val trackTotals = yearRows
            .filter { it.playCount > 0 }
            .groupBy { it.trackPath }
            .map { (path, rows) ->
                val sample = rows.maxByOrNull { it.lastPlayedAt } ?: rows.first()
                TrackStatSummary(
                    path = path,
                    title = sample.trackTitle.ifBlank { unknownTrack },
                    artist = sample.artist.ifBlank { unknownArtist },
                    coverPath = rows.firstNotNullOfOrNull { it.coverPath?.takeIf { c -> c.isNotBlank() } },
                    playCount = rows.sumOf { it.playCount },
                    listenedMs = rows.sumOf { it.listenedMs }
                )
            }
            .sortedWith(
                compareByDescending<TrackStatSummary> { it.playCount }
                    .thenByDescending { it.listenedMs }
            )

        val allArtists = aggregateArtists(yearRows.filter { it.playCount > 0 }, unknownArtist)

        return YearReviewSummary(
            year = year,
            totalPlays = yearRows.sumOf { it.playCount },
            totalListenedMs = yearRows.sumOf { it.listenedMs },
            uniqueTracksCount = trackTotals.size,
            uniqueArtistsCount = allArtists.size,
            topTracks = trackTotals.take(5),
            topArtists = allArtists.take(5),
            months = months
        )
    }

    private fun aggregateArtists(
        rows: List<MonthlyListeningStatEntity>,
        unknownArtist: String
    ): List<ArtistStatSummary> {
        val acc = linkedMapOf<String, Pair<String, Pair<Int, Long>>>()
        rows.forEach { row ->
            val rawArtist = row.artist.trim()
            if (rawArtist.isEmpty()) return@forEach
            val parsed = LibraryGroupingUtils.parseArtists(rawArtist, unknownArtist)
                .filterNot { it.equals(unknownArtist, ignoreCase = true) }
                .ifEmpty { listOf(unknownArtist) }
            parsed.forEach { name ->
                val key = name.lowercase()
                val prev = acc[key]
                if (prev == null) {
                    acc[key] = name to (row.playCount to row.listenedMs)
                } else {
                    acc[key] = prev.first to (
                        (prev.second.first + row.playCount) to (prev.second.second + row.listenedMs)
                    )
                }
            }
        }
        return acc.values
            .map { (display, totals) ->
                ArtistStatSummary(
                    name = display,
                    playCount = totals.first,
                    listenedMs = totals.second
                )
            }
            .sortedWith(
                compareByDescending<ArtistStatSummary> { it.playCount }
                    .thenByDescending { it.listenedMs }
            )
    }

    internal fun computeSessionDeltas(
        isLiveRadio: Boolean,
        startedAtMs: Long,
        listenedMs: Long,
        completedNaturally: Boolean,
        durationMs: Long
    ): Triple<Int, Int, Int> {
        if (isLiveRadio) return Triple(0, 0, 0)
        val isResumedSegment = startedAtMs > 5_000L
        val isPlay = completedNaturally ||
            (!isResumedSegment && listenedMs >= 20_000L) ||
            (durationMs > 0L && listenedMs >= durationMs / 2L)
        val isCompleted = completedNaturally ||
            (durationMs > 0L && listenedMs >= (durationMs * 0.8f).toLong())
        val isSkip = !isPlay && !isResumedSegment && listenedMs in 3000L..19_999L
        return Triple(if (isPlay) 1 else 0, if (isCompleted) 1 else 0, if (isSkip) 1 else 0)
    }

    fun recordPlaybackSession(
        context: Context,
        audioFile: AudioFile,
        metadata: AudioMetadataEntity?,
        startedAtMs: Long,
        listenedMs: Long,
        completedNaturally: Boolean,
        durationMs: Long,
        today: LocalDate = LocalDate.now()
    ) {
        if (listenedMs < 3000L && !completedNaturally) return

        val isLiveRadio = RadioHistoryManager.isLiveRadioTrack(audioFile) ||
            (com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl(audioFile.path) && durationMs <= 0L)
        val (playDelta, completedDelta, skipDelta) = computeSessionDeltas(
            isLiveRadio = isLiveRadio,
            startedAtMs = startedAtMs,
            listenedMs = listenedMs,
            completedNaturally = completedNaturally,
            durationMs = durationMs
        )
        val ym = today.year * 100 + today.monthValue

        val title = metadata?.title?.takeIf { it.isNotBlank() }
            ?: audioFile.metadata["title"]?.takeIf { it.isNotBlank() }
            ?: audioFile.name
        val artist = metadata?.artist?.takeIf { it.isNotBlank() }
            ?: audioFile.metadata["artist"].orEmpty()
        val genre = metadata?.genre?.takeIf { it.isNotBlank() }
            ?: audioFile.metadata["genre"].orEmpty()
        val coverPath = metadata?.coverPath?.takeIf { it.isNotBlank() }
            ?: audioFile.metadata["coverPath"]?.takeIf { it.isNotBlank() }
        val appCtx = context.applicationContext

        scope.launch {
            try {
                AppDatabase.getDatabase(appCtx).monthlyListeningStatDao().recordPlayDelta(
                    yearMonth = ym,
                    trackPath = audioFile.path,
                    trackTitle = title,
                    artist = artist,
                    genre = genre,
                    coverPath = coverPath,
                    playDelta = playDelta,
                    completedDelta = completedDelta,
                    skipDelta = skipDelta,
                    listenedDeltaMs = listenedMs,
                    playedAtMs = System.currentTimeMillis()
                )
                _statsRevision.value = _statsRevision.value + 1
            } catch (e: Exception) {
                logError("Failed to record listening stats", e)
            }
        }
    }

    suspend fun loadYearSummary(
        context: Context,
        year: Int,
        unknownArtist: String,
        unknownTrack: String
    ): YearReviewSummary = withContext(Dispatchers.IO) {
        val fromYm = year * 100 + 1
        val toYm = year * 100 + 12
        val db = AppDatabase.getDatabase(context.applicationContext)
        val rows = db.monthlyListeningStatDao().getForYearRange(fromYm, toYm)
        val radioUrls = buildSet {
            db.streamSourceDao().getAll()
                .filter { it.type == "RADIO" && it.url.isNotBlank() }
                .forEach { add(it.url) }
            db.radioHistoryDao().getAll()
                .filter { it.streamUrl.isNotBlank() }
                .forEach { add(it.streamUrl) }
        }
        buildYearReviewSummary(year, rows, unknownArtist, unknownTrack, liveRadioUrls = radioUrls)
    }

    suspend fun shouldShowSeasonalBanner(
        context: Context,
        today: LocalDate = LocalDate.now(),
        unknownArtist: String = "Unknown Artist",
        unknownTrack: String = "Unknown"
    ): YearReviewWindow? {
        val window = resolveYearReviewWindow(today)
        if (!window.isSeasonalWindow) return null
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_DISMISSED_YEAR, -1) == window.reviewYear) return null
        val summary = loadYearSummary(context, window.reviewYear, unknownArtist, unknownTrack)
        return if (hasEnoughListeningForYearReview(summary)) window else null
    }

    fun dismissSeasonalBanner(context: Context, year: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_DISMISSED_YEAR, year)
            .apply()
    }
}
