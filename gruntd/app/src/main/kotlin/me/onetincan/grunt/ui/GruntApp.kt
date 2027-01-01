package me.onetincan.grunt.ui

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
import me.onetincan.grunt.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.onetincan.grunt.ApprovalMode
import me.onetincan.grunt.CredentialsState
import me.onetincan.grunt.AuthenticatorService
import me.onetincan.grunt.StoredCredential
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
    /**
     * The full load outcome, not just the list.
     *
     * Passed alongside [credentials] rather than replacing it because most
     * screens only need the items. The credential screen needs to know whether
     * "empty" means "nothing registered" or "could not be decrypted", which are
     * very different things to tell someone.
     */
    credentialsState: CredentialsState,
    biometricStatus: String,
    tailnetAddress: String?,
    serverStatus: String,
    inboundCount: Long,
    lastInboundAt: Long?,
    approvals: List<GruntViewModel.LogEntry>,
    onDeleteCredential: (StoredCredential) -> Unit,
    onRestartServer: () -> Unit,
    onEnrolBiometrics: () -> Unit,
    onboarded: Boolean,
    requirements: List<me.onetincan.grunt.RequirementState>,
    hasAccelerometer: Boolean,
    onGrant: (me.onetincan.grunt.Requirement) -> Unit,
    onRecheckPermissions: () -> Unit,
    onFinishOnboarding: () -> Unit,
    onApproveRequest: () -> Unit,
    onDenyRequest: () -> Unit,
) {
    val t = LocalGruntTokens.current
    val screen by vm.screen.collectAsState()
    val approvalMode by vm.settings.approvalMode.collectAsState()

    // A pending request takes over the entire app. It is the one thing that
    // matters while it is live, and it must not be reachable-around: a user who
    // taps away to Settings and forgets has a request sitting until it expires.
    val pending by me.onetincan.grunt.ApprovalRequest.pending.collectAsState()
    if (pending != null) {
        ApprovalScreen(
            onApprove = onApproveRequest,
            onDeny = onDenyRequest,
        )
        return
    }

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
        topBar = { Header(status = serverStatus, mode = approvalMode) },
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
            // The approval mode is stated once, in the header, where it is
            // always visible. It deliberately does not appear as a banner on
            // every tab: the header is the device-identity block, and mode is
            // part of the device's identity, so it belongs there rather than
            // repeated as a warning.
            if (screen == Screen.DEVICE_LOG) {
                val device = vm.logDevice()
                // Writing state during composition is the classic source of a
                // tap that appears to do nothing. The fallback renders instead,
                // and the navigation happens in an effect.
                LaunchedEffect(device) {
                    if (device == null) vm.select(Screen.DEVICES)
                }
                if (device != null) {
                    DeviceLogScreen(
                        device = device,
                        listenerAddress = tailnetAddress,
                        listenerPort = AuthenticatorService.PORT,
                        inboundCount = inboundCount,
                        lastInboundAt = lastInboundAt,
                        events = vm.connectionLog.forDevice(device.id),
                        approvals = approvals,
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
                            inboundCount = inboundCount,
                            lastInboundAt = lastInboundAt,
                        )
                        Screen.CREDENTIALS -> CredentialsScreen(
                            credentials = credentials,
                            state = credentialsState,
                            onDelete = onDeleteCredential,
                        )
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
    Screen.SETTINGS,
)

/**
 * The header: the mascot, the app name, and what the authenticator is doing.
 *
 * No per-screen subtitle. "1 device" and "0 events" restated what the screen
 * below already showed, and a header that changes on every swipe draws the eye
 * away from the content.
 */
@Composable
private fun Header(status: String, mode: ApprovalMode) {
    val t = LocalGruntTokens.current
    Column(
        Modifier
            .fillMaxWidth()
            .background(t.bg)
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = t.s4, vertical = t.s3),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The mascot, to the left of the wordmark, in its own colours.
            //
            // `tint = Color.Unspecified` is required, not cosmetic: Material's
            // Icon applies a default tint from the theme when none is given,
            // which recolours the artwork's black outline to the accent and
            // turns the whole figure blue. Unspecified means "draw the drawable
            // as authored".
            Icon(
                painter = painterResource(R.drawable.ic_mascot_mark),
                contentDescription = null,
                tint = Color.Unspecified,
                modifier = Modifier.size(32.dp),
            )
            Spacer(Modifier.width(t.s2))
            Text(
                "grunt",
                color = t.accent,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            StatusDot(status)
        }

        Spacer(Modifier.height(t.s2))

        // The approval mode, in the header, on every screen.
        //
        // This was deliberately absent: the comment that used to live here said
        // repeating the caveat "turned the app into a nag". That reasoning does
        // not hold for this product. A YubiKey tells you nothing because its
        // posture is fixed. Here the posture is a setting, and `None` means any
        // process on the tailnet can obtain a signature. That is not a caveat
        // about the app, it is the device's configuration, and a user should not
        // have to scroll into Settings to find out which one is active.
        //
        // Amber, not red: it is a deliberate choice, not a fault. Red is
        // reserved for things that are broken.
        //
        // Indented to the wordmark's left edge rather than the row's, so the
        // line reads as a subtitle of "grunt" instead of floating under the
        // mascot. The offset is the icon plus the gap, which is why it is
        // written as those two values rather than a magic number.
        Spacer(Modifier.width(32.dp + t.s2))
        ModeLine(mode)
    }
    Rule()
}

/**
 * The configured approval mode, as a single line.
 *
 * Colour alone would not carry this: the three semantic colours have almost
 * identical luminance, so in grayscale they collapse to the same grey. The
 * glyph is the second channel, which is what makes this readable in sunlight and
 * for anyone who cannot separate the hues.
 */
@Composable
private fun ModeLine(mode: ApprovalMode) {
    val t = LocalGruntTokens.current
    val colour = if (mode == ApprovalMode.BIOMETRIC) t.inkSoft else t.warn

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            when (mode) {
                ApprovalMode.BIOMETRIC -> "\u25CF"  // filled
                ApprovalMode.SHAKE -> "\u25D0"      // half
                ApprovalMode.AUTO -> "\u25CB"       // hollow
            },
            color = colour,
            fontSize = 11.sp,
        )
        Spacer(Modifier.width(t.s2))
        Text(
            // "None approvals" is not English, and the mode name alone does not
            // say what it governs. This does, in three words.
            when (mode) {
                ApprovalMode.BIOMETRIC -> "asks for fingerprint"
                ApprovalMode.SHAKE -> "asks for a shake"
                ApprovalMode.AUTO -> "signs without asking"
            },
            color = colour,
            fontSize = 14.sp,
        )
    }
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
            NavDestination("Passkeys", Icons.Filled.Key, current == Screen.CREDENTIALS) {
                onSelect(Screen.CREDENTIALS)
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

/**
 * A dot and a word, from the service's own status string.
 *
 * "listening" is the only state that earns green. Everything else, starting,
 * stopped, failed: is amber or grey, because a user who sees green and then
 * gets no signature has been actively misled.
 *
 * The dot's *shape* carries the state as well as its colour. The semantic
 * colours here have nearly identical luminance, so in grayscale, or for anyone
 * who cannot separate the hues: three filled circles at different colours are
 * three identical dots. Filled, ring and cross stay distinct in any rendering.
 */
@Composable
private fun StatusDot(status: String) {
    val t = LocalGruntTokens.current
    val listening = status.startsWith("listening", ignoreCase = true)
    val failed = status.startsWith("failed", ignoreCase = true)
    val starting = status.startsWith("starting", ignoreCase = true)

    val colour = when {
        listening -> t.ok
        failed -> t.danger
        else -> t.warn
    }
    val glyph = when {
        listening -> "\u25CF"   // filled: working
        failed -> "\u2715"      // cross: broken
        starting -> "\u25D4"    // partial: in progress
        else -> "\u25CB"        // hollow: stopped
    }
    // `not started` and `starting…` are different states and were rendered
    // identically. One is a fault to fix; the other is one to wait through.
    val label = when {
        listening -> "Listening"
        failed -> "Failed"
        starting -> "Starting"
        status == "not started" -> "Stopped"
        else -> status.take(20)
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(glyph, color = colour, fontSize = 13.sp)
        Spacer(Modifier.width(t.s2))
        Text(
            label,
            color = colour,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
