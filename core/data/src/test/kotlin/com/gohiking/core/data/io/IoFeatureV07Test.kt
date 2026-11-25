package com.gohiking.core.data.io

import com.gohiking.core.database.entity.MediaRefEntity
import com.gohiking.core.database.entity.TrackPointEntity
import com.gohiking.core.location.crs.CoordinateConverter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.7.0 补齐：批量导出 / GPX 接线 / 媒体备份（F-IO-10）/ 分享导入（F-IO-23）/ 幂等。
 * 全部纯 JVM 逻辑，复用现有 FakeSink 等测试替身，不依赖 Android framework / Room。
 */
class IoFeatureV07Test {

    private fun pt(seg: Int, seq: Int, lat: Double, lng: Double) = TrackPointEntity(
        id = 0, tripId = "t1", segmentIndex = seg, seq = seq, timestamp = 1_700_000_000_000L,
        latitude = lat, longitude = lng, altitude = 120.5, accuracy = null,
        speedMps = null, bearing = null, quality = 0, distanceM = null,
    )

    // ---- 批量导出（F-IO 批量）----

    @Test
    fun `emitTripBatch empty selection returns zero and never emits`() = runTest {
        var total = -1
        var emitCount = 0
        val n = emitTripBatch(emptyList(), { total = it }) { _, _ -> emitCount++ }
        assertEquals(0, n)
        assertEquals(0, total) // 空集合仍先行报告总数 0
        assertEquals(0, emitCount)
    }

    @Test
    fun `emitTripBatch counts items and writes exact JSON bytes per file`() = runTest {
        val payload = IoCodecs.json.encodeToString(
            TripEnvelope.serializer(),
            TripJsonExporter.export(
                FakeSink.makeTrip("t1").trip, emptyList(), emptyList(), emptyList(), crs = "GCJ-02",
            ),
        ).toByteArray(Charsets.UTF_8)
        val items = listOf("a.json" to payload, "b.json" to payload, "c.json" to payload)
        var total = -1
        val seen = mutableListOf<Pair<String, ByteArray>>()
        val n = emitTripBatch(items, { total = it }) { name, write ->
            val buf = ByteArrayOutputStream()
            write(buf) // 复用单条 JSON 格式的写出回调
            seen += name to buf.toByteArray()
        }
        assertEquals(3, n)
        assertEquals(3, total)
        assertEquals(listOf("a.json", "b.json", "c.json"), seen.map { it.first })
        assertTrue("每条都应写出完整 JSON 字节", seen.all { it.second.contentEquals(payload) })
    }

    // ---- GPX 内容（writeTripGpx 复用 GpxExporter）----

    @Test
    fun `GPX export is WGS-84 with one trkseg per segment and no extensions`() {
        val trip = FakeSink.makeTrip("t1").trip
        val gpx = GpxExporter.export(
            trip,
            listOf(pt(0, 1, 39.9, 116.4), pt(0, 2, 39.91, 116.41), pt(1, 1, 39.92, 116.42)),
            emptyList(),
        ) { "" }
        // 逐点 GCJ-02 → WGS-84：输出坐标等于转换器结果，且不等于原始 GCJ-02 输入
        val (wLat, wLng) = CoordinateConverter.gcj02ToWgs84(39.9, 116.4)
        assertTrue(gpx.contains("lat=\"$wLat\" lon=\"$wLng\""))
        assertFalse(gpx.contains("lat=\"39.9\" lon=\"116.4\""))
        assertTrue(gpx.contains("version=\"1.1\"")) // GPX 1.1（WGS-84 基准）
        assertEquals(2, Regex("<trkseg>").findAll(gpx).count()) // 每 segment 一个 trkseg
        assertFalse(gpx.contains("<extensions>")) // F-IO-15 不写自定义扩展
    }

    @Test
    fun `GPX text escape removes XML 1 point 0 illegal control characters`() {
        val escaped = GpxExporter.escape("a\u0000b\u0001c\td\ne\rf\uFFFDg")
        assertEquals("abc\td\ne\rf\uFFFDg", escaped)
        assertEquals("😀", GpxExporter.escape("😀"))
    }

    // ---- 媒体条目命名 / 路径穿越拒绝（F-IO-10 写侧）----

    @Test
    fun `media entry names are safe and reject path traversal`() {
        assertEquals("media/m1.jpg", BackupBuilder.mediaEntryName("m1", "JPG"))
        assertEquals("media/abc.bin", BackupBuilder.mediaEntryName("abc", "../etc/passwd"))
        assertNull(BackupBuilder.mediaEntryName("../evil", "jpg")) // .. 穿越
        assertNull(BackupBuilder.mediaEntryName("a/b", "jpg")) // 斜杠穿越
        assertNull(BackupBuilder.mediaEntryName("a\\b", "jpg")) // 反斜杠穿越
        assertNull(BackupBuilder.mediaEntryName("id:1", "jpg")) // 盘符/冒号
        assertNull(BackupBuilder.mediaEntryName("", "jpg")) // 空 id
    }

    // ---- 导入侧流式落地 / 路径穿越 / 单文件上限（F-IO-10 读侧）----

    @Test
    fun `extractMedia restores safe entries and rejects traversal and oversize`() {
        val dir = Files.createTempDirectory("gh-media").toFile()
        try {
            val zipBytes = ByteArrayOutputStream().let { out ->
                ZipOutputStream(out).use { zip ->
                    zip.putNextEntry(ZipEntry("media/m1.jpg"))
                    zip.write(byteArrayOf(1, 2, 3, 4))
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("media/../evil.jpg")) // 路径穿越
                    zip.write(byteArrayOf(9))
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("media/big.bin")) // 超单文件上限
                    zip.write(ByteArray(100))
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("trips/t.json")) // 非 media 目录
                    zip.write(byteArrayOf(7))
                    zip.closeEntry()
                }
                out.toByteArray()
            }
            val restored = BackupBuilder.extractMedia(
                ByteArrayInputStream(zipBytes), dir, maxBytesPerFile = 10,
            )
            assertTrue(restored.containsKey("m1"))
            assertTrue(requireNotNull(restored["m1"]).startsWith("file:")) // 可重建的 file URI
            assertTrue(File(dir, "m1.jpg").exists())
            assertFalse(restored.containsKey("evil")) // 穿越条目被拒绝
            assertFalse(File(dir, "evil.jpg").exists())
            assertFalse(restored.containsKey("big")) // 超限文件被丢弃
            assertFalse(File(dir, "big.bin").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- manifest 条目 + 默认路径零媒体 ----

    @Test
    fun `media backup registers manifest entries and default path stays media free`() {
        val media = BackupBuilder.MediaEntry(
            entryName = requireNotNull(BackupBuilder.mediaEntryName("m1", "jpg")),
            sizeBytes = 4,
            open = { ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) },
        )
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            BackupBuilder.writeWithMedia(
                zip = zip,
                trips = emptyList(),
                routes = emptyList(),
                settingsJson = null,
                includeChecksums = true,
                crs = "GCJ-02",
                generator = null,
                exportedAtMs = 1_700_000_000_000L,
                readme = "readme",
                media = listOf(media),
            )
        }
        val contents = BackupReader.read(ByteArrayInputStream(out.toByteArray()))
        val m = requireNotNull(contents.manifest)
        assertEquals(1, m.counts.mediaFiles)
        assertTrue(m.options.containsMedia)
        assertTrue("manifest 应以 checksums key 登记媒体条目清单", m.checksums.containsKey("media/m1.jpg"))
        assertTrue(contents.mediaFileNames.contains("m1.jpg"))
        // 媒体校验和在导入侧真能核验（流式 digest），不产生 unverified / mismatch
        assertFalse(contents.warnings.any { it.code == ImportWarningCode.CHECKSUM_UNVERIFIED })
        assertFalse(contents.invalid.any { it.code == ImportReasonCode.CHECKSUM_MISMATCH })

        // 默认路径（build 无媒体）与历史完全一致：manifest 不含任何媒体条目
        val plain = BackupBuilder.build(trips = emptyList(), routes = emptyList()).manifest
        assertEquals(0, plain.counts.mediaFiles)
        assertFalse(plain.options.containsMedia)
        assertTrue(plain.checksums.keys.none { it.startsWith("media/") })
    }

    @Test
    fun `oversize unknown-size media is omitted rather than truncated into backup`() {
        val media = BackupBuilder.MediaEntry(
            entryName = "media/big.bin",
            sizeBytes = null,
            open = { ByteArrayInputStream(ByteArray(32)) },
        )
        val out = ByteArrayOutputStream()
        val manifest = ZipOutputStream(out).use { zip ->
            BackupBuilder.writeWithMedia(
                zip = zip,
                trips = emptyList(),
                routes = emptyList(),
                settingsJson = null,
                includeChecksums = true,
                crs = "GCJ-02",
                generator = null,
                exportedAtMs = 0,
                readme = "readme",
                media = listOf(media),
                mediaBytesLimit = 16,
            )
        }
        assertEquals(0, manifest.counts.mediaFiles)
        assertFalse(manifest.checksums.containsKey("media/big.bin"))
        val names = java.util.zip.ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            generateSequence { zip.nextEntry }.map { it.name }.toList()
        }
        assertFalse(names.contains("media/big.bin"))
    }

    // ---- 分享 Uri 解析错误兜底（F-IO-23）----

    @Test
    fun `shared uri read failure becomes an Invalid file without crashing`() {
        val ok = TripJsonExporter.export(
            FakeSink.makeTrip("t1").trip, emptyList(), emptyList(), emptyList(), crs = "GCJ-02",
        )
        val okBytes = IoCodecs.json.encodeToString(TripEnvelope.serializer(), ok).toByteArray(Charsets.UTF_8)
        val result = parseSharedPayloads(
            listOf(
                SharedPayload.Ok("good.json", okBytes),
                SharedPayload.Failed("broken.json", "openInputStream unavailable"),
            )
        )
        assertEquals(1, result.files.filterIsInstance<ParsedFile.TripFile>().size)
        val invalid = result.files.filterIsInstance<ParsedFile.Invalid>()
        assertEquals(1, invalid.size)
        assertEquals("broken.json", invalid[0].name)
        assertEquals(ImportReasonCode.PARSE_FAILED, invalid[0].code) // 走现有 ImportMessages 机制
        assertEquals("openInputStream unavailable", invalid[0].arg)
        assertEquals(okBytes.size.toLong(), result.totalBytes) // 体积合计只算成功读入的字节
    }

    // ---- 媒体引用重建 + 导入幂等 ----

    @Test
    fun `restored media rewrites uri, missing media keeps original, import is idempotent`() = runTest {
        val sink = FakeSink().also { it.seedTrip(FakeSink.makeTrip("t1")) }
        val eng = ImportEngine(sink)
        val envelope = TripJsonExporter.export(
            FakeSink.makeTrip("t1").trip, emptyList(), emptyList(),
            listOf(
                MediaRefEntity(
                    id = "m1", tripId = "t1", uri = "content://old/photo",
                    fileName = "p.jpg", note = null, mediaType = "IMAGE", timestamp = 0,
                    latitude = null, longitude = null, durationMs = null, sizeBytes = null,
                )
            ),
            crs = "GCJ-02",
        )
        val file = ParsedFile.TripFile("t.json", envelope)
        // 命中落地媒体 → 重建引用为 file URI
        val rewritten = eng.toTripBundle(envelope, mapOf("m1" to "file:/imported/m1.jpg"))
        assertEquals("file:/imported/m1.jpg", rewritten.media[0].uri)
        // 未命中（原 URI 找不到 / 备份不含媒体）→ 保留原引用、不崩溃
        val kept = eng.toTripBundle(envelope)
        assertEquals("content://old/photo", kept.media[0].uri)
        // 幂等：带 restoredMedia 默认参数后，默认 SKIP 重复导入仍不产生重复数据
        val report = eng.execute(listOf(file), policy = ConflictPolicy.SKIP)
        assertEquals(0, report.imported)
        assertEquals(1, report.skipped)
        assertEquals(1, sink.trips.size)
    }
}
