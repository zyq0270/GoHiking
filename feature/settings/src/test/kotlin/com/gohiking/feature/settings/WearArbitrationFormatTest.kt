package com.gohiking.feature.settings

import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.arbitration.ArbitrationRule
import com.gohiking.core.wearable.arbitration.ArbitrationStrategy
import com.gohiking.core.wearable.arbitration.DefaultArbitrationRules
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SampleSource
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「数据仲裁」页的**纯逻辑**单测（PRD `F-WEAR-39` / `F-WEAR-41`）。
 *
 * 钉死三件容易写错的事：
 * 1. **掉线判定的档位表**覆盖了缺省规则表里的全部取值（否则界面会把缺省值显示成「自定义」）；
 * 2. **「当前生效源」**只认真值（未连接 / 无来源 ⇒ 不列，绝不写「未知来源」）；
 * 3. **「点亮屏幕」提示**只在「连上了却一条数据都没有」时出现（不制造噪音）。
 */
class WearArbitrationFormatTest {

    // ---------------------------------------------------------------- 掉线判定档位

    @Test
    fun debounce_presetCoversEveryDefaultValue() {
        // ⚠ 缺省规则表里的每个取值都必须**正好落在某个档位上**
        //   ⇒ 否则界面会把缺省值显示成「自定义」（用户以为自己改过，其实没改）。
        val defaults = DefaultArbitrationRules.rules.values.map { it.switchDebounceMs }.toSet()
        defaults.forEach { ms ->
            assertNotNull(
                "缺省掉线判定 $ms 不在任何档位里",
                WearArbitrationFormat.debouncePresetRes(ms),
            )
        }
    }

    @Test
    fun debounce_presetOptionsContainAllDefaults() {
        val defaults = DefaultArbitrationRules.rules.values.map { it.switchDebounceMs }.toSet()
        assertTrue(
            "档位表没覆盖全部缺省值",
            WearArbitrationFormat.DEBOUNCE_OPTIONS.containsAll(defaults),
        )
    }

    @Test
    fun debounce_customValue_hasNoPreset() {
        // ⚠ 不在档位里的值 ⇒ **不硬凑**成最接近的档位（那是在替用户撒谎）。
        assertNull(WearArbitrationFormat.debouncePresetRes(45_000L))
        assertEquals(45, WearArbitrationFormat.debounceCustomSeconds(45_000L))
    }

    @Test
    fun debounce_neverExpires_hasNoSeconds() {
        assertNotNull(WearArbitrationFormat.debouncePresetRes(ArbitrationRule.NEVER_EXPIRES_MS))
        assertNull(WearArbitrationFormat.debounceCustomSeconds(ArbitrationRule.NEVER_EXPIRES_MS))
        assertNull(WearArbitrationFormat.debounceCustomSeconds(0L))
        assertNull(WearArbitrationFormat.debounceCustomSeconds(-1L))
    }

    // ---------------------------------------------------------------- 策略文案

    @Test
    fun strategy_eachStrategyHasItsOwnLabel() {
        // ⚠ 下拉里每个策略都要有**自己的**标签（重名 ⇒ 用户分不清选了哪个）
        val labels = ArbitrationStrategy.entries.map { WearArbitrationFormat.strategyLabelRes(it) }
        assertEquals("策略个数", ArbitrationStrategy.entries.size, labels.size)
        assertEquals("标签不能重名", labels.size, labels.toSet().size)
        labels.forEach { res ->
            assertTrue("标签资源 id 不能是 0", res != 0)
        }
    }

    @Test
    fun strategy_fusionStrategiesHaveTheirOwnLabels() {
        assertEquals(
            CoreR.string.wear_arb_strategy_median_fuse,
            WearArbitrationFormat.strategyLabelRes(ArbitrationStrategy.MEDIAN_FUSE),
        )
        assertEquals(
            CoreR.string.wear_arb_strategy_max_fuse,
            WearArbitrationFormat.strategyLabelRes(ArbitrationStrategy.MAX_FUSE),
        )
        assertEquals(
            CoreR.string.wear_arb_strategy_min_fuse,
            WearArbitrationFormat.strategyLabelRes(ArbitrationStrategy.MIN_FUSE),
        )
    }

    @Test
    fun strategy_sleepRow_neverShowsExclusiveLabel() {
        // ⚠ 睡眠**不进数值仲裁**（所有者裁定 2026-11-20）⇒ 走区间仲裁（mergeSleepNights）
        //   ⇒ 睡眠那一行的策略字段是**历史占位**（没人读）。
        //   ⚠ **为什么不能显示「只用第一个来源」**：EXCLUSIVE 语义 = 只认一个源
        //   ⇒ 会把第二个来源的睡眠整段丢掉 ⇒ 那正是睡眠**不能**走数值仲裁的原因
        //   ⇒ ⇒ 显示它会误导用户（听起来像睡眠只取一个源）。
        val sleepStrategy = DefaultArbitrationRules.rules.getValue(MetricClass.SLEEP).strategy
        val label = WearArbitrationFormat.strategyLabelRes(MetricClass.SLEEP, sleepStrategy)
        assertNotEquals(
            "睡眠行不能显示「只用第一个来源」",
            CoreR.string.wear_arb_strategy_exclusive,
            label,
        )
        assertEquals(
            "睡眠行必须显示专属文案",
            CoreR.string.wear_arb_strategy_sleep_fixed,
            label,
        )
    }

    @Test
    fun strategy_nonSleepMetrics_keepExclusiveLabel() {
        // ⚠ 别的数据类（心率 / 血氧 / 步数 …）的 EXCLUSIVE 文案**一个字都不许变**
        //   ⇒ 睡眠的特例**不许外溢**到其它行。
        MetricClass.entries.filter { it != MetricClass.SLEEP }.forEach { metric ->
            assertEquals(
                "指标 $metric 的 EXCLUSIVE 文案被改动了",
                CoreR.string.wear_arb_strategy_exclusive,
                WearArbitrationFormat.strategyLabelRes(metric, ArbitrationStrategy.EXCLUSIVE),
            )
        }
    }

    @Test
    fun strategy_fusionStrategiesHaveTheirOwnNote() {
        // ⚠ 三种融合策略都要**说清楚怎么合并**（尤其「取最大」是为「某个源不报数」准备的）
        assertEquals(
            CoreR.string.wear_arb_strategy_median_note,
            WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MEDIAN_FUSE),
        )
        assertEquals(
            CoreR.string.wear_arb_strategy_max_note,
            WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MAX_FUSE),
        )
        assertEquals(
            CoreR.string.wear_arb_strategy_min_note,
            WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MIN_FUSE),
        )
        assertEquals(
            "三种说明文案不能重名",
            3,
            listOf(
                WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MEDIAN_FUSE),
                WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MAX_FUSE),
                WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MIN_FUSE),
            ).toSet().size,
        )
    }

    @Test
    fun strategy_nonFusionStrategiesHaveNoNote() {
        // ⚠ 非融合策略**不显示**说明行（显示一句空解释比不显示更糟）
        assertNull(WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.FALLBACK))
        assertNull(WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.EXCLUSIVE))
        assertNull(WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.PER_DEVICE))
    }

    // ---------------------------------------------------------------- 睡眠行文案（取值 + 说明）

    @Test
    fun sleepValueLabel_zhFitsNarrowValueColumn() {
        // ⚠ 取值行的右列只有约 **50% 宽** + `maxLines = 1` + `TextOverflow.Ellipsis`
        //   ⇒ 中文取值超长**会被截断**（「睡眠按时间段合并多来…」）⇒ ⇒ **≤ 12 字**（钉死）。
        val zh = zhString("wear_arb_strategy_sleep_fixed")
        assertTrue(
            "睡眠行取值中文超长（窄屏会被截断）：「$zh」（${zh.length} 字）",
            WearArbitrationFormat.sleepValueFits(zh),
        )
        // ⚠ 英文同样压短（别再把「not set here」塞回取值行 ⇒ 留给下方说明行）
        val en = enString("wear_arb_strategy_sleep_fixed")
        assertTrue(
            "睡眠行取值英文超长：「$en」（${en.length} 字符）",
            en.length <= 24,
        )
    }

    @Test
    fun readOnlyNote_sleepRow_hasItsOwnNote() {
        // ⚠ 设备属性族那条说「不合并」⇒ 对睡眠是**错的**（睡眠恰恰按时间段合并多来源）
        //   ⇒ 同屏两句会**自相矛盾** ⇒ 睡眠必须**单独一条**说明。
        assertNotEquals(
            "睡眠行不能复用设备属性族的说明（会与「按时间段合并」打架）",
            CoreR.string.wear_arb_device_property_note,
            WearArbitrationFormat.readOnlyNoteRes(MetricClass.SLEEP),
        )
        assertEquals(
            "睡眠行必须用自己那条说明",
            CoreR.string.wear_arb_sleep_note,
            WearArbitrationFormat.readOnlyNoteRes(MetricClass.SLEEP),
        )
    }

    @Test
    fun readOnlyNote_batteryAndDeviceInfo_keepDevicePropertyNote() {
        // ⚠ 电量 / 设备信息**一个字都不许改**（设备属性族那条对它们是**准确**的）
        listOf(MetricClass.BATTERY, MetricClass.DEVICE_INFO).forEach { metric ->
            assertEquals(
                "指标 $metric 的说明被改动了",
                CoreR.string.wear_arb_device_property_note,
                WearArbitrationFormat.readOnlyNoteRes(metric),
            )
        }
    }

    @Test
    fun sleepValueLineAndNoteLine_doNotContradictEachOther() {
        // ⚠ 同一屏上两句话必须**自洽**
        //   （踩过的坑：取值行说「合并」、下方说明说「不合并」⇒ 用户看到自相矛盾）。
        val value = zhString("wear_arb_strategy_sleep_fixed")
        val note = zhString("wear_arb_sleep_note")
        assertTrue("睡眠取值应说明「按时间段合并」：$value", value.contains("按时间段合并"))
        assertTrue("睡眠说明应说明「按时间段合并」：$note", note.contains("按时间段合并"))
        assertFalse("睡眠说明不得说「不合并」（与取值行打架）：$note", note.contains("不合并"))
        assertTrue(
            "睡眠说明应说清「改不了」：$note",
            note.contains("改不了") || note.contains("不能改"),
        )
    }

    @Test
    fun devicePropertyNote_stillSaysNeverMerged() {
        // ⚠ 电量 / 设备信息那条**一个字都不许改**（对它们是准确的）
        val note = zhString("wear_arb_device_property_note")
        assertTrue("设备属性族说明必须仍说「不合并」：$note", note.contains("不合并"))
        assertTrue("设备属性族说明必须仍说「不能改」：$note", note.contains("不能改"))
    }

    /**
     * 读 `core/resources` 的中文文案。
     *
     * ⚠ 本模块**没有 Robolectric**（拿不到 `Context`）⇒ 只能直接读源文件。
     */
    private fun zhString(key: String): String = stringValue("values-zh-rCN", key)

    /** 读 `core/resources` 的英文文案（默认 `values`）。 */
    private fun enString(key: String): String = stringValue("values", key)

    private fun stringValue(resDir: String, key: String): String {
        val text = stringsFile(resDir).readText()
        val regex = Regex("""<string\s+name="$key"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val match = regex.find(text) ?: throw AssertionError("strings.xml（$resDir）里没有键 $key")
        return match.groupValues[1].trim()
    }

    /** 从工作目录**向上**找仓库根 ⇒ 不管 IDE / 命令行从哪儿跑都能找到源文件。 */
    private fun stringsFile(resDir: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "core/resources/src/main/res/$resDir/strings.xml")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError(
            "找不到 core/resources/src/main/res/$resDir/strings.xml" +
                "（工作目录 ${System.getProperty("user.dir")}）",
        )
    }

    // ---------------------------------------------------------------- 当前生效源

    private fun sample(
        capability: HealthCapability,
        sourceId: String,
        sourceName: String? = null,
        receivedAtMs: Long = 0L,
    ) = HealthSample(
        capability = capability,
        value = 1.0,
        measuredAtMs = receivedAtMs,
        receivedAtMs = receivedAtMs,
        origin = SampleOrigin.DEVICE_STREAM,
        sourceId = sourceId,
        sourceName = sourceName,
    )

    @Test
    fun sources_notReady_isEmpty() {
        // ⚠ 未连接 / 断链时设备侧的值都不可信 ⇒ 来源同样不可信 ⇒ 一起清空。
        val sources = collectCurrentSources(
            state = DeviceConnectionState.IDLE,
            snapshot = HealthSnapshot(heartRateBpm = 72.0),
            history = mapOf(
                HealthCapability.HEART_RATE to listOf(sample(HealthCapability.HEART_RATE, "WEARABLE|v|w1|heart-rate")),
            ),
        )
        assertTrue(sources.isEmpty())
    }

    @Test
    fun sources_snapshotProvidesHeartRateSpo2Battery() {
        val sources = collectCurrentSources(
            state = DeviceConnectionState.READY,
            snapshot = HealthSnapshot(
                heartRateBpm = 72.0,
                heartRateSource = SampleSource("WEARABLE|huawei|w1|heart-rate", "HUAWEI WATCH"),
                spo2Percent = 97.0,
                spo2Source = SampleSource("WEARABLE|huawei|w1|spo2", "HUAWEI WATCH"),
                batteryPercent = 80,
                batterySource = SampleSource("WEARABLE|huawei|w1|battery", "HUAWEI WATCH"),
            ),
            history = emptyMap(),
        )
        assertEquals("HUAWEI WATCH", sources[MetricClass.HEART_RATE]?.sourceName)
        assertEquals("HUAWEI WATCH", sources[MetricClass.SPO2]?.sourceName)
        assertEquals("HUAWEI WATCH", sources[MetricClass.BATTERY]?.sourceName)
    }

    /**
     * ⚠⚠ **手机侧派生量也必须有「当前生效源」**（审查修复：**SPC-7-10**；PRD `F-WEAR-39` ⑤）。
     *
     * ⚠ **为什么**：这些项（气压 / 海拔 / 爬升 / 配速 / 速度 / 步数）**在仲裁页是列出来的**
     *   ⇒ ⇒ 用户要能一眼看出「**这个数是谁给的**」
     *   ⇒ ⇒ 此前它们**一律没有来源** ⇒ ⇒ 缺口。
     * ⚠ 来源由**数据层**给（`snapshot.phoneSources`，⚠ 按本机硬件 / 链路确实存在 ⇒ **不编**）。
     */
    @Test
    fun sources_phoneSideDerivedMetricsHaveTheirSource() {
        val sources = collectCurrentSources(
            state = DeviceConnectionState.READY,
            snapshot = HealthSnapshot(
                phoneSources = mapOf(
                    MetricClass.PRESSURE to SampleSource("PHONE_SENSOR|phone||barometer", null),
                    MetricClass.ALTITUDE to SampleSource("PHONE_SENSOR|phone||gps", null),
                    MetricClass.PACE to SampleSource("PHONE_SENSOR|phone||gps", null),
                ),
            ),
            history = emptyMap(),
        )
        assertEquals(
            "PHONE_SENSOR|phone||barometer",
            sources[MetricClass.PRESSURE]?.sourceId,
        )
        assertEquals("PHONE_SENSOR|phone||gps", sources[MetricClass.ALTITUDE]?.sourceId)
        assertEquals("PHONE_SENSOR|phone||gps", sources[MetricClass.PACE]?.sourceId)
    }

    @Test
    fun sources_historyUsesLatestSample() {
        val sources = collectCurrentSources(
            state = DeviceConnectionState.READY,
            snapshot = HealthSnapshot(),
            history = mapOf(
                HealthCapability.STEPS to listOf(
                    sample(HealthCapability.STEPS, "WEARABLE|v|w1|steps", "旧设备", receivedAtMs = 100L),
                    sample(HealthCapability.STEPS, "WEARABLE|v|w2|steps", "新设备", receivedAtMs = 200L),
                ),
            ),
        )
        assertEquals("新设备", sources[MetricClass.STEPS]?.sourceName)
    }

    @Test
    fun sources_unknownSourceId_isNotListed() {
        // ⚠ 没有来源的样本 ⇒ **不列**（绝不写「未知来源」这种断言）。
        val sources = collectCurrentSources(
            state = DeviceConnectionState.READY,
            snapshot = HealthSnapshot(),
            history = mapOf(
                HealthCapability.STEPS to listOf(sample(HealthCapability.STEPS, UNKNOWN_SOURCE_ID)),
            ),
        )
        assertTrue(sources.isEmpty())
    }

    @Test
    fun sources_snapshotWinsOverHistory() {
        // ⚠ 快照才是「此刻生效的那个源」⇒ 覆盖样本流里的旧来源。
        val sources = collectCurrentSources(
            state = DeviceConnectionState.READY,
            snapshot = HealthSnapshot(
                heartRateBpm = 72.0,
                heartRateSource = SampleSource("WEARABLE|v|w2|heart-rate", "新设备"),
            ),
            history = mapOf(
                HealthCapability.HEART_RATE to listOf(
                    sample(HealthCapability.HEART_RATE, "WEARABLE|v|w1|heart-rate", "旧设备", receivedAtMs = 100L),
                ),
            ),
        )
        assertEquals("新设备", sources[MetricClass.HEART_RATE]?.sourceName)
    }

    // ---------------------------------------------------------------- 点亮屏幕提示

    private fun connection(state: DeviceConnectionState) = HealthConnection(state = state)

    @Test
    fun wakeUp_connectedButNoData_showsHint() {
        assertTrue(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.READY),
                snapshot = HealthSnapshot(),
                history = emptyMap(),
                capabilities = listOf(HealthCapability.HEART_RATE),
                claimed = emptySet(),
            ),
        )
    }

    @Test
    fun wakeUp_hasData_doesNotShowHint() {
        assertFalse(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.READY),
                snapshot = HealthSnapshot(heartRateBpm = 72.0),
                history = emptyMap(),
                capabilities = listOf(HealthCapability.HEART_RATE),
                claimed = emptySet(),
            ),
        )
    }

    @Test
    fun wakeUp_hasSample_doesNotShowHint() {
        assertFalse(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.READY),
                snapshot = HealthSnapshot(),
                history = mapOf(
                    HealthCapability.STEPS to listOf(sample(HealthCapability.STEPS, "WEARABLE|v|w1|steps")),
                ),
                capabilities = listOf(HealthCapability.STEPS),
                claimed = emptySet(),
            ),
        )
    }

    @Test
    fun wakeUp_notConnected_doesNotShowHint() {
        assertFalse(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.IDLE),
                snapshot = HealthSnapshot(),
                history = emptyMap(),
                capabilities = listOf(HealthCapability.HEART_RATE),
                claimed = emptySet(),
            ),
        )
    }

    @Test
    fun wakeUp_noSupportedMetric_doesNotShowHint() {
        // ⚠ 这台设备一项指标都不支持 ⇒ 「可用指标」那块已经说清楚了 ⇒ 不要再提示点亮屏幕。
        assertFalse(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.READY),
                snapshot = HealthSnapshot(),
                history = emptyMap(),
                capabilities = emptyList(),
                claimed = emptySet(),
            ),
        )
    }

    @Test
    fun wakeUp_claimedOnly_stillShowsHint() {
        // ⚠ **表息屏** ⇒ 业务命令一条都不回包 ⇒ 「已验证的」必然是空的
        //   ⇒ 只靠「设备声称支持的」（官方位图 / 厂商档案）也要把提示顶出来。
        assertTrue(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.READY),
                snapshot = HealthSnapshot(),
                history = emptyMap(),
                capabilities = emptyList(),
                claimed = setOf(HealthCapability.HEART_RATE),
            ),
        )
    }
}
