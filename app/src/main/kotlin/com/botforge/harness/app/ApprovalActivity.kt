package com.botforge.harness.app

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.botforge.harness.core.ApprovalRequest
import com.botforge.harness.core.ApprovalResult
import com.botforge.harness.tools.DefaultApprovalService

class ApprovalActivity : Activity() {

    private lateinit var statusView: TextView

    private lateinit var requestsContainer: LinearLayout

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

        val noteView = TextView(this)
        noteView.text = NOTE_DECISION_CHANNEL
        noteView.textSize = 12f
        noteView.setPadding(0, (8 * scale).toInt(), 0, 0)

        statusView = TextView(this)
        statusView.text = STATUS_IDLE
        statusView.textSize = 14f
        statusView.setPadding(0, (12 * scale).toInt(), 0, (12 * scale).toInt())

        val refreshButton = Button(this)
        refreshButton.text = REFRESH_LABEL
        refreshButton.setOnClickListener { refreshRequests() }

        requestsContainer = LinearLayout(this)
        requestsContainer.orientation = LinearLayout.VERTICAL

        val requestsScroller = ScrollView(this)
        requestsScroller.addView(requestsContainer)

        layout.addView(titleView)
        layout.addView(noteView)
        layout.addView(statusView)
        layout.addView(refreshButton)
        layout.addView(
            requestsScroller,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
        )
        setContentView(layout)
    }

    override fun onResume() {
        super.onResume()
        refreshRequests()
    }

    private fun service(): DefaultApprovalService? =
        (application as? HarnessApplication)?.harness?.assembled?.approvalService

    private fun refreshRequests() {
        statusView.text = STATUS_LOADING
        Thread {
            var pending: List<ApprovalRequest> = emptyList()
            var failure: String? = null
            try {
                val approvalService = service()
                if (approvalService == null) {
                    failure = STATUS_NO_HARNESS
                } else {
                    pending = approvalService.pendingRequests()
                }
            } catch (error: Exception) {
                failure = "$STATUS_LOAD_FAILED: ${describe(error)}"
            }
            runOnUiThread {
                renderRequests(pending)
                statusView.text = failure ?: if (pending.isEmpty()) {
                    STATUS_EMPTY
                } else {
                    "$STATUS_LOADED: ${pending.size}"
                }
            }
        }.start()
    }

    private fun renderRequests(requests: List<ApprovalRequest>) {
        requestsContainer.removeAllViews()
        val scale = resources.displayMetrics.density
        requests.forEach { request ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(0, (8 * scale).toInt(), 0, (8 * scale).toInt())

            val labelView = TextView(this)
            labelView.text = requestLabel(request)
            labelView.textSize = 14f

            val actions = LinearLayout(this)
            actions.orientation = LinearLayout.HORIZONTAL

            val approveButton = Button(this)
            approveButton.text = APPROVE_LABEL
            approveButton.setOnClickListener { decide(request, ApprovalResult.AllowedOnce) }

            val denyButton = Button(this)
            denyButton.text = DENY_LABEL
            denyButton.setOnClickListener { decide(request, ApprovalResult.Denied) }

            actions.addView(approveButton)
            actions.addView(denyButton)

            row.addView(labelView)
            row.addView(actions)
            requestsContainer.addView(row)
        }
    }

    private fun decide(request: ApprovalRequest, result: ApprovalResult) {
        val approvalService = service()
        if (approvalService == null) {
            statusView.text = STATUS_NO_HARNESS
            return
        }
        val applied = approvalService.complete(request.id, result)
        statusView.text = if (applied) STATUS_DECIDED else STATUS_ALREADY_GONE
        refreshRequests()
        if (applied && request.runId.isNotBlank()) {
            resumeRun(request.runId)
        }
    }

    private fun resumeRun(runId: String) {
        val host = application
        Thread {
            val resumed = (host as? HarnessApplication)?.harness?.resumeRun(runId) ?: false
            if (resumed) {
                runOnUiThread { statusView.text = STATUS_RESUMED }
            }
        }.start()
    }

    private fun requestLabel(request: ApprovalRequest): String {
        val session = request.session
        return "$LABEL_TOOL ${request.toolName}\n" +
            "$LABEL_PROMPT ${request.prompt}\n" +
            "$LABEL_SESSION ${session.platform}/${session.chatId}\n" +
            "$LABEL_APPROVAL ${request.id}"
    }

    private fun describe(error: Throwable): String =
        error.message ?: error.javaClass.simpleName

    private companion object {
        const val TITLE = "审批"
        const val NOTE_DECISION_CHANNEL = "审批决定会直接回传给正在等待的运行"
        const val REFRESH_LABEL = "刷新"
        const val APPROVE_LABEL = "允许一次"
        const val DENY_LABEL = "拒绝"
        const val STATUS_IDLE = "尚未刷新审批请求"
        const val STATUS_LOADING = "正在读取审批请求"
        const val STATUS_EMPTY = "当前没有等待审批的请求"
        const val STATUS_NO_HARNESS = "Harness 尚未初始化，暂无审批请求"
        const val STATUS_LOADED = "等待审批的请求数"
        const val STATUS_DECIDED = "审批已提交"
        const val STATUS_ALREADY_GONE = "该审批请求已失效"
        const val STATUS_RESUMED = "审批已提交，正在恢复该运行"
        const val STATUS_LOAD_FAILED = "读取审批请求失败"
        const val LABEL_TOOL = "工具"
        const val LABEL_PROMPT = "请求"
        const val LABEL_SESSION = "会话"
        const val LABEL_APPROVAL = "审批 ID"
    }
}
