package com.gohiking.core.wearable.domain

/**
 * **默认的睡眠阶段优先级**（**深睡 > 浅睡 > 快速眼动 > 清醒**）。
 *
 * ## ⭐ 为什么「深睡优先」是**领域知识**（不是随手排的）
 *
 * 【所有者裁定 2026-11-20】多源拿到的阶段**冲突**时：「**按优先级：深睡 > 浅睡 > 快速眼动 > 清醒，
 * 来计算，深睡侧优先选取**」⇒ ⇒ 这条顺序是**产品口径** ⇒ ⇒ 写在**领域层**（唯一出处）
 * ⇒ ⇒ 融合算法、界面图例、落库统计**都看这一份**（D-37「一个口径」）。
 *
 * ⚠ **列表下标越小 = 优先级越高**（0 = 深睡 ⇒ 最先被选中）。
 */
val DEFAULT_SLEEP_STAGE_PRIORITY: List<SleepStage> = listOf(
    SleepStage.DEEP,
    SleepStage.LIGHT,
    SleepStage.REM,
    SleepStage.AWAKE,
    // ⚠⚠ 「睡眠中（深浅未分）」排**最后**（= 最弱）—— 审查修复：**D-148**
    // ⚠ 理由：它**比任何具体阶段都弱**（「在睡，但深浅未知」）
    //   ⇒ ⇒ 融合时**永远让位**给更具体的说法（⚠ 深睡 / 浅睡 / REM / 清醒 都说得更细）
    //   ⇒ ⇒ **不会**用一句「在睡」盖掉一句「深睡」。
    SleepStage.ASLEEP,
)

/**
 * **用户可编辑的睡眠阶段集合**（⚠ **不含** [SleepStage.ASLEEP]）。
 *
 * ⚠⚠ **为什么 `ASLEEP` 不在其中**（审查整改：D-148 / D-151）：
 *   「睡眠中（深浅未分）」是**兜底档**（未标定时才有）⇒ ⇒ 它的优先级语义是
 *   「**比任何具体阶段都弱**」⇒ ⇒ **不该由用户排**（用户排它 = 让「在睡」压过「深睡」）
 *   ⇒ ⇒ **恒排最后**（见 [DEFAULT_SLEEP_STAGE_PRIORITY]）。
 */
val EDITABLE_SLEEP_STAGES: List<SleepStage> = listOf(
    SleepStage.DEEP,
    SleepStage.LIGHT,
    SleepStage.REM,
    SleepStage.AWAKE,
)

/**
 * **睡眠阶段优先级的落库 wire 串**（⚠ `A>B>C` 形式 ⇒ 用 `>` 分隔，**不用逗号**
 * —— 逗号在别处已用于来源优先级列表）。
 */
const val SLEEP_STAGE_PRIORITY_SEPARATOR: String = ">"

/** 睡眠阶段优先级的**缺省 wire 串**（= [DEFAULT_SLEEP_STAGE_PRIORITY] 的可编辑部分）。 */
val DEFAULT_SLEEP_STAGE_PRIORITY_WIRE: String =
    EDITABLE_SLEEP_STAGES.joinToString(SLEEP_STAGE_PRIORITY_SEPARATOR) { it.name }

/**
 * **解析落库的 wire 串 ⇒ 阶段优先级**（⚠ **纯函数** ⇒ 可 JVM 单测）。
 *
 * ## ⭐ 校验口径（⚠ **认不出就退回缺省**，绝不猜）
 *
 * ⚠ wire 必须是 [EDITABLE_SLEEP_STAGES] 的**一个排列**（四档一个不多一个不少）
 *   ⇒ 认不出（空 / 少档 / 多档 / 重复 / 有陌生档名）⇒ **一律退回** [DEFAULT_SLEEP_STAGE_PRIORITY]
 *   ⇒ ⇒ **不编造**一条用户没排过的顺序（PRD 红线：不编数据）。
 *
 * ⚠ 解析出来**总是**把 [SleepStage.ASLEEP] 挂在**最后**（它是兜底档 ⇒ 恒最弱）。
 *
 * @param wire 落库的 wire 串（⚠ null / 空白 ⇒ 缺省）。
 * @return 完整的优先级顺序（**含** [SleepStage.ASLEEP] 在最后）。
 */
fun sleepStagePriorityOf(wire: String?): List<SleepStage> {
    val names = wire.orEmpty()
        .split(SLEEP_STAGE_PRIORITY_SEPARATOR)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (names.size != EDITABLE_SLEEP_STAGES.size) return DEFAULT_SLEEP_STAGE_PRIORITY
    val parsed = names.map { name -> EDITABLE_SLEEP_STAGES.firstOrNull { it.name == name } }
    // ⚠ 有陌生档名 / 有重复 ⇒ 退回缺省（不猜）
    if (parsed.any { it == null } || parsed.distinct().size != parsed.size) {
        return DEFAULT_SLEEP_STAGE_PRIORITY
    }
    return parsed.filterNotNull() + SleepStage.ASLEEP
}

/**
 * **阶段优先级 ⇒ 落库 wire 串**（⚠ **纯函数**；⚠ 只写**可编辑**的四档 ⇒
 * [SleepStage.ASLEEP] 恒在最后 ⇒ ⇒ wire 天然不含它）。
 *
 * @param order 完整顺序（⚠ [SleepStage.ASLEEP] 会被剔除）。
 * @return wire 串（`A>B>C`）。
 */
fun sleepStagePriorityWireOf(order: List<SleepStage>): String =
    order.filter { it in EDITABLE_SLEEP_STAGES }.joinToString(SLEEP_STAGE_PRIORITY_SEPARATOR) { it.name }

/**
 * **阶段优先级**的查询与比较（**纯函数** ⇒ 无任何进程级可变状态）。
 *
 * ## ⭐ 三个入口（**全是纯函数**）
 *
 * | 入口 | 用途 |
 * |---|---|
 * | [compare] | **比较**两个阶段的优先级（负数 = `a` 更高） |
 * | [rankOf] | 某个阶段的**优先级名次**（下标越小优先级越高） |
 * | [isHigher] | `a` 的优先级**是否严格高于** `b` |
 *
 * ## ⭐⭐ 为什么**没有**「进程级覆盖」这个口子
 *
 * ⚠⚠ 曾经的 `overrideWith` / `clearOverride`（进程级可变全局状态）**已删除** ——
 * 一个「跑起来之后、别的模块随时能改掉」的优先级表 ⇒ ⇒
 * - ⇒ **同样的输入可能得到不同的输出**（谁先改谁说了算 ⇒ 复现不了、也查不出）；
 * - ⇒ ⇒ 而且**覆盖了也不会**自动影响纯函数（`mergeSleepNights` 的默认参数恒为
 *   [DEFAULT_SLEEP_STAGE_PRIORITY]）⇒ ⇒ 覆盖只是「看起来生效、实际不生效」的假旋钮
 *   ⇒ ⇒ 留着它**只会**让人误以为优先级是可调的。
 *
 * ⇒ ⇒ 现在**唯一**的口径是 [DEFAULT_SLEEP_STAGE_PRIORITY] 这个**不可变常量**；
 * ⇒ ⇒ 需要别的顺序 ⇒ **显式传** `order` 参数（调用点自己看得见、自己负责）。
 *
 * ## ⚠「无阶段」的优先级 = **最低**（红线：不编数据）
 *
 * ⚠⚠ 华为表侧**没有阶段** ⇒ 如果把「无阶段」当成「浅睡」⇒
 * ⇒ 表侧会和戒指侧的**浅睡**抢同一档 ⇒ **等于替表侧编了一个阶段** ⇒ ⇒ **绝不许**。
 * ⇒ ⇒ 「无阶段」排在**所有真实阶段之后** ⇒ ⇒ 重叠时**让位**，但**不重叠的部分原样保留**。
 */
object SleepStagePriority {

    /**
     * 某个阶段的**优先级名次**（**下标越小优先级越高**）。
     *
     * @param stage 阶段；**null = 没有阶段**。
     * @param order 优先级表（默认 [DEFAULT_SLEEP_STAGE_PRIORITY] —— **不可变常量**）。
     * @return 名次；⚠ **「没有阶段」与「不在表里的阶段」都返回 [Int.MAX_VALUE]**（最低档）。
     */
    fun rankOf(stage: SleepStage?, order: List<SleepStage> = DEFAULT_SLEEP_STAGE_PRIORITY): Int {
        if (stage == null) return Int.MAX_VALUE
        val index = order.indexOf(stage)
        return if (index >= 0) index else Int.MAX_VALUE
    }

    /**
     * **比较两个阶段的优先级**（**负数 = `a` 优先级更高**）。
     *
     * ⚠⚠ **「没有阶段」永远最低**：与任何真实阶段比都是「更低」，
     * 与另一个「没有阶段」比是「相等」。
     *
     * ⚠ **不在优先级表里的阶段** = 与「没有阶段」同档（最低）⇒
     * ⇒ 正常情况下（表覆盖四个阶段）**不会**走到这一档。
     *
     * @param a 阶段 a（可空）。
     * @param b 阶段 b（可空）。
     * @param order 优先级表（默认 [DEFAULT_SLEEP_STAGE_PRIORITY] —— **不可变常量**）。
     * @return 负数 / 0 / 正数（= `a` 相对 `b` 的优先级）。
     */
    fun compare(
        a: SleepStage?,
        b: SleepStage?,
        order: List<SleepStage> = DEFAULT_SLEEP_STAGE_PRIORITY,
    ): Int {
        if (a == null && b == null) return 0
        if (a == null) return 1
        if (b == null) return -1
        val rankA = rankOf(a, order)
        val rankB = rankOf(b, order)
        if (rankA != rankB) return rankA.compareTo(rankB)
        // ⚠ 同档但不是同一个阶段（只可能是「都不在表里」）⇒ 用**枚举声明序**兜底
        //   ⇒ ⚠ 只为**确定性**（同样输入 ⇒ 同样输出 ⇒ 与入参顺序无关）。
        return a.ordinal.compareTo(b.ordinal)
    }

    /**
     * `a` 的优先级**是否高于** `b`（**严格高于** ⇒ 相等不算）。
     *
     * @param a 阶段 a（可空）。
     * @param b 阶段 b（可空）。
     * @param order 优先级表（默认 [DEFAULT_SLEEP_STAGE_PRIORITY] —— **不可变常量**）。
     */
    fun isHigher(
        a: SleepStage?,
        b: SleepStage?,
        order: List<SleepStage> = DEFAULT_SLEEP_STAGE_PRIORITY,
    ): Boolean = compare(a, b, order) < 0
}
