package com.gohiking.core.wearable.arbitration

import com.gohiking.core.wearable.domain.HealthCapability

/**
 * `HealthCapability`（**设备声称能报什么**）↔ `MetricClass`（**这个量归哪条仲裁规则**）的**唯一映射**。
 *
 * ## 为什么需要这一层
 *
 * 两者是**两件事**（[MetricClass] 的 KDoc 已写明）：
 * - `HealthCapability` = 驱动层：协议里有哪些能力位（戒指：心率 / 血氧；手表：再加睡眠 / 压力 / 体温 / 步数）；
 * - `MetricClass` = 仲裁层：**16 项**指标全集（界面按它渲染，PRD §6.11.6）。
 *
 * ⚠⚠ **口径订正**（审查修复：SPC-3-06）：原注释写「13 项」，但实现已是 **16 项**
 *   （PRD v1.34 之后的清单 = 13 项 + **活动距离** [MetricClass.DISTANCE] + **活动卡路里**
 *   [MetricClass.CALORIES] ⇒ 15 项，再加 **血压** [MetricClass.BLOOD_PRESSURE] ⇒ 合计 16 项）
 *   ⇒ ⇒ 注释与实现漂移 ⇒ 现在按实现订正为 16 项。
 *   ⚠ 真正的「界面渲染全集」口径在 **PRD §6.11.6**（那一节的清单尚未扩充 ⇒ 已列入
 *   「需所有者裁定」清单，见交付说明）。
 *
 * ⇒ 编排层（`:core:data`）需要一把**双向尺子**：
 * - 正向（能力 → 数据类）：**只对设备声称支持的数据类发起请求**（能力集 = 设备能力 ∩ 仲裁可输出的数据类）；
 * - 反向（数据类 → 能力）：**仲裁选中的值要落到 `health_sample`** ⇒ 需要知道它对应哪个能力（wire 值）。
 *
 * ⚠ **本文件是这份映射的唯一出处**（D-37「一个指标、一个公式、一个口径」）：
 * 别处不要再写一份 `when (capability)`。
 *
 * ## 设备属性（电量 / 设备信息）
 *
 * `BATTERY` / `DEVICE_INFO` 的缺省策略是 `PER_DEVICE` ⇒ **不混算、不回退**、每台设备各出各的
 * （「手表没电 ≠ 戒指有电」⇒ 跨设备回退等于谎报）。它们**能**映射到数据类，但**不作为样本落库**
 * （设备状态不是行程数据，F-WEAR-09）。
 *
 * ## 睡眠（映射**保留**，但**不进数值仲裁**）
 *
 * ⚠ `HealthCapability.SLEEP` ⇄ `MetricClass.SLEEP` 的映射**保留** —— 睡眠有自己的通道
 *   （`sleep_night` / `sleep_segment` 两表 + `SleepRepository`；区间仲裁 `domain.mergeSleepNights`）
 *   ⇒ 但**数值仲裁完全不碰它** ⇒ 数值仲裁的落库出口**不会**产出睡眠样本。
 *
 * ## 血压（映射**保留**，但**本轮没有产出**）
 *
 * ⚠ `HealthCapability.BLOOD_PRESSURE` ⇄ `MetricClass.BLOOD_PRESSURE` 的映射**保留**
 *   —— 血压**进指标体系**（所有者裁定），界面按全集列出这一项。
 *
 * ⚠⚠ **本轮恒空 ⇒ 恒收起**：
 * - **没有任何在用驱动能产出真血压数据**（华为不报；JRing 解析了但会话层丢弃；
 *   LuckRing 有纯函数但布局未坐实、零生产调用方）⇒ ⇒ 取不到数据 ⇒ **收起**；
 * - ⇒ ⇒ 界面形态 =「**有这一项、取不到就收起**」（`value == null` ⇒ 落进「N 项无数据」折叠行）；
 * - ⚠⚠ **双值 ⇒ 本轮不落库**：收缩压 + 舒张压**装不下** `health_sample` 的标量形状
 *   ⇒ ⇒ **不进** `PERSISTABLE_CAPABILITIES`（不改 DB / 不加 Room 迁移）。
 *
 * ⚠ 但**通道必须独立**（[deviceChannel]）：否则同一台设备的血压与心率会被并成**同一个来源**
 *   ⇒ 分组统计错乱（来源 wire 串是四段，**channel 是第四段，不能漏**）。
 */
fun HealthCapability.toMetricClass(): MetricClass? = when (this) {
    HealthCapability.HEART_RATE -> MetricClass.HEART_RATE
    HealthCapability.SPO2 -> MetricClass.SPO2
    HealthCapability.TEMPERATURE -> MetricClass.TEMPERATURE
    HealthCapability.STRESS -> MetricClass.STRESS
    HealthCapability.SLEEP -> MetricClass.SLEEP
    HealthCapability.STEPS -> MetricClass.STEPS
    HealthCapability.DISTANCE -> MetricClass.DISTANCE
    HealthCapability.CALORIES -> MetricClass.CALORIES
    // ⚠ 血压**进指标体系**（本轮无产出 ⇒ 恒收起；⚠ 双值 ⇒ 不落库）
    HealthCapability.BLOOD_PRESSURE -> MetricClass.BLOOD_PRESSURE
    HealthCapability.BATTERY -> MetricClass.BATTERY
    HealthCapability.DEVICE_INFO -> MetricClass.DEVICE_INFO
    // 未知能力没有可解释口径 ⇒ 不参与仲裁（不猜、不硬塞给某个数据类）
    HealthCapability.UNKNOWN -> null
}

/**
 * 设备能力集合 → **可仲裁的数据类集合**（= 设备能力 ∩ 仲裁可输出的数据类）。
 *
 * 用途：**只对设备支持的数据类发起请求**（PRD §6.11.3「缺省优先级按实际存在的候选源排序」的
 * 同源要求 —— 设备不支持的量，根本不该出现在候选集里）。
 *
 * ⚠ 设备**声明**了能力但**采不到值**时，该数据类**没有候选** ⇒ 仲裁输出空（**绝不 0 冒充**）。
 */
fun Set<HealthCapability>.toMetricClasses(): Set<MetricClass> =
    mapNotNullTo(LinkedHashSet()) { it.toMetricClass() }

/**
 * 数据类 → 设备能力（**反向**映射）。
 *
 * - 手机侧派生量（气压 / 海拔 / 爬升 / 配速 / 速度）**没有**对应的设备能力 ⇒ 返回 null
 *   ⇒ 它们**不作为 `health_sample` 的行**落库（那些量各有既有的权威落点：轨迹点 / 行程统计，
 *   D-37「不造第二份口径」）；
 * - `BATTERY` / `DEVICE_INFO` 能映射，但它们是**设备属性**，落库白名单会挡下（F-WEAR-09）。
 */
fun MetricClass.toHealthCapability(): HealthCapability? = when (this) {
    MetricClass.HEART_RATE -> HealthCapability.HEART_RATE
    MetricClass.SPO2 -> HealthCapability.SPO2
    MetricClass.TEMPERATURE -> HealthCapability.TEMPERATURE
    MetricClass.STRESS -> HealthCapability.STRESS
    MetricClass.SLEEP -> HealthCapability.SLEEP
    MetricClass.STEPS -> HealthCapability.STEPS
    MetricClass.DISTANCE -> HealthCapability.DISTANCE
    MetricClass.CALORIES -> HealthCapability.CALORIES
    // ⚠ 血压**进指标体系**（本轮无产出 ⇒ 恒收起；⚠ 双值 ⇒ 不落库）
    MetricClass.BLOOD_PRESSURE -> HealthCapability.BLOOD_PRESSURE
    MetricClass.BATTERY -> HealthCapability.BATTERY
    MetricClass.DEVICE_INFO -> HealthCapability.DEVICE_INFO
    MetricClass.PRESSURE,
    MetricClass.ALTITUDE,
    MetricClass.ASCENT,
    MetricClass.PACE,
    MetricClass.SPEED,
    -> null
}

/**
 * 设备侧候选源的**通道标识**（= `DataSourceId.channel` 的取值）。
 *
 * ⚠ `DataSourceId.wire` 的四段是 `KIND|vendorId|deviceId|channel` ⇒ **channel 是第四段，不能漏**
 * （漏了 ⇒ 同一家设备的两种量会被并成同一个源 ⇒ 分组统计错乱）。
 *
 * 手机侧的通道见 `core:wearable` 的 `PhoneHealthSources`（"barometer" / "step-counter" / "gps"）。
 */
val MetricClass.deviceChannel: String? get() = when (this) {
    MetricClass.HEART_RATE -> "heart-rate"
    MetricClass.SPO2 -> "spo2"
    MetricClass.TEMPERATURE -> "temperature"
    MetricClass.STRESS -> "stress"
    MetricClass.SLEEP -> "sleep"
    MetricClass.STEPS -> "steps"
    MetricClass.DISTANCE -> "distance"
    MetricClass.CALORIES -> "calories"
    // ⚠⚠ **血压必须独立成一路**（不是复用别路的通道）⇒
    //   否则同一台设备的「血压」与「心率」会被并成**同一个来源** ⇒ 分组统计错乱。
    MetricClass.BLOOD_PRESSURE -> "blood-pressure"
    MetricClass.BATTERY -> "battery"
    MetricClass.DEVICE_INFO -> "device-info"
    // 手机侧派生量没有设备通道
    MetricClass.PRESSURE,
    MetricClass.ALTITUDE,
    MetricClass.ASCENT,
    MetricClass.PACE,
    MetricClass.SPEED,
    -> null
}

/**
 * 该数据类是不是**设备属性**（[MetricFamily.DEVICE_PROPERTY]）。
 *
 * ⇒ **不混算、不回退**（每台设备各出各的）；也不作为样本落库。
 *
 * ⚠⚠ **睡眠是这一族唯一的例外**：睡眠**恰恰要跨来源合并** ⇒ 它走**区间仲裁**
 *   （`domain.mergeSleepNights`）、**不进数值仲裁** ⇒ 本扩展对睡眠**不成立**
 *   （它压根没进这条通道）；睡眠「不进数值仲裁落库」的原因仍是
 *   「睡眠是一夜多段 ⇒ 装不下 `health_sample` 的标量形状」（独立通道）。
 */
val MetricClass.isDeviceProperty: Boolean get() = family == MetricFamily.DEVICE_PROPERTY

/**
 * 该数据类**能不能被用户改**（PRD `F-WEAR-39` ④「设备属性类不可编辑」）。
 *
 * ⚠ 设备属性族（电量 / 设备信息 / 睡眠）的策略是**语义**而不是**偏好**
 *   ⇒ 它们的「不合并、不回退」不是可调项 ⇒ 界面挡住，**模型层也挡住**
 *   （否则手改持久化就能让电量跨设备回退 ⇒ 谎报）。
 *
 * ⚠ **睡眠**被挡在这里还有一层原因：它**不进数值仲裁**（走区间仲裁）
 *   ⇒ 数值仲裁的那些旋钮（策略 / 优先级 / 滞回 / 融合）**对它没有意义**
 *   ⇒ 给用户一个能改的假选项 = 界面在骗人。
 *
 * @see ArbitrationOverride.isApplicable 覆盖生效前的同一道闸门。
 */
val MetricClass.isEditable: Boolean get() = !isDeviceProperty

/**
 * 由**落库的 wire 串**（`KIND|vendorId|deviceId|channel`）+ 显示名快照还原候选源身份。
 *
 * 用途：设备样本回流时（驱动上报的 `HealthSample.sourceId` 就是这条 wire 串），
 * 把它还原成 [DataSourceRef] 才能进仲裁当候选源 —— **保证「落库的来源」与「仲裁的来源」是同一个**。
 *
 * @return wire 串解析不出来（null / 空串 / 段数不对 / 类别不认识）⇒ 返回 null
 *   （调用方据此回退到设备登记信息构造来源，**绝不编一个假来源**）。
 */
fun dataSourceRefOf(wire: String?, displayName: String?): DataSourceRef? {
    val id = DataSourceId.fromWire(wire) ?: return null
    return DataSourceRef(
        kind = id.kind,
        vendorId = id.vendorId,
        deviceId = id.deviceId,
        deviceName = displayName,
        channel = id.channel,
        displayName = displayName.orEmpty(),
    )
}
