package com.dxrkfuture.usbhuskplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.media.VolumeProviderCompat
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.NativeAudioPlayer
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * AudioPlaybackService — Foreground Service для воспроизведения аудио.
 *
 * Режимы работы:
 * ─────────────
 * ACTION_PLAY           — полное воспроизведение через GlobalUtils (MediaSession callback)
 * ACTION_START_FOREGROUND — только foreground + уведомление + MediaSession.
 *                           Используется из PlayerController: он сам уже запустил
 *                           GlobalUtils.playAudioFile(), сервис нужен только чтобы
 *                           держать процесс в приоритете при выключенном экране.
 *
 * Зачем нужен:
 * ─────────────
 * 1. Android убивает фоновые процессы при нехватке памяти / сворачивании.
 *    Foreground Service с типом MEDIA_PLAYBACK защищён от этого.
 * 2. FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK → ядро Linux выдаёт повышенный
 *    приоритет планировщика аудио-потокам процесса → нет underrun'ов при
 *    выключенном экране или под нагрузкой.
 * 3. MediaSession даёт управление с экрана блокировки и через Bluetooth.
 *
 * AndroidManifest.xml:
 *   <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
 *   <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />
 *   <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
 *
 *   <service
 *       android:name=".AudioPlaybackService"
 *       android:foregroundServiceType="mediaPlayback"
 *       android:exported="false" />
 */
class AudioPlaybackService : Service() {

    companion object {
        private const val TAG = "AudioPlaybackService"

        private const val NOTIFICATION_CHANNEL_ID = "audio_playback_channel"
        private const val NOTIFICATION_ID = 1001

        // ── Intent Actions ────────────────────────────────────────────────────
        const val ACTION_PLAY             = "com.dxrkfuture.usbhuskplayer.ACTION_PLAY"
        const val ACTION_PAUSE            = "com.dxrkfuture.usbhuskplayer.ACTION_PAUSE"
        const val ACTION_STOP             = "com.dxrkfuture.usbhuskplayer.ACTION_STOP"
        const val ACTION_NEXT             = "com.dxrkfuture.usbhuskplayer.ACTION_NEXT"
        const val ACTION_PREV             = "com.dxrkfuture.usbhuskplayer.ACTION_PREV"
        const val ACTION_VOL_UP           = "com.dxrkfuture.usbhuskplayer.ACTION_VOL_UP"
        const val ACTION_VOL_DN           = "com.dxrkfuture.usbhuskplayer.ACTION_VOL_DOWN"
        const val ACTION_NOTIFICATION_DISMISSED = "com.dxrkfuture.usbhuskplayer.ACTION_NOTIFICATION_DISMISSED"

        /**
         * Запустить сервис в foreground без запуска воспроизведения.
         * Используется из PlayerController, который управляет воспроизведением сам.
         * Гарантирует CPU-приоритет и уведомление при выключенном экране.
         */
        const val ACTION_START_FOREGROUND = "com.dxrkfuture.usbhuskplayer.ACTION_START_FOREGROUND"

        // ── Intent Extras ─────────────────────────────────────────────────────
        const val EXTRA_AUDIO_FILE_PATH = "audio_file_path"
        const val EXTRA_AUDIO_FILE_NAME = "audio_file_name"
        const val EXTRA_DEVICE_ID       = "device_id"
        const val EXTRA_START_POS       = "start_position_ms"

        /** Запустить сервис в foreground-режиме без повторного запуска воспроизведения. */
        fun bringToForeground(context: Context, audioFile: AudioFile) {
            val intent = Intent(context, AudioPlaybackService::class.java).apply {
                action = ACTION_START_FOREGROUND
                putExtra(EXTRA_AUDIO_FILE_NAME, audioFile.name)
                putExtra(EXTRA_AUDIO_FILE_PATH, audioFile.path)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        /** Запустить сервис и начать воспроизведение (используется из MediaSession). */
        fun startService(
            context: Context,
            audioFile: AudioFile,
            deviceId: String,
            startPositionMs: Long = 0
        ) {
            val intent = Intent(context, AudioPlaybackService::class.java).apply {
                action = ACTION_PLAY
                putExtra(EXTRA_AUDIO_FILE_PATH, audioFile.path)
                putExtra(EXTRA_AUDIO_FILE_NAME, audioFile.name)
                putExtra(EXTRA_DEVICE_ID, deviceId)
                putExtra(EXTRA_START_POS, startPositionMs)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        /** Остановить сервис. */
        fun stopService(context: Context) {
            val stopIntent = Intent(context, AudioPlaybackService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(stopIntent)
            } catch (_: IllegalStateException) {
                try {
                    context.stopService(Intent(context, AudioPlaybackService::class.java))
                } catch (_: Exception) {}
            } catch (_: Exception) {}
        }
    }

    // ── Binder ────────────────────────────────────────────────────────────────
    inner class LocalBinder : Binder() {
        fun getService() = this@AudioPlaybackService
    }
    private val binder = LocalBinder()

    // ── Coroutine scope ───────────────────────────────────────────────────────
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // ── MediaSession ──────────────────────────────────────────────────────────
    private lateinit var mediaSession: MediaSessionCompat
    // VolumeProviderCompat переводит MediaSession в режим внешней трансляции (Remote/Cast).
    // Система показывает родной системный ползунок громкости Android и маршрутизирует
    // кнопки громкости в эти колбэки из любого экрана и с экрана блокировки.
    private val volumeProvider = object : VolumeProviderCompat(
        VOLUME_CONTROL_ABSOLUTE,
        20, // 20 шагов по 5% — заметно точнее, чем 10 шагов по 10%
        20
    ) {
        override fun onSetVolumeTo(volume: Int) {
            val pct = (volume * 5).coerceIn(0, 100)
            GlobalUtils.setFilterVolume(pct)
            currentVolume = volume.coerceIn(0, 20)
            updateNotification(isPlaying = GlobalUtils.isPlaying.value)
        }

        override fun onAdjustVolume(direction: Int) {
            if (direction == 0) return
            val curPct = GlobalUtils.getFilterVolume()
            val newPct = (curPct + direction * 5).coerceIn(0, 100)
            GlobalUtils.setFilterVolume(newPct)
            currentVolume = ((newPct + 2) / 5).coerceIn(0, 20)
            updateNotification(isPlaying = GlobalUtils.isPlaying.value)
        }
    }

    // ── AudioFocus ────────────────────────────────────────────────────────────
    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        onAudioFocusChanged(focusChange)
    }
    private var hasAudioFocus: Boolean = false
    private var lastStartId: Int = 0
    private var volumeBeforeDuck: Int = 100
    private var isDucked: Boolean = false
    // Флаг: воспроизведение было активно до LOSS_TRANSIENT.
    // При AUDIOFOCUS_GAIN — возобновляем только если пауза была вынужденной.
    private var pausedForTransientLoss: Boolean = false
    @Volatile private var detachedUsbForCall: Boolean = false
    private val audioModeListener: Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AudioManager.OnModeChangedListener { mode ->
                if (isCallAudioMode(mode)) {
                    if (GlobalUtils.hasActiveUsbConnection() || GlobalUtils.isPlaying.value) {
                        if (GlobalUtils.isPlaying.value) {
                            pausedForTransientLoss = true
                        }
                        if (GlobalUtils.hasActiveUsbConnection()) {
                            detachUsbForIncomingCall()
                        } else {
                            handlePause()
                        }
                    }
                } else if (mode == AudioManager.MODE_NORMAL && detachedUsbForCall && !GlobalUtils.isPlaying.value) {
                    restoreAfterCallIfNeeded()
                }
            }
        } else {
            null
        }

    // WakeLock для частичного удержания CPU.
    // Indefinite (без таймаута) — освобождаем явно в handleStop() и onDestroy().
    // Причина: timed lock (4h) тихо истекает на середине длинного трека/сеанса.
    // setReferenceCounted(false) гарантирует что один release() снимает лок
    // независимо от количества acquire() — защита от двойного release crash.
    private val wakeLock: PowerManager.WakeLock by lazy {
        (getSystemService(Context.POWER_SERVICE) as PowerManager).run {
            newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HuskPlayer:AudioPlayback").apply {
                setReferenceCounted(false)
            }
        }
    }

    private fun acquireWakeLock() {
        if (!wakeLock.isHeld) {
            wakeLock.acquire()  // indefinite — release вызывается явно
            Log.d(TAG, "WakeLock acquired")
        }
    }

    private fun releaseWakeLock() {
        if (wakeLock.isHeld) {
            wakeLock.release()
            Log.d(TAG, "WakeLock released")
        }
    }

    private val noisyReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                val isUsb = GlobalUtils.getCurrentDeviceId()?.startsWith("usb_") == true
                if (!isUsb && GlobalUtils.isPlaying.value) {
                    Log.d(TAG, "AUDIO_BECOMING_NOISY — pausing playback")
                    handlePause()
                }
            }
        }
    }

    // ── State ─────────────────────────────────────────────────────────────────
    private var currentTrackName: String = ""
    private var currentTrackDurationMs: Long = 0L
    private var lastKnownTitle: String = ""
    private var lastKnownArtist: String = ""
    private var lastKnownTrackPath: String? = null
    private var lastKnownCoverPath: String? = null
    private var lastKnownDurationMs: Long = 0L
    private var lastLoadedCoverBitmap: android.graphics.Bitmap? = null
    private var isServiceStarted = false
    private var notificationDismissedByUser = false
    private var lastIsUsbMode: Boolean? = null
    private var positionUpdateJob: Job? = null
    private var restoreNotificationJob: Job? = null
    private var metadataCoverJob: Job? = null
    private var notificationCheckTick = 0

    // ─────────────────────────────────────────────────────────────────────────
    // Lifecycle
    // ─────────────────────────────────────────────────────────────────────────

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguageManager.localizedContext(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "onCreate")
        com.dxrkfuture.usbhuskplayer.streaming.StreamPlaybackRegistry.init(applicationContext)
        val defaultTitle = AppLanguageManager.getString(this, R.string.service_playback_default_title)
        if (currentTrackName.isEmpty()) currentTrackName = defaultTitle
        if (lastKnownTitle.isEmpty()) lastKnownTitle = defaultTitle

        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (audioModeListener as? AudioManager.OnModeChangedListener)?.let { listener ->
                audioManager.addOnModeChangedListener(mainExecutor, listener)
            }
        }
        createNotificationChannel()
        initMediaSession()
        GlobalUtils.onUsbConnectionStateChanged = {
            serviceScope.launch {
                syncVolumeModeWithDevice()
            }
        }
        registerReceiver(
            noisyReceiver,
            android.content.IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        )

        // Автопереключение треков живёт в сервисе, а не в Activity: иначе оно
        // умирает при закрытии Activity / повороте экрана.
        GlobalUtils.onPlaybackCompleted = {
            serviceScope.launch {
                val devId = GlobalUtils.getCurrentDeviceId() ?: ""
                PlayerController.handleTrackCompleted(devId, applicationContext)
            }
        }

        // Push pause/seek position changes to the MediaSession/notification
        // immediately instead of waiting for the next polling tick.
        GlobalUtils.onPlaybackStateSync = { playing, posMs ->
            serviceScope.launch {
                updateMediaSessionState(playing, posMs)
                updateNotification(isPlaying = playing)
            }
        }

        // Keep MediaSession metadata (and its artwork) in sync with the track
        // that is actually playing — next/prev, auto-advance, restore.
        serviceScope.launch {
            PlayerController.currentTrack.collect { track ->
                if (track != null) {
                    try {
                        val title = track.metadata["title"]?.takeIf { it.isNotBlank() }
                            ?: track.name
                        val artist = track.metadata["artist"]?.takeIf { it.isNotBlank() }
                            ?: AppLanguageManager.getString(
                                this@AudioPlaybackService,
                                R.string.common_unknown_artist
                            )
                        val durationMs = track.metadata["durationMs"]?.toLongOrNull()
                            ?: track.metadata["duration"]?.toLongOrNull()
                            ?: GlobalUtils.getCurrentTrackDurationMs().takeIf { it > 0 }
                            ?: 0L
                        currentTrackName = title
                        currentTrackDurationMs = durationMs.coerceAtLeast(0L)
                        updateMediaSessionMetadata(
                            track.path,
                            track.metadata["coverPath"],
                            title,
                            artist,
                            currentTrackDurationMs
                        )
                        if (isServiceStarted) {
                            updateNotification(isPlaying = GlobalUtils.isPlaying.value)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Track notification update error", e)
                    }
                }
            }
        }

        serviceScope.launch {
            GlobalUtils.isPlaying.collectLatest { playing ->
                syncVolumeModeWithDevice()
                if (playing) {
                    acquireWakeLock()
                    requestAudioFocus()
                    val vol = GlobalUtils.getFilterVolume().coerceIn(0, 100)
                    volumeProvider.currentVolume = ((vol + 2) / 5).coerceIn(0, 20)
                    if (isServiceStarted && (notificationDismissedByUser || !isNotificationPresent())) {
                        recreateMediaSessionAndRestoreNotification()
                        return@collectLatest
                    }
                } else {
                    // Не держим WakeLock бесконечно, пока плеер стоит на паузе
                    releaseWakeLock()
                }
                updateNotification(isPlaying = playing)
                updateMediaSessionState(playing)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        Log.d(TAG, "onStartCommand: action=${intent?.action}")

        when (intent?.action) {

            ACTION_START_FOREGROUND -> {
                val fileName = intent.getStringExtra(EXTRA_AUDIO_FILE_NAME)
                    ?: AppLanguageManager.getString(this, R.string.service_playback_default_title)
                val artist = GlobalUtils.getCurrentArtist()
                currentTrackName = fileName

                // ── КРИТИЧНО: без wakeLock CPU засыпает между декод-итерациями
                // при выключенном экране → ring buffer дренируется → ЦАП выдаёт шум.
                // PlayerController использует этот путь (bringToForeground),
                // поэтому wake lock ОБЯЗАН быть здесь, а не только в ACTION_PLAY.
                acquireWakeLock()

                if (isServiceStarted && (notificationDismissedByUser || !isNotificationPresent())) {
                    recreateMediaSessionAndRestoreNotification()
                } else {
                    notificationDismissedByUser = false
                    startForegroundWithNotification()
                }

                // Синхронизируем системный ползунок с реальной громкостью плеера
                // (иначе 10/10 → «+» упирается в потолок, а «−» работает).
                val startVol = GlobalUtils.getFilterVolume().coerceIn(0, 100)
                volumeProvider.currentVolume = ((startVol + 2) / 5).coerceIn(0, 20)

                // Загружаем реальную длительность — она доступна сразу после nativeInit()
                val durationMs = GlobalUtils.getCurrentTrackDurationMs()
                currentTrackDurationMs = durationMs
                val track = PlayerController.currentTrack.value
                updateMediaSessionMetadata(
                    track?.path,
                    track?.metadata?.get("coverPath"),
                    fileName,
                    artist,
                    durationMs
                )
                startPositionUpdateLoop()
            }

            ACTION_PLAY -> {
                startForegroundWithNotification()
                val filePath = intent.getStringExtra(EXTRA_AUDIO_FILE_PATH)
                val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID)
                if (filePath.isNullOrBlank() || deviceId.isNullOrBlank()) {
                    Log.e(TAG, "ACTION_PLAY missing required extras")
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val fileName = intent.getStringExtra(EXTRA_AUDIO_FILE_NAME)
                    ?: AppLanguageManager.getString(this, R.string.service_playback_unknown_track)
                val startPos = intent.getLongExtra(EXTRA_START_POS, 0L)
                val artist = GlobalUtils.getCurrentArtist()

                currentTrackName = fileName

                val playTrack = PlayerController.currentTrack.value
                updateMediaSessionMetadata(
                    playTrack?.path ?: filePath,
                    playTrack?.metadata?.get("coverPath"),
                    fileName,
                    artist,
                    0L
                )
                startPositionUpdateLoop()
                startPlayback(filePath, fileName, deviceId, startPos)
            }

            ACTION_PAUSE -> handlePause()

            ACTION_STOP  -> handleStop()

            ACTION_NEXT  -> {
                val deviceId = GlobalUtils.getCurrentDeviceId() ?: return START_STICKY
                serviceScope.launch {
                    PlayerController.playNext(deviceId, applicationContext)
                }
            }

            ACTION_PREV  -> {
                val deviceId = GlobalUtils.getCurrentDeviceId() ?: return START_STICKY
                serviceScope.launch {
                    PlayerController.playPrevious(deviceId, applicationContext)
                }
            }

            ACTION_VOL_UP -> {
                GlobalUtils.volumeUp(step = 5)
                val vol = GlobalUtils.getFilterVolume().coerceIn(0, 100)
                volumeProvider.currentVolume = ((vol + 2) / 5).coerceIn(0, 20)
                updateNotification(isPlaying = GlobalUtils.isPlaying.value)
            }

            ACTION_VOL_DN -> {
                GlobalUtils.volumeDown(step = 5)
                val vol = GlobalUtils.getFilterVolume().coerceIn(0, 100)
                volumeProvider.currentVolume = ((vol + 2) / 5).coerceIn(0, 20)
                updateNotification(isPlaying = GlobalUtils.isPlaying.value)
            }

            ACTION_NOTIFICATION_DISMISSED -> {
                notificationDismissedByUser = true
                if (isServiceStarted && GlobalUtils.isPlaying.value) {
                    restoreNotificationJob?.cancel()
                    restoreNotificationJob = serviceScope.launch {
                        delay(350L)
                        if (isServiceStarted && GlobalUtils.isPlaying.value && !isNotificationPresent()) {
                            recreateMediaSessionAndRestoreNotification()
                        }
                    }
                }
            }

            else -> {
                // Сервис перезапущен системой (START_STICKY с null intent).
                // Без этого блока WakeLock НЕ будет переаквайрен — CPU может throttle
                // и вызвать underrun даже если аудио формально продолжает играть.
                startForegroundWithNotification()
                if (GlobalUtils.isPlaying.value) {
                    acquireWakeLock()
                    Log.d(TAG, "WakeLock re-acquired after system restart")
                }
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "onDestroy")

        positionUpdateJob?.cancel()

        // Освобождаем WakeLock синхронно — до cancel scope.
        // Если сервис убит системой (не через ACTION_STOP), handleStop не был вызван,
        // поэтому WakeLock может быть всё ещё held. Утечка WakeLock → батарея.
        releaseWakeLock()

        releaseAudioFocus()
        mediaSession.release()
        GlobalUtils.onPlaybackCompleted = null
        GlobalUtils.onPlaybackStateSync = null
        GlobalUtils.onUsbConnectionStateChanged = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (audioModeListener as? AudioManager.OnModeChangedListener)?.let { listener ->
                audioManager.removeOnModeChangedListener(listener)
            }
        }
        try { unregisterReceiver(noisyReceiver) } catch (_: Exception) {}

        // stopPlayback запускаем на отдельном scope, т.к. serviceScope будет cancelled.
        // nativeStop() сигнализирует C++ слою выйти из push_audio_blocking() — это быстро.
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            GlobalUtils.stopPlayback()
        }

        serviceScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Playback (только для ACTION_PLAY — MediaSession callbacks)
    // ─────────────────────────────────────────────────────────────────────────

    private fun startPlayback(
        filePath: String,
        fileName: String,
        deviceId: String,
        startPositionMs: Long
    ) {
        requestAudioFocus()
        acquireWakeLock()

        serviceScope.launch {
            val audioFile = AudioFile(
                name      = fileName,
                path      = filePath,
                extension = filePath.substringAfterLast('.', "")
            )

            val success = GlobalUtils.playAudioFile(
                audioFile       = audioFile,
                deviceId        = deviceId,
                startPositionMs = startPositionMs,
                context         = applicationContext
            )

            if (success) {
                val durationMs = GlobalUtils.getCurrentTrackDurationMs()
                if (durationMs > 0) {
                    currentTrackDurationMs = durationMs
                    val artist = GlobalUtils.getCurrentArtist()
                    val track = PlayerController.currentTrack.value
                    updateMediaSessionMetadata(
                        track?.path ?: filePath,
                        track?.metadata?.get("coverPath"),
                        fileName,
                        artist,
                        durationMs
                    )
                }
            } else {
                Log.e(TAG, "playAudioFile failed")
                stopSelf()
            }
        }
    }

    private fun handlePause() {
        serviceScope.launch {
            PlayerController.pause()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!GlobalUtils.isPlaying.value) {
            Log.d(TAG, "onTaskRemoved while paused — releasing output device")
            handleStop()
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // AudioFocus
    // ─────────────────────────────────────────────────────────────────────────

    private fun handleStop() {
        positionUpdateJob?.cancel()
        positionUpdateJob = null
        restoreNotificationJob?.cancel()
        restoreNotificationJob = null
        metadataCoverJob?.cancel()
        metadataCoverJob = null
        notificationDismissedByUser = false
        isServiceStarted  = false
        mediaSession.isActive = false
        serviceScope.launch {
            GlobalUtils.stopPlayback()
            releaseAudioFocus()
            releaseWakeLock()
            if (!GlobalUtils.isPlaying.value) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(lastStartId)
            }
        }
    }

    private fun requestAudioFocus(): Boolean {
        if (hasAudioFocus) return true

        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
                .also { audioFocusRequest = it }
            audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        hasAudioFocus = granted
        return granted
    }

    private fun releaseAudioFocus() {
        hasAudioFocus = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusListener)
        }
    }

    private fun isCallAudioMode(mode: Int): Boolean =
        mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION

    private fun detachUsbForIncomingCall() {
        if (GlobalUtils.hasActiveUsbConnection()) {
            detachedUsbForCall = true
            serviceScope.launch {
                Log.d(TAG, "Incoming call / transient loss — detaching USB DAC for Android system")
                PlayerController.detachUsbDac()
                syncVolumeModeWithDevice()
            }
        } else if (GlobalUtils.isPlaying.value) {
            handlePause()
        }
    }

    private fun restoreAfterCallIfNeeded() {
        val resumePlay = pausedForTransientLoss
        val restoreUsb = detachedUsbForCall
        pausedForTransientLoss = false
        detachedUsbForCall = false
        if (!resumePlay && !restoreUsb) return

        val deviceId = GlobalUtils.getCurrentDeviceId() ?: return
        serviceScope.launch {
            if (resumePlay) {
                if (!GlobalUtils.isPlaying.value) {
                    PlayerController.togglePlayPause(deviceId, applicationContext)
                }
            } else if (restoreUsb && deviceId.startsWith("usb_") && !GlobalUtils.hasActiveUsbConnection()) {
                PlayerController.attachUsbDac(deviceId, applicationContext)
            }
            syncVolumeModeWithDevice()
        }
    }

    private fun syncVolumeModeWithDevice() {
        val isUsb = GlobalUtils.getCurrentDeviceId()?.startsWith("usb_") == true &&
            !GlobalUtils.isUsbDetached.value
        if (lastIsUsbMode == isUsb) return
        val wasInitialized = (lastIsUsbMode != null)
        lastIsUsbMode = isUsb

        if (isUsb) {
            val vol = GlobalUtils.getFilterVolume().coerceIn(0, 100)
            volumeProvider.currentVolume = ((vol + 2) / 5).coerceIn(0, 20)
            mediaSession.setPlaybackToRemote(volumeProvider)
        } else {
            // Если до этого был Remote (USB), кратковременный сброс isActive
            // заставляет SystemUI заменить «Другое устройство» на реальное имя выхода (динамик / BT)
            if (wasInitialized && mediaSession.isActive) {
                mediaSession.isActive = false
            }
            mediaSession.setPlaybackToLocal(AudioManager.STREAM_MUSIC)
            if (wasInitialized) {
                mediaSession.isActive = true
            }
        }
    }

    private fun onAudioFocusChanged(focusChange: Int) {
        val isUsb = GlobalUtils.getCurrentDeviceId()?.startsWith("usb_") == true &&
            !GlobalUtils.isUsbDetached.value
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                Log.d(TAG, "AudioFocus LOSS — stopping and releasing output device")
                hasAudioFocus = false
                pausedForTransientLoss = false
                detachedUsbForCall = false
                handleStop()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (GlobalUtils.isPlaying.value) {
                    pausedForTransientLoss = true
                }
                if (GlobalUtils.hasActiveUsbConnection() || (isUsb && isCallAudioMode(audioManager.mode))) {
                    detachUsbForIncomingCall()
                } else if (pausedForTransientLoss) {
                    handlePause()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (!isUsb && !isDucked) {
                    volumeBeforeDuck = GlobalUtils.getFilterVolume()
                    isDucked = true
                    NativeAudioPlayer.nativeSetFilterVolume(
                        (volumeBeforeDuck * 0.35f).toInt().coerceAtLeast(10)
                    )
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (!isUsb && isDucked) {
                    isDucked = false
                    NativeAudioPlayer.nativeSetFilterVolume(volumeBeforeDuck)
                }
                restoreAfterCallIfNeeded()
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Notification
    // ─────────────────────────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val locCtx = AppLanguageManager.localizedContext(this)
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                locCtx.getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = locCtx.getString(R.string.service_playback_channel_desc)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(isPlaying: Boolean): Notification {
        val locCtx = AppLanguageManager.localizedContext(this)
        val openAppIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, AudioPlaybackService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val prevIntent = PendingIntent.getService(
            this, 2,
            Intent(this, AudioPlaybackService::class.java).apply { action = ACTION_PREV },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val nextIntent = PendingIntent.getService(
            this, 3,
            Intent(this, AudioPlaybackService::class.java).apply { action = ACTION_NEXT },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val dismissedIntent = PendingIntent.getService(
            this, 4,
            Intent(this, AudioPlaybackService::class.java).apply { action = ACTION_NOTIFICATION_DISMISSED },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val volumeText = "${GlobalUtils.getFilterVolume()}%"

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(currentTrackName.ifBlank { locCtx.getString(R.string.service_playback_default_title) })
            .setContentText(
                locCtx.getString(
                    if (isPlaying) R.string.service_playback_status_playing else R.string.service_playback_status_paused,
                    volumeText
                )
            )
            .setSmallIcon(R.drawable.husklogo)
            .addAction(
                android.R.drawable.ic_media_previous,
                locCtx.getString(R.string.service_playback_action_prev),
                prevIntent
            )
            .addAction(
                android.R.drawable.ic_delete,
                locCtx.getString(R.string.service_playback_action_stop),
                stopIntent
            )
            .addAction(
                android.R.drawable.ic_media_next,
                locCtx.getString(R.string.service_playback_action_next),
                nextIntent
            )
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .setContentIntent(openAppIntent)
            .setDeleteIntent(dismissedIntent)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .build()
    }

    private fun isNotificationPresent(): Boolean {
        return try {
            getSystemService(NotificationManager::class.java)
                .activeNotifications
                .any { it.id == NOTIFICATION_ID }
        } catch (_: Exception) {
            true
        }
    }

    private fun recreateMediaSessionAndRestoreNotification() {
        if (!isServiceStarted) return
        Log.d(TAG, "Restoring dismissed lockscreen media notification & MediaSession")
        restoreNotificationJob?.cancel()
        notificationDismissedByUser = false

        val oldSession = mediaSession
        lastIsUsbMode = null
        initMediaSession()
        oldSession.isActive = false
        oldSession.release()

        val track = PlayerController.currentTrack.value
        val title = track?.metadata?.get("title")?.takeIf { it.isNotBlank() }
            ?: track?.name
            ?: lastKnownTitle
        val artist = track?.metadata?.get("artist")?.takeIf { it.isNotBlank() }
            ?: lastKnownArtist.ifBlank { GlobalUtils.getCurrentArtist() }
        val dur = GlobalUtils.getCurrentTrackDurationMs().takeIf { it > 0 } ?: lastKnownDurationMs
        updateMediaSessionMetadata(
            trackPath = track?.path ?: lastKnownTrackPath,
            coverPath = track?.metadata?.get("coverPath") ?: lastKnownCoverPath,
            title = title,
            artist = artist,
            durationMs = dur
        )
        updateMediaSessionState(GlobalUtils.isPlaying.value)
        startForegroundWithNotification()
    }

    private fun startForegroundWithNotification() {
        val notification = buildNotification(isPlaying = GlobalUtils.isPlaying.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        isServiceStarted = true
        notificationDismissedByUser = false
    }

    private fun updateNotification(isPlaying: Boolean) {
        if (!isServiceStarted) return
        if (notificationDismissedByUser && !isPlaying) return
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(isPlaying))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // MediaSession
    // ─────────────────────────────────────────────────────────────────────────

    private fun initMediaSession() {
        mediaSession = MediaSessionCompat(this, "AudioPlaybackService").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    val deviceId = GlobalUtils.getCurrentDeviceId() ?: return
                    serviceScope.launch {
                        withTimeoutOrNull(5000L) {
                            PlayerController.togglePlayPause(deviceId, applicationContext)
                        } ?: Log.e(TAG, "togglePlayPause timed out")
                    }
                }
                override fun onPause() {
                    val deviceId = GlobalUtils.getCurrentDeviceId() ?: return
                    serviceScope.launch {
                        PlayerController.togglePlayPause(deviceId, applicationContext)
                    }
                }
                override fun onStop()   { handleStop() }
                override fun onSkipToNext() {
                    val deviceId = GlobalUtils.getCurrentDeviceId() ?: return
                    serviceScope.launch {
                        PlayerController.playNext(deviceId, applicationContext)
                    }
                }
                override fun onSkipToPrevious() {
                    val deviceId = GlobalUtils.getCurrentDeviceId() ?: return
                    serviceScope.launch {
                        PlayerController.playPrevious(deviceId, applicationContext)
                    }
                }
                override fun onSeekTo(pos: Long) {
                    // Перемотка из шторки / lock screen / Bluetooth
                    PlayerController.seekTo(pos)
                    // Немедленно обновляем PlaybackState чтобы позиция
                    // в шторке не прыгала обратно до следующего тика (1 сек)
                    updateMediaSessionState(GlobalUtils.isPlaying.value)
                }
            })
        }
        syncVolumeModeWithDevice()
        mediaSession.isActive = true
    }

    private fun updateMediaSessionMetadata(
        trackPath: String?,
        coverPath: String?,
        title: String,
        artist: String,
        durationMs: Long
    ) {
        val sameArtworkSource = (trackPath == lastKnownTrackPath && coverPath == lastKnownCoverPath)
        if (!sameArtworkSource) {
            lastLoadedCoverBitmap = null
        }
        lastKnownTrackPath = trackPath
        lastKnownCoverPath = coverPath
        lastKnownTitle = title
        lastKnownArtist = artist
        lastKnownDurationMs = durationMs

        val builder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
            .putLong(
                MediaMetadataCompat.METADATA_KEY_DURATION,
                if (durationMs > 0) durationMs else -1L
            )
        if (sameArtworkSource && lastLoadedCoverBitmap != null) {
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, lastLoadedCoverBitmap)
            mediaSession.setMetadata(builder.build())
            return
        }

        // Push text metadata synchronously first so lockscreen immediately has title & artist
        mediaSession.setMetadata(builder.build())

        metadataCoverJob?.cancel()
        metadataCoverJob = serviceScope.launch {
            val coverBitmap = kotlinx.coroutines.withContext(Dispatchers.IO) {
                try {
                    if (trackPath != null) {
                        ImageUtils.getCoverBitmap(
                            applicationContext,
                            trackPath,
                            coverPath
                        )
                    } else null
                } catch (_: Exception) { null }
            }

            if (coverBitmap != null) {
                lastLoadedCoverBitmap = coverBitmap
                mediaSession.setMetadata(
                    MediaMetadataCompat.Builder()
                        .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                        .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
                        .putLong(
                            MediaMetadataCompat.METADATA_KEY_DURATION,
                            if (durationMs > 0) durationMs else -1L
                        )
                        .putBitmap(MediaMetadataCompat.METADATA_KEY_ART, coverBitmap)
                        .build()
                )
            }
        }
    }

    /**
     * Текущая позиция в треке. Делегируем в GlobalUtils — там единственный
     * источник правды (учитывает startPositionMs + elapsedRealtime).
     */
    private fun currentPositionMs(): Long = GlobalUtils.getCurrentPositionMs()

    private fun startPositionUpdateLoop() {
        positionUpdateJob?.cancel()
        notificationCheckTick = 0
        positionUpdateJob = serviceScope.launch {
            while (isActive) {
                // 500 мс вместо 1000 — позиция в шторке/lock screen обновляется плавнее
                val playing = GlobalUtils.isPlaying.value
                updateMediaSessionState(playing)

                // Периодически проверяем, не было ли уведомление смахнуто на экране блокировки во время воспроизведения
                notificationCheckTick++
                if (playing && isServiceStarted && notificationCheckTick >= 4) {
                    notificationCheckTick = 0
                    if ((notificationDismissedByUser || !isNotificationPresent()) &&
                        restoreNotificationJob?.isActive != true
                    ) {
                        recreateMediaSessionAndRestoreNotification()
                    }
                }

                delay(500L)
            }
        }
    }

    private fun updateMediaSessionState(
        isPlaying: Boolean,
        positionMs: Long = currentPositionMs()
    ) {
        val state   = if (isPlaying) PlaybackStateCompat.STATE_PLAYING
        else           PlaybackStateCompat.STATE_PAUSED
        val baseActions = PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
        val actions = if (currentTrackDurationMs > 0L) {
            baseActions or PlaybackStateCompat.ACTION_SEEK_TO
        } else {
            baseActions
        }

        val playbackSpeed = if (isPlaying) 1.0f else 0.0f
        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setState(state, positionMs, playbackSpeed, SystemClock.elapsedRealtime())
                .setActions(actions)
                .build()
        )
    }
}