package me.onetincan.grunt.data

import android.content.Context

/**
 * Persistence for [ConnectionLog], so the evidence survives a restart.
 *
 * ## Format
 *
 * Tab-separated lines in `SharedPreferences`, matching [SettingsStore]'s device
 * list rather than adding a JSON dependency for one small record. One line per
 * event:
 *
 * ```
 * deviceId \t at \t attempt \t kind \t detail
 * ```
 *
 * `detail` is last because it is the only field that can contain anything
 * interesting, and it is sanitised on write rather than parsed defensively on
 * read.
 *
 * ## Why not a file, and why not a database
 *
 * The whole log is bounded: [ConnectionLog.MAX_PER_DEVICE] entries per device,
 * and a handful of devices. That is a few kilobytes, which `SharedPreferences`
 * handles by writing the file whole. A database would be more machinery than the
 * data justifies, and an append-only file would need its own rotation to get the
 * same bound.
 *
 * ## Failure is silent, on purpose
 *
 * A corrupt line is skipped, and a failed write is ignored. This is a diagnostic
 * aid: losing it is annoying, and crashing the app that holds the user's keys
 * because a log line was malformed is much worse than the log being short.
 */
class ConnectionLogStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Load every device's events. Never throws. */
    fun load(): Map<String, List<ConnectionEvent>> {
        val raw = prefs.getString(KEY_LOG, null) ?: return emptyMap()
        val parsed = raw.lineSequence().mapNotNull { parseLine(it) }.toList()
        if (parsed.isEmpty()) return emptyMap()

        // Regroup by device, preserving the newest-first order the log writes in.
        val grouped = LinkedHashMap<String, MutableList<ConnectionEvent>>()
        parsed.forEach { (deviceId, event) ->
            grouped.getOrPut(deviceId) { mutableListOf() } += event
        }

        // Re-apply the cap on load as well as on write. A file written by an
        // older build, or edited by hand, should not be able to grow the list
        // past what the UI expects.
        return grouped.mapValues { (_, events) -> events.take(ConnectionLog.MAX_PER_DEVICE) }
    }

    /** Write the whole log. Never throws. */
    fun save(log: Map<String, List<ConnectionEvent>>) {
        val text = buildString {
            log.forEach { (deviceId, events) ->
                events.forEach { event -> appendLine(encodeLine(deviceId, event)) }
            }
        }
        runCatching { prefs.edit().putString(KEY_LOG, text).apply() }
    }

    private fun encodeLine(deviceId: String, event: ConnectionEvent): String {
        val (kind, detail) = encodeResult(event.result)
        return listOf(
            sanitise(deviceId),
            event.at.toString(),
            event.attempt.toString(),
            kind,
            sanitise(detail),
        ).joinToString("\t")
    }

    private fun parseLine(line: String): Pair<String, ConnectionEvent>? {
        if (line.isBlank()) return null
        val parts = line.split("\t")
        if (parts.size != 5) return null

        val at = parts[1].toLongOrNull() ?: return null
        val attempt = parts[2].toIntOrNull() ?: return null
        val result = decodeResult(parts[3], parts[4]) ?: return null

        return parts[0] to ConnectionEvent(at = at, attempt = attempt, result = result)
    }

    /**
     * Flatten a [Reachability] to a kind plus a detail string.
     *
     * Written as an explicit `when` rather than reflection or a sealed-class
     * serialiser so that adding a variant is a compile error here, which is what
     * you want: a new failure mode silently defaulting to "unknown" in the log
     * would defeat the point of having one.
     */
    private fun encodeResult(result: Reachability): Pair<String, String> = when (result) {
        is Reachability.Online -> "online" to result.rttMs.toString()
        is Reachability.Refused -> "refused" to result.detail
        is Reachability.Silent -> "silent" to result.detail
        is Reachability.Unroutable -> "unroutable" to result.detail
    }

    private fun decodeResult(kind: String, detail: String): Reachability? = when (kind) {
        "online" -> Reachability.Online(detail.toLongOrNull() ?: 0L)
        "refused" -> Reachability.Refused(detail)
        "silent" -> Reachability.Silent(detail)
        "unroutable" -> Reachability.Unroutable(detail)
        // An unrecognised kind means a newer build wrote this file. Skipping the
        // line is right: guessing at what it meant would put a wrong failure
        // reason in front of someone debugging a real one.
        else -> null
    }

    /** Tabs and newlines are the field and record separators, so they cannot appear. */
    private fun sanitise(value: String): String =
        value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    companion object {
        private const val PREFS = "grunt.connectionlog"
        private const val KEY_LOG = "events"
    }
}
