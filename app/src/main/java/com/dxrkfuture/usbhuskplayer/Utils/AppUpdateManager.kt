package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.dxrkfuture.usbhuskplayer.BuildConfig
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.services.AppUpdateService
import com.dxrkfuture.usbhuskplayer.streaming.StreamHttpClients
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

object AppUpdateManager {
    private const val RELEASES_API_URL =
        "https://api.github.com/repos/DxrkFuture/USB-Husk-Player/releases?per_page=15"
    private const val RAW_CHANGELOG_URL =
        "https://raw.githubusercontent.com/DxrkFuture/USB-Husk-Player/master/CHANGELOG.md"
    private const val BUNDLED_CHANGELOG_ASSET = "CHANGELOG.md"

    data class SemanticVersion(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val isBeta: Boolean,
        val raw: String
    ) : Comparable<SemanticVersion> {
        override fun compareTo(other: SemanticVersion): Int {
            if (major != other.major) return major.compareTo(other.major)
            if (minor != other.minor) return minor.compareTo(other.minor)
            if (patch != other.patch) return patch.compareTo(other.patch)
            if (isBeta != other.isBeta) return if (isBeta) -1 else 1
            return 0
        }

        override fun equals(other: Any?): Boolean =
            other is SemanticVersion && compareTo(other) == 0

        override fun hashCode(): Int {
            var res = major
            res = 31 * res + minor
            res = 31 * res + patch
            res = 31 * res + isBeta.hashCode()
            return res
        }
    }

    data class ReleaseAsset(
        val name: String = "",
        val downloadUrl: String = "",
        val size: Long = 0L
    )

    data class GitHubReleaseDto(
        val tagName: String = "",
        val name: String = "",
        val prerelease: Boolean = false,
        val draft: Boolean = false,
        val body: String = "",
        val htmlUrl: String = "",
        val publishedAt: String = "",
        val assets: List<ReleaseAsset> = emptyList()
    )

    data class UpdateReleaseInfo(
        val tagName: String,
        val versionName: String,
        val isBeta: Boolean,
        val notes: String,
        val htmlUrl: String,
        val asset: ReleaseAsset?
    )

    sealed class UpdateStatus {
        data object Idle : UpdateStatus()
        data object Checking : UpdateStatus()
        data class UpToDate(val currentVersion: String, val latestTag: String?) : UpdateStatus()
        data class UpdateAvailable(val release: UpdateReleaseInfo) : UpdateStatus()
        data class Downloading(
            val release: UpdateReleaseInfo,
            val downloadedBytes: Long,
            val totalBytes: Long
        ) : UpdateStatus()
        data class ReadyToInstall(
            val release: UpdateReleaseInfo,
            val apkFile: File
        ) : UpdateStatus()
        data class Error(val message: String) : UpdateStatus()
    }

    enum class ChangelogEntryRelation { NEWER, CURRENT, OLDER }

    data class ChangelogEntry(
        val version: String,
        val date: String,
        val body: String,
        val isBeta: Boolean = version.contains("beta", ignoreCase = true)
    )

    data class ChangelogState(
        val entries: List<ChangelogEntry> = emptyList(),
        val isLoadingRemote: Boolean = false,
        val loadedFromRemote: Boolean = false
    )

    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val status: StateFlow<UpdateStatus> = _status.asStateFlow()

    private val _changelog = MutableStateFlow(ChangelogState())
    val changelog: StateFlow<ChangelogState> = _changelog.asStateFlow()

    fun getInstalledVersionName(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
            ?: BuildConfig.VERSION_NAME
    } catch (_: Exception) {
        BuildConfig.VERSION_NAME
    }

    fun getInstalledVersionCode(context: Context): Long = try {
        val pi = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode
        else @Suppress("DEPRECATION") pi.versionCode.toLong()
    } catch (_: Exception) {
        BuildConfig.VERSION_CODE.toLong()
    }

    internal fun normalizeTagToVersion(raw: String): String {
        var s = raw.trim()
        for (prefix in listOf("release-v", "release-", "beta-v", "beta-", "v")) {
            if (s.startsWith(prefix, ignoreCase = true)) {
                s = s.substring(prefix.length)
                break
            }
        }
        return s.trim()
    }

    internal fun parseSemanticVersion(raw: String): SemanticVersion? {
        val cleaned = normalizeTagToVersion(raw)
        val match = Regex("""^(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.-]+))?""").find(cleaned)
            ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].toIntOrNull() ?: return null
        val suffix = match.groupValues[4]
        val isBeta = suffix.contains("beta", ignoreCase = true) ||
            raw.trim().startsWith("beta-", ignoreCase = true)
        return SemanticVersion(major, minor, patch, isBeta, cleaned)
    }

    internal fun parseChangelog(markdown: String): List<ChangelogEntry> {
        val headerRegex = Regex("""^##\s+\[([^\]]+)\](?:\s*-\s*(.+))?$""")
        val collected = mutableListOf<Triple<String, String, MutableList<String>>>()
        var currentKey: String? = null
        var currentDate = ""
        var currentLines = mutableListOf<String>()

        for (line in markdown.lineSequence()) {
            val match = headerRegex.matchEntire(line.trim())
            if (match != null) {
                if (currentKey != null) {
                    collected.add(Triple(currentKey, currentDate, currentLines))
                }
                currentKey = match.groupValues[1].trim()
                currentDate = match.groupValues[2].trim()
                currentLines = mutableListOf()
            } else if (currentKey != null) {
                currentLines.add(line)
            }
        }
        if (currentKey != null) {
            collected.add(Triple(currentKey, currentDate, currentLines))
        }

        return collected.mapNotNull { (key, date, lines) ->
            if (key.equals("Unreleased", ignoreCase = true)) return@mapNotNull null
            val semVer = parseSemanticVersion(key) ?: return@mapNotNull null
            val body = lines.joinToString("\n").trim()
            if (body.isEmpty()) return@mapNotNull null
            ChangelogEntry(
                version = semVer.raw,
                date = date,
                body = body,
                isBeta = semVer.isBeta
            )
        }
    }

    internal fun classifyEntry(entryVersion: String, installedVersionName: String): ChangelogEntryRelation {
        val entryVer = parseSemanticVersion(entryVersion) ?: return ChangelogEntryRelation.OLDER
        val currentVer = parseSemanticVersion(installedVersionName) ?: return ChangelogEntryRelation.OLDER
        val cmp = entryVer.compareTo(currentVer)
        return when {
            cmp > 0 -> ChangelogEntryRelation.NEWER
            cmp == 0 -> ChangelogEntryRelation.CURRENT
            else -> ChangelogEntryRelation.OLDER
        }
    }

    internal fun findCurrentEntry(
        entries: List<ChangelogEntry>,
        installedVersionName: String
    ): ChangelogEntry? {
        val currentVer = parseSemanticVersion(installedVersionName)
        if (currentVer != null) {
            entries.firstOrNull { parseSemanticVersion(it.version) == currentVer }?.let { return it }
            // Если установлена beta-сборка (напр. 1.2.2-beta), а в changelog секция [1.2.2]
            if (currentVer.isBeta) {
                val releaseMatch = currentVer.copy(isBeta = false)
                entries.firstOrNull { parseSemanticVersion(it.version) == releaseMatch }?.let { return it }
            }
        }
        return entries.firstOrNull { it.version.equals(installedVersionName, ignoreCase = true) }
    }

    internal fun pickBestApkAsset(
        assets: List<ReleaseAsset>,
        supportedAbis: List<String>
    ): ReleaseAsset? {
        val apkAssets = assets.filter {
            it.name.endsWith(".apk", ignoreCase = true) &&
                !it.name.endsWith("-unsigned.apk", ignoreCase = true) &&
                it.downloadUrl.startsWith("https://", ignoreCase = true)
        }
        if (apkAssets.isEmpty()) return null

        for (abi in supportedAbis) {
            apkAssets.firstOrNull { it.name.contains("-$abi-", ignoreCase = true) }?.let { return it }
        }
        apkAssets.firstOrNull { it.name.contains("-universal-", ignoreCase = true) }?.let { return it }
        return apkAssets.first()
    }

    internal fun parseReleasesJson(releasesJson: String): List<GitHubReleaseDto> {
        if (releasesJson.isBlank()) return emptyList()
        val root = JsonParser.parseString(releasesJson)
        if (!root.isJsonArray) return emptyList()

        fun JsonObject.str(key: String): String {
            val el: JsonElement = get(key) ?: return ""
            return if (el.isJsonPrimitive) el.asString else ""
        }

        fun JsonObject.bool(key: String): Boolean {
            val el: JsonElement = get(key) ?: return false
            return el.isJsonPrimitive && el.asBoolean
        }

        fun JsonObject.longVal(key: String): Long {
            val el: JsonElement = get(key) ?: return 0L
            return if (el.isJsonPrimitive) el.asLong else 0L
        }

        return root.asJsonArray.mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            val obj = el.asJsonObject
            val assetsArr = obj.get("assets")?.takeIf { it.isJsonArray }?.asJsonArray
            val parsedAssets = assetsArr?.mapNotNull { aEl ->
                if (!aEl.isJsonObject) return@mapNotNull null
                val aObj = aEl.asJsonObject
                ReleaseAsset(
                    name = aObj.str("name"),
                    downloadUrl = aObj.str("browser_download_url"),
                    size = aObj.longVal("size")
                )
            } ?: emptyList()

            GitHubReleaseDto(
                tagName = obj.str("tag_name"),
                name = obj.str("name"),
                prerelease = obj.bool("prerelease"),
                draft = obj.bool("draft"),
                body = obj.str("body"),
                htmlUrl = obj.str("html_url"),
                publishedAt = obj.str("published_at"),
                assets = parsedAssets
            )
        }
    }

    internal fun selectLatestCompatibleRelease(
        releases: List<GitHubReleaseDto>,
        includeBeta: Boolean
    ): Pair<GitHubReleaseDto, SemanticVersion>? {
        return releases
            .asSequence()
            .filter { !it.draft }
            .filter { rel ->
                includeBeta || (!rel.prerelease && !rel.tagName.startsWith("beta-", ignoreCase = true))
            }
            .mapNotNull { rel ->
                val ver = parseSemanticVersion(rel.tagName) ?: parseSemanticVersion(rel.name)
                if (ver != null) rel to ver else null
            }
            .maxWithOrNull(compareBy { it.second })
    }

    suspend fun loadBundledChangelog(context: Context) {
        val bundled = withContext(Dispatchers.IO) { readBundledChangelogText(context) }
        val parsed = parseChangelog(bundled)
        if (parsed.isNotEmpty() && _changelog.value.entries.isEmpty()) {
            _changelog.value = _changelog.value.copy(entries = parsed)
        }
    }

    suspend fun refreshChangelog(context: Context) = withContext(Dispatchers.IO) {
        val bundledEntries = parseChangelog(readBundledChangelogText(context))
        if (_changelog.value.entries.isEmpty() && bundledEntries.isNotEmpty()) {
            _changelog.value = _changelog.value.copy(entries = bundledEntries)
        }
        _changelog.value = _changelog.value.copy(isLoadingRemote = true)
        try {
            val remoteMd = fetchText(RAW_CHANGELOG_URL)
            val remoteEntries = parseChangelog(remoteMd)
            val merged = mergeEntries(remoteEntries, bundledEntries)
            _changelog.value = ChangelogState(
                entries = merged.ifEmpty { bundledEntries },
                isLoadingRemote = false,
                loadedFromRemote = remoteEntries.isNotEmpty()
            )
        } catch (_: Exception) {
            _changelog.value = _changelog.value.copy(
                entries = _changelog.value.entries.ifEmpty { bundledEntries },
                isLoadingRemote = false
            )
        }
    }

    suspend fun checkForUpdates(context: Context) = withContext(Dispatchers.IO) {
        val currentStatus = _status.value
        if (currentStatus is UpdateStatus.Downloading) return@withContext

        _status.value = UpdateStatus.Checking
        val installedName = getInstalledVersionName(context)
        val installedVer = parseSemanticVersion(installedName)

        try {
            val (releasesJson, remoteChangelogMd) = coroutineScope {
                val relDeferred = async { fetchText(RELEASES_API_URL) }
                val chgDeferred = async {
                    try { fetchText(RAW_CHANGELOG_URL) } catch (_: Exception) { "" }
                }
                relDeferred.await() to chgDeferred.await()
            }

            val bundledEntries = parseChangelog(readBundledChangelogText(context))
            val remoteEntries = parseChangelog(remoteChangelogMd)

            val releases = parseReleasesJson(releasesJson)

            val fallbackFromReleases = releases
                .filter { !it.draft && it.body.isNotBlank() }
                .mapNotNull { rel ->
                    val v = parseSemanticVersion(rel.tagName) ?: return@mapNotNull null
                    ChangelogEntry(
                        version = v.raw,
                        date = rel.publishedAt.take(10),
                        body = rel.body.trim(),
                        isBeta = v.isBeta || rel.prerelease
                    )
                }

            val mergedEntries = mergeEntries(
                remoteEntries,
                mergeEntries(fallbackFromReleases, bundledEntries)
            )
            if (mergedEntries.isNotEmpty()) {
                _changelog.value = ChangelogState(
                    entries = mergedEntries,
                    isLoadingRemote = false,
                    loadedFromRemote = remoteEntries.isNotEmpty() || fallbackFromReleases.isNotEmpty()
                )
            }

            val best = selectLatestCompatibleRelease(releases, includeBeta = BuildConfig.IS_BETA)
            if (best == null) {
                _status.value = UpdateStatus.UpToDate(installedName, null)
                return@withContext
            }

            val (releaseDto, remoteVer) = best
            val isNewer = installedVer == null || remoteVer > installedVer
            if (!isNewer) {
                _status.value = UpdateStatus.UpToDate(installedName, releaseDto.tagName)
                return@withContext
            }

            val bestAsset = pickBestApkAsset(releaseDto.assets, Build.SUPPORTED_ABIS.toList())
            val releaseInfo = UpdateReleaseInfo(
                tagName = releaseDto.tagName,
                versionName = remoteVer.raw,
                isBeta = remoteVer.isBeta || releaseDto.prerelease,
                notes = releaseDto.body.trim(),
                htmlUrl = releaseDto.htmlUrl.ifBlank {
                    "https://github.com/DxrkFuture/USB-Husk-Player/releases/tag/${releaseDto.tagName}"
                },
                asset = bestAsset
            )

            // Если этот APK уже скачан и совпадает по размеру — сразу предлагаем установить
            val cachedApk = bestAsset?.let { findExistingDownloadedApk(context, it) }
            if (cachedApk != null) {
                _status.value = UpdateStatus.ReadyToInstall(releaseInfo, cachedApk)
            } else {
                _status.value = UpdateStatus.UpdateAvailable(releaseInfo)
            }
        } catch (e: Exception) {
            _status.value = UpdateStatus.Error(StreamHttpClients.formatNetworkError(context, e))
        }
    }

    fun startDownload(context: Context, release: UpdateReleaseInfo) {
        val asset = release.asset ?: return
        AppUpdateService.startDownload(context, release, asset)
    }

    fun cancelDownload(context: Context) {
        AppUpdateService.cancelDownload(context)
    }

    fun installDownloadedApk(context: Context, apkFile: File) {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            Toast.makeText(
                context,
                AppLanguageManager.getString(context, R.string.about_update_file_missing),
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            Toast.makeText(
                context,
                AppLanguageManager.getString(context, R.string.about_update_install_permission_hint),
                Toast.LENGTH_LONG
            ).show()
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(permIntent)
            } catch (_: Exception) {}
            return
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(installIntent)
        } catch (e: Exception) {
            Toast.makeText(
                context,
                e.message ?: AppLanguageManager.getString(context, R.string.about_open_link_error),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    internal fun onDownloadStarted(release: UpdateReleaseInfo, totalBytes: Long) {
        _status.value = UpdateStatus.Downloading(release, 0L, totalBytes)
    }

    internal fun onDownloadProgress(release: UpdateReleaseInfo, downloaded: Long, total: Long) {
        _status.value = UpdateStatus.Downloading(release, downloaded, total)
    }

    internal fun onDownloadCompleted(release: UpdateReleaseInfo, apkFile: File) {
        _status.value = UpdateStatus.ReadyToInstall(release, apkFile)
    }

    internal fun onDownloadCancelled(release: UpdateReleaseInfo?) {
        _status.value = if (release != null) {
            UpdateStatus.UpdateAvailable(release)
        } else {
            UpdateStatus.Idle
        }
    }

    internal fun onDownloadFailed(message: String) {
        _status.value = UpdateStatus.Error(message)
    }

    fun getUpdatesCacheDir(context: Context): File = File(context.cacheDir, "updates").apply { mkdirs() }

    private fun findExistingDownloadedApk(context: Context, asset: ReleaseAsset): File? {
        val safeName = File(asset.name).name
        if (safeName.isBlank()) return null
        val file = File(getUpdatesCacheDir(context), safeName)
        if (!file.exists() || file.length() <= 0L) return null
        if (asset.size > 0L && file.length() != asset.size) return null
        return file
    }

    private fun readBundledChangelogText(context: Context): String = try {
        context.assets.open(BUNDLED_CHANGELOG_ASSET).bufferedReader().use { it.readText() }
    } catch (_: Exception) {
        ""
    }

    private fun fetchText(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "HuskPlayer/${BuildConfig.VERSION_NAME}")
            .build()
        StreamHttpClients.apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            return resp.body?.string().orEmpty()
        }
    }

    private fun mergeEntries(
        primary: List<ChangelogEntry>,
        secondary: List<ChangelogEntry>
    ): List<ChangelogEntry> {
        val byVersion = LinkedHashMap<String, ChangelogEntry>()
        for (entry in primary) {
            byVersion.putIfAbsent(entry.version, entry)
        }
        for (entry in secondary) {
            byVersion.putIfAbsent(entry.version, entry)
        }
        return byVersion.values.sortedWith { a, b ->
            val va = parseSemanticVersion(a.version)
            val vb = parseSemanticVersion(b.version)
            when {
                va != null && vb != null -> vb.compareTo(va)
                va != null -> -1
                vb != null -> 1
                else -> b.version.compareTo(a.version)
            }
        }
    }
}
