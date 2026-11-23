// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.location.source

import com.gohiking.core.location.LocationFix
import com.gohiking.core.location.LocationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * 主备切换定位提供者（DEV D-08）：高德为主，Fused 为备。
 *
 * 切换规则（DEV §6.2）：
 * - 主源连续 30 秒无回调或主源报不可用错误 → 切备源，记录日志；
 * - 备源期间持续收集主源 fix，一旦主源恢复出点 → 切回主源、停备源；
 * - GMS 不可用 → 备源为 null，只记日志，继续用主源（国产 ROM 常态，不算错误）。
 *
 * 对上层完全透明：RecordingSession / 地图只看到统一的 [fixes] 流。
 */
class SwitchingLocationProvider(
    private val primary: AmapLocationSource,
    private val backup: FusedLocationSource?,
    private val scope: CoroutineScope,
) : LocationProvider {

    private val _fixes = MutableSharedFlow<LocationFix>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val fixes: Flow<LocationFix> = _fixes

    private val _dropped = MutableStateFlow(0)
    override val droppedCount: Int get() = _dropped.value

    private val _lastFixAtMs = MutableStateFlow<Long?>(null)

    /**
     * 最近一次**有效定位**时间（主源或备源任一出点即更新），供 UI 与
     * `DeviceStatus.observe` 判断「是否已出点 / 定位是否过期」。
     * 用墙钟 `System.currentTimeMillis()` 而非 `fix.timestampMs`：与 stale 判定的
     * nowMs、以及 watchdog 的 lastValidFixAtMs 保持同一时钟，避免 GPS 时钟偏差导致误判。
     */
    override val lastFixAtMs: StateFlow<Long?> = _lastFixAtMs.asStateFlow()

    @Volatile
    private var usingBackup = false

    /**
     * 最近一次收到**备源**定位的时刻（墙钟）。
     *
     * ⚠ 审查修复：原来切到备源后 watchdog 直接 `continue`（「一旦切到备源就再也不检查」）
     * ⇒ 备源自己也不出点时（GMS 可用但无 provider / 权限刚被收回）状态机**卡死**：
     * 既不回退也不报不可用，界面停在「等待定位」—— **比单源还糟**。
     * ⇒ 现在备源也受监控：超时 ⇒ 记日志 + 放弃备源、重新等主源。
     */
    @Volatile
    private var lastBackupFixAtMs: Long = 0L

    /**
     * 状态迁移的串行化（切源有两个入口：AMap 回调线程 + watchdog）。
     *
     * ⚠ 用普通对象锁而非 `Mutex`：[switchToBackup] 不是 `suspend` 函数。
     */
    private val switchLockGuard = Any()

    private var watchdogJob: Job? = null
    private var primaryCollectJob: Job? = null
    private var backupCollectJob: Job? = null

    override fun start(intervalMs: Long): Unit {
        primary.start(intervalMs)
        // N-06：主源报不可用错误（KEY 鉴权失败 7 / 缺权限 12 / 定位失败 14）时切备源。
        // 此前该回调全仓库零赋值点——DEV §6.2 的「主源报不可用错误 → 切备源」完全没接线，
        // 三条通路里只剩 watchdog 一条，而那一条也被错误回调刷新时钟给废掉了（见下）。
        // 回调来自 AMap 的 binder 线程，切源涉及 GMS 调用，这里切回协程执行。
        primary.onPrimaryUnavailable = {
            Timber.w("主源报不可用错误，准备切换备源")
            scope.launch { switchToBackup(intervalMs) }
        }
        backupCollectJob?.cancel()
        // S-01：原实现没有取消旧的 primaryCollectJob。一旦出现「未 stop 就再 start」，
        // 旧 collector 会永久存活并继续向 _fixes 发射，每个 fix 被转发两次（距离翻倍）。
        primaryCollectJob?.cancel()
        primaryCollectJob = scope.launch {
            primary.fixes.collect { fix ->
                // 主源只在 errorCode==0 时 emit，故每个 fix 都是有效定位。
                _lastFixAtMs.value = System.currentTimeMillis()
                if (!usingBackup) {
                    if (!_fixes.tryEmit(fix)) _dropped.update { it + 1 }
                } else {
                    // 主源恢复出点 → 切回（DEV §6.2「恢复后切回」）
                    Timber.i("主源恢复，切回高德定位")
                    usingBackup = false
                    backup?.stop()
                    if (!_fixes.tryEmit(fix)) _dropped.update { it + 1 }
                }
            }
        }
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            // N-41：watchdog 在新起的协程里跑，任何异常都会冒泡到无 CoroutineExceptionHandler
            // 的 ApplicationScope → 线程默认未捕获处理器 → 进程崩溃、记录中断。加兜底。
            try {
                while (true) {
                    delay(5_000)
                    val now = System.currentTimeMillis()
                    if (usingBackup) {
                        // ⚠ 审查修复：**备源也要受监控**（原实现这里直接 `continue`）。
                        //   备源若自己也不出点，就再没有任何东西能改变状态 ⇒ 卡在「等待定位」。
                        //   ⇒ 超时 ⇒ 放弃备源、回到「等主源」，并留下可诊断的日志。
                        val lastBackup = lastBackupFixAtMs
                        if (lastBackup == 0L || now - lastBackup > WATCHDOG_TIMEOUT_MS) {
                            Timber.w(
                                "Fused 备源 %d 秒无有效定位 ⇒ 回退为等待主源（主源是否恢复：%s）",
                                WATCHDOG_TIMEOUT_MS / 1000,
                                primary.lastValidFixAtMs != 0L,
                            )
                            usingBackup = false
                            backup?.stop()
                            lastBackupFixAtMs = 0L
                        }
                        continue
                    }
                    // N-06：判定的是「有没有**有效定位**」，不是「有没有回调」。
                    // 原实现读 lastCallbackAtMs，而它在判定错误码之前就被刷新——只要错误回调
                    // 的间隔 < 30s，watchdog 就永远判不出静默：主源持续失败却不切源、也不报错，
                    // 用户走完全程得到 0 点轨迹，且 droppedCount 仍是 0，无任何可诊断痕迹。
                    val last = primary.lastValidFixAtMs
                    val silent = last == 0L || now - last > WATCHDOG_TIMEOUT_MS
                    if (silent) switchToBackup(intervalMs)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                Timber.e(t, "定位 watchdog 异常，watchdog 退出")
            }
        }
    }

    /**
     * 切备源；主源保留待恢复（H-03：此前 stop 主源会让「恢复后切回」永远不可达）。
     *
     * ⚠ 审查修复：这个函数有**两个入口**（AMap 的 binder 线程回调 + watchdog 协程），
     *   原实现的 `if (usingBackup) return` 是 `@Volatile` 标志上的 **check-then-act**
     *   ⇒ 并发进入时两次都能通过检查、各自 `b.start()`；而且 `usingBackup = true`
     *   写在 `b.start()` **之后** ⇒ 中间窗口里主源 collector 仍按「非备源」转发 fix。
     * ⇒ 现在：**先置标志再启动**（抢占式，后到者立刻看到 true 并退出），启动失败则回滚；
     *    标志本身用 `compareAndSet` 语义（`synchronized` 保护）。
     */
    private fun switchToBackup(intervalMs: Long): Unit {
        val b = backup
        if (b == null) {
            Timber.w("高德定位不可用，但 GMS 不可用，继续等待主源")
            return
        }
        synchronized(switchLockGuard) {
            if (usingBackup) return
            // ⚠ 先占位：并发入口立刻看到 true 并退出（避免双份 start）
            usingBackup = true
        }
        try {
            b.start(intervalMs)
        } catch (t: Throwable) {
            // N-41：用户撤销定位权限、「仅此次」授权过期时会抛 SecurityException，
            // 不能让切源动作把整个 App 带崩。
            Timber.w(t, "切换 Fused 备源失败，继续使用主源")
            usingBackup = false // 回滚占位
            return
        }
        Timber.w("高德定位 30 秒无有效定位，切换 Fused 备源（主源保留待恢复）")
        lastBackupFixAtMs = 0L // 重新计「备源多久没出点」
        collectBackup()
    }

    private fun collectBackup(): Unit {
        if (backupCollectJob?.isActive == true) return
        val b = backup ?: return
        backupCollectJob = scope.launch {
            b.fixes.collect { fix ->
                // Fused 每个回调都带有效坐标，同样记为一次有效定位。
                _lastFixAtMs.value = System.currentTimeMillis()
                lastBackupFixAtMs = _lastFixAtMs.value ?: System.currentTimeMillis()
                if (usingBackup && !_fixes.tryEmit(fix)) _dropped.update { it + 1 }
            }
        }
    }

    override fun stop(): Unit {
        watchdogJob?.cancel()
        watchdogJob = null
        primaryCollectJob?.cancel()
        primaryCollectJob = null
        backupCollectJob?.cancel()
        backupCollectJob = null
        primary.onPrimaryUnavailable = null
        primary.stop()
        backup?.stop()
        usingBackup = false
        lastBackupFixAtMs = 0L
    }

    companion object {
        const val WATCHDOG_TIMEOUT_MS = 30_000L
    }
}
