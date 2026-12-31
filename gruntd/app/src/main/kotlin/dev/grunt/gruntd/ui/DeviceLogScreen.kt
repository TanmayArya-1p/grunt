package dev.grunt.gruntd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Icon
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
 * The connection log for one device.
 *
 * A separate screen rather than an expander on the device row: the list stays
 * scannable, and a long history gets the whole display instead of a cramped
 * inset. This is where the failure reason lives, since it is the thing you
 * actually came to read.
 */
@Composable
fun DeviceLogScreen(
    device: Device,
    events: List<ConnectionEvent>,
    onBack: () -> Unit,
    onClear: () -> Unit,
) {
    val t = LocalGruntTokens.current

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(t.s4),
    ) {
        // A back row rather than relying on the platform back gesture, so the
        // way out is visible.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(bottom = t.s3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.ArrowBack,
                contentDescription = "Back",
                tint = t.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onBack() }
                    .padding(4.dp),
            )
            Spacer(Modifier.width(t.s2))
            Text(
                device.name,
                color = t.ink,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (events.isNotEmpty()) {
                Text(
                    "Clear",
                    color = t.accent,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onClear() }
                        .padding(horizontal = t.s2, vertical = t.s1),
                )
            }
        }

        SectionHeader("Connection")
        VSpace(3)
        Panel {
            Column {
                LabeledRow("Address", "${device.host}:${device.port}")
                LabeledRow("Endpoint", device.endpoint)
                LabeledRow(
                    "Last known",
                    when {
                        device.lastCheckedAt == null -> "never checked"
                        device.reachable == true -> "reachable, ${device.lastRttMs ?: 0} ms"
                        else -> "unreachable"
                    },
                    valueColor = when {
                        device.lastCheckedAt == null -> t.muted
                        device.reachable == true -> t.ok
                        else -> t.danger
                    },
                )
            }
        }

        VSpace(4)

        SectionHeader(
            "Attempts",
            trailing = {
                if (events.isNotEmpty()) {
                    Text("${events.size}", color = t.muted, fontSize = 14.sp)
                }
            },
        )
        VSpace(2)

        if (events.isEmpty()) {
            Notice(
                "Nothing logged yet. Check the connection from the devices screen.",
                color = t.muted,
            )
        } else {
            events.forEach { event ->
                EventRow(event)
                Rule()
            }
        }
    }
}

/**
 * One attempt.
 *
 * The reason is the point of this screen, so it is the widest element and wraps
 * rather than truncating: "connection refused (is grunt running?)" is the whole
 * answer, and cutting it off would waste the check.
 */
@Composable
private fun EventRow(event: ConnectionEvent) {
    val t = LocalGruntTokens.current
    val colour = if (event.ok) t.ok else t.danger

    Column(Modifier.fillMaxWidth().padding(vertical = t.s3)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                event.time(),
                color = t.muted,
                fontSize = 13.sp,
            )
            Spacer(Modifier.width(t.s3))
            Text(
                event.outcome,
                color = colour,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Text(
                event.age(),
                color = t.muted,
                fontSize = 12.sp,
            )
        }
        if (event.detail.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                event.detail,
                color = t.inkSoft,
                fontSize = 14.sp,
                lineHeight = 19.sp,
            )
        }
    }
}
