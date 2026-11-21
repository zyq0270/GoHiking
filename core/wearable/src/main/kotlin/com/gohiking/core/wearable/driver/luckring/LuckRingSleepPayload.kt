package com.gohiking.core.wearable.driver.luckring

/**
 * **睡眠阶段码**（权威表 = 原厂 `ce/com/cenewbluesdk/CEBC.java:285-292` 的 `CEBC.SLEEPSTATUS`）。
 *
 * 依据 `sleep-evidence.md` §4.1、§4.2：
 * `0` = 未定义、`1` = 入睡标记、`2` = 深睡、`3` = 浅睡、`4` = 清醒/醒来、`5` = REM/快速眼动。
 *
 * ⚠ 原厂 `K6_Sleep` 的常量表**缺码 5** ⇒ 本实现以 `CEBC.SLEEPSTATUS` 为准（`sleep-evidence.md` §4.4）。
 */
enum class LuckRingSleepCode(val code: Int) {

    /** `0` 未定义 / 无。解析与渲染中均未使用（`sleep-evidence.md` §4.2、§⑩-6）。 */
    NONE(0),

    /** `1` **入睡标记**（会话起点）—— ⚠ 是**事件**不是阶段。 */
    START(1),

    /** `2` **深睡**。 */
    DEEP(2),

    /** `3` **浅睡**。 */
    LIGHT(3),

    /** `4` **清醒 / 醒来**（会话终点）—— ⚠ 是**事件**不是阶段（它只终止会话）。 */
    WAKEUP(4),

    /** `5` **REM / 快速眼动**（原厂内部叫 `SLEEPDATA_SLEEP_MOVEMENT`）。 */
    REM(5),
    ;

    /** wire 值。 */
    fun wire(): Int = code

    companion object {
        /** wire 字节 → 阶段码；未知返回 `null`（不猜、不抛异常）。 */
        fun fromCode(raw: Int): LuckRingSleepCode? = entries.firstOrNull { it.code == raw }
    }
}

/**
 * **睡眠「段」的步长口径**（⚠ 证据里存在两种可能 ⇒ 真机判读时必须看这个标记）。
 *
 * - [VARIABLE]：每段长度 = `1 + 5 × count`（按本段实际条目数走）；
 * - [FIXED_76]：每段长度恒为 `76` 字节（= `1 + 15 × 5`，后面的槽位是填充）。
 *
 * ⚠⚠ **为什么有两种**：`sleep-evidence.md` §2.4 的原厂代码里 `i5 += 5` **无条件执行 15 次**
 * ⇒ 推出「段长固定 76B」；但同一段代码里 `count`（本段有效条目数）是**可变**的
 * ⇒ 推出「段长 = 1 + 5×count」。⇒ **两种都自洽** ⇒ ⇒ 解析器两种都试，并**把用了哪种标出来**。
 */
enum class LuckRingSleepStride {
    /** 可变步长：段长 = `1 + 5 × count`。 */
    VARIABLE,

    /** 固定步长：段长恒为 76 字节。 */
    FIXED_76,
}

/**
 * **一条睡眠事件**（设备下发的最小单元）。
 *
 * 语义：**「在时刻 [timestampSeconds]，阶段变为 [code]」**（`sleep-evidence.md` §5.3）。
 *
 * @property code 阶段 / 事件码。
 * @property timestampSeconds 事件发生时刻（**epoch 秒**，设备时钟）。
 */
data class LuckRingSleepEvent(
    val code: LuckRingSleepCode,
    val timestampSeconds: Long,
)

/**
 * **一个带阶段的睡眠区间**（本层唯一的产出形态）。
 *
 * ⚠ 区间语义 = `(startSeconds, endSeconds]`，**归属前一个事件的码**（`sleep-evidence.md` §5.3）。
 *
 * @property stageCode 阶段码（⚠ **已折算**：码 1 入睡 ⇒ 折算为码 3 浅睡；码 4 不产段）。
 * @property startSeconds 区间起点（epoch 秒，前一个事件时刻）。
 * @property endSeconds 区间终点（epoch 秒，当前事件时刻）。
 */
data class LuckRingSleepStageSegment(
    val stageCode: LuckRingSleepCode,
    val startSeconds: Long,
    val endSeconds: Long,
)

/**
 * **一次睡眠会话**（码 1 开、码 4 收）。
 *
 * ⚠ 本层**不做**「分钟数累加 / 深睡时长 / 浅睡时长 / REM 时长」—— 那是上层的事
 * （`sleep-evidence.md` §5.4：汇总全部由 App 算）。
 *
 * @property startSeconds 入睡时刻（码 1 的 epoch 秒）。
 * @property endSeconds 醒来时刻（码 4 的 epoch 秒；⚠ 未闭合时取最后一个事件时刻）。
 * @property events 本会话的全部事件（含码 1 与码 4）。
 * @property segments 本会话的阶段区间序列（**已折算**）。
 * @property closed 是否以码 4 正常结束（`false` = 数据被截断，没等到码 4）。
 */
data class LuckRingSleepSession(
    val startSeconds: Long,
    val endSeconds: Long,
    val events: List<LuckRingSleepEvent>,
    val segments: List<LuckRingSleepStageSegment> = emptyList(),
    val closed: Boolean = true,
)

/**
 * **睡眠载荷的解析结果**。
 *
 * @property events 全部事件（按时间升序）。
 * @property sessions 切分出的会话。
 * @property stride ⚠ **用了哪种段步长**（供真机判读；见 [LuckRingSleepStride]）。
 */
data class LuckRingSleepPayload(
    val events: List<LuckRingSleepEvent>,
    val sessions: List<LuckRingSleepSession>,
    val stride: LuckRingSleepStride,
)

/**
 * **睡眠载荷解析器**（纯 Kotlin、零 Android 依赖 ⇒ 可 JVM 单测）。
 *
 * ## 载荷布局（依据 `sleep-evidence.md` §2.4、§9 Step 5；`payload-evidence.md` §3.16）
 *
 * ```
 * payload[0..1] = 未使用（语义层从不读 —— sleep-evidence.md §⑩-4）
 * payload[2]    = 段数 N（u8）
 * 之后 N 段，每段：
 *    seg[0]              = 本段有效条目数 count（u8，1..15）
 *    seg[1 + 5k]         = 阶段码 c_k（u8）
 *    seg[2+5k .. 5+5k]   = 时间戳 t_k（u32 LE，epoch 秒）
 * ```
 *
 * ## ⚠ 区间归属规则（本仓**最容易写错**的地方）
 *
 * 依据 `sleep-evidence.md` §5.3（原厂 fallback 反编译的真实寄存器）：
 * - 事件按时间升序，区间 **`(t_{i-1}, t_i]` 归给 `c_{i-1}`（前一个事件的码）**；
 * - **码 1 在归属时折算为码 3（浅睡）**；
 * - **码 4 不产生任何阶段段**（它只终止会话）；
 * - 最后一段（`t_{n-1} → t_n`，n 为码 4 事件）**仍归 `c_{n-1}`**。
 */
object LuckRingSleepParser {

    /** 载荷头部保留字节数（`payload[0..1]` 语义层从不读）。 */
    const val HEADER_RESERVED_BYTES: Int = 2

    /** 段数字段的偏移（`payload[2]`）。 */
    const val SEGMENT_COUNT_OFFSET: Int = 2

    /** 载荷头部总长（保留 2 字节 + 段数 1 字节）。 */
    const val HEADER_BYTES: Int = 3

    /** 每个条目的字节数（1 字节阶段码 + 4 字节时间戳）。 */
    const val ENTRY_BYTES: Int = 5

    /** 单段最多 15 个条目（原厂循环固定跑 15 次）。 */
    const val MAX_ENTRIES_PER_SEGMENT: Int = 15

    /** 固定步长下的段长（= `1 + 15 × 5`）。 */
    const val FIXED_SEGMENT_BYTES: Int = 1 + MAX_ENTRIES_PER_SEGMENT * ENTRY_BYTES

    /**
     * **解析一个睡眠载荷**。
     *
     * ⚠ 两种段步长都试：先**可变步长**（`1 + 5 × count`），
     * 若「解析完 N 段后消耗的字节数 ≠ 载荷长度」⇒ **回退**按**固定 76 字节步长**重解析。
     *
     * @return 解析结果；**两种步长都解析不出来 ⇒ `null`**（⚠ 不抛异常、不猜、不用默认值）。
     */
    fun parse(payload: ByteArray): LuckRingSleepPayload? {
        if (payload.size < HEADER_BYTES) return null
        val segmentCount = LuckRingBytes.u8(payload, SEGMENT_COUNT_OFFSET)

        val variable = parseSegments(payload, segmentCount, LuckRingSleepStride.VARIABLE)
        if (variable != null) {
            return LuckRingSleepPayload(
                events = variable,
                sessions = splitSessions(variable),
                stride = LuckRingSleepStride.VARIABLE,
            )
        }

        val fixed = parseSegments(payload, segmentCount, LuckRingSleepStride.FIXED_76)
        if (fixed != null) {
            return LuckRingSleepPayload(
                events = fixed,
                sessions = splitSessions(fixed),
                stride = LuckRingSleepStride.FIXED_76,
            )
        }

        return null
    }

    /**
     * 按指定步长解析全部段。
     *
     * @return 事件列表；**任何一处对不上 ⇒ `null`**（长度不足 / count 越界 / 字节没对齐）。
     */
    private fun parseSegments(
        payload: ByteArray,
        segmentCount: Int,
        stride: LuckRingSleepStride,
    ): List<LuckRingSleepEvent>? {
        val events = mutableListOf<LuckRingSleepEvent>()
        var offset = HEADER_BYTES
        repeat(segmentCount) {
            if (offset >= payload.size) return null
            val count = LuckRingBytes.u8(payload, offset)
            if (count < 1 || count > MAX_ENTRIES_PER_SEGMENT) return null
            for (k in 0 until count) {
                val entryOffset = offset + 1 + ENTRY_BYTES * k
                if (entryOffset + ENTRY_BYTES > payload.size) return null
                val rawCode = LuckRingBytes.u8(payload, entryOffset)
                // ⚠ 未知阶段码 ⇒ **整个载荷解析失败**（不猜、不用默认值）。
                val code = LuckRingSleepCode.fromCode(rawCode) ?: return null
                val timestamp = LuckRingBytes.u32Le(payload, entryOffset + 1)
                events.add(LuckRingSleepEvent(code = code, timestampSeconds = timestamp))
            }
            val segmentBytes = when (stride) {
                LuckRingSleepStride.VARIABLE -> 1 + ENTRY_BYTES * count
                LuckRingSleepStride.FIXED_76 -> FIXED_SEGMENT_BYTES
            }
            val segmentEnd = offset + segmentBytes
            if (segmentEnd > payload.size) return null
            offset = segmentEnd
        }
        // ⚠⚠ **字节必须刚好用完** ⇒ 否则换另一种步长再试（这正是「两种步长」的分水岭）。
        if (offset != payload.size) return null
        return events
    }

    /**
     * **切分睡眠会话**：**码 1 开新会话、码 4 结束会话**（`sleep-evidence.md` §5.4 / §9 Step 5）。
     *
     * ⚠ 没等到码 4（数据被截断）⇒ 仍然产出该会话，但 [LuckRingSleepSession.closed] = `false`，
     * ⚠ 且 `endSeconds` 取**最后一个事件**的时刻（⚠ 不是「真的醒来时刻」⇒ 调用方须知）。
     */
    fun splitSessions(events: List<LuckRingSleepEvent>): List<LuckRingSleepSession> {
        val ordered = events.sortedBy { it.timestampSeconds }
        val sessions = mutableListOf<LuckRingSleepSession>()
        var open: MutableList<LuckRingSleepEvent>? = null
        var startSeconds = 0L
        for (event in ordered) {
            if (event.code == LuckRingSleepCode.START) {
                // ⚠ 上一个会话没等到码 4 ⇒ 先按「未闭合」结算（不静默丢数据）。
                open?.let { previous ->
                    sessions.add(
                        buildSession(
                            startSeconds = startSeconds,
                            endSeconds = previous.last().timestampSeconds,
                            events = previous,
                            closed = false,
                        ),
                    )
                }
                open = mutableListOf(event)
                startSeconds = event.timestampSeconds
                continue
            }
            val current = open ?: continue // ⚠ 没有码 1 ⇒ 不属于任何会话
            current.add(event)
            if (event.code == LuckRingSleepCode.WAKEUP) {
                sessions.add(
                    buildSession(
                        startSeconds = startSeconds,
                        endSeconds = event.timestampSeconds,
                        events = current,
                        closed = true,
                    ),
                )
                open = null
            }
        }
        open?.let { current ->
            sessions.add(
                buildSession(
                    startSeconds = startSeconds,
                    endSeconds = current.last().timestampSeconds,
                    events = current,
                    closed = false,
                ),
            )
        }
        return sessions
    }

    /**
     * **生成阶段区间序列**（**归属前一个事件的码**）。
     *
     * 依据 `sleep-evidence.md` §5.3：
     * - 区间 `(t_{i-1}, t_i]` 归 `c_{i-1}`；
     * - 码 1 折算为码 3；
     * - 码 4 不产段。
     */
    fun buildSegments(events: List<LuckRingSleepEvent>): List<LuckRingSleepStageSegment> {
        if (events.size < 2) return emptyList()
        val ordered = events.sortedBy { it.timestampSeconds }
        val segments = mutableListOf<LuckRingSleepStageSegment>()
        for (index in 1 until ordered.size) {
            val previous = ordered[index - 1]
            val current = ordered[index]
            if (previous.code == LuckRingSleepCode.WAKEUP) continue // ⚠ 码 4 只终止会话，不产段
            val stage = if (previous.code == LuckRingSleepCode.START) {
                LuckRingSleepCode.LIGHT // ⚠ 入睡 ⇒ 首段折算为浅睡
            } else {
                previous.code
            }
            segments.add(
                LuckRingSleepStageSegment(
                    stageCode = stage,
                    startSeconds = previous.timestampSeconds,
                    endSeconds = current.timestampSeconds,
                ),
            )
        }
        return segments
    }

    /** 组一个会话（含阶段区间）。 */
    private fun buildSession(
        startSeconds: Long,
        endSeconds: Long,
        events: List<LuckRingSleepEvent>,
        closed: Boolean,
    ): LuckRingSleepSession = LuckRingSleepSession(
        startSeconds = startSeconds,
        endSeconds = endSeconds,
        events = events.toList(),
        segments = buildSegments(events),
        closed = closed,
    )
}
