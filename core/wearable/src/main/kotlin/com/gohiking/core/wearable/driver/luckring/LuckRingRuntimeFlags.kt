package com.gohiking.core.wearable.driver.luckring

import android.content.Context
import android.provider.Settings
import timber.log.Timber

/**
 * **LuckRing 运行模式**（**独占** vs **与官方 App 共存**）。
 *
 * ## ⭐ 为什么要有这个枚举（**设计的出发点**）
 *
 * 官方 LuckRing App 与我们的 App **可能在同一台手机上同时连着这只戒指**
 * （用户希望先不解绑，先测「可不可行」）。
 *
 * ⚠⚠ **协议层没有会话隔离**（下面三条都是**协议/传输层逼出来的**，不是风格选择）：
 *
 * 1. **帧 byte3（N）恒 0 ⇒ 没有 txid** ⇒ 请求-应答**只能靠 dataType 关联**
 *    ⇒ ⇒ **两个 App 请求同一个 dataType ⇒ 应答会串台**；
 * 2. **客户端必须在收到完整帧后回 `cmd=4` ACK**
 *    ⇒ ⇒ **我们的 ACK 会终止官方 App 那一轮传输** ⇒ 官方 App 可能把半截数据当完整结果落库
 *    ⇒ ⇒ **必须避免 ACK 别人请求的数据**；
 * 3. ⚠⚠ **推断，待真机验证**：设备端**很可能只有一个传输状态机**（MCU 就一块缓冲）
 *    ⇒ ⇒ 两个 App 同时拉重数据（`dt=6` 睡眠全量、`dt=9` 设备同步）**风险最高**
 *    ⇒ ⇒ **共存-保守档不做重传输**。
 *
 * ## 三档的差别（**只有共存两档有别于今天**）
 *
 * | 模式 | ACK 谁 | ACK 超时 | 重传输（`dt=6` / `dt=9`） | 快照命令集 |
 * |---|---|---|---|---|
 * | [EXCLUSIVE]（默认） | **所有**完整帧（= 今天的行为） | **强制断连**（= 今天的行为） | 做 | `2` / `3` / `6` |
 * | [COEXIST_CONSERVATIVE] | **只 ACK 自己请求过的 dataType** | **不断连**（只让本次请求失败） | **不做** | `2` / `3` |
 * | [COEXIST_FULL] | 同上 | 同上 | **做** | `2` / `3` / `6` |
 *
 * ⚠ **默认档必须与今天的行为逐字一致**（探针关 + 独占）⇒ 拿不到开关时行为不变。
 *
 * @property code **线上值**（`gohiking_luckring_mode` 的取值：`0` / `1` / `2`）。
 */
enum class LuckRingRunMode(val code: Int) {

    /**
     * **独占（默认）**：当前行为 —— ACK 所有收到的完整帧；做重传输；ACK 超时强制断连。
     */
    EXCLUSIVE(0),

    /**
     * **共存-保守**：只发只读命令；**只 ACK 自己请求过的 dataType**；
     * ACK 超时**不断连**；**不做重传输**（`dt=6` 睡眠 / `dt=9` 设备同步）。
     */
    COEXIST_CONSERVATIVE(1),

    /**
     * **共存-全量**：= 共存-保守，但**放开重传输**（`dt=6` / `dt=9`）。
     */
    COEXIST_FULL(2),
    ;

    /** **是不是共存档**（≠ [EXCLUSIVE]）—— 驱动 / 链路 / 会话三处共用这一个口径。 */
    val isCoexistence: Boolean get() = this != EXCLUSIVE

    /**
     * **允不允许重传输**（`dt=6` 睡眠全量 / `dt=9` 设备同步）。
     *
     * ⚠ 共存-保守档**不允许**（设备端很可能只有一块传输缓冲 ⇒ 两个 App 同时拉重数据风险最高）。
     */
    val allowsRetransmission: Boolean get() = this == EXCLUSIVE || this == COEXIST_FULL

    companion object {

        /**
         * **线上值 → 运行模式**。
         *
         * ⚠ **未知值一律兜底 [EXCLUSIVE]**（拿不到开关 ⇒ 行为与今天逐字一致 ⇒ **安全兜底**）。
         *
         * @param raw `gohiking_luckring_mode` 的原始字符串（`null` = 没设 ⇒ 兜底独占）。
         */
        fun fromCode(raw: String?): LuckRingRunMode = when (raw?.trim()) {
            "1" -> COEXIST_CONSERVATIVE
            "2" -> COEXIST_FULL
            else -> EXCLUSIVE
        }
    }
}

/**
 * **LuckRing 的运行时开关**（**真机调试用** ⇒ 发布态默认全关）。
 *
 * ## ⭐ 开关读哪儿
 *
 * 读 **[Settings.Global]**（系统级 ⇒ **不用重编 APK** 就能反复跑）：
 *
 * | key | 值 | 含义 |
 * |---|---|---|
 * | `gohiking_luckring_probe` | `1` | **探针开**（默认 `0` = 关） |
 * | `gohiking_luckring_mode` | `0` / `1` / `2` | **运行模式**（默认 `0` = 独占） |
 *
 * ## ⭐ adb 用法（**真机调试的唯一入口**）
 *
 * ```
 * # 打开探针（发探针命令 ⇒ 只回原始 hex）
 * adb shell settings put global gohiking_luckring_probe 1
 *
 * # 切到「共存-保守」档
 * adb shell settings put global gohiking_luckring_mode 1
 *
 * # 切到「共存-全量」档（放开 dt=6 / dt=9 重传输）
 * adb shell settings put global gohiking_luckring_mode 2
 *
 * # 关闭（删掉 ⇒ 回到默认：探针关 + 独占）
 * adb shell settings delete global gohiking_luckring_probe
 * adb shell settings delete global gohiking_luckring_mode
 * ```
 *
 * ⚠ **发布态默认关**（探针默认 `0`、模式默认 `0`）⇒ ⇒ 商店里的包**行为与今天一致**。
 *
 * ## ⚠⚠ 读取必须**兜底**（**安全兜底**）
 *
 * - 某些 OEM 上读 `Settings.Global` **可能抛异常** ⇒ ⇒ 读取**全部包在 `runCatching` 里**；
 * - **任何一项读不出来 ⇒ 整体兜底**：[LuckRingRunMode.EXCLUSIVE] + **探针关**
 *   ⇒ ⇒ **拿不到开关时行为与今天逐字一致**（不冒险、不猜）。
 *
 * ## ⭐ 单测怎么测（**纯 JVM**）
 *
 * ⚠ **默认实现才碰 `ContentResolver`** ⇒ 单测**注入一个假的读取函数**即可
 * ⇒ ⇒ 单测**不碰任何 Android `Settings`**（纯 JVM ⇒ 不需要 Robolectric）。
 *
 * @property readSetting **读一个开关值**（返回 `null` = 没设；⚠ **可能抛异常** ⇒ 由本类兜底）。
 */
class LuckRingRuntimeFlags(
    private val readSetting: (String) -> String?,
) {

    /**
     * **一次读齐两个开关**（⚠ **任一项读失败 ⇒ 整体兜底**）。
     *
     * ⚠ 刻意**不逐项独立兜底** —— 「拿不到开关」是一个**整体事实**
     * ⇒ ⇒ 兜底口径统一为「独占 + 探针关」（= 今天的行为）。
     */
    private val rawValues: Map<String, String?> = runCatching {
        mapOf(
            KEY_PROBE to readSetting(KEY_PROBE),
            KEY_MODE to readSetting(KEY_MODE),
        )
    }.getOrElse { error ->
        // ⚠⚠ **安全兜底**：读不出来 ⇒ 独占 + 探针关（= 今天的行为）
        Timber.w(error, "wearable.luckring 读运行时开关失败 ⇒ 兜底（独占 + 探针关）")
        emptyMap()
    }

    /**
     * **探针要不要跑**（`gohiking_luckring_probe` = `1` ⇒ 开）。
     *
     * ⚠ **默认关**（没设 / 读失败 ⇒ 关）⇒ ⇒ 发布态**不发**探针命令。
     */
    val probeEnabled: Boolean = rawValues[KEY_PROBE]?.trim() == VALUE_ON

    /**
     * **运行模式**（`gohiking_luckring_mode` = `0` / `1` / `2`）。
     *
     * ⚠ **未知值 / 没设 / 读失败 ⇒ [LuckRingRunMode.EXCLUSIVE]**（= 今天的行为）。
     */
    val runMode: LuckRingRunMode = LuckRingRunMode.fromCode(rawValues[KEY_MODE])

    companion object {

        /** **探针开关的 key**（`Settings.Global`）。 */
        const val KEY_PROBE: String = "gohiking_luckring_probe"

        /** **运行模式的 key**（`Settings.Global`）。 */
        const val KEY_MODE: String = "gohiking_luckring_mode"

        /** **「开」的线上值**（探针开关用）。 */
        const val VALUE_ON: String = "1"

        /**
         * **从 [Context] 读运行时开关**（**生产入口**）。
         *
         * ⚠ 只有这条路径**碰 [android.content.ContentResolver]** ⇒ 单测走构造器注入假值。
         */
        fun from(context: Context): LuckRingRuntimeFlags = LuckRingRuntimeFlags { key ->
            readGlobalSetting(context, key)
        }

        /**
         * **读一个 [Settings.Global] 项**（⚠ 某些 OEM 上**可能抛** ⇒ 由调用方兜底）。
         *
         * ⚠ **没设这一项** ⇒ 返回 `null`（**不是**把异常抛给调用方）；
         * ⚠ **其它异常**（某些 OEM 的怪癖）⇒ **原样抛出** ⇒ 由 [LuckRingRuntimeFlags] 兜底。
         */
        fun readGlobalSetting(context: Context, key: String): String? = try {
            Settings.Global.getString(context.contentResolver, key)
        } catch (e: Settings.SettingNotFoundException) {
            // ⚠ **没设这一项**（正常情形）⇒ 不是失败 ⇒ 返回 `null`
            null
        }
    }
}
