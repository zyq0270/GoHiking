package com.gohiking.core.data.impl.health

import android.content.Context
import androidx.room.withTransaction
import com.gohiking.core.data.arbitration.AmbientFetchLoop
import com.gohiking.core.data.arbitration.AmbientPersistCoalescer
import com.gohiking.core.data.arbitration.AmbientRowPlanner
import com.gohiking.core.data.arbitration.AmbientStepArbitration
import com.gohiking.core.data.arbitration.PhoneStepChain
import com.gohiking.core.data.arbitration.ambientArbitrationRules
import com.gohiking.core.data.arbitration.arbitrationConfig
import com.gohiking.core.data.arbitration.resolveSampleSource
import com.gohiking.core.data.arbitration.withSource
import com.gohiking.core.data.repository.AmbientPersistRound
import com.gohiking.core.data.repository.BoundHealthDevice
import com.gohiking.core.data.repository.HealthAmbientSample
import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.HealthResult
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.data.repository.HealthSourceStat
import com.gohiking.core.data.repository.HealthSummaryBySource
import com.gohiking.core.data.repository.ImmediateFetchOutcome
import com.gohiking.core.data.repository.immediateFetchOutcomeOf
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.database.GhDatabase
import android.content.pm.PackageManager
import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.DataSourceRef
import com.gohiking.core.wearable.arbitration.GranularityScenario
import com.gohiking.core.wearable.arbitration.GranularitySettings
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.PhoneHealthSources
import com.gohiking.core.wearable.arbitration.SampleSource
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.arbitration.dataSourceRefOf
import com.gohiking.core.wearable.arbitration.resolveArbitrationConfig
import com.gohiking.core.wearable.arbitration.toHealthCapability
import com.gohiking.core.wearable.arbitration.toMetricClass
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceIdentity
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthPoint
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.HealthSummary
import com.gohiking.core.wearable.domain.MetricSummary
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.driver.DeviceConnectionException
import com.gohiking.core.wearable.driver.DeviceDiscoveryResult
import com.gohiking.core.wearable.driver.DeviceSession
import com.gohiking.core.wearable.driver.HealthDriverRegistry
import com.gohiking.core.wearable.session.HealthSamplingPolicy
import com.gohiking.core.wearable.session.FreshnessPolicy
import com.gohiking.core.wearable.session.MeasurementArmingPolicy
import com.gohiking.core.wearable.session.ReconnectPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * 健康设备接入的实现（DEV §2.1「只有 `:core:data` 的 Impl 做跨模块编排」）。
 *
 * **它是连接的唯一主人**：记录页要实时值、健康设备页要状态、配对页要驱动 ——
 * 三处若各自去 connect，会互相把对方的会话踢掉（BLE 单连接）。
 * feature 只订阅状态、发起命令（见 [HealthRepository]）。
 *
 * ⚠ **不直接持有某一个厂商驱动**，而是持有**厂商驱动注册表** [HealthDriverRegistry]：
 * **发现**走注册表聚合，**连接**按设备的 `vendorId` 路由到对应驱动 ——
 * 新增第二个品牌时本类不用改（DEV §9.3 D-88）。
 *
 * ⚠ **文案不在这里**：状态与原因一律用枚举透传，UI 按 `wear_reason_*` 键本地化（DEV §1.6）。
 */
@Singleton
class HealthRepositoryImpl @Inject constructor(
    private val registry: HealthDriverRegistry,
    private val settings: SettingsRepository,
    private val db: GhDatabase,
    // ⚠ 常态链要建**手机计步链**（第二个候选源）⇒ 需要 Context（传感器注册）。
    @ApplicationContext private val context: Context,
) : HealthRepository {

    /** 进程级作用域：会话与新鲜度巡检都挂在它下面（@Singleton，随进程结束）。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _connection = MutableStateFlow(HealthConnection(DeviceConnectionState.IDLE))
    override val connection: StateFlow<HealthConnection> = _connection.asStateFlow()

    // ⚠ 审查修复：SPC-7-10 —— 手机侧派生量的来源**随快照一起发布**（⚠ 只随硬件变 ⇒ 静态）
    private val _snapshot = MutableStateFlow(HealthSnapshot(phoneSources = phoneMetricSources()))
    override val snapshot: StateFlow<HealthSnapshot> = _snapshot.asStateFlow()

    private val _boundDevice = MutableStateFlow<BoundHealthDevice?>(null)
    override val boundDevice: StateFlow<BoundHealthDevice?> = _boundDevice.asStateFlow()

    /**
     * **手机侧派生量的来源**（⚠ 审查修复：**SPC-7-10**；PRD `F-WEAR-39` ⑤）。
     *
     * ⚠ **按「本机硬件 / 链路确实存在」给**（⚠ **不编来源**）：
     * - 气压 ⇒ **本机有气压计**才有（`FEATURE_SENSOR_BAROMETER`）；
     * - 海拔 / 爬升 ⇒ 有气压计 ⇒ 气压融合；没有 ⇒ 纯 GPS；
     * - 配速 / 速度 ⇒ 本机 GPS；
     * - 步数 ⇒ 本机计步器（⚠ 手机**总有**计步器 ⇒ 恒有这一项）。
     *
     * ⚠ `sourceName` 留 `null`（⇒ 界面按 `sourceId` 本地化 ⇒ core 层不写死中文）。
     */
    private fun phoneMetricSources(): Map<MetricClass, SampleSource> {
        val out = LinkedHashMap<MetricClass, SampleSource>()
        val hasBarometer = context.packageManager
            .hasSystemFeature(PackageManager.FEATURE_SENSOR_BAROMETER)
        if (hasBarometer) {
            out[MetricClass.PRESSURE] = phoneSource(PhoneHealthSources.CHANNEL_BAROMETER)
            // ⚠ 有气压计 ⇒ 海拔 / 爬升走**气压融合**（⚠ 与 `AltitudeFuser` 的降级链一致）
            out[MetricClass.ALTITUDE] = phoneSource(PhoneHealthSources.CHANNEL_BAROMETER)
            out[MetricClass.ASCENT] = phoneSource(PhoneHealthSources.CHANNEL_BAROMETER)
        } else {
            // ⚠ 没有气压计 ⇒ 海拔 / 爬升退化成**纯 GPS**
            out[MetricClass.ALTITUDE] = phoneSource(PhoneHealthSources.CHANNEL_GPS)
            out[MetricClass.ASCENT] = phoneSource(PhoneHealthSources.CHANNEL_GPS)
        }
        out[MetricClass.PACE] = phoneSource(PhoneHealthSources.CHANNEL_GPS)
        out[MetricClass.SPEED] = phoneSource(PhoneHealthSources.CHANNEL_GPS)
        out[MetricClass.STEPS] = phoneSource(PhoneHealthSources.CHANNEL_STEP_COUNTER)
        return out
    }

    /** 手机侧某个通道的来源（⚠ 显示名留 `null` ⇒ 界面本地化）。 */
    private fun phoneSource(channel: String): SampleSource = SampleSource(
        sourceId = DataSourceId(
            kind = SourceKind.PHONE_SENSOR,
            vendorId = PhoneHealthSources.VENDOR_ID,
            deviceId = null,
            channel = channel,
        ).wire,
        sourceName = null,
    )

    /** 原始样本流（落库用；[snapshot] 是给界面看的聚合值）。 */
    private val _samples = MutableSharedFlow<HealthSample>(extraBufferCapacity = 64)
    override val samples: Flow<HealthSample> = _samples.asSharedFlow()

    /**
     * **窗口合成值流**（仲裁出口；PRD `F-WEAR-48` ①）。
     *
     * ⚠ **推流源也按颗粒度合成**：界面在这里看到的**不是** 1 Hz 原始点，
     *   而是「**一个窗口一个值**」（定稿值 + 进行中的部分聚合）⇒ 与落库**同一份口径**。
     * ⚠ [samples] 仍是**原始样本流**（记录期的降采样缓冲在用）⇒ 两条流**各司其职**。
     */
    private val _windowed = MutableSharedFlow<HealthSample>(extraBufferCapacity = 64)
    override val windowedSamples: Flow<HealthSample> = _windowed.asSharedFlow()

    /**
     * **历史序列缓冲**（每个能力一条；健康页画曲线用）。
     *
     * ⚠ **为什么要缓冲**：[samples] 是 `SharedFlow(replay = 0)` 的**热流** ⇒
     * 「页面打开之前」收到的样本收不到。而华为这类**按需查询**设备是在**连接建立时**
     * 一次性把历史分钟块拉回来的（真机实测：一次 15 块 × 48 分钟）
     * ⇒ 那批数据正好落在「页面还没打开」的时候 ⇒ 不缓冲就**永远画不出曲线**。
     *
     * ⚠ **有上限**：只留最近 [HISTORY_MAX_PER_CAPABILITY] 条 / 能力
     * ⇒ 一天的分钟级心率也就 1440 条（内存无压力）；上限防的是「实时推流设备」
     * 长时间跑之后把内存吃光。
     */
    private val _history = MutableStateFlow<Map<HealthCapability, List<HealthSample>>>(emptyMap())
    override val history: StateFlow<Map<HealthCapability, List<HealthSample>>> = _history.asStateFlow()

    /** 把一条样本追加进历史缓冲（**按能力分组**；超上限丢最旧的）。 */
    private fun appendHistory(sample: HealthSample) {
        if (sample.value == null) return
        val current = _history.value
        val forCapability = current[sample.capability].orEmpty()
        val next = (forCapability + sample).takeLast(HISTORY_MAX_PER_CAPABILITY)
        _history.value = current + (sample.capability to next)
    }

    // ————————————————————————————————— 常态落库 —————————————————————————————————

    /**
     * **记录进行中** ⇒ 本层**不写常态行**。
     *
     * ⚠ 记录期间样本由**记录页的缓冲**随行程同事务落库（行程行此刻还不存在 ⇒ 外键会失败）；
     * 若这里照写 ⇒ **同一条样本落库两次**（一份挂行程、一份挂空）⇒ 统计**重复计数**。
     */
    @Volatile
    private var recordingActive: Boolean = false

    /**
     * **最后写过的会话代次**（审查修复）。
     *
     * ⚠ `RecordingSession` 的「开始采集」是异步的（`scope.launch` + 挂起点）⇒
     *   「开始记录 → 立刻停止」时，`setRecordingActive(false)` 可能先执行，
     *   而那个已越过挂起点的协程随后写 `true` ⇒ **常态采集被永久停写**。
     * ⇒ 用代次挡住**迟到的旧写入**：只有代次 ≥ 已记录的代次才生效。
     *
     * @see HealthRepository.setRecordingActive 的 `epoch` 重载
     */
    @Volatile
    private var recordingEpoch: Long = 0L

    override fun setRecordingActive(active: Boolean) {
        recordingActive = active
        if (!active) {
            // ⚠ 记录结束 ⇒ 常态落库恢复。
            // ⚠ **聚合器的基线不清** —— `SUM_DELTA` 的基线（可累加量的累计值）跨记录期延续，
            //   清了会让记录期前后的增量算错（少算/多算一段）。
        }
    }

    override fun setRecordingActive(epoch: Long, active: Boolean) {
        // ⚠ 代次单调：旧代次的写入（迟到的 `true`）一律丢弃，绝不覆盖新代次的 `false`
        if (epoch < recordingEpoch) {
            Timber.i(
                "忽略过期的记录态写入 epoch=%d（当前 %d）active=%s",
                epoch,
                recordingEpoch,
                active,
            )
            return
        }
        recordingEpoch = epoch
        setRecordingActive(active)
    }

    /** 常态落库的锁（采集协程写、聚合器有状态 ⇒ 并发）。 */
    private val ambientLock = Any()

    /**
     * **常态采集的落库计算器**（PRD `F-WEAR-42`「落库只存聚合行」）。
     *
     * ## 它替代了什么
     *
     * 以前是「**10 秒降采样**」：每 10 秒留一条**原始样本**。
     * ⇒ 现在是「**按窗口聚合**」：一个时间窗口留**一行聚合结果**
     * （指标 + 聚合值 + 来源 + **窗口起止** + 最高/最低 + 样本条数）。
     *
     * ## ⚠ 常态落库**只有这一条路**（PRD `F-WEAR-42`）
     *
     * ⚠ 落库的**形状**（窗口五列必填、行数 = 窗口数而非样本数）由
     *   [AmbientRowPlanner] **唯一保证**（生产与单测共用同一处 ⇒ 改不坏）。
     * ⚠ **不存在绕过窗口聚合的常态落库路径** ⇒ 库里常态行**一定是聚合行**。
     *
     * ## 窗口长度 = **生效颗粒度**（不是写死的）
     *
     * ⚠ 走「**日常套**」（[GranularityScenario.AMBIENT]，PRD `F-WEAR-41`）
     *   ⇒ **缺省 30 分钟**（共享量；慢变量 1 分钟）⇒ 与 PRD 口径一致。
     * ⚠ **用户改了颗粒度 ⇒ 立即对新数据生效**（见下面的 `init`：读设置 ⇒ 解析 ⇒ 换给计算器）
     *   ⇒ 落库用的颗粒度与界面显示的**永远是同一份**（D-37「一份口径」）。
     * ⚠ **切换颗粒度不重算历史**（`F-WEAR-41` ④）：已落库的行**一律不动**。
     */
    private val ambientPlanner = AmbientRowPlanner(
        settings = GranularitySettings(),
        scenario = GranularityScenario.AMBIENT,
    )

    /**
     * **常态落库的轮次合并器**（PRD `F-WEAR-44` ⑦）。
     *
     * ⚠ 一轮取数会落下**很多行**（多个指标 × 多个窗口）⇒ 由它**并成一个信号**
     *   ⇒ 界面收到一次就重读一次库（而不是几百次）。
     */
    private val persistCoalescer = AmbientPersistCoalescer(scope = scope)

    /**
     * **常态落库完成**信号（PRD `F-WEAR-44` ⑦）—— 落库**真正完成**之后才发。
     *
     * ⚠ 健康页的曲线读的是**库** ⇒ 页面要看到最新数据 ⇒ 必须等「这轮已经落库」的信号。
     */
    override val ambientPersisted: Flow<AmbientPersistRound> = persistCoalescer.rounds

    /**
     * **常态链的步数仲裁**（PRD `F-WEAR-44` ⑫ 的前提：常态流程里要有**第二个源**）。
     *
     * ⚠ 原先常态链**只有设备一个来源** ⇒ 真机库里每个能力都只有一行来源
     *   ⇒ 健康页的图例**只有一条** ⇒ 「颜色 = 数据来源」无从谈起。
     * ⇒ 这里把**手机计步器**接成第二个候选源（`core:location` 的既有计步链，
     *   **不重写传感器监听**）⇒ 由仲裁层选出对外唯一的那个值。
     *
     * ⚠ **规则来自设置**（用户在「设置 → 健康设备 → 数据仲裁」里改的策略）⇒
     *   缺省「设备优先」⇒ 手表在位时永远是它赢（**用户看不出任何差别**）；
     *   改成「多源融合」⇒ 出口 = 两源**中位数**、来源 = **融合（汇总）源**。
     */
    private val ambientStep = AmbientStepArbitration(
        phoneSource = PhoneStepChain.phoneSourceRef(context),
        rules = ambientArbitrationRules(resolveArbitrationConfig(GranularityScenario.AMBIENT)),
    )

    /**
     * **手机计步链**（常态链的第二个候选源）。
     *
     * ⚠ **建链一次**（断链重连**不重建**）⇒ 计数器的零点稳定 ⇒ 融合时两源可比。
     */
    private var phoneStepChain: PhoneStepChain? = null

    /** 手机计步链的采集协程（读 `StepSource.steps` ⇒ 送进仲裁）。 */
    private var phoneStepJob: Job? = null

    init {
        // ⚠ 设置里的「日常套」覆盖 ⇒ 解析出**生效颗粒度** ⇒ 换给计算器
        scope.launch {
            settings.arbitrationConfig(GranularityScenario.AMBIENT).collect { config ->
                synchronized(ambientLock) {
                    ambientPlanner.applySettings(config.toGranularitySettings())
                }
                // ⚠ **仲裁规则也跟着设置走**（用户在设置里把「步数」改成「多源融合」
                //   ⇒ 常态链的出口立刻变成两源中位数 + 融合源身份）。
                ambientStep.applyRules(ambientArbitrationRules(config))
            }
        }
    }

    /**
     * **常态落库**（PRD `F-WEAR-35`「采到就存，不只运动时才记录」）。
     *
     * ⚠ **记录期间不写**（见 [setRecordingActive]）—— 防重复计数。
     * ⚠ **只存聚合行**（PRD `F-WEAR-42`）：原始样本只作聚合输入、**不落库**
     *   ⇒ 由 [ambientPlanner] 按窗口聚合 ⇒ 每个窗口一行。
     * ⚠ **落库行不带行程**（`tripId = null`）⇒ 删行程不会动它（可空列不参与外键检查）。
     * ⚠ **聚合不跨源**（`F-WEAR-27`）⇒ 聚合器按 (指标 × 来源) 分桶 ⇒ 手机与设备互不混算。
     * ⚠ **去重只在「窗口行」之间做**（PRD `F-WEAR-42` ⑤）：去重键 = (归属域, 能力, 来源, **窗口起点**)，
     *   且**只认窗口行** ⇒ **老原始行不挡路**（详见 [HealthSampleDao.insertWindowRowsIfAbsent]）。
     *   ⚠⚠ **归属域 = `tripId`**（D-147）⇒ **常态行与行程行互不挡路**
     *   （旧键不含归属域 ⇒ 记录期 1 分钟窗口与常态 30 分钟窗口在 :00/:30 起点相同
     *   ⇒ 常态那半小时的聚合行被**静默丢弃**）。
     * ⚠ **一轮多行同事务写入**（审查修复：SPC-6-02）⇒ 中途失败不留半截数据。
     */
    private fun persistAmbientSample(sample: HealthSample) {
        if (recordingActive) return
        val value = sample.value ?: return
        if (!HealthSamplingPolicy.isPersistable(value)) return
        val source = sourceOf(sample)
        // ⚠ **只有能映射到数据类的能力才落库**（气压 / 海拔 / 爬升 / 配速 / 速度各有权威口径 ⇒ 不造第二份，D-37）
        val metric = sample.capability.toMetricClass() ?: return
        // ⚠⚠ 审查修复：SPC-6-11 —— **睡眠压根不进数值仲裁**（PRD v1.68 ㊱ ③ / §6.11.7 ③）：
        //   睡眠走**独立两表**（`sleep_night` / `sleep_segment` + `SleepRepository`）
        //   ⇒ ⇒ 这里**显式排除** ⇒ 绝不会有 `capability = "sleep"` 的窗口行混进通用样本表。
        if (metric == MetricClass.SLEEP) return
        val capability = metric.toHealthCapability() ?: return
        // ⚠ **用「测量时刻」**（不是接收时间）：批量拉回的样本是**一次性**到的
        //   （实测 7 天历史在 20 秒内全到）⇒ 用接收时间会把它们**几乎全丢掉**。
        val measuredAtMs = sample.measuredAtMs ?: sample.receivedAtMs

        val finalized = synchronized(ambientLock) {
            ambientPlanner.accept(
                metric = metric,
                capability = capability,
                sourceId = source.sourceId,
                sourceName = source.sourceName,
                value = value,
                measuredAtMs = measuredAtMs,
            )
        }
        // ⚠ **出口值**（PRD F-WEAR-48 ①）：推流源也按颗粒度**合成窗口**再交出去
        //   ⇒ 界面看到的与落库的是**同一份**（D-115 ⑥「同一出口」）。
        //   ⚠ 定稿值 + **进行中**的部分聚合（⚠ 界面须标注「进行中」）。
        //   ⚠ 用 `tryEmit`（**不阻塞**采集链路 ⇒ F-WEAR-48 ③「不阻塞」）；
        //     缓冲满 ⇒ 丢这一条（界面下一条就跟上；库里那份是准的）。
        for (value in finalized) {
            if (!_windowed.tryEmit(value)) Timber.w("窗口合成值下发失败（缓冲满）")
        }
        synchronized(ambientLock) {
            ambientPlanner.currentValue(
                metric = metric,
                capability = capability,
                sourceId = source.sourceId,
                sourceName = source.sourceName,
            )?.let { if (!_windowed.tryEmit(it)) Timber.w("进行中窗口值下发失败（缓冲满）") }
        }

        val rows = ambientPlanner.toRows(finalized)
        if (rows.isEmpty()) {
            // ⚠ **窗口还没结束** ⇒ 不落库（**进行中**的窗口不进库；下一个窗口的样本到来时它才定稿）
            //   ⇒ 代价：库里最多缺**最后一个窗口**（= 当前颗粒度）⇒ 可接受。
            return
        }
        scope.launch(Dispatchers.IO) {
            var written = 0
            runCatching {
                val dao = db.healthSampleDao()
                // ⚠ 审查修复：SPC-6-02 —— 一轮多行**同事务**写入（中途失败不留半截数据）
                db.withTransaction {
                    for (entity in rows) {
                        // ⚠ **诊断日志**（2026-11-19 真机落库排查补的）：
                        //   「**迟到样本**」= 时刻早于当前窗口的样本 ⇒ 聚合器**丢弃**它（不混进当前窗口）。
                        //   ⚠ 驱动每次重连都会把**同一批历史**再拉一遍 ⇒ 那一批里较旧的部分
                        //   就会被判成迟到 ⇒ **静默丢** ⇒ 不打出来就没人知道「这段时间的数据不全」。
                        Timber.i(
                            "健康样本窗口落库：指标=%s 窗口=%d~%d 样本数=%d 累计丢弃迟到样本=%d",
                            entity.capability,
                            entity.windowStartMs,
                            entity.windowEndMs,
                            entity.sampleCount,
                            ambientPlanner.droppedLateSamples,
                        )
                        // ⚠ **去重**：华为的分钟块每次重连都会把同一批历史再拉一遍
                        //   ⇒ 照落 ⇒ 同一条窗口被反复落库（库按重连次数线性膨胀）。
                        //   ⚠ **去重键 = (归属域, 能力, 来源, 窗口起点)** 且**只认窗口行**
                        //   ⇒ **老原始行（窗口列 NULL）不挡路**（PRD `F-WEAR-42` ⑤）
                        //   ⇒ 但**窗口行之间仍然去重**（重连重拉同一批历史不会重复落）。
                        //   ⚠⚠ **归属域 = `tripId`（D-147）**：常态行（`tripId IS NULL`）走
                        //   事务内先查后插，**与行程行互不挡路**（旧键不含归属域 ⇒ 会静默丢常态数据）。
                    }
                    // ⚠ 审查修复：SPC-6-02 —— 批量**原子**写入（`INSERT OR IGNORE` + 唯一索引）
                    //   ⇒ 一轮多行要么全落、要么全不落（中途失败不留半截数据）。
                    val inserted = dao.insertWindowRowsIfAbsent(rows)
                    written = inserted.count { it >= 0L }
                    // ⚠ **诊断日志**：被唯一键挡下的行 = 同一窗口已存在（正常：重连重拉）
                    if (inserted.any { it < 0L }) {
                        Timber.i(
                            "健康样本窗口落库跳过（已存在）：本轮=%d 行 落库=%d 行",
                            rows.size,
                            written,
                        )
                    }
                }
            }.onFailure { Timber.w(it, "健康样本常态落库失败") }
            // ⚠⚠ **写库真正完成之后**才发信号（PRD `F-WEAR-44` ⑦）
            //   ⚠ 发在「取数开始时」⇒ 界面读在写库之前 ⇒ 拿到的还是旧库 ⇒ 等于没做。
            //   ⚠ 一轮取数落很多行 ⇒ 由合并器**并成一轮**（见 [AmbientPersistCoalescer]）。
            if (written > 0) {
                persistCoalescer.onPersisted(atMs = System.currentTimeMillis(), rows = written)
            }
        }
    }

    /**
     * **从数据库读**历史序列（健康页画曲线用；PRD `F-WEAR-42`）。
     *
     * ⚠ 曲线要能画出「**上次**的数据」⇒ 必须读库（内存缓冲只活一个进程）。
     * ⚠ **不按 `tripId` 过滤** ⇒ 记录期间的样本（挂在行程上）也要画进同一张曲线。
     */
    override suspend fun storedHistory(
        capability: HealthCapability,
        fromMs: Long,
        toMs: Long,
    ): List<HealthSample> = withContext(Dispatchers.IO) {
        val wire = capability.wire()
        db.healthSampleDao().allBetween(fromMs, toMs)
            .filter { it.capability == wire }
            .map { entity ->
                HealthSample(
                    capability = capability,
                    value = entity.value,
                    // ⚠ 表里只有**测量时刻**（timestamp）⇒ 接收时间退回它
                    measuredAtMs = entity.timestamp,
                    receivedAtMs = entity.timestamp,
                    // ⚠ 表里没存来源类型 ⇒ **保守**取「按需查询」（不声称是实时流）
                    origin = SampleOrigin.DEVICE_SNAPSHOT,
                    sourceId = entity.sourceId,
                    sourceName = entity.sourceName,
                    // ⚠⚠ **聚合窗口五列**（PRD F-WEAR-42）：界面要靠它**按窗口切段**
                    //   （缺测处断线）⇒ 不带上来，曲线就只能按固定步长瞎切 ⇒ 一堆孤点 ⇒ 画不出来。
                    //   ⚠ **老版本落下的原始行**没有窗口列 ⇒ 这里就是 null（界面据此区分两代行）。
                    windowStartMs = entity.windowStartMs,
                    windowEndMs = entity.windowEndMs,
                    minValue = entity.minValue,
                    maxValue = entity.maxValue,
                    sampleCount = entity.sampleCount,
                )
            }
    }

    /** 当前会话；null = 未连接。 */
    private var session: DeviceSession? = null
    private var collectJob: Job? = null
    private var freshnessJob: Job? = null
    private var linkLostJob: Job? = null
    private var maintenanceJob: Job? = null
    /** **常态取数的周期循环**（PRD `F-WEAR-48` ②；周期 = 生效颗粒度）。 */
    private var fetchLoopJob: Job? = null
    /**
     * **当前的取数循环实例**（手动刷新要用它「立刻取一次」；PRD `F-WEAR-49` ②）。
     *
     * ⚠ **null = 没有取数循环** ⇒ 要么**没连上**，要么这台设备是**推流型**
     *   （戒指 / 心率带自己推 ⇒ 压根没有「按需取一次」这回事 ⇒ 见 [requestImmediateFetch]）。
     * ⚠ **断链时置 null**（见 [stopSession]）⇒ 迟到的手动刷新不会打到旧会话上。
     */
    @Volatile
    private var fetchLoop: AmbientFetchLoop? = null
    private var reconnectJob: Job? = null

    /** 最近一次成功连接用的设备（含握手复核出的身份）—— 断链后据此重建连接。 */
    private var connectedDevice: HealthDevice? = null

    /**
     * 会话代次：每次「发起新连接 / 主动断开」都自增。
     *
     * 断链回调与重连协程都带着**发起时的代次**；用户换设备 / 主动断开后代次变了 ⇒
     * 迟到的回调一律作废（否则旧协程会把刚被主动断开的连接又拉起来）。
     */
    private var sessionEpoch: Int = 0

    /** 各能力最后一次收到的**真实样本**（新鲜度判定用，不对外暴露）。 */
    private var lastHeartRate: HealthSample? = null
    private var lastSpo2: HealthSample? = null
    private var lastBattery: HealthSample? = null

    init {
        // 读登记
        scope.launch {
            settings.settings.collectLatest { s ->
                _boundDevice.value = if (s.wearDeviceId.isEmpty()) {
                    null
                } else {
                    BoundHealthDevice(
                        deviceId = s.wearDeviceId,
                        vendorId = s.wearDeviceVendor,
                        displayName = s.wearDeviceName,
                        // ⚠ **保留会话验证过的能力**：设置项变更**不该**把能力清掉
                        //   （能力来自连接后的驱动复核，不是来自设置）
                        capabilities = _boundDevice.value
                            ?.takeIf { it.deviceId == s.wearDeviceId }
                            ?.capabilities
                            ?: emptySet(),
                    )
                }
            }
        }
        // ⚠ **启动后自动连一次**（所有者 2026-11-19 指示：「程序重启后，应该自动连设备，
        //   连不上就定期再连」）⇒ 见 [autoConnectOnStart]。
        scope.launch { autoConnectOnStart() }
    }

    /**
     * **启动后自动连一次**（所有者 2026-11-19 指示）。
     *
     * ## 为什么要有
     *
     * 用户装好 App、切到「健康」页就希望**立刻看到数据** ⇒ 让他先手动点一次「连接」
     * 是**把实现细节甩给用户**。⇒ 启动就自动连上；**连不上 ⇒ 定期再连**（见 [reconnect]）。
     *
     * ## ⚠ 隐私闸门（两条，都是硬闸门）
     *
     * - **没绑定设备** ⇒ 不连（没有目标）；
     * - **「采集健康数据」关闭** ⇒ **绝不连**（PRD `F-WEAR-12`「关掉就不连设备」）
     *   —— 这条是**隐私红线**，连「试一下」都不行。
     */
    private suspend fun autoConnectOnStart() {
        val s = settings.settings.first()
        if (s.wearDeviceId.isEmpty()) return
        if (!s.wearCollectEnabled) {
            Timber.i("健康设备自动连接跳过：采集健康数据已关闭")
            return
        }
        val result = connectBound()
        if (result is HealthResult.Success) {
            Timber.i("健康设备自动连接成功")
            return
        }
        // ⚠ 连不上 ⇒ **定期再连**（与断链重连同一套退避 + 慢速兜底）
        val device = HealthDevice(
            deviceId = s.wearDeviceId,
            vendorId = s.wearDeviceVendor,
            modelName = s.wearDeviceName,
            identity = decodeIdentity(s.wearDeviceIdentity),
            firmwareVersion = null,
            capabilities = emptySet(), // 连接阶段由驱动复核
            connection = DeviceConnectionState.IDLE,
        )
        Timber.w("健康设备自动连接失败 ⇒ 开始定期重连")
        reconnectJob?.cancel()
        reconnectJob = scope.launch { reconnect(device, beginEpoch()) }
    }

    override suspend fun discover(): DeviceDiscoveryResult = withContext(Dispatchers.IO) {
        registry.discover()
    }

    /**
     * 重连已登记的设备（App 冷启动 / 记录开始时用）。
     *
     * 登记里有设备 MAC（`wearDeviceIdentity`），驱动据此直接连（`getRemoteDevice(address)`），
     * 不必重新扫描 —— 型号与能力在连接阶段由驱动重新读取与复核。
     */
    override suspend fun connectBound(): HealthResult = withContext(Dispatchers.IO) {
        val current = settings.settings.first()
        if (current.wearDeviceId.isEmpty()) {
            return@withContext HealthResult.Failure(DeviceReason.NOT_PAIRED)
        }
        // 已经连着**同一台**设备 ⇒ 直接复用：BLE 单连接，断掉重连只会白丢一段数据
        // （记录开始时 RecordingSession 也会调这里，不能把正在用的会话踢掉）
        if (_connection.value.state == DeviceConnectionState.READY &&
            session != null &&
            connectedDevice?.deviceId == current.wearDeviceId
        ) {
            return@withContext HealthResult.Success
        }
        val device = HealthDevice(
            deviceId = current.wearDeviceId,
            vendorId = current.wearDeviceVendor,
            modelName = current.wearDeviceName,
            identity = decodeIdentity(current.wearDeviceIdentity),
            firmwareVersion = null,
            capabilities = emptySet(), // 连接阶段由驱动复核
            connection = DeviceConnectionState.IDLE,
        )
        connectAndBind(device)
    }

    /**
     * **作废失败负缓存**（用户主动重试前调用 ⇒ 让下一次连接**真的去试**）。
     *
     * @see HealthRepository.invalidateConnectCache
     */
    override suspend fun invalidateConnectCache(device: HealthDevice) {
        val address = device.identity?.address ?: return
        registry.invalidateFailure(address)
    }

    override suspend fun connectAndBind(device: HealthDevice): HealthResult = withContext(Dispatchers.IO) {
        // 先断开旧会话（v1 只绑定一台 ⇒ 换设备即替换）
        disconnectQuietly()
        val epoch = beginEpoch()
        _connection.value = HealthConnection(
            state = DeviceConnectionState.CONNECTING,
            deviceName = device.modelName,
        )
        // ⚠ **探测认领**（D-92）：`vendorId` 是认领的**结果**、不是连接的**输入**
        //   ⇒ 不再「按 vendorId 找驱动」，而是交给注册表按服务指纹认领。
        //   已认领的设备（vendorId 非空）走注册表的**直连快路径**。
        try {
            val opened = registry.connect(device)
            // ⚠ **探测可能耗时 8~16 s**（逐个驱动试）⇒ 用户在这期间可能退出页面 / 断开
            //   ⇒ 必须补代次检查，否则会话仍会被绑定（与 reconnect 里已有的同类检查同款）。
            if (epoch != sessionEpoch) {
                Timber.w("探测期间会话已失效（epoch=%d），丢弃新会话", epoch)
                runCatching { opened.close() }
                return@withContext HealthResult.Failure(DeviceReason.UNKNOWN)
            }
            bindSession(opened, epoch)
            // 登记（身份标识本地留存、不导出 —— SettingsBackupMapper 是显式白名单）
            // ⚠ 用握手后的设备：MAC 以设备自述为准，固件 / 能力也已复核
            // ⚠ 厂商取**会话认领的** vendorId（`DeviceSession.vendorId`，恒非空）
            //   而不是 `opened.device.vendorId`（**可空** = 尚未认领）
            settings.setWearDevice(
                id = opened.device.deviceId,
                vendor = opened.vendorId,
                name = opened.device.modelName,
                identity = encodeIdentity(opened.device.identity),
            )
            // ⚠⚠ **持久化本次新签发的长期密钥**（华为 authCode）
            //   —— **只在首配（op=0x01）之后才有**；重连时为 null（用的就是旧凭据）。
            //   ⚠ 必须在登记写完之后：凭据要挂在「登记里的那台设备」名下。
            persistIssuedCredential(opened)
            _boundDevice.value = BoundHealthDevice(
                deviceId = opened.device.deviceId,
                vendorId = opened.vendorId,
                displayName = opened.device.modelName,
                // ⚠⚠ **保留会话复核过的能力**（2026-11-19 真机修）
                //   —— 这一行**整个替换**了 `_boundDevice` ⇒ 能力集被清成**空集**
                //   ⇒ 界面「可用指标」恒为空 ⇒ 「请点亮手表屏幕」的第 4 个条件恒不成立
                //   ⇒ 提示条**永远不出现**（真机实测：驱动明明验证出 7 项能力）。
                //   ⚠ `bindSession()` 里那次 `bound.copy(capabilities = …)` 在**首次连接**时
                //   是**空操作**（`_boundDevice` 此刻还是 null）⇒ 能力只能在这里补上。
                //   ⚠ 只带**真的验证过的**能力（驱动「要到了就算支持」）⇒ 不谎报。
                capabilities = opened.device.capabilities,
            )
            HealthResult.Success
        } catch (e: DeviceConnectionException) {
            Timber.w(e, "健康设备连接失败 reason=%s", e.reason)
            _connection.value = HealthConnection(
                state = DeviceConnectionState.UNAVAILABLE,
                reason = e.reason,
                deviceName = device.modelName,
            )
            HealthResult.Failure(e.reason)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Timber.e(t, "健康设备连接异常")
            _connection.value = HealthConnection(
                state = DeviceConnectionState.UNAVAILABLE,
                reason = DeviceReason.UNKNOWN,
                deviceName = device.modelName,
            )
            HealthResult.Failure(DeviceReason.UNKNOWN)
        }
    }

    override suspend fun disconnect(): HealthResult = withContext(Dispatchers.IO) {
        disconnectQuietly()
        _connection.value = HealthConnection(DeviceConnectionState.IDLE)
        HealthResult.Success
    }

    override suspend fun unbind(): HealthResult = withContext(Dispatchers.IO) {
        disconnectQuietly()
        settings.clearWearDevice()
        _boundDevice.value = null
        _connection.value = HealthConnection(DeviceConnectionState.IDLE)
        // ⚠ **解绑 ⇒ 历史缓冲清空**（这台设备不再属于本机了 ⇒ 它的曲线也不该再留着）
        //   ⚠ 但**已写入行程**的健康样本**不受影响**（数据属于行程，不属于设备，F-WEAR-19）
        _history.value = emptyMap()
        // ⚠ **手机计步链也放掉**（解绑 = 换了一个世界 ⇒ 计步链的零点该重来）
        //   ⇒ 下次绑上时会**重新建链**（`ensurePhoneStepChain`）。
        phoneStepJob?.cancel()
        phoneStepJob = null
        phoneStepChain?.close()
        phoneStepChain = null
        HealthResult.Success
    }

    /**
     * 某次行程的**健康数据汇总**（「按能力」的扁平视图）。
     *
     * ⚠ **委托给 [healthSummaryBySource]**（唯一口径），且**绝不混算**（PRD F-WEAR-25）：
     *   同一能力有多个来源 ⇒ 取**最近仍在报的那个来源**（当前生效源）的统计，
     *   心率曲线也只画**同一个来源**的样本（曲线与统计同源）。
     * ⚠ 单来源时与旧口径**完全相同**。
     */
    override suspend fun healthSummary(tripId: String): HealthSummary? = withContext(Dispatchers.IO) {
        val grouped = healthSummaryBySource(tripId)
        if (grouped.isEmpty()) return@withContext null
        val samples = db.healthSampleDao().byTripId(tripId)

        /** 该能力下「当前生效源」的统计（最近在报的那个；**不混算**）。 */
        fun effectiveStat(capability: HealthCapability): HealthSourceStat? {
            val group = grouped.firstOrNull { it.capability == capability } ?: return null
            return group.sources.maxByOrNull { it.lastAtMs ?: Long.MIN_VALUE }
        }

        fun summaryOf(capability: HealthCapability): MetricSummary? {
            val stat = effectiveStat(capability) ?: return null
            val avg = stat.average ?: return null
            val max = stat.max ?: return null
            val min = stat.min ?: return null
            return MetricSummary(average = avg, max = max, min = min, count = stat.count)
        }

        val hrSource = effectiveStat(HealthCapability.HEART_RATE)
        HealthSummary(
            // 来源设备名从**登记**解析（设备已解绑 ⇒ null，样本与统计照常返回；D-82）
            deviceName = _boundDevice.value?.displayName,
            heartRate = summaryOf(HealthCapability.HEART_RATE),
            spo2 = summaryOf(HealthCapability.SPO2),
            series = samples
                .filter { HealthCapability.fromWire(it.capability) == HealthCapability.HEART_RATE }
                // ⚠ 曲线只画**生效源**的样本（多源混在一张图上会自相矛盾）
                .filter { hrSource == null || it.sourceId == hrSource.sourceId }
                .map { HealthPoint(tripId, HealthCapability.HEART_RATE, it.timestamp, it.value) },
        )
    }

    /**
     * 某次行程的**按来源分组**摘要（PRD F-WEAR-25）。
     *
     * ⚠ **多源不混算**：分组键 = `capability + sourceId` ⇒ 同一个量两个来源 ⇒ 两个组，
     *   各自的 avg/max/min 独立。
     */
    override suspend fun healthSummaryBySource(tripId: String): List<HealthSummaryBySource> =
        withContext(Dispatchers.IO) {
            db.healthSampleDao().summaryBySource(tripId).toHealthSummaryBySource()
        }

    /**
     * **常态采集**样本（不挂行程）按时间范围查（PRD F-WEAR-35）。
     */
    override suspend fun ambientHealthSamples(fromMs: Long, toMs: Long): List<HealthAmbientSample> =
        withContext(Dispatchers.IO) {
            db.healthSampleDao().ambientBetween(fromMs, toMs).map { s ->
                HealthAmbientSample(
                    capability = HealthCapability.fromWire(s.capability),
                    timestampMs = s.timestamp,
                    value = s.value,
                    sourceId = s.sourceId,
                    sourceName = s.sourceName,
                )
            }
        }

    // —— 内部 ——

    /** 开一个新代次（发起连接时用）。 */
    private fun beginEpoch(): Int {
        sessionEpoch++
        return sessionEpoch
    }

    /**
     * 把一次成功建立的连接接上：置 READY → 订阅样本 → 巡检新鲜度 → 听断链 → 开测量 + 维护。
     */
    private fun bindSession(opened: DeviceSession, epoch: Int) {
        session = opened
        // ⚠ **换设备** ⇒ 历史缓冲清空：曲线上的点必须**都属于同一台设备**
        //   （混着画会让人以为是一台表测的）⇒ 断链**不清**（测量值不因断链失效），换设备才清。
        val previousDeviceId = connectedDevice?.deviceId
        if (previousDeviceId != null && previousDeviceId != opened.device.deviceId) {
            _history.value = emptyMap()
        }
        connectedDevice = opened.device
        // ⚠ **能力**：连接后由驱动复核（华为是「**要到了就算支持**」）⇒
        //   界面「可用指标」不再显示「不知道这台设备支持哪些指标」。
        //   ⚠ 只在**同一台**设备上更新（换设备时能力不跟着串）。
        _boundDevice.value = _boundDevice.value?.let { bound ->
            if (bound.deviceId == opened.device.deviceId) {
                bound.copy(capabilities = opened.device.capabilities)
            } else {
                bound
            }
        }
        _connection.value = HealthConnection(
            state = DeviceConnectionState.READY,
            deviceName = opened.device.modelName,
        )
        startCollecting(opened, epoch)
    }

    /** 订阅设备样本流，刷新实时快照。 */
    private fun startCollecting(opened: DeviceSession, epoch: Int) {
        collectJob?.cancel()
        // ⚠ **手机计步链**（常态链的第二个候选源）⇒ **建链一次**（断链重连不重建）
        ensurePhoneStepChain()
        collectJob = scope.launch {
            opened.samples().collect { sample ->
                // ⚠⚠⚠ **来源在数据层入口统一补齐**（PRD `F-WEAR-34` / `F-WEAR-25`）
                //
                // ⚠ 驱动层**故意不写来源**（华为：`HuaweiSession.sample()` 的 KDoc「来源留空 / 未标注
                //   ⇒ 来源列由**数据层**补」）⇒ 进来的每条样本都是 `sourceId="unknown"` / `sourceName=null`。
                // ⚠⚠ 以前**只有落库那条路**补了（`persistAmbientSample` → `sourceOf`）
                //   ⇒ **内存缓冲**（`_history`）与**样本流**（`_samples`）拿到的仍是「无来源」的样本
                //   ⇒ 健康页「该天最后一条样本」= **本次会话的实时缓冲行** ⇒ 来源为空
                //   ⇒ ⇒ **派生量（步数 / 活动距离 / 活动卡路里）的来源行整行消失**（真机截图 2026-11-19）。
                //
                // ⇒ ⇒ 在**入口**补一次，并**回填**给样本流 / 缓冲 / 落库 / 快照
                //   ⇒ 同一批行**处处都带来源** ⇒ 界面不必再各自想办法补
                //   （⚠ 认不出来源就还是 `unknown` ⇒ **绝不编一个假来源**）。
                val sourced = sample.withSource(sourceOf(sample))
                // 原始样本先外发（落库侧按 10 秒降采样），再更新界面快照
                _samples.emit(sourced)
                // ⚠ **历史缓冲**：页面打开前收到的样本也要能画曲线（热流 replay=0 收不到）
                appendHistory(sourced)
                // ⚠ **常态落库**（PRD F-WEAR-35「采到就存」）；记录期间由记录页的缓冲负责
                //   （⚠ **步数**先走仲裁 ⇒ 手机计步器是第二个候选源 ⇒ 落库的是**仲裁出口值**）
                persistAmbient(sourced)
                onSample(sourced)
            }
        }
        startFreshnessWatch()
        watchLinkLost(opened, epoch)
        startMaintenance(opened, epoch)
        startFetchLoop(opened, epoch)
        // 开测量（suspend + 串行写 BLE）⇒ 不阻塞建立连接；失败只记日志，不影响 READY
        scope.launch { armMeasurements(opened) }
    }

    /**
     * **手机计步链**（常态链的第二个候选源）—— **建链一次**。
     *
     * ⚠ **断链重连不重建** ⇒ 计数器的零点稳定 ⇒ 融合时两源可比
     *   （重建 ⇒ 计数归零 ⇒ 两源零点错位 ⇒ 中位数失真）。
     * ⚠ 链本身**复用记录链那一条**（`core:location` 的 `StepSourceFactory`）⇒
     *   累计值 → 增量、**设备重启回退**（`-1`）都**白拿**（不重写、不另造一套，D-37）。
     */
    private fun ensurePhoneStepChain() {
        if (phoneStepChain != null) return
        // ⚠ **链重建 ⇒ 锚点作废**（链的零点变了）⇒ 重置仲裁状态 ⇒ 下一条设备样本重新锚定。
        ambientStep.reset()
        val chain = PhoneStepChain.create(context)
        phoneStepChain = chain
        phoneStepJob = scope.launch {
            chain.source.steps.collect { steps ->
                // ⚠ 手机链**只记数**（**不触发仲裁**）⇒ 仲裁由**设备样本**触发
                //   （理由见 [AmbientStepArbitration] 的类注释 ①：两源的值必须在同一时刻比）。
                ambientStep.recordPhoneSteps(steps)
            }
        }
    }

    /**
     * **常态落库**（**步数先走仲裁**；其余量直接落库）。
     *
     * ⚠ **只有步数接仲裁**：常态链里只有步数有**第二个候选源**（手机计步器）⇒
     *   其余指标（心率 / 血氧 / 电量 …）维持原样落库 ⇒ **行为不变**。
     */
    private fun persistAmbient(sourced: HealthSample) {
        if (sourced.capability.toMetricClass() == MetricClass.STEPS) {
            val result = ambientStep.submitDeviceSample(
                sample = sourced,
                source = deviceSourceOf(sourced),
                nowMs = System.currentTimeMillis(),
            )
            if (result != null) {
                // ⚠ 出口值不可用 ⇒ **不产出样本**（绝不 0 冒充，PRD 红线）
                if (result.shouldPersist) {
                    result.sample?.let { persistAmbientSample(it) }
                }
                // ⚠ 走过仲裁就**不再**走老路（否则同一份数据会落两次 ⇒ 重复计数）
                return
            }
            // ⚠ 认不出来源（没绑定设备）⇒ 走老路（**绝不丢数据**）
        }
        persistAmbientSample(sourced)
    }

    /**
     * 样本的**设备侧候选源身份**（由 wire 串还原；**认不出来源 ⇒ null**）。
     *
     * ⚠ 样本的来源**在入口已补齐**（见 [startCollecting]）⇒ 这里直接还原即可
     *   ⇒ 落库的来源与仲裁的来源**逐字相同**（不会拆成两组，F-WEAR-25）。
     */
    private fun deviceSourceOf(sourced: HealthSample): DataSourceRef? =
        dataSourceRefOf(sourced.sourceId, sourced.sourceName)

    /**
     * **常态取数的周期循环**（PRD `F-WEAR-48` ②；所有者裁定 2026-11-19）。
     *
     * ## 周期 = **生效的输出颗粒度**
     *
     * ⚠ 周期取自仲裁层解析出来的**生效配置**（[AmbientRowPlanner.fetchIntervalMs]）
     *   ⇒ 1 分钟 / 30 分钟，**用户改了颗粒度下一轮就生效**（**一份口径**，D-37）。
     *
     * ## ⚠ 取不到就等下个周期（不阻塞式重试）
     *
     * ⚠ 表息屏时业务命令**一律不回包**（真机实测）⇒ 一次失败的取数会白等 3 块 × 8 s ≈ **24 s**
     *   ⇒ 若「阻塞式重试到分钟级」⇒ 链路被拖死、且仍然拿不到任何数据。
     * ⇒ **失败不阻断后续周期**：这一轮失败 ⇒ 直接等下一轮（[AmbientFetchLoop] 里
     *   成功与失败走**同一条**推进路径）。
     *
     * ⚠ **本驱动不支持按需刷新**（[DeviceSession.refreshSnapshot] 默认 `false`）
     *   ⇒ 循环照跑（每轮一次「不支持」的判定，代价可忽略）⇒ 驱动实现该方法后**自动生效**。
     */
    private fun startFetchLoop(opened: DeviceSession, epoch: Int) {
        // ⚠ **本驱动不支持按需刷新**（戒指 / 心率带自己推流）⇒ 不起循环（省电、无噪声）
        if (!opened.supportsSnapshotRefresh) {
            fetchLoop = null
            return
        }
        // ⚠ **循环实例留一份**（手动刷新靠它「立刻取一次」⇒ 与周期轮**共用同一个触发器**）
        val loop = AmbientFetchLoop(
            // ⚠ 每轮读一次 ⇒ 颗粒度改了下一轮就生效
            intervalMs = { ambientPlanner.fetchIntervalMs() },
            trigger = { opened.refreshSnapshot() },
            onFetchMissed = { nextAtMs ->
                // ⚠ 缺测是常态（表息屏）⇒ 只记日志，**不重试、不报错**
                Timber.w("健康设备本轮取数没取到 ⇒ 等下个周期（下次 %d）", nextAtMs)
            },
        )
        fetchLoop = loop
        fetchLoopJob?.cancel()
        fetchLoopJob = scope.launch { loop.run() }
    }

    /**
     * **请求一次即时取数**（手动刷新用；PRD `F-WEAR-49` ②）。
     *
     * ## ⚠ 它复用的是什么
     *
     * **复用 [AmbientFetchLoop] 的那个触发器**（`DeviceSession.refreshSnapshot`）
     * ⇒ 手动刷新与周期取数**走同一条命令**、**同一个锁** ⇒ 不会并发发两轮。
     *
     * ## ⚠ 三种「没取到」的成因要分清（否则界面只能给一句含糊的话）
     *
     * - **没连上** ⇒ [ImmediateFetchOutcome.NOT_CONNECTED]（页头已有连接状态 ⇒ 界面不必再提示）；
     * - **推流型设备**（戒指 / 心率带自己推）⇒ [ImmediateFetchOutcome.NOT_SUPPORTED]
     *   ⇒ 数据本来就在实时进来 ⇒ **不是失败**；
     * - **连上了但这一轮没取到**（表息屏 ⇒ 命令不回包）⇒ [ImmediateFetchOutcome.MISSED]
     *   ⇒ 这一轮**确实失败** ⇒ 界面要提示（PRD `F-WEAR-49` ③）。
     *
     * ⚠ **不得抛异常**（与驱动的 `refreshSnapshot` 同口径）⇒ 调用方不必写 try/catch。
     */
    override suspend fun requestImmediateFetch(): ImmediateFetchOutcome {
        val connected = _connection.value.state == DeviceConnectionState.READY
        val loop = fetchLoop
        if (loop == null) {
            // ⚠ 没有取数循环 ⇒ 推流型设备（数据本来就在实时进来）或没连上
            return immediateFetchOutcomeOf(
                connected = connected,
                supportsFetch = false,
                fetched = false,
            )
        }
        val fetched = try {
            loop.fetchNow()
        } catch (c: CancellationException) {
            throw c // ⚠ 取消要照传（不能被「取数失败」的兜底吞掉）
        } catch (t: Throwable) {
            Timber.w(t, "健康设备即时取数异常")
            false
        }
        return immediateFetchOutcomeOf(
            connected = connected,
            supportsFetch = true,
            fetched = fetched,
        )
    }

    /**
     * **开测量 / 续开测量 / 顺带刷电量**。
     *
     * ⚠ 这是「拿到真机能不能看到数」的关键一步：能力位图只说明**声称支持**，
     * 心率 `0x14`（窗口 180 s）与血氧 `0x3E` 不主动开 ⇒ 设备**一条数据都不推**。
     */
    private suspend fun armMeasurements(opened: DeviceSession) {
        val capabilities = opened.device.capabilities
        MeasurementArmingPolicy.targets(capabilities).forEach { capability ->
            val started = try {
                opened.startMeasurement(capability)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                Timber.w(t, "开启 %s 测量异常", capability)
                false
            }
            if (started) {
                Timber.i("已开启 %s 测量", capability)
            } else {
                Timber.w("开启 %s 测量失败（能力位图 = %s）", capability, capabilities)
            }
        }
        if (MeasurementArmingPolicy.shouldRefreshBattery(capabilities)) {
            try {
                opened.startMeasurement(HealthCapability.BATTERY)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                Timber.w(t, "开启电量测量异常")
            }
        }
    }

    /**
     * 窗口续开 + 电量刷新（每 [DeviceSession.measurementRenewalMs] 一次）。
     *
     * 没有窗口概念的驱动（标准 BLE 服务自己推）⇒ 不启动维护协程。
     */
    private fun startMaintenance(opened: DeviceSession, epoch: Int) {
        maintenanceJob?.cancel()
        maintenanceJob = null
        val renewalMs = opened.measurementRenewalMs ?: return
        maintenanceJob = scope.launch {
            while (isActive) {
                delay(renewalMs)
                if (epoch != sessionEpoch) return@launch
                armMeasurements(opened)
            }
        }
    }

    /** 听断链信号 ⇒ 交给 [onLinkLost]（重连策略在那边）。 */
    private fun watchLinkLost(opened: DeviceSession, epoch: Int) {
        linkLostJob?.cancel()
        linkLostJob = scope.launch {
            opened.linkLost.collect { onLinkLost(opened, epoch) }
        }
    }

    /**
     * 断链处理：**指标立刻置「—」**（不显示冻结值，F-WEAR-11）→ UI 置「重连中」→ 退避重连。
     *
     * 重连成功会重新走一遍驱动的握手（时间同步 + 能力复核，§6.1 / §6.2），
     * 然后重新订阅样本、重新开测量。
     */
    private fun onLinkLost(opened: DeviceSession, epoch: Int) {
        // 代次不符 / 不是当前会话 ⇒ 迟到的旧回调，忽略
        if (epoch != sessionEpoch || session !== opened) return
        val device = connectedDevice ?: return
        Timber.w("健康设备断链（epoch=%d），开始退避重连", epoch)
        stopSession()
        _connection.value = HealthConnection(
            state = DeviceConnectionState.RECONNECTING,
            deviceName = device.modelName,
        )
        reconnectJob?.cancel()
        reconnectJob = scope.launch { reconnect(device, epoch) }
    }

    /**
     * 退避重连（[ReconnectPolicy]）：成功即恢复采集，耗尽则置 `UNAVAILABLE`。
     *
     * @param epoch 发起重连时的代次；期间用户换设备 / 主动断开 ⇒ 立刻放弃。
     */
    private suspend fun reconnect(device: HealthDevice, epoch: Int) {
        var attempt = 0
        while (ReconnectPolicy.shouldRetry(attempt)) {
            if (epoch != sessionEpoch) return
            delay(ReconnectPolicy.backoffMs(attempt))
            if (epoch != sessionEpoch) return
            // 按厂商路由到对应驱动（多厂商注册表）
            // ⚠ `vendorId` 现在**可空**（null = 尚未认领）⇒ 这里显式收口：
            //   没有厂商就没有驱动可找 ⇒ 与「厂商驱动不在注册表里」同等处理。
            //   （T2 引入认领流程后，这里会变成「认领失败 ⇒ NO_SUPPORTED_DRIVER」。）
            val vendorId = connectedDevice?.vendorId ?: device.vendorId
            val driver = vendorId?.let { registry.driverFor(it) }
            if (driver == null) {
                // 厂商驱动不在注册表里 ⇒ 无从重连 ⇒ 与「重连耗尽」同等处理
                Timber.w("健康设备重连找不到厂商驱动（vendorId=%s），置为不可用", vendorId)
                markUnavailable(device)
                return
            }
            try {
                val opened = driver.connect(device)
                if (epoch != sessionEpoch) {
                    // 连接期间用户换设备 / 主动断开了 ⇒ 这个新会话没人要
                    runCatching { opened.close() }
                    return
                }
                Timber.i("健康设备重连成功（第 %d 次尝试）", attempt + 1)
                bindSession(opened, epoch)
                // ⚠⚠ **重连时若跑过首配（此前没有凭据）⇒ 把新签发的 authCode 存下来**
                //   —— 否则下一次重连又会去跑 op=0x01 ⇒ 表侧回「peer device already exists
                //   in the group」⇒ **第二次首配必被拒**。
                persistIssuedCredential(opened)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                attempt++
                Timber.w(t, "健康设备重连失败（第 %d/%d 次）", attempt, ReconnectPolicy.MAX_ATTEMPTS)
            }
        }
        if (epoch != sessionEpoch) return
        // 能走到这里说明「刚才是连上过的」⇒ 不可能是「绑在别的手机上」：
        // 最贴近事实的原因是设备不再工作（离开范围 / 没电 / 关机，§6.3）
        Timber.w(
            "健康设备快速重连耗尽（%d 次），置为不可用并转入慢速定期重连",
            ReconnectPolicy.MAX_ATTEMPTS,
        )
        markUnavailable(device)
        // ⚠⚠ **慢速定期重连**（所有者 2026-11-19：「连不上就定期再连」）
        //
        // 快速退避（10 次 / 约 3 分钟）耗尽**不代表放弃** ⇒ 继续**每 5 分钟**试一次，
        // 直到：连上 / 用户主动断开或解绑（`disconnectQuietly` 会取消本协程）/ 隐私开关关闭。
        //
        // ⚠ 设备可能只是「暂时不在手边」（充电 / 放桌上 / 没电）⇒ 不该因为一次失败就永久放弃。
        while (epoch == sessionEpoch) {
            delay(SLOW_RECONNECT_INTERVAL_MS)
            if (epoch != sessionEpoch) return
            // ⚠ 隐私闸门：采集开关关了 ⇒ 彻底停止尝试（PRD F-WEAR-12）
            if (!settings.settings.first().wearCollectEnabled) {
                Timber.i("慢速重连停止：采集健康数据已关闭")
                return
            }
            val vendorId = connectedDevice?.vendorId ?: device.vendorId
            val driver = vendorId?.let { registry.driverFor(it) }
            if (driver == null) {
                // 厂商驱动不在注册表里 ⇒ 无从重连 ⇒ 彻底放弃
                Timber.w("慢速重连找不到厂商驱动（vendorId=%s），停止", vendorId)
                return
            }
            try {
                val opened = driver.connect(device)
                if (epoch != sessionEpoch) {
                    runCatching { opened.close() }
                    return
                }
                Timber.i("健康设备慢速重连成功")
                bindSession(opened, epoch)
                persistIssuedCredential(opened)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.w(t, "健康设备慢速重连失败（%d ms 后再试）", SLOW_RECONNECT_INTERVAL_MS)
            }
        }
    }

    /** 置为不可用（[DeviceReason.DEVICE_NOT_POWERED]）：**重连耗尽 / 驱动缺失共用**这一条失败路径。 */
    private fun markUnavailable(device: HealthDevice) {
        _connection.value = HealthConnection(
            state = DeviceConnectionState.UNAVAILABLE,
            reason = DeviceReason.DEVICE_NOT_POWERED,
            deviceName = device.modelName,
        )
    }

    private fun onSample(sample: HealthSample) {
        val value = sample.value
        // 未上报（null）⇒ **不更新**，UI 继续显示「—」（绝不显示 0 冒充，PRD F-WEAR-11）
        if (value == null) return
        // ⭐ 来源（PRD F-WEAR-34「界面要能显示数据来源」）⇒ 与落库口径**同源**
        val source = sourceOf(sample)
        // ⚠ **测量时刻**（设备时钟；无设备时钟时退回手机接收时间）
        //   ⇒ 华为这类「按需查询」设备必须标出「这是什么时候测的」（否则界面等于骗人）
        val measuredAt = sample.measuredAtMs ?: sample.receivedAtMs
        when (sample.capability) {
            HealthCapability.HEART_RATE -> {
                lastHeartRate = sample
                _snapshot.value = _snapshot.value.copy(
                    heartRateBpm = value,
                    heartRateSource = source,
                    heartRateAtMs = measuredAt,
                )
            }
            HealthCapability.SPO2 -> {
                lastSpo2 = sample
                _snapshot.value = _snapshot.value.copy(
                    spo2Percent = value,
                    spo2Source = source,
                    spo2AtMs = measuredAt,
                )
            }
            HealthCapability.BATTERY -> {
                lastBattery = sample
                _snapshot.value = _snapshot.value.copy(
                    batteryPercent = value.toInt(),
                    batterySource = source,
                    batteryAtMs = measuredAt,
                )
            }
            else -> Unit // DEVICE_INFO / UNKNOWN 不是数值指标
        }
    }

    /**
     * 样本的**来源**（界面显示用；PRD F-WEAR-34）。
     *
     * ⚠ **优先用样本自带的 wire 串** ⇒ 与落库 / 分组统计里的来源**逐字相同**
     *   （界面显示的来源与详情页统计里的来源对得上）。
     * ⚠ 老驱动还没写来源 ⇒ 回退到**设备登记**（设备名 / 稳定 id）⇒ **绝不编一个假来源**；
     *   连登记也没有 ⇒ `unknown`（界面不显示来源那一行）。
     *
     * ⚠⚠ **口径在 [resolveSampleSource]（纯函数 ⇒ 可 JVM 单测）**：这里只把
     *   「当前绑定的设备」传进去 ⇒ **入口 / 落库 / 快照三处用的是同一份口径**
     *   （⇒ 内存里的行与落库的行，来源**逐字相同** ⇒ 按来源分组统计不会拆成两组）。
     */
    private fun sourceOf(sample: HealthSample): SampleSource {
        val bound = _boundDevice.value
        return resolveSampleSource(
            sample = sample,
            vendorId = bound?.vendorId,
            deviceId = bound?.deviceId,
            displayName = bound?.displayName,
        )
    }

    /**
     * 新鲜度巡检：值过期就**置空**（UI 显示「—」）。
     *
     * ⚠ 设备停发时不能让最后一个值**冻结**在界面上（PRD F-WEAR-11 明令禁止冻结值）。
     * ⚠ 电量是**慢变量**：同样走新鲜度，但窗口放宽到 [BATTERY_MAX_AGE_MS]（5 分钟），
     * 配合 [startMaintenance] 的周期刷新，不会每 30 秒闪一次「—」。
     *
     * ## ⚠ 窗口按**样本来源类型**区分（2026-11-19 真机实测）
     *
     * - **实时推流**设备（戒指 / 心率带）⇒ [FRESHNESS_MAX_AGE_MS]（30 s）
     *   ⇒ 断链后旧值立刻消失（不冻结）；
     * - **按需查询**设备（华为手表：没有实时流，只能拉分钟块）⇒ [SNAPSHOT_MAX_AGE_MS]（10 分钟）
     *   ⇒ 否则刚拉到的样本 **30 秒后就被清空**，界面永远「无数据」（实测踩过）。
     *   ⚠ 这一类设备「不冻结」靠**界面标注测量时刻**实现（`HealthSnapshot.heartRateAtMs`）。
     */
    private fun startFreshnessWatch() {
        freshnessJob?.cancel()
        freshnessJob = scope.launch {
            while (isActive) {
                delay(FRESHNESS_CHECK_INTERVAL_MS)
                val now = System.currentTimeMillis()
                val current = _snapshot.value
                val next = current.copy(
                    heartRateBpm = current.heartRateBpm.takeIf {
                        FreshnessPolicy.isFresh(lastHeartRate, now, FRESHNESS_MAX_AGE_MS, SNAPSHOT_MAX_AGE_MS)
                    },
                    spo2Percent = current.spo2Percent.takeIf {
                        FreshnessPolicy.isFresh(lastSpo2, now, FRESHNESS_MAX_AGE_MS, SNAPSHOT_MAX_AGE_MS)
                    },
                    batteryPercent = current.batteryPercent.takeIf {
                        FreshnessPolicy.isFresh(lastBattery, now, BATTERY_MAX_AGE_MS, SNAPSHOT_MAX_AGE_MS)
                    },
                )
                if (next != current) _snapshot.value = next
            }
        }
    }

    /**
     * 停采集 / 巡检 / 维护并关闭会话，清空快照。
     *
     * ⚠ **保留 [connectedDevice]**：断链重连还要靠它重建连接。
     *
     * ## ⚠⚠ **历史缓冲**这里**不清空**（2026-11-19 真机实测改的）
     *
     * 此前「逐场重建」⇒ 断链即清空 ⇒ **刚采到的测量值被自己抹掉了**
     * （实测：11:28 采到 38 条，11:30 手表断链 ⇒ 界面回到「无数据」，
     * 而那些**心率是真实测量过的**）。
     *
     * ⇒ **测量值不会因为链路断了就失效** —— 它是**过去某一刻测出来的**，
     * 断链只意味着「**拿不到新的**」，不影响已有的。
     * ⇒ 真正的清空时机是**换设备**（见 [attachSession]）与**解绑**（见 [unbind]）。
     */
    private fun stopSession() {
        collectJob?.cancel()
        collectJob = null
        freshnessJob?.cancel()
        freshnessJob = null
        maintenanceJob?.cancel()
        maintenanceJob = null
        // ⚠ 取数循环也停（断链 ⇒ 没有会话可拉了 ⇒ 等重连成功再由 [startCollecting] 重开）
        fetchLoopJob?.cancel()
        fetchLoopJob = null
        // ⚠⚠ **循环实例也要清**（手动刷新靠它「立刻取一次」⇒ 留着旧实例 ⇒
        //   迟到的手动刷新会打到**已经关掉的旧会话**上 ⇒ 白等一轮超时）
        fetchLoop = null
        session?.let { runCatching { it.close() } }
        session = null
        lastHeartRate = null
        lastSpo2 = null
        lastBattery = null
        _snapshot.value = HealthSnapshot(phoneSources = phoneMetricSources())
    }

    /** 主动断开：停一切、作废旧代次（迟到的回调与重连协程全部失效）。 */
    private fun disconnectQuietly() {
        sessionEpoch++
        linkLostJob?.cancel()
        linkLostJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        stopSession()
        connectedDevice = null
    }

    /**
     * **持久化本次连接新签发的长期凭据**（华为 HiChain3 的 **authCode**）。
     *
     * ## 为什么在编排层写（而不是驱动里写）
     *
     * ⚠ **驱动不能依赖 datastore**（依赖方向是 `core:data → core:wearable`）
     *   ⇒ 驱动只把「刚签发的凭据」挂在会话上（[DeviceSession.issuedCredential]），
     *   **由本层落盘**。
     *
     * ## 保密口径
     *
     * ⚠⚠ **这是长期密钥（可解密该设备的会话）**：**只存本机、不导出、不上传**
     *   （PRD F-WEAR-18；备份导出是**显式白名单** ⇒ 这个键不在其中 ⇒ 不进 settings.json / ZIP）。
     * ⚠ **换设备 / 解绑 ⇒ 一并清掉**（见 `SettingsRepository.clearWearDevice`）。
     */
    private suspend fun persistIssuedCredential(opened: DeviceSession) {
        val credential = opened.issuedCredential ?: return
        // ⚠ **写盘失败不许拖垮连接** —— 会话已经建好了（能用），
        //   为一个「存密钥」失败把整条连接判成失败更糟 ⇒ 只记一条日志。
        try {
            settings.setWearDeviceAuthCode(
                deviceId = credential.deviceId,
                authCodeHex = credential.secret.toHexLower(),
            )
        } catch (e: CancellationException) {
            throw e // ⚠ 取消要照传（不能被「存密钥」的兜底吞掉）
        } catch (e: Exception) {
            // ⚠ **不打密钥的值**（只打设备 id 与原因）
            Timber.w("长期密钥写入失败（deviceId=%s）：%s", credential.deviceId, e.message)
        }
    }

    /** 身份标识编码成单串存登记（**本地留存、不导出**）。 */
    private fun encodeIdentity(identity: DeviceIdentity?): String {
        if (identity == null) return ""
        return listOf(
            identity.address.orEmpty(),
            identity.serial.orEmpty(),
            identity.vendorCode.orEmpty(),
            identity.productCode.orEmpty(),
        ).joinToString("|")
    }

    /** [encodeIdentity] 的逆操作（重连时用它还原地址）。 */
    private fun decodeIdentity(encoded: String): DeviceIdentity? {
        if (encoded.isBlank()) return null
        val parts = encoded.split("|")
        fun part(i: Int): String? = parts.getOrNull(i)?.takeIf { it.isNotEmpty() }
        val address = part(0)
        val serial = part(1)
        val vendorCode = part(2)
        val productCode = part(3)
        if (address == null && serial == null && vendorCode == null && productCode == null) return null
        return DeviceIdentity(
            address = address,
            serial = serial,
            vendorCode = vendorCode,
            productCode = productCode,
        )
    }

    private companion object {
        /** 新鲜度上限：超过这个时间没收到新样本 ⇒ 值置空。 */
        const val FRESHNESS_MAX_AGE_MS = 30_000L
        const val FRESHNESS_CHECK_INTERVAL_MS = 5_000L

        /**
         * **按需查询型**设备（华为手表：健康数据不走实时流，只能拉分钟块）的新鲜度上限。
         *
         * ⚠ **为什么需要它**（2026-11-19 真机实测）：分钟块是**一次性拉取**的历史读数 ——
         * 若沿用 [FRESHNESS_MAX_AGE_MS]（30 s），样本**收到 30 秒后就被判过期置空**
         * ⇒ 界面**永远显示「无数据」**，而日志里明明刚拉到 16 条样本。
         * ⇒ 10 分钟窗口：拉一次能看一阵子（也够让用户看清「这个数是什么时候测的」）。
         *
         * ⚠ 这一类设备的「**不显示冻结值**」靠**界面标注测量时刻**实现
         * （`HealthSnapshot.heartRateAtMs` ⇒ 界面显示「测于 11:02」），
         * **不是**靠置空（置空等于什么都看不到）。
         */
        const val SNAPSHOT_MAX_AGE_MS = 10 * 60_000L

        /**
         * 历史缓冲**每能力**保留的最大条数。
         *
         * ⚠ 一天的分钟级心率也就 1440 条 ⇒ 1440 足够画一天的曲线；
         * ⚠ 上限防的是**实时推流设备**长时间跑之后把内存吃光（1 Hz × 1 小时 = 3600 条）。
         */
        const val HISTORY_MAX_PER_CAPABILITY = 2_000

        /**
         * **慢速定期重连**的间隔（毫秒）= **5 分钟**。
         *
         * ⚠ 快速退避（[ReconnectPolicy]，约 3 分钟 / 10 次）耗尽**不等于放弃** ——
         * 设备可能只是「暂时不在手边」（充电 / 放桌上 / 没电）⇒ 每 5 分钟再试一次。
         *
         * ⚠ 5 分钟是折中：太短会白耗手机电量（每次连接都要走 RFCOMM + 握手），
         * 太长则用户「把手表拿回来」后要等很久才自动连上。
         */
        const val SLOW_RECONNECT_INTERVAL_MS = 5 * 60_000L

        /**
         * 电量单独一只钟：电量是慢变量，30 秒就闪「—」纯属噪音；
         * 5 分钟窗口配合窗口续开时的顺带刷新（150 s 一次）⇒ 一直在有效期内。
         */
        const val BATTERY_MAX_AGE_MS = 5 * 60_000L
    }
}
