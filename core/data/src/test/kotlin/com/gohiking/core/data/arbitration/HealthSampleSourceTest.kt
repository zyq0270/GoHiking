package com.gohiking.core.data.arbitration

import com.gohiking.core.wearable.arbitration.SampleSource
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * **数据层入口「统一补来源」**的单测（PRD `F-WEAR-34` / `F-WEAR-25`）。
 *
 * ## ⚠ 这条为什么要有单测（2026-11-19 真机实测：派生量的来源行整行消失）
 *
 * - 驱动层**故意不写来源**（华为：`HuaweiSession.sample()` 的 KDoc「来源留空 / 未标注」）
 *   ⇒ 进来的每条样本都是 `sourceId = "unknown"` / `sourceName = null`；
 * - ⚠⚠ 以前**只有落库那条路**补 ⇒ **内存缓冲 / 样本流**拿到的仍是「无来源」的样本
 *   ⇒ 健康页取「该天最后一条样本」的来源时取到**实时缓冲行** ⇒ 来源为空
 *   ⇒ ⇒ **步数 / 活动距离 / 活动卡路里**的来源行整行消失。
 *
 * ⇒ ⇒ 在**入口**补一次（[resolveSampleSource] + [withSource]）⇒ 同一批行处处带来源。
 *
 * ## ⚠ 口径三条（顺序固定）
 *
 * 1. 样本自带来源 ⇒ **原样保留**；
 * 2. 没有来源 ⇒ 回退到**设备登记**（按能力取通道）；
 * 3. 连设备都没有 ⇒ `unknown` ⇒ **绝不编一个假来源**。
 */
class HealthSampleSourceTest {

    private fun sample(
        capability: HealthCapability = HealthCapability.STEPS,
        value: Double = 25.0,
        sourceId: String = UNKNOWN_SOURCE_ID,
        sourceName: String? = null,
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = 1_795_057_200_000L,
        receivedAtMs = 1_795_057_200_000L,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = sourceId,
        sourceName = sourceName,
    )

    /** 真机库里的设备登记（`HUAWEI WATCH GT 3 Pro-02D`）。 */
    private val vendorId = "huawei-watch"
    private val deviceId = "c71dcbfe-e54c-33c6-81ea-e9c97b966fd4"
    private val displayName = "HUAWEI WATCH GT 3 Pro-02D"

    @Test
    fun `驱动交上来的样本没有来源 时按设备登记补上`() {
        // ⚠ 驱动层**故意不写来源** ⇒ 这一条就是真机的形态
        val source = resolveSampleSource(
            sample = sample(),
            vendorId = vendorId,
            deviceId = deviceId,
            displayName = displayName,
        )

        assertEquals("HUAWEI WATCH GT 3 Pro-02D", source.sourceName)
        assertEquals(
            "WEARABLE|huawei-watch|c71dcbfe-e54c-33c6-81ea-e9c97b966fd4|steps",
            source.sourceId,
        )
    }

    @Test
    fun `通道按能力取 心率与步数是两个源`() {
        // ⚠ `KIND|vendorId|deviceId|channel` ⇒ 同一台设备的**心率与步数不能并成同一个源**
        //   （并了 ⇒ 落库后按来源分组统计会乱）
        val steps = resolveSampleSource(sample(HealthCapability.STEPS), vendorId, deviceId, displayName)
        val heartRate = resolveSampleSource(sample(HealthCapability.HEART_RATE), vendorId, deviceId, displayName)
        val spo2 = resolveSampleSource(sample(HealthCapability.SPO2), vendorId, deviceId, displayName)

        assertEquals("WEARABLE|huawei-watch|$deviceId|steps", steps.sourceId)
        assertEquals("WEARABLE|huawei-watch|$deviceId|heart-rate", heartRate.sourceId)
        assertEquals("WEARABLE|huawei-watch|$deviceId|spo2", spo2.sourceId)
    }

    @Test
    fun `样本自带来源时原样保留 不覆盖`() {
        // ⚠ 手机传感器链 / 别的驱动写了来源 ⇒ **原样保留**
        //   （⇒ 与落库 / 分组统计里的来源**逐字相同**）
        val source = resolveSampleSource(
            sample = sample(
                sourceId = "PHONE_SENSOR|phone||step-counter",
                sourceName = "本机计步器",
            ),
            vendorId = vendorId,
            deviceId = deviceId,
            displayName = displayName,
        )

        assertEquals("PHONE_SENSOR|phone||step-counter", source.sourceId)
        assertEquals("本机计步器", source.sourceName)
    }

    @Test
    fun `没有绑定设备时绝不编来源`() {
        val source = resolveSampleSource(
            sample = sample(),
            vendorId = null,
            deviceId = null,
            displayName = null,
        )

        assertEquals(UNKNOWN_SOURCE_ID, source.sourceId)
        assertNull("没有设备就没有来源名（绝不编一个设备名）", source.sourceName)
    }

    @Test
    fun `补出来的来源回填进样本`() {
        val sourced = sample().withSource(
            SampleSource(
                sourceId = "WEARABLE|huawei-watch|$deviceId|steps",
                sourceName = displayName,
            ),
        )

        assertEquals("WEARABLE|huawei-watch|$deviceId|steps", sourced.sourceId)
        assertEquals("HUAWEI WATCH GT 3 Pro-02D", sourced.sourceName)
        // ⚠ 其它字段**一个字都不许动**（值 / 时刻 / 窗口五列）
        assertEquals(25.0, requireNotNull(sourced.value), 0.0)
        assertEquals(1_795_057_200_000L, sourced.measuredAtMs)
    }

    @Test
    fun `回填是幂等的 已经带来源的样本不被复制`() {
        val already = sample(
            sourceId = "WEARABLE|huawei-watch|$deviceId|steps",
            sourceName = displayName,
        )

        val sourced = already.withSource(
            SampleSource(
                sourceId = "WEARABLE|huawei-watch|$deviceId|steps",
                sourceName = displayName,
            ),
        )

        assertSame("同一个来源 ⇒ 不复制对象", already, sourced)
    }

    @Test
    fun `回填不会把来源抹掉 认不出来源时保持原样`() {
        // ⚠ 没有绑定设备 ⇒ 补出来的是 `unknown` ⇒ 样本**原样**（还是「无来源」）
        val already = sample()
        val sourced = already.withSource(
            resolveSampleSource(already, vendorId = null, deviceId = null, displayName = null),
        )

        assertSame("没有来源可补 ⇒ 原样返回", already, sourced)
        assertEquals(UNKNOWN_SOURCE_ID, sourced.sourceId)
        assertNull(sourced.sourceName)
    }
}
