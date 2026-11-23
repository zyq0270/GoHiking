// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.common.format.DisplayUnitProvider
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.data.repository.TripRepository
import com.gohiking.core.datastore.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 个人信息页（P-21，DEV §5.2）。
 *
 * 内容三块（用户 2026-11-10 裁定）：
 * - 本机昵称（可编辑，仅存本机，**无账号体系**）；
 * - 累计统计（已完成次数 / 总里程 / 总爬升 / 总时长）——直接复用历史页的汇总查询
 *   `TripDao.observeSummary()`，**与 P-10 记录列表页同源同口径**（只统计 `FINISHED`）；
 * - 「设置」入口 → P-14。
 */
data class ProfileUiState(
    /** 本机昵称；空串 = 未设置（界面显示默认文案） */
    val nickname: String = "",
    /** 已完成记录条数（status = FINISHED，与 P-10 汇总同口径） */
    val tripCount: Int = 0,
    val totalDistanceText: String = "",
    /** 合计爬升文案；**null = 无可信数据**（UI 显示「—」，绝不渲染成 0 m）。 */
    val totalAscentText: String? = null,
    val totalDurationText: String = "",
)

class ProfileViewModel(
    private val settingsRepository: SettingsRepository,
    private val tripRepository: TripRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(ProfileUiState())
    val state: StateFlow<ProfileUiState> = _state.asStateFlow()

    init {
        // ⚠ D-45（2026-11-11 真机反馈：**保存昵称后界面毫无反应，重进页面还是「未设置」**）：
        // 此前本类把「昵称」「汇总」各收进一个**内部** MutableStateFlow，而两个收集器**只更新内部
        // flow、不刷新 `_state`**；`recompute()` 却只由 `unitsFlow` 触发 —— 于是：
        // ① 保存昵称 → DataStore **写成功** → settings 流发射 → 内部 flow 更新 → **_state 不变** → 界面毫无反应；
        // ② 重进页面 → init 里的 `recompute()` 跑在设置流发射**之前** → 又回到「未设置」；
        // ③ 汇总数字同理：初始化时序一 race 就停在 0（与历史列表页 N-07 同源的一类坑）。
        //
        // 现在直接把三个源 `combine` 起来：任一变化都**重新产出整个 state**，
        // 不存在「内部值更新了但界面没刷新」的中间态，也不再依赖发射顺序。
        viewModelScope.launch {
            combine(
                settingsRepository.settings.map { it.profileNickname },
                tripRepository.observeSummary(),
                DisplayUnitProvider.unitsFlow, // N-07：单位切换后统计文案必须重算
            ) { nickname, summary, _ ->
                ProfileUiState(
                    nickname = nickname,
                    tripCount = summary.c,
                    totalDistanceText = Formatters.distanceText(summary.d),
                    totalAscentText = Formatters.metersText(summary.a),
                    totalDurationText = Formatters.durationText(summary.t),
                )
            }.collect { _state.value = it }
        }
    }

    /** 改昵称（F-PROF-01）：写入本机 DataStore，界面即时生效 */
    fun setNickname(value: String): Unit {
        viewModelScope.launch {
            settingsRepository.setProfileNickname(value)
        }
    }
}
