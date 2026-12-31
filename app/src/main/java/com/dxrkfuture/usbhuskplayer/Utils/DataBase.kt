package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.util.Log
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Entity(tableName = "audio_metadata")
data class AudioMetadataEntity(
    @PrimaryKey val path: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val genre: String = "",
    val year: Int = 0,
    val track: Int = 0,
    val disc: Int = 0,
    val composer: String = "",
    val comment: String = "",
    val albumArtist: String = "",
    val isrc: String = "",
    val encoder: String = "",
    val mood: String = "",
    val lyrics: String = "",
    val sampleRate: Int = 44100,
    val channels: Int = 2,
    val bitsPerSample: Int = 16,
    val format: String = "S16_LE",
    val duration: Long = 0,
    val bitRate: Long = 0,
    val codec: String = "",
    val lastModified: Long = 0,
    val fileSize: Long = 0,
    val coverPath: String? = null,
    val coverMimeType: String? = null,
    val coverWidth: Int = 0,
    val coverHeight: Int = 0,
    val replayGainDb: Float? = null,
    val replayGainPeak: Float? = null,
    val integratedLufs: Float? = null,
    val bpm: Float? = null,
    val loudnessRange: Float? = null,
    val bassRatio: Float? = null,
    val midRatio: Float? = null,
    val highRatio: Float? = null,
    val crestDb: Float? = null
)

data class TrackTimestamp(
    val path: String,
    val lastModified: Long
)

@Entity(tableName = "library_state")
data class LibraryStateEntity(
    @PrimaryKey val id: Int = 0,
    val viewType: String = "All",
    val selectedAlbum: String? = null,
    val selectedArtist: String? = null,
    val searchText: String? = null,
    val sortOption: String? = null,
    val lastUpdated: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "current_track_index")
    val currentTrackIndex: Int = 0,
    @ColumnInfo(name = "current_track_path")
    val currentTrackPath: String? = null
)

@Entity(tableName = "music_folders")
data class MusicFolder(
    @PrimaryKey val path: String
)

@Entity(tableName = "app_settings")
data class AppSettings(
    @PrimaryKey val id: Int = 0,
    val deviceId: String = "",
    val musicFolder: String = "",
    val lastPlayedFile: String = "",
    val debug: Boolean = false,
    @ColumnInfo(name = "buffer_size")
    val bufferSize: Int = 1024
)

@Entity(tableName = "playback_state")
data class PlaybackStateEntity(
    @PrimaryKey val id: Int = 0,
    val currentFilePath: String? = null,
    val playbackPosition: Long = 0,
    val isPlaying: Boolean = false,
    val lastUpdated: Long = System.currentTimeMillis()
)

@Entity(tableName = "settings")
data class SettingsEntity(
    @PrimaryKey
    val key: String,
    val value: String,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "resample_settings")
data class ResampleSettingsEntity(
    @PrimaryKey val id: Int = 0,
    @ColumnInfo(name = "sample_rate_map")
    val sampleRateMap: Map<String, Int>,
    @ColumnInfo(name = "bit_depth_map")
    val bitDepthMap: Map<String, Int>,
    @ColumnInfo(name = "format_map")
    val formatMap: Map<String, String>
)

@Entity(tableName = "search_history")
data class SearchHistoryEntity(
    @PrimaryKey val query: String,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "favorite_tracks")
data class FavoriteTrackEntity(
    @PrimaryKey val path: String,
    val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long = System.currentTimeMillis()
)

// ─── DSP / AutoEQ Entities ───────────────────────────────────────────────────

@Entity(tableName = "eq_profiles")
data class EqProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val preampDb: Float = 0f,
    val bandsJson: String = "[]",          // JSON List<EqBandDto>
    val sourceHeadphone: String? = null,   // "Мои наушники"
    val targetHeadphone: String? = null,   // "Целевые наушники" или "AutoEQ Target"
    val originalCurveJson: String? = null, // JSON List<FreqPointDto>
    val targetCurveJson: String? = null,   // JSON List<FreqPointDto>
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "dsp_settings")
data class DspSettingsEntity(
    @PrimaryKey val id: Int = 0,
    val preampDb: Float = 0f,
    val eqEnabled: Boolean = false,
    val activeProfileId: Long = -1L,
    val monoMode: Boolean = false,
    val balance: Float = 0f,
    val stereoWidth: Float = 1f,
    val crossfeedEnabled: Boolean = false,
    val crossfeedLevel: Float = 0.35f,
    val reverbEnabled: Boolean = false,
    val reverbRoomSize: Float = 0.5f,
    val reverbDamping: Float = 0.5f,
    val reverbWet: Float = 0.25f,
    val limiterEnabled: Boolean = false,
    val limiterThresholdDb: Float = -0.5f,
    val limiterReleaseMs: Float = 80f
)

@Entity(tableName = "route_dsp_chains")
data class RouteDspChainEntity(
    @PrimaryKey val routeKey: String, // "usb_dac", "speaker", "bluetooth", "wired"
    val masterEnabled: Boolean = true,
    val activePresetId: Long = -1L,
    val nodesJson: String = "[]",
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "dsp_chain_presets")
data class DspChainPresetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val targetRouteKey: String = "", // "" = универсальный, либо "speaker"/"usb_dac"/"bluetooth"/"wired"
    val nodesJson: String = "[]",
    val isBuiltIn: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "autoeq_index")
data class AutoEqEntryEntity(
    @PrimaryKey val path: String, // напр. "oratory1990/over-ear/Sennheiser%20HD%20600"
    val name: String,
    val source: String,
    val formFactor: String
)

@Entity(tableName = "autoeq_cache")
data class AutoEqCacheEntity(
    @PrimaryKey val path: String,
    val csvData: String?,
    val parametricEqText: String?,
    val cachedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "radio_track_history")
data class RadioHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val artist: String = "",
    val title: String = "",
    val stationName: String = "",
    val streamUrl: String = "",
    val heardAt: Long = System.currentTimeMillis(),
    val isSaved: Boolean = false
)

@Entity(
    tableName = "monthly_listening_stats",
    primaryKeys = ["yearMonth", "trackPath"]
)
data class MonthlyListeningStatEntity(
    val yearMonth: Int,
    val trackPath: String,
    val trackTitle: String = "",
    val artist: String = "",
    val genre: String = "",
    val coverPath: String? = null,
    val playCount: Int = 0,
    val completedCount: Int = 0,
    val skipCount: Int = 0,
    val listenedMs: Long = 0L,
    val lastPlayedAt: Long = 0L
)

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "trackPath"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("playlistId"), Index("trackPath")]
)
data class PlaylistTrackEntity(
    val playlistId: Long,
    val trackPath: String,
    val position: Int = 0,
    val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "stream_sources")
data class StreamSourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String, // "RADIO", "OPENSUBSONIC", "WEBDAV", "FTP"
    val name: String,
    val url: String,
    val port: Int = 21,
    val path: String = "/",
    val username: String = "",
    val password: String = "",
    val faviconUrl: String? = null,
    val codec: String = "",
    val bitrate: Int = 0,
    val country: String = "",
    val stationUuid: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

class Converters {
    @TypeConverter
    fun fromStringMap(map: Map<String, String>): String = Gson().toJson(map)

    @TypeConverter
    fun toStringMap(json: String): Map<String, String> {
        val type = TypeToken.getParameterized(
            Map::class.java, String::class.java, String::class.java
        ).type
        return Gson().fromJson(json, type)
    }

    @TypeConverter
    fun fromIntMap(map: Map<String, Int>): String = Gson().toJson(map)

    @TypeConverter
    fun toIntMap(json: String): Map<String, Int> {
        val type = TypeToken.getParameterized(
            Map::class.java, String::class.java, Integer::class.java
        ).type
        return Gson().fromJson(json, type)
    }
}

@Dao
interface AudioMetadataDao {
    @Query("SELECT * FROM audio_metadata WHERE path = :path LIMIT 1")
    suspend fun getMetadata(path: String): AudioMetadataEntity?

    @Query("SELECT path, lastModified FROM audio_metadata")
    suspend fun getAllPathAndLastModified(): List<TrackTimestamp>

    @Query("SELECT path FROM audio_metadata WHERE replayGainDb IS NULL OR bpm IS NULL")
    suspend fun getPathsMissingReplayGain(): List<String>

    @Query(
        "UPDATE audio_metadata SET replayGainDb = :gainDb, replayGainPeak = :peak, integratedLufs = :lufs, " +
            "bpm = :bpm, loudnessRange = :lra, bassRatio = :bass, midRatio = :mid, highRatio = :high, crestDb = :crest " +
            "WHERE path = :path"
    )
    suspend fun updateReplayGain(
        path: String,
        gainDb: Float,
        peak: Float,
        lufs: Float,
        bpm: Float? = null,
        lra: Float? = null,
        bass: Float? = null,
        mid: Float? = null,
        high: Float? = null,
        crest: Float? = null
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: AudioMetadataEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<AudioMetadataEntity>)

    @Query("SELECT * FROM audio_metadata ORDER BY title")
    suspend fun getAllAudioFilesByName(): List<AudioMetadataEntity>

    @Query("DELETE FROM audio_metadata WHERE path = :path")
    suspend fun delete(path: String)

    @Query("SELECT COUNT(*) FROM audio_metadata")
    suspend fun count(): Int

    @Query("SELECT path FROM audio_metadata")
    suspend fun getAllPaths(): List<String>

    @Query("DELETE FROM audio_metadata WHERE path IN (:paths)")
    suspend fun deleteByPaths(paths: List<String>)

    @Query("DELETE FROM audio_metadata WHERE path NOT IN (:paths)")
    suspend fun cleanupOrphanedEntries(paths: List<String>)

    @Query("SELECT * FROM audio_metadata")
    suspend fun getAll(): List<AudioMetadataEntity>

    @Query("DELETE FROM audio_metadata")
    suspend fun deleteAll()

    @Query("""
        SELECT * FROM audio_metadata 
        WHERE title LIKE '%' || :query || '%' 
           OR artist LIKE '%' || :query || '%' 
           OR album LIKE '%' || :query || '%'
    """)
    suspend fun search(query: String): List<AudioMetadataEntity>
}

@Dao
interface LibraryStateDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveState(state: LibraryStateEntity)

    @Query("SELECT * FROM library_state WHERE id = 0")
    suspend fun getState(): LibraryStateEntity?
}

@Dao
interface MusicFolderDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(folder: MusicFolder)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(folders: List<MusicFolder>)

    @Query("SELECT * FROM music_folders")
    suspend fun getAll(): List<MusicFolder>

    @Query("DELETE FROM music_folders WHERE path = :path")
    suspend fun delete(path: String)

    @Query("DELETE FROM music_folders")
    suspend fun deleteAll()
}

@Dao
interface AppSettingsDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSettings(settings: AppSettings)

    @Query("SELECT * FROM app_settings WHERE id = 0")
    suspend fun getSettings(): AppSettings?

    @Query("SELECT debug FROM app_settings WHERE id = 0")
    suspend fun getDebugFlag(): Boolean?

    @Query("UPDATE app_settings SET debug = :debug WHERE id = 0")
    suspend fun updateDebugFlag(debug: Boolean)

    @Query("SELECT buffer_size FROM app_settings WHERE id = 0")
    suspend fun getBufferSize(): Int?

    @Query("UPDATE app_settings SET buffer_size = :bufferSize WHERE id = 0")
    suspend fun updateBufferSize(bufferSize: Int)
}

@Dao
interface PlaybackStateDao {
    @Query("SELECT * FROM playback_state WHERE id = 0 LIMIT 1")
    suspend fun getState(): PlaybackStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveState(state: PlaybackStateEntity)
}

@Dao
interface ResampleSettingsDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSettings(settings: ResampleSettingsEntity)

    @Query("SELECT * FROM resample_settings WHERE id = 0")
    suspend fun getSettings(): ResampleSettingsEntity?
}

@Dao
interface SearchHistoryDao {
    @Query("SELECT * FROM search_history ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 15): List<SearchHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: SearchHistoryEntity)

    @Query("DELETE FROM search_history WHERE `query` = :query")
    suspend fun delete(query: String)

    @Query("SELECT * FROM search_history")
    suspend fun getAll(): List<SearchHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<SearchHistoryEntity>)

    @Query("DELETE FROM search_history")
    suspend fun clearAll()
}

@Dao
interface FavoriteTrackDao {
    @Query("SELECT path FROM favorite_tracks ORDER BY addedAt DESC")
    suspend fun getAllPaths(): List<String>

    @Query("SELECT * FROM favorite_tracks")
    suspend fun getAll(): List<FavoriteTrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: FavoriteTrackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<FavoriteTrackEntity>)

    @Query("DELETE FROM favorite_tracks WHERE path = :path")
    suspend fun delete(path: String)
}

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    suspend fun getAllPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist_tracks")
    suspend fun getAllPlaylistTracks(): List<PlaylistTrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylists(playlists: List<PlaylistEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistTracks(tracks: List<PlaylistTrackEntity>)

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    suspend fun renamePlaylist(id: Long, name: String)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: Long)

    @Query("SELECT trackPath FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY position ASC, addedAt ASC")
    suspend fun getTrackPaths(playlistId: Long): List<String>

    @Query("SELECT COUNT(*) FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun getTrackCount(playlistId: Long): Int

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun getMaxPosition(playlistId: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTrack(entry: PlaylistTrackEntity)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackPath = :trackPath")
    suspend fun removeTrack(playlistId: Long, trackPath: String)

    @Query("DELETE FROM playlist_tracks WHERE trackPath = :trackPath")
    suspend fun removeTrackFromAllPlaylists(trackPath: String)
}

@Dao
interface EqProfileDao {
    @Query("SELECT * FROM eq_profiles ORDER BY updatedAt DESC")
    suspend fun getAll(): List<EqProfileEntity>

    @Query("SELECT * FROM eq_profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): EqProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(profile: EqProfileEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(profiles: List<EqProfileEntity>)

    @Query("DELETE FROM eq_profiles WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface DspSettingsDao {
    @Query("SELECT * FROM dsp_settings WHERE id = 0 LIMIT 1")
    suspend fun get(): DspSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(entity: DspSettingsEntity)
}

@Dao
interface DspChainDao {
    @Query("SELECT * FROM route_dsp_chains WHERE routeKey = :routeKey LIMIT 1")
    suspend fun getRouteChain(routeKey: String): RouteDspChainEntity?

    @Query("SELECT * FROM route_dsp_chains")
    suspend fun getAllRouteChains(): List<RouteDspChainEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveRouteChain(entity: RouteDspChainEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRouteChains(chains: List<RouteDspChainEntity>)

    @Query("SELECT * FROM dsp_chain_presets ORDER BY isBuiltIn DESC, updatedAt DESC")
    suspend fun getAllPresets(): List<DspChainPresetEntity>

    @Query("SELECT * FROM dsp_chain_presets WHERE id = :id LIMIT 1")
    suspend fun getPresetById(id: Long): DspChainPresetEntity?

    @Query("SELECT COUNT(*) FROM dsp_chain_presets WHERE isBuiltIn = 1")
    suspend fun countBuiltInPresets(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPreset(preset: DspChainPresetEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPresets(presets: List<DspChainPresetEntity>)

    @Query("DELETE FROM dsp_chain_presets WHERE id = :id")
    suspend fun deletePresetById(id: Long)

    @Query("DELETE FROM dsp_chain_presets WHERE isBuiltIn = 1")
    suspend fun deleteBuiltInPresets()
}

@Dao
interface AutoEqDao {
    @Query("SELECT COUNT(*) FROM autoeq_index")
    suspend fun countIndex(): Int

    @Query("""
        SELECT * FROM autoeq_index
        WHERE name LIKE '%' || :query || '%' OR source LIKE '%' || :query || '%'
        ORDER BY name ASC
        LIMIT :limit
    """)
    suspend fun searchIndex(query: String, limit: Int = 80): List<AutoEqEntryEntity>

    @Query("SELECT * FROM autoeq_index ORDER BY name ASC LIMIT :limit")
    suspend fun getTopIndex(limit: Int = 80): List<AutoEqEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertIndexAll(entries: List<AutoEqEntryEntity>)

    @Query("DELETE FROM autoeq_index")
    suspend fun clearIndex()

    @Query("SELECT * FROM autoeq_cache WHERE path = :path LIMIT 1")
    suspend fun getCached(path: String): AutoEqCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveCache(cache: AutoEqCacheEntity)

    @Query("SELECT * FROM autoeq_cache")
    suspend fun getAllCache(): List<AutoEqCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCacheAll(entries: List<AutoEqCacheEntity>)
}

@Dao
interface SettingsDao {
    companion object {
        const val KEY_VOLUME = "volume"
        const val KEY_DAC_DEVICE_ID = "dac_device_id"
        const val KEY_DAC_SAMPLE_RATE = "dac_sample_rate"
        const val KEY_DAC_BIT_DEPTH = "dac_bit_depth"
        const val KEY_DAC_CHANNELS = "dac_channels"
        const val KEY_DAC_FORMAT = "dac_format"
        const val DEFAULT_VOLUME = 100
    }

    @Query("SELECT * FROM settings WHERE `key` = :key LIMIT 1")
    suspend fun get(key: String): SettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun set(entity: SettingsEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<SettingsEntity>)

    @Query("SELECT * FROM settings ORDER BY `key`")
    suspend fun getAll(): List<SettingsEntity>

    @Query("DELETE FROM settings WHERE `key` = :key")
    suspend fun delete(key: String)

    suspend fun getString(key: String, default: String = ""): String =
        get(key)?.value ?: default

    suspend fun getInt(key: String, default: Int = 0): Int =
        get(key)?.value?.toIntOrNull() ?: default

    suspend fun setString(key: String, value: String) =
        set(SettingsEntity(key = key, value = value))

    suspend fun setInt(key: String, value: Int) =
        set(SettingsEntity(key = key, value = value.toString()))
}

@Dao
interface StreamSourceDao {
    @Query("SELECT * FROM stream_sources ORDER BY createdAt DESC")
    suspend fun getAll(): List<StreamSourceEntity>

    @Query("SELECT * FROM stream_sources WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): StreamSourceEntity?

    @Query("SELECT * FROM stream_sources WHERE stationUuid = :uuid LIMIT 1")
    suspend fun getByStationUuid(uuid: String): StreamSourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: StreamSourceEntity): Long

    @Update
    suspend fun update(entity: StreamSourceEntity)

    @Query("DELETE FROM stream_sources WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM stream_sources WHERE stationUuid = :uuid")
    suspend fun deleteByStationUuid(uuid: String)
}

@Dao
interface RadioHistoryDao {
    @Query("SELECT * FROM radio_track_history ORDER BY heardAt DESC")
    suspend fun getAll(): List<RadioHistoryEntity>

    @Query("SELECT * FROM radio_track_history ORDER BY heardAt DESC LIMIT 1")
    suspend fun getLatest(): RadioHistoryEntity?

    @Query("SELECT * FROM radio_track_history WHERE isSaved = 1 ORDER BY heardAt DESC")
    suspend fun getSaved(): List<RadioHistoryEntity>

    @Query("SELECT * FROM radio_track_history WHERE LOWER(artist) = LOWER(:artist) AND LOWER(title) = LOWER(:title) LIMIT 1")
    suspend fun findByArtistAndTitle(artist: String, title: String): RadioHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RadioHistoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<RadioHistoryEntity>)

    @Query("UPDATE radio_track_history SET isSaved = :saved WHERE id = :id")
    suspend fun setSaved(id: Long, saved: Boolean)

    @Query("UPDATE radio_track_history SET heardAt = :heardAt, stationName = :stationName, streamUrl = :streamUrl WHERE id = :id")
    suspend fun touchEntry(id: Long, heardAt: Long, stationName: String, streamUrl: String)

    @Query("DELETE FROM radio_track_history WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM radio_track_history WHERE isSaved = 0")
    suspend fun clearUnsaved()

    @Query(
        "DELETE FROM radio_track_history WHERE isSaved = 0 AND id NOT IN " +
            "(SELECT id FROM radio_track_history WHERE isSaved = 0 ORDER BY heardAt DESC LIMIT :keepLimit)"
    )
    suspend fun trimUnsaved(keepLimit: Int)
}

@Dao
interface MonthlyListeningStatDao {
    @Query("SELECT * FROM monthly_listening_stats WHERE yearMonth BETWEEN :fromYm AND :toYm ORDER BY yearMonth ASC, playCount DESC, listenedMs DESC")
    suspend fun getForYearRange(fromYm: Int, toYm: Int): List<MonthlyListeningStatEntity>

    @Query("SELECT * FROM monthly_listening_stats ORDER BY yearMonth ASC, playCount DESC")
    suspend fun getAll(): List<MonthlyListeningStatEntity>

    @Query("SELECT * FROM monthly_listening_stats WHERE yearMonth = :yearMonth AND trackPath = :trackPath LIMIT 1")
    suspend fun getRow(yearMonth: Int, trackPath: String): MonthlyListeningStatEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MonthlyListeningStatEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<MonthlyListeningStatEntity>)

    @Transaction
    suspend fun recordPlayDelta(
        yearMonth: Int,
        trackPath: String,
        trackTitle: String,
        artist: String,
        genre: String,
        coverPath: String?,
        playDelta: Int,
        completedDelta: Int,
        skipDelta: Int,
        listenedDeltaMs: Long,
        playedAtMs: Long
    ) {
        val existing = getRow(yearMonth, trackPath)
        val merged = if (existing == null) {
            MonthlyListeningStatEntity(
                yearMonth = yearMonth,
                trackPath = trackPath,
                trackTitle = trackTitle,
                artist = artist,
                genre = genre,
                coverPath = coverPath,
                playCount = playDelta,
                completedCount = completedDelta,
                skipCount = skipDelta,
                listenedMs = listenedDeltaMs,
                lastPlayedAt = playedAtMs
            )
        } else {
            existing.copy(
                trackTitle = trackTitle.ifBlank { existing.trackTitle },
                artist = artist.ifBlank { existing.artist },
                genre = genre.ifBlank { existing.genre },
                coverPath = coverPath?.ifBlank { null } ?: existing.coverPath,
                playCount = existing.playCount + playDelta,
                completedCount = existing.completedCount + completedDelta,
                skipCount = existing.skipCount + skipDelta,
                listenedMs = existing.listenedMs + listenedDeltaMs,
                lastPlayedAt = maxOf(existing.lastPlayedAt, playedAtMs)
            )
        }
        upsert(merged)
    }
}

@Dao
interface BackupDao {
    @Query("DELETE FROM playlist_tracks")
    suspend fun clearPlaylistTracks()

    @Query("DELETE FROM playlists")
    suspend fun clearPlaylists()

    @Query("DELETE FROM favorite_tracks")
    suspend fun clearFavoriteTracks()

    @Query("DELETE FROM search_history")
    suspend fun clearSearchHistory()

    @Query("DELETE FROM audio_metadata")
    suspend fun clearAudioMetadata()

    @Query("DELETE FROM library_state")
    suspend fun clearLibraryState()

    @Query("DELETE FROM music_folders")
    suspend fun clearMusicFolders()

    @Query("DELETE FROM app_settings")
    suspend fun clearAppSettings()

    @Query("DELETE FROM playback_state")
    suspend fun clearPlaybackState()

    @Query("DELETE FROM resample_settings")
    suspend fun clearResampleSettings()

    @Query("DELETE FROM settings")
    suspend fun clearSettings()

    @Query("DELETE FROM eq_profiles")
    suspend fun clearEqProfiles()

    @Query("DELETE FROM dsp_settings")
    suspend fun clearDspSettings()

    @Query("DELETE FROM route_dsp_chains")
    suspend fun clearRouteDspChains()

    @Query("DELETE FROM dsp_chain_presets")
    suspend fun clearDspChainPresets()

    @Query("DELETE FROM autoeq_cache")
    suspend fun clearAutoEqCache()

    @Query("DELETE FROM monthly_listening_stats")
    suspend fun clearMonthlyListeningStats()

    @Query("DELETE FROM radio_track_history")
    suspend fun clearRadioHistory()

    @Transaction
    suspend fun clearRestorableTables() {
        clearPlaylistTracks()
        clearPlaylists()
        clearFavoriteTracks()
        clearSearchHistory()
        clearAudioMetadata()
        clearLibraryState()
        clearMusicFolders()
        clearAppSettings()
        clearPlaybackState()
        clearResampleSettings()
        clearSettings()
        clearEqProfiles()
        clearDspSettings()
        clearRouteDspChains()
        clearDspChainPresets()
        clearAutoEqCache()
        clearMonthlyListeningStats()
        clearRadioHistory()
    }
}

@Database(
    entities = [
        AudioMetadataEntity::class,
        LibraryStateEntity::class,
        MusicFolder::class,
        AppSettings::class,
        PlaybackStateEntity::class,
        ResampleSettingsEntity::class,
        SettingsEntity::class,
        SearchHistoryEntity::class,
        FavoriteTrackEntity::class,
        PlaylistEntity::class,
        PlaylistTrackEntity::class,
        EqProfileEntity::class,
        DspSettingsEntity::class,
        AutoEqEntryEntity::class,
        AutoEqCacheEntity::class,
        RouteDspChainEntity::class,
        DspChainPresetEntity::class,
        StreamSourceEntity::class,
        MonthlyListeningStatEntity::class,
        RadioHistoryEntity::class
    ],
    version = 21,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun audioMetadataDao(): AudioMetadataDao
    abstract fun libraryStateDao(): LibraryStateDao
    abstract fun musicFolderDao(): MusicFolderDao
    abstract fun appSettingsDao(): AppSettingsDao
    abstract fun playbackStateDao(): PlaybackStateDao
    abstract fun resampleSettingsDao(): ResampleSettingsDao
    abstract fun SettingsDao(): SettingsDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun favoriteTrackDao(): FavoriteTrackDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun eqProfileDao(): EqProfileDao
    abstract fun dspSettingsDao(): DspSettingsDao
    abstract fun autoEqDao(): AutoEqDao
    abstract fun dspChainDao(): DspChainDao
    abstract fun streamSourceDao(): StreamSourceDao
    abstract fun monthlyListeningStatDao(): MonthlyListeningStatDao
    abstract fun radioHistoryDao(): RadioHistoryDao
    abstract fun backupDao(): BackupDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `eq_profiles` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `preampDb` REAL NOT NULL,
                        `bandsJson` TEXT NOT NULL,
                        `sourceHeadphone` TEXT,
                        `targetHeadphone` TEXT,
                        `originalCurveJson` TEXT,
                        `targetCurveJson` TEXT,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `dsp_settings` (
                        `id` INTEGER NOT NULL,
                        `preampDb` REAL NOT NULL,
                        `eqEnabled` INTEGER NOT NULL,
                        `activeProfileId` INTEGER NOT NULL,
                        `monoMode` INTEGER NOT NULL,
                        `balance` REAL NOT NULL,
                        `stereoWidth` REAL NOT NULL,
                        `crossfeedEnabled` INTEGER NOT NULL,
                        `crossfeedLevel` REAL NOT NULL,
                        `reverbEnabled` INTEGER NOT NULL,
                        `reverbRoomSize` REAL NOT NULL,
                        `reverbDamping` REAL NOT NULL,
                        `reverbWet` REAL NOT NULL,
                        `limiterEnabled` INTEGER NOT NULL,
                        `limiterThresholdDb` REAL NOT NULL,
                        `limiterReleaseMs` REAL NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `autoeq_index` (
                        `path` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `formFactor` TEXT NOT NULL,
                        PRIMARY KEY(`path`)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `autoeq_cache` (
                        `path` TEXT NOT NULL,
                        `csvData` TEXT,
                        `parametricEqText` TEXT,
                        `cachedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`path`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `route_dsp_chains` (
                        `routeKey` TEXT NOT NULL,
                        `masterEnabled` INTEGER NOT NULL,
                        `activePresetId` INTEGER NOT NULL,
                        `nodesJson` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`routeKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `dsp_chain_presets` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `targetRouteKey` TEXT NOT NULL,
                        `nodesJson` TEXT NOT NULL,
                        `isBuiltIn` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `stream_sources` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `type` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `url` TEXT NOT NULL,
                        `port` INTEGER NOT NULL,
                        `path` TEXT NOT NULL,
                        `username` TEXT NOT NULL,
                        `password` TEXT NOT NULL,
                        `faviconUrl` TEXT,
                        `codec` TEXT NOT NULL,
                        `bitrate` INTEGER NOT NULL,
                        `country` TEXT NOT NULL,
                        `stationUuid` TEXT,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `audio_metadata` ADD COLUMN `replayGainDb` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `audio_metadata` ADD COLUMN `replayGainPeak` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `audio_metadata` ADD COLUMN `integratedLufs` REAL DEFAULT NULL")
            }
        }

        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `monthly_listening_stats` (
                        `yearMonth` INTEGER NOT NULL,
                        `trackPath` TEXT NOT NULL,
                        `trackTitle` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `genre` TEXT NOT NULL,
                        `coverPath` TEXT,
                        `playCount` INTEGER NOT NULL,
                        `completedCount` INTEGER NOT NULL,
                        `skipCount` INTEGER NOT NULL,
                        `listenedMs` INTEGER NOT NULL,
                        `lastPlayedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`yearMonth`, `trackPath`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `audio_metadata` ADD COLUMN `bpm` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `audio_metadata` ADD COLUMN `loudnessRange` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `audio_metadata` ADD COLUMN `bassRatio` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `audio_metadata` ADD COLUMN `midRatio` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `audio_metadata` ADD COLUMN `highRatio` REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE `audio_metadata` ADD COLUMN `crestDb` REAL DEFAULT NULL")
            }
        }

        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `radio_track_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `stationName` TEXT NOT NULL,
                        `streamUrl` TEXT NOT NULL,
                        `heardAt` INTEGER NOT NULL,
                        `isSaved` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "alsa_player_db"
                )
                    .addMigrations(
                        MIGRATION_14_15,
                        MIGRATION_15_16,
                        MIGRATION_16_17,
                        MIGRATION_17_18,
                        MIGRATION_18_19,
                        MIGRATION_19_20,
                        MIGRATION_20_21
                    )
                    .fallbackToDestructiveMigrationOnDowngrade()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

class SettingsRepository(private val dao: SettingsDao) {
    companion object {
        private const val TAG = "SettingsRepository"
    }

    suspend fun saveVolume(volumePercent: Int) = withContext(Dispatchers.IO) {
        try {
            dao.setInt(SettingsDao.KEY_VOLUME, volumePercent.coerceIn(0, 200))
        } catch (e: Exception) {
            Log.e(TAG, "Error saving volume", e)
        }
    }

    suspend fun loadVolume(): Int = withContext(Dispatchers.IO) {
        try {
            dao.getInt(SettingsDao.KEY_VOLUME, SettingsDao.DEFAULT_VOLUME)
        } catch (e: Exception) {
            SettingsDao.DEFAULT_VOLUME
        }
    }

    data class DacConfig(
        val deviceId: String = "",
        val sampleRate: Int = 0,
        val bitDepth: Int = 0,
        val channels: Int = 0,
        val format: String = ""
    ) {
        val isEmpty get() = deviceId.isEmpty()
    }

    suspend fun saveDacConfig(config: DacConfig) = withContext(Dispatchers.IO) {
        try {
            dao.setString(SettingsDao.KEY_DAC_DEVICE_ID, config.deviceId)
            dao.setInt(SettingsDao.KEY_DAC_SAMPLE_RATE, config.sampleRate)
            dao.setInt(SettingsDao.KEY_DAC_BIT_DEPTH, config.bitDepth)
            dao.setInt(SettingsDao.KEY_DAC_CHANNELS, config.channels)
            dao.setString(SettingsDao.KEY_DAC_FORMAT, config.format)
        } catch (e: Exception) {
            Log.e(TAG, "Error saving DAC config", e)
        }
    }

    suspend fun loadDacConfig(): DacConfig = withContext(Dispatchers.IO) {
        try {
            DacConfig(
                deviceId = dao.getString(SettingsDao.KEY_DAC_DEVICE_ID),
                sampleRate = dao.getInt(SettingsDao.KEY_DAC_SAMPLE_RATE),
                bitDepth = dao.getInt(SettingsDao.KEY_DAC_BIT_DEPTH),
                channels = dao.getInt(SettingsDao.KEY_DAC_CHANNELS),
                format = dao.getString(SettingsDao.KEY_DAC_FORMAT)
            )
        } catch (e: Exception) {
            DacConfig()
        }
    }

    suspend fun clearDacConfig() = withContext(Dispatchers.IO) {
        try {
            dao.delete(SettingsDao.KEY_DAC_DEVICE_ID)
            dao.delete(SettingsDao.KEY_DAC_SAMPLE_RATE)
            dao.delete(SettingsDao.KEY_DAC_BIT_DEPTH)
            dao.delete(SettingsDao.KEY_DAC_CHANNELS)
            dao.delete(SettingsDao.KEY_DAC_FORMAT)
        } catch (e: Exception) {
            Log.e(TAG, "Error clearing DAC config", e)
        }
    }
}