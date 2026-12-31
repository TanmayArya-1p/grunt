package dev.grunt.gruntd.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.grunt.gruntd.data.ConnectionChecker
import dev.grunt.gruntd.data.ConnectionState
import dev.grunt.gruntd.data.Device
import dev.grunt.gruntd.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Which screen is showing. */
enum class Screen { DEVICES, CREDENTIALS, LOG, SETTINGS }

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

    /** Recent approval decisions, newest first. Shown on the log screen. */
    private val _log = MutableStateFlow<List<LogEntry>>(emptyList())
    val log: StateFlow<List<LogEntry>> = _log.asStateFlow()

    data class LogEntry(
        val at: Long,
        val rpId: String,
        val outcome: String,
        val cached: Boolean,
    )

    fun select(screen: Screen) {
        _screen.value = screen
    }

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
        if (_selectedDeviceId.value == id) _selectedDeviceId.value = null
        _connection.value = ConnectionState.Unknown
    }

    /**
     * Check whether the selected device is reachable.
     *
     * Updates the stored device as well, so the list can show last-known state
     * without re-checking every row.
     */
    fun checkConnection(device: Device? = null) {
        val target = device ?: currentDevice() ?: return
        _connection.value = ConnectionState.Checking
        viewModelScope.launch {
            val state = ConnectionChecker.check(target.host, target.port)
            _connection.value = state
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
