package app.bilibilisave.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val gb = 1024.0 * 1024 * 1024
    val mb = 1024.0 * 1024
    val kb = 1024.0
    return when {
        bytes >= gb -> "%.2f GB".format(bytes / gb)
        bytes >= mb -> "%.1f MB".format(bytes / mb)
        bytes >= kb -> "%.0f KB".format(bytes / kb)
        else -> "$bytes B"
    }
}

/** Transfer rate, e.g. `3.2 MB/s`. Zero collapses to an empty string so callers can hide it. */
fun formatSpeed(bytesPerSecond: Long): String {
    if (bytesPerSecond <= 0) return ""
    val mb = 1024.0 * 1024
    val kb = 1024.0
    return when {
        bytesPerSecond >= mb -> "%.1f MB/s".format(bytesPerSecond / mb)
        bytesPerSecond >= kb -> "%.0f KB/s".format(bytesPerSecond / kb)
        else -> "$bytesPerSecond B/s"
    }
}

private val dateFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

fun formatDate(epochMillis: Long): String =
    if (epochMillis <= 0) "" else dateFormat.format(Date(epochMillis))
