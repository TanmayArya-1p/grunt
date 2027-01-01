package me.onetincan.grunt.ui

import android.app.Application
import me.onetincan.grunt.AuthenticatorService
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import me.onetincan.grunt.data.ConnectionChecker
import me.onetincan.grunt.data.ConnectionEvent
import me.onetincan.grunt.data.ConnectionLog
import me.onetincan.grunt.data.ConnectionLogStore
import me.onetincan.grunt.data.Reachability
import me.onetincan.grunt.data.Device
import me.onetincan.grunt.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Which screen is showing. */
/**
 * The app's destinations.
 *
 * Three tabs, not four. An earlier version had a separate Activity screen for
 * approval decisions, which answered the same question as a device's own log
 * ("did the request arrive, and what happened to it") but worse, because it was
 * not scoped to a device and not persisted.
 */
enum class Screen { DEVICES, CREDENTIALS, SETTINGS, DEVICE_LOG }

/**
 * The app's state holder.
 *
 * One view model for the whole app rather than one per screen: the state is
 * small, and the screens share it (a device added on one screen is shown on
 * another). Splitting it would mean synchronising copies.
 */
class GruntViewModel(app: Application) : AndroidViewModel(app) {

    val settings = SettingsStore(app)

    private val _screen = MutableStateFlow(Screen.DEVICES)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    private val _selectedDeviceId = MutableStateFlow<String?>(null)
    val selectedDeviceId: StateFlow<String?> = _selectedDeviceId.asStateFlow()

    /** Server status reported by the running authenticator, if any. */
    /**
     * The authenticator service's status, mirrored for the UI.
     *
     * Sourced from the service's own flow rather than set by hand. It used to be
     * a local `MutableStateFlow` with a setter that nothing ever called, so the
     * header read "not started" for the process's whole life even while the
     * service was listening. A status that cannot change is worse than no
     * status: it looks like information.
     */
    val serverStatus: StateFlow<String> = AuthenticatorService.status

    /**
     * Per-device connection history, persisted across restarts.
     *
     * The comment here used to say "in memory only". It now survives a restart
     * because the moment you most need it is right after a failed login, which
     * is exactly when the app gets force-stopped. See [ConnectionLog] for why
     * that is not the same thing as an audit trail.
     */
    val connectionLog = ConnectionLog(ConnectionLogStore(app))

    /**
     * Which device's log is open.
     *
     * Kept separate from [selectedDeviceId] so opening a log does not change
     * which device the list treats as current.
     */
    private val _logDeviceId = MutableStateFlow<String?>(null)
    val logDeviceId: StateFlow<String?> = _logDeviceId.asStateFlow()

    /** Recent approval decisions, newest first. Shown on the activity screen. */
    private val _log = MutableStateFlow<List<LogEntry>>(emptyList())
    val log: StateFlow<List<LogEntry>> = _log.asStateFlow()

    data class LogEntry(
        val at: Long,
        val rpId: String,
        val outcome: String,
        val cached: Boolean,
    )

    fun select(screen: Screen) {
        // Leaving the device log clears its subject, so returning to it later
        // does not reopen a device that may since have been removed.
        if (screen != Screen.DEVICE_LOG) _logDeviceId.value = null
        _screen.value = screen
    }

    /** Open the log for one device. */
    fun openDeviceLog(deviceId: String) {
        _logDeviceId.value = deviceId
        _screen.value = Screen.DEVICE_LOG
    }

    /** The device whose log is open, if it still exists. */
    fun logDevice(): Device? =
        settings.devices.value.firstOrNull { it.id == _logDeviceId.value }

    fun selectDevice(id: String?) {
        _selectedDeviceId.value = id
    }

    /** The device currently being acted on, or the first one. */
    fun currentDevice(): Device? {
        val devices = settings.devices.value
        return devices.firstOrNull { it.id == _selectedDeviceId.value } ?: devices.firstOrNull()
    }

    fun addDevice(host: String, port: Int, name: String?): Device {
        val device = settings.addDevice(host, port, name)
        _selectedDeviceId.value = device.id
        return device
    }

    fun removeDevice(id: String) {
        settings.removeDevice(id)
        // The log is keyed by device id, so it has to go too or a re-added
        // device with a recycled id would inherit stale history.
        connectionLog.clear(id)
        if (_selectedDeviceId.value == id) _selectedDeviceId.value = null
        if (_logDeviceId.value == id) _logDeviceId.value = null
    }

    /**
     * Run a bounded reachability check against a device.
     *
     * Makes a fixed number of attempts and stops on the first success, so the
     * interaction ends on its own and needs no cancel affordance. Same shape as
     * Tailscale's ping: a handful of replies, then done.
     *
     * Every attempt is logged, including the ones that fail before a later
     * success, because "it worked on the third try" is worth knowing.
     */
    fun checkConnection(device: Device? = null) {
        val target = device ?: currentDevice() ?: return
        if (_probing.value != null) return

        _probing.value = target.id
        viewModelScope.launch {
            var final: Reachability? = null

            ConnectionChecker.probe(target.host, target.port) { attempt, result ->
                connectionLog.record(
                    target.id,
                    ConnectionEvent(
                        at = System.currentTimeMillis(),
                        attempt = attempt,
                        result = result,
                    ),
                )
                final = result
            }

            val result = final
            if (result != null) {
                val everSeen = settings.devices.value
                    .firstOrNull { it.id == target.id }
                    ?.reachable == true || result is Reachability.Online

                settings.updateDevice(
                    target.copy(
                        reachable = result is Reachability.Online,
                        lastRttMs = (result as? Reachability.Online)?.rttMs,
                        lastCheckedAt = System.currentTimeMillis(),
                        state = ConnectionChecker.stateFor(result, everSeen),
                    ),
                )
            }
            _probing.value = null
        }
    }

    /** The device currently being probed, if any. */
    private val _probing = MutableStateFlow<String?>(null)
    val probing: StateFlow<String?> = _probing.asStateFlow()

    /** Record an approval decision, for the log screen. */
    fun recordDecision(rpId: String, approved: Boolean, cached: Boolean) {
        val entry = LogEntry(
            at = System.currentTimeMillis(),
            rpId = rpId,
            outcome = if (approved) "approved" else "denied",
            cached = cached,
        )
        _log.value = (listOf(entry) + _log.value).take(MAX_LOG)
    }

    fun clearLog() {
        _log.value = emptyList()
    }

    companion object {
        /** Keep the log bounded; it is a debugging aid, not an audit trail. */
        const val MAX_LOG = 200
    }
}
