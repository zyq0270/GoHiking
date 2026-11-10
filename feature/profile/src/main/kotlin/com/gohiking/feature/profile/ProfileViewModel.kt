package com.gohiking.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.common.format.DisplayUnitProvider
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.data.repository.TripRepository
import com.gohiking.core.database.entity.TripSummaryRow
import com.gohiking.core.datastore.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
    val totalAscentText: String = "",
    val totalDurationText: String = "",
)

class ProfileViewModel(
    private val settingsRepository: SettingsRepository,
    private val tripRepository: TripRepository,
) : ViewModel() {

    private val nickname = MutableStateFlow("")
    private val summary = MutableStateFlow<TripSummaryRow?>(null)
    private val _state = MutableStateFlow(ProfileUiState())
    val state: StateFlow<ProfileUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { s -> nickname.value = s.profileNickname }
        }
        viewModelScope.launch {
            tripRepository.observeSummary().collect { summary.value = it }
        }
        // N-07 同一口径：单位设置变更后重新格式化（否则切了 km/mi 数字不变）
        viewModelScope.launch {
            DisplayUnitProvider.unitsFlow.collect { recompute() }
        }
        recompute()
    }

    /** 改昵称（F-PROF-01）：写入本机 DataStore，界面即时生效 */
    fun setNickname(value: String) {
        viewModelScope.launch {
            settingsRepository.setProfileNickname(value)
        }
    }

    private fun recompute() {
        val s = summary.value
        _state.update {
            it.copy(
                nickname = nickname.value,
                tripCount = s?.c ?: 0,
                totalDistanceText = Formatters.distanceText(s?.d ?: 0.0),
                totalAscentText = Formatters.metersText(s?.a ?: 0.0),
                totalDurationText = Formatters.durationText(s?.t ?: 0L),
            )
        }
    }
}
