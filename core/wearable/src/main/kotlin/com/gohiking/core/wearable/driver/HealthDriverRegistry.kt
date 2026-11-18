package com.gohiking.core.wearable.driver

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * **厂商驱动注册表**（docs/WEARABLE-HEALTH-DEVICE.md §5 驱动 SPI；DEV-DESIGN §9.3 D-88）。
 *
 * 定位：`:core:wearable` 里「**新增一个品牌 = 新增一个实现类**」这条纪律不变，但**编排层不再直接持有
 * 某一个 [HealthDriver]** —— 编排层持有的是**注册表**：
 * - **发现**（discover）走注册表**聚合**（各驱动依次扫，结果并集）；
 * - **连接**（connect）按设备的 `vendorId` **路由**到对应驱动。
 *
 * 这样新增第二个品牌（华为手表）时**只加一个实现类 + 一条 `@Binds @IntoSet`**，
 * 编排层（`:core:data`）**一行都不用改**。
 *
 * ### 聚合规则（行为契约，改动前先读）
 *
 * 1. 按 `drivers` 列表顺序**依次**调用每个驱动的 `discover()`。
 * 2. **单个驱动抛异常不得中断整体**：捕获后该驱动视作 `failure = DeviceReason.UNKNOWN`
 *    （用 Timber 记日志，带 `vendorId`）。
 * 3. 设备列表 = 各驱动 devices 的**并集**，**按 `deviceId` 去重，先到先得**
 *    （列表顺序靠前的驱动优先）。
 * 4. 最终 `failure`：
 *    - 任一驱动返回了**非空 devices** ⇒ `failure = null`（成功）。
 *    - 否则（所有驱动都没设备）：取各驱动 failure 中**优先级最高**的一个，优先级从高到低为
 *      `PERMISSION_MISSING > ADAPTER_OFF > HOST_OCCUPIED > NOT_DISCOVERABLE > NOT_PAIRED >
 *      NOT_BOUND_TO_THIS_PHONE > DEVICE_NOT_POWERED > UNSUPPORTED > UNKNOWN`。
 *      **理由**：权限缺失 / 蓝牙关闭是**全局阻塞**，必须优先暴露；其余**越具体越优先**。
 *    - 所有驱动的 failure 都是 null（都「成功但没扫到」）⇒ `failure = DeviceReason.NOT_DISCOVERABLE`。
 *
 * ⚠ **协程取消不当作驱动故障**：[CancellationException] 直接向上抛（结构化并发语义），
 * 只有真正的驱动异常才按上面的规则降级为 `UNKNOWN`。
 */
class HealthDriverRegistry(private val drivers: List<HealthDriver>) {

    /** 已注册的厂商标识（按注册顺序去重；新增品牌后这里自动多一项）。 */
    val vendorIds: Set<String> = drivers.mapTo(LinkedHashSet()) { it.vendorId }

    /**
     * 按厂商标识找驱动（连接路由用）。
     *
     * @return 匹配到的驱动；**没有该厂商的驱动时返回 null**（调用方据此给出 `UNSUPPORTED`）。
     */
    fun driverFor(vendorId: String): HealthDriver? =
        drivers.firstOrNull { it.vendorId == vendorId }

    /**
     * **聚合发现**：按 [drivers] 顺序依次调用各驱动的 `discover()`（规则见类 KDoc）。
     *
     * @return 合并后的设备列表与统一失败原因。
     */
    suspend fun discover(): DeviceDiscoveryResult {
        // 并集 + 去重（先到先得 ⇒ 列表顺序靠前的驱动优先）
        val merged = LinkedHashMap<String, HealthDevice>()
        val failures = mutableListOf<DeviceReason>()

        for (driver in drivers) {
            val result = try {
                driver.discover()
            } catch (e: CancellationException) {
                // 取消不是驱动故障 ⇒ 直接向上抛
                throw e
            } catch (t: Throwable) {
                // 单个驱动异常不得中断整体 ⇒ 视作 UNKNOWN
                Timber.w(t, "厂商驱动 discover 异常（vendorId=%s），按 %s 处理", driver.vendorId, DeviceReason.UNKNOWN)
                DeviceDiscoveryResult(devices = emptyList(), failure = DeviceReason.UNKNOWN)
            }
            for (device in result.devices) {
                merged.putIfAbsent(device.deviceId, device)
            }
            result.failure?.let { failures += it }
        }

        // 任一驱动扫到设备 ⇒ 整体成功
        if (merged.isNotEmpty()) {
            return DeviceDiscoveryResult(devices = merged.values.toList(), failure = null)
        }

        // 全都没设备 ⇒ 取优先级最高的失败原因（都没失败 ⇒ 扫不到）
        val failure = failures.minByOrNull { priorityOf(it) } ?: DeviceReason.NOT_DISCOVERABLE
        return DeviceDiscoveryResult(devices = emptyList(), failure = failure)
    }

    /**
     * 失败原因的优先级（**数值越小越优先**）。
     *
     * ⚠ 顺序即语义：权限缺失 / 蓝牙关闭是全局阻塞，必须优先暴露；其余越具体越优先。
     */
    private fun priorityOf(reason: DeviceReason): Int =
        FAILURE_PRIORITY[reason] ?: FAILURE_PRIORITY.size

    private companion object {

        /** 失败原因优先级表（高 → 低）。 */
        val FAILURE_PRIORITY: Map<DeviceReason, Int> = listOf(
            DeviceReason.PERMISSION_MISSING,
            DeviceReason.ADAPTER_OFF,
            DeviceReason.HOST_OCCUPIED,
            DeviceReason.NOT_DISCOVERABLE,
            DeviceReason.NOT_PAIRED,
            DeviceReason.NOT_BOUND_TO_THIS_PHONE,
            DeviceReason.DEVICE_NOT_POWERED,
            DeviceReason.UNSUPPORTED,
            DeviceReason.UNKNOWN,
        ).withIndex().associate { (index, reason) -> reason to index }
    }
}
