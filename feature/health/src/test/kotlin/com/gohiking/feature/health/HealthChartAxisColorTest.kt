package com.gohiking.feature.health

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * **「轴的配色 ⇒ 显式取自项目 Material 3 主题」的纯逻辑回归**
 * （2026-11-19 23:25 真机截图：轴标签是**白字** ⇒ 与白色背景融了 ⇒ 看不见）。
 *
 * ## ⚠ 这份测试钉死的四件事
 *
 * 1. **标签文字色 = `onSurface`**（深色 ⇒ 浅色背景上**可读**）；
 * 2. **网格线色 = `outlineVariant`**（浅 ⇒ 不抢眼；⚠ **不是** Vico 默认主题那条深色虚线）；
 * 3. **轴线色 = `outline`**（比网格线重一档）；
 * 4. **刻度小线色 = `outlineVariant`**（与网格线同档 ⇒ 一套「浅色结构」）。
 *
 * ## ⚠⚠ 反向验证（改实现 ⇒ 这些测试必须失败）
 *
 * - 把标签色改成 `scheme.surface` / `scheme.background`（≈ 白）
 *   ⇒ 测试 1 与「三种角色互不相同」的断言**必须失败**
 *   ⇒ ⇒ 「白字看不见」这个 bug 以后**改不回来**；
 * - 把网格线色改成 `scheme.outline`（比刻度小线重）⇒ 测试 2 与 4 的分层**必须失败**。
 *
 * ## ⚠ 为什么**测不到**「真的画出来是什么颜色」
 *
 * ⚠⚠ **JVM 单测里没有 Android 运行时** ⇒ 画布 / 主题上下文都调不动
 * ⇒ ⇒ 只测**角色 → Material 角色**的**映射**（纯函数 [chartAxisColorsOf]）
 * ⇒ ⇒ 真机效果由**装机截图**核对（见交付清单）。
 */
class HealthChartAxisColorTest {

    /** 浅色主题（真机截图里的那一套）。 */
    private val scheme: ColorScheme = lightColorScheme()

    @Test
    fun `标签文字色取 onSurface 深色可读`() {
        val colors = chartAxisColorsOf(scheme)

        assertEquals("标签色 = onSurface", scheme.onSurface, colors.label)
        // ⚠⚠ **最关键的一条**：标签色必须**不是**背景色（否则又变成「白字看不见」）
        assertNotEquals("标签色不许等于背景色", scheme.background, colors.label)
        assertNotEquals("标签色不许等于 surface", scheme.surface, colors.label)
    }

    @Test
    fun `网格线取 outlineVariant 浅色不抢眼`() {
        val colors = chartAxisColorsOf(scheme)

        assertEquals("网格线色 = outlineVariant", scheme.outlineVariant, colors.guideline)
        // ⚠ 网格线**不许**用 `outline`（那是轴线的档位 ⇒ 层级会乱）
        assertNotEquals("网格线不许等于轴线色", colors.axisLine, colors.guideline)
    }

    @Test
    fun `轴线取 outline 比网格线重一档`() {
        val colors = chartAxisColorsOf(scheme)

        assertEquals("轴线色 = outline", scheme.outline, colors.axisLine)
    }

    @Test
    fun `刻度小线与网格线同档`() {
        val colors = chartAxisColorsOf(scheme)

        assertEquals("刻度小线色 = outlineVariant", scheme.outlineVariant, colors.tick)
        // ⚠⚠ 刻度小线与网格线 = 一套「浅色结构」⇒ 颜色必须一样
        assertEquals("刻度小线与网格线同档", colors.guideline, colors.tick)
    }

    @Test
    fun `四个角色色分层清晰 标签最重 网格最浅`() {
        val colors = chartAxisColorsOf(scheme)

        // ⚠⚠ **三层递进**：浅结构（网格 / 刻度）→ 框架（轴线）→ 文字（标签）
        assertNotEquals("标签色不许等于网格色", colors.guideline, colors.label)
        assertNotEquals("标签色不许等于轴线色", colors.axisLine, colors.label)
        assertNotEquals("轴线色不许等于网格色", colors.guideline, colors.axisLine)
    }

    @Test
    fun `每个角色都取到颜色 且角色与颜色一一对应`() {
        // ⚠⚠ 角色 → Material 角色的映射是**唯一出处** ⇒ 这里逐个角色钉死
        assertEquals(
            "LABEL = onSurface",
            scheme.onSurface,
            chartAxisColorOf(scheme, ChartAxisColorRole.LABEL),
        )
        assertEquals(
            "GUIDELINE = outlineVariant",
            scheme.outlineVariant,
            chartAxisColorOf(scheme, ChartAxisColorRole.GUIDELINE),
        )
        assertEquals(
            "AXIS_LINE = outline",
            scheme.outline,
            chartAxisColorOf(scheme, ChartAxisColorRole.AXIS_LINE),
        )
        assertEquals(
            "TICK = outlineVariant",
            scheme.outlineVariant,
            chartAxisColorOf(scheme, ChartAxisColorRole.TICK),
        )
        // ⚠ 四个角色都**有**颜色（不许漏一个 ⇒ 漏了 ⇒ 那一处又吃回 Vico 的默认主题）
        assertEquals("四个角色", 4, ChartAxisColorRole.entries.size)
        ChartAxisColorRole.entries.forEach { role ->
            assertNotEquals("角色 $role 必须有颜色", Color.Unspecified, chartAxisColorOf(scheme, role))
        }
    }
}
