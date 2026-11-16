package com.gohiking.core.wearable.session

import com.gohiking.core.wearable.domain.HealthSample

/**
 * 指标新鲜度（docs/WEARABLE-HEALTH-DEVICE.md §7.2）—— 纯逻辑，可 JVM 单测。
 *
 * 判定**一律用 `receivedAtMs`**（手机侧接收时间），不受设备时钟偏差影响。
 */
object FreshnessPolicy {

    /**
     * 样本此刻是否还可信。
     *
     * - 样本为 null ⇒ 不可信；
     * - `value == null`（设备未上报）⇒ 不可信；
     * - 超过 [maxAgeMs] ⇒ 过期 ⇒ UI 显示「—」，**绝不显示冻结的数字**（PRD「绝不编造」）。
     *
     * 过期窗口按能力区分（§7.2）：心率 5–10 s；电量等快照另设策略。
     */
    fun isFresh(sample: HealthSample?, nowMs: Long, maxAgeMs: Long): Boolean =
        sample != null && sample.value != null && nowMs - sample.receivedAtMs <= maxAgeMs
}
