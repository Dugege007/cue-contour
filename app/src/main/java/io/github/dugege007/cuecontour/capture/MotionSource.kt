package io.github.dugege007.cuecontour.capture

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

/** 一份传感器订阅。跟踪只消费陀螺仪与重力，全数据录像另收集可用通道的原始样本。 */
internal class MotionSource(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private var worker: HandlerThread? = null
    @Volatile private var listener: SensorEventListener? = null
    @Volatile private var journal: CaptureJournal? = null
    private val baseline = listOf(Sensor.TYPE_GYROSCOPE,Sensor.TYPE_GRAVITY)

    fun track(next: SensorEventListener?) {
        if (listener === next) return
        listener = next
        if (journal == null) configure()
    }

    fun record(next: CaptureJournal?) {
        if (next === journal) return
        journal = next
        configure()
    }

    private fun configure() {
        val sensors = manager ?: return
        sensors.unregisterListener(this)
        if (listener == null && journal == null) {
            worker?.quitSafely()
            worker = null
            return
        }
        val thread = worker ?: HandlerThread("motion-samples").also { it.start(); worker = it }
        val handler = Handler(thread.looper)
        val full = journal
        for (type in if (full != null) streams.keys else baseline) {
            val sensor = sensors.getDefaultSensor(type)
            val interval = when {
                full == null -> 20_000
                type == Sensor.TYPE_GYROSCOPE || type == Sensor.TYPE_ACCELEROMETER -> 5_000
                type == Sensor.TYPE_PRESSURE || type == Sensor.TYPE_LIGHT -> 100_000
                else -> 20_000
            }
            val ok = sensor != null && runCatching {
                sensors.registerListener(this,sensor,interval,handler)
            }.getOrDefault(false)
            full?.sensorStatus(type,ok,interval)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    override fun onSensorChanged(event: SensorEvent) {
        val type = event.sensor.type
        if (type in baseline && event.values.size >= 3) listener?.onSensorChanged(event)
        journal?.sensor(type,event.timestamp,SystemClock.elapsedRealtimeNanos(),event.accuracy,event.values.copyOf())
    }

    fun close() {
        listener = null
        journal = null
        configure()
    }

    companion object {
        val streams = linkedMapOf(
            Sensor.TYPE_GYROSCOPE to ("gyro" to "rad/s"),
            Sensor.TYPE_ACCELEROMETER to ("accelerometer" to "m/s²"),
            Sensor.TYPE_GRAVITY to ("gravity" to "m/s²"),
            Sensor.TYPE_ROTATION_VECTOR to ("rotationVector" to "quaternion"),
            Sensor.TYPE_LINEAR_ACCELERATION to ("linearAcceleration" to "m/s²"),
            Sensor.TYPE_GYROSCOPE_UNCALIBRATED to ("gyroUncalibrated" to "rad/s"),
            Sensor.TYPE_ACCELEROMETER_UNCALIBRATED to ("accelUncalibrated" to "m/s²"),
            Sensor.TYPE_MAGNETIC_FIELD to ("magneticField" to "µT"),
            Sensor.TYPE_PRESSURE to ("pressure" to "hPa"),
            Sensor.TYPE_LIGHT to ("light" to "lx"),
        )
    }
}
