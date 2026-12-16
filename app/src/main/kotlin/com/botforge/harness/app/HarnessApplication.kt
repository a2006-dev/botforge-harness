package com.botforge.harness.app

import android.app.Application

class HarnessApplication : Application() {

    private var holder: HarnessHolder? = null

    val harness: HarnessHolder
        get() = holder ?: HarnessHolder(this).also { holder = it }

    override fun onCreate() {
        super.onCreate()
        val harnessHolder = HarnessHolder(this)
        holder = harnessHolder
        harnessHolder.recover()
    }
}
