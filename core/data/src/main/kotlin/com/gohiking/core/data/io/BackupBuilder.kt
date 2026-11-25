package com.gohiking.core.data.io

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.jsonObject
import timber.log.Timber

/**
 * ZIP 备份包构建与安全读取（PRD 7.4 / F-IO-60~63）。
 * 读侧四道防线：路径穿越校验（F-IO-60）、总量/条目数上限（F-IO-61）、
 * 流式解压不整包进内存（F-IO-62）、纯数据解析不执行任何内容（F-IO-63）。
 */
/** 包内 manifest 的条目名（Builder 与 Reader 共用） */
private const val MANIFEST_ENTRY = "manifest.json"

/**
 * 备份包里承载业务数据的目录（L-08）。
 * 只有这些位置下的条目才算「待导入文件」；其余位置的 *.json 解析失败不应计入失败列表。
 */
private val DATA_DIR_PREFIXES = listOf("trips/", "planned_routes/")

object BackupBuilder {

    /** F-IO-10：单个媒体文件写入 ZIP 的上限（超过则截断，绝不整块进内存 / 不撑爆备份包） */
    const val MAX_MEDIA_FILE_BYTES: Long = 64L * 1024 * 1024

    private const val MEDIA_DIR = "media"

    data class Result(val bytes: ByteArray, val manifest: BackupManifest)

    /**
     * F-IO-10：一个待写入的媒体原文件。
     * [entryName] 必须来自 [mediaEntryName]（已做路径穿越校验）；[open] 惰性打开 URI 流，
     * 返回 null 表示原文件已不可用（导出侧跳过该条目，JSON 里的 media[].uri 引用照常保留）。
     * [sizeBytes] 可预知时用于写前拒绝超限文件（避免无谓打开流）。
     */
    data class MediaEntry(
        val entryName: String,
        val sizeBytes: Long? = null,
        val open: () -> InputStream?,
    )

    fun build(
        trips: List<TripEnvelope>,
        routes: List<PlannedRouteEnvelope>,
        settingsJson: String? = null,
        includeChecksums: Boolean = true,
        crs: String = "GCJ-02",
        generator: GeneratorInfo? = null,
        exportedAtMs: Long = System.currentTimeMillis(),
        readme: String = DEFAULT_README,
    ): Result {
        val out = ByteArrayOutputStream()
        // 默认路径：不带任何媒体条目，与历史行为一致
        // （media 空 → counts.mediaFiles=0 / options.containsMedia=false / checksums 无 media 项）。
        val manifest = ZipOutputStream(out).use { zip ->
            writeWithMedia(
                zip = zip,
                trips = trips,
                routes = routes,
                settingsJson = settingsJson,
                includeChecksums = includeChecksums,
                crs = crs,
                generator = generator,
                exportedAtMs = exportedAtMs,
                readme = readme,
                media = emptyList(),
            )
        }
        return Result(out.toByteArray(), manifest)
    }

    /**
     * F-IO-10：把备份包（可选含媒体原文件）流式写入已创建的 [zip]（调用方管 zip 关闭）。
     * 媒体条目用 stream copy 边读边写、边算 SHA-256，绝不整块进内存；单文件大小受
     * [mediaBytesLimit] 约束。trips/routes/settings/README/manifest 的写入顺序与 [build] 完全一致。
     * manifest.checksums 的 key 即「条目清单」，媒体条目名也登记于此。
     */
    internal fun writeWithMedia(
        zip: ZipOutputStream,
        trips: List<TripEnvelope>,
        routes: List<PlannedRouteEnvelope>,
        settingsJson: String?,
        includeChecksums: Boolean,
        crs: String,
        generator: GeneratorInfo?,
        exportedAtMs: Long,
        readme: String,
        media: List<MediaEntry>,
        mediaBytesLimit: Long = MAX_MEDIA_FILE_BYTES,
    ): BackupManifest {
        val checksums = mutableMapOf<String, String>()
        val digest = if (includeChecksums) MessageDigest.getInstance("SHA-256") else null

        fun putEntry(name: String, data: ByteArray) {
            digest?.let { checksums[name] = it.digest(data).joinToString("") { b -> "%02x".format(b) } }
            zip.putNextEntry(ZipEntry(name))
            zip.write(data)
            zip.closeEntry()
        }

        // 单个媒体条目：流式 stream copy + 单文件上限 + 流式校验和；返回是否实际写入。
        // 读失败 / 超限跳过的条目不登记 checksum，保证 manifest 与实际包内容严格一致。
        fun putMedia(entry: MediaEntry): Boolean {
            if (entry.sizeBytes != null && entry.sizeBytes > mediaBytesLimit) return false
            val input = try {
                entry.open()
            } catch (t: Throwable) {
                null
            } ?: return false
            val spool = File.createTempFile("gohiking-media", ".tmp")
            try {
                input.use { inp ->
                    FileOutputStream(spool).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            if (n.toLong() > mediaBytesLimit - written) return false
                            out.write(buf, 0, n)
                            written += n
                        }
                    }
                }
                zip.putNextEntry(ZipEntry(entry.entryName))
                val md = if (digest != null) MessageDigest.getInstance("SHA-256") else null
                spool.inputStream().use { inp ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        zip.write(buf, 0, n)
                        md?.update(buf, 0, n)
                    }
                }
                zip.closeEntry()
                md?.let {
                    checksums[entry.entryName] = it.digest().joinToString("") { b -> "%02x".format(b) }
                }
                return true
            } catch (t: Throwable) {
                return false
            } finally {
                spool.delete()
            }
        }

        // 条目顺序：manifest 最后写（checksums 已收齐）
        settingsJson?.let { putEntry("settings.json", it.toByteArray(Charsets.UTF_8)) }
        trips.forEach { t ->
            putEntry(
                "trips/${t.trip.id}.json",
                IoCodecs.json.encodeToString(TripEnvelope.serializer(), t).toByteArray(Charsets.UTF_8),
            )
        }
        routes.forEach { r ->
            putEntry(
                "planned_routes/${r.plannedRoute.id ?: "route"}.json",
                IoCodecs.json.encodeToString(PlannedRouteEnvelope.serializer(), r).toByteArray(Charsets.UTF_8),
            )
        }
        putEntry("README.txt", readme.toByteArray(Charsets.UTF_8))

        // F-IO-10：媒体条目写在 manifest 之前，校验和随之登记进 manifest.checksums（key 即条目清单）
        val mediaWritten = media.count { putMedia(it) }

        // L-10：checksums.toMap() 是快照，否则随后 putEntry("manifest.json") 会往同一个可变
        // map 再加一项，导致内存里的 manifest 与刚写进包的字节不一致。
        val manifest = BackupManifest(
            exportedAt = IoCodecs.toIso(exportedAtMs),
            generator = generator,
            crs = crs,
            counts = BackupCounts(
                trips = trips.size,
                plannedRoutes = routes.size,
                mediaFiles = mediaWritten,
                // 健康样本条数（可穿戴健康设备落到运动记录；D-78）
                healthSamples = trips.sumOf { it.trip.health?.samples?.size ?: 0 },
            ),
            options = BackupOptions(
                containsMedia = mediaWritten > 0,
                settingsIncluded = settingsJson != null,
                checksumsIncluded = includeChecksums,
            ),
            checksumAlgorithm = if (includeChecksums) "SHA-256" else null,
            checksums = checksums.toMap(),
        )
        putEntry(
            MANIFEST_ENTRY,
            IoCodecs.json.encodeToString(BackupManifest.serializer(), manifest).toByteArray(Charsets.UTF_8),
        )
        return manifest
    }

    /**
     * F-IO-10：媒体 ZIP 条目名 `media/<id>.<ext>`。
     * id 含路径穿越特征（/ \ .. : 控制符、空）一律拒绝返回 null（写侧防线，与读侧
     * [BackupReader.validatePath] 同源）；ext 只保留字母数字，缺失/非法降级为 bin。
     */
    fun mediaEntryName(id: String, ext: String): String? {
        if (id.isBlank()) return null
        if (id.any { c -> c == '/' || c == '\\' || c == ':' || c < ' ' } || id.contains("..")) return null
        val normalized = ext.lowercase(Locale.ROOT)
        val safeExt = if (normalized.isNotEmpty() && normalized.length <= 8 &&
            normalized.all { it.isLetterOrDigit() }
        ) normalized else "bin"
        val candidate = "$MEDIA_DIR/$id.$safeExt"
        return if (BackupReader.validatePath(candidate) != null) null else candidate
    }

    /** 从媒体引用的文件名 / URI / 类型推断扩展名（交给 [mediaEntryName] 再清洗） */
    fun mediaExtension(fileName: String?, uri: String?, mediaType: String?): String {
        val fromName = fileName?.substringAfterLast('.', "")?.takeIf { it.isNotBlank() && it.length <= 8 }
        val fromUri = uri?.substringBefore('?')?.substringBefore('#')?.substringAfterLast('.', "")
            ?.takeIf { it.isNotBlank() && it.length <= 8 }
        return fromName ?: fromUri ?: if (mediaType == "VIDEO") "mp4" else "jpg"
    }

    /**
     * F-IO-10 导入侧：把备份包 `media/` 条目流式解到 [destDir]（App 私有目录），
     * 返回 mediaId → 可重建引用的 file URI。ZipInputStream 边读边写、不整块进内存；
     * 复用 [BackupReader.validatePath] 拒绝路径穿越，单文件受 [maxBytesPerFile] 约束（超限丢弃）。
     * 找不到 / 解压失败的条目直接跳过（调用方据此保留原 URI，绝不崩溃）。
     */
    fun extractMedia(
        zipInput: InputStream,
        destDir: File,
        maxBytesPerFile: Long = MAX_MEDIA_FILE_BYTES,
        maxTotalBytes: Long = BackupReader.MAX_TOTAL_BYTES,
    ): Map<String, String> {
        if (!destDir.isDirectory && !destDir.mkdirs()) return emptyMap()
        val restored = mutableMapOf<String, String>()
        val buf = ByteArray(64 * 1024)
        var totalBytes = 0L
        val zip = ZipInputStream(zipInput.buffered())
        try {
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (!entry.isDirectory && name.startsWith("$MEDIA_DIR/") &&
                    BackupReader.validatePath(name) == null
                ) {
                    val simple = name.removePrefix("$MEDIA_DIR/")
                    val mediaId = simple.substringBeforeLast('.', simple)
                    val target = File(destDir, simple)
                    val inRoot = target.canonicalPath.startsWith(destDir.canonicalPath + File.separator)
                    if (mediaId.isNotBlank() && !simple.contains('/') && !simple.contains('\\') && inRoot) {
                        var written = 0L
                        var overflow = false
                        try {
                            FileOutputStream(target).use { out ->
                                while (true) {
                                    val n = zip.read(buf)
                                    if (n < 0) break
                                    if (n.toLong() > maxTotalBytes - totalBytes ||
                                        written > maxBytesPerFile - n
                                    ) {
                                        overflow = true
                                        break
                                    }
                                    out.write(buf, 0, n)
                                    written += n
                                    totalBytes += n
                                }
                            }
                        } catch (t: java.io.IOException) {
                            target.delete()
                            throw t
                        }
                        if (overflow) target.delete()
                        else restored[mediaId] = target.toURI().toString()
                    }
                }
                zip.closeEntry()
            }
        } finally {
            zip.close()
        }
        return restored
    }

    /** 包内 README 默认文案（中文兜底；UI 层可传 i18n 版本，PRD 7.4 README 要求） */
    val DEFAULT_README = """
        |GoHiking 备份包说明
        |===================
        |
        |目录结构：
        |- trips/          运动记录，一条记录一个 JSON 文件（schema: gohiking.trip）
        |- planned_routes/ 计划线路，一条一个 JSON（schema: gohiking.planned_route）
        |- settings.json   应用设置备份（导入时默认不生效）
        |- manifest.json   备份元信息与逐文件 SHA-256 校验和
        |
        |健康数据：trips/<id>.json 里含 health 段（设备健康数据，可缺省）。
        |坐标系：所有坐标为 GCJ-02（高德坐标系）。GPX 互操作导出恒为 WGS-84，与本包无关。
        |轨迹点编码：trackPoints.fields 数组与 values 每行的列一一对应（紧凑数组编码）。
        |海拔/步数来源枚举：altitudeSource（BAROMETER_FUSED / GPS_ONLY / MANUAL_CALIBRATED）、
        |stepSource（SENSOR_COUNTER / SENSOR_DETECTOR / ACCEL_ALGORITHM / MANUAL / UNAVAILABLE /
        |WEARABLE —— WEARABLE = 仲裁选中了**设备步数**，见 PRD F-WEAR-33）。
        |
        |本文件为个人运动数据，不含任何账号或设备标识。
        |开源仓库：https://github.com/hxzhang2000/GoHiking
    """.trimIndent()
}

/** 单个 JSON 文件解析（单条 JSON 与 ZIP 内条目共用；PRD 7.5 兼容规则） */
object IoParser {

    fun parse(name: String, bytes: ByteArray): ParsedFile {
        val text = bytes.toString(Charsets.UTF_8)
        return try {
            val obj = IoCodecs.json.parseToJsonElement(text).jsonObject
            val schema = (obj["schema"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            val version = (obj["schemaVersion"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "1.0"
            val major = version.substringBefore('.').toIntOrNull()
                ?: return ParsedFile.Invalid(
                    name,
                    ImportReasonCode.SCHEMA_VERSION_INVALID,
                    arg = version,
                )
            if (major > TripEnvelope.SUPPORTED_MAJOR) {
                return ParsedFile.Invalid(
                    name,
                    ImportReasonCode.SCHEMA_TOO_NEW,
                    arg = version,
                )
            }
            when (schema) {
                TripEnvelope.SCHEMA -> ParsedFile.TripFile(name,
                    IoCodecs.json.decodeFromString(TripEnvelope.serializer(), text))
                PlannedRouteEnvelope.SCHEMA -> ParsedFile.RouteFile(name,
                    IoCodecs.json.decodeFromString(PlannedRouteEnvelope.serializer(), text))
                else -> ParsedFile.Invalid(
                    name,
                    ImportReasonCode.SCHEMA_UNKNOWN,
                    arg = schema ?: "",
                )
            }
        } catch (t: Throwable) {
            ParsedFile.Invalid(
                name,
                ImportReasonCode.PARSE_FAILED,
                arg = t.message ?: t::class.java.simpleName,
            )
        }
    }
}

object BackupReader {

    /** F-IO-61：解压后总大小 2 GB / 条目数 10000 上限 */
    const val MAX_TOTAL_BYTES: Long = 2L * 1024 * 1024 * 1024
    const val MAX_ENTRIES: Int = 10_000
    const val MAX_JSON_ENTRY_BYTES: Long = 64L * 1024 * 1024

    data class Contents(
        val manifest: BackupManifest?,
        val trips: List<ParsedFile.TripFile>,
        val routes: List<ParsedFile.RouteFile>,
        val invalid: List<ParsedFile.Invalid>,
        val settingsJson: String?,
        val mediaFileNames: List<String>,
        val warnings: List<ImportWarning>,
        val fatalReason: ImportReasonCode? = null,
    )

    /** 读取并解析备份包：ZIP Slip/Bomb 防护 + manifest 校验和核验 + counts 比对（F-IO-25/60/61/62） */
    fun read(input: InputStream): Contents {
        val raw = collectEntries(input)
        raw.aborted?.let { code ->
            return Contents(
                manifest = null,
                trips = emptyList(),
                routes = emptyList(),
                invalid = listOf(ParsedFile.Invalid(MANIFEST_ENTRY, ImportReasonCode.BACKUP_LIMIT, code.name)),
                settingsJson = null,
                mediaFileNames = emptyList(),
                warnings = raw.warnings,
                fatalReason = ImportReasonCode.BACKUP_LIMIT,
            )
        }
        val manifest = raw.manifest
        val mismatched = mutableSetOf<String>()
        val unverified = mutableListOf<String>()
        if (manifest != null && manifest.options.checksumsIncluded &&
            manifest.checksumAlgorithm == "SHA-256" && manifest.checksums.isNotEmpty()
        ) {
            for ((name, expected) in manifest.checksums) {
                // manifest.json 的校验和写在它自己里面，结构上无法自核验。这不算漏洞：
                // 包内 manifest 与它记录的 checksums 是同一份字节，任何一方被改动都会让
                // 其余条目的核验结果对不上，所以「其余全部通过」即等价于 manifest 未被篡改。
                if (name == MANIFEST_ENTRY) continue
                // L-09：原实现是 `?: continue` —— 校验和缺失即静默放行，等于校验可被绕过。
                // 同时它只看 raw.entries（仅 trips/ 与 planned_routes/ 下的 JSON），
                // settings.json / README.txt 的校验和从未被核验过。这里补上 extraBytes，
                // 并把「声明了却验不到」显式暴露为 CHECKSUM_UNVERIFIED 提示。
                // F-IO-10：媒体条目在 collectEntries 里流式算出的 digest（不落内存）也在 mediaDigests。
                val actual = raw.mediaDigests[name]
                    ?: (raw.entries[name] ?: raw.extraBytes[name])?.let { sha256(it) }
                if (actual == null) {
                    Timber.w("备份条目 %s 声明了校验和但包内不存在，无法核验", name)
                    unverified.add(name)
                    continue
                }
                if (!actual.equals(expected, ignoreCase = true)) mismatched.add(name)
            }
        }
        val checksummedNames = raw.entries.keys + raw.extraBytes.keys + raw.mediaDigests.keys
        val undeclaredChecksums = manifest?.takeIf { it.options.checksumsIncluded }
            ?.checksums?.keys?.let { declared -> checksummedNames.filterNot { it in declared } }
            .orEmpty()
        val checksumMetadataInvalid = manifest != null && manifest.options.checksumsIncluded &&
            (manifest.checksumAlgorithm != "SHA-256" || manifest.checksums.isEmpty() ||
                undeclaredChecksums.isNotEmpty())
        if (checksumMetadataInvalid) {
            return Contents(
                manifest = manifest,
                trips = emptyList(),
                routes = emptyList(),
                invalid = listOf(
                    ParsedFile.Invalid(MANIFEST_ENTRY, ImportReasonCode.CHECKSUM_UNVERIFIED)
                ),
                settingsJson = null,
                mediaFileNames = emptyList(),
                warnings = raw.warnings,
                fatalReason = ImportReasonCode.CHECKSUM_UNVERIFIED,
            )
        }
        val mismatchedMedia = raw.mediaDigests.keys.filter { it in mismatched }
        if (mismatchedMedia.isNotEmpty()) {
            return Contents(
                manifest = manifest,
                trips = emptyList(),
                routes = emptyList(),
                invalid = mismatchedMedia.map {
                    ParsedFile.Invalid(it, ImportReasonCode.CHECKSUM_MISMATCH)
                },
                settingsJson = null,
                mediaFileNames = emptyList(),
                warnings = raw.warnings,
                fatalReason = ImportReasonCode.CHECKSUM_MISMATCH,
            )
        }
        val trips = mutableListOf<ParsedFile.TripFile>()
        val routes = mutableListOf<ParsedFile.RouteFile>()
        val invalid = mutableListOf<ParsedFile.Invalid>()
        for ((name, bytes) in raw.entries) {
            if (name in mismatched) {
                invalid.add(ParsedFile.Invalid(name, ImportReasonCode.CHECKSUM_MISMATCH))
                continue
            }
            // L-08：只有数据目录（trips/、planned_routes/）下的条目才计入报告。
            // 原实现把包里**任意** *.json 都当待导入文件，README 旁注、第三方工具产物等
            // 无关 JSON 解析不出 gohiking schema 是正常现象，却被以 SCHEMA_UNKNOWN
            // 塞进「失败」列表，用户会误以为导入坏了。
            // 注意只过滤「失败」：能解析成 gohiking 数据的条目无论放在哪儿都照常导入。
            val isDataEntry = DATA_DIR_PREFIXES.any { name.startsWith(it) }
            when (val parsed = IoParser.parse(name, bytes)) {
                is ParsedFile.TripFile -> trips.add(parsed)
                is ParsedFile.RouteFile -> routes.add(parsed)
                is ParsedFile.Invalid ->
                    if (isDataEntry) invalid.add(parsed)
                    else Timber.d("忽略非数据目录条目 %s（%s）", name, parsed.code)
            }
        }
        val warnings = raw.warnings.toMutableList()
        if (unverified.isNotEmpty()) {
            warnings.add(
                ImportWarning(
                    code = ImportWarningCode.CHECKSUM_UNVERIFIED,
                    args = listOf(unverified.joinToString(", ")),
                )
            )
        }
        manifest?.let { m ->
            if (m.counts.trips != trips.size || m.counts.plannedRoutes != routes.size) {
                warnings.add(
                    ImportWarning(
                        code = ImportWarningCode.MANIFEST_COUNT_MISMATCH,
                        args = listOf(
                            m.counts.trips.toString(),
                            m.counts.plannedRoutes.toString(),
                            trips.size.toString(),
                            routes.size.toString(),
                        ),
                    )
                )
            }
        }
        return Contents(
            manifest = manifest,
            trips = trips,
            routes = routes,
            invalid = invalid + raw.invalid,
            settingsJson = raw.settingsJson,
            mediaFileNames = raw.mediaNames,
            warnings = warnings,
        )
    }

    private class RawEntries(
        val manifest: BackupManifest?,
        val entries: Map<String, ByteArray>,
        val settingsJson: String?,
        val mediaNames: List<String>,
        val invalid: List<ParsedFile.Invalid>,
        val warnings: List<ImportWarning>,
        /**
         * 不参与导入、但 manifest 为它们登记了校验和的小文件（settings.json、README.txt 等）。
         * L-09：没有它，这些条目的校验和从未被核验过（原实现 `?: continue` 直接跳过）。
         */
        val extraBytes: Map<String, ByteArray> = emptyMap(),
        /**
         * F-IO-10：media/ 条目流式算出的 SHA-256（仅 32 字节 digest，不落内存）。
         * 让 manifest 为媒体条目登记的校验和在导入侧也真能核验。
         */
        val mediaDigests: Map<String, String> = emptyMap(),
        val aborted: ImportWarningCode? = null,
    )

    private fun collectEntries(input: InputStream): RawEntries {
        var manifest: BackupManifest? = null
        val entries = mutableMapOf<String, ByteArray>()
        val extraBytes = mutableMapOf<String, ByteArray>()
        val invalid = mutableListOf<ParsedFile.Invalid>()
        val warnings = mutableListOf<ImportWarning>()
        val mediaNames = mutableListOf<String>()
        val mediaDigests = mutableMapOf<String, String>()
        var settingsJson: String? = null
        var totalBytes = 0L
        var entryCount = 0
        var aborted: ImportWarningCode? = null

        // Kotlin 2.1 不允许在 inline lambda（use）里 break/continue → 手动管理关闭
        val zip = ZipInputStream(input.buffered())
        try {
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ENTRIES) {
                    warnings.add(
                        ImportWarning(
                            code = ImportWarningCode.ENTRY_LIMIT,
                            args = listOf(MAX_ENTRIES.toString()),
                        )
                    )
                    aborted = ImportWarningCode.ENTRY_LIMIT
                    break
                }
                val name = entry.name
                val pathError = validatePath(name)
                if (pathError != null) {
                    invalid.add(
                        ParsedFile.Invalid(name, ImportReasonCode.UNSAFE_ENTRY, arg = pathError)
                    )
                    zip.closeEntry()
                    continue
                }
                if (entry.isDirectory) {
                    zip.closeEntry()
                    continue
                }
                // N-20：media/ 条目**只需要文件名**（mediaFileNames 仅用于报告备份里
                // 带了哪些照片），但原实现照样把整个条目读进 ByteArrayOutputStream，
                // 读完还直接丢掉。备份体积上限是 MAX_TOTAL_BYTES（GB 级），而 Android
                // App 堆通常只有 128~512MB —— 导入任何带照片的备份都会 OOM。
                // 这里改为「只推进流、不落内存」，总量闸门照旧生效。
                if (name.startsWith("media/")) {
                    mediaNames.add(name.removePrefix("media/"))
                    val sink = ByteArray(64 * 1024)
                    // F-IO-10：顺带流式算 SHA-256（仅留 digest），使含媒体备份的 manifest
                    // 校验和在导入侧也可核验，仍不把媒体字节读进内存。
                    val md = MessageDigest.getInstance("SHA-256")
                    var hitLimit = false
                    while (true) {
                        val n = zip.read(sink)
                        if (n < 0) break
                        totalBytes += n
                        if (totalBytes > MAX_TOTAL_BYTES) {
                            hitLimit = true
                            break
                        }
                        md.update(sink, 0, n)
                    }
                    if (hitLimit) {
                        warnings.add(ImportWarning(code = ImportWarningCode.SIZE_LIMIT))
                        aborted = ImportWarningCode.SIZE_LIMIT
                        break
                    }
                    mediaDigests[name] = md.digest().joinToString("") { b -> "%02x".format(b) }
                    zip.closeEntry()
                    continue
                }

                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(64 * 1024)
                var overflow = false
                var entryTooLarge = false
                while (true) {
                    val n = zip.read(chunk)
                    if (n < 0) break
                    totalBytes += n
                    if (totalBytes > MAX_TOTAL_BYTES) {
                        overflow = true
                        break
                    }
                    if (buf.size().toLong() + n > MAX_JSON_ENTRY_BYTES) {
                        entryTooLarge = true
                    } else {
                        buf.write(chunk, 0, n)
                    }
                }
                if (overflow) {
                    warnings.add(ImportWarning(code = ImportWarningCode.SIZE_LIMIT))
                    aborted = ImportWarningCode.SIZE_LIMIT
                    break
                }
                if (entryTooLarge) {
                    invalid.add(
                        ParsedFile.Invalid(name, ImportReasonCode.PARSE_FAILED, "ENTRY_SIZE_LIMIT")
                    )
                    zip.closeEntry()
                    continue
                }
                val bytes = buf.toByteArray()
                when {
                    name == MANIFEST_ENTRY -> try {
                        manifest = IoCodecs.json.decodeFromString(BackupManifest.serializer(),
                            bytes.toString(Charsets.UTF_8))
                    } catch (t: Throwable) {
                        warnings.add(
                            ImportWarning(
                                code = ImportWarningCode.MANIFEST_PARSE_FAILED,
                                args = listOf(t.message ?: t::class.java.simpleName),
                            )
                        )
                    }
                    name == "settings.json" -> {
                        settingsJson = bytes.toString(Charsets.UTF_8)
                        extraBytes[name] = bytes
                    }
                    // media/ 已在上面处理（只登记文件名与 digest，不读入内存，N-20）
                    name.endsWith(".json") -> entries[name] = bytes
                    // L-09：体积可控的非数据条目留着字节，供校验和核验（README.txt 等）
                    name.endsWith(".txt") -> extraBytes[name] = bytes
                    // 其余忽略
                }
                zip.closeEntry()
            }
        } finally {
            zip.close()
        }
        return RawEntries(
            manifest = manifest,
            entries = entries,
            settingsJson = settingsJson,
            mediaNames = mediaNames,
            invalid = invalid,
            warnings = warnings,
            extraBytes = extraBytes,
            mediaDigests = mediaDigests,
            aborted = aborted,
        )
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** F-IO-60：拒绝绝对路径、盘符、反斜杠与 `..` 穿越。返回原因 token（非用户可见文案） */
    internal fun validatePath(name: String): String? = when {
        name.isBlank() -> PathErrorToken.EMPTY
        name.startsWith('/') -> PathErrorToken.ABSOLUTE
        name.startsWith("\\\\") -> PathErrorToken.UNC
        name.contains(':') -> PathErrorToken.DRIVE
        name.split('/', '\\').any { it == ".." } -> PathErrorToken.TRAVERSAL
        else -> null
    }

    /** 路径安全的原因 token（H-09：文案由 UI 层按 R.string.imp_path_* 本地化） */
    object PathErrorToken {
        const val EMPTY = "EMPTY"
        const val ABSOLUTE = "ABSOLUTE"
        const val UNC = "UNC"
        const val DRIVE = "DRIVE"
        const val TRAVERSAL = "TRAVERSAL"
    }
}
