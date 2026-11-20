package com.gohiking.core.wearable.sleep.ppg

/**
 * **一分钟的 HRV 指标**（**每一项都可能不可用**）。
 *
 * ## ⚠⚠ 红线三：不确定就别给
 *
 * ⇒ ⇒ **不可用一律用 `null`**，**绝不用 `0` 冒充**
 * ⇒ ⇒ 「心率算不出来」= `heartRateBpm == null`（**不是** `0`）。
 *
 * @property heartRateBpm 平均心率（bpm）；`null` = 不可用。
 * @property rmssdMs RMSSD（毫秒）；`null` = 不可用。
 * @property sdnnMs SDNN（毫秒）；`null` = 不可用（⚠ 无 1 Hz 插值 ⇒ **有系统偏差**）。
 * @property amplitudeMean 峰幅度均值；`null` = 不可用。
 */
data class PpgHrv(
    /** 平均心率（bpm）；`null` = 不可用。 */
    val heartRateBpm: Double?,

    /** RMSSD（毫秒）；`null` = 不可用。 */
    val rmssdMs: Double?,

    /** SDNN（毫秒）；`null` = 不可用。 */
    val sdnnMs: Double?,

    /** 峰幅度均值；`null` = 不可用。 */
    val amplitudeMean: Double?,
)
