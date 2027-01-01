package me.onetincan.grunt.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One connection attempt against a device.
 *
 * @param at epoch millis, when the check ran.
 * @param attempt which attempt in the burst this was, 1-based.
 * @param result what happened. Carries the specific reason rather than a
 *   boolean, so the log can say "daemon not running" instead of "failed".
 */
data class ConnectionEvent(
    val at: Long,
    val attempt: Int,
    val result: Reachability,
) {
    /** Short label for the log row. */
    val outcome: String
        get() = when (result) {
            is Reachability.Online -> "Online"
            is Reachability.Refused -> "Refused"
            is Reachability.Silent -> "No reply"
            is Reachability.Unroutable -> "Unroutable"
        }

    /** The reason, or the round trip on success. */
    val detail: String get() = result.describe()

    /** Whether it succeeded, for colouring and counting. */
    val ok: Boolean get() = result is Reachability.Online

    /**
     * `14:32:07.123` for display.
     *
     * Milliseconds are included because checks can be run back to back, and a
     * log where every line reads the same second is useless for telling them
     * apart.
     */
    fun time(): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(at))

    /** `2027-01-01 14:32:07`, for a full timestamp. */
    fun timestamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(at))

    /** `just now`, `3m ago`, `2h ago`, `4d ago`. */
    fun age(now: Long = System.currentTimeMillis()): String {
        val seconds = ((now - at) / 1000).coerceAtLeast(0)
        return when {
            seconds < 10 -> "just now"
            seconds < 60 -> "${seconds}s ago"
            seconds < 3600 -> "${seconds / 60}m ago"
            seconds < 86_400 -> "${seconds / 3600}h ago"
            else -> "${seconds / 86_400}d ago"
        }
    }
}

/**
 * Connection history, per device.
 *
 * Bounded. This is a diagnostic aid: it answers "did that check actually run,
 * and what did it say" without leaving the app, which matters because the
 * failure is usually on the other machine and the phone is what the user is
 * holding.
 *
 * ## Persisted, but not an audit trail
 *
 * It used to be in memory only, on the reasoning that a log which survives
 * restarts invites being treated as an audit trail. That reasoning lost to the
 * practical case: the moment you most need the log is after a failed login, and
 * a failed login is exactly when you force-stop the app, retry, and lose the
 * evidence. A diagnostic that vanishes when you go looking for it is not one.
 *
 * It is still not an audit log, and the UI says so rather than being coy about
 * it: entries are capped, they record connection *checks* rather than every
 * request the daemon served, and the whole file is deleted with the app. The
 * approvals list on the device screen is the record of what was actually signed.
 */
class ConnectionLog(private val store: ConnectionLogStore? = null) {

    private val byDevice = MutableStateFlow<Map<String, List<ConnectionEvent>>>(
        // Load synchronously: the log is small, and a screen that renders empty
        // and then fills in flickers for no benefit.
        store?.load() ?: emptyMap(),
    )

    /** All events for a device, newest first. */
    fun events(deviceId: String): StateFlow<Map<String, List<ConnectionEvent>>> = byDevice.asStateFlow()

    /** The events for one device, newest first. */
    fun forDevice(deviceId: String): List<ConnectionEvent> = byDevice.value[deviceId] ?: emptyList()

    /** The most recent event for a device, if any. */
    fun latest(deviceId: String): ConnectionEvent? = byDevice.value[deviceId]?.firstOrNull()

    /** Record an attempt. */
    fun record(deviceId: String, event: ConnectionEvent) {
        val current = byDevice.value
        val forThis = current[deviceId] ?: emptyList()
        // Newest first, so the detail view reads top-down without reversing.
        val next = current + (deviceId to (listOf(event) + forThis).take(MAX_PER_DEVICE))
        byDevice.value = next
        store?.save(next)
    }

    /** Forget one device's history, e.g. when it is removed. */
    fun clear(deviceId: String) {
        val next = byDevice.value - deviceId
        byDevice.value = next
        store?.save(next)
    }

    /** Forget everything. */
    fun clearAll() {
        byDevice.value = emptyMap()
        store?.save(emptyMap())
    }

    companion object {
        /**
         * Enough to see a pattern, not so many that the screen becomes a wall.
         * At one entry per check this is hundreds of attempts.
         */
        const val MAX_PER_DEVICE = 100
    }
}
