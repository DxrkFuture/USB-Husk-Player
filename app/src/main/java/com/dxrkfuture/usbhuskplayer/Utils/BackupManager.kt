package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.annotation.Keep
import androidx.room.InvalidationTracker
import androidx.room.withTransaction
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Services.MediaScannerService
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Keep
data class HuskBackupPayload(
    val formatVersion: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    val appSettings: AppSettings? = null,
    val musicFolders: List<MusicFolder> = emptyList(),
    val audioMetadata: List<AudioMetadataEntity> = emptyList(),
    val libraryState: LibraryStateEntity? = null,
    val playbackState: PlaybackStateEntity? = null,
    val settings: List<SettingsEntity> = emptyList(),
    val resampleSettings: ResampleSettingsEntity? = null,
    val searchHistory: List<SearchHistoryEntity> = emptyList(),
    val favoriteTracks: List<FavoriteTrackEntity> = emptyList(),
    val playlists: List<PlaylistEntity> = emptyList(),
    val playlistTracks: List<PlaylistTrackEntity> = emptyList(),
    val eqProfiles: List<EqProfileEntity> = emptyList(),
    val dspSettings: DspSettingsEntity? = null,
    val routeDspChains: List<RouteDspChainEntity> = emptyList(),
    val dspChainPresets: List<DspChainPresetEntity> = emptyList(),
    val autoEqCache: List<AutoEqCacheEntity> = emptyList(),
    val monthlyListeningStats: List<MonthlyListeningStatEntity> = emptyList(),
    val radioHistory: List<RadioHistoryEntity> = emptyList(),
    val streamSources: List<StreamSourceEntity> = emptyList()
)

data class BackupSummary(
    val createdAt: Long,
    val tracksCount: Int,
    val foldersCount: Int,
    val playlistsCount: Int,
    val favoritesCount: Int,
    val eqProfilesCount: Int,
    val coversCount: Int,
    val totalBytes: Long = 0L
)

object BackupManager {
    private const val BACKUP_DIR_NAME = "HuskPlayer"
    private const val BACKUP_JSON_NAME = "backup.json"
    private const val BACKUP_COVERS_DIR = "covers"
    private const val NO_MEDIA_FILE_NAME = ".nomedia"
    private const val DEBOUNCE_DELAY_MS = 1500L
    private const val MAX_ZIP_ENTRIES = 5000
    private const val MAX_JSON_ENTRY_BYTES = 32L * 1024L * 1024L
    private const val MAX_COVER_ENTRY_BYTES = 16L * 1024L * 1024L
    private const val MAX_TOTAL_EXTRACTED_BYTES = 512L * 1024L * 1024L

    internal fun isSafeZipEntryPath(name: String): Boolean =
        name.isNotBlank() && !name.contains("..") && !name.startsWith("/") && !name.startsWith("\\")

    internal fun copyZipEntryBounded(
        zipIn: ZipInputStream,
        destFile: File,
        buffer: ByteArray,
        maxEntryBytes: Long,
        totalExtractedSoFar: Long
    ): Long {
        var entryBytes = 0L
        BufferedOutputStream(FileOutputStream(destFile)).use { out ->
            while (true) {
                val read = zipIn.read(buffer)
                if (read <= 0) break
                entryBytes += read
                if (entryBytes > maxEntryBytes) {
                    throw SecurityException("Backup entry exceeds maximum allowed size: ${destFile.name}")
                }
                if (totalExtractedSoFar + entryBytes > MAX_TOTAL_EXTRACTED_BYTES) {
                    throw SecurityException("Backup archive exceeds maximum uncompressed size limit")
                }
                out.write(buffer, 0, read)
            }
        }
        return totalExtractedSoFar + entryBytes
    }

    private val gson: Gson = GsonBuilder().create()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val backupMutex = Mutex()

    @Volatile
    private var isSuppressingAutoBackup = false

    @Volatile
    private var observerRegistered = false

    @Volatile
    private var debounceJob: Job? = null

    fun getBackupDir(): File = File(Environment.getExternalStorageDirectory(), BACKUP_DIR_NAME)

    fun getBackupJsonFile(): File = File(getBackupDir(), BACKUP_JSON_NAME)

    fun getBackupCoversDir(): File = File(getBackupDir(), BACKUP_COVERS_DIR)

    fun setSuppressAutoBackup(suppress: Boolean) {
        isSuppressingAutoBackup = suppress
        if (suppress) {
            debounceJob?.cancel()
            debounceJob = null
        }
    }

    /**
     * Проверяет наличие читаемого локального бэкапа в Встроенная память/HuskPlayer.
     */
    fun hasAutoBackup(context: Context): Boolean {
        return try {
            if (!PermissionUtils.checkReadStoragePermissions(context)) return false
            val file = getBackupJsonFile()
            file.exists() && file.isFile && file.canRead() && file.length() > 10L
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Регистрирует Room InvalidationTracker, чтобы любое изменение настроек, библиотеки,
     * плейлистов, избранного или DSP автоматически обновляло папку HuskPlayer.
     */
    fun startAutoBackupObserver(context: Context) {
        if (observerRegistered) return
        val appCtx = context.applicationContext
        val db = AppDatabase.getDatabase(appCtx)
        val trackedTables = arrayOf(
            "audio_metadata",
            "music_folders",
            "app_settings",
            "settings",
            "resample_settings",
            "favorite_tracks",
            "playlists",
            "playlist_tracks",
            "eq_profiles",
            "dsp_settings",
            "route_dsp_chains",
            "dsp_chain_presets",
            "library_state",
            "playback_state",
            "search_history"
        )
        db.invalidationTracker.addObserver(object : InvalidationTracker.Observer(trackedTables) {
            override fun onInvalidated(tables: Set<String>) {
                if (!isSuppressingAutoBackup) {
                    scheduleAutoBackup(appCtx)
                }
            }
        })
        observerRegistered = true
    }

    fun scheduleAutoBackup(context: Context) {
        if (isSuppressingAutoBackup) return
        val appCtx = context.applicationContext
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_DELAY_MS)
            syncFolderBackup(appCtx)
        }
    }

    suspend fun getLocalBackupInfo(context: Context): BackupSummary? = withContext(Dispatchers.IO) {
        try {
            if (!hasAutoBackup(context)) return@withContext null
            val jsonFile = getBackupJsonFile()
            val payload = InputStreamReader(FileInputStream(jsonFile), Charsets.UTF_8).use { reader ->
                gson.fromJson(reader, HuskBackupPayload::class.java)
            } ?: return@withContext null
            val coversDir = getBackupCoversDir()
            val coverFiles = coversDir.listFiles()
                ?.filter { it.isFile && it.name != NO_MEDIA_FILE_NAME }
                ?: emptyList()
            val totalSize = jsonFile.length() + coverFiles.sumOf { it.length() }
            BackupSummary(
                createdAt = payload.createdAt,
                tracksCount = payload.audioMetadata.size,
                foldersCount = payload.musicFolders.size,
                playlistsCount = payload.playlists.size,
                favoritesCount = payload.favoriteTracks.size,
                eqProfilesCount = payload.eqProfiles.size,
                coversCount = coverFiles.size,
                totalBytes = totalSize
            )
        } catch (e: Exception) {
            logError("Failed to read local backup info", e)
            null
        }
    }

    private suspend fun collectPayload(context: Context): HuskBackupPayload {
        val db = AppDatabase.getDatabase(context)
        return HuskBackupPayload(
            formatVersion = 1,
            createdAt = System.currentTimeMillis(),
            appSettings = db.appSettingsDao().getSettings(),
            musicFolders = db.musicFolderDao().getAll(),
            audioMetadata = db.audioMetadataDao().getAll(),
            libraryState = db.libraryStateDao().getState(),
            playbackState = db.playbackStateDao().getState(),
            settings = db.SettingsDao().getAll(),
            resampleSettings = db.resampleSettingsDao().getSettings(),
            searchHistory = db.searchHistoryDao().getAll(),
            favoriteTracks = db.favoriteTrackDao().getAll(),
            playlists = db.playlistDao().getAllPlaylists(),
            playlistTracks = db.playlistDao().getAllPlaylistTracks(),
            eqProfiles = db.eqProfileDao().getAll(),
            dspSettings = db.dspSettingsDao().get(),
            routeDspChains = db.dspChainDao().getAllRouteChains(),
            dspChainPresets = db.dspChainDao().getAllPresets(),
            autoEqCache = db.autoEqDao().getAllCache(),
            monthlyListeningStats = db.monthlyListeningStatDao().getAll(),
            radioHistory = db.radioHistoryDao().getAll(),
            streamSources = db.streamSourceDao().getAll().map { it.copy(password = "") }
        )
    }

    private fun isPayloadMeaningful(payload: HuskBackupPayload): Boolean {
        return payload.appSettings != null ||
            payload.audioMetadata.isNotEmpty() ||
            payload.musicFolders.isNotEmpty() ||
            payload.playlists.isNotEmpty() ||
            payload.favoriteTracks.isNotEmpty() ||
            payload.eqProfiles.isNotEmpty() ||
            payload.streamSources.isNotEmpty() ||
            payload.radioHistory.isNotEmpty()
    }

    /**
     * Синхронизирует текущую БД и обложки в папку Встроенная память/HuskPlayer.
     */
    suspend fun syncFolderBackup(context: Context): Boolean = withContext(Dispatchers.IO) {
        backupMutex.withLock {
            syncFolderBackupLocked(context)
        }
    }

    private suspend fun syncFolderBackupLocked(context: Context): Boolean {
        if (isSuppressingAutoBackup) return false
        if (!PermissionUtils.checkExternalBackupWritePermissions(context)) return false
        return try {
            val payload = collectPayload(context)
            // Не затираем существующий бэкап пустыми данными до завершения первоначальной настройки
            if (!isPayloadMeaningful(payload)) return false

            val backupDir = getBackupDir()
            if (!backupDir.exists() && !backupDir.mkdirs()) return false
            ensureNoMediaFile(backupDir)

            val tmpFile = File(backupDir, "$BACKUP_JSON_NAME.tmp")
            val targetFile = getBackupJsonFile()
            OutputStreamWriter(BufferedOutputStream(FileOutputStream(tmpFile)), Charsets.UTF_8).use { writer ->
                gson.toJson(payload, writer)
            }
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }

            syncCoversDir(
                sourceDir = CoverFileManager.getCoversDir(context),
                destDir = getBackupCoversDir()
            )
            true
        } catch (e: Exception) {
            logError("Auto-backup to HuskPlayer folder failed", e)
            false
        }
    }

    private fun ensureNoMediaFile(dir: File) {
        try {
            val noMedia = File(dir, NO_MEDIA_FILE_NAME)
            if (!noMedia.exists()) {
                noMedia.createNewFile()
            }
        } catch (_: Exception) {
        }
    }

    private fun syncCoversDir(sourceDir: File, destDir: File) {
        if (!destDir.exists()) destDir.mkdirs()
        ensureNoMediaFile(destDir)
        val srcFiles = sourceDir.listFiles()
            ?.filter { it.isFile && it.name != NO_MEDIA_FILE_NAME }
            ?: emptyList()
        val srcNames = srcFiles.map { it.name }.toSet()

        // Удаляем устаревшие обложки из бэкапа (но сохраняем .nomedia)
        destDir.listFiles()?.forEach { existing ->
            if (existing.isFile && existing.name != NO_MEDIA_FILE_NAME && existing.name !in srcNames) {
                existing.delete()
            }
        }

        // Копируем только новые или изменившиеся обложки
        for (src in srcFiles) {
            val dst = File(destDir, src.name)
            if (!dst.exists() || dst.length() != src.length() || dst.lastModified() != src.lastModified()) {
                src.copyTo(dst, overwrite = true)
                dst.setLastModified(src.lastModified())
            }
        }
    }

    /**
     * Экспортирует настройки, БД и обложки в выбранный пользователем ZIP-файл.
     */
    suspend fun exportToZipUri(context: Context, uri: Uri): Result<BackupSummary> = withContext(Dispatchers.IO) {
        backupMutex.withLock {
            try {
                // Параллельно обновим локальную папку бэкапа, если есть права
                syncFolderBackupLocked(context)

                val payload = collectPayload(context)
                val coversDir = CoverFileManager.getCoversDir(context)
                val coverFiles = coversDir.listFiles()?.filter { it.isFile && it.length() > 0L } ?: emptyList()

                val outputStream = context.contentResolver.openOutputStream(uri)
                    ?: return@withLock Result.failure(
                        IllegalStateException(AppLanguageManager.getString(context, R.string.backup_err_open_write))
                    )

                ZipOutputStream(BufferedOutputStream(outputStream)).use { zipOut ->
                    // 1. JSON базы и настроек
                    zipOut.putNextEntry(ZipEntry(BACKUP_JSON_NAME))
                    val jsonBytes = gson.toJson(payload).toByteArray(Charsets.UTF_8)
                    zipOut.write(jsonBytes)
                    zipOut.closeEntry()

                    // 2. Обложки
                    val buffer = ByteArray(16 * 1024)
                    for (cover in coverFiles) {
                        zipOut.putNextEntry(ZipEntry("$BACKUP_COVERS_DIR/${cover.name}"))
                        BufferedInputStream(FileInputStream(cover)).use { fis ->
                            while (true) {
                                val read = fis.read(buffer)
                                if (read <= 0) break
                                zipOut.write(buffer, 0, read)
                            }
                        }
                        zipOut.closeEntry()
                    }
                }

                Result.success(
                    BackupSummary(
                        createdAt = payload.createdAt,
                        tracksCount = payload.audioMetadata.size,
                        foldersCount = payload.musicFolders.size,
                        playlistsCount = payload.playlists.size,
                        favoritesCount = payload.favoriteTracks.size,
                        eqProfilesCount = payload.eqProfiles.size,
                        coversCount = coverFiles.size
                    )
                )
            } catch (e: Exception) {
                logError("ZIP export failed", e)
                Result.failure(e)
            }
        }
    }

    /**
     * Импортирует настройки, БД и обложки из выбранного пользователем ZIP-архива.
     */
    suspend fun importFromZipUri(context: Context, uri: Uri): Result<BackupSummary> = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "husk_import_${System.currentTimeMillis()}")
        try {
            tempDir.mkdirs()
            val inputStream = context.contentResolver.openInputStream(uri)
                ?: return@withContext Result.failure(
                    IllegalStateException(AppLanguageManager.getString(context, R.string.backup_err_open_archive))
                )

            var foundJson = false
            var entryCount = 0
            var totalExtractedBytes = 0L
            val tempCoversDir = File(tempDir, BACKUP_COVERS_DIR).apply { mkdirs() }
            val tempJsonFile = File(tempDir, BACKUP_JSON_NAME)

            val buffer = ByteArray(16 * 1024)
            ZipInputStream(BufferedInputStream(inputStream)).use { zipIn ->
                while (true) {
                    val entry = zipIn.nextEntry ?: break
                    entryCount++
                    if (entryCount > MAX_ZIP_ENTRIES) {
                        return@withContext Result.failure(
                            SecurityException("Backup archive exceeds maximum entry count ($MAX_ZIP_ENTRIES)")
                        )
                    }
                    try {
                        if (entry.isDirectory) continue
                        val name = entry.name.replace('\\', '/').trimStart('/')
                        if (!isSafeZipEntryPath(name)) {
                            return@withContext Result.failure(
                                SecurityException(AppLanguageManager.getString(context, R.string.backup_err_unsafe_path, name))
                            )
                        }

                        when {
                            name == BACKUP_JSON_NAME -> {
                                foundJson = true
                                totalExtractedBytes = copyZipEntryBounded(
                                    zipIn = zipIn,
                                    destFile = tempJsonFile,
                                    buffer = buffer,
                                    maxEntryBytes = MAX_JSON_ENTRY_BYTES,
                                    totalExtractedSoFar = totalExtractedBytes
                                )
                            }
                            name.startsWith("$BACKUP_COVERS_DIR/") -> {
                                val fileName = File(name).name
                                if (fileName.isNotBlank() && fileName != "." && fileName != "..") {
                                    val destCover = File(tempCoversDir, fileName)
                                    totalExtractedBytes = copyZipEntryBounded(
                                        zipIn = zipIn,
                                        destFile = destCover,
                                        buffer = buffer,
                                        maxEntryBytes = MAX_COVER_ENTRY_BYTES,
                                        totalExtractedSoFar = totalExtractedBytes
                                    )
                                }
                            }
                        }
                    } finally {
                        zipIn.closeEntry()
                    }
                }
            }

            if (!foundJson || !tempJsonFile.exists()) {
                return@withContext Result.failure(
                    IllegalArgumentException(AppLanguageManager.getString(context, R.string.backup_err_missing_json, BACKUP_JSON_NAME))
                )
            }

            val payload = InputStreamReader(FileInputStream(tempJsonFile), Charsets.UTF_8).use { reader ->
                gson.fromJson(reader, HuskBackupPayload::class.java)
            } ?: return@withContext Result.failure(
                IllegalArgumentException(AppLanguageManager.getString(context, R.string.backup_err_corrupted))
            )

            if (!isPayloadMeaningful(payload)) {
                return@withContext Result.failure(
                    IllegalArgumentException(AppLanguageManager.getString(context, R.string.backup_err_empty))
                )
            }

            applyBackupPayload(context, payload, tempCoversDir)
        } catch (e: Exception) {
            logError("ZIP import failed", e)
            Result.failure(e)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /**
     * Восстанавливает настройки, БД и обложки из папки Встроенная память/HuskPlayer.
     */
    suspend fun restoreFromBackupFolder(context: Context): Result<BackupSummary> = withContext(Dispatchers.IO) {
        try {
            val jsonFile = getBackupJsonFile()
            if (!jsonFile.exists() || !jsonFile.canRead()) {
                return@withContext Result.failure(
                    IllegalStateException(AppLanguageManager.getString(context, R.string.backup_err_local_missing))
                )
            }

            val payload = InputStreamReader(FileInputStream(jsonFile), Charsets.UTF_8).use { reader ->
                gson.fromJson(reader, HuskBackupPayload::class.java)
            } ?: return@withContext Result.failure(
                IllegalArgumentException(AppLanguageManager.getString(context, R.string.backup_err_corrupted))
            )

            if (!isPayloadMeaningful(payload)) {
                return@withContext Result.failure(
                    IllegalArgumentException(AppLanguageManager.getString(context, R.string.backup_err_local_empty))
                )
            }

            applyBackupPayload(context, payload, getBackupCoversDir())
        } catch (e: Exception) {
            logError("Restore from HuskPlayer folder failed", e)
            Result.failure(e)
        }
    }

    private suspend fun applyBackupPayload(
        context: Context,
        payload: HuskBackupPayload,
        sourceCoversDir: File?
    ): Result<BackupSummary> = backupMutex.withLock {
        val appCtx = context.applicationContext
        debounceJob?.cancel()
        debounceJob = null
        isSuppressingAutoBackup = true
        try {
            // Останавливаем текущее воспроизведение и сканирование перед заменой БД
            try {
                PlayerController.stop(appCtx)
            } catch (_: Exception) {}
            try {
                MediaScannerService.stopScan(appCtx)
            } catch (_: Exception) {}

            // 1. Восстанавливаем обложки во внутреннюю директорию приложения
            CoverFileManager.clearAllCovers(appCtx)
            val destCoversDir = CoverFileManager.getCoversDir(appCtx)
            var restoredCoversCount = 0
            if (sourceCoversDir != null && sourceCoversDir.exists() && sourceCoversDir.isDirectory) {
                sourceCoversDir.listFiles()?.forEach { src ->
                    if (src.isFile && src.name != NO_MEDIA_FILE_NAME && src.length() > 0L) {
                        val dst = File(destCoversDir, src.name)
                        src.copyTo(dst, overwrite = true)
                        restoredCoversCount++
                    }
                }
            }

            // 2. Перепривязываем coverPath к текущей filesDir (важно при смене пакета, например release <-> beta)
            val remappedTracks = payload.audioMetadata.map { entity ->
                val resolvedCover = entity.coverPath?.let { oldPath ->
                    val candidate = File(destCoversDir, File(oldPath).name)
                    if (candidate.exists()) candidate.absolutePath
                    else CoverFileManager.getCoverPath(appCtx, entity.path)
                } ?: CoverFileManager.getCoverPath(appCtx, entity.path)
                entity.copy(coverPath = resolvedCover)
            }

            // 3. Перезаписываем только восстанавливаемые таблицы БД в одной транзакции
            val db = AppDatabase.getDatabase(appCtx)
            db.withTransaction {
                db.backupDao().clearRestorableTables()

                val effectiveSettings = payload.appSettings ?: AppSettings(
                    id = 0,
                    deviceId = GlobalUtils.SYSTEM_AUDIO_DEVICE_ID,
                    musicFolder = payload.musicFolders.firstOrNull()?.path ?: "",
                    lastPlayedFile = "",
                    debug = false
                )
                db.appSettingsDao().saveSettings(effectiveSettings)

                if (payload.musicFolders.isNotEmpty()) {
                    db.musicFolderDao().insertAll(payload.musicFolders)
                }
                if (remappedTracks.isNotEmpty()) {
                    remappedTracks.chunked(500).forEach { chunk ->
                        db.audioMetadataDao().insertAll(chunk)
                    }
                }
                payload.libraryState?.let { db.libraryStateDao().saveState(it) }
                payload.playbackState?.let { db.playbackStateDao().saveState(it) }
                if (payload.settings.isNotEmpty()) {
                    db.SettingsDao().insertAll(payload.settings)
                }
                payload.resampleSettings?.let { db.resampleSettingsDao().saveSettings(it) }
                if (payload.searchHistory.isNotEmpty()) {
                    db.searchHistoryDao().insertAll(payload.searchHistory)
                }
                if (payload.favoriteTracks.isNotEmpty()) {
                    db.favoriteTrackDao().insertAll(payload.favoriteTracks)
                }
                if (payload.playlists.isNotEmpty()) {
                    db.playlistDao().insertPlaylists(payload.playlists)
                    val validPlaylistIds = payload.playlists.map { it.id }.toSet()
                    val validPlaylistTracks = payload.playlistTracks.filter { it.playlistId in validPlaylistIds }
                    if (validPlaylistTracks.isNotEmpty()) {
                        db.playlistDao().insertPlaylistTracks(validPlaylistTracks)
                    }
                }
                if (payload.eqProfiles.isNotEmpty()) {
                    db.eqProfileDao().insertAll(payload.eqProfiles)
                }
                payload.dspSettings?.let { db.dspSettingsDao().save(it) }
                if (payload.routeDspChains.isNotEmpty()) {
                    db.dspChainDao().insertRouteChains(payload.routeDspChains)
                }
                if (payload.dspChainPresets.isNotEmpty()) {
                    db.dspChainDao().insertPresets(payload.dspChainPresets)
                }
                if (payload.autoEqCache.isNotEmpty()) {
                    payload.autoEqCache.chunked(200).forEach { chunk ->
                        db.autoEqDao().insertCacheAll(chunk)
                    }
                }
                if (payload.monthlyListeningStats.isNotEmpty()) {
                    payload.monthlyListeningStats.chunked(300).forEach { chunk ->
                        db.monthlyListeningStatDao().insertAll(chunk)
                    }
                }
                if (payload.radioHistory.isNotEmpty()) {
                    payload.radioHistory.chunked(300).forEach { chunk ->
                        db.radioHistoryDao().insertAll(chunk)
                    }
                }
                if (payload.streamSources.isNotEmpty()) {
                    val existing = db.streamSourceDao().getAll()
                    val existingKeys = existing.mapTo(HashSet()) { src ->
                        "${src.type}|${src.url}|${src.stationUuid.orEmpty()}"
                    }
                    payload.streamSources.forEach { src ->
                        val key = "${src.type}|${src.url}|${src.stationUuid.orEmpty()}"
                        if (key !in existingKeys) {
                            db.streamSourceDao().insert(src.copy(id = 0L, password = ""))
                            existingKeys.add(key)
                        }
                    }
                }
            }

            // 4. Обновляем все in-memory контроллеры и нативный слой
            GlobalUtils.clearMetadataCache()
            GlobalUtils.loadSavedSettings()
            DspManager.loadAndApplySavedDsp(appCtx)
            DspChainManager.reloadFromDb(appCtx)
            com.dxrkfuture.usbhuskplayer.streaming.StreamRepository.refresh(appCtx)
            DebugModule.getInstance().refreshDebugState()
            PlayerController.resetState()
            PlayerController.restoreFromDb(appCtx, forceRefresh = true)

            Result.success(
                BackupSummary(
                    createdAt = payload.createdAt,
                    tracksCount = remappedTracks.size,
                    foldersCount = payload.musicFolders.size,
                    playlistsCount = payload.playlists.size,
                    favoritesCount = payload.favoriteTracks.size,
                    eqProfilesCount = payload.eqProfiles.size,
                    coversCount = restoredCoversCount
                )
            )
        } catch (e: Exception) {
            logError("applyBackupPayload failed", e)
            Result.failure(e)
        } finally {
            isSuppressingAutoBackup = false
            // После восстановления синхронизируем папку HuskPlayer (актуально при импорте из ZIP)
            syncFolderBackupLocked(appCtx)
        }
    }

    /**
     * Полный сброс: удаляет папку Встроенная память/HuskPlayer, очищает обложки, БД и состояние плеера.
     */
    suspend fun resetAllData(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        backupMutex.withLock {
            val appCtx = context.applicationContext
            debounceJob?.cancel()
            debounceJob = null
            isSuppressingAutoBackup = true
            try {
                try {
                    PlayerController.stop(appCtx)
                } catch (_: Exception) {}
                try {
                    MediaScannerService.stopScan(appCtx)
                } catch (_: Exception) {}

                // Удаляем папку Встроенная память/HuskPlayer
                try {
                    val backupDir = getBackupDir()
                    if (backupDir.exists()) {
                        backupDir.deleteRecursively()
                    }
                } catch (e: Exception) {
                    logError("Failed to delete HuskPlayer backup directory", e)
                }

                // Удаляем внутренние обложки
                CoverFileManager.clearAllCovers(appCtx)

                // Полностью очищаем базу данных
                AppDatabase.getDatabase(appCtx).clearAllTables()

                // Сбрасываем состояние в памяти и нативном слое
                PlayerController.resetState()
                GlobalUtils.resetRuntimeState()
                DspManager.resetState()
                DspChainManager.resetState()
                DebugModule.getInstance().refreshDebugState()

                Result.success(Unit)
            } catch (e: Exception) {
                logError("resetAllData failed", e)
                Result.failure(e)
            } finally {
                isSuppressingAutoBackup = false
            }
        }
    }
}
