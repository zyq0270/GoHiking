package com.gohiking.core.wearable.driver.luckring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **LuckRing 运行时开关**（[LuckRingRuntimeFlags] / [LuckRingRunMode]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ `mode=0` ⇒ **独占**（= 今天的默认行为） | 映射错 ⇒ **失败** |
 * | 2 | ⚠ `mode=1` ⇒ **共存-保守** | 映射错 ⇒ **失败** |
 * | 3 | ⚠ `mode=2` ⇒ **共存-全量** | 映射错 ⇒ **失败** |
 * | 4 | ⚠ **未知值 ⇒ 兜底独占** | 兜底改成别的 ⇒ **失败** |
 * | 5 | ⚠ **没设 ⇒ 兜底独占 + 探针关** | 兜底改成别的 ⇒ **失败** |
 * | 6 | ⚠ **读取抛异常 ⇒ 兜底独占 + 探针关**（安全兜底） | 不兜底 ⇒ **失败** |
 * | 7 | ⚠ `probe=1` ⇒ **探针开** | 判定错 ⇒ **失败** |
 * | 8 | ⚠ **`probe` 没设 / `=0` ⇒ 探针关** | 判定错 ⇒ **失败** |
 * | 9 | ⚠ **共存档的派生口径**（是不是共存 / 允不允许重传输） | 口径漂 ⇒ **失败** |
 *
 * ## ⚠ 为什么是**纯 JVM**
 *
 * ⚠ **默认实现才碰 [android.content.ContentResolver]** ⇒ 单测**注入一个假的读取函数**
 * ⇒ ⇒ **不碰任何 Android `Settings`**（不需要 Robolectric ⇒ 跑得快、也不受 OEM 差异影响）。
 */
class LuckRingRuntimeFlagsTest {

    // ------------------------------------------------------------------ 夹具

    /**
     * 造一份开关（**注入假的读取函数** ⇒ 不碰 Android）。
     *
     * @param values 假设置项（`key` → 原始字符串；**没给 = 没设** ⇒ 读出 `null`）。
     */
    private fun flagsOf(vararg values: Pair<String, String>): LuckRingRuntimeFlags {
        val table = values.toMap()
        return LuckRingRuntimeFlags { key -> table[key] }
    }

    // ------------------------------------------------------------------ ① 运行模式映射

    @Test
    fun `模式零映射为独占`() {
        val flags = flagsOf(LuckRingRuntimeFlags.KEY_MODE to "0")

        assertEquals(LuckRingRunMode.EXCLUSIVE, flags.runMode)
    }

    @Test
    fun `模式一映射为共存保守`() {
        val flags = flagsOf(LuckRingRuntimeFlags.KEY_MODE to "1")

        assertEquals(LuckRingRunMode.COEXIST_CONSERVATIVE, flags.runMode)
    }

    @Test
    fun `模式二映射为共存全量`() {
        val flags = flagsOf(LuckRingRuntimeFlags.KEY_MODE to "2")

        assertEquals(LuckRingRunMode.COEXIST_FULL, flags.runMode)
    }

    // ------------------------------------------------------------------ ② 兜底

    @Test
    fun `未知模式值兜底为独占`() {
        val flags = flagsOf(LuckRingRuntimeFlags.KEY_MODE to "7")

        // ⚠⚠ **反向验证点**：未知值若不兜底独占 ⇒ 这里必红
        assertEquals(LuckRingRunMode.EXCLUSIVE, flags.runMode)
    }

    @Test
    fun `模式没设时兜底为独占且探针关`() {
        val flags = flagsOf()

        // ⚠⚠ **反向验证点**：兜底口径变了 ⇒ 这里必红
        assertEquals(LuckRingRunMode.EXCLUSIVE, flags.runMode)
        assertFalse(flags.probeEnabled)
    }

    @Test
    fun `读取抛异常时兜底为独占且探针关`() {
        val flags = LuckRingRuntimeFlags { key ->
            throw IllegalStateException("某些 OEM 上读 Settings.Global 会炸：$key")
        }

        // ⚠⚠ **反向验证点**：异常若不兜底（抛出去 / 用默认值糊弄）⇒ 这里必红
        assertEquals(LuckRingRunMode.EXCLUSIVE, flags.runMode)
        assertFalse(flags.probeEnabled)
    }

    @Test
    fun `读取模式失败时探针也一并兜底为关`() {
        val flags = LuckRingRuntimeFlags { key ->
            if (key == LuckRingRuntimeFlags.KEY_MODE) {
                throw IllegalStateException("读模式炸了")
            }
            LuckRingRuntimeFlags.VALUE_ON
        }

        // ⚠⚠ **反向验证点**：「拿不到开关 ⇒ 行为与今天一致」⇒ 两项都要兜底
        assertEquals(LuckRingRunMode.EXCLUSIVE, flags.runMode)
        assertFalse(flags.probeEnabled)
    }

    // ------------------------------------------------------------------ ③ 探针开关

    @Test
    fun `探针开关为一时开启`() {
        val flags = flagsOf(LuckRingRuntimeFlags.KEY_PROBE to "1")

        assertTrue(flags.probeEnabled)
    }

    @Test
    fun `探针开关为零时关闭`() {
        val flags = flagsOf(LuckRingRuntimeFlags.KEY_PROBE to "0")

        // ⚠⚠ **反向验证点**：探针默认必须关（发布态不发探针命令）
        assertFalse(flags.probeEnabled)
    }

    // ------------------------------------------------------------------ ④ 派生口径

    @Test
    fun `独占档不做共存收敛也不裁重传输`() {
        val mode = LuckRingRunMode.EXCLUSIVE

        assertFalse(mode.isCoexistence)
        assertTrue(mode.allowsRetransmission)
    }

    @Test
    fun `共存保守档是共存档且裁掉重传输`() {
        val mode = LuckRingRunMode.COEXIST_CONSERVATIVE

        // ⚠⚠ **反向验证点**：共存-保守必须**不**做重传输（dt=6 / dt=9）
        assertTrue(mode.isCoexistence)
        assertFalse(mode.allowsRetransmission)
    }

    @Test
    fun `共存全量档是共存档且放开重传输`() {
        val mode = LuckRingRunMode.COEXIST_FULL

        assertTrue(mode.isCoexistence)
        assertTrue(mode.allowsRetransmission)
    }

    @Test
    fun `线上值与枚举一一对应`() {
        assertEquals(0, LuckRingRunMode.EXCLUSIVE.code)
        assertEquals(1, LuckRingRunMode.COEXIST_CONSERVATIVE.code)
        assertEquals(2, LuckRingRunMode.COEXIST_FULL.code)
    }

    @Test
    fun `开关的键名钉死`() {
        // ⚠⚠ **反向验证点**：键名一改 ⇒ 真机上的 adb 开关全部失效
        assertEquals("gohiking_luckring_probe", LuckRingRuntimeFlags.KEY_PROBE)
        assertEquals("gohiking_luckring_mode", LuckRingRuntimeFlags.KEY_MODE)
    }
}
