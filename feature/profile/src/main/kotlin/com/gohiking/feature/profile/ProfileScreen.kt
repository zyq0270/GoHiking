// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gohiking.core.datastore.MAX_NICKNAME_LENGTH
import com.gohiking.core.resources.R as CoreR
import kotlinx.coroutines.launch

/**
 * 个人信息页（P-21，DEV §5.2）。
 *
 * 「我的」Tab 的落地页：**不是**设置页 —— 设置页（P-14）由本页底部的「设置」按钮进入。
 *
 * 三块内容：
 * - 本机用户信息区：默认头像 + 可编辑昵称（**无账号体系**，昵称只存本机）；
 * - 累计统计：已完成次数 / 总里程 / 总爬升 / 总时长（与 P-10 记录列表页同源同口径）；
 * - 「设置」按钮 → P-14。
 *
 * v0.7.0：累计统计下方加换机备份弱提示，[onBackupNow] 由 app 壳层接线（立即触发全量 ZIP 备份），
 * 带默认值，老调用点无需改动。
 */
@Composable
fun ProfileScreen(
    settingsRepository: com.gohiking.core.datastore.SettingsRepository,
    tripRepository: com.gohiking.core.data.repository.TripRepository,
    onOpenSettings: () -> Unit,
    onOpenAbout: () -> Unit,
    onBackupNow: () -> Unit = {},
    extraBottomPadding: Dp = 0.dp, // Tab 模式：底部 tabbar 高度
    modifier: Modifier = Modifier,
): Unit {
    val viewModel: ProfileViewModel = viewModel(
        factory = viewModelFactory {
            initializer { ProfileViewModel(settingsRepository, tripRepository) }
        },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(CoreR.string.common_tab_me),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )

        // ---- 本机用户信息区 ----
        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .clickable { editing = true },
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(30.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.nickname.ifBlank {
                            stringResource(CoreR.string.prof_nickname_default)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.nickname.isBlank()) {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(CoreR.string.prof_nickname_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                )
            }
        }

        // ---- 累计统计（2×2）----
        Spacer(Modifier.height(12.dp))
        when {
            state.loading -> {
                Box(
                    modifier = Modifier.fillMaxWidth().height(160.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            state.loadFailed -> {
                Column(
                    modifier = Modifier.fillMaxWidth().height(160.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = stringResource(CoreR.string.error_generic),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = viewModel::retryLoad) {
                        Text(stringResource(CoreR.string.common_action_retry))
                    }
                }
            }
            else -> {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatCard(
                        value = state.tripCount.toString(),
                        label = stringResource(CoreR.string.prof_stat_trips),
                        modifier = Modifier.weight(1f),
                    )
                    StatCard(
                        value = state.totalDistanceText,
                        label = stringResource(CoreR.string.prof_stat_distance),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatCard(
                        value = state.totalAscentText ?: stringResource(CoreR.string.common_stat_unknown),
                        label = stringResource(CoreR.string.prof_stat_ascent),
                        modifier = Modifier.weight(1f),
                    )
                    StatCard(
                        value = state.totalDurationText,
                        label = stringResource(CoreR.string.prof_stat_duration),
                        modifier = Modifier.weight(1f),
                    )
                }
                if (state.tripCount == 0) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(CoreR.string.prof_empty_stats),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // v0.7.0 换机备份弱提示：数据仅存本机，点击立即触发全量 ZIP 备份（app 壳层接线）。
        Text(
            text = stringResource(CoreR.string.set_data_backup_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onBackupNow() }
                .padding(vertical = 10.dp),
        )

        // ---- 入口区（P-14 设置 / P-15 关于）----
        Spacer(Modifier.height(20.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenSettings() },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(16.dp),
            ) {
                Text(
                    text = stringResource(CoreR.string.set_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                )
            }
        }
        // 「关于」入口从设置页迁到这里（2026-11-11 真机反馈）：
        // 「我的」页是个人信息页的落点，「关于」属于「关于我」，不该藏在设置页里。
        Spacer(Modifier.height(10.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenAbout() },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(16.dp),
            ) {
                Text(
                    text = stringResource(CoreR.string.about_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                )
            }
        }
        Spacer(Modifier.height(32.dp + extraBottomPadding))
    }

    // ---- 昵称编辑对话框 ----
    if (editing) {
        NicknameDialog(
            current = state.nickname,
            saving = state.nicknameSaving,
            saveFailed = state.nicknameSaveFailed,
            onDismiss = { editing = false },
            onConfirm = { value ->
                scope.launch {
                    if (viewModel.setNickname(value)) editing = false
                }
            },
        )
    }
}

/** 统计卡片（数值 + 标签） */
@Composable
private fun StatCard(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
): Unit {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp, horizontal = 8.dp),
        ) {
            Text(
                text = value,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
}

/** 昵称编辑对话框（F-PROF-01：仅本机，无账号） */
@Composable
private fun NicknameDialog(
    current: String,
    saving: Boolean,
    saveFailed: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
): Unit {
    var text by remember { mutableStateOf(current.take(MAX_NICKNAME_LENGTH)) }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(CoreR.string.prof_edit_nickname)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(MAX_NICKNAME_LENGTH) },
                singleLine = true,
                enabled = !saving,
                isError = saveFailed,
                label = { Text(stringResource(CoreR.string.prof_nickname_label)) },
                supportingText = {
                    Column {
                        Text(
                            stringResource(
                                CoreR.string.prof_nickname_counter,
                                text.length,
                                MAX_NICKNAME_LENGTH,
                            ),
                        )
                        if (saveFailed) {
                            Text(
                                text = stringResource(CoreR.string.rec_save_failed),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                },
            )
        },
        confirmButton = {
            Button(onClick = { onConfirm(text) }, enabled = !saving) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(stringResource(CoreR.string.common_action_save))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) {
                Text(stringResource(CoreR.string.common_action_cancel))
            }
        },
    )
}
