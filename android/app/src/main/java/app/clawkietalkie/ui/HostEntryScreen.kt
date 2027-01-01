package app.clawkietalkie.ui

import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.sp

// Host ID entry. The web client receives the host through the page URL —
// the browser's address bar is its host-entry mechanism. Android has no
// address bar, so this screen is the platform translation: it appears on a
// fresh launch with no saved host, and backs the "switch host" affordances
// in the dashboard and settings.

@Composable
fun HostEntryScreen(
    initialValue: String = "",
    onConnect: (String) -> Unit,
    onBack: (() -> Unit)? = null,
) {
    var value by remember { mutableStateOf(initialValue) }
    val trimmed = value.trim()
    val submit = { if (trimmed.isNotEmpty()) onConnect(trimmed) }

    PeekScreen(
        title = "Connect",
        modifier = Modifier.imePadding(),
        tone = PeekTone.BUSY,
        onBack = onBack,
        keys = { PixelKey("Connect", if (trimmed.isNotEmpty()) submit else null, Modifier.weight(1f), go = true) },
    ) {
        item {
            Text(
                "Enter your host ID. It's the DAEMON_PEER_ID the daemon prints when it starts, " +
                    "and the host= value in any voice link OpenClaw gives you.",
                fontFamily = Hifi.mono,
                fontSize = 18.sp,
                lineHeight = 27.sp,
                color = Hifi.ink2,
            )
        }
        item {
            PixelTextField(
                value = value,
                onValueChange = { value = it },
                placeholder = "Host ID",
                label = "Host ID",
                imeAction = ImeAction.Go,
                onSubmit = submit,
            )
        }
    }
}
