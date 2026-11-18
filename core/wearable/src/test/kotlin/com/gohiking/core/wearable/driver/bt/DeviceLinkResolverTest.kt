package com.gohiking.core.wearable.driver.bt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DeviceLinkResolver] —— **证据 → 三组**的归类口径。
 *
 * ⚠ 这条口径是设备列表分组的**唯一**依据 ⇒ 用单测钉死，
 * 免得以后有人把「未确认」又并回「离线」（真机已因此出过一次假陈述：
 * 华为手表在系统蓝牙设置里明明是「已连接」，界面却写「离线」）。
 */
class DeviceLinkResolverTest {

    @Test
    fun `实时证据说连上 ⇒ 归到「已连接」组（即便本 App 从没连过）`() {
        val verdict = DeviceLinkResolver.classify(DeviceLinkState.CONNECTED, appConnectedBefore = false)
        assertEquals(DeviceLinkGroup.CONNECTED, verdict.group)
    }

    @Test
    fun `实时证据说断开 ⇒ 归到「离线」组（弱证据不改分组）`() {
        val verdict = DeviceLinkResolver.classify(DeviceLinkState.DISCONNECTED, appConnectedBefore = true)
        assertEquals(DeviceLinkGroup.OFFLINE, verdict.group)
    }

    @Test
    fun `没有实时证据 ⇒ 归到「未确认」组（本 App 此前也没连过）`() {
        val verdict = DeviceLinkResolver.classify(DeviceLinkState.UNKNOWN, appConnectedBefore = false)
        assertEquals(DeviceLinkGroup.UNCONFIRMED, verdict.group)
    }

    @Test
    fun `没有实时证据 ⇒ 即便本 App 此前连过，也不判「已连接」`() {
        val verdict = DeviceLinkResolver.classify(DeviceLinkState.UNKNOWN, appConnectedBefore = true)
        assertEquals(DeviceLinkGroup.UNCONFIRMED, verdict.group)
    }

    @Test
    fun `没有实时证据 ⇒ 绝不判成「离线」`() {
        val group = DeviceLinkResolver.classify(DeviceLinkState.UNKNOWN, appConnectedBefore = false).group
        assertFalse(group == DeviceLinkGroup.OFFLINE)
    }

    @Test
    fun `弱证据只作为辅助提示带出来，不影响分组`() {
        val verdict = DeviceLinkResolver.classify(DeviceLinkState.UNKNOWN, appConnectedBefore = true)
        assertTrue(verdict.appConnectedBefore)
        assertEquals(DeviceLinkGroup.UNCONFIRMED, verdict.group)
    }

    @Test
    fun `弱证据为假时不带出来`() {
        val verdict = DeviceLinkResolver.classify(DeviceLinkState.CONNECTED, appConnectedBefore = false)
        assertFalse(verdict.appConnectedBefore)
    }

    @Test
    fun `三种实时证据各自对应唯一分组（穷举）`() {
        val groups = DeviceLinkState.entries.map {
            DeviceLinkResolver.classify(it, appConnectedBefore = false).group
        }
        assertEquals(
            listOf(
                DeviceLinkGroup.CONNECTED,
                DeviceLinkGroup.OFFLINE,
                DeviceLinkGroup.UNCONFIRMED,
            ),
            groups,
        )
    }
}
