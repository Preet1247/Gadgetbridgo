package dev.wearbridge.app.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.wearbridge.app.AppContainer
import dev.wearbridge.app.WearBridgeApp
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

val LocalSnackbar = staticCompositionLocalOf<SnackbarHostState> { error("No snackbar host") }

fun Context.appContainer(): AppContainer = (applicationContext as WearBridgeApp).container

/** ViewModel backed by the app's object graph. [key] separates instances (e.g. per device). */
@Composable
inline fun <reified VM : ViewModel> appViewModel(key: String? = null, crossinline create: (AppContainer) -> VM): VM {
    val container = LocalContext.current.appContainer()
    return viewModel(key = key) { create(container) }
}

object Format {
    fun relative(epochMs: Long?, now: Long = System.currentTimeMillis()): String {
        if (epochMs == null) return "Never"
        val s = (now - epochMs) / 1000
        return when {
            s < 60 -> "Just now"
            s < 3600 -> "${s / 60} min ago"
            s < 86_400 -> "${s / 3600} h ago"
            s < 7 * 86_400 -> "${s / 86_400} d ago"
            else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                .format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
        }
    }

    fun time(context: Context, hour: Int, minute: Int): String =
        if (DateFormat.is24HourFormat(context)) "%02d:%02d".format(hour, minute)
        else "%d:%02d %s".format(if (hour % 12 == 0) 12 else hour % 12, minute, if (hour < 12) "AM" else "PM")

    fun days(mask: Int): String = when (mask) {
        0 -> "Once"
        0x7F -> "Every day"
        0x1F -> "Weekdays"
        0x60 -> "Weekends"
        else -> DayOfWeek.entries.filter { mask and (1 shl (it.value - 1)) != 0 }
            .joinToString(" ") { it.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
    }

    fun bytes(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> "%.1f KB".format(n / 1024.0)
        else -> "%.1f MB".format(n / (1024.0 * 1024.0))
    }

    fun duration(seconds: Long): String = "%dh %02dm".format(seconds / 3600, (seconds % 3600) / 60)

    fun steps(n: Int): String = "%,d".format(n)
}
