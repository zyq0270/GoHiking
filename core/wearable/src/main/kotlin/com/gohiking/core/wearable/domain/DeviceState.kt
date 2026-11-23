package com.gohiking.core.wearable.domain

/**
 * 设备连接状态（docs/WEARABLE-HEALTH-DEVICE.md §3.5）。
 *
 * ⭐ [SYNCING_CLOCK] 是**独立状态**：「连上了但时钟没同步」与「完全没连上」是两种故障，
 * 前者会**静默产出错误数据**（教训 1：实测设备时钟偏差 ≈ 16.8 天，数值看着合理所以看不出来）。
 * UI 的可用性判定必须包含它（§9.1 状态矩阵：非 READY ⇒ 三个指标全部显示「—」）。
 */
enum class DeviceConnectionState {
    /** 未连接。 */
    IDLE,

    /** 正在搜索设备。 */
    DISCOVERING,

    /** 正在连接。 */
    CONNECTING,

    /** 已连上，正在同步 / 校验设备时钟。 */
    SYNCING_CLOCK,

    /** 已连接可用。 */
    READY,

    /** 断链后正在重连。 */
    RECONNECTING,

    /** 不可用（原因见 [DeviceReason]）。 */
    UNAVAILABLE,
    ;

    /** wire 值（不翻译）。 */
    fun wire(): String = name

    /**
     * **当前状态下的设备数据是否可信**（WEARABLE §9.0.4「非 READY ⇒ 数据全部过期不可信」）。
     *
     * ⚠⚠ 审查修复：这条**领域规则**此前在 UI 层被**四处各判一次**
     * （`WearDeviceCard` / `WearDeviceDetailScreen` / `WearDeviceDetailLogic` /
     * `WearArbitrationViewModel`），全部写 `state == DeviceConnectionState.READY`。
     * 四份口径任一处漏改，就会出现「记录页显示数值、设置页显示未读取到」的互相矛盾。
     * ⇒ 收敛到这里：**唯一出处**，UI 只读本属性（不再各自比较枚举）。
     *
     * ⚠ 只有 [READY] 为真：其余状态（含 [RECONNECTING]）下快照里的值可能是**断链前**的冻结值，
     *   照常显示就等于让用户以为「现在的数据是新的」（PRD `F-WEAR-11` 不显示冻结值）。
     */
    val dataTrustworthy: Boolean get() = this == READY

    companion object {
        /** 未知状态降级为 [IDLE]（= 未连接 ⇒ 指标不可用，绝不显示冻结值）。 */
        fun fromWire(raw: String?): DeviceConnectionState =
            entries.firstOrNull { it.name == raw } ?: IDLE
    }
}

/**
 * 设备不可用的原因（docs/WEARABLE-HEALTH-DEVICE.md §3.6）。
 *
 * ⚠ **只给原因，不给文案**：面向用户的短句与行动句在 UI 层映射（`core/resources` 的
 * `wear_reason_*` 键，§9.0.3），core 层不放展示文案（DEV §1.6）。
 */
enum class DeviceReason {
    /** 运行时权限未授予（`BLUETOOTH_CONNECT`）。 */
    PERMISSION_MISSING,

    /** 蓝牙关闭。 */
    ADAPTER_OFF,

    /** 未配对 / 未绑定。 */
    NOT_PAIRED,

    /** 绑定在别的手机上（单主机绑定）。 */
    NOT_BOUND_TO_THIS_PHONE,

    /** 被其它 App 占用。 */
    HOST_OCCUPIED,

    /** 设备当前没有工作（未开机 / 故障）。 */
    DEVICE_NOT_POWERED,

    /** 协议 / 固件版本不受支持（私有协议无版本协商 ⇒ 未知版本降级为 UNSUPPORTED，§13 陷阱 11）。 */
    UNSUPPORTED,
    /**
     * **没有任何驱动认领这台设备**（设备连得上、但没人认识它）。
     *
     * ⚠ 与 [UNSUPPORTED] 的区别：`UNSUPPORTED` 是「协议 / 固件版本不认识」，
     * 本项是「**这台设备压根没有对应的驱动**」（认领失败）。
     */
    NO_SUPPORTED_DRIVER,

    /** 其它 / 说不清的原因。 */
    UNKNOWN,
    ;

    /** wire 值（不翻译）。 */
    fun wire(): String = name

    companion object {
        /** 未知 wire 值降级为 [UNKNOWN]。 */
        fun fromWire(raw: String?): DeviceReason =
            entries.firstOrNull { it.name == raw } ?: UNKNOWN
    }
}
