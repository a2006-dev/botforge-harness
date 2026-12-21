package com.botforge.harness.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview

@Composable
fun ComposeToolchainProbe() {
    MaterialTheme {
        Column {
            Text("BotForge")
        }
    }
}

@Preview
@Composable
private fun ComposeToolchainProbePreview() {
    ComposeToolchainProbe()
}
