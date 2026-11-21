package com.gohiking.core.wearable.driver.huawei.sleepflow

import java.io.File

/**
 * **离线标定台的运行结果**。
 *
 * @property dir 实际用上的目录（⚠ **跳过 ⇒ null**）。
 * @property skipped 是否**跳过**（⚠ 文件不在 ⇒ 跳过，**不是失败**）。
 * @property skipReason 跳过的原因（⚠ 跳过时才有）。
 * @property outcome 协调结果（⚠ **跳过 ⇒ null**）。
 * @property text **诊断表文本**（⚠ 跳过 ⇒ 空串；缺 `sleep_data.bin` ⇒ 只有元信息行）。
 */
class HuaweiSleepBenchResult(
    val dir: File?,
    val skipped: Boolean,
    val skipReason: String?,
    val outcome: HuaweiSleepOutcome?,
    val text: String,
)

/**
 * **PC 端离线标定台** —— 「把真机文件放目录里 ⇒ 本机跑 ⇒ 看那张逐分钟表」。
 *
 * ## ⚠⚠ **审查修复：STD-1-11 / SPC-1-05** —— 本文件**只被测试引用** ⇒ ⇒ **移出生产源集**
 *
 * - ⚠ 原先它住在 `core/wearable/src/main/...` ⇒ ⇒ **会打进 APK**（规格没要求把
 *   「本机目录约定 + 离线标定台」带进生产包）⇒ ⇒ 现在住在
 *   `core/wearable/src/test/.../huawei/sleepflow/`（**包名不变** ⇒ 测试侧 import 不用改）；
 * - ⚠ 依赖方向**合法**：test 源集可以依赖 main 源集（[HuaweiSleepCoordinator] 仍在 main）。
 *
 * ## ⭐⭐ 它解决什么问题（明天标定用）
 *
 * - 取证报告 §3.7 说「权重与阈值**必须**真机标定」⇒ ⇒ 但**标定前得先看得见数据**
 *   ⇒ ⇒ 本标定台把 `sleep_state.bin` + `sleep_data.bin` 变成一张
 *   ⇒ ⇒ **「分钟起点 / 体动 / HR / RMSSD / SDNN / 标量」**的紧凑表
 *   ⇒ ⇒ **照着表定阈值**（⚠ 不许拍脑袋）；
 * - ⇒ ⇒ **改阈值 ⇒ 本机几秒重跑**（**不用再连表**）。
 *
 * ## ⭐ 它**复用生产代码**（不是另写一套解析）
 *
 * - 走的是 [HuaweiSleepCoordinator] ⇒ ⇒ 与真机**同一条路**
 *   ⇒ ⇒ 标定台看到的东西 = 真机落库看到的东西（**不会**「台上能跑、真机跑不通」）。
 *
 * ## ⚠ 文件不在 ⇒ **跳过**（不是失败）
 *
 * - 今天文件还没取下来 ⇒ ⇒ 标定台今天必然是「跳过」⇒ ⇒ **测试必须照样通过**；
 * - ⇒ ⇒ 明天文件到位 ⇒ **直接就能用**（不用改代码）。
 */
object HuaweiSleepBench {

    /**
     * **跑一次标定台**。
     *
     * @param tzOffsetMinutes **时区偏移（分钟）**（东八区 = `480`）—— ⚠ **注入**
     *   （不读系统默认时区 ⇒ 表里的 `HH:mm` 是可复现的）。
     * @param deviceId 设备稳定 id（⚠ 只是来源 wire 串用 ⇒ 标定台给个占位即可）。
     * @param sourceName 来源显示名（可空）。
     * @param explicitDir 显式指定目录（**空白 ⇒ 按 [SleepFileSources.candidateDirs] 的顺序找**）。
     */
    fun run(
        tzOffsetMinutes: Int = 480,
        deviceId: String = "calibration-bench",
        sourceName: String? = null,
        explicitDir: String? = null,
    ): HuaweiSleepBenchResult {
        val candidates = SleepFileSources.candidateDirs(explicitDir)
        val dir = candidates.firstOrNull { SleepFileSources.hasSleepFiles(it) }
        if (dir == null) {
            return HuaweiSleepBenchResult(
                dir = null,
                skipped = true,
                skipReason = "候选目录里都没有 ${SleepFileSources.STATE_FILE_NAME} / " +
                    "${SleepFileSources.DATA_FILE_NAME}（候选：${candidates.joinToString { it.path }}）",
                outcome = null,
                text = "",
            )
        }
        val stateBytes = SleepFileSources.readState(dir)
        val dataBytes = SleepFileSources.readData(dir)
        if (stateBytes == null && dataBytes == null) {
            return HuaweiSleepBenchResult(
                dir = dir,
                skipped = true,
                skipReason = "目录存在但两个文件都读不出来（${dir.path}）",
                outcome = null,
                text = "",
            )
        }
        val outcome = HuaweiSleepCoordinator.coordinate(
            HuaweiSleepRequest(
                stateBytes = stateBytes,
                dataBytes = dataBytes,
                tzOffsetMinutes = tzOffsetMinutes,
                deviceId = deviceId,
                sourceName = sourceName,
            ),
        )
        return HuaweiSleepBenchResult(
            dir = dir,
            skipped = false,
            skipReason = null,
            outcome = outcome,
            text = outcome.diagnostics?.text.orEmpty(),
        )
    }
}
