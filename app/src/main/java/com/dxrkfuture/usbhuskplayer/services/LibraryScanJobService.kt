package com.dxrkfuture.usbhuskplayer.services

import android.app.job.JobParameters
import android.app.job.JobService
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.logDebug
import com.dxrkfuture.usbhuskplayer.Utils.logError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class LibraryScanJobService : JobService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val appCtx = applicationContext
        if (!LibraryScanScheduler.hasStoragePermission(appCtx)) {
            logDebug("LibraryScanJobService: skipped (no storage permission)")
            return false
        }

        val jobId = params.jobId
        activeJobs[jobId]?.cancel()
        val job = serviceScope.launch {
            var reschedule = false
            try {
                GlobalUtils.syncSavedLibraries(appCtx)
            } catch (e: CancellationException) {
                reschedule = true
            } catch (e: Exception) {
                logError("LibraryScanJobService: periodic library scan failed", e)
            } finally {
                activeJobs.remove(jobId)
                jobFinished(params, reschedule)
            }
        }
        activeJobs[jobId] = job
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        activeJobs.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
    }
}
