package com.botforge.harness.adapters.qq

data class QqReplyClaim(
    val messageId: String?,
    val eventId: String?,
    val msgSeq: Int,
)

class QqPassiveReplies(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private class Entry(
        val target: QqReplyTarget,
        val expiresAt: Long,
    ) {
        var count: Int = 0
        var exhausted: Boolean = false
    }

    private val entries = LinkedHashMap<String, Entry>()

    fun remember(target: QqReplyTarget): Boolean {
        if (entries.containsKey(target.id)) return false
        entries[target.id] = Entry(target = target, expiresAt = clock() + windowMillis(target.scope))
        trim(target.channelId)
        return true
    }

    fun claim(target: QqReplyTarget): QqReplyClaim? {
        val entry = entries[target.id] ?: return null
        if (entry.exhausted) return null
        if (entry.count >= maxReplies(entry.target.scope)) return null
        if (clock() >= entry.expiresAt) return null
        entry.count += 1
        return when (target.kind) {
            QqReplyKind.MESSAGE -> QqReplyClaim(messageId = target.id, eventId = null, msgSeq = entry.count)
            QqReplyKind.EVENT -> QqReplyClaim(messageId = null, eventId = target.id, msgSeq = entry.count)
        }
    }

    fun exhaust(target: QqReplyTarget) {
        entries[target.id]?.exhausted = true
    }

    fun forget(target: QqReplyTarget) {
        entries.remove(target.id)
    }

    fun clear() {
        entries.clear()
    }

    private fun trim(channelId: String) {
        while (entries.values.count { it.target.channelId == channelId } > MAX_TARGETS_PER_CHANNEL) {
            val oldest = entries.values.firstOrNull { it.target.channelId == channelId } ?: return
            entries.remove(oldest.target.id)
        }
    }

    private fun windowMillis(scope: QqReplyScope): Long = when (scope) {
        QqReplyScope.GROUP -> GROUP_WINDOW_MILLIS - SAFETY_MARGIN_MILLIS
        QqReplyScope.C2C -> C2C_WINDOW_MILLIS - SAFETY_MARGIN_MILLIS
    }

    private fun maxReplies(scope: QqReplyScope): Int = when (scope) {
        QqReplyScope.GROUP -> GROUP_MAX_REPLIES
        QqReplyScope.C2C -> C2C_MAX_REPLIES
    }

    companion object {
        const val GROUP_WINDOW_MILLIS: Long = 5L * 60L * 1000L
        const val C2C_WINDOW_MILLIS: Long = 60L * 60L * 1000L
        const val SAFETY_MARGIN_MILLIS: Long = 10L * 1000L
        const val GROUP_MAX_REPLIES: Int = 5
        const val C2C_MAX_REPLIES: Int = 4
        const val MAX_TARGETS_PER_CHANNEL: Int = 20
    }
}
