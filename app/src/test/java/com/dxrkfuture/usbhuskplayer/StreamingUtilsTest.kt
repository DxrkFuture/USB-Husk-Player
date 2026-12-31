package com.dxrkfuture.usbhuskplayer

import com.dxrkfuture.usbhuskplayer.Utils.StreamSourceEntity
import com.dxrkfuture.usbhuskplayer.streaming.OpenSubsonicClient
import com.dxrkfuture.usbhuskplayer.streaming.RadioBrowserApi
import com.dxrkfuture.usbhuskplayer.streaming.RadioStationDto
import com.dxrkfuture.usbhuskplayer.streaming.NetworkStreamBridge
import com.dxrkfuture.usbhuskplayer.streaming.StreamPlaybackRegistry
import com.dxrkfuture.usbhuskplayer.streaming.StreamSourceType
import com.dxrkfuture.usbhuskplayer.streaming.buildFtpStreamUrl
import okhttp3.Credentials
import com.dxrkfuture.usbhuskplayer.streaming.extractSafeHost
import com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl
import com.dxrkfuture.usbhuskplayer.streaming.normalizeFtpHostAndPort
import com.dxrkfuture.usbhuskplayer.streaming.redactUrlForLog
import com.dxrkfuture.usbhuskplayer.streaming.toSubtitle
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingUtilsTest {

    @Test
    fun networkUrlDetection() {
        assertTrue(isNetworkStreamUrl("https://stream.example.com/radio.flac"))
        assertTrue(isNetworkStreamUrl("HTTP://192.168.1.2:8080/live"))
        assertTrue(isNetworkStreamUrl("ftp://nas.local:21/music/track.flac"))
        assertFalse(isNetworkStreamUrl("/storage/emulated/0/Music/song.flac"))
        assertFalse(isNetworkStreamUrl(null))
    }

    @Test
    fun subtitleDoesNotLeakCredentials() {
        val src = StreamSourceEntity(
            type = StreamSourceType.OPENSUBSONIC.dbKey,
            name = "My Server",
            url = "https://user:secretpass@music.example.com:4533/subsonic",
            username = "secretuser",
            password = "secretpassword123"
        )
        val sub = src.toSubtitle()
        assertFalse(sub.contains("secretuser"))
        assertFalse(sub.contains("secretpassword123"))
        assertFalse(sub.contains("secretpass"))
        assertTrue(sub.contains("music.example.com:4533"))
        assertEquals("music.example.com:4533", extractSafeHost(src.url))
    }

    @Test
    fun radioStationPrefersUrlResolved() {
        val json = """
            [
              {
                "stationuuid": "uuid-1",
                "name": "HiRes Radio",
                "url": "https://example.com/playlist.pls",
                "url_resolved": "https://cdn.example.com/stream.flac",
                "favicon": "https://example.com/icon.png",
                "codec": "FLAC",
                "bitrate": 1411,
                "country": "Germany",
                "tags": "electronic,flac",
                "clickcount": 100,
                "lastcheckok": 1
              },
              {
                "stationuuid": "uuid-2",
                "name": "Broken Radio",
                "url": "https://example.com/broken.mp3",
                "url_resolved": "https://example.com/broken.mp3",
                "lastcheckok": 0
              }
            ]
        """.trimIndent()
        val parsed = RadioBrowserApi.parseStationsJson(json)
        assertEquals(1, parsed.size)
        val st: RadioStationDto = parsed.first()
        assertEquals("https://cdn.example.com/stream.flac", st.streamUrl)
        assertEquals("FLAC", st.codec)
        assertEquals(1411, st.bitrate)
    }

    @Test
    fun openSubsonicStreamUrlContainsRawFormatAndAuthToken() {
        val src = StreamSourceEntity(
            type = StreamSourceType.OPENSUBSONIC.dbKey,
            name = "Navidrome",
            url = "https://music.example.com",
            username = "alice",
            password = "mypassword"
        )
        val streamUrl = OpenSubsonicClient.buildStreamUrl(src, "track-42")
        assertTrue(streamUrl.startsWith("https://music.example.com/rest/stream?"))
        assertTrue(streamUrl.contains("id=track-42"))
        assertTrue(streamUrl.contains("format=raw"))
        assertTrue(streamUrl.contains("u=alice"))
        assertTrue(streamUrl.contains("c=HuskPlayer"))
        assertTrue(streamUrl.contains("f=json"))
        assertFalse(streamUrl.contains("mypassword"))
        val tokenMatch = Regex("""[?&]t=([0-9a-f]{32})(?:&|$)""").find(streamUrl)
        assertTrue("Expected 32-char MD5 hex token", tokenMatch != null)
    }

    @Test
    fun urlRedactionMasksQueryAndCredentials() {
        val subsonic = "https://music.example.com/rest/stream?id=42&u=alice&t=deadbeef&s=salt123"
        val redactedSub = redactUrlForLog(subsonic)
        assertEquals("https://music.example.com/rest/stream?<redacted>", redactedSub)
        assertFalse(redactedSub.contains("salt123"))
        assertFalse(redactedSub.contains("deadbeef"))

        val withUserInfo = "ftp://bob:hunter2@nas.local:21/Audio/Track.flac"
        val redactedFtp = redactUrlForLog(withUserInfo)
        assertEquals("ftp://***@nas.local:21/Audio/Track.flac", redactedFtp)
        assertFalse(redactedFtp.contains("hunter2"))

        assertEquals("/storage/emulated/0/Music/song.flac", redactUrlForLog("/storage/emulated/0/Music/song.flac"))
    }

    @Test
    fun ftpUriEncodingAndHostNormalization() {
        val url = buildFtpStreamUrl("nas.local", 2121, "/Music/01 Track (Hi-Res) #1.flac")
        val uri = URI(url)
        assertEquals("nas.local", uri.host)
        assertEquals(2121, uri.port)
        assertEquals("/Music/01 Track (Hi-Res) #1.flac", uri.path)

        assertEquals("nas.local" to 2121, normalizeFtpHostAndPort("ftp://user@nas.local:2121/music"))
        assertEquals("192.168.1.10" to null, normalizeFtpHostAndPort("192.168.1.10/folder"))
        assertEquals("::1" to 2121, normalizeFtpHostAndPort("[::1]:2121"))
    }

    @Test
    fun resolveHttpHeadersFromSources_matchesWebDavHostPortAndLongestBasePath() {
        val sources = listOf(
            StreamSourceEntity(
                type = "WEBDAV",
                name = "Root",
                url = "https://nas.local/webdav",
                username = "rootUser",
                password = "secret"
            ),
            StreamSourceEntity(
                type = "WEBDAV",
                name = "HiRes",
                url = "https://nas.local:443/webdav/hires",
                username = "hiresUser",
                password = "pw2"
            )
        )

        val headers = StreamPlaybackRegistry.resolveHttpHeadersFromSources(
            "https://nas.local/webdav/hires/album/track.flac",
            sources
        )
        assertEquals(mapOf("Authorization" to Credentials.basic("hiresUser", "pw2")), headers)

        val wrongHost = StreamPlaybackRegistry.resolveHttpHeadersFromSources(
            "https://other.local/webdav/hires/track.flac",
            sources
        )
        assertEquals(emptyMap<String, String>(), wrongHost)
    }

    @Test
    fun resolveFtpConfigFromSources_matchesHostPortAndExtractsRemotePath() {
        val sources = listOf(
            StreamSourceEntity(
                type = "FTP",
                name = "NAS",
                url = "nas.local",
                port = 2121,
                username = "music",
                password = "pw"
            )
        )

        val matched = StreamPlaybackRegistry.resolveFtpConfigFromSources(
            "ftp://nas.local:2121/flac/album/01.flac",
            sources
        )
        assertEquals(
            StreamPlaybackRegistry.FtpConfig(
                host = "nas.local",
                port = 2121,
                username = "music",
                password = "pw",
                remotePath = "/flac/album/01.flac"
            ),
            matched
        )

        val wrongPort = StreamPlaybackRegistry.resolveFtpConfigFromSources(
            "ftp://nas.local:21/flac/album/01.flac",
            sources
        )
        assertEquals(null, wrongPort)
    }

    @Test
    fun filterRedirectHeaders_keepsAuthOnSameOrigin_stripsCrossOrigin() {
        val headers = mapOf(
            "Authorization" to "Basic dXNlcjpwdw==",
            "Cookie" to "sid=123",
            "X-Custom" to "keep"
        )

        val sameOrigin = NetworkStreamBridge.filterRedirectHeaders(
            "https://radio.example.com/playlist.m3u",
            "https://radio.example.com:443/live.mp3",
            headers
        )
        assertEquals(headers, sameOrigin)

        val crossHost = NetworkStreamBridge.filterRedirectHeaders(
            "https://radio.example.com/playlist.m3u",
            "https://cdn.other.net/live.mp3",
            headers
        )
        assertEquals(mapOf("X-Custom" to "keep"), crossHost)
    }

    @Test
    fun registerHttp_boundsCacheSizeViaLru() {
        for (i in 0 until 140) {
            StreamPlaybackRegistry.registerHttp(
                "https://lru.test/$i.flac",
                mapOf("Authorization" to "Bearer $i")
            )
        }
        assertEquals(emptyMap<String, String>(), StreamPlaybackRegistry.getHttpHeaders("https://lru.test/0.flac"))
        assertEquals(
            mapOf("Authorization" to "Bearer 139"),
            StreamPlaybackRegistry.getHttpHeaders("https://lru.test/139.flac")
        )
    }

    @Test
    fun icyMetadataInputStream_stripsMetaBlocksAndEmitsTitles() {
        val metaText = "StreamTitle='Horus - Ореол';"
        val metaRaw = metaText.toByteArray(Charsets.UTF_8)
        val blocksCount = (metaRaw.size + 15) / 16
        val paddedMeta = metaRaw.copyOf(blocksCount * 16)

        val rawStreamBytes = byteArrayOf(1, 2, 3, 4) +
            byteArrayOf(blocksCount.toByte()) +
            paddedMeta +
            byteArrayOf(5, 6, 7, 8) +
            byteArrayOf(0) + // empty ICY block
            byteArrayOf(9, 10)

        val emitted = mutableListOf<String>()
        val icyStream = NetworkStreamBridge.IcyMetadataInputStream(
            input = java.io.ByteArrayInputStream(rawStreamBytes),
            metaInt = 4,
            onTitle = { emitted.add(it) }
        )

        val audioOut = icyStream.readBytes()
        assertEquals(listOf("Horus - Ореол"), emitted)
        assertEquals(listOf<Byte>(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), audioOut.toList())
    }
}
