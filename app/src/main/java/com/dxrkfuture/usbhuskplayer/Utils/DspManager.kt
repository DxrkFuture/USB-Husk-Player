package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import com.dxrkfuture.usbhuskplayer.R
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class EqBandDto(
    val frequency: Float,
    val gainDb: Float,
    val q: Float = 1.41f,
    val type: Int = 0 // 0 = PK, 1 = LSC, 2 = HSC
)

data class FreqPointDto(
    val freq: Float,
    val db: Float
)

data class DspUiState(
    val settings: DspSettingsEntity = DspSettingsEntity(),
    val activeProfile: EqProfileEntity? = null,
    val activeBands: List<EqBandDto> = default10Bands(),
    val profiles: List<EqProfileEntity> = emptyList()
) {
    val isAnyProcessingActive: Boolean
        get() = settings.eqEnabled ||
                kotlin.math.abs(settings.preampDb) > 0.05f ||
                settings.monoMode ||
                kotlin.math.abs(settings.balance) > 0.01f ||
                kotlin.math.abs(settings.stereoWidth - 1f) > 0.01f ||
                settings.crossfeedEnabled ||
                settings.reverbEnabled ||
                settings.limiterEnabled

    companion object {
        val STANDARD_10_FREQS = floatArrayOf(
            31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f
        )

        fun default10Bands(): List<EqBandDto> = STANDARD_10_FREQS.map { f ->
            EqBandDto(frequency = f, gainDb = 0f, q = 1.41f, type = 0)
        }
    }
}

object DspManager {
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(DspUiState())
    val state: StateFlow<DspUiState> = _state.asStateFlow()

    fun bandsFromJson(json: String?): List<EqBandDto> {
        if (json.isNullOrBlank()) return DspUiState.default10Bands()
        return try {
            val type = TypeToken.getParameterized(List::class.java, EqBandDto::class.java).type
            gson.fromJson<List<EqBandDto>>(json, type) ?: DspUiState.default10Bands()
        } catch (_: Exception) {
            DspUiState.default10Bands()
        }
    }

    fun bandsToJson(bands: List<EqBandDto>): String = gson.toJson(bands)

    fun curveFromJson(json: String?): List<FreqPointDto> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val type = TypeToken.getParameterized(List::class.java, FreqPointDto::class.java).type
            gson.fromJson<List<FreqPointDto>>(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun curveToJson(curve: List<FreqPointDto>): String = gson.toJson(curve)

    fun resetState() {
        val clean = DspUiState()
        _state.value = clean
        pushAllToNative(clean)
    }

    suspend fun loadAndApplySavedDsp(context: Context) = withContext(Dispatchers.IO) {
        try {
            val db = AppDatabase.getDatabase(context)
            val savedSettings = db.dspSettingsDao().get() ?: DspSettingsEntity()
            val allProfiles = db.eqProfileDao().getAll()
            val activeProfile = allProfiles.firstOrNull { it.id == savedSettings.activeProfileId }
            val bands = activeProfile?.let { bandsFromJson(it.bandsJson) }
                ?: DspUiState.default10Bands()

            val newState = DspUiState(
                settings = savedSettings,
                activeProfile = activeProfile,
                activeBands = bands,
                profiles = allProfiles
            )
            _state.value = newState
            pushAllToNative(newState)
            logDebug("DspManager: loaded & applied (eq=${savedSettings.eqEnabled}, profile=${activeProfile?.name})")
        } catch (e: Exception) {
            logError("DspManager: loadAndApplySavedDsp failed", e)
        }
    }

    private fun pushAllToNative(s: DspUiState) {
        val st = s.settings
        NativeAudioPlayer.nativeSetPreampDb(st.preampDb)

        val freqs = FloatArray(s.activeBands.size) { s.activeBands[it].frequency }
        val gains = FloatArray(s.activeBands.size) { s.activeBands[it].gainDb }
        val qs    = FloatArray(s.activeBands.size) { s.activeBands[it].q }
        val types = IntArray(s.activeBands.size)   { s.activeBands[it].type }

        NativeAudioPlayer.nativeSetEqualizer(
            enabled     = st.eqEnabled,
            profileName = s.activeProfile?.name ?: "Manual EQ",
            freqs       = freqs,
            gainsDb     = gains,
            qFactors    = qs,
            types       = types
        )

        NativeAudioPlayer.nativeSetAudioEffects(
            monoMode         = st.monoMode,
            balance          = st.balance,
            stereoWidth      = st.stereoWidth,
            crossfeedEnabled = st.crossfeedEnabled,
            crossfeedLevel   = st.crossfeedLevel,
            reverbEnabled    = st.reverbEnabled,
            roomSize         = st.reverbRoomSize,
            damping          = st.reverbDamping,
            wet              = st.reverbWet
        )

        NativeAudioPlayer.nativeSetLimiter(
            enabled     = st.limiterEnabled,
            thresholdDb = st.limiterThresholdDb,
            releaseMs   = st.limiterReleaseMs
        )
    }

    fun updateSettings(context: Context, transform: (DspSettingsEntity) -> DspSettingsEntity) {
        val current = _state.value
        val updatedSettings = transform(current.settings)
        val next = current.copy(settings = updatedSettings)
        _state.value = next
        pushAllToNative(next)
        scope.launch {
            AppDatabase.getDatabase(context).dspSettingsDao().save(updatedSettings)
            DspChainManager.syncEqFromAutoEq(
                context = context,
                eqEnabled = updatedSettings.eqEnabled,
                profileName = next.activeProfile?.name ?: "Manual EQ",
                bands = next.activeBands,
                profileId = next.activeProfile?.id
            )
        }
    }

    fun applyBandsLive(
        context: Context,
        bands: List<EqBandDto>,
        preampDb: Float? = null,
        profileName: String? = null,
        enableEq: Boolean = true
    ) {
        val cur = _state.value
        val updatedSettings = cur.settings.copy(
            eqEnabled = enableEq,
            preampDb = preampDb ?: cur.settings.preampDb
        )
        val resolvedName = profileName ?: cur.activeProfile?.name ?: "Manual EQ"
        val updatedProfile = cur.activeProfile?.copy(
            name = resolvedName,
            preampDb = preampDb ?: cur.activeProfile.preampDb,
            bandsJson = bandsToJson(bands)
        )
        val next = cur.copy(
            settings = updatedSettings,
            activeProfile = updatedProfile,
            activeBands = bands
        )
        _state.value = next
        pushAllToNative(next)
        scope.launch {
            AppDatabase.getDatabase(context).dspSettingsDao().save(updatedSettings)
            DspChainManager.syncEqFromAutoEq(
                context = context,
                eqEnabled = enableEq,
                profileName = resolvedName,
                bands = bands,
                profileId = -1L,
                preampDb = preampDb
            )
        }
    }

    suspend fun saveProfile(
        context: Context,
        name: String,
        bands: List<EqBandDto>,
        preampDb: Float,
        sourceHeadphone: String?,
        targetHeadphone: String?,
        originalCurve: List<FreqPointDto>,
        targetCurve: List<FreqPointDto>,
        overwriteId: Long? = null
    ): EqProfileEntity = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val entity = EqProfileEntity(
            id = overwriteId ?: 0L,
            name = name.trim().ifEmpty { AppLanguageManager.getString(context, R.string.autoeq_default_profile_name) },
            preampDb = preampDb,
            bandsJson = bandsToJson(bands),
            sourceHeadphone = sourceHeadphone,
            targetHeadphone = targetHeadphone,
            originalCurveJson = curveToJson(originalCurve),
            targetCurveJson = curveToJson(targetCurve),
            updatedAt = System.currentTimeMillis()
        )
        val savedId = db.eqProfileDao().insert(entity)
        val saved = entity.copy(id = if (overwriteId != null && overwriteId > 0) overwriteId else savedId)

        val updatedSettings = _state.value.settings.copy(
            eqEnabled = true,
            activeProfileId = saved.id,
            preampDb = preampDb
        )
        db.dspSettingsDao().save(updatedSettings)

        val all = db.eqProfileDao().getAll()
        val next = _state.value.copy(
            settings = updatedSettings,
            activeProfile = saved,
            activeBands = bands,
            profiles = all
        )
        _state.value = next
        pushAllToNative(next)
        DspChainManager.syncEqFromAutoEq(
            context = context,
            eqEnabled = true,
            profileName = saved.name,
            bands = bands,
            profileId = saved.id,
            preampDb = preampDb
        )
        saved
    }

    suspend fun selectProfile(context: Context, profile: EqProfileEntity) = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val bands = bandsFromJson(profile.bandsJson)
        val updatedSettings = _state.value.settings.copy(
            eqEnabled = true,
            activeProfileId = profile.id,
            preampDb = profile.preampDb
        )
        db.dspSettingsDao().save(updatedSettings)

        val next = _state.value.copy(
            settings = updatedSettings,
            activeProfile = profile,
            activeBands = bands
        )
        _state.value = next
        pushAllToNative(next)
        DspChainManager.syncEqFromAutoEq(
            context = context,
            eqEnabled = true,
            profileName = profile.name,
            bands = bands,
            profileId = profile.id,
            preampDb = profile.preampDb
        )
    }

    suspend fun deleteProfile(context: Context, profileId: Long) = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        db.eqProfileDao().deleteById(profileId)
        val all = db.eqProfileDao().getAll()
        val cur = _state.value
        val wasActive = cur.settings.activeProfileId == profileId
        val nextSettings = if (wasActive) {
            cur.settings.copy(activeProfileId = -1L, eqEnabled = false, preampDb = 0f)
        } else cur.settings

        if (wasActive) db.dspSettingsDao().save(nextSettings)

        val next = cur.copy(
            settings = nextSettings,
            activeProfile = if (wasActive) null else cur.activeProfile,
            activeBands = if (wasActive) DspUiState.default10Bands() else cur.activeBands,
            profiles = all
        )
        _state.value = next
        pushAllToNative(next)
        DspChainManager.clearDeletedProfileFromChains(context, profileId)
    }
}