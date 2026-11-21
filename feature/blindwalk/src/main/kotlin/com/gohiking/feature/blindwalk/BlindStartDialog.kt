// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.blindwalk

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.gohiking.core.common.result.GhError
import com.gohiking.core.common.result.GhResult
import com.gohiking.core.location.LocationFix
import com.gohiking.core.map.blind.BlindDestinationGenerator
import com.gohiking.core.map.blind.BlindTargetResolver
import com.gohiking.core.model.BlindMoveMode
import com.gohiking.core.model.BlindTarget
import com.gohiking.core.resources.R as CoreR
import java.time.LocalDate
import kotlinx.coroutines.launch

/**
 * 盲步距离档位（盲步设计文档 §5.1.1）。
 *
 * 故意是**区间**而非固定值：固定距离会让用户在多次盲步中感到重复。
 */
enum class BlindDistanceTier(val rangeM: IntRange) {
    /** 短途 500–1200 m（试玩、腿脚不便、雨天） */
    SHORT(500..1200),

    /** 中途 1200–3000 m（日常散步，默认） */
    MEDIUM(1200..3000),

    /** 长途 3000–6000 m（半日探索） */
    LONG(3000..6000),
    ;

    val labelRes: Int
        get() = when (this) {
            SHORT -> CoreR.string.blind_distance_short
            MEDIUM -> CoreR.string.blind_distance_medium
            LONG -> CoreR.string.blind_distance_long
        }

    companion object {
        /**
         * 由默认距离设置推出默认档位（§6.5「距离档位」默认值）。
         * 设置值落在某个区间内就用该档；落在所有区间之外（合法范围 300–5000
         * 比档位区间更宽）时取**距离最近**的档位。
         */
        fun ofDistance(distanceM: Int): BlindDistanceTier {
            val d = distanceM.coerceAtLeast(0)
            return entries.firstOrNull { d >= it.rangeM.first && d <= it.rangeM.last }
                ?: entries.minByOrNull { tier ->
                    val r = tier.rangeM
                    when {
                        d < r.first -> r.first - d
                        d > r.last -> d - r.last
                        else -> 0
                    }
                } ?: MEDIUM
        }
    }
}

/** 对话框阶段 */
private enum class BlindStartPhase { IDLE, LOCATING, GENERATING, FAILED }

/**
 * 盲步入口对话框（盲步设计文档 §6.5）。
 *
 * 选项只有「距离档位」与「运动方式」，选完**直接进入行走页**，不经过中间页 ——
 * 少一次点击是这类轻玩法的重要体验。
 *
 * 目标生成由 [BlindDestinationGenerator] 完成（圆环采样 + 高德步行路径规划可达性校验
 * + POI 兜底）。失败时给出可读原因，不空转（§8.2「无网络」集成项）。
 *
 * @param resolveCurrentLocation 取当前位置。由调用方（首页地图）提供 —— 定位源的
 *   启停生命周期归它管，本对话框不直接操作 `LocationProvider`。
 * @param seedIndex 同一天同一街区内的第几次盲步（0 起）。「再走一个」时 +1 → 目标不同。
 */
@Composable
fun BlindStartDialog(
    generator: BlindDestinationGenerator,
    defaultDistanceM: Int,
    defaultMode: BlindMoveMode,
    resolveCurrentLocation: suspend () -> LocationFix?,
    seedIndex: Int,
    onStart: (BlindTarget) -> Unit,
    onDismiss: () -> Unit,
    /** 把本次对话框的档位/方式回传（F-BLIND-27 接线契约）；默认空实现，向后兼容 */
    onSelection: (BlindSelection) -> Unit = {},
): Unit {
    val scope = rememberCoroutineScope()
    var tier by remember { mutableStateOf(BlindDistanceTier.ofDistance(defaultDistanceM)) }
    var mode by remember { mutableStateOf(defaultMode) }
    var phase by remember { mutableStateOf(BlindStartPhase.IDLE) }
    var failureMessage by remember { mutableStateOf<String?>(null) }

    fun launch(): Unit {
        if (phase == BlindStartPhase.LOCATING || phase == BlindStartPhase.GENERATING) return
        phase = BlindStartPhase.LOCATING
        failureMessage = null
        scope.launch {
            val fix = try {
                resolveCurrentLocation()
            } catch (t: Throwable) {
                null
            }
            if (fix == null) {
                failureMessage = "location"
                phase = BlindStartPhase.FAILED
                return@launch
            }
            phase = BlindStartPhase.GENERATING
            val epochDay = LocalDate.now().toEpochDay()
            val seed = BlindTargetResolver.dailySeed(fix.lat, fix.lng, epochDay, seedIndex)
            val result = try {
                generator.generate(
                    originLat = fix.lat,
                    originLng = fix.lng,
                    distanceRangeM = tier.rangeM,
                    mode = mode,
                    seed = seed,
                )
            } catch (t: Throwable) {
                // 中性 code（与 core:map 的 ERR_BLIND_NO_DESTINATION 同口径）；中文硬编码一律不进 GhError
                GhResult.Err(GhError.Network("blind_generate_failed"))
            }
            when (result) {
                is GhResult.Ok -> {
                    // 先回传本次真实选择，供 app 层「再走一个」沿用（而非回落设置默认值）
                    onSelection(BlindSelection(tier, mode))
                    phase = BlindStartPhase.IDLE
                    onStart(result.value)
                }
                is GhResult.Err -> {
                    failureMessage = "generate"
                    phase = BlindStartPhase.FAILED
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (phase == BlindStartPhase.IDLE || phase == BlindStartPhase.FAILED) onDismiss() },
        title = { Text(stringResource(CoreR.string.blind_entry)) },
        text = {
            Column {
                Text(
                    text = stringResource(CoreR.string.blind_entry_desc),
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(CoreR.string.blind_distance_tier),
                    style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BlindDistanceTier.entries.forEach { t ->
                        FilterChip(
                            selected = t == tier,
                            onClick = { tier = t },
                            enabled = phase == BlindStartPhase.IDLE || phase == BlindStartPhase.FAILED,
                            label = { Text(stringResource(t.labelRes)) },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(CoreR.string.blind_move_mode),
                    style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BlindMoveMode.entries.forEach { m ->
                        FilterChip(
                            selected = m == mode,
                            onClick = { mode = m },
                            enabled = phase == BlindStartPhase.IDLE || phase == BlindStartPhase.FAILED,
                            label = {
                                Text(
                                    stringResource(
                                        when (m) {
                                            BlindMoveMode.WALK -> CoreR.string.blind_mode_walk
                                            BlindMoveMode.BIKE -> CoreR.string.blind_mode_bike
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }
                if (phase == BlindStartPhase.LOCATING || phase == BlindStartPhase.GENERATING) {
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(CoreR.string.blind_generating),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (phase == BlindStartPhase.FAILED) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(
                            when (failureMessage) {
                                "location" -> CoreR.string.blind_location_failed
                                else -> CoreR.string.blind_generate_failed
                            },
                        ),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { launch() },
                enabled = phase == BlindStartPhase.IDLE || phase == BlindStartPhase.FAILED,
            ) {
                Text(
                    stringResource(
                        if (phase == BlindStartPhase.FAILED) {
                            CoreR.string.common_action_retry
                        } else {
                            CoreR.string.common_action_confirm
                        },
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = { onDismiss() },
                enabled = phase == BlindStartPhase.IDLE || phase == BlindStartPhase.FAILED,
            ) {
                Text(stringResource(CoreR.string.common_action_cancel))
            }
        },
    )
}
