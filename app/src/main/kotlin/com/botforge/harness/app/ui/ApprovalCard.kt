package com.botforge.harness.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.botforge.harness.core.ApprovalResult

@Composable
fun ApprovalCard(
    approval: UiApproval,
    onDecide: (ApprovalResult) -> Unit,
) {
    val colors = LocalBotForgeColors.current
    val haptic = LocalHapticFeedback.current
    val focusRequester = remember { FocusRequester() }
    val decide: (ApprovalResult) -> Unit = { result ->
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        onDecide(result)
    }
    LaunchedEffect(approval.id) { runCatching { focusRequester.requestFocus() } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .height(IntrinsicSize.Min)
            .background(colors.surfaceElevated, RoundedCornerShape(12.dp))
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp))
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    event.key == Key.Escape -> {
                        decide(ApprovalResult.Denied)
                        true
                    }
                    event.key == Key.Enter && (event.isCtrlPressed || event.isMetaPressed) -> {
                        decide(ApprovalResult.Allowed)
                        true
                    }
                    else -> false
                }
            },
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .fillMaxHeight()
                .background(colors.warning),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(12.dp),
        ) {
            Text(
                text = "Approval required · ${approval.toolName}",
                color = colors.warning,
                style = BotForgeType.title.copy(fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = approval.prompt,
                color = colors.textPrimary,
                style = BotForgeType.body,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = approval.prompt,
                color = colors.textSecondary,
                style = BotForgeType.mono,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.canvas, RoundedCornerShape(8.dp))
                    .horizontalScroll(rememberScrollState())
                    .padding(8.dp),
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { decide(ApprovalResult.Denied) }) {
                    Text("Deny", color = colors.danger)
                }
                Spacer(Modifier.width(6.dp))
                OutlinedButton(onClick = { decide(ApprovalResult.AllowedOnce) }) {
                    Text("Approve for session")
                }
                Spacer(Modifier.width(6.dp))
                Button(
                    onClick = { decide(ApprovalResult.Allowed) },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                ) {
                    Text("Approve")
                }
            }
        }
    }
}
