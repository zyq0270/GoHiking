package com.gohiking.core.designsystem.component.wear

import com.gohiking.core.wearable.arbitration.MetricClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * **「有值才显示单位」**（PRD `F-WEAR-36` ⑤；所有者 2026-11-19 真机验收反馈：「所有指标都没显示单位」）。
 *
 * ## 为什么这条要有单测
 *
 * 单位**只从 `MetricClass.unitRes()` 取**（一处口径）⇒ 界面层只负责「**要不要把单位显示出来**」。
 * ⚠ 这一步曾经**整个漏掉**（[WearMetricRow] 只渲染了值 ⇒ 健康页一屏指标全都没有单位）
 * ⇒ ⇒ 把「**有值 ⇒ 显示单位 / 没值 ⇒ 不显示单位**」钉死在这里。
 *
 * ⚠ 「没值就不显示单位」也是红线：**「无数据 bpm」是鬼话**；说明文字后面也不该缀单位。
 */
class WearMetricUnitTest {

    @Test
    fun `有值就显示单位`() {
        val entry = WearMetricEntry(
            metric = MetricClass.HEART_RATE,
            value = "73",
            unit = "bpm",
        )

        assertEquals("bpm", unitOf(entry))
    }

    @Test
    fun `没有值就不显示单位`() {
        val entry = WearMetricEntry(
            metric = MetricClass.HEART_RATE,
            value = null,
            unit = "bpm",
        )

        // ⚠ 没有值 ⇒ 单位**一起**不显示（不然就是「无数据 bpm」）
        assertNull(unitOf(entry))
    }

    @Test
    fun `单位为空串时不显示`() {
        val entry = WearMetricEntry(
            metric = MetricClass.STEPS,
            value = "1234",
            unit = "",
        )

        assertNull(unitOf(entry))
    }

    @Test
    fun `没有单位时不显示`() {
        val entry = WearMetricEntry(
            metric = MetricClass.STEPS,
            value = "1234",
            unit = null,
        )

        assertNull(unitOf(entry))
    }
}
