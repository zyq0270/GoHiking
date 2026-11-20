package com.gohiking.core.data.recording

import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID
import com.gohiking.core.wearable.session.HealthSamplingPolicy

/**
 * 记录期的**健康样本缓冲**（可穿戴健康设备落到「运动记录」；DEV §9.3 D-83 /
 * docs/WEARABLE-HEALTH-DEVICE.md §8.1 / §8.3）。
 *
 * ## 为什么需要它（不是"绕一圈"）
 *
 * 记录进行中 **trip 行还不存在** —— [RecordingSession.save] 是**停止时**才 `insert(trip)`；
 * 而 `health_sample` 的外键指向 `trip(id)`（ON DELETE CASCADE）⇒ 记录期直接写这张表必然
 * `FOREIGN KEY constraint failed`（Room 会自动开 `PRAGMA foreign_keys`）。
 * 所以：**记录期只进内存缓冲，停止后随 trip 同事务批量落库**（D-83 的落库时机）。
 *
 * ## 为什么还要降采样
 *
 * 设备心率约 1 Hz；逐点落库会让一次 2 小时行程产生 7000+ 行 ⇒ **降采样到每 10 秒一条**
 * （心率变化以分钟计，10 秒足够画曲线）。降采样判据统一走
 * [HealthSamplingPolicy]（纯逻辑，单一口径，D-37）。
 *
 * ## 口径
 *
 * - **只收健康指标**（白名单，见 [PERSISTABLE_CAPABILITIES]）：心率 / 血氧 / 体温 / 压力 / 步数。
 *   电量、型号等**设备状态**不落库（记录页的设备卡片实时显示即可，F-WEAR-09）——
 *   健康样本表的语义收敛为「健康指标」，否则导出的 health 段会出现用户看不到、也不解释的行。
 * - ⚠⚠ **睡眠不在白名单里**（红线）：睡眠走**独立通道**（`sleep_night` / `sleep_segment` 两表
 *   + `SleepRepository`）⇒ ⇒ `health_sample` 的形状是「能力 + 窗口 + 标量值」，
 *   **装不下「一夜多段」**（睡眠一夜多段、每段各有区间）⇒ ⇒ 睡眠样本一律不落这张表。
 * - **值不可信不收**：null = 设备没上报（≠ 值是 0，WEARABLE §2 教训 6）、NaN / ±Inf 一律不收；
 * - **两个钟各司其职**（关键）：
 *   - **降采样基准用手机时钟**（`receivedAtMs`）—— 降采样管的是「写频率」，那是**真实流逝时间**的事，
 *     不能受设备时钟偏差 / 回拨影响（设备时钟回拨会让 `now - last` 变负 ⇒ 该能力被一直丢弃）；
 *   - **落库时间戳用设备时间轴**（`measuredAtMs`，无设备时钟时退回 `receivedAtMs`）——
 *     设备时间轴用于**展示与排序**（§6.1 时钟同步）。
 * - ⭐ **每条样本带数据来源**（PRD F-WEAR-25）：同一个量（心率 / 血氧…）可能同时来自
 *   手机传感器链和某台设备 ⇒ 缓冲里必须把 `sourceId` / `sourceName` **一起带下来**，
 *   否则落库后无法按来源分组统计（多源并存时汇总会**混算** ⇒ 伪数据）。
 *   ⭐ 降采样基准也**按 (能力, 来源) 各算各的** —— 否则 A 源刚落了一条，B 源的样本会被
 *   当成「间隔不足 10 秒」被丢掉（等于把 B 源静默吞掉）。
 *
 * 纯逻辑（不依赖 Android）⇒ 可 JVM 单测。
 */
class HealthSampleBuffer {

    /** 一条已缓冲的样本（落库前形态：能力 + 时间戳 + 数值 + 来源） */
    private data class BufferedSample(
        val timestamp: Long,
        val value: Double,
        val sourceId: String,
        val sourceName: String?,
    )

    /**
     * 降采样 / 分组的键：**能力 + 来源**。
     *
     * ⚠ 必须带 sourceId：手机的心率与戒指的心率是**两个源**（PRD F-WEAR-25），
     * 各自按 10 秒一条降采样，互不吞样本。
     */
    private data class SampleKey(val capability: HealthCapability, val sourceId: String)

    /** 缓冲的样本：按（能力 + 来源）分组（各组各能力的降采样基准互不影响） */
    private val samples = mutableMapOf<SampleKey, MutableList<BufferedSample>>()

    /**
     * 每个（能力 + 来源）**上一次落库**的时刻（**手机时钟** `receivedAtMs`；降采样基准）。
     *
     * ⚠ 必须是手机时钟：设备时钟回拨会让间隔变负 ⇒ 该能力被一直丢弃（静默吞样本）。
     */
    private val lastPersistedAtMs = mutableMapOf<SampleKey, Long>()

    /**
     * 缓冲锁：采集协程（后台线程写）与保存协程（IO 线程读）可能并发 ⇒ 统一在这里串行化。
     * 用对象锁而非 Mutex —— [offer] 不是 suspend 函数，无法挂起等待。
     */
    private val lock = Any()

    /**
     * 收一条样本。
     *
     * @param capability 能力；**不在白名单**（电量 / 设备信息 / 未知）⇒ 不收。
     * @param value 数值；null（设备没上报）或非有限 ⇒ 不收。
     * @param measuredAtMs 设备侧时间（已同步）；null = 设备无时钟 ⇒ 落库时间戳用 [receivedAtMs]。
     * @param receivedAtMs 手机侧接收时间；**降采样基准用它**（不受设备时钟偏差影响）。
     * @param sourceId 数据来源的**稳定标识**（PRD F-WEAR-25）；缺省 = "unknown"（无来源）。
     * @param sourceName 来源显示名的**快照**（可空）：解绑 / 改名不影响已写入的样本（F-WEAR-19）。
     * @return 是否真的收了（能力不在白名单 / 值不可信 / 间隔不足丢弃时返回 false）。
     */
    fun offer(
        capability: HealthCapability,
        value: Double?,
        measuredAtMs: Long?,
        receivedAtMs: Long,
        sourceId: String = UNKNOWN_SOURCE_ID,
        sourceName: String? = null,
    ): Boolean {
        // 白名单（唯一一处定义）：只有心率 / 血氧是「运动指标」⇒ 落库。
        // 电量 / 设备信息是**设备状态**（记录页实时显示即可，F-WEAR-09），UNKNOWN 无可解释口径 ⇒ 都不收。
        if (capability !in PERSISTABLE_CAPABILITIES) return false
        // 值不可信不进库：null = 设备没上报（≠ 0）、NaN / ±Inf 都是噪声（WEARABLE §8.3）
        if (!HealthSamplingPolicy.isPersistable(value)) return false
        // isPersistable 已保证非 null 且有限；Kotlin 不跨函数 smart cast，这里显式取值
        val v = value ?: return false
        // 落库时间戳 = 设备时间轴（设备无时钟时退回手机接收时间）
        val timestamp = measuredAtMs ?: receivedAtMs
        // 来源标识不能为空串（空串会被误当成「某个匿名来源」）⇒ 空白一律归一成 "unknown"
        val source = sourceId.takeIf { it.isNotBlank() } ?: UNKNOWN_SOURCE_ID
        val key = SampleKey(capability, source)
        synchronized(lock) {
            val last = lastPersistedAtMs[key]
            // ⚠ **降采样用「测量时刻」**（不是接收时间）：批量拉取的样本是**一次性**到的
            //   （华为的分钟块实测 46 条在 2 秒内全到）⇒ 用接收时间判间隔 ⇒ 相邻间隔全是 0
            //   ⇒ 除第一条外**全被丢掉**（实测：46 条只落 2 条）⇒ 拉回来的历史几乎全丢。
            //   ⚠ 没有设备时钟的实时流设备（戒指 / 心率带）⇒ 退回接收时间（与旧口径一致）。
            // ⚠ 设备时钟回拨 ⇒ 间隔为负 ⇒ 旧基准作废 ⇒ **落这条并重置基准**
            //   （`shouldPersistByMeasured` 内部兜住）⇒ 而不是静默吞掉该能力后续的全部样本。
            val clock = measuredAtMs ?: receivedAtMs
            if (!HealthSamplingPolicy.shouldPersistByMeasured(lastPersistedAtMs = last, measuredAtMs = clock)) {
                return false
            }
            samples.getOrPut(key) { mutableListOf() } += BufferedSample(
                timestamp = timestamp,
                value = v,
                sourceId = source,
                sourceName = sourceName?.takeIf { it.isNotBlank() },
            )
            lastPersistedAtMs[key] = clock
            return true
        }
    }

    /**
     * 导出成可落库的实体（[HealthSampleEntity]）。
     *
     * @param tripId 归属行程 id（外键指向 `trip(id)` ⇒ 必须先有 trip 行）；
     *   **null = 常态采集样本**（不挂行程；PRD `F-WEAR-35`「采到就存」）——
     *   可空列**不参与外键检查** ⇒ 删行程不会动到它。
     * @return 按时间戳升序的实体列表；缓冲为空时返回空列表。
     */
    fun toEntities(tripId: String?): List<HealthSampleEntity> = synchronized(lock) {
        samples.entries
            .flatMap { (key, list) ->
                list.map { s ->
                    HealthSampleEntity(
                        id = 0, // 自增主键由 Room 生成
                        tripId = tripId,
                        capability = key.capability.wire(), // 枚举即协议：落库存 wire 值
                        timestamp = s.timestamp,
                        value = s.value,
                        // ⭐ 数据来源随样本一起落库（PRD F-WEAR-25）：多源并存时才能按来源分组统计
                        sourceId = s.sourceId,
                        sourceName = s.sourceName,
                    )
                }
            }
            .sortedBy { it.timestamp }
    }

    /** 当前缓冲的样本条数（各能力之和） */
    val size: Int get() = synchronized(lock) { samples.values.sumOf { it.size } }

    /** 清空缓冲（逐场重建 / 保存成功 / 丢弃时调用） */
    fun clear() {
        synchronized(lock) {
            samples.clear()
            lastPersistedAtMs.clear()
        }
    }

    private companion object {
        /**
         * **落库白名单**（唯一一处定义；避免出现第二份口径，D-37）。
         *
         * 进 `health_sample` 的是**健康指标**（PRD `F-WEAR-25` / `F-WEAR-35`「采到就存」）：
         * - [HealthCapability.HEART_RATE] / [HealthCapability.SPO2] / [HealthCapability.TEMPERATURE] /
         *   [HealthCapability.STRESS] / [HealthCapability.STEPS]
         *   —— 记录详情页「健康数据」区块与后续的「健康」板块要展示的就是这些；
         * - ⚠⚠ [HealthCapability.SLEEP] **故意不在这里** —— 睡眠走**独立通道**
         *   （`sleep_night` / `sleep_segment` 两表 + `SleepRepository`）：
         *   `health_sample` 的形状是「能力 + 窗口 + 标量值」，**装不下「一夜多段」**
         *   （睡眠是一夜多段、每段各有自己的区间）⇒ ⇒ 硬塞进来只会退化成「一堆无主的标量」
         *   ⇒ ⇒ **睡眠样本一律不落 `health_sample`**（红线：数据要落在能解释它的那个形状上）；
         * - [HealthCapability.BATTERY] / [HealthCapability.DEVICE_INFO] 是**设备状态**，
         *   不是行程数据 ⇒ **不落库**（电量仍由记录页的设备卡片实时显示，F-WEAR-09）；
         * - [HealthCapability.UNKNOWN]：无可解释口径 ⇒ 不落库。
         *
         * ⚠ 手机侧派生量（气压 / 海拔 / 爬升 / 配速 / 速度）**不在这里**：
         *   它们没有对应的 `HealthCapability`，且各有既有的权威落点（轨迹点 / 行程统计）⇒
         *   不另立第二份口径（D-37）。
         */
        val PERSISTABLE_CAPABILITIES: Set<HealthCapability> = setOf(
            HealthCapability.HEART_RATE,
            HealthCapability.SPO2,
            HealthCapability.TEMPERATURE,
            HealthCapability.STRESS,
            HealthCapability.STEPS,
        )
    }
}
