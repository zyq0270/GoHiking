package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.BondedDeviceKind
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceIdentity
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.DeviceConnectionException
import com.gohiking.core.wearable.driver.DeviceTransport
import com.gohiking.core.wearable.driver.bt.BondedDeviceMeta
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * [HuaweiHealthDriver] —— **原因映射与资源释放**的契约（**不碰 Android**）。
 *
 * ⚠ 纪律依据：DEV-DESIGN **D-84「协议事实必须用真实帧复核」** 与 D-95 的
 * 「**连不上 ≠ 绑在别的手机上**」。
 */
class HuaweiHealthDriverTest {

    @Test
    fun `RFCOMM 连不上时上报设备没有在工作`() = runTest {
        val subject = driver { address ->
            throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "RFCOMM 连接失败")
        }

        val reason = expectFailure { subject.connect(device(address = "AA:BB:CC:DD:EE:01")) }

        // ⚠ **不是** NOT_BOUND_TO_THIS_PHONE（真机实测「已配对但离线」也走这条路）
        assertEquals(DeviceReason.DEVICE_NOT_POWERED, reason)
    }

    @Test
    fun `握手时设备支持类型不是 HiChain3 则上报不支持`() = runTest {
        val subject = driver { address -> HuaweiFakeChannel(deviceSupportType = 0x02) }

        val reason = expectFailure { subject.connect(device(address = "AA:BB:CC:DD:EE:01")) }

        assertEquals(DeviceReason.UNSUPPORTED, reason)
    }

    @Test
    fun `设备没有地址时上报未配对`() = runTest {
        val subject = driver { address -> HuaweiFakeChannel() }

        val reason = expectFailure { subject.connect(device(address = null)) }

        assertEquals(DeviceReason.NOT_PAIRED, reason)
    }

    @Test
    fun `认领失败时传输层被释放`() = runTest {
        val channel = HuaweiFakeChannel(deviceSupportType = 0x02)
        val subject = driver { address -> channel }

        expectFailure { subject.connect(device(address = "AA:BB:CC:DD:EE:01")) }

        // ⚠ SPI 契约：认领失败前必须释放传输层（否则下一次试别的驱动会连不上）
        assertTrue("认领失败必须关闭通道", channel.closed)
    }

    @Test
    fun `认领成功时返回会话且不释放通道`() = runTest {
        val channel = HuaweiFakeChannel()
        val subject = driver { address -> channel }

        val session = subject.connect(device(address = "AA:BB:CC:DD:EE:01"))

        assertEquals("huawei-watch", session.vendorId)
        assertEquals("huawei-watch", subject.vendorId)
        assertFalse("认领成功时通道不能被关", channel.closed)
    }

    @Test
    fun `驱动走经典蓝牙传输层`() {
        assertEquals(DeviceTransport.RFCOMM, driver { address -> HuaweiFakeChannel() }.transport)
    }

    @Test
    fun `认领提示按名字给出但绝不因为名字缺失就拒绝`() {
        val subject = driver { address -> HuaweiFakeChannel() }

        assertTrue(subject.claimHint(meta(name = "HUAWEI WATCH GT 3 Pro")) > 0)
        assertTrue(subject.claimHint(meta(name = "Mi Band 8")) > 0)
        // ⚠ 只用于排序 ⇒ 名字不匹配时是 0（**没意见**），不是「拒绝」
        assertEquals(0, subject.claimHint(meta(name = "Unknown Device")))
        assertEquals(0, subject.claimHint(meta(name = null)))
    }

    // ------------------------------------------------------------------ 辅助

    private fun driver(open: suspend (String) -> HuaweiChannel) = HuaweiHealthDriver(
        channelFactory = { address -> open(address) },
        localIdentityProvider = {
            HuaweiLocalIdentity(authId = HuaweiFakeChannel.LOCAL_AUTH_ID, deviceName = "测试手机")
        },
    )

    private fun device(address: String?) = HealthDevice(
        deviceId = "huawei-1",
        vendorId = null,
        modelName = "HUAWEI WATCH GT 3 Pro",
        identity = address?.let {
            DeviceIdentity(address = it, serial = null, vendorCode = null, productCode = null)
        },
        firmwareVersion = null,
        capabilities = emptySet(),
        connection = DeviceConnectionState.IDLE,
    )

    private fun meta(name: String?) = BondedDeviceMeta(
        address = "AA:BB:CC:DD:EE:01",
        name = name,
        kind = BondedDeviceKind.DUAL,
    )

    private suspend fun expectFailure(block: suspend () -> Unit): DeviceReason {
        try {
            block()
        } catch (e: DeviceConnectionException) {
            return e.reason
        }
        fail("期望抛出 DeviceConnectionException")
        return DeviceReason.UNKNOWN
    }
}
