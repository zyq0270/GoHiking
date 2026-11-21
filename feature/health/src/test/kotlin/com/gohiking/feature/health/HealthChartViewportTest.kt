package com.gohiking.feature.health

import com.patrykandpatrick.vico.core.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.core.cartesian.data.CartesianLayerModel
import com.patrykandpatrick.vico.core.cartesian.data.LineCartesianLayerModel
import com.patrykandpatrick.vico.core.cartesian.data.lineSeries
import com.patrykandpatrick.vico.core.common.data.MutableExtraStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * **「整段 x 域一屏看全」的回归测试**（2026-11-19 22:35 真机症状）。
 *
 * ## ⚠⚠⚠ 症状（真机截图）
 *
 * | 图 | 数据范围 | 屏幕上看到的 x 轴 | 判定 |
 * |---|---|---|---|
 * | 步数 / 活动距离 | 15:00 → 18:45（3.75 小时） | 15:00 / 16:00 / 17:00 / 18:00 ⇒ 一屏铺满 | 正常 |
 * | 心率 / 血氧 | 00:00 → 22:30（22.5 小时） | 只看到 00:00 ~ 05:0x ⇒ **后面的数据在屏外 ⇒ 必须滑动** | ✘ |
 *
 * ## ⚠⚠⚠ 根因（**字节码级**证据 ⇒ 不是猜的）
 *
 * `javap` 实测 Vico 2.1.4（`compose-2.1.4.aar` / `core-2.1.4.aar`）：
 *
 * 1. `VicoZoomStateKt.rememberVicoZoomState` 的默认值 =
 *    `initialZoom = Zoom.fixed(1f)`、
 *    `minZoom = Zoom.max(Zoom.fixed(1f), Zoom.Content)`、
 *    `maxZoom = Zoom.max(Zoom.fixed(10f), Zoom.Content)`
 *    ⇒ ⇒ **缩放值被夹在 ≥ 1 ⇒ 缩不下去**；
 * 2. `LineCartesianLayerKt.rememberLineCartesianLayer` 的默认 `pointSpacing = 32f`（dp）
 *    ⇒ ⇒ **一「格」占 32dp**；
 * 3. `CartesianLayerModelKt.getXDeltaGcd` ⇒ **一格 = 各点 x 差分的最大公约数**；
 * 4. `CartesianLayerDimensions$DefaultImpls.getScalableContentWidth` ⇒
 *    **内容宽 = 格数 × 一格的宽**；
 * 5. `MutableCartesianLayerDimensionsKt.scale` ⇒ 缩放**只能乘**一格的宽。
 *
 * ⇒ ⇒ **心率图 45 格 × 32dp = 1440dp ≫ 屏宽 ⇒ 溢出屏幕 ⇒ 必须滑动**；
 * ⇒ ⇒ **步数图 7.5 格 × 32dp = 240dp < 屏宽 ⇒ 恰好一屏**（所以它「看起来正常」）。
 *
 * ## ⚠⚠ 这个测试钉死的是「**算式**」（渲染本身 JVM 测不了）
 *
 * - `chartModelDomainOf` 的数字必须与 **Vico 真实模型**逐位一致（用 Vico 的类实测）；
 * - Vico 默认缩放下：长域**看不全**、短域**看得全**（= 复现真机症状）；
 * - 我们的缩放（`Zoom.Content`）下：**整段域一屏看全**。
 */
class HealthChartViewportTest {

    // ————————————————————————————————————————————————————————————————————————
    // 夹具
    // ————————————————————————————————————————————————————————————————————————

    /** **当天 00:00**（epoch 毫秒）。 */
    private val midnightMs: Long = Instant
        .parse("2026-11-19T00:00:00Z")
        .toEpochMilli()

    /** **半小时**（毫秒）—— 落库的窗口行粒度。 */
    private val halfHourMs: Long = 30 * 60 * 1000L

    /** **一格 = 32dp**（= Vico 的默认 `pointSpacing`）。 */
    private val pointSpacingDp: Float = HealthCanvasDefaults.VICO_POINT_SPACING_DP

    /** **一屏多宽**（dp）—— 真机屏宽减去图表左右留白（≈ 320dp）。 */
    private val viewportWidthDp: Float = 320f

    /**
     * **心率那样的长域**：00:00 → 22:30（45 个半小时格）。
     *
     * ⚠ **三段**（中间有缺测 ⇒ 断线）⇒ 顺带覆盖「**段与段之间那一步也要算进一格**」。
     */
    private val longDomainLines: List<HealthChartSourceLine> = listOf(
        HealthChartSourceLine(
            sourceId = "WATCH|vendor|dev|heart_rate",
            sourceName = "HUAWEI WATCH",
            series = listOf(
                seriesOf(0L..4L),
                seriesOf(20L..24L),
                seriesOf(40L..45L),
            ),
        ),
    )

    /** **步数那样的短域**：15:00 → 19:00（8 个半小时格）。 */
    private val shortDomainLines: List<HealthChartSourceLine> = listOf(
        HealthChartSourceLine(
            sourceId = "WATCH|vendor|dev|steps",
            sourceName = "HUAWEI WATCH",
            series = listOf(seriesOf(30L..38L)),
        ),
    )

    /** 造一段连续的线（`fromStep`..`toStep` = 半小时格的下标）。 */
    private fun seriesOf(steps: LongRange): HealthChartSeries = HealthChartSeries(
        xs = steps.map { (midnightMs + it * halfHourMs).toDouble() },
        ys = steps.map { 70.0 + it },
    )

    // ————————————————————————————————————————————————————————————————————————
    // ① 模型 x 域（= 诊断日志里的「模型域 / 模型点 / 格」）
    // ————————————————————————————————————————————————————————————————————————

    @Test
    fun `模型域 = 喂图行的最早与最晚时刻`() {
        val domain = chartModelDomainOf(longDomainLines)
        assertEquals("x 下界 = 最早那个点", midnightMs.toDouble(), domain.minX, 0.0)
        assertEquals(
            "x 上界 = 最晚那个点",
            (midnightMs + 45 * halfHourMs).toDouble(),
            domain.maxX,
            0.0,
        )
        assertEquals("点数 = 所有段的点加起来", 16, domain.pointCount)
    }

    @Test
    fun `一格 = 各点 x 差分的最大公约数 段与段之间那一步也算`() {
        val domain = chartModelDomainOf(longDomainLines)
        assertEquals("一格 = 半小时", halfHourMs.toDouble(), domain.xStepMs, 0.0)
        assertEquals("域里有 45 格", 45.0, domain.stepCount, 1e-9)
    }

    @Test
    fun `没有线时模型域是空的 不崩`() {
        val domain = chartModelDomainOf(emptyList())
        assertEquals("没有点", 0, domain.pointCount)
        assertEquals("没有格", 0.0, domain.stepCount, 0.0)
    }

    // ————————————————————————————————————————————————————————————————————————
    // ② ⚠⚠ 与 **Vico 真实模型**逐位一致（诊断日志不许说谎）
    // ————————————————————————————————————————————————————————————————————————

    /** Vico 的模型生产者（`Transaction` 是它的内部类 ⇒ 只能通过它造）。 */
    private val producer = CartesianChartModelProducer()

    /** 反射读事务里已追加的图层模型（partial）；⚠ **只在本测试里用**。 */
    private fun partialsOf(
        transaction: CartesianChartModelProducer.Transaction,
    ): List<CartesianLayerModel.Partial> {
        val field = CartesianChartModelProducer.Transaction::class.java
            .getDeclaredField("newPartials")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return field.get(transaction) as List<CartesianLayerModel.Partial>
    }

    /** 把 partial 变成真正的图层模型（= Vico 内部 `getModel` 干的事）。 */
    private fun complete(partial: CartesianLayerModel.Partial): LineCartesianLayerModel =
        partial.complete(MutableExtraStore()) as LineCartesianLayerModel

    @Test
    fun `模型域 与 Vico 真实图层模型逐位一致`() {
        // ⚠⚠ **照抄生产代码的喂法**：一个 `lineSeries { }` 里放所有段（每段一次 `series(...)`）
        val flat = longDomainLines.flatMap { it.series }
        var captured: CartesianChartModelProducer.Transaction? = null
        runBlocking {
            producer.runTransaction {
                captured = this
                lineSeries {
                    flat.forEach { entry ->
                        series(x = entry.xs, y = entry.ys)
                    }
                }
            }
        }
        val layer = complete(partialsOf(requireNotNull(captured)).first())
        val domain = chartModelDomainOf(longDomainLines)

        assertEquals("minX 与 Vico 一致", layer.minX, domain.minX, 0.0)
        assertEquals("maxX 与 Vico 一致", layer.maxX, domain.maxX, 0.0)
        assertEquals(
            "一格（xStep）与 Vico 的 xDeltaGcd 一致",
            // ⚠ Vico 2.1.4 里它是**函数**不是属性（`javap` 的 Kotlin 元数据：只有 `getXDeltaGcd`，没有属性名）
            layer.getXDeltaGcd(),
            domain.xStepMs,
            0.0,
        )
    }

    // ————————————————————————————————————————————————————————————————————————
    // ③ ⚠⚠⚠ 复现真机症状：Vico 默认缩放下长域**看不全**
    // ————————————————————————————————————————————————————————————————————————

    @Test
    fun `Vico 默认缩放下 心率那种长域一屏看不全 这就是必须滑动的根因`() {
        val domain = chartModelDomainOf(longDomainLines)
        val viewport = chartViewportOf(domain, viewportWidthDp, pointSpacingDp)

        // ⚠ Vico 默认：一格 = 32dp ⇒ 内容宽 = 45 × 32 = 1440dp ≫ 屏宽 320dp
        assertEquals("内容宽 = 45 格 × 32dp", 1440f, viewport.contentWidthDp, 0.5f)
        assertTrue("默认缩放下**看不全**", !viewport.defaultFitsOneScreen)
        // ⚠ 320dp ÷ 32dp = 10 格 ⇒ 一屏只放得下 10 格（00:00→05:00）
        assertEquals("一屏只放得下 10 格", 10.0, viewport.defaultVisibleStepCount, 1e-9)
        val visible = chartVisibleRangeMsOf(domain, viewport.defaultVisibleStepCount)
        assertEquals("默认可见范围的左端 = 域的左端", midnightMs, visible.first)
        assertEquals(
            "默认可见范围的右端 = 00:00 + 10 格 = 05:00",
            midnightMs + 10 * halfHourMs,
            visible.last,
        )
        assertTrue(
            "默认可见范围的右端**在域的中段**（后面的数据在屏外）",
            visible.last < midnightMs + 22 * halfHourMs,
        )
    }

    @Test
    fun `Vico 默认缩放下 步数那种短域恰好一屏看全 所以它看起来正常`() {
        val domain = chartModelDomainOf(shortDomainLines)
        val viewport = chartViewportOf(domain, viewportWidthDp, pointSpacingDp)

        assertEquals("短域 = 8 格", 8.0, domain.stepCount, 1e-9)
        assertTrue("默认缩放下**看得全**", viewport.defaultFitsOneScreen)
    }

    // ————————————————————————————————————————————————————————————————————————
    // ④ ✅ 我们的缩放：整段域一屏看全
    // ————————————————————————————————————————————————————————————————————————

    @Test
    fun `我们的缩放下 心率那种长域一屏看全`() {
        val domain = chartModelDomainOf(longDomainLines)
        val viewport = chartViewportOf(domain, viewportWidthDp, pointSpacingDp)

        assertTrue("一屏看全", viewport.fittedFitsOneScreen)
        // ⚠ 缩放值 = 屏宽 ÷ 内容宽 = 320 ÷ 1440 ≈ 0.222（**小于 1** ⇒ minZoom 必须允许 < 1）
        assertEquals("缩放值 < 1（所以 minZoom 必须允许 < 1）", 0.2222f, viewport.fittedZoom, 1e-3f)
        val visible = chartVisibleRangeMsOf(domain, viewport.fittedVisibleStepCount)
        assertEquals("可见范围的左端 = 域的左端", midnightMs, visible.first)
        assertEquals(
            "可见范围的右端 = 域的右端（整段域都在屏内）",
            midnightMs + 45 * halfHourMs,
            visible.last,
        )
    }

    @Test
    fun `我们的缩放下 步数那种短域也铺满整宽`() {
        val domain = chartModelDomainOf(shortDomainLines)
        val viewport = chartViewportOf(domain, viewportWidthDp, pointSpacingDp)

        assertTrue("一屏看全", viewport.fittedFitsOneScreen)
        // ⚠ 短域的内容比屏窄 ⇒ 缩放值 > 1（把内容**放大**到铺满整宽）
        assertTrue("短域要放大才铺满", viewport.fittedZoom > 1f)
        val visible = chartVisibleRangeMsOf(domain, viewport.fittedVisibleStepCount)
        assertEquals("可见范围的右端 = 域的右端", domain.maxX.toLong(), visible.last)
    }

    @Test
    fun `可见范围 = 域的左端 + 可见格数乘一格 且不许超过域的右端`() {
        val domain = chartModelDomainOf(longDomainLines)
        val visible = chartVisibleRangeMsOf(domain, 10.0)
        assertEquals("左端", midnightMs, visible.first)
        assertEquals("右端 = 左端 + 10 格", midnightMs + 10 * halfHourMs, visible.last)
        // ⚠ 可见格数超过整段域 ⇒ **夹到域的右端**（不许画到域外）
        val beyond = chartVisibleRangeMsOf(domain, 1000.0)
        assertEquals("夹到域的右端", domain.maxX.toLong(), beyond.last)
    }

    // ————————————————————————————————————————————————————————————————————————
    // ⑤ 诊断日志的行尾追加
    // ————————————————————————————————————————————————————————————————————————

    @Test
    fun `诊断后缀里能看到模型域和两个可见范围`() {
        val domain = chartModelDomainOf(longDomainLines)
        val viewport = chartViewportOf(domain, viewportWidthDp, pointSpacingDp)
        val text = chartViewportDiagnosticOf(domain, viewport, ZoneId.of("UTC"))

        assertTrue("有模型域：$text", text.contains("模型域=00:00→22:30"))
        assertTrue("有模型点数：$text", text.contains("模型点=16"))
        assertTrue("有格数：$text", text.contains("格=45"))
        assertTrue("有内容宽与屏宽：$text", text.contains("内容宽dp=1440"))
        assertTrue("有默认可见范围：$text", text.contains("默认可见=00:00→05:00"))
        assertTrue("有修正后的可见范围：$text", text.contains("可见=00:00→22:30"))
    }

    // ————————————————————————————————————————————————————————————————————————
    // ⑥ ⚠⚠ 末刻度「探出画布」的补偿（缩放 < 1 ⇒ Vico 的边距被缩小）
    // ————————————————————————————————————————————————————————————————————————

    @Test
    fun `右边留的安全余量很小 曲线照样铺满整宽`() {
        // ⚠ 余量必须**很小** ⇒ 留太多 ⇒ 曲线右边空一截 ⇒ 用户会说「没铺满」
        assertEquals("余量只有 4dp", 4f, HealthCanvasDefaults.CHART_RIGHT_INSET_DP, 0f)
        assertTrue("余量远小于屏宽", HealthCanvasDefaults.CHART_RIGHT_INSET_DP < viewportWidthDp / 20f)
    }

    @Test
    fun `一屏多宽的估算 = 屏幕宽减图表左右留白`() {
        assertEquals(324f, chartViewportWidthDpOf(360), 0.01f)
    }
}
