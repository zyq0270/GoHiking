package com.gohiking.core.wearable.session

/**
 * 断链重连的退避策略（docs/WEARABLE-HEALTH-DEVICE.md §6.2）—— 纯逻辑，可 JVM 单测。
 *
 * 背景：实测手机侧 BLE 连接会被**周期性断开**（§6.2 / BLE-RING-INTEGRATION §1.2），
 * 所以「断了就连回来」不是可选功能，而是可用性的前提。但**不能无限重试**：
 * 戒指揣在包里 / 没戴在手上时，无限重试只是整段行程反复唤醒射频、白耗电。
 *
 * ⇒ **快速退避 + 有限次数**：1 s / 2 s / 4 s / 8 s / 15 s / 30 s（封顶），最多
 * [MAX_ATTEMPTS] 次（≈ 3 分钟）。耗尽后置 `UNAVAILABLE`，由用户显式操作重试。
 */
object ReconnectPolicy {

    /** 指数退避阶梯（毫秒）；最后一项是封顶值。 */
    val BACKOFF_MS: List<Long> = listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L)

    /**
     * 最多尝试次数（含首次）。
     *
     * 10 次 ⇒ 1+2+4+8+15+30×5 = **180 s**，正好三分钟：足够覆盖「走出电梯 / 转个身」
     * 这类瞬时断链，又不至于把整段行程变成不间断的扫描与连接。
     */
    const val MAX_ATTEMPTS: Int = 10

    /**
     * 第 [attempt] 次重试前的等待（**0 起**）。
     *
     * @param attempt 已失败次数；超过阶梯长度 ⇒ 一直用封顶值（30 s），不会越等越久到离谱。
     */
    fun backoffMs(attempt: Int): Long = BACKOFF_MS[attempt.coerceIn(0, BACKOFF_MS.lastIndex)]

    /**
     * 还要不要继续重试。
     *
     * @param attempt 已失败次数（0 = 还没试过）。
     */
    fun shouldRetry(attempt: Int, maxAttempts: Int = MAX_ATTEMPTS): Boolean =
        attempt < maxAttempts
}
