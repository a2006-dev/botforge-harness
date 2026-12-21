package com.botforge.harness.app

import com.botforge.harness.android.service.HarnessForegroundService

class HarnessService : HarnessForegroundService() {

    override fun onServiceStarted() {
        val harness = (application as HarnessApplication).harness
        harness.recover()
        harness.startEventStream()
    }

    override fun onServiceStopped() {
    }
}
