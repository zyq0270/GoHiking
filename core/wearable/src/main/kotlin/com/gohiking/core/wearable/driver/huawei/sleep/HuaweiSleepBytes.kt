package com.gohiking.core.wearable.driver.huawei.sleep

/**
 * **睡眠原始文件的字节读取helper**（**小端**）。
 *
 * ## ⚠⚠ **小端是硬约束**（不是「习惯」）
 *
 * 【实证】官方 `libDetailSleepJni.so` 的解析器对 `sleep_state.bin` / `sleep_data.bin`
 * 里的 32 位时间戳是按**小端**读的（`memcpy(&m_startTime, content+off, 4)` 落到 x86/ARM
 * 小端机上就是 LE）⇒ 取证报告 `SLEEP-FORMAT.md` §6.1 / §6.2 的判据第 2 条明确写着
 * 「第 0/4 字节按 **u32 LE** 解出的是 ≈1.7e9」。
 *
 * ⇒ ⇒ 这里**只提供小端读法**（不提供大端读法）⇒
 * ⇒ **单测里用哨兵值 `0x01020304` 钉死字节序**（读成大端 ⇒ 测试必失败）。
 *
 * ⚠ 本文件**内部可见**（`internal`）⇒ 只给本包用 ⇒ 不扩散成公共 API。
 */

/**
 * 读 **4 字节小端无符号整数**（返回 `Long`；u32 全域 `0..4294967295` 都能装下）。
 *
 * @param bytes 源字节。
 * @param offset 偏移（**调用方保证越界检查**）。
 * @return 无符号值。
 */
internal fun readUInt32LittleEndian(bytes: ByteArray, offset: Int): Long =
    (bytes[offset].toLong() and 0xFF) or
        ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
        ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
        ((bytes[offset + 3].toLong() and 0xFF) shl 24)

/**
 * 读 **2 字节小端无符号整数**。
 *
 * @param bytes 源字节。
 * @param offset 偏移（**调用方保证越界检查**）。
 * @return 无符号值（`0..65535`）。
 */
internal fun readUInt16LittleEndian(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
