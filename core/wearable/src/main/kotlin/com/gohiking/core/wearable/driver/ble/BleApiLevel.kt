package com.gohiking.core.wearable.driver.ble

/**
 * **写特征值**用哪条 Android API。
 *
 * ⚠ Android 13（API 33）把 `writeCharacteristic(char, byte[], int)` 的返回类型从
 * `boolean` 改成了 `int`（状态码）⇒ 同一个方法描述符在旧系统上不存在 ⇒
 * **API 33 以下必须走旧的 1 参重载**，否则 `NoSuchMethodError`。
 */
enum class BleWriteStrategy {
    /** API 33+：`writeCharacteristic(char, byte[], int)`，返回**状态码 int**。 */
    MODERN_STATUS_CODE,

    /** API 32 及以下：先 `setValue(bytes)` 再调 1 参重载（返回 boolean，均为已废弃 API）。 */
    LEGACY_BOOLEAN,
}

/**
 * **读特征值 / 收通知**用哪条 Android API（准确地说：**字节从哪儿来**）。
 *
 * ⚠ 读请求本身**新旧同一条**（`readCharacteristic(char)`，返回 boolean）——
 * 分歧在回调形状与字节来源：API 33 起字节随回调的 `byte[]` 参数给出；
 * 旧系统回调只给状态码，且 `BluetoothGattCharacteristic.getValue()` 在 API 33 改了返回类型
 * （`String` → `byte[]`），旧实现是「按默认字符集解码」⇒ 二进制数据会失真
 * ⇒ 旧系统只能**逐字节**取无损值。
 */
enum class BleReadStrategy {
    /** API 33+：`onCharacteristicRead(gatt, ch, byte[], status)`，字节随回调给出。 */
    MODERN_BYTE_ARRAY,

    /** API 32 及以下：回调只给状态码，字节逐字节从底层数组取。 */
    LEGACY_BYTE_BY_BYTE,
}

/**
 * **写 CCC 描述符**用哪条 Android API。
 *
 * ⚠ Android 13（API 33）把描述符值从**十六进制字符串**改成 **byte[]**
 * （`setValue(String)` 被删、`ENABLE_NOTIFICATION_VALUE` 从 String 变成 byte[]）
 * ⇒ 旧系统的字符串 setter 在新 SDK 里**已不存在**，只能用反射调。
 */
enum class BleDescriptorWriteStrategy {
    /** API 33+：`writeDescriptor(descriptor, byte[])`，返回状态码 int。 */
    MODERN_BYTE_ARRAY,

    /** API 32 及以下：反射调用 `setValue(String)`（十六进制串）后调 1 参重载。 */
    LEGACY_REFLECTION_STRING,
}

/**
 * BLE 通用层的 **API 版本分支决策**（**纯逻辑** ⇒ 可 JVM 单测）。
 *
 * ## 为什么要抽出来
 *
 * 「用哪条写入 / 读取 / 描述符 API」是**纯函数**（只依赖 `sdkInt`），把它从
 * `AndroidBleGattClient` 的回调体里抽出来，才能在 PC 上把三条分支**逐条钉住** ——
 * 真机上只会命中其中一条，另外两条永远走不到，靠真机回归是验不到的。
 *
 * ⚠ **本对象只做 API 形状的选择，不含任何协议语义**（不知道帧长、不知道 UUID）。
 */
object BleApiLevel {

    /**
     * Android 13（API 33）—— 写特征值 / 写描述符的返回值从 boolean 变成状态码 int。
     *
     * ⚠ **它必须与 `Build.VERSION_CODES.TIRAMISU` 保持一致**（两者是两个独立来源）：
     * 实现里 lint 版本守卫（`Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU`）
     * 与本常量若不同步 ⇒ **modern 分支被静默跳过** ⇒ API 33+ 设备上的 BLE 写入
     * **静默不生效**（不报错、不崩溃、门禁全绿，只是没数据 —— D-87 反复强调的「沉默失败」）。
     * 一致性由 `BleApiLevelTest` 的「tiramisu 常量与 SDK 自带的常量一致」钉住。
     */
    const val TIRAMISU: Int = 33

    /** 写特征值用哪条 API。 */
    fun writeStrategy(sdkInt: Int): BleWriteStrategy =
        if (sdkInt >= TIRAMISU) BleWriteStrategy.MODERN_STATUS_CODE else BleWriteStrategy.LEGACY_BOOLEAN

    /** 读特征值 / 收通知用哪条 API。 */
    fun readStrategy(sdkInt: Int): BleReadStrategy =
        if (sdkInt >= TIRAMISU) BleReadStrategy.MODERN_BYTE_ARRAY else BleReadStrategy.LEGACY_BYTE_BY_BYTE

    /** 写 CCC 描述符用哪条 API。 */
    fun descriptorWriteStrategy(sdkInt: Int): BleDescriptorWriteStrategy =
        if (sdkInt >= TIRAMISU) {
            BleDescriptorWriteStrategy.MODERN_BYTE_ARRAY
        } else {
            BleDescriptorWriteStrategy.LEGACY_REFLECTION_STRING
        }
}
