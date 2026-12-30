package com.anmusic.player.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.anmusic.player.data.AudioPreferenceEngine
import com.anmusic.player.data.AudioPreferenceEngine.PreferenceTagDimension
import com.anmusic.player.data.AudioPreferenceEngine.StatsDurationBucket
import com.anmusic.player.data.AudioPreferenceEngine.StatsMediaScope
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.MediaStat
import com.anmusic.player.ui.components.HairlineDivider
import com.anmusic.player.ui.components.MinimalActionChip
import com.anmusic.player.ui.components.MinimalEmptyState
import com.anmusic.player.ui.components.MinimalIconButton
import com.anmusic.player.ui.components.MinimalTextControl
import com.anmusic.player.ui.theme.AnMusicColors
import com.anmusic.player.viewmodel.AppUiState
import com.anmusic.player.viewmodel.LibraryPlayback

internal fun formatStatsSummaryDuration(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000L
    return when {
        totalSec == 0L -> "0 秒"
        totalSec < 60L -> "$totalSec 秒"
        totalSec < 3600L -> {
            val mins = totalSec / 60L
            val secs = totalSec % 60L
            if (secs == 0L) "$mins 分钟" else "${mins}分 ${secs}秒"
        }
        else -> {
            val hours = totalSec / 3600L
            val mins = (totalSec % 3600L) / 60L
            if (mins == 0L) "$hours 小时" else "${hours}小时 ${mins}分"
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatsScreen(
    appState: AppUiState,
    playback: LibraryPlayback,
    buildDashboard: (
        scope: StatsMediaScope,
        activeTagFilters: Map<PreferenceTagDimension, String>,
        activeAuthorFilter: String?,
        activeDurationFilter: StatsDurationBucket?,
        similarRefreshSeed: Int,
        unlistenedRefreshSeed: Int
    ) -> AudioPreferenceEngine.AudioDashboard,
    getStatFor: (String) -> MediaStat?,
    onSelectScope: (StatsMediaScope) -> Unit,
    onPlayAudio: (LocalMediaItem, List<LocalMediaItem>) -> Unit,
    onAddOverlay: (LocalMediaItem, List<LocalMediaItem>) -> Unit,
    onSyncRemoteCatalog: () -> Unit,
    onScrapeJavMetadata: () -> Unit,
    onAutoTagAllMedia: () -> Unit,
    onAddCustomKeyword: (String) -> Unit,
    onRemoveCustomKeyword: (String) -> Unit,
    onToggleBlockedKeyword: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = AnMusicColors.current
    val mediaScope = if (appState.statsScope == StatsMediaScope.VIDEO) StatsMediaScope.VIDEO else StatsMediaScope.AUDIO
    var selectedVideoTypeTag by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedStudioTag by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedActressTag by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPlayTag by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPersonaTag by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedThemeTag by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedCustomTag by rememberSaveable { mutableStateOf<String?>(null) }
    var activeAuthorFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var activeDurationFilter by rememberSaveable { mutableStateOf<StatsDurationBucket?>(null) }
    var similarRefreshSeed by rememberSaveable { mutableIntStateOf(0) }
    var unlistenedRefreshSeed by rememberSaveable { mutableIntStateOf(0) }
    var showAllProfileTags by rememberSaveable { mutableStateOf(false) }
    var showKeywordDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(appState.blockedPreferenceKeywords) {
        val blocked = appState.blockedPreferenceKeywords
        fun isBlocked(value: String?) = value != null && blocked.any { it.equals(value, ignoreCase = true) }
        if (isBlocked(selectedVideoTypeTag)) selectedVideoTypeTag = null
        if (isBlocked(selectedStudioTag)) selectedStudioTag = null
        if (isBlocked(selectedActressTag)) selectedActressTag = null
        if (isBlocked(selectedPlayTag)) selectedPlayTag = null
        if (isBlocked(selectedPersonaTag)) selectedPersonaTag = null
        if (isBlocked(selectedThemeTag)) selectedThemeTag = null
        if (isBlocked(selectedCustomTag)) selectedCustomTag = null
        if (isBlocked(activeAuthorFilter)) activeAuthorFilter = null
    }

    val activeTagFilters = remember(
        selectedVideoTypeTag, selectedStudioTag, selectedActressTag,
        selectedPlayTag, selectedPersonaTag, selectedThemeTag, selectedCustomTag
    ) {
        buildMap {
            selectedVideoTypeTag?.let { put(PreferenceTagDimension.VIDEO_TYPE, it) }
            selectedStudioTag?.let { put(PreferenceTagDimension.STUDIO, it) }
            selectedActressTag?.let { put(PreferenceTagDimension.ACTRESS, it) }
            selectedPlayTag?.let { put(PreferenceTagDimension.PLAY, it) }
            selectedPersonaTag?.let { put(PreferenceTagDimension.PERSONA, it) }
            selectedThemeTag?.let { put(PreferenceTagDimension.THEME, it) }
            selectedCustomTag?.let { put(PreferenceTagDimension.CUSTOM, it) }
        }
    }

    fun toggleDimensionFilter(dim: PreferenceTagDimension, label: String) {
        when (dim) {
            PreferenceTagDimension.VIDEO_TYPE -> selectedVideoTypeTag = if (selectedVideoTypeTag.equals(label, ignoreCase = true)) null else label
            PreferenceTagDimension.STUDIO -> selectedStudioTag = if (selectedStudioTag.equals(label, ignoreCase = true)) null else label
            PreferenceTagDimension.ACTRESS -> selectedActressTag = if (selectedActressTag.equals(label, ignoreCase = true)) null else label
            PreferenceTagDimension.PLAY -> selectedPlayTag = if (selectedPlayTag.equals(label, ignoreCase = true)) null else label
            PreferenceTagDimension.PERSONA -> selectedPersonaTag = if (selectedPersonaTag.equals(label, ignoreCase = true)) null else label
            PreferenceTagDimension.THEME -> selectedThemeTag = if (selectedThemeTag.equals(label, ignoreCase = true)) null else label
            PreferenceTagDimension.CUSTOM -> selectedCustomTag = if (selectedCustomTag.equals(label, ignoreCase = true)) null else label
        }
        similarRefreshSeed = 0
    }

    fun clearAllFilters() {
        selectedVideoTypeTag = null
        selectedStudioTag = null
        selectedActressTag = null
        selectedPlayTag = null
        selectedPersonaTag = null
        selectedThemeTag = null
        selectedCustomTag = null
        activeAuthorFilter = null
        activeDurationFilter = null
        similarRefreshSeed = 0
    }

    val hasAnyFilter = activeTagFilters.isNotEmpty() || activeAuthorFilter != null || activeDurationFilter != null

    val dashboard = remember(
        appState.allMedia,
        appState.remoteMedia,
        appState.remoteAudioCatalog,
        appState.mediaStats,
        appState.aliases,
        appState.favoriteUris,
        appState.tagsByUri,
        appState.playlists,
        appState.excludedRecommendUris,
        appState.excludedRecommendFolders,
        appState.hiddenMediaUris,
        appState.hiddenFolderPaths,
        appState.customPreferenceKeywords,
        appState.blockedPreferenceKeywords,
        appState.javMetadataByCode,
        mediaScope,
        activeTagFilters,
        activeAuthorFilter,
        activeDurationFilter,
        similarRefreshSeed,
        unlistenedRefreshSeed
    ) {
        buildDashboard(
            mediaScope,
            activeTagFilters,
            activeAuthorFilter,
            activeDurationFilter,
            similarRefreshSeed,
            unlistenedRefreshSeed
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .navigationBarsPadding()
    ) {
        // Top App Bar (no left back icon to avoid accidental taps; system back gesture returns)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "收听统计",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() }
            )
            if (appState.webDavSources.isNotEmpty()) {
                MinimalIconButton(
                    icon = Icons.Rounded.Sync,
                    contentDescription = "同步远程音声索引",
                    enabled = !appState.isSyncingRemoteCatalog,
                    onClick = onSyncRemoteCatalog
                )
            }
            MinimalIconButton(
                icon = Icons.Rounded.Tune,
                contentDescription = "管理偏好关键词",
                onClick = { showKeywordDialog = true }
            )
        }
        if (appState.isSyncingRemoteCatalog || appState.isScrapingJavMetadata) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = colors.accent,
                trackColor = colors.divider
            )
        } else {
            HairlineDivider()
        }

        // Compact scope switch (音声 / 视频 strictly separated) + manual JAV metadata lookup on Video scope
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(StatsMediaScope.AUDIO, StatsMediaScope.VIDEO).forEach { scopeOption ->
                MinimalActionChip(
                    label = scopeOption.label,
                    selected = mediaScope == scopeOption,
                    compact = true,
                    selectionRole = Role.Tab,
                    onClick = {
                        if (mediaScope != scopeOption) {
                            onSelectScope(scopeOption)
                            clearAllFilters()
                        }
                    }
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            if (mediaScope == StatsMediaScope.VIDEO) {
                MinimalActionChip(
                    label = if (appState.isScrapingJavMetadata) "补全中…" else "补全信息",
                    selected = false,
                    compact = true,
                    onClick = {
                        if (!appState.isScrapingJavMetadata) onScrapeJavMetadata()
                    }
                )
            }
        }
        appState.javScrapeProgress?.let { progress ->
            Text(
                text = progress,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )
        }
        HairlineDivider()

        if (dashboard.totalAudioCount == 0) {
            MinimalEmptyState(
                title = "暂无可统计的音声",
                subtitle = if (appState.webDavSources.isNotEmpty()) {
                    "可点击右上角同步远程索引，或在曲库导入本地音频。"
                } else {
                    "导入本地音频或在曲库「远程」连接后，这里会生成你的收听看板与推荐。"
                },
                actionLabel = if (appState.webDavSources.isNotEmpty() && !appState.isSyncingRemoteCatalog) "同步远程索引" else null,
                onAction = if (appState.webDavSources.isNotEmpty() && !appState.isSyncingRemoteCatalog) onSyncRemoteCatalog else null
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp)
            ) {
                // 1. Compact 1-Row 3-Metric Summary Strip
                item(key = "summary_strip") {
                    StatsSummaryStrip(
                        totalListenMs = dashboard.totalListenMs,
                        totalPlays = dashboard.totalPlays,
                        listenedAudioCount = dashboard.listenedAudioCount,
                        totalAudioCount = dashboard.totalAudioCount,
                        coverageLabel = when (mediaScope) {
                            StatsMediaScope.AUDIO -> "已听 / 总数"
                            StatsMediaScope.VIDEO -> "已看 / 总数"
                            StatsMediaScope.ALL -> "已播 / 总数"
                        },
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                    )
                }

                // 2. Preference Profile (DLsite 3-Dimension Tags + Video Type + Custom + Authors/Series)
                if (dashboard.hasAnyPreferenceProfile) {
                    item(key = "preference_profile") {
                        val totalTagCount = dashboard.tagsByDimension.values.sumOf { it.size }
                        val hasHiddenFacets = dashboard.tagsByDimension.values.any { it.size > 5 } ||
                            dashboard.topAuthors.size > 5
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "偏好画像",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.textPrimary,
                                    modifier = Modifier
                                        .weight(1f)
                                        .semantics { heading() }
                                )
                                if (hasHiddenFacets) {
                                    MinimalTextControl(
                                        label = if (showAllProfileTags) "收起" else "展开全部 ($totalTagCount)",
                                        textColor = colors.textSecondary,
                                        onClick = { showAllProfileTags = !showAllProfileTags }
                                    )
                                }
                            }

                            if (mediaScope == StatsMediaScope.VIDEO && dashboard.durationCounts.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = "时长",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textTertiary
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        StatsDurationBucket.entries.forEach { bucket ->
                                            val count = dashboard.durationCounts[bucket] ?: 0
                                            if (count > 0) {
                                                val selected = activeDurationFilter == bucket
                                                MinimalActionChip(
                                                    label = "${bucket.label} $count",
                                                    selected = selected,
                                                    compact = true,
                                                    onClick = {
                                                        activeDurationFilter = if (selected) null else bucket
                                                        similarRefreshSeed = 0
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            PreferenceTagDimension.entries.forEach { dim ->
                                val allFacets = dashboard.tagsByDimension[dim].orEmpty()
                                if (allFacets.isNotEmpty()) {
                                    val activeForDim = activeTagFilters[dim]
                                    val visibleFacets = if (showAllProfileTags || allFacets.size <= 5) {
                                        allFacets
                                    } else {
                                        val topFive = allFacets.take(5)
                                        val extraActive = activeForDim?.let { sel ->
                                            allFacets.firstOrNull { it.label.equals(sel, ignoreCase = true) }
                                        }?.takeIf { sel -> topFive.none { it.label.equals(sel.label, ignoreCase = true) } }
                                        if (extraActive != null) topFive + extraActive else topFive
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = dim.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textTertiary
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            visibleFacets.forEach { facet ->
                                                val selected = activeTagFilters[dim].equals(facet.label, ignoreCase = true)
                                                MinimalActionChip(
                                                    label = "${facet.label} ${facet.audioCount}",
                                                    selected = selected,
                                                    compact = true,
                                                    onClick = { toggleDimensionFilter(dim, facet.label) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (dashboard.topAuthors.isNotEmpty()) {
                                val visibleAuthors = if (showAllProfileTags || dashboard.topAuthors.size <= 5) {
                                    dashboard.topAuthors
                                } else {
                                    val topFive = dashboard.topAuthors.take(5)
                                    val extraActive = activeAuthorFilter?.let { sel ->
                                        dashboard.topAuthors.firstOrNull { it.label.equals(sel, ignoreCase = true) }
                                    }?.takeIf { sel -> topFive.none { it.label.equals(sel.label, ignoreCase = true) } }
                                    if (extraActive != null) topFive + extraActive else topFive
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = if (mediaScope == StatsMediaScope.VIDEO) "作者与博主" else "作者与系列",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textTertiary
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        visibleAuthors.forEach { facet ->
                                            val selected = activeAuthorFilter.equals(facet.label, ignoreCase = true)
                                            MinimalActionChip(
                                                label = "${facet.label} ${facet.audioCount}",
                                                selected = selected,
                                                compact = true,
                                                onClick = {
                                                    activeAuthorFilter = if (selected) null else facet.label
                                                    similarRefreshSeed = 0
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        HairlineDivider(modifier = Modifier.padding(horizontal = 20.dp))
                    }
                }

                // 3. Similar Recommendations ("同类推荐")
                item(key = "similar_header") {
                    StatsSectionHeader(
                        title = "同类推荐",
                        subtitle = dashboard.similarReason,
                        actionLabel = if (dashboard.similarItems.isNotEmpty()) "换一批" else null,
                        onAction = { similarRefreshSeed++ },
                        clearFilterLabel = if (hasAnyFilter) "清除筛选" else null,
                        onClearFilter = ::clearAllFilters
                    )
                }
                if (dashboard.similarItems.isEmpty()) {
                    item(key = "similar_empty") {
                        Text(
                            text = "当前筛选下暂无更多音频",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textTertiary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                        )
                    }
                } else {
                    items(dashboard.similarItems, key = { "sim:${it.uri}" }) { item ->
                        val count = getStatFor(item.uri)?.totalPlayCount ?: 0
                        MinimalStatsAudioRow(
                            title = item.title,
                            playCount = count,
                            isPlaying = item.uri in playback.playingUris,
                            isPrimary = item.uri == playback.primaryUri,
                            onPlay = { onPlayAudio(item, dashboard.similarItems) },
                            onAddOverlay = { onAddOverlay(item, dashboard.similarItems) }
                        )
                        HairlineDivider(modifier = Modifier.padding(horizontal = 20.dp))
                    }
                }

                // 4. Unlistened Random Recommendations ("未听随机")
                item(key = "unlistened_header") {
                    Spacer(modifier = Modifier.height(10.dp))
                    StatsSectionHeader(
                        title = "未听随机",
                        subtitle = null,
                        actionLabel = if (dashboard.unlistenedItems.isNotEmpty()) "换一批" else null,
                        onAction = { unlistenedRefreshSeed++ }
                    )
                }
                if (dashboard.unlistenedItems.isEmpty()) {
                    item(key = "unlistened_empty") {
                        Text(
                            text = "暂无可推荐的未听音频",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textTertiary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                        )
                    }
                } else {
                    items(dashboard.unlistenedItems, key = { "unl:${it.uri}" }) { item ->
                        val count = getStatFor(item.uri)?.totalPlayCount ?: 0
                        MinimalStatsAudioRow(
                            title = item.title,
                            playCount = count,
                            isPlaying = item.uri in playback.playingUris,
                            isPrimary = item.uri == playback.primaryUri,
                            onPlay = { onPlayAudio(item, dashboard.unlistenedItems) },
                            onAddOverlay = { onAddOverlay(item, dashboard.unlistenedItems) }
                        )
                        HairlineDivider(modifier = Modifier.padding(horizontal = 20.dp))
                    }
                }

                // 5. Top Listened ("最常听音声" / "最常看视频" / "最常听看" Top 10)
                item(key = "top_listened_header") {
                    Spacer(modifier = Modifier.height(10.dp))
                    StatsSectionHeader(
                        title = when (mediaScope) {
                            StatsMediaScope.AUDIO -> "最常听音声"
                            StatsMediaScope.VIDEO -> "最常看视频"
                            StatsMediaScope.ALL -> "最常播放"
                        },
                        subtitle = null,
                        actionLabel = null,
                        onAction = null
                    )
                }
                if (dashboard.topListened.isEmpty()) {
                    item(key = "top_listened_empty") {
                        Text(
                            text = "还没有播放记录，点击任意音声开始收听",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textTertiary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                        )
                    }
                } else {
                    itemsIndexed(dashboard.topListened, key = { _, item -> "top:${item.uri}" }) { index, item ->
                        val count = getStatFor(item.uri)?.totalPlayCount ?: 0
                        MinimalStatsAudioRow(
                            title = item.title,
                            rank = index + 1,
                            playCount = count,
                            isPlaying = item.uri in playback.playingUris,
                            isPrimary = item.uri == playback.primaryUri,
                            onPlay = { onPlayAudio(item, dashboard.topListened) },
                            onAddOverlay = { onAddOverlay(item, dashboard.topListened) }
                        )
                        HairlineDivider(modifier = Modifier.padding(horizontal = 20.dp))
                    }
                }
            }
        }
    }

    if (showKeywordDialog) {
        PreferenceKeywordsDialog(
            customKeywords = appState.customPreferenceKeywords,
            blockedKeywords = appState.blockedPreferenceKeywords,
            detectedTags = dashboard.detectedTags,
            isScrapingJav = appState.isScrapingJavMetadata,
            onScrapeJavMetadata = onScrapeJavMetadata,
            onAutoTagAllMedia = onAutoTagAllMedia,
            onAddCustom = onAddCustomKeyword,
            onRemoveCustom = onRemoveCustomKeyword,
            onToggleBlocked = onToggleBlockedKeyword,
            onDismiss = { showKeywordDialog = false }
        )
    }
}

@Composable
private fun StatsSummaryStrip(
    totalListenMs: Long,
    totalPlays: Long,
    listenedAudioCount: Int,
    totalAudioCount: Int,
    coverageLabel: String,
    modifier: Modifier = Modifier
) {
    val colors = AnMusicColors.current
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.divider), shape)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        SummaryMetricCell(
            label = "累计时长",
            value = formatStatsSummaryDuration(totalListenMs),
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(26.dp)
                .background(colors.divider)
        )
        SummaryMetricCell(
            label = "播放次数",
            value = "$totalPlays 次",
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(26.dp)
                .background(colors.divider)
        )
        SummaryMetricCell(
            label = coverageLabel,
            value = "$listenedAudioCount / $totalAudioCount",
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun SummaryMetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    val colors = AnMusicColors.current
    Column(
        modifier = modifier.padding(horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StatsSectionHeader(
    title: String,
    subtitle: String?,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    clearFilterLabel: String? = null,
    onClearFilter: (() -> Unit)? = null
) {
    val colors = AnMusicColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() }
            )
            if (clearFilterLabel != null && onClearFilter != null) {
                MinimalTextControl(
                    label = clearFilterLabel,
                    textColor = colors.textSecondary,
                    onClick = onClearFilter
                )
            }
            if (actionLabel != null && onAction != null) {
                MinimalTextControl(
                    label = actionLabel,
                    emphasized = true,
                    textColor = colors.textPrimary,
                    onClick = onAction
                )
            }
        }
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
    }
}

@Composable
private fun MinimalStatsAudioRow(
    title: String,
    playCount: Int,
    isPlaying: Boolean,
    isPrimary: Boolean,
    onPlay: () -> Unit,
    onAddOverlay: () -> Unit,
    rank: Int? = null
) {
    val colors = AnMusicColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(role = Role.Button, onClickLabel = "播放 $title", onClick = onPlay)
            .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (rank != null) {
            Text(
                text = rank.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (rank <= 3) FontWeight.Bold else FontWeight.Normal,
                color = if (rank <= 3) colors.textPrimary else colors.textTertiary,
                modifier = Modifier.widthIn(min = 24.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (isPlaying || isPrimary) FontWeight.SemiBold else FontWeight.Normal,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (playCount > 0) {
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "${playCount}次",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textTertiary,
                maxLines = 1
            )
        }
        MinimalIconButton(
            icon = Icons.Rounded.Add,
            contentDescription = "将 $title 加入叠音",
            tint = colors.textSecondary,
            iconSize = 18.dp,
            onClick = onAddOverlay
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PreferenceKeywordsDialog(
    customKeywords: List<String>,
    blockedKeywords: Set<String>,
    detectedTags: List<String>,
    isScrapingJav: Boolean,
    onScrapeJavMetadata: () -> Unit,
    onAutoTagAllMedia: () -> Unit,
    onAddCustom: (String) -> Unit,
    onRemoveCustom: (String) -> Unit,
    onToggleBlocked: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = AnMusicColors.current
    var inputText by rememberSaveable { mutableStateOf("") }
    var blockInputText by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.background,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textPrimary,
        title = { Text("标签与关键词管理") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "可一键为曲库全部音视频补齐标签，按需联网补全视频的女演员与标题，或添加/屏蔽关键词。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    MinimalActionChip(
                        label = "一键自动打标",
                        selected = true,
                        compact = true,
                        onClick = {
                            onAutoTagAllMedia()
                            onDismiss()
                        }
                    )
                    MinimalActionChip(
                        label = if (isScrapingJav) "补全中…" else "联网补全视频信息",
                        compact = true,
                        onClick = {
                            if (!isScrapingJav) {
                                onScrapeJavMetadata()
                                onDismiss()
                            }
                        }
                    )
                }

                HairlineDivider()

                // Add custom keyword
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("新增关键词（如 CV名/题材）") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp)
                    )
                    MinimalActionChip(
                        label = "添加",
                        selected = inputText.trim().length >= 2,
                        compact = true,
                        onClick = {
                            val kw = inputText.trim()
                            if (kw.length >= 2) {
                                onAddCustom(kw)
                                inputText = ""
                            }
                        }
                    )
                }

                if (customKeywords.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("已添加（点按移除）", style = MaterialTheme.typography.labelSmall, color = colors.textTertiary)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            customKeywords.forEach { kw ->
                                MinimalActionChip(
                                    label = "$kw ×",
                                    selected = true,
                                    compact = true,
                                    onClick = { onRemoveCustom(kw) }
                                )
                            }
                        }
                    }
                }

                HairlineDivider()

                // Block noisy keyword
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = blockInputText,
                        onValueChange = { blockInputText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("屏蔽不想显示的词") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp)
                    )
                    MinimalActionChip(
                        label = "屏蔽",
                        compact = true,
                        onClick = {
                            val kw = blockInputText.trim()
                            if (kw.isNotEmpty()) {
                                onToggleBlocked(kw)
                                blockInputText = ""
                            }
                        }
                    )
                }

                if (blockedKeywords.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("已屏蔽（点按恢复）", style = MaterialTheme.typography.labelSmall, color = colors.textTertiary)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            blockedKeywords.sorted().forEach { kw ->
                                MinimalActionChip(
                                    label = "$kw ×",
                                    destructiveSelected = true,
                                    compact = true,
                                    onClick = { onToggleBlocked(kw) }
                                )
                            }
                        }
                    }
                }

                val quickBlockCandidates = detectedTags.filterNot { tag ->
                    blockedKeywords.any { it.equals(tag, ignoreCase = true) }
                }.take(10)
                if (quickBlockCandidates.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("当前已识别标签（点按可快速屏蔽）", style = MaterialTheme.typography.labelSmall, color = colors.textTertiary)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            quickBlockCandidates.forEach { tag ->
                                MinimalActionChip(
                                    label = tag,
                                    compact = true,
                                    onClick = { onToggleBlocked(tag) }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完成", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
            }
        }
    )
}
