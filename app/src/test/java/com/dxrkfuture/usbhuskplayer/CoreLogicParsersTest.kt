package com.dxrkfuture.usbhuskplayer

import com.dxrkfuture.usbhuskplayer.Utils.AutoEqRepository
import com.dxrkfuture.usbhuskplayer.Utils.DspChainManager
import com.dxrkfuture.usbhuskplayer.Utils.DspNodeDto
import com.dxrkfuture.usbhuskplayer.Utils.DspNodeTypeId
import com.dxrkfuture.usbhuskplayer.Utils.BackupManager
import com.dxrkfuture.usbhuskplayer.Utils.shouldKeepTrackOnCleanup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class CoreLogicParsersTest {

    @Test
    fun parseParametricEq_parsesPreampAndActiveFilters() {
        val raw = """
            Preamp: -4.2 dB
            Filter 1: ON LSC Fc 105 Hz Gain 3.5 dB Q 0.70
            Filter 2: OFF PK Fc 500 Hz Gain -6.0 dB Q 2.00
            Filter 3: ON PK Fc 1000 Hz Gain -2.5 dB Q 1.41
            Filter 4: ON HSC Fc 8000 Hz Gain 2.0 dB Q 0.71
        """.trimIndent()

        val (preamp, bands) = AutoEqRepository.parseParametricEq(raw)
        assertEquals(-4.2f, preamp, 0.01f)
        assertEquals(3, bands.size)
        assertEquals(1, bands[0].type) // LSC
        assertEquals(105f, bands[0].frequency, 0.01f)
        assertEquals(0, bands[1].type) // PK
        assertEquals(1000f, bands[1].frequency, 0.01f)
        assertEquals(2, bands[2].type) // HSC

        val magAt1k = AutoEqRepository.computeCascadeMagnitudeDb(listOf(bands[1]), 1000f, 48000.0)
        assertEquals(-2.5f, magAt1k, 0.1f)
    }

    @Test
    fun dspChainNodesJson_roundTripAndInvalidInputFallback() {
        val normDefault = DspChainManager.createDefaultNode(DspNodeTypeId.LOUDNESS_NORM)
        assertEquals(DspNodeTypeId.LOUDNESS_NORM, normDefault.type)
        assertEquals(-14f, normDefault.p0, 0.01f)
        assertEquals(9f, normDefault.p1, 0.01f)
        assertEquals(0.5f, normDefault.p2, 0.01f)

        val rgDefault = DspChainManager.createDefaultNode(DspNodeTypeId.REPLAYGAIN)
        assertEquals(DspNodeTypeId.REPLAYGAIN, rgDefault.type)
        assertEquals(0f, rgDefault.p0, 0.01f)
        assertEquals(0f, rgDefault.p1, 0.01f)
        assertEquals(1f, rgDefault.p2, 0.01f)

        val original = listOf(
            DspNodeDto(id = 11L, type = DspNodeTypeId.PREAMP, enabled = true, p0 = -2.5f),
            DspNodeDto(id = 22L, type = DspNodeTypeId.PARAMETRIC_EQ, enabled = true, eqProfileId = 7L, label = "HD650"),
            normDefault,
            rgDefault
        )
        val encoded = DspChainManager.nodesToJson(original)
        val decoded = DspChainManager.jsonToNodes(encoded)
        assertEquals(original, decoded)
        assertEquals(emptyList<DspNodeDto>(), DspChainManager.jsonToNodes("{broken-json"))
    }

    @Test
    fun backupZipHelpers_rejectTraversalAndOversizedEntries() {
        assertTrue(BackupManager.isSafeZipEntryPath("covers/abc123.jpg"))
        assertFalse(BackupManager.isSafeZipEntryPath("../evil.json"))
        assertFalse(BackupManager.isSafeZipEntryPath("/etc/passwd"))
        assertFalse(BackupManager.isSafeZipEntryPath("covers/..\\evil"))

        val zipBytes = ByteArrayOutputStream().use { bos ->
            ZipOutputStream(bos).use { zos ->
                zos.putNextEntry(ZipEntry("data.bin"))
                zos.write(ByteArray(32) { 1 })
                zos.closeEntry()
            }
            bos.toByteArray()
        }
        val tmpFile = File.createTempFile("zip-bound-test", ".bin")
        try {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                zis.nextEntry
                var caught = false
                try {
                    BackupManager.copyZipEntryBounded(
                        zipIn = zis,
                        destFile = tmpFile,
                        buffer = ByteArray(16),
                        maxEntryBytes = 16L,
                        totalExtractedSoFar = 0L
                    )
                } catch (_: SecurityException) {
                    caught = true
                }
                assertTrue(caught)
            }
        } finally {
            tmpFile.delete()
        }
    }

    @Test
    fun shouldKeepTrackOnCleanup_preservesUnmountedFoldersAndPrunesDeleted() {
        val valid = setOf("/storage/emulated/0/Music/keep.flac")
        val unmounted = listOf("/storage/1234-ABCD/Music")

        assertTrue(shouldKeepTrackOnCleanup("/storage/emulated/0/Music/keep.flac", valid, unmounted))
        assertFalse(shouldKeepTrackOnCleanup("/storage/emulated/0/Music/deleted.flac", valid, unmounted))
        assertTrue(shouldKeepTrackOnCleanup("/storage/1234-ABCD/Music/Album/song.flac", valid, unmounted))
        assertFalse(shouldKeepTrackOnCleanup("/storage/old-removed/song.flac", valid, unmounted))
    }
}
