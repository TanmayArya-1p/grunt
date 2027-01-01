package me.onetincan.grunt.ui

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.onetincan.grunt.R
import me.onetincan.grunt.RequirementState

/**
 * First-run setup.
 *
 * Shown until nothing essential is missing. Each row states what the app needs
 * and why, and offers the only action that can fix it; a requirement that the
 * hardware cannot satisfy says so instead of asking.
 *
 * This exists because every permission here fails silently. Notifications off
 * means a request is never seen, and the user would reasonably conclude the app
 * is broken rather than that a toggle is off.
 */
@Composable
fun OnboardingScreen(
    requirements: List<RequirementState>,
    hasAccelerometer: Boolean,
    onGrant: (me.onetincan.grunt.Requirement) -> Unit,
    onRecheck: () -> Unit,
    onContinue: () -> Unit,
) {
    val t = LocalGruntTokens.current
    val ready = requirements.none { it.requirement.essential && it.needsAction }

    Column(
        Modifier
            .fillMaxSize()
            .background(t.bg)
            .verticalScroll(rememberScrollState())
            .padding(t.s5),
    ) {
        // ------------------------------------------------------------ masthead
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(R.drawable.ic_mascot_mark),
                contentDescription = null,
                tint = t.accent,
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.width(t.s3))
            Column {
                Text(
                    "grunt",
                    color = t.accent,
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "passkey authenticator",
                    color = t.inkSoft,
                    fontSize = 15.sp,
                )
            }
        }

        VSpace(5)

        Text(
            "Before you start",
            color = t.ink,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
        )
        VSpace(2)
        Caption(
            "grunt keeps your passkeys on this phone and signs for your laptop " +
                "over your tailnet. It needs two things from you.",
        )

        VSpace(5)

        // --------------------------------------------------------- requirements
        requirements.forEach { state ->
            RequirementRow(state, onGrant)
            VSpace(3)
        }

        // The accelerometer is worth stating rather than asking for: there is no
        // permission for it, and no way to add one if the phone lacks the
        // hardware.
        if (!hasAccelerometer) {
            Notice(
                "This phone has no accelerometer, so shake-to-approve is " +
                    "unavailable. Use fingerprint approval instead.",
                color = t.warn,
            )
            VSpace(3)
        }

        VSpace(2)

        Row(horizontalArrangement = Arrangement.spacedBy(t.s2)) {
            SecondaryButton("Check again", onClick = onRecheck)
            if (ready) {
                PrimaryButton("Continue", onClick = onContinue)
            }
        }

        VSpace(4)
        Caption(
            "You can change all of this later in Settings. The app refuses to " +
                "sign anything until notifications are allowed, because a request " +
                "you never see cannot be approved.",
        )
    }
}

/**
 * One requirement.
 *
 * Three states, not two: satisfied, needs action, and cannot be satisfied on
 * this device. Collapsing the last into "needs action" would ask the user to
 * do something impossible.
 */
@Composable
private fun RequirementRow(
    state: RequirementState,
    onGrant: (me.onetincan.grunt.Requirement) -> Unit,
) {
    val t = LocalGruntTokens.current
    val unmet = state.needsAction

    Panel {
        Row(verticalAlignment = Alignment.Top) {
            Icon(
                imageVector = when {
                    state.satisfied -> Icons.Filled.CheckCircle
                    state.unavailableReason != null -> Icons.Filled.ErrorOutline
                    else -> Icons.Filled.ErrorOutline
                },
                contentDescription = null,
                tint = when {
                    state.satisfied -> t.ok
                    state.unavailableReason != null -> t.muted
                    else -> t.warn
                },
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(t.s3))
            Column(Modifier.weight(1f)) {
                Text(
                    state.requirement.title,
                    color = t.ink,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
                VSpace(1)
                Text(
                    state.unavailableReason ?: state.requirement.reason,
                    color = t.inkSoft,
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                )
                if (unmet) {
                    VSpace(3)
                    SecondaryButton(
                        text = if (state.requirement.essential) "Allow" else "Set up",
                        color = t.accent,
                        onClick = { onGrant(state.requirement) },
                    )
                }
            }
            if (state.requirement.essential && unmet) {
                Spacer(Modifier.width(t.s2))
                Pill("Required", t.warn)
            }
        }
    }
}

/** A small round status dot, used where a full row would be too much. */
@Composable
fun StatusPip(colour: androidx.compose.ui.graphics.Color) {
    Box(
        Modifier
            .size(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(colour),
    )
}
