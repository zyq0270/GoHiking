package com.gohiking.core.wearable.session

import com.gohiking.core.wearable.domain.HealthSample

/**
 * 采样落库策略（docs/WEARABLE-HEALTH-DEVICE.md §8.3）—— 纯逻辑，可 JVM 单测。
 *
 * 背景：设备心率约 1 Hz；逐点落库会让一次 2 小时行程产生 7000+ 行 ⇒ **降采样到每 10 秒一条**
 * （心率变化以分钟计，10 秒足够画曲线）。
 *
 * ## ⚠⚠ 口径订正（审查修复：STD-3-10）
 *
 * ⚠ 原 KDoc 把 `DEFAULT_INTERVAL_MS` 说成「**10 秒降采样闸门**」⇒ ⇒ 与 DEV §9.3 **D-115** ⑦
 *   「`HealthSampleBuffer` 的职责已改为『**按窗口聚合**』」**未对齐** ⇒ 现在订正：
 * - ⇒ 本常量现在的语义 = **窗口聚合粒度**（= 聚合器的**最小可分辨步长**），
 *   **不是**「每 10 秒才准落一条」的独立降采样闸门；
 * - ⇒ ⚠ **调用方要改**：`:core:data` 的 `RecordingSession` 目前仍按「距上次落库 ≥ 10 s」
 *   这道闸门来写样本 ⇒ ⇒ 那道闸门**与窗口聚合重复**（窗口聚合本身已经按颗粒度产出
 *   一个窗口一个值）⇒ ⇒ **`:core:data` 侧应改为直接吃仲裁出口的窗口行**
 *   （见交付说明里的「需 core/data 配合」清单；本仓 `core/wearable` 侧**不改**调用点）。
 */
object HealthSamplingPolicy {

    /**
     * **窗口聚合粒度（毫秒）** —— 缺省 10 s。
     *
     * ⚠⚠ **不是「降采样闸门」**：它是聚合器**能分辨的最小步长**
     *   （PRD §6.11.3.1 的颗粒度档位是 **1 分钟 / 30 分钟**两档 ⇒ 本常量只用于
     *   **窗口内的取值节奏**，不参与「一个窗口一个值」的切分）。
     */
    const val DEFAULT_INTERVAL_MS = 10_000L

    /**
     * 同一能力相邻两条样本是否已到**窗口聚合粒度**。
     *
     * ⚠ 口径 = **窗口聚合粒度**（STD-3-10 订正）⇒ ⇒ **不是**「每 10 秒才准落一条」的
     *   独立降采样闸门（`:core:data` 侧要改成直接吃仲裁出口的窗口行）。
     *
     * @param lastPersistedAtMs 上一次落库时刻（epoch 毫秒）；null = 还没落过 ⇒ 直接落。
     * @param nowMs 当前时刻（epoch 毫秒）。
     * @param intervalMs 聚合粒度（默认 [DEFAULT_INTERVAL_MS]）。
     */
    fun shouldPersist(
        lastPersistedAtMs: Long?,
        nowMs: Long,
        intervalMs: Long = DEFAULT_INTERVAL_MS,
    ): Boolean = lastPersistedAtMs == null || nowMs - lastPersistedAtMs >= intervalMs

    /**
     * **降采样该用哪个时钟**（epoch 毫秒）。
     *
     * ## ⚠ 批量拉取型样本**必须用测量时刻**（2026-11-19 真机实测踩过）
     *
     * 华为手表的分钟块是「**一次性**拉回来」的：实测 **46 条样本在 2 秒内全部到达**
     * （它们其实是**过去 12 小时**里测的）⇒ 若按**接收时间**判间隔 ⇒ 相邻两条的间隔全是 0
     * ⇒ 除第一条外**全被当成「间隔不足」丢掉**（实测：46 条只落了 **2** 条）⇒
     * **拉回来的历史数据几乎全丢**。
     *
     * ⇒ 用**测量时刻**（设备时钟；关联收尾里已用 `0x0105` 对过）⇒ 间隔是真实的分钟间隔 ⇒ 全保留。
     *
     * ⚠ **实时推流**样本（戒指 / 心率带）**没有设备时钟** ⇒ 退回接收时间（与旧口径一致）。
     */
    fun downsamplingClockOf(sample: HealthSample): Long =
        sample.measuredAtMs ?: sample.receivedAtMs

    /**
     * 降采样判定（**按测量时刻**的时钟；见 [downsamplingClockOf]）。
     *
     * ⚠ **设备时钟回拨** ⇒ 间隔为负 ⇒ 此时**旧基准已无意义**
     * ⇒ **落这条并重置基准**（调用方更新基准即可）
     * ⇒ 而不是把它当成「间隔不足」永远丢弃（那是**静默吞样本**：该能力此后再也不落库）。
     *
     * @param lastPersistedAtMs 上一次落库时刻（**同一时钟**）；null = 还没落过 ⇒ 直接落。
     * @param measuredAtMs 本条的测量时刻（同一时钟）。
     * @param intervalMs 落库间隔（默认 [DEFAULT_INTERVAL_MS]）。
     */
    fun shouldPersistByMeasured(
        lastPersistedAtMs: Long?,
        measuredAtMs: Long,
        intervalMs: Long = DEFAULT_INTERVAL_MS,
    ): Boolean {
        if (lastPersistedAtMs == null) return true
        val delta = measuredAtMs - lastPersistedAtMs
        // ⚠ 负间隔 = 设备时钟回拨 ⇒ 旧基准作废 ⇒ 落这条（调用方会重置基准）
        return delta < 0 || delta >= intervalMs
    }

    /**
     * 值是否可落库：null（设备未上报）或非有限（NaN / ±Inf）**不进库**。
     *
     * 领域侧 `HealthSample.value` 可空，库里 `health_sample.value` 非空（§8.1）⇒ 这道闸在这里。
     */
    fun isPersistable(value: Double?): Boolean = value != null && value.isFinite()
}
