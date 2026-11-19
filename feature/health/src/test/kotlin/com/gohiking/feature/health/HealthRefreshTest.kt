package com.gohiking.feature.health

import com.gohiking.core.data.repository.ImmediateFetchOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **手动刷新**的口径（PRD `F-WEAR-49` ②③）。
 *
 * ## 钉死什么
 *
 * ① 刷新**真的做点事**：重读库 + 请求一次即时取数（**不是**只转个圈）；
 * ② **失败也要收起并给出提示** ⇒ 口径函数**不抛异常**（取消除外）
 *   ⇒ 调用方（ViewModel）在 `finally` 里落回「不在刷新中」⇒ **界面不会卡住**；
 * ③ **没连上 / 推流型设备不提示**（前者页头有连接状态、后者不是失败）⇒ 不制造噪音。
 *
 * ⚠ 用 `runBlocking`（**不需要** coroutines-test）⇒ 纯 JVM 单测。
 */
class HealthRefreshTest {

    @Test
    fun `取到了就重读库 不用提示`() = runBlocking {
        var fetched = 0
        var reloaded = 0

        val notice = runHealthRefresh(
            requestImmediateFetch = {
                fetched++
                ImmediateFetchOutcome.FETCHED
            },
            reloadStoredHistory = { reloaded++ },
        )

        assertEquals("取数请求要真的发出去", 1, fetched)
        assertEquals("库要真的重读一遍", 1, reloaded)
        assertNull("成功不提示", notice)
    }

    @Test
    fun `连上了却没取到 给设备没回数据的提示`() = runBlocking {
        val notice = runHealthRefresh(
            requestImmediateFetch = { ImmediateFetchOutcome.MISSED },
            reloadStoredHistory = { },
        )

        assertEquals(HealthRefreshNotice.NO_DEVICE_DATA, notice)
    }

    @Test
    fun `没连上不提示 推流型设备也不提示`() = runBlocking {
        // ⚠ 没连上 ⇒ 页头本来就显示连接状态 ⇒ 再弹一句只是噪音
        assertNull(
            runHealthRefresh(
                requestImmediateFetch = { ImmediateFetchOutcome.NOT_CONNECTED },
                reloadStoredHistory = { },
            ),
        )
        // ⚠ 推流型设备 ⇒ 数据本来就在实时进来 ⇒ **不是失败**
        assertNull(
            runHealthRefresh(
                requestImmediateFetch = { ImmediateFetchOutcome.NOT_SUPPORTED },
                reloadStoredHistory = { },
            ),
        )
    }

    @Test
    fun `读库失败给失败提示`() = runBlocking {
        val notice = runHealthRefresh(
            requestImmediateFetch = { ImmediateFetchOutcome.FETCHED },
            reloadStoredHistory = { throw IllegalStateException("库读不了") },
        )

        assertEquals(HealthRefreshNotice.FAILED, notice)
    }

    @Test
    fun `取数抛异常当没取到 不往上抛`() = runBlocking {
        var reloaded = 0

        val notice = runHealthRefresh(
            requestImmediateFetch = { throw IllegalStateException("表息屏 ⇒ 命令不回包") },
            reloadStoredHistory = { reloaded++ },
        )

        assertEquals(HealthRefreshNotice.NO_DEVICE_DATA, notice)
        assertEquals("取数挂了也要把库读了", 1, reloaded)
    }

    @Test
    fun `取消异常照抛 不被当成失败吞掉`() {
        var thrown = false
        try {
            runBlocking {
                runHealthRefresh(
                    requestImmediateFetch = { throw CancellationException("页面被关掉了") },
                    reloadStoredHistory = { },
                )
            }
        } catch (c: CancellationException) {
            thrown = true
        }

        assertTrue("取消必须原样抛出（否则协程停不下来）", thrown)
    }
}
