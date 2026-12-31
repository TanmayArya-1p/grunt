package dev.grunt.gruntd.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException

/**
 * Checks whether a laptop is reachable.
 *
 * This is a real TCP connect to the port `grunt` serves on, not an ICMP ping.
 * A ping would prove the host is up but not that the daemon is listening, and
 * "the address is right but nothing is running" is the failure the user
 * actually hits. A completed TCP handshake means both.
 *
 * Runs off the main thread; a name that does not resolve can block for seconds.
 */
object ConnectionChecker {

    /** How long to wait for the handshake before calling it unreachable. */
    const val TIMEOUT_MS = 4_000

    /**
     * Try to reach [host]:[port].
     *
     * @return the round-trip time on success, or a reason on failure. The reason
     *   is written for a person: "no such host" is more useful than
     *   `UnknownHostException`.
     */
    suspend fun check(host: String, port: Int, timeoutMs: Int = TIMEOUT_MS): ConnectionState =
        withContext(Dispatchers.IO) {
            val started = System.nanoTime()
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), timeoutMs)
                }
                val rtt = (System.nanoTime() - started) / 1_000_000
                ConnectionState.Reachable(rtt)
            } catch (e: UnknownHostException) {
                ConnectionState.Unreachable("no such host: $host")
            } catch (e: java.net.SocketTimeoutException) {
                ConnectionState.Unreachable("timed out after ${timeoutMs}ms")
            } catch (e: java.net.ConnectException) {
                // The host answered but nothing is listening, which almost
                // always means grunt is not running on the laptop.
                ConnectionState.Unreachable("connection refused (is grunt running?)")
            } catch (e: java.net.NoRouteToHostException) {
                ConnectionState.Unreachable("no route to host")
            } catch (e: SecurityException) {
                ConnectionState.Unreachable("network permission denied")
            } catch (e: Exception) {
                ConnectionState.Unreachable(e.message ?: e::class.simpleName ?: "unreachable")
            }
        }
}
