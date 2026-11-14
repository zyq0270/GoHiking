package com.gohiking.core.location.device

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow

/**
 * 设备状态快照（纯本地采集，**不新增权限**：`ACCESS_NETWORK_STATE` 已在 manifest 声明）。
 *
 * 供记录页 / 盲步页做实时诊断展示（无网络、低电量、无定位、电池优化白名单等）。
 * 文案一律由 UI 层走 `CoreR.string.*`，本层只给布尔与数值，不含任何展示文案。
 *
 * 约定：`batteryPct == -1`（`DeviceStatus.UNKNOWN_BATTERY_PCT`）表示电量读取失败/未知，
 * UI 应据此显示「—」而非编造数值；`DeviceStatus.isLowBattery` 对未知值恒返回 false，避免误告警。
 */
data class DeviceSnapshot(
    val networkAvailable: Boolean,
    val batteryPct: Int,
    val isLowBattery: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val lastFixAtMs: Long?,
    val noFix: Boolean,
)

/**
 * 纯本地设备状态源。无状态、无需实例化，故用 `object`；不引入 Hilt 单例。
 *
 * 所有系统服务调用都用 `runCatching` 兜底：国产 ROM / 测试环境 / 权限被撤销时
 * 返回安全默认值（网络不可用、电量未知、未忽略电池优化），绝不抛异常打断 UI。
 */
object DeviceStatus {

    /** 低电量阈值（含）：≤20% 且未充电时告警 */
    const val LOW_BATTERY_THRESHOLD_PCT = 20

    /** 电量读取失败时的安全默认值（不误报低电量，UI 显示「—」） */
    const val UNKNOWN_BATTERY_PCT = -1

    const val STALE_FIX_THRESHOLD_MS = 15_000L
    const val TICK_INTERVAL_MS = 5_000L

    /**
     * 低电量判定：仅「未充电」且电量落在 0..[LOW_BATTERY_THRESHOLD_PCT] 时为真。
     * 充电中（即便 1%）不告警；未知(-1)/越界(>100) 电量值不误报。
     */
    fun isLowBattery(pct: Int, charging: Boolean): Boolean =
        !charging && pct in 0..LOW_BATTERY_THRESHOLD_PCT

    /**
     * 无有效定位，或定位超过阈值未刷新。
     * - `lastFixAtMs == null`（从未出点）恒为 true；
     * - 恰好等于阈值不算 stale（未「超过」）；
     * - `lastFixAtMs` 在未来（设备时钟回拨）时差值为负，不误报 stale；
     * - 阈值取 `coerceAtLeast(0)`，防异常入参。
     */
    fun hasStaleFix(
        lastFixAtMs: Long?,
        nowMs: Long,
        thresholdMs: Long = STALE_FIX_THRESHOLD_MS,
    ): Boolean {
        if (lastFixAtMs == null) return true
        val threshold = thresholdMs.coerceAtLeast(0L)
        return nowMs - lastFixAtMs > threshold
    }

    /**
     * 把各来源原始值组装成快照（纯函数）。
     * 采集失败时调用方传入安全默认值，本函数负责派生 [DeviceSnapshot.isLowBattery] 与
     * [DeviceSnapshot.noFix]，便于 JVM 单测覆盖「无网络 / 异常兜底」而无需 Android Context。
     */
    fun aggregate(
        networkAvailable: Boolean,
        batteryPct: Int,
        charging: Boolean,
        ignoringBatteryOptimizations: Boolean,
        lastFixAtMs: Long?,
        nowMs: Long,
    ): DeviceSnapshot = DeviceSnapshot(
        networkAvailable = networkAvailable,
        batteryPct = batteryPct,
        isLowBattery = isLowBattery(batteryPct, charging),
        ignoringBatteryOptimizations = ignoringBatteryOptimizations,
        lastFixAtMs = lastFixAtMs,
        noFix = hasStaleFix(lastFixAtMs, nowMs),
    )

    /**
     * 采集一次设备状态。每项系统服务都单独 `runCatching`，互不影响：
     * - ConnectivityManager：无 `NET_CAPABILITY_INTERNET` 或服务不可用 → false；
     * - BatteryManager：电量百分比 + 是否充电，读取失败 → 未知(-1) / 未充电；
     * - PowerManager：是否忽略电池优化，查询失败 → false。
     *
     * [nowMs] 可注入，便于单测；默认取墙钟时间，与 [hasStaleFix] 同一时钟。
     */
    fun snapshot(
        context: Context,
        lastFixAtMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
    ): DeviceSnapshot {
        val networkAvailable = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }.getOrDefault(false)

        val batteryPct = runCatching {
            val pct = context.getSystemService(BatteryManager::class.java)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                ?: UNKNOWN_BATTERY_PCT
            if (pct in 0..100) pct else UNKNOWN_BATTERY_PCT
        }.getOrDefault(UNKNOWN_BATTERY_PCT)

        val charging = runCatching {
            context.getSystemService(BatteryManager::class.java)?.isCharging == true
        }.getOrDefault(false)

        val ignoringBatteryOptimizations = runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)

        return aggregate(
            networkAvailable = networkAvailable,
            batteryPct = batteryPct,
            charging = charging,
            ignoringBatteryOptimizations = ignoringBatteryOptimizations,
            lastFixAtMs = lastFixAtMs,
            nowMs = nowMs,
        )
    }

    /**
     * UI 实时刷新：每 [TICK_INTERVAL_MS] 定时 tick 一次，并与 [lastFixFlow] 的最新值
     * `combine` 后重新采集，保证「新 fix」与「5s 定时」都能刷新快照。
     *
     * tick 由 cold `flow {}` 构建，`combine` 同样是 cold —— **无订阅时不启动任何协程或
     * 定时器，不空转**；取消订阅后 `delay` 被取消，循环自动退出。
     *
     * [lastFixFlow] 建议传 `StateFlow`（如 `LocationProvider.lastFixAtMs`），保证首个 tick
     * 能立即拿到初值并产出首帧。
     */
    fun observe(context: Context, lastFixFlow: Flow<Long?>): Flow<DeviceSnapshot> {
        val ticks = flow {
            while (true) {
                emit(Unit)
                delay(TICK_INTERVAL_MS)
            }
        }
        return combine(ticks, lastFixFlow) { _, lastFixAtMs ->
            snapshot(context, lastFixAtMs)
        }
    }
}
