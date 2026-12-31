package com.dxrkfuture.usbhuskplayer

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp as floatLerp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity
import com.dxrkfuture.usbhuskplayer.Utils.DspChainManager
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.LibraryGroupingUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.RecommendationEngine
import com.dxrkfuture.usbhuskplayer.Utils.RepeatMode
import com.dxrkfuture.usbhuskplayer.Utils.logError
import com.dxrkfuture.usbhuskplayer.ui.components.AppBackdropLayer
import com.dxrkfuture.usbhuskplayer.ui.components.HairlineDivider
import com.dxrkfuture.usbhuskplayer.ui.components.HuskPill
import com.dxrkfuture.usbhuskplayer.ui.components.PressableIconButton
import com.dxrkfuture.usbhuskplayer.ui.components.pressScale
import com.dxrkfuture.usbhuskplayer.ui.theme.AccentMode
import com.dxrkfuture.usbhuskplayer.ui.theme.AppearanceManager
import com.dxrkfuture.usbhuskplayer.ui.theme.BackgroundPreset
import com.dxrkfuture.usbhuskplayer.ui.theme.HuskDarkBg
import com.dxrkfuture.usbhuskplayer.ui.theme.HuskDarkInk
import com.dxrkfuture.usbhuskplayer.ui.theme.HuskMilkySurface
import com.dxrkfuture.usbhuskplayer.ui.theme.HuskMiniPlayerDark
import com.dxrkfuture.usbhuskplayer.ui.theme.HuskMutedText
import com.dxrkfuture.usbhuskplayer.ui.theme.HuskSoftWhite
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalCoverAccent
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalCoverPalette
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalDynamicAccent
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalIsDarkTheme
import com.dxrkfuture.usbhuskplayer.ui.theme.contrastingInk
import com.dxrkfuture.usbhuskplayer.ui.theme.getOrCreateAmbientBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.absoluteValue
import kotlin.math.hypot

// ─── Mini Player ──────────────────────────────────────────────────────────────

@Composable
fun MiniPlayer(
    deviceId: String,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
    onVerticalDrag: ((Float) -> Unit)? = null,
    onVerticalDragEnd: ((Float) -> Unit)? = null
) {
    val context = LocalContext.current
    val viewConfig = LocalViewConfiguration.current
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val isPlaying by PlayerController.isPlaying.collectAsState()
    val scope = rememberCoroutineScope()
    val onExpandState by rememberUpdatedState(onExpand)
    val onVerticalDragState by rememberUpdatedState(onVerticalDrag)
    val onVerticalDragEndState by rememberUpdatedState(onVerticalDragEnd)
    val latestDeviceId by rememberUpdatedState(deviceId)
    val appearance by AppearanceManager.settings.collectAsState()
    val coverAccent = LocalCoverAccent.current
    val coverPalette = LocalCoverPalette.current
    val dynamicAccent = LocalDynamicAccent.current
    val useWarmMiniColor = appearance.playerCoverEffects || appearance.accentMode == AccentMode.COVER
    val miniAccent = if (useWarmMiniColor) coverAccent else dynamicAccent

    if (currentTrack == null) return

    val track = currentTrack!!
    var cover by remember(track.path) { mutableStateOf<Bitmap?>(null) }
    var progressFraction by remember(track.path) { mutableFloatStateOf(0f) }

    val swipeOffsetX = remember { Animatable(0f) }

    LaunchedEffect(track.path) {
        cover = withContext(Dispatchers.IO) {
            ImageUtils.getCoverThumbnail(context, track.path, track.metadata["coverPath"])
        }
    }

    LaunchedEffect(track.path, isPlaying) {
        while (true) {
            val dur = GlobalUtils.getCurrentTrackDurationMs()
                .takeIf { it > 0 }
                ?: track.metadata["duration"]?.toLongOrNull()
                ?: 0L
            val pos = GlobalUtils.getCurrentPositionMs()
            progressFraction = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
            if (!isPlaying) break
            delay(500L)
        }
    }

    val isDark = LocalIsDarkTheme.current
    val solidBg = when {
        useWarmMiniColor && isDark -> lerp(
            lerp(HuskMiniPlayerDark, coverPalette.primaryBg, 0.20f),
            coverAccent,
            0.06f
        )
        useWarmMiniColor && !isDark -> lerp(Color(0xFFF3F4F8), coverAccent, 0.08f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .graphicsLayer { translationX = swipeOffsetX.value }
            .clip(RoundedCornerShape(16.dp))
            .pointerInput(track.path) {
                val touchSlop = viewConfig.touchSlop
                val upThreshold = 40.dp.toPx()
                val horizThreshold = 48.dp.toPx()
                var totalDx = 0f
                var totalDy = 0f
                var axisChosen = false
                var horizontalAxis = false
                val velocityTracker = VelocityTracker()

                detectDragGestures(
                    onDragStart = {
                        totalDx = 0f
                        totalDy = 0f
                        axisChosen = false
                        horizontalAxis = false
                        velocityTracker.resetTracking()
                    },
                    onDragEnd = {
                        val vel = velocityTracker.calculateVelocity()
                        if (axisChosen && horizontalAxis) {
                            val swipeNext = (totalDx < -horizThreshold || vel.x < -450f) && PlayerController.hasNext()
                            val swipePrev = (totalDx > horizThreshold || vel.x > 450f) && PlayerController.hasPrev()
                            val activeDevId = latestDeviceId.ifBlank { GlobalUtils.getCurrentDeviceId() ?: "" }
                            if (swipeNext) {
                                scope.launch {
                                    try { PlayerController.playNext(activeDevId, context) }
                                    catch (e: Exception) { logError("swipe next", e) }
                                }
                            } else if (swipePrev) {
                                scope.launch {
                                    try { PlayerController.playPrevious(activeDevId, context) }
                                    catch (e: Exception) { logError("swipe prev", e) }
                                }
                            }
                            scope.launch { swipeOffsetX.animateTo(0f, tween(160)) }
                        } else if (axisChosen) {
                            val verticalEnd = onVerticalDragEndState
                            if (verticalEnd != null) {
                                verticalEnd(vel.y)
                            } else if (totalDy < -upThreshold) {
                                onExpandState()
                            }
                        }
                        totalDx = 0f
                        totalDy = 0f
                        axisChosen = false
                    },
                    onDragCancel = {
                        if (axisChosen && !horizontalAxis) {
                            onVerticalDragEndState?.invoke(0f)
                        }
                        totalDx = 0f
                        totalDy = 0f
                        axisChosen = false
                        scope.launch { swipeOffsetX.animateTo(0f, tween(160)) }
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        totalDx += dragAmount.x
                        totalDy += dragAmount.y
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        if (!axisChosen && hypot(totalDx, totalDy) > touchSlop) {
                            axisChosen = true
                            horizontalAxis = abs(totalDx) > abs(totalDy)
                        }
                        if (axisChosen) {
                            if (horizontalAxis) {
                                scope.launch {
                                    swipeOffsetX.snapTo((totalDx * 0.48f).coerceIn(-96f, 96f))
                                }
                            } else {
                                onVerticalDragState?.invoke(dragAmount.y)
                            }
                        }
                    }
                )
            }
            .clickable(onClick = onExpand),
        shape = RoundedCornerShape(16.dp),
        color = solidBg,
        tonalElevation = 0.dp,
        shadowElevation = 4.dp
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(start = 8.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center
                ) {
                    if (cover != null) {
                        Image(
                            cover!!.asImageBitmap(),
                            null,
                            Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Icon(
                            Icons.Default.MusicNote,
                            null,
                            Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                        )
                    }
                }

                Spacer(Modifier.width(12.dp))

                Column(Modifier.weight(1f)) {
                    Text(
                        track.name,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.5.sp),
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        displayArtist(track.metadata["artist"]),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                PressableIconButton(
                    onClick = {
                        scope.launch {
                            try { PlayerController.togglePlayPause(deviceId, context) }
                            catch (e: Exception) { logError("toggle error", e) }
                        }
                    },
                    modifier = Modifier.size(42.dp),
                    pressedScale = 0.92f
                ) {
                    Icon(
                        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        stringResource(if (isPlaying) R.string.player_pause else R.string.player_play),
                        modifier = Modifier.size(25.dp),
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }

                PressableIconButton(
                    onClick = {
                        scope.launch {
                            try { PlayerController.playNext(deviceId, context) }
                            catch (e: Exception) { logError("next error", e) }
                        }
                    },
                    modifier = Modifier.size(40.dp),
                    pressedScale = 0.92f
                ) {
                    Icon(
                        Icons.Default.SkipNext,
                        stringResource(R.string.player_next),
                        modifier = Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Soft inset progress strip along the bottom
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 4.dp)
                    .height(2.5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progressFraction)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(miniAccent)
                )
            }
        }
    }
}

// ─── Pager Helper ─────────────────────────────────────────────────────────────

private fun PagerState.calculateCurrentOffsetForPage(page: Int): Float =
    (currentPage - page) + currentPageOffsetFraction

// ─── Expanded Player ──────────────────────────────────────────────────────────

private data class CachedPlayerVisuals(
    val coverImage: ImageBitmap?,
    val blurredBgImage: ImageBitmap?
)

private val playerVisualsCache = android.util.LruCache<String, CachedPlayerVisuals>(16)

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("DefaultLocale")
@Composable
fun ExpandedPlayer(
    deviceId: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    contentAlphaProvider: () -> Float = { 1f }
) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val queue by PlayerController.trackList.collectAsState()
    val queueIndex by PlayerController.currentIndex.collectAsState()
    val isPlaying by PlayerController.isPlaying.collectAsState()
    val isShuffle by PlayerController.isShuffleEnabled.collectAsState()
    val repeatMode by PlayerController.repeatMode.collectAsState()
    val chainState by DspChainManager.chainState.collectAsState()
    val scope = rememberCoroutineScope()
    val config = LocalConfiguration.current
    val isLandscape = config.screenWidthDp > config.screenHeightDp
    val appearance by AppearanceManager.settings.collectAsState()
    val isDark = LocalIsDarkTheme.current
    val coverEffects = appearance.playerCoverEffects
    val coverAccent = LocalCoverAccent.current
    val coverPalette = LocalCoverPalette.current
    val dynamicAccent = if (coverEffects) coverAccent else MaterialTheme.colorScheme.primary
    val useDarkPlayerChrome = coverEffects || isDark
    val fgInk = if (coverEffects) HuskSoftWhite else MaterialTheme.colorScheme.onBackground
    val mutedInk = if (coverEffects) HuskMutedText else MaterialTheme.colorScheme.onSurfaceVariant
    val playBtnColor = if (coverEffects) lerp(HuskMilkySurface, dynamicAccent, 0.72f) else dynamicAccent
    val playIconInk = contrastingInk(playBtnColor)

    val track = currentTrack
    LaunchedEffect(track == null) {
        if (track == null) onDismiss()
    }
    if (track == null) return

    // Queue backing the cover HorizontalPager
    val pagerTracks = remember(queue, track) {
        if (queue.isNotEmpty()) queue else listOf(track)
    }
    val safeIndex = remember(pagerTracks, queueIndex, track.path) {
        if (queueIndex in pagerTracks.indices && pagerTracks[queueIndex].path == track.path) {
            queueIndex
        } else {
            pagerTracks.indexOfFirst { it.path == track.path }.coerceAtLeast(0)
        }
    }

    val pagerState = rememberPagerState(initialPage = safeIndex) { pagerTracks.size }
    val latestSafeIndex by rememberUpdatedState(safeIndex)
    val latestTracks by rememberUpdatedState(pagerTracks)
    val latestDeviceId by rememberUpdatedState(deviceId)
    var isProgrammaticScroll by remember { mutableStateOf(false) }

    // Sync: external track change (Next/Prev buttons, auto-advance, queue selection) -> animate pager
    LaunchedEffect(safeIndex, pagerTracks.size) {
        if (safeIndex in pagerTracks.indices && pagerState.currentPage != safeIndex) {
            isProgrammaticScroll = true
            try {
                if (abs(pagerState.currentPage - safeIndex) > 4) {
                    pagerState.scrollToPage(safeIndex)
                } else {
                    pagerState.animateScrollToPage(safeIndex)
                }
            } finally {
                isProgrammaticScroll = false
            }
        }
    }

    // Sync: user horizontal swipe -> switch track only after scroll settles (no double-firing / stutter)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage to pagerState.isScrollInProgress }
            .distinctUntilChanged()
            .collectLatest { (settledPage, scrolling) ->
                if (scrolling || isProgrammaticScroll) return@collectLatest
                val curIdx = latestSafeIndex
                if (settledPage != curIdx && settledPage in latestTracks.indices) {
                    delay(90L)
                    if (!pagerState.isScrollInProgress &&
                        !isProgrammaticScroll &&
                        pagerState.settledPage == settledPage &&
                        settledPage != latestSafeIndex &&
                        settledPage in latestTracks.indices
                    ) {
                        val devId = GlobalUtils.selectedDeviceId.value
                            .ifBlank { latestDeviceId.ifBlank { GlobalUtils.getCurrentDeviceId() ?: "" } }
                        try {
                            PlayerController.playAtIndex(settledPage, devId, context)
                        } catch (e: Exception) {
                            logError("pager switch", e)
                        }
                    }
                }
            }
    }

    var blurredBg by remember(track.path) {
        mutableStateOf(playerVisualsCache.get(track.path)?.blurredBgImage)
    }
    var metadata by remember(track.path) { mutableStateOf<AudioMetadataEntity?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var showMetadata by remember { mutableStateOf(false) }
    var showPath by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showArtistSheet by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val favPaths by PlayerController.favoritePaths.collectAsState()
    val isFavorite = track.path in favPaths
    var showAddToPlaylist by remember { mutableStateOf(false) }
    val isDspActive = chainState.masterEnabled && chainState.nodes.any { it.enabled }

    LaunchedEffect(track.path) {
        val cached = playerVisualsCache.get(track.path)
        if (cached != null) {
            blurredBg = cached.blurredBgImage
            withContext(Dispatchers.IO) {
                metadata = db.audioMetadataDao().getMetadata(track.path)
            }
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            metadata = db.audioMetadataDao().getMetadata(track.path)
            val bmp = ImageUtils.getCoverForPlayer(context, track.path, track.metadata["coverPath"])
            val coverImg = bmp?.asImageBitmap()
            val blurredImg = getOrCreateAmbientBlur(track.path, bmp)
            playerVisualsCache.put(track.path, CachedPlayerVisuals(coverImg, blurredImg))
            blurredBg = blurredImg
        }
    }

    val coverScale by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0.92f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "coverPlayScale"
    )

    val gradientOverlay = remember {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.0f to HuskDarkBg.copy(alpha = 0.58f),
                0.38f to HuskDarkBg.copy(alpha = 0.30f),
                0.72f to HuskDarkBg.copy(alpha = 0.84f),
                1.0f to HuskDarkBg.copy(alpha = 0.96f)
            )
        )
    }

    BoxWithConstraints(
        modifier = modifier.background(if (coverEffects) HuskDarkBg else MaterialTheme.colorScheme.background)
    ) {
        if (coverEffects) {
            // 1. Pre-blurred cached cover bitmap
            Crossfade(
                targetState = blurredBg,
                animationSpec = tween(durationMillis = 360),
                label = "ambientCoverBg",
                modifier = Modifier.fillMaxSize()
            ) { bgImg ->
                if (bgImg != null) {
                    Image(
                        bitmap = bgImg,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.Low
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.radialGradient(
                                    colors = listOf(
                                        Color(0xFF282016),
                                        Color(0xFF13151C),
                                        HuskDarkBg
                                    )
                                )
                            )
                    )
                }
            }

            // 2. Static dark ambient gradient overlay (zero allocations per frame)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(gradientOverlay)
            )
        } else if (appearance.backgroundPreset != BackgroundPreset.CLEAN) {
            AppBackdropLayer(
                appearance = appearance,
                coverPalette = coverPalette,
                blurredCover = blurredBg,
                hasTrack = true,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 3. Adaptive foreground content
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = contentAlphaProvider() }
                .windowInsetsPadding(WindowInsets.systemBars)
        ) {
            // Top bar: collapse arrow center, menu right
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Icon(
                        Icons.Default.KeyboardArrowDown,
                        stringResource(R.string.player_collapse),
                        Modifier.size(30.dp),
                        tint = fgInk.copy(alpha = 0.80f)
                    )
                }
                Box(Modifier.align(Alignment.CenterEnd)) {
                    IconButton(onClick = { showMenu = !showMenu }) {
                        Icon(
                            Icons.Default.MoreVert,
                            stringResource(R.string.common_menu),
                            tint = fgInk.copy(alpha = 0.84f)
                        )
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.player_details)) },
                            onClick = {
                                showMenu = false
                                showMetadata = true
                            },
                            leadingIcon = { Icon(Icons.Default.Info, null) }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.player_signal_path)) },
                            onClick = {
                                showMenu = false
                                showPath = true
                            },
                            leadingIcon = { Icon(Icons.Default.Tune, null) }
                        )
                        if (!com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.isLiveRadioTrack(track)) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.rec_play_similar)) },
                                onClick = {
                                    showMenu = false
                                    scope.launch {
                                        val devId = deviceId.ifBlank { GlobalUtils.getCurrentDeviceId() ?: "" }
                                        val queue = RecommendationEngine.buildSimilarQueueForTrack(
                                            context = context,
                                            seedTrack = track,
                                            tracks = PlayerController.libraryTracks.value,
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
                                },
                                leadingIcon = { Icon(Icons.Default.AutoAwesome, null) }
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.radio_history_copy_action)) },
                                onClick = {
                                    showMenu = false
                                    val artist = track.metadata["artist"].orEmpty()
                                    val title = track.metadata["title"]?.takeIf { it.isNotBlank() } ?: track.name
                                    com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.copyTrackToClipboard(
                                        context,
                                        artist,
                                        title
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.ContentCopy, null) }
                            )
                        }
                        if (!com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl(track.path)) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.library_add_to_playlist_title)) },
                                onClick = {
                                    showMenu = false
                                    showAddToPlaylist = true
                                },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(R.string.common_delete),
                                        color = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    showDeleteConfirm = true
                                },
                                leadingIcon = {
                                    Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                                }
                            )
                        }
                    }
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                val isCompactHeight = maxHeight < 620.dp

                if (isLandscape) {
                    val coverSide = minOf(maxHeight - 28.dp, maxWidth * 0.38f).coerceAtLeast(140.dp)
                    Row(
                        Modifier
                            .fillMaxSize()
                            .padding(start = 28.dp, end = 28.dp, top = 4.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CoverCarouselPager(
                            pagerState = pagerState,
                            tracks = pagerTracks,
                            activeIndex = safeIndex,
                            coverSide = coverSide,
                            horizontalEdgePadding = 0.dp,
                            coverPlayScaleProvider = { coverScale },
                            modifier = Modifier.size(coverSide)
                        )

                        Spacer(Modifier.width(32.dp))

                        Column(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.Center
                        ) {
                            val isLiveRadio = com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.isLiveRadioTrack(track)
                            TitleWithFavoriteBlock(
                                title = track.name,
                                artist = displayArtist(track.metadata["artist"]),
                                isFavorite = isFavorite,
                                foregroundColor = fgInk,
                                mutedColor = mutedInk,
                                isLiveRadio = isLiveRadio,
                                streamUrl = track.path,
                                stationName = track.metadata["stationName"].orEmpty(),
                                onArtistClick = { showArtistSheet = true },
                                onToggleFavorite = {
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
                            Spacer(Modifier.height(14.dp))
                            PlaybackSeekBar(
                                showTimeLabels = true,
                                activeColor = dynamicAccent,
                                inactiveColor = fgInk.copy(alpha = 0.18f),
                                labelColor = mutedInk,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(6.dp))
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                AudioSpecLine(
                                    track = track,
                                    metadata = metadata,
                                    isPlaying = isPlaying,
                                    onOpenPath = { showPath = true },
                                    onAmbientDark = useDarkPlayerChrome
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            TransportRow(
                                isPlaying = isPlaying,
                                foregroundColor = fgInk,
                                playButtonColor = playBtnColor,
                                playIconColor = playIconInk,
                                onPrev = {
                                    scope.launch {
                                        try { PlayerController.playPrevious(deviceId, context) }
                                        catch (e: Exception) { logError("prev", e) }
                                    }
                                },
                                onToggle = {
                                    scope.launch {
                                        try { PlayerController.togglePlayPause(deviceId, context) }
                                        catch (e: Exception) { logError("toggle", e) }
                                    }
                                },
                                onNext = {
                                    scope.launch {
                                        try { PlayerController.playNext(deviceId, context) }
                                        catch (e: Exception) { logError("next", e) }
                                    }
                                },
                                compact = true
                            )
                            Spacer(Modifier.height(8.dp))
                            SecondaryActionsRow(
                                isShuffle = isShuffle,
                                isDspActive = isDspActive,
                                repeatMode = repeatMode,
                                accentColor = dynamicAccent,
                                mutedColor = mutedInk,
                                onToggleShuffle = { PlayerController.toggleShuffle() },
                                onOpenDspPath = { showPath = true },
                                onOpenQueue = { showQueue = true },
                                onCycleRepeat = { PlayerController.cycleRepeatMode() }
                            )
                        }
                    }
                } else {
                    // Portrait: edge-to-edge HorizontalPager carousel + adaptive cover size
                    val heightRatio = if (isCompactHeight) 0.43f else 0.47f
                    val coverSide = minOf(maxWidth - 36.dp, maxHeight * heightRatio).coerceAtLeast(150.dp)
                    val edgePad = ((maxWidth - coverSide) / 2).coerceAtLeast(18.dp)
                    val transportGap = if (isCompactHeight) 12.dp else 16.dp

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = 2.dp, bottom = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Spacer(Modifier.weight(0.15f))

                        CoverCarouselPager(
                            pagerState = pagerState,
                            tracks = pagerTracks,
                            activeIndex = safeIndex,
                            coverSide = coverSide,
                            horizontalEdgePadding = edgePad,
                            coverPlayScaleProvider = { coverScale },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(coverSide)
                        )

                        Spacer(Modifier.weight(0.28f))

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            val isLiveRadio = com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.isLiveRadioTrack(track)
                            TitleWithFavoriteBlock(
                                title = track.name,
                                artist = displayArtist(track.metadata["artist"]),
                                isFavorite = isFavorite,
                                foregroundColor = fgInk,
                                mutedColor = mutedInk,
                                isLiveRadio = isLiveRadio,
                                streamUrl = track.path,
                                stationName = track.metadata["stationName"].orEmpty(),
                                onArtistClick = { showArtistSheet = true },
                                onToggleFavorite = {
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

                            Spacer(Modifier.height(if (isCompactHeight) 12.dp else 16.dp))

                            PlaybackSeekBar(
                                showTimeLabels = true,
                                activeColor = dynamicAccent,
                                inactiveColor = fgInk.copy(alpha = 0.18f),
                                labelColor = mutedInk,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Spacer(Modifier.height(8.dp))

                            AudioSpecLine(
                                track = track,
                                metadata = metadata,
                                isPlaying = isPlaying,
                                onOpenPath = { showPath = true },
                                onAmbientDark = useDarkPlayerChrome
                            )

                            Spacer(Modifier.height(transportGap))

                            TransportRow(
                                isPlaying = isPlaying,
                                foregroundColor = fgInk,
                                playButtonColor = playBtnColor,
                                playIconColor = playIconInk,
                                onPrev = {
                                    scope.launch {
                                        try { PlayerController.playPrevious(deviceId, context) }
                                        catch (e: Exception) { logError("prev", e) }
                                    }
                                },
                                onToggle = {
                                    scope.launch {
                                        try { PlayerController.togglePlayPause(deviceId, context) }
                                        catch (e: Exception) { logError("toggle", e) }
                                    }
                                },
                                onNext = {
                                    scope.launch {
                                        try { PlayerController.playNext(deviceId, context) }
                                        catch (e: Exception) { logError("next", e) }
                                    }
                                },
                                compact = isCompactHeight
                            )

                            Spacer(Modifier.height(if (isCompactHeight) 10.dp else 14.dp))

                            SecondaryActionsRow(
                                isShuffle = isShuffle,
                                isDspActive = isDspActive,
                                repeatMode = repeatMode,
                                accentColor = dynamicAccent,
                                mutedColor = mutedInk,
                                onToggleShuffle = { PlayerController.toggleShuffle() },
                                onOpenDspPath = { showPath = true },
                                onOpenQueue = { showQueue = true },
                                onCycleRepeat = { PlayerController.cycleRepeatMode() }
                            )
                        }

                        Spacer(Modifier.weight(0.12f))
                    }
                }
            }
        }
    }

    if (showMetadata) {
        TrackFileInfoDialog(track = track, onDismiss = { showMetadata = false })
    }

    if (showPath) {
        SignalPathDialog(
            track = track,
            metadata = metadata,
            deviceId = deviceId,
            isPlaying = isPlaying,
            onDismiss = { showPath = false }
        )
    }

    if (showQueue) {
        QueueBottomSheet(
            deviceId = deviceId,
            onDismiss = { showQueue = false }
        )
    }

    if (showArtistSheet) {
        ArtistExplorerBottomSheet(
            track = track,
            deviceId = deviceId,
            onDismiss = { showArtistSheet = false },
            onSelectTrack = { chosenTrack, chosenQueue ->
                showArtistSheet = false
                scope.launch {
                    val devId = deviceId.ifBlank { GlobalUtils.getCurrentDeviceId() ?: "" }
                    try {
                        PlayerController.playFromList(chosenTrack, chosenQueue, devId, context)
                    } catch (e: Exception) {
                        logError("artist track play", e)
                    }
                }
            }
        )
    }

    if (showAddToPlaylist) {
        AddToPlaylistDialog(track = track, onDismiss = { showAddToPlaylist = false })
    }

    if (showDeleteConfirm) {
        DeleteTrackDialog(
            track = track,
            onDismiss = { showDeleteConfirm = false },
            onConfirm = { deleteFile ->
                showDeleteConfirm = false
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
private fun CoverCarouselPager(
    pagerState: PagerState,
    tracks: List<AudioFile>,
    activeIndex: Int,
    coverSide: Dp,
    horizontalEdgePadding: Dp,
    coverPlayScaleProvider: () -> Float,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coverShape = remember { RoundedCornerShape(18.dp) }

    HorizontalPager(
        state = pagerState,
        beyondViewportPageCount = 1,
        contentPadding = PaddingValues(horizontal = horizontalEdgePadding),
        pageSpacing = 14.dp,
        modifier = modifier
    ) { page ->
        val pageTrack = tracks[page]
        var pageCover by remember(pageTrack.path) {
            mutableStateOf(playerVisualsCache.get(pageTrack.path)?.coverImage)
        }

        LaunchedEffect(pageTrack.path) {
            if (pageCover == null) {
                val cached = playerVisualsCache.get(pageTrack.path)?.coverImage
                if (cached != null) {
                    pageCover = cached
                } else {
                    val img = withContext(Dispatchers.IO) {
                        ImageUtils.getCoverForPlayer(
                            context,
                            pageTrack.path,
                            pageTrack.metadata["coverPath"]
                        )?.asImageBitmap()
                    }
                    pageCover = img
                }
            }
        }

        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            CoverBlock(
                cover = pageCover,
                modifier = Modifier
                    .size(coverSide)
                    .graphicsLayer {
                        val pageOffset = pagerState.calculateCurrentOffsetForPage(page).absoluteValue.coerceIn(0f, 1f)
                        val depthScale = floatLerp(1.0f, 0.90f, pageOffset)
                        val playPauseScale = if (page == activeIndex) coverPlayScaleProvider() else 1f
                        val combinedScale = depthScale * playPauseScale
                        scaleX = combinedScale
                        scaleY = combinedScale
                        alpha = floatLerp(1.0f, 0.60f, pageOffset)
                    }
                    .shadow(
                        elevation = 12.dp,
                        shape = coverShape,
                        ambientColor = Color.Black.copy(alpha = 0.55f),
                        spotColor = Color.Black.copy(alpha = 0.65f)
                    )
                    .clip(coverShape)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TitleWithFavoriteBlock(
    title: String,
    artist: String,
    isFavorite: Boolean,
    foregroundColor: Color,
    mutedColor: Color,
    onArtistClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    isLiveRadio: Boolean = false,
    streamUrl: String = "",
    stationName: String = ""
) {
    val context = LocalContext.current
    val radioHistory by com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.history.collectAsState()
    val isRadioSaved = remember(isLiveRadio, radioHistory, stationName, artist, title) {
        if (!isLiveRadio) false
        else com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.isTrackSaved(
            historyList = radioHistory,
            stationName = stationName,
            artist = artist,
            title = title,
            fallbackRadioLabel = context.getString(R.string.streaming_internet_radio)
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = foregroundColor,
                maxLines = 1,
                modifier = Modifier
                    .fillMaxWidth()
                    .basicMarquee()
            )
            Spacer(Modifier.height(3.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = !isLiveRadio, onClick = onArtistClick)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = artist,
                    style = MaterialTheme.typography.bodyLarge,
                    color = mutedColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (!isLiveRadio) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = stringResource(R.string.player_open_artist),
                        tint = mutedColor.copy(alpha = 0.78f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        if (isLiveRadio) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PressableIconButton(
                    onClick = {
                        com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.copyTrackToClipboard(
                            context = context,
                            artist = artist,
                            title = title
                        )
                    },
                    modifier = Modifier.size(40.dp),
                    pressedScale = 0.90f,
                    containerColor = foregroundColor.copy(alpha = 0.07f)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = stringResource(R.string.radio_history_copy_action),
                        tint = foregroundColor.copy(alpha = 0.82f),
                        modifier = Modifier.size(18.dp)
                    )
                }
                PressableIconButton(
                    onClick = {
                        com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.toggleSavedForLiveTrack(
                            context = context,
                            streamUrl = streamUrl,
                            stationName = stationName,
                            artist = artist,
                            title = title
                        ) { saved ->
                            Toast.makeText(
                                context,
                                AppLanguageManager.getString(
                                    context,
                                    if (saved) R.string.radio_history_saved_toast
                                    else R.string.radio_history_unsaved_toast
                                ),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    modifier = Modifier.size(42.dp),
                    pressedScale = 0.90f,
                    containerColor = foregroundColor.copy(alpha = if (isRadioSaved) 0.12f else 0.07f)
                ) {
                    Icon(
                        imageVector = if (isRadioSaved) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = stringResource(R.string.player_favorite),
                        tint = if (isRadioSaved) Color(0xFFE06C75) else foregroundColor.copy(alpha = 0.82f),
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
        } else {
            PressableIconButton(
                onClick = onToggleFavorite,
                modifier = Modifier.size(42.dp),
                pressedScale = 0.90f,
                containerColor = foregroundColor.copy(alpha = if (isFavorite) 0.12f else 0.07f)
            ) {
                Icon(
                    imageVector = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = stringResource(R.string.player_favorite),
                    tint = if (isFavorite) Color(0xFFE06C75) else foregroundColor.copy(alpha = 0.82f),
                    modifier = Modifier.size(21.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistExplorerBottomSheet(
    track: AudioFile,
    deviceId: String,
    onDismiss: () -> Unit,
    onSelectTrack: (AudioFile, List<AudioFile>) -> Unit
) {
    val libraryTracks by PlayerController.libraryTracks.collectAsState()
    val unknownAlbum = stringResource(R.string.common_unknown_album)
    val unknownArtist = stringResource(R.string.common_unknown_artist)

    val artistGroups = remember(track, libraryTracks, unknownAlbum, unknownArtist) {
        val combined = (libraryTracks + track).distinctBy { it.path }
        val allGroups = LibraryGroupingUtils.buildArtistGroups(
            combined,
            unknownAlbum,
            unknownArtist
        )
        val parsedNames = LibraryGroupingUtils.parseArtists(track.metadata["artist"], unknownArtist)
        parsedNames.mapNotNull { targetName ->
            allGroups.firstOrNull { it.name.equals(targetName, ignoreCase = true) }
        }.ifEmpty {
            listOf(
                com.dxrkfuture.usbhuskplayer.Utils.ArtistGroup(
                    name = parsedNames.firstOrNull() ?: unknownArtist,
                    tracks = listOf(track),
                    albums = LibraryGroupingUtils.buildAlbumGroups(
                        listOf(track),
                        unknownAlbum,
                        unknownArtist
                    )
                )
            )
        }
    }

    var selectedArtistIndex by remember(track.path, artistGroups.size) { mutableIntStateOf(0) }
    val safeArtist = artistGroups.getOrElse(selectedArtistIndex) { artistGroups.first() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        scrimColor = Color.Black.copy(alpha = 0.28f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 300.dp, max = 560.dp)
        ) {
            if (artistGroups.size > 1) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(artistGroups) { idx, group ->
                        HuskPill(
                            selected = idx == selectedArtistIndex,
                            label = group.name,
                            onClick = { selectedArtistIndex = idx }
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                ArtistDetailContent(
                    artist = safeArtist,
                    currentTrackPath = track.path,
                    deviceId = deviceId,
                    bottomPadding = 24.dp,
                    onBack = null,
                    onPlayFromQueue = onSelectTrack
                )
            }
        }
    }
}

@Composable
private fun SecondaryActionsRow(
    isShuffle: Boolean,
    isDspActive: Boolean,
    repeatMode: RepeatMode,
    accentColor: Color,
    mutedColor: Color,
    onToggleShuffle: () -> Unit,
    onOpenDspPath: () -> Unit,
    onOpenQueue: () -> Unit,
    onCycleRepeat: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        PressableIconButton(
            onClick = onToggleShuffle,
            modifier = Modifier.size(48.dp),
            pressedScale = 0.92f
        ) {
            Icon(
                Icons.Default.Shuffle,
                contentDescription = stringResource(R.string.player_shuffle),
                tint = if (isShuffle) accentColor else mutedColor,
                modifier = Modifier.size(25.dp)
            )
        }

        PressableIconButton(
            onClick = onOpenDspPath,
            modifier = Modifier.size(48.dp),
            pressedScale = 0.92f
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Default.Tune,
                    contentDescription = stringResource(R.string.player_dsp_path),
                    tint = if (isDspActive) accentColor else mutedColor,
                    modifier = Modifier.size(25.dp)
                )
                if (isDspActive) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 3.dp, y = (-3).dp)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(accentColor)
                    )
                }
            }
        }

        PressableIconButton(
            onClick = onOpenQueue,
            modifier = Modifier.size(48.dp),
            pressedScale = 0.92f
        ) {
            Icon(
                Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = stringResource(R.string.player_queue),
                tint = mutedColor,
                modifier = Modifier.size(25.dp)
            )
        }

        PressableIconButton(
            onClick = onCycleRepeat,
            modifier = Modifier.size(48.dp),
            pressedScale = 0.92f
        ) {
            Icon(
                when (repeatMode) {
                    RepeatMode.ONE -> Icons.Default.RepeatOne
                    else -> Icons.Default.Repeat
                },
                contentDescription = stringResource(R.string.player_repeat),
                tint = if (repeatMode != RepeatMode.OFF) accentColor else mutedColor,
                modifier = Modifier.size(25.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueBottomSheet(
    deviceId: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val queue by PlayerController.trackList.collectAsState()
    val currentIdx by PlayerController.currentIndex.collectAsState()
    val autoPlaySimilar by PlayerController.isAutoPlaySimilar.collectAsState()
    val activeAccent = LocalDynamicAccent.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        scrimColor = Color.Black.copy(alpha = 0.28f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .padding(horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.QueueMusic,
                    null,
                    tint = activeAccent,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.player_queue_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "${queue.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { PlayerController.setAutoPlaySimilar(context, !autoPlaySimilar) }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = if (autoPlaySimilar) activeAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.auto_queue_similar_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Switch(
                    checked = autoPlaySimilar,
                    onCheckedChange = { PlayerController.setAutoPlaySimilar(context, it) }
                )
            }

            HairlineDivider()

            LazyColumn(
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                itemsIndexed(queue, key = { idx, t -> "${idx}_${t.path}" }) { idx, item ->
                    val isCurrent = idx == currentIdx
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                scope.launch {
                                    val devId = GlobalUtils.selectedDeviceId.value
                                        .ifBlank { deviceId.ifBlank { GlobalUtils.getCurrentDeviceId() ?: "" } }
                                    PlayerController.playAtIndex(idx, devId, context)
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isCurrent) {
                            Icon(
                                Icons.Default.GraphicEq,
                                null,
                                tint = activeAccent,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Text(
                                "${idx + 1}",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.width(22.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isCurrent) activeAccent
                                else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                displayArtist(item.metadata["artist"]),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!isCurrent) {
                            IconButton(
                                onClick = { PlayerController.removeFromQueue(idx) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    stringResource(R.string.player_remove_from_queue),
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (idx < queue.lastIndex) {
                        HairlineDivider(startIndent = 38.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverBlock(cover: ImageBitmap?, modifier: Modifier) {
    Box(
        modifier = modifier.background(Color(0xFF171920)),
        contentAlignment = Alignment.Center
    ) {
        if (cover != null) {
            Image(
                bitmap = cover,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Icon(
                Icons.Default.MusicNote,
                null,
                Modifier.size(72.dp),
                tint = HuskSoftWhite.copy(alpha = 0.22f)
            )
        }
    }
}

@Composable
private fun TransportRow(
    isPlaying: Boolean,
    foregroundColor: Color,
    playButtonColor: Color,
    playIconColor: Color,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    compact: Boolean = false
) {
    val sideBtnSize = if (compact) 50.dp else 58.dp
    val sideIconSize = if (compact) 32.dp else 36.dp
    val playBtnSize = if (compact) 64.dp else 76.dp
    val playIconSize = if (compact) 30.dp else 38.dp
    val playInteraction = remember { MutableInteractionSource() }

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        PressableIconButton(
            onClick = onPrev,
            enabled = PlayerController.hasPrev(),
            modifier = Modifier.size(sideBtnSize),
            pressedScale = 0.95f
        ) {
            Icon(
                Icons.Default.SkipPrevious,
                stringResource(R.string.player_previous),
                Modifier.size(sideIconSize),
                tint = if (PlayerController.hasPrev()) foregroundColor
                else foregroundColor.copy(alpha = 0.25f)
            )
        }

        Surface(
            shape = CircleShape,
            color = playButtonColor,
            contentColor = playIconColor,
            tonalElevation = 0.dp,
            shadowElevation = 4.dp,
            modifier = Modifier
                .size(playBtnSize)
                .pressScale(playInteraction, pressedScale = 0.95f)
                .clip(CircleShape)
                .clickable(
                    interactionSource = playInteraction,
                    indication = ripple(bounded = true, color = playIconColor),
                    onClick = onToggle
                )
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = stringResource(
                        if (isPlaying) R.string.player_pause else R.string.player_play
                    ),
                    modifier = Modifier.size(playIconSize),
                    tint = playIconColor
                )
            }
        }

        PressableIconButton(
            onClick = onNext,
            enabled = PlayerController.hasNext(),
            modifier = Modifier.size(sideBtnSize),
            pressedScale = 0.95f
        ) {
            Icon(
                Icons.Default.SkipNext,
                stringResource(R.string.player_next),
                Modifier.size(sideIconSize),
                tint = if (PlayerController.hasNext()) foregroundColor
                else foregroundColor.copy(alpha = 0.25f)
            )
        }
    }
}
