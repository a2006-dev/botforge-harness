package com.botforge.harness.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SseStreamParserTest {

    @Test
    fun parsesNamedFrame() = runBlocking {
        val payloads = mutableListOf<SsePayload>()
        val parser = SseStreamParser { payload ->
            payloads += payload
            true
        }
        parser.feed("event: message_start")
        parser.feed("data: {\"a\":1}")
        parser.feed("")
        assertEquals(listOf(SsePayload("{\"a\":1}", "message_start")), payloads)
        assertFalse(parser.done)
    }

    @Test
    fun joinsDataLinesAndIgnoresCommentsAndUnknownFields() = runBlocking {
        val payloads = mutableListOf<SsePayload>()
        val parser = SseStreamParser { payload ->
            payloads += payload
            true
        }
        parser.feed(": keep-alive")
        parser.feed("event: ping ")
        parser.feed("id: 7")
        parser.feed("data: line1")
        parser.feed("data:line2")
        parser.feed("")
        assertEquals(listOf(SsePayload("line1\nline2", "ping")), payloads)
    }

    @Test
    fun falseFromCallbackMarksDoneAndStopsFurtherDispatch() = runBlocking {
        val payloads = mutableListOf<SsePayload>()
        val parser = SseStreamParser { payload ->
            payloads += payload
            false
        }
        parser.feed("event: stop")
        parser.feed("data: z")
        parser.feed("")
        assertTrue(parser.done)
        parser.feed("data: after")
        parser.feed("")
        parser.finish()
        assertEquals(listOf(SsePayload("z", "stop")), payloads)
    }

    @Test
    fun finishFlushesPendingDataWithoutTrailingBlankLine() = runBlocking {
        val payloads = mutableListOf<SsePayload>()
        val parser = SseStreamParser { payload ->
            payloads += payload
            true
        }
        parser.feed("data: tail")
        assertTrue(payloads.isEmpty())
        parser.finish()
        assertEquals(listOf(SsePayload("tail", "")), payloads)
    }
}
