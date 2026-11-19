package com.gohiking.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **长期密钥（华为 authCode）的持久化**（PRD F-WEAR-18「设备标识本地留存不外传」）。
 *
 * ## 为什么能在 JVM 上测
 *
 * ⚠ 仓储的**主构造参数是 [DataStore]**（不是 Context）⇒ 单测直接造一个真实的
 *   preferences DataStore（临时文件）⇒ 验的是**真的读写**，不是打桩。
 *
 * ## 覆盖的边界
 *
 * - 写入 → 读回一致；
 * - **换设备 ⇒ 旧密钥清掉**（authCode 只对签发它的那台设备有效）；
 * - **解绑 ⇒ 密钥清掉**（换绑后旧密钥必须不在本机）；
 * - 与登记设备对不上的密钥 ⇒ **不写**。
 */
class WearDeviceAuthCodeTest {

    @Test
    fun `写入的长期密钥能原样读回`() = runTest {
        val repo = repository(backgroundScope)
        repo.setWearDevice(DEVICE_ID, "huawei-watch", "GT 3 Pro", "AA:BB:CC:DD:EE:FF")

        repo.setWearDeviceAuthCode(DEVICE_ID, AUTH_CODE_HEX)

        val settings = repo.settings.first()
        assertEquals(AUTH_CODE_HEX, settings.wearDeviceAuthCode)
        assertEquals(DEVICE_ID, settings.wearDeviceId)
    }

    @Test
    fun `默认没有长期密钥`() = runTest {
        val repo = repository(backgroundScope)

        val settings = repo.settings.first()

        assertEquals("", settings.wearDeviceAuthCode)
    }

    @Test
    fun `换设备会清掉旧设备的长期密钥`() = runTest {
        val repo = repository(backgroundScope)
        repo.setWearDevice(DEVICE_ID, "huawei-watch", "GT 3 Pro", "AA:BB")
        repo.setWearDeviceAuthCode(DEVICE_ID, AUTH_CODE_HEX)

        // ⚠ 换一台设备 ⇒ 旧密钥对它无效 ⇒ 必须清掉
        repo.setWearDevice("other-device", "huawei-watch", "GT 4", "11:22")

        assertEquals("", repo.settings.first().wearDeviceAuthCode)
    }

    @Test
    fun `解绑会清掉长期密钥`() = runTest {
        val repo = repository(backgroundScope)
        repo.setWearDevice(DEVICE_ID, "huawei-watch", "GT 3 Pro", "AA:BB")
        repo.setWearDeviceAuthCode(DEVICE_ID, AUTH_CODE_HEX)

        repo.clearWearDevice()

        val settings = repo.settings.first()
        assertEquals("", settings.wearDeviceAuthCode)
        assertEquals("", settings.wearDeviceId)
    }

    @Test
    fun `与登记设备对不上的长期密钥不写`() = runTest {
        val repo = repository(backgroundScope)
        repo.setWearDevice(DEVICE_ID, "huawei-watch", "GT 3 Pro", "AA:BB")

        repo.setWearDeviceAuthCode("other-device", AUTH_CODE_HEX)

        assertEquals("", repo.settings.first().wearDeviceAuthCode)
    }

    @Test
    fun `整体打印设置不会带出长期密钥`() {
        val settings = AppSettings(wearDeviceAuthCode = AUTH_CODE_HEX)

        val text = settings.toString()

        // ⚠ 数据类默认的 toString 会把每个字段都打出来 ⇒ 密钥会进日志 ⇒ 必须脱敏
        assertFalse(text.contains(AUTH_CODE_HEX))
        assertTrue(text.contains("wearDeviceAuthCode=***"))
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
        const val DEVICE_ID = "huawei-device-1"

        /** 32 字节 authCode 的十六进制（64 个字符）。 */
        const val AUTH_CODE_HEX =
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
    }
}
