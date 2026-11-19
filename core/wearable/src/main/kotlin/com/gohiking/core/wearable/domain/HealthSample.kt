package com.gohiking.core.wearable.domain

/**
 * 一条指标样本（docs/WEARABLE-HEALTH-DEVICE.md §3.3）。
 *
 * @property capability 能力。
 * @property value ⭐ **可空**：null = 设备未上报（≠ 值是 0）。教训 6：SDK 里写死 0 的字段
 *   实际是「设备没报」，两者必须可区分。
 * @property measuredAtMs 设备侧时间；**设备无时钟时为 null**（此时只能用 [receivedAtMs]）。
 * @property receivedAtMs 手机侧接收时间 —— 新鲜度判定一律用它（不受设备时钟偏差影响）。
 * @property origin 来源：设备实时 / 设备快照。
 * @property sourceId ⭐ **数据来源的稳定标识**（PRD F-WEAR-25）：同一个量（心率 / 血氧…）
 *   可能同时来自手机传感器链和某台设备 ⇒ 每条样本都要带来源，否则汇总就是伪数据。
 *   - 取值 = [com.gohiking.core.wearable.arbitration.DataSourceId] 的 wire 串
 *     （`KIND|vendorId|deviceId|channel`）—— **不含 MAC / 序列号**（F-WEAR-18）；
 *   - 拿不到来源时用 [UNKNOWN_SOURCE_ID]（**非空**，别用空串，也别用 null）。
 * @property sourceName ⭐ **来源显示名的快照**（可空）：写样本那一刻的名字
 *   （"HUAWEI WATCH GT 3 Pro" / "本机气压计"）—— 解绑 / 改名**不影响已写入的样本**
 *   （F-WEAR-19）⇒ 必须存快照，不能回头去查设备登记。
 *
 * ## ⚠ 聚合窗口五列（PRD `F-WEAR-42`「落库只存聚合行」）
 *
 * ⚠ **实时流样本**（驱动推上来的）⇒ 这五列**全为 null**。
 * ⚠ **从库里读出来的常态行** ⇒ 这五列**非空**（那一行 = 一个窗口的聚合结果）：
 * - [windowStartMs] / [windowEndMs]：窗口起止（**墙钟对齐**）⇒ 界面按**窗口**切段
 *   （缺测处断线）—— ⚠ 没有窗口信息就切不出来（曲线会退化成「一堆孤点」）；
 * - [minValue] / [maxValue]：窗口内最高 / 最低（**仅均值窗口有意义**，其它为 null）；
 * - [sampleCount]：窗口内参与聚合的**样本条数** ⇒ 「这一行代表多少个原始读数」。
 * - [inProgress]：⚠ **true = 这是「进行中」窗口的部分聚合**（窗口还没结束）⇒
 *   **界面必须标注「进行中」**（DEV §9.3 **D-115** ⑥）——
 *   部分值与定稿值**可能略有差异**（样本在窗口边界附近到达）⇒
 *   让用户以为那是最终值就是在骗人。
 */
data class HealthSample(
    val capability: HealthCapability,
    val value: Double?,
    val measuredAtMs: Long?,
    val receivedAtMs: Long,
    val origin: SampleOrigin,
    val sourceId: String = UNKNOWN_SOURCE_ID,
    val sourceName: String? = null,
    /** 聚合窗口起点（epoch 毫秒）；null = 实时流样本 / 原始行（不是聚合行）。 */
    val windowStartMs: Long? = null,
    /** 聚合窗口终点（epoch 毫秒，= 起点 + 窗口长度）；null = 实时流样本 / 原始行。 */
    val windowEndMs: Long? = null,
    /** 窗口内最低值（**仅均值窗口有意义**）；null = 实时流样本 / 原始行。 */
    val minValue: Double? = null,
    /** 窗口内最高值（**仅均值窗口有意义**）；null = 实时流样本 / 原始行。 */
    val maxValue: Double? = null,
    /** 窗口内参与聚合的样本条数；null = 实时流样本 / 原始行。 */
    val sampleCount: Int? = null,
    /** ⚠ **true = 进行中窗口的部分聚合**（界面必须标注「进行中」）；false = 定稿 / 原始样本。 */
    val inProgress: Boolean = false,
)

/**
 * **无来源**时的占位来源标识（PRD F-WEAR-25）。
 *
 * ⚠ 落库的 `health_sample.sourceId` 是**非空**列 ⇒ 没来源时也必须写一个明确的哨兵，
 * 不能写空串（空串会被误当成「某个匿名来源」）也不能写 null（列非空）。
 *
 * ⚠ 本常量是**跨模块的唯一出处**：领域层（core:wearable）与数据层（core:data）都用它；
 * core:database 不依赖 core:wearable ⇒ 那边的同值常量写在
 * `HealthSampleEntity.UNKNOWN_SOURCE_ID`（两处同值，改一处必须改另一处）。
 */
const val UNKNOWN_SOURCE_ID: String = "unknown"

/**
 * 样本来源（§3.3）：设备实时流 / 设备快照。
 *
 * ⚠ 只有两种：**不做「导入厂商文件」那条路**（WEARABLE §10，所有者 2026-11-16 裁定），
 * 所以没有 `IMPORTED_FILE`。
 */
enum class SampleOrigin {
    /** 设备主动推的实时帧。 */
    DEVICE_STREAM,

    /** 按需查询得到的一次性读数。 */
    DEVICE_SNAPSHOT,
    ;

    /** wire 值（不翻译）。 */
    fun wire(): String = name

    companion object {
        /** 未知来源降级为 [DEVICE_SNAPSHOT]（更保守：不声称是实时流）。 */
        fun fromWire(raw: String?): SampleOrigin =
            entries.firstOrNull { it.name == raw } ?: DEVICE_SNAPSHOT
    }
}

/**
 * 一条**落到行程上**的健康采样点（写库形态，§3.3）。
 *
 * @property timestamp 设备时间轴（已同步；§6.1）。
 * @property value **非空**：未上报的样本不进库（§8.3）。
 */
data class HealthPoint(
    val tripId: String,
    val capability: HealthCapability,
    val timestamp: Long,
    val value: Double,
)
