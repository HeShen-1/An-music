package com.anmusic.player.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.anmusic.player.audio.LoopResult
import com.anmusic.player.audio.PlaybackGate
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.LoopMode
import com.anmusic.player.model.MixPreset
import com.anmusic.player.model.MixerUiState
import com.anmusic.player.model.Playlist
import com.anmusic.player.model.TimestampBookmark
import com.anmusic.player.model.TrackState
import com.anmusic.player.ui.components.AccessibleThinSlider
import com.anmusic.player.ui.components.HairlineDivider
import com.anmusic.player.ui.components.MinimalActionChip
import com.anmusic.player.ui.components.MinimalEmptyState
import com.anmusic.player.ui.components.MinimalIconButton
import com.anmusic.player.ui.components.MinimalTextControl
import com.anmusic.player.ui.components.SpeedSelectorDialog
import com.anmusic.player.ui.components.TimelineSlider
import com.anmusic.player.ui.components.formatDurationMs
import com.anmusic.player.ui.components.formatSpeed
import com.anmusic.player.ui.theme.AnMusicColors
import com.anmusic.player.ui.components.playbackStateLabel
import com.anmusic.player.viewmodel.failureMessage
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MixerScreen(
    mixerState: MixerUiState,
    presets: List<MixPreset>,
    playlists: List<Playlist>,
    allMedia: List<LocalMediaItem>,
    bookmarksByUri: Map<String, List<TimestampBookmark>>,
    aliases: Map<String, String>,
    resolvePlaylistItems: (Playlist) -> List<LocalMediaItem>,
    onGoToLibrary: () -> Unit,
    onToggleGlobalPauseResume: () -> Unit,
    onSetGlobalStereo: (mono: Boolean, balance: Float) -> Unit,
    onStartSleepTimer: (Int) -> Int,
    onCancelSleepTimer: () -> Unit,
    onPrimaryPrevious: () -> Unit,
    onPrimaryNext: () -> Unit,
    onToggleTrackPlay: (String) -> Unit,
    onSeekTrack: (String, Long) -> Unit,
    onJumpToBookmark: (String, Long) -> PlaybackGate,
    onSeekTrackBackward15s: (String) -> Unit,
    onSeekTrackForward15s: (String) -> Unit,
    onSetTrackVolume: (String, Int) -> Unit,
    onSetTrackSpeed: (String, Float) -> Unit,
    onCycleTrackLoop: (String) -> Unit,
    onToggleTrackMute: (String) -> Unit,
    onToggleTrackSolo: (String) -> Unit,
    onAddBookmark: suspend (mediaUri: String, positionMs: Long, label: String) -> String?,
    onDeleteBookmark: suspend (mediaUri: String, bookmarkId: String) -> String?,
    onSetTrackAbStart: (String, Long) -> LoopResult,
    onSetTrackAbEnd: (String, Long) -> LoopResult,
    onClearTrackAbLoop: (String) -> Unit,
    onRemoveOverlay: (String) -> Unit,
    onSwitchTrackMedia: (String, LocalMediaItem, List<LocalMediaItem>) -> PlaybackGate,
    onSwitchTrackQueueIndex: (String, Int) -> PlaybackGate,
    onSavePreset: suspend (String) -> String?,
    onRestorePreset: (MixPreset) -> Unit,
    onDeletePreset: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = AnMusicColors.current
    val tracks = mixerState.allAudioTracks

    var showSavePresetDialog by remember { mutableStateOf(false) }
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    var showStereoDialog by remember { mutableStateOf(false) }
    var speedDialogTrack by remember { mutableStateOf<TrackState?>(null) }
    var queueDialogTrack by remember { mutableStateOf<TrackState?>(null) }
    var bookmarkDialogTrack by remember { mutableStateOf<TrackState?>(null) }
    val liveBookmarkTrack = tracks.liveTarget(bookmarkDialogTrack)
    val liveSpeedTrack = tracks.liveTarget(speedDialogTrack)
    val liveQueueTrack = tracks.liveTarget(queueDialogTrack)
    LaunchedEffect(liveBookmarkTrack?.trackId, liveSpeedTrack?.trackId, liveQueueTrack?.trackId) {
        if (liveBookmarkTrack == null) bookmarkDialogTrack = null
        if (liveSpeedTrack == null) speedDialogTrack = null
        if (liveQueueTrack == null) queueDialogTrack = null
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.Center
        ) {
            MinimalIconButton(
                icon = Icons.Rounded.Headphones,
                contentDescription = "全局声道设置（单耳 Mono 与左右平衡）",
                tint = if (mixerState.monoDownmix || abs(mixerState.stereoBalance) > 0.05f) colors.accent else colors.textSecondary,
                containerColor = if (mixerState.monoDownmix || abs(mixerState.stereoBalance) > 0.05f) colors.accentSubtle else Color.Transparent,
                onClick = { showStereoDialog = true }
            )
            MinimalIconButton(
                icon = Icons.Rounded.Bedtime,
                contentDescription = "睡眠定时与平滑淡出",
                tint = if (mixerState.sleepTimerRemainingMs != null) colors.accent else colors.textSecondary,
                containerColor = if (mixerState.sleepTimerRemainingMs != null) colors.accentSubtle else Color.Transparent,
                stateDescriptionText = when {
                    mixerState.sleepTimerRemainingMs == null -> "定时关闭"
                    mixerState.sleepTimerRemainingMs <= 15_000L -> "正在淡出"
                    else -> "定时已开启"
                },
                onClick = { showSleepTimerDialog = true }
            )
            MinimalIconButton(
                icon = Icons.Rounded.BookmarkAdd,
                contentDescription = "保存当前多轨组合为混音预设",
                enabled = tracks.isNotEmpty(),
                onClick = { showSavePresetDialog = true }
            )
            if (tracks.isNotEmpty() || mixerState.videoTrack.media != null) {
                MinimalActionChip(
                    label = if (mixerState.hasPlayIntent) "全部暂停" else if (mixerState.hasGlobalPauseSnapshot) "全部恢复" else "全部播放",
                    selected = true,
                    compact = true,
                    accessibilityLabel = when {
                        mixerState.hasPlayIntent -> "一键全部暂停所有音轨"
                        mixerState.hasGlobalPauseSnapshot -> "按暂停前状态恢复播放"
                        else -> "播放全部已加载的音轨"
                    },
                    onClick = onToggleGlobalPauseResume
                )
            }
        }
        HairlineDivider()

        if (mixerState.showHighTrackCountWarning) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface)
                    .padding(horizontal = 20.dp, vertical = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                Text(
                    text = "提示：当前同时开启超过 6 轨，部分机型可能受硬件解码器数量限制。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
            HairlineDivider()
        }

        if (presets.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "场景预设",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textTertiary
                )
                presets.forEach { preset ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MinimalActionChip(
                            label = "${preset.name} (${preset.tracks.size})",
                            compact = true,
                            onClick = { onRestorePreset(preset) }
                        )
                        MinimalIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "删除预设 ${preset.name}",
                            iconSize = 16.dp,
                            visualSize = 28.dp,
                            onClick = { onDeletePreset(preset.id) }
                        )
                    }
                }
            }
            HairlineDivider()
        }

        if (tracks.isEmpty()) {
            MinimalEmptyState(
                title = "混音台为空",
                subtitle = "去曲库点击音频开始主播放，或点“+ 叠音”同时叠加多条独立音轨。",
                actionLabel = "前往曲库选择文件",
                onAction = onGoToLibrary
            )
        } else {
            val roleBadges = remember(tracks) { buildTrackRoleBadges(tracks) }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(tracks, key = { it.trackId }) { track ->
                    val dimmed = track.isMuted
                    val canonical = aliases[track.media.uri] ?: track.media.uri
                    val bmCount = (bookmarksByUri[canonical] ?: bookmarksByUri[track.media.uri]).orEmpty().size
                    TrackMixerCard(
                        track = track,
                        roleBadge = roleBadges[track.trackId],
                        dimmed = dimmed,
                        bookmarkCount = bmCount,
                        onPrevious = if (track.isPrimary) onPrimaryPrevious else null,
                        onNext = if (track.isPrimary) onPrimaryNext else null,
                        onTogglePlay = { onToggleTrackPlay(track.trackId) },
                        onSeek = { onSeekTrack(track.trackId, it) },
                        onBackward15s = { onSeekTrackBackward15s(track.trackId) },
                        onForward15s = { onSeekTrackForward15s(track.trackId) },
                        onVolumeChange = { onSetTrackVolume(track.trackId, it) },
                        onOpenSpeedDialog = { speedDialogTrack = track },
                        onCycleLoop = { onCycleTrackLoop(track.trackId) },
                        onToggleMute = { onToggleTrackMute(track.trackId) },
                        onToggleSolo = { onToggleTrackSolo(track.trackId) },
                        onOpenBookmarks = { bookmarkDialogTrack = track },
                        onClearAbLoop = { onClearTrackAbLoop(track.trackId) },
                        onOpenQueuePicker = { queueDialogTrack = track },
                        onRemove = if (!track.isPrimary) ({ onRemoveOverlay(track.trackId) }) else null
                    )
                }
            }
        }
    }

    if (showStereoDialog) {
        ModalBottomSheet(
            onDismissRequest = { showStereoDialog = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.background
        ) {
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
                .navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("全局声道设置", style = MaterialTheme.typography.titleMedium)
                Text("同时作用于全部音轨和视频声道。")
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                        value = mixerState.monoDownmix, role = Role.Switch,
                        onValueChange = { onSetGlobalStereo(it, mixerState.stereoBalance) }
                    ), verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("双耳合并单声道（Mono）", modifier = Modifier.weight(1f))
                    Switch(checked = mixerState.monoDownmix, onCheckedChange = null)
                }
                val balPct = (mixerState.stereoBalance * 100).roundToInt()
                val balanceLabel = when {
                    balPct < -2 -> "偏左 ${-balPct}%"
                    balPct > 2 -> "偏右 $balPct%"
                    else -> "居中平衡"
                }
                Text("左右声道平衡 · $balanceLabel")
                AccessibleThinSlider(mixerState.stereoBalance, -1f..1f,
                    unityTickValue = 0f, snapTolerance = 0.08f,
                    onValueChange = { onSetGlobalStereo(mixerState.monoDownmix, it) },
                    contentDescription = "左右声道平衡", valueTextDescription = { balanceLabel })
                FlowRow {
                    TextButton(onClick = { onSetGlobalStereo(false, 0f) }) { Text("恢复默认") }
                    TextButton(onClick = { showStereoDialog = false }) { Text("完成") }
                }
            }
        }
    }

    if (showSleepTimerDialog) {
        var customMinutes by remember { mutableStateOf("") }
        var minuteError by remember { mutableStateOf(false) }
        var confirmation by remember { mutableStateOf<String?>(null) }
        fun start(minutes: Int) {
            val applied = onStartSleepTimer(minutes)
            minuteError = false
            confirmation = "已开启睡眠定时：$applied 分钟后淡出暂停"
        }
        ModalBottomSheet(
            onDismissRequest = { showSleepTimerDialog = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.background
        ) {
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).imePadding()
                .verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("睡眠定时", style = MaterialTheme.typography.titleMedium)
                Text("到期前 15 秒渐弱淡出，到期时暂停所有音轨与视频。")
                mixerState.sleepTimerRemainingMs?.let { Text("当前剩余：${formatDurationMs(it)}") }
                confirmation?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                FlowRow {
                    listOf(15, 30, 45, 60, 90).forEach { minutes ->
                        MinimalActionChip("$minutes 分钟", compact = true, onClick = { start(minutes) })
                    }
                }
                OutlinedTextField(
                    value = customMinutes,
                    onValueChange = { customMinutes = it; minuteError = false },
                    label = { Text("自定义分钟") },
                    singleLine = true,
                    isError = minuteError,
                    supportingText = { if (minuteError) Text("请输入 1 至 360 的整数") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow {
                    TextButton(onClick = {
                        val minutes = parseSleepMinutes(customMinutes)
                        if (minutes == null) minuteError = true else start(minutes)
                    }) { Text("启动") }
                    if (mixerState.sleepTimerRemainingMs != null) TextButton(onClick = {
                        onCancelSleepTimer()
                        confirmation = "已取消睡眠定时"
                    }) { Text("取消定时") }
                    TextButton(onClick = { showSleepTimerDialog = false }) { Text("关闭") }
                }
            }
        }
    }

    liveBookmarkTrack?.let { latest ->
        val scope = rememberCoroutineScope()
        var saving by remember { mutableStateOf(false) }
        val canonical = aliases[latest.media.uri] ?: latest.media.uri
        val bookmarks = bookmarksByUri[canonical].orEmpty()
        var noteText by remember(latest.media.uri) { mutableStateOf("") }
        var message by remember(latest.trackId, latest.media.uri) { mutableStateOf<String?>(null) }
        val ab = latest.abLoop

        fun seek(bookmark: TimestampBookmark, play: Boolean) {
            val outside = ab?.isActive == true && (bookmark.positionMs < ab.startMs || bookmark.positionMs >= ab.endMs!!)
            val result = if (play) onJumpToBookmark(latest.trackId, bookmark.positionMs) else {
                onSeekTrack(latest.trackId, bookmark.positionMs)
                PlaybackGate.Allowed
            }
            message = result.failureMessage() ?: when {
                outside -> "已跳到区间外并清除 A–B 循环"
                result is PlaybackGate.AllowedAutoMuted -> "未检测到耳机，已默认静音播放"
                else -> "已跳转至 ${formatDurationMs(bookmark.positionMs)}"
            }
        }

        AlertDialog(
            modifier = Modifier.imePadding(),
            onDismissRequest = { if (!saving) bookmarkDialogTrack = null },
            containerColor = colors.background,
            title = { Text("书签与 A–B 区间 · ${latest.media.title}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text(when {
                            ab == null -> "A–B 区间未开启 · ${formatDurationMs(latest.positionMs)}"
                            ab.isActive -> "A–B 循环：${formatDurationMs(ab.startMs)} – ${formatDurationMs(ab.endMs!!)}"
                            else -> "已设起点 A：${formatDurationMs(ab.startMs)}，请再设终点 B"
                        })
                        FlowRow {
                            MinimalActionChip("设起点 A", compact = true, onClick = {
                                message = loopFeedback(onSetTrackAbStart(latest.trackId, latest.positionMs))
                            })
                            MinimalActionChip("设终点 B", compact = true, onClick = {
                                message = loopFeedback(onSetTrackAbEnd(latest.trackId, latest.positionMs))
                            })
                            if (ab != null) MinimalActionChip("清除 A–B", compact = true, onClick = {
                                onClearTrackAbLoop(latest.trackId)
                                message = "已清除 A–B 循环"
                            })
                        }
                        Text("跳转到 A–B 区间外会清除循环。")
                        HairlineDivider()
                        OutlinedTextField(noteText, { noteText = it }, label = { Text("备注（可选）") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        TextButton(enabled = !saving, onClick = {
                            val position = latest.positionMs
                            val label = noteText.ifBlank { "标记 ${formatDurationMs(position)}" }
                            saving = true
                            scope.launch {
                                try {
                                    val error = onAddBookmark(latest.media.uri, position, label)
                                    message = error ?: "已保存书签"
                                    if (error == null) noteText = ""
                                } finally { saving = false }
                            }
                        }) { Text("添加当前时间的书签") }
                    }
                    if (bookmarks.isEmpty()) item { Text("暂无书签。") }
                    items(bookmarks, key = { it.id }) { bookmark ->
                        Text("${bookmark.label} · ${formatDurationMs(bookmark.positionMs)}")
                        FlowRow {
                            MinimalTextControl("跳转", onClick = { seek(bookmark, false) })
                            MinimalTextControl("跳转并播放", onClick = { seek(bookmark, true) })
                            MinimalTextControl("设 A", onClick = {
                                message = loopFeedback(onSetTrackAbStart(latest.trackId, bookmark.positionMs))
                            })
                            MinimalTextControl("设 B", onClick = {
                                message = loopFeedback(onSetTrackAbEnd(latest.trackId, bookmark.positionMs))
                            })
                            MinimalIconButton(Icons.Rounded.DeleteOutline, "删除书签 ${bookmark.label}", enabled = !saving,
                                onClick = {
                                    saving = true
                                    scope.launch {
                                        try {
                                            message = onDeleteBookmark(latest.media.uri, bookmark.id) ?: "已删除书签"
                                        } finally { saving = false }
                                    }
                                })
                        }
                        HairlineDivider()
                    }
                }
            },
            confirmButton = {
                Column(Modifier.fillMaxWidth()) {
                    (if (saving) "正在保存…" else message)?.let {
                        Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    TextButton(enabled = !saving, onClick = { bookmarkDialogTrack = null }, modifier = Modifier.align(Alignment.End)) { Text("完成") }
                }
            }
        )
    }

    // Save Mix Preset Dialog
    if (showSavePresetDialog) {
        val scope = rememberCoroutineScope()
        var presetName by remember { mutableStateOf("") }
        var saving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            modifier = Modifier.imePadding(),
            onDismissRequest = { if (!saving) showSavePresetDialog = false },
            containerColor = colors.background,
            title = { Text("保存混音场景预设", color = colors.textPrimary) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "将保存当前 ${tracks.size} 条音轨及各自的音量、倍速、循环模式与 A–B 区间。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    OutlinedTextField(
                        value = presetName,
                        enabled = !saving,
                        onValueChange = { presetName = it; error = null },
                        placeholder = { Text("例如：专注学习、深夜助眠") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    (if (saving) "正在保存…" else error)?.let {
                        Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        val name = presetName.ifBlank { "混音场景 ${presets.size + 1}" }
                        saving = true
                        scope.launch {
                            try {
                                error = onSavePreset(name)
                                if (error == null) showSavePresetDialog = false
                            } finally { saving = false }
                        }
                    }
                ) {
                    Text("保存", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { showSavePresetDialog = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        )
    }

    // Speed Selector Dialog
    liveSpeedTrack?.let { latest ->
        SpeedSelectorDialog(
            currentSpeed = latest.speed,
            onSelectSpeed = { onSetTrackSpeed(latest.trackId, it) },
            onDismiss = { speedDialogTrack = null }
        )
    }

    // Track Queue / Playlist Switcher Dialog
    liveQueueTrack?.let { latest ->
        var selectedPlaylistId by remember { mutableStateOf<String?>(null) }
        val selectedPlaylist = playlists.firstOrNull { it.id == selectedPlaylistId }
        var error by remember(latest.trackId, latest.media.uri) { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { queueDialogTrack = null },
            containerColor = colors.background,
            title = {
                Text(
                    text = if (selectedPlaylist == null) "切歌 · ${latest.label}" else "歌单：${selectedPlaylist.name}",
                    color = colors.textPrimary
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        MinimalActionChip(
                            label = "当前队列 (${latest.queue.size})",
                            selected = selectedPlaylist == null,
                            compact = true,
                            onClick = { selectedPlaylistId = null }
                        )
                        playlists.forEach { pl ->
                            MinimalActionChip(
                                label = pl.name,
                                selected = selectedPlaylist?.id == pl.id,
                                compact = true,
                                onClick = { selectedPlaylistId = pl.id }
                            )
                        }
                    }

                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    val listItems = if (selectedPlaylist == null) {
                        latest.queue.ifEmpty { listOf(latest.media) }
                    } else {
                        resolvePlaylistItems(selectedPlaylist)
                    }

                    if (listItems.isEmpty()) {
                        Text(
                            text = "暂无可切换曲目",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    } else {
                        LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                            val keys = queueRowKeys(listItems)
                            itemsIndexed(listItems, key = { index, _ -> keys[index] }) { idx, item ->
                                val isCurrent = if (selectedPlaylist == null) idx == latest.queueIndex
                                    else item.uri == latest.media.uri
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            val gate = if (selectedPlaylist == null) {
                                                onSwitchTrackQueueIndex(latest.trackId, idx)
                                            } else {
                                                onSwitchTrackMedia(latest.trackId, item, listItems)
                                            }
                                            error = gate.failureMessage()
                                            if (error == null) queueDialogTrack = null
                                        }
                                        .padding(vertical = 10.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isCurrent) colors.textPrimary else colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (isCurrent) {
                                        Text(
                                            text = "当前",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textPrimary
                                        )
                                    }
                                }
                                HairlineDivider()
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { queueDialogTrack = null }) {
                    Text("关闭", color = colors.textPrimary)
                }
            }
        )
    }
}

@Composable
private fun TrackMixerCard(
    track: TrackState,
    roleBadge: String?,
    dimmed: Boolean,
    bookmarkCount: Int,
    onPrevious: (() -> Unit)?,
    onNext: (() -> Unit)?,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onBackward15s: () -> Unit,
    onForward15s: () -> Unit,
    onVolumeChange: (Int) -> Unit,
    onOpenSpeedDialog: () -> Unit,
    onCycleLoop: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSolo: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onClearAbLoop: () -> Unit,
    onOpenQueuePicker: () -> Unit,
    onRemove: (() -> Unit)?
) {
    val colors = AnMusicColors.current
    val cardShape = RoundedCornerShape(14.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.divider), cardShape)
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp)
    ) {
        // Row 1: Role Badge + Title + Bookmarks/A-B + Queue + Remove
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!roleBadge.isNullOrBlank()) {
                Text(
                    text = roleBadge,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (track.isPrimary) colors.onAccent else colors.textPrimary,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (track.isPrimary) colors.accent else colors.accentSubtle)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = track.media.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (dimmed) colors.textSecondary else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            MinimalIconButton(
                icon = Icons.Rounded.BookmarkBorder,
                contentDescription = "书签打点与 A-B 区间循环",
                tint = if (track.abLoop != null || bookmarkCount > 0) colors.accent else colors.textSecondary,
                iconSize = 19.dp,
                onClick = onOpenBookmarks
            )
            MinimalIconButton(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                contentDescription = "为 ${track.media.title} 从歌单或队列切歌",
                iconSize = 19.dp,
                onClick = onOpenQueuePicker
            )
            if (onRemove != null) {
                MinimalIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "移除音轨 ${track.media.title}",
                    iconSize = 19.dp,
                    onClick = onRemove
                )
            }
        }

        if (track.isAutoMutedByGuard) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp, top = 4.dp)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "解除外放自动静音并开声",
                        onClick = onToggleMute
                    )
                    .semantics {
                        contentDescription = "${track.media.title} 外放已自动静音，点此开声"
                        liveRegion = LiveRegionMode.Polite
                    },
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accent)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeOff,
                        contentDescription = null,
                        tint = colors.onAccent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "外放已自动静音 · 点此开声",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onAccent,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Subtle inline A-B indicator ONLY when A-B is active
        track.abLoop?.let { ab ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 6.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val label = if (ab.isActive) {
                    "A-B 循环：${formatDurationMs(ab.startMs)} – ${formatDurationMs(ab.endMs!!)}"
                } else {
                    "A-B 起点已设：${formatDurationMs(ab.startMs)}（点书签图标设终点 B）"
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.accent,
                    modifier = Modifier.weight(1f)
                )
                MinimalTextControl(
                    label = "关闭",
                    textColor = colors.textSecondary,
                    onClick = onClearAbLoop
                )
            }
        }

        if (track.errorMessage != null) {
            Text(
                text = track.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = colors.boostWarning,
                modifier = Modifier
                    .padding(end = 6.dp, top = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }

        // Row 2: Clean Thin Timeline Scrubber
        Box(modifier = Modifier.padding(end = 8.dp)) {
            TimelineSlider(
                mediaUri = track.media.uri,
                positionMs = track.positionMs,
                durationMs = track.durationMs,
                onSeek = onSeek,
                label = "${track.media.title} 播放进度"
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onPrevious != null && track.queue.size > 1) {
                MinimalIconButton(Icons.Rounded.SkipPrevious, "主播放器上一首", onClick = onPrevious)
            }
            MinimalTextControl("−15", compactSlot = true, modifier = Modifier.size(48.dp),
                accessibilityLabel = "${track.media.title} 回退 15 秒", onClick = onBackward15s)
            MinimalIconButton(
                icon = if (track.playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (track.playWhenReady) "暂停 ${track.media.title}" else "播放 ${track.media.title}",
                stateDescriptionText = playbackStateLabel(track.isPlaying, track.isBuffering, track.playWhenReady),
                tint = colors.onAccent, containerColor = colors.accent, visualSize = 32.dp, onClick = onTogglePlay
            )
            MinimalTextControl("+15", compactSlot = true, modifier = Modifier.size(48.dp),
                accessibilityLabel = "${track.media.title} 快进 15 秒", onClick = onForward15s)
            if (onNext != null && track.queue.size > 1) {
                MinimalIconButton(Icons.Rounded.SkipNext, "主播放器下一首", onClick = onNext)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            MinimalTextControl(
                label = formatSpeed(track.speed),
                emphasized = track.speed != 1f,
                accessibilityLabel = "调节 ${track.media.title} 播放倍速",
                accessibilityState = formatSpeed(track.speed),
                onClick = onOpenSpeedDialog
            )
            MinimalIconButton(
                icon = if (track.loopMode == LoopMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                contentDescription = "切换循环模式",
                stateDescriptionText = track.loopMode.labelZh(),
                tint = if (track.loopMode == LoopMode.NONE) colors.textTertiary else colors.textPrimary,
                containerColor = if (track.loopMode != LoopMode.NONE) colors.accentSubtle else Color.Transparent,
                visualSize = 30.dp,
                onClick = onCycleLoop
            )
        }

        HairlineDivider(modifier = Modifier.padding(end = 8.dp, top = 2.dp))

        // Row 4: Output Row (Mute Speaker Toggle | 0–200% Volume Slider | % | Solo Compact Toggle)
        val isBoosted = track.volumePercent > 100
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MinimalIconButton(
                icon = if (track.isMuted || track.volumePercent == 0) {
                    Icons.AutoMirrored.Rounded.VolumeOff
                } else {
                    Icons.AutoMirrored.Rounded.VolumeUp
                },
                contentDescription = if (track.isMuted) "取消静音 ${track.media.title}" else "静音 ${track.media.title}",
                stateDescriptionText = if (track.isMuted) "已静音" else "未静音",
                tint = when {
                    track.isMuted -> colors.boostWarning
                    isBoosted -> colors.boostWarning
                    else -> colors.textSecondary
                },
                iconSize = 19.dp,
                toggled = track.isMuted,
                onClick = onToggleMute
            )

            var volumePreview by remember(track.trackId) { mutableStateOf<Int?>(null) }
            AccessibleThinSlider(
                value = track.volumePercent.toFloat(),
                valueRange = 0f..200f,
                unityTickValue = 100f,
                snapTolerance = 4f,
                commitOnRelease = track.isMuted,
                onPreviewChange = { volumePreview = it?.toInt() },
                activeTrackColor = if (isBoosted) colors.boostWarning else colors.accent,
                thumbColor = if (isBoosted) colors.boostWarning else colors.accent,
                onValueChange = { onVolumeChange(it.toInt()) },
                contentDescription = "${track.media.title} 独立音量",
                valueTextDescription = { "${it.toInt()}%${if (it > 100f) " 增益放大" else ""}" },
                modifier = Modifier.weight(1f)
            )

            Spacer(modifier = Modifier.width(6.dp))

            val displayedVolume = volumePreview ?: track.volumePercent
            Text(
                text = if (track.isMuted) {
                    volumePreview?.let { "静音 ($it%)" } ?: "静音"
                } else {
                    "$displayedVolume%" + if (displayedVolume > 100) " 增益" else ""
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (displayedVolume > 100) FontWeight.Bold else FontWeight.Medium,
                color = if (displayedVolume > 100) colors.boostWarning else colors.textSecondary
            )

            Spacer(modifier = Modifier.width(4.dp))

            MinimalActionChip(
                label = "独奏",
                selected = track.isSolo,
                compact = true,
                accessibilityLabel = "${track.media.title} 独奏开关",
                toggled = track.isSolo,
                onClick = onToggleSolo
            )
        }
    }
}


internal fun buildTrackRoleBadges(tracks: List<TrackState>): Map<String, String> {
    val uriCounts = tracks.groupingBy { it.media.uri }.eachCount()
    val uriSeen = mutableMapOf<String, Int>()
    var overlayIndex = 0
    return buildMap {
        tracks.forEach { track ->
            val base = if (track.isPrimary) {
                "主轨"
            } else {
                overlayIndex++
                "叠音 $overlayIndex"
            }
            val totalForUri = uriCounts[track.media.uri] ?: 1
            val label = if (totalForUri > 1) {
                val copyNum = (uriSeen[track.media.uri] ?: 0) + 1
                uriSeen[track.media.uri] = copyNum
                "$base · #$copyNum"
            } else {
                base
            }
            put(track.trackId, label)
        }
    }
}

internal fun parseSleepMinutes(text: String): Int? =
    text.takeIf { input -> input.isNotEmpty() && input.all { it in '0'..'9' } }
        ?.toIntOrNull()?.takeIf { it in 1..360 }

internal fun queueRowKeys(items: List<LocalMediaItem>): List<String> {
    val counts = mutableMapOf<String, Int>()
    return items.map { item ->
        val ordinal = counts.getOrDefault(item.uri, 0)
        counts[item.uri] = ordinal + 1
        "${item.uri.length}:${item.uri}:$ordinal"
    }
}

private fun List<TrackState>.liveTarget(target: TrackState?): TrackState? =
    firstOrNull { it.trackId == target?.trackId && it.media.uri == target.media.uri }

internal fun loopFeedback(result: LoopResult): String = when (result) {
    LoopResult.APPLIED -> "已更新 A–B 区间"
    LoopResult.TRACK_MISSING -> "音轨已不可用"
    LoopResult.START_REQUIRED -> "请先设置起点 A"
    LoopResult.OUTSIDE_DURATION -> "时间点超出文件时长"
    LoopResult.SPAN_TOO_SHORT -> "终点 B 必须比起点 A 晚至少 300 毫秒"
}
