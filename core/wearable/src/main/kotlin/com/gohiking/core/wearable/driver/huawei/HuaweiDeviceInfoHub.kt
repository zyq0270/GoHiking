package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.HealthCapability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * **华为设备信息台**（驱动层 → 界面层的**唯一**通道）。
 *
 * ## ⚠ 为什么需要它（2026-11-19 真机验收第 4 条）
 *
 * 驱动侧**已经算出了**这台设备支持哪些能力、型号 / 固件 / 序列号**也在 `0x0107` 响应里**
 * ⇒ 缺的不是「协议」，而是「**送到界面上**」这一段。
 *
 * 而现有的跨模块契约（`core:data` 的 `HealthRepository`）**没有位置放这些字段**：
 *
 * - `BoundHealthDevice` 只有 id / 厂商 / 显示名 / 能力；
 * - `HealthDevice.firmwareVersion` 是 `Int?`（华为的固件版本是**字符串** `4.0.0.120(C00M08)`）；
 * - `HealthDevice.identity` 在契约里**根本不过桥**。
 *
 * ⇒ 本类是**驱动层自己持有的「最近一次连接学到的东西」**：
 *   驱动写、界面读（`feature:settings` 经 `@EntryPoint` 取）。
 *
 * ## ⚠ 它是**桥**，不是**第二个真相源**
 *
 * - 它**只镜像**会话里已经算出来的东西（**不新增任何判断**）；
 * - `core:data` 那边的 `BoundHealthDevice.capabilities` 一旦修好（首次连接时别把能力清空），
 *   本类就可以退场 ⇒ **不要在这里加新逻辑**。
 *
 * ## ⚠ 隐私
 *
 * 型号 / 固件 / 序列号 / MAC 都属于「**设备标识**」⇒ **只留在本机**，不导出、不上传
 * （与 PRD §9.5 的披露口径一致）。
 */
@Singleton
class HuaweiDeviceInfoHub @Inject constructor() {

    private val _state = MutableStateFlow(HuaweiDeviceInfoState())
    val state: StateFlow<HuaweiDeviceInfoState> = _state.asStateFlow()

    /**
     * 发布一次连接学到的东西。
     *
     * @param deviceId 本次连接的设备 id（界面据此判断「是不是这台设备」）。
     * @param info `0x0107` 解析出来的设备信息（**null** = 没读到）。
     * @param verifiedCapabilities **我们真的取到了东西**的能力（= 驱动会话的 `verifiedCapabilities`）。
     * @param claimedCapabilities 这台设备**声称/已知支持**的能力
     *   （官方位图映射 ∪ [HUAWEI_WATCH_MINIMUM_CAPABILITIES]）⇒ **只用于「要不要提示点亮屏幕」**。
     */
    fun publish(
        deviceId: String,
        info: HuaweiDeviceInfo?,
        verifiedCapabilities: Set<HealthCapability>,
        claimedCapabilities: Set<HealthCapability>,
    ) {
        _state.value = HuaweiDeviceInfoState(
            deviceId = deviceId,
            info = info,
            verifiedCapabilities = verifiedCapabilities,
            claimedCapabilities = claimedCapabilities,
        )
    }
}

/**
 * **设备信息台上的当前内容**。
 *
 * @property deviceId 这些信息属于哪台设备（**null** = 还没连过任何华为设备）。
 * @property info `0x0107` 解析出来的设备信息（**null** = 没读到 ⇒ 界面显示「未读取到」）。
 * @property verifiedCapabilities **验证过**的能力（真的取到了东西）。
 * @property claimedCapabilities 这台设备**声称/已知支持**的能力
 *   ⇒ ⚠ **只用于判断「要不要提示用户点亮屏幕」**，**不进「可用指标」列表**
 *   （那里面只放验证过的 ⇒ 绝不谎报能力，PRD 红线）。
 */
data class HuaweiDeviceInfoState(
    val deviceId: String? = null,
    val info: HuaweiDeviceInfo? = null,
    val verifiedCapabilities: Set<HealthCapability> = emptySet(),
    val claimedCapabilities: Set<HealthCapability> = emptySet(),
)

/**
 * **华为手表「至少支持」的指标**（**静态档案**）。
 *
 * ## ⚠ 证据
 *
 * 2026-11-19 真机 `0x0103` 官方位图（华为运动健康 GT 3 Pro）：
 * `1.8`（取电量）/ `7.19` / `7.23` / `7.28`（心率）/ `7.36` / `7.37`（血氧）**全部为 true**
 * ⇒ 心率 / 血氧 / 电量这三项是**确定的**。
 *
 * ## ⚠ 它**只**用在一处
 *
 * 「**表息屏** ⇒ 业务命令一条都不回包 ⇒ 连上了却什么数据都没有」时，
 * 界面上唯一能确定的就是「**这台设备确实有这些指标**」⇒ 用它决定
 * 「要不要提示用户去点亮屏幕」。
 *
 * ⇒ **绝不**把它当作「验证过的能力」展示（那是**谎报能力**，PRD 红线）。
 */
val HUAWEI_WATCH_MINIMUM_CAPABILITIES: Set<HealthCapability> = setOf(
    HealthCapability.HEART_RATE,
    HealthCapability.SPO2,
    HealthCapability.BATTERY,
)
