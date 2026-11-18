package com.gohiking.core.wearable.driver.bt

import com.gohiking.core.wearable.domain.BondedDeviceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [BondedDeviceMapper] —— 「系统设备类型 → [BondedDeviceKind]」与「设备 → 元数据」的**纯映射**。
 *
 * ⚠ `BluetoothDevice` 在 JVM 上**不可构造** ⇒ 映射逻辑必须只吃原始值，
 * 才能在 PC 上把**每一种系统类型**都验一遍（**不碰 Android**）。
 */
class BondedDeviceListerTest {

    @Test
    fun `TYPE_LE 映射为仅低功耗蓝牙`() {
        assertEquals(
            BondedDeviceKind.LE_ONLY,
            BondedDeviceMapper.kindOf(BondedDeviceMapper.TYPE_LE),
        )
    }

    @Test
    fun `TYPE_CLASSIC 映射为仅经典蓝牙`() {
        assertEquals(
            BondedDeviceKind.CLASSIC_ONLY,
            BondedDeviceMapper.kindOf(BondedDeviceMapper.TYPE_CLASSIC),
        )
    }

    @Test
    fun `TYPE_DUAL 映射为双模`() {
        assertEquals(
            BondedDeviceKind.DUAL,
            BondedDeviceMapper.kindOf(BondedDeviceMapper.TYPE_DUAL),
        )
    }

    @Test
    fun `TYPE_UNKNOWN 映射为未知`() {
        assertEquals(
            BondedDeviceKind.UNKNOWN,
            BondedDeviceMapper.kindOf(BondedDeviceMapper.TYPE_UNKNOWN),
        )
    }

    @Test
    fun `没见过的类型值一律落未知而不是猜成低功耗蓝牙`() {
        // ⚠ 猜错的后果是「这台设备根本不会被试」⇒ 宁可标 UNKNOWN（两组传输层都保留）
        assertEquals(BondedDeviceKind.UNKNOWN, BondedDeviceMapper.kindOf(99))
        assertEquals(BondedDeviceKind.UNKNOWN, BondedDeviceMapper.kindOf(-1))
    }

    @Test
    fun `类型常量的取值与系统一致`() {
        // ⚠ 与 `BluetoothDevice.TYPE_*` 同值（编译期常量 ⇒ 可以在 JVM 上断言）
        assertEquals(0, BondedDeviceMapper.TYPE_UNKNOWN)
        assertEquals(1, BondedDeviceMapper.TYPE_CLASSIC)
        assertEquals(2, BondedDeviceMapper.TYPE_LE)
        assertEquals(3, BondedDeviceMapper.TYPE_DUAL)
    }

    @Test
    fun `设备映射成元数据`() {
        val meta = BondedDeviceMapper.toMeta(
            address = "24:81:C7:5E:80:2D",
            name = "HUAWEI WATCH GT 3 Pro-02D",
            deviceType = BondedDeviceMapper.TYPE_DUAL,
        )

        assertEquals("24:81:C7:5E:80:2D", meta.address)
        assertEquals("HUAWEI WATCH GT 3 Pro-02D", meta.name)
        assertEquals(BondedDeviceKind.DUAL, meta.kind)
    }

    @Test
    fun `空白设备名归一成 null`() {
        val meta = BondedDeviceMapper.toMeta(
            address = "AA:BB:CC:DD:EE:01",
            name = "   ",
            deviceType = BondedDeviceMapper.TYPE_LE,
        )

        assertNull(meta.name)
    }

    @Test
    fun `纯经典蓝牙设备也要保留在清单里`() {
        // ⚠ 不过滤非 LE 设备：将来 RFCOMM 驱动需要它们
        val meta = BondedDeviceMapper.toMeta(
            address = "AA:BB:CC:DD:EE:02",
            name = "Headset",
            deviceType = BondedDeviceMapper.TYPE_CLASSIC,
        )

        assertEquals(BondedDeviceKind.CLASSIC_ONLY, meta.kind)
    }
}
