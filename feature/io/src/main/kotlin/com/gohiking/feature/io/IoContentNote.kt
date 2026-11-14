package com.gohiking.feature.io

/**
 * IO 对话框「本次导出含 GPX / 含媒体」说明的**纯逻辑层**（零 Android 依赖，供 JVM 单测）。
 *
 * UI 文案一律由 `IoDialogs` 用 `stringResource` 映射到已备好的字符串键
 * （GPX → `common_export_gpx`，媒体 → `set_io_backup_media`）；这里只负责
 * 「根据两个布尔开关选出要展示哪些内容标签」，即导入预览 / 导出结果文案的选择逻辑。
 */
enum class IoContentFlag { GPX, MEDIA }

object IoContentNote {

    /** 顺序固定：GPX 在前、媒体在后；两者都关返回空列表（UI 不渲染说明行）。 */
    fun flags(includeGpx: Boolean, includeMedia: Boolean): List<IoContentFlag> = buildList {
        if (includeGpx) add(IoContentFlag.GPX)
        if (includeMedia) add(IoContentFlag.MEDIA)
    }

    /** 是否需要渲染内容说明行（供 UI 早退，避免空 Row）。 */
    fun hasNote(includeGpx: Boolean, includeMedia: Boolean): Boolean = includeGpx || includeMedia
}
