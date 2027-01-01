package app.clawkietalkie.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.clawkietalkie.voice.AudioChoice
import app.clawkietalkie.voice.AudioRoutes

private const val AUTOMATIC = "Android Automatic"

@Composable
internal fun AudioDeviceSettings() {
    val state by AudioRoutes.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { AudioRoutes.refresh() }

    SettingsSection(title = "Audio devices") {
        PriorityEditor(
            title = "Microphone priority",
            order = state.microphones,
            available = state.availableMicrophones,
            save = AudioRoutes::setMicrophones,
            needsPermission = state.needsBluetoothPermission,
        ) {
            if (Build.VERSION.SDK_INT >= 31 && state.needsBluetoothPermission) {
                BluetoothPermissionAction()
            }
            if (state.microphones.any { it.bluetooth }) {
                Text(
                    "A Bluetooth microphone may also switch playback to the headset.",
                    fontFamily = Hifi.sans, fontSize = 15.sp, color = Hifi.ink2,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
        RowDivider()
        PriorityEditor(
            title = "Output priority",
            order = state.outputs,
            available = state.availableOutputs,
            save = AudioRoutes::setOutputs,
        )
    }
}

@Composable
private fun PriorityEditor(
    title: String,
    order: List<AudioChoice>,
    available: List<AudioChoice>,
    save: (List<AudioChoice>) -> Unit,
    needsPermission: Boolean = false,
    extra: @Composable () -> Unit = {},
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val connected = available.associateBy { it.key }
    fun name(choice: AudioChoice) = connected[choice.key]?.label ?: choice.label
    fun status(choice: AudioChoice) = when {
        needsPermission && choice.bluetooth -> "Needs Nearby devices permission"
        choice.key !in connected -> "Not connected"
        else -> null
    }

    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(role = Role.Button) { expanded = !expanded }
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 18.sp, color = Hifi.ink, fontFamily = Hifi.sans)
            if (!expanded) {
                Text(
                    order.joinToString(" → ") { choice ->
                        if (status(choice) == null) name(choice) else "${name(choice)} (unavailable)"
                    }.ifEmpty { AUTOMATIC },
                    fontSize = 15.sp, color = Hifi.ink2, fontFamily = Hifi.sans,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            if (expanded) "▲" else "▼",
            fontSize = 16.sp, color = Hifi.ink3,
            modifier = Modifier.padding(start = 8.dp).clearAndSetSemantics {},
        )
    }
    if (!expanded) return

    order.forEachIndexed { index, choice ->
        key(choice.key) {
            val label = name(choice)
            fun move(to: Int) = save(order.toMutableList().apply { add(to, removeAt(index)) })
            RowDivider()
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Rank(index)
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(label, fontSize = 18.sp, color = Hifi.ink, fontFamily = Hifi.sans)
                    status(choice)?.let {
                        Text(it, fontSize = 15.sp, color = Hifi.ink3, fontFamily = Hifi.sans)
                    }
                }
                if (order.size > 1) {
                    PriorityButton("↑", "Move $label up", index > 0) { move(index - 1) }
                    PriorityButton("↓", "Move $label down", index < order.lastIndex) { move(index + 1) }
                }
                PriorityButton("×", "Remove $label") { save(order - choice) }
            }
        }
    }
    RowDivider()
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Rank(order.size)
        Text(AUTOMATIC, fontSize = 18.sp, color = Hifi.ink2, fontFamily = Hifi.sans)
    }
    available.filter { option -> order.none { it.key == option.key } }.forEach { option ->
        DeviceAction("Add ${option.label}") { save(order + option) }
    }
    extra()
}

@Composable
private fun Rank(index: Int) {
    Text(
        "${index + 1}.",
        modifier = Modifier.widthIn(min = 32.dp),
        fontSize = 15.sp, color = Hifi.ink2, fontFamily = Hifi.mono,
    )
}

@Composable
private fun PriorityButton(glyph: String, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Text(
            glyph, fontSize = 24.sp, color = if (enabled) Hifi.ink else Hifi.ink4,
            modifier = Modifier.clearAndSetSemantics { contentDescription = label },
        )
    }
}

@Composable
private fun DeviceAction(label: String, onClick: () -> Unit) {
    RowDivider()
    Row(
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 18.sp, color = Hifi.ai, lineHeight = 23.sp, fontFamily = Hifi.sans)
    }
}

@androidx.annotation.RequiresApi(31)
@Composable
private fun BluetoothPermissionAction() {
    val context = LocalContext.current
    var denied by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        AudioRoutes.refresh()
    }
    if (denied) {
        DeviceAction("Allow Nearby devices in Settings") {
            val uri = Uri.fromParts("package", context.packageName, null)
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
        }
    } else {
        DeviceAction("Show Bluetooth microphones") { permission.launch(Manifest.permission.BLUETOOTH_CONNECT) }
    }
}
