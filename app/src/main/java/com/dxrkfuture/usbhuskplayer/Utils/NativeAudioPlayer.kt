package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.hardware.usb.UsbDeviceConnection

class NativeAudioPlayer {
    companion object {
        init {
            System.loadLibrary("native-audio")
        }

        @JvmStatic external fun nativeInit(
            filePath: String, device: String,
            sampleRate: Int, channels: Int, bitDepth: Int,
            startPositionMs: Long
        ): Boolean

        @JvmStatic external fun nativeDecodeAndPlay(bufferSize: Int): Int
        @JvmStatic external fun nativeSeek(positionMs: Long): Boolean
        @JvmStatic external fun nativeFlushRingBuffer()
        @JvmStatic external fun nativeResetFade()

        @JvmStatic external fun nativeStop()
        @JvmStatic external fun nativeCleanup()
        @JvmStatic external fun nativeMute()

        @JvmStatic external fun nativeSetVolume(device: String, volumePercent: Int): Boolean

        @JvmStatic external fun nativeSetFilterVolume(volumePercent: Int): Boolean
        @JvmStatic external fun nativeSetPreampDb(preampDb: Float)

        @JvmStatic external fun nativeSetEqualizer(
            enabled: Boolean,
            profileName: String,
            freqs: FloatArray,
            gainsDb: FloatArray,
            qFactors: FloatArray,
            types: IntArray
        )

        @JvmStatic external fun nativeSetAudioEffects(
            monoMode: Boolean,
            balance: Float,
            stereoWidth: Float,
            crossfeedEnabled: Boolean,
            crossfeedLevel: Float,
            reverbEnabled: Boolean,
            roomSize: Float,
            damping: Float,
            wet: Float
        )

        @JvmStatic external fun nativeSetLimiter(
            enabled: Boolean,
            thresholdDb: Float,
            releaseMs: Float
        )

        @JvmStatic external fun nativeSetDspChain(
            masterEnabled: Boolean,
            ids: LongArray,
            types: IntArray,
            enabled: BooleanArray,
            params: FloatArray
        )

        @JvmStatic external fun nativeSetEqNodeBands(
            nodeId: Long,
            profileName: String,
            freqs: FloatArray,
            gainsDb: FloatArray,
            qFactors: FloatArray,
            types: IntArray
        )

        @JvmStatic external fun nativeGetAAudioDeviceId(): Int
        @JvmStatic external fun nativeGetAAudioSessionId(): Int

        @JvmStatic external fun nativeGetFilterVolume(): Int

        @JvmStatic external fun nativeSetBufferMs(bufferMs: Int)

        /** Live pipeline: file rate/bits → SWR? → DAC rate/bits/format */
        @JvmStatic external fun nativeGetPipelineInfo(): Map<String, Any>?

        @JvmStatic external fun nativeGetMetadata(filePath: String): Map<String, Any>?
        @JvmStatic external fun nativeGetCoverArt(filePath: String): ByteArray?
        @JvmStatic external fun nativeHasCoverArt(filePath: String): Boolean

        @JvmStatic external fun nativeSetPendingUsbFd(fd: Int)
        @JvmStatic external fun nativeAttachUsbDac(device: String, fd: Int): Boolean
        @JvmStatic external fun nativeDetachUsbDac(): Boolean
        @JvmStatic external fun nativeSetFallbackReplayGain(
            hasGain: Boolean,
            trackGainDb: Float,
            trackPeak: Float
        )
        @JvmStatic external fun nativeAnalyzeReplayGain(filePath: String): FloatArray?
    }

    private var isInitialized = false
    private var usbConnection: UsbDeviceConnection? = null
    private var ownsUsbConnection = false

    // FIX #4: НЕ закрываем usbConnection здесь.
    // GlobalUtils хранит activeUsbConnection и управляет его жизненным циклом.
    // Старый код: usbConnection?.close() — закрывал то же соединение, что пришло
    // из GlobalUtils.playAudioFile(), делая fd невалидным ещё до libusb_wrap_sys_device().
    // Закрытие происходит только в GlobalUtils.closeActiveUsbConnection() —
    // при смене устройства или выходе из приложения.
    fun setUsbConnection(connection: UsbDeviceConnection) {
        usbConnection = connection
        ownsUsbConnection = false
    }

    fun initialize(
        context: Context,
        audioFile: AudioFile,
        deviceId: String,
        targetSampleRate: Int = 0,
        targetChannels: Int = 0,
        targetBitDepth: Int = 0,
        startPositionMs: Long = 0L
    ): Boolean {
        isInitialized = nativeInit(
            audioFile.path, deviceId,
            targetSampleRate, targetChannels, targetBitDepth,
            startPositionMs
        )
        return isInitialized
    }

    fun play(bufferSize: Int = 4096): Int {
        if (!isInitialized) return -1
        return try {
            nativeDecodeAndPlay(bufferSize)
        } catch (e: Exception) {
            -4
        }
    }

    fun seekTo(positionMs: Long): Boolean {
        return isInitialized && nativeSeek(positionMs)
    }

    fun flushRingBuffer() {
        try {
            nativeFlushRingBuffer()
        } catch (e: Exception) {
            logError("Failed to flush ring buffer", e)
        }
    }

    fun resetFade() {
        try {
            nativeResetFade()
        } catch (e: Exception) {
            // ignore
        }
    }

    fun stop() {
        if (isInitialized) {
            nativeStop()
        }
    }

    // NEW: used for pause and track-switch instead of stop(). Fades output to
    // silence but keeps the USB isochronous pipe running — repeatedly
    // cancelling/resubmitting ISO transfers was producing an audible crackle on
    // real hardware even with a clean digital fade beforehand.
    fun mute() {
        if (isInitialized) {
            try {
                nativeMute()
            } catch (e: Exception) {
                logError("Failed to mute", e)
            }
        }
    }

    fun cleanup() {
        if (isInitialized) {
            nativeCleanup()
            isInitialized = false
        }
        // Не закрываем usbConnection — GlobalUtils.closeActiveUsbConnection() делает это
        usbConnection = null
        ownsUsbConnection = false
    }

    fun setVolume(device: String, volumePercent: Int): Boolean {
        return nativeSetVolume(device, volumePercent)
    }
}