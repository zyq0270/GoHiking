package com.gohiking.core.data.repository

/**
 * **一次「即时取数」的结果**（PRD `F-WEAR-49` ②）。
 *
 * ## ⚠ 为什么不用一个布尔
 *
 * 「没取到数据」有**三种截然不同**的成因 ⇒ 用户**该做的事**也不同
 * ⇒ 压成一个 `false` ⇒ 界面只能给一句含糊的话 ⇒ 用户不知道下一步该干什么：
 *
 * | 结果 | 成因 | 用户该做什么 |
 * |---|---|---|
 * | [FETCHED] | 这一轮取到了 | 不用做什么 |
 * | [NOT_SUPPORTED] | 设备是**推流型**（戒指 / 心率带自己推）⇒ 压根没有「按需取一次」这回事 | 不用做什么（数据本来就在实时进来）⇒ **不是失败** |
 * | [MISSED] | 连上了但这一轮**没取到**（表息屏 ⇒ 业务命令不回包） | **点亮设备屏幕**再试 |
 * | [NOT_CONNECTED] | **没连上** ⇒ 没有可取的设备 | 去连设备（页头已有连接状态） |
 */
enum class ImmediateFetchOutcome {
    /** 这一轮**取到了**。 */
    FETCHED,

    /** 设备是**推流型** ⇒ 不支持「按需取一次」（**不是失败**）。 */
    NOT_SUPPORTED,

    /** 连上了但这一轮**没取到**（表息屏 ⇒ 命令不回包）⇒ 这一轮确实失败。 */
    MISSED,

    /** **没连上** ⇒ 没有可取的设备。 */
    NOT_CONNECTED,
}

/**
 * 判定「这次即时取数」的结果（**纯函数** ⇒ 可 JVM 单测；PRD `F-WEAR-49` ②）。
 *
 * ## ⚠ 判定顺序**不能换**
 *
 * 先看**连没连**（没连 ⇒ 谈不上支持不支持）⇒ 再看**支不支持按需取**
 * （推流型 ⇒ 没有「取」这回事）⇒ 最后才看**取没取到**。
 *
 * @param connected 当前**是否已连接**。
 * @param supportsFetch 该设备**支不支持按需取一次**（推流型 = false）。
 * @param fetched 这一轮**是否真的取到了**。
 */
fun immediateFetchOutcomeOf(
    connected: Boolean,
    supportsFetch: Boolean,
    fetched: Boolean,
): ImmediateFetchOutcome = when {
    !connected -> ImmediateFetchOutcome.NOT_CONNECTED
    !supportsFetch -> ImmediateFetchOutcome.NOT_SUPPORTED
    fetched -> ImmediateFetchOutcome.FETCHED
    else -> ImmediateFetchOutcome.MISSED
}
