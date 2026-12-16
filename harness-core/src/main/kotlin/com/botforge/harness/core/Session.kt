package com.botforge.harness.core

import java.util.UUID

enum class ChatType { PRIVATE, GROUP }

data class SessionKey(
    val platform: String,
    val botAccountId: String,
    val chatType: ChatType,
    val chatId: String,
)

fun newRunId(): String = UUID.randomUUID().toString()

fun SessionKey.isSubagent(): Boolean = chatId.contains("#subagent/")

fun SessionKey.subagent(handle: String): SessionKey = copy(chatId = "$chatId#subagent/$handle")
