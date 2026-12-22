package com.botforge.harness.adapters.qq

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QqPassiveRepliesTest {

    private fun groupTarget(id: String = "msg-1", channelId: String = "group-1"): QqReplyTarget =
        QqReplyTarget(
            id = id,
            kind = QqReplyKind.MESSAGE,
            scope = QqReplyScope.GROUP,
            channelId = channelId,
            at = 0L,
        )

    private fun c2cTarget(id: String = "msg-2", channelId: String = "user-1"): QqReplyTarget =
        QqReplyTarget(
            id = id,
            kind = QqReplyKind.MESSAGE,
            scope = QqReplyScope.C2C,
            channelId = channelId,
            at = 0L,
        )

    private fun eventTarget(id: String = "event-1", channelId: String = "group-1"): QqReplyTarget =
        QqReplyTarget(
            id = id,
            kind = QqReplyKind.EVENT,
            scope = QqReplyScope.GROUP,
            channelId = channelId,
            at = 0L,
        )

    @Test
    fun groupTargetAllowsFiveRepliesThenStops() {
        var now = 1_000L
        val replies = QqPassiveReplies { now }
        val target = groupTarget()
        assertTrue(replies.remember(target))
        val claims = (1..5).map { replies.claim(target) }
        assertTrue(claims.all { it != null })
        assertEquals(listOf(1, 2, 3, 4, 5), claims.mapNotNull { it?.msgSeq })
        assertEquals("msg-1", claims.first()?.messageId)
        assertNull(claims.first()?.eventId)
        assertNull(replies.claim(target))
    }

    @Test
    fun groupTargetExpiresAfterWindow() {
        var now = 1_000L
        val replies = QqPassiveReplies { now }
        val target = groupTarget()
        assertTrue(replies.remember(target))
        assertNotNull(replies.claim(target))
        now = 1_000L + 5L * 60L * 1000L
        assertNull(replies.claim(target))
    }

    @Test
    fun c2cTargetAllowsFourReplies() {
        var now = 1_000L
        val replies = QqPassiveReplies { now }
        val target = c2cTarget()
        assertTrue(replies.remember(target))
        val claims = (1..4).map { replies.claim(target) }
        assertTrue(claims.all { it != null })
        assertEquals(listOf(1, 2, 3, 4), claims.mapNotNull { it?.msgSeq })
        assertNull(replies.claim(target))
    }

    @Test
    fun c2cTargetOutlivesGroupWindow() {
        var now = 1_000L
        val replies = QqPassiveReplies { now }
        val target = c2cTarget()
        assertTrue(replies.remember(target))
        now = 1_000L + 10L * 60L * 1000L
        assertNotNull(replies.claim(target))
        now = 1_000L + 60L * 60L * 1000L
        assertNull(replies.claim(target))
    }

    @Test
    fun rememberReturnsFalseForRepeatedId() {
        val replies = QqPassiveReplies { 1_000L }
        val target = groupTarget()
        assertTrue(replies.remember(target))
        assertFalse(replies.remember(target))
    }

    @Test
    fun exhaustBlocksFurtherClaims() {
        val replies = QqPassiveReplies { 1_000L }
        val target = groupTarget()
        assertTrue(replies.remember(target))
        assertNotNull(replies.claim(target))
        replies.exhaust(target)
        assertNull(replies.claim(target))
    }

    @Test
    fun forgetRemovesTarget() {
        val replies = QqPassiveReplies { 1_000L }
        val target = groupTarget()
        assertTrue(replies.remember(target))
        replies.forget(target)
        assertNull(replies.claim(target))
        assertTrue(replies.remember(target))
    }

    @Test
    fun eventTargetClaimsEventIdAndNullMessageId() {
        val replies = QqPassiveReplies { 1_000L }
        val target = eventTarget()
        assertTrue(replies.remember(target))
        val claim = replies.claim(target)
        assertNotNull(claim)
        assertNull(claim.messageId)
        assertEquals("event-1", claim.eventId)
        assertEquals(1, claim.msgSeq)
    }

    @Test
    fun oldestTargetIsDroppedBeyondChannelLimit() {
        val replies = QqPassiveReplies { 1_000L }
        val targets = (1..21).map { groupTarget(id = "msg-$it", channelId = "group-1") }
        targets.forEach { assertTrue(replies.remember(it)) }
        assertNull(replies.claim(targets.first()))
        assertNotNull(replies.claim(targets.last()))
    }

    @Test
    fun limitIsPerChannel() {
        val replies = QqPassiveReplies { 1_000L }
        val groupTargets = (1..20).map { groupTarget(id = "msg-$it", channelId = "group-1") }
        groupTargets.forEach { replies.remember(it) }
        val other = groupTarget(id = "msg-other", channelId = "group-2")
        assertTrue(replies.remember(other))
        assertNotNull(replies.claim(groupTargets.first()))
        assertNotNull(replies.claim(other))
    }

    @Test
    fun clearEmptiesEverything() {
        val replies = QqPassiveReplies { 1_000L }
        val target = groupTarget()
        assertTrue(replies.remember(target))
        replies.clear()
        assertNull(replies.claim(target))
        assertTrue(replies.remember(target))
    }
}
