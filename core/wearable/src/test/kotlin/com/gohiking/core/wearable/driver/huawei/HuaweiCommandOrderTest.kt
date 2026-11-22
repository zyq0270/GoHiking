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

    /**
     * ⚠⚠ **整表钉死**（审查修复：**SPC-2-07**）—— **34 个 service 的完整内容与顺序**。
     *
     * ⚠ **为什么必须整表钉**：位图是按 service **独立**排的
     *   （`ckd.java:222` ⇒ `cot.b(z).get(svcId)` 的下标）
     *   ⇒ ⇒ **任何一个 service 的成员或顺序被改坏 ⇒ 那一条的位图整体错位**
     *   ⇒ ⇒ 表侧说「支持心率」会被我们读成「支持别的」⇒ **界面开始谎报能力**（PRD 红线）。
     * ⚠ **此前只有 service 1 的 2 个下标 + service 7 的 5 个下标被钉**
     *   ⇒ ⇒ 改坏 service 2/3/4/8/9…53 **全都不红** ⇒ ⇒ 本条把**每一个 service** 逐字钉死。
     */
    @Test
    fun `官方命令序表整表逐字钉死`() {
        assertEquals(
            "官方命令序表：一个 service 的成员或顺序都不能变（改了 ⇒ 位图错位 ⇒ 谎报能力）",
            mapOf(
                1 to listOf(
                    4, 7, 8, 9, 10, 13, 14, 16, 17, 18, 19, 20, 27, 26, 29, 33, 34, 35,
                    36, 41, 42, 43, 50, 46, 49, 48, 53, 54, 55, 47,
                ),
                2 to listOf(1, 4, 5, 6, 7, 8),
                3 to listOf(1, 3, 4),
                4 to listOf(1),
                7 to listOf(
                    1, 3, 5, 7, 8, 9, 10, 14, 16, 19, 22, 21, 23, 24, 27, 28, 29, 30,
                    33, 34, 35, 36, 37, 40, 41, 6, 31,
                ),
                8 to listOf(1, 2, 3),
                9 to listOf(1, 11, 12, 13, 14, 15),
                10 to listOf(1, 9, 10),
                11 to listOf(1, 3),
                12 to listOf(1),
                15 to listOf(1, 3, 5, 6, 7, 8, 10, 11, 12),
                22 to listOf(1, 3, 7),
                23 to listOf(1, 4, 6, 7, 11, 12, 16, 18, 21, 23),
                24 to listOf(1, 2, 4, 5, 6, 9),
                25 to listOf(1, 4),
                26 to listOf(1, 3, 7, 5, 6),
                27 to listOf(1, 15, 25, 26),
                29 to listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
                32 to listOf(1, 2, 3, 4, 9, 10),
                33 to listOf(1, 2),
                34 to listOf(1),
                35 to listOf(2, 11),
                36 to listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12),
                37 to listOf(2, 4, 14),
                38 to listOf(2, 3),
                39 to listOf(1, 14),
                42 to listOf(1, 6),
                43 to listOf(18),
                45 to listOf(1),
                46 to listOf(1, 2, 3),
                48 to listOf(1),
                50 to listOf(1),
                51 to listOf(1, 2),
                52 to listOf(1),
                53 to listOf(3, 4),
            ),
            HuaweiCommandOrder.OFFICIAL,
        )
    }

    /**
     * ⚠⚠ **官方那次实际问的 26 个 service ⇒ 条目区正好 291 字节**（审查修复：**SPC-2-06**）。
     *
     * ⚠ **291 是与官方抓包逐字节同长的长度**（`cot.java`）⇒ ⇒ 少一个 command 都会短
     *   ⇒ ⇒ 表侧可能直接拒（这是「命令字进了密文」之外的**第二个可疑点**）。
     * ⚠ **此前这条长度没有任何断言** ⇒ ⇒ 「条目区被裁短」时**全都不红**。
     */
    @Test
    fun `官方那 26 个 service 的条目区正好 291 字节`() {
        val entries = HuaweiCommandOrder.capabilityEntries(HuaweiCommandOrder.OFFICIAL_ASKED_SERVICES)

        assertEquals("必须正好 26 个 service", 26, entries.size)
        // ⚠ **每个 service 都必须是官方顺序表的「整条」**（⚠ 发子集 ⇒ 位图错位）
        entries.forEach { entry ->
            assertEquals(
                "service ${entry.serviceId} 必须发官方整条（发子集 ⇒ 位图错位）",
                HuaweiCommandOrder.OFFICIAL.getValue(entry.serviceId),
                entry.commandIds,
            )
        }

        val payload = HuaweiBusinessCommand.capabilityQueryPayload(entries)
        // ⚠ 条目区 = 载荷 − 容器 tag(1 字节) − 长度 VarInt
        val length = HuaweiTlvCodec.readVarInt(payload, 1)
        assertTrue("载荷必须有容器 tag + 长度 VarInt", length != null)
        assertEquals(
            "条目区必须正好 291 字节（与官方抓包逐字节同长）",
            291,
            requireNotNull(length).value,
        )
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
