package com.botforge.harness.app.ui

import androidx.compose.runtime.compositionLocalOf

val LocalChatStore = compositionLocalOf<ChatStore> { error("ChatStore not provided") }

val LocalViewModel = compositionLocalOf<ChatViewModel> { error("ChatViewModel not provided") }
