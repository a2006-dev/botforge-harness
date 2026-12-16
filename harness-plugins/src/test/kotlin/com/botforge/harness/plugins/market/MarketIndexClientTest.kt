package com.botforge.harness.plugins.market

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MarketIndexClientTest {

    @Test
    fun fetchIndexParsesEntriesAndAppliesDefaults() {
        val payload = """{"version":2,"plugins":[{"id":"alpha","name":"Alpha","url":"alpha.zip"},{"id":"beta","name":"Beta","version":"1.0.0","url":"beta.zip","sha256":"abc","sizeBytes":42}]}"""
        val client = MarketIndexClient(fetcher = { payload.toByteArray(Charsets.UTF_8) })
        val index = client.fetchIndex("index.json")
        assertEquals(2, index.version)
        assertEquals(listOf("alpha", "beta"), index.plugins.map { it.id })
        val alpha = index.plugins[0]
        assertEquals("Alpha", alpha.name)
        assertEquals("", alpha.version)
        assertEquals("", alpha.description)
        assertEquals("", alpha.sha256)
        assertNull(alpha.sizeBytes)
        val beta = index.plugins[1]
        assertEquals("1.0.0", beta.version)
        assertEquals("abc", beta.sha256)
        assertEquals(42L, beta.sizeBytes)
    }

    @Test
    fun fetchIndexDefaultsAndRejectsInvalidPayload() {
        val empty = MarketIndexClient(fetcher = { "{}".toByteArray(Charsets.UTF_8) })
        val defaulted = empty.fetchIndex("index.json")
        assertEquals(1, defaulted.version)
        assertTrue(defaulted.plugins.isEmpty())
        val broken = MarketIndexClient(fetcher = { "{not json".toByteArray(Charsets.UTF_8) })
        assertFailsWith<IllegalArgumentException> { broken.fetchIndex("index.json") }
    }
}
