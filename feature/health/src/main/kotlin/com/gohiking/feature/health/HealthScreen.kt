package com.gohiking.feature.health

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
import com.gohiking.core.wearable.arbitration.toHealthCapability
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.resources.R as CoreR
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 健康页（页面 `P-25` / 需求 `F-WEAR-36`，底部主导航第 5 个 Tab）。
 *
 * ## 页面职责
 *
 * 1. **连接状态**：当前连接状态 + 不可用原因 —— 直接用 [WearStatusLine]（跨屏同一句同一图标，
 *    PRD §6.11.2 / §9.0.3），本页**不另写一套状态文案**，也绝对不出现「配对」这类旧说法；
 * 2. **指标全集**：按 [com.gohiking.core.designsystem.component.wear.WearMetricGroup] 分节，
 *    逐项列出 [MetricClass] 的 13 项，每项**带当前值与来源**；
 * 3. **常态采集**（`F-WEAR-35`）：开关 + 最近采集时间 —— 后台采集依赖前台服务，
 *    目前尚未实现 ⇒ 开关是**禁用态**并附一句说明（见 [AmbientCollectSection]）。
 *
 * ## 区块顺序（2026-11-19 定的信息层级）
 *
 * ```
 * 标题
 * └ 连接状态卡（Surface：状态是本页的「可信度前提」，不该像脚注）
 * └ 「当前数据」—— 有值的项，直接铺开（按分组）
 *     └ （一项都没有时）空态卡：说明「还没采到数据」而不是画假数据
 * └ 「其它指标」—— **整页一条**折叠行（N 项无数据）
 *     └ 展开后按分组逐项列出，每项写明「无数据」
 * └ 常态采集卡
 * ```
 *
 * ## ⚠ 为什么「其它指标」是**一条**折叠行而不是每个分组一条
 *
 * 指标全集 13 项里，目前**只有 4 项**有数据来源（心率 / 血氧 / 电量 / 步数），
 * 其余 9 项（体温 / 压力 / 睡眠 / 设备信息 / 气压 / 海拔 / 爬升 / 配速 / 速度）
 * **当前没有数据源**。若按分组各放一条折叠行，页面会出现 **4 条「展开后全是无数据」的折叠行**
 * ⇒ 用户第一眼看到的是「空」，不是「现在有哪些数」。
 * ⇒ 改为**整页一条**折叠行：有值的项铺在上面，没值的项收在下面一条里，
 * 展开后再按分组分节列出（**13 项一项都不能少**）。
 *
 * ## 折叠口径（所有者 2026-11-18 定，见 [WearMetricFoldRow]）
 *
 * - 有数据的项 ⇒ 直接显示（数值 + 来源）；
 * - 没有数据的项 ⇒ 默认收起（一条「N 项无数据」），**可手动展开**逐项看**「无数据」**
 *   （不是「—」：一行「—」读起来像「数值是 —」，而这里要说的是「这项压根没有数」）；
 * - 折叠状态用 `rememberSaveable`（旋屏 / 进程内重建后仍保持用户展开过的那一次）。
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
    // 组装逻辑本身是纯函数 ⇒ 见 buildWearMetricEntries 的 KDoc。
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
        // ⚠ **测量时刻**：按需查询型设备（华为手表）取到的是**历史读数**
        //   ⇒ 必须标出「这是什么时候测的」，否则界面等于骗用户（PRD §9.0.4「不冻结」的正确实现）
        heartRateDetail = state.snapshot.heartRateAtMs?.let { measuredAtText(it) },
        spo2Detail = state.snapshot.spo2AtMs?.let { measuredAtText(it) },
        batteryDetail = state.snapshot.batteryAtMs?.let { measuredAtText(it) },
        stepsDetail = stepsSample?.measuredAtMs?.let { measuredAtText(it) },
    )
    val entries = buildWearMetricEntries(
        connection = state.connection,
        snapshot = state.snapshot,
        latestSamples = state.latestSamples,
        display = display,
    )
    // 有数据 / 没数据在这里**一次**分开：上面的「当前数据」区只铺有值的，
    // 下面的「其它指标」区收全部没值的（跨分组合并成一条折叠行）。
    val (withData, withoutData) = entries.partition { it.hasData }
    var pendingExpanded by rememberSaveable { mutableStateOf(false) }
    // 「无数据」文字在组合期取一次（`stringResource` 不能在 LazyColumn item 的 lambda 里随便调）
    val noDataText = stringResource(CoreR.string.wear_metric_no_data)

    /**
     * 某项指标的**历史曲线点**（时间 + 值；**缺测处为 null ⇒ 线上断开**）。
     *
     * ⚠ 时间用**测量时刻**（设备时钟；已同步）⇒ 曲线的横轴是「什么时候测的」，
     * **不是**「什么时候收到的」—— 对**按需查询型**设备这两者差几小时。
     * ⚠ 数据源 = **数据库里的历史** + **本次会话的实时缓冲**（按时刻去重）
     *   ⇒ 前者跨重启还在（所有者 2026-11-19：「图表中应该读取数据库历史数据」），
     *   后者保证刚采到的立刻可见。
     * ⚠ 步长 = **1 分钟**（分钟块的原始粒度）；等「按颗粒度落库」接上后，
     * 曲线改读聚合行 ⇒ 步长自动跟随用户的颗粒度设置。
     */
    val chartPointsOf: (MetricClass) -> List<HealthChartPoint> = { metric ->
        val capability = metric.toHealthCapability()
        if (capability == null) {
            emptyList()
        } else {
            val merged = mergeHistory(
                stored = state.storedHistory[capability].orEmpty(),
                live = state.history[capability].orEmpty(),
            )
            buildChartSeries(merged, CHART_STEP_MS)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // N-11：targetSdk 35 强制 edge-to-edge ⇒ 状态栏会压住标题
            .statusBarsPadding(),
        contentPadding = PaddingValues(bottom = extraBottomPadding + 16.dp),
    ) {
        item(key = "header") {
            Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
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
                // （非 READY 时下面的指标一个都不给值），不该看起来像一行脚注。
                Surface(
                    tonalElevation = 2.dp,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    // 连接状态行（失败原因由 WearStatusLine 统一拼进整句，不在这里另写）
                    WearStatusLine(
                        state = state.connection.state,
                        reason = state.connection.reason,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }

        // —— 「当前数据」：有值的项直接铺开 + **每项一张历史曲线** ——
        item(key = "current-title") {
            SectionTitle(stringResource(R.string.health_current_title))
        }
        if (withData.isEmpty()) {
            // 一项都没有 ⇒ 给一个**不吓人**的降级说明，而不是画一屏「—」
            item(key = "current-empty") {
                EmptyCurrentCard(modifier = Modifier.padding(horizontal = 18.dp))
            }
        } else {
            withData.groupedByMetricGroup().forEach { (group, groupEntries) ->
                item(key = "current-group-${group.name}") {
                    WearMetricGroupTitle(
                        group = group,
                        modifier = Modifier.padding(horizontal = 18.dp),
                    )
                }
                groupEntries.forEach { entry ->
                    item(key = "current-metric-${entry.metric.name}") {
                        WearMetricRow(
                            entry = entry,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                        )
                    }
                    // ⚠ **每项指标一张历史曲线**（所有者 2026-11-19 指示：
                    //   「各个指标中都应该画图展示历史数据」）
                    //   ⇒ 对**按需查询型**设备尤其关键：一次连接就能拉到一整段历史
                    //   （真机实测：15 块 × 48 分钟）⇒ 只显示「当前值」等于把数据浪费掉。
                    //   ⚠ **缺测处断线**（value = null ⇒ Vico 不连线）⇒ 不把缺测抹平成直线。
                    //   ⚠ 有值的点少于 [MIN_CHART_POINTS] ⇒ 不画线（两三个点连成线会误导）。
                    val points = chartPointsOf(entry.metric)
                    if (points.count { it.value != null } >= MIN_CHART_POINTS) {
                        item(key = "current-chart-${entry.metric.name}") {
                            WearMetricChart(
                                points = points,
                                modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 8.dp),
                            )
                        }
                    }
                }
            }
        }

        // —— 「其它指标」：整页一条折叠行，展开后按分组逐项列出 ——
        if (withoutData.isNotEmpty()) {
            item(key = "pending-title") {
                SectionTitle(stringResource(R.string.health_pending_title))
            }
            item(key = "pending-fold") {
                WearMetricFoldRow(
                    count = withoutData.size,
                    expanded = pendingExpanded,
                    onToggle = { pendingExpanded = !pendingExpanded },
                    modifier = Modifier.padding(horizontal = 18.dp),
                )
            }
            if (pendingExpanded) {
                withoutData.groupedByMetricGroup().forEach { (group, groupEntries) ->
                    item(key = "pending-group-${group.name}") {
                        WearMetricGroupTitle(
                            group = group,
                            modifier = Modifier.padding(horizontal = 18.dp),
                        )
                    }
                    items(
                        items = groupEntries,
                        key = { entry -> "pending-metric-${entry.metric.name}" },
                    ) { entry ->
                        // ⚠ 展开后逐项写明「无数据」——不是「—」
                        WearMetricRow(
                            entry = entry,
                            emptyText = noDataText,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }

        item(key = "ambient") {
            AmbientCollectSection(
                lastSampleAtMs = state.lastSampleAtMs,
                modifier = Modifier.padding(top = 14.dp),
            )
        }
    }
}

/**
 * 区块小标题（「当前数据」/「其它指标」）。
 *
 * 与 [WearMetricGroupTitle] 区分：那是**指标分组**标题（生理量 / 睡眠 / …），
 * 这是**页面区块**标题 —— 层级更高一档，字号与字重都更重一点。
 */
@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 2.dp),
    )
}

/**
 * 「当前数据」为空时的降级卡。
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
 * ⇒ 这里画一个**禁用**开关 + 说明，而不是接一个拨了不起作用的开关（那比不画更糟）。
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
 * 「测于 HH:mm」—— **测量时刻**的副信息。
 *
 * ⚠ 为什么必须有它：**按需查询型设备**（华为手表）取到的是**历史读数**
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
 * 曲线的**时间步长**（毫秒）= **1 分钟**（分钟块的原始粒度）。
 *
 * ⚠ 等「按颗粒度落库」（`F-WEAR-40` / `F-WEAR-42`）接上后，曲线改读**聚合行**
 * ⇒ 步长自动跟随用户在「数据仲裁」页设的颗粒度 ⇒ 这个常量就退役了。
 */
private const val CHART_STEP_MS: Long = 60_000L

/** 「最近采集时间」的格式：时:分（数字中立格式，M4 i18n 校对）。 */
private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
