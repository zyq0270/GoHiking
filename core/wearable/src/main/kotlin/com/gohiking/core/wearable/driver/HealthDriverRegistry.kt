package com.gohiking.core.wearable.driver

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
 * 1. 各驱动的 `discover()` **并发**执行（**v1.39 订正**：原为「依次」，见 D-90）。
 * 2. **单个驱动抛异常不得中断整体**：捕获后该驱动视作 `failure = DeviceReason.UNKNOWN`
 *    （用 Timber 记日志，带 `vendorId`）。
 * 3. 设备列表 = 各驱动 devices 的**并集**，**按 `deviceId` 去重，先到先得**
 *    （**按驱动注册顺序**判定「先到」—— 并发完成顺序不确定，但结果的**顺序**稳定）。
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
 *
 * ### 为什么改成**并发**（而不是「依次」—— 有意接受的取舍）
 *
 * **问题**：各驱动的 `discover()` 都要**扫 BLE**（JRing 12 s + 标准 HRS 8 s）⇒ 串行时
 * 配对页要等**各驱动扫描时长之和**（再加已配对枚举 ≈ 20 s+）⇒ **用户无法接受**。
 * **改法**：并发 ⇒ 总耗时 ≈ **max(各驱动)** ≈ 12 s，**与只有 JRing 时持平，不劣化**。
 * **取舍**：并发时**扫描与 GATT 连接会互相争抢射频**（可能让某一路慢一点）——
 * 这是**有意接受**的：总耗时远好于串行，而单路慢几百毫秒不影响可用性。
 * **确定性保证**：并发只影响「谁先完成」，**不影响结果的顺序与去重口径**
 * （收集时按 `drivers` 的索引排序 ⇒ 「先到先得」= 「注册顺序靠前」）。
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
     * **聚合发现**：各驱动的 `discover()` **并发**执行（规则见类 KDoc）。
     *
     * @return 合并后的设备列表与统一失败原因。
     */
    suspend fun discover(): DeviceDiscoveryResult {
        // ⚠ **并发**（v1.39 / D-90 订正）：串行时配对页要等各驱动扫描时长之和（≈20 s+）
        //   ⇒ 改为并发后总耗时 ≈ max(各驱动) ≈ 12 s，与只有 JRing 时持平。
        //   异常隔离与取消语义不变（异常在 async 内部捕获 ⇒ 不影响其它驱动）。
        val results = coroutineScope {
            drivers.map { driver ->
                async {
                    try {
                        driver.discover()
                    } catch (e: CancellationException) {
                        // 取消不是驱动故障 ⇒ 直接向上抛
                        throw e
                    } catch (t: Throwable) {
                        // 单个驱动异常不得中断整体 ⇒ 视作 UNKNOWN
                        Timber.w(t, "厂商驱动 discover 异常（vendorId=%s），按 %s 处理", driver.vendorId, DeviceReason.UNKNOWN)
                        DeviceDiscoveryResult(devices = emptyList(), failure = DeviceReason.UNKNOWN)
                    }
                }
            }.awaitAll()
        }

        // ⚠ `awaitAll` 的返回顺序 = **注册顺序** ⇒ 并发完成顺序不确定，但
        //   「去重先到先得」与「结果顺序」两条口径都稳定（测试可预期）。
        // 并集 + 去重（先到先得 ⇒ 注册顺序靠前的驱动优先）
        val merged = LinkedHashMap<String, HealthDevice>()
        val failures = mutableListOf<DeviceReason>()
        for (result in results) {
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
