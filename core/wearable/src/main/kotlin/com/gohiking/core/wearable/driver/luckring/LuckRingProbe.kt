package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.driver.ble.BleGattProperties
import com.gohiking.core.wearable.driver.ble.BleGattServiceCatalog
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/**
 * **探针的一步**（**纯数据** ⇒ 可 JVM 单测）。
 *
 * @property id **稳定 id**（`P0` … `P9`）—— 日志 / 单测都靠它 ⇒ **不许改**。
 * @property cmd 命令类型（App → 设备）。
 * @property dataType 业务命令号。
 * @property payload 载荷（**空载荷合法**）。
 * @property purpose 这一步**想验什么**（日志里也打出来 ⇒ 真机一眼知道在试什么）。
 */
data class Step(
    val id: String,
    val cmd: LuckRingCmd,
    val dataType: LuckRingDataType,
    val payload: ByteArray,
    val purpose: String,
) {

    /** 载荷的 hex（**小写**、连续无空格；空载荷 ⇒ 空串）。 */
    val payloadHex: String get() = payload.toHexString()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Step) return false
        return id == other.id &&
            cmd == other.cmd &&
            dataType == other.dataType &&
            payload.contentEquals(other.payload) &&
            purpose == other.purpose
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + cmd.hashCode()
        result = 31 * result + dataType.hashCode()
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + purpose.hashCode()
        return result
    }
}

/**
 * **LuckRing 探针**（规格：`LUCKRING-PROBE-SPEC.md`）—— 把「静态复原（L1）」抬到「**真机验证过（L3）**」。
 *
 * ## ⭐ 纪律（**逐条照规格执行**）
 *
 * 1. **步超时 3 s**、**总预算 ≤ 45 s**；
 * 2. **用自有守护定时线程**（[ProtocolDeadline]）⇒ **不得**用协程 `withTimeout`；
 * 3. **探针排在正式取数流程之后**（⇒ 由驱动在「正式取数」之后才调用）；
 * 4. **默认关**（⇒ 驱动构造参数 `probeEnabled` 默认 `false`）；
 * 5. **全无回包 ⇒ 复位「跑过」标志**（⇒ 下次连接再试；一次失败不能让探针永久失效）；
 * 6. ⚠ **探针位不声明任何设备能力**（探针是**观测**，不是能力协商）。
 *
 * ## ⭐ 早停规则
 *
 * - **P0 的 GATT 目录里没有 `0000f618-…`** ⇒ 服务缺失 ⇒ **停止**；
 * - **P1 无回包** ⇒ 链路不通 ⇒ **停止 P2~P9**（把日志交给分析方）；
 * - P1 通了 ⇒ P2→P9 顺序跑完；某一步超时**只跳过该步**，继续下一步。
 *
 * ## ⚠ 只回**原始 hex**，不解析私有格式
 *
 * 解析留给离线分析方 ⇒ 探针只负责把字节**原样**吐出来。
 */
object LuckRingProbe {

    /** **日志 tag**（所有探针输出**一律**走这一个 ⇒ 一条 `adb logcat` 全捞）。 */
    const val LOG_TAG: String = "wearable.luckring.probe"

    /** **单步超时**（毫秒）= **3 s**。 */
    const val STEP_TIMEOUT_MS: Long = 3_000L

    /** **整轮墙钟预算**（毫秒）= **≤ 45 s**（10 步 × 3 s = 30 s ⇒ 余量 15 s）。 */
    const val TOTAL_BUDGET_MS: Long = 45_000L

    /** **P0 的步 id**（GATT 目录转储；⚠ **不发协议命令**）。 */
    const val STEP_ID_GATT_DUMP: String = "P0"

    /** **P1 的步 id**（设备信息；⚠ **P1 无回包 ⇒ 早停**）。 */
    const val STEP_ID_FIRST_COMMAND: String = "P1"

    /** **P9 的步 id**（实时测量开关组；⚠ **一条步发 5 个 dataType** ⇒ 见 [realtimeSwitchDataTypes]）。 */
    const val STEP_ID_REALTIME_SWITCH: String = "P9"

    /**
     * ⭐ **探针矩阵**（**10 步，顺序与载荷逐条钉死**）。
     *
     * | 步 | 命令 | 载荷 | 目的 |
     * |---|---|---|---|
     * | P0 | （**不发命令**） | — | **dump GATT 目录**（F618 下每个特征的 UUID + properties） |
     * | P1 | `cmd=3 REQUEST dt=2` | 空 | 链路是否通 / 续帧是否严格 20B / ACK 载荷是不是 1 字节 `01` |
     * | P2 | `cmd=1 SEND dt=104` | 9B（epoch 秒 + 时区偏移秒 + 格式位） | **设备认不认我们的时间同步** |
     * | P3 | `cmd=3 REQUEST dt=6` | 空 | 睡眠载荷布局 + 一次推多少 |
     * | P4 | `cmd=3 REQUEST dt=3` | 空 | 小载荷路径（≤ 10B ⇒ 单帧） |
     * | P5 | `cmd=3 REQUEST dt=4` | 空 | 步数 / 运动载荷 |
     * | P6 | `cmd=3 REQUEST dt=163` | 空 | 计步器同步载荷 |
     * | P7 | `cmd=1 SEND dt=120` | `{1,0}` | 不发 MIX_INFO 直接发 PAIR_FINISH 行不行 |
     * | P8 | `cmd=1 SEND dt=110` | TLV（内嵌 property 104 / 120） | MIX_INFO 载荷编码 |
     * | P9 | `cmd=1 SEND dt=24/20/18/45/46` | `{1}` | 开关语义与设备回包形态 |
     *
     * ⚠⚠ **P0 不是协议命令**（它是「目录转储」步）⇒ 它在矩阵里的 `cmd` / `dataType`
     * **只是占位**（执行器**不发**它，只转储目录 + 判定早停）。
     *
     * ⚠⚠ **P9 覆盖 5 个 dataType**（`24/20/18/45/46`，载荷都是 `{1}`）⇒
     * 矩阵里 P9 的 `dataType` 取**第一个**（`24`），执行器会**按 [realtimeSwitchDataTypes] 逐个发**。
     *
     * @param epochSeconds 时间同步用的 **epoch 秒**（P2 / P8 用）。
     * @param zoneOffsetSeconds 时区偏移**秒**（P2 / P8 用；⚠ **必填** ⇒ 不读系统默认时区）。
     * @param formatFlags 时间同步的格式位（P2 / P8 用）。
     * @return 探针步骤（**顺序即执行顺序**；**恰好 10 步**）。
     */
    fun matrix(
        epochSeconds: Long,
        zoneOffsetSeconds: Int,
        formatFlags: Int = 0,
    ): List<Step> {
        val timeSync = encodeTimeSync(epochSeconds, zoneOffsetSeconds, formatFlags)
        val pairFinish = byteArrayOf(1, 0)
        return listOf(
            Step(
                id = STEP_ID_GATT_DUMP,
                cmd = LuckRingCmd.REQUEST,
                dataType = LuckRingDataType.DEVICE_INFO,
                payload = ByteArray(0),
                purpose = "dump GATT 目录（F618 下每个特征的 UUID + properties）",
            ),
            Step(
                id = "P1",
                cmd = LuckRingCmd.REQUEST,
                dataType = LuckRingDataType.DEVICE_INFO,
                payload = ByteArray(0),
                purpose = "链路是否通 / 续帧是否严格 20B / ACK 载荷是不是 1 字节 01",
            ),
            Step(
                id = "P2",
                cmd = LuckRingCmd.SEND,
                dataType = LuckRingDataType.TIME,
                payload = timeSync,
                purpose = "设备认不认我们的时间同步（睡眠时间戳准不准的前提）",
            ),
            Step(
                id = "P3",
                cmd = LuckRingCmd.REQUEST,
                dataType = LuckRingDataType.SLEEP,
                payload = ByteArray(0),
                purpose = "睡眠载荷布局 + 一次推多少",
            ),
            Step(
                id = "P4",
                cmd = LuckRingCmd.REQUEST,
                dataType = LuckRingDataType.BATTERY,
                payload = ByteArray(0),
                purpose = "小载荷路径（≤ 10B ⇒ 单帧）",
            ),
            Step(
                id = "P5",
                cmd = LuckRingCmd.REQUEST,
                dataType = LuckRingDataType.REAL_SPORT,
                payload = ByteArray(0),
                purpose = "步数 / 运动载荷",
            ),
            Step(
                id = "P6",
                cmd = LuckRingCmd.REQUEST,
                dataType = LuckRingDataType.PEDOMETER,
                payload = ByteArray(0),
                purpose = "计步器同步载荷",
            ),
            Step(
                id = "P7",
                cmd = LuckRingCmd.SEND,
                dataType = LuckRingDataType.PAIR_FINISH,
                payload = pairFinish,
                purpose = "不发 MIX_INFO 直接发 PAIR_FINISH 行不行（跳过云端白名单）",
            ),
            Step(
                id = "P8",
                cmd = LuckRingCmd.SEND,
                dataType = LuckRingDataType.MIX_INFO,
                payload = encodeMixInfo(
                    listOf(
                        LuckRingMixProperty(LuckRingMixPropertyId.TIME, timeSync),
                        LuckRingMixProperty(LuckRingMixPropertyId.PAIR_FINISH, pairFinish),
                    ),
                ),
                purpose = "MIX_INFO 载荷编码（TLV：u16LE 区段长 + u8 条数 + {u16LE 总长 + u8 propId + data}×N）",
            ),
            Step(
                id = STEP_ID_REALTIME_SWITCH,
                cmd = LuckRingCmd.SEND,
                dataType = LuckRingDataType.REAL_HR_SWITCH,
                payload = byteArrayOf(1),
                purpose = "实时测量开关语义与设备回包形态（24/20/18/45/46 各一条）",
            ),
        )
    }

    /**
     * **P9 要逐个发的实时测量开关**（**5 个 dataType**，载荷都是 `{1}`）。
     *
     * ⚠ 顺序 = 规格表里的顺序（`24/20/18/45/46`）⇒ **不许改**。
     */
    fun realtimeSwitchDataTypes(): List<LuckRingDataType> = listOf(
        LuckRingDataType.REAL_HR_SWITCH,
        LuckRingDataType.REAL_O2,
        LuckRingDataType.REAL_BP,
        LuckRingDataType.REAL_HRV,
        LuckRingDataType.REAL_TEMP,
    )
}

/**
 * **探针的一步的结果**（**如实记账**：没回包就是没回包）。
 *
 * @property id 步骤 id（`P0` … `P9`）。
 * @property cmd 命令类型。
 * @property dataType 业务命令号。
 * @property payloadHex 发出去的载荷（hex）。
 * @property purpose 这一步想验什么。
 * @property responded **有没有回包**。
 * @property responseHex 回包**载荷**的 hex（**没回包 ⇒ null**）。
 * @property error 这一步**出错**的原因（**没出错 ⇒ null**）。
 */
data class LuckRingProbeResult(
    val id: String,
    val cmd: LuckRingCmd,
    val dataType: LuckRingDataType,
    val payloadHex: String,
    val purpose: String,
    val responded: Boolean,
    val responseHex: String? = null,
    val error: String? = null,
)

/**
 * **探针跑完的报告**。
 *
 * @property results 每一步的结果（**按执行顺序**）。
 * @property budgetExceeded 是不是**墙钟预算耗尽**而被放弃（**剩下的步骤没跑**）。
 * @property skipped 因为早停 / 预算耗尽而**没跑**的步骤数。
 * @property earlyStopped 是不是**早停**（P0 无 F618 或 P1 无回包）。
 */
data class LuckRingProbeReport(
    val results: List<LuckRingProbeResult>,
    val budgetExceeded: Boolean = false,
    val skipped: Int = 0,
    val earlyStopped: Boolean = false,
) {
    /** **哪几步回了包**（**id 列表**）—— 真机复测要的就是这个。 */
    val respondedIds: List<String> get() = results.filter { result -> result.responded }.map { result -> result.id }

    /** **有没有任何一步回了包**（⇒ 驱动据此决定要不要复位「跑过」标志）。 */
    val anyResponded: Boolean get() = results.any { result -> result.responded }
}

/**
 * **探针执行器**（跑矩阵、发命令、收帧、只回原始 hex）。
 *
 * ⚠ **观察者，不是发令者**：命令由 [LuckRingLink] 发（写操作必须串行 ⇒ 不能绕开链路层），
 * 本类**只订阅通知帧**并把字节**原样**打进日志。
 *
 * @property link 链路层（发命令）。
 * @property sourceFrames **原始通知帧流**（与链路层订阅的是同一条热流 ⇒ 两边都能收到）。
 * @property catalog 服务目录（P0 转储 + 早停判定）。
 * @property deadline 协议级截止时间（**步超时**走它 ⇒ 不用协程 `withTimeout`）。
 * @property epochSeconds 时间同步用的 epoch 秒。
 * @property zoneOffsetSeconds 时区偏移**秒**。
 */
class LuckRingProbeRunner(
    private val link: LuckRingLink,
    private val sourceFrames: Flow<ByteArray>,
    private val catalog: BleGattServiceCatalog,
    private val deadline: ProtocolDeadline,
    private val epochSeconds: Long,
    private val zoneOffsetSeconds: Int,
) {

    /**
     * **跑一轮探针**。
     *
     * @return 探针报告（**如实记账**：每一步有没有回包）。
     */
    suspend fun run(): LuckRingProbeReport = coroutineScope {
        val steps = LuckRingProbe.matrix(epochSeconds, zoneOffsetSeconds)
        val results = mutableListOf<LuckRingProbeResult>()
        val startedNs = System.nanoTime()

        // ① P0：GATT 目录转储（⚠ 不发命令）
        val hasService = dumpGattCatalog()
        if (!hasService) {
            Timber.i(
                "%s P0 GATT 目录里没有 %s ⇒ 早停（服务缺失）",
                LuckRingProbe.LOG_TAG,
                LuckRingProtocol.SERVICE_UUID,
            )
            return@coroutineScope LuckRingProbeReport(
                results = results,
                budgetExceeded = false,
                skipped = steps.size - 1,
                earlyStopped = true,
            )
        }

        // ② P1..P9
        for (step in steps) {
            if (step.id == LuckRingProbe.STEP_ID_GATT_DUMP) continue
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            if (elapsedMs >= LuckRingProbe.TOTAL_BUDGET_MS) {
                Timber.i(
                    "%s 预算耗尽（已用 %d ms）⇒ 放弃剩下的步骤",
                    LuckRingProbe.LOG_TAG,
                    elapsedMs,
                )
                return@coroutineScope LuckRingProbeReport(
                    results = results,
                    budgetExceeded = true,
                    skipped = steps.size - results.size - 1,
                    earlyStopped = false,
                )
            }
            val result = runStep(step)
            results.add(result)
            if (step.id == LuckRingProbe.STEP_ID_FIRST_COMMAND && !result.responded) {
                Timber.i("%s P1 无回包 ⇒ 链路不通 ⇒ 停止 P2~P9", LuckRingProbe.LOG_TAG)
                return@coroutineScope LuckRingProbeReport(
                    results = results,
                    budgetExceeded = false,
                    skipped = steps.size - results.size - 1,
                    earlyStopped = true,
                )
            }
        }
        LuckRingProbeReport(results = results)
    }

    /**
     * **P0：把 F618 服务下的每个特征逐个打出来**（UUID + properties 的十进制与十六进制）。
     *
     * @return 目录里**有没有** F618 服务。
     */
    private fun dumpGattCatalog(): Boolean {
        val service = catalog.service(LuckRingProtocol.SERVICE_UUID) ?: return false
        for (characteristic in service.characteristics) {
            val role = if (characteristic.properties and BleGattProperties.NOTIFY != 0) {
                "通知候选"
            } else {
                "写候选"
            }
            Timber.i(
                "%s GATT svc=%s char=%s props=%d(0x%s) ⇒ %s",
                LuckRingProbe.LOG_TAG,
                service.uuid,
                characteristic.uuid,
                characteristic.properties,
                characteristic.properties.toString(16),
                role,
            )
        }
        return true
    }

    /**
     * **跑一步**（发命令 ⇒ 等回包 ⇒ 如实记账）。
     *
     * @param step 这一步。
     * @return 这一步的结果。
     */
    private suspend fun runStep(step: Step): LuckRingProbeResult = coroutineScope {
        val reassembler = LuckRingReassembler()
        val responded = AtomicBoolean(false)
        var responseHex: String? = null
        var frameNumber = 0
        var headFrameHex: String? = null
        val signal = CompletableDeferred<Unit>()

        // ⚠ P9 覆盖 5 个 dataType ⇒ 目标是一张表
        val targets = if (step.id == LuckRingProbe.STEP_ID_REALTIME_SWITCH) {
            LuckRingProbe.realtimeSwitchDataTypes()
        } else {
            listOf(step.dataType)
        }

        val observer = async(start = CoroutineStart.UNDISPATCHED) {
            sourceFrames.collect { frame ->
                frameNumber++
                logFrame(step, frame, frameNumber)
                if (frame.isNotEmpty() && (frame[0].toInt() and 0xFF) == 0) {
                    headFrameHex = frame.toHexString()
                }
                when (val outcome = reassembler.accept(frame)) {
                    LuckRingReassembly.Pending -> Unit
                    is LuckRingReassembly.Failed -> Timber.w(
                        "%s %s 重组失败：%s",
                        LuckRingProbe.LOG_TAG,
                        step.id,
                        outcome.reason.name,
                    )
                    is LuckRingReassembly.Complete -> {
                        val message = outcome.message
                        if (targets.contains(message.dataType)) {
                            responded.set(true)
                            responseHex = message.payload.toHexString()
                            logComplete(step, message, headFrameHex)
                            signal.complete(Unit)
                        }
                        headFrameHex = null
                    }
                }
            }
        }

        var error: String? = null
        try {
            for (target in targets) {
                val sent = link.send(step.cmd, target, step.payload)
                if (!sent) {
                    error = "写失败"
                    break
                }
            }
            if (error == null) {
                // ⚠ **步超时 3 s**（走自有守护定时线程 ⇒ 不用协程 `withTimeout`）
                val finished = deadline.within(
                    LuckRingProbe.STEP_TIMEOUT_MS,
                    "luckring-probe=${step.id}",
                ) { signal.await() }
                if (finished == null) {
                    Timber.i(
                        "%s %s dt=%d cmd=%d ⇒ 无回包（超时 %d ms）",
                        LuckRingProbe.LOG_TAG,
                        step.id,
                        step.dataType.code,
                        step.cmd.code,
                        LuckRingProbe.STEP_TIMEOUT_MS,
                    )
                }
            }
        } finally {
            observer.cancel()
        }

        LuckRingProbeResult(
            id = step.id,
            cmd = step.cmd,
            dataType = step.dataType,
            payloadHex = step.payloadHex,
            purpose = step.purpose,
            responded = responded.get(),
            responseHex = responseHex,
            error = error,
        )
    }

    /** 逐帧日志（头帧带 total / len / cmd / dt；续帧带 seq）。 */
    private fun logFrame(step: Step, frame: ByteArray, frameNumber: Int) {
        val sub = LuckRingFrameCodec.decodeSubFrame(frame)
        if (sub == null) {
            Timber.i(
                "%s %s dt=%d cmd=%d ⇒ 帧#%d 长度不足 raw=%s",
                LuckRingProbe.LOG_TAG,
                step.id,
                step.dataType.code,
                step.cmd.code,
                frameNumber,
                frame.toHexString(),
            )
            return
        }
        if (sub.isHead) {
            Timber.i(
                "%s %s dt=%d cmd=%d ⇒ 帧#%d head total=%d len=%d cmd=%d dt=%d raw=%s",
                LuckRingProbe.LOG_TAG,
                step.id,
                step.dataType.code,
                step.cmd.code,
                frameNumber,
                sub.totalPages,
                sub.payloadLength,
                sub.rawCmd,
                sub.rawDataType,
                frame.toHexString(),
            )
        } else {
            Timber.i(
                "%s %s dt=%d cmd=%d ⇒ 帧#%d cont seq=%d raw=%s",
                LuckRingProbe.LOG_TAG,
                step.id,
                step.dataType.code,
                step.cmd.code,
                frameNumber,
                sub.seq,
                frame.toHexString(),
            )
        }
    }

    /** 一条消息收齐 ⇒ 「ACK 行」+「完成行」。 */
    private fun logComplete(step: Step, message: LuckRingMessage, headFrameHex: String?) {
        if (message.cmd == LuckRingCmd.ACK) {
            val code = message.payload.firstOrNull()?.toInt()?.and(0xFF) ?: 0
            Timber.i(
                "%s %s dt=%d cmd=%d ⇒ ACK cmd=%d dt=%d code=%02x raw=%s",
                LuckRingProbe.LOG_TAG,
                step.id,
                step.dataType.code,
                step.cmd.code,
                message.rawCmd,
                message.rawDataType,
                code,
                headFrameHex.orEmpty(),
            )
        }
        Timber.i(
            "%s %s dt=%d ⇒ 完成 bytes=%d raw=%s",
            LuckRingProbe.LOG_TAG,
            step.id,
            message.dataType?.code ?: 0,
            message.payload.size,
            message.payload.toHexString(),
        )
    }
}

/**
 * **字节 → 小写 hex**（**连续无空格**；探针的 `raw=` 一律用它）。
 *
 * ⚠ **纯函数**（探针的日志格式要能被离线分析方逐字复现 ⇒ 格式不许飘）。
 */
internal fun ByteArray.toHexString(): String {
    if (isEmpty()) return ""
    val out = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt() and 0xFF
        out.append(HEX_DIGITS[value shr 4])
        out.append(HEX_DIGITS[value and 0x0F])
    }
    return out.toString()
}

/** 十六进制字符表（**小写**）。 */
private const val HEX_DIGITS: String = "0123456789abcdef"
