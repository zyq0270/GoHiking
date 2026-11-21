package com.gohiking.core.wearable.driver.luckring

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
import com.gohiking.core.wearable.driver.ble.BleGattServiceCatalog
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import com.gohiking.core.wearable.sleepflow.SleepNightSink
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * **LuckRing（CenewBlue / 倔蓝 K6 平台）智能戒指驱动**。
 *
 * ## ⭐ 连接流程（**顺序即语义**）
 *
 * 1. **适配器状态检查**（蓝牙关 / 权限缺 ⇒ 全局中止）；
 * 2. **建链**（连不上 ⇒ [DeviceReason.DEVICE_NOT_POWERED] ——「设备没在工作」，**不是** UNSUPPORTED）；
 * 3. ⚠⚠ **服务认领**（目录里没有 `0000f618-…` ⇒ [DeviceReason.UNSUPPORTED]）——
 *    **这是硬红线**（见下）；
 * 4. **选特征 ⇒ 先订阅通知**（热流 `replay = 0` ⇒ 晚订阅丢帧）；
 * 5. **时间同步**（`cmd=SEND dt=104`）⇒ 成功 ⇒ `READY`；失败 ⇒ `SYNCING_CLOCK`（**不编时间戳**）；
 * 6. **设备信息**（`dt=2`）⇒ **拿到才算认领**；
 * 7. **探针**（若开启）—— 排在正式取数**之后**。
 *
 * ## ⚠⚠⚠ 硬红线：服务缺失必须报 [DeviceReason.UNSUPPORTED]
 *
 * 注册表（[com.gohiking.core.wearable.driver.HealthDriverRegistry]）按**失败原因**决定下一步：
 *
 * - `UNSUPPORTED` ⇒ **「不是我的设备」** ⇒ **继续试下一个驱动**；
 * - `PERMISSION_MISSING` / `ADAPTER_OFF` / `NOT_PAIRED` ⇒ **全局中止**；
 * - **其它** ⇒ **中止当前传输层组**（同组再试只是再吃一次同样的超时）。
 *
 * ⇒ ⇒ 目录里没有 F618 却报成**别的**原因 ⇒ ⇒ **整个 GATT 组直接中止**
 * ⇒ ⇒ **JRing / LuckRing 谁都轮不到** ⇒ ⇒ 用户看到「没有驱动认领」而真相是「顺序错了」。
 *
 * @property context 应用上下文（BLE 入口；Hilt 注入）。
 * @property deadline **协议级截止时间**（⚠ **不得**用协程 `withTimeout`）。
 * @property sleepSink 睡眠夜的出口（`core:wearable` → `core:data` 的**唯一**通道）。
 * @property clock 手机时钟（**可注入** ⇒ 单测稳定）。
 * @property tzOffsetMinutesProvider 当前**本地时区偏移**（分钟）的来源。
 *   ⚠ **驱动边缘**取（这里才允许读系统默认时区）⇒ ⇒ **解析层 / 会话层只收注入好的 `Int`**。
 * @property probeEnabled **探针要不要跑**（⚠ **默认关** —— 发布态不发探针命令）。
 */
class LuckRingHealthDriver(
    private val context: Context,
    private val deadline: ProtocolDeadline,
    private val sleepSink: SleepNightSink,
    private val clock: () -> Long = System::currentTimeMillis,
    private val tzOffsetMinutesProvider: () -> Int = { defaultZoneOffsetMinutes(clock()) },
    private val probeEnabled: Boolean = PROBE_ENABLED_DEFAULT,
) : HealthDriver {

    /**
     * Hilt 注入入口（生产路径）。
     *
     * ⚠ 主构造器的参数**不带默认值** —— 带默认值的 `@Inject` 构造器 Dagger 不认
     * ⇒ 故拆成「主构造器（显式参数，可注入）+ 本 `@Inject` 次构造器（生产默认）」两段
     * （与 [com.gohiking.core.wearable.driver.jring.JringHealthDriver] 同款）。
     *
     * ⚠⚠ **参数顺序刻意与主构造器不同**（`deadline, sleepSink, context`）：
     * 否则 `this(appContext, deadline, sleepSink)` 会**同时匹配**本构造器 ⇒
     * ⇒ Kotlin 报「delegation calls chain 有环」。
     */
    @Inject
    constructor(
        deadline: ProtocolDeadline,
        sleepSink: SleepNightSink,
        @ApplicationContext appContext: Context,
    ) : this(appContext, deadline, sleepSink)

    override val vendorId: String = LuckRingProtocol.VENDOR_ID

    /** LuckRing 走 **BLE GATT**。 */
    override val transport: DeviceTransport = DeviceTransport.GATT

    /**
     * **认领提示**：**恒为 0**（=「没意见」）。
     *
     * ## ⚠ 为什么**不给**分数
     *
     * - ⚠ **我们还不知道设备的真实蓝牙名**（原厂 App 的名字白名单走厂商云端
     *   `http://coolwearapi.lizhui.net` ⇒ ⇒ **我们整步跳过** ⇒ ⇒ **真机上的名字未知**）；
     * - ⚠ **两个戒指驱动的名字片段对彼此无区分力**（`ring` 既是 JRing 的也是 LuckRing 的）
     *   ⇒ ⇒ 给谁加分都会**误导**另一家；
     * - ⚠ **JRing 的认领判据更硬**（服务 UUID ⇒ 一眼可辨）⇒ ⇒ **让 JRing 先试成本最小**
     *   （它认领失败 ⇒ 报 UNSUPPORTED ⇒ 注册表**继续**试我们 ⇒ 我们还有机会）。
     *
     * ⚠⚠ **只排序、绝不过滤**（[HealthDriver.claimHint] 的契约）⇒ ⇒ 返回 0 **不是**「不认领」。
     */
    override fun claimHint(meta: BondedDeviceMeta): Int = 0

    /**
     * 连接并建立会话（**认领本设备**）。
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

        val client = AndroidBleGattClient(context, bluetoothDevice, deadline)
        if (!client.connect()) {
            client.close()
            // ⚠ **连不上 ⇒ 「设备没在工作」**（**不是**「不是我的设备」—— 那会让注册表换驱动）
            throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "GATT 连接失败")
        }

        val catalog = client.catalog
        if (catalog == null || !LuckRingGattDiscovery.hasLuckRingService(catalog)) {
            client.close()
            // ⚠⚠⚠ **硬红线**：必须报 UNSUPPORTED ⇒ 注册表**继续试下一个驱动**
            //   （报成别的 ⇒ 整个 GATT 组被中止 ⇒ JRing / LuckRing 谁都轮不到）
            throw DeviceConnectionException(DeviceReason.UNSUPPORTED, "设备没有 LuckRing 服务")
        }

        val notifyCharacteristic = LuckRingGattDiscovery.selectNotifyCharacteristic(catalog)
        val writeCandidates = LuckRingGattDiscovery.selectWriteCandidates(catalog)
        if (notifyCharacteristic == null || writeCandidates.isEmpty()) {
            client.close()
            throw DeviceConnectionException(DeviceReason.UNSUPPORTED, "设备没有 LuckRing 读写特征")
        }
        val notifySpec = LuckRingGattDiscovery.toSpec(notifyCharacteristic, notifiable = true)
        val writeSpecs = writeCandidates.map { characteristic ->
            LuckRingGattDiscovery.toSpec(characteristic, notifiable = false)
        }
        val link = LuckRingLink(
            client = client,
            writeSpec = writeSpecs.first(),
            notifySpec = notifySpec,
            deadline = deadline,
            fallbackWriteSpecs = writeSpecs.drop(1),
        )

        // ⚠⚠ **先订阅、后发请求**（通知流是 `replay = 0` 的热流 ⇒ 晚订阅丢帧）
        if (!client.subscribe(notifySpec)) {
            link.close()
            throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "订阅通知失败")
        }

        // ⚠ **时间同步**（9 字节：epoch 秒 + **必填**时区偏移秒 + 格式位）
        //   ⚠⚠ **注意**：ACK 等不到（20 s）⇒ 链路层会**强制断连** ⇒ ⇒ 下面的设备信息请求
        //   必然失败 ⇒ 连接报 [DeviceReason.DEVICE_NOT_POWERED]（**链路已经死了**）；
        //   ⇒ [DeviceConnectionState.SYNCING_CLOCK] 走的是「设备**拒收**了时间同步
        //   （回了 ACK 但应答码不是成功）而链路还活着」那条路。
        val nowMs = clock()
        val tzOffsetMinutes = tzOffsetMinutesProvider()
        val clockSynced = link.sendAndAwaitAck(
            cmd = LuckRingCmd.SEND,
            dataType = LuckRingDataType.TIME,
            payload = encodeTimeSync(
                epochSeconds = nowMs / MILLIS_PER_SECOND,
                zoneOffsetSeconds = tzOffsetMinutes * SECONDS_PER_MINUTE,
                formatFlags = 0,
            ),
        )
        // ⚠ **同步失败 ⇒ SYNCING_CLOCK**（⚠ **不编时间戳** ⇒ 会话里不给设备时间）
        val connectionState = if (clockSynced) {
            DeviceConnectionState.READY
        } else {
            Timber.w("wearable.luckring 时间同步失败 ⇒ 状态记 SYNCING_CLOCK（不编时间戳）")
            DeviceConnectionState.SYNCING_CLOCK
        }

        // ⚠ **设备信息** ⇒ **拿到才算认领**
        val deviceInfo = link.request(LuckRingDataType.DEVICE_INFO)
        if (deviceInfo == null) {
            link.close()
            // ⚠ 连上了但设备**不回** ⇒ 「设备没在工作」（**不是**「不是我的设备」）
            throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "已连接但设备信息没有回包")
        }
        val parsedInfo = parseDeviceInfo(deviceInfo)
        Timber.i(
            "wearable.luckring 设备信息：版本=%s",
            parsedInfo?.versionString ?: "（布局对不上）",
        )

        // ⚠ **能力声明**：**本轮不声明任何能力**（还没在真机验证过 ⇒ 不谎报）
        val connected = device.copy(
            capabilities = VERIFIED_CAPABILITIES,
            connection = connectionState,
        )

        // ⚠ **探针排在正式取数之后**（正式取数 = 上面的设备信息请求）
        runProbeIfNeeded(
            link = link,
            client = client,
            catalog = catalog,
            notifySpec = notifySpec,
            epochSeconds = nowMs / MILLIS_PER_SECOND,
            zoneOffsetSeconds = tzOffsetMinutes * SECONDS_PER_MINUTE,
        )

        return LuckRingHealthSession(
            device = connected,
            link = link,
            tzOffsetMinutes = tzOffsetMinutes,
            sleepSink = sleepSink,
            deviceClockTrusted = clockSynced,
            clock = clock,
        )
    }

    /**
     * ⭐⭐ **跑一次探针**（开关 + 「每个实例一次」标志 + 「全无回包就复位」都在这里）。
     *
     * ⚠ **默认关**（构造参数 [probeEnabled]）⇒ ⇒ 发布态**不发**探针命令。
     *
     * ⚠ **全无回包 ⇒ 复位「跑过」标志** ⇒ **下次连接再试**
     * （一次失败不能让探针永久失效 —— 设备可能只是没醒）。
     */
    internal suspend fun runProbeIfNeeded(
        link: LuckRingLink,
        client: AndroidBleGattClient,
        catalog: BleGattServiceCatalog,
        notifySpec: BleCharacteristicSpec,
        epochSeconds: Long,
        zoneOffsetSeconds: Int,
    ): LuckRingProbeReport? {
        if (!probeEnabled) {
            Timber.i("%s 开关=关 ⇒ 不跑", LuckRingProbe.LOG_TAG)
            return null
        }
        if (!probeRan.compareAndSet(false, true)) {
            Timber.i("%s 本实例已经跑过 ⇒ 不再跑", LuckRingProbe.LOG_TAG)
            return null
        }
        var probed: LuckRingProbeReport? = null
        try {
            probed = deadline.within(
                LuckRingProbe.TOTAL_BUDGET_MS + PROBE_GUARD_MS,
                "luckring-probe",
            ) {
                LuckRingProbeRunner(
                    link = link,
                    sourceFrames = client.notifications(notifySpec),
                    catalog = catalog,
                    deadline = deadline,
                    epochSeconds = epochSeconds,
                    zoneOffsetSeconds = zoneOffsetSeconds,
                ).run()
            }
        } catch (e: CancellationException) {
            // ⚠⚠ **取消必须原样透传**（不是「超时」）
            probeRan.set(false)
            throw e
        } catch (e: Throwable) {
            // ⚠ 这一轮**不算「跑过」** ⇒ 复位 ⇒ 下次连接还能再试
            probeRan.set(false)
            Timber.w(e, "wearable.luckring.fail 探针失败（不阻断连接）")
        }
        if (probed?.anyResponded != true) {
            // ⚠⚠ **全无回包 ⇒ 复位「跑过」标志** ⇒ **下次连接再试**
            probeRan.set(false)
            Timber.i("%s 全无回包 ⇒ 复位「跑过」标志 ⇒ 下次连接再试", LuckRingProbe.LOG_TAG)
        }
        Timber.i(
            "%s 汇总：回包 %s（预算耗尽=%s 早停=%s）",
            LuckRingProbe.LOG_TAG,
            probed?.respondedIds?.toString() ?: "-",
            probed?.budgetExceeded?.toString() ?: "-",
            probed?.earlyStopped?.toString() ?: "-",
        )
        return probed
    }

    /**
     * ⭐⭐ **探针跑过了没**（**实例级**原子布尔 ⇒ 并发连接也只跑一次）。
     *
     * ⚠ **实例级**（**不是** companion 里的进程级全局变量）⇒ 单测之间不互相漏状态。
     */
    private val probeRan: AtomicBoolean = AtomicBoolean(false)

    /**
     * 连接前置条件（蓝牙开着吗？权限在吗？）。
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

    companion object {

        /**
         * ⚠⚠⚠ **本轮**不声明任何能力**（**唯一一处** ⇒ 真机验证后逐项打开的地方）。
         *
         * ⚠ **还没在真机验证过** ⇒ 按 PRD `F-WEAR-59`「**分阶段声明、不谎报能力**」
         * ⇒ ⇒ **空集合**（界面显示「不知道这台设备支持哪些指标」比**谎报**好）。
         *
         * ⚠⚠ **真机拿到过值之后**，在**这一处**逐项打开：
         * ```
         * // TODO 真机验证后开启
         * private val VERIFIED_CAPABILITIES: Set<HealthCapability> = setOf(
         *     HealthCapability.HEART_RATE,
         *     HealthCapability.SPO2,
         *     HealthCapability.TEMPERATURE,
         *     HealthCapability.BATTERY,
         * )
         * ```
         */
        private val VERIFIED_CAPABILITIES: Set<HealthCapability> = emptySet()

        /** **探针默认关**（⚠ 发布态不发探针命令）。 */
        const val PROBE_ENABLED_DEFAULT: Boolean = false

        /** 探针的**外层兜底**比探针自己的预算多给多少（毫秒）。 */
        const val PROBE_GUARD_MS: Long = 5_000L

        /** 一秒 = 1000 毫秒。 */
        private const val MILLIS_PER_SECOND: Long = 1_000L

        /** 一分钟 = 60 秒（时区偏移：分钟 ⇄ 秒）。 */
        private const val SECONDS_PER_MINUTE: Int = 60
    }
}

/**
 * **当前本地时区偏移**（分钟）—— **只在驱动边缘**读系统默认时区。
 *
 * ⚠⚠ **解析层 / 会话层绝不调它**（那里只收注入好的 `Int`）——
 * 系统默认时区会随机器 / 跑批时刻变 ⇒ 归属日会飘 ⇒ 落库会飘。
 */
private fun defaultZoneOffsetMinutes(epochMs: Long): Int =
    (TimeZone.getDefault().getOffset(epochMs) / 60_000L).toInt()
