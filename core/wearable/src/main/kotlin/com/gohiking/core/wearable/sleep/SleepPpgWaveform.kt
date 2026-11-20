package com.gohiking.core.wearable.sleep

/**
 * **一段 PPG 波形**（等间隔采样点）—— **遗留类型**。
 *
 * ## ⚠⚠ 为什么它现在是「遗留」
 *
 * - 【实证】华为表的 PPG 载荷**不是等间隔波形**，而是**逐峰列表**
 *   （取证报告 `SLEEP-PPG.md` §3.7）⇒ ⇒ **解不出连续波形**
 *   ⇒ ⇒ 特征链现在走的是 `com.gohiking.core.wearable.sleep.ppg.PpgPeak`；
 * - ⇒ ⇒ 本类型**保留**是因为「峰检测」（去基线 → 平滑 → 局部极大 → 不应期去重）
 *   这套逻辑本身没问题，**万一将来固件给出连续波形**（例如新格式）可以直接复用
 *   ⇒ ⇒ 但**现在没有任何数据源会产出它**（⚠ 别被它误导）。
 *
 * ## ⚠ 采样率不许写死
 *
 * - 【未知】PPG 的采样率**不在**已知项里 ⇒ ⇒ [sampleRateHz] = `null`
 *   ⇒ ⇒ 表示「**这一段自己也不知道采样率**」。
 *
 * @property startEpochSeconds 波形**第一个采样点**的绝对 UTC epoch 秒。
 * @property sampleRateHz 采样率（Hz）；`null` = 未知。
 * @property samples 采样点（原始幅度单位；⚠ 量纲【未知】，我们只做**相对**比较）。
 */
data class SleepPpgWaveform(
    /** 波形第一个采样点的绝对 UTC epoch 秒。 */
    val startEpochSeconds: Long,

    /** 采样率（Hz）；`null` = 【未知】。 */
    val sampleRateHz: Int?,

    /** 采样点（原始幅度）。 */
    val samples: List<Int>,
)
