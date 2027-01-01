package app.clawkietalkie.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.clawkietalkie.ui.driving.NightDriveScene
import app.clawkietalkie.ui.driving.layoutScene
import app.clawkietalkie.voice.DrivingState

// Invalid handoff and runtime failure states. Mirror of the web client's
// ErrorScreen.tsx (six error kinds, three tone categories).

enum class ErrorKind { MIC_DENIED, OFFLINE, STT_FAILED, TTS_FAILED, BAD_SESSION, REPLACED }

private enum class ErrorTone { BLOCKED, DEGRADED, INFO }

private enum class PrimaryAction { RETRY, BACK, DISMISS }

private class ErrorDef(
    val tone: ErrorTone,
    val headline: String,
    val body: String,
    val detail: String? = null,
    val primaryLabel: String,
    val primaryAction: PrimaryAction,
    val secondaryLabel: String? = null,
)

private fun errorDef(kind: ErrorKind): ErrorDef = when (kind) {
    ErrorKind.MIC_DENIED -> ErrorDef(
        tone = ErrorTone.BLOCKED,
        headline = "Can't hear you",
        body = "Clawkie-Talkie needs microphone access. Enable it in Settings, then come back.",
        primaryLabel = "Open settings",
        primaryAction = PrimaryAction.DISMISS,
        secondaryLabel = "Not now",
    )
    ErrorKind.OFFLINE -> ErrorDef(
        tone = ErrorTone.DEGRADED,
        headline = "No connection",
        body = "We saved what you said. As soon as you're back online, the AI will reply.",
        primaryLabel = "Try again",
        primaryAction = PrimaryAction.RETRY,
    )
    ErrorKind.STT_FAILED -> ErrorDef(
        tone = ErrorTone.DEGRADED,
        headline = "Couldn't catch that",
        body = "Say it again — try to speak closer to the mic and cut engine noise if you can.",
        detail = "STT error · 504",
        primaryLabel = "Try again",
        primaryAction = PrimaryAction.RETRY,
        secondaryLabel = "Cancel",
    )
    ErrorKind.TTS_FAILED -> ErrorDef(
        tone = ErrorTone.INFO,
        headline = "Can't play audio",
        body = "Your reply is ready — it's in the transcript. Audio playback hit an error; the text is all saved.",
        primaryLabel = "Read it",
        primaryAction = PrimaryAction.DISMISS,
        secondaryLabel = "Dismiss",
    )
    ErrorKind.BAD_SESSION -> ErrorDef(
        tone = ErrorTone.BLOCKED,
        headline = "Clawkie-Talkie can’t join this session",
        body = "The handoff details are missing or unavailable. Go back to your chat and open the voice link again.",
        primaryLabel = "Got it",
        primaryAction = PrimaryAction.DISMISS,
    )
    ErrorKind.REPLACED -> ErrorDef(
        tone = ErrorTone.BLOCKED,
        headline = "Opened on another phone",
        body = "This phone was disconnected because a newer phone joined the same Clawkie-Talkie session.",
        primaryLabel = "Reload",
        primaryAction = PrimaryAction.RETRY,
    )
}

@Composable
fun ErrorScreen(
    kind: ErrorKind,
    onDismiss: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
) {
    val def = errorDef(kind)
    val toneColor = when (def.tone) {
        ErrorTone.BLOCKED -> Hifi.errorRed
        ErrorTone.DEGRADED -> Hifi.think
        ErrorTone.INFO -> Hifi.ink2
    }
    val primary = when (def.primaryAction) {
        PrimaryAction.RETRY -> onRetry
        PrimaryAction.BACK -> onBack
        PrimaryAction.DISMISS -> onDismiss
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Hifi.bg)) {
        val density = LocalDensity.current
        val scene = with(density) {
            remember(constraints.maxWidth, constraints.maxHeight, density) {
                layoutScene(constraints.maxWidth, constraints.maxHeight, 104.dp.roundToPx())
            }
        }
        NightDriveScene(
            layout = scene,
            state = DrivingState.IDLE,
            color = toneColor,
            level = 0f,
            muted = false,
            modifier = Modifier.fillMaxSize(),
            trouble = true,
        )
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .heightIn(max = with(density) { ((scene.top - 1) * scene.cell).toDp() }.coerceAtLeast(140.dp))
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(def.headline, fontFamily = Hifi.mono, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, color = toneColor)
            Text(def.body, fontFamily = Hifi.mono, fontSize = 18.sp, lineHeight = 26.sp, color = Hifi.ink)
            if (def.detail != null) Text(def.detail, fontFamily = Hifi.mono, fontSize = 15.sp, color = Hifi.ink3)
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (def.secondaryLabel != null) PixelKey(def.secondaryLabel, onDismiss, Modifier.weight(1f))
            PixelKey(def.primaryLabel, primary, Modifier.weight(1f), go = true)
        }
    }
}
