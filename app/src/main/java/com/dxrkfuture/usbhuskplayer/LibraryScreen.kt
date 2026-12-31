package com.dxrkfuture.usbhuskplayer

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.Utils.AlbumGroup
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity
import com.dxrkfuture.usbhuskplayer.Utils.ArtistGroup
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.LibraryGroupingUtils
import com.dxrkfuture.usbhuskplayer.Utils.ListeningStatsManager
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.PlaylistSummary
import com.dxrkfuture.usbhuskplayer.Utils.RecommendationEngine
import com.dxrkfuture.usbhuskplayer.Utils.YearReviewWindow
import com.dxrkfuture.usbhuskplayer.streaming.StreamingTabContent
import com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl
import com.dxrkfuture.usbhuskplayer.ui.components.HairlineDivider
import com.dxrkfuture.usbhuskplayer.ui.components.HuskPill
import com.dxrkfuture.usbhuskplayer.ui.components.HuskTextTab
import com.dxrkfuture.usbhuskplayer.ui.theme.HiResAmberDark
import com.dxrkfuture.usbhuskplayer.ui.theme.HiResAmberLight
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalDynamicAccent
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalIsDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@Composable
internal fun displayArtist(raw: String?): String = when {
    raw.isNullOrBlank() ||
        raw.equals("Unknown Artist", ignoreCase = true) ||
        raw.equals("Неизвестный", ignoreCase = true) ||
        raw.equals("Неизвестный исполнитель", ignoreCase = true) ->
        stringResource(R.string.common_unknown_artist)
    else -> raw
}

@Composable
internal fun displayAlbum(raw: String?): String = when {
    raw.isNullOrBlank() ||
        raw.equals("Unknown Album", ignoreCase = true) ||
        raw.equals("Неизвестный альбом", ignoreCase = true) ->
        stringResource(R.string.common_unknown_album)
    else -> raw
}

private enum class LibrarySort(@StringRes val labelRes: Int) {
    NAME(R.string.library_sort_name),
    DATE(R.string.library_sort_date),
    QUALITY(R.string.library_sort_quality)
}

private val libraryCategories = listOf(
    R.string.library_tab_tracks,
    R.string.library_tab_albums,
    R.string.library_tab_artists,
    R.string.library_tab_favorites,
    R.string.library_tab_playlists,
    R.string.library_tab_folders,
    R.string.library_tab_streaming
)

/**
 * Remembers the Tracks tab scroll position so leaving the tab/screen and
 * coming back does not jump the list back to the top.
 */
object LibraryScrollMemory {
    var tracksIndex: Int = 0
    var tracksOffset: Int = 0

    private val _scrollToCurrentTrigger = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val scrollToCurrentTrigger = _scrollToCurrentTrigger.asSharedFlow()

    fun requestScrollToCurrentOrTop() {
        _scrollToCurrentTrigger.tryEmit(Unit)
    }
}

@Composable
fun LibraryScreen(
    deviceId: String = "",
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = 0) { libraryCategories.size }
    val tabsListState = rememberLazyListState()

    LaunchedEffect(pagerState.currentPage) {
        val idx = pagerState.currentPage
        val info = tabsListState.layoutInfo
        val itemInfo = info.visibleItemsInfo.firstOrNull { it.index == idx }
        if (itemInfo != null) {
            val viewportWidth = info.viewportEndOffset - info.viewportStartOffset
            val itemCenter = itemInfo.offset + itemInfo.size / 2
            val targetDelta = itemCenter - viewportWidth / 2
            if (kotlin.math.abs(targetDelta) > 8) {
                tabsListState.animateScrollBy(targetDelta.toFloat())
            }
        } else {
            tabsListState.animateScrollToItem(idx)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
    ) {
        Spacer(Modifier.height(8.dp))

        LazyRow(
            state = tabsListState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            itemsIndexed(libraryCategories) { index, titleRes ->
                HuskTextTab(
                    selected = pagerState.currentPage == index,
                    label = stringResource(titleRes),
                    textSize = 15.5.sp,
                    onClick = { scope.launch { pagerState.animateScrollToPage(index) } }
                )
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) { page ->
            when (page) {
                0 -> TracksTabContent(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
                1 -> AlbumsTabContent(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
                2 -> ArtistsTabContent(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
                3 -> FavoritesTabContent(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
                4 -> PlaylistsTabContent(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
                5 -> FoldersTabContent(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
                6 -> StreamingTabContent(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
            }
        }
    }
}

@Composable
private fun TracksTabContent(
    deviceId: String,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allTracks by PlayerController.libraryTracks.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val statsRevision by ListeningStatsManager.statsRevision.collectAsState()
    val unknownArtist = stringResource(R.string.common_unknown_artist)
    val unknownTrack = stringResource(R.string.common_unknown)
    var seasonalBanner by remember { mutableStateOf<YearReviewWindow?>(null) }

    LaunchedEffect(statsRevision, unknownArtist, unknownTrack) {
        seasonalBanner = ListeningStatsManager.shouldShowSeasonalBanner(
            context = context,
            unknownArtist = unknownArtist,
            unknownTrack = unknownTrack
        )
    }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = LibraryScrollMemory.tracksIndex,
        initialFirstVisibleItemScrollOffset = LibraryScrollMemory.tracksOffset
    )
    val bottomPadding = LocalBottomContentPadding.current

    // Persist the visible position while the user scrolls.
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (idx, off) ->
                LibraryScrollMemory.tracksIndex = idx
                LibraryScrollMemory.tracksOffset = off
            }
    }

    var sortMode by rememberSaveable { mutableStateOf(LibrarySort.NAME) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var onlyHiRes by rememberSaveable { mutableStateOf(false) }
    var selectedFormat by rememberSaveable { mutableStateOf<String?>(null) }
    var formatMenuExpanded by remember { mutableStateOf(false) }

    val availableFormats = remember(allTracks) {
        allTracks.mapNotNull { it.extension.trim().uppercase().takeIf { ext -> ext.isNotEmpty() } }
            .distinct()
            .sorted()
    }

    val displayedTracks = remember(allTracks, sortMode, onlyHiRes, selectedFormat) {
        val filtered = allTracks.filter { track ->
            val sr = track.metadata["sampleRate"]?.toIntOrNull() ?: 0
            val bits = track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
            val passHiRes = !onlyHiRes || isHiResTrack(sr, bits, track.extension)
            val passFormat = selectedFormat == null ||
                track.extension.equals(selectedFormat, ignoreCase = true)
            passHiRes && passFormat
        }
        when (sortMode) {
            LibrarySort.NAME -> filtered.sortedBy { it.name.lowercase() }
            LibrarySort.DATE -> filtered.sortedByDescending { it.lastModified }
            LibrarySort.QUALITY -> filtered.sortedByDescending { track ->
                val sr = track.metadata["sampleRate"]?.toIntOrNull() ?: 0
                val bits = track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
                sr.toLong() * bits.coerceAtLeast(16)
            }
        }
    }

    val currentTrackPath = currentTrack?.path
    val currentIndex = remember(displayedTracks, currentTrackPath) {
        if (currentTrackPath == null) -1
        else displayedTracks.indexOfFirst { it.path == currentTrackPath }
    }
    val isCurrentVisible by remember(currentIndex) {
        derivedStateOf {
            currentIndex < 0 ||
                listState.layoutInfo.visibleItemsInfo.any { it.index == currentIndex }
        }
    }

    // Re-tapping the Library tab: scroll to the playing track (or to the top).
    LaunchedEffect(displayedTracks, currentTrackPath) {
        LibraryScrollMemory.scrollToCurrentTrigger.collectLatest {
            val idx = if (currentTrackPath != null) {
                displayedTracks.indexOfFirst { it.path == currentTrackPath }
            } else -1
            listState.animateScrollToItem(if (idx >= 0) idx else 0)
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (allTracks.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 0.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    Box {
                        CompactFilterChip(
                            selected = sortMode != LibrarySort.NAME,
                            label = stringResource(sortMode.labelRes),
                            leadingIcon = {
                                Icon(
                                    Icons.AutoMirrored.Filled.Sort,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    Icons.Default.KeyboardArrowDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            onClick = { sortMenuExpanded = true }
                        )
                        DropdownMenu(
                            expanded = sortMenuExpanded,
                            onDismissRequest = { sortMenuExpanded = false },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            LibrarySort.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(option.labelRes)) },
                                    trailingIcon = if (option == sortMode) {
                                        {
                                            Icon(
                                                Icons.Default.Check,
                                                null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        sortMenuExpanded = false
                                        sortMode = option
                                        scope.launch { listState.scrollToItem(0) }
                                    }
                                )
                            }
                        }
                    }
                }

                item {
                    CompactFilterChip(
                        selected = onlyHiRes,
                        label = stringResource(R.string.library_filter_hires),
                        onClick = { onlyHiRes = !onlyHiRes }
                    )
                }

                item {
                    Box {
                        CompactFilterChip(
                            selected = selectedFormat != null,
                            label = selectedFormat ?: stringResource(R.string.library_filter_format),
                            trailingIcon = {
                                Icon(
                                    Icons.Default.KeyboardArrowDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            onClick = { formatMenuExpanded = true }
                        )
                        DropdownMenu(
                            expanded = formatMenuExpanded,
                            onDismissRequest = { formatMenuExpanded = false },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.library_filter_all_formats)) },
                                trailingIcon = if (selectedFormat == null) {
                                    {
                                        Icon(
                                            Icons.Default.Check,
                                            null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else null,
                                onClick = {
                                    formatMenuExpanded = false
                                    selectedFormat = null
                                }
                            )
                            availableFormats.forEach { fmt ->
                                DropdownMenuItem(
                                    text = { Text(fmt) },
                                    trailingIcon = if (selectedFormat == fmt) {
                                        {
                                            Icon(
                                                Icons.Default.Check,
                                                null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        formatMenuExpanded = false
                                        selectedFormat = fmt
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        when {
            allTracks.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Default.MusicNote,
                        null,
                        Modifier.size(44.dp),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.library_empty_tracks_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                    )
                    Text(
                        stringResource(R.string.library_empty_tracks_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.32f),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            displayedTracks.isEmpty() -> Box(
                Modifier
                    .fillMaxSize()
                    .padding(bottom = bottomPadding),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stringResource(R.string.library_empty_filtered),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = {
                        onlyHiRes = false
                        selectedFormat = null
                    }) {
                        Text(stringResource(R.string.library_reset_filters))
                    }
                }
            }

            else -> {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(
                            top = 4.dp,
                            bottom = bottomPadding
                        ),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        seasonalBanner?.let { banner ->
                            item(key = "seasonal_year_review_${banner.reviewYear}") {
                                val accent = LocalDynamicAccent.current
                                Surface(
                                    onClick = {
                                        context.startActivity(
                                            YearReviewActivity.createIntent(context, banner.reviewYear)
                                        )
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    color = lerp(MaterialTheme.colorScheme.surfaceContainer, accent, 0.14f),
                                    border = BorderStroke(0.5.dp, accent.copy(alpha = 0.28f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 11.dp, bottom = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(accent.copy(alpha = 0.18f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                Icons.Default.AutoAwesome,
                                                contentDescription = null,
                                                tint = accent,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(R.string.year_review_banner_title, banner.reviewYear),
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = stringResource(R.string.year_review_banner_subtitle),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                ListeningStatsManager.dismissSeasonalBanner(context, banner.reviewYear)
                                                seasonalBanner = null
                                            },
                                            modifier = Modifier.size(34.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = stringResource(R.string.common_close),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        itemsIndexed(displayedTracks, key = { _, t -> t.path }) { _, track ->
                            LotusTrackRow(
                                track = track,
                                isActive = currentTrack?.path == track.path,
                                deviceId = deviceId,
                                onClick = { onPlayFromQueue(track, displayedTracks) }
                            )
                        }
                    }

                    val canScrollTracks by remember {
                        derivedStateOf { listState.canScrollForward || listState.canScrollBackward }
                    }
                    if (displayedTracks.size > 1 && canScrollTracks) {
                        LibraryFastScroller(
                            listState = listState,
                            itemCount = displayedTracks.size,
                            bottomPadding = bottomPadding,
                            labelProvider = { idx ->
                                val t = displayedTracks.getOrNull(idx)
                                when {
                                    t == null -> ""
                                    sortMode == LibrarySort.NAME -> firstLetterBubble(t.name)
                                    sortMode == LibrarySort.QUALITY -> {
                                        val sr = t.metadata["sampleRate"]?.toIntOrNull() ?: 0
                                        if (sr >= 1000) "${sr / 1000}k" else "#${idx + 1}"
                                    }
                                    else -> "#${idx + 1}"
                                }
                            },
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .fillMaxHeight()
                        )
                    }

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 26.dp, bottom = bottomPadding + 12.dp)
                    ) {
                        AnimatedVisibility(
                            visible = currentIndex >= 0 && !isCurrentVisible,
                            enter = fadeIn() + scaleIn(),
                            exit = fadeOut() + scaleOut()
                        ) {
                            val activeAccent = LocalDynamicAccent.current
                            val fabBg = lerp(MaterialTheme.colorScheme.surfaceContainerHigh, activeAccent, 0.22f)
                            Surface(
                                onClick = {
                                    if (currentIndex >= 0) {
                                        scope.launch {
                                            listState.animateScrollToItem(currentIndex)
                                        }
                                    }
                                },
                                shape = CircleShape,
                                color = fabBg,
                                contentColor = activeAccent,
                                border = BorderStroke(0.5.dp, activeAccent.copy(alpha = 0.28f)),
                                shadowElevation = 4.dp,
                                modifier = Modifier.size(44.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.MyLocation,
                                        contentDescription = stringResource(R.string.library_scroll_to_current),
                                        modifier = Modifier.size(20.dp),
                                        tint = activeAccent
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CompactFilterChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null
) {
    val bgColor = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    } else {
        Color.Transparent
    }
    val textColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
    }

    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = bgColor
    ) {
        CompositionLocalProvider(LocalContentColor provides textColor) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (leadingIcon != null) leadingIcon()
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = textColor,
                    maxLines = 1
                )
                if (trailingIcon != null) trailingIcon()
            }
        }
    }
}

@Composable
private fun FavoritesTabContent(
    deviceId: String,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val allTracks by PlayerController.libraryTracks.collectAsState()
    val favPaths by PlayerController.favoritePaths.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val bottomPadding = LocalBottomContentPadding.current

    val favoriteTracks = remember(allTracks, favPaths) {
        allTracks.filter { it.path in favPaths }
    }

    if (favoriteTracks.isEmpty()) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(bottom = bottomPadding),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.FavoriteBorder,
                    null,
                    Modifier.size(44.dp),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.library_empty_favorites_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                )
                Text(
                    stringResource(R.string.library_empty_favorites_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    } else {
        val listState = rememberLazyListState()
        LibraryFastScrollList(
            listState = listState,
            itemCount = favoriteTracks.size,
            bottomPadding = bottomPadding,
            labelProvider = { idx -> firstLetterBubble(favoriteTracks.getOrNull(idx)?.name) }
        ) {
            itemsIndexed(favoriteTracks, key = { _, t -> t.path }) { _, track ->
                LotusTrackRow(
                    track = track,
                    isActive = currentTrack?.path == track.path,
                    deviceId = deviceId,
                    onClick = { onPlayFromQueue(track, favoriteTracks) }
                )
            }
        }
    }
}

@Composable
private fun PlaylistsTabContent(
    deviceId: String,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playlists by PlayerController.playlists.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val bottomPadding = LocalBottomContentPadding.current

    var openedPlaylist by remember { mutableStateOf<PlaylistSummary?>(null) }
    var playlistTracks by remember { mutableStateOf<List<AudioFile>>(emptyList()) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var playlistToRename by remember { mutableStateOf<PlaylistSummary?>(null) }

    LaunchedEffect(openedPlaylist?.id, playlists) {
        val pl = openedPlaylist
        if (pl != null) {
            val fresh = playlists.find { it.id == pl.id }
            if (fresh == null) {
                openedPlaylist = null
                playlistTracks = emptyList()
            } else {
                openedPlaylist = fresh
                playlistTracks = PlayerController.getPlaylistTracks(fresh.id, context)
            }
        }
    }

    val activePlaylist = openedPlaylist
    if (activePlaylist != null) {
        BackHandler { openedPlaylist = null }

        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { openedPlaylist = null }) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        stringResource(R.string.library_back_to_playlists)
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        activePlaylist.name,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        stringResource(R.string.common_tracks_count, playlistTracks.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
                if (playlistTracks.isNotEmpty()) {
                    IconButton(onClick = {
                        onPlayFromQueue(playlistTracks.first(), playlistTracks)
                    }) {
                        Icon(
                            Icons.Default.PlayArrow,
                            stringResource(R.string.library_play_all),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            HairlineDivider()

            if (playlistTracks.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(bottom = bottomPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        stringResource(R.string.library_playlist_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                val tracksListState = rememberLazyListState()
                LibraryFastScrollList(
                    listState = tracksListState,
                    itemCount = playlistTracks.size,
                    bottomPadding = bottomPadding,
                    labelProvider = { idx -> firstLetterBubble(playlistTracks.getOrNull(idx)?.name) }
                ) {
                    itemsIndexed(playlistTracks, key = { _, t -> t.path }) { _, track ->
                        LotusTrackRow(
                            track = track,
                            isActive = currentTrack?.path == track.path,
                            deviceId = deviceId,
                            playlistId = activePlaylist.id,
                            onRemovedFromPlaylist = {
                                scope.launch {
                                    playlistTracks = PlayerController.getPlaylistTracks(activePlaylist.id, context)
                                }
                            },
                            onClick = { onPlayFromQueue(track, playlistTracks) }
                        )
                    }
                }
            }
        }
    } else {
        val playlistsListState = rememberLazyListState()
        LibraryFastScrollList(
            listState = playlistsListState,
            itemCount = playlists.size + 1,
            bottomPadding = bottomPadding,
            labelProvider = { idx ->
                if (idx == 0) "+" else firstLetterBubble(playlists.getOrNull(idx - 1)?.name)
            }
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showCreateDialog = true }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Add,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(
                        stringResource(R.string.library_new_playlist),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (playlists.isEmpty()) {
                item {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.AutoMirrored.Filled.QueueMusic,
                                null,
                                Modifier.size(44.dp),
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                stringResource(R.string.library_no_playlists),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                itemsIndexed(playlists, key = { _, pl -> pl.id }) { _, pl ->
                    var plMenu by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { openedPlaylist = pl }
                            .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.QueueMusic,
                                null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                pl.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                stringResource(R.string.common_tracks_count, pl.trackCount),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { plMenu = true },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                                    .size(44.dp)
                            ) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    stringResource(R.string.library_playlist_menu),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = plMenu,
                                onDismissRequest = { plMenu = false },
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.library_rename)) },
                                    leadingIcon = { Icon(Icons.Default.Edit, null) },
                                    onClick = {
                                        plMenu = false
                                        playlistToRename = pl
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(R.string.common_delete),
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                                    },
                                    onClick = {
                                        plMenu = false
                                        scope.launch {
                                            PlayerController.deletePlaylist(pl.id, context)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        PlaylistNameDialog(
            title = stringResource(R.string.library_new_playlist),
            initialName = "",
            confirmLabel = stringResource(R.string.common_create),
            onDismiss = { showCreateDialog = false },
            onConfirm = { name ->
                showCreateDialog = false
                scope.launch {
                    PlayerController.createPlaylist(name, context)
                }
            }
        )
    }

    playlistToRename?.let { target ->
        PlaylistNameDialog(
            title = stringResource(R.string.library_rename_playlist_title),
            initialName = target.name,
            confirmLabel = stringResource(R.string.common_save),
            onDismiss = { playlistToRename = null },
            onConfirm = { name ->
                playlistToRename = null
                scope.launch {
                    PlayerController.renamePlaylist(target.id, name, context)
                }
            }
        )
    }
}

private data class FolderGroup(
    val path: String,
    val name: String,
    val tracks: List<AudioFile>
)

@Composable
private fun FoldersTabContent(
    deviceId: String,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val allTracks by PlayerController.libraryTracks.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val bottomPadding = LocalBottomContentPadding.current
    val rootLabel = stringResource(R.string.library_root_folder)

    val folders = remember(allTracks, rootLabel) {
        allTracks
            .groupBy { File(it.path).parent ?: "" }
            .entries
            .sortedBy { it.key.lowercase() }
            .map { (dirPath, tracks) ->
                val folderName = dirPath.substringAfterLast('/').ifBlank { dirPath.ifBlank { rootLabel } }
                FolderGroup(
                    path = dirPath,
                    name = folderName,
                    tracks = tracks.sortedBy { it.name.lowercase() }
                )
            }
    }

    var openedFolderPath by rememberSaveable { mutableStateOf<String?>(null) }
    val activeFolder = remember(folders, openedFolderPath) {
        openedFolderPath?.let { path -> folders.firstOrNull { it.path == path } }
    }

    if (activeFolder != null) {
        BackHandler { openedFolderPath = null }

        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { openedFolderPath = null }) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        stringResource(R.string.library_back_to_folders)
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        activeFolder.name,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        stringResource(R.string.common_tracks_count, activeFolder.tracks.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
                if (activeFolder.tracks.isNotEmpty()) {
                    IconButton(onClick = {
                        onPlayFromQueue(activeFolder.tracks.first(), activeFolder.tracks)
                    }) {
                        Icon(
                            Icons.Default.PlayArrow,
                            stringResource(R.string.library_play_all),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            HairlineDivider()

            val folderTracksState = rememberLazyListState()
            LibraryFastScrollList(
                listState = folderTracksState,
                itemCount = activeFolder.tracks.size,
                bottomPadding = bottomPadding,
                labelProvider = { idx -> firstLetterBubble(activeFolder.tracks.getOrNull(idx)?.name) }
            ) {
                itemsIndexed(activeFolder.tracks, key = { _, t -> t.path }) { _, track ->
                    LotusTrackRow(
                        track = track,
                        isActive = currentTrack?.path == track.path,
                        deviceId = deviceId,
                        onClick = { onPlayFromQueue(track, activeFolder.tracks) }
                    )
                }
            }
        }
    } else if (folders.isEmpty()) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(bottom = bottomPadding),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.FolderOpen,
                    null,
                    Modifier.size(44.dp),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.library_no_folders),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                )
            }
        }
    } else {
        val foldersListState = rememberLazyListState()
        LibraryFastScrollList(
            listState = foldersListState,
            itemCount = folders.size,
            bottomPadding = bottomPadding,
            labelProvider = { idx -> firstLetterBubble(folders.getOrNull(idx)?.name) }
        ) {
            itemsIndexed(folders, key = { _, f -> f.path }) { _, folder ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { openedFolderPath = folder.path }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Folder,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            folder.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            stringResource(R.string.library_folder_subtitle, folder.tracks.size, folder.path),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun AlbumArtworkThumbnail(
    trackPath: String,
    coverPath: String?,
    size: Dp = 48.dp,
    circular: Boolean = false
) {
    val context = LocalContext.current
    var cover by remember(trackPath, coverPath) { mutableStateOf<android.graphics.Bitmap?>(null) }

    LaunchedEffect(trackPath, coverPath) {
        cover = withContext(Dispatchers.IO) {
            ImageUtils.getCoverThumbnail(context, trackPath, coverPath)
        }
    }

    val shape = if (circular) CircleShape else RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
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
                imageVector = if (circular) Icons.Default.Person else Icons.Default.Album,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(size * 0.48f)
            )
        }
    }
}

@Composable
internal fun AlbumRowItem(
    album: AlbumGroup,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AlbumArtworkThumbnail(
            trackPath = album.coverTrackPath,
            coverPath = album.coverPath
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                album.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val yearSuffix = if (album.year > 0) " · ${album.year}" else ""
            Text(
                stringResource(R.string.library_album_subtitle, album.artist, album.tracks.size) + yearSuffix,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun AlbumTracksView(
    album: AlbumGroup,
    currentTrackPath: String?,
    deviceId: String,
    bottomPadding: Dp,
    backContentDesc: String,
    onBack: () -> Unit,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, backContentDesc)
            }
            AlbumArtworkThumbnail(
                trackPath = album.coverTrackPath,
                coverPath = album.coverPath,
                size = 40.dp
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    album.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    stringResource(R.string.library_album_subtitle, album.artist, album.tracks.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (album.tracks.isNotEmpty()) {
                IconButton(onClick = { onPlayFromQueue(album.tracks.first(), album.tracks) }) {
                    Icon(
                        Icons.Default.PlayArrow,
                        stringResource(R.string.library_play_all),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
        HairlineDivider()

        val albumTracksState = rememberLazyListState()
        LibraryFastScrollList(
            listState = albumTracksState,
            itemCount = album.tracks.size,
            bottomPadding = bottomPadding,
            labelProvider = { idx ->
                val tr = album.tracks.getOrNull(idx)
                tr?.metadata?.get("track")?.takeIf { it.toIntOrNull() != null }
                    ?: firstLetterBubble(tr?.name)
            }
        ) {
            itemsIndexed(album.tracks, key = { _, t -> t.path }) { _, track ->
                LotusTrackRow(
                    track = track,
                    isActive = currentTrackPath == track.path,
                    deviceId = deviceId,
                    onClick = { onPlayFromQueue(track, album.tracks) }
                )
            }
        }
    }
}

@Composable
internal fun ArtistDetailContent(
    artist: ArtistGroup,
    currentTrackPath: String?,
    deviceId: String,
    bottomPadding: Dp,
    onBack: (() -> Unit)?,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    var showAlbums by rememberSaveable(artist.name) { mutableStateOf(false) }
    var openedAlbumKey by rememberSaveable(artist.name) { mutableStateOf<String?>(null) }

    val activeAlbum = remember(artist.albums, openedAlbumKey) {
        openedAlbumKey?.let { key -> artist.albums.firstOrNull { it.key == key } }
    }

    if (activeAlbum != null) {
        AlbumTracksView(
            album = activeAlbum,
            currentTrackPath = currentTrackPath,
            deviceId = deviceId,
            bottomPadding = bottomPadding,
            backContentDesc = stringResource(R.string.library_back_to_albums),
            onBack = { openedAlbumKey = null },
            onPlayFromQueue = onPlayFromQueue
        )
        return
    }

    if (onBack != null) {
        BackHandler(onBack = onBack)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (onBack != null) 8.dp else 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        stringResource(R.string.library_back_to_artists)
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    artist.name,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    stringResource(
                        R.string.library_artist_subtitle,
                        artist.albums.size,
                        artist.tracks.size
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (artist.tracks.isNotEmpty()) {
                IconButton(onClick = { onPlayFromQueue(artist.tracks.first(), artist.tracks) }) {
                    Icon(
                        Icons.Default.PlayArrow,
                        stringResource(R.string.library_play_all),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HuskPill(
                selected = !showAlbums,
                label = "${stringResource(R.string.library_tab_tracks)} (${artist.tracks.size})",
                onClick = { showAlbums = false }
            )
            HuskPill(
                selected = showAlbums,
                label = "${stringResource(R.string.library_tab_albums)} (${artist.albums.size})",
                onClick = { showAlbums = true }
            )
        }
        HairlineDivider()

        val detailListState = rememberLazyListState()
        val detailCount = if (showAlbums) artist.albums.size else artist.tracks.size
        LibraryFastScrollList(
            listState = detailListState,
            itemCount = detailCount,
            bottomPadding = bottomPadding,
            labelProvider = { idx ->
                if (showAlbums) {
                    firstLetterBubble(artist.albums.getOrNull(idx)?.title)
                } else {
                    firstLetterBubble(artist.tracks.getOrNull(idx)?.name)
                }
            }
        ) {
            if (showAlbums) {
                itemsIndexed(artist.albums, key = { _, a -> a.key }) { _, album ->
                    AlbumRowItem(
                        album = album,
                        onClick = { openedAlbumKey = album.key }
                    )
                }
            } else {
                itemsIndexed(artist.tracks, key = { _, t -> t.path }) { _, track ->
                    LotusTrackRow(
                        track = track,
                        isActive = currentTrackPath == track.path,
                        deviceId = deviceId,
                        onClick = { onPlayFromQueue(track, artist.tracks) }
                    )
                }
            }
        }
    }
}

@Composable
private fun AlbumsTabContent(
    deviceId: String,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val allTracks by PlayerController.libraryTracks.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val bottomPadding = LocalBottomContentPadding.current
    val unknownAlbum = stringResource(R.string.common_unknown_album)
    val unknownArtist = stringResource(R.string.common_unknown_artist)

    val albums = remember(allTracks, unknownAlbum, unknownArtist) {
        LibraryGroupingUtils.buildAlbumGroups(allTracks, unknownAlbum, unknownArtist)
    }

    var openedAlbumKey by rememberSaveable { mutableStateOf<String?>(null) }
    val activeAlbum = remember(albums, openedAlbumKey) {
        openedAlbumKey?.let { key -> albums.firstOrNull { it.key == key } }
    }

    if (activeAlbum != null) {
        AlbumTracksView(
            album = activeAlbum,
            currentTrackPath = currentTrack?.path,
            deviceId = deviceId,
            bottomPadding = bottomPadding,
            backContentDesc = stringResource(R.string.library_back_to_albums),
            onBack = { openedAlbumKey = null },
            onPlayFromQueue = onPlayFromQueue
        )
    } else if (albums.isEmpty()) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(bottom = bottomPadding),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.Album,
                    null,
                    Modifier.size(44.dp),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.library_no_albums),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                )
            }
        }
    } else {
        val albumsListState = rememberLazyListState()
        LibraryFastScrollList(
            listState = albumsListState,
            itemCount = albums.size,
            bottomPadding = bottomPadding,
            labelProvider = { idx -> firstLetterBubble(albums.getOrNull(idx)?.title) }
        ) {
            itemsIndexed(albums, key = { _, a -> a.key }) { _, album ->
                AlbumRowItem(
                    album = album,
                    onClick = { openedAlbumKey = album.key }
                )
            }
        }
    }
}

@Composable
private fun ArtistsTabContent(
    deviceId: String,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val allTracks by PlayerController.libraryTracks.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val bottomPadding = LocalBottomContentPadding.current
    val unknownAlbum = stringResource(R.string.common_unknown_album)
    val unknownArtist = stringResource(R.string.common_unknown_artist)

    val artists = remember(allTracks, unknownAlbum, unknownArtist) {
        LibraryGroupingUtils.buildArtistGroups(allTracks, unknownAlbum, unknownArtist)
    }

    var openedArtistName by rememberSaveable { mutableStateOf<String?>(null) }
    val activeArtist = remember(artists, openedArtistName) {
        openedArtistName?.let { target ->
            artists.firstOrNull { it.name.equals(target, ignoreCase = true) }
        }
    }

    if (activeArtist != null) {
        ArtistDetailContent(
            artist = activeArtist,
            currentTrackPath = currentTrack?.path,
            deviceId = deviceId,
            bottomPadding = bottomPadding,
            onBack = { openedArtistName = null },
            onPlayFromQueue = onPlayFromQueue
        )
    } else if (artists.isEmpty()) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(bottom = bottomPadding),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.Person,
                    null,
                    Modifier.size(44.dp),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.library_no_artists),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                )
            }
        }
    } else {
        val artistsListState = rememberLazyListState()
        LibraryFastScrollList(
            listState = artistsListState,
            itemCount = artists.size,
            bottomPadding = bottomPadding,
            labelProvider = { idx -> firstLetterBubble(artists.getOrNull(idx)?.name) }
        ) {
            itemsIndexed(artists, key = { _, art -> art.name.lowercase() }) { _, artist ->
                val artCover = artist.albums.firstOrNull { !it.coverPath.isNullOrBlank() }
                    ?: artist.albums.firstOrNull()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { openedArtistName = artist.name }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AlbumArtworkThumbnail(
                        trackPath = artCover?.coverTrackPath ?: artist.tracks.first().path,
                        coverPath = artCover?.coverPath,
                        circular = true
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            artist.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            stringResource(
                                R.string.library_artist_subtitle,
                                artist.albums.size,
                                artist.tracks.size
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.library_playlist_name_label)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
                enabled = name.isNotBlank()
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

@Composable
fun AddToPlaylistDialog(
    track: AudioFile,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playlists by PlayerController.playlists.collectAsState()
    var showNewInput by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.library_add_to_playlist_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showNewInput) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text(stringResource(R.string.library_playlist_field_label)) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = { showNewInput = false }) {
                            Text(stringResource(R.string.common_back))
                        }
                        TextButton(
                            enabled = newName.isNotBlank(),
                            onClick = {
                                val targetName = newName.trim()
                                scope.launch {
                                    val newId = PlayerController.createPlaylist(targetName, context)
                                    if (newId > 0) {
                                        PlayerController.addTrackToPlaylist(newId, track.path, context)
                                        Toast.makeText(
                                            context,
                                            AppLanguageManager.getString(
                                                context,
                                                R.string.library_added_to_playlist,
                                                targetName
                                            ),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    onDismiss()
                                }
                            }
                        ) { Text(stringResource(R.string.library_create_and_add)) }
                    }
                } else {
                    TextButton(
                        onClick = { showNewInput = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.library_new_playlist))
                    }
                    if (playlists.isNotEmpty()) {
                        HairlineDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            playlists.forEach { pl ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            scope.launch {
                                                PlayerController.addTrackToPlaylist(pl.id, track.path, context)
                                                Toast.makeText(
                                                    context,
                                                    AppLanguageManager.getString(
                                                        context,
                                                        R.string.library_added_to_playlist,
                                                        pl.name
                                                    ),
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                                onDismiss()
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.QueueMusic,
                                        null,
                                        Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        pl.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${pl.trackCount}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        }
    )
}

internal fun computeFastScrollerBubbleOffsetY(
    thumbOffsetPx: Int,
    bubbleSizePx: Int,
    bubbleGapPx: Int,
    trackHeightPx: Int,
    bottomPadPx: Int
): Int {
    val availableBottom = (trackHeightPx - bottomPadPx).coerceAtLeast(0)
    val maxBubbleTop = (availableBottom - bubbleSizePx).coerceAtLeast(0)
    return (thumbOffsetPx - bubbleSizePx - bubbleGapPx).coerceIn(0, maxBubbleTop)
}

private fun firstLetterBubble(raw: String?): String {
    val ch = raw?.trim()?.firstOrNull()?.uppercaseChar() ?: return "#"
    return if (ch.isLetterOrDigit()) ch.toString() else "#"
}

@Composable
private fun LibraryFastScrollList(
    listState: LazyListState,
    itemCount: Int,
    bottomPadding: Dp,
    labelProvider: (Int) -> String,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit
) {
    val canScroll by remember {
        derivedStateOf { listState.canScrollForward || listState.canScrollBackward }
    }
    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding),
            modifier = Modifier.fillMaxSize(),
            content = content
        )
        if (itemCount > 1 && canScroll) {
            LibraryFastScroller(
                listState = listState,
                itemCount = itemCount,
                bottomPadding = bottomPadding,
                labelProvider = labelProvider,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
            )
        }
    }
}

@Composable
private fun LibraryFastScroller(
    listState: LazyListState,
    itemCount: Int,
    bottomPadding: Dp,
    labelProvider: (Int) -> String,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var trackHeightPx by remember { mutableIntStateOf(1) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var activeIndex by remember { mutableIntStateOf(0) }

    val thumbHeightDp = 38.dp
    val bubbleSizeDp = 42.dp
    val bubbleGapDp = 8.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
    val bubbleSizePx = with(density) { bubbleSizeDp.roundToPx() }
    val bubbleGapPx = with(density) { bubbleGapDp.roundToPx() }
    val bottomPadPx = with(density) { bottomPadding.toPx() }

    val listFraction by remember(itemCount) {
        derivedStateOf {
            val total = (itemCount - listState.layoutInfo.visibleItemsInfo.size).coerceAtLeast(1)
            (listState.firstVisibleItemIndex.toFloat() / total).coerceIn(0f, 1f)
        }
    }

    val currentFraction = if (isDragging) dragFraction else listFraction
    val usableHeightPx = (trackHeightPx - thumbHeightPx - bottomPadPx).coerceAtLeast(1f)
    val thumbOffsetPx = (currentFraction * usableHeightPx).roundToInt()

    val bubbleOffsetY = computeFastScrollerBubbleOffsetY(
        thumbOffsetPx = thumbOffsetPx,
        bubbleSizePx = bubbleSizePx,
        bubbleGapPx = bubbleGapPx,
        trackHeightPx = trackHeightPx,
        bottomPadPx = bottomPadPx.roundToInt()
    )

    val bubbleLabel = if (isDragging && itemCount > 0) {
        labelProvider(activeIndex.coerceIn(0, itemCount - 1))
    } else {
        ""
    }

    fun jumpToFraction(yPx: Float) {
        if (itemCount <= 0) return
        val frac = ((yPx - thumbHeightPx / 2f) / usableHeightPx).coerceIn(0f, 1f)
        dragFraction = frac
        val targetIdx = (frac * (itemCount - 1)).roundToInt().coerceIn(0, itemCount - 1)
        activeIndex = targetIdx
        scope.launch {
            listState.scrollToItem(targetIdx)
        }
    }

    val thumbWidth by animateDpAsState(
        targetValue = if (isDragging) 5.dp else 3.dp,
        animationSpec = tween(140),
        label = "fastScrollThumbWidth"
    )
    val activeAccent = LocalDynamicAccent.current
    val bubbleShape = remember {
        RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp)
    }

    Box(
        modifier = modifier
            .width(24.dp)
            .onSizeChanged { trackHeightPx = it.height }
            .pointerInput(itemCount) {
                detectTapGestures { offset ->
                    jumpToFraction(offset.y)
                }
            }
            .pointerInput(itemCount) {
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        jumpToFraction(offset.y)
                    },
                    onDragEnd = { isDragging = false },
                    onDragCancel = { isDragging = false },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        jumpToFraction(change.position.y)
                    }
                )
            }
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(x = with(density) { (-2).dp.roundToPx() }, y = thumbOffsetPx) }
                .width(thumbWidth)
                .height(thumbHeightDp)
                .clip(CircleShape)
                .background(
                    if (isDragging) activeAccent
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
                )
        )

        AnimatedVisibility(
            visible = isDragging && bubbleLabel.isNotEmpty(),
            enter = fadeIn(tween(120)) + scaleIn(initialScale = 0.85f),
            exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.85f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset {
                    IntOffset(
                        x = with(density) { (-28).dp.roundToPx() },
                        y = bubbleOffsetY
                    )
                }
        ) {
            Surface(
                shape = bubbleShape,
                color = lerp(MaterialTheme.colorScheme.surfaceContainerHigh, activeAccent, 0.24f),
                border = BorderStroke(0.5.dp, activeAccent.copy(alpha = 0.30f)),
                shadowElevation = 4.dp,
                modifier = Modifier.size(bubbleSizeDp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        bubbleLabel,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = activeAccent
                    )
                }
            }
        }
    }
}

internal fun isHiResTrack(sampleRate: Int, bitDepth: Int, extension: String = ""): Boolean {
    val ext = extension.trim().uppercase()
    if (ext == "DSF" || ext == "DFF") return true
    return bitDepth >= 24 && sampleRate >= 48000
}

internal fun formatTrackQualityMicroText(
    sampleRate: Int,
    bitDepth: Int,
    extension: String
): String? {
    val ext = extension.trim().uppercase()
    if (ext == "DSF" || ext == "DFF") return "DSD"
    // Do not clutter standard <= 16bit / 44.1kHz tracks
    if (bitDepth <= 16 && sampleRate <= 44100) return null
    val rateStr = when {
        sampleRate >= 352800 -> "352.8"
        sampleRate >= 192000 -> "192"
        sampleRate >= 176400 -> "176.4"
        sampleRate >= 96000 -> "96"
        sampleRate >= 88200 -> "88.2"
        sampleRate >= 48000 -> "48"
        sampleRate > 0 -> "44.1"
        else -> ""
    }
    val spec = buildString {
        if (bitDepth > 0 && rateStr.isNotEmpty()) append("$bitDepth/$rateStr")
        else if (bitDepth > 0) append("${bitDepth}bit")
        else if (rateStr.isNotEmpty()) append("${rateStr}k")
    }
    val fmt = ext.takeIf { it in setOf("FLAC", "WAV", "ALAC", "AIFF", "WV", "APE") }
    return listOfNotNull(spec.takeIf { it.isNotEmpty() }, fmt).joinToString(" ")
        .ifEmpty { null }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LotusTrackRow(
    track: AudioFile,
    isActive: Boolean,
    onClick: () -> Unit,
    deviceId: String = "",
    showMenu: Boolean = true,
    playlistId: Long? = null,
    onRemovedFromPlaylist: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val favPaths by PlayerController.favoritePaths.collectAsState()
    val isFavorite = track.path in favPaths

    var cover by remember(track.path) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showInfoDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showPlaylistDialog by remember { mutableStateOf(false) }

    LaunchedEffect(track.path) {
        cover = withContext(Dispatchers.IO) {
            ImageUtils.getCoverThumbnail(context, track.path, track.metadata["coverPath"])
        }
    }

    val sampleRate = track.metadata["sampleRate"]?.toIntOrNull() ?: 0
    val bitDepth = track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
    val durationMs = track.metadata["duration"]?.toLongOrNull() ?: 0L
    val qualityLabel = remember(sampleRate, bitDepth, track.extension) {
        formatTrackQualityMicroText(sampleRate, bitDepth, track.extension)
    }
    val isTrueHiRes = remember(sampleRate, bitDepth, track.extension) {
        isHiResTrack(sampleRate, bitDepth, track.extension)
    }

    val isDark = LocalIsDarkTheme.current
    val hiResColor = if (isDark) HiResAmberDark else HiResAmberLight
    val activeAccent = LocalDynamicAccent.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(
                start = 20.dp,
                end = if (showMenu) 8.dp else 20.dp,
                top = 11.dp,
                bottom = 11.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left column: Album art (50dp, 9dp corner radius)
        Box(
            modifier = Modifier
                .size(50.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            if (cover != null) {
                Image(
                    bitmap = cover!!.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    Icons.Default.MusicNote,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f),
                    modifier = Modifier.size(22.dp)
                )
            }
            if (isActive) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.50f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = activeAccent,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        Spacer(Modifier.width(14.dp))

        // Center column: Title + Artist (+ subtle Hi-Res micro-badge if Hi-Res)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = track.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isActive) activeAccent
                else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier
                    .fillMaxWidth()
                    .basicMarquee()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = displayArtist(track.metadata["artist"]),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (qualityLabel != null) {
                    Text(
                        text = " · $qualityLabel",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontFeatureSettings = "tnum"
                        ),
                        fontWeight = if (isTrueHiRes) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isTrueHiRes) hiResColor
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f),
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(Modifier.width(10.dp))

        // Right column: Muted duration + context menu
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (durationMs > 0) {
                Text(
                    text = formatDuration(durationMs),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFeatureSettings = "tnum"
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }

            if (showMenu) {
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                            .size(44.dp)
                    ) {
                        Icon(
                            Icons.Default.MoreVert,
                            stringResource(R.string.common_menu),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_menu_play)) },
                            leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
                            onClick = {
                                menuExpanded = false
                                onClick()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_menu_play_next)) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null) },
                            onClick = {
                                menuExpanded = false
                                PlayerController.playNextInQueue(track)
                                Toast.makeText(
                                    context,
                                    AppLanguageManager.getString(context, R.string.library_toast_play_next),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_menu_add_to_queue)) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) },
                            onClick = {
                                menuExpanded = false
                                PlayerController.addToQueue(track)
                                Toast.makeText(
                                    context,
                                    AppLanguageManager.getString(context, R.string.library_toast_added_to_queue),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        )
                        if (!com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.isLiveRadioTrack(track)) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.rec_play_similar)) },
                                leadingIcon = { Icon(Icons.Default.AutoAwesome, null) },
                                onClick = {
                                    menuExpanded = false
                                    scope.launch {
                                        val devId = deviceId.ifBlank { GlobalUtils.getCurrentDeviceId() ?: "" }
                                        val allTracks = PlayerController.libraryTracks.value
                                        val queue = RecommendationEngine.buildSimilarQueueForTrack(
                                            context = context,
                                            seedTrack = track,
                                            tracks = allTracks,
                                            favoritePaths = favPaths
                                        )
                                        PlayerController.playFromList(track, queue, devId, context)
                                        Toast.makeText(
                                            context,
                                            AppLanguageManager.getString(
                                                context,
                                                R.string.rec_similar_started_toast,
                                                queue.size
                                            ),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (isFavorite) R.string.library_menu_remove_favorite
                                            else R.string.library_menu_add_favorite
                                        )
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        null,
                                        tint = if (isFavorite) MaterialTheme.colorScheme.error
                                        else LocalContentColor.current
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    scope.launch {
                                        val added = PlayerController.toggleFavorite(track.path, context)
                                        Toast.makeText(
                                            context,
                                            AppLanguageManager.getString(
                                                context,
                                                if (added) R.string.library_toast_added_favorite
                                                else R.string.library_toast_removed_favorite
                                            ),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_add_to_playlist_title)) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                            onClick = {
                                menuExpanded = false
                                showPlaylistDialog = true
                            }
                        )
                        if (playlistId != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.library_menu_remove_from_playlist)) },
                                leadingIcon = { Icon(Icons.Default.PlaylistRemove, null) },
                                onClick = {
                                    menuExpanded = false
                                    scope.launch {
                                        PlayerController.removeTrackFromPlaylist(playlistId, track.path, context)
                                        onRemovedFromPlaylist?.invoke()
                                    }
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.library_menu_file_info)) },
                            leadingIcon = { Icon(Icons.Default.Info, null) },
                            onClick = {
                                menuExpanded = false
                                showInfoDialog = true
                            }
                        )
                        HairlineDivider(modifier = Modifier.padding(vertical = 4.dp))
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(R.string.common_delete),
                                    color = MaterialTheme.colorScheme.error
                                )
                            },
                            leadingIcon = {
                                Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                            },
                            onClick = {
                                menuExpanded = false
                                showDeleteDialog = true
                            }
                        )
                    }
                }
            }
        }
    }

    if (showInfoDialog) {
        TrackFileInfoDialog(track = track, onDismiss = { showInfoDialog = false })
    }

    if (showPlaylistDialog) {
        AddToPlaylistDialog(track = track, onDismiss = { showPlaylistDialog = false })
    }

    if (showDeleteDialog) {
        DeleteTrackDialog(
            track = track,
            onDismiss = { showDeleteDialog = false },
            onConfirm = { deleteFile ->
                showDeleteDialog = false
                scope.launch {
                    val devId = deviceId.ifBlank { GlobalUtils.getCurrentDeviceId() ?: "" }
                    PlayerController.removeTrack(
                        track = track,
                        deleteFile = deleteFile,
                        deviceId = devId,
                        context = context
                    )
                    Toast.makeText(
                        context,
                        AppLanguageManager.getString(
                            context,
                            if (deleteFile) R.string.library_toast_file_deleted
                            else R.string.library_toast_removed_from_library
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }
}

@Composable
fun TrackFileInfoDialog(track: AudioFile, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var meta by remember { mutableStateOf<AudioMetadataEntity?>(null) }
    var fileSizeBytes by remember { mutableLongStateOf(0L) }

    LaunchedEffect(track.path) {
        withContext(Dispatchers.IO) {
            if (isNetworkStreamUrl(track.path)) {
                meta = null
                fileSizeBytes = track.metadata["fileSize"]?.toLongOrNull() ?: 0L
            } else {
                meta = AppDatabase.getDatabase(context).audioMetadataDao().getMetadata(track.path)
                val f = File(track.path)
                fileSizeBytes = meta?.fileSize?.takeIf { it > 0 }
                    ?: if (f.exists()) f.length() else 0L
            }
        }
    }

    InfoSheetDialog(
        title = stringResource(R.string.track_info_title),
        icon = Icons.Default.Info,
        onDismiss = onDismiss
    ) {
        val m = meta
        SpecRow(
            stringResource(R.string.track_info_field_title),
            m?.title?.ifBlank { track.name } ?: track.name
        )
        val rawArtist = m?.artist?.ifBlank { null } ?: track.metadata["artist"]
        SpecRow(
            stringResource(R.string.track_info_field_artist),
            if (rawArtist.isNullOrBlank()) "—" else displayArtist(rawArtist)
        )
        (m?.album?.takeIf { it.isNotBlank() } ?: track.metadata["album"]?.takeIf { it.isNotBlank() })?.let {
            SpecRow(stringResource(R.string.track_info_field_album), displayAlbum(it))
        }
        m?.genre?.takeIf { it.isNotBlank() }?.let {
            SpecRow(stringResource(R.string.track_info_field_genre), it)
        }
        m?.year?.takeIf { it > 0 }?.let {
            SpecRow(stringResource(R.string.track_info_field_year), it.toString())
        }
        SpecRow(
            stringResource(R.string.track_info_field_sample_rate),
            formatSampleRate(m?.sampleRate ?: track.metadata["sampleRate"]?.toIntOrNull() ?: 0)
        )
        val bits = m?.bitsPerSample ?: track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
        SpecRow(
            stringResource(R.string.track_info_field_bit_depth),
            if (bits > 0) stringResource(R.string.track_info_bits_value, bits) else "—"
        )
        SpecRow(
            stringResource(R.string.track_info_field_channels),
            formatChannels(m?.channels ?: track.metadata["channels"]?.toIntOrNull() ?: 0)
        )
        (m?.codec?.takeIf { it.isNotBlank() } ?: track.metadata["codec"]?.takeIf { it.isNotBlank() })?.let {
            SpecRow(stringResource(R.string.track_info_field_codec), it.uppercase())
        }
        m?.format?.takeIf { it.isNotBlank() }?.let {
            SpecRow(stringResource(R.string.track_info_field_sample_format), it)
        }
        (m?.bitRate?.takeIf { it > 0 } ?: track.metadata["bitRate"]?.toLongOrNull()?.takeIf { it > 0 })?.let {
            SpecRow(
                stringResource(R.string.track_info_field_bitrate),
                stringResource(R.string.track_info_bitrate_value, (it / 1000).toInt())
            )
        }
        val dur = m?.duration ?: track.metadata["duration"]?.toLongOrNull() ?: 0L
        if (dur > 0) {
            SpecRow(stringResource(R.string.track_info_field_duration), formatDuration(dur))
        }
        if (fileSizeBytes > 0) {
            val mb = fileSizeBytes / (1024.0 * 1024.0)
            SpecRow(
                stringResource(R.string.track_info_field_size),
                stringResource(R.string.common_size_mb_decimal2, mb)
            )
        }
        SpecRow(stringResource(R.string.track_info_field_path), track.path, showDivider = false)
    }
}

@Composable
fun DeleteTrackDialog(
    track: AudioFile,
    onDismiss: () -> Unit,
    onConfirm: (deleteFile: Boolean) -> Unit
) {
    var deleteFromDisk by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.library_delete_track_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.library_delete_track_message, track.name),
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { deleteFromDisk = !deleteFromDisk }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = deleteFromDisk,
                        onCheckedChange = { deleteFromDisk = it }
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.library_delete_from_disk),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(deleteFromDisk) },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                Text(stringResource(R.string.common_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

@Composable
fun QualityChip(sampleRate: Int, bitDepth: Int) {
    val label = formatTrackQualityMicroText(sampleRate, bitDepth, "") ?: return
    val isTrueHiRes = isHiResTrack(sampleRate, bitDepth)
    val isDark = LocalIsDarkTheme.current
    val hiResColor = if (isDark) HiResAmberDark else HiResAmberLight
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall.copy(
            fontSize = 11.sp,
            fontFeatureSettings = "tnum"
        ),
        fontWeight = if (isTrueHiRes) FontWeight.SemiBold else FontWeight.Normal,
        color = if (isTrueHiRes) hiResColor
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f)
    )
}

fun formatDuration(ms: Long): String {
    val min = TimeUnit.MILLISECONDS.toMinutes(ms)
    val sec = TimeUnit.MILLISECONDS.toSeconds(ms) % 60
    return "%d:%02d".format(min, sec)
}
