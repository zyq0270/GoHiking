package com.gohiking.core.wearable.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 采样落库策略（docs/WEARABLE-HEALTH-DEVICE.md §8.3）。
 *
 * 覆盖的核心断言：**降采样到每 10 秒一条**（设备 1 Hz ⇒ 2 小时行程 7000+ 行），
 * 且**没上报的值不进库**。
 */
class HealthSamplingPolicyTest {

    @Test
    fun `没有落过库时可以落库`() {
        assertTrue(HealthSamplingPolicy.shouldPersist(lastPersistedAtMs = null, nowMs = 1_000L))
    }

    @Test
    fun `距上次落库不足十秒时不落库`() {
        assertFalse(HealthSamplingPolicy.shouldPersist(lastPersistedAtMs = 1_000L, nowMs = 10_999L))
    }

    @Test
    fun `距上次落库满十秒时落库`() {
        assertTrue(HealthSamplingPolicy.shouldPersist(lastPersistedAtMs = 1_000L, nowMs = 11_000L))
    }

    @Test
    fun `自定义间隔生效`() {
        assertFalse(HealthSamplingPolicy.shouldPersist(lastPersistedAtMs = 1_000L, nowMs = 2_000L, intervalMs = 5_000L))
    }

    @Test
    fun `默认落库间隔是十秒`() {
        assertTrue(HealthSamplingPolicy.DEFAULT_INTERVAL_MS == 10_000L)
    }

    @Test
    fun `空值不可落库`() {
        assertFalse(HealthSamplingPolicy.isPersistable(value = null))
    }

    @Test
    fun `非有限值不可落库`() {
        assertFalse(HealthSamplingPolicy.isPersistable(value = Double.NaN))
    }

    @Test
    fun `正常值可落库`() {
        assertTrue(HealthSamplingPolicy.isPersistable(value = 72.0))
    }
}
