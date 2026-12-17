package com.botforge.harness.plugins

import com.botforge.harness.core.AgentEvent
import java.util.concurrent.CopyOnWriteArrayList

class EventBusService {

    private val subscribers = CopyOnWriteArrayList<(AgentEvent) -> Unit>()

    fun subscribe(handler: (AgentEvent) -> Unit): Subscription {
        subscribers.add(handler)
        return Subscription { subscribers.remove(handler) }
    }

    fun emit(event: AgentEvent) {
        subscribers.toList().forEach { handler ->
            runCatching { handler(event) }
        }
    }

    fun subscriberCount(): Int = subscribers.size
}
