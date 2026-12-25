package com.seanti.gphotosfreer

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Backs up new photos every few hours, on Wi-Fi. */
class BackupJob : JobService() {
    private val scope = MainScope()
    private val model get() = (application as PhotosApp).model

    override fun onStartJob(params: JobParameters): Boolean {
        val job = model.backUp(automatic = true) ?: return false
        WorkService.start(this) // lets big videos take longer than a job may
        scope.launch {
            job.join()
            (model.state.status as? Status.Problem)?.let { WorkService.warn(this@BackupJob, it.text) }
            model.lookForUpdate()?.join()
            model.state.update?.let { WorkService.tellUpdate(this@BackupJob, it) }
            jobFinished(params, false)
        }
        return true
    }

    /** Wi-Fi went away or time is up. Finished files are remembered; the rest wait for the next run. */
    override fun onStopJob(params: JobParameters): Boolean {
        if (params.stopReason() != TIME_IS_UP) model.stop()
        scope.cancel()
        return false
    }

    override fun onNetworkChanged(params: JobParameters) {}

    private fun JobParameters.stopReason() = if (android.os.Build.VERSION.SDK_INT >= 31) stopReason else 0

    companion object {
        private const val ID = 7
        private const val TIME_IS_UP = 3 // JobParameters.STOP_REASON_TIMEOUT

        fun schedule(context: Context, on: Boolean) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (!on) return jobs.cancel(ID)
            if (jobs.getPendingJob(ID) != null) return // scheduling again would restart a running backup
            jobs.schedule(JobInfo.Builder(ID, ComponentName(context, BackupJob::class.java))
                .setPeriodic(4 * 3_600_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresBatteryNotLow(true).setPersisted(true).build())
        }
    }
}
