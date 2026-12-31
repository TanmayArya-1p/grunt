package dev.grunt.gruntd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Settings.
 *
 * Ordered by what a user is most likely to want, not by how the code is
 * organised: appearance first, then connection, then the things that affect
 * security, which are deliberately at the bottom where they are read rather
 * than stumbled into.
 */
@Composable
fun SettingsScreen(
    vm: GruntViewModel,
    biometricStatus: String,
    tailnetAddress: String?,
    onRestartServer: () -> Unit,
) {
    val t = LocalGruntTokens.current
    val themeMode by vm.settings.themeMode.collectAsState()
    val cacheMinutes by vm.settings.cacheWindowMinutes.collectAsState()
    val serverEnabled by vm.settings.serverEnabled.collectAsState()
    val autoApprove by vm.settings.autoApprove.collectAsState()
    val serverStatus by vm.serverStatus.collectAsState()
    val devices by vm.settings.devices.collectAsState()

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(t.s4),
    ) {
        // ---------------------------------------------------------- appearance
        SectionHeader("appearance")
        VSpace(3)
        ChoiceRow(
            label = "theme",
            options = listOf("SYSTEM" to "System", "DARK" to "Dark", "LIGHT" to "Light"),
            selected = themeMode,
            onSelect = { vm.settings.setThemeMode(it) },
        )
        VSpace(2)
        Caption("Chirpy is a dark-first style; light mode is a faithful inversion rather than the dark palette on white.")

        VSpace(5)

        // ---------------------------------------------------------- connection
        SectionHeader("connection")
        VSpace(3)
        Card {
            Column {
                LabeledRow("status", serverStatus, valueColor = if (serverStatus.startsWith("listening")) t.ok else t.muted)
                LabeledRow("tailnet", tailnetAddress ?: "no tailnet address", valueColor = if (tailnetAddress != null) t.ink else t.warn)
                LabeledRow("port", dev0Port(devices.firstOrNull()?.port))
                LabeledRow("devices", devices.size.toString())
                VSpace(3)
                Row(horizontalArrangement = Arrangement.spacedBy(t.s2)) {
                    SecondaryButton("restart listener", onClick = onRestartServer)
                    if (devices.isNotEmpty()) {
                        SecondaryButton("check first device") { vm.checkConnection(devices.first()) }
                    }
                }
            }
        }
        VSpace(2)
        Caption(
            "The listener binds the wildcard address and is reachable over the " +
                "tailnet. mTLS is not in place yet, so anything on your tailnet " +
                "can reach it."
        )

        VSpace(5)

        // ------------------------------------------------------------- approval
        SectionHeader("approval")
        VSpace(3)

        if (autoApprove) {
            Notice(
                "Signatures are granted without asking. This is for unattended " +
                    "use and it removes the requirement that every signature is " +
                    "confirmed by you. Turn it off to restore the fingerprint " +
                    "prompt.",
                color = t.warn,
            )
            VSpace(3)
        }

        Card {
            Column {
                ToggleRow(
                    label = "sign without asking",
                    detail = if (autoApprove) {
                        "Any process on your tailnet can obtain a signature."
                    } else {
                        "Each signature asks for your fingerprint."
                    },
                    checked = autoApprove,
                    onCheckedChange = { vm.settings.setAutoApprove(it) },
                    warn = autoApprove,
                )
                VSpace(3)
                Rule()
                VSpace(3)
                LabeledRow("biometrics", biometricStatus, valueColor = if (biometricStatus == "enrolled") t.ok else t.warn)
            }
        }

        VSpace(4)

        SectionHeader("approval window")
        VSpace(3)
        Caption(
            "After one approval for a site, further signatures for that same " +
                "site within this window are not asked for again. The window is " +
                "wall-clock and per-site; nothing extends it."
        )
        VSpace(2)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = cacheMinutes.toFloat(),
                onValueChange = { vm.settings.setCacheWindowMinutes(it.toInt()) },
                valueRange = 0f..60f,
                steps = 11,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(t.s3))
            Text(
                if (cacheMinutes == 0) "off" else "${cacheMinutes}m",
                color = t.accent,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.width(40.dp),
            )
        }

        VSpace(5)

        // -------------------------------------------------------------- server
        SectionHeader("authenticator")
        VSpace(3)
        Card {
            Column {
                ToggleRow(
                    label = "run in the background",
                    detail = "Keeps the authenticator reachable when the app is not on screen.",
                    checked = serverEnabled,
                    onCheckedChange = {
                        vm.settings.setServerEnabled(it)
                        onRestartServer()
                    },
                )
            }
        }

        VSpace(5)

        // --------------------------------------------------------------- about
        SectionHeader("about")
        VSpace(3)
        Card {
            Column {
                LabeledRow("app", "gruntd 0.1.0")
                LabeledRow("transport", "gRPC over the tailnet")
                LabeledRow("keys", "hardware-backed keystore")
                LabeledRow("protocol", "CTAP 2.1 / WebAuthn")
            }
        }
        VSpace(3)
        Caption(
            "grunt is a personal passkey authenticator. The laptop presents a " +
                "virtual security key; this phone holds the keys. See the " +
                "project's INTERFACES.md for what is and is not guaranteed."
        )
    }
}

private fun dev0Port(port: Int?): String = (port ?: 50051).toString()

/**
 * A horizontally scrollable set of choices.
 *
 * A segmented control rather than a dropdown: with two or three options, seeing
 * them all is faster than opening a menu.
 */
@Composable
private fun ChoiceRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val t = LocalGruntTokens.current
    Column {
        Text(label, color = t.muted, fontSize = 13.sp)
        VSpace(2)
        Row(horizontalArrangement = Arrangement.spacedBy(t.s2)) {
            options.forEach { (value, display) ->
                val isSelected = value == selected
                Box(
                    Modifier
                        .clip(RoundedCornerShape(t.radius))
                        .background(if (isSelected) t.accent else Color.Transparent)
                        .border(
                            1.dp,
                            if (isSelected) t.accent else t.line,
                            RoundedCornerShape(t.radius),
                        )
                        .clickable { onSelect(value) }
                        .padding(horizontal = t.s4, vertical = t.s2),
                ) {
                    Text(
                        display,
                        color = if (isSelected) t.onAccent else t.inkSoft,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

/** A switch with a label and an explanatory line. */
@Composable
private fun ToggleRow(
    label: String,
    detail: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    warn: Boolean = false,
) {
    val t = LocalGruntTokens.current
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = if (warn) t.warn else t.ink, fontSize = 14.sp)
            VSpace(1)
            Text(detail, color = t.muted, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Spacer(Modifier.width(t.s3))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
