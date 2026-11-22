package com.gohiking.core.wearable.domain

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * **睡眠阶段优先级的解析与落库 wire**（审查整改：**D-151**）。
 *
 * ## ⭐ 钉死什么
 *
 * 1. ⚠ **认不出的顺序一律退回缺省**（**绝不编造**用户没排过的顺序 ⇒ PRD 红线：不编数据）；
 * 2. ⚠ **「睡眠中（深浅未分）」恒排最后**（⚠ 兜底档 ⇒ 恒最弱 ⇒ 不由用户排）；
 * 3. ⚠ wire ↔ 顺序**往返一致**。
 */
class SleepStagePriorityOrderTest {

    @Test
    fun `缺省顺序是深睡 浅睡 快速眼动 清醒 睡眠中`() {
        assertEquals(
            listOf(
                SleepStage.DEEP,
                SleepStage.LIGHT,
                SleepStage.REM,
                SleepStage.AWAKE,
                SleepStage.ASLEEP,
            ),
            DEFAULT_SLEEP_STAGE_PRIORITY,
        )
    }

    @Test
    fun `可编辑的四档不含睡眠中`() {
        // ⚠ 「睡眠中」是兜底档 ⇒ 恒最弱 ⇒ **不该由用户排**
        assertEquals(
            listOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.REM, SleepStage.AWAKE),
            EDITABLE_SLEEP_STAGES,
        )
        assertEquals(false, EDITABLE_SLEEP_STAGES.contains(SleepStage.ASLEEP))
    }

    @Test
    fun `合法的排列被原样解析`() {
        assertEquals(
            listOf(
                SleepStage.LIGHT,
                SleepStage.DEEP,
                SleepStage.AWAKE,
                SleepStage.REM,
                SleepStage.ASLEEP,
            ),
            sleepStagePriorityOf("LIGHT>DEEP>AWAKE>REM"),
        )
    }

    @Test
    fun `认不出的顺序一律退回缺省`() {
        val fallback = DEFAULT_SLEEP_STAGE_PRIORITY
        // ⚠ 少一档 / 多一档 / 有重复 / 有陌生档名 / 空 / 全是空白 ⇒ 一律退回
        assertEquals(fallback, sleepStagePriorityOf("DEEP>LIGHT>REM"))
        assertEquals(fallback, sleepStagePriorityOf("DEEP>LIGHT>REM>AWAKE>DEEP"))
        assertEquals(fallback, sleepStagePriorityOf("DEEP>LIGHT>REM>SLEEP"))
        assertEquals(fallback, sleepStagePriorityOf(""))
        assertEquals(fallback, sleepStagePriorityOf("   "))
        assertEquals(fallback, sleepStagePriorityOf(null))
    }

    @Test
    fun `wire 往返一致且不含睡眠中`() {
        val wire = sleepStagePriorityWireOf(
            listOf(SleepStage.REM, SleepStage.DEEP, SleepStage.LIGHT, SleepStage.AWAKE, SleepStage.ASLEEP),
        )
        assertEquals("REM>DEEP>LIGHT>AWAKE", wire)
        assertEquals(
            listOf(
                SleepStage.REM,
                SleepStage.DEEP,
                SleepStage.LIGHT,
                SleepStage.AWAKE,
                SleepStage.ASLEEP,
            ),
            sleepStagePriorityOf(wire),
        )
        // ⚠ 「睡眠中」**恒被剔除**（⇒ 恒在最后 ⇒ 用户排不了它）
        assertEquals(
            "DEEP>LIGHT>REM>AWAKE",
            sleepStagePriorityWireOf(DEFAULT_SLEEP_STAGE_PRIORITY),
        )
    }

    @Test
    fun `缺省 wire 与可编辑四档一致`() {
        assertEquals(
            EDITABLE_SLEEP_STAGES.joinToString(">") { it.name },
            DEFAULT_SLEEP_STAGE_PRIORITY_WIRE,
        )
    }
}
