package com.gohiking.core.data.arbitration

import com.gohiking.core.data.repository.AmbientPersistRound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * **常态落库的「轮次」合并器**（PRD `F-WEAR-44` ⑦）。
 *
 * ## 它解决什么
 *
 * 健康页的曲线**从数据库读历史** ⇒ 页面要显示的必须是「**已经落库**」的行；
 * 而落库发生在**连接就绪之后**（取数 → 聚合 → 写库）⇒
 * 「连接一就绪就重读」读到的**还是写库之前**的库 ⇒ 页面永远停在旧数据
 * ⇒ **库里明明有几百行、页面却空白**（2026-11-19 真机实测：库里 554 行、页面全空）。
 * ⇒ 需要一个「**这一轮取数已经落库了**」的信号 ⇒ 界面收到就重读一次。
 *
 * ⚠ **一轮取数会落下很多行**（多个指标 × 多个窗口；实测一次回拉 6 天 ⇒ 几百行）
 *   ⇒ 若「一行发一次信号」⇒ 界面要重读几百次库（每轮 7 条查询）⇒ 白跑、还把界面搅乱。
 * ⇒ 这里把「一次落库完成」**合并成一轮**：一轮里不管落了多少行，**只发一个信号**。
 *
 * ## ⚠ 什么时候算「一轮结束」
 *
 * - **静默窗口**（[quietPeriodMs]）：最后一次落库之后安静这么久 ⇒ 这一轮收口；
 * - **最长等待**（[maxRoundMs]）：一轮最多攒这么久 ⇒ 哪怕一直在落库也该收口
 *   （否则连续写库会把信号**饿死** ⇒ 界面永远不更新）。
 *
 * ⚠ 时钟与作用域**注入** ⇒ 可 JVM 单测（虚拟时间，见 `AmbientPersistCoalescerTest`）。
 *
 * @property quietPeriodMs **静默窗口**（毫秒）：最后一次落库之后等这么久才收口。
 * @property maxRoundMs 一轮的**最长等待**（毫秒）：防止连续落库把信号饿死。
 * @property scope 收口计时用的作用域（挂在仓库的进程级作用域下 ⇒ 随进程结束）。
 * @property nowMs 当前时刻（注入 ⇒ 单测可确定复现）。
 */
class AmbientPersistCoalescer(
    private val quietPeriodMs: Long = DEFAULT_QUIET_PERIOD_MS,
    private val maxRoundMs: Long = DEFAULT_MAX_ROUND_MS,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {

    /** 已收口的轮次（对外信号；**已去抖**：一轮只有一个）。 */
    private val _rounds = MutableSharedFlow<AmbientPersistRound>(extraBufferCapacity = 8)

    /** **一轮落库完成**的信号（收口时才发 ⇒ 不会一个指标触发一次）。 */
    val rounds: Flow<AmbientPersistRound> = _rounds.asSharedFlow()

    /**
     * 攒着的这一轮 + 待办的收口任务。
     *
     * ⚠ **加锁**：落库回调来自 `Dispatchers.IO` 的任意线程 ⇒ 并发写这一段状态。
     */
    private val lock = Any()
    private var pendingOpen = false
    private var pendingRows = 0
    private var pendingLastAtMs = 0L
    private var pendingOpenedAtMs = 0L
    private var flushJob: Job? = null

    /**
     * 记一次「**落库真正完成**」。
     *
     * ⚠ 必须在**写库完成之后**调用（不是取数开始时）⇒ 否则界面读在写库之前（PRD `F-WEAR-44` ⑦）。
     *
     * @param atMs 这次落库完成的时刻（epoch 毫秒）。
     * @param rows 这次落库的**行数**（≤ 0 ⇒ 什么都没写 ⇒ 不必惊动界面）。
     */
    fun onPersisted(atMs: Long, rows: Int) {
        if (rows <= 0) return
        synchronized(lock) {
            if (!pendingOpen) {
                pendingOpen = true
                pendingOpenedAtMs = atMs
                pendingRows = 0
            }
            pendingRows += rows
            pendingLastAtMs = atMs
            scheduleFlushLocked()
        }
    }

    /**
     * 安排收口：静默窗口到了（或这一轮已经等够 [maxRoundMs]）⇒ 把这一轮发出去。
     *
     * ⚠ 每次落库都**重新安排** ⇒ 计时器永远从「最后一次落库」起算 ⇒ 一轮里的多次落库
     *   **合并成一次**（这正是「一轮取数可能落多个指标 ⇒ 别每个指标触发一次重读」）。
     *
     * ⚠ **调用方必须持有 [lock]**（`flushJob` 也在锁内维护）。
     */
    private fun scheduleFlushLocked() {
        flushJob?.cancel()
        flushJob = scope.launch {
            val wait = synchronized(lock) {
                if (!pendingOpen) {
                    return@launch
                }
                val elapsed = nowMs() - pendingOpenedAtMs
                // ⚠ **最长等待**封顶：连续落库时也不能把这一轮无限拖下去
                minOf(quietPeriodMs, maxOf(0L, maxRoundMs - elapsed))
            }
            delay(wait)
            val round = synchronized(lock) { takePendingLocked() }
            if (round != null) _rounds.emit(round)
        }
    }

    /** 取出并清空当前待发的一轮（**加锁内**调用）。 */
    private fun takePendingLocked(): AmbientPersistRound? {
        if (!pendingOpen) return null
        pendingOpen = false
        val rows = pendingRows
        pendingRows = 0
        // ⚠ 一行都没写 ⇒ 不算一轮（界面没必要为「什么都没变」重读一次库）
        if (rows <= 0) return null
        return AmbientPersistRound(completedAtMs = pendingLastAtMs, rows = rows)
    }

    private companion object {
        /**
         * **静默窗口**（毫秒）= 500。
         *
         * ⚠ 取 500 ms 的理由：一轮取数的落库是**一阵**（几百行 ⇒ 几百次 insert），
         *   500 ms 足够把这一阵**并成一轮**，又短到用户几乎察觉不到延迟。
         */
        const val DEFAULT_QUIET_PERIOD_MS = 500L

        /**
         * 一轮的**最长等待**（毫秒）= 5 s。
         *
         * ⚠ 兜底：若落库一直不停（异常情况下）⇒ 静默窗口永远等不到
         *   ⇒ 信号被饿死 ⇒ 界面永远不更新 ⇒ 这里给一个硬上限。
         */
        const val DEFAULT_MAX_ROUND_MS = 5_000L
    }
}
