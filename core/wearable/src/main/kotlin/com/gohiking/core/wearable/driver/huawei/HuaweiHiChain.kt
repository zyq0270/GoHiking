package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException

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
 * TLV 布局：`0x01` = JSON（**NUL 结尾**）、`0x02` = operationCode（1 字节）、`0x03` = requestId（8 字节）。
 *
 * ⚠ **JSON 的字段顺序逐步不同**（真机抓包：step1/step2 是 `authForm,payload,message,...`，
 * step4 是 `payload,message,authForm,...`）⇒ 本实现**逐步固定顺序**，不靠通用序列化。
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
     * ⚠⚠ **必须用本 App 自己的包名**（2026-11-18 真机实测订正）：
     *
     * 官方 App 用 `com.huawei.health`，**但** `groupId = SHA256("health_group_name|" + appId)`
     * ⇒ 用官方的 appId ＝ **往华为运动健康已经拥有的那个分组里塞自己**
     * ⇒ 表侧把我们的 op=0x01 首配请求**静默丢弃**（实测：表 90 s 内一个字节都不回）。
     *
     * ⇒ 用我们自己的 appId ⇒ 拿到**自己的分组**，与官方 App **共存**
     * （HiChain3 的设计本意就是「一组设备可被多个 peer 共享」）。
     */
    const val APP_ID: String = "com.gohiking.app"

    /**
     * `serviceType`（**== `groupId`**）= `SHA256("health_group_name|" + appId)` 大写 hex。
     *
     * | appId | groupId == serviceType |
     * |---|---|
     * | `com.huawei.health`（官方） | `7B0BC0CBCE474F6C238D9661C63400B797B166EA7849B3A370FC73A9A236E989` |
     * | `com.gohiking.app`（我们） | `88EB5D5049D0840F329D1308B1FF75B9AE9C06ECAE33BA6333C61B9E11ED2103` |
     *
     * ⚠ **改了 [APP_ID] 必须同步改这里**（公式由 `HuaweiDeviceAuthFrameTest` 钉死）。
     */
    const val SERVICE_TYPE: String =
        "88EB5D5049D0840F329D1308B1FF75B9AE9C06ECAE33BA6333C61B9E11ED2103"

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
     * @param randSelf 本机随机盐（16 B ⇒ JSON 里是 **32 个 hex 字符**）。
     * @param seed 本机随机种子（32 B ⇒ **64 个 hex 字符**）。
     * @param authIdSelf 本机 authId（ASCII ⇒ JSON 里是 **它的 hex 字符串**）。
     * @param operationCode 0x01 首配 / 0x02 绑定复连。
     * @param requestId 8 字节 requestId（JSON 外层 `requestId` 字符串 = 它的 hex）。
     */
    fun step1RequestFrame(
        randSelf: ByteArray,
        seed: ByteArray,
        authIdSelf: String,
        operationCode: Int,
        requestId: ByteArray,
        identity: HuaweiIdentity = HuaweiIdentity.DEFAULT,
    ): HuaweiFrame {
        val payload = HuaweiJsonValue.Obj(
            listOf(
                "isoSalt" to HuaweiJsonValue.Str(randSelf.toHexUpper()),
                "peerAuthId" to HuaweiJsonValue.Str(authIdSelf.toByteArray(Charsets.US_ASCII).toHexUpper()),
                "operationCode" to HuaweiJsonValue.Num(operationCode.toLong()),
                "seed" to HuaweiJsonValue.Str(seed.toHexUpper()),
                "peerUserType" to HuaweiJsonValue.Num(PEER_USER_TYPE.toLong()),
                "pkgName" to HuaweiJsonValue.Str(PKG_NAME),
                "serviceType" to HuaweiJsonValue.Str(identity.serviceType),
                "keyLength" to HuaweiJsonValue.Num(KEY_LENGTH.toLong()),
                "version" to versionJson(),
            ),
        )
        val json = HuaweiJsonValue.Obj(
            buildList {
                add("authForm" to HuaweiJsonValue.Num(0))
                add("payload" to payload)
                add("message" to HuaweiJsonValue.Num(messageNumber(1, operationCode).toLong()))
                add("groupAndModuleVersion" to HuaweiJsonValue.Str(GROUP_AND_MODULE_VERSION))
                add("isDeviceLevel" to HuaweiJsonValue.Bool(false))
                if (operationCode == OPERATION_FIRST_PAIR) {
                    addAll(firstPairFields(authIdSelf, requestId, identity))
                }
            },
        )
        return deviceAuthFrame(json, operationCode, requestId)
    }

    /**
     * 0x0128 **step2** 请求帧（JSON 明文）：`peerAuthId` + `token`。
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
                "peerAuthId" to HuaweiJsonValue.Str(authIdSelf.toByteArray(Charsets.US_ASCII).toHexUpper()),
                "token" to HuaweiJsonValue.Str(token.toHexUpper()),
                "version" to versionJson(),
            ),
        )
        val json = HuaweiJsonValue.Obj(
            buildList {
                add("authForm" to HuaweiJsonValue.Num(0))
                add("payload" to payload)
                add("message" to HuaweiJsonValue.Num(messageNumber(2, operationCode).toLong()))
                add("groupAndModuleVersion" to HuaweiJsonValue.Str(GROUP_AND_MODULE_VERSION))
                add("isDeviceLevel" to HuaweiJsonValue.Bool(false))
                if (operationCode == OPERATION_FIRST_PAIR) {
                    addAll(firstPairFields(authIdSelf, requestId, identity))
                }
            },
        )
        return deviceAuthFrame(json, operationCode, requestId)
    }

    /**
     * 0x0128 **step3** 请求帧（**仅 op=0x01 首配**；op=0x02 跳过这一步）。
     *
     * ⚠ **字段顺序未经真机验证**（抓包只有 op=0x02，而 op=0x02 不走 step3）⇒
     * 这里沿用 step1 的外层顺序。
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
        val json = HuaweiJsonValue.Obj(
            buildList {
                add("authForm" to HuaweiJsonValue.Num(0))
                add("payload" to payload)
                add("message" to HuaweiJsonValue.Num(messageNumber(3, operationCode).toLong()))
                add("groupAndModuleVersion" to HuaweiJsonValue.Str(GROUP_AND_MODULE_VERSION))
                add("isDeviceLevel" to HuaweiJsonValue.Bool(false))
                addAll(firstPairFields(authIdSelf, requestId, identity))
            },
        )
        return deviceAuthFrame(json, operationCode, requestId)
    }

    /**
     * 0x0128 **step4** 请求帧（JSON 明文）：`nonce` + `encResult` + `operationCode`。
     *
     * ⚠ **外层字段顺序与 step1/step2 不同**（真机抓包：`payload,message,authForm,groupAndModuleVersion`，
     * **且没有 `isDeviceLevel`**）⇒ 这里**逐字节照抄抓包**。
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
        val json = HuaweiJsonValue.Obj(
            buildList {
                add("payload" to payload)
                add("message" to HuaweiJsonValue.Num(messageNumber(4, operationCode).toLong()))
                add("authForm" to HuaweiJsonValue.Num(0))
                add("groupAndModuleVersion" to HuaweiJsonValue.Str(GROUP_AND_MODULE_VERSION))
                if (operationCode == OPERATION_FIRST_PAIR) {
                    addAll(firstPairFields(authIdSelf, requestId, identity))
                }
            },
        )
        return deviceAuthFrame(json, operationCode, requestId)
    }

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

    /** 0x0128 的帧外壳：TLV 0x01 = JSON（NUL 结尾）、0x02 = operationCode、0x03 = requestId（8 B）。 */
    private fun deviceAuthFrame(
        json: HuaweiJsonValue,
        operationCode: Int,
        requestId: ByteArray,
    ): HuaweiFrame {
        val jsonBytes = HuaweiJson.render(json).toByteArray(Charsets.UTF_8) + byteArrayOf(0)
        val tlvs = listOf(
            HuaweiTlv(0x01, jsonBytes),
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

    /** op=0x01（首配）**外层额外字段**（与 `authForm` / `message` 同级）。 */
    private fun firstPairFields(
        authIdSelf: String,
        requestId: ByteArray,
        identity: HuaweiIdentity,
    ): List<Pair<String, HuaweiJsonValue>> = listOf(
        "requestId" to HuaweiJsonValue.Str(requestId.toHexUpper()),
        "groupId" to HuaweiJsonValue.Str(identity.serviceType),
        "groupName" to HuaweiJsonValue.Str(GROUP_NAME),
        "groupOp" to HuaweiJsonValue.Num(2),
        "groupType" to HuaweiJsonValue.Num(256),
        "peerDeviceId" to HuaweiJsonValue.Str(authIdSelf),
        "connDeviceId" to HuaweiJsonValue.Str(authIdSelf),
        "appId" to HuaweiJsonValue.Str(identity.appId),
        "ownerName" to HuaweiJsonValue.Str(""),
    )

    /**
     * 表侧**明确拒绝**时的原因（真机实测 2026-11-18：`{"groupErrorMsg":"32896"}` = 0x8080）。
     *
     * @return 可读的原因；**没有拒绝标记 ⇒ null**。
     */
    private fun groupError(json: HuaweiJsonValue.Obj): String? {
        val msg = json.str("groupErrorMsg") ?: return null
        val code = msg.toIntOrNull()
        val hex = if (code != null) "0x" + code.toString(16) else msg
        return "groupErrorMsg=" + msg + "（" + hex + "）"
    }

    /** 取出 TLV 0x01 里的 JSON（**去掉结尾 NUL**）。 */
    private fun parseJson(frame: HuaweiFrame): HuaweiJsonValue.Obj {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0128 响应 TLV 解析失败")
        val raw = HuaweiTlvCodec.find(tlvs, 0x01)?.value
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0128 响应缺少 JSON")
        val text = String(raw, 0, if (raw.isNotEmpty() && raw[raw.size - 1] == 0.toByte()) raw.size - 1 else raw.size, Charsets.UTF_8)
        return HuaweiJson.parse(text)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0128 响应 JSON 解析失败")
    }
}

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
