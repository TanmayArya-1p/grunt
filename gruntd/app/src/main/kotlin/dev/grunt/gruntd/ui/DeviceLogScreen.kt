package dev.grunt.gruntd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.grunt.gruntd.data.ConnectionEvent
import dev.grunt.gruntd.data.Device

/**
 * One device's log, and how to point it at this phone.
 *
 * The important thing on this screen is the address block: the laptop dials the
 * phone, so that string is what has to be set on the other machine. The log
 * below it records connections that actually arrived, which is the only thing
 * that proves the path works.
 */
@Composable
fun DeviceLogScreen(
    device: Device,
    listenerAddress: String?,
    listenerPort: Int,
    inboundCount: Long,
    lastInboundAt: Long?,
    events: List<ConnectionEvent>,
    approvals: List<GruntViewModel.LogEntry>,
    onClear: () -> Unit,
    onBack: () -> Unit,
) {
    val t = LocalGruntTokens.current

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(t.s4),
    ) {
        // A proper app bar rather than a text arrow: the earlier version was a
        // bare "← Back" label with no fixed hit area, so it read as small and sat
        // inconsistently against the title's baseline.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(bottom = t.s2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = t.accent,
                    modifier = Modifier.size(26.dp),
                )
            }
            Spacer(Modifier.width(t.s1))
            Text(
                device.name,
                color = t.ink,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (events.isNotEmpty()) {
                Text(
                    "Clear",
                    color = t.accent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onClear() }
                        .padding(horizontal = t.s3, vertical = t.s2),
                )
            }
        }

        // ------------------------------------------------------------- how to use
        SectionHeader("Connect")
        VSpace(3)
        Panel {
            Column {
                Caption("Set this on the laptop:")
                VSpace(2)
                Text(
                    "GRUNT_PHONE_ENDPOINT=http://${listenerAddress ?: "phone"}:$listenerPort",
                    color = t.accent,
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                )
                VSpace(3)
                Rule()
                VSpace(2)
                LabeledRow("Inbound calls", inboundCount.toString())
                LabeledRow(
                    "Last from laptop",
                    lastInboundAt?.let { relativeAge(it) } ?: "never",
                    valueColor = if (lastInboundAt != null) t.ok else t.muted,
                )
            }
        }

        VSpace(4)

        // ------------------------------------------------------------------ log
        SectionHeader(
            "Log",
            trailing = {
                if (events.isNotEmpty()) {
                    Text(
                        "Clear",
                        color = t.accent,
                        fontSize = 15.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onClear() }
                            .padding(horizontal = t.s2, vertical = t.s1),
                    )
                }
            },
        )
        VSpace(2)

        if (events.isEmpty()) {
            Notice(
                "Nothing logged yet. Start grunt on the laptop and run a " +
                    "getInfo against this phone to see it appear.",
                color = t.muted,
            )
        } else {
            events.forEach { event ->
                EventRow(event)
                Rule()
            }
        }

        // Approval decisions live here rather than on a separate tab. "Did the
        // request arrive" and "was it approved" are one investigation, and
        // splitting them across two screens made both harder to read.
        VSpace(4)
        SectionHeader(
            "Approvals",
            trailing = {
                if (approvals.isNotEmpty()) {
                    Text("${approvals.size}", color = t.muted, fontSize = 14.sp)
                }
            },
        )
        VSpace(2)

        if (approvals.isEmpty()) {
            Caption("No signatures signed for this device yet.")
        } else {
            approvals.forEach { entry ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = t.s3),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                            .format(java.util.Date(entry.at)),
                        color = t.inkSoft,
                        fontSize = 14.sp,
                    )
                    Spacer(Modifier.width(t.s3))
                    Text(
                        entry.rpId,
                        color = t.ink,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    Pill(
                        if (entry.cached) "Cached" else entry.outcome.replaceFirstChar { it.uppercase() },
                        when {
                            !entry.cached && entry.outcome == "approved" -> t.ok
                            entry.cached -> t.warn
                            else -> t.danger
                        },
                    )
                }
                Rule()
            }
        }
    }
}

/**
 * One recorded attempt.
 *
 * The detail wraps rather than truncating: a truncated failure reason is the one
 * thing that would make this screen useless.
 */
@Composable
private fun EventRow(event: ConnectionEvent) {
    val t = LocalGruntTokens.current
    val colour = if (event.ok) t.ok else t.danger

    Column(Modifier.fillMaxWidth().padding(vertical = t.s3)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(event.time(), color = t.inkSoft, fontSize = 14.sp)
            Spacer(Modifier.width(t.s3))
            Text(
                event.outcome,
                color = colour,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Text(event.age(), color = t.muted, fontSize = 13.sp)
        }
        if (event.detail.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(event.detail, color = t.inkSoft, fontSize = 15.sp, lineHeight = 19.sp)
        }
    }
}
