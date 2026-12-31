package dev.grunt.gruntd.ui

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
            "activity",
            trailing = {
                if (entries.isNotEmpty()) {
                    Text(
                        "clear",
                        color = t.accent,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = t.s2),
                    )
                }
            },
        )
        VSpace(3)

        if (entries.isEmpty()) {
            Notice(
                "Nothing yet. Each assertion this phone signs for appears here, " +
                    "with the site it was for.",
                color = t.muted,
            )
        } else {
            entries.forEach { entry ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = t.s2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        formatTime(entry.at),
                        color = t.muted,
                        fontSize = 11.sp,
                        modifier = Modifier.width(64.dp),
                    )
                    Text(
                        entry.rpId,
                        color = t.ink,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(t.s2))
                    Pill(
                        if (entry.cached) "cached" else entry.outcome,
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

        VSpace(4)
        if (entries.isNotEmpty()) {
            SecondaryButton("clear activity", onClick = onClear)
            VSpace(3)
        }
        Caption(
            "Kept in memory only, and bounded to the most recent " +
                "${GruntViewModel.MAX_LOG}. Restarting the app clears it.",
        )
    }
}

private fun formatTime(millis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(millis))
