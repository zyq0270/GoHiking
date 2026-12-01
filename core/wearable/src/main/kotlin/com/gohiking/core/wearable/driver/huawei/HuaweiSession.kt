package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.driver.DeviceCredential
import com.gohiking.core.wearable.driver.DeviceSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.io.File
import java.security.SecureRandom

/**
 * **华为会话**（[DeviceSession] 实现）。
 *
 * ## ⚠ 已知与未知的边界
 *
 * | 项 | 状态 |
 * |---|---|
 * | RFCOMM 连接 / HiChain3 握手 / 加密通道 | ✅ 已打通 |
 * | **业务数据通道的解密** | ✅ **已打通**（真机实测的加密帧能解开 ⇒ 见 [decryptIfNeeded]） |
 * | **业务命令的语义** | ❌ **未确证**（载荷解开了，但**结构还没摸清**）⇒ **不产出猜出来的样本** |
 * | **开测量** | ❌ 没有确证过的命令 ⇒ `startMeasurement` 一律返回 `false` |
 *
 * ⚠ **PRD 红线：数据不编造** ⇒ 解析到**未知**命令时**只记一条日志**（命令字 + 长度，
 * **不含载荷内容**），**不产出样本**。
 *
 * ## ⚠ 断链信号（`linkLost`）—— 审查修复
 *
 * 原实现是 `emptyFlow()`（理由：通道接口「没有断链信号」）⇒ **断链永远不会触发上层重连**：
 * 读帧抛 `IOException` 被折成「没有响应」⇒ `refreshSnapshot` 拿空 ⇒ 上层一直以为
 * 「设备没数据」，界面停在「已连接」而数据不再更新。
 *
 * ⇒ 现在：`samples()` 在**读帧失败（通道关闭）**时向 [linkLost] 发一个事件；
 *   [HealthDriver] 的消费者（`HealthRepositoryImpl.watchLinkLost`）据此走退避重连。
 *   ⚠ 只发「通道真的结束」——「暂时没有帧」仍走 `null` 分支（**不误报断链**）。
 */
class HuaweiSession(
    override var device: HealthDevice,
    override val vendorId: String = HuaweiHealthDriver.VENDOR_ID,
    private val channel: HuaweiChannel,
    private val keys: HuaweiSessionKeys,
    /**
     * **本次新签发的长期凭据**（首配 step3 产出的 authCode）⇒ **编排层负责持久化**。
     *
     * ⚠ 只有**跑过首配**才有（重连用的是旧凭据 ⇒ 没有新的可存 ⇒ null）。
     */
    override val issuedCredential: DeviceCredential? = null,
    /**
     * **协议级截止时间**（PRD `F-WEAR-50`）。
     *
     * ⚠⚠ **默认不用协程的 `withTimeout`** —— 它把定时任务挂在**全局唯一**的
     * `kotlinx.coroutines.DefaultExecutor` 线程上 ⇒ 那根线程被第三方 SDK 卡住时
     * （真机实测 342.9 s）**全 App 的超时一起失效** ⇒ 协议截止时间必须**自带定时线程**。
     *
     * ⚠ **可注入** ⇒ 单测能换成**虚拟时钟**实现（既有虚拟时钟测试因此不用改成真实时间）。
     */
    private val deadline: HuaweiDeadline = HuaweiDeadline.Default,
    /**
     * **墙钟**（纳秒）。
     *
     * ⚠ **可注入** ⇒ 单测能把墙钟「跳 10 分钟」来验证**墙钟预算自检**（不依赖定时器）。
     */
    private val nowNs: () -> Long = System::nanoTime,
    /**
     * **当前墙钟时刻**（**毫秒**；unix 纪元）—— 只给**探针的「时间区间」**用。
     *
     * ⚠⚠ **不能**用 [nowNs]（那是 `nanoTime`，**不是 unix 纪元**）
     * ⇒ ⇒ 单测可注入（⇒ 区间可钉死）。
     */
    private val nowEpochMillis: () -> Long = System::currentTimeMillis,
    /**
     * **周期刷新**（[refreshSnapshot]）单步等回包的超时（毫秒）。
     *
     * ⚠ **可注入** ⇒ 单测能用**很短**的超时（表一条都不回时不必等 8 s）。
     */
    private val refreshResponseTimeoutMs: Long = FETCH_RESPONSE_TIMEOUT_MS,
    /**
     * **周期刷新**整轮的时限（毫秒）—— **截止时间 + 墙钟预算**都用它。
     *
     * ⚠ **可注入** ⇒ 单测能断言「单轮有界」。
     */
    private val refreshTotalBudgetMs: Long = REFRESH_TOTAL_BUDGET_MS,
    /**
     * **文件传输的落盘目录**（睡眠文件等**原始字节**落在这里）。
     *
     * ⚠ **null = 不落盘**（只进日志）⇒ 单测默认走这条（**不写用户的磁盘**）。
     * ⚠ 落的是**原始字节**（**一个字节都不改**）⇒ 要跟官方 App 的
     *   `CoreSleepLog/sleep_state.bin` **逐字节对拍**（⇒ 不能有任何转换）。
     */
    private val fileOutputDir: File? = null,
    /**
     * ⭐⭐ **「文件名命令」（`0x0A01`）要不要发** —— **默认 = 关**。
     *
     * ## ⚠⚠ **为什么默认关**（2026-11-20 官方时序二次核验）
     *
     * - 官方**睡眠路径**的真实时序是
     *   **`0x0A02` → `0x0A03` → `0x0A04` → `0x0A05` → `0x0A06`**
     *   （**文件名在 `0x0A03` 的载荷里给**）⇒ ⇒ **官方睡眠路径不发 `0x0A01`**；
     * - ⇒ 多发一条**表侧不认的命令** ⇒ **可能打断维护态**
     *   （表可能回错误码、或干脆忽略并让后续 `0x0A03` 失效）
     *   ⇒ ⇒ **正式流程必须最贴近官方睡眠路径** ⇒ ⇒ **默认关**。
     *
     * ## ⚠ **可注入** ⇒ 三种用法
     *
     * 1. **单测**：构造时传 `fileNameCommandEnabled = true` ⇒ 断言「开」那条流程；
     * 2. **真机**：运行时 [setFileNameCommandEnabled] ⇒ **不用改代码就能切**；
     * 3. **改默认值**：[HuaweiFileTransfer.FILE_NAME_COMMAND_ENABLED_DEFAULT] 一行。
     *
     * ⚠ **开** = 上一版行为（`0x0A02` → `0x0A01` → `0x0A03` → …）⇒ **完整保留**。
     */
    private var fileNameCommandEnabled: Boolean = HuaweiFileTransfer.FILE_NAME_COMMAND_ENABLED_DEFAULT,
    /**
     * ⭐⭐ **生产取文件走哪一族命令** —— **默认 = service 10**（⚠ **service 44 未确证**）。
     *
     * ## ⚠⚠ **审查修复：SPC-1-01 / SPC-1-02**
     *
     * - 官方 `nic.java:64-76`：**哪条路生效由表的 `configureSupportCoreSleepNewFile` 决定**
     *   ⇒ ⇒ 表侧 `0x0131` 回包 TLV `0x02` 的 **bit1** 为真 ⇒ ⇒ 生产**该走 service 44**；
     * - ⇒ ⇒ 原来这个位**只用来放宽探针触发** ⇒ ⇒ **生产仍在走老路**
     *   ⇒ ⇒ 探针结论**没有回灌生产的通路** ⇒ ⇒ 这里把「哪一族」**显式化**；
     * - ⚠ **默认仍是 service 10**（service 44 的线格式**未确证** ⇒ ⇒ **未确证 ⇒ 默认走
     *   service 10** ⇒ ⇒ 不把未确证的口径当默认）。
     *
     * ⚠ **可注入** ⇒ 单测能钉住两条分支；⚠ **运行时可切**
     * （[setFileProtocolFamily] ⇒ 真机不用改代码就能切）。
     */
    private var fileProtocolFamily: HuaweiFileTransfer.HuaweiFileProtocolFamily =
        HuaweiFileTransfer.DEFAULT_FILE_PROTOCOL_FAMILY,
) : DeviceSession {

    /**
     * **通道独占锁**（**协程锁**，不是 `synchronized`）。
     *
     * ## ⚠⚠ 为什么必须有它（PRD `F-WEAR-48` ④ / 案卷 §3.22 O1）
     *
     * 样本流（[samples]）与取数（`0x070A` / `0x070B`）**共用同一条帧队列**
     * ⇒ 一旦「有订阅者」时发起取数 ⇒ **回包可能被 `samples()` 先领走**
     * ⇒ `awaitResponseOrNull()` **永远等不到** ⇒ 又是一个「等一个永远不来的帧」。
     *
     * ⇒ **取数 / 收尾整轮持有**（发命令 → 等回包 → 解析，全程不让别人碰帧）
     * ⇒ **样本流每读一帧取一次**（不长时间霸占，但取数期间读不到帧）。
     *
     * ⚠ **`Mutex` 是挂起的** ⇒ 等待锁时**不阻塞调度器线程**（`synchronized` 会）。
     * ⚠ **异常路径也会释放**（`withLock` 内部是 `try/finally`）。
     */
    private val frameLock = Mutex()

    /**
     * **取数水位线**：上次**已经取到**的最新块的**起始秒**（表侧给的）。
     *
     * ⚠ **跨会话不保留**（重连 / 进程重启 ⇒ 从零开始）⇒ 因为表侧的环形缓冲会滚动
     *   ⇒ 旧水位线在新会话里可能指向一块**已经被冲掉**的数据 ⇒ 宁可重拉
     *   （落库层有去重键 ⇒ 重拉不会把库撑大）。
     */
    private var lastFetchedBlockStartSeconds: Long? = null

    /**
     * **取数水位线（记录级）**：上次已产出的**最新一条分钟记录**的时刻（毫秒；表侧时钟）。
     *
     * ⚠ **为什么还要这一条**：分钟块是 **48 分钟**的窗口 ⇒ 最新那块**永远是「半块」**
     *   （表侧只报已经过去的那几分钟）⇒ 下一轮刷新时，那一块的**后半段是「新数据」**
     *   ⇒ 只按「块起始秒」判水位线 ⇒ **这半块的新数据会被整个丢掉** ⇒
     *   ⇒ 「这块有没有新东西」必须落到**记录级**。
     */
    private var lastFetchedRecordTimeMs: Long? = null

    /**
     * 这次会话里**表侧真的回过包**的命令（⇒ 用它判断「设备确实支持这一项」）。
     *
     * ⚠ 华为的 `0x0103` 能力位图**需要官方的 commandId 顺序表**才有意义，
     * 而那张表**我们没有**（`HuaweiCapabilityMap` 的 KDoc 明确写了「绝不编造顺序表」）
     * ⇒ ⇒ 改为**经验判定**：**我们真的跟它要到了东西**，就说明它支持这一项。
     * ⇒ 这是「**验证过**」而不是「**声称支持**」—— 但它是**真的**（不许谎报能力，PRD 红线）。
     */
    private val respondedCommands = mutableSetOf<Int>()

    /** 拉到的分钟块里**真的有值**的能力（心率 / 血氧 / 步数）。 */
    private val pulledCapabilities = mutableSetOf<HealthCapability>()

    /**
     * **`0x0107`（设备信息）解析出来的内容**（型号 / 固件版本 / 序列号 / MAC）。
     *
     * ⚠ **null = 没读到**（表息屏 ⇒ 不回包；或解析不出来）⇒ 界面显示「未读取到」，
     *   **绝不**显示猜出来的型号（PRD 红线）。
     */
    private var parsedDeviceInfo: HuaweiDeviceInfo? = null

    /**
     * 本次会话读到的**设备信息**（`0x0107` 的解析结果）。
     *
     * @return 设备信息；**没读到 ⇒ null**。
     */
    fun deviceInfo(): HuaweiDeviceInfo? = parsedDeviceInfo

    /**
     * **本次会话的步数累计值**（表侧报的是「**每分钟**走了多少步」⇒ 这里累加成累计值）。
     *
     * ⚠ **为什么要累加** —— 仲裁层把步数当**累计量**（`MetricClass.STEPS.isCumulative`），
     * 窗口值由 `SUM_DELTA`（相邻两点之差）算出 ⇒ **要求源报累计值**。
     * ⇒ 表侧（增量）与手机侧（累计）**口径不同** ⇒ 必须在本层统一成累计值，
     * 否则 115−84 会被当成增量 31（**完全错**）。
     *
     * ⚠ **跨会话不延续**（进程重启 ⇒ 从本次第一条重新累加）⇒ 与手机侧计数器**原点不同**
     * —— 两者是**不同的源**、各自独立（`SUM_DELTA` 的基线按 (指标 × 源) 分开挂 ⇒ 互不污染）。
     */
    private var stepCumulative: Double = 0.0

    /**
     * **本次会话的活动距离累计值**（米）—— 表侧报「这一分钟走了多远」⇒ 这里累加。
     *
     * ⚠ 单位 = **米**（真机 8760 样本：`distance / steps` 中位数 **0.72** ⇒ 典型步幅 ⇒ 不是厘米）。
     */
    private var distanceCumulative: Double = 0.0

    /**
     * **本次会话的活动卡路里累计值**（**千卡 kcal**）—— 表侧报「这一分钟烧了多少」。
     *
     * ⚠ 表侧原始值是「**小卡**」（cal）⇒ 这里 **÷1000** 才是千卡
     * （真机实证：`6000` 小卡 ÷ `115` 步 = **0.052 kcal/步**，典型步行值 0.04~0.08）。
     */
    private var caloriesCumulative: Double = 0.0

    /**
     * 本次会话**验证过**的能力（= 我们真的从这台设备取到了东西）。
     *
     * - [HealthCapability.DEVICE_INFO] ⇒ `0x0107`（设备信息）回过包；
     * - [HealthCapability.BATTERY] ⇒ `0x0108`（电量）回过包；
     * - [HealthCapability.HEART_RATE] / [HealthCapability.SPO2] ⇒ 分钟块里**真的有**这两项的值；
     * - [HealthCapability.STEPS] / [HealthCapability.DISTANCE] / [HealthCapability.CALORIES]
     *   ⇒ 分钟块里**真的有**这三项的值（PRD `F-WEAR-46/47`）。
     */
    fun verifiedCapabilities(): Set<HealthCapability> = buildSet {
        if (HuaweiBusinessCommand.COMMAND_DEVICE_INFO in respondedCommands) {
            add(HealthCapability.DEVICE_INFO)
        }
        if (HuaweiBusinessCommand.COMMAND_BATTERY in respondedCommands) {
            add(HealthCapability.BATTERY)
        }
        addAll(pulledCapabilities)
    }

    /**
     * 把**验证过的**能力发布到 [device] 上（⇒ 界面「可用指标」不再显示「不知道支持哪些」）。
     *
     * ⚠ 只在**真的验证过**时写 ⇒ **绝不谎报能力**（PRD 红线）。
     */
    fun publishVerifiedCapabilities() {
        val capabilities = verifiedCapabilities()
        if (capabilities.isEmpty()) return
        if (device.capabilities == capabilities) return
        device = device.copy(capabilities = capabilities)
        Timber.i("wearable.huawei.cap 验证到的能力 = %s", capabilities)
    }

    // ------------------------------------------------------------------ 能力位图探针

    /**
     * **能力位图探针**（`0x0103`）：问一次能力 ⇒ 返回**解密后的响应载荷**。
     *
     * @param entries 要问的 service + commandId 列表。
     * @return 响应载荷（TLV 字节）；**null** = 表侧没回包 / 解不开 / 超时。
     *
     * ⚠ **只读查询**（不改变表侧状态）⇒ 可以在连接完成后安全地发。
     *
     * ⚠⚠ **调用方必须已持有独占锁**（或不在取数期间调用）——
     *   它是「发命令 → 等回包」⇒ 与取数一样**会被样本流领走回包**。
     */
    suspend fun probeCapabilityBitmap(entries: List<HuaweiCapabilityQueryEntry>): ByteArray? {
        val payload = HuaweiBusinessCommand.capabilityQueryPayload(entries)
        sendCommand(HuaweiBusinessCommand.COMMAND_CAPABILITY_QUERY, payload)
        return awaitResponseOrNull(
            HuaweiBusinessCommand.COMMAND_CAPABILITY_QUERY,
            CAPABILITY_PROBE_TIMEOUT_MS,
            logTag = "cap",
        )
    }

    /**
     * **按官方顺序表查能力位图**（`0x0103`）⇒ **表侧自述的支持能力**。
     *
     * ## ⚠ 为什么必须发「**完整**的官方列表」
     *
     * 官方 App（`ckd.java:122`）对每个 service 发的是 `cot.b(z)` 里那条**完整**的
     * commandId 列表；表侧回的位图**按那条列表的下标排列**（`ckd.java:222`）。
     *
     * ⇒ **只发子集会让位图错位**（表侧仍按官方顺序回，我们却按下标读）
     * ⇒ ⇒ 这里**照抄官方完整列表**（[HuaweiCommandOrder.OFFICIAL]）⇒ 对齐有保证。
     *
     * ## 返回值
     *
     * `"svc.cmd"` → 是否支持（**下标对齐官方表**）。
     *
     * @param services 要问的 service（默认 [HuaweiCommandOrder.PRIMARY_SERVICES]
     *   = 系统 `1` + 健康 `7` + **维护 `10`（探针）**；**只问已确证可用的** ⇒ 不冒险问表侧可能拒的 service）。
     * @return 解析报告（含**位序对齐自检**）；**null** = 表侧没回包 / 解析不出。
     */
    suspend fun queryOfficialCapabilities(
        services: List<Int> = HuaweiCommandOrder.PRIMARY_SERVICES,
    ): HuaweiCapabilityMap.CapabilityReport? = frameLock.withLock {
        // ⚠⚠ **整轮独占通道**（探针也是「发命令 → 等回包」⇒ 同样会被订阅者领走回包）
        queryOfficialCapabilitiesRound(services)
    }

    /** 能力位图探针的**本体**（**调用方已持有独占锁**）。 */
    private suspend fun queryOfficialCapabilitiesRound(
        services: List<Int>,
    ): HuaweiCapabilityMap.CapabilityReport? {
        val report = probeCapabilityMapOf(services)
        if (report != null) return report
        // ⚠⚠ **安全网**：按「**不含探针**」的旧口径（`1` + `7`）再问一次
        //   ⇒ 万一表侧因为 service 10 **整包拒收**（仓库纪律：问多了表侧可能拒）
        //     ⇒ 我们**至少**还能拿到 system / health 的位图（**别把既有探针弄坏**）。
        val withoutProbe = services - HuaweiCommandOrder.SERVICE_MAINTENANCE
        if (withoutProbe != services) {
            Timber.w(
                "wearable.huawei.cap %s 无响应 ⇒ 先按「不含 service 10」的旧口径（%s）再问一次",
                services,
                withoutProbe,
            )
            val legacy = probeCapabilityMapOf(withoutProbe)
            if (legacy != null) return legacy
        }
        // ⚠ **第三轮：按官方那次实际问的 26 个 service 问**
        //   （条目区 = 291 字节 ⇒ 与官方抓包逐字节同长 ⇒ 最接近官方口径）
        Timber.w(
            "wearable.huawei.cap %s 无响应 ⇒ 改问官方那 %s 个 service",
            services,
            HuaweiCommandOrder.OFFICIAL_ASKED_SERVICES.size,
        )
        return probeCapabilityMapOf(HuaweiCommandOrder.OFFICIAL_ASKED_SERVICES)
    }

    /** 问一轮能力位图并解析（**null** = 无响应 / 解析不出）。 */
    private suspend fun probeCapabilityMapOf(
        services: List<Int>,
    ): HuaweiCapabilityMap.CapabilityReport? {
        // ⚠ **条目 = 官方顺序表里那一整条**（少发会让位图错位 ⇒ 绝不裁剪）
        val entries = HuaweiCommandOrder.capabilityEntries(services)
        if (entries.isEmpty()) return null
        val response = probeCapabilityBitmap(entries) ?: return null
        return HuaweiCapabilityMap.parseCapabilityReport(response, HuaweiCommandOrder.OFFICIAL)
    }

    /**
     * **把查到的官方能力位图**整理成**可读的日志**。
     *
     * ⚠ **只打日志，不发布到界面** —— 界面上的「可用指标」仍然只认
     * [verifiedCapabilities]（**我们真的取到了东西**）⇒ 绝不谎报能力（PRD 红线）。
     * 官方位图用来**交叉验证**：两边一致 ⇒ 强证据；不一致 ⇒ 记下来人工看。
     *
     * ## ⭐ 日志里为什么多出 `10.1` / `10.9` / `10.10`
     *
     * service 10 = **维护 / 文件传输**（睡眠数据走这条通道）⇒
     * **`10.10`（`configureMaintenanceGetData`）那一位 = 表侧放不放行文件下载**
     * ⇒ ⇒ 真机**一眼**就能看出「睡眠这条路通不通」。
     *
     * ⚠⚠ **只打日志**：**绝不**据此声明任何 [HealthCapability]
     * （还没拿到任何睡眠数据 ⇒ 声明就是谎报 ⇒ PRD 红线）。
     */
    fun describeOfficialCapabilities(report: HuaweiCapabilityMap.CapabilityReport): String {
        val caps = report.caps
        if (caps.isEmpty()) return "（空）"
        val supported = caps.filterValues { it }.keys.sorted()
        val keyOnes = listOf(
            "1.7", "1.8", "7.19", "7.23", "7.28", "7.36", "7.37",
            // ⚠ service 10 = 维护 / 文件传输（**探针**）⇒ `10.10` = 表侧放不放行文件下载
            "10.1", "10.9", "10.10",
        )
            .map { key -> "$key=${caps[key] == true}" }
            .joinToString(" ")
        return "支持 ${supported.size}/${caps.size} 项；关键位：$keyOnes" +
            "；位组数=${report.groups}；错位=${report.misaligned}"
    }

    /** 标准服务自己持续推 ⇒ **没有测量窗口概念** ⇒ `null`（D-87 ②）。 */
    override val measurementRenewalMs: Long? = null

    /**
     * 断链信号。
     *
     * ⚠ **简化实现**：通道接口目前**没有断链信号** ⇒ 空流（**断链不会触发上层重连**）。
     */
    /**
     * **断链信号**（审查修复）。
     *
     * ⚠ 只在「通道读取结束」（对端断开 / 本地关闭）时发出，**不因「暂时没有帧」触发** ——
     *   否则表息屏期间会被误判成断链、无限重连耗电。
     * ⚠ `extraBufferCapacity = 1`：只关心「有没有断过」，不需要排队；用 `tryEmit`
     *   ⇒ 读取协程绝不因为没人订阅而挂住。
     */
    private val linkLostEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    override val linkLost: Flow<Unit> = linkLostEvents.asSharedFlow()

    /**
     * 样本流：先发**连接阶段主动拉到的**样本，再持续读帧 → **解密** → 产出样本。
     *
     * ## ⚠ 为什么必须主动拉
     *
     * 华为手表的健康数据（心率 / 血氧 / 步数）**没有实时推送**：
     * 官方 App 是「**先查计数（`0x070A`）→ 再按块拉分钟数据（`0x070B`）**」。
     * ⇒ 只读帧永远等不到心率 ⇒ 连接成功了但界面全是「无数据」。
     *
     * ## ⚠ 拉取**不在**这个流里做
     *
     * 取数要**独占通道**（发命令 → 等回包）⇒ 若放在流的开头，它会**抢走**
     * 表侧主动推上来的帧（也可能抢走别的命令的响应）⇒
     * ⇒ 取数在**连接阶段**（[HuaweiHealthDriver.connect]）与**周期刷新**
     * （[refreshSnapshot]）里做，结果放进 [pendingSamples] 缓冲，**订阅时发出去**。
     *
     * ## ⚠⚠ 读帧**必须独占**（PRD `F-WEAR-48` ④ / 案卷 §3.22 O1）
     *
     * 样本流与取数**共用同一条帧队列** ⇒ 若两者同时在读 ⇒ **回包会被订阅者领走**
     * ⇒ 取数永远等不到 ⇒ 挂死。
     * ⇒ 这里**每读一帧**取一次 [frameLock]（取数期间读不到帧 ⇒ 回包一定是取数自己的）。
     *
     * ⚠⚠ **读帧绝不「占着锁去等」**：表息屏时业务命令**一律不回包**（真机实测）
     * ⇒ 那一等就是几分钟 ⇒ **取数会被饿死** ⇒ ⇒ 改成「**看一眼 ⇒ 没有就歇一会儿**」
     * （歇的时候**不占锁**；见 [HuaweiPeekableChannel]）。
     *
     * ⚠ **未知命令 ⇒ 只记日志、不产出样本**（不猜语义、不编造数据）。
     */
    override fun samples(): Flow<HealthSample> = flow {
        while (true) {
            // ⚠ ① **先把缓冲里的样本发出去**
            //   （连接阶段拉的 + **周期刷新**拉的 —— 刷新发生在订阅之后 ⇒ 必须能补发）
            var pending = pendingSamples.tryReceive().getOrNull()
            while (pending != null) {
                emit(pending)
                pending = pendingSamples.tryReceive().getOrNull()
            }

            // ⚠ ② 再看一眼有没有帧（**不阻塞** ⇒ 不占着独占锁去等）
            val frame = try {
                readFrameForStream()
            } catch (e: CancellationException) {
                // ⚠⚠ **取消必须原样透传**（绝不当成「通道结束」吞掉）
                throw e
            } catch (e: Exception) {
                // 通道结束（对端断开 / 本地关闭）⇒ 结束流（**不抛给上层**）+ **通知断链**
                // ⚠ 审查修复：只结束流不发信号 ⇒ 上层永远不知道该重连（`linkLost` 曾是空流）。
                Timber.w("wearable.huawei.fail 读取帧结束，发出断链信号：%s", e.message)
                linkLostEvents.tryEmit(Unit)
                return@flow
            }
            if (frame == null) {
                // ⚠ **只是「暂时没有帧」**（表还没推东西）⇒ 歇一会儿再看（**不结束流**）
                deadline.idle(SAMPLE_POLL_INTERVAL_MS)
                continue
            }
            val decrypted = decryptIfNeeded(frame) ?: continue
            val payload = decrypted.payload()
            val samples = parseSamples(frame.command, payload)
            if (samples.isEmpty()) {
                // ⚠ 未知命令 ⇒ 记命令字与长度（**不记载荷内容**）
                Timber.i("wearable.huawei.frame cmd=%04x len=%d", frame.command, payload.raw.size)
                continue
            }
            for (sample in samples) {
                emit(sample)
            }
        }
    }

    /**
     * **样本流读一帧**（**每帧取一次独占锁**）。
     *
     * @return 帧；**暂时没有帧 ⇒ null**（调用方歇一会儿再来）。
     * @throws IOException 通道已结束（假通道 / 真实通道断开）。
     */
    private suspend fun readFrameForStream(): HuaweiFrame? = frameLock.withLock {
        val peekable = channel as? HuaweiPeekableChannel
        if (peekable != null) {
            // ⚠ **不阻塞**：没有帧就 null ⇒ **绝不占着锁去等一个永远不来的帧**
            peekable.tryReadFrame()
        } else {
            // ⚠ 回退：**阻塞读**（只在**没有「看一眼」能力**的通道上 —— 即测试用的假通道）
            channel.readFrame()
        }
    }

    /**
     * **待发出的样本缓冲**（连接阶段拉到的 + **周期刷新**拉到的）。
     *
     * ⚠ 用 [Channel]（不是 List）⇒ 「排空」是**原子**的 ⇒ 不会与并发的
     *   [offerFetchedSamples] 抢样本（抢丢了就永远丢了）。
     */
    private val pendingSamples = Channel<HealthSample>(Channel.UNLIMITED)

    /**
     * 把**主动拉到的**样本放进缓冲（连接阶段 / 周期刷新时调用；订阅时发出去）。
     *
     * ⚠ 这是「华为健康数据不走实时流」的补偿：表侧不推 ⇒ 我们主动拉 ⇒ 拉到的先缓存着。
     */
    fun offerFetchedSamples(samples: List<HealthSample>) {
        if (samples.isEmpty()) return
        var offered = 0
        for (sample in samples) {
            if (pendingSamples.trySend(sample).isSuccess) offered++
        }
        Timber.i("wearable.huawei.fetch 缓冲样本 n=%d", offered)
    }

    /**
     * **拉一次分钟数据**（`0x070A` 查块数 → `0x070B` 按块取）⇒ 产出样本。
     *
     * ## ⚠⚠ 按块取是「**降序**」（先取最新的）—— 2026-11-19 真机实测的 P0 修复
     *
     * ### 关键事实：**块号越大 = 时间越新**（真机 184 块实测）
     *
     * ```
     * block   0  start=11-12 13:13   ← 最旧
     * block 176  start=11-19 07:50
     * block 183  start=11-19 13:26   ← 最新
     * ```
     *
     * ### 旧实现（**升序**）为什么是 P0 故障
     *
     * 升序 ⇒ **先取最旧的** ⇒ 表只要**中途不再应答**，我们手里剩下的就是**最旧的那批**：
     *
     * | 轮次 | 取到的块 | 覆盖时段 | 产出样本 |
     * |---|---|---|---|
     * | 13:29 | 0…183 | 11-12 ~ 11-19 | 860 ✓ |
     * | 14:00 | 0…47（表在第 48 块起不再应答） | 11-12 ~ 11-13（那时表没戴） | **0** ✗ |
     *
     * ⇒ 健康页一个数都没有 ⇒「每项显示来源」也一起消失。
     *
     * ⇒ 改成**降序** ⇒ 表在第 N 块断掉时，手里仍是**最近**的数据。
     *
     * ### 「连续 N 块无响应就放弃」的语义**正好反过来**
     *
     * 降序下放弃的是**更旧的**块（[MAX_CONSECUTIVE_BLOCK_MISSES] 的值保持不变）
     * ⇒ 语义正确：**宁可少拿历史，也要有最近的**。
     *
     * ### ⚠ 产出样本时仍按**时间升序**
     *
     * **请求顺序**是降序（为了「先拿到最近的」），但**样本产出顺序必须回到升序** ——
     * 步数 / 卡路里 / 距离在驱动层是**累加出来的累计值**（见 [toHealthSamples]），
     * 仲裁层的 `SUM_DELTA` 又按**相邻两点之差**算增量 ⇒ 顺序反了增量会**变成负数**。
     * ⇒ 取完块后**按块起始秒排序**再产出（**块集合不变、样本总数不变**，只是取块方向变了）。
     *
     * ## ⚠ **产出样本的口径**（⚠ **已与实现对齐**）
     *
     * ⚠⚠ **审查修复：SPC-1-07** —— 原文写「单位未确证的量**不产出样本** … 心率与血氧的
     *   单位无歧义 ⇒ **只产出这两项**」，与**同文件** [toHealthSamples] 的实现
     *   （步数 / 距离 / 卡路里**已累加产出**）、D-117 ②（步数是「每分钟增量」⇒
     *   驱动层累加成累计值）、D-118 ④（卡路里**必须 ÷1000**）、PRD `F-WEAR-46/47`
     *   **冲突** ⇒ ⇒ 订正为**与实现一致**的口径：
     *
     * | 量 | 表侧口径 | 驱动层产出 |
     * |---|---|---|
     * | 心率（bpm） | 分钟值 | **直接产出**（值域 `1..250`） |
     * | 血氧（%） | 分钟值 | **直接产出**（值域 `1..100`） |
     * | 步数 | **每分钟增量** | **累加成累计值**后产出（D-117 ②） |
     * | 活动距离（米） | 每分钟增量 | **累加成累计值**后产出 |
     * | 活动卡路里 | 每分钟**小卡** | **÷1000** 成千卡后累加产出（D-118 ④） |
     *
     * ⚠ **值域过滤**：**≤ 0 一律判无效**（不产出样本）⇒ ⇒ 与官方 `mdi.b`
     *   「任何 ≤ 0 的值都无效」的口径一致（⚠ 审查修复：STD-1-14）。
     *
     * @param startUnixSeconds 时间窗起点（unix 秒）。
     * @param endUnixSeconds 时间窗终点（unix 秒）。
     * @param maxBlocks 最多取几块（避免一次拉几百块把连接拖死）。
     * @param responseTimeoutMs 单步等回包的超时。
     * @param totalTimeoutMs **整轮**的墙钟预算（默认 [FETCH_TOTAL_BUDGET_MS]）
     *   —— ⚠ **不依赖任何定时器** ⇒ 定时器线程被占住时也能放弃这一轮。
     * @param onlyNewBlocks **只取「比上次更新」的数据**（`true` = 周期刷新；
     *   `false` = 连接阶段那次全量）。⚠ 见 [lastFetchedBlockStartSeconds]（水位线）。
     * @return 样本列表（**可能为空** —— 表侧没有数据 / 不认这个命令）。
     */
    suspend fun fetchMinuteSamples(
        startUnixSeconds: Long,
        endUnixSeconds: Long,
        maxBlocks: Int = MAX_FETCH_BLOCKS,
        responseTimeoutMs: Long = FETCH_RESPONSE_TIMEOUT_MS,
        totalTimeoutMs: Long = FETCH_TOTAL_BUDGET_MS,
        onlyNewBlocks: Boolean = false,
    ): List<HealthSample> = frameLock.withLock {
        // ⚠⚠ **整轮独占通道**（发命令 → 等回包 → 解析，全程不让样本流碰帧）
        //   ⇒ 回包一定是这一轮自己的（不会被订阅者领走 ⇒ 不会「永远等不到」）。
        fetchMinuteRound(
            startUnixSeconds = startUnixSeconds,
            endUnixSeconds = endUnixSeconds,
            maxBlocks = maxBlocks,
            responseTimeoutMs = responseTimeoutMs,
            totalTimeoutMs = totalTimeoutMs,
            onlyNewBlocks = onlyNewBlocks,
        )
    }

    /** 取数的**本体**（**调用方已持有独占锁**）。 */
    private suspend fun fetchMinuteRound(
        startUnixSeconds: Long,
        endUnixSeconds: Long,
        maxBlocks: Int,
        responseTimeoutMs: Long,
        totalTimeoutMs: Long,
        onlyNewBlocks: Boolean,
    ): List<HealthSample> {
        // ⚠⚠ **墙钟预算**（**不依赖任何定时器**）—— 截止时间靠定时线程，
        //   而定时线程也可能被第三方 SDK 卡住 ⇒ 必须再有一条**只读时钟**的兜底。
        val wallClock = HuaweiWallClockBudget(nowNs, totalTimeoutMs)
        // ① 查块数
        if (wallClock.expired()) {
            Timber.w(
                "wearable.huawei.deadline 取数墙钟预算耗尽：已用 %d ms（预算 %d ms）⇒ 放弃这一轮",
                wallClock.usedMs(),
                wallClock.budgetMs,
            )
            return emptyList()
        }
        try {
            sendCommand(
                HuaweiBusinessCommand.COMMAND_MINUTE_COUNT,
                HuaweiBusinessCommand.minuteCountPayload(startUnixSeconds, endUnixSeconds),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w("wearable.huawei.fetch count 发送失败：%s", e.message)
            return emptyList()
        }
        val countPayload = awaitResponseOrNull(
            HuaweiBusinessCommand.COMMAND_MINUTE_COUNT,
            responseTimeoutMs,
            logTag = "fetch",
        )
        if (countPayload == null) {
            Timber.w("wearable.huawei.fetch count 无响应")
            return emptyList()
        }
        val count = HuaweiBusinessCommand.parseMinuteBlockCount(countPayload)
        Timber.i("wearable.huawei.fetch count=%s", count?.toString() ?: "null")
        if (count == null || count <= 0) return emptyList()

        // ② 按块取（**降序**：先取最新的 ⇒ 表中途断掉时手里仍是最近的数据）
        // ⚠ `first` 的含义不变：「**最多取 maxBlocks 块**」⇒ 只是**遍历方向**反过来
        val first = (count - maxBlocks).coerceAtLeast(0)
        val blocks = mutableListOf<HuaweiFetchedBlock>()
        var consecutiveMisses = 0
        // ⚠ 墙钟预算耗尽 ⇒ 停止往下取（**已取到的块照常产出**，绝不丢弃）
        var budgetExceeded = false
        // ⚠⚠ **水位线**（只在「只取新块」时生效）：上次已经取到的位置
        val watermark = if (onlyNewBlocks) currentWatermark() else null
        for (index in (count - 1) downTo first) {
            // ⚠⚠ **每一步之前**查墙钟 ⇒ 超了**立刻**放弃这一轮
            if (wallClock.expired()) {
                budgetExceeded = true
                break
            }
            val block = fetchMinuteBlock(index, responseTimeoutMs)
            if (block == null) {
                // ⚠ **表侧没回包**（不是「回了但这一块没数据」）
                consecutiveMisses++
                if (consecutiveMisses >= MAX_CONSECUTIVE_BLOCK_MISSES) {
                    // ⚠ **连续无响应就放弃**：降序下放弃的是**更旧的**块
                    //   （表侧不再应答：块号越界 / 表在忙 / 链路半死 / 表息屏）
                    //   ⇒ 继续等下去只会把连接拖成分钟级
                    //   （2026-11-19 真机实测：184 块 × 8 s ≈ 24 分钟）
                    Timber.w(
                        "wearable.huawei.fetch 连续 %d 块无响应 ⇒ 放弃更旧的块（已取 %d 块）",
                        consecutiveMisses,
                        blocks.size,
                    )
                    break
                }
                continue
            }
            consecutiveMisses = 0
            // ⚠⚠⚠ **水位线判定**（只取新块时）：
            //   块号越大越新 ⇒ 降序取到「不比上次新」的那块 ⇒ **更旧的块一律不要** ⇒ 停。
            //   ⚠ **但那一块本身可能还有新分钟**（最新那块永远是「半块」⇒ 48 分钟窗口只过了一部分）
            //   ⇒ 只留「比上次那条记录还新」的分钟 ⇒ 然后停（**多取这一块用于确认**）。
            var accepted: HuaweiFetchedBlock? = block
            var reachedWatermark = false
            val mark = watermark
            if (mark != null) {
                val start = block.startSeconds
                val isNewer = start != null && start > mark.blockStartSeconds
                if (!isNewer) {
                    val kept = block.records.filter { record ->
                        // ⚠ `timeMs` 非空 ⇒ 只要「比上次那条记录还新」就算新分钟
                        record.timeMs > mark.recordTimeMs
                    }
                    accepted = if (kept.isEmpty()) null else block.copy(records = kept)
                    reachedWatermark = true
                    Timber.i(
                        "wearable.huawei.fetch 到达水位线 block=%d start=%s 新分钟=%d ⇒ 停",
                        index,
                        start?.toString() ?: "null",
                        kept.size,
                    )
                }
            }
            if (accepted != null) blocks += accepted
            if (reachedWatermark) break
            // ⚠⚠ **每一步之后**再查一次墙钟（这一步可能等了很久）
            if (wallClock.expired()) {
                budgetExceeded = true
                break
            }
        }
        if (budgetExceeded) {
            // ⚠⚠ **自证日志**：预算耗尽 ⇒ 放弃更旧的块（**已取到的照常产出**，不编造、不丢弃）
            Timber.w(
                "wearable.huawei.deadline 取数墙钟预算耗尽：已用 %d ms（预算 %d ms）" +
                    "⇒ 放弃更旧的块（已取 %d 块）",
                wallClock.usedMs(),
                wallClock.budgetMs,
                blocks.size,
            )
        }

        // ③ 产出样本（**按块起始秒升序** ⇒ 累计量口径与旧实现完全一致）
        val ordered = blocks.sortedWith(
            compareBy({ it.startSeconds ?: Long.MAX_VALUE }, { it.index }),
        )
        val nowMs = System.currentTimeMillis()
        val samples = mutableListOf<HealthSample>()
        for (block in ordered) {
            for (record in block.records) {
                samples += record.toHealthSamples(nowMs)
            }
        }

        // ⚠⚠⚠ **推进水位线**（= 本轮真正取到的位置）
        //   ⇒ 下一轮**只取比它更新的**（⇒ 不会每次重拉全量 ⇒ 表侧只肯给 ~54~184 块）。
        advanceWatermark(blocks)

        // ⚠ **日志要能自证方向**：块号范围（**新 → 旧**）+ 最新块的起始**毫秒**
        //   （⚠ **不拼绝对时间戳** ⇒ 时区 / 可读性无关）
        val newestIndex = blocks.maxOfOrNull { it.index }
        val oldestIndex = blocks.minOfOrNull { it.index }
        val range = if (newestIndex == null) "-" else "$newestIndex..$oldestIndex"
        val newestMs = blocks.mapNotNull { it.startSeconds }.maxOrNull()?.times(1000)
        Timber.i(
            "wearable.huawei.fetch done blocks=%d range=%s samples=%d newestMs=%s",
            blocks.size,
            range,
            samples.size,
            newestMs?.toString() ?: "-",
        )
        return samples
    }

    /** **当前的水位线**（`null` = 还没取过 ⇒ 「只取新块」等于全量）。 */
    private fun currentWatermark(): HuaweiFetchWatermark? {
        val blockStart = lastFetchedBlockStartSeconds ?: return null
        return HuaweiFetchWatermark(
            blockStartSeconds = blockStart,
            recordTimeMs = lastFetchedRecordTimeMs ?: Long.MIN_VALUE,
        )
    }

    /**
     * **推进水位线**（= 本轮取到的最新块 + 最新一条分钟记录）。
     *
     * ⚠⚠ **只增不减** ⇒ 失败的那一轮不会把水位线**退回去**（退回去 ⇒ 下一轮重拉一遍）
     */
    private fun advanceWatermark(blocks: List<HuaweiFetchedBlock>) {
        val newestBlockStart = blocks.mapNotNull { it.startSeconds }.maxOrNull()
        if (newestBlockStart != null) {
            val current = lastFetchedBlockStartSeconds
            lastFetchedBlockStartSeconds = if (current == null) {
                newestBlockStart
            } else {
                maxOf(current, newestBlockStart)
            }
        }
        val newestRecordMs = blocks.flatMap { it.records }.maxOfOrNull { it.timeMs }
        if (newestRecordMs != null) {
            val current = lastFetchedRecordTimeMs
            lastFetchedRecordTimeMs = if (current == null) {
                newestRecordMs
            } else {
                maxOf(current, newestRecordMs)
            }
        }
    }

    /**
     * **拉「最近若干天」的分钟数据**（连接阶段调用；结果由调用方放进缓冲）。
     *
     * ## ⚠ 为什么是「最近 N 天」而不是「今天」（2026-11-19 真机实测）
     *
     * 手表的分钟块是**环形缓冲**（只保留最近若干块；实测 **48 分钟 / 块**）。
     * 早先只查「**今天 00:00 → 现在**」⇒ 表侧只回 **15 块**（≈ 12 小时）
     * ⇒ **昨天白天戴表测的那一大段压根没被查出来**（用户反馈「数据不全」）。
     *
     * ⇒ 改成查**最近 [RECENT_FETCH_DAYS] 天** ⇒ 块数由**表侧的环形缓冲**决定
     * （表里还剩多少块就给多少块）⇒ 能拿到的历史一次拿全。
     * ⇒ 之后「今天的数据」（比如今日步数）由**上层按窗口切**（聚合层做），不由驱动决定。
     *
     * ⚠ 手表的时钟在关联收尾里被我们对过（`0x0105`）⇒ 两边时间轴可对齐。
     */
    suspend fun fetchRecentSamples(
        days: Int = RECENT_FETCH_DAYS,
        maxBlocks: Int = MAX_FETCH_BLOCKS,
    ): List<HealthSample> {
        val now = System.currentTimeMillis() / 1000
        return fetchMinuteSamples(
            startUnixSeconds = now - days * 24 * 3600L,
            endUnixSeconds = now,
            maxBlocks = maxBlocks,
        )
    }

    /**
     * **拉「今天」的分钟数据**（今天 00:00 → 现在；本地时区）。
     *
     * ⚠ 与 [fetchRecentSamples] 的区别只在**时间窗**；驱动默认走「最近若干天」
     * （表侧环形缓冲里剩下的都要），「今天」的口径留给上层（聚合层）按窗口切。
     */
    suspend fun fetchTodaySamples(maxBlocks: Int = MAX_FETCH_BLOCKS): List<HealthSample> {
        val now = System.currentTimeMillis() / 1000
        return fetchMinuteSamples(
            startUnixSeconds = todayStartSeconds(now),
            endUnixSeconds = now,
            maxBlocks = maxBlocks,
        )
    }

    // ------------------------------------------------------------------ service 10（维护 / 文件传输）

    /**
     * **从表里下载一个文件**（service 10 的文件传输；**纯表侧**：不碰账号、不碰云）。
     *
     * ## ⭐ 这一轮只做「拿到原始字节」
     *
     * - 睡眠数据 = `sleep_state.bin`（文件类型 **14**）+ `sleep_data.bin`（文件类型 **15**）；
     * - ⚠ **不解析私有格式**（格式未确证 ⇒ 官方口径是「格式不明时先落原始字节」）
     *   ⇒ ⇒ **产出就是原始字节**（落盘 + 日志里的 hex dump）；
     * - ⚠⚠ **不声明任何睡眠能力** —— 还没拿到**解析出来的**数据 ⇒ 声明就是谎报（PRD 红线）。
     *
     * ## ⭐ 时序（**官方时序**；⚠ **2026-11-20 按反编译源复核并修正**）
     *
     * ```
     * 0x0A02 取传输参数 → 0x0A01 取文件 → 0x0A03 查文件信息
     *   → 循环 0x0A04（请求块）→ 收 0x0A05（分片）→ 0x0A06 传输结束
     * ```
     *
     * ⚠⚠ **官方睡眠路径的第一条是 `0x0A02`**（`muw.java:198-213`）
     * ⇒ ⇒ **上一版 `0x0A01` 打头是错的** ⇒ 表侧可能因此把我们后面所有命令都忽略了。
     *
     * ⚠ **官方睡眠路径其实不发 `0x0A01`**（它只在 DFX 分支 `muw.java:132` 被调用）
     * ⇒ ⇒ 这里**保留**它（排在 `0x0A02` **之后**）⇒ 真机能顺带验出「表认不认这条命令」。
     *
     * ## ⚠⚠ **两族命令**（审查修复：SPC-1-01 / SPC-1-02）
     *
     * | 族 | 时序 |
     * |---|---|
     * | **service 10**（默认） | `0x0A02` →（可选 `0x0A01`）→ `0x0A03` → `0x0A04`/`0x0A05` → `0x0A06` |
     * | **service 44** | `0x2C01` → `0x0A03` → `0x0A04`/`0x0A05` → `0x0A06` |
     *
     * ⚠ **service 44 的「取文件」载荷用官方 legacy 形状**（`myo.java:694-723`）
     *   ⇒ ⇒ **复用既有载荷构造**（[HuaweiFileTransfer.commonFilePayloadLegacy]）
     *   ⇒ ⇒ **不臆造字节**；
     * ⚠⚠ **service 44 的块阶段命令号未确证** ⇒ ⇒ 块阶段**沿用已确证的 service 10 命令**
     *   ⇒ ⇒ **不臆造命令号**（详见 [HuaweiFileTransfer.COMMON_FILE_COMMAND_SEQUENCE]）。
     *
     * ## ⚠⚠ 三条纪律
     *
     * 1. **必须复用 [HuaweiDeadline]**（自建定时线程那套）——
     *    ⚠ **绝不用 `withTimeout`** —— 真机实证它会被高德 dex 校验卡住 ⇒ **全 App 超时失效**；
     * 2. **必须独占帧队列**（与分钟块取数**同一把锁**）⇒ 同一台设备同一时刻只有一轮命令在飞；
     * 3. **有界**（墙钟预算）⇒ 超了**放弃这一轮**、**返回已取到的部分**（**不编造**）。
     *
     * ## ⭐ 三条一眼判据（真机复测用）
     *
     * | 判据 | 含义 |
     * |---|---|
     * | `rx cmd=0a03 size=…` **> 0** | **表里有这个睡眠文件** |
     * | `fetch done … bytes=… expect=…` **相等** | 传输**完整** |
     * | `rx cmd=0a04 code=100000` | 这一块**申请成功** |
     *
     * @param fileType 文件类型（14 = `sleep_state.bin` / 15 = `sleep_data.bin`）。
     * @param responseTimeoutMs 单步等回包的超时。
     * @param totalBudgetMs **整轮**的墙钟预算（超了 ⇒ 放弃这一轮、返回已取到的部分）。
     * @return 这一轮的结果（**不完整也是结果**：如实记账，绝不编造）。
     */
    suspend fun fetchFileChunks(
        fileType: Int,
        responseTimeoutMs: Long = FILE_RESPONSE_TIMEOUT_MS,
        totalBudgetMs: Long = FILE_FETCH_TOTAL_BUDGET_MS,
    ): HuaweiFileFetchResult = frameLock.withLock {
        // ⚠⚠ **整轮独占通道**（发命令 → 等回包 → 收分片，全程不让样本流碰帧）
        //   ⇒ 回包一定是这一轮自己的（不会被订阅者领走 ⇒ 不会「永远等不到」）。
        fetchFileRound(
            fileType = fileType,
            responseTimeoutMs = responseTimeoutMs,
            totalBudgetMs = totalBudgetMs,
        )
    }

    /**
     * ⭐⭐ **跑一次「探针矩阵」**（**一次真机运行就能定论**：哪条命令 / 哪个载荷被表接受）。
     *
     * ## 为什么需要它
     *
     * 2026-11-19 23:24 真机：`0x0A01` / `0x0A02` / `0x0A03`（type 14 与 15）
     * **六条命令一条都没回包**（同一时刻**分钟块正常在收** ⇒ **不是息屏**）
     * ⇒ ⇒ **表把我们这几条直接忽略了** ⇒ **载荷 / 顺序至少有一处不对**。
     *
     * ⇒ ⇒ 本方法把**几种可能的命令 / 载荷**依次发出去（每条**只等 2 秒**），
     * **记录哪一条有回包、回包原始 hex 是什么**。
     *
     * ## 日志格式（**一眼能看出哪条通了** —— **三种情况分得开**）
     *
     * ```
     * wearable.huawei.probe P1 svc=10 cmd=0a02 payload=060101 ⇒ 有回包 raw=0101
     * wearable.huawei.probe P4 svc=10 cmd=0a01 payload=0f02000e ⇒ 无回包（超时）
     * wearable.huawei.probe P4 svc=10 cmd=0a01 payload=0f02000e ⇒ 无回包（只收到别的帧：跳过 3 帧）
     * ```
     *
     * ⚠⚠ **「有回包」只认「同一个 service」的帧**（2026-11-20 oracle 独立复审 B1）
     * ⇒ ⇒ 表推的**心跳 / 推送帧**（别的 service）**不算回包**（⇒ **跳过并计数**）。
     *
     * ## ⚠⚠ 四条纪律
     *
     * 1. **复用同一把 [frameLock]**（与分钟块取数同一把）⇒ 不抢帧；
     * 2. **复用 [HuaweiDeadline]**（**绝不用 `withTimeout`** —— 真机实证它会被卡住）；
     * 3. **有界**：总预算 ≤ [HuaweiFileTransferProbe.TOTAL_BUDGET_MS]（**40 秒**）
     *    ⇒ 超了**立刻**放弃剩下的步骤（**如实记账**，不假装跑完了）；
     * 4. **不得崩**：发送 / 解密 / 解析的任何异常**只记日志**（这一步挂了不影响别的）。
     *
     * ⚠ **不解析私有格式**（只回原始 hex）；⚠ **不声明任何能力**
     * （尤其**不声明** `HealthCapability.SLEEP` —— 探针位只进日志）。
     *
     * @param fileType 文件类型（14 = `sleep_state.bin` / 15 = `sleep_data.bin`）。
     * @param stepTimeoutMs 每一步等回包的超时（默认 **2 秒**）。
     * @param totalBudgetMs 整轮墙钟预算（默认 **40 秒**）。
     * @return 探针报告（**每一步都有记录**：回了包 / 没回包 / 出错）。
     */
    suspend fun runFileTransferProbe(
        fileType: Int = HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE,
        stepTimeoutMs: Long = HuaweiFileTransferProbe.STEP_TIMEOUT_MS,
        totalBudgetMs: Long = HuaweiFileTransferProbe.TOTAL_BUDGET_MS,
    ): HuaweiFileProbeReport = frameLock.withLock {
        val wallClock = HuaweiWallClockBudget(nowNs, totalBudgetMs)
        val range = HuaweiFileTransferProbe.defaultRangeEpochSeconds(nowEpochMillis())
        val steps = HuaweiFileTransferProbe.matrix(
            fileType = fileType,
            startEpochSeconds = range[0],
            endEpochSeconds = range[1],
        )
        val results = mutableListOf<HuaweiFileProbeResult>()
        var skipped = 0
        for (step in steps) {
            // ⚠⚠ **每一步之前**查墙钟 ⇒ 超了**立刻**放弃剩下的步骤（**如实记账**）
            if (wallClock.expired()) {
                skipped = steps.size - results.size
                Timber.w(
                    "wearable.huawei.probe 墙钟预算耗尽（已用 %d ms / 预算 %d ms）⇒ 放弃剩下 %d 步",
                    wallClock.usedMs(),
                    wallClock.budgetMs,
                    skipped,
                )
                break
            }
            val outcome = runProbeStep(step, stepTimeoutMs)
            results += outcome.result
            // ⚠ **日志写在协程体里**（⇒ Timber 的 tag 才是 `HuaweiSession`）
            logProbeStep(step, outcome)
        }
        val report = HuaweiFileProbeReport(
            results = results,
            budgetExceeded = wallClock.expired(),
            skipped = skipped,
        )
        // ⚠⭐ **自证日志**：一跑就知道「哪几条通了」
        Timber.i(
            "wearable.huawei.probe 结束：回包 %d / %d 条 ⇒ %s",
            report.respondedIds.size,
            steps.size,
            report.respondedIds.toString(),
        )
        report
    }

    /**
     * **探针一步的日志**（**三种情况一眼分得开** —— 2026-11-20 oracle 独立复审 B1）。
     *
     * | 情况 | 日志长相 | 含义 |
     * |---|---|---|
     * | **有回包** | `⇒ 有回包 raw=…` | 表**回应了**这条命令（**同一个 service**） |
     * | **无回包（超时）** | `⇒ 无回包（超时）` | **一个别的帧都没有** ⇒ 表完全不理我们 |
     * | **只收到别的帧** | `⇒ 无回包（只收到别的帧：跳过 N 帧）` | 表在说话，但**不是回应我们** |
     *
     * ⚠⚠ **为什么必须分三种** —— 表侧会**主动推帧**（心跳 / 推送）
     * ⇒ ⇒ 「等到了任意一帧」**不等于**「表回应了我们这条命令」
     * ⇒ ⇒ 明天一眼就能分清「**表完全不理我们**」与「**表回了但不是我们这条命令的回包**」。
     *
     * @param step 这一步（**目的说明**要打进去）。
     * @param outcome 这一步的结果（**含跳过的帧数**）。
     */
    private fun logProbeStep(
        step: HuaweiFileTransferProbe.Step,
        outcome: HuaweiProbeStepOutcome,
    ) {
        val result = outcome.result
        val skipped = outcome.skippedFrames
        // ⚠⚠ **这一行自己拼**（不调 `HuaweiFileProbeResult.describe()`）：
        //   探针文件（`HuaweiFileTransferProbe.kt`）**这次一个字都不许改**（矩阵 / 载荷钉死）
        //   ⇒ ⇒ 这里按**文档里的格式**拼：`P1 svc=10 cmd=0a02 payload=060101 ⇒ …`
        //   ⇒ ⚠ 另外本函数还要多带一段「**跳过了几帧别的帧**」⇒ `describe()` 表达不了
        //     ⇒ ⇒ 两者都自己拼 ⇒ **格式必须与 `describe()` 一致**（否则两处日志对不上）
        val head = "%s svc=%d cmd=%04x payload=%s".format(
            result.id,
            result.serviceId,
            result.command,
            result.payloadHex,
        )
        if (result.responded) {
            Timber.i(
                "wearable.huawei.probe %s ⇒ 有回包 raw=%s%s",
                head,
                result.responseHex ?: "",
                if (skipped > 0) "（跳过 $skipped 帧别的帧）" else "",
            )
            return
        }
        val note = when {
            // ⚠ 发送失败（写帧就挂了）⇒ **不是**「等不到回包」
            result.error != null -> "（发送失败：${result.error}）"
            // ⚠⚠ **只收到别的帧** ⇒ 表在说话，但不是回应我们
            skipped > 0 -> "（只收到别的帧：跳过 $skipped 帧）"
            // ⚠ 一个别的帧都没有 ⇒ **表完全不理我们**
            else -> "（超时）"
        }
        Timber.w(
            "wearable.huawei.probe %s ⇒ 无回包%s（目的：%s）",
            head,
            note,
            step.purpose,
        )
    }

    /**
     * **跑探针的一步**（**不得崩**：任何异常都只记日志）。
     *
     * @param step 这一步。
     * @param timeoutMs 等回包的超时。
     * @return 这一步的结果（**含「跳过了几帧别的帧」**）。
     */
    private suspend fun runProbeStep(
        step: HuaweiFileTransferProbe.Step,
        timeoutMs: Long,
    ): HuaweiProbeStepOutcome {
        var error: String? = null
        var responded = false
        var responseCommand: Int? = null
        var responseHex: String? = null
        var skippedFrames = 0
        try {
            sendCommand(step.command, step.payload)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "发送失败：${e.message}"
        }
        if (error == null) {
            val awaited = awaitProbeResponseOrNull(step.serviceId, step.command, timeoutMs)
            skippedFrames = awaited.skippedFrames
            val reply = awaited.reply
            if (reply != null) {
                responded = true
                responseCommand = reply.command
                responseHex = reply.payload.take(PROBE_RAW_HEX_DUMP_BYTES).toByteArray().toHex()
            }
        }
        val result = HuaweiFileProbeResult(
            id = step.id,
            command = step.command,
            payloadHex = step.payloadHex,
            purpose = step.purpose,
            responded = responded,
            responseCommand = responseCommand,
            responseHex = responseHex,
            error = error,
        )
        return HuaweiProbeStepOutcome(result = result, skippedFrames = skippedFrames)
    }

    /**
     * ⭐⭐ **等探针那一步的回包**（**只认「同一个 service」的帧**）。
     *
     * ## ⚠⚠ **为什么必须按 service 过滤**（2026-11-20 oracle 独立复审 B1）
     *
     * 本仓**承认表侧会主动推帧**（心跳 / 推送）⇒ ⇒ 「读到**第一帧**就返回」会把
     * **心跳**当成「表回应了这条命令」⇒ ⇒ 3 秒窗口内来一个心跳的概率很高
     * ⇒ ⇒ **P1…P16 几乎每一步都会记「有回包」** ⇒ ⇒ **判决实验当场失效**
     * ⇒ ⇒ 明天会得出「全都通了」或「这步通了」的**假结论**。
     *
     * ⇒ ⇒ **判据 = `(frame.command ushr 8) == 被探步的 serviceId`**
     * （⚠ wire 命令字 = `serviceId shl 8 | commandId`）。
     *
     * ## ⚠⚠ **为什么不要求命令字完全相等**
     *
     * 表**可能用同一个 service 的另一个命令字回应**（例如用 `0x0A05` 应答 `0x0A02`）
     * ⇒ ⇒ 要求完全相等会**误判成「无回包」** ⇒ ⇒ **只按 service 过滤**。
     *
     * ## ⚠ **日志一条都不打**（写在 lambda 里 ⇒ Timber 的 tag 会变成合成类 ⇒ logcat 抓不到）。
     *
     * @param serviceId 被探这一步的 **service 号**（`10` / `44`）。
     * @param expectedCommand 期望的命令字（**仅用于日志标签**）。
     * @param timeoutMs 等回包的超时。
     * @return 回包 + **跳过的帧数**（心跳 / 别的 service 的帧）。
     */
    private suspend fun awaitProbeResponseOrNull(
        serviceId: Int,
        expectedCommand: Int,
        timeoutMs: Long,
    ): HuaweiProbeAwait {
        // ⚠⚠ **跳过的帧记在 lambda 外面** ⇒ 超时 / 读帧失败时**也拿得到数量**
        //   （「只收到别的帧：跳过 N 帧」这条日志靠它）
        val skipped = mutableListOf<Int>()
        val reply = try {
            deadline.within(timeoutMs, "probe=%04x".format(expectedCommand)) {
                var found: HuaweiPendingResponse? = null
                while (found == null) {
                    val frame = channel.readFrame()
                    val frameService = (frame.command ushr 8) and 0xFF
                    if (frameService != serviceId) {
                        // ⚠⚠ **心跳 / 推送帧 / 别的 service 的回包** ⇒ **跳过并计数**
                        //   （⚠ **不算「有回包」** ⇒ 否则判决实验失效）
                        skipped += frame.command
                        continue
                    }
                    val decrypted = decryptIfNeeded(frame) ?: return@within null
                    respondedCommands += frame.command
                    found = HuaweiPendingResponse(
                        command = frame.command,
                        payload = responsePayload(decrypted, frame.command),
                        skipped = skipped.toList(),
                    )
                }
                found
            }
        } catch (e: CancellationException) {
            // ⚠⚠ **取消必须原样透传**（上层取消 / 整串 deadline 到点）⇒ 绝不当成「超时」
            throw e
        } catch (e: Exception) {
            // 通道断开 / 读帧异常 ⇒ 视同「没有响应」（**不崩**）
            null
        }
        return HuaweiProbeAwait(reply = reply, skippedFrames = skipped.size)
    }

    /**
     * ⭐⭐ **切「文件名命令」（`0x0A01`）这个开关**（**不用改代码就能切**）。
     *
     * ## ⚠ 为什么需要它
     *
     * 明天真机**只有一次机会**（要连表 + 点亮屏幕）⇒ ⇒ 必须能**当场**切流程：
     *
     * - 探针显示「表认 `0x0A01`、且必须先发」⇒ ⇒ **打开这个开关**即可；
     * - 探针显示「表不认 `0x0A01`」⇒ ⇒ **保持关**（= 官方睡眠路径）。
     *
     * ⚠ **只影响之后的取文件**（已发出的命令改不了）⇒ ⇒ 建议在**取文件之前**切。
     *
     * @param enabled `true` = 发 `0x0A01`（上一版流程）；`false` = 不发（官方睡眠路径）。
     */
    fun setFileNameCommandEnabled(enabled: Boolean) {
        fileNameCommandEnabled = enabled
        Timber.i(
            "wearable.huawei.file 文件名命令开关=%s ⇒ 流程：%s",
            if (enabled) "开" else "关",
            HuaweiFileTransfer.commandSequenceLabel(enabled, fileProtocolFamily),
        )
    }

    /**
     * ⭐⭐ **切「生产取文件走哪一族命令」**（**不用改代码就能切**）。
     *
     * ## ⚠⚠ **审查修复：SPC-1-01 / SPC-1-02**
     *
     * - 表侧 `0x0131` 回包 TLV `0x02` 的 **bit1**（`configureSupportCoreSleepNewFile`）
     *   为真 ⇒ ⇒ 官方**很可能走 service 44**（`0x2C01`）⇒ ⇒ 驱动层据此切族；
     * - ⇒ ⇒ **探针结论终于有回灌生产的通路**（原先那个位只用来放宽探针触发）。
     *
     * ⚠ **service 44 的线格式未确证** ⇒ ⇒ 块阶段仍沿用**已确证**的 service 10 命令
     *   （见 [HuaweiFileTransfer.COMMON_FILE_COMMAND_SEQUENCE] 的说明）
     *   ⇒ ⇒ **不臆造命令号**。
     *
     * ⚠ **只影响之后的取文件**（已发出的命令改不了）⇒ ⇒ 建议在**取文件之前**切。
     *
     * @param family 目标命令族（service 10 / service 44）。
     */
    fun setFileProtocolFamily(family: HuaweiFileTransfer.HuaweiFileProtocolFamily) {
        fileProtocolFamily = family
        Timber.i(
            "wearable.huawei.file 命令族=%s ⇒ 流程：%s",
            family.id,
            HuaweiFileTransfer.commandSequenceLabel(fileNameCommandEnabled, family),
        )
    }

    /** 文件传输的**本体**（**调用方已持有独占锁**）。 */
    private suspend fun fetchFileRound(
        fileType: Int,
        responseTimeoutMs: Long,
        totalBudgetMs: Long,
    ): HuaweiFileFetchResult {
        val fileName = HuaweiFileTransfer.fileNameOf(fileType)
        if (fileName == null) {
            // ⚠ **未知的文件类型 ⇒ 整个不发**（不编文件名 ⇒ 不发必错的请求）
            Timber.w(
                "wearable.huawei.file 未知文件类型 type=%d ⇒ 不发请求（不编文件名）",
                fileType,
            )
            return emptyFileResult(fileType, null)
        }
        // ⚠⚠ **墙钟预算**（**不依赖任何定时器**）—— 截止时间靠定时线程，
        //   而定时线程也可能被第三方 SDK 卡住 ⇒ 必须再有一条**只读时钟**的兜底。
        val wallClock = HuaweiWallClockBudget(nowNs, totalBudgetMs)

        // ⚠⚠⚠ **这一轮走的是哪条流程**（**真机一眼就能知道有没有发 `0x0A01`**）
        //   ⇒ 例：`wearable.huawei.file 流程：0x0A02 → 0x0A03 → 0x0A04 → 0x0A05 → 0x0A06（文件名命令=关）`
        Timber.i(
            "wearable.huawei.file 流程：%s",
            HuaweiFileTransfer.commandSequenceLabel(fileNameCommandEnabled, fileProtocolFamily),
        )

        // ⚠⚠⚠ **审查修复：SPC-1-02** —— **service 44 一族**的「取文件请求」走 `0x2C01`
        //   （官方 legacy 形状的载荷 ⇒ **复用既有载荷构造**，**不臆造字节**）。
        //
        // ⚠⚠ **为什么块阶段还沿用 service 10 的命令**：`0x2C01` 之后的
        //   「查信息 / 请求块 / 分片 / 结束」的 **service 44 命令号未确证**
        //   （探针只探过 `0x2C01` 的 5 个**载荷**变体）⇒ ⇒ **不臆造命令号**
        //   ⇒ ⇒ 块阶段沿用**已确证**的 `0x0A03` / `0x0A04` / `0x0A05` / `0x0A06`。
        if (fileProtocolFamily == HuaweiFileTransfer.HuaweiFileProtocolFamily.SERVICE_44) {
            Timber.i("wearable.huawei.file tx cmd=2c01 type=%d", fileType)
            val commonReply = requestAndAwait(
                command = HuaweiFileTransfer.COMMAND_COMMON_FILE_GET,
                // ⚠ 官方 legacy 形状（`myo.java:694-723`）：文件名 + `02 01 <文件类型>`
                payload = HuaweiFileTransfer.commonFilePayloadLegacy(fileName, fileType),
                timeoutMs = responseTimeoutMs,
            )
            if (commonReply == null) {
                // ⚠⚠ **不中断这一轮** —— 形态未确证 ⇒ ⇒ **继续往下走**（`0x0A03` 才带关键判据）
                Timber.w(
                    "wearable.huawei.file cmd=2c01 无响应 ⇒ 不中断（继续试 0a03）type=%d",
                    fileType,
                )
            } else {
                // ⚠⚠ **结构化留痕**（审查修复：D-149）—— service 44 的回包形态**未知**
                //   ⇒ ⇒ **如实标注「未解析」**（不假装解析成功）+ 把**长度**与**原始字节**都留下
                //   ⇒ ⇒ 下一轮探针拿真机回包就能**反推形态**（不靠猜）。
                Timber.i(
                    "wearable.huawei.file rx cmd=2c01 len=%d 未解析（service 44 回包形态未知）raw=%s",
                    commonReply.payload.size,
                    commonReply.payload.toHex(),
                )
            }
        }

        // ① ⭐ 0x0A02 取传输参数（**官方时序的第一条** —— `muw.java:198-213`）
        //   ⚠⚠ **2026-11-20 复核**：官方睡眠路径就是**先握手（0x0A02）**再问文件
        //   ⇒ ⇒ **必须打头**（上一版是 0x0A01 打头 ⇒ 表侧可能直接忽略后面所有命令）。
        Timber.i("wearable.huawei.file tx cmd=0a02 type=%d", fileType)
        val paramReply = requestAndAwait(
            command = HuaweiFileTransfer.COMMAND_GET_TRANSFER_PARAM,
            payload = HuaweiFileTransfer.transferParamPayload(),
            timeoutMs = responseTimeoutMs,
        )
        val params = paramReply?.payload?.let { HuaweiFileTransfer.parseTransferParams(it) }
        if (params == null) {
            Timber.w(
                "wearable.huawei.file cmd=0a02 无响应 / 解析不出 ⇒ 用默认传输参数（unit=%d）",
                DEFAULT_FILE_BLOCK_LENGTH,
            )
        } else {
            // ⚠⚠ **协议版本串决定 0x0A04 要不要带 offset / len**（官方 `muw.java:305-312`）
            //   ⇒ ⇒ **一条日志里把两件事都打出来** ⇒ 真机一眼可核。
            Timber.i(
                "wearable.huawei.file rx cmd=0a02 proto=%s 带offset=%s unit=%d max=%d timeout=%d",
                params.protocolVersion ?: "-",
                HuaweiFileTransfer.shouldIncludeOffsetAndLength(params.protocolVersion).toString(),
                params.unitSize ?: DEFAULT_FILE_BLOCK_LENGTH,
                params.maxApplySize,
                params.waitTimeoutMs ?: 0L,
            )
        }
        // ⚠⚠ **协议版本串一路透传**到 `0x0A04`（含 "AW" ⇒ 那条命令**不带 offset / len**）
        val protocolVersion = params?.protocolVersion

        // ② 0x0A01 取文件（⚠⚠ **官方睡眠路径不发这条** ⇒ **默认不发**）
        //   ⚠ 开关**开**时才发（= 上一版行为：顺带验一下「表认不认这条命令」）。
        //   ⚠ 响应形态未确证 ⇒ **只记原始字节**；**没回包也不中断**（后面 `0x0A03` 才带关键判据）。
        // ⚠⚠ **审查修复：SPC-1-02** —— **service 44 一族**里这一步由 `0x2C01` 顶替
        //   ⇒ ⇒ **不发** `0x0A01`（少发一条表侧不认的命令）。
        if (fileNameCommandEnabled &&
            fileProtocolFamily == HuaweiFileTransfer.HuaweiFileProtocolFamily.SERVICE_10
        ) {
            Timber.i("wearable.huawei.file tx cmd=0a01 type=%d", fileType)
            val fileReply = requestAndAwait(
                command = HuaweiFileTransfer.COMMAND_GET_FILE,
                payload = HuaweiFileTransfer.getFilePayload(fileType),
                timeoutMs = responseTimeoutMs,
            )
            if (fileReply == null) {
                // ⚠⚠ **不中断这一轮** —— 这一步只是「探路」（表侧可能不认这条命令，
                //   也可能只是**载荷没对上**）⇒ ⇒ **继续往下走**（`0x0A03` 才带关键判据）
                Timber.w(
                    "wearable.huawei.file cmd=0a01 无响应 ⇒ 不中断（继续试 0a03）type=%d",
                    fileType,
                )
            } else {
                Timber.i("wearable.huawei.file rx cmd=0a01 raw=%s", fileReply.payload.toHex())
            }
        } else {
            // ⚠⚠ **默认**：**不发** `0x0A01`（官方睡眠路径没有它 ⇒ 少发一条表侧不认的命令）
            Timber.i(
                "wearable.huawei.file 跳过 cmd=0a01（官方睡眠路径不发这条；文件名命令=关）",
            )
        }

        // ③ 0x0A03 查文件信息（⭐ **size > 0 就是「表里有这个文件」的铁证**）
        Timber.i("wearable.huawei.file tx cmd=0a03 name=%s", fileName)
        val infoReply = requestAndAwait(
            command = HuaweiFileTransfer.COMMAND_QUERY_FILE_INFO,
            payload = HuaweiFileTransfer.fileInfoPayload(fileName),
            timeoutMs = responseTimeoutMs,
        )
        val info = infoReply?.payload?.let { HuaweiFileTransfer.parseFileInfo(it) }
        if (info == null) {
            Timber.w(
                "wearable.huawei.file cmd=0a03 无响应 / 解析不出 ⇒ 表里可能没有 %s",
                fileName,
            )
            return emptyFileResult(fileType, fileName)
        }
        Timber.i(
            "wearable.huawei.file rx cmd=0a03 size=%d crc=%s",
            info.totalSize,
            info.crc?.let { "0x%08x".format(it) } ?: "-",
        )
        if (info.totalSize <= 0L) {
            // ⚠ **不是故障**（表里确实没有这个文件）⇒ 如实记账
            Timber.i(
                "wearable.huawei.file cmd=0a03 size=0 ⇒ 表里没有 %s（不是故障）",
                fileName,
            )
            return emptyFileResult(fileType, fileName)
        }

        // ④ 循环 0x0A04（请求块）→ 收 0x0A05（分片）
        val assembler = HuaweiChunkAssembler()
        val unitSize = (params?.unitSize ?: DEFAULT_FILE_BLOCK_LENGTH).coerceAtLeast(1)
        val maxApplySize = params?.maxApplySize
        var offset = 0L
        var lastErrorCode: Int? = null
        var budgetExceeded = false
        var failed = false
        while (offset < info.totalSize) {
            // ⚠⚠ **每一步之前**查墙钟 ⇒ 超了**立刻**放弃这一轮
            if (wallClock.expired()) {
                budgetExceeded = true
                break
            }
            val want = minOf(unitSize.toLong(), info.totalSize - offset)
            val requestLength = if (maxApplySize != null && maxApplySize > 0) {
                minOf(want, maxApplySize.toLong()).toInt()
            } else {
                want.toInt()
            }
            Timber.i(
                "wearable.huawei.file tx cmd=0a04 offset=%d len=%d 带offset=%s proto=%s",
                offset,
                requestLength,
                HuaweiFileTransfer.shouldIncludeOffsetAndLength(protocolVersion).toString(),
                protocolVersion ?: "-",
            )
            try {
                sendCommand(
                    HuaweiFileTransfer.COMMAND_REQUEST_BLOCK,
                    HuaweiFileTransfer.blockRequestPayload(
                        fileName = fileName,
                        offset = offset,
                        length = requestLength,
                        protocolVersion = protocolVersion,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(
                    "wearable.huawei.file cmd=0a04 offset=%d 发送失败：%s",
                    offset,
                    e.message,
                )
                failed = true
                break
            }
            // ⚠ 回包有**两种**：`0x0A04`（ack）与 `0x0A05`（分片）⇒ **两种都等**
            var ack: HuaweiBlockAck? = null
            var gotChunk = false
            while (true) {
                // ⚠ 内层每次读包前也查整轮预算：持续 ACK / 坏分片不能绕过外层检查。
                if (wallClock.expired()) {
                    budgetExceeded = true
                    break
                }
                val reply = awaitAnyResponseOrNull(
                    commands = setOf(
                        HuaweiFileTransfer.COMMAND_REQUEST_BLOCK,
                        HuaweiFileTransfer.COMMAND_FILE_BLOCK,
                    ),
                    timeoutMs = responseTimeoutMs,
                    wallClock = wallClock,
                )
                if (reply == null) {
                    if (wallClock.expired()) budgetExceeded = true
                    // ⚠ 超时 ⇒ 这一块**没拿到数据** ⇒ 放弃这一轮（**已取到的照常保留**）
                    Timber.w(
                        "wearable.huawei.file cmd=0a04 offset=%d 等回包超时 ⇒ 放弃这一轮",
                        offset,
                    )
                    break
                }
                if (reply.skipped.isNotEmpty()) {
                    // ⚠ **跳过的非响应帧**（心跳 / 别的命令的回包）⇒ 真机排查用
                    Timber.i(
                        "wearable.huawei.file 跳过非响应帧 cmds=%s",
                        reply.skipped.joinToString(",") { "%04x".format(it) },
                    )
                }
                when (reply.command) {
                    HuaweiFileTransfer.COMMAND_REQUEST_BLOCK -> {
                        val parsed = HuaweiFileTransfer.parseBlockAck(reply.payload)
                        if (parsed == null) {
                            Timber.w("wearable.huawei.file cmd=0a04 ack 解析不出 ⇒ 放弃这一轮")
                            failed = true
                            break
                        }
                        ack = parsed
                        lastErrorCode = parsed.errorCode
                        Timber.i(
                            "wearable.huawei.file rx cmd=0a04 code=%d offset=%s",
                            parsed.errorCode,
                            parsed.applyOffset?.toString() ?: "-",
                        )
                        if (!HuaweiFileTransfer.isSuccess(parsed.errorCode)) {
                            Timber.w(
                                "wearable.huawei.file cmd=0a04 失败 code=%d（%s）⇒ 放弃这一轮",
                                parsed.errorCode,
                                HuaweiFileTransfer.describeErrorCode(parsed.errorCode),
                            )
                            failed = true
                            break
                        }
                    }
                    HuaweiFileTransfer.COMMAND_FILE_BLOCK -> {
                        // ⚠⚠⚠ **原始载荷必须打出来** —— 官方 `nbs.java:306-315` 说
                        //   「index 在**第 3 个字节**（前面有 2 个字节的头）」
                        //   ⇒ ⇒ 我们这层**到底剥没剥帧头** ⇒ **只能靠真机日志定死**
                        //   ⇒ ⇒ **前缀 64 字节就够**（和 `0x0A01` 的 `raw=` 同款）。
                        val rawHex = reply.payload.take(FILE_RAW_HEX_DUMP_BYTES)
                            .toByteArray()
                            .toHex()
                        val chunk = HuaweiFileTransfer.parseChunk(
                            reply.payload,
                            expectedDataLength = requestLength,
                        )
                        if (chunk == null) {
                            // ⚠⚠ **宁可解析不出来，也不要崩掉整轮取数** ⇒ 只跳过这一片
                            Timber.w(
                                "wearable.huawei.file rx cmd=0a05 raw=%s 解析不出 ⇒ 跳过这一片（不崩整轮）",
                                rawHex,
                            )
                            continue
                        }
                        assembler.accept(chunk)
                        gotChunk = true
                        Timber.i(
                            "wearable.huawei.file rx cmd=0a05 raw=%s idx=%d len=%d",
                            rawHex,
                            chunk.index,
                            chunk.data.size,
                        )
                    }
                }
                if (failed) break
                // ⚠ 本步可能被大量立即返回的响应消耗掉预算。
                if (wallClock.expired()) {
                    budgetExceeded = true
                    break
                }
                // ⚠ **收全了就停**（分片字节数 == 文件总大小）
                if (assembler.receivedBytes >= info.totalSize) break
                // ⚠ ack 与分片都拿到了 ⇒ 这一块结束
                if (ack != null && gotChunk) break
            }
            if (failed) break
            if (!gotChunk) {
                // ⚠ 这一块**没拿到分片** ⇒ 表侧没给 ⇒ 放弃（**不编造**）
                break
            }
            offset += requestLength
        }
        if (budgetExceeded) {
            // ⚠⚠ **自证日志**：预算耗尽 ⇒ 放弃这一轮（**已取到的照常保留**，不编造、不丢弃）
            Timber.w(
                "wearable.huawei.file 墙钟预算耗尽：已用 %d ms（预算 %d ms）⇒ 放弃这一轮（已取 %d 字节）",
                wallClock.usedMs(),
                wallClock.budgetMs,
                assembler.receivedBytes,
            )
        }

        // ⑤ 0x0A06 传输结束（⚠ **官方不回包** ⇒ 发了就当成了）
        sendTransferEndSafely()

        // ⑥ 收尾：拼字节 + 落盘 + 日志
        val bytes = assembler.assemble()
        val complete = bytes.size.toLong() == info.totalSize && assembler.isContiguous()
        var result = HuaweiFileFetchResult(
            fileType = fileType,
            fileName = fileName,
            expectedSize = info.totalSize,
            crc = info.crc,
            bytes = bytes,
            complete = complete,
            errorCode = lastErrorCode,
            budgetExceeded = budgetExceeded,
            missingChunks = assembler.missingIndexes(assembler.chunkCount),
            outputPath = null,
        )
        // ⚠⭐ **自证日志**：拼包字节数 vs 表侧报的总大小（相等 ⇒ 传输完整）
        Timber.i(
            "wearable.huawei.file fetch done type=%d bytes=%d expect=%d",
            fileType,
            bytes.size,
            info.totalSize,
        )
        if (!complete) {
            Timber.w(
                "wearable.huawei.file 不完整 type=%d bytes=%d expect=%d 缺片=%s 重复=%d 冲突=%d",
                fileType,
                bytes.size,
                info.totalSize,
                result.missingChunks.toString(),
                assembler.duplicateCount,
                assembler.conflictCount,
            )
        }
        // ⚠ **hex dump 前若干字节**（⚠ 私有格式未知 ⇒ 只能先看字节）
        Timber.i(
            "wearable.huawei.file head type=%d hex=%s",
            fileType,
            bytes.take(FILE_HEX_DUMP_BYTES).toByteArray().toHex(),
        )
        val directory = fileOutputDir
        if (directory != null) {
            val path = result.writeTo(directory)
            result = result.copy(outputPath = path)
            Timber.i(
                "wearable.huawei.file saved type=%d path=%s bytes=%d",
                fileType,
                path ?: "-",
                bytes.size,
            )
        }
        return result
    }

    private suspend fun sendTransferEndSafely() {
        Timber.i("wearable.huawei.file tx cmd=0a06")
        try {
            sendCommand(
                HuaweiFileTransfer.COMMAND_TRANSFER_END,
                HuaweiFileTransfer.transferEndPayload(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w("wearable.huawei.file cmd=0a06 发送失败：%s", e.message)
        }
    }

    /**
     * **空结果**（表侧没给 / 没读到 ⇒ **如实记账**，绝不编造）。
     *
     * @param fileType 文件类型。
     * @param fileName 文件名；**没定下来 ⇒ null**。
     * @param expectedSize 表侧报的总大小（**`0` = 没查到**）。
     */
    private fun emptyFileResult(
        fileType: Int,
        fileName: String?,
        expectedSize: Long = 0L,
    ): HuaweiFileFetchResult = HuaweiFileFetchResult(
        fileType = fileType,
        fileName = fileName,
        expectedSize = expectedSize,
        crc = null,
        bytes = ByteArray(0),
        complete = false,
        errorCode = null,
        budgetExceeded = false,
        missingChunks = emptyList(),
        outputPath = null,
    )

    /**
     * **发一条命令并等它的回包**（**超时 / 读失败 ⇒ null**）。
     *
     * @param command 命令字。
     * @param payload 明文载荷（**不含命令字**）。
     * @param timeoutMs 单步等回包的超时。
     * @return 回包；**没等到 ⇒ null**。
     */
    private suspend fun requestAndAwait(
        command: Int,
        payload: ByteArray,
        timeoutMs: Long,
    ): HuaweiPendingResponse? {
        try {
            sendCommand(command, payload)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w("wearable.huawei.file cmd=%04x 发送失败：%s", command, e.message)
            return null
        }
        return awaitAnyResponseOrNull(setOf(command), timeoutMs)
    }

    /**
     * 等**任意一个**指定命令的回包（**超时 / 读失败 ⇒ null**）。
     *
     * ## ⚠ 为什么不用既有的 [awaitResponseOrNull]
     *
     * 文件传输的回包有**两种命令**（`0x0A04` 的 ack 与 `0x0A05` 的分片）
     * ⇒ ⇒ 需要「**等其中之一**」的语义。
     *
     * ## ⚠⚠ 日志**不写在 lambda 里**
     *
     * `Timber` 的 tag 取自「调用栈里第一个非 timber 帧」⇒ 写在 lambda 里
     * ⇒ 那一帧是**合成的 lambda 类** ⇒ logcat 的 tag 不是 `HuaweiSession`
     * ⇒ 用 `adb logcat -s HuaweiSession:V` **根本抓不到**（2026-11-19 真机踩过）
     * ⇒ ⇒ 这里**一条日志都不打**（要打由调用方在**协程体**里打）。
     *
     * @param commands 期望的命令字集合。
     * @param timeoutMs 单步等回包的超时。
     * @param wallClock 可选的整轮墙钟兜底；噪声帧持续立即返回时也能及时退出。
     * @return 回包；**没等到 ⇒ null**。
     */
    private suspend fun awaitAnyResponseOrNull(
        commands: Set<Int>,
        timeoutMs: Long,
        wallClock: HuaweiWallClockBudget? = null,
    ): HuaweiPendingResponse? = try {
        // ⚠⚠ 用**自有的截止时间**（不是 `withTimeoutOrNull`）—— 后者挂在全局
        //   `kotlinx.coroutines.DefaultExecutor` 上 ⇒ 那根线程被卡住时**超时也会失效**
        //   （真机实测：20 s 的超时迟了 343.5 s 才触发）。
        deadline.within(timeoutMs, "file=%s".format(commands.joinToString("|") { "%04x".format(it) })) {
            var found: HuaweiPendingResponse? = null
            val skipped = mutableListOf<Int>()
            while (found == null) {
                if (wallClock?.expired() == true) return@within null
                val frame = channel.readFrame()
                if (frame.command !in commands) {
                    // ⚠ 心跳 / 别的命令的回包 ⇒ 记下来（**在协程体里打**，这里只收集）
                    skipped += frame.command
                    continue
                }
                val decrypted = decryptIfNeeded(frame) ?: return@within null
                // ⚠ 记下「这条命令**真的回过包**」（与既有口径一致）
                respondedCommands += frame.command
                found = HuaweiPendingResponse(
                    command = frame.command,
                    payload = responsePayload(decrypted, frame.command),
                    skipped = skipped.toList(),
                )
            }
            found
        }
    } catch (e: CancellationException) {
        // ⚠⚠ **取消必须原样透传**（上层取消 / 整串 deadline 到点）⇒ 绝不当成「超时」
        throw e
    } catch (e: Exception) {
        // 通道断开 / 读帧异常 ⇒ 视同「没有响应」
        null
    }

    /**
     * **表侧走「新睡眠文件协议」还是「老协议」**。
     *
     * ## ⭐ 判据（官方 `mrn.java:110` / `:214-224`）
     *
     * `0x0131` 回包里 **TLV tag `0x02`** 的值 = 位标志 ⇒ **bit1** 置位
     * ⇒ `isSupportCoreSleepNewFile` = **true**（**新协议**）。
     *
     * ⚠ **位序未二次核验** ⇒ 真机日志里会把**全部位**打出来 ⇒ 一跑就能定死。
     *
     * @return `true` = 新协议；`false` = 老协议；**没读到 ⇒ null**（**不猜**）。
     */
    fun coreSleepNewFileSupport(): Boolean? =
        setBitmapResponse?.let { HuaweiFileTransfer.parseCoreSleepNewFileSupport(it) }

    /**
     * **`0x0131` 的回包**（关联收尾里那条命令的响应）—— 判「新 / 老协议」用。
     *
     * ⚠ **null = 没读到**（收尾没跑 / 表侧没回包）⇒ 判读返回 null（**不猜**）。
     */
    private var setBitmapResponse: ByteArray? = null

    // ------------------------------------------------------------------ 周期刷新（F-WEAR-48 ④）

    /**
     * **本驱动支持按需刷新**（PRD `F-WEAR-48` ④）。
     *
     * ## ⚠⚠ 为什么**必须**是 `true`（2026-11-19 真机查实的缺口）
     *
     * 编排层（`:core:data` 的 `HealthRepositoryImpl.startFetchLoop`）看到 `false`
     * ⇒ **直接 return** ⇒ **取数循环根本不存在**
     * ⇒ 「取不到就等下个周期」**根本不存在** ⇒ 一次失败 = **之后再也不会自动重试**
     * （只有用户手动重连）。
     *
     * ⚠ 华为表是「**按需查询型**」设备（连上后一次性拉历史，**不推流**）
     * ⇒ **必须**由编排层周期性地调 [refreshSnapshot]。
     */
    override val supportsSnapshotRefresh: Boolean = true

    /**
     * **按需刷新一次快照**（**只取自上次以来的新块**）。
     *
     * ## ⚠⚠ 语义（PRD `F-WEAR-48` ④）
     *
     * | 项 | 口径 |
     * |---|---|
     * | **只取新块** | 水位线 = 上次已取到的**最新块的起始秒** ⇒ 取到「不比它新」的块就**停**（多取一块用于确认） |
     * | **失败** | 返回 `false`，**绝不抛异常** ⇒ 编排层「等下个周期」即可 |
     * | **单轮有界** | 截止时间（**自己的定时线程**）+ 墙钟预算（**只读时钟**）⇒ 表息屏时也能按期收手 |
     * | **串行** | 与连接阶段那次取数、与其它任何一轮**共用一把独占锁** ⇒ 同一台设备**同一时刻只有一轮命令在飞** |
     * | **不重复落库** | 已落过的窗口由 `:core:data` 侧的去重键挡下（**这里不管**） |
     *
     * @return `true` = 这一轮取到了新数据；`false` = 没取到（表息屏 / 超时 / 链路断了）。
     */
    override suspend fun refreshSnapshot(): Boolean {
        // ⚠⚠ **绝不抛异常**（`DeviceSession` 的契约：失败返回 `false`）
        return try {
            // ⚠ **单轮有界**：截止时间（**自己的定时线程** ⇒ 不依赖全局定时器）
            val result = deadline.within(refreshTotalBudgetMs, "刷新整轮") { refreshRound() }
            if (result == null) {
                // ⚠ **到点** ⇒ 取消了这一轮（表息屏 / 链路半死）⇒ 本轮没取到
                Timber.w(
                    "wearable.huawei.deadline 刷新整轮超时（%d ms）⇒ 放弃这一轮（等下个周期）",
                    refreshTotalBudgetMs,
                )
                false
            } else {
                result
            }
        } catch (e: CancellationException) {
            // ⚠⚠ **取消必须原样透传**（上层取消 / 整串 deadline 到点）⇒ 绝不当成「没取到」
            throw e
        } catch (e: Throwable) {
            Timber.w(e, "wearable.huawei.fail 刷新失败（不抛 ⇒ 等下个周期）")
            false
        }
    }

    /**
     * **刷新的一轮**（**只取新块**）。
     *
     * ⚠ **锁在 [fetchMinuteSamples] 里拿** ⇒ 与连接阶段那次取数**串行**
     *   （同一台设备同一时刻只能有一轮命令在飞 —— `AmbientFetchLoop` 的 KDoc 也这么写）。
     */
    private suspend fun refreshRound(): Boolean {
        val now = System.currentTimeMillis() / 1000
        // ⚠ **查块数的窗口与连接阶段那次一致** ⇒ 表侧回的「块数」口径不变（**绝对块号**）
        val samples = fetchMinuteSamples(
            startUnixSeconds = now - RECENT_FETCH_DAYS * 24 * 3600L,
            endUnixSeconds = now,
            maxBlocks = MAX_FETCH_BLOCKS,
            responseTimeoutMs = refreshResponseTimeoutMs,
            totalTimeoutMs = refreshTotalBudgetMs,
            // ⚠⚠ **只取新块**（不重拉全量）
            onlyNewBlocks = true,
        )
        if (samples.isEmpty()) {
            // ⚠ **不是错误**：表息屏 / 这一轮本来就没有新块 ⇒ 等下个周期
            //   （编排层那边也会记一条 ⇒ 这里只记 info ⇒ 不刷 WARN）
            Timber.i("wearable.huawei.fetch 刷新没取到新块 ⇒ 等下个周期")
            return false
        }
        // ⚠ 放进缓冲 ⇒ 由样本流发出（订阅者可能早就订阅了 ⇒ 这里必须能「补发」）
        offerFetchedSamples(samples)
        return true
    }

    /**
     * 取**一块**分钟数据（`0x070B`）。
     *
     * ⚠ **把响应的原始字节打进日志** —— 分钟块的嵌套层级（`0x81` → `0x84` → `{5,6}`）
     * 目前**只有手工构造的向量**、**没有真机数据** ⇒ 首次真机跑必须用原始字节校准解析器。
     * 日志只打**业务明文**（不含任何密钥）⇒ 安全。
     * @param index 块号（0 起；**越大越新** —— 2026-11-19 真机实测）。
     * @param timeoutMs 单步等回包的超时。
     * @return 这一块（**含块起始秒** —— 用来定「哪一块更新」）；**null** = **表侧没回包**
     *   （⇒ 调用方据此判断「要不要放弃」）；**records 为空** = 回了包但这一块没有分钟条目。
     */
    private suspend fun fetchMinuteBlock(
        index: Int,
        timeoutMs: Long,
    ): HuaweiFetchedBlock? {
        try {
            sendCommand(
                HuaweiBusinessCommand.COMMAND_MINUTE_BLOCK,
                HuaweiBusinessCommand.minuteBlockPayload(index),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w("wearable.huawei.fetch block=%d 发送失败：%s", index, e.message)
            return null
        }
        val payload = awaitResponseOrNull(
            HuaweiBusinessCommand.COMMAND_MINUTE_BLOCK,
            timeoutMs,
            logTag = "fetch",
        )
        if (payload == null) {
            Timber.w("wearable.huawei.fetch block=%d 无响应", index)
            return null
        }
        // ⚠ 原始字节（首次真机跑用它校准解析器）
        // ⚠ 第三轮审阅修复（N-WEAR-03）：块载荷可达数 KB，全量 hex 与全仓截断口径不一致
        //   ⇒ 只打前 64 字节（与 `FILE_RAW_HEX_DUMP_BYTES` 同口径，够认结构、不刷屏）。
        val rawDumpLen = minOf(payload.size, FILE_RAW_HEX_DUMP_BYTES)
        Timber.i(
            "wearable.huawei.fetch block=%d raw=%s",
            index,
            payload.copyOfRange(0, rawDumpLen).toHex(),
        )
        val records = HuaweiMinuteData.parseBlock(payload)
        // ⚠ **块起始秒**（表侧给的）⇒ 用来判「哪一块更新」（日志里的 newestMs）
        val startSeconds = HuaweiBusinessCommand.parseMinuteBlockStartSeconds(payload)
        Timber.i(
            "wearable.huawei.fetch block=%d minutes=%d start=%s",
            index,
            records.size,
            records.firstOrNull()?.timeMs?.toString() ?: "null",
        )
        return HuaweiFetchedBlock(index = index, startSeconds = startSeconds, records = records)
    }

    /**
     * ## 产出哪些量
     *
     * | 量 | 产出？ | 依据 |
     * |---|---|---|
     * | 心率 | ✅ | 单位无歧义（bpm） |
     * | 血氧 | ✅ | 单位无歧义（%） |
     * | **步数** | ✅ | **每分钟增量**（真机 8760 个分钟样本实证）⇒ **本层累加成累计值**再出 |
     * | **活动距离** | ✅ | **每分钟增量**、单位**米** ⇒ 累加成累计值（PRD `F-WEAR-46`） |
     * | **活动卡路里** | ✅ | **每分钟增量**、原始值是**小卡** ⇒ **÷1000** 成千卡后累加（PRD `F-WEAR-47`） |
     *
     * ## ⚠⚠ 步数 / 卡路里 / 距离是「**每分钟增量**」，**不是累计值**（口径纠正，2026-11-19）
     *
     * **真机实证**（GT 3 Pro，183 块 / 8760 个分钟样本）：
     *
     * ```
     * 11-14 04:52  steps=84  cal=3128 dist=64
     * 11-14 04:53  steps=109 cal=5169 dist=78
     * 11-14 04:54  steps=55  cal=2155 dist=79
     * 11-14 04:55  steps=76  cal=4000 dist=60
     * ```
     *
     * ⇒ **上下波动**（84→109→55→76）⇒ 累计值不可能这样 ⇒ **每分钟增量**。
     *
     * ⚠ **旧结论「累计值」是错的**（当时只看两条样本，`calories=194 / distance=19` 递增属巧合）。
     *
     * ### 单位（已确证）
     *
     * | 量 | 原始值 | 换算 | 交叉验证 |
     * |---|---|---|---|
     * | 步数 | 40~134 | 步 每分钟 | 与距离的比值恒定 |
     * | 距离 | 22~94 | **米** 每分钟 | **0.72 m 每步**（典型步幅 0.6~0.8）⇒ **不是厘米**（厘米会是 72） |
     * | 卡路里 | 2155~7000 | **千卡 除以 1000**（原始值是「小卡」） | **0.037~0.052 kcal 每步**（典型步行 0.04~0.08） |
     *
     * ### ⇒ 为什么驱动层要**累加**
     *
     * 仲裁层把步数当**累计量**（`MetricClass.STEPS.isCumulative = true`），
     * 窗口值由 `SUM_DELTA`（相邻两点之差）算出 ⇒ **要求源报的是累计值**。
     *
     * ⇒ **表侧报增量、手机侧报累计** ⇒ 两者**口径不同**，不能直接比大小、也不能直接喂 `SUM_DELTA`
     * （否则 115−84 会被当成增量 31 ⇒ 完全错）。
     *
     * ⇒ **本层把增量累加成累计值**（[stepCumulative]）⇒ 与手机侧**同口径** ⇒
     * 仲裁能正常「选源 + 记录期冻结」（`F-WEAR-28`），`SUM_DELTA` 也能正常算窗口增量。
     *
     * ⚠ 累加**跨会话不延续**（进程重启 ⇒ 从本次会话的第一条重新累加）⇒
     * 与手机侧计数器**原点不同** —— 两者是**不同的源**、各自独立 ✓
     * （`SUM_DELTA` 的基线也按 (指标 × 源) 分开挂 ⇒ 不会互相污染）。
     *
     * ⚠ [origin] 用 [SampleOrigin.DEVICE_SNAPSHOT] —— 分钟块是「**按需查询**得到的历史读数」，
     * **不是实时流** ⇒ 新鲜度窗口按快照口径（[FreshnessPolicy]），
     * 且界面要标注**测量时刻**（否则用户会以为这是此刻测的）。
     */
    private fun HuaweiMinuteRecord.toHealthSamples(nowMs: Long): List<HealthSample> {
        val out = mutableListOf<HealthSample>()
        heartRateBpm?.let { bpm ->
            if (bpm in 1..250) {
                // ⚠ 拉到**真的有值**的心率 ⇒ 这台设备**支持**心率（经验判定）
                pulledCapabilities += HealthCapability.HEART_RATE
                out += sample(
                    capability = HealthCapability.HEART_RATE,
                    value = bpm.toDouble(),
                    receivedAtMs = nowMs,
                    measuredAtMs = timeMs,
                    origin = SampleOrigin.DEVICE_SNAPSHOT,
                )
            }
        }
        spo2Percent?.let { percent ->
            if (percent in 1..100) {
                pulledCapabilities += HealthCapability.SPO2
                out += sample(
                    capability = HealthCapability.SPO2,
                    value = percent.toDouble(),
                    receivedAtMs = nowMs,
                    measuredAtMs = timeMs,
                    origin = SampleOrigin.DEVICE_SNAPSHOT,
                )
            }
        }
        stepCount?.let { steps ->
            // ⚠⚠ **审查修复：STD-1-14** —— 官方 `mdi.b(int,int)` 第一行就是
            //   `if (i2 <= 0) return false;` ⇒ ⇒ **任何 ≤ 0 的值都判无效**
            //   ⇒ ⇒ 这里也按 **≤ 0 不产出样本**（原先 `>= 0` 会把 `0` 当有效值产出）。
            if (steps > 0) {
                // ⚠ 表侧报的是「**这一分钟**走了多少步」⇒ **先累加成累计值**再出
                //   （仲裁层按累计量口径处理 ⇒ 与手机侧同源同口径）
                stepCumulative += steps
                // ⚠ 拉到**真的有值**的步数 ⇒ 这台设备**支持**步数（经验判定）
                pulledCapabilities += HealthCapability.STEPS
                out += sample(
                    capability = HealthCapability.STEPS,
                    value = stepCumulative,
                    receivedAtMs = nowMs,
                    measuredAtMs = timeMs,
                    origin = SampleOrigin.DEVICE_SNAPSHOT,
                )
            }
        }
        if (calories != null || distance != null) {
            // ⚠ **活动距离 / 活动卡路里**（2026-11-19 所有者裁定纳入设备能力，PRD F-WEAR-46/47）
            //   ⇒ 表侧报**每分钟增量** ⇒ 这里**累加成累计值**再出（与手机侧同口径）
            // ⚠⚠ **审查修复：STD-1-14** —— 与步数同理：**≤ 0 判无效**（官方 `mdi.b` 口径）
            distance?.let { meters ->
                if (meters > 0) {
                    distanceCumulative += meters
                    pulledCapabilities += HealthCapability.DISTANCE
                    out += sample(
                        capability = HealthCapability.DISTANCE,
                        value = distanceCumulative,
                        receivedAtMs = nowMs,
                        measuredAtMs = timeMs,
                        origin = SampleOrigin.DEVICE_SNAPSHOT,
                    )
                }
            }
            calories?.let { rawCal ->
                if (rawCal > 0) {
                    // ⚠ **小卡 → 千卡**（÷1000）
                    val kcal = rawCal / 1000.0
                    caloriesCumulative += kcal
                    pulledCapabilities += HealthCapability.CALORIES
                    out += sample(
                        capability = HealthCapability.CALORIES,
                        value = caloriesCumulative,
                        receivedAtMs = nowMs,
                        measuredAtMs = timeMs,
                        origin = SampleOrigin.DEVICE_SNAPSHOT,
                    )
                }
            }
        }
        return out
    }

    /**
     * 开测量。
     *
     * ⚠ **当前没有任何确证过的业务命令** ⇒ 一律返回 `false`
     * （**不能假装开了** —— 上层会以为在采集，实际没有数据）。
     */
    override suspend fun startMeasurement(capability: HealthCapability): Boolean {
        Timber.w("wearable.huawei.frame startMeasurement 未实现（能力=%s）", capability)
        return false
    }

    /**
     * **跑官方关联收尾序列**（握手成功后调用）。
     *
     * ## 为什么需要它
     *
     * 握手只完成「互相认证」；手表要收到设备信息 / 时间 / 能力 / 位图 / 账号 /
     * 主设备 / 表状态这一串业务命令，才会离开「扫描手表二维码添加设备」的配对界面。
     *
     * ## ⚠⚠ **逐条发、逐条等**（2026-11-19 真机实测的 P1 修复）
     *
     * ### 旧实现为什么让「结果码」**永远读不到**
     *
     * 旧实现前几步 `awaitResponse = false` ⇒ `0x0107` / `0x0105` / `0x0102` / `0x0103`
     * 在 **4 ms 内连发**，然后才去等 `0x0137` 的回包 ⇒
     * **表侧其实每条都回了**（真机 raw 帧可见），但那些回包在等 `0x0137` 时
     * 被当成「非响应帧」**丢掉**：
     *
     * ```
     * tail 跳过非响应帧 cmd=0102（等 0137）
     * tail 跳过非响应帧 cmd=0107（等 0137）
     * tail 跳过非响应帧 cmd=0105（等 0137）
     * tail 跳过非响应帧 cmd=0105（等 0137）
     * tail 跳过非响应帧 cmd=0103（等 0137）
     * ```
     *
     * ⇒ 结果码**从来没被读到** ⇒ `tail done steps=13 ok=0` 永远是 0
     * ⇒ 收尾的成功 / 失败判定**完全失真**。
     *
     * ⇒ 现在**每条命令发完就等它自己的回包**（官方时序本身就是「请求 → 响应」链）
     * ⇒ 顺带解决了「乱序回包对不上号」的问题（一次只发一条 ⇒ 回包只可能属于它）。
     *
     * ### ⚠ 代价：整串会变慢 ⇒ **必须封顶**
     *
     * - **单步超时** [ASSOCIATION_STEP_TIMEOUT_MS]（1.5 s）—— 逐条等 ⇒ **表息屏时每步都超时**；
     * - **整串上限** [ASSOCIATION_TOTAL_TIMEOUT_MS]（18 s）—— 驱动侧另有 20 s 的外层兜底；
     * - **收尾失败绝不阻断连接**（见 [HuaweiHealthDriver.connect]）。
     *
     * ## 容错（**收尾失败绝不阻断连接**）
     *
     * - 写失败 ⇒ 记日志、**继续下一条**；
     * - 等不到回包（超时 / 读帧失败）⇒ 记 `wearable.huawei.tail cmd=%04x timeout`、
     *   **不抛异常**、继续；
     * - `0x0131` 的位图**只能来自 `0x0137` 的响应** ⇒ 拿不到就**跳过并 warn**，
     *   **绝不编造位图**；
     * - 整串超时 ⇒ **没跑完的步骤不再执行**（如实记账：正在等回包的那一步记
     *   「整串超时（等回包时被掐断）」、后面的记「整串超时未执行」）⇒
     *   **绝不超上限**、**也绝不假装跑过**。
     *
     * @param accountId 华为账号 ID（`huid`；`null` = 没登录）。
     * @param deviceName 主设备名（`0x013E` 用）。
     * @param responseTimeoutMs 单步等回包的超时（默认 [ASSOCIATION_STEP_TIMEOUT_MS]）。
     * @param totalTimeoutMs **整串**的时限（默认 [ASSOCIATION_TOTAL_TIMEOUT_MS]）。
     * @return 每一步的执行结果（**包括被跳过的步骤**）。
     */
    suspend fun runAssociation(
        accountId: String?,
        deviceName: String,
        responseTimeoutMs: Long = ASSOCIATION_STEP_TIMEOUT_MS,
        totalTimeoutMs: Long = ASSOCIATION_TOTAL_TIMEOUT_MS,
    ): List<HuaweiAssociationOutcome> = frameLock.withLock {
        // ⚠⚠ **整轮独占通道**（发命令 → 等回包）⇒ 不会被样本流领走回包
        runAssociationRound(accountId, deviceName, responseTimeoutMs, totalTimeoutMs)
    }

    /** 收尾序列的**本体**（**调用方已持有独占锁**）。 */
    private suspend fun runAssociationRound(
        accountId: String?,
        deviceName: String,
        responseTimeoutMs: Long,
        totalTimeoutMs: Long,
    ): List<HuaweiAssociationOutcome> {
        val outcomes = mutableListOf<HuaweiAssociationOutcome>()
        // `0x0137` 响应里的位图（原始字节）—— 给 `0x0131` 用；没拿到就保持 null
        var bitmap: ByteArray? = null
        val steps = HuaweiAssociationTail.steps(accountId = accountId, deviceName = deviceName)
        // ⚠ **当前**正在执行的步下标（整串超时时用它算「还剩几步没记账」）
        var currentPosition = 0
        // ⚠⚠ **墙钟预算**（**不依赖任何定时器**）—— 截止时间靠定时线程，
        //   而定时线程也可能被第三方 SDK 卡住 ⇒ 必须再有一条**只读时钟**的兜底。
        val wallClock = HuaweiWallClockBudget(nowNs, totalTimeoutMs)
        // ⚠ **墙钟到点时从哪一步起不再执行**（null = 没到点）
        var wallClockStoppedAt: Int? = null
        Timber.i(
            "wearable.huawei.tail start steps=%d stepTimeout=%dms totalTimeout=%dms",
            steps.size,
            responseTimeoutMs,
            totalTimeoutMs,
        )

        // ⚠⚠ **整串封顶**：外层截止时间到点就把整串掐断
        //   ⇒ **表息屏（每步都等超时）也不会超过 [totalTimeoutMs]**。
        // ⚠⚠ 用**自有的截止时间**（不是 `withTimeoutOrNull`）—— 后者挂在全局
        //   `kotlinx.coroutines.DefaultExecutor` 上 ⇒ 那根线程被卡住时**超时也会失效**
        //   （真机实测：20 s 超时迟了 343.5 s 才触发 ⇒ 连接流程挂 5 分 43 秒）。
        // ⚠ 超时是**预期分支** ⇒ 返回 `null`，**不抛异常**。
        val finished = deadline.within(totalTimeoutMs, "整串") {
            for ((position, step) in steps.withIndex()) {
                currentPosition = position
                // ⚠⚠ **每一步之前**查墙钟 ⇒ 超了**立刻**放弃这一轮（**不再往下发命令**）
                if (wallClock.expired()) {
                    wallClockStoppedAt = position
                    break
                }
                // ⚠ `0x0131` 的载荷在 steps() 里只是占位（位图来自响应）
                val payload = if (step.command == HuaweiBusinessCommand.COMMAND_SET_BITMAP) {
                    val known = bitmap
                    if (known == null || known.isEmpty()) {
                        Timber.w(
                            "wearable.huawei.tail cmd=%04x skipped（0x0137 没给位图 ⇒ 不编造）",
                            step.command,
                        )
                        outcomes += HuaweiAssociationOutcome(
                            command = step.command,
                            resultCode = null,
                            skipped = true,
                            reason = "无 0x0137 位图",
                        )
                        continue
                    }
                    HuaweiBusinessCommand.setBitmapPayload(known)
                } else {
                    step.payload
                }

                try {
                    sendCommand(step.command, payload)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // ⚠ 单步写失败 ⇒ 记日志后继续（不阻断整串收尾）
                    Timber.w("wearable.huawei.tail cmd=%04x write failed：%s", step.command, e.message)
                    outcomes += HuaweiAssociationOutcome(
                        command = step.command,
                        resultCode = null,
                        skipped = false,
                        reason = "写失败：${e.message}",
                    )
                    continue
                }

                if (!step.awaitResponse) {
                    // 官方明确不回包（`0x013E`）⇒ 发了就当成了
                    outcomes += HuaweiAssociationOutcome(step.command, null, skipped = false, reason = null)
                    continue
                }

                // ⚠ **逐条等自己的回包**（旧的「连发 5 条再等最后一条」会把回包全丢掉）
                val response = awaitResponseOrNull(step.command, responseTimeoutMs)
                if (response == null) {
                    Timber.w("wearable.huawei.tail cmd=%04x timeout", step.command)
                    outcomes += HuaweiAssociationOutcome(
                        command = step.command,
                        resultCode = null,
                        skipped = false,
                        reason = "无响应（超时 / 读帧失败）",
                    )
                    continue
                }

                if (step.command == HuaweiBusinessCommand.COMMAND_SET_BITMAP) {
                    // ⚠ `0x0131` 的回包里有「睡眠文件协议」的标志位（官方 `mrn.java:110`）
                    //   ⇒ **留原始字节** ⇒ 判「新 / 老协议」时用（**不额外发命令**）。
                    setBitmapResponse = response
                }

                val resultCode = HuaweiBusinessCommand.parseResultCode(response)
                if (step.command == HuaweiBusinessCommand.COMMAND_DEVICE_INFO) {
                    // ⚠ **`0x0107` 的响应就是设备信息**（型号 / 固件版本 / 序列号 / MAC）
                    //   ⇒ 这里**第一次**把它解析出来（此前只当「回过包」用 ⇒ 三项全是空的）。
                    //   ⚠ 解析不出来就**如实记 null** ⇒ 界面显示「未读取到」（**绝不编造**）。
                    val info = HuaweiDeviceInfoParser.parse(response)
                    if (info == null) {
                        Timber.w(
                            "wearable.huawei.dev cmd=0107 响应解析不出来 ⇒ 型号 / 固件 / 标识显示「未读取到」",
                        )
                    } else {
                        parsedDeviceInfo = info
                        Timber.i(
                            "wearable.huawei.dev 型号=%s 固件=%s 标识=%s",
                            info.modelName,
                            info.softwareVersion,
                            info.identifier,
                        )
                    }
                }
                if (step.command == HuaweiBusinessCommand.COMMAND_EXTENDED_BITMAP) {
                    // ⚠ 解析只用于**诊断与校验**：真正给 0x0131 的是原始位图字节
                    val bits = HuaweiBusinessCommand.parseExtendedBitmap(response)
                    val bytes = bitmapBytesOf(response)
                    if (bytes == null || bytes.isEmpty()) {
                        Timber.w(
                            "wearable.huawei.tail cmd=%04x 响应里没有位图 ⇒ 0x0131 将被跳过",
                            step.command,
                        )
                    } else {
                        bitmap = bytes
                        Timber.i(
                            "wearable.huawei.tail cmd=%04x bitmap len=%d bits=%d",
                            step.command,
                            bytes.size,
                            bits.size,
                        )
                    }
                }
                outcomes += HuaweiAssociationOutcome(
                    command = step.command,
                    resultCode = resultCode,
                    skipped = false,
                    // ⚠ **收到回包 ≠ 判定成功**：结果码约定**按命令不同**
                    //   （实测：`0x0135` / `0x0717` / `0x0724` 回 `7f 04 00 01 86 a0` = 100000；
                    //   而 `0x013D` 回 `01 01 02` ⇒ 没有 `0x7F` 形态的结果码）
                    // ⇒ 解不出结果码时**如实记下**，不假装成功、也不假装失败。
                    reason = if (resultCode == null) {
                        "有响应，但该命令的结果码不是 0x7F 形态（无法判定成功与否）"
                    } else {
                        null
                    },
                )
                // ⚠⚠ **每一步之后**再查一次墙钟 ⇒ 这一步可能等了很久（表息屏 ⇒ 1.5 s/步）
                //   ⇒ 超了**立刻**放弃这一轮（**不再往下发命令**）。
                if (wallClock.expired()) {
                    wallClockStoppedAt = position + 1
                    break
                }
            }
            true
        } ?: false

        if (!finished) {
            // ⚠ 整串超时 ⇒ **没跑完的步骤不再执行**（如实记账，绝不假装跑过）
            // ⚠ `currentPosition` 这一步**正在等回包**时被掐断 ⇒ 它**已经发出去了**
            //   但没拿到结果 ⇒ 记成「超时未完成」（**不是**「被跳过」）。
            val cancelled = currentPosition.coerceIn(0, steps.size - 1)
            if (cancelled < steps.size) {
                Timber.w(
                    "wearable.huawei.tail 整串超时（%dms）⇒ 第 %d 步未完成、剩余 %d 步不再执行",
                    totalTimeoutMs,
                    cancelled,
                    (steps.size - cancelled - 1).coerceAtLeast(0),
                )
                outcomes += HuaweiAssociationOutcome(
                    command = steps[cancelled].command,
                    resultCode = null,
                    skipped = false,
                    reason = "整串超时（等回包时被掐断）",
                )
                for (rest in steps.drop(cancelled + 1)) {
                    outcomes += HuaweiAssociationOutcome(
                        command = rest.command,
                        resultCode = null,
                        skipped = true,
                        reason = "整串超时未执行",
                    )
                }
            }
        } else {
            // ⚠⚠ **墙钟预算耗尽**（截止时间的定时线程也可能被卡住 ⇒ 只读时钟兜底）
            //   ⇒ 剩余步骤**不再执行**（**如实记账**，绝不假装跑过）。
            val stoppedAt = wallClockStoppedAt
            if (stoppedAt != null) {
                Timber.w(
                    "wearable.huawei.deadline 整串墙钟预算耗尽：已用 %d ms（预算 %d ms）" +
                        "⇒ 第 %d 步起不再执行",
                    wallClock.usedMs(),
                    wallClock.budgetMs,
                    stoppedAt,
                )
                for (rest in steps.drop(stoppedAt)) {
                    outcomes += HuaweiAssociationOutcome(
                        command = rest.command,
                        resultCode = null,
                        skipped = true,
                        reason = "整串超时未执行",
                    )
                }
            }
        }
        // ⚠⚠ **日志必须打在 lambda 之外** —— `Timber` 的 tag 取自「调用栈里第一个非 timber 帧」
        //   ⇒ 写在 `deadline.within { }` 的 lambda 里 ⇒ 那一帧是**合成的 lambda 类**
        //   ⇒ logcat 的 tag 不是 `HuaweiSession` ⇒ `adb logcat -s HuaweiSession:V` **抓不到**
        //   （2026-11-19 真机踩过）⇒ ⇒ 这里在**协程体**里打。
        val sleepFlags = setBitmapResponse?.let { HuaweiFileTransfer.parseCoreSleepFlags(it) }
        Timber.i(
            "wearable.huawei.file sleepProto flags=%s newFile=%s",
            sleepFlags?.toHex() ?: "-",
            coreSleepNewFileSupport()?.toString() ?: "-",
        )
        return outcomes
    }

    /** 关闭会话（**幂等**）：关通道（连带关传输层）。 */
    override fun close() {
        channel.close()
    }

    /**
     * **发一条业务命令**（加密信封 + 写帧）。
     *
     * - IV = **16 字节全随机**（type=4 设备 ⇒ 每帧重新随机；**同一 IV 复用 = GCM 灾难**）；
     * - 信封由 [HuaweiCryptoChannel.encrypt] 拼（`0x7c/0x7d/0x7e` + 命令字 2 字节），
     *   **不另写一份**；
     * - 日志**只打命令字与明文长度**（**绝不打明文内容**）。
     */
    private suspend fun sendCommand(command: Int, payload: ByteArray) {
        val iv = ByteArray(HuaweiCryptoChannel.IV_BYTES)
        IV_RANDOM.nextBytes(iv)
        val frame = HuaweiCryptoChannel.encrypt(
            dataKey = keys.dataKey,
            command = command,
            plainTlvPayload = payload,
            iv = iv,
        )
        channel.writeFrame(frame)
        Timber.i("wearable.huawei.tx cmd=%04x len=%d", command, payload.size)
    }

    /**
     * 等一条**指定命令**的回包（超时 / 读失败 ⇒ `null`，**不抛异常**）。
     *
     * 收到别的心跳 / 推送帧 ⇒ **继续读**（它们不是这一条的响应）。
     *
     * @param logTag 日志前缀标签（`tail` = 关联收尾；`fetch` = 取数）—— 两条流程共用同一段读帧逻辑。
     */
    private suspend fun awaitResponseOrNull(
        command: Int,
        timeoutMs: Long,
        logTag: String = "tail",
    ): ByteArray? = try {
        // ⚠⚠ 用**自有的截止时间**（不是 `withTimeoutOrNull`）—— 后者挂在全局
        //   `kotlinx.coroutines.DefaultExecutor` 上 ⇒ 那根线程被卡住时**超时也会失效**
        //   （真机实测：20 s 的超时迟了 343.5 s 才触发 ⇒ 连接流程挂 5 分 43 秒）。
        // ⚠ 超时是**预期分支**（收尾序列不该因为表侧不回包就把整串打断）⇒ 返回 `null`，**不抛异常**。
        deadline.within(timeoutMs, "cmd=%04x".format(command)) {
            var found: ByteArray? = null
            while (found == null) {
                val frame = channel.readFrame()
                if (frame.command != command) {
                    Timber.i(
                        "wearable.huawei.%s 跳过非响应帧 cmd=%04x（等 %04x）",
                        logTag,
                        frame.command,
                        command,
                    )
                    continue
                }
                val decrypted = decryptIfNeeded(frame)
                if (decrypted == null) {
                    // ⚠ 解密失败 = 本步失败 ⇒ 交给调用方记 outcome
                    //   （⚠ 返回 null = 「本步无响应」⇒ 与「超时」同一结论）
                    Timber.w("wearable.huawei.%s cmd=%04x 解密失败 ⇒ 本步无响应", logTag, command)
                    return@within null
                }
                // ⚠ 记下「这条命令**真的回过包**」⇒ 用于**经验判定**设备支持哪些能力
                //   （华为的能力位图需要官方顺序表才有意义 ⇒ 我们改用「要到了就算支持」）
                respondedCommands += command
                found = responsePayload(decrypted, command)
            }
            found
        }
    } catch (e: CancellationException) {
        // ⚠⚠ **取消必须原样透传**（上层 deadline 到点 / 调用方取消）⇒ 绝不当成「超时」吞掉
        throw e
    } catch (e: Exception) {
        // 通道断开 / 读帧异常 ⇒ 视同「没有响应」（**不阻断收尾**）
        Timber.w("wearable.huawei.%s cmd=%04x 读帧失败：%s", logTag, command, e.message)
        null
    }

    /**
     * 从解出来的帧里取**业务响应载荷**（TLV 字节）。
     *
     * ## ⚠ 加密响应的明文**就是 TLV 体**，**没有内层命令字**（2026-11-19 真机实测）
     *
     * 真机拿到的三份明文：
     * - `0x070A` 响应 → `81 04 02 02 00 0f`（= 容器 `0x81` 里放「块数 = 15」）
     * - `0x070B` 响应 → `81 83 0d 02 02 00 07 03 04 6a fe 17 e8 84 06 …`
     * - `0x013D` 响应 → `01 01 02`
     *
     * ⇒ **每一条都以 TLV 头（`0x81` / `0x01`）开头**，前 2 字节**不是**命令字
     * ⇒ 此前「明文自带命令字」的假设（假设 A）**被真机推翻**：
     * 若照旧剥掉前 2 字节，`81 04` 会被当成命令字吃掉 ⇒ **真数据被毁**。
     *
     * @param expectedCommand 期望的命令字（**仅用于日志**；不参与剥离）。
     */
    private fun responsePayload(frame: DecryptedFrame, expectedCommand: Int): ByteArray =
        when (frame) {
            is DecryptedFrame.Plain -> frame.bytes
            is DecryptedFrame.Encrypted -> frame.payload().raw
        }

    /**
     * 取 `0x0137` 响应里的**原始位图字节**（`tag=0x01` 的值）。
     *
     * ⚠ 与 [HuaweiBusinessCommand.parseExtendedBitmap] 同一个 TLV 口径；
     * 后者返回「置位的 bit 序号全集」，**无法还原尾部的零字节**
     * ⇒ 给 `0x0131` 用**原始字节**，不自己重建位图。
     */
    private fun bitmapBytesOf(payload: ByteArray): ByteArray? {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return null
        // 0x0137 响应：TLV tag=0x01 的值就是位图（见 parseExtendedBitmap）
        return HuaweiTlvCodec.find(tlvs, 0x01)?.value
    }

    /**
     * 解密一帧（**只有加密容器才解**）。
     *
     * ## 判定与流程（2026-11-18 真机实测）
     *
     * 1. **判定**：TLV 里**同时有** `0x7c` / `0x7d` / `0x7e` ⇒ **加密帧**；
     *    否则 ⇒ 明文帧（载荷原样返回）；
     * 2. **算法**：`0x7c` 的值（**1 = AES-GCM**；其它 ⇒ 记日志「未知算法」并**放弃**，**不崩**）；
     * 3. **解密**：**先 `dataKey`，解不开再试 `sessionKey`** ⇒ 日志里记**命中哪个密钥**；
     * 4. **失败**：记日志、**丢弃这一帧**（不产出任何东西）。
     *
     * @return 这一帧的明文；**解密失败 ⇒ null**（丢弃该帧）。
     */
    private fun decryptIfNeeded(frame: HuaweiFrame): DecryptedFrame? {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes) ?: return null
        if (!HuaweiEncryptedEnvelopeCodec.isEncrypted(tlvs)) {
            // 明文帧：载荷（去掉命令字）就是业务 TLV
            // ⚠ 命令字**已被帧层剥掉** ⇒ 这里**没有内层命令字**（别把第一个 TLV 的头两字节当命令字）
            return DecryptedFrame.Plain(frame.tlvBytes)
        }
        val envelope = HuaweiEncryptedEnvelopeCodec.of(tlvs)
        if (envelope == null) {
            Timber.w("wearable.huawei.fail cmd=%04x 信封解析失败 ⇒ 放弃这一帧", frame.command)
            return null
        }
        return when (val outcome = HuaweiDataChannel.decrypt(envelope, keys.dataKey, keys.sessionKey)) {
            is HuaweiDecryptOutcome.Decrypted -> {
                logDecrypted(frame.command, outcome)
                DecryptedFrame.Encrypted(outcome.plain)
            }
            is HuaweiDecryptOutcome.UnknownAlgorithm -> {
                // ⚠ 未知算法 ⇒ **放弃**（不猜、不崩）
                Timber.w(
                    "wearable.huawei.enc cmd=%04x algo=%d 未知算法 ⇒ 放弃解密",
                    frame.command,
                    outcome.algorithm,
                )
                null
            }
            is HuaweiDecryptOutcome.Failed -> {
                Timber.w("wearable.huawei.fail cmd=%04x 解密失败：%s", frame.command, outcome.reason)
                null
            }
        }
    }

    /**
     * **一帧解完之后的样子**（区分「明文帧」与「加密帧解出来的明文」）。
     *
     * ⚠ 两者**载荷的来源不同** ⇒ **内层命令字的有无也不同**（见 [HuaweiPlainPayload]）。
     */
    private sealed interface DecryptedFrame {

        /** 这一帧的载荷。 */
        fun payload(): HuaweiPlainPayload

        /** **明文帧**：命令字已被帧层剥掉 ⇒ 载荷就是业务 TLV。 */
        data class Plain(val bytes: ByteArray) : DecryptedFrame {
            override fun payload(): HuaweiPlainPayload = HuaweiPlainPayload.ofTlv(bytes)
        }

        /** **加密帧**：解出来的明文 ⇒ **可能有内层命令字**（假设 A）。 */
        data class Encrypted(val bytes: ByteArray) : DecryptedFrame {
            override fun payload(): HuaweiPlainPayload = HuaweiPlainPayload.of(bytes)
        }
    }

    /**
     * 记一条**解密成功**的日志（**业务明文**，不是密钥 ⇒ 可以打）。
     *
     * ⚠ **绝不**打 `sessionKey` / `dataKey` / `pinCode` / `authCode` 的**值**
     * （仓库纪律：只打长度与校验结果）⇒ 这里只打**命中的密钥名**。
     *
     * 日志格式（抓真机数据用）：
     * `wearable.huawei.enc cmd=%04x key=%s layout=%s plain=%s text=%s %s`
     */
    private fun logDecrypted(command: Int, outcome: HuaweiDecryptOutcome.Decrypted) {
        val payload = HuaweiPlainPayload.of(outcome.plain)
        Timber.i(
            "wearable.huawei.enc cmd=%04x key=%s layout=%s plain=%s text=%s %s",
            command,
            outcome.keyName,
            outcome.layout.wire,
            payload.hex(),
            payload.printableText(),
            payload.describe(),
        )
    }

    /**
     * 解析业务命令 → 样本。
     *
     * ⚠ **当前为空**（业务命令语义未确证）⇒ **一律不产出样本**。
     */
    private fun parseSamples(command: Int, payload: HuaweiPlainPayload): List<HealthSample> =
        HuaweiHealthCommands.parse(command, payload)

    companion object {

        /**
         * 收尾序列**单步等回包**的默认超时（毫秒）。
         *
         * ## ⚠⚠ 必须是 **1.5 s**（2026-11-19 真机实测的 P1 修复）
         *
         * 收尾改成「**逐条发、逐条等**」⇒ 整串耗时 = Σ(每步等回包的时间)
         * ⇒ **表息屏时（业务命令不回应）每一步都会等满这个超时**
         * ⇒ 单步超时太长 ⇒ 整串顶到上限（连接界面一直转）。
         *
         * ⚠ 真机实测：表侧对收尾命令的回应是**毫秒级**（`0x0107` / `0x0105` / `0x0102`
         * / `0x0103` 的回包在 4 ms 内连发）⇒ **1.5 s 绰绰有余**。
         */
        const val ASSOCIATION_STEP_TIMEOUT_MS: Long = 1_500

        /**
         * **整串**关联收尾的时限（毫秒）。
         *
         * ## ⚠ 必须**小于**驱动侧的外层兜底（[HuaweiHealthDriver.ASSOCIATION_TIMEOUT_MS] = 20 s）
         *
         * ⇒ 逐条等回包 + 表息屏 ⇒ 最坏情况整串会顶到上限 ⇒ 这里给 **18 s**，
         * 留 2 s 给驱动侧的外层兜底（[HuaweiHealthDriver.ASSOCIATION_TIMEOUT_MS]，
         * ⚠⚠ 现在也是**自有的截止时间** ⇒ **不依赖全局定时器线程**）
         * ⇒ **收尾绝不拖过 20 s** ⇒ **收尾失败绝不阻断连接**。
         */
        const val ASSOCIATION_TOTAL_TIMEOUT_MS: Long = 18_000

        /**
         * 取数（`0x070A` / `0x070B`）**单步等回包**的默认超时（毫秒）。
         *
         * ⚠ 比收尾序列长（3 s）—— 分钟块可能很大（几十个分钟条目）⇒ 回包慢一点很正常。
         */
        const val FETCH_RESPONSE_TIMEOUT_MS: Long = 8_000

        /**
         * 取数时**连续几块没回包就放弃**（次）。
         *
         * ⚠ 2026-11-19 真机实测：块 40 之后表侧**连续不回包**
         * （块号越界 / 表在忙 / 链路半死）⇒ 每块空等 8 s × 184 块 ≈ **24 分钟**
         * ⇒ 连接界面一直转 ⇒ 必须**尽早放弃**（已取到的块照常入库）。
         */
        const val MAX_CONSECUTIVE_BLOCK_MISSES: Int = 3

        /**
         * 取数**整轮**的墙钟预算（毫秒）。
         *
         * ## ⚠ 这是**墙钟**预算，**不依赖任何定时器**
         *
         * 截止时间（[HuaweiDeadline]）靠自己的定时线程 ⇒ 而那根线程也可能被第三方 SDK
         * 卡住（真机实测 342.9 s）⇒ 必须再有一条**只读时钟**的兜底：每一步**之前 / 之后**
         * 各查一次 ⇒ 超了**立刻**放弃这一轮（**已取到的块照常产出**，不编造、不丢弃）。
         *
         * ⚠ 取 **60 s**：比驱动层的外层兜底（[HuaweiHealthDriver.FETCH_TOTAL_TIMEOUT_MS]
         * = 90 s）**短** ⇒ 会话层先放弃 ⇒ 外层兜底只在会话层整个卡死时才生效。
         */
        const val FETCH_TOTAL_BUDGET_MS: Long = 60_000

        /**
         * **能力位图探针**（`0x0103`）**单次等回包**的超时（毫秒）。
         *
         * ⚠ 能力查询是**小载荷**（几十字节）⇒ 回包很快 ⇒ 3 s 足够；
         * 超时**只是**判别实验拿不到数据，**绝不阻断连接**。
         */
        const val CAPABILITY_PROBE_TIMEOUT_MS: Long = 3_000

        /**
         * 一次拉取**最多取几块**。
         *
         * ⚠ 一块有多少分钟取决于表侧（真机实测：**48 分钟 / 块**）。
         * ⇒ 表侧环形缓冲实测存 **183 块 ≈ 6 天**（2026-11-19 真机实测）⇒ 上限必须覆盖它，
         * 否则「能查到的历史」又被我们自己砍掉一半（实测：查 7 天得 183 块，只取 64 块就丢 2/3）。
         *
         * ⇒ 上限给 **256 块**（≈ 8.5 天）作为兜底；正常按表侧返回的块数**全取**。
         */
        const val MAX_FETCH_BLOCKS: Int = 256

        /**
         * 一次拉取覆盖**最近多少天**。
         *
         * ⚠ 早先只查「今天」⇒ 表侧只回 15 块（≈ 12 小时）⇒ **昨天白天的数据没被查出来**
         * （用户反馈「数据不全」）⇒ 改成查最近 7 天。
         *
         * ⚠ 实际能拿到多少由**表侧的环形缓冲**决定（表里还剩几块就给几块）⇒
         * 这个值只是「上限」，不会让表返回它没有的数据。
         */
        const val RECENT_FETCH_DAYS: Int = 7

        /**
         * **样本流读帧的轮询间隔**（毫秒）。
         *
         * ## ⚠⚠ 为什么是「轮询」而不是「阻塞等一帧」
         *
         * 样本流与取数**共用同一条帧队列** ⇒ 取数要**独占**通道 ⇒ 样本流**每帧取一次锁**。
         * ⇒ 若样本流拿着锁**阻塞等一帧** ⇒ 表息屏时（业务命令一律不回包，真机实测）
         *   那一等就是**几分钟** ⇒ **取数会被饿死**（= 又一次无界等待）。
         * ⇒ 于是改成「**看一眼 ⇒ 没有就歇一会儿 ⇒ 再看一眼**」⇒ **歇的时候不占锁**。
         *
         * ⚠ 200 ms ⇒ 实时帧的延迟上限约 200 ms（华为表本来就不推健康数据 ⇒ 无所谓）。
         */
        const val SAMPLE_POLL_INTERVAL_MS: Long = 200

        /**
         * **周期刷新**（[refreshSnapshot]）整轮的时限（毫秒）。
         *
         * ⚠ **单轮有界**（PRD `F-WEAR-48` ④「单轮有界」）⇒ 表息屏时也能按期收手。
         * ⚠ **短于**连接阶段那次取数的整轮上限（[FETCH_TOTAL_BUDGET_MS] = 60 s）
         *   ⇒ 周期刷新**不会**把链路拖成长时间占用。
         */
        const val REFRESH_TOTAL_BUDGET_MS: Long = 20_000

        /**
         * **文件传输（service 10）单步等回包**的默认超时（毫秒）。
         *
         * ⚠ 与取数同口径（**3 s 太少** —— 表侧要读文件 ⇒ 回包慢一点很正常）
         * ⇒ 给 **8 s**。
         */
        const val FILE_RESPONSE_TIMEOUT_MS: Long = 8_000

        /**
         * **文件传输整轮**的墙钟预算（毫秒）。
         *
         * ⚠ **墙钟**预算（**不依赖任何定时器**）⇒ 表息屏时也能按期收手。
         *
         * ⚠ 给 **60 s**（与 [FETCH_TOTAL_BUDGET_MS] 同口径）⇒
         * 睡眠文件（几十 KB）按 2 KB / 块算是几十次往返 ⇒ 60 s 够用；
         * 超了 ⇒ **放弃这一轮**、**返回已取到的部分**（**不编造**）。
         */
        const val FILE_FETCH_TOTAL_BUDGET_MS: Long = 60_000

        /**
         * **传输参数里没给「单次传输单元大小」时的兜底**（字节）。
         *
         * ⚠ **不是**猜的协议值 ⇒ 只是「**我们自己申请多少**」的默认值
         * ⇒ 表侧若给了（`0x0A02` 的 `0x04`）⇒ **以表侧给的为准**。
         */
        const val DEFAULT_FILE_BLOCK_LENGTH: Int = 1024

        /**
         * **hex dump 打出多少个字节**（日志用）。
         *
         * ⚠ 私有格式未确证 ⇒ 先看**头几十个字节**（够认结构 ⇒ 不刷屏）。
         */
        const val FILE_HEX_DUMP_BYTES: Int = 32

        /**
         * **原始载荷（raw）打出多少个字节**（日志用；`0x0A05` 的分片判读用）。
         *
         * ⚠⚠ `0x0A05` 的 **index 到底在第几个字节**（官方说前面有 2 个字节的头）
         * ⇒ ⇒ **只能靠真机的原始字节定死** ⇒ ⇒ **前缀 64 字节就够**（够看出有没有头）。
         */
        const val FILE_RAW_HEX_DUMP_BYTES: Int = 64

        /**
         * **探针回包的 hex dump 长度**（字节）。
         *
         * ⚠ **探针只要「有没有回包 + 前几个字节」** ⇒ 64 字节足够
         * ⇒ ⇒ **不打整个回包**（避免日志刷屏 / 泄隐私）。
         */
        const val PROBE_RAW_HEX_DUMP_BYTES: Int = 64

        /**
         * IV 随机源（**进程内共享**；[SecureRandom] 每次新建开销大）。
         *
         * ⚠ **共用随机源 ≠ 共用 IV**：每个 IV 都重新 `nextBytes` ⇒ 不复用。
         */
        private val IV_RANDOM: SecureRandom = SecureRandom()

        /**
         * 构造一条样本（**确证语义后**才用）。
         *
         * @param measuredAtMs **设备侧**时间（epoch 毫秒）；设备没有时钟 ⇒ null。
         *   ⚠ 分钟块的时间戳来自**手表自己的时钟**（我们在关联收尾里用 `0x0105` 把它对过）
         *   ⇒ 这里**应当**带上（否则落库时间只能用手机接收时间，会与「表上显示的时刻」对不上）。
         * @param origin 样本来源类型 —— ⚠ **决定新鲜度窗口**（见 [FreshnessPolicy]）：
         *   华为的分钟块是「**按需查询**得到的历史读数」⇒ [SampleOrigin.DEVICE_SNAPSHOT]
         *   ⇒ 若标成 [SampleOrigin.DEVICE_STREAM]，30 秒后就会被判过期置空（2026-11-19 实测踩过）。
         *
         * ⚠ **来源留空 / 未标注**：`sourceId` 取缺省的 `UNKNOWN_SOURCE_ID`、`sourceName` = null
         * ⇒ 来源列由**数据层**补（它认得当前绑定的设备 ⇒ 设备名 / 稳定 id）
         * ⇒ **这里不编**来源。
         */
        fun sample(
            capability: HealthCapability,
            value: Double,
            receivedAtMs: Long,
            measuredAtMs: Long? = null,
            origin: SampleOrigin = SampleOrigin.DEVICE_STREAM,
        ): HealthSample = HealthSample(
            capability = capability,
            value = value,
            measuredAtMs = measuredAtMs,
            receivedAtMs = receivedAtMs,
            origin = origin,
        )
    }
}

/**
 * **今天 00:00 的 unix 秒**（按手机本地时区）。
 *
 * ⚠ 用**手机本地时区**而不是 UTC：用户看的是「今天」⇒ 边界也该是本地的。
 * ⚠ 手表的时钟在关联收尾里被我们对过（`0x0105`）⇒ 两边的时间轴可对齐。
 */
private fun todayStartSeconds(nowUnixSeconds: Long): Long {
    val zone = java.time.ZoneId.systemDefault()
    return java.time.Instant.ofEpochSecond(nowUnixSeconds)
        .atZone(zone)
        .toLocalDate()
        .atStartOfDay(zone)
        .toEpochSecond()
}

/**
 * **取数水位线**（= 上次已经取到的位置；PRD `F-WEAR-48` ④）。
 *
 * @property blockStartSeconds 上次已取到的**最新块的起始秒**（表侧给的）。
 * @property recordTimeMs 上次已产出的**最新一条分钟记录**的时刻（毫秒；表侧时钟）。
 */
private data class HuaweiFetchWatermark(
    val blockStartSeconds: Long,
    val recordTimeMs: Long,
)

/**
 * **已确证的业务命令表**。
 *
 * ⚠ **当前为空** —— 载荷**虽然能解开了**（2026-11-18 真机实测），但**真实结构还没摸清**
 * （华为的载荷是不是 TLV、字段怎么排，**都还是假设**）⇒ **不登记任何命令** ⇒
 * 会话对所有帧都走「未知命令 ⇒ 只记日志、不产出样本」。
 *
 * ⇒ **确证一条命令后在此登记**（命令字 → 解析器），会话无需改动。
 *
 * ## 命令字取哪个？
 *
 * - **加密帧**：外层命令字是**通道命令**（如 `0x1f01`）⇒ 真正的业务命令字在
 *   **解出来的明文前 2 字节** ⇒ 用**内层**的；
 * - **明文帧**：明文就是载荷 ⇒ 没有内层命令字 ⇒ 用**外层**的。
 */
object HuaweiHealthCommands {

    /** 已确证语义的命令字 → 解析器（**当前为空**）。 */
    val PARSERS: Map<Int, (HuaweiPlainPayload) -> List<HealthSample>> = emptyMap()

    /** 已确证的业务能力（**当前为空** ⇒ `startMeasurement` 一律 `false`）。 */
    val CONFIRMED_CAPABILITIES: Set<HealthCapability> = emptySet()

    /**
     * 解析一帧业务命令。
     *
     * @param outerCommand 外层（帧头）命令字。
     * @param payload 解密后的明文载荷（**内含假设 A 的命令字**）。
     * @return 样本列表；**命令未确证 ⇒ 空列表**（调用方记日志并跳过）。
     */
    fun parse(outerCommand: Int, payload: HuaweiPlainPayload): List<HealthSample> {
        val command = payload.commandWord ?: outerCommand
        return PARSERS[command]?.invoke(payload) ?: emptyList()
    }
}

/**
 * **等到的一条回包**（文件传输用；**等的是「若干命令之一」**）。
 *
 * @property command 这条回包的命令字。
 * @property payload 回包载荷（**命令字之后**的明文；**已解密**）。
 * @property skipped 等它的时候**跳过**的其它命令字（心跳 / 别的命令的回包）。
 */
private data class HuaweiPendingResponse(
    val command: Int,
    val payload: ByteArray,
    val skipped: List<Int>,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HuaweiPendingResponse) return false
        return command == other.command &&
            payload.contentEquals(other.payload) &&
            skipped == other.skipped
    }

    override fun hashCode(): Int {
        var result = command
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + skipped.hashCode()
        return result
    }
}

/**
 * **探针等回包的结果**（**含「跳过了几帧别的帧」**）。
 *
 * ⚠⚠ 「跳过的帧数」是 **2026-11-20 oracle 独立复审 B1** 要的东西：
 * 表侧会**主动推帧**（心跳 / 推送）⇒ ⇒ 「无回包」必须能分清
 * 「**表完全不理我们**」与「**表回了但不是我们这条命令的回包**」。
 *
 * @property reply 等到的回包（**null** = 没等到 ⇒ 无回包）。
 * @property skippedFrames 等回包期间**跳过**的帧数（心跳 / 别的 service 的帧）。
 */
private data class HuaweiProbeAwait(
    val reply: HuaweiPendingResponse?,
    val skippedFrames: Int,
)

/**
 * **探针一步的产物**（结果 + 跳过的帧数）。
 *
 * @property result 这一步的结果（进报告）。
 * @property skippedFrames 这一步**跳过**的别的帧数（进日志）。
 */
private data class HuaweiProbeStepOutcome(
    val result: HuaweiFileProbeResult,
    val skippedFrames: Int,
)

/**
 * **取到的一块分钟数据**（`0x070B` 响应的解析结果）。
 *
 * @property index 块号（**越大越新** —— 2026-11-19 真机 184 块实测确证）。
 * @property startSeconds 块起始 unix 秒（**表侧给的**；解不出 ⇒ null）。
 * @property records 这一块的分钟记录（**块内按时间升序**）。
 */
private data class HuaweiFetchedBlock(
    val index: Int,
    val startSeconds: Long?,
    val records: List<HuaweiMinuteRecord>,
)

/**
 * **关联收尾序列里一步的结果**。
 *
 * @property command 命令字。
 * @property resultCode 表侧的结果码（`100000` = 成功）；**没等回包 / 没解出 ⇒ null**。
 * @property skipped 这一步**被主动跳过**（如 `0x0131` 拿不到位图）。
 * @property reason 跳过 / 失败的原因（成功且未跳过 ⇒ `null`）。
 */
data class HuaweiAssociationOutcome(
    val command: Int,
    val resultCode: Int?,
    val skipped: Boolean,
    val reason: String?,
)
