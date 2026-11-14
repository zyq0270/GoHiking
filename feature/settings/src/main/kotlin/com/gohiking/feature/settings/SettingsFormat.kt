package com.gohiking.feature.settings

/**
 * 设置页「纯逻辑」层：**零 Android 依赖**（仅 Kotlin stdlib），供 JVM 单测直接加载。
 *
 * 抽出的都是确定性纯函数：
 * - [diagSizeText]：诊断日志占用体积 → 可读文本（设置页诊断分组直接用）；
 * - [ioGpxChecked] / [ioGpxFormats]：设置页 `io_gpx` 开关与 `AppSettings.ioExtraFormats`
 *   之间的映射规则，是 `SettingsViewModel` 读写该开关所用逻辑的可测镜像（二者须保持一致）。
 *
 * 体积单位用国际通用符号（B/KB/MB/GB），属格式化数值而非 UI 文案，故不占用字符串资源键。
 */
object SettingsFormat {

    private const val KB = 1024L
    private const val MB = KB * 1024L
    private const val GB = MB * 1024L

    /**
     * 诊断日志体积 → 可读文本；负数按 0 处理。
     *
     * 纯整数运算：保留 1 位小数且去掉 ".0"（1024 → "1 KB"，1536 → "1.5 KB"），
     * 不依赖 Locale / 浮点格式化，结果确定、可精确断言。
     */
    fun diagSizeText(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b < KB -> "$b B"
            b < MB -> scaled(b, KB, "KB")
            b < GB -> scaled(b, MB, "MB")
            else -> scaled(b, GB, "GB")
        }
    }

    private fun scaled(bytes: Long, unit: Long, suffix: String): String {
        val whole = bytes / unit
        // remainder < unit ≤ 1<<30，*10 不会溢出 Long
        val tenths = (bytes % unit) * 10 / unit
        return if (tenths == 0L) "$whole $suffix" else "$whole.$tenths $suffix"
    }

    /** `io_gpx` 开关状态：附加导出格式集合含协议原文 "GPX" 即开（大小写敏感）。 */
    fun ioGpxChecked(extraFormats: Set<String>): Boolean = "GPX" in extraFormats

    /** `io_gpx` 开关写回：开 → {"GPX"}，关 → 空集合。 */
    fun ioGpxFormats(checked: Boolean): Set<String> = if (checked) setOf("GPX") else emptySet()
}
