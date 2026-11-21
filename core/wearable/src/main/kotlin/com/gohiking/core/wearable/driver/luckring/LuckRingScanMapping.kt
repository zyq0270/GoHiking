package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.domain.ScannedEndpoint
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * **LuckRing 扫描候选 ⇒ 扫描端点**的映射与编排（**纯逻辑、零 Android 依赖** ⇒ 可 JVM 单测）。
 *
 * ## 为什么单独抽出来
 *
 * - 「**哪些广播算本厂设备**」是**厂商私有判据** ⇒ ⇒ 留在厂商包（[LuckRingScanFilter]）；
 * - 「**候选怎么变成编排层要的端点**」是**纯映射** ⇒ ⇒ 抽成**纯函数** ⇒ ⇒ 单测能逐条钉死
 *   （⚠ 真机上广播是**外部输入** ⇒ 映射错了就是「认错设备」⇒ ⇒ 必须钉）。
 *
 * ## ⚠ 字段纪律（**别把它们当身份**）
 *
 * - ⚠ **广播名不是身份**（可能每次扫描都变）⇒ ⇒ [toEndpoint] **原样透传**给 [ScannedEndpoint.name]
 *   （只给 UI 显示用）⇒ ⇒ **不参与任何判定**；
 * - ⚠ **customerId 不作身份**（它是**客户标识**，不是设备标识）⇒ ⇒ **不进端点**；
 * - ⚠ [ScannedEndpoint.deviceToken] = **devId**（厂商数据 `[0..1]` 的 4 位 hex）
 *   ⇒ ⇒ 它是**校验令牌**（预留给将来的「是不是已登记的那台」判定）⇒ ⇒ **不是本轮的判定依据**。
 */
object LuckRingScanMapping {

    /**
     * **候选 ⇒ 端点**（**纯映射** ⇒ 无副作用、无 Android 依赖）。
     *
     * ## 逐字段口径
     *
     * | 端点字段 | 取值 | 理由 |
     * |---|---|---|
     * | [ScannedEndpoint.vendorId] | [LuckRingProtocol.VENDOR_ID] | ⚠ **注册表会盖上** ⇒ 填对即可 |
     * | [ScannedEndpoint.address] | 候选地址**大写归一** | 地址比较**大小写不敏感** ⇒ ⇒ 统一大写 |
     * | [ScannedEndpoint.name] | 候选的**广播名原样透传** | ⚠ **不是身份**（可能每次都变）⇒ ⇒ 只透传 |
     * | [ScannedEndpoint.rssi] | 候选 RSSI **原样** | 只做**相对强弱**比较 ⇒ ⇒ 不改写 |
     * | [ScannedEndpoint.deviceToken] | 候选的 **devId**（4 位 hex；没有 ⇒ `null`） | 校验令牌（⚠ **待真机核对**） |
     *
     * ⚠ **厂商标识的盖章规则**（注册表那一侧）：注册表在合并时执行
     * `endpoint.copy(vendorId = driver.vendorId)` ⇒ ⇒ **驱动填错了也不会串味**。
     *
     * @param candidate 扫描候选。
     * @return 扫描端点。
     */
    fun toEndpoint(candidate: LuckRingScanCandidate): ScannedEndpoint = ScannedEndpoint(
        // ⚠ **注册表会盖上**（⇒ 驱动填错了也不会串味）
        vendorId = LuckRingProtocol.VENDOR_ID,
        // ⚠ 地址**大写归一**（注册表按大写去重、缓存也按大写存）
        address = candidate.address.uppercase(),
        // ⚠ 广播名**原样透传**（⚠ **不是身份** ⇒ 不参与任何判定）
        name = candidate.name,
        rssi = candidate.rssi,
        // ⚠ **校验令牌** = devId（那 4 位 hex；⚠ **待真机核对**其稳定性）
        deviceToken = candidate.devId,
    )

    /**
     * **扫一轮 ⇒ 端点列表**（**异常兜底**：扫不到 / 没权限 ⇒ **空列表**，⚠ **不抛异常**）。
     *
     * ## ⚠ 为什么要有这层兜底
     *
     * - ⚠ **缺 `BLUETOOTH_SCAN`**（Android 12+）⇒ 扫描器直接返回**空列表** ⇒ 这里照常返回空列表
     *   （⚠ **不抛异常、不崩** —— 编排层把它当「这轮没扫到」即可）；
     * - ⚠ **扫描器抛异常** ⇒ ⚠ **也不能让整轮扫描垮掉**（注册表虽然也兜一层，但驱动自己兜更干净）。
     *
     * ## ⚠ 取消必须原样透传
     *
     * ⚠ [CancellationException] **不是**「扫不到」⇒ ⇒ **原样抛出**（**绝不当成失败吞掉**）。
     *
     * @param timeoutMs 扫描时长（毫秒；**原样**传给 [scanSource] ⇒ 不在这里写死）。
     * @param scanSource 扫描来源（**可注入** ⇒ 单测能换掉 Android 依赖）。
     * @return 端点列表（**空列表** = 没扫到 / 没权限 / 扫描失败）。
     */
    suspend fun scanToEndpoints(
        timeoutMs: Long,
        scanSource: suspend (Long) -> List<LuckRingScanCandidate>,
    ): List<ScannedEndpoint> = try {
        scanSource(timeoutMs).map { candidate -> toEndpoint(candidate) }
    } catch (e: CancellationException) {
        // ⚠⚠ **取消必须原样透传**（不是「超时」、也不是「扫不到」）
        throw e
    } catch (e: Exception) {
        // ⚠ **兜住**（缺权限 / 系统拒绝 / 适配器异常 ⇒ 一律当「这轮没扫到」）
        Timber.w(e, "wearable.luckring.diag 扫描失败 ⇒ 返回空列表")
        emptyList()
    }
}
