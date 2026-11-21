// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.location.compass

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.WindowManager
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow

/**
 * 罗盘**三级可用性**（DEV §5.3.3 降级链）。
 *
 * - [RELATIVE_HEADING]：`TYPE_ROTATION_VECTOR` 可用 → 相对箭头（主路径，[CompassProvider.headingDeg] 有值）；
 * - [ABSOLUTE_BEARING]：无旋转矢量，但加速度计 + 磁力计齐备 → 绝对方位角 + 文字方向降级；
 * - [UNAVAILABLE]：连绝对方位角都拿不到 → 只显示剩余距离。
 *
 * 本枚举只描述「该走哪级」，具体 ②③ 的数据（文字方位 / 纯距离）由调用方按此分支处理。
 */
enum class CompassAvailability {
    /** 相对朝向：可画「目标在设备哪个方向」的相对箭头 */
    RELATIVE_HEADING,

    /** 绝对方位角：加速度计 + 磁力计（或 GPS 航迹）给绝对方位角 + 文字方向 */
    ABSOLUTE_BEARING,

    /** 完全不可用：只显示剩余距离 */
    UNAVAILABLE,
    ;

    companion object {
        /**
         * 纯判定：旋转矢量优先，其次「加速度 + 磁力」，都没有才完全不可用。
         * 抽成纯函数便于 JVM 单测覆盖三级降级，无需 Android 传感器。
         */
        fun of(
            hasRotationVector: Boolean,
            hasAccelerometer: Boolean,
            hasMagnetometer: Boolean,
        ): CompassAvailability = when {
            hasRotationVector -> RELATIVE_HEADING
            hasAccelerometer && hasMagnetometer -> ABSOLUTE_BEARING
            else -> UNAVAILABLE
        }
    }
}

/**
 * 罗盘源（盲步 F-BLIND-06 的方向箭头，PRE-6）。
 *
 * ## 为什么必须有独立的罗盘
 * `LocationFix.bearing` 是 **GPS 航迹方向**（设备运动方向），**不是设备朝向**：
 * 站着不动时它没有意义，原地转身它也不变。用它画「目标在哪个方向」的箭头会给出错误指引。
 * 设备朝向必须来自 `TYPE_ROTATION_VECTOR`（陀螺仪 + 加速度计 + 磁力计融合）。
 *
 * ## 降级链（DEV §5.3.3）
 * ① `TYPE_ROTATION_VECTOR` 可用 → 相对箭头（主路径）
 * ② 不可用 → 调用方退化为「绝对方位角 + 文字方向」
 * ③ 两者都不可用 → 只显示剩余距离
 * [CompassProvider.availability] 把当前设备落在哪一级明确告知调用方；本类只负责产出 ① 的
 * 朝向数据，②③ 的展示仍由 UI/Resolver 处理。
 *
 * ## 生命周期
 * 与既有传感器一致（DEV §6.3）：**仅在盲步行走页存活时注册**，离开页面立即注销，
 * 否则后台持续采样耗电（比计步更严重 —— 陀螺仪一直转）。
 */
interface CompassProvider {
    /** 设备朝向（正北为 0，顺时针增大，0–360）；传感器不可用时为 null */
    val headingDeg: Flow<Double?>

    /** 设备是否具备方向感知能力（决定 UI 走相对箭头还是绝对方位角降级） */
    val available: Boolean

    /** 三级可用性（相对朝向 / 绝对方位角 / 完全不可用），供 UI 选择降级分支 */
    val availability: StateFlow<CompassAvailability>

    /** 注销传感器监听（离开页面必须调用） */
    fun close(): Unit
}

/**
 * 基于 `TYPE_ROTATION_VECTOR` 的罗盘实现。
 *
 * @param displayRotation 屏幕旋转（用于把设备坐标重映射到「屏幕上方 = 设备前方」）。
 *   传 null 时不做重映射，按设备自然朝向计算。
 */
class RotationVectorCompassProvider(
    private val sensorManager: SensorManager,
    displayRotation: Int? = null,
) : CompassProvider {

    private val rotationMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientation = FloatArray(3)
    private val adjustedOrientation = FloatArray(3)

    /** 上一帧方位角，用于角度环绕插值（0°↔360° 边界不跳变） */
    private var lastAzimuth: Double? = null

    /** 构造时按传感器能力解析三级可用性；仍保持工厂重建，横屏重映射不改成单例 */
    override val availability: StateFlow<CompassAvailability> =
        MutableStateFlow(resolveAvailability(sensorManager)).asStateFlow()

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent): Unit {
            if (event.sensor?.type != Sensor.TYPE_ROTATION_VECTOR) return
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            val matrix = if (displayRotation != null) {
                // 把设备坐标重映射到当前屏幕朝向：屏幕上方 = 设备前方
                val (axisX, axisY) = when (displayRotation) {
                    Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                    Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                    Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                    else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
                }
                SensorManager.remapCoordinateSystem(rotationMatrix, axisX, axisY, remappedMatrix)
                remappedMatrix
            } else {
                rotationMatrix
            }
            SensorManager.getOrientation(matrix, orientation)
            // orientation[0] = 绕 Z 轴旋转 = 方位角（弧度，逆时针为负）
            var azimuth = Math.toDegrees(orientation[0].toDouble())
            azimuth = (azimuth + 360.0) % 360.0

            // 环绕插值：上一帧 359°、当前帧 1° 时，差值是 -358°（= +2°），
            // 直接用会让箭头瞬间转一整圈。跨 180° 边界时补 ±360 后取最短路径。
            val prev = lastAzimuth
            if (prev != null) {
                var delta = azimuth - prev
                if (delta > 180.0) delta -= 360.0
                if (delta < -180.0) delta += 360.0
                azimuth = (prev + delta + 360.0) % 360.0
            }
            lastAzimuth = azimuth
            producer?.trySend(azimuth)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private var producer: ProducerScope<Double?>? = null

    override val available: Boolean =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null

    override val headingDeg: Flow<Double?> = callbackFlow {
        if (!available) {
            trySend(null)
            awaitClose { }
            return@callbackFlow
        }
        producer = this
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return@callbackFlow
        sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        awaitClose {
            sensorManager.unregisterListener(listener)
            producer = null
        }
    }

    override fun close(): Unit {
        sensorManager.unregisterListener(listener)
        producer = null
    }

    companion object {
        /** 从 Context 构造，自动读取当前屏幕旋转 */
        fun create(context: Context): CompassProvider {
            val sm = context.getSystemService(SensorManager::class.java)
                ?: return UnavailableCompassProvider
            val rotation = currentRotation(context)
            return RotationVectorCompassProvider(sm, rotation)
        }

        /** 按三种传感器是否存在解析三级可用性；任一查询失败兜底为 UNAVAILABLE */
        private fun resolveAvailability(sm: SensorManager): CompassAvailability = runCatching {
            CompassAvailability.of(
                hasRotationVector = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null,
                hasAccelerometer = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null,
                hasMagnetometer = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) != null,
            )
        }.getOrDefault(CompassAvailability.UNAVAILABLE)

        /**
         * 当前屏幕旋转（Surface.ROTATION_*）。
         * API 30+ 用 `Context.getDisplay()`；更早版本回退 `WindowManager.defaultDisplay`
         * （该 API 自 API 30 起废弃，此处仅为 minSdk 26 的兼容分支）。
         */
        private fun currentRotation(context: Context): Int? = try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                context.display?.rotation
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation
            }
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * 罗盘**工厂**（盲步 F-BLIND-06）。
 *
 * 为什么要工厂而不是单例：
 * - [RotationVectorCompassProvider] 在构造时读取**当前屏幕旋转**用于坐标重映射，
 *   屏幕方向变了就得重建，否则箭头在横屏下会偏 90°；
 * - 传感器监听的生命周期是「每场盲步」——开始盲步时注册，结束/暂停时注销。
 *   单例会让监听跨越多场记录，空转耗电。
 *
 * 与 `AltitudeFuserFactory`（DEV 冻结决策 H-3/D10）同款思路：**有逐场状态的依赖注入工厂**。
 */
fun interface CompassProviderFactory {
    /** 新建一个罗盘实例；调用方负责在不用时 [CompassProvider.close] */
    fun create(): CompassProvider
}

/** 设备无方向传感器时的占位实现：三级可用性恒为 UNAVAILABLE，调用方走「仅显示剩余距离」降级 */
object UnavailableCompassProvider : CompassProvider {
    private val flow = kotlinx.coroutines.flow.flowOf<Double?>(null)
    override val headingDeg: Flow<Double?> = flow
    override val available: Boolean = false
    override val availability: StateFlow<CompassAvailability> =
        MutableStateFlow(CompassAvailability.UNAVAILABLE).asStateFlow()
    override fun close() = Unit
}

/**
 * 方位角 → 八向序号（供 UI 本地化展示「东北 45°」）。
 *
 * ⚠ **只给序号，不给文案**：方位词必须走 `core/resources` 的字符串数组本地化
 * （盲步设计文档 §7.3），`core:location` 是纯逻辑层，不应出现任何展示文案。
 */
object CompassCardinal {
    /** 八向序号：0=北 1=东北 2=东 3=东南 4=南 5=西南 6=西 7=西北 */
    fun index(deg: Double): Int = Math.round(normalize(deg) / 45.0).toInt() % 8

    private fun normalize(deg: Double): Double {
        val d = deg % 360.0
        return if (d < 0) d + 360.0 else d
    }
}
