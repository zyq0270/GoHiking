package com.gohiking.core.designsystem.component.wear

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Timer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.gohiking.core.wearable.arbitration.PhoneHealthSources
import com.gohiking.core.model.AltitudeSource
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.FusedSource
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceKind

/**
 * **指标全集**（PRD §6.11.6 / `F-WEAR-34`）在 UI 层的**唯一映射表**。
 *
 * ## 为什么清单本身不在这里
 *
 * ⚠ **「有哪些指标」只有一份口径** = 仲裁层的 [MetricClass]（**16 项**，已实现）。
 * 本文件**不另写一份清单**，只给每个指标补上「界面怎么显示」的元数据：
 * 显示名 / 单位 / 图标 / 分类。
 * ⇒ 想知道界面会列出哪些指标，遍历 `MetricClass.entries` 即可（顺序 = 声明顺序 = PRD 表格顺序）。
 *
 * ## ⚠ 设备能力 vs 指标全集（两件事，别混）
 *
 * - [com.gohiking.core.wearable.domain.HealthCapability] =「**这台设备**声称能报什么」；
 * - [MetricClass] =「界面**可能**显示什么」。
 *
 * ⇒ 界面按全集列；某项采集不到就显示「—」（**不是不列**）。
 *
 * ## 为什么映射落在设计系统
 *
 * 同 [WearLabels] 的理由：`:core:wearable` 是纯领域层（不放面向用户的文案），
 * 而记录页与记录详情页必须显示**同一个名字、同一个单位**（一份口径，D-37）⇒ 映射只有一份。
 */

/**
 * 指标分类（PRD §6.11.6 指标全集表的类别）。
 *
 * 只用于**分节标题**（让 16 项指标在长列表里可扫读），不改变指标的顺序。
 */
enum class WearMetricGroup {
    /** 生理量：心率 / 血氧 / 体温 / 压力 / 血压。 */
    PHYSIOLOGY,

    /** 睡眠。 */
    SLEEP,

    /** 设备属性：电量 / 设备信息。 */
    DEVICE_PROPERTY,

    /** 环境量（手机侧）：气压。 */
    ENVIRONMENT,

    /** 派生量：海拔 / 爬升 / 步数 / 配速 / 速度。 */
    DERIVED,
}

/** 该指标属于哪一类（PRD §6.11.6 表格）。 */
val MetricClass.group: WearMetricGroup
    get() = when (this) {
        MetricClass.HEART_RATE,
        MetricClass.SPO2,
        MetricClass.TEMPERATURE,
        MetricClass.STRESS,
        // ⚠ 血压也是**生理量** ⇒ 不新开分组（分组只用于分节标题，不改变指标顺序）
        MetricClass.BLOOD_PRESSURE,
        -> WearMetricGroup.PHYSIOLOGY

        MetricClass.SLEEP -> WearMetricGroup.SLEEP
        MetricClass.BATTERY, MetricClass.DEVICE_INFO -> WearMetricGroup.DEVICE_PROPERTY
        MetricClass.PRESSURE -> WearMetricGroup.ENVIRONMENT
        MetricClass.ALTITUDE,
        MetricClass.ASCENT,
        MetricClass.STEPS,
        MetricClass.PACE,
        MetricClass.SPEED,
        // ⚠ 活动距离 / 活动卡路里（PRD F-WEAR-46/47）⇒ 与步数同类（**活动量**）
        MetricClass.DISTANCE,
        MetricClass.CALORIES,
        -> WearMetricGroup.DERIVED
    }

/** 分类的分节标题。 */
@StringRes
fun WearMetricGroup.titleRes(): Int = when (this) {
    WearMetricGroup.PHYSIOLOGY -> CoreR.string.wear_metric_group_physiology
    WearMetricGroup.SLEEP -> CoreR.string.wear_metric_group_sleep
    WearMetricGroup.DEVICE_PROPERTY -> CoreR.string.wear_metric_group_device
    WearMetricGroup.ENVIRONMENT -> CoreR.string.wear_metric_group_environment
    WearMetricGroup.DERIVED -> CoreR.string.wear_metric_group_derived
}

/**
 * 指标的**显示名**。
 *
 * ⚠ 海拔 / 爬升 / 步数 / 配速 / 速度**复用记录页既有的 `rec_stat_*`**（同一概念一个名字，
 * 不造第二份「步数」文案）。
 */
@StringRes
fun MetricClass.labelRes(): Int = when (this) {
    MetricClass.HEART_RATE -> CoreR.string.wear_metric_heart_rate
    MetricClass.SPO2 -> CoreR.string.wear_metric_spo2
    MetricClass.TEMPERATURE -> CoreR.string.wear_metric_temperature
    MetricClass.STRESS -> CoreR.string.wear_metric_stress
    MetricClass.BLOOD_PRESSURE -> CoreR.string.wear_metric_blood_pressure
    MetricClass.SLEEP -> CoreR.string.wear_metric_sleep
    MetricClass.BATTERY -> CoreR.string.wear_metric_battery
    MetricClass.DEVICE_INFO -> CoreR.string.wear_device_info_section
    MetricClass.PRESSURE -> CoreR.string.wear_metric_pressure
    MetricClass.ALTITUDE -> CoreR.string.rec_stat_altitude
    MetricClass.ASCENT -> CoreR.string.rec_stat_climb
    MetricClass.STEPS -> CoreR.string.rec_stat_steps
    MetricClass.DISTANCE -> CoreR.string.wear_metric_distance
    MetricClass.CALORIES -> CoreR.string.wear_metric_calories
    MetricClass.PACE -> CoreR.string.rec_stat_pace
    MetricClass.SPEED -> CoreR.string.rec_stat_speed
}

/**
 * 指标的**单位**（null = 无单位）。
 *
 * ⚠ **只在「调用方给的是裸数值」时用这个**：海拔 / 爬升 / 配速 / 速度的取值走
 * `Formatters`（它按设置里的公制 / 英制切换拼单位，海拔会变成 ft）⇒ 这几项的单位
 * **已经在数值里**了，调用方应传 `unit = null`，否则会重复拼单位。
 *
 * ⚠⚠ **单位映射的唯一实现**（审查修复：SPC-7-11，PRD `F-WEAR-36` ⑤
 * 「单位**只能取资源里那一份**」）：
 * ⇒ 能力侧（[HealthCapability.unitRes]）**委托**给本函数 ⇒ 两边不可能漂移。
 */
@StringRes
fun MetricClass.unitRes(): Int? = when (this) {
    MetricClass.HEART_RATE -> CoreR.string.wear_unit_bpm
    MetricClass.SPO2, MetricClass.BATTERY -> CoreR.string.wear_unit_percent
    MetricClass.TEMPERATURE -> CoreR.string.wear_unit_celsius
    MetricClass.PRESSURE -> CoreR.string.wear_unit_hpa
    MetricClass.STEPS -> CoreR.string.wear_unit_steps
    MetricClass.DISTANCE -> CoreR.string.wear_unit_meters
    MetricClass.CALORIES -> CoreR.string.wear_unit_kcal
    // ⚠ 血压单位是 **mmHg**（⚠ **不是** `%` —— 那是血氧的百分比）
    MetricClass.BLOOD_PRESSURE -> CoreR.string.wear_unit_mmhg
    MetricClass.STRESS,
    MetricClass.SLEEP,
    MetricClass.DEVICE_INFO,
    MetricClass.ALTITUDE,
    MetricClass.ASCENT,
    MetricClass.PACE,
    MetricClass.SPEED,
    -> null
}

/** 指标的图标（装饰性；信息由旁边的文字承担）。 */
fun MetricClass.metricIcon(): ImageVector = when (this) {
    MetricClass.HEART_RATE -> Icons.Filled.MonitorHeart
    MetricClass.SPO2 -> Icons.Filled.Air
    MetricClass.TEMPERATURE -> Icons.Filled.Thermostat
    MetricClass.STRESS -> Icons.Filled.SelfImprovement
    // ⚠ 血压用**实心心形**（与心率的「心 + 脉搏线」[MonitorHeart] 区分开 ⇒ 读屏能分辨）
    MetricClass.BLOOD_PRESSURE -> Icons.Filled.Favorite
    MetricClass.SLEEP -> Icons.Filled.Bedtime
    MetricClass.BATTERY -> Icons.Filled.BatteryFull
    MetricClass.DEVICE_INFO -> Icons.Filled.Info
    MetricClass.PRESSURE -> Icons.Filled.Air
    MetricClass.ALTITUDE -> Icons.Filled.Landscape
    MetricClass.ASCENT -> Icons.AutoMirrored.Filled.TrendingUp
    MetricClass.STEPS -> Icons.AutoMirrored.Filled.DirectionsWalk
    MetricClass.DISTANCE -> Icons.Filled.Straighten
    MetricClass.CALORIES -> Icons.Filled.LocalFireDepartment
    MetricClass.PACE -> Icons.Filled.Timer
    MetricClass.SPEED -> Icons.Filled.Speed
}

// ——— 数据来源 ————————————————————————————————————————————————————————————

/**
 * 手机传感器链的**通道标识**（= 仲裁层 `DataSourceId.channel` 的取值）。
 *
 * ⚠ 与仲裁层 `DataSourceRef.channel` 同口径（"barometer" / "step-counter" / "gps" …）。
 * ⚠⚠ **审查修复：SPC-7-15 —— 值不再在本文件里抄一遍**：
 *   **权威出处是 `core:wearable` 的 [PhoneHealthSources]**（源身份模型的所在地）
 *   ⇒ 这里**直接引用**它（`const val` ⇒ 编译期内联 ⇒ 运行期零依赖）
 *   ⇒ **值漂移不可能发生**（DEV §1.1 / D-37「一份口径」）。
 * ⚠ **设备侧**的通道不用这里 —— 用仲裁层的 `MetricClass.deviceChannel`（唯一出处）。
 */
object WearPhoneChannel {
    /** 手机气压计。 */
    const val BAROMETER: String = PhoneHealthSources.CHANNEL_BAROMETER

    /** 手机计步器。 */
    const val STEP_COUNTER: String = PhoneHealthSources.CHANNEL_STEP_COUNTER

    /** 手机 GPS。 */
    const val GPS: String = PhoneHealthSources.CHANNEL_GPS

    /**
     * 手机心率传感器（少数机型 / 第三方 App 链路）。
     *
     * ⚠ [PhoneHealthSources] **没有**这一条（手机心率链没有进仲裁）⇒
     *   这里**自成一档**（**不是**第二份拷贝 —— 它在对侧根本不存在）。
     */
    const val HEART_RATE: String = "heart-rate"

    /**
     * 手动录入（步数等由用户手填的量）。
     *
     * ⚠ 同上：手机侧**没有**「手动」这条传感器链 ⇒ 自成一档。
     * ⚠ **别**把它与 `core:location` 的 `StepWire.MANUAL`（行程 `stepSource` 列的值）混为一谈：
     *   那是**行程列**的 wire 值，这里是**来源通道**的 channel 段。
     */
    const val MANUAL: String = "manual"
}

/**
 * **海拔来源**（wire 枚举）→ 手机侧的**来源通道**。
 *
 * ## 为什么归口在这里（审查修复：STD-7-08 / STD-7-10）
 *
 * ⚠ 此前记录页**按「本机有没有气压计」猜**来源名（⇒ **来源名可能说谎**，违反 CONTRIBUTING §2.6
 *   「数据不编造」），记录详情页则**另抄一份** `"BAROMETER_FUSED"` 字面量（⇒ DEV §1.1）。
 * ⇒ 现在**一处口径**：两边都把**真实来源**（[AltitudeSource]）过这个函数 ⇒ 结果必然一致。
 *
 * | 海拔来源（wire） | 含义 | 手机侧通道 |
 * |---|---|---|
 * | [AltitudeSource.BAROMETER_FUSED] | 气压计 + GPS 融合 | 「本机气压计」 |
 * | [AltitudeSource.GPS_ONLY] | 纯 GPS 估算 | 「本机 GPS」 |
 * | [AltitudeSource.MANUAL_CALIBRATED] | GPS 基准 + **用户手动校准**的偏移 | 「本机 GPS」（基准是 GPS） |
 *
 * ⚠ **手动校准**这一档的基准**仍是 GPS**（校准只是加了一个偏移量）⇒ 通道记 GPS
 *   —— 与记录详情页（F-WEAR-25 落库的 `altitudeSource`）**同一口径**。
 */
fun altitudeSourceChannel(source: AltitudeSource): String = when (source) {
    AltitudeSource.BAROMETER_FUSED -> WearPhoneChannel.BAROMETER
    AltitudeSource.GPS_ONLY, AltitudeSource.MANUAL_CALIBRATED -> WearPhoneChannel.GPS
}

/**
 * **海拔来源的通道**（⚠ **可空** ⇒ 「来源未知」时**没有通道**）。
 *
 * ⚠⚠ **审查修复：STD-7-08** —— 海拔来源**由数据层如实发布**
 *   （`AltitudeFuser.source` ⇒ **标定完成前是 `null`** ⇒ PRD 4.4 降级链）
 *   ⇒ ⇒ 「还没标定」时**没有通道** ⇒ ⇒ 界面**不显示来源**（⚠ **不猜**）
 *   ⇒ ⇒ 猜一个（「本机有气压计 ⇒ 气压融合」）= **来源说谎**。
 */
fun altitudeSourceChannelOrNull(source: AltitudeSource?): String? =
    source?.let { altitudeSourceChannel(it) }

/**
 * 手机侧的**来源标识**（wire 串）。
 *
 * 走仲裁层的 [DataSourceId] 拼装（`KIND|vendorId|deviceId|channel`）⇒
 * 与落库 / 导出用的 `sourceId` **同一个口径**，UI 显示的名字能对上数据层存的那一列。
 *
 * ⚠ `vendorId` = [PhoneHealthSources.VENDOR_ID]（**权威出处**，不再抄一份）。
 */
fun wearPhoneSourceId(channel: String): String =
    DataSourceId(
        kind = SourceKind.PHONE_SENSOR,
        vendorId = PhoneHealthSources.VENDOR_ID,
        deviceId = null,
        channel = channel,
    ).wire

/**
 * **手机传感器链 → 本地化显示名**的唯一映射表。
 *
 * ⚠ 这一层**必须本地化**：来源名会显示给用户看，不能是硬编码的中文。
 */
@StringRes
private fun phoneChannelRes(channel: String?): Int? = when (channel) {
    WearPhoneChannel.BAROMETER -> CoreR.string.wear_source_phone_barometer
    WearPhoneChannel.STEP_COUNTER -> CoreR.string.wear_source_phone_step_counter
    WearPhoneChannel.GPS -> CoreR.string.wear_source_phone_gps
    WearPhoneChannel.HEART_RATE -> CoreR.string.wear_source_phone_heart_rate
    WearPhoneChannel.MANUAL -> CoreR.string.wear_source_manual
    else -> null
}

/**
 * **来源显示名**（已本地化）。
 *
 * 规则（PRD §6.11.6 ③「单项」粒度）：
 * 1. `sourceId` 是**手机传感器链**且通道已知 ⇒ 用**当前语言**的本地化名（"本机气压计"）；
 * 2. `sourceId` 是**融合（汇总）源** ⇒ 用**按融合方法分档**的本地化名
 *    （"汇总（中位数）" / "汇总（最大值）" / "汇总（最小值）"，见 [fusedSourceLabelRes]）；
 * 3. 否则用**来源名快照**（设备名 "HUAWEI WATCH GT 3 Pro" —— 设备自述名，**不翻译**，原样显示）；
 * 4. 都拿不到 ⇒ **null** ⇒ 界面**不显示来源那一行**。
 *
 * ⚠ **绝不返回「未知来源」这种断言**：拿不到来源就是拿不到，不是一句「来源未知」。
 * ⚠ 快照优先于「回头去查设备登记」—— 解绑 / 改名不影响已写入的数据（`F-WEAR-19`）。
 */
@Composable
fun wearSourceLabel(sourceId: String?, sourceName: String?): String? {
    val parsed = remember(sourceId) { DataSourceId.fromWire(sourceId) }
    if (parsed != null && parsed.kind == SourceKind.PHONE_SENSOR) {
        val res = phoneChannelRes(parsed.channel)
        if (res != null) return stringResource(res)
    }
    // ⚠⚠ **融合源**（多源融合 ⇒ PRD `F-WEAR-44` ⑫④）分支**必须在 `sourceName` 兜底之前**：
    //   融合行的 `sourceName` 快照是 **null**（融合源的 `displayName` 留空
    //   ⇒ `toSampleSource()` 把它归一成 null）⇒ 放错位置就**显示不出「汇总（…）」**。
    //   ⚠ 判据只有两条：`kind == FUSED` + wire 的**第 4 段**（= 融合方法名）
    //   ⇒ 方法名**用仲裁层的常量**（`FusedSource.*_CHANNEL`），UI 侧**不抄字符串**
    //   ⇒ 抄不错、也不会两边对不上。
    if (parsed != null && parsed.kind == SourceKind.FUSED) {
        return stringResource(fusedSourceLabelRes(parsed.channel))
    }
    return sourceName?.takeIf { it.isNotBlank() }
}

/**
 * **融合（汇总）源 → 本地化显示名**（按**融合方法**分档）。
 *
 * | 融合方法（wire 第 4 段） | 显示名 |
 * |---|---|
 * | `median` | 汇总（中位数） |
 * | `max` | 汇总（最大值） |
 * | `min` | 汇总（最小值） |
 * | **不认识的方法** | 汇总（**兜底**，不许崩、不许显示空） |
 *
 * ⚠ **未知方法退到「汇总」这一档**：融合源的身份只由 `kind` + 方法名决定
 *   ⇒ 老版本 / 未来版本写了新方法名时，这里**必须**给出**一个说得过去的名字**
 *   （而不是抛异常、也不是空串 ⇒ 空串会让界面那一行**什么都不显示**）。
 */
@StringRes
fun fusedSourceLabelRes(channel: String?): Int = when (channel) {
    FusedSource.MEDIAN_CHANNEL -> CoreR.string.wear_source_fused_median
    FusedSource.MAX_CHANNEL -> CoreR.string.wear_source_fused_max
    FusedSource.MIN_CHANNEL -> CoreR.string.wear_source_fused_min
    else -> CoreR.string.wear_source_fused
}
