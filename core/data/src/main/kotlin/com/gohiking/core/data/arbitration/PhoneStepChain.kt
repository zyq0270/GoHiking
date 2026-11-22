package com.gohiking.core.data.arbitration

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.gohiking.core.location.step.StepSource
import com.gohiking.core.location.step.StepSourceFactory
import com.gohiking.core.resources.R
import com.gohiking.core.wearable.arbitration.DataSourceRef
import com.gohiking.core.wearable.arbitration.PhoneHealthSources

/**
 * **手机计步链**（常态链的**第二个候选源**；PRD `F-WEAR-44` ⑫ 的前提）。
 *
 * ## ⚠ **复用记录链那一条链**（不重写传感器监听）
 *
 * ⚠ 计步的四级降级（`SensorCounterStepSource` / `SensorDetectorStepSource` /
 *   `AccelAlgorithmStepSource` / `UnavailableStepSource`）与它们的判定
 *   （`StepSourcePlan`）**全在 `core:location`** ⇒ 常态链直接用 [StepSourceFactory]，
 *   **不另造一套**（D-37）。
 *
 * ⚠ 由此**白拿**三件事：
 * - **累计值 → 增量**：级①（`TYPE_STEP_COUNTER`）在**建链时取基准** ⇒ 报出来的是
 *   「**建链之后**的步数」（与记录链同一口径）；
 * - **设备重启回退**：级①检出 `raw < lastRaw`（手机重启 ⇒ 开机以来累计**倒退**）⇒
 *   本段**不再累加**并报 `-1` ⇒ 调用方据此**不提交候选**（**绝不 0 冒充**）；
 * - **权限缺失降级**：没有 `ACTIVITY_RECOGNITION` 权限时落到级③（加速度计自研算法）。
 *
 * ## ⚠ 生命周期：**建链一次，断链重连也不重建**
 *
 * ⚠ 重建 ⇒ 计数器**重新取基准**（值归零）⇒ 融合时两源的零点不一致 ⇒ 中位数失真。
 * ⇒ 本类的实例由仓库**持有到进程结束**（重连不重建）⇒ 计数器的零点稳定 ✓。
 *
 * ⚠ **电量**：`TYPE_STEP_COUNTER` 只在迈步时唤醒（很省）；但**级③**（加速度计 50 Hz）
 *   相当费电 ⇒ 真机上若没有计步计数器、又没有 `ACTIVITY_RECOGNITION` 权限，
 *   常态链会一直挂着加速度计 ⇒ **要留意**（记录链是「用户主动开始记录」才挂，可接受）。
 */
class PhoneStepChain(
    /** 计步源本体（`core:location` 的既有链）。 */
    val source: StepSource,
    /** 它的**源身份**（`PHONE_SENSOR|phone||step-counter`；显示名已本地化）。 */
    val sourceRef: DataSourceRef,
) {

    /** 释放底层资源（注销传感器监听）；进程结束也会被系统回收，但**显式释放更干净**。 */
    fun close() {
        source.close()
    }

    companion object {
        /**
         * 手机计步链的**源身份**（显示名本地化）。
         *
         * ⚠ **唯一出处**：常态链的仲裁会话与计步链都用它 ⇒ 同一份口径（D-37）。
         */
        fun phoneSourceRef(context: Context): DataSourceRef = PhoneHealthSources.stepCounter(
            context.getString(R.string.wear_source_phone_step_counter),
        )

        /**
         * 建链（**只建一次**）。
         *
         * @param context 应用上下文（传感器注册要 Context）。
         */
        fun create(context: Context): PhoneStepChain = PhoneStepChain(
            source = StepSourceFactory.create(context, hasActivityRecognitionPermission(context)),
            sourceRef = phoneSourceRef(context),
        )
    }
}

/**
 * 计步权限的真实状态（PRD v1.19 §4.5.3 / F-REC-70）。
 *
 * ⚠ API 29+ 起 `ACTIVITY_RECOGNITION` 是运行时权限，**必须查真实授权状态**：
 *   写死 `true` 会在无权限时去注册计步传感器 —— 系统不给数据不说，
 *   部分 ROM 还会直接抛 `SecurityException` 把常态采集带崩。
 * ⚠ 无权限**不是**「没有步数」，而是降级到级③（加速度计自研算法，不需要该权限）。
 *
 * ⚠ **与记录链同一口径**：记录链有一份**同样**的实现
 *   （`RecordingSession.hasActivityRecognitionPermission`）⇒ **两份并存**
 *   （⚠ 本轮不许改记录链）⇒ **改动时必须同步**（D-37）。
 */
fun hasActivityRecognitionPermission(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        context.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        true // API 28 及以下：安装即授予
    }
