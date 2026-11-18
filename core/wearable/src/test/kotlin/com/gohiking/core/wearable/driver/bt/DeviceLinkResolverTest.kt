package com.gohiking.core.wearable.driver.bt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DeviceLinkResolver] —— **三条证据的合并口径**。
 *
 * ⚠ 这条口径是「已连接 / 离线」分组的**唯一**依据 ⇒ 用单测钉死，
 * 免得以后有人把顺序改掉（顺序即语义，见 `DeviceLinkResolver` 的 KDoc）。
 */
class DeviceLinkResolverTest {

    @Test
    fun `实时证据说连上 ⇒ 已连接（即便本地没有记录）`() {
        assertTrue(DeviceLinkResolver.isLinked(DeviceLinkState.CONNECTED, appConnectedBefore = false))
    }

    @Test
    fun `实时证据说断开 ⇒ 离线（覆盖本地记录）`() {
        assertFalse(DeviceLinkResolver.isLinked(DeviceLinkState.DISCONNECTED, appConnectedBefore = true))
    }

    @Test
    fun `没有实时证据且没有本地记录 ⇒ 离线`() {
        assertFalse(DeviceLinkResolver.isLinked(DeviceLinkState.UNKNOWN, appConnectedBefore = false))
    }

    @Test
    fun `没有实时证据但本地记录说连过 ⇒ 推定为已连接`() {
        assertTrue(DeviceLinkResolver.isLinked(DeviceLinkState.UNKNOWN, appConnectedBefore = true))
    }
}
