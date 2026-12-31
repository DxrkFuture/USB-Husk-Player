package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import com.dxrkfuture.usbhuskplayer.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class RepeatMode { OFF, ALL, ONE }

data class PlaylistSummary(
    val id: Long,
    val name: String,
    val trackCount: Int,
    val createdAt: Long
)

/**
 * Centralized player controller.
 * All playback operations go through here — this guarantees
 * exactly one operation runs at a time (mutex) and prevents
 * crashes caused by concurrent prev/next/pause calls.
 */
object PlayerController {

    private val _libraryTracks = MutableStateFlow<List<AudioFile>>(emptyList())
    val libraryTracks: StateFlow<List<AudioFile>> = _libraryTracks.asStateFlow()

    private val _currentTrack = MutableStateFlow<AudioFile?>(null)
    val currentTrack: StateFlow<AudioFile?> = _currentTrack.asStateFlow()

    private val _trackList = MutableStateFlow<List<AudioFile>>(emptyList())
    val trackList: StateFlow<List<AudioFile>> = _trackList.asStateFlow()

    private val _currentIndex = MutableStateFlow(-1)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _isShuffleEnabled = MutableStateFlow(false)
    val isShuffleEnabled: StateFlow<Boolean> = _isShuffleEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(RepeatMode.OFF)
    val repeatMode: StateFlow<RepeatMode> = _repeatMode.asStateFlow()

    private val _favoritePaths = MutableStateFlow<Set<String>>(emptySet())
    val favoritePaths: StateFlow<Set<String>> = _favoritePaths.asStateFlow()

    private val _playlists = MutableStateFlow<List<PlaylistSummary>>(emptyList())
    val playlists: StateFlow<List<PlaylistSummary>> = _playlists.asStateFlow()

    private var originalQueueOrder: List<AudioFile> = emptyList()

    val isPlaying: StateFlow<Boolean> get() = GlobalUtils.isPlaying

    @Volatile
    private var pausedTrackPath: String? = null
    @Volatile
    private var pausedPositionMs: Long = 0L

    @Volatile
    private var hasRestoredFromDb = false

    private val mutex = Mutex()
    private val queueLock = Any()

    init {
        com.dxrkfuture.usbhuskplayer.streaming.StreamPlaybackRegistry.onLiveMetadata = { url, title, artist ->
            updateLiveStreamMetadata(url, title, artist)
        }
    }

    private const val PREF_PLAYBACK_NAME = "husk_playback_prefs"
    private const val KEY_AUTO_PLAY_SIMILAR = "auto_play_similar"
    private val _isAutoPlaySimilar = MutableStateFlow(false)
    val isAutoPlaySimilar: StateFlow<Boolean> = _isAutoPlaySimilar.asStateFlow()

    fun initAutoPlayPref(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_PLAYBACK_NAME, Context.MODE_PRIVATE)
        _isAutoPlaySimilar.value = prefs.getBoolean(KEY_AUTO_PLAY_SIMILAR, false)
    }

    fun setAutoPlaySimilar(context: Context, enabled: Boolean) {
        _isAutoPlaySimilar.value = enabled
        context.applicationContext
            .getSharedPreferences(PREF_PLAYBACK_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_PLAY_SIMILAR, enabled)
            .apply()
    }

    fun updateLiveStreamMetadata(streamUrl: String?, title: String, artist: String) {
        val cur = _currentTrack.value ?: return
        if (streamUrl != null && cur.path != streamUrl) return
        if (!com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl(cur.path)) return

        val stationName = cur.metadata["stationName"]?.takeIf { it.isNotBlank() } ?: cur.name
        val resolvedTitle = title.trim().ifBlank { stationName }
        val resolvedArtist = artist.trim().ifBlank {
            if (resolvedTitle != stationName) stationName
            else cur.metadata["artist"].orEmpty().ifBlank {
                GlobalUtils.getLocalizedString(R.string.streaming_internet_radio) ?: "Internet Radio"
            }
        }

        if (cur.name == resolvedTitle && cur.metadata["artist"] == resolvedArtist) return

        val updatedMeta = cur.metadata.toMutableMap().apply {
            put("title", resolvedTitle)
            put("artist", resolvedArtist)
            if (!containsKey("stationName")) put("stationName", stationName)
        }
        val updated = cur.copy(name = resolvedTitle, metadata = updatedMeta)
        _currentTrack.value = updated
        synchronized(queueLock) {
            val idx = _currentIndex.value
            val list = _trackList.value
            if (idx in list.indices && list[idx].path == cur.path) {
                _trackList.value = list.toMutableList().apply { set(idx, updated) }
            }
        }
        if (com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.isLiveRadioTrack(updated)) {
            com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.recordLiveTrack(
                context = GlobalUtils.getAppContextOrNull(),
                streamUrl = cur.path,
                stationName = stationName,
                artist = resolvedArtist,
                title = resolvedTitle
            )
        }
    }

    fun updateCurrentTrackAudioInfo(
        path: String,
        sampleRate: Int,
        channels: Int,
        bitDepth: Int,
        durationMs: Long,
        isLive: Boolean
    ) {
        val cur = _currentTrack.value ?: return
        if (cur.path != path) return
        val updatedMeta = cur.metadata.toMutableMap().apply {
            if (sampleRate > 0) put("sampleRate", sampleRate.toString())
            if (channels > 0) put("channels", channels.toString())
            if (bitDepth > 0) put("bitsPerSample", bitDepth.toString())
            if (durationMs > 0L) {
                put("duration", durationMs.toString())
                put("durationMs", durationMs.toString())
                put("isLiveStream", "false")
            } else if (isLive) {
                put("duration", "0")
                put("isLiveStream", "true")
            }
        }
        _currentTrack.value = cur.copy(metadata = updatedMeta)
    }

    fun setTrackList(tracks: List<AudioFile>) {
        synchronized(queueLock) {
            originalQueueOrder = tracks
            _trackList.value = if (_isShuffleEnabled.value) {
                shuffleKeepingCurrent(tracks, _currentTrack.value)
            } else {
                tracks
            }
            val current = _currentTrack.value
            if (current != null) {
                _currentIndex.value = _trackList.value.indexOfFirst { it.path == current.path }
            }
        }
    }

    private fun shuffleKeepingCurrent(list: List<AudioFile>, current: AudioFile?): List<AudioFile> {
        if (list.size <= 1) return list
        if (current == null) return list.shuffled()
        val rest = list.filterNot { it.path == current.path }.shuffled()
        return listOf(current) + rest
    }

    fun toggleShuffle() {
        synchronized(queueLock) {
            val nextShuffle = !_isShuffleEnabled.value
            _isShuffleEnabled.value = nextShuffle
            val current = _currentTrack.value
            if (nextShuffle) {
                if (originalQueueOrder.isEmpty()) originalQueueOrder = _trackList.value
                _trackList.value = shuffleKeepingCurrent(originalQueueOrder, current)
            } else {
                if (originalQueueOrder.isNotEmpty()) {
                    _trackList.value = originalQueueOrder
                }
            }
            if (current != null) {
                _currentIndex.value = _trackList.value.indexOfFirst { it.path == current.path }
            }
        }
    }

    fun cycleRepeatMode() {
        _repeatMode.value = when (_repeatMode.value) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
    }

    suspend fun playFromList(
        track: AudioFile,
        queueSource: List<AudioFile>,
        deviceId: String,
        context: Context
    ): Boolean = mutex.withLock {
        if (_currentTrack.value?.path == track.path && isPlaying.value) {
            return@withLock true
        }

        pausedTrackPath = null
        pausedPositionMs = 0L

        originalQueueOrder = queueSource
        _trackList.value = if (_isShuffleEnabled.value) {
            shuffleKeepingCurrent(queueSource, track)
        } else {
            queueSource
        }
        _currentTrack.value = track
        _currentIndex.value = _trackList.value.indexOfFirst { it.path == track.path }

        val result = withContext(Dispatchers.IO) {
            GlobalUtils.playAudioFile(track, deviceId, 0L, context)
        }
        if (result) {
            com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, track)
        }
        result
    }

    suspend fun play(track: AudioFile, deviceId: String, context: Context): Boolean =
        mutex.withLock {
            if (_currentTrack.value?.path == track.path && isPlaying.value) {
                return@withLock true
            }

            pausedTrackPath = null
            pausedPositionMs = 0L

            if (_trackList.value.none { it.path == track.path }) {
                val base = _libraryTracks.value.ifEmpty { listOf(track) }
                originalQueueOrder = base
                _trackList.value = if (_isShuffleEnabled.value) {
                    shuffleKeepingCurrent(base, track)
                } else base
            }

            _currentTrack.value = track
            _currentIndex.value = _trackList.value.indexOfFirst { it.path == track.path }

            val result = withContext(Dispatchers.IO) {
                GlobalUtils.playAudioFile(track, deviceId, 0L, context)
            }
            if (result) {
                com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, track)
            }
            result
        }

    suspend fun playAtIndex(index: Int, deviceId: String, context: Context): Boolean =
        mutex.withLock {
            val list = _trackList.value
            if (index !in list.indices) return@withLock false
            val track = list[index]

            pausedTrackPath = null
            pausedPositionMs = 0L
            _currentTrack.value = track
            _currentIndex.value = index

            val result = withContext(Dispatchers.IO) {
                GlobalUtils.playAudioFile(track, deviceId, 0L, context)
            }
            if (result) {
                com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, track)
            }
            result
        }

    suspend fun togglePlayPause(deviceId: String, context: Context): Boolean =
        mutex.withLock {
            if (isPlaying.value) {
                val currentPos = GlobalUtils.getCurrentPositionMs()
                pausedTrackPath = _currentTrack.value?.path
                pausedPositionMs = currentPos

                withContext(Dispatchers.IO) { GlobalUtils.pausePlayback() }
                true
            } else {
                val track = _currentTrack.value ?: return@withLock false
                val resumePos = if (pausedTrackPath == track.path) pausedPositionMs else 0L

                pausedTrackPath = null
                pausedPositionMs = 0L

                val result = withContext(Dispatchers.IO) {
                    GlobalUtils.playAudioFile(track, deviceId, resumePos, context)
                }
                if (result) {
                    com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, track)
                }
                result
            }
        }

    suspend fun pause(): Boolean = mutex.withLock {
        if (!isPlaying.value) return@withLock true
        val currentPos = GlobalUtils.getCurrentPositionMs()
        pausedTrackPath = _currentTrack.value?.path
        pausedPositionMs = currentPos
        withContext(Dispatchers.IO) { GlobalUtils.pausePlayback() }
        true
    }

    suspend fun playNext(deviceId: String, context: Context): Boolean =
        mutex.withLock {
            val list = _trackList.value
            if (list.isEmpty()) return@withLock false
            val next = if (_currentIndex.value + 1 < list.size) {
                _currentIndex.value + 1
            } else if (_repeatMode.value == RepeatMode.ALL) {
                0
            } else {
                return@withLock false
            }
            val track = list[next]

            pausedTrackPath = null
            pausedPositionMs = 0L
            _currentTrack.value = track
            _currentIndex.value = next

            val result = withContext(Dispatchers.IO) {
                GlobalUtils.playAudioFile(track, deviceId, 0L, context)
            }
            if (result) {
                com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, track)
            }
            result
        }

    suspend fun playPrevious(deviceId: String, context: Context): Boolean =
        mutex.withLock {
            val list = _trackList.value
            if (list.isEmpty()) return@withLock false
            val prev = if (_currentIndex.value - 1 >= 0) {
                _currentIndex.value - 1
            } else if (_repeatMode.value == RepeatMode.ALL) {
                list.lastIndex
            } else {
                return@withLock false
            }
            val track = list[prev]

            pausedTrackPath = null
            pausedPositionMs = 0L
            _currentTrack.value = track
            _currentIndex.value = prev

            val result = withContext(Dispatchers.IO) {
                GlobalUtils.playAudioFile(track, deviceId, 0L, context)
            }
            if (result) {
                com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, track)
            }
            result
        }

    suspend fun handleTrackCompleted(deviceId: String, context: Context) {
        val resolvedDevId = deviceId.ifBlank {
            GlobalUtils.getCurrentDeviceId() ?: GlobalUtils.SYSTEM_AUDIO_DEVICE_ID
        }
        when (_repeatMode.value) {
            RepeatMode.ONE -> {
                val track = _currentTrack.value ?: return
                play(track, resolvedDevId, context)
            }
            RepeatMode.ALL -> {
                playNext(resolvedDevId, context)
            }
            RepeatMode.OFF -> {
                val (cur, alreadyQueued, atEnd) = synchronized(queueLock) {
                    val c = _currentTrack.value
                    val list = _trackList.value
                    val idx = _currentIndex.value
                    Triple(c, list.mapTo(HashSet()) { it.path }, list.isEmpty() || idx >= list.lastIndex)
                }
                if (atEnd &&
                    _isAutoPlaySimilar.value &&
                    cur != null &&
                    !com.dxrkfuture.usbhuskplayer.Utils.RadioHistoryManager.isLiveRadioTrack(cur)
                ) {
                    val nextSimilar = com.dxrkfuture.usbhuskplayer.Utils.RecommendationEngine.pickNextSimilarTrack(
                        context = context,
                        seedTrack = cur,
                        tracks = _libraryTracks.value,
                        excludePaths = alreadyQueued,
                        favoritePaths = _favoritePaths.value
                    )
                    if (nextSimilar != null) {
                        synchronized(queueLock) {
                            val listNow = _trackList.value
                            val idxNow = _currentIndex.value
                            if (listNow.isEmpty() || idxNow >= listNow.lastIndex) {
                                addToQueue(nextSimilar)
                            }
                        }
                    }
                }
                playNext(resolvedDevId, context)
            }
        }
    }

    fun playNextInQueue(track: AudioFile) {
        synchronized(queueLock) {
            val list = _trackList.value.toMutableList()
            val cur = _currentTrack.value
            val existingIdx = list.indexOfFirst { it.path == track.path }
            if (cur == null) {
                if (existingIdx == -1) list.add(0, track)
                _trackList.value = list
                return
            }
            if (existingIdx == _currentIndex.value) return
            if (existingIdx != -1) list.removeAt(existingIdx)

            val curIdx = list.indexOfFirst { it.path == cur.path }.coerceAtLeast(0)
            val insertIdx = (curIdx + 1).coerceAtMost(list.size)
            list.add(insertIdx, track)
            _trackList.value = list
            _currentIndex.value = curIdx
        }
    }

    fun addToQueue(track: AudioFile) {
        synchronized(queueLock) {
            val list = _trackList.value.toMutableList()
            val existingIdx = list.indexOfFirst { it.path == track.path }
            if (existingIdx == _currentIndex.value) return
            if (existingIdx != -1) list.removeAt(existingIdx)
            list.add(track)
            _trackList.value = list
            val cur = _currentTrack.value
            if (cur != null) {
                _currentIndex.value = list.indexOfFirst { it.path == cur.path }
            }
        }
    }

    fun removeFromQueue(index: Int) {
        synchronized(queueLock) {
            val list = _trackList.value.toMutableList()
            if (index !in list.indices || index == _currentIndex.value) return
            list.removeAt(index)
            _trackList.value = list
            val cur = _currentTrack.value
            if (cur != null) {
                _currentIndex.value = list.indexOfFirst { it.path == cur.path }
            }
        }
    }

    suspend fun refreshFavoritesAndPlaylists(context: Context) = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        _favoritePaths.value = db.favoriteTrackDao().getAllPaths().toSet()
        _playlists.value = db.playlistDao().getAllPlaylists().map { pl ->
            PlaylistSummary(
                id = pl.id,
                name = pl.name,
                trackCount = db.playlistDao().getTrackCount(pl.id),
                createdAt = pl.createdAt
            )
        }
    }

    suspend fun toggleFavorite(trackPath: String, context: Context): Boolean {
        val db = AppDatabase.getDatabase(context)
        val currentlyFav = _favoritePaths.value.contains(trackPath)
        withContext(Dispatchers.IO) {
            if (currentlyFav) {
                db.favoriteTrackDao().delete(trackPath)
            } else {
                db.favoriteTrackDao().insert(FavoriteTrackEntity(trackPath))
            }
        }
        _favoritePaths.value = if (currentlyFav) {
            _favoritePaths.value - trackPath
        } else {
            _favoritePaths.value + trackPath
        }
        return !currentlyFav
    }

    suspend fun createPlaylist(name: String, context: Context): Long {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return -1L
        val id = withContext(Dispatchers.IO) {
            AppDatabase.getDatabase(context).playlistDao()
                .insertPlaylist(PlaylistEntity(name = trimmed))
        }
        refreshFavoritesAndPlaylists(context)
        return id
    }

    suspend fun renamePlaylist(playlistId: Long, newName: String, context: Context) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        withContext(Dispatchers.IO) {
            AppDatabase.getDatabase(context).playlistDao().renamePlaylist(playlistId, trimmed)
        }
        refreshFavoritesAndPlaylists(context)
    }

    suspend fun deletePlaylist(playlistId: Long, context: Context) {
        withContext(Dispatchers.IO) {
            AppDatabase.getDatabase(context).playlistDao().deletePlaylist(playlistId)
        }
        refreshFavoritesAndPlaylists(context)
    }

    suspend fun addTrackToPlaylist(playlistId: Long, trackPath: String, context: Context) {
        withContext(Dispatchers.IO) {
            val dao = AppDatabase.getDatabase(context).playlistDao()
            val nextPos = dao.getMaxPosition(playlistId) + 1
            dao.insertTrack(
                PlaylistTrackEntity(
                    playlistId = playlistId,
                    trackPath = trackPath,
                    position = nextPos
                )
            )
        }
        refreshFavoritesAndPlaylists(context)
    }

    suspend fun removeTrackFromPlaylist(playlistId: Long, trackPath: String, context: Context) {
        withContext(Dispatchers.IO) {
            AppDatabase.getDatabase(context).playlistDao().removeTrack(playlistId, trackPath)
        }
        refreshFavoritesAndPlaylists(context)
    }

    suspend fun getPlaylistTracks(playlistId: Long, context: Context): List<AudioFile> {
        val paths = withContext(Dispatchers.IO) {
            AppDatabase.getDatabase(context).playlistDao().getTrackPaths(playlistId)
        }
        val byPath = _libraryTracks.value.associateBy { it.path }
        val byQueue = _trackList.value.associateBy { it.path }
        return paths.mapNotNull { path ->
            byPath[path] ?: byQueue[path] ?: if (com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl(path)) {
                val tail = path.substringBefore('?').substringAfterLast('/').ifBlank {
                    com.dxrkfuture.usbhuskplayer.streaming.extractSafeHost(path).ifBlank { path }
                }
                val decodedName = try {
                    java.net.URLDecoder.decode(tail, "UTF-8")
                } catch (_: Exception) {
                    tail
                }
                val title = decodedName.substringBeforeLast('.').ifBlank { decodedName }
                val ext = decodedName.substringAfterLast('.', "").lowercase()
                AudioFile(
                    name = title,
                    path = path,
                    extension = ext,
                    metadata = buildMap {
                        put("title", title)
                        val host = com.dxrkfuture.usbhuskplayer.streaming.extractSafeHost(path)
                        if (host.isNotBlank()) put("artist", host)
                    }
                )
            } else {
                null
            }
        }
    }

    suspend fun removeTrack(
        track: AudioFile,
        deleteFile: Boolean,
        deviceId: String,
        context: Context
    ): Boolean = mutex.withLock {
        val wasCurrent = _currentTrack.value?.path == track.path
        val oldIndex = _currentIndex.value

        withContext(Dispatchers.IO) {
            val db = AppDatabase.getDatabase(context)
            db.audioMetadataDao().delete(track.path)
            db.favoriteTrackDao().delete(track.path)
            db.playlistDao().removeTrackFromAllPlaylists(track.path)
            CoverFileManager.deleteCover(context, track.path)
            if (deleteFile) {
                try {
                    File(track.path).delete()
                } catch (e: Exception) {
                    logError("Failed to delete file: ${track.path}", e)
                }
            }
        }

        refreshFavoritesAndPlaylists(context)

        _favoritePaths.value = _favoritePaths.value - track.path
        _libraryTracks.value = _libraryTracks.value.filterNot { it.path == track.path }
        originalQueueOrder = originalQueueOrder.filterNot { it.path == track.path }
        val newList = _trackList.value.filterNot { it.path == track.path }
        _trackList.value = newList

        if (wasCurrent) {
            pausedTrackPath = null
            pausedPositionMs = 0L
            if (newList.isEmpty()) {
                _currentTrack.value = null
                _currentIndex.value = -1
                withContext(Dispatchers.IO) { GlobalUtils.stopPlayback() }
                com.dxrkfuture.usbhuskplayer.AudioPlaybackService.stopService(context)
            } else {
                val nextIdx = oldIndex.coerceIn(0, newList.size - 1)
                val nextTrack = newList[nextIdx]
                _currentTrack.value = nextTrack
                _currentIndex.value = nextIdx
                if (isPlaying.value) {
                    val started = withContext(Dispatchers.IO) {
                        GlobalUtils.playAudioFile(nextTrack, deviceId, 0L, context)
                    }
                    if (started) {
                        com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, nextTrack)
                    }
                } else {
                    withContext(Dispatchers.IO) { GlobalUtils.pausePlayback() }
                }
            }
        } else {
            val cur = _currentTrack.value
            if (cur != null) {
                _currentIndex.value = newList.indexOfFirst { it.path == cur.path }
            }
        }
        true
    }

    suspend fun stop(context: Context? = null) = mutex.withLock {
        pausedTrackPath = null
        pausedPositionMs = 0L
        withContext(Dispatchers.IO) { GlobalUtils.stopPlayback() }
        context?.let {
            com.dxrkfuture.usbhuskplayer.AudioPlaybackService.stopService(it)
        }
    }

    suspend fun detachUsbDac(): Boolean = mutex.withLock {
        if (isPlaying.value) {
            val currentPos = GlobalUtils.getCurrentPositionMs()
            pausedTrackPath = _currentTrack.value?.path
            pausedPositionMs = currentPos
        }
        withContext(Dispatchers.IO) { GlobalUtils.detachUsbDac() }
    }

    suspend fun attachUsbDac(
        deviceId: String? = null,
        context: Context
    ): GlobalUtils.UsbAttachResult = mutex.withLock {
        withContext(Dispatchers.IO) { GlobalUtils.attachUsbDac(deviceId, context) }
    }

    /**
     * Переключает устройство вывода. Если трек сейчас играет —
     * плавно перезапускает его с текущей позиции на новом устройстве.
     * Если на паузе и уходим с USB — освобождает USB ЦАП для других приложений.
     */
    suspend fun switchOutputDevice(newDeviceId: String, context: Context) = mutex.withLock {
        val wasPlaying = isPlaying.value
        val track = _currentTrack.value
        val pos = if (wasPlaying) GlobalUtils.getCurrentPositionMs() else pausedPositionMs

        withContext(Dispatchers.IO) { GlobalUtils.stopPlayback() }
        GlobalUtils.clearUsbDetachedFlag()
        GlobalUtils.updateActiveDeviceId(newDeviceId)

        if (wasPlaying && track != null) {
            pausedTrackPath = null
            pausedPositionMs = 0L
            val started = withContext(Dispatchers.IO) {
                GlobalUtils.playAudioFile(track, newDeviceId, pos, context)
            }
            if (started) {
                com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, track)
            }
        } else {
            if (track != null) {
                pausedTrackPath = track.path
                pausedPositionMs = pos
            }
            if (newDeviceId.startsWith("usb_")) {
                withContext(Dispatchers.IO) { GlobalUtils.attachUsbDac(newDeviceId, context) }
            }
        }
    }

    fun resetState() {
        _libraryTracks.value = emptyList()
        _currentTrack.value = null
        _trackList.value = emptyList()
        _currentIndex.value = -1
        _isShuffleEnabled.value = false
        _repeatMode.value = RepeatMode.OFF
        _favoritePaths.value = emptySet()
        _playlists.value = emptyList()
        originalQueueOrder = emptyList()
        pausedTrackPath = null
        pausedPositionMs = 0L
        hasRestoredFromDb = false
    }

    suspend fun restoreFromDb(context: Context, forceRefresh: Boolean = false) {
        // Activity re-creation (rotation) must not re-read the whole library and
        // must not reset the current track/queue.
        if (hasRestoredFromDb && !forceRefresh && _libraryTracks.value.isNotEmpty()) {
            return
        }
        val db = AppDatabase.getDatabase(context)
        val allTracks = withContext(Dispatchers.IO) {
            db.audioMetadataDao().getAllAudioFilesByName().map { entity ->
                AudioFile(
                    name = entity.title.ifBlank { File(entity.path).nameWithoutExtension },
                    path = entity.path,
                    extension = File(entity.path).extension,
                    lastModified = entity.lastModified,
                    metadata = buildMap {
                        entity.artist.takeIf { it.isNotBlank() }?.let { put("artist", it) }
                        entity.album.takeIf { it.isNotBlank() }?.let { put("album", it) }
                        entity.albumArtist.takeIf { it.isNotBlank() }?.let { put("albumArtist", it) }
                        if (entity.track > 0) put("track", entity.track.toString())
                        if (entity.disc > 0) put("disc", entity.disc.toString())
                        if (entity.year > 0) put("year", entity.year.toString())
                        entity.coverPath?.let { put("coverPath", it) }
                        put("sampleRate", entity.sampleRate.toString())
                        put("bitsPerSample", entity.bitsPerSample.toString())
                        put("duration", entity.duration.toString())
                    }
                )
            }
        }
        _libraryTracks.value = allTracks
        val byPath = allTracks.associateBy { it.path }

        val shouldInitQueue = !hasRestoredFromDb ||
            synchronized(queueLock) { _trackList.value.isEmpty() && _currentTrack.value == null }

        if (shouldInitQueue) {
            val activePath = _currentTrack.value?.path
                ?: withContext(Dispatchers.IO) { db.playbackStateDao().getState()?.currentFilePath }
            synchronized(queueLock) {
                originalQueueOrder = allTracks
                _trackList.value = if (_isShuffleEnabled.value) {
                    shuffleKeepingCurrent(allTracks, _currentTrack.value)
                } else {
                    allTracks
                }
                if (activePath != null) {
                    val track = byPath[activePath]
                    if (track != null) {
                        _currentTrack.value = track
                        _currentIndex.value = _trackList.value.indexOfFirst { it.path == activePath }
                    }
                }
            }
        } else {
            // Preserve active album / playlist / mix / radio queue across periodic library scans
            synchronized(queueLock) {
                fun refreshEntry(entry: AudioFile): AudioFile? {
                    if (com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl(entry.path)) return entry
                    return byPath[entry.path]
                }
                originalQueueOrder = originalQueueOrder.mapNotNull(::refreshEntry)
                val updatedQueue = _trackList.value.mapNotNull(::refreshEntry)
                _trackList.value = updatedQueue
                val cur = _currentTrack.value
                if (cur != null) {
                    val refreshedCur = refreshEntry(cur) ?: cur
                    _currentTrack.value = refreshedCur
                    _currentIndex.value = updatedQueue.indexOfFirst { it.path == refreshedCur.path }
                }
            }
        }

        refreshFavoritesAndPlaylists(context)
        hasRestoredFromDb = true
    }

    fun hasNext(): Boolean {
        val list = _trackList.value
        if (list.isEmpty()) return false
        return _repeatMode.value == RepeatMode.ALL || _currentIndex.value < list.size - 1
    }

    fun hasPrev(): Boolean {
        val list = _trackList.value
        if (list.isEmpty()) return false
        return _repeatMode.value == RepeatMode.ALL || _currentIndex.value > 0
    }

    fun seekTo(positionMs: Long): Boolean {
        val cur = _currentTrack.value
        if (cur != null) {
            val isLive = cur.metadata["isLiveStream"] == "true"
            val dur = GlobalUtils.getCurrentTrackDurationMs()
                .takeIf { it > 0 }
                ?: cur.metadata["duration"]?.toLongOrNull()
                ?: 0L
            if (isLive || (com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl(cur.path) && dur <= 0L)) {
                return false
            }
        }
        pausedPositionMs = positionMs
        return GlobalUtils.seekTo(positionMs)
    }
}