package net.coraxx.evbatteryinspector.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager

/**
 * Height change during a session from the phone's air pressure sensor: no location, no GPS.
 * Only runs when the user turned on "Record altitude". Android needs no permission for it.
 */
class Altimeter(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = manager.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private var running = false
    private var startHeight: Double? = null
    private var smoothed: Double? = null

    val isAvailable: Boolean get() = sensor != null

    /** Metres above the point where [start] was called; null until the first reading. */
    @Volatile var metres: Double? = null
        private set

    fun start() {
        val sensor = sensor ?: return
        if (running) return
        running = true
        startHeight = null
        smoothed = null
        metres = null
        manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    fun stop() {
        if (!running) return
        manager.unregisterListener(this)
        running = false
        metres = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        val height = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, event.values[0]).toDouble()
        // The raw pressure jitters by a few decimetres; iOS hands out an already smoothed value.
        val s = smoothed?.let { it + (height - it) * 0.1 } ?: height
        smoothed = s
        val base = startHeight ?: s.also { startHeight = it }
        metres = s - base
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
