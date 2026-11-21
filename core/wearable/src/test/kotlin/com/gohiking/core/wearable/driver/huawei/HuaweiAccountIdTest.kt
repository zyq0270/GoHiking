package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HuaweiAccountId] —— 华为账号 ID（**HMS Account 的 `uid`**，App 内叫 **`huid`**）的校验与归一。
 *
 * ⚠ 断言全部围绕**反编译实证**：长度**不固定**（真机那次只有 9 字符）⇒ **不写死 17 位**。
 */
class HuaweiAccountIdTest {

    @Test
    fun `正常账号 ID 通过`() {
        assertTrue(HuaweiAccountId.isValid("abcde"))
    }

    @Test
    fun `空账号与空白账号被拒绝`() {
        assertFalse(HuaweiAccountId.isValid(null))
        assertFalse(HuaweiAccountId.isValid(""))
        assertFalse(HuaweiAccountId.isValid("   "))
        assertEquals("账号不能为空", HuaweiAccountId.rejectionReason(null))
        assertEquals("账号不能为空", HuaweiAccountId.rejectionReason("  "))
    }

    @Test
    fun `官方显式排除的非法值被拒绝`() {
        // "0" = 未登录哨兵；"0000000000" = 浏览模式占位；"com.huawei.health" = 应用包名
        assertFalse(HuaweiAccountId.isValid("0"))
        assertFalse(HuaweiAccountId.isValid("0000000000"))
        assertFalse(HuaweiAccountId.isValid("com.huawei.health"))
    }

    @Test
    fun `非法值的拒绝理由是中文`() {
        assertTrue(requireNotNull(HuaweiAccountId.rejectionReason("0")).contains("不是有效的华为账号 ID"))
        assertTrue(requireNotNull(HuaweiAccountId.rejectionReason("0000000000")).contains("不是有效的华为账号 ID"))
        assertTrue(requireNotNull(HuaweiAccountId.rejectionReason("com.huawei.health")).contains("不是有效的华为账号 ID"))
    }

    @Test
    fun `长度边界 4 与 32 通过 3 与 33 被拒绝`() {
        assertTrue(HuaweiAccountId.isValid("abcd"))
        assertTrue(HuaweiAccountId.isValid("a".repeat(32)))
        assertFalse(HuaweiAccountId.isValid("abc"))
        assertFalse(HuaweiAccountId.isValid("a".repeat(33)))
    }

    @Test
    fun `17 位与 9 位都通过（没有写死 17 位）`() {
        assertTrue(HuaweiAccountId.isValid("a".repeat(17)))
        // ⚠ 真机抓包实测那次只有 9 个字符
        assertTrue(HuaweiAccountId.isValid("a".repeat(9)))
    }

    @Test
    fun `归一保留大小写`() {
        assertEquals("AbCdE", HuaweiAccountId.normalize("  AbCdE  "))
    }

    @Test
    fun `归一非法值返回 null`() {
        assertNull(HuaweiAccountId.normalize(null))
        assertNull(HuaweiAccountId.normalize(""))
        assertNull(HuaweiAccountId.normalize("  "))
        assertNull(HuaweiAccountId.normalize("0"))
        assertNull(HuaweiAccountId.normalize("com.huawei.health"))
        assertNull(HuaweiAccountId.normalize("abc"))
    }

    @Test
    fun `像手机号的输入给出明确提示`() {
        assertTrue(HuaweiAccountId.looksLikePhoneNumber("13800138000"))
        assertFalse(HuaweiAccountId.isValid("13800138000"))
        assertEquals("请填写华为账号 ID，不是手机号", HuaweiAccountId.rejectionReason("13800138000"))
    }

    @Test
    fun `长度超限的拒绝理由点明不是固定 17 位`() {
        assertEquals(
            "账号长度需在 4~32 位之间（不是固定 17 位）",
            HuaweiAccountId.rejectionReason("abc"),
        )
    }
}
