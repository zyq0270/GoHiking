package com.gohiking.core.wearable.driver.huawei

/**
 * **HiChain 的「身份标签」**（**客户端配置，不是协议**）。
 *
 * ## 这三个字段是什么
 *
 * HiChain3 用「**分组（group）**」把「设备」和「多个 peer（手机侧 App）」关联起来：
 * 一个设备可以同时属于多个分组，每个分组有自己的 owner 与成员列表。
 * 身份由三个字段共同决定：
 *
 * | 字段 | 位置 | 含义 |
 * |---|---|---|
 * | `appId` | op=1 首配 JSON 外层 | **哪个 App** 拥有这个分组 |
 * | `groupId` | op=1 首配 JSON 外层 | 分组 id = `SHA256("health_group_name|" + appId)` 大写 hex |
 * | `serviceType` | 0x0128 请求的 `payload` 内 | **== `groupId`**（native：`Failed to add serviceType to json with groupId!`） |
 *
 * ⇒ 三者**必须一致**（`groupId == serviceType`），且由 `appId` 唯一决定。
 *
 * ## 为什么把它做成「可注入」而不是写死常量
 *
 * ① **生产**用我们**自己的** `appId`（`com.gohiking.app`）⇒ 拿到**自己的分组**，
 *    与华为运动健康**共存**（HiChain3 的设计本意）—— 而不是往**官方 App 已拥有的分组**里塞自己；
 * ② **一致性测试**用**官方**的 `appId`（`com.huawei.health`）⇒ 才能与真机抓包**逐字节比对**
 *    （协议本身没变，变的只是「我们是谁」）。
 *
 * ⚠ 这条纪律来自 D-84「**协议事实必须用真实帧复核**」：协议字段不能因为「我们换了身份」就跟着变。
 */
data class HuaweiIdentity(
    /** op=1 首配 JSON 外层的 `appId`（step4 响应也回显它）。 */
    val appId: String,
    /** `serviceType`（== `groupId`）。 */
    val serviceType: String,
) {
    companion object {

        /** **生产默认**：GoHiking 自己的身份（自己的分组）。 */
        val DEFAULT: HuaweiIdentity = HuaweiIdentity(
            appId = HuaweiHiChain.APP_ID,
            serviceType = HuaweiHiChain.SERVICE_TYPE,
        )

        /** **官方 App 的身份**（仅用于与真机抓包做逐字节一致性比对）。 */
        val OFFICIAL: HuaweiIdentity = HuaweiIdentity(
            appId = "com.huawei.health",
            serviceType = "7B0BC0CBCE474F6C238D9661C63400B797B166EA7849B3A370FC73A9A236E989",
        )
    }
}
