package com.anmusic.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.anmusic.player.data.LocalMediaScanner.SourceStatus
import com.anmusic.player.model.AppSettings
import com.anmusic.player.model.ExternalAudioFocusPolicy
import com.anmusic.player.model.HiddenItemEntry
import com.anmusic.player.model.ImportedFolder
import com.anmusic.player.model.SpeakerGuardMode
import com.anmusic.player.model.ThemeMode
import com.anmusic.player.security.SecurityUtils
import com.anmusic.player.security.AuthResult
import com.anmusic.player.security.LockStatus
import com.anmusic.player.viewmodel.SystemAuthPurpose
import com.anmusic.player.viewmodel.SystemAuthOutcome
import kotlinx.coroutines.launch
import com.anmusic.player.ui.components.HairlineDivider
import com.anmusic.player.ui.components.MinimalActionChip
import com.anmusic.player.ui.components.MinimalIconButton
import com.anmusic.player.ui.theme.AnMusicColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    importedFolders: List<ImportedFolder>,
    revokedSafFolders: Set<String>,
    sourceStatus: Map<String, SourceStatus>,
    excludedRecommendFolders: Set<String>,
    hiddenEntries: List<HiddenItemEntry>,
    canUseSystemAuth: Boolean,
    lockStatus: LockStatus,
    systemAuthPending: Boolean,
    systemAuthOutcome: SystemAuthOutcome?,
    onAuthenticateSystem: (SystemAuthPurpose, Boolean) -> Unit,
    onConsumeSystemAuthOutcome: (Long) -> Unit,
    onResetPin: suspend (String, String) -> AuthResult,
    onChangePin: suspend (String, String) -> AuthResult,
    onVerifySecurityAnswer: suspend (String) -> AuthResult,
    onBack: () -> Unit,
    onSelectTheme: (ThemeMode) -> Unit,
    onSelectFocusPolicy: (ExternalAudioFocusPolicy) -> Unit,
    onSelectRelockTimeout: (Int) -> Unit,
    onSelectSpeakerGuard: (SpeakerGuardMode) -> Unit,
    onTogglePrivacyMask: (Boolean) -> Unit,
    onSetPrivacyMaskTitle: (String) -> Unit,
    onToggleFlagSecure: (Boolean) -> Unit,
    onToggleRecommendDirectPlay: (Boolean) -> Unit,
    onToggleExcludeFolder: (String) -> Unit,
    onToggleVideoBgAudio: (Boolean) -> Unit,
    onSelectMinDuration: (Int) -> Unit,
    onImportSafFolder: () -> Unit,
    onRemoveImportedFolder: (String) -> Unit,
    onUnhideFolder: (String) -> Unit,
    onUnhideMediaItem: (String) -> Unit,
    onRestoreAllHidden: () -> Unit,
    folderNamesByPath: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier
) {
    val colors = AnMusicColors.current
    var showChangePinDialog by rememberSaveable { mutableStateOf(false) }
    var showPrivacyTitleDialog by remember { mutableStateOf(false) }
    var showHiddenItemsDialog by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MinimalIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                onClick = onBack
            )
            Text(
                text = "设置",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                modifier = Modifier.semantics { heading() }
            )
        }
        HairlineDivider()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // 1. Privacy & Security
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "隐私与防社死保护",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    modifier = Modifier.semantics { heading() }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("4 位应用 PIN", style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                        Text(if (canUseSystemAuth) "支持 PIN、生物识别或设备锁屏凭据解锁。" else "使用 PIN 解锁。", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    }
                    MinimalActionChip(
                        label = "重设密码",
                        compact = true,
                        onClick = { showChangePinDialog = true }
                    )
                }

                // Relock timeout
                Text("退后台后重新锁定", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                FlowRow(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(0 to "立即锁定", 60 to "1 分钟后", 300 to "5 分钟后").forEach { (sec, label) ->
                        MinimalActionChip(
                            label = label,
                            selected = settings.relockTimeoutSec == sec,
                            selectableOption = true,
                            compact = true,
                            onClick = { onSelectRelockTimeout(sec) }
                        )
                    }
                }

                // Speaker Guard Mode
                Text("未连耳机外放保护", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = colors.textPrimary)
                Text(
                    text = speakerGuardDescription(settings.speakerGuardMode),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                Column(Modifier.selectableGroup()) {
                    SpeakerGuardMode.entries.forEach { mode ->
                        val selected = settings.speakerGuardMode == mode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(selected, role = Role.RadioButton) { onSelectSpeakerGuard(mode) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = mode.labelZh(),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) colors.textPrimary else colors.textSecondary
                            )
                            if (selected) {
                                Text("当前", style = MaterialTheme.typography.labelSmall, color = colors.textPrimary, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Notification & Lockscreen Privacy Mask
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(settings.privacyMaskNotification, role = Role.Switch, onValueChange = onTogglePrivacyMask)
                        .semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("锁屏与通知栏隐私伪装", style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                        Text("隐藏真实文件名，显示为「${settings.privacyMaskTitle}」", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    }
                    Switch(
                        checked = settings.privacyMaskNotification,
                        onCheckedChange = null,
                        colors = SwitchDefaults.colors(checkedThumbColor = colors.onAccent, checkedTrackColor = colors.accent)
                    )
                }

                if (settings.privacyMaskNotification) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "伪装标题：${settings.privacyMaskTitle}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        MinimalActionChip(
                            label = "修改标题",
                            compact = true,
                            onClick = { showPrivacyTitleDialog = true }
                        )
                    }
                }

                // FLAG_SECURE
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(settings.flagSecureEnabled, role = Role.Switch, onValueChange = onToggleFlagSecure)
                        .semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("后台多任务防窥（FLAG_SECURE）", style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                        Text("切出多任务视图时隐藏画面内容与文件名", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    }
                    Switch(
                        checked = settings.flagSecureEnabled,
                        onCheckedChange = null,
                        colors = SwitchDefaults.colors(checkedThumbColor = colors.onAccent, checkedTrackColor = colors.accent)
                    )
                }
            }

            HairlineDivider()

            // 2. Recommender Settings
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "少听随机推荐",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    modifier = Modifier.semantics { heading() }
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(settings.recommendDirectPlay, role = Role.Switch, onValueChange = onToggleRecommendDirectPlay)
                        .semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("点击推荐直接开播", style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                        Text("关闭时弹出推荐卡片供确认播放、叠音或换一首", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    }
                    Switch(
                        checked = settings.recommendDirectPlay,
                        onCheckedChange = null,
                        colors = SwitchDefaults.colors(checkedThumbColor = colors.onAccent, checkedTrackColor = colors.accent)
                    )
                }
                if (excludedRecommendFolders.isNotEmpty()) {
                    Text("已排除不参与推荐的目录", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    excludedRecommendFolders.forEach { folder ->
                        val label = formatExcludedFolderLabel(folder, folderNamesByPath)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            MinimalActionChip(
                                label = "恢复",
                                compact = true,
                                accessibilityLabel = "恢复推荐目录 $label",
                                onClick = { onToggleExcludeFolder(folder) }
                            )
                        }
                    }
                }
            }

            HairlineDivider()

            // 3. Theme Mode
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "外观主题",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = "极简双主题：纯净素白 / 静谧纯黑，支持跟随系统自动切换",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                FlowRow(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ThemeMode.entries.forEach { mode ->
                        MinimalActionChip(
                            label = mode.labelZh(),
                            selected = settings.themeMode == mode,
                            selectableOption = true,
                            compact = true,
                            onClick = { onSelectTheme(mode) }
                        )
                    }
                }
            }

            HairlineDivider()

            // 4. External Audio Focus Policy
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "外部应用发声时的音频焦点策略",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = "App 内多轨与视频永不互相打断；来电时始终自动暂停，断开耳机/蓝牙行为遵循上方「外放防误播保护」设置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                Column(Modifier.selectableGroup()) {
                    ExternalAudioFocusPolicy.entries.forEach { policy ->
                        val selected = settings.audioFocusPolicy == policy
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(selected, role = Role.RadioButton) { onSelectFocusPolicy(policy) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = policy.labelZh(),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) colors.textPrimary else colors.textSecondary
                            )
                            if (selected) {
                                Text(
                                    text = "当前",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            HairlineDivider()

            // 5. Background Video Audio
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(settings.keepVideoAudioInBackground, role = Role.Switch, onValueChange = onToggleVideoBgAudio)
                    .semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "视频切后台 / 息屏继续播声音",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "开启后，切到桌面或锁屏时视频音频继续与后台音轨混播",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                Switch(
                    checked = settings.keepVideoAudioInBackground,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.onAccent,
                        checkedTrackColor = colors.accent
                    )
                )
            }

            HairlineDivider()

            // 6. Short Audio Noise Filter
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "短音频杂音过滤",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = "自动忽略短于指定时长的系统提示音、铃声或语音碎片（不影响视频）",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                val options = listOf(0 to "不过滤", 5 to "≥ 5秒", 10 to "≥ 10秒", 30 to "≥ 30秒", 60 to "≥ 60秒")
                FlowRow(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    options.forEach { (sec, label) ->
                        MinimalActionChip(
                            label = label,
                            selected = settings.minAudioDurationSec == sec,
                            selectableOption = true,
                            compact = true,
                            onClick = { onSelectMinDuration(sec) }
                        )
                    }
                }
            }

            HairlineDivider()

            // 7. Imported SAF Folders
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        modifier = Modifier.weight(1f).semantics { heading() },
                        text = "手动导入的本地文件夹",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary
                    )
                    MinimalActionChip(
                        label = "+ 导入目录",
                        selected = true,
                        compact = true,
                        onClick = onImportSafFolder
                    )
                }
                if (importedFolders.isEmpty()) {
                    Text(
                        text = "尚未手动导入自定义文件夹（已通过系统媒体库自动扫描常见目录）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                } else {
                    importedFolders.forEach { folder ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(folder.displayName, style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                                val issue = when {
                                    folder.treeUri in revokedSafFolders -> "访问权限已失效，请重新导入此目录或移除。"
                                    sourceStatus[folder.treeUri] == SourceStatus.PARTIAL -> "目录扫描不完整"
                                    sourceStatus[folder.treeUri] == SourceStatus.UNAVAILABLE -> "暂时无法读取目录"
                                    else -> null
                                }
                                if (issue != null) Text(issue, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                            }
                            MinimalIconButton(
                                icon = Icons.Rounded.DeleteOutline,
                                contentDescription = "移除导入文件夹 ${folder.displayName}",
                                onClick = { onRemoveImportedFolder(folder.treeUri) }
                            )
                        }
                    }
                }
            }

            HairlineDivider()

            // 8. Hidden Items Management
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "已隐藏项目（${hiddenEntries.size}）",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            text = "仅从应用列表隐藏，不会删除设备上的本地物理文件。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                    if (hiddenEntries.isNotEmpty()) {
                        MinimalActionChip(
                            label = "管理恢复",
                            selected = true,
                            compact = true,
                            onClick = { showHiddenItemsDialog = true }
                        )
                    }
                }
                if (hiddenEntries.isEmpty()) {
                    Text(
                        text = "当前没有已隐藏的文件夹或媒体文件。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textTertiary
                    )
                } else {
                    val hiddenFolderCount = hiddenEntries.count { it.isFolder }
                    val hiddenFileCount = hiddenEntries.size - hiddenFolderCount
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "包含 $hiddenFolderCount 个文件夹、$hiddenFileCount 个文件",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        MinimalActionChip(
                            label = "全部恢复",
                            compact = true,
                            onClick = onRestoreAllHidden
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showHiddenItemsDialog) {
        val hiddenFolders = remember(hiddenEntries) { hiddenEntries.filter { it.isFolder } }
        val hiddenFiles = remember(hiddenEntries) { hiddenEntries.filter { !it.isFolder } }
        AlertDialog(
            onDismissRequest = { showHiddenItemsDialog = false },
            containerColor = colors.background,
            title = {
                Text(
                    text = "已隐藏项目（${hiddenEntries.size}）",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary
                )
            },
            text = {
                if (hiddenEntries.isEmpty()) {
                    Text(
                        text = "所有项目均已恢复显示。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (hiddenFolders.isNotEmpty()) {
                            item(key = "header_folders") {
                                Text(
                                    text = "已隐藏文件夹（${hiddenFolders.size}）",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textSecondary
                                )
                            }
                            items(hiddenFolders, key = { "folder:${it.id}" }) { entry ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = entry.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    MinimalActionChip(
                                        label = "恢复",
                                        compact = true,
                                        accessibilityLabel = "恢复隐藏文件夹 ${entry.displayName}",
                                        onClick = { onUnhideFolder(entry.id) }
                                    )
                                }
                                HairlineDivider()
                            }
                        }
                        if (hiddenFiles.isNotEmpty()) {
                            item(key = "header_files") {
                                Text(
                                    text = "已隐藏文件（${hiddenFiles.size}）",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textSecondary,
                                    modifier = Modifier.padding(top = if (hiddenFolders.isNotEmpty()) 6.dp else 0.dp)
                                )
                            }
                            items(hiddenFiles, key = { "file:${it.id}" }) { entry ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = entry.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    MinimalActionChip(
                                        label = "恢复",
                                        compact = true,
                                        accessibilityLabel = "恢复隐藏文件 ${entry.displayName}",
                                        onClick = { onUnhideMediaItem(entry.id) }
                                    )
                                }
                                HairlineDivider()
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHiddenItemsDialog = false }) {
                    Text("完成", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                if (hiddenEntries.isNotEmpty()) {
                    TextButton(onClick = {
                        onRestoreAllHidden()
                        showHiddenItemsDialog = false
                    }) {
                        Text("全部恢复", color = colors.textSecondary)
                    }
                }
            }
        )
    }

    if (showPrivacyTitleDialog) {
        var titleInput by remember(settings.privacyMaskTitle) { mutableStateOf(settings.privacyMaskTitle) }
        AlertDialog(
            onDismissRequest = { showPrivacyTitleDialog = false },
            containerColor = colors.background,
            title = { Text("自定义锁屏伪装标题", color = colors.textPrimary) },
            text = {
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    placeholder = { Text("例如：专注白噪音 / 英语听力") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onSetPrivacyMaskTitle(titleInput)
                    showPrivacyTitleDialog = false
                }) {
                    Text("保存", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPrivacyTitleDialog = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        )
    }

    if (showChangePinDialog || systemAuthPending || systemAuthOutcome?.operation?.purpose == SystemAuthPurpose.SETTINGS_RECOVERY) {
        val scope = rememberCoroutineScope()
        var oldPin by remember { mutableStateOf("") }
        var newPin by remember { mutableStateOf("") }
        var confirmPin by remember { mutableStateOf("") }
        var answer by remember { mutableStateOf("") }
        var token by remember { mutableStateOf<String?>(null) }
        var useQuestion by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var resultUntil by remember { mutableStateOf(0L) }
        var error by remember { mutableStateOf<String?>(null) }
        val idle = !busy && !systemAuthPending
        val cooldown = remainingLockSeconds(maxOf(lockStatus.lockedUntilMs, resultUntil))
        val effectiveCooldown = if (!useQuestion && token != null) 0L else cooldown

        fun wipe() {
            oldPin = ""
            newPin = ""
            confirmPin = ""
            answer = ""
            token = null
            error = null
        }

        fun applyAuthResult(result: AuthResult, invalid: String) {
            error = authError(result, invalid)
            if (result is AuthResult.LockedUntil) resultUntil = result.epochMs
            if (result is AuthResult.Recovery) {
                wipe()
                token = result.token
                useQuestion = false
            }
        }

        LaunchedEffect(systemAuthOutcome?.operation?.id) {
            val outcome = systemAuthOutcome?.takeIf { it.operation.purpose == SystemAuthPurpose.SETTINGS_RECOVERY }
                ?: return@LaunchedEffect
            showChangePinDialog = true
            error = outcome.error
            outcome.result?.let { applyAuthResult(it, "系统验证已失效，请重新验证") }
            onConsumeSystemAuthOutcome(outcome.operation.id)
        }

        fun cancel() {
            if (!idle) return
            wipe()
            showChangePinDialog = false
        }

        AlertDialog(
            modifier = Modifier.imePadding(),
            onDismissRequest = ::cancel,
            containerColor = colors.background,
            title = { Text("修改应用密码") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when {
                        useQuestion -> {
                            Text(lockStatus.question)
                            SecureInput(answer, { answer = it }, "密保答案", enabled = idle)
                            TextButton(enabled = idle, onClick = { wipe(); useQuestion = false }) { Text("返回") }
                        }
                        else -> {
                            if (token == null) {
                                SecureInput(oldPin, { oldPin = it.filter { digit -> digit in '0'..'9' }.take(4) },
                                    "原 4 位密码", enabled = idle, numeric = true)
                                if (canUseSystemAuth) TextButton(enabled = idle, onClick = {
                                    wipe()
                                    onAuthenticateSystem(SystemAuthPurpose.SETTINGS_RECOVERY, false)
                                }) { Text("用生物识别或设备锁屏凭据重置") }
                                TextButton(enabled = idle, onClick = { wipe(); useQuestion = true }) { Text("用密保问题重置") }
                            } else Text("身份已验证，请在 60 秒内设置新密码。")
                            SecureInput(newPin, { newPin = it.filter { digit -> digit in '0'..'9' }.take(4) },
                                "新 4 位密码", enabled = idle, numeric = true)
                            SecureInput(confirmPin, { confirmPin = it.filter { digit -> digit in '0'..'9' }.take(4) },
                                "确认新密码", enabled = idle, numeric = true)
                        }
                    }
                    AuthFeedback(error, busy || systemAuthPending, effectiveCooldown)
                }
            },
            confirmButton = {
                TextButton(enabled = idle && effectiveCooldown == 0L, onClick = submit@{
                    if (useQuestion && answer.isBlank()) {
                        error = "请输入密保答案"
                        return@submit
                    }
                    if (!useQuestion && (!SecurityUtils.isValidFourDigitPin(newPin) || newPin != confirmPin)) {
                        error = "请输入两次一致的 4 位新密码"
                        return@submit
                    }
                    if (!useQuestion && token == null && !SecurityUtils.isValidFourDigitPin(oldPin)) {
                        error = "请输入原 4 位密码"
                        return@submit
                    }
                    val grant = token
                    busy = true
                    scope.launch {
                        try {
                            val result = when {
                                useQuestion -> onVerifySecurityAnswer(answer).also { answer = "" }
                                grant != null -> onResetPin(grant, newPin)
                                else -> onChangePin(oldPin, newPin)
                            }
                            if (result == AuthResult.Committed) {
                                wipe()
                                showChangePinDialog = false
                            } else {
                                val invalid = when {
                                    useQuestion -> "密保答案不正确"
                                    grant != null -> "重置授权已失效，请重新验证"
                                    else -> "原密码不正确"
                                }
                                if (grant != null && result !is AuthResult.Recovery) wipe()
                                if (!useQuestion) oldPin = ""
                                applyAuthResult(result, invalid)
                            }
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(if (useQuestion) "验证身份" else "保存密码") }
            },
            dismissButton = { TextButton(enabled = idle, onClick = ::cancel) { Text("取消") } }
        )
    }
}

internal fun speakerGuardDescription(mode: SpeakerGuardMode): String = when (mode) {
    SpeakerGuardMode.AUTO_MUTE ->
        "未连耳机起播时默认静音，播放中插上耳机将自动解除该自动静音恢复声音；有声播放中途拔出耳机将立即暂停（需手动恢复）。"
    SpeakerGuardMode.HEADPHONES_ONLY ->
        "仅允许连接有线或蓝牙耳机时播放，未连耳机将阻止起播；播放中途拔出耳机将立即暂停（需手动恢复）。"
    SpeakerGuardMode.OFF ->
        "关闭外放保护，允许直接使用扬声器外放；拔出耳机时不再自动暂停。"
}

/**
 * Formats an excluded recommendation folder identifier into a human-readable label.
 * Prefers known folder display names, then falls back to cleanly decoding SAF `content://` URIs
 * or stripping `mediastore://<volume>/` prefixes so raw internal URIs are never surfaced.
 */
fun formatExcludedFolderLabel(
    folderPath: String,
    folderNamesByPath: Map<String, String> = emptyMap()
): String {
    val trimmed = folderPath.trim()
    folderNamesByPath[folderPath]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    if (trimmed != folderPath) {
        folderNamesByPath[trimmed]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    if (trimmed.isEmpty()) return folderPath

    if (trimmed.startsWith("mediastore://", ignoreCase = true)) {
        val afterScheme = trimmed.substring("mediastore://".length).trim('/')
        val relative = afterScheme.substringAfter('/', "").trim('/')
        return relative.ifEmpty { afterScheme.ifEmpty { trimmed } }
    }

    if (trimmed.startsWith("content://", ignoreCase = true)) {
        val withoutQuery = trimmed.substringBefore('?').substringBefore('#')
        val afterScheme = withoutQuery.substring("content://".length)
        val pathPart = afterScheme.substringAfter('/', "")
        val docSegment = when {
            pathPart.contains("/document/") -> pathPart.substringAfterLast("/document/")
            pathPart.startsWith("document/") -> pathPart.removePrefix("document/")
            pathPart.contains("/tree/") -> pathPart.substringAfterLast("/tree/")
            pathPart.startsWith("tree/") -> pathPart.removePrefix("tree/")
            else -> pathPart
        }
        val decoded = decodeUriPathSafely(docSegment).trim('/')
        val afterColon = if (':' in decoded) decoded.substringAfterLast(':').trim('/') else decoded
        val lastReadable = afterColon.substringAfterLast('/').trim()
        if (lastReadable.isNotEmpty()) return lastReadable
        val beforeColon = decoded.substringBeforeLast(':').trim('/').substringAfterLast('/').trim()
        if (beforeColon.isNotEmpty()) return beforeColon
    }

    return trimmed.trim('/').ifEmpty { trimmed }
}

private fun decodeUriPathSafely(raw: String): String {
    if (!raw.contains('%')) return raw
    val bytes = ByteArray(raw.length)
    val out = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        if (raw[i] == '%' && i + 2 < raw.length) {
            var count = 0
            var j = i
            while (j + 2 < raw.length && raw[j] == '%') {
                val hi = Character.digit(raw[j + 1], 16)
                val lo = Character.digit(raw[j + 2], 16)
                if (hi < 0 || lo < 0) break
                bytes[count++] = ((hi shl 4) or lo).toByte()
                j += 3
            }
            if (count > 0) {
                out.append(String(bytes, 0, count, Charsets.UTF_8))
                i = j
                continue
            }
        }
        out.append(raw[i])
        i++
    }
    return out.toString()
}
