package com.gohiking.core.wearable.arbitration

/**
 * 仲裁策略（§4）。
 */
enum class ArbitrationStrategy {
    /**
     **优先级回退**：按优先级取第一个有数据的源（**缺省主力**）。
     *
     * 高优先级源掉线（超过 [ArbitrationRule.switchDebounceMs] 无数据）后回退到下一个。
     */
    FALLBACK,

    /**
     **多源融合**：取各源当前值的**中位数**（需 ≥2 源；单源等价 [FALLBACK]）。
     *
     * ⚠ **缺省关**（G2：绝不做数值平均 —— 同一物理量多设备同时测，误差不独立，
     * 平均不降噪只增不可解释性）；只允许**中位数**。
     */
    MEDIAN_FUSE,

    /**
     **独占**：只有 priority[0] 有数据时才有输出，**不回退**。
     *
     * 用于「一段一段的」量（睡眠）：不切源、不融合。
     */
    EXCLUSIVE,

    /**
     **按设备各自透传**：不合并、不回退，每台设备各出各的（设备属性族固定用这个）。
     */
    PER_DEVICE,
}
