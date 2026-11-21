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
     *
     * ⚠⚠ **「没有证据」不等于「断开」** ——
     * 真机反馈（华为手表在系统蓝牙设置里明明是「已连接」，界面却写「离线」）就是
     * 把 `UNKNOWN` 当成「断开」的代价 ⇒ [DeviceLinkResolver] 把它归到**「未确认」**组，
     * **绝不说成「离线」**。
     */
    UNKNOWN,
    ;
}

/**
 * 设备列表的**三个分组**（界面分组用）。
 *
 * ⚠ **三态，不是二态** —— 公开 API **查不到**某些设备当前的链路状态，
 * 把「查不到」说成「离线」是**假陈述** ⇒ 必须留一个「未确认」的位置给它。
 */
enum class DeviceLinkGroup {

    /** 组 1 —— **已连接**：有**实时**证据说链路连上了。 */
    CONNECTED,

    /**
     * 组 2 —— **未确认**：**没有任何实时证据**。
     *
     * ⚠ 这一组里**不许**出现「离线 / 已断开 / 未连接」这类**断言性**字眼 ——
     * 我们**不知道**，只知道「没证据」。
     */
    UNCONFIRMED,

    /** 组 3 —— **离线**：有**实时**证据说链路断开了。 */
    OFFLINE,
}

/**
 * 一台设备的归类结论（**分组 + 弱证据**）。
 *
 * @param group 归到哪一组 —— **只由实时证据决定**（口径见 [DeviceLinkResolver]）。
 * @param appConnectedBefore 弱证据：本 App 此前成功连接过这台设备。
 *   ⚠ **不参与分组**（历史事实 ≠ 当前状态）⇒ 只用于界面上的**辅助提示**。
 */
data class DeviceLinkVerdict(
    val group: DeviceLinkGroup,
    val appConnectedBefore: Boolean,
)

/**
 * **证据 → 分组**的归类口径（纯函数 ⇒ 可 JVM 单测）。
 *
 * ## 证据分两类
 *
 * | # | 证据 | 来源 | 强度 |
 * |---|---|---|---|
 * | ① | ACL 连接 / 断开广播 | `BluetoothDevice.ACTION_ACL_CONNECTED` / `ACTION_ACL_DISCONNECTED` | **实时**，覆盖 BR/EDR 与 LE |
 * | ② | GATT profile 状态 | `getDevicesMatchingConnectionStates(GATT, STATE_CONNECTED)` | **实时**，但**只覆盖 LE** |
 * | ③ | 本 App 此前成功连接过该设备 | 本地登记（`:core:datastore` 的绑定登记） | **弱**（历史事实，**不是当前状态**） |
 *
 * ⚠ ① 的两个广播都是 **protected 广播**（第三方 App **可以**收到）；
 * ⚠ ② 的查询入口 = `BluetoothManager.getDevicesMatchingConnectionStates`。
 *
 * ## 归类规则（**即语义**，别改顺序）
 *
 * ```
 * classify(实时证据 = CONNECTED)   ⇒ 「已连接」组
 * classify(实时证据 = DISCONNECTED) ⇒ 「离线」组
 * classify(实时证据 = UNKNOWN)      ⇒ 「未确认」组   ← ⚠ 绝不判成「离线」
 * ```
 *
 * ⚠ **③ 不参与分组**：本 App 此前连过这台设备是**历史事实**，
 * 拿它去说「它现在连着」同样是断言 ⇒ 只能当**辅助提示**（界面上一行小字）。
 *
 * ⚠ **只有 ① ② 这类实时证据才能叫「已连接 / 离线」** ——
 * 宁可说「未确认」，也不说假话。
 */
object DeviceLinkResolver {

    /**
     * 把证据归成**三组**之一。
     *
     * @param realTime 实时证据（① ACL 广播 / ② GATT 轮询）。
     * @param appConnectedBefore ③ 本 App 此前成功连接过该设备（**弱证据**）。
     *   ⚠ **不参与分组** —— 只作为辅助提示原样带出。
     */
    fun classify(realTime: DeviceLinkState, appConnectedBefore: Boolean): DeviceLinkVerdict =
        DeviceLinkVerdict(
            group = when (realTime) {
                DeviceLinkState.CONNECTED -> DeviceLinkGroup.CONNECTED
                DeviceLinkState.DISCONNECTED -> DeviceLinkGroup.OFFLINE
                DeviceLinkState.UNKNOWN -> DeviceLinkGroup.UNCONFIRMED
            },
            appConnectedBefore = appConnectedBefore,
        )
}
