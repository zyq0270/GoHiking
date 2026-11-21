package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.driver.ble.BleCharacteristicSpec
import com.gohiking.core.wearable.driver.ble.BleGattCharacteristic
import com.gohiking.core.wearable.driver.ble.BleGattProperties
import com.gohiking.core.wearable.driver.ble.BleGattServiceCatalog

/**
 * **LuckRing 的 GATT 特征运行时发现**（纯函数 ⇒ 可 JVM 单测，零 Android 依赖）。
 *
 * ## ⭐ 为什么必须「运行时发现」
 *
 * 原厂 SDK **不写死**读写特征的 UUID（`bluetooth/CEBlueTooth_5.java:366-399` 运行时遍历
 * `0000f618-…` 服务下的全部 characteristic）⇒ ⇒ 我们也**不许**写死 UUID
 * ⇒ ⇒ 只能按**官方判据**在目录里挑。
 *
 * ## ⭐ 官方判据（**优先**）
 *
 * - **通知特征** = `properties == 16`（= [BleGattProperties.NOTIFY]）**精确等于**；
 * - **其余** = 写候选。
 *
 * 依据：`LUCKRING-PROBE-SPEC.md` §3 的 P0 判决点「官方判据 = `properties == 16` ⇒ 通知，
 * 其余 ⇒ 写」。
 *
 * ## ⚠⚠ 兜底判据（**偏离官方**）
 *
 * 官方判据找不到时，退而求其次：取**含 NOTIFY 位**（`properties and 0x10 != 0`）的第一个特征。
 *
 * ⚠⚠ **这是偏离官方的兜底** ⇒ ⇒ **真机验证后定夺**：
 * 真机抓到 F618 目录后，若官方判据（`properties == 16`）确实命中 ⇒ ⇒ **删掉这条兜底**；
 * 若命中不了 ⇒ ⇒ 兜底就是唯一能用的口径 ⇒ ⇒ 把它升级成正式判据（并改掉本文件顶部的说明）。
 */
object LuckRingGattDiscovery {

    /**
     * **目录里有没有 LuckRing 的服务**（`0000f618-0000-1000-8000-00805f9b34fb`）。
     *
     * ⚠ **这是「是不是我的设备」的唯一硬判据** ⇒ 驱动据此抛
     * [com.gohiking.core.wearable.domain.DeviceReason.UNSUPPORTED]
     * （⇒ 注册表**继续试下一个驱动**；报成别的就会**中止整个 GATT 组**）。
     *
     * @param catalog 连接后拿到的服务目录。
     * @return 有该服务 ⇒ true。
     */
    fun hasLuckRingService(catalog: BleGattServiceCatalog): Boolean =
        catalog.service(LuckRingProtocol.SERVICE_UUID) != null

    /**
     * **挑通知特征**（设备 → App 方向）。
     *
     * ## 判据（**顺序即优先级**）
     *
     * 1. **官方判据**：F618 服务下第一个 `properties == 16`（[BleGattProperties.NOTIFY]）**精确等于**的特征；
     * 2. **兜底**（⚠⚠ **偏离官方**）：第一个**含 NOTIFY 位**（`properties and 0x10 != 0`）的特征。
     *
     * ⚠⚠ **兜底是偏离官方的** ⇒ ⇒ **真机验证后定夺**（见本文件顶部说明）。
     *
     * @param catalog 服务目录。
     * @return 通知特征；**找不到返回 `null`**（⚠ 不抛异常 —— 特征缺失是正常情形）。
     */
    fun selectNotifyCharacteristic(catalog: BleGattServiceCatalog): BleGattCharacteristic? {
        val service = catalog.service(LuckRingProtocol.SERVICE_UUID) ?: return null
        // ① 官方判据：properties **精确等于** NOTIFY(16)
        val official = service.characteristics.firstOrNull {
            it.properties == BleGattProperties.NOTIFY
        }
        if (official != null) return official
        // ② ⚠⚠ 兜底（偏离官方）：含 NOTIFY 位即可
        return service.characteristics.firstOrNull {
            it.properties and BleGattProperties.NOTIFY != 0
        }
    }

    /**
     * **挑写候选特征**（App → 设备方向）。
     *
     * ## 口径
     *
     * F618 服务下**所有非通知特征**（**不含 NOTIFY 位**），**按目录顺序**返回。
     *
     * ⚠ **写的时候逐个试**（官方 SDK 是轮询写 ⇒ 我们改成「**按顺序试到成功为止**」）：
     * 真机上到底哪个特征可写**尚未验证**（⚠ **待真机验证**）⇒ ⇒ 一次把候选全带上，
     * 由链路层试出那个能写的。
     *
     * ⚠⚠ **口径说明（⚠ 待真机验证）**：一个**同时**带 NOTIFY 与 WRITE 位的特征
     * （`properties = 24`）在本口径下**被当作通知特征** ⇒ **不进写候选**。
     * 若真机上的写特征恰好是这种形状 ⇒ ⇒ 改这一处即可（**唯一出处**）。
     *
     * @param catalog 服务目录。
     * @return 写候选（**按目录顺序**；没有 ⇒ 空列表）。
     */
    fun selectWriteCandidates(catalog: BleGattServiceCatalog): List<BleGattCharacteristic> {
        val service = catalog.service(LuckRingProtocol.SERVICE_UUID) ?: return emptyList()
        return service.characteristics.filter { characteristic ->
            characteristic.properties and BleGattProperties.NOTIFY == 0
        }
    }

    /**
     * **把目录里的特征翻译成传输层的定位描述**。
     *
     * @param characteristic 目录里的特征。
     * @param notifiable `true` = 通知特征（⇒ `notifiable = true` 且**要写 CCCD**）；
     *   `false` = 写特征（⇒ `writable = true`）。
     * @return 传输层用的 spec（**UUID + 能力位**；字节布局不在这里）。
     */
    fun toSpec(characteristic: BleGattCharacteristic, notifiable: Boolean): BleCharacteristicSpec =
        BleCharacteristicSpec(
            uuid = characteristic.uuid,
            writable = !notifiable,
            notifiable = notifiable,
            // ⚠ 通知特征必须写 CCCD（`0x2902`）才会真的推 ⇒ 不写就永远收不到帧
            requiresCccd = notifiable,
        )
}
