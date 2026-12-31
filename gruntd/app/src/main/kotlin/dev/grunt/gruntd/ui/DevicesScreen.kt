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
import androidx.compose.material.icons.filled.NetworkCheck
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.grunt.gruntd.data.ConnectionState
import dev.grunt.gruntd.data.Device

/**
 * Add and manage the laptops this phone serves.
 *
 * The central idea: the user types their PC's address, presses check, and finds
 * out whether it is reachable. Nothing is discovered or guessed.
 */
@Composable
fun DevicesScreen(vm: GruntViewModel) {
    val t = LocalGruntTokens.current
    val devices by vm.settings.devices.collectAsState()
    val connection by vm.connection.collectAsState()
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
        SectionHeader(
            "Devices",
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(Icons.Filled.Add, "Add a device", t.accent) { showAdd = true }
                }
            },
        )
        VSpace(3)

        if (devices.isEmpty()) {
            Notice(
                "No devices yet. Add your PC's tailnet address.",
                color = t.muted,
            )
            VSpace(4)
        }

        devices.forEach { device ->
            val isCurrent = device.id == (selectedId ?: devices.firstOrNull()?.id)
            DeviceCard(
                device = device,
                selected = isCurrent,
                connection = if (isCurrent) connection else null,
                eventCount = vm.connectionLog.forDevice(device.id).size,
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
                vm.addDevice(host, port, name)
                showAdd = false
                vm.checkConnection()
            },
        )
    }

    pendingDelete?.let { device ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remove ${device.name}?", color = t.ink) },
            text = {
                Text(
                    "This only forgets the address. Credentials stored on this phone " +
                        "are not deleted.",
                    color = t.inkSoft,
                    fontSize = 16.sp,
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

@Composable
private fun DeviceCard(
    device: Device,
    selected: Boolean,
    connection: ConnectionState?,
    eventCount: Int,
    onSelect: () -> Unit,
    onCheck: () -> Unit,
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
                        .background(statusColor(device, connection, t)),
                )
                Spacer(Modifier.width(t.s3))
                Column(Modifier.weight(1f)) {
                    // The name is the identifier and the address is detail, so
                    // the address is smaller and muted. An earlier pass had this
                    // the wrong way round.
                    Text(
                        device.name,
                        color = t.ink,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        "${device.host}:${device.port}",
                        color = t.muted,
                        fontSize = 13.sp,
                    )
                }
                IconButton(Icons.Filled.DeleteOutline, "Remove", t.muted, onClick = onDelete)
            }

            VSpace(2)
            Rule()
            VSpace(1)

            // Status only. The reason lives in the device's own log, which is
            // opened by tapping the row below: a failure reason inline made the
            // list hard to scan and duplicated what the log says in full.
            StatusSummary(device, connection)

            VSpace(2)
            Row(verticalAlignment = Alignment.CenterVertically) {
                SecondaryButton(
                    text = if (connection is ConnectionState.Checking) "Checking…" else "Check connection",
                    enabled = connection !is ConnectionState.Checking,
                    onClick = onCheck,
                )
                Spacer(Modifier.width(t.s2))
                SecondaryButton(
                    text = if (eventCount > 0) "Log ($eventCount)" else "Log",
                    onClick = onOpenLog,
                )
            }
        }
    }
}

/**
 * The connection status, without the reason.
 *
 * A reason inline made the list hard to scan and duplicated what the device's
 * log says in full, so this shows only whether it is reachable and how fast.
 */
@Composable
private fun StatusSummary(device: Device, connection: ConnectionState?) {
    val t = LocalGruntTokens.current
    when (connection) {
        ConnectionState.Checking -> LabeledRow("Status", "Checking…", valueColor = t.warn)
        is ConnectionState.Reachable -> {
            LabeledRow("Status", "Reachable", valueColor = t.ok)
            LabeledRow("Round trip", "${connection.rttMs} ms")
        }
        is ConnectionState.Unreachable -> {
            LabeledRow("Status", "Unreachable", valueColor = t.danger)
        }
        ConnectionState.Unknown, null -> {
            if (device.lastCheckedAt != null) {
                LabeledRow(
                    "Last check",
                    if (device.reachable == true) {
                        "Reachable, ${device.lastRttMs ?: 0} ms"
                    } else {
                        "Unreachable"
                    },
                    valueColor = if (device.reachable == true) t.ok else t.danger,
                )
            } else {
                LabeledRow("Status", "Not checked yet", valueColor = t.muted)
            }
        }
    }
}

@Composable
private fun statusColor(device: Device, connection: ConnectionState?, t: GruntTokens) = when {
    connection is ConnectionState.Reachable -> t.ok
    connection is ConnectionState.Unreachable -> t.danger
    connection is ConnectionState.Checking -> t.warn
    device.reachable == true -> t.ok
    device.reachable == false -> t.danger
    else -> t.muted
}

/**
 * An icon that behaves like a button.
 *
 * The padding is inside the clickable so the tap target is the padded area, not
 * just the glyph; a 16dp icon is otherwise a frustrating thing to hit.
 */
@Composable
private fun IconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    tint: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(6.dp),
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(18.dp))
    }
}

/**
 * The add-device dialog.
 *
 * The host field is deliberately free text: the user may type an IP or a
 * MagicDNS name, and both are valid. The port is a number field and defaults to
 * the port grunt listens on.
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
                    "Your PC's tailnet address. Run `tailscale ip -4` on the laptop " +
                        "if you do not know it.",
                    color = t.muted,
                    fontSize = 16.sp,
                )
                VSpace(3)
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Address") },
                    placeholder = { Text("100.108.177.46") },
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
