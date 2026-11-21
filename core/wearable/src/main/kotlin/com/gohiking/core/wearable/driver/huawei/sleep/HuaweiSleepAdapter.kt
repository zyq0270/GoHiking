package com.gohiking.core.wearable.driver.huawei.sleep

import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.arbitration.deviceChannel
import com.gohiking.core.wearable.driver.huawei.HuaweiHealthDriver

/**
 * **华为表睡眠 → 统一睡眠结构**的**来源标识层**（**纯 Kotlin 纯函数** ⇒ 可 JVM 单测）。
 *
 * ## ⭐⭐ 口径界线：**解析层 vs 生产侧**（**两套口径不要混用**）
 *
 * | | 分组口径 | 谁在做 |
 * |---|---|---|
 * | **解析层** | **只做字节级解析**（不做日级聚合） | `HuaweiSleepState` / `HuaweiSleepData`（⚠ `HuaweiSleepDay` 现只剩**偏移范围常量**） |
 * | ⚠⚠ **生产侧** | ⚠⚠ **按「时间连通分量」** | ⚠⚠ `SleepNights.groupByConnectedComponent`（**落库 + 界面**） |
 *
 * ⚠⚠ **生产侧的分夜**（库里一行 = 一个物理夜）走 **`SleepNights.groupByConnectedComponent`**
 * ⇒ ⇒ **本文件里的任何东西都别拿去当「分夜」用**（⇒ 两套口径不要混用）。
 *
 * ## ⭐⭐ 为什么「表侧结构」要提升为**共用结构**
 *
 * - 【所有者裁定 2026-11-20】**把华为表这套结构提升为共用结构**（PRD `F-WEAR-44` ㉔）
 *   ⇒ ⇒ 以后戒指侧接上阶段，**同一套结构**直接用（⇒ 界面只有一套渲染）。
 *
 * ## ⚠⚠ 「日级汇总 → `SleepNight`」的映射**已移除**（2026-11-20）
 *
 * - ⚠ `toSleepNight` / `toSleepNights`（**把日级汇总映射成 `SleepNight`**）**已无任何生产调用方**
 *   ⇒ ⇒ 生产侧的分夜改成**按连通分量**之后 ⇒ ⇒ **没有汇总可映射**了 ⇒ ⇒ 属于**孤儿代码**；
 * - ⇒ ⇒ 现在「表侧分段 → 统一结构」这条**唯一的生产路**在**协调器**
 *   （`driver/huawei/sleepflow/HuaweiSleepCoordinator.kt`）：
 *   字节 ⇒ 解析 ⇒ `SleepNights.groupByConnectedComponent` ⇒ ⇒ `SleepNight`；
 * - ⇒ ⇒ ⚠⚠ **「阶段恒为 null」的分段映射现在只剩协调器那一份**
 *   （**红线：不编数据** —— 官方阶段是闭源 `libCPC.so` 从 PPG + 加速度算出来的 ⇒ 我们拿不到）
 *   ⇒ ⇒ 不会再有两份写法跑偏。
 *
 * ## ⚠ 本文件**不碰解析**（解析在 `HuaweiSleepState` / `HuaweiSleepData`）
 *
 * ⚠ `sleep_state.bin` / `sleep_data.bin` 的**字节级解析**是取证报告
 * （`SLEEP-FORMAT.md` / `SLEEP-PPG.md`）的落地物 ⇒ ⇒ **一行都不许在这里改**。
 */
object HuaweiSleepAdapter {

    /**
     * 表侧睡眠的**来源 wire 串**（`KIND|vendorId|deviceId|channel`）。
     *
     * @param deviceId 设备稳定 id（**本地生成的 UUID**，⚠ 不是 MAC ⇒ 不违反 F-WEAR-18）。
     * @return wire 串（例：`WEARABLE|huawei-watch|<deviceId>|sleep`）。
     */
    fun sourceIdOf(deviceId: String?): String = DataSourceId(
        kind = SourceKind.WEARABLE,
        vendorId = HuaweiHealthDriver.VENDOR_ID,
        deviceId = deviceId,
        channel = MetricClass.SLEEP.deviceChannel,
    ).wire
}
