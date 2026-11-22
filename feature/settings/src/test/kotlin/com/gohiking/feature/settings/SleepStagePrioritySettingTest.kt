package com.gohiking.feature.settings

import com.gohiking.core.datastore.AppSettings
import com.gohiking.core.wearable.domain.DEFAULT_SLEEP_STAGE_PRIORITY
import com.gohiking.core.wearable.domain.sleepStagePriorityOf
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * **睡眠阶段优先级的落库默认值与领域默认值必须一致**（审查整改：**D-151**）。
 *
 * ## ⭐ 为什么需要这条**跨模块**的测试
 *
 * ⚠⚠ **本仓有两处「缺省」**：
 * - `core:datastore` 的 `AppSettings.sleepStagePriority` = **字面量**（⚠ 因为
 *   `core:datastore` **不依赖** `core:wearable` ⇒ ⇒ 只能用字符串）；
 * - `core:wearable` 的 `DEFAULT_SLEEP_STAGE_PRIORITY` = **领域列表**。
 *
 * ⚠ 两处**必须逐字一致** ⇒ ⇒ 否则「用户没设过」时读到的顺序**不是**缺省那一条
 * ⇒ ⇒ 表现为「设置里显示深睡优先、但合并时按别的顺序择优」⇒ **两套口径**（最坏的形态）。
 * ⇒ ⇒ **本模块同时看得见两个 core 模块** ⇒ ⇒ 钉在这里。
 */
class SleepStagePrioritySettingTest {

    @Test
    fun `落库默认值解析后等于领域缺省顺序`() {
        assertEquals(
            "core:datastore 的字面量默认值必须解析成 core:wearable 的缺省顺序",
            DEFAULT_SLEEP_STAGE_PRIORITY,
            sleepStagePriorityOf(AppSettings().sleepStagePriority),
        )
    }

    @Test
    fun `落库默认值是四档的可编辑顺序`() {
        assertEquals(
            "DEEP>LIGHT>REM>AWAKE",
            AppSettings().sleepStagePriority,
        )
    }
}
