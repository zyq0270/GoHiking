package com.gohiking.core.wearable.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 样本的**数据来源**字段（PRD F-WEAR-25）。
 *
 * 契约：
 * - [sourceId] **非空**，默认 `"unknown"`（没有来源时的哨兵）；
 * - [sourceName] **可空**，默认 null（没有来源就没有名字，绝不编一个）。
 */
class HealthSampleSourceTest {

    private fun sample() = HealthSample(
        capability = HealthCapability.HEART_RATE,
        value = 72.0,
        measuredAtMs = 1_758_240_723_000L,
        receivedAtMs = 1_758_240_723_010L,
        origin = SampleOrigin.DEVICE_STREAM,
    )

    @Test
    fun `默认来源标识是unknown`() {
        assertEquals("unknown", sample().sourceId)
    }

    @Test
    fun `默认来源显示名为null`() {
        assertNull(sample().sourceName)
    }

    @Test
    fun `来源标识常量与默认值一致`() {
        assertEquals(UNKNOWN_SOURCE_ID, sample().sourceId)
        assertEquals("unknown", UNKNOWN_SOURCE_ID)
    }

    @Test
    fun `带来源的样本保留来源`() {
        val withSource = sample().copy(
            sourceId = "WEARABLE|jring|ring-1|heart-rate",
            sourceName = "指环 3 Pro",
        )
        assertEquals("WEARABLE|jring|ring-1|heart-rate", withSource.sourceId)
        assertEquals("指环 3 Pro", withSource.sourceName)
    }

    @Test
    fun `来源不参与相等性以外的语义`() {
        // 同一条样本换个来源 ⇒ 不是同一条（汇总要按来源分组，PRD F-WEAR-25）
        assertEquals(sample().copy(), sample())
        assertEquals(false, sample() == sample().copy(sourceId = "PHONE_SENSOR|phone||heart-rate"))
    }
}
