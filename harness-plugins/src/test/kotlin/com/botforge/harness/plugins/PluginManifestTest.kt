package com.botforge.harness.plugins

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PluginManifestTest {

    @Test
    fun parseReadsDocumentedFieldsAndIgnoresUnknownKeys() {
        val text = """{"id":"demo","name":"Demo","version":"1.2.3","apiVersion":1,"requires":["ToolRegistry"],"tools":["echo"],"skills":["summarize"],"enabled":true,"config":{"theme":"dark"},"extra":{"k":[1,2]}}"""
        val manifest = PluginManifest.parse(text)
        assertEquals("demo", manifest.id)
        assertEquals("Demo", manifest.name)
        assertEquals("1.2.3", manifest.version)
        assertEquals(1, manifest.apiVersion)
        assertEquals(listOf("ToolRegistry"), manifest.requires)
        assertEquals(listOf("echo"), manifest.tools)
        assertEquals(listOf("summarize"), manifest.skills)
        assertEquals(true, manifest.enabled)
        assertEquals("""{"theme":"dark"}""", manifest.config.toString())
    }

    @Test
    fun parseAppliesDefaultsForMissingFields() {
        val manifest = PluginManifest.parse("""{"id":"demo"}""")
        assertEquals("", manifest.name)
        assertEquals("0.0.0", manifest.version)
        assertEquals(1, manifest.apiVersion)
        assertEquals(1, PluginManifest.supportedApiVersion)
        assertEquals(true, manifest.requires.isEmpty())
        assertEquals(true, manifest.tools.isEmpty())
        assertEquals(true, manifest.skills.isEmpty())
        assertEquals(false, manifest.enabled)
        assertEquals(true, manifest.config.isEmpty())
    }

    @Test
    fun parseOrNullReturnsNullForInvalidInput() {
        assertNull(PluginManifest.parseOrNull("{not json"))
        assertNull(PluginManifest.parseOrNull(""))
        assertNull(PluginManifest.parseOrNull("""{"name":"missing id"}"""))
        assertEquals("demo", PluginManifest.parseOrNull("""{"id":"demo"}""")?.id)
    }
}
