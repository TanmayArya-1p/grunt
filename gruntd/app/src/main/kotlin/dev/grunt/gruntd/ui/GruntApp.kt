package dev.grunt.gruntd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.ui.res.painterResource
import dev.grunt.gruntd.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.grunt.gruntd.ApprovalMode
import dev.grunt.gruntd.AuthenticatorService
import dev.grunt.gruntd.StoredCredential
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The app shell.
 *
 * A top header, a swipeable pager of screens, and navigation along the bottom.
 * Chirpy's own signature is a left sidebar, but a phone has no room for one and
 * a bottom bar is where a thumb already is, so the sidebar idea survives as the
 * header's status block and the navigation moves down.
 *
 * Swiping between tabs is expected on Android, and the pager is what makes the
 * bottom bar a genuine tab strip rather than a set of buttons. The selected tab
 * and the page are kept in step in both directions.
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
    onEnrolBiometrics: () -> Unit,
    onboarded: Boolean,
    requirements: List<dev.grunt.gruntd.RequirementState>,
    hasAccelerometer: Boolean,
    onGrant: (dev.grunt.gruntd.Requirement) -> Unit,
    onRecheckPermissions: () -> Unit,
    onFinishOnboarding: () -> Unit,
) {
    val t = LocalGruntTokens.current
    val screen by vm.screen.collectAsState()
    val approvalMode by vm.settings.approvalMode.collectAsState()

    // First run shows the checklist instead of the app. Everything below assumes
    // the requirements have been seen, and a passkey request that arrives before
    // notifications are allowed would fail with no explanation.
    if (!onboarded) {
        OnboardingScreen(
            requirements = requirements,
            hasAccelerometer = hasAccelerometer,
            onGrant = onGrant,
            onRecheck = onRecheckPermissions,
            onContinue = onFinishOnboarding,
        )
        return
    }

    // The pager holds the four top-level tabs. The device log is a sub-screen
    // rather than a page, so it is drawn in place of the pager rather than as a
    // page inside it.
    val tabs = TOP_LEVEL_TABS
    val pagerState = rememberPagerState(pageCount = { tabs.size })
    val scope = rememberCoroutineScope()

    // One direction only: the pager is the source of truth, and every change to
    // it is written to the view model.
    //
    // The previous version had two effects, one scrolling the pager from the
    // screen and one writing the pager back to the screen. They restarted on
    // each other's writes and cancelled mid-animation, which is why tapping a
    // tab did nothing while swiping worked. A single collector has nothing to
    // race with.
    LaunchedEffect(pagerState, tabs.size) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { index ->
                val target = tabs.getOrNull(index) ?: return@collect
                if (target != vm.screen.value) vm.select(target)
            }
    }

    // Coming back from the device log lands on the Devices tab rather than
    // wherever the pager was left.
    LaunchedEffect(screen) {
        if (screen == Screen.DEVICE_LOG) {
            val index = tabs.indexOf(Screen.DEVICES)
            if (index >= 0 && pagerState.settledPage != index) {
                pagerState.scrollToPage(index)
            }
        }
    }

    Scaffold(
        containerColor = t.bg,
        topBar = { Header(running = serverRunning) },
        bottomBar = {
            Navigation(
                current = if (screen == Screen.DEVICE_LOG) Screen.DEVICES else screen,
                // A tab tap drives the pager, not the view model directly, so
                // the bar and the page can never disagree.
                onSelect = { target ->
                    val index = tabs.indexOf(target)
                    if (index >= 0) {
                        scope.launch { pagerState.animateScrollToPage(index) }
                    } else {
                        vm.select(target)
                    }
                },
            )
        },
    ) { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner),
        ) {
            // No warning banner here. The mode is a deliberate choice made in
            // Settings, and repeating the caveat on every screen turned the app
            // into a nag. Settings states it once, where it is actionable.
            if (screen == Screen.DEVICE_LOG) {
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
            } else {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    // A page must fill the viewport for the swipe to feel right;
                    // anything less shows the neighbouring page's edge.
                    beyondViewportPageCount = 0,
                    // Pages align to the top. Without this a page whose content
                    // is shorter than the viewport is centred, which left a
                    // large empty gap above the first card.
                    verticalAlignment = Alignment.Top,
                ) { index ->
                    when (tabs[index]) {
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
                        Screen.LOG -> {
                            val events by vm.log.collectAsState()
                            LogScreen(events) { vm.clearLog() }
                        }
                        Screen.SETTINGS -> SettingsScreen(
                            vm = vm,
                            biometricStatus = biometricStatus,
                            tailnetAddress = tailnetAddress,
                            onRestartServer = onRestartServer,
                            onEnrolBiometrics = onEnrolBiometrics,
                        )
                        // Not a page; handled above.
                        Screen.DEVICE_LOG -> Unit
                    }
                }
            }
        }
    }
}

/** The pages the pager holds, in bar order. */
private val TOP_LEVEL_TABS = listOf(
    Screen.DEVICES,
    Screen.CREDENTIALS,
    Screen.LOG,
    Screen.SETTINGS,
)

/**
 * The header: the app name and whether the authenticator is listening.
 *
 * No per-screen subtitle. "1 device" and "0 events" restated what the screen
 * below already showed, and a header that changes on every swipe draws the eye
 * away from the content.
 */
@Composable
private fun Header(running: Boolean) {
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
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            StatusDot(running)
        }
    }
    Rule()
}

/** Bottom navigation. Labels are always shown: there are only four. */
@Composable
private fun Navigation(
    current: Screen,
    onSelect: (Screen) -> Unit,
) {
    val t = LocalGruntTokens.current

    // The gesture-bar inset goes below the row, not into it: padding the bar
    // itself squeezed the labels and clipped their descenders.
    Column(
        Modifier
            .fillMaxWidth()
            .background(t.surface)
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Rule()
        NavigationBar(
            containerColor = t.surface,
            tonalElevation = 0.dp,
            windowInsets = WindowInsets(0, 0, 0, 0),
        ) {
            NavDestination("Devices", Icons.Filled.Computer, current == Screen.DEVICES) {
                onSelect(Screen.DEVICES)
            }
            NavDestination("Keys", Icons.Filled.Key, current == Screen.CREDENTIALS) {
                onSelect(Screen.CREDENTIALS)
            }
            NavDestination("Activity", Icons.Filled.History, current == Screen.LOG) {
                onSelect(Screen.LOG)
            }
            NavDestination("Settings", Icons.Filled.Settings, current == Screen.SETTINGS) {
                onSelect(Screen.SETTINGS)
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.NavDestination(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val t = LocalGruntTokens.current
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = { Icon(icon, contentDescription = label, modifier = Modifier.size(24.dp)) },
        label = { Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) },
        colors = NavigationBarItemDefaults.colors(
            selectedIconColor = t.accent,
            selectedTextColor = t.accent,
            unselectedIconColor = t.muted,
            unselectedTextColor = t.muted,
            indicatorColor = t.surface2,
        ),
    )
}

/** A dot and a word. The address itself is on the Devices screen. */
@Composable
private fun StatusDot(running: Boolean) {
    val t = LocalGruntTokens.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(9.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(if (running) t.ok else t.muted),
        )
        Spacer(Modifier.width(t.s2))
        Text(
            if (running) "Listening" else "Stopped",
            color = if (running) t.ok else t.muted,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
