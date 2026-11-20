package com.gohiking.core.data.sleep

import com.gohiking.core.database.entity.SleepNightEntity
import com.gohiking.core.database.entity.SleepSegmentEntity
import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.domain.SleepStage
import java.time.LocalDate

/**
 * **睡眠的映射**（领域 ↔ 落库）。
 *
 * ## ⚠ 为什么要**抽成纯函数**（可单测）
 *
 * 落库里最容易出错的**不是 SQL，是「口径」**：
 * - 阶段**可空** ⇒ null 必须**原样**往返（绝不能变成「浅睡」）；
 * - 归属日必须用 **epochDay**（不是字符串）；
 * - 非法段（`endMs <= startMs`）必须**剔掉**（与 `SleepNight.of` 的既有行为一致）。
 *
 * ⇒ ⇒ 全部抽成**纯函数**（不碰 Android / Room）⇒ JVM 单测直接跑。
 *
 * ## ⚠⚠ 红线：`stage` 的 null **绝不许**被填成默认值
 *
 * 表侧（华为表）**拿不到阶段** ⇒ 落库写 NULL ⇒ 读回也必须是 NULL
 * ⇒ 界面据此走「降级形态」（⚠ 编一个「浅睡」出来就是在骗用户）。
 *
 * ## ⚠⚠ 红线：**入睡 / 醒来绝不许写 0 冒充**
 *
 * `sleep_night.fallAsleepAtMs` / `wakeUpAtMs` 现在是**非空**列（v10 未发布 ⇒ 趁现在改形状）
 * ⇒ ⇒ 映射时用 `require` 守卫：**为空就抛**（⚠ 静默写 0 = 编数据 = 那一晚的时间全错）。
 */

/**
 * 阶段 → 库里的字符串（**枚举名**）。
 *
 * ⚠ 用 `name`（不是 `ordinal`）⇒ 枚举**顺序变了**也不会读错历史数据
 *   （ordinal 会把 DEEP 读成 LIGHT 之类的 ⇒ **静默造假**）。
 */
fun SleepStage.toStorageValue(): String = name

/**
 * 库里的字符串 → 阶段。
 *
 * ## ⚠ 未知字符串 ⇒ **null**（视为「没有阶段信息」）
 *
 * ⚠ **不能崩**（旧版本写进来的 / 别处塞进来的 / 将来新增的枚举值）
 * ⇒ ⇒ 未知值一律当作「**这一段没有阶段**」⇒ 界面走降级形态 ⇒ **诚实**。
 *
 * ⚠ ⚠ **绝不许**把未知值猜成「浅睡」或任何别的阶段（那是在编数据）。
 */
fun sleepStageOf(value: String?): SleepStage? {
    if (value == null) return null
    // ⚠ 用 `entries`（不是写死的列表）⇒ 领域层新增枚举值时**自动**跟上
    return SleepStage.entries.firstOrNull { it.name == value }
}

/**
 * 规范化一夜：**剔掉非法段**（`endMs <= startMs`）+ **按开始时刻排序**。
 *
 * ⚠ 直接复用领域层的 [SleepNight.of]（**唯一口径**，D-37「一份口径」）
 *   ⇒ 落库 / 读回 / 界面看到的分段顺序**恒一致**。
 */
fun SleepNight.canonicalized(): SleepNight = SleepNight.of(
    localDate = localDate,
    segments = segments,
    sourceId = sourceId,
    sourceName = sourceName,
)

/**
 * 领域夜 → 落库的夜行（**先规范化** ⇒ 落库与读回同一口径）。
 *
 * ⚠⚠ **入睡 / 醒来为 null ⇒ 抛异常**（`require` 守卫）：
 *   `sleep_night` 的这两列是**非空**列 ⇒ 「没有分段」这件事**不该**落到夜行上
 *   ⇒ ⇒ 绝不许静默写 `0` 冒充（0 = 1970-01-01 ⇒ 那一晚的时间全错 ⇒ **编数据**）。
 *   ⇒ 真正的「不落库」判断在仓储层（`SleepRepositoryImpl.persist` ⇒ **没有合法段就不落**）。
 *
 * @param tzOffsetMinutes 落这一夜时的时区偏移（分钟）。
 * @param updatedAtMs 本次落库时刻（epoch 毫秒）。
 */
fun SleepNight.toNightEntity(tzOffsetMinutes: Int, updatedAtMs: Long): SleepNightEntity =
    canonicalized().toNightEntityOfCanonical(tzOffsetMinutes, updatedAtMs)

/**
 * **已经规范化过**的夜 → 落库的夜行（⚠ **不再**规范化）。
 *
 * ## ⚠ 为什么单独开一个入口
 *
 * 仓储的落库路径要**只规范化一次**（规范化 = 过滤 + 排序 ⇒ 重复做是**白白的浪费**，
 * 且两处口径一旦漂移 ⇒ 落库与读回就不一致了）⇒ ⇒ 由调用方先 [canonicalized]，
 * 这里只做**纯映射**。
 */
internal fun SleepNight.toNightEntityOfCanonical(
    tzOffsetMinutes: Int,
    updatedAtMs: Long,
): SleepNightEntity {
    // ⚠⚠ 非空守卫：为空 ⇒ 抛（⚠ 绝不静默写 0 冒充 ⇒ 那是在编数据）
    val fall = requireNotNull(fallAsleepAtMs) {
        "睡眠夜缺少入睡时刻 ⇒ 不能落库（⚠ 绝不许写 0 冒充）"
    }
    val wake = requireNotNull(wakeUpAtMs) {
        "睡眠夜缺少醒来时刻 ⇒ 不能落库（⚠ 绝不许写 0 冒充）"
    }
    return SleepNightEntity(
        id = 0,
        localDateEpochDay = localDate.toEpochDay(),
        fallAsleepAtMs = fall,
        wakeUpAtMs = wake,
        totalSleepMs = totalSleepMs,
        tzOffsetMinutes = tzOffsetMinutes,
        sourceId = sourceId,
        sourceName = sourceName,
        updatedAtMs = updatedAtMs,
    )
}

/**
 * 领域夜 → 落库的分段行（**先规范化** ⇒ 剔掉非法段 + 按开始时刻排序）。
 *
 * ⚠ `stage` 的 null **原样保留**（`null` ⇒ 落库 NULL ⇒ 读回仍是 null）。
 * ⚠ `nightId` 由调用方（DAO 的替换事务）填 ⇒ 这里先写 0。
 */
fun SleepNight.toSegmentEntities(nightId: Long = 0L): List<SleepSegmentEntity> =
    canonicalized().toSegmentEntitiesOfCanonical(nightId)

/**
 * **已经规范化过**的夜 → 落库的分段行（⚠ **不再**规范化）。
 *
 * ⚠ 与 [toNightEntityOfCanonical] 配对（同一份规范化结果 ⇒ 夜行与段行**恒自洽**）。
 */
internal fun SleepNight.toSegmentEntitiesOfCanonical(nightId: Long = 0L): List<SleepSegmentEntity> =
    segments.map { segment ->
        SleepSegmentEntity(
            nightId = nightId,
            startMs = segment.startMs,
            endMs = segment.endMs,
            durationMs = segment.durationMs,
            stage = segment.stage?.toStorageValue(),
        )
    }

/** 落库的分段行 → 领域分段（⚠ 未知 stage 字符串 ⇒ null，不崩）。 */
fun SleepSegmentEntity.toDomainSegment(): SleepSegment = SleepSegment(
    startMs = startMs,
    endMs = endMs,
    stage = sleepStageOf(stage),
)

/**
 * 落库的夜行 + 分段 → 领域夜。
 *
 * ⚠ **用 [SleepNight.of] 造** ⇒ 它会**剔掉非法段**并**按开始时刻排序**
 *   ⇒ ⇒ 库里万一有脏行（`endMs <= startMs`），读出来也是干净的
 *   ⇒ ⇒ 落库与读回**同一口径**。
 *
 * ⚠ 入睡 / 醒来 / 总时长按**分段重算**（而不是直接读冗余列）
 *   ⇒ ⇒ 两处口径恒一致（不会「列里的总时长」与「段加起来」打架）。
 */
fun SleepNightEntity.toSleepNight(segments: List<SleepSegmentEntity>): SleepNight = SleepNight.of(
    localDate = LocalDate.ofEpochDay(localDateEpochDay),
    segments = segments.map { it.toDomainSegment() },
    sourceId = sourceId,
    sourceName = sourceName,
)
