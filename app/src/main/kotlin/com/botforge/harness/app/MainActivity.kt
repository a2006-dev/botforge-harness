package com.botforge.harness.app

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.botforge.harness.core.ChatType
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.PlatformRole
import com.botforge.harness.core.PrivilegeTier
import com.botforge.harness.core.RunRequest
import com.botforge.harness.core.RunResult
import com.botforge.harness.core.SessionKey
import com.botforge.harness.core.UserIdentity
import kotlinx.coroutines.runBlocking
import rikka.shizuku.Shizuku
import java.util.UUID

class MainActivity : Activity() {

    private lateinit var statusView: TextView

    private lateinit var providerTypeInput: EditText

    private lateinit var apiEndpointInput: EditText

    private lateinit var apiKeyInput: EditText

    private lateinit var modelNameInput: EditText

    private lateinit var messageInput: EditText

    private lateinit var sendButton: Button

    private lateinit var replyView: TextView

    private lateinit var settings: HarnessSettings

    private val shizukuPermissionListener: Shizuku.OnRequestPermissionResultListener =
        object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode != SHIZUKU_REQUEST_CODE) return
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                val message = if (granted) SHIZUKU_GRANTED else SHIZUKU_DENIED
                runOnUiThread { statusView.text = message }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = HarnessSettings(this)
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermissionListener) }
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
        shellTierView.text = LABEL_SHELL_TIERS
        loadShellTiers(shellTierView)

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

        val shizukuPermissionButton = Button(this)
        shizukuPermissionButton.text = SHIZUKU_PERMISSION_LABEL
        shizukuPermissionButton.setOnClickListener { requestShizukuPermission() }

        val messageLabel = TextView(this)
        messageLabel.text = LABEL_MESSAGE
        messageLabel.textSize = 14f

        messageInput = EditText(this)
        messageInput.setHint(HINT_MESSAGE)

        sendButton = Button(this)
        sendButton.text = SEND_LABEL
        sendButton.setOnClickListener { sendMessage() }

        replyView = TextView(this)
        replyView.text = REPLY_IDLE
        replyView.textSize = 14f
        replyView.setPadding(0, (12 * scale).toInt(), 0, 0)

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
        layout.addView(shizukuPermissionButton)
        layout.addView(messageLabel)
        layout.addView(messageInput)
        layout.addView(sendButton)
        layout.addView(replyView)
        setContentView(layout)
    }

    private fun loadShellTiers(target: TextView) {
        val host = application
        val worker = Thread {
            val holder = (host as? HarnessApplication)?.harness
            val tiers: Set<PrivilegeTier> = holder?.availableShellTiers ?: emptySet()
            val names = tiers.map { tier -> tier.name }.sorted().joinToString(", ")
            runOnUiThread { target.text = "${LABEL_SHELL_TIERS}${names}" }
        }
        worker.isDaemon = true
        worker.start()
    }

    private fun requestShizukuPermission() {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) {
            statusView.text = SHIZUKU_UNAVAILABLE
            return
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (granted) {
            statusView.text = SHIZUKU_GRANTED
            return
        }
        runCatching { Shizuku.requestPermission(SHIZUKU_REQUEST_CODE) }.onFailure { error ->
            statusView.text = "${SHIZUKU_REQUEST_FAILED}${describe(error)}"
        }
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener) }
        super.onDestroy()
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

    private fun sendMessage() {
        val text = messageInput.text.toString().trim()
        if (text.isEmpty()) {
            replyView.text = REPLY_EMPTY
            return
        }
        sendButton.isEnabled = false
        replyView.text = REPLY_PENDING
        val app = application
        val worker = Thread {
            val outcome: String = try {
                val holder = (app as? HarnessApplication)?.harness
                if (holder == null) {
                    REPLY_NO_HARNESS
                } else {
                    val session = SessionKey(
                        platform = SESSION_PLATFORM,
                        botAccountId = SESSION_BOT_ACCOUNT_ID,
                        chatType = ChatType.PRIVATE,
                        chatId = SESSION_CHAT_ID,
                    )
                    val message = InboundMessage(
                        session = session,
                        messageId = UUID.randomUUID().toString(),
                        text = text,
                        sender = UserIdentity(
                            userId = SESSION_USER_ID,
                            displayName = SESSION_USER_NAME,
                            roles = setOf(PlatformRole.OWNER),
                            isOwner = true,
                        ),
                    )
                    val request = RunRequest(session = session, input = message)
                    val handle = holder.runtime.run(request)
                    when (val result = runBlocking { handle.await() }) {
                        is RunResult.Completed -> result.finalText
                        is RunResult.Cancelled -> "${REPLY_CANCELLED}${result.reason}"
                        is RunResult.Failed -> "${REPLY_FAILED}${describe(result.error)}"
                        is RunResult.RequiresApproval -> "${REPLY_APPROVAL}${result.approval.prompt}"
                    }
                }
            } catch (error: RuntimeException) {
                "${REPLY_ERROR}${describe(error)}"
            }
            runOnUiThread {
                replyView.text = outcome
                sendButton.isEnabled = true
            }
        }
        worker.isDaemon = true
        worker.start()
    }

    private fun describe(error: Throwable): String =
        error.message ?: error.javaClass.simpleName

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
        const val LABEL_MESSAGE = "消息内容"
        const val HINT_MESSAGE = "输入要发送给 Agent 的消息"
        const val SEND_LABEL = "发送消息"
        const val REPLY_IDLE = "尚未发送消息"
        const val REPLY_EMPTY = "消息内容不能为空"
        const val REPLY_PENDING = "正在等待 Agent 回复"
        const val REPLY_NO_HARNESS = "Harness 尚未初始化，无法发送消息"
        const val REPLY_CANCELLED = "运行已取消："
        const val REPLY_FAILED = "运行失败："
        const val REPLY_APPROVAL = "运行等待审批："
        const val REPLY_ERROR = "发送消息失败："
        const val SESSION_PLATFORM = "local"
        const val SESSION_BOT_ACCOUNT_ID = "local-bot"
        const val SESSION_CHAT_ID = "local-chat"
        const val SESSION_USER_ID = "local-user"
        const val SESSION_USER_NAME = "本地用户"
        const val LABEL_SHELL_TIERS = "可用 Shell 权限层级："
        const val SHIZUKU_PERMISSION_LABEL = "请求 Shizuku 权限"
        const val SHIZUKU_REQUEST_CODE = 4242
        const val SHIZUKU_UNAVAILABLE = "未安装或未启动 Shizuku"
        const val SHIZUKU_GRANTED = "已获得 Shizuku 权限"
        const val SHIZUKU_DENIED = "Shizuku 权限未授予"
        const val SHIZUKU_REQUEST_FAILED = "请求 Shizuku 权限失败："
    }
}
