package me.onetincan.grunt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles the Deny action on the approval notification.
 *
 * A receiver rather than an activity: denying should not launch anything or
 * bring the phone's UI forward. It marks the outstanding request denied and
 * dismisses the notification.
 */
class ApprovalReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_DENY) return
        ApprovalRouter.deny()
        ApprovalNotification.dismiss(context)
    }

    companion object {
        const val ACTION_DENY = "me.onetincan.grunt.DENY"
    }
}
