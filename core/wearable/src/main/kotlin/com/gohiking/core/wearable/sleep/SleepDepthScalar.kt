package com.gohiking.core.wearable.sleep

/**
 * **逐分钟的睡眠深度标量**（0..100，**0 保留给「醒」**）。
 *
 * ## ⭐ 它是什么
 *
 * - 【实证·结构】华为官方 App 对**戒指**就是「设备给逐分钟标量 + 手机侧阈值贴标签」
 *   （SLEEP-RING.md：≥80 深 / ≥1 浅 / =0 醒）⇒ ⇒ **「标量 → 阈值 → 标签」这条结构业界可行**；
 * - ⚠⚠ **但华为表不给标量**（表侧只有原始 ACC 位图 + 压缩 PPG + 在睡区间）
 *   ⇒ ⇒ **这个标量是我们自己造的** ⇒ ⇒ **权重与阈值一律要真机标定**。
 *
 * @property startMs 这一分钟的起点（epoch 毫秒）。
 * @property value 标量值（**0..100**）；**`null` = 不可用**（未标定 / 特征缺失）。
 * @property reason 不可用的原因；**有值时为 `null`**。
 */
data class SleepDepthScalar(
    /** 分钟起点（epoch 毫秒）。 */
    val startMs: Long,

    /** 标量值（0..100）；`null` = 不可用。 */
    val value: Int?,

    /** 不可用的原因；有值时为 `null`。 */
    val reason: SleepScalarUnavailableReason?,
) {
    /** **有没有值**。 */
    val isAvailable: Boolean get() = value != null
}

/**
 * **标量不可用的原因**（**如实记账** ⇒ 不让「没有值」看起来像「值是 0」）。
 */
enum class SleepScalarUnavailableReason {
    /** ⚠ **权重未标定**（红线一）⇒ ⇒ 一律不产出标量。 */
    NOT_CALIBRATED,

    /** ⚠ **特征不可用**（严格模式下：缺任一特征 ⇒ 整个标量不可用）。 */
    MISSING_FEATURES,
}
