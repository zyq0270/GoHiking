package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.driver.rfcomm.RfcommTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.IOException

/**
 * 把 [RfcommTransport]（**字节流**）适配成 [HuaweiChannel]（**整帧**）。
 *
 * - **读**：[HuaweiFrameReader] 把字节流拆成 5A 帧（**帧可能跨多次读到达** —— RFCOMM
 *   不保证包边界 ⇒ 拆帧缓冲在**这一层**，不放传输层）；
 * - **写**：直接用 [HuaweiFrameCodec] 编码成 5A 帧字节。
 *
 * ⚠ **必须有一个常驻的收集协程**：`RfcommTransport.incoming()` 是 `replay = 0` 的热流 ⇒
 * 「按需 `first()`」会**丢掉两次订阅之间到达的字节** ⇒ 这里在 [init] 里起一个收集协程，
 * 把拆好的帧放进无界队列，`readFrame()` 从队列取。
 */
class HuaweiRfcommChannel(
    private val transport: RfcommTransport,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : HuaweiChannel, HuaweiPeekableChannel {

    private val reader = HuaweiFrameReader()
    private val frames = Channel<HuaweiFrame>(Channel.UNLIMITED)
    private val collector: Job

    /**
     * **分片重组器**（control 1=首片 / 2=中片 / 3=末片 → 一个逻辑帧）。
     *
     * ⚠⚠ **为什么这里必须有它**（2026-11-19，文件传输那一轮补的）：
     *
     * - 5A 帧的 `length` 字段只有 2 字节 ⇒ **大载荷会被表侧切片**；
     * - ⚠ **分片帧的 payload 首字节是「片序号」，不是命令字** ⇒ 不重组的话
     *   协议层会把片序号当成命令字 ⇒ **解不开密文 ⇒ 整帧被丢**（静默失败）。
     * - ⇒ **文件数据块（`0x0A05`）动辄几 KB** ⇒ 必须重组才拿得到。
     *
     * ⚠ **单包帧的行为完全不变**（`accept` 对 `SINGLE` 原样返回）⇒
     * ⇒ 握手 / 取数那条路**零影响**。
     */
    private val reassembler = HuaweiFrameReassembler()

    init {
        collector = scope.launch {
            try {
                transport.incoming().collect { bytes ->
                    for (raw in reader.push(bytes)) {
                        val frame = HuaweiFrameCodec.decode(raw)
                        if (frame != null) {
                            // ⚠ **分片重组**（单包帧原样通过 ⇒ 行为不变）
                            val logical = reassembler.accept(frame)
                            if (logical == null) {
                                // ⚠ 还在攒分片 ⇒ 这一片**不上交**（等末片）
                                continue
                            }
                            // ⚠ 记下**收到的原始帧** —— 协议层出问题时（比如响应结构与预期不符），
                            //   没有原始字节就只能猜；这一行是握手排查的最后依据。
                            Timber.w(
                                "wearable.huawei.raw cmd=%04x ctl=%d len=%d %s",
                                logical.command,
                                logical.control.value,
                                logical.payload.size,
                                logical.payload.toHex().take(1800),
                            )
                            frames.send(logical)
                        } else {
                            // ⚠ CRC / 长度不过 ⇒ 整帧丢弃（不把坏帧交给上层）
                            Timber.w("wearable.huawei.frame crc-bad len=%d %s", raw.size, raw.toHex().take(200))
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "wearable.huawei.fail 通道读取结束")
            } finally {
                frames.close()
            }
        }
    }

    /**
     * 读一帧（**挂起直到有帧到达**）。
     *
     * @throws IOException 通道已关闭（链路结束）。
     */
    override suspend fun readFrame(): HuaweiFrame = try {
        frames.receive()
    } catch (e: kotlinx.coroutines.channels.ClosedReceiveChannelException) {
        throw IOException("RFCOMM 通道已关闭", e)
    }

    /** 写一帧（编码成 5A 帧字节后交给传输层）。 */
    override suspend fun writeFrame(frame: HuaweiFrame) {
        transport.write(HuaweiFrameCodec.encodeRaw(frame.payload, frame.control))
    }

    /**
     * **不阻塞地看一眼有没有帧**（[HuaweiPeekableChannel]）。
     *
     * ⚠ **绝不挂起** —— 样本流靠它「看一眼 ⇒ 没有就歇一会儿」⇒
     *   **不会拿着取数的独占锁去等一个永远不来的帧**（表息屏时能等几分钟！）。
     *
     * ⚠⚠ **通道已关闭 ⇒ 抛 [IOException]**（**不是**返回 null）——
     *   「没有帧」与「通道没了」必须分得开：前者要**继续等**，后者要**结束样本流**。
     */
    override suspend fun tryReadFrame(): HuaweiFrame? {
        val result = frames.tryReceive()
        if (result.isSuccess) return result.getOrNull()
        if (result.isClosed) throw IOException("RFCOMM 通道已关闭")
        return null
    }

    /** 关闭（**幂等**、不抛异常）。 */
    override fun close() {
        collector.cancel()
        frames.close()
        transport.close()
    }
}
