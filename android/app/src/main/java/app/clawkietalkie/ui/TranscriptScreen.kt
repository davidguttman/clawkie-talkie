package app.clawkietalkie.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.clawkietalkie.storage.ExportSettings
import app.clawkietalkie.storage.Settings
import app.clawkietalkie.storage.Storage
import app.clawkietalkie.storage.TranscriptRole
import app.clawkietalkie.storage.TranscriptSession
import app.clawkietalkie.storage.TranscriptTurn
import app.clawkietalkie.storage.exportTranscript

// Saved transcript viewer + export. Mirror of the web client's
// Transcript.tsx; the export downloads become an Android share sheet.

@Composable
fun TranscriptScreen(storage: Storage, sessionId: String?, onBack: () -> Unit, settings: Settings) {
    val session = remember(sessionId) { sessionId?.let { storage.loadTranscriptSession(it) } }
    val context = LocalContext.current
    val turns = session?.turns.orEmpty()

    PeekScreen(
        title = "Transcript",
        status = session?.let { formatWhen(it.updatedAt) },
        onBack = onBack,
        keys = if (session != null && turns.isNotEmpty()) {
            { PixelKey("Export", { shareTranscript(context, session, settings) }, Modifier.weight(1f), go = true) }
        } else null,
    ) {
        if (turns.isEmpty()) item { PeekEmpty("This phone has not saved any messages for this session yet.") }
        items(turns) { turn -> TurnBubble(turn, showTimestamp = settings.timestamps) }
    }
}

@Composable
private fun TurnBubble(turn: TranscriptTurn, showTimestamp: Boolean) {
    val agent = turn.role == TranscriptRole.ASSISTANT
    Column(
        modifier = Modifier
            .padding(start = if (agent) 0.dp else 28.dp, end = if (agent) 28.dp else 0.dp)
            .fillMaxWidth()
            .background(if (agent) Hifi.surface else Hifi.surface2)
            .border(3.dp, Hifi.stroke, RectangleShape)
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (agent) "Agent" else "You",
                fontFamily = Hifi.mono,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = if (agent) Hifi.ai else Color(0xFFFF9ED9),
            )
            if (showTimestamp) Text(formatWhen(turn.createdAt), fontFamily = Hifi.mono, fontSize = 14.sp, color = Hifi.ink3)
            turn.error?.let { Text(it, fontFamily = Hifi.mono, fontSize = 14.sp, color = Hifi.errorRed) }
        }
        SelectionContainer {
            Text(turn.text.ifEmpty { "(no text)" }, fontFamily = Hifi.mono, fontSize = 19.sp, lineHeight = 27.sp, color = Hifi.ink)
        }
    }
}

private fun shareTranscript(
    context: android.content.Context,
    session: TranscriptSession,
    settings: Settings,
) {
    val exported = exportTranscript(session, ExportSettings(settings.format, settings.timestamps))
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = exported.mime
        putExtra(Intent.EXTRA_SUBJECT, exported.filename)
        putExtra(Intent.EXTRA_TEXT, exported.body)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, exported.filename))
    }
}
