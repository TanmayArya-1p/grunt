package me.onetincan.grunt.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.onetincan.grunt.ApprovalNotification
import me.onetincan.grunt.ApprovalRequest
import me.onetincan.grunt.R
import kotlinx.coroutines.delay

/**
 * The approval screen.
 *
 * This is the app. Everything else configures it; this is the moment it earns
 * its place. A signature is being requested and the phone has to ask a human.
 *
 * ## What it shows and why
 *
 * The **origin** is the largest thing on the screen, in full, monospace. Not
 * truncated, not the relying party's display name: the string that is actually
 * being signed for. A phishing site's whole job is to look like another, and
 * the one defence is that this screen is drawn by the phone rather than by the
 * laptop making the request.
 *
 * It also states whether the key is **hardware-bound**, because that is the
 * difference between "the secure element refuses to sign without you" and "this
 * app decided you were present". A user choosing between approval modes
 * deserves to see which one is live at the moment it matters.
 *
 * ## Why it is a screen and not a notification
 *
 * A notification can be drawn over by other apps, collapses when another
 * arrives, and shows one truncated line. The premise of this project is that
 * the phone has a screen the laptop cannot reach; if approval happens in a
 * notification, that premise is unused.
 */
@Composable
fun ApprovalScreen(
    onApprove: () -> Unit,
    onDeny: () -> Unit,
) {
    val t = LocalGruntTokens.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val request = ApprovalRequest.current

    // Counts down so the wait is visible rather than an unexplained pause. The
    // request expires on its own, and a user staring at a still screen for
    // twenty seconds assumes it has hung.
    var remainingMs by remember { mutableLongStateOf(request?.timeoutMs ?: 0L) }
    LaunchedEffect(request?.receivedAt) {
        val deadline = (request?.receivedAt ?: 0L) + (request?.timeoutMs ?: 0L)
        while (true) {
            val left = deadline - System.currentTimeMillis()
            remainingMs = left.coerceAtLeast(0)
            if (left <= 0) break
            delay(250)
        }
    }

    if (request == null) return

    val secondsLeft = (remainingMs / 1000).toInt()
    val progress by animateFloatAsState(
        targetValue = if (request.timeoutMs > 0) {
            remainingMs.toFloat() / request.timeoutMs.toFloat()
        } else {
            0f
        },
        label = "countdown",
    )

    Column(
        Modifier
            .fillMaxSize()
            .background(t.bg)
            .padding(t.s5),
    ) {
        Spacer(Modifier.height(t.s4))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(R.drawable.ic_mascot_mark),
                contentDescription = null,
                tint = t.accent,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(t.s2))
            Text(
                "Signature requested",
                color = t.muted,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        Spacer(Modifier.weight(1f))

        // ------------------------------------------------------------- origin
        //
        // The identifier is what the user is being asked to trust, so how it is
        // framed is part of the decision. A domain is recognisable and can be
        // checked against the address bar; `pam://victos` is a local convention
        // that nothing vouches for. They are not shown the same way.
        Column(Modifier.fillMaxWidth()) {
            Text(
                request.relyingParty.heading,
                color = t.muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.5.sp,
            )
            Spacer(Modifier.height(t.s2))
            Text(
                request.relyingParty.display,
                color = t.ink,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 34.sp,
                modifier = Modifier.fillMaxWidth(),
            )
            request.relyingParty.explanation?.let { explanation ->
                Spacer(Modifier.height(t.s3))
                Text(
                    explanation,
                    color = t.muted,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
            }
            if (request.rpId != request.origin) {
                Spacer(Modifier.height(t.s2))
                Text(
                    "relying party: ${request.rpId}",
                    color = t.muted,
                    fontSize = 14.sp,
                )
            }
        }

        Spacer(Modifier.height(t.s5))

        // -------------------------------------------------------- key backing
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(t.radius))
                .background(t.surface)
                .border(1.dp, t.line, RoundedCornerShape(t.radius))
                .padding(t.s3),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = if (request.hardwareBound) Icons.Filled.Lock else Icons.Filled.WarningAmber,
                contentDescription = null,
                tint = if (request.hardwareBound) t.ok else t.warn,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(t.s3))
            Text(
                if (request.hardwareBound) {
                    "The key is held in this phone's secure hardware and cannot " +
                        "be copied off it."
                } else {
                    "Shake-to-approve is checked by the app, not by the phone's " +
                        "hardware. Anyone holding this phone can approve."
                },
                color = if (request.hardwareBound) t.inkSoft else t.warn,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )
        }

        Spacer(Modifier.weight(1f))

        // ---------------------------------------------------------- countdown
        Column(Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(t.line),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(progress.coerceIn(0f, 1f))
                        .height(3.dp)
                        .background(if (secondsLeft <= 5) t.warn else t.accent),
                )
            }
            Spacer(Modifier.height(t.s2))
            Text(
                if (secondsLeft > 0) "Expires in ${secondsLeft}s" else "Expired",
                color = if (secondsLeft <= 5) t.warn else t.muted,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(t.s4))

        // ------------------------------------------------------------- actions
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(t.s3),
        ) {
            DenyButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    ApprovalNotification.dismiss(context)
                    onDeny()
                },
            )
            ApproveButton(
                modifier = Modifier.weight(1f),
                onClick = {
                    ApprovalNotification.dismiss(context)
                    onApprove()
                },
            )
        }

        Spacer(Modifier.height(t.s3))
        Text(
            if (request.hardwareBound) {
                "Approving will ask for your fingerprint."
            } else {
                "You can also shake the phone twice instead."
            },
            color = t.muted,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Deny, on the left and visually quiet.
 *
 * The safe action should never be the more attractive one. A green Approve and
 * a grey Deny is the right weight: mis-tapping Deny costs one retry, mis-tapping
 * Approve costs a signature.
 */
@Composable
private fun DenyButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val t = LocalGruntTokens.current
    Box(
        modifier
            .clip(RoundedCornerShape(t.radius))
            .border(1.dp, t.line, RoundedCornerShape(t.radius))
            .androidxClickable(onClick)
            .padding(vertical = t.s4),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "Deny",
            color = t.inkSoft,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun ApproveButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val t = LocalGruntTokens.current
    Box(
        modifier
            .clip(RoundedCornerShape(t.radius))
            .background(t.accent)
            .androidxClickable(onClick)
            .padding(vertical = t.s4),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "Approve",
            color = t.onAccent,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

private fun Modifier.androidxClickable(onClick: () -> Unit): Modifier =
    this.then(clickable(onClick = onClick))
