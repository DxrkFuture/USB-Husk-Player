package com.dxrkfuture.usbhuskplayer

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.ListeningStatsManager
import com.dxrkfuture.usbhuskplayer.Utils.MixKind
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.RecommendationEngine
import com.dxrkfuture.usbhuskplayer.Utils.RecommendationMix
import com.dxrkfuture.usbhuskplayer.Utils.ReplayGainUtils
import com.dxrkfuture.usbhuskplayer.ui.components.PressableIconButton
import com.dxrkfuture.usbhuskplayer.ui.components.pressScale
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalDynamicAccent
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalIsDarkTheme
import com.dxrkfuture.usbhuskplayer.ui.theme.contrastingInk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecommendationsScreen(
    deviceId: String = "",
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bottomPadding = LocalBottomContentPadding.current

    val libraryTracks by PlayerController.libraryTracks.collectAsState()
    val favPaths by PlayerController.favoritePaths.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val statsRevision by ListeningStatsManager.statsRevision.collectAsState()
    val autoPlaySimilar by PlayerController.isAutoPlaySimilar.collectAsState()

    var mixes by remember { mutableStateOf<List<RecommendationMix>>(emptyList()) }
    var openedMix by remember { mutableStateOf<RecommendationMix?>(null) }
    var pendingAnalysisCount by remember { mutableIntStateOf(0) }
    var isAnalyzing by remember { mutableStateOf(false) }
    var analyzeProgress by remember { mutableStateOf(0 to 0) }
    var analysisRevision by remember { mutableIntStateOf(0) }

    LaunchedEffect(libraryTracks, favPaths, currentTrack?.path, statsRevision, analysisRevision) {
        val missing = withContext(Dispatchers.IO) {
            val paths = AppDatabase.getDatabase(context.applicationContext)
                .audioMetadataDao()
                .getPathsMissingReplayGain()
            ReplayGainUtils.filterPendingAnalysisPaths(paths, null).size
        }
        pendingAnalysisCount = missing
        mixes = RecommendationEngine.loadMixes(
            context = context,
            tracks = libraryTracks,
            favoritePaths = favPaths,
            currentTrack = currentTrack
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
    ) {
        Spacer(Modifier.height(8.dp))

        when {
            libraryTracks.isEmpty() -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(bottom = bottomPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            null,
                            Modifier.size(44.dp),
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.rec_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f)
                        )
                        Text(
                            stringResource(R.string.rec_empty_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }

            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 152.dp),
                    contentPadding = PaddingValues(
                        start = 18.dp,
                        end = 18.dp,
                        top = 4.dp,
                        bottom = bottomPadding
                    ),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "auto_queue_toggle") {
                        val accent = LocalDynamicAccent.current
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = lerp(MaterialTheme.colorScheme.surfaceContainer, accent, 0.06f),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { PlayerController.setAutoPlaySimilar(context, !autoPlaySimilar) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = if (autoPlaySimilar) accent else MaterialTheme.colorScheme.onSurfaceVariant,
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
                                    onCheckedChange = { PlayerController.setAutoPlaySimilar(context, it) },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = contrastingInk(accent),
                                        checkedTrackColor = accent
                                    )
                                )
                            }
                        }
                    }

                    if (pendingAnalysisCount > 0 || isAnalyzing) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "acoustic_analysis_bar") {
                            val accent = LocalDynamicAccent.current
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = lerp(MaterialTheme.colorScheme.surfaceContainer, accent, 0.10f),
                                border = BorderStroke(0.5.dp, accent.copy(alpha = 0.22f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (isAnalyzing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = accent
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.AutoAwesome,
                                            contentDescription = null,
                                            tint = accent,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = if (isAnalyzing) {
                                            val (cur, tot) = analyzeProgress
                                            if (tot > 0) stringResource(R.string.rec_analyzing_progress, cur, tot)
                                            else stringResource(R.string.rec_analyzing)
                                        } else {
                                            stringResource(R.string.rec_pending_analysis, pendingAnalysisCount)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (!isAnalyzing) {
                                        TextButton(
                                            onClick = {
                                                isAnalyzing = true
                                                analyzeProgress = 0 to pendingAnalysisCount
                                                scope.launch {
                                                    try {
                                                        GlobalUtils.analyzePendingReplayGain(
                                                            onProgress = { cur, tot ->
                                                                analyzeProgress = cur to tot
                                                            }
                                                        )
                                                    } finally {
                                                        isAnalyzing = false
                                                        analysisRevision++
                                                    }
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            Icon(Icons.Default.Refresh, null, Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.rec_analyze_action))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (mixes.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "rec_empty_mixes") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    stringResource(R.string.rec_no_mixes_yet),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        items(mixes, key = { it.id }) { mix ->
                            MixSquareCard(
                                mix = mix,
                                onOpen = { openedMix = mix },
                                onPlay = {
                                    if (mix.tracks.isNotEmpty()) {
                                        onPlayFromQueue(mix.tracks.first(), mix.tracks)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    openedMix?.let { mix ->
        val sheetBg = lerp(MaterialTheme.colorScheme.surfaceContainerLow, Color(mix.accentHex), 0.10f)
        ModalBottomSheet(
            onDismissRequest = { openedMix = null },
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            containerColor = sheetBg,
            scrimColor = Color.Black.copy(alpha = 0.28f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 260.dp, max = 560.dp)
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = mixTitle(mix),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.common_tracks_count, mix.tracks.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (mix.tracks.isNotEmpty()) {
                        val btnBg = Color(mix.accentHex)
                        Button(
                            onClick = {
                                openedMix = null
                                onPlayFromQueue(mix.tracks.first(), mix.tracks)
                            },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = btnBg,
                                contentColor = contrastingInk(btnBg)
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.library_play_all))
                        }
                    }
                }
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    itemsIndexed(mix.tracks, key = { _, t -> t.path }) { _, track ->
                        LotusTrackRow(
                            track = track,
                            isActive = currentTrack?.path == track.path,
                            deviceId = deviceId,
                            onClick = {
                                openedMix = null
                                onPlayFromQueue(track, mix.tracks)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun mixTitle(mix: RecommendationMix): String = when (mix.kind) {
    MixKind.RECENTLY_PLAYED -> stringResource(R.string.rec_mix_recently_played)
    MixKind.MOST_PLAYED -> stringResource(R.string.rec_mix_most_played)
    MixKind.SIMILAR_NOW -> stringResource(R.string.rec_mix_similar_now)
    MixKind.ENERGETIC -> stringResource(R.string.rec_mix_energetic)
    MixKind.PHONK_BASS -> stringResource(R.string.rec_mix_phonk)
    MixKind.CHILL -> stringResource(R.string.rec_mix_chill)
    MixKind.NIGHT_VIBE -> stringResource(R.string.rec_mix_night)
    MixKind.HIRES_DYNAMIC -> stringResource(R.string.rec_mix_hires)
    MixKind.REDISCOVER -> stringResource(R.string.rec_mix_rediscover)
    MixKind.GENRE -> mix.customLabel ?: stringResource(R.string.rec_mix_genre_fallback)
}

@Composable
private fun MixSquareCard(
    mix: RecommendationMix,
    onOpen: () -> Unit,
    onPlay: () -> Unit
) {
    val context = LocalContext.current
    val isDark = LocalIsDarkTheme.current
    val mixColor = Color(mix.accentHex)
    val leadTrack = mix.tracks.firstOrNull()
    var cover by remember(leadTrack?.path) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(leadTrack?.path) {
        cover = if (leadTrack != null) {
            withContext(Dispatchers.IO) {
                ImageUtils.getCoverThumbnail(context, leadTrack.path, leadTrack.metadata["coverPath"])
            }
        } else null
    }

    val interactionSource = remember { MutableInteractionSource() }
    val cardBg = if (isDark) {
        lerp(MaterialTheme.colorScheme.surfaceContainerLow, mixColor, 0.22f)
    } else {
        lerp(MaterialTheme.colorScheme.surfaceContainerLow, mixColor, 0.16f)
    }
    val overlayEnd = if (isDark) {
        lerp(Color(0xFF0C0E14), mixColor, 0.22f)
    } else {
        lerp(MaterialTheme.colorScheme.surfaceContainerHigh, mixColor, 0.20f)
    }
    val titleColor = if (isDark) Color(0xFFF3F4F8) else MaterialTheme.colorScheme.onSurface
    val subtitleColor = titleColor.copy(alpha = 0.72f)

    Surface(
        onClick = onOpen,
        interactionSource = interactionSource,
        shape = RoundedCornerShape(18.dp),
        color = cardBg,
        border = BorderStroke(0.5.dp, mixColor.copy(alpha = if (isDark) 0.28f else 0.22f)),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .pressScale(interactionSource, pressedScale = 0.96f)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val bmp = cover
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = 0.dp)
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to mixColor.copy(alpha = if (bmp != null) 0.24f else 0.16f),
                                0.45f to overlayEnd.copy(alpha = if (bmp != null) 0.62f else 0.35f),
                                1.0f to overlayEnd.copy(alpha = if (bmp != null) 0.92f else 0.85f)
                            )
                        )
                    )
            )

            PressableIconButton(
                onClick = onPlay,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .size(36.dp),
                pressedScale = 0.90f,
                containerColor = mixColor.copy(alpha = 0.90f),
                contentColor = contrastingInk(mixColor)
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = stringResource(R.string.library_play_all),
                    modifier = Modifier.size(20.dp)
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 13.dp)
            ) {
                Text(
                    text = mixTitle(mix),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 19.sp
                    ),
                    fontWeight = FontWeight.Bold,
                    color = titleColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = stringResource(R.string.common_tracks_count, mix.tracks.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = subtitleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
