package com.gohiking.core.wearable.sleepflow

import com.gohiking.core.wearable.domain.SleepNight

/**
 * **睡眠夜的出口** —— `core:wearable` → `core:data` 的**唯一**通道（PRD `F-WEAR-44` ㉔）。
 *
 * **本接口与厂商无关，任何睡眠来源驱动都可实现**。
 *
 * ## ⭐⭐ 为什么是「回调」而不是「驱动直接调仓储」
 *
 * - **依赖方向是 `core:data → core:wearable`**（`core/data/build.gradle.kts`：
 *   `api(project(":core:wearable"))`）⇒ ⇒ **驱动层不许 import `com.gohiking.core.data.*`**
 *   ⇒ ⇒ 驱动只能**把夜交出去**，由 `core:data` 那侧接住并落库；
 * - ⇒ ⇒ 本接口就是那个「出口」：**接口在 `core:wearable`、实现在 `core:data`**
 *   （与既有的 `DeviceCredentialSource` 同一套做法 ⇒ 见 `core/data/di/HealthModule.kt`）。
 *
 * ## ⭐ 为什么要「一批夜」而不是「一夜一次」
 *
 * - 一份 `sleep_state.bin` 里**可能有好几个归属日**（夜里跨午夜 ⇒ 但归属按「开始时刻」
 *   ⇒ 一夜只归一天 ⇒ **多夜就来自多段不同日子的睡眠**）⇒ ⇒ 一次解析会产出**多夜**
 *   ⇒ ⇒ 出口一次给一批（**由接收方逐夜落库** ⇒ 每一夜各写各的）。
 *
 * ## ⚠ 去重（替换语义）由**仓储**保证（不是这里）
 *
 * - 同一 **(来源, 本夜首段起点)** 再写一次 ⇒ 库里**只有一夜**（见 `SleepRepository.persist`）
 *   ⇒ ⇒ 本接口**不去重**（去重口径只应有一处 ⇒ 见「一份口径」原则）。
 * - ⚠⚠ **为什么键里带「首段起点」而不是「归属日」** —— 归属日 = **首段起点的本地日期**
 *   ⇒ ⇒ 「（归属日，来源）」这个键**分不清同一天的两段独立睡眠**（白天补觉 + 夜间觉）
 *   ⇒ ⇒ 后写的那行会**顶掉**先写的那行 ⇒ ⇒ **整段数据丢失** ⇒ ⇒ 键必须落到**绝对时刻**。
 */
interface SleepNightSink {

    /**
     * **交出一批夜**（⚠ 由接收方**逐夜**落库）。
     *
     * @param nights 这一批夜（**可以为空** ⇒ 接收方当无事发生）。
     * @param tzOffsetMinutes **这一批夜的时区偏移**（分钟，东八区 = `480`）
     *   ⇒ ⚠ **必须由调用方给**（落库时要存下来 ⇒ 事后改时区也能还原那晚的本地时刻）。
     */
    suspend fun onNights(nights: List<SleepNight>, tzOffsetMinutes: Int)

    companion object {

        /**
         * **空出口**（什么都不做）—— 默认值（单测 / 不想落库时用）。
         *
         * ⚠ **不是**「静默失败」：驱动侧会照打日志 ⇒ 看得见「交出去了但没人接」。
         */
        val NONE: SleepNightSink = object : SleepNightSink {
            override suspend fun onNights(nights: List<SleepNight>, tzOffsetMinutes: Int) = Unit
        }
    }
}
