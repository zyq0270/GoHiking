package com.gohiking.core.wearable.driver.huawei

/**
 * **华为官方 commandId 顺序表**（serviceId → commandId 有序列表）。
 *
 * ## 来源（**官方 App 反编译，唯一一份**）
 *
 * - `classes4/sources/defpackage/cot.java` 的 `b(boolean z)`（表本体）与 `e()`（service 顺序表）；
 * - 使用点：`classes4/sources/defpackage/ckd.java`
 *   - `:122` 构造 `0x0103` **请求**（每个 service 发 `TLV(0x02)=svcId` + `TLV(0x03)=len` + commandId 原始字节）；
 *   - `:222` 解析 `0x0103` **响应** ⇒ **位图第 i 位 ↔ `cot.b(z).get(svcId).get(i)`**。
 *
 * ## ⭐ 关键规则（**别搞错，错了整个位图就错位**）
 *
 * ```
 * 位图串第 i 组（2 个 hex 字符，i 从 0 开始）
 *   ⇒ 命令字 = serviceId << 8 | ORDER[serviceId][i]
 * ```
 *
 * ⚠ **是「按下标」映射，不是「bit 序号 = commandId 值」**！
 * ⚠ 列表**尾部乱序**：service 7 的 `6` 在下标 25、`31` 在下标 26；
 * service 1 的 `27` 在 `26` 前面、`50/46/49/48` 成一簇、`47` 垫底。
 * ⇒ **必须照抄列表顺序**，不能按 commandId 的数值推算。
 *
 * ## 自洽验证（2026-11-19，用华为 App 的 `ckz.java` 官方命名逐一核对）
 *
 * | service | 下标 | commandId | 官方语义（`ckz.java`） |
 * |---|---|---|---|
 * | 1 | 1 | 7 | `configureSupportGetFirmwareVersion`（取固件版本） |
 * | 1 | 2 | 8 | `configureSupportGetBattery`（取电量） |
 * | 7 | 9 | 19 | `configureIsSupportHeartRateZone`（心率区间） |
 * | 7 | 12 | 23 | `configureisSupportHeartRateEnable`（心率测量开关） |
 * | 7 | 15 | 28 | `configureSupportContinueHeartRate`（持续心率） |
 * | 7 | 21 | 36 | `configureCycleBloodOxygenSwitch`（血氧周期测量） |
 * | 7 | 22 | 37 | `configureBloodOxygenDownRemind`（血氧偏低提醒） |
 *
 * ⇒ **7 条全中** ⇒ 表可信度极高。
 *
 * ## ⚠ 两条「不要搞混」的表
 *
 * | 表 | 用途 | 长度 |
 * |---|---|---|
 * | [OFFICIAL]（本文件的 `b(z)`） | **`0x0103`** 的**commandId** 顺序 | 每个 service 一条 commandId 列表 |
 * | [SERVICE_ORDER]（本文件的 `e()`） | **`0x0102`** 的**serviceId** 顺序 | 一条 serviceId 列表 |
 *
 * ## ⚠ service 33（中间件）是**条件项**
 *
 * 官方：`cot.b(z)` 只在 `z && cow.c()` 时才放 service 33
 * （`cow.a()` = 手机有中间件权限，`cow.c()` = 装了 `com.huawei.synergy` 且版本 ≠ `1.0`）。
 * ⇒ 本表**无条件包含 33** —— 多一条**不会错位**（位图按 service 分开，多解一个 service 只是多两个键），
 * 而少一条才会错位（表侧按官方顺序回位图，缺项 ⇒ 后续全部偏移）。
 */
object HuaweiCommandOrder {

    /**
     * **serviceId → commandId 顺序表**（官方 `cot.b(false)`，本表额外含 service 33）。
     *
     * ⚠ **只读**：不要在运行期改它。
     */
    val OFFICIAL: Map<Int, List<Int>> = mapOf(
        // service 1 = 系统（30 项）
        1 to listOf(
            4, 7, 8, 9, 10, 13, 14, 16, 17, 18, 19, 20, 27, 26, 29, 33, 34, 35,
            36, 41, 42, 43, 50, 46, 49, 48, 53, 54, 55, 47,
        ),
        // service 2 = 消息提醒（6 项）
        2 to listOf(1, 4, 5, 6, 7, 8),
        // service 3 = 联系人（3 项）
        3 to listOf(1, 3, 4),
        // service 4 = 通话操作类型（1 项）
        4 to listOf(1),
        // service 7 = 健康（27 项）⚠ 尾部乱序：`6` 在下标 25、`31` 在下标 26
        7 to listOf(
            1, 3, 5, 7, 8, 9, 10, 14, 16, 19, 22, 21, 23, 24, 27, 28, 29, 30,
            33, 34, 35, 36, 37, 40, 41, 6, 31,
        ),
        // service 8 = 闹钟（3 项）
        8 to listOf(1, 2, 3),
        // service 9 = OTA（6 项）
        9 to listOf(1, 11, 12, 13, 14, 15),
        // service 10 = 维护（3 项）
        10 to listOf(1, 9, 10),
        // service 11 = 防丢（2 项）
        11 to listOf(1, 3),
        // service 12 = 语言（1 项）
        12 to listOf(1),
        // service 15 = 天气（9 项）
        15 to listOf(1, 3, 5, 6, 7, 8, 10, 11, 12),
        // service 22 = 运动建议（3 项）
        22 to listOf(1, 3, 7),
        // service 23 = 运动课程（10 项）
        23 to listOf(1, 4, 6, 7, 11, 12, 16, 18, 21, 23),
        // service 24 = GPS（6 项）
        24 to listOf(1, 2, 4, 5, 6, 9),
        // service 25 = 心率/压力信息（2 项）
        25 to listOf(1, 4),
        // service 26 = 账号（5 项）
        26 to listOf(1, 3, 7, 5, 6),
        // service 27 = 支付（4 项）
        27 to listOf(1, 15, 25, 26),
        // service 29 = eSIM（10 项）
        29 to listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
        // service 32 = 压力（6 项）
        32 to listOf(1, 2, 3, 4, 9, 10),
        // service 33 = 中间件（2 项）⚠ 官方是条件项；见类注释
        33 to listOf(1, 2),
        // service 34 = 一级菜单（1 项）
        34 to listOf(1),
        // service 35 = 房颤房室 / ECG（2 项）
        35 to listOf(2, 11),
        // service 36 = 姿态（12 项）
        36 to listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12),
        // service 37 = 音乐控制（3 项）
        37 to listOf(2, 4, 14),
        // service 38 = 自动检测模式 / 足部穿戴（2 项）
        38 to listOf(2, 3),
        // service 39 = 表盘（2 项）
        39 to listOf(1, 14),
        // service 42 = 市场表盘（2 项）
        42 to listOf(1, 6),
        // service 43 = TWS（1 项）
        43 to listOf(18),
        // service 45 = 睡眠呼吸（1 项）
        45 to listOf(1),
        // service 46 = HiCar / 穿戴状态（3 项）
        46 to listOf(1, 2, 3),
        // service 48 = PHD（1 项）
        48 to listOf(1),
        // service 50 = 经期（1 项）
        50 to listOf(1),
        // service 51 = SOS（2 项）
        51 to listOf(1, 2),
        // service 52 = HiWear（1 项）
        52 to listOf(1),
        // service 53 = WearEngine 事件通知（2 项）
        53 to listOf(3, 4),
    )

    /**
     * **serviceId 顺序表**（官方 `cot.e()`）—— 给 **`0x0102`**（查设备支持哪些 service）用。
     *
     * ⚠ **与 [OFFICIAL] 不是一回事**：这是 **service** 的顺序，不是 command 的顺序。
     *
     * 官方的 `0x0102` 位图解析（`ckh.java:121`）是
     * **bit i ↔ `SERVICE_ORDER[i + 1]`**（**跳过第 0 个元素 service 1**，
     * 且 service 1 会被无条件塞进结果）。
     */
    val SERVICE_ORDER: List<Int> = listOf(
        1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20,
        21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32,
        // 33 = 中间件（官方条件项：手机有中间件权限且装了 synergy）⇒ 这里**不含**
        34, 35, 36, 37, 38, 39, 42, 43,
        45, 46, 48, 50, 51, 52, 53,
    )

    /**
     * **我们关心的几个 service**（`0x0103` 查询用）。
     *
     * - `1` = 系统（`0x0107` 设备信息 / `0x0108` 电量都在这儿）；
     * - `7` = 健康（分钟数据 / 心率 / 血氧都在这儿）；
     * - `10` = **维护 / 文件传输** ⭐ **探针**（睡眠数据走这条通道 ⇒ 要读 `10.10`）。
     *
     * ⚠ **service 1 与 7 保持不变**（已确证可用 ⇒ 不动）。
     *
     * ## ⭐ 为什么加问 service 10（**探针**，不是功能）
     *
     * 睡眠数据（`sleep_state.bin`（文件类型 14）/ `sleep_data.bin`（文件类型 15））走
     * **HiChain 的「维护 / 文件传输」service 10**（命令族 `0x0A`）⇒ **纯表侧**
     * （不碰账号、不碰云）
     * ⇒ ⇒ **表侧放不放行文件下载 = 官方位图的 `10.10`（`configureMaintenanceGetData`）那一位**
     * ⇒ ⇒ 一条 `0x0103` 就能读出来（**≈ 100 行代码**）。
     *
     * ⚠ **位图是按 service 独立**的（`ckd.java:222`）⇒ **多问一个 service 不会**让
     *   service 1 / 7 的位序错位 ⇒ ⇒ **只加这一个**（问多了表侧可能拒 ⇒ 不冒险）。
     */
    val PRIMARY_SERVICES: List<Int> = listOf(1, 7, SERVICE_MAINTENANCE)

    /**
     * **service 10 = 维护 / 文件传输**（HiChain 的 `0x0A` 命令族）。
     *
     * ⚠ **睡眠数据走这条通道**（`sleep_state.bin` / `sleep_data.bin`）
     * ⇒ ⇒ `10.10`（`configureMaintenanceGetData`）= **表侧放不放行文件下载**。
     */
    const val SERVICE_MAINTENANCE: Int = 10

    /**
     * **要问的 service → `0x0103` 的 service 条目**（官方顺序表里**那一整条**）。
     *
     * ⚠ **必须是官方顺序表的完整列表** ⇒ 少发会让位图错位（见 [OFFICIAL]）。
     * ⚠ 官方表里**没有**的 service ⇒ **跳过**（不编造顺序 ⇒ 绝不猜位序）。
     *
     * @param services 要问的 serviceId 列表（如 [PRIMARY_SERVICES]）。
     * @return 每个 service 的查询条目（**顺序 = 入参顺序**）。
     */
    fun capabilityEntries(services: List<Int>): List<HuaweiCapabilityQueryEntry> =
        services.mapNotNull { serviceId ->
            OFFICIAL[serviceId]?.let { HuaweiCapabilityQueryEntry(serviceId, it) }
        }

    /**
     * **官方那次实际问的 26 个 service**（`0x0103` 的条目区 = **291 字节** ⇒ 与官方抓包逐字节同长）。
     *
     * ```
     * 1,2,3,4,7,8,9,10,11,12,15,22,23,24,25,26,27,29,32,34,35,36,37,38,39,42
     * ```
     *
     * ## ⚠ 为什么不是「全部 34 个」
     *
     * 全部 34 个的条目区 = **343 字节** ⇒ 比官方多 52 ⇒ **必然包含表不支持的 service**
     * ⇒ 表侧可能直接拒（这是「命令字进了密文」之外的**第二个可疑点**）。
     *
     * ⚠ **这 26 个不是唯一解** —— 由「条目区 = 291」反推，DP 枚举出 **60+ 组**互不相同的解；
     * 本组是**其中语义最自然**的一组（支持健康 / GPS / 运动课程 / 姿态 / 表盘 / 音乐 / 闹钟 /
     * 天气 / 支付 / eSIM；**不支持** TWS / 睡眠呼吸 / HiCar / PHD / 经期 / SOS / HiWear /
     * WearEngine 这些外围生态）⇒ **按官方抓包长度精确命中 291**。
     *
     * ⚠ **最忠实的做法仍是「先问 `0x0102` 拿表自己的位图，再据此拼 `0x0103`」**
     * （官方就是这么做的）⇒ 见 `HuaweiBusinessCommand.supportedServicesPayload` /
     * `parseSupportedServices`（已按官方形态改好）。
     */
    val OFFICIAL_ASKED_SERVICES: List<Int> = listOf(
        1, 2, 3, 4, 7, 8, 9, 10, 11, 12, 15, 22, 23, 24, 25, 26, 27, 29, 32, 34, 35, 36, 37,
        38, 39, 42,
    )

    /**
     * **全部官方 service**（`0x0103` 全量查询用；**含 service 33**，且比官方多问 8 个）。
     *
     * ⚠ **不建议优先用**：条目区 343 字节 ⇒ 含表不支持的 service ⇒ 可能被拒。
     * ⇒ 只在 [OFFICIAL_ASKED_SERVICES] 也不回时作兜底。
     */
    val ALL_SERVICES: List<Int> = OFFICIAL.keys.sorted()

    /**
     * **我们关心的 commandId 的官方语义**（`ckz.java` 的 `DeviceCapability` setter 名）。
     *
     * ⚠ **只作日志/注释用**，不参与判定（判定只看位图本身）。
     */
    val SEMANTICS: Map<String, String> = mapOf(
        "1.4" to "支持设置时间",
        "1.7" to "取固件版本",
        "1.8" to "取电量",
        "1.9" to "自动亮屏",
        "1.10" to "免打扰",
        "1.13" to "恢复出厂",
        "1.14" to "支持配对设备",
        "1.16" to "取手机信息",
        "1.17" to "通知间隔",
        "1.18" to "活动类型",
        "1.19" to "支持认证设备",
        "1.33" to "默认开关",
        "1.34" to "智能家居联动",
        "1.35" to "设备广播通知",
        "1.36" to "手机信息",
        "1.41" to "遥控拍照",
        "1.43" to "AppId",
        "1.46" to "支持 HTTPS",
        "1.47" to "同步 WiFi",
        "1.48" to "用户设置",
        "1.49" to "相关设置",
        "1.50" to "时区 ID",
        "1.53" to "连接状态",
        "1.54" to "同步时间",
        "1.55" to "扩展能力",
        "7.3" to "运动总量",
        "7.5" to "压缩帧",
        "7.6" to "活动提醒",
        "7.7" to "活动提醒",
        "7.8" to "普通帧",
        "7.10" to "采样帧计数",
        "7.11" to "采样帧",
        "7.14" to "上报阈值",
        "7.16" to "预留同步",
        "7.19" to "心率区间",
        "7.21" to "取用户信息",
        "7.22" to "核心睡眠",
        "7.23" to "心率测量开关",
        "7.24" to "睡眠状态下发",
        "7.27" to "查询核心睡眠开关",
        "7.28" to "持续心率",
        "7.29" to "心率偏高提醒",
        "7.30" to "取心率偏高提醒数",
        "7.31" to "高/中强度运动",
        "7.33" to "HRR 心率",
        "7.34" to "心率偏低提醒",
        "7.35" to "下发静息心率",
        "7.36" to "血氧周期测量",
        "7.37" to "血氧偏低提醒",
        "7.40" to "跑步配速设置",
        "7.41" to "下发中高强度心率区间",
        "7.42" to "温度开关",
        "15.3" to "气压推送",
        // ⚠ service 10 = 维护 / 文件传输（`ckz.java:1249-1271`）
        "10.1" to "维护 / 文件传输通道",
        "10.9" to "维护及时性",
        "10.10" to "可取维护数据",
    )
}
