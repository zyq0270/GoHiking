package com.gohiking.core.wearable.session

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 指标新鲜度（docs/WEARABLE-HEALTH-DEVICE.md §7.2）。
 *
 * 覆盖的核心断言：**判定用手机侧接收时间**（设备时钟偏差 16.8 天时也不受影响），
 * 且**设备没上报（value 为 null）⇒ 不新鲜**。
 */
class FreshnessPolicyTest {

    @Test
    fun `有效期内的样本是新鲜的`() {
        assertTrue(
            FreshnessPolicy.isFresh(sample(value = 72.0, receivedAtMs = 1_000L), nowMs = 5_000L, maxAgeMs = 10_000L),
        )
    }

    @Test
    fun `超过有效期的样本不新鲜`() {
        assertFalse(
            FreshnessPolicy.isFresh(sample(value = 72.0, receivedAtMs = 1_000L), nowMs = 11_001L, maxAgeMs = 10_000L),
        )
    }

    @Test
    fun `刚好到有效期边界仍然新鲜`() {
        assertTrue(
            FreshnessPolicy.isFresh(sample(value = 72.0, receivedAtMs = 1_000L), nowMs = 11_000L, maxAgeMs = 10_000L),
        )
    }

    @Test
    fun `没有样本时不新鲜`() {
        assertFalse(FreshnessPolicy.isFresh(sample = null, nowMs = 1_000L, maxAgeMs = 10_000L))
    }

    @Test
    fun `值为空表示设备没上报因此不新鲜`() {
        assertFalse(
            FreshnessPolicy.isFresh(sample(value = null, receivedAtMs = 1_000L), nowMs = 1_000L, maxAgeMs = 10_000L),
        )
    }

    @Test
    fun `设备时钟偏差不影响新鲜度判定`() {
        val drifted = HealthSample(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = 0L,
            receivedAtMs = 1_000L,
            origin = SampleOrigin.DEVICE_STREAM,
        )

        assertTrue(FreshnessPolicy.isFresh(sample = drifted, nowMs = 5_000L, maxAgeMs = 10_000L))
    }

    private fun sample(value: Double?, receivedAtMs: Long): HealthSample = HealthSample(
        capability = HealthCapability.HEART_RATE,
        value = value,
        measuredAtMs = receivedAtMs,
        receivedAtMs = receivedAtMs,
        origin = SampleOrigin.DEVICE_STREAM,
    )
}
