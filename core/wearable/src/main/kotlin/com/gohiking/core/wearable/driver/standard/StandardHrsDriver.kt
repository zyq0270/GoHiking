package com.gohiking.core.wearable.driver.standard

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.DeviceConnectionException
import com.gohiking.core.wearable.driver.DeviceSession
import com.gohiking.core.wearable.driver.DeviceTransport
import com.gohiking.core.wearable.driver.HealthDriver
import com.gohiking.core.wearable.driver.bt.BondedDeviceMeta
import com.gohiking.core.wearable.driver.ble.AndroidBleGattClient
import com.gohiking.core.wearable.driver.ble.BleCharacteristicSpec
import com.gohiking.core.wearable.driver.ble.BleGattClient
import com.gohiking.core.wearable.driver.ble.StandardBleUuids
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import javax.inject.Inject

/**
 * **标准 BLE 心率服务（HRS）驱动** —— 第一个**标准 BLE 服务**驱动。
 *
 * 标准服务 `0x180D` / 心率测量特征值 `0x2A37`（Bluetooth SIG 分配号 ⇒ 厂商无关）。
 *
 * ## 与 JRing 私有协议驱动的三点不同
 *
 * 1. **没有设备时钟** ⇒ 不做时间同步，样本的 `measuredAtMs` 恒为 null（D-77 ③）。
 * 2. **没有测量窗口** ⇒ `measurementRenewalMs = null`，不启续开协程（D-87 ②）。
 * 3. **不谎报能力** ⇒ HRS 没有电量 ⇒ **不声明 `BATTERY`**（D-76 ③ / D-85 ②）。
 *
 * ⚠ **BLE 扫描这条发现来源已删除**（所有者的决定：只管理「已在系统蓝牙配对、已被 GoHiking 绑定」
 * 的设备）⇒ 本驱动**没有 `discover()`**：发现是 **vendor 无关的系统元数据读取**（注册表做），
 * 本驱动只负责**认领提示**（[claimHint]）与**连接**。
 *
 * ⚠ **本类通过 `di/BluetoothModule` 的 `@Binds @IntoSet` 进入厂商驱动注册表**
 * ⇒ 新增驱动只加一条 `@Binds`，编排层（`:core:data`）一行不用改（D-88）。
 *
 * @property context 应用上下文（BLE 入口；Hilt 注入）。
 * @property deadline **协议级截止时间**（PRD `F-WEAR-50` ②③④⑤：自有守护定时线程 +
 *   墙钟预算自检 + 自证日志 + 可注入）—— ⚠ **不得**用协程 `withTimeout` 表达「最多等多久」。
 */
class StandardHrsDriver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val deadline: ProtocolDeadline,
) : HealthDriver {

    override val vendorId: String = StandardHrsDiscovery.VENDOR_ID

    /** 标准 HRS 走 BLE GATT。 */
    override val transport: DeviceTransport = DeviceTransport.GATT

    /**
     * **认领提示**：名字里带 `watch` / `band` / `fit` ⇒ 更可能是标准心率设备。
     *
     * ⚠ **只用于排序，绝不作为过滤** —— 名字缺失 / 改名 ⇒ 仍要能认领。
     */
    override fun claimHint(meta: BondedDeviceMeta): Int =
        StandardHrsDiscovery.claimHint(meta.name)

    /**
     * 连接并建立会话。
     *
     * 流程：连接 → 服务发现 → 找 `0x180D` → 其下找 `0x2A37` → 订阅（写 CCCD）→ **等首帧**。
     *
     * ⚠ **连接成功 ≠ 有数据**（与 JRing 握手口径一致，D-87 ①：不开测量则一条数据都不推）
     * ⇒ 等不到首帧就当连接失败（否则界面永远「—」而所有门禁都是绿的 —— 沉默失败）。
     *
     * @throws DeviceConnectionException 连接失败（带 [DeviceReason]，文案由 UI 层映射）。
     */
    override suspend fun connect(device: HealthDevice): DeviceSession {
        val address = device.identity?.address
            ?: throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "设备没有地址")
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw DeviceConnectionException(DeviceReason.UNSUPPORTED, "没有蓝牙适配器")
        when (adapterState(adapter)) {
            AdapterState.OFF -> throw DeviceConnectionException(DeviceReason.ADAPTER_OFF, "蓝牙未开启")
            AdapterState.NO_PERMISSION -> {
                throw DeviceConnectionException(DeviceReason.PERMISSION_MISSING, "蓝牙权限缺失")
            }
            AdapterState.READY -> Unit
        }

        val bluetoothDevice = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "蓝牙地址非法")
        }

        val client = AndroidBleGattClient(context, bluetoothDevice, deadline)
        if (!client.connect()) {
            client.close()
            // ⚠ **连不上 ⇒ 「设备没在工作」**（不是「不是我的设备」）—— 见 [failureReasonOf]
            throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "GATT 连接失败")
        }

        val catalog = client.catalog
        val hasService = catalog?.service(StandardBleUuids.HEART_RATE_SERVICE) != null
        val hasMeasurement = catalog?.find(MEASUREMENT_SPEC) != null
        if (!hasService || !hasMeasurement) {
            client.close()
            // ⚠ 没有标准心率服务 ⇒ **「不是我的设备」**（注册表会试下一个驱动）
            throw DeviceConnectionException(DeviceReason.UNSUPPORTED, "设备没有标准心率服务")
        }

        val firstFrame = awaitFirstFrame(client)
        if (firstFrame == null) {
            client.close()
            // ⚠ **连上了但没数据 ⇒ 「设备没在工作」**（**不是**「不是我的设备」）：
            //   报 UNSUPPORTED 的话注册表会继续试别的驱动 ⇒ 用户最后看到「没有驱动认领」。
            throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "已连接但没有收到心率数据")
        }

        val connected = device.copy(
            // 能力复核：本驱动只支持心率（**不谎报电量** —— HRS 没有电量）
            capabilities = setOf(HealthCapability.HEART_RATE),
            connection = DeviceConnectionState.READY,
        )
        return HrsSession(
            device = connected,
            client = client,
            spec = MEASUREMENT_SPEC,
            firstFrame = firstFrame,
        )
    }

    /**
     * 订阅并**等首帧**。
     *
     * ⚠ **必须先挂上收集者再订阅**：通知流是 `replay = 0` 的热流 ⇒ 订阅与收集之间
     * 漏掉的那一帧就永远拿不到 ⇒ 收集者先起（`UNDISPATCHED`），再写 CCCD。
     *
     * @return 首帧字节；订阅失败 / 超时 ⇒ null。
     */
    private suspend fun awaitFirstFrame(client: BleGattClient): ByteArray? = coroutineScope {
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            client.notifications(MEASUREMENT_SPEC).first()
        }
        try {
            if (!client.subscribe(MEASUREMENT_SPEC)) {
                null
            } else {
                // 审查修复：STD-3-03 / SPC-3-02 协议级截止时间改用自有守护定时线程（不用 withTimeout）
                deadline.within(FIRST_FRAME_TIMEOUT_MS, "hrs-first-frame") { pending.await() }
            }
        } finally {
            pending.cancel()
        }
    }

    /** 适配器状态（权限被撤销时 `isEnabled` 也会抛 `SecurityException`）。 */
    @SuppressLint("MissingPermission")
    private fun adapterState(adapter: BluetoothAdapter): AdapterState = try {
        if (adapter.isEnabled) AdapterState.READY else AdapterState.OFF
    } catch (e: SecurityException) {
        AdapterState.NO_PERMISSION
    }

    private enum class AdapterState {
        /** 蓝牙已开启。 */
        READY,

        /** 蓝牙未开启。 */
        OFF,

        /** 运行时权限缺失。 */
        NO_PERMISSION,
    }

    private companion object {

        /** 心率测量特征值（notify + 写 CCCD）。 */
        val MEASUREMENT_SPEC: BleCharacteristicSpec = BleCharacteristicSpec(
            uuid = StandardBleUuids.HEART_RATE_MEASUREMENT,
            notifiable = true,
            requiresCccd = true,
        )

        /** 等首帧的超时（毫秒）—— HRS 设备通常 1 Hz 推帧。 */
        const val FIRST_FRAME_TIMEOUT_MS: Long = 10_000L
    }
}
