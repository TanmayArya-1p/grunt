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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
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
            "devices",
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(Icons.Filled.Add, "Add a device", t.accent) { showAdd = true }
                }
            },
        )
        VSpace(3)

        if (devices.isEmpty()) {
            Notice(
                "No devices yet. Add your PC's tailnet address, for example " +
                    "100.108.177.46, and check it reaches this phone.",
                color = t.muted,
            )
            VSpace(4)
        }

        devices.forEach { device ->
            DeviceCard(
                device = device,
                selected = device.id == (selectedId ?: devices.firstOrNull()?.id),
                connection = if (device.id == (selectedId ?: devices.firstOrNull()?.id)) connection else null,
                onSelect = { vm.selectDevice(device.id) },
                onCheck = { vm.selectDevice(device.id); vm.checkConnection(device) },
                onDelete = { pendingDelete = device },
            )
            VSpace(3)
        }

        VSpace(2)
        SectionHeader("how this works")
        VSpace(3)
        Caption(
            "The laptop runs grunt, which presents a virtual security key to your " +
                "browser, SSH and PAM. This phone holds the private keys and signs. " +
                "Both ends talk over your tailnet, so the address is the laptop's " +
                "Tailscale IP or its MagicDNS name.",
        )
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
                    fontSize = 14.sp,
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
    onSelect: () -> Unit,
    onCheck: () -> Unit,
    onDelete: () -> Unit,
) {
    val t = LocalGruntTokens.current
    Card {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(statusColor(device, connection, t)),
                )
                Spacer(Modifier.width(t.s3))
                Column(Modifier.weight(1f)) {
                    Text(device.name, color = t.ink, fontSize = 15.sp)
                    Text(
                        "${device.host}:${device.port}",
                        color = t.muted,
                        fontSize = 12.sp,
                    )
                }
                IconButton(Icons.Filled.Delete, "Remove", t.muted, onClick = onDelete)
            }

            VSpace(3)
            Rule()
            VSpace(3)

            ConnectionSummary(device, connection)

            VSpace(3)
            Row {
                SecondaryButton(
                    text = if (connection is ConnectionState.Checking) "checking…" else "check connection",
                    enabled = connection !is ConnectionState.Checking,
                    onClick = onCheck,
                )
            }
        }
    }
}

/**
 * The connection readout.
 *
 * Says what happened, not just whether: "connection refused" and "no such host"
 * are different problems with different fixes, and a bare "unreachable" would
 * hide that.
 */
@Composable
private fun ConnectionSummary(device: Device, connection: ConnectionState?) {
    val t = LocalGruntTokens.current
    when (connection) {
        ConnectionState.Checking -> LabeledRow("status", "checking…", valueColor = t.warn)
        is ConnectionState.Reachable -> {
            LabeledRow("status", "reachable", valueColor = t.ok)
            LabeledRow("round trip", "${connection.rttMs} ms")
        }
        is ConnectionState.Unreachable -> {
            LabeledRow("status", "unreachable", valueColor = t.danger)
            LabeledRow("reason", connection.reason, valueColor = t.danger)
        }
        ConnectionState.Unknown, null -> {
            if (device.lastCheckedAt != null) {
                LabeledRow(
                    "last check",
                    if (device.reachable == true) {
                        "reachable, ${device.lastRttMs ?: 0} ms"
                    } else {
                        "unreachable"
                    },
                    valueColor = if (device.reachable == true) t.ok else t.danger,
                )
            } else {
                LabeledRow("status", "not checked yet", valueColor = t.muted)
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
                    fontSize = 12.sp,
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
