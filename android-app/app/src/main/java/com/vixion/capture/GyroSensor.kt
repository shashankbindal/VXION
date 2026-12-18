package com.vixion.capture

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread

/**
 * Streams the raw gyroscope (device axes, rad/s) at SENSOR_DELAY_FASTEST to [onSample] on a dedicated thread.
 * [onSample] receives the SensorEvent timestamp, which is on the SystemClock.elapsedRealtimeNanos clock.
 */
class GyroSensor(context: Context, private val onSample: (timestampNs: Long, x: Float, y: Float, z: Float) -> Unit) : SensorEventListener {

    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val gyroscope: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private var thread: HandlerThread? = null

    val isAvailable: Boolean get() = gyroscope != null

    fun start(): Boolean {
        val sensor = gyroscope ?: return false
        val worker = HandlerThread("vixion-gyro").also { it.start() }
        thread = worker
        val registered = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST, Handler(worker.looper))
        if (!registered) stop()
        return registered
    }

    /** Unregisters immediately and stops the sensor thread. */
    fun stop() {
        sensorManager.unregisterListener(this)
        thread?.quitSafely()
        thread = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        onSample(event.timestamp, event.values[0], event.values[1], event.values[2])
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
}
