package com.gohiking.feature.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **「页级颜色分配 + 确定性避撞」的纯逻辑回归**（2026-11-19 所有者真机反馈）。
 *
 * ## ⚠⚠ 这份测试钉死的八件事
 *
 * 1. ⚠⚠ **夹具复现真机 bug**：真机上手表与融合源「汇总（中位数）」**颜色下标完全一样**
 *    （4 色调色板 ⇒ 都落在第 1 格 ⇒ 图例里两个色块一模一样 ⇒ 分不出来）；
 * 2. ⚠⚠ **6 色下基础槽仍然撞**（⇒ 光把调色板加大**不够** ⇒ 必须有避撞）；
 * 3. ⚠⚠ **避撞后两个来源拿到不同的下标**（⇒ 同页内不再同色）；
 * 4. ⚠⚠ **避撞规则钉死**：**哈希小的保留原槽**、另一个**顺延到下一个空槽**；
 * 5. ⚠⚠ **确定性**：同一组输入 ⇒ 两次调用结果**逐位一致**；
 * 6. ⚠ **与输入顺序无关**（⇒ 同一组来源 ⇒ 永远同一份分配 ⇒ 跨天 / 跨页一致）；
 * 7. ⚠ **调色板 = 6 色**，且**槽位角色数与之一致**（角色数变了 ⇒ 下标会越界 ⇒ 测试必须失败）；
 * 8. ⚠ **页级分配表优先于哈希下标**；表里没有才回退（⚠ 不崩）；**同一台设备的多个 channel 同色**。
 *
 * ## ⚠⚠ 反向验证（改实现 ⇒ 这些测试必须失败）
 *
 * - 把 `chartColorAssignmentsOf` 去掉（改回「各自算哈希下标」）⇒ 测试 3 / 4 **必须失败**；
 * - 把避撞规则改成「随机挑空槽」⇒ 测试 4 / 5 / 6 **必须失败**（不再确定）；
 * - 把调色板改回 4 色 ⇒ 测试 7 **必须失败**（且测试 1 仍会撞车 ⇒ 真机 bug 复现）。
 */
class HealthChartColorAssignmentTest {

    // ————————————————————————————————— 夹具 —————————————————————————————————

    /**
     * 真机的手表来源（2026-11-19 截图里那台）。
     *
     * ⚠ 设备号 = **设备自述名**（`HUAWEI WATCH GT 3 Pro-02D`）⇒ 设备级 key = wire 串的**前三段**。
     */
    private val watchSourceId = "WEARABLE|huawei-watch|HUAWEI WATCH GT 3 Pro-02D|heart-rate"

    /** 融合源（多源取中位数）⇒ 界面上的显示名是「汇总（中位数）」。 */
    private val fusedSourceId = "FUSED|fused||median"

    /** 手机的传感器链（设备号为空 ⇒ 第三段是空串）。 */
    private val phoneSourceId = "PHONE_SENSOR|phone||barometer"

    /** 手表（设备级 key）。 */
    private val watchKey = chartSourceColorKeyOf(watchSourceId)

    /** 融合源（设备级 key）。 */
    private val fusedKey = chartSourceColorKeyOf(fusedSourceId)

    /** 手机（设备级 key）。 */
    private val phoneKey = chartSourceColorKeyOf(phoneSourceId)

    /** 一组**互不相同**的设备级 key（≤ 调色板长度 ⇒ 必须分得开）。 */
    private val sixKeys = listOf(
        watchKey,
        fusedKey,
        phoneKey,
        "WEARABLE|ring-01|ring01|",
        "WEARABLE|wearable-02|w02|",
        "FUSED|fused2|",
    )

    // ————————————————————————————————— 断言 —————————————————————————————————

    @Test
    fun `夹具复现真机bug 手表与汇总在旧调色板下撞到同一格`() {
        // ⚠⚠⚠ **这就是真机反馈的根因**：颜色下标 = 哈希 % 调色板长度 ⇒ 4 色 ⇒ 1/4 概率撞车
        //   ⇒ 真机上「手表」与「汇总」**正好撞上** ⇒ 图例里两个色块一模一样。
        assertEquals(
            "4 色调色板下手表与汇总必须撞车（= 真机 bug 的根因）",
            chartColorIndexOf(watchKey, 4),
            chartColorIndexOf(fusedKey, 4),
        )
        assertEquals("（都落在第 1 格）", 1, chartColorIndexOf(watchKey, 4))
        // ⚠⚠ **光把调色板加大也不够**：6 色下**基础槽**照样撞 ⇒ 必须有**避撞**
        assertEquals(
            "6 色下基础槽仍然撞（⇒ 必须避撞）",
            chartColorIndexOf(watchKey, 6),
            chartColorIndexOf(fusedKey, 6),
        )
        assertEquals("（都落在第 3 格）", 3, chartColorIndexOf(watchKey, 6))
    }

    @Test
    fun `页级分配后 手表与汇总拿到不同的颜色下标`() {
        val assignments = chartColorAssignmentsOf(
            colorKeys = listOf(watchKey, fusedKey),
            paletteSize = HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE,
        )

        // ⚠⚠⚠ **同页内两个来源不许同色**（真机反馈：分不出来）
        assertNotEquals(
            "手表与汇总不许拿到同一个颜色",
            assignments[watchKey],
            assignments[fusedKey],
        )
        // ⚠ 下标必须在调色板范围内（⚠ 越界 ⇒ 取色时崩溃 / 串色）
        assertTrue(
            "手表的下标越界",
            assignments.getValue(watchKey) in 0 until HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE,
        )
        assertTrue(
            "汇总的下标越界",
            assignments.getValue(fusedKey) in 0 until HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE,
        )
    }

    @Test
    fun `避撞规则钉死 哈希小的保留原槽 另一个顺延到下一个空槽`() {
        val assignments = chartColorAssignmentsOf(
            colorKeys = listOf(watchKey, fusedKey),
            paletteSize = HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE,
        )

        // ⚠⚠ **手表哈希更小** ⇒ 它**保留自己的基础槽**（第 3 格）
        assertEquals("哈希小的保留原槽", 3, assignments[watchKey])
        // ⚠⚠ **汇总顺延到下一个空槽**（第 4 格 ⇒ 循环找空槽）
        assertEquals("另一个顺延到下一个空槽", 4, assignments[fusedKey])
    }

    @Test
    fun `确定性 同一组输入两次调用结果逐位一致`() {
        val first = chartColorAssignmentsOf(sixKeys, HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE)
        val second = chartColorAssignmentsOf(sixKeys, HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE)

        // ⚠⚠ **必须完全一致**（⇒ 跨天 / 跨页 / 重组 ⇒ 颜色不变 ⇒ 用户不用重新记颜色）
        assertEquals("两次调用必须逐位一致", first, second)
    }

    @Test
    fun `与输入顺序无关 同一组来源永远同一份分配`() {
        val forward = chartColorAssignmentsOf(sixKeys, HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE)
        val backward = chartColorAssignmentsOf(sixKeys.reversed(), HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE)

        // ⚠⚠ **集合语义**（内部按哈希排序 ⇒ 顺序无关）
        assertEquals("顺序打乱结果必须一样", forward, backward)
    }

    @Test
    fun `同一页内所有来源互不同色`() {
        val assignments = chartColorAssignmentsOf(sixKeys, HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE)

        // ⚠⚠⚠ **6 个来源 + 6 种颜色 ⇒ 一个都不能撞**
        assertEquals("来源数", sixKeys.size, assignments.size)
        assertEquals(
            "同页内所有来源必须互不同色（实际=$assignments）",
            sixKeys.size,
            assignments.values.toSet().size,
        )
        // ⚠ 而且**每个下标都在调色板范围内**
        assignments.forEach { (key, index) ->
            assertTrue("$key 的下标越界", index in 0 until HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE)
        }
    }

    @Test
    fun `调色板是6色 且槽位角色数与之一致`() {
        // ⚠⚠ **调色板从 4 色加到 6 色**（⇒ 撞车概率从 1/4 降到 1/6；⚠ 再配合避撞 ⇒ 不再同色）
        assertEquals("图表调色板 = 6 色", 6, HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE)
        // ⚠⚠ **槽位角色数必须与调色板长度一致**（⚠ 角色多一个 ⇒ 分配表的下标会越界 ⇒ 取色串色）
        assertEquals(
            "槽位角色数必须 = 调色板长度（角色表与色板要同步改）",
            HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE,
            ChartColorSlot.entries.size,
        )
    }

    @Test
    fun `没有冲突时 保持自己的哈希槽 跨天跨页稳定`() {
        val solo = chartColorAssignmentsOf(listOf(watchKey), HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE)

        // ⚠⚠ **单个来源** ⇒ 必须就是它自己的哈希槽（⇒ 不因为「今天多了一个来源」就乱跳）
        assertEquals("单个来源 = 哈希槽", chartColorIndexOf(watchKey, 6), solo[watchKey])
    }

    @Test
    fun `页级分配表优先于哈希下标 表里没有才回退`() {
        val assignments = chartColorAssignmentsOf(
            colorKeys = listOf(watchKey, fusedKey),
            paletteSize = HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE,
        )

        // ⚠ 表里有 ⇒ **用表里的**（⇒ 图例与图表必然一致）
        assertEquals(
            "表里有 ⇒ 用表里的",
            assignments[watchKey],
            chartColorIndexFor(watchSourceId, assignments, HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE),
        )
        // ⚠⚠ **同一台设备的另一个 channel ⇒ 同一个颜色**（跨指标同色不许被破坏）
        assertEquals(
            "同一台设备的另一个 channel ⇒ 同一个颜色",
            assignments[watchKey],
            chartColorIndexFor(
                "WEARABLE|huawei-watch|HUAWEI WATCH GT 3 Pro-02D|steps",
                assignments,
                HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE,
            ),
        )
        // ⚠ 表里没有 ⇒ **回退到哈希下标**（⚠ 不崩、也不串色）
        assertEquals(
            "表里没有 ⇒ 回退到哈希下标",
            chartColorIndexOf(fusedKey, 6),
            chartColorIndexFor(fusedSourceId, emptyMap(), 6),
        )
    }

    @Test
    fun `来源多于调色板长度时 仍然是确定的`() {
        val many = (0 until 10).map { "WEARABLE|vendor|device$it" }

        val first = chartColorAssignmentsOf(many, HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE)
        val second = chartColorAssignmentsOf(many, HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE)

        // ⚠⚠ **颜色不够分时**（⚠ 现实中不会发生 ⇒ 但绝不能崩、也不能每次刷新都换颜色）
        assertEquals("来源多于颜色数时也必须确定", first, second)
        assertEquals("每个来源都要有槽位", many.size, first.size)
    }

    @Test
    fun `调色板为空时 不崩 返回空表`() {
        assertTrue(
            "空调色板 ⇒ 空表（调用方回退到哈希下标）",
            chartColorAssignmentsOf(sixKeys, 0).isEmpty(),
        )
        assertTrue(
            "空来源集合 ⇒ 空表",
            chartColorAssignmentsOf(emptyList(), HealthCanvasDefaults.WEAR_CHART_PALETTE_SIZE).isEmpty(),
        )
    }
}
