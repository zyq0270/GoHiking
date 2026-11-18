package com.gohiking.core.wearable.arbitration

/**
 * 仲裁规则（§4）。
 *
 * @property metric 规则所属数据类。
 * @property strategy 仲裁策略。
 * @property priority **显式**优先级（具体源）；为空 ⇒ 用 [sourcePreference]。
 * @property sourcePreference 缺省优先级（**候选源类别偏好**，不写死 deviceId）。
 * @property switchDebounceMs 判定「源掉线」所需的连续无数据时长（**按数据类的上报节奏定**，G8）。
 * @property minHoldMs 切换后最少保持多久才允许回切（防抖）。
 * @property freezeOnFirstValid 首次拿到有效值后是否锁定该源（可累加量必须锁）。
 * @property fusionAllowed 是否允许融合（§5.1 的「融合」列；可累加量 / 设备属性族 = 禁止）。
 */
data class ArbitrationRule(
    val metric: MetricClass,
    val strategy: ArbitrationStrategy = ArbitrationStrategy.FALLBACK,
    val priority: List<DataSourceId> = emptyList(),
    val sourcePreference: SourcePreference = SourcePreference.WEARABLE_FIRST,
    val switchDebounceMs: Long,
    val minHoldMs: Long,
    val freezeOnFirstValid: Boolean = false,
    val fusionAllowed: Boolean = true,
) {
    companion object {
        /**
         * 「——」：**不按时间过期**（设备属性族 / 睡眠这类「一段」的量，掉线判定无意义）。
         */
        const val NEVER_EXPIRES_MS: Long = Long.MAX_VALUE

        /**
         * 「整个记录期」：切换后**永不**回切（配合 [freezeOnFirstValid] 一起表达锁定）。
         */
        const val HOLD_FOREVER_MS: Long = Long.MAX_VALUE
    }
}
