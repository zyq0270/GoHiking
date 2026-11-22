package com.gohiking.core.wearable.driver.huawei

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.DeviceConnectionException
import com.gohiking.core.wearable.driver.DeviceCredential
import com.gohiking.core.wearable.driver.DeviceCredentialSource
import com.gohiking.core.wearable.driver.DeviceSession
import com.gohiking.core.wearable.driver.DeviceTransport
import com.gohiking.core.wearable.driver.HealthDriver
import com.gohiking.core.wearable.driver.bt.BondedDeviceMeta
import com.gohiking.core.wearable.driver.ble.ConnectTimeouts
import com.gohiking.core.wearable.driver.rfcomm.AndroidRfcommTransport
import com.gohiking.core.wearable.driver.huawei.sleep.HuaweiSleepLog
import com.gohiking.core.wearable.driver.huawei.sleepflow.HuaweiSleepCoordinator
import com.gohiking.core.wearable.driver.huawei.sleepflow.HuaweiSleepRequest
import com.gohiking.core.wearable.sleepflow.SleepNightSink
import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.sleep.SleepDiagnosticsReport
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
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
    /**
     * **长期凭据的来源**（编排层从本机 DataStore 取 authCode）。
     *
     * ⚠ **驱动不碰 DataStore**（依赖方向是 `core:data → core:wearable`）⇒ 由编排层实现本接口。
     * ⚠ 取到 ⇒ **只跑 op=0x02**（表侧会拒第二次首配）；取不到 ⇒ 跑 op=0x01 首配。
     */
    private val credentialSource: DeviceCredentialSource = DeviceCredentialSource.NONE,
    /**
     * **华为账号 ID 的来源**（关联收尾的 `0x1A05` / `0x1A01` 用）。
     *
     * ⚠ **默认 [HuaweiAccountIdSource.NONE]**（= 没登录）：`0x1A05` 照发（官方的「没登录」形态），
     * `0x1A01` 整条不发。数据层接进来之前**保持无账号**，**不编造账号**。
     *
     * ⚠⚠ **审查修复：SPC-1-04 / SPC-7-02** —— 原先是裸 lambda `() -> String?`
     *   ⇒ 生产 Hilt 构造只能**写死 `{ null }`** ⇒ **账号录入链路不可达**
     *   ⇒ 改成**接口**（与「长期凭据」[DeviceCredentialSource] 同构）⇒ 由编排层接上。
     */
    private val accountIdSource: HuaweiAccountIdSource = HuaweiAccountIdSource.NONE,
    /**
     * **设备信息台**（把「型号 / 固件 / 序列号 / 已验证的能力」送到界面层）。
     *
     * ⚠ 默认值 = 一个**独立的**实例（测试用）⇒ 生产路径走 Hilt 注入的**单例**。
     */
    private val deviceInfoHub: HuaweiDeviceInfoHub = HuaweiDeviceInfoHub(),
    /**
     * **协议级截止时间**（PRD `F-WEAR-50`）。
     *
     * ⚠⚠ **默认不用协程的 `withTimeout`** —— 它把定时任务挂在**全局唯一**的
     * `kotlinx.coroutines.DefaultExecutor` 线程上 ⇒ 那根线程被第三方 SDK 卡住时
     * （真机实测 342.9 s）**全 App 的超时一起失效** ⇒ 协议截止时间必须**自带定时线程**。
     *
     * ⚠ **可注入** ⇒ 单测能换成**虚拟时钟**实现。
     */
    private val deadline: HuaweiDeadline = HuaweiDeadline.Default,
    /**
     * **文件传输的落盘目录**（睡眠文件等**原始字节**落在这里）。
     *
     * ⚠ **null = 不落盘**（只进日志）⇒ 单测默认走这条。
     * ⚠ 生产路径给的是 `context.filesDir/wearable-huawei`
     *   ⇒ **进 App 私有目录**（不用外部存储权限 ⇒ 不用申请权限）。
     */
    private val fileOutputDir: File? = null,
    /**
     * **睡眠夜的出口**（`core:wearable` → `core:data` 的**唯一**通道）。
     *
     * ⚠⚠ **依赖方向**：驱动**不许** import `core:data`（方向是 `core:data → core:wearable`）
     *   ⇒ ⇒ 驱动只把夜**交出去**，由数据层接住并落库（实现见 `core/data/impl/sleep/SleepRepositorySink.kt`）；
     * ⚠ **默认空出口**（什么都不做）⇒ 单测 / 不想落库时用它。
     */
    private val sleepSink: SleepNightSink = SleepNightSink.NONE,
    /**
     * **「文件名命令」（`0x0A01`）要不要发** —— **实例级、不可变**（⚠ **默认关**）。
     *
     * ⚠⚠ **审查修复：STD-1-01** —— 原先是 **companion object 里的全局 `var`**
     *   ⇒ ⇒ 违反 DEV §1.2「禁用 `object` 单例中的可变字段」
     *   ⇒ ⇒ **改成构造参数（实例级、不可变）** ⇒ ⇒ 真机要切就改这一处默认值
     *   （[HuaweiFileTransfer.FILE_NAME_COMMAND_ENABLED_DEFAULT]）或运行时用
     *   [HuaweiSession.setFileNameCommandEnabled]。
     */
    private val fileNameCommandEnabled: Boolean =
        HuaweiFileTransfer.FILE_NAME_COMMAND_ENABLED_DEFAULT,
    /**
     * ⭐ **文件传输探针**（service 10 / 44 的「哪条命令 / 哪个载荷被表接受」）**要不要跑**。
     *
     * ⚠⚠ **审查修复：STD-1-12** —— **默认关**（原先默认 `true` ⇒ 发布版每进程首连
     *   都会向表发 ~16 条**未确证**命令 ⇒ ⇒ 实验性代码不该随发布走）。
     *
     * ⚠ **可注入**（构造参数）⇒ ⇒ 单测**显式打开**即可；生产**默认关**。
     *
     * ⚠⚠ **审查修复：STD-1-01** —— 它**本来就是实例字段**（⚠ 不是 companion 里的全局 `var`）
     *   ⇒ ⇒ 这里只是把它**提升为构造参数**（⇒ 单测不用先建对象再改字段）。
     */
    var fileTransferProbeEnabled: Boolean = FILE_TRANSFER_PROBE_ENABLED_DEFAULT,
    /**
     * ⭐⭐ **生产取文件要不要走 service 44 一族**（`0x2C01`）—— **实例级、不可变**（⚠ **默认关**）。
     *
     * ⚠⚠ **审查修复：D-149 / SPC-1-02** —— 原先只要表侧 `0x0131` 的「新睡眠文件协议」位为真
     *   就**自动切族** ⇒ ⇒ 但 **service 44 整族只确证了 `0x2C01` 这一条命令**
     *   （块阶段的命令号**从未探过**）⇒ ⇒ 自动切 ⇒ 生产发的是「**service 44 首命令 +
     *   service 10 后续命令**」的**混族序列** ⇒ ⇒ 表侧大概率不认 ⇒ ⇒ **睡眠文件取不到**；
     *   ⇒ 且真机已读到 `flags=0x0e ⇒ newFile=true` ⇒ **这条路径就是生产默认路径** ⇒ 风险**必现**。
     *
     * ⇒ ⇒ 改成**显式开关、默认关**（与探针、「文件名命令」同一套「未确证能力默认关」口径）
     *   ⇒ ⇒ **要开就显式开**（单测 / 真机确认后）。
     */
    private val fileProtocol44Enabled: Boolean =
        HuaweiFileTransfer.FILE_PROTOCOL_44_ENABLED_DEFAULT,
) : HealthDriver {

    /**
     * Hilt 注入入口（生产路径）：真机走 **RFCOMM**，本机身份从系统取。
     */
    @Inject
    constructor(
        @ApplicationContext context: Context,
        credentialSource: DeviceCredentialSource,
        accountIdSource: HuaweiAccountIdSource,
        deviceInfoHub: HuaweiDeviceInfoHub,
        sleepSink: SleepNightSink,
    ) : this(
        channelFactory = HuaweiChannelFactory.rfcomm(context),
        localIdentityProvider = { HuaweiLocalIdentity.of(context) },
        credentialSource = credentialSource,
        // ⚠ 审查修复：SPC-1-04 / SPC-7-02 —— 账号来源由**编排层**（`:core:data`）提供
        //   （从 DataStore 读用户手动录入的账号 ID）⇒ 拿不到就**保持无账号**（不编造账号）。
        accountIdSource = accountIdSource,
        deviceInfoHub = deviceInfoHub,
        // ⚠ 睡眠文件等**原始字节**落在 App 私有目录（**不用外部存储权限**）
        fileOutputDir = File(context.filesDir, FILE_OUTPUT_DIR_NAME),
        // ⚠ 睡眠夜的出口（**数据层实现** ⇒ 驱动只管交出去）
        sleepSink = sleepSink,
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
     * ## ⚠ 重连分流（authCode 持久化）
     *
     * ```
     * 读本机持久化的 authCode（编排层给）
     * ├─ 有 ⇒ **只跑 op=0x02**（PSK = HMAC(authCode, seed)）—— 表侧会拒第二次首配
     * └─ 无 ⇒ 跑 op=0x01 首配 ⇒ **产出 authCode**（交给编排层持久化）⇒ 再跑 op=0x02
     * ```
     *
     * @throws DeviceConnectionException 连接 / 握手失败（带 [DeviceReason]）。
     */
    override suspend fun connect(device: HealthDevice): DeviceSession {
        val address = device.identity?.address
            ?: throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "设备没有地址")
        val identity = localIdentityProvider()
        // ⚠ **编排层给的长期凭据**（本机持久化的 authCode）—— 只在内存里过一下，**不打日志**
        val known = credentialSource.credentialOf(device.deviceId)
            ?.takeIf { credential -> credential.secret.size == HuaweiHiChain.AUTH_CODE_BYTES }
        if (known != null) {
            Timber.i("wearable.huawei.step 已有本机凭据 ⇒ 走 op=0x02 认证（不重跑首配）")
        }
        Timber.i("wearable.huawei.step connect address=%s", address)
        val channel = channelFactory.open(address)
        return try {
            val result = HuaweiHandshake(
                channel = channel,
                localAuthId = identity.authId,
                localDeviceName = identity.deviceName,
                // ⚠ **有 ⇒ 握手里跳过 op=0x01**（只跑 op=0x02）
                knownAuthCode = known?.secret,
                // ⚠⚠ **握手阶段也必须用自有的截止时间**（PRD `F-WEAR-50`）
                //   —— `withTimeout` 挂在全局 `kotlinx.coroutines.DefaultExecutor` 上
                //   ⇒ 那根线程被卡住时（真机 342.9 s）**握手也会挂**。
                deadline = deadline,
            ).handshake()
            Timber.i("wearable.huawei.step done")
            val session = HuaweiSession(
                device = device,
                channel = channel,
                keys = result.keys,
                // ⚠ **新签发的 authCode**（只有首配才有）⇒ 交给编排层持久化
                issuedCredential = result.issuedAuthCode?.let { code ->
                    DeviceCredential(deviceId = device.deviceId, secret = code)
                },
                // ⚠ 同一个截止时间实现 ⇒ 会话层与驱动层**共用**一根定时线程
                deadline = deadline,
                // ⚠ 睡眠文件等**原始字节**的落盘目录（**null = 只进日志**）
                fileOutputDir = fileOutputDir,
                // ⚠⚠ **「文件名命令」（`0x0A01`）发不发**（**默认关** = 官方睡眠路径）
                fileNameCommandEnabled = fileNameCommandEnabled,
            )
            // ⚠ **关联收尾**：握手只完成认证；不发这串命令，手表会一直停在
            //   「打开华为运动健康，扫描手表上的二维码添加设备」的配对界面。
            //   **失败绝不阻断连接**（能收到数据比收尾成功更重要）。
            try {
                // ⚠⚠ 用**自有的截止时间**（不是 `withTimeout`）—— 后者挂在全局
                //   `kotlinx.coroutines.DefaultExecutor` 上 ⇒ 那根线程被卡住时
                //   **超时也会失效**（真机实测：20 s 超时迟了 343.5 s 才触发）。
                // ⚠ 超时是**预期分支** ⇒ 返回 `null` ⇒ **不抛异常、不阻断连接**。
                val outcomes = deadline.within(ASSOCIATION_TIMEOUT_MS, "收尾兜底") {
                    session.runAssociation(
                        // ⚠ 审查修复：SPC-1-04 / SPC-7-02 —— 账号由**编排层**给的来源查
                        //   （取不到 ⇒ null ⇒ `0x1A05` 走官方的「没登录」形态、`0x1A01` 整条不发）。
                        accountId = accountIdSource.accountIdOf(device.deviceId),
                        deviceName = identity.deviceName,
                    )
                }
                if (outcomes == null) {
                    Timber.w(
                        "wearable.huawei.deadline 收尾兜底超时（%d ms）⇒ 放弃收尾（不阻断连接）",
                        ASSOCIATION_TIMEOUT_MS,
                    )
                } else {
                    val ok = outcomes.count {
                        !it.skipped &&
                            it.resultCode == HuaweiBusinessResponse.RESULT_CODE_SUCCESS
                    }
                    Timber.i("wearable.huawei.tail done steps=%d ok=%d", outcomes.size, ok)
                }
            } catch (e: CancellationException) {
                // ⚠⚠ **取消必须原样透传**（不是「超时」）⇒ 绝不当成失败吞掉
                throw e
            } catch (e: Exception) {
                // ⚠ 超时 / 任意异常都吞掉：连接照常用（链路已通）
                Timber.w(e, "wearable.huawei.fail 关联收尾失败（不阻断连接）")
            }
            // ⚠ **按官方顺序表查能力位图**（`0x0103`）⇒ 拿到**表侧自述**的支持能力。
            //   ⚠ **必须排在取数之前** —— 取数要独占通道（184 块 × 每步 8 s 超时），
            //   排在后面就永远轮不到（2026-11-19 真机实测踩过）。
            //   ⚠ **只打日志、不发布到界面**（界面只认「我们真的取到了东西」⇒ 绝不谎报能力）。
            //
            // ⚠⚠ **日志必须打在 `withTimeout` 的 lambda **之外**（2026-11-19 真机踩过）：
            //   `Timber.i` 的 tag 取自「调用栈里第一个非 timber 帧」⇒ 写在 lambda 里，
            //   那一帧是**合成的 lambda 类**（形如 `HuaweiHealthDriver$connect$…`）
            //   ⇒ logcat 的 tag **不是** `HuaweiHealthDriver`
            //   ⇒ 用 `adb logcat -s HuaweiHealthDriver:V` 抓**根本抓不到**这行（误判成「没打日志」）。
            //   ⇒ 这里改成：lambda 里只**取值**，日志在方法体里打（tag 稳定、且异常时也照打）。
            var official: HuaweiCapabilityMap.CapabilityReport? = null
            try {
                // ⚠ 两轮（先 1+7，再官方那 26 个）⇒ 每轮最多 3 s ⇒ 封顶给 4 倍
                // ⚠⚠ 用**自有的截止时间**（不是 `withTimeout`）⇒ 不依赖全局定时器线程
                official = deadline.within(
                    HuaweiSession.CAPABILITY_PROBE_TIMEOUT_MS * 4,
                    "能力位图",
                ) {
                    session.queryOfficialCapabilities()
                }
            } catch (e: CancellationException) {
                // ⚠⚠ **取消必须原样透传**（不是「超时」）⇒ 绝不当成失败吞掉
                throw e
            } catch (e: Exception) {
                Timber.w(e, "wearable.huawei.fail 能力位图查询失败（不阻断连接）")
            }
            Timber.i(
                "wearable.huawei.cap 官方位图：%s",
                official?.let { session.describeOfficialCapabilities(it) } ?: "（无响应）",
            )
            // ⚠ **主动拉一次分钟数据**：华为健康数据**不走实时流**
            //   （官方 App 是「查计数 0x070A → 按块拉 0x070B」）⇒ 只读帧永远等不到心率。
            //   拉到的样本**先放进会话缓冲** ⇒ 上层订阅样本流时立刻能拿到。
            //   ⚠ **失败绝不阻断连接**（与关联收尾同一口径）。
            try {
                // ⚠⚠ 用**自有的截止时间**（不是 `withTimeout`）⇒ 不依赖全局定时器线程
                // ⚠ 超时 ⇒ 返回 `null` ⇒ **不抛异常**（与旧实现的 `withTimeout` 等价：
                //   旧实现抛 `TimeoutCancellationException`，被下面的 catch 吞掉）。
                val fetched = deadline.within(FETCH_TOTAL_TIMEOUT_MS, "取数整轮") {
                    session.fetchRecentSamples()
                }
                if (fetched == null) {
                    Timber.w(
                        "wearable.huawei.deadline 取数整轮超时（%d ms）⇒ 放弃这一轮（不阻断连接）",
                        FETCH_TOTAL_TIMEOUT_MS,
                    )
                } else {
                    session.offerFetchedSamples(fetched)
                }
            } catch (e: CancellationException) {
                // ⚠⚠ **取消必须原样透传**（不是「超时」）⇒ 绝不当成失败吞掉
                throw e
            } catch (e: Exception) {
                Timber.w(e, "wearable.huawei.fail 取数失败（不阻断连接）")
            }
            // ⚠⭐ **睡眠文件下载**（service 10 的「维护 / 文件传输」）——**纯表侧**
            //   （不碰账号、不碰云）⇒ 从表里下载 `sleep_state.bin` / `sleep_data.bin`。
            //   ⚠ **只在表侧自述支持时才试**（官方位图的 `10.10` = `configureMaintenanceGetData`
            //   = 「可取维护数据」**或** `0x0131` 的「新睡眠文件协议」位 ⇒ **两个闸门**）
            //   ⇒ 表侧不放行就**一条都不发**（不浪费时间、不冒险）。
            //   ⚠⚠ **本轮只拿到原始字节** ⇒ **绝不**声明睡眠能力（还没解析出来 ⇒ 声明就是谎报）。
            //   ⚠ 日志**打在 lambda 之外**（`Timber` 的 tag 取自调用栈 ⇒ 写在 lambda 里
            //   ⇒ tag 变成合成的 lambda 类名 ⇒ `adb logcat -s HuaweiHealthDriver:V` 抓不到）。
            val supportsMaintenance =
                official?.caps?.get(HuaweiCapabilityMap.MAINTENANCE_GET_DATA_KEY) == true
            // ⚠⚠⚠ **④ 触发条件放宽**（2026-11-20 oracle 独立复审）
            //
            // ⚠ **旧口径**（只看 `10.10`）⇒ ⇒ **表若不报 `10.10`，探针一步都不跑**
            //   ⇒ ⇒ **service 44（`0x2C01`）那 5 步也可能根本不跑** ⇒ ⇒ 白跑一次真机。
            //
            // ⇒ ⇒ 触发条件改成 **`10.10` == true || `coreSleepNewFileSupport()` == true**
            //   （后者 = `0x0131` 回包里的「新睡眠文件协议」位 ⇒ 真机日志里
            //   `wearable.huawei.file sleepProto flags=0e newFile=true` ⇒ **我们已经读得到**）。
            val supportsNewFileProtocol = session.coreSleepNewFileSupport() == true
            // ⚠⚠⚠ **审查修复：SPC-1-01** —— **生产取文件的闸门**也要放宽
            //
            // ⚠ **旧口径**：闸门只看 `10.10` ⇒ ⇒ 表若只报「新睡眠文件协议」位
            //   ⇒ ⇒ **生产一条命令都不发**（⇒ 新协议位为真时**生产仍走老路 / 什么都不走**）
            //   ⇒ ⇒ 与 PRD `F-WEAR-44` ㉓ ②「哪条路生效由 `configureSupportCoreSleepNewFile`
            //   决定 ⇒ ⇒ 很可能该走『新文件协议』」**不符**。
            //
            // ⇒ ⇒ 闸门改成 **`10.10` == true || `coreSleepNewFileSupport()` == true**
            //   （与**探针**的闸门**同一个口径** ⇒ ⇒ 探针结论**终于能回灌生产**）。
            if (!supportsMaintenance && !supportsNewFileProtocol) {
                Timber.i(
                    "wearable.huawei.file %s=false 且新睡眠文件协议位=false ⇒ 跳过文件下载（表侧不放行）",
                    HuaweiCapabilityMap.MAINTENANCE_GET_DATA_KEY,
                )
            } else {
                // ⚠⚠⚠ **审查修复：D-149 / SPC-1-02** —— **service 44 一族默认关**（显式开关）
                //
                // ⚠ **旧做法**：新睡眠文件协议位为真 ⇒ **自动切族** ⇒ ⇒ 生产发的是
                //   「`0x2C01`（service 44 首命令）+ `0x0A02`/`0x0A03`/…（service 10 后续命令）」
                //   的**混族序列** ⇒ ⇒ **service 44 的块阶段命令号从未探过**
                //   ⇒ ⇒ 表侧大概率不认 ⇒ ⇒ **睡眠文件取不到**；
                //   ⇒ 且真机已读到 `flags=0x0e ⇒ newFile=true` ⇒ **这就是生产默认路径** ⇒ 风险**必现**。
                //
                // ⇒ ⇒ 改成**显式开关**（[fileProtocol44Enabled]，默认关）
                //   ⇒ ⇒ 「**未确证能力默认关**」（与探针、「文件名命令」同一套口径）。
                // ⚠⚠ **闸门仍然放宽**（SPC-1-01 的修复保留）：新协议位为真时**照样尝试下载**
                //   ⇒ ⇒ 失败也只是取不到（不丢数据、不阻断）⇒ 且日志能看出原因。
                val family = HuaweiFileTransfer.fileProtocolFamilyToUse(
                    supportsNewFileProtocol = supportsNewFileProtocol,
                    service44Enabled = fileProtocol44Enabled,
                )
                if (family == HuaweiFileTransfer.HuaweiFileProtocolFamily.SERVICE_44) {
                    session.setFileProtocolFamily(family)
                } else if (supportsNewFileProtocol) {
                    Timber.i(
                        "wearable.huawei.file 新睡眠文件协议位=true ⇒ 但 service 44 整族未确证" +
                            "（块阶段命令号从未探过）⇒ 仍走 service 10（生产默认关；" +
                            "要切请显式打开 fileProtocol44Enabled）",
                    )
                }
                // ⚠⭐ **睡眠原始字节先攒起来**（type → 字节）⇒ 循环结束后**一次性解析**
                //   （state 与 data 要合起来看 ⇒ 不能各解析各的）。
                val sleepFileBytes = mutableMapOf<Int, ByteArray>()
                for (fileType in SLEEP_FILE_TYPES) {
                    var fetched: HuaweiFileFetchResult? = null
                    try {
                        // ⚠⚠ 用**自有的截止时间**（不是 `withTimeout`）⇒ 不依赖全局定时器线程
                        fetched = deadline.within(
                            HuaweiSession.FILE_FETCH_TOTAL_BUDGET_MS + FILE_FETCH_GUARD_MS,
                            "睡眠文件",
                        ) {
                            session.fetchFileChunks(fileType)
                        }
                    } catch (e: CancellationException) {
                        // ⚠⚠ **取消必须原样透传**（不是「超时」）⇒ 绝不当成失败吞掉
                        throw e
                    } catch (e: Exception) {
                        Timber.w(e, "wearable.huawei.fail 睡眠文件传输失败（不阻断连接）")
                    }
                    val result = fetched
                    // ⚠ 攒字节（**空字节不算** ⇒ 没取到就当没有）
                    result?.bytes?.takeIf { it.isNotEmpty() }?.let { sleepFileBytes[fileType] = it }
                    Timber.i(
                        "wearable.huawei.file 汇总 type=%d bytes=%d expect=%d complete=%s path=%s",
                        fileType,
                        result?.bytes?.size ?: 0,
                        result?.expectedSize ?: 0L,
                        result?.complete?.toString() ?: "-",
                        result?.outputPath ?: "-",
                    )
                }
                // ⚠⭐⭐ **解析睡眠原始文件**（2026-11-20 新增）⇒ 打两行**自证日志**。
                //
                // ## ⚠⚠ **只落「区间」**（阶段恒 null ⇒ 不编数据）+ ⭐ **打诊断表**（明天标定用）
                //
                // - ⚠⭐ **落库**（`SleepNightSink` ⇒ 数据层写库）、**不上界面**（不改 UI）；
                // - ⚠⚠ **绝不**声明 `HealthCapability.SLEEP` —— 文件能不能取到、
                //   解析结果对不对**都还没真机验证过** ⇒ 声明它就是**谎报能力**；
                // - ⚠ **不判定睡眠阶段**（官方用闭源 `libCPC.so` 从 PPG + 加速度算
                //   ⇒ 我们算不了 ⇒ **不编**）⇒ 只给「分段 + 每段时长 + 入睡 / 醒来 + 总时长」。
                //
                // ## ⚠ 日志**打在协程体里**（不在 lambda 里）⇒ `Timber` 的 tag 稳定
                //   （= 本类名 ⇒ `adb logcat -s HuaweiHealthDriver:V` 抓得到）。
                try {
                    val stateBytes = sleepFileBytes[HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE]
                    val dataBytes = sleepFileBytes[HuaweiFileTransfer.FILE_TYPE_SLEEP_DATA]
                    if (stateBytes != null || dataBytes != null) {
                        // ⚠ **时区偏移**（手机当前的本地偏移）—— **注入**给协调器
                        //   ⇒ ⇒ 协调器内部**不读系统默认时区**（⇒ 单测可换偏移）。
                        val tzOffsetMinutes =
                            java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
                        // ⚠⭐⭐ **协调器**（2026-11-20 接通落库）：原始字节 ⇒ 几夜 + 诊断表。
                        //   ⚠ **解析只有一处**（协调器里解析）⇒ 真机与离线标定台走**同一条路**。
                        val flow = HuaweiSleepCoordinator.coordinate(
                            HuaweiSleepRequest(
                                stateBytes = stateBytes,
                                dataBytes = dataBytes,
                                tzOffsetMinutes = tzOffsetMinutes,
                                deviceId = session.device.deviceId,
                                sourceName = session.device.modelName,
                            ),
                        )
                        val stateResult = flow.state
                        val dataResult = flow.data
                        Timber.i(
                            "wearable.huawei.sleep %s",
                            HuaweiSleepLog.parseSummaryLine(
                                stateBytes = stateBytes?.size,
                                state = stateResult,
                                dataBytes = dataBytes?.size,
                                data = dataResult,
                            ),
                        )
                        // ⚠⚠ **日志绝不能写在 lambda 里**（`?.let { Timber… }` ⇒ tag 变成
                        //   合成的 lambda 类名 ⇒ logcat 抓不到）⇒ 一律用 `if`。
                        val invalidNote = HuaweiSleepLog.invalidRecordsNote(stateResult)
                        if (invalidNote != null) {
                            Timber.i("wearable.huawei.sleep %s", invalidNote)
                        }
                        val failureNote = HuaweiSleepLog.failureNote(dataResult)
                        if (failureNote != null) {
                            Timber.w("wearable.huawei.sleep %s", failureNote)
                        }
                        // ⚠⭐ **取证补充行**（真机自证用）：state 时间跨度 + ACC 的 len 分布
                        //   / PPG 的 count 范围（⇒ 报告 §8.2 / §8.3 的判据一眼可核）。
                        val stateRangeNote = HuaweiSleepLog.stateRangeNote(stateResult)
                        if (stateRangeNote != null) {
                            Timber.i("wearable.huawei.sleep %s", stateRangeNote)
                        }
                        val detailLine = HuaweiSleepLog.accPpgDetailLine(dataResult)
                        if (detailLine != null) {
                            Timber.i("wearable.huawei.sleep %s", detailLine)
                        }
                        // ⚠⭐ **每一夜一行**（2026-11-21 真机自证要靠它核对）
                        for (night in flow.nights) {
                            // ⚠⭐ **统一睡眠结构**（2026-11-20，PRD `F-WEAR-44` ㉔）
                            //   ⇒ 表侧也组装成**共用结构** ⇒ 界面只认一套
                            //   （戒指侧接上阶段时 ⇒ 同一套组件直接出彩色台阶）。
                            //   ⚠⚠ **阶段恒为 null**（阶段判定在闭源 `libCPC.so` 里 ⇒ 拿不到 ⇒ **不编**）。
                            Timber.i(
                                "wearable.huawei.sleep %s",
                                HuaweiSleepLog.daySummaryLine(night, tzOffsetMinutes),
                            )
                        }
                        logSleepDiagnostics(flow.diagnostics)
                        persistSleepNights(flow.nights, tzOffsetMinutes)
                    }
                } catch (e: CancellationException) {
                    // ⚠⚠ **取消必须原样透传**（不是「超时」）⇒ 绝不当成失败吞掉
                    throw e
                } catch (e: Exception) {
                    // ⚠ **解析 / 落库挂了也不阻断连接**（⇒ 失败就记日志 ⇒ 连接照常返回）
                    Timber.w(e, "wearable.huawei.fail 睡眠文件解析失败（不阻断连接）")
                }
            }
            // ⚠⚠⚠ **探针整块挪到「正式下载之后」**（2026-11-20 oracle 独立复审 B2）
            //
            // ## ⚠ 为什么必须挪
            //
            // ① **污染维护态** —— 官方睡眠路径第一条是 `0x0A02`（握手进维护态），
            //    而探针会连发**多种 `0x0A02` 变体**（含 DFX 变体与空载荷）与
            //    **多条官方睡眠路径根本不发的 `0x0A01`** ⇒ 表可能回错误码、
            //    把后续 `0x0A03` 判非法 ⇒ **正式下载失败，而分不清是
            //    「官方路径不行」还是「探针搞坏的」**；
            // ② **连接被拖 ~90 s**（READY 延后 ⇒ 违反「取数不阻塞」的精神）；
            // ③ **帧锁饥饿** —— 周期取数（20 s 预算）与样本流读帧**全程排队**。
            //
            // ⇒ ⇒ **探针排在正式下载之后** ⇒ **正式流程不再被探针污染**
            // ⇒ ⇒ **分得清「谁搞坏的」**。
            //
            // ⚠⚠ **帧锁语义一个字都没动**（样本流「不持锁等帧」那条红线不许破）。
            runFileTransferProbeIfNeeded(
                session = session,
                maintenanceGetData = supportsMaintenance,
                coreSleepNewFileSupport = supportsNewFileProtocol,
            )
            // ⚠ **发布验证过的能力** ⇒ 界面「可用指标」不再显示「不知道这台设备支持哪些指标」
            //   （华为的能力位图需要官方顺序表才有意义 ⇒ 我们改用「**要到了就算支持**」）
            session.publishVerifiedCapabilities()
            // ⚠ **发布设备信息**（型号 / 固件版本 / 序列号 / MAC）
            //   —— `0x0107` 的响应**此前只被当成「回过包」**（能力判定用）⇒ 三项全是空的；
            //   现在解析出来并送到界面层。
            // ⚠ **声称支持的能力** = 官方位图映射 ∪ 静态档案
            //   ⇒ **只**用来判断「要不要提示用户点亮屏幕」（表息屏时一条数据都读不到）。
            val claimed = buildSet {
                addAll(HUAWEI_WATCH_MINIMUM_CAPABILITIES)
                official?.let { addAll(HuaweiCapabilityMap.mapToHealthCapabilities(it.caps)) }
            }
            deviceInfoHub.publish(
                deviceId = session.device.deviceId,
                info = session.deviceInfo(),
                verifiedCapabilities = session.verifiedCapabilities(),
                claimedCapabilities = claimed,
            )
            session
        } catch (e: Throwable) {
            // ⚠ **认领失败前必须释放传输层**（否则下一次试别的驱动会连不上）
            channel.close()
            Timber.w(e, "wearable.huawei.fail 握手失败")
            throw e
        }
    }

    /**
     * ⭐⭐ **打诊断表**（**逐分钟**；明天真机标定就靠它）。
     *
     * ## ⚠ 为什么**一行一行打**
     *
     * - `Timber.i(msg, args)` 走 `String.format` ⇒ **一条超长消息会被 logcat 截断**
     *   ⇒ ⇒ 整张表塞进一条 ⇒ **后面的行全丢了**；
     * - ⇒ ⇒ **按行打**（每行都很短 ⇒ 一行都不丢 ⇒ 明天 `adb logcat` 直接能看）。
     *
     * ## ⚠ 日志的 tag 必须是 `HuaweiHealthDriver`
     *
     * - `Timber` 的 tag 取「调用栈里第一个非 timber 帧」⇒ **本方法是本类的私有方法**
     *   ⇒ ⇒ tag = `HuaweiHealthDriver` ⇒ `adb logcat -s HuaweiHealthDriver:V` 抓得到。
     *
     * @param report 诊断报告（**null** = 没出表 ⇒ 什么都不打）。
     */
    private fun logSleepDiagnostics(report: SleepDiagnosticsReport?) {
        val text = report?.text ?: return
        for (line in text.lineSequence()) {
            Timber.i("wearable.huawei.diag %s", line)
        }
    }

    /**
     * ⭐⭐ **把夜交出去**（⇒ 数据层落库；PRD `F-WEAR-44` ㉔）。
     *
     * ## ⚠⚠ **驱动不碰数据库**（依赖方向）
     *
     * - 依赖方向是 `core:data → core:wearable` ⇒ ⇒ 驱动**只把夜交出去**
     *   ⇒ ⇒ 落库由 [SleepNightSink] 的实现（`core/data/impl/sleep/SleepRepositorySink.kt`）做。
     *
     * ## ⚠ **落库失败绝不阻断连接**
     *
     * - 数据库出问题（磁盘满 / 迁移失败）⇒ ⇒ **连接照常返回**（⇒ 用户还能看历史数据）；
     * - ⚠ **取消必须原样透传**（不是「超时」）⇒ 绝不当成失败吞掉。
     *
     * @param nights 这一批夜（**空 ⇒ 什么都不做**）。
     * @param tzOffsetMinutes 落库时的**时区偏移**（⇒ 随夜一起存下来）。
     */
    private suspend fun persistSleepNights(nights: List<SleepNight>, tzOffsetMinutes: Int) {
        if (nights.isEmpty()) {
            Timber.i("wearable.huawei.sleep 没有可落库的夜（解析结果为空）")
            return
        }
        try {
            sleepSink.onNights(nights, tzOffsetMinutes)
            Timber.i(
                "wearable.huawei.sleep 落库：夜数=%d 来源=%s 偏移=%d",
                nights.size,
                nights.first().sourceId,
                tzOffsetMinutes,
            )
        } catch (e: CancellationException) {
            // ⚠⚠ **取消必须原样透传**（不是「超时」）⇒ 绝不当成失败吞掉
            throw e
        } catch (e: Exception) {
            // ⚠ **落库失败不阻断连接**（⇒ 连接照常返回 ⇒ 界面还能看历史数据）
            Timber.w(e, "wearable.huawei.fail 睡眠落库失败（不阻断连接）")
        }
    }

    /**
     * ⭐⭐ **跑一次「文件传输探针」**（**触发条件 + 开关 + 「每个实例一次」标志**都在这里）。
     *
     * ## ⚠⚠ **为什么在「正式下载之后」才跑**（2026-11-20 oracle 独立复审 B2）
     *
     * 探针会连发**多种 `0x0A02` 变体**（含 DFX 变体与空载荷）与**多条官方睡眠路径
     * 根本不发的 `0x0A01`** ⇒ ⇒ **放在正式下载之前**会污染维护态
     * ⇒ ⇒ **正式下载失败时分不清**是「官方路径不行」还是「探针搞坏的」
     * ⇒ ⇒ **挪到正式下载之后** ⇒ **正式流程不再被探针污染**。
     *
     * ## ⚠⚠ **触发条件 = `10.10` == true || `coreSleepNewFileSupport()` == true**（④）
     *
     * ⚠ **旧口径只看 `10.10`** ⇒ ⇒ 表若不报 `10.10`，**连 service 44 那 5 步都不跑**
     * ⇒ ⇒ 白跑一次真机。
     *
     * ## ⚠⚠ **「跑过」的判据 = 「跑过**且至少有一条回包**」**（2026-11-20 B3）
     *
     * 「**表息屏 ⇒ 业务命令一律不回包**」是已知常态 ⇒ ⇒ 第一次连接时表没醒
     * ⇒ ⇒ 16 步全「无回包」⇒ ⇒ **若标志仍置位 ⇒ 以后再连多少次都不跑**
     * ⇒ ⇒ 明天真机的**可重复性 ≈ 0**。
     *
     * ⇒ ⇒ **全无回包 ⇒ 复位标志** ⇒ **表醒着时仍只跑一次**（有回包就不复位）。
     *
     * ⚠⚠ **审查修复：STD-1-01 / STD-2-12** —— 「跑过了没」这个标志
     *   **从 companion 的进程级原子布尔改成了实例字段**
     *   ⇒ ⇒ 「每进程一次」变成「**每个驱动实例一次**」
     *   ⇒ ⇒ **单测之间不再互相漏状态**（原来必须每个用例前静态复位）。
     *
     * @param session 本次会话（探针在它上面跑）。
     * @param maintenanceGetData 官方位图的 `10.10`（表侧放不放行维护数据）。
     * @param coreSleepNewFileSupport `0x0131` 的「新睡眠文件协议」位。
     * @return 探针报告；**没跑 ⇒ null**。
     */
    internal suspend fun runFileTransferProbeIfNeeded(
        session: HuaweiSession,
        maintenanceGetData: Boolean,
        coreSleepNewFileSupport: Boolean,
    ): HuaweiFileProbeReport? {
        if (!fileTransferProbeEnabled) {
            Timber.i("wearable.huawei.probe 开关=关 ⇒ 不跑")
            return null
        }
        if (!maintenanceGetData && !coreSleepNewFileSupport) {
            Timber.i(
                "wearable.huawei.probe 触发条件不满足（%s=%s newFile=%s）⇒ 不跑",
                HuaweiCapabilityMap.MAINTENANCE_GET_DATA_KEY,
                maintenanceGetData.toString(),
                coreSleepNewFileSupport.toString(),
            )
            return null
        }
        if (!fileTransferProbeRan.compareAndSet(false, true)) {
            Timber.i("wearable.huawei.probe 本实例已经跑过 ⇒ 不再跑")
            return null
        }
        var probed: HuaweiFileProbeReport? = null
        try {
            probed = deadline.within(
                HuaweiFileTransferProbe.TOTAL_BUDGET_MS + FILE_FETCH_GUARD_MS,
                "文件传输探针",
            ) {
                session.runFileTransferProbe()
            }
        } catch (e: CancellationException) {
            // ⚠⚠ **取消必须原样透传**（不是「超时」）⇒ 绝不当成失败吞掉
            // ⚠ 这一轮**不算「跑过」** ⇒ 复位 ⇒ 下次连接还能再试
            fileTransferProbeRan.set(false)
            throw e
        } catch (e: Exception) {
            // ⚠ 超时 / 任意异常都吞掉：连接照常用（链路已通）
            // ⚠ 这一轮**不算「跑过」** ⇒ 复位 ⇒ 下次连接还能再试
            fileTransferProbeRan.set(false)
            Timber.w(e, "wearable.huawei.fail 文件传输探针失败（不阻断连接）")
        }
        // ⚠⚠⚠ **B3：全无回包 ⇒ 表可能没醒 ⇒ 复位「跑过了」标志** ⇒ **下次连接再试**
        //   （表醒着时**不**复位 ⇒ **每个实例只跑一次**）
        if (probed?.anyResponded != true) {
            fileTransferProbeRan.set(false)
            Timber.i(
                "wearable.huawei.probe 全无回包（表可能没醒）⇒ 复位「跑过了」标志 ⇒ 下次连接再试",
            )
        }
        // ⚠⭐ **自证日志**：一跑就知道「哪几条通了」
        Timber.i(
            "wearable.huawei.probe 汇总：回包 %s（预算耗尽=%s）",
            probed?.respondedIds?.toString() ?: "-",
            probed?.budgetExceeded?.toString() ?: "-",
        )
        return probed
    }

    /**
     * ⭐⭐ **文件传输探针**这个**实例**跑过了没（**原子** ⇒ 并发连接也只跑一次）。
     *
     * ## ⚠⚠⚠ **审查修复：STD-1-01 / STD-2-12** —— 原先是 **companion 里的进程级原子布尔**
     *
     * - ⇒ ⇒ 违反 DEV §1.2「禁用 `object` 单例中的可变字段」
     *   ⇒ ⇒ **改成实例字段** ⇒ ⇒ **测试之间不再互相漏状态**；
     * - ⇒ ⇒ 「每进程只跑一次」⇒ **改成「每个驱动实例只跑一次」**
     *   （⚠ 驱动实例由 Hilt 持有 ⇒ 真机上的实际效果与原先一致）。
     */
    private val fileTransferProbeRan: AtomicBoolean = AtomicBoolean(false)

    /**
     * **复位「探针跑过了没」这个标志**（**单测用**）。
     *
     * ⚠⚠ **审查修复：STD-2-12** —— 原先是 **companion 里的静态方法**
     *   （⇒ 依赖进程级全局状态）⇒ ⇒ **改成实例方法** ⇒ ⇒ 单测对**哪个实例**复位就复位哪个。
     */
    internal fun resetFileTransferProbeRanForTest() {
        fileTransferProbeRan.set(false)
    }

    companion object {

        /** 驱动标识（**唯一口径**：驱动、会话与编排层都用它）。 */
        const val VENDOR_ID: String = "huawei-watch"

        /** 认领提示用的名字片段（忽略大小写）。 */
        val CLAIM_NAME_FRAGMENTS: List<String> = listOf("watch", "gt", "band")

        /** 认领提示的分数（> 0 = 「更可能是我」）。 */
        const val CLAIM_HINT_SCORE: Int = 100

        /**
         * **整串关联收尾**的总超时（毫秒）—— **外层兜底**。
         *
         * ⚠ 序列里有几条**确实不回包**的命令（`0x013E` 等）⇒ 不能无限等；
         * 20 s 用完就放弃收尾，但**连接照常返回**。
         *
         * ⚠⚠ 收尾改成「**逐条发、逐条等**」（2026-11-19 真机实测的 P1 修复）⇒
         * 会话层自己有一个**更短**的整串时限
         * （[HuaweiSession.ASSOCIATION_TOTAL_TIMEOUT_MS] = **18 s**）
         * ⇒ 本兜底只在会话层**整个卡死**时才生效 ⇒ **收尾绝不拖过 20 s**。
         */
        const val ASSOCIATION_TIMEOUT_MS: Long = 20_000

        /**
         * **取数整轮**的总超时（毫秒）。
         *
         * ⚠ 取数 = 1 次查计数 + 最多 [HuaweiSession.MAX_FETCH_BLOCKS] 次拉块 ⇒
         * 每步都有 8 s 的等回包上限 ⇒ 不封顶会拖到几十秒（连接界面一直转）⇒ 这里给 **90 s 硬上限**。
         *
         * ⚠ 真机实测：183 块（≈ 6 天）全部拉完约需 25 s ⇒ 90 s 留足余量。
         */
        const val FETCH_TOTAL_TIMEOUT_MS: Long = 90_000

        /**
         * **能力位图探针**的探针数量（位序判别实验用）。
         *
         * ⚠ 用来给探针**整轮**封顶（每个探针自己也有 3 s 的单步超时）⇒
         * 最坏情况连接多花 [PROBE_COUNT] × 3 s；实测回包是毫秒级 ⇒ 实际可忽略。
         */
        const val PROBE_COUNT: Int = 4

        /**
         * **睡眠文件传输**要试的**文件类型**（14 / 15）。
         *
         * ⚠ 只认这两个（官方文件类型表 `myt.java:11-22`）⇒ **不试别的**（不编类型）。
         */
        val SLEEP_FILE_TYPES: List<Int> = listOf(
            HuaweiFileTransfer.FILE_TYPE_SLEEP_STATE,
            HuaweiFileTransfer.FILE_TYPE_SLEEP_DATA,
        )

        /**
         * **文件传输落盘目录**的名字（在 `context.filesDir` 下面）。
         *
         * ⚠ **App 私有目录** ⇒ 不用外部存储权限 ⇒ 不用申请权限。
         */
        const val FILE_OUTPUT_DIR_NAME: String = "wearable-huawei"

        /**
         * **外层兜底**比会话层自己的墙钟预算**多给**多少（毫秒）。
         *
         * ⚠ 会话层自己也有墙钟预算（[HuaweiSession.FILE_FETCH_TOTAL_BUDGET_MS]）
         * ⇒ 这一层只在会话层**整个卡死**时才生效（**兜底**，不是常态）。
         */
        const val FILE_FETCH_GUARD_MS: Long = 5_000

        /**
         * ⭐ **文件传输探针**（service 10 / 44 的「哪条命令 / 哪个载荷被表接受」）**默认要不要跑**。
         *
         * ⚠⚠ **默认 `false`**（审查修复：**STD-1-12**）—— 原先默认 `true`
         *   ⇒ ⇒ 发布版**每进程首连**都会向表发 **~16 条未确证命令**
         *   ⇒ ⇒ **实验性代码不该随发布走** ⇒ ⇒ **生产默认关**；
         * - ⚠ **要跑就显式打开**（构造参数 [fileTransferProbeEnabled]）
         *   ⇒ ⇒ **单测能打开、生产保持关**。
         *
         * ⚠ **这是「实例字段」的默认值**（[fileTransferProbeEnabled]）
         * ⇒ ⇒ companion 里**只留这一个默认值常量**（⚠ **不再有全局 `var`**）
         * ⇒ ⇒ **测试改一个实例不会漏到别的测试**。
         */
        const val FILE_TRANSFER_PROBE_ENABLED_DEFAULT: Boolean = false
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
