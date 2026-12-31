package dev.grunt.gruntd.ui

import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import dev.grunt.gruntd.ApprovalMode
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
    onEnrolBiometrics: () -> Unit,
) {
    // The status string is the human-readable result from BiometricManager.
    // Anything other than a successful enrolment means signing with a prompt
    // cannot work, so the row offers a way to fix it rather than stating it.
    val biometricsEnrolled = biometricStatus == "enrolled"
    val t = LocalGruntTokens.current
    val themeMode by vm.settings.themeMode.collectAsState()
    val cacheMinutes by vm.settings.cacheWindowMinutes.collectAsState()
    val serverEnabled by vm.settings.serverEnabled.collectAsState()
    val mode by vm.settings.approvalMode.collectAsState()
    val serverStatus by vm.serverStatus.collectAsState()
    val devices by vm.settings.devices.collectAsState()

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(t.s4),
    ) {
        // ------------------------------------------------------------- approval
        SectionHeader("Approval")
        VSpace(3)

        if (mode != ApprovalMode.BIOMETRIC) {
            Notice(
                if (mode == ApprovalMode.AUTO) {
                    "Signatures are granted without asking."
                } else {
                    "A shake is checked by this app, not by the phone's hardware."
                },
                color = t.warn,
            )
            VSpace(3)
        }

        Panel {
            Column {
                ApprovalMode.entries.forEachIndexed { index, option ->
                    ModeOption(
                        mode = option,
                        selected = option == mode,
                        onSelect = { vm.settings.setApprovalMode(option) },
                    )
                    if (index != ApprovalMode.entries.lastIndex) Rule()
                }
            }
        }

        if (!biometricsEnrolled && mode == ApprovalMode.BIOMETRIC) {
            VSpace(3)
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "No fingerprint enrolled",
                            color = t.warn,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        VSpace(1)
                        Text(
                            "Fingerprint approval needs one. Either enrol a " +
                                "fingerprint, or switch to shake.",
                            color = t.inkSoft,
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                        )
                    }
                    Spacer(Modifier.width(t.s3))
                    SecondaryButton("Enrol", color = t.accent, onClick = onEnrolBiometrics)
                }
            }
        }

        VSpace(4)

        SectionHeader("Approval window")
        VSpace(3)

        // Discrete stops rather than a continuous slider. The setting has a
        // security consequence, and a smooth 0-60 range put "off" and "an hour
        // of silent signatures" on one axis with no break and no friction.
        val stops = listOf(0, 5, 15, 60)
        Row(horizontalArrangement = Arrangement.spacedBy(t.s2)) {
            stops.forEach { minutes ->
                val selected = minutes == cacheMinutes
                Box(
                    Modifier
                        .clip(RoundedCornerShape(t.radius))
                        .background(
                            if (selected) t.accent.copy(alpha = 0.16f) else Color.Transparent,
                        )
                        .border(
                            1.dp,
                            if (selected) t.accent else t.line,
                            RoundedCornerShape(t.radius),
                        )
                        .clickable { vm.settings.setCacheWindowMinutes(minutes) }
                        .padding(horizontal = t.s4, vertical = t.s2),
                ) {
                    Text(
                        if (minutes == 0) "Off" else "${minutes}m",
                        color = if (selected) t.accent else t.inkSoft,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        VSpace(3)
        // Says what the current value means, rather than describing the
        // mechanism. "15 minutes" is not self-explanatory.
        Text(
            when (cacheMinutes) {
                0 -> "Every signature asks for your fingerprint."
                else -> "After you approve once, signatures for the same site " +
                    "for the next $cacheMinutes minutes do not ask again."
            },
            color = t.inkSoft,
            fontSize = 15.sp,
            lineHeight = 21.sp,
        )

        if (cacheMinutes >= 60) {
            VSpace(3)
            Notice(
                "An hour is a long time. Anyone with your laptop can obtain " +
                    "signatures for every site you have approved, without you.",
                color = t.warn,
            )
        }

        VSpace(4)

        // -------------------------------------------------------------- server
        // ---------------------------------------------------------- connection
        SectionHeader("Connection")
        VSpace(3)
        Panel {
            Column {
                LabeledRow("Status", serverStatus, valueColor = if (serverStatus.startsWith("listening")) t.ok else t.muted)
                LabeledRow("Tailnet", tailnetAddress ?: "none", valueColor = if (tailnetAddress != null) t.ink else t.warn)
                LabeledRow("Port", dev0Port(devices.firstOrNull()?.port))
                LabeledRow("Devices", devices.size.toString())
                VSpace(3)
                Row(horizontalArrangement = Arrangement.spacedBy(t.s2)) {
                    SecondaryButton("Restart", onClick = onRestartServer)
                    if (devices.isNotEmpty()) {
                        SecondaryButton("Check") { vm.checkConnection(devices.first()) }
                    }
                }
            }
        }

        VSpace(4)

        SectionHeader("Authenticator")
        VSpace(3)
        Panel {
            Column {
                ToggleRow(
                    label = "Run in the background",
                    detail = "Keeps the phone reachable when the app is closed.",
                    checked = serverEnabled,
                    onCheckedChange = {
                        vm.settings.setServerEnabled(it)
                        onRestartServer()
                    },
                )
            }
        }

        VSpace(4)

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
        Text(label, color = t.inkSoft, fontSize = 16.sp)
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
                        fontSize = 16.sp,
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
            Text(label, color = if (warn) t.warn else t.ink, fontSize = 17.sp)
            VSpace(1)
            Text(detail, color = t.inkSoft, fontSize = 15.sp, lineHeight = 21.sp)
        }
        Spacer(Modifier.width(t.s3))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            // Material 3's default switch colours are derived from the colour
            // scheme's primary container, which on this palette rendered as a
            // featureless grey pill. Setting them explicitly is what makes the
            // on/off state readable.
            colors = androidx.compose.material3.SwitchDefaults.colors(
                checkedThumbColor = t.onAccent,
                checkedTrackColor = t.accent,
                checkedBorderColor = t.accent,
                uncheckedThumbColor = t.muted,
                uncheckedTrackColor = t.surface2,
                uncheckedBorderColor = t.line,
            ),
        )
    }
}

/**
 * One approval mode.
 *
 * A radio row rather than a dropdown: with three options the trade-off between
 * them is the point, and a menu would hide two of the three explanations while
 * the user decides.
 */
@Composable
private fun ModeOption(
    mode: ApprovalMode,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val t = LocalGruntTokens.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(t.radius))
            .clickable { onSelect() }
            .padding(vertical = t.s3),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(
            selected = selected,
            onClick = onSelect,
            colors = RadioButtonDefaults.colors(
                selectedColor = t.accent,
                unselectedColor = t.muted,
            ),
        )
        Spacer(Modifier.width(t.s2))
        Column(Modifier.weight(1f)) {
            Text(
                mode.label,
                color = if (selected) t.accent else t.ink,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
            VSpace(1)
            Text(
                mode.detail,
                color = t.inkSoft,
                fontSize = 15.sp,
                lineHeight = 21.sp,
            )
        }
    }
}
