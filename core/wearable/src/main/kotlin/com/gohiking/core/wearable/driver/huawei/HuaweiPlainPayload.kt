package com.gohiking.core.wearable.driver.huawei

/**
 * **明文载荷的结构分析**（**只诊断，不解释语义** —— 这一轮的目标是**拿到真实字节**）。
 *
 * ## ⚠ 一切都是**假设**
 *
 * 解密成功后，明文**不是** 5A 帧 ⇒ 它是**业务载荷**；但载荷的真实结构**尚未确证**
 * ⇒ 这里**只做「形状分析」**并把结论**明确标注成假设**：
 *
 * - **假设 A**：明文前 2 字节 = 命令字（`serviceId << 8 | commandId`）；
 * - **假设 B**：去掉前 2 字节后的剩余 = 载荷；
 * - **假设 C**：载荷可能是一串 **TLV**（华为的加密容器解出来按规格是「明文 TLV」）。
 *
 * ⇒ **不写死任何解析规则、不产出样本**（PRD 红线：数据不编造）。
 * ⇒ 下一轮拿真机日志里的字节反推真实结构后，再在 [HuaweiHealthCommands] 里登记解析器。
 *
 * ## ⚠ 两类明文的**来源不同** ⇒ 构造方式也不同
 *
 * | 来源 | 构造 | 内层命令字 |
 * |---|---|---|
 * | **加密帧解出来的明文** | [of] | **有**（假设 A：前 2 字节） |
 * | **明文帧的载荷**（命令字已被帧层剥掉） | [ofTlv] | **无**（命令字 = 帧头那个） |
 */
data class HuaweiPlainPayload(
    /** 原始明文字节（**逐字节**）。 */
    val raw: ByteArray,
    /**
     * **假设 A**：前 2 字节按 `serviceId << 8 | commandId` 解读的命令字；
     * 明文不足 2 字节、或**来源是明文帧** ⇒ `null`。
     */
    val commandWord: Int?,
    /** **假设 B**：去掉前 2 字节后的剩余部分（= 载荷）。 */
    val body: ByteArray,
    /**
     * **假设 C**：整个明文按 **TLV** 解析成功时的 tag 列表（`null` = 解析不了）。
     *
     * ⚠ **只是诊断**（说明「像不像 TLV」），**不解释任何 tag 的含义**。
     */
    val wholeTags: List<Int>?,
    /** **假设 C**：载荷部分按 **TLV** 解析成功时的 tag 列表（`null` = 解析不了）。 */
    val bodyTags: List<Int>?,
) {
    /**
     * **假设 A 的可信度**：内层命令字的**服务号**是否落在**真机上观察到的服务号**里。
     *
     * ⚠ **只是诊断信号**（帮助下一轮判断「前 2 字节是不是命令字」），**不参与解析**。
     */
    val commandWordPlausible: Boolean
        get() = commandWord != null &&
            ((commandWord shr 8) and 0xFF) in HuaweiPlainPayload.OBSERVED_SERVICE_IDS

    /** 明文的十六进制（小写）。 */
    fun hex(): String = raw.toHex()

    /**
     * 明文的**可打印字符**（不可打印字节记成 `.`）—— 供日志快速肉眼判断。
     *
     * ⚠ **截断**（默认 48 字符）⇒ 不刷屏。
     */
    fun printableText(limit: Int = 48): String {
        val text = buildString {
            for (byte in raw) {
                val value = byte.toInt() and 0xFF
                append(if (value in 0x20..0x7E) value.toChar() else '.')
            }
        }
        return if (text.length <= limit) text else text.take(limit) + "…"
    }

    /**
     * 日志用的**结构摘要**（**每项都标了是不是假设**）。
     *
     * 例：`plainLen=11 inner=1f01 plausible=1 bodyLen=9 tlvWhole=- tlvBody=-`
     */
    fun describe(): String = buildString {
        append("plainLen=").append(raw.size)
        append(" inner=").append(commandWord?.let { "%04x".format(it) } ?: "-")
        append(" plausible=").append(if (commandWord == null) "-" else if (commandWordPlausible) "1" else "0")
        append(" bodyLen=").append(body.size)
        append(" tlvWhole=").append(tagsText(wholeTags))
        append(" tlvBody=").append(tagsText(bodyTags))
    }

    private fun tagsText(tags: List<Int>?): String =
        if (tags == null) "-" else tags.joinToString("/") { "%02x".format(it) }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HuaweiPlainPayload) return false
        return raw.contentEquals(other.raw) &&
            commandWord == other.commandWord &&
            body.contentEquals(other.body) &&
            wholeTags == other.wholeTags &&
            bodyTags == other.bodyTags
    }

    override fun hashCode(): Int {
        var result = raw.contentHashCode()
        result = 31 * result + (commandWord ?: 0)
        result = 31 * result + body.contentHashCode()
        result = 31 * result + (wholeTags?.hashCode() ?: 0)
        result = 31 * result + (bodyTags?.hashCode() ?: 0)
        return result
    }

    companion object {

        /**
         * **本驱动在真机上观察到过的服务号**（命令字高字节）。
         *
         * - `0x01` = 设备管理类（`0x0101` / `0x0116` / `0x0128` / `0x012C` / `0x0133` / `0x0137`）；
         * - `0x1f` = **加密数据通道**（`0x1f01`，2026-11-18 实测）；
         * - `0x34` = 业务数据（`0x3401`，真机最活跃但**语义未确证**）。
         *
         * ⚠ **只用于「像不像命令字」的诊断**，**不用于解析**。
         */
        val OBSERVED_SERVICE_IDS: Set<Int> = setOf(0x01, 0x1f, 0x34)

        /**
         * 分析一段**解密出来的明文**（**加密帧**的载荷）。
         *
         * ⚠ **假设 A** 生效：前 2 字节按命令字解读。
         */
        fun of(plain: ByteArray): HuaweiPlainPayload {
            val commandWord = if (plain.size >= 2) {
                ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
            } else {
                null
            }
            val body = if (plain.size >= 2) {
                plain.copyOfRange(2, plain.size)
            } else {
                ByteArray(0)
            }
            return HuaweiPlainPayload(
                raw = plain,
                commandWord = commandWord,
                body = body,
                wholeTags = HuaweiTlvCodec.parse(plain)?.map { it.tag },
                bodyTags = if (body.isEmpty()) null else HuaweiTlvCodec.parse(body)?.map { it.tag },
            )
        }

        /**
         * 分析一段**明文帧的载荷**（命令字**已被帧层剥掉** ⇒ **没有内层命令字**）。
         *
         * ⚠ 这里**不套用假设 A** ⇒ 否则会把载荷的第一个 TLV 的头两个字节误当成命令字。
         */
        fun ofTlv(tlvBytes: ByteArray): HuaweiPlainPayload = HuaweiPlainPayload(
            raw = tlvBytes,
            commandWord = null,
            body = tlvBytes,
            wholeTags = HuaweiTlvCodec.parse(tlvBytes)?.map { it.tag },
            bodyTags = null,
        )
    }
}
