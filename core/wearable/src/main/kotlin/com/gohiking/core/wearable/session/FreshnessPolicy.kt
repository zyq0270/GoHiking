package com.gohiking.core.wearable.session

import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin

/**
 * 指标新鲜度（docs/WEARABLE-HEALTH-DEVICE.md §7.2）—— 纯逻辑，可 JVM 单测。
 *
 * 判定**一律用 `receivedAtMs`**（手机侧接收时间），不受设备时钟偏差影响。
 */
object FreshnessPolicy {

    /**
     * 样本此刻是否还可信（**单一窗口**口径；流式设备用这个）。
     *
     * - 样本为 null ⇒ 不可信；
     * - `value == null`（设备未上报）⇒ 不可信；
     * - 超过 [maxAgeMs] ⇒ 过期 ⇒ UI 显示「—」，**绝不显示冻结的数字**（PRD「绝不编造」）。
     *
     * 过期窗口按能力区分（§7.2）：心率 5–10 s；电量等快照另设策略。
     */
    fun isFresh(sample: HealthSample?, nowMs: Long, maxAgeMs: Long): Boolean =
        sample != null && sample.value != null && nowMs - sample.receivedAtMs <= maxAgeMs

    /**
     * 样本此刻是否还可信（**按来源类型区分窗口**）。
     *
     * ## ⚠ 为什么必须区分「实时推流」与「按需查询」（2026-11-19 真机实测）
     *
     * 两类设备的健康数据**来路完全不同**：
     *
     * | 来源类型 | 设备 | 数据形态 | 过期窗口 |
     * |---|---|---|---|
     * | [SampleOrigin.DEVICE_STREAM] | 戒指 / 心率带 | 设备**主动推**实时帧 ⇒ 值随时间更新 | **短**（30 s）|
     * | [SampleOrigin.DEVICE_SNAPSHOT] | 华为手表（经典蓝牙 RFCOMM） | **没有实时流** ⇒ 只能拉历史分钟值 | **长**（10 min）|
     *
     * ⚠ [SampleOrigin.DEVICE_STREAM] 用**短**窗口 ⇒ 断链后旧值必须立刻消失
     *   （PRD F-WEAR-11「不显示冻结值」）；
     * ⚠ [SampleOrigin.DEVICE_SNAPSHOT] 用**长**窗口 ⇒ 拉一次就能看一阵子
     *   （拿到的是**历史分钟值**，不是实时帧）。
     *
     * ⚠ **若把两者一视同仁（都用 30 s）**：华为的分钟块在收到 **30 秒后**就被判过期置空
     * ⇒ **界面永远显示「无数据」**，而日志里明明刚拉到 16 条样本（2026-11-19 实测踩过）。
     * ⚠ **若把两者一视同仁（都用长窗口）**：戒指断链后旧心率会**冻结**在界面上 ⇒ 违反 PRD 红线。
     *
     * ⇒ **窗口按 [SampleOrigin] 选**。
     * ⚠ **「不冻结」在快照类设备上的正确实现不是「置空」，而是「标注测量时刻」** ——
     * 界面上要能看出「这个 73 是 11:02 测的，不是此刻测的」（见 `HealthSnapshot` 的
     * `heartRateAtMs` / `spo2AtMs` ⇒ 界面显示「测于 11:02」）。
     *
     * @param sample 样本；null ⇒ 不可信。
     * @param nowMs 手机侧当前时刻。
     * @param streamMaxAgeMs 实时推流样本的过期窗口。
     * @param snapshotMaxAgeMs 按需查询样本的过期窗口。
     */
    fun isFresh(
        sample: HealthSample?,
        nowMs: Long,
        streamMaxAgeMs: Long,
        snapshotMaxAgeMs: Long,
    ): Boolean {
        if (sample == null || sample.value == null) return false
        val window = when (sample.origin) {
            SampleOrigin.DEVICE_STREAM -> streamMaxAgeMs
            SampleOrigin.DEVICE_SNAPSHOT -> snapshotMaxAgeMs
        }
        return nowMs - sample.receivedAtMs <= window
    }
}
