package com.botforge.harness.app

import com.botforge.harness.android.service.HarnessForegroundService

class HarnessService : HarnessForegroundService() {

    override fun onServiceStarted() {
        (application as HarnessApplication).harness.recover()
    }

    override fun onServiceStopped() {
    }
}
