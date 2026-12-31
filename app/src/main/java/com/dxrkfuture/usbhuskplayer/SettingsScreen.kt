package com.dxrkfuture.usbhuskplayer

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.dxrkfuture.usbhuskplayer.Utils.*
import com.dxrkfuture.usbhuskplayer.ui.components.HairlineDivider
import com.dxrkfuture.usbhuskplayer.ui.components.HuskPill
import com.dxrkfuture.usbhuskplayer.ui.components.HuskSectionLabel
import com.dxrkfuture.usbhuskplayer.ui.theme.AccentMode
import com.dxrkfuture.usbhuskplayer.ui.theme.AppThemeMode
import com.dxrkfuture.usbhuskplayer.ui.theme.AppearanceManager
import com.dxrkfuture.usbhuskplayer.ui.theme.BackgroundPreset
import com.dxrkfuture.usbhuskplayer.ui.theme.CustomBgSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.Month

@Composable
fun SettingsScreen(
    onNavigatePlayer: () -> Unit,
    onNavigateContent: () -> Unit,
    onNavigatePersonalization: () -> Unit,
    onNavigateAbout: () -> Unit,
    onNavigateDebug: () -> Unit,
    onNavigateBackup: () -> Unit
) {
    val bottomPadding = LocalBottomContentPadding.current

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        Spacer(Modifier.height(10.dp))

        HuskSectionLabel(stringResource(R.string.settings_section_player))
        SettingsItem(
            icon = Icons.Default.Headset,
            title = stringResource(R.string.settings_player_audio),
            subtitle = stringResource(R.string.settings_player_audio_subtitle),
            onClick = onNavigatePlayer
        )
        HairlineDivider(startIndent = 56.dp, endIndent = 20.dp)
        SettingsItem(
            icon = Icons.Default.LibraryMusic,
            title = stringResource(R.string.settings_content),
            subtitle = stringResource(R.string.settings_content_subtitle),
            onClick = onNavigateContent
        )

        Spacer(Modifier.height(16.dp))

        HuskSectionLabel(stringResource(R.string.settings_section_application))
        SettingsItem(
            icon = Icons.Default.Palette,
            title = stringResource(R.string.settings_personalization),
            subtitle = stringResource(R.string.settings_personalization_subtitle),
            onClick = onNavigatePersonalization
        )
        HairlineDivider(startIndent = 56.dp, endIndent = 20.dp)
        SettingsItem(
            icon = Icons.Default.ImportExport,
            title = stringResource(R.string.settings_backup),
            subtitle = stringResource(R.string.settings_backup_subtitle),
            onClick = onNavigateBackup
        )
        HairlineDivider(startIndent = 56.dp, endIndent = 20.dp)
        SettingsItem(
            icon = Icons.Default.Info,
            title = stringResource(R.string.settings_about),
            subtitle = stringResource(R.string.settings_about_subtitle),
            onClick = onNavigateAbout
        )
        HairlineDivider(startIndent = 56.dp, endIndent = 20.dp)
        SettingsItem(
            icon = Icons.Default.BugReport,
            title = stringResource(R.string.settings_debug),
            subtitle = stringResource(R.string.settings_debug_subtitle),
            onClick = onNavigateDebug
        )

        Spacer(Modifier.height(bottomPadding))
    }
}

@Composable
private fun SettingsItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            null,
            Modifier.size(22.dp),
            tint = iconTint
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier.padding(top = 1.dp)
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.ArrowForwardIos,
            null,
            Modifier.size(13.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
        )
    }
}

// ─── Personalization ──────────────────────────────────────────────────────────

private val customBgSwatches = listOf(
    0xFF2B4C7E.toInt(),
    0xFF4B3F72.toInt(),
    0xFF24553E.toInt(),
    0xFF8C5E2A.toInt(),
    0xFF7A2E3A.toInt(),
    0xFF1F5F61.toInt(),
    0xFF3F4A59.toInt(),
    0xFF6B3759.toInt()
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonalizationSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val bottomPadding = LocalBottomContentPadding.current

    val appearance by AppearanceManager.settings.collectAsState()
    val currentLanguage = remember(context) { AppLanguageManager.getCurrentLanguage(context) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showAccentDialog by remember { mutableStateOf(false) }

    val currentThemeLabel = when (appearance.themeMode) {
        AppThemeMode.SYSTEM -> stringResource(R.string.settings_theme_system)
        AppThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
        AppThemeMode.AMOLED -> stringResource(R.string.settings_theme_amoled)
        AppThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
    }

    val currentAccentLabel = when (appearance.accentMode) {
        AccentMode.COVER -> stringResource(R.string.settings_accent_cover)
        AccentMode.MONET -> stringResource(R.string.settings_accent_monet)
        AccentMode.DEFAULT -> stringResource(R.string.settings_accent_default)
    }

    val currentLanguageLabel = when (currentLanguage) {
        AppLanguage.SYSTEM -> stringResource(R.string.language_system_default)
        AppLanguage.ENGLISH -> stringResource(R.string.language_english_native)
        AppLanguage.RUSSIAN -> stringResource(R.string.language_russian_native)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Text(
                        stringResource(R.string.settings_personalization),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            stringResource(R.string.common_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        },
        containerColor = Color.Transparent
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(Modifier.height(4.dp))
            HuskSectionLabel(stringResource(R.string.settings_appearance_section))

            SettingsItem(
                icon = Icons.Default.DarkMode,
                title = stringResource(R.string.settings_theme_title),
                subtitle = currentThemeLabel,
                onClick = { showThemeDialog = true }
            )
            HairlineDivider(startIndent = 56.dp, endIndent = 20.dp)
            SettingsItem(
                icon = Icons.Default.Palette,
                title = stringResource(R.string.settings_accent_title),
                subtitle = currentAccentLabel,
                onClick = { showAccentDialog = true }
            )
            HairlineDivider(startIndent = 56.dp, endIndent = 20.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        AppearanceManager.update(context) {
                            it.copy(playerCoverEffects = !it.playerCoverEffects)
                        }
                    }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Album,
                    null,
                    Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.settings_player_cover_effects_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        stringResource(R.string.settings_player_cover_effects_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        modifier = Modifier.padding(top = 1.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(
                    checked = appearance.playerCoverEffects,
                    onCheckedChange = { enabled ->
                        AppearanceManager.update(context) { it.copy(playerCoverEffects = enabled) }
                    }
                )
            }

            Spacer(Modifier.height(14.dp))
            HuskSectionLabel(stringResource(R.string.settings_background_section))

            val bgPresets = listOf(
                BackgroundPreset.CLEAN to R.string.settings_bg_clean,
                BackgroundPreset.TINT to R.string.settings_bg_tint,
                BackgroundPreset.AMBIENT_BLUR to R.string.settings_bg_blur,
                BackgroundPreset.CUSTOM to R.string.settings_bg_custom
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(bgPresets) { (preset, labelRes) ->
                    HuskPill(
                        selected = appearance.backgroundPreset == preset,
                        label = stringResource(labelRes),
                        onClick = {
                            AppearanceManager.update(context) { it.copy(backgroundPreset = preset) }
                        }
                    )
                }
            }

            AnimatedVisibility(visible = appearance.backgroundPreset == BackgroundPreset.CUSTOM) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        stringResource(R.string.settings_bg_source_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            CustomBgSource.COVER_TINT to R.string.settings_bg_source_tint,
                            CustomBgSource.COVER_BLUR to R.string.settings_bg_source_blur,
                            CustomBgSource.SOLID_COLOR to R.string.settings_bg_source_color
                        ).forEach { (src, labelRes) ->
                            HuskPill(
                                selected = appearance.customSource == src,
                                label = stringResource(labelRes),
                                onClick = {
                                    AppearanceManager.update(context) { it.copy(customSource = src) }
                                }
                            )
                        }
                    }

                    if (appearance.customSource == CustomBgSource.SOLID_COLOR) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            items(customBgSwatches) { argb ->
                                val selected = appearance.customColorArgb == argb
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(Color(argb))
                                        .then(
                                            if (selected) Modifier.border(
                                                2.5.dp,
                                                MaterialTheme.colorScheme.onBackground,
                                                CircleShape
                                            ) else Modifier
                                        )
                                        .clickable {
                                            AppearanceManager.update(context) {
                                                it.copy(customColorArgb = argb)
                                            }
                                        }
                                )
                            }
                        }
                    }

                    Column {
                        Text(
                            stringResource(
                                R.string.settings_bg_intensity,
                                (appearance.customIntensity * 100).toInt()
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = appearance.customIntensity,
                            onValueChange = { v ->
                                AppearanceManager.update(context) { it.copy(customIntensity = v) }
                            },
                            valueRange = 0.1f..1.0f
                        )
                    }

                    Column {
                        Text(
                            stringResource(
                                R.string.settings_bg_dim,
                                (appearance.customDim * 100).toInt()
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = appearance.customDim,
                            onValueChange = { v ->
                                AppearanceManager.update(context) { it.copy(customDim = v) }
                            },
                            valueRange = 0.0f..0.85f
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            HuskSectionLabel(stringResource(R.string.settings_language_section))

            SettingsItem(
                icon = Icons.Default.Language,
                title = stringResource(R.string.settings_app_language),
                subtitle = currentLanguageLabel,
                onClick = { showLanguageDialog = true }
            )

            Spacer(Modifier.height(bottomPadding))
        }
    }

    if (showThemeDialog) {
        val themeOptions = listOf(
            AppThemeMode.SYSTEM to R.string.settings_theme_system,
            AppThemeMode.DARK to R.string.settings_theme_dark,
            AppThemeMode.AMOLED to R.string.settings_theme_amoled,
            AppThemeMode.LIGHT to R.string.settings_theme_light
        )
        AlertDialog(
            onDismissRequest = { showThemeDialog = false },
            icon = {
                Icon(
                    Icons.Default.DarkMode,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = { Text(stringResource(R.string.settings_theme_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    themeOptions.forEach { (mode, labelRes) ->
                        val selected = appearance.themeMode == mode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    showThemeDialog = false
                                    AppearanceManager.update(context) { it.copy(themeMode = mode) }
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    showThemeDialog = false
                                    AppearanceManager.update(context) { it.copy(themeMode = mode) }
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                stringResource(labelRes),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showThemeDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showAccentDialog) {
        val monetSupported = AppearanceManager.isMonetSupported
        val accentOptions = listOf(
            Triple(
                AccentMode.COVER,
                stringResource(R.string.settings_accent_cover),
                stringResource(R.string.settings_accent_cover_desc)
            ),
            Triple(
                AccentMode.MONET,
                stringResource(R.string.settings_accent_monet),
                if (monetSupported) stringResource(R.string.settings_accent_monet_desc)
                else stringResource(R.string.settings_accent_monet_unsupported)
            ),
            Triple(
                AccentMode.DEFAULT,
                stringResource(R.string.settings_accent_default),
                stringResource(R.string.settings_accent_default_desc)
            )
        )
        AlertDialog(
            onDismissRequest = { showAccentDialog = false },
            icon = {
                Icon(
                    Icons.Default.Palette,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = { Text(stringResource(R.string.settings_accent_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    accentOptions.forEach { (mode, title, subtitle) ->
                        val enabled = mode != AccentMode.MONET || monetSupported
                        val selected = appearance.accentMode == mode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = enabled) {
                                    showAccentDialog = false
                                    AppearanceManager.update(context) { it.copy(accentMode = mode) }
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                enabled = enabled,
                                onClick = {
                                    showAccentDialog = false
                                    AppearanceManager.update(context) { it.copy(accentMode = mode) }
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = when {
                                        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                        selected -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                        alpha = if (enabled) 1f else 0.45f
                                    )
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showAccentDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showLanguageDialog) {
        val options = listOf(
            Triple(
                AppLanguage.SYSTEM,
                stringResource(R.string.language_system_default),
                stringResource(R.string.language_system_description)
            ),
            Triple(
                AppLanguage.ENGLISH,
                stringResource(R.string.language_english_native),
                stringResource(R.string.language_english_description)
            ),
            Triple(
                AppLanguage.RUSSIAN,
                stringResource(R.string.language_russian_native),
                stringResource(R.string.language_russian_description)
            )
        )

        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            icon = {
                Icon(
                    Icons.Default.Language,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = { Text(stringResource(R.string.settings_language_dialog_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    options.forEach { (language, title, subtitle) ->
                        val selected = currentLanguage == language
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    showLanguageDialog = false
                                    if (language != currentLanguage) {
                                        AppLanguageManager.setLanguage(context, language)
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    showLanguageDialog = false
                                    if (language != currentLanguage) {
                                        AppLanguageManager.setLanguage(context, language)
                                    }
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showLanguageDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

// ─── Player & Audio ──────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerAudioSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val bottomPadding = LocalBottomContentPadding.current

    var audioDevices by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    var selectedDeviceId by remember { mutableStateOf("") }
    var isLoadingDevices by remember { mutableStateOf(true) }

    var savedBufferSize by remember { mutableIntStateOf(1000) }
    var bufferInput by remember { mutableStateOf("1000") }
    var bufferHasFocus by remember { mutableStateOf(false) }

    val activeDeviceId by GlobalUtils.selectedDeviceId.collectAsState()
    val isUsbDetached by GlobalUtils.isUsbDetached.collectAsState()

    LaunchedEffect(activeDeviceId) {
        if (activeDeviceId.isNotBlank()) {
            selectedDeviceId = activeDeviceId
        }
    }

    fun loadDevices() {
        scope.launch {
            isLoadingDevices = true
            val devices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
            audioDevices = devices
            isLoadingDevices = false
        }
    }

    fun showUsbAttachToast(device: AudioDevice, result: GlobalUtils.UsbAttachResult) {
        val msg = when (result) {
            GlobalUtils.UsbAttachResult.ATTACHED ->
                AppLanguageManager.getString(context, R.string.usb_dac_attached_toast, device.name)
            GlobalUtils.UsbAttachResult.PERMISSION_REQUESTED ->
                AppLanguageManager.getString(context, R.string.usb_dac_permission_requested_toast)
            GlobalUtils.UsbAttachResult.NOT_CONNECTED,
            GlobalUtils.UsbAttachResult.FAILED ->
                AppLanguageManager.getString(context, R.string.usb_dac_attach_failed_toast)
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun toggleUsbDetach(device: AudioDevice) {
        scope.launch {
            if (isUsbDetached) {
                val res = PlayerController.attachUsbDac(device.id, context)
                showUsbAttachToast(device, res)
            } else {
                PlayerController.detachUsbDac()
                Toast.makeText(
                    context,
                    AppLanguageManager.getString(context, R.string.usb_dac_detached_toast),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun selectDevice(device: AudioDevice) {
        val wasDetachedUsb = (selectedDeviceId == device.id && device.id.startsWith("usb_") && isUsbDetached)
        selectedDeviceId = device.id
        scope.launch {
            withContext(Dispatchers.IO) {
                val current = db.appSettingsDao().getSettings()
                db.appSettingsDao().saveSettings(
                    (current ?: AppSettings(0, device.id, "", "", false)).copy(
                        deviceId = device.id
                    )
                )
            }
            if (wasDetachedUsb) {
                val res = PlayerController.attachUsbDac(device.id, context)
                showUsbAttachToast(device, res)
            } else {
                PlayerController.switchOutputDevice(device.id, context)
            }
        }
        if (!wasDetachedUsb) {
            val modeHint = if (device.id.startsWith("usb_")) {
                AppLanguageManager.getString(context, R.string.settings_mode_usb_core)
            } else {
                AppLanguageManager.getString(context, R.string.device_system_short_desc)
            }
            Toast.makeText(context, "$modeHint: ${device.name}", Toast.LENGTH_SHORT).show()
        }
    }

    fun applyBuffer(showToast: Boolean = true) {
        val parsed = bufferInput.toIntOrNull()
        val clamped = (parsed ?: savedBufferSize).coerceIn(50, 2000)
        bufferInput = clamped.toString()
        if (clamped != savedBufferSize || parsed == null) {
            savedBufferSize = clamped
            GlobalUtils.setBufferMs(clamped)
            if (showToast) {
                Toast.makeText(
                    context,
                    AppLanguageManager.getString(context, R.string.settings_buffer_toast, clamped),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    LaunchedEffect(Unit) {
        val settings = withContext(Dispatchers.IO) { db.appSettingsDao().getSettings() }
        val buf = (settings?.bufferSize ?: 1000).coerceIn(50, 2000)
        savedBufferSize = buf
        bufferInput = buf.toString()
        if (!settings?.deviceId.isNullOrBlank()) {
            selectedDeviceId = settings!!.deviceId
        }
        isLoadingDevices = true
        audioDevices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
        isLoadingDevices = false
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Text(
                        stringResource(R.string.settings_player_audio),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            stringResource(R.string.common_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        },
        containerColor = Color.Transparent
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.settings_audio_device),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { loadDevices() },
                    enabled = !isLoadingDevices,
                    modifier = Modifier.size(34.dp)
                ) {
                    if (isLoadingDevices) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            Icons.Default.Refresh,
                            stringResource(R.string.common_refresh),
                            Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (audioDevices.isEmpty() && !isLoadingDevices) {
                Text(
                    stringResource(R.string.settings_no_usb_devices),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
            }

            audioDevices.forEachIndexed { index, device ->
                val isSelected = selectedDeviceId == device.id
                val isUsbDevice = device.id.startsWith("usb_")
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { selectDevice(device) }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (isUsbDevice) Icons.Default.Usb else Icons.Default.Speaker,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            device.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            if (isUsbDevice && isSelected && isUsbDetached) {
                                stringResource(R.string.usb_dac_detached_status)
                            } else {
                                device.description
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isUsbDevice && isSelected && isUsbDetached) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            }
                        )
                    }
                    if (isUsbDevice && isSelected) {
                        IconButton(onClick = { toggleUsbDetach(device) }) {
                            Icon(
                                imageVector = if (isUsbDetached) Icons.Default.Link else Icons.Default.LinkOff,
                                contentDescription = stringResource(
                                    if (isUsbDetached) R.string.usb_dac_attach_action
                                    else R.string.usb_dac_detach_action
                                ),
                                tint = if (isUsbDetached) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                    RadioButton(
                        selected = isSelected,
                        onClick = { selectDevice(device) }
                    )
                }
                if (index < audioDevices.lastIndex) {
                    HairlineDivider(startIndent = 54.dp, endIndent = 20.dp)
                }
            }

            Spacer(Modifier.height(16.dp))
            HuskSectionLabel(stringResource(R.string.settings_buffer_section))

            val bufferDirty = bufferInput.toIntOrNull()?.coerceIn(50, 2000) != savedBufferSize ||
                bufferInput != savedBufferSize.toString()

            TextField(
                value = bufferInput,
                onValueChange = { newVal ->
                    if (newVal.all { it.isDigit() } && newVal.length <= 4) {
                        bufferInput = newVal
                    }
                },
                label = { Text(stringResource(R.string.settings_buffer_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        applyBuffer(showToast = true)
                        focusManager.clearFocus()
                        keyboardController?.hide()
                    }
                ),
                trailingIcon = {
                    if (bufferDirty) {
                        IconButton(
                            onClick = {
                                applyBuffer(showToast = true)
                                focusManager.clearFocus()
                                keyboardController?.hide()
                            }
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = stringResource(R.string.common_apply),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .onFocusChanged { state ->
                        if (bufferHasFocus && !state.isFocused) {
                            applyBuffer(showToast = false)
                        }
                        bufferHasFocus = state.isFocused
                    },
                shape = RoundedCornerShape(12.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                )
            )

            Spacer(Modifier.height(bottomPadding))
        }
    }
}

// ─── Content ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContentSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()
    val bottomPadding = LocalBottomContentPadding.current

    var folders by remember { mutableStateOf<List<String>>(emptyList()) }
    var newFolder by remember { mutableStateOf("") }
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableIntStateOf(0) }
    var scanTotal by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        folders = withContext(Dispatchers.IO) {
            db.musicFolderDao().getAll().map { it.path }
        }
        if (folders.isEmpty()) folders = listOf("/storage/emulated/0/Music")
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Text(
                        stringResource(R.string.settings_content),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            stringResource(R.string.common_back)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showAddDialog = true }) {
                        Icon(Icons.Default.Add, stringResource(R.string.settings_add_folder))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        },
        containerColor = Color.Transparent
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(Modifier.height(4.dp))
            HuskSectionLabel(stringResource(R.string.settings_music_folders))

            folders.forEachIndexed { index, path ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Folder,
                        null,
                        Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(
                        path,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    IconButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { db.musicFolderDao().delete(path) }
                            folders = folders.filter { it != path }
                        }
                    }) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            stringResource(R.string.common_delete),
                            tint = MaterialTheme.colorScheme.error.copy(alpha = 0.75f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (index < folders.lastIndex) {
                    HairlineDivider(startIndent = 54.dp, endIndent = 20.dp)
                }
            }

            Spacer(Modifier.height(20.dp))

            if (isScanning) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(R.string.settings_scanning),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    if (scanTotal > 0) {
                        LinearProgressIndicator(
                            progress = { scanProgress.toFloat() / scanTotal },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            stringResource(R.string.settings_scan_progress, scanProgress, scanTotal),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                Button(
                    onClick = {
                        scope.launch {
                            isScanning = true
                            scanProgress = 0
                            scanTotal = 0
                            try {
                                GlobalUtils.scanMusicLibraries(
                                    musicFolders = folders,
                                    onProgress = { cur, total, _ ->
                                        scanProgress = cur
                                        scanTotal = total
                                    }
                                )
                                val allValidPaths = withContext(Dispatchers.IO) {
                                    folders.flatMap { f -> GlobalUtils.getAudioFiles(f).map { it.path } }
                                }
                                GlobalUtils.cleanupOrphanedTracks(allValidPaths)
                                GlobalUtils.cleanupOrphanedCovers()
                                PlayerController.restoreFromDb(context, forceRefresh = true)
                            } finally {
                                isScanning = false
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_update_library))
                }
            }
            Spacer(Modifier.height(bottomPadding + 24.dp))
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text(stringResource(R.string.settings_add_folder)) },
            text = {
                OutlinedTextField(
                    value = newFolder,
                    onValueChange = { newFolder = it },
                    label = { Text(stringResource(R.string.settings_folder_path_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (newFolder.isNotBlank()) {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                db.musicFolderDao().insert(MusicFolder(newFolder))
                            }
                            folders = folders + newFolder
                            newFolder = ""
                        }
                        showAddDialog = false
                    }
                }) { Text(stringResource(R.string.common_add)) }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

// ─── About ───────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val debugModule = remember { DebugModule.getInstance() }
    val isDebugEnabled by debugModule.getDebugStateFlow().collectAsState()
    val updateStatus by AppUpdateManager.status.collectAsState()
    val changelogState by AppUpdateManager.changelog.collectAsState()
    val bottomPadding = LocalBottomContentPadding.current

    var mascotTapCount by remember { mutableIntStateOf(0) }
    var showLicenseDialog by remember { mutableStateOf(false) }
    var showChangelogDialog by remember { mutableStateOf(false) }
    var changelogInitialTab by remember { mutableIntStateOf(0) }

    val batModeUnlocked = mascotTapCount >= 5
    val mascotScale by animateFloatAsState(
        targetValue = if (mascotTapCount % 2 == 1) 1.12f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "mascotBounce"
    )

    val appVersion = remember { AppUpdateManager.getInstalledVersionName(context) }
    val appVersionCode = remember { AppUpdateManager.getInstalledVersionCode(context) }
    val today = remember { LocalDate.now() }
    val seasonalEvents = remember(today) { resolveAboutSeasonalEvents(today) }

    LaunchedEffect(Unit) {
        AppUpdateManager.loadBundledChangelog(context)
    }

    fun showToast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun openUrl(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(
                context,
                AppLanguageManager.getString(context, R.string.about_open_link_error),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Text(
                        stringResource(R.string.settings_about),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            stringResource(R.string.common_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        },
        containerColor = Color.Transparent
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(20.dp))

            Box(
                Modifier
                    .size(92.dp)
                    .graphicsLayer {
                        scaleX = mascotScale
                        scaleY = mascotScale
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        mascotTapCount++
                        if (mascotTapCount == 5) {
                            Toast.makeText(
                                context,
                                AppLanguageManager.getString(context, R.string.about_bat_mode_toast),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.husklogo),
                    contentDescription = stringResource(R.string.about_mascot_cd),
                    modifier = Modifier.size(92.dp),
                    tint = if (batModeUnlocked) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
            ) {
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f, fill = false)
                )
                seasonalEvents.playerBirthdayYears?.let { years ->
                    AboutEventIcon(
                        icon = Icons.Default.Celebration,
                        contentDescription = stringResource(R.string.about_player_birthday_cd),
                        tint = MaterialTheme.colorScheme.primary,
                        iconSize = 24.dp,
                        onClick = {
                            showToast(
                                AppLanguageManager.getQuantityString(
                                    context,
                                    R.plurals.about_player_birthday_toast,
                                    years,
                                    years
                                )
                            )
                        }
                    )
                }
                if (seasonalEvents.isNewYearEve) {
                    AboutEventIcon(
                        icon = Icons.Default.Park,
                        contentDescription = stringResource(R.string.about_new_year_eve_cd),
                        tint = Color(0xFF4CAF50),
                        iconSize = 24.dp,
                        onClick = {
                            showToast(
                                AppLanguageManager.getString(
                                    context,
                                    R.string.about_new_year_eve_toast
                                )
                            )
                        }
                    )
                }
            }
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
            ) {
                Text(
                    stringResource(R.string.about_version_dev, appVersion),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier.weight(1f, fill = false)
                )
                seasonalEvents.developerBirthdayYears?.let { years ->
                    AboutEventIcon(
                        icon = Icons.Default.Cake,
                        contentDescription = stringResource(R.string.about_dev_birthday_cd),
                        tint = MaterialTheme.colorScheme.primary,
                        iconSize = 18.dp,
                        onClick = {
                            showToast(
                                AppLanguageManager.getQuantityString(
                                    context,
                                    R.plurals.about_dev_birthday_toast,
                                    years,
                                    years
                                )
                            )
                        }
                    )
                }
            }

            if (batModeUnlocked) {
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(
                        stringResource(R.string.about_bat_badge),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            Column(Modifier.fillMaxWidth()) {
                val newerVersionInChangelog = remember(changelogState.entries, appVersion) {
                    changelogState.entries.firstOrNull {
                        AppUpdateManager.classifyEntry(it.version, appVersion) ==
                            AppUpdateManager.ChangelogEntryRelation.NEWER
                    }?.version
                }
                val detectedNewVersion = when (val st = updateStatus) {
                    is AppUpdateManager.UpdateStatus.UpdateAvailable -> st.release.versionName
                    is AppUpdateManager.UpdateStatus.Downloading -> st.release.versionName
                    is AppUpdateManager.UpdateStatus.ReadyToInstall -> st.release.versionName
                    else -> newerVersionInChangelog
                }

                HuskSectionLabel(stringResource(R.string.about_updates_section))
                AboutUpdateRow(
                    status = updateStatus,
                    appVersion = appVersion,
                    appVersionCode = appVersionCode,
                    onCheck = { scope.launch { AppUpdateManager.checkForUpdates(context) } },
                    onDownload = { rel -> AppUpdateManager.startDownload(context, rel) },
                    onCancelDownload = { AppUpdateManager.cancelDownload(context) },
                    onInstall = { file -> AppUpdateManager.installDownloadedApk(context, file) },
                    onOpenReleasePage = { url -> openUrl(url) },
                    onOpenWhatsNew = {
                        changelogInitialTab = 1
                        showChangelogDialog = true
                        scope.launch { AppUpdateManager.refreshChangelog(context) }
                    }
                )
                HairlineDivider(startIndent = 56.dp, endIndent = 20.dp)
                SettingsItem(
                    icon = Icons.Default.History,
                    iconTint = if (detectedNewVersion != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    title = stringResource(R.string.about_changelog_title),
                    subtitle = if (detectedNewVersion != null) {
                        stringResource(R.string.about_changelog_sub_newer, detectedNewVersion)
                    } else {
                        stringResource(R.string.about_changelog_sub_current, appVersion)
                    },
                    onClick = {
                        changelogInitialTab = 0
                        showChangelogDialog = true
                        scope.launch { AppUpdateManager.refreshChangelog(context) }
                    }
                )

                Spacer(Modifier.height(14.dp))
                HuskSectionLabel(stringResource(R.string.about_support_section))
                SettingsItem(
                    icon = Icons.Default.Favorite,
                    iconTint = MaterialTheme.colorScheme.error,
                    title = stringResource(R.string.about_donate_title),
                    subtitle = stringResource(R.string.about_donate_subtitle),
                    onClick = { openUrl("https://donate.stream/dxrkfuture") }
                )
                HairlineDivider(startIndent = 56.dp, endIndent = 20.dp)
                SettingsItem(
                    icon = Icons.Default.Code,
                    title = stringResource(R.string.about_github_title),
                    subtitle = stringResource(R.string.about_github_subtitle),
                    onClick = { openUrl("https://github.com/dxrkfuture/USB-Husk-Player") }
                )
                HairlineDivider(startIndent = 56.dp, endIndent = 20.dp)
                SettingsItem(
                    icon = Icons.Default.Description,
                    title = stringResource(R.string.about_license_title),
                    subtitle = stringResource(R.string.about_license_subtitle),
                    onClick = { showLicenseDialog = true }
                )
                if (BuildConfig.IS_BETA || isDebugEnabled) {
                    HairlineDivider(startIndent = 56.dp, endIndent = 20.dp)
                    SettingsItem(
                        icon = Icons.Default.BugReport,
                        title = stringResource(R.string.about_bug_title),
                        subtitle = stringResource(R.string.about_bug_subtitle),
                        onClick = {
                            val emailIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "vnd.android.cursor.dir/email"
                                putExtra(Intent.EXTRA_EMAIL, arrayOf("admin@dxrkfuture.ru"))
                                putExtra(
                                    Intent.EXTRA_SUBJECT,
                                    AppLanguageManager.getString(
                                        context,
                                        R.string.about_bug_subject,
                                        appVersion
                                    )
                                )
                                val body = AppLanguageManager.getString(
                                    context,
                                    R.string.about_bug_body,
                                    android.os.Build.MODEL,
                                    android.os.Build.VERSION.RELEASE,
                                    appVersion
                                )
                                putExtra(Intent.EXTRA_TEXT, body)
                                if (isDebugEnabled) {
                                    val logPath = debugModule.getLogFilePath()
                                    val file = logPath?.let { File(it) }
                                    if (file?.exists() == true) {
                                        val uri = FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            file
                                        )
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                }
                            }
                            try {
                                context.startActivity(
                                    Intent.createChooser(
                                        emailIntent,
                                        AppLanguageManager.getString(context, R.string.about_bug_chooser)
                                    )
                                )
                            } catch (_: Exception) {
                                Toast.makeText(
                                    context,
                                    AppLanguageManager.getString(context, R.string.about_no_email_app),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    )
                }
            }

            Spacer(Modifier.height(bottomPadding))
        }
    }

    if (showLicenseDialog) {
        AlertDialog(
            onDismissRequest = { showLicenseDialog = false },
            title = { Text(stringResource(R.string.about_license_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.about_license_desc),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    HairlineDivider()
                    Text(
                        stringResource(R.string.about_license_libs_header),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        stringResource(R.string.about_license_libs_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicenseDialog = false }) {
                    Text(stringResource(R.string.common_close))
                }
            }
        )
    }

    if (showChangelogDialog) {
        ChangelogDialog(
            appVersion = appVersion,
            changelogState = changelogState,
            initialTab = changelogInitialTab,
            onDismiss = { showChangelogDialog = false }
        )
    }
}

@Composable
private fun AboutUpdateRow(
    status: AppUpdateManager.UpdateStatus,
    appVersion: String,
    appVersionCode: Long,
    onCheck: () -> Unit,
    onDownload: (AppUpdateManager.UpdateReleaseInfo) -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: (File) -> Unit,
    onOpenReleasePage: (String) -> Unit,
    onOpenWhatsNew: () -> Unit
) {
    val canClickRow = status is AppUpdateManager.UpdateStatus.Idle ||
        status is AppUpdateManager.UpdateStatus.UpToDate ||
        status is AppUpdateManager.UpdateStatus.Error

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (canClickRow) Modifier.clickable(onClick = onCheck) else Modifier)
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (status) {
                is AppUpdateManager.UpdateStatus.Checking -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp
                    )
                }
                is AppUpdateManager.UpdateStatus.UpToDate -> {
                    Icon(
                        Icons.Default.CheckCircle,
                        null,
                        Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                is AppUpdateManager.UpdateStatus.UpdateAvailable,
                is AppUpdateManager.UpdateStatus.Downloading,
                is AppUpdateManager.UpdateStatus.ReadyToInstall -> {
                    Icon(
                        Icons.Default.SystemUpdate,
                        null,
                        Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                is AppUpdateManager.UpdateStatus.Error -> {
                    Icon(
                        Icons.Default.ErrorOutline,
                        null,
                        Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
                else -> {
                    Icon(
                        Icons.Default.SystemUpdateAlt,
                        null,
                        Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.width(14.dp))

            Column(Modifier.weight(1f)) {
                val titleText = when (status) {
                    is AppUpdateManager.UpdateStatus.UpdateAvailable ->
                        stringResource(R.string.about_update_available_title, status.release.versionName)
                    is AppUpdateManager.UpdateStatus.Downloading ->
                        stringResource(R.string.about_update_downloading_title, status.release.versionName)
                    is AppUpdateManager.UpdateStatus.ReadyToInstall ->
                        stringResource(R.string.about_update_ready_title, status.release.versionName)
                    is AppUpdateManager.UpdateStatus.Error ->
                        stringResource(R.string.about_update_error_title)
                    else -> stringResource(R.string.about_update_check_title)
                }
                val subtitleText = when (status) {
                    is AppUpdateManager.UpdateStatus.Idle ->
                        stringResource(R.string.about_update_installed_sub, appVersion, appVersionCode)
                    is AppUpdateManager.UpdateStatus.Checking ->
                        stringResource(R.string.about_update_checking_sub)
                    is AppUpdateManager.UpdateStatus.UpToDate ->
                        stringResource(R.string.about_update_uptodate_sub, status.currentVersion, appVersionCode)
                    is AppUpdateManager.UpdateStatus.UpdateAvailable -> {
                        val sizePart = status.release.asset?.size?.takeIf { it > 0L }?.let {
                            String.format(java.util.Locale.US, " · %.1f MB", it / (1024f * 1024f))
                        }.orEmpty()
                        stringResource(R.string.about_update_available_sub, sizePart)
                    }
                    is AppUpdateManager.UpdateStatus.Downloading -> {
                        if (status.totalBytes > 0L) {
                            val pct = ((status.downloadedBytes * 100L) / status.totalBytes).toInt().coerceIn(0, 100)
                            String.format(
                                java.util.Locale.US,
                                "%.1f / %.1f MB (%d%%)",
                                status.downloadedBytes / (1024f * 1024f),
                                status.totalBytes / (1024f * 1024f),
                                pct
                            )
                        } else {
                            String.format(java.util.Locale.US, "%.1f MB", status.downloadedBytes / (1024f * 1024f))
                        }
                    }
                    is AppUpdateManager.UpdateStatus.ReadyToInstall ->
                        stringResource(R.string.about_update_ready_sub)
                    is AppUpdateManager.UpdateStatus.Error -> status.message
                }

                Text(
                    titleText,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    subtitleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (canClickRow) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForwardIos,
                    null,
                    Modifier.size(13.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                )
            }
        }

        when (status) {
            is AppUpdateManager.UpdateStatus.UpdateAvailable -> {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.padding(start = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (status.release.asset != null) {
                        Button(
                            onClick = { onDownload(status.release) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Download, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.about_update_download_btn))
                        }
                    } else {
                        Button(
                            onClick = { onOpenReleasePage(status.release.htmlUrl) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(stringResource(R.string.about_update_open_release_btn))
                        }
                    }
                    TextButton(onClick = onOpenWhatsNew) {
                        Text(stringResource(R.string.about_changelog_whats_new))
                    }
                }
            }
            is AppUpdateManager.UpdateStatus.Downloading -> {
                Spacer(Modifier.height(10.dp))
                Column(
                    modifier = Modifier.padding(start = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (status.totalBytes > 0L) {
                        val rawFraction = (status.downloadedBytes.toFloat() / status.totalBytes.toFloat()).coerceIn(0f, 1f)
                        val animatedProgress by animateFloatAsState(
                            targetValue = rawFraction,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                            label = "updateDownloadProgress"
                        )
                        LinearProgressIndicator(
                            progress = { animatedProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onCancelDownload) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                }
            }
            is AppUpdateManager.UpdateStatus.ReadyToInstall -> {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.padding(start = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onInstall(status.apkFile) },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Default.InstallMobile, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.about_update_install_btn))
                    }
                    TextButton(onClick = onOpenWhatsNew) {
                        Text(stringResource(R.string.about_changelog_whats_new))
                    }
                }
            }
            else -> Unit
        }
    }
}

@Composable
private fun ChangelogDialog(
    appVersion: String,
    changelogState: AppUpdateManager.ChangelogState,
    initialTab: Int,
    onDismiss: () -> Unit
) {
    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab) }
    val entries = changelogState.entries
    val currentEntry = remember(entries, appVersion) {
        AppUpdateManager.findCurrentEntry(entries, appVersion)
    }
    val newerEntry = remember(entries, appVersion) {
        entries.firstOrNull {
            AppUpdateManager.classifyEntry(it.version, appVersion) ==
                AppUpdateManager.ChangelogEntryRelation.NEWER
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    stringResource(R.string.about_changelog_title),
                    modifier = Modifier.weight(1f)
                )
                if (changelogState.isLoadingRemote) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = Color.Transparent
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text(stringResource(R.string.about_changelog_tab_now)) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text(stringResource(R.string.about_changelog_tab_all)) }
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (selectedTab == 0) {
                        if (newerEntry != null) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedTab = 1 }
                            ) {
                                Text(
                                    stringResource(R.string.about_changelog_next_hint, newerEntry.version),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        if (currentEntry != null) {
                            ChangelogVersionBlock(
                                entry = currentEntry,
                                relation = AppUpdateManager.ChangelogEntryRelation.CURRENT
                            )
                        } else {
                            Text(
                                stringResource(R.string.about_changelog_current_missing, appVersion),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        if (entries.isEmpty()) {
                            Text(
                                stringResource(R.string.about_changelog_current_missing, appVersion),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            entries.forEachIndexed { index, entry ->
                                if (index > 0) HairlineDivider()
                                ChangelogVersionBlock(
                                    entry = entry,
                                    relation = AppUpdateManager.classifyEntry(entry.version, appVersion)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_close))
            }
        }
    )
}

@Composable
private fun ChangelogVersionBlock(
    entry: AppUpdateManager.ChangelogEntry,
    relation: AppUpdateManager.ChangelogEntryRelation
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "v${entry.version}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            if (entry.date.isNotBlank()) {
                Text(
                    entry.date,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            when (relation) {
                AppUpdateManager.ChangelogEntryRelation.NEWER -> {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                    ) {
                        Text(
                            stringResource(R.string.about_changelog_badge_new),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                AppUpdateManager.ChangelogEntryRelation.CURRENT -> {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            stringResource(R.string.about_changelog_badge_current),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                AppUpdateManager.ChangelogEntryRelation.OLDER -> Unit
            }
        }

        entry.body.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            when {
                line.startsWith("### ") -> {
                    Text(
                        line.removePrefix("### ").trim(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                line.startsWith("- ") -> {
                    val content = line.removePrefix("- ").trim()
                    Text(
                        renderInlineMarkdownBold("• $content"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                else -> {
                    Text(
                        renderInlineMarkdownBold(line),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun renderInlineMarkdownBold(text: String) = buildAnnotatedString {
    var idx = 0
    while (idx < text.length) {
        val start = text.indexOf("**", idx)
        if (start < 0) {
            append(text.substring(idx))
            break
        }
        val end = text.indexOf("**", start + 2)
        if (end < 0) {
            append(text.substring(idx))
            break
        }
        append(text.substring(idx, start))
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
            append(text.substring(start + 2, end))
        }
        idx = end + 2
    }
}

private const val PLAYER_BIRTH_YEAR = 2025
private const val DEVELOPER_BIRTH_YEAR = 2005

internal data class AboutSeasonalEvents(
    val playerBirthdayYears: Int? = null,
    val developerBirthdayYears: Int? = null,
    val isNewYearEve: Boolean = false
)

internal fun resolveAboutSeasonalEvents(today: LocalDate): AboutSeasonalEvents {
    val playerYears = if (today.month == Month.JULY && today.dayOfMonth == 1 && today.year > PLAYER_BIRTH_YEAR) {
        today.year - PLAYER_BIRTH_YEAR
    } else {
        null
    }
    val devYears = if (today.month == Month.DECEMBER && today.dayOfMonth == 18 && today.year > DEVELOPER_BIRTH_YEAR) {
        today.year - DEVELOPER_BIRTH_YEAR
    } else {
        null
    }
    val isNewYearEve = today.month == Month.DECEMBER && today.dayOfMonth == 31
    return AboutSeasonalEvents(
        playerBirthdayYears = playerYears,
        developerBirthdayYears = devYears,
        isNewYearEve = isNewYearEve
    )
}

@Composable
private fun AboutEventIcon(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    iconSize: Dp,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(4.dp),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(iconSize),
            tint = tint
        )
    }
}

// ─── Debug ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val debugModule = DebugModule.getInstance()
    val isDebugEnabled by debugModule.getDebugStateFlow().collectAsState()
    val bottomPadding = LocalBottomContentPadding.current

    var logPath by remember { mutableStateOf<String?>(null) }
    var showClearConfirmation by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        logPath = debugModule.getLogFilePath()
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Text(
                        stringResource(R.string.settings_debug),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            stringResource(R.string.common_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent
                )
            )
        },
        containerColor = Color.Transparent
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        scope.launch {
                            debugModule.setDebugEnabled(!isDebugEnabled, context)
                            logPath = debugModule.getLogFilePath()
                        }
                    }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.debug_enable_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        stringResource(R.string.debug_enable_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                    )
                }
                Switch(
                    checked = isDebugEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch {
                            debugModule.setDebugEnabled(enabled, context)
                            logPath = debugModule.getLogFilePath()
                        }
                    }
                )
            }

            HairlineDivider(startIndent = 20.dp, endIndent = 20.dp)
            SettingsItem(
                icon = Icons.Default.AutoAwesome,
                title = stringResource(R.string.debug_year_review_title),
                subtitle = stringResource(R.string.debug_year_review_subtitle),
                iconTint = MaterialTheme.colorScheme.primary,
                onClick = {
                    context.startActivity(YearReviewActivity.createIntent(context))
                }
            )

            if (isDebugEnabled) {
                HairlineDivider(startIndent = 20.dp, endIndent = 20.dp)
                Spacer(Modifier.height(8.dp))
                HuskSectionLabel(stringResource(R.string.debug_log_file_section))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        logPath ?: stringResource(R.string.debug_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                try {
                                    val file = logPath?.let { File(it) }
                                    if (file?.exists() == true) {
                                        val uri = FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            file
                                        )
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(
                                            Intent.createChooser(
                                                shareIntent,
                                                AppLanguageManager.getString(
                                                    context,
                                                    R.string.debug_share_chooser
                                                )
                                            )
                                        )
                                    } else {
                                        Toast.makeText(
                                            context,
                                            AppLanguageManager.getString(
                                                context,
                                                R.string.debug_log_not_found
                                            ),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                } catch (e: Exception) {
                                    Toast.makeText(
                                        context,
                                        AppLanguageManager.getString(
                                            context,
                                            R.string.common_error_with_reason,
                                            e.message ?: ""
                                        ),
                                        Toast.LENGTH_LONG
                                    ).show()
                                    logError("Share log failed", e)
                                }
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.debug_share))
                        }

                        OutlinedButton(
                            onClick = { showClearConfirmation = true },
                            enabled = logPath != null && File(logPath!!).exists(),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(Icons.Default.DeleteOutline, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.common_clear))
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            null,
                            Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error.copy(alpha = 0.8f)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            stringResource(R.string.debug_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                        )
                    }
                }
            }
            Spacer(Modifier.height(bottomPadding))
        }
    }

    if (showClearConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearConfirmation = false },
            title = { Text(stringResource(R.string.debug_clear_dialog_title)) },
            text = { Text(stringResource(R.string.debug_clear_dialog_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            debugModule.clearLogFile()
                            logPath = debugModule.getLogFilePath()
                            showClearConfirmation = false
                            Toast.makeText(
                                context,
                                AppLanguageManager.getString(context, R.string.debug_log_cleared_toast),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text(stringResource(R.string.common_clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmation = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}
