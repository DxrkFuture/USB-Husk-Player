package com.dxrkfuture.usbhuskplayer

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.dxrkfuture.usbhuskplayer.Utils.*
import com.dxrkfuture.usbhuskplayer.ui.components.HairlineDivider
import com.dxrkfuture.usbhuskplayer.ui.components.HuskPill
import com.dxrkfuture.usbhuskplayer.ui.components.HuskSectionLabel
import com.dxrkfuture.usbhuskplayer.ui.components.HuskTextTab
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalDynamicAccent
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalBitPerfectGreen
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalDspBlue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProcessingScreen(
    onNavigateAutoEq: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val bottomPadding = LocalBottomContentPadding.current

    val activeRoute by DspChainManager.activeRoute.collectAsState()
    val selectedRoute by DspChainManager.selectedRoute.collectAsState()
    val chainState by DspChainManager.chainState.collectAsState()
    val presets by DspChainManager.presets.collectAsState()

    var eqProfiles by remember { mutableStateOf<List<EqProfileEntity>>(emptyList()) }
    var expandedNodeId by remember { mutableStateOf<Long?>(null) }
    var showAddSheet by remember { mutableStateOf(false) }
    var showPresetsSheet by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }

    // Drag-and-drop state for smooth module reordering
    var draggingNodeId by remember { mutableStateOf<Long?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val itemHeights = remember { mutableStateMapOf<Long, Int>() }
    val currentNodesState by rememberUpdatedState(chainState.nodes)

    // Обновляем список EQ-профилей и переприменяем цепочку при входе/возврате с AutoEqScreen
    LaunchedEffect(Unit) {
        DspChainManager.initialize(context)
        eqProfiles = withContext(Dispatchers.IO) {
            AppDatabase.getDatabase(context).eqProfileDao().getAll()
        }
        DspChainManager.reapplyActiveRoute(context)
    }

    val isBitPerfect = !chainState.masterEnabled || chainState.nodes.none { it.enabled }
    val dynamicAccent = LocalDynamicAccent.current
    val routeTabsState = rememberLazyListState()

    LaunchedEffect(selectedRoute) {
        val idx = AudioRouteType.entries.indexOf(selectedRoute)
        if (idx >= 0) routeTabsState.animateScrollToItem(idx)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = maxOf(bottomPadding, 96.dp))
        ) {
            // ── 1. Профили устройств ─────────────────────────────────────────
            item {
                LazyRow(
                    state = routeTabsState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(AudioRouteType.entries) { route ->
                        val isSelected = route == selectedRoute
                        val isLive = route == activeRoute
                        HuskTextTab(
                            selected = isSelected,
                            label = stringResource(route.labelRes),
                            onClick = {
                                scope.launch {
                                    expandedNodeId = null
                                    DspChainManager.selectRouteForEditing(context, route)
                                }
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = when (route) {
                                        AudioRouteType.USB_DAC -> Icons.Default.Usb
                                        AudioRouteType.SPEAKER -> Icons.Default.Speaker
                                        AudioRouteType.BLUETOOTH -> Icons.Default.Bluetooth
                                        AudioRouteType.WIRED -> Icons.Default.Headphones
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            trailingIcon = if (isLive) {
                                {
                                    Box(
                                        Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(SignalBitPerfectGreen)
                                    )
                                }
                            } else null
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            // ── 2. Статус + Мастер-тумблер + AutoEQ ───────────────────────────
            item {
                val statusDot = if (isBitPerfect) SignalBitPerfectGreen else dynamicAccent
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        0.5.dp,
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(statusDot)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = stringResource(
                                            if (isBitPerfect) R.string.processing_status_bit_perfect
                                            else R.string.processing_status_dsp_active
                                        ),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    if (selectedRoute == activeRoute) {
                                        Spacer(Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(SignalBitPerfectGreen.copy(alpha = 0.14f))
                                                .padding(horizontal = 7.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                stringResource(R.string.processing_badge_active),
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                color = SignalBitPerfectGreen
                                            )
                                        }
                                    }
                                }
                                val routeLabel = stringResource(selectedRoute.labelRes)
                                Text(
                                    text = if (isBitPerfect) {
                                        stringResource(R.string.processing_status_sub_bypass, routeLabel)
                                    } else {
                                        stringResource(
                                            R.string.processing_status_sub_modules,
                                            routeLabel,
                                            chainState.nodes.count { it.enabled },
                                            chainState.nodes.size
                                        )
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                            }
                            Switch(
                                checked = chainState.masterEnabled,
                                onCheckedChange = { enabled ->
                                    scope.launch { DspChainManager.setMasterEnabled(context, enabled) }
                                }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                onClick = onNavigateAutoEq,
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.Headphones, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        stringResource(R.string.processing_autoeq_db),
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (chainState.nodes.isNotEmpty()) {
                                Surface(
                                    onClick = {
                                        scope.launch {
                                            DspChainManager.updateCurrentChain(context) {
                                                it.copy(activePresetId = -1L, nodes = emptyList())
                                            }
                                            Toast.makeText(
                                                context,
                                                AppLanguageManager.getString(
                                                    context,
                                                    R.string.processing_chain_cleared_toast
                                                ),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color.Transparent,
                                    border = BorderStroke(
                                        0.5.dp,
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.CleaningServices, null, Modifier.size(15.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            stringResource(R.string.common_clear),
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }

            // ── 3. Пресеты ────────────────────────────────────────────────────
            item {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        HuskSectionLabel(stringResource(R.string.processing_presets), Modifier.weight(1f))
                        TextButton(
                            onClick = { showSavePresetDialog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Icon(Icons.Default.Save, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                stringResource(R.string.common_save),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        TextButton(
                            onClick = { showPresetsSheet = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text(
                                stringResource(R.string.processing_presets_all, presets.size),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }

                    val orderedPresets = remember(presets, selectedRoute) {
                        presets.sortedWith(
                            compareByDescending<DspChainPresetEntity> { it.targetRouteKey == selectedRoute.key }
                                .thenByDescending { it.targetRouteKey.isEmpty() }
                                .thenByDescending { it.updatedAt }
                        )
                    }

                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(orderedPresets, key = { it.id }) { preset ->
                            val isApplied = chainState.activePresetId == preset.id
                            val displayName = DspChainManager.localizedPresetName(context, preset)
                            HuskPill(
                                selected = isApplied,
                                label = displayName,
                                onClick = {
                                    scope.launch {
                                        DspChainManager.applyPresetToSelectedRoute(context, preset)
                                        Toast.makeText(
                                            context,
                                            AppLanguageManager.getString(
                                                context,
                                                R.string.processing_preset_loaded_toast,
                                                displayName
                                            ),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }

            // ── 4. Маршрут сигнала: Вход -> Модули -> Выход ───────────────────
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HuskSectionLabel(stringResource(R.string.processing_signal_route), Modifier.weight(1f))
                    Surface(
                        onClick = { showAddSheet = true },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Default.Add, null, modifier = Modifier.size(15.dp))
                            Text(
                                stringResource(R.string.processing_add_module_chip),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                SignalEndpointNode(
                    icon = Icons.Default.AudioFile,
                    label = stringResource(R.string.processing_input_label),
                    detail = stringResource(R.string.processing_input_detail),
                    dotColor = SignalBitPerfectGreen,
                    showTopLine = false,
                    showBottomLine = true
                )
            }

            if (chainState.nodes.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        SignalRailConnector(height = 10.dp)
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(
                                0.5.dp,
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 22.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Default.GraphicEq,
                                    null,
                                    Modifier.size(32.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                )
                                Text(
                                    stringResource(R.string.processing_empty_chain_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    stringResource(R.string.processing_empty_chain_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                )
                            }
                        }
                        SignalRailConnector(height = 10.dp)
                    }
                }
            } else {
                itemsIndexed(chainState.nodes, key = { _, n -> n.id }) { index, node ->
                    val isDragging = draggingNodeId == node.id
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .animateItem()
                            .zIndex(if (isDragging) 4f else 0f)
                            .graphicsLayer {
                                translationY = if (isDragging) dragOffsetY else 0f
                                scaleX = if (isDragging) 1.015f else 1f
                                scaleY = if (isDragging) 1.015f else 1f
                            }
                            .onSizeChanged { itemHeights[node.id] = it.height }
                    ) {
                        SignalRailConnector(height = if (index == 0) 6.dp else 4.dp)

                        DspNodeCard(
                            node = node,
                            masterEnabled = chainState.masterEnabled,
                            isDragging = isDragging,
                            expanded = expandedNodeId == node.id,
                            eqProfiles = eqProfiles,
                            onToggleExpand = {
                                expandedNodeId = if (expandedNodeId == node.id) null else node.id
                            },
                            onOpenAutoEq = onNavigateAutoEq,
                            onUpdateLive = { updated ->
                                scope.launch {
                                    DspChainManager.updateNode(context, updated, persistToDb = false)
                                }
                            },
                            onCommitChange = {
                                scope.launch { DspChainManager.persistCurrentChain(context) }
                            },
                            onUpdateImmediate = { updated ->
                                scope.launch {
                                    DspChainManager.updateNode(context, updated, persistToDb = true)
                                }
                            },
                            onDelete = {
                                scope.launch { DspChainManager.removeNode(context, node.id) }
                            },
                            dragHandleModifier = Modifier.pointerInput(node.id) {
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        draggingNodeId = node.id
                                        dragOffsetY = 0f
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDragEnd = {
                                        draggingNodeId = null
                                        dragOffsetY = 0f
                                    },
                                    onDragCancel = {
                                        draggingNodeId = null
                                        dragOffsetY = 0f
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        dragOffsetY += dragAmount
                                        val nodes = currentNodesState
                                        val curIdx = nodes.indexOfFirst { it.id == node.id }
                                        if (curIdx >= 0) {
                                            if (dragOffsetY > 0f && curIdx < nodes.lastIndex) {
                                                val nextId = nodes[curIdx + 1].id
                                                val nextH = (itemHeights[nextId] ?: 140).toFloat()
                                                if (dragOffsetY > nextH * 0.55f) {
                                                    dragOffsetY -= nextH
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    scope.launch {
                                                        DspChainManager.moveNode(context, curIdx, +1)
                                                    }
                                                }
                                            } else if (dragOffsetY < 0f && curIdx > 0) {
                                                val prevId = nodes[curIdx - 1].id
                                                val prevH = (itemHeights[prevId] ?: 140).toFloat()
                                                if (dragOffsetY < -prevH * 0.55f) {
                                                    dragOffsetY += prevH
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    scope.launch {
                                                        DspChainManager.moveNode(context, curIdx, -1)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                        )

                        SignalRailConnector(height = if (index == chainState.nodes.lastIndex) 6.dp else 4.dp)
                    }
                }
            }

            item {
                SignalEndpointNode(
                    icon = when (selectedRoute) {
                        AudioRouteType.USB_DAC -> Icons.Default.Usb
                        AudioRouteType.SPEAKER -> Icons.Default.Speaker
                        AudioRouteType.BLUETOOTH -> Icons.Default.Bluetooth
                        AudioRouteType.WIRED -> Icons.Default.Headphones
                    },
                    label = stringResource(
                        R.string.processing_output_label,
                        stringResource(selectedRoute.labelRes)
                    ),
                    detail = stringResource(
                        if (isBitPerfect) R.string.processing_output_detail_bypass
                        else R.string.processing_output_detail_dsp
                    ),
                    dotColor = if (isBitPerfect) SignalBitPerfectGreen else dynamicAccent,
                    showTopLine = true,
                    showBottomLine = false
                )

                Spacer(Modifier.height(16.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        onClick = { showAddSheet = true },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                stringResource(R.string.processing_add_module_button),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }

    // ── BottomSheet: Каталог эффектов ────────────────────────────────────────
    if (showAddSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAddSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            EffectCatalogSheet(
                onSelectType = { type ->
                    showAddSheet = false
                    scope.launch {
                        DspChainManager.addNode(context, type)
                        expandedNodeId = DspChainManager.chainState.value.nodes.lastOrNull()?.id
                    }
                }
            )
        }
    }

    // ── BottomSheet: Менеджер пресетов ───────────────────────────────────────
    if (showPresetsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPresetsSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            PresetsManagerSheet(
                presets = presets,
                activePresetId = chainState.activePresetId,
                onApply = { preset ->
                    showPresetsSheet = false
                    scope.launch {
                        DspChainManager.applyPresetToSelectedRoute(context, preset)
                        val name = DspChainManager.localizedPresetName(context, preset)
                        Toast.makeText(
                            context,
                            AppLanguageManager.getString(
                                context,
                                R.string.processing_preset_loaded_toast,
                                name
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onCreateNew = {
                    showPresetsSheet = false
                    showSavePresetDialog = true
                },
                onOverwriteWithCurrent = { preset ->
                    scope.launch {
                        DspChainManager.updatePreset(context, preset, overwriteWithCurrentChain = true)
                        val name = DspChainManager.localizedPresetName(context, preset)
                        Toast.makeText(
                            context,
                            AppLanguageManager.getString(
                                context,
                                R.string.processing_preset_saved_to_toast,
                                name
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onEditMeta = { updated ->
                    scope.launch {
                        DspChainManager.updatePreset(context, updated, overwriteWithCurrentChain = false)
                        Toast.makeText(
                            context,
                            AppLanguageManager.getString(context, R.string.processing_preset_updated_toast),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onDelete = { preset ->
                    scope.launch {
                        val name = DspChainManager.localizedPresetName(context, preset)
                        DspChainManager.deletePreset(context, preset.id)
                        Toast.makeText(
                            context,
                            AppLanguageManager.getString(
                                context,
                                R.string.processing_preset_deleted_toast,
                                name
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onRestoreDefaults = {
                    scope.launch {
                        DspChainManager.restoreDefaultPresets(context)
                        Toast.makeText(
                            context,
                            AppLanguageManager.getString(context, R.string.processing_defaults_restored_toast),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        }
    }

    // ── Диалог создания нового пресета ───────────────────────────────────────
    if (showSavePresetDialog) {
        SavePresetDialog(
            defaultRoute = selectedRoute,
            onDismiss = { showSavePresetDialog = false },
            onSave = { name, desc, bindToRoute ->
                showSavePresetDialog = false
                scope.launch {
                    DspChainManager.saveCurrentAsNewPreset(context, name, desc, bindToRoute)
                    Toast.makeText(
                        context,
                        AppLanguageManager.getString(
                            context,
                            R.string.processing_preset_created_toast,
                            name
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }
}

@Composable
private fun SignalRailConnector(height: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(1.5.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))
        )
    }
}

@Composable
private fun SignalEndpointNode(
    icon: ImageVector,
    label: String,
    detail: String,
    dotColor: Color,
    showTopLine: Boolean,
    showBottomLine: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (showTopLine) {
            SignalRailConnector(height = 6.dp)
        }
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Icon(
                icon,
                null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
            )
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                "· $detail",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
            )
        }
        if (showBottomLine) {
            SignalRailConnector(height = 6.dp)
        }
    }
}

// ─── Строгий монохромный блок одного модуля в цепочке ────────────────────────

@Composable
private fun DspNodeCard(
    node: DspNodeDto,
    masterEnabled: Boolean,
    isDragging: Boolean,
    expanded: Boolean,
    eqProfiles: List<EqProfileEntity>,
    onToggleExpand: () -> Unit,
    onOpenAutoEq: () -> Unit,
    onUpdateLive: (DspNodeDto) -> Unit,
    onCommitChange: () -> Unit,
    onUpdateImmediate: (DspNodeDto) -> Unit,
    onDelete: () -> Unit,
    dragHandleModifier: Modifier = Modifier
) {
    val active = masterEnabled && node.enabled
    val containerColor = when {
        isDragging -> MaterialTheme.colorScheme.surfaceContainerHigh
        node.enabled -> MaterialTheme.colorScheme.surfaceContainerLow
        else -> MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.45f)
    }
    val borderColor = if (isDragging) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = if (node.enabled) 0.10f else 0.05f)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = BorderStroke(0.5.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = if (isDragging) 8.dp else 0.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(start = 6.dp, end = 6.dp, top = 11.dp, bottom = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = dragHandleModifier
                        .size(width = 32.dp, height = 36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.DragHandle,
                        contentDescription = stringResource(R.string.processing_drag_handle),
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                            alpha = if (isDragging) 0.9f else 0.45f
                        )
                    )
                }

                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (active) LocalDynamicAccent.current
                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                                )
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            nodeTitle(node.type),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (node.enabled) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        nodeSummary(node),
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                            alpha = if (node.enabled) 0.76f else 0.42f
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 14.dp, top = 2.dp)
                    )
                }

                Switch(
                    checked = node.enabled,
                    onCheckedChange = { onUpdateImmediate(node.copy(enabled = it)) },
                    modifier = Modifier.padding(horizontal = 4.dp)
                )

                IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                    Icon(
                        Icons.Default.Close,
                        stringResource(R.string.common_delete),
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HairlineDivider()
                    when (node.type) {
                        DspNodeTypeId.PREAMP -> {
                            RackSlider(
                                title = stringResource(R.string.processing_preamp_gain),
                                valueText = stringResource(R.string.processing_db_signed, node.p0),
                                value = node.p0,
                                range = -18f..18f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.PARAMETRIC_EQ -> {
                            EqProfilePicker(
                                profiles = eqProfiles,
                                selectedId = node.eqProfileId,
                                onSelect = { prof ->
                                    onUpdateImmediate(node.copy(eqProfileId = prof.id, label = prof.name))
                                },
                                onOpenAutoEq = onOpenAutoEq
                            )
                        }
                        DspNodeTypeId.SUBSONIC_HPF -> {
                            RackSlider(
                                title = stringResource(R.string.processing_hpf_cutoff),
                                valueText = stringResource(R.string.processing_hz_int, node.p0.roundToInt()),
                                value = node.p0,
                                range = 40f..200f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    stringResource(R.string.processing_hpf_slope),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                HuskPill(
                                    selected = node.p1 < 0.5f,
                                    label = stringResource(R.string.processing_slope_12),
                                    onClick = { onUpdateImmediate(node.copy(p1 = 0f)) }
                                )
                                HuskPill(
                                    selected = node.p1 >= 0.5f,
                                    label = stringResource(R.string.processing_slope_24),
                                    onClick = { onUpdateImmediate(node.copy(p1 = 1f)) }
                                )
                            }
                        }
                        DspNodeTypeId.HARMONIC_BASS -> {
                            RackSlider(
                                title = stringResource(R.string.processing_bass_depth),
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = stringResource(R.string.processing_bass_freq),
                                valueText = stringResource(R.string.processing_hz_int, node.p1.roundToInt()),
                                value = node.p1.coerceIn(65f, 170f),
                                range = 65f..170f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = stringResource(R.string.processing_bass_saturation),
                                valueText = "${(node.p2 * 100).roundToInt()}%",
                                value = node.p2,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p2 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.SPEAKER_CLARITY -> {
                            RackSlider(
                                title = stringResource(R.string.processing_clarity_boxiness),
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = stringResource(R.string.processing_clarity_air),
                                valueText = "${(node.p1 * 100).roundToInt()}%",
                                value = node.p1,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.STEREO_STAGE -> {
                            RackSlider(
                                title = stringResource(R.string.processing_stereo_width),
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..2f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = stringResource(R.string.processing_stereo_mono_below),
                                valueText = if (node.p1 < 20f) stringResource(R.string.processing_off)
                                else stringResource(R.string.processing_hz_int, node.p1.roundToInt()),
                                value = node.p1,
                                range = 0f..400f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                            val balPct = (node.p2 * 100).roundToInt()
                            RackSlider(
                                title = stringResource(R.string.processing_stereo_balance),
                                valueText = when {
                                    balPct == 0 -> stringResource(R.string.processing_balance_center)
                                    balPct > 0 -> "R +$balPct%"
                                    else -> "L +${-balPct}%"
                                },
                                value = node.p2,
                                range = -1f..1f,
                                onChange = { b ->
                                    val snapped = if (kotlin.math.abs(b) < 0.04f) 0f else b
                                    onUpdateLive(node.copy(p2 = snapped))
                                },
                                onFinish = onCommitChange
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    stringResource(R.string.processing_stereo_full_mono),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Switch(
                                    checked = node.p3 >= 0.5f,
                                    onCheckedChange = { onUpdateImmediate(node.copy(p3 = if (it) 1f else 0f)) }
                                )
                            }
                        }
                        DspNodeTypeId.CROSSFEED -> {
                            RackSlider(
                                title = stringResource(R.string.processing_crossfeed_intensity),
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.REVERB -> {
                            RackSlider(
                                title = stringResource(R.string.processing_reverb_room),
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = stringResource(R.string.processing_reverb_damping),
                                valueText = "${(node.p1 * 100).roundToInt()}%",
                                value = node.p1,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = stringResource(R.string.processing_reverb_wet),
                                valueText = "${(node.p2 * 100).roundToInt()}%",
                                value = node.p2,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p2 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.TUBE_WARMTH -> {
                            RackSlider(
                                title = stringResource(R.string.processing_tube_drive),
                                valueText = "${(node.p0 * 100).roundToInt()}%",
                                value = node.p0,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = stringResource(R.string.processing_tube_mix),
                                valueText = "${(node.p1 * 100).roundToInt()}%",
                                value = node.p1,
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.LIMITER -> {
                            RackSlider(
                                title = stringResource(R.string.processing_limiter_threshold),
                                valueText = stringResource(R.string.processing_db_plain, node.p0),
                                value = node.p0,
                                range = -18f..0f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = stringResource(R.string.processing_limiter_release),
                                valueText = stringResource(
                                    R.string.processing_ms_int,
                                    node.p1.coerceIn(10f, 500f).roundToInt()
                                ),
                                value = node.p1.coerceIn(10f, 500f),
                                range = 10f..500f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    stringResource(R.string.processing_limiter_soft_knee),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Switch(
                                    checked = node.p2 >= 0.5f,
                                    onCheckedChange = { onUpdateImmediate(node.copy(p2 = if (it) 1f else 0f)) }
                                )
                            }
                        }
                        DspNodeTypeId.LOUDNESS_NORM -> {
                            RackSlider(
                                title = stringResource(R.string.processing_norm_target),
                                valueText = stringResource(R.string.processing_db_plain, node.p0.coerceIn(-24f, -6f)),
                                value = node.p0.coerceIn(-24f, -6f),
                                range = -24f..-6f,
                                onChange = { onUpdateLive(node.copy(p0 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = stringResource(R.string.processing_norm_max_boost),
                                valueText = stringResource(R.string.processing_db_signed, node.p1.coerceIn(0f, 18f)),
                                value = node.p1.coerceIn(0f, 18f),
                                range = 0f..18f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                            RackSlider(
                                title = stringResource(R.string.processing_norm_speed),
                                valueText = "${(node.p2.coerceIn(0f, 1f) * 100).roundToInt()}%",
                                value = node.p2.coerceIn(0f, 1f),
                                range = 0f..1f,
                                onChange = { onUpdateLive(node.copy(p2 = it)) },
                                onFinish = onCommitChange
                            )
                        }
                        DspNodeTypeId.REPLAYGAIN -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    stringResource(R.string.processing_rg_mode),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                HuskPill(
                                    selected = node.p0 < 0.5f,
                                    label = stringResource(R.string.processing_rg_track),
                                    onClick = { onUpdateImmediate(node.copy(p0 = 0f)) }
                                )
                                HuskPill(
                                    selected = node.p0 >= 0.5f,
                                    label = stringResource(R.string.processing_rg_album),
                                    onClick = { onUpdateImmediate(node.copy(p0 = 1f)) }
                                )
                            }
                            RackSlider(
                                title = stringResource(R.string.processing_preamp_gain),
                                valueText = stringResource(
                                    R.string.processing_db_signed,
                                    node.p1.coerceIn(-15f, 15f)
                                ),
                                value = node.p1.coerceIn(-15f, 15f),
                                range = -15f..15f,
                                onChange = { onUpdateLive(node.copy(p1 = it)) },
                                onFinish = onCommitChange
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    stringResource(R.string.processing_rg_prevent_clipping),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Switch(
                                    checked = node.p2 >= 0.5f,
                                    onCheckedChange = { onUpdateImmediate(node.copy(p2 = if (it) 1f else 0f)) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RackSlider(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    onFinish: () -> Unit
) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                valueText,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            onValueChangeFinished = onFinish,
            valueRange = range
        )
    }
}

@Composable
private fun EqProfilePicker(
    profiles: List<EqProfileEntity>,
    selectedId: Long,
    onSelect: (EqProfileEntity) -> Unit,
    onOpenAutoEq: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (profiles.isEmpty()) {
            Text(
                stringResource(R.string.processing_eq_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                stringResource(R.string.processing_eq_profile_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(profiles, key = { it.id }) { prof ->
                    HuskPill(
                        selected = prof.id == selectedId,
                        label = prof.name,
                        onClick = { onSelect(prof) }
                    )
                }
            }
        }
        OutlinedButton(
            onClick = onOpenAutoEq,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Headphones, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.processing_open_autoeq))
        }
    }
}

// ─── Каталог эффектов (+ Добавить модуль) ────────────────────────────────────

private data class CatalogItem(val category: String, val type: Int, val title: String, val desc: String)

@Composable
private fun EffectCatalogSheet(onSelectType: (Int) -> Unit) {
    val context = LocalContext.current
    val grouped = remember(context) {
        val catSpeakers = context.getString(R.string.processing_cat_speakers_bass)
        val catTone = context.getString(R.string.processing_cat_tone_color)
        val catSpace = context.getString(R.string.processing_cat_space)
        val catDynamics = context.getString(R.string.processing_cat_dynamics)
        listOf(
            CatalogItem(
                catSpeakers,
                DspNodeTypeId.HARMONIC_BASS,
                context.getString(R.string.processing_node_harmonic_bass),
                context.getString(R.string.processing_desc_harmonic_bass)
            ),
            CatalogItem(
                catSpeakers,
                DspNodeTypeId.SUBSONIC_HPF,
                context.getString(R.string.processing_node_subsonic_hpf),
                context.getString(R.string.processing_desc_subsonic_hpf)
            ),
            CatalogItem(
                catSpeakers,
                DspNodeTypeId.SPEAKER_CLARITY,
                context.getString(R.string.processing_node_speaker_clarity),
                context.getString(R.string.processing_desc_speaker_clarity)
            ),
            CatalogItem(
                catTone,
                DspNodeTypeId.PARAMETRIC_EQ,
                context.getString(R.string.processing_node_parametric_eq),
                context.getString(R.string.processing_desc_parametric_eq)
            ),
            CatalogItem(
                catTone,
                DspNodeTypeId.PREAMP,
                context.getString(R.string.processing_node_preamp),
                context.getString(R.string.processing_desc_preamp)
            ),
            CatalogItem(
                catTone,
                DspNodeTypeId.TUBE_WARMTH,
                context.getString(R.string.processing_node_tube_warmth),
                context.getString(R.string.processing_desc_tube_warmth)
            ),
            CatalogItem(
                catSpace,
                DspNodeTypeId.STEREO_STAGE,
                context.getString(R.string.processing_node_stereo_stage),
                context.getString(R.string.processing_desc_stereo_stage)
            ),
            CatalogItem(
                catSpace,
                DspNodeTypeId.CROSSFEED,
                context.getString(R.string.processing_node_crossfeed),
                context.getString(R.string.processing_desc_crossfeed)
            ),
            CatalogItem(
                catSpace,
                DspNodeTypeId.REVERB,
                context.getString(R.string.processing_node_reverb),
                context.getString(R.string.processing_desc_reverb)
            ),
            CatalogItem(
                catDynamics,
                DspNodeTypeId.LIMITER,
                context.getString(R.string.processing_node_limiter),
                context.getString(R.string.processing_desc_limiter)
            ),
            CatalogItem(
                catDynamics,
                DspNodeTypeId.LOUDNESS_NORM,
                context.getString(R.string.processing_node_loudness_norm),
                context.getString(R.string.processing_desc_loudness_norm)
            ),
            CatalogItem(
                catDynamics,
                DspNodeTypeId.REPLAYGAIN,
                context.getString(R.string.processing_node_replaygain),
                context.getString(R.string.processing_desc_replaygain)
            )
        ).groupBy { it.category }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 24.dp)
    ) {
        Text(
            stringResource(R.string.processing_catalog_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
        )
        LazyColumn(
            modifier = Modifier.heightIn(max = 460.dp)
        ) {
            grouped.forEach { (category, itemsList) ->
                item {
                    HuskSectionLabel(category)
                }
                itemsIndexed(itemsList) { idx, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectType(item.type) }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.title,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                item.desc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Icon(
                            Icons.Default.Add,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    if (idx < itemsList.lastIndex) {
                        HairlineDivider(startIndent = 20.dp, endIndent = 20.dp)
                    }
                }
            }
        }
    }
}

// ─── Менеджер пресетов ───────────────────────────────────────────────────────

@Composable
private fun PresetsManagerSheet(
    presets: List<DspChainPresetEntity>,
    activePresetId: Long,
    onApply: (DspChainPresetEntity) -> Unit,
    onCreateNew: () -> Unit,
    onOverwriteWithCurrent: (DspChainPresetEntity) -> Unit,
    onEditMeta: (DspChainPresetEntity) -> Unit,
    onDelete: (DspChainPresetEntity) -> Unit,
    onRestoreDefaults: () -> Unit
) {
    val context = LocalContext.current
    var editingPreset by remember { mutableStateOf<DspChainPresetEntity?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.processing_presets_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onRestoreDefaults) {
                Icon(Icons.Default.Refresh, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.processing_presets_defaults))
            }
            FilledTonalButton(onClick = onCreateNew) {
                Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.processing_presets_new))
            }
        }

        HairlineDivider()

        LazyColumn(
            modifier = Modifier.heightIn(max = 430.dp)
        ) {
            itemsIndexed(presets, key = { _, p -> p.id }) { index, preset ->
                val nodesCount = remember(preset.nodesJson) {
                    DspChainManager.jsonToNodes(preset.nodesJson).size
                }
                val routeObj = AudioRouteType.entries.firstOrNull { it.key == preset.targetRouteKey }
                val routeBadge = routeObj?.let { stringResource(it.labelRes) }
                    ?: stringResource(R.string.processing_preset_universal)
                val isApplied = preset.id == activePresetId
                val displayName = DspChainManager.localizedPresetName(context, preset)
                val displayDesc = DspChainManager.localizedPresetDescription(context, preset)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onApply(preset) }
                        .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                displayName,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isApplied) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isApplied) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                routeBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                            )
                        }
                        if (displayDesc.isNotBlank()) {
                            Text(
                                displayDesc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            stringResource(
                                R.string.processing_preset_meta,
                                nodesCount,
                                if (preset.isBuiltIn) stringResource(R.string.processing_preset_builtin_tag) else ""
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.58f)
                        )
                    }

                    IconButton(
                        onClick = { onOverwriteWithCurrent(preset) },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Default.Save,
                            stringResource(R.string.processing_preset_overwrite_cd),
                            Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = { editingPreset = preset },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Default.Edit,
                            stringResource(R.string.common_edit),
                            Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = { onDelete(preset) },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            stringResource(R.string.common_delete),
                            Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
                if (index < presets.lastIndex) {
                    HairlineDivider(startIndent = 20.dp, endIndent = 20.dp)
                }
            }
        }
    }

    editingPreset?.let { target ->
        EditPresetMetaDialog(
            preset = target,
            onDismiss = { editingPreset = null },
            onSave = { updated ->
                editingPreset = null
                onEditMeta(updated)
            }
        )
    }
}

@Composable
private fun SavePresetDialog(
    defaultRoute: AudioRouteType,
    onDismiss: () -> Unit,
    onSave: (name: String, desc: String, bindToRoute: Boolean) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    var bindToRoute by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.processing_save_preset_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.processing_preset_name_label)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text(stringResource(R.string.processing_preset_desc_optional)) },
                    maxLines = 2,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { bindToRoute = !bindToRoute }
                ) {
                    Checkbox(checked = bindToRoute, onCheckedChange = { bindToRoute = it })
                    Text(
                        stringResource(
                            R.string.processing_preset_recommend_for,
                            stringResource(defaultRoute.labelRes)
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = { onSave(name.trim(), desc.trim(), bindToRoute) }
            ) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

@Composable
private fun EditPresetMetaDialog(
    preset: DspChainPresetEntity,
    onDismiss: () -> Unit,
    onSave: (DspChainPresetEntity) -> Unit
) {
    var name by remember { mutableStateOf(preset.name) }
    var desc by remember { mutableStateOf(preset.description) }
    var routeKey by remember { mutableStateOf(preset.targetRouteKey) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.processing_edit_preset_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.processing_preset_name_short)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text(stringResource(R.string.processing_preset_desc_short)) },
                    maxLines = 2,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    stringResource(R.string.processing_preset_device_label),
                    style = MaterialTheme.typography.labelMedium
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        HuskPill(
                            selected = routeKey.isEmpty(),
                            label = stringResource(R.string.processing_preset_any_device),
                            onClick = { routeKey = "" }
                        )
                    }
                    items(AudioRouteType.entries) { rt ->
                        HuskPill(
                            selected = routeKey == rt.key,
                            label = stringResource(rt.labelRes),
                            onClick = { routeKey = rt.key }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    onSave(preset.copy(name = name.trim(), description = desc.trim(), targetRouteKey = routeKey))
                }
            ) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

// ─── Вспомогательные подписи ─────────────────────────────────────────────────

@Composable
private fun nodeTitle(type: Int): String = when (type) {
    DspNodeTypeId.PREAMP -> stringResource(R.string.processing_node_preamp)
    DspNodeTypeId.PARAMETRIC_EQ -> stringResource(R.string.processing_node_parametric_eq_short)
    DspNodeTypeId.SUBSONIC_HPF -> stringResource(R.string.processing_node_subsonic_hpf)
    DspNodeTypeId.HARMONIC_BASS -> stringResource(R.string.processing_node_harmonic_bass)
    DspNodeTypeId.SPEAKER_CLARITY -> stringResource(R.string.processing_node_speaker_clarity)
    DspNodeTypeId.STEREO_STAGE -> stringResource(R.string.processing_node_stereo_stage_short)
    DspNodeTypeId.CROSSFEED -> stringResource(R.string.processing_node_crossfeed)
    DspNodeTypeId.REVERB -> stringResource(R.string.processing_node_reverb)
    DspNodeTypeId.TUBE_WARMTH -> stringResource(R.string.processing_node_tube_warmth)
    DspNodeTypeId.LIMITER -> stringResource(R.string.processing_node_limiter_short)
    DspNodeTypeId.LOUDNESS_NORM -> stringResource(R.string.processing_node_loudness_norm_short)
    DspNodeTypeId.REPLAYGAIN -> stringResource(R.string.processing_node_replaygain)
    else -> stringResource(R.string.processing_node_generic)
}

@Composable
private fun nodeSummary(n: DspNodeDto): String = when (n.type) {
    DspNodeTypeId.PREAMP -> stringResource(R.string.processing_db_signed, n.p0)
    DspNodeTypeId.PARAMETRIC_EQ -> if (n.eqProfileId <= 0L || n.label.isBlank() || n.label == "Выбрать профиль EQ") {
        stringResource(R.string.processing_select_eq_profile)
    } else n.label
    DspNodeTypeId.SUBSONIC_HPF -> "${stringResource(R.string.processing_hz_int, n.p0.roundToInt())} · ${
        stringResource(if (n.p1 >= 0.5f) R.string.processing_slope_24 else R.string.processing_slope_12)
    }"
    DspNodeTypeId.HARMONIC_BASS -> stringResource(
        R.string.processing_summary_harmonic_bass,
        (n.p0 * 100).roundToInt(),
        n.p1.roundToInt()
    )
    DspNodeTypeId.SPEAKER_CLARITY -> stringResource(
        R.string.processing_summary_speaker_clarity,
        (n.p0 * 100).roundToInt(),
        (n.p1 * 100).roundToInt()
    )
    DspNodeTypeId.STEREO_STAGE -> if (n.p3 >= 0.5f) {
        stringResource(R.string.processing_summary_stereo_mono)
    } else {
        stringResource(R.string.processing_summary_stereo_width, (n.p0 * 100).roundToInt()) +
            if (n.p1 >= 20f) stringResource(R.string.processing_summary_stereo_mono_below, n.p1.roundToInt()) else ""
    }
    DspNodeTypeId.CROSSFEED -> stringResource(R.string.processing_summary_crossfeed, (n.p0 * 100).roundToInt())
    DspNodeTypeId.REVERB -> stringResource(
        R.string.processing_summary_reverb,
        (n.p0 * 100).roundToInt(),
        (n.p2 * 100).roundToInt()
    )
    DspNodeTypeId.TUBE_WARMTH -> stringResource(
        R.string.processing_summary_tube,
        (n.p0 * 100).roundToInt(),
        (n.p1 * 100).roundToInt()
    )
    DspNodeTypeId.LIMITER -> stringResource(
        R.string.processing_summary_limiter,
        n.p0,
        if (n.p2 >= 0.5f) "Soft-knee" else "Hard"
    )
    DspNodeTypeId.LOUDNESS_NORM -> stringResource(
        R.string.processing_summary_loudness_norm,
        n.p0.coerceIn(-24f, -6f),
        n.p1.coerceIn(0f, 18f)
    )
    DspNodeTypeId.REPLAYGAIN -> stringResource(
        R.string.processing_summary_replaygain,
        stringResource(if (n.p0 >= 0.5f) R.string.processing_rg_album else R.string.processing_rg_track),
        n.p1.coerceIn(-15f, 15f)
    ) + if (n.p2 >= 0.5f) " · Anti-clip" else ""
    else -> ""
}
