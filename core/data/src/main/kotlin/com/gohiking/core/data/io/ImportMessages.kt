package com.gohiking.core.data.io

/**
 * 导入/导出校验的**原因码**（H-09：core 层不得直接产出用户可见文案）。
 *
 * 此前 [ImportEngine] / [BackupBuilder] 直接拼中文字符串并以 List<String> 交给 UI 渲染，
 * 英文界面会直接弹出中文。改为「码 + 参数」后在 feature:io 侧用 stringResource 本地化，
 * 与 DEV 决策 8（字符串集中在 core/resources）一致。
 */
enum class ImportReasonCode {
    /** 计划线路 id 已存在 */
    ROUTE_EXISTS,

    /** 计划线路冲突，等待用户逐条决策（policy = ASK 且未提供 decisions） */
    ROUTE_CONFLICT_WAIT,

    /** 记录冲突，等待用户逐条决策 */
    CONFLICT_WAIT,

    /** 记录 id 已存在（按 SKIP 跳过） */
    TRIP_EXISTS,

    /** 同名同时开始但 id 不同，未自动合并（F-IO-41） */
    DUPLICATE_SUSPECTED,

    /** 单条导入抛异常（F-IO-28：不影响其他条） */
    IMPORT_FAILED,

    SCHEMA_VERSION_INVALID,
    SCHEMA_TOO_NEW,
    SCHEMA_UNKNOWN,
    PARSE_FAILED,
    CHECKSUM_MISMATCH,
    CHECKSUM_UNVERIFIED,
    BACKUP_LIMIT,
    UNSAFE_ENTRY,
}

/** 非阻断性提示（仍会继续处理） */
enum class ImportWarningCode {
    /** 文件未声明 crs，按 WGS-84 处理（PRD 7.5） */
    CRS_MISSING,

    /**
     * 文件声明的 crs **不在支持清单里**（如 `BD-09` / `CGCS2000` / 拼写变体）。
     *
     * ⚠ 审查修复：原实现把未知 crs 静默**原样入库**（当作已是 GCJ-02）
     * ⇒ 若实际是 WGS-84 / BD-09，坐标会偏 40–800 m，且**用户完全不会被提示**。
     * ⇒ 现在：未知 crs 按 **WGS-84** 转换（误判方向的后果更小：GCJ 当 WGS 只偏 40–700 m，
     *   而 WGS 当 GCJ 会**再叠一次**偏移），并给出本提示说明「按 WGS-84 处理」。
     * args = [文件里声明的原始 crs 值]。
     */
    CRS_UNSUPPORTED,

    /** 疑似重复（F-IO-41） */
    SUSPECTED_DUPLICATE,

    MANIFEST_COUNT_MISMATCH,
    ENTRY_LIMIT,
    SIZE_LIMIT,
    MANIFEST_PARSE_FAILED,

    /**
     * manifest 声明了某条目的校验和，但包内找不到该条目 → 这一项**未**被核验（L-09）。
     * args = [条目名]。与 [ImportReasonCode.CHECKSUM_MISMATCH]（核验过且不一致）区分：
     * 这里只是「没验上」，不代表内容被篡改。
     */
    CHECKSUM_UNVERIFIED,
}

/** 与文件绑定的原因，供预览/报告列表渲染 */
data class ImportItemMessage(
    val name: String,
    val code: ImportReasonCode,
    val arg: String? = null,
)

/** 全局或按文件的提示 */
data class ImportWarning(
    val code: ImportWarningCode,
    val fileName: String? = null,
    val args: List<String> = emptyList(),
)
