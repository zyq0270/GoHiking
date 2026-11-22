package com.gohiking.core.wearable.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * **睡眠多源融合**（[mergeSleepNights]）的单元测试（**纯 JVM** ⇒ 不需要设备）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **完全不重叠 ⇒ 两段都在**（⚠ 落成**两夜**） | 丢掉一段 ⇒ 失败 |
 * | 2 | **部分重叠 ⇒ 重叠区归深睡侧** | 改成「重叠取**先到**」⇒ **失败** |
 * | 3 | **完全重叠 ⇒ 高阶段那条全赢** | 改成「重叠取先到」⇒ **失败** |
 * | 4 | **三源混合 ⇒ 逐片择优** | 改成「整段取最高」⇒ 失败 |
 * | 5 | **「无阶段」让位但不重叠部分保留** | 把它当浅睡 ⇒ **失败** |
 * | 6 | **null vs null 不崩且结果确定** | 抛异常 ⇒ 失败 |
 * | 7 | **零长度 / 负长度段被跳过** | 不跳 ⇒ 失败 |
 * | 8 | **与输入顺序无关** | 依赖输入次序 ⇒ **失败** |
 * | 9 | **两次调用结果相同** | 有隐藏状态 ⇒ **失败** |
 * | 10 | **切片点精确、边界不丢** | 丢边界 ⇒ 失败 |
 * | 11 | **相邻同阶段 ⇒ 落库前归并** | 不归并 ⇒ 失败（段表膨胀） |
 * | 12 | **输出分段互不重叠** | 重叠 ⇒ 失败 |
 * | 13 | ⚠ **跨源同夜、不同归属日 ⇒ 融成一夜** | 按归属日分组 ⇒ **失败**（库里落两行） |
 * | 14 | ⚠ **来源显示名与输入顺序无关** | 取「输入里的第一个」⇒ **失败** |
 * | 15 | ⚠⭐ **同一天、不连通 ⇒ 两夜**（B6） | 按归属日归并 ⇒ **失败**（本次改动的钉子） |
 * | 16 | ⚠⭐ **空夜被丢弃**（B8） | 保留空夜 ⇒ **失败**（库里落死行） |
 * | 17 | ⚠⭐ **单源 ⇒ 保留该源；多源 ⇒ 融合源**（B9 / B10） | 谎报来源 ⇒ 失败 |
 * | 18 | ⚠⭐ **同源多份显示名 ⇒ 取字典序最小**（B11） | 取「输入里的第一个」⇒ **失败** |
 *
 * ## ⭐⭐ **所有者裁定（2026-11-20）逐条对应到用例**
 *
 * | 裁定 | 钉它的用例 |
 * |---|---|
 * | ① **不冲突 ⇒ 各按各的**（并集 ⇒ 一段都不许丢） | `同一天的两段不连通的睡眠算两夜且一段都不许丢`、`不重叠部分的时长一分不少`、`切片点精确边界不丢` |
 * | ② **冲突 ⇒ 取更深的**（深睡 > 浅睡 > 快速眼动 > 清醒） | `部分重叠时重叠区归深睡侧`、`完全重叠时高阶段那条全赢`、`冲突时按深睡浅睡快速眼动清醒的次序取更深的`、`可覆盖的优先级会生效` |
 * | ③ **阶段不同 ⇒ 拆分成更细的阶段再融合**（切片点 = 各分段端点 ⇒ 每片独立择优） | `三源混合时逐片择优`、`切点就是所有分段的端点`、`相邻的同阶段段在落库前归并`、`输出的分段互不重叠` |
 * | ④ **确定性**（同样输入 ⇒ 同样输出；**与输入顺序无关**） | `与输入顺序无关`、`打乱顺序后逐字相同`、`两次调用结果相同`、`来源显示名与输入顺序无关` |
 * | ⑤ **无阶段 = 优先级最低**（让位）⇒ 但**不重叠部分绝不丢** | `没有阶段的一侧让位但不重叠部分保留`、`无阶段连清醒都让位`、`两侧都是没有阶段时不崩且结果确定` |
 *
 * ## ⚠⚠ 本次改动的两条口径（**钉子**）
 *
 * 1. ⚠⭐ **一个连通分量 = 一夜**（⚠ **不再按归属日归并**）
 *    ⇒ ⇒ 同一天里的两段**独立**睡眠（中间有空档）⇒ **两夜**（旧行为：一夜）。
 * 2. ⚠⭐ **空夜丢弃**（输入里没有合法段的夜 ⇒ **不再输出**）
 *    ⇒ ⇒ 区间读法永远读不到没有区间的行 ⇒ 保留它 = 落**死行**（旧行为：一个空夜）。
 *
 * ## ⚠ 夹具说明
 *
 * ⚠ **简单夹具**（`0` / `100` / `200` 毫秒）⇒ 它们的**归属日由时区偏移算出**（epoch 0 附近 ⇒ 同一个归属日）
 * ⇒ ⇒ 但 ⚠ **归属日不再决定分夜** ⇒ ⇒ **是否连成一夜只看时间上有没有空档**。
 * ⚠ **日期敏感**的用例（跨午夜 / 跨归属日）⇒ 用**真实 epoch 秒**（[utc2310Local] 那套）。
 */
class SleepNightMergerTest {

    // ------------------------------------------------------------------ 夹具

    /** 东八区（分钟）—— ⚠ **必填**：归属日 = 首段开始时刻的本地日期。 */
    private val tzPlus8: Int = 480

    /** 归属日（**只用于夹具的入参** ⇒ ⚠ **融合结果里的归属日由分段算出来**）。 */
    private val date: LocalDate = LocalDate.parse("2026-11-19")

    /** 2026-11-19T00:00:00Z（epoch 秒）。 */
    private val utcMidnight1119: Long = 1795046400L

    /** 2026-11-19T15:10:00Z（= 本地 UTC+8 的 2026-11-19 23:10）。 */
    private val utc2310Local: Long = utcMidnight1119 + 15 * 3600 + 10 * 60

    /** 秒 → 毫秒。 */
    private fun ms(epochSeconds: Long): Long = epochSeconds * 1000L

    /** 一段（毫秒）。 */
    private fun seg(startMs: Long, endMs: Long, stage: SleepStage?): SleepSegment =
        SleepSegment(startMs = startMs, endMs = endMs, stage = stage)

    /** 一夜（**走正式工厂** ⇒ 非法段会被剔掉）。 */
    private fun night(sourceId: String, vararg segments: SleepSegment): SleepNight =
        SleepNight.of(date, segments.toList(), sourceId, sourceName = null)

    /** 一夜（**带显示名快照**）—— ⚠ 用来钉死「显示名取值与输入顺序无关」。 */
    private fun nightWithName(
        sourceId: String,
        sourceName: String?,
        vararg segments: SleepSegment,
    ): SleepNight = SleepNight.of(date, segments.toList(), sourceId, sourceName = sourceName)

    /**
     * 一夜（**直接构造** ⇒ 故意塞进非法段，测融合层自己的那道闸）。
     *
     * ⚠ 之所以要这条夹具：正式工厂 [SleepNight.of] **已经**剔掉了非法段
     * ⇒ ⇒ 融合函数**必须自己再挡一次**（将来的落库 / 反序列化路径不一定走那个工厂）。
     */
    private fun rawNight(sourceId: String, segments: List<SleepSegment>): SleepNight = SleepNight(
        localDate = date,
        fallAsleepAtMs = segments.firstOrNull()?.startMs,
        wakeUpAtMs = segments.lastOrNull()?.endMs,
        totalSleepMs = segments.sumOf { it.endMs - it.startMs },
        segments = segments,
        sourceId = sourceId,
        sourceName = null,
    )

    // ------------------------------------------------------------------ ① 不冲突

    @Test
    fun `同一天的两段不连通的睡眠算两夜且一段都不许丢`() {
        // ⚠⚠⚠ **本次改动的钉子（B6）**：同一天、两段**中间有空档**的睡眠
        //   ⇒ ⇒ **两夜**（⚠ 旧行为是按归属日归并成一夜 ⇒ 与「支持多个睡眠段」直接冲突）
        val merged = mergeSleepNights(
            listOf(
                night("A", seg(0L, 100L, null)),
                night("B", seg(200L, 300L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        assertEquals(2, merged.size)
        // ⚠ 第一夜 = `[0, 100)`
        assertEquals(1, merged[0].segments.size)
        assertEquals(0L, merged[0].segments[0].startMs)
        assertEquals(100L, merged[0].segments[0].endMs)
        assertEquals(100L, merged[0].totalSleepMs)
        // ⚠ 第二夜 = `[200, 300)`
        assertEquals(1, merged[1].segments.size)
        assertEquals(200L, merged[1].segments[0].startMs)
        assertEquals(300L, merged[1].segments[0].endMs)
        assertEquals(100L, merged[1].totalSleepMs)
        // ⚠ 裁定 ①：**不冲突 ⇒ 各按各的** ⇒ ⇒ **一段都不许丢**（两夜合计 = 200）
        assertEquals(200L, merged.sumOf { it.totalSleepMs })
    }

    @Test
    fun `不连通的夜各自保留自己的来源`() {
        // ⚠ 两夜**互不连通** ⇒ ⇒ 每夜**只有一个贡献来源** ⇒ ⇒ **不谎报来源**（不是融合源）
        val merged = mergeSleepNights(
            listOf(
                night("A", seg(0L, 100L, null)),
                night("B", seg(200L, 300L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        assertEquals(2, merged.size)
        assertEquals("A", merged[0].sourceId)
        assertEquals("B", merged[1].sourceId)
    }

    @Test
    fun `只有一个来源时保留原来源`() {
        val merged = mergeSleepNights(
            listOf(
                night("WEARABLE|jring|ring-1|sleep", seg(0L, 100L, SleepStage.LIGHT)),
                night("WEARABLE|jring|ring-1|sleep", seg(100L, 200L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        // ⚠ 两段**相接** ⇒ 同一夜 ⇒ ⇒ 单源 ⇒ 保留原来源（**不**融合成 FUSED）
        assertEquals(1, merged.size)
        assertEquals("WEARABLE|jring|ring-1|sleep", merged[0].sourceId)
    }

    @Test
    fun `不重叠部分的时长一分不少`() {
        // ⚠ 裁定 ①：**不冲突 ⇒ 各按各的** ⇒ ⇒ **并集的长度不许少一分**
        val merged = mergeSleepNights(
            listOf(
                night("A", seg(0L, 100L, null)),
                night("B", seg(200L, 300L, SleepStage.DEEP)),
                night("C", seg(400L, 500L, SleepStage.REM)),
            ),
            tzPlus8,
        )

        // ⚠ 三段**中间都有空档** ⇒ ⇒ **三夜**（⚠ 归属日不再决定分夜）
        assertEquals(3, merged.size)
        assertEquals(listOf(0L, 200L, 400L), merged.map { it.segments.single().startMs })
        assertEquals(listOf(100L, 300L, 500L), merged.map { it.segments.single().endMs })
        // ⚠ 总时长 = 各段之和 = 300（= 并集长度 ⇒ 一分不少）
        assertEquals(300L, merged.sumOf { it.totalSleepMs })
    }

    @Test
    fun `不重叠且阶段不同的两段各算各的一夜`() {
        // ⚠⚠ **本次改动的钉子（B7）**：不重叠 ⇒ ⇒ **各按各的** ⇒ ⇒ **一段都不许丢**
        val merged = mergeSleepNights(
            listOf(
                night("A", seg(0L, 100L, SleepStage.LIGHT)),
                night("B", seg(200L, 300L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        assertEquals(2, merged.size)
        assertEquals(listOf(SleepSegment(0L, 100L, SleepStage.LIGHT)), merged[0].segments)
        assertEquals(listOf(SleepSegment(200L, 300L, SleepStage.DEEP)), merged[1].segments)
        assertEquals(100L, merged[0].totalSleepMs)
        assertEquals(100L, merged[1].totalSleepMs)
    }

    // ------------------------------------------------------------------ ② 冲突

    @Test
    fun `部分重叠时重叠区归深睡侧`() {
        val merged = mergeSleepNights(
            listOf(
                night("watch", seg(0L, 100L, null)),
                night("ring", seg(50L, 150L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        assertEquals(1, merged.size)
        val segments = merged[0].segments
        // ⚠ 不重叠的那一半**保留**（且阶段仍是 null ⇒ 没有替表侧编阶段）
        assertEquals(SleepSegment(0L, 50L, null), segments[0])
        // ⚠ 重叠区 [50, 100) ⇒ **深睡赢** ⇒ 再与 [100, 150) **同阶段相接** ⇒ 落库前归并成一段
        assertEquals(SleepSegment(50L, 150L, SleepStage.DEEP), segments[1])
        assertEquals(150L, merged[0].totalSleepMs)
    }

    @Test
    fun `重叠区的时长只算一次且无阶段那侧的不重叠部分原样保留`() {
        // ⚠⚠ **本次改动的钉子（B5 / B13）**：
        //   - 重叠区 = **胜出方**的阶段（DEEP 赢）；
        //   - 无阶段那侧的**不重叠部分保留**（阶段仍是 null ⇒ 没有替表侧编阶段）；
        //   - ⚠ `totalSleepMs` = **并集长度 = 150**（⚠ **不是** 100 + 100 = 200 ⇒ 重叠区不许重算）
        val merged = mergeSleepNights(
            listOf(
                night("watch", seg(0L, 100L, null)),
                night("ring", seg(50L, 150L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        assertEquals(1, merged.size)
        assertEquals(
            listOf(
                SleepSegment(0L, 50L, null),
                SleepSegment(50L, 150L, SleepStage.DEEP),
            ),
            merged[0].segments,
        )
        assertEquals(150L, merged[0].totalSleepMs)
    }

    @Test
    fun `完全重叠时高阶段那条全赢`() {
        val merged = mergeSleepNights(
            listOf(
                night("watch", seg(0L, 100L, SleepStage.LIGHT)),
                night("ring", seg(0L, 100L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        assertEquals(1, merged.size)
        assertEquals(1, merged[0].segments.size)
        assertEquals(SleepSegment(0L, 100L, SleepStage.DEEP), merged[0].segments[0])
    }

    @Test
    fun `三源混合时逐片择优`() {
        val merged = mergeSleepNights(
            listOf(
                night("A", seg(0L, 100L, SleepStage.LIGHT)),
                night("B", seg(20L, 60L, SleepStage.DEEP)),
                night("C", seg(40L, 80L, SleepStage.REM)),
            ),
            tzPlus8,
        )

        assertEquals(1, merged.size)
        // ⚠ 切片择优的**阶段时间线**：浅睡 → 深睡 → 浅睡
        //   ⇒ ⚠ 相邻**同阶段**的片**落库前归并**（⚠ 段表不膨胀）
        assertEquals(
            listOf(
                SleepSegment(0L, 20L, SleepStage.LIGHT),
                SleepSegment(20L, 60L, SleepStage.DEEP),
                SleepSegment(60L, 100L, SleepStage.LIGHT),
            ),
            merged[0].segments,
        )
        assertEquals(100L, merged[0].totalSleepMs)
    }

    @Test
    fun `没有阶段的一侧让位但不重叠部分保留`() {
        val merged = mergeSleepNights(
            listOf(
                night("ring", seg(50L, 150L, SleepStage.DEEP)),
                night("watch", seg(0L, 100L, null)),
            ),
            tzPlus8,
        )

        val segments = merged[0].segments
        assertEquals(2, segments.size)
        // ⚠⚠ 表侧不重叠的那一半**保留**（阶段仍为 null）
        assertEquals(SleepSegment(0L, 50L, null), segments[0])
        assertEquals(SleepSegment(50L, 150L, SleepStage.DEEP), segments[1])
    }

    @Test
    fun `两侧都是没有阶段时不崩且结果确定`() {
        val merged = mergeSleepNights(
            listOf(
                night("watch", seg(0L, 100L, null)),
                night("watch2", seg(50L, 150L, null)),
            ),
            tzPlus8,
        )

        assertEquals(1, merged.size)
        // ⚠ 两边都**没有阶段** ⇒ 同一段连续睡眠 ⇒ 阶段全是 null ⇒
        //   ⇒ 落库前归并 ⇒ **一段**（⚠ 阶段时间线一点没丢：还是「没有阶段」）
        assertEquals(
            listOf(
                SleepSegment(0L, 150L, null),
            ),
            merged[0].segments,
        )
        assertEquals(150L, merged[0].totalSleepMs)
    }

    @Test
    fun `可覆盖的优先级会生效`() {
        // ⚠ 覆盖成「清醒优先」⇒ 重叠区归清醒
        val merged = mergeSleepNights(
            listOf(
                night("watch", seg(0L, 100L, SleepStage.DEEP)),
                night("ring", seg(50L, 150L, SleepStage.AWAKE)),
            ),
            stagePriority = listOf(SleepStage.AWAKE, SleepStage.LIGHT, SleepStage.REM, SleepStage.DEEP),
            tzOffsetMinutes = tzPlus8,
        )

        assertEquals(
            listOf(
                SleepSegment(0L, 50L, SleepStage.DEEP),
                SleepSegment(50L, 150L, SleepStage.AWAKE),
            ),
            merged[0].segments,
        )
    }

    @Test
    fun `冲突时按深睡浅睡快速眼动清醒的次序取更深的`() {
        // ⚠⚠ 裁定 ②：**深睡 > 浅睡 > 快速眼动 > 清醒**
        //   ⇒ ⇒ **每一对**都要验（⚠ 只验「深睡 vs 浅睡」⇒ 其它档次可能悄悄反了）
        val order = listOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.REM, SleepStage.AWAKE)
        for (i in order.indices) {
            for (j in i + 1 until order.size) {
                val deeper = order[i]
                val shallower = order[j]
                val merged = mergeSleepNights(
                    listOf(
                        night("shallower", seg(0L, 100L, shallower)),
                        night("deeper", seg(0L, 100L, deeper)),
                    ),
                    tzPlus8,
                )
                assertEquals(
                    "「$deeper」 vs 「$shallower」：重叠区必须归更深的那个",
                    listOf(SleepSegment(0L, 100L, deeper)),
                    merged[0].segments,
                )
            }
        }
    }

    @Test
    fun `无阶段连清醒都让位`() {
        // ⚠⚠ 裁定 ⑤：「无阶段」= **最低档** ⇒ 连**清醒**都让位
        //   ⇒ ⇒ 但**不重叠的部分照旧保留**（表侧那段不能凭空消失）
        val merged = mergeSleepNights(
            listOf(
                night("watch", seg(0L, 100L, null)),
                night("ring", seg(50L, 150L, SleepStage.AWAKE)),
            ),
            tzPlus8,
        )

        val segments = merged[0].segments
        assertEquals(2, segments.size)
        // ⚠ 表侧不重叠的那一半**保留**（阶段仍是 null ⇒ 没有替表侧编阶段）
        assertEquals(SleepSegment(0L, 50L, null), segments[0])
        // ⚠ 重叠区 [50, 100) ⇒ **清醒赢**（清醒 > 无阶段）
        assertEquals(SleepSegment(50L, 150L, SleepStage.AWAKE), segments[1])
    }

    // ------------------------------------------------------------------ ③ 脏数据

    @Test
    fun `零长度段被跳过`() {
        val merged = mergeSleepNights(
            listOf(
                rawNight(
                    "watch",
                    listOf(
                        seg(0L, 100L, null),
                        seg(50L, 50L, SleepStage.DEEP),   // ⚠ 零长
                    ),
                ),
            ),
            tzPlus8,
        )

        assertEquals(1, merged.size)
        assertEquals(1, merged[0].segments.size)
        assertEquals(SleepSegment(0L, 100L, null), merged[0].segments[0])
        assertEquals(100L, merged[0].totalSleepMs)
    }

    @Test
    fun `负长度段被跳过`() {
        val merged = mergeSleepNights(
            listOf(
                rawNight(
                    "watch",
                    listOf(
                        seg(0L, 100L, null),
                        seg(200L, 150L, SleepStage.DEEP),  // ⚠ 负长
                    ),
                ),
            ),
            tzPlus8,
        )

        assertEquals(1, merged.size)
        assertEquals(1, merged[0].segments.size)
        assertEquals(SleepSegment(0L, 100L, null), merged[0].segments[0])
        assertEquals(100L, merged[0].totalSleepMs)
    }

    @Test
    fun `全是非法段的夜被丢弃`() {
        // ⚠⚠⚠ **本次改动的钉子（B8）**：⚠ **空夜丢弃**
        //   ⇒ ⇒ 区间读法（`nightsOverlapping`）永远命中不到没有区间的行
        //   ⇒ ⇒ 保留它 = 往库里塞**永远读不出来的死行**（⚠ 旧行为是保留一个空夜）
        val merged = mergeSleepNights(
            listOf(
                rawNight("watch", listOf(seg(50L, 50L, null))),
                rawNight("ring", listOf(seg(200L, 150L, SleepStage.DEEP))),
            ),
            tzPlus8,
        )

        assertTrue("空夜必须被丢弃", merged.isEmpty())
    }

    @Test
    fun `一个空夜和一个正常夜一起输入时只输出正常夜`() {
        val merged = mergeSleepNights(
            listOf(
                rawNight("watch", listOf(seg(50L, 50L, null))),
                night("ring", seg(0L, 100L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        assertEquals(1, merged.size)
        assertEquals(1, merged[0].segments.size)
        assertEquals(SleepSegment(0L, 100L, SleepStage.DEEP), merged[0].segments[0])
        // ⚠ 空夜**没贡献数据** ⇒ ⇒ 不参与来源判定 ⇒ 来源 = 贡献者「ring」
        assertEquals("ring", merged[0].sourceId)
    }

    @Test
    fun `输出里不许有非法段`() {
        // ⚠ 脏段（0 / 负长）**不占时间轴** ⇒ ⇒ 不许切出额外的边界、更不许留在结果里
        val merged = mergeSleepNights(
            listOf(
                rawNight(
                    "watch",
                    listOf(
                        seg(0L, 100L, null),
                        seg(50L, 50L, null),      // ⚠ 零长
                    ),
                ),
                rawNight(
                    "ring",
                    listOf(
                        seg(50L, 150L, SleepStage.DEEP),
                        seg(200L, 150L, SleepStage.DEEP),  // ⚠ 负长
                    ),
                ),
            ),
            tzPlus8,
        )

        val segments = merged[0].segments
        segments.forEach { segment ->
            assertTrue("非法段漏进了结果：$segment", segment.isValid)
        }
        assertEquals(
            listOf(
                SleepSegment(0L, 50L, null),
                SleepSegment(50L, 150L, SleepStage.DEEP),
            ),
            segments,
        )
    }

    @Test
    fun `含非法段的输入输出里没有非法段`() {
        // ⚠⚠ **本次改动的钉子（B14）**：⚠ `endMs <= startMs` 的段**一律不进结果**
        val merged = mergeSleepNights(
            listOf(
                rawNight(
                    "watch",
                    listOf(
                        seg(0L, 100L, null),
                        seg(120L, 120L, SleepStage.DEEP),   // ⚠ 零长
                        seg(300L, 200L, SleepStage.REM),    // ⚠ 负长
                    ),
                ),
            ),
            tzPlus8,
        )

        assertEquals(1, merged.size)
        merged.forEach { night ->
            night.segments.forEach { segment ->
                assertTrue("非法段漏进了结果：$segment", segment.isValid)
            }
        }
        assertEquals(listOf(SleepSegment(0L, 100L, null)), merged[0].segments)
        assertEquals(100L, merged[0].totalSleepMs)
    }

    // ------------------------------------------------------------------ ④ 来源判定

    @Test
    fun `单源时来源与显示名都保留`() {
        // ⚠⚠ **本次改动的钉子（B9）**
        val merged = mergeSleepNights(
            listOf(
                nightWithName("WEARABLE|jring|ring-1|sleep", "智能戒指", seg(0L, 100L, SleepStage.LIGHT)),
            ),
            tzPlus8,
        )

        assertEquals(1, merged.size)
        assertEquals("WEARABLE|jring|ring-1|sleep", merged[0].sourceId)
        assertEquals("智能戒指", merged[0].sourceName)
    }

    @Test
    fun `多源时来源是融合源且显示名为空`() {
        // ⚠⚠ **本次改动的钉子（B10）**
        val merged = mergeSleepNights(
            listOf(
                nightWithName("watch", "华为表", seg(0L, 100L, null)),
                nightWithName("ring", "智能戒指", seg(50L, 150L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        assertEquals(1, merged.size)
        // ⚠ 融合出来的夜**不是任何一台设备的数据** ⇒ 自成一家（不谎报来源）
        assertEquals(SLEEP_FUSED_SOURCE_ID, merged[0].sourceId)
        // ⚠ 融合源**没有**自己的显示名 ⇒ 由界面按 `kind = FUSED` 本地化
        assertNull(merged[0].sourceName)
    }

    @Test
    fun `同一来源的多份显示名取字典序最小且与输入顺序无关`() {
        // ⚠⚠ **本次改动的钉子（B11）**：同两源（同一个 sourceId）、同阶段、**不同 sourceName**
        //   ⇒ ⇒ 显示名取**字典序最小**的非空名（⚠ 不是「输入里的第一个」）
        val a = nightWithName("WEARABLE|jring|ring-1|sleep", "手表名-B", seg(0L, 100L, SleepStage.LIGHT))
        val b = nightWithName("WEARABLE|jring|ring-1|sleep", "手表名-A", seg(100L, 200L, SleepStage.LIGHT))

        val ordered = mergeSleepNights(listOf(a, b), tzPlus8)
        val reversed = mergeSleepNights(listOf(b, a), tzPlus8)

        // ⚠⚠ 两次结果**逐字相同**（⇒ 不依赖输入顺序）
        assertEquals(ordered, reversed)
        // ⚠ 两段**相接** ⇒ 同一夜 ⇒ ⇒ 单源 ⇒ 保留该来源
        assertEquals(1, ordered.size)
        assertEquals("WEARABLE|jring|ring-1|sleep", ordered[0].sourceId)
        // ⚠ 确定性取值：同一 sourceId 下**字典序最小**的非空显示名
        assertEquals("手表名-A", ordered[0].sourceName)
    }

    @Test
    fun `来源显示名与输入顺序无关`() {
        // ⚠⚠ 同一个来源、**两份显示名**（设备改名了）⇒ ⚠ 取哪个**不许**看输入顺序
        val a = nightWithName("WEARABLE|jring|ring-1|sleep", "手表名-A", seg(0L, 100L, null))
        val b = nightWithName("WEARABLE|jring|ring-1|sleep", "手表名-B", seg(200L, 300L, null))

        val ordered = mergeSleepNights(listOf(a, b), tzPlus8)
        val reversed = mergeSleepNights(listOf(b, a), tzPlus8)

        // ⚠⚠ 两次结果**逐字相同**（⇒ 不依赖输入顺序）
        assertEquals(ordered, reversed)
        // ⚠ 确定性取值：同一 sourceId 下**字典序最小**的非空显示名
        assertEquals("手表名-A", ordered[0].sourceName)
    }

    // ------------------------------------------------------------------ ⑤ 确定性

    @Test
    fun `与输入顺序无关`() {
        val a = night("A", seg(0L, 100L, SleepStage.LIGHT))
        val b = night("B", seg(20L, 60L, SleepStage.DEEP))
        val c = night("C", seg(40L, 80L, SleepStage.REM))

        val ordered = mergeSleepNights(listOf(a, b, c), tzPlus8)
        val shuffled = mergeSleepNights(listOf(c, a, b), tzPlus8)
        val reversed = mergeSleepNights(listOf(b, c, a), tzPlus8)

        assertEquals(ordered, shuffled)
        assertEquals(ordered, reversed)
    }

    @Test
    fun `两次调用结果相同`() {
        val input = listOf(
            night("A", seg(0L, 100L, SleepStage.LIGHT)),
            night("B", seg(20L, 60L, SleepStage.DEEP)),
        )

        assertEquals(mergeSleepNights(input, tzPlus8), mergeSleepNights(input, tzPlus8))
    }

    @Test
    fun `打乱顺序后逐字相同`() {
        // ⚠⚠ 裁定 ④：**与输入顺序无关** ⇒ ⇒ 换任何排列 ⇒ **逐字相同**
        //   ⇒ ⇒ 这里刻意**跨两个归属日**（⇒ 排序 / 分组也得不看输入次序）
        val a = night("A", seg(0L, 100L, null))
        val b = night("B", seg(20L, 60L, SleepStage.DEEP))
        val c = night("C", seg(40L, 80L, SleepStage.REM))
        val d = SleepNight.of(
            LocalDate.parse("2026-11-20"),
            listOf(seg(ms(utc2310Local + 24 * 3600L), ms(utc2310Local + 24 * 3600L + 100L), SleepStage.LIGHT)),
            "D",
        )

        val expected = mergeSleepNights(listOf(a, b, c, d), tzPlus8)
        listOf(
            listOf(d, c, b, a),
            listOf(b, d, a, c),
            listOf(c, a, d, b),
            listOf(a, c, b, d),
            listOf(d, a, c, b),
        ).forEach { permutation ->
            assertEquals(expected, mergeSleepNights(permutation, tzPlus8))
        }
        // ⚠ 输出按**分量首段起点**升序（⇒ 界面按时间展示 ⇒ 顺序稳定）
        assertEquals(2, expected.size)
        assertEquals(LocalDate.parse("2026-11-20"), expected[1].localDate)
    }

    @Test
    fun `打乱输入与调换参数顺序后逐字相同`() {
        // ⚠⚠ **本次改动的钉子（B12）**：⚠ **与输入顺序无关** + ⚠ **与参数书写顺序无关**
        val a = night("A", seg(0L, 100L, SleepStage.LIGHT))
        val b = night("B", seg(200L, 300L, SleepStage.DEEP))
        val c = night("C", seg(400L, 500L, SleepStage.REM))

        val expected = mergeSleepNights(listOf(a, b, c), tzPlus8)
        assertEquals(expected, mergeSleepNights(listOf(c, a, b), tzPlus8))
        assertEquals(expected, mergeSleepNights(listOf(b, c, a), tzPlus8))
        // ⚠ **调换参数书写顺序**（⚠ 命名参数 ⇒ 调用点自己看得见）
        assertEquals(
            expected,
            mergeSleepNights(tzOffsetMinutes = tzPlus8, nights = listOf(a, b, c)),
        )
    }

    // ------------------------------------------------------------------ ⑥ 切片与归并

    @Test
    fun `切片点精确边界不丢`() {
        val merged = mergeSleepNights(
            listOf(
                night("watch", seg(0L, 100L, null)),
                night("ring", seg(50L, 150L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        val segments = merged[0].segments
        // ⚠ 切点 = 所有端点 ⇒ {0, 50, 100, 150} ⇒ **一段都不许丢**
        assertEquals(0L, segments.first().startMs)
        assertEquals(150L, segments.last().endMs)
        assertEquals(150L, merged[0].totalSleepMs)
        // ⚠ 相邻的片**首尾相接**（⇒ 中间没有空洞）
        segments.zipWithNext().forEach { (a, b) ->
            assertEquals(a.endMs, b.startMs)
        }
    }

    @Test
    fun `相邻的同阶段段在落库前归并`() {
        val merged = mergeSleepNights(
            listOf(
                night("watch", seg(0L, 100L, null)),
                night("ring", seg(50L, 150L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        val segments = merged[0].segments
        // ⚠⚠ 切片本该是 `(50,100,DEEP)` + `(100,150,DEEP)` ⇒ **落库前归并**成一段
        //   ⇒ ⇒ 段表不膨胀（⚠ 段表**没有 origin 列** ⇒ 切片痕迹进了库根本没人看得到）
        assertEquals(2, segments.size)
        assertEquals(SleepSegment(0L, 50L, null), segments[0])
        assertEquals(SleepSegment(50L, 150L, SleepStage.DEEP), segments[1])
    }

    @Test
    fun `中间有空档的同阶段段不归并且算两夜`() {
        val merged = mergeSleepNights(
            listOf(
                night("A", seg(0L, 100L, SleepStage.DEEP)),
                night("B", seg(150L, 250L, SleepStage.DEEP)),
            ),
            tzPlus8,
        )

        // ⚠ 中间**有空档**（100 → 150）⇒ 那是**醒着** ⇒ ⇒ **两夜**（⚠ 不是按归属日归并成一夜）
        assertEquals(2, merged.size)
        assertEquals(listOf(SleepSegment(0L, 100L, SleepStage.DEEP)), merged[0].segments)
        assertEquals(listOf(SleepSegment(150L, 250L, SleepStage.DEEP)), merged[1].segments)
    }

    @Test
    fun `切点就是所有分段的端点`() {
        // ⚠⚠ 裁定 ③：**切片点 = 各分段端点** ⇒ ⇒ 每片独立择优
        val merged = mergeSleepNights(
            listOf(
                night("A", seg(0L, 100L, null)),
                night("B", seg(50L, 150L, SleepStage.DEEP)),
                night("C", seg(120L, 200L, SleepStage.REM)),
            ),
            tzPlus8,
        )

        // ⚠ 端点 = {0, 50, 100, 120, 150, 200} ⇒ 切成 5 片 ⇒ 归并后剩 3 段
        //   ⇒ ⚠ 阶段时间线仍是「无 → 深 → REM」（⚠ 归并只合并**同阶段**的相邻片）
        assertEquals(
            listOf(
                SleepSegment(0L, 50L, null),
                SleepSegment(50L, 150L, SleepStage.DEEP),
                SleepSegment(150L, 200L, SleepStage.REM),
            ),
            merged[0].segments,
        )
        // ⚠ 并集长度 = [0, 200) = 200（各片首尾相接 ⇒ 中间没有空洞）
        assertEquals(200L, merged[0].totalSleepMs)
    }

    @Test
    fun `输出的分段互不重叠`() {
        val merged = mergeSleepNights(
            listOf(
                night("A", seg(0L, 100L, SleepStage.LIGHT)),
                night("B", seg(20L, 60L, SleepStage.DEEP)),
                night("C", seg(40L, 80L, SleepStage.REM)),
                night("D", seg(30L, 90L, SleepStage.AWAKE)),
            ),
            tzPlus8,
        )

        val segments = merged[0].segments
        segments.zipWithNext().forEach { (a, b) ->
            assertTrue("分段重叠：$a 与 $b", a.endMs <= b.startMs)
        }
        // ⚠ 总时长 = 各段之和（互不重叠 ⇒ 就是并集的时长）
        assertEquals(segments.sumOf { it.endMs - it.startMs }, merged[0].totalSleepMs)
    }

    // ------------------------------------------------------------------ ⑦ 跨归属日

    @Test
    fun `跨源同夜不同归属日融成一夜`() {
        // ⚠⚠⚠ **同一个物理夜**，但两个来源**算出了不同的归属日**：
        //   - 表侧：23:10 → 07:05 ⇒ 整段算 **11-19**；
        //   - 戒指侧：00:10 → 01:00 ⇒ 算 **11-20**；
        // ⇒ ⇒ **绝对时间交叠** ⇒ ⇒ 其实是**同一夜** ⇒ 必须**并成一夜**
        // ⇒ ⇒ 否则 ⇒ **库里落两行** ⇒ 同一夜显示两遍 + 时长看着像重复计了。
        val watch = SleepNight.of(
            localDate = LocalDate.parse("2026-11-19"),
            segments = listOf(seg(ms(utc2310Local), ms(utc2310Local + 28_500L), null)),
            sourceId = "watch",
        )
        val ring = SleepNight.of(
            localDate = LocalDate.parse("2026-11-20"),
            segments = listOf(seg(ms(utc2310Local + 3_600L), ms(utc2310Local + 5_400L), SleepStage.DEEP)),
            sourceId = "ring",
        )

        val merged = mergeSleepNights(listOf(watch, ring), tzPlus8)

        // ⚠ **只有一夜**
        assertEquals(1, merged.size)
        val night = merged[0]
        // ⚠ 归属日 = **融合后首段开始时刻**那天（23:10 ⇒ 11-19）
        assertEquals(LocalDate.parse("2026-11-19"), night.localDate)
        // ⚠ 三片：表侧独占的两头 + 戒指侧占住的重叠区
        assertEquals(3, night.segments.size)
        assertEquals(SleepSegment(ms(utc2310Local), ms(utc2310Local + 3_600L), null), night.segments[0])
        assertEquals(
            SleepSegment(ms(utc2310Local + 3_600L), ms(utc2310Local + 5_400L), SleepStage.DEEP),
            night.segments[1],
        )
        assertEquals(SleepSegment(ms(utc2310Local + 5_400L), ms(utc2310Local + 28_500L), null), night.segments[2])
        // ⚠ 总时长 = **并集**（⚠ 不重复计）
        assertEquals(28_500L * 1000L, night.totalSleepMs)
        // ⚠ 多来源 ⇒ 融合源（不谎报来源）
        assertEquals(SLEEP_FUSED_SOURCE_ID, night.sourceId)
    }

    @Test
    fun `两个互不相连的夜各算一夜`() {
        val first = SleepNight.of(
            LocalDate.parse("2026-11-19"),
            listOf(seg(ms(utc2310Local), ms(utc2310Local + 1_800L), null)),
            "A",
        )
        val second = SleepNight.of(
            LocalDate.parse("2026-11-20"),
            listOf(seg(ms(utc2310Local + 24 * 3600L), ms(utc2310Local + 24 * 3600L + 1_800L), SleepStage.DEEP)),
            "B",
        )

        val merged = mergeSleepNights(listOf(second, first), tzPlus8)

        // ⚠ 中间**有空档** ⇒ **不同的夜** ⇒ ⇒ 两夜
        assertEquals(2, merged.size)
        assertEquals(LocalDate.parse("2026-11-19"), merged[0].localDate)
        assertEquals(LocalDate.parse("2026-11-20"), merged[1].localDate)
        assertEquals(1, merged[0].segments.size)
        assertEquals(1, merged[1].segments.size)
    }

    /**
     * ⚠⚠ **用户排的阶段优先级真的改变择优结果**（审查整改：**D-151**）。
     *
     * ⚠ 缺省顺序 = 深睡 > 浅睡 ⇒ **深睡胜**；
     * ⚠ 用户把「浅睡」排到「深睡」前面 ⇒ ⇒ **浅睡胜**
     * ⇒ ⇒ 这个旋钮**真的有用**（⚠ 不是假旋钮）。
     */
    @Test
    fun `用户排的阶段优先级改变重叠区的择优结果`() {
        val watch = night("WEARABLE|huawei|w1|sleep", seg(0L, 3600_000L, SleepStage.DEEP))
        val ring = night("WEARABLE|ring|r1|sleep", seg(0L, 3600_000L, SleepStage.LIGHT))

        val byDefault = mergeSleepNights(listOf(watch, ring), tzPlus8)
        val byUserOrder = mergeSleepNights(
            listOf(watch, ring),
            tzPlus8,
            stagePriority = listOf(
                SleepStage.LIGHT,
                SleepStage.DEEP,
                SleepStage.REM,
                SleepStage.AWAKE,
                SleepStage.ASLEEP,
            ),
        )

        assertEquals(
            "缺省顺序（深睡优先）⇒ 合并结果取深睡",
            SleepStage.DEEP,
            byDefault.single().segments.single().stage,
        )
        assertEquals(
            "用户把浅睡排到深睡前面 ⇒ 合并结果取浅睡",
            SleepStage.LIGHT,
            byUserOrder.single().segments.single().stage,
        )
    }
}
