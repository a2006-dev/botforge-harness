package com.botforge.harness.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal class RetryPolicy(
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val isRetryable: (Throwable) -> Boolean = ::isRetryableError,
) {

    suspend fun <T> run(block: suspend (attempt: Int) -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block(attempt)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                if (!isRetryable(error) || attempt >= maxRetries) throw error
                val backoff = if (attempt == 0) DEFAULT_FIRST_DELAY_MS else DEFAULT_SECOND_DELAY_MS
                delay(backoff)
                attempt += 1
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_RETRIES: Int = 2
        const val DEFAULT_FIRST_DELAY_MS: Long = 250L
        const val DEFAULT_SECOND_DELAY_MS: Long = 2_000L

        fun isRetryableError(error: Throwable): Boolean = when (error) {
            is CancellationException -> false
            is ModelProtocolException -> false
            is ModelHttpException -> error.retryable
            is java.io.IOException -> true
            else -> false
        }
    }
}

internal class ModelProtocolException(message: String) : RuntimeException(message)
