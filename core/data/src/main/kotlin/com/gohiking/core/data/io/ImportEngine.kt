package com.gohiking.core.data.io

import com.gohiking.core.common.format.Formatters
import com.gohiking.core.database.entity.MarkerEntity
import com.gohiking.core.database.entity.TrackPointEntity
import com.gohiking.core.database.entity.TripEntity
import com.gohiking.core.database.entity.UNNAMED_ROUTE_PLACEHOLDER
import com.gohiking.core.location.crs.CoordinateConverter
import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive
import timber.log.Timber

/**
 * 导入执行引擎（PRD 7.5 / F-IO-26~31/34/40~44）。
 * 通过 [ImportSink] 抽象落库，纯逻辑可单测；Room 实现见 [RoomImportSink]。
 * 单文件级故障隔离：单条失败计入报告不影响其他条（F-IO-28/30）；
 * 幂等：同 trip.id 重复导入按冲突策略处理，默认跳过不产生重复数据（F-IO-31）。
 */
class ImportEngine(private val sink: ImportSink) {

    data class Progress(val done: Int, val total: Int)

    data class ImportPreview(
        val tripCount: Int,
        val routeCount: Int,
        val conflictTrips: Set<String>, // trip.id 已存在（F-IO-40）
        val suspectedDupTrips: Set<String>, // name+startTime 相同但 id 不同（F-IO-41）
        val conflictRoutes: Set<String>,
        val invalidCount: Int,
        val crsValues: Set<String>, // 文件声明的坐标系（GCJ-02 之外的都要转 + 告知，F-IO-26）
        val earliestStartMs: Long?,
        val latestStartMs: Long?,
        val invalidReasons: List<ImportItemMessage>,
        // F-IO-64：导入体积与「超限需确认」标记。默认值让「不关心体积」的调用点（单测）保持可用。
        val totalBytes: Long = 0,
        val estimatedSec: Long = 0,
        val oversize: Boolean = false, // totalBytes > OVERSIZE_CONFIRM_BYTES
        val fileCount: Int = 0,
    )

    data class ItemResult(
        val name: String,
        val status: Status,
        val reason: ImportReasonCode? = null,
        val arg: String? = null,
    ) {
        enum class Status { IMPORTED, SKIPPED, FAILED }
    }

    data class ImportReport(
        val imported: Int,
        val skipped: Int,
        val failed: Int,
        val items: List<ItemResult>,
        val warnings: List<ImportWarning>, // suspected dup / crs 转换 / counts 不一致等
    )

    /**
     * 导入预览（F-IO-24）。
     *
     * [totalBytes] 由 UI 侧（SAF 读出的原始字节）传入——ZIP 解压后的体积与磁盘上的
     * 压缩包体积不是一回事，这里以**实际读入的字节数**为准判定 F-IO-64 的超限。
     */
    suspend fun preview(files: List<ParsedFile>, totalBytes: Long = 0L): ImportPreview {
        val tripFiles = files.filterIsInstance<ParsedFile.TripFile>()
        val routeFiles = files.filterIsInstance<ParsedFile.RouteFile>()
        val invalid = files.filterIsInstance<ParsedFile.Invalid>()
        val existingTrips = sink.existingTripIds(tripFiles.map { it.envelope.trip.id })
        val existingRoutes = sink.existingRouteIds(routeFiles.mapNotNull { it.envelope.plannedRoute.id })
        val suspected = mutableSetOf<String>()
        for (t in tripFiles) {
            val startMs = IoCodecs.fromIso(t.envelope.trip.startTime, 0L)
            if (sink.suspectedDuplicateTripIds(t.envelope.trip.name, startMs).isNotEmpty()) {
                suspected.add(t.envelope.trip.id)
            }
        }
        val startTimes = tripFiles.mapNotNull { IoCodecs.fromIso(it.envelope.trip.startTime, 0L).takeIf { ms -> ms > 0
            } }
        val crsValues = buildSet {
            tripFiles.forEach { add(it.envelope.trip.crs ?: WGS84) }
            routeFiles.forEach { add(it.envelope.crs ?: WGS84) }
        }
        return ImportPreview(
            tripCount = tripFiles.size,
            routeCount = routeFiles.size,
            conflictTrips = existingTrips,
            suspectedDupTrips = suspected,
            conflictRoutes = existingRoutes,
            invalidCount = invalid.size,
            crsValues = crsValues,
            earliestStartMs = startTimes.minOrNull(),
            latestStartMs = startTimes.maxOrNull(),
            invalidReasons = invalid.map { ImportItemMessage(it.name, it.code, it.arg) },
            totalBytes = totalBytes,
            estimatedSec = Formatters.estimatedSec(totalBytes, IMPORT_BYTES_PER_SEC),
            oversize = totalBytes > OVERSIZE_CONFIRM_BYTES,
            fileCount = files.size,
        )
    }

    /**
     * 执行导入。冲突处理（F-IO-27/40~43）：
     * ASK 策略靠 [decisions]（key=文件名）逐条给策略；缺失按 SKIP。
     * 进度 [onProgress] 支持取消：抛出 CancellationException 即停（已导入的保留，F-IO-29）。
     */
    suspend fun execute(
        files: List<ParsedFile>,
        policy: ConflictPolicy = ConflictPolicy.SKIP,
        decisions: Map<String, ConflictPolicy> = emptyMap(),
        restoredMedia: Map<String, String> = emptyMap(),
        onProgress: suspend (Int, Int) -> Unit = { _, _ -> },
    ): ImportReport {
        val items = mutableListOf<ItemResult>()
        val warnings = mutableListOf<ImportWarning>()
        val total = files.size
        var done = 0

        // 解析失败与整包拒收也必须进入执行报告，不能只在预览里显示。
        for (f in files.filterIsInstance<ParsedFile.Invalid>()) {
            onProgress(done, total)
            done++
            items.add(ItemResult(f.name, ItemResult.Status.FAILED, f.code, f.arg))
        }

        // 计划线路先行（trip 可能内嵌 plannedRoute，导入后回填 plannedRouteId）
        for (f in files.filterIsInstance<ParsedFile.RouteFile>()) {
            onProgress(done, total)
            done++
            val effective = decisions[f.name] ?: policy
            try {
                val routeCrs = f.envelope.crs
                if (routeCrs == null) {
                    warnings.add(ImportWarning(code = ImportWarningCode.CRS_MISSING, fileName = f.name))
                } else if (normalizeCrs(routeCrs) == null) {
                    warnings.add(
                        ImportWarning(
                            code = ImportWarningCode.CRS_UNSUPPORTED,
                            fileName = f.name,
                            args = listOf(routeCrs),
                        )
                    )
                }
                var bundle = toRouteBundle(f.envelope)
                val exists = bundle.route.id.let { sink.existingRouteIds(listOf(it)).isNotEmpty() }
                when {
                    exists && effective == ConflictPolicy.SKIP ->
                        items.add(
                            ItemResult(f.name, ItemResult.Status.SKIPPED, ImportReasonCode.ROUTE_EXISTS)
                        )
                    exists && effective == ConflictPolicy.ASK ->
                        items.add(
                            ItemResult(f.name, ItemResult.Status.SKIPPED, ImportReasonCode.ROUTE_CONFLICT_WAIT)
                        )
                    exists && effective == ConflictPolicy.DUPLICATE -> {
                        bundle = bundle.reid()
                        sink.putPlannedRoute(bundle, overwrite = false)
                        items.add(ItemResult(f.name, ItemResult.Status.IMPORTED))
                    }
                    else -> {
                        sink.putPlannedRoute(bundle, overwrite = exists && effective == ConflictPolicy.OVERWRITE)
                        items.add(ItemResult(f.name, ItemResult.Status.IMPORTED))
                    }
                }
            } catch (t: Throwable) {
                // L-07：取消不是「导入失败」。吞掉 CancellationException 会让协程取消后
                // 依旧返回一份报告，并凭空多出一条 FAILED 记录（F-IO-28 的故障隔离
                // 只针对真实异常，不针对取消）。
                if (t is CancellationException) throw t
                logImportFailure(t)
                items.add(ItemResult(f.name, ItemResult.Status.FAILED, ImportReasonCode.IMPORT_FAILED))
            }
        }

        for (f in files.filterIsInstance<ParsedFile.TripFile>()) {
            onProgress(done, total)
            done++
            val effective = decisions[f.name] ?: policy
            try {
                val trip = f.envelope.trip
                val crs = trip.crs
                if (crs == null) {
                    warnings.add(
                        ImportWarning(code = ImportWarningCode.CRS_MISSING, fileName = f.name)
                    )
                } else if (normalizeCrs(crs) == null) {
                    // ⚠ 审查修复：**声明了但不受支持**的 crs 此前完全静默
                    //   ⇒ 用户看到线路整体偏移却无从判断原因。
                    warnings.add(
                        ImportWarning(
                            code = ImportWarningCode.CRS_UNSUPPORTED,
                            fileName = f.name,
                            args = listOf(crs),
                        )
                    )
                }
                val startMs = IoCodecs.fromIso(trip.startTime, 0L)
                // ⚠⚠ 审查修复：**startTime 解析不出来 ⇒ 拒收这一条**。
                //   原实现把缺失降级成 0（1970-01-01）落库：历史列表按 startTime DESC 排序时
                //   沉到最底、日期显示 1970、按天分组全错；更糟的是
                //   `suspectedDuplicateTripIds` 对 `<= 0` 直接返回空集 ⇒ 这类行程**永远查不出重复**
                //   ⇒ 重复导入会真的产生重复行。宁可拒收一条坏数据，也不往库里塞 1970 年的行程。
                if (startMs <= 0) {
                    Timber.w("导入拒收：startTime 无法解析 file=%s raw=%s", f.name, trip.startTime)
                    items.add(
                        ItemResult(
                            f.name,
                            ItemResult.Status.FAILED,
                            ImportReasonCode.PARSE_FAILED,
                            arg = trip.startTime,
                        )
                    )
                    continue
                }
                val existing = sink.existingTripIds(listOf(trip.id))
                val suspected = if (startMs > 0 && sink.suspectedDuplicateTripIds(trip.name, startMs).isNotEmpty()) {
                    warnings.add(
                        ImportWarning(code = ImportWarningCode.SUSPECTED_DUPLICATE, fileName = f.name)
                    )
                    true
                } else {
                    false
                }
                if (effective == ConflictPolicy.ASK) {
                    items.add(
                        ItemResult(f.name, ItemResult.Status.SKIPPED, ImportReasonCode.CONFLICT_WAIT)
                    )
                    continue
                }
                if (existing.isNotEmpty() && effective == ConflictPolicy.SKIP) {
                    items.add(
                        ItemResult(f.name, ItemResult.Status.SKIPPED, ImportReasonCode.TRIP_EXISTS)
                    )
                    continue
                }
                val bundle = toTripBundle(f.envelope, restoredMedia)
                val finalBundle = if (existing.isNotEmpty() && effective == ConflictPolicy.DUPLICATE) {
                    // F-IO「保留两者」：新 id 重建 bundle
                    bundle.reid(UUID.randomUUID().toString())
                } else {
                    bundle
                }
                val overwrite = existing.isNotEmpty() && effective == ConflictPolicy.OVERWRITE
                sink.putTrip(finalBundle, overwrite = overwrite)
                items.add(
                    ItemResult(
                        f.name,
                        ItemResult.Status.IMPORTED,
                        reason = if (suspected) ImportReasonCode.DUPLICATE_SUSPECTED else null,
                    )
                )
            } catch (t: Throwable) {
                // L-07：取消不是「导入失败」。吞掉 CancellationException 会让协程取消后
                // 依旧返回一份报告，并凭空多出一条 FAILED 记录（F-IO-28 的故障隔离
                // 只针对真实异常，不针对取消）。
                if (t is CancellationException) throw t
                logImportFailure(t)
                items.add(ItemResult(f.name, ItemResult.Status.FAILED, ImportReasonCode.IMPORT_FAILED))
            }
        }
        onProgress(total, total)
        return ImportReport(
            imported = items.count { it.status == ItemResult.Status.IMPORTED },
            skipped = items.count { it.status == ItemResult.Status.SKIPPED },
            failed = items.count { it.status == ItemResult.Status.FAILED },
            items = items,
            warnings = warnings,
        )
    }

    // ---- TripEnvelope → TripBundle（含坐标系转换 F-IO-26 / 距离重算）----

    /** N-44：只有 FINISHED 会在历史列表里出现（DEV 决策 13）；其余一律纠正并记录 */
    private fun normalizeStatus(raw: String?): String {
        if (raw == null) return "FINISHED"
        if (raw == "FINISHED") return raw
        Timber.w("导入行程 status=%s 非终态，已纠正为 FINISHED", raw)
        return "FINISHED"
    }

    internal fun toTripBundle(
        envelope: TripEnvelope,
        restoredMedia: Map<String, String> = emptyMap(),
    ): TripBundle {
        val t = envelope.trip
        // ⚠ 缺失按 WGS-84（PRD 7.5）
        val fileCrs = normalizeCrs(t.crs) ?: WGS84
        val toGcj: (Double, Double) -> Pair<Double, Double> = when (fileCrs) {
            GCJ02 -> { lat, lng -> lat to lng }
            WGS84 -> { lat, lng -> CoordinateConverter.wgs84ToGcj02(lat, lng) }
            // ⚠⚠ 审查修复：**未知坐标系不再静默原样入库**。
            //   原实现 `else -> { lat to lng }` 把 `BD-09` / `CGCS2000` / `WGS_84` / `EPSG:4326`
            //   等一律当成「已是 GCJ-02」⇒ 实际是 WGS-84 时坐标偏 40–686 m、是 BD-09 时偏 300–800 m，
            //   而用户完全不会被提示（预览只列了个集合，执行阶段静默）。
            //   ⇒ 改为按 **WGS-84 转换**（误判方向后果更小：把 GCJ 当 WGS 只多偏一次，
            //     把 WGS 当 GCJ 会**在错的坐标上再叠一次偏移**），并由调用方给出
            //     `ImportWarning(CRS_UNSUPPORTED)` 让用户知道。
            else -> { lat, lng -> CoordinateConverter.wgs84ToGcj02(lat, lng) }
        }
        val startTime = IoCodecs.fromIso(t.startTime, 0L)
        val endTime = IoCodecs.fromIso(t.endTime, startTime)
        val stats = t.stats

        // 盲步信息（盲步 F-BLIND-16）：坐标随 crs 一起转回 GCJ-02。
        // 缺坐标的盲步段直接丢弃（绝不写 0,0 —— 与标记同理，PRD 红线「绝不编造」）。
        val blindWalkEntity = t.blindWalk?.let { bw ->
            val target = bw.targetLat?.let { la -> bw.targetLng?.let { lo -> toGcj(la, lo) } }
            val start = bw.startLat?.let { la -> bw.startLng?.let { lo -> toGcj(la, lo) } }
            if (target == null || start == null) {
                Timber.w("导入跳过盲步信息（缺目标或起点坐标）tripId=%s", t.id)
                null
            } else {
                com.gohiking.core.database.entity.BlindWalkEntity(
                    tripId = t.id,
                    targetLat = target.first,
                    targetLng = target.second,
                    targetLabel = bw.targetLabel,
                    targetKind = bw.targetKind ?: "COORDINATE",
                    startLat = start.first,
                    startLng = start.second,
                    plannedDistM = bw.plannedDistM ?: 0.0,
                    plannedPathM = bw.plannedPathM,
                    seed = bw.seed ?: 0L,
                    mode = bw.mode ?: "WALK",
                    createdAt = bw.createdAt ?: System.currentTimeMillis(),
                    revealedAt = bw.revealedAt,
                )
            }
        }

        val tripEntity = TripEntity(
            id = t.id,
            name = t.name,
            note = t.note,
            plannedRouteId = t.plannedRoute?.id,
            startTime = startTime,
            endTime = endTime,
            durationSec = stats?.durationSec ?: 0L,
            movingDurationSec = stats?.movingDurationSec ?: stats?.durationSec ?: 0L,
            pausedDurationSec = stats?.pausedDurationSec ?: 0L,
            distanceM = stats?.distanceM ?: 0.0,
            totalAscentM = stats?.totalAscentM ?: 0.0,
            totalDescentM = stats?.totalDescentM ?: 0.0,
            maxAltitudeM = stats?.maxAltitudeM,
            minAltitudeM = stats?.minAltitudeM,
            avgSpeedMps = stats?.avgSpeedMps,
            avgPaceSecPerKm = stats?.avgPaceSecPerKm,
            maxSpeedMps = stats?.maxSpeedMps,
            steps = stats?.steps ?: -1,
            stepSource = t.stepSource ?: "UNAVAILABLE",
            caloriesKcal = stats?.caloriesKcal,
            altitudeSource = t.altitudeSource ?: "GPS_ONLY",
            hasBarometer = t.hasBarometer ?: false,
            // N-44：此前直接 `t.status ?: "FINISHED"`，完全不校验。历史列表与统计只取
            // FINISHED（DEV 决策 13），一旦文件里是 RECORDING/PAUSED 或任意垃圾值，
            // 行程会「导入成功」（报告 imported=N）却在列表里永远看不见——用户以为数据丢了。
            // 导入的是历史归档，本就不该有进行中的记录，非终态一律纠正为 FINISHED。
            status = normalizeStatus(t.status),
            createdAt = System.currentTimeMillis(),
            // 记录类型（盲步 F-BLIND-18）：文件里写了就用；没写但带盲步段 → 视为 BLIND。
            // 未知值降级为 NORMAL（PRD 7.5：枚举落库为 String，未知值降级）。
            walkType = when (t.walkType) {
                "BLIND" -> "BLIND"
                "NORMAL" -> "NORMAL"
                null -> if (blindWalkEntity != null) "BLIND" else "NORMAL"
                else -> "NORMAL"
            },
        )

        // 轨迹点：按 fields 顺序解列；distanceM 逐段重算（导出不含该字段）
        val tp = t.trackPoints
        val fieldIndex = tp?.fields?.withIndex()?.associate { (i, f) -> f to i } ?: emptyMap()
        fun rowIdx(field: String) = fieldIndex[field]
        val points = mutableListOf<TrackPointEntity>()
        var lastLat = Double.NaN
        var lastLng = Double.NaN
        var segIndex = -1
        var cumulative = 0.0
        tp?.values?.forEach { row ->
            val seq = IoCodecs.rowLong(row, rowIdx("seq") ?: -1)?.toInt() ?: 0
            val seg = IoCodecs.rowLong(row, rowIdx("segmentIndex") ?: -1)?.toInt() ?: 0
            val ts = IoCodecs.rowLong(row, rowIdx("timestamp") ?: -1) ?: 0L
            val lat = IoCodecs.rowDouble(row, rowIdx("lat") ?: -1)
            val lng = IoCodecs.rowDouble(row, rowIdx("lng") ?: -1)
            if (lat == null || lng == null) return@forEach // 无坐标的行丢弃（无法定位）
            val (gLat, gLng) = toGcj(lat, lng)
            // N-22：此前每段开头把 cumulative 清零，与记录链路的口径相反 ——
            // RecordingSession 的 distanceM 是**整程全局累加**（pause/resume 只重置
            // 位移基准，不清零累计值），track_point.distanceM 写的就是那个全局值。
            // 导入却按段清零，于是同一条轨迹导出再导入后，每段的距离都从 0 起算：
            // 分段表、图表横轴、按距离切分全部错位。这里改成全程累加，段与段之间不重置。
            if (seg != segIndex) {
                segIndex = seg
                // 段间不连线（与记录链路一致：新段的第一点不参与距离累加）
            } else if (!lastLat.isNaN()) {
                cumulative += IoCodecs.haversineM(lastLat, lastLng, gLat, gLng)
            }
            lastLat = gLat
            lastLng = gLng
            points.add(
                TrackPointEntity(
                    tripId = t.id,
                    segmentIndex = seg,
                    seq = seq,
                    timestamp = ts,
                    latitude = gLat,
                    longitude = gLng,
                    altitude = IoCodecs.rowDouble(row, rowIdx("alt") ?: -1),
                    accuracy = IoCodecs.rowDouble(row, rowIdx("accuracy") ?: -1),
                    speedMps = IoCodecs.rowDouble(row, rowIdx("speedMps") ?: -1),
                    bearing = IoCodecs.rowDouble(row, rowIdx("bearing") ?: -1),
                    quality = IoCodecs.rowLong(row, rowIdx("quality") ?: -1)?.toInt() ?: 0,
                    distanceM = cumulative,
                ),
            )
        }

        // 标记：未知 type 降级 UNKNOWN 且原始值保留在 extraJson（F-IO-55 / PRD 7.5）
        val knownTypes = setOf("SUMMIT", "ALERT_DISTANCE", "ALERT_ASCENT", "ALERT_DESCENT", "MANUAL")
        var markersWithoutCoord = 0
        val markers = t.markers.mapNotNull { m ->
            // N-21：缺坐标时原实现写 (0.0, 0.0)——标记被钉在几内亚湾，详情页地图会在
            // 非洲西海岸出现一个「登顶」标记。这与 PRD 红线「绝不编造」直接冲突。
            // 改为跳过该标记并计入警告条数，绝不写 0,0。
            val coord = m.lat?.let { la -> m.lng?.let { lo -> toGcj(la, lo) } }
            if (coord == null) {
                markersWithoutCoord += 1
                return@mapNotNull null
            }
            val (gLat, gLng) = coord
            val (type, extraJson) = if (m.type in knownTypes) {
                m.type to m.extra?.toString()
            } else {
                val extraMap = HashMap<String, kotlinx.serialization.json.JsonElement>()
                extraMap["rawType"] = JsonPrimitive(m.type)
                m.extra?.forEach { (k, v) -> extraMap[k] = v }
                "UNKNOWN" to IoCodecs.json.encodeToString(
                    kotlinx.serialization.json.JsonObject.serializer(),
                    kotlinx.serialization.json.JsonObject(extraMap),
                )
            }
            MarkerEntity(
                id = m.id ?: UUID.randomUUID().toString(),
                tripId = t.id,
                type = type,
                timestamp = m.timestamp,
                latitude = gLat,
                longitude = gLng,
                altitude = m.altitudeM,
                label = m.label.takeIf { type == "MANUAL" || m.type == "MANUAL" }, // 非 MANUAL 的展示快照不导入（PRD 7.3）
                note = m.note,
                sequence = m.sequence,
                extraJson = extraJson,
            )
        }
        if (markersWithoutCoord > 0) {
            Timber.w("导入跳过 %d 个无坐标的标记（N-21：绝不写 0,0）", markersWithoutCoord)
        }

        val media = t.media.map { m ->
            val geo = m.lat?.let { la -> m.lng?.let { lo -> toGcj(la, lo) } }
            com.gohiking.core.database.entity.MediaRefEntity(
                id = m.id ?: UUID.randomUUID().toString(),
                tripId = t.id,
                // F-IO-10：命中落地媒体则重建引用为 file URI；未命中（原 URI 找不到 /
                // 备份不含媒体）保留原引用，绝不写空串、绝不崩溃。
                uri = restoredMedia[m.id ?: ""] ?: m.uri ?: "",
                fileName = m.fileName,
                note = m.note,
                mediaType = m.type,
                timestamp = m.timestamp,
                latitude = geo?.first,
                longitude = geo?.second,
                durationMs = m.durationMs,
                sizeBytes = null,
            )
        }
        // 健康样本（可穿戴健康设备落到运动记录；D-78）：
        // 时间轴与坐标系无关，原样搬运；样本值在库里就是非空的（导出端已保证）。
        // ⭐ 数据来源（PRD F-WEAR-25）：sourceId 缺省 / 空白 ⇒ "unknown"（老备份没这两个字段也能导入）；
        //   sourceName 是显示名**快照**，原样搬运（解绑 / 改名不影响历史，F-WEAR-19）。
        // ⚠ 审查修复：SPC-6-03 —— **窗口五列一起还原**（PRD F-WEAR-42 ③「导出与记录详情统计同一口径」）
        //   ⇒ 往返一次之后仍是**窗口行**（不是原始行）。
        // ⚠ **老导出文件没有窗口列** ⇒ 全部为 null ⇒ **按原始行处理**（**绝不编造窗口值**）：
        //   窗口起止**只认成对的**（缺一 ⇒ 半截窗口 ⇒ 当作原始行，不落半个窗口）。
        val health = t.health?.samples.orEmpty().map { s ->
            val windowStart = s.windowStartMs
            val windowEnd = s.windowEndMs
            val isWindowRow = windowStart != null && windowEnd != null
            com.gohiking.core.database.entity.HealthSampleEntity(
                id = 0, // 自增主键由 Room 生成
                tripId = t.id,
                capability = s.capability,
                timestamp = s.t,
                value = s.v,
                sourceId = s.sourceId?.takeIf { it.isNotBlank() } ?: UNKNOWN_SOURCE_ID,
                sourceName = s.sourceName?.takeIf { it.isNotBlank() },
                windowStartMs = if (isWindowRow) windowStart else null,
                windowEndMs = if (isWindowRow) windowEnd else null,
                minValue = if (isWindowRow) s.minValue else null,
                maxValue = if (isWindowRow) s.maxValue else null,
                sampleCount = if (isWindowRow) s.sampleCount else null,
            )
        }

        // ⚠ 审查修复：trip 里**内嵌的**计划线路必须一起落库（否则 plannedRouteId 是悬空引用）。
        //   `planned_route` 无硬外键 ⇒ 悬空 id 不报错 ⇒ 详情页「关联线路」静默消失。
        //   ⚠ 只在内嵌线路自带 id 时才建立关联（没 id 就无从关联，也不该编一个）。
        val embeddedRoute = t.plannedRoute?.let { routeJson ->
            if (routeJson.id.isNullOrBlank()) {
                Timber.w("导入：trip 内嵌计划线路没有 id ⇒ 不建立关联（避免悬空引用）tripId=%s", t.id)
                null
            } else {
                toRouteBundle(PlannedRouteEnvelope(plannedRoute = routeJson), fallbackCrs = t.crs)
            }
        }
        // ⚠ 第三轮审阅修复（N-DATA-04）：内嵌线路 id 与 trip.plannedRouteId **不一致**
        //   （畸形 / 手工编辑的文件）⇒ 关联不上 ⇒ plannedRouteId 悬空
        //   ⇒ 置 `null` 并记 warning —— **宁可不关联，也不留悬空引用**
        //   （详情页「关联线路」静默消失正是 V-IMP-03 的原始故障形态）。
        val boundRouteId = embeddedRoute?.route?.id
        val resolvedTrip = if (boundRouteId == tripEntity.plannedRouteId) {
            tripEntity
        } else {
            if (tripEntity.plannedRouteId != null) {
                Timber.w(
                    "导入：plannedRouteId=%s 与内嵌线路 id（%s）不一致 ⇒ 不建立关联 tripId=%s",
                    tripEntity.plannedRouteId,
                    boundRouteId ?: "无内嵌线路",
                    t.id,
                )
            }
            tripEntity.copy(plannedRouteId = null)
        }
        return TripBundle(
            trip = resolvedTrip,
            points = points,
            markers = markers,
            media = media,
            blindWalk = blindWalkEntity,
            health = health,
            plannedRoute = embeddedRoute,
        )
    }

    private fun TripBundle.reid(newId: String): TripBundle = TripBundle(
        trip = trip.copy(id = newId),
        points = points.map { it.copy(id = 0, tripId = newId) },
        markers = markers.map { it.copy(id = UUID.randomUUID().toString(), tripId = newId) },
        media = media.map { it.copy(id = UUID.randomUUID().toString(), tripId = newId) },
        // 盲步信息随行程一起换 id（否则外键指向不存在的行程）
        blindWalk = blindWalk?.copy(tripId = newId),
        // 健康样本同理（外键指向 trip(id)；D-78）
        health = health.map { it.copy(id = 0, tripId = newId) },
        // ⚠ 内嵌计划线路也要换 id（否则「保留两者」会产生两条 trip 指向同一条 planned_route，
        //   覆盖导入其中一条时会连带删掉另一条的线路）
        plannedRoute = plannedRoute?.reid(),
    ).let { b ->
        // trip.plannedRouteId 必须跟着换成新线路 id（否则又变成悬空引用）
        b.copy(trip = b.trip.copy(plannedRouteId = b.plannedRoute?.route?.id))
    }

    /**
     * **给内嵌线路换一整套 id**（线路 / 段 / 途经点，并修正它们的互相引用）。
     *
     * ⚠ 只换线路 id 而段 / 途经点仍指向旧 id ⇒ 段的外键指向不存在的线路。
     * ⚠ 途经点的 `legId` 必须映射到**新** leg id（不是原样保留）。
     */
    private fun PlannedRouteBundle.reid(): PlannedRouteBundle {
        val newRouteId = UUID.randomUUID().toString()
        val legIdMap = legs.associate { it.id to UUID.randomUUID().toString() }
        return PlannedRouteBundle(
            route = route.copy(id = newRouteId),
            legs = legs.map { leg ->
                leg.copy(id = legIdMap.getValue(leg.id), plannedRouteId = newRouteId)
            },
            waypoints = waypoints.map { wp ->
                wp.copy(
                    id = UUID.randomUUID().toString(),
                    legId = legIdMap[wp.legId] ?: wp.legId,
                )
            },
        )
    }

    internal fun toRouteBundle(
        envelope: PlannedRouteEnvelope,
        fallbackCrs: String? = null,
    ): PlannedRouteBundle {
        val r = envelope.plannedRoute
        val effectiveCrs = normalizeCrs(envelope.crs) ?: normalizeCrs(fallbackCrs) ?: WGS84
        val convert = if (effectiveCrs == WGS84) {
            { lat: Double, lng: Double -> CoordinateConverter.wgs84ToGcj02(lat, lng) }
        } else {
            { lat: Double, lng: Double -> lat to lng }
        }
        val routeId = r.id ?: UUID.randomUUID().toString()
        val route = com.gohiking.core.database.entity.PlannedRouteEntity(
            id = routeId,
            // L-06：core 层不得产出用户可见文案（H-09）→ 落中性哨兵，UI 层本地化
            name = r.name?.takeIf { it.isNotBlank() } ?: UNNAMED_ROUTE_PLACEHOLDER,
            note = r.note,
            source = r.source ?: "MANUAL",
            createdAt = r.createdAt ?: System.currentTimeMillis(),
            totalDistanceM = r.totalDistanceM ?: r.legs.sumOf { it.distanceM ?: 0.0 },
            totalAscentM = r.totalAscentM ?: sumOrNull(r.legs.map { it.ascentM }),
            totalDescentM = r.totalDescentM ?: sumOrNull(r.legs.map { it.descentM }),
        )
        val legEntities = r.legs.map { leg ->
            com.gohiking.core.database.entity.PlannedLegEntity(
                id = UUID.randomUUID().toString(),
                plannedRouteId = routeId,
                legType = leg.legType,
                distanceM = leg.distanceM ?: 0.0,
                ascentM = leg.ascentM,
                descentM = leg.descentM,
                estimatedMin = leg.estimatedMin,
                difficulty = leg.difficulty,
                polylineJson = IoCodecs.encodePolyline(leg.polyline.map { point ->
                    val (lat, lng) = convert(point[0], point[1])
                    lat to lng
                }),
            )
        }
        val waypointEntities = r.legs.flatMapIndexed { legIndex, leg ->
            val legId = legEntities[legIndex].id
            leg.waypoints.map { wp ->
                val (lat, lng) = convert(wp.lat, wp.lng)
                com.gohiking.core.database.entity.PlannedWaypointEntity(
                    id = UUID.randomUUID().toString(),
                    legId = legId,
                    orderIndex = wp.order,
                    latitude = lat,
                    longitude = lng,
                    name = wp.name,
                    source = wp.source ?: "MANUAL",
                )
            }
        }
        return PlannedRouteBundle(route, legEntities, waypointEntities)
    }

    /** 任一子项未知 → 汇总未知（H-06：不得用 0 冒充「已知为 0」） */
    private fun sumOrNull(values: List<Double?>): Double? =
        if (values.any { it == null }) null else values.sumOf { it ?: 0.0 }

    /** 单条失败不中断整批（F-IO-28）；技术堆栈只进日志，不给用户看（M-10） */
    // ⚠ 审查修复：STD-4-03 —— 原名 `Timberw`（大驼峰）会被 detekt 的 FunctionNaming 判错，
    //   且长得像 `Timber` 对象 ⇒ 改成明确的意图名。
    private fun logImportFailure(t: Throwable) {
        Timber.w(t, "单条导入失败")
    }

    companion object {
        private const val WGS84 = "WGS-84"
        private const val GCJ02 = "GCJ-02"

        /**
         * 把文件里声明的 crs **归一化**成受支持的两个值之一；**不认识 ⇒ null**。
         *
         * ⚠ 审查修复：原实现只认 4 个字面量（`GCJ-02` / `WGS-84` / `WGS84` / `wgs-84`），
         *   而 `WGS_84` / `EPSG:4326` / `CGCS2000` / `BD-09` 等写法一律走 `else`
         *   ⇒ 被当成「已是 GCJ-02」静默入库（坐标偏差几十到几百米，且无任何提示）。
         * ⇒ 现在做**大小写 / 分隔符归一化**（`_` `-` `:` 空格都视为同一类），
         *   覆盖常见写法变体；真正不认识的取值返回 `null`，由调用方告警并**按 WGS-84 处理**。
         */
        internal fun normalizeCrs(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val key = raw.trim().uppercase()
                .replace('_', '-')
                .replace(':', '-')
                .replace(" ", "")
            return when (key) {
                "GCJ-02", "GCJ02", "GCJ-2000" -> GCJ02
                "WGS-84", "WGS84", "WGS-1984", "EPSG-4326", "EPSG4326" -> WGS84
                else -> null
            }
        }

        /**
         * F-IO-64：超过此体积的导入必须先提示确认（PRD 7.5 / DEV §5.2 P-17）。
         * 判定用**实际读入的字节数**，不是 ZIP 解压后的条目体积。
         */
        const val OVERSIZE_CONFIRM_BYTES: Long = 500L * 1024 * 1024

        /**
         * 预估耗时的吞吐假设（粗估，非实测）：解压 + JSON 解析 + Room 落库合计约 20 MB/s。
         * 只用于给用户一个量级提示，不做任何超时或限流判断。
         */
        const val IMPORT_BYTES_PER_SEC: Long = 20L * 1024 * 1024
    }
}

/** 导入落库抽象（Room 实现包事务；F-IO-65 半条回滚） */
interface ImportSink {
    suspend fun existingTripIds(ids: Collection<String>): Set<String>
    suspend fun suspectedDuplicateTripIds(name: String, startTime: Long): Set<String>
    suspend fun existingRouteIds(ids: Collection<String>): Set<String>
    suspend fun putTrip(bundle: TripBundle, overwrite: Boolean)
    suspend fun putPlannedRoute(bundle: PlannedRouteBundle, overwrite: Boolean)
}
