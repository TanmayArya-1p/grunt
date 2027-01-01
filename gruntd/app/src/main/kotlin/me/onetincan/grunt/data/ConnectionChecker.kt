package me.onetincan.grunt.data

import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * How a saved device relates to this phone.
 *
 * Three states, not two. The important one is [REMEMBERED]: a laptop that is
 * merely asleep, or off, must not look broken. Collapsing it into "unreachable"
 * makes a normal overnight state read as a failure, and the user goes looking
 * for a problem that is not there.
 *
 * Borrowed from KDE Connect, which models pairing the same way.
 */
enum class DeviceState {
    /** Saved, but nothing has been tried yet. */
    UNKNOWN,

    /** A check is running. */
    CHECKING,

    /** Something is listening and answering. */
    ONLINE,

    /** Saved and previously seen, but not answering now. Normal for a laptop. */
    REMEMBERED,

    /** Configured wrongly: no such host, or no route. Worth fixing. */
    MISCONFIGURED,
}

/**
 * The result of a reachability check.
 *
 * Carries a specific reason rather than a boolean. "connection refused" and "no
 * such host" are different problems with different fixes, and a bare "failed"
 * tells the user nothing they can act on.
 */
sealed interface Reachability {
    data class Online(val rttMs: Long) : Reachability

    /**
     * The host answered but nothing is listening on the port.
     *
     * Almost always means the daemon is not running on the laptop, which is
     * actionable: start it.
     */
    data class Refused(val detail: String) : Reachability

    /**
     * The host did not answer at all.
     *
     * A sleeping or powered-off laptop. Not an error.
     */
    data class Silent(val detail: String) : Reachability

    /**
     * The address does not resolve or has no route.
     *
     * A configuration problem: a typo, or the phone is off the tailnet.
     */
    data class Unroutable(val detail: String) : Reachability

    /** One line for the UI. */
    fun describe(): String = when (this) {
        is Online -> "$rttMs ms"
        is Refused -> detail
        is Silent -> detail
        is Unroutable -> detail
    }

    /** True when the failure is the user's configuration rather than timing. */
    fun looksMisconfigured(): Boolean = this is Unroutable
}

/**
 * Checks whether a laptop's daemon is answering.
 *
 * A TCP connect, not an ICMP ping: a ping proves the host is up but not that
 * the daemon is listening, and "the address is right but nothing is running" is
 * the failure people actually hit.
 */
object ConnectionChecker {

    /** How long to wait for the handshake. */
    const val TIMEOUT_MS = 4_000

    /**
     * How many attempts a single check makes.
     *
     * Bounded, so the interaction ends on its own and needs no cancel button.
     * Same shape as Tailscale's ping: a fixed number of replies and then stop.
     */
    const val ATTEMPTS = 3

    suspend fun check(host: String, port: Int, timeoutMs: Int = TIMEOUT_MS): Reachability =
        withContext(Dispatchers.IO) {
            val started = System.nanoTime()
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), timeoutMs)
                }
                Reachability.Online((System.nanoTime() - started) / 1_000_000)
            } catch (e: UnknownHostException) {
                Reachability.Unroutable("no such host: $host")
            } catch (e: NoRouteToHostException) {
                Reachability.Unroutable("no route to $host")
            } catch (e: ConnectException) {
                // The host answered, so the address is right; nothing is
                // listening on that port.
                Reachability.Refused("daemon not running on port $port")
            } catch (e: SocketTimeoutException) {
                Reachability.Silent("no reply in ${timeoutMs}ms")
            } catch (e: SecurityException) {
                Reachability.Silent("network permission denied")
            } catch (e: Exception) {
                Reachability.Silent(e.message ?: "unreachable")
            }
        }

    /**
     * Run a bounded burst of checks, reporting each as it completes.
     *
     * Self-terminating: it stops after [ATTEMPTS] or as soon as one succeeds,
     * so the caller never has to cancel it.
     */
    suspend fun probe(
        host: String,
        port: Int,
        onAttempt: (attempt: Int, result: Reachability) -> Unit,
    ) {
        repeat(ATTEMPTS) { index ->
            val result = check(host, port)
            onAttempt(index + 1, result)
            if (result is Reachability.Online) return
        }
    }

    /** Map a result onto the device state the UI shows. */
    fun stateFor(result: Reachability, everSeen: Boolean): DeviceState = when (result) {
        is Reachability.Online -> DeviceState.ONLINE

        // The host answered but nothing is listening: almost always the daemon
        // is not running, which is worth flagging rather than hiding.
        is Reachability.Refused -> DeviceState.MISCONFIGURED

        // Silence is ambiguous. A laptop that has answered before is asleep; one
        // that never has is more likely a wrong address.
        is Reachability.Silent ->
            if (everSeen) DeviceState.REMEMBERED else DeviceState.MISCONFIGURED

        is Reachability.Unroutable -> DeviceState.MISCONFIGURED
    }
}
