package com.dxrkfuture.usbhuskplayer.streaming

import android.util.Log
import com.dxrkfuture.usbhuskplayer.Utils.StreamSourceEntity
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import org.apache.commons.net.ftp.FTPClient
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Bridge between C++ FFmpeg custom AVIOContext and Kotlin OkHttp / Apache Commons Net FTP.
 * Methods are invoked directly from native-lib / AudioDecoder via JNI.
 */
object NetworkStreamBridge {
    private const val TAG = "NetworkStreamBridge"
    private const val AVSEEK_SIZE = 0x10000
    private const val SEEK_SET = 0
    private const val SEEK_CUR = 1
    private const val SEEK_END = 2
    private const val STREAM_BUFFER_BYTES = 128 * 1024

    private val nextHandle = AtomicLong(1L)
    private val streams = ConcurrentHashMap<Long, ActiveStream>()

    private sealed class ActiveStream {
        abstract val url: String
        abstract val aborted: AtomicBoolean
        protected val readScratch = ByteArray(64 * 1024)
        abstract fun isStreamSeekable(): Boolean
        abstract fun read(dst: ByteBuffer, len: Int): Int
        abstract fun seek(offset: Long, whence: Int): Long
        abstract fun abort()
        abstract fun close()
    }

    private class HttpActiveStream(
        override val url: String,
        private val headers: Map<String, String>
    ) : ActiveStream() {
        override val aborted = AtomicBoolean(false)

        @Volatile private var currentCall: Call? = null
        @Volatile private var response: Response? = null
        @Volatile private var input: InputStream? = null
        @Volatile private var position: Long = 0L
        @Volatile var contentLength: Long = -1L
        @Volatile var isSeekable: Boolean = false
        @Volatile private var isLiveIcy: Boolean = false
        @Volatile private var stationFallbackName: String = ""

        fun open(startOffset: Long = 0L): Boolean {
            if (startOffset == 0L) {
                closeCurrentResources()
            }
            if (aborted.get()) return false

            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", "HuskPlayer/1.0")
                .header("Icy-MetaData", "1")
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            if (startOffset > 0L) {
                reqBuilder.header("Range", "bytes=$startOffset-")
            }

            val call = StreamHttpClients.streamClient.newCall(reqBuilder.build())
            if (startOffset == 0L) {
                currentCall = call
            }
            val resp = call.execute()

            if (startOffset > 0L) {
                if (resp.code != 206 || resp.body == null) {
                    if (resp.code == 200) isSeekable = false
                    resp.close()
                    Log.w(TAG, "HTTP seek rejected (${resp.code}) for ${redactUrlForLog(url)}")
                    return false
                }
                closeCurrentResources()
                currentCall = call
            }
            response = resp

            if (!resp.isSuccessful && resp.code != 206) {
                closeCurrentResources()
                Log.e(TAG, "HTTP open failed: ${resp.code} for ${redactUrlForLog(url)}")
                return false
            }

            val body = resp.body ?: run {
                closeCurrentResources()
                return false
            }

            // If user entered a .m3u / .pls URL manually, resolve to first stream URL
            val contentType = resp.header("Content-Type")?.lowercase().orEmpty()
            if (startOffset == 0L && (
                    contentType.contains("mpegurl") ||
                        contentType.contains("scpls") ||
                        url.substringBefore('?').endsWith(".m3u", ignoreCase = true) ||
                        url.substringBefore('?').endsWith(".pls", ignoreCase = true)
                    )
            ) {
                val text = body.string()
                closeCurrentResources()
                val resolved = parsePlaylistFirstUrl(text)
                if (!resolved.isNullOrBlank() && resolved != url) {
                    return openUrl(resolved, 0L)
                }
                return false
            }

            val icyMetaInt = resp.header("icy-metaint")?.toIntOrNull() ?: 0
            val icyName = resp.header("icy-name")?.trim().orEmpty()
            if (icyName.isNotBlank()) {
                stationFallbackName = icyName
            }
            isLiveIcy = icyMetaInt > 0

            val respLen = body.contentLength()
            val actualStartPos: Long
            if (startOffset == 0L) {
                contentLength = if (icyMetaInt > 0 || respLen <= 0L) -1L else respLen
                val acceptRanges = resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                isSeekable = !isLiveIcy && contentLength > 0L && (acceptRanges || url.contains("/rest/stream"))
                actualStartPos = 0L
            } else {
                actualStartPos = startOffset
            }

            val rawStream = body.byteStream()
            val cleanStream: InputStream = if (icyMetaInt > 0) {
                IcyMetadataInputStream(rawStream, icyMetaInt) { streamTitle ->
                    handleIcyTitle(streamTitle)
                }
            } else {
                rawStream
            }
            input = BufferedInputStream(cleanStream, STREAM_BUFFER_BYTES)
            position = actualStartPos
            return true
        }

        private fun openUrl(targetUrl: String, startOffset: Long): Boolean {
            closeCurrentResources()
            if (aborted.get()) return false
            val reqBuilder = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", "HuskPlayer/1.0")
                .header("Icy-MetaData", "1")
            filterRedirectHeaders(url, targetUrl, headers).forEach { (k, v) -> reqBuilder.header(k, v) }
            val call = StreamHttpClients.streamClient.newCall(reqBuilder.build())
            currentCall = call
            val resp = call.execute()
            response = resp
            if (!resp.isSuccessful && resp.code != 206) {
                closeCurrentResources()
                return false
            }
            val body = resp.body ?: run {
                closeCurrentResources()
                return false
            }
            val icyMetaInt = resp.header("icy-metaint")?.toIntOrNull() ?: 0
            val icyName = resp.header("icy-name")?.trim().orEmpty()
            if (icyName.isNotBlank()) stationFallbackName = icyName
            isLiveIcy = icyMetaInt > 0
            contentLength = if (icyMetaInt > 0 || body.contentLength() <= 0L) -1L else body.contentLength()
            isSeekable = false
            val rawStream = body.byteStream()
            val cleanStream: InputStream = if (icyMetaInt > 0) {
                IcyMetadataInputStream(rawStream, icyMetaInt) { streamTitle -> handleIcyTitle(streamTitle) }
            } else rawStream
            input = BufferedInputStream(cleanStream, STREAM_BUFFER_BYTES)
            position = 0L
            return true
        }

        private fun parsePlaylistFirstUrl(text: String): String? {
            for (line in text.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                if (trimmed.startsWith("File1=", ignoreCase = true)) {
                    return trimmed.substringAfter('=').trim()
                }
                if (trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true)
                ) {
                    return trimmed
                }
            }
            return null
        }

        override fun isStreamSeekable(): Boolean = isSeekable && contentLength > 0L

        private fun handleIcyTitle(rawTitle: String) {
            val trimmed = rawTitle.trim()
            if (trimmed.isEmpty()) return
            val sepIdx = trimmed.indexOf(" - ")
            val (artist, title) = if (sepIdx > 0 && sepIdx + 3 < trimmed.length) {
                trimmed.substring(0, sepIdx).trim() to trimmed.substring(sepIdx + 3).trim()
            } else {
                stationFallbackName to trimmed
            }
            StreamPlaybackRegistry.onLiveMetadata?.invoke(url, title, artist)
        }

        override fun read(dst: ByteBuffer, len: Int): Int {
            if (aborted.get()) return -1
            val stream = input ?: return -1
            val maxRead = minOf(len, readScratch.size, dst.remaining())
            if (maxRead <= 0) return 0
            return try {
                val n = stream.read(readScratch, 0, maxRead)
                if (n > 0) {
                    dst.put(readScratch, 0, n)
                    position += n
                    n
                } else {
                    0 // EOF
                }
            } catch (e: IOException) {
                if (aborted.get()) -1 else {
                    Log.w(TAG, "HTTP read error: ${e.message}")
                    -1
                }
            }
        }

        override fun seek(offset: Long, whence: Int): Long {
            if (aborted.get()) return -1L
            if (whence == AVSEEK_SIZE) {
                return if (contentLength > 0L) contentLength else -1L
            }
            if (!isSeekable || contentLength <= 0L) return -1L

            val target = when (whence) {
                SEEK_SET -> offset
                SEEK_CUR -> position + offset
                SEEK_END -> contentLength + offset
                else -> return -1L
            }.coerceIn(0L, contentLength)

            if (target == position) return target
            return try {
                if (open(target)) position else -1L
            } catch (e: Exception) {
                Log.w(TAG, "HTTP seek failed: ${e.message}")
                -1L
            }
        }

        private fun closeCurrentResources() {
            try { currentCall?.cancel() } catch (_: Exception) {}
            try { input?.close() } catch (_: Exception) {}
            try { response?.close() } catch (_: Exception) {}
            currentCall = null
            input = null
            response = null
        }

        override fun abort() {
            aborted.set(true)
            closeCurrentResources()
        }

        override fun close() {
            aborted.set(true)
            closeCurrentResources()
        }
    }

    private class FtpActiveStream(
        override val url: String,
        private val config: StreamPlaybackRegistry.FtpConfig
    ) : ActiveStream() {
        override val aborted = AtomicBoolean(false)

        @Volatile private var client: FTPClient? = null
        @Volatile private var input: InputStream? = null
        @Volatile private var position: Long = 0L
        @Volatile private var contentLength: Long = config.knownSize

        fun open(startOffset: Long = 0L): Boolean {
            closeCurrentResources()
            if (aborted.get()) return false

            val source = StreamSourceEntity(
                type = StreamSourceType.FTP.dbKey,
                name = "FTP",
                url = config.host,
                port = config.port,
                path = "/",
                username = config.username,
                password = config.password
            )
            val ftp = FtpClientManager.createAndConnect(source)
            client = ftp

            if (contentLength <= 0L) {
                contentLength = try {
                    val file = ftp.mlistFile(config.remotePath)
                    file?.size ?: -1L
                } catch (_: Exception) {
                    -1L
                }
            }

            if (startOffset > 0L) {
                ftp.restartOffset = startOffset
            }
            val raw = ftp.retrieveFileStream(config.remotePath) ?: run {
                closeCurrentResources()
                return false
            }
            input = BufferedInputStream(raw, STREAM_BUFFER_BYTES)
            position = startOffset
            return true
        }

        override fun isStreamSeekable(): Boolean = contentLength > 0L

        override fun read(dst: ByteBuffer, len: Int): Int {
            if (aborted.get()) return -1
            val stream = input ?: return -1
            val maxRead = minOf(len, readScratch.size, dst.remaining())
            if (maxRead <= 0) return 0
            return try {
                val n = stream.read(readScratch, 0, maxRead)
                if (n > 0) {
                    dst.put(readScratch, 0, n)
                    position += n
                    n
                } else {
                    0
                }
            } catch (e: IOException) {
                if (aborted.get()) -1 else {
                    Log.w(TAG, "FTP read error: ${e.message}")
                    -1
                }
            }
        }

        override fun seek(offset: Long, whence: Int): Long {
            if (aborted.get()) return -1L
            if (whence == AVSEEK_SIZE) {
                return if (contentLength > 0L) contentLength else -1L
            }
            if (contentLength <= 0L) return -1L

            val target = when (whence) {
                SEEK_SET -> offset
                SEEK_CUR -> position + offset
                SEEK_END -> contentLength + offset
                else -> return -1L
            }.coerceIn(0L, contentLength)

            if (target == position) return target
            return try {
                if (open(target)) position else -1L
            } catch (e: Exception) {
                Log.w(TAG, "FTP seek failed: ${e.message}")
                -1L
            }
        }

        private fun closeCurrentResources() {
            try { input?.close() } catch (_: Exception) {}
            FtpClientManager.safeDisconnect(client)
            input = null
            client = null
        }

        override fun abort() {
            aborted.set(true)
            closeCurrentResources()
        }

        override fun close() {
            aborted.set(true)
            closeCurrentResources()
        }
    }

    internal class IcyMetadataInputStream(
        input: InputStream,
        private val metaInt: Int,
        private val onTitle: (String) -> Unit
    ) : FilterInputStream(input) {
        private var bytesUntilMeta = metaInt
        private var lastTitle: String? = null

        override fun read(): Int {
            val single = ByteArray(1)
            val n = read(single, 0, 1)
            return if (n <= 0) -1 else (single[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            if (bytesUntilMeta == 0) {
                if (!readAndStripIcyBlock()) return -1
                bytesUntilMeta = metaInt
            }
            val toRead = minOf(len, bytesUntilMeta)
            val readCount = `in`.read(b, off, toRead)
            if (readCount > 0) {
                bytesUntilMeta -= readCount
            }
            return readCount
        }

        private fun readAndStripIcyBlock(): Boolean {
            val lenByte = `in`.read()
            if (lenByte < 0) return false
            val metaLen = (lenByte and 0xFF) * 16
            if (metaLen <= 0) return true

            val metaBuf = ByteArray(metaLen)
            var offset = 0
            while (offset < metaLen) {
                val n = `in`.read(metaBuf, offset, metaLen - offset)
                if (n < 0) return false
                offset += n
            }

            val metaStr = String(metaBuf, Charsets.UTF_8).trimEnd('\u0000')
            val match = ICY_TITLE_REGEX.find(metaStr)
            val title = match?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (title.isNotEmpty() && title != lastTitle) {
                lastTitle = title
                onTitle(title)
            }
            return true
        }

        companion object {
            private val ICY_TITLE_REGEX = Regex("""StreamTitle='(.*?)';""")
        }
    }

    @JvmStatic
    fun openStream(url: String): Long {
        return try {
            val handle = nextHandle.getAndIncrement()
            val stream: ActiveStream = if (url.startsWith("ftp://", ignoreCase = true)) {
                val cfg = StreamPlaybackRegistry.getFtpConfig(url)
                    ?: StreamPlaybackRegistry.resolveFtpConfig(url)
                    ?: parseFtpConfigFromUrl(url)
                val ftpStream = FtpActiveStream(url, cfg)
                if (!ftpStream.open(0L)) return -1L
                ftpStream
            } else {
                val headers = StreamPlaybackRegistry.getHttpHeaders(url)
                    .ifEmpty { StreamPlaybackRegistry.resolveHttpHeaders(url) }
                val httpStream = HttpActiveStream(url, headers)
                if (!httpStream.open(0L)) return -1L
                httpStream
            }
            streams[handle] = stream
            handle
        } catch (e: Exception) {
            Log.e(TAG, "openStream error for ${redactUrlForLog(url)}: ${e.message}")
            -1L
        }
    }

    @JvmStatic
    fun isStreamSeekable(handle: Long): Boolean {
        return streams[handle]?.isStreamSeekable() ?: false
    }

    @JvmStatic
    fun readStream(handle: Long, buffer: ByteBuffer, size: Int): Int {
        val stream = streams[handle] ?: return -1
        buffer.rewind()
        val clamped = size.coerceIn(0, buffer.capacity())
        if (clamped == 0) return 0
        buffer.limit(clamped)
        return stream.read(buffer, clamped)
    }

    @JvmStatic
    fun seekStream(handle: Long, offset: Long, whence: Int): Long {
        val stream = streams[handle] ?: return -1L
        return stream.seek(offset, whence)
    }

    @JvmStatic
    fun abortStream(handle: Long) {
        streams[handle]?.abort()
    }

    @JvmStatic
    fun closeStream(handle: Long) {
        streams.remove(handle)?.close()
    }

    @JvmStatic
    fun onNativeStreamMetadata(title: String, artist: String) {
        if (title.isBlank() && artist.isBlank()) return
        StreamPlaybackRegistry.onLiveMetadata?.invoke(null, title, artist)
    }

    internal fun filterRedirectHeaders(
        sourceUrl: String,
        targetUrl: String,
        headers: Map<String, String>
    ): Map<String, String> {
        if (headers.isEmpty()) return emptyMap()
        val srcUri = try { java.net.URI(sourceUrl) } catch (_: Exception) { null }
        val dstUri = try { java.net.URI(targetUrl) } catch (_: Exception) { null }
        val sameOrigin = srcUri != null && dstUri != null &&
            srcUri.scheme.equals(dstUri.scheme, ignoreCase = true) &&
            srcUri.host.equals(dstUri.host, ignoreCase = true) &&
            effectivePort(srcUri) == effectivePort(dstUri)
        if (sameOrigin) return headers
        return headers.filterKeys { k ->
            !k.equals("Authorization", ignoreCase = true) &&
                !k.equals("Cookie", ignoreCase = true) &&
                !k.equals("Proxy-Authorization", ignoreCase = true)
        }
    }

    private fun effectivePort(uri: java.net.URI): Int = when {
        uri.port > 0 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        uri.scheme.equals("http", ignoreCase = true) -> 80
        else -> -1
    }

    private fun parseFtpConfigFromUrl(url: String): StreamPlaybackRegistry.FtpConfig {
        val uri = URI(url)
        val userInfo = uri.userInfo.orEmpty()
        val user = userInfo.substringBefore(':', "")
        val pass = if (userInfo.contains(':')) userInfo.substringAfter(':') else ""
        return StreamPlaybackRegistry.FtpConfig(
            host = uri.host.orEmpty(),
            port = if (uri.port > 0) uri.port else 21,
            username = user,
            password = pass,
            remotePath = uri.path.ifBlank { "/" }
        )
    }
}
