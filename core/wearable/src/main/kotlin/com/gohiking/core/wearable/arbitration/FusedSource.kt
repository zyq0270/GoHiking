package com.gohiking.core.wearable.arbitration

/**
 * **融合（汇总）源** —— 多源融合（[ArbitrationStrategy.MEDIAN_FUSE] / [ArbitrationStrategy.MAX_FUSE] /
 * [ArbitrationStrategy.MIN_FUSE]）产出值的**独立来源身份**。
 *
 * ## 为什么融合值要自成一个来源
 *
 * ⚠ 融合出的值是**几个源共同产出的那个数**（"这 3 个设备读数的中位数 / 最大值 / 最小值"），
 *   **不是任何一台设备读出来的数** ⇒ 挂在某个贡献源名下就是**谎报来源**：
 *   界面会把它显示成「源 A 的值」，用户以为那就是 A 测的 ⇒ 比数值本身更糟。
 * ⚠ 所有者裁定（2026-11-19）：「**这个汇总值也算是来源的一种**」⇒ 图例里把「汇总」单列一条。
 *
 * ## 身份长什么样
 *
 * wire 串 = `FUSED|fused||median`（四段：`KIND|vendorId|deviceId|channel`）：
 * * - `kind = [SourceKind.FUSED]`；
 * * - `vendorId = "fused"`（**不是**任何贡献源的厂商段：贡献源是 "phone" / "jring" /
 *   "huawei-watch" / "standard-hrs"…）；
 * * - `deviceId = null`（**融合源不是任何一台设备** ⇒ 没有设备号）；
 * * - `channel = "median"`（**融合方法** = 中位数；不是传感器通道 ⇒ 与贡献源的通道名不撞）。
 *
 * ⚠ 因此 `FUSED|fused||median` **不可能**等于任何一个贡献源的 wire 串 ⇒
 *   界面只要看 `kind` 就能认出「这是汇总值」，不需要再猜。
 *
 * ## ⚠ 三个融合方法 = 三个**不同**的身份（wire 串第 4 段 = 方法名）
 *
 * | 方法 | wire 串 | 用途 |
 * |---|---|---|
 * | 中位数 | `FUSED|fused||median` | 既有；⚠ **已落库 ⇒ 一个字都不许改** |
 * | 最大值 | `FUSED|fused||max` | 某个源不报数 / 报 0 时取那个真实值 |
 * | 最小值 | `FUSED|fused||min` | 取最保守的那个值 |
 *
 * ⚠ 三者的 `vendorId` / `deviceId` / `deviceName` **完全一样** ⇒ 只有 `channel` 不同
 *   ⇒ 界面靠**第 4 段**分档显示（「汇总（中位数）」/「汇总（最大值）」/「汇总（最小值）」）。
 *
 * ## 显示名
 *
 * ⚠ **wearable 层是纯领域层**（不依赖 `core:resources` ⇒ 没有 `R.string` 可用）
 *   ⇒ 这里**只产出身份**，`displayName` **留空串** ⇒ 「本地化交给 UI 层」：
 *   UI 按 `kind == [SourceKind.FUSED]` + `channel`（方法名）取本地化文案。
 * ⚠ 留空串而不是写死一句中文 / 英文：写死的字符串会被当**显示名快照**落库（`toSampleSource()`），
 *   于是「汇总」会变成一条**不可翻译**的死文案 ⇒ 违反「来源名要本地化」。
 *   留空 ⇒ `toSampleSource()` 归一成 `sourceName = null` ⇒ 界面拿不到快照时
 *   **不显示那一行**（而不是显示一句生硬的英文）。
 *
 * ## ⚠⚠⚠ **融合身份与策略（待 DEV §9.3 登记）**（审查修复：STD-3-06）
 *
 * ⚠⚠ **本文件的融合源身份（[SourceKind.FUSED] + wire `FUSED|fused||median|max|min`）
 * 与 [DefaultArbitrationRules] 的 `MAX_FUSE` / `MIN_FUSE` 策略**（连同
 * [FusionMethod] 的取值口径）**尚未在 DEV §9.3 登记 D-nn**
 * ⇒ ⇒ 违反 CONTRIBUTING §2 规则 3 ⇒ ⇒ **待登记**。
 *
 * | 决定 | 当前取值 | 来源 / 依据 | 性质 |
 * |---|---|---|---|
 * | 融合源类别 | [SourceKind.FUSED] | 所有者裁定 2026-11-19：「这个汇总值也算是来源的一种」 | 产品裁定 |
 * | wire 厂商段 | `fused` | 同上（⚠ **不是**任何贡献源的厂商段） | 协议 |
 * | wire 设备段 | 空（`null`） | 融合源**不是任何一台设备** | 协议 |
 * | wire 通道段 = 方法名 | `median` / `max` / `min` | [FusionMethod.channel] | 协议 |
 * | 中位数身份 `FUSED|fused||median` | [FusedSource.ID] / [REF] | ⚠ **已落库 ⇒ 一个字节都不许改** | 协议（冻结） |
 * | 最大值身份 `FUSED|fused||max` | [FusedSource.MAX_ID] / [MAX_REF] | PRD v1.54 ①（所有者 2026-11-19 指示） | 协议 |
 * | 最小值身份 `FUSED|fused||min` | [FusedSource.MIN_ID] / [MIN_REF] | PRD v1.54 ① | 协议 |
 * | 三种融合方法 = **中位数 / 最大值 / 最小值** | [FusionMethod] | PRD v1.54 ① | 产品裁定 |
 * | **绝不做算术平均**（G2） | [FusionMethod]（无 AVERAGE） | PRD §6.11.3 四条通用规则 ① | 红线 |
 * | 融合**缺省关** | 缺省策略 = `FALLBACK`（⇒ 无 [FusionMethod]） | PRD §6.11.3 缺省规则表「融合 = 关」 | 红线 |
 * | 融合**总闸** | [ArbitrationRule.fusionAllowed] | PRD v1.54 ① | 产品裁定 |
 * | 融合值的来源身份 | 融合源（**不是**贡献源） | 所有者裁定 2026-11-19 | 产品裁定 |
 *
 * ⚠ **登记时要写清的**：① 上面每一项的**取值与依据**；② **中位数 wire 串已冻结**
 * （老数据一个字都不能改）；③ 「**绝不做算术平均**」与「**缺省不融合**」两条红线。
 */
object FusedSource {

    /** 融合源的厂商段（wire 协议）。 */
    const val VENDOR_ID: String = "fused"

    /** 融合方法 = **中位数**（wire 协议的通道段；G2：绝不做算术平均）。 */
    const val MEDIAN_CHANNEL: String = "median"

    /** 融合方法 = **最大值**（wire 协议的通道段；应对「某个源不报数 / 报 0」）。 */
    const val MAX_CHANNEL: String = "max"

    /** 融合方法 = **最小值**（wire 协议的通道段；取最保守的那个值）。 */
    const val MIN_CHANNEL: String = "min"

    /**
     * 融合源的**稳定标识**（= wire 串的那四段）。
     *
     * ⚠ 与 [DataSourceRef.id] 同口径 ⇒ 落库的 `sourceId` 列就是它。
     */
    val ID: DataSourceId = DataSourceId(
        kind = SourceKind.FUSED,
        vendorId = VENDOR_ID,
        deviceId = null,
        channel = MEDIAN_CHANNEL,
    )

    /**
     * 融合源的**完整身份**（对外报出的来源）。
     *
     * ⚠ `deviceName = null`（不是设备）；`displayName = ""`（本地化在 UI 层做，见类注释）。
     */
    val REF: DataSourceRef = DataSourceRef(
        kind = SourceKind.FUSED,
        vendorId = VENDOR_ID,
        deviceId = null,
        deviceName = null,
        channel = MEDIAN_CHANNEL,
        displayName = "",
    )

    /** 「取最大值」融合源的**稳定标识**（wire `FUSED|fused||max`）。 */
    val MAX_ID: DataSourceId = DataSourceId(
        kind = SourceKind.FUSED,
        vendorId = VENDOR_ID,
        deviceId = null,
        channel = MAX_CHANNEL,
    )

    /** 「取最大值」融合源的**完整身份**（对外报出的来源）。 */
    val MAX_REF: DataSourceRef = DataSourceRef(
        kind = SourceKind.FUSED,
        vendorId = VENDOR_ID,
        deviceId = null,
        deviceName = null,
        channel = MAX_CHANNEL,
        displayName = "",
    )

    /** 「取最小值」融合源的**稳定标识**（wire `FUSED|fused||min`）。 */
    val MIN_ID: DataSourceId = DataSourceId(
        kind = SourceKind.FUSED,
        vendorId = VENDOR_ID,
        deviceId = null,
        channel = MIN_CHANNEL,
    )

    /** 「取最小值」融合源的**完整身份**（对外报出的来源）。 */
    val MIN_REF: DataSourceRef = DataSourceRef(
        kind = SourceKind.FUSED,
        vendorId = VENDOR_ID,
        deviceId = null,
        deviceName = null,
        channel = MIN_CHANNEL,
        displayName = "",
    )
}

/**
 * **融合方法** —— 多源融合的**取值口径**（以及它对应的融合源身份）。
 *
 * ⚠ 这是「怎么合并」的**唯一一处口径**（引擎按它取值、界面按它分档显示 ⇒ 别处不要再写一份）。
 * ⚠ `channel` = wire 串的**第 4 段** ⇒ 三个方法 ⇒ 三个**互不相同**的融合源身份
 *   ⇒ 老数据（`FUSED|fused||median`）**不受影响**（它照常解析、照常显示）。
 */
enum class FusionMethod(val channel: String) {

    /** **中位数**（wire `FUSED|fused||median`；⚠ 已落库 ⇒ 通道名不许改）。 */
    MEDIAN(FusedSource.MEDIAN_CHANNEL),

    /** **最大值**（wire `FUSED|fused||max`；某个源不报数 / 报 0 时用它）。 */
    MAX(FusedSource.MAX_CHANNEL),

    /** **最小值**（wire `FUSED|fused||min`；取最保守的那个值）。 */
    MIN(FusedSource.MIN_CHANNEL),

    ;

    /**
     * 该方法对应的**融合源身份**（对外报出来源用）。
     *
     * ⚠ 融合值**不是任何一台设备**读出来的 ⇒ 身份独立（见 [FusedSource] 的类注释）。
     */
    val fusedSource: DataSourceRef
        get() = when (this) {
            MEDIAN -> FusedSource.REF
            MAX -> FusedSource.MAX_REF
            MIN -> FusedSource.MIN_REF
        }
}

/**
 * 该来源是不是**融合（汇总）源**（UI 层判图例用）。
 *
 * ⚠ 这是 UI 层认出「汇总值」的**唯一判据** ⇒ 认它**只看类别**（不看 vendorId / channel），
 *   免得 UI 侧再抄一份字符串常量（抄错了就是「静默不生效」）。
 */
val DataSourceId.isFused: Boolean get() = kind == SourceKind.FUSED
