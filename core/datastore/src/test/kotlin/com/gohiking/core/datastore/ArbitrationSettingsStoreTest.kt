package com.gohiking.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **仲裁设置的持久化**（PRD `F-WEAR-39` / `F-WEAR-41`；DEV §9.3 **D-115** ⑧）。
 *
 * ## 为什么能在 JVM 上测
 *
 * ⚠ 仓储的**主构造参数是 [DataStore]**（不是 Context）⇒ 单测直接造一个真实的
 *   preferences DataStore（临时文件）⇒ 验的是**真的读写**，不是打桩。
 *
 * ## 覆盖的边界
 *
 * - 写入 → 读回一致；
 * - **恢复缺省 = 删掉该项覆盖**（不是写一份「等于缺省」的值）；
 * - **两套场景互不影响**；
 * - 认不出来的键 / 值**不崩**。
 */
class ArbitrationSettingsStoreTest {

    @Test
    fun `默认没有任何仲裁覆盖`() = runTest {
        val repo = repository(backgroundScope)

        val settings = repo.settings.first()

        assertTrue(settings.arbitration.isDefault)
        assertEquals(ArbitrationSettings(), settings.arbitration)
        assertNull(settings.arbitration.entryOf(METRIC, SCENARIO))
    }

    @Test
    fun `写入的仲裁覆盖能原样读回`() = runTest {
        val repo = repository(backgroundScope)

        repo.setArbitrationEntry(
            metricKey = METRIC,
            scenarioKey = SCENARIO,
            entry = ArbitrationOverrideEntry(
                strategy = "FALLBACK",
                sourcePreference = "PHONE_FIRST",
                priority = listOf("WEARABLE|huawei-watch|dev-1|heart-rate"),
                switchDebounceMs = 12_345L,
                minHoldMs = 60_000L,
                freezeOnFirstValid = true,
                fusionAllowed = false,
                granularity = "ONE_MINUTE",
            ),
        )

        val entry = repo.settings.first().arbitration.entryOf(METRIC, SCENARIO)
        assertEquals("FALLBACK", entry?.strategy)
        assertEquals("PHONE_FIRST", entry?.sourcePreference)
        assertEquals(listOf("WEARABLE|huawei-watch|dev-1|heart-rate"), entry?.priority)
        assertEquals(12_345L, entry?.switchDebounceMs)
        assertEquals(60_000L, entry?.minHoldMs)
        assertEquals(true, entry?.freezeOnFirstValid)
        assertEquals(false, entry?.fusionAllowed)
        assertEquals("ONE_MINUTE", entry?.granularity)
        assertTrue(repo.settings.first().arbitration.isOverridden(METRIC, SCENARIO))
    }

    @Test
    fun `恢复缺省 删掉该项覆盖 其它格不动`() = runTest {
        val repo = repository(backgroundScope)
        repo.setArbitrationEntry(METRIC, SCENARIO, ArbitrationOverrideEntry(granularity = "ONE_MINUTE"))
        repo.setArbitrationEntry(METRIC, OTHER_SCENARIO, ArbitrationOverrideEntry(granularity = "ONE_MINUTE"))
        repo.setArbitrationEntry(OTHER_METRIC, SCENARIO, ArbitrationOverrideEntry(granularity = "ONE_MINUTE"))

        repo.resetArbitrationEntry(METRIC, SCENARIO)

        val arbitration = repo.settings.first().arbitration
        assertNull(arbitration.entryOf(METRIC, SCENARIO))
        // ⚠ 同一指标的另一套场景**不动**
        assertEquals("ONE_MINUTE", arbitration.entryOf(METRIC, OTHER_SCENARIO)?.granularity)
        // ⚠ 同一场景的其它指标**不动**
        assertEquals("ONE_MINUTE", arbitration.entryOf(OTHER_METRIC, SCENARIO)?.granularity)
    }

    @Test
    fun `全部恢复缺省`() = runTest {
        val repo = repository(backgroundScope)
        repo.setArbitrationEntry(METRIC, SCENARIO, ArbitrationOverrideEntry(granularity = "ONE_MINUTE"))
        repo.setArbitrationEntry(OTHER_METRIC, OTHER_SCENARIO, ArbitrationOverrideEntry(strategy = "FALLBACK"))

        repo.resetArbitrationSettings()

        assertTrue(repo.settings.first().arbitration.isDefault)
    }

    @Test
    fun `写入时字段为 null 表示沿用缺省 会把那个键删掉`() = runTest {
        val repo = repository(backgroundScope)
        repo.setArbitrationEntry(METRIC, SCENARIO, ArbitrationOverrideEntry(granularity = "ONE_MINUTE", strategy =
            "FALLBACK"))

        // ⚠ 整项替换 ⇒ strategy 为 null ⇒ 那个键被删掉 ⇒ 沿用缺省
        repo.setArbitrationEntry(METRIC, SCENARIO, ArbitrationOverrideEntry(granularity = "THIRTY_MINUTES"))

        val entry = repo.settings.first().arbitration.entryOf(METRIC, SCENARIO)
        assertEquals("THIRTY_MINUTES", entry?.granularity)
        assertNull(entry?.strategy)
    }

    @Test
    fun `认不出来的键与值不崩`() = runTest {
        val repo = repository(backgroundScope)

        // ⚠ 非法档位原样存原样读（**翻译成枚举是映射层的活** ⇒ 这层不猜）
        repo.setArbitrationEntry(METRIC, SCENARIO, ArbitrationOverrideEntry(granularity = "FIVE_MINUTES"))

        val entry = repo.settings.first().arbitration.entryOf(METRIC, SCENARIO)
        assertEquals("FIVE_MINUTES", entry?.granularity)
    }

    @Test
    fun `键名口径 从右往左解`() {
        val key = ArbitrationSettingsKeys.key("HEART_RATE", "SPORT", ArbitrationSettingsKeys.FIELD_GRANULARITY)
        assertEquals("arbitration_heart_rate_sport_granularity", key)

        val parsed = ArbitrationSettingsKeys.parse(key)
        assertEquals("HEART_RATE", parsed?.metricKey)
        assertEquals("SPORT", parsed?.scenarioKey)
        assertEquals(ArbitrationSettingsKeys.FIELD_GRANULARITY, parsed?.field)

        // ⚠ 不是仲裁键 / 字段不认识 ⇒ null（忽略，不崩）
        assertNull(ArbitrationSettingsKeys.parse("app_language"))
        assertNull(ArbitrationSettingsKeys.parse("arbitration_heart_rate_sport_unknown"))
        assertNull(ArbitrationSettingsKeys.parse("arbitration_heart_rate"))
        assertFalse(ArbitrationSettingsKeys.parse("arbitration_heart_rate_sport_granularity") == null)
    }

    @Test
    fun `并发逐字段更新不会互相覆盖`() = runTest {
        val repo = repository(backgroundScope)
        coroutineScope {
            launch {
                repo.updateArbitrationEntry(METRIC, SCENARIO) { it.copy(strategy = "FALLBACK") }
            }
            launch {
                repo.updateArbitrationEntry(METRIC, SCENARIO) { it.copy(granularity = "THIRTY_MINUTES") }
            }
        }

        val entry = repo.settings.first().arbitration.entryOf(METRIC, SCENARIO)
        assertEquals("FALLBACK", entry?.strategy)
        assertEquals("THIRTY_MINUTES", entry?.granularity)
    }

    // ------------------------------------------------------------------ 辅助

    /** 造一个真实的 preferences DataStore（临时文件）⇒ 仓储。 */
    private fun repository(scope: CoroutineScope): DataStoreSettingsRepository {
        val file = File.createTempFile("gohiking-settings", ".preferences_pb")
        file.delete()
        val store: DataStore<Preferences> = PreferenceDataStoreFactory.create(
            scope = scope,
        ) { file }
        return DataStoreSettingsRepository(store)
    }

    private companion object {
        const val METRIC = "HEART_RATE"
        const val OTHER_METRIC = "STEPS"
        const val SCENARIO = "SPORT"
        const val OTHER_SCENARIO = "AMBIENT"
    }
}
