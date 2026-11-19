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
 *   ⚠ 只有**已确证有响应**的命令才置 `true`：等不到回包会白等一个超时窗口。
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
     * **确证有响应**、需要等回包的命令。
     *
     * - `0x0137`：响应里的**位图**要给 `0x0131` 用；
     * - `0x013D`：官方 `queryWearStatus` 有响应（见 `COMMANDS_WITH_RESPONSE`）；
     * - `0x0108`：电量查询必须有响应才有意义。
     *
     * ⚠ `0x013E`（主设备）**官方不回包** ⇒ 永不进这个集合。
     */
    val AWAITING_RESPONSE: Set<Int> = setOf(
        HuaweiBusinessCommand.COMMAND_EXTENDED_BITMAP,
        HuaweiBusinessCommand.COMMAND_WEAR_STATUS,
        HuaweiBusinessCommand.COMMAND_BATTERY,
    )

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
            awaitResponse = false,
        )

        // 0x0105 写设备时间（4 字节 unix 秒 + 2 字节时区）
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_SET_DEVICE_TIME,
            payload = HuaweiBusinessCommand.setDeviceTimePayload(
                unixSeconds = nowUnixSeconds,
                timezoneOffsetHours = timezoneOffsetHours,
            ),
            awaitResponse = false,
        )

        // 0x0102 声明支持的服务（本仓既有口径：1 = 系统、7 = 健康）
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_SUPPORTED_SERVICES,
            payload = HuaweiBusinessCommand.supportedServicesPayload(serviceIds),
            awaitResponse = false,
        )

        // 0x0103 能力位图查询
        // ⚠ 官方条目表没拿到 ⇒ 默认空列表（**不编造 commandId 与顺序**）
        if (capabilityEntries.isEmpty()) {
            Timber.i("wearable.huawei.tail cmd=0103 官方条目表未知 ⇒ 发空列表（不编造）")
        }
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_CAPABILITY_QUERY,
            payload = HuaweiBusinessCommand.capabilityQueryPayload(capabilityEntries),
            awaitResponse = false,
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
            awaitResponse = false,
        )

        // 0x0131 设置位图
        // ⚠ 载荷只能来自 0x0137 的响应 ⇒ 这里放空占位；执行器拿不到响应位图就**跳过**
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_SET_BITMAP,
            payload = ByteArray(0),
            awaitResponse = false,
        )

        // 0x0135 关联信息（只照抄形态：置一个开关为开，具体开关未找到）
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_LINKAGE_INFO,
            payload = HuaweiBusinessCommand.linkageInfoPayload(),
            awaitResponse = false,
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
        if (HuaweiBusinessCommand.shouldSendAccount(accountId)) {
            val normalized = accountId!!.trim()
            steps += HuaweiAssociationStep(
                command = HuaweiBusinessCommand.COMMAND_ACCOUNT,
                payload = HuaweiBusinessCommand.accountPayload(normalized),
                awaitResponse = false,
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
            awaitResponse = false,
        )
        steps += HuaweiAssociationStep(
            command = HuaweiBusinessCommand.COMMAND_AUTO_SPO2,
            payload = HuaweiBusinessCommand.autoSpo2Payload(true),
            awaitResponse = false,
        )

        return steps
    }
}
