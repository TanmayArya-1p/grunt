package dev.grunt.gruntd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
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
import dev.grunt.gruntd.AuthenticatorService
import dev.grunt.gruntd.StoredCredential

/**
 * The app shell.
 *
 * A top header, the selected screen, and navigation along the bottom. Chirpy's
 * own signature is a left sidebar, but a phone has no room for one and a
 * bottom bar is where a thumb already is, so the navigation moves down and the
 * sidebar idea survives as the header's status block.
 *
 * Material 3's `Scaffold` and `NavigationBar` carry the structure rather than
 * hand-rolled rows: it brings the inset handling, the ripple and the selected
 * state for free, and the styling comes from `GruntTheme`.
 */
@Composable
fun GruntApp(
    vm: GruntViewModel,
    credentials: List<StoredCredential>,
    credentialsLoading: Boolean,
    biometricStatus: String,
    tailnetAddress: String?,
    serverRunning: Boolean,
    inboundCount: Long,
    lastInboundAt: Long?,
    onDeleteCredential: (StoredCredential) -> Unit,
    onRestartServer: () -> Unit,
) {
    val t = LocalGruntTokens.current
    val screen by vm.screen.collectAsState()
    val devices by vm.settings.devices.collectAsState()
    val autoApprove by vm.settings.autoApprove.collectAsState()
    val log by vm.log.collectAsState()

    Scaffold(
        containerColor = t.bg,
        topBar = {
            Header(
                running = serverRunning,
                subtitle = when (screen) {
                    Screen.DEVICES -> "${devices.size} device${if (devices.size == 1) "" else "s"}"
                    Screen.CREDENTIALS -> "${credentials.size} passkey${if (credentials.size == 1) "" else "s"}"
                    Screen.LOG -> "${log.size} event${if (log.size == 1) "" else "s"}"
                    Screen.SETTINGS -> "Settings"
                    // The device log is reached from the devices list, so it
                    // keeps that tab lit rather than appearing to be nowhere.
                    Screen.DEVICE_LOG -> "Device log"
                },
            )
        },
        bottomBar = {
            Navigation(
                screen = screen,
                deviceCount = devices.size,
                credentialCount = credentials.size,
                logCount = log.size,
                onSelect = vm::select,
            )
        },
    ) { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner),
        ) {
            if (autoApprove && screen != Screen.SETTINGS) {
                // Persistent and not dismissible: the user should not be able to
                // forget that signatures are being granted without asking.
                Box(Modifier.padding(horizontal = t.s4, vertical = t.s2)) {
                    Notice(
                        "Signing without approval.",
                        color = t.warn,
                        icon = Icons.Filled.WarningAmber,
                    )
                }
            }

            when (screen) {
                Screen.DEVICES -> DevicesScreen(
                    vm = vm,
                    listenerAddress = tailnetAddress,
                    listenerPort = AuthenticatorService.PORT,
                    serverRunning = serverRunning,
                    inboundCount = inboundCount,
                    lastInboundAt = lastInboundAt,
                )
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
                Screen.DEVICE_LOG -> {
                    val device = vm.logDevice()
                    if (device == null) {
                        vm.select(Screen.DEVICES)
                    } else {
                        DeviceLogScreen(
                            device = device,
                            listenerAddress = tailnetAddress,
                            listenerPort = AuthenticatorService.PORT,
                            inboundCount = inboundCount,
                            lastInboundAt = lastInboundAt,
                            events = vm.connectionLog.forDevice(device.id),
                            onClear = { vm.connectionLog.clear(device.id) },
                            onBack = { vm.select(Screen.DEVICES) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * The header: the app name, what the current screen holds, and whether the
 * authenticator is listening.
 *
 * The status bar inset is applied here rather than by the activity, so the
 * background reaches under the bar but nothing is drawn behind it. That is the
 * bug the first version had: the title sat under the clock.
 */
@Composable
private fun Header(running: Boolean, subtitle: String) {
    val t = LocalGruntTokens.current
    Column(
        Modifier
            .fillMaxWidth()
            .background(t.bg)
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = t.s4, vertical = t.s3),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "grunt",
                color = t.accent,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,

                // The title is much larger than the subtitle, so aligning by
                // baseline keeps the small text sitting on the same line the
                // eye expects rather than floating in the middle.
                modifier = Modifier.alignByBaseline(),
            )
            Spacer(Modifier.width(t.s3))
            Text(
                subtitle,
                color = t.muted,
                fontSize = 16.sp,
                modifier = Modifier.weight(1f).alignByBaseline(),
            )
            StatusDot(running)
        }
    }
    Rule()
}

/** Bottom navigation. Labels are always shown: there are only four. */
@Composable
private fun Navigation(
    screen: Screen,
    deviceCount: Int,
    credentialCount: Int,
    logCount: Int,
    onSelect: (Screen) -> Unit,
) {
    val t = LocalGruntTokens.current

    // The gesture-bar inset goes *below* the row, not into it. Applying it as
    // padding on NavigationBar itself squeezes the labels, which clipped the
    // descenders in "Devices".
    Column(
        Modifier
            .fillMaxWidth()
            .background(t.surface)
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        NavigationBar(
            containerColor = t.surface,
            tonalElevation = 0.dp,
            windowInsets = WindowInsets(0, 0, 0, 0),
        ) {
        NavDestination(
            label = "Devices",
            icon = Icons.Filled.Computer,
            selected = screen == Screen.DEVICES || screen == Screen.DEVICE_LOG,
            badge = deviceCount,
            onClick = { onSelect(Screen.DEVICES) },
        )
        NavDestination(
            label = "Keys",
            icon = Icons.Filled.Key,
            selected = screen == Screen.CREDENTIALS,
            badge = credentialCount,
            onClick = { onSelect(Screen.CREDENTIALS) },
        )
        NavDestination(
            label = "Activity",
            icon = Icons.Filled.History,
            selected = screen == Screen.LOG,
            badge = logCount,
            onClick = { onSelect(Screen.LOG) },
        )
        NavDestination(
            label = "Settings",
            icon = Icons.Filled.Settings,
            selected = screen == Screen.SETTINGS,
            badge = 0,
            onClick = { onSelect(Screen.SETTINGS) },
        )
        }
    }
}

/**
 * One navigation destination.
 *
 * The badge is drawn only when the count is non-zero, so an idle app has no
 * numbers on it. Counts are informational here, not alerts.
 */
@Composable
private fun androidx.compose.foundation.layout.RowScope.NavDestination(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    badge: Int,
    onClick: () -> Unit,
) {
    val t = LocalGruntTokens.current
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = {
            // A count sits as a corner superscript, not over the glyph. Wrapping
            // in BadgedBox is what positions it; drawing a Badge directly puts
            // it on top of the icon, which is what the first version did.
            if (badge > 0) {
                BadgedBox(
                    badge = {
                        Badge(
                            containerColor = t.accentInk,
                            contentColor = t.ink,
                        ) {
                            Text(
                                badge.toString(),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    },
                ) {
                    Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
                }
            } else {
                Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
            }
        },
        label = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
        colors = NavigationBarItemDefaults.colors(
            selectedIconColor = t.accent,
            selectedTextColor = t.accent,
            unselectedIconColor = t.muted,
            unselectedTextColor = t.muted,
            indicatorColor = t.surface2,
        ),
    )
}

/**
 * A one-line server indicator.
 *
 * A dot plus a word: the word is what makes it unambiguous, and there is room
 * for it in the header now that the navigation has moved out.
 */
@Composable
private fun StatusDot(running: Boolean) {
    val t = LocalGruntTokens.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .height(7.dp)
                .width(7.dp)
                .background(
                    if (running) t.ok else t.muted,
                    androidx.compose.foundation.shape.RoundedCornerShape(4.dp),
                ),
        )
        Spacer(Modifier.width(t.s2))
        Text(
            if (running) "Listening" else "Stopped",
            color = if (running) t.ok else t.muted,
            fontSize = 15.sp,
        )
    }
}
