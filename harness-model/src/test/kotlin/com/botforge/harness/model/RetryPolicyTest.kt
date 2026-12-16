package com.botforge.harness.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking

class RetryPolicyTest {

    @Test
    fun succeedsOnFirstAttempt() = runBlocking {
        var attempts = 0
        val policy = RetryPolicy(maxRetries = 2) { true }
        val outcome = policy.run { attempt ->
            attempts += 1
            "ok-$attempt"
        }
        assertEquals("ok-0", outcome)
        assertEquals(1, attempts)
    }

    @Test
    fun nonRetryableFailureIsNotRetried() = runBlocking {
        var attempts = 0
        val policy = RetryPolicy(maxRetries = 5) { false }
        assertFailsWith<IllegalStateException> {
            policy.run<Unit> {
                attempts += 1
                throw IllegalStateException("boom")
            }
        }
        assertEquals(1, attempts)
    }

    @Test
    fun zeroBudgetStopsImmediatelyWithAttemptZero() = runBlocking {
        val seen = mutableListOf<Int>()
        val policy = RetryPolicy(maxRetries = 0) { true }
        assertFailsWith<IllegalArgumentException> {
            policy.run<Unit> { attempt ->
                seen += attempt
                throw IllegalArgumentException("nope")
            }
        }
        assertEquals(listOf(0), seen)
    }
}
