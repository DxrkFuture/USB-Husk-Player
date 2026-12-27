package com.dxrkfuture.usbhuskplayer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.SearchHistoryEntity
import com.dxrkfuture.usbhuskplayer.ui.components.pressScale
import com.dxrkfuture.usbhuskplayer.ui.theme.HiResAmberDark
import com.dxrkfuture.usbhuskplayer.ui.theme.HiResAmberLight
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalDynamicAccent
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalIsDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SearchScreen(
    deviceId: String = "",
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    val trackList by PlayerController.libraryTracks.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()

    var query by rememberSaveable { mutableStateOf("") }
    var isSearchExpanded by rememberSaveable { mutableStateOf(false) }
    var searchHistory by remember { mutableStateOf<List<SearchHistoryEntity>>(emptyList()) }
    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val historyListState = rememberLazyListState()
    val bottomPadding = LocalBottomContentPadding.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val isLandscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val compactLandscapeIme = isLandscape && isImeVisible
    val activeAccent = LocalDynamicAccent.current
    val searchSurfaceColor = lerp(MaterialTheme.colorScheme.surfaceContainer, activeAccent, 0.08f)
    val searchBorderColor = activeAccent.copy(alpha = 0.16f)

    // Collapse search bar when user hides the keyboard
    var wasImeVisible by remember { mutableStateOf(false) }
    LaunchedEffect(isImeVisible) {
        if (wasImeVisible && !isImeVisible && isSearchExpanded) {
            isSearchExpanded = false
            focusManager.clearFocus()
        }
        wasImeVisible = isImeVisible
    }

    // Collapse search bar when user scrolls results or recent history
    val isAnyScrolling by remember {
        derivedStateOf {
            listState.isScrollInProgress ||
                gridState.isScrollInProgress ||
                historyListState.isScrollInProgress
        }
    }
    LaunchedEffect(isAnyScrolling) {
        if (isAnyScrolling && isSearchExpanded) {
            isSearchExpanded = false
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

    BackHandler(enabled = isSearchExpanded || query.isNotEmpty()) {
        if (isSearchExpanded) {
            isSearchExpanded = false
            focusManager.clearFocus()
            keyboardController?.hide()
        } else {
            query = ""
        }
    }

    LaunchedEffect(Unit) {
        searchHistory = withContext(Dispatchers.IO) {
            db.searchHistoryDao().getRecent()
        }
    }

    val results by produceState(initialValue = emptyList<AudioFile>(), trackList, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            value = emptyList()
            return@produceState
        }
        kotlinx.coroutines.delay(150L)
        value = withContext(Dispatchers.Default) {
            trackList.filter { t ->
                t.name.lowercase().contains(q) ||
                    (t.metadata["artist"]?.lowercase()?.contains(q) == true) ||
                    (t.metadata["album"]?.lowercase()?.contains(q) == true)
            }
        }
    }

    fun selectTrackFromSearch(track: AudioFile) {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                db.searchHistoryDao().insert(SearchHistoryEntity(query = trimmed))
                searchHistory = db.searchHistoryDao().getRecent()
            }
        }
        onPlayFromQueue(track, results)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = 20.dp,
                    vertical = if (compactLandscapeIme) 4.dp else 10.dp
                )
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                ),
            contentAlignment = Alignment.CenterStart
        ) {
            AnimatedContent(
                targetState = isSearchExpanded,
                transitionSpec = {
                    (fadeIn(tween(180)) + expandHorizontally(
                        animationSpec = tween(220),
                        expandFrom = Alignment.Start
                    )) togetherWith (fadeOut(tween(140)) + shrinkHorizontally(
                        animationSpec = tween(180),
                        shrinkTowards = Alignment.Start
                    ))
                },
                label = "searchBarExpand"
            ) { expanded ->
                if (!expanded) {
                    val triggerInteraction = remember { MutableInteractionSource() }
                    Surface(
                        onClick = { isSearchExpanded = true },
                        interactionSource = triggerInteraction,
                        shape = CircleShape,
                        color = searchSurfaceColor,
                        border = BorderStroke(0.5.dp, searchBorderColor),
                        modifier = Modifier.pressScale(triggerInteraction, pressedScale = 0.96f)
                    ) {
                        Row(
                            modifier = Modifier.padding(
                                start = 14.dp,
                                end = if (query.isNotBlank()) 6.dp else 16.dp,
                                top = 9.dp,
                                bottom = 9.dp
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = stringResource(R.string.search_title),
                                tint = activeAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = query.ifBlank { stringResource(R.string.search_title) },
                                style = MaterialTheme.typography.labelLarge,
                                color = if (query.isNotBlank()) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 200.dp)
                            )
                            if (query.isNotBlank()) {
                                IconButton(
                                    onClick = { query = "" },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        stringResource(R.string.common_clear),
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                } else {
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = {
                            Text(
                                stringResource(R.string.search_placeholder),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                            )
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Search,
                                null,
                                tint = activeAccent
                            )
                        },
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    query = ""
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    isSearchExpanded = false
                                }
                            ) {
                                Icon(
                                    if (query.isNotEmpty()) Icons.Default.Clear else Icons.Default.Close,
                                    stringResource(
                                        if (query.isNotEmpty()) R.string.common_clear
                                        else R.string.common_close
                                    )
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                        shape = RoundedCornerShape(18.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                isSearchExpanded = false
                            }
                        ),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = searchSurfaceColor,
                            unfocusedContainerColor = searchSurfaceColor,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent
                        )
                    )
                }
            }
        }

        LaunchedEffect(isSearchExpanded) {
            if (isSearchExpanded) {
                kotlinx.coroutines.delay(60L)
                focusRequester.requestFocus()
            }
        }

        when {
            query.isBlank() -> {
                if (searchHistory.isEmpty() || compactLandscapeIme) {
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(bottom = if (compactLandscapeIme) 8.dp else bottomPadding),
                        contentAlignment = Alignment.Center
                    ) {
                        if (compactLandscapeIme && searchHistory.isNotEmpty()) {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(searchHistory, key = { it.query }) { entry ->
                                    AssistChip(
                                        onClick = {
                                            query = entry.query
                                            isSearchExpanded = true
                                        },
                                        label = { Text(entry.query) },
                                        leadingIcon = {
                                            Icon(Icons.Default.History, null, Modifier.size(16.dp))
                                        }
                                    )
                                }
                            }
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Default.Search,
                                    null,
                                    Modifier.size(44.dp),
                                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    stringResource(R.string.search_empty_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.search_recent_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            scope.launch(Dispatchers.IO) {
                                db.searchHistoryDao().clearAll()
                                searchHistory = emptyList()
                            }
                        }) {
                            Text(stringResource(R.string.common_clear))
                        }
                    }
                    LazyColumn(
                        state = historyListState,
                        contentPadding = PaddingValues(bottom = bottomPadding),
                        modifier = Modifier.weight(1f)
                    ) {
                        itemsIndexed(searchHistory, key = { _, it -> it.query }) { _, entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        query = entry.query
                                        isSearchExpanded = true
                                    }
                                    .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.History,
                                    null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(14.dp))
                                Text(
                                    entry.query,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            db.searchHistoryDao().delete(entry.query)
                                            searchHistory = db.searchHistoryDao().getRecent()
                                        }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Clear,
                                        stringResource(R.string.search_delete_history),
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            results.isEmpty() -> Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(bottom = if (compactLandscapeIme) 8.dp else bottomPadding),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    stringResource(R.string.search_no_results),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                )
            }

            compactLandscapeIme -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        stringResource(R.string.search_found_count, results.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(results, key = { it.path }) { track ->
                            CompactSearchCard(
                                track = track,
                                isActive = currentTrack?.path == track.path,
                                onClick = {
                                    keyboardController?.hide()
                                    selectTrackFromSearch(track)
                                }
                            )
                        }
                    }
                }
            }

            isLandscape -> {
                Text(
                    stringResource(R.string.common_tracks_count, results.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                )
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(bottom = bottomPadding),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(results, key = { it.path }) { track ->
                        LotusTrackRow(
                            track = track,
                            isActive = currentTrack?.path == track.path,
                            deviceId = deviceId,
                            onClick = { selectTrackFromSearch(track) }
                        )
                    }
                }
            }

            else -> {
                Text(
                    stringResource(R.string.common_tracks_count, results.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                )
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = bottomPadding)
                ) {
                    itemsIndexed(results, key = { _, t -> t.path }) { _, track ->
                        LotusTrackRow(
                            track = track,
                            isActive = currentTrack?.path == track.path,
                            deviceId = deviceId,
                            onClick = { selectTrackFromSearch(track) }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactSearchCard(
    track: AudioFile,
    isActive: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var cover by remember(track.path) { mutableStateOf<android.graphics.Bitmap?>(null) }

    LaunchedEffect(track.path) {
        cover = withContext(Dispatchers.IO) {
            ImageUtils.getCoverThumbnail(context, track.path, track.metadata["coverPath"])
        }
    }

    val sampleRate = track.metadata["sampleRate"]?.toIntOrNull() ?: 0
    val bitDepth = track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
    val qualityLabel = remember(sampleRate, bitDepth, track.extension) {
        formatTrackQualityMicroText(sampleRate, bitDepth, track.extension)
    }
    val isTrueHiRes = remember(sampleRate, bitDepth, track.extension) {
        isHiResTrack(sampleRate, bitDepth, track.extension)
    }
    val hiResColor = if (LocalIsDarkTheme.current) HiResAmberDark else HiResAmberLight
    val activeAccent = LocalDynamicAccent.current

    Row(
        modifier = Modifier
            .width(236.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(8.dp))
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
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isActive) activeAccent
                else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier.basicMarquee()
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    displayArtist(track.metadata["artist"]),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (qualityLabel != null) {
                    Text(
                        text = " · $qualityLabel",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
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
    }
}
