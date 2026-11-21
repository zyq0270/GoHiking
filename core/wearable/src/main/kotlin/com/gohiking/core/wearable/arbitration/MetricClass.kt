package com.gohiking.core.wearable.arbitration

/**
 * 仲裁层的**数据类**（PRD §6.11.3「数据类与候选源」+ DEV §9.3 **D-99** ①）。
 *
 * ⭐ **与 `com.gohiking.core.wearable.domain.HealthCapability` 是两件事，不复用、不修改**：
 * - 本枚举回答「**这个量归哪条仲裁规则**」（仲裁层）；
 * - `HealthCapability` 回答「**这台设备声称能报什么**」（驱动层）。
 *
 * 复用同一枚举会造出两份同名口径，违反 D-37「一个指标、一个公式、一个口径」的精神。
 *
 * ⚠ **出处订正**（审查修复：STD-3-07）：原注释写的「`data-arbitration-design.md` §2」
 *   **不在本仓库** ⇒ 引用不可追溯 ⇒ 现在指向仓库内真实存在的出处：
 *   **PRD §6.11.3**（数据类与候选源 / 缺省规则表）+ **DEV §9.3 D-99**（落地登记）。
 */
enum class MetricClass {
    /** 心率。 */
    HEART_RATE,

    /** 血氧（SpO₂）。 */
    SPO2,

    /** 体温（皮温）。 */
    TEMPERATURE,

    /** 压力（HRV / 压力指数）。 */
    STRESS,

    /**
     * **睡眠**（一段一段的，不是连续流）。
     *
     * ⚠⚠ **睡眠不进数值仲裁**（所有者裁定 2026-11-20）⇒ 走**区间仲裁**
     *   （`domain.mergeSleepNights`：区间切片 + 逐片择优 ⇒ **多源可融合**）。
     *   ⚠ **为什么**：数值仲裁的 EXCLUSIVE（独占）语义**会丢掉第二个来源**的睡眠
     *   ⇒ 与「多源睡眠要融合」**直接冲突**。
     *
     * ⚠ **族归属仍是 [MetricFamily.DEVICE_PROPERTY]**（该族唯一的例外，详见该族 KDoc）：
     *   「每台设备各出各的」在**落库侧**依然成立（库里存的是**每源**的夜）。
     */
    SLEEP,

    /** 设备电量（设备属性；**手机电量不是设备电量**，不进仲裁）。 */
    BATTERY,

    /** 设备信息（型号 / 固件；设备属性）。 */
    DEVICE_INFO,

    /** 气压（hPa）。 */
    PRESSURE,

    /** 海拔（米；派生量）。 */
    ALTITUDE,

    /** 爬升（米；**可累加量**，派生量）。 */
    ASCENT,

    /** 步数（步；**可累加量**）。 */
    STEPS,

    /**
     * **活动距离**（米；**可累加量**）。
     *
     * ⚠ **不是行程的 GPS 轨迹长度** —— 不同的物理量、不同的界面上下文
     * ⇒ 不合并、不互算（D-37）。
     */
    DISTANCE,

    /**
     * **活动卡路里**（千卡 kcal；**可累加量**）。
     *
     * ⚠ 华为表原始值是「小卡」⇒ 驱动层 ÷1000 后才是千卡。
     */
    CALORIES,

    /** 配速（派生量）。 */
    PACE,

    /** 速度（派生量）。 */
    SPEED,
    ;

    /**
     * 该数据类属于哪一族（§3.3）。
     *
     * ⚠ **睡眠归 [MetricFamily.DEVICE_PROPERTY]**（尽管它是该族唯一的例外）：
     *   它的「跨来源合并」发生在**区间仲裁**里（`domain.mergeSleepNights`），
     *   落库侧仍然是「**每源**的夜各出各的」⇒ ⇒ 族归属**不改**。
     */
    val family: MetricFamily
        get() = when (this) {
            SLEEP, BATTERY, DEVICE_INFO -> MetricFamily.DEVICE_PROPERTY
            else -> MetricFamily.SHARED
        }

    /**
     * 是否**可累加量**（步数 / 爬升 / 活动距离 / 活动卡路里）。
     *
     * 可累加量**绝不能相加**（两源相加 = 重复计数）⇒ 只能选一个源，
     * 且必须**锁定**（切源会让累计值跳变 ⇒ 记录期中途换源的累计值不可解释）。
     */
    val isCumulative: Boolean
        get() = this == STEPS || this == ASCENT || this == DISTANCE || this == CALORIES
}

/**
 * 数据类族（§3.3）。
 *
 * - [SHARED] **共享量**：同一物理量、多源可比 ⇒ 仲裁出**单一值**（但必带来源）。
 * - [DEVICE_PROPERTY] **设备属性**：不可跨设备比较 ⇒ **不合并、不回退**，每台设备各出各的。
 *
 * ## ⚠⚠ [DEVICE_PROPERTY] 唯一的例外：**睡眠**（[MetricClass.SLEEP]）
 *
 * 睡眠恰恰要**跨来源合并**（多源的一夜要融成一夜：区间切片 + 逐片择优
 * ⇒ `domain.mergeSleepNights`）⇒ 所以它**走区间仲裁**、**不进数值仲裁**
 * （数值仲裁的 EXCLUSIVE 语义**会丢掉第二个来源** ⇒ 与「多源睡眠要融合」直接冲突）。
 *
 * ⚠ **例外只对 [MetricClass.SLEEP] 生效**：**电量 / 设备信息仍然不合并、不回退**
 *   （「手表没电 ≠ 戒指有电」⇒ 跨设备回退等于谎报）。
 *
 * ⚠ **族归属不变**：睡眠仍属本族 —— 「每台设备各出各的」在**落库侧**依然成立
 * （库里存的是**每源**的夜；融合夜是区间仲裁**另外**产出的一行，自成一个来源）。
 */
enum class MetricFamily {
    /** 共享量：心率 / 血氧 / 体温 / 压力 / 气压 / 海拔 / 爬升 / 步数 / 配速 / 速度。 */
    SHARED,

    /** 设备属性：睡眠 / 设备电量 / 设备信息（⚠ 睡眠是本族唯一的例外，见上方 KDoc）。 */
    DEVICE_PROPERTY,
}
