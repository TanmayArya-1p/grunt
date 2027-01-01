package me.onetincan.grunt

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Haptics for a request that needs an answer.
 *
 * ## Why this is not just the notification
 *
 * The approval window is 25 seconds, and the phone is usually in a pocket or
 * face-down on a desk when a request arrives. A notification alone is easy to
 * miss: it lights a screen the user is not looking at. A vibration is the one
 * signal that works through fabric, and it is the difference between "I noticed
 * and approved" and "my sudo prompt timed out".
 *
 * ## Why patterns rather than one buzz
 *
 * The system default is a single short pulse. That is adequate for a message
 * arriving and wrong for something with a deadline, because it gives no sense
 * of urgency and does not survive being noticed and dismissed by reflex.
 *
 * So there are two patterns, and the difference between them is deliberate:
 *
 *  - [requestPattern] is insistent. It pulses, which is harder to ignore than a
 *    single buzz and reads as "someone is waiting" rather than "something
 *    happened".
 *  - Confirmations get a single short pulse, or nothing at all, because the user
 *    just acted and does not need to be told again.
 *
 * ## Respecting the user
 *
 * Vibration is subject to the system's own settings: silent mode, Do Not
 * Disturb, and per-channel toggles all suppress it, and that is correct. This
 * class does not try to defeat them. It also never throws: haptics are a
 * courtesy, and a device without a vibrator should not crash an authenticator.
 */
object Haptics {

    /**
     * The pattern for a request that needs an answer: pulse, pause, pulse.
     *
     * Two pulses rather than three or more. Three crosses from "notice me" into
     * "something is wrong", and the user's first instinct on an alarming buzz is
     * to silence it, which is the opposite of what this is for.
     *
     * Timings are in milliseconds and offset from the start of the pattern. The
     * asymmetry (120 on, 100 off, 120 on) is intentional: an even rhythm reads
     * as a ringtone, and this should read as a prompt.
     */
    private val requestPattern = longArrayOf(0, 120, 100, 120)

    /** A single short pulse, for a confirmation the user just caused. */
    private val confirmPattern = longArrayOf(0, 40)

    /**
     * The waveform repeat index, meaning "play once".
     *
     * Named rather than inlined because `-1` at a call site reads as a magic
     * number, and because a pattern that repeats cannot be relied on to stop:
     * [cancel] is best effort.
     */
    const val NO_REPEAT = -1

    /**
     * Buzz for a request awaiting approval.
     *
     * Called when the request is shown, from whichever gate is active, so the
     * cue is the same in every approval mode.
     */
    fun request(context: Context) {
        vibrate(context, requestPattern)
    }

    /** Buzz briefly, for a decision the user just made. */
    fun confirm(context: Context) {
        vibrate(context, confirmPattern)
    }

    /**
     * Cancel anything still playing.
     *
     * Called when a request is resolved or times out. Without this, a pattern
     * longer than the time it took the user to answer would keep going after the
     * decision, which reads as the phone being confused about what happened.
     */
    fun cancel(context: Context) {
        runCatching { vibrator(context)?.cancel() }
    }

    /**
     * Whether this device can vibrate at all.
     *
     * There is no in-app setting for the haptic: it fires when it can and is
     * silent when it cannot. A preference would add a switch whose off position
     * silently makes the app worse, and the system's own silent mode already
     * covers the case where the user wants quiet.
     */
    fun canVibrate(context: Context): Boolean =
        runCatching { vibrator(context)?.hasVibrator() == true }.getOrDefault(false)

    private fun vibrate(context: Context, pattern: LongArray) {
        val v = runCatching { vibrator(context) }.getOrNull() ?: return

        // Wrapped because every failure here is cosmetic: a device that refuses
        // to vibrate must not take down the approval path, which is on the
        // critical path to a signature.
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createWaveform(pattern, NO_REPEAT))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(pattern, NO_REPEAT)
            }
        }.onFailure {
            android.util.Log.w("gruntd", "could not vibrate", it)
        }
    }

    private fun vibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                ?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
}
