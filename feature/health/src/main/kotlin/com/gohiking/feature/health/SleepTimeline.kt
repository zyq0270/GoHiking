package com.gohiking.feature.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.domain.SleepStageCoverage
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

// ————————————————————————————————————————————————————————————————————————————
// ① 睡眠的 UI 模型（纯数据 ⇒ 可 JVM 单测）
// ————————————————————————————————————————————————————————————————————————————

/**
 * **睡眠阶段** —— ⚠⚠ **直接用领域那一份**
 * （`com.gohiking.core.wearable.domain.SleepStage` ⇒ `core:wearable`），
 * **界面不再有第二份枚举**。
 *
 * ## ⚠⚠⚠ 为什么**不许**再写一份 UI 枚举（oracle 复审 2026-11-20 修正）
 *
 * 曾经这里**自己又定义**了一套 `SleepStage`（四档一样、但**声明顺序不同**）
 * ⇒ ⇒ 两份枚举 ⇒ **一次手写映射就能把阶段名写错**（⚠ 而且是**静默**写错：
 * 编译得过、图上颜色错位 ⇒ 用户看到「深睡被画成浅睡」）。
 * ⇒ ⇒ 现在**只有领域那一份** ⇒ ⇒ **根本没有映射** ⇒ **不可能漏**。
 *
 * ## ⚠⚠ 纵轴层级：**声明顺序不是「从上到下」的顺序**（[level]）
 *
 * 所有者参考图（2026-11-20）的骨架是「**清醒 → 浅睡 → 快速眼动 → 深睡**」自上而下
 * ⇒ ⇒ **越深的阶段沉到越下面** ⇒ 图上是一排高低错落的台阶。
 *
 * ⚠ 领域侧的**声明顺序是「深 → 浅 → REM → 清醒」**（= 落库 / 展示优先级）
 * ⇒ ⇒ **与纵轴顺序故意不同** ⇒ ⇒ 层级**必须**走 [level]（⚠ 绝不写死成 `ordinal`）
 * ⇒ ⇒ 领域侧**新增**枚举值时**这里编译不过**（`when` 穷举）⇒ ⇒ 逼着人回来补层级。
 *
 * @property level **纵轴层级**：0 = 最上（清醒）… 3 = 最下（深睡）。
 *
 *   ⚠⚠ **这是领域枚举上的扩展属性**（⚠ 不是第二份枚举 ⇒ 阶段值天然是同一个类型）。
 *
 *   ⚠ `when` **穷举** ⇒ 领域侧**新增**枚举值时**这里编译不过**
 *   ⇒ ⇒ 逼着人回来补层级 ⇒ ⇒ 图不会悄悄翻面（单测也钉死了四个值）。
 */
val SleepStage.level: Int
    get() = when (this) {
        SleepStage.AWAKE -> 0
        SleepStage.LIGHT -> 1
        SleepStage.REM -> 2
        SleepStage.DEEP -> 3
    }

/**
 * **图例顺序**（= 参考图的顺序：**深睡打头**）。
 *
 * ⚠ 与**图内的纵轴顺序**故意不同：图内是「清醒在上」（层级），
 * 图例是「深睡在前」（用户最想看的先看到）⇒ 两个顺序**各司其职**，不要互相套用。
 *
 * ⚠⚠ **必须覆盖领域枚举的**全部**值**（⚠ 单测钉死 ⇒ 领域侧加了第五档 ⇒ 这里必须补）。
 */
val SLEEP_STAGE_LEGEND_ORDER: List<SleepStage> = listOf(
    SleepStage.DEEP,
    SleepStage.LIGHT,
    SleepStage.REM,
    SleepStage.AWAKE,
)

/**
 * **图内的纵轴顺序**（= 从上到下：**清醒 → 浅睡 → 快速眼动 → 深睡**）。
 *
 * ⚠ 与 [SLEEP_STAGE_LEGEND_ORDER] **不是一回事**（图例是「深睡打头」）。
 *
 * ⚠⚠ **必须覆盖领域枚举的**全部**值**（⚠ 单测钉死 ⇒ 领域侧加了第五档 ⇒ 这里必须补）。
 */
val SLEEP_STAGE_TOP_DOWN_ORDER: List<SleepStage> = listOf(
    SleepStage.AWAKE,
    SleepStage.LIGHT,
    SleepStage.REM,
    SleepStage.DEEP,
)

/**
 * **一段睡眠区间**（⚠ **阶段可空** ⇒ 「这一段没有阶段信息」）。
 *
 * ## ⚠⚠ 为什么阶段可空（PRD `F-WEAR-44` ㉔ / v1.63）
 *
 * 统一睡眠结构必须**同时容纳**：
 * - **智能戒指**：有阶段（深睡 / 浅睡 / REM / 清醒）；
 * - **华为表**：**只有区间、没有阶段** —— 阶段判定在官方闭源 `libCPC.so` 里
 *   （【实证】见 `core/wearable/.../huawei/sleep/HuaweiSleepState.kt` 的 KDoc）⇒ **我们拿不到**。
 *
 * ⇒ ⇒ 阶段是**数据决定的**（nullable）⇒ ⇒ **组件只有一套**
 * ⇒ 「有没有阶段」由**数据**决定，不靠两套组件，也不靠界面猜。
 *
 * @property startMs 区间开始（epoch 毫秒）。
 * @property endMs 区间结束（epoch 毫秒）。
 * @property stage 该区间的阶段（⚠ **领域那一份** `SleepStage` ⇒ 不用再映射）；
 *   **null = 没有阶段信息** ⇒ 画成中性色（降级形态）。
 */
data class SleepSegmentUi(
    val startMs: Long,
    val endMs: Long,
    val stage: SleepStage?,
)

/**
 * **一夜睡眠**（= PRD `F-WEAR-44` ㉔ 的「统一睡眠结构」的**展示层**）。
 *
 * ⚠ **本类不绑定任何数据源**（⚠ 它只描述「怎么画」⇒ 数据由调用方喂进来）。
 *
 * @property segments 分段列表（⚠ 允许乱序 / 允许非法段 ⇒ 组件内部会归一化，见 [sleepSegmentsNormalized]；
 *   ⚠⚠ **归一化只排序 + 丢非法段** ⇒ **不裁剪重叠**（⚠ 重叠是**数据层**该解决的）。
 * @property fallAsleepAtMs 入睡时刻；**null ⇒ 不标注**（图左端不写「入睡 …」）。
 * @property wakeUpAtMs 醒来时刻；**null ⇒ 不标注**（图右端不写「醒来 …」）。
 * @property totalSleepDurationMs 总睡眠时长。
 *
 *   ## ⚠⚠⚠ 口径：**融合后的并集**（v1.68 订正）
 *
 *   - **界面侧** = 调用方给的 `SleepDayUiModel.totalSleepDurationMs`
 *     = **多源融合后各连通分量的时长之和**（= 各源区间的**并集**）
 *     ⇒ **不冲突 ⇒ 各源之和**；**冲突 ⇒ 重叠区只算一次**（深睡侧承担）；
 *   - ⚠ **落库侧** `sleep_night.totalSleepMs` = **该来源自己**各段之和（**未去重**）
 *     ⇒ ⇒ **两者不是同一个数**（多源且区间重叠时）⇒ ⇒ **界面只显示融合值**，
 *         **绝不显示某一来源的值**（那会让用户看到「同一个夜晚两个时长」）；
 *   - ⚠ **null ⇒ 用 [sleepTotalDurationMsOf] 兜底**（⚠ 那个函数是「各段之和、**不裁**」
 *     ⇒ ⇒ 与落库**同一口径** ⇒ ⇒ **绝不**用「裁剪后」的段去重算
 *     ⇒ 否则又会不一致（⚠ 这就是曾经那个 bug）。
 * @property tzOffsetMinutes **那一晚的时区偏移**（分钟）；**null ⇒ 退回系统时区**
 *   （⚠ **仅兜底**：正常路径恒有值 —— 由仓储按「那一夜」给出 ⇒ 历史不被改时区篡改）。
 *
 * ## ⚠⚠ 为什么时区偏移要**跟着一夜走**（而不是用系统当前时区）
 *
 * 「入睡 23:44 / 醒来 08:56」是**那一晚的本地时刻** ⇒ 落库时就把那一晚的偏移记下了
 * （`sleep_night.tzOffsetMinutes`）⇒ ⇒ 事后用户改时区 / 换时区看历史时，
 * **那一晚的时刻必须还原成当时当地的时刻** ⇒ ⇒ 渲染必须用**这一夜自己的偏移**。
 *
 * ⚠ **null = 系统时区**（⚠ 保留这个退化口 ⇒ 没有偏移信息时仍能画 ⇒ 旧调用点行为不变）。
 */
data class SleepDayUiModel(
    val segments: List<SleepSegmentUi> = emptyList(),
    val fallAsleepAtMs: Long? = null,
    val wakeUpAtMs: Long? = null,
    val totalSleepDurationMs: Long? = null,
    val tzOffsetMinutes: Int? = null,
)

/**
 * **阶段配色**（⚠ **由调用方传入** ⇒ 图例与图**共用同一份** ⇒ 颜色必然对得上）。
 *
 * ⚠⚠ **为什么不把颜色写死在本组件里**：健康页的其它图用 [wearChartPalette]
 * （PRD `F-WEAR-09`「不新增视觉语言」）⇒ 睡眠图**必须**取同一份 ⇒
 * ⇒ 颜色由**调用方**从同一份调色板里取（见 [sleepStageColorsOf]）⇒ 本类只负责「角色 → 颜色」。
 *
 * @property deep 深睡的颜色。
 * @property light 浅睡的颜色。
 * @property rem 快速眼动的颜色。
 * @property awake 清醒的颜色。
 * @property neutral **降级形态**（没有阶段）的中性色（⚠ 画的时候再叠一层透明度）。
 */
@Immutable
data class SleepStageColors(
    val deep: Color,
    val light: Color,
    val rem: Color,
    val awake: Color,
    val neutral: Color,
) {
    /** 取某个阶段的颜色（纯函数 ⇒ 可单测）。 */
    fun colorOf(stage: SleepStage): Color = when (stage) {
        SleepStage.DEEP -> deep
        SleepStage.LIGHT -> light
        SleepStage.REM -> rem
        SleepStage.AWAKE -> awake
    }
}

/**
 * **纯函数：从健康页那份调色板里挑出四个阶段色 + 一个中性色**。
 *
 * ## ⚠⚠ 阶段 → 配色角色的映射（**为什么是这四个**）
 *
 * | 阶段 | 角色 | 浅色主题 | 深色主题 | 为什么 |
 * |---|---|---|---|---|
 * | **浅睡** | [ChartColorSlot.SECONDARY]（灰） | `#6B7280` | `#9CA3AF` | 浅睡占整夜 **60~70%** ⇒ 它是**底色** ⇒ 灰最不抢戏 ⇒ 深睡 / REM 才跳得出来 |
 * | **深睡** | [ChartColorSlot.PRIMARY]（蓝） | `#2F80ED` | `#9CC0F7` | 深睡是用户**最该看到**的一段 ⇒ 用品牌主色（页面里最醒目的颜色）⇒ 一眼找到「哪几段是深睡」 |
 * | **快速眼动** | [ChartColorSlot.TERTIARY]（绿） | `#639922` | `#9BC97A` | 与蓝、灰**色相不同** ⇒ REM 与浅睡 / 深睡不会撞 ⇒ 绿色也符合「REM 梦」的心智 |
 * | **清醒** | [ChartColorSlot.ERROR]（红） | `#E24B4A` | `#F08A89` | 清醒是「**被打断**」⇒ 用危险色最贴语义 ⇒ 且它是**全场唯一的红** ⇒ 一眼看到「这里醒过」 |
 * | 降级（无阶段） | [ChartColorSlot.ON_SURFACE]（近墨 / 近白） | `#1B1F24` | `#E5E7EB` | **中性色** ⇒ 绝不与上面四个撞 ⇒ 画的时候只给 32% 透明度 ⇒ 一看就是「灰蒙蒙的一整条」= 没有阶段信息 |
 *
 * ## ⚠⚠ 浅色 / 深色主题**都**成立（为什么不是只看好看的）
 *
 * 这四个槽位（`secondary` / `primary` / `tertiary` / `error`）在**两套主题里都被显式赋过值**
 * （见 `core/designsystem/.../theme/GhTheme.kt` 的 `LightColors` / `DarkColors`）⇒
 * - 浅色：蓝 `#2F80ED` / 绿 `#639922` / 灰 `#6B7280` / 红 `#E24B4A` ⇒ **四个色相**互不相同；
 * - 深色：蓝 `#9CC0F7` / 绿 `#9BC97A` / 灰 `#9CA3AF` / 红 `#F08A89` ⇒ **同样四个色相**互不相同
 *   （⚠ 深色主题把它们整体调亮 ⇒ 在深底上仍然**看得见** ⇒ 不会「深色主题下糊成一片」）。
 *
 * ⚠ 灰（浅睡）与红（清醒）在两套主题里**明度都拉得开**（灰 ≈ 40% 亮度、红 ≈ 45% 但色相差 0°）
 * ⇒ 不会靠明度分辨 ⇒ 就算色觉障碍，**靠位置（纵轴层级）也能分辨**。
 *
 * @param palette **健康页那份调色板**（⚠ 传 [wearChartPalette] 的结果 ⇒ 与其它图同源）。
 */
fun sleepStageColorsOf(palette: List<Color>): SleepStageColors {
    fun slot(slot: ChartColorSlot): Color =
        palette.getOrNull(slot.ordinal) ?: palette.firstOrNull() ?: Color.Gray
    return SleepStageColors(
        deep = slot(ChartColorSlot.PRIMARY),
        light = slot(ChartColorSlot.SECONDARY),
        rem = slot(ChartColorSlot.TERTIARY),
        awake = slot(ChartColorSlot.ERROR),
        neutral = slot(ChartColorSlot.ON_SURFACE),
    )
}

// ————————————————————————————————————————————————————————————————————————————
// ② 纯逻辑（全部可 JVM 单测 ⇒ 渲染层只负责「按这些数画」）
// ————————————————————————————————————————————————————————————————————————————

/**
 * **纯函数：归一化分段**（= **排序 + 丢非法段**；⚠⚠ **不裁剪、不改写**）。
 *
 * ## ⚠⚠⚠ 三条规则（⚠⚠ **只有两条 + 一条「刻意不做」**）
 *
 * 1. **非法段丢弃**：`endMs <= startMs` ⇒ 负时长 / 零时长的段**直接丢**
 *    （⚠ 华为侧解析器已经丢过一轮，但 UI 不该假设上游永远干净）；
 * 2. **按开始时刻排序**（⚠ 允许调用方乱序传 ⇒ 图上不能因此画反）；
 * 3. ⚠⚠⚠ **重叠段：原样保留**（**不裁剪、不改写任何段的起止或阶段**）
 *    ⇒ ⇒ 段重叠时**如实画重叠**（宁可看起来重叠，也不要编数据）。
 *
 * ## ⚠⚠⚠ 为什么**不许**在这里裁剪（oracle 复审 2026-11-20 修正；P0「界面编数据」）
 *
 * 曾经这里会把**后一段的起点顶到前一段的终点** ⇒ ⇒ 重叠区里**后一段的阶段被静默丢弃**：
 *
 * ```
 * A = [0, 100, DEEP]、B = [50, 150, LIGHT]
 *   ⇒ 曾经画成 [0, 100, DEEP] + [100, 150, LIGHT]
 *   ⇒ ⇒ DEEP 覆盖了本该 LIGHT 的 [50, 100] ⇒ ⇒ **界面编了一个不存在的阶段**
 * ```
 *
 * ⚠⚠ **更糟的是**：那个被丢弃的阶段**还会从总时长里被扣掉**
 * ⇒ ⇒ 同一夜**界面显示的时长**与**落库的时长**对不上（见 [sleepTotalDurationMsOf]）。
 *
 * ## ⭐ 谁负责「段互不重叠」（⚠ **不是本层**）
 *
 * - ⚠⚠ **数据层负责**（读侧融合 ⇒ `core:wearable` 的 `SleepNightMerger` 那条 lane 在做）
 *   ⇒ ⇒ **喂给 UI 的段本就应该已经是「互不重叠」的**；
 * - ⇒ ⇒ **本层既不制造重叠、也不消除重叠**
 *   ⇒ ⇒ 若真喂进来重叠段（脏数据 / 融合还没接上）⇒ **如实画重叠** ⇒ **不编**。
 *
 * @param segments 原始分段（⚠ 任意顺序）。
 * @return 归一化后的分段（**时间升序**、**时长 > 0**；⚠ **起止与阶段原样保留**）。
 */
fun sleepSegmentsNormalized(segments: List<SleepSegmentUi>): List<SleepSegmentUi> =
    segments.filter { it.endMs > it.startMs }.sortedBy { it.startMs }

/**
 * **纯函数：时间轴的域**（= 横轴的左端与右端）。
 *
 * ## ⚠⚠ 域取「所有已知边界」的最小 / 最大
 *
 * - 有 `fallAsleepAtMs` / `wakeUpAtMs` ⇒ 它们是**权威边界**（数据层给的入睡 / 醒来）；
 * - 分段的起止也参与取极值 ⇒ ⇒ 数据层给的边界**与分段对不上**时，
 *   域取**包住两者**的那一段 ⇒ 不会「有一段画到画布外面」。
 *
 * ⚠ **入睡晚于醒来**（脏数据）⇒ 取 min/max ⇒ **自动纠正**（不会画出负长度的轴）。
 *
 * @param segments 分段（⚠ 不用先归一化 ⇒ 内部只看边界）。
 * @param fallAsleepAtMs 入睡时刻（可空）。
 * @param wakeUpAtMs 醒来时刻（可空）。
 * @return 域；**没有任何边界**或**零长** ⇒ `null`（= 没有可画的数据 ⇒ 界面不画图）。
 */
fun sleepTimelineDomainOf(
    segments: List<SleepSegmentUi>,
    fallAsleepAtMs: Long?,
    wakeUpAtMs: Long?,
): LongRange? {
    var minMs = Long.MAX_VALUE
    var maxMs = Long.MIN_VALUE
    fun offer(value: Long) {
        if (value < minMs) minMs = value
        if (value > maxMs) maxMs = value
    }
    segments.forEach { offer(it.startMs); offer(it.endMs) }
    fallAsleepAtMs?.let { offer(it) }
    wakeUpAtMs?.let { offer(it) }
    if (minMs == Long.MAX_VALUE) return null
    if (maxMs <= minMs) return null
    return minMs..maxMs
}

/**
 * **纯函数：总睡眠时长**（= **各段时长之和**，⚠ **不裁**）。
 *
 * ## ⚠⚠⚠ 口径必须与**落库**逐位相等（oracle 复审 2026-11-20 修正；P0）
 *
 * - **落库侧**：`SleepNight.totalSleepMs` = **各段时长之和**（**不裁**）
 *   （`core/wearable/.../domain/SleepSession.kt` 的 `SleepNight.of`）；
 * - **界面侧**（本函数）= **各段时长之和**（**不裁**）⇒ ⇒ **两处同一个口径**。
 *
 * ⇒ ⇒ 同一夜**两处显示的数字必然相同**（⚠ 曾经一边裁一边不裁 ⇒ 数字对不上）。
 *
 * ⚠⚠ **为什么不能裁**：裁掉重叠 ⇒ 重叠区的那段时长被**扣掉**
 * ⇒ ⇒ 界面比落库**少算** ⇒ ⇒ 「同一夜两个数字」⇒ **静默造数据**。
 * ⇒ ⇒ 重叠的**融合**是**数据层**的活（见 [sleepSegmentsNormalized] 的 KDoc）⇒ ⇒ **本层不裁**。
 *
 * @param segments 分段（⚠ 非法段会被丢掉 ⇒ 与落库侧 `SleepNight.of` 的过滤口径一致）。
 * @return 总时长（毫秒；**没有合法段 ⇒ 0**）。
 */
fun sleepTotalDurationMsOf(segments: List<SleepSegmentUi>): Long =
    sleepSegmentsNormalized(segments).sumOf { it.endMs - it.startMs }

/**
 * **纯函数：这一晚的阶段覆盖度**（= 这一晚有没有阶段信息）。
 *
 * ## ⚠⚠⚠ 覆盖度类型 = **领域那一份**（oracle 复审 2026-11-20 修正）
 *
 * 覆盖度枚举直接用 `com.gohiking.core.wearable.domain.SleepStageCoverage`
 * ⇒ ⇒ **界面不再有第二份** ⇒ ⇒ 两边**不可能悄悄不同**
 * ⇒ ⇒ 界面说的「部分时段未提供阶段」与数据层的口径**恒一致**（⚠ 否则 = 界面编数据）。
 *
 * ⚠ **为什么不是布尔**：数据可能**一半有、一半没有**（多源：戒指有阶段 + 华为只有区间）
 * ⇒ ⇒ 界面要能说出「**部分时段**没有阶段」⇒ ⇒ 三态。
 *
 * ⚠ 口径 = 领域侧 `SleepNight.stageCoverage` 的那一条（⚠ 「有几段带阶段」）
 * ⇒ ⇒ 界面与数据层**同一口径**。
 *
 * @param segments 分段。
 * @return 覆盖度（**没有段 ⇒ [SleepStageCoverage.NONE]**）。
 */
fun sleepStageCoverageOf(segments: List<SleepSegmentUi>): SleepStageCoverage {
    if (segments.isEmpty()) return SleepStageCoverage.NONE
    val withStage = segments.count { it.stage != null }
    return when {
        withStage == 0 -> SleepStageCoverage.NONE
        withStage == segments.size -> SleepStageCoverage.FULL
        else -> SleepStageCoverage.PARTIAL
    }
}

/**
 * **纯函数：一个时刻 → 横轴上的归一化位置**（`0f` = 左端，`1f` = 右端）。
 *
 * ⚠ **超出域的会被夹到 `[0, 1]`** ⇒ 段不会被画到画布外面。
 *
 * @param timestampMs 时刻（epoch 毫秒）。
 * @param domainStartMs 域的左端。
 * @param domainEndMs 域的右端。
 * @return 归一化位置（`0f..1f`；⚠ **零长域 ⇒ `0f`**）。
 */
fun sleepTimeFractionOf(
    timestampMs: Long,
    domainStartMs: Long,
    domainEndMs: Long,
): Float {
    val spanMs = domainEndMs - domainStartMs
    if (spanMs <= 0L) return 0f
    val fraction = (timestampMs - domainStartMs).toDouble() / spanMs.toDouble()
    return fraction.toFloat().coerceIn(0f, 1f)
}

/**
 * **一个绘制块**（= 图上的一个「阶梯块」）。
 *
 * @property stage 该块的阶段；**null = 没有阶段** ⇒ 画成中性色（降级形态）。
 * @property startFraction 左端（`0f..1f`）。
 * @property endFraction 右端（`0f..1f`）。
 */
data class SleepTimelineBlock(
    val stage: SleepStage?,
    val startFraction: Float,
    val endFraction: Float,
)

/**
 * **纯函数：分段 → 绘制块**（⚠ **归并「紧邻 + 同阶段」的段**）。
 *
 * ## ⚠⚠ 为什么归并
 *
 * 参考图要求「段与段之间**不留缝**，换阶段处**颜色立刻变**」
 * ⇒ ⇒ **同阶段的连续段应该是**一整块（否则两块同色的圆角块中间会出现一道缺口
 * ⇒ 看起来像「断了」，而实际没断）⇒ ⇒ 圆角只出现在**真正的阶段切换处** ✓。
 *
 * ⚠⚠ **有间隔的同阶段段不归并**（`上一段结束 < 下一段开始`）⇒
 * ⇒ 中间那段空隙**保持空着**（= 那段时间没数据 ⇒ **不编**）。
 *
 * ⚠⚠⚠ **重叠的段：各自成块、如实画重叠**（oracle 复审 2026-11-20 修正）
 *
 * ⇒ 重叠时 `上一段结束 != 下一段开始` ⇒ **不归并** ⇒ ⇒ 两块**各自按原样**画
 * ⇒ ⇒ 重叠区**后画的那块盖住先画的那块**（⚠ 看上去是重叠的）
 * ⇒ ⇒ **绝不**在图层上裁一刀（⚠ 裁掉 = 丢阶段 = **界面编数据**）。
 *
 * @param segments 分段。
 * @param domainStartMs 域的左端。
 * @param domainEndMs 域的右端。
 * @return 绘制块（**时间升序**）。
 */
fun sleepTimelineBlocksOf(
    segments: List<SleepSegmentUi>,
    domainStartMs: Long,
    domainEndMs: Long,
): List<SleepTimelineBlock> {
    val normalized = sleepSegmentsNormalized(segments)
    if (normalized.isEmpty()) return emptyList()
    val blocks = ArrayList<SleepTimelineBlock>()
    var lastEndMs = Long.MIN_VALUE
    var lastStage: SleepStage? = null
    normalized.forEach { segment ->
        val startFraction = sleepTimeFractionOf(segment.startMs, domainStartMs, domainEndMs)
        val endFraction = sleepTimeFractionOf(segment.endMs, domainStartMs, domainEndMs)
        val mergeable = blocks.isNotEmpty() &&
            lastStage == segment.stage &&
            lastEndMs == segment.startMs
        if (mergeable) {
            blocks[blocks.lastIndex] = blocks.last().copy(endFraction = endFraction)
        } else {
            blocks += SleepTimelineBlock(segment.stage, startFraction, endFraction)
        }
        lastEndMs = segment.endMs
        lastStage = segment.stage
    }
    return blocks
}

/**
 * **纯函数：时长 → 小时 + 分钟**（大字排版用）。
 *
 * ⚠ **不足 1 小时 ⇒ 小时 = 0**（界面上只显示分钟）⇒ 界面的「小时」位不显示 `0`。
 *
 * @param durationMs 时长（毫秒；⚠ 负数 ⇒ 当 0）。
 * @return 小时 + 分钟。
 */
fun sleepDurationPartsOf(durationMs: Long): SleepDurationParts {
    val totalMinutes = durationMs.coerceAtLeast(0L) / 60_000L
    val hours = (totalMinutes / 60L).coerceAtMost(Int.MAX_VALUE.toLong())
    return SleepDurationParts(
        hours = hours.toInt(),
        minutes = (totalMinutes % 60L).toInt(),
    )
}

/**
 * **时长拆成小时 + 分钟**（大字排版用；纯数据 ⇒ 可单测）。
 *
 * @property hours 小时。
 * @property minutes 分钟（`0..59`）。
 */
data class SleepDurationParts(
    val hours: Int,
    val minutes: Int,
)

/**
 * **每个阶段的泳道权重**（⚠ 「清醒」是固定的一根细条；其余按权重分剩下的高度）。
 *
 * | 阶段 | 权重 | 说明 |
 * |---|---|---|
 * | 清醒 | 6 | ⚠ **固定 6dp**（顶部那根细条 ⇒ 无论有没有 REM 泳道都一样粗） |
 * | 浅睡 | 15 | 中间层 |
 * | 快速眼动 | 15 | ⚠ **只在数据里真有 REM 时才占一层**（见 [sleepDrawnLanesOf]） |
 * | 深睡 | 20 | 最底下、最厚（视觉重心压住底边） |
 */
val SLEEP_LANE_WEIGHTS: Map<SleepStage, Float> = mapOf(
    SleepStage.AWAKE to 6f,
    SleepStage.LIGHT to 15f,
    SleepStage.REM to 15f,
    SleepStage.DEEP to 20f,
)

/**
 * **纯函数：这一晚要画哪几条泳道**（⚠ **由数据决定** ⇒ 将来有 REM 源就自动多一层）。
 *
 * ## ⚠⚠⚠ 为什么 **REM 泳道默认不画**（所有者裁定 2026-11-20）
 *
 * 「**保留四档，REM 置灰标不可得**」+「阶梯图**不画 REM 泳道**」
 * ⇒ ⇒ 理由：**我们与戒指现在都产不出 REM**（阶段由我们自己的文件标定 ⇒ 没有 REM 这档）
 * ⇒ ⇒ 所以图上**不预留**那条空层（⚠ 预留一条永远空的层 = 白占地方）。
 *
 * ## ⚠⚠⚠ 但这条规则**不是写死的**（⇒ 将来有 REM 源时**自动点亮**）
 *
 * ⇒ 只要**数据里出现了 REM 段** ⇒ REM 就**自动占一层**（图上出现、图例也点亮）
 * ⇒ ⇒ 判定完全来自**数据**（[segments] 里的阶段），不是常量开关。
 *
 * ## ⚠ 固定层 = 清醒 / 浅睡 / 深睡
 *
 * ⇒ 这三层**永远画**（哪怕这一晚没有深睡 ⇒ 那条层空着）
 * ⇒ ⇒ 纵轴的阶梯是**固定的** ⇒ 换一天看，图的形状不会忽高忽低。
 *
 * @param segments 分段（⚠ 阶段可空 ⇒ 没有阶段 ⇒ 照旧只有那三层）。
 * @return 要画的泳道（**从上到下**）。
 */
fun sleepDrawnLanesOf(segments: List<SleepSegmentUi>): List<SleepStage> {
    val present = segments.mapNotNull { it.stage }.toSet()
    val drawn = LinkedHashSet<SleepStage>()
    drawn += SleepStage.AWAKE
    drawn += SleepStage.LIGHT
    drawn += SleepStage.DEEP
    // ⚠⚠ **REM 只在数据里真有它时才占一层**（⇒ 将来有 REM 源 ⇒ 自动出现）
    if (SleepStage.REM in present) drawn += SleepStage.REM
    return SLEEP_STAGE_TOP_DOWN_ORDER.filter { it in drawn }
}

/**
 * **纯函数：哪些阶段「不可得」**（⇒ 图例里**置灰** + 文案标「不可得」）。
 *
 * ## ⚠⚠⚠ **只有 REM 参与判定**（所有者裁定 2026-11-20）
 *
 * - 「**没有 REM 段**」才是真正的**不可得** —— 表侧自算不出（闭源 `libCPC.so`）、
 *   戒指也不给 REM ⇒ ⇒ 没有 ⇒ **置灰 + 标「不可得」**；
 *   ⇒⇒ 数据里**有了** REM ⇒ **自动点亮**（⇒ 将来有 REM 源 ⇒ 这条规则自动生效，**不用改常量**）；
 * - ⚠⚠ **深睡 / 浅睡 / 清醒 三档永远上色**（**不参与**本判定）。
 *
 * ## ⚠⚠⚠ 为什么三档**不许**按数据判定（**别再改回去**）
 *
 * 曾经有一版是「数据里没有该阶段的段 ⇒ 那一档就不可得 ⇒ 置灰」
 * ⇒ ⇒ **副作用**：某一晚**没有中途清醒** ⇒ 「清醒」那一档也被置灰
 * ⇒ ⇒ **语义是错的**：
 * - 「**某一晚没有清醒段**」是**信息**（那晚全程没醒）⇒ ⇒ **不是「数据缺失」**
 *   ⇒ ⇒ 用户读作「那一晚没有清醒时段」，**不是**「缺数据」；
 * - 只有「**没有 REM 段**」才是**能力上的不可得**（我们产不出这一档）。
 *
 * ⇒ ⇒ **判据不是「有没有数据」，而是「这一档我们产不产得出」**
 * ⇒ ⇒ 而「产不出」目前**只对 REM 成立** ⇒ ⇒ 判定**只对 REM 生效**。
 *
 * @param segments 分段。
 * @return 不可得的阶段集合（⚠ **至多只有 REM** ⇒ 其余三档永远上色）。
 */
fun sleepUnavailableStagesOf(segments: List<SleepSegmentUi>): Set<SleepStage> =
    if (segments.none { it.stage == SleepStage.REM }) setOf(SleepStage.REM) else emptySet()

/**
 * **纯函数：这一晚要列哪几档图例**（⚠ **没有阶段 ⇒ 一档都不列**）。
 *
 * ## ⚠⚠ 为什么要有这一层（纯逻辑 ⇒ 可单测）
 *
 * - 「**无阶段降级形态**」下（整晚没有阶段 ⇒ 图是一条中性色的实心带）
 *   ⇒ ⇒ **不列四色图例**（⚠ 没阶段就别列阶段）⇒ ⇒ 「不可得」文案**也不出现**
 *   （⚠ 否则用户会看到「快速眼动（不可得）」，而其实**整晚都没有阶段**）；
 * - ⇒ ⇒ 「**有阶段 ⇒ 列四档**（含 REM 那档，缺数据时置灰 + 标「不可得」）」。
 *
 * @param segments 分段。
 * @return 图例要列的档（⚠ **空列表 = 不列图例**）。
 */
fun sleepLegendStagesOf(segments: List<SleepSegmentUi>): List<SleepStage> =
    if (sleepStageCoverageOf(segments) == SleepStageCoverage.NONE) {
        emptyList()
    } else {
        SLEEP_STAGE_LEGEND_ORDER
    }

/**
 * **纯函数：把总高按泳道分掉**（⇒ 图表高度可调，比例不变）。
 *
 * ## ⚠⚠ 为什么「清醒」是**固定 6dp**、其余按权重分剩下的
 *
 * - ⚠ 清醒是**顶部那根细条** ⇒ 它的粗细**不该**随「有没有 REM 泳道」变
 *   ⇒ ⇒ 固定 6dp ⇒ 两种数据形态下**粗细一致**（视觉稳定）；
 * - ⚠ 其余各层按 [SLEEP_LANE_WEIGHTS] 的**比例**分掉剩下的高度
 *   ⇒ ⇒ 深睡永远最厚（视觉重心压底）。
 *
 * @param totalHeightDp 图表总高（dp）。
 * @param lanes 要画的泳道（**从上到下**；见 [sleepDrawnLanesOf]）。
 * @return 每个泳道的高度（dp；**顺序 = `lanes` 的顺序**）。
 */
fun sleepLaneHeightsDpOf(totalHeightDp: Float, lanes: List<SleepStage>): List<Float> {
    if (totalHeightDp <= 0f || lanes.isEmpty()) return lanes.map { 0f }
    val awakeWeight = SLEEP_LANE_WEIGHTS.getValue(SleepStage.AWAKE)
    val others = lanes.filter { it != SleepStage.AWAKE }
    // ⚠ `sumOf` **没有 Float 重载** ⇒ 用 fold（⚠ 免得编译不过）
    val othersWeight = others.fold(0f) { acc, stage -> acc + SLEEP_LANE_WEIGHTS.getValue(stage) }
    val rest = (totalHeightDp - awakeWeight).coerceAtLeast(0f)
    return lanes.map { stage ->
        when {
            stage == SleepStage.AWAKE -> awakeWeight
            othersWeight <= 0f -> 0f
            else -> rest * (SLEEP_LANE_WEIGHTS.getValue(stage) / othersWeight)
        }
    }
}

// ————————————————————————————————————————————————————————————————————————————
// ③ 组件
// ————————————————————————————————————————————————————————————————————————————

/**
 * **睡眠阶段时间轴**（阶梯块图 + 两端「入睡 / 醒来」标注）。
 *
 * ## ⭐ 形态规格（所有者参考图 2026-11-20 的骨架 —— **只要它的图**）
 *
 * - **横轴 = 一夜的时间**（入睡 → 醒来）；**纵轴 = 睡眠阶段的层级**（清醒在上、深睡在下）；
 * - ⚠⚠ **REM 泳道默认不画**（我们与戒指都产不出 REM ⇒ 不预留一条永远空的层；
 *   ⚠ **一旦数据里出现 REM 就自动多一层** ⇒ 见 [sleepDrawnLanesOf]）；
 * - **每一段 = 一个圆角矩形（阶梯块）**，画在**自己阶段的那一层**里
 *   ⇒ ⇒ 视觉上是一排**高低错落的台阶**；
 * - **段与段之间不留缝**（连续），**换阶段处颜色立刻变**；
 * - **没有网格线、没有坐标轴线** ⇒ 只有阶段块 + 两端的时间标注。
 *
 * ## ⚠⚠⚠ **它只是「一个指标下面挂的那张图」**（口径纠正 2026-11-20）
 *
 * ⚠ **不是独立区块、不是独立页、没有日期切换、没有大字时长**
 * ⇒ ⇒ 健康页上它与心率 / 步数**完全同构**：**一行指标 + 下面挂一张图**
 * ⇒ ⇒ 大字时长归**指标行**（值 = 「8 小时 49 分钟」，见 [sleepDurationTextOf]）
 * ⇒ ⇒ 本组件**只管图** ⇒ 它**不接**时长（⚠ 时长是**行**的事 ⇒ 图表不该背这个参数）。
 *
 * ## ⚠⚠ 降级形态（**没有阶段数据**时）
 *
 * 华为表侧**拿不到阶段**（阶段判定在闭源 `libCPC.so` 里 ⇒ 我们只拿到区间）
 * ⇒ ⇒ **不许把「无阶段」伪装成「有阶段」** ⇒ ⇒ 本组件**自动降级**：
 *
 * - **没有阶段的段** ⇒ 画成**中性色**（`neutral` 角色）＋ **占满整条高度**
 *   ⇒ ⇒ 整晚是一条**灰蒙蒙的实心带**（而不是彩色台阶）⇒ **一眼看得出「这晚没有阶段」**；
 * - 图例**不出现**（⚠ 没有阶段就别列阶段）⇒ 改由**一句说明**顶上（见 [SleepStageNote]）。
 *
 * ⚠⚠ **只有一套组件**：有没有阶段由**数据**决定（`SleepSegmentUi.stage` 可空）
 * ⇒ ⇒ 界面上**不判**「这是华为那档」⇒ 将来戒指侧接上阶段，**同一套组件**直接出彩色台阶。
 *
 * @param segments 分段（⚠ 阶段**可空** ⇒ 降级形态由数据决定）。
 * @param fallAsleepAtMs 入睡时刻（**null ⇒ 不标注**左端）。
 * @param wakeUpAtMs 醒来时刻（**null ⇒ 不标注**右端）。
 * @param colors 阶段配色（⚠ **由调用方从同一份调色板取** ⇒ 与图例、与其它图同源）。
 * @param modifier 修饰符。
 * @param height 图表高度（dp；⚠ 泳道比例不变 ⇒ 只影响粗细；⚠ **空态也占这么高** ⇒ 布局不跳）。
 * @param tzOffsetMinutes **那一晚的时区偏移**（分钟）；**null ⇒ 用系统时区**
 *   （⚠ 渲染「入睡 23:44」必须用**那一晚的偏移** ⇒ 否则改了时区看历史 ⇒ 时刻全错）。
 */
@Composable
fun SleepStageTimeline(
    segments: List<SleepSegmentUi>,
    fallAsleepAtMs: Long?,
    wakeUpAtMs: Long?,
    colors: SleepStageColors,
    modifier: Modifier = Modifier,
    height: Dp = SLEEP_TIMELINE_HEIGHT_DP.dp,
    tzOffsetMinutes: Int? = null,
) {
    val normalized = remember(segments) { sleepSegmentsNormalized(segments) }
    val domain = remember(normalized, fallAsleepAtMs, wakeUpAtMs) {
        sleepTimelineDomainOf(normalized, fallAsleepAtMs, wakeUpAtMs)
    }
    // ⚠⚠ **没有数据 ⇒ 空态占位**（不是「留一个空图框」）
    //   ⇒ ⚠ 空图框在用户眼里 = 「图坏了」⇒ ⇒ 换成一句说明（⚠ 槽位高度照旧 ⇒ 布局不跳）
    if (domain == null) {
        SleepEmptyPlaceholder(modifier = modifier, height = height)
        return
    }
    val blocks = remember(normalized, domain) {
        sleepTimelineBlocksOf(normalized, domain.first, domain.last)
    }
    // ⚠⚠⚠ **要画哪几条泳道 = 由数据决定**（⚠ REM 默认不画；将来有 REM 源 ⇒ 自动多一层）
    val lanes = remember(normalized) { sleepDrawnLanesOf(normalized) }
    val fallAsleepText = fallAsleepAtMs?.let { sleepClockTextOf(it, tzOffsetMinutes) }
    val wakeUpText = wakeUpAtMs?.let { sleepClockTextOf(it, tzOffsetMinutes) }
    val spoken = buildString {
        // ⚠ 指标名**取 core 的那一份**（`wear_metric_sleep`）⇒ 全仓一个口径（⚠ 不另起一个名）
        append(stringResource(CoreR.string.wear_metric_sleep))
        if (fallAsleepText != null) {
            append(' ')
            append(stringResource(R.string.health_sleep_fall_asleep, fallAsleepText))
        }
        if (wakeUpText != null) {
            append(' ')
            append(stringResource(R.string.health_sleep_wake_up, wakeUpText))
        }
    }
    Column(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                // ⚠ 读屏文案：图本身**没法读** ⇒ 给一句「几点睡、几点醒」
                .clearAndSetSemantics { contentDescription = spoken },
        ) {
            // ⚠⚠ **泳道高度 = 纯函数**（可单测）⇒ 画的时候只负责把 dp 换成 px
            val laneHeightsPx = sleepLaneHeightsDpOf(height.value, lanes).map { it * density }
            val laneTopsPx = ArrayList<Float>(laneHeightsPx.size)
            var accPx = 0f
            laneHeightsPx.forEach { laneHeightPx ->
                laneTopsPx += accPx
                accPx += laneHeightPx
            }
            blocks.forEach { block ->
                // ⚠⚠ **泳道下标 = 在「画出来的那几条」里的位置**
                //   ⇒ ⚠ **不是** [SleepStage.level]（REM 默认不画 ⇒ 下标会错位）
                val laneIndex = block.stage?.let { stage -> lanes.indexOf(stage).takeIf { it >= 0 } }
                val topPx = if (laneIndex == null) 0f else laneTopsPx[laneIndex]
                val bottomPx = if (laneIndex == null) {
                    size.height
                } else {
                    laneTopsPx[laneIndex] + laneHeightsPx[laneIndex]
                }
                // ⚠ **极短的段也要看得见**（「这一分钟醒了一下」不该完全消失）
                //   ⇒ 宽度兜一个最小值 ⇒ 宁可稍微盖住下一段，也别让这一段凭空不见。
                var startPx = block.startFraction * size.width
                var endPx = block.endFraction * size.width
                if (endPx - startPx < SLEEP_MIN_BLOCK_WIDTH_DP * density) {
                    endPx = startPx + SLEEP_MIN_BLOCK_WIDTH_DP * density
                }
                if (startPx < 0f) startPx = 0f
                if (endPx > size.width) endPx = size.width
                if (endPx <= startPx) return@forEach
                val color = if (block.stage == null) {
                    // ⚠⚠ **降级形态**：中性色 + 低透明度 ⇒ 一看就是「这里没有阶段信息」
                    colors.neutral.copy(alpha = SLEEP_NEUTRAL_ALPHA)
                } else {
                    colors.colorOf(block.stage)
                }
                val blockHeightPx = bottomPx - topPx
                // ⚠ 圆角不能超过块的一半（否则会被裁成奇怪的形状）
                val radiusPx = minOf(
                    SLEEP_BLOCK_CORNER_RADIUS_DP * density,
                    blockHeightPx / 2f,
                    (endPx - startPx) / 2f,
                )
                drawRoundRect(
                    color = color,
                    topLeft = Offset(startPx, topPx),
                    size = Size(endPx - startPx, blockHeightPx),
                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                )
            }
        }
        Spacer(Modifier.height(SLEEP_LABEL_GAP_DP.dp))
        // ⚠⚠ **两端标注**：「日期 + 入睡/醒来时刻」
        //   ⚠ 入睡 / 醒来**可空** ⇒ 对应那一端**不标注**（不写「入睡 —」这种鬼话）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            SleepEdgeLabel(
                dateMs = fallAsleepAtMs,
                eventText = fallAsleepText?.let { stringResource(R.string.health_sleep_fall_asleep, it) },
                tzOffsetMinutes = tzOffsetMinutes,
                modifier = Modifier.weight(1f),
            )
            SleepEdgeLabel(
                dateMs = wakeUpAtMs,
                eventText = wakeUpText?.let { stringResource(R.string.health_sleep_wake_up, it) },
                tzOffsetMinutes = tzOffsetMinutes,
                horizontalAlignment = Alignment.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * **纯函数：时长 → 指标行的取值**（「8 小时 49 分钟」）。
 *
 * ## ⚠⚠ 为什么时长是**行**的事、不是**图**的事
 *
 * 口径纠正（2026-11-20）：睡眠在健康页上**与其它指标同构**
 * ⇒ **一行指标（值 = 时长）+ 下面挂一张图** ⇒ ⇒
 * ⇒ **大字区块取消** ⇒ 时长回到**指标行的值位** ⇒ ⇒ 图表**不接**时长（⚠ 别背这个参数）。
 *
 * ## ⚠⚠ 两条排版规则（都是「不写废话」）
 *
 * - ⚠ **不足 1 小时 ⇒ 不出现「0 小时」**（只写分钟）；
 * - ⚠ **整分钟 ⇒ 不出现「0 分钟」**（只写小时）。
 *
 * ⚠ **量词由调用方给**（⚠ 文案只能在 Compose 侧取 ⇒ 纯函数不碰资源）。
 *
 * @param durationMs 时长（毫秒；⚠ 负数 ⇒ 当 0）。
 * @param hoursLabel 小时量词（例：「小时」/「h」）。
 * @param minutesLabel 分钟量词（例：「分钟」/「min」）。
 * @return 指标行的取值（例：「8 小时 49 分钟」/「45 分钟」）。
 */
fun sleepDurationTextOf(
    durationMs: Long,
    hoursLabel: String,
    minutesLabel: String,
): String {
    val parts = sleepDurationPartsOf(durationMs)
    return buildString {
        if (parts.hours > 0) {
            append(parts.hours)
            append(' ')
            append(hoursLabel)
            // ⚠ **整分钟 ⇒ 分钟那一截整个不写**（「8 小时」而不是「8 小时 0 分钟」）
            if (parts.minutes > 0) append(' ')
        }
        // ⚠ **分钟为 0 且已经有小时 ⇒ 不写「0 分钟」**；⚠ 一小时都没有 ⇒ 写「0 分钟」
        if (parts.minutes > 0 || parts.hours == 0) {
            append(parts.minutes)
            append(' ')
            append(minutesLabel)
        }
    }
}

/**
 * **空态占位**（这一晚什么都没有 ⇒ 说清楚「还没有」，**不画空图框**）。
 *
 * ⚠⚠ **占满图表的高度** ⇒ ⇒ 数据接上以后**布局不跳**（⚠ 页面不会「长高」一下）。
 *
 * @param modifier 修饰符。
 * @param height 占位高度（dp；⚠ 默认与图表同高）。
 */
@Composable
private fun SleepEmptyPlaceholder(
    modifier: Modifier = Modifier,
    height: Dp = SLEEP_TIMELINE_HEIGHT_DP.dp,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.health_sleep_empty_hint),
            fontSize = SLEEP_EMPTY_SP.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
        )
    }
}

/**
 * **一端的标注**（日期 + 事件文字）。
 *
 * ⚠ **时刻为空 ⇒ 整个不画**（⚠ 宁可少写，也不要写「入睡 —」）。
 *
 * @param dateMs 该端的事件时刻（epoch 毫秒）。
 * @param eventText 事件文字（「入睡 23:44」）。
 * @param tzOffsetMinutes **那一晚的时区偏移**（分钟）；**null ⇒ 用系统时区**。
 */
@Composable
private fun SleepEdgeLabel(
    dateMs: Long?,
    eventText: String?,
    modifier: Modifier = Modifier,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    tzOffsetMinutes: Int? = null,
) {
    if (dateMs == null || eventText == null) return
    Column(modifier = modifier, horizontalAlignment = horizontalAlignment) {
        Text(
            text = sleepDateTextOf(dateMs, tzOffsetMinutes),
            fontSize = SLEEP_EDGE_DATE_SP.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = eventText,
            fontSize = SLEEP_EDGE_EVENT_SP.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/**
 * **阶段图例**（四色色标 + 名称；**一行**，放不下**换行**）。
 *
 * ## ⚠⚠⚠ **「不可得」的档：色标置灰 + 文案标出**（所有者裁定 2026-11-20）
 *
 * - 「**保留四档**」⇒ 图例**永远列四档**（深睡 / 浅睡 / 快速眼动 / 清醒）；
 * - ⚠ 但**我们与戒指现在都产不出 REM** ⇒ REM 那一档的色标用**置灰态**
 *   ⇒ ⇒ **而且文案要标出「不可得」**（⚠ 只置灰不说 ⇒ 用户会以为是配色问题）；
 * - ⚠⚠ **只有 REM 会被置灰**（⚠ 深睡 / 浅睡 / 清醒 **永远上色**
 *   ⇒ 那一晚没有该阶段 ⇒ **图上就没有那一层** ⇒ 读作「那晚没有这一段」，**不是**「缺数据」）；
 * - ⚠⚠ **置灰与否由数据决定**（见 [sleepUnavailableStagesOf]）
 *   ⇒ ⇒ 将来出现 REM 源 ⇒ **自动点亮**（不用改任何常量）。
 *
 * ## ⚠⚠ 与健康页既有图例 [HealthChartLegend] **同一套规格**
 *
 * - 色标 = **14dp × 10dp 的圆角色块**（⚠ **不是圆点**）—— 真机反馈过「小点太小、不显眼」
 *   ⇒ 本模块沿用**同一规格**（⚠ **不改** [HealthChartLegend] 本身）⇒ 全页图例语言一致；
 * - 文字 = `labelMedium` + `onSurfaceVariant`（同款）；
 * - 排列 = [FlowRow]（⚠ **放不下自动换行** ⇒ 不竖排、不截断）；**左对齐**（与来源图例一致）。
 *
 * @param colors 阶段配色（⚠ **必须与图上是同一份** ⇒ 色标颜色 = 块的颜色）。
 * @param modifier 修饰符。
 * @param stages 图例条目（⚠ 默认 [SLEEP_STAGE_LEGEND_ORDER] = **深睡打头**、**四档齐全**）。
 * @param unavailableStages **不可得**的档（⚠ 默认空 ⇒ 全都按正常色）。
 *   ⇒ ⚠ 传进来的那些档 ⇒ **色标置灰 + 名字后面加「（不可得）」**。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SleepStageLegend(
    colors: SleepStageColors,
    modifier: Modifier = Modifier,
    stages: List<SleepStage> = SLEEP_STAGE_LEGEND_ORDER,
    unavailableStages: Set<SleepStage> = emptySet(),
) {
    if (stages.isEmpty()) return
    FlowRow(
        modifier = modifier,
        // ⚠ **左对齐**（⚠ 与健康页既有的来源图例 [HealthChartLegend] 同一套 ⇒ 全页图例语言一致）
        horizontalArrangement = Arrangement.spacedBy(SLEEP_LEGEND_ITEM_SPACING_DP.dp),
        verticalArrangement = Arrangement.spacedBy(SLEEP_LEGEND_ROW_SPACING_DP.dp),
    ) {
        stages.forEach { stage ->
            val unavailable = stage in unavailableStages
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        // ⚠⚠ **色块**（同 [HealthChartLegend]：14dp × 10dp、2dp 小圆角）
                        .size(width = SLEEP_LEGEND_SWATCH_WIDTH_DP.dp, height = SLEEP_LEGEND_SWATCH_HEIGHT_DP.dp)
                        .background(
                            color = if (unavailable) {
                                // ⚠⚠⚠ **置灰态**：不是那个阶段的颜色（⚠ 否则会与「浅睡的灰」撞）
                                //   ⇒ 用**中性色的淡版** ⇒ 一眼看出「这一档现在没有」
                                MaterialTheme.colorScheme.onSurfaceVariant
                                    .copy(alpha = SLEEP_UNAVAILABLE_ALPHA)
                            } else {
                                colors.colorOf(stage)
                            },
                            shape = RoundedCornerShape(SLEEP_LEGEND_SWATCH_CORNER_DP.dp),
                        ),
                )
                Spacer(Modifier.width(SLEEP_LEGEND_SWATCH_GAP_DP.dp))
                Text(
                    text = if (unavailable) {
                        // ⚠⚠⚠ **文案必须标出「不可得」**（⚠ 只置灰不说 ⇒ 用户会以为是配色问题）
                        sleepStageLabelOf(stage) +
                            stringResource(R.string.health_sleep_stage_unavailable_suffix)
                    } else {
                        sleepStageLabelOf(stage)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 阶段的**本地化名字**（图例用；⚠ 只取资源里那一份 ⇒ 不硬编码中文）。 */
@Composable
private fun sleepStageLabelOf(stage: SleepStage): String = when (stage) {
    SleepStage.DEEP -> stringResource(R.string.health_sleep_stage_deep)
    SleepStage.LIGHT -> stringResource(R.string.health_sleep_stage_light)
    SleepStage.REM -> stringResource(R.string.health_sleep_stage_rem)
    SleepStage.AWAKE -> stringResource(R.string.health_sleep_stage_awake)
}

/**
 * **「没有阶段」的说明**（一行；⚠ 降级形态的**文字信号**）。
 *
 * ## ⚠⚠ 为什么要这一行字
 *
 * 降级形态的图是**一条中性色的实心带** ⇒ 形状上已经和「彩色台阶」完全不同
 * ⇒ 但**光靠颜色**用户可能猜不出「是没数据，还是这个设备压根不报阶段」
 * ⇒ ⇒ **必须有一句明说**（⚠ 「未提供阶段」/「部分时段未提供阶段」）。
 *
 * ⚠ **没有阶段 ⇒ 不列四色图例**（⚠ 没数据就别列阶段）⇒ 这一行字**取代**图例。
 *
 * @param partial `true` = **部分**时段没有阶段；`false` = **整晚**都没有阶段。
 * @param colors 配色（⚠ 那个小色块 = 图上降级块的**同一个中性色** ⇒ 图与说明对得上）。
 * @param modifier 修饰符。
 */
@Composable
fun SleepStageNote(
    partial: Boolean,
    colors: SleepStageColors,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        // ⚠ **中性色小方块**（与图上的降级块**同一个颜色 + 同一个透明度** ⇒ 对得上）
        Box(
            Modifier
                .size(SLEEP_NOTE_SWATCH_DP.dp)
                .background(
                    colors.neutral.copy(alpha = SLEEP_NEUTRAL_ALPHA),
                    RoundedCornerShape(SLEEP_LEGEND_SWATCH_CORNER_DP.dp),
                ),
        )
        Spacer(Modifier.width(SLEEP_NOTE_SWATCH_GAP_DP.dp))
        Text(
            text = stringResource(
                if (partial) {
                    R.string.health_sleep_stage_note_partial
                } else {
                    R.string.health_sleep_stage_note_none
                },
            ),
            fontSize = SLEEP_NOTE_SP.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** 说明里那个中性色小方块的边长（dp）。 */
const val SLEEP_NOTE_SWATCH_DP: Int = 10

/** 说明里小方块与文字之间的间距（dp）。 */
const val SLEEP_NOTE_SWATCH_GAP_DP: Int = 6

/** 说明文字的字号（sp）。 */
const val SLEEP_NOTE_SP: Int = 12

/**
 * **「不可得」色标的置灰强度**（= 中性色的不透明度）。
 *
 * ⚠⚠ 为什么**不是**那个阶段自己的颜色：
 * - 浅睡那一档**本来就是灰**（`secondary`）⇒ 置灰若也用灰 ⇒ **两档撞在一起**；
 * - ⇒ 置灰用**中性色的淡版**（`onSurfaceVariant` × 30%）⇒ 一眼看出「这一档现在没有」；
 * - ⚠ 加上文案里的「（不可得）」⇒ **形状 + 文字两个信号** ⇒ 不会看成配色问题。
 */
const val SLEEP_UNAVAILABLE_ALPHA: Float = 0.3f

/**
 * **「阶段为本机自算」**（一句短说明；⚠ 紧跟在阶段图例下面）。
 *
 * ## ⚠⚠⚠ 为什么必须写这一句（所有者裁定 2026-11-20）
 *
 * 阶段是我们**用自己拿到的原始文件标定**出来的（⚠ 不与官方 App 的结果对照）
 * ⇒ ⇒ 用户看到彩色台阶，**很容易**以为那就是官方 App 里的阶段
 * ⇒ ⇒ 必须**明说**「这是本机算的」⇒ ⇒ 避免误认成官方数据。
 *
 * ## ⚠ 与「未提供阶段」**并存、不冲突**
 *
 * - 「**未提供阶段**」= **数据**层面的事（这一段我们压根没拿到阶段）；
 * - 「**阶段为本机自算**」= **来源**层面的事（拿到的那些阶段是我们自己算的）。
 *
 * ⇒ ⇒ 两者说的是**两件事** ⇒ 可以同时出现（⚠ 部分时段有阶段的形态下就会同时出现）。
 *
 * @param modifier 修饰符。
 */
@Composable
fun SleepStagesComputedNote(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.health_sleep_stage_locally_computed),
        fontSize = SLEEP_NOTE_SP.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        modifier = modifier,
    )
}

/**
 * 时刻 → 「HH:mm」。
 *
 * ⚠⚠ **时区 = 那一晚的偏移**（给了就用；没给才退回**手机本地时区**）
 *
 * ⇒ 「入睡 23:44」必须是**那一晚当地的 23:44** ⇒ 用户改了时区看历史 ⇒ 时刻不被篡改。
 * ⚠ 退化口（null ⇒ 系统时区）保留给「没有偏移信息」的旧调用点。
 */
private fun sleepClockTextOf(epochMs: Long, tzOffsetMinutes: Int? = null): String =
    Instant.ofEpochMilli(epochMs)
        .atZone(sleepZoneOf(tzOffsetMinutes))
        .format(SLEEP_CLOCK_FORMAT)

/** 日期 → 「M/d」（⚠ 紧凑 ⇒ 两端标注在窄屏上也放得下）。 */
private fun sleepDateTextOf(epochMs: Long, tzOffsetMinutes: Int? = null): String =
    Instant.ofEpochMilli(epochMs)
        .atZone(sleepZoneOf(tzOffsetMinutes))
        .format(SLEEP_DATE_FORMAT)

/**
 * **渲染那一刻用的时区**（⚠ 纯函数 ⇒ 可 JVM 单测）。
 *
 * ⚠⚠ **给了偏移 ⇒ 用偏移**（那一晚的本地时刻）；**没给 ⇒ 系统时区**（退化口）。
 * ⚠⚠ **偏移非法时退回系统时区**（⚠ 库里万一存了坏值 ⇒ 不能让整页崩掉）。
 */
internal fun sleepZoneOf(tzOffsetMinutes: Int?): ZoneId {
    if (tzOffsetMinutes == null) return ZoneId.systemDefault()
    return runCatching { ZoneOffset.ofTotalSeconds(tzOffsetMinutes * 60) }
        .getOrElse { ZoneId.systemDefault() }
}

// ————————————————————————————————————————————————————————————————————————————
// ④ 常量
// ————————————————————————————————————————————————————————————————————————————

/** 图表高度（dp）。 */
const val SLEEP_TIMELINE_HEIGHT_DP: Float = 56f

/** 阶梯块的圆角（dp）。 */
const val SLEEP_BLOCK_CORNER_RADIUS_DP: Float = 3f

/** 阶梯块的**最小宽度**（dp）—— ⚠ 极短的段也要看得见。 */
const val SLEEP_MIN_BLOCK_WIDTH_DP: Float = 1.5f

/** 降级形态（无阶段）的中性色的**不透明度**。 */
const val SLEEP_NEUTRAL_ALPHA: Float = 0.32f

/** 图表与两端标注之间的间距（dp）。 */
const val SLEEP_LABEL_GAP_DP: Int = 6

/** 空态占位里的说明字号（sp）。 */
const val SLEEP_EMPTY_SP: Int = 12

/** 两端标注的**日期**字号（sp）。 */
const val SLEEP_EDGE_DATE_SP: Int = 11

/** 两端标注的**事件**字号（sp）。 */
const val SLEEP_EDGE_EVENT_SP: Int = 11

/** 图例色标的宽（dp；⚠ 同 [HealthChartLegend]）。 */
const val SLEEP_LEGEND_SWATCH_WIDTH_DP: Int = 14

/** 图例色标的高（dp；⚠ 同 [HealthChartLegend]）。 */
const val SLEEP_LEGEND_SWATCH_HEIGHT_DP: Int = 10

/** 图例色标的圆角（dp；⚠ 同 [HealthChartLegend]）。 */
const val SLEEP_LEGEND_SWATCH_CORNER_DP: Int = 2

/** 图例「色标 ↔ 文字」的间距（dp；⚠ 同 [HealthChartLegend]）。 */
const val SLEEP_LEGEND_SWATCH_GAP_DP: Int = 6

/** 图例「项 ↔ 项」的间距（dp；⚠ 同 [HealthChartLegend]）。 */
const val SLEEP_LEGEND_ITEM_SPACING_DP: Int = 14

/** 图例「行 ↔ 行」的间距（dp；⚠ 同 [HealthChartLegend]）。 */
const val SLEEP_LEGEND_ROW_SPACING_DP: Int = 4

/** 时刻格式（时:分；⚠ 与健康页既有的 `TIME_FORMAT` 同口径）。 */
private val SLEEP_CLOCK_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

/** 日期格式（月/日；⚠ 紧凑）。 */
private val SLEEP_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d", Locale.ROOT)
