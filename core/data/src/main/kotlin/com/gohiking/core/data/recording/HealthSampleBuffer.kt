package com.gohiking.core.data.recording

import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.wearable.domain.HealthCapability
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
 * - **只收运动指标**（白名单，见 [PERSISTABLE_CAPABILITIES]）：心率 / 血氧。
 *   电量、型号等**设备状态**不落库（记录页的设备卡片实时显示即可，F-WEAR-09）——
 *   健康样本表的语义收敛为「运动指标」，否则导出的 health 段会出现用户看不到、也不解释的行。
 * - **值不可信不收**：null = 设备没上报（≠ 值是 0，WEARABLE §2 教训 6）、NaN / ±Inf 一律不收；
 * - **两个钟各司其职**（关键）：
 *   - **降采样基准用手机时钟**（`receivedAtMs`）—— 降采样管的是「写频率」，那是**真实流逝时间**的事，
 *     不能受设备时钟偏差 / 回拨影响（设备时钟回拨会让 `now - last` 变负 ⇒ 该能力被一直丢弃）；
 *   - **落库时间戳用设备时间轴**（`measuredAtMs`，无设备时钟时退回 `receivedAtMs`）——
 *     设备时间轴用于**展示与排序**（§6.1 时钟同步）。
 *
 * 纯逻辑（不依赖 Android）⇒ 可 JVM 单测。
 */
class HealthSampleBuffer {

    /** 一条已缓冲的样本（落库前形态：能力 + 时间戳 + 数值） */
    private data class BufferedSample(val timestamp: Long, val value: Double)

    /** 缓冲的样本：按能力分组（各能力的降采样基准互不影响） */
    private val samples = mutableMapOf<HealthCapability, MutableList<BufferedSample>>()

    /**
     * 每个能力**上一次落库**的时刻（**手机时钟** `receivedAtMs`；降采样基准）。
     *
     * ⚠ 必须是手机时钟：设备时钟回拨会让间隔变负 ⇒ 该能力被一直丢弃（静默吞样本）。
     */
    private val lastPersistedAtMs = mutableMapOf<HealthCapability, Long>()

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
     * @return 是否真的收了（能力不在白名单 / 值不可信 / 间隔不足丢弃时返回 false）。
     */
    fun offer(
        capability: HealthCapability,
        value: Double?,
        measuredAtMs: Long?,
        receivedAtMs: Long,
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
        synchronized(lock) {
            val last = lastPersistedAtMs[capability]
            // 降采样：同一能力相邻两条不足 10 秒 ⇒ 丢弃（间隔判据统一走 HealthSamplingPolicy）。
            // ⚠ 间隔用**手机时钟**（receivedAtMs）算：降采样管的是「写频率」= 真实流逝时间，
            //   用设备时钟会在时钟回拨时把该能力一直丢弃（静默吞样本）。
            if (!HealthSamplingPolicy.shouldPersist(lastPersistedAtMs = last, nowMs = receivedAtMs)) {
                return false
            }
            samples.getOrPut(capability) { mutableListOf() } += BufferedSample(timestamp, v)
            lastPersistedAtMs[capability] = receivedAtMs
            return true
        }
    }

    /**
     * 导出成可落库的实体（[HealthSampleEntity]）。
     *
     * @param tripId 归属行程 id（外键指向 `trip(id)` ⇒ 必须先有 trip 行）。
     * @return 按时间戳升序的实体列表；缓冲为空时返回空列表。
     */
    fun toEntities(tripId: String): List<HealthSampleEntity> = synchronized(lock) {
        samples.entries
            .flatMap { (capability, list) ->
                list.map { s ->
                    HealthSampleEntity(
                        id = 0, // 自增主键由 Room 生成
                        tripId = tripId,
                        capability = capability.wire(), // 枚举即协议：落库存 wire 值
                        timestamp = s.timestamp,
                        value = s.value,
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
         * 只有「运动指标」进 `health_sample`：
         * - [HealthCapability.HEART_RATE] / [HealthCapability.SPO2]：记录详情页「健康数据」区块
         *   展示的就是这两项（PRD F-WEAR-16），导出的 health 段与详情页对得上；
         * - [HealthCapability.BATTERY] / [HealthCapability.DEVICE_INFO] 是**设备状态**，
         *   不是行程数据 ⇒ **不落库**（电量仍由记录页的设备卡片实时显示，F-WEAR-09）；
         * - [HealthCapability.UNKNOWN]：无可解释口径 ⇒ 不落库。
         */
        val PERSISTABLE_CAPABILITIES: Set<HealthCapability> = setOf(
            HealthCapability.HEART_RATE,
            HealthCapability.SPO2,
        )
    }
}
