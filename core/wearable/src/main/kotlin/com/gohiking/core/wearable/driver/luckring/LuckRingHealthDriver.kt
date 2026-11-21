package com.gohiking.core.wearable.driver.luckring

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.ScannedEndpoint
import com.gohiking.core.wearable.driver.DeviceConnectionException
import com.gohiking.core.wearable.driver.DeviceSession
import com.gohiking.core.wearable.driver.DeviceTransport
import com.gohiking.core.wearable.driver.HealthDriver
import com.gohiking.core.wearable.driver.bt.BondedDeviceMeta
import com.gohiking.core.wearable.driver.ble.AndroidBleGattClient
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
 * 5. ⭐ **探针 P0**（GATT 目录 dump，**只读**）—— **必须在服务发现之后立刻跑**（见下）；
 * 6. **时间同步**（`cmd=SEND dt=104`）⇒ 成功 ⇒ `READY`；失败 ⇒ `SYNCING_CLOCK`（**不编时间戳**）；
 * 7. **设备信息**（`dt=2`）⇒ **拿到才算认领**（⚠ **共存档下拿不到只记 WARN**）；
 * 8. **探针剩余步**（P1..P10，若开启）—— 排在正式取数**之后**。
 *
 * ## ⭐⭐ 为什么探针 P0 必须**前移**（**本轮设计的核心**）
 *
 * ⚠ 官方 App 与我们的 App **可能同时连着这只戒指** ⇒ ⇒ 官方 App 若抢走 `dt=2` 的应答
 * ⇒ ⇒ 我们**认领失败** ⇒ ⇒ **永远跑不到探针** ⇒ ⇒ **测不出「能不能连上」**
 * ⇒ ⇒ 所以 **P0（GATT 目录 dump，只读）必须排在 `dt=2` 之前**。
 *
 * ## ⚠ 连接期诊断日志（**真机一次就看清**）
 *
 * tag 统一用 **`wearable.luckring.diag`** ⇒ 打这些：
 *
 * - **适配器状态**（`READY` / `ADAPTER_OFF` / `NO_PERMISSION`）与**目标地址**；
 * - **GATT 连接结果**（成功 / 失败 + **耗时**）；
 * - **服务目录摘要**（每个 service 的 UUID + 每个 characteristic 的 UUID + properties 十六进制）
 *   —— ⚠ **即使后续步骤失败也要打**；
 * - **认领结论**（拿到 / 没拿到 F618 / `dt=2` 失败）。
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
 *   ⚠ **生效口径**：本参数**为 true ⇒ 开**；**否则读运行时开关**（`gohiking_luckring_probe`）
 *   ⇒ ⇒ **开关没设 ⇒ 关** ⇒ **行为与今天一致**。
 * @property runMode **运行模式**（⚠ `null` = 读运行时开关 `gohiking_luckring_mode`；兜底 `EXCLUSIVE`）。
 * @property scanSource **扫描来源**（**可注入** ⇒ 单测能换掉 Android 依赖；
 *   ⚠ 默认实现 = 走 [LuckRingScanner]（**只广播、零 GATT 连接**））。
 */
class LuckRingHealthDriver(
    private val context: Context,
    private val deadline: ProtocolDeadline,
    private val sleepSink: SleepNightSink,
    private val clock: () -> Long = System::currentTimeMillis,
    private val tzOffsetMinutesProvider: () -> Int = { defaultZoneOffsetMinutes(clock()) },
    private val probeEnabled: Boolean = PROBE_ENABLED_DEFAULT,
    private val runMode: LuckRingRunMode? = null,
    private val scanSource: suspend (Long) -> List<LuckRingScanCandidate> = { timeoutMs ->
        LuckRingScanner(context, deadline).scan(timeoutMs)
    },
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
     * **LuckRing 支持 BLE 扫描发现**（= `true`）。
     *
     * ## 为什么是 `true`
     *
     * ⚠ 这只戒指**无法被系统蓝牙配对**（真机实测）⇒ ⇒ 而设备列表**只读** `adapter.bondedDevices`
     * ⇒ ⇒ **永远看不到它** ⇒ ⇒ 必须有**第二条发现来源**：**BLE 扫描**
     * （⚠ 官方 App 走的正是「**扫描 → 连接**」这条路 ⇒ ⇒ 它能发现未配对的设备）。
     *
     * ⚠ **判据留在厂商包**（[LuckRingScanFilter]）⇒ ⇒ 编排层只拿统一类型
     * （[com.gohiking.core.wearable.domain.ScannedEndpoint]）。
     */
    override val supportsScanning: Boolean get() = true

    /**
     * **扫一轮**（**只广播、零 GATT 连接** ⇒ ⇒ **绝不**发任何协议命令）。
     *
     * ## ⚠ 硬要求
     *
     * 1. ⚠ **只收广播** —— 一条 GATT 连接都不发起（扫描与连接**互斥**，见下）；
     * 2. ⚠ **时长用传入的 [timeoutMs]**（注册表给 **12 000 ms** = 厂商的扫描超时）
     *    ⇒ ⇒ **不写死** 150 s / 30 s 那种旧坑；
     * 3. ⚠ **超时走 [ProtocolDeadline.within]**（自有守护定时线程）⇒ **禁用**协程 `withTimeout`
     *    （仓库红线 `F-WEAR-50` / `F-WEAR-64`：全局 `DefaultExecutor` 真机被卡过 342.9 s）；
     * 4. ⚠ **扫不到 ⇒ 返回空列表**（⚠ **不抛异常**）：没权限 / 蓝牙关着 / 没广播 **全都是空列表 + 日志**
     *    （⚠ Android 12+ 缺 `BLUETOOTH_SCAN` ⇒ 扫描器直接返回空 ⇒ 这里照常返回空列表）；
     * 5. ⚠ **不做任何身份判定**（广播名 / `customerId` 一律**不作身份**）——
     *    映射只透传字段（见 [LuckRingScanMapping.toEndpoint]）。
     *
     * ## ⚠ 扫描与连接**互斥**
     *
     * ⚠ **连接进行中 ⇒ 直接返回空列表**（**不得**在连接中发起扫描 ⇒ BLE 扫描与 GATT 连接互相拖累）
     * ⇒ ⇒ 由实例级标志 [connecting] 保证（⚠ **不是**进程级全局变量）。
     *
     * ⚠ 反向（**扫描中来了连接**）由**调用方**串行化（注册表的纪律：「扫描与连接互斥（同一时刻只做一件）」
     * ⇒ [com.gohiking.core.wearable.driver.HealthDriverRegistry.discoverScanned] 的 KDoc 已写明
     * 「**调用方必须守**」）⇒ ⇒ 本驱动**只记一条 WARN 日志**，**绝不**因此让连接失败。
     *
     * @param timeoutMs 扫描时长（毫秒；注册表默认 **12 000**）。
     * @return 扫到的端点（**空列表** = 没扫到 / 没权限）。
     */
    override suspend fun scanNearby(timeoutMs: Long): List<ScannedEndpoint> {
        // ⚠⚠ **连接进行中 ⇒ 直接返回空**（不得在连接中发起扫描）
        if (connecting.get()) {
            Timber.w("%s 扫描跳过：连接进行中 ⇒ 返回空列表", DIAG_TAG)
            return emptyList()
        }
        // ⚠ **同一时刻只允许一轮扫描**（并发调用 ⇒ 后来的直接返回空）
        if (!scanning.compareAndSet(false, true)) {
            Timber.w("%s 扫描跳过：已有扫描在跑 ⇒ 返回空列表", DIAG_TAG)
            return emptyList()
        }
        try {
            // ⚠ 反向互斥：扫描在跑时来了连接 ⇒ **只记日志**（不阻断连接）
            if (connecting.get()) {
                Timber.w("%s 扫描与连接重叠（调用方应串行化）⇒ 继续", DIAG_TAG)
            }
            return LuckRingScanMapping.scanToEndpoints(timeoutMs, scanSource)
        } finally {
            // ⚠⚠ **绝不能漏停** ⇒ 标志一定要复位（否则扫描会被永久禁用）
            scanning.set(false)
        }
    }

    /**
     * **连接进行中**（**扫描与连接互斥**用；**实例级** ⇒ 不引入全局可变状态）。
     *
     * ⚠ 由 [connect] 在**进入时置位**、**退出时复位**（`finally` ⇒ 失败也会复位）。
     */
    private val connecting: AtomicBoolean = AtomicBoolean(false)

    /**
     * **扫描进行中**（**扫描与连接互斥** + **防并发扫描**用；**实例级**）。
     *
     * ⚠ 由 [scanNearby] 用 CAS 抢占、`finally` 复位。
     */
    private val scanning: AtomicBoolean = AtomicBoolean(false)

    /**
     * 连接并建立会话（**认领本设备**）。
     *
     * ⚠ **只包一层互斥标志**（[connecting]）⇒ ⇒ 真正的逻辑在 [connectInternal]（**正文一字未改**）。
     *
     * @throws DeviceConnectionException 连接失败（带 [DeviceReason]，文案由 UI 层映射）。
     */
    override suspend fun connect(device: HealthDevice): DeviceSession {
        // ⚠⚠ **扫描与连接互斥**：连接期间**不得**发起扫描
        connecting.set(true)
        try {
            return connectInternal(device)
        } finally {
            // ⚠ **失败也要复位**（否则扫描会被永久禁用 ⇒ 用户再也扫不到设备）
            connecting.set(false)
        }
    }

    /**
     * **连接并建立会话**的正文（**认领本设备**）。
     *
     * ⚠ 与 [connect] 分开只是为了把**互斥标志**包在外面（⇒ 正文保持原样 ⇒ 少一处 diff）。
     *
     * @throws DeviceConnectionException 连接失败（带 [DeviceReason]，文案由 UI 层映射）。
     */
    private suspend fun connectInternal(device: HealthDevice): DeviceSession {
        val address = device.identity?.address
            ?: throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "设备没有地址")

        // ⚠⚠ **运行时开关**（每次连接都重读 ⇒ 改了开关**下次连接就生效** ⇒ 不用重编 APK）
        val flags = LuckRingRuntimeFlags.from(context)
        val mode = runMode ?: flags.runMode
        // ⚠ **探针生效口径**：构造参数为 true ⇒ 开；**否则读运行时开关** ⇒ 默认（没设）⇒ 关
        val probeOn = probeEnabled || flags.probeEnabled
        Timber.i(
            "%s 目标地址=%s 运行模式=%s 探针=%s",
            DIAG_TAG,
            address,
            mode.name,
            probeOn.toString(),
        )

        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: run {
                Timber.w("%s 适配器=无 ⇒ 判 UNSUPPORTED", DIAG_TAG)
                throw DeviceConnectionException(DeviceReason.UNSUPPORTED, "没有蓝牙适配器")
            }
        checkAdapterReady(adapter, address)

        val bluetoothDevice = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            Timber.w("%s 目标地址=%s 蓝牙地址非法 ⇒ 判 NOT_PAIRED", DIAG_TAG, address)
            throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "蓝牙地址非法")
        }

        val client = AndroidBleGattClient(context, bluetoothDevice, deadline)
        val connectStartedNs = System.nanoTime()
        val connected = client.connect()
        val connectElapsedMs = (System.nanoTime() - connectStartedNs) / 1_000_000L
        if (!connected) {
            Timber.w(
                "%s GATT 连接=失败 耗时=%d ms 地址=%s",
                DIAG_TAG,
                connectElapsedMs,
                address,
            )
            client.close()
            // ⚠ **连不上 ⇒ 「设备没在工作」**（**不是**「不是我的设备」—— 那会让注册表换驱动）
            throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "GATT 连接失败")
        }
        Timber.i(
            "%s GATT 连接=成功 耗时=%d ms 地址=%s",
            DIAG_TAG,
            connectElapsedMs,
            address,
        )

        val catalog = client.catalog
        // ⚠⚠ **服务目录摘要**（**即使后面失败也要打** ⇒ 真机一眼看清「服务在不在、特征长什么样」）
        dumpServiceCatalog(catalog)
        if (catalog == null || !LuckRingGattDiscovery.hasLuckRingService(catalog)) {
            Timber.w("%s 认领结论=没拿到 F618 服务 ⇒ 判 UNSUPPORTED", DIAG_TAG)
            client.close()
            // ⚠⚠⚠ **硬红线**：必须报 UNSUPPORTED ⇒ 注册表**继续试下一个驱动**
            //   （报成别的 ⇒ 整个 GATT 组被中止 ⇒ JRing / LuckRing 谁都轮不到）
            throw DeviceConnectionException(DeviceReason.UNSUPPORTED, "设备没有 LuckRing 服务")
        }
        Timber.i("%s 认领结论=拿到 F618 服务", DIAG_TAG)

        val notifyCharacteristic = LuckRingGattDiscovery.selectNotifyCharacteristic(catalog)
        val writeCandidates = LuckRingGattDiscovery.selectWriteCandidates(catalog)
        if (notifyCharacteristic == null || writeCandidates.isEmpty()) {
            Timber.w("%s 认领结论=没有 LuckRing 读写特征 ⇒ 判 UNSUPPORTED", DIAG_TAG)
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
            runMode = mode,
        )

        // ⚠⚠ **先订阅、后发请求**（通知流是 `replay = 0` 的热流 ⇒ 晚订阅丢帧）
        if (!client.subscribe(notifySpec)) {
            link.close()
            throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "订阅通知失败")
        }

        val nowMs = clock()
        val tzOffsetMinutes = tzOffsetMinutesProvider()

        // ⭐⭐ **探针 P0（GATT 目录 dump，只读）—— 服务发现之后立刻跑**
        //   ⚠⚠ **不能排在 `dt=2` 之后**：官方 App 抢走 `dt=2` 的应答 ⇒ 我们认领失败
        //   ⇒ ⇒ 永远跑不到探针 ⇒ ⇒ 测不出「能不能连上」。
        val probeRunner = if (probeOn) {
            LuckRingProbeRunner(
                link = link,
                sourceFrames = client.notifications(notifySpec),
                catalog = catalog,
                deadline = deadline,
                epochSeconds = nowMs / MILLIS_PER_SECOND,
                zoneOffsetSeconds = tzOffsetMinutes * SECONDS_PER_MINUTE,
                runMode = mode,
            )
        } else {
            Timber.i("%s 开关=关 ⇒ 不跑", LuckRingProbe.LOG_TAG)
            null
        }
        probeRunner?.let { runner -> runProbeCatalogDump(runner) }

        // ⚠ **时间同步**（9 字节：epoch 秒 + **必填**时区偏移秒 + 格式位）
        //   ⚠⚠ **注意**：ACK 等不到（20 s）⇒ 独占档链路层会**强制断连** ⇒ ⇒ 下面的设备信息请求
        //   必然失败 ⇒ 连接报 [DeviceReason.DEVICE_NOT_POWERED]（**链路已经死了**）；
        //   ⇒ [DeviceConnectionState.SYNCING_CLOCK] 走的是「设备**拒收**了时间同步
        //   （回了 ACK 但应答码不是成功）而链路还活着」那条路。
        //   ⚠⚠ **共存档 ACK 超时不断连** ⇒ ⇒ 下面的 `dt=2` 仍有机会拿到回包。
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
            if (mode.isCoexistence) {
                // ⚠⚠ **共存档**：官方 App 可能抢走了 `dt=2` 的应答 ⇒ **不能**据此判定「不是我们的设备」
                //   ⇒ ⇒ **只记 WARN 并继续建会话**（下个周期再试）。
                Timber.w(
                    "%s 认领结论=dt=2 无回包 ⇒ 共存档只记 WARN 并继续建会话（疑似官方 App 抢走应答）",
                    DIAG_TAG,
                )
            } else {
                Timber.w("%s 认领结论=dt=2 无回包 ⇒ 独占档判「设备没在工作」", DIAG_TAG)
                link.close()
                // ⚠ 连上了但设备**不回** ⇒ 「设备没在工作」（**不是**「不是我的设备」）
                throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "已连接但设备信息没有回包")
            }
        } else {
            Timber.i("%s 认领结论=拿到 dt=2 设备信息", DIAG_TAG)
            val parsedInfo = parseDeviceInfo(deviceInfo)
            Timber.i(
                "wearable.luckring 设备信息：版本=%s",
                parsedInfo?.versionString ?: "（布局对不上）",
            )
        }

        // ⚠ **能力声明**：**本轮不声明任何能力**（还没在真机验证过 ⇒ 不谎报）
        val connectedDevice = device.copy(
            capabilities = VERIFIED_CAPABILITIES,
            connection = connectionState,
        )

        // ⚠ **探针剩余步（P1..P10）排在正式取数之后**（正式取数 = 上面的设备信息请求）
        probeRunner?.let { runner -> runProbeCommands(runner) }

        return LuckRingHealthSession(
            device = connectedDevice,
            link = link,
            tzOffsetMinutes = tzOffsetMinutes,
            sleepSink = sleepSink,
            deviceClockTrusted = clockSynced,
            clock = clock,
            runMode = mode,
        )
    }

    /**
     * ⭐⭐ **探针第一段：P0（GATT 目录 dump，只读）**。
     *
     * ⚠ **服务发现之后立刻跑**（见类注释「为什么探针 P0 必须前移」）。
     *
     * @param runner 探针执行器（第二段复用同一个实例）。
     * @return 目录里**有没有** F618 服务。
     */
    internal fun runProbeCatalogDump(runner: LuckRingProbeRunner): Boolean {
        if (!probeCatalogDumped.compareAndSet(false, true)) {
            Timber.i("%s P0 目录转储本实例已经跑过 ⇒ 不再跑", LuckRingProbe.LOG_TAG)
            return false
        }
        val hasService = runner.dumpGattCatalog()
        Timber.i(
            "%s P0 目录转储完成 ⇒ 有 F618=%s",
            LuckRingProbe.LOG_TAG,
            hasService.toString(),
        )
        return hasService
    }

    /**
     * ⭐⭐ **探针第二段：P1..P10**（开关 + 「每个实例一次」标志 + 「全无回包就复位」都在这里）。
     *
     * ⚠ **全无回包 ⇒ 复位「跑过」标志** ⇒ **下次连接再试**
     * （一次失败不能让探针永久失效 —— 设备可能只是没醒）。
     *
     * @param runner 探针执行器（第一段已跑过 P0）。
     * @return 探针报告（**没跑** ⇒ `null`）。
     */
    internal suspend fun runProbeCommands(runner: LuckRingProbeRunner): LuckRingProbeReport? {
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
                runner.runCommands()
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
     * ⭐⭐ **探针 P0 跑过了没**（**实例级**原子布尔 ⇒ 并发连接也只跑一次）。
     *
     * ⚠ **实例级**（**不是** companion 里的进程级全局变量）⇒ 单测之间不互相漏状态。
     */
    private val probeCatalogDumped: AtomicBoolean = AtomicBoolean(false)

    /**
     * ⭐⭐ **探针 P1..P10 跑过了没**（**实例级**原子布尔 ⇒ 并发连接也只跑一次）。
     *
     * ⚠ **实例级**（**不是** companion 里的进程级全局变量）⇒ 单测之间不互相漏状态。
     */
    private val probeRan: AtomicBoolean = AtomicBoolean(false)

    /**
     * **服务目录摘要**（**每个** service + **每个** characteristic）。
     *
     * ⚠⚠ **即使后续步骤失败也要打** ⇒ 真机一次就能看清「服务在不在、特征长什么样」。
     */
    private fun dumpServiceCatalog(catalog: BleGattServiceCatalog?) {
        if (catalog == null) {
            Timber.w("%s 服务目录=空（服务发现没拿到目录）", DIAG_TAG)
            return
        }
        Timber.i("%s 服务目录：服务数=%d", DIAG_TAG, catalog.services.size)
        for (service in catalog.services) {
            Timber.i(
                "%s 服务 svc=%s 特征数=%d",
                DIAG_TAG,
                service.uuid,
                service.characteristics.size,
            )
            for (characteristic in service.characteristics) {
                Timber.i(
                    "%s 特征 svc=%s char=%s props=%d(0x%s)",
                    DIAG_TAG,
                    service.uuid,
                    characteristic.uuid,
                    characteristic.properties,
                    characteristic.properties.toString(16),
                )
            }
        }
    }

    /**
     * 连接前置条件（蓝牙开着吗？权限在吗？）。
     *
     * @param adapter 蓝牙适配器。
     * @param address 目标地址（**只进诊断日志**）。
     * @throws DeviceConnectionException 带可解释的原因（UI 显示原因而不是「连接失败」）。
     */
    @SuppressLint("MissingPermission")
    private fun checkAdapterReady(adapter: BluetoothAdapter, address: String) {
        try {
            if (!adapter.isEnabled) {
                Timber.w("%s 适配器=ADAPTER_OFF 地址=%s", DIAG_TAG, address)
                throw DeviceConnectionException(DeviceReason.ADAPTER_OFF, "蓝牙未开启")
            }
        } catch (e: SecurityException) {
            Timber.w("%s 适配器=NO_PERMISSION 地址=%s", DIAG_TAG, address)
            throw DeviceConnectionException(DeviceReason.PERMISSION_MISSING, "蓝牙权限缺失")
        }
        Timber.i("%s 适配器=READY 地址=%s", DIAG_TAG, address)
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

        /** **诊断日志的 tag**（连接期诊断**一律**走这一个 ⇒ 一条 `adb logcat` 全捞）。 */
        const val DIAG_TAG: String = "wearable.luckring.diag"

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
