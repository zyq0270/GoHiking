package com.gohiking.core.data.health

import com.gohiking.core.wearable.driver.huawei.HuaweiAccountId

/**
 * **华为账号 ID 的校验门面**（审查修复：**SPC-7-02**）。
 *
 * ## ⭐ 为什么要有这层门面（**分层纪律**）
 *
 * ⚠ 校验规则本身是**厂商语义**（长度 4~32、拒 `0` / `0000000000` / `com.huawei.health`）
 *   ⇒ 它住在 `core:wearable` 的**厂商私有包**里（`driver.huawei`）。
 * ⚠⚠ 而 **feature 层不得直接 import 厂商实现类**（DEV §2.1 依赖规则；
 *   审查修复 **STD-7-03** 刚刚把这条规则的「空头承诺」变成真拦截）
 *   ⇒ ⇒ **设置页不能直接用 `HuaweiAccountId`**。
 * ⇒ ⇒ 这里提供一层**中立门面**（`core:data` 的公开 API，不是 `impl` 包）
 *   ⇒ ⇒ 设置页只认这层 ⇒ **厂商包不外泄**、**依赖方向不破**。
 *
 * ## ⚠ 为什么要校验（PRD `F-WEAR-38` ①）
 *
 * ⚠ 账号 ID 会**下发给表**（`0x1A05`）⇒ ⇒ 写错的值会让表**拒连 / 报错**
 *   ⇒ ⇒ **写进库之前先校验**（⚠ **不把非法值写进库**）。
 */
object HuaweiAccountIdGate {

    /**
     * 规范化（去空白；⚠ 非法值 ⇒ `null`）。
     *
     * @param raw 用户输入的原始串。
     * @return 规范化后的串；⚠ **非法 ⇒ `null`**。
     */
    fun normalize(raw: String?): String? = HuaweiAccountId.normalize(raw)

    /**
     * 这个串**能不能**当账号 ID 用。
     *
     * @param raw 用户输入的原始串（⚠ 空串 / 空白 ⇒ `false`）。
     * @return 合法 ⇒ `true`。
     */
    fun isValid(raw: String?): Boolean = HuaweiAccountId.isValid(raw)
}
