package com.gohiking.core.data.arbitration

import com.gohiking.core.wearable.arbitration.ArbitrationRule
import com.gohiking.core.wearable.arbitration.EffectiveArbitrationConfig
import com.gohiking.core.wearable.arbitration.MetricClass

/**
 * **常态链的仲裁规则**（= 设置里的生效配置 ⇒ 常态链实际用的规则）。
 *
 * ## ⚠ 它只做**一处**调整：**步数不冻结源**
 *
 * ⚠ 缺省规则表里「步数」是 `freezeOnFirstValid = true`（**记录期**语义：
 *   一场行程锁一个源，中途换源会让累计值跳变 ⇒ 累计值不可解释）。
 *   常态链**不能照抄**这一条，两个理由：
 *
 * 1. ⚠ **冻结会把源锁死在「第一个报数的人」身上** —— 手机计步器**建链即报**
 *    （`TYPE_STEP_COUNTER` 注册监听后系统立刻回一个当前值）⇒ 锁住手机 ⇒
 *    **手表永远轮不上** ⇒ 缺省行为被改掉（本来是「设备 > 手机」）✗；
 * 2. ⚠ **冻结会让融合永远不发生** —— 引擎的冻结分支（`frozenOutcome`）只看冻结源、
 *    **不参与融合** ⇒ 用户在设置里选了「多源融合」却**看不到汇总值**（界面在骗人）✗。
 *
 * ⇒ 常态链的步数**不冻结** ⇒ 切源交给「类别偏好 + 掉线判定」决定
 *   （缺省「设备优先」⇒ 手表在位时永远是它赢 ⇒ **用户看不出任何差别**）✓。
 *
 * ⚠ **累计值跳变的顾虑由聚合层兜住**：窗口聚合器按 **(指标 × 来源)** 分桶
 *   ⇒ 换源 = **换一条曲线**，不是把一条曲线从中间接歪 ⇒ 不需要靠冻结来防。
 *
 * ## ⚠ 其余指标**一条都不动**
 *
 * ⚠ 常态链**只有步数**接了仲裁（手机侧只有计步链是「常态可用」的候选源）⇒
 *   其余指标（心率 / 血氧 / 气压 …）维持原样落库 ⇒ **行为不变**。
 *
 * 纯函数（零 Android 依赖）⇒ 可 JVM 单测。
 *
 * @param config 设置解析出来的**生效配置**（`AMBIENT` 场景套）。
 */
fun ambientArbitrationRules(
    config: EffectiveArbitrationConfig,
): Map<MetricClass, ArbitrationRule> =
    config.rules.mapValues { (metric, rule) ->
        if (metric == MetricClass.STEPS) {
            rule.copy(freezeOnFirstValid = false)
        } else {
            rule
        }
    }
