package com.botforge.harness.plugins.market

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json

class MarketIndexClient(
    private val fetcher: (String) -> ByteArray,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {

    fun fetchIndex(url: String): MarketIndex {
        val bytes = fetcher(url)
        val text = String(bytes, Charsets.UTF_8)
        return try {
            json.decodeFromString(MarketIndex.serializer(), text)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw IllegalArgumentException("index.json 解析失败: ${error.message ?: error.javaClass.simpleName}", error)
        }
    }

    companion object {
        fun defaultFetcher(timeoutMs: Int = 15_000): (String) -> ByteArray = { url ->
            val connection = URI.create(url).toURL().openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = timeoutMs
                connection.readTimeout = timeoutMs
                connection.setRequestProperty("Accept", "application/json")
                val code = connection.responseCode
                if (code != HttpURLConnection.HTTP_OK) {
                    throw IOException("下载失败: HTTP $code $url")
                }
                connection.inputStream.use { stream -> stream.readBytes() }
            } finally {
                connection.disconnect()
            }
        }
    }
}
