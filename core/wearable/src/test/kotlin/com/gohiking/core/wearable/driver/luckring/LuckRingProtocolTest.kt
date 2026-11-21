package com.gohiking.core.wearable.driver.luckring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * **协议常量与枚举**（[LuckRingProtocol] / [LuckRingCmd] / [LuckRingDataType] / [LuckRingAck]）的单元测试。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **GATT service UUID** = `0000f618-…`（本协议**唯一**的 service） | 改 UUID ⇒ **失败** |
 * | 2 | **帧长 20 字节**、头帧载荷 **10** 字节、续帧载荷 **19** 字节 | 改任一 ⇒ 分页全错 ⇒ **失败** |
 * | 3 | **devType = 1**（PID_618） | 改值 ⇒ **失败** |
 * | 4 | **页数上限 255** | 改值 ⇒ 超长载荷的处理变了 ⇒ **失败** |
 * | 5 | cmd **低 4 位有效**（`0x11` ⇒ SEND） | 改成取全字节 ⇒ **失败** |
 * | 6 | **未知 cmd / 未知 dataType ⇒ null，不抛** | 抛异常 ⇒ **失败** |
 * | 7 | **dataType 编号逐个对齐原厂 `CEBC.K6`** | 改编号 ⇒ 请求/回包对不上 ⇒ **失败** |
 * | 8 | **ACK 应答码 1/2/3/4** 与原厂一致 | 改值 ⇒ **失败** |
 */
class LuckRingProtocolTest {

    @Test
    fun `协议常量与原厂一致`() {
        // ⚠⚠ **反向验证点**：改任一常量 ⇒ 分组帧 / 分页全错 ⇒ **本用例必红**
        assertEquals("0000f618-0000-1000-8000-00805f9b34fb", LuckRingProtocol.SERVICE_UUID)
        assertEquals(20, LuckRingProtocol.FRAME_SIZE)
        assertEquals(1, LuckRingProtocol.DEV_TYPE)
        assertEquals(10, LuckRingProtocol.HEAD_PAYLOAD_CAPACITY)
        assertEquals(19, LuckRingProtocol.CONT_PAYLOAD_CAPACITY)
        assertEquals(255, LuckRingProtocol.MAX_PAGES)
    }

    @Test
    fun `命令号与原厂一致`() {
        assertEquals(1, LuckRingCmd.SEND.code)
        assertEquals(2, LuckRingCmd.SEND_NO_ACK.code)
        assertEquals(3, LuckRingCmd.REQUEST.code)
        assertEquals(4, LuckRingCmd.ACK.code)
    }

    @Test
    fun `命令号只看低四位`() {
        assertEquals(LuckRingCmd.SEND, LuckRingCmd.fromWire(0x01))
        // ⚠⚠ **反向验证点**：改成取全字节 ⇒ 这里会变成 null ⇒ **本用例必红**
        assertEquals(LuckRingCmd.SEND, LuckRingCmd.fromWire(0x11))
        assertEquals(LuckRingCmd.ACK, LuckRingCmd.fromWire(0x14))
    }

    @Test
    fun `未知命令号返回空但不抛异常`() {
        // ⚠⚠ **反向验证点**：抛异常 ⇒ **本用例必红**
        assertNull(LuckRingCmd.fromWire(0x00))
        assertNull(LuckRingCmd.fromWire(0x05))
        assertNull(LuckRingCmd.fromWire(0xFF))
    }

    @Test
    fun `业务命令号逐个对齐原厂`() {
        // ⚠⚠ **反向验证点**：改编号 ⇒ 请求与回包对不上 ⇒ **本用例必红**
        assertEquals(2, LuckRingDataType.DEVICE_INFO.code)
        assertEquals(3, LuckRingDataType.BATTERY.code)
        assertEquals(4, LuckRingDataType.REAL_SPORT.code)
        assertEquals(6, LuckRingDataType.SLEEP.code)
        assertEquals(7, LuckRingDataType.REAL_HEART.code)
        assertEquals(8, LuckRingDataType.HISTORY_HEART.code)
        assertEquals(9, LuckRingDataType.DEV_SYNC.code)
        assertEquals(18, LuckRingDataType.REAL_BP.code)
        assertEquals(19, LuckRingDataType.REAL_ECG.code)
        assertEquals(20, LuckRingDataType.REAL_O2.code)
        assertEquals(24, LuckRingDataType.REAL_HR_SWITCH.code)
        assertEquals(40, LuckRingDataType.HISTORY_O2.code)
        assertEquals(41, LuckRingDataType.HISTORY_BP.code)
        assertEquals(42, LuckRingDataType.HISTORY_HRV.code)
        assertEquals(43, LuckRingDataType.SLEEP_MONITOR.code)
        assertEquals(45, LuckRingDataType.REAL_HRV.code)
        assertEquals(46, LuckRingDataType.REAL_TEMP.code)
        assertEquals(47, LuckRingDataType.HISTORY_TEMP.code)
        assertEquals(70, LuckRingDataType.PAIR_START.code)
        assertEquals(73, LuckRingDataType.HISTORY_GPS.code)
        assertEquals(104, LuckRingDataType.TIME.code)
        assertEquals(109, LuckRingDataType.SET_DATA_SWITCH.code)
        assertEquals(110, LuckRingDataType.MIX_INFO.code)
        assertEquals(120, LuckRingDataType.PAIR_FINISH.code)
        assertEquals(144, LuckRingDataType.MOTION_DATA.code)
        assertEquals(163, LuckRingDataType.PEDOMETER.code)
    }

    @Test
    fun `业务命令号互不重复`() {
        val codes = LuckRingDataType.entries.map { it.code }
        assertEquals(codes.size, codes.toSet().size)
    }

    @Test
    fun `未知业务命令号返回空但不抛异常`() {
        // ⚠⚠ **反向验证点**：抛异常 ⇒ **本用例必红**
        assertNull(LuckRingDataType.fromWire(0))
        assertNull(LuckRingDataType.fromWire(238))
        assertNull(LuckRingDataType.fromWire(255))
        assertNotNull(LuckRingDataType.fromWire(6))
    }

    @Test
    fun `应答码与原厂一致`() {
        assertEquals(1, LuckRingAck.SUCCESS)
        assertEquals(2, LuckRingAck.WRONG)
        assertEquals(3, LuckRingAck.CRC16_WRONG)
        assertEquals(4, LuckRingAck.OVER)
    }

    @Test
    fun `混合信息属性号与原厂一致`() {
        assertEquals(102, LuckRingMixPropertyId.USER)
        assertEquals(103, LuckRingMixPropertyId.LANGUAGE)
        assertEquals(104, LuckRingMixPropertyId.TIME)
        assertEquals(109, LuckRingMixPropertyId.DATA_SWITCH)
        assertEquals(111, LuckRingMixPropertyId.TARGET)
        assertEquals(120, LuckRingMixPropertyId.PAIR_FINISH)
        assertEquals(124, LuckRingMixPropertyId.DISPLAY)
    }
}
