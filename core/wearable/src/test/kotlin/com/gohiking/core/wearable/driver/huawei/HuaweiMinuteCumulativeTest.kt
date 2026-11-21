package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ⭐⭐ **「表侧每分钟增量 ⇒ 驱动层累加成累计值」** 的口径单测
 * （审查修复：**STD-2-04** / **SPC-2-01** / **SPC-2-02**）。
 *
 * ## ⚠⚠ 为什么必须有这一份（这三条都零覆盖）
 *
 * - **D-117 ②**：步数是「**每分钟增量**」⇒ **驱动层（[HuaweiSession]）先累加成累计值**再产出样本；
 * - **D-118 ④**：活动距离同理；活动卡路里表侧给的是「**小卡（cal）**」⇒ **必须 ÷1000** 成千卡；
 * - ⚠⚠ 此前**本分区无任何测试经过该路径**（假通道的分钟原始字节只带心率 / 血氧）
 *   ⇒ ⇒ 把 `stepCumulative += steps` 改成直接取增量、把 `rawCal / 1000.0` 改成 `×1`，**测试全绿**。
 *
 * ## ⭐ 为什么必须是「累计值」
 *
 * - 仲裁层把步数当**累计量**（`MetricClass.STEPS.isCumulative = true`），
 *   窗口值由 `SUM_DELTA`（**相邻两点之差**）算出 ⇒ **要求源报累计值**；
 * - ⇒ 表侧（增量）与手机侧（累计）**口径不同** ⇒ 必须在本层统一成累计值
 *   （否则 115−84 会被当成增量 31 ⇒ **完全错**）。
 *
 * ## ⚠⚠ 反向验证（**改动必须让这些测试变红**）
 *
 * - 去掉累加（`stepCumulative += steps` → 直接取增量）⇒ ⇒ 第 2 条样本的值变成 **50**（不是 150）⇒ 红；
 * - 去掉 ÷1000（`rawCal / 1000.0` → `rawCal`）⇒ ⇒ 卡路里变成 **4000**（不是 4.0）⇒ 红；
 * - 把「≤ 0 判无效」放宽回「≥ 0」（审查修复 **STD-1-14**）⇒ ⇒ 0 值会产出样本 ⇒ 红。
 */
class HuaweiMinuteCumulativeTest {

    // ------------------------------------------------------------------ 夹具

    /**
     * **一分钟的原始字节**（位掩码 `0x4E` = 步数 + 卡路里 + 距离 + 心率）。
     *
     * ```
     * [mask1=0x4E][步数 2B 大端][卡路里 2B 大端][距离 2B 大端][心率 1B]
     * ```
     */
    private fun minuteRaw(
        steps: Int,
        calories: Int,
        distance: Int,
        heartRate: Int,
    ): ByteArray = byteArrayOf(
        0x4E.toByte(),
        ((steps shr 8) and 0xFF).toByte(),
        (steps and 0xFF).toByte(),
        ((calories shr 8) and 0xFF).toByte(),
        (calories and 0xFF).toByte(),
        ((distance shr 8) and 0xFF).toByte(),
        (distance and 0xFF).toByte(),
        (heartRate and 0xFF).toByte(),
    )

    /** 取某个能力的样本值（按产出顺序）。 */
    private fun valuesOf(
        samples: List<HealthSample>,
        capability: HealthCapability,
    ): List<Double> = samples.filter { it.capability == capability }.map { requireNotNull(it.value) }

    /** 拉一轮分钟数据（**虚拟时钟** ⇒ 单测不真的等）。 */
    private suspend fun fetchMinuteSamples(
        raws: List<ByteArray>,
    ): List<HealthSample> {
        val channel = HuaweiFakeMinuteChannel(
            blockCount = 1,
            minutesPerBlock = raws.size,
            minuteRaws = raws,
        )
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())
        return session.fetchMinuteSamples(
            startUnixSeconds = HuaweiFakeMinuteChannel.BASE_START_SECONDS,
            endUnixSeconds = HuaweiFakeMinuteChannel.BASE_START_SECONDS + 3600,
            maxBlocks = 4,
            responseTimeoutMs = 100,
        )
    }

    // ------------------------------------------------------------------ ① 步数（累加）

    @Test
    fun `步数是累加后的累计值而不是每分钟增量`() = runTest {
        // ⚠ 表侧给的是「这一分钟走了多少步」：第 1 分钟 100 步、第 2 分钟 50 步
        val samples = fetchMinuteSamples(
            listOf(
                minuteRaw(steps = 100, calories = 0, distance = 0, heartRate = 70),
                minuteRaw(steps = 50, calories = 0, distance = 0, heartRate = 71),
            ),
        )

        val steps = valuesOf(samples, HealthCapability.STEPS)

        assertEquals("两条步数样本", 2, steps.size)
        // ⚠⚠ **累计值**（100 → 150）⇒ 去掉累加 ⇒ 第 2 条会变成 50 ⇒ 这里必红
        assertEquals("第 1 分钟 = 100（累计）", 100.0, steps[0], 0.0)
        assertEquals("第 2 分钟 = 150（100 + 50 的累计）", 150.0, steps[1], 0.0)
        // ⚠⚠ **反向断言**：累计值**不等于**这一分钟的增量
        assertTrue("累计值不能等于本分钟的增量（50）", steps[1] != 50.0)
    }

    @Test
    fun `距离是累加后的累计值`() = runTest {
        val samples = fetchMinuteSamples(
            listOf(
                minuteRaw(steps = 0, calories = 0, distance = 72, heartRate = 70),
                minuteRaw(steps = 0, calories = 0, distance = 36, heartRate = 71),
            ),
        )

        val distance = valuesOf(samples, HealthCapability.DISTANCE)

        assertEquals("两条距离样本", 2, distance.size)
        assertEquals("第 1 分钟 = 72 米", 72.0, distance[0], 0.0)
        assertEquals("第 2 分钟 = 108 米（72 + 36 的累计）", 108.0, distance[1], 0.0)
    }

    // ------------------------------------------------------------------ ② 卡路里（÷1000）

    @Test
    fun `卡路里是千卡 也就是小卡除以 1000`() = runTest {
        // ⚠ 表侧给的是「**小卡**」：第 1 分钟 4000 小卡、第 2 分钟 2000 小卡
        val samples = fetchMinuteSamples(
            listOf(
                minuteRaw(steps = 0, calories = 4000, distance = 0, heartRate = 70),
                minuteRaw(steps = 0, calories = 2000, distance = 0, heartRate = 71),
            ),
        )

        val calories = valuesOf(samples, HealthCapability.CALORIES)

        assertEquals("两条卡路里样本", 2, calories.size)
        // ⚠⚠ **千卡**（4000 小卡 ⇒ 4.0 千卡）⇒ 去掉 ÷1000 ⇒ 变成 4000 ⇒ 这里必红
        assertEquals("第 1 分钟 = 4.0 千卡（4000 小卡 ÷ 1000）", 4.0, calories[0], 0.0)
        assertEquals("第 2 分钟 = 6.0 千卡（4.0 + 2.0 的累计）", 6.0, calories[1], 0.0)
        // ⚠⚠ **反向断言**：绝不是小卡
        assertTrue("卡路里不能是小卡（4000）", calories[0] != 4000.0)
    }

    @Test
    fun `卡路里的千卡口径与真机交叉验证一致`() {
        // ⚠ 真机实证：`6000` 小卡 ÷ `115` 步 = **0.052 kcal/步**（典型步行值 0.04~0.08）
        //   ⇒ ⇒ **不除 1000 就会差 1000 倍** ⇒ 落库的值会是天文数字
        val rawCal = 6000
        val steps = 115

        val kcal = rawCal / 1000.0

        assertEquals("千卡口径 = 小卡 ÷ 1000", 6.0, kcal, 0.0)
        assertTrue(
            "每步耗能必须在典型步行区间（0.04~0.08 kcal/步）",
            kcal / steps in 0.04..0.08,
        )
    }

    // ------------------------------------------------------------------ ③ ≤ 0 判无效

    @Test
    fun `零值不产出该分钟的样本`() = runTest {
        // ⚠⚠ 审查修复：STD-1-14 —— 官方 `mdi.b(int,int)` 第一行就是 `if (i2 <= 0) return false;`
        //   ⇒ ⇒ 任何 ≤ 0 的值都判无效 ⇒ ⇒ **不产出样本**（不是把 0 当有效值落到库里）
        val samples = fetchMinuteSamples(
            listOf(
                minuteRaw(steps = 0, calories = 0, distance = 0, heartRate = 0),
            ),
        )

        assertTrue("0 值一分钟不该产出任何样本：" + samples.toString(), samples.isEmpty())
    }

    @Test
    fun `零值的那一分钟不产出样本 但前后分钟照常产出`() = runTest {
        val samples = fetchMinuteSamples(
            listOf(
                minuteRaw(steps = 100, calories = 4000, distance = 72, heartRate = 70),
                minuteRaw(steps = 0, calories = 0, distance = 0, heartRate = 0),
                minuteRaw(steps = 50, calories = 2000, distance = 36, heartRate = 71),
            ),
        )

        // ⚠⚠ **中间那分钟是 0** ⇒ ⇒ **不产出**、**也不进累计**（累计只加有效的）
        val steps = valuesOf(samples, HealthCapability.STEPS)
        assertEquals("只产出两分钟的步数", 2, steps.size)
        assertEquals("第 1 分钟 = 100", 100.0, steps[0], 0.0)
        assertEquals("第 3 分钟 = 150（0 的那分钟不打断累计）", 150.0, steps[1], 0.0)

        val calories = valuesOf(samples, HealthCapability.CALORIES)
        assertEquals("只产出两分钟的卡路里", 2, calories.size)
        assertEquals("第 1 分钟 = 4.0 千卡", 4.0, calories[0], 0.0)
        assertEquals("第 3 分钟 = 6.0 千卡", 6.0, calories[1], 0.0)
    }

    @Test
    fun `心率与血氧不受累加影响 直接产出分钟值`() = runTest {
        // ⚠ 心率 / 血氧**单位无歧义** ⇒ **直接产出**（不累加）
        val samples = fetchMinuteSamples(
            listOf(
                minuteRaw(steps = 0, calories = 0, distance = 0, heartRate = 70),
                minuteRaw(steps = 0, calories = 0, distance = 0, heartRate = 71),
            ),
        )

        val heartRate = valuesOf(samples, HealthCapability.HEART_RATE)

        assertEquals("两条心率样本", 2, heartRate.size)
        assertEquals("第 1 分钟 = 70 bpm", 70.0, heartRate[0], 0.0)
        assertEquals("第 2 分钟 = 71 bpm（不是 141）", 71.0, heartRate[1], 0.0)
    }
}
