package com.gohiking.feature.recording

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import kotlinx.coroutines.flow.collect

/**
 * 设备侧的**最新一条步数样本**（PRD `F-WEAR-33` / 所有者场景：「手机没随身带，但手表一直戴着」）。
 *
 * ## 为什么订阅**原始样本流**而不是读快照
 *
 * ⚠ `HealthSnapshot`（core:data 的 UI 契约）目前只有心率 / 血氧 / 电量三个字段，
 * **还没有步数** ⇒ 设备上报的步数只出现在 `HealthRepository.samples` 里。
 * ⇒ 这里取**最新一条 `HealthCapability.STEPS` 样本**（样本自带 `sourceId` / `sourceName`
 * ⇒ 设备侧步数的来源名就是设备自述名，如「JRing」/「HUAWEI WATCH GT 3 Pro」）。
 *
 * ⚠ **这是临时通道**：数据层把步数并进 `HealthSnapshot`（或把仲裁结果直接给 UI）之后，
 * 这里改成读那份契约即可（**一处**改动：`WearDeviceCard` 的设备侧条目）。
 *
 * ## 选源
 *
 * 设备步数与手机步数是**两个候选源** ⇒ 谁生效由仲裁决定（`MetricClass.STEPS` = 设备优先，
 * 可累加量 ⇒ 记录期锁定源）⇒ 界面显示**生效源**的值与来源，绝不固定显示手机步数。
 */
@Composable
fun rememberDeviceStepSample(health: HealthRepository?): HealthSample? {
    var sample by remember(health) { mutableStateOf<HealthSample?>(null) }
    LaunchedEffect(health) {
        health?.samples?.collect { s ->
            // 未上报（value = null）⇒ 不更新（绝不拿旧值冒充，PRD F-WEAR-11）
            if (s.capability == HealthCapability.STEPS && s.value != null) sample = s
        }
    }
    return sample
}
