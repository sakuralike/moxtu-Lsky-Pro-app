package sbs.moxtu.app.upload

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import sbs.moxtu.app.MoxtuApplication

class UploadJobService : JobService() {
    private var running: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val coordinator = (application as MoxtuApplication).uploads
        if (Build.VERSION.SDK_INT >= 34) setNotification(params, UploadCoordinator.NOTIFICATION_ID,
            coordinator.notification(), JOB_END_NOTIFICATION_POLICY_REMOVE)
        val thisRun = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                coordinator.drain { text -> getSystemService(android.app.NotificationManager::class.java)
                    .notify(UploadCoordinator.NOTIFICATION_ID, coordinator.notification(text)) }
            } finally { jobFinished(params, false) }
        }
        running = thisRun
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean { running?.cancel(); running = null; return false }
}
