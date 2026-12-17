package com.botforge.harness.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var statusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scale = resources.displayMetrics.density
        val layout = LinearLayout(this)
        layout.orientation = LinearLayout.VERTICAL
        layout.gravity = Gravity.START
        layout.setPadding((24 * scale).toInt(), (32 * scale).toInt(), (24 * scale).toInt(), (24 * scale).toInt())

        val titleView = TextView(this)
        titleView.text = TITLE
        titleView.textSize = 20f

        statusView = TextView(this)
        statusView.text = STATUS_IDLE
        statusView.textSize = 14f
        statusView.setPadding(0, (12 * scale).toInt(), 0, (12 * scale).toInt())

        val startButton = Button(this)
        startButton.text = START_LABEL
        startButton.setOnClickListener { startHarnessService() }

        layout.addView(titleView)
        layout.addView(statusView)
        layout.addView(startButton)
        setContentView(layout)
    }

    private fun startHarnessService() {
        try {
            val intent = Intent(this, HarnessService::class.java)
            startForegroundService(intent)
            statusView.text = STATUS_RUNNING
        } catch (error: RuntimeException) {
            statusView.text = "启动失败：${error.message}"
        }
    }

    private companion object {
        const val TITLE = "BotForge Harness"
        const val START_LABEL = "启动 Harness 前台服务"
        const val STATUS_IDLE = "Harness 未启动"
        const val STATUS_RUNNING = "Harness 前台服务已启动"
    }
}
