package com.gohiking.core.wearable.driver.huawei.sleep

import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.sleep.SleepStageCalibration

/**
 * **华为表侧「自研分期」的阶段能力**（= **标定状态** ⇒ **可产阶段**）。
 *
 * ## ⭐ 为什么单独一个对象（而不是把常量散在协调器里）
 *
 * - ⚠⚠ **标定配置只应有一处**（D-37「一个口径」）：
 *   [HuaweiSleepCoordinator] 里有**两处**用标定配置（阶段解析 + 诊断表）
 *   ⇒ ⇒ 两处都改成读 [stageCalibration] ⇒ ⇒ **标定落地时只改这一处**；
 * - ⚠⚠ **可产阶段也只应有一处**：它同时被「图例按来源显示」那条链路消费
 *   （见 `com.gohiking.core.wearable.sleep.SleepStageSupport`）⇒ ⇒ 不能各写一份。
 *
 * ## ⚠⚠ 当前状态：**未标定 ⇒ 一个阶段都产不出**（∅）
 *
 * - 【实证】官方 App 的阶段在**闭源 `libCPC.so`** 里 ⇒ ⇒ 我们拿不到；
 * - ⇒ ⇒ 我们只能**自己算**（ACC 体动 + PPG ⇒ 深度标量 ⇒ 阈值分档）
 *   ⇒ ⇒ 而阈值 / 权重**尚未真机标定** ⇒ ⇒ `SleepStageCalibration.uncalibrated()`
 *   ⇒ ⇒ **阶段恒为 `null`** ⇒ ⇒ **产不出任何一档** ⇒ ⇒ 图例**一档都不列**
 *   （⚠ 走「未提供阶段」的降级形态）。
 *
 * ## ⭐ 标定落地后 ⇒ **{深睡, 浅睡, 清醒}**（⚠ **永不产 REM**）
 *
 * - 【实证】红线二：REM 靠自主神经 / 呼吸率，单靠 HRV 与「浅睡」高度混淆
 *   ⇒ ⇒ **不编 REM**（见 `com.gohiking.core.wearable.sleep.SleepStageClassifier`）；
 * - ⇒ ⇒ 表侧自研分期**永远产不出 REM** ⇒ ⇒ 图例里的「快速眼动」**只在戒指侧出现**。
 *
 * @see com.gohiking.core.wearable.sleep.SleepStageSupport 厂商 → 可产阶段的声明表
 */
object HuaweiSleepStageSupport {

    /**
     * **标定后的可产阶段**（⚠ **永不产 REM** —— 红线二）。
     *
     * ⚠ 这是**已标定**时的取值；⚠ **未标定**时 [producibleStages] = **{睡眠中}**（见下）。
     */
    private val CALIBRATED_STAGES: Set<SleepStage> = setOf(
        SleepStage.DEEP,
        SleepStage.LIGHT,
        SleepStage.AWAKE,
    )

    /**
     * **表侧自研分期的标定配置**（⚠ **唯一出处** ⇒ 标定落地时**只改这一处**）。
     *
     * ⚠⚠ **今天 = 未标定**（`SleepStageCalibration.uncalibrated()`）
     * ⇒ ⇒ 阶段恒为 `null`（红线：不编数据）。
     *
     * ⚠ **真机标定落地时**：把这里换成**已标定**的 [SleepStageCalibration]
     * （权重 + 阈值都填好、状态改成 `CALIBRATED`）⇒ ⇒ 协调器的两处调用
     * 与 [producibleStages] **自动跟随**（⇒ ⇒ 只改这一处）。
     */
    val stageCalibration: SleepStageCalibration = SleepStageCalibration.uncalibrated()

    /**
     * **表侧产得出**的阶段（⚠ **由 [stageCalibration] 推导** ⇒ 不会与标定状态脱节）。
     *
     * | 标定状态 | 可产阶段 |
     * |---|---|
     * | **未标定**（今天） | **{睡眠中（深浅未分）}**（⚠ 审查修复：**D-148**） |
     * | **已标定** | **{深睡, 浅睡, 清醒}**（⚠ **永不产 REM**） |
     *
     * ⚠⚠ **未标定 ≠ 产不出任何东西**（审查修复：**D-148**）
     *
     * ⚠ **旧口径**：未标定 ⇒ **∅** ⇒ ⇒ 图例把四档**全灰**、图走「无阶段」降级形态
     *   ⇒ ⇒ 用户看到的是「灰蒙蒙一整条 + 阶段数据未提供」
     *   ⇒ ⇒ ⚠ **其实我们并不是什么都不知道**：厂商给的**睡眠区间**是【实证】的
     *   ⇒ ⇒ **区间内必然在睡** ⇒ ⇒ 只是**深浅**分不出来 ⇒ ⇒ 单开一档「睡眠中」如实表达。
     */
    val producibleStages: Set<SleepStage>
        get() = producibleStagesOf(stageCalibration)

    /**
     * **给定一份标定配置 ⇒ 表侧产得出哪些阶段**（⚠ 纯函数 ⇒ 可单测）。
     *
     * ## ⭐ 为什么单独抽成一个函数（而不是写死在 [producibleStages] 里）
     *
     * - ⚠⚠ 「**未标定 ⇒ ∅ / 已标定 ⇒ 三档**」这条**规则**必须**能被测**
     *   ⇒ ⇒ 「已标定」那一档今天**测不到**（表侧还没标定）⇒ ⇒ 得能**注入**一份标定配置；
     * - ⇒ ⇒ 本函数就是那个注入口（⚠ 纯函数 ⇒ 无状态 ⇒ 无副作用）。
     *
     * @param calibration 标定配置（⚠ **未标定 ⇒ ∅**）。
     * @return 可产阶段（⚠ **永不产 REM** —— 红线二）。
     */
    fun producibleStagesOf(calibration: SleepStageCalibration): Set<SleepStage> =
        if (calibration.isStageCalibrated) CALIBRATED_STAGES else UNCALIBRATED_STAGES

    /**
     * **未标定时能产出的那一档**（= 「在睡，但深浅未分」）。
     *
     * ⚠⚠ **只产这一档**（⚠ 深睡 / 浅睡 / REM / 清醒**都产不出**
     *   ⇒ ⇒ 未标定的夜**不会**出现「浅睡」这种**断言深浅**的阶段）。
     */
    private val UNCALIBRATED_STAGES: Set<SleepStage> = setOf(SleepStage.ASLEEP)
}
