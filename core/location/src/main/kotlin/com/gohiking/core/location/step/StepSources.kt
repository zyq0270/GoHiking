// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.location.step

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import timber.log.Timber

/**
 * 计步源（DEV §4.4，依据 PRD 4.5.3 四级降级）。
 *
 * wire 协议值（不翻译，i18n 冻结决策 8）：SENSOR_COUNTER / SENSOR_DETECTOR /
 * ACCEL_ALGORITHM / UNAVAILABLE / MANUAL。
 */
interface StepSource {
    /** 实时步数；不可用时为 -1（UI 显示「—」，允许手动补录） */
    val steps: Flow<Int>
    val wire: String

    /** 暂停期间不计步：暂停时冻结计数（级①更新基准），默认空实现 */
    fun pause(): Unit {}
    fun resume(): Unit {}

    /**
     * 释放底层资源（注销传感器监听）。H-04：此前三处 registerListener 均无配对 unregister，
     * 记录停止后加速度计仍按 SENSOR_DELAY_GAME 采样，持续耗电。
     */
    fun close(): Unit {}
}

object StepWire {
    const val SENSOR_COUNTER = "SENSOR_COUNTER"
    const val SENSOR_DETECTOR = "SENSOR_DETECTOR"
    const val ACCEL_ALGORITHM = "ACCEL_ALGORITHM"
    const val UNAVAILABLE = "UNAVAILABLE"
    const val MANUAL = "MANUAL"
}

/** 级④：不可用 */
object UnavailableStepSource : StepSource {
    private val flow = MutableStateFlow(-1)
    override val steps: Flow<Int> = flow
    override val wire: String = StepWire.UNAVAILABLE
}

/** 级①：TYPE_STEP_COUNTER（开机以来累计值 → 记录开始取基准；暂停时更新基准） */
class SensorCounterStepSource(
    private val sensorManager: SensorManager,
) : StepSource {

    private val flow = MutableStateFlow(0)
    override val steps: Flow<Int> = flow
    override val wire: String = StepWire.SENSOR_COUNTER

    private var baseRaw = -1L
    private var accumulated = 0
    private var lastRaw = -1L
    private var regressed = false // F-REC-72：设备重启回退检测
    private var paused = false

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent): Unit {
            val raw = event.values.firstOrNull()?.toLong() ?: return
            if (raw < lastRaw) {
                // F-REC-72：current < lastRaw → 设备重启 → 本段不再累加，UI 提示
                regressed = true
                flow.value = -1
                return
            }
            lastRaw = raw
            if (baseRaw < 0) baseRaw = raw
            if (!paused && !regressed) {
                flow.value = accumulated + (raw - baseRaw).toInt()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /**
     * 传感器是否**真的注册成功**。
     *
     * ⚠ 审查修复：`registerListener` 返回 `Boolean`，此前三处都丢弃了返回值
     * ⇒ 部分 ROM 在后台/省电模式拒绝注册时，本类「构造成功、永远 0 步、
     * `wire` 仍报 SENSOR_COUNTER」⇒ 界面显示「0 步」而不是「—」。
     * ⇒ 现在把结果暴露给 [StepSourceFactory]，由它降级到下一级。
     */
    val registered: Boolean

    init {
        registered = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL)
        } ?: false
    }

    override fun pause(): Unit {
        // 暂停期间不计步：把当前 raw 冻结进累计
        if (lastRaw >= 0 && baseRaw >= 0 && !regressed) {
            accumulated += (lastRaw - baseRaw).toInt()
            baseRaw = lastRaw
        }
        paused = true
    }

    /**
     * 继续：**必须重设基准**，否则暂停期间走的步数会在恢复瞬间一次性补计。
     *
     * ⚠ 审查修复：原实现只 `paused = false`，而 [onSensorChanged] 在暂停期间**仍然推进
     *   `lastRaw`**（只是不发布）。于是恢复后第一个回调算出 `accumulated + (raw - baseRaw)`，
     *   差额 = 整个暂停期间走过的步数 —— 用户暂停休息 20 分钟（去拍照 / 买水走了 800 步）
     *   再继续，步数会**跳增 800**，`trip.steps` 不再反映记录期间的活动量。
     *   `TYPE_STEP_COUNTER` 报的是**开机累计值**，所以这里的差额必然是真实走过的步数。
     *
     * ⇒ 把基准对齐到「暂停结束这一刻」的读数，暂停区间的步数一并丢弃（产品语义：
     *   暂停期间不计步，见类注释）。暂停期间的读数只用于**保持 lastRaw 同步**。
     */
    override fun resume(): Unit {
        if (lastRaw >= 0 && baseRaw >= 0 && !regressed) {
            baseRaw = lastRaw
        }
        paused = false
    }

    override fun close(): Unit {
        paused = true
        sensorManager.unregisterListener(listener)
    }
}

/** 级②：TYPE_STEP_DETECTOR（每事件 +1） */
class SensorDetectorStepSource(private val sensorManager: SensorManager) : StepSource {

    private val flow = MutableStateFlow(0)
    override val steps: Flow<Int> = flow
    override val wire: String = StepWire.SENSOR_DETECTOR
    private var paused = false

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent): Unit {
            if (paused) return
            if (event.sensor?.type == Sensor.TYPE_STEP_DETECTOR) {
                flow.value = flow.value + 1
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /** 传感器是否真的注册成功（同 [SensorCounterStepSource.registered]）。 */
    val registered: Boolean

    init {
        registered = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL)
        } ?: false
    }

    override fun pause(): Unit {
        paused = true
    }

    override fun resume(): Unit {
        paused = false
    }

    override fun close(): Unit {
        paused = true
        sensorManager.unregisterListener(listener)
    }
}

/** 级③：加速度计自研算法（50Hz → AccelStepDetector） */
class AccelAlgorithmStepSource(
    private val sensorManager: SensorManager,
    clock: () -> Long = System::currentTimeMillis,
) : StepSource {

    private val flow = MutableStateFlow(0)
    override val steps: Flow<Int> = flow
    override val wire: String = StepWire.ACCEL_ALGORITHM
    private val detector = AccelStepDetector(timestampMs = clock)
    private var paused = false

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent): Unit {
            if (paused) return
            val v = event.values
            // 50Hz：靠 SENSOR_DELAY_GAME 近似，无需自行节流（重复样本无峰值影响）
            if (detector.accept(v[0], v[1], v[2])) {
                flow.value = detector.steps
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    init {
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun pause(): Unit {
        paused = true
    }

    override fun resume(): Unit {
        paused = false
    }

    override fun close(): Unit {
        paused = true
        sensorManager.unregisterListener(listener)
    }
}

/** 计步源级别（PRD §4.5.3 的 ①②③④） */
enum class StepLevel { COUNTER, DETECTOR, ACCEL, UNAVAILABLE }

/**
 * 计步源选择的**纯判定**（与设备无关，便于单测）。
 *
 * 关键点：**没有 `ACTIVITY_RECOGNITION` 权限时 ①② 都不可用，直接落到 ③**
 * （加速度计自研算法不需要任何运行时权限），而不是「完全不可用」。
 */
object StepSourcePlan {
    fun decide(
        hasPermission: Boolean,
        hasCounter: Boolean,
        hasDetector: Boolean,
        hasAccel: Boolean,
    ): StepLevel = when {
        hasPermission && hasCounter -> StepLevel.COUNTER
        hasPermission && hasDetector -> StepLevel.DETECTOR
        hasAccel -> StepLevel.ACCEL
        else -> StepLevel.UNAVAILABLE
    }
}

/** 四级降级工厂（DEV §4.4） */
object StepSourceFactory {
    /**
     * @param hasPermission `ACTIVITY_RECOGNITION` 的真实授权状态（API 29+ 需要；此前系统自动授予）。
     *
     * ⚠ **无权限时直接落到级③（加速度计自研算法）**，不是「完全不可用」——
     * 加速度计不需要任何运行时权限，PRD §4.5.3 的降级链是这么定义的
     * （v1.19 补：「①② 需 `ACTIVITY_RECOGNITION`，未授权时直接落到 ③」）。
     */
    fun create(ctx: Context, hasPermission: Boolean): StepSource {
        val sm = ctx.getSystemService(SensorManager::class.java) ?: return UnavailableStepSource
        val level = StepSourcePlan.decide(
            hasPermission = hasPermission,
            hasCounter = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null,
            hasDetector = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null,
            hasAccel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null,
        )
        // 级①②：注册监听在构造期完成，缺权限时系统会抛 SecurityException ——
        // 捕获后降级到级③，不让记录流程崩在这里。
        // ⚠ 审查修复：`registerListener` 返回 false（部分 ROM 后台/省电模式拒绝注册）时
        //   **同样降级**，而不是「构造成功但永远 0 步」（那会把「没有数据」显示成「0 步」）。
        val counter: StepSource? = if (level == StepLevel.COUNTER) {
            try {
                SensorCounterStepSource(sm).takeIf { it.registered }
            } catch (e: SecurityException) {
                Timber.w(e, "计步传感器注册被拒，降级")
                null
            }
        } else {
            null
        }
        val detector: StepSource? =
            if (level == StepLevel.DETECTOR || (level == StepLevel.COUNTER && counter == null)) {
                try {
                    SensorDetectorStepSource(sm).takeIf { it.registered }
                } catch (e: SecurityException) {
                    Timber.w(e, "计步检测器注册被拒，降级")
                    null
                }
            } else {
                null
            }
        return counter
            ?: detector
            ?: when (level) {
                StepLevel.ACCEL, StepLevel.COUNTER, StepLevel.DETECTOR -> accelOrUnavailable(sm)
                StepLevel.UNAVAILABLE -> UnavailableStepSource
            }
    }

    private fun accelOrUnavailable(sm: SensorManager): StepSource =
        if (sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null) {
            AccelAlgorithmStepSource(sm)
        } else {
            UnavailableStepSource
        }

    /** 只捕获 SecurityException（权限/厂商 ROM 拒绝注册），不吞协程取消等其它异常 */
    private fun createOrNull(factory: () -> StepSource): StepSource? =
        try {
            factory()
        } catch (e: SecurityException) {
            Timber.w(e, "计步传感器注册被拒，降级到加速度计算法")
            null
        }
}
