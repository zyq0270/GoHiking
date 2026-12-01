package com.gohiking.core.data.media

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.gohiking.core.database.dao.MediaDao
import com.gohiking.core.database.entity.MediaIndexEntity
import com.gohiking.core.location.crs.CoordinateConverter
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * 是否可以跳过这一行的 EXIF 重读（**纯函数**，便于 JVM 单测）。
 *
 * 跳过需要同时满足：
 * ① 不是强制全量重扫（用户点了「重新扫描」）；
 * ② 这一行以前扫过；
 * ③ 文件没变（`dateModifiedMs` 相同）；
 * ④ **上次扫描的位置结论可信**（`scanTrusted`）。
 *
 * ④ 是 2026-11-10 真机反馈带来的修正：Android 10+ 未授 `ACCESS_MEDIA_LOCATION` 时，
 * 系统会**隐藏**照片里的位置 —— 这种「没读到」**不能**当作「这张照片没有位置」缓存下来，
 * 否则用户后来授权了权限，扫描仍会把这些行跳过，照片永远上不了图。
 *
 * @param oldDateModifiedMs 缓存里这一行上次扫描时的 `dateModifiedMs`；null = 没扫过
 * @param oldScanTrusted 缓存里这一行的位置结论是否可信
 * @param newDateModifiedMs 本次 MediaStore 读到的 `dateModifiedMs`
 * @param force 是否强制全量重读
 */
internal fun canSkipExifRead(
    oldDateModifiedMs: Long?,
    oldScanTrusted: Boolean,
    newDateModifiedMs: Long,
    force: Boolean,
): Boolean {
    if (force) return false
    if (oldDateModifiedMs == null) return false
    if (oldDateModifiedMs != newDateModifiedMs) return false
    return oldScanTrusted
}

/**
 * 全库媒体扫描（F-MEDIA-01/02/03/05/09，DEV §3.1.1 ②）。
 *
 * 位置来源优先级（F-MEDIA-02）：MediaStore LATITUDE/LONGITUDE（旧设备）→ EXIF GPS → 无位置忽略。
 * 坐标系（F-MEDIA-03）：EXIF/MediaStore 的 GPS 是 WGS-84，写入 media_index 时**一次转换**成
 * GCJ-02（latGcj02/lngGcj02），WGS-84 原值同时保留（latWgs84/lngWgs84）。
 * 精度（F-MEDIA-05）：未授 ACCESS_MEDIA_LOCATION 时位置被系统模糊到 ~1km，isApproximate = true。
 * 增量（F-MEDIA-09）：按复合主键 (mediaStoreId, mediaType) + dateModifiedMs 比对，只重读新增/
 * 修改条目的 EXIF；MediaStore 已删除的条目同步从缓存移除。
 *
 * ⚠ **可信度（2026-11-10 真机反馈修正）**：Android 10+ 未授 ACCESS_MEDIA_LOCATION 时，
 * 系统会**隐藏**照片里的位置 —— 此时"读不到"**不等于**"没有"。因此落库时记录
 * `scanTrusted`（本次扫描是否持有精确位置权限）；**只有可信的那次扫描**写下的结论
 * 才允许被增量跳过，否则下次必须重读 EXIF。详见 [MediaIndexEntity.scanTrusted]。
 */
@Singleton
class MediaScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mediaDao: MediaDao,
) {

    data class ScanProgress(val scanned: Int, val total: Int)

    /**
     * **分批落库的批大小**（2026-11-10 真机崩溃修复）。
     *
     * 七千张照片原先是「全部读完再一次性 upsert」：内存峰值高，而且扫描中途挂掉时
     * **一条都没落库**，下次进来又从第一张重读 → 又崩一次。改成小批落库后，
     * 已扫过的部分立刻生效，下次只补没扫完的那几张。
     */
    private val writeBatchSize = 200

    data class Result(
        val scanned: Int,
        val added: Int,
        val updated: Int,
        val removed: Int,
        val located: Int,
        val approximate: Int,
        /** 本次真正重读了 EXIF 的条目数（其余为增量跳过） */
        val reread: Int,
        /**
         * 本次**未做删除同步**（有表查询失败或部分授权 ⇒ 扫描结果不完整 ⇒ 跳过避免误删）。
         *
         * ⚠ 第三轮审阅修复（N-DATA-05）：跳过原因此前只留在日志里，UI 无法向用户解释
         *   「为什么照片看着没更新」⇒ 回传这个标志让 UI 能弹一次性说明。
         */
        val deletionSyncSkipped: Boolean,
    )

    /** 一条 MediaStore 命中（扫描中间产物，未落库） */
    private data class StoreRow(
        val mediaStoreId: Long,
        val mediaType: String, // IMAGE / VIDEO
        val uri: Uri,
        val dateModifiedMs: Long,
        val dateTakenMs: Long?,
        val durationMs: Long?,
        val sizeBytes: Long?,
    )

    /**
     * 增量扫描并写 media_index。[hasMediaLocationPermission] 决定 EXIF 是否为原始 GPS 与
     * isApproximate / scanTrusted 标记（F-MEDIA-05）。[onProgress] 在 IO 线程回调（F-MEDIA-08 异步不阻塞 UI）。
     *
     * [force] = true 时**忽略增量指纹，全量重读**（用户手动「重新扫描」或重建索引用）。
     */
    /**
     * @param hasMediaLocationPermission 是否持有 `ACCESS_MEDIA_LOCATION`（决定位置结论是否可信）。
     * @param partialAccess 是否只有**部分媒体访问**（Android 14+「选择照片」模式）。
     *   ⚠⚠ **审查修复**：部分授权下 `queryStore()` 只返回用户勾选的那一小批，
     *   而「库里有、这次没扫到 = 已被删除」这条推论的前提（**扫描结果完整**）不成立
     *   ⇒ 照常删除同步会把未勾选照片的索引**全部删掉**（照片地图一夜变空，且不能自愈）。
     *   ⇒ `partialAccess == true` 时**跳过删除同步**（与 `anyTableFailed` 同等处理）。
     * @param force 忽略增量指纹、全量重读 EXIF（用户手动「重新扫描」用）。
     */
    suspend fun rescan(
        hasMediaLocationPermission: Boolean,
        force: Boolean = false,
        partialAccess: Boolean = false,
        onProgress: (suspend (ScanProgress) -> Unit)? = null,
    ): Result = withContext(Dispatchers.IO) {
        val (rows, anyTableFailed) = queryStore()

        // DB 侧现有指纹：key=(id, type) -> 行（F-MEDIA-09 比对基准）
        val oldKeys = mediaDao.indexKeys().associateBy { it.mediaStoreId to it.mediaType }

        var added = 0
        var updated = 0
        var located = 0
        var approximate = 0
        val seenKeys = HashSet<Pair<Long, String>>(rows.size)
        val toWrite = ArrayList<MediaIndexEntity>(writeBatchSize)
        var reread = 0

        rows.forEachIndexed { index, row ->
            val key = row.mediaStoreId to row.mediaType
            seenKeys.add(key)
            val old = oldKeys[key]
            // 跳过条件：**内容没变 且 上次扫描的位置结论可信**。
            //
            // 2026-11-10 真机反馈修正：旧实现只看 `dateModifiedMs`，于是「当初没授
            // ACCESS_MEDIA_LOCATION 时扫出来的空位置」被永久缓存 —— 用户后来授权了，
            // 扫描仍把这些行跳过，照片地图一直显示「未找到带位置信息的照片或视频」。
            // 现在多一个条件 `scanTrusted`：只有**持有精确位置权限**的那次扫描写下的
            // 结论才算数；没权限时写下的行下次一律重读（v6 迁移把旧行全置 0，正好全量重读一次）。
            if (canSkipExifRead(old?.dateModifiedMs, old?.scanTrusted == true, row.dateModifiedMs, force)) {
                return@forEachIndexed // 未变化且结论可信，跳过 EXIF 重读（F-MEDIA-09）
            }
            val entity = buildEntity(row, hasMediaLocationPermission)
            if (entity.latGcj02 != null) located++
            if (entity.isApproximate) approximate++
            toWrite.add(entity)
            if (old == null) added++ else updated++
            reread++
            // ⚠ **分批落库**（2026-11-10 真机崩溃修复）：
            // 原来是把七千条全部攒完再一次性 upsert —— 内存峰值高，而且**在全部读完之前
            // 一条都没落库**：扫描中途 OOM / 被杀，下次进来又是「从第一张重读」，于是又崩一次。
            // 现在每 [writeBatchSize] 条落一次库：内存有界，且已扫过的部分**落库即生效**，
            // 下次进来靠增量比对只补没扫完的那几张，**不会重演整轮扫描**。
            if (toWrite.size >= writeBatchSize) {
                mediaDao.upsertIndex(toWrite)
                toWrite.clear()
            }
            if (onProgress != null && (index % 50 == 0 || index == rows.size - 1)) {
                onProgress(ScanProgress(index + 1, rows.size))
            }
        }
        if (toWrite.isNotEmpty()) mediaDao.upsertIndex(toWrite)

        // 已删除的媒体从缓存移除（F-MEDIA-09）
        //
        // N-23：**只要有任意一张表查询失败，就必须跳过删除同步**。
        // 删除同步的判据是「库里有、但这次没扫到 = 已被用户删掉」，而这个推论的前提是
        // 「扫描结果是完整的」。查询失败时 seenKeys 天然不完整，照常删除会把
        // 「还在、只是这次没查到」的媒体索引全部清掉；两张表都失败时更是直接清空
        // 整张 media_index —— 用户会看到照片地图一夜之间全空，且无法自愈。
        // 查询不可信时宁可留着旧数据（下次成功扫描会自愈），也绝不误删。
        //
        // ⚠ **批量删除**（2026-11-10 真机崩溃修复）：原来是一条一条 delete，
        // 七千条索引全被删掉就是七千次独立事务 —— 在真机上这是几十秒的卡顿。
        // 现在按 mediaType 分组，一次 `IN` 查询删一组。
        var removed = 0
        // ⚠ 部分授权 ⇒ 扫描结果**不完整** ⇒ 绝不能据此判定「已删除」
        val deletionTrustworthy = !anyTableFailed && !partialAccess
        if (deletionTrustworthy) {
            val staleByType = oldKeys.keys.filter { it !in seenKeys }
                .groupBy { it.second }
            staleByType.forEach { (mediaType, keys) ->
                if (keys.isEmpty()) return@forEach
                mediaDao.deleteIndexBatch(keys.map { it.first }, mediaType)
                removed += keys.size
            }
        } else {
            Timber.w(
                "本次跳过删除同步（避免误删 %d 条索引）：anyTableFailed=%s partialAccess=%s",
                oldKeys.size,
                anyTableFailed,
                partialAccess,
            )
        }

        Result(
            scanned = rows.size,
            added = added,
            updated = updated,
            removed = removed,
            located = located,
            approximate = approximate,
            reread = reread,
            deletionSyncSkipped = !deletionTrustworthy,
        )
    }

    /** queryStore 的结果：[rows] 已扫到的行，[anyTableFailed] 是否有表查询失败（N-23） */
    private data class QueryResult(val rows: List<StoreRow>, val anyTableFailed: Boolean)

    /**
     * 查询两张 MediaStore 表（image + video），F-MEDIA-01。
     *
     * N-23：原实现两张表在同一个裸循环里查，任何一张抛异常（`getColumnIndexOrThrow`
     * 在缺失列时必抛、部分 ROM 的 MediaStore 会返回损坏游标）都会让**整个**扫描失败，
     * 连另一张表扫到的数据一起丢掉。改为逐表独立容错：一张失败不影响另一张，
     * 并通过 [QueryResult.anyTableFailed] 告知调用方「本次扫描结果不完整」。
     */
    private fun queryStore(): QueryResult {
        val rows = ArrayList<StoreRow>()
        var anyTableFailed = false
        class Spec(val collection: Uri, val type: String, val projection: Array<String>)
        val specs = listOf(
            Spec(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "IMAGE",
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.DATE_TAKEN,
                    MediaStore.MediaColumns.SIZE,
                ),
            ),
            Spec(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "VIDEO",
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.DATE_TAKEN,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.Video.Media.DURATION,
                ),
            ),
        )
        for (spec in specs) {
            try {
                context.contentResolver.query(
                    spec.collection,
                    spec.projection,
                    null,
                    null,
                    null,
                )?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val modifiedCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val takenCol = c.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
                    val sizeCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val durationCol = c.getColumnIndex(MediaStore.Video.Media.DURATION)
                    while (c.moveToNext()) {
                        rows.add(
                            StoreRow(
                                mediaStoreId = c.getLong(idCol),
                                mediaType = spec.type,
                                uri = ContentUris.withAppendedId(spec.collection, c.getLong(idCol)),
                                // MediaStore DATE_MODIFIED 单位是秒；DATE_TAKEN 是毫秒
                                dateModifiedMs = c.getLong(modifiedCol) * 1000,
                                dateTakenMs = if (takenCol >= 0 && !c.isNull(takenCol)) c.getLong(takenCol) else null,
                                durationMs = if (durationCol >= 0 && !c.isNull(durationCol)) c.getLong(durationCol)
                                    else null,
                                sizeBytes = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol) else null,
                            ),
                        )
                    }
                } ?: run {
                    // 查询返回 null 也算失败（部分 ROM 在媒体库未就绪时返回 null）
                    anyTableFailed = true
                    Timber.w("MediaStore 查询返回 null type=%s", spec.type)
                }
            } catch (t: Throwable) {
                anyTableFailed = true
                Timber.e(t, "MediaStore 查询失败 type=%s", spec.type)
            }
        }
        return QueryResult(rows, anyTableFailed)
    }

    /**
     * 读 EXIF 里的 GPS 经纬度（返回 `[lat, lng]` 或 null）。
     *
     * ⚠ **为什么用 FileDescriptor 而不是 InputStream**（2026-11-10 真机崩溃修复）：
     * `ExifInterface(InputStream)` 拿到的是**流**，只能从头顺序读；照片动辄几 MB 到十几 MB，
     * 七千张照片顺序读一遍就是几十 GB 的堆分配与 GC 压力 —— 扫描到一半就 OOM，
     * 而**扫描结果在全部读完之前不会落库**，于是「下次再进这个页面」又从第一张重来、
     * 又崩一次（用户原话：「加载了7000多张图片后程序崩溃，下次再打开还是崩溃」）。
     *
     * `ExifInterface(FileDescriptor)` 走的是**可寻址**路径：只读文件头部的 EXIF 段
     * （GPS 标签本来就在头部），不把整张照片读进堆。七千张照片的内存占用因此从
     * 「照片总大小 × N」降到「每张几十 KB」。
     *
     * 降级链：① `openFileDescriptor` + `ExifInterface(FileDescriptor)`（首选）；
     * ② 部分 ROM 对 media URI 不给可寻址 FD（或照片在云端、FD 不可寻址）→ 退回
     * `openInputStream` + `ExifInterface(InputStream)`；③ 都不行 → 返回 null（该照片视为无位置）。
     */
    private fun readExifLatLong(uri: Uri): DoubleArray? {
        // ① 可寻址文件描述符（只读文件头）
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                ExifInterface(pfd.fileDescriptor).latLong
            }
        }.getOrNull()?.let { return doubleArrayOf(it[0], it[1]) }

        // ② 退回流式读取
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).latLong
            }
        }.getOrNull()?.let { return doubleArrayOf(it[0], it[1]) }

        Timber.w("EXIF 读取失败 uri=%s", uri)
        return null
    }

    /** 组装落库实体：GPS 来源优先级（F-MEDIA-02）+ WGS→GCJ 一次转换（F-MEDIA-03） */
    private fun buildEntity(row: StoreRow, hasMediaLocation: Boolean): MediaIndexEntity {
        var latWgs: Double? = null
        var lngWgs: Double? = null

        // 1) MediaStore LATITUDE/LONGITUDE：Android 9 及以下可用（Q+ 常为 null，改走 EXIF）。
        // 常量在 compileSdk 29+ 的 SDK 中已被移除，只能用列名字符串（旧设备的库里列仍在）。
        runCatching {
            context.contentResolver.query(
                row.uri,
                arrayOf("latitude", "longitude"),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val la = c.getColumnIndex("latitude")
                    val lo = c.getColumnIndex("longitude")
                    if (la >= 0 && lo >= 0 && !c.isNull(la) && !c.isNull(lo)) {
                        val a = c.getDouble(la)
                        val b = c.getDouble(lo)
                        if (a != 0.0 || b != 0.0) {
                            latWgs = a
                            lngWgs = b
                        }
                    }
                }
            }
        }

        // 2) EXIF GPS（未拿到时）。
        //
        // ⚠ Android 10+ 必须用 `MediaStore.setRequireOriginal(uri)` 标记 URI：
        // 否则 provider 可能返回**被脱敏**（抹掉 GPS 标签）的副本，EXIF 里读不到经纬度
        // —— 即使已经拿到 ACCESS_MEDIA_LOCATION 权限也一样。
        // 该方法在没有 ACCESS_MEDIA_LOCATION 时会抛 SecurityException，这里做了降级：
        // 标记失败就退回普通 URI（读不到位置，但不会让整次扫描崩掉）。
        if (latWgs == null) {
            val originalUri = runCatching {
                if (hasMediaLocation && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.setRequireOriginal(row.uri)
                } else {
                    row.uri
                }
            }.getOrElse {
                Timber.w("setRequireOriginal 失败，降级为普通 URI id=%d", row.mediaStoreId)
                row.uri
            }
            val latLong = readExifLatLong(originalUri)
            if (latLong != null) {
                latWgs = latLong[0]
                lngWgs = latLong[1]
            }
        }

        val located = latWgs != null && lngWgs != null
        val isApproximate = located && !hasMediaLocation // 无位置谈不上模糊（F-MEDIA-05）
        val (latGcj, lngGcj) = if (located) {
            // ⚠ 审查修复：STD-4-01 —— `located` 已保证两者非空 ⇒ 用显式断言代替 `!!`
            val (a, b) = CoordinateConverter.wgs84ToGcj02(
                requireNotNull(latWgs) { "located ⇒ latWgs 非空" },
                requireNotNull(lngWgs) { "located ⇒ lngWgs 非空" },
            )
            a to b
        } else {
            null to null
        }

        return MediaIndexEntity(
            mediaStoreId = row.mediaStoreId,
            mediaType = row.mediaType,
            dateModifiedMs = row.dateModifiedMs,
            uri = row.uri.toString(),
            dateTakenMs = row.dateTakenMs,
            latWgs84 = latWgs,
            lngWgs84 = lngWgs,
            latGcj02 = latGcj,
            lngGcj02 = lngGcj,
            isApproximate = isApproximate,
            // 本次扫描是否持有精确位置权限 —— 决定这行的位置结论**能不能信**
            // （没权限时系统会隐藏位置，"读不到" ≠ "没有"，见 media_index.scanTrusted）
            scanTrusted = hasMediaLocation,
            durationMs = row.durationMs,
            sizeBytes = row.sizeBytes,
            indexedAt = System.currentTimeMillis(),
        )
    }
}
