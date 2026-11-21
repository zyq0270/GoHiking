package com.gohiking.core.wearable.driver.jring

import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicReference

/**
 * 会话链路：把 [RingTransport] 与「请求 / 应答」的时序语义缝在一起。
 *
 * 职责：
 * - 记住**最近一次写出去的帧** ⇒ 能区分「ACK 原样回显」与「业务数据」（教训 3）；
 * - 串行化请求（BLE 写入是串行的，并发操作会被系统限流）。
 *
 * @property deadline **协议级截止时间**（PRD `F-WEAR-50` ②③④⑤：自有守护定时线程 +
 *   墙钟预算自检 + 自证日志 + 可注入）—— ⚠ **不得**用协程 `withTimeout` 表达「最多等多久」。
 */
internal class JringHealthLink(
    private val transport: RingTransport,
    private val deadline: ProtocolDeadline = ProtocolDeadline.Default,
) {

    private val lastWritten = AtomicReference<ByteArray?>(null)
    private val requestMutex = Mutex()

    /** 设备 → 手机的帧流（热流）。 */
    val frames: Flow<ByteArray> get() = transport.incoming()

    /** 断链信号（透传传输层；重连由 `:core:data` 编排）。 */
    val linkLost: Flow<Unit> get() = transport.linkLost()

    /** 该帧是不是「最近一次写命令的原样回显」（= ACK）。 */
    fun isAckEcho(frame: ByteArray): Boolean =
        RingFrameCodec.isAckEcho(frame, lastWritten.get())

    /**
     * 发命令并等回包（**跳过 ACK 回显**）。
     *
     * @param expectCode 期望的回包码。
     * @return 超时或写失败 ⇒ null。
     */
    suspend fun request(
        command: RingCommand,
        expectCode: Int,
        timeoutMs: Long = RESPONSE_TIMEOUT_MS,
    ): ByteArray? = requestMutex.withLock {
        val frame = RingFrameCodec.encode(command)
        // 审查修复：STD-3-03 / SPC-3-02 协议级截止时间改用自有守护定时线程（不用 withTimeout）
        deadline.within(timeoutMs, "jring-cmd=" + command.code.wire()) {
            coroutineScope {
                // 先订阅再写：热流没有 replay ⇒ 晚订阅会丢帧
                val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                    frames.first { candidate ->
                        !RingFrameCodec.isAckEcho(candidate, frame) &&
                            (candidate[0].toInt() and 0xFF) == expectCode
                    }
                }
                lastWritten.set(frame)
                if (transport.write(frame)) {
                    waiter.await()
                } else {
                    waiter.cancel()
                    null
                }
            }
        }
    }

    /**
     * 发命令并等 **ACK 回显**（设备对每条写命令原样回显同字节）。
     *
     * @return 超时或写失败 ⇒ false。
     */
    suspend fun awaitAck(
        command: RingCommand,
        timeoutMs: Long = RESPONSE_TIMEOUT_MS,
    ): Boolean = requestMutex.withLock {
        val frame = RingFrameCodec.encode(command)
        // 审查修复：STD-3-03 / SPC-3-02 协议级截止时间改用自有守护定时线程（不用 withTimeout）
        deadline.within(timeoutMs, "jring-ack=" + command.code.wire()) {
            coroutineScope {
                val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                    frames.first { candidate -> RingFrameCodec.isAckEcho(candidate, frame) }
                }
                lastWritten.set(frame)
                if (transport.write(frame)) {
                    waiter.await()
                    true
                } else {
                    waiter.cancel()
                    false
                }
            }
        } ?: false
    }

    /** 关闭底层连接。 */
    fun close() {
        transport.disconnect()
    }

    companion object {
        /** 应答等待超时（毫秒）。 */
        const val RESPONSE_TIMEOUT_MS: Long = 3_000L
    }
}
