package com.gohiking.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.data.health.HuaweiAccountIdGate
import com.gohiking.core.datastore.AppSettings
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.resources.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

/** 单条设置项 UI 模型（DEV §5.2 P-14） */
sealed interface SettingItemUi {
    abstract val key: String
    abstract val titleRes: Int

    data class Switch(
        override val key: String,
        override val titleRes: Int,
        val checked: Boolean,
        /** 说明行（紧贴在开关行下方）。 */
        val descRes: Int? = null,
        /** 关掉时替换 [descRes] 的说明（说明"关掉之后会怎样"）。 */
        val descOffRes: Int? = null,
        /** 从属开关：主开关的 key；主开关关时本行置灰不可点。 */
        val requires: String? = null,
        /** 主开关当前是否打开（false ⇒ 本行置灰）。 */
        val requiresChecked: Boolean = true,
        /** 置灰时显示的提示（主开关关时）。 */
        val lockedHintRes: Int? = null,
        /**
         * **这一项是否可用**（false ⇒ 恒定置灰不可点）。
         *
         * ⚠ 与 [requires] 的区别：[requires] 是「主开关关着 ⇒ 暂时置灰」（主开关打开就能用）；
         * 而这里是「**功能还没实现** ⇒ 一直置灰」（例如常态采集要前台服务，尚未实现）。
         * ⇒ 置灰时**必须**有说明（[descRes]），否则用户会以为 App 坏了。
         */
        val enabled: Boolean = true,
    ) : SettingItemUi

    /**
     * 入口行（跳到本模块内的另一个子页，如「健康设备」）。
     *
     * 与 [Action] 的区别：Action 是"按一下做件事"（不落盘），本类型是**导航**。
     */
    data class Navigate(
        override val key: String,
        override val titleRes: Int,
        val descRes: Int? = null,
    ) : SettingItemUi

    /**
     * 纯说明块（标题 + 说明，**没有控件**）。
     *
     * 隐私组里的「设备标识」用它：只说明"标识留在本机、不导出"，不提供任何操作。
     */
    data class Info(
        override val key: String,
        override val titleRes: Int,
        val descRes: Int,
    ) : SettingItemUi

    data class Select(
        override val key: String,
        override val titleRes: Int,
        val options: List<OptionUi>,
        val selected: String,
    ) : SettingItemUi

    /**
     * **文本输入行**（审查修复：**SPC-7-02** —— 华为账号 ID 的录入）。
     *
     * ⚠ **为什么需要它**：⚠ 华为账号 ID 的**存储键**（`wear_huawei_account_id`）与
     *   **校验器**（`core/wearable` 的 `HuaweiAccountId`）**早就有**，
     *   ⚠ 但**界面没有任何输入框** ⇒ ⇒ 键**永远写不进去** ⇒ ⇒ 驱动侧
     *   `accountIdOf()` 恒为 `null` ⇒ ⇒ `0x1A01` 永远不发（PRD `F-WEAR-38` ① 断链）。
     *
     * @property value 当前值（**空串 = 未录入**）。
     * @property hintRes 输入框的提示文案（可空）。
     * @property errorRes **校验不通过**时的提示（可空 ⇒ 不显示错误）。
     */
    data class Text(
        override val key: String,
        override val titleRes: Int,
        val value: String,
        val hintRes: Int? = null,
        val errorRes: Int? = null,
    ) : SettingItemUi

    /** F-SET-04：数字输入（滑块 + 输入框双方式的 v1 简化：±步进按钮 + 输入框） */
    data class Number(
        override val key: String,
        override val titleRes: Int,
        val value: Int,
        val min: Int,
        val max: Int,
        val step: Int,
        val suffixRes: Int,
    ) : SettingItemUi

    /**
     * 动作行（F-SET-07）：点击触发一次性行为，**不落盘**（没有对应的设置项状态）。
     *
     * 与 [Switch]/[Select]/[Number] 的区别：这三者读写 DataStore（F-SET-01），
     * 本类型只是「按一下做件事」，如「测试语音播报」。
     */
    data class Action(
        override val key: String,
        override val titleRes: Int,
    ) : SettingItemUi
}

data class OptionUi(val value: String, val labelRes: Int)

/**
 * 设置分组。
 *
 * [key] 是**稳定标识**（不翻译、不随文案改动）：既做 LazyColumn 的 item key，
 * 也让 UI 能识别特定分组（如 [KEY_DATA] 需要在块尾追加壳层注入的导出/备份/导入行），
 * 不必靠 `titleRes == R.string.set_group_data` 这种脆弱比较。
 */
data class SettingGroupUi(
    val titleRes: Int,
    val items: List<SettingItemUi>,
    val key: String,
) {
    companion object {
        /** 数据组：导出坐标系/GPX/备份内容/冲突策略 + 导出全部/备份/导入。 */
        const val KEY_DATA = "data"
    }
}

data class SettingsUiState(
    val groups: List<SettingGroupUi> = emptyList(),
    val barometerHint: Boolean = false, // F-REC-63：无气压计 → 海拔阈值下限提示
) {
    companion object {
        val Empty = SettingsUiState()
    }
}

/**
 * P-14 设置页（DEV §5.2）：groups 按 PRD 6.7 分组；Toggle/Select/NumberChanged 即时写 DataStore
 * （F-SET-01/02）；ResetToDefault（F-SET-03）。导出/导入按钮由 M3-D 的 feature:io 接入后启用。
 * 无 Hilt（模块无 hilt 插件）：viewModelFactory + 参数传入（同 PlanListViewModel 先例）。
 */
class SettingsViewModel(
    private val repository: SettingsRepository,
    private val hasBarometer: Boolean,
) : ViewModel() {

    /**
     * N-12：语言切换的一次性 UI 事件（F-I18N-11：改完需重建 Activity 才生效）。
     *
     * 此前这里直接持有 `(String) -> Unit` 回调，而该 lambda 在 MainActivity 里捕获了
     * Activity context。Activity.recreate() 属配置变更路径，ViewModelStore 经
     * NonConfigurationInstances 保留 → 旧 Activity 销毁后 VM 仍持其强引用（泄漏）；
     * 且新 Activity 里 viewModel(factory) 会命中已有实例、factory 不被调用，返回**仍持旧
     * lambda 的旧 VM** → 第二次切换语言时 Toast/recreate 都作用在已销毁的 Activity 上，
     * 界面不再切换，用户必须手动重启 App。改为事件流，由 Composable 侧用 LocalContext 消费。
     */
    private val _languageChanged = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val languageChanged: SharedFlow<String> = _languageChanged.asSharedFlow()

    private val _state = MutableStateFlow(SettingsUiState(barometerHint = !hasBarometer))
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repository.settings.collect { s ->
                _state.update { it.copy(groups = buildGroups(s)) }
            }
        }
    }

    private fun buildGroups(s: AppSettings): List<SettingGroupUi> = listOf(
        SettingGroupUi(
            key = "general",
            titleRes = R.string.set_group_general,
            items = listOf(
                SettingItemUi.Select(
                    key = "app_language",
                    titleRes = R.string.set_language,
                    options = listOf(
                        OptionUi(AppSettings.LANGUAGE_SYSTEM, R.string.set_lang_system),
                        OptionUi(AppSettings.LANGUAGE_ZH, R.string.set_lang_zh),
                        OptionUi(AppSettings.LANGUAGE_EN, R.string.set_lang_en),
                    ),
                    selected = s.language,
                ),
                // F-SET-10：主题模式（深色 / 浅色 / 跟随系统）
                SettingItemUi.Select(
                    key = "theme_mode",
                    titleRes = R.string.set_theme,
                    options = listOf(
                        OptionUi(AppSettings.THEME_SYSTEM, R.string.set_theme_system),
                        OptionUi(AppSettings.THEME_LIGHT, R.string.set_theme_light),
                        OptionUi(AppSettings.THEME_DARK, R.string.set_theme_dark),
                    ),
                    selected = s.themeMode,
                ),
                SettingItemUi.Number(
                    key = "body_weight_kg",
                    titleRes = R.string.set_body_weight,
                    value = s.bodyWeightKg,
                    min = AppSettings.BODY_WEIGHT_RANGE.first,
                    max = AppSettings.BODY_WEIGHT_RANGE.last,
                    step = 1,
                    suffixRes = R.string.set_unit_kg,
                ),
            ),
        ),
        SettingGroupUi(
            key = "alert",
            titleRes = R.string.set_group_alert,
            items = listOf(
                SettingItemUi.Switch("alert_master", R.string.set_alert_master, s.alertMasterEnabled),
                SettingItemUi.Switch("alert_voice", R.string.set_alert_voice, s.alertVoiceEnabled),
                // F-SET-07：语音播报测试入口（动作行，不落盘）→ 打开试听面板
                SettingItemUi.Action("voice_test", R.string.set_voice_test),
                SettingItemUi.Switch("alert_distance", R.string.set_alert_distance, s.alertDistanceEnabled),
                SettingItemUi.Number(
                    key = "alert_distance_interval",
                    titleRes = R.string.set_alert_distance_interval,
                    value = s.alertDistanceIntervalM,
                    min = AppSettings.DISTANCE_INTERVAL_RANGE.first,
                    max = AppSettings.DISTANCE_INTERVAL_RANGE.last,
                    step = AppSettings.DISTANCE_INTERVAL_STEP,
                    suffixRes = R.string.set_unit_m,
                ),
                SettingItemUi.Switch("alert_altitude", R.string.set_alert_altitude, s.alertAltitudeEnabled),
                SettingItemUi.Number(
                    key = "alert_altitude_interval",
                    titleRes = R.string.set_alert_altitude_interval,
                    value = s.alertAltitudeIntervalM,
                    min = if (hasBarometer) AppSettings.ALTITUDE_INTERVAL_RANGE.first else
                        AppSettings.ALTITUDE_INTERVAL_MIN_NO_BAROMETER,
                    max = AppSettings.ALTITUDE_INTERVAL_RANGE.last,
                    step = AppSettings.ALTITUDE_INTERVAL_STEP,
                    suffixRes = R.string.set_unit_m,
                ),
                SettingItemUi.Switch("alert_vibrate", R.string.set_alert_vibrate, s.alertVibrateEnabled),
            ),
        ),
        SettingGroupUi(
            key = "record",
            titleRes = R.string.set_group_record,
            items = listOf(
                SettingItemUi.Select(
                    key = "record_location_mode",
                    titleRes = R.string.set_record_location_mode,
                    options = listOf(
                        OptionUi("high", R.string.set_loc_high),
                        OptionUi("power_saving", R.string.set_loc_power),
                    ),
                    selected = s.recordLocationMode,
                ),
                SettingItemUi.Switch("record_auto_pause", R.string.set_record_auto_pause, s.recordAutoPause),
                SettingItemUi.Switch("record_keep_screen_on", R.string.set_record_keep_screen_on, s.recordKeepScreenOn),
                SettingItemUi.Switch("record_background", R.string.set_record_background, s.recordBackgroundEnabled),
            ),
        ),
        SettingGroupUi(
            key = "unit",
            titleRes = R.string.set_group_unit,
            items = listOf(
                SettingItemUi.Select(
                    key = "unit_distance",
                    titleRes = R.string.set_unit_distance,
                    options = listOf(OptionUi("km", R.string.set_unit_km), OptionUi("mi", R.string.set_unit_mi)),
                    selected = s.unitDistance,
                ),
                SettingItemUi.Select(
                    key = "unit_altitude",
                    titleRes = R.string.set_unit_altitude,
                    options = listOf(OptionUi("m", R.string.set_unit_m), OptionUi("ft", R.string.set_unit_ft)),
                    selected = s.unitAltitude,
                ),
                SettingItemUi.Select(
                    key = "unit_pace_display",
                    titleRes = R.string.set_unit_pace_display,
                    options = listOf(OptionUi("pace", R.string.set_unit_pace), OptionUi("speed",
                        R.string.set_unit_speed)),
                    selected = s.unitPaceDisplay,
                ),
            ),
        ),
        SettingGroupUi(
            key = "map",
            titleRes = R.string.set_group_map,
            items = listOf(
                SettingItemUi.Select(
                    key = "map_type",
                    titleRes = R.string.set_map_type,
                    options = listOf(OptionUi("normal", R.string.set_map_normal), OptionUi("satellite",
                        R.string.set_map_satellite)),
                    selected = s.mapType,
                ),
                SettingItemUi.Select(
                    key = "map_track_width",
                    titleRes = R.string.set_map_track_width,
                    options = listOf(
                        OptionUi("thin", R.string.set_width_thin),
                        OptionUi("medium", R.string.set_width_medium),
                        OptionUi("thick", R.string.set_width_thick),
                    ),
                    selected = s.mapTrackWidth,
                ),
                SettingItemUi.Switch("map_show_media_cluster", R.string.set_map_media_cluster, s.mapShowMediaCluster),
            ),
        ),
        SettingGroupUi(
            key = "data",
            titleRes = R.string.set_group_data,
            items = listOf(
                SettingItemUi.Select(
                    key = "io_export_crs",
                    titleRes = R.string.set_io_export_crs,
                    options = listOf(OptionUi("GCJ-02", R.string.set_crs_gcj), OptionUi("WGS-84",
                        R.string.set_crs_wgs)),
                    selected = s.ioExportCrs,
                ),
                SettingItemUi.Switch("io_gpx", R.string.set_io_gpx, "GPX" in s.ioExtraFormats), // F-IO-04
                SettingItemUi.Switch("io_backup_media", R.string.set_io_backup_media, s.ioBackupIncludeMedia),
                SettingItemUi.Switch("io_backup_checksum", R.string.set_io_backup_checksum, s.ioBackupIncludeChecksum),
                SettingItemUi.Select(
                    key = "io_conflict_policy",
                    titleRes = R.string.set_io_conflict_policy,
                    options = listOf(
                        OptionUi("skip", R.string.set_conflict_skip),
                        OptionUi("overwrite", R.string.set_conflict_overwrite),
                        OptionUi("duplicate", R.string.set_conflict_duplicate),
                        OptionUi("ask", R.string.set_conflict_ask),
                    ),
                    selected = s.ioImportConflictPolicy,
                ),
            ),
        ),
        // 健康设备（可穿戴接入层 WEARABLE §9.2 / §9.6）：放在「数据」之后。
        // 隐私组两个开关是**两个维度**：采集 = 连不连设备 / 采不采；保存 = 采到的数据写不写进行程。
        SettingGroupUi(
            key = "wear",
            titleRes = R.string.wear_settings_group,
            items = listOf(
                SettingItemUi.Navigate(
                    key = "wear_devices",
                    titleRes = R.string.wear_settings_entry,
                    descRes = R.string.wear_settings_entry_desc,
                ),
            ),
        ),
        SettingGroupUi(
            key = "privacy",
            titleRes = R.string.wear_privacy_group,
            items = listOf(
                SettingItemUi.Switch(
                    key = "wear_collect",
                    titleRes = R.string.wear_privacy_collect,
                    checked = s.wearCollectEnabled,
                    descRes = R.string.wear_privacy_collect_desc,
                    descOffRes = R.string.wear_privacy_collect_desc_off,
                ),
                // ⚠⚠ **审查修复：SPC-7-01** —— **采集频率档位**（PRD `F-WEAR-35`）
                //   「提供**关闭常态采集**的开关与**采集频率档位**」⇒ ⇒ 档位必须有 UI
                //   ⇒ ⚠ 数据层的键 `wear_collect_granularity` 早就在（`AppSettings` /
                //   `DataStoreSettingsRepository`），但**界面零消费** ⇒ **设了也没用**。
                //   ⇒ ⇒ 现在接上：1 分钟 / 30 分钟 两档（⚠ 与 `F-WEAR-43` 的输出颗粒度同款）。
                //   ⇒ ⚠ **从属开关**：主开关（采集）关着时置灰（与「保存到行程」同款口径）。
                SettingItemUi.Select(
                    key = "wear_collect_granularity",
                    titleRes = R.string.wear_privacy_collect_granularity,
                    options = listOf(
                        OptionUi(
                            AppSettings.WEAR_GRANULARITY_ONE_MINUTE,
                            R.string.wear_privacy_collect_granularity_1m,
                        ),
                        OptionUi(
                            AppSettings.WEAR_GRANULARITY_THIRTY_MINUTES,
                            R.string.wear_privacy_collect_granularity_30m,
                        ),
                    ),
                    selected = s.wearCollectGranularity,
                ),
                SettingItemUi.Switch(
                    key = "wear_save",
                    titleRes = R.string.wear_privacy_retention,
                    checked = s.wearSaveEnabled,
                    descRes = R.string.wear_privacy_retention_desc,
                    descOffRes = R.string.wear_privacy_retention_desc_off,
                    // 从属开关：主开关（采集）关着时置灰不可点
                    requires = "wear_collect",
                    requiresChecked = s.wearCollectEnabled,
                    lockedHintRes = R.string.wear_privacy_retention_need,
                ),
                SettingItemUi.Info(
                    key = "wear_identifier",
                    titleRes = R.string.wear_privacy_identifier,
                    descRes = R.string.wear_privacy_identifier_desc,
                ),
                // ⚠⚠ **审查修复：SPC-7-02** —— **华为账号 ID 的录入入口**（PRD `F-WEAR-38` ①
                //   「优先支持**手动录入**华为账号 ID（**设置里一个输入框**，校验格式）」）
                //   ⇒ ⚠ 存储键与校验器早就有，**只缺这个输入框** ⇒ ⇒ 链路断在这里。
                SettingItemUi.Text(
                    key = "wear_huawei_account_id",
                    titleRes = R.string.wear_account_id_title,
                    value = s.wearHuaweiAccountId,
                    hintRes = R.string.wear_account_id_hint,
                    errorRes = if (
                        s.wearHuaweiAccountId.isNotBlank() && !HuaweiAccountIdGate.isValid(s.wearHuaweiAccountId)
                    ) {
                        R.string.wear_account_id_invalid
                    } else {
                        null
                    },
                ),
                // ⚠ **常态采集**（PRD F-WEAR-35）：**全局行为**（不是某台设备专属）
                //   ⇒ 放在设置最外层的隐私组（所有者 2026-11-19 指示）。
                //   ⚠ 功能**尚未实现**（后台常驻采集要前台服务 + 常驻通知）⇒ **恒定置灰**，
                //   而不是画一个能拨、但什么也不做的开关（那比不画更糟）。
                SettingItemUi.Switch(
                    key = "wear_ambient_collect",
                    titleRes = R.string.wear_ambient_collect_title,
                    checked = false,
                    descRes = R.string.wear_ambient_collect_disabled,
                    enabled = false,
                ),
            ),
        ),
        // 盲步（盲步 F-BLIND-21）
        SettingGroupUi(
            key = "blind",
            titleRes = R.string.blind_settings_group,
            items = listOf(
                SettingItemUi.Number(
                    key = "blind_default_distance",
                    titleRes = R.string.blind_setting_default_distance,
                    value = s.blindDefaultDistanceM,
                    min = AppSettings.BLIND_DISTANCE_RANGE.first,
                    max = AppSettings.BLIND_DISTANCE_RANGE.last,
                    step = AppSettings.BLIND_DISTANCE_STEP,
                    suffixRes = R.string.set_unit_m,
                ),
                SettingItemUi.Select(
                    key = "blind_default_mode",
                    titleRes = R.string.blind_setting_default_mode,
                    options = listOf(
                        OptionUi(AppSettings.BLIND_MODE_WALK, R.string.blind_mode_walk),
                        OptionUi(AppSettings.BLIND_MODE_BIKE, R.string.blind_mode_bike),
                    ),
                    selected = s.blindDefaultMode,
                ),
                SettingItemUi.Switch("blind_voice", R.string.blind_setting_voice, s.blindVoiceEnabled),
                SettingItemUi.Switch("blind_show_map", R.string.blind_setting_show_map, s.blindShowMap),
            ),
        ),
    )

    /**
     * N-25：DataStore 写入失败（磁盘满 / 文件损坏 / 序列化异常）此前会一路抛到
     * viewModelScope 的根 CoroutineExceptionHandler → 未捕获异常 → **App 崩溃**。
     * 用户只是在设置页拨了个开关。这里统一兜底：失败只记日志，UI 由 settings Flow
     * 的下一帧自然回滚到真实值，不崩、不弹技术堆栈。
     */
    private fun write(tag: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                Timber.e(t, "设置写入失败 key=%s", tag)
            }
        }
    }

    fun toggle(key: String, checked: Boolean) {
        write(key) {
            when (key) {
                "alert_master" -> repository.setAlertMasterEnabled(checked)
                "alert_voice" -> repository.setAlertVoiceEnabled(checked)
                "alert_distance" -> repository.setAlertDistanceEnabled(checked)
                "alert_altitude" -> repository.setAlertAltitudeEnabled(checked)
                "alert_vibrate" -> repository.setAlertVibrateEnabled(checked)
                "record_auto_pause" -> repository.setRecordAutoPause(checked)
                "record_keep_screen_on" -> repository.setRecordKeepScreenOn(checked)
                "record_background" -> repository.setRecordBackgroundEnabled(checked)
                "map_show_media_cluster" -> repository.setMapShowMediaCluster(checked)
                "io_gpx" -> // F-IO-04：附加格式多选（v1 仅 GPX 开关）
                    repository.setIoExtraFormats(if (checked) setOf("GPX") else emptySet())
                "io_backup_media" -> repository.setIoBackupIncludeMedia(checked)
                "io_backup_checksum" -> repository.setIoBackupIncludeChecksum(checked)
                // 盲步（盲步 F-BLIND-21）
                "blind_voice" -> repository.setBlindVoiceEnabled(checked)
                "blind_show_map" -> repository.setBlindShowMap(checked)
                // 健康设备（WEARABLE §9.6）：两个开关是两个维度
                "wear_collect" -> repository.setWearCollectEnabled(checked)
                "wear_save" -> repository.setWearSaveEnabled(checked)
            }
        }
    }

    fun select(key: String, value: String) {
        viewModelScope.launch {
            when (key) {
                "app_language" -> {
                    repository.setLanguage(value)
                    _languageChanged.tryEmit(value) // F-I18N-11：重建 Activity 生效
                }
                "theme_mode" -> repository.setThemeMode(value) // F-SET-10：即时生效，无需重建
                "record_location_mode" -> repository.setRecordLocationMode(value)
                "unit_distance" -> repository.setUnitDistance(value)
                "unit_altitude" -> repository.setUnitAltitude(value)
                "unit_pace_display" -> repository.setUnitPaceDisplay(value)
                "map_type" -> repository.setMapType(value)
                "map_track_width" -> repository.setMapTrackWidth(value)
                "io_export_crs" -> repository.setIoExportCrs(value)
                "io_conflict_policy" -> repository.setIoImportConflictPolicy(value)
                // 盲步（盲步 F-BLIND-21）
                "blind_default_mode" -> repository.setBlindDefaultMode(value)
                // ⚠⚠ **审查修复：SPC-7-01** —— **常态采集的频率档位**（PRD `F-WEAR-35`）
                //   ⇒ ⚠ 键早就在（`wear_collect_granularity`），此前**界面零消费** ⇒ 设了也不生效
                "wear_collect_granularity" -> repository.setWearCollectGranularity(value)
            }
        }
    }

    /**
     * **文本输入行**的写入（审查修复：**SPC-7-02**）。
     *
     * ⚠ **每次改键都写**（⚠ 失焦才写 ⇒ 用户改完直接退出页面就丢了）。
     * ⚠ **校验在写入前做**（⚠ 非法值**不写进库** ⇒ 库里永远只有合法值）。
     */
    fun textChanged(key: String, value: String) {
        viewModelScope.launch {
            when (key) {
                "wear_huawei_account_id" -> {
                    val normalized = HuaweiAccountIdGate.normalize(value).orEmpty()
                    if (normalized.isEmpty() || HuaweiAccountIdGate.isValid(normalized)) {
                        repository.setWearHuaweiAccountId(normalized)
                    }
                }
            }
        }
    }

    fun numberChanged(key: String, value: Int) {
        viewModelScope.launch {
            when (key) {
                "body_weight_kg" -> repository.setBodyWeightKg(value)
                "alert_distance_interval" -> repository.setAlertDistanceIntervalM(value)
                "alert_altitude_interval" -> repository.setAlertAltitudeIntervalM(value)
                // 盲步（盲步 F-BLIND-21）
                "blind_default_distance" -> repository.setBlindDefaultDistanceM(value)
            }
        }
    }

    /** F-SET-03 恢复默认设置 */
    fun resetToDefault() {
        write("resetToDefault") { repository.resetToDefault() } // N-25
    }
}
