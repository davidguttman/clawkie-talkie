package app.clawkietalkie.ui

import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import app.clawkietalkie.storage.Storage
import app.clawkietalkie.storage.parseIsoTimestamp
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// Local transcript history. Mirror of the web client's History.tsx.

@Composable
fun HistoryScreen(storage: Storage, onBack: () -> Unit, onOpenSession: (String) -> Unit) {
    val sessions = remember { storage.listTranscriptSessions() }

    PeekScreen(title = "History", status = "On this device", onBack = onBack) {
        if (sessions.isEmpty()) item { PeekEmpty("Conversations show up here after Clawkie finishes a reply.") }
        items(sessions, key = { it.id }) { session ->
            PeekRow(
                title = session.preview.removePrefix("AI: ").removePrefix("You: "),
                titleLines = 2,
                onClick = { onOpenSession(session.id) },
                meta = listOf(
                    formatWhen(session.updatedAt),
                    if (session.turnCount == 1) "1 message" else "${session.turnCount} messages",
                ),
            )
        }
    }
}

fun formatWhen(value: String, now: Date = Date()): String {
    val date = parseIsoTimestamp(value) ?: return value
    val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(date)
    val then = Calendar.getInstance().apply { this.time = date }
    val today = Calendar.getInstance().apply { this.time = now }
    val sameYear = then.get(Calendar.YEAR) == today.get(Calendar.YEAR)
    if (sameYear && then.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)) return "Today $time"
    // The year only helps once the month could be mistaken for a recent one.
    val recent = now.time - date.time < 300L * 24 * 60 * 60 * 1000
    return SimpleDateFormat(if (recent) "MMM d" else "MMM d, yyyy", Locale.getDefault()).format(date) + ", $time"
}
