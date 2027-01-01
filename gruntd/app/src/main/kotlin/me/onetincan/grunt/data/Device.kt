package me.onetincan.grunt.data

import me.onetincan.grunt.ApprovalMode

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A laptop this phone will serve.
 *
 * The address is the only thing that has to be configured, and it is a plain
 * string the user types. Nothing is discovered: the tailnet is the transport,
 * and guessing addresses would be worse than asking.
 */
data class Device(
    /** Stable id, so renames do not break references. */
    val id: String,
    /** Shown in the list. Defaults to the host part of the address. */
    val name: String,
    /** Host or IP, e.g. `100.108.177.46` or `victus.tailnet.ts.net`. */
    val host: String,
    /** Port grunt listens on. Almost always the default. */
    val port: Int = DEFAULT_PORT,
    /** Last known state, for the list badge. */
    val state: DeviceState = DeviceState.UNKNOWN,

    /** Last known reachability, kept for the log and the detail row. */
    val reachable: Boolean? = null,
    /** Round-trip time of the last successful check, milliseconds. */
    val lastRttMs: Long? = null,
    /** When the last check ran, epoch millis. */
    val lastCheckedAt: Long? = null,
) {
    val endpoint: String get() = "http://$host:$port"

    companion object {
        /**
         * The port `grunt` dials by default, and what `GRUNT_PHONE_ENDPOINT`
         * is usually set to on the laptop.
         */
        const val DEFAULT_PORT = 50051
    }
}

/**
 * Persisted app settings.
 *
 * Backed by `SharedPreferences`, which is enough for a handful of values and
 * needs no schema. Nothing here is secret, so it is not encrypted; if a value
 * ever becomes sensitive it belongs in the Keystore, not here.
 */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _devices = MutableStateFlow(loadDevices())
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    private val _themeMode = MutableStateFlow(prefs.getString(KEY_THEME, "SYSTEM") ?: "SYSTEM")
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    private val _cacheWindowMinutes = MutableStateFlow(prefs.getInt(KEY_CACHE_MINUTES, 15))
    val cacheWindowMinutes: StateFlow<Int> = _cacheWindowMinutes.asStateFlow()

    private val _serverEnabled = MutableStateFlow(prefs.getBoolean(KEY_SERVER_ENABLED, true))
    val serverEnabled: StateFlow<Boolean> = _serverEnabled.asStateFlow()

    /**
     * Whether the first-run checklist has been completed.
     *
     * Not the same as "permissions are granted": those are re-read from the
     * platform every time, because they can be revoked in system settings while
     * the app is backgrounded. This flag only records that the user has been
     * through the introduction.
     */
    private val _onboarded = MutableStateFlow(prefs.getBoolean(KEY_ONBOARDED, false))
    val onboarded: StateFlow<Boolean> = _onboarded.asStateFlow()

    fun setOnboarded(done: Boolean) {
        _onboarded.value = done
        prefs.edit().putBoolean(KEY_ONBOARDED, done).apply()
    }

    /**
     * How a signature is approved.
     *
     * Defaults to [ApprovalMode.SHAKE]: a real gesture, but one that works from
     * the lock screen, which is where the phone is when a passkey is wanted.
     * See the enum for why the modes cannot be mixed.
     *
     * A stale value from an older install is respected rather than overwritten;
     * silently changing a security setting on upgrade would be worse than an
     * inconvenient one.
     */
    private val _approvalMode = MutableStateFlow(
        ApprovalMode.fromName(prefs.getString(KEY_APPROVAL_MODE, null)),
    )
    val approvalMode: StateFlow<ApprovalMode> = _approvalMode.asStateFlow()

    fun setApprovalMode(mode: ApprovalMode) {
        _approvalMode.value = mode
        prefs.edit().putString(KEY_APPROVAL_MODE, mode.name).apply()
    }

    // ------------------------------------------------------------------ devices

    /**
     * Add a device from a typed host.
     *
     * The name defaults to the host, which is what the user just typed and what
     * they will recognise.
     */
    fun addDevice(host: String, port: Int = Device.DEFAULT_PORT, name: String? = null): Device {
        val clean = host.trim()
        require(clean.isNotEmpty()) { "host is empty" }
        require(port in 1..65535) { "port $port is out of range" }

        val device = Device(
            id = "dev-${System.currentTimeMillis()}",
            name = name?.trim()?.ifEmpty { null } ?: clean,
            host = clean,
            port = port,
        )
        val next = _devices.value.filterNot { it.host == clean && it.port == port } + device
        persistDevices(next)
        return device
    }

    fun updateDevice(device: Device) {
        val next = _devices.value.map { if (it.id == device.id) device else it }
        persistDevices(next)
    }

    fun removeDevice(id: String) {
        persistDevices(_devices.value.filterNot { it.id == id })
    }

    private fun persistDevices(list: List<Device>) {
        _devices.value = list
        prefs.edit()
            .putString(
                KEY_DEVICES,
                list.joinToString("\n") { "${it.id}\t${it.name}\t${it.host}\t${it.port}" },
            )
            .apply()
    }

    /**
     * Load devices, ignoring anything malformed.
     *
     * A corrupt line is skipped rather than throwing: losing a list of laptops
     * is annoying, but crashing on startup because of one bad row is worse.
     */
    private fun loadDevices(): List<Device> {
        val raw = prefs.getString(KEY_DEVICES, null) ?: return emptyList()
        return raw.lineSequence().mapNotNull { line ->
            val parts = line.split("\t")
            if (parts.size != 4) return@mapNotNull null
            val port = parts[3].toIntOrNull() ?: return@mapNotNull null
            Device(id = parts[0], name = parts[1], host = parts[2], port = port)
        }.toList()
    }

    // ----------------------------------------------------------------- settings

    fun setThemeMode(mode: String) {
        _themeMode.value = mode
        prefs.edit().putString(KEY_THEME, mode).apply()
    }

    fun setCacheWindowMinutes(minutes: Int) {
        _cacheWindowMinutes.value = minutes
        prefs.edit().putInt(KEY_CACHE_MINUTES, minutes).apply()
    }

    fun setServerEnabled(enabled: Boolean) {
        _serverEnabled.value = enabled
        prefs.edit().putBoolean(KEY_SERVER_ENABLED, enabled).apply()
    }

    companion object {
        private const val PREFS = "grunt.settings"
        private const val KEY_DEVICES = "devices"
        private const val KEY_THEME = "theme"
        private const val KEY_CACHE_MINUTES = "cacheMinutes"
        private const val KEY_SERVER_ENABLED = "serverEnabled"
        private const val KEY_APPROVAL_MODE = "approvalMode"
        private const val KEY_ONBOARDED = "onboarded"
    }
}
