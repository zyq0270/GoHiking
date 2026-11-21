package com.gohiking.core.wearable.driver.huawei

/**
 * **华为账号 ID 的来源**（驱动用它问「这台设备该下发哪个账号」）。
 *
 * ## 它管什么
 *
 * 关联收尾要下发账号（`0x1A05` 握手定制化阶段 / `0x1A01` 登录后）：
 * - `0x1A05`：**账号为空时照发**（官方「没登录」形态 ⇒ `1A 05 01 00 03 01 01`）；
 * - `0x1A01`：**账号为空时整条不发**（官方判空后直接 `return`）。
 *
 * ⇒ 驱动只需要一个「**这台设备对应哪个账号**」的查询入口，**不关心**账号存在哪儿。
 *
 * ## 为什么是「驱动问、编排层答」（同 [com.gohiking.core.wearable.driver.DeviceCredentialSource]）
 *
 * ⚠ `core:wearable` **不能依赖** `core:datastore`（依赖方向是 `core:data → core:wearable`）
 *   ⇒ 驱动**不能**自己去读 DataStore。
 * ⇒ 由**编排层**（`:core:data`）实现本接口，驱动只拿到一个**不透明的账号字符串**。
 *
 * ⚠ **审查修复：SPC-1-04 / SPC-7-02** —— 此前驱动构造参数是裸 lambda
 *   `accountIdProvider: () -> String?`，生产 Hilt 构造把它**写死成 `{ null }`**
 *   ⇒ `0x1A01` 永远跳过、`0x1A05` 永远只发空账号形态 ⇒ **账号录入链路不可达**。
 *   ⇒ 改成**接口** ⇒ 与「长期凭据」同构 ⇒ 编排层接上 DataStore 后链路即通。
 *
 * ## ⚠ 保密口径（PRD `F-WEAR-38`：账号 ID 属**敏感凭据**）
 *
 * ⚠⚠ 账号 ID **只存本机、不导出、不上传、不进日志**（与设备长期密钥同等处置）：
 * - 持久化落点：`core:datastore` 的 `wear_huawei_account_id`（**不在备份导出白名单里**）；
 * - 驱动侧**只读不存**（拿到即用，不写日志、不进异常消息）。
 *
 * ## ⚠ 按 deviceId 取
 *
 * 账号是**按设备**登记的 ⇒ 换设备自然取不到旧账号 ⇒ 驱动拿不到就**不编造**
 * （`null` ⇒ 按官方的「没登录」形态走）。
 */
fun interface HuaweiAccountIdSource {

    /**
     * 取某台设备对应的**华为账号 ID**。
     *
     * @param deviceId 设备稳定 UUID（**不是 MAC**）。
     * @return 该设备的账号 ID（**原始大小写**，trim 后）；**没有 ⇒ null**
     *   （驱动据此走官方的「没登录」形态 ⇒ **绝不编一个账号出来**）。
     */
    fun accountIdOf(deviceId: String): String?

    companion object {

        /** **永远没有账号**（未接编排层 / 测试用）。 */
        val NONE: HuaweiAccountIdSource = HuaweiAccountIdSource { null }
    }
}
