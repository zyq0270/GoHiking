package com.gohiking.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

/** 进程内单例 DataStore（preferencesDataStore delegate 保证） */
private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "gohiking_settings")

/** 昵称最大长度（F-PROF-01：只存本机，限长避免撑破布局） */
const val MAX_NICKNAME_LENGTH = 24

/**
 * 昵称规范化（F-PROF-01）：去首尾空白 + 限长 [MAX_NICKNAME_LENGTH]。
 *
 * 抽成纯函数是为了能被 JVM 单测覆盖（仓储本身需要 Context，测不了），
 * UI 侧输入框也复用同一上限，避免「输入 30 字、存进去只剩 24 字」这种静默截断。
 */
fun normalizeNickname(raw: String): String = raw.trim().take(MAX_NICKNAME_LENGTH)

/** 设置仓储（DEV §3.1.1 ②）。所有设置项 DataStore 持久化（F-SET-01），修改即时生效（F-SET-02）。 */
interface SettingsRepository : ArbitrationSettingsStore {
    val settings: Flow<AppSettings>

    // ⚠ 审查修复：STD-6-11 **公开 API 必须显式声明返回类型**（DEV §1.2）
    //   ⇒ 本接口的每个挂起方法都补上 `: Unit`（原先是**隐式** Unit）。
    suspend fun setLanguage(v: String): Unit
    suspend fun setThemeMode(v: String): Unit
    suspend fun setBodyWeightKg(v: Int): Unit
    suspend fun setAlertMasterEnabled(v: Boolean): Unit
    suspend fun setAlertVoiceEnabled(v: Boolean): Unit
    suspend fun setAlertDistanceEnabled(v: Boolean): Unit
    suspend fun setAlertDistanceIntervalM(v: Int): Unit
    suspend fun setAlertAltitudeEnabled(v: Boolean): Unit
    suspend fun setAlertAltitudeIntervalM(v: Int): Unit
    suspend fun setAlertVibrateEnabled(v: Boolean): Unit
    suspend fun setRecordLocationMode(v: String): Unit
    suspend fun setRecordAutoPause(v: Boolean): Unit
    suspend fun setRecordKeepScreenOn(v: Boolean): Unit
    suspend fun setRecordBackgroundEnabled(v: Boolean): Unit
    suspend fun setUnitDistance(v: String): Unit
    suspend fun setUnitAltitude(v: String): Unit
    suspend fun setUnitPaceDisplay(v: String): Unit
    suspend fun setMapType(v: String): Unit
    suspend fun setMapTrackWidth(v: String): Unit
    suspend fun setMapShowMediaCluster(v: Boolean): Unit
    suspend fun setIoExportCrs(v: String): Unit
    suspend fun setIoExtraFormats(v: Set<String>): Unit
    suspend fun setIoBackupIncludeMedia(v: Boolean): Unit
    suspend fun setIoBackupIncludeChecksum(v: Boolean): Unit
    suspend fun setIoImportConflictPolicy(v: String): Unit
    suspend fun setPrivacyAgreed(v: Boolean): Unit
    suspend fun setBarometerHintShown(v: Boolean): Unit
    suspend fun setStepAlgorithmWarnAccepted(v: Boolean): Unit
    suspend fun setManualAltitudeCalibrationM(v: Double?): Unit
    // 盲步（盲步 F-BLIND-21）
    suspend fun setBlindDefaultDistanceM(v: Int): Unit
    suspend fun setBlindDefaultMode(v: String): Unit
    suspend fun setBlindVoiceEnabled(v: Boolean): Unit
    suspend fun setBlindShowMap(v: Boolean): Unit
    // 个人信息（P-21 / F-PROF-01）
    suspend fun setProfileNickname(v: String): Unit
    // 可穿戴健康设备（F-WEAR-12/13；D-82）
    suspend fun setWearCollectEnabled(v: Boolean): Unit
    suspend fun setWearSaveEnabled(v: Boolean): Unit
    /** 写入绑定登记（一次写全，四个字段同属一条记录）。 */
    suspend fun setWearDevice(id: String, vendor: String, name: String, identity: String): Unit
    /**
     * 写入**长期密钥**（华为 authCode；**十六进制**小写字符串）。
     *
     * ⚠⚠ **这是长期密钥（可解密该设备的会话）**：只存本机、**不导出、不上传**
     *   （备份导出是显式白名单 ⇒ 这个键不在其中）。
     *
     * ⚠ **只对 [deviceId] 这一台设备有效** ⇒ 换设备时随登记替换一并清掉；
     *   **与登记里的设备对不上 ⇒ 不写**（避免把别的设备的密钥挂到当前设备上）。
     */
    suspend fun setWearDeviceAuthCode(deviceId: String, authCodeHex: String): Unit
    /** 清空长期密钥（换设备 / 解绑）。 */
    suspend fun clearWearDeviceAuthCode(): Unit
    /**
     * 写入**华为账号 ID**（HMS 的 `huid`；**原样透传**，不转大小写）。
     *
     * ⚠⚠ **敏感凭据**（PRD `F-WEAR-38`）：只存本机、**不导出、不上传、不进日志**
     *   （备份导出是显式白名单 ⇒ 这个键不在其中）。
     *
     * ⚠ **空串 = 清掉**（调用方先 trim + 校验 ⇒ 非法值根本到不了这里）。
     */
    suspend fun setWearHuaweiAccountId(value: String): Unit
    /** 清空**华为账号 ID**（用户撤销 / 换账号）。 */
    suspend fun clearWearHuaweiAccountId(): Unit
    /**
     * 写入**采集频率档位**（PRD `F-WEAR-35`；口径对齐 `F-WEAR-43`）。
     *
     * ⚠ 值 = `Granularity` 的**枚举名**（`ONE_MINUTE` / `THIRTY_MINUTES`）——
     *   与仲裁设置里的 `arbitration_*_granularity` 同一口径。
     * ⚠ 认不出来的值 ⇒ 由上层落回缺省（**不崩**）。
     */
    suspend fun setWearCollectGranularity(value: String): Unit

    /**
     * **睡眠阶段优先级**（⚠ 审查整改：**D-151**；wire 串 `A>B>C`）。
     *
     * ⚠ **解析与校验在 `core:wearable`**（[sleepStagePriorityOf]）⇒ 这里只存原始 wire 串
     *   ⇒ ⇒ 认不出的值在**读侧**被挡掉（退回缺省）⇒ **不编造**。
     */
    suspend fun setSleepStagePriority(value: String): Unit
    /** 清空绑定登记（解绑）。已写入行程的健康样本不受影响（F-WEAR-19）。 */
    suspend fun clearWearDevice(): Unit
    suspend fun resetToDefault(): Unit // F-SET-03

    /** 在一个事务内应用批量设置变更。 */
    suspend fun editPreferences(transform: (MutablePreferences) -> Unit): Unit
}

/** 数据仲裁设置独立契约（PRD F-WEAR-39/41/43；DEV §9.3 D-115 ⑧）。 */
interface ArbitrationSettingsStore {
    /**
     * 写入一项**仲裁覆盖**（指标 × 场景）。
     *
     * ⚠ **整项替换**：[entry] 里为 null 的字段 ⇒ 该字段的键被**删掉** ⇒ 沿用缺省。
     * ⚠ 「恢复缺省」用 [resetArbitrationEntry]（删掉整格），不是写一份「等于缺省」的值。
     */
    suspend fun setArbitrationEntry(
        metricKey: String,
        scenarioKey: String,
        entry: ArbitrationOverrideEntry,
    ): Unit

    /** **恢复缺省** = 删掉这一项（指标 × 场景）的覆盖；⚠ 其它格**不动**。 */
    suspend fun resetArbitrationEntry(metricKey: String, scenarioKey: String): Unit

    /** 在同一个 DataStore 事务内读取并修改一项覆盖，避免并发字段更新互相覆盖。 */
    suspend fun updateArbitrationEntry(
        metricKey: String,
        scenarioKey: String,
        transform: (ArbitrationOverrideEntry) -> ArbitrationOverrideEntry,
    ): Unit

    /** **全部恢复缺省**（两套场景 × 15 项）。 */
    suspend fun resetArbitrationSettings(): Unit
}

/**
 * 设置仓储实现。不用 @Inject：裸 Context 需要 @ApplicationContext 限定符（hilt 注解依赖不在本模块），
 * 由 core:data 的 AppModule @Provides + @ApplicationContext 提供（保持 DI 图单一来源）。
 *
 * ⚠ **主构造参数是 [DataStore] 而不是 [Context]** —— 这样 JVM 单测能直接构造一个
 *   真实的 preferences DataStore（临时文件）来验「写入 → 读回」，不必依赖 Android 运行时。
 */
class DataStoreSettingsRepository(private val store: DataStore<Preferences>) : SettingsRepository {

    /** 真机入口（进程内单例 DataStore，由 [preferencesDataStore] delegate 保证唯一）。 */
    constructor(context: Context) : this(context.settingsStore)

    // 读失败不能伪装成空偏好，否则用户设置会被静默重置。
    private val flow: Flow<AppSettings> = store.data
        .map { p -> p.toSettings() }

    override val settings: Flow<AppSettings> = flow

    private fun Preferences.toSettings(): AppSettings {
        val k = SettingsKeys
        return AppSettings(
            language = this[stringPreferencesKey(k.APP_LANGUAGE)] ?: AppSettings().language,
            themeMode = this[stringPreferencesKey(k.THEME_MODE)] ?: AppSettings().themeMode,
            bodyWeightKg = this[intPreferencesKey(k.BODY_WEIGHT_KG)] ?: AppSettings().bodyWeightKg,
            alertMasterEnabled = this[booleanPreferencesKey(k.ALERT_MASTER_ENABLED)] ?: true,
            alertVoiceEnabled = this[booleanPreferencesKey(k.ALERT_VOICE_ENABLED)] ?: true,
            alertDistanceEnabled = this[booleanPreferencesKey(k.ALERT_DISTANCE_ENABLED)] ?: true,
            alertDistanceIntervalM = this[intPreferencesKey(k.ALERT_DISTANCE_INTERVAL_M)] ?: 100,
            alertAltitudeEnabled = this[booleanPreferencesKey(k.ALERT_ALTITUDE_ENABLED)] ?: true,
            alertAltitudeIntervalM = this[intPreferencesKey(k.ALERT_ALTITUDE_INTERVAL_M)] ?: 100,
            alertVibrateEnabled = this[booleanPreferencesKey(k.ALERT_VIBRATE_ENABLED)] ?: true,
            recordLocationMode = this[stringPreferencesKey(k.RECORD_LOCATION_MODE)] ?: "high",
            recordAutoPause = this[booleanPreferencesKey(k.RECORD_AUTO_PAUSE)] ?: false,
            recordKeepScreenOn = this[booleanPreferencesKey(k.RECORD_KEEP_SCREEN_ON)] ?: true,
            recordBackgroundEnabled = this[booleanPreferencesKey(k.RECORD_BACKGROUND_ENABLED)] ?: true,
            unitDistance = this[stringPreferencesKey(k.UNIT_DISTANCE)] ?: "km",
            unitAltitude = this[stringPreferencesKey(k.UNIT_ALTITUDE)] ?: "m",
            unitPaceDisplay = this[stringPreferencesKey(k.UNIT_PACE_DISPLAY)] ?: "pace",
            mapType = this[stringPreferencesKey(k.MAP_TYPE)] ?: "normal",
            mapTrackWidth = this[stringPreferencesKey(k.MAP_TRACK_WIDTH)] ?: "medium",
            mapShowMediaCluster = this[booleanPreferencesKey(k.MAP_SHOW_MEDIA_CLUSTER)] ?: true,
            ioExportCrs = this[stringPreferencesKey(k.IO_EXPORT_CRS)] ?: "GCJ-02",
            ioExtraFormats = this[stringSetPreferencesKey(k.IO_EXTRA_FORMATS)] ?: emptySet(),
            ioBackupIncludeMedia = this[booleanPreferencesKey(k.IO_BACKUP_INCLUDE_MEDIA)] ?: false,
            ioBackupIncludeChecksum = this[booleanPreferencesKey(k.IO_BACKUP_INCLUDE_CHECKSUM)] ?: true,
            ioImportConflictPolicy = this[stringPreferencesKey(k.IO_IMPORT_CONFLICT_POLICY)] ?: "skip",
            privacyAgreed = this[booleanPreferencesKey(k.PRIVACY_AGREED)] ?: false,
            barometerHintShown = this[booleanPreferencesKey(k.BAROMETER_HINT_SHOWN)] ?: false,
            stepAlgorithmWarnAccepted = this[booleanPreferencesKey(k.STEP_ALGORITHM_WARN_ACCEPTED)] ?: false,
            manualAltitudeCalibrationM = this[doublePreferencesKey(k.MANUAL_ALTITUDE_CALIBRATION_M)],
            // 盲步（盲步 F-BLIND-21）
            blindDefaultDistanceM = this[intPreferencesKey(k.BLIND_DEFAULT_DISTANCE_M)]
                ?: AppSettings().blindDefaultDistanceM,
            blindDefaultMode = this[stringPreferencesKey(k.BLIND_DEFAULT_MODE)]
                ?: AppSettings().blindDefaultMode,
            blindVoiceEnabled = this[booleanPreferencesKey(k.BLIND_VOICE_ENABLED)]
                ?: AppSettings().blindVoiceEnabled,
            blindShowMap = this[booleanPreferencesKey(k.BLIND_SHOW_MAP)] ?: AppSettings().blindShowMap,
            // 个人信息（P-21 / F-PROF-01）
            profileNickname = this[stringPreferencesKey(k.PROFILE_NICKNAME)] ?: AppSettings().profileNickname,
            // 可穿戴健康设备（F-WEAR-12/13；D-82）
            wearCollectEnabled = this[booleanPreferencesKey(k.WEAR_COLLECT_ENABLED)]
                ?: AppSettings().wearCollectEnabled,
            wearSaveEnabled = this[booleanPreferencesKey(k.WEAR_SAVE_ENABLED)]
                ?: AppSettings().wearSaveEnabled,
            wearDeviceId = this[stringPreferencesKey(k.WEAR_DEVICE_ID)] ?: "",
            wearDeviceVendor = this[stringPreferencesKey(k.WEAR_DEVICE_VENDOR)] ?: "",
            wearDeviceName = this[stringPreferencesKey(k.WEAR_DEVICE_NAME)] ?: "",
            wearDeviceIdentity = this[stringPreferencesKey(k.WEAR_DEVICE_IDENTITY)] ?: "",
            // ⚠⚠ **长期密钥**：只存本机、不导出（备份导出是显式白名单 ⇒ 这个键不在其中）
            wearDeviceAuthCode = this[stringPreferencesKey(k.WEAR_DEVICE_AUTH_CODE)] ?: "",
            // ⚠⚠ **华为账号 ID**：敏感凭据 ⇒ 只存本机、不导出（同样不在备份白名单里）
            wearHuaweiAccountId = this[stringPreferencesKey(k.WEAR_HUAWEI_ACCOUNT_ID)] ?: "",
            // 采集频率档位（`Granularity` 的枚举名；认不出来 ⇒ 落回缺省）
            wearCollectGranularity = this[stringPreferencesKey(k.WEAR_COLLECT_GRANULARITY)]
                ?: AppSettings().wearCollectGranularity,
            sleepStagePriority = this[stringPreferencesKey(k.SLEEP_STAGE_PRIORITY)]
                ?: AppSettings().sleepStagePriority,
            // 数据仲裁设置（PRD F-WEAR-39/41/43）
            arbitration = this.toArbitrationSettings(),
        )
    }

    /**
     * 从偏好里**还原仲裁设置**（⚠ 认不出来的键 / 值一律忽略，**不崩**）。
     *
     * ⚠ 键形状见 [ArbitrationSettingsKeys]；值是原始串 / 数字 / 布尔
     *   ⇒ 翻译成仲裁层的枚举是 `:core:data` 映射层的活（这里**不猜**）。
     */
    private fun Preferences.toArbitrationSettings(): ArbitrationSettings {
        val raw = LinkedHashMap<String, LinkedHashMap<String, LinkedHashMap<String, Any>>>()
        for ((key, value) in asMap()) {
            val parsed = ArbitrationSettingsKeys.parse(key.name) ?: continue
            raw.getOrPut(parsed.metricKey) { LinkedHashMap() }
                .getOrPut(parsed.scenarioKey) { LinkedHashMap() }[parsed.field] = value
        }
        if (raw.isEmpty()) return ArbitrationSettings()
        return ArbitrationSettings(
            overrides = raw.mapValues { (_, perScenario) ->
                perScenario.mapValues { (_, fields) -> fields.toArbitrationEntry() }
            },
        )
    }

    /** 一格原始字段 ⇒ 覆盖项（⚠ 类型对不上就当没这一项 ⇒ 落回缺省）。 */
    private fun Map<String, Any>.toArbitrationEntry(): ArbitrationOverrideEntry {
        val k = ArbitrationSettingsKeys
        return ArbitrationOverrideEntry(
            strategy = this[k.FIELD_STRATEGY] as? String,
            sourcePreference = this[k.FIELD_SOURCE_PREFERENCE] as? String,
            priority = (this[k.FIELD_PRIORITY] as? String)
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.takeIf { it.isNotEmpty() },
            switchDebounceMs = (this[k.FIELD_SWITCH_DEBOUNCE_MS] as? Number)?.toLong(),
            minHoldMs = (this[k.FIELD_MIN_HOLD_MS] as? Number)?.toLong(),
            freezeOnFirstValid = this[k.FIELD_FREEZE_ON_FIRST_VALID] as? Boolean,
            fusionAllowed = this[k.FIELD_FUSION_ALLOWED] as? Boolean,
            granularity = this[k.FIELD_GRANULARITY] as? String,
        )
    }

    private suspend fun edit(transform: (MutablePreferences) -> Unit) {
        store.edit(transform)
    }

    override suspend fun editPreferences(transform: (MutablePreferences) -> Unit): Unit = edit(transform)

    override suspend fun setLanguage(v: String): Unit = edit { it[stringPreferencesKey(SettingsKeys.APP_LANGUAGE)] = v }
    override suspend fun setThemeMode(v: String): Unit = edit { it[stringPreferencesKey(SettingsKeys.THEME_MODE)] = v }
    override suspend fun setBodyWeightKg(v: Int): Unit = edit { it[intPreferencesKey(SettingsKeys.BODY_WEIGHT_KG)] = v }
    override suspend fun setAlertMasterEnabled(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.ALERT_MASTER_ENABLED)] = v }

    override suspend fun setAlertVoiceEnabled(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.ALERT_VOICE_ENABLED)] = v }

    override suspend fun setAlertDistanceEnabled(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.ALERT_DISTANCE_ENABLED)] = v }

    override suspend fun setAlertDistanceIntervalM(v: Int): Unit =
        edit { it[intPreferencesKey(SettingsKeys.ALERT_DISTANCE_INTERVAL_M)] = v }

    override suspend fun setAlertAltitudeEnabled(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.ALERT_ALTITUDE_ENABLED)] = v }

    override suspend fun setAlertAltitudeIntervalM(v: Int): Unit =
        edit { it[intPreferencesKey(SettingsKeys.ALERT_ALTITUDE_INTERVAL_M)] = v }

    override suspend fun setAlertVibrateEnabled(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.ALERT_VIBRATE_ENABLED)] = v }

    override suspend fun setRecordLocationMode(v: String): Unit =
        edit { it[stringPreferencesKey(SettingsKeys.RECORD_LOCATION_MODE)] = v }

    override suspend fun setRecordAutoPause(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.RECORD_AUTO_PAUSE)] = v }

    override suspend fun setRecordKeepScreenOn(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.RECORD_KEEP_SCREEN_ON)] = v }

    override suspend fun setRecordBackgroundEnabled(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.RECORD_BACKGROUND_ENABLED)] = v }

    override suspend fun setUnitDistance(v: String): Unit =
        edit { it[stringPreferencesKey(SettingsKeys.UNIT_DISTANCE)] = v }

    override suspend fun setUnitAltitude(v: String): Unit =
        edit { it[stringPreferencesKey(SettingsKeys.UNIT_ALTITUDE)] = v }

    override suspend fun setUnitPaceDisplay(v: String): Unit =
        edit { it[stringPreferencesKey(SettingsKeys.UNIT_PACE_DISPLAY)] = v }

    override suspend fun setMapType(v: String): Unit = edit { it[stringPreferencesKey(SettingsKeys.MAP_TYPE)] = v }
    override suspend fun setMapTrackWidth(v: String): Unit =
        edit { it[stringPreferencesKey(SettingsKeys.MAP_TRACK_WIDTH)] = v }

    override suspend fun setMapShowMediaCluster(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.MAP_SHOW_MEDIA_CLUSTER)] = v }

    override suspend fun setIoExportCrs(v: String): Unit =
        edit { it[stringPreferencesKey(SettingsKeys.IO_EXPORT_CRS)] = v }

    override suspend fun setIoExtraFormats(v: Set<String>): Unit =
        edit { it[stringSetPreferencesKey(SettingsKeys.IO_EXTRA_FORMATS)] = v }

    override suspend fun setIoBackupIncludeMedia(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.IO_BACKUP_INCLUDE_MEDIA)] = v }

    override suspend fun setIoBackupIncludeChecksum(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.IO_BACKUP_INCLUDE_CHECKSUM)] = v }

    override suspend fun setIoImportConflictPolicy(v: String): Unit =
        edit { it[stringPreferencesKey(SettingsKeys.IO_IMPORT_CONFLICT_POLICY)] = v }

    override suspend fun setPrivacyAgreed(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.PRIVACY_AGREED)] = v }

    override suspend fun setBarometerHintShown(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.BAROMETER_HINT_SHOWN)] = v }

    override suspend fun setStepAlgorithmWarnAccepted(v: Boolean): Unit =
        edit { it[booleanPreferencesKey(SettingsKeys.STEP_ALGORITHM_WARN_ACCEPTED)] = v }

    override suspend fun setManualAltitudeCalibrationM(v: Double?): Unit = edit { prefs ->
        val key = doublePreferencesKey(SettingsKeys.MANUAL_ALTITUDE_CALIBRATION_M)
        if (v == null) prefs.remove(key) else prefs[key] = v
    }

    // —— 盲步（盲步 F-BLIND-21）——

    override suspend fun setBlindDefaultDistanceM(v: Int): Unit = edit {
        it[intPreferencesKey(SettingsKeys.BLIND_DEFAULT_DISTANCE_M)] = v
    }

    override suspend fun setBlindDefaultMode(v: String): Unit = edit {
        it[stringPreferencesKey(SettingsKeys.BLIND_DEFAULT_MODE)] = v
    }

    override suspend fun setBlindVoiceEnabled(v: Boolean): Unit = edit {
        it[booleanPreferencesKey(SettingsKeys.BLIND_VOICE_ENABLED)] = v
    }

    override suspend fun setBlindShowMap(v: Boolean): Unit = edit {
        it[booleanPreferencesKey(SettingsKeys.BLIND_SHOW_MAP)] = v
    }

    // —— 个人信息（P-21 / F-PROF-01）——

    override suspend fun setProfileNickname(v: String): Unit = edit {
        it[stringPreferencesKey(SettingsKeys.PROFILE_NICKNAME)] = normalizeNickname(v)
    }

    // —— 可穿戴健康设备（F-WEAR-12/13；D-82）——

    override suspend fun setWearCollectEnabled(v: Boolean): Unit = edit {
        it[booleanPreferencesKey(SettingsKeys.WEAR_COLLECT_ENABLED)] = v
    }

    override suspend fun setWearSaveEnabled(v: Boolean): Unit = edit {
        it[booleanPreferencesKey(SettingsKeys.WEAR_SAVE_ENABLED)] = v
    }

    override suspend fun setWearDevice(id: String, vendor: String, name: String, identity: String): Unit = edit {
        // ⚠ **换设备 ⇒ 旧设备的长期密钥对新设备无效 ⇒ 一并清掉**
        //   （authCode 只对签发它的那台表有效；留着只会让新设备拿着别人的密钥去握手）
        val previousId = it[stringPreferencesKey(SettingsKeys.WEAR_DEVICE_ID)]
        it[stringPreferencesKey(SettingsKeys.WEAR_DEVICE_ID)] = id
        it[stringPreferencesKey(SettingsKeys.WEAR_DEVICE_VENDOR)] = vendor
        it[stringPreferencesKey(SettingsKeys.WEAR_DEVICE_NAME)] = name
        it[stringPreferencesKey(SettingsKeys.WEAR_DEVICE_IDENTITY)] = identity
        if (previousId != null && previousId != id) {
            it.remove(stringPreferencesKey(SettingsKeys.WEAR_DEVICE_AUTH_CODE))
        }
    }

    /**
     * 写入长期密钥（华为 authCode；十六进制）。
     *
     * ⚠ **与登记里的设备对不上 ⇒ 不写**（不把别的设备的密钥挂到当前设备上）。
     */
    override suspend fun setWearDeviceAuthCode(deviceId: String, authCodeHex: String): Unit = edit {
        val registeredId = it[stringPreferencesKey(SettingsKeys.WEAR_DEVICE_ID)]
        if (registeredId != deviceId) return@edit
        it[stringPreferencesKey(SettingsKeys.WEAR_DEVICE_AUTH_CODE)] = authCodeHex
    }

    override suspend fun clearWearDeviceAuthCode(): Unit = edit {
        it.remove(stringPreferencesKey(SettingsKeys.WEAR_DEVICE_AUTH_CODE))
    }

    /**
     * 写入**华为账号 ID**（HMS `huid`；原样透传）。
     *
     * ⚠⚠ **敏感凭据** ⇒ 只存本机、不导出、不上传、不进日志。
     * ⚠ **空串 ⇒ 直接删键**（不留一个「空账号」的痕迹）。
     */
    override suspend fun setWearHuaweiAccountId(value: String): Unit = edit { prefs ->
        val key = stringPreferencesKey(SettingsKeys.WEAR_HUAWEI_ACCOUNT_ID)
        if (value.isBlank()) prefs.remove(key) else prefs[key] = value
    }

    override suspend fun clearWearHuaweiAccountId(): Unit = edit {
        it.remove(stringPreferencesKey(SettingsKeys.WEAR_HUAWEI_ACCOUNT_ID))
    }

    override suspend fun setSleepStagePriority(value: String): Unit = edit {
        it[stringPreferencesKey(SettingsKeys.SLEEP_STAGE_PRIORITY)] = value
    }

    override suspend fun setWearCollectGranularity(value: String): Unit = edit {
        it[stringPreferencesKey(SettingsKeys.WEAR_COLLECT_GRANULARITY)] = value
    }

    /**
     * 清空绑定登记（解绑）。
     *
     * ⚠⚠ **长期密钥一并清掉** —— 否则解绑后旧密钥仍留在本机（换绑别的设备时它毫无用处，
     *   却是能解密旧设备会话的材料 ⇒ 换绑后必须清）。
     */
    override suspend fun clearWearDevice(): Unit = edit {
        it.remove(stringPreferencesKey(SettingsKeys.WEAR_DEVICE_ID))
        it.remove(stringPreferencesKey(SettingsKeys.WEAR_DEVICE_VENDOR))
        it.remove(stringPreferencesKey(SettingsKeys.WEAR_DEVICE_NAME))
        it.remove(stringPreferencesKey(SettingsKeys.WEAR_DEVICE_IDENTITY))
        it.remove(stringPreferencesKey(SettingsKeys.WEAR_DEVICE_AUTH_CODE))
    }

    /**
     * 写入一项**仲裁覆盖**（指标 × 场景）—— 逐字段写。
     *
     * ⚠ **null 的字段 ⇒ 把那个键删掉** ⇒ 该字段沿用缺省（不是存一份「空值」）。
     */
    override suspend fun setArbitrationEntry(
        metricKey: String,
        scenarioKey: String,
        entry: ArbitrationOverrideEntry,
    ): Unit = edit { prefs ->
        prefs.writeArbitrationEntry(metricKey, scenarioKey, entry)
    }

    override suspend fun updateArbitrationEntry(
        metricKey: String,
        scenarioKey: String,
        transform: (ArbitrationOverrideEntry) -> ArbitrationOverrideEntry,
    ): Unit = edit { prefs ->
        val current = prefs.toArbitrationSettings().entryOf(metricKey, scenarioKey)
            ?: ArbitrationOverrideEntry()
        prefs.writeArbitrationEntry(metricKey, scenarioKey, transform(current))
    }

    /**
     * **恢复缺省** = 删掉这一格（指标 × 场景）的全部字段键。
     *
     * ⚠ 同一指标的另一套场景、同一场景的其它指标**都不动**。
     */
    override suspend fun resetArbitrationEntry(metricKey: String, scenarioKey: String): Unit = edit { prefs ->
        for (field in ArbitrationSettingsKeys.ALL_FIELDS) {
            prefs.removeArbitrationField(metricKey, scenarioKey, field)
        }
    }

    /** **全部恢复缺省**（删掉所有 `arbitration_` 前缀的键）。 */
    override suspend fun resetArbitrationSettings(): Unit = edit { prefs ->
        prefs.clearArbitrationSettings()
    }

    /**
     * F-SET-03 恢复默认：清空全部键（首次读取语义即默认值）。
     *
     * L-12：但 `it.clear()` 会连 `privacy_agreed` 一起抹掉 —— 那是「本设备已同意隐私政策」
     * 的记录，属于设备态/合规证据，不是「偏好」。恢复默认后用户会重新撞上隐私门，
     * 而合规上更糟的是：同意记录凭空消失，无法自证此前取得过同意。
     * 与 SettingsBackupMapper.EXCLUDED_KEYS（备份导入不覆盖语言与同意态）保持同一口径。
     */
    override suspend fun resetToDefault(): Unit {
        store.edit { prefs ->
            val language = prefs[stringPreferencesKey(SettingsKeys.APP_LANGUAGE)]
            val privacyAgreed = prefs[booleanPreferencesKey(SettingsKeys.PRIVACY_AGREED)]
            prefs.clear()
            if (language != null) prefs[stringPreferencesKey(SettingsKeys.APP_LANGUAGE)] = language
            if (privacyAgreed != null) {
                prefs[booleanPreferencesKey(SettingsKeys.PRIVACY_AGREED)] = privacyAgreed
            }
        }
    }
}

internal fun MutablePreferences.writeArbitrationEntry(
    metricKey: String,
    scenarioKey: String,
    entry: ArbitrationOverrideEntry,
) {
    val k = ArbitrationSettingsKeys
    writeArbitrationString(metricKey, scenarioKey, k.FIELD_STRATEGY, entry.strategy)
    writeArbitrationString(metricKey, scenarioKey, k.FIELD_SOURCE_PREFERENCE, entry.sourcePreference)
    writeArbitrationString(
        metricKey,
        scenarioKey,
        k.FIELD_PRIORITY,
        entry.priority?.takeIf { it.isNotEmpty() }?.joinToString(","),
    )
    writeArbitrationLong(metricKey, scenarioKey, k.FIELD_SWITCH_DEBOUNCE_MS, entry.switchDebounceMs)
    writeArbitrationLong(metricKey, scenarioKey, k.FIELD_MIN_HOLD_MS, entry.minHoldMs)
    writeArbitrationBoolean(metricKey, scenarioKey, k.FIELD_FREEZE_ON_FIRST_VALID, entry.freezeOnFirstValid)
    writeArbitrationBoolean(metricKey, scenarioKey, k.FIELD_FUSION_ALLOWED, entry.fusionAllowed)
    writeArbitrationString(metricKey, scenarioKey, k.FIELD_GRANULARITY, entry.granularity)
}

fun MutablePreferences.replaceArbitrationSettings(settings: ArbitrationSettings) {
    clearArbitrationSettings()
    settings.overrides.forEach { (metricKey, scenarios) ->
        scenarios.forEach { (scenarioKey, entry) ->
            writeArbitrationEntry(metricKey, scenarioKey, entry)
        }
    }
}

private fun MutablePreferences.clearArbitrationSettings() {
    val names = asMap().keys.map { it.name }
        .filter { it.startsWith(ArbitrationSettingsKeys.PREFIX) }
    for (name in names) {
        remove(stringPreferencesKey(name))
    }
}

private fun MutablePreferences.writeArbitrationString(
    metricKey: String,
    scenarioKey: String,
    field: String,
    value: String?,
) {
    val key = stringPreferencesKey(ArbitrationSettingsKeys.key(metricKey, scenarioKey, field))
    if (value == null) remove(key) else this[key] = value
}

private fun MutablePreferences.writeArbitrationLong(
    metricKey: String,
    scenarioKey: String,
    field: String,
    value: Long?,
) {
    val key = longPreferencesKey(ArbitrationSettingsKeys.key(metricKey, scenarioKey, field))
    if (value == null) remove(key) else this[key] = value
}

private fun MutablePreferences.writeArbitrationBoolean(
    metricKey: String,
    scenarioKey: String,
    field: String,
    value: Boolean?,
) {
    val key = booleanPreferencesKey(ArbitrationSettingsKeys.key(metricKey, scenarioKey, field))
    if (value == null) remove(key) else this[key] = value
}

private fun MutablePreferences.removeArbitrationField(
    metricKey: String,
    scenarioKey: String,
    field: String,
) {
    val name = ArbitrationSettingsKeys.key(metricKey, scenarioKey, field)
    when (field) {
        ArbitrationSettingsKeys.FIELD_SWITCH_DEBOUNCE_MS,
        ArbitrationSettingsKeys.FIELD_MIN_HOLD_MS,
        -> remove(longPreferencesKey(name))

        ArbitrationSettingsKeys.FIELD_FREEZE_ON_FIRST_VALID,
        ArbitrationSettingsKeys.FIELD_FUSION_ALLOWED,
        -> remove(booleanPreferencesKey(name))

        else -> remove(stringPreferencesKey(name))
    }
}

/**
 * 同步读语言偏好（F-I18N-11）：仅 MainActivity.attachBaseContext 用——
 * Activity 重建时基 Context 必须在进入 Compose 前带上语言配置，而 DataStore 只有挂起 API，
 * attachBaseContext 无协程作用域，故 runBlocking 一次（单键读取，首次启动 <10ms，可接受）。
 */
fun readLanguageBlocking(context: Context): String = runBlocking {
    try {
        context.settingsStore.data.first()[stringPreferencesKey(SettingsKeys.APP_LANGUAGE)]
            ?: AppSettings.LANGUAGE_SYSTEM
    } catch (t: Throwable) {
        AppSettings.LANGUAGE_SYSTEM
    }
}
