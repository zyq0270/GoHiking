package com.gohiking.core.wearable.driver.huawei

/**
 * **华为账号 ID 的校验与归一**（纯 Kotlin ⇒ 可 JVM 单测）。
 *
 * ## 这个「账号 ID」到底是什么
 *
 * - 它是 **HMS Account 的 `uid`** —— 官方 App 内部叫 **`huid`**（`HiAccountInfo.getHuid()`）；
 * - **不是手机号**、**不是邮箱**、**不是昵称**；
 * - **长度不固定** —— 真机抓包实测那次**只有 9 个字符**
 *   ⇒ **禁止写死 17 位**（旧结论作废）。
 *
 * ## 证据
 *
 * - 反编译 `defpackage/msc.java`（TAG `HwGetAccountIdUtil`）：下发账号（`0x1A01`）时
 *   取的就是 `huid`；
 * - 官方显式排除的非法值：`"0"`（**未登录哨兵**）、`"0000000000"`（**浏览模式占位**）、
 *   `"com.huawei.health"`。
 *
 * ## 用途
 *
 * - [isValid] —— **「这条账号命令该不该发」的判定入口**（配合能力位 `"1.19"`）；
 * - [normalize] —— 归一（trim；非法 ⇒ `null`）；
 * - [rejectionReason] —— **给人看的拒绝理由**（供 UI 直接显示）。
 */
object HuaweiAccountId {

    /** 账号 ID 的**最小长度**（字符）。 */
    const val MIN_LENGTH: Int = 4

    /** 账号 ID 的**最大长度**（字符）。 */
    const val MAX_LENGTH: Int = 32

    /**
     * **官方显式排除的非法值**（`huid` 的哨兵 / 占位值 / 包名）。
     *
     * ⚠ 比较时**忽略大小写**（包名不该被当成账号），但 [normalize] **保留原样大小写**。
     */
    val REJECTED_VALUES: Set<String> = setOf(
        "0", // 未登录哨兵
        "0000000000", // 浏览模式占位
        "com.huawei.health", // 应用包名
    )

    /** 中国大陆手机号的**位数**（启发式用）。 */
    const val PHONE_NUMBER_LENGTH: Int = 11

    /**
     * 账号 ID **合法吗**（= [rejectionReason] 为 `null`）。
     *
     * ## 判定口径
     *
     * 1. trim 后**非空**；
     * 2. 长度在 **[MIN_LENGTH]~[MAX_LENGTH]**（**4~32**）—— **不写死 17**；
     * 3. **不是** [REJECTED_VALUES] 里的官方非法值；
     * 4. **不是**手机号（启发式，见 [looksLikePhoneNumber]）。
     *
     * @param raw 用户填写的原始值（可空）。
     */
    fun isValid(raw: String?): Boolean = rejectionReason(raw) == null

    /**
     * **归一**账号 ID：trim；非法 ⇒ `null`。
     *
     * ⚠ **大小写原样保留**（**不转大小写**）—— 官方 `huid` 的原样值才是对的。
     *
     * @param raw 用户填写的原始值（可空）。
     * @return 归一后的账号 ID；**非法 ⇒ `null`**。
     */
    fun normalize(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        if (trimmed.length !in MIN_LENGTH..MAX_LENGTH) return null
        if (isRejectedValue(trimmed)) return null
        if (looksLikePhoneNumber(trimmed)) return null
        return trimmed
    }

    /**
     * **拒绝理由**（给人看；供 UI 直接显示）。
     *
     * @param raw 用户填写的原始值（可空）。
     * @return 拒绝理由；**合法 ⇒ `null`**。
     */
    fun rejectionReason(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return "账号不能为空"
        }
        if (isRejectedValue(trimmed)) {
            return when (trimmed.lowercase()) {
                "0" -> "该值不是有效的华为账号 ID（“0”表示未登录）"
                "0000000000" -> "该值不是有效的华为账号 ID（浏览模式的占位值）"
                else -> "该值不是有效的华为账号 ID（这是应用包名，不是账号 ID）"
            }
        }
        if (trimmed.length < MIN_LENGTH || trimmed.length > MAX_LENGTH) {
            return "账号长度需在 $MIN_LENGTH~$MAX_LENGTH 位之间（不是固定 17 位）"
        }
        if (looksLikePhoneNumber(trimmed)) {
            return "请填写华为账号 ID，不是手机号"
        }
        return null
    }

    /**
     * 看起来像**中国大陆手机号**吗（11 位数字、以 `1` 开头、第二位 `1~9`）。
     *
     * ⚠ **启发式**（**官方未定义**）：账号 ID **不是手机号**
     * ⇒ 像手机号时给明确提示并拒绝。
     *
     * @param raw 用户填写的原始值（可空）。
     */
    fun looksLikePhoneNumber(raw: String?): Boolean {
        val trimmed = raw?.trim() ?: return false
        if (trimmed.length != PHONE_NUMBER_LENGTH) return false
        if (!trimmed.all { it in '0'..'9' }) return false
        if (trimmed[0] != '1') return false
        return trimmed[1] in '1'..'9'
    }

    /** 是不是官方显式排除的非法值（**忽略大小写**）。 */
    private fun isRejectedValue(trimmed: String): Boolean =
        REJECTED_VALUES.any { it.equals(trimmed, ignoreCase = true) }
}
