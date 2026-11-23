package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom

/**
 * **0x0133 安全协商 + 0x0128 HiChain deviceAuth**（协议层）。
 *
 * ## 0x0133 安全协商
 *
 * 请求 TLV（**真机 TX 的顺序**，注意 tag 05 排在 tag 03 之前）：
 * `01 04`、`02 01`、`05 <16B 本机 authId>`、`03 01`、`04 00`、`06 "phoneIdentify"`、`07 <UTF-8 设备名>`。
 *
 * 响应 TLV（真机 RX，131 B payload）：`01 04`、`02 02`、`03 01`、`04 00`、
 * **`05 64B 设备 authId（ASCII 十六进制串）`**、`06 18B 全 0`、`07 空`、`08 00`、
 * **`09 18B 设备 BT MAC（ASCII）`**、`0A 4B 0`。
 *
 * ## 0x0128 deviceAuth（**明文 JSON**）
 *
 * TLV 布局：`0x01` = JSON、`0x02` = operationCode（1 字节）、`0x03` = requestId（8 字节）。
 *
 * ⚠ **JSON 的字段顺序逐步不同**（真机抓包：step1/step2 是 `authForm,payload,message,...`，
 * step4 是 `payload,message,authForm,...`）⇒ 本实现**逐步固定顺序**，不靠通用序列化。
 *
 * ## ⚠ op=0x01（首配）与 op=0x02（绑定/复连）的 JSON **字段集不一样**
 *
 * | | op=0x01（首配，group-manage 模块） | op=0x02（绑定/复连，device-auth 模块） |
 * |---|---|---|
 * | `payload` | `version` / `isoSalt` / `peerAuthId` / `operationCode` / `seed` / `peerUserType` | `isoSalt` / `peerAuthId` / `operationCode` / `seed` / `peerUserType` / **`pkgName`** / **`serviceType`** / **`keyLength`** / `version` |
 * | 外层 | `authForm` / `payload` / `groupAndModuleVersion` / `message` / **9 个分组字段** | `authForm` / `payload` / `message` / `groupAndModuleVersion` / `isDeviceLevel` |
 *
 * ⚠ **op=0x01 的 payload 里没有 `pkgName` / `serviceType` / `keyLength`；
 * 外层没有 `isDeviceLevel`** —— 之前两支共用一套字段 ⇒ 表侧走错分支 ⇒ **静默丢弃**
 * （2026-11-18 真机实测：op=0x01 时表 90 s 内一个字节都不回）。
 *
 * ⚠ **JSON TLV 的结尾 NUL 也按 op 分支**：op=0x02（真机抓包）**带** NUL；
 *   op=0x01（与已跑通的开源实现逐字节一致）**不带**。
 *
 * ## ⚠ step3 / step4 的加密材料（**照抄 OpenHarmony 官方实现**，Apache-2.0）
 *
 * 来源：`openharmony/security_device_auth` 的
 * `services/legacy/authenticators/src/account_unrelated/iso_task/lite_exchange_task/iso_client_bind_exchange_task.c`
 * 与 `.../iso_task_common/iso_task_common.c`。
 *
 * | 步 | 方向 | 密文 | key | iv | aad | 明文 |
 * |---|---|---|---|---|---|---|
 * | step3 | 请求 | `encData`（32 B = ct(16)‖tag(16)） | sessionKey | 12 B 随机 nonce | `"hichain_iso_exchange"` | **challenge**（16 B，**本地生成**） |
 * | step3 | 响应 | `encAuthToken`（48 B = ct(32)‖tag(16)） | sessionKey | 表给的 12 B nonce | **challenge 的 16 个二进制字节** | authCode（32 B 长期密钥） |
 * | step4 | 请求 | `encResult`（20 B = ct(4)‖tag(16)） | sessionKey | 12 B 随机 nonce | `"hichain_iso_result"` | `00 00 00 00` |
 *
 * ⚠⚠ **两个最容易错的地方**：
 * 1. **step3 响应的 aad 是二进制的 challenge**（**不是**它的 hex 字符串）；
 * 2. **GCM 的 IV 是 12 字节**、**tag 拼在密文尾部**、**IV 不拼进密文**。
 *
 * ⚠ **step4 没有服务端响应**（表侧校验完 `encResult` 就结束）⇒ 发完即成功。
 */
object HuaweiHiChain {

    // ------------------------------------------------------------------ 命令字

    /** 0x0133 安全协商的命令字（service `0x01` + command `0x33`）。 */
    const val NEGOTIATION_COMMAND: Int = 0x0133

    /** 0x0128 deviceAuth 的命令字（service `0x01` + command `0x28`）。 */
    const val DEVICE_AUTH_COMMAND: Int = 0x0128

    // ------------------------------------------------------------------ 固定常量

    /** `pkgName`（真机固定值；**native 常量**，表示「走 device-group-manage 模块」）。 */
    const val PKG_NAME: String = "com.huawei.devicegroupmanage"

    /**
     * `appId`（op=0x01 首配用；step4 响应也回显它）。
     *
     * ⚠⚠ **必须用官方的 `com.huawei.health`**（2026-11-18 订正）：
     *
     * `groupId = SHA256("health_group_name|" + appId)` ⇒ **appId 一变，groupId 就变**
     * ⇒ 表侧的 **group 服务对不上** ⇒ op=0x01 首配请求被**静默丢弃**
     * （实测：表 90 s 内一个字节都不回）。
     *
     * ⚠ **「用我们自己的 appId 共存」这个假设已被证伪**：真机实测用 `com.gohiking.app`
     * 时表侧弹的是「打开华为运动健康扫描二维码添加设备」的**未绑定横幅**，
     * **不是**给我们的 HiChain 确认框 ⇒ 表仍在忽略我们的 op=1 请求。
     *
     * ⇒ 与「已跑通的开源实现」**保持一致**（它用的也是官方 appId）。
     */
    const val APP_ID: String = "com.huawei.health"

    /**
     * `serviceType`（**== `groupId`**）= `SHA256("health_group_name|" + appId)` 大写 hex。
     *
     * | appId | groupId == serviceType |
     * |---|---|
     * | `com.huawei.health`（**本实现用的**） | `7B0BC0CBCE474F6C238D9661C63400B797B166EA7849B3A370FC73A9A236E989` |
     * | `com.gohiking.app`（**不用**：group 服务对不上） | `88EB5D5049D0840F329D1308B1FF75B9AE9C06ECAE33BA6333C61B9E11ED2103` |
     *
     * ⚠ **改了 [APP_ID] 必须同步改这里**（公式由 `HuaweiDeviceAuthFrameTest` 钉死）。
     */
    const val SERVICE_TYPE: String =
        "7B0BC0CBCE474F6C238D9661C63400B797B166EA7849B3A370FC73A9A236E989"

    /** `groupName`（op=0x01 首配用）。 */
    const val GROUP_NAME: String = "health_group_name"

    /** `groupAndModuleVersion`（JSON 外层固定字段）。 */
    const val GROUP_AND_MODULE_VERSION: String = "2.0.1"

    /** `version.currentVersion`（JSON 固定字段）。 */
    const val CURRENT_VERSION: String = "2.0.16"

    /** `version.minVersion`（JSON 固定字段）。 */
    const val MIN_VERSION: String = "1.0.0"

    /** `peerUserType`（真机固定 0）。 */
    const val PEER_USER_TYPE: Int = 0

    /** 0x0133 请求 TLV 0x01 = **认证模式 4（HiChain3）**（真机值；**不是** operationCode）。 */
    const val AUTH_MODE_HICHain3: Int = 0x04

    /** `keyLength`（真机固定 32）。 */
    const val KEY_LENGTH: Int = 32

    /** 认证方式：**首配**（0x01）。 */
    const val OPERATION_FIRST_PAIR: Int = 0x01

    /** 认证方式：**绑定 / 复连**（0x02）—— ⚠ **真机抓包走的就是这一支**。 */
    const val OPERATION_BIND_OR_RECONNECT: Int = 0x02

    /** 响应消息号 = 请求消息号 + `0x8000`。 */
    const val RESPONSE_MESSAGE_OFFSET: Int = 0x8000

    /** `isoSalt` / `randSelf` 的长度（字节）。 */
    const val RAND_SALT_BYTES: Int = 16

    /** `seed` 的长度（字节）。 */
    const val SEED_BYTES: Int = 32

    /** step4 的 `nonce` 长度（字节）。 */
    const val NONCE_BYTES: Int = 12

    /** step4 的 `encResult` 长度（字节）。 */
    const val ENC_RESULT_BYTES: Int = 20

    // ------------------------------------------------------------------ ISO 交换（step3 / step4）

    /**
     * **challenge 的长度**（字节）—— OpenHarmony `CHALLENGE_SIZE`。
     *
     * ⚠ **challenge 由客户端本地生成**（**不是** step2 响应里带来的）。
     */
    const val CHALLENGE_BYTES: Int = 16

    /** GCM 的 tag 长度（字节）—— OpenHarmony `TAG_LEN`。 */
    const val TAG_BYTES: Int = 16

    /** step3 请求里 `encData` 的长度（字节）= ct(16) ‖ tag(16) = **32**。 */
    const val ENC_DATA_BYTES: Int = CHALLENGE_BYTES + TAG_BYTES

    /** step3 响应里 `encAuthToken` 的长度（字节）= ct(32) ‖ tag(16) = **48**。 */
    const val AUTH_TOKEN_BYTES: Int = 48

    /** step3 响应解出来的 **authCode**（长期密钥）的长度（字节）。 */
    const val AUTH_CODE_BYTES: Int = 32

    /**
     * step3 加密用的 **AAD** —— OpenHarmony `EXCHANGE_AAD`（18 字节 ASCII）。
     */
    const val EXCHANGE_AAD: String = "hichain_iso_exchange"

    /**
     * step4 加密用的 **AAD** —— OpenHarmony `RESULT_AAD`（18 字节 ASCII）。
     */
    const val RESULT_AAD: String = "hichain_iso_result"

    /** 随机池大小（一次随机取这么多字节，再截出需要的部分）。 */
    private const val RANDOM_POOL_BYTES: Int = 32

    /** 共享的 [SecureRandom]（**不要每次调用都新建** —— 太慢）。 */
    private val SECURE_RANDOM: SecureRandom = SecureRandom()

    /** requestId 的长度（字节；TLV 0x03 的值）。 */
    const val REQUEST_ID_BYTES: Int = 8

    // ------------------------------------------------------------------ requestId

    /**
     * **毫秒时间戳 → requestId**（8 字节**大端**）。
     *
     * ⚠ requestId **不是随机数**（2026-11-18 订正）：它是 `System.currentTimeMillis()`，
     * 且 **TLV 0x03 与 JSON 里的 `requestId` 是同一个值的两种写法**：
     *
     * | 位置 | 写法 |
     * |---|---|
     * | TLV 0x03 | 8 字节**大端**（`0000018bcfe56800`） |
     * | JSON `requestId` | **十进制字符串**（`"1700000000000"`，**不是 hex**） |
     *
     * ⇒ 一次 operation 的四个 step **共用同一个 requestId**。
     */
    fun requestIdFrom(millis: Long): ByteArray =
        ByteBuffer.allocate(REQUEST_ID_BYTES).putLong(millis).array()

    /**
     * requestId 的 8 字节**大端** → JSON 里的**十进制字符串**。
     */
    fun requestIdText(requestId: ByteArray): String {
        require(requestId.size == REQUEST_ID_BYTES) {
            "requestId 必须是 $REQUEST_ID_BYTES 字节，实际 ${requestId.size}"
        }
        return ByteBuffer.wrap(requestId).long.toString()
    }

    // ------------------------------------------------------------------ message 号

    /**
     * **message 号规则**（**真机抓包为准**）。
     *
     * | 步 | op=0x01（首配） | op=0x02（绑定 / 复连） |
     * |---|---|---|
     * | step1 | 1 | 17（`0x11`） |
     * | step2 | 2 | 18（`0x12`） |
     * | step3 | 3 | **（op=0x02 跳过）** |
     * | step4 | 4 | **19（`0x13`）** |
     *
     * 响应再加 `0x8000`（step1 响应 = 32785 = `0x8011`、step2 响应 = 32786 = `0x8012`）。
     *
     * ⚠ **op=0x02 的 step4 是 19 而不是 20** —— 规格正文写的 `step | 0x10`（4 | 16 = 20）
     * 与它自己的表格（19）**矛盾**，而**真机抓包是 19** ⇒ 以真机为准（D-84）：
     * **message 号是「流程里的步序号」**，op=0x02 只有三步（step3 跳过）⇒ 计数器不跳。
     */
    fun messageNumber(step: Int, operationCode: Int): Int = when (operationCode) {
        OPERATION_BIND_OR_RECONNECT -> when (step) {
            1 -> 0x11
            2 -> 0x12
            4 -> 0x13
            else -> step or 0x10
        }
        else -> step
    }

    /** 响应的 message 号（请求号 + `0x8000`）。 */
    fun responseMessageNumber(step: Int, operationCode: Int): Int =
        messageNumber(step, operationCode) + RESPONSE_MESSAGE_OFFSET

    // ------------------------------------------------------------------ 0x0133

    /**
     * 0x0133 协商请求帧（**真机 TX 逐字节**：TLV 顺序 01 / 02 / **05** / 03 / 04 / 06 / 07）。
     *
     * @param authId 本机 authId（**ASCII**，真机 16 字符，如 `365ef28a15e17329`）。
     * @param deviceName 本机设备名（**UTF-8**，真机如 `hxzhang的手机`）。
     */
    fun negotiationRequestFrame(authId: String, deviceName: String): HuaweiFrame {
        val tlvs = listOf(
            HuaweiTlv(0x01, byteArrayOf(AUTH_MODE_HICHain3.toByte())),
            HuaweiTlv(0x02, byteArrayOf(0x01)),
            HuaweiTlv(0x05, authId.toByteArray(Charsets.US_ASCII)),
            HuaweiTlv(0x03, byteArrayOf(0x01)),
            HuaweiTlv(0x04, byteArrayOf(0x00)),
            HuaweiTlv(0x06, "phoneIdentify".toByteArray(Charsets.US_ASCII)),
            HuaweiTlv(0x07, deviceName.toByteArray(Charsets.UTF_8)),
        )
        return HuaweiFrame(
            command = NEGOTIATION_COMMAND,
            payload = huaweiPayload(NEGOTIATION_COMMAND, tlvs),
            control = HuaweiFrameControl.SINGLE,
        )
    }

    /**
     * 解析 0x0133 响应。
     *
     * @throws DeviceConnectionException TLV 解析失败或缺少设备 authId / MAC。
     */
    fun parseNegotiationResponse(frame: HuaweiFrame): HuaweiNegotiationResult {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0133 响应 TLV 解析失败")
        val authId = HuaweiTlvCodec.findString(tlvs, 0x05)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0133 响应缺少设备 authId")
        val mac = HuaweiTlvCodec.findString(tlvs, 0x09)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0133 响应缺少设备 MAC")
        return HuaweiNegotiationResult(
            deviceAuthId = authId,
            deviceBtMac = mac,
            authMode = HuaweiTlvCodec.findUInt(tlvs, 0x01)?.toInt() ?: 0,
            subMode = HuaweiTlvCodec.findUInt(tlvs, 0x02)?.toInt() ?: 0,
            supportType = HuaweiTlvCodec.findUInt(tlvs, 0x03)?.toInt() ?: 0,
            bondState = HuaweiTlvCodec.findUInt(tlvs, 0x04)?.toInt() ?: 0,
        )
    }

    // ------------------------------------------------------------------ 0x0128

    /**
     * 0x0128 **step1** 请求帧（JSON 明文）。
     *
     * ⚠ **op=0x01（首配）与 op=0x02（绑定/复连）的字段集不同** ⇒ 这里**按 op 分支**构造：
     * op=0x01 的 payload 里**没有** `pkgName` / `serviceType` / `keyLength`，
     * 外层**没有** `isDeviceLevel`，而是**多** 9 个分组字段。
     *
     * @param randSelf 本机随机盐（16 B ⇒ JSON 里是 **32 个 hex 字符**）。
     * @param seed 本机随机种子（32 B ⇒ **64 个 hex 字符**）。
     * @param authIdSelf 本机 authId（ASCII ⇒ JSON 里是 **它的 hex 字符串**）。
     * @param operationCode 0x01 首配 / 0x02 绑定复连。
     * @param requestId 8 字节 requestId（**大端毫秒时间戳**；JSON 里是**十进制字符串**）。
     */
    fun step1RequestFrame(
        randSelf: ByteArray,
        seed: ByteArray,
        authIdSelf: String,
        operationCode: Int,
        requestId: ByteArray,
        identity: HuaweiIdentity = HuaweiIdentity.DEFAULT,
    ): HuaweiFrame {
        val payload = if (operationCode == OPERATION_FIRST_PAIR) {
            // ⚠ op=0x01：`version` 在**最前面**，且**没有** pkgName / serviceType / keyLength
            HuaweiJsonValue.Obj(
                listOf(
                    "version" to versionJson(),
                    "isoSalt" to HuaweiJsonValue.Str(randSelf.toHexUpper()),
                    "peerAuthId" to HuaweiJsonValue.Str(peerAuthIdHex(authIdSelf)),
                    "operationCode" to HuaweiJsonValue.Num(operationCode.toLong()),
                    "seed" to HuaweiJsonValue.Str(seed.toHexUpper()),
                    "peerUserType" to HuaweiJsonValue.Num(PEER_USER_TYPE.toLong()),
                ),
            )
        } else {
            HuaweiJsonValue.Obj(
                listOf(
                    "isoSalt" to HuaweiJsonValue.Str(randSelf.toHexUpper()),
                    "peerAuthId" to HuaweiJsonValue.Str(peerAuthIdHex(authIdSelf)),
                    "operationCode" to HuaweiJsonValue.Num(operationCode.toLong()),
                    "seed" to HuaweiJsonValue.Str(seed.toHexUpper()),
                    "peerUserType" to HuaweiJsonValue.Num(PEER_USER_TYPE.toLong()),
                    "pkgName" to HuaweiJsonValue.Str(PKG_NAME),
                    "serviceType" to HuaweiJsonValue.Str(identity.serviceType),
                    "keyLength" to HuaweiJsonValue.Num(KEY_LENGTH.toLong()),
                    "version" to versionJson(),
                ),
            )
        }
        val json = if (operationCode == OPERATION_FIRST_PAIR) {
            firstPairJson(payload, messageNumber(1, operationCode), authIdSelf, requestId, identity)
        } else {
            HuaweiJsonValue.Obj(
                buildList {
                    add("authForm" to HuaweiJsonValue.Num(0))
                    add("payload" to payload)
                    add("message" to HuaweiJsonValue.Num(messageNumber(1, operationCode).toLong()))
                    add("groupAndModuleVersion" to HuaweiJsonValue.Str(GROUP_AND_MODULE_VERSION))
                    add("isDeviceLevel" to HuaweiJsonValue.Bool(false))
                },
            )
        }
        return deviceAuthFrame(json, operationCode, requestId)
    }

    /**
     * 0x0128 **step2** 请求帧（JSON 明文）：`peerAuthId` + `token`。
     *
     * ⚠ payload 的字段集两支相同；**外层**按 op 分支（op=0x01 没有 `isDeviceLevel`，
     * 多 9 个分组字段）。
     */
    fun step2RequestFrame(
        authIdSelf: String,
        token: ByteArray,
        operationCode: Int,
        requestId: ByteArray,
        identity: HuaweiIdentity = HuaweiIdentity.DEFAULT,
    ): HuaweiFrame {
        val payload = HuaweiJsonValue.Obj(
            listOf(
                "peerAuthId" to HuaweiJsonValue.Str(peerAuthIdHex(authIdSelf)),
                "token" to HuaweiJsonValue.Str(token.toHexUpper()),
                "version" to versionJson(),
            ),
        )
        val json = if (operationCode == OPERATION_FIRST_PAIR) {
            firstPairJson(payload, messageNumber(2, operationCode), authIdSelf, requestId, identity)
        } else {
            HuaweiJsonValue.Obj(
                buildList {
                    add("authForm" to HuaweiJsonValue.Num(0))
                    add("payload" to payload)
                    add("message" to HuaweiJsonValue.Num(messageNumber(2, operationCode).toLong()))
                    add("groupAndModuleVersion" to HuaweiJsonValue.Str(GROUP_AND_MODULE_VERSION))
                    add("isDeviceLevel" to HuaweiJsonValue.Bool(false))
                },
            )
        }
        return deviceAuthFrame(json, operationCode, requestId)
    }

    /**
     * 0x0128 **step3** 请求帧（**仅 op=0x01 首配**；op=0x02 跳过这一步）。
     *
     * ⚠ **这是一个「纯帧构造器」**：`nonce` 与 `encData` 由**调用方**给。
     *   握手流程请用 [step3Exchange]（**它自己生成 challenge / nonce / encData**）
     *   ⇒ 不会再出现「`encData` 传空 ⇒ 表侧解不开」的错。
     *
     * ⚠ **字段顺序未经真机验证**（抓包只有 op=0x02，而 op=0x02 不走 step3）⇒
     * 这里沿用 op=0x01 的外层顺序（与 op=0x01 step1 的黄金向量一致）。
     *
     * ⚠ payload 的字段集 = **ISO 交换层的 `{nonce, encData}`**
     *   ＋ 华为 device-auth 包装层的 `{operationCode, version}`
     *   （`version` 是真机抓包实证 —— 官方 App 的 step4 payload 就带着它）。
     */
    fun step3RequestFrame(
        nonce: ByteArray,
        encData: ByteArray,
        authIdSelf: String,
        operationCode: Int,
        requestId: ByteArray,
        identity: HuaweiIdentity = HuaweiIdentity.DEFAULT,
    ): HuaweiFrame {
        val payload = HuaweiJsonValue.Obj(
            listOf(
                "nonce" to HuaweiJsonValue.Str(nonce.toHexUpper()),
                "encData" to HuaweiJsonValue.Str(encData.toHexUpper()),
                "operationCode" to HuaweiJsonValue.Num(operationCode.toLong()),
                "version" to versionJson()),
        )
        val json = if (operationCode == OPERATION_FIRST_PAIR) {
            firstPairJson(payload, messageNumber(3, operationCode), authIdSelf, requestId, identity)
        } else {
            HuaweiJsonValue.Obj(
                buildList {
                    add("authForm" to HuaweiJsonValue.Num(0))
                    add("payload" to payload)
                    add("message" to HuaweiJsonValue.Num(messageNumber(3, operationCode).toLong()))
                    add("groupAndModuleVersion" to HuaweiJsonValue.Str(GROUP_AND_MODULE_VERSION))
                    add("isDeviceLevel" to HuaweiJsonValue.Bool(false))
                },
            )
        }
        return deviceAuthFrame(json, operationCode, requestId)
    }

    /**
     * 0x0128 **step4** 请求帧（JSON 明文）：`nonce` + `encResult` + `operationCode`。
     *
     * ⚠ **这是一个「纯帧构造器」**：`nonce` 与 `encResult` 由**调用方**给。
     *   握手流程请用 [step4Exchange]（**它自己生成 nonce / encResult**）。
     *
     * ⚠ **op=0x02 的外层字段顺序与 step1/step2 不同**（真机抓包：`payload,message,authForm,groupAndModuleVersion`，
     * **且没有 `isDeviceLevel`**）⇒ 这里**逐字节照抄抓包**。
     *
     * ⚠ **op=0x01 走 op=0x01 的固定外层顺序**（与 op=0x01 step1 的黄金向量一致）——
     * group-manage 模块的首配报文四步用同一套外层字段。
     *
     * ⚠ payload 的字段集 = **ISO 交换层的 `{nonce, encResult}`**
     *   ＋ 华为 device-auth 包装层的 `{operationCode, version}`
     *   （`version` 是**真机抓包逐字节实证** ⇒ 不能删）。
     */
    fun step4RequestFrame(
        nonce: ByteArray,
        encResult: ByteArray,
        authIdSelf: String,
        operationCode: Int,
        requestId: ByteArray,
        identity: HuaweiIdentity = HuaweiIdentity.DEFAULT,
    ): HuaweiFrame {
        val payload = HuaweiJsonValue.Obj(
            listOf(
                "nonce" to HuaweiJsonValue.Str(nonce.toHexUpper()),
                "encResult" to HuaweiJsonValue.Str(encResult.toHexUpper()),
                "operationCode" to HuaweiJsonValue.Num(operationCode.toLong()),
                "version" to versionJson()),
        )
        val json = if (operationCode == OPERATION_FIRST_PAIR) {
            firstPairJson(payload, messageNumber(4, operationCode), authIdSelf, requestId, identity)
        } else {
            HuaweiJsonValue.Obj(
                buildList {
                    add("payload" to payload)
                    add("message" to HuaweiJsonValue.Num(messageNumber(4, operationCode).toLong()))
                    add("authForm" to HuaweiJsonValue.Num(0))
                    add("groupAndModuleVersion" to HuaweiJsonValue.Str(GROUP_AND_MODULE_VERSION))
                },
            )
        }
        return deviceAuthFrame(json, operationCode, requestId)
    }

    // ------------------------------------------------------------------ ISO 交换材料（step3 / step4）

    /**
     * **step3 的完整交换材料**（challenge + nonce + encData + 请求帧）。
     *
     * ⚠⚠ **`encData` 由本类内部生成**（调用方只给会话密钥）⇒
     * 再也不会出现「`encData` 传空 ⇒ 表侧解不开」这种错。
     *
     * ```
     * challenge = random(16)                       // ★ 本地生成，**不来自 step2 响应**
     * nonce3    = random(12)
     * encData   = AES-256-GCM(
     *     key   = sessionKey,                     // 32 B
     *     iv    = nonce3,                         // 12 B
     *     aad   = "hichain_iso_exchange" (ASCII),
     *     plain = challenge                       // 16 B
     * )  →  ct(16) ‖ tag(16) = 32 字节（tag 在尾部；IV 不拼进密文）
     * ```
     *
     * @param sessionKey 会话密钥（op=0x01 的 `HKDF(psk, …)` 那一份）。
     * @param random 随机源（**测试可注入** ⇒ 流程可确定复现）。
     */
    fun step3Exchange(
        sessionKey: ByteArray,
        authIdSelf: String,
        operationCode: Int,
        requestId: ByteArray,
        random: () -> ByteArray = { secureRandomBytes(RANDOM_POOL_BYTES) },
        identity: HuaweiIdentity = HuaweiIdentity.DEFAULT,
    ): HuaweiStep3Exchange {
        val challenge = random().copyOf(CHALLENGE_BYTES)
        val nonce = random().copyOf(NONCE_BYTES)
        val encData = HuaweiCrypto.aesGcmEncrypt(
            key = sessionKey,
            iv = nonce,
            plaintext = challenge,
            aad = EXCHANGE_AAD.toByteArray(Charsets.US_ASCII),
        )
        return HuaweiStep3Exchange(
            frame = step3RequestFrame(nonce, encData, authIdSelf, operationCode, requestId, identity),
            challenge = challenge,
            nonce = nonce,
            encData = encData,
        )
    }

    /**
     * **step4 的完整交换材料**（nonce + encResult + 请求帧）。
     *
     * ```
     * nonce4    = random(12)
     * encResult = AES-256-GCM(
     *     key   = sessionKey,                     // 32 B
     *     iv    = nonce4,                         // 12 B
     *     aad   = "hichain_iso_result" (ASCII),
     *     plain = 00 00 00 00                     // int32(0) 小端
     * )  →  ct(4) ‖ tag(16) = 20 字节
     * ```
     *
     * ⚠⚠ **完全不是** `HMAC(psk, nonce ‖ returnCodeMac)`（那是错的，别留）。
     */
    fun step4Exchange(
        sessionKey: ByteArray,
        authIdSelf: String,
        operationCode: Int,
        requestId: ByteArray,
        random: () -> ByteArray = { secureRandomBytes(RANDOM_POOL_BYTES) },
        identity: HuaweiIdentity = HuaweiIdentity.DEFAULT,
    ): HuaweiStep4Exchange {
        val nonce = random().copyOf(NONCE_BYTES)
        val encResult = HuaweiCrypto.aesGcmEncrypt(
            key = sessionKey,
            iv = nonce,
            plaintext = resultPlaintext(),
            aad = RESULT_AAD.toByteArray(Charsets.US_ASCII),
        )
        return HuaweiStep4Exchange(
            frame = step4RequestFrame(nonce, encResult, authIdSelf, operationCode, requestId, identity),
            nonce = nonce,
            encResult = encResult,
        )
    }

    /**
     * 解析 **step3 响应**（message = `0x8003` = 32771）⇒ 解出 **authCode**（32 字节长期密钥）。
     *
     * ```
     * authCode = AES-256-GCM-decrypt(
     *     key  = sessionKey,
     *     iv   = 表给的 12 字节 nonce,
     *     aad  = challenge,          // ★★ 二进制 16 字节 challenge，不是字符串！
     *     data = encAuthToken (48 B = ct(32)‖tag(16))
     * )  → 32 字节 authCode
     * ```
     *
     * ⚠ **authCode 是「长期密钥」** ⇒ op=0x02 的 PSK = `HMAC-SHA256(authCode, seed)`。
     *
     * @throws DeviceConnectionException 表侧拒绝 / 字段缺失 / 解密失败（tag 校验不过）。
     */
    fun parseStep3Response(
        frame: HuaweiFrame,
        sessionKey: ByteArray,
        challenge: ByteArray,
    ): ByteArray {
        errorCodeOf(frame)?.let {
            // 审查修复：STD-2-03 / SPC-2-03 —— 文案要带 errorCode 标签 + 十六进制
//   （与 groupError() 的 groupErrorMsg=32896（0x8080）同款 => 一眼看出是哪个码）
            val code = it.toIntOrNull()
            val hex = if (code != null) "（0x" + code.toString(16) + "）" else ""
            throw DeviceConnectionException(
                DeviceReason.DEVICE_NOT_POWERED,
                "step3 被手表拒绝：errorCode=" + it + hex,
            )

        }
        val payload = parseJson(frame).obj("payload")
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "step3 响应缺少 payload")
        val encAuthToken = payload.str("encAuthToken")?.hexToBytes()
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "step3 响应缺少 encAuthToken")
        val nonce = payload.str("nonce")?.hexToBytes()
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "step3 响应缺少 nonce")
        if (nonce.size != NONCE_BYTES) {
            throw DeviceConnectionException(
                DeviceReason.DEVICE_NOT_POWERED,
                "step3 响应的 nonce 长度异常：" + nonce.size,
            )
        }
        val authCode = try {
            HuaweiCrypto.aesGcmDecrypt(
                key = sessionKey,
                iv = nonce,
                ciphertextWithTag = encAuthToken,
                // ⚠⚠ **aad 是二进制的 challenge**（全流程最易错处）
                aad = challenge,
            )
        } catch (e: GeneralSecurityException) {
            throw DeviceConnectionException(
                DeviceReason.DEVICE_NOT_POWERED,
                "step3 响应解密失败：" + e.message,
            )
        }
        if (authCode.size != AUTH_CODE_BYTES) {
            throw DeviceConnectionException(
                DeviceReason.DEVICE_NOT_POWERED,
                "step3 响应的 authCode 长度异常：" + authCode.size,
            )
        }
        return authCode
    }

    /** step4 加密的**明文** = `int32(0)` 的小端 4 字节（`00 00 00 00`）。 */
    fun resultPlaintext(): ByteArray = byteArrayOf(0, 0, 0, 0)

    /** 随机字节（默认随机源）。 */
    private fun secureRandomBytes(size: Int): ByteArray =
        ByteArray(size).also { SECURE_RANDOM.nextBytes(it) }

    /**
     * 解析 **step1 响应**（JSON 明文）。
     *
     * @throws DeviceConnectionException JSON 解析失败或缺少 isoSalt / token / peerAuthId。
     */
    fun parseStep1Response(frame: HuaweiFrame): HuaweiStep1Response {
        val json = parseJson(frame)
        groupError(json)?.let {
            throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "手表拒绝握手：" + it)
        }
        val payload = json.obj("payload")
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "step1 响应缺少 payload")
        val isoSalt = payload.str("isoSalt")?.hexToBytes()
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "step1 响应缺少 isoSalt")
        val token = payload.str("token")?.hexToBytes()
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "step1 响应缺少 token")
        val peerAuthId = payload.str("peerAuthId")?.hexToBytes()
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "step1 响应缺少 peerAuthId")
        return HuaweiStep1Response(
            randPeer = isoSalt,
            token = token,
            peerAuthId = peerAuthId,
            peerUserType = payload.long("peerUserType")?.toInt() ?: 0,
            operationCode = payload.long("operationCode")?.toInt() ?: 0,
            message = json.long("message")?.toInt() ?: 0,
        )
    }

    /**
     * 取响应里的**错误码**（有 ⇒ 这是**错误帧**，不是正常响应）。
     *
     * 真机实测（2026-11-18）：表拒绝我们的 step2 时回
     * `{"payload":{"errorCode":"16390"},"message":32896,"requestId":"…"}`
     * —— `16390 = 0x3FFE`（细节码）、`32896 = 0x8080`（分组模块的通用错误标记）。
     *
     * @return 错误码文本；**不是错误帧 ⇒ null**。
     */
    fun errorCodeOf(frame: HuaweiFrame): String? {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes) ?: return null
        val raw = HuaweiTlvCodec.find(tlvs, 0x01)?.value ?: return null
        val text = String(
            raw,
            0,
            if (raw.isNotEmpty() && raw[raw.size - 1] == 0.toByte()) raw.size - 1 else raw.size,
            Charsets.UTF_8,
        )
        val obj = HuaweiJson.parse(text) ?: return null
        return obj.obj("payload")?.str("errorCode") ?: obj.str("groupErrorMsg")
    }

    /**
     * 解析 **step2 响应**（JSON 明文）。
     */
    fun parseStep2Response(frame: HuaweiFrame): HuaweiStep2Response {
        val json = parseJson(frame)
        groupError(json)?.let {
            throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "手表拒绝握手：" + it)
        }
        val payload = json.obj("payload")
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "step2 响应缺少 payload")
        val returnCodeMac = payload.str("returnCodeMac")?.hexToBytes()
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "step2 响应缺少 returnCodeMac")
        return HuaweiStep2Response(
            returnCodeMac = returnCodeMac,
            peerAuthId = payload.str("peerAuthId")?.hexToBytes() ?: ByteArray(0),
            operationCode = payload.long("operationCode")?.toInt() ?: 0,
            message = json.long("message")?.toInt() ?: 0,
        )
    }

    /**
     * 解析 **step4 响应**（**不是 JSON** —— TLV 0x01 直接是 appId 字符串）。
     */
    fun parseStep4Response(frame: HuaweiFrame): String {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "step4 响应 TLV 解析失败")
        val appId = HuaweiTlvCodec.findString(tlvs, 0x01)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "step4 响应缺少 appId")
        return appId
    }

    // ------------------------------------------------------------------ 内部

    /** 0x0128 的帧外壳：TLV 0x01 = JSON、0x02 = operationCode、0x03 = requestId（8 B）。 */
    private fun deviceAuthFrame(
        json: HuaweiJsonValue,
        operationCode: Int,
        requestId: ByteArray,
    ): HuaweiFrame {
        val jsonBytes = HuaweiJson.render(json).toByteArray(Charsets.UTF_8)
        // ⚠ **JSON 的结尾 NUL 按 op 分支**：
        //   op=0x02（device-auth 模块）—— **带** NUL（真机抓包：491 字符 + 1 个 0x00 = 492）；
        //   op=0x01（group-manage 模块）—— **不带**（与已跑通的开源实现逐字节一致
        //   ⇒ op=0x01 step1 的帧体 = 689 字节，见 `HuaweiHiChainFirstPairGoldenTest`）。
        val jsonTlvValue = if (operationCode == OPERATION_FIRST_PAIR) {
            jsonBytes
        } else {
            jsonBytes + byteArrayOf(0)
        }
        val tlvs = listOf(
            HuaweiTlv(0x01, jsonTlvValue),
            HuaweiTlv(0x02, byteArrayOf(operationCode.toByte())),
            HuaweiTlv(0x03, requestId),
        )
        return HuaweiFrame(
            command = DEVICE_AUTH_COMMAND,
            payload = huaweiPayload(DEVICE_AUTH_COMMAND, tlvs),
            control = HuaweiFrameControl.SINGLE,
        )
    }

    /** `version` 固定字段。 */
    private fun versionJson(): HuaweiJsonValue.Obj = HuaweiJsonValue.Obj(
        listOf(
            "minVersion" to HuaweiJsonValue.Str(MIN_VERSION),
            "currentVersion" to HuaweiJsonValue.Str(CURRENT_VERSION),
        ),
    )

    /**
     * op=0x01（首配）的**外层** JSON（**字段与顺序固定**，与已跑通的开源实现逐字节一致）。
     *
     * 顺序：`authForm` → `payload` → `groupAndModuleVersion` → `message` → 9 个分组字段。
     *
     * ⚠ **没有 `isDeviceLevel`**（op=0x02 才有）。
     */
    private fun firstPairJson(
        payload: HuaweiJsonValue.Obj,
        message: Int,
        authIdSelf: String,
        requestId: ByteArray,
        identity: HuaweiIdentity,
    ): HuaweiJsonValue.Obj = HuaweiJsonValue.Obj(
        buildList {
            add("authForm" to HuaweiJsonValue.Num(0))
            add("payload" to payload)
            add("groupAndModuleVersion" to HuaweiJsonValue.Str(GROUP_AND_MODULE_VERSION))
            add("message" to HuaweiJsonValue.Num(message.toLong()))
            addAll(firstPairFields(authIdSelf, requestId, identity))
        },
    )

    /** op=0x01（首配）**外层额外字段**（与 `authForm` / `message` 同级）。 */
    private fun firstPairFields(
        authIdSelf: String,
        requestId: ByteArray,
        identity: HuaweiIdentity,
    ): List<Pair<String, HuaweiJsonValue>> = listOf(
        // ⚠ JSON 里是**十进制字符串**（不是 hex！）；TLV 0x03 里才是 8 字节大端
        "requestId" to HuaweiJsonValue.Str(requestIdText(requestId)),
        "groupId" to HuaweiJsonValue.Str(identity.serviceType),
        "groupName" to HuaweiJsonValue.Str(GROUP_NAME),
        "groupOp" to HuaweiJsonValue.Num(2),
        "groupType" to HuaweiJsonValue.Num(256),
        "peerDeviceId" to HuaweiJsonValue.Str(authIdSelf),
        "connDeviceId" to HuaweiJsonValue.Str(authIdSelf),
        "appId" to HuaweiJsonValue.Str(identity.appId),
        "ownerName" to HuaweiJsonValue.Str(""),
    )

    /** `peerAuthId` = **hex(UTF-8(authId))**（大写）。 */
    private fun peerAuthIdHex(authIdSelf: String): String =
        authIdSelf.toByteArray(Charsets.US_ASCII).toHexUpper()

    /**
     * 表侧**明确拒绝**时的原因。
     *
     * - `groupErrorMsg`（真机实测 2026-11-18：`"32896"` = 0x8080）；
     * - `payload.errorCode`（真机实测：step3 表侧回 `{"payload":{"errorCode":"1"}}`）。
     *
     * @return 可读的原因；**没有拒绝标记 ⇒ null**。
     */
    private fun groupError(json: HuaweiJsonValue.Obj): String? {
        val msg = json.str("groupErrorMsg")
        if (msg != null) {
            val code = msg.toIntOrNull()
            val hex = if (code != null) "0x" + code.toString(16) else msg
            return "groupErrorMsg=" + msg + "（" + hex + "）"
        }
        val errorCode = json.obj("payload")?.str("errorCode") ?: return null
        val code = errorCode.toIntOrNull()
        val hex = if (code != null) "0x" + code.toString(16) else errorCode
        return "errorCode=" + errorCode + "（" + hex + "）"
    }

    /** 取出 TLV 0x01 里的 JSON（**去掉结尾 NUL**）。 */
    private fun parseJson(frame: HuaweiFrame): HuaweiJsonValue.Obj {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0128 响应 TLV 解析失败")
        val raw = HuaweiTlvCodec.find(tlvs, 0x01)?.value
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0128 响应缺少 JSON")
        val text = String(raw, 0, if (raw.isNotEmpty() && raw[raw.size - 1] == 0.toByte()) raw.size - 1 else raw.size,
            Charsets.UTF_8)
        return HuaweiJson.parse(text)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0128 响应 JSON 解析失败")
    }
}

/**
 * **step3 的交换材料**（challenge + nonce + encData + 请求帧）。
 *
 * @property frame 要发给手表的 0x0128 step3 请求帧。
 * @property challenge **本地生成**的 16 字节 challenge（step3 响应的 **aad**）。
 * @property nonce 12 字节 GCM 的 IV。
 * @property encData 32 字节（ct(16) ‖ tag(16)）。
 */
data class HuaweiStep3Exchange(
    val frame: HuaweiFrame,
    val challenge: ByteArray,
    val nonce: ByteArray,
    val encData: ByteArray,
)

/**
 * **step4 的交换材料**（nonce + encResult + 请求帧）。
 *
 * @property frame 要发给手表的 0x0128 step4 请求帧。
 * @property nonce 12 字节 GCM 的 IV。
 * @property encResult 20 字节（ct(4) ‖ tag(16)）。
 */
data class HuaweiStep4Exchange(
    val frame: HuaweiFrame,
    val nonce: ByteArray,
    val encResult: ByteArray,
)

/** 0x0133 协商的结果。 */
data class HuaweiNegotiationResult(
    /** 设备 authId（**64 个 ASCII 十六进制字符**）。 */
    val deviceAuthId: String,
    /** 设备蓝牙 MAC（ASCII，如 `24:81:C7:5E:80:2D`）。 */
    val deviceBtMac: String,
    /** 认证模式（真机 4 = HiChain3）。 */
    val authMode: Int,
    /** 子模式（真机 2）。 */
    val subMode: Int,
    /** 支持类型（真机 1）。 */
    val supportType: Int,
    /** 绑定状态（真机 0 = 不需要系统级配对）。 */
    val bondState: Int,
)

/** 0x0128 step1 响应的内容。 */
data class HuaweiStep1Response(
    /** 表侧随机盐（`isoSalt`，16 B）。 */
    val randPeer: ByteArray,
    /** 表侧给的 token（32 B）—— **KDF 链的自检目标**。 */
    val token: ByteArray,
    /** 表侧 authId（**hex 解码后**的 ASCII 字节）。 */
    val peerAuthId: ByteArray,
    val peerUserType: Int,
    val operationCode: Int,
    val message: Int,
)

/** 0x0128 step2 响应的内容。 */
data class HuaweiStep2Response(
    /** `returnCodeMac`（32 B）—— **KDF 链的第二个自检目标**。 */
    val returnCodeMac: ByteArray,
    val peerAuthId: ByteArray,
    val operationCode: Int,
    val message: Int,
)

/** 字节数组 → 小写 hex 字符串。 */
internal fun ByteArray.toHex(): String =
    joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }

/**
 * 字节数组 → 小写 hex，**最多 [maxBytes] 个字节**（超出截断）。
 *
 * ⚠ 审查修复：日志里原先写 `payload.toHex().take(1800)` —— 先把整包（最大 100 KB）
 *   生成 2 倍长的字符串再截断，是无谓分配；这里**先截字节再编码**。
 */
internal fun ByteArray.toHex(maxBytes: Int): String {
    val end = minOf(size, maxBytes)
    return (0 until end).joinToString("") { index -> "%02x".format(this[index].toInt() and 0xFF) }
}

/**
 * 字节数组 → **大写** hex 字符串（**JSON 里的十六进制用大写** —— 真机抓包如此：
 * `isoSalt` / `seed` / `token` / `nonce` / `encResult` / `serviceType` / `peerAuthId` 全是大写）。
 */
internal fun ByteArray.toHexUpper(): String =
    joinToString("") { byte -> "%02X".format(byte.toInt() and 0xFF) }

/** hex 字符串 → 字节数组（**非法 hex ⇒ null**）。 */
internal fun String.hexToBytes(): ByteArray? {
    if (length % 2 != 0) return null
    val out = ByteArray(length / 2)
    for (index in out.indices) {
        val byte = substring(index * 2, index * 2 + 2).toIntOrNull(16) ?: return null
        out[index] = byte.toByte()
    }
    return out
}
