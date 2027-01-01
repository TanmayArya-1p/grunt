package me.onetincan.grunt

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * The notification shown while a signature is waiting for approval.
 *
 * Two jobs:
 *
 *  1. Say who is asking. The relying party id comes from the parsed CTAP2
 *     request, never from anything the laptop supplies out of band, so what is
 *     displayed is what will actually be signed for.
 *  2. Tell the user how to approve. The gesture is shaking the phone twice,
 *     which works without unlocking and therefore from the lock screen, where
 *     the phone usually is when a passkey is wanted.
 *
 * It is a separate notification from the ongoing "grunt is running" one: that
 * one is always present and low priority, this one is transient and must be
 * impossible to miss.
 */
object ApprovalNotification {

    const val CHANNEL_ID = "gruntd.approval"
    const val NOTIFICATION_ID = 2

    /** A separate channel for confirmations, so they can be silenced alone. */
    const val RESULT_CHANNEL_ID = "gruntd.result"
    const val RESULT_NOTIFICATION_ID = 3

    /**
     * Build the approval notification.
     *
     * @param rpId the relying party the signature is for, shown verbatim.
     * @param origin the origin from the client data, so approval is informed.
     */
    fun build(context: Context, rpId: String, origin: String): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        ensureChannel(context, manager)

        val open = PendingIntent.getActivity(
            context,
            1,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // A deny action, so the prompt can be dismissed without touching the
        // phone and without launching anything.
        val deny = PendingIntent.getBroadcast(
            context,
            2,
            Intent(context, ApprovalReceiver::class.java).setAction(ApprovalReceiver.ACTION_DENY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }

        return builder
            .setContentTitle("Approve sign-in to $rpId")
            .setContentText("Shake twice to approve")
            .setSubText(origin)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Deny",
                    deny,
                ).build(),
            )
            // VISIBILITY_PUBLIC so the content shows on the lock screen. The
            // relying party id is not secret; the whole point is that the user
            // can read it without unlocking, and approving is meant to work
            // from the lock screen.
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_CALL)
            .setPriority(Notification.PRIORITY_HIGH)
            .setAutoCancel(false)
            .setOngoing(true)
            .build()
    }

    /**
     * Show the notification for a pending request.
     *
     * The vibration is fired here rather than by the callers so that every
     * approval mode gets the same cue. The gates differ in how approval is
     * given, not in how urgently the user needs to know that one is wanted.
     */
    fun show(context: Context, rpId: String, origin: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, build(context, rpId, origin))
        Haptics.request(context)
    }

    /** Dismiss it, and stop any haptic that is still playing. */
    fun dismiss(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(NOTIFICATION_ID)
        // The request pattern is short, but a request answered quickly can still
        // be inside it. Stopping here means the buzz never outlives the decision.
        Haptics.cancel(context)
    }

    /**
     * Show a brief confirmation that a signature was produced.
     *
     * Separate from the request and on its own channel, because it is
     * informational rather than something to act on. It matters because the
     * request notification disappearing is otherwise the only signal, and that
     * is indistinguishable from a timeout.
     */
    fun showResult(context: Context, rpId: String, approved: Boolean, detail: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        ensureResultChannel(context, manager)

        val open = PendingIntent.getActivity(
            context,
            3,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, RESULT_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }

        val notification = builder
            .setContentTitle(
                if (approved) "Signed in to $rpId" else "Denied $rpId",
            )
            .setContentText(detail)
            .setSmallIcon(
                if (approved) android.R.drawable.checkbox_on_background
                else android.R.drawable.ic_delete,
            )
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_STATUS)
            .setPriority(Notification.PRIORITY_DEFAULT)
            // Auto-cancels on tap; the user has seen it by then.
            .setAutoCancel(true)
            .setTimeoutAfter(RESULT_TIMEOUT_MS)
            .build()

        manager.notify(RESULT_NOTIFICATION_ID, notification)
        Haptics.confirm(context)
    }

    private fun ensureResultChannel(context: Context, manager: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (manager.getNotificationChannel(RESULT_CHANNEL_ID) != null) return

        manager.createNotificationChannel(
            NotificationChannel(
                RESULT_CHANNEL_ID,
                "Sign-in results",
                // DEFAULT, not HIGH: a confirmation should be visible in the
                // shade without interrupting, since the user just acted.
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Confirms a signature was produced"
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(false)
            },
        )
    }

    /** How long a result notification lingers. */
    private const val RESULT_TIMEOUT_MS = 60_000L

    /** True when a request is currently outstanding. */
    @Volatile
    var pending: Boolean = false
        private set

    /** The relying party id of the outstanding request, if any. */
    @Volatile
    var pendingRpId: String? = null
        private set

    @Synchronized
    fun markPending(rpId: String) {
        pending = true
        pendingRpId = rpId
    }

    @Synchronized
    fun clearPending() {
        pending = false
        pendingRpId = null
    }

    private fun ensureChannel(context: Context, manager: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "Approval requests",
            // HIGH so it interrupts and appears on the lock screen. This is the
            // one notification in the app that is allowed to demand attention.
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "A signature is waiting for you to shake the phone"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC

            // Vibration is off on the channel and fired by Haptics instead.
            //
            // Two reasons. The channel's pattern is a single short buzz and
            // cannot be a multi-pulse waveform, which is what this needs. And
            // firing both would double up on the devices where the channel and
            // an explicit vibrate() do not deduplicate, which is most of them.
            //
            // Consequence worth knowing: a user who silences vibration for this
            // channel in system settings will still get the app's haptic,
            // because Haptics does not consult the channel. Silent mode and Do
            // Not Disturb both still suppress it; only the per-channel toggle
            // does not. That is the right trade here, because the per-channel
            // toggle is not something the app can discover intent from.
            enableVibration(false)
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }
}
