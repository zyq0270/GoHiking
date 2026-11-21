package com.gohiking.core.wearable.driver.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * **写类型解析**（[resolveWriteType]）的单元测试（**纯 JVM** —— 不碰 Android）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **只支持无响应写(0x04) 的特征 ⇒ 降级成 `WITHOUT_RESPONSE`** | 写死「有响应写」⇒ **红**（本次修的洞） |
 * | 2 | **只支持有响应写(0x08) 的特征 ⇒ `WITH_RESPONSE`** | 改成无响应写 ⇒ **红** |
 * | 3 | **两种都支持 ⇒ `WITH_RESPONSE`**（默认路径不变 ⇒ 现有驱动零行为变化） | 改成无响应写 ⇒ **红** |
 * | 4 | **两种都不支持 ⇒ `null`**（不可写） | 返回任一写类型 ⇒ **红** |
 * | 5 | **显式要无响应写且特征支持 ⇒ `WITHOUT_RESPONSE`** | 又被降级回有响应写 ⇒ **红** |
 * | 6 | **显式要无响应写但特征只支持有响应写 ⇒ 降级 `WITH_RESPONSE`**（**不许失败**） | 返回 `null` ⇒ **红** |
 * | 7 | **[BleCharacteristicSpec.writeType] 默认值是 `WITH_RESPONSE`**（零破坏） | 默认改成无响应写 ⇒ **红** |
 *
 * ## 为什么这组测试值钱
 *
 * 真机上「只支持无响应写」的特征**很少见** ⇒ 靠真机回归根本碰不到
 * ⇒ 一旦把它写死成「有响应写」，**写入必失败且不报错**（沉默失败）⇒ 只能在这里钉死。
 */
class BleWriteTypeTest {

    @Test
    fun `只支持无响应写的特征 降级为无响应写`() {
        // ⚠⚠ **本次修复的核心断言**：特征只有 WRITE_NO_RESPONSE(0x04)
        // ⇒ 写死「有响应写」的话这次写入**必失败**（LuckRing 翻车点之一）
        assertEquals(
            BleWriteType.WITHOUT_RESPONSE,
            resolveWriteType(BleWriteType.WITH_RESPONSE, BleGattProperties.WRITE_NO_RESPONSE),
        )
    }

    @Test
    fun `只支持有响应写的特征 用有响应写`() {
        // 与改前行为完全一致（原来写死 WRITE_TYPE_DEFAULT）⇒ 现有驱动零行为变化
        assertEquals(
            BleWriteType.WITH_RESPONSE,
            resolveWriteType(BleWriteType.WITH_RESPONSE, BleGattProperties.WRITE),
        )
    }

    @Test
    fun `两种写都支持时 默认走有响应写`() {
        assertEquals(
            BleWriteType.WITH_RESPONSE,
            resolveWriteType(
                BleWriteType.WITH_RESPONSE,
                BleGattProperties.WRITE or BleGattProperties.WRITE_NO_RESPONSE,
            ),
        )
    }

    @Test
    fun `两种写都不支持时 返回null表示不可写`() {
        // 既不可写也不可通知 ⇒ 解析结果必须是 null（调用方据此写失败返回 false）
        assertNull(resolveWriteType(BleWriteType.WITH_RESPONSE, BleGattProperties.READ))
        assertNull(resolveWriteType(BleWriteType.WITHOUT_RESPONSE, 0))
    }

    @Test
    fun `显式要无响应写且特征支持时 用无响应写`() {
        // 只支持无响应写 ⇒ 显式要无响应写 ⇒ 照办
        assertEquals(
            BleWriteType.WITHOUT_RESPONSE,
            resolveWriteType(BleWriteType.WITHOUT_RESPONSE, BleGattProperties.WRITE_NO_RESPONSE),
        )
        // 两种都支持 ⇒ 显式要无响应写 ⇒ **优先**用无响应写（不降级）
        assertEquals(
            BleWriteType.WITHOUT_RESPONSE,
            resolveWriteType(
                BleWriteType.WITHOUT_RESPONSE,
                BleGattProperties.WRITE or BleGattProperties.WRITE_NO_RESPONSE,
            ),
        )
    }

    @Test
    fun `显式要无响应写但特征只支持有响应写时 降级为有响应写`() {
        // ⚠ **不许失败**：降级成有响应写，而不是返回 null
        assertEquals(
            BleWriteType.WITH_RESPONSE,
            resolveWriteType(BleWriteType.WITHOUT_RESPONSE, BleGattProperties.WRITE),
        )
    }

    @Test
    fun `spec 的默认写类型是有响应写`() {
        // ⚠ 默认值必须保持既有行为不变（零破坏）：不传 writeType ⇒ 与改前一致
        val spec = BleCharacteristicSpec(uuid = "2a37", writable = true)

        assertEquals(BleWriteType.WITH_RESPONSE, spec.writeType)
        assertEquals(
            BleWriteType.WITH_RESPONSE,
            resolveWriteType(spec.writeType, BleGattProperties.WRITE),
        )
    }
}
