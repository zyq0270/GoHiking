package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.driver.huawei.sleep.HuaweiSleepStageSupport

/**
 * **一个来源「产得出」的睡眠阶段集合**（= **能力声明**；⚠ **不落库**）。
 *
 * ## ⚠⚠ 能力 ≠ 这一晚有什么（两件事，**不许混**）
 *
 * | | 说的是 | 例子 |
 * |---|---|---|
 * | **能力**（本类） | 这个**来源**（厂商 / 设备族）**产得出**哪些阶段 | LuckRing 产得出 REM、表侧产不出 REM |
 * | **这一晚有什么** | 这一晚**实际**出现了哪些阶段 | 昨晚没醒过 ⇒ 这一晚没有 AWAKE 段 |
 *
 * ⇒ ⇒ 界面按能力决定「**那一档是不是不可得**」⇒ ⇒ **产不出的那一档置灰**
 *   （⚠ **不是**删掉、⚠ **不是**留空位、⚠ **不是**编数据；⚠ 图例**恒列四档**）。
 * ⇒ ⇒ 而「这一晚没有 REM 段」**不代表**产不出 REM ⇒ ⇒ **不许**因为当晚没数据就
 *   把某一档判成「不可得」（⚠ 那会把「那晚没醒」误读成「这个设备测不了」）。
 *
 * ## ⚠⚠ 未知来源 ⇒ **不灰任何档**（fail-safe）
 *
 * - 查不到厂商声明 ⇒ ⇒ **返回 `null`**（= **不作任何断言**）
 *   ⇒ ⇒ 调用方**必须**把 `null` 当成「**四档全可产**」⇒ ⇒ **一档都不灰**；
 * - ⇒ ⇒ 理由：**判「不可得」是「有损」的**（灰掉一档 ⇒ 用户以为这档不存在）
 *   ⇒ ⇒ **宁可全上色**（多上一档 = 用户看得见 ⇒ 无害）
 *   ⇒ ⇒ **宁可全灰**（全灰一档 = 用户永远看不到那一档 ⇒ **不可逆**）。
 *
 * ## ⚠⚠ 为什么**不用** `HealthCapability` / 驱动的 `VERIFIED_CAPABILITIES`
 *
 * - ⚠ **`HealthCapability` 是「这台设备能报哪些指标」**（心率 / 血氧 / 电量 …）
 *   ⇒ ⇒ **粒度根本不对**（它压根没有「睡眠阶段」这一维）⇒ ⇒ 推不出阶段能力；
 * - ⚠ **驱动的 `VERIFIED_CAPABILITIES` 太稀疏 ⇒ 会误伤**：
 *   - 【实证】LuckRing 的 `VERIFIED_CAPABILITIES` **现为 0 项**（未真机验证 ⇒ 按
 *     PRD `F-WEAR-59`「分阶段声明、不谎报能力」故意留空）
 *     ⇒ ⇒ 若拿它当判据 ⇒ **每一档都会被判成「产不出」** ⇒ ⇒ 图例会**一档都不列**；
 *   - 【实证】华为侧的官方能力位图**只映射 4 项**（心率 / 血氧 / 电量 / 设备信息，
 *     见 `driver/huawei/HuaweiCapabilityMap.kt`）⇒ ⇒ **睡眠阶段根本不在里面**
 *     （⚠ 华为侧还**故意不声明** `HealthCapability.SLEEP`）⇒ ⇒ 同样推不出阶段能力；
 * - ⇒ ⇒ 所以**另开一张表**（本文件的 [VENDOR_STAGE_SUPPORTS]）⇒ ⇒ 粒度对齐「阶段」。
 *
 * ## ⚠⚠ 证据等级（⚠ **推断**，待真机核对）
 *
 * | 厂商 | 可产阶段 | 证据等级 |
 * |---|---|---|
 * | `luckring` | 深睡 / 浅睡 / 快速眼动 | 【推断】固件码表（码 2/3/5）**尚未真机验证** ⇒ ⚠ **待真机核对** |
 * | `huawei-watch` | **∅（当前）** | 【实证】自研分期**未标定** ⇒ 阶段恒 `null` ⇒ **产不出任何一档** |
 * | `jring` | **∅** | 【实证】手机侧阈值分档器的**方向默认 UNKNOWN** ⇒ ⇒ **恒返回 `null`** |
 *
 * ⚠ **表侧标定落地后** ⇒ `huawei-watch` ⇒ **{深睡, 浅睡, 清醒}**
 *   （⚠ **永不产 REM** —— 见 `SleepStageClassifier` 的红线二）。
 *
 * ## ⚠⚠ 本表**不落库**（红线：不改 Room、不加迁移）
 *
 * ⇒ ⇒ 它是**读侧现算**的（由 `sleep_night.sourceId` 现场推导）⇒ ⇒ **零 schema 变更**。
 *
 * @property producibleStages 这个来源**产得出**的阶段（⚠ **可能为空集** = 一个都产不出；
 *   ⚠ **空集 ≠ 未知** —— 未知是 `null`）。
 */
data class SleepStageSupport(
    /** 这个来源**产得出**的阶段（⚠ **能力** ≠ 这一晚有什么）。 */
    val producibleStages: Set<SleepStage>,
)

/**
 * **厂商段 → 可产阶段**的声明表（⚠ **推断** ⇒ 证据等级见 [SleepStageSupport] 的类注释）。
 *
 * ## ⚠⚠ 两条口径**故意不一样**（各自的理由写在下面）
 *
 * | 厂商 | 表里的写法 | 为什么 |
 * |---|---|---|
 * | `huawei-watch` | **推导**（[HuaweiSleepStageSupport.producibleStages]） | 它的能力**随标定状态变**（未标定 ⇒ ∅ / 已标定 ⇒ 三档）⇒ ⇒ 推导 ⇒ **不会过期** ⇒ ⇒ **标定落地时只改一处** |
 * | `luckring` | **写死**（{深睡, 浅睡, 快速眼动}） | 它的能力**稳定**（固件码表）⇒ ⇒ 写死成**一条带证据等级的声明** ⇒ ⇒ 一致性由 `SleepStageSupportTest` 的**机检对拍**钉死 |
 * | `jring` | **写死**（∅） | 【实证】手机侧分档器方向默认 UNKNOWN ⇒ 恒 `null` |
 *
 * ⚠ **厂商段为什么写死而不 import 驱动层的 `VENDOR_ID`**
 * （同 `driver/bt/VendorUnbindGuide.kt` 的既有做法）：
 * 通用层（`sleep` 包）**不反向依赖**厂商层 ⇒ ⇒ 厂商段在这里**写死**
 * ⇒ ⇒ 一致性由 `SleepStageSupportTest` 的**机检对拍**钉死（⚠ 厂商改了 `VENDOR_ID`
 * ⇒ ⇒ 那条测试必须失败 ⇒ ⇒ 不会静默漂移）。
 *
 * ⚠⚠ **「空集」与「未知」是两件事**：
 * - `huawei-watch` / `jring` ⇒ **空集**（= **已知产不出**）⇒ ⇒ 那一档**置灰 + 标「不可得」**；
 * - 其它 / `null` ⇒ **查不到 ⇒ 返回 `null`**（= **未知**）⇒ ⇒ **一档都不灰**（fail-safe）。
 *
 * ⚠⚠ **包依赖提醒**：`sleep` → `driver.huawei.sleep`（为了拿表侧的标定状态）
 * ⇒ ⇒ 与 `driver.huawei.sleep` → `sleep` 形成**包级环** ⇒ ⇒ 同一模块内编译无碍
 * ⇒ ⇒ ⚠ **改动时留意**：别在这条环上继续加新的状态（⚠ 状态一律走「唯一出处」）。
 */
private val VENDOR_STAGE_SUPPORTS: Map<String, SleepStageSupport> = mapOf(
    VENDOR_LUCK_RING to SleepStageSupport(setOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.REM)),
    VENDOR_HUAWEI_WATCH to SleepStageSupport(HuaweiSleepStageSupport.producibleStages),
    VENDOR_JRING to SleepStageSupport(emptySet()),
)

/** LuckRing 的厂商段（⚠ 与 `driver/luckring/LuckRingProtocol.VENDOR_ID` 一致）。 */
private const val VENDOR_LUCK_RING: String = "luckring"

/** 华为表的厂商段（⚠ 与 `driver/huawei/HuaweiHealthDriver.VENDOR_ID` 一致）。 */
private const val VENDOR_HUAWEI_WATCH: String = "huawei-watch"

/** 旧款 JRing 的厂商段（⚠ 与 `driver/jring/JringHealthDriver.VENDOR_ID` 一致）。 */
private const val VENDOR_JRING: String = "jring"

/**
 * **厂商段 → 这个来源产得出哪些阶段**。
 *
 * ## ⚠⚠ 返回 `null` = **未知**（= 不作任何断言 ⇒ 调用方**不许**据此删档）
 *
 * - `luckring` ⇒ {深睡, 浅睡, 快速眼动}（【推断】固件码表 ⇒ ⚠ **待真机核对**）；
 * - `huawei-watch` ⇒ **∅**（【实证】自研分期未标定 ⇒ 阶段恒 `null`）
 *   ⇒ ⇒ ⚠ **标定落地后** ⇒ {深睡, 浅睡, 清醒}（⚠ **永不产 REM**）；
 * - `jring` ⇒ **∅**（【实证】手机侧分档器方向默认 UNKNOWN ⇒ 恒 `null`）；
 * - **其它 / `null`** ⇒ **`null`**（⚠ **未知** ⇒ ⇒ fail-safe ⇒ **一档都不灰**）。
 *
 * @param vendorId 厂商段（⚠ **不是** wire 串 ⇒ 用 [sleepStageSupportOf]）。
 * @return 可产阶段声明；**未知 ⇒ `null`**（⚠ **绝不抛异常**）。
 */
fun sleepStageSupportOfVendor(vendorId: String?): SleepStageSupport? =
    vendorId?.let { VENDOR_STAGE_SUPPORTS[it] }

/**
 * **来源 wire 串 → 这个来源产得出哪些阶段**。
 *
 * ## ⭐ wire 串的段位（已核实）
 *
 * `KIND|vendorId|deviceId|channel` ⇒ ⇒ **第 2 段 = vendorId**
 * （例：`WEARABLE|luckring|<deviceId>|sleep` ⇒ 第 2 段 = `luckring`）。
 * ⇒ ⇒ 解析走 [DataSourceId.fromWire]（**唯一出处**）⇒ ⇒ 段数不对 / 类别不认识
 * ⇒ ⇒ 一律**返回 `null`**（⚠ **不抛异常** ⇒ 外部数据不可信时不能崩）。
 *
 * ⚠ **融合源（`FUSED|fused||sleep-stage-priority`）⇒ 厂商段 = `fused` ⇒ 查不到
 * ⇒ ⇒ 返回 `null`**（⚠ 这是**为什么并集必须在融合前算** —— 见 `SleepDayUiMapper`）。
 *
 * @param sourceId 来源 wire 串（⚠ 可空 ⇒ `null`）。
 * @return 可产阶段声明；**未知 / 非法 ⇒ `null`**（⚠ **绝不抛异常**）。
 */
fun sleepStageSupportOf(sourceId: String?): SleepStageSupport? =
    sleepStageSupportOfVendor(DataSourceId.fromWire(sourceId)?.vendorId)
