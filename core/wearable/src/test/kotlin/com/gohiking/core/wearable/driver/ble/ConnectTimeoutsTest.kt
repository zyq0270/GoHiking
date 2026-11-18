package com.gohiking.core.wearable.driver.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ConnectTimeouts] —— **连接超时**的常量口径。
 *
 * ⚠ 真机实测 GATT 连接 1~3 s ⇒ 上限 8 s；此前逐台探测用 30 s
 * ⇒ 5 台已配对设备 = 150 s（配对页没法用）。
 */
class ConnectTimeoutsTest {

    @Test
    fun `GATT 连接超时上限是 8 秒`() {
        assertEquals(8_000L, ConnectTimeouts.GATT_CONNECT_MS)
    }

    @Test
    fun `RFCOMM 连接超时上限是 8 秒`() {
        assertEquals(8_000L, ConnectTimeouts.RFCOMM_CONNECT_MS)
    }

    @Test
    fun `超时上限明显大于真实连接耗时`() {
        // 真实连接 1~3 s ⇒ 上限必须显著大于它（否则真机上必然假超时）
        assertTrue(ConnectTimeouts.GATT_CONNECT_MS > 3_000L)
        assertTrue(ConnectTimeouts.RFCOMM_CONNECT_MS > 3_000L)
    }
}
