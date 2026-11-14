package com.gohiking.core.common.diag

import java.io.File

/**
 * 诊断模块的「纯逻辑」层：**零 Android 依赖**（仅 JDK + Kotlin stdlib）。
 *
 * 之所以单独成文件：`:core:common` 是 Android library，`src/test` 是本地 JVM 单测，
 * 一旦某个类引用了 `android.*`，在单测里加载/调用就可能抛 "Method ... not mocked"
 * （见 `PolylineJson` 从 org.json 迁到 kotlinx.serialization 的教训）。把可格式化 / 可判定的
 * 逻辑全部沉到这里，`GhDiagnostics` 只负责 IO 与 Android 平台交互，单测即可纯 JVM 跑。
 *
 * 这里所有函数都是**确定性纯函数**：相同入参恒得相同输出，不读系统时间、不读文件内容、
 * 不依赖 Locale / 时区。
 */
object DiagFormat {

    /** 诊断目录最多保留的文件数（超出按时间删最旧）。 */
    const val MAX_FILES = 20

    /** 单个诊断文件的字节上限（256 KB）。 */
    const val MAX_FILE_BYTES = 256 * 1024

    /** 单行日志的字符上限：防止一条异常文本把整个文件撑爆。 */
    const val MAX_LINE_CHARS = 512

    /**
     * 把任意文本压成「单行」：换行 / 回车 / 制表符 / 其它 ISO 控制字符一律换成空格，
     * 超过 [MAX_LINE_CHARS] 截断，首尾空白去掉。
     *
     * `GhDiagnostics.record` 用它保证日志文件「一行一条」；[formatCrashHeader] 用它保证头部
     * 字段不会被异常线程名 / 包名注入换行。
     */
    fun sanitizeLine(raw: String): String {
        val sb = StringBuilder(raw.length.coerceAtMost(MAX_LINE_CHARS))
        for (ch in raw) {
            sb.append(if (ch == '\n' || ch == '\r' || ch == '\t' || ch.isISOControl()) ' ' else ch)
            if (sb.length >= MAX_LINE_CHARS) break
        }
        return sb.toString().trim()
    }

    /**
     * 写入下一条日志前，是否需要「轮转」。
     *
     * 语义：马上要新增 1 个文件，若现有文件数已经达到 [limit]，则必须先删最旧的腾位置，
     * 才能保证总数不超过 [limit]（`limit <= 0` 时恒为 true，作为防御）。
     */
    fun shouldRotate(files: List<File>, limit: Int = MAX_FILES): Boolean = files.size >= limit

    /**
     * 崩溃报告头部。纯字符串拼接，**不含**当前时间 / 堆栈——这些由调用方以入参传入，
     * 以保证本函数确定、可测。每行一个带固定标签的字段，末尾带换行。
     */
    fun formatCrashHeader(
        threadName: String,
        versionName: String,
        timeText: String,
        packageName: String,
    ): String = listOf(
        "==== GoHiking crash report ====",
        "time    : ${sanitizeLine(timeText)}",
        "thread  : ${sanitizeLine(threadName)}",
        "package : ${sanitizeLine(packageName)}",
        "version : ${sanitizeLine(versionName)}",
        "---- stacktrace ----",
    ).joinToString(separator = "\n", postfix = "\n")

    fun crashFileName(timeMillis: Long): String = "crash-$timeMillis.txt"

    /** 日志文件名里的日期段做基本净化（滤掉斜杠等非法 / 危险字符）。 */
    fun logFileName(dateText: String): String =
        "log-" + dateText.filter { it.isLetterOrDigit() || it == '-' || it == '_' } + ".txt"

    /**
     * 为「即将新增 1 个文件」挑出需要删除的最旧文件**索引**（按 lastModified 升序，时间相同时索引小者优先）。
     *
     * 纯数据版本：入参是时间戳列表而非 `File`，调用方 `GhDiagnostics` 负责把 `File.lastModified()`
     * 映射进来再据索引删文件。这样排序逻辑完全确定、可在 JVM 单测里精确断言。
     * `maxFiles <= 0` 视为「不留任何文件」，返回全部索引（防御）。
     */
    fun pickOldestIndices(lastModified: List<Long>, maxFiles: Int): List<Int> {
        if (maxFiles <= 0) return lastModified.indices.toList()
        val overflow = (lastModified.size + 1) - maxFiles // 新增 1 个之后的超出数
        if (overflow <= 0) return emptyList()
        return lastModified.indices.sortedBy { lastModified[it] }.take(overflow)
    }
}
