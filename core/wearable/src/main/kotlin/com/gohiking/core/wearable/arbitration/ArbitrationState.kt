package com.gohiking.core.wearable.arbitration

/**
 * 仲裁状态（跨次调用的记忆）—— **纯数据**，由调用方持久化 / 持有。
 *
 * ⚠ 状态里**不存数值**，只存「源身份 + 时间」⇒ 切源不会让旧值复活（G4：不显示冻结值）。
 *
 * @property activeSource 当前生效源（对外输出所用的源）。
 * @property activeSourceLastDataAtMs 当前生效源**最后一次收到数据**的时刻（手机侧接收时间）。
 * @property lastSwitchAtMs 最近一次源切换的时刻（[ArbitrationRule.minHoldMs] 的计时起点）。
 * @property previousSource 上一个生效源（切换事件里记「前后源」）。
 * @property frozenSource [ArbitrationRule.freezeOnFirstValid] 锁定的源（锁定后整个记录期不回退）。
 * @property frozenAtMs 锁定发生的时刻。
 */
data class ArbitrationState(
    val activeSource: DataSourceRef? = null,
    val activeSourceLastDataAtMs: Long? = null,
    val lastSwitchAtMs: Long? = null,
    val previousSource: DataSourceRef? = null,
    val frozenSource: DataSourceRef? = null,
    val frozenAtMs: Long? = null,
) {
    /** 当前生效源的稳定标识。 */
    val activeSourceId: DataSourceId? get() = activeSource?.id

    /** 是否已锁定（[ArbitrationRule.freezeOnFirstValid]）。 */
    val isFrozen: Boolean get() = frozenSource != null
}
