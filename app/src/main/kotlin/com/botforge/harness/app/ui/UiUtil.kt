package com.botforge.harness.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun copyToClipboard(context: Context, label: String, text: String) {
    runCatching {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        manager.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}

fun formatTime(timestamp: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))

fun formatDate(timestamp: Long): String =
    SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(timestamp))

fun formatDuration(ms: Long): String =
    if (ms < 1000L) "${ms}ms" else String.format(Locale.getDefault(), "%.1fs", ms / 1000.0)

fun truncateLines(text: String, maxLines: Int): String {
    val lines = text.split("\n")
    if (lines.size <= maxLines) return text
    return lines.take(maxLines).joinToString("\n") + "\n…"
}

fun fuzzyMatch(text: String, query: String): Boolean {
    if (query.isBlank()) return true
    val haystack = text.lowercase()
    val needle = query.lowercase().filter { !it.isWhitespace() }
    if (needle.isEmpty()) return true
    if (haystack.contains(needle)) return true
    var index = 0
    for (ch in needle) {
        val found = haystack.indexOf(ch, index)
        if (found < 0) return false
        index = found + 1
    }
    return true
}
