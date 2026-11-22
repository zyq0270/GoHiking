package com.gohiking.core.data.impl.health

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.gohiking.core.data.io.SettingsBackupMapper
import com.gohiking.core.datastore.AppSettings
import com.gohiking.core.datastore.DataStoreSettingsRepository
import com.gohiking.core.datastore.SettingsKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **长期密钥（华为 authCode）的编排层契约**（PRD F-WEAR-18「本地留存不外传」）。
 *
 * 覆盖两件要紧的事：
 *
 * 1. **导出 / 备份里绝不能出现 authCode**（备份导出是**显式白名单** ⇒ 不在名单里就没有）；
 * 2. **凭据只对登记里的那台设备有效** ⇒ 解绑后凭据消失 ⇒ 下次重连会重新走首配。
 */
class WearDeviceCredentialTest {

    @Test
    fun `导出的 settings 不含长期密钥`() {
        val settings = AppSettings(
            wearDeviceId = DEVICE_ID,
            wearDeviceVendor = "huawei-watch",
            wearDeviceName = "GT 3 Pro",
            wearDeviceIdentity = "AA:BB:CC:DD:EE:FF",
            wearDeviceAuthCode = AUTH_CODE_HEX,
        )

        val json = SettingsBackupMapper.toJson(settings)

        // ⚠⚠ **导出是显式白名单** ⇒ 长期密钥的键根本不在里面
        assertFalse(SettingsKeys.WEAR_DEVICE_AUTH_CODE in json)
        // ⚠ 也不能「以别的形式」漏出去（值本身不许出现）
        assertFalse(json.toString().contains(AUTH_CODE_HEX))
        // 设备标识同样不导出（既有口径，本次不动）
        assertFalse(SettingsKeys.WEAR_DEVICE_IDENTITY in json)
        assertFalse(SettingsKeys.WEAR_DEVICE_ID in json)
    }

    @Test
    fun `导入差异里也不含长期密钥`() {
        val backup = SettingsBackupMapper.toJson(AppSettings(wearDeviceAuthCode = AUTH_CODE_HEX))

        val changes = SettingsBackupMapper.diff(AppSettings(), backup)

        assertTrue(changes.none { it.key == SettingsKeys.WEAR_DEVICE_AUTH_CODE })
    }

    @Test
    fun `凭据只对登记里的那台设备有效`() = runTest {
        val repo = repository(backgroundScope)
        repo.setWearDevice(DEVICE_ID, "huawei-watch", "GT 3 Pro", "AA:BB:CC:DD:EE:FF")
        repo.setWearDeviceAuthCode(DEVICE_ID, AUTH_CODE_HEX)
        val source = DatastoreDeviceCredentialSource(repo)

        val credential = source.credentialOf(DEVICE_ID)

        assertEquals(DEVICE_ID, requireNotNull(credential).deviceId)
        assertArrayEquals(hexToBytes(AUTH_CODE_HEX), credential.secret)
        // ⚠ **别的设备拿不到**（authCode 只对签发它的那台表有效）
        assertNull(source.credentialOf("other-device"))
    }

    @Test
    fun `没有登记或没有密钥时取不到凭据`() = runTest {
        val repo = repository(backgroundScope)
        val source = DatastoreDeviceCredentialSource(repo)

        assertNull(source.credentialOf(DEVICE_ID))

        repo.setWearDevice(DEVICE_ID, "huawei-watch", "GT 3 Pro", "AA:BB")
        assertNull(source.credentialOf(DEVICE_ID))
    }

    @Test
    fun `解绑后凭据消失`() = runTest {
        val repo = repository(backgroundScope)
        repo.setWearDevice(DEVICE_ID, "huawei-watch", "GT 3 Pro", "AA:BB")
        repo.setWearDeviceAuthCode(DEVICE_ID, AUTH_CODE_HEX)
        val source = DatastoreDeviceCredentialSource(repo)
        assertTrue(source.credentialOf(DEVICE_ID) != null)

        // ⚠ 解绑 ⇒ 登记与长期密钥一并清掉
        repo.clearWearDevice()

        assertNull(source.credentialOf(DEVICE_ID))
    }

    @Test
    fun `十六进制的往返一致`() {
        val bytes = hexToBytes(AUTH_CODE_HEX)

        assertEquals(AUTH_CODE_HEX, bytes.toHexLower())
    }

    // ------------------------------------------------------------------ 辅助

    private fun repository(scope: CoroutineScope): DataStoreSettingsRepository {
        val file = File.createTempFile("gohiking-settings", ".preferences_pb")
        file.delete()
        val store: DataStore<Preferences> = PreferenceDataStoreFactory.create(
            scope = scope,
        ) { file }
        return DataStoreSettingsRepository(store)
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (index in out.indices) {
            out[index] = hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private companion object {
        const val DEVICE_ID = "huawei-device-1"

        /** 32 字节 authCode 的十六进制（64 个字符）。 */
        const val AUTH_CODE_HEX =
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
    }
}
