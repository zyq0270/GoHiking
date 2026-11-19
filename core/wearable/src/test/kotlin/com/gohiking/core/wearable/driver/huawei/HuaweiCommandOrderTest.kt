package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HuaweiCommandOrder] —— **官方 commandId 顺序表**。
 *
 * ## ⚠ 为什么这张表要有单测
 *
 * 它是**从华为运动健康 App 反编译抄来的**（`cot.java` 的 `b(boolean z)`），
 * 一旦被误改（少一项 / 换顺序 / 加重复）⇒ **能力位图整体错位**
 * ⇒ 表侧说「支持心率」会被我们读成「支持别的」⇒ **界面开始谎报能力**（PRD 红线）。
 *
 * ⇒ 用**官方语义锚点**（`ckz.java` 的 `DeviceCapability` setter 名）把它钉死。
 */
class HuaweiCommandOrderTest {

    @Test
    fun `service 1 的锚点位置与官方语义一致`() {
        val order = HuaweiCommandOrder.OFFICIAL.getValue(1)

        // ckz.java: configureSupportGetFirmwareVersion / configureSupportGetBattery
        assertEquals(7, order[1])
        assertEquals(8, order[2])
        // 官方语义对照表
        assertEquals("取固件版本", HuaweiCommandOrder.SEMANTICS["1.7"])
        assertEquals("取电量", HuaweiCommandOrder.SEMANTICS["1.8"])
    }

    @Test
    fun `service 7 的锚点位置与官方语义一致`() {
        val order = HuaweiCommandOrder.OFFICIAL.getValue(7)

        // ckz.java: 心率区间 / 心率测量开关 / 持续心率 / 血氧周期 / 血氧偏低提醒
        assertEquals(19, order[9])
        assertEquals(23, order[12])
        assertEquals(28, order[15])
        assertEquals(36, order[21])
        assertEquals(37, order[22])
    }

    @Test
    fun `service 7 的长度是 27`() {
        // ⚠ 位图长度 = 27 组 = 54 个 hex 字符（**不是** ≥74）
        assertEquals(27, HuaweiCommandOrder.OFFICIAL.getValue(7).size)
        assertEquals(30, HuaweiCommandOrder.OFFICIAL.getValue(1).size)
    }

    @Test
    fun `列表尾部是乱序的不能按数值推算`() {
        val order = HuaweiCommandOrder.OFFICIAL.getValue(7)

        // ⚠ 官方表的尾部确实乱序：`6` 在下标 25、`31` 在下标 26
        //   ⇒ 这就是「不能用 bit 序号 = commandId 值」的原因
        assertEquals(6, order[25])
        assertEquals(31, order[26])
    }

    @Test
    fun `每个 service 内部没有重复的 commandId`() {
        for ((serviceId, order) in HuaweiCommandOrder.OFFICIAL) {
            assertEquals(
                "service $serviceId 有重复的 commandId",
                order.size,
                order.distinct().size,
            )
        }
    }

    @Test
    fun `每个 service 的 commandId 都在单字节范围内`() {
        for ((serviceId, order) in HuaweiCommandOrder.OFFICIAL) {
            for (commandId in order) {
                assertTrue(
                    "service $serviceId 的 commandId $commandId 越界",
                    commandId in 1..255,
                )
            }
        }
    }

    @Test
    fun `关键能力位都在官方表里`() {
        // 我们关心的关键位**必须**能在官方表里找到（否则能力映射永远为 false）
        val all = HuaweiCommandOrder.OFFICIAL
        for (key in listOf("1.7", "1.8", "7.19", "7.23", "7.28", "7.36", "7.37")) {
            val serviceId = key.substringBefore('.').toInt()
            val commandId = key.substringAfter('.').toInt()
            assertTrue(
                "关键位 $key 不在官方表里",
                all.getValue(serviceId).contains(commandId),
            )
        }
    }

    @Test
    fun `service 顺序表与 command 顺序表是两回事`() {
        // ⚠ 别把 `0x0102` 的 service 顺序表当成 command 顺序表用
        assertEquals(1, HuaweiCommandOrder.SERVICE_ORDER.first())
        assertTrue(HuaweiCommandOrder.SERVICE_ORDER.contains(53))
        // service 33 在 service 顺序表里是**条件项**（中间件）⇒ 我们的表不含它
        assertTrue(!HuaweiCommandOrder.SERVICE_ORDER.contains(33))
    }
}
