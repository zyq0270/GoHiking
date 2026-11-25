package com.gohiking.core.data.io

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.gohiking.core.datastore.AppSettings
import com.gohiking.core.datastore.ArbitrationOverrideEntry
import com.gohiking.core.datastore.ArbitrationSettings
import com.gohiking.core.datastore.SettingsKeys
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.datastore.normalizeNickname
import com.gohiking.core.datastore.replaceArbitrationSettings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * settings.json 的序列化 / diff / 应用（F-IO-36/37，PRD 7.4）。
 * - 备份照写全量键；导入 diff 只列与当前值不同的项；
 * - 语言 app_language 始终不导入（F-IO-37）；privacy_agreed 同属设备态一并排除；
 * - 阈值类写回前过 AppSettings.validate(hasBarometer)（F-ALERT-12/22）。
 */
object SettingsBackupMapper {

    private const val ARBITRATION_KEY = "arbitration"

    /** F-IO-37：永不导入的键 */
    val EXCLUDED_KEYS = setOf(SettingsKeys.APP_LANGUAGE, SettingsKeys.PRIVACY_AGREED)

    fun toJson(s: AppSettings): JsonObject = buildJsonObject {
        val k = SettingsKeys
        put(k.APP_LANGUAGE, s.language)
        put(k.THEME_MODE, s.themeMode)
        put(k.BODY_WEIGHT_KG, s.bodyWeightKg)
        put(k.ALERT_MASTER_ENABLED, s.alertMasterEnabled)
        put(k.ALERT_VOICE_ENABLED, s.alertVoiceEnabled)
        put(k.ALERT_DISTANCE_ENABLED, s.alertDistanceEnabled)
        put(k.ALERT_DISTANCE_INTERVAL_M, s.alertDistanceIntervalM)
        put(k.ALERT_ALTITUDE_ENABLED, s.alertAltitudeEnabled)
        put(k.ALERT_ALTITUDE_INTERVAL_M, s.alertAltitudeIntervalM)
        put(k.ALERT_VIBRATE_ENABLED, s.alertVibrateEnabled)
        put(k.RECORD_LOCATION_MODE, s.recordLocationMode)
        put(k.RECORD_AUTO_PAUSE, s.recordAutoPause)
        put(k.RECORD_KEEP_SCREEN_ON, s.recordKeepScreenOn)
        put(k.RECORD_BACKGROUND_ENABLED, s.recordBackgroundEnabled)
        put(k.UNIT_DISTANCE, s.unitDistance)
        put(k.UNIT_ALTITUDE, s.unitAltitude)
        put(k.UNIT_PACE_DISPLAY, s.unitPaceDisplay)
        put(k.MAP_TYPE, s.mapType)
        put(k.MAP_TRACK_WIDTH, s.mapTrackWidth)
        put(k.MAP_SHOW_MEDIA_CLUSTER, s.mapShowMediaCluster)
        put(k.IO_EXPORT_CRS, s.ioExportCrs)
        put(k.IO_EXTRA_FORMATS, JsonArray(s.ioExtraFormats.map { JsonPrimitive(it) }))
        put(k.IO_BACKUP_INCLUDE_MEDIA, s.ioBackupIncludeMedia)
        put(k.IO_BACKUP_INCLUDE_CHECKSUM, s.ioBackupIncludeChecksum)
        put(k.IO_IMPORT_CONFLICT_POLICY, s.ioImportConflictPolicy)
        put(k.BAROMETER_HINT_SHOWN, s.barometerHintShown)
        put(k.STEP_ALGORITHM_WARN_ACCEPTED, s.stepAlgorithmWarnAccepted)
        when (val calibration = s.manualAltitudeCalibrationM) {
            null -> put(k.MANUAL_ALTITUDE_CALIBRATION_M, JsonNull)
            else -> put(k.MANUAL_ALTITUDE_CALIBRATION_M, calibration)
        }
        put(k.BLIND_DEFAULT_DISTANCE_M, s.blindDefaultDistanceM)
        put(k.BLIND_DEFAULT_MODE, s.blindDefaultMode)
        put(k.BLIND_VOICE_ENABLED, s.blindVoiceEnabled)
        put(k.BLIND_SHOW_MAP, s.blindShowMap)
        put(k.PROFILE_NICKNAME, s.profileNickname)
        put(k.WEAR_COLLECT_ENABLED, s.wearCollectEnabled)
        put(k.WEAR_SAVE_ENABLED, s.wearSaveEnabled)
        put(k.WEAR_COLLECT_GRANULARITY, s.wearCollectGranularity)
        put(k.SLEEP_STAGE_PRIORITY, s.sleepStagePriority)
        put(ARBITRATION_KEY, arbitrationJson(s.arbitration))
    }

    data class Change(val key: String, val currentValue: String, val backupValue: String)

    /** 与当前设置的差异（只列将改变的项，F-IO-37；排除 EXCLUDED_KEYS） */
    fun diff(current: AppSettings, backup: JsonObject): List<Change> = backup
        .filterKeys { it !in EXCLUDED_KEYS }
        .mapNotNull { (key, value) ->
            val cur = displayOf(current, key) ?: return@mapNotNull null // 未知键忽略（F-IO-50）
            val bak = displayOf(value)
            if (cur != bak) Change(key, cur, bak) else null
        }

    /** 在一次 DataStore 事务内应用全部差异，避免恢复中途失败留下半套设置。 */
    suspend fun apply(repository: SettingsRepository, changes: List<Change>, hasBarometer: Boolean) {
        val values = changes.filter { it.key !in EXCLUDED_KEYS }.associate { it.key to it.backupValue }
        val validated = AppSettings(
            alertDistanceIntervalM = values[SettingsKeys.ALERT_DISTANCE_INTERVAL_M]?.toIntOrNull()
                ?: AppSettings().alertDistanceIntervalM,
            alertAltitudeIntervalM = values[SettingsKeys.ALERT_ALTITUDE_INTERVAL_M]?.toIntOrNull()
                ?: AppSettings().alertAltitudeIntervalM,
            bodyWeightKg = values[SettingsKeys.BODY_WEIGHT_KG]?.toIntOrNull() ?: AppSettings().bodyWeightKg,
            blindDefaultDistanceM = values[SettingsKeys.BLIND_DEFAULT_DISTANCE_M]?.toIntOrNull()
                ?: AppSettings().blindDefaultDistanceM,
        ).validate(hasBarometer)
        repository.editPreferences { prefs ->
            changes.filter { it.key !in EXCLUDED_KEYS }.forEach { change ->
                writeChange(prefs, change, validated)
            }
        }
    }

    private fun writeChange(prefs: MutablePreferences, change: Change, validated: AppSettings) {
        val k = SettingsKeys
        val value = change.backupValue
        fun putString(key: String) { prefs[stringPreferencesKey(key)] = value }
        fun putBoolean(key: String) {
            value.toBooleanStrictOrNull()?.let { prefs[booleanPreferencesKey(key)] = it }
        }
        fun putInt(key: String) {
            value.toIntOrNull()?.let { prefs[intPreferencesKey(key)] = it }
        }
        when (change.key) {
            k.THEME_MODE, k.RECORD_LOCATION_MODE, k.UNIT_DISTANCE, k.UNIT_ALTITUDE,
            k.UNIT_PACE_DISPLAY, k.MAP_TYPE, k.MAP_TRACK_WIDTH, k.IO_EXPORT_CRS,
            k.IO_IMPORT_CONFLICT_POLICY, k.BLIND_DEFAULT_MODE, k.WEAR_COLLECT_GRANULARITY,
            k.SLEEP_STAGE_PRIORITY,
            -> putString(change.key)
            k.ALERT_MASTER_ENABLED, k.ALERT_VOICE_ENABLED, k.ALERT_DISTANCE_ENABLED,
            k.ALERT_ALTITUDE_ENABLED, k.ALERT_VIBRATE_ENABLED, k.RECORD_AUTO_PAUSE,
            k.RECORD_KEEP_SCREEN_ON, k.RECORD_BACKGROUND_ENABLED, k.MAP_SHOW_MEDIA_CLUSTER,
            k.IO_BACKUP_INCLUDE_MEDIA, k.IO_BACKUP_INCLUDE_CHECKSUM, k.BAROMETER_HINT_SHOWN,
            k.STEP_ALGORITHM_WARN_ACCEPTED, k.BLIND_VOICE_ENABLED, k.BLIND_SHOW_MAP,
            k.WEAR_COLLECT_ENABLED, k.WEAR_SAVE_ENABLED,
            -> putBoolean(change.key)
            k.ALERT_DISTANCE_INTERVAL_M -> prefs[intPreferencesKey(change.key)] =
                validated.alertDistanceIntervalM
            k.ALERT_ALTITUDE_INTERVAL_M -> prefs[intPreferencesKey(change.key)] =
                validated.alertAltitudeIntervalM
            k.BODY_WEIGHT_KG -> prefs[intPreferencesKey(change.key)] = validated.bodyWeightKg
            k.BLIND_DEFAULT_DISTANCE_M -> prefs[intPreferencesKey(change.key)] =
                validated.blindDefaultDistanceM
            k.IO_EXTRA_FORMATS -> prefs[stringSetPreferencesKey(change.key)] =
                value.split(',').filter { it.isNotBlank() }.toSet()
            k.PROFILE_NICKNAME -> prefs[stringPreferencesKey(change.key)] = normalizeNickname(value)
            k.MANUAL_ALTITUDE_CALIBRATION_M -> value.toDoubleOrNull()?.let {
                prefs[doublePreferencesKey(change.key)] = it
            } ?: prefs.remove(doublePreferencesKey(change.key))
            ARBITRATION_KEY -> arbitrationFromJson(value)?.let { prefs.replaceArbitrationSettings(it) }
        }
    }

    private fun arbitrationJson(settings: ArbitrationSettings): JsonObject = buildJsonObject {
        settings.overrides.toSortedMap().forEach { (metricKey, scenarios) ->
            put(metricKey, buildJsonObject {
                scenarios.toSortedMap().forEach { (scenarioKey, entry) ->
                    put(scenarioKey, buildJsonObject {
                        entry.strategy?.let { put("strategy", it) }
                        entry.sourcePreference?.let { put("sourcePreference", it) }
                        entry.priority?.let { put("priority", JsonArray(it.map(::JsonPrimitive))) }
                        entry.switchDebounceMs?.let { put("switchDebounceMs", it) }
                        entry.minHoldMs?.let { put("minHoldMs", it) }
                        entry.freezeOnFirstValid?.let { put("freezeOnFirstValid", it) }
                        entry.fusionAllowed?.let { put("fusionAllowed", it) }
                        entry.granularity?.let { put("granularity", it) }
                    })
                }
            })
        }
    }

    private fun arbitrationFromJson(value: String): ArbitrationSettings? = try {
        val root = IoCodecs.json.parseToJsonElement(value).jsonObject
        val overrides = root.entries.associate { (metricKey, metricValue) ->
            metricKey to metricValue.jsonObject.entries.associate { (scenarioKey, scenarioValue) ->
                val entry = scenarioValue.jsonObject
                scenarioKey to ArbitrationOverrideEntry(
                    strategy = entry["strategy"]?.jsonPrimitive?.content,
                    sourcePreference = entry["sourcePreference"]?.jsonPrimitive?.content,
                    priority = entry["priority"]?.jsonArray?.map { it.jsonPrimitive.content },
                    switchDebounceMs = entry["switchDebounceMs"]?.jsonPrimitive?.content?.toLongOrNull(),
                    minHoldMs = entry["minHoldMs"]?.jsonPrimitive?.content?.toLongOrNull(),
                    freezeOnFirstValid = entry["freezeOnFirstValid"]?.jsonPrimitive?.content?.toBooleanStrictOrNull(),
                    fusionAllowed = entry["fusionAllowed"]?.jsonPrimitive?.content?.toBooleanStrictOrNull(),
                    granularity = entry["granularity"]?.jsonPrimitive?.content,
                )
            }
        }
        ArbitrationSettings(overrides)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun displayOf(s: AppSettings, key: String): String? = when (key) {
        SettingsKeys.APP_LANGUAGE -> s.language
        SettingsKeys.THEME_MODE -> s.themeMode
        SettingsKeys.BODY_WEIGHT_KG -> s.bodyWeightKg.toString()
        SettingsKeys.ALERT_MASTER_ENABLED -> s.alertMasterEnabled.toString()
        SettingsKeys.ALERT_VOICE_ENABLED -> s.alertVoiceEnabled.toString()
        SettingsKeys.ALERT_DISTANCE_ENABLED -> s.alertDistanceEnabled.toString()
        SettingsKeys.ALERT_DISTANCE_INTERVAL_M -> s.alertDistanceIntervalM.toString()
        SettingsKeys.ALERT_ALTITUDE_ENABLED -> s.alertAltitudeEnabled.toString()
        SettingsKeys.ALERT_ALTITUDE_INTERVAL_M -> s.alertAltitudeIntervalM.toString()
        SettingsKeys.ALERT_VIBRATE_ENABLED -> s.alertVibrateEnabled.toString()
        SettingsKeys.RECORD_LOCATION_MODE -> s.recordLocationMode
        SettingsKeys.RECORD_AUTO_PAUSE -> s.recordAutoPause.toString()
        SettingsKeys.RECORD_KEEP_SCREEN_ON -> s.recordKeepScreenOn.toString()
        SettingsKeys.RECORD_BACKGROUND_ENABLED -> s.recordBackgroundEnabled.toString()
        SettingsKeys.UNIT_DISTANCE -> s.unitDistance
        SettingsKeys.UNIT_ALTITUDE -> s.unitAltitude
        SettingsKeys.UNIT_PACE_DISPLAY -> s.unitPaceDisplay
        SettingsKeys.MAP_TYPE -> s.mapType
        SettingsKeys.MAP_TRACK_WIDTH -> s.mapTrackWidth
        SettingsKeys.MAP_SHOW_MEDIA_CLUSTER -> s.mapShowMediaCluster.toString()
        SettingsKeys.IO_EXPORT_CRS -> s.ioExportCrs
        SettingsKeys.IO_EXTRA_FORMATS -> s.ioExtraFormats.sorted().joinToString(",")
        SettingsKeys.IO_BACKUP_INCLUDE_MEDIA -> s.ioBackupIncludeMedia.toString()
        SettingsKeys.IO_BACKUP_INCLUDE_CHECKSUM -> s.ioBackupIncludeChecksum.toString()
        SettingsKeys.IO_IMPORT_CONFLICT_POLICY -> s.ioImportConflictPolicy
        SettingsKeys.BAROMETER_HINT_SHOWN -> s.barometerHintShown.toString()
        SettingsKeys.STEP_ALGORITHM_WARN_ACCEPTED -> s.stepAlgorithmWarnAccepted.toString()
        SettingsKeys.MANUAL_ALTITUDE_CALIBRATION_M -> s.manualAltitudeCalibrationM?.toString() ?: "null"
        SettingsKeys.BLIND_DEFAULT_DISTANCE_M -> s.blindDefaultDistanceM.toString()
        SettingsKeys.BLIND_DEFAULT_MODE -> s.blindDefaultMode
        SettingsKeys.BLIND_VOICE_ENABLED -> s.blindVoiceEnabled.toString()
        SettingsKeys.BLIND_SHOW_MAP -> s.blindShowMap.toString()
        SettingsKeys.PROFILE_NICKNAME -> s.profileNickname
        SettingsKeys.WEAR_COLLECT_ENABLED -> s.wearCollectEnabled.toString()
        SettingsKeys.WEAR_SAVE_ENABLED -> s.wearSaveEnabled.toString()
        SettingsKeys.WEAR_COLLECT_GRANULARITY -> s.wearCollectGranularity
        SettingsKeys.SLEEP_STAGE_PRIORITY -> s.sleepStagePriority
        ARBITRATION_KEY -> arbitrationJson(s.arbitration).toString()
        else -> null // 未知键 → 忽略（F-IO-50 向后兼容）
    }

    private fun displayOf(value: kotlinx.serialization.json.JsonElement): String = when {
        value is JsonNull -> "null"
        value is JsonArray -> value.jsonArray.joinToString(",") { it.jsonPrimitive.content }
        else -> (value as? JsonPrimitive)?.content ?: value.toString()
    }
}
