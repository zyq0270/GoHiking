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
 * | `serviceType` | 0x0128 请求的 `payload` 内（**op=0x02 才有**） | **== `groupId`**（native：`Failed to add serviceType to json with groupId!`） |
 *
 * ⇒ 三者**必须一致**（`groupId == serviceType`），且由 `appId` 唯一决定。
 *
 * ## 默认值为什么是**官方的** `com.huawei.health`
 *
 * ⚠ **2026-11-18 订正**：曾短暂改成我们自己的 `com.gohiking.app`，理由是
 * 「别往华为运动健康已拥有的分组里塞自己」⇒ **该假设已被真机实测证伪**：
 *
 * - 用我们自己的 appId 时，表侧弹的是「**打开华为运动健康扫描二维码添加设备**」的
 *   **未绑定横幅**，**不是**给我们的 HiChain 确认框 ⇒ 表**仍在忽略**我们的 op=1 首配请求；
 * - `groupId = SHA256("health_group_name|" + appId)` ⇒ **换 appId 就换 groupId**
 *   ⇒ 表侧的 **group 服务对不上** ⇒ op=0x01 首配请求被**静默丢弃**；
 * - 与「**已跑通的开源实现**」对齐时，它用的就是官方 appId ⇒ 逐字节对齐的前提是**同一个身份**。
 *
 * ⇒ 默认值 = **官方那套**（`com.huawei.health` + `7B0BC0CB…E989`）。
 *
 * ## 为什么仍然做成「可注入」
 *
 * 身份 ≠ 协议：把它做成可注入 ⇒ ① 以后要 A/B（自有分组 vs 官方分组）时**只改配置**，
 * ② 一致性测试仍能与真机抓包**逐字节**比对（守住 D-84「协议事实必须用真实帧复核」）。
 */
data class HuaweiIdentity(
    /** op=1 首配 JSON 外层的 `appId`（step4 响应也回显它）。 */
    val appId: String,
    /** `serviceType`（== `groupId`）。 */
    val serviceType: String,
) {
    companion object {

        /**
         * **默认身份** = **官方的**（`com.huawei.health` / `7B0BC0CB…E989`）。
         *
         * ⚠ 与 [HuaweiHiChain.APP_ID] / [HuaweiHiChain.SERVICE_TYPE] 同源 ⇒ 改那两处即改这里。
         */
        val DEFAULT: HuaweiIdentity = HuaweiIdentity(
            appId = HuaweiHiChain.APP_ID,
            serviceType = HuaweiHiChain.SERVICE_TYPE,
        )
    }
}
