package com.gohiking.feature.health

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gohiking.core.designsystem.component.wear.WearMetricEntry
import com.gohiking.core.designsystem.component.wear.WearMetricFoldRow
import com.gohiking.core.designsystem.component.wear.WearMetricGroup
import com.gohiking.core.designsystem.component.wear.WearMetricGroupTitle
import com.gohiking.core.designsystem.component.wear.WearMetricRow
import com.gohiking.core.designsystem.component.wear.WearStatusLine
import com.gohiking.core.designsystem.component.wear.groupedByMetricGroup
import com.gohiking.core.designsystem.component.wear.unitRes
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.toMetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.resources.R as CoreR
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import timber.log.Timber
import kotlin.math.max

/**
 * 健康页（页面 `P-25` / 需求 `F-WEAR-36`，底部主导航第 5 个 Tab）。
 *
 * ## 页面职责
 *
 * 1. **连接状态**：当前连接状态 + 不可用原因 —— 直接用 [WearStatusLine]（跨屏同一句同一图标，
 *    PRD §6.11.2 / §9.0.3），本页**不另写一套状态文案**，也绝对不出现「配对」这类旧说法；
 * 2. **按天分页的历史**：手表的分钟块一次能拉回 **6 天**（实测 183 块）⇒ 全画一张图会把今天
 *    压成最右边一条细线（用户反馈「没有今天的数据」）⇒ **日期置顶 + 左右滑动切换 + 每页只显示那天**
 *    （所有者 2026-11-19 指示）；
 * 3. **常态采集**（`F-WEAR-35`）：开关 + 最近采集时间 —— 后台采集依赖前台服务，
 *    目前尚未实现 ⇒ 开关是**禁用态**并附一句说明（见 [AmbientCollectSection]）。
 *
 * ## 折叠口径（所有者 2026-11-18 定，见 [WearMetricFoldRow]）
 *
 * - 有数据的项 ⇒ 直接显示（数值 + **测量时刻**；⚠⚠ **不再逐项写来源** ——
 *   来源由**页级图例**（颜色 → 来源名）标识，见 [DayPage]）；
 * - 没有数据的项 ⇒ 默认收起（一条「N 项无数据」），**可手动展开**逐项看**「无数据」**
 *   （不是「—」：一行「—」读起来像「数值是 —」，而这里要说的是「这项压根没有数」）。
 *
 * @param extraBottomPadding Tab 模式下底部 Tab 栏高度（内容不被 tabbar 遮住）。
 */
@Composable
fun HealthScreen(
    extraBottomPadding: Dp = 0.dp,
    modifier: Modifier = Modifier,
): Unit {
    val repository = rememberHealthRepository()
    // Hilt 不可用（Preview / 非 App 环境）⇒ 说明「暂不可用」，不崩、也不假装「一切正常但没数据」
    if (repository == null) {
        HealthUnavailable(modifier = modifier)
        return
    }
    // ⚠⚠ **睡眠仓储单独取**（⚠ 单独一个 `@EntryPoint` ⇒ 睡眠这条路挂掉**不影响**健康数据的取数）
    //   ⇒ 取不到 ⇒ 睡眠那一行显示「无数据」（⚠ 与接上之前**完全一样**）。
    val sleepRepository = rememberSleepRepository()
    // ⚠ 审查整改：D-151 —— 睡眠阶段优先级（⚠ 取不到 ⇒ 退回缺省顺序）
    val settingsRepository = rememberSettingsRepository()
    val viewModel: HealthViewModel = viewModel(
        factory = viewModelFactory {
            initializer { HealthViewModel(repository, sleepRepository, settingsRepository) }
        },
    )
    HealthContent(
        viewModel = viewModel,
        extraBottomPadding = extraBottomPadding,
        modifier = modifier,
    )
}

@Composable
private fun HealthContent(
    viewModel: HealthViewModel,
    extraBottomPadding: Dp,
    modifier: Modifier = Modifier,
): Unit {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // ⚠ **手动刷新中**（下拉指示器；PRD `F-WEAR-49` ③）
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()

    // ⚠⚠ **失败也要收起并给出提示**（PRD `F-WEAR-49` ③）⇒ 提示走一次性事件（Toast）
    //   ⚠ 用仓库既有的 **Toast** 口径（与设置页 / 历史页一致）⇒ 不新增交互语言。
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.refreshNotice.collect { notice ->
            val textRes = when (notice) {
                // ⚠ **复用既有的「息屏提示」键**（设备详情页同一口径）⇒ 不造第二份说法
                HealthRefreshNotice.NO_DEVICE_DATA -> CoreR.string.wear_wakeup_notice
                HealthRefreshNotice.FAILED -> CoreR.string.wear_health_refresh_failed
            }
            Toast.makeText(context, context.getString(textRes), Toast.LENGTH_SHORT).show()
        }
    }

    // ⚠ 单位**只能在这里取**（`stringResource` 需要 Compose 环境），
    // 组装逻辑本身是纯函数 ⇒ 见 buildDayEntries 的 KDoc。
    // ⚠⚠⚠ **这里不再取来源名**（所有者 2026-11-19 裁定）：
    //   健康页有**页级图例**（颜色 → 来源名）标识数据来源
    //   ⇒ 指标行后面**不再逐项写**「来源：xxx」⇒ 也就**不必**再取来源文案。
    //   ⚠⚠ 逐项来源**本来就不准确**：一个指标当天可能有**多个来源**的行
    //   （例：步数当天既有手表行、又有融合源 `FUSED|fused||median` 行）
    //   ⇒ **一行一个来源名描述不了那张图** ⇒ **图例才是准确的**。
    val display = MetricDisplay(
        heartRateUnit = MetricClass.HEART_RATE.unitRes()?.let { stringResource(it) },
        spo2Unit = MetricClass.SPO2.unitRes()?.let { stringResource(it) },
        batteryUnit = MetricClass.BATTERY.unitRes()?.let { stringResource(it) },
        stepsUnit = MetricClass.STEPS.unitRes()?.let { stringResource(it) },
        distanceUnit = MetricClass.DISTANCE.unitRes()?.let { stringResource(it) },
        caloriesUnit = MetricClass.CALORIES.unitRes()?.let { stringResource(it) },
    )

    val days = state.days
    // ⚠ 页数用**lambda** ⇒ 天数变化（又拉回新的一天）时页数跟着变
    // ⚠⚠ 审查修复：SPC-5-01：一天数据都没有时**也要有页**
    //   ⇒ 页数**至少 1**（那一页 = 「今天」的**空**分组 ⇒ 指标全集照常列出来）
    val pagerState = rememberPagerState { max(days.size, 1) }
    val pagerScope = rememberCoroutineScope()
    // ⚠⚠ 审查修复：SPC-5-01 「空的今天」分组（⚠ 一天数据都没有时用）
    //   ⇒ PRD §6.11.6 ① / D-109 ②：没有数据的项默认收起（折叠行……**不是不列**）
    // ⚠⚠ **「今天」按 ViewModel 给的偏移算**（审查修复：STD-5-10）
    //   ⇒ ⇒ 界面**不读系统默认时区** ⇒ ⇒ 与归属日 /「测于 HH:mm」**同一套口径**
    val emptyTodayGroup = remember(state.today) {
        HealthDayGroup(day = state.today, samples = emptyMap())
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // N-11：targetSdk 35 强制 edge-to-edge ⇒ 状态栏会压住标题
            .statusBarsPadding(),
    ) {
        HealthHeader(state = state, modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))

        // ⚠ **日期选择器置顶**（所有者 2026-11-19）：可点切换 + 左右滑动切换
        if (days.isNotEmpty()) {
            DateSelector(
                days = days,
                currentPage = pagerState.currentPage,
                onSelect = { page -> pagerScope.launch { pagerState.scrollToPage(page) } },
                // ⚠⚠ **时区口径只有这一份**（审查修复：STD-5-10）
                tzOffsetMinutes = state.tzOffsetMinutes,
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }

        // ⚠⚠ 审查修复：SPC-5-01 「一天数据都没有」不再另开一支
        //   ⇒ 改为「**照样有页**」（那一页 = 「今天」的**空**分组）
        //   ⇒ ⇒ **指标全集照常列出来**（无数据的项 ⇒ 折叠行，展开逐项写「无数据」）
        //   ⇒ ⚠ 铁律：**不列**才是违例（PRD §6.11.6 ① / D-109 ②「不是不列」）。
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.weight(1f),
        ) { page ->
            DayPage(
                group = days.getOrNull(page) ?: emptyTodayGroup,
                display = display,
                tzOffsetMinutes = state.tzOffsetMinutes,
                // ⚠⚠ **「当前选中日期」就是这一页的日期** ⇒ 睡眠按它取那一夜
                //   （⚠ 不猜、不另存一份「选中日期」状态 ⇒ 页面与数据天然对齐）。
                sleepFor = viewModel::sleepFor,
                contentPadding = PaddingValues(bottom = 12.dp),
                refreshing = refreshing,
                onRefresh = { viewModel.refresh() },
            )
        }
    }
}

/**
 * **下拉手动刷新**的外壳（PRD `F-WEAR-49` ①）。
 *
 * ## ⚠ 为什么套在「内容」外面、而不是整页
 *
 * 下拉手势靠**嵌套滚动**实现 ⇒ 必须有一个**可滚动的子节点**当起点
 * ⇒ 把刷新节点放在**离列表最近**的位置 ⇒ 链条最短（列表 → 刷新节点 → 分页器）
 * ⇒ 分页器不会抢走下拉的位移。
 *
 * ## ⚠ 用 Material 3 自带的（PRD `F-WEAR-09`「不新增视觉语言」）
 *
 * ⚠ 指示器 / 手势 / 阈值 **全是系统那一套**（[PullToRefreshBox]）⇒ 不自造。
 * ⚠ 只额外补一条**读屏标签**（默认指示器没有 `contentDescription`
 *   ⇒ 读屏用户听不到「正在刷新」）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HealthPullToRefresh(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
): Unit {
    val pullState = rememberPullToRefreshState()
    val refreshingLabel = stringResource(CoreR.string.wear_health_refreshing)
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = refreshing,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .semantics {
                        // ⚠ **只在真的在刷新时才报「正在刷新」**
                        //   （空闲时指示器缩在屏幕外 ⇒ 别让读屏念一个**假状态**）
                        if (refreshing) contentDescription = refreshingLabel else hideFromAccessibility()
                    },
            )
        },
        content = content,
    )
}

/** 标题 + 连接状态卡（**不随分页滚动**）。 */
@Composable
private fun HealthHeader(
    state: HealthUiState,
    modifier: Modifier = Modifier,
): Unit {
    Column(modifier = modifier) {
        Text(
            text = stringResource(CoreR.string.health_title),
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = stringResource(CoreR.string.health_metrics_title),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        // 连接状态**装在卡片里**：它是本页的**设备侧状态**（跨屏同一句同一图标）。
        // ⚠ 它**不再**是「本页所有数值的可信度前提」—— 已落库的读数与连没连无关
        //   （PRD `F-WEAR-44` ⑥）⇒ 设备没连上时**照样显示已存储的值**。
        Surface(
            tonalElevation = 2.dp,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            WearStatusLine(
                state = state.connection.state,
                reason = state.connection.reason,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
    }
}

/**
 * **日期选择器**（一行日期标签；点一下切到那天，曲线区也可左右滑）。
 *
 * ⚠ **「今天 / 昨天 / 更早」**用文字（用户一眼能认），其余用 `M月d日`。
 */
@Composable
private fun DateSelector(
    days: List<HealthDayGroup>,
    currentPage: Int,
    onSelect: (Int) -> Unit,
    /**
     * ⚠⚠ **时区偏移（分钟）**（审查修复：**STD-5-10**）⇒ 「今天 / 昨天」按它算。
     */
    tzOffsetMinutes: Int,
    modifier: Modifier = Modifier,
): Unit {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 18.dp),
    ) {
        // ⚠ 审查修复：**必须给稳定 key**。`days` 是**头部插入**（今天在最前）⇒ 每跨一天
        //   所有 item 的下标都平移一位 ⇒ 用 index 当 key 时 LazyRow 会把每一格都当成新 item
        //   ⇒ 选中态 / 动画 / 焦点全部错位。
        items(days, key = { it.day.toString() }) { entry ->
            val day = entry.day
            val index = days.indexOf(entry)
            val selected = index == currentPage
            val label = dayLabelOf(day, tzOffsetMinutes)
            val spoken = dayLabelSpokenOf(day)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                modifier = Modifier
                    .semantics(mergeDescendants = false) { contentDescription = spoken }
                    .clickable(role = Role.Button) { onSelect(index) },
            ) {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
    }
}

/** 日期的**短标签**（今天 / 昨天 / M月d日）。 */
@Composable
private fun dayLabelOf(day: LocalDate, tzOffsetMinutes: Int): String {
    // ⚠⚠ **「今天」按 ViewModel 给的偏移算**（审查修复：STD-5-10）
    //   ⇒ ⇒ 界面**不读系统默认时区** ⇒ ⇒ 与归属日**同一套口径**
    val today = localDateOfOffset(tzOffsetMinutes)
    return when (ChronoUnit.DAYS.between(day, today)) {
        0L -> stringResource(CoreR.string.health_day_today)
        1L -> stringResource(CoreR.string.health_day_yesterday)
        else -> stringResource(CoreR.string.health_day_date, day.monthValue, day.dayOfMonth)
    }
}

/** 日期的**读屏文案**（完整日期，不用「今天/昨天」这种相对说法）。 */
@Composable
private fun dayLabelSpokenOf(day: LocalDate): String =
    stringResource(CoreR.string.health_day_date, day.monthValue, day.dayOfMonth)

/**
 * **某一天**的页面内容（该天的指标 + 该天的曲线 + 无数据折叠）。
 *
 * ## ⚠⚠ **设备没连上，这一页照样给值**（PRD `F-WEAR-44` ⑥；所有者裁定 2026-11-19）
 *
 * 「设备没有连接也应该显示已存储的数据，不用等连接完成」⇒
 * **今天这一页不再有「非 `READY` 就不给值」的闸门**（曾经有：非 `READY` ⇒ 整页「无数据」
 * ⇒ **库里 554 行、页面全空**，真机实测）。
 *
 * - 库里存着的行**是已经测出来的读数** ⇒ 断链**不会**让它们失效；
 * - 「不假装是此刻的」由**测量时刻标注**兜住（见 [measuredAtText]）⇒ 用户看到的是
 *   「心率 73（测于 13:34）」；
 * - ⚠ **连接状态照样显示**（页头的 [WearStatusLine]）—— 「设备连没连」与「数据新不新鲜」
 *   是**两件事**，不能因为没连就把数据清空。
 */
@Composable
private fun DayPage(
    group: HealthDayGroup,
    display: MetricDisplay,
    /**
     * ⚠⚠ **时区偏移（分钟）**（审查修复：**STD-5-10**）。
     *
     * ⚠ 界面**不读系统默认时区** ⇒ ⇒ 与 ViewModel / 归属日**同一套口径**。
     */
    tzOffsetMinutes: Int,
    sleepFor: (LocalDate) -> Flow<SleepDayUiModel?>,
    contentPadding: PaddingValues,
    refreshing: Boolean,
    onRefresh: () -> Unit,
): Unit {
    // ⚠ 每项的**测量时刻**用「该天的最后一条」⇒ 历史页显示的是那天测的时刻，不是今天的
    //   ⚠ `measuredAtText` 是 @Composable ⇒ **不能**写在 `let` 里（lambda 不是组合上下文）
    val heartRateAtMs = group.lastSampleOf(HealthCapability.HEART_RATE)?.measuredAtMs
    val spo2AtMs = group.lastSampleOf(HealthCapability.SPO2)?.measuredAtMs
    val stepsAtMs = group.lastSampleOf(HealthCapability.STEPS)?.measuredAtMs
    // ⚠ 活动距离 / 活动卡路里**同样要标测量时刻**（PRD `F-WEAR-44` ⑤）⇒ 与心率 / 血氧 / 步数同款
    val distanceAtMs = group.lastSampleOf(HealthCapability.DISTANCE)?.measuredAtMs
    val caloriesAtMs = group.lastSampleOf(HealthCapability.CALORIES)?.measuredAtMs
    // ⚠⚠ **逐项来源**已经**从指标行上去掉**（所有者 2026-11-19 裁定）：
    //   健康页有**页级图例**（颜色 → 来源名）标识数据来源 ⇒ 指标行不再写「来源：xxx」。
    //   ⚠⚠ 逐项来源**本来就不准确**（一个指标当天可能有**多个来源**的行
    //   ⇒ **一行一个来源名描述不了那张图** ⇒ 图例才是准确的）。
    //   ⇒ 这里**不再**按指标去解析来源（⚠ 审查修复：SPC-5-04 已删掉那份旁路口径）。
    //   ⚠⚠⚠ **「测于 HH:mm」必须保留** —— 那是**测量时刻**（不是来源）
    //   ⇒ 用户才知道「心率 73」是**什么时候**测的（按需查询型设备取到的可能是历史读数）。
    val dayDisplay = display.copy(
        heartRateDetail = if (heartRateAtMs != null) measuredAtText(heartRateAtMs, tzOffsetMinutes) else null,
        spo2Detail = if (spo2AtMs != null) measuredAtText(spo2AtMs, tzOffsetMinutes) else null,
        stepsDetail = if (stepsAtMs != null) measuredAtText(stepsAtMs, tzOffsetMinutes) else null,
        // ⚠ 活动距离 / 活动卡路里**同款**（此前这两项漏了 ⇒ 行上没有「测于 HH:mm」）
        distanceDetail = if (distanceAtMs != null) measuredAtText(distanceAtMs, tzOffsetMinutes) else null,
        caloriesDetail = if (caloriesAtMs != null) measuredAtText(caloriesAtMs, tzOffsetMinutes) else null,
    )
    // ⚠⚠⚠ **睡眠：按「当前这一页的日期」取那一夜**（⚠ 归属日 = 页面那一天的日期）
    //   ⇒ ⚠ 流要 **remember**（⚠ 每次重组都新建流 ⇒ 收集会被反复重启 ⇒ 白查数据库）。
    val sleepFlow = remember(group.day) { sleepFor(group.day) }
    val sleepModel by sleepFlow.collectAsStateWithLifecycle(initialValue = null)
    // ⚠⚠ **指标行的值 = 时长文案**（「8 小时 49 分钟」）
    //   ⇒ ⚠ **复用组件里那一份**（[sleepDurationTextOf] ⇒ 全仓一个口径，不另写一套）
    //   ⇒ ⚠ 量词取资源（⚠ 不硬编码中文 ⇒ 切语言自动跟着变）
    val sleepHoursLabel = stringResource(CoreR.string.health_sleep_unit_hours)
    val sleepMinutesLabel = stringResource(CoreR.string.health_sleep_unit_minutes)
    val sleepDurationText = sleepModel?.totalSleepDurationMs?.let {
        sleepDurationTextOf(it, sleepHoursLabel, sleepMinutesLabel)
    }
    // ⚠⚠ **审查修复：SPC-5-02** —— 睡眠也是**快照类数据** ⇒ 必须标**测量时刻**
    //   （PRD §6.11.7 ④「保留『测于 HH:mm』」）⇒ 睡眠那一行的副信息 = **醒来时刻**。
    // ⚠⚠ **拿不到确切时刻 ⇒ 给 null**（界面按「无数据」处理）⇒ **绝不编造一个时刻**
    //   （红线：数据不编造）。
    val sleepDetail = sleepModel?.wakeUpAtMs?.let { measuredAtText(it, tzOffsetMinutes) }
    val entries = remember(group, dayDisplay, sleepDurationText, sleepDetail) {
        buildDayEntries(
            group = group,
            display = dayDisplay,
            sleepDurationText = sleepDurationText,
            sleepDetail = sleepDetail,
        )
    }
    // ⚠ **该天的曲线**（按指标预先算好）。
    //   ⚠ 必须在**组合体里**算：`LazyColumn` 的 item 构造 lambda 不是组合上下文 ⇒ 不能在里面 `remember`。
    //   ⚠ 缺测处断线（value = null ⇒ Vico 不连线）；有值的点少于 [HealthChartDefaults.MIN_CHART_POINTS] ⇒ 不画线。
    //   ⚠⚠ **画不画曲线由纯逻辑判据决定**（PRD `F-WEAR-44` ⑪ ⇒ [chartDrawDecisionOf]）：
    //     「一条线至少要有 2 个点才画得出来」⇒ 首屏「库里还没读到」（回退到稀疏分钟样本
    //     ⇒ 每段只有 1 个点）⇒ **不画** ⇒ 也不留空白的大图框。
    val chartBundles = remember(group) {
        group.samples.mapNotNull { (capability, samples) ->
            capability.toMetricClass()?.let { metric ->
                // ⚠ **步长 = 该指标的生效颗粒度**（从落库行自带的窗口长度推导 ⇒ **与落库同一份口径**）
                //   ⚠ **不能写死 1 分钟**：库里落的是 30 分钟窗口的聚合行 ⇒ 1 分钟网格上每个窗口行
                //     都被 29 个 null 隔开 ⇒ 连不成线 ⇒ 用户看着就是「没图」（见 [chartStepMsOf]）。
                val stepMs = chartStepMsOf(samples) ?: HealthChartDefaults.FALLBACK_CHART_STEP_MS
                // ⚠⚠ **按指标分口径**（PRD `F-WEAR-44` ⑨⑩）：
                //   - **可累加类**（步数 / 活动距离 / 活动卡路里）⇒ **当天累计**（最后一点 = 当天合计）；
                //   - **率值类**（心率 / 血氧）⇒ **窗口均值曲线**（不累计）。
                //   ⇒ 两种粒度的行**不许混在一张图里**（混了：每格取到的最后一个是分钟级原始值
                //     ⇒ 与库里的窗口值对不上）。
                metric to buildChartBundle(samples = samples, metric = metric, stepMs = stepMs)
            }
        }.toMap()
    }
    // ⚠⚠ **横轴域**（PRD `F-WEAR-44` ⑫①）：当天 00:00 → 当前时刻（历史天 ⇒ 那天 23:59:59.999）
    //   ⚠ **nowMs 取一次并复用**（每次重组都取 ⇒ 图会每帧抖 ⇒ 见 [chartDomainOf] 的 KDoc）
    //   ⚠ 随 `group` 变化重算 ⇒ 数据一刷新，域的右端就跟着走到「此刻」。
    // ⚠⚠ 审查修复：`nowMs` **只随 `group` 变化** ⇒ 库里有数据但设备断开（不再有新样本）
    //   时，当天横轴的右端会**永远停在最后一次落库时刻** —— 用户看着像「图坏了」。
    //   ⇒ 用 `produceState` 每分钟推进一次（只在「今天」需要；历史天的域固定到 23:59:59）。
    val nowMs by produceState(
        initialValue = System.currentTimeMillis(),
        key1 = group,
    ) {
        value = System.currentTimeMillis()
        while (true) {
            // ⚠ 每分钟推一次就够（横轴刻度最细是分钟）；不必每秒重组整页
            kotlinx.coroutines.delay(60_000L)
            value = System.currentTimeMillis()
        }
    }
    val domain = remember(group) { chartDomainOf(group.day, nowMs) }
    // ⚠⚠ **按来源分线**（PRD `F-WEAR-44` ⑫①）：**同一来源的所有段 = 一条线 = 一个颜色**
    //   ⇒ 颜色由**页级分配表**决定（设备级 key 的稳定哈希 + 确定性避撞 ⇒ 见 [chartColorAssignmentsOf]）
    //   ⇒ **跨指标同色**、**同一页内不撞色**。
    val chartLinesByMetric = remember(group, domain) {
        group.samples.mapNotNull { (capability, samples) ->
            capability.toMetricClass()?.let { metric ->
                // ⚠ **步长 = 该指标的生效颗粒度**（与落库同一份口径 ⇒ 见 [chartStepMsOf]）
                val stepMs = chartStepMsOf(samples) ?: HealthChartDefaults.FALLBACK_CHART_STEP_MS
                metric to buildChartSourceLines(
                    samples = samples,
                    metric = metric,
                    stepMs = stepMs,
                    domainStartMs = domain.startMs,
                    domainEndMs = domain.endMs,
                )
            }
        }.toMap()
    }
    // ⚠⚠⚠ **模型 x 域**（= 喂给 Vico 的 minX / maxX + 点数 + 一格多宽）
    //   ⇒ 用来判「**整段域一屏看不看得全**」（2026-11-19 真机症状的根因在视口，不在数据）
    //   ⚠ 纯逻辑（[chartModelDomainOf]）⇒ 与 Vico 的口径**同一份**（单测钉死）
    val chartModelDomains = remember(chartLinesByMetric) {
        chartLinesByMetric.mapValues { (_, lines) -> chartModelDomainOf(lines) }
    }
    // ⚠⚠ **一屏多宽**（dp）—— 只用来**估算**「一屏能看几格」
    //   ⚠ 屏幕宽 - 图表的左右留白（[HealthCanvasDefaults.CHART_HORIZONTAL_PADDING_DP]）⇒ **近似值**
    //   ⇒ 诊断日志里会标「屏宽dp=…」⇒ 真机上能自己核对
    //   ⚠ `LocalConfiguration.current` 是 @Composable 读 ⇒ **不能**放进 `remember { }` 里
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val viewportWidthDp = remember(screenWidthDp) {
        chartViewportWidthDpOf(screenWidthDp)
    }
    // ⚠⚠ **诊断日志**（真机可自证「为什么没线」）
    //   ⚠ 界面只显示「有没有线」，**不显示**「为什么没有」⇒ 真机上只能靠猜
    //   ⇒ ⇒ 每次算完曲线打一行：窗口行几个 / 喂图几个 / 点几个 / 碎成几段 / 步长多少
    //   ⚠⚠⚠ **再追加「模型域 + 一屏看几格」**（2026-11-19 真机症状：「一屏看不全」）
    //     ⇒ 既有字段**一个字都不改** ⇒ 只在行尾**追加**
    //   ⚠ **别打太频繁**：曲线在 [remember] 里按 `group` **内容**缓存 ⇒ 内容不变就不重算、不重打。
    //   ⚠ 审查修复：STD-5-02 / STD-5-12 日志走 Timber（⚠ tag 由 GhTimberTree 归一成「外层类名」）
    LaunchedEffect(chartBundles, chartModelDomains) {
        chartBundles.values.forEach { bundle ->
            // ⚠ **带上日期**：健康页能左右滑动切天 ⇒ 不带日期就分不清是哪一天算的
            val modelSuffix = chartModelDomains[bundle.metric]?.let { modelDomain ->
                " " + chartViewportDiagnosticOf(
                    modelDomain,
                    chartViewportOf(modelDomain, viewportWidthDp.toFloat()),
                )
            }.orEmpty()
            Timber.d("日=${group.day} ${bundle.diagnosticLine()}$modelSuffix")
        }
    }
    // ⚠⚠ **全页一个图例**（PRD `F-WEAR-44` ⑫③）：该页所有指标出现过的来源
    //   ⇒ ⚠⚠ **按「设备级」去重**（所有者 2026-11-19 真机截图：同名条目挤成一团）
    //     ⇒ 手表的心率 / 血氧 / 步数 / 距离是 4 个 channel ⇒ **归并成一条**
    //   ⇒ 颜色与各图**完全一致**（同一套下标算法 ⇒ 同一台设备跨指标同色）。
    // ⚠⚠ 审查修复：SPC-5-08 图例条目 = **当天该页读到的所有行**里出现过的不同 sourceId
    //   ⇒ ⚠ 此前取「**画得出线的**」来源 ⇒ **只有单点、没有连线的来源不出现**
    //   ⇒ ⚠ 窄于 F-WEAR-44 ⑫③ ⇒ 现在改成**从所有行**推导（见 [chartLegendLinesOfRows]）。
    val legendLines = remember(group) {
        chartLegendLinesOfRows(group.samples.values.flatten())
    }
    // ⚠⚠⚠ **页级颜色分配**（所有者 2026-11-19 真机反馈：「手表」与「汇总」**同色** ⇒ 分不出来）
    //   ⚠⚠ **必须在「该页出现的来源集合」上统一算**（⚠ **不是各指标各算各的**
    //     ⇒ 各算各的话还是可能撞 ⇒ 撞的还是那两个）
    //   ⇒ ⇒ **算一次、往下传** ⇒ **图例与所有图表共用同一份** ⇒ 两个来源**不再同色**。
    //   ⚠ 颜色下标 = 设备级 key 的稳定哈希（见 [chartSourceHashOf]）
    //   ⇒ **同一台设备跨指标同色**（用户不用读图例就知道「同一个来源」）。
    val palette = wearChartPalette()
    val colorAssignments = remember(legendLines, palette.size) {
        chartColorAssignmentsOf(
            colorKeys = legendLines.map { chartSourceColorKeyOf(it.sourceId) },
            paletteSize = palette.size,
        )
    }
    // ⚠⚠⚠ **睡眠区块的阶段色**（⚠ **与全页图表同一份调色板** ⇒ 同一套视觉语言）
    //   ⇒ 睡眠图的四个颜色 = `wearChartPalette()` 的四个槽位（primary / secondary / tertiary / error）
    //   ⇒ ⇒ **不新增任何颜色**（PRD `F-WEAR-09`）。
    val sleepColors = remember(palette) { sleepStageColorsOf(palette) }
    // ⚠⚠⚠ **睡眠数据已接**（⚠ 读路径：`SleepRepository.observeNightsOverlapping(窗口起, 窗口止)`
    //   ⇒ ⇒ **按时间窗口取**（⚠ 窗口 = `[D-1 本地零点, D+1 本地零点)`
    //   ⇒ ⇒ 往前多取一天 ⇒ 才读得到「**昨夜开始的那一觉**」（23:10(D-1) → 07:05(D)））
    //   ⇒ ⇒ **区间融合**（⚠ 多来源重叠 ⇒ 按 深睡 > 浅睡 > REM > 清醒 择优；不冲突 ⇒ 各按各的
    //   ⇒ ⇒ ⚠ **绝不**在界面层再裁一次 ⇒ 界面显示的时长 = **融合后的并集**）
    //   ⇒ ⇒ **按「醒来时刻落在哪天」归属**（⚠ **不是**「入睡那天」）
    //   ⇒ ⇒ 夜间觉与白天补觉（13:00 → 14:00）**都归 D**
    //   ⇒ ⇒ 跨到 D+1 的那一夜归 D+1 ⇒ **D 这一页上它不出现** ⇒ 见 `HealthViewModel.sleepFor`）
    //   ⇒ ⚠⚠ **写路径还没接**（⚠ 睡眠落库那条线是下一条 lane）⇒ ⇒ **现在仍会显示「无数据」**
    //   ⇒ ⇒ 这是**正常态**，不是 bug（⚠ 阶段同样多半没有 ⇒ 走「无阶段降级形态」）。
    //   ⇒ ⚠ 模型阶段字段**可空** ⇒ 「有没有阶段」由**数据**决定（⚠ 不两套组件）。
    // ⚠⚠⚠ **睡眠永远不进折叠行**（口径纠正 2026-11-20）
    //   ⇒ 它在健康页上**与其它指标同构**：**一行指标 + 下面挂一张图**
    //   ⇒ ⇒ 空态也要**占位**（⚠ 否则「这一块将来长什么样」根本看不到 ⇒ 没法验收）
    //   ⇒ ⇒ 其余没有数据的项**照旧**收进「N 项无数据」折叠行（⚠ 行为一个字都不改）。
    val (shown, withoutData) = entries.partition {
        it.hasData || it.metric == MetricClass.SLEEP
    }
    // ⚠ 折叠状态**按天各存一份**（切天不会串）
    var showNoData by rememberSaveable(group.day) { mutableStateOf(false) }
    val noDataText = stringResource(CoreR.string.wear_metric_no_data)

    // ⚠⚠ **下拉手动刷新**（PRD `F-WEAR-49` ①）
    //   ⚠ 套在**这一页的列表**外面（不是套整页）⇒ 嵌套滚动链条最短
    //     （列表 → 刷新节点 → 分页器）⇒ 分页器不会抢走下拉的位移。
    //   ⚠ 刷新期间**列表照常能滑**（指示器只是叠在上面）⇒ 不会把人锁死。
    HealthPullToRefresh(
        refreshing = refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(contentPadding = contentPadding) {
            // ⚠⚠ **全页一个图例**（PRD `F-WEAR-44` ⑫③）⇒ 放在列表最上方
            //   ⇒ 图例里的颜色**在所有指标图里通用**（颜色 = 来源 ⇒ 跨指标同色）。
            if (legendLines.isNotEmpty()) {
                item(key = "legend") {
                    HealthChartLegend(
                        lines = legendLines,
                        // ⚠⚠ **与图表共用同一份颜色分配表** ⇒ 色块颜色 = 线上颜色
                        colorAssignments = colorAssignments,
                        palette = palette,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
                    )
                }
            }
            shown.groupedByMetricGroup().forEach { (metricGroup, groupEntries) ->
                // ⚠⚠⚠ **睡眠组不渲染组标题**（所有者裁定 2026-11-20）
                //   ⇒ 其它分组的「组标题」与「行标签」**都不同名**：
                //     生理 → 心率 / 血氧；设备 → 电量 / 设备信息；
                //     环境 → 温度 / 压力；派生 → 步数 / 距离
                //   ⇒ ⇒ **只有 `SLEEP` 组是「组标题 = 睡眠」+「行标签 = 睡眠」**
                //     （core 的 `wear_metric_group_sleep` 与 `wear_metric_sleep` 是同一句）
                //   ⇒ ⇒ 而这个组**下面只有一项** ⇒ ⇒ 顶上顶着两行同名文字，纯属噪音
                //   ⇒ ⇒ **跳过标题** ⇒ 睡眠行就和其它指标行**完全同构**
                //     （一行 13sp 标签 + 值 + 下面挂图）
                //   ⚠⚠ **只跳这一个组** ⇒ 其它四个组的标题
                //     （**顺序 / 字号 / 间距 / 内边距**）**一个字都不许动**
                //   ⚠ **公共组件一个字都没改**（`WearMetricGroup` / `WearMetricGroupTitle`
                //     在 `core/designsystem` ⇒ 本页判定、别处照旧）
                if (metricGroup != WearMetricGroup.SLEEP) {
                    item(key = "group-${metricGroup.name}") {
                        WearMetricGroupTitle(
                            group = metricGroup,
                            modifier = Modifier.padding(horizontal = 18.dp),
                        )
                    }
                }
                groupEntries.forEach { entry ->
                    item(key = "metric-${entry.metric.name}") {
                        WearMetricRow(
                            entry = entry,
                            // ⚠⚠ 睡眠**没有值时也要说清楚**（「无数据」而不是「—」）
                            //   ⇒ ⚠ 理由与折叠行一致：一行「—」读起来像「数值是 —」
                            //   ⇒ 而这里要说的是「这项压根没有数」。
                            emptyText = if (entry.metric == MetricClass.SLEEP) noDataText else null,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                        )
                    }
                    // ⚠⚠⚠ **睡眠的图**（口径纠正 2026-11-20）
                    //   ⇒ **一行指标 + 下面挂一张图** ⇒ **与其它指标同构**
                    //   ⇒ ⚠ **自绘阶梯块**（⚠ 不用 Vico：这是**阶梯块**，不是折线）
                    //   ⇒ ⚠ 空态也**占位**（⚠ 否则看不到「这一块将来长什么样」）
                    if (entry.metric == MetricClass.SLEEP) {
                        item(key = "chart-${entry.metric.name}") {
                            SleepMetricChart(
                                model = sleepModel,
                                colors = sleepColors,
                                // ⚠ 左右留白用**同一个常量** ⇒ 与其它图左右对齐
                                modifier = Modifier.padding(
                                    start = (HealthCanvasDefaults.CHART_HORIZONTAL_PADDING_DP / 2).dp,
                                    end = (HealthCanvasDefaults.CHART_HORIZONTAL_PADDING_DP / 2).dp,
                                    bottom = 8.dp,
                                ),
                            )
                        }
                    } else {
                        // ⚠ **该天的曲线**：只画这一天的点（所有者：图表只显示所选日期的数据）
                        //   ⚠⚠ **画不画由纯逻辑判据决定**（PRD `F-WEAR-44` ⑪ 规则 A / B ⇒ [chartDrawDecisionOf]）：
                        //     ① 有值的点少于 [HealthChartDefaults.MIN_CHART_POINTS] ⇒ 不画；
                        //     ② ⚠ **一段都没有达到 2 个点** ⇒ Vico 画不出线 ⇒ **不画**
                        //        （首屏「库里还没读到」时就是这个形态 ⇒ 回退的分钟样本碎成一片单点段）；
                        //     ③ 不画 ⇒ **整个图表 item 都不进列表** ⇒ 界面上不留空白的大图框（规则 C）。
                        val bundle = chartBundles[entry.metric]
                        // ⚠⚠ **按来源分线**（颜色 = 来源 ⇒ 跨指标同色；PRD `F-WEAR-44` ⑫）
                        val lines = chartLinesByMetric[entry.metric]
                        if (bundle != null &&
                            chartDrawDecisionOf(bundle) == ChartDrawDecision.DRAW &&
                            // ⚠ 一个来源都画不出来（全是单点段）⇒ 不画（规则 A）
                            lines != null && lines.isNotEmpty()
                        ) {
                            item(key = "chart-${entry.metric.name}") {
                                WearMetricChartCanvas(
                                    lines = lines,
                                    domainStartMs = domain.startMs,
                                    domainEndMs = domain.endMs,
                                    // ⚠⚠ **与页级图例共用同一份颜色分配表** ⇒ 线上的颜色 = 图例里的色块
                                    //   ⇒ ⚠ 两个来源**不会**撞色（真机反馈：「手表」与「汇总」同色）
                                    colorAssignments = colorAssignments,
                                    palette = palette,
                                    // ⚠ 左右留白用**同一个常量** ⇒ 诊断日志里的「屏宽dp」估得准
                                    modifier = Modifier.padding(
                                        start = (HealthCanvasDefaults.CHART_HORIZONTAL_PADDING_DP / 2).dp,
                                        end = (HealthCanvasDefaults.CHART_HORIZONTAL_PADDING_DP / 2).dp,
                                        bottom = 8.dp,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            if (withoutData.isNotEmpty()) {
                item(key = "fold") {
                    Column(modifier = Modifier.padding(horizontal = 18.dp)) {
                        WearMetricFoldRow(
                            count = withoutData.size,
                            expanded = showNoData,
                            onToggle = { showNoData = !showNoData },
                        )
                        if (showNoData) {
                            withoutData.forEach { entry ->
                                WearMetricRow(
                                    entry = entry,
                                    emptyText = noDataText,
                                    modifier = Modifier.padding(vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 「测于 HH:mm」—— **测量时刻**的副信息。
 *
 * ⚠ 为什么必须有它：**按需查询型**设备（华为手表）取到的是**历史读数**
 * （健康数据不走实时流 ⇒ 只能「查计数 → 按块拉分钟数据」）
 * ⇒ 界面上的「心率 73」**可能是十分钟前测的** ⇒ 不标时刻就是在骗用户。
 *
 * ⚠ 用**手机本地时区**显示（表侧时钟在关联收尾里被我们对过 ⇒ 两边时间轴可对齐）。
 */
@Composable
private fun measuredAtText(atMs: Long, tzOffsetMinutes: Int): String {
    // ⚠⚠ **按 ViewModel 给的偏移**显示（审查修复：STD-5-10）
    //   ⇒ ⇒ 不读系统默认时区 ⇒ ⇒ 与归属日**同一套口径**（⚠ D-138 的要求）
    val timeText = TIME_FORMAT.format(
        Instant.ofEpochMilli(atMs).atOffset(ZoneOffset.ofTotalSeconds(tzOffsetMinutes * 60)),
    )
    return stringResource(CoreR.string.health_measured_at, timeText)
}

/**
 * 「当前数据」一项都没有时的降级卡。
 *
 * ⚠ **不画假数据、不画「—」占位**：一项都没有是一个**正常的初始状态**
 * （样本流是 `SharedFlow(replay = 0)`，刚进页面时本来就可能一条都没有）
 * ⇒ 用一句说明把「为什么空」讲清楚，而不是让人以为 App 坏了。
 */
@Composable
private fun EmptyCurrentCard(modifier: Modifier = Modifier): Unit {
    Surface(
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = stringResource(CoreR.string.health_empty_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(CoreR.string.health_empty_hint),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 常态采集卡片**不在本页** —— 它是**设置项**（PRD `F-WEAR-35`）⇒ 放在
 * 「设置 → 健康设备 → 设备详情」（所有者 2026-11-19 指示：「健康」页只管**看数据**）。
 */

/** Hilt 不可用（Preview / 非 App 环境）时的降级页：说明「暂不可用」，不画假指标。 */
@Composable
private fun HealthUnavailable(modifier: Modifier = Modifier): Unit {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        Text(
            text = stringResource(CoreR.string.health_title),
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(CoreR.string.health_unavailable),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 「最近采集时间」的格式：时:分（数字中立格式，M4 i18n 校对）。 */
private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
