package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import androidx.annotation.Keep
import androidx.annotation.StringRes
import com.dxrkfuture.usbhuskplayer.R
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

enum class AudioRouteType(val key: String, @StringRes val labelRes: Int) {
    USB_DAC("usb_dac", R.string.dsp_route_usb_dac),
    SPEAKER("speaker", R.string.dsp_route_speaker),
    BLUETOOTH("bluetooth", R.string.dsp_route_bluetooth),
    WIRED("wired", R.string.dsp_route_wired)
}

object DspNodeTypeId {
    const val PREAMP          = 0
    const val PARAMETRIC_EQ   = 1
    const val SUBSONIC_HPF    = 2
    const val HARMONIC_BASS   = 3
    const val SPEAKER_CLARITY = 4
    const val STEREO_STAGE    = 5
    const val CROSSFEED       = 6
    const val REVERB          = 7
    const val TUBE_WARMTH     = 8
    const val LIMITER         = 9
    const val LOUDNESS_NORM   = 10
    const val REPLAYGAIN      = 11
}

@Keep
data class DspNodeDto(
    val id: Long,
    val type: Int,
    val enabled: Boolean = true,
    val p0: Float = 0f,
    val p1: Float = 0f,
    val p2: Float = 0f,
    val p3: Float = 0f,
    val p4: Float = 0f,
    val p5: Float = 0f,
    val eqProfileId: Long = -1L,
    val label: String = ""
)

data class RouteChainState(
    val route: AudioRouteType,
    val masterEnabled: Boolean = true,
    val activePresetId: Long = -1L,
    val nodes: List<DspNodeDto> = emptyList()
)

object DspChainManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = Gson()
    private val idGen = AtomicLong(System.currentTimeMillis() * 1000L)

    fun nextNodeId(): Long = idGen.incrementAndGet()

    private val _activeRoute = MutableStateFlow(AudioRouteType.SPEAKER)
    val activeRoute: StateFlow<AudioRouteType> = _activeRoute.asStateFlow()

    private val _selectedRoute = MutableStateFlow(AudioRouteType.SPEAKER)
    val selectedRoute: StateFlow<AudioRouteType> = _selectedRoute.asStateFlow()

    private val _chainState = MutableStateFlow(RouteChainState(AudioRouteType.SPEAKER))
    val chainState: StateFlow<RouteChainState> = _chainState.asStateFlow()

    private val _presets = MutableStateFlow<List<DspChainPresetEntity>>(emptyList())
    val presets: StateFlow<List<DspChainPresetEntity>> = _presets.asStateFlow()

    @Volatile private var initialized = false
    @Volatile private var openedEffectSessionId = 0
    private val syncMutex = Mutex()

    // ── Создание узла с разумными дефолтами ──────────────────────────────────

    fun createDefaultNode(type: Int): DspNodeDto = when (type) {
        DspNodeTypeId.PREAMP          -> DspNodeDto(nextNodeId(), type, p0 = 0f)
        DspNodeTypeId.PARAMETRIC_EQ   -> DspNodeDto(nextNodeId(), type, eqProfileId = -1L, label = "")
        DspNodeTypeId.SUBSONIC_HPF    -> DspNodeDto(nextNodeId(), type, p0 = 115f, p1 = 1f)
        DspNodeTypeId.HARMONIC_BASS   -> DspNodeDto(nextNodeId(), type, p0 = 0.45f, p1 = 115f, p2 = 0.35f)
        DspNodeTypeId.SPEAKER_CLARITY -> DspNodeDto(nextNodeId(), type, p0 = 0.40f, p1 = 0.40f)
        DspNodeTypeId.STEREO_STAGE    -> DspNodeDto(nextNodeId(), type, p0 = 1.25f, p1 = 280f, p2 = 0f, p3 = 0f)
        DspNodeTypeId.CROSSFEED       -> DspNodeDto(nextNodeId(), type, p0 = 0.35f)
        DspNodeTypeId.REVERB          -> DspNodeDto(nextNodeId(), type, p0 = 0.45f, p1 = 0.50f, p2 = 0.22f)
        DspNodeTypeId.TUBE_WARMTH     -> DspNodeDto(nextNodeId(), type, p0 = 0.35f, p1 = 0.55f)
        DspNodeTypeId.LIMITER         -> DspNodeDto(nextNodeId(), type, p0 = -0.5f, p1 = 80f, p2 = 1f)
        DspNodeTypeId.LOUDNESS_NORM   -> DspNodeDto(nextNodeId(), type, p0 = -14f, p1 = 9f, p2 = 0.5f)
        DspNodeTypeId.REPLAYGAIN      -> DspNodeDto(nextNodeId(), type, p0 = 0f, p1 = 0f, p2 = 1f)
        else                          -> DspNodeDto(nextNodeId(), type)
    }

    fun nodesToJson(nodes: List<DspNodeDto>): String = gson.toJson(nodes)

    fun jsonToNodes(json: String?): List<DspNodeDto> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val type = TypeToken.getParameterized(List::class.java, DspNodeDto::class.java).type
            gson.fromJson<List<DspNodeDto>>(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    // ── Дефолтные пресеты для быстрого старта ────────────────────────────────

    private fun buildFactoryPresets(context: Context): List<DspChainPresetEntity> {
        val ctx = AppLanguageManager.localizedContext(context)
        val speakerPro = listOf(
            DspNodeDto(101, DspNodeTypeId.HARMONIC_BASS, true, p0 = 0.50f, p1 = 115f, p2 = 0.35f),
            DspNodeDto(102, DspNodeTypeId.SUBSONIC_HPF, true, p0 = 115f, p1 = 1f),
            DspNodeDto(103, DspNodeTypeId.SPEAKER_CLARITY, true, p0 = 0.42f, p1 = 0.45f),
            DspNodeDto(104, DspNodeTypeId.STEREO_STAGE, true, p0 = 1.28f, p1 = 280f, p2 = 0f, p3 = 0f),
            DspNodeDto(105, DspNodeTypeId.LIMITER, true, p0 = -0.5f, p1 = 75f, p2 = 1f)
        )
        val speakerSoft = listOf(
            DspNodeDto(201, DspNodeTypeId.HARMONIC_BASS, true, p0 = 0.30f, p1 = 105f, p2 = 0.20f),
            DspNodeDto(202, DspNodeTypeId.SUBSONIC_HPF, true, p0 = 105f, p1 = 0f),
            DspNodeDto(203, DspNodeTypeId.SPEAKER_CLARITY, true, p0 = 0.25f, p1 = 0.25f),
            DspNodeDto(204, DspNodeTypeId.LIMITER, true, p0 = -0.3f, p1 = 90f, p2 = 1f)
        )
        val studioHeadphones = listOf(
            DspNodeDto(301, DspNodeTypeId.CROSSFEED, true, p0 = 0.35f),
            DspNodeDto(302, DspNodeTypeId.LIMITER, true, p0 = -0.3f, p1 = 100f, p2 = 0f)
        )
        val warmAnalog = listOf(
            DspNodeDto(401, DspNodeTypeId.TUBE_WARMTH, true, p0 = 0.40f, p1 = 0.55f),
            DspNodeDto(402, DspNodeTypeId.STEREO_STAGE, true, p0 = 1.12f, p1 = 180f, p2 = 0f, p3 = 0f),
            DspNodeDto(403, DspNodeTypeId.LIMITER, true, p0 = -0.5f, p1 = 90f, p2 = 1f)
        )
        val concertHall = listOf(
            DspNodeDto(501, DspNodeTypeId.STEREO_STAGE, true, p0 = 1.20f, p1 = 200f, p2 = 0f, p3 = 0f),
            DspNodeDto(502, DspNodeTypeId.REVERB, true, p0 = 0.62f, p1 = 0.45f, p2 = 0.26f),
            DspNodeDto(503, DspNodeTypeId.LIMITER, true, p0 = -0.5f, p1 = 100f, p2 = 1f)
        )
        return listOf(
            DspChainPresetEntity(
                name = ctx.getString(R.string.dsp_preset_speakers_pro_name),
                description = ctx.getString(R.string.dsp_preset_speakers_pro_desc),
                targetRouteKey = AudioRouteType.SPEAKER.key,
                nodesJson = nodesToJson(speakerPro),
                isBuiltIn = true
            ),
            DspChainPresetEntity(
                name = ctx.getString(R.string.dsp_preset_speakers_soft_name),
                description = ctx.getString(R.string.dsp_preset_speakers_soft_desc),
                targetRouteKey = AudioRouteType.SPEAKER.key,
                nodesJson = nodesToJson(speakerSoft),
                isBuiltIn = true
            ),
            DspChainPresetEntity(
                name = ctx.getString(R.string.dsp_preset_bit_perfect_name),
                description = ctx.getString(R.string.dsp_preset_bit_perfect_desc),
                targetRouteKey = AudioRouteType.USB_DAC.key,
                nodesJson = "[]",
                isBuiltIn = true
            ),
            DspChainPresetEntity(
                name = ctx.getString(R.string.dsp_preset_headphones_studio_name),
                description = ctx.getString(R.string.dsp_preset_headphones_studio_desc),
                targetRouteKey = AudioRouteType.BLUETOOTH.key,
                nodesJson = nodesToJson(studioHeadphones),
                isBuiltIn = true
            ),
            DspChainPresetEntity(
                name = ctx.getString(R.string.dsp_preset_warm_analog_name),
                description = ctx.getString(R.string.dsp_preset_warm_analog_desc),
                targetRouteKey = "",
                nodesJson = nodesToJson(warmAnalog),
                isBuiltIn = true
            ),
            DspChainPresetEntity(
                name = ctx.getString(R.string.dsp_preset_concert_hall_name),
                description = ctx.getString(R.string.dsp_preset_concert_hall_desc),
                targetRouteKey = "",
                nodesJson = nodesToJson(concertHall),
                isBuiltIn = true
            )
        )
    }

    fun localizedPresetName(context: Context, preset: DspChainPresetEntity): String {
        if (!preset.isBuiltIn) return preset.name
        return when (preset.name) {
            "Динамики Pro", "Speakers Pro" -> context.getString(R.string.dsp_preset_speakers_pro_name)
            "Динамики (Мягкий)", "Speakers (Soft)" -> context.getString(R.string.dsp_preset_speakers_soft_name)
            "Bit-Perfect (Чистый)", "Bit-Perfect (Pure)" -> context.getString(R.string.dsp_preset_bit_perfect_name)
            "Наушники (Студия)", "Headphones (Studio)" -> context.getString(R.string.dsp_preset_headphones_studio_name)
            "Тёплый аналог", "Warm Analog" -> context.getString(R.string.dsp_preset_warm_analog_name)
            "Концертный зал", "Concert Hall" -> context.getString(R.string.dsp_preset_concert_hall_name)
            else -> preset.name
        }
    }

    fun localizedPresetDescription(context: Context, preset: DspChainPresetEntity): String {
        if (!preset.isBuiltIn) return preset.description
        return when (preset.name) {
            "Динамики Pro", "Speakers Pro" -> context.getString(R.string.dsp_preset_speakers_pro_desc)
            "Динамики (Мягкий)", "Speakers (Soft)" -> context.getString(R.string.dsp_preset_speakers_soft_desc)
            "Bit-Perfect (Чистый)", "Bit-Perfect (Pure)" -> context.getString(R.string.dsp_preset_bit_perfect_desc)
            "Наушники (Студия)", "Headphones (Studio)" -> context.getString(R.string.dsp_preset_headphones_studio_desc)
            "Тёплый аналог", "Warm Analog" -> context.getString(R.string.dsp_preset_warm_analog_desc)
            "Концертный зал", "Concert Hall" -> context.getString(R.string.dsp_preset_concert_hall_desc)
            else -> preset.description
        }
    }

    // ── Инициализация и мониторинг устройств ─────────────────────────────────

    fun initialize(context: Context) {
        if (initialized) return
        initialized = true
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) {
                syncForCurrentDeviceAsync(appCtx)
            }
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) {
                syncForCurrentDeviceAsync(appCtx)
            }
        }, null)

        scope.launch {
            syncMutex.withLock {
                ensureSeededLocked(appCtx)
                syncForCurrentDeviceLocked(appCtx, GlobalUtils.getCurrentDeviceId())
            }
        }
    }

    private suspend fun ensureSeededLocked(context: Context) = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).dspChainDao()
        if (dao.countBuiltInPresets() == 0) {
            buildFactoryPresets(context).forEach { dao.upsertPreset(it) }
        }
        val allPresets = dao.getAllPresets()
        _presets.value = allPresets

        // Создаём дефолтные цепочки для устройств при первом запуске
        if (dao.getRouteChain(AudioRouteType.SPEAKER.key) == null) {
            val spk = allPresets.firstOrNull { it.targetRouteKey == AudioRouteType.SPEAKER.key }
            dao.saveRouteChain(
                RouteDspChainEntity(
                    routeKey = AudioRouteType.SPEAKER.key,
                    masterEnabled = true,
                    activePresetId = spk?.id ?: -1L,
                    nodesJson = spk?.nodesJson ?: "[]"
                )
            )
        }
        if (dao.getRouteChain(AudioRouteType.USB_DAC.key) == null) {
            val bp = allPresets.firstOrNull { it.targetRouteKey == AudioRouteType.USB_DAC.key }
            dao.saveRouteChain(
                RouteDspChainEntity(
                    routeKey = AudioRouteType.USB_DAC.key,
                    masterEnabled = true,
                    activePresetId = bp?.id ?: -1L,
                    nodesJson = "[]"
                )
            )
        }
    }

    fun detectRoute(context: Context, deviceId: String?): AudioRouteType {
        if (deviceId != null && deviceId.startsWith("usb_")) return AudioRouteType.USB_DAC
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

        val aaudioDevId = try { NativeAudioPlayer.nativeGetAAudioDeviceId() } catch (_: Exception) { 0 }
        if (aaudioDevId > 0) {
            outputs.firstOrNull { it.id == aaudioDevId }?.let { return mapDeviceType(it.type) }
        }
        if (outputs.any { isBluetooth(it.type) }) return AudioRouteType.BLUETOOTH
        if (outputs.any { isWired(it.type) }) return AudioRouteType.WIRED
        return AudioRouteType.SPEAKER
    }

    private fun isBluetooth(t: Int) =
        t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                t == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                t == AudioDeviceInfo.TYPE_BLE_SPEAKER

    private fun isWired(t: Int) =
        t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                t == AudioDeviceInfo.TYPE_WIRED_HEADSET

    private fun mapDeviceType(t: Int) = when {
        isBluetooth(t) -> AudioRouteType.BLUETOOTH
        isWired(t)     -> AudioRouteType.WIRED
        else           -> AudioRouteType.SPEAKER
    }

    fun syncForCurrentDeviceAsync(context: Context) {
        scope.launch {
            syncForCurrentDevice(context, GlobalUtils.getCurrentDeviceId())
        }
    }

    suspend fun syncForCurrentDevice(context: Context, deviceId: String?) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            ensureSeededLocked(context)
            syncForCurrentDeviceLocked(context, deviceId)
        }
    }

    private suspend fun syncForCurrentDeviceLocked(context: Context, deviceId: String?) {
        val route = detectRoute(context, deviceId)
        _activeRoute.value = route

        val entity = loadOrCreateRouteEntity(context, route)
        val state = RouteChainState(
            route = route,
            masterEnabled = entity.masterEnabled,
            activePresetId = entity.activePresetId,
            nodes = jsonToNodes(entity.nodesJson)
        )
        // Если пользователь сейчас смотрит активное устройство — обновим UI
        if (_selectedRoute.value == route || _chainState.value.nodes.isEmpty()) {
            _selectedRoute.value = route
            _chainState.value = state
        }
        pushChainToNative(context, state)
    }

    /** Полностью перезагружает цепочки и пресеты из БД (после импорта бэкапа или завершения настройки). */
    suspend fun reloadFromDb(context: Context) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            ensureSeededLocked(context)
            val route = detectRoute(context, GlobalUtils.getCurrentDeviceId())
            _activeRoute.value = route
            _selectedRoute.value = route
            val entity = loadOrCreateRouteEntity(context, route)
            val state = RouteChainState(
                route = route,
                masterEnabled = entity.masterEnabled,
                activePresetId = entity.activePresetId,
                nodes = jsonToNodes(entity.nodesJson)
            )
            _chainState.value = state
            pushChainToNative(context, state)
        }
    }

    /** Сбрасывает состояние DSP цепочки в памяти и нативном слое при полном сбросе настроек. */
    fun resetState() {
        val clean = RouteChainState(AudioRouteType.SPEAKER)
        _activeRoute.value = AudioRouteType.SPEAKER
        _selectedRoute.value = AudioRouteType.SPEAKER
        _chainState.value = clean
        _presets.value = emptyList()
        try {
            NativeAudioPlayer.nativeSetDspChain(
                masterEnabled = true,
                ids = LongArray(0),
                types = IntArray(0),
                enabled = BooleanArray(0),
                params = FloatArray(0)
            )
        } catch (_: Exception) {}
    }

    /** Переключить просматриваемый/редактируемый профиль устройства в UI */
    suspend fun selectRouteForEditing(context: Context, route: AudioRouteType) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            ensureSeededLocked(context)
            _selectedRoute.value = route
            val entity = loadOrCreateRouteEntity(context, route)
            _chainState.value = RouteChainState(
                route = route,
                masterEnabled = entity.masterEnabled,
                activePresetId = entity.activePresetId,
                nodes = jsonToNodes(entity.nodesJson)
            )
        }
    }

    private suspend fun loadOrCreateRouteEntity(context: Context, route: AudioRouteType): RouteDspChainEntity {
        val dao = AppDatabase.getDatabase(context).dspChainDao()
        return dao.getRouteChain(route.key) ?: RouteDspChainEntity(
            routeKey = route.key,
            masterEnabled = true,
            activePresetId = -1L,
            nodesJson = "[]"
        ).also { dao.saveRouteChain(it) }
    }

    // ── Операции с цепочкой ──────────────────────────────────────────────────

    suspend fun updateCurrentChain(
        context: Context,
        transform: (RouteChainState) -> RouteChainState
    ) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            updateCurrentChainLocked(context, transform)
        }
    }

    private suspend fun updateCurrentChainLocked(
        context: Context,
        transform: (RouteChainState) -> RouteChainState
    ) {
        val updated = transform(_chainState.value)
        _chainState.value = updated
        val dao = AppDatabase.getDatabase(context).dspChainDao()
        dao.saveRouteChain(
            RouteDspChainEntity(
                routeKey = updated.route.key,
                masterEnabled = updated.masterEnabled,
                activePresetId = updated.activePresetId,
                nodesJson = nodesToJson(updated.nodes),
                updatedAt = System.currentTimeMillis()
            )
        )
        // Прокидываем в C++ сразу, если редактируем активный сейчас выход
        if (updated.route == _activeRoute.value) {
            pushChainToNative(context, updated)
        }
    }

    suspend fun addNode(context: Context, type: Int) {
        updateCurrentChain(context) { st ->
            st.copy(activePresetId = -1L, nodes = st.nodes + createDefaultNode(type))
        }
    }

    suspend fun removeNode(context: Context, nodeId: Long) {
        updateCurrentChain(context) { st ->
            st.copy(activePresetId = -1L, nodes = st.nodes.filterNot { it.id == nodeId })
        }
    }

    suspend fun moveNode(context: Context, index: Int, delta: Int) {
        updateCurrentChain(context) { st ->
            val target = index + delta
            if (index !in st.nodes.indices || target !in st.nodes.indices) return@updateCurrentChain st
            val mutable = st.nodes.toMutableList()
            val item = mutable.removeAt(index)
            mutable.add(target, item)
            st.copy(activePresetId = -1L, nodes = mutable)
        }
    }

    suspend fun updateNode(
        context: Context,
        updatedNode: DspNodeDto,
        persistToDb: Boolean = true
    ) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val updated = _chainState.value.let { st ->
                st.copy(
                    activePresetId = -1L,
                    nodes = st.nodes.map { if (it.id == updatedNode.id) updatedNode else it }
                )
            }
            _chainState.value = updated

            if (persistToDb) {
                AppDatabase.getDatabase(context).dspChainDao().saveRouteChain(
                    RouteDspChainEntity(
                        routeKey = updated.route.key,
                        masterEnabled = updated.masterEnabled,
                        activePresetId = updated.activePresetId,
                        nodesJson = nodesToJson(updated.nodes),
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }

            if (updated.route == _activeRoute.value) {
                pushChainToNative(context, updated)
            }
        }
    }

    suspend fun persistCurrentChain(context: Context) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val cur = _chainState.value
            AppDatabase.getDatabase(context).dspChainDao().saveRouteChain(
                RouteDspChainEntity(
                    routeKey = cur.route.key,
                    masterEnabled = cur.masterEnabled,
                    activePresetId = cur.activePresetId,
                    nodesJson = nodesToJson(cur.nodes),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    /** Повторно применяет цепочку активного выхода (например, после редактирования EQ в AutoEqScreen) */
    suspend fun reapplyActiveRoute(context: Context) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val route = _activeRoute.value
            val entity = loadOrCreateRouteEntity(context, route)
            val state = RouteChainState(
                route = route,
                masterEnabled = entity.masterEnabled,
                activePresetId = entity.activePresetId,
                nodes = jsonToNodes(entity.nodesJson)
            )
            pushChainToNative(context, state)
        }
    }

    suspend fun setMasterEnabled(context: Context, enabled: Boolean) {
        updateCurrentChain(context) { it.copy(masterEnabled = enabled) }
    }

    // ── CRUD для пресетов ────────────────────────────────────────────────────

    suspend fun applyPresetToSelectedRoute(context: Context, preset: DspChainPresetEntity) {
        // Генерируем свежие ID узлов, чтобы не было коллизий
        val freshNodes = jsonToNodes(preset.nodesJson).map { it.copy(id = nextNodeId()) }
        updateCurrentChain(context) { st ->
            st.copy(
                masterEnabled = true,
                activePresetId = preset.id,
                nodes = freshNodes
            )
        }
    }

    suspend fun saveCurrentAsNewPreset(
        context: Context,
        name: String,
        description: String = "",
        bindToCurrentRoute: Boolean = true
    ): Long = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val st = _chainState.value
            val dao = AppDatabase.getDatabase(context).dspChainDao()
            val id = dao.upsertPreset(
                DspChainPresetEntity(
                    name = name.trim(),
                    description = description.trim(),
                    targetRouteKey = if (bindToCurrentRoute) st.route.key else "",
                    nodesJson = nodesToJson(st.nodes),
                    isBuiltIn = false,
                    updatedAt = System.currentTimeMillis()
                )
            )
            _presets.value = dao.getAllPresets()
            updateCurrentChainLocked(context) { it.copy(activePresetId = id) }
            id
        }
    }

    suspend fun updatePreset(
        context: Context,
        preset: DspChainPresetEntity,
        overwriteWithCurrentChain: Boolean = false
    ) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val dao = AppDatabase.getDatabase(context).dspChainDao()
            val updated = preset.copy(
                nodesJson = if (overwriteWithCurrentChain) nodesToJson(_chainState.value.nodes) else preset.nodesJson,
                updatedAt = System.currentTimeMillis()
            )
            dao.upsertPreset(updated)
            _presets.value = dao.getAllPresets()
        }
    }

    suspend fun deletePreset(context: Context, presetId: Long) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val dao = AppDatabase.getDatabase(context).dspChainDao()
            dao.deletePresetById(presetId)
            _presets.value = dao.getAllPresets()
            if (_chainState.value.activePresetId == presetId) {
                updateCurrentChainLocked(context) { it.copy(activePresetId = -1L) }
            }
        }
    }

    suspend fun restoreDefaultPresets(context: Context) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val dao = AppDatabase.getDatabase(context).dspChainDao()
            dao.deleteBuiltInPresets()
            buildFactoryPresets(context).forEach { dao.upsertPreset(it) }
            _presets.value = dao.getAllPresets()
        }
    }

    // ── Синхронизация из AutoEqScreen ────────────────────────────────────────

    suspend fun syncEqFromAutoEq(
        context: Context,
        eqEnabled: Boolean,
        profileName: String,
        bands: List<EqBandDto>,
        profileId: Long? = null,
        preampDb: Float? = null
    ) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            ensureSeededLocked(context)
            val route = _activeRoute.value
            val curState = if (_selectedRoute.value == route) {
                _chainState.value
            } else {
                val entity = loadOrCreateRouteEntity(context, route)
                RouteChainState(
                    route = route,
                    masterEnabled = entity.masterEnabled,
                    activePresetId = entity.activePresetId,
                    nodes = jsonToNodes(entity.nodesJson)
                )
            }

            val existingIdx = curState.nodes.indexOfFirst { it.type == DspNodeTypeId.PARAMETRIC_EQ }
            if (existingIdx < 0 && !eqEnabled) return@withLock

            val mutableNodes = curState.nodes.toMutableList()
            val eqNode = if (existingIdx >= 0) {
                val old = mutableNodes[existingIdx]
                old.copy(
                    enabled = eqEnabled,
                    eqProfileId = profileId ?: old.eqProfileId,
                    label = profileName.ifBlank { old.label }
                ).also { mutableNodes[existingIdx] = it }
            } else {
                DspNodeDto(
                    id = nextNodeId(),
                    type = DspNodeTypeId.PARAMETRIC_EQ,
                    enabled = true,
                    eqProfileId = profileId ?: -1L,
                    label = profileName
                ).also { mutableNodes.add(it) }
            }

            if (preampDb != null) {
                val preampIdx = mutableNodes.indexOfFirst { it.type == DspNodeTypeId.PREAMP }
                if (preampIdx >= 0) {
                    mutableNodes[preampIdx] = mutableNodes[preampIdx].copy(p0 = preampDb)
                }
            }

            val updated = curState.copy(
                masterEnabled = if (eqEnabled) true else curState.masterEnabled,
                activePresetId = -1L,
                nodes = mutableNodes
            )
            if (_selectedRoute.value == route) {
                _chainState.value = updated
            }
            AppDatabase.getDatabase(context).dspChainDao().saveRouteChain(
                RouteDspChainEntity(
                    routeKey = updated.route.key,
                    masterEnabled = updated.masterEnabled,
                    activePresetId = updated.activePresetId,
                    nodesJson = nodesToJson(updated.nodes),
                    updatedAt = System.currentTimeMillis()
                )
            )

            pushChainToNative(
                context = context,
                state = updated,
                liveBandsOverride = eqNode.id to (profileName.ifBlank { "EQ" } to bands)
            )
        }
    }

    suspend fun clearDeletedProfileFromChains(context: Context, profileId: Long) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val dao = AppDatabase.getDatabase(context).dspChainDao()
            val activeRoute = _activeRoute.value
            for (route in AudioRouteType.entries) {
                val entity = dao.getRouteChain(route.key) ?: continue
                val nodes = jsonToNodes(entity.nodesJson)
                if (nodes.none { it.type == DspNodeTypeId.PARAMETRIC_EQ && it.eqProfileId == profileId }) continue
                val cleaned = nodes.map { node ->
                    if (node.type == DspNodeTypeId.PARAMETRIC_EQ && node.eqProfileId == profileId) {
                        if (route == activeRoute) {
                            pushRawEqBandsForNode(node.id, "EQ", emptyList())
                        }
                        node.copy(eqProfileId = -1L, label = "")
                    } else node
                }
                val updatedEntity = entity.copy(
                    nodesJson = nodesToJson(cleaned),
                    updatedAt = System.currentTimeMillis()
                )
                dao.saveRouteChain(updatedEntity)
                if (_selectedRoute.value == route) {
                    _chainState.value = _chainState.value.copy(nodes = cleaned)
                }
            }
            if (activeRoute == _selectedRoute.value) {
                pushChainToNative(context, _chainState.value)
            } else {
                val activeEntity = loadOrCreateRouteEntity(context, activeRoute)
                pushChainToNative(
                    context,
                    RouteChainState(
                        route = activeRoute,
                        masterEnabled = activeEntity.masterEnabled,
                        activePresetId = activeEntity.activePresetId,
                        nodes = jsonToNodes(activeEntity.nodesJson)
                    )
                )
            }
        }
    }

    // ── Отправка цепочки в C++ ───────────────────────────────────────────────

    private suspend fun pushChainToNative(
        context: Context,
        state: RouteChainState,
        liveBandsOverride: Pair<Long, Pair<String, List<EqBandDto>>>? = null
    ) {
        val db = AppDatabase.getDatabase(context)
        val n = state.nodes.size

        // Сначала загружаем полосы EQ для всех PARAMETRIC_EQ узлов
        for (node in state.nodes) {
            if (node.type == DspNodeTypeId.PARAMETRIC_EQ) {
                if (liveBandsOverride != null && liveBandsOverride.first == node.id) {
                    val (name, bands) = liveBandsOverride.second
                    pushRawEqBandsForNode(node.id, name, bands)
                } else {
                    pushEqBandsForNode(db, node)
                }
            }
        }

        val ids     = LongArray(n)
        val types   = IntArray(n)
        val enabled = BooleanArray(n)
        val params  = FloatArray(n * 6)

        state.nodes.forEachIndexed { i, node ->
            ids[i]     = node.id
            types[i]   = node.type
            enabled[i] = node.enabled
            val base = i * 6
            params[base + 0] = node.p0
            params[base + 1] = node.p1
            params[base + 2] = node.p2
            params[base + 3] = node.p3
            params[base + 4] = node.p4
            params[base + 5] = node.p5
        }

        NativeAudioPlayer.nativeSetDspChain(
            masterEnabled = state.masterEnabled,
            ids = ids,
            types = types,
            enabled = enabled,
            params = params
        )
    }

    private fun pushRawEqBandsForNode(nodeId: Long, profileName: String, bands: List<EqBandDto>) {
        NativeAudioPlayer.nativeSetEqNodeBands(
            nodeId,
            profileName,
            FloatArray(bands.size) { bands[it].frequency },
            FloatArray(bands.size) { bands[it].gainDb },
            FloatArray(bands.size) { bands[it].q },
            IntArray(bands.size) { bands[it].type }
        )
    }

    private suspend fun pushEqBandsForNode(db: AppDatabase, node: DspNodeDto) {
        val profile = if (node.eqProfileId > 0L) db.eqProfileDao().getById(node.eqProfileId) else null
        if (profile == null) {
            NativeAudioPlayer.nativeSetEqNodeBands(
                node.id, "EQ", FloatArray(0), FloatArray(0), FloatArray(0), IntArray(0)
            )
            return
        }
        val freqs = ArrayList<Float>()
        val gains = ArrayList<Float>()
        val qs    = ArrayList<Float>()
        val types = ArrayList<Int>()

        try {
            val arr = JsonParser.parseString(profile.bandsJson).asJsonArray
            for (el in arr) {
                val obj = el.asJsonObject
                val isEnabled = if (obj.has("enabled")) obj.get("enabled").asBoolean else true
                if (!isEnabled) continue
                val f = when {
                    obj.has("frequency") -> obj.get("frequency").asFloat
                    obj.has("freq")      -> obj.get("freq").asFloat
                    else -> continue
                }
                val g = when {
                    obj.has("gainDb") -> obj.get("gainDb").asFloat
                    obj.has("gain")   -> obj.get("gain").asFloat
                    else -> 0f
                }
                val q = when {
                    obj.has("q")       -> obj.get("q").asFloat
                    obj.has("qFactor") -> obj.get("qFactor").asFloat
                    else -> 1.41f
                }
                val t = when {
                    obj.has("type") && obj.get("type").isJsonPrimitive -> {
                        val prim = obj.get("type").asJsonPrimitive
                        if (prim.isNumber) prim.asInt else when (prim.asString.uppercase()) {
                            "LSC", "LOW_SHELF"  -> 1
                            "HSC", "HIGH_SHELF" -> 2
                            else -> 0
                        }
                    }
                    else -> 0
                }
                freqs.add(f); gains.add(g); qs.add(q); types.add(t)
            }
        } catch (e: Exception) {
            logError("Failed to parse EQ bands for profile ${profile.name}", e)
        }

        NativeAudioPlayer.nativeSetEqNodeBands(
            node.id,
            profile.name,
            freqs.toFloatArray(),
            gains.toFloatArray(),
            qs.toFloatArray(),
            types.toIntArray()
        )
    }

    // ── Системная AudioEffect сессия (Dolby / Dirac / Wavelet) ───────────────

    fun openSystemEffectSession(context: Context) {
        val sid = try { NativeAudioPlayer.nativeGetAAudioSessionId() } catch (_: Exception) { 0 }
        if (sid <= 0 || sid == openedEffectSessionId) return
        closeSystemEffectSession(context)
        openedEffectSessionId = sid
        context.sendBroadcast(Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
            putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        })
    }

    fun closeSystemEffectSession(context: Context) {
        val prev = openedEffectSessionId
        if (prev <= 0) return
        openedEffectSessionId = 0
        context.sendBroadcast(Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, prev)
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
        })
    }
}