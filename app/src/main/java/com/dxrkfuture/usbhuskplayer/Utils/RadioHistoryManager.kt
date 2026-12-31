package com.dxrkfuture.usbhuskplayer.Utils

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class RadioDownloadedMatch(
    val radioEntry: RadioHistoryEntity,
    val localTrack: AudioFile
)

object RadioHistoryManager {
    private const val UNSAVED_HISTORY_LIMIT = 150
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _history = MutableStateFlow<List<RadioHistoryEntity>>(emptyList())
    val history: StateFlow<List<RadioHistoryEntity>> = _history.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        val app = context.applicationContext
        if (appContext == null) {
            appContext = app
        }
        refresh(app)
    }

    fun isLiveRadioTrack(track: AudioFile?): Boolean {
        track ?: return false
        if (track.metadata["isLiveStream"] == "true") return true
        if (!isNetworkStreamUrl(track.path)) return false
        val durationMs = track.metadata["duration"]?.toLongOrNull() ?: 0L
        return durationMs <= 0L
    }

    fun formatRadioCopyText(artist: String, title: String): String {
        val cleanArtist = artist.trim()
        val cleanTitle = title.trim()
        return when {
            cleanArtist.isNotEmpty() && cleanTitle.isNotEmpty() -> "$cleanArtist - $cleanTitle"
            cleanTitle.isNotEmpty() -> cleanTitle
            else -> cleanArtist
        }
    }

    fun isMeaningfulRadioTrack(
        stationName: String,
        artist: String,
        title: String,
        fallbackRadioLabel: String = "Internet Radio"
    ): Boolean {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return false
        if (stationName.isNotBlank() && cleanTitle.equals(stationName.trim(), ignoreCase = true)) {
            return false
        }
        if (cleanTitle.equals(fallbackRadioLabel.trim(), ignoreCase = true)) {
            return false
        }
        // If no real title beyond generic station/artist text and artist is also empty/generic, skip
        val cleanArtist = artist.trim()
        if (cleanArtist.equals(cleanTitle, ignoreCase = true) && cleanTitle.equals(stationName.trim(), ignoreCase = true)) {
            return false
        }
        return true
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        appContext = app
        scope.launch {
            reloadFromDb(app)
        }
    }

    fun recordLiveTrack(
        context: Context? = null,
        streamUrl: String,
        stationName: String,
        artist: String,
        title: String
    ) {
        val app = (context ?: appContext)?.applicationContext ?: return
        appContext = app
        val fallbackLabel = app.getString(R.string.streaming_internet_radio)
        if (!isMeaningfulRadioTrack(stationName, artist, title, fallbackLabel)) return

        val cleanTitle = title.trim()
        val cleanArtist = resolveDisplayArtist(stationName, artist, fallbackLabel)
        val cleanStation = stationName.trim()

        scope.launch {
            mutex.withLock {
                val dao = AppDatabase.getDatabase(app).radioHistoryDao()
                val existing = dao.findByArtistAndTitle(cleanArtist, cleanTitle)
                val now = System.currentTimeMillis()
                if (existing != null) {
                    dao.touchEntry(existing.id, now, cleanStation, streamUrl)
                } else {
                    dao.insert(
                        RadioHistoryEntity(
                            artist = cleanArtist,
                            title = cleanTitle,
                            stationName = cleanStation,
                            streamUrl = streamUrl,
                            heardAt = now,
                            isSaved = false
                        )
                    )
                    dao.trimUnsaved(UNSAVED_HISTORY_LIMIT)
                }
                _history.value = dao.getAll().sortedByDescending { it.heardAt }
            }
        }
    }

    fun toggleSaved(context: Context, entry: RadioHistoryEntity) {
        val app = context.applicationContext
        appContext = app
        scope.launch {
            mutex.withLock {
                val dao = AppDatabase.getDatabase(app).radioHistoryDao()
                dao.setSaved(entry.id, !entry.isSaved)
                _history.value = dao.getAll().sortedByDescending { it.heardAt }
            }
        }
    }

    fun toggleSavedForLiveTrack(
        context: Context,
        streamUrl: String,
        stationName: String,
        artist: String,
        title: String,
        onResult: (Boolean) -> Unit = {}
    ) {
        val app = context.applicationContext
        appContext = app
        val fallbackLabel = app.getString(R.string.streaming_internet_radio)
        val cleanTitle = title.trim().ifEmpty { stationName.trim() }
        if (cleanTitle.isEmpty()) return
        val cleanArtist = resolveDisplayArtist(stationName, artist, fallbackLabel)
        val cleanStation = stationName.trim()

        scope.launch {
            val newSavedState = mutex.withLock {
                val dao = AppDatabase.getDatabase(app).radioHistoryDao()
                val existing = dao.findByArtistAndTitle(cleanArtist, cleanTitle)
                val targetState = if (existing != null) {
                    val updated = !existing.isSaved
                    dao.setSaved(existing.id, updated)
                    updated
                } else {
                    dao.insert(
                        RadioHistoryEntity(
                            artist = cleanArtist,
                            title = cleanTitle,
                            stationName = cleanStation,
                            streamUrl = streamUrl,
                            heardAt = System.currentTimeMillis(),
                            isSaved = true
                        )
                    )
                    true
                }
                _history.value = dao.getAll().sortedByDescending { it.heardAt }
                targetState
            }
            launch(Dispatchers.Main) {
                onResult(newSavedState)
            }
        }
    }

    fun isTrackSaved(
        historyList: List<RadioHistoryEntity>,
        stationName: String,
        artist: String,
        title: String,
        fallbackRadioLabel: String = "Internet Radio"
    ): Boolean {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return false
        val cleanArtist = resolveDisplayArtist(stationName, artist, fallbackRadioLabel)
        return historyList.any {
            it.isSaved &&
                it.title.equals(cleanTitle, ignoreCase = true) &&
                it.artist.equals(cleanArtist, ignoreCase = true)
        }
    }

    fun clearUnsaved(context: Context) {
        val app = context.applicationContext
        appContext = app
        scope.launch {
            mutex.withLock {
                val dao = AppDatabase.getDatabase(app).radioHistoryDao()
                dao.clearUnsaved()
                _history.value = dao.getAll().sortedByDescending { it.heardAt }
            }
        }
    }

    fun deleteEntry(context: Context, id: Long) {
        val app = context.applicationContext
        appContext = app
        scope.launch {
            mutex.withLock {
                val dao = AppDatabase.getDatabase(app).radioHistoryDao()
                dao.deleteById(id)
                _history.value = dao.getAll().sortedByDescending { it.heardAt }
            }
        }
    }

    fun copyTrackToClipboard(context: Context, artist: String, title: String) {
        val text = formatRadioCopyText(artist, title)
        if (text.isBlank()) return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("radio_track", text))
        Toast.makeText(
            context,
            AppLanguageManager.getString(context, R.string.radio_history_copied_toast, text),
            Toast.LENGTH_SHORT
        ).show()
    }

    fun matchSavedRadioToLocalTracks(
        savedRadio: List<RadioHistoryEntity>,
        localTracks: List<AudioFile>
    ): List<RadioDownloadedMatch> {
        val savedOnly = savedRadio.filter { it.isSaved }
        if (savedOnly.isEmpty() || localTracks.isEmpty()) return emptyList()

        val pureLocalTracks = localTracks.filter { !isNetworkStreamUrl(it.path) }
        if (pureLocalTracks.isEmpty()) return emptyList()

        return savedOnly.mapNotNull { entry ->
            val radioTitle = normalizeForMatch(entry.title)
            if (radioTitle.isEmpty()) return@mapNotNull null
            val radioArtist = normalizeForMatch(entry.artist)

            val matchedLocal = pureLocalTracks.firstOrNull { local ->
                val localTitleRaw = local.metadata["title"]?.takeIf { it.isNotBlank() } ?: local.name
                val localTitle = normalizeForMatch(localTitleRaw)
                val localArtist = normalizeForMatch(local.metadata["artist"].orEmpty())

                val titleMatches = localTitle == radioTitle ||
                    (radioTitle.length >= 4 && localTitle.contains(radioTitle)) ||
                    (localTitle.length >= 4 && radioTitle.contains(localTitle))

                if (!titleMatches) return@firstOrNull false

                if (radioArtist.isEmpty() || localArtist.isEmpty()) {
                    // Fallback: sometimes filename contains "Artist - Title" when metadata lacks artist
                    val normalizedName = normalizeForMatch(local.name)
                    radioArtist.isEmpty() || normalizedName.contains(radioArtist)
                } else {
                    localArtist == radioArtist ||
                        localArtist.contains(radioArtist) ||
                        radioArtist.contains(localArtist)
                }
            }

            matchedLocal?.let { RadioDownloadedMatch(entry, it) }
        }.distinctBy { it.localTrack.path }
    }

    private fun resolveDisplayArtist(
        stationName: String,
        artist: String,
        fallbackRadioLabel: String
    ): String {
        val trimmed = artist.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.equals(fallbackRadioLabel.trim(), ignoreCase = true)) return ""
        if (stationName.isNotBlank() && trimmed.equals(stationName.trim(), ignoreCase = true)) return ""
        return trimmed
    }

    private fun normalizeForMatch(raw: String): String {
        return raw.lowercase()
            .replace(Regex("\\s+"), " ")
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private suspend fun reloadFromDb(app: Context) {
        mutex.withLock {
            _history.value = AppDatabase.getDatabase(app).radioHistoryDao().getAll().sortedByDescending { it.heardAt }
        }
    }
}
