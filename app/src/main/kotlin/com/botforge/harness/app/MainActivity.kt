package com.botforge.harness.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var statusView: TextView

    private lateinit var providerTypeInput: EditText

    private lateinit var apiEndpointInput: EditText

    private lateinit var apiKeyInput: EditText

    private lateinit var modelNameInput: EditText

    private lateinit var settings: HarnessSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = HarnessSettings(this)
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

        val shellTierView = TextView(this)
        shellTierView.textSize = 14f
        shellTierView.setPadding(0, 0, 0, (12 * scale).toInt())
        shellTierView.text = shellTierLabel()
        shellTierView.text = describeShellTiers()

        val startButton = Button(this)
        startButton.text = START_LABEL
        startButton.setOnClickListener { startHarnessService() }

        val modelSettings = settings.loadModel()

        val providerTypeLabel = TextView(this)
        providerTypeLabel.text = LABEL_PROVIDER_TYPE
        providerTypeLabel.textSize = 14f

        providerTypeInput = EditText(this)
        providerTypeInput.setText(modelSettings.providerType)

        val apiEndpointLabel = TextView(this)
        apiEndpointLabel.text = LABEL_API_ENDPOINT
        apiEndpointLabel.textSize = 14f

        apiEndpointInput = EditText(this)
        apiEndpointInput.setText(modelSettings.apiEndpoint)

        val apiKeyLabel = TextView(this)
        apiKeyLabel.text = LABEL_API_KEY
        apiKeyLabel.textSize = 14f

        apiKeyInput = EditText(this)
        apiKeyInput.setText(modelSettings.apiKey)

        val modelNameLabel = TextView(this)
        modelNameLabel.text = LABEL_MODEL_NAME
        modelNameLabel.textSize = 14f

        modelNameInput = EditText(this)
        modelNameInput.setText(modelSettings.modelName)

        val saveButton = Button(this)
        saveButton.text = SAVE_LABEL
        saveButton.setOnClickListener { saveModelSettings() }

        val marketButton = Button(this)
        marketButton.text = MARKET_LABEL
        marketButton.setOnClickListener {
            startActivity(Intent(this, PluginMarketActivity::class.java))
        }

        val approvalButton = Button(this)
        approvalButton.text = APPROVAL_LABEL
        approvalButton.setOnClickListener {
            startActivity(Intent(this, ApprovalActivity::class.java))
        }

        layout.addView(titleView)
        layout.addView(statusView)
        layout.addView(shellTierView)
        layout.addView(startButton)
        layout.addView(providerTypeLabel)
        layout.addView(providerTypeInput)
        layout.addView(apiEndpointLabel)
        layout.addView(apiEndpointInput)
        layout.addView(apiKeyLabel)
        layout.addView(apiKeyInput)
        layout.addView(modelNameLabel)
        layout.addView(modelNameInput)
        layout.addView(saveButton)
        layout.addView(marketButton)
        layout.addView(approvalButton)
        setContentView(layout)
    }

    private fun describeShellTiers(): String {
        val host = application as? HarnessApplication
        val tiers = host?.let { it.harness.availableShellTiers } ?: emptySet()
        val names = tiers.map { tier -> tier.name }.sorted().joinToString(", ")
        return "${LABEL_SHELL_TIERS}${names}"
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

    private fun saveModelSettings() {
        val modelSettings = ModelSettings(
            providerType = providerTypeInput.text.toString().trim(),
            apiEndpoint = apiEndpointInput.text.toString().trim(),
            apiKey = apiKeyInput.text.toString().trim(),
            modelName = modelNameInput.text.toString().trim(),
        )
        settings.saveModel(modelSettings)
        statusView.text = STATUS_SAVED
    }

    private fun shellTierLabel(): String {
        val holder = (application as? HarnessApplication)?.harness
        val tiers = holder?.readyShellTiers()
        if (tiers.isNullOrEmpty()) return LABEL_SHELL_TIERS + LABEL_SHELL_TIERS_UNKNOWN
        return LABEL_SHELL_TIERS + tiers.map { tier -> tier.name }.sorted().joinToString(",")
    }

    private companion object {
        const val TITLE = "BotForge Harness"
        const val START_LABEL = "启动 Harness 前台服务"
        const val STATUS_IDLE = "Harness 未启动"
        const val STATUS_RUNNING = "Harness 前台服务已启动"
        const val STATUS_SAVED = "模型设置已保存"
        const val LABEL_PROVIDER_TYPE = "提供方类型"
        const val LABEL_API_ENDPOINT = "接口地址"
        const val LABEL_API_KEY = "API Key"
        const val LABEL_MODEL_NAME = "模型名称"
        const val SAVE_LABEL = "保存模型设置"
        const val MARKET_LABEL = "插件市场"
        const val APPROVAL_LABEL = "审批"
        const val LABEL_SHELL_TIERS = "可用 Shell 权限："
        const val LABEL_SHELL_TIERS_UNKNOWN = "未就绪"
        const val LABEL_SHELL_TIERS = "可用 Shell 权限层级："
    }
}
