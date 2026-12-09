// The phone's orientation for the compass of the 360° view: the rotation vector (gyroscope, accelerometer and
// magnetometer, so the north is known), or the game rotation vector without a magnetometer (the north then drifts).
package fr.plooum.sky.location

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** A rotation matrix (3 x 3 row-major, device axes to east-north-up); [absolute] when its north is the magnetic one. */
class OrientationReading(val matrix: FloatArray, val absolute: Boolean)

class Orientation(context: Context) {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val absolute = manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val relative = manager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    val available: Boolean get() = absolute != null || relative != null

    /** The readings while collected (about 50 a second). */
    fun readings(): Flow<OrientationReading> = callbackFlow {
        val sensor = absolute ?: relative
        if (manager == null || sensor == null) {
            close()
            return@callbackFlow
        }
        val isAbsolute = sensor == absolute
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val m = FloatArray(9)
                SensorManager.getRotationMatrixFromVector(m, event.values)
                trySend(OrientationReading(m, isAbsolute))
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        awaitClose { manager.unregisterListener(listener) }
    }
}
