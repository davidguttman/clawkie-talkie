package app.clawkietalkie.ui.driving

import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.clawkietalkie.protocol.RecentSession
import app.clawkietalkie.rtc.RtcSession
import app.clawkietalkie.storage.RecentSessionFavoriteState
import app.clawkietalkie.ui.Hifi
import app.clawkietalkie.ui.PixelKey
import app.clawkietalkie.ui.PixelPicture
import app.clawkietalkie.ui.a
import app.clawkietalkie.voice.DrivingController
import app.clawkietalkie.voice.DrivingState
import app.clawkietalkie.voice.HoldMusic
import app.clawkietalkie.voice.HoldMusicCatalog
import app.clawkietalkie.voice.PttMediaSession
import app.clawkietalkie.voice.playPttPressTone

// Runtime driving surface driven by the daemon-owned state machine.
// Mirror of the web client's `src/screens/Driving.tsx`.

data class DrivingManualReplay(
    val text: String,
    val mode: String,
    val currentBands: () -> DoubleArray?,
    val onSilence: () -> Unit,
)

private val REPLAY_FALLBACK_INTENSITIES = doubleArrayOf(
    0.18, 0.28, 0.44, 0.62, 0.5, 0.34, 0.24,
    0.2, 0.3, 0.48, 0.66, 0.52, 0.36, 0.26,
    0.26, 0.36, 0.52, 0.66, 0.48, 0.3, 0.2,
    0.24, 0.34, 0.5, 0.62, 0.44, 0.28, 0.18,
)

@Composable
fun DrivingScreen(
    controller: DrivingController,
    rtc: RtcSession,
    accent: String = "magenta",
    onReplay: (() -> Unit)? = null,
    canReplay: Boolean = false,
    manualReplay: DrivingManualReplay? = null,
    restoredAssistantText: String? = null,
    onSessions: () -> Unit,
    onSettings: () -> Unit,
    compact: Boolean,
    sessionId: String?,
    favoriteSession: RecentSession? = null,
    debugMode: Boolean = false,
    sttChunkConfig: app.clawkietalkie.voice.SttChunkConfig? = null,
) {
    val accentCfg = Hifi.accents[accent] ?: Hifi.accents.getValue("magenta")
    val loop by controller.state.collectAsState()
    val rtcState by rtc.state.collectAsState()
    val context = LocalContext.current

    var holdMusicMuted by remember { mutableStateOf(HoldMusic.getMuted()) }
    var holdMusicTrack by remember { mutableStateOf(HoldMusic.getCurrentTrack()) }
    DisposableEffect(Unit) {
        val unsubMute = HoldMusic.subscribeMuted { holdMusicMuted = it }
        val unsubTrack = HoldMusic.subscribeCurrentTrack { holdMusicTrack = it }
        onDispose {
            unsubMute()
            unsubTrack()
        }
    }

    val replayActive = manualReplay != null
    val displayState = if (replayActive) DrivingState.AI else loop.state
    val displayTap: () -> Unit = if (replayActive) manualReplay!!.onSilence else controller::tap

    val recentSessions = rtcState.recentSessions
    val activeSession: RecentSessionFavoriteState? = recentSessions.firstOrNull {
        it.session.sessionId == sessionId || it.session.sessionKey == sessionId
    }
    val favoriteSessionTarget = activeSession?.session ?: favoriteSession
    val activeSessionFavorite = activeSession?.favorite == true
    val headerLabel = buildHeaderLabel(activeSession?.session)
    val restoredAssistantPreview = restoredAssistantText?.trim()?.takeIf { it.isNotEmpty() }
        ?: activeSession?.session?.lastAssistantPreview?.trim()?.takeIf { it.isNotEmpty() }
        ?: favoriteSession?.lastAssistantPreview?.trim()?.takeIf { it.isNotEmpty() }
    val restoredLastTurn = if (loop.state == DrivingState.IDLE && restoredAssistantPreview != null) {
        app.clawkietalkie.voice.Turn(app.clawkietalkie.storage.TranscriptRole.ASSISTANT, restoredAssistantPreview)
    } else null

    val displayIntensities = if (replayActive) {
        manualReplay!!.currentBands() ?: REPLAY_FALLBACK_INTENSITIES
    } else loop.intensities

    val preparingMic = displayState == DrivingState.RECORDING && loop.preparingMic
    val isRec = displayState == DrivingState.RECORDING && !preparingMic
    val isAi = displayState == DrivingState.AI
    val isThink = displayState == DrivingState.THINKING

    val stateColor = when {
        isRec -> accentCfg.rec
        isAi -> Hifi.ai
        isThink -> Hifi.think
        else -> Hifi.ink3
    }

    val stateWord = when {
        preparingMic -> "Getting ready"
        isRec -> "Listening"
        isAi -> "Talking"
        isThink -> "Thinking"
        else -> "Tap to talk"
    }
    val btnLabel = when {
        preparingMic -> if (loop.canCancelStart) "TAP TO CANCEL" else "TAP TO STOP"
        isRec -> "TAP TO STOP"
        isAi -> "TAP TO SILENCE"
        isThink -> "THINKING…"
        else -> "TAP TO TALK"
    }

    val caption = if (preparingMic) {
        CaptionData("MIC", Hifi.ink2, "Getting mic ready…", live = false)
    } else pickCaption(
        state = displayState,
        stateColor = stateColor,
        liveText = manualReplay?.text ?: loop.liveText,
        isTranscribing = if (replayActive) false else loop.isTranscribing,
        lastTurn = if (replayActive) null else (loop.lastTurn ?: restoredLastTurn),
        accentRec = accentCfg.rec,
    )

    val showHoldMusicTrack = displayState == DrivingState.THINKING && holdMusicTrack != null
    val trackLabel = holdMusicTrack?.let { HoldMusicCatalog.trackLabel(it) }

    val stateHint = when {
        preparingMic -> if (loop.canCancelStart) "Tap to cancel" else "Tap to send"
        isRec -> "Tap to send" + (loop.activeInput?.let { " · $it" } ?: "")
        isAi -> "Tap to silence"
        showHoldMusicTrack && trackLabel != null -> "♪ $trackLabel"
        isThink -> if (holdMusicMuted) "Tap for music" else "Tap to mute music"
        else -> ""
    }
    // Compact gutter raised from 2 → 8 so the status pill + gear always sit
    // well inside the viewport on narrow phones.
    val sidePad = if (compact) 8.dp else 22.dp
    val showCancel = displayState == DrivingState.RECORDING && loop.canCancelRecording
    val replayEnabled = onReplay != null && canReplay

    val pressFeedback: () -> Unit = {
        // The start tone comes from the first live frame, never from touch-down.
        if (isRec || isAi) playPttPressTone()
        runCatching {
            val vibrator = context.getSystemService(Vibrator::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(18, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(18)
            }
        }
    }

    // Single PTT press action shared by the on-screen button and the
    // Bluetooth headset media button — identical semantics in every state
    // (thinking presses toggle hold-music mute, like the on-screen button).
    val pttPress: () -> Unit = {
        if (displayState == DrivingState.THINKING) {
            HoldMusic.setMuted(!HoldMusic.getMuted())
        } else {
            displayTap()
        }
    }

    // Headset / AirPods stem play-pause acts as a PTT press while this
    // screen is up. The session is scoped to the screen's composition so
    // media buttons return to the previous owner when leaving.
    val headsetPress by rememberUpdatedState<() -> Unit> {
        if (displayState != DrivingState.THINKING) pressFeedback()
        pttPress()
    }
    val replaying by rememberUpdatedState(replayActive)
    DisposableEffect(context, controller) {
        val mediaSession = PttMediaSession(context, isRecording = {
            !replaying && controller.state.value.state == DrivingState.RECORDING
        }) { headsetPress() }
        mediaSession.activate()
        onDispose { mediaSession.release() }
    }

    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    LaunchedEffect(pressed) {
        if (pressed && !isThink) pressFeedback()
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        // The talk key is the biggest thing on the dashboard: about a fifth of the screen.
        val talkKeyHeight = (maxHeight * 0.2f).coerceIn(112.dp, 190.dp)
        val dashboardHeight = talkKeyHeight + 102.dp
        val scene = with(density) {
            remember(constraints.maxWidth, constraints.maxHeight, density, dashboardHeight) {
                layoutScene(constraints.maxWidth, constraints.maxHeight, dashboardHeight.roundToPx())
            }
        }
        fun cells(count: Int) = with(density) { (count * scene.cell).toDp() }

        NightDriveScene(
            layout = scene,
            state = if (preparingMic) DrivingState.IDLE else displayState,
            color = stateColor,
            level = displayIntensities.average().toFloat(),
            muted = holdMusicMuted,
            modifier = Modifier.fillMaxSize(),
        )

        DrivingHeader(
            headerLabel = headerLabel,
            onSettings = onSettings,
            modifier = Modifier.padding(start = sidePad + 6.dp, end = sidePad, top = 6.dp),
        )

        // Caption: fills the sky above Clawkie; long text scrolls inside it.
        Box(
            modifier = Modifier
                .padding(start = sidePad + 6.dp, end = sidePad + 6.dp, top = HEADER_HEIGHT)
                .fillMaxWidth()
                .height((cells(scene.top - 5) - HEADER_HEIGHT).coerceAtLeast(96.dp)),
        ) {
            DrivingCaption(
                caption = caption,
                error = loop.error,
                daemonConnected = loop.daemonConnected,
                hasRtcClient = rtcState.hasClient,
                rtcStatus = rtcState.status,
                canRetryConnection = rtcState.canRetryConnection,
                onRetryConnection = rtc::retryConnection,
                compact = compact,
            )
        }

        if (debugMode) {
            Box(modifier = Modifier.padding(top = HEADER_HEIGHT).background(Hifi.bg)) {
                AudioDebugPanel(
                    compact = compact,
                    state = displayState,
                    rtcStatus = rtcState.status,
                    sttChunkConfig = sttChunkConfig,
                )
            }
        }

        // Dashboard: what a tap does right now, in words you can read at a glance, over three keys.
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .height(dashboardHeight - 14.dp)
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            TalkKey(
                state = if (preparingMic) DrivingState.IDLE else displayState,
                word = stateWord,
                hint = stateHint,
                color = stateColor,
                muted = holdMusicMuted,
                down = pressed || isRec,
                modifier = Modifier.fillMaxWidth().height(talkKeyHeight),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PixelKey(
                    label = if (showCancel) "Cancel" else "Replay",
                    onClick = when {
                        showCancel -> controller::cancelRecording
                        replayEnabled -> onReplay
                        else -> null
                    },
                    modifier = Modifier.weight(1f),
                )
                PixelKey(
                    label = if (activeSessionFavorite) "Starred" else "Star",
                    on = activeSessionFavorite && favoriteSessionTarget != null,
                    onClick = favoriteSessionTarget?.let { target ->
                        { rtc.toggleRecentSessionFavorite(target) }
                    },
                    modifier = Modifier.weight(1f),
                )
                PixelKey(label = "Sessions", onClick = onSessions, modifier = Modifier.weight(1f))
            }
        }

        // Covers the talk key and Clawkie above it: a tap on either works, so you never have to aim while driving.
        Box(
            modifier = Modifier
                .offset(y = cells(scene.top + 6))
                .fillMaxWidth()
                .height(maxHeight - cells(scene.top + 6) - 20.dp - 58.dp - 6.dp)
                .semantics {
                    contentDescription = when {
                        !isThink -> btnLabel
                        holdMusicMuted -> "Unmute hold music"
                        else -> "Mute hold music"
                    }
                    role = Role.Button
                }
                .clickable(interactionSource = interactionSource, indication = null) { pttPress() },
        )
    }
}

/** What a tap does right now, in words and a picture you can read at a glance. Drawn only; the overlay takes the tap. */
@Composable
private fun TalkKey(
    state: DrivingState,
    word: String,
    hint: String,
    color: Color,
    muted: Boolean,
    down: Boolean,
    modifier: Modifier = Modifier,
) {
    val recording = state == DrivingState.RECORDING
    val face = if (recording) color else Color(0xFF4B2F7D)
    val ink = when (state) {
        DrivingState.IDLE -> Color.White
        DrivingState.RECORDING -> Hifi.surface
        else -> color
    }
    Row(
        modifier = modifier
            .drawBehind {
                val edge = 4.dp.toPx()
                val inner = Size(size.width - edge * 2, size.height - edge * 2)
                drawRect(Hifi.bg)
                drawRect(face, Offset(edge, edge), inner)
                if (down) {
                    drawRect(Hifi.bg.copy(alpha = 0.45f), Offset(edge, edge), Size(inner.width, 10.dp.toPx()))
                } else {
                    val lip = 14.dp.toPx()
                    drawRect(Color(0xFF7F5FC0), Offset(edge, edge), Size(inner.width, edge))
                    drawRect(Color(0xFF24114A), Offset(edge, size.height - edge - lip), Size(inner.width, lip))
                }
            }
            .padding(start = 12.dp, end = 12.dp, top = if (down) 10.dp else 0.dp, bottom = if (down) 0.dp else 14.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val picture = when (state) {
            DrivingState.IDLE -> "mic"
            DrivingState.THINKING -> if (muted) "muted" else "note"
            else -> "stop"
        }
        PixelPicture(GLYPHS.getValue(picture), ink, Modifier.size(56.dp))
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = word,
                fontFamily = Hifi.mono,
                fontSize = if (word.length > 11) 26.sp else 32.sp,
                lineHeight = 36.sp,
                fontWeight = FontWeight.Bold,
                color = ink,
                maxLines = 1,
                softWrap = false,
            )
            if (hint.isNotEmpty()) {
                Text(
                    text = hint,
                    fontFamily = Hifi.mono,
                    fontSize = 18.sp,
                    lineHeight = 22.sp,
                    color = if (recording) Hifi.surface else Color(0xFFE8E0F7),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val HEADER_HEIGHT = 58.dp

private fun buildHeaderLabel(activeSession: RecentSession?): String {
    val displayLabel = activeSession?.displayLabel?.trim()?.takeIf { it.isNotEmpty() }
    val agent = activeSession?.agent?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        displayLabel != null && agent != null -> "$agent - $displayLabel"
        displayLabel != null -> displayLabel
        agent != null -> agent
        else -> "VOICE SESSION"
    }
}

@Composable
private fun DrivingHeader(headerLabel: String, onSettings: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = headerLabel,
            fontFamily = Hifi.mono,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = Hifi.ink2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = "Settings" }
                .clickable { onSettings() },
            contentAlignment = Alignment.Center,
        ) {
            PixelPicture(GEAR, Hifi.ink2, Modifier.size(33.dp))
        }
    }
}

private val GEAR = listOf(
    "....###....", ".#.#####.#.", "..#######..", ".#########.", "####...####", "####...####",
    "####...####", ".#########.", "..#######..", ".#.#####.#.", "....###....",
)
