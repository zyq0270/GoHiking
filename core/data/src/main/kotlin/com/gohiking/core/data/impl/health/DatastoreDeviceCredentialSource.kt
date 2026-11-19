package com.gohiking.core.data.impl.health

import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.driver.DeviceCredential
import com.gohiking.core.wearable.driver.DeviceCredentialSource
import kotlinx.coroutines.flow.first

/**
 * **长期凭据的来源**（DataStore 实现）—— **编排层**负责持久化与保密口径。
 *
 * ## 数据流（authCode 从 datastore 到驱动）
 *
 * ```
 * DataStore（wear_device_auth_code，十六进制）
 *   → DatastoreDeviceCredentialSource（**编排层读**）
 *   → DeviceCredentialSource（驱动问「这台设备有没有凭据」）
 *   → HuaweiHealthDriver（拿到 ⇒ **只跑 op=0x02**）
 * ```
 *
 * ⚠ **驱动不依赖 datastore**（依赖方向是 `core:data → core:wearable`）⇒ 由本类中转。
 * ⚠⚠ **只存本机、不导出、不上传**（PRD F-WEAR-18）：这个键**不在**备份导出的白名单里。
 */
class DatastoreDeviceCredentialSource(
    private val settings: SettingsRepository,
) : DeviceCredentialSource {

    override suspend fun credentialOf(deviceId: String): DeviceCredential? {
        val snapshot = settings.settings.first()
        // ⚠ **凭据只对签发它的那台设备有效** ⇒ 登记里的设备对不上 ⇒ 当作没有
        //   （换设备 ⇒ 旧密钥对新表无效 ⇒ 宁可重跑首配，也不要拿错密钥去握手）
        if (snapshot.wearDeviceId != deviceId) return null
        val hex = snapshot.wearDeviceAuthCode
        if (hex.isBlank()) return null
        val secret = hex.hexToBytesOrNull() ?: return null
        if (secret.isEmpty()) return null
        return DeviceCredential(deviceId = deviceId, secret = secret)
    }
}

/** 十六进制字符串 → 字节数组（**非法 hex ⇒ null**）。 */
private fun String.hexToBytesOrNull(): ByteArray? {
    if (isEmpty() || length % 2 != 0) return null
    val out = ByteArray(length / 2)
    for (index in out.indices) {
        val byte = substring(index * 2, index * 2 + 2).toIntOrNull(16) ?: return null
        out[index] = byte.toByte()
    }
    return out
}

/** 字节数组 → **小写**十六进制字符串（存进 DataStore 的口径）。 */
internal fun ByteArray.toHexLower(): String =
    joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
