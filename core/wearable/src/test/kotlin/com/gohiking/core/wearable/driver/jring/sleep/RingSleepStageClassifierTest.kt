package com.gohiking.core.wearable.driver.jring.sleep

import com.gohiking.core.wearable.domain.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **逐分钟值 → 阶段**（[RingSleepStageClassifier]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **官方方向**下 `0 → 清醒` / `1..79 → 浅睡` / `>=80 → 深睡`（**与官方 App 逐字一致**） | 阈值挪一位 ⇒ 失败 |
 * | 2 | **永远不产出 REM**（戒指没有 REM） | 加一档 REM ⇒ 失败 |
 * | 3 | 负值 / >255 ⇒ **没有阶段**（null），**不许**编 | 兜底成浅睡 ⇒ 失败（红线：不编） |
 * | 4 | 阈值**可覆盖** ⇒ 覆盖后结果随之变化 | 阈值写死 ⇒ 失败 |
 * | 5 | **方向**与**量纲上界**可配置 ⇒ 方向未知时**恒不贴标签** | 方向写死 ⇒ 失败 |
 * | 6 | 与表侧自研标量的**三条硬约束**（0=醒 / 区间内≥1 / 单调）逐条可查 | 抬浅睡阈值 ⇒ 契约变 false |
 * | 7 | ⚠ **默认档位 = 方向未知** ⇒ **恒不贴阶段**（不猜方向） | 默认改成 HIGHER_IS_DEEPER ⇒ 失败 |
 */
class RingSleepStageClassifierTest {

    /**
     * ⚠ **显式选官方方向**的分类器（**只有它**才会贴阶段）。
     *
     * ⚠ 本类的默认档位是「方向未知」⇒ ⇒ 默认**恒不贴阶段**
     * （见「默认档位方向未知不产出任何阶段」这条用例）。
     */
    private val classifier =
        RingSleepStageClassifier(direction = RingSleepScalarDirection.HIGHER_IS_DEEPER)

    // ------------------------------------------------------------------ ① 默认阈值（官方 App 那套）

    @Test
    fun `值为零时判为清醒`() {
        assertEquals(SleepStage.AWAKE, classifier.classify(0))
    }

    @Test
    fun `值为一时判为浅睡`() {
        assertEquals(SleepStage.LIGHT, classifier.classify(1))
    }

    @Test
    fun `值七十九时判为浅睡`() {
        // ⚠ 79 = 浅睡的**上界**（阈值 80 的前一档）
        assertEquals(SleepStage.LIGHT, classifier.classify(79))
    }

    @Test
    fun `值八十时判为深睡`() {
        // ⚠ 80 = 深睡的**下界**（官方 App 的硬编码阈值）
        assertEquals(SleepStage.DEEP, classifier.classify(80))
    }

    @Test
    fun `值二百五十五时判为深睡`() {
        assertEquals(SleepStage.DEEP, classifier.classify(255))
    }

    // ------------------------------------------------------------------ ② 永远没有 REM

    @Test
    fun `任何取值都不会产出快速眼动阶段`() {
        // ⚠⚠ 戒指侧**只有三档**（深 / 浅 / 醒）⇒ ⇒ **永远不产出 REM**
        val stages = (0..255).mapNotNull { classifier.classify(it) }.toSet()

        assertEquals(setOf(SleepStage.AWAKE, SleepStage.LIGHT, SleepStage.DEEP), stages)
    }

    // ------------------------------------------------------------------ ③ 越界 ⇒ 没有阶段

    @Test
    fun `负值判为没有阶段`() {
        // ⚠ 解析防御：越界值 ⇒ **没有阶段**（null）⇒ ⇒ **不编**
        assertNull(classifier.classify(-1))
        assertNull(classifier.classify(-255))
    }

    @Test
    fun `超过二百五十五的值判为没有阶段`() {
        assertNull(classifier.classify(256))
        assertNull(classifier.classify(Int.MAX_VALUE))
    }

    // ------------------------------------------------------------------ ④ 阈值可覆盖

    @Test
    fun `覆盖深睡阈值后结果随之变化`() {
        // ⚠ 阈值**参数化** ⇒ 改一下 ⇒ 同一批值的分档跟着变
        // ⚠ 方向**显式**给（默认是 UNKNOWN ⇒ 默认恒不贴标签）
        val strict = RingSleepStageClassifier(
            deepThreshold = 100,
            lightThreshold = 1,
            direction = RingSleepScalarDirection.HIGHER_IS_DEEPER,
        )

        assertEquals(SleepStage.LIGHT, strict.classify(90))
        assertEquals(SleepStage.DEEP, strict.classify(100))
        // ⚠ 清醒那一档**不受**深睡阈值影响
        assertEquals(SleepStage.AWAKE, strict.classify(0))
    }

    @Test
    fun `覆盖浅睡阈值后中间值判为没有阶段`() {
        // ⚠ 浅睡阈值抬到 10 ⇒ `1..9` **既不是醒也不是浅睡** ⇒ ⇒ 没有阶段（null）
        val strict = RingSleepStageClassifier(
            deepThreshold = 100,
            lightThreshold = 10,
            direction = RingSleepScalarDirection.HIGHER_IS_DEEPER,
        )

        assertNull(strict.classify(5))
        assertEquals(SleepStage.LIGHT, strict.classify(10))
        assertEquals(SleepStage.AWAKE, strict.classify(0))
    }

    @Test
    fun `默认阈值常量与官方 App 的硬编码字面量一致`() {
        // ⚠ 出处：官方 App `FragmentMain.java:2261-2272`（深 80 / 浅 1 / 醒 0）
        assertEquals(80, RingSleepStageClassifier.DEFAULT_DEEP_THRESHOLD)
        assertEquals(1, RingSleepStageClassifier.DEFAULT_LIGHT_THRESHOLD)
    }

    // ------------------------------------------------------------------ ⑤ 方向 / 量纲上界可配置

    @Test
    fun `标量方向未知时任何取值都没有阶段`() {
        // ⚠⚠ 「值越大 = 睡得越深」这个方向本身**【未知】** ⇒ ⇒ 想「只给区间」就配 UNKNOWN
        val blind = RingSleepStageClassifier(direction = RingSleepScalarDirection.UNKNOWN)

        assertNull(blind.classify(0))
        assertNull(blind.classify(1))
        assertNull(blind.classify(90))
        assertNull(blind.classify(255))
    }

    @Test
    fun `标量上界之外的值没有阶段`() {
        // ⚠⚠ 量纲上界**未证** ⇒ ⇒ 上界可配；超界的值 ⇒ **不编**（null）
        val bounded = RingSleepStageClassifier(
            maxScalarValue = 100,
            direction = RingSleepScalarDirection.HIGHER_IS_DEEPER,
        )

        assertNull(bounded.classify(101))
        assertNull(bounded.classify(255))
    }

    @Test
    fun `上界可配置时界内仍然正常分档`() {
        val bounded = RingSleepStageClassifier(
            maxScalarValue = 100,
            direction = RingSleepScalarDirection.HIGHER_IS_DEEPER,
        )

        assertEquals(SleepStage.AWAKE, bounded.classify(0))
        assertEquals(SleepStage.LIGHT, bounded.classify(1))
        assertEquals(SleepStage.DEEP, bounded.classify(90))
    }

    @Test
    fun `分档随值单调不减`() {
        // ⚠ 约束③：单调（醒 < 浅睡 < 深睡）
        val depths = (0..255).map { value ->
            when (classifier.classify(value)) {
                SleepStage.AWAKE -> 0
                SleepStage.LIGHT -> 1
                SleepStage.REM -> 2
                SleepStage.DEEP -> 3
                // ⚠ 「睡眠中（深浅未分）」**本类永不产**（审查修复：D-148）⇒ 只补全序数
                SleepStage.ASLEEP -> 1
                null -> -1
            }
        }

        depths.zipWithNext().forEach { (previous, current) ->
            assertTrue("前一个 = $previous，后一个 = $current ⇒ 不是单调", current >= previous)
        }
    }

    // ------------------------------------------------------------------ ⑥ 表侧三条硬约束

    @Test
    fun `官方方向下满足表侧标量的三条硬约束`() {
        // ⚠ 表侧那条自研标量链路的硬约束：0=醒 / 区间内≥1 / 单调
        // ⚠ **前提**：显式选了官方方向（默认档位是「方向未知」⇒ 恒不满足）
        assertTrue(classifier.satisfiesScalarContract)
    }

    @Test
    fun `默认档位方向未知不产出任何阶段`() {
        // ⚠⚠ 「值越大 = 睡得越深」这个方向**未证** ⇒ ⇒ **默认档位不猜**
        //   ⇒ ⇒ 不给方向就构造出来的分类器 ⇒ **恒不贴阶段**（区间留给上层，阶段缺省）。
        val default = RingSleepStageClassifier()

        assertNull(default.classify(0))
        assertNull(default.classify(1))
        assertNull(default.classify(90))
        assertNull(default.classify(255))
        // ⚠ 同一个结论对 [RingSleepStageClassifier.DEFAULT] 也成立（它就是默认档位）
        assertNull(RingSleepStageClassifier.DEFAULT.classify(90))
        // ⚠ 方向未知 ⇒ 连「0 = 醒」都不成立 ⇒ ⇒ 契约也不成立（不能拿去跟表侧链路对齐）
        assertFalse(default.satisfiesScalarContract)
    }

    @Test
    fun `把浅睡阈值抬高会破坏区间内大于等于一的约束`() {
        // ⚠⚠ 浅睡阈值抬到 10 ⇒ `1..9` 既不是醒也没有阶段 ⇒ ⇒ **出现空洞** ⇒ ⇒ 契约不成立
        val strict = RingSleepStageClassifier(
            deepThreshold = 100,
            lightThreshold = 10,
            direction = RingSleepScalarDirection.HIGHER_IS_DEEPER,
        )

        assertFalse(strict.satisfiesScalarContract)
        // ⚠ 而「区间内每个值都有阶段」这条**确实**被破坏了
        assertNull(strict.classify(5))
    }

    @Test
    fun `标量方向未知时不满足任何一条硬约束`() {
        // ⚠ 连「0 = 醒」都不成立 ⇒ ⇒ 契约不成立（⇒ ⇒ 不能拿去跟表侧那条链路对齐）
        val blind = RingSleepStageClassifier(direction = RingSleepScalarDirection.UNKNOWN)

        assertFalse(blind.satisfiesScalarContract)
    }
}
