package com.gohiking.core.wearable.driver.huawei

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.DeviceConnectionException
import com.gohiking.core.wearable.driver.DeviceSession
import com.gohiking.core.wearable.driver.DeviceTransport
import com.gohiking.core.wearable.driver.HealthDriver
import com.gohiking.core.wearable.driver.bt.BondedDeviceMeta
import com.gohiking.core.wearable.driver.ble.ConnectTimeouts
import com.gohiking.core.wearable.driver.rfcomm.AndroidRfcommTransport
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import javax.inject.Inject

/**
 * **华为专有协议驱动**（HUAWEI Watch GT 3 Pro）。
 *
 * - 承载 = **经典蓝牙 RFCOMM**（目标机实测**在 BLE GATT 上不可用**：连接 30 s 超时、服务目录全空）；
 * - 鉴权 = **HiChain3**（0x0101 响应 TLV7 = 4）；
 * - 认证 = **不需要**华为云 / 账号 API / APK 签名校验（pin code 由手表回传）。
 *
 * ⚠ **认领失败前必须释放传输层**（[RfcommTransport.close]）—— SPI 的契约：
 * 否则注册表接着试别的驱动时，这台设备的 RFCOMM 连接还占着（**单连接资源**）。
 *
 * ⚠ **本驱动只打通链路**：业务命令的语义**尚未确证**（真实载荷从未解密过）
 * ⇒ 会话**不产出猜出来的样本**（PRD 红线：数据不编造）。
 */
class HuaweiHealthDriver(
    private val channelFactory: HuaweiChannelFactory,
    private val localIdentityProvider: () -> HuaweiLocalIdentity,
) : HealthDriver {

    /**
     * Hilt 注入入口（生产路径）：真机走 **RFCOMM**，本机身份从系统取。
     */
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        channelFactory = HuaweiChannelFactory.rfcomm(context),
        localIdentityProvider = { HuaweiLocalIdentity.of(context) },
    )

    override val vendorId: String = VENDOR_ID

    /** 华为手表走**经典蓝牙**（不是 BLE）⇒ 注册表据此剪枝与分组。 */
    override val transport: DeviceTransport = DeviceTransport.RFCOMM

    /**
     * **认领提示**：名字（忽略大小写）含 `watch` / `gt` / `band` ⇒ 100。
     *
     * ⚠ **只用于排序，绝不作为过滤** —— 名字缺失 / 改名时仍要能认领。
     */
    override fun claimHint(meta: BondedDeviceMeta): Int {
        val name = meta.name?.lowercase() ?: return 0
        return if (CLAIM_NAME_FRAGMENTS.any { name.contains(it) }) CLAIM_HINT_SCORE else 0
    }

    /**
     * 连接并建立会话（**认领本设备**）。
     *
     * @throws DeviceConnectionException 连接 / 握手失败（带 [DeviceReason]）。
     */
    override suspend fun connect(device: HealthDevice): DeviceSession {
        val address = device.identity?.address
            ?: throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "设备没有地址")
        val identity = localIdentityProvider()
        Timber.i("wearable.huawei.step connect address=%s", address)
        val channel = channelFactory.open(address)
        return try {
            val result = HuaweiHandshake(
                channel = channel,
                localAuthId = identity.authId,
                localDeviceName = identity.deviceName,
            ).handshake()
            Timber.i("wearable.huawei.step done")
            HuaweiSession(
                device = device,
                channel = channel,
                keys = result.keys,
            )
        } catch (e: Throwable) {
            // ⚠ **认领失败前必须释放传输层**（否则下一次试别的驱动会连不上）
            channel.close()
            Timber.w(e, "wearable.huawei.fail 握手失败")
            throw e
        }
    }

    companion object {

        /** 驱动标识（**唯一口径**：驱动、会话与编排层都用它）。 */
        const val VENDOR_ID: String = "huawei-watch"

        /** 认领提示用的名字片段（忽略大小写）。 */
        val CLAIM_NAME_FRAGMENTS: List<String> = listOf("watch", "gt", "band")

        /** 认领提示的分数（> 0 = 「更可能是我」）。 */
        const val CLAIM_HINT_SCORE: Int = 100
    }
}

/**
 * **本机身份**（HiChain 握手要用）。
 *
 * @property authId 本机 authId（**16 个 ASCII 字符**；**必须跨会话稳定** ⇒ 重连才认得出）。
 * @property deviceName 本机设备名（UTF-8；进 0x0133 请求的 TLV 0x07）。
 */
data class HuaweiLocalIdentity(
    val authId: String,
    val deviceName: String,
) {
    companion object {

        /** authId 的长度（**真机是 16 个 ASCII 字符**）。 */
        const val AUTH_ID_LENGTH: Int = 16

        /**
         * authId 的**盐**（⚠ **关键**：不加盐会与其它 App 撞车）。
         *
         * ## 为什么必须加盐（2026-11-18 真机抓包实证）
         *
         * 华为运动健康发的 step1 请求里 `peerAuthId` = **`365ef28a15e17329`**；
         * 而**不加盐**的 `SHA-256(ANDROID_ID)` 前 16 位**恰好也是这个值**
         * ⇒ **两个 App 在这台设备上算出同一个 peer 身份**。
         *
         * ⇒ 后果实测为：手表那边这个 peer **已经绑定着华为运动健康**，
         * 我们却拿同一个 `peerAuthId` 去发「首配」⇒ **状态自相矛盾 ⇒ 手表静默丢弃**
         * （一个字节都不回；换成 op=2 则被挡在分组检查上，回 `groupErrorMsg 32896`）。
         *
         * ⚠ 这台设备上的 `ANDROID_ID` **没有按应用签名隔离** ⇒ 光靠 `ANDROID_ID` 不够，
         * **必须显式加应用自己的盐**。
         */
        const val AUTH_ID_SALT: String = "gohiking"

        /**
         * 从系统派生本机身份（**不依赖华为账号**）。
         *
         * - `authId` = `SHA-256(ANDROID_ID + 盐)` 的前 16 个十六进制字符 ⇒ **跨会话稳定**
         *   （重连时手表要认得出同一个 peerAuthId ⇒ **不能每次随机**），
         *   且**与其它 App 不同**（见 [AUTH_ID_SALT]）；
         * - `deviceName` = `Build.MODEL`。
         *
         * ⚠ **真机上若与手表已有的绑定记录不一致**（例如手表侧存的是华为账号体系的 authId），
         * 需要换成那一套 ⇒ 届时以真机验证为准（**这是 T3 真机复测的检查点**）。
         */
        @SuppressLint("HardwareIds")
        fun of(context: Context): HuaweiLocalIdentity {
            // ⚠ `ANDROID_ID` 只作本地稳定句柄用，**不导出、不上传**（PRD §9.5）。
            val androidId = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            }.getOrNull().orEmpty()
            return HuaweiLocalIdentity(
                authId = authIdOf(androidId),
                deviceName = Build.MODEL ?: "Android",
            )
        }

        /**
         * 由 `ANDROID_ID` 派生 peer 身份（**纯函数** ⇒ 可 JVM 单测）。
         *
         * ⚠ **加了盐**（见 [AUTH_ID_SALT]）⇒ 不会与其它 App 算出同一个 peer 身份。
         */
        fun authIdOf(androidId: String): String {
            val salted = androidId + AUTH_ID_SALT
            val digest = HuaweiCrypto.sha256(salted.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
                .take(AUTH_ID_LENGTH)
        }
    }
}

/**
 * **通道工厂**（**抽成接口 ⇒ JVM 可测**；真机实现走 RFCOMM）。
 */
fun interface HuaweiChannelFactory {

    /**
     * 打开到某台设备的通道。
     *
     * @throws DeviceConnectionException 地址非法 / 适配器缺失 / RFCOMM 连不上。
     */
    suspend fun open(address: String): HuaweiChannel

    companion object {

        /**
         * 真机实现：**经典蓝牙 RFCOMM**。
         *
         * ⚠ **连不上 ⇒ `DEVICE_NOT_POWERED`** —— ⚠ **不要**用 `NOT_BOUND_TO_THIS_PHONE`：
         * 真机实测「已配对但离线」也走这条路 ⇒ 报「绑在别的手机上」会把用户**误导**
         * （而手机就是这台）。
         */
        fun rfcomm(context: Context): HuaweiChannelFactory = HuaweiChannelFactory { address ->
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: throw DeviceConnectionException(DeviceReason.UNSUPPORTED, "没有蓝牙适配器")
            val device = try {
                adapter.getRemoteDevice(address)
            } catch (e: IllegalArgumentException) {
                throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "蓝牙地址非法")
            }
            val transport = AndroidRfcommTransport(context, device)
            val connected = transport.connect(ConnectTimeouts.RFCOMM_CONNECT_MS)
            if (!connected) {
                transport.close()
                Timber.w("wearable.huawei.fail RFCOMM 连接失败")
                throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "RFCOMM 连接失败")
            }
            HuaweiRfcommChannel(transport)
        }
    }
}
