package com.gohiking.core.data.arbitration

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.gohiking.core.datastore.ArbitrationOverrideEntry
import com.gohiking.core.datastore.ArbitrationSettings
import com.gohiking.core.datastore.DataStoreSettingsRepository
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.arbitration.ArbitrationOverride
import com.gohiking.core.wearable.arbitration.ArbitrationStrategy
import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.Granularity
import com.gohiking.core.wearable.arbitration.GranularityScenario
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.arbitration.SourcePreference
import com.gohiking.core.wearable.arbitration.defaultGranularityOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **仲裁设置的桥接层**（PRD `F-WEAR-39` / `F-WEAR-41` / `F-WEAR-43`；DEV §9.3 **D-115** ⑧）。
 *
 * 覆盖：持久化 ⇄ 类型化覆盖的映射、**非法值落回缺省（不崩）**、两套场景互不影响、恢复缺省。
 *
 * ⚠ 用**真实的** preferences DataStore ⇒ 验的是真的「写进去 → 读出来 → 生效」。
 */
class ArbitrationSettingsMapperTest {

    // ------------------------------------------------------------------ 映射

    @Test
    fun `持久化覆盖解析成类型化覆盖`() {
        val settings = ArbitrationSettings(
            overrides = mapOf(
                "HEART_RATE" to mapOf(
                    "SPORT" to ArbitrationOverrideEntry(
                        strategy = "MEDIAN_FUSE",
                        sourcePreference = "PHONE_FIRST",
                        priority = listOf("WEARABLE|huawei-watch|dev-1|heart-rate"),
                        switchDebounceMs = 5_000L,
                        minHoldMs = 30_000L,
                        freezeOnFirstValid = true,
                        fusionAllowed = false,
                        granularity = "ONE_MINUTE",
                    ),
                ),
            ),
        )

        val overrides = settings.toOverrides()

        assertEquals(1, overrides.size)
        val override = overrides.single()
        assertEquals(MetricClass.HEART_RATE, override.metric)
        assertEquals(GranularityScenario.SPORT, override.scenario)
        assertEquals(ArbitrationStrategy.MEDIAN_FUSE, override.strategy)
        assertEquals(SourcePreference.PHONE_FIRST, override.sourcePreference)
        assertEquals(
            listOf(DataSourceId(SourceKind.WEARABLE, "huawei-watch", "dev-1", "heart-rate")),
            override.priority,
        )
        assertEquals(5_000L, override.switchDebounceMs)
        assertEquals(30_000L, override.minHoldMs)
        assertEquals(true, override.freezeOnFirstValid)
        assertEquals(false, override.fusionAllowed)
        assertEquals(Granularity.ONE_MINUTE, override.granularity)
    }

    @Test
    fun `非法颗粒度落回缺省不崩`() {
        val settings = ArbitrationSettings(
            overrides = mapOf(
                "HEART_RATE" to mapOf(
                    "AMBIENT" to ArbitrationOverrideEntry(granularity = "FIVE_MINUTES"),
                ),
            ),
        )

        val overrides = settings.toOverrides()

        // ⚠ 认不出来 ⇒ null ⇒ 解析时落回缺省（**不崩**）
        assertNull(overrides.single().granularity)
    }

    @Test
    fun `非法策略与偏好落回缺省不崩`() {
        val settings = ArbitrationSettings(
            overrides = mapOf(
                "HEART_RATE" to mapOf(
                    "SPORT" to ArbitrationOverrideEntry(strategy = "MAGIC", sourcePreference = "MAGIC"),
                ),
            ),
        )

        val override = settings.toOverrides().single()

        assertNull(override.strategy)
        assertNull(override.sourcePreference)
    }

    @Test
    fun `认不出来的指标与场景被忽略`() {
        val settings = ArbitrationSettings(
            overrides = mapOf(
                "NOT_A_METRIC" to mapOf("SPORT" to ArbitrationOverrideEntry(granularity = "ONE_MINUTE")),
                "HEART_RATE" to mapOf("NOT_A_SCENARIO" to ArbitrationOverrideEntry(granularity = "ONE_MINUTE")),
            ),
        )

        assertTrue(settings.toOverrides().isEmpty())
    }

    @Test
    fun `类型化覆盖能写回持久化形态`() {
        val source = DataSourceId(SourceKind.PHONE_SENSOR, "phone", null, "barometer")
        val entry = ArbitrationOverride(
            metric = MetricClass.PRESSURE,
            scenario = GranularityScenario.AMBIENT,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.PHONE_FIRST,
            priority = listOf(source),
            switchDebounceMs = 30_000L,
            minHoldMs = 120_000L,
            freezeOnFirstValid = false,
            fusionAllowed = true,
            granularity = Granularity.THIRTY_MINUTES,
        ).toEntry()

        assertEquals("FALLBACK", entry.strategy)
        assertEquals("PHONE_FIRST", entry.sourcePreference)
        assertEquals(listOf(source.wire), entry.priority)
        assertEquals(30_000L, entry.switchDebounceMs)
        assertEquals(120_000L, entry.minHoldMs)
        assertEquals(false, entry.freezeOnFirstValid)
        assertEquals(true, entry.fusionAllowed)
        assertEquals("THIRTY_MINUTES", entry.granularity)
    }

    // ------------------------------------------- 三种融合策略的字符串存取往返

    @Test
    fun `三种融合策略的字符串存取往返`() {
        // ⚠ 持久化层只存**原始串**（枚举名）⇒ 新策略必须能**存取往返**
        //   （认不出来 ⇒ 落回缺省 ⇒ 用户选了却没生效 = 界面在骗人）。
        listOf(
            ArbitrationStrategy.MEDIAN_FUSE,
            ArbitrationStrategy.MAX_FUSE,
            ArbitrationStrategy.MIN_FUSE,
        ).forEach { strategy ->
            val entry = ArbitrationOverride(
                metric = MetricClass.STEPS,
                scenario = GranularityScenario.AMBIENT,
                strategy = strategy,
                sourcePreference = SourcePreference.WEARABLE_FIRST,
                priority = emptyList(),
                switchDebounceMs = 60_000L,
                minHoldMs = 60_000L,
                freezeOnFirstValid = false,
                fusionAllowed = true,
                granularity = Granularity.ONE_MINUTE,
            ).toEntry()

            // 写出去 = 枚举名
            assertEquals(strategy.name, entry.strategy)

            // 读回来 = 同一个策略
            val settings = ArbitrationSettings(
                overrides = mapOf(
                    "STEPS" to mapOf("AMBIENT" to entry),
                ),
            )
            val parsed = settings.toOverrides().single()
            assertEquals(strategy, parsed.strategy)
            assertEquals(true, parsed.fusionAllowed)
            assertEquals(Granularity.ONE_MINUTE, parsed.granularity)
        }
    }

    @Test
    fun `持久化里的新策略原始串能被认出来`() {
        listOf("MAX_FUSE", "MIN_FUSE", "MEDIAN_FUSE").forEach { raw ->
            val settings = ArbitrationSettings(
                overrides = mapOf(
                    "STEPS" to mapOf("AMBIENT" to ArbitrationOverrideEntry(strategy = raw)),
                ),
            )
            assertEquals(raw, settings.toOverrides().single().strategy?.name)
        }
    }

    // ------------------------------------------------------------------ 端到端

    @Test
    fun `写覆盖后生效 两套场景互不影响 恢复缺省回到缺省`() = runTest {
        val repo = repository(backgroundScope)

        // ⚠ 改「运动套」的心率颗粒度
        repo.setArbitrationGranularity(
            MetricClass.HEART_RATE,
            GranularityScenario.SPORT,
            Granularity.THIRTY_MINUTES,
        )

        val sport = repo.arbitrationConfig(GranularityScenario.SPORT).first()
        val ambient = repo.arbitrationConfig(GranularityScenario.AMBIENT).first()

        assertEquals(Granularity.THIRTY_MINUTES, sport.granularityOf(MetricClass.HEART_RATE))
        assertTrue(sport.isOverridden(MetricClass.HEART_RATE))
        // ⚠ **日常套不受影响**（两套场景互不影响）
        assertEquals(Granularity.THIRTY_MINUTES, ambient.granularityOf(MetricClass.HEART_RATE))
        assertEquals(
            MetricClass.HEART_RATE.defaultGranularityOf(GranularityScenario.AMBIENT),
            ambient.granularityOf(MetricClass.HEART_RATE),
        )
        assertTrue(!ambient.isOverridden(MetricClass.HEART_RATE))

        // ⚠ 恢复缺省 ⇒ 回到缺省表
        repo.resetArbitrationOverride(MetricClass.HEART_RATE, GranularityScenario.SPORT)

        val restored = repo.arbitrationConfig(GranularityScenario.SPORT).first()
        assertEquals(
            MetricClass.HEART_RATE.defaultGranularityOf(GranularityScenario.SPORT),
            restored.granularityOf(MetricClass.HEART_RATE),
        )
        assertTrue(restored.overriddenMetrics.isEmpty())
    }

    @Test
    fun `设备属性族写不进去`() = runTest {
        val repo = repository(backgroundScope)

        repo.setArbitrationGranularity(
            MetricClass.BATTERY,
            GranularityScenario.AMBIENT,
            Granularity.THIRTY_MINUTES,
        )

        val ambient = repo.arbitrationConfig(GranularityScenario.AMBIENT).first()
        // ⚠ 不可编辑 ⇒ 写不进去 ⇒ 仍是缺省
        assertEquals(Granularity.ONE_MINUTE, ambient.granularityOf(MetricClass.BATTERY))
        assertTrue(!ambient.isOverridden(MetricClass.BATTERY))
    }

    // ------------------------------------------------------------------ 辅助

    /** 造一个真实的 preferences DataStore（临时文件）⇒ 仓储。 */
    private fun repository(scope: CoroutineScope): SettingsRepository {
        val file = File.createTempFile("gohiking-settings", ".preferences_pb")
        file.delete()
        val store: DataStore<Preferences> = PreferenceDataStoreFactory.create(
            scope = scope,
        ) { file }
        return DataStoreSettingsRepository(store)
    }
}
