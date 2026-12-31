package com.dxrkfuture.usbhuskplayer

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Context.RECEIVER_EXPORTED
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AppSettings
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.BackupManager
import com.dxrkfuture.usbhuskplayer.Utils.DebugModule
import com.dxrkfuture.usbhuskplayer.Utils.DspChainManager
import com.dxrkfuture.usbhuskplayer.Utils.DspManager
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager
import com.dxrkfuture.usbhuskplayer.Utils.PermissionUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.UsbAudioManager
import com.dxrkfuture.usbhuskplayer.Utils.logDebug
import com.dxrkfuture.usbhuskplayer.Utils.logError
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.services.LibraryScanScheduler
import com.dxrkfuture.usbhuskplayer.ui.components.AppBackdropLayer
import com.dxrkfuture.usbhuskplayer.ui.theme.AccentMode
import com.dxrkfuture.usbhuskplayer.ui.theme.AlsaPlayerTheme
import com.dxrkfuture.usbhuskplayer.ui.theme.AppThemeMode
import com.dxrkfuture.usbhuskplayer.ui.theme.AppearanceManager
import com.dxrkfuture.usbhuskplayer.ui.theme.BackgroundPreset
import com.dxrkfuture.usbhuskplayer.ui.theme.CoverPalette
import com.dxrkfuture.usbhuskplayer.ui.theme.CustomBgSource
import com.dxrkfuture.usbhuskplayer.ui.theme.HuskDarkCard
import com.dxrkfuture.usbhuskplayer.ui.theme.HuskDarkContainer
import com.dxrkfuture.usbhuskplayer.ui.theme.HuskDarkContainerHigh
import com.dxrkfuture.usbhuskplayer.ui.theme.HuskDarkContainerHighest
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalCoverAccent
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalCoverPalette
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalDynamicAccent
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalIsDarkTheme
import com.dxrkfuture.usbhuskplayer.ui.theme.contrastingInk
import com.dxrkfuture.usbhuskplayer.ui.theme.extractCoverPalette
import com.dxrkfuture.usbhuskplayer.ui.theme.getOrCreateAmbientBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguageManager.wrapActivityBaseContext(newBase))
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        LibraryScanScheduler.triggerLaunchScanIfNeeded(applicationContext)
    }

    private val requestManageStorageLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        LibraryScanScheduler.triggerLaunchScanIfNeeded(applicationContext)
    }

    private var announcedDeviceId: String? = null

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (!isGranted) {
            logDebug("Notification permission denied")
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }
                    dev?.let { handleUsbDeviceAttached(it) }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    logDebug("USB detached — cleaning up native layer")
                    announcedDeviceId = null
                    lifecycleScope.launch(Dispatchers.IO) {
                        val wasPlaying = PlayerController.isPlaying.value
                        GlobalUtils.handleDeviceDisconnected()
                        if (wasPlaying) {
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    applicationContext,
                                    AppLanguageManager.getString(
                                        applicationContext,
                                        R.string.usb_dac_disconnected_paused
                                    ),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }

                UsbAudioManager.ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }
                    logDebug("USB permission: granted=$granted, device=${device?.deviceName}")

                    if (granted && device != null) {
                        val deviceId = "usb_${device.vendorId.toString(16)}_${device.productId.toString(16)}"
                        val shouldResumePlay = GlobalUtils.pendingPlayAfterUsbPermission
                        GlobalUtils.pendingPlayAfterUsbPermission = false
                        GlobalUtils.clearUsbDetachedFlag()
                        openUsbAndPrepareNative(device, showToast = !shouldResumePlay)

                        val currentTrack = PlayerController.currentTrack.value
                        if (shouldResumePlay && currentTrack != null && !PlayerController.isPlaying.value) {
                            lifecycleScope.launch {
                                PlayerController.play(currentTrack, deviceId, applicationContext)
                            }
                        } else {
                            lifecycleScope.launch(Dispatchers.IO) {
                                GlobalUtils.attachUsbDac(deviceId, applicationContext)
                            }
                        }
                    } else {
                        GlobalUtils.pendingPlayAfterUsbPermission = false
                        logDebug("USB permission denied")
                    }
                }
            }
        }
    }

    private fun handleUsbDeviceAttached(device: UsbDevice, fromResume: Boolean = false) {
        val isAudio = device.deviceClass == 1 ||
                (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == 1 }

        if (!isAudio) {
            logDebug("USB attached (non-audio, skipping): ${device.deviceName}")
            return
        }

        val usbManager = getSystemService(USB_SERVICE) as UsbManager

        if (!usbManager.hasPermission(device)) {
            if (!fromResume) {
                logDebug("USB audio attached, no permission yet — requesting: ${device.deviceName}")
                UsbAudioManager.requestPermission(device, this)
            }
            return
        }

        if (!fromResume) {
            GlobalUtils.clearUsbDetachedFlag()
        }
        openUsbAndPrepareNative(device, showToast = !fromResume || announcedDeviceId == null, fromResume = fromResume)
    }

    private fun openUsbAndPrepareNative(
        device: UsbDevice,
        showToast: Boolean = true,
        fromResume: Boolean = false
    ) {
        if (fromResume && GlobalUtils.isUsbDetached.value) {
            return
        }
        val deviceId = "usb_${device.vendorId.toString(16)}_${device.productId.toString(16)}"
        val locCtx = AppLanguageManager.localizedContext(applicationContext)
        val deviceName = "${device.manufacturerName ?: locCtx.getString(R.string.device_usb_unknown)} ${device.productName ?: locCtx.getString(R.string.device_usb_generic)}".trim()

        val previousDeviceId = GlobalUtils.getCurrentDeviceId()
        val alreadyAnnounced = (announcedDeviceId == deviceId)
        if (alreadyAnnounced && GlobalUtils.selectedDeviceId.value == deviceId) {
            return
        }
        announcedDeviceId = deviceId

        GlobalUtils.updateActiveDeviceId(deviceId)
        logDebug("USB audio attached & applied: $deviceName → $deviceId")

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val db = AppDatabase.getDatabase(applicationContext)
                val current = db.appSettingsDao().getSettings()

                if (current?.deviceId != deviceId) {
                    val updated = current?.copy(deviceId = deviceId)
                        ?: AppSettings(deviceId = deviceId)
                    db.appSettingsDao().saveSettings(updated)
                    logDebug("Auto-saved USB device: $deviceName → $deviceId")
                }

                // Если сейчас играет в обычном режиме — сразу переключаемся на USB Husk Audio Core
                if (PlayerController.isPlaying.value && previousDeviceId == GlobalUtils.SYSTEM_AUDIO_DEVICE_ID) {
                    PlayerController.switchOutputDevice(deviceId, applicationContext)
                }

                if (showToast && !alreadyAnnounced) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            applicationContext,
                            AppLanguageManager.getString(
                                applicationContext,
                                R.string.usb_dac_connected_toast,
                                deviceName
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                logError("openUsbAndPrepareNative: DB error", e)
            }
        }
    }

    private fun checkConnectedUsbDevices() {
        val usbManager = getSystemService(USB_SERVICE) as UsbManager
        val audioDevice = usbManager.deviceList.values.find { dev ->
            dev.deviceClass == 1 || (0 until dev.interfaceCount).any { dev.getInterface(it).interfaceClass == 1 }
        }

        if (audioDevice != null) {
            handleUsbDeviceAttached(audioDevice, fromResume = true)
        } else {
            announcedDeviceId = null
        }
    }

    override fun onResume() {
        super.onResume()
        AppLanguageManager.syncFromAppCompat(this)
        checkConnectedUsbDevices()
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageManager.syncFromAppCompat(this)
        DebugModule.getInstance().initialize(applicationContext)
        AppearanceManager.init(applicationContext)
        GlobalUtils.initDatabase(applicationContext)
        RadioHistoryManager.init(applicationContext)
        PlayerController.initAutoPlayPref(applicationContext)
        BackupManager.startAutoBackupObserver(applicationContext)
        DspChainManager.initialize(applicationContext)
        lifecycleScope.launch {
            GlobalUtils.loadSavedSettings()
        }
        LibraryScanScheduler.triggerLaunchScanIfNeeded(applicationContext)
        checkPermissions()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbAudioManager.ACTION_USB_PERMISSION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, RECEIVER_EXPORTED)
        } else {
            registerReceiver(usbReceiver, filter)
        }

        enableEdgeToEdge()
        setContent {
            val appearance by AppearanceManager.settings.collectAsState()
            AlsaPlayerTheme(
                themeMode = appearance.themeMode,
                useMonet = appearance.accentMode == AccentMode.MONET
            ) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    HuskPlayerApp()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(usbReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver не был зарегистрирован (или уже отменён)
        }
    }

    private fun checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    .apply { data = Uri.parse("package:$packageName") }
                try {
                    requestManageStorageLauncher.launch(intent)
                } catch (_: ActivityNotFoundException) {
                    // Некоторые прошивки не поддерживают app-specific экран — открываем общий
                    try {
                        requestManageStorageLauncher.launch(
                            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        )
                    } catch (_: Exception) {
                        // Нет подходящей activity — оставляем пользователю настройки системы
                    }
                }
            }
        } else {
            requestPermissionLauncher.launch(PermissionUtils.getRequiredPermissions())
        }
    }
}

// ─── Navigation items ─────────────────────────────────────────────────────────

private data class NavItem(
    val tab: NavTab,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    @StringRes val labelRes: Int
)

private val navItems = listOf(
    NavItem(NavTab.LIBRARY, Icons.Filled.LibraryMusic, Icons.Outlined.LibraryMusic, R.string.nav_library),
    NavItem(NavTab.SEARCH, Icons.Filled.Search, Icons.Outlined.Search, R.string.nav_search),
    NavItem(NavTab.RECOMMENDATIONS, Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome, R.string.nav_recommendations),
    NavItem(NavTab.PROCESSING, Icons.Filled.GraphicEq, Icons.Outlined.GraphicEq, R.string.nav_processing),
    NavItem(NavTab.SETTINGS, Icons.Filled.Settings, Icons.Outlined.Settings, R.string.nav_settings)
)

// ─── Root composable ──────────────────────────────────────────────────────────

@Composable
fun HuskPlayerApp() {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val navController = rememberNavController()
    val activeDeviceId by GlobalUtils.selectedDeviceId.collectAsState()

    var startDestination by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (startDestination != null) return@LaunchedEffect
        startDestination = try {
            val settings = withContext(Dispatchers.IO) { db.appSettingsDao().getSettings() }
            val hasTracks = withContext(Dispatchers.IO) {
                db.audioMetadataDao().getAllAudioFilesByName().isNotEmpty()
            }
            if (settings == null || !hasTracks) {
                if (BackupManager.hasAutoBackup(context)) {
                    val restored = BackupManager.restoreFromBackupFolder(context)
                    if (restored.isSuccess) {
                        val summary = restored.getOrNull()
                        Toast.makeText(
                            context,
                            AppLanguageManager.getString(
                                context,
                                R.string.backup_auto_restored_toast,
                                summary?.tracksCount ?: 0
                            ),
                            Toast.LENGTH_LONG
                        ).show()
                        Routes.MAIN
                    } else {
                        Routes.SETUP
                    }
                } else {
                    Routes.SETUP
                }
            } else {
                PlayerController.restoreFromDb(context)
                BackupManager.scheduleAutoBackup(context)
                Routes.MAIN
            }
        } catch (e: Exception) {
            logError("Init check error", e)
            Routes.SETUP
        }
    }

    if (startDestination == null) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            CircularProgressIndicator()
        }
    } else {
        MainScaffold(
            navController = navController,
            startDestination = startDestination!!,
            deviceId = activeDeviceId
        )
    }
}

// ─── Main scaffold ────────────────────────────────────────────────────────────

@Composable
private fun MainScaffold(
    navController: NavHostController,
    startDestination: String,
    deviceId: String
) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val activeTab = NavTab.fromRoute(currentRoute)

    val showChrome = currentRoute != Routes.SETUP

    val currentTrack by PlayerController.currentTrack.collectAsState()
    val isLandscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    // ── Interactive player sheet ──────────────────────────────────────────────
    // 0f = collapsed exactly into the mini player, 1f = full screen.
    // The *settled* target is saveable, so rotating the device keeps the
    // player open instead of dropping the user back into the library.
    var savedExpandTarget by rememberSaveable { mutableStateOf(0f) }
    val expandProgress = remember { Animatable(savedExpandTarget) }
    var containerHeightPx by remember { mutableFloatStateOf(0f) }
    var miniPlayerTopPx by remember { mutableFloatStateOf(0f) }
    var miniPlayerBottomPx by remember { mutableFloatStateOf(0f) }
    val hasTrack = currentTrack != null

    LaunchedEffect(hasTrack) {
        if (!hasTrack) {
            savedExpandTarget = 0f
            if (expandProgress.value > 0f) {
                expandProgress.snapTo(0f)
            }
        }
    }

    val expandSpec = remember {
        spring<Float>(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        )
    }

    fun playerDragRange(): Float =
        (if (miniPlayerTopPx > 0f) miniPlayerTopPx else containerHeightPx * 0.85f)
            .coerceAtLeast(1f)

    fun settlePlayerSheet(startProgress: Float, velocityY: Float, dragRangePx: Float) {
        val wasExpanded = startProgress > 0.5f
        val delta = expandProgress.value - startProgress
        val shouldExpand = if (wasExpanded) {
            // Collapse on a short fast swipe down OR after a 12% drag.
            !(velocityY > 220f || delta < -0.12f)
        } else {
            // Expand on a short fast swipe up OR after a 12% drag.
            velocityY < -220f || delta > 0.12f
        }
        val target = if (shouldExpand) 1f else 0f
        savedExpandTarget = target
        val progressVelocity =
            (-velocityY / dragRangePx.coerceAtLeast(1f)).coerceIn(-6f, 6f)
        scope.launch {
            expandProgress.animateTo(
                targetValue = target,
                animationSpec = expandSpec,
                initialVelocity = progressVelocity
            )
        }
    }

    fun expandPlayer() {
        savedExpandTarget = 1f
        scope.launch { expandProgress.animateTo(1f, expandSpec) }
    }

    fun collapsePlayer() {
        savedExpandTarget = 0f
        scope.launch { expandProgress.animateTo(0f, expandSpec) }
    }

    var miniDragStartProgress by remember { mutableStateOf<Float?>(null) }

    fun onMiniPlayerVerticalDrag(deltaY: Float) {
        if (deltaY >= 0f && expandProgress.value <= 0f) return
        if (miniDragStartProgress == null) miniDragStartProgress = expandProgress.value
        val deltaProgress = -deltaY / playerDragRange()
        scope.launch {
            expandProgress.snapTo((expandProgress.value + deltaProgress).coerceIn(0f, 1f))
        }
    }

    fun onMiniPlayerVerticalDragEnd(velocityY: Float) {
        val startProgress = miniDragStartProgress ?: expandProgress.value
        miniDragStartProgress = null
        if (expandProgress.value > 0f) {
            settlePlayerSheet(startProgress, velocityY, playerDragRange())
        }
    }

    // In landscape Search with open keyboard, hide MiniPlayer to maximize result space
    val showMiniPlayer = showChrome &&
            currentTrack != null &&
            !(isLandscape && isImeVisible && currentRoute == Routes.SEARCH)

    val bottomPadding = if (showMiniPlayer) 96.dp else 16.dp

    val appearance by AppearanceManager.settings.collectAsState()
    var coverPalette by remember { mutableStateOf(CoverPalette()) }
    var blurredCover by remember { mutableStateOf<ImageBitmap?>(null) }
    val needsBlurBitmap = appearance.backgroundPreset == BackgroundPreset.AMBIENT_BLUR ||
        (appearance.backgroundPreset == BackgroundPreset.CUSTOM &&
            appearance.customSource == CustomBgSource.COVER_BLUR)

    LaunchedEffect(currentTrack?.path, needsBlurBitmap) {
        val tr = currentTrack
        if (tr == null) {
            coverPalette = CoverPalette()
            blurredCover = null
        } else {
            val thumb = withContext(Dispatchers.IO) {
                ImageUtils.getCoverThumbnail(context, tr.path, tr.metadata["coverPath"])
            }
            coverPalette = extractCoverPalette(thumb)
            blurredCover = if (needsBlurBitmap) {
                getOrCreateAmbientBlur(tr.path, thumb)
            } else {
                null
            }
        }
    }
    val animatedCoverAccent by animateColorAsState(
        targetValue = coverPalette.accent,
        animationSpec = tween(durationMillis = 500),
        label = "globalDynamicAccent"
    )

    fun navigateToTab(tab: NavTab) {
        if (activeTab == tab) {
            // Reselecting active tab returns to its root screen (e.g. settings/player -> settings)
            if (currentRoute != tab.rootRoute) {
                navController.popBackStack(tab.rootRoute, inclusive = false)
            } else if (tab == NavTab.LIBRARY) {
                // Second tap on the already-open Library tab: jump to the
                // playing track, or to the top when nothing is playing.
                LibraryScrollMemory.requestScrollToCurrentOrTop()
            }
            return
        }
        navController.navigate(tab.route) {
            popUpTo(Routes.LIBRARY) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    suspend fun resolveDeviceId(): String {
        val active = GlobalUtils.selectedDeviceId.value
        if (active.isNotBlank()) return active
        if (deviceId.isNotBlank()) return deviceId
        return withContext(Dispatchers.IO) { db.appSettingsDao().getSettings()?.deviceId ?: "" }
    }

    fun onPlayFromQueue(track: AudioFile, queue: List<AudioFile>) {
        scope.launch {
            try {
                val id = resolveDeviceId()
                PlayerController.playFromList(track, queue, id, context)
            } catch (e: Exception) {
                logError("Track selection error", e)
            }
        }
    }

    fun onSetupComplete() {
        scope.launch {
            GlobalUtils.loadSavedSettings()
            DspManager.loadAndApplySavedDsp(context)
            DspChainManager.reloadFromDb(context)
            PlayerController.restoreFromDb(context, forceRefresh = true)
            navController.navigate(Routes.MAIN) {
                popUpTo(Routes.SETUP) { inclusive = true }
            }
        }
    }

    val latestOnSetupComplete by rememberUpdatedState(::onSetupComplete)
    val latestOnPlayFromQueue by rememberUpdatedState(::onPlayFromQueue)

    val navHostContent = remember(navController, startDestination) {
        movableContentOf<String> { currentDeviceId ->
            AppNavHost(
                navController = navController,
                startDestination = startDestination,
                deviceId = currentDeviceId,
                onSetupComplete = { latestOnSetupComplete() },
                onPlayFromQueue = { t, q -> latestOnPlayFromQueue(t, q) },
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    val isSheetVisible by remember {
        derivedStateOf { expandProgress.value > 0.001f || expandProgress.isRunning }
    }
    val isSheetBackEnabled by remember {
        derivedStateOf { expandProgress.value > 0.05f }
    }
    val sheetCornerShape = remember { RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp) }

    val isDark = LocalIsDarkTheme.current
    val baseScheme = MaterialTheme.colorScheme
    val useCoverAccentInApp = appearance.accentMode == AccentMode.COVER
    val activeAccent = if (useCoverAccentInApp) animatedCoverAccent else baseScheme.primary
    val tintedColorScheme = if (useCoverAccentInApp && currentTrack != null) {
        val tintStrength = if (appearance.themeMode == AppThemeMode.AMOLED) 0f else 0.03f
        if (isDark) {
            baseScheme.copy(
                primary = animatedCoverAccent,
                onPrimary = contrastingInk(animatedCoverAccent),
                background = if (tintStrength > 0f) lerp(Color(0xFF0A0B0E), animatedCoverAccent, tintStrength) else baseScheme.background,
                surface = if (tintStrength > 0f) lerp(Color(0xFF0A0B0E), animatedCoverAccent, tintStrength) else baseScheme.surface,
                surfaceContainerLowest = lerp(baseScheme.surfaceContainerLowest, animatedCoverAccent, 0.04f),
                surfaceContainerLow = lerp(baseScheme.surfaceContainerLow, animatedCoverAccent, 0.05f),
                surfaceContainer = lerp(baseScheme.surfaceContainer, animatedCoverAccent, 0.06f),
                surfaceContainerHigh = lerp(baseScheme.surfaceContainerHigh, animatedCoverAccent, 0.08f),
                surfaceContainerHighest = lerp(baseScheme.surfaceContainerHighest, animatedCoverAccent, 0.09f),
                primaryContainer = lerp(baseScheme.primaryContainer, animatedCoverAccent, 0.22f),
                onPrimaryContainer = contrastingInk(lerp(baseScheme.primaryContainer, animatedCoverAccent, 0.22f))
            )
        } else {
            baseScheme.copy(
                primary = animatedCoverAccent,
                onPrimary = contrastingInk(animatedCoverAccent),
                surfaceContainerLowest = lerp(baseScheme.surfaceContainerLowest, animatedCoverAccent, 0.03f),
                surfaceContainerLow = lerp(baseScheme.surfaceContainerLow, animatedCoverAccent, 0.04f),
                surfaceContainer = lerp(baseScheme.surfaceContainer, animatedCoverAccent, 0.05f),
                surfaceContainerHigh = lerp(baseScheme.surfaceContainerHigh, animatedCoverAccent, 0.07f),
                surfaceContainerHighest = lerp(baseScheme.surfaceContainerHighest, animatedCoverAccent, 0.08f),
                primaryContainer = lerp(baseScheme.primaryContainer, animatedCoverAccent, 0.20f),
                onPrimaryContainer = contrastingInk(lerp(baseScheme.primaryContainer, animatedCoverAccent, 0.20f))
            )
        }
    } else {
        baseScheme
    }
    val hasCustomBackdrop = showChrome && appearance.backgroundPreset != BackgroundPreset.CLEAN
    val chromeContainerColor = if (hasCustomBackdrop) Color.Transparent else tintedColorScheme.background
    val navSelectedColor = activeAccent

    MaterialTheme(
        colorScheme = tintedColorScheme,
        typography = MaterialTheme.typography
    ) {
        CompositionLocalProvider(
            LocalBottomContentPadding provides bottomPadding,
            LocalDynamicAccent provides activeAccent,
            LocalCoverAccent provides animatedCoverAccent,
            LocalCoverPalette provides coverPalette
        ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .clipToBounds()
                .onSizeChanged { containerHeightPx = it.height.toFloat() }
        ) {
            if (hasCustomBackdrop) {
                AppBackdropLayer(
                    appearance = appearance,
                    coverPalette = coverPalette,
                    blurredCover = blurredCover,
                    hasTrack = currentTrack != null,
                    modifier = Modifier.fillMaxSize()
                )
            }
            if (!showChrome) {
                // Fullscreen routes: SETUP
                navHostContent(deviceId)
            } else if (isLandscape) {
                Row(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val s = 1f - expandProgress.value.coerceIn(0f, 1f) * 0.03f
                            scaleX = s
                            scaleY = s
                        }
                ) {
                    NavigationRail(
                        containerColor = chromeContainerColor
                    ) {
                        Spacer(Modifier.weight(1f))
                        navItems.forEach { item ->
                            val isSelected = activeTab == item.tab
                            val label = stringResource(item.labelRes)
                            NavigationRailItem(
                                selected = isSelected,
                                onClick = { navigateToTab(item.tab) },
                                icon = {
                                    Icon(
                                        if (isSelected) item.selectedIcon else item.unselectedIcon,
                                        label
                                    )
                                },
                                label = {
                                    Text(
                                        label,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 10.sp,
                                            letterSpacing = 0.sp
                                        ),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    indicatorColor = Color.Transparent,
                                    selectedIconColor = navSelectedColor,
                                    selectedTextColor = navSelectedColor,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.56f),
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.56f)
                                )
                            )
                        }
                        Spacer(Modifier.weight(1f))
                    }
                    MainContentOverlay(
                        deviceId = deviceId,
                        showMiniPlayer = showMiniPlayer,
                        onExpandPlayer = { expandPlayer() },
                        onMiniPlayerPlaced = { top, bottom ->
                            miniPlayerTopPx = top
                            miniPlayerBottomPx = bottom
                        },
                        onPlayerVerticalDrag = { onMiniPlayerVerticalDrag(it) },
                        onPlayerVerticalDragEnd = { onMiniPlayerVerticalDragEnd(it) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .windowInsetsPadding(
                                WindowInsets.systemBars.only(
                                    WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom
                                )
                            )
                            .imePadding()
                    ) {
                        navHostContent(deviceId)
                    }
                }
            } else {
                Column(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val s = 1f - expandProgress.value.coerceIn(0f, 1f) * 0.03f
                            scaleX = s
                            scaleY = s
                        }
                ) {
                    MainContentOverlay(
                        deviceId = deviceId,
                        showMiniPlayer = showMiniPlayer,
                        onExpandPlayer = { expandPlayer() },
                        onMiniPlayerPlaced = { top, bottom ->
                            miniPlayerTopPx = top
                            miniPlayerBottomPx = bottom
                        },
                        onPlayerVerticalDrag = { onMiniPlayerVerticalDrag(it) },
                        onPlayerVerticalDragEnd = { onMiniPlayerVerticalDragEnd(it) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.systemBars.only(
                                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                                )
                            )
                    ) {
                        navHostContent(deviceId)
                    }
                    NavigationBar(
                        containerColor = chromeContainerColor,
                        tonalElevation = 0.dp
                    ) {
                        navItems.forEach { item ->
                            val isSelected = activeTab == item.tab
                            val label = stringResource(item.labelRes)
                            NavigationBarItem(
                                selected = isSelected,
                                onClick = { navigateToTab(item.tab) },
                                icon = {
                                    Icon(
                                        if (isSelected) item.selectedIcon else item.unselectedIcon,
                                        label,
                                        modifier = Modifier.size(23.dp)
                                    )
                                },
                                label = {
                                    Text(
                                        label,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 10.sp,
                                            letterSpacing = 0.sp
                                        ),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    indicatorColor = Color.Transparent,
                                    selectedIconColor = navSelectedColor,
                                    selectedTextColor = navSelectedColor,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.56f),
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.56f)
                                )
                            )
                        }
                    }
                }
            }

            // ── Interactive player sheet over the whole UI ────────────────────
            if (hasTrack && isSheetVisible) {
                BackHandler(enabled = isSheetBackEnabled) {
                    collapsePlayer()
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(10f)
                        .drawWithContent {
                            val progress = expandProgress.value.coerceIn(0f, 1f)
                            val clipBottom = if (containerHeightPx > 0f && miniPlayerBottomPx > 0f && progress < 0.995f) {
                                (miniPlayerBottomPx + (containerHeightPx - miniPlayerBottomPx) * progress)
                                    .coerceIn(0f, size.height)
                            } else {
                                size.height
                            }
                            if (clipBottom < size.height) {
                                clipRect(0f, 0f, size.width, clipBottom) {
                                    this@drawWithContent.drawContent()
                                }
                            } else {
                                drawContent()
                            }
                        }
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val progress = expandProgress.value.coerceIn(0f, 1f)
                                translationY = playerDragRange() * (1f - progress)
                                alpha = (progress / 0.16f).coerceIn(0f, 1f)
                                shape = sheetCornerShape
                                clip = progress < 0.995f
                            }
                            .pointerInput(Unit) {
                                val velocityTracker = VelocityTracker()
                                var dragStartProgress = 1f
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        velocityTracker.resetTracking()
                                        dragStartProgress = expandProgress.value
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                                        val deltaProgress = -dragAmount / playerDragRange()
                                        scope.launch {
                                            expandProgress.snapTo(
                                                (expandProgress.value + deltaProgress).coerceIn(0f, 1f)
                                            )
                                        }
                                    },
                                    onDragEnd = {
                                        settlePlayerSheet(
                                            dragStartProgress,
                                            velocityTracker.calculateVelocity().y,
                                            playerDragRange()
                                        )
                                    },
                                    onDragCancel = {
                                        settlePlayerSheet(dragStartProgress, 0f, playerDragRange())
                                    }
                                )
                            }
                    ) {
                        ExpandedPlayer(
                            deviceId = deviceId,
                            onDismiss = { collapsePlayer() },
                            contentAlphaProvider = {
                                ((expandProgress.value.coerceIn(0f, 1f) - 0.18f) / 0.48f).coerceIn(0f, 1f)
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun MainContentOverlay(
    deviceId: String,
    showMiniPlayer: Boolean,
    onExpandPlayer: () -> Unit,
    onMiniPlayerPlaced: (Float, Float) -> Unit = { _, _ -> },
    onPlayerVerticalDrag: (Float) -> Unit = {},
    onPlayerVerticalDragEnd: (Float) -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(modifier.clipToBounds()) {
        content()
        AnimatedVisibility(
            visible = showMiniPlayer,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { coords ->
                        val top = coords.positionInRoot().y
                        onMiniPlayerPlaced(top, top + coords.size.height.toFloat())
                    }
            ) {
                MiniPlayer(
                    deviceId = deviceId,
                    onExpand = onExpandPlayer,
                    modifier = Modifier.padding(bottom = 2.dp),
                    onVerticalDrag = onPlayerVerticalDrag,
                    onVerticalDragEnd = onPlayerVerticalDragEnd
                )
            }
        }
    }
}

@Composable
fun AlsaPlayerApp(modifier: Modifier = Modifier) = HuskPlayerApp()