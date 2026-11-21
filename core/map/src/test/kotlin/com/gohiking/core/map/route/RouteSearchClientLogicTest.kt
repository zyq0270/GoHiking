// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.map.route

import com.gohiking.core.common.result.GhError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RouteSearchClient 的可测判定逻辑（纯函数，不依赖高德 SDK / Context / 协程运行时）。
 * 覆盖 F-BLIND-03「只取 1 条」的请求参数规格 与 F-BLIND-04「超时不当取消上抛」的语义。
 */
class RouteSearchClientLogicTest {

    // ---- walkRouteSingle 只请求 1 条的参数断言 ----

    @Test
    fun walkRouteSingle_只请求1条_不设置备选与多路径(): Unit {
        val spec = walkRouteRequestSpec(singleOnly = true)
        assertFalse("不应设置 ALTERNATIVE_ROUTE_THREE", spec.requestAlternativeRoutes)
        assertFalse("不应设置 WALK_MULTI_PATH", spec.useV1MultiPath)
    }

    @Test
    fun walkRoutes_仍要3条备选与多路径(): Unit {
        val spec = walkRouteRequestSpec(singleOnly = false)
        assertTrue(spec.requestAlternativeRoutes)
        assertTrue(spec.useV1MultiPath)
    }

    // ---- 超时语义：不把 TimeoutCancellationException 当取消原样上抛 ----

    @Test
    fun 超时不抛取消异常_降级为可读Network错误(): Unit {
        // TimeoutCancellationException 是 CancellationException 子类：isTimeout=true 且 isCancellation=true。
        // 此时必须返回非 null 的 GhError.Network（= 降级为失败），而不是 null（= 原样上抛取消）。
        val err = routeThrowableToNetworkError(isTimeout = true, isCancellation = true)
        assertNotNull("超时不能被当成取消上抛，必须降级为可读失败", err)
        assertTrue(err is GhError.Network)
        assertEquals(ERR_ROUTE_TIMEOUT, (err as GhError.Network).reason)
    }

    @Test
    fun 真正的协程取消仍原样上抛(): Unit {
        // 非超时的取消返回 null → 调用方 throw t（N-08，不能吞掉取消）
        val err = routeThrowableToNetworkError(isTimeout = false, isCancellation = true)
        assertNull("非超时的取消必须返回 null 以触发原样上抛", err)
    }

    @Test
    fun 普通异常降级为可读Network错误(): Unit {
        val err = routeThrowableToNetworkError(isTimeout = false, isCancellation = false)
        assertNotNull(err)
        assertEquals(ERR_ROUTE_FAILED, (err as GhError.Network).reason)
    }

    @Test
    fun 错误code为中性英文无中文硬编码(): Unit {
        listOf(ERR_ROUTE_TIMEOUT, ERR_ROUTE_FAILED, ERR_ROUTE_NO_PATH).forEach { code ->
            assertTrue("code 应为 ASCII 中性标识：$code", code.all { it.code < 128 })
            assertTrue(code.isNotBlank())
        }
    }
}
