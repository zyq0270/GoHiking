package com.gohiking.core.designsystem.component.wear

import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.FusedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **融合（汇总）源的显示名分档**（所有者 2026-11-19：「汇总值也算是来源的一种」）。
 *
 * ## 为什么这条要有单测
 *
 * ⚠ 融合源的 `sourceName` 快照是 **null** ⇒ 显示名**只能**由 UI 按
 *   `kind == FUSED` + wire 的**第 4 段**（= 融合方法名）本地化出来。
 * ⚠ 之前这里是**固定**返回「汇总（中位数）」⇒ 一旦加了「取最大值 / 取最小值」两种融合，
 *   界面会把「取最大值」的值显示成「汇总（中位数）」⇒ **来源说谎了**（比数值本身更糟）。
 * ⇒ ⇒ 把「**方法名 ⇒ 显示名**」这条映射钉死在这里。
 *
 * ⚠ 渲染本身（Compose）测不了（本模块只有 JVM 单测）⇒ 把**映射口径**抽成纯函数钉死。
 */
class WearFusedSourceLabelTest {

    @Test
    fun `中位数 最大值 最小值 各有各的显示名`() {
        assertEquals(
            CoreR.string.wear_source_fused_median,
            fusedSourceLabelRes(FusedSource.MEDIAN_CHANNEL),
        )
        assertEquals(
            CoreR.string.wear_source_fused_max,
            fusedSourceLabelRes(FusedSource.MAX_CHANNEL),
        )
        assertEquals(
            CoreR.string.wear_source_fused_min,
            fusedSourceLabelRes(FusedSource.MIN_CHANNEL),
        )
    }

    @Test
    fun `三档显示名互不相同`() {
        val res = listOf(
            fusedSourceLabelRes(FusedSource.MEDIAN_CHANNEL),
            fusedSourceLabelRes(FusedSource.MAX_CHANNEL),
            fusedSourceLabelRes(FusedSource.MIN_CHANNEL),
        )
        assertEquals("三档不能重名（重名 ⇒ 界面说谎）", res.size, res.toSet().size)
    }

    @Test
    fun `wire 的第四段决定显示名`() {
        // ⚠ 判据只有两条：`kind == FUSED` + wire 的第 4 段（方法名）
        assertEquals(
            CoreR.string.wear_source_fused_max,
            fusedSourceLabelRes(DataSourceId.fromWire("FUSED|fused||max")?.channel),
        )
        assertEquals(
            CoreR.string.wear_source_fused_min,
            fusedSourceLabelRes(DataSourceId.fromWire("FUSED|fused||min")?.channel),
        )
        assertEquals(
            CoreR.string.wear_source_fused_median,
            fusedSourceLabelRes(DataSourceId.fromWire("FUSED|fused||median")?.channel),
        )
    }

    @Test
    fun `不认识的方法退到汇总那一档 不崩也不空`() {
        // ⚠ 未知方法（老版本 / 未来版本写了新方法名）⇒ 必须给一个**说得过去的名字**
        //   （不许抛异常、也不许返回空串 ⇒ 空串会让来源那一行什么都不显示）
        val fallback = fusedSourceLabelRes("brand-new-method")
        assertEquals(CoreR.string.wear_source_fused, fallback)
        assertEquals(CoreR.string.wear_source_fused, fusedSourceLabelRes(null))
        assertEquals(CoreR.string.wear_source_fused, fusedSourceLabelRes(""))
        assertTrue("兜底文案资源必须存在", fallback != 0)
    }
}
