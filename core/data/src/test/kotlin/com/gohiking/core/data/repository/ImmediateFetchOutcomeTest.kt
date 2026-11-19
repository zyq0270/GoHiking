package com.gohiking.core.data.repository

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * **即时取数的结果判定**（PRD `F-WEAR-49` ②）。
 *
 * ## 钉死什么
 *
 * ⚠ 「没取到数据」有**三种成因不同**的情况 ⇒ 用户**该做的事**也不同
 * ⇒ 判定口径必须是**纯函数**（不掺界面、不掺重试）⇒ 可 JVM 单测。
 *
 * ⚠ 判定**顺序**不能换：先看连没连 ⇒ 再看支不支持按需取 ⇒ 最后才看取没取到。
 */
class ImmediateFetchOutcomeTest {

    @Test
    fun `没连上就是没连上`() {
        assertEquals(
            ImmediateFetchOutcome.NOT_CONNECTED,
            immediateFetchOutcomeOf(connected = false, supportsFetch = true, fetched = true),
        )
        assertEquals(
            ImmediateFetchOutcome.NOT_CONNECTED,
            immediateFetchOutcomeOf(connected = false, supportsFetch = false, fetched = false),
        )
    }

    @Test
    fun `推流型设备不支持按需取 不是失败`() {
        assertEquals(
            ImmediateFetchOutcome.NOT_SUPPORTED,
            immediateFetchOutcomeOf(connected = true, supportsFetch = false, fetched = false),
        )
    }

    @Test
    fun `连上了又取到了`() {
        assertEquals(
            ImmediateFetchOutcome.FETCHED,
            immediateFetchOutcomeOf(connected = true, supportsFetch = true, fetched = true),
        )
    }

    @Test
    fun `连上了却没取到 表息屏`() {
        assertEquals(
            ImmediateFetchOutcome.MISSED,
            immediateFetchOutcomeOf(connected = true, supportsFetch = true, fetched = false),
        )
    }
}
