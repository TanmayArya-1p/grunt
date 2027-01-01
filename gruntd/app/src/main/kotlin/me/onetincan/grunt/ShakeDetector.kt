package me.onetincan.grunt

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Detects a deliberate double-shake.
 *
 * Why a shake rather than a tap: the phone is usually in a pocket or on a desk
 * when a passkey is requested, so the gesture has to work without looking at the
 * screen or taking the phone out. `docs/design/PLAN.md` calls this "flip to approve" and
 * lists it after the notification; it is the same idea.
 *
 * ## Why this is a real gesture and not an ambient signal
 *
 * `docs/design/PLAN.md` rejects pocket detection, geofencing and proximity because those
 * are inputs an attacker can supply for free by waiting. A shake is not that: it
 * needs the phone physically in hand and moved deliberately, twice, inside a
 * short window. It is a distinct action, not a condition that happens to be
 * true.
 *
 * Shaking twice rather than once is deliberate. A single shake produces false
 * positives from walking, a car, or setting the phone down; requiring two
 * crossings of the threshold within [DOUBLE_SHAKE_WINDOW_MS] does not.
 *
 * ## What it does not do
 *
 * It does not approve anything on its own. It reports "the user shook the
 * phone", and the caller decides whether that is consent for the request
 * currently outstanding. When no request is outstanding, a shake does nothing.
 */
class ShakeDetector(
    context: Context,
    private val onDoubleShake: () -> Unit,
) : SensorEventListener {

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var lastShakeAt = 0L
    private var registered = false

    /** True if this device has an accelerometer at all. */
    val available: Boolean get() = accelerometer != null

    fun start() {
        if (registered || accelerometer == null) return
        sensorManager.registerListener(
            this,
            accelerometer,
            // GAME is the middle rate. FAST drains battery for no benefit here:
            // a shake lasts hundreds of milliseconds and GAME samples often
            // enough to catch it.
            SensorManager.SENSOR_DELAY_GAME,
        )
        registered = true
    }

    fun stop() {
        if (!registered) return
        sensorManager.unregisterListener(this)
        registered = false
        lastShakeAt = 0
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return

        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]

        // Gravity is removed by comparing the magnitude against g rather than
        // using the raw axes, so the phone's orientation does not matter.
        val magnitude = sqrt(x * x + y * y + z * z)
        val force = abs(magnitude - SensorManager.GRAVITY_EARTH)

        if (force < SHAKE_THRESHOLD) return

        val now = System.currentTimeMillis()
        if (lastShakeAt != 0L && now - lastShakeAt <= DOUBLE_SHAKE_WINDOW_MS) {
            // Two shakes inside the window. Reset so a third does not
            // immediately count as another pair.
            lastShakeAt = 0
            onDoubleShake()
        } else {
            lastShakeAt = now
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        /**
         * Metres per second squared above gravity.
         *
         * Around 1.3g of deviation, which a deliberate shake clears easily and
         * ordinary handling does not. Tuned high rather than low: a missed shake
         * costs a second attempt, a false one asks the user to approve something
         * they did not mean to.
         */
        const val SHAKE_THRESHOLD = 12.5f

        /** How long the second shake may follow the first. */
        const val DOUBLE_SHAKE_WINDOW_MS = 900L
    }
}
