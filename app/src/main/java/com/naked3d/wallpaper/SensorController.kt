package com.naked3d.wallpaper

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.WindowManager
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 传感器控制器：使用旋转向量传感器（融合陀螺仪+加速度计+磁力计）
 * 获取手机姿态，平滑后输出相机偏移量，驱动裸眼3D视差。
 *
 * 核心原理：手机倾斜 → 模拟用户头部移动 → 相机在XY平面偏移 →
 * 不同深度的图层产生不同位移 → 真实视差 = 裸眼3D。
 */
class SensorController(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    // 旋转向量传感器（优先），降级为陀螺仪+加速度计
    private val rotationSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    // 平滑后的相机偏移（归一化 -1~1）
    @Volatile var cameraOffsetX: Float = 0f
        private set
    @Volatile var cameraOffsetY: Float = 0f
        private set

    // 原始姿态角（弧度）
    private var rawPitch = 0f
    private var rawRoll = 0f

    // 平滑因子（0~1，越小越平滑但延迟越高）
    private val smoothFactor = 0.12f

    // 偏移灵敏度（手机倾斜多少度对应满量程偏移）
    private val sensitivityDegrees = 25f
    private val sensitivityRad = Math.toRadians(sensitivityDegrees.toDouble()).toFloat()

    // 最大偏移量（相机位置，单位为场景坐标）
    var maxOffset = 1.5f

    // 校准基准（启动时的姿态作为零点）
    private var calibrated = false
    private var basePitch = 0f
    private var baseRoll = 0f

    // 旋转矩阵缓存
    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    // 加速度计数据（降级方案用）
    private val accelData = FloatArray(3)
    private val gyroData = FloatArray(3)
    private var hasAccel = false
    private var hasGyro = false
    private var lastGyroTime = 0L

    fun start() {
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        } ?: run {
            // 降级：分别注册加速度计和陀螺仪
            accelSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            gyroSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        calibrated = false
    }

    fun recalibrate() {
        calibrated = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> handleRotationVector(event.values)
            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(event.values, 0, accelData, 0, 3)
                hasAccel = true
                updateFromFallback()
            }
            Sensor.TYPE_GYROSCOPE -> {
                System.arraycopy(event.values, 0, gyroData, 0, 3)
                hasGyro = true
                lastGyroTime = event.timestamp
            }
        }
    }

    private fun handleRotationVector(values: FloatArray) {
        // 旋转向量转旋转矩阵
        SensorManager.getRotationMatrixFromVector(rotationMatrix, values)

        // 根据屏幕旋转调整坐标系
        val rot = windowManager.defaultDisplay.rotation
        val remappedMatrix = FloatArray(9)
        when (rot) {
            Surface.ROTATION_0 -> {
                SensorManager.remapCoordinateSystem(
                    rotationMatrix,
                    SensorManager.AXIS_X, SensorManager.AXIS_Y, remappedMatrix
                )
            }
            Surface.ROTATION_90 -> {
                SensorManager.remapCoordinateSystem(
                    rotationMatrix,
                    SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remappedMatrix
                )
            }
            Surface.ROTATION_180 -> {
                SensorManager.remapCoordinateSystem(
                    rotationMatrix,
                    SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, remappedMatrix
                )
            }
            Surface.ROTATION_270 -> {
                SensorManager.remapCoordinateSystem(
                    rotationMatrix,
                    SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, remappedMatrix
                )
            }
            else -> System.arraycopy(rotationMatrix, 0, remappedMatrix, 0, 9)
        }

        SensorManager.getOrientation(remappedMatrix, orientationAngles)
        // orientationAngles: [0]=azimuth(yaw), [1]=pitch, [2]=roll
        rawPitch = orientationAngles[1]
        rawRoll = orientationAngles[2]

        applyCalibrationAndSmooth()
    }

    private fun updateFromFallback() {
        if (!hasAccel) return
        // 仅用加速度计估算倾斜（重力方向）
        val x = accelData[0]
        val y = accelData[1]
        val z = accelData[2]
        rawPitch = atan2(-x, sqrt(y * y + z * z)).toFloat()
        rawRoll = atan2(y, z).toFloat()
        applyCalibrationAndSmooth()
    }

    private fun applyCalibrationAndSmooth() {
        // 首次读数作为基准
        if (!calibrated) {
            basePitch = rawPitch
            baseRoll = rawRoll
            calibrated = true
            return
        }

        // 相对基准的偏移
        var deltaPitch = rawPitch - basePitch
        var deltaRoll = rawRoll - baseRoll

        // 角度包裹（防止 -π/π 跳变）
        deltaPitch = wrapAngle(deltaPitch)
        deltaRoll = wrapAngle(deltaRoll)

        // 映射到 -1~1，带死区
        val normX = clamp(deltaRoll / sensitivityRad, -1f, 1f)
        val normY = clamp(-deltaPitch / sensitivityRad, -1f, 1f)

        // 低通滤波平滑
        cameraOffsetX += (normX * maxOffset - cameraOffsetX) * smoothFactor
        cameraOffsetY += (normY * maxOffset - cameraOffsetY) * smoothFactor
    }

    private fun wrapAngle(angle: Float): Float {
        var a = angle
        while (a > PI) a -= (2 * PI).toFloat()
        while (a < -PI) a += (2 * PI).toFloat()
        return a
    }

    private fun clamp(v: Float, min: Float, max: Float): Float =
        if (v < min) min else if (v > max) max else v

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
