package com.gohiking.core.wearable.driver

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [FakeHealthDriver] / [FakeHealthSession]（DEV D-29：假实现放 main 源集，供下游模块单测引用）。
 *
 * 覆盖的核心断言：**假驱动能编排「发现失败原因」「开测量」「关闭会话」三类场景** ——
 * 下一批（core:data / feature 层）要用它做健康数据接线的单测。
 */
class FakeHealthDriverTest {

    @Test
    fun `discover 返回编排好的设备`() = runTest {
        val driver = FakeHealthDriver(devices = listOf(FakeHealthDevices.device(DeviceConnectionState.IDLE)))

        val result = driver.discover()

        assertEquals(1, result.devices.size)
    }

    @Test
    fun `discover 返回编排好的失败原因`() = runTest {
        val driver = FakeHealthDriver(discoveryFailure = DeviceReason.ADAPTER_OFF)

        val result = driver.discover()

        assertEquals(DeviceReason.ADAPTER_OFF, result.failure)
    }

    @Test
    fun `connect 记录被连接的设备`() = runTest {
        val device = FakeHealthDevices.device(DeviceConnectionState.CONNECTING)
        val driver = FakeHealthDriver(devices = listOf(device))

        driver.connect(device)

        assertEquals(1, driver.connectedDevices.size)
    }

    @Test
    fun `startMeasurement 记录开启的能力`() = runTest {
        val session = FakeHealthSession(device = FakeHealthDriver.DEFAULT_DEVICE)

        session.startMeasurement(HealthCapability.HEART_RATE)

        assertEquals(listOf(HealthCapability.HEART_RATE), session.startedMeasurements)
    }

    @Test
    fun `startMeasurement 对设备不支持的能力返回 false`() = runTest {
        val device = FakeHealthDevices.device(
            connection = DeviceConnectionState.READY,
            capabilities = setOf(HealthCapability.HEART_RATE),
        )
        val session = FakeHealthSession(device = device)

        val started = session.startMeasurement(HealthCapability.SPO2)

        assertFalse(started)
    }

    @Test
    fun `close 把会话标记为已关闭`() = runTest {
        val session = FakeHealthSession(device = FakeHealthDriver.DEFAULT_DEVICE)

        session.close()

        assertTrue(session.closed)
    }

    @Test
    fun `假样本流按间隔吐出样本`() = runTest {
        val flow = FakeHealthSamples.stream(
            capability = HealthCapability.HEART_RATE,
            values = listOf(70.0, null, 72.0),
            startReceivedAtMs = 1_000L,
        )

        val samples = flow.toList()

        assertEquals(3, samples.size)
    }

    @Test
    fun `假样本流里 null 表示设备没上报`() = runTest {
        val flow = FakeHealthSamples.stream(
            capability = HealthCapability.HEART_RATE,
            values = listOf(70.0, null),
            startReceivedAtMs = 1_000L,
        )

        val second = flow.drop(1).first()

        assertNull(second.value)
    }
}
