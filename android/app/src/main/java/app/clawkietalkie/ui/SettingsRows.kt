package app.clawkietalkie.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Settings building blocks. Mirror of the row components in the web client's Settings.tsx.

@Composable
fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Column(modifier = Modifier.padding(bottom = 14.dp)) {
        Text(
            title,
            fontFamily = Hifi.mono,
            fontSize = 21.sp,
            color = Hifi.ink,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 8.dp).semantics { heading() },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Hifi.surface)
                .border(3.dp, Hifi.stroke, RectangleShape)
                // The last row's divider tucks under the frame.
                .padding(start = 3.dp, end = 3.dp, top = 3.dp, bottom = 1.dp),
        ) { content() }
    }
}

@Composable
fun RowDivider() {
    Box(Modifier.fillMaxWidth().height(2.dp).background(Hifi.stroke))
}

@Composable
private fun SettingLabel(label: String, modifier: Modifier = Modifier, sub: String? = null) {
    Column(modifier) {
        Text(label, fontFamily = Hifi.mono, fontSize = 18.sp, lineHeight = 23.sp, color = Hifi.ink)
        if (sub != null) {
            Text(
                sub,
                fontFamily = Hifi.mono,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                color = Hifi.ink3,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
    }
}

@Composable
private fun SettingRow(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
    RowDivider()
}

@Composable
fun ToggleRow(
    label: String,
    sub: String? = null,
    value: Boolean,
    setValue: (Boolean) -> Unit,
) {
    SettingRow(Modifier.toggleable(value = value, role = Role.Switch, onValueChange = setValue)) {
        SettingLabel(label, Modifier.weight(1f), sub)
        Box(
            Modifier.size(width = 72.dp, height = 44.dp).drawBehind {
                val edge = 3.dp.toPx()
                val knob = Size(30.dp.toPx(), size.height - edge * 2)
                val x = if (value) size.width - edge - knob.width else edge
                drawRect(Hifi.bg)
                drawRect(
                    if (value) Color(0xFFFF6EC7) else Hifi.stroke,
                    Offset(edge, edge),
                    Size(size.width - edge * 2, size.height - edge * 2),
                )
                drawRect(if (value) Color.White else Hifi.ink3, Offset(x, edge), knob)
                val lip = 5.dp.toPx()
                drawRect(if (value) Hifi.ink2 else Hifi.strokeStrong, Offset(x, edge + knob.height - lip), Size(knob.width, lip))
            },
        )
    }
}

@Composable
fun SelectRow(
    label: String,
    value: String,
    setValue: (String) -> Unit,
    options: List<SelectOption>,
    disabled: Boolean = false,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.find { it.id == value }?.label
        ?: options.firstOrNull()?.label
        ?: ""
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 14.dp)) {
        SettingLabel(label, Modifier.padding(bottom = 8.dp))
        Box {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .background(Hifi.surface2)
                    .border(3.dp, if (disabled) Hifi.stroke else Hifi.strokeStrong, RectangleShape)
                    .clickable(enabled = !disabled, role = Role.DropdownList) { expanded = true }
                    .semantics { contentDescription = "$label, $selectedLabel" }
                    .padding(horizontal = 13.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val color = if (disabled) Hifi.ink3 else Hifi.ink
                Text(
                    selectedLabel,
                    fontFamily = Hifi.mono,
                    fontSize = 18.sp,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text("▼", fontSize = 14.sp, color = color)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                containerColor = Hifi.surface2,
                shape = RectangleShape,
            ) {
                for (option in options) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                option.label,
                                fontFamily = Hifi.mono,
                                fontSize = 18.sp,
                                color = when {
                                    option.disabled -> Hifi.ink4
                                    option.id == value -> Hifi.think
                                    else -> Hifi.ink
                                },
                            )
                        },
                        enabled = !option.disabled,
                        onClick = {
                            expanded = false
                            setValue(option.id)
                        },
                    )
                }
            }
        }
    }
    RowDivider()
}

@Composable
fun SegmentedRow(
    label: String,
    value: String,
    setValue: (String) -> Unit,
    options: List<SelectOption>,
) {
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 14.dp)) {
        SettingLabel(label, Modifier.padding(bottom = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in options) {
                val on = option.id == value
                PixelKey(
                    label = option.label,
                    onClick = { setValue(option.id) },
                    modifier = Modifier.weight(1f).semantics { stateDescription = if (on) "Selected" else "Not selected" },
                    on = on,
                )
            }
        }
    }
    RowDivider()
}

@Composable
fun ButtonRow(label: String, buttonLabel: String, onClick: () -> Unit, disabled: Boolean = false) {
    SettingRow {
        SettingLabel(label, Modifier.weight(1f))
        PixelKey(buttonLabel, if (disabled) null else onClick, Modifier.widthIn(min = 92.dp))
    }
}

@Composable
fun StatusRow(text: String, onRefresh: (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, fontFamily = Hifi.mono, fontSize = 15.sp, lineHeight = 20.sp, color = Hifi.ink3, modifier = Modifier.weight(1f))
        if (onRefresh != null) QuietLink("Refresh", onRefresh)
    }
    RowDivider()
}

@Composable
fun TechnicalRow(label: String, value: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingLabel(label)
            Text(value, fontFamily = Hifi.mono, fontSize = 15.sp, lineHeight = 20.sp, color = Hifi.ink3)
        }
        if (actionLabel != null && onAction != null) QuietLink(actionLabel, onAction)
    }
    RowDivider()
}

@Composable
fun SongsSubCategory(
    trackLabels: List<Pair<String, String>>,
    disabledTrackIds: List<String>,
    onToggle: (String, Boolean) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val enabled = trackLabels.count { (id, _) -> id !in disabledTrackIds }
    SettingRow(
        Modifier
            .clickable(role = Role.Button) { open = !open }
            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" },
    ) {
        SettingLabel("Songs", Modifier.weight(1f))
        Text(
            (if (enabled == 0) "None" else "$enabled of ${trackLabels.size}") + if (open) " ▲" else " ▼",
            fontFamily = Hifi.mono,
            fontSize = 16.sp,
            color = Hifi.ink2,
        )
    }
    if (!open) return
    for ((id, label) in trackLabels) {
        ToggleRow(label = label, value = id !in disabledTrackIds, setValue = { onToggle(id, it) })
    }
}
