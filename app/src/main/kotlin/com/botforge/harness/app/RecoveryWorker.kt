package com.botforge.harness.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

class RecoveryWorker(appContext: Context, workerParams: WorkerParameters) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val application = applicationContext as HarnessApplication
            application.harness.recover()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.retry()
        }
    }

    companion object {
        const val WORK_NAME: String = "harness-recovery-tail"
    }
}
