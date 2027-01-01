package me.onetincan.grunt

import androidx.fragment.app.FragmentActivity
import java.lang.ref.WeakReference

/**
 * The one live [FragmentActivity], if any.
 *
 * ## Why this is needed
 *
 * `BiometricPrompt` requires a `FragmentActivity`, and the gate that uses it runs
 * on a gRPC thread inside a `Service`. A `Service` is not an `Activity` and
 * cannot become one, so the gate has to reach the UI some other way.
 *
 * Before this existed, the service gave up and installed [DenyAllApprovalGate]
 * in fingerprint mode with the reasoning that "the activity drives the real
 * prompt". Nothing actually drove it: the approval screen's buttons were wired
 * to the shake gate, so in fingerprint mode they were no-ops. That is the bug
 * this class removes.
 *
 * ## Holding an Activity, carefully
 *
 * A strong reference here leaks the Activity for as long as the singleton lives,
 * which is the process lifetime. A [WeakReference] means the gate sees `null`
 * when the UI is gone, and the correct response to that is to deny: there is no
 * way to ask, so there is no consent. `PLAN.md`'s rule 4, "no silent success",
 * is what makes null-on-missing-UI the right default rather than an error to
 * work around.
 *
 * The consequence is real and worth stating: in fingerprint mode, with the app
 * closed, a request is denied rather than prompted. That is a deliberate
 * trade, and it is why the app asks to stay in the background.
 */
object ActiveActivity {

    private var ref: WeakReference<FragmentActivity>? = null

    /** The live activity, or null when the app has no UI on screen. */
    val current: FragmentActivity? get() = ref?.get()

    /** Whether a prompt could be shown right now. */
    val isAvailable: Boolean get() = current != null && !current!!.isFinishing

    fun set(activity: FragmentActivity) {
        ref = WeakReference(activity)
    }

    /**
     * Drop the activity, but only if it is the one registered.
     *
     * Identity-checked because an old activity's `onDestroy` can run after a new
     * one's `onCreate` during a configuration change, and a blind clear would
     * leave the gate with no UI for the rest of the process.
     */
    fun clear(activity: FragmentActivity) {
        if (ref?.get() === activity) ref = null
    }
}
