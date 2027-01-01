package app.clawkietalkie.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.clawkietalkie.protocol.NewSessionCreateInput
import app.clawkietalkie.protocol.NewSessionDestinationOption
import app.clawkietalkie.protocol.NewSessionDestinationProvider
import app.clawkietalkie.protocol.NewSessionDestinationsCatalog
import app.clawkietalkie.protocol.PhoneToDaemon
import app.clawkietalkie.protocol.RecentSession
import app.clawkietalkie.protocol.decodeRecentSession
import app.clawkietalkie.protocol.webOnlyNewSessionDestinationsCatalog
import app.clawkietalkie.rtc.RecentSessionsSupportStatus
import app.clawkietalkie.rtc.RtcSession
import app.clawkietalkie.rtc.RtcStatus
import kotlinx.coroutines.delay
import java.util.UUID

// Recent-sessions dashboard. Mirror of the web client's Dashboard.tsx.

private const val DASHBOARD_REFRESH_TIMEOUT_MS = 12_000L

private enum class RefreshPhase { IDLE, LOADING, REFRESHING }

@Composable
fun DashboardScreen(
    rtc: RtcSession,
    onSwitchHost: () -> Unit,
    onSelectSession: (RecentSession) -> Unit,
    onNewSessionCreated: (RecentSession) -> Unit,
    onHistory: () -> Unit,
    onSettings: () -> Unit,
) {
    val rtcState by rtc.state.collectAsState()
    var refreshPhase by remember { mutableStateOf(RefreshPhase.IDLE) }
    var refreshRequestId by remember { mutableStateOf(0) }
    var timedOut by remember { mutableStateOf(false) }
    var newSessionOpen by remember { mutableStateOf(false) }

    fun requestSessions(phase: RefreshPhase) {
        refreshPhase = phase
        refreshRequestId += 1
        timedOut = false
        rtc.requestRecentSessions()
    }

    // Request once when the connection opens; the session also subscribes,
    // but this makes the dashboard eager when opened from the launcher.
    LaunchedEffect(rtcState.status) {
        if (rtcState.status == RtcStatus.OPEN &&
            rtcState.recentSessionsSupportStatus != RecentSessionsSupportStatus.UNSUPPORTED
        ) {
            requestSessions(RefreshPhase.LOADING)
        }
    }

    LaunchedEffect(rtcState.status, rtcState.newSessionsSupported) {
        if (rtcState.status == RtcStatus.OPEN && rtcState.newSessionsSupported) {
            rtc.requestNewSessionDestinations()
        }
    }

    LaunchedEffect(rtcState.newSessionsSupported) {
        if (!rtcState.newSessionsSupported) newSessionOpen = false
    }

    LaunchedEffect(rtcState.recentSessionsResponseSeq) {
        if (rtcState.recentSessionsResponseSeq > 0) {
            refreshPhase = RefreshPhase.IDLE
            timedOut = false
        }
    }

    LaunchedEffect(refreshPhase, refreshRequestId) {
        if (refreshPhase == RefreshPhase.IDLE) return@LaunchedEffect
        delay(DASHBOARD_REFRESH_TIMEOUT_MS)
        if (refreshPhase != RefreshPhase.IDLE) {
            refreshPhase = RefreshPhase.IDLE
            timedOut = true
        }
    }

    val waiting = refreshPhase != RefreshPhase.IDLE
    val connectionLabel = formatConnectionLabel(rtcState.status)
    val supportStatus = rtcState.recentSessionsSupportStatus
    val hasResponse = rtcState.recentSessions.isNotEmpty() || rtcState.recentSessionsGeneratedAt != null
    val showUnsupported = supportStatus == RecentSessionsSupportStatus.UNSUPPORTED && !hasResponse
    val showTimedOut = timedOut && !hasResponse
    val rendezvousDetail = formatDaemonRendezvousDetail(rtcState.detail)
    val showError = rendezvousDetail != null && rtcState.status != RtcStatus.OPEN

    if (newSessionOpen) {
        NewSessionPanel(
            rtc = rtc,
            catalog = rtcState.newSessionDestinationsCatalog,
            loadingDestinations = rtcState.newSessionDestinationsCatalog == null,
            onClose = { newSessionOpen = false },
            onCreated = onNewSessionCreated,
        )
        return
    }

    PeekScreen(
        title = "Sessions",
        status = connectionLabel,
        tone = when (rtcState.status) {
            RtcStatus.OPEN -> PeekTone.OK
            RtcStatus.ERROR, RtcStatus.CLOSED -> PeekTone.BAD
            else -> PeekTone.BUSY
        },
        keys = {
            if (rtcState.newSessionsSupported) {
                PixelKey(
                    label = "New",
                    onClick = {
                        newSessionOpen = true
                        rtc.requestNewSessionDestinations()
                    },
                    modifier = Modifier.weight(1f),
                    go = true,
                )
            }
            PixelKey("History", onHistory, Modifier.weight(1f))
            PixelKey("Settings", onSettings, Modifier.weight(1f))
        },
    ) {
        if (showError && rendezvousDetail != null) item { PeekNotice(rendezvousDetail, error = true) }
        if (showTimedOut) item { PeekNotice("No recent-session response yet. The daemon may still be starting.", error = false) }
        if (showUnsupported) item { PeekNotice("This daemon does not support host dashboard session discovery.", error = false) }
        if (rtcState.canRetryConnection) {
            item { PixelKey("Reconnect", { rtc.retryConnection() }, Modifier.fillMaxWidth(), go = true) }
        }
        if (rtcState.recentSessions.isEmpty()) {
            item {
                PeekEmpty(
                    when {
                        showUnsupported -> "Session discovery is unavailable for this daemon."
                        waiting || supportStatus == RecentSessionsSupportStatus.PROBING -> "Loading recent sessions…"
                        rtcState.status == RtcStatus.OPEN ->
                            "No recent sessions yet. Start or resume an OpenClaw conversation, then refresh."
                        else -> "Connecting to the daemon before loading sessions…"
                    },
                )
            }
        }
        items(rtcState.recentSessions, key = { "${it.session.sessionKey}:${it.session.sessionId}" }) { row ->
            val session = row.session
            PeekRow(
                title = session.displayLabel,
                onClick = { onSelectSession(session) },
                star = row.favorite,
                meta = listOfNotNull(
                    session.agent.ifEmpty { "unknown" },
                    session.channel,
                    session.lastActivity?.let { formatRelativeActivity(it) },
                ),
                text = formatSessionPreview(session),
            )
        }
        item {
            // The web switches hosts by opening another link; here it is always within reach, connected or not.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                if (rtcState.status == RtcStatus.OPEN) {
                    QuietLink(
                        label = if (waiting) "Refreshing…" else "Refresh",
                        onClick = if (waiting) null else ({ requestSessions(RefreshPhase.REFRESHING) }),
                    )
                }
                QuietLink("Switch host", onSwitchHost)
            }
        }
    }
}

private const val NEW_SESSION_CREATE_TIMEOUT_MS = 15_000L

@Composable
private fun NewSessionPanel(
    rtc: RtcSession,
    catalog: NewSessionDestinationsCatalog?,
    loadingDestinations: Boolean,
    onClose: () -> Unit,
    onCreated: (RecentSession) -> Unit,
) {
    var providerId by remember { mutableStateOf<String?>(null) }
    var destinationQuery by remember { mutableStateOf("") }
    var createRequestId by remember { mutableStateOf<String?>(null) }
    var createError by remember { mutableStateOf<String?>(null) }
    val effectiveCatalog = catalog ?: webOnlyNewSessionDestinationsCatalog()
    val providers = selectableNewSessionProviders(effectiveCatalog)
    val activeProvider = providerId?.let { id -> providers.firstOrNull { it.id == id } }
    val filteredDestinationGroups = activeProvider?.let { provider ->
        groupNewSessionDestinations(filterNewSessionDestinations(provider.destinations, destinationQuery))
    }.orEmpty()
    val filteredDestinationCount = filteredDestinationGroups.sumOf { it.destinations.size }
    val creating = createRequestId != null

    fun startCreate(provider: NewSessionDestinationProvider, destination: NewSessionDestinationOption? = null) {
        if (creating) return
        val requestId = UUID.randomUUID().toString()
        createRequestId = requestId
        createError = null
        rtc.sendControl(
            PhoneToDaemon.sessionsCreateRequest(
                NewSessionCreateInput(
                    requestId = requestId,
                    providerId = provider.id,
                    target = destination?.target,
                    accountId = destination?.accountId,
                ),
            ),
        )
    }

    DisposableEffect(rtc, createRequestId) {
        val off = rtc.addControlListener { msg ->
            val currentRequestId = createRequestId ?: return@addControlListener
            when (msg.t) {
                "sessions.created" -> {
                    if (msg.string("requestId") != currentRequestId) return@addControlListener
                    val session = msg.obj("session")?.let { decodeRecentSession(it) } ?: return@addControlListener
                    createRequestId = null
                    createError = null
                    onCreated(session)
                }
                "sessions.create.error" -> {
                    if (msg.string("requestId") != currentRequestId) return@addControlListener
                    createRequestId = null
                    createError = newSessionCreateErrorCopy(msg.string("message"))
                }
            }
        }
        onDispose { off() }
    }

    LaunchedEffect(createRequestId) {
        val requestId = createRequestId ?: return@LaunchedEffect
        delay(NEW_SESSION_CREATE_TIMEOUT_MS)
        if (createRequestId == requestId) {
            createRequestId = null
            createError = newSessionCreateErrorCopy("new_session_timeout")
        }
    }

    val back = {
        if (activeProvider == null) {
            onClose()
        } else {
            providerId = null
            destinationQuery = ""
        }
    }
    BackHandler(enabled = !creating) { back() }

    PeekScreen(
        title = activeProvider?.label ?: "New session",
        modifier = Modifier.imePadding(),
        status = if (creating) "Creating session…" else null,
        tone = if (createError != null) PeekTone.BAD else if (creating) PeekTone.BUSY else PeekTone.OK,
        onBack = if (creating) null else back,
    ) {
        createError?.let { item { PeekNotice(it, error = true) } }
        if (creating) return@PeekScreen

        if (activeProvider == null) {
            items(providers, key = { it.id }) { provider ->
                PeekRow(
                    title = provider.label,
                    onClick = {
                        if (provider.kind == "local") {
                            startCreate(provider)
                        } else {
                            providerId = provider.id
                            destinationQuery = ""
                        }
                    },
                    text = if (provider.kind == "local") {
                        "Voice only. Replies stay in the app."
                    } else {
                        "${provider.destinations.size} channel${if (provider.destinations.size == 1) "" else "s"}"
                    },
                )
            }
            if (loadingDestinations) item { PeekEmpty("Loading chat destinations in the background…") }
            return@PeekScreen
        }

        item(key = "search") {
            PixelTextField(
                value = destinationQuery,
                onValueChange = { destinationQuery = it },
                placeholder = "Search",
                label = "Search destinations",
                imeAction = ImeAction.Search,
            )
        }
        newSessionDestinationsEmptyCopy(
            totalDestinationCount = activeProvider.destinations.size,
            filteredDestinationCount = filteredDestinationCount,
        )?.let { copy -> item(key = "empty-copy") { PeekEmpty(copy) } }
        for (group in filteredDestinationGroups) {
            group.group?.let { name ->
                item(key = "group:$name") {
                    Text(
                        name,
                        fontFamily = Hifi.mono,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = Hifi.ink2,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
            items(group.destinations, key = { "${it.id}:${it.target}:${it.accountId.orEmpty()}" }) { destination ->
                PeekRow(title = destination.label, onClick = { startCreate(activeProvider, destination) })
            }
        }
    }
}

@Composable
internal fun PixelTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    label: String,
    imeAction: ImeAction,
    onSubmit: () -> Unit = {},
) {
    val style = TextStyle(fontFamily = Hifi.mono, fontSize = 19.sp, color = Color(0xFF261642))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White)
            .border(3.dp, Hifi.strokeStrong, RectangleShape)
            .padding(horizontal = 14.dp, vertical = 15.dp),
    ) {
        if (value.isEmpty()) Text(placeholder, style = style.copy(color = Color(0xFF75688F)), maxLines = 1)
        BasicTextField(
            value = value,
            onValueChange = { onValueChange(it.replace("\n", "")) },
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(Color(0xFF261642)),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                imeAction = imeAction,
            ),
            keyboardActions = KeyboardActions(onGo = { onSubmit() }),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        )
    }
}

private fun newSessionCreateErrorCopy(code: String?): String = when (code) {
    "new_session_destination_unsupported" -> "The daemon cannot create sessions for that destination."
    "invalid_new_session_request", "invalid_new_session_target", "invalid_new_session_agent", "invalid_new_session_account" ->
        "The daemon rejected the new-session request."
    "discord_thread_create_failed" -> "The daemon could not create the Discord thread."
    "discord_thread_id_unresolved" -> "Discord did not return a usable thread id."
    "slack_thread_create_failed" -> "The daemon could not start the Slack thread."
    "slack_thread_ts_unresolved" -> "Slack did not return a usable thread timestamp."
    "new_session_timeout" -> "No response from the daemon. Try again."
    null, "" -> "Session creation failed."
    else -> "Session creation failed: $code"
}

private fun formatSessionPreview(session: RecentSession): String? {
    session.lastAssistantPreview?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val latest = session.lastMessagePreview?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val role = session.lastMessageRole?.trim()?.lowercase()
    return if (role.isNullOrEmpty() || role == "assistant") "Latest: $latest" else "Latest $role: $latest"
}

private fun formatConnectionLabel(status: RtcStatus): String = when (status) {
    RtcStatus.OPEN -> "Connected"
    RtcStatus.CONNECTING -> "Connecting…"
    RtcStatus.ERROR -> "Can’t connect"
    RtcStatus.CLOSED -> "Disconnected"
    else -> "Waiting…"
}

private fun formatDaemonRendezvousDetail(detail: String?): String? {
    if (detail == null || detail == "session_replaced") return null
    if (detail == "unsupported_daemon_protocol") {
        return "Daemon protocol/capability mismatch. Update the installed daemon."
    }
    return "Daemon rendezvous error: $detail"
}

fun formatRelativeActivity(value: String, now: Long = System.currentTimeMillis()): String {
    val ts = app.clawkietalkie.storage.parseIsoTimestamp(value)?.time ?: return value
    val elapsedMinutes = ((now - ts).coerceAtLeast(0)) / 60_000
    if (elapsedMinutes < 1) return "just now"
    if (elapsedMinutes < 60) return "${elapsedMinutes}m ago"
    val elapsedHours = elapsedMinutes / 60
    if (elapsedHours < 24) return "${elapsedHours}h ago"
    return "${elapsedHours / 24}d ago"
}
