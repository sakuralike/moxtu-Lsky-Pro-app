package sbs.moxtu.app.upload

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import sbs.moxtu.app.MoxtuApplication

class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as MoxtuApplication).uploads.drain()
        return Result.success()
    }
}
