package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.driver.ble.BleGattCharacteristic
import com.gohiking.core.wearable.driver.ble.BleGattProperties
import com.gohiking.core.wearable.driver.ble.BleGattService
import com.gohiking.core.wearable.driver.ble.BleGattServiceCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **LuckRing 的 GATT 特征运行时发现**（[LuckRingGattDiscovery]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **目录里有 F618 ⇒ 是 LuckRing 设备** | 改成看别的服务 ⇒ **失败** |
 * | 2 | **目录里没有 F618 ⇒ 不是 LuckRing 设备** | 永远返回 true ⇒ **失败** |
 * | 3 | ⚠ **官方判据**：`properties == 16` **精确等于**才当通知特征 | 放宽成「含 NOTIFY 位」⇒ **失败** |
 * | 4 | ⚠ **兜底**：`NOTIFY\|WRITE(24)` 时官方判据不命中 ⇒ **兜底命中** | 删掉兜底 ⇒ **失败** |
 * | 5 | ⚠ **写候选 = 非通知特征，按目录顺序** | 改成「全部特征」或「不排序」⇒ **失败** |
 * | 6 | ⚠ **写候选不含带 NOTIFY 位的特征**（`24` 不进写候选） | 改成含 NOTIFY 位即入列 ⇒ **失败** |
 * | 7 | **通知特征 ⇒ `notifiable` + `requiresCccd`**；**写特征 ⇒ `writable`** | 写反了 ⇒ **失败** |
 * | 8 | **找不到特征 ⇒ 返回 `null` / 空列表**（不抛异常） | 抛异常 ⇒ **失败** |
 */
class LuckRingGattDiscoveryTest {

    // ------------------------------------------------------------------ 夹具（手写目录，不用 mock）

    /** LuckRing 的服务 UUID。 */
    private val serviceUuid: String = LuckRingProtocol.SERVICE_UUID

    /** 通知特征的 UUID。 */
    private val notifyUuid: String = "0000f619-0000-1000-8000-00805f9b34fb"

    /** 写特征的 UUID。 */
    private val writeUuid: String = "0000f61a-0000-1000-8000-00805f9b34fb"

    /** 另一个写特征的 UUID（写候选顺序的第二项）。 */
    private val writeUuid2: String = "0000f61b-0000-1000-8000-00805f9b34fb"

    /** 造一个特征。 */
    private fun characteristic(uuid: String, properties: Int): BleGattCharacteristic =
        BleGattCharacteristic(uuid = uuid, properties = properties)

    /** 造一个目录（F618 服务 + 指定特征）。 */
    private fun catalogWith(vararg characteristics: BleGattCharacteristic): BleGattServiceCatalog =
        BleGattServiceCatalog.parse(
            listOf(
                BleGattService(
                    uuid = serviceUuid,
                    characteristics = characteristics.toList(),
                ),
            ),
        )

    /** 造一个**没有** F618 的目录。 */
    private fun catalogWithoutLuckRing(): BleGattServiceCatalog = BleGattServiceCatalog.parse(
        listOf(
            BleGattService(
                uuid = "0000180d-0000-1000-8000-00805f9b34fb",
                characteristics = listOf(
                    characteristic("00002a37-0000-1000-8000-00805f9b34fb", BleGattProperties.NOTIFY),
                ),
            ),
        ),
    )

    // ------------------------------------------------------------------ ① 服务认领

    @Test
    fun `目录里有F618服务时判定为LuckRing设备`() {
        val catalog = catalogWith(characteristic(notifyUuid, BleGattProperties.NOTIFY))

        assertTrue(LuckRingGattDiscovery.hasLuckRingService(catalog))
    }

    @Test
    fun `目录里没有F618服务时判定为不是LuckRing设备`() {
        // ⚠⚠ **反向验证点**：这一条是「服务缺失 ⇒ 报 UNSUPPORTED ⇒ 注册表换驱动」的**地基**
        assertFalse(LuckRingGattDiscovery.hasLuckRingService(catalogWithoutLuckRing()))
    }

    // ------------------------------------------------------------------ ② 通知特征（官方判据）

    @Test
    fun `官方判据命中properties精确等于16的特征`() {
        val catalog = catalogWith(
            characteristic(writeUuid, BleGattProperties.WRITE),
            characteristic(notifyUuid, BleGattProperties.NOTIFY),
        )

        val selected = LuckRingGattDiscovery.selectNotifyCharacteristic(catalog)

        assertNotNull(selected)
        assertEquals(notifyUuid, requireNotNull(selected).uuid)
        assertEquals(16, requireNotNull(selected).properties)
    }

    @Test
    fun `官方判据不命中时兜底命中含通知位的特征`() {
        // ⚠⚠ `NOTIFY|WRITE(24)` ⇒ **不是** `16` ⇒ 官方判据**不命中**
        //   ⇒ ⇒ **兜底**（含 NOTIFY 位）必须命中它
        val catalog = catalogWith(characteristic(notifyUuid, 24))

        val selected = LuckRingGattDiscovery.selectNotifyCharacteristic(catalog)

        assertNotNull(selected)
        assertEquals(notifyUuid, requireNotNull(selected).uuid)
        assertEquals(24, requireNotNull(selected).properties)
    }

    @Test
    fun `没有通知特征时返回空`() {
        val catalog = catalogWith(characteristic(writeUuid, BleGattProperties.WRITE))

        // ⚠ 特征不存在是**正常情形** ⇒ 返回 null，**不抛异常**
        assertNull(LuckRingGattDiscovery.selectNotifyCharacteristic(catalog))
    }

    @Test
    fun `没有F618服务时通知特征返回空`() {
        assertNull(LuckRingGattDiscovery.selectNotifyCharacteristic(catalogWithoutLuckRing()))
    }

    // ------------------------------------------------------------------ ③ 写候选

    @Test
    fun `写候选是非通知特征且按目录顺序`() {
        val catalog = catalogWith(
            characteristic(notifyUuid, BleGattProperties.NOTIFY),
            characteristic(writeUuid, BleGattProperties.WRITE),
            characteristic(writeUuid2, BleGattProperties.WRITE_NO_RESPONSE),
        )

        val candidates = LuckRingGattDiscovery.selectWriteCandidates(catalog)

        // ⚠⚠ **反向验证点**：顺序变了 / 混进通知特征 ⇒ 这里必红
        assertEquals(2, candidates.size)
        assertEquals(writeUuid, candidates[0].uuid)
        assertEquals(writeUuid2, candidates[1].uuid)
    }

    @Test
    fun `写候选不含带通知位的特征`() {
        // ⚠ `24`（NOTIFY|WRITE）**带 NOTIFY 位** ⇒ 按口径**不进写候选**
        val catalog = catalogWith(
            characteristic(notifyUuid, 24),
            characteristic(writeUuid, BleGattProperties.WRITE),
        )

        val candidates = LuckRingGattDiscovery.selectWriteCandidates(catalog)

        assertEquals(1, candidates.size)
        assertEquals(writeUuid, candidates[0].uuid)
    }

    @Test
    fun `没有F618服务时写候选是空列表`() {
        assertTrue(LuckRingGattDiscovery.selectWriteCandidates(catalogWithoutLuckRing()).isEmpty())
    }

    // ------------------------------------------------------------------ ④ 特征 → spec

    @Test
    fun `通知特征翻译成可通知且要写CCCD的spec`() {
        val spec = LuckRingGattDiscovery.toSpec(
            characteristic(notifyUuid, BleGattProperties.NOTIFY),
            notifiable = true,
        )

        assertTrue(spec.notifiable)
        assertTrue(spec.requiresCccd)
        assertFalse(spec.writable)
        assertEquals(notifyUuid, spec.uuid)
    }

    @Test
    fun `写特征翻译成可写的spec`() {
        val spec = LuckRingGattDiscovery.toSpec(
            characteristic(writeUuid, BleGattProperties.WRITE),
            notifiable = false,
        )

        assertTrue(spec.writable)
        assertFalse(spec.notifiable)
        assertFalse(spec.requiresCccd)
        assertEquals(writeUuid, spec.uuid)
    }
}
