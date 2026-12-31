package com.skydive.assistant

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/** True while the phone lies on its face or is in a pocket, when nobody means to talk to it. */
fun covered(context: Context): Flow<Boolean> = callbackFlow {
    val manager = context.getSystemService(SensorManager::class.java)
    val proximity = manager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    val gravity = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    var near = false
    var down = false
    val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type == Sensor.TYPE_PROXIMITY) near = isNear(event.values[0], event.sensor.maximumRange)
            else down = isFaceDown(event.values[2])
            trySend(near || down)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }
    trySend(false)
    listOfNotNull(proximity, gravity).forEach { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL) }
    awaitClose { manager.unregisterListener(listener) }
}.conflate().distinctUntilChanged()

internal fun isNear(distance: Float, range: Float) = distance < range && distance < 5f

/** [z] is gravity through the screen: about -9.8 when the screen faces the table. */
internal fun isFaceDown(z: Float) = z < -8f
