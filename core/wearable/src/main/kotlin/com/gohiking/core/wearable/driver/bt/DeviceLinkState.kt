package com.gohiking.core.wearable.driver.bt

/**
 * 一台设备的**系统蓝牙链路**状态（**只描述链路，不描述应用层会话**）。
 *
 * ⚠ **为什么要单独一个类型**：应用层会话（本 App 与设备的 RFCOMM / GATT 会话）与
 * **系统蓝牙链路**（手机与设备的 ACL 链路）是两件事 ——
 * 系统链路早就通着（本项目走经典蓝牙 RFCOMM 时尤其如此），
 * 应用层会话却是本 App 自己去连的。界面上的「已连接」说的是**链路**，
 * 点「连接」按钮触发的是**应用层会话**。
 */
enum class DeviceLinkState {

    /** 有**实时**证据表明链路已连上（收到过 ACL 连接广播 / GATT 轮询为已连接）。 */
    CONNECTED,

    /** 有**实时**证据表明链路已断开（收到过 ACL 断开广播）。 */
    DISCONNECTED,

    /**
     * **没有**实时证据。
     *
     * ⚠ 两种常见成因（都是**公开 API 的硬限制**，不是 bug）：
     * 1. **经典蓝牙（SPP / RFCOMM）**：系统**没有公开的 SPP profile 常量** ⇒
     *    `getDevicesMatchingConnectionStates` 查不到它，只能靠 ACL 广播；
     * 2. **冷启动错过广播**：ACL 连接事件发生在本 App 进程起来之前就收不到。
     */
    UNKNOWN,
    ;
}

/**
 * **三条证据的合并口径**（纯函数 ⇒ 可 JVM 单测）。
 *
 * ## 证据从弱到强
 *
 * | # | 证据 | 来源 | 强度 |
 * |---|---|---|---|
 * | ① | ACL 连接 / 断开广播 | `BluetoothDevice.ACTION_ACL_CONNECTED` / `ACTION_ACL_DISCONNECTED`（protected 广播，第三方 App 可收） | **实时**，覆盖 BR/EDR 与 LE 的物理链路 |
 * | ② | GATT profile 状态 | `BluetoothManager.getDevicesMatchingConnectionStates(GATT, STATE_CONNECTED)` | **实时**，但**只覆盖 LE** |
 * | ③ | 本 App 此前成功连接过该设备 | 本地登记（`:core:datastore` 的绑定登记） | **弱**（历史事实，不是当前状态） |
 *
 * ## 合并规则（**即语义**，别改顺序）
 *
 * - 实时证据说「连上」⇒ **已连接**（① ② 优先于 ③）；
 * - 实时证据说「断开」⇒ **离线**（**覆盖** ③ —— 见过它断开就不能再拿历史记录说它连着）；
 * - 没有实时证据 ⇒ 由 ③ 推定（历史记录说本 App 连过它 ⇒ 放进「已连接」组，
 *   否则落进「离线」折叠组）。
 */
object DeviceLinkResolver {

    /**
     * 合并三条证据 ⇒ 这台设备现在算不算「已连接」。
     *
     * @param realTime 实时证据（① ACL 广播 / ② GATT 轮询）。
     * @param appConnectedBefore ③ 本 App 此前成功连接过该设备（本地登记）。
     */
    fun isLinked(realTime: DeviceLinkState, appConnectedBefore: Boolean): Boolean = when (realTime) {
        DeviceLinkState.CONNECTED -> true
        DeviceLinkState.DISCONNECTED -> false
        DeviceLinkState.UNKNOWN -> appConnectedBefore
    }
}
