package com.botforge.harness.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JsonSchemaTest {

    private val nameProperty = JsonSchema(JsonObject(mapOf("type" to JsonPrimitive("string"))))

    private val schema = JsonSchema.objectOf(
        properties = mapOf("name" to nameProperty),
        required = listOf("name"),
    )

    @Test
    fun objectOfRoundTripsThroughParse() {
        val parsed = JsonSchema.parse(HarnessJson.encodeSchema(schema))
        assertEquals("object", parsed.type)
        assertEquals(setOf("name"), parsed.required)
        assertEquals("string", parsed.properties.getValue("name").type)
        assertEquals(schema.toJson(), parsed.toJson())
    }

    @Test
    fun validateAgainstSchemaRejectsMissingRequiredField() {
        val ok = validateAgainstSchema(schema, JsonObject(mapOf("name" to JsonPrimitive("x"))))
        assertTrue(ok.isOk)
        assertEquals(ValidationStatus.OK, ok.status)
        val bad = validateAgainstSchema(schema, JsonObject(emptyMap()))
        assertFalse(bad.isOk)
        assertEquals(ValidationStatus.INVALID, bad.status)
    }
}

class SessionKeyTest {

    @Test
    fun subagentDerivesChatIdAndFlagsSubagent() {
        val parent = SessionKey("qq", "bot-1", ChatType.GROUP, "chat-42")
        val child = parent.subagent("worker-1")
        assertEquals("chat-42#subagent/worker-1", child.chatId)
        assertTrue(child.isSubagent())
        assertFalse(parent.isSubagent())
        assertEquals(parent.platform, child.platform)
        assertEquals(parent.botAccountId, child.botAccountId)
        assertEquals(parent.chatType, child.chatType)
    }
}

class ApprovalResultTest {

    @Test
    fun isApprovedOnlyForAllowedStates() {
        assertTrue(ApprovalResult.Allowed.isApproved)
        assertTrue(ApprovalResult.AllowedOnce.isApproved)
        assertFalse(ApprovalResult.Denied.isApproved)
        assertFalse(ApprovalResult.Cancelled.isApproved)
        assertFalse(ApprovalResult.Unavailable.isApproved)
        assertFalse(ApprovalResult.Timeout.isApproved)
        assertEquals("用户拒绝", ApprovalResult.Denied.rejectReason())
        assertEquals("审批超时", ApprovalResult.Timeout.rejectReason())
    }
}

class DefaultSystemPromptBuilderTest {

    @Test
    fun buildIncludesIdentityToolsAndAddedSection() {
        val builder = DefaultSystemPromptBuilder()
        builder.add(PromptSection(DefaultSystemPromptBuilder.NAME_RULES, 200, { "RULE-ONE" }))
        val session = SessionKey("qq", "bot-1", ChatType.PRIVATE, "chat-1")
        val caller = UserIdentity("u1", "Alice")
        val echo = ToolSpec(name = "echo", description = "Echo back input", parameters = JsonSchema.empty)
        val ctx = PromptContext(
            session = session,
            caller = caller,
            tools = listOf(echo),
        )
        val prompt = builder.build(ctx)
        assertTrue(prompt.contains(DefaultSystemPromptBuilder.identityText()))
        assertTrue(prompt.contains("[Tools available to you]"))
        assertTrue(prompt.contains("echo"))
        assertTrue(prompt.contains("RULE-ONE"))
        assertFalse(prompt.contains("[system-reminder]"))
    }
}
