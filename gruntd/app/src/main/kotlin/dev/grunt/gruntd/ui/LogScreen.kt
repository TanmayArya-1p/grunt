package dev.grunt.gruntd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A record of approval decisions.
 *
 * This is a debugging aid, not an audit trail: it lives in memory and is gone
 * when the app is killed. It exists because "did the phone actually receive
 * that request" is the first question when an assertion fails, and without this
 * the only answer is logcat.
 */
@Composable
fun LogScreen(
    entries: List<GruntViewModel.LogEntry>,
    onClear: () -> Unit,
) {
    val t = LocalGruntTokens.current

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(t.s4),
    ) {
        SectionHeader(
            "Activity",
            trailing = {
                if (entries.isNotEmpty()) {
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
        VSpace(3)

        if (entries.isEmpty()) {
            Notice("No activity yet.", color = t.muted)
        } else {
            entries.forEach { entry ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = t.s2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        formatTime(entry.at),
                        color = t.inkSoft,
                        fontSize = 16.sp,
                        modifier = Modifier.width(64.dp),
                    )
                    Text(
                        entry.rpId,
                        color = t.ink,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(t.s2))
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

private fun formatTime(millis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(millis))
