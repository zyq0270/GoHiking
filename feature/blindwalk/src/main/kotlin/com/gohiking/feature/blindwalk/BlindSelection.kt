package com.gohiking.feature.blindwalk

import com.gohiking.core.model.BlindMoveMode

/**
 * 本次盲步在入口对话框里的选择（距离档位 + 运动方式）。
 *
 * 「再走一个」（F-BLIND-27 接线契约）应当沿用本次选择，而不是回落到
 * `settings.blindDefaultDistanceM` / `settings.blindDefaultMode` —— 后者是设置里的全局默认值，
 * 用户在对话框里临时选的档位/方式会丢失。
 *
 * 由 [BlindWalkViewModel] 暴露 `currentSelection` 给 app 层（接线层）读取：
 * `selection.tier.rangeM` 与 `selection.mode` 即下一次生成目标应使用的参数。
 */
data class BlindSelection(
    val tier: BlindDistanceTier,
    val mode: BlindMoveMode,
)
