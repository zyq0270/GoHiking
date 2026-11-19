package com.gohiking.feature.health

import com.gohiking.core.wearable.domain.HealthSample

/**
 * **「窗口行」与「原始行」的判定口径**（健康页的**唯一一份**；PRD `F-WEAR-42` / `F-WEAR-44` ⑨）。
 *
 * ## 库里到底有**两种行**（2026-11-19 真机实测）
 *
 * | 行 | 窗口列 | 值是什么 | 用途 |
 * |---|---|---|---|
 * | **窗口行**（聚合行） | `windowStartMs` / `windowEndMs` / `sampleCount` **非空** | **窗口增量**（可累加量）/ 窗口均值（率值类） | 界面与落库的**同一份口径** |
 * | **原始行**（老版本落下的） | 窗口列**为 NULL** | **会话累计值**（驱动层把表侧每分钟增量累加成累计） | 只作**历史回退** |
 *
 * ## ⚠⚠ 为什么这两种行**不能混算**（所有者 2026-11-19 真机验收反馈：「数值不对」）
 *
 * - 派生量（步数 / 活动距离 / 活动卡路里）在**原始行**里是**会话累计值**
 *   （驱动层 `HuaweiSession` 把表侧的每分钟增量累加成累计 ⇒ 每一行都在往上爬）；
 * - 派生量在**窗口行**里是**窗口增量**（`SUM_DELTA` 的增量之和 ⇒ 一行 = 这一段走了多少）。
 * ⇒ 把两者一起求和 ⇒ 「**累计值之和**」⇒ **完全错**
 *   （用户看到的「不是当天数据、像是把整库数据算进来了」）。
 * ⇒ ⇒ **当天合计只认窗口行**（见 `dayTotalOf`）；**曲线也只认窗口行**（见 `chartRowsOf`）。
 */

/**
 * 这一行是不是**落库的窗口行**（聚合行）。
 *
 * ⚠ 判定条件 = **窗口起止都在**且**窗口长度为正**
 *   ⇒ 与 [chartStepMsOf] 的统计口径**完全一致**（两处不会各算各的）。
 * ⚠ 窗口长度非正 = 坏数据 ⇒ **不算**窗口行
 *   （否则会算出一个 0 步长 ⇒ 整条曲线画不出来）。
 */
fun HealthSample.isWindowRow(): Boolean = windowLengthMs() != null

/**
 * 这一行的**窗口长度**（毫秒）；不是窗口行（窗口列缺失 / 长度非正）⇒ `null`。
 */
fun HealthSample.windowLengthMs(): Long? {
    val start = windowStartMs ?: return null
    val end = windowEndMs ?: return null
    val length = end - start
    return if (length > 0L) length else null
}

/** 这些样本里的**窗口行**（聚合行）。 */
fun windowRowsOf(samples: List<HealthSample>): List<HealthSample> =
    samples.filter { it.isWindowRow() }

/**
 * 这些样本里的**原始行**（窗口信息不完整的行 —— 老版本落下的原始样本）。
 *
 * ⚠ 落库只存窗口行之后（`F-WEAR-42`）⇒ 原始行**只可能来自旧库**
 *   ⇒ 它是**回退路径**，不是常规路径。
 */
fun rawRowsOf(samples: List<HealthSample>): List<HealthSample> =
    samples.filter { !it.isWindowRow() }
