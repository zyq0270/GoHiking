package com.gohiking.core.datastore

/**
 * **睡眠阶段优先级的缺省 wire 串**（⚠ **字面量** ⇒ 因为 `core:datastore` 不依赖 `core:wearable`
 * ⇒ ⇒ 与领域侧的 `DEFAULT_SLEEP_STAGE_PRIORITY_WIRE` 必须**逐字相同**
 * ⇒ ⚠ **由跨模块单测钉死**（`core:datastore` 的 `AppSettingsSleepStagePriorityTest`）。
 */
const val DEFAULT_SLEEP_STAGE_PRIORITY_WIRE_LITERAL = "DEEP>LIGHT>REM>AWAKE"

/**
 * 应用设置聚合（DEV §3.5 键表 / PRD 6.7）。
 * 键名常量与字段一一对应；默认值即首次读取值（SettingsRepository_Defaults 测试约定）。
 */
data class AppSettings(
    // 通用
    val language: String = LANGUAGE_SYSTEM, // system / zh-CN / en（F-I18N-11）
    val themeMode: String = THEME_SYSTEM, // system / light / dark（F-SET-10：主题模式，PRD 6.7）
    val bodyWeightKg: Int = 65, // F-SET-06：30–200，卡路里估算（§4.12）
    // 提醒
    val alertMasterEnabled: Boolean = true, // F-ALERT-01
    val alertVoiceEnabled: Boolean = true, // F-ALERT-02
    val alertDistanceEnabled: Boolean = true, // F-ALERT-10
    val alertDistanceIntervalM: Int = 100, // F-ALERT-11：50–5000 步进 50
    val alertAltitudeEnabled: Boolean = true, // F-ALERT-20
    val alertAltitudeIntervalM: Int = 100, // F-ALERT-21：10–1000 步进 10；无气压计下限 30（F-REC-63）
    val alertVibrateEnabled: Boolean = true, // PRD 6.7 打点震动反馈
    // 记录
    val recordLocationMode: String = "high", // high / power_saving（PRD 6.3.7）
    val recordAutoPause: Boolean = false, // F-REC-10
    val recordKeepScreenOn: Boolean = true, // F-REC-18
    val recordBackgroundEnabled: Boolean = true, // PRD 6.7 后台记录
    // 单位
    val unitDistance: String = "km", // km / mi
    val unitAltitude: String = "m", // m / ft
    val unitPaceDisplay: String = "pace", // pace / speed
    // 地图
    val mapType: String = "normal", // normal / satellite（F-MAP-04）
    val mapTrackWidth: String = "medium", // thin / medium / thick
    val mapShowMediaCluster: Boolean = true, // PRD 6.7
    // 数据
    val ioExportCrs: String = "GCJ-02", // GCJ-02 / WGS-84（GPX 恒 WGS-84，冻结决策 15）
    val ioExtraFormats: Set<String> = emptySet(), // F-IO-04：GPX
    val ioBackupIncludeMedia: Boolean = false, // F-IO-10
    val ioBackupIncludeChecksum: Boolean = true, // PRD 6.7
    val ioImportConflictPolicy: String = "skip", // skip / overwrite / duplicate / ask（F-IO-42）
    // 内部状态
    val privacyAgreed: Boolean = false, // PRD 9.5
    val barometerHintShown: Boolean = false, // F-REC-62（只弹一次）
    val stepAlgorithmWarnAccepted: Boolean = false, // F-REC-71
    val manualAltitudeCalibrationM: Double? = null, // F-REC-64
    // 盲步（盲步 F-BLIND-21）
    val blindDefaultDistanceM: Int = 1500, // 默认目标直线距离（米）；300–5000，步进 100
    val blindDefaultMode: String = "WALK", // WALK / BIKE
    val blindVoiceEnabled: Boolean = true, // 盲步语音播报开关（与提醒语音相互独立）
    // 默认 **关闭**：底图会暴露位置（定位点 + 已走轨迹），开了就不算「盲」了。
    // 想看底图的用户可在设置里显式打开。
    val blindShowMap: Boolean = false, // 行走页是否显示底图（默认关闭 = 真盲步）
    // 个人信息（P-21 / F-PROF-01）：本机昵称，仅存本机，无账号体系
    val profileNickname: String = "", // 空串 = 未设置，界面显示默认文案
    // 可穿戴健康设备 · 隐私（F-WEAR-12/13；DEV §9.3 D-82）
    // ⚠ 两个开关是**两个维度**，不是同一个：
    //   wearCollectEnabled = 连不连设备、采不采（主开关）
    //   wearSaveEnabled    = 采到的数据写不写进行程（**从属开关**：主开关关时置灰不可用）
    val wearCollectEnabled: Boolean = true, // 「采集健康数据」，默认开
    val wearSaveEnabled: Boolean = true, // 「保存到运动记录」，默认开
    // 可穿戴健康设备 · 绑定登记（D-82：v1 只绑定一台）
    // ⚠ 设备标识（MAC / 序列号）**本地留存、永不导出**：SettingsBackupMapper 是
    //   显式白名单，这几个键不在其中 ⇒ 不会进 settings.json / ZIP 备份。
    val wearDeviceId: String = "", // 空串 = 未绑定
    val wearDeviceVendor: String = "", // 驱动标识（如 "jring"）
    val wearDeviceName: String = "", // 显示名（记录详情「数据来源」用）
    val wearDeviceIdentity: String = "", // 身份标识（MAC / 序列号等）—— 本地留存、不导出
    // ⚠⚠ **长期密钥**（华为 HiChain3 首配产出的 **authCode**，32 B ⇒ 64 个十六进制字符）。
    //
    // ⚠⚠ **这是长期密钥（可解密该设备的会话）**：**只存本机、不导出、不上传**
    //   （对照 PRD F-WEAR-18「设备标识本地留存不外传」口径）。
    //   ⇒ **不在 SettingsBackupMapper（core:data）的导出白名单里**（那是显式列举）
    //   ⇒ **不会**进 settings.json / ZIP 备份，**不会**出现在记录页 / 导出文件里。
    //
    // ⚠ **只对 [wearDeviceId] 这一台设备有效**：换设备 ⇒ 随登记替换一并清掉；
    //   解绑 ⇒ 一并清掉（否则换绑后旧密钥仍留在本机）。
    // ⚠ 空串 = 没有 ⇒ 驱动走 op=0x01 首配（拿到新的再写回这里）。
    // ⚠ [AppSettings.toString] 已脱敏 ⇒ 整体打印设置也不会带出密钥。
    val wearDeviceAuthCode: String = "",
    // 可穿戴健康设备 · **华为账号 ID**（PRD `F-WEAR-38` ①「优先支持手动录入」）
    // ⚠⚠ **敏感凭据**（可代表身份）：**只存本机、不导出、不上传、不进日志**
    //   （与设备长期密钥同等处置，对照 PRD §9.5 披露口径）。
    // ⇒ **不在 SettingsBackupMapper（core:data）的导出白名单里**（那是显式列举）
    //   ⇒ 不会进 settings.json / ZIP 备份。
    // ⚠ 空串 = **没录入** ⇒ 驱动按官方的「没登录」形态走（`0x1A05` 空账号照发 / `0x1A01` 整条不发）。
    // ⚠ **只存原样**（不转大小写 —— 官方 `huid` 的原样值才是对的）。
    // ⚠ [AppSettings.toString] 已脱敏 ⇒ 整体打印设置也不会带出账号。
    val wearHuaweiAccountId: String = "",
    // 可穿戴健康设备 · **采集频率档位**（PRD `F-WEAR-35`「提供采集频率档位」；口径对齐 `F-WEAR-43`）
    // ⚠ **只有两档**：1 分钟 / 30 分钟（`F-WEAR-43`：颗粒度只有 1 分钟 / 30 分钟，**没有「保留原始」**）。
    // ⚠ 值是 `Granularity` 的**枚举名**（`ONE_MINUTE` / `THIRTY_MINUTES`）——
    //   与仲裁设置里 `arbitration_*_granularity` 同一口径（都是枚举名，不另造值域）。
    // ⚠ `:core:datastore` **不能依赖** `:core:wearable`（依赖方向 `core:datastore ← core:data ← core:wearable`）
    //   ⇒ 这里只存**原始串**，由上层翻译成仲裁层的枚举（认不出来 ⇒ 落回缺省，绝不崩）。
    val wearCollectGranularity: String = WEAR_GRANULARITY_THIRTY_MINUTES,
    /**
     * **睡眠阶段优先级**（⚠ 审查整改：**D-151**；wire 串 `A>B>C`）。
     *
     * ⚠ **这是用户可排的四档**（深睡 / 浅睡 / 快速眼动 / 清醒）；
     *   ⚠ **「睡眠中（深浅未分）」恒排最后**（兜底档 ⇒ 恒最弱 ⇒ 不由用户排）。
     *
     * ⚠ **缺省值 = 深睡 > 浅睡 > 快速眼动 > 清醒**（所有者裁定 2026-11-20）。
     * ⚠ ⚠ **认不出的 wire 一律退回缺省**（解析在 `core:wearable` 的 [sleepStagePriorityOf]
     *   ⇒ ⇒ **不编造**用户没排过的顺序）。
     * ⚠ ⚠ **本仓有两处「缺省」**：这里的字符串字面量 与 `core:wearable` 的
     *   [DEFAULT_SLEEP_STAGE_PRIORITY] ⇒ ⚠ **必须一致**（由跨模块单测钉死，见
     *   `core/datastore` 的 `AppSettingsSleepStagePriorityTest`）。
     */
    val sleepStagePriority: String = DEFAULT_SLEEP_STAGE_PRIORITY_WIRE_LITERAL,
    // 可穿戴健康设备 · **数据仲裁设置**（PRD F-WEAR-39/41/43；DEV §9.3 D-115 ⑧）
    // ⚠ 两套场景（SPORT 记录进行中 / AMBIENT 常态采集）× 每项指标的可覆盖项
    //   （策略 / 优先级 / 滞回 / 记录期冻结 / 是否融合 / **输出颗粒度**）。
    // ⚠ **缺省 = 仲裁缺省规则表** ⇒ 「恢复缺省」= 删掉该项覆盖（不是存一份副本）。
    // ⚠ **不进备份导出**（core:data 的 SettingsBackupMapper 是显式列举的白名单 ⇒ 不含这些键）。
    val arbitration: ArbitrationSettings = ArbitrationSettings(),
) {
    companion object {
        const val LANGUAGE_SYSTEM = "system"
        const val LANGUAGE_ZH = "zh-CN"
        const val LANGUAGE_EN = "en"
        // 主题模式（F-SET-10）：system 跟随系统，light 浅色，dark 深色
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        val DISTANCE_INTERVAL_RANGE = 50..5000
        const val DISTANCE_INTERVAL_STEP = 50
        val ALTITUDE_INTERVAL_RANGE = 10..1000
        const val ALTITUDE_INTERVAL_STEP = 10
        const val ALTITUDE_INTERVAL_MIN_NO_BAROMETER = 30 // F-REC-63
        val BODY_WEIGHT_RANGE = 30..200

        // 盲步（盲步 F-BLIND-21）
        val BLIND_DISTANCE_RANGE = 300..5000
        const val BLIND_DISTANCE_STEP = 100
        const val BLIND_MODE_WALK = "WALK"
        const val BLIND_MODE_BIKE = "BIKE"

        // —— 采集频率档位（PRD F-WEAR-35 / F-WEAR-43）——
        // ⚠ 值 = `com.gohiking.core.wearable.arbitration.Granularity` 的**枚举名**
        //   （本模块不能依赖 `:core:wearable` ⇒ 只存原始串，由上层翻译）。
        /** 1 分钟档（运动场景缺省）。 */
        const val WEAR_GRANULARITY_ONE_MINUTE = "ONE_MINUTE"

        /** 30 分钟档（**常态采集缺省**；PRD `F-WEAR-43` 所有者 2026-11-19 选定）。 */
        const val WEAR_GRANULARITY_THIRTY_MINUTES = "THIRTY_MINUTES"
    }

    /**
     * 阈值合法范围校验（DEV §3.5，PRD F-ALERT-12/22、F-SET-05）：
     * UI 与 DataStore 写入前都过一遍；对齐步进并 clamp。
     */
    fun validate(hasBarometer: Boolean): AppSettings {
        val d = DISTANCE_INTERVAL_STEP
        val distance = ((alertDistanceIntervalM / d) * d).coerceIn(DISTANCE_INTERVAL_RANGE.first,
            DISTANCE_INTERVAL_RANGE.last)
        val a = ALTITUDE_INTERVAL_STEP
        val altMin = if (hasBarometer) ALTITUDE_INTERVAL_RANGE.first else ALTITUDE_INTERVAL_MIN_NO_BAROMETER
        val altitude = ((alertAltitudeIntervalM / a) * a).coerceIn(altMin, ALTITUDE_INTERVAL_RANGE.last)
        val weight = bodyWeightKg.coerceIn(BODY_WEIGHT_RANGE.first, BODY_WEIGHT_RANGE.last)
        // 盲步默认距离：步进 100 并 clamp 到 300–5000
        val bs = BLIND_DISTANCE_STEP
        val blindDist = ((blindDefaultDistanceM / bs) * bs)
            .coerceIn(BLIND_DISTANCE_RANGE.first, BLIND_DISTANCE_RANGE.last)
        val blindMode = if (blindDefaultMode == BLIND_MODE_BIKE) BLIND_MODE_BIKE else BLIND_MODE_WALK
        return copy(
            alertDistanceIntervalM = distance,
            alertAltitudeIntervalM = altitude,
            bodyWeightKg = weight,
            blindDefaultDistanceM = blindDist,
            blindDefaultMode = blindMode,
        )
    }

    /**
     * **脱敏的 toString**（⚠ **长期密钥 / 账号 ID 不进日志**）。
     *
     * ⚠ 数据类默认的 `toString` 会把**每个构造字段**都打出来 ⇒ 长期密钥（authCode）
     *   与账号 ID（`huid`）会跟着进日志（PRD `F-WEAR-18` / `F-WEAR-38`）
     *   ⇒ 这里显式覆写。
     *
     * ⚠ **只列可安全打印的字段**（键名保留、密钥值打码）—— 其余字段不在这里出现。
     */
    override fun toString(): String {
        // ⚠ 密钥值一律打码（空 = 没有密钥 ⇒ 打印空串）
        val maskedAuthCode = if (wearDeviceAuthCode.isEmpty()) "" else "***"
        // ⚠ 审查修复：SPC-7-02 —— 账号 ID 同样是**敏感凭据** ⇒ 一律打码（不进日志）。
        val maskedAccountId = if (wearHuaweiAccountId.isEmpty()) "" else "***"
        return "AppSettings(language=$language, themeMode=$themeMode, " +
            "wearDeviceId=$wearDeviceId, wearDeviceVendor=$wearDeviceVendor, " +
            "wearDeviceName=$wearDeviceName, wearDeviceIdentity=$wearDeviceIdentity, " +
            "wearDeviceAuthCode=$maskedAuthCode, " +
            "wearHuaweiAccountId=$maskedAccountId, " +
            "wearCollectGranularity=$wearCollectGranularity)"
    }
}

/** Preferences DataStore 键名（DEV §3.5，照写不改名） */
object SettingsKeys {
    const val APP_LANGUAGE = "app_language"
    const val THEME_MODE = "theme_mode"
    const val BODY_WEIGHT_KG = "body_weight_kg"
    const val ALERT_MASTER_ENABLED = "alert_master_enabled"
    const val ALERT_VOICE_ENABLED = "alert_voice_enabled"
    const val ALERT_DISTANCE_ENABLED = "alert_distance_enabled"
    const val ALERT_DISTANCE_INTERVAL_M = "alert_distance_interval_m"
    const val ALERT_ALTITUDE_ENABLED = "alert_altitude_enabled"
    const val ALERT_ALTITUDE_INTERVAL_M = "alert_altitude_interval_m"
    const val ALERT_VIBRATE_ENABLED = "alert_vibrate_enabled"
    const val RECORD_LOCATION_MODE = "record_location_mode"
    const val RECORD_AUTO_PAUSE = "record_auto_pause"
    const val RECORD_KEEP_SCREEN_ON = "record_keep_screen_on"
    const val RECORD_BACKGROUND_ENABLED = "record_background_enabled"
    const val UNIT_DISTANCE = "unit_distance"
    const val UNIT_ALTITUDE = "unit_altitude"
    const val UNIT_PACE_DISPLAY = "unit_pace_display"
    const val MAP_TYPE = "map_type"
    const val MAP_TRACK_WIDTH = "map_track_width"
    const val MAP_SHOW_MEDIA_CLUSTER = "map_show_media_cluster"
    const val IO_EXPORT_CRS = "io_export_crs"
    const val IO_EXTRA_FORMATS = "io_extra_formats"
    const val IO_BACKUP_INCLUDE_MEDIA = "io_backup_include_media"
    const val IO_BACKUP_INCLUDE_CHECKSUM = "io_backup_include_checksum"
    const val IO_IMPORT_CONFLICT_POLICY = "io_import_conflict_policy"
    const val PRIVACY_AGREED = "privacy_agreed"
    const val BAROMETER_HINT_SHOWN = "barometer_hint_shown"
    const val STEP_ALGORITHM_WARN_ACCEPTED = "step_algorithm_warn_accepted"
    const val MANUAL_ALTITUDE_CALIBRATION_M = "manual_altitude_calibration_m"
    // 盲步（盲步 F-BLIND-21）
    const val BLIND_DEFAULT_DISTANCE_M = "blind_default_distance_m"
    const val BLIND_DEFAULT_MODE = "blind_default_mode"
    const val BLIND_VOICE_ENABLED = "blind_voice_enabled"
    const val BLIND_SHOW_MAP = "blind_show_map"
    // 个人信息（P-21 / F-PROF-01）
    const val PROFILE_NICKNAME = "profile_nickname"
    // 可穿戴健康设备（F-WEAR-12/13；D-82）
    const val WEAR_COLLECT_ENABLED = "wear_collect_enabled"
    const val WEAR_SAVE_ENABLED = "wear_save_enabled"
    // 绑定登记（设备绑定到本机 ⇒ 不进备份、不跨机）
    const val WEAR_DEVICE_ID = "wear_device_id"
    const val WEAR_DEVICE_VENDOR = "wear_device_vendor"
    const val WEAR_DEVICE_NAME = "wear_device_name"
    const val WEAR_DEVICE_IDENTITY = "wear_device_identity"
    /**
     * 长期密钥（authCode）的键名。
     *
     * ⚠⚠ **不在备份导出的白名单里** ⇒ 不会进 settings.json / ZIP 备份
     *   （core:data 的 SettingsBackupMapper 是**显式列举**的白名单）。
     */
    const val WEAR_DEVICE_AUTH_CODE = "wear_device_auth_code"
    /**
     * **华为账号 ID** 的键名（PRD `F-WEAR-38` ①「手动录入」）。
     *
     * ⚠⚠ **敏感凭据** ⇒ **不在备份导出的白名单里** ⇒ 不会进 settings.json / ZIP 备份
     *   （core:data 的 SettingsBackupMapper 是**显式列举**的白名单）。
     */
    const val WEAR_HUAWEI_ACCOUNT_ID = "wear_huawei_account_id"
    /**
     * **采集频率档位** 的键名（PRD `F-WEAR-35`）。
     *
     * ⚠ 值 = `Granularity` 的枚举名（`ONE_MINUTE` / `THIRTY_MINUTES`）。
     */
    const val WEAR_COLLECT_GRANULARITY = "wear_collect_granularity"

    /**
     * **睡眠阶段优先级的键**（⚠ **不放在 `arbitration_` 前缀下** ——
     * ⚠ 阶段优先级**不分场景**（运动套 / 日常套用同一条）⇒ ⇒ 单独一个键）。
     */
    const val SLEEP_STAGE_PRIORITY = "wear_sleep_stage_priority"

}
