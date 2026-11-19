package com.gohiking.feature.health

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberBottom
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberStart
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.core.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.core.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.core.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.core.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.core.cartesian.data.lineSeries
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthSample
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 曲线上的一点（时间 + 值）。
 *
 * @property timestampMs 该点的**测量时刻**（设备时钟；已同步 ⇒ 可与墙钟对齐）。
 * @property value 数值；**null = 该时刻没有数据** ⇒ 线上**断开**（不连）。
 */
data class HealthChartPoint(
    val timestampMs: Long,
    val value: Double?,
)

/**
 * **该能力的曲线步长**（毫秒）= **该天该指标落库行里「占多数」的那个窗口长度**（= 生效颗粒度）。
 *
 * ## ⚠⚠ 为什么不能写死 1 分钟（2026-11-19 真机「曲线画不出来」的根因）
 *
 * 库里落的是**聚合行**（PRD `F-WEAR-42`「只存聚合行」；默认 **30 分钟**窗口）⇒
 * 曲线若按 **1 分钟**的网格补齐时间轴 ⇒ 每个窗口行只占 1 个点、其余 29 分钟全是 `null`
 * ⇒ [splitAtGaps] 把它切成一堆**孤立点** ⇒ Vico 连不成线 ⇒ **用户看着就是「没图」**。
 *
 * ## ⚠⚠ 为什么取「**占多数**的窗口」而不是「最新的那一行」（PRD `F-WEAR-44` ⑧）
 *
 * ⚠ **同一天可能混有两种窗口**：记录进行中用「运动」套（缺省 **1 分钟**）、
 *   不记录时用「日常」套（缺省 **30 分钟**）⇒ **同一天的行窗口长度不一致**。
 * ⇒ 若按「**最新**那一行」取步长：最新那行恰好是 1 分钟的行 ⇒ 步长 = 1 分钟
 *   ⇒ 那天的 30 分钟行**每 30 分钟才占 1 个点**、其余全是 `null`
 *   ⇒ 被切成**一堆孤立点** ⇒ **主体那组连不成线**（用户看着仍然是「没图」）。
 * ⇒ ⇒ 步长取「**该天该指标所有行里占多数的窗口长度**」⇒ **主体那组连成线**。
 *
 * ## ⚠ 并列时取**更细**的那个（步长小 ⇒ 分辨率高）
 *
 * 例：1 分钟 3 行 + 30 分钟 3 行 ⇒ 主体不明确 ⇒ 取 **1 分钟**
 * ⇒ 1 分钟的行能连成线；30 分钟的行会落进相邻的格子里（**取每格最后一条**）
 * ⇒ 主体仍在、图不空 ⇒ **宁可密不可断**。
 *
 * ## ⚠ 没有窗口信息的行**不参与**统计
 *
 * 老版本落下的原始行 / 实时缓冲里的原始样本**没有窗口列** ⇒ 推不出窗口
 * ⇒ 既不当成「某个窗口」，也不影响别人的计数（否则 100 条原始行会把口径带偏）。
 *
 * @return 步长（毫秒）；**所有行都没有窗口信息** ⇒ `null`
 *   ⇒ 由调用方兜底（那类数据本身就是分钟级 ⇒ 兜底 1 分钟）。
 */
fun chartStepMsOf(samples: List<HealthSample>): Long? {
    // ⚠ 按窗口长度**计数**（只数「带窗口信息」的行）
    val counts = HashMap<Long, Int>()
    for (sample in samples) {
        val start = sample.windowStartMs ?: continue
        val end = sample.windowEndMs ?: continue
        val window = end - start
        // ⚠ 窗口长度非正 = 坏数据 ⇒ 不参与统计（否则会算出一个 0 步长 ⇒ 整条曲线画不出来）
        if (window <= 0L) continue
        counts[window] = (counts[window] ?: 0) + 1
    }
    if (counts.isEmpty()) return null
    // ⚠ **占多数**的窗口；并列时取**更细**的（key 小 = 步长小 = 分辨率高）
    return counts.entries
        .sortedWith(compareByDescending<Map.Entry<Long, Int>> { it.value }.thenBy { it.key })
        .first()
        .key
}

/**
 * **喂给曲线的行**（PRD `F-WEAR-44` ⑨「曲线与当天合计**一律以落库窗口行为准**」）。
 *
 * ## ⚠⚠ 为什么只喂「**一种粒度**」的行（所有者 2026-11-19 真机验收：「派生量没有曲线」）
 *
 * 库里同一天可能同时有两种行（判定口径见 [isWindowRow]）：
 * - **窗口行**（聚合行）⇒ `value` = **窗口增量**（派生量）/ 窗口均值（率值类）；
 * - **原始行**（老版本落下的）⇒ `value` = **会话累计值**（派生量）。
 *
 * ⇒ **两种粒度混进同一张图** ⇒ 每个步长格里「取最后一条」取到的是**分钟级的原始值**
 *   （不是窗口值）⇒ **与落库口径不一致**（界面上的数 ≠ 库里的数）；
 * ⇒ 且派生量当天往往**只有一两个窗口行**（真机实测：11-19 步数只有 11:00 一个窗口有数据）
 *   ⇒ 混进几十条原始行也**凑不满 3 个点**（[MIN_CHART_POINTS]）⇒ **画不出曲线**。
 *
 * ## 新口径
 *
 * - **有窗口行** ⇒ 只用**与步长同长度**的那一组
 *   （步长 = 该天该指标**占多数**的窗口长度 ⇒ 见 [chartStepMsOf]）
 *   ⇒ **界面与库里同一份口径**，两种粒度的行**不许混在一张图里**；
 * - **一个窗口行都没有**（老版本的原始行）⇒ 才**回退**到原始行
 *   （步长按 1 分钟兜底 ⇒ 正好对得上原始行的粒度）⇒ 并**保留断线**（[splitAtGaps]）。
 *
 * ## ⚠⚠ **率值类**（心率 / 血氧）走这条路；**可累加类**不走（PRD `F-WEAR-44` ⑩）
 *
 * 可累加类（步数 / 活动距离 / 活动卡路里）的曲线画的是「**当天累计**」
 * ⇒ 见 [cumulativeChartSeriesOf] ⇒ **不走**本函数。
 *
 * @param samples 该指标该天的全部样本（窗口行 + 原始行）。
 * @param stepMs 步长（毫秒）—— 应取自 [chartStepMsOf]。
 * @return 要喂进 [buildChartSeries] 的行（窗口行优先；没有窗口行 ⇒ 原始行）。
 */
fun chartRowsOf(samples: List<HealthSample>, stepMs: Long): List<HealthSample> {
    val windowRows = windowRowsOf(samples)
    // ⚠ **没有窗口行**（老版本留下的原始行）⇒ 回退到原始行（步长按分钟兜底 ⇒ 对得上它的粒度）
    if (windowRows.isEmpty()) return rawRowsOf(samples)
    // ⚠ **有窗口行 ⇒ 只用与步长同长度的那一组**（两种粒度**不许**混在一张图里）
    //   ⚠ 若没有同长度的行（理论上不会：步长就取自这些行）⇒ 返回空
    //     ⇒ **宁可不画**，也不把两种粒度混进同一张图。
    return windowRows.filter { it.windowLengthMs() == stepMs }
}

/**
 * **可累加类（步数 / 活动距离 / 活动卡路里）的「当天累计」曲线**（PRD `F-WEAR-44` ⑩ / ⑰）。
 *
 * ## ⚠⚠ 为什么画「累计」而不是「每窗口增量」
 *
 * - ⚠ **界面内部必须自洽** ⇒ **曲线最后一点 = 行上那个「当天合计」**
 *   （同一个数在两处出现却不相等 ⇒ 用户以为界面自相矛盾）；
 * - ⚠ 「每窗口增量」在稀疏数据下**碎成几段**（真机实测 2026-11-19：当天步数只有 **7 个窗口**、
 *   散布在 11:00~17:00 ⇒ 中间 6 个空档 ⇒ 碎成 **3 段、其中 2 段只有 1 个点**
 *   ⇒ **一个点画不出线** ⇒ 用户看着就是「**没曲线**」）。
 *
 * ## 口径（与当天合计**同一份**）
 *
 * - **从哪批行算**：该天**每个窗口选一行**（= [selectedWindowRowsOf]；`value` = 窗口增量）
 *   —— 与 [dayTotalOf] **同一批**、**同一个顺序**；
 * - ⚠⚠ **为什么不再只算「生效来源」**（PRD `F-WEAR-44` ⑰；所有者 2026-11-19 裁定）：
 *   「**已经落盘的数据直接读取就行啊**，**按原来的数据来源画图表就行**，**都可以叫汇总**。」
 *   ⇒ ⇒ 换策略之前的旧来源行**照常计入**（真机步数 58 ⇒ 116）；
 * - **怎么排**：**时间升序**（累计只能按时间累加）；
 * - **缺口怎么处理**：**照旧断线**（空档 ⇒ `value = null` ⇒ [splitAtGaps] 切开）⇒ **绝不插值**；
 * - **最后一点**：= 全部窗口增量之和 = **当天合计**（**逐位相等** ⇒ 界面自洽）。
 *
 * ## ⚠ 没有窗口行 ⇒ **不画**
 *
 * 老版本留下的**原始行**是**会话累计值** ⇒ 把它们累加起来 = 「累计值之和」⇒ **完全错**
 * ⇒ ⇒ 可累加类**没有窗口行就不画曲线**（宁可不画，也不画一个错的）。
 *
 * @param samples 该指标该天的全部样本（窗口行 + 原始行）。
 * @param stepMs 步长（毫秒）—— 应取自 [chartStepMsOf]。
 * @return 补齐后的序列（**时间升序**；缺测处 `value = null`）；没有窗口增量 ⇒ 空列表。
 */
fun cumulativeChartSeriesOf(samples: List<HealthSample>, stepMs: Long): List<HealthChartPoint> {
    if (stepMs <= 0) return emptyList()
    // ⚠⚠ **每个窗口只留一行**（最新落库那条赢）⇒ 同一窗口**不双倍**、旧来源行**不丢**
    val rows = selectedWindowRowsOf(samples)
    if (rows.isEmpty()) return emptyList()
    // ⚠ 累计和的**加法顺序**与 [dayTotalOf] 完全一致（同一份 [selectedWindowRowsOf]、同一个顺序）
    //   ⇒ 最后一点与「当天合计」**逐位相等**（浮点加法不满足结合律 ⇒ 顺序不能差）。
    var running = 0.0
    val measured = rows.map { row ->
        running += row.delta
        row.atMs to running
    }
    return buildGridSeries(measured, stepMs)
}

/**
 * **某指标那天的曲线**（含**诊断信息**；真机 logcat 一眼看出「为什么没线」）。
 *
 * @property metric 该指标（[MetricClass]）。
 * @property stepMs 曲线步长（毫秒）= 该天该指标落库行里「占多数」的窗口长度。
 * @property windowRowCount 该天该指标的**窗口行**数（= 库里那批聚合行）。
 * @property fedRowCount 真正**喂进曲线**的行数。
 * @property points 曲线上的点（`value = null` = 缺测 ⇒ 断线）。
 */
data class HealthChartBundle(
    val metric: MetricClass,
    val stepMs: Long,
    val windowRowCount: Int,
    val fedRowCount: Int,
    val points: List<HealthChartPoint>,
) {
    /** 缺测处切出的**段**（每段一条线；⚠ 只切一次 ⇒ 下面几个数共用同一份 ⇒ 口径一致）。 */
    private val segments: List<List<HealthChartPoint>> by lazy { points.splitAtGaps() }

    /** **有值的点数**（null = 缺测）。 */
    val valuePointCount: Int get() = points.count { it.value != null }

    /** 缺测处切出的**段数**（每段一条线；⚠ **只有 1 个点的段画不出线**）。 */
    val segmentCount: Int get() = segments.size

    /**
     * ⚠ **只有 1 个点的段数**（PRD `F-WEAR-44` ⑪）。
     *
     * ⚠ **一个点画不出线**（Vico 2.1.4）⇒ 这些段**喂给 Vico 之前要丢掉**；
     * ⚠ 留着它们还会把 x 轴范围撑开（`CartesianLayerModel.getMinX/getMaxX` 取**所有序列**）。
     */
    val singlePointSegmentCount: Int get() = segments.count { it.size == 1 }

    /** **画得出线的段数**（每段 ≥ [MIN_LINE_POINTS] 个点）。 */
    val drawableSegmentCount: Int get() = segments.count { it.size >= MIN_LINE_POINTS }

    /**
     * **诊断行**（真机 logcat）。
     *
     * ⚠ 为什么要它：界面上「有没有线」取决于好几个数（窗口行够不够 / 点够不够 /
     *   段是不是都只剩一个点）⇒ 真机上光看界面**猜不出**是哪一步卡住了
     *   ⇒ ⇒ 把这几个数一次打出来 ⇒ 一眼看出「为什么没线」。
     *
     * ⚠ **末尾追加了 `单点段=N`**（PRD `F-WEAR-44` ⑪）——= **被丢掉的单点段**个数
     *   ⇒ 真机一眼能看出「322 个点碎成 322 段、每段都只有 1 个点 ⇒ 全被丢掉 ⇒ 不画曲线」。
     */
    fun diagnosticLine(): String =
        "指标=${metric.name} 窗口行=$windowRowCount 喂图行=$fedRowCount " +
            "点=$valuePointCount 段=$segmentCount 步长=${stepMs}ms 单点段=$singlePointSegmentCount"
}

/**
 * **这一屏「画不画曲线」的判定**（PRD `F-WEAR-44` ⑪ 规则 A / B）。
 *
 * ## ⚠ 为什么要有它（2026-11-19 真机「健康页首屏空图」的根因）
 *
 * 真机诊断日志（`tag=wearable.health.chart`）显示**同一页渲染了两次**：
 *
 * ```
 * 19:27:11.202  指标=HEART_RATE 窗口行=0  喂图行=0  点=322 段=322 步长=60000ms   ← 第 1 次
 * 19:27:11.555  指标=HEART_RATE 窗口行=19 喂图行=19 点=19  段=2   步长=1800000ms ← 第 2 次
 * ```
 *
 * ⇒ **第 1 次渲染时库里还没读到**（`窗口行=0`）⇒ 曲线回退到**原始行 / 实时缓冲的分钟样本**
 * ⇒ 步长兜底 **1 分钟** ⇒ 样本**稀疏**（几分钟才一个）⇒ 铺到 1 分钟网格上
 *   **每个桶只有 1 个点、桶与桶之间全是空** ⇒ **322 个点碎成 322 段、每段只有 1 个点**
 * ⇒ ⚠ **Vico 一个点画不出线** ⇒ 屏幕上是**一块空白**（用户看着就是「没图 / 图是坏的」）。
 *
 * ⇒ ⇒ **规则 A**：一条线**至少要有 2 个点**才画得出来 ⇒ 一段都没达到 ⇒ **不画曲线**
 *   （宁可空白，**也不给一个画不出东西的空图框**）。
 * ⇒ ⇒ **规则 B**：首屏「库里还没读到」（该指标该天**一个窗口行都没有**、
 *   且原始行 / 实时缓冲行**凑不出任何 2 点段**）⇒ **不画**，等库读到（第二次渲染）再画。
 */
enum class ChartDrawDecision {
    /** 画曲线。 */
    DRAW,

    /** ⚠ 当天**一个有效点都没有**（没数据）。 */
    NO_DATA,

    /** ⚠ 有值的点**太少**（< [MIN_CHART_POINTS]）⇒ 两三个点连成线没有意义，反而误导。 */
    TOO_FEW_POINTS,

    /**
     * ⚠⚠ **首屏「库里还没读到」**（PRD `F-WEAR-44` ⑪ 规则 B）。
     *
     * 该指标该天**一个窗口行都没有** ⇒ 只能回退到**原始行 / 实时缓冲的分钟样本**
     * ⇒ 而那些行**凑不出任何 2 点段** ⇒ **画不出线** ⇒ 等库读到（第二次渲染）再画。
     */
    LIBRARY_NOT_READ_YET,

    /**
     * ⚠ **每一段都只有 1 个点**（PRD `F-WEAR-44` ⑪ 规则 A）。
     *
     * ⚠ **Vico 一个点画不出线** ⇒ 不画曲线。
     */
    ALL_SINGLE_POINT_SEGMENTS,
}

/**
 * **这一屏画不画曲线**（PRD `F-WEAR-44` ⑪ 规则 A / B）。
 *
 * ## ⚠ 判据放在**纯逻辑层**（可 JVM 单测），**不许**塞进 Composable 里临时算
 *
 * - **规则 A**：**至少有一段达到 [MIN_LINE_POINTS]（2）个点**才画得出来
 *   ⇒ 一段都没有 ⇒ **不画**（宁可空白，也不给一个画不出东西的空图框）；
 * - **规则 B**：首屏「库里还没读到」（`窗口行=0`）且原始行 / 实时缓冲行
 *   **凑不出任何 2 点段** ⇒ **不画**（等库读到、第二次渲染再画）。
 *
 * ⚠ **不因此改动**既有两条口径：「有窗口行 ⇒ 只用窗口行」（`F-WEAR-44` ⑨）
 *   与「可累加类画当天累计」（`F-WEAR-44` ⑩）—— 本函数**只判「画不画」**。
 *
 * @param bundle 该指标那天的曲线包（[buildChartBundle] 的产物）。
 * @return 判定结果（[ChartDrawDecision.DRAW] ⇒ 画）。
 */
fun chartDrawDecisionOf(bundle: HealthChartBundle): ChartDrawDecision {
    if (bundle.valuePointCount == 0) return ChartDrawDecision.NO_DATA
    if (bundle.valuePointCount < MIN_CHART_POINTS) return ChartDrawDecision.TOO_FEW_POINTS
    // ⚠⚠ 规则 A：**一段都没有达到 2 个点** ⇒ Vico 画不出任何线 ⇒ 不画曲线
    if (bundle.drawableSegmentCount == 0) {
        // ⚠ 规则 B：区分「库里还没读到」（窗口行=0）与「有窗口行但全是单点段」
        //   ⇒ 两种都不画，但**诊断上要能分清**（前者等第二次渲染就会好，后者是数据本身稀疏）
        return if (bundle.windowRowCount == 0) {
            ChartDrawDecision.LIBRARY_NOT_READ_YET
        } else {
            ChartDrawDecision.ALL_SINGLE_POINT_SEGMENTS
        }
    }
    return ChartDrawDecision.DRAW
}

/**
 * **该指标那天的曲线**（**按指标分口径**；PRD `F-WEAR-44` ⑨⑩）。
 *
 * - **可累加类**（步数 / 活动距离 / 活动卡路里）⇒ **当天累计**（[cumulativeChartSeriesOf]）
 *   ⇒ 最后一点 = 当天合计；
 * - **率值类**（心率 / 血氧 / 体温 / 压力）⇒ **窗口均值曲线**（[chartRowsOf] + [buildChartSeries]）
 *   ⇒ **不累计**（累计心率没有意义）。
 *
 * @param samples 该指标该天的全部样本。
 * @param metric 该指标（决定走哪条口径）。
 * @param stepMs 步长（毫秒）—— 应取自 [chartStepMsOf]。
 */
fun buildChartBundle(
    samples: List<HealthSample>,
    metric: MetricClass,
    stepMs: Long,
): HealthChartBundle {
    val windowRows = windowRowsOf(samples)
    // ⚠⚠ 可累加类 ⇒ **当天累计**（PRD `F-WEAR-44` ⑩）
    if (metric.isCumulative) {
        // ⚠⚠ **每个窗口只留一行**（PRD `F-WEAR-44` ⑰；最新落库那条赢）
        //   ⇒ 喂图行数 = **被选中的窗口数**（不是窗口行总数 ⇒ 同一窗口不双倍）
        val rows = selectedWindowRowsOf(samples)
        return HealthChartBundle(
            metric = metric,
            stepMs = stepMs,
            windowRowCount = windowRows.size,
            fedRowCount = rows.size,
            points = cumulativeChartSeriesOf(samples, stepMs),
        )
    }
    // ⚠ 率值类 ⇒ 窗口均值曲线（**不累计**）
    val rows = chartRowsOf(samples, stepMs)
    return HealthChartBundle(
        metric = metric,
        stepMs = stepMs,
        windowRowCount = windowRows.size,
        fedRowCount = rows.size,
        points = buildChartSeries(rows, stepMs),
    )
}

/**
 * 把「有数据的样本」变成「**时间轴上完整**的曲线序列」（缺测处为 `null` ⇒ 断线）。
 *
 * ## ⚠ 为什么不能直接把样本连成线
 *
 * 设备**只在有佩戴/有心率时才有数**（真机实测：一天 1440 分钟里只有零星若干分钟有数据）
 * ⇒ 直接把「有数据的点」依次连成线 ⇒ **缺测的那一大段被一条直线抹平**
 * ⇒ 看起来像「这段时间心率一直是 70」，而真相是「**这段时间没测**」
 * ⇒ **那是在编数据**（PRD 红线）。
 *
 * ⇒ 所以这里先按**步长**把时间轴**补齐**（每个步长一个点），
 * 没有样本的步长 ⇒ `value = null` ⇒ 曲线上是一段**断口**，一眼看得出「这里没数据」。
 *
 * @param samples 该能力的样本（**任意顺序**；内部会按测量时刻排序）。
 * @param stepMs 步长（毫秒）—— 曲线的时间分辨率。
 *   ⚠ 应等于**输出颗粒度**（PRD `F-WEAR-40`）：1 分钟 / 30 分钟。
 * @return 补齐后的序列（**按时间升序**）；没有有效样本 ⇒ 空列表。
 */
fun buildChartSeries(
    samples: List<HealthSample>,
    stepMs: Long,
): List<HealthChartPoint> {
    if (stepMs <= 0) return emptyList()
    // 只取**有值**的样本（null = 设备没上报 ⇒ 不是值是 0）
    val measured = samples.mapNotNull { sample ->
        sample.value?.let { value ->
            (sample.measuredAtMs ?: sample.receivedAtMs) to value
        }
    }.sortedBy { it.first }
    return buildGridSeries(measured, stepMs)
}

/**
 * 把「(时刻, 值)」序列铺到**步长网格**上（没有样本的格子 ⇒ `null` ⇒ 断线）。
 *
 * ## ⚠ 为什么要有这一层（曲线与累计曲线**共用**同一套铺网格逻辑）
 *
 * ⚠ 缺测处**必须**是 `null`（⇒ 断线）—— 绝不能把缺测抹平成一条直线（那等于编数据）。
 * ⇒ 铺网格是**唯一的**「时间轴补齐」实现 ⇒ 率值曲线与累计曲线**断线的口径完全一致**
 * （否则同一页里两种曲线的「缺口」表现不一样 ⇒ 用户以为其中一条是假的）。
 *
 * @param measured (时刻, 值) 列表（**时间升序**）。
 * @param stepMs 步长（毫秒）。
 */
private fun buildGridSeries(
    measured: List<Pair<Long, Double>>,
    stepMs: Long,
): List<HealthChartPoint> {
    if (stepMs <= 0) return emptyList()
    if (measured.isEmpty()) return emptyList()

    val first = measured.first().first
    val last = measured.last().first
    val points = mutableListOf<HealthChartPoint>()
    var index = 0
    var cursor = first
    while (cursor <= last) {
        // 落在 [cursor, cursor + step) 这一格里的样本 ⇒ 取**最后一条**
        // （同一格内后者更接近这一格的末端）
        var value: Double? = null
        while (index < measured.size && measured[index].first < cursor + stepMs) {
            value = measured[index].second
            index++
        }
        points += HealthChartPoint(cursor, value)
        cursor += stepMs
    }
    return points
}

/**
 * 把序列按「缺测处」切成**若干连续段**（每段内部没有缺测 ⇒ 段内可以连成线）。
 *
 * ## ⚠ 为什么需要它（Vico 2.1.4 的限制）
 *
 * Vico 2.1.4 的 `series(x, y)` 的 y 是 **`Collection<Number>`，不接受 null**
 * （实测 `javap`：`series(Collection<? extends Number>, Collection<? extends Number>)`）
 * ⇒ **它没有「空值断线」的能力** ⇒ 把缺测点直接喂进去，只能自己补一个数（那就是**编数据**）。
 *
 * ⇒ 所以这里**先按缺测处切段**，再**每段画一条线**（`BuilderScope.series()` 可多次调用
 * ⇒ 一个图层里放多条线段）⇒ 缺测处**自然断开**，不连线。
 *
 * @return 连续段列表（**按时间升序**；没有有效点 ⇒ 空列表）。
 */
fun List<HealthChartPoint>.splitAtGaps(): List<List<HealthChartPoint>> {
    val segments = mutableListOf<List<HealthChartPoint>>()
    var current = mutableListOf<HealthChartPoint>()
    for (point in this) {
        if (point.value == null) {
            // 缺测 ⇒ 收尾当前段（断口就在这里）
            if (current.isNotEmpty()) {
                segments += current
                current = mutableListOf()
            }
            continue
        }
        current += point
    }
    if (current.isNotEmpty()) segments += current
    return segments
}

/**
 * **一条要喂给 Vico 的线段**（x = 时刻、y = 值）。
 *
 * ## ⚠⚠ x 是 `Double`，**不是** `Float`（2026-11-19 `javap` 实测）
 *
 * Vico 2.1.4 的 `CartesianLayerModel.Entry.getX()` 返回 **`double`**
 * （`LineCartesianLayerModel$Entry` 的字段是 `private final double x / y`）⇒
 * epoch 毫秒（~1.795e12）在 `Double`（15~16 位有效数字）下**精度绰绰有余**
 * ⇒ **不需要**「把 x 减去一个基准时刻」那种偏移（那是 `Float` 方案的做法，本仓库不用）。
 *
 * @property xs 该段的 x（**测量时刻**，epoch 毫秒；时间升序）。
 * @property ys 该段的 y（数值；与 [xs] 一一对应）。
 */
data class HealthChartSeries(
    val xs: List<Double>,
    val ys: List<Double>,
)

/**
 * **把点序列变成「喂给 Vico 的线段列表」**（纯逻辑 ⇒ 可 JVM 单测）。
 *
 * ## ⚠⚠⚠ 为什么必须是「**一个** `lineSeries { }` 里放**多条** `series(...)`」
 *
 * ⚠⚠ **Vico 2.1.4 的硬约束**（2026-11-19 `javap` 实测，字节码级证据）：
 *
 * 1. `lineSeries { … }` 是 `CartesianChartModelProducer.Transaction` 的**扩展函数**
 *    （`LineCartesianLayerModelKt.lineSeries(Transaction, Function1<BuilderScope, Unit>)`）
 *    ⇒ **每调用一次**就往事务里 `add` 一个 `LineCartesianLayerModel.Partial`
 *    ⇒ **每段 = 一个「图层模型」**（`CartesianChartModel.models` 里多一项）；
 * 2. `CartesianChart.forEachWithLayer` / `consume` 给**每个图层**分配**恰好一个**图层模型
 *    （`models.filterIsInstance<LineCartesianLayerModel>().firstOrNull()` 后 `models.remove(model)`）
 *    ⇒ **图层只有 1 个时，只有 `models[0]` 会被画**，其余**全部被静默丢掉**；
 * 3. 反过来，`LineCartesianLayerModel.BuilderScope.series(x, y)` 是**追加**语义
 *    （`series += …`）⇒ **同一个 `lineSeries { }` 里调多次 `series(...)`**
 *    = **同一个图层里的多条线**（`LineCartesianLayer.drawInternal` 逐条 `model.series` 画）。
 *
 * ⇒ ⇒ **正确写法**：**一个** `lineSeries { }` + **每段一次** `series(...)`。
 *
 * ## ⚠⚠ 旧写法为什么会让真机「横轴塌成一条平线」（2026-11-19 真机症状）
 *
 * 旧写法是「**每段一个** `lineSeries { }`」⇒ 段落变成了**多个图层模型**
 * ⇒ 而图表只有 `rememberLineCartesianLayer()` **一个图层** ⇒ **只画第一段**：
 * - **横轴**：范围只来自第一段 ⇒ 整天的数据被压成第一段那一小段时间（甚至只剩一个时刻）；
 * - **曲线**：只画第一段的一两个点 ⇒ 看起来就是「贴着顶的一条平线」；
 * - **派生量**（步数 / 活动距离 / 活动卡路里）：第一段往往**只有一个点**（11:00）
 *   ⇒ 横轴上**只剩「11:00」一个刻度**。
 *
 * @param points 该指标那天的点（缺测处 `value == null`）。
 * @return 每段一条线（时间升序；没有有效点 ⇒ 空列表）。
 *
 * ⚠⚠ **这里含「只有 1 个点的段」**（它**画不出线**）⇒ **喂给 Vico 要用
 *   [drawableChartSeriesOf]**（把它们滤掉）。
 */
fun chartSeriesOf(points: List<HealthChartPoint>): List<HealthChartSeries> =
    points.splitAtGaps().map { segment ->
        HealthChartSeries(
            xs = segment.map { it.timestampMs.toDouble() },
            // ⚠ [splitAtGaps] 保证段内**没有 null**（缺测已被切走）⇒ 这里只是防御性兜底
            ys = segment.map { it.value ?: 0.0 },
        )
    }

/**
 * **喂给 Vico 的线段**（= **每段至少 [MIN_LINE_POINTS] 个点**的那些；PRD `F-WEAR-44` ⑪）。
 *
 * ## ⚠⚠ 为什么单点段必须在**喂给 Vico 之前**丢掉
 *
 * - ⚠ **一个点画不出线**（Vico 2.1.4）⇒ 留着只是白喂；
 * - ⚠⚠ **它还会把 x 轴范围撑开** —— `CartesianLayerModel.getMinX/getMaxX` 取**所有序列**
 *   ⇒ 一个孤零零的单点段落在时间轴的两端 ⇒ 横轴被拉得很大、真正的线被压成一小截。
 *
 * ⇒ ⇒ **只把 ≥ [MIN_LINE_POINTS] 个点的段喂给 Vico**。
 * ⚠ **不许**顺手把 ≥2 点的段的首尾点也删掉（那会改曲线的起止时刻 ⇒ **改数据**）。
 *
 * @param points 该指标那天的点（缺测处 `value == null`）。
 * @return 能画出来的线段（时间升序；一段都画不出来 ⇒ 空列表）。
 */
fun drawableChartSeriesOf(points: List<HealthChartPoint>): List<HealthChartSeries> =
    chartSeriesOf(points).filter { it.xs.size >= MIN_LINE_POINTS }

/**
 * **指标历史曲线**（Vico 形态）。
 *
 * ⚠ **与记录详情「健康数据」区块的心率曲线同款**（`F-WEAR-09`「不新增视觉语言」）：
 * 同一个 Vico 折线图、同样的横轴时间格式 ⇒ 两处看起来是**一套**东西。
 *
 * ## ⚠ 缺测处**断线**（所有者 2026-11-19 指示：「没有数据就不画线」）
 *
 * 序列里 `value == null` 的点是**缺测** ⇒ 曲线在那里**断开**（见 [splitAtGaps]）
 * ⇒ 一眼看得出「这段时间没测」⇒ **不会**把缺测抹平成一条直线（那等于编数据）。
 *
 * ## ⚠⚠ 断开的每一段都要**画在同一个图层里**（2026-11-19 真机「横轴全塌」的根因）
 *
 * ⚠⚠ 图表只有 `rememberLineCartesianLayer()` **一个图层** ⇒ **所有段必须进同一个 `lineSeries { }`**
 * （每段一次 `series(...)`）⇒ 否则 Vico 只会画第一段（横轴没跨度、线是平的）。
 * ⇒ 详见 [chartSeriesOf] 的 Vico 约束说明。
 *
 * ## ⚠⚠⚠ **只有 1 个点的段被丢掉**（PRD `F-WEAR-44` ⑪ 规则 A）
 *
 * ⚠⚠ **一个点画不出线** ⇒ 留着白喂；⚠ 它还会把 x 轴范围撑开（`getMinX/getMaxX` 取所有序列）
 * ⇒ ⇒ **喂给 Vico 之前就滤掉**（[drawableChartSeriesOf]）。
 * ⇒ **一段都画不出来 ⇒ 整个图表都不渲染**（规则 C：宁可没有图，也不要一个空白的大图框）。
 *
 * ## 为什么每个指标都要有曲线（所有者 2026-11-19 指示）
 *
 * 「**各个指标中都应该画图展示历史数据**」——
 * 对**按需查询型**设备（华为手表）尤其关键：它的健康数据**不走实时流**
 * ⇒ 只能「查计数 → 按块拉分钟数据」⇒ 一次就能拿到**一整段历史**
 * ⇒ 只显示「当前值」等于**把一整天的数据浪费掉**。
 *
 * ⚠ **曲线上的点是历史，不是「当前」** ⇒ 界面上「当前值」那一格必须标注**测量时刻**
 * （见 [HealthMetricEntries] 的 `detail`），否则用户会把最后一个点当成此刻的值。
 */
@Composable
fun WearMetricChart(
    points: List<HealthChartPoint>,
    modifier: Modifier = Modifier,
    heightDp: Dp = 160.dp,
) {
    // ⚠ 缺测处切段 ⇒ 每段一条线（Vico 2.1.4 不支持空值断线 ⇒ 自己切）
    //   ⚠⚠ **所有段必须喂进「同一个」图层**（见 [chartSeriesOf] 的 Vico 约束说明）
    //   ⚠⚠⚠ **只有 1 个点的段丢掉**（PRD `F-WEAR-44` ⑪ 规则 A）⇒ 一个点画不出线
    val lines = remember(points) { drawableChartSeriesOf(points) }
    // ⚠ **跨天时横轴要带日期**（2026-11-19 真机实测的反馈）：
    //   一天的曲线横跨「昨天 23:50 → 今天 11:28」⇒ 只写 HH:mm 会让整段看着像**昨天的数据**
    //   ⇒ 跨天就显示「MM-dd HH:mm」。
    val spansDays = remember(points) {
        points.firstOrNull()?.timestampMs?.toLocalDate() != points.lastOrNull()?.timestampMs?.toLocalDate()
    }
    val axisFormat = if (spansDays) DATE_TIME_FORMAT else HM_FORMAT
    val producer = remember { CartesianChartModelProducer() }
    LaunchedEffect(lines) {
        // ⚠⚠ **一段都没有就别开事务**：Vico 的 `LineCartesianLayerModel` 至少要一条序列
        //   ⇒ 空的 `lineSeries { }` 会抛「At least one series should be added.」
        if (lines.isEmpty()) return@LaunchedEffect
        producer.runTransaction {
            // ⚠⚠⚠ **一个 `lineSeries { }` 里放所有段**（**每段一次 `series(...)`**）
            //   ⇒ 同一个图层里的多条线 ⇒ 一个图层就能画全 ⇒ 横轴有跨度、线有起伏。
            // ⚠ **不要**改成「每段一个 `lineSeries { }`」⇒ 那样每段会变成**一个图层模型**，
            //   而图表只有 `rememberLineCartesianLayer()` 一个图层 ⇒ **只画第一段**（见 [chartSeriesOf]）。
            lineSeries {
                lines.forEach { line ->
                    series(x = line.xs, y = line.ys)
                }
            }
        }
    }
    // ⚠⚠ **一段都画不出来 ⇒ 整个图表都不渲染**（PRD `F-WEAR-44` ⑪ 规则 C）
    //   ⇒ 宁可没有图，**也不留一个画不出东西的空白大图框**（用户看着就是「图坏了」）。
    //   ⚠ 用 `if` 包住（**不是**提前 `return`）⇒ 组合结构稳定、`remember` 不会错位。
    if (lines.isNotEmpty()) {
        CartesianChartHost(
            chart = rememberCartesianChart(
                rememberLineCartesianLayer(),
                startAxis = VerticalAxis.rememberStart(),
                bottomAxis = HorizontalAxis.rememberBottom(
                    valueFormatter = CartesianValueFormatter { _, value, _ ->
                        Instant.ofEpochMilli(value.toLong())
                            .atZone(ZoneId.systemDefault())
                            .format(axisFormat)
                    },
                ),
            ),
            modelProducer = producer,
            modifier = modifier
                .fillMaxWidth()
                .height(heightDp),
        )
    }
}

/**
 * 合并「**数据库里的历史**」与「**本次会话的实时缓冲**」。
 *
 * ## ⚠ 为什么要去重
 *
 * 常态样本会**同时**出现在两边：内存缓冲（本次会话收到的）与数据库（刚落库的）
 * ⇒ 不去重 ⇒ **同一条测量值在曲线上出现两次**（两个点挤在同一时刻 ⇒ 曲线看着像毛刺）。
 *
 * ⇒ 以**测量时刻**为键去重，**后到的覆盖先到的**（实时缓冲更贴近当下的真实值）。
 *
 * ## ⚠⚠ 但**窗口行优先**（所有者 2026-11-19 真机反馈：「派生量没有曲线」）
 *
 * ⚠⚠ **两类行会撞键**：
 * - **窗口行**（落库的聚合行）：`measuredAtMs` = **窗口起点**（如 11:00）；
 * - **实时缓冲的分钟行**（驱动层的原始样本）：`measuredAtMs` = **那一分钟的分钟头**（如 11:00）。
 *
 * ⇒ 同一分钟**完全相同** ⇒ 「后到的覆盖先到的」会让**实时分钟行顶掉窗口行**
 *   ⇒ 那个窗口就从「落库口径」里消失了 ⇒
 *   ① **当天合计变小**（窗口增量被换成了会话累计值 / 或干脆没有窗口行 ⇒ 无数据）；
 *   ② **曲线取不到窗口行**（窗口行被顶光 ⇒ 曲线回退到原始行 ⇒ 口径不一致）。
 *
 * ⇒ ⇒ **窗口行优先**：窗口行 = 落库口径 = 当天合计 / 曲线的口径（PRD `F-WEAR-44` ⑨）
 *   ⇒ **不能**被会话累计值顶掉。
 * ⚠ 同类之间（窗口行 vs 窗口行 / 原始行 vs 原始行）**仍然是后到的覆盖先到的**
 *   （实时缓冲更贴近当下的真实值）。
 *
 * ## ⚠⚠⚠ **同一个窗口、两个来源的行 ⇒ 这里就只剩一行**（PRD `F-WEAR-44` ⑰ 实测结论）
 *
 * ⚠ 窗口行的去重键 = `measuredAtMs` = **窗口起点**
 * ⇒ ⇒ **同一个窗口**（`windowStartMs` 相同）的两条**不同来源**的行（例：手表 301.0 /
 *   融合源 150.5）**测量时刻完全相同** ⇒ ⇒ **在这里就被合并掉了**（后到的那条赢）。
 * ⇒ ⇒ ⇒ **「每个窗口选一行」的选取结果，其实由本函数决定**（不是由选行函数决定）。
 *
 * ## ⚠⚠⚠ 为什么**不改**这个键（改成「(时刻, 来源)」）—— 拍板结论
 *
 * 1. ⚠⚠ **率值类不许受影响**（PRD `F-WEAR-44` ⑰ 明令：「**不要**改率值类的取行口径」）：
 *    改键 ⇒ 同一窗口的**多个来源行都活下来** ⇒ 心率 / 血氧的「**每源一条窗口均值线**」
 *    会**多出线**（源切换处多一条）⇒ ⇒ **违反约束**；
 * 2. ⚠⚠ **改键也解决不了「最新落库」的判定**：窗口行上 `receivedAtMs ≡ measuredAtMs ≡ 窗口起点`
 *    （仲裁出口 `receivedAtMs = windowStartMs`；库里 `receivedAtMs = entity.timestamp`）
 *    ⇒ ⇒ **唯一的信号就是列表顺序** ⇒ 改键之后 tie-break 还是会落到列表顺序
 *    ⇒ ⇒ 只会多带副作用（率值类变 + 同源重复行的风险）；
 * 3. ✅ **保持「取数顺序 = 落库顺序」** ⇒ 本函数的「后到的覆盖先到的」**就是**「最新落库那条赢」
 *    ⇒ ⇒ 与 [selectedWindowRowsOf] 的 tie-break（同样以列表顺序为准）**完全一致**
 *    ⇒ ⇒ 两处永不打架。
 *
 * @param stored 数据库里的历史（跨重启还在；⚠ 顺序 = `ORDER BY timestamp ASC`）。
 * @param live 本次会话的实时缓冲（⚠ 顺序 = 到达顺序）。
 * @return 按测量时刻升序的合并序列。
 */
fun mergeHistory(stored: List<HealthSample>, live: List<HealthSample>): List<HealthSample> {
    val byTime = LinkedHashMap<Long, HealthSample>()
    for (sample in stored) mergeAt(byTime, sample)
    for (sample in live) mergeAt(byTime, sample)
    return byTime.values.sortedBy { it.measuredAtMs ?: it.receivedAtMs }
}

/**
 * 同一时刻的两行怎么合（⚠ **窗口行优先**；见 [mergeHistory] 的说明）。
 *
 * ⚠⚠ **同一个窗口的两个来源撞键时 ⇒ 后到的那条赢**（= **最新落库**那条）
 * ⇒ ⇒ 与 [selectedWindowRowsOf] 的 tie-break **同一套规则**（列表顺序优先）⇒ 两处永不打架。
 */
private fun mergeAt(byTime: MutableMap<Long, HealthSample>, sample: HealthSample) {
    val at = sample.measuredAtMs ?: sample.receivedAtMs
    val existing = byTime[at]
    // ⚠⚠ 已有窗口行、来的却是原始行 ⇒ **保住窗口行**（原始行是会话累计值 ⇒ 顶掉就是错数）
    if (existing != null && existing.isWindowRow() && !sample.isWindowRow()) return
    byTime[at] = sample
}

/**
 * 取某个时刻的**本地日期**（判跨天用；见 [toLocalDate]）。
 */

/**
 * 曲线最少点数（少于它不画曲线 —— 两三个点连成线没有意义，反而误导）。
 *
 * ⚠ 与记录详情「健康数据」区块的 `MIN_CHART_POINTS` 同口径。
 */
const val MIN_CHART_POINTS: Int = 3

/**
 * **一条线至少要有几个点才画得出来**（= 2；PRD `F-WEAR-44` ⑪ 规则 A）。
 *
 * ## ⚠⚠ 为什么需要它（Vico 2.1.4 的硬事实）
 *
 * ⚠ **Vico 一个点画不出线** —— 一条只有 1 个点的 `series()` 不构成线段 ⇒ 屏幕上什么也没有。
 * ⇒ ⇒ **只有 1 个点的段在喂给 Vico 之前就要丢掉**（[drawableChartSeriesOf]）。
 * ⇒ ⇒ 且**一段都没达到 2 个点时 ⇒ 整个曲线不画**（[chartDrawDecisionOf]）
 *   ⇒ 宁可空白，**也不给一个画不出东西的空图框**。
 *
 * ⚠ 与 [MIN_CHART_POINTS]（= 3）是**两件事**：
 * - [MIN_CHART_POINTS] = 「**总共**有几个有值的点」⇒ 太少 ⇒ 线没有意义；
 * - 本常量 = 「**每一段**至少几个点」⇒ 太少 ⇒ **画不出来**（物理上画不出线）。
 */
const val MIN_LINE_POINTS: Int = 2

/** 横轴时间格式（时:分）。 */
private val HM_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

/** 横轴时间格式（**跨天**时用：月-日 时:分）。 */
private val DATE_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)
