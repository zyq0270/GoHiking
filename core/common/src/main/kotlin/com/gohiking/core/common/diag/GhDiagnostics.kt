// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.common.diag

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 纯本地诊断日志 / 崩溃记录（v0.7.0）。
 *
 * **绝不联网、不上传、不加权限、不引第三方库**：只写应用私有目录 `filesDir/diagnostics/`，
 * 崩溃与日志都是明文 `.txt`，供设置页「导出诊断」或用户手动取用。
 *
 * 使用方式：
 * - 进程入口（接线层 `GhApplication.onCreate`）调用一次 [install] 注册全局崩溃处理器；
 * - 业务侧用 [record] 追加单行日志；
 * - 设置页用 [exportText] / [files] / [clear] / [totalBytes] 展示与清理。
 *
 * 所有 IO 与 Android 平台调用都包在 `runCatching` / `Result.getOrNull` 里：
 * **任何失败都静默跳过，绝不影响主流程，更不能让崩溃处理器二次抛异常**。
 * 可纯测的判定 / 格式化逻辑已抽到 [DiagFormat]（零 Android 依赖，配 JVM 单测）。
 */
object GhDiagnostics {

    private const val DIR_NAME = "diagnostics"

    /**
     * Holder 模式（DEV §1.2「禁 `object` 单例中的可变字段」）：
     * 进程级可变状态放在 Holder **实例**里，`object` 本身只保留一个不可变引用。
     */
    private class Holder {
        /** install 时缓存 applicationContext（进程级单例，不泄漏 Activity）；供无 context 参数的 [record] 使用。 */
        @Volatile
        var appContext: Context? = null

        @Volatile
        var installed = false
    }

    private val holder = Holder()

    /**
     * 注册全局未捕获异常处理器。**保留原 handler**：写完崩溃文件后原样委托它，
     * 绝不吞掉崩溃（Android 上它通常是系统的 KillApplicationHandler，负责弹「已停止」并结束进程）。
     *
     * 重复调用安全：`installed` 标志 + 检查当前 handler 是否已是本类的 `CrashHandler`，
     * 避免层层嵌套导致一次崩溃写多份、委托链变长。
     */
    fun install(context: Context): Unit {
        holder.appContext = context.applicationContext
        if (holder.installed) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is CrashHandler) {
            holder.installed = true
            return
        }
        Thread.setDefaultUncaughtExceptionHandler(CrashHandler(previous))
        holder.installed = true
    }

    /**
     * 追加一条单行日志到 `diagnostics/log-<date>.txt`（带毫秒时间戳）。
     * 未先 [install] 或任何 IO 失败时静默跳过，不影响主流程。
     *
     * 文本经 [DiagFormat.sanitizeLine] 压成单行；[writeWithinLimit] 保证单文件不超过 256 KB。
     */
    fun record(tag: String, message: String): Unit {
        val ctx = holder.appContext ?: return
        runCatching {
            val dir = diagDir(ctx) ?: return@runCatching
            enforceCapacity(dir)
            val now = System.currentTimeMillis()
            val line = DiagFormat.sanitizeLine("$tag | $message")
            val file = File(dir, DiagFormat.logFileName(dateTag(now)))
            writeWithinLimit(file, "${formatTime(now)} $line\n", append = true)
        }
    }

    /** 拼接全部诊断文件文本（供设置页「导出」用）；单文件读取按 256 KB 截断保护，失败返回空串。 */
    fun exportText(context: Context): String = runCatching {
        val sb = StringBuilder()
        for (f in listFiles(context)) {
            sb.append("==== ").append(f.name).append(" ====\n")
            val bytes = runCatching { f.readBytes() }.getOrDefault(ByteArray(0))
            val clipped = if (bytes.size > DiagFormat.MAX_FILE_BYTES) {
                bytes.copyOf(DiagFormat.MAX_FILE_BYTES)
            } else {
                bytes
            }
            sb.append(String(clipped, Charsets.UTF_8)).append('\n')
        }
        sb.toString()
    }.getOrDefault("")

    /** `diagnostics/` 下的全部 `.txt` 文件（按名字升序）；失败返回空列表。 */
    fun files(context: Context): List<File> =
        runCatching { listFiles(context) }.getOrDefault(emptyList())

    /** 清空全部诊断文件；单个删除失败不影响其余文件。 */
    fun clear(context: Context): Unit {
        runCatching {
            listFiles(context).forEach { f -> runCatching { f.delete() } }
        }
    }

    /** 诊断文件占用总字节数；失败返回 0。 */
    fun totalBytes(context: Context): Long = runCatching {
        listFiles(context).sumOf { it.length() }
    }.getOrDefault(0L)

    // ---------------------------------------------------------------- 内部实现

    private fun listFiles(context: Context): List<File> {
        val dir = diagDir(context) ?: return emptyList()
        return runCatching {
            dir.listFiles()?.toList().orEmpty()
                .filter { it.isFile && it.name.endsWith(".txt") }
        }.getOrDefault(emptyList()).sortedBy { it.name }
    }

    private fun diagDir(context: Context): File? = runCatching {
        File(context.filesDir, DIR_NAME)
            .also { if (!it.exists()) it.mkdirs() }
            .takeIf { it.isDirectory }
    }.getOrNull()

    /**
     * 写入并把单文件限制在 256 KB 内：
     * - `append = true` 且「已有 + 新内容」未超限 → 追加；
     * - 超限 → 丢弃旧内容、只保留本次内容（并按上限截断，崩溃堆栈异常长时也不会破防线）。
     *
     * 诊断场景「保新不保旧」，比新建分片文件更简单且文件名恒为 `log-<date>.txt`。
     */
    private fun writeWithinLimit(file: File, text: String, append: Boolean): Unit {
        runCatching {
            val incoming = text.toByteArray(Charsets.UTF_8)
            val existing = if (append && file.exists()) {
                runCatching { file.readBytes() }.getOrDefault(ByteArray(0))
            } else {
                ByteArray(0)
            }
            val budget = DiagFormat.MAX_FILE_BYTES
            val merged = if (existing.size + incoming.size <= budget) {
                existing + incoming
            } else {
                incoming.copyOf(incoming.size.coerceAtMost(budget))
            }
            file.writeBytes(merged)
        }
    }

    /** 容量防线：文件数 ≤ 20，超出按 lastModified 删最旧；并兜底删除任何已超限的历史文件。 */
    private fun enforceCapacity(dir: File): Unit {
        runCatching {
            val arr = dir.listFiles()?.toList().orEmpty()
                .filter { it.isFile && it.name.endsWith(".txt") }
            // 只有「再写 1 个就超限」时才按时间删最旧（shouldRotate 门控 + pickOldestIndices 定点删）
            if (DiagFormat.shouldRotate(arr, DiagFormat.MAX_FILES)) {
                val times = arr.map { it.lastModified() }
                for (idx in DiagFormat.pickOldestIndices(times, DiagFormat.MAX_FILES)) {
                    runCatching { arr[idx].delete() }
                }
            }
            arr.forEach { f ->
                if (f.length() > DiagFormat.MAX_FILE_BYTES) runCatching { f.delete() }
            }
        }
    }

    /** 写崩溃文件：头部（时间/线程/包名/版本） + 完整堆栈。 */
    private fun writeCrash(context: Context, thread: Thread, error: Throwable): Unit {
        runCatching {
            val dir = diagDir(context) ?: return@runCatching
            enforceCapacity(dir)
            val now = System.currentTimeMillis()
            val header = DiagFormat.formatCrashHeader(
                threadName = thread.name,
                versionName = appVersion(context),
                timeText = formatTime(now),
                packageName = context.packageName,
            )
            val file = File(dir, DiagFormat.crashFileName(now))
            writeWithinLimit(file, header + stackTrace(error) + "\n", append = false)
        }
    }

    private fun stackTrace(error: Throwable): String {
        val sw = StringWriter()
        PrintWriter(sw).use { pw -> error.printStackTrace(pw) }
        return sw.toString()
    }

    /**
     * App 版本。
     *
     * `:core:common` 是 library，AGP 8 起默认不生成带 `VERSION_NAME` 的 `BuildConfig`
     * （`VERSION_NAME` 只属于 app 模块），因此统一走 `PackageManager.getPackageInfo`，
     * 用 `longVersionCode`（API 28+）补充版本号，全程 runCatching 降级为 "unknown"。
     */
    @Suppress("DEPRECATION")
    private fun appVersion(context: Context): String = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            pm.getPackageInfo(context.packageName, 0)
        }
        val name = info.versionName ?: "unknown"
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else -1L
        if (code >= 0) "$name ($code)" else name
    }.getOrDefault("unknown")

    /** 固定 Locale.US + 显式 pattern：不受设备语言 / 时区影响，诊断文件可预测。 */
    private fun formatTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(millis))

    private fun dateTag(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))

    /**
     * 崩溃处理器。**写日志失败也必须委托原 handler**（不能吞掉崩溃）；
     * 整个写日志动作再包一层 runCatching，防止崩溃处理流程自身抛异常导致递归崩溃。
     */
    private class CrashHandler(
        private val previous: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable): Unit {
            runCatching { holder.appContext?.let { writeCrash(it, t, e) } }
            previous?.uncaughtException(t, e)
        }
    }
}
