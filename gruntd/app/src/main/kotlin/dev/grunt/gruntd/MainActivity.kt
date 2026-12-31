package dev.grunt.gruntd

import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import io.grpc.Grpc
import io.grpc.InsecureServerCredentials
import io.grpc.Server
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Launcher activity. Starts the gRPC server and reports its state.
 *
 * This is the only place that knows about the Android lifecycle; everything
 * below it ([Ctap2Core], the store, the transport service) stays plain JVM
 * code so it can be unit-tested without a device.
 *
 * The UI is deliberately a status readout rather than anything decorative: the
 * approval prompt is the real interface, and it is not built yet.
 */
class MainActivity : FragmentActivity() {

    private var server: Server? = null
    private var status by mutableStateOf("starting…")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Bring the authenticator up before the UI, so a failure is visible in
        // the status line rather than only in logcat.
        status = try {
            startServer()
        } catch (e: Throwable) {
            Log.e(TAG, "failed to start the transport", e)
            "failed: ${e.message}"
        }

        setContent {
            MaterialTheme {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF1B1B1E))
                        .padding(24.dp),
                ) {
                    Text("gruntd", color = Color(0xFF8AB4F8), fontSize = 28.sp)
                    Spacer(Modifier.height(16.dp))
                    Text(status, color = Color(0xFFCCCCCC), fontSize = 14.sp)
                }
            }
        }
    }

    override fun onDestroy() {
        // Shut the server down with the activity, or the process lingers and a
        // relaunch fails to bind the port.
        server?.shutdown()
        server = null
        super.onDestroy()
    }

    /**
     * Start the gRPC server.
     *
     * Binding to the wildcard address is acceptable **only** because the tailnet
     * interface is the sole reachable path and mTLS is not in place yet. Once
     * mTLS lands this must bind the tailnet address specifically; see
     * `INTERFACES.md`.
     */
    private fun startServer(): String {
        val credentials = EncryptedFileCredentialStore(
            file = File(filesDir, CREDENTIALS_FILE),
            cipher = AesGcmPayloadCipher { KeystoreFileKey.provide() },
        )

        val core = Ctap2Core(
            // The real R2 gate: one biometric prompt per signature.
            approvalGate = BiometricApprovalGate(this),
            keys = StrongBoxKeys(),
            credentials = credentials,
        )

        val service = GruntTransportService(core)

        // `ServerBuilder.forPort` is deprecated and throws on Android; the
        // replacement is `Grpc.newServerBuilderForPort`, which picks the
        // transport from whatever provider is on the classpath (grpc-okhttp
        // ships one).
        //
        // Plaintext credentials, for now. mTLS is a later step; until it is in
        // place the tailnet interface is the only reachable path, which is why
        // binding the wildcard address is acceptable. See INTERFACES.md.
        val bound = Grpc.newServerBuilderForPort(PORT, InsecureServerCredentials.create())
            .addService(service)
            .build()
            .start()

        server = bound
        Log.i(TAG, "gruntd listening on port $PORT")

        val address = tailnetAddress() ?: "no tailnet address"
        return buildString {
            appendLine("listening on port $PORT")
            appendLine("tailnet: $address")
            appendLine("credential store: ${credentials.all().size} credential(s)")
            appendLine("biometrics: ${BiometricSupport.describe(this@MainActivity)}")
            appendLine()
            appendLine("approval gate: ACTIVE")
            appendLine("each signature asks for your fingerprint")
        }
    }

    /**
     * The biometric state can change while the app is in the background (the
     * user can enrol a finger), so it is re-read on resume rather than only at
     * startup.
     */
    override fun onResume() {
        super.onResume()
        if (server != null) {
            status = status.replaceAfter(
                "biometrics: ",
                BiometricSupport.describe(this),
            )
        }
    }

    /**
     * The device's tailnet address, if it has one.
     *
     * Tailscale uses the CGNAT range `100.64.0.0/10`; the address is on a `tun`
     * interface. This is display only: the server binds the wildcard address.
     */
    private fun tailnetAddress(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && it.isTailnetCgnat() }
            ?.hostAddress
    } catch (e: Exception) {
        null
    }

    private fun Inet4Address.isTailnetCgnat(): Boolean {
        // 100.64.0.0/10, which is where Tailscale allocates from.
        val b = address
        val first = b[0].toInt() and 0xff
        val second = b[1].toInt() and 0xff
        return first == 100 && second in 64..127
    }

    companion object {
        private const val TAG = "gruntd"

        /**
         * The port `grunt` expects on the tailnet. Kept in sync with whatever
         * the laptop is configured with via `GRUNT_PHONE_ENDPOINT`.
         */
        const val PORT = 50051

        /** One encrypted file in app-private storage. See `INTERFACES.md`. */
        const val CREDENTIALS_FILE = "credentials.bin"
    }
}

/**
 * The Keystore-backed key that encrypts the credential file.
 *
 * Created on first use with `setUserAuthenticationRequired(false)`: listing
 * credentials must not require a fingerprint. The per-assertion biometric gate
 * is on the **signing** key, not on this one. See `INTERFACES.md`.
 */
object KeystoreFileKey {
    fun provide(): javax.crypto.SecretKey {
        val keyStore = java.security.KeyStore
            .getInstance(StrongBoxKeys.ANDROID_KEYSTORE)
            .apply { load(null) }

        (keyStore.getEntry(KeyAliases.FILE_KEY, null) as? java.security.KeyStore.SecretKeyEntry)
            ?.let { return it.secretKey }

        val generator = javax.crypto.KeyGenerator.getInstance(
            KeyAliases.FILE_KEY_ALGORITHM,
            StrongBoxKeys.ANDROID_KEYSTORE,
        )
        generator.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                KeyAliases.FILE_KEY,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                    android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KeyAliases.FILE_KEY_BITS)
                // Deliberately NOT requiring user auth: the credential list must
                // render without a prompt. The gate is on signing.
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }
}
