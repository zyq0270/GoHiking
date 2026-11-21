package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.domain.SleepStage

/**
 * **睡眠阶段的阈值分档器** —— 标量 ⇒ 阶段标签。
 *
 * ## ⭐ 结构照抄华为官方对戒指的做法，数值必须标定
 *
 * - 【实证】戒指：官方 App 在**手机侧**用硬编码阈值把「逐分钟标量」贴成
 *   **深睡 / 浅睡 / 清醒**三档（SLEEP-RING.md）⇒ ⇒ **「手机侧阈值贴标签」业界可行**；
 * - ⚠⚠ **但阈值不能直接搬**（SLEEP-STAGE.md §3.6 / §3.9①）：
 *   戒指的标量是**设备固件**算的，我们的标量是**自己用 ACC + PPG 现造的**
 *   ⇒ ⇒ 量纲与分布**毫无可比性** ⇒ ⇒ `80` 在我们这边可能只是「刚睡下」。
 *
 * ## ⚠⚠⚠ 红线二：**永不产出 `REM`**
 *
 * - REM 靠**自主神经 / 呼吸率**，单靠 HRV 与「浅睡」高度混淆（SLEEP-STAGE.md §0 / §3.8）；
 * - 【实证】**旧款 JRing 也没有 REM 档**（⇒ ⇒ 手机侧阈值分期**产不出** REM）
 *   ⇒ ⇒ REM 只有华为的闭源 `libCPC.so` 有 ⇒ ⇒ **取不到** ⇒ ⇒ **不编**。
 * - ⚠⚠ **别拿「LuckRing 有 REM」来抬这条线**（⚠ LuckRing 的 REM 是**固件自己分**的、
 *   【推断】待真机核对；⚠ 而**本类**是「用 ACC + PPG 现算」的自研分期
 *   ⇒ ⇒ 它的输入里**没有**能判 REM 的东西 ⇒ ⇒ **红线二不动**）。
 * - ⇒ ⇒ 本类**只会**返回 [SleepStage.AWAKE] / [SleepStage.LIGHT] / [SleepStage.DEEP]。
 *
 * ## ⚠⚠ 红线一：**阈值未标定 ⇒ 不产出阶段**
 *
 * ⇒ ⇒ `stage = null` ⇒ ⇒ 界面走「无阶段」降级形态（`SleepStageCoverage.NONE`）。
 */
object SleepStageClassifier {

    /**
     * **按标定配置分档**（**总闸在配置里**）。
     *
     * @param scalar 逐分钟标量。
     * @param calibration 标定配置（⚠ **未标定 ⇒ 返回 `null`**）。
     * @return 阶段标签；⚠ **可能是 `null`**（未标定 / 标量不可用）。
     */
    fun classify(
        scalar: SleepDepthScalar,
        calibration: SleepStageCalibration,
    ): SleepStage? {
        if (!calibration.isStageCalibrated) return null
        val thresholds = calibration.thresholds ?: return null
        return classifyByThresholds(scalar, thresholds)
    }

    /**
     * **按阈值分档**（**不查总闸** —— 阈值自己给）。
     *
     * ## ⚠ 分档口径
     *
     * ```
     * 标量不可用        ⇒ null（没有值就没有档）
     * 标量 ≤ 0          ⇒ AWAKE（区间外 ⇒ 硬约束一：0 = 醒）
     * 标量 ≥ 深睡阈值   ⇒ DEEP
     * 标量 ≥ 浅睡阈值   ⇒ LIGHT
     * 其余（区间内但很低）⇒ AWAKE（区间内醒来 —— 官方也是这一档）
     * ```
     *
     * @param scalar 逐分钟标量。
     * @param thresholds 阈值（⚠ **非法阈值 ⇒ 返回 `null`**，不瞎贴档）。
     * @return 阶段标签；⚠ **可能是 `null`**。
     */
    fun classifyByThresholds(
        scalar: SleepDepthScalar,
        thresholds: SleepStageThresholds,
    ): SleepStage? {
        if (!thresholds.isValid) return null
        val value = scalar.value ?: return null
        if (value <= 0) return SleepStage.AWAKE
        if (value >= thresholds.deepThreshold) return SleepStage.DEEP
        if (value >= thresholds.lightThreshold) return SleepStage.LIGHT
        // ⚠ 区间内但深度分很低 ⇒ 「区间内醒来」⇒ AWAKE（⚠ **不是** REM、**不是** null）
        return SleepStage.AWAKE
    }
}
