package com.gohiking.core.wearable.driver.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BleCharacteristicSpec] —— **特征定位**的匹配规则。
 *
 * 锁住三件事：
 * ① **UUID 相等性** —— 大小写、16 位短格式、32 位格式都要归一到 128 位；
 * ② **null 特征** —— 找不到就是 null（不是异常）；
 * ③ **多个可写特征时的选择规则** —— 取**第一个满足能力位**的，
 *    与 Android `getService(uuid).getCharacteristic(uuid)` 的「首个匹配」语义一致
 *    （否则「目录里选到的」与「真机上读到的」可能不是同一个特征值）。
 */
class BleCharacteristicSpecTest {

    @Test
    fun `UUID 相等性忽略大小写`() {
        val spec = BleCharacteristicSpec(uuid = "00002A37-0000-1000-8000-00805F9B34FB")
        val characteristic = BleGattCharacteristic(
            uuid = "00002a37-0000-1000-8000-00805f9b34fb",
            properties = BleGattProperties.NOTIFY,
        )

        assertTrue(spec.matches(characteristic))
    }

    @Test
    fun `短格式 UUID 与 128 位 UUID 相等`() {
        val shortForm = BleCharacteristicSpec(uuid = "180d")
        val longForm = BleCharacteristicSpec(uuid = "0000180d-0000-1000-8000-00805f9b34fb")
        val mediumForm = BleCharacteristicSpec(uuid = "0000180d")

        assertEquals(longForm.normalizedUuid, shortForm.normalizedUuid)
        assertEquals(longForm.normalizedUuid, mediumForm.normalizedUuid)
    }

    @Test
    fun `UUID 不同则不匹配`() {
        val spec = BleCharacteristicSpec(uuid = "180d")
        val characteristic = BleGattCharacteristic(
            uuid = "0000180f-0000-1000-8000-00805f9b34fb",
            properties = BleGattProperties.READ,
        )

        assertFalse(spec.matches(characteristic))
    }

    @Test
    fun `spec 要求可写而特征不可写则不匹配`() {
        val spec = BleCharacteristicSpec(uuid = "2a37", writable = true)

        val readOnly = BleGattCharacteristic(uuid = "2a37", properties = BleGattProperties.READ)
        val writable = BleGattCharacteristic(
            uuid = "2a37",
            properties = BleGattProperties.WRITE,
        )

        assertFalse(spec.matches(readOnly))
        assertTrue(spec.matches(writable))
    }

    @Test
    fun `spec 要求可通知而特征不可通知则不匹配`() {
        val spec = BleCharacteristicSpec(uuid = "2a37", notifiable = true)

        val readOnly = BleGattCharacteristic(uuid = "2a37", properties = BleGattProperties.READ)
        val notifiable = BleGattCharacteristic(
            uuid = "2a37",
            properties = BleGattProperties.NOTIFY,
        )

        assertFalse(spec.matches(readOnly))
        assertTrue(spec.matches(notifiable))
    }

    @Test
    fun `目录里找不到特征时返回 null 而不是抛异常`() {
        val catalog = BleGattServiceCatalog.parse(
            listOf(
                BleGattService(
                    uuid = "0000180d-0000-1000-8000-00805f9b34fb",
                    characteristics = listOf(
                        BleGattCharacteristic(
                            uuid = "00002a37-0000-1000-8000-00805f9b34fb",
                            properties = BleGattProperties.NOTIFY,
                        ),
                    ),
                ),
            ),
        )

        assertNull(catalog.find(BleCharacteristicSpec(uuid = "2a19")))
        assertNull(catalog.find(BleCharacteristicSpec(uuid = "180f")))
    }

    @Test
    fun `多个可写特征时取第一个满足能力位的`() {
        val catalog = BleGattServiceCatalog.parse(
            listOf(
                BleGattService(
                    uuid = "service-a",
                    characteristics = listOf(
                        // 同 UUID 但**不可写** ⇒ 不该被选中
                        BleGattCharacteristic(uuid = "char-x", properties = BleGattProperties.READ),
                    ),
                ),
                BleGattService(
                    uuid = "service-b",
                    characteristics = listOf(
                        BleGattCharacteristic(
                            uuid = "char-x",
                            properties = BleGattProperties.WRITE,
                        ),
                        BleGattCharacteristic(
                            uuid = "char-x",
                            properties = BleGattProperties.WRITE,
                        ),
                    ),
                ),
            ),
        )

        val found = checkNotNull(catalog.find(BleCharacteristicSpec(uuid = "char-x", writable = true)))

        assertTrue(found.writable)
        // 命中的是**第一个可写**的那个（service-b 的第一个），不是 service-a 的只读那个
        assertEquals(catalog.services[1].characteristics.first(), found)
    }

    @Test
    fun `多个同 UUID 特征且都满足时取列表首个`() {
        val catalog = BleGattServiceCatalog.parse(
            listOf(
                BleGattService(
                    uuid = "service-a",
                    characteristics = listOf(
                        BleGattCharacteristic(uuid = "char-x", properties = BleGattProperties.READ),
                        BleGattCharacteristic(uuid = "char-x", properties = BleGattProperties.READ),
                    ),
                ),
            ),
        )

        val found = checkNotNull(catalog.find(BleCharacteristicSpec(uuid = "char-x")))

        assertEquals(catalog.characteristics.first(), found)
    }
}
