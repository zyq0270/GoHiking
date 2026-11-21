package com.gohiking.feature.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.driver.bt.VendorUnbindGuide
import com.gohiking.core.wearable.driver.bt.VendorUnbindGuides
import com.gohiking.core.wearable.domain.DeviceReason
import kotlinx.coroutines.delay

/**
 * 「首次连接须知」与「解绑指引卡」（PRD §6.11.5 / F-WEAR-31 / F-WEAR-32）。
 *
 * ## 两件东西，一件是**说明**、一件是**行动**
 *
 * | | 位置 | 形态 | 目的 |
 * |---|---|---|---|
 * | **首次连接须知** | 「添加设备」页顶部 | 一行标题，**默认收起** | 事先讲清楚：为什么要解绑、各家怎么解绑、数据互不影响 |
 * | **解绑指引卡** | 首次连接**失败**时 | 一张卡（带按钮） | 现在就要做的一步：去官方 App 解绑 → 回来重试 |
 *
 * ⚠ **诚实性**：我们**无法区分**「设备被官方 App 占用」与「设备没开机 / 没响应」——
 * 两种情况下手表都是「一个字节都不回」⇒ 所以在首次连接未完成时**一律**给这条指引
 * （它是最高概率的原因），但**标题与正文都不断言原因**（不说「一定是官方 App 占用了」）。
 *
 * ## 厂商 → 文案怎么配
 *
 * `core/wearable` 的 [VendorUnbindGuides] 只给**厂商键**与**官方 App 包名**（系统事实）；
 * 文案在 `core/resources`（中英两份），**按厂商键**在本文件里配（[vendorCopy]）。
 * ⇒ 新增一家厂商要改 4 处，见 `VendorUnbindGuides` 的 KDoc。
 */

/**
 * 厂商键 → 文案资源（**按厂商给文案**，不是一段通用说明）。
 *
 * @property appNameRes 官方 App 名（**0 = 没有官方 App** ⇒ 不给「去解绑」按钮）。
 * @property stepsRes 解绑步骤正文。
 * @property labelRes 厂商名（须知里列步骤时用）。
 */
private data class VendorUnbindCopy(
    val appNameRes: Int,
    val stepsRes: Int,
    val labelRes: Int,
)

/** 厂商键 → 文案资源。**新增厂商就往这里加一条**。 */
private fun vendorCopy(vendorKey: String): VendorUnbindCopy = when (vendorKey) {
    VendorUnbindGuides.KEY_HUAWEI -> VendorUnbindCopy(
        appNameRes = CoreR.string.wear_unbind_app_huawei,
        stepsRes = CoreR.string.wear_unbind_steps_huawei,
        labelRes = CoreR.string.wear_unbind_vendor_huawei,
    )
    // ⚠ LuckRing 的官方 App **只能用来解绑**（它会占住 Bluetooth peer，第三方连不上）
    //   ⇒ 这里给的是「去官方 App 解绑」的入口，不是取数入口。
    VendorUnbindGuides.KEY_LUCKRING -> VendorUnbindCopy(
        appNameRes = CoreR.string.wear_unbind_app_luckring,
        stepsRes = CoreR.string.wear_unbind_steps_luckring,
        labelRes = CoreR.string.wear_unbind_vendor_luckring,
    )
    else -> VendorUnbindCopy(
        appNameRes = 0,
        stepsRes = CoreR.string.wear_unbind_steps_generic,
        labelRes = CoreR.string.wear_unbind_vendor_generic,
    )
}

/**
 * 这次失败**要不要**给解绑指引？
 *
 * PRD §6.11.5：「首次连接未完成（超时 / 被拒）时**一律**给出这条指引」——
 * 因为**无法区分**「被官方 App 占用」与「设备没响应 / 没开机」。
 *
 * ⚠ 例外：**全局阻塞**（没权限 / 蓝牙关着 / 设备压根不在系统里配对）——
 * 这三种**根本没开始连设备**，它们的原因句与行动句（`wear_reason_*`）已经说清了，
 * 再摆一张「去解绑」的卡只会误导。
 */
internal fun shouldShowUnbindGuide(reason: DeviceReason): Boolean = when (reason) {
    DeviceReason.PERMISSION_MISSING,
    DeviceReason.ADAPTER_OFF,
    DeviceReason.NOT_PAIRED,
    -> false

    else -> true
}

/**
 * **「首次连接须知」**（F-WEAR-32）。
 *
 * ⚠ **不打扰**：默认**收起**（只露出一行标题），点一下才展开正文；
 * 位置在「添加设备」页顶部 ⇒ 一进来就看得见、但不用读。
 */
@Composable
internal fun WearFirstConnectNotice(
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 厂商步骤清单：**已知的厂商在前**，最后补一行「其他品牌」的通用做法。
    val vendorRows = remember {
        VendorUnbindGuides.knownVendorKeys.map { vendorCopy(it) } +
            vendorCopy(VendorUnbindGuides.KEY_GENERIC)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = stringResource(CoreR.string.wear_pair_notice_title),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = stringResource(
                        if (expanded) {
                            CoreR.string.wear_pair_notice_collapse
                        } else {
                            CoreR.string.wear_pair_notice_expand
                        },
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                    Text(
                        text = stringResource(CoreR.string.wear_pair_notice_why),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(CoreR.string.wear_pair_notice_steps_title),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    vendorRows.forEach { row ->
                        Row(modifier = Modifier.padding(bottom = 6.dp)) {
                            Text(
                                text = stringResource(row.labelRes),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.width(72.dp),
                            )
                            Text(
                                text = stringResource(row.stepsRes),
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(CoreR.string.wear_pair_notice_data),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * **解绑指引卡**（F-WEAR-31）：首次连接没连上时，**现在就能做的一步**。
 *
 * 卡里给的东西：中性标题（**不断言原因**）+ 按厂商的正文 + 解绑步骤 +
 * 「去解绑」（能跳官方 App）+「重试连接」（**由用户点**，不自动重试）。
 *
 * @param deviceName 这台设备的**真实名字**（认不出名字时界面给「这台设备」兜底）。
 * @param guide 厂商事实（厂商键 + 官方 App 包名）。
 * @param onRetry 重试连接（**只重连这一台**）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WearUnbindGuideCard(
    deviceName: String,
    guide: VendorUnbindGuide,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val copy = remember(guide.vendorKey) { vendorCopy(guide.vendorKey) }
    val appPackage = guide.officialAppPackage
    // ⚠ **官方 App 装没装**：用 `getLaunchIntentForPackage` 判（它同时做了包可见性过滤）。
    //   没装 ⇒ 按钮**置灰**并说明，绝不让用户点一个没反应的东西。
    val appIntent = remember(context, appPackage) {
        appPackage?.let { launchIntentOf(context, it) }
    }
    val appInstalled = appIntent != null

    // ⚠ **不做冷却倒计时**：失败负缓存是**防手抖连点**的，而「重试」是**用户主动**的动作
    //   ⇒ 主动重试会先作废负缓存（`HealthRepository.invalidateConnectCache`）
    //   ⇒ 这里点一下就**真的重新连**，不必等 60 s（PRD §6.11.5 的「解绑后一键重试」）。

    val displayName = deviceName.ifBlank { stringResource(CoreR.string.wear_device_unnamed) }
    val appName = if (copy.appNameRes != 0) stringResource(copy.appNameRes) else null

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(CoreR.string.wear_pair_unbind_card_title),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (appName != null) {
                    stringResource(
                        CoreR.string.wear_pair_unbind_card_body,
                        displayName,
                        appName,
                    )
                } else {
                    stringResource(CoreR.string.wear_pair_unbind_card_body_generic, displayName)
                },
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(CoreR.string.wear_pair_unbind_steps_label, stringResource(copy.stepsRes)),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
            )

            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (appName != null) {
                    if (appInstalled) {
                        // 官方 App 在 ⇒ **主行动**是「去解绑」。
                        Button(
                            onClick = {
                                appIntent?.let { intent ->
                                    launchVendorApp(context, intent, appPackage.orEmpty())
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(CoreR.string.wear_pair_unbind_open_app, appName))
                        }
                        OutlinedButton(
                            onClick = onRetry,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(CoreR.string.wear_pair_unbind_retry))
                        }
                    } else {
                        // ⚠ 官方 App 没装 ⇒ **不给一个点了没反应的按钮**：置灰 + 说清楚。
                        OutlinedButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(CoreR.string.wear_pair_unbind_open_app, appName))
                        }
                        Button(
                            onClick = onRetry,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(CoreR.string.wear_pair_unbind_retry))
                        }
                    }
                } else {
                    // 没有已知的官方 App ⇒ 只有「重试」。
                    Button(
                        onClick = onRetry,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(CoreR.string.wear_pair_unbind_retry))
                    }
                }
            }

            if (appName != null && !appInstalled) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(
                        CoreR.string.wear_pair_unbind_app_missing,
                        appName,
                        appPackage.orEmpty(),
                    ),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
                )
            }
        }
    }
}

/**
 * 官方 App 的启动意图（**null = 没装 / 不可见**）。
 *
 * ⚠ Android 11+ 有**包可见性过滤**：不声明 `<queries>` 就算是装了这个包也查不到
 * ⇒ 声明在 `feature/settings/src/main/AndroidManifest.xml`（见 `VendorUnbindGuides` 的 KDoc）。
 */
private fun launchIntentOf(context: Context, packageName: String): Intent? =
    runCatching { context.packageManager.getLaunchIntentForPackage(packageName) }.getOrNull()

/**
 * 打开厂商官方 App。
 *
 * ⚠ **不许点了没反应**：万一厂商 App 被禁用 / 启动失败（极少见），
 * 退一步把用户送到系统「应用信息」页（每个 Android 都有这个页面）——
 * 那里能启用 / 卸载它，路径仍然走得通。
 */
private fun launchVendorApp(context: Context, intent: Intent, packageName: String): Boolean {
    if (runCatching { context.startActivity(intent) }.isSuccess) return true
    val appInfo = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:$packageName"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(appInfo) }.isSuccess
}
