package com.gohiking.core.data.impl.sleep

import com.gohiking.core.data.repository.SleepNightRecord
import com.gohiking.core.data.repository.SleepRepository
import com.gohiking.core.data.sleep.canonicalized
import com.gohiking.core.data.sleep.toNightEntityOfCanonical
import com.gohiking.core.data.sleep.toSegmentEntitiesOfCanonical
import com.gohiking.core.data.sleep.toSleepNight
import com.gohiking.core.database.dao.SleepNightDao
import com.gohiking.core.database.entity.SleepNightEntity
import com.gohiking.core.database.entity.SleepSegmentEntity
import com.gohiking.core.wearable.domain.SleepNight
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * **睡眠仓储的实现**（落库通道；PRD `F-WEAR-44` ㉔）。
 *
 * ## 分层
 *
 * - **接口**在 `com.gohiking.core.data.repository`（[SleepRepository]；审查修复：STD-6-08
 *   —— DEV §2.1「接口放 `:core:data` 的 `repository/` 包」）；
 * - **实现**在这里（`impl/<域>` 的既有约定，见 `impl/health/HealthRepositoryImpl`）；
 * - **映射**是纯函数（`com.gohiking.core.data.sleep.SleepMappers`）⇒ 可 JVM 单测。
 *
 * ## ⚠ 为什么注入的是 **DAO** 而不是 `GhDatabase`
 *
 * 仓储只碰睡眠 ⇒ 注入 [SleepNightDao]（`DatabaseModule` 提供）⇒ 依赖面最小、单测可换假 DAO。
 */
@Singleton
class SleepRepositoryImpl @Inject constructor(
    private val dao: SleepNightDao,
) : SleepRepository {

    /**
     * **落一夜**（**替换**语义）。
     *
     * ⚠ 「删旧段 + 更新夜行 + 写新段」三步**在 DAO 的一个 `@Transaction` 方法里**
     *   （`SleepNightDao.replaceNight`）⇒ 中途失败不会留下半截状态。
     *
     * ## ⚠⚠ **没有合法段 ⇒ 不落库**
     *
     * 「一夜」必须有段 ⇒ ⇒ 没有合法段就没有「一夜」⇒ ⇒ 落下来的只会是**死行**
     * （区间读法永远读不到它 ⇒ 落它只是往库里塞垃圾）⇒ ⇒ 直接返回。
     *
     * ## ⚠⚠ **绝不写 0 冒充**
     *
     * 入睡 / 醒来为空 ⇒ **直接跳过**（⚠ 那是「不该发生」的情况 ⇒ 记日志留痕，
     * 但**不许**用 0 填进去 ⇒ 0 = 1970-01-01 ⇒ 那一晚的时间全错 ⇒ **编数据**）。
     */
    override suspend fun persist(night: SleepNight, tzOffsetMinutes: Int) {
        withContext(Dispatchers.IO) {
            // ⚠⚠ **只规范化一次**（规范化 = 过滤非法段 + 排序 ⇒ 重复做是白白的浪费，
            //   且两处口径一旦漂移 ⇒ 落库与读回就不一致了）
            val canonical = night.canonicalized()
            if (canonical.segments.isEmpty()) {
                // ⚠ 没有合法段 ⇒ 没有「一夜」⇒ 不落库
                return@withContext
            }
            if (canonical.fallAsleepAtMs == null || canonical.wakeUpAtMs == null) {
                Timber.w(
                    "睡眠夜缺少入睡/醒来时刻 ⇒ 跳过落库（source=%s）",
                    canonical.sourceId,
                )
                return@withContext
            }
            val entity = canonical.toNightEntityOfCanonical(
                tzOffsetMinutes = tzOffsetMinutes,
                updatedAtMs = System.currentTimeMillis(),
            )
            dao.replaceNight(entity, canonical.toSegmentEntitiesOfCanonical())
        }
    }

    /**
     * ⚠ **起始日**口径（历史列表 / 日历用）。
     *
     * ⚠ 跨午夜的夜在「起始日」那天**查不到** ⇒ ⇒ 界面口径要用 [nightsOverlapping]。
     */
    override suspend fun nightsBetween(start: LocalDate, end: LocalDate): List<SleepNightRecord> =
        withContext(Dispatchers.IO) {
            assemble(dao.nightsBetween(start.toEpochDay(), end.toEpochDay()))
        }

    override fun observeNightsBetween(start: LocalDate, end: LocalDate): Flow<List<SleepNightRecord>> =
        dao.observeNightsBetween(start.toEpochDay(), end.toEpochDay())
            .map { nights -> assemble(nights) }

    /**
     * ⚠ **区间**口径（界面口径 ⇒ 跨午夜的夜也命中）。
     *
     * ⚠ 半开区间（窗口 = `[windowStartMs, windowEndMs)`）⇒ **边界相接**不算重叠
     *   （夜的结束 == 窗口的开始 / 夜的开始 == 窗口的结束 ⇒ **不命中**）。
     */
    override suspend fun nightsOverlapping(
        windowStartMs: Long,
        windowEndMs: Long,
    ): List<SleepNightRecord> = withContext(Dispatchers.IO) {
        assemble(dao.nightsOverlapping(windowStartMs, windowEndMs))
    }

    override fun observeNightsOverlapping(
        windowStartMs: Long,
        windowEndMs: Long,
    ): Flow<List<SleepNightRecord>> =
        dao.observeNightsOverlapping(windowStartMs, windowEndMs)
            .map { nights -> assemble(nights) }

    /**
     * ⚠ 某个 **(起始日, 来源)** 的那些夜（⚠ **可能有多夜** ⇒ 返回 List）。
     */
    override suspend fun nightsAt(date: LocalDate, sourceId: String): List<SleepNightRecord> =
        withContext(Dispatchers.IO) {
            assemble(dao.nightsAt(date.toEpochDay(), sourceId))
        }

    /**
     * 把若干夜 + 它们的分段组装成记录。
     *
     * ⚠ **一次查询取全部段**（`segmentsOf(nightIds)`）⇒ 不逐夜查（N+1）。
     */
    private suspend fun assemble(nights: List<SleepNightEntity>): List<SleepNightRecord> {
        if (nights.isEmpty()) return emptyList()
        val byNight: Map<Long, List<SleepSegmentEntity>> =
            dao.segmentsOf(nights.map { it.id }).groupBy { it.nightId }
        return nights.map { night -> night.toRecord(byNight[night.id].orEmpty()) }
    }

    /**
     * 夜行 + 分段 → 记录（⚠ **带上那一夜的时区偏移** ⇒ 界面能还原「当时的本地时刻」）。
     *
     * ⚠⚠ **带上落库时刻**（[SleepNightRecord.updatedAtMs]）⇒ 同一天有多条夜时，
     *   界面能挑「**最新落库**」那条（⚠ **只读投影** ⇒ 不改表、不改写入语义）。
     */
    private fun SleepNightEntity.toRecord(segments: List<SleepSegmentEntity>) = SleepNightRecord(
        night = toSleepNight(segments),
        tzOffsetMinutes = tzOffsetMinutes,
        updatedAtMs = updatedAtMs,
    )
}
