// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.app

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.gohiking.core.common.diag.GhDiagnostics
import com.gohiking.core.data.io.BackupBuilder
import com.gohiking.core.data.io.ConflictPolicy
import com.gohiking.core.data.io.FileNamer
import com.gohiking.core.data.io.GeneratorInfo
import com.gohiking.core.data.io.ImportEngine
import com.gohiking.core.data.io.ImportWarning
import com.gohiking.core.data.io.IoRepository
import com.gohiking.core.data.io.ParsedFile
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.resources.R as CoreR
import com.gohiking.feature.io.ImportPreviewDialog
import com.gohiking.feature.io.ImportReportDialog
import com.gohiking.feature.io.IoProgressDialog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 用户可见错误：携带 stringResource 的 id 与插值参数，而不是拼好的中文（H-09）。 */
internal class UserMessageError(val resId: Int, val args: List<Any?>) : RuntimeException()

/** 抛出一个用户可见错误（文案在 core/resources，占位符由 [args] 填充） */
internal fun userError(resId: Int, vararg args: Any?): Nothing = throw UserMessageError(resId, args.toList())

/** SAF 文件名（OpenableColumns.DISPLAY_NAME） */
internal fun queryDisplayName(resolver: android.content.ContentResolver, uri: Uri): String? {
    resolver.query(uri, null, null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) return cursor.getString(idx)
    }
    return null
}

private const val MAX_IMPORT_DOCUMENT_BYTES: Int = 256 * 1024 * 1024

internal fun readImportDocument(input: InputStream): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count > MAX_IMPORT_DOCUMENT_BYTES - out.size()) {
            throw IOException("import document exceeds $MAX_IMPORT_DOCUMENT_BYTES bytes")
        }
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

/** app 层提供给各 Screen 的 IO 动作入口（全部经 SAF，绝不持有 Context 之外的状态） */
internal class IoApi(
    val onExportAll: () -> Unit,
    val onBackup: () -> Unit,
    val onImport: () -> Unit,
    val onExportTrip: (String, String) -> Unit,
    val onExportRoute: (String, String) -> Unit,
    val onShareTrip: (String, String) -> Unit,
    val onExportGpx: (String, String) -> Unit,
    val onBatchExport: (Set<String>) -> Unit,
    val onExportDiagnostics: () -> Unit,
    val onSharedUris: (List<Uri>) -> Unit,
)

/** 把 IO 动作与对话框装配一起交给 Root（避免 @Composable 函数类型出现在泛型实参里） */
internal class IoBundle(
    val api: IoApi,
    val overlays: @Composable () -> Unit,
)

/**
 * IO 状态机 + SAF launcher + 全部对话框（从 Root 抽出，MainActivity 只持有 [IoApi] 并组合 overlays）。
 *
 * 覆盖：导出全部 / 备份（含媒体）/ 多选导入 / 单条 JSON 导出 / 计划线路导出 /
 * GPX 导出 / 批量导出 / ACTION_SEND 分享 / 诊断导出 / 从其他 App 分享导入（F-IO-23）。
 */
@Composable
internal fun rememberIoOverlays(
    ioRepository: IoRepository,
    settingsRepository: SettingsRepository,
    generator: GeneratorInfo,
): IoBundle {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resolver = context.contentResolver

    var ioJob by remember { mutableStateOf<Job?>(null) }
    var ioBusy by remember { mutableStateOf(false) }
    var ioProgress by remember { mutableStateOf<ImportEngine.Progress?>(null) }
    var ioDoneMsg by remember { mutableStateOf<String?>(null) }
    var ioErrorMsg by remember { mutableStateOf<String?>(null) }
    var ioErrorRes by remember { mutableStateOf<Pair<Int, List<Any?>>?>(null) }
    var pendingImport by remember { mutableStateOf<Pair<List<ParsedFile>, List<ImportWarning>>?>(null) }
    // restoreMedia 需要 zip 原始字节（parseSharedUris/parseImportSources 只给 ParsedFile）
    var pendingImportSources by remember { mutableStateOf<List<Pair<String, ByteArray>>>(emptyList()) }
    var importPreview by remember { mutableStateOf<ImportEngine.ImportPreview?>(null) }
    var importPolicy by remember { mutableStateOf(ConflictPolicy.SKIP) }
    var importDecisions by remember { mutableStateOf<Map<String, ConflictPolicy>>(emptyMap()) }
    var importReport by remember { mutableStateOf<ImportEngine.ImportReport?>(null) }
    var gpxExported by remember { mutableStateOf(false) }

    var pendingTripExport by remember { mutableStateOf<String?>(null) }
    var pendingRouteExport by remember { mutableStateOf<String?>(null) }
    var pendingGpxTrip by remember { mutableStateOf<String?>(null) }
    var pendingBatchIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingShareTrip by remember { mutableStateOf<Pair<String, String>?>(null) }

    fun ioRun(block: suspend () -> Unit): Unit {
        if (ioJob?.isActive == true) return
        ioJob = scope.launch {
            ioBusy = true
            ioErrorMsg = null
            ioErrorRes = null
            try {
                block()
            } catch (e: CancellationException) {
                // 用户取消：已导入/已导出的保留（F-IO-11/29）
            } catch (e: UserMessageError) {
                ioErrorRes = e.resId to e.args
            } catch (t: Throwable) {
                // M-10：不把异常类名抛给用户，统一走 error_generic
                ioErrorMsg = t::class.java.simpleName
            } finally {
                ioBusy = false
                ioProgress = null
            }
        }
    }

    /** 导入确认：先还原媒体，再把 restoredMedia 传给事务化 executeImport（F-IO-10） */
    fun runImport(files: List<ParsedFile>): Unit {
        ioRun {
            val restored = ioRepository.restoreMedia(
                pendingImportSources,
                File(context.filesDir, "imported_media"),
            )
            val report = ioRepository.executeImport(
                files = files,
                policy = importPolicy,
                decisions = importDecisions,
                restoredMedia = restored,
            ) { done, total ->
                ioProgress = ImportEngine.Progress(done, total)
            }
            importReport = report
            pendingImport = null
            pendingImportSources = emptyList()
        }
    }

    /** 读取 UI 冲突策略 + 落地预览（importDocs 与 ACTION_SEND 共用） */
    suspend fun stageImport(sources: List<Pair<String, ByteArray>>, parsed: IoRepository.ImportSources): Unit {
        importPolicy = runCatching {
            ConflictPolicy.valueOf(settingsRepository.settings.first().ioImportConflictPolicy.uppercase())
        }.getOrDefault(ConflictPolicy.SKIP)
        importDecisions = emptyMap()
        pendingImport = parsed.files to parsed.warnings
        pendingImportSources = sources
        importPreview = ioRepository.preview(parsed.files, parsed.totalBytes)
    }

    /** F-IO-23：从其他 App 分享进来的 Uri（冷/热启动各一次，消费后清空，不重复导入） */
    fun onSharedUris(uris: List<Uri>): Unit {
        ioRun {
            val parsed = ioRepository.parseSharedUris(resolver, uris)
            // restoreMedia 需要原始 zip 字节：SAF Uri 通常仍可读，读不到就跳过媒体还原（不崩溃）
            val rawSources = uris.mapNotNull { uri ->
                val name = queryDisplayName(resolver, uri) ?: uri.lastPathSegment ?: return@mapNotNull null
                if (!name.endsWith(".zip", ignoreCase = true)) return@mapNotNull null
                val bytes = resolver.openInputStream(uri)?.use { readImportDocument(it) }
                    ?: return@mapNotNull null
                name to bytes
            }
            stageImport(rawSources, parsed)
        }
    }

    // 导出全部记录 → SAF 目录（F-IO-02/05/06/13）
    val exportAllTree = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        ioRun {
            val crs = ioRepository.currentExportCrs()
            var done = 0
            val n = ioRepository.exportAllTrips(crs, generator, onTotal = { total ->
                ioProgress = ImportEngine.Progress(0, total)
            }) { fileName, content ->
                val docUri = android.provider.DocumentsContract.createDocument(
                    resolver,
                    treeUri,
                    "application/json",
                    fileName,
                )
                    ?: userError(CoreR.string.io_error_create_file, fileName)
                resolver.openOutputStream(docUri)?.use { content(it) }
                    ?: userError(CoreR.string.io_error_write_file)
                done++
                ioProgress = ImportEngine.Progress(done, ioProgress?.total ?: 0)
            }
            ioDoneMsg = if (n == 0) "0" else n.toString()
        }
    }

    // 全量备份 ZIP（F-IO-03/07/10）：includeMedia 按设置，openMedia 用 ContentResolver
    val backupDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        ioRun {
            val crs = ioRepository.currentExportCrs()
            val includeMedia = settingsRepository.settings.first().ioBackupIncludeMedia
            ioProgress = ImportEngine.Progress(0, 0)
            resolver.openOutputStream(uri)?.use { out ->
                val n = ioRepository.writeBackup(
                    crs = crs,
                    includeSettings = true,
                    generator = generator,
                    readme = BackupBuilder.DEFAULT_README,
                    output = out,
                    includeMedia = includeMedia,
                    openMedia = { mediaUri ->
                        runCatching { resolver.openInputStream(Uri.parse(mediaUri)) }.getOrNull()
                    },
                )
                ioDoneMsg = n.toString()
            } ?: userError(CoreR.string.io_error_write_file)
        }
    }

    // 多选导入（F-IO-20/21/22）→ 先解析预览（F-IO-24）
    val importDocs = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        ioRun {
            val sources = uris.map { uri ->
                val name = queryDisplayName(resolver, uri)
                    ?: uri.lastPathSegment
                    ?: context.getString(CoreR.string.common_unknown_file)
                val bytes = resolver.openInputStream(uri)?.use { readImportDocument(it) }
                    ?: userError(CoreR.string.io_error_open_file, name)
                name to bytes
            }
            stageImport(sources, ioRepository.parseImportSources(sources))
        }
    }

    // 单条记录导出（F-IO-01 / F-HIS-30）
    val tripExportDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val tripId = pendingTripExport
        pendingTripExport = null
        if (uri == null || tripId == null) return@rememberLauncherForActivityResult
        ioRun {
            val crs = ioRepository.currentExportCrs()
            resolver.openOutputStream(uri)?.use { out ->
                if (!ioRepository.writeTripJson(tripId, crs, generator, out)) {
                    userError(CoreR.string.io_error_trip_missing, tripId)
                }
            } ?: userError(CoreR.string.io_error_write_file)
            ioDoneMsg = "1"
        }
    }

    // 计划线路单文件导出（F-PLAN-43）
    val routeExportDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val routeId = pendingRouteExport
        pendingRouteExport = null
        if (uri == null || routeId == null) return@rememberLauncherForActivityResult
        ioRun {
            val crs = ioRepository.currentExportCrs()
            resolver.openOutputStream(uri)?.use { out ->
                if (!ioRepository.writePlannedRoute(routeId, crs, generator, out)) {
                    userError(CoreR.string.io_error_route_missing, routeId)
                }
            } ?: userError(CoreR.string.io_error_write_file)
            ioDoneMsg = "1"
        }
    }

    // GPX 导出（F-IO-04 / F-HIS-30）：成功后提示 hist_gpx_exported + hist_gpx_note
    val gpxDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/gpx+xml"),
    ) { uri ->
        val tripId = pendingGpxTrip
        pendingGpxTrip = null
        if (uri == null || tripId == null) return@rememberLauncherForActivityResult
        ioRun {
            resolver.openOutputStream(uri)?.use { out ->
                if (!ioRepository.writeTripGpx(tripId, out)) {
                    userError(CoreR.string.io_error_trip_missing, tripId)
                }
            } ?: userError(CoreR.string.io_error_write_file)
            gpxExported = true
        }
    }

    // 批量导出选中记录（F-IO-02 / F-HIS-09）
    val batchTree = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        val ids = pendingBatchIds
        pendingBatchIds = emptySet()
        if (treeUri == null) return@rememberLauncherForActivityResult
        if (ids.isEmpty()) {
            Toast.makeText(context, context.getString(CoreR.string.hist_empty_selection), Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        ioRun {
            val crs = ioRepository.currentExportCrs()
            var done = 0
            val n = ioRepository.exportSelectedTrips(
                ids = ids,
                crs = crs,
                generator = generator,
                onTotal = { total -> ioProgress = ImportEngine.Progress(0, total) },
            ) { fileName, content ->
                val docUri = android.provider.DocumentsContract.createDocument(
                    resolver,
                    treeUri,
                    "application/json",
                    fileName,
                )
                    ?: userError(CoreR.string.io_error_create_file, fileName)
                resolver.openOutputStream(docUri)?.use { content(it) }
                    ?: userError(CoreR.string.io_error_write_file)
                done++
                ioProgress = ImportEngine.Progress(done, ioProgress?.total ?: 0)
            }
            ioDoneMsg = if (n == 0) "0" else n.toString()
        }
    }

    // 分享（ACTION_SEND）：先经 SAF 写 JSON 拿到 content:// Uri，再发 EXTRA_STREAM（无 FileProvider 也不崩）
    val shareDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val target = pendingShareTrip
        pendingShareTrip = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        ioRun {
            val crs = ioRepository.currentExportCrs()
            resolver.openOutputStream(uri)?.use { out ->
                if (!ioRepository.writeTripJson(target.first, crs, generator, out)) {
                    userError(CoreR.string.io_error_trip_missing, target.first)
                }
            } ?: userError(CoreR.string.io_error_write_file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                context.startActivity(
                    Intent.createChooser(send, context.getString(CoreR.string.hist_share_title)),
                )
            }.onFailure {
                Toast.makeText(context, context.getString(CoreR.string.common_no_app), Toast.LENGTH_SHORT).show()
            }
        }
    }

    // 诊断导出（F-SET）：CreateDocument text/plain 写 GhDiagnostics.exportText
    val diagDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        ioRun {
            val text = GhDiagnostics.exportText(context)
            if (text.isBlank()) {
                Toast.makeText(context, context.getString(CoreR.string.set_diag_empty), Toast.LENGTH_SHORT).show()
            } else {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                } ?: userError(CoreR.string.io_error_write_file)
                Toast.makeText(context, context.getString(CoreR.string.set_diag_exported), Toast.LENGTH_SHORT).show()
            }
        }
    }

    val api = IoApi(
        onExportAll = { exportAllTree.launch(null) },
        onBackup = { backupDoc.launch(FileNamer.backupFileName(System.currentTimeMillis())) },
        onImport = { importDocs.launch(arrayOf("application/json", "application/zip", "application/octet-stream")) },
        onExportTrip = { tripId, tripName ->
            pendingTripExport = tripId
            tripExportDoc.launch(FileNamer.tripFileName(tripName, System.currentTimeMillis()))
        },
        onExportRoute = { routeId, routeName ->
            pendingRouteExport = routeId
            routeExportDoc.launch(FileNamer.routeFileName(routeName, System.currentTimeMillis()))
        },
        onShareTrip = { tripId, name ->
            pendingShareTrip = tripId to name
            shareDoc.launch(FileNamer.tripFileName(name, System.currentTimeMillis()))
        },
        onExportGpx = { tripId, name ->
            pendingGpxTrip = tripId
            gpxDoc.launch(FileNamer.gpxFileName(name, System.currentTimeMillis()))
        },
        onBatchExport = { ids ->
            pendingBatchIds = ids
            batchTree.launch(null)
        },
        onExportDiagnostics = {
            diagDoc.launch("GoHiking_Diagnostics_${System.currentTimeMillis()}.txt")
        },
        onSharedUris = { uris -> onSharedUris(uris) },
    )

    val overlays: @Composable () -> Unit = {
        if (ioBusy) {
            IoProgressDialog(
                title = stringResource(CoreR.string.io_working),
                done = ioProgress?.done ?: 0,
                total = ioProgress?.total ?: 0,
                onCancel = { ioJob?.cancel() },
            )
        }
        importPreview?.let { preview ->
            ImportPreviewDialog(
                preview = preview,
                extraWarnings = pendingImport?.second ?: emptyList(),
                policy = importPolicy,
                onPolicyChange = { importPolicy = it },
                decisions = importDecisions,
                onDecisionChange = { name, p -> importDecisions = importDecisions + (name to p) },
                conflictFiles = run {
                    val fs = pendingImport?.first.orEmpty()
                    fs.mapNotNull {
                        when (it) {
                            is ParsedFile.TripFile ->
                                it.name.takeIf { _ -> it.envelope.trip.id in preview.conflictTrips }
                            is ParsedFile.RouteFile ->
                                it.name.takeIf { _ -> (it.envelope.plannedRoute.id ?: "") in preview.conflictRoutes }
                            else -> null
                        }
                    }
                },
                onConfirm = {
                    val files = pendingImport?.first ?: return@ImportPreviewDialog
                    importPreview = null
                    runImport(files)
                },
                onDismiss = {
                    importPreview = null
                    pendingImport = null
                    pendingImportSources = emptyList()
                },
            )
        }
        importReport?.let { report ->
            ImportReportDialog(report = report, onDismiss = { importReport = null })
        }
        ioDoneMsg?.let { n ->
            AlertDialog(
                onDismissRequest = { ioDoneMsg = null },
                title = { Text(stringResource(CoreR.string.io_done_title)) },
                text = { Text(stringResource(CoreR.string.io_done, n)) },
                confirmButton = {
                    TextButton(onClick = { ioDoneMsg = null }) {
                        Text(stringResource(CoreR.string.common_action_confirm))
                    }
                },
            )
        }
        ioErrorRes?.let { errorResPair ->
            AlertDialog(
                onDismissRequest = { ioErrorRes = null },
                title = { Text(stringResource(CoreR.string.io_error)) },
                text = {
                    Text(
                        stringResource(
                            errorResPair.first,
                            *errorResPair.second.map { it ?: "" }.toTypedArray(),
                        ),
                    )
                },
                confirmButton = {
                    TextButton(onClick = { ioErrorRes = null }) {
                        Text(stringResource(CoreR.string.common_action_confirm))
                    }
                },
            )
        }
        if (ioErrorMsg != null) {
            AlertDialog(
                onDismissRequest = { ioErrorMsg = null },
                title = { Text(stringResource(CoreR.string.io_error)) },
                text = { Text(stringResource(CoreR.string.error_generic)) },
                confirmButton = {
                    TextButton(onClick = { ioErrorMsg = null }) {
                        Text(stringResource(CoreR.string.common_action_confirm))
                    }
                },
            )
        }
        if (gpxExported) {
            AlertDialog(
                onDismissRequest = { gpxExported = false },
                title = { Text(stringResource(CoreR.string.hist_gpx_exported)) },
                text = { Text(stringResource(CoreR.string.hist_gpx_note)) },
                confirmButton = {
                    TextButton(onClick = { gpxExported = false }) {
                        Text(stringResource(CoreR.string.common_action_confirm))
                    }
                },
            )
        }
    }

    return IoBundle(api, overlays)
}
