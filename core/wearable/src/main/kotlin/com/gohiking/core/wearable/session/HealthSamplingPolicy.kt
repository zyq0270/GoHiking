package com.gohiking.core.wearable.session

/**
 * 采样落库策略（docs/WEARABLE-HEALTH-DEVICE.md §8.3）—— 纯逻辑，可 JVM 单测。
 *
 * 背景：设备心率约 1 Hz；逐点落库会让一次 2 小时行程产生 7000+ 行 ⇒ **降采样到每 10 秒一条**
 * （心率变化以分钟计，10 秒足够画曲线）。
 */
object HealthSamplingPolicy {

    /** 默认落库间隔（毫秒）。 */
    const val DEFAULT_INTERVAL_MS = 10_000L

    /**
     * 同一能力相邻两条样本是否已到落库间隔。
     *
     * @param lastPersistedAtMs 上一次落库时刻（epoch 毫秒）；null = 还没落过 ⇒ 直接落。
     * @param nowMs 当前时刻（epoch 毫秒）。
     * @param intervalMs 落库间隔（默认 [DEFAULT_INTERVAL_MS]）。
     */
    fun shouldPersist(
        lastPersistedAtMs: Long?,
        nowMs: Long,
        intervalMs: Long = DEFAULT_INTERVAL_MS,
    ): Boolean = lastPersistedAtMs == null || nowMs - lastPersistedAtMs >= intervalMs

    /**
     * 值是否可落库：null（设备未上报）或非有限（NaN / ±Inf）**不进库**。
     *
     * 领域侧 `HealthSample.value` 可空，库里 `health_sample.value` 非空（§8.1）⇒ 这道闸在这里。
     */
    fun isPersistable(value: Double?): Boolean = value != null && value.isFinite()
}
