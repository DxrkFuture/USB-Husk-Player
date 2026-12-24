package com.dxrkfuture.usbhuskplayer.services

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import com.dxrkfuture.usbhuskplayer.MainActivity
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AppUpdateManager
import com.dxrkfuture.usbhuskplayer.streaming.StreamHttpClients
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

class AppUpdateService : Service() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguageManager.localizedContext(newBase))
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    @Volatile
    private var activeCall: Call? = null

    @Volatile
    private var currentRelease: AppUpdateManager.UpdateReleaseInfo? = null

    companion object {
        const val ACTION_DOWNLOAD = "com.dxrkfuture.usbhuskplayer.ACTION_DOWNLOAD_UPDATE"
        const val ACTION_CANCEL = "com.dxrkfuture.usbhuskplayer.ACTION_CANCEL_UPDATE"

        private const val EXTRA_TAG = "tag"
        private const val EXTRA_VERSION = "version"
        private const val EXTRA_IS_BETA = "is_beta"
        private const val EXTRA_NOTES = "notes"
        private const val EXTRA_HTML_URL = "html_url"
        private const val EXTRA_ASSET_NAME = "asset_name"
        private const val EXTRA_DOWNLOAD_URL = "download_url"
        private const val EXTRA_EXPECTED_SIZE = "expected_size"

        const val NOTIFICATION_CHANNEL_ID = "app_update_channel"
        const val NOTIFICATION_ID = 42

        fun startDownload(
            context: Context,
            release: AppUpdateManager.UpdateReleaseInfo,
            asset: AppUpdateManager.ReleaseAsset
        ) {
            val intent = Intent(context, AppUpdateService::class.java).apply {
                action = ACTION_DOWNLOAD
                putExtra(EXTRA_TAG, release.tagName)
                putExtra(EXTRA_VERSION, release.versionName)
                putExtra(EXTRA_IS_BETA, release.isBeta)
                putExtra(EXTRA_NOTES, release.notes)
                putExtra(EXTRA_HTML_URL, release.htmlUrl)
                putExtra(EXTRA_ASSET_NAME, asset.name)
                putExtra(EXTRA_DOWNLOAD_URL, asset.downloadUrl)
                putExtra(EXTRA_EXPECTED_SIZE, asset.size)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancelDownload(context: Context) {
            val intent = Intent(context, AppUpdateService::class.java).apply {
                action = ACTION_CANCEL
            }
            context.startService(intent)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            activeCall?.cancel()
            downloadJob?.cancel()
            AppUpdateManager.onDownloadCancelled(currentRelease)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val url = intent?.getStringExtra(EXTRA_DOWNLOAD_URL).orEmpty()
        val rawName = intent?.getStringExtra(EXTRA_ASSET_NAME).orEmpty()
        if (!url.startsWith("https://", ignoreCase = true) || rawName.isBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val safeName = File(rawName).name.takeIf { it.endsWith(".apk", ignoreCase = true) }
            ?: "usb_husk_update.apk"
        val expectedSize = intent?.getLongExtra(EXTRA_EXPECTED_SIZE, 0L) ?: 0L
        val asset = AppUpdateManager.ReleaseAsset(safeName, url, expectedSize)
        val release = AppUpdateManager.UpdateReleaseInfo(
            tagName = intent?.getStringExtra(EXTRA_TAG).orEmpty(),
            versionName = intent?.getStringExtra(EXTRA_VERSION).orEmpty().ifBlank { "update" },
            isBeta = intent?.getBooleanExtra(EXTRA_IS_BETA, false) ?: false,
            notes = intent?.getStringExtra(EXTRA_NOTES).orEmpty(),
            htmlUrl = intent?.getStringExtra(EXTRA_HTML_URL).orEmpty(),
            asset = asset
        )
        currentRelease = release

        createNotificationChannel()
        val initialNotif = buildProgressNotification(
            versionLabel = release.versionName,
            downloadedBytes = 0L,
            totalBytes = expectedSize
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotif)
        }

        downloadJob?.cancel()
        activeCall?.cancel()
        AppUpdateManager.onDownloadStarted(release, expectedSize)

        downloadJob = serviceScope.launch {
            val updatesDir = AppUpdateManager.getUpdatesCacheDir(applicationContext)
            updatesDir.listFiles()?.forEach { old ->
                if (old.isFile && (old.name.endsWith(".part") || old.name != safeName)) {
                    old.delete()
                }
            }
            val partFile = File(updatesDir, "$safeName.part")
            val targetFile = File(updatesDir, safeName)

            try {
                val request = Request.Builder().url(url).build()
                val call = StreamHttpClients.streamClient.newCall(request)
                activeCall = call

                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("HTTP ${response.code}")
                    }
                    val body = response.body ?: throw IllegalStateException("Empty response")
                    val contentLength = body.contentLength().takeIf { it > 0L } ?: expectedSize

                    var downloaded = 0L
                    var lastNotifMs = 0L
                    val buf = ByteArray(16 * 1024)

                    body.byteStream().use { input ->
                        BufferedOutputStream(FileOutputStream(partFile)).use { output ->
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                if (read == 0) continue
                                output.write(buf, 0, read)
                                downloaded += read

                                val now = SystemClock.elapsedRealtime()
                                if (now - lastNotifMs >= 250L) {
                                    lastNotifMs = now
                                    AppUpdateManager.onDownloadProgress(release, downloaded, contentLength)
                                    notifySafe(
                                        buildProgressNotification(
                                            versionLabel = release.versionName,
                                            downloadedBytes = downloaded,
                                            totalBytes = contentLength
                                        )
                                    )
                                }
                            }
                            output.flush()
                        }
                    }

                    if (downloaded <= 0L || (expectedSize > 0L && downloaded != expectedSize)) {
                        throw IllegalStateException("Incomplete APK download ($downloaded / $expectedSize bytes)")
                    }
                    if (targetFile.exists()) targetFile.delete()
                    if (!partFile.renameTo(targetFile)) {
                        partFile.copyTo(targetFile, overwrite = true)
                        partFile.delete()
                    }

                    AppUpdateManager.onDownloadCompleted(release, targetFile)
                    stopForeground(STOP_FOREGROUND_DETACH)
                    notifySafe(buildReadyNotification(release.versionName, targetFile))
                }
            } catch (_: CancellationException) {
                partFile.delete()
                AppUpdateManager.onDownloadCancelled(release)
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (e: Exception) {
                partFile.delete()
                if (activeCall?.isCanceled() == true) {
                    AppUpdateManager.onDownloadCancelled(release)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    val msg = StreamHttpClients.formatNetworkError(applicationContext, e)
                    AppUpdateManager.onDownloadFailed(msg)
                    stopForeground(STOP_FOREGROUND_DETACH)
                    notifySafe(buildErrorNotification(release.versionName, msg))
                }
            } finally {
                activeCall = null
                stopSelf(startId)
            }
        }

        return START_NOT_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val locCtx = AppLanguageManager.localizedContext(this)
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                locCtx.getString(R.string.service_update_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = locCtx.getString(R.string.service_update_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildProgressNotification(
        versionLabel: String,
        downloadedBytes: Long,
        totalBytes: Long
    ): Notification {
        val locCtx = AppLanguageManager.localizedContext(this)
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AppUpdateService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val percent = if (totalBytes > 0L) {
            ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
        } else {
            -1
        }
        val sizeText = if (totalBytes > 0L) {
            String.format(
                Locale.US,
                "%.1f / %.1f MB (%d%%)",
                downloadedBytes / (1024f * 1024f),
                totalBytes / (1024f * 1024f),
                percent
            )
        } else {
            String.format(Locale.US, "%.1f MB", downloadedBytes / (1024f * 1024f))
        }

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(locCtx.getString(R.string.service_update_downloading_title, versionLabel))
            .setContentText(sizeText)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openAppIntent)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .addAction(0, locCtx.getString(R.string.common_cancel), cancelIntent)
            .build()
    }

    private fun buildReadyNotification(versionLabel: String, apkFile: File): Notification {
        val locCtx = AppLanguageManager.localizedContext(this)
        val installUri = try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", apkFile)
        } catch (_: Exception) {
            Uri.fromFile(apkFile)
        }
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(installUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pendingInstall = PendingIntent.getActivity(
            this,
            2,
            installIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(locCtx.getString(R.string.service_update_ready_title, versionLabel))
            .setContentText(locCtx.getString(R.string.service_update_ready_subtitle))
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(false)
            .setAutoCancel(true)
            .setContentIntent(pendingInstall)
            .build()
    }

    private fun buildErrorNotification(versionLabel: String, reason: String): Notification {
        val locCtx = AppLanguageManager.localizedContext(this)
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(locCtx.getString(R.string.service_update_error_title, versionLabel))
            .setContentText(reason)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(false)
            .setAutoCancel(true)
            .build()
    }

    private fun notifySafe(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        super.onDestroy()
        activeCall?.cancel()
        downloadJob?.cancel()
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
