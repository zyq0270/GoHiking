package com.gohiking.core.wearable.arbitration

/**
 * **源的两类形态**（PRD v1.47 **`F-WEAR-48` ①②**；所有者裁定 2026-11-19）。
 *
 * ## 为什么按形态分
 *
 * ⚠ 两类源的**数据到达方式**根本不同 ⇒ **调度方式**也必须不同：
 *
 * | 形态 | 典型设备 | 数据怎么来 | 调度方式 | 颗粒度怎么生效 |
 * |---|---|---|---|---|
 * | [STREAMING] **实时推流** | 戒指 / 心率带 | 设备**主动推**（1 Hz） | **事件驱动**：样本到达即处理 | **按颗粒度合成窗口**（1 分钟 / 30 分钟）⇒ 一个窗口一个值 |
 * | [ON_DEMAND] **按需查询** | 华为表 | **连上后一次性拉历史** | **周期驱动**：取数周期 = 颗粒度 | 同样落到**仲裁出口**（合成窗口） |
 *
 * ⚠ [STREAMING] **事件驱动** ⇒ **没有取数周期** ⇒ 也就没有「取不到等下个周期」的问题；
 * ⚠ [ON_DEMAND] **取不到就等下个周期**（表息屏时命令一律不回包 ⇒ 阻塞式重试只会白等）。
 *
 * ⚠ **两类都不编造**：取不到就空着（界面按「无数据」显示）⇒ 绝不写 0 冒充（PRD 红线）。
 */
enum class SourceDeliveryMode {

    /**
     * **实时推流**：设备主动推样本（1 Hz）。
     *
     * ⚠ **事件驱动** ⇒ 没有「取数周期」⇒ 也就没有「取不到等下个周期」的问题。
     * ⚠ 颗粒度照样生效：**按颗粒度时长合成窗口**再交出去（`F-WEAR-48` ①）。
     */
    STREAMING,

    /**
     * **按需查询**：设备不推流，要**主动拉**（华为表：查计数 → 按块拉分钟块）。
     *
     * ⚠ **周期驱动** ⇒ 取数周期 = **生效的输出颗粒度**（`F-WEAR-48` ②）。
     * ⚠ **取不到就等下个周期**（表息屏时命令一律不回包 ⇒ 阻塞式重试只会白等）。
     */
    ON_DEMAND,
}

/**
 * 该会话属于哪一类源。
 *
 * @param supportsSnapshotRefresh 驱动是否支持**按需刷新**
 *   （[com.gohiking.core.wearable.driver.DeviceSession.supportsSnapshotRefresh]）。
 *   ⚠ 支持 ⇒ 它是**按需查询型**（数据得主动拉）；不支持 ⇒ 它自己推（推流型）。
 */
fun deliveryModeOf(supportsSnapshotRefresh: Boolean): SourceDeliveryMode =
    if (supportsSnapshotRefresh) SourceDeliveryMode.ON_DEMAND else SourceDeliveryMode.STREAMING
