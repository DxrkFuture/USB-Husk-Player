package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import androidx.room.withTransaction
import com.dxrkfuture.usbhuskplayer.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import kotlin.math.*

data class HeadphoneMeasurement(
    val entry: AutoEqEntryEntity,
    val rawCurve: List<FreqPointDto>,
    val errorCurve: List<FreqPointDto>,
    val parametricPreampDb: Float,
    val parametricBands: List<EqBandDto>
)

data class AutoEqComputationResult(
    val originalCurve: List<FreqPointDto>,
    val targetCurve: List<FreqPointDto>,
    val predictedCurve: List<FreqPointDto>,
    val preampDb: Float,
    val bands: List<EqBandDto>
)

object AutoEqRepository {
    private const val RAW_BASE = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results"
    private const val CDN_BASE = "https://cdn.jsdelivr.net/gh/jaakkopasanen/AutoEq@master/results"

    // Реальный формат INDEX.md:
    // - [1Custom SA02](./crinacle/711%20in-ear/1Custom%20SA02) by crinacle on 711
    // - [DT 1990 (analytic earpads)](./oratory1990/over-ear/DT%201990%20(analytic%20earpads)) by oratory1990
    private val indexLineRegex = Regex(
        """^\s*-\s+\[(.+?)\]\((?:\./|https?://github\.com/jaakkopasanen/AutoEq/tree/master/results/)(.+?)\)(?:\s+by\s+.*|\s*)$"""
    )

    private val preampRegex = Regex("""Preamp:\s*([+-]?[\d.]+)\s*dB""", RegexOption.IGNORE_CASE)
    private val filterRegex = Regex(
        """Filter\s+\d+:\s+(ON|OFF)\s+(PK|LSC|HSC|LS|HS)\s+Fc\s+([\d.]+)\s*Hz\s+Gain\s+([+-]?[\d.]+)\s*dB\s+Q\s+([\d.]+)""",
        RegexOption.IGNORE_CASE
    )

    private fun httpGetFromMirrors(context: Context, relativePath: String): String {
        val cleanRel = relativePath.trimStart('/').replace(" ", "%20")
        val urls = listOf("$RAW_BASE/$cleanRel", "$CDN_BASE/$cleanRel")
        var lastError: Exception? = null

        for (urlStr in urls) {
            try {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10000
                    readTimeout = 20000
                    setRequestProperty("User-Agent", "USB-Husk-Player/1.7")
                }
                try {
                    val code = conn.responseCode
                    if (code in 200..299) {
                        return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    }
                    lastError = IllegalStateException(
                        AppLanguageManager.getString(context, R.string.autoeq_http_error, code, urlStr)
                    )
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException(
            AppLanguageManager.getString(context, R.string.autoeq_download_error, cleanRel)
        )
    }

    suspend fun ensureIndexLoaded(
        context: Context,
        forceRefresh: Boolean = false
    ): Int = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val dao = db.autoEqDao()
        val existingCount = dao.countIndex()
        if (existingCount > 0 && !forceRefresh) {
            return@withContext existingCount
        }

        val md = httpGetFromMirrors(context, "INDEX.md")
        val parsed = ArrayList<AutoEqEntryEntity>(5000)

        md.lineSequence().forEach { line ->
            val m = indexLineRegex.matchEntire(line) ?: return@forEach
            val name = m.groupValues[1].trim()
            val relPath = m.groupValues[2].trim().trimEnd('/')
            val parts = relPath.split('/')
            val source = parts.getOrNull(0)?.let { decodeSafe(it) } ?: "AutoEQ"
            val formFactor = parts.getOrNull(1)?.let { decodeSafe(it) } ?: "other"

            parsed.add(
                AutoEqEntryEntity(
                    path = relPath,
                    name = name,
                    source = source,
                    formFactor = formFactor
                )
            )
        }

        if (parsed.isEmpty()) {
            throw IllegalStateException(
                AppLanguageManager.getString(context, R.string.autoeq_index_parse_error, md.length)
            )
        }

        db.withTransaction {
            dao.clearIndex()
            parsed.chunked(500).forEach { chunk ->
                dao.insertIndexAll(chunk)
            }
        }
        parsed.size
    }

    private fun decodeSafe(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: Exception) {
        s.replace("%20", " ")
    }

    suspend fun searchHeadphones(context: Context, query: String): List<AutoEqEntryEntity> =
        withContext(Dispatchers.IO) {
            val db = AppDatabase.getDatabase(context)
        val dao = db.autoEqDao()
            if (query.isBlank()) dao.getTopIndex(80)
            else dao.searchIndex(query.trim(), 80)
        }

    suspend fun fetchMeasurement(
        context: Context,
        entry: AutoEqEntryEntity
    ): HeadphoneMeasurement = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val dao = db.autoEqDao()
        val cached = dao.getCached(entry.path)

        val csvText: String
        val eqText: String

        if (cached?.csvData != null && cached.parametricEqText != null) {
            csvText = cached.csvData
            eqText = cached.parametricEqText
        } else {
            val modelSlug = entry.path.substringAfterLast('/')
            val csvRel = "${entry.path}/$modelSlug.csv"
            val eqRel = "${entry.path}/${modelSlug}%20ParametricEQ.txt"

            csvText = cached?.csvData ?: httpGetFromMirrors(context, csvRel)
            eqText = cached?.parametricEqText ?: runCatching { httpGetFromMirrors(context, eqRel) }.getOrDefault("")

            dao.saveCache(
                AutoEqCacheEntity(
                    path = entry.path,
                    csvData = csvText,
                    parametricEqText = eqText
                )
            )
        }

        val (rawCurve, errorCurve) = parseAutoEqCsv(csvText)
        val (preamp, bands) = parseParametricEq(eqText)

        HeadphoneMeasurement(
            entry = entry,
            rawCurve = rawCurve,
            errorCurve = errorCurve,
            parametricPreampDb = preamp,
            parametricBands = bands
        )
    }

    // ─── Парсеры ──────────────────────────────────────────────────────────────

    private fun parseAutoEqCsv(csv: String): Pair<List<FreqPointDto>, List<FreqPointDto>> {
        val raw = ArrayList<FreqPointDto>()
        val err = ArrayList<FreqPointDto>()
        val lines = csv.lineSequence().iterator()
        if (!lines.hasNext()) return raw to err

        val headers = lines.next().split(',').map { it.trim().lowercase() }
        val idxFreq = headers.indexOf("frequency").takeIf { it >= 0 } ?: 0
        val idxRaw = headers.indexOf("raw").takeIf { it >= 0 } ?: 1
        val idxErr = headers.indexOf("error")

        while (lines.hasNext()) {
            val cols = lines.next().split(',')
            if (cols.size <= maxOf(idxFreq, idxRaw)) continue
            val f = cols[idxFreq].trim().toFloatOrNull() ?: continue
            val r = cols[idxRaw].trim().toFloatOrNull() ?: continue
            if (f < 20f || f > 20000f) continue
            raw.add(FreqPointDto(f, r))
            if (idxErr >= 0 && cols.size > idxErr) {
                cols[idxErr].trim().toFloatOrNull()?.let { e ->
                    err.add(FreqPointDto(f, e))
                }
            }
        }
        return raw to err
    }

    fun parseParametricEq(text: String): Pair<Float, List<EqBandDto>> {
        var preamp = 0f
        val bands = ArrayList<EqBandDto>()
        if (text.isBlank()) return preamp to bands

        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            preampRegex.find(line)?.let { m ->
                preamp = m.groupValues[1].toFloatOrNull() ?: preamp
            }
            filterRegex.find(line)?.let { m ->
                val state = m.groupValues[1].uppercase()
                if (state != "ON") return@let
                val typeStr = m.groupValues[2].uppercase()
                val typeInt = when (typeStr) {
                    "LSC", "LS" -> 1
                    "HSC", "HS" -> 2
                    else -> 0
                }
                val fc = m.groupValues[3].toFloatOrNull() ?: return@let
                val gain = m.groupValues[4].toFloatOrNull() ?: return@let
                val q = m.groupValues[5].toFloatOrNull() ?: 1.41f
                bands.add(EqBandDto(frequency = fc, gainDb = gain, q = q, type = typeInt))
            }
        }
        return preamp to bands
    }

    // ─── Расчёт для двух сценариев AutoEQ ─────────────────────────────────────

    fun computeToAutoEqTarget(mine: HeadphoneMeasurement): AutoEqComputationResult {
        val orig = normalizeTo1kIfSpl(resampleCurveLog(mine.rawCurve, 100))
        val err = resampleCurveLog(mine.errorCurve, 100)

        val target = if (err.size == orig.size && err.isNotEmpty()) {
            orig.indices.map { i -> FreqPointDto(orig[i].freq, orig[i].db - err[i].db) }
        } else {
            orig.map { FreqPointDto(it.freq, 0f) }
        }

        val bands = mine.parametricBands.ifEmpty { DspUiState.default10Bands() }
        val predicted = orig.map { pt ->
            val eqDb = computeCascadeMagnitudeDb(bands, pt.freq, 48000.0)
            FreqPointDto(pt.freq, pt.db + eqDb)
        }

        return AutoEqComputationResult(
            originalCurve = orig,
            targetCurve = target,
            predictedCurve = predicted,
            preampDb = mine.parametricPreampDb,
            bands = bands
        )
    }

    fun computeHeadphoneToHeadphone(
        mine: HeadphoneMeasurement,
        desired: HeadphoneMeasurement
    ): AutoEqComputationResult {
        val origA = normalizeTo1kIfSpl(resampleCurveLog(mine.rawCurve, 100))
        val errA = resampleCurveLog(mine.errorCurve, 100)
        val rawB = normalizeTo1kIfSpl(resampleCurveLog(desired.rawCurve, 100))
        val errB = resampleCurveLog(desired.errorCurve, 100)

        val useError = (errA.size == origA.size && errB.size == origA.size && errA.isNotEmpty())
        val targetDelta = FloatArray(origA.size) { i ->
            val d = if (useError) (errB[i].db - errA[i].db) else (rawB[i].db - origA[i].db)
            d.coerceIn(-12f, 12f)
        }

        val targetVisual = origA.indices.map { i ->
            FreqPointDto(origA[i].freq, origA[i].db + targetDelta[i])
        }

        val fittedBands = fit10BandEq(origA.map { it.freq }, targetDelta)
        val eqCurve = origA.map { pt -> computeCascadeMagnitudeDb(fittedBands, pt.freq, 48000.0) }

        val maxBoost = eqCurve.maxOrNull() ?: 0f
        val preamp = if (maxBoost > 0f) -((maxBoost * 10f).roundToInt() / 10f) else 0f

        val predicted = origA.indices.map { i ->
            FreqPointDto(origA[i].freq, origA[i].db + eqCurve[i])
        }

        return AutoEqComputationResult(
            originalCurve = origA,
            targetCurve = targetVisual,
            predictedCurve = predicted,
            preampDb = preamp,
            bands = fittedBands
        )
    }

    private fun normalizeTo1kIfSpl(curve: List<FreqPointDto>): List<FreqPointDto> {
        if (curve.isEmpty()) return curve
        val avgAbs = curve.map { abs(it.db) }.average()
        if (avgAbs <= 25.0) return curve
        val ref = curve.minByOrNull { abs(it.freq - 1000f) }?.db ?: 0f
        return curve.map { FreqPointDto(it.freq, it.db - ref) }
    }

    private fun fit10BandEq(freqs: List<Float>, targetDelta: FloatArray): List<EqBandDto> {
        val centers = DspUiState.STANDARD_10_FREQS
        val gains = FloatArray(centers.size) { 0f }
        val qVal = 1.41f

        val centerIdx = IntArray(centers.size) { c ->
            var best = 0
            var bestDiff = Float.MAX_VALUE
            for (i in freqs.indices) {
                val d = abs(ln(freqs[i]) - ln(centers[c]))
                if (d < bestDiff) { bestDiff = d; best = i }
            }
            best
        }

        repeat(7) {
            val currentBands = centers.indices.map { idx ->
                EqBandDto(centers[idx], gains[idx], qVal, 0)
            }
            for (c in centers.indices) {
                val f = centers[c]
                val curDb = computeCascadeMagnitudeDb(currentBands, f, 48000.0)
                val err = targetDelta[centerIdx[c]] - curDb
                gains[c] = (gains[c] + 0.65f * err).coerceIn(-12f, 12f)
            }
        }

        return centers.indices.map { idx ->
            EqBandDto(
                frequency = centers[idx],
                gainDb = (gains[idx] * 10f).roundToInt() / 10f,
                q = qVal,
                type = 0
            )
        }
    }

    // ─── Математика АЧХ биквад-каскада (RBJ) ──────────────────────────────────

    fun computeCascadeMagnitudeDb(
        bands: List<EqBandDto>,
        freqHz: Float,
        sampleRate: Double = 48000.0
    ): Float {
        if (bands.isEmpty() || freqHz <= 0f) return 0f
        val w = 2.0 * PI * freqHz.toDouble() / sampleRate
        val cosW = cos(w)
        val cos2W = cos(2.0 * w)
        val sinW = sin(w)
        val sin2W = sin(2.0 * w)

        var totalMagSq = 1.0
        for (band in bands) {
            if (abs(band.gainDb) < 0.01f || band.frequency <= 5f || band.frequency >= 0.495 * sampleRate) {
                continue
            }
            val q = max(0.1, band.q.toDouble())
            val A = 10.0.pow(band.gainDb.toDouble() / 40.0)
            val w0 = 2.0 * PI * band.frequency.toDouble() / sampleRate
            val cs = cos(w0)
            val sn = sin(w0)
            val alpha = sn / (2.0 * q)

            val b0: Double; val b1: Double; val b2: Double
            val a0: Double; val a1: Double; val a2: Double

            when (band.type) {
                1 -> { // LOW_SHELF
                    val sq = 2.0 * sqrt(A) * alpha
                    b0 = A * ((A + 1.0) - (A - 1.0) * cs + sq)
                    b1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * cs)
                    b2 = A * ((A + 1.0) - (A - 1.0) * cs - sq)
                    a0 = (A + 1.0) + (A - 1.0) * cs + sq
                    a1 = -2.0 * ((A - 1.0) + (A + 1.0) * cs)
                    a2 = (A + 1.0) + (A - 1.0) * cs - sq
                }
                2 -> { // HIGH_SHELF
                    val sq = 2.0 * sqrt(A) * alpha
                    b0 = A * ((A + 1.0) + (A - 1.0) * cs + sq)
                    b1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cs)
                    b2 = A * ((A + 1.0) + (A - 1.0) * cs - sq)
                    a0 = (A + 1.0) - (A - 1.0) * cs + sq
                    a1 = 2.0 * ((A - 1.0) - (A + 1.0) * cs)
                    a2 = (A + 1.0) - (A - 1.0) * cs - sq
                }
                else -> { // PEAKING
                    b0 = 1.0 + alpha * A
                    b1 = -2.0 * cs
                    b2 = 1.0 - alpha * A
                    a0 = 1.0 + alpha / A
                    a1 = -2.0 * cs
                    a2 = 1.0 - alpha / A
                }
            }

            val numRe = b0 + b1 * cosW + b2 * cos2W
            val numIm = -(b1 * sinW + b2 * sin2W)
            val denRe = a0 + a1 * cosW + a2 * cos2W
            val denIm = -(a1 * sinW + a2 * sin2W)

            val denSq = denRe * denRe + denIm * denIm
            if (denSq > 1e-18) {
                totalMagSq *= (numRe * numRe + numIm * numIm) / denSq
            }
        }
        return (10.0 * log10(max(1e-12, totalMagSq))).toFloat()
    }

    fun resampleCurveLog(src: List<FreqPointDto>, points: Int = 100): List<FreqPointDto> {
        if (src.isEmpty()) return emptyList()
        val sorted = src.sortedBy { it.freq }
        val logMin = ln(20f)
        val logMax = ln(20000f)
        val out = ArrayList<FreqPointDto>(points)
        var j = 0
        for (i in 0 until points) {
            val f = exp(logMin + (logMax - logMin) * i / (points - 1).toFloat())
            while (j + 1 < sorted.size && sorted[j + 1].freq < f) j++
            val db = when {
                f <= sorted.first().freq -> sorted.first().db
                f >= sorted.last().freq -> sorted.last().db
                else -> {
                    val p0 = sorted[j]
                    val p1 = sorted[j + 1]
                    val t = (ln(f) - ln(p0.freq)) / max(1e-6f, ln(p1.freq) - ln(p0.freq))
                    p0.db + (p1.db - p0.db) * t
                }
            }
            out.add(FreqPointDto(f, db))
        }
        return out
    }
}