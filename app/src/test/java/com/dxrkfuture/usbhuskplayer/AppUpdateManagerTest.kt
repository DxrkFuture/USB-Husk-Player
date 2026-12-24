package com.dxrkfuture.usbhuskplayer

import com.dxrkfuture.usbhuskplayer.Utils.AppUpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManagerTest {

    @Test
    fun parseAndCompareVersions_handlesReleaseBetaAndTags() {
        val v122 = AppUpdateManager.parseSemanticVersion("release-v1.2.2")!!
        val v123Beta = AppUpdateManager.parseSemanticVersion("beta-v1.2.3-beta")!!
        val v123 = AppUpdateManager.parseSemanticVersion("1.2.3")!!

        assertTrue(v123 > v123Beta)
        assertTrue(v123Beta > v122)
        assertEquals("1.2.2", v122.raw)
        assertEquals("1.2.3-beta", v123Beta.raw)
        assertTrue(v123Beta.isBeta)
    }

    @Test
    fun parseChangelog_skipsUnreleasedAndClassifiesVersions() {
        val md = """
            # Changelog
            ## [Unreleased]
            - draft note

            ## [1.2.3] - 2026-12-24
            ### Новое
            - **ReplayGain**: добавлен модуль

            ## [1.2.2] - 2026-12-24
            - Исправления
        """.trimIndent()

        val entries = AppUpdateManager.parseChangelog(md)
        assertEquals(2, entries.size)
        assertEquals("1.2.3", entries[0].version)
        assertEquals("2026-12-24", entries[0].date)
        assertEquals("1.2.2", entries[1].version)

        assertEquals(
            AppUpdateManager.ChangelogEntryRelation.NEWER,
            AppUpdateManager.classifyEntry("1.2.3", "1.2.2")
        )
        assertEquals(
            AppUpdateManager.ChangelogEntryRelation.CURRENT,
            AppUpdateManager.classifyEntry("1.2.2", "1.2.2")
        )
        assertEquals(
            "1.2.2",
            AppUpdateManager.findCurrentEntry(entries, "1.2.2-beta")?.version
        )
    }

    @Test
    fun pickBestApkAsset_prefersDeviceAbiOverUniversal() {
        val assets = listOf(
            AppUpdateManager.ReleaseAsset("usb_husk_audioplayer-universal-1.2.3.apk", "https://example.com/u.apk", 14_000_000),
            AppUpdateManager.ReleaseAsset("usb_husk_audioplayer-armeabi-v7a-1.2.3.apk", "https://example.com/v7.apk", 5_200_000),
            AppUpdateManager.ReleaseAsset("usb_husk_audioplayer-arm64-v8a-1.2.3.apk", "https://example.com/arm64.apk", 5_500_000)
        )

        val arm64 = AppUpdateManager.pickBestApkAsset(assets, listOf("arm64-v8a", "armeabi-v7a"))
        assertNotNull(arm64)
        assertEquals("usb_husk_audioplayer-arm64-v8a-1.2.3.apk", arm64?.name)

        val fallbackUniversal = AppUpdateManager.pickBestApkAsset(assets, listOf("mips64"))
        assertEquals("usb_husk_audioplayer-universal-1.2.3.apk", fallbackUniversal?.name)
    }

    @Test
    fun selectLatestCompatibleRelease_respectsChannel() {
        val releases = listOf(
            AppUpdateManager.GitHubReleaseDto(tagName = "beta-v1.2.4-beta", prerelease = true),
            AppUpdateManager.GitHubReleaseDto(tagName = "release-v1.2.3", prerelease = false),
            AppUpdateManager.GitHubReleaseDto(tagName = "release-v1.2.2", prerelease = false)
        )

        val releaseOnly = AppUpdateManager.selectLatestCompatibleRelease(releases, includeBeta = false)
        assertEquals("release-v1.2.3", releaseOnly?.first?.tagName)

        val withBeta = AppUpdateManager.selectLatestCompatibleRelease(releases, includeBeta = true)
        assertEquals("beta-v1.2.4-beta", withBeta?.first?.tagName)
    }

    @Test
    fun parseReleasesJson_parsesGitHubApiPayloadWithoutReflection() {
        val json = """
            [
              {
                "tag_name": "release-v1.2.2",
                "name": "USB Husk Player v1.2.2",
                "prerelease": false,
                "draft": false,
                "body": "Release notes",
                "html_url": "https://github.com/DxrkFuture/USB-Husk-Player/releases/tag/release-v1.2.2",
                "published_at": "2026-12-24T00:00:00Z",
                "assets": [
                  {
                    "name": "usb_husk_audioplayer-arm64-v8a-1.2.2.apk",
                    "browser_download_url": "https://github.com/.../arm64.apk",
                    "size": 5767168
                  }
                ]
              }
            ]
        """.trimIndent()

        val parsed = AppUpdateManager.parseReleasesJson(json)
        assertEquals(1, parsed.size)
        assertEquals("release-v1.2.2", parsed[0].tagName)
        assertEquals(1, parsed[0].assets.size)
        assertEquals(5767168L, parsed[0].assets[0].size)
        assertEquals("https://github.com/.../arm64.apk", parsed[0].assets[0].downloadUrl)
    }
}
