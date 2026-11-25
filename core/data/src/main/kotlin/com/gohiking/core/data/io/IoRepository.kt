package com.gohiking.core.data.io

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.gohiking.core.data.repository.TripRepository
import com.gohiking.core.data.stats.GainSplit
import com.gohiking.core.data.stats.KmSplit
import com.gohiking.core.database.GhDatabase
import com.gohiking.core.datastore.SettingsRepository
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * IO 门面（M3-D2）：组装导出数据 / 解析导入文件 / 执行导入。
 * OutputStream / InputStream 由 UI 层（SAF）提供，本类不持有 ContentResolver；
 * 纯组装与执行，均挂 Dispatchers.IO。
 */
@Singleton
class IoRepository @Inject constructor(
    private val db: GhDatabase,
    private val tripRepository: TripRepository,
    private val settingsRepository: SettingsRepository,
) {

    /** 导出全部 FINISHED 记录（F-IO-02），逐条回调（不整包进内存）；onTotal 先行报告总数（进度条用） */
    suspend fun exportAllTrips(
        crs: String,
        generator: GeneratorInfo?,
        onTotal: (Int) -> Unit = {},
        writeOne: suspend (fileName: String, content: suspend (OutputStream) -> Unit) -> Unit,
    ): Int = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val trips = db.tripDao().finishedAll()
        onTotal(trips.size)
        for (trip in trips) {
            val fileName = FileNamer.tripFileName(trip.name, trip.startTime)
            writeOne(fileName) { out -> writeTripJson(trip.id, crs, generator, out) }
        }
        trips.size
    }

    /** 计划线路单文件导出（F-PLAN-43）：gohiking.planned_route 信封；流不关闭 */
    suspend fun writePlannedRoute(
        routeId: String,
        crs: String,
        generator: GeneratorInfo?,
        output: OutputStream,
    ): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val withLegs = db.plannedRouteDao().withLegs(routeId) ?: return@withContext false
        val waypoints = if (withLegs.legs.isEmpty()) {
            emptyList()
        } else {
            db.plannedRouteDao().waypointsOfLegs(withLegs.legs.map { it.id })
        }
        val envelope = TripJsonExporter.exportPlannedRoute(
            route = withLegs.route,
            legs = withLegs.legs,
            waypoints = waypoints,
            crs = crs,
            generator = generator,
        )
        output.buffered().use {
            it.write(IoCodecs.json.encodeToString(PlannedRouteEnvelope.serializer(),
                envelope).toByteArray(Charsets.UTF_8))
        }
        true
    }

    /** 导出坐标系取当前设置（GPX 不受此设置影响，冻结决策 15） */
    suspend fun currentExportCrs(): String =
        settingsRepository.settings.first().ioExportCrs

    /** 单条记录 JSON 写入（F-IO-01/08）；流不关闭（调用方管理） */
    suspend fun writeTripJson(
        tripId: String,
        crs: String,
        generator: GeneratorInfo?,
        output: OutputStream,
    ): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val envelope = tripEnvelope(tripId, crs, generator) ?: return@withContext false
        output.buffered().use {
            it.write(IoCodecs.json.encodeToString(TripEnvelope.serializer(), envelope).toByteArray(Charsets.UTF_8))
        }
        true
    }

    /** GPX 互操作导出（F-IO-04）：文件名 + 文本内容；label 由调用方本地化 */
    suspend fun gpxContent(
        tripId: String,
        labelOf: (com.gohiking.core.database.entity.MarkerEntity) -> String,
    ): Pair<String, String>? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val trip = db.tripDao().byId(tripId) ?: return@withContext null
        val points = db.trackPointDao().allOf(tripId)
        val markers = db.markerDao().allOf(tripId)
        FileNamer.gpxFileName(trip.name, trip.startTime) to GpxExporter.export(trip, points, markers, labelOf)
    }

    /**
     * F-IO-04 真正接线：把单条记录 GPX 1.1 文本写入 [output]（流不关闭由调用方管）。
     * 复用 [gpxContent]：恒 WGS-84、每 segment 一个 trkseg、不写自定义 extensions。
     * 标记 <name> 默认用 label（用户输入原文）或 type 枚举原文，均非硬编码 UI 文案；
     * 需要本地化展示名的调用方可直接调 [gpxContent] 传自定义 labelOf。
     */
    suspend fun writeTripGpx(
        tripId: String,
        output: OutputStream,
    ): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val gpx: Pair<String, String>? = gpxContent(tripId) { m -> m.label ?: m.type }
        if (gpx == null) return@withContext false
        output.buffered().use { it.write(gpx.second.toByteArray(Charsets.UTF_8)) }
        true
    }

    /**
     * F-IO 批量导出所选记录：复用单条 JSON 格式（TripEnvelope.serializer），逐条交给 [emit]。
     * [ids] 为空时返回 0、不触发 emit、不抛异常。onTotal 先行报告总数。
     * 编排核心见顶层 [emitTripBatch]（与 Room 解耦，便于 JVM 单测）。
     */
    suspend fun exportSelectedTrips(
        ids: Set<String>,
        crs: String,
        generator: GeneratorInfo?,
        onTotal: (Int) -> Unit = {},
        emit: suspend (String, (OutputStream) -> Unit) -> Unit,
    ): Int = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emitTripBatch(emptyList(), onTotal, emit)
        val selected = db.tripDao().finishedAll().filter { it.id in ids }
        val items = selected.mapNotNull { trip ->
            tripEnvelope(trip.id, crs, generator)?.let { envelope ->
                FileNamer.tripFileName(trip.name, trip.startTime) to
                    IoCodecs.json.encodeToString(TripEnvelope.serializer(), envelope).toByteArray(Charsets.UTF_8)
            }
        }
        emitTripBatch(items, onTotal, emit)
    }

    /**
     * 全量备份 ZIP（F-IO-03）；v1 顺序组装（条目逐个写入，manifest 最后）。
     * [includeMedia] 开启（F-IO-10）时把 media_ref 指向的原文件内容以 `media/<id>.<ext>`
     * 写入包，manifest 登记条目清单（checksums key + counts.mediaFiles + options.containsMedia）。
     * [openMedia] 由接线层用 ContentResolver 提供（本类不持有 Context）；返回 null 表示原 URI
     * 已不可用，导出侧跳过该条目但 JSON 里的 media[].uri 引用照常保留（不崩溃）。
     * 默认 [includeMedia]=false 时走原有 [BackupBuilder.build] 路径，字节与历史完全一致。
     */
    suspend fun writeBackup(
        crs: String,
        includeSettings: Boolean,
        generator: GeneratorInfo?,
        readme: String,
        output: OutputStream,
        includeMedia: Boolean = false,
        openMedia: (String) -> InputStream? = { null },
    ): Int = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val trips = db.tripDao().finishedAll().mapNotNull { tripEnvelope(it.id, crs, generator) }
        val routes = db.plannedRouteDao().allWithLegs()
        val routeEnvelopes = routes.map { (route, legs) ->
            val waypoints = if (legs.isEmpty()) {
                emptyList()
            } else {
                db.plannedRouteDao().waypointsOfLegs(legs.map { it.id })
            }
            TripJsonExporter.exportPlannedRoute(route, legs, waypoints, crs = crs, generator = generator)
        }
        val settingsJson = if (includeSettings) {
            IoCodecs.json.encodeToString(
                JsonObject.serializer(),
                SettingsBackupMapper.toJson(settingsRepository.settings.first()),
            )
        } else {
            null
        }
        if (includeMedia) {
            val mediaEntries = trips
                .flatMap { t -> db.mediaDao().refsOf(t.trip.id) }
                .mapNotNull { ref ->
                    val ext = BackupBuilder.mediaExtension(ref.fileName, ref.uri, ref.mediaType)
                    val entryName = BackupBuilder.mediaEntryName(ref.id, ext) ?: return@mapNotNull null
                    BackupBuilder.MediaEntry(
                        entryName = entryName,
                        sizeBytes = ref.sizeBytes,
                        open = { openMedia(ref.uri) },
                    )
                }
            ZipOutputStream(output.buffered()).use { zip ->
                BackupBuilder.writeWithMedia(
                    zip = zip,
                    trips = trips,
                    routes = routeEnvelopes,
                    settingsJson = settingsJson,
                    includeChecksums = settingsRepository.settings.first().ioBackupIncludeChecksum,
                    crs = crs,
                    generator = generator,
                    exportedAtMs = System.currentTimeMillis(),
                    readme = readme,
                    media = mediaEntries,
                )
            }
        } else {
            val result = BackupBuilder.build(
                trips = trips,
                routes = routeEnvelopes,
                settingsJson = settingsJson,
                includeChecksums = settingsRepository.settings.first().ioBackupIncludeChecksum,
                crs = crs,
                generator = generator,
                readme = readme,
            )
            output.buffered().use { it.write(result.bytes) }
        }
        trips.size
    }

    /** 解析导入来源（F-IO-20/21/22）：JSON 单文件与 ZIP 备份包共用解析器；字节由调用方读好（SAF 流即时关闭） */
    suspend fun parseImportSources(sources: List<Pair<String, ByteArray>>): ImportSources =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            parseSourcesBlocking(sources)
        }

    /**
     * F-IO-23 从其他 App 分享导入：把 Intent.EXTRA_STREAM / clipData 的 content [Uri] 读成
     * 与 [parseImportSources] 相同的 [ImportSources]（含 displayName、字节数、体积合计），
     * 随后直接复用现有 preview / 冲突策略 / 事务化导入。
     * 单个 Uri 读失败（无权限、文件不存在、超限、query 失败）落成 Invalid 而非抛异常：
     * 原因码走现有 [ImportReasonCode.PARSE_FAILED]（UI 按 imp_parse_failed 本地化），不崩溃。
     */
    suspend fun parseSharedUris(resolver: ContentResolver, uris: List<Uri>): ImportSources =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            parseSharedPayloads(uris.map { uri -> readSharedUri(resolver, uri) })
        }

    private fun readSharedUri(resolver: ContentResolver, uri: Uri): SharedPayload {
        val displayName = querySharedName(resolver, uri)
        return try {
            val stream = resolver.openInputStream(uri)
                ?: return SharedPayload.Failed(displayName, "openInputStream unavailable")
            val bytes = stream.use { readSharedBytes(it) }
            SharedPayload.Ok(displayName, bytes)
        } catch (t: Throwable) {
            SharedPayload.Failed(displayName, t.message ?: t::class.java.simpleName)
        }
    }

    /** 流式读取并限上界（不把超大分享文件整块读进内存） */
    private fun readSharedBytes(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (total + n > MAX_SHARED_FILE_BYTES) {
                throw IOException("shared file exceeds $MAX_SHARED_FILE_BYTES bytes")
            }
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    /** displayName 优先取 OpenableColumns，失败时按 MIME 兜底出带扩展名的名字 */
    private fun querySharedName(resolver: ContentResolver, uri: Uri): String = try {
        resolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        } ?: fallbackSharedName(resolver, uri)
    } catch (t: Throwable) {
        fallbackSharedName(resolver, uri)
    }

    private fun fallbackSharedName(resolver: ContentResolver, uri: Uri): String {
        val ext = try {
            when (val mime = resolver.getType(uri)) {
                null -> "bin"
                else -> when {
                    mime.contains("zip") || mime.contains("octet-stream") -> "zip"
                    mime.contains("json") -> "json"
                    else -> "bin"
                }
            }
        } catch (t: Throwable) {
            "bin"
        }
        return "shared_${uri.lastPathSegment?.hashCode() ?: 0}.$ext"
    }

    /**
     * F-IO-10 导入侧编排：从导入来源（ZIP 字节）把 `media/` 条目流式解到 [destDir]
     * （App 私有目录，接线层传 context.filesDir 子目录），产出 mediaId → file URI 映射，
     * 供 [executeImport] 的 [restoredMedia] 重建引用。单包失败不影响其它包（best-effort）。
     */
    suspend fun restoreMedia(
        sources: List<Pair<String, ByteArray>>,
        destDir: File,
    ): Map<String, String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val restored = mutableMapOf<String, String>()
        for ((name, bytes) in sources) {
            if (!name.endsWith(".zip", ignoreCase = true)) continue
            try {
                restored.putAll(extractVerifiedMedia(bytes, destDir))
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                // 媒体还原是 best-effort：失败时引用仍保留（见 ImportEngine 的 uri 兜底），不崩溃
            }
        }
        restored
    }

    /**
     * @param totalBytes 实际读入的字节数（`sources` 各 ByteArray 之和），F-IO-64 超限判定用
     */
    data class ImportSources(
        val files: List<ParsedFile>,
        val warnings: List<ImportWarning>,
        val totalBytes: Long = 0L,
    )

    /** 导入预览（F-IO-24 + F-IO-64 体积提示） */
    suspend fun preview(
        files: List<ParsedFile>,
        totalBytes: Long = 0L,
    ): ImportEngine.ImportPreview =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            ImportEngine(RoomImportSink(db)).preview(files, totalBytes)
        }

    /**
     * 执行导入（F-IO-27~31）：策略与逐条决策由 UI 传入。
     * [restoredMedia]（F-IO-10）= mediaId → 落地文件 URI；命中则改写 media_ref.uri，
     * 未命中保留原引用不崩溃。带默认值，默认路径（不含媒体）与历史完全一致。
     * [onProgress] 保持为最后一个参数，兼容 `executeImport(...) { done, total -> }` 尾 lambda 调用。
     */
    suspend fun executeImport(
        files: List<ParsedFile>,
        policy: ConflictPolicy,
        decisions: Map<String, ConflictPolicy> = emptyMap(),
        restoredMedia: Map<String, String> = emptyMap(),
        onProgress: suspend (Int, Int) -> Unit = { _, _ -> },
    ): ImportEngine.ImportReport = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        ImportEngine(RoomImportSink(db)).execute(files, policy, decisions, restoredMedia, onProgress)
    }

    // ---- 内部组装 ----

    private suspend fun tripEnvelope(
        tripId: String,
        crs: String,
        generator: GeneratorInfo?,
    ): TripEnvelope? {
        val trip = db.tripDao().byId(tripId) ?: return null
        val points = db.trackPointDao().allOf(tripId)
        val markers = db.markerDao().allOf(tripId)
        val media = db.mediaDao().refsOf(tripId)
        val withLegs = trip.plannedRouteId?.let { db.plannedRouteDao().withLegs(it) }
        val waypoints = withLegs?.legs?.takeIf { it.isNotEmpty() }
            ?.let { db.plannedRouteDao().waypointsOfLegs(it.map { l -> l.id }) }
            ?: emptyList()
        val settings = settingsRepository.settings.first()
        return TripJsonExporter.export(
            trip = trip,
            points = points,
            markers = markers,
            media = media,
            crs = crs,
            plannedRoute = withLegs?.route,
            plannedLegs = withLegs?.legs ?: emptyList(),
            plannedWaypoints = waypoints,
            alertSettings = AlertSettingsJson(
                enabled = settings.alertMasterEnabled,
                voiceEnabled = settings.alertVoiceEnabled,
                distanceAlertEnabled = settings.alertDistanceEnabled,
                distanceIntervalM = settings.alertDistanceIntervalM,
                altitudeAlertEnabled = settings.alertAltitudeEnabled,
                altitudeIntervalM = settings.alertAltitudeIntervalM,
            ),
            splits = splitsJson(tripId, trip.hasBarometer),
            generator = generator,
            // 盲步信息（盲步 F-BLIND-16）：普通记录为 null
            blindWalk = db.blindWalkDao().byTripId(tripId),
            // 健康样本（可穿戴健康设备落到运动记录；D-78）：没有样本时整段为 null
            // ⚠ 审查修复：导出只取**窗口行**（与统计同一口径；PRD F-WEAR-42 ③）。
            //   用 byTripId 会把 v9 之前残留的原始行一起导出 ⇒ 往返一次就多一份脏数据。
            health = db.healthSampleDao().windowsOfTrip(tripId).takeIf { it.isNotEmpty() },
        )
    }

    /** splits 计算后映射（F-IO-09 默认全含；splits 不落库，按需计算，DEV 决策 14） */
    private suspend fun splitsJson(tripId: String, hasBarometer: Boolean): JsonObject = buildJsonObject {
        val km: List<KmSplit> = tripRepository.kmSplits(tripId)
        put("byKilometer", JsonArray(km.map { s ->
            buildJsonObject {
                put("index", s.index)
                put("distanceM", s.distanceM)
                put("durationSec", s.movingSec)
                s.paceSecPerKm?.let { put("paceSecPerKm", it) }
            }
        }))
        val threshold = if (hasBarometer) 3.0 else 10.0
        val gain: List<GainSplit> = tripRepository.gainSplits(tripId)
        put("byAltitudeGain", JsonArray(gain.map { s ->
            buildJsonObject {
                put("index", s.index)
                put("gainM", s.gainM)
                put("distanceM", s.distanceM)
                put("durationSec", s.movingSec)
                s.paceSecPerKm?.let { put("paceSecPerKm", it) }
            }
        }))
        // threshold 记录在侧（gainSplits 内部阈值），便于下游复算
        put("ascentThresholdM", threshold)
    }
}

/** 单个分享 Uri 的读取大小上限（防止把超大文件整块读进内存） */
internal const val MAX_SHARED_FILE_BYTES: Int = 256 * 1024 * 1024

/** 单个分享 Uri 的读取结果（与 Android ContentResolver 解耦，便于 JVM 单测错误兜底）。 */
internal sealed interface SharedPayload {
    val displayName: String
    data class Ok(override val displayName: String, val bytes: ByteArray) : SharedPayload
    data class Failed(override val displayName: String, val reason: String) : SharedPayload
}

/**
 * F-IO-23：把分享读取结果规整成与 [IoRepository.parseImportSources] 完全相同的
 * [IoRepository.ImportSources]（含 displayName、totalBytes 体积合计），随后直接复用
 * 现有 preview / 冲突策略 / 事务化导入。读失败的 Uri 落成 Invalid（现有
 * [ImportReasonCode.PARSE_FAILED] 机制，UI 按 imp_parse_failed 本地化），不崩溃、不中断其它文件。
 */
internal fun parseSharedPayloads(payloads: List<SharedPayload>): IoRepository.ImportSources {
    val ok = mutableListOf<Pair<String, ByteArray>>()
    val invalid = mutableListOf<ParsedFile>()
    for (p in payloads) {
        when (p) {
            is SharedPayload.Ok -> ok += p.displayName to p.bytes
            is SharedPayload.Failed -> invalid += ParsedFile.Invalid(
                p.displayName,
                ImportReasonCode.PARSE_FAILED,
                arg = p.reason,
            )
        }
    }
    val base = parseSourcesBlocking(ok)
    return base.copy(files = base.files + invalid)
}

/** F-IO 批量导出编排核心（与 Room 解耦，供 JVM 单测计数 / 空集合 / 写出字节）。 */
internal suspend fun emitTripBatch(
    items: List<Pair<String, ByteArray>>,
    onTotal: (Int) -> Unit,
    emit: suspend (String, (OutputStream) -> Unit) -> Unit,
): Int {
    if (items.isEmpty()) {
        onTotal(0)
        return 0
    }
    onTotal(items.size)
    for ((name, bytes) in items) {
        emit(name) { out -> out.buffered().use { it.write(bytes) } }
    }
    return items.size
}

internal fun extractVerifiedMedia(zipBytes: ByteArray, destDir: File): Map<String, String> {
    val contents = BackupReader.read(ByteArrayInputStream(zipBytes))
    if (contents.fatalReason != null) return emptyMap()
    return BackupBuilder.extractMedia(ByteArrayInputStream(zipBytes), destDir)
}

/** [IoRepository.parseImportSources] 与 [parseSharedPayloads] 共用的同步解析核心。 */
private fun parseSourcesBlocking(sources: List<Pair<String, ByteArray>>): IoRepository.ImportSources {
    val files = mutableListOf<ParsedFile>()
    val warnings = mutableListOf<ImportWarning>()
    for ((name, bytes) in sources) {
        if (name.endsWith(".zip", ignoreCase = true)) {
            val contents = BackupReader.read(ByteArrayInputStream(bytes))
            if (contents.fatalReason != null) {
                files += ParsedFile.Invalid(name, contents.fatalReason)
            } else {
                files += contents.trips
                files += contents.routes
                files += contents.invalid
            }
            warnings += contents.warnings.map { w -> w.copy(fileName = w.fileName ?: name) }
        } else {
            files += IoParser.parse(name, bytes)
        }
    }
    return IoRepository.ImportSources(files, warnings, sources.sumOf { it.second.size.toLong() })
}
