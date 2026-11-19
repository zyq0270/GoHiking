package com.gohiking.core.data.arbitration

import com.gohiking.core.wearable.arbitration.SampleSource
import com.gohiking.core.wearable.arbitration.dataSourceRefOf
import com.gohiking.core.wearable.arbitration.deviceChannel
import com.gohiking.core.wearable.arbitration.toMetricClass
import com.gohiking.core.wearable.arbitration.toSampleSource
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID

/**
 * **样本的来源**（数据层**入口统一补**；PRD `F-WEAR-34`「界面要能显示数据来源」/ `F-WEAR-25`）。
 *
 * ## ⚠⚠ 为什么要在**数据层**补（2026-11-19 真机实测：派生量的来源行**整行消失**）
 *
 * - **驱动层故意不写来源**：华为驱动的 `HuaweiSession.sample()` 明确「**来源留空 / 未标注**
 *   ⇒ 来源列由**数据层**补（它认得当前绑定的设备）⇒ **这里不编**来源」
 *   ⇒ 交上来的每条样本都是 `sourceId = "unknown"` / `sourceName = null`（**5 个指标全都这样**）；
 * - ⚠⚠ 以前**只有「落库」那条路**补了来源 ⇒ **内存里的样本**（历史缓冲 / 样本流）拿到的
 *   仍是「无来源」的样本
 *   ⇒ 健康页取「该天最后一条样本」的来源时，取到的正是**本次会话的实时缓冲行** ⇒ 来源为空
 *   ⇒ ⇒ **派生量（步数 / 活动距离 / 活动卡路里）的来源行整行消失**（所有者真机截图 2026-11-19）；
 *   ⚠ 心率 / 血氧 / 电量只是靠**实时快照**兜底才显示出来源（**不是**跟着那天的行走）⇒ 同样不同源；
 * - ⇒ ⇒ 在**入口**补一次（[withSource]），**回填**给缓冲 / 样本流 / 落库 / 快照
 *   ⇒ 同一批行**处处都带来源** ⇒ 界面不必再各自想办法补。
 *
 * ## ⇒ 口径（三条，顺序固定）
 *
 * 1. **样本自带来源**（手机传感器链 / 别的驱动写了来源）⇒ **原样保留**
 *    （⇒ 与落库 / 分组统计里的来源**逐字相同**）；
 * 2. **样本没有来源** ⇒ 回退到**设备登记**（当前绑定的那台设备）⇒ 通道按**能力**取
 *    （`KIND|vendorId|deviceId|channel` ⇒ 同一台设备的**心率与步数是两个源**）；
 * 3. **连设备都没有** ⇒ `sourceId = "unknown"` / `sourceName = null`
 *    ⇒ **绝不编一个假来源**（PRD `F-WEAR-34`）。
 *
 * ⚠ 显示名是**写样本那一刻的快照** ⇒ 解绑 / 改名**不影响已写入的数据**（`F-WEAR-19`）。
 *
 * @param sample 驱动送上来的样本（⚠ 驱动层一般**不带来源**）。
 * @param vendorId 厂商标识；null / 空白 ⇒ 没有绑定设备 ⇒ **不编来源**。
 * @param deviceId 设备稳定 id（**不是 MAC** ⇒ 不违反 `F-WEAR-18`）。
 * @param displayName 设备自述名（**快照**；原样显示，不翻译）。
 */
fun resolveSampleSource(
    sample: HealthSample,
    vendorId: String?,
    deviceId: String?,
    displayName: String?,
): SampleSource {
    // ⚠ **优先用样本自带的 wire 串** ⇒ 与落库 / 分组统计里的来源**逐字相同**
    //   （界面显示的来源与记录详情统计里的来源对得上）。
    dataSourceRefOf(sample.sourceId, sample.sourceName)?.let { return it.toSampleSource() }
    // ⚠ 老驱动还没写来源 ⇒ 回退到**设备登记**（设备名 / 稳定 id）⇒ **绝不编一个假来源**
    if (vendorId.isNullOrBlank() || deviceId.isNullOrBlank()) {
        return SampleSource(sourceId = UNKNOWN_SOURCE_ID, sourceName = null)
    }
    return deviceHealthSource(
        vendorId = vendorId,
        deviceId = deviceId,
        displayName = displayName,
        channel = sample.capability.toMetricClass()?.deviceChannel,
    ).toSampleSource()
}

/**
 * 把来源**回填**进样本（数据层入口统一补来源；见 [resolveSampleSource]）。
 *
 * - ⚠ **幂等**：样本自带来源（且补出来的是同一个）⇒ **原样返回**（不复制对象）；
 * - ⚠ **认不出来源**（没有绑定设备）⇒ 落回 `sourceId = "unknown"` / `sourceName = null`
 *   ⇒ 与驱动交上来时**一模一样**（**绝不编一个假来源**）。
 *
 * @return 带上来源的样本（来源与 [source] 逐字相同）。
 */
fun HealthSample.withSource(source: SampleSource): HealthSample =
    if (source.sourceId == sourceId && source.sourceName == sourceName) {
        this
    } else {
        copy(sourceId = source.sourceId, sourceName = source.sourceName)
    }
