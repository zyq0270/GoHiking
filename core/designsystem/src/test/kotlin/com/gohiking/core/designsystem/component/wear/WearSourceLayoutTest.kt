package com.gohiking.core.designsystem.component.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **「数据来源」那一行的排版口径**（[WEAR_SOURCE_LAYOUT]）。
 *
 * ## ⚠⚠ 为什么这条要有单测（所有者 2026-11-19 真机反馈）
 *
 * 真机反馈：「**『数据来源』那一行文字被折叠（截断）**」—— 设备名很长
 * （"HUAWEI WATCH GT 3 Pro"）⇒ 原来来源只占**半行宽**、而且 `maxLines = 1`
 * ⇒ 文字被截掉 ⇒ 用户**看不到这个数是哪来的**。
 *
 * ⇒ ⇒ 钉死两件事：**来源允许两行** + **来源比指标名宽**（至少三分之二）
 *   ⇒ 谁也不许悄悄改回「半行宽 + 单行」。
 *
 * ⚠ 渲染本身（Compose）**测不了**（本模块只有 JVM 单测，没有 Robolectric / Compose UI 测试）
 *   ⇒ 所以把**排版口径**抽成纯数据，在这里钉死；渲染层照它渲染。
 */
class WearSourceLayoutTest {

    @Test
    fun `来源允许两行 长设备名才读得全`() {
        assertTrue(
            "来源必须允许两行（单行 ⇒ 长设备名被截断）",
            WEAR_SOURCE_LAYOUT.maxLines >= 2,
        )
    }

    @Test
    fun `来源比指标名宽 至少占三分之二`() {
        assertTrue(
            "来源必须比指标名宽",
            WEAR_SOURCE_LAYOUT.sourceWeight > WEAR_SOURCE_LAYOUT.labelWeight,
        )
        val share = WEAR_SOURCE_LAYOUT.sourceWeight /
            (WEAR_SOURCE_LAYOUT.sourceWeight + WEAR_SOURCE_LAYOUT.labelWeight)
        assertTrue(
            "来源至少要占标题行的三分之二（实测设备名约 25 个字符 ⇒ 一行放不下）",
            share >= 2f / 3f,
        )
    }

    @Test
    fun `指标名仍然占一份 不会把来源挤没`() {
        assertEquals(1f, WEAR_SOURCE_LAYOUT.labelWeight, 1e-6f)
        assertEquals(2f, WEAR_SOURCE_LAYOUT.sourceWeight, 1e-6f)
        assertEquals(2, WEAR_SOURCE_LAYOUT.maxLines)
    }
}
