package com.gohiking.core.wearable.driver.jring

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceIdentity
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.DeviceConnectionException
import com.gohiking.core.wearable.driver.DeviceDiscoveryResult
import com.gohiking.core.wearable.driver.DeviceSession
import com.gohiking.core.wearable.driver.HealthDriver
import com.gohiking.core.wearable.session.ClockSyncPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import timber.log.Timber
import java.util.TimeZone
import java.util.UUID

/**
 * JRing 私有协议驱动（docs/BLE-RING-INTEGRATION.md §10 J1–J8）。
 *
 * 固定流程（§6.1）：**连接 → 服务/能力发现 → 读设备时间 → 偏差判定 → 必要时写同步命令 → 复读确认**
 * → 能力复核。写入 ≠ 生效 ⇒ **以复读确认为准**。
 *
 * ⚠ **本类通过 `di/BluetoothModule` 的 `@Binds @IntoSet` 进入厂商驱动注册表**
 * （[com.gohiking.core.wearable.driver.HealthDriverRegistry]）——
 * 新增第二个品牌时**加一条 `@Binds` 即可**，编排层不用改。
 *
 * @property context 应用上下文（BLE 入口；Hilt 注入）。
 * @property clock 手机时钟（默认系统时钟；**测试可注入** —— 时间同步是唯一需要「换一口钟」的逻辑）。
 * @property scanner 扫描器（默认真机扫描；测试可注入）。
 */
class JringHealthDriver(
    private val context: Context,
    private val clock: () -> Long,
    private val scanner: RingBleScanner,
) : HealthDriver {

    /**
     * Hilt 注入入口（生产路径）：系统时钟 + 真机扫描器。
     *
     * ⚠ 主构造器的三个参数**不带默认值** —— 带默认值的 `@Inject` 构造器 Dagger 不认
     * （Kotlin 的默认值是编译期展开，Dagger 仍要求为全部参数提供绑定 ⇒ `MissingBinding`）。
     * 故拆成「主构造器（显式三参，可注入）+ 本 `@Inject` 次构造器（生产默认）」两段。
     */
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context = context,
        clock = System::currentTimeMillis,
        scanner = RingBleScanner(context),
    )

    override val vendorId: String = VENDOR_ID

    /**
     * 扫描发现 JRing 设备。
     *
     * 扫不到时返回 [DeviceReason.NOT_DISCOVERABLE]（**不抛异常**，§5 / §6.3）。
     */
    override suspend fun discover(): DeviceDiscoveryResult {
        val result = scanner.scan(SCAN_TIMEOUT_MS)
        val devices = result.hits.map { hit -> toDevice(hit) }
        return DeviceDiscoveryResult(devices = devices, failure = result.failure)
    }

    /**
     * 连接并建立会话。
     *
     * @throws DeviceConnectionException 连接失败（带 [DeviceReason]，文案由 UI 层映射）。
     */
    override suspend fun connect(device: HealthDevice): DeviceSession {
        val address = device.identity?.address
            ?: throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "设备没有地址")
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw DeviceConnectionException(DeviceReason.UNSUPPORTED, "没有蓝牙适配器")
        checkAdapterReady(adapter)

        val bluetoothDevice = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "蓝牙地址非法")
        }

        val transport = AndroidBleRingTransport(context, bluetoothDevice)
        if (!transport.connect()) {
            transport.disconnect()
            // 实测：戒指绑在别的手机上时连接直接失败 ⇒ 给出可解释的原因（§6.3）
            throw DeviceConnectionException(
                DeviceReason.NOT_BOUND_TO_THIS_PHONE,
                "GATT 连接失败",
            )
        }

        val link = JringHealthLink(transport)
        return try {
            val handshake = handshake(link, device)
            JringHealthSession(
                device = handshake.device,
                link = link,
                deviceClockTrusted = handshake.clockTrusted,
                // 握手期读到的电量必须显式交给会话：frames 是 replay = 0 的热流，
                // 此刻还没有订阅者，直接发出去只会丢掉（这正是电量恒为 null 的根因）
                initialSnapshots = listOfNotNull(handshake.batteryFrame),
                clock = clock,
            )
        } catch (e: Throwable) {
            link.close()
            throw e
        }
    }

    /**
     * 连接后的固定流程（§6.1）。
     *
     * ① 强制时间同步（含**复读确认**）；② 设备信息（含厂商 CRC 自校验）；
     * ③ 能力复核（96 位功能位图）；④ 电量快照（确认命令可用）。
     */
    private suspend fun handshake(
        link: JringHealthLink,
        device: HealthDevice,
    ): HandshakeResult {
        val phoneTimeMs = clock()
        var deviceTimeMs = readDeviceTimeMs(link)
        if (ClockSyncPolicy.needsSync(deviceTimeMs, phoneTimeMs)) {
            Timber.i("设备时钟偏差过大，写入同步命令")
            link.awaitAck(
                RingCommand.SetDeviceTime(
                    epochSeconds = phoneTimeMs / 1000L,
                    timezoneOffsetHours = timezoneOffsetHours(phoneTimeMs),
                ),
            )
            // 复读确认：写入 ≠ 生效
            deviceTimeMs = readDeviceTimeMs(link)
        }
        val clockTrusted = ClockSyncPolicy.isTrustworthy(deviceTimeMs, clock())

        val info = link.request(RingCommand.GetDeviceInfo, RingResponseParser.CODE_DEVICE_INFO)
            ?.let { RingResponseParser.parse(it) as? RingResponse.DeviceInfo }
        if (info != null && !info.crcOk) {
            // 实测真机 59/59 帧都不通过厂商 CRC 自校验 ⇒ 只记日志，不据此丢数据
            Timber.w("设备信息 CRC 自校验未通过（真机常态，按 nonce 处理）")
        }

        val flags = link.request(RingCommand.GetBandFunction, RingResponseParser.CODE_BAND_FUNCTION)
            ?.let { RingResponseParser.parse(it) as? RingResponse.BandFunctions }
        val capabilities = flags
            ?.let { RingCapabilityMapper.fromBandFunctions(it.flags) }
            ?: emptySet()

        // 电量是快照：读一次，既确认命令可用，也把首个读数带给会话
        // （⚠ 回包在订阅者到场之前就回来了 ⇒ 必须顺着 HandshakeResult 递进去，否则永远拿不到）
        val batteryFrame = link.request(
            RingCommand.GetDeviceBattery,
            RingResponseParser.CODE_BATTERY,
        )

        val updated = device.copy(
            firmwareVersion = info?.version ?: device.firmwareVersion,
            identity = DeviceIdentity(
                address = info?.mac ?: device.identity?.address,
                serial = device.identity?.serial,
                vendorCode = info?.vendorCode?.toString() ?: device.identity?.vendorCode,
                productCode = info?.productCode?.toString() ?: device.identity?.productCode,
            ),
            capabilities = capabilities + RingCapabilityMapper.PROTOCOL_CAPABILITIES,
            connection = DeviceConnectionState.READY,
        )
        return HandshakeResult(
            device = updated,
            clockTrusted = clockTrusted,
            batteryFrame = batteryFrame,
        )
    }

    /**
     * 连接前置条件（§6.3）：蓝牙开着吗？权限在吗？
     *
     * @throws DeviceConnectionException 带可解释的原因（UI 显示原因而不是「连接失败」）。
     */
    @SuppressLint("MissingPermission")
    private fun checkAdapterReady(adapter: BluetoothAdapter) {
        try {
            if (!adapter.isEnabled) {
                throw DeviceConnectionException(DeviceReason.ADAPTER_OFF, "蓝牙未开启")
            }
        } catch (e: SecurityException) {
            throw DeviceConnectionException(DeviceReason.PERMISSION_MISSING, "蓝牙权限缺失")
        }
    }

    /** 读设备当前时间（`0x03` 回包的 b1..b4）；读不到 ⇒ null（设备无时钟或没应答）。 */
    private suspend fun readDeviceTimeMs(link: JringHealthLink): Long? {
        val frame = link.request(RingCommand.GetCurSportData, RingResponseParser.CODE_SPORT_DATA)
            ?: return null
        val data = RingResponseParser.parse(frame) as? RingResponse.SportData ?: return null
        return data.timestampSeconds * 1000L
    }

    /** 扫描结果 → 设备（能力要连上后才复核 ⇒ 这里先留空）。 */
    private fun toDevice(hit: RingScanHit): HealthDevice = HealthDevice(
        deviceId = stableDeviceId(hit.address),
        vendorId = vendorId,
        modelName = hit.name?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL_NAME,
        identity = DeviceIdentity(
            address = hit.address,
            serial = null,
            vendorCode = null,
            productCode = null,
        ),
        firmwareVersion = null,
        capabilities = emptySet(),
        connection = DeviceConnectionState.IDLE,
    )

    /** 时区偏移（小时）—— 取**平台默认时区**，不写死任何时区假设。 */
    private fun timezoneOffsetHours(timeMs: Long): Int =
        (TimeZone.getDefault().getOffset(timeMs) / MILLIS_PER_HOUR).toInt()

    /** 连接结果。 */
    private data class HandshakeResult(
        val device: HealthDevice,
        val clockTrusted: Boolean,
        /** 握手期读到的电量回包（读不到 ⇒ null）。 */
        val batteryFrame: ByteArray?,
    )

    companion object {

        /** 驱动标识（**唯一口径**：驱动、会话与编排层都用它）。 */
        const val VENDOR_ID: String = "jring"

        /** 扫描时长（毫秒）。 */
        const val SCAN_TIMEOUT_MS: Long = 12_000L

        /** 广播名缺失时的占位型号。 */
        const val DEFAULT_MODEL_NAME: String = "JRing"

        private const val MILLIS_PER_HOUR: Long = 3_600_000L

        /**
         * 本地稳定 UUID：按地址派生，**不把 MAC 写进 UUID**（§3.4：不用 MAC）。
         *
         * ⚠ Android 10+ 广播地址是随机的 ⇒ 同一台设备两次扫描可能得到不同 UUID；
         * 已配对设备可用系统 bond 列表里的稳定地址规避（§12 差异 7）。
         */
        fun stableDeviceId(address: String): String =
            UUID.nameUUIDFromBytes("jring:$address".toByteArray(Charsets.UTF_8)).toString()
    }
}
