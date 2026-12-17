package com.botforge.harness.app

import android.app.Application
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

class HarnessApplication : Application() {

    private var holder: HarnessHolder? = null

    val harness: HarnessHolder
        get() = holder ?: HarnessHolder(this).also { holder = it }

    override fun onCreate() {
        super.onCreate()
        val harnessHolder = HarnessHolder(this)
        holder = harnessHolder
        harnessHolder.recover()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            RecoveryWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RecoveryWorker>(15, TimeUnit.MINUTES).build(),
        )
    }
}
