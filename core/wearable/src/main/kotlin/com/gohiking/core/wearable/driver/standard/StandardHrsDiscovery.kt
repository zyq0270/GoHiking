package com.gohiking.core.wearable.driver.standard

import com.gohiking.core.wearable.domain.DeviceReason

/**
 * 标准 HRS 驱动的**纯逻辑**（认领提示 + 连接结果 → 原因映射）。
 *
 * ⚠ **发现已上提到注册表**（`driver/bt/BondedDeviceLister` 读系统 bond 列表）⇒
 * 这里**不再有「发现」职责**，只留两件**可单测**的纯逻辑：
 * ① 认领提示（名字线索）；② 连接结果 → [DeviceReason] 的映射。
 */
internal object StandardHrsDiscovery {

    /** 驱动标识（**唯一口径**：驱动、会话与编排层都用它）。 */
    const val VENDOR_ID: String = "standard-hrs"

    /** 认领提示用的名字片段（忽略大小写）：手表 / 手环 / 健身环。 */
    val CLAIM_NAME_FRAGMENTS: List<String> = listOf("watch", "band", "fit")

    /** 认领提示的分数（> 0 = 「更可能是我」）。 */
    const val CLAIM_HINT_SCORE: Int = 100

    /**
     * **认领提示**：名字里带 `watch` / `band` / `fit` ⇒ 更可能是标准心率设备。
     *
     * ⚠ **只用于排序，绝不作为过滤** —— 名字缺失 / 改名 ⇒ 仍要能认领。
     */
    fun claimHint(name: String?): Int {
        val lower = name?.lowercase() ?: return 0
        return if (CLAIM_NAME_FRAGMENTS.any { lower.contains(it) }) CLAIM_HINT_SCORE else 0
    }

    /**
     * **连接结果 → 失败原因**（纯逻辑 ⇒ 可 JVM 单测）。
     *
     * ⚠ **「连上了但没数据」≠「不是我的设备」** —— 现在报 `UNSUPPORTED` 的话，
     * 注册表会把它当成「不是我的设备」⇒ 继续试别的驱动 ⇒ 用户最后看到
     * 「没有任何驱动认领」，而不是「设备连上了但没在测」。
     *
     * @return 失败原因；`null` = 连上了（[HrsConnectOutcome.CONNECTED]）。
     */
    fun failureReasonOf(outcome: HrsConnectOutcome): DeviceReason? = when (outcome) {
        HrsConnectOutcome.CONNECTED -> null
        // 没有标准心率服务 ⇒ 「不是我的设备」（注册表会试下一个驱动）
        HrsConnectOutcome.SERVICE_MISSING -> DeviceReason.UNSUPPORTED
        // GATT 连不上 ⇒ 「设备没在工作」
        HrsConnectOutcome.TRANSPORT_FAILED -> DeviceReason.DEVICE_NOT_POWERED
        // 连上了但没收到心率数据 ⇒ 「设备连上了但没在工作」（**不是**「不是我的设备」）
        HrsConnectOutcome.NO_DATA -> DeviceReason.DEVICE_NOT_POWERED
    }
}

/**
 * 标准 HRS 连接的**四态**。
 *
 * ⚠ 第四态 [NO_DATA] 是「连上了、也认领了，但一直没推数据」——
 * 与 [SERVICE_MISSING]（「不是我的设备」）**必须分开**，否则注册表会一直试别的驱动。
 */
internal enum class HrsConnectOutcome {
    /** 连上了，服务与特征值都找到了。 */
    CONNECTED,

    /** 连上了，但**没有标准心率服务 `0x180D`** ⇒ 「不是我的设备」。 */
    SERVICE_MISSING,

    /** **GATT 连不上**（超时 / 状态异常）⇒ 「设备没在工作」。 */
    TRANSPORT_FAILED,

    /** 连上了，但**等首帧超时**（一直没推心率数据）⇒ 「设备没在工作」。 */
    NO_DATA,
}
