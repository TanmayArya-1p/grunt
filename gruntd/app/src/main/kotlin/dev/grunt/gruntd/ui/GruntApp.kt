package dev.grunt.gruntd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.grunt.gruntd.StoredCredential

/**
 * The app shell: a header, a navigation rail, and whichever screen is selected.
 *
 * Chirpy's signature is a sidebar shell; on a phone the same structure becomes
 * a horizontal rail under the title, which keeps every destination visible
 * without a drawer the user has to discover.
 */
@Composable
fun GruntApp(
    vm: GruntViewModel,
    credentials: List<StoredCredential>,
    credentialsLoading: Boolean,
    biometricStatus: String,
    tailnetAddress: String?,
    serverRunning: Boolean,
    onDeleteCredential: (StoredCredential) -> Unit,
    onRestartServer: () -> Unit,
) {
    val t = LocalGruntTokens.current
    val screen by vm.screen.collectAsState()
    val devices by vm.settings.devices.collectAsState()
    val autoApprove by vm.settings.autoApprove.collectAsState()
    val log by vm.log.collectAsState()

    Column(
        Modifier
            .fillMaxSize()
            .background(t.bg),
    ) {
        // ---------------------------------------------------------------- header
        Column(Modifier.fillMaxWidth().padding(horizontal = t.s4, vertical = t.s3)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "grunt",
                        color = t.accent,
                        fontSize = t.tDisplay.value.toInt().sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "passkey authenticator",
                        color = t.muted,
                        fontSize = 12.sp,
                    )
                }
                StatusDot(running = serverRunning)
            }
        }

        // ------------------------------------------------------------------- nav
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = t.s3, vertical = t.s2),
            horizontalArrangement = Arrangement.spacedBy(t.s1),
        ) {
            NavItem("devices", Icons.Filled.List, screen == Screen.DEVICES,
                badge = devices.size.toString().takeIf { devices.isNotEmpty() }) {
                vm.select(Screen.DEVICES)
            }
            NavItem("credentials", Icons.Filled.CheckCircle, screen == Screen.CREDENTIALS,
                badge = credentials.size.toString().takeIf { credentials.isNotEmpty() }) {
                vm.select(Screen.CREDENTIALS)
            }
            NavItem("activity", Icons.Filled.Info, screen == Screen.LOG,
                badge = log.size.toString().takeIf { log.isNotEmpty() }) {
                vm.select(Screen.LOG)
            }
            NavItem("settings", Icons.Filled.Settings, screen == Screen.SETTINGS) {
                vm.select(Screen.SETTINGS)
            }
        }

        Rule()

        // ----------------------------------------------------------------- body
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                if (autoApprove && screen != Screen.SETTINGS) {
                    // Persistent, not dismissible: the user should not be able to
                    // forget that signatures are being granted without asking.
                    Box(Modifier.padding(horizontal = t.s4, vertical = t.s2)) {
                        Notice(
                            "Signatures are granted without asking. " +
                                "Turn this off in settings to require your fingerprint.",
                            color = t.warn,
                            icon = Icons.Filled.Warning,
                        )
                    }
                }

                when (screen) {
                    Screen.DEVICES -> DevicesScreen(vm)
                    Screen.CREDENTIALS -> CredentialsScreen(
                        credentials = credentials,
                        loading = credentialsLoading,
                        onDelete = onDeleteCredential,
                    )
                    Screen.LOG -> LogScreen(log) { vm.clearLog() }
                    Screen.SETTINGS -> SettingsScreen(
                        vm = vm,
                        biometricStatus = biometricStatus,
                        tailnetAddress = tailnetAddress,
                        onRestartServer = onRestartServer,
                    )
                }
            }
        }
    }
}

/**
 * A one-line server indicator.
 *
 * A dot rather than a word: the header has no room for a sentence, and the
 * settings screen says it in full.
 */
@Composable
private fun StatusDot(running: Boolean) {
    val t = LocalGruntTokens.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .height(8.dp)
                .width(8.dp)
                .background(
                    if (running) t.ok else t.muted,
                    androidx.compose.foundation.shape.RoundedCornerShape(4.dp),
                ),
        )
        Spacer(Modifier.width(t.s2))
        Text(
            if (running) "listening" else "stopped",
            color = if (running) t.ok else t.muted,
            fontSize = 12.sp,
        )
    }
}
