package com.gohiking.core.wearable.arbitration

/**
 * 仲裁策略（§4）。
 *
 * ⚠ **枚举名一旦落库就不能改**：持久化层按**枚举名**存策略（`ArbitrationOverrideEntry.strategy`）
 *   ⇒ 改名 = 老设置解析不出来 ⇒ 落回缺省（策略被悄悄改掉）。
 *   新增枚举常量是**安全**的（老值仍按原样解析）。
 */
enum class ArbitrationStrategy {
    /**
     **优先级回退**：按优先级取第一个有数据的源（**缺省主力**）。
     *
     * 高优先级源掉线（超过 [ArbitrationRule.switchDebounceMs] 无数据）后回退到下一个。
     */
    FALLBACK,

    /**
     **多源融合（取中位数）**：取各源当前值的**中位数**（需 ≥2 源；单源等价 [FALLBACK]）。
     *
     * ⚠ **缺省关**（G2：绝不做数值平均 —— 同一物理量多设备同时测，误差不独立，
     * 平均不降噪只增不可解释性）；只允许**中位数**。
     *
     * ⚠⚠ 融合产出的值**自成一个来源**（[FusedSource]，类别 [SourceKind.FUSED]）：
     *   中位数是几个源**共同**产出的数 ⇒ 挂在某个贡献源名下就是谎报来源。
     */
    MEDIAN_FUSE,

    /**
     **多源融合（取最大值）**：取各源当前值的**最大值**（需 ≥2 源；单源等价 [FALLBACK]）。
     *
     * ## 什么时候用它（所有者 2026-11-19 裁定）
     *
     * ⚠ **专门对付「某个源不报数 / 报 0」**：真机实测（2026-11-19）手机放在桌上没动 ⇒
     *   手机计步器报 **0 步** ⇒ 只有 2 个源时**中位数 == 平均值** ⇒ 融合值 ≈ **手表的一半**
     *   （15:30 手表 28 → 融合 14；16:30 手表 265 → 融合 132.5）⇒ **数字偏小一半**。
     * ⇒ 「取最大」正好解决：**手机报 0 时取手表那个真实值**（0 不再把真实值拉下来）。
     *
     * ⚠ 与 [MEDIAN_FUSE] 一样**绝不做算术平均**（G2）：取最大不是「平均」，是「择优」。
     * ⚠ 融合产出的值同样**自成一个来源**（[FusedSource] 的 max 身份 ⇒ wire `FUSED|fused||max`）。
     */
    MAX_FUSE,

    /**
     **多源融合（取最小值）**：取各源当前值的**最小值**（需 ≥2 源；单源等价 [FALLBACK]）。
     *
     * ## 什么时候用它
     *
     * ⚠ **取最保守的那个值**（所有者 2026-11-19：「以备其他情况出现时使用」）：
     *   当某个源可能**虚高**（例如手表被加热 / 夹在包里产生噪声）时，取最小值
     *   ⇒ **宁可报得保守一点，也不报一个偏大的数**。
     *
     * ⚠ 与 [MEDIAN_FUSE] 一样**绝不做算术平均**（G2）。
     * ⚠ 融合产出的值同样**自成一个来源**（[FusedSource] 的 min 身份 ⇒ wire `FUSED|fused||min`）。
     */
    MIN_FUSE,

    /**
     **独占**：只有 priority[0] 有数据时才有输出，**不回退**。
     *
     * ⚠⚠ **会丢掉第二个来源** —— 这正是**睡眠不能走数值仲裁**的原因
     *   （睡眠要多源融合 ⇒ 走区间仲裁 `domain.mergeSleepNights`）。
     *
     * ⚠ **睡眠那一行的 `EXCLUSIVE` 是历史占位**（所有者裁定 2026-11-20）：
     *   睡眠**压根不进仲裁引擎** ⇒ 那个标志**不生效**、**保持原值**（改它会与族契约打架）。
     *
     * ⚠ **枚举名不能删**：持久化层按**枚举名**存策略（老设置里可能有 `EXCLUSIVE`）
     *   ⇒ 删了 ⇒ 老设置解析不出来 ⇒ 落回缺省（策略被悄悄改掉）。
     */
    EXCLUSIVE,

    /**
     **按设备各自透传**：不合并、不回退，每台设备各出各的（设备属性族固定用这个）。
     */
    PER_DEVICE,
}

/**
 * 该策略是不是**融合策略**（把多个源的值合并成一个）。
 *
 * ⚠ 界面据此**自动打开**融合开关（选了融合策略却没开开关 ⇒ 用户选了却没生效 = 界面在骗人）。
 */
val ArbitrationStrategy.isFusion: Boolean
    get() = fusionMethod != null

/**
 * 该策略对应的**融合方法**（不是融合策略 ⇒ **null**）。
 *
 * ⚠ 这是「策略 ⇒ 怎么合并」的**唯一一处映射**（引擎 / 界面都从这里取 ⇒ 别处不要再写一份）。
 */
val ArbitrationStrategy.fusionMethod: FusionMethod?
    get() = when (this) {
        ArbitrationStrategy.MEDIAN_FUSE -> FusionMethod.MEDIAN
        ArbitrationStrategy.MAX_FUSE -> FusionMethod.MAX
        ArbitrationStrategy.MIN_FUSE -> FusionMethod.MIN
        ArbitrationStrategy.FALLBACK,
        ArbitrationStrategy.EXCLUSIVE,
        ArbitrationStrategy.PER_DEVICE,
        -> null
    }
