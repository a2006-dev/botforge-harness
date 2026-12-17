package com.botforge.harness.app

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.botforge.harness.plugins.market.MarketEntry
import com.botforge.harness.plugins.market.MarketIndexClient
import com.botforge.harness.plugins.market.MarketInstallResult
import com.botforge.harness.plugins.market.MarketService
import com.botforge.harness.plugins.market.PluginInstaller

class PluginMarketActivity : Activity() {

    private lateinit var statusView: TextView

    private lateinit var marketUrlInput: EditText

    private lateinit var settings: HarnessSettings

    private var entries: List<MarketEntry> = emptyList()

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

        val installButton = Button(this)
        installButton.text = INSTALL_LABEL
        installButton.setOnClickListener { installFirst() }

        layout.addView(titleView)
        layout.addView(statusView)
        layout.addView(urlLabel)
        layout.addView(marketUrlInput)
        layout.addView(refreshButton)
        layout.addView(installButton)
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
                entries = fetched
                val summary = if (fetched.isEmpty()) {
                    STATUS_EMPTY_INDEX
                } else {
                    fetched.joinToString(separator = "\n") { entry ->
                        "${entry.id}  ${entry.name}  ${entry.version}"
                    }
                }
                runOnUiThread { statusView.text = summary }
            } catch (error: Exception) {
                val message = error.message ?: error.javaClass.simpleName
                runOnUiThread { statusView.text = "刷新失败：$message" }
            }
        }.start()
    }

    private fun installFirst() {
        val entry = entries.firstOrNull()
        if (entry == null) {
            statusView.text = STATUS_NEED_REFRESH
            return
        }
        statusView.text = STATUS_INSTALLING
        val pluginsRoot = pluginsRoot()
        Thread {
            try {
                val installer = PluginInstaller(pluginsRoot)
                val message = when (val result = installer.install(entry)) {
                    is MarketInstallResult.Installed ->
                        "已安装：${result.id}  ${result.version}  ${result.path}"
                    is MarketInstallResult.Failed ->
                        "安装失败：${result.id}  ${result.reason}"
                    is MarketInstallResult.Rejected ->
                        "安装被拒绝：${result.id}  ${result.reason}"
                }
                runOnUiThread { statusView.text = message }
            } catch (error: Exception) {
                val message = error.message ?: error.javaClass.simpleName
                runOnUiThread { statusView.text = "安装异常：$message" }
            }
        }.start()
    }

    private fun pluginsRoot() = applicationContext.filesDir.toPath().resolve(PLUGINS_DIR_NAME)

    private companion object {
        const val PLUGINS_DIR_NAME = "plugins"
        const val TITLE = "插件市场"
        const val STATUS_IDLE = "尚未刷新市场索引"
        const val STATUS_EMPTY_URL = "请填写市场索引地址"
        const val STATUS_REFRESHING = "正在刷新市场索引"
        const val STATUS_EMPTY_INDEX = "市场索引为空"
        const val STATUS_NEED_REFRESH = "请先刷新"
        const val STATUS_INSTALLING = "正在安装"
        const val LABEL_MARKET_URL = "市场索引地址"
        const val REFRESH_LABEL = "刷新"
        const val INSTALL_LABEL = "安装"
    }
}
