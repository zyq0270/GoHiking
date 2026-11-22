package com.gohiking.core.wearable.driver.jring.sleep

import com.gohiking.core.wearable.domain.SleepStage

/**
 * **逐分钟标量的方向** —— 「值越大 = 睡得越深」这个**方向本身【未知】**。
 *
 * ## ⚠⚠⚠ 为什么方向要单独做成一个枚举
 *
 * - 【实证】官方 App 只做**阈值分档**：`>=80` 深 / `>=1` 浅 / `=0` 醒
 *   （`FragmentMain.java:2261-2272`）⇒ ⇒ **它假定了「值越大越深睡」**；
 * - 【未知】但**那个标量本身是什么**（运动量？心率？静息度？固件自定义分？）**没验过**
 *   （取证报告 U2）⇒ ⇒ **「值越大 = 睡得越深」只是官方 App 的假定，不是已证事实**
 *   ⇒ ⇒ ⇒ **不许在 KDoc / 注释 / 界面文案里断言「越高越深睡」**；
 * - ⇒ ⇒ 方向做成了**可配置**的一档（⇒ 调用方可以在证据到手前**完全不贴标签**）。
 *
 * ★ **默认档位就是 [UNKNOWN]**（不猜方向 ⇒ 不产出阶段结论）⇒ ⇒ 想要官方那套分档
 * ⇒ ⇒ 必须**显式**选 [HIGHER_IS_DEEPER]（⇒ 「谁打开的」在代码里看得见）。
 *
 * ## ⚠ 为什么不提供「反向」（`LOWER_IS_DEEPER`）
 *
 * ⚠ **没有任何证据**支持方向相反 ⇒ ⇒ **不提供**这个档位（造一个没人请求、还会跟
 * 「0 = 醒」硬约束打架的旋钮 = 自己给自己挖坑）⇒ ⇒ 将来若真机证伪了方向，
 * **再加**枚举值（⚠ 加枚举值是安全的：不改已有值 ⇒ 老数据不受影响）。
 */
enum class RingSleepScalarDirection {

    /**
     * **官方 App 的隐含方向**：值越大 = 睡得越深。
     *
     * ⚠⚠ **这只是「复刻官方 App 的分档行为」**（`>=80` 深 / `>=1` 浅 / `=0` 醒），
     * ⚠⚠ **不是**「证明了固件的标量随睡眠深度单调」⇒ ⇒ 见类注释。
     */
    HIGHER_IS_DEEPER,

    /**
     * **方向【未知】** ⇒ ⇒ **一律不贴阶段标签**（阶段恒为 `null`）。
     *
     * ⚠ 用这一档时：区间**照给**，阶段**恒缺省** ⇒ ⇒ 界面走
     * [com.gohiking.core.wearable.domain.SleepNight.stageCoverage] 的**降级形态**
     * ⇒ ⇒ **绝不**把「没有阶段」伪装成「有阶段」（红线：不编数据）。
     */
    UNKNOWN,
}

/**
 * **逐分钟睡眠值 → 阶段**的分类器。
 *
 * ## ⚠⚠⚠ 三件必须说清的事（红线：不编数据）
 *
 * ### ① 这是**手机侧阈值**，**不是设备给的阶段**
 *
 * - 【实证】官方 App 对每个分钟只做一次**阈值分档**（`FragmentMain.java:2261-2272`、
 *   `DetailSleepActivity.java:298-314`）；
 * - 【实证】APK 里**没有任何分期算法**、**没有睡眠 native 库**（取证报告 §6）
 *   ⇒ ⇒ 那个「逐分钟睡眠值」**由戒指固件算**，但
 *   ⇒ ⇒ **「深睡 / 浅睡 / 清醒」这三个标签是官方 App 在手机侧用硬编码阈值贴上去的**；
 * - ⇒ ⇒ **本类产出的阶段 = 手机侧启发式的产物**，⚠ **不许**对外声称「设备官方阶段」。
 *
 * ### ② **永远不会产出 [SleepStage.REM]**
 *
 * - 【实证】戒指侧**只有三档**（深睡 / 浅睡 / 清醒），**全 App 0 命中** REM / stage 类关键字
 *   （取证报告 §0 / §8.1）⇒ ⇒ 戒指**没有 REM**；
 * - ⇒ ⇒ 本类**永不**返回 [SleepStage.REM] ⇒ ⇒ 融合侧**不能**对戒指用「深 > 浅 > REM > 清醒」那套优先级。
 *
 * ### ③ **方向与量纲上界【未知】** ⇒ ⇒ 两者都**可配置**
 *
 * - 【未知】**方向**（「值越大 = 睡得越深」）**未证**（见 [RingSleepScalarDirection]）
 *   ⇒ ⇒ **不许**在任何注释 / 文案里断言「越高越深睡」
 *   ⇒ ⇒ **默认档位就是** [RingSleepScalarDirection.UNKNOWN] ⇒ **恒不贴标签**
 *   ⇒ ⇒（想复刻官方 App 的分档 ⇒ 必须**显式**传 [RingSleepScalarDirection.HIGHER_IS_DEEPER]）;
 * - 【未知】**量纲上界**（标量的有效值域到多少）**未证**（官方启发式只用到 `>=80`
 *   ⇒ ⇒ `81..255` 到底代表什么**没验过**）⇒ ⇒ 上界由 `maxScalarValue` **给**
 *   ⇒ ⇒ 超界的值 ⇒ **没有阶段**（`null`，不编）。
 *
 * ### ④ 与表侧自研标量对齐时的**三条硬约束**
 *
 * 表侧（华为表）那条自研标量链路的**硬约束**是：**0 = 醒**、**区间内 `>=1`**、**单调**。
 * ⇒ ⇒ 本类在**默认配置**下**逐条满足**这三条（见 [satisfiesScalarContract]）
 * ⇒ ⇒ ⚠ **一旦把 [lightThreshold] 抬到 1 以上就会出现空洞** ⇒ ⇒ **契约即不成立**
 * ⇒ ⇒ 抬阈值之前**先想清楚**：是为「不贴标签」还是为「换一套没证过的分档」。
 */
class RingSleepStageClassifier(
    private val deepThreshold: Int = DEFAULT_DEEP_THRESHOLD,
    private val lightThreshold: Int = DEFAULT_LIGHT_THRESHOLD,
    private val maxScalarValue: Int = DEFAULT_MAX_SCALAR_VALUE,
    /**
     * 标量**方向**（默认 [RingSleepScalarDirection.UNKNOWN]）。
     *
     * ⚠⚠ **默认必须是不猜**：方向本身【未证】（官方 App 只是**假定**「值越大 = 睡得越深」）
     * ⇒ ⇒ 默认档位**恒不贴阶段**（区间照给、阶段恒缺省）
     * ⇒ ⇒ 想要官方那套分档，**必须显式**传 [RingSleepScalarDirection.HIGHER_IS_DEEPER]
     * ⇒ ⇒ 「谁把它打开的」这件事在代码里是**看得见**的（不靠默认值蒙对）。
     */
    private val direction: RingSleepScalarDirection = RingSleepScalarDirection.UNKNOWN,
) {

    init {
        // ⚠ 阈值是**调用方给的设计参数**（不是设备数据）⇒ ⇒ 配错就是**编程错误** ⇒ 直接抛
        require(lightThreshold in MIN_THRESHOLD..MAX_THRESHOLD) {
            "lightThreshold 必须在 $MIN_THRESHOLD..$MAX_THRESHOLD 之间，实际 = $lightThreshold"
        }
        require(deepThreshold in MIN_THRESHOLD..MAX_THRESHOLD) {
            "deepThreshold 必须在 $MIN_THRESHOLD..$MAX_THRESHOLD 之间，实际 = $deepThreshold"
        }
        require(deepThreshold > lightThreshold) {
            "deepThreshold 必须大于 lightThreshold，实际 = $deepThreshold <= $lightThreshold"
        }
        require(maxScalarValue in MIN_THRESHOLD..MAX_THRESHOLD) {
            "maxScalarValue 必须在 $MIN_THRESHOLD..$MAX_THRESHOLD 之间，实际 = $maxScalarValue"
        }
    }

    /**
     * 把一个逐分钟值映射成阶段。
     *
     * ## ⭐ 映射规则（阈值 `deep = 80` / `light = 1` / 上界 = 255）
     *
     * ```
     * value < 0 或 > maxScalarValue ⇒ null（超界 ⇒ 未知值 ⇒ **没有阶段**，不编）
     * 方向 == UNKNOWN              ⇒ null（方向【未知】⇒ **不贴标签**）★ 默认走这条
     * value == 0                   ⇒ SleepStage.AWAKE（清醒）
     * value >= deepThreshold       ⇒ SleepStage.DEEP（深睡）
     * value >= lightThreshold      ⇒ SleepStage.LIGHT（浅睡）
     * 其余（light 之上、deep 之下、且 > 0）⇒ null（**没有阶段**）
     * ```
     *
     * ⚠⚠ **默认配置下（本类的方向默认 = [RingSleepScalarDirection.UNKNOWN]）**
     * ⇒ ⇒ **恒返回 null**（只有区间、没有阶段）⇒ ⇒ 这是**故意**的：
     * 「值越大 = 睡得越深」这个方向**未证** ⇒ ⇒ 默认不猜（红线：不编数据）。
     *
     * ⚠ 显式传 [RingSleepScalarDirection.HIGHER_IS_DEEPER] 时 ⇒ `0 → AWAKE`、
     * `1..79 → LIGHT`、`>=80 → DEEP` ⇒ ⇒ **与官方 App 的分档逐字一致**
     * （【实证】`FragmentMain.java:2261-2272`）⇒ ⚠ **但那只是「复刻官方 App 的行为」**
     * ⇒ ⚠ **不是**「证明了标量随睡眠深度单调」。
     *
     * @param value 逐分钟值（正常范围 `0..255`）。
     * @return 阶段；**未知值 / 方向未知** ⇒ `null`（= 没有阶段 ⇒ 界面走降级形态，⚠ **不许**默认当成浅睡）。
     */
    fun classify(value: Int): SleepStage? {
        if (value < 0 || value > maxScalarValue) return null
        if (direction == RingSleepScalarDirection.UNKNOWN) return null
        return when {
            value == 0 -> SleepStage.AWAKE
            value >= deepThreshold -> SleepStage.DEEP
            value >= lightThreshold -> SleepStage.LIGHT
            else -> null
        }
    }

    /**
     * 本配置是否满足「与表侧自研标量对齐」的**三条硬约束**。
     *
     * | # | 约束 | 本类怎么查 |
     * |---|---|---|
     * | ① | **0 = 醒** | `classify(0) == AWAKE` |
     * | ② | **区间内 `>=1`** | `1..maxScalarValue` 的每个值都**有**阶段、且**不是** `AWAKE` |
     * | ③ | **单调** | 阶段深度随值**非递减**（`AWAKE` < `LIGHT` < `REM` < `DEEP`） |
     *
     * ⚠ **默认配置满足这三条**；⚠ **把 [lightThreshold] 抬到 1 以上就会出现空洞**
     * （`1..lightThreshold-1` 既不是醒也没有阶段）⇒ ⇒ 契约即**不成立** ⇒
     * ⇒ **抬阈值之前先想清楚**（那是在破坏表侧那条链路的契约）。
     *
     * ⚠ **方向为 [RingSleepScalarDirection.UNKNOWN] 时恒不成立**（连「0 = 醒」都不成立）
     * ⇒ ⇒ ⚠ **本类的默认档位就是 UNKNOWN** ⇒ ⇒ 默认配置**不满足**契约
     * ⇒ ⇒ 要拿去跟表侧那条链路对齐 ⇒ 必须**显式**传 [RingSleepScalarDirection.HIGHER_IS_DEEPER]。
     */
    val satisfiesScalarContract: Boolean
        get() {
            // 约束①：0 = 醒
            if (classify(0) != SleepStage.AWAKE) return false
            var previousDepth = AWAKE_DEPTH
            for (value in 1..maxScalarValue) {
                val stage = classify(value) ?: return false // 约束②：区间内每个值都要有阶段
                if (stage == SleepStage.AWAKE) return false // 约束②：区间内 ≥ 1 ⇒ 不许是「醒」
                val depth = depthOf(stage)
                if (depth < previousDepth) return false // 约束③：单调
                previousDepth = depth
            }
            return true
        }

    /** 阶段 → **深度序数**（用于单调性检查；⚠ `REM` 永不出现，只是把序数补全）。 */
    private fun depthOf(stage: SleepStage): Int = when (stage) {
        SleepStage.AWAKE -> AWAKE_DEPTH
        SleepStage.LIGHT -> LIGHT_DEPTH
        SleepStage.REM -> REM_DEPTH
        SleepStage.DEEP -> DEEP_DEPTH
        // ⚠⚠ `ASLEEP`（「睡眠中·深浅未分」）**本类永不产**（戒指侧是三档：醒 / 浅 / 深）
        //   ⇒ ⇒ 这里只是**把序数补全**（⚠ 反正它永远不会被本类产出 ⇒ 走不到）
        SleepStage.ASLEEP -> AWAKE_DEPTH
    }

    companion object {

        /**
         * **默认深睡阈值** = `80`。
         *
         * ⚠ 出处：官方 App 的硬编码字面量（`FragmentMain.java:2261-2272`），
         * 对应常量 `CommonAttributes.java:540` 的 `sleepDeep = 80`（⚠ 该常量**全 App 无人引用**，
         * 实际生效的是散落在两处的**字面量**）。
         *
         * ⚠ **这是手机侧启发式，不是设备官方阶段**（见类注释 ①）。
         */
        const val DEFAULT_DEEP_THRESHOLD: Int = 80

        /**
         * **默认浅睡阈值** = `1`。
         *
         * ⚠ 出处同上（官方 App 硬编码字面量 `1` / `CommonAttributes.java:541` 的 `sleepLight = 1`）。
         *
         * ⚠ **这是手机侧启发式，不是设备官方阶段**（见类注释 ①）。
         *
         * ⚠ **必须是 1** 才满足表侧那条链路的「区间内 `>=1`」硬约束（见 [satisfiesScalarContract]）。
         */
        const val DEFAULT_LIGHT_THRESHOLD: Int = 1

        /**
         * **默认标量上界** = `255`（u8 的物理上界）。
         *
         * ⚠⚠ **语义上界【未知】** —— 官方启发式只用到 `>=80` ⇒ ⇒ `81..255` 到底代表什么
         * **没验过**（取证报告 U2）⇒ ⇒ 上界**可配置**：值超过它 ⇒ **没有阶段**（不编）。
         */
        const val DEFAULT_MAX_SCALAR_VALUE: Int = 255

        /** 逐分钟值的**物理上界**（u8 ⇒ 255）。 */
        const val MAX_MINUTE_VALUE: Int = 255

        /** 阈值的合法下界（`1` ⇒ 留给 `0` 当「清醒」）。 */
        const val MIN_THRESHOLD: Int = 1

        /** 阈值的合法上界（`255`）。 */
        const val MAX_THRESHOLD: Int = 255

        /** 深度序数：清醒。 */
        const val AWAKE_DEPTH: Int = 0

        /** 深度序数：浅睡。 */
        const val LIGHT_DEPTH: Int = 1

        /** 深度序数：快速眼动（⚠ 戒指侧永不出现）。 */
        const val REM_DEPTH: Int = 2

        /** 深度序数：深睡。 */
        const val DEEP_DEPTH: Int = 3

        /**
         * **默认分类器**（官方 App 的那套阈值 + 上界 + ⚠ **方向未知** ⇒ **恒不贴阶段**）。
         *
         * ⚠⚠ **为什么默认方向是 UNKNOWN**：方向本身【未证】⇒ ⇒ 默认档位**不猜**
         * ⇒ ⇒ 要复刻官方 App 的分档，**必须显式**构造
         * `RingSleepStageClassifier(direction = RingSleepScalarDirection.HIGHER_IS_DEEPER)`。
         */
        val DEFAULT: RingSleepStageClassifier = RingSleepStageClassifier()
    }
}
