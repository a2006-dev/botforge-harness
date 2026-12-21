package com.botforge.harness.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.botforge.harness.app.ui.BotForgeApp
import com.botforge.harness.app.ui.ChatViewModel

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { enableEdgeToEdge() }
        setContent {
            val vm: ChatViewModel = viewModel()
            BotForgeApp(vm)
        }
    }
}
