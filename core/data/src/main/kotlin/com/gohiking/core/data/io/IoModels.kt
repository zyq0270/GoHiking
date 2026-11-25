package com.gohiking.core.data.io

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * 导出/导入 JSON DTO（PRD 7.3 / 7.4）。
 * 兼容约定（F-IO-50/51）：全部字段可选 + 默认值 + ignoreUnknownKeys，
 * 枚举一律存协议原文（String），解析端未知值降级不崩溃（F-IO-55）。
 */
@Serializable
data class GeneratorInfo(
    val app: String = "GoHiking",
    val packageName: String? = null,
    val versionName: String? = null,
    val versionCode: Int? = null,
)

@Serializable
data class TripStatsJson(
    val durationSec: Long = 0,
    val movingDurationSec: Long? = null,
    val pausedDurationSec: Long? = null,
    val distanceM: Double = 0.0,
    val totalAscentM: Double = 0.0,
    val totalDescentM: Double = 0.0,
    val maxAltitudeM: Double? = null,
    val minAltitudeM: Double? = null,
    val avgSpeedMps: Double? = null,
    val maxSpeedMps: Double? = null,
    val avgPaceSecPerKm: Long? = null,
    val steps: Int = -1, // 不可用哨兵 -1（PRD 7.3 空值约定）
    val caloriesKcal: Double? = null,
)

/** 记录级去/返段汇总（trip.legs，注意与 plannedRoute.legs 数组是两回事） */
@Serializable
data class TripLegJson(
    val startTime: String? = null,
    val endTime: String? = null,
    val distanceM: Double? = null,
    val ascentM: Double? = null,
    val descentM: Double? = null,
    val durationSec: Long? = null,
)

/** trip.legs 对象（outbound / return 两个键） */
@Serializable
data class TripLegsJson(
    val outbound: TripLegJson? = null,
    @kotlinx.serialization.SerialName("return") val returnLeg: TripLegJson? = null,
)

@Serializable
data class SegmentJson(
    val index: Int = 0,
    val startTime: String? = null,
    val endTime: String? = null,
    val distanceM: Double? = null,
    val pointCount: Int? = null,
)

/** 轨迹点紧凑数组编码（PRD 7.3）；values 每行与 fields 一一对应，允许 null */
@Serializable
data class TrackPointsJson(
    val encoding: String = "array",
    val fields: List<String> = DEFAULT_FIELDS,
    val values: List<List<JsonElement?>> = emptyList(),
) {
    companion object {
        /** PRD 7.3 固定字段顺序（F-IO-08 之外的距离为写入时重算，不导出） */
        val DEFAULT_FIELDS = listOf(
            "seq", "segmentIndex", "timestamp", "lat", "lng", "alt",
            "accuracy", "speedMps", "bearing", "quality",
        )
    }
}

@Serializable
data class MarkerJson(
    val id: String? = null,
    val type: String = "MANUAL",
    val sequence: Int = 0,
    val timestamp: Long = 0,
    val lat: Double? = null,
    val lng: Double? = null,
    val altitudeM: Double? = null,
    val label: String? = null, // 人读展示快照；解析端忽略（MANUAL 除外：用户输入原文）
    val note: String? = null,
    val extra: JsonObject? = null,
)

@Serializable
data class AlertSettingsJson(
    val enabled: Boolean = true,
    val voiceEnabled: Boolean = true,
    val distanceAlertEnabled: Boolean = true,
    val distanceIntervalM: Int = 100,
    val altitudeAlertEnabled: Boolean = true,
    val altitudeIntervalM: Int = 100,
)

@Serializable
data class PlannedLegJson(
    val legType: String = "OUTBOUND",
    val distanceM: Double? = null,
    val ascentM: Double? = null,
    val descentM: Double? = null,
    val estimatedMin: Int? = null,
    val difficulty: String? = null,
    val waypoints: List<WaypointJson> = emptyList(),
    val polyline: List<List<Double>> = emptyList(),
)

@Serializable
data class WaypointJson(
    val order: Int = 0,
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val name: String? = null,
    val source: String? = null,
)

@Serializable
data class PlannedRouteJson(
    val id: String? = null,
    val name: String? = null,
    val note: String? = null,
    val source: String? = null,
    val createdAt: Long? = null,
    val totalDistanceM: Double? = null,
    val totalAscentM: Double? = null,
    val totalDescentM: Double? = null,
    val legs: List<PlannedLegJson> = emptyList(),
)

@Serializable
data class MediaJson(
    val id: String? = null,
    val type: String = "IMAGE",
    val timestamp: Long = 0,
    val lat: Double? = null,
    val lng: Double? = null,
    val fileName: String? = null,
    val uri: String? = null,
    val note: String? = null,
    val durationMs: Long? = null,
)

/**
 * 盲步信息（盲步 F-BLIND-16）。
 *
 * 独立段而非往 trip 里塞 6 列：trip 是所有记录的公共表，盲步字段只对一部分记录有意义。
 * 坐标随 `trip.crs` 一起转换（导出 WGS-84 时逐点转换，导入时转回 GCJ-02）。
 */
@Serializable
data class BlindWalkJson(
    val targetLat: Double? = null,
    val targetLng: Double? = null,
    val targetLabel: String? = null,
    val targetKind: String? = null, // POI / REVERSE_GEOCODE / COORDINATE
    val startLat: Double? = null,
    val startLng: Double? = null,
    val plannedDistM: Double? = null,
    val plannedPathM: Double? = null, // 路径规划失败时为 null（绝不写 0）
    val seed: Long? = null,
    val mode: String? = null, // WALK / BIKE
    val createdAt: Long? = null,
    val revealedAt: Long? = null, // null = 未揭晓
)

/**
 * 健康数据段（可穿戴健康设备落到「运动记录」；DEV §9.3 D-78 / PRD 7.3）。
 *
 * 独立段而非往 trip 里塞列：健康数据只对「戴设备记录的行程」有意义，老备份里根本没有这一段
 * ⇒ [TripJson.health] 可空；**没有健康数据时整段为 null，不输出空数组**。
 */
@Serializable
data class HealthJson(
    val schema: String = SCHEMA,
    /** 数据来源设备名（可空：设备已解绑/改名）；仅展示用，不做设备标识 */
    val deviceName: String? = null,
    val samples: List<HealthSampleJson> = emptyList(),
) {
    companion object {
        const val SCHEMA = "gohiking.health"
    }
}

/**
 * 一条健康采样点。
 *
 * - [capability]：wire 值（HEART_RATE / SPO2…），枚举即协议，未知值原样保留（解析端不崩）；
 * - [t]：**设备时间轴**（已同步，epoch 毫秒）—— 与坐标系无关，原样搬运；
 * - [v]：数值（非空：设备没上报的样本不进库）。
 * - [sourceId] ⭐ **数据来源的稳定标识**（PRD F-WEAR-25）：**可选** ⇒ 老备份没有这一项也能导入
 *   （导入时填 "unknown"）；值 = 仲裁层 `DataSourceId` 的 wire 串（不含 MAC / 序列号）。
 * - [sourceName] ⭐ **来源显示名的快照**（可空）：写样本那一刻的名字；解绑 / 改名不影响历史（F-WEAR-19）。
 *
 * ## ⚠ 窗口五列（审查修复：SPC-6-03 —— PRD `F-WEAR-42` ③）
 *
 * ⚠ **导出必须带窗口口径** —— 「导出（`HealthJson` 段）与记录详情统计**同一口径**（都读聚合行）」
 *   ⇒ ⇒ 导出丢了窗口列 ⇒ 导入还原出来的行**全是原始行** ⇒ 往返一次就把口径改了。
 *
 * - [windowStartMs] / [windowEndMs]：窗口起止（epoch 毫秒）；**成对**才有意义；
 * - [minValue] / [maxValue]：窗口内最高 / 最低（**仅均值窗口有意义**，其它为 null）；
 * - [sampleCount]：窗口内参与聚合的样本条数。
 *
 * ⚠ **兼容老导出文件**：老文件**没有**这几列 ⇒ 全部为 null ⇒
 *   导入时**按原始行处理**（窗口列为空）⇒ **绝不静默编造窗口值**
 *   （PRD `F-WEAR-42` ⑤：窗口列非空 = 这一行是聚合行；空 = 原始行）。
 */
@Serializable
data class HealthSampleJson(
    val capability: String,
    val t: Long,
    val v: Double,
    /** 数据来源的稳定标识（可选 ⇒ 老备份没它也能导入，缺省填 "unknown"） */
    val sourceId: String? = null,
    /** 数据来源显示名的快照（可空） */
    val sourceName: String? = null,
    /** 聚合窗口起点（epoch 毫秒）；null = 原始行（老备份没有这一列） */
    val windowStartMs: Long? = null,
    /** 聚合窗口终点（epoch 毫秒）；null = 原始行（老备份没有这一列） */
    val windowEndMs: Long? = null,
    /** 窗口内最低值（仅均值窗口有意义）；null = 原始行 / 不适用 */
    val minValue: Double? = null,
    /** 窗口内最高值（仅均值窗口有意义）；null = 原始行 / 不适用 */
    val maxValue: Double? = null,
    /** 窗口内参与聚合的样本条数；null = 原始行（老备份没有这一列） */
    val sampleCount: Int? = null,
)

/** splits 为计算型字段透传（F-IO-09 默认全含；导入不落库，冻结决策 14） */
@Serializable
data class TripJson(
    val id: String,
    val name: String = "",
    val note: String? = null,
    val crs: String? = null, // 缺失按 WGS-84 处理（PRD 7.5）
    val crsNote: String? = null,
    val altitudeSource: String? = null,
    val altitudeSourceNote: String? = null,
    val stepSource: String? = null,
    val stepSourceNote: String? = null,
    val startTime: String? = null,
    val endTime: String? = null,
    val status: String? = null,
    val hasBarometer: Boolean? = null,
    val walkType: String? = null, // NORMAL / BLIND（盲步 F-BLIND-18）
    val stats: TripStatsJson? = null,
    val legs: TripLegsJson? = null,
    val segments: List<SegmentJson> = emptyList(),
    val trackPoints: TrackPointsJson? = null,
    val markers: List<MarkerJson> = emptyList(),
    val alertSettings: AlertSettingsJson? = null,
    val plannedRoute: PlannedRouteJson? = null,
    val blindWalk: BlindWalkJson? = null,
    /** 健康数据段（可穿戴健康设备落到运动记录；D-78）；老备份没有这一段 ⇒ null */
    val health: HealthJson? = null,
    val media: List<MediaJson> = emptyList(),
    val splits: JsonElement? = null,
)

/** gohiking.trip 单条记录信封（PRD 7.3） */
@Serializable
data class TripEnvelope(
    val schema: String = SCHEMA,
    val schemaVersion: String = SUPPORTED_VERSION,
    val exportedAt: String? = null,
    val generator: GeneratorInfo? = null,
    val trip: TripJson,
) {
    companion object {
        const val SCHEMA = "gohiking.trip"
        const val SUPPORTED_VERSION = "1.0"
        const val SUPPORTED_MAJOR = 1
    }
}

/** gohiking.planned_route 计划线路信封（PRD 7.3 末尾） */
@Serializable
data class PlannedRouteEnvelope(
    val schema: String = SCHEMA,
    val schemaVersion: String = SUPPORTED_VERSION,
    val exportedAt: String? = null,
    val generator: GeneratorInfo? = null,
    val crs: String? = null,
    val plannedRoute: PlannedRouteJson,
) {
    companion object {
        const val SCHEMA = "gohiking.planned_route"
        const val SUPPORTED_VERSION = "1.0"
    }
}

@Serializable
data class BackupCounts(
    val trips: Int = 0,
    val plannedRoutes: Int = 0,
    val mediaFiles: Int = 0,
    /** 备份里携带的健康样本条数（可穿戴健康设备落到运动记录；D-78） */
    val healthSamples: Int = 0,
)

@Serializable
data class BackupOptions(
    val containsMedia: Boolean = false,
    val settingsIncluded: Boolean = true,
    val checksumsIncluded: Boolean = true,
)

/** gohiking.backup manifest（PRD 7.4） */
@Serializable
data class BackupManifest(
    val schema: String = SCHEMA,
    val schemaVersion: String = SUPPORTED_VERSION,
    val exportedAt: String? = null,
    val generator: GeneratorInfo? = null,
    val crs: String? = null,
    val counts: BackupCounts = BackupCounts(),
    val options: BackupOptions = BackupOptions(),
    val checksumAlgorithm: String? = null,
    val checksums: Map<String, String> = emptyMap(),
) {
    companion object {
        const val SCHEMA = "gohiking.backup"
        const val SUPPORTED_VERSION = "1.0"
    }
}

/** 解析后的单个导入文件 */
sealed interface ParsedFile {
    val name: String

    data class TripFile(override val name: String, val envelope: TripEnvelope) : ParsedFile
    data class RouteFile(override val name: String, val envelope: PlannedRouteEnvelope) : ParsedFile

    /** 不符合 schema 或版本不兼容；reason 面向结果报告（F-IO-34） */
    data class Invalid(
        override val name: String,
        val code: ImportReasonCode,
        val arg: String? = null,
    ) : ParsedFile
}

/** 冲突策略（F-IO-27/40~43）；默认跳过（F-IO-42） */
enum class ConflictPolicy { SKIP, OVERWRITE, DUPLICATE, ASK }

/** 逐条事务导入的数据包 */
data class TripBundle(
    val trip: com.gohiking.core.database.entity.TripEntity,
    val points: List<com.gohiking.core.database.entity.TrackPointEntity>,
    val markers: List<com.gohiking.core.database.entity.MarkerEntity>,
    val media: List<com.gohiking.core.database.entity.MediaRefEntity>,
    /** 盲步信息（盲步 F-BLIND-16）；普通记录为 null */
    val blindWalk: com.gohiking.core.database.entity.BlindWalkEntity? = null,
    /** 健康样本（可穿戴健康设备落到运动记录；D-78）；没有健康数据的记录为空 */
    val health: List<com.gohiking.core.database.entity.HealthSampleEntity> = emptyList(),
    /**
     * **内嵌在 trip 里的计划线路**（单文件导出的形状，PRD 7.3）。
     *
     * ⚠ 审查修复：原实现只把 `plannedRoute.id` 写进 `trip.plannedRouteId`，**从不落库这条线路**
     *   ⇒ 导入后是一个指向**不存在行**的悬空 id（`planned_route` 无硬外键 ⇒ 不报错）
     *   ⇒ 详情页「关联线路」区块静默消失，用户以为线路没被导出。
     * ⇒ 现在随 trip **同事务**写入（见 `RoomImportSink.putTrip`）。
     */
    val plannedRoute: PlannedRouteBundle? = null,
)

data class PlannedRouteBundle(
    val route: com.gohiking.core.database.entity.PlannedRouteEntity,
    val legs: List<com.gohiking.core.database.entity.PlannedLegEntity>,
    val waypoints: List<com.gohiking.core.database.entity.PlannedWaypointEntity>,
)
