package dev.grunt.gruntd

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.provider.Settings
import androidx.biometric.BiometricManager
import androidx.core.content.ContextCompat

/**
 * What the app needs from the user, and whether it has it.
 *
 * Checked explicitly rather than assumed, because every one of these degrades
 * silently when missing: notifications off means a request is never seen, no
 * accelerometer means shake approval cannot work, and no biometrics means the
 * fingerprint mode cannot be selected. Discovering that at the moment a passkey
 * is needed is the worst possible time.
 */
enum class Requirement(
    /** Short name for the checklist row. */
    val title: String,
    /** Why it is needed, in one sentence. */
    val reason: String,
    /** True when the app cannot do its job at all without it. */
    val essential: Boolean,
) {
    NOTIFICATIONS(
        title = "Notifications",
        reason = "A signature request arrives as a notification. Without this you " +
            "will not see it, and nothing can be approved.",
        essential = true,
    ),

    BIOMETRICS(
        title = "Fingerprint",
        reason = "Only needed for the Fingerprint approval mode. Shake works " +
            "without it, and the app will say so.",
        essential = false,
    ),
}

/** The state of one requirement. */
data class RequirementState(
    val requirement: Requirement,
    val satisfied: Boolean,
    /** Set when the requirement cannot be satisfied on this device at all. */
    val unavailableReason: String? = null,
) {
    /** True when the user has something to do. */
    val needsAction: Boolean get() = !satisfied && unavailableReason == null
}

/**
 * Checks what the app is allowed to do.
 *
 * Reads the real platform state each time rather than caching a flag, because a
 * permission can be revoked in system settings while the app is backgrounded.
 */
object PermissionCheck {

    fun all(context: Context): List<RequirementState> =
        Requirement.shown.map { state(context, it) }

    fun state(context: Context, requirement: Requirement): RequirementState =
        when (requirement) {
            Requirement.NOTIFICATIONS -> notifications(context)
            Requirement.BIOMETRICS -> biometrics(context)
            Requirement.MASKOT_IGNORE_PLACEHOLDER -> RequirementState(requirement, true)
        }

    /**
     * Notification permission.
     *
     * Only required from API 33. Below that, notifications are granted at
     * install and there is nothing to ask for, so it reports satisfied rather
     * than showing a row the user cannot act on.
     */
    private fun notifications(context: Context): RequirementState {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return RequirementState(Requirement.NOTIFICATIONS, satisfied = true)
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED

        // A second signal: the user can turn the channel off in system settings
        // even with the permission granted, and then a request is still unseen.
        val manager = context.getSystemService(NotificationManager::class.java)
        val channelOff = manager.getNotificationChannel(ApprovalNotification.CHANNEL_ID)
            ?.importance == NotificationManager.IMPORTANCE_NONE

        return RequirementState(
            Requirement.NOTIFICATIONS,
            satisfied = granted && !channelOff,
        )
    }

    /**
     * Biometric enrolment.
     *
     * Reports "unavailable" rather than "unsatisfied" when the device has no
     * sensor: a row asking the user to enrol a fingerprint on hardware that has
     * none is worse than saying so.
     */
    private fun biometrics(context: Context): RequirementState {
        val manager = BiometricManager.from(context)
        val result = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        return when (result) {
            BiometricManager.BIOMETRIC_SUCCESS ->
                RequirementState(Requirement.BIOMETRICS, satisfied = true)

            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED ->
                RequirementState(Requirement.BIOMETRICS, satisfied = false)

            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE ->
                RequirementState(
                    Requirement.BIOMETRICS,
                    satisfied = false,
                    unavailableReason = "this phone has no fingerprint sensor",
                )

            else ->
                RequirementState(
                    Requirement.BIOMETRICS,
                    satisfied = false,
                    unavailableReason = "fingerprint hardware is unavailable",
                )
        }
    }

    /** True if this device can do shake approval at all. */
    fun hasAccelerometer(context: Context): Boolean {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        return manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    }

    /**
     * The intent that lets the user grant a requirement.
     *
     * For notifications this is the app's own settings page, because the runtime
     * dialog cannot be raised again once denied. For biometrics it is the system
     * enrolment screen.
     */
    fun settingsIntent(context: Context, requirement: Requirement): Intent =
        when (requirement) {
            Requirement.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

            Requirement.BIOMETRICS -> Intent(Settings.ACTION_BIOMETRIC_ENROLL)
                .putExtra(
                    Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                    BiometricManager.Authenticators.BIOMETRIC_STRONG,
                )

            Requirement.MASKOT_IGNORE_PLACEHOLDER -> Intent()
        }

    /** True when nothing essential is missing. */
    fun ready(context: Context): Boolean =
        all(context).none { it.requirement.essential && it.needsAction }
}
