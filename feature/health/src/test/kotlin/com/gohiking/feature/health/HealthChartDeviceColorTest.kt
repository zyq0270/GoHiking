package com.gohiking.feature.health

import com.patrykandpatrick.vico.core.common.data.MutableExtraStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **「设备级颜色 key + 图例归并 + 横轴收缩到数据范围」的纯逻辑回归**（2026-11-19 所有者真机截图反馈）。
 *
 * ## ⚠ 这份测试钉死的六件事
 *
 * 1. **颜色 key = 设备级身份**（wire 串的**前三段** ⇒ 去掉 channel）
 *    ⇒ 手表的 **4 个 channel 归并成同一个 key**（⇒ 4 种颜色 + 4 个同名图例条目的根因）；
 * 2. **手机的 5 条链归并成同一个 key**（`PHONE_SENSOR|phone||barometer` / `|step-counter` / …）；
 * 3. **融合源**（`FUSED|fused||median`）⇒ **与手表不同** ⇒ 仍是**独立一条**「汇总（中位数）」；
 * 4. **非法 wire 串 ⇒ 原样返回**（不崩、也不瞎猜）；
 * 5. **图例按设备级去重**（4 个手表 sourceId ⇒ **1 个条目**；名字取**第一个出现**的那条）；
 * 6. **横轴收缩到数据范围**（provider **原样透传**模型自己的 minX / maxX；y 轴**基线仍是 0** ⇒ 面积有底）。
 *
 * ## ⚠⚠ 反向验证（改实现 ⇒ 这些测试必须失败）
 *
 * - 把颜色 key 改回用**完整 sourceId**（去掉 `chartSourceColorKeyOf` 的归并）
 *   ⇒ 测试 1 / 2 / 5 **必须失败**；
 * - 把 range provider 改回 `CartesianLayerRangeProvider.fixed(minX = 域左端, maxX = 域右端)`
 *   ⇒ 测试 6 **必须失败**。
 */
class HealthChartDeviceColorTest {

    // ————————————————————————————————— 夹具 —————————————————————————————————

    /** 真机的手表（2026-11-19 截图里那台）：设备标识 `huawei-watch` + 设备号 `gt3pro-02d`。 */
    private val watchDeviceId = "gt3pro-02d"

    /** 手表的**四个 channel**（心率 / 血氧 / 步数 / 距离）⇒ **四个不同的 sourceId**。 */
    private val watchHeartRate = "WEARABLE|huawei-watch|$watchDeviceId|heart-rate"
    private val watchSpo2 = "WEARABLE|huawei-watch|$watchDeviceId|spo2"
    private val watchSteps = "WEARABLE|huawei-watch|$watchDeviceId|steps"
    private val watchDistance = "WEARABLE|huawei-watch|$watchDeviceId|distance"

    /** 手机的**五条链**（⚠ 各自的 channel 不同 ⇒ 前三段相同）。 */
    private val phoneBarometer = "PHONE_SENSOR|phone||barometer"
    private val phoneStepCounter = "PHONE_SENSOR|phone||step-counter"
    private val phoneGps = "PHONE_SENSOR|phone||gps"
    private val phoneHeartRate = "PHONE_SENSOR|phone||heart-rate"
    private val phoneManual = "PHONE_SENSOR|phone||manual"

    /** 融合源（多源取中位数）。 */
    private val fused = "FUSED|fused||median"

    /** 真机截图里的设备自述名（⚠ 四个 channel **同名** ⇒ 图例里看起来一模一样）。 */
    private val watchName = "HUAWEI WATCH GT 3 Pro-02D"

    /** 造一条「来源线」（图例去重只用到 sourceId / sourceName ⇒ 段可以随便给）。 */
    private fun line(sourceId: String, sourceName: String? = watchName) = HealthChartSourceLine(
        sourceId = sourceId,
        sourceName = sourceName,
        series = listOf(HealthChartSeries(xs = listOf(0.0, 1.0), ys = listOf(60.0, 61.0))),
    )

    // ————————————————————————————————— 断言 —————————————————————————————————

    @Test
    fun `手表的四个channel归并成同一个颜色key`() {
        val keys = listOf(watchHeartRate, watchSpo2, watchSteps, watchDistance)
            .map { chartSourceColorKeyOf(it) }

        // ⚠⚠ **四个 sourceId 归并成 1 个 key**（= 去掉 channel 的前三段）
        assertEquals("手表的 4 个 channel ⇒ 只有 1 个 key", 1, keys.toSet().size)
        assertEquals("key = KIND|vendorId|deviceId", "WEARABLE|huawei-watch|$watchDeviceId", keys.first())
        // ⚠ 归并后 ⇒ 颜色下标也必须一样（同一台设备 ⇒ 同一个颜色）
        val indexes = listOf(watchHeartRate, watchSpo2, watchSteps, watchDistance)
            .map { chartSourceColorIndexOf(it, 8) }
        assertEquals("同一台设备 ⇒ 同一个颜色下标", 1, indexes.toSet().size)
    }

    @Test
    fun `手机五条链归并成同一个颜色key`() {
        val keys = listOf(phoneBarometer, phoneStepCounter, phoneGps, phoneHeartRate, phoneManual)
            .map { chartSourceColorKeyOf(it) }

        assertEquals("手机的 5 条链 ⇒ 只有 1 个 key", 1, keys.toSet().size)
        // ⚠ 手机没有 deviceId ⇒ 第三段是空串（⇒ key = `PHONE_SENSOR|phone|`）
        assertEquals("key = KIND|vendorId|（deviceId 空）", "PHONE_SENSOR|phone|", keys.first())
    }

    @Test
    fun `融合源与手表不同 仍是独立一条`() {
        val watchKey = chartSourceColorKeyOf(watchHeartRate)
        val fusedKey = chartSourceColorKeyOf(fused)

        assertNotEquals("融合源不能并进手表", watchKey, fusedKey)
        assertEquals("融合源的 key = FUSED|fused|", "FUSED|fused|", fusedKey)
        // ⚠ 归并后 ⇒ 图例里**融合源自己一条**（显示名「汇总（中位数）」由 UI 层给）
        val legend = chartLegendLinesOf(
            listOf(line(watchHeartRate), line(watchSpo2), line(fused, sourceName = null)),
        )
        assertEquals("手表一条 + 融合源一条", 2, legend.size)
        assertEquals("融合源那条保留自己的 sourceId", fused, legend[1].sourceId)
    }

    @Test
    fun `非法wire串原样返回 不崩`() {
        // ⚠ 段数不对（不是 wire 串）⇒ 原样返回
        assertEquals("一段", "unknown", chartSourceColorKeyOf("unknown"))
        assertEquals("两段", "FUSED|fused", chartSourceColorKeyOf("FUSED|fused"))
        assertEquals("五段", "A|B|C|D|E", chartSourceColorKeyOf("A|B|C|D|E"))
        // ⚠ 空串也不崩
        assertEquals("空串", "", chartSourceColorKeyOf(""))
        // ⚠ 非法串**自己一个颜色**（不许跟别人合并）
        assertNotEquals(
            "非法串不许和手表合并",
            chartSourceColorKeyOf(watchHeartRate),
            chartSourceColorKeyOf("unknown"),
        )
    }

    @Test
    fun `图例按设备级去重 四个手表sourceId只留一条`() {
        val legend = chartLegendLinesOf(
            listOf(
                line(watchHeartRate),
                line(watchSpo2),
                line(watchSteps),
                line(watchDistance),
            ),
        )

        // ⚠⚠ **4 个 sourceId ⇒ 1 个图例条目**（真机截图里它们挤成一团）
        assertEquals("手表只留一条", 1, legend.size)
        // ⚠ 名字取**第一个出现**的那条（`distinctBy` 保留首次出现 ⇒ 顺序稳定）
        assertEquals("保留第一条的 sourceId", watchHeartRate, legend.first().sourceId)
        assertEquals("保留第一条的名字", watchName, legend.first().sourceName)
    }

    @Test
    fun `图例按设备级去重 手机和手表和融合源各一条`() {
        val legend = chartLegendLinesOf(
            listOf(
                line(watchHeartRate),
                line(watchSteps),
                line(phoneBarometer),
                line(phoneStepCounter),
                line(fused, sourceName = null),
            ),
        )

        assertEquals("手表一条 + 手机一条 + 融合源一条", 3, legend.size)
        assertEquals(
            "按第一次出现的顺序",
            listOf(watchHeartRate, phoneBarometer, fused),
            legend.map { it.sourceId },
        )
    }

    @Test
    fun `横轴收缩到数据范围 原样透传模型自己的x范围`() {
        val provider = chartRangeProviderOf(1_000L, 2_000L)
        val store = MutableExtraStore()

        // ⚠⚠ **原样透传**模型自己的 minX / maxX（= 数据的范围）
        //   ⇒ **不是**域的两端（真机反馈：横轴不许再钉死整天）
        assertEquals("minX = 模型自己的 minX", 10.0, provider.getMinX(10.0, 20.0, store), 0.0)
        assertEquals("maxX = 模型自己的 maxX", 20.0, provider.getMaxX(10.0, 20.0, store), 0.0)
        // ⚠⚠ 换一组模型范围 ⇒ 依然原样透传（⇒ 横轴跟着数据走）
        assertEquals("minX 跟着数据走", 1_700_000_000_000.0, provider.getMinX(1_700_000_000_000.0, 1_700_000_600_000.0,
            store), 0.0)
        assertEquals("maxX 跟着数据走", 1_700_000_600_000.0, provider.getMaxX(1_700_000_000_000.0, 1_700_000_600_000.0,
            store), 0.0)
        // ⚠ **域的两端**不许再被当成固定值（否则又回到「铺满整天」）
        assertNotEquals("不许等于域的左端", 1_000.0, provider.getMinX(10.0, 20.0, store), 0.0)
        assertNotEquals("不许等于域的右端", 2_000.0, provider.getMaxX(10.0, 20.0, store), 0.0)
    }

    @Test
    fun `y轴基线仍然是0 面积填充有底 上界跟着模型`() {
        val provider = chartRangeProviderOf(1_000L, 2_000L)
        val store = MutableExtraStore()

        // ⚠⚠ **minY = 0**（不是模型自己的 minY）⇒ 面积填充**有底**（= x 轴那条线）
        assertEquals("minY = 0", 0.0, provider.getMinY(50.0, 80.0, store), 0.0)
        // ⚠ 上界 = **模型自己的 maxY**（= 自动上界）
        assertEquals("maxY = 模型自己的 maxY", 80.0, provider.getMaxY(50.0, 80.0, store), 0.0)
        // ⚠ 全 0 ⇒ 给 1.0（避免 y 范围退化成 [0,0] ⇒ 除零 ⇒ 图画不出来）
        assertTrue("全 0 时上界不能是 0", provider.getMaxY(0.0, 0.0, store) > 0.0)
    }
}
