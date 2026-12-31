package dev.grunt.gruntd.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.grunt.gruntd.data.Device

/**
 * The laptops this phone serves, and what it is listening on.
 *
 * The phone is the **server**: the laptop dials it. So this screen leads with
 * the address the laptop needs, and the per-device log records connections that
 * actually arrived rather than the phone dialling out, which would prove
 * nothing since nothing on the laptop listens.
 */
@Composable
fun DevicesScreen(
    vm: GruntViewModel,
    listenerAddress: String?,
    listenerPort: Int,
    serverRunning: Boolean,
    inboundCount: Long,
    lastInboundAt: Long?,
) {
    val t = LocalGruntTokens.current
    val devices by vm.settings.devices.collectAsState()
    val selectedId by vm.selectedDeviceId.collectAsState()

    var showAdd by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<Device?>(null) }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(t.s4)
            .imePadding(),
    ) {
        // -------------------------------------------------------------- listener
        SectionHeader(
            "Listening",
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(serverRunning)
                }
            },
        )
        VSpace(3)

        Panel {
            Column {
                LabeledRow(
                    "Address",
                    listenerAddress?.let { "$it:$listenerPort" } ?: "no tailnet address",
                    valueColor = if (listenerAddress != null) t.accent else t.warn,
                    selectable = true,
                )
                LabeledRow("Inbound calls", inboundCount.toString())
                LabeledRow(
                    "Last from laptop",
                    lastInboundAt?.let { relativeAge(it) } ?: "never",
                    valueColor = if (lastInboundAt != null) t.ok else t.muted,
                )
                VSpace(2)
                Caption(
                    "Run grunt on the laptop with this address set as " +
                        "GRUNT_PHONE_ENDPOINT. It dials the phone, so nothing needs " +
                        "to listen on the laptop.",
                )
            }
        }

        VSpace(4)

        // -------------------------------------------------------------- devices
        SectionHeader(
            "Devices",
            trailing = {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = "Add a device",
                    tint = t.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showAdd = true }
                        .padding(6.dp)
                        .size(20.dp),
                )
            },
        )
        VSpace(3)

        if (devices.isEmpty()) {
            Notice(
                "No devices saved. Add the laptop's tailnet address to keep it here.",
                color = t.muted,
            )
        }

        devices.forEach { device ->
            DeviceCard(
                device = device,
                selected = device.id == (selectedId ?: devices.firstOrNull()?.id),
                onSelect = { vm.selectDevice(device.id) },
                onOpenLog = { vm.openDeviceLog(device.id) },
                onDelete = { pendingDelete = device },
            )
            VSpace(3)
        }
    }

    if (showAdd) {
        AddDeviceDialog(
            // Seed with the address this phone is actually reachable on, since
            // that is almost always the one the user wants on the other side.
            suggestedHost = listenerAddress.orEmpty(),
            onDismiss = { showAdd = false },
            onAdd = { host, port, name ->
                vm.addDevice(host, port, name)
                showAdd = false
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
 * No connectivity claim: the phone cannot test reachability to a machine that
 * does not listen. What it can say is how many connections have arrived, which
 * the log holds in full.
 */
@Composable
private fun DeviceCard(
    device: Device,
    selected: Boolean,
    onSelect: () -> Unit,
    onOpenLog: () -> Unit,
    onDelete: () -> Unit,
) {
    val t = LocalGruntTokens.current
    Panel {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(9.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (selected) t.accent else t.line),
                )
                Spacer(Modifier.width(t.s3))
                Column(Modifier.weight(1f)) {
                    Text(
                        device.name,
                        color = t.ink,
                        fontSize = 16.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                    )
                    Text(
                        "${device.host}:${device.port}",
                        color = t.muted,
                        fontSize = 13.sp,
                    )
                }
                Icon(
                    Icons.Filled.DeleteOutline,
                    contentDescription = "Remove",
                    tint = t.muted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onDelete() }
                        .padding(6.dp)
                        .size(20.dp),
                )
            }

            VSpace(2)
            Rule()
            VSpace(1)

            Row(verticalAlignment = Alignment.CenterVertically) {
                LabeledRow("Endpoint", device.endpoint, modifier = Modifier.weight(1f))
            }

            VSpace(2)
            Row(horizontalArrangement = Arrangement.spacedBy(t.s2)) {
                SecondaryButton("Connection log", onClick = onOpenLog)
                SecondaryButton(
                    text = if (selected) "Selected" else "Use this",
                    enabled = !selected,
                    onClick = onSelect,
                )
            }
        }
    }
}

/**
 * The listener indicator.
 *
 * A dot and a word; the address is in the panel above, so the header only needs
 * to say whether anything is bound.
 */
@Composable
private fun StatusDot(running: Boolean) {
    val t = LocalGruntTokens.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (running) t.ok else t.muted),
        )
        Spacer(Modifier.width(t.s2))
        Text(
            if (running) "Listening" else "Stopped",
            color = if (running) t.ok else t.muted,
            fontSize = 13.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
        )
    }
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
 * which the user has would be worse than asking.
 */
@Composable
private fun AddDeviceDialog(
    suggestedHost: String,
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
                    "The laptop's tailnet address. Run `tailscale ip -4` on it if " +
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
                    placeholder = { Text(if (suggestedHost.isNotEmpty()) suggestedHost else "100.x.y.z") },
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
