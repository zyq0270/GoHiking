package com.gohiking.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * **一夜睡眠**（落库形态；PRD `F-WEAR-44` ㉔）。
 *
 * ## ⭐⭐ 为什么睡眠**必须**单独开表（而不是塞进 `health_sample`）
 *
 * `health_sample` 的形状是「**能力 + 窗口 + 标量值**（`value: Double`，非空）+ **行级**来源」
 * ⇒ 它**装不下「一夜多段」**（睡眠是一夜几十段、每段有起止与阶段、还有一个夜级的入睡/醒来时刻）。
 * ⇒ ⇒ 睡眠**独立通道**：本表存「夜」、[SleepSegmentEntity] 存「段」。
 *
 * ⚠ 睡眠属 `MetricFamily.DEVICE_PROPERTY` ⇒ 现有落库出口
 *   （`HealthArbitrationSession.toHealthSamples()`）会把它**整批丢掉**
 *   ⇒ ⇒ 睡眠**必须**走独立通道（仓储即那个通道）。
 *
 * ## ⭐⭐ 去重键 = **(来源, 本夜首段起点)**
 *
 * ⚠⚠ **为什么不是「(归属日, 来源)」**（旧键 ⇒ 数据丢失）：
 *
 * - 旧键 = `(localDateEpochDay, sourceId)` ⇒ 它断言「**一个来源一天只可能有一夜**」；
 * - ⚠⚠ 但**现实里一天可以睡多次**：夜里 23:10 → 07:05 一觉，**白天 13:00 → 14:30 又补一觉**
 *   ⇒ 两觉的**归属日同一天、来源同一个** ⇒ ⇒ 撞旧键 ⇒ ⇒ **第二觉被整段吞掉（数据丢失）**；
 * - ⇒ ⇒ 睡眠必须支持「**一天多段、多个来源**」⇒ ⇒ 去重键改成
 *   **`(sourceId, fallAsleepAtMs)`**（**来源 + 本夜首段起点**）
 *   ⇒ ⇒ 「同一来源的同一觉」被认成同一行（⇒ 落库走**替换**语义），
 *   而「同一天的另一觉」（首段起点不同）⇒ **各存各的**（⇒ 不丢）。
 *
 * ⇒ ⇒ `(sourceId, fallAsleepAtMs)` 上建**唯一索引** ⇒ 同一来源的同一觉**不可能**有两行
 * ⇒ ⇒ 写入方必须用「**替换**」语义（见 `SleepNightDao.replaceNight`）。
 *
 * ## ⭐ [localDateEpochDay]：存 **epochDay**（不存字符串）
 *
 * - `LocalDate.toEpochDay()` ⇒ **整数** ⇒ 排序与范围查询**零成本**（整数比较，不做字符串比较）；
 * - ⚠ 存字符串（"2026-11-19"）会让范围查询退化成**字典序比较**（虽同格式下也对，但代价与坑都更多）。
 * - ⚠ **它只是「起始日」口径的检索键**（历史列表 / 日历用）⇒ **不是**去重键的一列
 *   （⚠ 一天可有多个夜 ⇒ 它与来源一起**定位不唯一**⇒ ⇒ 只能当「粗筛」用）。
 *
 * ## ⭐⭐ [fallAsleepAtMs] / [wakeUpAtMs]：**非空**（= 本夜首段起点 / 末段终点）
 *
 * - ⚠⚠ **为什么由可空改为非空**：本表是「**一夜**」⇒ 一夜**必有**首段起点与末段终点
 *   ⇒ ⇒ 「没有分段」这件事**根本不该落到夜行上**（⚠ 那是**死行**：区间读法永远读不到它
 *   ⇒ ⇒ 落下来只是垃圾）⇒ ⇒ 由仓储层**直接不落库**（见 `SleepRepositoryImpl.persist`）。
 * - ⚠ 绝不许写 `0` 冒充（0 = 1970-01-01 ⇒ 那是在编数据）。
 * - ⚠ [fallAsleepAtMs] 兼作**去重键的第二列** ⇒ ⇒ 它必须是**真实**的首段起点。
 *
 * ## ⭐ [tzOffsetMinutes]：落这一夜时的**时区偏移**（分钟）
 *
 * ⚠ **为什么必须存**：睡眠的「入睡 23:44」是**本地时刻** ⇒ 事后用户改时区 / 跨时区查看时
 *   ⇒ 若只存 epoch 毫秒 ⇒ 只能按**当前**时区渲染 ⇒ **那一晚的真实本地时刻就丢了**。
 * ⇒ ⇒ 落库时**把偏移一起记下** ⇒ 渲染时用「**那一晚的**偏移」还原 ⇒ 历史不被时区变更篡改。
 *
 * ## ⭐ [sourceId] / [sourceName]：夜级的来源
 *
 * - [sourceId] = 稳定标识（wire 串口径 `KIND|vendorId|deviceId|channel`；睡眠这一格的 channel = `"sleep"`）；
 * - [sourceName] = **显示名快照**（可空）⇒ 解绑 / 改名**不影响已落库的夜**（F-WEAR-19）。
 */
@Entity(
    tableName = "sleep_night",
    indices = [
        // 按归属日范围取夜（历史列表 / 日历）—— ⚠ 只是粗筛（一天可有多个夜）
        Index(value = ["localDateEpochDay"]),
        // ⭐⭐ **去重键**：来源 + 本夜首段起点 ⇒ 唯一索引兜底（重复写会撞键 ⇒ 逼调用方走「替换」语义）
        // ⚠⚠ 旧的 `(localDateEpochDay, sourceId)` 唯一键**必须删掉**：
        //   它会把「同一天的第二觉（补觉）」整段吞掉 ⇒ 数据丢失
        Index(value = ["sourceId", "fallAsleepAtMs"], unique = true),
        // 按入睡时刻取夜（区间/窗口读法的主力索引）
        Index(value = ["fallAsleepAtMs"]),
    ],
)
data class SleepNightEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /**
     * 这一夜的**归属日**（`LocalDate.toEpochDay()`；⚠ **不存字符串**）。
     *
     * ⚠ 归属口径：**跨本地午夜的分段按「开始时刻」归属**（既有口径，别改）。
     * ⚠ 它 = **首段起点的本地日期**（⇒ 与 [fallAsleepAtMs] 同源）。
     */
    val localDateEpochDay: Long,
    /**
     * 入睡时刻（epoch 毫秒）= **本夜首段的起点**（⚠ **非空**）。
     *
     * ⚠⚠ 兼作**去重键的第二列** ⇒ ⇒ 必须是**真实**的首段起点（⚠ 绝不许写 0 冒充）。
     */
    val fallAsleepAtMs: Long,
    /**
     * 醒来时刻（epoch 毫秒）= **本夜末段的终点**（⚠ **非空**）。
     *
     * ⚠ 不是「最后一段的结束」——分段**可能重叠** ⇒ ⇒ 醒来 = **这一夜最晚的那一刻**。
     */
    val wakeUpAtMs: Long,
    /**
     * 总睡眠时长（毫秒）= **该来源自己**各段时长之和（**未去重**）。
     *
     * ⚠⚠ **与界面显示的「融合值（并集）」不是同一个数** —— 界面要把**多个来源**的段
     *   融合成一条时间线（并集 ⇒ 重叠部分只算一次）⇒ ⇒ **融合值 ≤ 各来源之和**
     *   ⇒ ⇒ **UI 不得显示这一列**（显示它 ⇒ 多源场景下会把睡眠时长算多 ⇒ 假数据）。
     * ⚠ 这里存的是**单来源**的原始和（诊断 / 对账用），不是给界面直接用的数。
     *
     * ⚠ **不是首尾跨度**（中间空档不计时 ⇒ 与既有口径一致）。
     */
    val totalSleepMs: Long,
    /**
     * 落这一夜时的**时区偏移**（分钟，东八区 = `+480`）。
     *
     * ⚠ **必须落**（理由见类注释）：事后改时区也能还原「那一晚的本地时刻」。
     */
    val tzOffsetMinutes: Int,
    /** 来源的稳定标识（wire 串；睡眠这一格的 channel = `"sleep"`）。 */
    val sourceId: String,
    /** 来源显示名的**快照**（可空；解绑 / 改名不影响已落库的夜）。 */
    val sourceName: String?,
    /** 本次落库时刻（epoch 毫秒）—— 诊断「这一夜是什么时候写进来的」。 */
    val updatedAtMs: Long,
)
