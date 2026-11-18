package com.gohiking.core.wearable.domain

/**
 * 设备的**系统传输类型**（**保守取值**）。
 *
 * ⚠ 部分 OEM 对 DUAL 设备返回 [UNKNOWN] ⇒ **UNKNOWN 时两组传输层都保留**
 * —— 宁可多试一条路，也不要因为类型判错就漏掉一台设备。
 *
 * ⚠ 放在 `domain/` 而不是 `driver/bt/`：它是**纯领域概念**（这台设备支持哪种传输），
 * 而 [com.gohiking.core.wearable.domain.HealthDevice] 要用它 ⇒ 放 driver 会让
 * `domain` 反向依赖 `driver`（包循环）。
 */
enum class BondedDeviceKind {
    /** 仅低功耗蓝牙（`BluetoothDevice.TYPE_LE`）。 */
    LE_ONLY,

    /** 双模（`BluetoothDevice.TYPE_DUAL`）：BR/EDR + LE 都有。 */
    DUAL,

    /** 仅经典蓝牙（BR/EDR，`BluetoothDevice.TYPE_CLASSIC`）。 */
    CLASSIC_ONLY,

    /** 系统没说清（`BluetoothDevice.TYPE_UNKNOWN`；部分 OEM 对 DUAL 也报这个）。 */
    UNKNOWN,
}
