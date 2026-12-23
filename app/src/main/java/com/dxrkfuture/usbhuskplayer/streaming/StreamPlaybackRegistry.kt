package com.dxrkfuture.usbhuskplayer.streaming

import android.content.Context
import com.dxrkfuture.usbhuskplayer.Utils.StreamSourceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import java.net.URI
import java.util.Collections

object StreamPlaybackRegistry {
    private const val MAX_CACHED_STREAMS = 128

    private fun <V> boundedLruMap(): MutableMap<String, V> = Collections.synchronizedMap(
        object : LinkedHashMap<String, V>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean =
                size > MAX_CACHED_STREAMS
        }
    )

    data class FtpConfig(
        val host: String,
        val port: Int,
        val username: String,
        val password: String,
        val remotePath: String,
        val knownSize: Long = -1L
    )

    @Volatile
    private var appContext: Context? = null
    private val httpHeaders = boundedLruMap<Map<String, String>>()
    private val ftpConfigs = boundedLruMap<FtpConfig>()

    @Volatile
    var onLiveMetadata: ((streamUrl: String?, title: String, artist: String) -> Unit)? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun registerHttp(url: String, headers: Map<String, String>) {
        if (headers.isEmpty()) {
            httpHeaders.remove(url)
        } else {
            httpHeaders[url] = headers
        }
    }

    fun getHttpHeaders(url: String): Map<String, String> = httpHeaders[url] ?: emptyMap()

    fun registerFtp(url: String, config: FtpConfig) {
        ftpConfigs[url] = config
    }

    fun getFtpConfig(url: String): FtpConfig? = ftpConfigs[url]

    fun resolveHttpHeaders(url: String): Map<String, String> {
        val sources = loadSourcesSnapshot()
        return resolveHttpHeadersFromSources(url, sources)
    }

    fun resolveFtpConfig(url: String): FtpConfig? {
        val sources = loadSourcesSnapshot()
        return resolveFtpConfigFromSources(url, sources)
    }

    private fun loadSourcesSnapshot(): List<StreamSourceEntity> {
        val cached = StreamRepository.sources.value
        if (cached.isNotEmpty()) return cached
        val ctx = appContext ?: return emptyList()
        return try {
            runBlocking(Dispatchers.IO) {
                StreamRepository.refresh(ctx)
                StreamRepository.sources.value
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    internal fun resolveHttpHeadersFromSources(
        url: String,
        sources: List<StreamSourceEntity>
    ): Map<String, String> {
        val target = parseUriSafe(url) ?: return emptyMap()
        val targetPort = effectiveHttpPort(target)
        val targetPath = target.rawPath.orEmpty()

        val match = sources
            .filter {
                StreamSourceType.fromDb(it.type) == StreamSourceType.WEBDAV &&
                    (it.username.isNotBlank() || it.password.isNotBlank())
            }
            .mapNotNull { src ->
                val norm = if (src.url.contains("://")) src.url.trim() else "http://${src.url.trim()}"
                val srcUri = parseUriSafe(norm) ?: return@mapNotNull null
                if (!srcUri.scheme.equals(target.scheme, ignoreCase = true)) return@mapNotNull null
                if (!srcUri.host.equals(target.host, ignoreCase = true)) return@mapNotNull null
                if (effectiveHttpPort(srcUri) != targetPort) return@mapNotNull null
                val basePath = srcUri.rawPath.orEmpty().trimEnd('/')
                if (basePath.isNotEmpty() && !targetPath.startsWith(basePath)) return@mapNotNull null
                src to basePath.length
            }
            .maxByOrNull { it.second }
            ?.first ?: return emptyMap()

        return mapOf("Authorization" to Credentials.basic(match.username, match.password))
    }

    internal fun resolveFtpConfigFromSources(
        url: String,
        sources: List<StreamSourceEntity>
    ): FtpConfig? {
        val target = parseUriSafe(url) ?: return null
        if (!target.scheme.equals("ftp", ignoreCase = true)) return null
        val targetHost = target.host?.takeIf { it.isNotBlank() } ?: return null
        val targetPort = if (target.port > 0) target.port else 21

        val match = sources.firstOrNull { src ->
            if (StreamSourceType.fromDb(src.type) != StreamSourceType.FTP) return@firstOrNull false
            val (srcHost, parsedPort) = normalizeFtpHostAndPort(src.url)
            val srcPort = if (src.port > 0) src.port else (parsedPort ?: 21)
            srcHost.equals(targetHost, ignoreCase = true) && srcPort == targetPort
        } ?: return null

        return FtpConfig(
            host = targetHost,
            port = targetPort,
            username = match.username,
            password = match.password,
            remotePath = target.path.ifBlank { "/" }
        )
    }

    private fun parseUriSafe(raw: String): URI? = try {
        URI(raw)
    } catch (_: Exception) {
        null
    }

    private fun effectiveHttpPort(uri: URI): Int = when {
        uri.port > 0 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        else -> 80
    }
}
