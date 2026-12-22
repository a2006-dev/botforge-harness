package com.botforge.harness.adapters.qq

import com.botforge.harness.core.ExternalAdapter
import com.botforge.harness.core.InboundMessage
import com.botforge.harness.core.InboundMessageSource
import com.botforge.harness.core.OutboundMessage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySend
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

object QqIntents {
    const val GUILD_MESSAGES: Int = 1 shl 9
    const val DIRECT_MESSAGE: Int = 1 shl 12
    const val GROUP_MEMBER_EVENT: Int = 1 shl 24
    const val GROUP_AND_C2C_EVENT: Int = 1 shl 25
    const val PUBLIC_MESSAGES: Int = 1 shl 30
    const val DEFAULT: Int = GROUP_AND_C2C_EVENT
}

class QqOfficialAdapter(
    private val api: QqOpenApi,
    private val botAccountId: String,
    intents: Int = QqIntents.DEFAULT,
    private val replies: QqPassiveReplies = QqPassiveReplies(),
    private val onStatus: (QqGatewayStatus) -> Unit = {},
) : ExternalAdapter, InboundMessageSource {

    override val platform: String = QqEventDecoder.PLATFORM

    private val lock = Any()
    private val channel = Channel<InboundMessage>(Channel.UNLIMITED)
    private val targets = LinkedHashMap<String, QqReplyTarget>()
    private val gateway = QqGateway(
        api = api,
        intents = intents,
        botAccountId = botAccountId,
        onStatus = onStatus,
        onEvent = { decoded -> dispatch(decoded) },
    )

    val status: QqGatewayStatus
        get() = gateway.status

    fun start() {
        gateway.start()
    }

    fun stop() {
        gateway.stop()
        synchronized(lock) {
            targets.clear()
        }
        replies.clear()
        channel.close()
    }

    override fun incoming(): Flow<InboundMessage> = channel.receiveAsFlow()

    override fun isAvailable(): Boolean = gateway.status == QqGatewayStatus.ONLINE

    override suspend fun send(message: OutboundMessage): Boolean {
        val messageId = message.replyToMessageId ?: return false
        val target = synchronized(lock) { targets[messageId] } ?: return false
        val text = message.text.trim()
        if (text.isEmpty()) return false
        val claim = replies.claim(target) ?: return false
        return try {
            api.sendText(target.channelId, text, target.scope, claim)
            true
        } catch (error: QqCredentialError) {
            replies.exhaust(target)
            false
        } catch (error: QqApiError) {
            replies.exhaust(target)
            false
        }
    }

    fun sendGroupText(groupOpenid: String, text: String): Boolean = sendText(
        channelId = groupOpenid,
        text = text,
        scope = QqReplyScope.GROUP,
    )

    fun sendPrivateText(userOpenid: String, text: String): Boolean = sendText(
        channelId = userOpenid,
        text = text,
        scope = QqReplyScope.C2C,
    )

    private fun sendText(channelId: String, text: String, scope: QqReplyScope): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val target = synchronized(lock) {
            targets.values.lastOrNull { it.channelId == channelId && it.scope == scope }
        } ?: return false
        val claim = replies.claim(target) ?: return false
        return try {
            api.sendText(channelId, trimmed, scope, claim)
            true
        } catch (error: QqCredentialError) {
            replies.exhaust(target)
            false
        } catch (error: QqApiError) {
            replies.exhaust(target)
            false
        }
    }

    internal fun dispatch(decoded: QqDecodedMessage) {
        if (!replies.remember(decoded.reply)) return
        synchronized(lock) {
            targets[decoded.reply.id] = decoded.reply
            while (targets.size > MAX_TRACKED_TARGETS) {
                val oldest = targets.keys.firstOrNull() ?: break
                targets.remove(oldest)
            }
        }
        channel.trySend(decoded.message)
    }

    private companion object {
        const val MAX_TRACKED_TARGETS = 200
    }
}
