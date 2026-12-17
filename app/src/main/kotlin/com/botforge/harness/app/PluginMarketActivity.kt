package com.botforge.harness.app

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.botforge.harness.plugins.market.MarketEntry
import com.botforge.harness.plugins.market.MarketIndexClient
import com.botforge.harness.plugins.market.MarketInstallResult
import com.botforge.harness.plugins.market.MarketService
import com.botforge.harness.plugins.market.PluginInstaller
import kotlinx.coroutines.runBlocking

class PluginMarketActivity : Activity() {

    private lateinit var statusView: TextView

    private lateinit var marketUrlInput: EditText

    private lateinit var entriesContainer: LinearLayout

    private lateinit var settings: HarnessSettings

    private val entryResults = LinkedHashMap<String, TextView>()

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

        val urlLabel = TextView(this)
        urlLabel.text = LABEL_MARKET_URL
        urlLabel.textSize = 14f

        marketUrlInput = EditText(this)
        marketUrlInput.setText(settings.pluginMarketUrl())

        val refreshButton = Button(this)
        refreshButton.text = REFRESH_LABEL
        refreshButton.setOnClickListener { refreshMarket() }

        entriesContainer = LinearLayout(this)
        entriesContainer.orientation = LinearLayout.VERTICAL

        val entriesScroller = ScrollView(this)
        entriesScroller.addView(entriesContainer)

        layout.addView(titleView)
        layout.addView(statusView)
        layout.addView(urlLabel)
        layout.addView(marketUrlInput)
        layout.addView(refreshButton)
        layout.addView(
            entriesScroller,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
        )
        setContentView(layout)
    }

    private fun refreshMarket() {
        val url = marketUrlInput.text.toString().trim()
        settings.savePluginMarketUrl(url)
        if (url.isEmpty()) {
            statusView.text = STATUS_EMPTY_URL
            return
        }
        statusView.text = STATUS_REFRESHING
        val pluginsRoot = pluginsRoot()
        Thread {
            try {
                val installer = PluginInstaller(pluginsRoot)
                val service = MarketService(url, MarketIndexClient(MarketIndexClient.defaultFetcher()), installer)
                val fetched = service.refresh()
                runOnUiThread {
                    renderEntries(fetched)
                    statusView.text = if (fetched.isEmpty()) {
                        STATUS_EMPTY_INDEX
                    } else {
                        "$STATUS_REFRESHED: ${fetched.size}"
                    }
                }
            } catch (error: Exception) {
                val message = describe(error)
                runOnUiThread { statusView.text = "$STATUS_REFRESH_FAILED: $message" }
            }
        }.start()
    }

    private fun renderEntries(fetched: List<MarketEntry>) {
        entryResults.clear()
        entriesContainer.removeAllViews()
        val scale = resources.displayMetrics.density
        fetched.forEach { entry ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(0, (8 * scale).toInt(), 0, (8 * scale).toInt())

            val labelView = TextView(this)
            labelView.text = entryLabel(entry)
            labelView.textSize = 14f

            val installButton = Button(this)
            installButton.text = INSTALL_LABEL
            installButton.setOnClickListener { installEntry(entry) }

            val resultView = TextView(this)
            resultView.text = STATUS_ENTRY_IDLE
            resultView.textSize = 12f

            entryResults[entry.id] = resultView
            row.addView(labelView)
            row.addView(installButton)
            row.addView(resultView)
            entriesContainer.addView(row)
        }
    }

    private fun installEntry(entry: MarketEntry) {
        statusView.text = STATUS_INSTALLING
        setEntryResult(entry.id, STATUS_INSTALLING)
        val pluginsRoot = pluginsRoot()
        Thread {
            val text = try {
                when (val result = PluginInstaller(pluginsRoot).install(entry)) {
                    is MarketInstallResult.Installed -> {
                        val activation = activateInstalledPlugin()
                        "$RESULT_INSTALLED: ${result.id}  ${result.version}  ${result.path}\n$activation"
                    }
                    is MarketInstallResult.Failed -> "$RESULT_INSTALL_FAILED: ${result.id}  ${result.reason}"
                    is MarketInstallResult.Rejected -> "$RESULT_REJECTED: ${result.id}  ${result.reason}"
                }
            } catch (error: Exception) {
                "$STATUS_INSTALL_FAILED: ${describe(error)}"
            }
            runOnUiThread {
                setEntryResult(entry.id, text)
                statusView.text = text
            }
        }.start()
    }

    private fun activateInstalledPlugin(): String = try {
        val host = application as? HarnessApplication
        val manager = host?.let { it.harness.assembled.pluginManager }
        if (manager == null) {
            RESULT_NO_PLUGIN_MANAGER
        } else {
            runBlocking { manager.loadAll() }
            RESULT_PLUGIN_LOADED
        }
    } catch (error: Exception) {
        "$RESULT_PLUGIN_LOAD_FAILED: ${describe(error)}"
    }

    private fun setEntryResult(entryId: String, text: String) {
        entryResults[entryId]?.text = text
    }

    private fun entryLabel(entry: MarketEntry): String =
        "${entry.id}  ${entry.name}  ${entry.version}"

    private fun describe(error: Throwable): String =
        error.message ?: error.javaClass.simpleName

    private fun pluginsRoot() = applicationContext.filesDir.toPath().resolve(PLUGINS_DIR_NAME)

    private companion object {
        const val PLUGINS_DIR_NAME = "plugins"
        const val TITLE = "插件市场"
        const val STATUS_IDLE = "尚未刷新市场索引"
        const val STATUS_EMPTY_URL = "请填写市场索引地址"
        const val STATUS_REFRESHING = "正在刷新市场索引"
        const val STATUS_EMPTY_INDEX = "市场索引为空"
        const val STATUS_REFRESHED = "市场索引已刷新，条目数"
        const val STATUS_REFRESH_FAILED = "刷新失败"
        const val STATUS_INSTALLING = "正在安装"
        const val STATUS_ENTRY_IDLE = "尚未安装"
        const val STATUS_INSTALL_FAILED = "安装异常"
        const val RESULT_INSTALLED = "已安装"
        const val RESULT_INSTALL_FAILED = "安装失败"
        const val RESULT_REJECTED = "安装被拒绝"
        const val RESULT_PLUGIN_LOADED = "插件已加载"
        const val RESULT_PLUGIN_LOAD_FAILED = "插件加载失败"
        const val RESULT_NO_PLUGIN_MANAGER = "未启用插件管理器，插件未加载"
        const val LABEL_MARKET_URL = "市场索引地址"
        const val REFRESH_LABEL = "刷新"
        const val INSTALL_LABEL = "安装"
    }
}
