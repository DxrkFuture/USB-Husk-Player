package com.dxrkfuture.usbhuskplayer

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.ArtistStatSummary
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.ListeningStatsManager
import com.dxrkfuture.usbhuskplayer.Utils.MonthReviewSummary
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.RadioDownloadedMatch
import com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryEntity
import com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager
import com.dxrkfuture.usbhuskplayer.Utils.TrackStatSummary
import com.dxrkfuture.usbhuskplayer.Utils.YearReviewSummary
import com.dxrkfuture.usbhuskplayer.ui.components.HuskPill
import com.dxrkfuture.usbhuskplayer.ui.components.HuskSectionLabel
import com.dxrkfuture.usbhuskplayer.ui.theme.AccentMode
import com.dxrkfuture.usbhuskplayer.ui.theme.AlsaPlayerTheme
import com.dxrkfuture.usbhuskplayer.ui.theme.AppearanceManager
import com.dxrkfuture.usbhuskplayer.ui.theme.CoverPalette
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalIsDarkTheme
import com.dxrkfuture.usbhuskplayer.ui.theme.extractCoverPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle

class YearReviewActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_YEAR = "extra_year"

        fun createIntent(context: Context, year: Int? = null): Intent =
            Intent(context, YearReviewActivity::class.java).apply {
                if (year != null) putExtra(EXTRA_YEAR, year)
            }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguageManager.wrapActivityBaseContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.syncFromAppCompat(this)
        AppearanceManager.init(applicationContext)

        val defaultYear = ListeningStatsManager.resolveYearReviewWindow(LocalDate.now()).reviewYear
        val requestedYear = intent.getIntExtra(EXTRA_YEAR, defaultYear)

        enableEdgeToEdge()
        setContent {
            val appearance by AppearanceManager.settings.collectAsState()
            AlsaPlayerTheme(
                themeMode = appearance.themeMode,
                useMonet = appearance.accentMode == AccentMode.MONET
            ) {
                YearReviewScreen(
                    initialYear = requestedYear,
                    onBack = { finish() }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun YearReviewScreen(
    initialYear: Int,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val unknownArtist = stringResource(R.string.common_unknown_artist)
    val unknownTrack = stringResource(R.string.common_unknown)
    val isDark = LocalIsDarkTheme.current

    var selectedYear by remember { mutableIntStateOf(initialYear) }
    var availableYears by remember { mutableStateOf(listOf(initialYear)) }
    var summary by remember { mutableStateOf<YearReviewSummary?>(null) }
    var savedRadioEntries by remember { mutableStateOf<List<RadioHistoryEntity>>(emptyList()) }
    var coverPalette by remember { mutableStateOf(CoverPalette()) }
    val libraryTracks by PlayerController.libraryTracks.collectAsState()

    LaunchedEffect(Unit) {
        val years = withContext(Dispatchers.IO) {
            AppDatabase.getDatabase(context.applicationContext)
                .monthlyListeningStatDao()
                .getAll()
                .map { it.yearMonth / 100 }
                .filter { it > 2000 }
                .distinct()
        }
        availableYears = (years + initialYear).distinct().sortedDescending()
    }

    LaunchedEffect(selectedYear, unknownArtist, unknownTrack) {
        val loaded = ListeningStatsManager.loadYearSummary(
            context = context,
            year = selectedYear,
            unknownArtist = unknownArtist,
            unknownTrack = unknownTrack
        )
        summary = loaded
        savedRadioEntries = withContext(Dispatchers.IO) {
            val zone = ZoneId.systemDefault()
            AppDatabase.getDatabase(context.applicationContext)
                .radioHistoryDao()
                .getSaved()
                .filter {
                    Instant.ofEpochMilli(it.heardAt).atZone(zone).year == selectedYear
                }
        }
        val topTrack = loaded.topTracks.firstOrNull()
        coverPalette = if (topTrack != null) {
            val bmp = withContext(Dispatchers.IO) {
                ImageUtils.getCoverThumbnail(context, topTrack.path, topTrack.coverPath)
            }
            extractCoverPalette(bmp)
        } else {
            CoverPalette()
        }
    }

    val accent = coverPalette.accent
    val baseBg = MaterialTheme.colorScheme.background
    val topGlow = if (isDark) lerp(baseBg, coverPalette.primaryBg, 0.55f) else lerp(baseBg, accent, 0.14f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(topGlow, baseBg, baseBg)))
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                stringResource(R.string.year_review_title, selectedYear),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
            },
            containerColor = Color.Transparent
        ) { padding ->
            val currentSummary = summary
            if (currentSummary == null) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = accent)
                }
                return@Scaffold
            }

            val isEligible = ListeningStatsManager.hasEnoughListeningForYearReview(currentSummary)

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (availableYears.size > 1) {
                    item {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(availableYears) { yr ->
                                HuskPill(
                                    selected = yr == selectedYear,
                                    label = yr.toString(),
                                    onClick = { selectedYear = yr }
                                )
                            }
                        }
                    }
                }

                if (!isEligible) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = lerp(MaterialTheme.colorScheme.surfaceContainer, accent, 0.10f),
                            border = BorderStroke(0.5.dp, accent.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.year_review_dev_notice),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                }

                item {
                    YearSummaryGrid(
                        summary = currentSummary,
                        accent = accent,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }

                currentSummary.topTracks.firstOrNull()?.let { topTrack ->
                    item {
                        HuskSectionLabel(stringResource(R.string.year_review_top_track_year))
                        ReviewTrackCard(
                            track = topTrack,
                            accent = accent,
                            modifier = Modifier.padding(horizontal = 20.dp)
                        )
                    }
                }

                if (currentSummary.topArtists.isNotEmpty()) {
                    item {
                        HuskSectionLabel(stringResource(R.string.year_review_top_artists_year))
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = lerp(MaterialTheme.colorScheme.surfaceContainerLow, accent, 0.06f),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                currentSummary.topArtists.forEachIndexed { idx, art ->
                                    ArtistStatRow(rank = idx + 1, artist = art, accent = accent)
                                }
                            }
                        }
                    }
                }

                val radioMatches = RadioHistoryManager.matchSavedRadioToLocalTracks(
                    savedRadio = savedRadioEntries,
                    localTracks = libraryTracks
                )
                if (savedRadioEntries.isNotEmpty() || radioMatches.isNotEmpty()) {
                    item {
                        HuskSectionLabel(stringResource(R.string.year_review_radio_downloaded_title))
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = lerp(MaterialTheme.colorScheme.surfaceContainerLow, accent, 0.06f),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Radio,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.year_review_radio_downloaded_subtitle,
                                            savedRadioEntries.size,
                                            radioMatches.size
                                        ),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                radioMatches.forEach { match ->
                                    RadioDownloadedMatchRow(match = match, accent = accent)
                                }
                            }
                        }
                    }
                }

                item {
                    HuskSectionLabel(stringResource(R.string.year_review_monthly_breakdown))
                }

                itemsIndexed(currentSummary.months, key = { _, m -> m.month }) { _, monthSummary ->
                    MonthReviewCard(
                        monthSummary = monthSummary,
                        accent = accent,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun YearSummaryGrid(
    summary: YearReviewSummary,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val cardColor = lerp(MaterialTheme.colorScheme.surfaceContainerLow, accent, 0.07f)
    val borderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                label = stringResource(R.string.year_review_stat_time),
                value = formatReviewDuration(summary.totalListenedMs),
                cardColor = cardColor,
                borderColor = borderColor,
                accent = accent,
                modifier = Modifier.weight(1f)
            )
            StatTile(
                label = stringResource(R.string.year_review_stat_plays),
                value = summary.totalPlays.toString(),
                cardColor = cardColor,
                borderColor = borderColor,
                accent = accent,
                modifier = Modifier.weight(1f)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                label = stringResource(R.string.year_review_stat_unique_tracks),
                value = summary.uniqueTracksCount.toString(),
                cardColor = cardColor,
                borderColor = borderColor,
                accent = accent,
                modifier = Modifier.weight(1f)
            )
            StatTile(
                label = stringResource(R.string.year_review_stat_unique_artists),
                value = summary.uniqueArtistsCount.toString(),
                cardColor = cardColor,
                borderColor = borderColor,
                accent = accent,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun StatTile(
    label: String,
    value: String,
    cardColor: Color,
    borderColor: Color,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cardColor,
        border = BorderStroke(0.5.dp, borderColor),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MonthReviewCard(
    monthSummary: MonthReviewSummary,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val locale = remember(context) { AppLanguageManager.effectiveLocale(context) }
    val monthTitle = remember(monthSummary.month, locale) {
        Month.of(monthSummary.month)
            .getDisplayName(TextStyle.FULL_STANDALONE, locale)
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }

    val hasData = monthSummary.favoriteTrack != null
    val cardColor = lerp(
        MaterialTheme.colorScheme.surfaceContainerLow,
        accent,
        if (hasData) 0.06f else 0.02f
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cardColor,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = monthTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (hasData) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.weight(1f)
                )
                if (hasData) {
                    Text(
                        text = "${stringResource(R.string.year_review_plays_count, monthSummary.totalPlays)} · ${formatReviewDuration(monthSummary.totalListenedMs)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (!hasData) {
                Text(
                    text = stringResource(R.string.year_review_month_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                )
            } else {
                monthSummary.favoriteTrack?.let { favTrack ->
                    Text(
                        text = stringResource(R.string.year_review_month_fav_track),
                        style = MaterialTheme.typography.labelMedium,
                        color = accent
                    )
                    TrackThumbRow(track = favTrack, accent = accent)
                }

                if (monthSummary.favoriteArtists.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.year_review_month_fav_artists),
                        style = MaterialTheme.typography.labelMedium,
                        color = accent
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        monthSummary.favoriteArtists.forEachIndexed { idx, artist ->
                            ArtistStatRow(rank = idx + 1, artist = artist, accent = accent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewTrackCard(
    track: TrackStatSummary,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = lerp(MaterialTheme.colorScheme.surfaceContainerLow, accent, 0.09f),
        border = BorderStroke(0.5.dp, accent.copy(alpha = 0.25f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Box(modifier = Modifier.padding(14.dp)) {
            TrackThumbRow(track = track, accent = accent)
        }
    }
}

@Composable
private fun TrackThumbRow(
    track: TrackStatSummary,
    accent: Color
) {
    val context = LocalContext.current
    var cover by remember(track.path, track.coverPath) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(track.path, track.coverPath) {
        cover = withContext(Dispatchers.IO) {
            ImageUtils.getCoverThumbnail(context, track.path, track.coverPath)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            val bmp = cover
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    Icons.Default.MusicNote,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = track.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = stringResource(R.string.year_review_plays_count, track.playCount),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = accent,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = formatReviewDuration(track.listenedMs),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ArtistStatRow(
    rank: Int,
    artist: ArtistStatSummary,
    accent: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(if (rank == 1) accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)),
            contentAlignment = Alignment.Center
        ) {
            if (rank == 1) {
                Icon(Icons.Default.Person, null, tint = accent, modifier = Modifier.size(14.dp))
            } else {
                Text(
                    text = "$rank",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = artist.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (rank == 1) FontWeight.SemiBold else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "${stringResource(R.string.year_review_plays_count, artist.playCount)} · ${formatReviewDuration(artist.listenedMs)}",
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun formatReviewDuration(ms: Long): String {
    val totalMin = (ms / 60_000L).coerceAtLeast(0L)
    val hours = totalMin / 60L
    val mins = totalMin % 60L
    return if (hours > 0) stringResource(R.string.year_review_duration_hm, hours, mins)
    else stringResource(R.string.year_review_duration_m, mins)
}

@Composable
private fun RadioDownloadedMatchRow(
    match: RadioDownloadedMatch,
    accent: Color
) {
    val context = LocalContext.current
    val local = match.localTrack
    val title = local.metadata["title"]?.takeIf { it.isNotBlank() } ?: local.name
    val artist = local.metadata["artist"]?.takeIf { it.isNotBlank() }
        ?: match.radioEntry.artist.ifBlank { stringResource(R.string.common_unknown_artist) }
    val coverPath = local.metadata["coverPath"]
    var cover by remember(local.path, coverPath) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(local.path, coverPath) {
        cover = withContext(Dispatchers.IO) {
            ImageUtils.getCoverThumbnail(context, local.path, coverPath)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            val bmp = cover
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (match.radioEntry.stationName.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = match.radioEntry.stationName,
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 110.dp)
            )
        }
    }
}
