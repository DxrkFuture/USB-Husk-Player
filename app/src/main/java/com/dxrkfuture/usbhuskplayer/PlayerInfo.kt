package com.dxrkfuture.usbhuskplayer

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.ui.components.HairlineDivider
import com.dxrkfuture.usbhuskplayer.ui.theme.HuskSoftWhite
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalDynamicAccent
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalBitPerfectGreen
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalDspBlue
import com.dxrkfuture.usbhuskplayer.ui.theme.SignalResampleAmber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

internal fun formatSampleRate(context: Context, rate: Int): String = when {
    rate <= 0 -> "—"
    rate < 1000 -> context.getString(R.string.audio_hz_value, rate)
    rate % 1000 == 0 -> context.getString(R.string.audio_khz_value, (rate / 1000).toString())
    else -> context.getString(
        R.string.audio_khz_value,
        String.format(Locale.US, "%.3f", rate / 1000.0).trimEnd('0').trimEnd('.')
    )
}

@Composable
internal fun formatSampleRate(rate: Int): String =
    formatSampleRate(LocalContext.current, rate)

private fun formatSampleRateCompact(rate: Int): String = when {
    rate <= 0 -> "—"
    rate < 1000 -> "${rate}Hz"
    rate % 1000 == 0 -> "${rate / 1000}kHz"
    else -> String.format(Locale.US, "%.1fkHz", rate / 1000.0)
}

@Composable
internal fun formatChannels(ch: Int): String = when {
    ch <= 0 -> "—"
    ch == 1 -> stringResource(R.string.audio_channels_mono)
    ch == 2 -> stringResource(R.string.audio_channels_stereo)
    else -> stringResource(R.string.audio_channels_count, ch)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AudioSpecLine(
    track: AudioFile,
    metadata: AudioMetadataEntity?,
    isPlaying: Boolean,
    onOpenPath: () -> Unit,
    modifier: Modifier = Modifier,
    onAmbientDark: Boolean = false
) {
    // Default true = output capsule (e.g. "USB DAC • 24bit / 96kHz"), tap toggles source file details
    var showDac by rememberSaveable { mutableStateOf(true) }
    val haptics = LocalHapticFeedback.current

    val pipe by produceState<Map<String, Any>?>(null, track.path, isPlaying) {
        delay(250)
        value = withContext(Dispatchers.IO) { GlobalUtils.getPipelineInfo() }
    }

    val trackText = run {
        val sr = metadata?.sampleRate?.takeIf { it > 0 }
            ?: track.metadata["sampleRate"]?.toIntOrNull() ?: 0
        val bits = metadata?.bitsPerSample?.takeIf { it > 0 }
            ?: track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
        val codec = (metadata?.codec?.takeIf { it.isNotBlank() }
            ?: metadata?.format?.takeIf { it.isNotBlank() }
            ?: track.extension.takeIf { it.isNotBlank() })
            ?.uppercase()
        val rateBits = listOfNotNull(
            bits.takeIf { it > 0 }?.let { "${it}bit" },
            sr.takeIf { it > 0 }?.let(::formatSampleRateCompact)
        ).joinToString(" / ")
        listOfNotNull(
            codec,
            rateBits.takeIf { it.isNotEmpty() }
        ).joinToString(" • ").ifEmpty { "—" }
    }

    val dacNameRaw = (pipe?.get("dacName") as? String) ?: ""
    val isSystemAudio = dacNameRaw.contains("Android Audio", ignoreCase = true) ||
        GlobalUtils.getCurrentDeviceId() == GlobalUtils.SYSTEM_AUDIO_DEVICE_ID

    val dacText = run {
        val sr = (pipe?.get("dacSampleRate") as? Number)?.toInt()
            ?: metadata?.sampleRate?.takeIf { it > 0 }
            ?: track.metadata["sampleRate"]?.toIntOrNull() ?: 0
        val bits = (pipe?.get("dacBitDepth") as? Number)?.toInt()
            ?: metadata?.bitsPerSample?.takeIf { it > 0 }
            ?: track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
        val outputLabel = if (isSystemAudio) {
            stringResource(R.string.player_spec_android_audio)
        } else {
            stringResource(R.string.player_spec_usb_dac)
        }
        val rateBits = listOfNotNull(
            bits.takeIf { it > 0 }?.let { "${it}bit" },
            sr.takeIf { it > 0 }?.let(::formatSampleRateCompact)
        ).joinToString(" / ")
        listOfNotNull(
            outputLabel,
            rateBits.takeIf { it.isNotEmpty() }
        ).joinToString(" • ")
    }

    val dynamicAccent = LocalDynamicAccent.current
    val containerColor = if (onAmbientDark) {
        lerp(Color(0xFF16181E), dynamicAccent, 0.08f).copy(alpha = 0.78f)
    } else {
        lerp(MaterialTheme.colorScheme.surfaceContainer, dynamicAccent, 0.10f)
    }
    val borderColor = if (onAmbientDark) {
        lerp(HuskSoftWhite, dynamicAccent, 0.35f).copy(alpha = 0.14f)
    } else {
        dynamicAccent.copy(alpha = 0.18f)
    }
    val contentColor = if (onAmbientDark) {
        HuskSoftWhite.copy(alpha = 0.90f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val iconTint = if (onAmbientDark) {
        dynamicAccent
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = modifier
            .clip(CircleShape)
            .combinedClickable(
                onClick = { showDac = !showDac },
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onOpenPath()
                }
            ),
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(0.5.dp, borderColor)
    ) {
        AnimatedContent(
            targetState = showDac,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
            label = "specLine"
        ) { dac ->
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    when {
                        !dac -> Icons.Default.MusicNote
                        isSystemAudio -> Icons.Default.Speaker
                        else -> Icons.Default.Usb
                    },
                    contentDescription = when {
                        !dac -> stringResource(R.string.player_spec_track)
                        isSystemAudio -> stringResource(R.string.player_spec_speaker_bt)
                        else -> stringResource(R.string.player_spec_dac)
                    },
                    modifier = Modifier.size(13.dp),
                    tint = iconTint
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (dac) dacText else trackText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.5.sp,
                        fontFeatureSettings = "tnum"
                    ),
                    fontWeight = FontWeight.Medium,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// ─── Signal Path (Roon / Poweramp style timeline) ─────────────────────────────

@Composable
internal fun SignalPathDialog(
    track: AudioFile?,
    metadata: AudioMetadataEntity?,
    deviceId: String,
    isPlaying: Boolean,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val dspState by com.dxrkfuture.usbhuskplayer.Utils.DspManager.state.collectAsState()
    val chainState by com.dxrkfuture.usbhuskplayer.Utils.DspChainManager.chainState.collectAsState()

    var deviceLabel by remember { mutableStateOf(deviceId.ifBlank { "—" }) }
    var bufferSize by remember { mutableStateOf("1000") }
    var pipe by remember { mutableStateOf<Map<String, Any>?>(null) }

    LaunchedEffect(track?.path, isPlaying, dspState, chainState) {
        withContext(Dispatchers.IO) {
            val settings = AppDatabase.getDatabase(context).appSettingsDao().getSettings()
            deviceLabel = settings?.deviceId?.ifBlank { null } ?: deviceId.ifBlank { "—" }
            bufferSize = settings?.bufferSize?.toString() ?: "1000"
            pipe = GlobalUtils.getPipelineInfo()
        }
    }

    val meta = metadata
    val fileSr = meta?.sampleRate ?: track?.metadata?.get("sampleRate")?.toIntOrNull() ?: 0
    val fileBits = meta?.bitsPerSample ?: track?.metadata?.get("bitsPerSample")?.toIntOrNull() ?: 0
    val fileCh = meta?.channels?.takeIf { it > 0 } ?: 2
    val fileFmt = meta?.format ?: track?.extension?.ifBlank { null } ?: "—"
    val codecLabel = meta?.codec?.takeIf { it.isNotBlank() }?.uppercase()
        ?: track?.extension?.uppercase()?.ifBlank { null }
        ?: "PCM"

    val dacSr = (pipe?.get("dacSampleRate") as? Number)?.toInt() ?: 0
    val dacBits = (pipe?.get("dacBitDepth") as? Number)?.toInt() ?: 0
    val dacCh = (pipe?.get("dacChannels") as? Number)?.toInt()?.takeIf { it > 0 } ?: 2
    val dacFmt = pipe?.get("dacFormat") as? String ?: "—"
    val dacName = pipe?.get("dacName") as? String ?: "—"
    val swr = ((pipe?.get("swrActive") as? Number)?.toInt() ?: 0) == 1
    val s24 = ((pipe?.get("s24Pack") as? Number)?.toInt() ?: 0) == 1
    val availRates = pipe?.get("availableFormats") as? String

    val liveFileSr = (pipe?.get("fileSampleRate") as? Number)?.toInt()?.takeIf { it > 0 } ?: fileSr
    val liveFileBits = (pipe?.get("fileBitDepth") as? Number)?.toInt()?.takeIf { it > 0 } ?: fileBits
    val liveFileCh = (pipe?.get("fileChannels") as? Number)?.toInt()?.takeIf { it > 0 } ?: fileCh
    val liveFileFmt = (pipe?.get("fileFormat") as? String)?.ifBlank { null } ?: fileFmt

    val volumePct = (pipe?.get("volumePercent") as? Number)?.toInt()
        ?: GlobalUtils.getFilterVolume()
    val preampDb = ((pipe?.get("preampDbX10") as? Number)?.toInt()
        ?: (dspState.settings.preampDb * 10).toInt()) / 10f

    val eqEnabled = if (pipe?.containsKey("eqEnabled") == true) {
        ((pipe?.get("eqEnabled") as? Number)?.toInt() ?: 0) == 1
    } else dspState.settings.eqEnabled
    val eqProfileName = (pipe?.get("eqProfileName") as? String)?.ifBlank { null }
        ?: dspState.activeProfile?.name
        ?: stringResource(R.string.processing_node_parametric_eq_short)
    val eqBandCount = (pipe?.get("eqBandCount") as? Number)?.toInt()
        ?: dspState.activeBands.size

    val monoEnabled = if (pipe?.containsKey("monoEnabled") == true) {
        ((pipe?.get("monoEnabled") as? Number)?.toInt() ?: 0) == 1
    } else dspState.settings.monoMode

    val balancePct = (pipe?.get("balancePct") as? Number)?.toInt()
        ?: (dspState.settings.balance * 100).toInt()

    val stereoWidthPct = (pipe?.get("stereoWidthPct") as? Number)?.toInt()
        ?: (dspState.settings.stereoWidth * 100).toInt()

    val crossfeedEnabled = if (pipe?.containsKey("crossfeedEnabled") == true) {
        ((pipe?.get("crossfeedEnabled") as? Number)?.toInt() ?: 0) == 1
    } else dspState.settings.crossfeedEnabled
    val crossfeedPct = (pipe?.get("crossfeedPct") as? Number)?.toInt()
        ?: (dspState.settings.crossfeedLevel * 100).toInt()

    val reverbEnabled = if (pipe?.containsKey("reverbEnabled") == true) {
        ((pipe?.get("reverbEnabled") as? Number)?.toInt() ?: 0) == 1
    } else dspState.settings.reverbEnabled
    val reverbWetPct = (pipe?.get("reverbWetPct") as? Number)?.toInt()
        ?: (dspState.settings.reverbWet * 100).toInt()

    val limiterEnabled = if (pipe?.containsKey("limiterEnabled") == true) {
        ((pipe?.get("limiterEnabled") as? Number)?.toInt() ?: 0) == 1
    } else dspState.settings.limiterEnabled
    val limiterThresholdDb = ((pipe?.get("limiterThresholdDbX10") as? Number)?.toInt()
        ?: (dspState.settings.limiterThresholdDb * 10).toInt()) / 10f

    val chainActive = if (pipe?.containsKey("chainActive") == true) {
        ((pipe?.get("chainActive") as? Number)?.toInt() ?: 0) == 1
    } else true
    val chainSummary = (pipe?.get("chainSummary") as? String)?.trim().orEmpty()

    val dspBypass = if (pipe?.containsKey("dspBypass") == true) {
        ((pipe?.get("dspBypass") as? Number)?.toInt() ?: 1) == 1
    } else {
        (!chainState.masterEnabled || chainState.nodes.none { it.enabled }) && volumePct == 100
    }

    val isSystemAudio = dacName.contains("Android Audio", ignoreCase = true) ||
        deviceLabel == GlobalUtils.SYSTEM_AUDIO_DEVICE_ID
    val rateChanged = swr && liveFileSr > 0 && dacSr > 0 && liveFileSr != dacSr
    val isBitPerfect = !isSystemAudio &&
        !rateChanged && dspBypass && !(swr && liveFileBits != dacBits && dacBits > 0)

    val swrSummary = remember(context, swr, s24, liveFileSr, dacSr, liveFileBits, dacBits, liveFileFmt, dacFmt) {
        if (!swr && !s24) {
            context.getString(R.string.signal_path_swr_bypass)
        } else {
            val parts = mutableListOf<String>()
            if (rateChanged) {
                parts.add(
                    context.getString(
                        R.string.signal_path_swr_rate,
                        formatSampleRate(context, liveFileSr),
                        formatSampleRate(context, dacSr)
                    )
                )
            }
            val outWireFmt = if (s24) "S24_3LE" else dacFmt
            if (liveFileFmt.isNotBlank() && outWireFmt.isNotBlank() && !liveFileFmt.equals(outWireFmt, true)) {
                parts.add(context.getString(R.string.signal_path_swr_format, liveFileFmt, outWireFmt))
            } else if (s24) {
                parts.add(context.getString(R.string.signal_path_swr_pack))
            }
            parts.joinToString("\n").ifEmpty {
                context.getString(R.string.signal_path_swr_lossless_conv)
            }
        }
    }

    val dspLines = buildList {
        if (volumePct != 100) add(stringResource(R.string.signal_path_dsp_volume, volumePct))
        if (chainActive) {
            if (chainSummary.isNotBlank()) add(chainSummary)
        } else {
            if (kotlin.math.abs(preampDb) > 0.05f) {
                add(stringResource(R.string.signal_path_dsp_preamp, preampDb))
            }
            if (eqEnabled) {
                add(stringResource(R.string.signal_path_dsp_eq, eqProfileName, eqBandCount))
            }
            if (crossfeedEnabled) add(stringResource(R.string.signal_path_dsp_crossfeed, crossfeedPct))
            if (monoEnabled) {
                add(stringResource(R.string.signal_path_dsp_mono))
            } else if (stereoWidthPct != 100) {
                add(stringResource(R.string.signal_path_dsp_stereo_width, stereoWidthPct))
            }
            if (balancePct != 0) {
                add(
                    stringResource(
                        R.string.signal_path_dsp_balance,
                        if (balancePct > 0) "R+$balancePct" else "L$balancePct"
                    )
                )
            }
            if (reverbEnabled) add(stringResource(R.string.signal_path_dsp_reverb, reverbWetPct))
            if (limiterEnabled) {
                add(stringResource(R.string.signal_path_dsp_limiter, limiterThresholdDb))
            }
        }
    }

    val dynamicAccent = LocalDynamicAccent.current
    val statusColor = when {
        !isPlaying && track == null -> MaterialTheme.colorScheme.onSurfaceVariant
        isSystemAudio -> dynamicAccent
        isBitPerfect && !swr -> SignalBitPerfectGreen
        rateChanged -> SignalResampleAmber
        !dspBypass -> dynamicAccent
        else -> SignalBitPerfectGreen
    }
    val statusTitle = when {
        track == null -> stringResource(R.string.signal_path_status_no_track)
        isSystemAudio -> stringResource(R.string.signal_path_status_normal)
        isBitPerfect && !swr -> stringResource(R.string.signal_path_status_bit_perfect)
        isBitPerfect -> stringResource(R.string.signal_path_status_lossless_pack)
        rateChanged -> stringResource(R.string.signal_path_status_resampling)
        else -> stringResource(R.string.signal_path_status_dsp)
    }

    InfoSheetDialog(
        title = stringResource(R.string.signal_path_title),
        icon = Icons.Default.Tune,
        onDismiss = onDismiss
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(statusColor.copy(alpha = 0.10f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(statusColor)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    statusTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = statusColor
                )
                Text(
                    when {
                        !isPlaying -> stringResource(R.string.signal_path_sub_waiting)
                        isSystemAudio -> stringResource(R.string.signal_path_sub_system_mixer)
                        else -> stringResource(R.string.signal_path_sub_usb_stream)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        val liveFileBitsText = if (liveFileBits > 0) {
            stringResource(R.string.track_info_bits_value, liveFileBits)
        } else "—"
        SignalPathNode(
            dotColor = SignalBitPerfectGreen,
            title = stringResource(R.string.signal_path_source_title, codecLabel),
            subtitle = "${formatSampleRate(liveFileSr)} · $liveFileBitsText · ${formatChannels(liveFileCh)}",
            detail = "${track?.path?.substringAfterLast('/') ?: "—"} ($liveFileFmt)",
            isLast = false
        )

        SignalPathNode(
            dotColor = when {
                !swr && !s24 -> SignalBitPerfectGreen
                rateChanged -> SignalResampleAmber
                else -> SignalDspBlue
            },
            title = stringResource(R.string.signal_path_resampler_title),
            subtitle = swrSummary,
            isLast = false
        )

        SignalPathNode(
            dotColor = if (dspLines.isEmpty()) SignalBitPerfectGreen else SignalDspBlue,
            title = stringResource(R.string.signal_path_dsp_title),
            subtitle = if (dspLines.isEmpty()) {
                stringResource(R.string.signal_path_dsp_off)
            } else {
                dspLines.joinToString("\n")
            },
            isLast = false
        )

        val dacWire = if (s24) stringResource(R.string.signal_path_wire_s24) else dacFmt.ifBlank { "—" }
        val dacTitle = when {
            isSystemAudio -> stringResource(
                R.string.signal_path_output_system,
                dacName.takeIf { it.isNotBlank() && it != "—" }
                    ?: stringResource(R.string.player_spec_android_audio)
            )
            dacName.isNotBlank() && dacName != "—" -> stringResource(R.string.signal_path_output_usb, dacName)
            else -> stringResource(R.string.signal_path_output_usb, deviceLabel)
        }
        val dacBitsText = if (dacBits > 0) {
            stringResource(R.string.track_info_bits_value, dacBits)
        } else "—"
        SignalPathNode(
            dotColor = statusColor,
            title = dacTitle,
            subtitle = "${formatSampleRate(dacSr)} · $dacBitsText · ${formatChannels(dacCh)}",
            detail = buildString {
                if (isSystemAudio) {
                    append(stringResource(R.string.signal_path_detail_system, bufferSize))
                } else {
                    append(stringResource(R.string.signal_path_detail_usb, dacWire, bufferSize))
                    if (!availRates.isNullOrBlank()) {
                        append("\n")
                        append(stringResource(R.string.signal_path_supported_rates, availRates))
                    }
                }
            },
            isLast = true
        )
    }
}

@Composable
private fun SignalPathNode(
    dotColor: Color,
    title: String,
    subtitle: String,
    detail: String? = null,
    isLast: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        Column(
            modifier = Modifier.width(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(3.dp))
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(dotColor.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
            }
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(1.5.dp)
                        .weight(1f)
                        .padding(vertical = 3.dp)
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                )
            }
        }

        Spacer(Modifier.width(10.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (isLast) 4.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InfoSheetDialog(
    title: String,
    icon: ImageVector,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accentColor = LocalDynamicAccent.current
    val sheetBg = lerp(MaterialTheme.colorScheme.surfaceContainerLow, accentColor, 0.08f)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = sheetBg,
        scrimColor = Color.Black.copy(alpha = 0.28f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        icon,
                        null,
                        Modifier.size(18.dp),
                        tint = accentColor
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Close,
                        stringResource(R.string.common_close),
                        Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                content = content
            )
        }
    }
}

@Composable
internal fun SpecRow(
    label: String,
    value: String,
    @Suppress("UNUSED_PARAMETER") showDivider: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
            modifier = Modifier.weight(0.36f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFeatureSettings = "tnum"
            ),
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.64f)
        )
    }
}
