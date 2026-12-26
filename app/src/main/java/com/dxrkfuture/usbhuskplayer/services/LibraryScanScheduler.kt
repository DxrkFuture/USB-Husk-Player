package com.dxrkfuture.usbhuskplayer.services

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.logDebug
import com.dxrkfuture.usbhuskplayer.Utils.logError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object LibraryScanScheduler {
    const val JOB_ID = 1042
    val SCAN_INTERVAL_MS = TimeUnit.HOURS.toMillis(1)

    private val launchScanStarted = AtomicBoolean(false)
    private val launchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun hasStoragePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun scheduleHourlyScan(context: Context) {
        val appCtx = context.applicationContext
        val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val alreadyScheduled = scheduler.allPendingJobs.any { it.id == JOB_ID }
        if (alreadyScheduled) return

        val component = ComponentName(appCtx, LibraryScanJobService::class.java)
        val info = JobInfo.Builder(JOB_ID, component)
            .setPeriodic(SCAN_INTERVAL_MS)
            .build()
        val result = scheduler.schedule(info)
        logDebug("Scheduled hourly library scan job: result=$result")
    }

    fun triggerLaunchScanIfNeeded(context: Context) {
        val appCtx = context.applicationContext
        scheduleHourlyScan(appCtx)

        if (!hasStoragePermission(appCtx)) {
            return
        }
        if (!launchScanStarted.compareAndSet(false, true)) {
            return
        }

        launchScope.launch {
            try {
                GlobalUtils.syncSavedLibraries(appCtx)
            } catch (_: CancellationException) {
                // ignore
            } catch (e: Exception) {
                logError("Launch library scan failed", e)
            }
        }
    }
}
