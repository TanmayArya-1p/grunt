package dev.grunt.gruntd.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.grunt.gruntd.data.ConnectionChecker
import dev.grunt.gruntd.data.ConnectionEvent
import dev.grunt.gruntd.data.ConnectionLog
import dev.grunt.gruntd.data.ConnectionState
import dev.grunt.gruntd.data.Device
import dev.grunt.gruntd.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Which screen is showing. */
enum class Screen { DEVICES, CREDENTIALS, LOG, SETTINGS, DEVICE_LOG }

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

    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Unknown)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _selectedDeviceId = MutableStateFlow<String?>(null)
    val selectedDeviceId: StateFlow<String?> = _selectedDeviceId.asStateFlow()

    /** Server status reported by the running authenticator, if any. */
    private val _serverStatus = MutableStateFlow("not started")
    val serverStatus: StateFlow<String> = _serverStatus.asStateFlow()

    /** Per-device connection history. In memory only; see [ConnectionLog]. */
    val connectionLog = ConnectionLog()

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
        _connection.value = ConnectionState.Unknown
    }

    /**
     * Check whether a device is reachable.
     *
     * Every attempt is recorded in [connectionLog], including failures, so the
     * device's log shows what actually happened rather than only the latest
     * state. The list itself shows just reachable or not; the reason lives in
     * the log.
     */
    fun checkConnection(device: Device? = null) {
        val target = device ?: currentDevice() ?: return
        _connection.value = ConnectionState.Checking
        viewModelScope.launch {
            val state = ConnectionChecker.check(target.host, target.port)
            _connection.value = state

            val event = when (state) {
                is ConnectionState.Reachable -> ConnectionEvent(
                    at = System.currentTimeMillis(),
                    outcome = "Reachable",
                    detail = "${state.rttMs} ms",
                    ok = true,
                )
                is ConnectionState.Unreachable -> ConnectionEvent(
                    at = System.currentTimeMillis(),
                    outcome = "Unreachable",
                    detail = state.reason,
                    ok = false,
                )
                ConnectionState.Checking -> return@launch
                ConnectionState.Unknown -> ConnectionEvent(
                    at = System.currentTimeMillis(),
                    outcome = "Unknown",
                    detail = "the check did not complete",
                    ok = false,
                )
            }
            connectionLog.record(target.id, event)

            settings.updateDevice(
                target.copy(
                    reachable = state is ConnectionState.Reachable,
                    lastRttMs = (state as? ConnectionState.Reachable)?.rttMs,
                    lastCheckedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    fun setServerStatus(status: String) {
        _serverStatus.value = status
    }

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
