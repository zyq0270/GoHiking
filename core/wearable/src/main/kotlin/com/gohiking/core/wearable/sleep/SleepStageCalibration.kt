package com.gohiking.core.wearable.sleep

/**
 * **睡眠阶段的标定状态** —— **显式**的「已标定 / 未标定」（红线：不编数据）。
 *
 * ## ⚠⚠ 为什么必须是**显式状态**，不能靠「阈值是不是 0」去猜
 *
 * - `0` 是一个**合法的**阈值取值（= 「所有分钟都算深睡」这种极端配置）；
 * - 「阈值忘了填」与「阈值就填 0」在数值上完全撞车；
 * ⇒ ⇒ 所以**单独有一个状态字段**（[SleepStageCalibration.state]）⇒ ⇒
 * ⇒ ⇒ **未标定 ⇒ 一律不产出标量、不产出阶段**（阶段 = `null`）。
 *
 * ## ⚠ 状态**不替代** `null` 语义
 *
 * - [SleepStageCalibration.weights] = `null` ⇒ **权重没标定** ⇒ 合成器不产出标量；
 * - [SleepStageCalibration.thresholds] = `null` ⇒ **阈值没标定** ⇒ 分档器不产出阶段；
 * - 两者**都**要求 [SleepCalibrationState.CALIBRATED] ⇒ ⇒ **「状态」是总闸**，
 *   `null` 是「这一项还没填」的局部记账。
 */
enum class SleepCalibrationState {
    /** ⚠ **未标定**（默认值）⇒ **不产出标量、不产出阶段**（界面走「无阶段」降级形态）。 */
    UNCALIBRATED,

    /** ✅ **已标定**（权重 + 阈值都到位）⇒ 可以产出标量与阶段。 */
    CALIBRATED,
}

/**
 * **体动特征的来源**（可配置 ⇒ 可替换）。
 *
 * ## ⚠⚠ 为什么有两条路
 *
 * | 来源 | 依据 | 风险 |
 * |---|---|---|
 * | [ACC_STATUS_BITS] | 【实证】ACC `status`(u16) = **16 个 4 秒体动位** | ⚠ **位的极性**是【推断】⇒ 参数化 |
 * | [PPG_ARTIFACT] | 【推断】PPG 的**运动伪迹** | ⚠⚠ **本轮不实现**（见下） |
 *
 * ⚠ [ACC_STATUS_BITS] 的依据 = 取证报告 `SLEEP-STAGE.md` §1.2 / §1.3；
 * ⚠ 它的位极性**必须显式选择** ⇒ ⇒ 用 [ActivityBitPolarity] 参数化
 *   （[ActivityBitPolarity.BIT_SET_IS_ACTIVE] = 【推断·高置信】位 = 1 ⇒ 有体动）。
 */
enum class ActivitySource {
    /** 【实证】ACC `status` 位图（16 × 4 秒）。 */
    ACC_STATUS_BITS,

    /**
     * 【推断】PPG 运动伪迹。
     *
     * ## ⚠⚠ **本轮不实现**（选它 ⇒ 体动特征恒为 `null`）
     *
     * - 原实现靠的是「**连续波形**减去平滑曲线后的残差能量」；
     * - ⚠ 但【实证】华为表的 PPG 载荷是**逐峰列表**、**没有连续波形**
     *   ⇒ ⇒ 残差能量**算不出来** ⇒ ⇒ 选这个来源 ⇒ **体动特征 = `null`（不可用）**；
     * - ⇒ ⇒ 保留枚举是为了**不破坏既有 API**（将来若有连续波形再实现）。
     */
    PPG_ARTIFACT,
}

/**
 * **ACC `status` 位的极性** —— ⚠ **【未知】，待真机标定**。
 *
 * ## ⚠⚠ 这是一个**必须显式选择**的未知量
 *
 * - 【实证】结构确定：`status`(u16) 是 **16 个 4 秒窗口的位图**，MSB 在前（覆盖 64 秒）；
 * - 【推断·高置信】**极性**：`1` = 该 4 秒窗口**有体动**、`0` = 静止
 *   （依据：空洞补 0 = 「没观测到运动」、CPC 接口名 `add_act`、深睡必须低活动）；
 * - ⚠ 但**没有字节级证据**（SLEEP-STAGE.md §1.5 / §6-U1 列的**最高优先级验证项**）。
 *
 * ⇒ ⇒ **不写死** ⇒ ⇒ 做成枚举参数（[SleepStageCalibration.activityBitPolarity]）
 * ⇒ ⇒ 并且**是否已用真机验证过**也是显式字段
 * （[SleepStageCalibration.activityPolarityVerified]）。
 */
enum class ActivityBitPolarity {
    /** 【推断·高置信】位 = `1` ⇒ 该 4 秒窗口**有体动**。 */
    BIT_SET_IS_ACTIVE,

    /** 位 = `0` ⇒ 该 4 秒窗口**有体动**（极性相反 ⇒ 真机验证失败时切这个）。 */
    BIT_CLEAR_IS_ACTIVE,
}

/**
 * **ACC `status` 位的读取顺序** —— 【实证】MSB 在前（= 时间在左）。
 *
 * 【实证】官方 `OneDataIntoCpc::Add(const AccProtocol&)` 按 `bit15 → bit0` 依次
 * 追加 16 个 4 秒格（SLEEP-STAGE.md §1.2）⇒ ⇒ **默认 [MSB_FIRST]**。
 *
 * ⚠ 保留 [LSB_FIRST] 只是为了「真机对不上时可以换」——**不是**因为我们怀疑它。
 */
enum class ActivityBitOrder {
    /** 【实证】`bit15` = 最早（+0 秒）、`bit0` = 最晚（+60 秒）。 */
    MSB_FIRST,

    /** ⚠ `bit0` = 最早（真机对不上时的备用口径）。 */
    LSB_FIRST,
}

/**
 * **PPG 峰检测 / HRV 提取的参数**（可配置 ⇒ 可替换）。
 *
 * ## ⚠ 这些是**信号处理参数**，不是「阶段阈值」
 *
 * ⚠⚠ **红线一**：不许给「看起来合理」的**阶段阈值**默认值
 * ⇒ ⇒ 这里给默认值的是**信号处理参数**（平滑窗、峰阈值比例、心率合理区间…）
 * ⇒ ⇒ 它们**只影响特征怎么算**，**不影响**「算不算得睡」⇒ ⇒
 * ⇒ ⇒ **不构成编造阶段**。
 */
data class PpgDetectionParams(
    /**
     * **心率合理下限（bpm）** —— 低于此值 ⇒ 该分钟的 HRV **不可用**（红线三）。
     *
     * ⚠ 【推断】成人静息心率的下界；低于 30 bpm 基本是**漏检了心搏**而不是真的慢。
     */
    val minHeartRateBpm: Double = 30.0,

    /**
     * **心率合理上界（bpm）** —— 高于此值 ⇒ 该分钟的 HRV **不可用**（红线三）。
     *
     * ⚠ 【推断】成人清醒时的常见上限；再高基本是**运动伪迹**或**心律失常**。
     */
    val maxHeartRateBpm: Double = 220.0,

    /**
     * **检测用的心率上界（bpm）** —— 只用于**算峰间距（不应期）**。
     *
     * ⚠⚠ **必须比 [maxHeartRateBpm] 大**：否则「真的过快」的信号会被**混叠**成
     * 一个「看起来正常」的心率（每 N 个搏动只检出 1 个）⇒ ⇒ **那就成了编数据**。
     * ⇒ ⇒ 这里留出余量，让过快的信号**能被解出来**，再由合理性检查**判为不可用**。
     */
    val detectionMaxHeartRateBpm: Double = 260.0,

    /**
     * **平滑窗 = 采样率 ÷ 本值（采样点，取整）**。
     *
     * ⚠ 【推断】平滑是为了压掉传感器噪声（不做平滑 ⇒ 毛刺会被当成峰）。
     */
    val smoothingDivisor: Int = 10,

    /**
     * **峰阈值比例** —— 阈值 = `min + 本值 × (max − min)`。
     *
     * ⚠ 【推断】经典做法：阈值取「幅度动态范围」的一个比例。
     */
    val peakThresholdFactor: Double = 0.35,

    /**
     **幅度动态范围下限** —— 波形 `max − min` 低于此值 ⇒ **没有有效脉搏** ⇒ 不可用。
     *
     * ⚠ 【推断】平线 / 噪声底 ⇒ 检不出峰 ⇒ **判为不可用，而不是判成「心率 0」**。
     */
    val minDynamicRange: Double = 1.0,

    /**
     * **该分钟的 PPG 覆盖率下限（0..1）** —— 低于此值 ⇒ 该分钟的 HRV **不可用**。
     *
     * ⚠ 【推断】只覆盖半分钟的 PPG 算出来的 HRV 代表性不足 ⇒ ⇒ **宁可不给**。
     *
     * ⚠⚠ **遗留**：这是**连续波形**路径特有的概念；**峰列表路径不用它**
     * （峰列表的可用性判据是「峰数 + RR 合理区间」，见 `PpgPeakMetrics`）。
     */
    val minMinuteCoverage: Double = 0.5,

    /**
     * **RR 间期的合理下限（毫秒）** —— 低于此值 ⇒ **该分钟整体不可用**。
     *
     * ⚠ 【推断】200 bpm；比它更短 ⇒ 要么是**漏检**、要么是**噪声峰**。
     * ⚠⚠ **判据可配置**：真机标定时若发现「误杀真实数据」⇒ ⇒ **放宽这里**
     * （⚠ 但放宽 = 放水 ⇒ 要有依据）。
     */
    val minRrIntervalMs: Double = 300.0,

    /**
     * **RR 间期的合理上界（毫秒）** —— 高于此值 ⇒ **该分钟整体不可用**。
     *
     * ⚠ 【推断】30 bpm；比它更长 ⇒ 要么是**漏拍**、要么是**信噪比太差**。
     */
    val maxRrIntervalMs: Double = 2000.0,

    /**
     * **运动伪迹的归一化尺度** —— 仅用于 [ActivitySource.PPG_ARTIFACT]。
     *
     * ⚠ 【未知】PPG 伪迹能量与「体动量」的比例关系**没有依据** ⇒ ⇒
     * ⇒ 【推断】给一个保守的默认，**真机标定时必须重标**。
     *
     * ⚠⚠ **遗留**：[ActivitySource.PPG_ARTIFACT] 本轮**不实现**（没有连续波形）
     * ⇒ ⇒ 本字段当前**不被读取**。
     */
    val artifactScale: Double = 0.5,
)

/**
 * **标量合成器的权重**（= 标定量 `W`）。
 *
 * ## ⭐ 公式（SLEEP-STAGE.md §3.5 的可实现版）
 *
 * ```
 * 深度因子(RMSSD) = 1 − min(1, RMSSD / rmssdReferenceMs)      // 低 RMSSD ⇒ 更深
 * 深度因子(HR)    = 1 − min(1, HR    / heartRateReferenceBpm)  // 低 HR    ⇒ 更深
 *
 * score = baseScore
 *       − activityWeight    × activityRatio     // 体动越多 ⇒ 分越低
 *       + rmssdWeight       × 深度因子(RMSSD)
 *       + heartRateWeight   × 深度因子(HR)
 * score = clamp(1, 100, round(score))          // 区间内至少 1（硬约束二）
 * ```
 *
 * ## ⚠⚠ 方向说明（「HRV 越「睡着样」⇒ 标量越大」到底是什么意思）
 *
 * ⚠ **本实现沿用取证报告 §3.5 的方向**：`RMSSD` **越低** ⇒ 深度分**越高**
 * （【推断】深睡 = 副交感主导 ⇒ 自主神经张力高 ⇒ HRV 下降）。
 * ⇒ ⇒ **这与「HRV 越丰富 = 越深」的直觉相反** ⇒ ⇒ **必须真机标定验证**
 * （SLEEP-STAGE.md §6-U2：这是我们**精度上限**的所在）。
 *
 * ## ⚠⚠ **没有默认值**（红线一）
 *
 * ⚠ 权重**必须**由真机标定后显式填进来 ⇒ ⇒ 构造参数**一律不给默认**。
 */
data class SleepDepthWeights(
    /** **基准分**（区间内、零体动、没有任何 HRV 贡献时的起点；0..100）。 */
    val baseScore: Int,

    /** **体动权重**（体动越多 ⇒ 标量越小；≥ 0）。 */
    val activityWeight: Double,

    /** **RMSSD 权重**（≥ 0）。 */
    val rmssdWeight: Double,

    /** **心率权重**（≥ 0）。 */
    val heartRateWeight: Double,

    /** **RMSSD 归一化参考值（毫秒）** —— `RMSSD ≥ 本值` ⇒ 深度因子为 0。 */
    val rmssdReferenceMs: Double,

    /** **心率归一化参考值（bpm）** —— `HR ≥ 本值` ⇒ 深度因子为 0。 */
    val heartRateReferenceBpm: Double,

    /**
     * **是否要求特征齐全**（默认 `false` = 缺项就少一项贡献）。
     *
     * ⚠ `false` ⇒ 某个特征算不出来时，**该项不参与**（**不是**用 0 冒充）。
     * ⚠ `true` ⇒ 只要有一个特征不可用 ⇒ **整个标量不可用**（更保守）。
     */
    val strictFeatures: Boolean = false,
)

/**
 * **阶段阈值**（= 标定量 `T_DEEP` / `T_LIGHT`）。
 *
 * ## ⚠⚠ **不许直接搬戒指的 `80` / `1`**（SLEEP-STAGE.md §3.6 / §3.9①）
 *
 * - 戒指的标量是**设备固件**算的；我们的标量是**我们自己用 ACC + PPG 现造的**
 *   ⇒ ⇒ 两个标量的量纲与分布**毫无可比性** ⇒ ⇒ `80` 在我们这边可能只是「刚睡下」。
 *
 * ## ⚠ 分档口径（结构照抄戒指，数值必须标定）
 *
 * ```
 * score ≤ 0                 ⇒ AWAKE（区间外 ⇒ 硬约束一：0 = 醒）
 * score ≥ deepThreshold     ⇒ DEEP
 * score ≥ lightThreshold    ⇒ LIGHT
 * 其余（区间内但分很低）      ⇒ AWAKE（区间内醒来 —— 官方也是这一档）
 * ```
 *
 * ⚠ **永远不产出 `REM`**（红线二）—— 见 `SleepStageClassifier`。
 */
data class SleepStageThresholds(
    /** **深睡阈值**（`score ≥ 本值` ⇒ `DEEP`；1..100）。 */
    val deepThreshold: Int,

    /** **浅睡阈值**（`score ≥ 本值` ⇒ `LIGHT`；1..100 且 ≤ [deepThreshold]）。 */
    val lightThreshold: Int,
) {
    /**
     * 阈值本身**是否合法**（`1 ≤ light ≤ deep ≤ 100`）。
     *
     * ⚠ 非法 ⇒ 分档器**不产出阶段**（红线一：宁可不给，也不给一个瞎编的档）。
     */
    val isValid: Boolean
        get() = lightThreshold in 1..100 && deepThreshold in lightThreshold..100
}

/**
 * **睡眠阶段的标定配置** —— 权重 + 阈值 + 采样率 + 体动位选择 + **是否已标定**。
 *
 * ## ⭐ 这一个对象是**整条链路的总闸**
 *
 * ```
 * 特征提取 → 标量合成 → 阈值分档 → 阶段
 *    ↑            ↑          ↑
 * 采样率/位选择   权重        阈值
 * ```
 *
 * ⚠ **两处都要到位，链路才走得通**：
 * - 权重未标定 ⇒ **不产出标量**（⇒ ⇒ 也就不产出阶段）；
 * - 阈值未标定 ⇒ **不产出阶段**（`stage = null`）。
 *
 * ⚠ **采样率不再是链路的一环**（⚠ 已废弃 ⇒ 见 [ppgSampleRateHz]）。
 *
 * ## ⚠ 默认值 = **未标定**
 *
 * [uncalibrated] 给的就是「什么都没标定」的状态 ⇒ ⇒ **默认永远不产出阶段**。
 *
 * ## ⭐ 标定清单（**要标的量，一律留空**）
 *
 * | # | 要标的量 | 落在哪 | 标定顺序 |
 * |---|---|---|---|
 * | 1 | ~~**PPG 采样率**~~ | ~~[ppgSampleRateHz]~~ | ⚠ **已废弃**（峰列表自带 10 ms 量化 ⇒ 采样率**不需要配置**） |
 * | 2 | **ACC 位的极性** | [activityBitPolarity] + [activityPolarityVerified] | **第 1 步**（先确认 1 = 有体动） |
 * | 3 | **体动权重** `w_act` | [SleepDepthWeights.activityWeight] | **第 2 步**（先标「醒 vs 睡」） |
 * | 4 | **RMSSD 权重 / 参考值** | [SleepDepthWeights.rmssdWeight] / [rmssdReferenceMs] | **第 3 步**（再标「浅 vs 深」） |
 * | 5 | **心率权重 / 参考值** | [SleepDepthWeights.heartRateWeight] / [heartRateReferenceBpm] | **第 3 步** |
 * | 6 | **醒/睡阈值** | [SleepStageThresholds.lightThreshold] | **第 2 步之后** |
 * | 7 | **浅/深阈值** | [SleepStageThresholds.deepThreshold] | **第 3 步之后** |
 * | 8 | **RR 合理区间**（若误杀真实数据） | [PpgDetectionParams.minRrIntervalMs] / [maxRrIntervalMs] | **第 3 步**（看着诊断表调） |
 *
 * ## ⚠⚠ **参数与阈值的来源（待 DEV §9.3 登记）**（审查修复：STD-3-04）
 *
 * ⚠⚠ **本文件的算法、阈值与权重参数**（= 上面「标定清单」八项 + [PpgDetectionParams]
 *   的信号处理参数 + [SleepDepthWeights] 的公式与方向 + [SleepStageThresholds] 的分档口径）
 *   **尚未在 DEV §9.3 登记 D-nn** ⇒ ⇒ 违反 CONTRIBUTING §2 规则 3 ⇒ ⇒ **待登记**。
 *
 * | 参数 | 当前取值 | 来源 / 依据 | 性质 |
 * |---|---|---|---|
 * | 深度方向（RMSSD **越低** ⇒ 深度分**越高**） | — | 取证报告 `SLEEP-STAGE.md` §3.5（【推断】） | ⚠ **必须真机标定验证**（§6-U2） |
 * | 标量区间 `1..100` | [SleepDepthScalarSynthesizer.MIN_SCORE] / `MAX_SCORE` | 取证报告 §3.5 硬约束二 | 结构性 |
 * | `baseScore` / 三个权重 / 两个参考值 | **无默认**（必填） | 真机标定 | 红线一 |
 * | 醒/睡、浅/深阈值 | **无默认**（必填） | 真机标定（§3.7 两段式拟合） | 红线一 |
 * | 阶段阈值**不许搬**戒指的 `80` / `1` | — | 取证报告 §3.6 / §3.9①（量纲不可比） | 红线 |
 * | **永不产 REM** | — | PRD v1.65 ㉛ / 取证报告 §0 / §3.8 | 红线二 |
 * | **只有体动 ⇒ 最多两档** | 深睡阈值之下 | PRD v1.66 ㉞ ① | 红线 |
 * | HR 合理区间 `30..220 bpm` | [PpgDetectionParams.minHeartRateBpm] / [maxHeartRateBpm] | 【推断】成人生理 | 信号处理参数 |
 * | 检测用 HR 上界 `260 bpm` | [PpgDetectionParams.detectionMaxHeartRateBpm] | 【推断】（须 > 合理上界） | 信号处理参数 |
 * | RR 合理区间 `300..2000 ms` | [PpgDetectionParams.minRrIntervalMs] / [maxRrIntervalMs] | 【推断】200 bpm / 30 bpm | 信号处理参数 |
 * | 平滑窗除数 `10` | [PpgDetectionParams.smoothingDivisor] | 【推断】 | 信号处理参数 |
 * | 峰阈值比例 `0.35` | [PpgDetectionParams.peakThresholdFactor] | 【推断】 | 信号处理参数 |
 * | 动态范围下限 `1.0` | [PpgDetectionParams.minDynamicRange] | 【推断】 | 信号处理参数 |
 * | 覆盖率下限 `0.5` | [PpgDetectionParams.minMinuteCoverage] | 【推断】（⚠ **遗留**：连续波形路径专有） | 信号处理参数 |
 * | ACC 位掩码 `0xFFFF` | [SleepStageCalibration.ALL_ACTIVITY_BITS] | 【实证】`status` 是 u16 | 结构 |
 * | ACC 位序 MSB 在前 | [ActivityBitOrder.MSB_FIRST] | 【实证】官方 `bit15 → bit0` | 结构 |
 * | ACC 位极性 | [ActivityBitPolarity.BIT_SET_IS_ACTIVE] | 【推断·高置信】（⚠ **待真机验证** = §6-U1） | ⚠ **未知量** |
 * | 严格模式缺特征 ⇒ 整个标量不可用 | [SleepDepthWeights.strictFeatures] = `false` | 取证报告 §3.5 | 策略 |
 *
 * ⚠⚠ **标定顺序不能乱**（取证报告 §3.7 的两段式拟合）：
 *
 * 1. **先标「醒 vs 睡」** —— 用 `act` 与官方阶段串（睡 = 浅/深、醒 = 非睡眠）算 ROC
 *    ⇒ 得到 [SleepStageThresholds.lightThreshold] 与 [SleepDepthWeights.activityWeight]；
 * 2. **再标「浅 vs 深」** —— 用 `rmssd` 与官方阶段串（浅 vs 深）⇒ 得到
 *    [SleepDepthWeights.rmssdWeight] / [rmssdReferenceMs]，
 *    并扫 [SleepStageThresholds.deepThreshold] 使「深睡连续段长度分布」最接近官方
 *    （官方口径：**连续 ≥ 4 分钟**才算一段深睡）。
 *
 * ## ⭐ 怎么用诊断器定阈值（**明天拿到真机文件**）
 *
 * 1. 跑 [SleepStageDiagnostics.buildReport]（真机的 `sleep_state.bin` + `sleep_data.bin`）；
 * 2. **先看 `act` 列** —— 与官方阶段串对齐，确认「1 = 有体动」（U1）并定 [activityBitPolarity]；
 * 3. **再看 `hr` / `rmssd` / `sdnn` 列** —— 看它们在「官方浅睡」与「官方深睡」两段上的分布差
 *    ⇒ ⇒ 定 [SleepDepthWeights.rmssdWeight] / [rmssdReferenceMs]；
 * 4. **最后定阈值** —— 把权重填进 [SleepDepthWeights]、把阈值填进 [SleepStageThresholds]，
 *    把 [state] 改成 [SleepCalibrationState.CALIBRATED]；
 * 5. **回归自检** —— 对比「深睡 / 浅睡 / 清醒」的总时长与官方同口径统计，记录偏差。
 *
 * ⚠ **登记时要写清的**：① 上面每一项的**取值与依据**；② 哪些是**红线**（不许改）；
 * ③ 哪些是**未知量**（待真机标定）；④ **未标定 ⇒ 恒不产出阶段**这条总闸。
 */
data class SleepStageCalibration(
    /** **标定状态**（总闸）。 */
    val state: SleepCalibrationState,

    /**
     * **PPG 采样率（Hz）** —— ⚠⚠ **已废弃（不再需要配置）**。
     *
     * ## ⚠⚠ 为什么废弃
     *
     * - 【实证】华为表的 PPG 载荷是**逐峰列表**，**峰时刻自带 10 ms 量化**
     *   （取证报告 `SLEEP-PPG.md` §3.5 / §3.7）⇒ ⇒ **采样率不再需要外部配置**；
     * - ⇒ ⇒ **特征链不再读取本字段** ⇒ ⇒ 标定时**不用再填它**；
     * - ⇒ ⇒ **保留字段**只是为了**不破坏既有调用方 API**（`copy()` / 构造参数）。
     *
     * @see PpgDetectionParams.minRrIntervalMs 真正需要标的是 RR 合理区间
     */
    val ppgSampleRateHz: Int?,

    /** **体动来源**。 */
    val activitySource: ActivitySource,

    /**
     * **体动位的位掩码** —— 只统计**被选中**的位（= 「把位的选取做成参数」）。
     *
     * ⚠ 【实证】默认**全部 16 位**都是 4 秒体动格（SLEEP-STAGE.md §1.3）
     * ⇒ ⇒ 掩码只是「真机对不上时的备用口子」。
     */
    val activityBitMask: Int,

    /** **体动位的读取顺序**（【实证】MSB 在前）。 */
    val activityBitOrder: ActivityBitOrder,

    /** **体动位的极性**（⚠【未知】待真机标定 ⇒ 参数化）。 */
    val activityBitPolarity: ActivityBitPolarity,

    /**
     * **位极性是否已用真机验证过**（默认 `false`）。
     *
     * ⚠ 这是 SLEEP-STAGE.md §6-**U1**（**最高优先级验证项**）的显式记账。
     */
    val activityPolarityVerified: Boolean,

    /** **PPG 峰检测 / HRV 提取参数**。 */
    val ppgDetection: PpgDetectionParams,

    /** **标量合成权重**；`null` ⇒ **权重未标定** ⇒ **不产出标量**。 */
    val weights: SleepDepthWeights?,

    /** **阶段阈值**；`null` ⇒ **阈值未标定** ⇒ **不产出阶段**。 */
    val thresholds: SleepStageThresholds?,
) {
    /** **能不能产出标量**（状态是总闸 + 权重在位）。 */
    val isScalarCalibrated: Boolean
        get() = state == SleepCalibrationState.CALIBRATED && weights != null

    /** **能不能产出阶段**（状态是总闸 + 阈值在位 + 阈值本身合法）。 */
    val isStageCalibrated: Boolean
        get() = state == SleepCalibrationState.CALIBRATED &&
            thresholds != null &&
            thresholds.isValid

    companion object {
        /**
         * **默认配置 = 什么都没标定** ⇒ ⇒ **默认永远不产出阶段**（红线一）。
         *
         * ⚠ 采样率【未知】⇒ `null` ⇒ ⇒ HRV 特征不可用。
         * ⚠ 体动位**全选**（【实证】16 个 4 秒格都是体动格）。
         * ⚠ 极性取【推断】值，且 [activityPolarityVerified] = `false`（**待真机验证**）。
         */
        fun uncalibrated(): SleepStageCalibration = SleepStageCalibration(
            state = SleepCalibrationState.UNCALIBRATED,
            ppgSampleRateHz = null,
            activitySource = ActivitySource.ACC_STATUS_BITS,
            activityBitMask = ALL_ACTIVITY_BITS,
            activityBitOrder = ActivityBitOrder.MSB_FIRST,
            activityBitPolarity = ActivityBitPolarity.BIT_SET_IS_ACTIVE,
            activityPolarityVerified = false,
            ppgDetection = PpgDetectionParams(),
            weights = null,
            thresholds = null,
        )

        /** **全部 16 个体动位**（【实证】`status` 是 u16）。 */
        const val ALL_ACTIVITY_BITS: Int = 0xFFFF
    }
}
