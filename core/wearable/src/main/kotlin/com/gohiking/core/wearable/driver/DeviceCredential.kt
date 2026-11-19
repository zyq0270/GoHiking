package com.gohiking.core.wearable.driver

/**
 * **设备长期凭据**（华为 HiChain3 首配 step3 产出的 **authCode**）。
 *
 * ## 为什么单独一个类型（而不是塞进 [com.gohiking.core.wearable.domain.HealthDevice]）
 *
 * ⚠ **密钥材料不进领域模型** —— [com.gohiking.core.wearable.domain.HealthDevice] 会被到处传
 *   （列表、UI、备份、诊断日志……）⇒ 密钥跟着走就有「进日志 / 进备份」的风险。
 * ⚠ 这个类型**只在「编排层（`:core:data`）↔ 驱动（`:core:wearable`）」之间流转**。
 *
 * ## 保密口径（PRD F-WEAR-18「设备标识本地留存不外传」）
 *
 * ⚠⚠ **这是长期密钥（可解密该设备的会话）**：**只存本机、不导出、不上传**。
 *   - 持久化落点：`core:datastore` 的 `wear_device_auth_code`（**不在备份导出白名单里**）；
 *   - 换设备 / 解绑 ⇒ 一并清掉。
 */
data class DeviceCredential(
    /** 凭据所属设备（**换设备 ⇒ 旧凭据作废**）。 */
    val deviceId: String,
    /** 密钥材料（华为 = 32 字节 authCode）。 */
    val secret: ByteArray,
) {
    // ⚠ ByteArray 不覆写 equals ⇒ 引用比较会让两个内容相同的凭据「不相等」（⇒ 单测假失败）
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DeviceCredential) return false
        return deviceId == other.deviceId && secret.contentEquals(other.secret)
    }

    override fun hashCode(): Int = 31 * deviceId.hashCode() + secret.contentHashCode()
}

/**
 * **长期凭据的来源**（驱动用它问「这台设备有没有已保存的凭据」）。
 *
 * ## 为什么是「驱动问、编排层答」
 *
 * ⚠ `core:wearable` **不能依赖** `core:datastore`（依赖方向是 `core:data → core:wearable`）
 *   ⇒ 驱动**不能**自己去读 DataStore。
 * ⇒ 由**编排层**（`:core:data`，它已经在管设备登记）实现本接口，
 *   **驱动只拿到一个不透明的 [DeviceCredential]** ⇒ 驱动不知道密钥存在哪儿、也不进日志。
 *
 * ⚠ **按 deviceId 取**：凭据只对签发它的那台设备有效 ⇒ 换设备自然取不到旧凭据。
 */
fun interface DeviceCredentialSource {

    /**
     * 取某台设备的长期凭据。
     *
     * @return 该设备的凭据；**没有 ⇒ null**（驱动据此走首配流程 op=0x01）。
     */
    suspend fun credentialOf(deviceId: String): DeviceCredential?

    companion object {

        /** **永远没有凭据**（未接编排层 / 测试用）。 */
        val NONE: DeviceCredentialSource = DeviceCredentialSource { null }
    }
}
