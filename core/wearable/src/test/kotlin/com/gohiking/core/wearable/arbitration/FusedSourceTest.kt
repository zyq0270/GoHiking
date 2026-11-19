package com.gohiking.core.wearable.arbitration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **融合（汇总）源**的身份（2026-11-19 所有者裁定：「这个汇总值也算是来源的一种」）。
 *
 * ⚠ 这里的断言全是**协议级**的：`SourceKind` 的枚举名与四段 wire 串一旦落库就**不能改**
 *   （改了 ⇒ 老数据的来源解析不出来 ⇒ 来源退化成「查不到」）。
 */
class FusedSourceTest {

    @Test
    fun `融合源的身份四段固定`() {
        assertEquals(SourceKind.FUSED, FusedSource.ID.kind)
        assertEquals("fused", FusedSource.ID.vendorId)
        assertNull("融合源不是任何一台设备 ⇒ 没有设备号", FusedSource.ID.deviceId)
        assertEquals("median", FusedSource.ID.channel)
    }

    @Test
    fun `融合源的 wire 串是 FUSED 开头`() {
        assertEquals("FUSED|fused||median", FusedSource.ID.wire)
        assertEquals("FUSED|fused||median", FusedSource.REF.id.wire)
    }

    @Test
    fun `融合源不是任何一台设备`() {
        assertNull("没有设备号", FusedSource.REF.deviceId)
        assertNull("没有设备自述名", FusedSource.REF.deviceName)
    }

    @Test
    fun `融合源的显示名留空 本地化交给 UI 层`() {
        // ⚠ wearable 层是纯领域层（没有 R.string）⇒ 这里只产出身份
        assertTrue("wearable 层不产出本地化文案", FusedSource.REF.displayName.isBlank())
    }

    @Test
    fun `融合源与任何贡献源的 wire 串都不相同`() {
        val phone = phoneSource(channel = "barometer")
        val watch = wearableSource(vendorId = "huawei-watch", deviceId = "watch-1", channel = "heart-rate")

        assertNotEquals(phone.id, FusedSource.ID)
        assertNotEquals(watch.id, FusedSource.ID)
        assertNotEquals(phone.id.wire, FusedSource.ID.wire)
        assertNotEquals(watch.id.wire, FusedSource.ID.wire)
    }

    @Test
    fun `fromWire 能解析融合源的 wire 串`() {
        val parsed = DataSourceId.fromWire("FUSED|fused||median")

        assertEquals(FusedSource.ID, parsed)
        assertEquals(SourceKind.FUSED, parsed?.kind)
        assertTrue("UI 层靠这个判据认出汇总值", parsed?.isFused == true)
        assertNull("解析回来仍没有设备号", parsed?.deviceId)
    }

    @Test
    fun `老 wire 串仍然照常解析 新增类别不影响它们`() {
        // ⚠ 新增枚举常量**不能**影响老数据的解析（`fromWire` 按 `SourceKind.entries` 反解）
        val phone = DataSourceId.fromWire("PHONE_SENSOR|phone||barometer")
        assertEquals(SourceKind.PHONE_SENSOR, phone?.kind)
        assertEquals("phone", phone?.vendorId)
        assertNull(phone?.deviceId)
        assertEquals("barometer", phone?.channel)

        val watch = DataSourceId.fromWire("WEARABLE|huawei-watch|watch-1|heart-rate")
        assertEquals(SourceKind.WEARABLE, watch?.kind)
        assertEquals("huawei-watch", watch?.vendorId)
        assertEquals("watch-1", watch?.deviceId)
        assertEquals("heart-rate", watch?.channel)
    }

    @Test
    fun `落库两列 融合源没有显示名快照`() {
        val sample = FusedSource.REF.toSampleSource()

        assertEquals("FUSED|fused||median", sample.sourceId)
        assertNull("空串归一成 null 绝不写空串", sample.sourceName)
    }

    @Test
    fun `不认识的老类别仍然降级为 null 不崩`() {
        assertNull(DataSourceId.fromWire("SUMMARY|fused||median"))
        assertNull(DataSourceId.fromWire("FUSED|fused"))
        assertNull(DataSourceId.fromWire("FUSED|fused||median|extra"))
    }

    // ---------------------------------------- 新增两种融合方法（2026-11-19 所有者裁定）

    @Test
    fun `取最大值的融合身份是 FUSED|fused||max`() {
        assertEquals(SourceKind.FUSED, FusedSource.MAX_ID.kind)
        assertEquals("fused", FusedSource.MAX_ID.vendorId)
        assertNull("融合源不是任何一台设备 ⇒ 没有设备号", FusedSource.MAX_ID.deviceId)
        assertEquals("max", FusedSource.MAX_ID.channel)
        assertEquals("FUSED|fused||max", FusedSource.MAX_ID.wire)
        assertEquals("FUSED|fused||max", FusedSource.MAX_REF.id.wire)
        assertNull("没有设备号", FusedSource.MAX_REF.deviceId)
        assertNull("没有设备自述名", FusedSource.MAX_REF.deviceName)
        assertTrue("wearable 层不产出本地化文案", FusedSource.MAX_REF.displayName.isBlank())
    }

    @Test
    fun `取最小值的融合身份是 FUSED|fused||min`() {
        assertEquals(SourceKind.FUSED, FusedSource.MIN_ID.kind)
        assertEquals("fused", FusedSource.MIN_ID.vendorId)
        assertNull("融合源不是任何一台设备 ⇒ 没有设备号", FusedSource.MIN_ID.deviceId)
        assertEquals("min", FusedSource.MIN_ID.channel)
        assertEquals("FUSED|fused||min", FusedSource.MIN_ID.wire)
        assertEquals("FUSED|fused||min", FusedSource.MIN_REF.id.wire)
        assertNull("没有设备号", FusedSource.MIN_REF.deviceId)
        assertNull("没有设备自述名", FusedSource.MIN_REF.deviceName)
        assertTrue("wearable 层不产出本地化文案", FusedSource.MIN_REF.displayName.isBlank())
    }

    @Test
    fun `中位数的融合身份一个字都不许改`() {
        // ⚠⚠ 老数据的来源列就是 `FUSED|fused||median` ⇒ 改了就是**老数据解析不出来**
        assertEquals("FUSED|fused||median", FusedSource.ID.wire)
        assertEquals("FUSED|fused||median", FusedSource.REF.id.wire)
        assertEquals("median", FusedSource.ID.channel)
    }

    @Test
    fun `三个融合身份互不相同 且都能 fromWire 解析回来`() {
        listOf(
            "FUSED|fused||median" to FusedSource.ID,
            "FUSED|fused||max" to FusedSource.MAX_ID,
            "FUSED|fused||min" to FusedSource.MIN_ID,
        ).forEach { (wire, id) ->
            assertEquals("$wire 解析回来还是它", id, DataSourceId.fromWire(wire))
            assertTrue("$wire 是融合源", DataSourceId.fromWire(wire)?.isFused == true)
        }
        assertNotEquals(FusedSource.ID, FusedSource.MAX_ID)
        assertNotEquals(FusedSource.ID, FusedSource.MIN_ID)
        assertNotEquals(FusedSource.MAX_ID, FusedSource.MIN_ID)
    }

    @Test
    fun `融合方法枚举与融合源身份一一对应`() {
        assertEquals(FusedSource.REF, FusionMethod.MEDIAN.fusedSource)
        assertEquals(FusedSource.MAX_REF, FusionMethod.MAX.fusedSource)
        assertEquals(FusedSource.MIN_REF, FusionMethod.MIN.fusedSource)
        assertEquals("median", FusionMethod.MEDIAN.channel)
        assertEquals("max", FusionMethod.MAX.channel)
        assertEquals("min", FusionMethod.MIN.channel)
    }
}
