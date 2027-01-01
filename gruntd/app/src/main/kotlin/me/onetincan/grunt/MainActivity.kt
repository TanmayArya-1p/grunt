package me.onetincan.grunt

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import me.onetincan.grunt.data.SettingsStore
import me.onetincan.grunt.ui.GruntApp
import me.onetincan.grunt.ui.GruntTheme
import me.onetincan.grunt.ui.GruntViewModel
import me.onetincan.grunt.ui.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The app.
 *
 * This class is deliberately thin: it hosts the Compose tree, keeps the
 * authenticator service running, and reloads the credential list when the app
 * comes back to the foreground. Everything else lives in the view model or the
 * service, which is what lets the logic be tested without an activity.
 *
 * It extends `FragmentActivity` because `BiometricPrompt` requires one, even
 * though the prompt is not currently wired in.
 */
class MainActivity : FragmentActivity() {

    private lateinit var settings: SettingsStore

    /**
     * The notification permission request.
     *
     * Must be registered during `onCreate`, not lazily: `registerForActivityResult`
     * throws if called after the activity has started. It is driven from the
     * onboarding checklist rather than fired automatically, because the dialog
     * can only be shown once and a user who has just been told why is far more
     * likely to allow it.
     */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // Either way the checklist re-reads the real state, so no action is
            // needed here beyond noting the outcome.
            android.util.Log.i(TAG, "notification permission granted=$granted")
        }

    /**
     * Stop publishing this activity.
     *
     * Identity-checked inside [ActiveActivity]: during a configuration change
     * the new activity's `onCreate` runs before the old one's `onDestroy`, and a
     * blind clear would leave the process with no UI to prompt from.
     */
    override fun onDestroy() {
        ActiveActivity.clear(this)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = SettingsStore(this)

        // Publish this activity so a gate running on a gRPC thread can show a
        // system prompt. Cleared in onDestroy; see ActiveActivity for why this
        // is a weak reference and why a missing activity means denial.
        ActiveActivity.set(this)

        // Draw behind the system bars so the Chirpy canvas reaches the edges, and
        // let each screen inset its own content. Without this the bars get an
        // opaque platform background and the app looks boxed in.
        //
        // `WindowCompat` rather than `EdgeToEdge`: the latter is a Kotlin object
        // in activity 1.9.1 that is not visible from here, and this is the
        // equivalent call it makes internally.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT

        // Start the authenticator. The service is what keeps the phone
        // reachable when this activity is not on screen.
        if (settings.serverEnabled.value) {
            AuthenticatorService.start(this)
        }

        setContent {
            val vm: GruntViewModel = viewModel()
            val themeMode by vm.settings.themeMode.collectAsState()
            val serverEnabled by vm.settings.serverEnabled.collectAsState()

            var credentialsState by remember {
                mutableStateOf<CredentialsState>(CredentialsState.Loading)
            }
            var reloadToken by remember { mutableStateOf(0) }

            val onboarded by vm.settings.onboarded.collectAsState()

            // Re-read on every recomposition: a permission can be revoked in
            // system settings while the app is backgrounded, and a cached flag
            // would then claim the app is ready when it is not.
            var requirements by remember { mutableStateOf(PermissionCheck.all(this)) }
            val hasAccelerometer = remember { PermissionCheck.hasAccelerometer(this) }

            // Reload whenever the list might have changed: on first composition
            // and after a delete.
            LaunchedEffect(reloadToken) {
                credentialsState = CredentialsState.Loading
                credentialsState = withContext(Dispatchers.IO) { loadCredentials() }
            }

            GruntTheme(mode = ThemeMode.fromName(themeMode)) {
                // Observing the tick is what makes the counts update live: a
                // plain volatile read would never trigger recomposition.
                val tick by AuthenticatorService.inboundTick.collectAsState()
                val inboundCount = tick
                val lastInboundAt = AuthenticatorService.lastInboundAt

                GruntApp(
                    vm = vm,
                    credentials = credentialsState.items,
                    credentialsState = credentialsState,
                    biometricStatus = BiometricSupport.describe(this),
                    tailnetAddress = AuthenticatorService.tailnetAddress(),
                    serverStatus = AuthenticatorService.lastStatus,
                    inboundCount = inboundCount,
                    lastInboundAt = lastInboundAt,
                    approvals = vm.log.collectAsState().value,
                    onDeleteCredential = { credential ->
                        // Fire and forget: the list reloads when the token bumps,
                        // and a CoroutineScope tied to the composition would be
                        // cancelled by the recomposition the bump causes.
                        Thread { deleteCredential(credential) }.start()
                        reloadToken++
                    },
                    onRestartServer = {
                        AuthenticatorService.stop(this)
                        if (!settings.serverEnabled.value) return@GruntApp
                        AuthenticatorService.start(this)
                    },
                    onboarded = onboarded,
                    requirements = requirements,
                    hasAccelerometer = hasAccelerometer,
                    onGrant = { requirement ->
                        when (requirement) {
                            // Notifications can only be requested via the runtime
                            // dialog once. If it was denied, the only route left
                            // is the app's settings page, so that is what is
                            // opened rather than silently doing nothing.
                            Requirement.NOTIFICATIONS -> {
                                if (android.os.Build.VERSION.SDK_INT >=
                                    android.os.Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(
                                        this,
                                        Manifest.permission.POST_NOTIFICATIONS,
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    notificationPermissionLauncher.launch(
                                        Manifest.permission.POST_NOTIFICATIONS,
                                    )
                                }
                                startActivity(PermissionCheck.settingsIntent(this, requirement))
                            }
                            else -> startActivity(PermissionCheck.settingsIntent(this, requirement))
                        }
                    },
                    onRecheckPermissions = { requirements = PermissionCheck.all(this) },
                    onApproveRequest = {
                        // Ask the pending request who should answer it, rather
                        // than assuming the shake gate. The old code called
                        // ShakeApprovalGate directly, which was a silent no-op
                        // in fingerprint mode: the button looked live and did
                        // nothing.
                        if (!ApprovalRouter.approve()) {
                            android.util.Log.w(
                                "gruntd",
                                "Approve tapped with no pending request",
                            )
                        }
                    },
                    onDenyRequest = {
                        if (!ApprovalRouter.deny()) {
                            android.util.Log.w("gruntd", "Deny tapped with no pending request")
                        }
                    },
                    onFinishOnboarding = {
                        // Only leaves the checklist once nothing essential is
                        // missing, so the app cannot be started into a state
                        // where requests are invisible.
                        requirements = PermissionCheck.all(this)
                        if (PermissionCheck.ready(this)) vm.settings.setOnboarded(true)
                    },
                    onEnrolBiometrics = {
                        // Sends the user to the system fingerprint enrolment.
                        // There is no in-app API for this: enrolling a finger is
                        // a platform action, and pretending otherwise would mean
                        // building something that cannot work.
                        startActivity(
                            Intent(android.provider.Settings.ACTION_BIOMETRIC_ENROLL).apply {
                                putExtra(
                                    android.provider.Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                                    androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG,
                                )
                            },
                        )
                    },
                )
            }
        }
    }

    /**
     * Read the credential list.
     *
     * A failure here is reported as an empty list rather than crashing: the
     * store is encrypted and a decryption failure is possible if the Keystore
     * entry was invalidated, and the app should still open so the user can see
     * what happened and reset.
     */
    /**
     * Read the credential store, preserving *why* it failed.
     *
     * Returning an empty list for every failure made total key loss render as a
     * fresh install. [CredentialsState] exists so the two are distinguishable.
     */
    private fun loadCredentials(): CredentialsState = try {
        val store = EncryptedFileCredentialStore(
            file = File(filesDir, CREDENTIALS_FILE),
            cipher = AesGcmPayloadCipher { KeystoreFileKey.provide() },
        )
        CredentialsState.Loaded(store.all())
    } catch (e: TamperedFileException) {
        // The file is there and the tag did not verify, or the Keystore key that
        // wraps it is gone. Either way the contents are unrecoverable.
        Log.e(TAG, "the credential file could not be decrypted", e)
        CredentialsState.Unreadable(
            "The encryption key for your passkeys is no longer available. " +
                "This happens after a device PIN change or a reset.",
        )
    } catch (e: Throwable) {
        Log.e(TAG, "could not read credentials", e)
        CredentialsState.Failed(e.message ?: e::class.java.simpleName)
    }

    /** Delete one credential, key included. */
    private fun deleteCredential(credential: StoredCredential) {
        try {
            EncryptedFileCredentialStore(
                file = File(filesDir, CREDENTIALS_FILE),
                cipher = AesGcmPayloadCipher { KeystoreFileKey.provide() },
            ).let { store ->
                store.clear()
                // The store has no per-credential delete; rewrite without it.
                loadCredentialsRaw()
                    .filterNot { it.credentialId.contentEquals(credential.credentialId) }
                    .forEach(store::put)
            }
            StrongBoxKeys().delete(credential.keyAlias)
        } catch (e: Throwable) {
            Log.e(TAG, "could not delete the credential", e)
        }
    }

    private fun loadCredentialsRaw(): List<StoredCredential> = try {
        EncryptedFileCredentialStore(
            file = File(filesDir, CREDENTIALS_FILE),
            cipher = AesGcmPayloadCipher { KeystoreFileKey.provide() },
        ).all()
    } catch (e: Throwable) {
        emptyList()
    }

    companion object {
        private const val TAG = "gruntd"
        private const val CREDENTIALS_FILE = "credentials.bin"
    }
}
