package com.gohiking.core.wearable.driver.huawei

/**
 * **一个分钟的健康数据**（service `0x07` 的「分钟数据块」解析结果）。
 *
 * ⚠ **所有数值字段都可能缺测** ⇒ 一律是可空 `Int?`：
 * `null` = 该分钟**没有**这项测量（**不是** 0，也**不是**把哨兵 `0xFF` 当成 255）。
 */
data class HuaweiMinuteRecord(
    /** 该分钟的 Unix **毫秒**（= 块起始秒 + 块内偏移秒）× 1000。 */
    val timeMs: Long,
    /** 心率（bpm）。 */
    val heartRateBpm: Int?,
    /** 血氧 SpO₂（%）。 */
    val spo2Percent: Int?,
    /** 静息心率（bpm）。 */
    val restingHeartRateBpm: Int?,
    /** 步数（**原始整数**；单位待定）。 */
    val stepCount: Int?,
    /** 卡路里（**原始整数**；单位待定）。 */
    val calories: Int?,
    /** 距离（**原始整数**；单位待定）。 */
    val distance: Int?,
)

/**
 * **华为手表 service `0x07`「分钟数据块」解析器**（纯 Kotlin 纯函数 ⇒ 可 JVM 单测）。
 *
 * ## 为什么是「拉历史」而不是实时流
 *
 * 华为手表的健康数据**不走实时流**：先查计数、再按块拉分钟数据；
 * **心率 / 血氧藏在每分钟的「位掩码字节」里**（本类的唯一职责）。
 *
 * ## 块响应结构（命令 `0x070B` 的响应 payload = TLV）
 *
 * ```
 * 0x81 {                              ← 外层 tag 0x81
 *    2 = 块号（2B 大端）
 *    3 = 块起始 Unix 秒（4B 大端）
 *    0x84 × N {                       ← 每分钟一个子 TLV
 *       5 = 该分钟在块内的偏移（1B，**有符号**）
 *       6 = 该分钟的**原始字节**（变长）
 *    }
 * }
 * ```
 *
 * ⚠ **入参是「命令字之后」的 TLV 载荷**（`HuaweiFrame.tlvBytes` 那一层）。
 *
 * ## 分钟原始字节的位掩码结构
 *
 * ```
 * [mask1] [mask2?] [值…]
 * ```
 *
 * - `mask1` 的 **0x80 置位 ⇒ 紧随一个 `mask2`**；否则**没有** mask2。
 * - **值的排列顺序**：`mask1` 的位从 **0x01 → 0x40**（升序），然后 `mask2` 的位从
 *   **0x01 → 0x80**（升序）。
 * - 每个「值」的**长度由它对应的位决定**（见 [MASK1_VALUE_LENGTH] / [MASK2_VALUE_LENGTH]）：
 *
 * | 掩码 | 位 | 长度 | 含义 |
 * |---|---|---|---|
 * | mask1 | 0x01 | 2 | 未知（跳过） |
 * | mask1 | 0x02 | 2 | **步数** |
 * | mask1 | 0x04 | 2 | **卡路里**（单位待定） |
 * | mask1 | 0x08 | 2 | **距离**（单位待定） |
 * | mask1 | 0x10 | 2 | 未知（跳过） |
 * | mask1 | 0x20 | 1 | 未知（跳过） |
 * | mask1 | 0x40 | 1 | **心率 (bpm)** |
 * | mask2 | 0x01 | 1 | **血氧 SpO₂ (%)** |
 * | mask2 | 0x02 | 1 | **静息心率** |
 * | mask2 | 0x04 / 0x08 / 0x10 / 0x20 / 0x40 / 0x80 | 1 | 未知（跳过） |
 *
 * - **哨兵**：**1 字节**字段的值 `0xFF` ⇒ 「无测量」⇒ 该字段为 `null`。
 * - 2 字节的字段按**大端**（2B BE）解读。
 * - ⚠ **未知字段也必须按上表的正确长度跳过**（长度不同 ⇒ 偏移会错 ⇒ 后续值全错）。
 *
 * ## ⚠⚠ 字段表的官方出处（2026-11-19 反编译实证，**别再凭感觉调**）
 *
 * 上表的**位长表与取值顺序**与华为官方 App 的反编译实现**逐项一致** ⇒ **本类没有错位**：
 *
 * | 官方类 | 位置 | 作用 |
 * |---|---|---|
 * | `meb`（`FitnessUnTlvSample`） | `02-decompiled/jadx/classes11/sources/defpackage/meb.java` | **位长表**（`d()` 方法）与**取值顺序**（`b(byte[],String,Map,List)`） |
 * | `mwq`（`BasicUnTlvSample`） | 同目录 `mwq.java` | 手环版位长表（比手表版多一个 **参数 10 = 2 字节**） |
 * | `mdi`（`FitnessMgrStorage`） | 同目录 `mdi.java` | **样本类型 → HiHealth 数据类型**（`a(int)`）与**合法值域**（`b(int,int)`） |
 *
 * - **位长表**（`meb.d()`）：参数索引 → 字节数 = `0:2 1:2 2:2 3:2 4:2 5:1 6:1 8:1 9:1`
 *   （**索引 7 被跳过** ⇒ 这就是「mask1 的 `0x80` 只能表示『后面还有 mask2』」的原因）
 *   ⇒ 换算成位掩码就是本类 KDoc 上表：`mask1` 的 `0x01~0x10` 各 **2 字节**、`0x20`/`0x40` 各 **1 字节**。
 * - **取值顺序**（`meb.b()`）：**按参数索引升序**依次取值 ⇒
 *   `mask1` 的 `0x01→0x40` 取完，再取 `mask2` 的 `0x01→0x80` ⇒ **与本类一致**。
 * - **语义**（`meb.c()` 参数索引 → 样本类型，`mdi.a()` 样本类型 → HiHealth 类型）：
 *
 * | 参数索引 | 掩码位 | 字节 | 样本类型 | HiHealth 类型 | 含义 | 本类字段 |
 * |---|---|---|---|---|---|---|
 * | 0 | mask1 `0x01` | 2 | 4 | 6 | （未命名） | 跳过 |
 * | 1 | mask1 `0x02` | 2 | 1 | 2 | **步数** | [HuaweiMinuteRecord.stepCount] |
 * | 2 | mask1 `0x04` | 2 | 2 | 4 | **卡路里**（×1000） | [HuaweiMinuteRecord.calories] |
 * | 3 | mask1 `0x08` | 2 | 3 | 3 | **距离**（米） | [HuaweiMinuteRecord.distance] |
 * | 4 | mask1 `0x10` | 2 | 5 | 5 | 距离（带海拔） | 跳过 |
 * | 5 | mask1 `0x20` | 1 | 6 | 2018 | （未命名） | 跳过 |
 * | 6 | mask1 `0x40` | 1 | 7 | **2002** | **心率**（合法值域 `< 255`） | [HuaweiMinuteRecord.heartRateBpm] |
 * | 8 | mask2 `0x01` | 1 | 8 | **2103** | **血氧 %**（合法值域 **`≤ 100`**） | [HuaweiMinuteRecord.spo2Percent] |
 * | 9 | mask2 `0x02` | 1 | 9 | 2105 | **静息心率**（值域 `< 255`） | [HuaweiMinuteRecord.restingHeartRateBpm] |
 *
 * ⚠ **为什么不能凭感觉改位长**：错位后的值域**非常像血氧**
 * （血氧 88~98 vs 心率 55~110）⇒ 肉眼几乎看不出错位。
 * ⇒ 改位长前必须先拿**真机字节**复算（见 `HuaweiMinuteDataRealBytesTest`）。
 *
 * ⚠ **与官方的一处已知差异（解析层保留、消费层已对齐）**：官方 App 对**任何 `≤ 0` 的值都判无效**
 * （`mdi.b(int,int)` 的第一行 `if (i2 <= 0) return false;`），
 * 而本类（**解析层**）只把 **`0xFF`** 当哨兵 ⇒ 本类**会给出 `0`**。
 * 实测「静息心率」槽位（参数 9）有 652/659 个分钟是 `0` ⇒ **官方会丢弃、本类保留**。
 * ⚠⚠ **审查修复：STD-1-14** —— **消费层已对齐官方口径**：
 * [com.gohiking.core.wearable.driver.huawei.HuaweiSession] 的 `toHealthSamples`
 *   对**心率 / 血氧 / 步数 / 卡路里 / 距离**一律按 **≤ 0 判无效 ⇒ 不产出样本**
 *   ⇒ ⇒ **不会把 `0` 当成有效值落到库里**；
 *   ⚠ 解析层**仍保留 `0`**（⚠ 那一层只做字节级解码 ⇒ 不做值域判定）。
 *
 * ⚠ **mask2 的高位（`0x04`~`0x80`）是「未验证区」**：官方手表版位长表只定义了
 * **参数 8 / 9**（即 mask2 的 `0x01` / `0x02`），**参数 10 只在手环版**（`mwq.d()`）里定义
 * （且长度是 **2 字节**，与本类按 1 字节跳过**不一致**）。
 * 真机实测（2026-11-19 全量 8783 个分钟条目）**mask2 只出现过 `0x01` / `0x02` / `0x03`**
 * ⇒ 这条分支**从未被触发**。⚠ 若哪天表侧开始置这些位，**必须重新取证**（别默认 1 字节）。
 */
object HuaweiMinuteData {

    /** 命令字：service `0x07` + command `0x0B`（分钟数据块）。 */
    const val COMMAND: Int = 0x070B

    /**
     * **块内偏移的时间单位（秒）**。
     *
     * ⚠ **= 60**：块内偏移是**分钟序号**，不是秒。
     *
     * **证据（反编译实证，2026-11-19）**：官方 App 的样本解析器
     * （`meb.java` 的 `c(List<men>, long, int, int, int)`）里写的是
     * `long j2 = i * 60;`，然后 `menVar.a(j + j2)` —— 即
     * **样本时刻 = 块起始秒 + 偏移 × 60**。
     * 旁证：同文件的 `men`（= `Sample`）构造器把 `duration` 默认设成 **60**
     * ⇒ 每条样本覆盖 **60 秒**（分钟粒度）。
     *
     * ⚠ 此前本常量误取 **1**（秒）⇒ 同一块里第 2 个及以后的分钟**时间戳会重叠**（都落在块起始秒那一秒）
     * ⇒ 落库时同一秒多条样本、且「现在几点」永远停在块起始时刻。**已按反编译订正。**
     */
    const val OFFSET_UNIT_SECONDS: Int = 60

    // ------------------------------------------------------------------ TLV 标签

    /** 外层容器 tag（`0x81`）。 */
    private const val TAG_BLOCK = 0x81

    /** 子 TLV tag：**块号**（2B 大端）。 */
    private const val TAG_BLOCK_NUMBER = 0x02

    /** 子 TLV tag：**块起始 Unix 秒**（4B 大端）。 */
    private const val TAG_BLOCK_START = 0x03

    /** 子 TLV tag：**分钟条目**（每个分钟一个）。 */
    private const val TAG_MINUTE = 0x84

    /** 分钟条目子 TLV tag：块内偏移（1B，**有符号**）。 */
    private const val TAG_OFFSET = 0x05

    /** 分钟条目子 TLV tag：分钟的**原始字节**（变长）。 */
    private const val TAG_RAW = 0x06

    // ------------------------------------------------------------------ 位掩码

    /** `mask1` 的位（**升序** 0x01 → 0x40）。 */
    private val MASK1_BITS = listOf(0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40)

    /** `mask2` 的位（**升序** 0x01 → 0x80）。 */
    private val MASK2_BITS = listOf(0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80)

    /** `mask1` 的 0x80 位（**只表示「后面有 mask2」**，本身不带值）。 */
    private const val MASK1_HAS_MASK2 = 0x80

    /**
     * `mask1` 每个位对应的**值长度（字节）**。
     *
     * ⚠ **未知字段的长度也在这里**（0x01 / 0x10 是 **2 字节**、0x20 是 **1 字节**）——
     * 长度错了，后面所有值都会错位。
     */
    private fun mask1ValueLength(bit: Int): Int = when (bit) {
        0x01, 0x02, 0x04, 0x08, 0x10 -> 2
        0x20, 0x40 -> 1
        else -> 0
    }

    /** `mask2` 每个位对应的**值长度（字节）**——全部 1 字节。 */
    private const val MASK2_VALUE_LENGTH = 1

    /** 哨兵：**1 字节**字段的 `0xFF` ⇒ 无测量。 */
    private const val SENTINEL_NO_VALUE = 0xFF

    // ------------------------------------------------------------------ 公开 API

    /**
     * 解析 `0x070B` 的响应 payload ⇒ 分钟列表（**按时间升序**）。
     *
     * @param payload `0x070B` 响应的 **TLV 载荷**（**去掉前 2 字节命令字**之后的部分）。
     * @return 解析出的分钟列表；**数据残缺 ⇒ 返回空列表或已解析出的部分，绝不抛异常**。
     */
    fun parseBlock(payload: ByteArray): List<HuaweiMinuteRecord> {
        val records = parseBlockInternal(payload)
        if (records.isNotEmpty()) return records
        // 容错：调用方若误把「命令字 + TLV」整包传进来 ⇒ 去掉前 2 字节命令字再试一次。
        if (payload.size > 2 &&
            (payload[0].toInt() and 0xFF) == ((COMMAND shr 8) and 0xFF) &&
            (payload[1].toInt() and 0xFF) == (COMMAND and 0xFF)
        ) {
            return parseBlockInternal(payload.copyOfRange(2, payload.size))
        }
        return emptyList()
    }

    /**
     * 解析**单个分钟**的原始字节（便于单测）。
     *
     * @param raw 分钟的原始字节（`[mask1] [mask2?] [值…]`）。
     * @param timeMs 该分钟的 Unix 毫秒；**单独解析分钟时拿不到时间 ⇒ 传 0**。
     * @return 解析结果；**字节不足以解出该分钟 ⇒ null**（不抛异常）。
     */
    fun parseMinute(raw: ByteArray, timeMs: Long = 0L): HuaweiMinuteRecord? {
        if (raw.isEmpty()) return null

        var index = 0
        val mask1 = raw[index].toInt() and 0xFF
        index += 1

        var mask2 = 0
        if (mask1 and MASK1_HAS_MASK2 != 0) {
            // ⚠ mask1 的 0x80 只表示「后面跟着一个 mask2」，它自己**不带值**。
            if (index >= raw.size) return null
            mask2 = raw[index].toInt() and 0xFF
            index += 1
        }

        var stepCount: Int? = null
        var calories: Int? = null
        var distance: Int? = null
        var heartRateBpm: Int? = null
        var spo2Percent: Int? = null
        var restingHeartRateBpm: Int? = null

        // mask1 的值：位从 0x01 → 0x40 **升序**。
        for (bit in MASK1_BITS) {
            if (mask1 and bit == 0) continue
            val length = mask1ValueLength(bit)
            if (index + length > raw.size) return null // 截断 ⇒ 该分钟不可解析
            when (bit) {
                0x02 -> stepCount = readUInt16(raw, index)
                0x04 -> calories = readUInt16(raw, index)
                0x08 -> distance = readUInt16(raw, index)
                0x40 -> heartRateBpm = readUInt8OrNull(raw, index)
                else -> Unit // 未知字段：按长度跳过（长度见 mask1ValueLength）
            }
            index += length
        }

        // mask2 的值：位从 0x01 → 0x80 **升序**（全部 1 字节）。
        for (bit in MASK2_BITS) {
            if (mask2 and bit == 0) continue
            val length = MASK2_VALUE_LENGTH
            if (index + length > raw.size) return null
            when (bit) {
                0x01 -> spo2Percent = readUInt8OrNull(raw, index)
                0x02 -> restingHeartRateBpm = readUInt8OrNull(raw, index)
                else -> Unit // 未知字段：跳过 1 字节
            }
            index += length
        }

        return HuaweiMinuteRecord(
            timeMs = timeMs,
            heartRateBpm = heartRateBpm,
            spo2Percent = spo2Percent,
            restingHeartRateBpm = restingHeartRateBpm,
            stepCount = stepCount,
            calories = calories,
            distance = distance,
        )
    }

    // ------------------------------------------------------------------ 内部实现

    /** 解析块（不做命令字兜底）。 */
    private fun parseBlockInternal(payload: ByteArray): List<HuaweiMinuteRecord> {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return emptyList()
        val blocks = tlvs.filter { it.tag == TAG_BLOCK }
        val result = mutableListOf<HuaweiMinuteRecord>()
        if (blocks.isEmpty()) {
            // 容错：没有 0x81 外壳时，把顶层 TLV 直接当容器看。
            result += parseContainer(tlvs)
        } else {
            for (block in blocks) {
                val inner = HuaweiTlvCodec.parse(block.value) ?: continue
                result += parseContainer(inner)
            }
        }
        return result.sortedBy { it.timeMs }
    }

    /** 解析容器（`0x81` 的内容）：块起始 + 若干 `0x84` 分钟条目。 */
    private fun parseContainer(tlvs: List<HuaweiTlv>): List<HuaweiMinuteRecord> {
        val startSeconds = HuaweiTlvCodec.find(tlvs, TAG_BLOCK_START)?.asUInt() ?: return emptyList()
        val result = mutableListOf<HuaweiMinuteRecord>()
        for (tlv in tlvs) {
            if (tlv.tag != TAG_MINUTE) continue
            val record = parseMinuteEntry(tlv.value, startSeconds) ?: continue
            result += record
        }
        return result
    }

    /**
     * 解析一个 `0x84` 分钟条目。
     *
     * 结构：`0x84 { 5 = 偏移（1B 有符号）, 6 = 原始字节 }`。
     * ⚠ 容错：`0x84` 的值也可能直接是「偏移 1B + 原始字节」（无内嵌 TLV）⇒ 兜底按此解读。
     */
    private fun parseMinuteEntry(value: ByteArray, blockStartSeconds: Long): HuaweiMinuteRecord? {
        if (value.isEmpty()) return null

        val nested = HuaweiTlvCodec.parse(value)
        val offset: Int
        val raw: ByteArray
        if (nested != null && nested.any { it.tag == TAG_RAW }) {
            val offsetTlv = nested.firstOrNull { it.tag == TAG_OFFSET } ?: return null
            val rawTlv = nested.firstOrNull { it.tag == TAG_RAW } ?: return null
            offset = offsetTlv.value.firstOrNull()?.toInt()?.and(0xFF) ?: return null
            raw = rawTlv.value
        } else {
            offset = value[0].toInt() and 0xFF
            raw = value.copyOfRange(1, value.size)
        }

        // ⚠ 偏移是**有符号**的（1B ⇒ -128..127）。
        val signedOffset = offset.toByte().toLong()
        val seconds = blockStartSeconds + signedOffset * OFFSET_UNIT_SECONDS
        return parseMinute(raw, timeMs = seconds * 1000L)
    }

    /** 读 2 字节大端无符号整数。 */
    private fun readUInt16(raw: ByteArray, index: Int): Int =
        ((raw[index].toInt() and 0xFF) shl 8) or (raw[index + 1].toInt() and 0xFF)

    /** 读 1 字节；**哨兵 `0xFF` ⇒ null（无测量）**。 */
    private fun readUInt8OrNull(raw: ByteArray, index: Int): Int? {
        val value = raw[index].toInt() and 0xFF
        return if (value == SENTINEL_NO_VALUE) null else value
    }
}
