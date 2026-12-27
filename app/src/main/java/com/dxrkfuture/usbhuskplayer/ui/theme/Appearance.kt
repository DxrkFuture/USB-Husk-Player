package com.dxrkfuture.usbhuskplayer.ui.theme

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppThemeMode {
    SYSTEM,
    DARK,
    AMOLED,
    LIGHT
}

enum class AccentMode {
    COVER,
    MONET,
    DEFAULT
}

enum class BackgroundPreset {
    CLEAN,
    TINT,
    AMBIENT_BLUR,
    CUSTOM
}

enum class CustomBgSource {
    COVER_TINT,
    COVER_BLUR,
    SOLID_COLOR
}

data class AppearanceSettings(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val accentMode: AccentMode = AccentMode.COVER,
    val backgroundPreset: BackgroundPreset = BackgroundPreset.CLEAN,
    val playerCoverEffects: Boolean = true,
    val customSource: CustomBgSource = CustomBgSource.COVER_TINT,
    val customColorArgb: Int = 0xFF4A6FA5.toInt(),
    val customIntensity: Float = 0.50f,
    val customDim: Float = 0.45f
) {
    fun clamped(): AppearanceSettings = copy(
        customIntensity = customIntensity.coerceIn(0.1f, 1.0f),
        customDim = customDim.coerceIn(0.0f, 0.85f)
    )
}

object AppearanceManager {
    private const val PREFS_NAME = "husk_appearance_prefs"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_ACCENT_MODE = "accent_mode"
    private const val KEY_BG_PRESET = "bg_preset"
    private const val KEY_PLAYER_COVER_EFFECTS = "player_cover_effects"
    private const val KEY_CUSTOM_SOURCE = "custom_source"
    private const val KEY_CUSTOM_COLOR = "custom_color"
    private const val KEY_CUSTOM_INTENSITY = "custom_intensity"
    private const val KEY_CUSTOM_DIM = "custom_dim"

    private val _settings = MutableStateFlow(AppearanceSettings())
    val settings: StateFlow<AppearanceSettings> = _settings.asStateFlow()

    val isMonetSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val loaded = AppearanceSettings(
            themeMode = enumOrDefault(prefs.getString(KEY_THEME_MODE, null), AppThemeMode.SYSTEM),
            accentMode = enumOrDefault(prefs.getString(KEY_ACCENT_MODE, null), AccentMode.COVER),
            backgroundPreset = enumOrDefault(prefs.getString(KEY_BG_PRESET, null), BackgroundPreset.CLEAN),
            playerCoverEffects = prefs.getBoolean(KEY_PLAYER_COVER_EFFECTS, true),
            customSource = enumOrDefault(prefs.getString(KEY_CUSTOM_SOURCE, null), CustomBgSource.COVER_TINT),
            customColorArgb = prefs.getInt(KEY_CUSTOM_COLOR, 0xFF4A6FA5.toInt()),
            customIntensity = prefs.getFloat(KEY_CUSTOM_INTENSITY, 0.50f),
            customDim = prefs.getFloat(KEY_CUSTOM_DIM, 0.45f)
        ).clamped()
        _settings.value = loaded
    }

    fun update(context: Context, transform: (AppearanceSettings) -> AppearanceSettings) {
        val next = transform(_settings.value).clamped()
        _settings.value = next
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, next.themeMode.name)
            .putString(KEY_ACCENT_MODE, next.accentMode.name)
            .putString(KEY_BG_PRESET, next.backgroundPreset.name)
            .putBoolean(KEY_PLAYER_COVER_EFFECTS, next.playerCoverEffects)
            .putString(KEY_CUSTOM_SOURCE, next.customSource.name)
            .putInt(KEY_CUSTOM_COLOR, next.customColorArgb)
            .putFloat(KEY_CUSTOM_INTENSITY, next.customIntensity)
            .putFloat(KEY_CUSTOM_DIM, next.customDim)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, fallback: T): T =
        raw?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: fallback
}
