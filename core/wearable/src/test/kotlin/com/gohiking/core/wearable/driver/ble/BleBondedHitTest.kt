package com.gohiking.core.wearable.driver.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BleBondedHit] —— **已配对设备命中**的纯数据语义（零 Android 依赖）。
 *
 * 顺带钉住「catalog 是不是空」这个判定 —— 它决定该设备**能不能当标准 BLE 服务设备**。
 */
class BleBondedHitTest {

    @Test
    fun `命中携带地址名字与服务目录`() {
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
        val hit = BleBondedHit(
            address = "24:81:C7:5E:80:2D",
            name = "HUAWEI WATCH GT 3 Pro-02D",
            catalog = catalog,
        )

        assertEquals("24:81:C7:5E:80:2D", hit.address)
        assertEquals("HUAWEI WATCH GT 3 Pro-02D", hit.name)
        assertEquals(1, hit.catalog.services.size)
        assertEquals("0000180d-0000-1000-8000-00805f9b34fb", hit.catalog.services.first().normalizedUuid)
    }

    @Test
    fun `目录为空表示没连上或连上但没有任何服务`() {
        val hit = BleBondedHit(
            address = "24:81:C7:5E:80:2D",
            name = null,
            catalog = BleGattServiceCatalog(emptyList()),
        )

        assertTrue(hit.catalog.isEmpty)
        assertEquals(null, hit.name)
    }

    @Test
    fun `地址不同则不相等`() {
        val first = BleBondedHit("AA:BB:CC:DD:EE:01", "HRS", BleGattServiceCatalog(emptyList()))
        val second = BleBondedHit("AA:BB:CC:DD:EE:02", "HRS", BleGattServiceCatalog(emptyList()))

        assertNotEquals(first, second)
    }

    @Test
    fun `服务不同则不相等`() {
        val withHrs = BleBondedHit(
            address = "AA:BB:CC:DD:EE:01",
            name = "HRS",
            catalog = BleGattServiceCatalog.parse(
                listOf(
                    BleGattService(
                        uuid = "0000180d-0000-1000-8000-00805f9b34fb",
                        characteristics = emptyList(),
                    ),
                ),
            ),
        )
        val withoutHrs = BleBondedHit(
            address = "AA:BB:CC:DD:EE:01",
            name = "HRS",
            catalog = BleGattServiceCatalog(emptyList()),
        )

        assertNotEquals(withHrs, withoutHrs)
    }

    @Test
    fun `目录里能查到标准心率服务与心率测量特征值`() {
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

        assertTrue(catalog.service(StandardBleUuids.HEART_RATE_SERVICE) != null)
        assertTrue(
            catalog.find(
                BleCharacteristicSpec(
                    uuid = StandardBleUuids.HEART_RATE_MEASUREMENT,
                    notifiable = true,
                ),
            ) != null,
        )
    }
}
