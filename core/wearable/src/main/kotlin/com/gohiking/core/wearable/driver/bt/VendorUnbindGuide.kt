package com.gohiking.core.wearable.driver.bt

/**
 * 厂商的「首次连接前先解绑」**事实**（**系统事实层**）。
 *
 * ## 为什么要有这一层
 *
 * 2026-11-18 真机实测（华为手表 GT 3 Pro）发现：手表若**已被华为运动健康绑定**，
 * 本 App 的首配请求会被**手表静默丢弃**（一个字节都不回、不弹确认，界面只显示「连接失败」）。
 * ⇒ 首次连接前，用户**必须先在厂商官方 App 里解绑**（PRD §6.11.5 / F-WEAR-31 / F-WEAR-32）。
 *
 * 要给出「去哪个 App 解绑」的可操作指引，界面需要两件**系统事实**：
 *
 * 1. 这台设备**是哪一家的** ⇒ 决定给哪一套解绑文案；
 * 2. 那家的**官方 App 装在哪**（包名）⇒ 界面才能跳过去。
 *
 * 这两件事都不是业务口径、也不是展示文案 ⇒ 住在 `:core:wearable` 的**系统事实层**；
 * 界面层（`:feature:settings`）只负责把 [VendorUnbindGuide.vendorKey] 翻成文案、
 * 把 [VendorUnbindGuide.officialAppPackage] 翻成跳转。
 *
 * ⚠ **这一层不产出任何展示文案**（DEV §1.6：文案在 `core/resources`）。
 *
 * ## ⚠ 诚实性边界
 *
 * **无法区分**「设备被厂商官方 App 占用」与「设备没开机 / 没响应」—— 两种情况下
 * 手表都是「一个字节都不回」⇒ 界面在**首次连接未完成**时**一律**给出解绑指引
 * （它是最高概率的原因），但**不得**在文案里断言「一定是官方 App 占用了」。
 *
 * @property vendorKey 厂商键（界面据此挑文案；**不是展示文案**，不翻译）。
 * @property officialAppPackage 厂商官方 App 的包名
 *   （**null = 没有已知的官方 App** ⇒ 界面不给「去解绑」按钮，只给文字步骤）。
 */
data class VendorUnbindGuide(
    /** 厂商键（见 [VendorUnbindGuides]）。 */
    val vendorKey: String,
    /** 厂商官方 App 的包名；**null = 没有已知的官方 App**。 */
    val officialAppPackage: String?,
)

/**
 * 厂商 → 解绑指引的**事实表**（可扩展）。
 *
 * ## 新增一家厂商要改几处
 *
 * 1. **本文件**：加一个厂商键、官方 App 包名、（可选）名字标记，并登记进 [knownVendorKeys]；
 * 2. **界面层**（`feature/settings` 的 `WearUnbindGuide.kt`）：给这个键配一套文案；
 * 3. **`core/resources`**：补这套文案的中英两份；
 * 4. **模块清单**（`feature/settings/src/main/AndroidManifest.xml`）：给官方 App 补一条
 *    `<queries><package …/></queries>`（**Android 11+ 包可见性**，不补则「点跳转」是死的）。
 *
 * ## ⚠ 候选设备**还没有厂商标识**
 *
 * `vendorId` 是**探测认领的结果**（`HealthDevice.vendorId` 在候选阶段恒为 null）⇒
 * 失败那一刻手上往往只有**设备名**（系统 bond 列表里的名字）。
 * 所以本表除了按 `vendorId` 认，还留了一条**按名字认**的路（[NAME_MARKERS]）。
 *
 * ⚠ 按名字认**只是挑文案用的提示**，**不构成任何断言**：
 * 认不出就落 [KEY_GENERIC]（给通用文案），绝不硬套某一家的步骤。
 */
object VendorUnbindGuides {

    /** 厂商键 · 华为。 */
    const val KEY_HUAWEI: String = "huawei"

    /** 厂商键 · LuckRing（智能戒指）。 */
    const val KEY_LUCKRING: String = "luckring"

    /** 厂商键 · 兜底（认不出是哪家 / 没有已知的官方 App）。 */
    const val KEY_GENERIC: String = "generic"

    /** 华为运动健康的包名（官方 App；2026-11-18 真机实测的那一套）。 */
    const val HUAWEI_HEALTH_PACKAGE: String = "com.huawei.health"

    /**
     * LuckRing 官方 App 的包名。
     *
     * ⚠ **官方 App 只能用来解绑，不能用来取数**：它一旦连上这台戒指就会**占住 Bluetooth peer**
     *   （GATT 通道被官方 App 握在手里）⇒ 第三方 App 再也连不上去、拿不到任何数据。
     *   ⇒ 本 App 走自己的路连表取数，**解绑**这一步只能交给官方 App 做。
     */
    const val LUCKRING_APP_PACKAGE: String = "com.kewo.coolring"

    /**
     * 驱动 `vendorId` → 厂商键（**已认领**的设备走这条）。
     *
     * ⚠ 字面量 `"huawei-watch"` 与 `HuaweiHealthDriver.VENDOR_ID` 一致 ——
     * 这里**故意不 import** `driver.huawei` 的常量：那样会让 `driver/bt → driver/huawei`
     * 形成反向依赖（驱动层是 `huawei → bt` 的方向）。
     *
     * ⚠ 同理：字面量 `"luckring"` 与 LuckRing 驱动的 `VENDOR_ID` 一致，**同样不 import**
     *   （否则又变成 `driver/bt → driver/luckring` 的反向依赖）。
     */
    private val VENDOR_ID_TO_KEY: Map<String, String> = mapOf(
        "huawei-watch" to KEY_HUAWEI,
        "luckring" to KEY_LUCKRING,
    )

    /**
     * 设备**名字**里的厂商标记 → 厂商键（候选设备尚未认领 ⇒ 只能看名字）。
     *
     * ⚠ 只认**厂商名本身**（如 `huawei`）—— 不认 `watch` / `band` 这类通用词
     * （手环、手表都可能是别家的；认错了就是给错步骤）。
     *
     * ⚠ `luckring` 认的是**品牌名本身**（LuckRing）；不认 `cool` / `ring` 这类通用词
     *   （`ring` 是「戒指」的通用词，别家的智能戒指也叫这个）。
     */
    private val NAME_MARKERS: List<Pair<String, String>> = listOf(
        "huawei" to KEY_HUAWEI,
        "luckring" to KEY_LUCKRING,
    )

    /** 厂商键 → 官方 App 包名（**没有官方 App 的厂商就不出现在这张表里**）。 */
    private val OFFICIAL_APP_PACKAGES: Map<String, String> = mapOf(
        KEY_HUAWEI to HUAWEI_HEALTH_PACKAGE,
        KEY_LUCKRING to LUCKRING_APP_PACKAGE,
    )

    /**
     * 界面要**列出步骤**的厂商（按顺序展示）。
     *
     * ⚠ 这里只列**确实知道官方 App 与路径**的厂商；
     * 「其他品牌」的通用步骤由界面单独补一行（不在本表里）。
     */
    val knownVendorKeys: List<String> = listOf(KEY_HUAWEI, KEY_LUCKRING)

    /**
     * 这台设备该给哪一套解绑指引。
     *
     * @param vendorId 驱动标识（**可空** = 尚未认领的候选设备）。
     * @param deviceName 设备名（系统 bond 列表里的名字；**可空**）。
     */
    fun guideFor(vendorId: String?, deviceName: String?): VendorUnbindGuide {
        val key = vendorKeyOf(vendorId, deviceName)
        return VendorUnbindGuide(
            vendorKey = key,
            officialAppPackage = OFFICIAL_APP_PACKAGES[key],
        )
    }

    /**
     * 厂商键（先看 `vendorId`，再看名字；都认不出 ⇒ [KEY_GENERIC]）。
     *
     * @param vendorId 驱动标识（**可空**）。
     * @param deviceName 设备名（**可空**）。
     */
    fun vendorKeyOf(vendorId: String?, deviceName: String?): String {
        vendorId?.let { id -> VENDOR_ID_TO_KEY[id] }?.let { return it }
        val name = deviceName?.lowercase() ?: return KEY_GENERIC
        return NAME_MARKERS.firstOrNull { (marker, _) -> name.contains(marker) }?.second
            ?: KEY_GENERIC
    }
}
