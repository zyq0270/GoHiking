package com.gohiking.core.data.sleep

import com.gohiking.core.database.entity.SleepNightEntity
import com.gohiking.core.database.entity.SleepSegmentEntity
import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.domain.SleepStageCoverage
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * **睡眠的映射**（领域 ↔ 落库）的单测。
 *
 * ## 钉死什么
 *
 * 1. ⚠⚠ **`stage = null` 原样往返**（表侧拿不到阶段 ⇒ **绝不许**变成「浅睡」）；
 * 2. ⚠ **四个枚举值各自往返**（DEEP / LIGHT / REM / AWAKE）；
 * 3. ⚠⚠ **未知 stage 字符串 ⇒ 不崩 ⇒ 视为「无阶段」**（旧版本 / 别处写进来的）；
 * 4. ⚠ **非法段被剔掉**（复用 `SleepNight.of` 的既有行为）；
 * 5. ⚠ **归属日用 epochDay**（不存字符串）。
 */
class SleepMappersTest {

    /** 归属日（2026-11-19）。 */
    private val date: LocalDate = LocalDate.of(2026, 11, 19)

    private val src = "WEARABLE|huawei-watch|watch-1|sleep"

    /** 一夜（分段可给）。 */
    private fun night(
        segments: List<SleepSegment> = emptyList(),
        sourceId: String = src,
    ): SleepNight = SleepNight.of(date, segments, sourceId, "华为手表")

    /** 一段。 */
    private fun segment(startMs: Long, endMs: Long, stage: SleepStage?): SleepSegment =
        SleepSegment(startMs = startMs, endMs = endMs, stage = stage)

    /** 落库的段行。 */
    private fun segmentRow(startMs: Long, endMs: Long, stage: String?): SleepSegmentEntity =
        SleepSegmentEntity(
            nightId = 1L,
            startMs = startMs,
            endMs = endMs,
            durationMs = endMs - startMs,
            stage = stage,
        )

    /** 落库的夜行。 */
    private fun nightRow(sourceId: String = src, epochDay: Long = date.toEpochDay()): SleepNightEntity =
        SleepNightEntity(
            localDateEpochDay = epochDay,
            fallAsleepAtMs = 1_000L,
            wakeUpAtMs = 2_000L,
            totalSleepMs = 1_000L,
            tzOffsetMinutes = 480,
            sourceId = sourceId,
            sourceName = "华为手表",
            updatedAtMs = 3L,
        )

    // ------------------------------------------------------------------ ① 阶段往返

    /**
     * ⚠⚠ **`stage = null` 原样往返**（红线：不编数据）。
     *
     * ⚠ 表侧（华为表）**拿不到阶段** ⇒ 落库写 NULL ⇒ 读回**必须**还是 null
     * ⇒ 界面据此走「降级形态」（⚠ 编一个「浅睡」出来就是在骗用户）。
     */
    @Test
    fun `阶段为null原样往返`() {
        val original = night(listOf(segment(1_000L, 2_000L, stage = null)))

        val rows = original.toSegmentEntities()
        assertEquals(1, rows.size)
        assertNull("落库时必须是 null（不许默认填浅睡）", rows.single().stage)

        val restored = nightRow().toSleepNight(rows)
        assertNull("读回时必须还是 null", restored.segments.single().stage)
    }

    /** ⚠ **深睡**阶段往返。 */
    @Test
    fun `深睡阶段往返`() {
        val rows = night(listOf(segment(1_000L, 2_000L, SleepStage.DEEP))).toSegmentEntities()
        assertEquals("DEEP", rows.single().stage)
        assertEquals(SleepStage.DEEP, nightRow().toSleepNight(rows).segments.single().stage)
    }

    /** ⚠ **浅睡**阶段往返。 */
    @Test
    fun `浅睡阶段往返`() {
        val rows = night(listOf(segment(1_000L, 2_000L, SleepStage.LIGHT))).toSegmentEntities()
        assertEquals("LIGHT", rows.single().stage)
        assertEquals(SleepStage.LIGHT, nightRow().toSleepNight(rows).segments.single().stage)
    }

    /** ⚠ **快速眼动（REM）**阶段往返。 */
    @Test
    fun `快速眼动阶段往返`() {
        val rows = night(listOf(segment(1_000L, 2_000L, SleepStage.REM))).toSegmentEntities()
        assertEquals("REM", rows.single().stage)
        assertEquals(SleepStage.REM, nightRow().toSleepNight(rows).segments.single().stage)
    }

    /** ⚠ **清醒**阶段往返。 */
    @Test
    fun `清醒阶段往返`() {
        val rows = night(listOf(segment(1_000L, 2_000L, SleepStage.AWAKE))).toSegmentEntities()
        assertEquals("AWAKE", rows.single().stage)
        assertEquals(SleepStage.AWAKE, nightRow().toSleepNight(rows).segments.single().stage)
    }

    /**
     * ⚠⚠ **未知 stage 字符串 ⇒ 不崩 ⇒ 视为「无阶段」**。
     *
     * ⚠ 库里可能有旧版本 / 别处写进来的字符串 ⇒ **不能崩**（崩了 ⇒ 整个睡眠页打不开）。
     * ⚠ 也**不能猜**（猜成「浅睡」⇒ 编数据）⇒ 一律当「没有阶段」。
     */
    @Test
    fun `未知阶段字符串不崩视为无阶段`() {
        val rows = listOf(segmentRow(1_000L, 2_000L, stage = "SOMETHING_NEW"))
        val restored = nightRow().toSleepNight(rows)
        assertNull("未知阶段必须视为无阶段（不许猜）", restored.segments.single().stage)
        // ⚠ 阶段覆盖度随之是「完全没有阶段」
        assertEquals(
            SleepStageCoverage.NONE,
            restored.stageCoverage,
        )
    }

    // ------------------------------------------------------------------ ② 非法段与归属日

    /**
     * ⚠ **非法段（`endMs <= startMs`）被剔掉**（复用 `SleepNight.of` 的既有行为）。
     *
     * ⚠ 脏数据不该进结构 ⇒ 落库时剔掉、读回时也剔掉 ⇒ 落库与读回**同一口径**。
     */
    @Test
    fun `非法段被剔掉`() {
        val dirty = SleepNight(
            localDate = date,
            fallAsleepAtMs = 1_000L,
            wakeUpAtMs = 3_000L,
            totalSleepMs = 2_000L,
            segments = listOf(
                segment(1_000L, 2_000L, SleepStage.DEEP),
                segment(3_000L, 2_000L, SleepStage.LIGHT), // ⚠ 负长 ⇒ 非法
                segment(5_000L, 5_000L, SleepStage.REM), // ⚠ 零长 ⇒ 非法
            ),
            sourceId = src,
            sourceName = null,
        )

        val rows = dirty.toSegmentEntities()
        assertEquals("只应留下一个合法段", 1, rows.size)
        assertEquals(1_000L, rows.single().startMs)

        // ⚠ 读回时同样剔掉（库里万一有脏行也不怕）
        val restored = nightRow().toSleepNight(
            listOf(
                segmentRow(1_000L, 2_000L, "DEEP"),
                segmentRow(3_000L, 2_000L, "LIGHT"),
            ),
        )
        assertEquals(1, restored.segments.size)
    }

    /**
     * ⚠ **归属日用 epochDay**（不存字符串 ⇒ 排序与范围查询零成本）。
     */
    @Test
    fun `归属日用epochDay往返`() {
        val entity = night(listOf(segment(1_000L, 2_000L, null))).toNightEntity(
            tzOffsetMinutes = 480,
            updatedAtMs = 3L,
        )
        assertEquals(date.toEpochDay(), entity.localDateEpochDay)

        val restored = entity.toSleepNight(emptyList())
        assertEquals(date, restored.localDate)
    }

    /**
     * ⚠ **时区偏移原样带出**（界面还原「那一晚的本地时刻」要用）。
     */
    @Test
    fun `时区偏移原样带出`() {
        val entity = night(listOf(segment(1_000L, 2_000L, null))).toNightEntity(
            tzOffsetMinutes = -300,
            updatedAtMs = 3L,
        )
        assertEquals(-300, entity.tzOffsetMinutes)
    }

    /**
     * ⚠ **来源是夜级的**（不是段级）⇒ 分段行里**没有**来源列。
     */
    @Test
    fun `来源挂在夜这一层`() {
        val original = night(
            listOf(segment(1_000L, 2_000L, null)),
            sourceId = "WEARABLE|jring|ring-1|sleep",
        )
        val entity = original.toNightEntity(tzOffsetMinutes = 480, updatedAtMs = 3L)
        assertEquals("WEARABLE|jring|ring-1|sleep", entity.sourceId)
        assertEquals("华为手表", entity.sourceName)

        // ⚠ `toSegmentEntities` 是 **`SleepNight` 的扩展**（不是 entity 的）⇒ 拿原始夜去展开段行，
        //   再用 entity 把夜读回来（`nightId` 不进领域类型 ⇒ 无所谓）。
        val restored = entity.toSleepNight(original.toSegmentEntities())
        assertEquals("WEARABLE|jring|ring-1|sleep", restored.sourceId)
        assertEquals("华为手表", restored.sourceName)
    }
}
