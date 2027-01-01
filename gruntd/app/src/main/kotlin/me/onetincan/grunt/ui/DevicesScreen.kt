package me.onetincan.grunt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.onetincan.grunt.data.Device
import me.onetincan.grunt.data.DeviceState

/**
 * This phone as an authenticator, then the laptops it serves.
 *
 * The panel comes first because of what a user is doing when they open this
 * tab: the laptop in front of them will not authenticate, and they need the
 * address to point it at. That address is a property of the phone, not of any
 * one laptop, and it used to be buried two levels down inside a per-device log
 * screen.
 *
 * The device list is secondary by design. For the common single-laptop setup it
 * is a list of one whose contents the user already knows.
 */
@Composable
fun DevicesScreen(
    vm: GruntViewModel,
    listenerAddress: String?,
    listenerPort: Int,
    inboundCount: Long,
    lastInboundAt: Long?,
) {
    val t = LocalGruntTokens.current
    val devices by vm.settings.devices.collectAsState()
    val selectedId by vm.selectedDeviceId.collectAsState()
    val probing by vm.probing.collectAsState()
    val mode by vm.settings.approvalMode.collectAsState()
    val status by vm.serverStatus.collectAsState()
    val clipboard = LocalClipboardManager.current

    var showAdd by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<Device?>(null) }
    var copied by remember { mutableStateOf(false) }

    val endpoint = listenerAddress?.let { "http://$it:$listenerPort" }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(t.s4)
            .imePadding(),
    ) {
        // ------------------------------------------------------ this phone
        //
        // The one block to read when the laptop will not authenticate. It
        // answers: is this phone serving, where, and does it ask before signing.
        SectionHeader("This phone")
        VSpace(3)
        Panel {
            Column(Modifier.padding(t.s3)) {
                // The address gets its own full-width line rather than a
                // LabeledRow. In a labelled row it shares the width with its
                // label and wraps mid-octet, which is the worst possible place
                // to break: the user is copying this by eye while typing it on
                // another machine.
                Label("Serving at")
                VSpace(1)
                SelectionContainer {
                    Text(
                        endpoint ?: "not listening",
                        color = t.ink,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (endpoint != null) {
                    VSpace(2)
                    SecondaryButton(
                        if (copied) "Copied" else "Copy address",
                        onClick = {
                            clipboard.setText(AnnotatedString(endpoint))
                            copied = true
                        },
                    )
                }

                VSpace(3)
                Rule()
                VSpace(3)

                // "Last request" rather than a bare count: a number with no time
                // attached cannot tell a working setup from one that stopped
                // answering last week.
                LabeledRow("Approval", mode.label)
                VSpace(2)
                LabeledRow(
                    "Last request",
                    when {
                        inboundCount == 0L -> "never"
                        lastInboundAt == null -> "$inboundCount total"
                        else -> "${relativeAge(lastInboundAt!!)} · $inboundCount total"
                    },
                )
                VSpace(2)
                LabeledRow("Service", status, last = true)
            }
        }

        VSpace(4)

        SectionHeader(
            "Devices",
            trailing = {
                IconButton(onClick = { showAdd = true }) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = "Add a device",
                        tint = t.accent,
                        modifier = Modifier.size(24.dp),
                    )
                }
            },
        )
        VSpace(3)

        if (devices.isEmpty()) {
            Notice(
                "No devices saved. Add your laptop's tailnet address, then run the " +
                    "installer on it.",
                color = t.muted,
            )
        }

        devices.forEach { device ->
            DeviceCard(
                device = device,
                selected = device.id == (selectedId ?: devices.firstOrNull()?.id),
                probing = probing == device.id,
                onSelect = { vm.selectDevice(device.id) },
                onCheck = { vm.selectDevice(device.id); vm.checkConnection(device) },
                onOpenLog = { vm.openDeviceLog(device.id) },
                onDelete = { pendingDelete = device },
            )
            VSpace(3)
        }
    }

    if (showAdd) {
        AddDeviceDialog(
            onDismiss = { showAdd = false },
            onAdd = { host, port, name ->
                val device = vm.addDevice(host, port, name)
                showAdd = false
                vm.checkConnection(device)
            },
        )
    }

    pendingDelete?.let { device ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remove ${device.name}?", color = t.ink) },
            text = {
                Text(
                    "This only forgets the address. Passkeys stored on this phone " +
                        "are not deleted.",
                    color = t.inkSoft,
                    fontSize = 15.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.removeDevice(device.id)
                    pendingDelete = null
                }) { Text("Remove", color = t.danger) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel", color = t.muted) }
            },
            containerColor = t.surface,
        )
    }
}

/**
 * A saved device.
 *
 * The header row is the link state: a dot, the name, and the endpoint. The
 * endpoint is tappable to copy, because typing a tailnet address on a phone is
 * the single most annoying part of setting this up.
 */
@Composable
private fun DeviceCard(
    device: Device,
    selected: Boolean,
    probing: Boolean,
    onSelect: () -> Unit,
    onCheck: () -> Unit,
    onOpenLog: () -> Unit,
    onDelete: () -> Unit,
) {
    val t = LocalGruntTokens.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    // Tapping a card makes it the default, which is what a card tap means on
    // Android. It used to do nothing, and "Use as default" was a conditional
    // button that never appeared with a single device, which is the only case
    // this app has.
    Panel(onClick = onSelect) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StateDot(device.state, probing)
                Spacer(Modifier.width(t.s3))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            device.name,
                            color = t.ink,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (selected) {
                            Spacer(Modifier.width(t.s2))
                            Pill("Default", t.accent)
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        device.state.label(),
                        color = device.state.colour(t),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Filled.DeleteOutline,
                        contentDescription = "Remove",
                        tint = t.muted,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            VSpace(2)
            Rule()

            // Copy-on-tap. A trailing icon makes the affordance obvious; the
            // whole row is the target so a slightly-off tap still works.
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(t.radius))
                    .clickable {
                        clipboard.setText(AnnotatedString(device.endpoint))
                        copied = true
                    }
                    .padding(vertical = t.s3),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (copied) "Copied" else "Endpoint",
                        color = if (copied) t.ok else t.inkSoft,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        device.endpoint,
                        color = if (copied) t.ok else t.ink,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                Icon(
                    Icons.Filled.ContentCopy,
                    contentDescription = null,
                    tint = if (copied) t.ok else t.muted,
                    modifier = Modifier.size(20.dp),
                )
            }

            Rule()

            if (device.lastCheckedAt != null) {
                Spacer(Modifier.height(t.s2))
                Text(
                    "Last checked ${relativeAge(device.lastCheckedAt)}" +
                        (device.lastRttMs?.let { ", $it ms" } ?: ""),
                    color = t.muted,
                    fontSize = 13.sp,
                )
            }

            VSpace(3)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(t.s2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SecondaryButton(
                    text = if (probing) "Testing…" else "Test connection",
                    enabled = !probing,
                    onClick = onCheck,
                )
                Spacer(Modifier.weight(1f))
                // The log is this device's detail view, so it is a chevron
                // rather than a third button competing with the other two.
                Text(
                    "Details  ›",
                    color = t.accent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onOpenLog)
                        .padding(horizontal = t.s3, vertical = t.s2),
                )
            }
        }
    }
}

/**
 * The one bit of state a row carries.
 *
 * Five states collapse to four colours: online, remembered (a normal sleeping
 * laptop), misconfigured, and unknown. Remembered is deliberately a muted grey
 * rather than an error colour, because it is not a failure.
 */
@Composable
private fun StateDot(state: DeviceState, probing: Boolean) {
    val t = LocalGruntTokens.current
    val colour = if (probing) t.warn else state.colour(t)
    Box(
        Modifier
            .size(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(colour),
    )
}

private fun DeviceState.colour(t: GruntTokens): Color = when (this) {
    DeviceState.ONLINE -> t.ok
    DeviceState.CHECKING -> t.warn
    DeviceState.REMEMBERED -> t.muted
    DeviceState.MISCONFIGURED -> t.danger
    DeviceState.UNKNOWN -> t.line
}

/**
 * The state in words.
 *
 * "Remembered" rather than "offline": a laptop that is asleep has not failed,
 * and saying so stops the user hunting for a problem.
 */
private fun DeviceState.label(): String = when (this) {
    DeviceState.ONLINE -> "Online"
    DeviceState.CHECKING -> "Checking"
    DeviceState.REMEMBERED -> "Remembered, not answering"
    DeviceState.MISCONFIGURED -> "Not reachable"
    DeviceState.UNKNOWN -> "Not tested yet"
}

/** `3m ago`, `just now`, and so on. */
internal fun relativeAge(millis: Long, now: Long = System.currentTimeMillis()): String {
    val seconds = ((now - millis) / 1000).coerceAtLeast(0)
    return when {
        seconds < 10 -> "just now"
        seconds < 60 -> "${seconds}s ago"
        seconds < 3600 -> "${seconds / 60}m ago"
        seconds < 86_400 -> "${seconds / 3600}h ago"
        else -> "${seconds / 86_400}d ago"
    }
}

/**
 * The add-device dialog.
 *
 * Host is free text: an IP or a MagicDNS name are both valid, and guessing
 * which the user has would be worse than asking. The listener address is
 * offered as a hint, since it is usually the same shape.
 */
@Composable
private fun AddDeviceDialog(
    onDismiss: () -> Unit,
    onAdd: (host: String, port: Int, name: String?) -> Unit,
) {
    val t = LocalGruntTokens.current
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf(Device.DEFAULT_PORT.toString()) }
    var name by remember { mutableStateOf("") }

    val portValue = port.toIntOrNull()
    val valid = host.isNotBlank() && portValue != null && portValue in 1..65535

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a device", color = t.ink) },
        text = {
            Column {
                Text(
                    "Your laptop's tailnet address. Run `tailscale ip -4` on it if " +
                        "you do not know it.",
                    color = t.muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                VSpace(3)
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Address") },
                    placeholder = { Text("100.x.y.z") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                VSpace(2)
                OutlinedTextField(
                    value = port,
                    onValueChange = { new -> port = new.filter { it.isDigit() }.take(5) },
                    label = { Text("Port") },
                    singleLine = true,
                    isError = portValue == null || portValue !in 1..65535,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                VSpace(2)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name (optional)") },
                    placeholder = { Text("laptop") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (valid) onAdd(host.trim(), portValue!!, name) },
                enabled = valid,
            ) { Text("Add", color = if (valid) t.accent else t.muted) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = t.muted) }
        },
        containerColor = t.surface,
    )
}
