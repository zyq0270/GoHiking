package com.gohiking.feature.health

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn

/**
 * 健康页（P-25 / `F-WEAR-36`）的界面状态。
 *
 * ⚠ 这里**只放原始数据**（连接状态 / 快照 / 最新样本），不放拼好的 `List<WearMetricEntry>`：
 * 指标名 / 单位 / 来源名都要用 `stringResource` 取，而 ViewModel 拿不到资源；
 * 一旦把已格式化的文案缓存在 ViewModel 里，切换语言（Activity 重建但 ViewModel 存活）就会停在旧语言
 * —— 记录页 N-07 已经踩过这个坑。⇒ 组装留在 Compose 侧调 [buildWearMetricEntries]（纯函数、可单测）。
 *
 * @property connection 连接状态（决定设备侧的数值是否可信，PRD §9.0.4）。
 * @property snapshot 实时指标快照（心率 / 血氧 / 电量 + 各自来源）。
 * @property latestSamples 每个能力**最新一条**样本（步数等不在快照里的指标靠它）。
 * @property history 每个能力的**历史序列**（画曲线用；所有者 2026-11-19 指示
 *   「各个指标中都应该画图展示历史数据」）。
 * @property lastSampleAtMs 最近一条样本的接收时刻（epoch 毫秒）；null = 本次进入页面后还没收到样本。
 */
data class HealthUiState(
    val connection: HealthConnection = HealthConnection(DeviceConnectionState.IDLE),
    val snapshot: HealthSnapshot = HealthSnapshot(),
    val latestSamples: Map<HealthCapability, HealthSample> = emptyMap(),
    val history: Map<HealthCapability, List<HealthSample>> = emptyMap(),
    val lastSampleAtMs: Long? = null,
)

/**
 * 健康页 ViewModel：只做「把 [HealthRepository] 的三路数据收敛成一份界面状态」。
 *
 * ## 为什么是一份 [StateFlow] 而不是三个
 *
 * 指标条目同时依赖「连接状态 + 快照 + 样本」——三路分开读，界面会出现
 * 「状态已经是 READY、值还是上一帧的 null」这类中间态闪烁；`combine` 之后一次性更新。
 *
 * ## ⚠ 样本流是 `SharedFlow(replay = 0)`（可接受的空窗）
 *
 * [HealthRepository.samples] 是**热流且不重放**：本页进入之前发生的样本收不到。
 * 步数因此要等页面进入后的**下一条**样本才出现（空窗期显示「无数据」，不是显示旧值）。
 * 这是数据层既定契约（fixture 给界面看的聚合值在 [HealthRepository.snapshot] 里，
 * 而 snapshot 不含步数），⇒ 宁可短暂「无数据」，也不自己造一个步数缓存。
 *
 * ## 为什么用 `WhileSubscribed`
 *
 * 页面切走（底部 Tab 切到别处）后不再收集样本流：样本是「记录 / 采集」链路的副产物，
 * 健康页只是**观察者**，没有理由让它在后台一直持有订阅。
 */
class HealthViewModel(
    private val repo: HealthRepository,
) : ViewModel() {

    /**
     * 每个能力的最新一条**带数值**的样本。
     *
     * - 丢弃 `value == null` 的样本：null = 设备没上报（≠ 0），收进来只会让「最新一条」变成空值；
     * - 用 `runningFold` 而不是 `scan`：类型稳定在 `Map`，UI 侧不用再判空。
     */
    private val latestSamples: StateFlow<Map<HealthCapability, HealthSample>> =
        repo.samples
            .runningFold(emptyMap<HealthCapability, HealthSample>()) { acc, sample ->
                if (sample.value == null) acc else acc + (sample.capability to sample)
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = emptyMap(),
            )

    /**
     * 界面状态：连接 + 快照 + 最新样本 + **历史序列**，四路合成一帧（避免中间态闪烁）。
     *
     * ⚠ [repo.history] 是**数据层的历史缓冲**（不是本页自己攒的）——
     * 因为华为这类**按需查询**设备是在**连接建立时**一次性把历史分钟块拉回来的
     * ⇒ 那批数据落在「页面还没打开」的时候 ⇒ 本页自己攒（订阅 `samples` 热流）**攒不到**。
     */
    val state: StateFlow<HealthUiState> =
        combine(repo.connection, repo.snapshot, latestSamples, repo.history) { connection, snapshot, samples, history ->
            HealthUiState(
                connection = connection,
                snapshot = snapshot,
                latestSamples = samples,
                history = history,
                lastSampleAtMs = samples.values.maxOfOrNull { it.receivedAtMs },
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = HealthUiState(),
        )

    private companion object {
        /**
         * 订阅停止后的保留窗口：底部 Tab 来回切（进出组合）时不重新挂流、也不丢已收敛的步数。
         * 5 s 是 Compose 侧 `WhileSubscribed` 的常规留白，短于它视作「同一次停留」。
         */
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
