package com.gohiking.core.wearable.arbitration

/**
 * **缺省规则表** —— 逐条对齐 **PRD §6.11.3「缺省规则」表**（仓库内**可追溯**的唯一出处）。
 *
 * ## ⚠ 出处订正（审查修复：STD-3-07 / SPC-3-05）
 *
 * ⚠ 原注释写「逐条照抄设计文档 §5.1 一览表」⇒ ⇒ **那份文档不在本仓库**
 *   （`docs/` 下没有 ⇒ 引用不可追溯 ⇒ 违反 CONTRIBUTING §2 规则 1「文档先行」）。
 * ⇒ ⇒ 现在改成指向**仓库内真实存在的两处出处**：
 * - **PRD §6.11.3「缺省规则」表**（= 逐条取值口径；PRD v1.42 起含滞回 / 优先级分工补注）；
 * - **DEV §9.3 的 D-nn 登记**（= 落地实现的登记号，见 [DefaultArbitrationRules] 各条注释）。
 *
 * ## 缺省优先级是「同一数据类有多个候选源时的排序」，不是「手机一定有该源」
 * 真机实测：**目标手机没有气压计** ⇒「手机气压计」这个候选源在该设备上**不存在**
 * ⇒ 气压/海拔/爬升实际只有「设备」一个候选源
 * ⇒ 缺省规则必须按「**实际存在的源**」排序 ⇒ 用 [SourcePreference]（类别偏好）表达，
 * **不写死 deviceId**（见 [ArbitrationRule.sourcePreference]）。
 *
 * ## 通用缺省
 * - G1 数值不做平滑（切源的跳变是诚实的 ⇒ 改为记录一次「源切换事件」）。
 * - G2 绝不做数值平均（融合默认关，只允许中位数）⇒ [ArbitrationRule.fusionAllowed]。
 * - G3 已落库样本不因切源而回改（切源只影响后续输出）。
 * - G4 无源可用时输出空（**绝不输出 0**）。
 * - G5 切源不重算派生量。
 * - G6 缺省优先级统一「设备 > 手机」，气压/海拔/爬升/配速/速度例外。
 * - G7 规则按数据类独立生效。
 * - G8 「掉线」判定按数据类的上报节奏定 ⇒ 每个数据类的 [ArbitrationRule.switchDebounceMs] 不同。
 *
 * ## ⭐ 睡眠**不进**这条通道（所有者裁定 2026-11-20）
 *
 * 睡眠走**区间仲裁**（`domain.mergeSleepNights`：区间切片 + 逐片择优 ⇒ **多源可融合**）
 * ⇒ 睡眠**压根不进仲裁引擎** ⇒ 缺省表里那一行是**历史占位**（标志位保持原值、不生效）。
 *
 * ⚠⚠ **为什么**：数值仲裁的 `EXCLUSIVE`（独占）语义 = 「只有 priority[0] 有数据才有输出」
 * ⇒ **第二个来源的睡眠会被直接丢掉** ⇒ 与「多源睡眠要融合」**直接冲突**。
 *
 * ## ⚠ 「融合」那一列的读法（审查修复：SPC-3-09）
 *
 * ⚠ PRD §6.11.3 缺省表里的「融合 = 关 / 禁止」说的是**缺省策略**（缺省一律**不融合**
 *   ⇒ 缺省策略 = `FALLBACK`）；[ArbitrationRule.fusionAllowed] 说的是**总闸**
 *   （PRD v1.54 ①：「`fusionAllowed` 仍是**总闸**（累加量默认禁止融合，用户显式选策略才打开）」）
 *   ⇒ ⇒ 二者**不是同一个开关** ⇒ ⇒ 别拿缺省表的「融合」列去读 `fusionAllowed`。
 */
object DefaultArbitrationRules {

    /** 一秒（毫秒）。 */
    private const val SECOND: Long = 1_000L

    /**
     * 缺省规则表（key = 数据类）。
     *
     * 逐条对应 **PRD §6.11.3「缺省规则」表**（⚠ 原注释写的「§5.1 一览表」那份文档**不在仓库**
     * ⇒ 审查修复 STD-3-07 / SPC-3-05 已订正为仓库内可追溯的出处）：
     * | 数据类 | 策略 | 缺省优先级 | 掉线判定 | 切换锁定 | 首次锁定 | 融合（= 缺省策略） |
     * |---|---|---|---|---|---|---|
     * | 心率 | FALLBACK | 设备 | 10 s | 60 s | 否 | 关 |
     * | 血氧 | FALLBACK | 设备 | 30 s | 120 s | 否 | 关 |
     * | 体温 | FALLBACK | 设备 | 60 s | 120 s | 否 | 关 |
     * | 压力 | FALLBACK | 设备 | 120 s | 300 s | 否 | 关 |
     * | 血压 | FALLBACK | 设备 | 120 s | 300 s | 否 | 关 |（同压力：低频按需测量）
     * | 睡眠 | **不参与数值仲裁**（走区间仲裁 `mergeSleepNights`） | 设备 | —— | —— | —— | 禁止 |
     * | 设备电量 | PER_DEVICE | —— | —— | —— | —— | 禁止 |
     * | 设备信息 | PER_DEVICE | —— | —— | —— | —— | 禁止 |
     * | 气压 | FALLBACK | 手机 > 设备 | 30 s | 120 s | 否 | 关 |
     * | 海拔 | FALLBACK | 手机 > 设备 | 30 s | 120 s | 否 | 关 |
     * | 爬升 | FALLBACK | 手机 > 设备 | 60 s | 整个记录期 | 是 | 禁止 |
     * | 步数 | FALLBACK | 设备 > 手机 | 60 s | 整个记录期 | 是 | 禁止 |
     * | 配速 / 速度 | FALLBACK | 手机 > 设备 | 30 s | 120 s | 否 | 关 |
     *
     * ⚠ **睡眠那一行是「历史占位」，**任何生效逻辑都不得消费它**（审查修复：STD-3-12）：
     * - 睡眠**不进入数值仲裁引擎**（PRD §6.11.3「睡眠是这张表的唯一例外」/ DEV §9.3 **D-125** ①）
     *   ⇒ 走**区间仲裁** `domain.mergeSleepNights`（区间切片 + 逐片择优 ⇒ 多源可融合）
     *   ⇒ ⇒ 它那几列的标志位**一律不生效**、**保持原值**；
     * - ⚠ 之所以**还留在表里**：`ruleFor(metric)` 的契约是「表覆盖全部数据类」（缺项 ⇒ 抛
     *   `NoSuchElementException`）⇒ 而**表外**的调用方（界面选源口径 `pickEffectiveEntry`、
     *   设置的缺省解析 `resolveArbitrationConfig`）会**逐项问每一个数据类**
     *   ⇒ ⇒ 缺了睡眠这一行 ⇒ 那些调用方会崩。
     * - ⇒ ⇒ **行为不变**（既不把睡眠接进仲裁，也不真的删掉这一行）。
     */
    val rules: Map<MetricClass, ArbitrationRule> = mapOf(
        // R1 · 心率：戒指类 1 Hz 连推、手表类几十秒一次 ⇒ 滞回 10 s（太短会把「低频上报」误判成掉线）
        MetricClass.HEART_RATE to ArbitrationRule(
            metric = MetricClass.HEART_RATE,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.WEARABLE_ONLY,
            switchDebounceMs = 10 * SECOND,
            minHoldMs = 60 * SECOND,
            freezeOnFirstValid = false,
            fusionAllowed = true,
        ),

        // R2 · 血氧：血氧测量本身就慢（手表几十秒一次，指夹式更慢）⇒ 滞回必须显著长于心率
        MetricClass.SPO2 to ArbitrationRule(
            metric = MetricClass.SPO2,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.WEARABLE_ONLY,
            switchDebounceMs = 30 * SECOND,
            minHoldMs = 120 * SECOND,
            freezeOnFirstValid = false,
            fusionAllowed = true,
        ),

        // R3 · 体温：低频采样 ⇒ 滞回放长
        MetricClass.TEMPERATURE to ArbitrationRule(
            metric = MetricClass.TEMPERATURE,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.WEARABLE_ONLY,
            switchDebounceMs = 60 * SECOND,
            minHoldMs = 120 * SECOND,
            freezeOnFirstValid = false,
            fusionAllowed = true,
        ),

        // R3 · 压力：低频采样 ⇒ 滞回最长
        MetricClass.STRESS to ArbitrationRule(
            metric = MetricClass.STRESS,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.WEARABLE_ONLY,
            switchDebounceMs = 120 * SECOND,
            minHoldMs = 300 * SECOND,
            freezeOnFirstValid = false,
            fusionAllowed = true,
        ),

        // R3' · 血压：**照抄压力（STRESS）那一行的形状**（低频按需测量 ⇒ 滞回 / 锁定时长同压力）。
        //
        // ⚠⚠ **为什么照抄而不自创**：血压是「低频 + 按需测量」的生理量
        //   ⇒ 与压力同一类 ⇒ 切源滞回、切换锁定、来源偏好**逐项相同**
        //   ⇒ ⇒ **一份口径**（D-37：自创一套数值 = 两处会漂移）。
        //
        // ⚠ **本轮没有血压产出** ⇒ 这一行**不产生实际仲裁**（无候选源 ⇒ 仲裁输出空，
        //   **绝不 0 冒充**）；它先在体系里**占住位置**，等真机验证驱动口径后直接生效。
        // ⚠⚠ **双值 ⇒ 本轮不落库**（收缩压 + 舒张压装不下 `health_sample` 的标量形状）。
        MetricClass.BLOOD_PRESSURE to ArbitrationRule(
            metric = MetricClass.BLOOD_PRESSURE,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.WEARABLE_ONLY,
            switchDebounceMs = 120 * SECOND,
            minHoldMs = 300 * SECOND,
            freezeOnFirstValid = false,
            fusionAllowed = true,
        ),

        // R3 · 睡眠：**不进入数值仲裁引擎**（PRD §6.11.3 / DEV §9.3 D-125 ①）⇒ 走**区间仲裁**。
        //
        // ⚠⚠ **为什么**：数值仲裁的 EXCLUSIVE（独占）语义 = 「只有 priority[0] 有数据才有输出」
        //   ⇒ **第二个来源的睡眠会被直接丢掉**
        //   ⇒ 与「多源睡眠要融合」（区间切片 + 逐片择优，`domain.mergeSleepNights`）**直接冲突**
        //   ⇒ ⇒ 睡眠**不进**数值仲裁（它压根不进仲裁引擎：那行是**历史占位**）。
        //
        // ⚠⚠ **这一行的标志位是历史占位、不生效**（strategy / sourcePreference / fusionAllowed
        //   等**一律保持原值**）：睡眠**不经过**仲裁引擎 ⇒ 这些标志**没人读**
        //   ⇒ 改成别的值只会「与族契约打架」（设备属性族用 PER_DEVICE）
        //   且可能被界面格式测试按**旧值**钉住 ⇒ ⇒ **只补 KDoc、不动标志位**。
        //   ⚠⚠ **任何生效逻辑都不得消费它**（审查修复：STD-3-12）—— 睡眠的合并走
        //   `domain.mergeSleepNights`（区间仲裁），**不是**这张表。
        MetricClass.SLEEP to ArbitrationRule(
            metric = MetricClass.SLEEP,
            strategy = ArbitrationStrategy.EXCLUSIVE,
            sourcePreference = SourcePreference.WEARABLE_ONLY,
            switchDebounceMs = ArbitrationRule.NEVER_EXPIRES_MS,
            minHoldMs = 0L,
            freezeOnFirstValid = false,
            fusionAllowed = false,
        ),

        // R4 · 设备电量：设备属性 ⇒ PER_DEVICE（不可配置），不回退、不融合
        MetricClass.BATTERY to ArbitrationRule(
            metric = MetricClass.BATTERY,
            strategy = ArbitrationStrategy.PER_DEVICE,
            sourcePreference = SourcePreference.NONE,
            switchDebounceMs = ArbitrationRule.NEVER_EXPIRES_MS,
            minHoldMs = 0L,
            freezeOnFirstValid = false,
            fusionAllowed = false,
        ),

        // R4 · 设备信息：设备属性 ⇒ PER_DEVICE（不可配置），不回退、不融合
        MetricClass.DEVICE_INFO to ArbitrationRule(
            metric = MetricClass.DEVICE_INFO,
            strategy = ArbitrationStrategy.PER_DEVICE,
            sourcePreference = SourcePreference.NONE,
            switchDebounceMs = ArbitrationRule.NEVER_EXPIRES_MS,
            minHoldMs = 0L,
            freezeOnFirstValid = false,
            fusionAllowed = false,
        ),

        // R6 · 气压：手表戴在手腕上 ⇒ 体温加热气压计 ⇒ 读数系统性偏高 ⇒ 手机气压计更可信
        MetricClass.PRESSURE to ArbitrationRule(
            metric = MetricClass.PRESSURE,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.PHONE_FIRST,
            switchDebounceMs = 30 * SECOND,
            minHoldMs = 120 * SECOND,
            freezeOnFirstValid = false,
            fusionAllowed = true,
        ),

        // R7 · 海拔：手机侧候选 = AltitudeFuser 的输出（既有口径）；不另设融合
        MetricClass.ALTITUDE to ArbitrationRule(
            metric = MetricClass.ALTITUDE,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.PHONE_FIRST,
            switchDebounceMs = 30 * SECOND,
            minHoldMs = 120 * SECOND,
            freezeOnFirstValid = false,
            fusionAllowed = true,
        ),

        // R8 · 爬升：可累加量 ⇒ 切源会让累计值跳变 ⇒ 整个记录期锁定；禁止融合
        MetricClass.ASCENT to ArbitrationRule(
            metric = MetricClass.ASCENT,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.PHONE_FIRST,
            switchDebounceMs = 60 * SECOND,
            minHoldMs = ArbitrationRule.HOLD_FOREVER_MS,
            freezeOnFirstValid = true,
            fusionAllowed = false,
        ),

        // R5 · 步数：可累加量 ⇒ 设备优先 + 整个记录期锁定；禁止融合（两源相加 = 重复计数）
        MetricClass.STEPS to ArbitrationRule(
            metric = MetricClass.STEPS,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.WEARABLE_FIRST,
            switchDebounceMs = 60 * SECOND,
            minHoldMs = ArbitrationRule.HOLD_FOREVER_MS,
            freezeOnFirstValid = true,
            fusionAllowed = false,
        ),

        // R5' · 活动距离：与步数同源同性质（可累加量）⇒ 同规则（设备优先 + 锁定 + 不融合）
        //   ⚠ **不是行程的 GPS 轨迹长度** —— 不同的物理量、不同的界面上下文 ⇒ 不合并、不互算（D-37）
        MetricClass.DISTANCE to ArbitrationRule(
            metric = MetricClass.DISTANCE,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.WEARABLE_FIRST,
            switchDebounceMs = 60 * SECOND,
            minHoldMs = ArbitrationRule.HOLD_FOREVER_MS,
            freezeOnFirstValid = true,
            fusionAllowed = false,
        ),

        // R5'' · 活动卡路里：同 R5'（可累加量 ⇒ 设备优先 + 锁定 + 不融合）
        MetricClass.CALORIES to ArbitrationRule(
            metric = MetricClass.CALORIES,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.WEARABLE_FIRST,
            switchDebounceMs = 60 * SECOND,
            minHoldMs = ArbitrationRule.HOLD_FOREVER_MS,
            freezeOnFirstValid = true,
            fusionAllowed = false,
        ),

        // R9 · 配速：手机 GPS 链与轨迹/地图/海拔同一坐标系 ⇒ 手机优先
        MetricClass.PACE to ArbitrationRule(
            metric = MetricClass.PACE,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.PHONE_FIRST,
            switchDebounceMs = 30 * SECOND,
            minHoldMs = 120 * SECOND,
            freezeOnFirstValid = false,
            fusionAllowed = true,
        ),

        // R9 · 速度：同配速
        MetricClass.SPEED to ArbitrationRule(
            metric = MetricClass.SPEED,
            strategy = ArbitrationStrategy.FALLBACK,
            sourcePreference = SourcePreference.PHONE_FIRST,
            switchDebounceMs = 30 * SECOND,
            minHoldMs = 120 * SECOND,
            freezeOnFirstValid = false,
            fusionAllowed = true,
        ),
    )

    /**
     * 取某数据类的缺省规则。
     *
     * ⚠ **睡眠也在表里**（那行是**历史占位**）—— 睡眠**不进入数值仲裁引擎**
     *   （PRD §6.11.3 / DEV §9.3 **D-125** ① ⇒ 走区间仲裁 `domain.mergeSleepNights`），
     *   但**必须能查得到** ⇒ 否则逐项查询的调用方会崩（见上表的说明）。
     *
     * @throws NoSuchElementException 规则表里没有该数据类（**不该发生**：规则表覆盖全部数据类）。
     */
    fun ruleFor(metric: MetricClass): ArbitrationRule = rules.getValue(metric)
}
