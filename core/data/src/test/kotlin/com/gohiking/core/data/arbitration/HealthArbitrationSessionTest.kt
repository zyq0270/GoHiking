package com.gohiking.core.data.arbitration

import com.gohiking.core.wearable.arbitration.DataSourceRef
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceCandidate
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.arbitration.dataSourceRefOf
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **仲裁接线**（编排层）的单测（PRD `F-WEAR-22` / §6.11.3）。
 *
 * 覆盖：选源（设备优先 / 手机优先）、只用手机源、无候选不产出样本、
 * 可累加量冻结、来源 wire 串、未知能力不参与仲裁。
 *
 * 纯逻辑（零 Android 依赖）⇒ 可 JVM 单测。
 */
class HealthArbitrationSessionTest {

    /** 固定基准时刻（纯逻辑可复现；不依赖当前时间）。 */
    private val t0 = 1_758_240_723_000L

    private fun phone(channel: String, name: String = "本机气压计") = DataSourceRef(
        kind = SourceKind.PHONE_SENSOR,
        vendorId = "phone",
        deviceId = null,
        deviceName = null,
        channel = channel,
        displayName = name,
    )

    private fun wearable(channel: String, name: String = "HUAWEI WATCH GT 3 Pro") = DataSourceRef(
        kind = SourceKind.WEARABLE,
        vendorId = "huawei-watch",
        deviceId = "watch-1",
        deviceName = name,
        channel = channel,
        displayName = name,
    )

    private val phoneSteps = phone("step-counter", "本机计步器")
    private val deviceSteps = wearable("steps")
    private val phoneBarometer = phone("barometer")
    private val deviceBarometer = wearable("pressure")
    private val phoneGps = phone("gps", "本机 GPS")
    private val deviceHeartRate = wearable("heart-rate")

    // ————————————————————————————— 选源 —————————————————————————————

    @Test
    fun `步数两个候选时设备优先`() {
        val session = HealthArbitrationSession()
        // 设备先报（编排层给设备「先到」的机会，见 STEP_SOURCE_GRACE_MS）
        session.submit(MetricClass.STEPS, SourceCandidate(deviceSteps, 5_000.0, null, t0), t0)
        val outcome = session.submit(
            MetricClass.STEPS,
            SourceCandidate(phoneSteps, 120.0, null, t0 + 1_000),
            t0 + 1_000,
        )
        val value = outcome.values.single()
        assertEquals(5_000.0, requireNotNull(value.value), 1e-9)
        assertEquals(deviceSteps.id, requireNotNull(value.source).id)
    }

    @Test
    fun `心率两个候选时设备优先`() {
        val session = HealthArbitrationSession()
        // 手机心率（实际不存在的心率带链）先到 ⇒ 缺省规则 WEARABLE_ONLY ⇒ 它压根不参选
        session.submit(
            MetricClass.HEART_RATE,
            SourceCandidate(phone("heart-rate", "本机心率"), 60.0, null, t0),
            t0,
        )
        val outcome = session.submit(
            MetricClass.HEART_RATE,
            SourceCandidate(deviceHeartRate, 72.0, null, t0 + 1_000),
            t0 + 1_000,
        )
        val value = outcome.values.single()
        assertEquals(72.0, requireNotNull(value.value), 1e-9)
        assertEquals(deviceHeartRate.id, requireNotNull(value.source).id)
    }

    @Test
    fun `气压两个候选时手机优先`() {
        val session = HealthArbitrationSession()
        session.submit(MetricClass.PRESSURE, SourceCandidate(deviceBarometer, 1_005.0, null, t0), t0)
        val outcome = session.submit(
            MetricClass.PRESSURE,
            SourceCandidate(phoneBarometer, 1_013.2, null, t0 + 1_000),
            t0 + 1_000,
        )
        val value = outcome.values.single()
        assertEquals(1_013.2, requireNotNull(value.value), 1e-9)
        assertEquals(phoneBarometer.id, requireNotNull(value.source).id)
    }

    @Test
    fun `海拔配速速度都是手机优先`() {
        listOf(
            MetricClass.ALTITUDE to 1_234.5,
            MetricClass.PACE to 720.0,
            MetricClass.SPEED to 2.4,
        ).forEach { (metric, reading) ->
            val session = HealthArbitrationSession()
            session.submit(metric, SourceCandidate(wearable("gps"), 0.0, null, t0), t0)
            val outcome = session.submit(
                metric,
                SourceCandidate(phoneGps, reading, null, t0 + 1_000),
                t0 + 1_000,
            )
            val value = outcome.values.single()
            assertEquals(reading, requireNotNull(value.value), 1e-9)
            assertEquals(phoneGps.id, requireNotNull(value.source).id)
        }
    }

    @Test
    fun `只有手机源时选中手机源`() {
        val session = HealthArbitrationSession()
        val outcome = session.submit(
            MetricClass.PRESSURE,
            SourceCandidate(phoneBarometer, 1_013.2, null, t0),
            t0,
        )
        val value = outcome.values.single()
        assertEquals(1_013.2, requireNotNull(value.value), 1e-9)
        assertEquals(phoneBarometer.id, requireNotNull(value.source).id)
    }

    @Test
    fun `只有设备源时选中设备源`() {
        val session = HealthArbitrationSession()
        val outcome = session.submit(
            MetricClass.HEART_RATE,
            SourceCandidate(deviceHeartRate, 88.0, null, t0),
            t0,
        )
        val value = outcome.values.single()
        assertEquals(88.0, requireNotNull(value.value), 1e-9)
        assertEquals(deviceHeartRate.id, requireNotNull(value.source).id)
    }

    // ————————————————————— 无候选 / 无值：绝不写 0 冒充 —————————————————————

    @Test
    fun `没有候选时不产出样本`() {
        val session = HealthArbitrationSession()
        assertNull(session.activeSource(MetricClass.HEART_RATE))
        assertTrue(session.candidatesOf(MetricClass.HEART_RATE).isEmpty())
    }

    @Test
    fun `候选源没报值时不产出样本而不是零`() {
        val session = HealthArbitrationSession()
        val outcome = session.submit(
            MetricClass.HEART_RATE,
            SourceCandidate(deviceHeartRate, null, null, t0),
            t0,
        )
        val value = outcome.values.single()
        assertNull("没报值 ⇒ 输出空（绝不 0 冒充）", value.value)
        assertTrue("没值 ⇒ 不产出样本", outcome.toHealthSamples().isEmpty())
    }

    @Test
    fun `设备属性不作为样本落库但仍给出值`() {
        val session = HealthArbitrationSession()
        val outcome = session.submit(
            MetricClass.BATTERY,
            SourceCandidate(wearable("battery"), 68.0, null, t0),
            t0,
        )
        assertEquals(68.0, requireNotNull(outcome.values.single().value), 1e-9)
        // 电量是设备状态（F-WEAR-09）⇒ 不进健康样本表
        assertTrue(outcome.toHealthSamples().isEmpty())
    }

    // ————————————————————————— 可累加量冻结 —————————————————————————

    @Test
    fun `可累加量锁定后不换源`() {
        val session = HealthArbitrationSession()
        // 手机先到 ⇒ 锁定手机（记录期不换源：换源会让累计值跳变）
        session.submit(MetricClass.STEPS, SourceCandidate(phoneSteps, 120.0, null, t0), t0)
        val outcome = session.submit(
            MetricClass.STEPS,
            SourceCandidate(deviceSteps, 5_000.0, null, t0 + 1_000),
            t0 + 1_000,
        )
        val value = outcome.values.single()
        assertEquals(phoneSteps.id, requireNotNull(value.source).id)
        assertEquals(120.0, requireNotNull(value.value), 1e-9)
    }

    @Test
    fun `可累加量的原源中途消失仍用原源且不产出样本`() {
        val session = HealthArbitrationSession()
        session.submit(MetricClass.STEPS, SourceCandidate(phoneSteps, 120.0, null, t0), t0)
        // 手机源停报（超过步数的掉线判定 60 s）⇒ 输出空值（**不是 0**），但**不换源**
        val outcome = session.submit(
            MetricClass.STEPS,
            SourceCandidate(deviceSteps, 5_000.0, null, t0 + 90_000),
            t0 + 90_000,
        )
        val value = outcome.values.single()
        assertNull("原源掉线 ⇒ 空值（绝不 0 冒充）", value.value)
        assertEquals("仍然报原源（不偷偷换成别的源）", phoneSteps.id, requireNotNull(value.source).id)
        assertTrue("没有值 ⇒ 不产出样本", outcome.toHealthSamples().isEmpty())
    }

    // ————————————————————————— 来源 wire 串 —————————————————————————

    @Test
    fun `产出的来源是仲裁层的wire串`() {
        val session = HealthArbitrationSession()
        val outcome = session.submit(
            MetricClass.STEPS,
            SourceCandidate(deviceSteps, 42.0, null, t0),
            t0,
        )
        val sample = outcome.toHealthSamples().single()
        assertEquals("WEARABLE|huawei-watch|watch-1|steps", sample.sourceId)
        assertEquals("HUAWEI WATCH GT 3 Pro", sample.sourceName)
    }

    @Test
    fun `手机侧的来源wire串带通道`() {
        val session = HealthArbitrationSession()
        val outcome = session.submit(
            MetricClass.STEPS,
            SourceCandidate(phoneSteps, 42.0, null, t0),
            t0,
        )
        val sample = outcome.toHealthSamples().single()
        assertEquals("PHONE_SENSOR|phone||step-counter", sample.sourceId)
        assertEquals("本机计步器", sample.sourceName)
    }

    // ————————————————————— 设备样本进仲裁 —————————————————————

    @Test
    fun `设备样本经仲裁后来源与样本自带的wire串逐字相同`() {
        val session = HealthArbitrationSession()
        val sample = HealthSample(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = t0,
            receivedAtMs = t0,
            origin = SampleOrigin.DEVICE_STREAM,
            sourceId = "WEARABLE|jring|ring-1|heart-rate",
            sourceName = "指环 3 Pro",
        )
        val source = dataSourceRefOf(sample.sourceId, sample.sourceName)
        assertNotNull(source)
        val outcome = session.submitDeviceSample(sample, requireNotNull(source), t0)
        assertNotNull(outcome)
        val out = requireNotNull(outcome).toHealthSamples().single()
        assertEquals(sample.sourceId, out.sourceId)
        assertEquals("指环 3 Pro", out.sourceName)
        assertEquals(72.0, out.value, 1e-9)
    }

    @Test
    fun `设备样本没值时不产出样本`() {
        val session = HealthArbitrationSession()
        val sample = HealthSample(
            capability = HealthCapability.HEART_RATE,
            value = null,
            measuredAtMs = t0,
            receivedAtMs = t0,
            origin = SampleOrigin.DEVICE_STREAM,
            sourceId = "WEARABLE|jring|ring-1|heart-rate",
            sourceName = "指环 3 Pro",
        )
        val outcome = session.submitDeviceSample(sample, dataSourceRefOf(sample.sourceId, sample.sourceName), t0)
        assertNotNull(outcome)
        assertNull(requireNotNull(outcome).values.single().value)
        assertTrue(outcome.toHealthSamples().isEmpty())
    }

    @Test
    fun `未知能力不参与仲裁`() {
        val session = HealthArbitrationSession()
        val sample = HealthSample(
            capability = HealthCapability.UNKNOWN,
            value = 1.0,
            measuredAtMs = t0,
            receivedAtMs = t0,
            origin = SampleOrigin.DEVICE_SNAPSHOT,
        )
        assertNull(session.submitDeviceSample(sample, deviceHeartRate, t0))
    }

    @Test
    fun `没有来源的设备样本不参与仲裁`() {
        val session = HealthArbitrationSession()
        val sample = HealthSample(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = t0,
            receivedAtMs = t0,
            origin = SampleOrigin.DEVICE_STREAM,
        )
        assertNull(session.submitDeviceSample(sample, null, t0))
    }

    @Test
    fun `重置后状态清空`() {
        val session = HealthArbitrationSession()
        session.submit(MetricClass.STEPS, SourceCandidate(deviceSteps, 42.0, null, t0), t0)
        assertNotNull(session.activeSource(MetricClass.STEPS))
        session.reset()
        assertNull(session.activeSource(MetricClass.STEPS))
        assertTrue(session.candidatesOf(MetricClass.STEPS).isEmpty())
    }
}
