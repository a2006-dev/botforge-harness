package com.botforge.harness.core

import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JsonSchemaStrictTest {

    private fun schemaOf(text: String): JsonSchema = JsonSchema.parse(text)

    private fun inputOf(text: String): JsonObject = HarnessJson.parseToJsonElement(text) as JsonObject

    @Test
    fun wrongFieldTypeIsRejectedWithPath() {
        val schema = schemaOf("""{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}""")
        val result = validateAgainstSchema(schema, inputOf("""{"path":123}"""))
        assertFalse(result.isOk)
        assertEquals(ValidationStatus.INVALID, result.status)
        assertTrue(result.errors.any { it.contains("path=\$.path") }, result.errors.toString())
        assertTrue(result.errors.any { it.contains("expected=string") }, result.errors.toString())
        assertTrue(result.errors.any { it.contains("actual=number") }, result.errors.toString())
    }

    @Test
    fun correctFieldTypePasses() {
        val schema = schemaOf("""{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}""")
        val result = validateAgainstSchema(schema, inputOf("""{"path":"notes.txt"}"""))
        assertTrue(result.isOk, result.errors.toString())
    }

    @Test
    fun nestedArrayElementTypeErrorsCarryIndexedPath() {
        val schema = schemaOf(
            """
            {
              "type":"object",
              "properties":{
                "items":{
                  "type":"array",
                  "minItems":1,
                  "maxItems":3,
                  "items":{
                    "type":"object",
                    "properties":{"name":{"type":"string"},"count":{"type":"integer"}},
                    "required":["name"]
                  }
                }
              },
              "required":["items"]
            }
            """.trimIndent(),
        )
        val result = validateAgainstSchema(
            schema,
            inputOf("""{"items":[{"name":"ok","count":2},{"name":7,"count":1.5}]}"""),
        )
        assertFalse(result.isOk)
        assertTrue(result.errors.any { it.contains("path=\$.items[1].name") }, result.errors.toString())
        assertTrue(result.errors.any { it.contains("path=\$.items[1].count") }, result.errors.toString())
        assertTrue(result.errors.none { it.contains("items[0]") }, result.errors.toString())
    }

    @Test
    fun enumViolationIsReported() {
        val schema = schemaOf(
            """{"type":"object","properties":{"mode":{"type":"string","enum":["fast","slow"]}},"required":["mode"]}""",
        )
        val bad = validateAgainstSchema(schema, inputOf("""{"mode":"medium"}"""))
        assertFalse(bad.isOk)
        assertTrue(bad.errors.any { it.contains("path=\$.mode") && it.contains("enum") }, bad.errors.toString())
        val good = validateAgainstSchema(schema, inputOf("""{"mode":"fast"}"""))
        assertTrue(good.isOk, good.errors.toString())
    }

    @Test
    fun numericAndStringBoundsAreEnforced() {
        val schema = schemaOf(
            """
            {
              "type":"object",
              "properties":{
                "count":{"type":"integer","minimum":1,"maximum":5},
                "label":{"type":"string","minLength":2,"maxLength":4}
              },
              "required":["count","label"]
            }
            """.trimIndent(),
        )
        val bad = validateAgainstSchema(schema, inputOf("""{"count":9,"label":"x"}"""))
        assertFalse(bad.isOk)
        assertTrue(bad.errors.any { it.contains("path=\$.count") && it.contains("maximum") }, bad.errors.toString())
        assertTrue(bad.errors.any { it.contains("path=\$.label") && it.contains("minLength") }, bad.errors.toString())
        val good = validateAgainstSchema(schema, inputOf("""{"count":3,"label":"abc"}"""))
        assertTrue(good.isOk, good.errors.toString())
    }

    @Test
    fun arrayLengthBoundsAreEnforced() {
        val schema = schemaOf("""{"type":"object","properties":{"tags":{"type":"array","minItems":2,"maxItems":2}}}""")
        val bad = validateAgainstSchema(schema, inputOf("""{"tags":["a"]}"""))
        assertFalse(bad.isOk)
        assertTrue(bad.errors.any { it.contains("path=\$.tags") && it.contains("minItems") }, bad.errors.toString())
        val tooMany = validateAgainstSchema(schema, inputOf("""{"tags":["a","b","c"]}"""))
        assertTrue(tooMany.errors.any { it.contains("maxItems") }, tooMany.errors.toString())
    }

    @Test
    fun missingRequiredAndUnknownFieldsAreStillReported() {
        val schema = schemaOf("""{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}""")
        val missing = validateAgainstSchema(schema, inputOf("{}"))
        assertFalse(missing.isOk)
        assertTrue(missing.errors.any { it.contains("path=\$.name") && it.contains("required") }, missing.errors.toString())
        val unknown = validateAgainstSchema(schema, inputOf("""{"name":"a","extra":1}"""))
        assertFalse(unknown.isOk)
        assertTrue(unknown.errors.any { it.contains("path=\$.extra") && it.contains("unknown") }, unknown.errors.toString())
    }

    @Test
    fun typeUnionAllowsAnyListedType() {
        val schema = schemaOf(
            """{"type":"object","properties":{"value":{"type":["string","null"]}},"required":["value"]}""",
        )
        assertTrue(validateAgainstSchema(schema, inputOf("""{"value":"x"}""")).isOk)
        assertTrue(validateAgainstSchema(schema, inputOf("""{"value":null}""")).isOk)
        assertFalse(validateAgainstSchema(schema, inputOf("""{"value":5}""")).isOk)
    }

    @Test
    fun refSchemasReportUnsupportedRef() {
        val schema = schemaOf("""{"type":"object","properties":{"child":{"${'$'}ref":"#/defs/x"}}}""")
        val result = validateAgainstSchema(schema, inputOf("""{"child":{}}"""))
        assertFalse(result.isOk)
        assertTrue(result.errors.any { it.contains("path=\$.child") && it.contains("\$ref") }, result.errors.toString())
    }

    @Test
    fun additionalPropertiesFalseRejectsUnknownKeys() {
        val schema = schemaOf(
            """{"type":"object","properties":{"a":{"type":"string"}},"additionalProperties":false}""",
        )
        assertTrue(validateAgainstSchema(schema, inputOf("""{"a":"x"}""")).isOk)
        assertFalse(validateAgainstSchema(schema, inputOf("""{"a":"x","b":"y"}""")).isOk)
    }
}
