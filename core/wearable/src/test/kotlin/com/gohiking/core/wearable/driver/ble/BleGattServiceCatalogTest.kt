package com.gohiking.core.wearable.driver.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BleGattServiceCatalog] —— 通用 BLE 层的**服务目录解析**。
 *
 * 锁住的是「目录怎么被解析出来、特征值怎么被定位」这两件事：
 * ① UUID **规范化**（大小写 / 16 位短格式 / 32 位格式都要归一到 128 位）；
 * ② 属性标志位 → 可读 / 可写 / 可通知的判定；
 * ③ 空目录、重复特征、找不到特征这些边界。
 *
 * ⚠ 纯逻辑 ⇒ **不碰 Android**（可 JVM 单测）。
 */
class BleGattServiceCatalogTest {

    @Test
    fun `目录解析保留全部服务与特征的 UUID`() {
        val catalog = BleGattServiceCatalog.parse(
            listOf(
                BleGattService(
                    uuid = "0000180D-0000-1000-8000-00805F9B34FB",
                    characteristics = listOf(
                        BleGattCharacteristic(
                            uuid = "00002A37-0000-1000-8000-00805F9B34FB",
                            properties = BleGattProperties.NOTIFY,
                        ),
                    ),
                ),
                BleGattService(
                    uuid = "0000180F-0000-1000-8000-00805F9B34FB",
                    characteristics = listOf(
                        BleGattCharacteristic(
                            uuid = "00002A19-0000-1000-8000-00805F9B34FB",
                            properties = BleGattProperties.READ or BleGattProperties.NOTIFY,
                        ),
                    ),
                ),
            ),
        )

        assertEquals(2, catalog.services.size)
        assertEquals(2, catalog.characteristics.size)
        assertEquals(
            "0000180d-0000-1000-8000-00805f9b34fb",
            catalog.services.first().normalizedUuid,
        )
        assertEquals(
            "00002a37-0000-1000-8000-00805f9b34fb",
            catalog.characteristics.first().normalizedUuid,
        )
    }

    @Test
    fun `属性标志位判定可读可写可通知`() {
        val readWrite = BleGattCharacteristic(
            uuid = "u1",
            properties = BleGattProperties.READ or BleGattProperties.WRITE,
        )
        val writeNoResponse = BleGattCharacteristic(
            uuid = "u2",
            properties = BleGattProperties.WRITE_NO_RESPONSE,
        )
        val notifyOnly = BleGattCharacteristic(
            uuid = "u3",
            properties = BleGattProperties.NOTIFY,
        )
        val indicateOnly = BleGattCharacteristic(
            uuid = "u4",
            properties = BleGattProperties.INDICATE,
        )
        val none = BleGattCharacteristic(uuid = "u5", properties = 0)

        assertTrue(readWrite.readable)
        assertTrue(readWrite.writable)
        assertFalse(readWrite.notifiable)

        assertTrue(writeNoResponse.writable)
        assertFalse(writeNoResponse.readable)

        assertTrue(notifyOnly.notifiable)
        assertFalse(notifyOnly.writable)

        assertTrue(indicateOnly.notifiable)

        assertFalse(none.readable)
        assertFalse(none.writable)
        assertFalse(none.notifiable)
    }

    @Test
    fun `空目录既为空也查不到任何特征`() {
        val catalog = BleGattServiceCatalog.parse(emptyList())

        assertTrue(catalog.isEmpty)
        assertEquals(0, catalog.services.size)
        assertNull(catalog.find(BleCharacteristicSpec(uuid = "180d")))
        assertNull(catalog.service("180d"))
    }

    @Test
    fun `重复特征取第一个匹配者`() {
        val catalog = BleGattServiceCatalog.parse(
            listOf(
                BleGattService(
                    uuid = "0000180d-0000-1000-8000-00805f9b34fb",
                    characteristics = listOf(
                        BleGattCharacteristic(
                            uuid = "00002a37-0000-1000-8000-00805f9b34fb",
                            properties = BleGattProperties.NOTIFY,
                        ),
                        BleGattCharacteristic(
                            uuid = "00002a37-0000-1000-8000-00805f9b34fb",
                            properties = BleGattProperties.NOTIFY,
                        ),
                    ),
                ),
            ),
        )

        val found = checkNotNull(catalog.find(BleCharacteristicSpec(uuid = "2a37", notifiable = true)))

        assertEquals(2, catalog.characteristics.count { it.normalizedUuid == found.normalizedUuid })
        // 「首个匹配」语义：选到的就是列表里的第一个
        assertEquals(catalog.characteristics.first(), found)
    }

    @Test
    fun `短格式 UUID 与 128 位 UUID 视为同一个服务`() {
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

        assertNotNull(catalog.service("180d"))
        assertNotNull(catalog.service("0000180d"))
        assertNotNull(catalog.service("180D"))
        assertNotNull(catalog.find(BleCharacteristicSpec(uuid = "2A37")))
    }

    @Test
    fun `按能力位过滤掉不满足的特征`() {
        val catalog = BleGattServiceCatalog.parse(
            listOf(
                BleGattService(
                    uuid = "0000180d-0000-1000-8000-00805f9b34fb",
                    characteristics = listOf(
                        BleGattCharacteristic(
                            uuid = "00002a37-0000-1000-8000-00805f9b34fb",
                            properties = BleGattProperties.READ,
                        ),
                    ),
                ),
            ),
        )

        // 特征存在，但**不可通知** ⇒ 按 notify 定位必须落空
        assertNull(catalog.find(BleCharacteristicSpec(uuid = "2a37", notifiable = true)))
        // 只按 UUID 定位（不声明能力位）⇒ 找得到
        assertNotNull(catalog.find(BleCharacteristicSpec(uuid = "2a37")))
    }

    @Test
    fun `解析保持设备给出的顺序（首个匹配规则依赖它）`() {
        val catalog = BleGattServiceCatalog.parse(
            listOf(
                BleGattService(
                    uuid = "service-a",
                    characteristics = listOf(
                        BleGattCharacteristic(uuid = "char-1", properties = 0),
                    ),
                ),
                BleGattService(
                    uuid = "service-b",
                    characteristics = listOf(
                        BleGattCharacteristic(uuid = "char-2", properties = 0),
                    ),
                ),
            ),
        )

        assertEquals(listOf("service-a", "service-b"), catalog.services.map { it.uuid })
        assertEquals(listOf("char-1", "char-2"), catalog.characteristics.map { it.uuid })
    }
}
