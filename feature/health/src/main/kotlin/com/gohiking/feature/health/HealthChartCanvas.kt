package com.gohiking.feature.health

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gohiking.core.designsystem.component.wear.wearSourceLabel
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthSample
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberBottom
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberStart
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoScrollState
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoZoomState
import com.patrykandpatrick.vico.compose.common.component.rememberLineComponent
import com.patrykandpatrick.vico.compose.common.component.rememberTextComponent
import com.patrykandpatrick.vico.core.cartesian.Zoom
import com.patrykandpatrick.vico.core.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.core.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.core.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.core.cartesian.data.CartesianLayerRangeProvider
import com.patrykandpatrick.vico.core.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.core.cartesian.data.lineSeries
import com.patrykandpatrick.vico.core.cartesian.layer.LineCartesianLayer
import com.patrykandpatrick.vico.core.common.Fill
import com.patrykandpatrick.vico.core.common.Position
import com.patrykandpatrick.vico.core.common.component.LineComponent
import com.patrykandpatrick.vico.core.common.component.TextComponent
import com.patrykandpatrick.vico.core.common.data.ExtraStore
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round

// ————————————————————————————————————————————————————————————————————————————
// ① 带来源的数据模型（纯逻辑 ⇒ 可 JVM 单测）
// ————————————————————————————————————————————————————————————————————————————

/**
 * **带来源的曲线点**（时间 + 值 + **它来自哪个来源**）。
 *
 * ## ⚠⚠ 为什么点要带来源（所有者 2026-11-19 裁定）
 *
 * 颜色 = **来源**（不是指标）⇒ 同一条心率曲线如果中途换了设备（手表 → 戒指），
 * 那两段是**两种来源** ⇒ 必须**画成两个颜色**、图例里**列两行**
 * ⇒ ⇒ 「曲线上的一个点」必须能回答「**这一段是哪来的**」。
 *
 * @property timestampMs 测量时刻（epoch 毫秒）。
 * @property value 数值；**null = 该时刻没有数据** ⇒ 线上**断开**（不连）。
 * @property sourceId 来源标识（wire 串；⚠ **数据层身份** ⇒ **一个字都不许改**
 *   —— channel 是「手机五条链不混算」的依据，`F-WEAR-25`）。
 *   ⚠ 颜色 / 图例**另算**一个**设备级 key**（见 [chartSourceColorKeyOf]）⇒ 同一台设备同色。
 * @property sourceName 来源名（设备自述名；null = 没有）。
 */
data class HealthChartSourcePoint(
    val timestampMs: Long,
    val value: Double?,
    val sourceId: String,
    val sourceName: String?,
)

/**
 * **一个来源在图上的样子**（= **一个颜色** + 若干段）。
 *
 * ## ⚠⚠ 「同源的所有段 = 一条线」的载体
 *
 * 缺测会把一条曲线切成好几段 ⇒ 段是**渲染单位**（每段一次 `series(...)`）；
 * 而**颜色是设备级的** ⇒ 同一台设备的所有段**共用同一个绘制实例**
 * ⇒ 「00:00 那段蓝、10:30 那段绿」这种怪现象**不可能再出现**。
 *
 * @property sourceId 来源标识（⚠ **数据层身份**；颜色按它折出的**设备级 key** 算 ⇒ 见 [chartSourceColorKeyOf]）。
 * @property sourceName 来源名（图例用；⚠ 图例上的**显示名**走 [wearSourceLabel]）。
 * @property series 该来源的各段（每段 ≥ [MIN_LINE_POINTS] 个点）。
 */
data class HealthChartSourceLine(
    val sourceId: String,
    val sourceName: String?,
    val series: List<HealthChartSeries>,
)

/**
 * **纯函数：一条样本 → 一个点**（`HealthSample` → 本组件的点类型）。
 *
 * ⚠ **没有值 ⇒ `value = null`**（null = 设备没上报这个量 ⇒ **不是 0**）。
 * ⚠ 时刻取 `measuredAtMs`（测量时刻），没有就退回 `receivedAtMs`（接收时刻）。
 */
fun HealthSample.toChartSourcePoint(): HealthChartSourcePoint =
    HealthChartSourcePoint(
        timestampMs = measuredAtMs ?: receivedAtMs,
        value = value,
        sourceId = sourceId,
        sourceName = sourceName,
    )

/**
 * **内部**：铺网格时的中间行（= 时刻 + 值 + 来源）。
 */
private data class Measured(
    val sourceId: String,
    val sourceName: String?,
    val atMs: Long,
    val value: Double,
)

/**
 * **纯函数：一批样本 → 铺到步长网格上的点**（**按来源各自铺**）。
 *
 * ## 口径（与 [chartRowsOf] + `buildChartSeries` **完全一致**）
 *
 * - **每步长一个点**；落在同一格里的样本 ⇒ **取最后一条**（后者更接近这一格的末端）；
 * - 没有样本的格子 ⇒ `value = null` ⇒ 曲线上是一段**断口**（一眼看得出「这里没测」）；
 * - ⚠ **按来源各自铺网格**（格子边界**对齐**：都以全局第一个点为起点）
 *   ⇒ 每个来源得到**一条自己的线**（没数据的格子对它来说是 null ⇒ 它自己断线）。
 *
 * @param samples 样本（**任意顺序**；内部会按测量时刻排序）。
 * @param stepMs 步长（毫秒）—— 应取自 [chartStepMsOf]。
 */
fun chartSourcePointsOf(
    samples: List<HealthSample>,
    stepMs: Long,
): List<HealthChartSourcePoint> {
    if (stepMs <= 0) return emptyList()
    val measured = samples.mapNotNull { sample ->
        val value = sample.value ?: return@mapNotNull null
        Measured(
            sourceId = sample.sourceId,
            sourceName = sample.sourceName,
            atMs = sample.measuredAtMs ?: sample.receivedAtMs,
            value = value,
        )
    }.sortedBy { it.atMs }
    if (measured.isEmpty()) return emptyList()
    val first = measured.first().atMs
    val last = measured.last().atMs
    val points = mutableListOf<HealthChartSourcePoint>()
    measured.groupBy { it.sourceId }.forEach { (sourceId, rows) ->
        var index = 0
        var cursor = first
        while (cursor <= last) {
            var value: Double? = null
            var sourceName = rows.first().sourceName
            while (index < rows.size && rows[index].atMs < cursor + stepMs) {
                value = rows[index].value
                sourceName = rows[index].sourceName
                index++
            }
            points += HealthChartSourcePoint(cursor, value, sourceId, sourceName)
            cursor += stepMs
        }
    }
    return points.sortedBy { it.timestampMs }
}

/**
 * **纯函数：可累加类 ⇒ 「当天累计」曲线点**（PRD `F-WEAR-44` ⑩ / ⑰）。
 *
 * ## ⚠⚠ 口径：**每个窗口选一行**（= 与 [dayTotalOf] **同一份**、**同一个顺序**）
 *
 * - ⚠⚠ **只认窗口行的增量**（原始行里是**会话累计值** ⇒ 参与求和就**完全错**）；
 * - ⚠⚠⚠ **参与的行 = [selectedWindowRowsOf]**（= 每个 `windowStartMs` 只留**最新落库**那条）
 *   ⇒ ⇒ ① **同一窗口不双倍**；② **换策略之前的旧来源行照常计入**（**不丢**）
 *   ⇒ ⇒ ③ 输出**时间升序**（= 累计的累加顺序）；
 * - ⚠ **值为 null / 非有限的行剔掉**（null = 设备没上报 ⇒ 不是 0）；
 * - ⚠ 求和顺序**钉死成时间升序**（浮点加法不满足结合律 ⇒ 顺序不能差）。
 *
 * ## ⚠⚠⚠ **唯一的一份实现**（oracle 复审 2026-11-20 · m3-1）
 *
 * ⚠⚠ 此前本函数与口径层的 `cumulativeChartSeriesOf` **各算一遍**
 * （同一份 [selectedWindowRowsOf]、同样的累加、同样的铺网格）⇒ **两份实现**
 * ⇒ ⇒ 将来任何一边改了 ⇒ 界面就会自相矛盾（且**单测测不出来**：两边各自都自洽）。
 * ⇒ ⇒ 现在**口径层直接复用本函数**（见 `cumulativeChartSeriesOf`）
 * ⇒ ⇒ **只有一份实现** ⇒ 累加顺序 / 铺网格口径**不可能**漂移。
 *
 * ## ⚠⚠⚠ 为什么这里**跨源累加**（PRD `F-WEAR-44` ⑰；所有者 2026-11-19 原话裁定）
 *
 * > 「**已经落盘的数据直接读取就行啊**，**按原来的数据来源画图表就行**，**都可以叫汇总**。」
 *
 * ⇒ ⇒ 此前本函数只算「**生效来源**」那批行（见 [effectiveSourceIdOf]）
 *   ⇒ ⇒ 用户把步数策略从「取中位数」改成「取最大值」后，**上午那些手表来源的行被整个丢掉**
 *   ⇒ ⇒ 曲线末点对不上「当天合计」（真机：合计 58 而不是 116）⇒ ⇒ **界面自相矛盾**。
 * ⇒ ⇒ **改口径**：参与的行 = **每个窗口选一行** ⇒ 上午的旧来源行**照常计入**
 *   ⇒ ⇒ **曲线末点 = 当天合计**（**逐位相等** ⇒ 界面内部自洽）。
 *
 * ⚠⚠ **只有这一处跨源累加**：其余「不跨源聚合」的口径（详情页分组统计等）**一个字都不许动**。
 *
 * ## ⚠⚠ 曲线**仍是一条**，但**每一点带着它那一段的来源**
 *
 * ⇒ ⇒ 画布层按「**来源切换处切段、每段用该来源色**」画（见 [gridOf] + [chartSourceLinesOf]）
 * ⇒ ⇒ 视觉上 = 「**一条累计曲线，在来源切换处变色**」⇒ 图例里**两个来源都在**。
 * ⚠⚠ **切段处没有连线**（前段止于自己的最后一点、后段起于自己的第一点）
 *   ⇒ ⚠ 两段在 x 上**相邻**（前一格 = A、后一格 = B），但 y 从 v1 **跳**到 v2
 *   ⇒ ⇒ 用户看到的是「**曲线突然往上跳了一截**」（**竖直断层**）
 *   ⇒ ⚠⚠ **不是**「横向缺口」—— 源切换点在两段**之间** ⇒ 谁在前、谁在后由**落库顺序**决定
 *   ⇒ ⇒ **这是允许的**（PRD ⑰ 原话就是「切段」）
 *   ⇒ ⚠ **不许**为了「连上」而复制端点（那会造出库里没有的点）。
 *
 * ## ⚠ **率值类不走这里**
 *
 * 心率 / 血氧每个来源各画一条**窗口均值**线（**不涉及求和** ⇒ 没有跨源问题）
 * ⇒ 照旧（见 [chartSourcePointsOf]）。
 */
fun chartSourceCumulativePointsOf(
    samples: List<HealthSample>,
    stepMs: Long,
): List<HealthChartSourcePoint> {
    if (stepMs <= 0) return emptyList()
    // ⚠⚠⚠ **参与的行 = 「每个窗口选一行」**（PRD `F-WEAR-44` ⑰；口径的唯一出处 = [selectedWindowRowsOf]）
    //   ⇒ ① 同一窗口**不双倍**（最新落库那条赢）；
    //   ⇒ ② **换策略之前的旧来源行照常计入**（**不丢** ⇒ 真机步数回到 116 而不是 58）；
    //   ⇒ ③ 输出的顺序 = **时间升序** ⇒ 累加顺序与 [dayTotalOf] **完全一致**。
    val rows = selectedWindowRowsOf(samples)
    // ⚠ 一个可用的窗口行都没有 ⇒ 没有可累加的曲线（**不画**；宁可空白也不画一个错的）
    if (rows.isEmpty()) return emptyList()
    // ⚠⚠ 累计和的**加法顺序**与 [dayTotalOf] 完全一致
    //   （同一批行、同样的时间升序、同样的「从 0.0 起逐个 +=」）
    //   ⇒ 曲线末点与「当天合计」**逐位相等**（浮点加法不满足结合律 ⇒ 顺序不能差）
    var running = 0.0
    val measured = rows.map { row ->
        running += row.delta
        Measured(row.sourceId, row.sourceName, row.atMs, running)
    }
    // ⚠ 网格边界 = **被选中那些行**的首末点（只有一条累计曲线 ⇒ 不存在「各来源对齐」的问题）
    val first = measured.first().atMs
    val last = measured.last().atMs
    // ⚠⚠ **每个格子带着「它实际取到的那一行」的来源**（见 [gridOf]）
    //   ⇒ ⇒ 来源切换处 ⇒ 下一格换来源 ⇒ [chartSourceLinesOf] 自然切成两段 ⇒ 两段两色
    return gridOf(measured, stepMs, first, last).sortedBy { it.timestampMs }
}

/**
 * 把「(时刻, 值, 来源)」序列铺到**步长网格**上（没有样本的格子 ⇒ `value = null` ⇒ 断线）。
 *
 * ⚠ 与既有 `buildGridSeries` **同一套口径**（同一格取最后一条 ⇒ 界面与库里同一份数）。
 *
 * ## ⚠⚠⚠ **每个格子的来源 = 「这一格实际取到的那一行」的来源**（不再是常量）
 *
 * ⚠⚠ 旧实现把 `sourceId` 写死成 `measured.first().sourceId`（**整条曲线一个来源**）
 * ⇒ ⇒ **来源切换处不会变色**（PRD `F-WEAR-44` ⑰ 画布层要求）。
 *
 * ⇒ ⇒ 现在改成「**跟着那一行走**」：
 *
 * - 一格里落了行 ⇒ 取**最后一条**（与值同一套口径）⇒ **来源也取它那一条**；
 * - ⚠⚠ **空格子（没有行落进来）⇒ 沿用上一格的来源**
 *   —— ⚠ **不许**算到别的来源头上：那个来源的两段会被「连起来」
 *   ⇒ ⇒ 等于把**缺测处插值**了（既有红线：缺测绝不插值）。
 *
 * @param measured 该来源的 (时刻, 值) 序列（**时间升序**；每行带着**自己的来源**）。
 * @param stepMs 步长。
 * @param firstMs 网格左界（**全局**第一个点 ⇒ 各来源对齐）。
 * @param lastMs 网格右界（**全局**最后一个点）。
 */
private fun gridOf(
    measured: List<Measured>,
    stepMs: Long,
    firstMs: Long,
    lastMs: Long,
): List<HealthChartSourcePoint> {
    if (stepMs <= 0 || measured.isEmpty()) return emptyList()
    val points = mutableListOf<HealthChartSourcePoint>()
    var index = 0
    var cursor = firstMs
    // ⚠⚠⚠ **来源跟着「这一格实际取到的那一行」走**（⚠ **不再写死成第一行的来源**）
    //   ⇒ 来源切换处 ⇒ 下一格换来源 ⇒ 画布层切段、每段用它那段的来源色（PRD `F-WEAR-44` ⑰）
    // ⚠ 起点 = 第一行的来源（第一格**必定**落到第一行 ⇒ 下面立刻就会被覆盖成它自己的）
    var sourceId = measured.first().sourceId
    var sourceName = measured.first().sourceName
    while (cursor <= lastMs) {
        var value: Double? = null
        while (index < measured.size && measured[index].atMs < cursor + stepMs) {
            value = measured[index].value
            // ⚠⚠⚠ **来源跟值一起换**（值取「最后一条」⇒ 来源也取「最后一条」那一条）
            sourceId = measured[index].sourceId
            sourceName = measured[index].sourceName
            index++
        }
        // ⚠ 空格子（没有行落进来）⇒ **沿用上一格的来源**（缺测处必须断线 ⇒ 不许跨来源连起来）
        points += HealthChartSourcePoint(cursor, value, sourceId, sourceName)
        cursor += stepMs
    }
    return points
}

/**
 * **纯函数：点 → 按来源分组的线段**（切段 + 裁剪到域内）。
 *
 * ## ⚠⚠ 切段的两个「断口」
 *
 * 1. **缺测**（`value == null`）⇒ 断口（那段时间没测 ⇒ **绝不插值**、绝不连成直线）；
 * 2. **来源变了** ⇒ 断口（两种来源 ⇒ 两种颜色 ⇒ 不许连成一条线）。
 *
 * ⇒ 得到的每一段**只属于一个来源**；同一来源的所有段**归到同一条线**（= 同一个颜色）。
 *
 * ## ⚠⚠⚠ 「**只贡献 1 个点**」的末位来源：豁免「单点段」规则（oracle 复审 2026-11-20 · M1）
 *
 * ⚠⚠ **问题**：
 * - ⚠ **一个点画不出线**（Vico 2.1.4 的硬事实）⇒ **单点段照旧要丢**
 *   （[MIN_LINE_POINTS] 的全局语义**一个字都不许改** ⇒ 一个点画不出线）；
 * - ⚠⚠ 但 PRD `F-WEAR-44` ⑰ 的典型用法就是「**换策略**」⇒ **新来源只覆盖换策略之后的那几个窗口**
 *   ⇒ 若新来源当天**只有 1 个窗口** ⇒ 它**整段消失**（图上无、**图例里也无**）
 *   ⇒ ⇒ 若它拥有**最后一个窗口** ⇒ **可见曲线末点 ≠ 当天合计** ⇒ 界面自相矛盾。
 *
 * ⇒ ⇒ **豁免**：**拥有「全局最后一个非空点」**、且**整段只贡献这 1 个点**的那个来源
 *   ⇒ 它的那个单点段**保留** ⇒ ⇒ **图例会列出这个来源**、**曲线末点 = 当天合计**。
 *
 * ⚠⚠⚠ **残留限制**（别误解成「那个点被画出来了」）：
 * - ⚠ **一个点画不出线**（Vico 2.1.4 的硬事实）⇒ 那个单点**不会被描出来**
 *   （⚠ **不许**为此单独加「画点」的机制 ⇒ 那是另一套机制）；
 * - ⇒ ⇒ 豁免带来的是：**图例里出现这个来源**、**模型末点 = 合计**
 *   （⇒ y 轴上界 = 合计、横轴右端 = 最后一个窗口）；
 * - ⇒ ⚠ 画出来的那条线**仍止于上一段的末点**（= 累计值比合计少那个来源的增量）。
 *
 * ⚠ **豁免的范围**（不许放宽）：
 * - ⚠ **只认「整段只贡献 1 个点」的来源** ⇒ 贡献多个点、但彼此孤立的来源
 *   ⇒ 那些单点段**照旧被丢**（Vico 画不出线 ⇒ 没有别的办法）；
 * - ⚠ **别的来源的单点段一律照丢**（⇒ [MIN_LINE_POINTS] 的语义**没被改松**）；
 * - ⚠ **率值类不开这个豁免**（心率 / 血氧**没有「当天合计」**这个数 ⇒ 不需要
 *   ⇒ 也不该把一个画不出来的来源塞进图例）⇒ 只有**累计口径**才开（见 [buildChartSourceLines]）。
 *
 * @param points 带来源的点。
 * @param domainStartMs 域的左端。
 * @param domainEndMs 域的右端。
 * @param exemptLastSinglePointSource ⚠ **是否**豁免「只贡献 1 个点」的末位来源
 *   （⚠ **只有累计口径才开** = 那里才有「界面层合计 = 曲线末点」这个不变式）。
 * @return 每个来源一条线（顺序 = 该来源**第一次出现**的先后）。
 */
fun chartSourceLinesOf(
    points: List<HealthChartSourcePoint>,
    domainStartMs: Long,
    domainEndMs: Long,
    exemptLastSinglePointSource: Boolean = false,
): List<HealthChartSourceLine> {
    // ⚠ 域不合法（右端不晚于左端）⇒ 没有可画的东西 ⇒ 空（**不抛异常**）
    if (domainEndMs <= domainStartMs) return emptyList()
    // ⚠ 裁剪到域内（域外的时间**不许**出现在曲线上）
    val inside = points.filter { it.timestampMs in domainStartMs..domainEndMs }
    // ⚠⚠⚠ **全局最后一个非空点**（= 界面上那个「曲线末点」；累计口径下 = 「当天合计」那个点）
    val lastNonNull = inside.filter { it.value != null }.maxByOrNull { it.timestampMs }
    // ⚠⚠⚠ **豁免对象**：拥有那个末位点的来源，**且整段只贡献这 1 个点**
    //   ⚠ 两个条件**都要**：
    //   ① 它拥有「全局最后一个非空点」（⇒ 豁免它 ⇒ 末点 = 合计）；
    //   ② 它**只贡献这 1 个点**（⇒ 「只贡献 1 个窗口的来源」才豁免
    //      ⇒ 贡献多个点但彼此孤立的来源**照旧被丢** ⇒ [MIN_LINE_POINTS] 的语义**没被改松**）。
    val exemptSourceId = lastNonNull
        ?.sourceId
        ?.takeIf { sourceId ->
            exemptLastSinglePointSource &&
                inside.count { it.sourceId == sourceId && it.value != null } == 1
        }
    val result = mutableListOf<HealthChartSourceLine>()
    // ⚠⚠⚠ **按来源分组**（每个来源**自己**切段）
    //   ⇒ 两个来源**不会互相打断**（否则 A、B 交替出现时每段都只剩一个点 ⇒ 图全没了）
    inside.groupBy { it.sourceId }.forEach { (sourceId, sourcePoints) ->
        val ordered = sourcePoints.sortedBy { it.timestampMs }
        // ⚠ 切成「连续有值」的段（**缺测处断开**）
        val runs = mutableListOf<MutableList<HealthChartSourcePoint>>()
        var current: MutableList<HealthChartSourcePoint>? = null
        for (point in ordered) {
            if (point.value == null) {
                // ⚠⚠ 缺测 ⇒ **断开当前段**（**不许**把缺口两边的点连起来 ⇒ 那等于编数据）
                current = null
                continue
            }
            if (current == null) {
                current = mutableListOf()
                runs += current
            }
            current += point
        }
        // ⚠⚠ **一个点画不出线**（Vico 2.1.4 的硬事实）⇒ 单点段丢掉
        //   ⚠⚠⚠ **唯一的例外** = 「只贡献 1 个点」的末位来源（见 KDoc 的 M1 豁免）
        //     ⇒ 保留它那个单点段 ⇒ 图例里能列出它、曲线末点 = 当天合计
        val series = runs.filter { run ->
            run.size >= MIN_LINE_POINTS ||
                (exemptSourceId != null && sourceId == exemptSourceId && run.size == 1)
        }.map { run ->
            HealthChartSeries(
                xs = run.map { it.timestampMs.toDouble() },
                // ⚠ 段内**没有 null**（缺测已被切走）⇒ 这里只是防御性兜底
                ys = run.map { it.value ?: 0.0 },
            )
        }
        if (series.isEmpty()) return@forEach
        result += HealthChartSourceLine(
            sourceId = sourceId,
            sourceName = ordered.firstOrNull { it.value != null }?.sourceName,
            series = series,
        )
    }
    return result
}

/**
 * **纯函数：样本 → 按来源分组的线**（**一站式**；按指标分口径）。
 *
 * - **可累加类**（步数 / 活动距离 / 活动卡路里）⇒ **当天累计**（⚠ **每个窗口选一行**；
 *   ⇒ 末点 = 行上那个「当天合计」）；
 * - **率值类**（心率 / 血氧 / 体温 / 压力）⇒ **窗口均值曲线**（不累计）。
 *
 * ⚠ 率值类走 [chartRowsOf]（= PRD `F-WEAR-44` ⑨「有窗口行 ⇒ 只用窗口行」）。
 *
 * ## ⚠⚠ 可累加类：**一条累计曲线，来源切换处切段**（PRD `F-WEAR-44` ⑰）
 *
 * ⚠⚠ **参与的行 = 每个窗口选一行**（[selectedWindowRowsOf]）⇒ **跨源累加**
 *   ⇒ ⇒ 曲线末点 = 「当天合计」（**逐位相等** ⇒ 界面自洽）。
 * ⇒ ⇒ 但**每一点带着它那一段的来源** ⇒ [chartSourceLinesOf] 按 `sourceId` 分组
 *   ⇒ ⇒ **同一来源的所有段 = 一条线（一个颜色）**、**不同来源 = 不同线（不同颜色）**
 *   ⇒ ⇒ 视觉上 = 「**一条累计曲线，在来源切换处切段、每段用该来源色**」
 *   ⇒ ⇒ **图例里两个来源都在**（[chartLegendLinesOf] 从这些线派生 ⇒ 自动就有）。
 * ⇒ 率值类**照旧**每个来源各画一条（**不涉及求和** ⇒ 没有跨源问题）。
 *
 * ## ⚠⚠⚠ 累计口径：**豁免「只贡献 1 个点」的末位来源**（oracle 复审 2026-11-20 · M1）
 *
 * ⚠ 换策略（PRD ⑰ 的典型用法）⇒ 新来源常常**只覆盖换策略之后的那几个窗口**
 * ⇒ 若它当天**只有 1 个窗口** ⇒ 它**整段消失**（图上没有、图例里也没有）
 * ⇒ ⇒ 若它拥有**最后一个窗口** ⇒ **可见曲线末点 ≠ 当天合计** ⇒ 界面自相矛盾。
 * ⇒ ⇒ 累计口径下**开这个豁免**（见 [chartSourceLinesOf] 的 `exemptLastSinglePointSource`）
 *   ⇒ ⇒ **图例里两个来源都在**、**可见末点 = 当天合计**。
 * ⚠ **率值类不开**（心率 / 血氧没有「当天合计」⇒ 不需要 ⇒ 也不该塞一个画不出来的来源进图例）。
 *
 * @param samples 该指标那天的全部样本。
 * @param metric 该指标（决定走哪条口径）。
 * @param stepMs 步长（毫秒）—— 应取自 [chartStepMsOf]。
 *   ⚠⚠ **必须与喂进 [chartSourceCumulativePointsOf] 的是同一个步长**
 *   （本函数**原样透传** ⇒ 网格不会错位）。
 * @param domainStartMs 域的左端。
 * @param domainEndMs 域的右端。
 */
fun buildChartSourceLines(
    samples: List<HealthSample>,
    metric: MetricClass,
    stepMs: Long,
    domainStartMs: Long,
    domainEndMs: Long,
): List<HealthChartSourceLine> {
    val points = if (metric.isCumulative) {
        chartSourceCumulativePointsOf(samples, stepMs)
    } else {
        chartSourcePointsOf(chartRowsOf(samples, stepMs), stepMs)
    }
    // ⚠⚠⚠ **只有累计口径**才豁免「只贡献 1 个点」的末位来源
    //   （那里才有「界面层合计 = 曲线末点」这个不变式 ⇒ 率值类不需要、也不该豁免）
    return chartSourceLinesOf(
        points = points,
        domainStartMs = domainStartMs,
        domainEndMs = domainEndMs,
        exemptLastSinglePointSource = metric.isCumulative,
    )
}

// ————————————————————————————————————————————————————————————————————————————
// ② 颜色：来源 → 设备级 key → 稳定哈希 → 调色板
// ————————————————————————————————————————————————————————————————————————————

/**
 * **纯函数：来源标识 → 稳定哈希**（FNV-1a 32 位）。
 *
 * ## ⚠⚠ 为什么**不用** `String.hashCode()`
 *
 * - `hashCode()` 是**实现细节**（JVM 规范只规定了「同样的字符串 ⇒ 同样的 hash」，
 *   **没规定不同 JVM / 不同版本必须给同一个值**）⇒ 换台设备、换个运行时 ⇒ **颜色就变了**
 *   ⇒ 「同一个来源在不同设备上是不同颜色」⇒ 用户看着像**两种数据**；
 * - `hashCode()` 的分布也不保证 ⇒ 相邻的 `sourceId` 可能挤到同一个颜色。
 *
 * ⇒ ⇒ **自己算 FNV-1a**（公开算法、分布均匀、**跨设备跨版本恒定**）。
 *
 * @param colorKey **设备级颜色 key**（见 [chartSourceColorKeyOf]；也可直接传原始串）。
 * @return 32 位哈希（可为负 ⇒ 取调色板下标时先 `and 0x7FFFFFFF`）。
 */
fun chartSourceHashOf(colorKey: String): Int {
    var hash = -0x7EE3623B // FNV-1a 32 位 offset basis（= 2166136261）
    for (ch in colorKey) {
        hash = hash xor ch.code
        hash *= 0x01000193 // FNV-1a 32 位 prime（= 16777619）
    }
    return hash
}

/**
 * **纯函数：颜色 key → 调色板下标**（⚠ 吃的是**设备级颜色 key**，不是完整 sourceId）。
 *
 * ⚠ 同一台设备在**所有指标图**里**必须是同一个颜色**
 * ⇒ 用户看一眼颜色就知道「这是同一台设备」⇒ 不用读图例。
 *
 * @param colorKey **设备级颜色 key**（[chartSourceColorKeyOf] 的产物）。
 * @param paletteSize 调色板长度（≤ 0 ⇒ 0）。
 */
fun chartColorIndexOf(colorKey: String, paletteSize: Int): Int {
    if (paletteSize <= 0) return 0
    return (chartSourceHashOf(colorKey) and 0x7FFFFFFF) % paletteSize
}

/**
 * **纯函数：来源标识 → 设备级「颜色 key」**（= wire 串的**前三段**）。
 *
 * ## ⚠⚠ 为什么颜色要按「**设备级**」而不是按「来源级」（所有者 2026-11-19 真机截图反馈）
 *
 * 来源 wire 串 = `KIND|vendorId|deviceId|channel` ⇒ **第 4 段是 channel**
 * ⇒ **同一台手表**的心率 / 血氧 / 步数 / 距离是**四个不同的 sourceId**
 * ⇒ 按 sourceId 上色 ⇒ **4 种颜色 + 4 个同名图例条目**（真机截图里三个条目名字一模一样）
 * ⇒ 用户根本分不出区别 ⇒ **图例还挤成一团**（真机截图：文字竖排 + 被截断）。
 *
 * ⇒ ⇒ **颜色 key 与图例条目都改成「设备级身份」** = wire 串的**前三段**（**去掉 channel**）
 * ⇒ ⇒ **同一台设备 = 同一个颜色 = 一个图例条目**（名字取**第一个出现**的那条）。
 *
 * ## ⚠⚠ 为什么**只改颜色 / 图例**，数据层的来源身份**一个字都不改**
 *
 * channel 是「**手机五条链不混算**」的依据（`F-WEAR-25`）⇒ 数据层的 `sourceId` 必须保持原样
 * ⇒ ⇒ 这里只是**另算一个 key**（颜色 / 图例用）⇒ **数据口径完全不受影响**。
 *
 * ## ⚠ 解析失败 ⇒ **原样返回**（绝不崩）
 *
 * 段数不对（不是 wire 串）⇒ 返回**原串** ⇒ 它自己一个颜色 ⇒ 不会把两类东西混成一个。
 *
 * @param sourceId 来源标识（wire 串）。
 * @return 设备级颜色 key（前三段）；⚠ **解析失败 ⇒ 原样返回**。
 */
fun chartSourceColorKeyOf(sourceId: String): String {
    val parts = sourceId.split(WIRE_SEPARATOR)
    // ⚠ 段数不对 ⇒ 不是 wire 串 ⇒ **原样返回**（不崩、也不瞎猜）
    if (parts.size != WIRE_PART_COUNT) return sourceId
    // ⚠⚠ **前三段** = `KIND|vendorId|deviceId`（去掉 channel ⇒ 设备级）
    //   ⇒ 手表的 4 个 channel 归并成同一个 key；手机的 5 条链也归并成同一个 key
    return parts.take(DEVICE_LEVEL_PART_COUNT).joinToString(WIRE_SEPARATOR)
}

/**
 * **纯函数：来源标识 → 调色板下标**（= **先折成设备级颜色 key**，再取下标）。
 *
 * ⚠⚠ 这是**「单个来源」的哈希下标**（⚠ **不避撞** ⇒ 两个来源仍可能撞到同一格）
 * ⇒ ⇒ **页面上必须走 [chartColorAssignmentsOf]**（在「该页出现的来源集合」上统一分配）
 * ⇒ ⇒ 本函数只作为**回退**（页级分配表里没有这个 key 时）。
 *
 * @param sourceId 来源标识（wire 串）。
 * @param paletteSize 调色板长度（≤ 0 ⇒ 0）。
 */
fun chartSourceColorIndexOf(sourceId: String, paletteSize: Int): Int =
    chartColorIndexOf(chartSourceColorKeyOf(sourceId), paletteSize)

/**
 * **纯函数：一组设备级颜色 key → 颜色下标分配**（⚠ **互不相同** + **完全确定**）。
 *
 * ## ⚠⚠ 为什么需要它（所有者 2026-11-19 真机反馈：「手表」与「汇总」**同色**）
 *
 * 颜色下标 = `哈希 % 调色板长度` ⇒ 调色板只有 4 色 ⇒ **两个来源有 1/4 的概率落到同一格**
 * ⇒ 真机上「HUAWEI WATCH」（手表）与「汇总（中位数）」（融合源 `FUSED|fused||median`）
 * **正好撞上** ⇒ 图例里两个色块**一模一样** ⇒ 用户根本分不出哪条线是谁的。
 *
 * ⇒ ⇒ **在「该页出现的来源集合」上统一分配**（⚠⚠ **不是各指标各算各的**——
 * 各算各的话还是可能撞 ⇒ 撞的还是那两个）⇒ ⇒ 同一组来源 ⇒ **同一份分配**
 * ⇒ ⇒ **跨天 / 跨页一致**（用户不用重新记「哪个来源是哪个颜色」）。
 *
 * ## ⚠⚠ 避撞规则（**必须确定性**）
 *
 * 1. 每个 key 先占自己的「哈希槽」= `哈希 % 调色板长度`；
 * 2. ⚠ **按哈希升序处理** ⇒ **哈希小的那个先占** ⇒ 撞车时**它保留原槽**；
 * 3. 另一个**顺延到下一个空槽**（循环找）⇒ **两个来源不再同色**。
 *
 * ⚠ **与输入顺序无关**（内部按哈希排序）⇒ 同一组来源 ⇒ **永远同一份分配**。
 *
 * ## ⚠⚠ 代价：某个来源的下标**可能随集合变化**（避撞的必然代价）
 *
 * 集合里多了一个哈希更小的来源 ⇒ 它的槽被占 ⇒ 本来源顺延到别的槽
 * ⇒ ⚠ **同一个 key 在不同集合里可能拿到不同下标**
 * ⇒ 但 ⚠ **同一页内必须自洽**（图例与所有图表**共用同一份表** ⇒ 颜色必然对得上）。
 *
 * @param colorKeys 该页出现的**设备级**颜色 key（见 [chartSourceColorKeyOf]；⚠ 重复的会先去重）。
 * @param paletteSize 调色板长度（≤ 0 ⇒ 空表 ⇒ 调用方回退到「哈希下标」）。
 * @return key → 颜色下标；⚠ 来源数 ≤ 调色板长度时**互不相同**。
 */
fun chartColorAssignmentsOf(colorKeys: List<String>, paletteSize: Int): Map<String, Int> {
    // ⚠ 调色板为空 ⇒ 没有颜色可分 ⇒ 空表（调用方会回退到「哈希下标」⇒ 不崩）
    if (paletteSize <= 0) return emptyMap()
    // ⚠⚠ **去重**（同一台设备的多个 channel ⇒ 同一个设备级 key ⇒ 只占一个槽）
    //   ⚠ **保留首次出现的顺序** ⇒ 返回的表按输入顺序 ⇒ 读起来稳定
    val unique = colorKeys.distinct()
    if (unique.isEmpty()) return emptyMap()
    // ⚠⚠⚠ **按「哈希升序」处理** ⇒ 哈希小的那个**先占槽**（= 撞车时**保留原槽**）
    //   ⚠ 同哈希 ⇒ 再按 key 字典序 ⇒ **完全确定**（同一组输入 ⇒ 永远同一份结果）
    val ordered = unique.sortedWith(
        compareBy({ chartSourceHashOf(it) and 0x7FFFFFFF }, { it }),
    )
    val taken = BooleanArray(paletteSize)
    val slots = HashMap<String, Int>(unique.size)
    ordered.forEach { key ->
        val base = (chartSourceHashOf(key) and 0x7FFFFFFF) % paletteSize
        var slot = base
        if (taken[slot]) {
            // ⚠⚠⚠ **顺延到下一个空槽**（循环找）⇒ 两个来源**不再同色**
            //   ⚠ 调色板**全满**时 ⇒ 转一圈回到原槽（⚠ 无从避免 ⇒ 保留原槽）
            var probe = (base + 1) % paletteSize
            while (taken[probe] && probe != base) {
                probe = (probe + 1) % paletteSize
            }
            slot = probe
        }
        taken[slot] = true
        slots[key] = slot
    }
    // ⚠ 按**输入顺序**返回（内容与顺序无关 ⇒ 见 KDoc 的「确定性」）
    return unique.associateWith { slots.getValue(it) }
}

/**
 * **纯函数：来源标识 → 颜色下标**（⚠ **优先用页级分配表**，缺项才回退到哈希下标）。
 *
 * ⚠⚠ 为什么要有这层「先查表」：**图例与所有图表必须拿到同一个下标**
 * ⇒ ⇒ 页面上算**一份** [chartColorAssignmentsOf] ⇒ 往下传 ⇒ 两边都用它。
 *
 * @param sourceId 来源标识（wire 串；⚠ 内部折成**设备级 key**再查表）。
 * @param assignments 页级颜色分配表（key = 设备级颜色 key）。
 * @param paletteSize 调色板长度（⚠ 回退到哈希下标时用）。
 */
fun chartColorIndexFor(
    sourceId: String,
    assignments: Map<String, Int>,
    paletteSize: Int,
): Int {
    val colorKey = chartSourceColorKeyOf(sourceId)
    assignments[colorKey]?.let { return it }
    // ⚠ 表里没有（调用方没给 / 集合变了）⇒ 回退到「哈希下标」⇒ 不崩、也不错得很离谱
    return chartColorIndexOf(colorKey, paletteSize)
}

// ————————————————————————————————————————————————————————————————————————————
// ③ 横轴域（当天 00:00 → 当前时刻）—— ⚠ 现在只用来**裁剪**，不再把横轴钉在上面
// ————————————————————————————————————————————————————————————————————————————

/**
 * **指标曲线的「域」**（= **裁剪范围**；epoch 毫秒）。
 *
 * ## ⚠⚠ 域现在**只用来裁剪**，不再把横轴钉在上面（所有者 2026-11-19 真机截图反馈）
 *
 * 以前横轴**钉死**在「当天 00:00 → 当前时刻」⇒ 真机截图上横轴铺满整天（00:00→24:00）
 * ⇒ 数据被挤在右边 ⇒ 用户要**滑动 / 找**才看得到数据。
 *
 * ⇒ ⇒ 现在**横轴收缩到数据自身的范围**（见 [chartRangeProviderOf]）⇒ 数据**铺满整张图**
 * ⇒ ⇒ 域**只剩一个作用**：**裁剪**（域外的时间点**不许**进曲线 ⇒ 只画选中那一天）。
 *
 * @property startMs 域的左端（**当天 00:00:00.000**，本地时区）。
 * @property endMs 域的右端（当天 = **当前时刻**；历史天 = **当天 23:59:59.999**）。
 */
data class HealthChartDomain(
    val startMs: Long,
    val endMs: Long,
)

/**
 * **算出某一天的横轴域**（纯逻辑 ⇒ 可 JVM 单测）。
 *
 * ## ⚠ 语义细则（所有者 2026-11-19 裁定）
 *
 * - **当天（今天）** ⇒ 终点 = **当前时刻**（`nowMs`）；
 * - **历史天**（昨天 / 11 月 15 日 / …）⇒ 终点 = **那天 23:59:59.999**
 *   ⚠ **不是「现在」**！否则历史天的图会**永远缺一截**（右端一直停在「现在」，
 *   而那天早就过去了 ⇒ 那天 23:00~24:00 的数据永远画不出来）。
 * - 起点 = 该天 **00:00:00.000**（本地时区）。
 *
 * @param day 要看的那一天。
 * @param nowMs 「现在」（epoch 毫秒）—— ⚠ **由调用方取一次并复用**
 *   （每次重组都取 ⇒ 图会**每帧抖**）。
 * @param zone 时区（默认系统时区；表侧时钟已与墙钟对齐）。
 */
fun chartDomainOf(
    day: LocalDate,
    nowMs: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
): HealthChartDomain {
    val startMs = day.atStartOfDay(zone).toInstant().toEpochMilli()
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val endMs = if (day == today) {
        // ⚠ 当天 ⇒ 右端就是**此刻**
        nowMs
    } else {
        // ⚠ 历史天 ⇒ 右端是**那天结束的那一刻**（含当天最后一毫秒）
        //   ⚠⚠ `atTime(h, m, s, nano)` 的第 4 个参数是**纳秒** ⇒ 999 毫秒 = 999_000_000 纳秒
        day.atTime(23, 59, 59, 999_000_000).atZone(zone).toInstant().toEpochMilli()
    }
    return HealthChartDomain(startMs = startMs, endMs = endMs)
}

/**
 * **造出 range provider**：横轴 = **数据自身的范围**（不再钉在域上）+ y 轴**基线钉 0**。
 *
 * ## ⚠⚠ 为什么**不再把横轴钉在域上**（所有者 2026-11-19 真机截图反馈）
 *
 * 真机截图：横轴**铺满整天**（00:00→24:00）⇒ 数据被挤在右边 ⇒ 用户要**滑动 / 找**才能看到数据
 * ⇒ ⇒ 用户要的是「**x 轴收缩到数据范围**、数据**铺满整张图**」⇒ **不用滑动就能看全**。
 *
 * ## ⚠⚠ `javap` 实测（Vico 2.1.4，`core-2.1.4.aar`）：provider 的两个 double 是**模型自己的范围**
 *
 * `LineCartesianLayer.updateChartRanges` 的字节码是
 *
 * ```
 * ranges.tryUpdate(
 *   rangeProvider.getMinX(model.minX, model.maxX, model.extraStore),
 *   rangeProvider.getMaxX(model.minX, model.maxX, model.extraStore),
 *   rangeProvider.getMinY(model.minY, model.maxY, model.extraStore),
 *   rangeProvider.getMaxY(model.minY, model.maxY, model.extraStore),
 *   verticalAxisPosition,
 * )
 * ```
 *
 * ⇒ **那两个 double = 模型自己的 minX / maxX** ⇒ **必须原样透传**（**不能**当成「固定值」）
 * ⇒ ⇒ 本 provider 的 `getMinX` / `getMaxX` = **原样返回收到的 minX / maxX**
 * ⇒ ⇒ 横轴 = **数据自身的范围**（Vico 默认语义）⇒ 数据铺满整张图。
 *
 * ⚠⚠ Vico 自带的 `fixed(minX = …, maxX = …)` 会把 x **钉死** ⇒ 做不到
 * 「**x 透传 + y 下界钉 0**」这个组合 ⇒ ⇒ **自己实现** [CartesianLayerRangeProvider]
 * （它是 **interface**，四个方法都要实现）。
 * ⇒ ⚠ 其它三个策略（`FALLBACK` / `EXCLUSIVE` / `PER_DEVICE`）**完全不受影响**（本函数不碰它们）。
 *
 * ## ⚠ y 轴：**基线钉在 0**，上界**跟着模型**
 *
 * - `getMinY` = `0.0` ⇒ y 轴从 0 起 ⇒ **面积填充有底**（底 = x 轴那条线）
 *   ⚠⚠ **不许**改成模型自己的 minY（那会让面积**没有底**）
 *   （Vico 的默认实现是 `minY.coerceAtMost(0.0)` ⇒ 也会含 0；
 *   但这里**显式钉死** ⇒ 不依赖库的内部实现 ⇒ 换版本也不会变）；
 * - `getMaxY` = **模型自己的 maxY**（= 自动上界；⚠ 全 0 时给 `1.0`
 *   ⇒ 避免 y 范围退化成 `[0, 0]` ⇒ 除零 ⇒ 图画不出来）。
 *
 * @param domainStartMs 域的左端（⚠ **只作兜底**：模型范围不可用（NaN）时用它）。
 * @param domainEndMs 域的右端（⚠ 同上）。
 */
fun chartRangeProviderOf(
    domainStartMs: Long,
    domainEndMs: Long,
): CartesianLayerRangeProvider = ChartDataRangeProvider(domainStartMs, domainEndMs)

/**
 * **内部**：横轴 = **数据自身的范围** + y 轴**基线钉 0** 的 range provider。
 *
 * ⚠⚠ 四个方法**全部自己实现**（Vico 的 [CartesianLayerRangeProvider] 是 interface
 * ⇒ `javap` 实测四个都是 abstract：`getMinX` / `getMaxX` / `getMinY` / `getMaxY`）。
 *
 * @property domainStartMs 域的左端（**兜底**用）。
 * @property domainEndMs 域的右端（**兜底**用）。
 */
private class ChartDataRangeProvider(
    private val domainStartMs: Long,
    private val domainEndMs: Long,
) : CartesianLayerRangeProvider {
    // ⚠⚠ **原样透传**模型自己的 minX（= 数据的最左点）⇒ 横轴收缩到数据范围
    override fun getMinX(minX: Double, maxX: Double, extraStore: ExtraStore): Double =
        if (minX.isFinite()) minX else domainStartMs.toDouble()

    // ⚠⚠ **原样透传**模型自己的 maxX（= 数据的最右点）⇒ 横轴收缩到数据范围
    override fun getMaxX(minX: Double, maxX: Double, extraStore: ExtraStore): Double =
        if (maxX.isFinite()) maxX else domainEndMs.toDouble()

    // ⚠⚠ **y 轴基线钉 0** ⇒ 面积填充**有底**（= x 轴那条线）
    override fun getMinY(minY: Double, maxY: Double, extraStore: ExtraStore): Double = 0.0

    // ⚠ 上界 = **模型自己的 maxY**（= 自动上界）
    //   ⚠ 全 0 / 不可用 ⇒ 给 1.0 ⇒ 避免 y 范围退化成 [0, 0] ⇒ 除零 ⇒ 图画不出来
    //   （与 Vico 的 auto 语义一致；`javap` 实测 `DefaultImpls.getMaxY`）
    override fun getMaxY(minY: Double, maxY: Double, extraStore: ExtraStore): Double =
        if (maxY.isFinite() && maxY > 0.0) maxY else 1.0
}

// ————————————————————————————————————————————————————————————————————————————
// ④ 视口：一屏看不看得全（Vico 2.1.4 的布局算式 ⇒ 纯逻辑 ⇒ 可 JVM 单测）
// ————————————————————————————————————————————————————————————————————————————

/**
 * **Vico 2.1.4 的「点间距」**（= **一个 x「格」**占多少 dp）。
 *
 * ## ⚠⚠ `javap` 实测（`compose-2.1.4.aar` → `LineCartesianLayerKt.rememberLineCartesianLayer`）
 *
 * 默认值 = **32.0f**（dp）⇒ ⇒ **一格至少占 32dp**。
 *
 * ## ⚠⚠ 为什么「一格 32dp」决定「一屏看不看得全」（2026-11-19 真机症状的根因）
 *
 * Vico 2.x 的横轴**不是**「按域拉伸」，而是「**一格一格铺**」：
 *
 * - **一格** = `xStep` = **所有点 x 差分的最大公约数**（`CartesianLayerModelKt.getXDeltaGcd`）；
 * - **内容宽** = `格数 × 一格的宽`（`CartesianLayerDimensions$DefaultImpls.getScalableContentWidth`）；
 * - **缩放**只能**乘**这一格的宽（`MutableCartesianLayerDimensionsKt.scale`）。
 *
 * ⇒ ⇒ **格数越多 ⇒ 内容越宽 ⇒ 越容易超出屏幕**
 * ⇒ ⇒ 而超出的那部分**只能靠滑动**才看得到（= 所有者说的「还是需要滑动显示后面的时间内容」）。
 */
const val VICO_POINT_SPACING_DP: Float = 32f

/**
 * **Vico 2.1.4 的默认最小缩放**（= **1**）。
 *
 * ## ⚠⚠ `javap` 实测（`compose-2.1.4.aar` → `VicoZoomStateKt.rememberVicoZoomState` 的默认值）
 *
 * ```
 * initialZoom = Zoom.fixed(1f)
 * minZoom     = Zoom.max(Zoom.fixed(1f), Zoom.Content)
 * maxZoom     = Zoom.max(Zoom.fixed(10f), Zoom.Content)
 * ```
 *
 * ⇒ ⇒ **缩放值被 `minZoom` 夹在 ≥ 1** ⇒ **缩不下去**
 * ⇒ ⇒ 内容宽 > 屏宽时**必然溢出屏幕**（⇒ 必须滑动才看得到后面的数据）。
 */
const val VICO_DEFAULT_MIN_ZOOM: Float = 1f

/**
 * **我们的最小缩放**（⚠ **允许 < 1** ⇒ 长域也能缩进一屏）。
 *
 * ⚠⚠ **不许改回 1**：那正是本次的根因（Vico 默认的 `minZoom = 1` 会把长域卡在屏幕外）。
 *
 * ## ⚠⚠ 为什么留**这么小**（0.001）
 *
 * - ⚠ **实际用的缩放 = `Zoom.Content`**（= 屏宽 ÷ 内容宽）⇒ 心率那种长域 ≈ **0.22**
 *   ⇒ ⇒ **0.001 平时永远用不到**（它只是「下限」⇒ 不生效）；
 * - ⚠⚠ 但下限必须「**足够小**」⇒ 万一哪天内容宽是屏宽的 **1000 倍**
 *   ⇒ `Zoom.Content` ≈ 0.001 ⇒ 下限再高一点就会**卡住缩放** ⇒ 又回到「一屏看不全」；
 * - ⇒ ⇒ **宁小勿大**：下限越小越不会挡住 `Zoom.Content`
 *   ⇒ 代价只是「理论上能缩得比需要更小」（而用户根本缩不动 = `zoomEnabled = false`）。
 */
const val CHART_MIN_ZOOM: Float = 0.001f

/** **我们的最大缩放**（= Vico 默认的 `10f`）。 */
const val CHART_MAX_ZOOM: Float = 10f

/**
 * **喂给 Vico 的「模型 x 域」**（= 曲线的 minX / maxX + 点数 + 一格多宽）。
 *
 * ## ⚠⚠ 为什么要有它（2026-11-19 真机症状：「心率图一屏看不全」）
 *
 * 真机截图上心率图只看到 00:00→05:00 ⇒ **分不清**是「数据只有前 5 小时」还是「视口只有 5 小时宽」
 * ⇒ ⇒ 把「**模型域**」和「**一屏能看几格**」一起**打出来**（诊断日志）
 * ⇒ ⇒ 而且这两个数**纯逻辑可算** ⇒ 可 JVM 单测。
 *
 * @property minX 模型的 x 下界（= 最早那个点的时刻；epoch 毫秒）。
 * @property maxX 模型的 x 上界（= 最晚那个点的时刻；epoch 毫秒）。
 * @property pointCount 喂给 Vico 的**点数**（所有段加起来）。
 * @property xStepMs **一格**多宽（毫秒）= 点的 x 差分的最大公约数（= Vico 的 `xStep`）。
 */
data class HealthChartModelDomain(
    val minX: Double,
    val maxX: Double,
    val pointCount: Int,
    val xStepMs: Double,
) {
    /** 域里有几「格」（= `(maxX - minX) / xStep`；= Vico 的 `xLength / xStep`）。 */
    val stepCount: Double get() = if (xStepMs > 0.0) (maxX - minX) / xStepMs else 0.0

    /** 域有多宽（毫秒）。 */
    val lengthMs: Double get() = maxX - minX
}

/**
 * **纯函数：按来源分组的线 → 模型 x 域**（= Vico 看到的 minX / maxX / 一格多宽）。
 *
 * ## ⚠⚠ 必须与 Vico **同一份口径**（否则诊断日志会说谎）
 *
 * - `minX` / `maxX` = 所有段的 x 的最小 / 最大（= `LineCartesianLayerModel.getMinX/getMaxX`）；
 * - `xStep` = **所有段的 x 差分的最大公约数**
 *   （`CartesianLayerModelKt.getXDeltaGcd` 的字节码：把各段的点**首尾相接**成一条序列
 *   ⇒ 逐个算 `|x[i] - x[i-1]|` ⇒ 折成最大公约数）
 *   ⚠⚠ **段与段之间那一步也算进去** ⇒ 复刻时**不能**只算段内。
 *
 * @param lines 每个来源一条线（[buildChartSourceLines] 的产物）。
 */
fun chartModelDomainOf(lines: List<HealthChartSourceLine>): HealthChartModelDomain {
    // ⚠ **首尾相接**（Vico 的 `entries` 就是这么拼的 ⇒ 差分也跨段）
    val xs = lines.flatMap { line -> line.series.flatMap { it.xs } }
    if (xs.isEmpty()) {
        return HealthChartModelDomain(minX = 0.0, maxX = 0.0, pointCount = 0, xStepMs = 0.0)
    }
    var previous = xs.first()
    var gcd: Double? = null
    for (x in xs) {
        val delta = abs(x - previous)
        previous = x
        if (delta != 0.0) {
            gcd = if (gcd == null) delta else gcdWith(gcd, delta)
        }
    }
    return HealthChartModelDomain(
        minX = xs.minOrNull() ?: 0.0,
        maxX = xs.maxOrNull() ?: 0.0,
        pointCount = xs.size,
        // ⚠ Vico 的口径：一个点都没有差分时 ⇒ 1.0（不是 0 ⇒ 免得除零）
        xStepMs = gcd ?: 1.0,
    )
}

/**
 * **纯函数：两个 double 的最大公约数**（复刻 Vico 的 `MathKt.gcdWith`）。
 *
 * ⚠ Vico 的口径（`javap` 实测 `core-2.1.4.aar` → `com.patrykandpatrick.vico.core.common.MathKt`）：
 * 欧几里得递归 + `1e-5` 容差 + 结果**保留 4 位小数**
 * ⇒ 我们的 x 都是**整毫秒** ⇒ 结果就是普通的整数最大公约数。
 */
private fun gcdWith(a: Double, b: Double): Double {
    var x = a
    var y = b
    while (true) {
        if (x < y) {
            val swap = x
            x = y
            y = swap
        }
        if (abs(y) < GCD_TOLERANCE) break
        val remainder = x - floor(x / y) * y
        x = y
        y = remainder
    }
    // ⚠ Vico 把结果**四舍五入到 4 位小数**（`roundToNearest(value, 4)`）
    return round(x * GCD_DECIMALS) / GCD_DECIMALS
}

/** **最大公约数的容差**（= Vico 的 `1e-5`）。 */
private const val GCD_TOLERANCE: Double = 1e-5

/** **最大公约数保留的小数位**（= Vico 的 `roundToNearest(value, 4)`）。 */
private const val GCD_DECIMALS: Double = 10_000.0

/**
 * **一屏能不能看全**（复刻 Vico 2.1.4 的布局算式；纯逻辑 ⇒ 可 JVM 单测）。
 *
 * @property stepCount 域里有几「格」。
 * @property contentWidthDp **内容宽**（dp）= 格数 × 一格的宽（= Vico 的 `getScalableContentWidth`）。
 * @property viewportWidthDp 一屏的宽度（dp）。
 * @property defaultVisibleStepCount **Vico 默认缩放**（`minZoom = 1`）下一屏能看几格。
 * @property fittedVisibleStepCount **我们的缩放**（`Zoom.Content` ⇒ 刚好铺满）下一屏能看几格。
 * @property fittedZoom 我们的缩放值（= `Zoom.Content` = 屏宽 / 内容宽）。
 */
data class HealthChartViewport(
    val stepCount: Double,
    val contentWidthDp: Float,
    val viewportWidthDp: Float,
    val defaultVisibleStepCount: Double,
    val fittedVisibleStepCount: Double,
    val fittedZoom: Float,
) {
    /** Vico 默认缩放下**一屏看不看全**（心率图 = ✘ ⇒ 必须滑动才能看到后面）。 */
    val defaultFitsOneScreen: Boolean
        get() = defaultVisibleStepCount + FIT_EPSILON >= stepCount

    /** 我们的缩放下**一屏看不看全**（= ✔ 整段域一屏看全）。 */
    val fittedFitsOneScreen: Boolean
        get() = fittedVisibleStepCount + FIT_EPSILON >= stepCount
}

/**
 * **纯函数：算「一屏能不能看全」**（复刻 Vico 2.1.4 的布局算式）。
 *
 * ## ⚠⚠ 两条算式（都是 `javap` 实测）
 *
 * - **内容宽** = `格数 × 一格的宽`（`getScalableContentWidth` = `xSpacing × (xLength / xStep)`）；
 * - **一屏能看几格** = `屏宽 ÷ (一格的宽 × 缩放)`；
 * - **Vico 默认**：缩放被 `minZoom = 1` 夹住 ⇒ 一屏能看 `屏宽 ÷ 一格的宽` 格；
 * - **我们的**（`Zoom.Content` = 屏宽 ÷ 内容宽）⇒ 一屏**正好**装下全部格数。
 *
 * @param domain 模型 x 域（[chartModelDomainOf] 的产物）。
 * @param viewportWidthDp 一屏的宽度（dp）。
 * @param pointSpacingDp 一格多宽（dp；默认 = Vico 的 32dp）。
 */
fun chartViewportOf(
    domain: HealthChartModelDomain,
    viewportWidthDp: Float,
    pointSpacingDp: Float = VICO_POINT_SPACING_DP,
): HealthChartViewport {
    val stepCount = domain.stepCount
    val contentWidthDp = (stepCount * pointSpacingDp).toFloat()
    // ⚠ Vico 默认缩放（= 1，被 `minZoom` 夹住）⇒ 一格就是一个「点间距」宽
    val defaultVisibleStepCount =
        if (pointSpacingDp > 0f) (viewportWidthDp / pointSpacingDp).toDouble() else 0.0
    // ⚠ 我们的缩放：`Zoom.Content` = 屏宽 ÷ 内容宽 ⇒ **内容正好铺满一屏**
    val fittedZoom = if (contentWidthDp > 0f) viewportWidthDp / contentWidthDp else 1f
    val fittedVisibleStepCount =
        if (pointSpacingDp > 0f) (viewportWidthDp / (pointSpacingDp * fittedZoom)).toDouble() else 0.0
    return HealthChartViewport(
        stepCount = stepCount,
        contentWidthDp = contentWidthDp,
        viewportWidthDp = viewportWidthDp,
        defaultVisibleStepCount = defaultVisibleStepCount,
        fittedVisibleStepCount = fittedVisibleStepCount,
        fittedZoom = fittedZoom,
    )
}

/**
 * **纯函数：一屏能看到的 x 范围**（毫秒）。
 *
 * ⚠⚠ **这是「按布局算式算出来的」，不是从 Vico 里读出来的**
 * ——Vico 的 `CartesianDrawingContext.getVisibleXRange` 只在**绘制时**存在
 * ⇒ 组合期**取不到** ⇒ ⇒ **不猜**，只按同一套算式算（并在这里写明）。
 *
 * @param domain 模型 x 域。
 * @param visibleStepCount 一屏能看几格（[chartViewportOf] 给的）。
 */
fun chartVisibleRangeMsOf(
    domain: HealthChartModelDomain,
    visibleStepCount: Double,
): LongRange {
    if (domain.pointCount == 0) return 0L..0L
    val start = domain.minX.toLong()
    val end = (domain.minX + visibleStepCount * domain.xStepMs)
        .coerceAtMost(domain.maxX)
        .toLong()
    return start..end
}

/**
 * **诊断后缀**（真机 logcat；**追加**在既有诊断行**后面** ⇒ 既有字段一个字都不改）。
 *
 * ⚠⚠ 「可见范围」是**按布局算式算出来的**，**不是**从 Vico 里读出来的
 * （Vico 只在绘制时才有那个值 ⇒ 取不到 ⇒ **不猜**）。
 *
 * @param domain 模型 x 域。
 * @param viewport 一屏的信息（[chartViewportOf] 的产物）。
 * @param zone 时区（默认系统时区；与横轴刻度**同一份**口径）。
 */
fun chartViewportDiagnosticOf(
    domain: HealthChartModelDomain,
    viewport: HealthChartViewport,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val defaultRange = chartVisibleRangeMsOf(domain, viewport.defaultVisibleStepCount)
    val fittedRange = chartVisibleRangeMsOf(domain, viewport.fittedVisibleStepCount)
    return "模型域=${hmOf(domain.minX, zone)}→${hmOf(domain.maxX, zone)} " +
        "模型点=${domain.pointCount} 格=${domain.stepCount.toInt()} " +
        "内容宽dp=${viewport.contentWidthDp.toInt()} 屏宽dp=${viewport.viewportWidthDp.toInt()} " +
        "默认可见=${hmOf(defaultRange.first.toDouble(), zone)}→" +
        "${hmOf(defaultRange.last.toDouble(), zone)}(${viewport.defaultVisibleStepCount.toInt()}格) " +
        "可见=${hmOf(fittedRange.first.toDouble(), zone)}→" +
        "${hmOf(fittedRange.last.toDouble(), zone)}(${viewport.fittedVisibleStepCount.toInt()}格)"
}

/**
 * **纯函数：epoch 毫秒 → `HH:mm`**（诊断日志用；与横轴刻度**同一份**格式）。
 */
private fun hmOf(epochMs: Double, zone: ZoneId): String =
    Instant.ofEpochMilli(epochMs.toLong())
        .atZone(zone)
        .format(CANVAS_HM_FORMAT)

/** 「一屏看全」判定的容差（浮点比较用）。 */
private const val FIT_EPSILON: Double = 1e-6

/**
 * **图表的左右留白**（dp；= 页面给图表留的边距）。
 *
 * ⚠ 只用来**估算「一屏多宽」**（诊断日志里的「屏宽dp=…」）
 * ⇒ **必须与页面里那条 `padding` 一致** ⇒ 所以页面那边也用这个常量。
 */
const val CHART_HORIZONTAL_PADDING_DP: Int = 36

/**
 * **轴刻度的「安全余量」**（dp；图表右边留的缝）。
 *
 * ## ⚠⚠ 为什么要有它（缩放 < 1 时的副作用）
 *
 * ⚠ Vico 的首/末刻度是**居中**画在域的端点上的 ⇒ 它有一半会**探出**绘图区
 * ⇒ Vico 会给它留 `刻度宽 ÷ 2` 的边距 ⇒ 但**缩放 < 1 时那个边距也被一起缩小**
 * （`MutableCartesianLayerDimensionsKt.scale` 把 5 个值全乘一遍）
 * ⇒ ⇒ 末刻度会**探出画布** ⇒ 被切掉（= 所有者 22:35 截图里的「05:0x 被右缘切掉」）。
 *
 * ## ⚠⚠ 为什么**左右都**留（而不只是右边）（oracle 复审 2026-11-20 · Q5③）
 *
 * ⚠⚠ Vico 的**首刻度**也是**居中**画在域的**左端点**上的 ⇒ 它也有一半会**探出绘图区**
 * ⇒ 而缩放 < 1 时「刻度宽 ÷ 2」那个边距**和右边那个一起被缩小**
 * ⇒ ⇒ **两边都会探出** ⇒ 只补右边 ⇒ **首刻度被裁**（= 与末刻度同样的毛病）。
 * ⇒ ⇒ **左右各留一条同样宽的缝** ⇒ 一共让出 8dp ⇒ 曲线照样铺满整宽（肉眼看不出）。
 *
 * ## ⚠⚠ 为什么只留 **4dp**（而不是「刻度半宽」）
 *
 * 按 Vico 的算式推：缩放后末刻度的右沿**仍在画布内约 12dp**（心率那种长域）
 * ⇒ **留 4dp 就够** ⇒ 曲线照样铺满整宽（少掉的那点宽度肉眼看不见）。
 *
 * ⚠ 宁可少留也别多留：留太多 ⇒ 曲线右边空一截 ⇒ 用户会说「没铺满」。
 */
const val CHART_RIGHT_INSET_DP: Float = 4f

/**
 * **纯函数：估算「一屏多宽」**（dp）。
 *
 * ⚠ **近似值**（屏幕宽 - 图表左右留白）⇒ 只用来判「一屏能看几格」这种粗判
 * ⇒ 真机上可以在诊断日志的「屏宽dp=…」里核对。
 *
 * @param screenWidthDp 屏幕宽（dp）。
 */
fun chartViewportWidthDpOf(screenWidthDp: Int): Float =
    (screenWidthDp - CHART_HORIZONTAL_PADDING_DP).toFloat()

// ————————————————————————————————————————————————————————————————————————————
// ⑤ 轴的配色（Vico 的轴 ⇒ **显式**给项目主题色，不再吃它的默认主题）
// ————————————————————————————————————————————————————————————————————————————

/**
 * **轴的四种颜色角色**（纯枚举 ⇒ 可 JVM 单测）。
 *
 * ## ⚠⚠ 为什么要有这一层「角色」（2026-11-19 23:25 真机截图：轴标签是**白字** ⇒ 看不见）
 *
 * ⚠⚠ **全仓从来没有给 Vico 喂过主题**（`git log -S "ProvideVicoTheme"` ⇒ **空**；
 * `git grep -n "ProvideVicoTheme" -- "*.kt"` ⇒ **零命中**）
 * ⇒ ⇒ 轴的颜色**完全由 Vico 自己的默认主题决定**
 *
 * ### ⚠⚠ `javap` 实测：Vico 的默认主题跟的是「**系统**夜间模式」，不是我们的 Material 主题
 *
 * `compose-2.1.4.aar` → `com.patrykandpatrick.vico.compose.common.VicoThemeKt`：
 *
 * ```
 * private static final ProvidableCompositionLocal<VicoTheme> LocalVicoTheme;
 *   → staticCompositionLocalOf { null }        // LocalVicoTheme$lambda$0 ⇒ aconst_null / areturn
 *
 * getVicoTheme():
 *   74: invokestatic androidx/compose/foundation/DarkThemeKt.isSystemInDarkTheme
 *   82: getstatic  VicoTheme.Companion ; getDark   // 系统夜间模式 = 深 ⇒ VicoTheme.Dark
 *   94: getstatic  VicoTheme.Companion ; getLight  // 否则           ⇒ VicoTheme.Light
 * ```
 *
 * ⇒ ⇒ **Vico 问的是系统，App 问的是用户设置** ⇒ 两者可以**各说各话**：
 * 系统 = 深色 + App 主题 = 浅色（`MainActivity.kt`：主题模式「浅色」时 `darkTheme = false`）
 * ⇒ ⇒ **浅色页面上却是 Vico 的深色主题** ⇒ **白字 + 深色网格** ⇒ 标签与背景融了。
 *
 * ### ⚠⚠ 轴的默认色就是那套主题的色（`javap` 实测 `AxisComponentsKt`）
 *
 * ```
 * rememberAxisLabelComponent     → getVicoTheme().getTextColor()   // 标签文字
 * rememberAxisLineComponent      → getVicoTheme().getLineColor()   // 轴线
 * rememberAxisTickComponent      → getVicoTheme().getLineColor()   // 刻度小线
 * rememberAxisGuidelineComponent → getVicoTheme().getLineColor()   // 网格线（且默认是**虚线**）
 * ```
 *
 * ⇒ ⇒ **正解**：**不再依赖 Vico 的默认主题** ⇒ **显式**把四个角色喂给它
 * ⇒ ⇒ 颜色**确定**、与页面**同源**、以后 Vico 的默认主题再变也不影响我们。
 *
 * ### ⚠⚠ 「0.9.7 是黑字、0.9.8 变白字」——**已确证到「机制」这一层**
 *
 * ⚠ **库这一侧没变**：
 *
 * - Vico 版本 **0.9.7 与 0.9.8 都是 2.1.4**（`gradle/libs.versions.toml` 自 2025-09-17 起锁定 2.1.4）
 *   ⇒ **不是**「升级 Vico 换掉了默认主题」；
 *
 * ⚠ **我们这一侧也没变**：
 *
 * - `git show 08ffe6b:feature/health/…/HealthChartCanvas.kt`（0.9.7）⇒ 轴构造**也是**
 *   `VerticalAxis.rememberStart()` / `HorizontalAxis.rememberBottom(…)` ⇒ **没传任何颜色**
 *   ⇒ 两次都**吃 Vico 的默认主题**；
 *
 * ⇒ ⇒ **翻转只可能来自「环境」**（两者**任意一个**都会造成「浅色页面 + Vico 深色轴」）：
 *
 * 1. **系统夜间模式**被切到深色（⇒ Vico 走 `VicoTheme.Dark` ⇒ 白字 + 深色网格）；
 * 2. App 的**主题设置**被切成「浅色」（`MainActivity.kt`：`THEME_LIGHT` ⇒ `darkTheme = false`
 *    ⇒ 页面是浅色，但 Vico 仍按**系统**夜间模式选深色主题 ⇒ **白字 + 深色网格**）。
 *
 * ⚠⚠ **「到底是 1 还是 2」——未确证**：这两项**都不在版本控制里**
 * （系统夜间模式是设备设置、App 主题设置是运行时数据）⇒ **无法从代码判定**
 * ⇒ ⇒ 但**两者都指向同一个修法**：**别再让轴吃 Vico 的默认主题** ⇒ 显式给项目主题色（本文档的做法）。
 */
enum class ChartAxisColorRole {
    /** 刻度**文字**（x 轴 / y 轴的标签）⇒ `onSurface`（深色可读）。 */
    LABEL,

    /** **网格线**（guideline）⇒ `outlineVariant`（浅灰、不抢眼）。 */
    GUIDELINE,

    /** **轴线**（axis line）⇒ `outline`（比网格线重一档）。 */
    AXIS_LINE,

    /** **刻度小线**（tick）⇒ `outlineVariant`（与网格线同档）。 */
    TICK,
}

/**
 * **轴的四个角色色**（纯数据 ⇒ 可 JVM 单测）。
 *
 * @property label 刻度文字色（`onSurface`）。
 * @property guideline 网格线色（`outlineVariant`）。
 * @property axisLine 轴线色（`outline`）。
 * @property tick 刻度小线色（`outlineVariant`）。
 */
data class ChartAxisColors(
    val label: Color,
    val guideline: Color,
    val axisLine: Color,
    val tick: Color,
)

/**
 * **纯函数：Material 配色 + 角色 → 该角色的颜色**（**唯一出处** ⇒ 可 JVM 单测）。
 *
 * ## ⚠⚠ 四个角色分别取哪个 Material 3 角色（理由）
 *
 * | 角色 | Material 角色 | 为什么 |
 * |---|---|---|
 * | **标签文字** | `onSurface` | 文字要**读得清** ⇒ 用正文前景色（浅色主题 ≈ 近黑）|
 * | **网格线** | `outlineVariant` | 网格只是**背景结构** ⇒ 用最浅的一档（别跟曲线抢眼）|
 * | **轴线** | `outline` | 轴是**框架** ⇒ 比网格线重一档（但仍是「轮廓」不是「正文」）|
 * | **刻度小线** | `outlineVariant` | 刻度小线**依附于刻度文字** ⇒ 与网格线同档最协调（见下）|
 *
 * ## ⚠⚠ 为什么「刻度小线」选 `outlineVariant`（而不是 `outline`）
 *
 * - 刻度小线**只在刻度文字旁边**起作用 ⇒ 它属于「刻度」这个整体；
 * - 若它比网格线**深**（`outline`）⇒ 一个刻度处就会出现「深色小线 + 浅色网格线」两种深浅
 *   ⇒ 视觉上像「画错了」；
 * - 若它与网格线**同档**（`outlineVariant`）⇒ 网格 + 刻度小线 = 一套「浅色结构」，
 *   文字（`onSurface`）与轴线（`outline`）各自一层 ⇒ **三层递进**（浅结构 → 框架 → 文字）
 *   ⇒ 手表小屏上最干净。
 *
 * @param scheme 当前 Material 配色。
 * @param role 角色（见 [ChartAxisColorRole]）。
 */
fun chartAxisColorOf(scheme: ColorScheme, role: ChartAxisColorRole): Color = when (role) {
    ChartAxisColorRole.LABEL -> scheme.onSurface
    ChartAxisColorRole.GUIDELINE -> scheme.outlineVariant
    ChartAxisColorRole.AXIS_LINE -> scheme.outline
    ChartAxisColorRole.TICK -> scheme.outlineVariant
}

/**
 * **纯函数：Material 配色 → 轴的四个角色色**（**唯一出处** ⇒ 可 JVM 单测）。
 *
 * @param scheme 当前 Material 配色。
 */
fun chartAxisColorsOf(scheme: ColorScheme): ChartAxisColors = ChartAxisColors(
    label = chartAxisColorOf(scheme, ChartAxisColorRole.LABEL),
    guideline = chartAxisColorOf(scheme, ChartAxisColorRole.GUIDELINE),
    axisLine = chartAxisColorOf(scheme, ChartAxisColorRole.AXIS_LINE),
    tick = chartAxisColorOf(scheme, ChartAxisColorRole.TICK),
)

/**
 * **取当前主题的轴角色色**（`@Composable` ⇒ 随深浅色主题自动变）。
 */
@Composable
fun rememberChartAxisColors(): ChartAxisColors = chartAxisColorsOf(MaterialTheme.colorScheme)

/**
 * **内部**：轴的四个组件（Vico 的 `TextComponent` / `LineComponent`；⚠ **颜色全部显式**）。
 */
private data class ChartAxisComponents(
    val label: TextComponent,
    val axisLine: LineComponent,
    val guideline: LineComponent,
    val tick: LineComponent,
)

/**
 * **@Composable：造出轴的四个组件**（颜色**全部**来自**项目 Material 3 主题**）。
 *
 * ## ⚠⚠ 为什么**不**再直接用 `VerticalAxis.rememberStart()` 的默认组件
 *
 * 默认组件的颜色来自 **Vico 的默认主题**（见 [ChartAxisColorRole] 的 KDoc）
 * ⇒ 与我们的 Material 主题**脱节** ⇒ 浅色页面上出现**白字 + 黑网格**。
 *
 * ## ⚠⚠ 参数名（**`javap` 只给类型，名字来自 Vico 的 Kotlin 元数据** ⇒ 别猜）
 *
 * `compose-2.1.4.aar` → `com.patrykandpatrick.vico.compose.cartesian.axis.VerticalAxisKt`
 * 的 `kotlin.Metadata` 字符串表（d2）里，参数名依次是：
 *
 * ```
 * line / label / labelRotationDegrees / horizontalLabelPosition / verticalLabelPosition /
 * valueFormatter / tick / tickLength / guideline / itemPlacer / size / titleComponent / title
 * ```
 *
 * ⚠⚠ **不是** `axisLineComponent` / `labelComponent` / `guidelineComponent` / `itemComponent`
 * （那是 **Vico 1.x** 的名字 ⇒ 用错会直接编译不过）。
 *
 * `compose-2.1.4.aar` → `com.patrykandpatrick.vico.compose.common.component.ComponentsKt`：
 *
 * ```
 * rememberTextComponent(color, typeface, textSize, textAlignment, lineHeight, lineCount,
 *                      truncateAt, padding, background, minWidth)
 * rememberLineComponent(fill, thickness, shape, margins, strokeFill, strokeThickness, shadow)
 * ```
 *
 * ⚠ `rememberLineComponent` 的**第一个参数是 `fill`（Vico 的 `Fill`）不是 `color`**
 * ⇒ 用 `Fill(color.toArgb())`（`javap` 实测 `com.patrykandpatrick.vico.compose.common.FillKt.fill`
 * 就是 `Fill(color.toArgb())`）。
 */
@Composable
private fun rememberChartAxisComponents(): ChartAxisComponents {
    val colors = rememberChartAxisColors()
    // ⚠⚠ 刻度文字：`onSurface`（深色 ⇒ 浅色背景上**看得见**）
    //   ⚠ 字号**显式**给 12sp（= Vico 轴标签的默认值，`javap` 实测 `Defaults.AXIS_LABEL_SIZE = 12`
    //   ⇒ 字号**不变**，只有颜色变）
    val label = rememberTextComponent(color = colors.label, textSize = AXIS_LABEL_TEXT_SIZE)
    // ⚠⚠ 轴线：`outline`（框架层，比网格线重一档）
    val axisLine = rememberLineComponent(
        fill = Fill(colors.axisLine.toArgb()),
        thickness = AXIS_LINE_THICKNESS,
    )
    // ⚠⚠ 网格线：`outlineVariant`（浅灰 ⇒ 不抢眼）
    //   ⚠⚠ **不指定 shape** ⇒ 用 Vico 的默认（**实线**）⇒ 不再是「黑色虚线」
    val guideline = rememberLineComponent(
        fill = Fill(colors.guideline.toArgb()),
        thickness = AXIS_GUIDELINE_THICKNESS,
    )
    // ⚠ 刻度小线：`outlineVariant`（与网格线同档 ⇒ 一套「浅色结构」；理由见 [chartAxisColorOf]）
    val tick = rememberLineComponent(
        fill = Fill(colors.tick.toArgb()),
        thickness = AXIS_TICK_THICKNESS,
    )
    return ChartAxisComponents(
        label = label,
        axisLine = axisLine,
        guideline = guideline,
        tick = tick,
    )
}

/** 轴标签的字号（sp）= **Vico 2.1.4 的轴标签默认值**（`javap` 实测 `Defaults.AXIS_LABEL_SIZE = 12`）。 */
private val AXIS_LABEL_TEXT_SIZE: TextUnit = 12.sp

/** 轴线的粗细（dp）= Vico 的默认（`javap` 实测 `Defaults.AXIS_LINE_WIDTH = 1.0f`）。 */
private val AXIS_LINE_THICKNESS: Dp = 1.dp

/** 网格线的粗细（dp）= Vico 的默认（`javap` 实测 `Defaults.AXIS_GUIDELINE_WIDTH = 1.0f`）。 */
private val AXIS_GUIDELINE_THICKNESS: Dp = 1.dp

/** 刻度小线的粗细（dp）= Vico 的默认（`javap` 实测 `Defaults.LINE_COMPONENT_THICKNESS_DP = 1.0f`）。 */
private val AXIS_TICK_THICKNESS: Dp = 1.dp

// ————————————————————————————————————————————————————————————————————————————
// ⑥ 渲染组件
// ————————————————————————————————————————————————————————————————————————————

/**
 * **内部**：喂给 Vico 的扁平段列表（每段一条线）+ 每段属于哪个来源。
 *
 * ⚠ 顺序 = Vico 的**序列序号** ⇒ `LineProvider` 按序号取线 ⇒
 * ⚠ **这个顺序必须与 `series(...)` 的调用顺序一致** ⇒ 两者共用这一份列表。
 */
private data class FlatSeries(
    val sourceIndex: Int,
    val series: HealthChartSeries,
)

/**
 * **指标曲线**（**横轴收缩到数据范围** + **面积填充** + **颜色按设备** + **图例**）。
 *
 * ## ⚠⚠ 四件事（所有者 2026-11-19 裁定 + 真机截图反馈后的修正）
 *
 * 1. **横轴 = 数据自身的范围**（[domainStartMs] / [domainEndMs] **只用来裁剪点**）
 *    —— ⚠ **不再钉死整天**（钉死 ⇒ 数据被挤在右边 ⇒ 用户要滑动才看得到 ⇒ 真机反馈）；
 *    —— ⇒ 数据**铺满整张图**（见 [chartRangeProviderOf]）；
 * 2. **折线下方填成面积**（用**折线同色**、低透明度；底 = **y 轴基线 0**）；
 * 3. ⚠ **颜色 = 设备**（不是指标、也不是 channel）—— 同一台设备的所有段**一个颜色**；
 * 4. ⚠ **图例**（颜色 → 来源名；名字走 [wearSourceLabel] ⇒ 与别处的来源名**同一份口径**）。
 *
 * ## ⚠⚠⚠ 五、**整段 x 域一屏看全**（2026-11-19 22:35 真机截图：「还是需要滑动显示后面的时间内容」）
 *
 * ⚠⚠ **根因不在数据、也不在横轴范围，而在 Vico 的缩放默认值**（`javap` 实测 ⇒ 见 [VICO_POINT_SPACING_DP]）：
 *
 * - Vico 2.x 的横轴是「**一格一格铺**」的（1 格 = 32dp）；
 * - 默认 `minZoom = 1` ⇒ **缩不下去** ⇒ 内容宽（格数 × 32dp）> 屏宽时**溢出屏幕**；
 * - ⇒ 心率图（45 格 = 1440dp）一屏只放得下约 10 格 ⇒ **后面的数据在屏外 ⇒ 必须滑动**。
 *
 * ⇒ ⇒ **自己接管缩放与滑动**（`zoomState` / `scrollState`）：
 * `initialZoom = Zoom.Content`（内容刚好铺满一屏）**且** `minZoom` 允许 **< 1**
 * ⇒ ⇒ **整段 x 域一屏看全、曲线铺满整宽、不需要滑动**。
 *
 * ## ⚠⚠ 颜色为什么「跨指标一致」
 *
 * 颜色下标来自**页级分配表**（[chartColorAssignmentsOf]，⚠ 页面层算一次、往下传）
 * ⇒ **同一台设备 ⇒ 同一个颜色**
 * ⇒ 心率图里的「HUAWEI WATCH」是什么颜色 ⇒ 步数图里的「HUAWEI WATCH」**就是那个颜色**
 * ⇒ 用户不用读图例就知道「同一个来源」。
 *
 * ⚠⚠ **为什么不是各指标各算各的**：各算各的 ⇒ 两个来源仍可能撞到同一格
 * ⇒ 真机上「手表」与「汇总」**同色** ⇒ 分不出来 ⇒ ⇒ **必须在「该页的来源集合」上统一算**。
 *
 * ## ⚠⚠ 缺测处**断线**（所有者 2026-11-19 指示：「没有数据就不画线」）
 *
 * 序列里 `value == null` 的点是**缺测** ⇒ 曲线在那里**断开**（见 [chartSourceLinesOf]）
 * ⇒ 一眼看得出「这段时间没测」⇒ **不会**把缺测抹平成一条直线（那等于编数据）。
 * ⇒ ⚠⚠ **所有段必须画在同一个图层里**（每段一次 `series(...)`）
 * —— 图层只有 `rememberLineCartesianLayer()` **一个** ⇒ 否则 Vico 只画第一段。
 *
 * ## ⚠⚠⚠ 它**取代**了旧的 `WearMetricChart`（已删除 · oracle 复审 2026-11-20 · m3-3）
 *
 * ⚠⚠⚠ 旧的 `WearMetricChart`（`HealthChart.kt`）是**零生产调用点**的**危险死代码**：
 * - ⚠ 它**没有**下面的「缩放修复」（⑱）⇒ 长域永远塞不进一屏 ⇒ **必须滑动**；
 * - ⚠ 它**没有**下面的「轴的配色」（⑲）⇒ 轴吃 Vico 的默认主题 ⇒ **浅色页面上白字**；
 * ⇒ ⇒ **下次有人误用它，就会把这两个 bug 原样带回来** ⇒ ⇒ **已删除**（连带它的私有格式常量）。
 * ⚠ **本组件才是现在用的那个**（唯一入口 = `HealthScreen.kt`）。
 *
 * @param lines 每个来源一条线（[buildChartSourceLines] 的产物）。
 * @param domainStartMs **裁剪范围**的左端（**当天 00:00**；⚠ 不再钉横轴）。
 * @param domainEndMs **裁剪范围**的右端（当天 = **当前时刻**；历史天 = **当天 23:59:59.999**）。
 * @param modifier 修饰符。
 * @param heightDp 图表高度。
 * @param palette 调色板（⚠ **必须与页面级图例用同一份** ⇒ 颜色才对得上；默认取**项目主题色**）。
 * @param colorAssignments **页级颜色分配表**（⚠ 见 [chartColorAssignmentsOf]）
 *   —— ⚠⚠ **页面层算一次、往下传** ⇒ 图例与所有图表**共用同一份** ⇒ 两个来源**不会**撞色。
 */
@Composable
fun WearMetricChartCanvas(
    lines: List<HealthChartSourceLine>,
    domainStartMs: Long,
    domainEndMs: Long,
    modifier: Modifier = Modifier,
    heightDp: Dp = 160.dp,
    palette: List<Color> = wearChartPalette(),
    colorAssignments: Map<String, Int> = emptyMap(),
) {
    // ⚠⚠ **扁平的段列表**（喂给 Vico 的顺序）⇒ 每段记着它属于哪个来源
    val flat = remember(lines) {
        lines.flatMapIndexed { index, line -> line.series.map { FlatSeries(index, it) } }
    }
    // ⚠⚠ **每个来源一条绘制实例**（折线色 + 面积色）⇒ 同源的所有段**必然同色**
    //   ⚠⚠ 颜色按**页级分配表**取（见 [chartColorIndexFor]）⇒ 与页面级图例**逐位一致**
    val chartLines = remember(lines, palette, colorAssignments) {
        if (palette.isEmpty()) {
            emptyList<ChartLine>()
        } else {
            lines.map { line ->
                // ⚠ 表里没有这个来源 ⇒ 回退到「哈希下标」（⚠ 不崩）
                val index = chartColorIndexFor(line.sourceId, colorAssignments, palette.size)
                val color = palette.getOrNull(index) ?: palette.first()
                buildChartLine(color)
            }
        }
    }
    // ⚠⚠ **每段取它所属来源的绘制实例** ⇒ 同源同色、异源异色
    val lineProvider = remember(chartLines, flat) {
        LineCartesianLayer.LineProvider.series(flat.map { chartLines[it.sourceIndex].line })
    }
    // ⚠⚠⚠ **横轴 = 数据自身的范围**（不钉死整天 ⇒ 数据铺满整张图 ⇒ 不用滑动就能看全）
    //   ⚠ 域只用来**裁剪点**（域外的点根本不会进曲线）
    val rangeProvider = remember(domainStartMs, domainEndMs) {
        chartRangeProviderOf(domainStartMs, domainEndMs)
    }
    // ⚠ **跨天时横轴要带日期**：域跨天，**或**点跨天（既有口径）⇒ 显示「MM-dd HH:mm」
    val spansDays = remember(lines, domainStartMs, domainEndMs) {
        val zone = ZoneId.systemDefault()
        val domainStartDay = Instant.ofEpochMilli(domainStartMs).atZone(zone).toLocalDate()
        val domainEndDay = Instant.ofEpochMilli(domainEndMs).atZone(zone).toLocalDate()
        val firstPointDay = lines.firstOrNull()?.series?.firstOrNull()?.xs?.firstOrNull()
            ?.toLong()?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        val lastPointDay = lines.lastOrNull()?.series?.lastOrNull()?.xs?.lastOrNull()
            ?.toLong()?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        domainStartDay != domainEndDay || (firstPointDay != null && firstPointDay != lastPointDay)
    }
    val axisFormat = if (spansDays) CANVAS_DATE_TIME_FORMAT else CANVAS_HM_FORMAT
    // ⚠⚠⚠ **自己接管缩放状态**（Vico 2.1.4 的默认缩放 ⇒ 长域永远塞不进一屏 ⇒ 必须滑动才看得到后面）
    //
    // ⚠⚠⚠ `javap` 实测的**根因**（`compose-2.1.4.aar` → `VicoZoomStateKt.rememberVicoZoomState`）：
    //
    // ```
    // initialZoom = Zoom.fixed(1f)
    // minZoom     = Zoom.max(Zoom.fixed(1f), Zoom.Content)
    // maxZoom     = Zoom.max(Zoom.fixed(10f), Zoom.Content)
    // ```
    //
    // 而横轴是「**一格一格铺**」的（[VICO_POINT_SPACING_DP] = 32dp / 格）：
    //
    // - 内容宽 = `格数 × 32dp`（`getScalableContentWidth`）；
    // - 缩放值被 `minZoom` 夹在 **≥ 1** ⇒ **缩不下去**；
    // - ⇒ 内容宽 > 屏宽时**必然溢出屏幕** ⇒ 屏外那部分**只能滑动**才看得到。
    //
    // ⇒ 真机对上了（2026-11-19 22:35 截图）：
    // - **心率**：00:00→22:30 = 45 格 × 32dp = **1440dp** ≫ 屏宽（约 324dp）
    //   ⇒ 一屏只放得下约 **10 格**（00:00→05:00）⇒ **后面的数据在屏外**；
    // - **步数**：15:00→18:45 = 7.5 格 × 32dp = 240dp < 屏宽 ⇒ 恰好一屏看全（所以它「看起来正常」）。
    //
    // ✅ **修法**：`initialZoom = Zoom.Content`（=「缩到内容刚好放下」）
    //   **且** `minZoom` 允许 **< 1**（默认的 1 正是把长域卡在屏外的那一刀）。
    // ⚠ `Zoom` 对象必须 `remember`（`rememberVicoZoomState` 拿它们当 `remember` 的 key
    //   ⇒ 每次重组都新建 ⇒ 状态被反复重建）。
    val minZoom = remember { Zoom.fixed(CHART_MIN_ZOOM) }
    val maxZoom = remember { Zoom.max(Zoom.fixed(CHART_MAX_ZOOM), Zoom.Content) }
    val zoomState = rememberVicoZoomState(
        // ⚠ **不给手势缩放**：用户捏一下 `overridden` 就会置位 ⇒ 再也回不到「一屏看全」
        //   ⇒ 与其让用户把图捏坏，不如**始终**保持「整段域一屏看全」。
        zoomEnabled = false,
        // ⚠⚠ **默认就缩到「内容刚好铺满一屏」** ⇒ 整段 x 域一屏看全 ⇒ **不用滑动**
        initialZoom = Zoom.Content,
        // ⚠⚠ **必须允许 < 1**（默认的 `minZoom = 1` 会把长域夹在屏幕外 ⇒ 这就是本次的根因）
        minZoom = minZoom,
        // ⚠ 上界照抄 Vico 默认（10f），但**不许低于 Content** ⇒ 短域也能铺满整宽
        maxZoom = maxZoom,
    )
    // ⚠ **不给图表吃横向滑动**：
    //   ① 内容已经一屏放得下 ⇒ 可滑距离 = 0（`getMaxScrollDistance` = 内容宽 - 屏宽 ⇒ 负数 ⇒ 夹成 0）；
    //   ② 更重要：图表的 `ScrollableState` 会**吃掉横向拖动** ⇒ 抢走健康页「左右切天」的滑动。
    val scrollState = rememberVicoScrollState(scrollEnabled = false)
    // ⚠⚠⚠ **轴的四个组件**（标签 / 轴线 / 网格线 / 刻度小线）
    //   ⇒ ⚠⚠ **颜色全部显式**取自**项目 Material 3 主题**（`onSurface` / `outlineVariant` / `outline`）
    //   ⇒ ⚠⚠ **不再吃 Vico 的默认主题**（那个跟的是「**系统**夜间模式」⇒ 浅色页面上白字 + 黑网格）
    //   ⇒ x 轴与 y 轴**共用同一份** ⇒ 两个轴的颜色必然一致
    val axisComponents = rememberChartAxisComponents()
    // ⚠⚠⚠ **轴刻度「探出画布」的补偿**（缩放 < 1 时才有 ⇒ 域越长越明显）
    //
    // ⚠⚠ Vico 2.1.4 的副作用（`javap` 实测）：缩放 < 1 时
    //   `MutableCartesianLayerDimensionsKt.scale` 把 **5 个值全乘一遍**
    //   （xSpacing + 4 个 padding）⇒ **轴为首/末刻度留的边距也被缩小**
    //   ⇒ 而首/末刻度是**居中**画在域的端点上的 ⇒ **探出绘图区**
    //   ⇒ 探出的那一半落在**画布外** ⇒ 被切掉
    //   （= 所有者 22:35 截图里的「05:0x 被屏幕右缘切掉」⇒ **不能再来一次**）。
    //
    // ⇒ ⇒ **左右各留一条小缝**（[CHART_RIGHT_INSET_DP]）⇒ 首 / 末刻度都有地方放
    //   ⇒ 曲线照样铺满整宽（缝只有 4dp ⇒ 肉眼看不出来）。
    // ⚠ **图例不在这里画**（Vico 自带的 `Legend` **由图表自己画** ⇒ 画不到图表外面
    //   ⇒ 做不到「**全页只有一个图例**」）⇒ 页面级图例见 [HealthChartLegend]（同一份配色 ⇒ 颜色对得上）。
    val producer = remember { CartesianChartModelProducer() }
    LaunchedEffect(flat) {
        // ⚠⚠ **一段都没有就别开事务**：Vico 的 `LineCartesianLayerModel` 至少要一条序列
        //   ⇒ 空的 `lineSeries { }` 会抛「At least one series should be added.」
        if (flat.isEmpty()) return@LaunchedEffect
        producer.runTransaction {
            // ⚠⚠⚠ **一个 `lineSeries { }` 里放所有段**（**每段一次 `series(...)`**）
            //   ⇒ 同一个图层里的多条线 ⇒ 一个图层就能画全 ⇒ 横轴有跨度、线有起伏。
            // ⚠ **不要**改成「每段一个 `lineSeries { }`」⇒ 那样每段会变成**一个图层模型**，
            //   而图表只有 `rememberLineCartesianLayer()` 一个图层 ⇒ **只画第一段**。
            lineSeries {
                flat.forEach { entry ->
                    series(x = entry.series.xs, y = entry.series.ys)
                }
            }
        }
    }
    // ⚠⚠ **一段都画不出来 ⇒ 整个图表都不渲染**（PRD `F-WEAR-44` ⑪ 规则 C）
    //   ⇒ 宁可没有图，**也不留一个画不出东西的空白大图框**（用户看着就是「图坏了」）。
    //   ⚠ 用 `if` 包住（**不是**提前 `return`）⇒ 组合结构稳定、`remember` 不会错位。
    if (flat.isNotEmpty()) {
        CartesianChartHost(
            chart = rememberCartesianChart(
                rememberLineCartesianLayer(
                    // ⚠⚠ **自己提供 line provider** ⇒ 每个来源一个颜色、每段取它所属来源的线
                    //   （Vico 默认那个是「按序列序号取色」⇒ 同一指标会被画成好几种颜色）
                    lineProvider = lineProvider,
                    // ⚠⚠ **横轴 = 数据自身的范围**（不钉死整天 ⇒ 数据铺满整张图）
                    rangeProvider = rangeProvider,
                ),
                startAxis = VerticalAxis.rememberStart(
                    // ⚠⚠⚠ **轴的配色 ⇒ 显式给项目 Material 3 主题色**
                    //   （⚠⚠ 不给 ⇒ 吃 Vico 的默认主题 ⇒ 跟的是「**系统**夜间模式」⇒ 浅色页面上白字）
                    // ⚠ 标签文字 = `onSurface`（深色 ⇒ 浅色背景上看得见）
                    label = axisComponents.label,
                    // ⚠ 轴线 = `outline`
                    line = axisComponents.axisLine,
                    // ⚠ 网格线 = `outlineVariant`（浅灰 ⇒ 不抢眼；⚠ 默认 shape 是实线 ⇒ 不是黑虚线）
                    guideline = axisComponents.guideline,
                    // ⚠ 刻度小线 = `outlineVariant`
                    tick = axisComponents.tick,
                ),
                bottomAxis = HorizontalAxis.rememberBottom(
                    // ⚠⚠⚠ **同上**（x 轴的四个组件**与 y 轴共用同一份** ⇒ 颜色一致）
                    label = axisComponents.label,
                    line = axisComponents.axisLine,
                    guideline = axisComponents.guideline,
                    tick = axisComponents.tick,
                    valueFormatter = CartesianValueFormatter { _, value, _ ->
                        Instant.ofEpochMilli(value.toLong())
                            .atZone(ZoneId.systemDefault())
                            .format(axisFormat)
                    },
                ),
                // ⚠⚠ **不传 legend** ⇒ Vico 的 `Legend` **由图表自己画** ⇒ 画不到图表外面
                //   ⇒ 页面级图例见 [HealthChartLegend]（⚠ 用**同一份**配色 ⇒ 颜色对得上）。
            ),
            modelProducer = producer,
            // ⚠⚠⚠ **缩放 / 滑动状态自己接管**（Vico 默认的 `minZoom = 1` ⇒ 长域卡在屏外 ⇒ 必须滑动）
            //   ⇒ 详见上面 [VICO_POINT_SPACING_DP] 与 `zoomState` 的注释。
            scrollState = scrollState,
            zoomState = zoomState,
            modifier = modifier
                .fillMaxWidth()
                .height(heightDp)
                // ⚠⚠ **左右各留一条小缝**（装探出绘图区的首 / 末刻度 ⇒ 缩放 < 1 时才需要）
                //   ⚠⚠ Vico 给首 / 末刻度各留「刻度宽 ÷ 2」的边距 ⇒ 缩放 < 1 时**两个边距一起被缩小**
                //   ⇒ ⇒ **两边都会探出** ⇒ 只补右边 ⇒ **首刻度仍会被裁**
                //   ⚠ 缝只有 4dp ⇒ 曲线照样铺满整宽（见 [CHART_RIGHT_INSET_DP]）
                .padding(start = CHART_RIGHT_INSET_DP.dp, end = CHART_RIGHT_INSET_DP.dp),
        )
    }
}

/**
 * **图表调色板的槽位角色**（⚠ **顺序 = 颜色槽位顺序** ⇒ 槽位 0 / 1 / 2 … 对应这里的第 0 / 1 / 2 项）。
 *
 * ## ⚠⚠ 为什么要有这一层「角色」（而不是直接写死 6 个颜色）
 *
 * ① **可 JVM 单测**：调色板长度是**纯数字**（[WEAR_CHART_PALETTE_SIZE]）⇒ 单测能钉死「6 色」
 *    （⚠ `@Composable` 的色板本身在 JVM 单测里调不动 ⇒ 只能把「长度 / 顺序」抽成纯逻辑）；
 * ② ⚠ **顺序 = 槽位顺序**：颜色分配表算出来的下标**直接就是这里的下标**
 *    ⇒ ⇒ **相邻槽位必须明显不同**（见下）。
 *
 * ## ⚠⚠ 为什么**相邻槽位**必须明显不同
 *
 * 避撞时冲突的一方会**顺延到下一个空槽**（见 [chartColorAssignmentsOf]）
 * ⇒ ⇒ 撞车的两个来源**大概率落到相邻槽位**
 * ⇒ ⇒ 所以槽位顺序按「色相交替」排：**蓝 → 绿 → 灰 → 红 → 近墨 → 深绿**
 * ⇒ ⇒ 顺延出来的颜色**一眼能分开**（真机反馈：「手表」与「汇总」必须明显不同）。
 */
enum class ChartColorSlot {
    /** 品牌主色（蓝）。 */
    PRIMARY,

    /** 成功色（绿）。 */
    TERTIARY,

    /** 次要文本色（灰）。 */
    SECONDARY,

    /** 危险色（红）。 */
    ERROR,

    /** 正文色（浅色主题近墨 / 深色主题近白）⇒ 与灰**拉开明度**。 */
    ON_SURFACE,

    /** 标签前景色（浅色主题深绿 / 深色主题淡绿）⇒ 与绿**拉开明度**。 */
    ON_TERTIARY_CONTAINER,
}

/**
 * **图表调色板的长度**（= **6 色**）。
 *
 * ## ⚠⚠ 为什么从 4 色加到 6 色（所有者 2026-11-19 真机反馈）
 *
 * 颜色下标 = `哈希 % 调色板长度` ⇒ 4 色 ⇒ **两个来源有 1/4 的概率撞到同一格**
 * ⇒ ⇒ 调色板越大 ⇒ 撞的概率越低（6 色 ⇒ 1/6）
 * ⇒ ⇒ 再配合 [chartColorAssignmentsOf] 的**确定性避撞** ⇒ 同一页里**不会**再有两个来源同色。
 *
 * ⚠ 单测钉死这个数（`ChartColorSlot.entries.size == WEAR_CHART_PALETTE_SIZE`）
 * ⇒ ⇒ 以后有人加第 7 个角色 ⇒ **测试必须失败** ⇒ 不会悄悄把长度改掉。
 */
const val WEAR_CHART_PALETTE_SIZE: Int = 6

/**
 * **图表色板**（**项目主题色** ⇒ 不新增视觉语言、随深浅色自动适配）。
 *
 * ## ⚠⚠ 为什么不用 Vico 自带的色板
 *
 * - `LocalVicoTheme` 是**库内 private**（`javap` 实测：
 *   `private static final ProvidableCompositionLocal<VicoTheme> LocalVicoTheme`）⇒ **不能 import**；
 * - `VicoTheme.Light` / `VicoTheme.Dark` 走的 `Companion` **是 internal**（`javap` 实测：
 *   `Cannot access 'companion object Companion : Any': it is internal in VicoTheme`）⇒ **外部也拿不到**。
 *
 * ⇒ ⇒ 用**本项目自己的 Material 3 主题色**（⚠ 角色与顺序见 [ChartColorSlot]）
 * ⇒ ⇒ **6 个色相/明度都不同**的角色 ⇒ 两个来源就能分清 ⇒ 图表跟着 App 主题走。
 *
 * ⚠ **图表与页面级图例必须用同一份**（[wearChartPalette]）⇒ 颜色才对得上。
 */
@Composable
fun wearChartPalette(): List<Color> {
    val scheme = MaterialTheme.colorScheme
    // ⚠⚠ **顺序 = [ChartColorSlot] 的顺序** ⇒ 槽位下标与颜色一一对应
    //   ⚠ 相邻槽位色相/明度**明显不同** ⇒ 避撞顺延出来的颜色也分得清
    return ChartColorSlot.entries.map { slot ->
        when (slot) {
            ChartColorSlot.PRIMARY -> scheme.primary
            ChartColorSlot.TERTIARY -> scheme.tertiary
            ChartColorSlot.SECONDARY -> scheme.secondary
            ChartColorSlot.ERROR -> scheme.error
            ChartColorSlot.ON_SURFACE -> scheme.onSurface
            ChartColorSlot.ON_TERTIARY_CONTAINER -> scheme.onTertiaryContainer
        }
    }
}

/**
 * **纯函数：该页的图例条目**（= 按**设备级**去重；纯逻辑 ⇒ 可 JVM 单测）。
 *
 * ## ⚠⚠ 为什么按「设备级」去重（所有者 2026-11-19 真机截图反馈）
 *
 * 真机截图：图例里三个条目**名字一模一样**（都是「HUAWEI WATCH GT 3 Pro-02D」）
 * ⇒ 因为手表的**心率 / 血氧 / 步数 / 距离**是**四个不同的 sourceId**（channel 不同）
 * ⇒ ⇒ 用户**分不出区别** ⇒ 图例**还挤成一团**（文字竖排 + 被截断）。
 *
 * ⇒ ⇒ **按设备级身份去重**（[chartSourceColorKeyOf]）⇒ **同一台设备只留一条**
 * ⇒ ⇒ 显示名取**第一个出现**的那条（⚠ `distinctBy` 保留**首次出现**的 ⇒ 顺序稳定）。
 *
 * ⚠⚠ **只改图例**，**数据层的来源身份一个字都不改**（channel 是「手机五条链不混算」的依据 ⇒ `F-WEAR-25`）。
 *
 * @param lines 该页出现过的来源（⚠ 允许同一个设备出现**多次**（不同 channel））。
 * @return 每个**设备**一条（顺序 = 第一次出现的先后）。
 */
fun chartLegendLinesOf(lines: List<HealthChartSourceLine>): List<HealthChartSourceLine> =
    lines.distinctBy { chartSourceColorKeyOf(it.sourceId) }

/**
 * **页面级图例**（颜色 → 来源名）。
 *
 * ## ⚠⚠ 为什么不用 Vico 自带的图例
 *
 * - Vico 的 `rememberHorizontalLegend` 产出的 `Legend` **由图表自己画**（`CartesianChart` 的 `legend` 参数）
 *   ⇒ **画不到图表外面** ⇒ 做不到「**全页只有一个图例**」（所有者 2026-11-19 裁定）；
 * - 它的类型参数 `<M : MeasuringContext, D : DrawingContext>` 在「先建图例、后建图表」的写法下**推不出来**
 *   （`javap` 实测：`rememberHorizontalLegend-2iUBClk` 的 M/D 只出现在返回值上 ⇒ 没有期望类型可推）。
 *
 * ⇒ ⇒ **自己画**：`● 颜色 + 来源名`。
 *
 * ## ⚠⚠ 排版：**FlowRow**（放不下就换行）
 *
 * 真机截图：图例**横向排不下** ⇒ 后面的条目被挤成一团（文字**竖排** + 被**截断**）
 * ⇒ ⇒ 改用 [FlowRow]（`androidx.compose.foundation.layout.FlowRow`）
 * ⇒ ⇒ **放不下自动换行** ⇒ 不再竖排、不再截断。
 * ⚠ 名字太长 ⇒ [Text] **不设 `maxLines`** ⇒ **换行**显示（而不是被切掉半截）。
 *
 * ## ⚠⚠ 色标：**长方形色块**（不是圆点）
 *
 * 真机反馈：「标识颜色的那个小点**太小、不显眼**」⇒ 改成 **14dp × 10dp 的圆角长方形色块**
 * （圆角 2dp ⇒ 贴合 Material 3 形状、别太尖）⇒ 面积 ≈ 旧圆点（8dp）的 **2.75 倍**
 * ⇒ 更显眼、也更像「**色块 = 这条线的颜色**」。
 *
 * ⚠⚠ **色块颜色 = 该来源折线的颜色**（**同一份页级分配表** + 同一份 [wearChartPalette]
 * ⇒ 逐位一致 ⇒ 用户看色块就知道线上是什么颜色）。
 *
 * ## ⚠ 颜色必须与图表**同一份**
 *
 * ⚠⚠ **页面层算一次**（在「该页出现的来源集合」上 ⇒ 见 [chartColorAssignmentsOf]）
 * ⇒ **图例与所有图表共用** ⇒ ⇒ 两个来源**不会**撞到同一格
 * （真机反馈：「手表」与「汇总」同色 ⇒ 分不出来）。
 *
 * @param lines 该页出现过的来源（⚠ 建议先过 [chartLegendLinesOf] ⇒ **按设备去重**）。
 * @param modifier 修饰符。
 * @param palette 调色板（⚠ **必须与图表用的是同一份**）。
 * @param colorAssignments **页级颜色分配表**（⚠ 见 [chartColorAssignmentsOf]；⚠ **必须与图表同一份**）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HealthChartLegend(
    lines: List<HealthChartSourceLine>,
    modifier: Modifier = Modifier,
    palette: List<Color> = wearChartPalette(),
    colorAssignments: Map<String, Int> = emptyMap(),
) {
    if (lines.isEmpty()) return
    // ⚠ **名字复用 [wearSourceLabel]**（与别处的来源名**同一份口径**）
    //   ⚠ 取不到 ⇒ 退回设备自述名 ⇒ 再取不到 ⇒ 用来源标识（⚠ 不新增文案键、**绝不编造**）
    val labels = lines.map { line ->
        wearSourceLabel(line.sourceId, line.sourceName) ?: line.sourceName ?: line.sourceId
    }
    // ⚠⚠ **FlowRow** ⇒ 放不下**自动换行**（真机截图：横向排不下 ⇒ 文字竖排 + 被截断）
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(LEGEND_ITEM_SPACING_DP.dp),
        verticalArrangement = Arrangement.spacedBy(LEGEND_ROW_SPACING_DP.dp),
    ) {
        lines.forEachIndexed { index, line ->
            // ⚠⚠ 颜色下标与图表**完全同一套**（页级分配表 ⇒ 见 [chartColorIndexFor]）
            //   ⇒ 图例里的色块 = 线上的颜色 ⇒ ⚠ 两个来源**不会**同色
            val colorIndex = chartColorIndexFor(line.sourceId, colorAssignments, palette.size)
            val color = palette.getOrNull(colorIndex) ?: MaterialTheme.colorScheme.primary
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        // ⚠⚠ **色块**（不是圆点）：长方形 14dp × 10dp + 2dp 小圆角
                        //   ⇒ 面积 ≈ 旧圆点（8dp）的 2.75 倍 ⇒ **够显眼**
                        .size(width = LEGEND_SWATCH_WIDTH_DP.dp, height = LEGEND_SWATCH_HEIGHT_DP.dp)
                        .background(color, RoundedCornerShape(LEGEND_SWATCH_CORNER_RADIUS_DP.dp)),
                )
                Spacer(Modifier.width(LEGEND_SWATCH_LABEL_SPACING_DP.dp))
                Text(
                    text = labels[index],
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // ⚠⚠ **不设 maxLines** ⇒ 名字太长时**换行**（而不是被切掉半截）
                    softWrap = true,
                    // ⚠⚠ `weight(fill = false)` ⇒ 名字只能在**本行剩余宽度**里排 ⇒ 超长就换行
                    //   （⚠ 不加它时 `Row` 会把整段文字按内容宽度顶出去 ⇒ 又是「挤成一团」）
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
    }
}

/**
 * **造一条「线」**（折线色 + 面积色 + 描边）。
 *
 * ⚠ **不用 `rememberLine`**：那个是 @Composable ⇒ **没法在 `map` 里按来源各造一条**
 * ⇒ 这里直接用 Vico 的**公开构造器**（参数与 `rememberLine` 的默认值一致）。
 *
 * @param color 该来源的颜色。
 */
private fun buildChartLine(color: Color): ChartLine {
    val lineArgb = color.toArgb()
    val areaArgb = color.copy(alpha = AREA_FILL_ALPHA).toArgb()
    return ChartLine(
        colorArgb = lineArgb,
        line = LineCartesianLayer.Line(
            fill = LineCartesianLayer.LineFill.single(Fill(lineArgb)),
            stroke = LineCartesianLayer.LineStroke.Continuous(LINE_THICKNESS_DP),
            // ⚠⚠ **面积填充**：折线与 **x 轴基线（y = 0）** 之间用**折线同色**填满
            //   ⚠ `AreaFill.single` 的第二个参数是**图内 y 坐标** ⇒ 0.0 = x 轴基线
            areaFill = LineCartesianLayer.AreaFill.single(Fill(areaArgb)) { 0.0 },
            pointProvider = null,
            pointConnector = LineCartesianLayer.PointConnector.Sharp,
            dataLabel = null,
            dataLabelPosition = Position.Vertical.Top,
            dataLabelValueFormatter = CartesianValueFormatter.Default,
            dataLabelRotationDegrees = 0f,
        ),
    )
}

/**
 * **内部**：一条线 = 绘制实例 + 它自己的颜色（ARGB；图例的色块要用）。
 */
private data class ChartLine(
    val colorArgb: Int,
    val line: LineCartesianLayer.Line,
)

/**
 * **面积填充的不透明度**（= 折线色上叠的 alpha）。
 *
 * ⚠ 20%：能看出「这是一块面积」，又不会盖过折线本身。
 */
private const val AREA_FILL_ALPHA: Float = 0.2f

/**
 * **折线的粗细**（dp）。
 *
 * ⚠ 2dp：手表屏幕窄 ⇒ 太细会看不见。
 */
private const val LINE_THICKNESS_DP: Float = 2f

/**
 * **图例「色块」的宽**（dp）。
 *
 * ⚠⚠ 14dp：真机反馈「小点太小、不显眼」⇒ 改成**加大的长方形色块**（14dp × 10dp）
 * ⇒ 面积 ≈ 旧圆点（8dp）的 **2.75 倍** ⇒ 够显眼。
 */
private const val LEGEND_SWATCH_WIDTH_DP: Int = 14

/**
 * **图例「色块」的高**（dp）。
 *
 * ⚠ 10dp：宽 > 高 ⇒ 像「一小段折线」⇒ 用户一眼知道「**这个颜色 = 那条线的颜色**」。
 */
private const val LEGEND_SWATCH_HEIGHT_DP: Int = 10

/**
 * **图例「色块」的圆角**（dp）。
 *
 * ⚠ 2dp：贴合 Material 3 的形状语言（**别太尖** ⇒ 不做成直角矩形）。
 */
private const val LEGEND_SWATCH_CORNER_RADIUS_DP: Int = 2

/**
 * **图例「色块 ↔ 文字」的间距**（dp）。
 *
 * ⚠ 6dp：色块从 8dp 圆点变成 14dp 色块 ⇒ 间距同步加一点 ⇒ 仍读作**同一个条目**。
 */
private const val LEGEND_SWATCH_LABEL_SPACING_DP: Int = 6

/** 图例「项 ↔ 项」的间距（dp）。 */
private const val LEGEND_ITEM_SPACING_DP: Int = 14

/** 图例「行 ↔ 行」的间距（dp；⚠ `FlowRow` 换行时的行距）。 */
private const val LEGEND_ROW_SPACING_DP: Int = 4

/**
 * **来源 wire 串的分隔符**（与 `core:wearable` 的 `DataSourceId.SEPARATOR` 同值）。
 *
 * ⚠ wire 串 = `KIND|vendorId|deviceId|channel`（⚠ **第 4 段是 channel**）。
 */
private const val WIRE_SEPARATOR = "|"

/** **来源 wire 串的段数**（`KIND|vendorId|deviceId|channel` ⇒ 4 段）。 */
private const val WIRE_PART_COUNT = 4

/**
 * **设备级身份 = 前三段**（`KIND|vendorId|deviceId` ⇒ **去掉 channel**）。
 *
 * ⚠⚠ 颜色 key / 图例条目都按它归并 ⇒ **同一台设备 = 同一个颜色 = 一个图例条目**。
 */
private const val DEVICE_LEVEL_PART_COUNT = 3

/** 横轴时间格式（时:分）。 */
private val CANVAS_HM_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

/** 横轴时间格式（**跨天**时用：月-日 时:分）。 */
private val CANVAS_DATE_TIME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)
