package com.gohiking.feature.health

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.data.repository.SleepRepository
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.DEFAULT_SLEEP_STAGE_PRIORITY
import com.gohiking.core.wearable.domain.sleepStagePriorityOf
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * 健康页（P-25 / `F-WEAR-36`）的界面状态。
 *
 * ⚠ 这里**只放原始数据**（连接状态 / 快照 / 最新样本），不放拼好的 `List<WearMetricEntry>`：
 * 指标名 / 单位 / 来源名都要用 `stringResource` 取，而 ViewModel 拿不到资源；
 * 一旦把已格式化的文案缓存在 ViewModel 里，切换语言（Activity 重建但 ViewModel 存活）就会停在旧语言
 * —— 记录页 N-07 已经踩过这个坑。⇒ 组装留在 Compose 侧调 [buildDayEntries]（纯函数、可单测）。
 *
 * @property connection 连接状态（决定设备侧的数值是否可信，PRD §9.0.4）。
 * @property snapshot 实时指标快照（心率 / 血氧 / 电量 + 各自来源）。
 * @property latestSamples 每个能力**最新一条**样本（步数等不在快照里的指标靠它）。
 * @property history 每个能力的**历史序列**（画曲线用；所有者 2026-11-19 指示
 *   「各个指标中都应该画图展示历史数据」）。
 * @property storedHistory 从**数据库**读到的历史（**跨重启还在** ⇒ 曲线能画出「上次的数据」）。
 * @property days **按天分组**的数据（今天在前；页面按天分页，可左右滑动切换）。
 * @property lastSampleAtMs 最近一条样本的接收时刻（epoch 毫秒）；null = 本次进入页面后还没收到样本。
 */
data class HealthUiState(
    val connection: HealthConnection = HealthConnection(DeviceConnectionState.IDLE),
    val snapshot: HealthSnapshot = HealthSnapshot(),
    val latestSamples: Map<HealthCapability, HealthSample> = emptyMap(),
    val history: Map<HealthCapability, List<HealthSample>> = emptyMap(),
    val storedHistory: Map<HealthCapability, List<HealthSample>> = emptyMap(),
    val days: List<HealthDayGroup> = emptyList(),
    val lastSampleAtMs: Long? = null,
    /**
     * ⚠⚠ **当前的时区偏移（分钟）**（审查修复：**STD-5-10**）。
     *
     * ⚠ **界面不许再读系统默认时区**（`ZoneId.systemDefault()` / `LocalDate.now()`）
     *   ⇒ ⇒ 否则**界面与 ViewModel 各算各的** ⇒ ⇒ 跨时区时
     *   「测于 HH:mm」与归属日可能**对不上**（⚠ D-138 明文要求「界面与 ViewModel 同一套时区口径」）。
     * ⇒ ⇒ 偏移由 ViewModel 计算（[currentTzOffsetMinutes]）⇒ **界面只消费这一份**。
     */
    val tzOffsetMinutes: Int = currentLocalTzOffsetMinutes(),
    /**
     * ⚠⚠ **「今天」（按 [tzOffsetMinutes] 算）**（审查修复：**STD-5-10**）。
     *
     * ⚠ 空态与日期标签都要用它 ⇒ ⇒ 不许在界面里另算一份（⚠ 两份口径会打架）。
     */
    val today: LocalDate = localDateOfOffset(tzOffsetMinutes),
)

/**
 * 健康页 ViewModel：只做「把 [HealthRepository] 的三路数据收敛成一份界面状态」。
 *
 * ## 为什么是一份 [StateFlow] 而不是三个
 *
 * 指标条目同时依赖「连接状态 + 快照 + 样本」——三路分开读，界面会出现
 * 「状态已经是 READY、值还是上一帧的 null」这类中间态闪烁；`combine` 之后一次性更新。
 *
 * ## ⚠ 样本流是 `SharedFlow(replay = 0)`（可接受的空窗）
 *
 * [HealthRepository.samples] 是**热流且不重放**：本页进入之前发生的样本收不到。
 * 步数因此要等页面进入后的**下一条**样本才出现（空窗期显示「无数据」，不是显示旧值）。
 * 这是数据层既定契约（fixture 给界面看的聚合值在 [HealthRepository.snapshot] 里，
 * 而 snapshot 不含步数），⇒ 宁可短暂「无数据」，也不自己造一个步数缓存。
 *
 * ## 为什么用 `WhileSubscribed`
 *
 * 页面切走（底部 Tab 切到别处）后不再收集样本流：样本是「记录 / 采集」链路的副产物，
 * 健康页只是**观察者**，没有理由让它在后台一直持有订阅。
 */
class HealthViewModel(
    private val repo: HealthRepository,
    /**
     * **睡眠仓储**（⚠ 可空 ⇒ Hilt 不可用 / 没绑定时**降级成「无数据」**，不崩）。
     *
     * ⚠ 睡眠走**独立通道**（表 `sleep_night` / `sleep_segment` ⇒ 装不下「一夜多段」）
     * ⇒ ⇒ 这里只依赖**接口**（与 [repo] 同款：feature 不碰实现）。
     */
    private val sleepRepository: SleepRepository? = null,
    /**
     * **设置仓储**（⚠ 审查整改：**D-151** —— 睡眠阶段优先级）。
     *
     * ⚠ **可空** ⇒ 取不到时**退回缺省顺序**（深睡 > 浅睡 > 快速眼动 > 清醒）⇒ **不崩、也不乱排**。
     */
    private val settingsRepository: SettingsRepository? = null,
    /**
     * **「当前时区偏移（分钟）」的注入口**（⚠ **必填注入** ⇒ 不在业务逻辑里读系统默认时区）。
     *
     * ⚠ 默认值 = 仓库既有的取法（见 [currentLocalTzOffsetMinutes]）
     * ⇒ ⇒ 调用点不用改（⚠ 但**测试可以换偏移** ⇒ 单测确定）。
     */
    private val currentTzOffsetMinutes: () -> Int = ::currentLocalTzOffsetMinutes,
) : ViewModel() {

    /**
     * 每个能力的最新一条**带数值**的样本。
     *
     * - 丢弃 `value == null` 的样本：null = 设备没上报（≠ 0），收进来只会让「最新一条」变成空值；
     * - 用 `runningFold` 而不是 `scan`：类型稳定在 `Map`，UI 侧不用再判空。
     */
    private val latestSamples: StateFlow<Map<HealthCapability, HealthSample>> =
        repo.samples
            .runningFold(emptyMap<HealthCapability, HealthSample>()) { acc, sample ->
                if (sample.value == null) acc else acc + (sample.capability to sample)
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = emptyMap(),
            )

    /**
     * **从数据库读历史**（跨重启还在）。
     *
     * ⚠ 读**最近 7 天** —— 覆盖「今天」+ 昨夜 + 前几天（手表的分钟块是环形缓冲）。
     *
     * ⚠⚠ **什么时候重读**（PRD `F-WEAR-44` ⑦）：
     * - **进页面**（init）⇒ 先把库里**已有的**行显示出来（**设备没连上也有东西看**）；
     * - **连接就绪** ⇒ 尽快重读一次（库里已有的行先显示出来）；
     * - ⚠⚠ **落库完成**（[HealthRepository.ambientPersisted]）⇒ **这才是「连上后自动更新」的那一下**
     *   —— 连接就绪发生在**取数之前** ⇒ 只靠它重读 ⇒ 读到的还是**写库之前**的库。
     */
    private val storedHistory = MutableStateFlow<Map<HealthCapability, List<HealthSample>>>(emptyMap())

    init {
        // ⚠ 读库是 suspend ⇒ 放进协程（不能直接在 init 里调）
        viewModelScope.launch { reloadStoredHistory() }
        // ⚠ 连接状态变成 READY ⇒ **先**重读一次（把库里**已有的**行显示出来，别等下一轮取数）
        viewModelScope.launch {
            repo.connection.map { it.state }.distinctUntilChanged().collect { state ->
                if (state == DeviceConnectionState.READY) reloadStoredHistory()
            }
        }
        // ⚠⚠ **落库完成后重读**（PRD `F-WEAR-44` ⑦；所有者裁定 2026-11-19）
        //
        // ⚠ **为什么上面那条不够**：连接就绪发生在**取数之前**
        //   （取数 → 聚合 → 写库都在就绪**之后**）⇒ 靠它重读 ⇒ 读到的还是**写库之前**的库
        //   ⇒ 页面永远停在旧数据 ⇒「连上后自动更新最新数据」这条做不到。
        // ⇒ 必须等「**这一轮取数已经落库**」的信号（数据层在**写库真正完成之后**才发）。
        //
        // ⚠ `collectLatest`：信号来了就把上一次没读完的重读**取消** ⇒ 不会越攒越多。
        viewModelScope.launch {
            repo.ambientPersisted.collectLatest { reloadStoredHistory() }
        }
    }

    /** 重读数据库里的历史（按能力分桶）。 */
    private suspend fun reloadStoredHistory() {
        val now = System.currentTimeMillis()
        val from = now - HISTORY_WINDOW_MS
        val loaded = mutableMapOf<HealthCapability, List<HealthSample>>()
        for (capability in TRACKED_CAPABILITIES) {
            val rows = repo.storedHistory(capability, from, now)
            if (rows.isNotEmpty()) loaded[capability] = rows
        }
        storedHistory.value = loaded
    }

    // ————————————————————————————————— 手动刷新（PRD F-WEAR-49） —————————————————————————————————

    /**
     * **手动刷新中**（下拉指示器；PRD `F-WEAR-49` ③）。
     *
     * ⚠ **单独一个流**（不塞进 [state]）⇒ [state] 的 `combine` 已经有五路了
     *   ⇒ 再加一路就得换成数组版 ⇒ 收益不抵可读性损失。
     */
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /**
     * **手动刷新的提示**（一次性事件；PRD `F-WEAR-49` ③「失败也要收起并给出提示」）。
     *
     * ⚠ 用 [Channel] 而不是 `StateFlow` ⇒ 提示**只发一次**
     *   （`StateFlow` 会一直拿着旧值 ⇒ 旋屏 / 切页时会重复弹）。
     */
    private val refreshNotices = Channel<HealthRefreshNotice>(Channel.BUFFERED)
    val refreshNotice: Flow<HealthRefreshNotice> = refreshNotices.receiveAsFlow()

    /**
     * **手动刷新**（PRD `F-WEAR-49` ②）。
     *
     * ## 它真的做三件事
     *
     * 1. **重读库** —— 当天与历史天的数值 / 来源 / 曲线；
     * 2. **设备已连接时请求一次即时取数** —— **不必等下一个周期**；
     * 3. 结束后**重读一次**（取回来的数据落库后才进得了曲线）。
     *
     * ## ⚠ 不取代自动刷新
     *
     * 落库完成信号（[HealthRepository.ambientPersisted]）那条路**照旧**（PRD `F-WEAR-44` ⑦）
     * ⇒ 手动刷新与自动刷新**并存** ⇒ 手动刷完不必再等自动那一轮。
     *
     * ## ⚠⚠ 不许把界面卡在「刷新中」
     *
     * ⚠ [runHealthRefresh] **不抛异常**（取消除外）⇒ 无论成功、失败、取数超时，
     *   [_refreshing] 都会在 `finally` 里**落回 false** ⇒ 指示器**一定收起**。
     */
    fun refresh() {
        // ⚠ **已经在刷就忽略**（用户连着下拉 ⇒ 不排队、不并发发两轮取数）
        if (_refreshing.value) return
        _refreshing.value = true
        viewModelScope.launch {
            try {
                val notice = runHealthRefresh(
                    requestImmediateFetch = { repo.requestImmediateFetch() },
                    reloadStoredHistory = { reloadStoredHistory() },
                )
                if (notice != null) refreshNotices.trySend(notice)
            } finally {
                // ⚠⚠ **不论成功还是失败都要收起**（PRD `F-WEAR-49` ③）
                _refreshing.value = false
            }
        }
    }

    /**
     * 界面状态：连接 + 快照 + 最新样本 + **历史序列** + **库里的历史**，合成一帧。
     *
     * ⚠ [repo.history] 是**数据层的历史缓冲**（不是本页自己攒的）——
     * 因为华为这类**按需查询**设备是在**连接建立时**一次性把历史分钟块拉回来的
     * ⇒ 那批数据落在「页面还没打开」的时候 ⇒ 本页自己攒（订阅 `samples` 热流）**攒不到**。
     *
     * ⚠ [storedHistory] 是**从数据库读的**（跨重启还在）⇒ 曲线要能画出「上次的数据」
     * （所有者 2026-11-19：「图表中应该读取数据库历史数据，进行展示」）。
     */
    val state: StateFlow<HealthUiState> =
        combine(
            repo.connection,
            repo.snapshot,
            latestSamples,
            repo.history,
            storedHistory,
        ) { connection, snapshot, samples, history, stored ->
            // ⚠⚠ **时区口径只有这一份**（审查修复：STD-5-10）
            //   ⇒ ⇒ 界面与 ViewModel **同一套**（⚠ D-138 的要求）
            val tzOffsetMinutes = currentTzOffsetMinutes()
            HealthUiState(
                connection = connection,
                snapshot = snapshot,
                latestSamples = samples,
                history = history,
                storedHistory = stored,
                // ⚠ **按天分组**（今天在前）：一次能拉回 6 天的数据 ⇒ 全画一张图会把今天压成细线
                // ⚠⚠ **归属日用同一份偏移**（审查修复：STD-5-10）
                days = buildDayGroups(
                    stored = stored,
                    live = history,
                    tzOffsetMinutes = tzOffsetMinutes,
                ),
                lastSampleAtMs = samples.values.maxOfOrNull { it.receivedAtMs },
                // ⚠⚠ **时区口径只有这一份**（审查修复：STD-5-10）⇒ 界面不许再读系统默认时区
                tzOffsetMinutes = tzOffsetMinutes,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = HealthUiState(),
        )

    /**
     * **某个日期的睡眠**（= 那个窗口里**归到这一天**的所有段觉；没有 ⇒ `null`）。
     *
     * ## ⚠⚠ 读口径：**窗口 → 融合 → 按「醒来时刻」归属**（所有者裁定 2026-11-20）
     *
     * - ⚠⚠ **不是**「按归属日取当天那一夜」：睡眠**跨本地午夜**（23:10 → 07:05）
     *   ⇒ ⇒ 按归属日过滤**永远读不到**昨夜的那一觉；
     * - ⚠⚠ **不是**「同一天多条夜 ⇒ 择一」（⚠ 旧口径按「最新落库」择一 ⇒ **第二个来源整段被丢掉**
     *   ⇒ ⇒ 与「不冲突各按各的 / 冲突深睡优先」**直接冲突**）；
     * - ⇒ ⇒ **读一个时间窗** ⇒ **区间融合** ⇒ **按「醒来时刻落在哪天」归属**
     *   ⇒ ⇒ 夜间觉（23:10(D-1) → 07:05(D)）与白天补觉（13:00 → 14:00）**都归 D**。
     *
     * ## ⚠⚠ 窗口 = `[D-1 本地零点, D+1 本地零点)`
     *
     * ⚠ 为什么是**两天宽**：昨夜开始的那一觉（23:10(D-1) → 07:05(D)）**起点在 D-1**
     * ⇒ ⇒ 窗口只覆盖 D 的话**读不到它** ⇒ ⇒ 往前多取一天；
     * ⚠ 而「23:10(D) → 07:05(D+1)」**也在**窗口里（⚠ 但它**归 D+1** ⇒ D 这一页不显示它）。
     *
     * ## ⚠⚠ 「当前选中日期」就是**传进来的这个 `date`**
     *
     * - 健康页按天分页（⚠ 页面上的每一天 = 一个 `HealthDayGroup.day`）
     *   ⇒ ⇒ 界面把**当前那一页的日期**传进来（见 `HealthScreen` 的 `DayPage`）⇒ **不猜**。
     *
     * ## ⚠ 为什么用**观察流**（而不是一次性读）
     *
     * ⚠ 这是**仓储的观察流**（⚠ 库一变就重新发射）⇒ ⇒ **落库完成后这一页自动刷新**
     * （⚠ 不用退出去重进页面）；⚠ **库为空 ⇒ 空列表 ⇒ 空态**（⚠ 不崩、也不假装有数据）。
     *
     * @param date 当前选中那一页的日期（= 要归属的那一天）。
     * @return 那一页的睡眠界面模型；**没有归到这一天的段觉 ⇒ `null`**（⇒ 界面显示「无数据」+ 空态占位）。
     */
    fun sleepFor(date: LocalDate): Flow<SleepDayUiModel?> {
        val repository = sleepRepository
        // ⚠ 没有仓储 ⇒ 恒为「无数据」（⚠ 不崩、也不假装有数据）
        if (repository == null) return flowOf(null)
        // ⚠⚠ **当前偏移只取一次** ⇒ 窗口两端与归属判定用**同一个**偏移
        //   （⚠ 混用两个偏移 ⇒ 边界那一夜会同时落到两天 ⇒ 界面会跳）
        val tzOffsetMinutes = currentTzOffsetMinutes()
        // ⚠ **窗口 = `[D-1 本地零点, D+1 本地零点)`**（⚠ 往前多取一天 ⇒ 才读得到昨夜那一觉）
        val windowStartMs = sleepLocalMidnightMsOf(date.minusDays(1), tzOffsetMinutes)
        val windowEndMs = sleepLocalMidnightMsOf(date.plusDays(1), tzOffsetMinutes)
        // ⚠⚠ **审查整改：D-151** —— **阶段优先级可由用户排**（数据仲裁页）
        //   ⇒ ⇒ 读设置里的那一份 ⇒ ⇒ 传进合并侧（⚠ 认不出的顺序由
        //   `core:wearable` 的 `sleepStagePriorityOf` 挡掉 ⇒ **不编造**）
        // ⚠ **设置流与夜流合并** ⇒ 改了优先级 ⇒ **不用重开页面**就生效。
        val nights = repository.observeNightsOverlapping(windowStartMs, windowEndMs)
        val stagePriorityFlow = settingsRepository?.settings
            ?.map { sleepStagePriorityOf(it.sleepStagePriority) }
            ?: flowOf(DEFAULT_SLEEP_STAGE_PRIORITY)
        return combine(nights, stagePriorityFlow) { records, order ->
            sleepDayUiModelOfWindow(records, date, tzOffsetMinutes, order)
        }
    }

    private companion object {
        /**
         * 订阅停止后的保留窗口：底部 Tab 来回切（进出组合）时不重新挂流、也不丢已收敛的步数。
         * 5 s 是 Compose 侧 `WhileSubscribed` 的常规留白，短于它视作「同一次停留」。
         */
        const val STOP_TIMEOUT_MS = 5_000L

        /**
         * 读库的**时间窗**（毫秒）= **7 天**。
         *
         * ⚠ 覆盖「今天」+ 昨夜 + 前几天：手表的分钟块是**环形缓冲**（只保留最近若干块）
         * ⇒ 表里还剩的历史一次拿全（所有者 2026-11-19 反馈「数据不全」⇒ 放宽窗口）。
         * ⚠ 曲线跨天时横轴会带日期 ⇒ 不会把前几天的数据误读成「昨天」。
         */
        const val HISTORY_WINDOW_MS = 7 * 24 * 60 * 60 * 1_000L

        /**
         * **画曲线的能力**（哪些指标可能有历史）。
         *
         * ⚠ 电量 / 设备信息**不入列**：它们是设备状态（PRD `F-WEAR-26`「按设备各自显示」）
         * ⇒ 不画曲线。
         */
        val TRACKED_CAPABILITIES: List<HealthCapability> = listOf(
            HealthCapability.HEART_RATE,
            HealthCapability.SPO2,
            HealthCapability.STEPS,
            // ⚠ 活动距离 / 活动卡路里（PRD F-WEAR-46/47）⇒ 与步数一样**要画曲线**
            HealthCapability.DISTANCE,
            HealthCapability.CALORIES,
            HealthCapability.TEMPERATURE,
            HealthCapability.STRESS,
        )
    }
}

/**
 * **当前（手机）时区偏移（分钟）** —— 仓库既有的取法（睡眠读路径的**注入口默认值**）。
 *
 * ## ⚠⚠ 为什么沿用这一份（**不自己造一个**）
 *
 * 【实证】睡眠链路**写侧**算「这一夜的偏移」时用的就是它
 * —— `core/wearable/.../driver/huawei/HuaweiHealthDriver.kt`：
 * `java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000`
 * ⇒ ⇒ **读侧与写侧同一个取法** ⇒ ⇒ 今晚落库时记下的偏移 = 今晚读侧算窗口时用的偏移
 * （⚠ 同一个口径 ⇒ 不会打架）。
 *
 * ## ⚠⚠ 为什么必须是「**分钟**」
 *
 * ⚠ 整条睡眠链路用的都是**分钟**（`SleepNightRecord.tzOffsetMinutes` /
 * `mergeSleepNights` / `SleepNights.zoneOffsetOf`）⇒ ⇒ 这里也必须是分钟
 * ⇒ ⇒ **绝不**自己写 `ZoneId.systemDefault()`（⚠ 那给出的是一个「区域」而不是「那一刻的偏移」，
 * 且单位对不上 ⇒ 窗口与归属会算错）。
 *
 * ⚠ **边界**：真正需要确定性的地方（窗口两端 / 归属判定）都走 [HealthViewModel] 的**注入口**
 * ⇒ ⇒ 单测可以换偏移 ⇒ 结果确定。
 */
internal fun currentLocalTzOffsetMinutes(): Int =
    java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000

/**
 * **按给定偏移**算「今天的本地日期」（审查修复：**STD-5-10**）。
 *
 * ⚠⚠ **不许用 [LocalDate.now]**（⚠ 它读**系统默认时区** ⇒ 与 ViewModel 的偏移可能不一致
 *   ⇒ ⇒ 界面与数据层**两套口径** ⇒ ⇒ 跨时区时归属日与显示时刻会错位）。
 *
 * @param tzOffsetMinutes 时区偏移（分钟；东八区 = `480`）。
 */
internal fun localDateOfOffset(tzOffsetMinutes: Int): LocalDate =
    java.time.Instant.ofEpochMilli(System.currentTimeMillis())
        .atOffset(java.time.ZoneOffset.ofTotalSeconds(tzOffsetMinutes * 60))
        .toLocalDate()
