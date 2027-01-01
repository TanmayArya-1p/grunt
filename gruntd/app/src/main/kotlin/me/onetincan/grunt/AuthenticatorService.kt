package me.onetincan.grunt

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import io.grpc.Grpc
import io.grpc.InsecureServerCredentials
import io.grpc.Server
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Keeps the authenticator running when the app is not on screen.
 *
 * Android suspends backgrounded apps, which would make the phone unreachable
 * exactly when it is in a pocket, which is when a passkey is needed. A
 * foreground service with a persistent notification is the supported way to
 * stay reachable, and the notification is honest about what is happening.
 *
 * The service owns the gRPC server and the CTAP2 core. The activity is only a
 * view onto them; it can be killed and recreated without interrupting a
 * transaction.
 */
class AuthenticatorService : Service() {

    private var server: Server? = null
    private var core: Ctap2Core? = null
    private var inbound: InboundObserver? = null
    private var shakeDetector: ShakeDetector? = null

    /** Exposed so the UI can show the bound address without duplicating the logic. */
    companion object {
        const val TAG = "gruntd"
        const val CHANNEL_ID = "gruntd.authenticator"
        const val NOTIFICATION_ID = 1
        const val PORT = 50051

        /** Latest status line, for a UI that was not running when it started. */
        @Volatile
        var lastStatus: String = "not started"
            private set

        /**
         * The same status, observable.
         *
         * [lastStatus] is polled by UI that was already composed; this exists so
         * a change is *pushed*. Without it the app showed "not started" forever,
         * because the activity read the static once and nothing re-read it: the
         * header could say Listening while a panel on the same screen said not
         * started.
         */
        private val _status = MutableStateFlow(lastStatus)
        val status: StateFlow<String> = _status.asStateFlow()

        /**
         * Record a new status line and notify observers.
         *
         * The single writer, so the static and the flow cannot diverge.
         */
        internal fun publishStatus(line: String) {
            lastStatus = line
            _status.value = line
        }

        /** When the laptop last reached us, or null if it never has. */
        @Volatile
        var lastInboundAt: Long? = null
            private set

        /** How many RPCs have arrived since the service started. */
        @Volatile
        var inboundCount: Long = 0
            private set

        /**
         * Bumped on every inbound call, so the UI can recompose.
         *
         * A plain volatile read would not trigger recomposition, and the whole
         * point of showing this is that it changes while the user watches.
         */
        private val _inboundTick = kotlinx.coroutines.flow.MutableStateFlow(0L)
        val inboundTick: kotlinx.coroutines.flow.StateFlow<Long> = _inboundTick

        /** Record an inbound call. Called from the gRPC interceptor. */
        fun noteInbound(at: Long) {
            lastInboundAt = at
            inboundCount++
            _inboundTick.value = inboundCount
        }

        /** The device the last assertion was for, shown in the notification. */
        @Volatile
        var lastRpId: String? = null
            private set

        fun start(context: Context) {
            val intent = Intent(context, AuthenticatorService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AuthenticatorService::class.java))
        }

        /** The phone's tailnet address, if it has one. Display only. */
        fun tailnetAddress(): String? = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && it.isTailnetCgnat() }
                ?.hostAddress
        } catch (e: Exception) {
            null
        }

        private fun Inet4Address.isTailnetCgnat(): Boolean {
            // 100.64.0.0/10, where Tailscale allocates from.
            val b = address
            val first = b[0].toInt() and 0xff
            val second = b[1].toInt() and 0xff
            return first == 100 && second in 64..127
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("starting…"))

        // The shake detector runs for the life of the service. It only acts when
        // a request is outstanding, so an idle phone is unaffected.
        shakeDetector = ShakeDetector(this) { ApprovalRouter.approve() }.also {
            if (it.available) it.start() else Log.w(TAG, "no accelerometer: shake approval unavailable")
        }

        try {
            startServer()
        } catch (e: Throwable) {
            Log.e(TAG, "could not start the authenticator", e)
            publishStatus("failed: ${e.message}")
            updateNotification(lastStatus)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // STICKY: if Android kills the service for memory, it comes back. A
        // passkey that needs the app manually reopening is not much of a key.
        return START_STICKY
    }

    override fun onDestroy() {
        shakeDetector?.stop()
        server?.shutdown()
        server = null
        publishStatus("stopped")
        super.onDestroy()
    }

    private fun startServer() {
        val settings = me.onetincan.grunt.data.SettingsStore(this)

        val credentials = EncryptedFileCredentialStore(
            file = File(filesDir, CREDENTIALS_FILE),
            // Binding the nonce to the Keystore would forbid unattended use, so
            // the file key never requires authentication; the signing keys do,
            // unless auto-approve has turned that off too.
            cipher = AesGcmPayloadCipher { KeystoreFileKey.provide() },
        )

        // The gate and the key policy are derived together from one setting,
        // because they are not independent. A key created with
        // `setUserAuthenticationRequired(true)` refuses to sign without a
        // Keystore auth token, and only a `BiometricPrompt` can produce one. So
        // only the biometric mode can use hardware-bound keys; the others decide
        // in-app whether a gesture happened, and nothing below them can tell.
        //
        // Mixing them is what produced `KEY_USER_NOT_AUTHENTICATED` on the first
        // on-device run: a shake-approved signature against a key that wanted a
        // fingerprint. See [ApprovalMode] for the full table.
        val mode = settings.approvalMode.value

        val gate: me.onetincan.grunt.SigningApprovalGate = when (mode) {
            ApprovalMode.AUTO -> AutoApproveGate()
            ApprovalMode.SHAKE -> ShakeApprovalGate(this)
            // The real prompt, not a deny-all placeholder. It reaches the UI
            // through ActiveActivity, because a Service cannot itself host a
            // BiometricPrompt and the app may not be on screen.
            //
            // This used to be DenyAllApprovalGate with the reasoning that "the
            // activity drives the real prompt". Nothing drove it: the approval
            // screen's buttons were wired to the shake gate, so in fingerprint
            // mode the strongest mode, and the one most likely to be selected,
            // had approval buttons that did nothing. See PendingApproval.
            ApprovalMode.BIOMETRIC -> BiometricApprovalGate()
        }

        val recording = RecordingGate(gate) { rpId, approved, cached ->
            lastRpId = rpId
            updateNotification(if (approved) "signed for $rpId" else "denied $rpId")
            // A confirmation, because the request notification disappearing is
            // otherwise indistinguishable from a timeout.
            ApprovalNotification.showResult(
                this,
                rpId = rpId,
                approved = approved,
                detail = when {
                    cached -> "Covered by an earlier approval"
                    approved -> "Signed by this phone"
                    else -> "No signature was produced"
                },
            )
        }

        val keys = StrongBoxKeys(requireUserAuth = mode.keysCanBeAuthBound)

        val built = Ctap2Core(
            approvalGate = recording,
            keys = keys,
            credentials = credentials,
        )
        core = built

        // Every inbound call is recorded, so the UI can show that the laptop
        // actually reached us. The phone is the server; nothing it dials out to
        // would prove anything.
        val observer = InboundObserver { call ->
            noteInbound(call.at)
            Log.i(TAG, "inbound: ${call.method} from ${call.peer}")
        }
        inbound = observer

        val bound = Grpc.newServerBuilderForPort(PORT, InsecureServerCredentials.create())
            .addService(io.grpc.ServerInterceptors.intercept(
                GruntTransportService(built),
                observer,
            ))
            .build()
            .start()

        server = bound
        publishStatus(
            buildString {
                append("listening on ")
                append(tailnetAddress() ?: "0.0.0.0")
                append(":")
                append(PORT)
            },
        )
        Log.i(TAG, lastStatus)
        updateNotification("listening, ${mode.label.lowercase()} approval")
    }

    /**
     * Wraps a gate so decisions can be surfaced.
     *
     * The notification is the only place the user sees activity without opening
     * the app, so it is worth the indirection.
     */
    private class RecordingGate(
        private val delegate: me.onetincan.grunt.SigningApprovalGate,
        private val onDecision: (String, Boolean, Boolean) -> Unit,
    ) : me.onetincan.grunt.SigningApprovalGate {
        override fun approve(rpId: String, origin: String): Boolean {
            val ok = delegate.approve(rpId, origin)
            onDecision(rpId, ok, false)
            return ok
        }

        override fun approveAndSign(
            rpId: String,
            origin: String,
            arm: () -> java.security.Signature,
        ): ByteArray? {
            val result = delegate.approveAndSign(rpId, origin, arm)
            onDecision(rpId, result != null, false)
            return result
        }
    }

    // ----------------------------------------------------------- notification

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Authenticator",
            // LOW: the notification is a status indicator, not an alert. It
            // should be visible without making a sound on every signature.
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shows that grunt is running and reachable"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("grunt is running")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }
}

/**
 * The Keystore-backed key that encrypts the credential file.
 *
 * Created on first use with `setUserAuthenticationRequired(false)`: listing
 * credentials must not require a fingerprint. The per-assertion gate is on the
 * signing key, not on this one. See `docs/design/DECISIONS.md`.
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
                // NOT requiring user auth: the credential list must render
                // without a prompt. The gate is on signing.
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }
}

private const val CREDENTIALS_FILE = "credentials.bin"
