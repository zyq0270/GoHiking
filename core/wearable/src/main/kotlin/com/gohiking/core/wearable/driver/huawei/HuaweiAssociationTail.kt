package com.gohiking.core.wearable.driver.huawei

import timber.log.Timber
import java.util.TimeZone

/**
 * **关联收尾序列里的一步**（命令字 + 明文载荷 + 是否等回包）。
 *
 * ⚠ `payload` 是**命令字之后的明文 TLV**（加密由会话层的
 * [HuaweiCryptoChannel.encrypt] 负责），**不是**完整帧。
 *
 * ⚠ 本类带 `ByteArray` ⇒ **手写 equals / hashCode**（与 [HuaweiFrame] 同风格，
 * 否则 `data class` 生成的引用比较会让「同样载荷的两步」不相等）。
 *
 * @property command 命令字（`serviceId << 8 | commandId`）。
 * @property payload 明文载荷（TLV；**不含命令字**）。
 * @property awaitResponse 这一条**要不要等表侧回包**。
 *   ⚠ 2026-11-19 真机实测：**除 `0x013E`（官方不回包）外全部为 `true`** ——
 *   收尾是「**逐条发、逐条等**」⇒ 不等回包 ⇒ 回包被后面的等待丢掉 ⇒ 结果码读不到。
 */
data class HuaweiAssociationStep(
    val command: Int,
    val payload: ByteArray,
    val awaitResponse: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HuaweiAssociationStep) return false
        return command == other.command &&
            awaitResponse == other.awaitResponse &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = command
        result = 31 * result + awaitResponse.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

/**
 * **官方关联收尾序列的构造器**（纯 Kotlin ⇒ 可 JVM 单测）。
 *
 * ## 为什么需要这一串命令
 *
 * HiChain3 握手只证明「两端互相认出了对方」，**不等于手表认为「已关联」**。
 * 官方 App 在握手之后还会按固定顺序发一串业务流程命令（设备信息 / 时间 /
 * 能力 / 位图 / 账号 / 主设备 / 表状态 …）⇒ 手表收到后才把「打开华为运动健康，
 * 扫描手表上的二维码添加设备」的配对界面切走。
 *
 * ## 顺序的唯一来源
 *
 * 顺序 = [HuaweiBusinessCommand.ASSOCIATION_TAIL_COMMANDS]（**已按官方抓包核对**），
 * 本文件只负责**逐条填载荷**，**不重新排顺序、不改常量**。
 *
 * ## ⚠ 数据不编造（拿不到的东西一律跳过 + 打日志）
 *
 * | 命令 | 处理 |
 * |---|---|
 * | `0x0103` | **收尾仍发空列表**（只发标记字节与长度 0）—— 官方条目表**已找到**
 *   （[HuaweiCommandOrder.OFFICIAL]），但**收尾这一串已经真机验证过能让表离开配对界面**
 *   ⇒ **不动它**（零风险）；能力位图在**连接完成后单独查**
 *   （[HuaweiSession.queryOfficialCapabilities]）⇒ 查坏了也不影响关联。 |
 * | `0x0131` | 位图**只能来自 `0x0137` 的响应** ⇒ 这里留空占位，由执行器在拿到响应后重建 |
 * | `0x0130` | **三组同意子 TLV 的语义未确证** ⇒ 整条跳过（不发假值） |
 * | `0x1A01` | **空账号时官方整个不发**（`msc.java:34-39`）⇒ 由 [HuaweiBusinessCommand.shouldSendAccount] 判定 |
 *
 * ⚠ `0x1A05` 与 `0x1A01` 是**两种空语义**：`0x1A05` 空账号**照发**
 * （`1A 05 01 00 03 01 01`），`0x1A01` 空账号**不发**。
 */
object HuaweiAssociationTail {

    /** 支持服务（`0x0102`）的默认服务号：`1` = 系统、`7` = 健康（本仓既有口径）。 */
    val DEFAULT_SERVICE_IDS: List<Int> = listOf(1, 7)

    /**
     * **已确证有响应**、需要等回包的命令（**收尾序列里的全部命令，除 `0x013E` 外**）。
     *
     * ## ⚠⚠ 2026-11-19 真机实测的订正
     *
     * 旧集合只登记了 3 条（`0x0137` / `0x013D` / `0x0108`）⇒ 其余命令的回包被
     * **当成「非响应帧」丢掉** ⇒ 结果码从来没被读到 ⇒ `tail done steps=13 ok=0` 永远是 0。
     *
     * 真机 raw 帧可见：**表侧对收尾序列里的每条命令都回了包**
     * （`0x0107` / `0x0105` / `0x0102` / `0x0103` / `0x0137` …）
     * ⇒ 只有 `0x013E`（主设备）**官方明确不回包**。
     *
     * ⚠ **本集合只用于文档 / 诊断**；接线口径见 [awaitsResponse]。
     */
    val AWAITING_RESPONSE: Set<Int> = HuaweiBusinessCommand.ASSOCIATION_TAIL_COMMANDS
        .filter { it !in HuaweiBusinessCommand.COMMANDS_WITHOUT_RESPONSE }
        .toSet()

    /**
     * **这条命令要不要等表侧回包**。
     *
     * ## ⚠⚠ 除 `0x013E` 外**一律要等**（2026-11-19 真机实测的 P1 修复）
     *
     * 收尾改成「**逐条发、逐条等**」（见 [HuaweiSession.runAssociation]）⇒
     * 只有**官方明确不回包**的命令才不等 ⇒ 别的命令都要等它自己的回包，
     * **否则回包会被后面的等待丢掉 ⇒ 结果码读不到 ⇒ 成功/失败判定失真**。
     */
    private fun awaitsResponse(command: Int): Boolean =
        command !in HuaweiBusinessCommand.COMMANDS_WITHOUT_RESPONSE

    /** `0x0131` 占位载荷为空的原因（执行器据此重建载荷 / 跳过）。 */
    const val BITMAP_PLACEHOLDER_REASON: String = "位图只来自 0x0137 响应"

    /**
     * 构造收尾序列。
     *
     * @param accountId 华为账号 ID（`huid`）；`null` / 非法值 ⇒ **`0x1A01` 不发**，
     *   但 `0x1A05` **照发**（官方「没登录」时的形态）。
     * @param deviceName 主设备名（`0x013E` 的 TLV2）。
     * @param serviceIds `0x0102` 要声明的服务号（默认 `1` / `7`）。
     * @param capabilityEntries `0x0103` 要问的能力条目；**默认空列表**
     *   （⚠ 官方条目表**已找到** ⇒ [HuaweiCommandOrder.OFFICIAL]；
     *   但**收尾保持空列表** ⇒ 不动已验证过的关联流程；能力位图另行查询）。
     * @param nowUnixSeconds 写设备时间用的 unix 秒（默认当前时间；测试可注入）。
     * @param timezoneOffsetHours 时区小时（默认取系统时区）。
     */
    fun steps(
        accountId: String?,
        deviceName: String,
        serviceIds: List<Int> = DEFAULT_SERVICE_IDS,
        capabilityEntries: List<HuaweiCapabilityQueryEntry> = emptyList(),
        nowUnixSeconds: Long = System.currentTimeMillis() / 1000,
        timezoneOffsetHours: Int = TimeZone.getDefault()
            .getOffset(nowUnixSeconds * 1000) / 3_600_000,
    ): List<HuaweiAssociationStep> {
        val steps = mutableListOf<HuaweiAssociationStep>()

        // 0x0107 设备版本 / 信息
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_DEVICE_INFO,
            payload = HuaweiBusinessCommand.deviceInfoPayload(),
            awaitResponse = awaitsResponse(HuaweiBusinessCommand.COMMAND_DEVICE_INFO),
        )

        // 0x0105 写设备时间（4 字节 unix 秒 + 2 字节时区）
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_SET_DEVICE_TIME,
            payload = HuaweiBusinessCommand.setDeviceTimePayload(
                unixSeconds = nowUnixSeconds,
                timezoneOffsetHours = timezoneOffsetHours,
            ),
            awaitResponse = awaitsResponse(HuaweiBusinessCommand.COMMAND_SET_DEVICE_TIME),
        )

        // 0x0102 声明支持的服务（本仓既有口径：1 = 系统、7 = 健康）
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_SUPPORTED_SERVICES,
            payload = HuaweiBusinessCommand.supportedServicesPayload(serviceIds),
            awaitResponse = awaitsResponse(HuaweiBusinessCommand.COMMAND_SUPPORTED_SERVICES),
        )

        // 0x0103 能力位图查询
        // ⚠ 官方条目表没拿到 ⇒ 默认空列表（**不编造 commandId 与顺序**）
        if (capabilityEntries.isEmpty()) {
            Timber.i("wearable.huawei.tail cmd=0103 官方条目表未知 ⇒ 发空列表（不编造）")
        }
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_CAPABILITY_QUERY,
            payload = HuaweiBusinessCommand.capabilityQueryPayload(capabilityEntries),
            awaitResponse = awaitsResponse(HuaweiBusinessCommand.COMMAND_CAPABILITY_QUERY),
        )

        // 0x0137 扩展位图（响应里的位图留给 0x0131）
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_EXTENDED_BITMAP,
            payload = HuaweiBusinessCommand.extendedBitmapRequestPayload(),
            awaitResponse = true,
        )

        // 0x1A05 账号下发（**空账号也照发**：官方「没登录」的形态）
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_ACCOUNT_SEND,
            payload = HuaweiBusinessCommand.sendAccountPayload(accountId ?: ""),
            awaitResponse = awaitsResponse(HuaweiBusinessCommand.COMMAND_ACCOUNT_SEND),
        )

        // 0x0131 设置位图
        // ⚠ 载荷只能来自 0x0137 的响应 ⇒ 这里放空占位；执行器拿不到响应位图就**跳过**
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_SET_BITMAP,
            payload = ByteArray(0),
            awaitResponse = awaitsResponse(HuaweiBusinessCommand.COMMAND_SET_BITMAP),
        )

        // 0x0135 关联信息（只照抄形态：置一个开关为开，具体开关未找到）
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_LINKAGE_INFO,
            payload = HuaweiBusinessCommand.linkageInfoPayload(),
            awaitResponse = awaitsResponse(HuaweiBusinessCommand.COMMAND_LINKAGE_INFO),
        )

        // 0x013E 设为主设备（**官方不回包** ⇒ 绝不等）
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_PRIMARY_DEVICE,
            payload = HuaweiBusinessCommand.primaryDevicePayload(
                relationship = HuaweiBusinessCommand.PRIMARY_RELATIONSHIP_MAIN,
                deviceName = deviceName,
            ),
            awaitResponse = false,
        )

        // 0x013D 查表状态（官方 queryWearStatus，有响应）
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_WEAR_STATUS,
            payload = HuaweiBusinessCommand.wearStatusPayload(),
            awaitResponse = true,
        )

        // 0x1A01 账号（**仅合法账号才发**；空账号官方整个不发）
        // ⚠ 审查修复：STD-1-09 禁用 !! 操作符（DEV §1.2）⇒ 改成安全解包（语义不变）
        val normalizedAccount = accountId?.trim()
        if (normalizedAccount != null && HuaweiBusinessCommand.shouldSendAccount(normalizedAccount)) {
            steps += HuaweiAssociationStep(
                command = HuaweiBusinessCommand.COMMAND_ACCOUNT,
                payload = HuaweiBusinessCommand.accountPayload(normalizedAccount),
                awaitResponse = awaitsResponse(HuaweiBusinessCommand.COMMAND_ACCOUNT),
            )
        } else {
            Timber.i("wearable.huawei.tail cmd=1a01 skipped（账号为空 / 非法 ⇒ 官方整条不发）")
        }

        // 0x0130 协议同意
        // ⚠ 官方抓包只能确认「外层 0x81 + 3 组子 TLV」，**每组装什么语义未确证**
        // ⇒ 整条跳过，**不塞假值**
        Timber.i("wearable.huawei.tail cmd=0130 skipped（三组同意子 TLV 语义未确证 ⇒ 不编造）")

        // 0x0108 电量（有响应）
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_BATTERY,
            payload = HuaweiBusinessCommand.batteryRequestPayload(),
            awaitResponse = true,
        )

        // 0x0717 / 0x0724 开自动心率 / 自动血氧
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_AUTO_HEART_RATE,
            payload = HuaweiBusinessCommand.autoHeartRatePayload(true),
            awaitResponse = awaitsResponse(HuaweiBusinessCommand.COMMAND_AUTO_HEART_RATE),
        )
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_AUTO_SPO2,
            payload = HuaweiBusinessCommand.autoSpo2Payload(true),
            awaitResponse = awaitsResponse(HuaweiBusinessCommand.COMMAND_AUTO_SPO2),
        )

        return steps
    }
}
