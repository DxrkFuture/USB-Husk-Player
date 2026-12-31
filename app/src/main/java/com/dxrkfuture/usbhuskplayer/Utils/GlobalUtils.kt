package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.annotation.StringRes
import com.dxrkfuture.usbhuskplayer.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import android.widget.Toast
import kotlinx.coroutines.Job
import android.os.SystemClock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlin.coroutines.cancellation.CancellationException

data class AudioDevice(
    val name: String,
    val id: String,
    val description: String,
    val vendorId: Int = 0,
    val productId: Int = 0,
    val isAudioDevice: Boolean = true
)

data class AudioFile(
    val name: String,
    val path: String,
    val extension: String,
    val lastModified: Long = 0,
    val metadata: Map<String, String> = emptyMap()
)

data class AudioFormat(
    val rate: Int,
    val channels: Int,
    val bits: Int,
    val format: String
)

data class PlaybackState(
    val currentFilePath: String,
    val playbackPosition: Long,
    val isPlaying: Boolean
)

object GlobalUtils {
    private const val TAG = "GlobalUtils"
    private lateinit var database: AppDatabase
    private lateinit var appContext: Context

    fun getLocalizedString(@StringRes resId: Int): String? =
        if (::appContext.isInitialized) AppLanguageManager.getString(appContext, resId) else null

    fun getAppContextOrNull(): Context? =
        if (::appContext.isInitialized) appContext else null

    @Volatile private var playbackJob: Job? = null
    @Volatile private var currentPlaybackState: PlaybackState? = null
    private val playbackMutex = Mutex()

    @Volatile private var activeUsbConnection: android.hardware.usb.UsbDeviceConnection? = null
    @Volatile private var activeUsbDeviceId: String? = null

    fun updateActiveDeviceId(deviceId: String) {
        _selectedDeviceId.value = deviceId
        activeUsbDeviceId = deviceId
    }

    private val _selectedDeviceId = MutableStateFlow<String>("")
    val selectedDeviceId: StateFlow<String> = _selectedDeviceId.asStateFlow()

    private val _isUsbDetached = MutableStateFlow(false)
    val isUsbDetached: StateFlow<Boolean> = _isUsbDetached.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    @Volatile var onPlaybackCompleted: (() -> Unit)? = null
    @Volatile var onUsbConnectionStateChanged: (() -> Unit)? = null
    @Volatile var pendingPlayAfterUsbPermission: Boolean = false

    /**
     * Fired whenever playback position/state must be pushed to the system
     * (notification / MediaSession) immediately — on pause and on seek.
     */
    @Volatile var onPlaybackStateSync: ((isPlaying: Boolean, positionMs: Long) -> Unit)? = null

    private val playbackThread = java.util.concurrent.Executors
        .newSingleThreadExecutor { r ->
            Thread(r, "HuskAudioThread").also { it.priority = Thread.MAX_PRIORITY }
        }
    private val playbackDispatcher = playbackThread.asCoroutineDispatcher()
    private val playbackScope = CoroutineScope(SupervisorJob() + playbackDispatcher)

    // Один общий IO/Main scope на весь объект вместо создания нового
    // CoroutineScope(...) при каждом изменении громкости/буфера/позиции.
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile private var nativePlayer: NativeAudioPlayer? = null

    private const val DB_INSERT_BATCH_SIZE = 32
    private const val PROGRESS_THROTTLE_MS = 35L // ~28 обновлений/сек — плавно в реальном времени
    const val SYSTEM_AUDIO_DEVICE_ID = "android_system"

    private val librarySyncMutex = Mutex()

    fun isLibrarySyncInProgress(): Boolean = librarySyncMutex.isLocked

    private var currentVolumePercent: Int = 80

    @Volatile private var playbackStartPositionMs: Long = 0L
    @Volatile private var playbackStartElapsedMs: Long  = 0L

    // android.util.LruCache синхронизирован внутри — безопасен при доступе
    // из UI, IO и AudioPlaybackService одновременно (в отличие от LinkedHashMap).
    private val metadataCache = android.util.LruCache<String, AudioMetadataEntity>(100)

    fun initDatabase(context: Context) {
        appContext = context.applicationContext
        database = AppDatabase.getDatabase(context.applicationContext)
        com.dxrkfuture.usbhuskplayer.streaming.StreamPlaybackRegistry.init(appContext)
    }

    suspend fun loadSavedSettings() = withContext(Dispatchers.IO) {
        val savedVol = database.SettingsDao().get(SettingsDao.KEY_VOLUME)?.value?.toIntOrNull()
        if (savedVol != null) {
            val clamped = savedVol.coerceIn(0, 200)
            currentVolumePercent = clamped
            NativeAudioPlayer.nativeSetFilterVolume(clamped)
            logDebug("Restored saved volume from DB: $clamped%")
        } else {
            // Первый запуск: НЕ копируем STREAM_MUSIC из системы — Android часто
            // выставляет его очень низко для USB-донгла (-25..-35 dB на UAC2),
            // из-за чего плеер стартует тихо и не реагирует на «громкость +».
            val initial = SettingsDao.DEFAULT_VOLUME
            currentVolumePercent = initial
            NativeAudioPlayer.nativeSetFilterVolume(initial)
            logDebug("No saved volume — using default ${initial}% (bit-perfect unity)")
        }

        val settings = database.appSettingsDao().getSettings()
        if (!settings?.deviceId.isNullOrBlank()) {
            _selectedDeviceId.value = settings!!.deviceId
            activeUsbDeviceId = settings.deviceId
        }
        val savedBufferMs = database.appSettingsDao().getBufferSize()
        if (savedBufferMs != null && savedBufferMs > 0) {
            NativeAudioPlayer.nativeSetBufferMs(savedBufferMs)
            logDebug("Buffer duration loaded: ${savedBufferMs} ms")
        }
    }

    fun clearMetadataCache() {
        metadataCache.evictAll()
    }

    fun resetRuntimeState() {
        _selectedDeviceId.value = ""
        _isUsbDetached.value = false
        activeUsbDeviceId = null
        currentPlaybackState = null
        playbackStartPositionMs = 0L
        playbackStartElapsedMs = 0L
        metadataCache.evictAll()
        currentVolumePercent = SettingsDao.DEFAULT_VOLUME
        try {
            NativeAudioPlayer.nativeSetFilterVolume(SettingsDao.DEFAULT_VOLUME)
            NativeAudioPlayer.nativeSetBufferMs(1000)
        } catch (_: Exception) {}
    }

    fun getAudioDevices(): List<AudioDevice> = runBlocking {
        withContext(Dispatchers.IO) {
            if (!::appContext.isInitialized) return@withContext emptyList()
            val devices = mutableListOf<AudioDevice>()
            try {
                val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
                val usbDeviceList = usbManager.deviceList
                logDebug("Found ${usbDeviceList.size} USB devices")
                usbDeviceList.forEach { (_, usbDevice) ->
                    if (isUsbAudioDevice(usbDevice)) {
                        val deviceName = getUsbDeviceName(usbDevice)
                        val deviceId = "usb_${usbDevice.vendorId.toString(16)}_${usbDevice.productId.toString(16)}"
                        devices.add(
                            AudioDevice(
                                name = deviceName,
                                id = deviceId,
                                description = "USB Audio Device",
                                vendorId = usbDevice.vendorId,
                                productId = usbDevice.productId,
                                isAudioDevice = true
                            )
                        )
                        logDebug("Real USB device found: $deviceName")
                    }
                }
                devices.add(
                    AudioDevice(
                        name = getLocalizedString(R.string.device_system_name) ?: "Speakers / Bluetooth",
                        id = SYSTEM_AUDIO_DEVICE_ID,
                        description = getLocalizedString(R.string.device_system_full_desc)
                            ?: "Normal mode · Android system output",
                        isAudioDevice = false
                    )
                )
            } catch (e: Exception) {
                logError("Error getting USB devices", e)
            }
            return@withContext devices
        }
    }

    private fun getUsbDeviceName(usbDevice: UsbDevice): String {
        return try {
            val manufacturer = usbDevice.manufacturerName
                ?: (getLocalizedString(R.string.device_usb_unknown) ?: "Unknown")
            val product = usbDevice.productName
                ?: (getLocalizedString(R.string.device_usb_generic) ?: "USB Device")
            "$manufacturer $product"
        } catch (e: Exception) {
            "USB Device (VID: ${usbDevice.vendorId}, PID: ${usbDevice.productId})"
        }
    }

    private fun isUsbAudioDevice(usbDevice: UsbDevice): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                if (usbDevice.deviceClass == 1) return true
                for (i in 0 until usbDevice.interfaceCount) {
                    val usbInterface = usbDevice.getInterface(i)
                    if (usbInterface.interfaceClass == 1) return true
                }
            }
            val deviceName = usbDevice.deviceName?.lowercase() ?: ""
            val manufacturer = usbDevice.manufacturerName?.lowercase() ?: ""
            val product = usbDevice.productName?.lowercase() ?: ""
            val audioKeywords = listOf(
                "audio", "dac", "sound", "headphone", "headset",
                "speaker", "microphone", "mic", "usb audio", "usb sound"
            )
            if (audioKeywords.any { keyword ->
                    deviceName.contains(keyword) ||
                            manufacturer.contains(keyword) ||
                            product.contains(keyword)
                }) return true

            val knownAudioDevices = mapOf(0x1234 to listOf(0x5678))
            knownAudioDevices[usbDevice.vendorId]?.contains(usbDevice.productId) == true
        } catch (e: Exception) {
            logError("Error checking if USB device is audio", e)
            false
        }
    }

    private val SUPPORTED_LOCAL_AUDIO_EXTENSIONS = setOf(
        "mp3", "wav", "dsf", "dff", "flac", "ogg", "opus", "m4a", "aac", "alac", "ape", "wv", "aiff", "wma"
    )

    suspend fun getAudioFiles(musicFolder: String): List<AudioFile> = withContext(Dispatchers.IO) {
        val audioFiles = mutableListOf<AudioFile>()
        try {
            logDebug("Getting audio files from path: $musicFolder")
            val folder = File(musicFolder)
            if (folder.exists() && folder.isDirectory) {
                audioFiles.addAll(getAudioFilesFromPath(musicFolder, SUPPORTED_LOCAL_AUDIO_EXTENSIONS))
            } else {
                logError("Folder does not exist or is not a directory: $musicFolder")
            }
        } catch (e: Exception) {
            logError("Error in getAudioFiles", e)
        }
        return@withContext audioFiles.sortedBy { it.name.lowercase() }
    }

    /**
     * Удаляет из БД записи, которых больше нет ни в одной из просканированных
     * папок, сохраняя треки временно недоступных (отмонтированных) папок.
     */
    suspend fun cleanupOrphanedTracks(
        validPaths: List<String>,
        unmountedRoots: List<String> = emptyList()
    ) = withContext(Dispatchers.IO) {
        if (validPaths.isEmpty() && unmountedRoots.isNotEmpty()) return@withContext
        val dao = database.audioMetadataDao()
        val validSet = validPaths.toHashSet()
        val toDelete = dao.getAllPaths().filterNot { path ->
            shouldKeepTrackOnCleanup(path, validSet, unmountedRoots)
        }
        if (toDelete.isEmpty()) return@withContext
        toDelete.chunked(500).forEach { chunk ->
            dao.deleteByPaths(chunk)
        }
    }

    private suspend fun getAudioFilesFromPath(
        musicFolder: String,
        supportedExtensions: Set<String>
    ): List<AudioFile> {
        val audioFiles = mutableListOf<AudioFile>()
        try {
            scanFileDirectory(File(musicFolder), supportedExtensions, audioFiles)
        } catch (e: Exception) {
            logError("Error scanning file directory", e)
        }
        return audioFiles
    }

    private fun scanFileDirectory(
        directory: File,
        supportedExtensions: Set<String>,
        audioFiles: MutableList<AudioFile>
    ) {
        try {
            val files = directory.listFiles() ?: return
            for (file in files) {
                if (file.isDirectory) {
                    scanFileDirectory(file, supportedExtensions, audioFiles)
                } else {
                    val extension = file.extension.lowercase()
                    if (extension in supportedExtensions) {
                        audioFiles.add(
                            AudioFile(
                                name = file.nameWithoutExtension,
                                path = file.absolutePath,
                                extension = extension,
                                lastModified = file.lastModified()
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            logError("Error scanning file directory: ${directory.path}", e)
        }
    }

    suspend fun scanMusicLibraryOptimized(
        musicFolder: String,
        onProgress: (current: Int, total: Int) -> Unit,
        onBatchProcessed: (List<AudioFile>) -> Unit,
        coroutineScope: CoroutineScope? = null
    ) = scanMusicLibraries(
        musicFolders = listOf(musicFolder),
        onProgress = { cur, total, _ -> onProgress(cur, total) },
        onBatchProcessed = onBatchProcessed,
        coroutineScope = coroutineScope
    )

    /**
     * Многопоточное сканирование списка папок с единым счётчиком прогресса,
     * пакетной записью в БД и обновлением прогресса в реальном времени.
     */
    suspend fun scanMusicLibraries(
        musicFolders: List<String>,
        onProgress: (current: Int, total: Int, currentFolder: String) -> Unit,
        onBatchProcessed: (List<AudioFile>) -> Unit = {},
        coroutineScope: CoroutineScope? = null
    ): List<String> = withContext(Dispatchers.IO) {
        try {
            val allFilesWithFolder = mutableListOf<Pair<String, AudioFile>>()
            for (folder in musicFolders) {
                if (!isActive || coroutineScope?.isActive == false) throw CancellationException()
                val files = getAudioFiles(folder)
                files.forEach { allFilesWithFolder.add(folder to it) }
            }

            val totalFiles = allFilesWithFolder.size
            if (totalFiles == 0) {
                withContext(Dispatchers.Main) {
                    onProgress(0, 0, musicFolders.firstOrNull().orEmpty())
                }
                return@withContext emptyList()
            }

            withContext(Dispatchers.Main) {
                onProgress(0, totalFiles, allFilesWithFolder.first().first)
            }

            // 1 запрос к БД вместо N запросов: получаем уже актуальные треки
            val existingTimestamps = database.audioMetadataDao()
                .getAllPathAndLastModified()
                .associate { it.path to it.lastModified }

            val processedCount = AtomicInteger(0)
            val lastEmitTimeMs = AtomicLong(0L)

            val pendingBatch = mutableListOf<AudioMetadataEntity>()
            val pendingFiles = mutableListOf<AudioFile>()
            val batchMutex = Mutex()

            // Ограничиваем параллелизм (2..6 потоков), чтобы не упереться в RAM/I/O
            val concurrency = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            val semaphore = Semaphore(concurrency)

            suspend fun reportProgress(folder: String, force: Boolean = false) {
                val cur = processedCount.get()
                val now = SystemClock.elapsedRealtime()
                val prev = lastEmitTimeMs.get()
                if (force || cur == totalFiles ||
                    (now - prev >= PROGRESS_THROTTLE_MS && lastEmitTimeMs.compareAndSet(prev, now))
                ) {
                    withContext(Dispatchers.Main) {
                        onProgress(cur, totalFiles, folder)
                    }
                }
            }

            kotlinx.coroutines.coroutineScope {
                allFilesWithFolder.map { (folder, audioFile) ->
                    async(Dispatchers.IO) {
                        if (!isActive || coroutineScope?.isActive == false) return@async
                        semaphore.withPermit {
                            if (!isActive || coroutineScope?.isActive == false) return@withPermit
                            try {
                                val file = File(audioFile.path)
                                if (!file.exists() || !file.isFile || !file.canRead() || file.length() == 0L) {
                                    return@withPermit
                                }

                                val lastModified = file.lastModified()
                                // Быстрый пропуск неизменившихся файлов без обращения к C++/SQLite
                                if (existingTimestamps[audioFile.path] == lastModified) {
                                    return@withPermit
                                }

                                val metadata = extractMetadataForFile(audioFile, file, lastModified)

                                var toInsert: List<AudioMetadataEntity>? = null
                                var batchFiles: List<AudioFile>? = null
                                batchMutex.withLock {
                                    pendingBatch.add(metadata)
                                    pendingFiles.add(audioFile)
                                    if (pendingBatch.size >= DB_INSERT_BATCH_SIZE) {
                                        toInsert = pendingBatch.toList()
                                        batchFiles = pendingFiles.toList()
                                        pendingBatch.clear()
                                        pendingFiles.clear()
                                    }
                                }

                                toInsert?.let { entities ->
                                    database.audioMetadataDao().insertAll(entities)
                                    batchFiles?.let(onBatchProcessed)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                logError("Ошибка обработки файла: ${audioFile.name}", e)
                            } finally {
                                processedCount.incrementAndGet()
                                reportProgress(folder)
                            }
                        }
                    }
                }.awaitAll()
            }

            // Финальный сброс оставшегося батча в БД
            val remainingEntities = batchMutex.withLock {
                val copy = pendingBatch.toList()
                pendingBatch.clear()
                copy
            }
            val remainingFiles = batchMutex.withLock {
                val copy = pendingFiles.toList()
                pendingFiles.clear()
                copy
            }
            if (remainingEntities.isNotEmpty()) {
                database.audioMetadataDao().insertAll(remainingEntities)
                onBatchProcessed(remainingFiles)
            }

            withContext(Dispatchers.Main) {
                onProgress(totalFiles, totalFiles, musicFolders.lastOrNull().orEmpty())
            }
            logDebug("Сканирование завершено. Обработано: $totalFiles файлов (потоков: $concurrency)")
            return@withContext allFilesWithFolder.map { it.second.path }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("Ошибка в сканировании", e)
            throw e
        }
    }

    /**
     * Анализирует громкость (libebur128) для новых или изменённых локальных треков,
     * у которых ещё нет сохранённого значения ReplayGain в БД, без модификации файлов.
     */
    suspend fun analyzePendingReplayGain(
        allowedPaths: Set<String>? = null,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> },
        coroutineScope: CoroutineScope? = null
    ) = withContext(Dispatchers.IO) {
        if (!::database.isInitialized) return@withContext
        val missingPaths = database.audioMetadataDao().getPathsMissingReplayGain()
        val pendingPaths = ReplayGainUtils.filterPendingAnalysisPaths(missingPaths, allowedPaths)
        val total = pendingPaths.size
        if (total == 0) return@withContext

        onProgress(0, total)
        val processedCount = AtomicInteger(0)
        val lastEmitTimeMs = AtomicLong(0L)
        val semaphore = Semaphore(2)
        val dao = database.audioMetadataDao()

        kotlinx.coroutines.coroutineScope {
            pendingPaths.map { path ->
                async(Dispatchers.IO) {
                    if (!isActive || coroutineScope?.isActive == false) return@async
                    semaphore.withPermit {
                        if (!isActive || coroutineScope?.isActive == false) return@withPermit
                        try {
                            val file = File(path)
                            if (file.exists() && file.isFile && file.canRead() && file.length() > 0L) {
                                val analyzed = ReplayGainUtils.parseNativeAnalysis(
                                    NativeAudioPlayer.nativeAnalyzeReplayGain(path)
                                )
                                if (analyzed != null) {
                                    dao.updateReplayGain(
                                        path = path,
                                        gainDb = analyzed.gainDb,
                                        peak = analyzed.peak,
                                        lufs = analyzed.lufs,
                                        bpm = analyzed.bpm,
                                        lra = analyzed.loudnessRange,
                                        bass = analyzed.bassRatio,
                                        mid = analyzed.midRatio,
                                        high = analyzed.highRatio,
                                        crest = analyzed.crestDb
                                    )
                                    metadataCache.remove(path)
                                    if (currentPlaybackState?.currentFilePath == path) {
                                        NativeAudioPlayer.nativeSetFallbackReplayGain(
                                            hasGain = true,
                                            trackGainDb = analyzed.gainDb,
                                            trackPeak = analyzed.peak
                                        )
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logError("ReplayGain analysis failed for: $path", e)
                        } finally {
                            val cur = processedCount.incrementAndGet()
                            val now = SystemClock.elapsedRealtime()
                            val prev = lastEmitTimeMs.get()
                            if (cur == total ||
                                (now - prev >= PROGRESS_THROTTLE_MS && lastEmitTimeMs.compareAndSet(prev, now))
                            ) {
                                onProgress(cur, total)
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        logDebug("ReplayGain (libebur128) analyzed: $total tracks")
    }

    /**
     * Полный цикл синхронизации медиатеки: поиск новых/изменённых файлов, очистка
     * отсутствующих, обновление состояния плеера и фоновый расчёт ReplayGain в БД.
     */
    suspend fun syncMusicFoldersWithReplayGain(
        context: Context,
        musicFolders: List<String>,
        onMetadataProgress: (current: Int, total: Int, currentFolder: String) -> Unit = { _, _, _ -> },
        onReplayGainProgress: (current: Int, total: Int) -> Unit = { _, _ -> },
        coroutineScope: CoroutineScope? = null
    ) = librarySyncMutex.withLock {
        val cleanFolders = musicFolders.filter { it.isNotBlank() }.distinct()
        if (cleanFolders.isEmpty()) return@withLock

        val (accessibleFolders, unmountedFolders) = cleanFolders.partition { folderPath ->
            val dir = File(folderPath)
            dir.exists() && dir.isDirectory && dir.canRead()
        }
        val scannedPaths = if (accessibleFolders.isNotEmpty()) {
            scanMusicLibraries(
                musicFolders = accessibleFolders,
                onProgress = onMetadataProgress,
                coroutineScope = coroutineScope
            )
        } else {
            emptyList()
        }
        cleanupOrphanedTracks(scannedPaths, unmountedFolders)
        cleanupOrphanedCovers()
        PlayerController.restoreFromDb(context.applicationContext, forceRefresh = true)

        analyzePendingReplayGain(
            allowedPaths = scannedPaths.toHashSet(),
            onProgress = onReplayGainProgress,
            coroutineScope = coroutineScope
        )
    }

    suspend fun syncSavedLibraries(context: Context) {
        val appCtx = context.applicationContext
        if (!::database.isInitialized) initDatabase(appCtx)
        val folders = withContext(Dispatchers.IO) {
            database.musicFolderDao().getAll().map { it.path }.filter { it.isNotBlank() }
        }
        if (folders.isEmpty()) return
        syncMusicFoldersWithReplayGain(appCtx, folders)
    }

    private data class BasicAudioMetadata(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val sampleRate: Int = 44100,
        val channels: Int = 2,
        val bitDepth: Int = 16,
        val format: String = "Unknown",
        val durationMs: Long = 0
    )

    suspend fun getAudioMetadataNative(filePath: String): Map<String, Any>? = withContext(Dispatchers.IO) {
        return@withContext try {
            withTimeoutOrNull(5000L) {
                try {
                    val metadata = NativeAudioPlayer.nativeGetMetadata(filePath)
                    if (metadata != null) {
                        logDebug("Got native metadata for: $filePath")
                        val coverData = metadata["coverData"] as? ByteArray
                        val result = mutableMapOf<String, Any>()
                        metadata.entries.forEach { entry ->
                            when {
                                entry.key == "coverData" -> { /* handled below */ }
                                entry.key == "durationMs" && entry.value is Long -> result[entry.key] = entry.value
                                entry.value is Int -> result[entry.key] = (entry.value as Int).toLong()
                                entry.value is String -> result[entry.key] = entry.value
                                else -> result[entry.key] = entry.value.toString()
                            }
                        }
                        if (coverData != null && coverData.isNotEmpty()) {
                            result["coverData"] = coverData
                            result["coverMimeType"] = metadata["coverMimeType"] as? String ?: ""
                        }
                        result
                    } else null
                } catch (e: Exception) {
                    logError("Error getting native metadata for $filePath", e)
                    null
                }
            }
        } catch (e: TimeoutCancellationException) {
            logError("Timeout getting metadata for $filePath", e)
            null
        } catch (e: Exception) {
            logError("Unexpected error getting metadata for $filePath", e)
            null
        }
    }

    private suspend fun extractMetadataForFile(
        audioFile: AudioFile,
        file: File,
        lastModified: Long
    ): AudioMetadataEntity {
        val nativeMetadata = getAudioMetadataNative(audioFile.path)

        val title = (nativeMetadata?.get("title") as? String)?.takeIf { it.isNotBlank() }
            ?: file.nameWithoutExtension
        val artist = (nativeMetadata?.get("artist") as? String)?.takeIf { it.isNotBlank() }
            ?: "Unknown Artist"
        val album = (nativeMetadata?.get("album") as? String)?.takeIf { it.isNotBlank() }
            ?: "Unknown Album"
        val genre = nativeMetadata?.get("genre") as? String ?: ""
        val year = (nativeMetadata?.get("year") as? String)?.take(4)?.toIntOrNull() ?: 0
        val track = (nativeMetadata?.get("track") as? String)?.substringBefore('/')?.toIntOrNull() ?: 0
        val disc = (nativeMetadata?.get("disc") as? String)?.substringBefore('/')?.toIntOrNull() ?: 0
        val comment = nativeMetadata?.get("comment") as? String ?: ""
        val composer = nativeMetadata?.get("composer") as? String ?: ""
        val albumArtist = nativeMetadata?.get("album_artist") as? String ?: ""
        val isrc = nativeMetadata?.get("isrc") as? String ?: ""
        val encoder = nativeMetadata?.get("encoder") as? String ?: ""
        val mood = nativeMetadata?.get("mood") as? String ?: ""
        val lyrics = nativeMetadata?.get("lyrics") as? String ?: ""

        val sampleRate = (nativeMetadata?.get("sampleRate") as? Long)?.toInt() ?: 44100
        val channels = (nativeMetadata?.get("channels") as? Long)?.toInt() ?: 2
        val bitDepth = (nativeMetadata?.get("bitDepth") as? Long)?.toInt() ?: 16
        val duration = (nativeMetadata?.get("durationMs") as? Long) ?: 0L
        val bitRate = (nativeMetadata?.get("bitRate") as? Long) ?: 0L
        val codec = nativeMetadata?.get("codec") as? String ?: "Unknown"
        val format = nativeMetadata?.get("format") as? String ?: "S16_LE"
        val fileSize = (nativeMetadata?.get("fileSize") as? Long) ?: file.length()

        var coverPath: String? = null
        var coverMimeType: String? = null
        var coverWidth = 0
        var coverHeight = 0

        // scanFile() в C++ уже проверил TagLib и FFmpeg — повторно открывать файл не нужно
        val coverData = nativeMetadata?.get("coverData") as? ByteArray
        if (coverData != null && coverData.isNotEmpty()) {
            coverPath = CoverFileManager.saveCoverFromBytes(
                context = appContext,
                audioPath = audioFile.path,
                imageBytes = coverData,
                mimeType = nativeMetadata["coverMimeType"] as? String
            )
            coverMimeType = nativeMetadata["coverMimeType"] as? String ?: "image/jpeg"
            coverWidth = (nativeMetadata["coverWidth"] as? Long)?.toInt() ?: 0
            coverHeight = (nativeMetadata["coverHeight"] as? Long)?.toInt() ?: 0
        }

        val safeSampleRate = if (sampleRate in 1..384000) sampleRate else 44100
        val safeChannels = if (channels in 1..8) channels else 2
        val safeBitDepth = if (bitDepth in 1..32) bitDepth else 16

        return AudioMetadataEntity(
            path = audioFile.path,
            title = title, artist = artist, album = album,
            genre = genre, year = year, track = track, disc = disc,
            composer = composer, comment = comment,
            albumArtist = albumArtist, isrc = isrc, encoder = encoder,
            mood = mood, lyrics = lyrics,
            sampleRate = safeSampleRate, channels = safeChannels,
            bitsPerSample = safeBitDepth, format = format,
            duration = duration, bitRate = bitRate, codec = codec,
            lastModified = lastModified, fileSize = fileSize,
            coverPath = coverPath, coverMimeType = coverMimeType,
            coverWidth = coverWidth, coverHeight = coverHeight
        )
    }

    private suspend fun getOrCreateMetadata(audioFile: AudioFile): AudioMetadataEntity {
        if (com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl(audioFile.path)) {
            val sr = audioFile.metadata["sampleRate"]?.toIntOrNull() ?: 0
            val ch = audioFile.metadata["channels"]?.toIntOrNull() ?: 2
            val bits = audioFile.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
            val dur = audioFile.metadata["duration"]?.toLongOrNull() ?: 0L
            val br = audioFile.metadata["bitRate"]?.toLongOrNull() ?: 0L
            return AudioMetadataEntity(
                path = audioFile.path,
                title = audioFile.metadata["title"]?.ifBlank { null } ?: audioFile.name,
                artist = audioFile.metadata["artist"]?.ifBlank { null }
                    ?: (getLocalizedString(R.string.streaming_label) ?: "Streaming"),
                album = audioFile.metadata["album"].orEmpty(),
                sampleRate = sr,
                channels = ch,
                bitsPerSample = bits,
                format = audioFile.metadata["codec"] ?: audioFile.extension.uppercase(),
                duration = dur,
                bitRate = br,
                codec = audioFile.metadata["codec"] ?: audioFile.extension.uppercase(),
                coverPath = audioFile.metadata["coverPath"]
            )
        }
        return withContext(Dispatchers.IO) {
            val file = File(audioFile.path)
            val lastModified = file.lastModified()

            database.audioMetadataDao().getMetadata(audioFile.path)?.takeIf {
                it.lastModified == lastModified
            } ?: run {
                logDebug("Getting metadata for: ${audioFile.name}")
                val metadata = extractMetadataForFile(audioFile, file, lastModified)
                database.audioMetadataDao().insert(metadata)
                metadata
            }
        }
    }

    suspend fun cleanupOrphanedCovers() = withContext(Dispatchers.IO) {
        try {
            val allMetadata = database.audioMetadataDao().getAllAudioFilesByName()
            val validPaths = allMetadata.map { it.path }
            val deletedCount = CoverFileManager.cleanupOrphanedCovers(appContext, validPaths)
            logDebug("Cleaned up $deletedCount orphaned cover files")
        } catch (e: Exception) {
            logError("Error cleaning up orphaned covers", e)
        }
    }

    suspend fun setPlayingState(playing: Boolean) {
        try {
            withContext(Dispatchers.Main) { _isPlaying.value = playing }
        } catch (e: Exception) {
            logError("Error in setPlayingState", e)
        }
    }

    fun syncVolumeFromSystem(context: Context = appContext) {
        try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            val current = audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            val max = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            var pct = ((current * 100f) / max).toInt().coerceIn(0, 100)
            if (pct <= 0) {
                // Защита от нулевого старта: если системная громкость на нуле, ставим безопасные 50%
                pct = 50
            }
            setFilterVolume(pct)
            logDebug("Synced initial volume from system: $pct%")
        } catch (e: Exception) {
            logError("Failed to read system volume", e)
            setFilterVolume(70)
        }
    }

    private suspend fun savePlaybackStateToDatabase(
        filePath: String?,
        position: Long,
        isPlaying: Boolean
    ) = withContext(Dispatchers.IO) {
        try {
            if (::database.isInitialized) {
                val state = PlaybackStateEntity(
                    id = 0,
                    currentFilePath = filePath,
                    playbackPosition = position,
                    isPlaying = isPlaying,
                    lastUpdated = System.currentTimeMillis()
                )
                database.playbackStateDao().saveState(state)
            }
        } catch (e: Exception) {
            logError("Failed to save playback state to DB", e)
        }
    }

    suspend fun playAudioFile(
        audioFile: AudioFile,
        deviceId: String,
        startPositionMs: Long = 0,
        context: Context
    ): Boolean = playbackMutex.withLock {
        try {
            logDebug("=== STARTING PLAYBACK ===")
            logDebug("Request: file=${com.dxrkfuture.usbhuskplayer.streaming.redactUrlForLog(audioFile.path)}, startPositionMs=$startPositionMs, deviceId=$deviceId")

            // FIX: previously the old playbackJob (running on playbackDispatcher, outside
            // this mutex) could still be mid-call inside nativeDecodeAndPlay() while the
            // code below reassigns nativePlayer and calls nativeInit() for the new track.
            // nativeInit() replaces g_decoder/g_output on the C++ side, and
            // nativeDecodeAndPlay() is NOT guarded by g_native_mutex — so the old loop could
            // dereference a decoder/output that's being freed out from under it. This is the
            // same use-after-free pattern documented in the native SIGSEGV fixes, just
            // reachable from the normal "play a different track" path instead of a bypassed
            // Kotlin mutex. stopPlaybackInternal() cancels AND joins the old coroutine, so by
            // the time we proceed, no native call from the previous track can still be in
            // flight. Safe to call directly (not via stopPlayback()) since we already hold
            // playbackMutex here and stopPlaybackInternal() doesn't try to re-acquire it.
            if (playbackJob?.isActive == true) {
                logDebug("Previous playback still active — stopping before switching tracks")
                stopPlaybackInternal()
            }

            var actualStartPosition = startPositionMs.coerceAtLeast(0L)
            val prevPath = currentPlaybackState?.currentFilePath
            if (prevPath != null && prevPath != audioFile.path) {
                actualStartPosition = 0L
                logDebug("New track detected, forcing startPositionMs=0")
            }

            currentPlaybackState = PlaybackState(audioFile.path, actualStartPosition, false)
            playbackStartPositionMs = actualStartPosition
            playbackStartElapsedMs = 0L
            _isPlaying.value = false

            val metadata = getOrCreateMetadata(audioFile)
            metadataCache.put(audioFile.path, metadata)

            val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
            var targetDeviceId = when {
                deviceId == SYSTEM_AUDIO_DEVICE_ID -> SYSTEM_AUDIO_DEVICE_ID
                deviceId.startsWith("usb_") -> deviceId
                else -> {
                    val firstUsb = usbManager.deviceList.values.find { isUsbAudioDevice(it) }
                    if (firstUsb != null) {
                        "usb_${firstUsb.vendorId.toString(16)}_${firstUsb.productId.toString(16)}"
                    } else {
                        SYSTEM_AUDIO_DEVICE_ID
                    }
                }
            }

            var openedNewUsb = false
            if (targetDeviceId.startsWith("usb_")) {
                _isUsbDetached.value = false
                val usbDevice = usbManager.deviceList.values.find {
                    "usb_${it.vendorId.toString(16)}_${it.productId.toString(16)}" == targetDeviceId
                }
                if (usbDevice == null) {
                    // ЦАП не подключён — мягко падаем в обычный режим, чтобы не оставлять без звука
                    targetDeviceId = SYSTEM_AUDIO_DEVICE_ID
                    updateActiveDeviceId(SYSTEM_AUDIO_DEVICE_ID)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            appContext,
                            getLocalizedString(R.string.device_usb_fallback_toast)
                                ?: "USB DAC not connected — switched to normal mode",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } else {
                    if (nativePlayer == null) nativePlayer = NativeAudioPlayer()

                    if (!usbManager.hasPermission(usbDevice)) {
                        logDebug("No USB permission, requesting for: ${usbDevice.deviceName}")
                        pendingPlayAfterUsbPermission = true
                        UsbAudioManager.requestPermission(usbDevice, appContext)
                        return@withLock false
                    }
                    pendingPlayAfterUsbPermission = false

                    val connection = if (activeUsbConnection != null && activeUsbDeviceId == targetDeviceId) {
                        activeUsbConnection!!
                    } else {
                        if (activeUsbDeviceId != null && activeUsbDeviceId != targetDeviceId) {
                            try { NativeAudioPlayer.nativeCleanup() } catch (_: Exception) {}
                        }
                        try { activeUsbConnection?.close() } catch (_: Exception) {}
                        activeUsbConnection = null
                        activeUsbDeviceId = null

                        val conn = usbManager.openDevice(usbDevice)
                        if (conn == null) {
                            logError("Failed to open UsbDeviceConnection for: $targetDeviceId")
                            return@withLock false
                        }
                        activeUsbConnection = conn
                        activeUsbDeviceId = targetDeviceId
                        openedNewUsb = true
                        conn
                    }

                    val fd = connection.fileDescriptor
                    if (fd <= 0) {
                        logError("Invalid USB file descriptor: fd=$fd")
                        if (openedNewUsb) {
                            closeActiveUsbConnection()
                        }
                        return@withLock false
                    }
                    nativePlayer!!.setUsbConnection(connection)
                    NativeAudioPlayer.nativeSetPendingUsbFd(fd)
                }
            }

            if (targetDeviceId == SYSTEM_AUDIO_DEVICE_ID) {
                // Если ранее был открыт USB ЦАП — освобождаем его и возвращаем snd-usb-audio ядру!
                if (activeUsbConnection != null || activeUsbDeviceId?.startsWith("usb_") == true) {
                    try { NativeAudioPlayer.nativeCleanup() } catch (_: Exception) {}
                    closeActiveUsbConnection()
                }
                _isUsbDetached.value = false
                updateActiveDeviceId(SYSTEM_AUDIO_DEVICE_ID)
                if (nativePlayer == null) nativePlayer = NativeAudioPlayer()
            }

            val isNetStream = com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl(audioFile.path)
            val fallbackGain = metadata.replayGainDb
            val fallbackPeak = metadata.replayGainPeak
            val hasFallbackGain = !isNetStream && fallbackGain != null && fallbackGain.isFinite()
            NativeAudioPlayer.nativeSetFallbackReplayGain(
                hasGain = hasFallbackGain,
                trackGainDb = if (hasFallbackGain) fallbackGain!! else 0f,
                trackPeak = if (hasFallbackGain && fallbackPeak != null && fallbackPeak.isFinite()) fallbackPeak else 0f
            )

            val reqStartPos = if (isNetStream && (metadata.duration <= 0L || audioFile.metadata["isLiveStream"] == "true")) {
                0L
            } else {
                actualStartPosition
            }

            val initialized = nativePlayer?.initialize(
                context = context,
                audioFile = audioFile,
                deviceId = targetDeviceId,
                targetSampleRate = metadata.sampleRate,
                targetChannels = metadata.channels,
                targetBitDepth = metadata.bitsPerSample,
                startPositionMs = reqStartPos
            ) ?: false

            if (!initialized) {
                logError("Failed to initialize native player for device: $targetDeviceId")
                NativeAudioPlayer.nativeSetPendingUsbFd(-1)
                if (openedNewUsb) {
                    try { NativeAudioPlayer.nativeCleanup() } catch (_: Exception) {}
                    closeActiveUsbConnection()
                }
                return@withLock false
            }

            if (isNetStream) {
                val pipe = getPipelineInfo()
                val liveRate = (pipe?.get("fileSampleRate") as? Number)?.toInt() ?: metadata.sampleRate
                val liveBits = (pipe?.get("fileBitDepth") as? Number)?.toInt() ?: metadata.bitsPerSample
                val liveCh = (pipe?.get("fileChannels") as? Number)?.toInt() ?: metadata.channels
                val pipeDur = (pipe?.get("durationMs") as? Number)?.toLong() ?: -1L
                val isLive = ((pipe?.get("isLive") as? Number)?.toInt() ?: 0) == 1 || pipeDur <= 0L
                val effectiveDur = if (pipeDur > 0L) pipeDur else metadata.duration
                val updatedMeta = metadata.copy(
                    sampleRate = if (liveRate > 0) liveRate else 44100,
                    bitsPerSample = if (liveBits > 0) liveBits else 16,
                    channels = if (liveCh > 0) liveCh else 2,
                    duration = effectiveDur
                )
                metadataCache.put(audioFile.path, updatedMeta)
                PlayerController.updateCurrentTrackAudioInfo(
                    path = audioFile.path,
                    sampleRate = updatedMeta.sampleRate,
                    channels = updatedMeta.channels,
                    bitDepth = updatedMeta.bitsPerSample,
                    durationMs = effectiveDur,
                    isLive = isLive && effectiveDur <= 0L
                )
            }

            if (targetDeviceId == SYSTEM_AUDIO_DEVICE_ID) {
                NativeAudioPlayer.nativeSetFilterVolume(100)
                DspChainManager.openSystemEffectSession(appContext)
            } else {
                DspChainManager.closeSystemEffectSession(appContext)
                NativeAudioPlayer.nativeSetFilterVolume(currentVolumePercent)
            }
            DspChainManager.syncForCurrentDevice(appContext, targetDeviceId)

            playbackJob = playbackScope.launch {
                val sessionStartElapsed = SystemClock.elapsedRealtime()
                var completedNaturally = false
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
                    playbackStartPositionMs = actualStartPosition
                    playbackStartElapsedMs = sessionStartElapsed
                    currentPlaybackState = PlaybackState(audioFile.path, actualStartPosition, true)
                    setPlayingState(true)

                    logDebug("Starting playback loop...")
                    while (isActive && isPlaying.value) {
                        val result = nativePlayer?.play(4096) ?: -1
                        when (result) {
                            0 -> { /* continue */ }
                            -2 -> {
                                logDebug("End of file (buffer drained cleanly)")
                                val duration = getCurrentTrackDurationMs()
                                if (duration > 0) {
                                    playbackStartPositionMs = duration
                                    playbackStartElapsedMs = 0L
                                }
                                completedNaturally = true
                                break
                            }
                            -4 -> { logDebug("Playback stopped"); break }
                            -1 -> { logDebug("nativePlayer is null"); break }
                            else -> break
                        }
                    }
                } catch (e: Exception) {
                    if (e !is CancellationException) logError("Playback error", e)
                } finally {
                    val listenedMs = (SystemClock.elapsedRealtime() - sessionStartElapsed).coerceAtLeast(0L)
                    val trackDurationMs = metadata.duration.takeIf { it > 0L }
                        ?: audioFile.metadata["duration"]?.toLongOrNull()
                        ?: 0L
                    ListeningStatsManager.recordPlaybackSession(
                        context = appContext,
                        audioFile = audioFile,
                        metadata = metadata,
                        startedAtMs = actualStartPosition,
                        listenedMs = listenedMs,
                        completedNaturally = completedNaturally,
                        durationMs = trackDurationMs
                    )
                    withContext(NonCancellable) { setPlayingState(false) }
                    if (completedNaturally) {
                        playbackJob = null
                        mainScope.launch {
                            onPlaybackCompleted?.invoke()
                        }
                    }
                }
            }

            logDebug("=== PLAYBACK STARTED SUCCESSFULLY ===")
            return@withLock true
        } catch (e: Exception) {
            logError("Error starting playback", e)
            return@withLock false
        }
    }

    suspend fun stopPlayback(): Boolean = withContext(Dispatchers.IO) {
        playbackMutex.withLock {
            try {
                logDebug("=== STOP PLAYBACK (FULL RELEASE) ===")
                val stopped = stopPlaybackInternal()
                try {
                    NativeAudioPlayer.nativeCleanup()
                    DspChainManager.closeSystemEffectSession(appContext)
                } catch (e: Exception) {
                    logError("nativeCleanup error", e)
                }
                closeActiveUsbConnection()
                currentPlaybackState?.let {
                    savePlaybackStateToDatabase(it.currentFilePath, it.playbackPosition, false)
                } ?: run {
                    savePlaybackStateToDatabase(null, 0, false)
                }
                return@withLock stopped
            } catch (e: Exception) {
                logError("stopPlayback error: ${e.message}")
                return@withLock false
            }
        }
    }

    // NEW: used for pause and track-switch instead of stopPlayback(). Identical
    // to stopPlaybackInternal() except it calls mute() instead of stop() — the
    // USB isochronous pipe is never cancelled/resubmitted, just faded to
    // silence and left running. stopPlayback() above is kept as the real
    // teardown path (the actual "stop" button, which ends the session and lets
    // AudioPlaybackService release the device).
    suspend fun pausePlayback(): Boolean = withContext(Dispatchers.IO) {
        playbackMutex.withLock {
            try {
                logDebug("=== PAUSE PLAYBACK (pipe stays alive) ===")
                val paused = pausePlaybackInternal()
                currentPlaybackState?.let {
                    savePlaybackStateToDatabase(it.currentFilePath, it.playbackPosition, false)
                } ?: run {
                    savePlaybackStateToDatabase(null, 0, false)
                }
                return@withLock paused
            } catch (e: Exception) {
                logError("pausePlayback error: ${e.message}")
                return@withLock false
            }
        }
    }

    private suspend fun pausePlaybackInternal(): Boolean {
        return try {
            logDebug("=== PAUSING PLAYBACK INTERNAL (mute, not stop) ===")
            // Capture and publish the live position BEFORE isPlaying flips to
            // false — AudioPlaybackService reads playbackStartPositionMs the
            // moment it observes the state change, otherwise the notification
            // jumps back to the previous pause/start position.
            val pausePositionMs = getCurrentPositionMs()
            playbackStartPositionMs = pausePositionMs
            playbackStartElapsedMs = 0L

            val jobToJoin = playbackJob
            val playerToCleanup = nativePlayer
            playbackJob = null
            nativePlayer = null

            playerToCleanup?.mute()
            jobToJoin?.cancel()
            jobToJoin?.join()

            setPlayingState(false)
            currentPlaybackState = currentPlaybackState?.copy(
                isPlaying = false,
                playbackPosition = pausePositionMs
            )
            onPlaybackStateSync?.invoke(false, pausePositionMs)

            logDebug("pausePlaybackInternal: done, pausePositionMs=$pausePositionMs")
            true
        } catch (e: Exception) {
            logError("Error in pausePlaybackInternal", e)
            false
        }
    }

    private suspend fun stopPlaybackInternal(): Boolean {
        return try {
            logDebug("=== STOPPING PLAYBACK INTERNAL ===")
            val jobToJoin = playbackJob
            val playerToCleanup = nativePlayer
            playbackJob = null
            nativePlayer = null

            playerToCleanup?.stop()
            jobToJoin?.cancel()
            jobToJoin?.join()

            val pausePositionMs = if (playbackStartElapsedMs != 0L) {
                playbackStartPositionMs + (SystemClock.elapsedRealtime() - playbackStartElapsedMs).coerceAtLeast(0L)
            } else {
                playbackStartPositionMs
            }

            setPlayingState(false)
            currentPlaybackState = currentPlaybackState?.copy(isPlaying = false)
            playbackStartPositionMs = pausePositionMs
            playbackStartElapsedMs = 0L

            logDebug("stopPlaybackInternal: done, pausePositionMs=$pausePositionMs")
            true
        } catch (e: Exception) {
            logError("Error in stopPlaybackInternal", e)
            false
        }
    }

    fun closeActiveUsbConnection() {
        try { activeUsbConnection?.close() } catch (_: Exception) {}
        activeUsbConnection = null
        activeUsbDeviceId = null
    }

    enum class UsbAttachResult {
        ATTACHED,
        PERMISSION_REQUESTED,
        NOT_CONNECTED,
        FAILED
    }

    fun hasActiveUsbConnection(): Boolean =
        activeUsbConnection != null && activeUsbDeviceId?.startsWith("usb_") == true

    fun clearUsbDetachedFlag() {
        _isUsbDetached.value = false
    }

    /**
     * Программно отсоединяет USB ЦАП от libusb и возвращает его ядерному драйверу
     * snd-usb-audio, чтобы система Android (звонки и другие приложения) могла
     * использовать ЦАП без физического переподключения кабеля.
     */
    suspend fun detachUsbDac(): Boolean = withContext(Dispatchers.IO) {
        playbackMutex.withLock {
            try {
                logDebug("=== DETACH USB DAC TO SYSTEM ===")
                if (playbackJob?.isActive == true || isPlaying.value) {
                    val pausePositionMs = getCurrentPositionMs()
                    stopPlaybackInternal()
                    playbackStartPositionMs = pausePositionMs
                    playbackStartElapsedMs = 0L
                    currentPlaybackState = currentPlaybackState?.copy(
                        isPlaying = false,
                        playbackPosition = pausePositionMs
                    )
                    onPlaybackStateSync?.invoke(false, pausePositionMs)
                }

                try {
                    NativeAudioPlayer.nativeDetachUsbDac()
                } catch (e: Exception) {
                    logError("nativeDetachUsbDac error", e)
                }
                closeActiveUsbConnection()
                _isUsbDetached.value = true
                currentPlaybackState?.let {
                    savePlaybackStateToDatabase(it.currentFilePath, it.playbackPosition, false)
                }
                onUsbConnectionStateChanged?.invoke()
                true
            } catch (e: Exception) {
                logError("detachUsbDac error: ${e.message}")
                false
            }
        }
    }

    /**
     * Возвращает USB ЦАП обратно под управление плеера (при необходимости
     * запрашивает системное разрешение Android USB Host).
     */
    suspend fun attachUsbDac(
        deviceId: String? = null,
        context: Context = appContext
    ): UsbAttachResult = withContext(Dispatchers.IO) {
        playbackMutex.withLock {
            try {
                val appCtx = context.applicationContext
                val usbManager = appCtx.getSystemService(Context.USB_SERVICE) as UsbManager
                val requestedId = deviceId?.takeIf { it.startsWith("usb_") }
                    ?: _selectedDeviceId.value.takeIf { it.startsWith("usb_") }

                val usbDevice = if (requestedId != null) {
                    usbManager.deviceList.values.find {
                        "usb_${it.vendorId.toString(16)}_${it.productId.toString(16)}" == requestedId
                    }
                } else {
                    usbManager.deviceList.values.find { isUsbAudioDevice(it) }
                } ?: return@withLock UsbAttachResult.NOT_CONNECTED

                val resolvedId = "usb_${usbDevice.vendorId.toString(16)}_${usbDevice.productId.toString(16)}"
                _isUsbDetached.value = false
                updateActiveDeviceId(resolvedId)

                if (!usbManager.hasPermission(usbDevice)) {
                    logDebug("attachUsbDac: requesting Android USB permission for $resolvedId")
                    UsbAudioManager.requestPermission(usbDevice, appCtx)
                    onUsbConnectionStateChanged?.invoke()
                    return@withLock UsbAttachResult.PERMISSION_REQUESTED
                }

                val conn = if (activeUsbConnection != null && activeUsbDeviceId == resolvedId) {
                    activeUsbConnection!!
                } else {
                    try { activeUsbConnection?.close() } catch (_: Exception) {}
                    activeUsbConnection = null
                    activeUsbDeviceId = null
                    usbManager.openDevice(usbDevice) ?: return@withLock UsbAttachResult.FAILED
                }

                val fd = conn.fileDescriptor
                if (fd <= 0) {
                    try { conn.close() } catch (_: Exception) {}
                    return@withLock UsbAttachResult.FAILED
                }

                activeUsbConnection = conn
                activeUsbDeviceId = resolvedId

                if (!NativeAudioPlayer.nativeAttachUsbDac(resolvedId, fd)) {
                    closeActiveUsbConnection()
                    return@withLock UsbAttachResult.FAILED
                }

                onUsbConnectionStateChanged?.invoke()
                logDebug("attachUsbDac: USB DAC attached back to Husk Player ($resolvedId, fd=$fd)")
                UsbAttachResult.ATTACHED
            } catch (e: Exception) {
                logError("attachUsbDac error: ${e.message}")
                UsbAttachResult.FAILED
            }
        }
    }

    // NEW: proper teardown for physical USB disconnect. Previously,
    // MainActivity's detach handler called NativeAudioPlayer.nativeStop()/
    // nativeCleanup() directly, bypassing GlobalUtils entirely — playbackJob
    // and nativePlayer were left stale (still referencing the torn-down
    // session), and isPlaying stayed stuck true until the orphaned decode
    // coroutine's own next loop iteration got -1 back from
    // nativeDecodeAndPlay() and its finally block self-corrected. That's
    // self-healing, not broken, but it means the UI/notification/MediaSession
    // can show "playing" for a device that's already physically gone. This
    // makes the teardown synchronous and immediate instead.
    //
    // The join has a timeout: this whole function runs under playbackMutex,
    // so an unbounded join() on a coroutine potentially blocked inside a
    // libusb call to an already-disconnected device would deadlock the mutex
    // — freezing every future playback command, not just this disconnect.
    // State (isPlaying, playbackJob, nativePlayer) is already corrected
    // before the join even starts, so a timeout firing still leaves
    // GlobalUtils in a correct state; it only means the orphaned coroutine
    // (now harmless either way) took a little longer to actually exit.
    suspend fun handleDeviceDisconnected() = playbackMutex.withLock {
        try {
            logDebug("=== USB DEVICE DISCONNECTED — tearing down ===")
            val jobToJoin = playbackJob
            playbackJob  = null
            nativePlayer = null

            setPlayingState(false)
            currentPlaybackState = currentPlaybackState?.copy(isPlaying = false)

            NativeAudioPlayer.nativeStop()
            jobToJoin?.cancel()
            val joined = withTimeoutOrNull(2000L) {
                jobToJoin?.join()
                true
            } ?: false

            if (joined) {
                NativeAudioPlayer.nativeCleanup()
            } else {
                logWarn("handleDeviceDisconnected: playbackJob join timed out, deferring nativeCleanup")
            }
            closeActiveUsbConnection()
            _isUsbDetached.value = false
            updateActiveDeviceId(SYSTEM_AUDIO_DEVICE_ID)
            DspChainManager.syncForCurrentDevice(appContext, SYSTEM_AUDIO_DEVICE_ID)
            onUsbConnectionStateChanged?.invoke()

            logDebug("Device disconnect teardown done")
        } catch (e: Exception) {
            logError("Error in handleDeviceDisconnected", e)
        }
    }

    fun savePlaybackState(filePath: String, position: Long, isPlaying: Boolean) {
        try {
            currentPlaybackState = PlaybackState(filePath, position, isPlaying)
            ioScope.launch {
                savePlaybackStateToDatabase(filePath, position, isPlaying)
            }
        } catch (e: Exception) {
            logError("Error in savePlaybackState", e)
        }
    }

    fun getPlaybackState(): PlaybackState? = currentPlaybackState

    fun getCurrentAudioFile(): AudioFile? {
        val path = currentPlaybackState?.currentFilePath ?: return null
        val name = path.substringAfterLast('/')
        val ext  = name.substringAfterLast('.', "")
        return AudioFile(name = name, path = path, extension = ext)
    }

    fun getCurrentDeviceId(): String? {
        if (!activeUsbDeviceId.isNullOrBlank()) return activeUsbDeviceId
        if (_selectedDeviceId.value.isNotBlank()) return _selectedDeviceId.value
        return SYSTEM_AUDIO_DEVICE_ID
    }

    fun getCurrentTrackDurationMs(): Long {
        val path = currentPlaybackState?.currentFilePath ?: return 0L
        return metadataCache.get(path)?.duration ?: 0L
    }

    fun getCurrentPositionMs(): Long {
        if (!isPlaying.value || playbackStartElapsedMs <= 0L) return playbackStartPositionMs
        val elapsed = (SystemClock.elapsedRealtime() - playbackStartElapsedMs).coerceAtLeast(0L)
        return (playbackStartPositionMs + elapsed)
            .coerceAtMost(getCurrentTrackDurationMs().takeIf { it > 0 } ?: Long.MAX_VALUE)
    }

    fun setFilterVolume(volumePercent: Int): Boolean {
        val clamped = volumePercent.coerceIn(0, 200)
        currentVolumePercent = clamped
        if (::database.isInitialized) {
            ioScope.launch {
                try {
                    database.SettingsDao().setInt(SettingsDao.KEY_VOLUME, clamped)
                } catch (e: Exception) {
                    logError("Failed to save volume to DB", e)
                }
            }
        }
        return try {
            NativeAudioPlayer.nativeSetFilterVolume(clamped)
        } catch (e: Exception) {
            logError("Error setting filter volume", e)
            false
        }
    }

    fun getFilterVolume(): Int {
        return try {
            NativeAudioPlayer.nativeGetFilterVolume()
        } catch (e: Exception) {
            currentVolumePercent
        }
    }

    /**
     * Live audio pipeline snapshot from native.
     * Keys: fileSampleRate, fileBitDepth, fileFormat,
     *       dacSampleRate, dacBitDepth, dacFormat, dacName,
     *       swrActive (0/1), s24Pack (0/1)
     */
    fun getPipelineInfo(): Map<String, Any>? {
        return try {
            NativeAudioPlayer.nativeGetPipelineInfo()
        } catch (e: Exception) {
            logError("getPipelineInfo failed", e)
            null
        }
    }

    private fun updatePlaybackPositionAfterSeek(positionMs: Long) {
        playbackStartPositionMs = positionMs
        playbackStartElapsedMs = SystemClock.elapsedRealtime()
        onPlaybackStateSync?.invoke(_isPlaying.value, positionMs)
    }

    fun seekTo(positionMs: Long): Boolean {
        return try {
            val player = nativePlayer
            if (player != null) {
                val success = player.seekTo(positionMs)
                if (success) {
                    updatePlaybackPositionAfterSeek(positionMs)
                }
                success
            } else {
                // Игрок ещё/уже не создан (например, трек на паузе) — сохраняем
                // позицию, чтобы возобновление началось с неё.
                playbackStartPositionMs = positionMs
                playbackStartElapsedMs = 0L
                currentPlaybackState = currentPlaybackState?.copy(playbackPosition = positionMs)
                onPlaybackStateSync?.invoke(_isPlaying.value, positionMs)
                true
            }
        } catch (e: Exception) {
            logError("Error seeking to $positionMs ms", e)
            false
        }
    }

    fun setBufferMs(ms: Int) {
        val clamped = ms.coerceIn(50, 2000)
        NativeAudioPlayer.nativeSetBufferMs(clamped)
        ioScope.launch {
            try {
                database.appSettingsDao().updateBufferSize(clamped)
            } catch (e: Exception) {
                logError("Error saving buffer ms", e)
            }
        }
    }

    fun volumeUp(step: Int = 10): Boolean = setFilterVolume(currentVolumePercent + step)
    fun volumeDown(step: Int = 10): Boolean = setFilterVolume(currentVolumePercent - step)

    fun getCurrentArtist(): String {
        val path = currentPlaybackState?.currentFilePath
            ?: return getLocalizedString(R.string.player_spec_usb_dac) ?: "USB DAC"
        return metadataCache.get(path)?.artist
            ?: (getLocalizedString(R.string.common_unknown) ?: "Unknown")
    }
}