package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.driver.ble.BleCharacteristicSpec
import com.gohiking.core.wearable.driver.ble.BleGattClient
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * **LuckRing 链路层**（GATT 之上的「请求 / 应答」时序）。
 *
 * ## ⭐ 四条硬约束（**每一条都是协议/传输层逼出来的，不是风格选择**）
 *
 * ### ① 写操作必须**串行**
 *
 * [com.gohiking.core.wearable.driver.ble.AndroidBleGattClient] 只有**一个**在途写槽
 * ⇒ 两个并发 `write()` 会**互相覆盖**（后一个把前一个的挂起点顶掉 ⇒ 前一个永远收不到写回调）
 * ⇒ ⇒ 本类用**单一写队列**（[Channel] + **单一写者协程**）把写操作排成一条线
 * ⇒ ⇒ **绝不**直接并发调 `client.write`。
 *
 * ### ② 协议**没有 txid**（帧 byte3 恒 0）⇒ 请求-应答只能靠 **dataType** 关联
 *
 * ⇒ **同一 dataType 同一时刻只允许一条命令在途** ⇒ 本类按 dataType 各挂一把
 * [Mutex]（**单飞 FIFO**：后来的同 dataType 命令排队等前一条收场）。
 *
 * ### ③ **ACK 与数据帧共用 dataType** ⇒ **两个挂起表必须分开**
 *
 * `pendingData[dataType]`（等数据）与 `pendingAck[dataType]`（等 ACK）**各一张表**
 * ⇒ 否则设备先回 ACK 后回数据时，两个应答会**互相顶掉**（等数据的被 ACK 顶走 ⇒ 载荷丢失）。
 *
 * ### ④ **先订阅、后发请求**
 *
 * 通知流是 `replay = 0` 的**热流** ⇒ 晚订阅会**丢帧** ⇒ 驱动必须先 `subscribe` 再发命令；
 * 本类的收集协程在**构造时**就挂上（早于任何命令）⇒ 帧不会漏。
 *
 * ## ⭐ 超时策略（**明确裁决，照做**）
 *
 * | 场景 | 裁决 | 理由 |
 * |---|---|---|
 * | **数据超时 10 s** | 返回 `null` + 日志，**不断连** | 取不到就等下个周期（PRD `F-WEAR-48`） |
 * | **ACK 超时 20 s** | **强制断连**（独占档）/ **只让本次请求失败**（共存档） | 对齐官方 `CEDevQueue` 的 20 s ⇒ 断连 |
 * | **写失败** | 记日志 + 返回 `false`，**不重试、不断连** | 官方 `maxSendFailTime=0` 同样不重试 |
 *
 * ⚠ **所有超时一律走 [ProtocolDeadline.within]**（自有守护定时线程）⇒ **禁止**协程 `withTimeout`
 * （真机实证：全局 `DefaultExecutor` 被第三方 SDK 卡住 342.9 s ⇒ 全 App 超时一起失效）。
 *
 * ## ⭐ 共存档（`runMode` ≠ [LuckRingRunMode.EXCLUSIVE]）的两条规则
 *
 * ⚠ **只在这两条规则上**与独占档不同 ⇒ ⇒ **独占档的行为逐字不变**。
 *
 * 1. **只 ACK 自己请求过的 dataType** ——
 *    协议**没有会话隔离**（帧 byte3 恒 `0` ⇒ 没有 txid ⇒ 请求-应答只能靠 dataType 关联）
 *    ⇒ ⇒ 官方 App 请求的 dataType 与我们撞上时，**它的应答会串到我们这边**；
 *    ⚠ 更糟的是：**我们回的 `cmd=4` ACK 会终止官方 App 那一轮传输**
 *    ⇒ ⇒ 官方 App 可能把半截数据当完整结果落库 ⇒ ⇒ **必须避免 ACK 别人请求的数据**。
 *    ⇒ ⇒ 共存档维护「**在途请求的 dataType 集合**」⇒ 集合外的帧：**不回 ACK、不投递**。
 * 2. **ACK 超时不再强制断连** ——
 *    共存档下「ACK 等不到」很可能只是**官方 App 抢走了那一轮**（不是我们的链路僵了）
 *    ⇒ ⇒ **只让本次请求失败**（返回 `false`）⇒ **不断连** ⇒ 等下个周期。
 *
 * ⚠ **数据超时 10 s 返 `null`、不断连** —— **两个模式都一样**（不改）。
 *
 * @property client 通用 GATT 客户端（**只搬字节**，本类负责时序）。
 * @property writeSpec 主写特征（**第一个候选**）。
 * @property notifySpec 通知特征（订阅它）。
 * @property deadline 协议级截止时间。
 * @property scope 内部协程作用域（写者 + 通知收集者；**可注入** ⇒ 单测能换虚拟调度器）。
 * @property fallbackWriteSpecs **备选**写特征（按顺序试到成功为止；⚠ 真机上到底哪个可写**待验证**）。
 * @property runMode **运行模式**（独占 / 共存-保守 / 共存-全量；⚠ 默认独占 = 今天的行为）。
 */
class LuckRingLink(
    private val client: BleGattClient,
    private val writeSpec: BleCharacteristicSpec,
    private val notifySpec: BleCharacteristicSpec,
    private val deadline: ProtocolDeadline = ProtocolDeadline.Default,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val fallbackWriteSpecs: List<BleCharacteristicSpec> = emptyList(),
    private val runMode: LuckRingRunMode = LuckRingRunMode.EXCLUSIVE,
) {

    // ------------------------------------------------------------------ 挂起表（①②③）

    /** 等**数据**的挂起点（**按 dataType 索引**；⚠ 与 [pendingAck] **必须分开** ⇒ 见约束 ③）。 */
    private val pendingData = ConcurrentHashMap<LuckRingDataType, CompletableDeferred<ByteArray>>()

    /** 等 **ACK** 的挂起点（**按 dataType 索引**；⚠ 与 [pendingData] **必须分开** ⇒ 见约束 ③）。 */
    private val pendingAck = ConcurrentHashMap<LuckRingDataType, CompletableDeferred<ByteArray>>()

    /** 每个 dataType 一把锁 ⇒ **同一 dataType 同一时刻只允许一条命令在途**（约束 ②）。 */
    private val commandMutexes = ConcurrentHashMap<LuckRingDataType, Mutex>()

    /**
     * **在途请求的 dataType 集合**（= 我们**已经问出去、还在等回包**的那些 dataType）。
     *
     * ⚠ **只在共存档生效**（见类注释「共存档的两条规则」①）：
     * 只有 dataType **在这个集合里**的帧才回 ACK ⇒ ⇒ **绝不 ACK 官方 App 请求的数据**。
     *
     * ⚠ 独占档**也维护**它（只是不据此过滤）⇒ ⇒ 两个档的记账口径完全一致。
     */
    private val inFlightDataTypes: MutableSet<LuckRingDataType> = ConcurrentHashMap.newKeySet()

    // ------------------------------------------------------------------ 写队列（约束 ①）

    /** 单一写队列（**只有写者协程碰它** ⇒ 写天然串行）。 */
    private val writeQueue = Channel<WriteTask>(Channel.UNLIMITED)

    /** 已经试出来的「能写」的特征（**缓存** ⇒ 后续写不用再逐个试）。 */
    private val workingWriteSpec = AtomicReference<BleCharacteristicSpec?>(null)

    // ------------------------------------------------------------------ 推送流

    private val pushedMessages = MutableSharedFlow<LuckRingMessage>(
        replay = 0,
        extraBufferCapacity = PUSHED_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * **设备主动推送的消息**（**没有对应 pending** 时才进这里）。
     *
     * ⚠ 通知流是热流 ⇒ **订阅者要尽早挂上**（会话层在构造时就把 [samples] 接好）。
     */
    val pushed: Flow<LuckRingMessage> get() = pushedMessages.asSharedFlow()

    /** **断链信号**（由传输层透传；重连是上层的事）。 */
    val linkLost: Flow<Unit> get() = client.linkLost()

    /** 重组器（**只有通知收集协程碰它** ⇒ 无并发问题）。 */
    private val reassembler = LuckRingReassembler()

    init {
        // ⚠ 约束 ④：**构造时**就把收集者挂上（早于任何命令 ⇒ 帧不漏）
        scope.launch { collectLoop() }
        // ⚠ 约束 ①：**唯一**的写者协程
        scope.launch { writeLoop() }
    }

    // ------------------------------------------------------------------ 公开 API

    /**
     * **请求设备返回一份数据**（`cmd = REQUEST`，**无载荷**）。
     *
     * ## 时序
     *
     * 1. ⚠ **先注册 pending**（`pendingData[dataType]`）—— **必须在写之前**
     *    ⇒ 否则设备的**即时推送**会被误投到 [pushed] 流（本该是这次请求的回包）；
     * 2. 写一条 `REQUEST` 帧；
     * 3. 等**完整数据帧**（`cmd != ACK`）到达 ⇒ 返回它的**完整载荷**。
     *
     * ⚠ **超时返回 `null` 且不断连**（取不到就等下个周期 ⇒ PRD `F-WEAR-48`）。
     *
     * @param dataType 业务命令号（**回包靠它关联** ⇒ 协议没有 txid）。
     * @param timeoutMs 等数据的超时（毫秒；默认 [DATA_TIMEOUT_MS] = 10 s）。
     * @return 完整载荷；**超时 / 写失败 ⇒ `null`**（⚠ 不抛异常）。
     */
    suspend fun request(
        dataType: LuckRingDataType,
        timeoutMs: Long = DATA_TIMEOUT_MS,
    ): ByteArray? = mutexOf(dataType).withLock {
        val waiter = CompletableDeferred<ByteArray>()
        // ⚠⚠ **必须在写之前注册**（见本方法 KDoc 第 1 条）
        pendingData[dataType] = waiter
        // ⚠ **在途登记也必须在写之前**（共存档据此判断「这个 dataType 是不是我们问的」）
        inFlightDataTypes.add(dataType)
        try {
            val written = enqueueWrite(
                LuckRingFrameCodec.encode(LuckRingCmd.REQUEST, dataType, ByteArray(0)),
            )
            if (!written) {
                Timber.w("wearable.luckring.link 请求写失败（dt=%s）⇒ 返回空", dataType.name)
                return@withLock null
            }
            val payload = deadline.within(timeoutMs, "luckring-req=${dataType.name}") { waiter.await() }
            if (payload == null) {
                // ⚠ **数据超时不抛、不断连**（裁决见类注释「超时策略」）
                Timber.w(
                    "wearable.luckring.link 请求超时（dt=%s，%d ms）⇒ 不断连",
                    dataType.name,
                    timeoutMs,
                )
            }
            payload
        } finally {
            pendingData.remove(dataType)
            inFlightDataTypes.remove(dataType)
        }
    }

    /**
     * **发一条命令并等设备的 ACK**（`cmd = SEND` 等）。
     *
     * ⚠ **同一 dataType 同一时刻只允许一条命令在途**（约束 ②）⇒ 本方法按 dataType 串行。
     *
     * ## ⚠ 超时 = **强制断连**（独占档）／ **只让本次请求失败**（共存档）
     *
     * - **独占档**：ACK 等不到 ⇒ 说明链路已经**僵了**（官方 `CEDevQueue` 同样是 20 s 后断连）
     *   ⇒ ⇒ 主动断链，让上层走重连，而不是继续在一条死链上等；
     * - **共存档**：ACK 等不到很可能只是**官方 App 抢走了那一轮**（不是我们的链路僵了）
     *   ⇒ ⇒ **只让本次请求失败**（返回 `false`）⇒ **不断连** ⇒ 等下个周期。
     *
     * @param cmd 命令类型。
     * @param dataType 业务命令号（**ACK 靠它关联** ⇒ 协议没有 txid）。
     * @param payload 载荷。
     * @param timeoutMs 等 ACK 的超时（毫秒；默认 [ACK_TIMEOUT_MS] = 20 s）。
     * @return `true` = 收到 ACK **且**应答码是 [LuckRingAck.SUCCESS]；否则 `false`。
     */
    suspend fun sendAndAwaitAck(
        cmd: LuckRingCmd,
        dataType: LuckRingDataType,
        payload: ByteArray,
        timeoutMs: Long = ACK_TIMEOUT_MS,
    ): Boolean = mutexOf(dataType).withLock {
        val waiter = CompletableDeferred<ByteArray>()
        pendingAck[dataType] = waiter
        // ⚠ **在途登记也必须在写之前**（共存档据此判断「这个 dataType 是不是我们问的」）
        inFlightDataTypes.add(dataType)
        try {
            val written = enqueueWrite(LuckRingFrameCodec.encode(cmd, dataType, payload))
            if (!written) {
                // ⚠ **写失败 ⇒ 不重试、不断连**（裁决见类注释「超时策略」）
                Timber.w("wearable.luckring.link 命令写失败（dt=%s）⇒ 不重试", dataType.name)
                return@withLock false
            }
            val ack = deadline.within(timeoutMs, "luckring-ack=${dataType.name}") { waiter.await() }
            if (ack == null) {
                if (runMode.isCoexistence) {
                    // ⚠⚠ **共存档 ⇒ 不断连**（很可能是官方 App 抢走了那一轮 ⇒ 不是我们的链路僵了）
                    Timber.w(
                        "wearable.luckring.link ACK 超时（dt=%s，%d ms）⇒ 共存档：只让本次请求失败，不断连",
                        dataType.name,
                        timeoutMs,
                    )
                    return@withLock false
                }
                // ⚠⚠ **独占档 ⇒ 强制断连**（对齐官方 `CEDevQueue` 的 20 s ⇒ 断连）
                Timber.w(
                    "wearable.luckring.link ACK 超时（dt=%s，%d ms）⇒ 强制断连",
                    dataType.name,
                    timeoutMs,
                )
                client.close()
                return@withLock false
            }
            val code = ack.firstOrNull()?.toInt()?.and(0xFF)
            if (code != LuckRingAck.SUCCESS) {
                Timber.w("wearable.luckring.link 应答码不是成功（dt=%s，code=%s）", dataType.name, code)
                return@withLock false
            }
            true
        } finally {
            pendingAck.remove(dataType)
            inFlightDataTypes.remove(dataType)
        }
    }

    /**
     * **发一条命令**（**不等应答**）。
     *
     * ⚠ 仍然按 dataType 串行（约束 ②：同一 dataType 同一时刻只允许一条命令在途）。
     *
     * @param cmd 命令类型。
     * @param dataType 业务命令号。
     * @param payload 载荷。
     * @return 写成功 ⇒ `true`；**写失败 ⇒ `false`**（⚠ 不重试、不断连）。
     */
    suspend fun send(
        cmd: LuckRingCmd,
        dataType: LuckRingDataType,
        payload: ByteArray,
    ): Boolean = mutexOf(dataType).withLock {
        enqueueWrite(LuckRingFrameCodec.encode(cmd, dataType, payload))
    }

    /** **关闭链路**（关掉传输层 + 停掉内部协程；**可重复调用**）。 */
    fun close() {
        scope.cancel()
        client.close()
    }

    // ------------------------------------------------------------------ 内部：收帧

    /** 通知收集循环（⚠ 唯一的收帧入口 ⇒ 重组器天然无并发问题）。 */
    private suspend fun collectLoop() {
        try {
            client.notifications(notifySpec).collect { frame -> onFrame(frame) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Timber.w(e, "wearable.luckring.link 通知流异常结束")
        }
    }

    /** 喂一帧给重组器；重组完整 ⇒ 分流到「ACK / 数据 / 推送」。 */
    private suspend fun onFrame(frame: ByteArray) {
        when (val outcome = reassembler.accept(frame)) {
            LuckRingReassembly.Pending -> Unit
            is LuckRingReassembly.Failed -> {
                // ⚠ **跳号 ⇒ 丢掉整条消息**（不抛异常 ⇒ 链路继续活着）
                Timber.w("wearable.luckring.link 重组失败：%s", outcome.reason.name)
            }
            is LuckRingReassembly.Complete -> onMessage(outcome.message)
        }
    }

    /**
     * **一条完整消息的分流**（约束 ③ 的落点）。
     *
     * - `cmd = ACK` ⇒ 完成 `pendingAck[dataType]`；
     * - 其余 ⇒ 完成 `pendingData[dataType]`；
     * - **没有对应 pending** ⇒ 投递到 [pushed] 流（设备主动推送）。
     *
     * ## ⚠⚠ 共存档的额外一道闸（**只 ACK 自己请求过的 dataType**）
     *
     * ⚠ **判定必须在「唤醒等待者」之前** —— 唤醒之后请求协程可能立刻把 dataType
     * 从在途集合里摘掉 ⇒ ⇒ 那样就会漏回 ACK（设备那一轮永远收不到结束信号）。
     */
    private suspend fun onMessage(message: LuckRingMessage) {
        val dataType = message.dataType
        if (message.cmd == LuckRingCmd.ACK) {
            val waiter = dataType?.let { pendingAck.remove(it) }
            if (waiter != null) {
                waiter.complete(message.payload)
            } else {
                pushedMessages.tryEmit(message)
            }
            return
        }
        if (runMode.isCoexistence) {
            // ⚠⚠ **共存档**：只处理「自己请求过、还在等」的 dataType
            val mine = dataType != null && inFlightDataTypes.contains(dataType)
            if (!mine) {
                // ⚠⚠ **不回 ACK、不投递** ——
                //   回 ACK 会**终止官方 App 那一轮传输**（官方 App 可能把半截数据当完整结果落库）；
                //   投递则会把**官方 App 的数据当成我们的**（⇒ 编数据）。
                Timber.d(
                    "wearable.luckring.link 共存档：收到非在途 dataType=%s 的帧 ⇒ 疑似别人的传输，已忽略（不回 ACK、不投递）",
                    dataType?.name ?: "未知",
                )
                return
            }
        }
        val waiter = dataType?.let { pendingData.remove(it) }
        if (waiter != null) {
            waiter.complete(message.payload)
        } else {
            pushedMessages.tryEmit(message)
        }
        // ⚠⚠ **协议要求：设备把一帧推完后，App 必须回 ACK**
        //   （cmd = 4 + 同 dataType + payload[0] = 1）⇒ **立刻投进写队列**
        //   ⇒ ⚠ **不阻塞采集协程**（投队列即可 ⇒ 写者协程自己发）。
        enqueueAutoAck(dataType)
    }

    /** **自动回 ACK**（`cmd = 4` + 同 dataType + `payload[0] = 1`）⇒ 投进写队列。 */
    private fun enqueueAutoAck(dataType: LuckRingDataType?) {
        if (dataType == null) return
        val frames = LuckRingFrameCodec.encodeAck(dataType, LuckRingAck.SUCCESS)
        writeQueue.trySend(WriteTask(frames = frames, result = null))
    }

    // ------------------------------------------------------------------ 内部：写

    /** **唯一**的写者协程（约束 ①：写天然串行）。 */
    private suspend fun writeLoop() {
        for (task in writeQueue) {
            val ok = try {
                writeFrames(task.frames)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "wearable.luckring.link 写异常")
                false
            }
            task.result?.complete(ok)
        }
    }

    /** 把一条命令的若干帧写出去；**写特征按顺序试到成功为止**。 */
    private suspend fun writeFrames(frames: List<ByteArray>): Boolean {
        if (frames.isEmpty()) return true
        val candidates = LinkedHashSet<BleCharacteristicSpec>()
        workingWriteSpec.get()?.let { candidates.add(it) }
        candidates.add(writeSpec)
        candidates.addAll(fallbackWriteSpecs)
        for (spec in candidates) {
            if (!client.write(spec, frames[0])) continue
            // ⚠ 第一个帧写通了 ⇒ 这个特征「能用」⇒ 缓存（后续写不用再逐个试）
            workingWriteSpec.set(spec)
            for (index in 1 until frames.size) {
                if (!client.write(spec, frames[index])) {
                    Timber.w("wearable.luckring.link 第 %d 帧写失败", index + 1)
                    return false
                }
            }
            return true
        }
        return false
    }

    /** 投一条写任务进队列并等结果（⚠ 写超时按「写失败」处理 ⇒ 返回 `false`）。 */
    private suspend fun enqueueWrite(frames: List<ByteArray>): Boolean {
        val result = CompletableDeferred<Boolean>()
        writeQueue.send(WriteTask(frames = frames, result = result))
        return deadline.within(WRITE_TIMEOUT_MS, "luckring-write") { result.await() } ?: false
    }

    /** 该 dataType 的**单飞锁**（约束 ②）。 */
    private fun mutexOf(dataType: LuckRingDataType): Mutex =
        commandMutexes.getOrPut(dataType) { Mutex() }

    /** 一条写任务（[result] 为 `null` = **不关心结果** ⇒ 自动 ACK 用）。 */
    private data class WriteTask(
        val frames: List<ByteArray>,
        val result: CompletableDeferred<Boolean>?,
    )

    companion object {

        /** **等数据的超时**（毫秒）= **10 s** ⇒ 超时返回 `null`、**不断连**。 */
        const val DATA_TIMEOUT_MS: Long = 10_000L

        /** **等 ACK 的超时**（毫秒）= **20 s** ⇒ 超时**强制断连**（对齐官方 `CEDevQueue`）。 */
        const val ACK_TIMEOUT_MS: Long = 20_000L

        /** **单次写的超时**（毫秒）—— 写挂住 ⇒ 按「写失败」处理（不重试、不断连）。 */
        const val WRITE_TIMEOUT_MS: Long = 5_000L

        /** 推送流的缓冲条数（设备 1 Hz 推送 ⇒ 64 条足够）。 */
        const val PUSHED_BUFFER_CAPACITY: Int = 64
    }
}
