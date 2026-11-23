package com.gohiking.core.data.repository

import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SampleSource
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.HealthSummary
import com.gohiking.core.wearable.driver.DeviceDiscoveryResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * **空历史**（[HealthRepository.history] 的默认实现用）。
 *
 * ⚠ 顶层 `val` 而不是每次新建 ⇒ 同一份实例 ⇒ 调用方不会因为「换个实例」而白白重组。
 */
private val EMPTY_HISTORY: StateFlow<Map<HealthCapability, List<HealthSample>>> =
    MutableStateFlow(emptyMap())

/**
 * 健康设备接入的**公开契约**（DEV §2.1「只有 `:core:data` 的 Impl 做跨模块编排」）。
 *
 * 为什么放在 `core:data` 而不是让 feature 直接用 `:core:wearable` 的驱动：
 * - **连接只有一个主人**。记录页要实时值、健康设备页要连接状态、配对页要驱动 ——
 *   三处若各自去 connect，会互相把对方的会话踢掉（BLE 单连接）。
 *   由 `core:data` 持有唯一会话，feature 只订阅状态、发起命令。
 * - feature 不接触厂商协议字节、不做时钟同步、不处理「连接失败原因」。
 *
 * 领域类型（`DeviceConnectionState` / `DeviceReason` / `HealthDevice`）来自 `:core:wearable`，
 * **本模块不重新定义**（D-37：不旁路开第二份口径）。
 *
 * ⚠ **本文件只定义契约**，实现见 `core/data/impl/health/`（Phase C-1）。
 */
interface HealthRepository {

    /**
     * 当前连接状态（状态 + 原因 + 设备名）。
     *
     * UI 用它渲染**跨屏统一**的状态文案与图标（PRD §6.11.2 的状态词汇表）：
     * 记录页 / 健康设备页 / 设备详情页**同一状态同一句同一图标**。
     */
    val connection: StateFlow<HealthConnection>

    /**
     * 当前实时指标快照。
     *
     * ⚠ **字段为 null = 未采集 / 不可信**，UI 一律显示「—」，
     * **绝不显示 0、冻结值或估算值**（PRD F-WEAR-11）。
     */
    val snapshot: StateFlow<HealthSnapshot>

    /**
     * 已绑定设备的**登记信息**（v1 最多一台，DEV §9.3 D-82）；未绑定为 null。
     *
     * ⚠ 只暴露登记里真实存在的字段（id / 厂商 / 显示名）—— 登记来自 `core:datastore`，
     * **不包含型号与能力**（那些只有连上设备时才知道，重启后拿不到）。
     * 要完整的设备信息请用 [HealthDevice]，它来自 [discover] / 连接流程。
     */
    val boundDevice: StateFlow<BoundHealthDevice?>

    /**
     * **原始样本流**（未聚合、未降采样）。
     *
     * [snapshot] 是给界面看的**聚合值**（每个能力一个当前值）；这个流是给
     * **落库**用的 —— 记录期要按 10 秒降采样后写进行程（§8.3）。
     *
     * ⚠ 未连接时没有数据（不是空流报错，而是干脆不发）。
     */
    val samples: Flow<HealthSample>

    /**
     * **窗口合成值流**（仲裁出口；PRD `F-WEAR-48` ①）。
     *
     * ## 为什么要有它（与 [samples] 的分工）
     *
     * - [samples] = **原始样本流**（1 Hz 原值）⇒ 记录期的降采样缓冲在用（要原值）；
     * - 本流 = **按「输出颗粒度」合成后的窗口值** ⇒ 界面（健康页曲线 / 当前值）看它
     *   ⇒ **推流源也按颗粒度合成**（不是 1 Hz 原始点）⇒ 与落库**同一份口径**。
     *
     * ⚠ 每条都带**窗口五列**（`windowStartMs` / `windowEndMs` / `minValue` / `maxValue` /
     *   `sampleCount`）⇒ 界面能**按窗口切段**（缺测处断线）。
     * ⚠ `inProgress = true` ⇒ 那是**进行中**窗口的部分聚合 ⇒ **界面必须标注「进行中」**
     *   （DEV §9.3 D-115 ⑥）。
     * ⚠ **不编造**：窗口内没有值 ⇒ 不发这条（界面按「无数据」显示）。
     */
    val windowedSamples: Flow<HealthSample>
        get() = emptyFlow()

    /**
     * **历史序列**（每个能力一条时间序列）—— 健康页**画曲线**用。
     *
     * ⚠ **为什么不能只靠 [samples]**：它是 `SharedFlow(replay = 0)` 的**热流** ——
     * 「页面打开之前」收到的样本**收不到**。
     * 而华为这类**按需查询**设备是在**连接建立时**一次性把历史分钟块拉回来的
     * （真机实测：一次 15 块 × 48 分钟）⇒ 那批数据正好落在「页面还没打开」的时候
     * ⇒ 不缓冲就**永远画不出曲线**。
     *
     * ⚠ **是缓冲，不是数据库**：这里存的是**本次会话内**收到的样本（按能力分组、有上限），
     * 用于**立刻**把曲线画出来；**长期历史**走落库（按颗粒度聚合后的行，见 `F-WEAR-40`）。
     *
     * @return 能力 → 该能力的样本序列（**按时间升序**；无数据 ⇒ 该能力不在表里）。
     */
    val history: StateFlow<Map<HealthCapability, List<HealthSample>>>
        get() = EMPTY_HISTORY

    /**
     * **记录进行中**（记录页开始采集时置 true，保存 / 丢弃后置 false）。
     *
     * ## 为什么需要它（防「同一条样本落库两次」）
     *
     * | 场景 | 谁落库 | 落成什么 |
     * |---|---|---|
     * | **记录期间** | 记录页的内存缓冲 | `tripId` = 该行程（**与行程同事务**） |
     * | **不在记录**（常态采集） | **本层**直接写 | `tripId` = null（不挂行程，PRD `F-WEAR-35`） |
     *
     * ⚠ **记录期间**不能同时写常态行 —— 行程行此刻**还不存在**（`RecordingSession.save()`
     * 停止时才 `insert(trip)`）⇒ 外键会失败，这正是缓冲存在的理由；
     * 但若常态行照写 ⇒ **同一条样本落库两次**（一份挂行程、一份挂空）
     * ⇒ 记录详情的统计会**重复计数**（伪数据）。
     *
     * ⇒ 用这个开关告诉本层「**现在有记录在进行 ⇒ 别另写常态行**」。
     *
     * @param active true = 记录进行中（本层**不写**常态行）；false = 恢复常态落库。
     */
    fun setRecordingActive(active: Boolean) {}

    /**
     * **带代次的「记录进行中」开关**（审查修复）。
     *
     * ## 为什么需要代次
     *
     * [setRecordingActive] 的调用点在 `RecordingSession` 里是**异步**的
     * （`startHealthCollection()` 的协程中，且在 `settings.first()` 这个挂起点**之后**）：
     * 用户「开始记录 → 立刻停止」时，`stop()` 先写 `false`，随后那个已越过挂起点的协程
     * 才写 `true` ⇒ **仓库侧此后一直认为正在记录** ⇒ 常态采集被永久停写，
     * 直到下一次 `start()`。期间「健康」板块是空的，且没有任何错误提示。
     *
     * ⇒ 由调用方给每次会话一个**递增代次**；本层记住「最后写过的代次」，
     *   **旧代次的写入一律丢弃**（迟到的 `true` 不会覆盖新代次的 `false`）。
     *
     * @param epoch 会话代次（同一场记录内相同；每场 +1）。
     * @param active true = 记录进行中（本层**不写**常态行）；false = 恢复常态落库。
     */
    fun setRecordingActive(epoch: Long, active: Boolean) = setRecordingActive(active)

    /**
     * **从数据库读**某项能力的历史序列（健康页画曲线用；PRD `F-WEAR-42`）。
     *
     * ⚠ 与 [history]（内存缓冲）的分工：
     * - [history] = **本次会话内**收到的样本（**实时**，刷新即有）；
     * - 本方法 = **已落库**的历史（**跨进程 / 跨重启**还在）⇒ 曲线要能画出「上次的数据」。
     *
     * @param capability 数据类。
     * @param fromMs 起始时刻（epoch 毫秒，含）。
     * @param toMs 结束时刻（epoch 毫秒，含）。
     * @return 按时间升序的样本；没有 ⇒ 空列表。
     */
    suspend fun storedHistory(
        capability: HealthCapability,
        fromMs: Long,
        toMs: Long,
    ): List<HealthSample> = emptyList()

    /** 扫描附近设备；扫不到时**不抛异常**，在结果的 `failure` 里给原因。 */
    suspend fun discover(): DeviceDiscoveryResult

    /**
     * **重连已登记的设备**（App 冷启动 / 记录开始时用）。
     *
     * 登记里有设备的 MAC（`wearDeviceIdentity`），驱动据此直接连 —— 不必重新扫描。
     * 未登记设备 ⇒ 返回 [HealthResult.Failure] 且原因 `NOT_PAIRED`。
     */
    suspend fun connectBound(): HealthResult

    /**
     * 连接并绑定设备（连接 → 服务发现 → **时钟同步** → 能力复核，由驱动内部完成）。
     *
     * 成功后设备登记写入 `core:datastore`（D-82）。
     */
    suspend fun connectAndBind(device: HealthDevice): HealthResult

    /**
     * **作废某台设备的连接失败负缓存**（**用户主动重试前**必须调用）。
     *
     * ⚠ 负缓存是**防手抖连点**的（一次探测要逐个驱动试、每个传输层 8 s 超时），
     * **不是**为了阻止用户**主动**重试 ⇒ 不作废它，PRD §6.11.5 写的
     * 「去官方 App 解绑后**一键重试**」会被负缓存挡 60 s。
     */
    suspend fun invalidateConnectCache(device: HealthDevice)

    /** 断开连接（**不解除绑定**）；已写入行程的健康样本不受影响（F-WEAR-19）。 */
    suspend fun disconnect(): HealthResult

    /**
     * 解除绑定（断开 + 清登记）。
     *
     * ⚠ **已写入行程的健康样本不受影响** —— 数据属于行程，不属于设备（F-WEAR-19）。
     * 解绑后记录详情的「数据来源」解析不到设备名（显示为无来源），统计值照常显示。
     */
    suspend fun unbind(): HealthResult

    /**
     * 某次行程的**健康数据汇总**（记录详情页「健康数据」区块；F-WEAR-16）。
     *
     * - 返回 null = 该行程**没有健康样本** ⇒ UI **整块不显示**（不留空壳、不显示「—」）。
     * - 汇总值由**查询时聚合**得出（AVG / MIN / MAX），`trip` 主表不加列（§8.1）。
     * - `deviceName` 从设备登记解析；设备已解绑时为 null（**样本与统计照常返回**）。
     *
     * ## ⚠ 本方法是「**按能力**」的扁平视图，**不混算**（PRD F-WEAR-25）
     *
     * 它**委托给** [healthSummaryBySource]（唯一口径）：
     * - 同一能力**只有一个来源** ⇒ 结果与旧口径**完全相同**；
     * - 同一能力**有多个来源** ⇒ 取**最近仍在报的那个来源**（「当前生效源」）的统计，
     *   **绝不**把两个来源的 avg 混成一个用户从没测过的平均值；
     *   心率曲线也只画**同一个来源**的样本（曲线与统计同源 ⇒ 不自相矛盾）。
     *
     * ⚠ **要看全部来源**（多源并存的完整视图：每个来源各自的 avg/max/min/条数）⇒
     *   用 [healthSummaryBySource]。
     */
    suspend fun healthSummary(tripId: String): HealthSummary?

    /**
     * 某次行程的**按来源分组**健康数据摘要（PRD `F-WEAR-25` / `F-WEAR-34`）。
     *
     * ## 返回结构
     *
     * `数据类 → 来源 → 统计（avg / max / min / 条数）`：
     * - 同一个数据类有**两个来源**（手机心率 + 戒指心率）⇒ **两组**，
     *   各自的 avg/max/min/条数**独立**（**绝不混算** —— 混出来的「平均心率」根本不存在）；
     * - 返回**空列表** = 该行程没有健康样本。
     *
     * ## 每个来源还带「最近一条的时刻」
     *
     * [HealthSourceStat.lastAtMs] = 该来源**最后一次**在报的时刻 ⇒ 界面能回答
     * 「这个来源还在报吗」「当前生效源是谁」（最近在报的那个）。
     *
     * ⚠ **这是唯一不混算的口径**；[healthSummary] 是它的扁平视图。
     */
    suspend fun healthSummaryBySource(tripId: String): List<HealthSummaryBySource>

    /**
     * **常态采集**样本（不挂行程；`tripId IS NULL`）按时间范围查（PRD `F-WEAR-35`）。
     *
     * ⚠ 常态样本**没有行程主人**（可空列不参与外键检查 ⇒ 删行程不会动它们）
     *   ⇒ 只能**按时间范围**查。
     *
     * @param fromMs 起始时刻（含，epoch 毫秒）。
     * @param toMs 结束时刻（含，epoch 毫秒）。
     */
    suspend fun ambientHealthSamples(fromMs: Long, toMs: Long): List<HealthAmbientSample>

    /**
     * **常态落库完成**信号（PRD `F-WEAR-44` ⑦）。
     *
     * ## 它解决什么
     *
     * 健康页的曲线**从数据库读历史** ⇒ 页面显示的必须是「**已经落库**」的行。
     * ⚠ 而落库发生在**连接就绪之后**（取数 → 聚合 → 写库）⇒
     *   「连接一就绪就重读」读到的**还是写库之前**的库 ⇒ 页面永远停在旧数据
     *   ⇒ **库里明明有几百行、页面却空白**（2026-11-19 真机实测：库里 554 行、页面全空）。
     * ⇒ ⇒ 必须有一个「**这一轮取数已经落库了**」的信号 ⇒ 收到就重读一次。
     *
     * ## ⚠ 一轮 = 一次取数带来的那批落库（**不是**一行一次）
     *
     * ⚠ 一轮取数会落下**很多行**（多个指标 × 多个窗口）⇒ 若一行发一次信号
     *   ⇒ 界面要重读几百次库 ⇒ 白跑、还把界面搅乱。
     * ⇒ 本流**已经去抖**：一轮只发**一个**信号（见 `core/data/arbitration/AmbientPersistCoalescer`）。
     *
     * ⚠ **时机**：信号只在**写库真正完成之后**发（不是取数开始时发）⇒ 否则还是读在写库之前。
     *
     * ⚠ 默认实现是**空流**（没有落库能力的实现方 ⇒ 界面照常按自己的节奏读库）。
     */
    val ambientPersisted: Flow<AmbientPersistRound>
        get() = emptyFlow()

    /**
     * **请求一次即时取数**（手动刷新用；PRD `F-WEAR-49` ②）。
     *
     * ## 它解决什么
     *
     * 常态取数是**周期化**的（`AmbientFetchLoop`；周期 = 生效颗粒度 ⇒ 1 分钟 / 30 分钟）
     * ⇒ 用户在健康页**下拉刷新**时，最新的那一轮可能要等**半个钟头**。
     * ⇒ 本方法给界面一个「**现在拉一次**」的入口 ⇒ **不必等下一个周期**。
     *
     * ## ⚠ 三种「没取到」要分清（别混成一个布尔）
     *
     * - [ImmediateFetchOutcome.FETCHED] = 这一轮**取到了**；
     * - [ImmediateFetchOutcome.NOT_SUPPORTED] = 设备是**推流型**（戒指 / 心率带自己推）
     *   ⇒ 压根没有「按需取一次」这回事 ⇒ 数据本来就在实时进来（**不是失败**）；
     * - [ImmediateFetchOutcome.MISSED] = 连上了但**这一轮没取到**（表息屏 ⇒ 命令不回包）
     *   ⇒ 这一轮**确实失败** ⇒ 界面要提示（PRD `F-WEAR-49` ③「失败也要给出提示」）；
     * - [ImmediateFetchOutcome.NOT_CONNECTED] = **没连上** ⇒ 没有可取的设备。
     *
     * ⚠ **本方法不得抛异常**（与驱动的 `refreshSnapshot` 同口径）⇒ 调用方不必写 try/catch。
     *
     * ⚠ 默认实现返回 [ImmediateFetchOutcome.NOT_CONNECTED]
     *   （没有取数能力的实现方 ⇒ 界面照常按「没取到」处理，**不崩**）。
     */
    suspend fun requestImmediateFetch(): ImmediateFetchOutcome = ImmediateFetchOutcome.NOT_CONNECTED
}

/**
 * **一轮常态落库完成**（PRD `F-WEAR-44` ⑦）。
 *
 * @property completedAtMs 本轮**最后一次落库完成**的时刻（epoch 毫秒）。
 * @property rows 本轮落库的**行数**（诊断用；恒 > 0 ⇒ 「这轮确实写了东西」）。
 */
data class AmbientPersistRound(
    val completedAtMs: Long,
    val rows: Int,
)

/**
 * 某个数据类的**按来源分组**摘要（[HealthRepository.healthSummaryBySource] 的一组）。
 *
 * @property capability 数据类（wire 值解析后的枚举）。
 * @property sources 该数据类下**每个来源各自的**统计（≥1 个；多源 ⇒ 多个，互不混合）。
 */
data class HealthSummaryBySource(
    val capability: HealthCapability,
    val sources: List<HealthSourceStat>,
)

/**
 * 某个来源在某数据类下的统计（**不混算**）。
 *
 * @property sourceId 来源的**稳定标识**（wire 串；不含 MAC / 序列号）。
 * @property sourceName 来源显示名**快照**（可空：解绑 / 改名不影响已写入的数据）。
 * @property average / max / min 该来源自己的统计；null = 没有可用样本（**绝不写 0 冒充**）。
 * @property count 该来源在该数据类下的样本条数。
 * @property lastAtMs 该来源**最近一条**样本的时刻（null = 没有样本）。
 */
data class HealthSourceStat(
    val sourceId: String,
    val sourceName: String?,
    val average: Double?,
    val max: Double?,
    val min: Double?,
    val count: Int,
    val lastAtMs: Long?,
)

/**
 * 一条**常态采集**样本（不挂行程；PRD `F-WEAR-35`）。
 *
 * @property capability 数据类。
 * @property timestampMs 样本时刻（epoch 毫秒；设备时间轴，缺失时用手机接收时间）。
 * @property value 数值（**非空**：没上报的样本不进库）。
 * @property sourceId 来源的稳定标识（wire 串）。
 * @property sourceName 来源显示名**快照**（可空）。
 */
data class HealthAmbientSample(
    val capability: HealthCapability,
    val timestampMs: Long,
    val value: Double,
    val sourceId: String,
    val sourceName: String?,
)

/**
 * 已绑定设备的登记信息（D-82）。
 *
 * @property deviceId 本地生成的稳定 UUID（**不是 MAC**）。
 * @property vendorId 驱动标识（如 "jring"）。
 * @property displayName 显示名（记录详情「数据来源」用）。
 */
data class BoundHealthDevice(
    val deviceId: String,
    val vendorId: String,
    val displayName: String,
    /**
     * **这台设备已验证的能力**（= 我们真的从它取到了东西）。
     *
     * ⚠ 空集 = **还没验证过**（没连上 / 驱动没报）⇒ 界面显示「不知道支持哪些指标」
     * ⇒ **绝不谎报能力**（PRD 红线）。
     *
     * ⚠ 来自**会话**（连接后驱动复核的结果），不是来自绑定登记
     * （登记里只有 id / 厂商 / 显示名）。
     */
    val capabilities: Set<HealthCapability> = emptySet(),
)

/**
 * 连接状态 + 不可用原因（UI 的唯一状态来源）。
 *
 * @property state 连接状态。
 * @property reason 不可用原因；`state = UNAVAILABLE` 时**必填**，其余状态为 null。
 * @property deviceName 设备显示名；未绑定 / 不可用时为 null。
 */
data class HealthConnection(
    val state: DeviceConnectionState,
    val reason: DeviceReason? = null,
    val deviceName: String? = null,
)

/**
 * 实时指标快照（记录页设备指标卡消费）。
 *
 * ⚠ 全部字段**可空**：null = 该指标未采集 / 值不可信 ⇒ UI 显示「—」。
 *
 * ⭐ **每项都带来源**（PRD `F-WEAR-34`「界面上应该显示数据来源」）：来源两列与落库口径**同源**
 * （都是仲裁层的 wire 串 / 显示名快照）⇒ 界面上显示的来源与详情页统计里显示的来源**对得上**。
 */
data class HealthSnapshot(
    val heartRateBpm: Double? = null,
    val spo2Percent: Double? = null,
    val batteryPercent: Int? = null,
    /** 心率的来源（null = 拿不到来源 ⇒ 界面不显示来源那一行）。 */
    val heartRateSource: SampleSource? = null,
    /** 血氧的来源。 */
    val spo2Source: SampleSource? = null,
    /** 电量的来源。 */
    val batterySource: SampleSource? = null,
    /**
     * 心率的**测量时刻**（epoch 毫秒；设备时钟已同步）。
     *
     * ⚠ **为什么需要它**：华为手表的健康数据**没有实时流**（只能「查计数 → 按块拉分钟数据」）
     * ⇒ 界面上的「心率 73」**可能是几分钟前测的** ⇒ 不标注时刻就是在骗用户。
     * ⇒ 界面要显示「测于 11:02」（PRD §9.0.4「不冻结」在快照类设备上的正确实现）。
     * ⚠ 实时推流设备（戒指 / 心率带）的这个值也照样有意义（= 那一刻测的）。
     */
    val heartRateAtMs: Long? = null,
    /** 血氧的测量时刻（同 [heartRateAtMs]）。 */
    val spo2AtMs: Long? = null,
    /** 电量的测量时刻（同 [heartRateAtMs]）。 */
    val batteryAtMs: Long? = null,
    /**
     * **手机侧派生量的来源**（⚠ 审查修复：**SPC-7-10**）。
     *
     * ⚠⚠ **为什么要有这一组**（PRD `F-WEAR-39` ⑤「**必须显示『当前生效源』**」）：
     *   仲裁页逐行列出指标 ⇒ **气压 / 海拔 / 爬升 / 配速 / 速度 / 步数** 这些**手机侧**的项
     *   也在其中 ⇒ ⇒ 用户要能一眼看出「**这个数是谁给的**」
     *   ⇒ ⇒ 此前这些项**一律没有来源**（⇒ 用户看不到 ⇒ 缺口）。
     *
     * ⚠ **来源按「本机硬件 / 链路确实存在」给**（⚠ **不编**）：
     * - 气压 ⇒ **本机有气压计**才有（`FEATURE_SENSOR_BAROMETER`）；
     * - 海拔 / 爬升 ⇒ 有气压计 ⇒ 气压融合；没有 ⇒ 纯 GPS；
     * - 配速 / 速度 ⇒ 本机 GPS；
     * - 步数 ⇒ 本机计步器。
     *
     * ⚠ `sourceName` 留 `null`（⇒ 界面按 `sourceId` 本地化显示 ⇒ **core 层不写死中文**）。
     */
    val phoneSources: Map<MetricClass, SampleSource> = emptyMap(),
)

/**
 * 连接类操作的结果。
 *
 * ⚠ 不用 `core:common` 的 `GhResult`：`GhError` 若要携带 `DeviceReason`
 * 就会产生 `core:common → core:wearable` 的**反向依赖**；
 * 原因枚举由本模块（`core:data`）向 UI 透传即可。
 */
sealed interface HealthResult {

    /** 成功。 */
    data object Success : HealthResult

    /** 失败，带**原因枚举**（不是文案 —— 文案在 UI 层按 `wear_reason_*` 键映射）。 */
    data class Failure(val reason: DeviceReason) : HealthResult
}
