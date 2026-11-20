package com.gohiking.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * **一段睡眠**（落库形态；PRD `F-WEAR-44` ㉔）。
 *
 * ## ⭐ [stage] **可空**（红线：不编数据）
 *
 * - **智能戒指**：有阶段（深睡 / 浅睡 / REM / 清醒）；
 * - **华为表**：**只有区间、没有阶段**（阶段判定在官方**闭源 `libCPC.so`** 里 ⇒ 拿不到）
 *   ⇒ ⇒ 落库时 `stage = NULL`。
 *
 * ⚠⚠ **绝不许**把「没有阶段」伪装成「有阶段」⇒ **绝不许**给 `stage` 设默认值 / 哨兵值
 *   （例如默认填「浅睡」⇒ 那是在编数据）。
 * ⇒ ⇒ `stage` **可空**且**无默认值** ⇒ 「NULL」就是「这一段没有阶段信息」。
 *
 * ## ⭐ 为什么有 [durationMs] 这一列（冗余）
 *
 * - 段是「区间」⇒ 时长 = `endMs - startMs` ⇒ 理论上可算；
 * - 但它**已经是**分段的固有属性 ⇒ 冗余存一份 ⇒ 查「这一夜睡多久」不必逐段求和
 *   （⚠ 冗余列的写入口径**只有一处**：`SleepMappers` 里的映射函数）。
 */
@Entity(
    tableName = "sleep_segment",
    foreignKeys = [
        ForeignKey(
            entity = SleepNightEntity::class,
            parentColumns = ["id"],
            childColumns = ["nightId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["nightId"]),
    ],
)
data class SleepSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** 所属夜（FK → `sleep_night.id`；**随夜级联删除**）。 */
    val nightId: Long,
    /** 区间开始（epoch 毫秒；**绝对时刻**，不是「相对当天的偏移」）。 */
    val startMs: Long,
    /** 区间结束（epoch 毫秒）。 */
    val endMs: Long,
    /** 区间时长（毫秒）= `endMs - startMs`。 */
    val durationMs: Long,
    /**
     * 该区间的**阶段**（`DEEP` / `LIGHT` / `REM` / `AWAKE`）。
     *
     * ⚠ **可空**：NULL = **没有阶段信息**（表侧拿不到）⇒ 界面必须走「降级形态」。
     * ⚠ **不许**用哨兵值冒充「浅睡」（红线：不编数据）。
     */
    val stage: String?,
)
