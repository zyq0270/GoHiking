package com.gohiking.feature.health

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
import com.gohiking.core.designsystem.component.wear.WearMetricGroupTitle
import com.gohiking.core.designsystem.component.wear.WearMetricRow
import com.gohiking.core.designsystem.component.wear.WearStatusLine
import com.gohiking.core.designsystem.component.wear.groupedByMetricGroup
import com.gohiking.core.designsystem.component.wear.unitRes
import com.gohiking.core.designsystem.component.wear.wearSourceLabel
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.toMetricClass
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.resources.R as CoreR
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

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
 * - 有数据的项 ⇒ 直接显示（数值 + 来源 + 测量时刻）；
 * - 没有数据的项 ⇒ 默认收起（一条「N 项无数据」），**可手动展开**逐项看**「无数据」**
 *   （不是「—」：一行「—」读起来像「数值是 —」，而这里要说的是「这项压根没有数」）。
 *
 * @param extraBottomPadding Tab 模式下底部 Tab 栏高度（内容不被 tabbar 遮住）。
 */
@Composable
fun HealthScreen(
    extraBottomPadding: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val repository = rememberHealthRepository()
    // Hilt 不可用（Preview / 非 App 环境）⇒ 说明「暂不可用」，不崩、也不假装「一切正常但没数据」
    if (repository == null) {
        HealthUnavailable(modifier = modifier)
        return
    }
    val viewModel: HealthViewModel = viewModel(
        factory = viewModelFactory {
            initializer { HealthViewModel(repository) }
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
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // ⚠ 单位与来源名**只能在这里取**（`stringResource` 需要 Compose 环境），
    // 组装逻辑本身是纯函数 ⇒ 见 buildDayEntries 的 KDoc。
    val heartRateSource = state.snapshot.heartRateSource
    val spo2Source = state.snapshot.spo2Source
    val batterySource = state.snapshot.batterySource
    val stepsSample = state.latestSamples[HealthCapability.STEPS]
    val display = MetricDisplay(
        heartRateUnit = MetricClass.HEART_RATE.unitRes()?.let { stringResource(it) },
        spo2Unit = MetricClass.SPO2.unitRes()?.let { stringResource(it) },
        batteryUnit = MetricClass.BATTERY.unitRes()?.let { stringResource(it) },
        stepsUnit = MetricClass.STEPS.unitRes()?.let { stringResource(it) },
        heartRateSource = wearSourceLabel(heartRateSource?.sourceId, heartRateSource?.sourceName),
        spo2Source = wearSourceLabel(spo2Source?.sourceId, spo2Source?.sourceName),
        batterySource = wearSourceLabel(batterySource?.sourceId, batterySource?.sourceName),
        stepsSource = stepsSample?.let { wearSourceLabel(it.sourceId, it.sourceName) },
    )

    val days = state.days
    // ⚠ 页数用**lambda** ⇒ 天数变化（又拉回新的一天）时页数跟着变
    val pagerState = rememberPagerState { days.size }
    val pagerScope = rememberCoroutineScope()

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
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }

        if (days.isEmpty()) {
            // 一天数据都没有 ⇒ 给一个**不吓人**的降级说明，而不是画一屏「—」
            EmptyCurrentCard(modifier = Modifier.padding(horizontal = 18.dp))
        } else {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f),
            ) { page ->
                DayPage(
                    group = days[page],
                    isToday = days[page].day == LocalDate.now(),
                    trusted = state.connection.state == DeviceConnectionState.READY,
                    display = display,
                    contentPadding = PaddingValues(bottom = 12.dp),
                )
            }
        }

        AmbientCollectSection(
            lastSampleAtMs = state.lastSampleAtMs,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** 标题 + 连接状态卡（**不随分页滚动**）。 */
@Composable
private fun HealthHeader(
    state: HealthUiState,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = stringResource(R.string.health_title),
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = stringResource(R.string.health_metrics_title),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        // 连接状态**装在卡片里**：它是本页所有数值的「可信度前提」
        // （非 READY 时今天的值一个都不给），不该看起来像一行脚注。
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
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 18.dp),
    ) {
        items(days.size) { index ->
            val day = days[index].day
            val selected = index == currentPage
            val label = dayLabelOf(day)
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
private fun dayLabelOf(day: LocalDate): String {
    val today = LocalDate.now()
    return when (ChronoUnit.DAYS.between(day, today)) {
        0L -> stringResource(R.string.health_day_today)
        1L -> stringResource(R.string.health_day_yesterday)
        else -> stringResource(R.string.health_day_date, day.monthValue, day.dayOfMonth)
    }
}

/** 日期的**读屏文案**（完整日期，不用「今天/昨天」这种相对说法）。 */
@Composable
private fun dayLabelSpokenOf(day: LocalDate): String =
    stringResource(R.string.health_day_date, day.monthValue, day.dayOfMonth)

/**
 * **某一天**的页面内容（该天的指标 + 该天的曲线 + 无数据折叠）。
 */
@Composable
private fun DayPage(
    group: HealthDayGroup,
    isToday: Boolean,
    trusted: Boolean,
    display: MetricDisplay,
    contentPadding: PaddingValues,
) {
    // ⚠ **今天**这一页在设备未连接时不给值（不显示冻结值，PRD §9.0.4）；
    //   **历史天**照给 —— 那些值已经测好了，断链不会让它们失效。
    val allowValues = !isToday || trusted
    // ⚠ 每项的**测量时刻**用「该天的最后一条」⇒ 历史页显示的是那天测的时刻，不是今天的
    //   ⚠ `measuredAtText` 是 @Composable ⇒ **不能**写在 `let` 里（lambda 不是组合上下文）
    val heartRateAtMs = group.lastSampleOf(HealthCapability.HEART_RATE)?.measuredAtMs
    val spo2AtMs = group.lastSampleOf(HealthCapability.SPO2)?.measuredAtMs
    val stepsAtMs = group.lastSampleOf(HealthCapability.STEPS)?.measuredAtMs
    val dayDisplay = display.copy(
        heartRateDetail = if (heartRateAtMs != null) measuredAtText(heartRateAtMs) else null,
        spo2Detail = if (spo2AtMs != null) measuredAtText(spo2AtMs) else null,
        stepsDetail = if (stepsAtMs != null) measuredAtText(stepsAtMs) else null,
    )
    val entries = remember(group, dayDisplay, allowValues) {
        buildDayEntries(group = group, display = dayDisplay, allowValues = allowValues)
    }
    // ⚠ **该天的曲线**（按指标预先算好）。
    //   ⚠ 必须在**组合体里**算：`LazyColumn` 的 item 构造 lambda 不是组合上下文 ⇒ 不能在里面 `remember`。
    //   ⚠ 缺测处断线（value = null ⇒ Vico 不连线）；有值的点少于 [MIN_CHART_POINTS] ⇒ 不画线。
    val seriesByMetric = remember(group) {
        group.samples.mapNotNull { (capability, samples) ->
            capability.toMetricClass()?.let { metric ->
                metric to buildChartSeries(samples, CHART_STEP_MS)
            }
        }.toMap()
    }
    val (withData, withoutData) = entries.partition { it.hasData }
    // ⚠ 折叠状态**按天各存一份**（切天不会串）
    var showNoData by rememberSaveable(group.day) { mutableStateOf(false) }
    val noDataText = stringResource(CoreR.string.wear_metric_no_data)

    LazyColumn(contentPadding = contentPadding) {
        withData.groupedByMetricGroup().forEach { (metricGroup, groupEntries) ->
            item(key = "group-${metricGroup.name}") {
                WearMetricGroupTitle(
                    group = metricGroup,
                    modifier = Modifier.padding(horizontal = 18.dp),
                )
            }
            groupEntries.forEach { entry ->
                item(key = "metric-${entry.metric.name}") {
                    WearMetricRow(
                        entry = entry,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                    )
                }
                // ⚠ **该天的曲线**：只画这一天的点（所有者：图表只显示所选日期的数据）
                val points = seriesByMetric[entry.metric].orEmpty()
                if (points.count { it.value != null } >= MIN_CHART_POINTS) {
                    item(key = "chart-${entry.metric.name}") {
                        WearMetricChart(
                            points = points,
                            modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 8.dp),
                        )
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
private fun measuredAtText(atMs: Long): String {
    val timeText = TIME_FORMAT.format(
        Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault()),
    )
    return stringResource(R.string.health_measured_at, timeText)
}

/**
 * 「当前数据」一项都没有时的降级卡。
 *
 * ⚠ **不画假数据、不画「—」占位**：一项都没有是一个**正常的初始状态**
 * （样本流是 `SharedFlow(replay = 0)`，刚进页面时本来就可能一条都没有）
 * ⇒ 用一句说明把「为什么空」讲清楚，而不是让人以为 App 坏了。
 */
@Composable
private fun EmptyCurrentCard(modifier: Modifier = Modifier) {
    Surface(
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                text = stringResource(R.string.health_empty_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.health_empty_hint),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 常态采集（`F-WEAR-35`）：开关 + **最近采集时间**。
 *
 * ## ⚠ 开关目前是**禁用态**（不伪造「能用」）
 *
 * 常态采集（不在记录中、App 退到后台也继续采）需要**前台服务 + 通知**常驻，
 * 这一层还没实现；`core:datastore` 的 `AppSettings` 里也**没有**对应设置项
 * （只有记录期的 `wearCollectEnabled`，语义是「记录中是否采健康数据」，不是常态采集）。
 * ⇒ 这里画一个**禁用**开关 + 一句说明，而不是接一个拨了不起作用的开关（那比不画更糟）。
 *
 * ## 最近采集时间
 *
 * 取样本流里**最近一条**样本的接收时刻（真实数据）。样本流是 `SharedFlow(replay = 0)`，
 * 本页进入后还没收到样本 ⇒ 显示「—」（不拿 `0` / 当前时间冒充）。
 */
@Composable
private fun AmbientCollectSection(
    lastSampleAtMs: Long?,
    modifier: Modifier = Modifier,
) {
    // 纯数字时间格式（HH:mm），与语言无关 ⇒ 只按系统时区换算，不做本地化文本拼接。
    // ⚠ 占位符要在组合期取（`stringResource` 不能在 `remember` 的普通 lambda 里调用）
    val placeholder = stringResource(CoreR.string.wear_metric_placeholder)
    val timeText = remember(lastSampleAtMs, placeholder) {
        lastSampleAtMs?.let {
            TIME_FORMAT.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
        } ?: placeholder
    }
    Surface(
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.health_ambient_title),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(3.dp))
                    // ① 为什么不可用（事实）② 这不影响什么（别让人以为整个健康页废了）
                    Text(
                        text = stringResource(R.string.health_ambient_disabled_hint),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.health_ambient_next_step),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                // 禁用态：onCheckedChange = null ⇒ 读屏会念「已关闭，不可用」，点了也不会有反馈骗用户
                Switch(checked = false, onCheckedChange = null, enabled = false)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.health_last_sample_time),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = timeText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

/** Hilt 不可用（Preview / 非 App 环境）时的降级页：说明「暂不可用」，不画假指标。 */
@Composable
private fun HealthUnavailable(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        Text(
            text = stringResource(R.string.health_title),
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.health_unavailable),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 曲线的**时间步长**（毫秒）= **1 分钟**（分钟块的原始粒度）。
 *
 * ⚠ 等「按颗粒度落库」（`F-WEAR-40` / `F-WEAR-42`）接上后，曲线改读**聚合行**
 * ⇒ 步长自动跟随用户在「数据仲裁」页设的颗粒度 ⇒ 这个常量就退役了。
 */
private const val CHART_STEP_MS: Long = 60_000L

/** 「最近采集时间」的格式：时:分（数字中立格式，M4 i18n 校对）。 */
private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
