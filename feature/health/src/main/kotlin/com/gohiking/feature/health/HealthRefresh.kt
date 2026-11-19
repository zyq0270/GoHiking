package com.gohiking.feature.health

import com.gohiking.core.data.repository.ImmediateFetchOutcome
import kotlinx.coroutines.CancellationException

/**
 * **手动刷新**要给用户的提示（PRD `F-WEAR-49` ③）。
 *
 * ## ⚠ 为什么要单独一个类型
 *
 * 「刷新没成」有几种**成因不同、下一步动作也不同**的情况
 * ⇒ 压成一个布尔 ⇒ 界面只能给一句含糊的话 ⇒ 用户不知道该做什么：
 *
 * | 提示 | 成因 | 下一步 |
 * |---|---|---|
 * | [NO_DEVICE_DATA] | 设备连着，但这一轮**没回数据**（表息屏 ⇒ 业务命令不回包） | **点亮设备屏幕**再试 |
 * | [FAILED] | **读库失败**（这一轮根本没拿到要显示的东西） | **下拉再试一次** |
 *
 * ⚠ **「设备没连上」不在这里**：页头本来就显示连接状态（[WearStatusLine] 同款）
 *   ⇒ 再弹一句只会变成噪音 ⇒ 那种情况**不提示**。
 */
enum class HealthRefreshNotice {
    /** 设备连着，但这一轮**没回数据**。 */
    NO_DEVICE_DATA,

    /** 刷新**失败**（读库抛异常）⇒ 界面必须给提示，**不许把界面卡在「刷新中」**。 */
    FAILED,
}

/**
 * 跑一次**手动刷新**（PRD `F-WEAR-49` ②③）。
 *
 * ## 它做两件事（**都要真做**，不是只转个圈）
 *
 * 1. **重新读库** —— 刷新当天与历史天的**数值 / 来源 / 曲线**（曲线读的是库 ⇒ 必须重读）；
 * 2. **设备已连接时请求一次即时取数** —— **不必等下一个周期**（周期 = 生效颗粒度 ⇒ 最长半小时）。
 *
 * ## ⚠ 为什么**先取数、后读库**
 *
 * 取数回来的数据要经过「聚合 → 写库」才进得了曲线 ⇒ **取完之后再读库** ⇒ 新数据**尽量当场可见**。
 * ⚠ 即便这一轮还没写完，落库完成信号（`HealthRepository.ambientPersisted`）会**再触发一次重读**
 *   ⇒ 手动刷新**不取代**自动刷新（PRD `F-WEAR-44` ⑦ / `F-WEAR-49` ④，两者并存）。
 *
 * ## ⚠ 失败**不抛**（只取消除外）⇒ 调用方不必写 try/catch，界面也**不会卡在「刷新中」**
 *
 * ⚠ **取消（`CancellationException`）要照抛** —— 吞掉它会让协程停不下来（结构化并发被破坏）。
 *
 * @param requestImmediateFetch 请求一次即时取数（数据层判「连没连 / 支不支持」）。
 * @param reloadStoredHistory 重新读库（当天 + 历史天）。
 * @return 要不要给用户提示；`null` = 不用提示（刷新成功）。
 */
suspend fun runHealthRefresh(
    requestImmediateFetch: suspend () -> ImmediateFetchOutcome,
    reloadStoredHistory: suspend () -> Unit,
): HealthRefreshNotice? {
    // ① **先取一次数**（设备已连接时；连不上 / 推流型设备由数据层如实回报）
    val outcome = try {
        requestImmediateFetch()
    } catch (c: CancellationException) {
        throw c // ⚠ 取消要照传（不能被「取数失败」的兜底吞掉）
    } catch (t: Throwable) {
        ImmediateFetchOutcome.MISSED
    }
    // ② **再重读库**（当天与历史天的数值 / 来源 / 曲线）
    val readFailed = try {
        reloadStoredHistory()
        false
    } catch (c: CancellationException) {
        throw c // ⚠ 取消要照传
    } catch (t: Throwable) {
        true
    }
    if (readFailed) return HealthRefreshNotice.FAILED
    // ⚠ 只有「连上了却没取到」才提示（「没连上」页头有连接状态；「推流型」不是失败）
    return when (outcome) {
        ImmediateFetchOutcome.MISSED -> HealthRefreshNotice.NO_DEVICE_DATA
        else -> null
    }
}
