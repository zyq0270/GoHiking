package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **本机 peer 身份（authId）的派生**（纯函数 ⇒ JVM 单测）。
 *
 * ## 为什么有「盐」
 *
 * 2026-11-18 真机抓包实证：华为运动健康发的 step1 请求里 `peerAuthId`
 * = **`365ef28a15e17329`**；而不加盐的 `SHA-256(ANDROID_ID)` 前 16 位
 * **恰好也是这个值** ⇒ 两个 App 在这台设备上算出**同一个 peer 身份**
 * ⇒ 手表那边该 peer 已绑定运动健康，我们再拿它去「首配」⇒ **手表静默丢弃**。
 *
 * ⇒ 加盐是**必须的**，不是风格问题 ⇒ 用单测钉死。
 */
class HuaweiLocalIdentityTest {

    @Test
    fun `authId 是十六个十六进制字符`() {
        val authId = HuaweiLocalIdentity.authIdOf("any-android-id")
        assertEquals(16, authId.length)
        assertTrue("authId 应是十六进制：$authId", authId.all { it in "0123456789abcdef" })
    }

    @Test
    fun `authId 跨会话稳定`() {
        // ⚠ 重连时手表要认得出**同一个** peerAuthId ⇒ 不能每次随机。
        assertEquals(
            HuaweiLocalIdentity.authIdOf("stable-id"),
            HuaweiLocalIdentity.authIdOf("stable-id"),
        )
    }

    @Test
    fun `加盐后与不加盐的结果不同`() {
        // ⚠ **回归护栏**：盐被删掉 ⇒ 会与其它 App 撞车 ⇒ 手表静默丢弃首配请求。
        val androidId = "8e4a1c0f2b7d3a9c6f5e4d1b2a3c4d5e"
        val salted = HuaweiLocalIdentity.authIdOf(androidId)
        val unsalted = HuaweiCrypto.sha256(androidId.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
            .take(HuaweiLocalIdentity.AUTH_ID_LENGTH)
        assertNotEquals("加盐后必须与不加盐不同（否则会与其它 App 撞 peer 身份）", unsalted, salted)
    }

    @Test
    fun `不同的 ANDROID_ID 得到不同的 authId`() {
        assertNotEquals(
            HuaweiLocalIdentity.authIdOf("device-a"),
            HuaweiLocalIdentity.authIdOf("device-b"),
        )
    }
}
