package com.gohiking.core.wearable.sleep

/**
 * **逐分钟的睡眠特征**（= SLEEP-STAGE.md §3.4 的「特征向量」，**还不是**标量）。
 *
 * ## ⭐ 每个特征**各自**带可用性
 *
 * ⚠⚠ **红线三：不确定就别给** ⇒ ⇒
 * ⇒ **不可用的特征一律用 `null` 表示**，**绝不用 `0` 冒充**。
 * ⇒ ⇒ 「心率算不出来」= `heartRateBpm == null`（**不是** `0`）。
 * ⇒ ⇒ 「PPG 质量差」= RMSSD / SDNN 都是 `null`。
 *
 * ## ⚠ 为什么「体动」要同时给「格数」和「观测格数」
 *
 * - [activitySlots] = 该分钟**有体动**的 4 秒格数（0..15）；
 * - [activityObservedSlots] = 该分钟**有观测**的 4 秒格数（**没有数据的格不算**）；
 * - [activityRatio] = `activitySlots / activityObservedSlots`（**归一化体动量**，0..1）。
 *
 * ⚠ **为什么要分母**：ACC 记录可能只覆盖了半分钟 ⇒ ⇒
 * ⇒ 拿「3 格体动」去比「15 格」是错的（那半分钟根本没数据）⇒ ⇒ **分母必须是观测数**。
 *
 * ## ⚠⚠ 为什么**另外**给「1 的个数」（[activityOnesCount]）
 *
 * - 【未知】ACC `status` 位的**极性**（`1` = 有体动 还是 `1` = 静止）**没有字节级铁证**
 *   ⇒ ⇒ 而 [activitySlots] 是**按极性换算过**的 ⇒ ⇒ 极性猜错 ⇒ **整列都错**；
 * - ⇒ ⇒ 所以额外给一份**极性无关**的原始计数（`1` 的个数）
 *   ⇒ ⇒ 真机对齐时**二选一**即可（诊断器会同时打 `act1` 与 `15 − act1` 两列）。
 *
 * ## ⚠ PPG 侧（【实证】载荷是**逐峰列表**，不是波形）
 *
 * - [ppgPeakCount] = 该分钟内的**峰数**（⚠ `null` = 整个 PPG 输入为空 ⇒ 该分钟无 PPG 数据）；
 * - [ppgRrMeanMs] = 该分钟的**平均 RR 间期**（毫秒；⚠ 直接观测值，**即使 HRV 判为不可用也会有**）。
 *
 * @property startMs 这一分钟的**起点**（epoch 毫秒；**对齐整分钟**）。
 * @property activitySlots 有体动的 4 秒格数；**`null` = 体动不可用**。
 * @property activityObservedSlots 有观测的 4 秒格数；**`null` = 完全没有观测**。
 * @property activityOnesCount 该分钟内 `status` 位为 **1** 的格数（**极性无关**）；`null` = 没有观测。
 * @property activityRatio 归一化体动量（0..1）；**`null` = 体动不可用**。
 * @property heartRateBpm 平均心率（bpm）；**`null` = 不可用**。
 * @property rmssdMs 相邻 RR 间期的均方根差（毫秒）；**`null` = 不可用**。
 * @property sdnnMs 所有 RR 间期的标准差（毫秒）；**`null` = 不可用**。
 * @property ppgAmplitudeMean 峰幅度均值（原始单位）；**`null` = 不可用**。
 * @property ppgPeakCount 该分钟内的峰数；**`null` = 没有 PPG 数据**。
 * @property ppgRrMeanMs 该分钟的平均 RR 间期（毫秒）；**`null` = 算不出**。
 */
data class SleepMinuteFeature(
    /** 分钟起点（epoch 毫秒）。 */
    val startMs: Long,

    /** 有体动的 4 秒格数；`null` = 不可用。 */
    val activitySlots: Int?,

    /** 有观测的 4 秒格数；`null` = 完全没有观测。 */
    val activityObservedSlots: Int?,

    /** `status` 位为 1 的格数（**极性无关**）；`null` = 没有观测。 */
    val activityOnesCount: Int? = null,

    /** 归一化体动量（0..1）；`null` = 不可用。 */
    val activityRatio: Double?,

    /** 平均心率（bpm）；`null` = 不可用。 */
    val heartRateBpm: Double?,

    /** RMSSD（毫秒）；`null` = 不可用。 */
    val rmssdMs: Double?,

    /** SDNN（毫秒）；`null` = 不可用。 */
    val sdnnMs: Double?,

    /** 峰幅度均值（原始单位）；`null` = 不可用。 */
    val ppgAmplitudeMean: Double?,

    /** 该分钟内的峰数；`null` = 没有 PPG 数据。 */
    val ppgPeakCount: Int? = null,

    /** 该分钟的平均 RR 间期（毫秒）；`null` = 算不出。 */
    val ppgRrMeanMs: Double? = null,
) {
    /** **体动**是否可用。 */
    val hasActivity: Boolean get() = activityRatio != null

    /** **心率**是否可用。 */
    val hasHeartRate: Boolean get() = heartRateBpm != null

    /** **HRV（RMSSD / SDNN）**是否可用。 */
    val hasHrv: Boolean get() = rmssdMs != null && sdnnMs != null

    /**
     * **是否「什么都没算出来」** —— 三个特征组**全**不可用。
     *
     * ⚠ 这种分钟**不产出标量**（严格模式）⇒ ⇒ 界面走「无阶段」降级形态。
     */
    val isEmpty: Boolean
        get() = !hasActivity && !hasHeartRate && !hasHrv
}
