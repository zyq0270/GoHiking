package com.gohiking.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.common.format.DisplayUnitProvider
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.data.repository.TripRepository
import com.gohiking.core.datastore.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

data class ProfileUiState(
    val nickname: String = "",
    val tripCount: Int = 0,
    val totalDistanceText: String = "",
    val totalAscentText: String? = null,
    val totalDurationText: String = "",
    val loading: Boolean = true,
    val loadFailed: Boolean = false,
    val nicknameSaving: Boolean = false,
    val nicknameSaveFailed: Boolean = false,
)

class ProfileViewModel(
    private val settingsRepository: SettingsRepository,
    private val tripRepository: TripRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(ProfileUiState())
    val state: StateFlow<ProfileUiState> = _state.asStateFlow()
    private var loadJob: Job? = null

    init {
        observeProfile()
    }

    private fun observeProfile() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, loadFailed = false) }
            try {
                combine(
                    settingsRepository.settings.map { it.profileNickname },
                    tripRepository.observeSummary(),
                    DisplayUnitProvider.unitsFlow,
                ) { nickname, summary, _ ->
                    nickname to summary
                }.collect { (nickname, summary) ->
                    _state.update {
                        it.copy(
                            nickname = nickname,
                            tripCount = summary.c,
                            totalDistanceText = Formatters.distanceText(summary.d),
                            totalAscentText = Formatters.metersText(summary.a),
                            totalDurationText = Formatters.durationText(summary.t),
                            loading = false,
                            loadFailed = false,
                        )
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                Timber.w(t, "读取个人资料失败")
                _state.update { it.copy(loading = false, loadFailed = true) }
            }
        }
    }

    fun retryLoad() {
        observeProfile()
    }

    suspend fun setNickname(value: String): Boolean {
        _state.update { it.copy(nicknameSaving = true, nicknameSaveFailed = false) }
        return try {
            settingsRepository.setProfileNickname(value)
            _state.update { it.copy(nicknameSaving = false) }
            true
        } catch (c: CancellationException) {
            _state.update { it.copy(nicknameSaving = false) }
            throw c
        } catch (t: Throwable) {
            Timber.w(t, "保存昵称失败")
            _state.update { it.copy(nicknameSaving = false, nicknameSaveFailed = true) }
            false
        }
    }
}
