package com.dxrkfuture.usbhuskplayer.ui.theme

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class CoverPalette(
    val accent: Color = HuskWarmGold,
    val primaryBg: Color = Color(0xFF241D15),
    val secondaryBg: Color = Color(0xFF13151C)
)

val LocalDynamicAccent = compositionLocalOf { HuskWarmGold }
val LocalCoverAccent = compositionLocalOf { HuskWarmGold }
val LocalCoverPalette = compositionLocalOf { CoverPalette() }

val ambientBlurCache = LruCache<String, ImageBitmap>(16)

fun contrastingInk(background: Color): Color =
    if (background.luminance() > 0.42f) HuskDarkInk else HuskSoftWhite

/**
 * Fast 48x48 two-pass box blur cached per track path for ambient backgrounds.
 */
fun createAmbientBlurredBitmap(source: Bitmap): Bitmap? {
    return try {
        val w = 48
        val h = 48
        val scaled = Bitmap.createScaledBitmap(source, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled != source) scaled.recycle()

        val temp = IntArray(w * h)
        val radius = 5
        val div = radius * 2 + 1

        repeat(2) {
            for (y in 0 until h) {
                val rowOff = y * w
                for (x in 0 until w) {
                    var rSum = 0
                    var gSum = 0
                    var bSum = 0
                    for (dx in -radius..radius) {
                        val sx = (x + dx).coerceIn(0, w - 1)
                        val px = pixels[rowOff + sx]
                        rSum += (px shr 16) and 0xFF
                        gSum += (px shr 8) and 0xFF
                        bSum += px and 0xFF
                    }
                    temp[rowOff + x] = (0xFF shl 24) or
                        ((rSum / div) shl 16) or
                        ((gSum / div) shl 8) or
                        (bSum / div)
                }
            }
            for (x in 0 until w) {
                for (y in 0 until h) {
                    var rSum = 0
                    var gSum = 0
                    var bSum = 0
                    for (dy in -radius..radius) {
                        val sy = (y + dy).coerceIn(0, h - 1)
                        val px = temp[sy * w + x]
                        rSum += (px shr 16) and 0xFF
                        gSum += (px shr 8) and 0xFF
                        bSum += px and 0xFF
                    }
                    pixels[y * w + x] = (0xFF shl 24) or
                        ((rSum / div) shl 16) or
                        ((gSum / div) shl 8) or
                        (bSum / div)
                }
            }
        }

        Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    } catch (_: Exception) {
        null
    }
}

suspend fun getOrCreateAmbientBlur(key: String, source: Bitmap?): ImageBitmap? {
    ambientBlurCache.get(key)?.let { return it }
    if (source == null) return null
    return withContext(Dispatchers.Default) {
        ambientBlurCache.get(key)?.let { return@withContext it }
        createAmbientBlurredBitmap(source)?.asImageBitmap()?.also {
            ambientBlurCache.put(key, it)
        }
    }
}

/**
 * Extracts a soft, eye-friendly accent color (HSL saturation <= 0.45, lightness <= 0.65)
 * and two deep ambient background colors from album artwork.
 */
suspend fun extractCoverPalette(bitmap: Bitmap?): CoverPalette = withContext(Dispatchers.Default) {
    if (bitmap == null) return@withContext CoverPalette()
    try {
        val w = 32
        val h = 32
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled != bitmap) scaled.recycle()

        val hsv = FloatArray(3)
        val bucketWeights = FloatArray(12)
        val bucketR = FloatArray(12)
        val bucketG = FloatArray(12)
        val bucketB = FloatArray(12)
        var totalColorful = 0

        for (px in pixels) {
            val r = android.graphics.Color.red(px)
            val g = android.graphics.Color.green(px)
            val b = android.graphics.Color.blue(px)
            android.graphics.Color.RGBToHSV(r, g, b, hsv)
            val sat = hsv[1]
            val valB = hsv[2]
            if (valB < 0.12f || sat < 0.14f) continue

            val bucket = ((hsv[0] / 30f).toInt()).coerceIn(0, 11)
            val weight = sat * sat * (0.35f + 0.65f * valB)
            bucketWeights[bucket] += weight
            bucketR[bucket] += r * weight
            bucketG[bucket] += g * weight
            bucketB[bucket] += b * weight
            totalColorful++
        }

        if (totalColorful == 0) return@withContext CoverPalette()

        val rankedBuckets = (0 until 12)
            .filter { bucketWeights[it] > 0f }
            .sortedByDescending { bucketWeights[it] }

        if (rankedBuckets.isEmpty()) return@withContext CoverPalette()

        fun bucketColorHsl(
            idx: Int,
            satRange: ClosedFloatingPointRange<Float>,
            lightRange: ClosedFloatingPointRange<Float>
        ): Color {
            val wt = bucketWeights[idx]
            val avgR = (bucketR[idx] / wt).toInt().coerceIn(0, 255)
            val avgG = (bucketG[idx] / wt).toInt().coerceIn(0, 255)
            val avgB = (bucketB[idx] / wt).toInt().coerceIn(0, 255)
            val hsl = FloatArray(3)
            ColorUtils.RGBToHSL(avgR, avgG, avgB, hsl)
            val isGreenHue = hsl[0] in 65f..165f
            val maxSat = if (isGreenHue) satRange.endInclusive * 0.78f else satRange.endInclusive
            val maxLight = if (isGreenHue) lightRange.endInclusive * 0.88f else lightRange.endInclusive
            hsl[1] = hsl[1].coerceIn(satRange.start.coerceAtMost(maxSat), maxSat)
            hsl[2] = hsl[2].coerceIn(lightRange.start.coerceAtMost(maxLight), maxLight)
            return Color(ColorUtils.HSLToColor(hsl))
        }

        val topIdx = rankedBuckets[0]
        val secIdx = rankedBuckets.drop(1).firstOrNull { candidate ->
            val diff = kotlin.math.abs(candidate - topIdx)
            val circular = minOf(diff, 12 - diff)
            circular >= 2
        } ?: rankedBuckets.getOrElse(1) { topIdx }

        // Strictly capped for calm, eye-friendly accents & deep ambient backgrounds
        val accent = bucketColorHsl(topIdx, 0.22f..0.42f, 0.48f..0.64f)
        val primaryBg = bucketColorHsl(topIdx, 0.14f..0.28f, 0.14f..0.24f)
        val secondaryBg = bucketColorHsl(secIdx, 0.10f..0.22f, 0.09f..0.17f)

        CoverPalette(
            accent = accent,
            primaryBg = primaryBg,
            secondaryBg = secondaryBg
        )
    } catch (_: Exception) {
        CoverPalette()
    }
}
