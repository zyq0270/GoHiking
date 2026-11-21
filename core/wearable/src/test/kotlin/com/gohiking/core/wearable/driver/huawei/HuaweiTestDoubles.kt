package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * **华为驱动的共享测试替身**（同包共用 ⇒ **别复制第二份**）。
 *
 * ## 这里放什么
 *
 * | 替身 | 谁在用 |
 * |---|---|
 * | [VirtualHuaweiDeadline] | 既有「虚拟时钟」测试（`HuaweiAssociationTailSequentialTest` 等） |
 * | [HuaweiFakeMinuteChannel] | 取数 / 刷新 / 帧独占 的测试 |
 * | [huaweiTestSession] | 构造一个能用的 [HuaweiSession] |
 *
 * ## ⚠ 为什么 `VirtualHuaweiDeadline` 要提到这里
 *
 * `runTest` 的 `TestDispatcher` **实现了 `Delay`** ⇒ `withTimeoutOrNull` 用的是
 * **虚拟时钟** ⇒ 既有那条「表一条都不回时整串耗时不超上限」的断言**断言的就是虚拟时间**
 * ⇒ **不能**把它改成真实时间 ⇒ 于是给它注入一个同样走**虚拟时钟**的实现。
 *
 * ⚠ **生产路径绝不用它** —— 真实设备上恰恰是「虚拟时钟」这件事不成立
 * （真机跑的是 `HuaweiDeadline.Default` ⇒ 自带定时线程）。
 */
internal class VirtualHuaweiDeadline : HuaweiDeadline {

    override suspend fun <T> within(
        timeoutMs: Long,
        label: String,
        block: suspend () -> T,
    ): T? = withTimeoutOrNull(timeoutMs) { block() }
}

/**
 * **假通道**：模拟华为表的分钟块（`0x070A` 查块数 → `0x070B` 按块取）。
 *
 * ## 它记了什么（断言用）
 *
 * | 字段 | 含义 |
 * |---|---|
 * | [requestedBlocks] | 表侧收到的**块号请求**（按顺序）⇒ 断言「只取新块」 |
 * | [peekedFrames] | 被「**看一眼**」取走的帧（**样本流**走的路） |
 * | [readFrames] | 被「**阻塞读**」取走的帧（**取数**走的路） |
 * | [maxConcurrentCommands] | **同时在飞的命令数**的峰值 ⇒ 断言「同一时刻只有一轮」 |
 *
 * ## ⚠ 为什么要区分「看一眼」与「阻塞读」
 *
 * 帧独占的**实现**就是这两条路的区别：样本流走「看一眼」（[HuaweiPeekableChannel]），
 * 取数走「阻塞读」⇒ ⇒ 测试能断言「**回包是被取数那条路拿走的**」。
 */
internal class HuaweiFakeMinuteChannel(
    /** 表侧当前有多少块（**绝对块号** = `0..blockCount-1`；块号越大越新）。 */
    var blockCount: Int,
    /** 块 0 的起始 unix 秒。 */
    private val baseStartSeconds: Long = BASE_START_SECONDS,
    /** 每块覆盖多少秒（真机实测 = 48 分钟）。 */
    private val secondsPerBlock: Long = SECONDS_PER_BLOCK,
    /** 每块几条分钟记录（真机 = 48 条；这里默认 1 条 ⇒ 断言好数）。 */
    private val minutesPerBlock: Int = 1,
    /** 表侧**一条都不回**（模拟表息屏）。 */
    val silent: Boolean = false,
    /** 表侧回包的**延迟**（毫秒）⇒ 用来制造「两轮并发」的窗口。 */
    private val responseDelayMs: Long = 0,
    /**
     * **取数那条路取帧前的拖延**（毫秒）。
     *
     * ⚠⚠ **这是「抢帧」能发生的窗口**：回包**已经在队列里**，而取数**还没来取**
     *   ⇒ 样本流若能碰到队列，就会**把回包领走**（⇒ 取数永远等不到）。
     *   ⇒ 取数**持有独占锁**时，样本流**碰不到队列** ⇒ 这个窗口是安全的。
     */
    private val readDelayMs: Long = 0,
    /** 预先塞进队列的**噪声帧**（表侧主动推送；**不是**任何命令的回包）。 */
    private val noiseFrames: List<HuaweiFrame> = emptyList(),
    /**
     * **每个分钟条目的原始字节**（**按块内偏移顺序**；⚠ 审查修复：STD-2-04 / SPC-2-01 ——
     * 累加口径的测试需要「步数 / 距离 / 卡路里」的**增量**字节）。
     *
     * ⚠ **空 ⇒ 全部用 [MINUTE_RAW]**（既有行为不变）。
     */
    private val minuteRaws: List<ByteArray> = emptyList(),
) : HuaweiChannel, HuaweiPeekableChannel {

    /** 表侧收到的**块号请求**（按顺序）。 */
    val requestedBlocks: MutableList<Int> = mutableListOf()

    /** 被「看一眼」取走的帧（**样本流**走的路）。 */
    val peekedFrames: MutableList<HuaweiFrame> = mutableListOf()

    /** 被「阻塞读」取走的帧（**取数**走的路）。 */
    val readFrames: MutableList<HuaweiFrame> = mutableListOf()

    /** **同时在飞的命令数**的峰值（⇒ 断言「同一时刻只有一轮命令在飞」）。 */
    var maxConcurrentCommands: Int = 0
        private set

    /** 还没等到回包的命令数。 */
    private var inFlight: Int = 0

    /**
     * 表侧的帧队列（**取数走 `receive()`、样本流走 `tryReceive()`** ⇒ 两条路会抢）。
     *
     * ⚠ **必须是「可挂起的队列」**（不是「空了就抛异常」的栈）——
     *   否则取数那条路**永远等不到**（回包早就在队列里）⇒ 抢帧这件事就测不出来。
     */
    private val frames = Channel<HuaweiFrame>(Channel.UNLIMITED)

    init {
        noiseFrames.forEach { frames.trySend(it) }
    }

    override suspend fun writeFrame(frame: HuaweiFrame) {
        when (frame.command) {
            HuaweiBusinessCommand.COMMAND_MINUTE_COUNT -> {
                inFlight++
                trackConcurrency()
                if (silent) return
                // ⚠ **回包延迟** ⇒ 命令在这段时间里**就是在飞的**
                delay(responseDelayMs)
                frames.trySend(countFrame(frame.command, blockCount))
            }
            HuaweiBusinessCommand.COMMAND_MINUTE_BLOCK -> {
                val index = blockIndexOf(frame)
                requestedBlocks += index
                if (silent) return
                inFlight++
                trackConcurrency()
                delay(responseDelayMs)
                frames.trySend(
                    blockFrame(
                        frame.command,
                        index,
                        baseStartSeconds + index * secondsPerBlock,
                    ),
                )
            }
            else -> error("意外的命令字：%04x".format(frame.command))
        }
    }

    /** 取数那条路（**阻塞读** ⇒ 没有帧就**挂起等**）。 */
    override suspend fun readFrame(): HuaweiFrame {
        // ⚠⚠ **回包已在队列里、但取数还没来取**的窗口（⇒ 没有独占锁时会被样本流抢走）
        delay(readDelayMs)
        val frame = try {
            frames.receive()
        } catch (e: ClosedReceiveChannelException) {
            throw IOException("通道已关闭", e)
        }
        readFrames += frame
        settle(frame)
        return frame
    }

    /** 样本流那条路（**看一眼** ⇒ 没有就 null ⇒ **不占着锁去等**）。 */
    override suspend fun tryReadFrame(): HuaweiFrame? {
        val frame = frames.tryReceive().getOrNull() ?: return null
        peekedFrames += frame
        settle(frame)
        return frame
    }

    override fun close() {
        frames.close()
    }

    /** 回包被取走 ⇒ 那条命令不再「在飞」。 */
    private fun settle(frame: HuaweiFrame) {
        if (frame.command == HuaweiBusinessCommand.COMMAND_MINUTE_COUNT ||
            frame.command == HuaweiBusinessCommand.COMMAND_MINUTE_BLOCK
        ) {
            inFlight--
        }
    }

    private fun trackConcurrency() {
        if (inFlight > maxConcurrentCommands) maxConcurrentCommands = inFlight
    }

    /** 解开本会话发出的一帧 ⇒ 取出**块号**。 */
    private fun blockIndexOf(frame: HuaweiFrame): Int {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)
        val envelope = tlvs?.let { HuaweiEncryptedEnvelopeCodec.of(it) }
        checkNotNull(envelope) { "发出的帧不是加密信封" }
        val outcome = HuaweiDataChannel.decrypt(envelope, DATA_KEY, SESSION_KEY)
        check(outcome is HuaweiDecryptOutcome.Decrypted) { "解不开：$outcome" }
        val plainTlvs = HuaweiTlvCodec.parse((outcome as HuaweiDecryptOutcome.Decrypted).plain)
        val container = plainTlvs?.let { HuaweiTlvCodec.find(it, 0x81) }
        val inner = container?.value?.let { HuaweiTlvCodec.parse(it) }
        val index = inner?.let { HuaweiTlvCodec.find(it, 0x02) }?.asUInt()?.toInt()
        return checkNotNull(index) { "取不到块号" }
    }

    /** `0x070A` 的响应：`81 { 02 = 块数 }`。 */
    private fun countFrame(command: Int, count: Int): HuaweiFrame = HuaweiFrame(
        command = command,
        payload = commandBytes(command) + HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(
                    0x81,
                    HuaweiTlvCodec.build(listOf(HuaweiTlv(0x02, uint16(count)))),
                ),
            ),
        ),
        control = HuaweiFrameControl.SINGLE,
    )

    /** `0x070B` 的响应：`81 { 0d = 块号, 03 = 块起始秒, 84 × N }`。 */
    private fun blockFrame(command: Int, index: Int, startSeconds: Long): HuaweiFrame {
        val minutes = (0 until minutesPerBlock).map { offset ->
            HuaweiTlv(
                0x84,
                HuaweiTlvCodec.build(
                    listOf(
                        HuaweiTlv(0x05, byteArrayOf(offset.toByte())),
                        // ⚠ 审查修复：STD-2-04 —— 每个分钟可以给**不同的**原始字节
                        //   （累加口径的测试需要「步数 / 距离 / 卡路里」的增量）
                        HuaweiTlv(0x06, minuteRaws.getOrElse(offset) { MINUTE_RAW }),
                    ),
                ),
            )
        }
        val inner = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x0D, uint16(index)),
                HuaweiTlv(0x03, uint32(startSeconds)),
            ) + minutes,
        )
        return HuaweiFrame(
            command = command,
            payload = commandBytes(command) +
                HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, inner))),
            control = HuaweiFrameControl.SINGLE,
        )
    }

    companion object {
        /** 块 0 的起始 unix 秒（**只是基准**）。 */
        const val BASE_START_SECONDS: Long = 1_700_000_000L

        /** 每块覆盖的秒数（真机实测 = 48 分钟）。 */
        const val SECONDS_PER_BLOCK: Long = 48 * 60L

        /**
         * **一分钟的原始字节**：`mask1 = 0xC0`（0x40 = 有心率、0x80 = 后面跟着 mask2）、
         * `mask2 = 0x01`（血氧）⇒ 心率 70 bpm、血氧 98 %。
         */
        val MINUTE_RAW: ByteArray = byteArrayOf(
            0xC0.toByte(),
            0x01,
            70,
            98,
        )

        val DATA_KEY: ByteArray = ByteArray(32) { it.toByte() }
        val SESSION_KEY: ByteArray = ByteArray(32) { (it + 1).toByte() }
    }
}

/**
 * **占住全局那根定时线程**（`kotlinx.coroutines.DefaultExecutor`）。
 *
 * ## ⚠⚠ 为什么用反射
 *
 * kotlinx-coroutines **1.9.0** 里 `DefaultExecutor` 是 **internal**（编译期不可见）
 * ⇒ 只能反射拿（测试里可接受；生产代码**绝不**碰它）。
 *
 * ## ⚠⚠ 为什么被测代码必须在 `Dispatchers.IO` 里跑
 *
 * 实测：IO 上下文里 `withTimeoutOrNull(300)` 被拖到 **5 s**（定时任务挂在全局那根
 * 线程上）；`Dispatchers.Default` **不受影响**（它有自己的延时后端）⇒ 真机走的是
 * IO ⇒ 测试也必须走 IO ⇒ 才复现得出「超时失效」。
 *
 * @param gate 放行闸门（**测试结束前一定要 `countDown()`** ⇒ 否则同 JVM 的其它测试全被拖慢）。
 * @param entered 「那根线程真的开始阻塞了」的信号。
 * @param holdMs 那根线程被占住多久（毫秒）。
 */
@OptIn(InternalCoroutinesApi::class)
internal fun occupyGlobalTimerThread(
    gate: CountDownLatch,
    entered: CompletableDeferred<Unit>,
    holdMs: Long = 5_000,
) {
    val clazz = Class.forName("kotlinx.coroutines.DefaultExecutor")
    val instance = clazz.getField("INSTANCE").get(null)
    val enqueue = clazz.getMethod("enqueue", Runnable::class.java)
    // ⚠ 只有**第一个**真正跑起来的任务会占住线程（重投的那些直接返回）
    val blocker = AtomicBoolean(false)
    val task = Runnable {
        if (blocker.compareAndSet(false, true)) {
            entered.complete(Unit)
            try {
                gate.await(holdMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }
    // ⚠ 队列的「唤醒」有竞态（线程可能正卡在 park 的边界）⇒ 最多重投 20 次
    repeat(20) {
        enqueue.invoke(instance, task)
        if (entered.isCompleted) return
        Thread.sleep(100)
    }
}

/**
 * **构造一个能用的 [HuaweiSession]**（测试共用）。
 *
 * ⚠ 密钥必须与 [HuaweiFakeMinuteChannel] 的**同一份** ⇒ 假通道才解得开发出的命令。
 */
internal fun huaweiTestSession(
    channel: HuaweiChannel,
    deadline: HuaweiDeadline = HuaweiDeadline.Default,
    nowNs: () -> Long = System::nanoTime,
    refreshResponseTimeoutMs: Long = HuaweiSession.FETCH_RESPONSE_TIMEOUT_MS,
    refreshTotalBudgetMs: Long = HuaweiSession.REFRESH_TOTAL_BUDGET_MS,
    fileOutputDir: File? = null,
    /**
     * ⭐ **「文件名命令」（`0x0A01`）要不要发**（**默认 = 关** = 官方睡眠路径）。
     *
     * ⚠ **可注入** ⇒ 单测能断言两条流程（关 / 开）。
     */
    fileNameCommandEnabled: Boolean = HuaweiFileTransfer.FILE_NAME_COMMAND_ENABLED_DEFAULT,
): HuaweiSession = HuaweiSession(
    device = HealthDevice(
        deviceId = "huawei-1",
        vendorId = null,
        modelName = "HUAWEI WATCH GT 3 Pro",
        identity = null,
        firmwareVersion = null,
        capabilities = emptySet(),
        connection = DeviceConnectionState.READY,
    ),
    channel = channel,
    keys = HuaweiSessionKeys(
        key = ByteArray(32),
        psk = ByteArray(32),
        token = ByteArray(32),
        clientToken = ByteArray(32),
        clientTokenCandidates = listOf(ByteArray(32)),
        sessionKey = HuaweiFakeMinuteChannel.SESSION_KEY,
        dataKey = HuaweiFakeMinuteChannel.DATA_KEY,
        messageOrder = HuaweiMessageOrder.PEER_SELF,
    ),
    deadline = deadline,
    nowNs = nowNs,
    refreshResponseTimeoutMs = refreshResponseTimeoutMs,
    refreshTotalBudgetMs = refreshTotalBudgetMs,
    fileOutputDir = fileOutputDir,
    fileNameCommandEnabled = fileNameCommandEnabled,
)
