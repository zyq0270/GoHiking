package com.gohiking.core.wearable.driver.ble

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [BleApiLevel] —— **API 版本分支决策**（纯函数）。
 *
 * 这三条分支在真机上**只会命中其中一条** ⇒ 靠真机回归根本验不到
 * （真机要么是新系统、要么是旧系统）⇒ 必须在这里**逐条钉死**。
 */
class BleApiLevelTest {

    @Test
    fun `写特征值 API 33 起返回状态码 int 之前返回 boolean`() {
        assertEquals(BleWriteStrategy.LEGACY_BOOLEAN, BleApiLevel.writeStrategy(26))
        assertEquals(BleWriteStrategy.LEGACY_BOOLEAN, BleApiLevel.writeStrategy(31))
        assertEquals(BleWriteStrategy.LEGACY_BOOLEAN, BleApiLevel.writeStrategy(32))
        assertEquals(BleWriteStrategy.MODERN_STATUS_CODE, BleApiLevel.writeStrategy(33))
        assertEquals(BleWriteStrategy.MODERN_STATUS_CODE, BleApiLevel.writeStrategy(35))
    }

    @Test
    fun `读字节来源 API 33 起随回调给出之前只能逐字节取`() {
        assertEquals(BleReadStrategy.LEGACY_BYTE_BY_BYTE, BleApiLevel.readStrategy(26))
        assertEquals(BleReadStrategy.LEGACY_BYTE_BY_BYTE, BleApiLevel.readStrategy(32))
        assertEquals(BleReadStrategy.MODERN_BYTE_ARRAY, BleApiLevel.readStrategy(33))
        assertEquals(BleReadStrategy.MODERN_BYTE_ARRAY, BleApiLevel.readStrategy(36))
    }

    @Test
    fun `写 CCC 描述符 API 33 起用 byte 数组之前只能反射调字符串 setter`() {
        assertEquals(
            BleDescriptorWriteStrategy.LEGACY_REFLECTION_STRING,
            BleApiLevel.descriptorWriteStrategy(26),
        )
        assertEquals(
            BleDescriptorWriteStrategy.LEGACY_REFLECTION_STRING,
            BleApiLevel.descriptorWriteStrategy(32),
        )
        assertEquals(
            BleDescriptorWriteStrategy.MODERN_BYTE_ARRAY,
            BleApiLevel.descriptorWriteStrategy(33),
        )
        assertEquals(
            BleDescriptorWriteStrategy.MODERN_BYTE_ARRAY,
            BleApiLevel.descriptorWriteStrategy(35),
        )
    }

    @Test
    fun `分界点就是 API 33`() {
        assertEquals(33, BleApiLevel.TIRAMISU)

        // 分界点两侧各钉一次（三条策略同一分界，避免以后只改一条）
        assertEquals(BleWriteStrategy.LEGACY_BOOLEAN, BleApiLevel.writeStrategy(32))
        assertEquals(BleWriteStrategy.MODERN_STATUS_CODE, BleApiLevel.writeStrategy(33))
        assertEquals(BleReadStrategy.LEGACY_BYTE_BY_BYTE, BleApiLevel.readStrategy(32))
        assertEquals(BleReadStrategy.MODERN_BYTE_ARRAY, BleApiLevel.readStrategy(33))
        assertEquals(
            BleDescriptorWriteStrategy.LEGACY_REFLECTION_STRING,
            BleApiLevel.descriptorWriteStrategy(32),
        )
        assertEquals(
            BleDescriptorWriteStrategy.MODERN_BYTE_ARRAY,
            BleApiLevel.descriptorWriteStrategy(33),
        )
    }

    @Test
    fun `tiramisu常量与SDK自带的常量一致`() {
        // 防「两个来源各自漂移」：BleApiLevel.TIRAMISU 是策略口径，
        // Build.VERSION_CODES.TIRAMISU 是实现里 lint 版本守卫用的口径，
        // 两者一旦不一致 ⇒ modern 分支被静默跳过（沉默失败）。
        //
        // ⚠ `Build.VERSION_CODES.TIRAMISU` 是 `static final int` ⇒ **编译期被内联**
        // ⇒ 这条 JVM 单测不依赖 `android.os.Build` 在运行时可用（只依赖编译期常量）。
        assertEquals(Build.VERSION_CODES.TIRAMISU, BleApiLevel.TIRAMISU)
    }
}
