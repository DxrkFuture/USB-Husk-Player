package com.dxrkfuture.usbhuskplayer.Services

import android.Manifest
import android.app.*
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.MainActivity
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import java.io.File

class MediaScannerService : Service() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguageManager.localizedContext(newBase))
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var isRunning = false
    private var currentFolderIndex = 0
    private var totalFolders = 0
    private var processedFiles = 0
    private var totalFiles = 0
    private var scanJob: Job? = null

    companion object {
        const val ACTION_SCAN_FOLDER = "com.dxrkfuture.alsaplayer.ACTION_SCAN_FOLDER"
        const val EXTRA_FOLDER_PATH = "folder_path"
        const val EXTRA_TOTAL_FILES = "total_files"

        const val NOTIFICATION_CHANNEL_ID = "media_scanner_channel"
        const val NOTIFICATION_ID = 1

        fun startScan(context: Context, folderPath: String, totalFiles: Int = 0) {
            val intent = Intent(context, MediaScannerService::class.java).apply {
                action = ACTION_SCAN_FOLDER
                putExtra(EXTRA_FOLDER_PATH, folderPath)
                putExtra(EXTRA_TOTAL_FILES, totalFiles)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopScan(context: Context) {
            val intent = Intent(context, MediaScannerService::class.java)
            context.stopService(intent)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val folderPath = intent?.getStringExtra(EXTRA_FOLDER_PATH)
        if (folderPath.isNullOrBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (isRunning) {
            scanJob?.cancel()
        }

        isRunning = true
        totalFiles = intent?.getIntExtra(EXTRA_TOTAL_FILES, 0) ?: 0

        // Создаем канал уведомлений (требуется для API 26+)
        createNotificationChannel()

        // Показываем уведомление
        val initialNotification = createNotification(
            AppLanguageManager.getString(this, R.string.service_scanner_preparing),
            0,
            totalFiles
        )

        // Запускаем сервис как foreground service с правильным типом
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        // Запускаем сканирование в фоне
        scanJob = serviceScope.launch(start = CoroutineStart.LAZY) {
            try {
                val folders = folderPath.split("|").filter { it.isNotBlank() }
                totalFolders = folders.size

                if (folders.isEmpty()) {
                    updateNotification(
                        AppLanguageManager.getString(
                            this@MediaScannerService,
                            R.string.service_scanner_no_folders
                        ),
                        100,
                        -1
                    )
                    delay(2000)
                    return@launch
                }

                // Если totalFiles не передан, подсчитываем файлы
                if (totalFiles <= 0) {
                    totalFiles = countTotalFiles(folders)
                }

                updateNotification(
                    AppLanguageManager.getString(
                        this@MediaScannerService,
                        R.string.service_scanner_starting
                    ),
                    0,
                    totalFiles
                )

                // Сканируем папки, обновляем БД/плеер и считаем ReplayGain (libebur128) без изменения файлов
                GlobalUtils.syncMusicFoldersWithReplayGain(
                    context = applicationContext,
                    musicFolders = folders,
                    onMetadataProgress = { current, total, folder ->
                        processedFiles = current
                        totalFiles = total
                        val idx = folders.indexOf(folder)
                        if (idx >= 0) currentFolderIndex = idx + 1
                        val progress = if (total > 0) {
                            (processedFiles * 100 / total).coerceIn(0, 100)
                        } else {
                            0
                        }
                        updateNotification(
                            AppLanguageManager.getString(
                                this@MediaScannerService,
                                R.string.service_scanner_folder_progress,
                                currentFolderIndex,
                                totalFolders,
                                File(folder).name
                            ),
                            progress,
                            total
                        )
                    },
                    onReplayGainProgress = { current, total ->
                        processedFiles = current
                        totalFiles = total
                        val progress = if (total > 0) {
                            (current * 100 / total).coerceIn(0, 100)
                        } else {
                            0
                        }
                        updateNotification(
                            AppLanguageManager.getString(
                                this@MediaScannerService,
                                R.string.service_scanner_replaygain_progress,
                                current,
                                total
                            ),
                            progress,
                            total
                        )
                    },
                    coroutineScope = serviceScope
                )

                // Завершение сканирования
                updateNotification(
                    AppLanguageManager.getString(
                        this@MediaScannerService,
                        R.string.service_scanner_completed
                    ),
                    100,
                    totalFiles
                )
                delay(3000) // Даем время увидеть завершение

            } catch (e: CancellationException) {
                // Сканирование было отменено
                updateNotification(
                    AppLanguageManager.getString(
                        this@MediaScannerService,
                        R.string.service_scanner_cancelled
                    ),
                    -1,
                    totalFiles
                )
                delay(2000)
            } catch (e: Exception) {
                updateNotification(
                    AppLanguageManager.getString(
                        this@MediaScannerService,
                        R.string.common_error_with_reason,
                        e.message.orEmpty()
                    ),
                    -1,
                    totalFiles
                )
                e.printStackTrace()
                delay(2000)
            } finally {
                if (scanJob === coroutineContext[Job]) {
                    isRunning = false
                    stopSelf()
                }
            }
        }.also { it.start() }

        return START_NOT_STICKY
    }

    private suspend fun countTotalFiles(folders: List<String>): Int = withContext(Dispatchers.IO) {
        var count = 0
        val supportedExtensions = setOf("mp3", "wav", "dsf", "flac", "ogg", "m4a", "aac")

        try {
            folders.forEach { folderPath ->
                val folder = File(folderPath)
                if (folder.exists() && folder.isDirectory) {
                    count += countFilesInDirectory(folder, supportedExtensions)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return@withContext count
    }

    private fun countFilesInDirectory(
        directory: File,
        supportedExtensions: Set<String>
    ): Int {
        var count = 0
        try {
            val files = directory.listFiles() ?: return 0

            for (file in files) {
                if (file.isDirectory) {
                    count += countFilesInDirectory(file, supportedExtensions)
                } else {
                    val extension = file.extension.lowercase()
                    if (extension in supportedExtensions) {
                        count++
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return count
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val locCtx = AppLanguageManager.localizedContext(this)
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                locCtx.getString(R.string.service_scanner_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = locCtx.getString(R.string.service_scanner_channel_desc)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(text: String, progress: Int, totalFiles: Int): Notification {
        val locCtx = AppLanguageManager.localizedContext(this)
        // Intent для возврата в приложение при нажатии на уведомление
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }

        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(locCtx.getString(R.string.service_scanner_channel_name))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_music_note)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(progress < 100 && progress >= 0)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntent)
            .setAutoCancel(progress == 100)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)

        // Добавляем информацию о прогрессе
        if (totalFiles > 0) {
            builder.setSubText(
                locCtx.getString(R.string.service_scanner_files_subtext, processedFiles, totalFiles)
            )
        }

        // Если есть прогресс, показываем его
        if (progress >= 0 && progress <= 100) {
            builder.setProgress(100, progress, false)
        } else if (progress < 0) {
            builder.setProgress(0, 0, true) // Неопределенный прогресс
        }

        return builder.build()
    }

    private fun updateNotification(text: String, progress: Int, totalFiles: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ActivityCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notification = createNotification(text, progress, totalFiles)
        NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        super.onDestroy()
        scanJob?.cancel()
        serviceScope.cancel()
        isRunning = false
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}