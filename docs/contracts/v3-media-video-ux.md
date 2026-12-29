# AnMusic v3 前后端契约基线（Media / Video / UX）

本文件是 AnMusic v3 改造的**单一事实源**。主干已提交全部冻结的数据模型与 `AnMusicViewModel` 公开签名桩，前后端 Worker 在各自 `new-child` worktree 中严格按本契约并行开发，确保**零文件重叠**、无缝合流。

---

## 1. 需求覆盖清单（全部已获用户确认）

1. **应用内「从列表隐藏」（不删本地物理文件）**：单条与批量隐藏音视频、撤销 Snackbar、刷新/重扫保持隐藏、「设置 → 已隐藏项目」支持单项恢复与全部恢复。
2. **未连耳机默认静音播放 & 耳机插拔联动**：
   - 防外放选项精简为 3 项：`AUTO_MUTE`（未连耳机自动静音，默认）/ `HEADPHONES_ONLY`（仅耳机模式）/ `OFF`（关闭）；旧持久化 `"CONFIRM"` 自动迁移为 `AUTO_MUTE`。
   - 未连耳机点击播放任意音频/视频时，不弹窗、直接以静音态开始播放并轻提示「未检测到耳机，已默认静音播放」；用户手动取消静音或拉高音量直接恢复外放，不再二次弹窗。
   - 播放中途拔掉/断开耳机立刻暂停（防突然外放）；若处于「防外放自动静音」状态时插上/连上耳机，自动解除该自动静音恢复有声（用户手动静音的轨不受影响）。
3. **主动检测文件信息自动分类（曲库）**：
   - 音频扫描提取 `ARTIST / ALBUM / GENRE`、时长、无损/压缩规格与视频提取纯音来源，无标签时结合目录与作品编号前缀（如 `RJ`/`VJ`/`BJ` 等系列）归组；视频扫描读取 `WIDTH / HEIGHT / ORIENTATION`、时长与文件夹。
   - 曲库新增「分类」Tab 展示自动分组卡片（按时长 / 规格与来源 / 作者与系列），同时「音频」Tab 顶部支持快捷筛选。
4. **修复「混音台为空但底部显示 混音 (1)」Bug**：底部「混音」Tab 仅统计混音台音频轨数量（`LibraryPlayback.audioTrackCount == mixer.allAudioTracks.size`），不再计入视频轨。
5. **沉浸式视频播放器 + 成熟手势 + 智能分辨全屏**：
   - 非全屏下视频直接铺满视频页（仅留底部 3 个 Tab），所有控件收进视频画面内浮层，默认隐藏、单击显示/隐藏（播放中 3.5 秒自动隐藏）。
   - 手势：任意位置双击 = 播放/暂停；长按 = 临时 `2.0x` 倍速（松手恢复原速）；左右滑 = 拖动进度；左半屏上下滑 = 调亮度；右半屏上下滑 = 调视频独立音量（0%–200%）。
   - 增强：画面比例切换（适应 / 铺满裁剪 / 拉伸）、浮层内快切上/下一集（按当前视频筛选列表）、视频单曲循环 / 列表连播 / 播完停止、全屏自动识别横/竖屏分辨率 + 手动横/竖屏旋转按钮。
6. **文件夹页长按多选与批量处理**：显示已选文件夹数与文件总数；批量栏包含：从列表隐藏（整目录含后续新增）、合并队列播放、批量加入混音叠音、批量加入歌单、批量排除/恢复少听推荐。
7. **视频列表页（未播放视频时）双列缩略图网格 + 智能筛选排序**：
   - 双列缩略图网格（异步加载真实封面帧 + 角标标注时长、竖屏/横屏、分辨率如 1080P/4K + 底部文件名/目录）。
   - 顶部筛选与排序：方向（全部 / 竖屏 / 横屏）、时长（<3分 / 3–20分 / >20分）、文件夹分组、排序（最新修改 / 时长最长 / 文件最大 / 最少看）。
   - 支持长按双列网格多选，执行批量隐藏、加入歌单、纯音加入混音台。
8. **删除三个主页面左上角大标题**：删除「曲库」「混音台」「视频」主页面左上角大标题，功能栏直接置顶（子目录/歌单/分类详情与多选态仍保留返回按钮与标题/计数）。

---

## 2. 严格文件所有权边界（零重叠）

| 通道 | 允许修改的文件 | 严禁触碰的文件 |
|---|---|---|
| **契约基线（已冻结于 `main`）** | `docs/contracts/v3-media-video-ux.md`、`model/MediaModels.kt` | — |
| **Backend Worker (`be-v3-media-video`)** | `audio/**`、`data/**`、`viewmodel/AnMusicViewModel.kt`、`app/src/test/**`（不含 `SliderGeometryTest.kt` 和 `Frontend*Test.kt`） | `ui/**`、`MainActivity.kt`、`res/**`、`model/MediaModels.kt` |
| **Frontend Worker (`fe-v3-media-video`)** | `ui/**`、`MainActivity.kt`、`res/**`、`app/src/test/java/com/anmusic/player/FrontendV3UiTest.kt`（新建） | `audio/**`、`data/**`、`viewmodel/AnMusicViewModel.kt`、`model/MediaModels.kt` |

> **铁律**：并行开发期间严禁修改冻结的 `MediaModels.kt` 及 `AnMusicViewModel.kt` 已冻结的公开方法签名和 `AppUiState` / `LibraryPlayback` 字段名与类型。

---

## 3. 冻结的共享数据模型（`model/MediaModels.kt`）

- `SpeakerGuardMode`：`AUTO_MUTE`（未连耳机自动静音，默认）、`HEADPHONES_ONLY`（仅耳机模式（禁止外放））、`OFF`（关闭）。
- `LocalMediaItem` 新增元数据字段：
  - `album: String = ""`
  - `genre: String = ""`
  - `videoWidth: Int = 0`
  - `videoHeight: Int = 0`
  - `videoRotation: Int = 0`
  - 计算属性：`effectiveVideoWidth`、`effectiveVideoHeight`、`isPortraitVideo`、`isLandscapeVideo`、`resolutionLabel`、`isLosslessAudio`。
- `VideoResizeMode`：`FIT`（适应）、`ZOOM`（铺满）、`FILL`（拉伸），含 `next()`、`labelZh()`。
- `VideoSortMode`：`RECENT_MODIFIED`（最新修改）、`LONGEST_DURATION`（时长最长）、`LARGEST_SIZE`（文件最大）、`LEAST_PLAYED`（最少看）。
- `AutoCategoryKind`：`DURATION`（按时长）、`SPEC`（规格与来源）、`AUTHOR_SERIES`（作者与系列）。
- `AutoCategoryGroup(id, kind, title, subtitle, mediaUris)`。
- `HiddenItemEntry(id, displayName, isFolder)`。
- `TrackState` 新增：`isAutoMutedByGuard: Boolean = false`。
- `VideoTrackState` 新增：`queue: List<LocalMediaItem>`、`queueIndex: Int`、`loopMode: LoopMode`、`isAutoMutedByGuard: Boolean`、`videoWidth: Int`、`videoHeight: Int`。
- `MixerUiState` 新增计算属性：`audioTrackCount: Int get() = allAudioTracks.size`。
- `PlaybackGate`（`audio/AudioOutputGuard.kt`）新增：`data class AllowedAutoMuted(val trackIds: Set<String>) : PlaybackGate`。

---

## 4. 冻结的 ViewModel 状态与公开方法契约（`viewmodel/AnMusicViewModel.kt`）

### 4.1 `LibraryTab`
`ALL("全部")`, `AUDIO("音频")`, `VIDEO("视频")`, `CATEGORIES("分类")`, `FOLDERS("文件夹")`, `PLAYLISTS("歌单")`, `WEBDAV("网盘")`。

### 4.2 `LibraryPlayback`
- `audioTrackCount: Int = 0`（始终等于 `mixer.allAudioTracks.size`，专供底部「混音」Tab 徽标计数）

### 4.3 `AppUiState` 新增字段
- `selectedCategoryId: String? = null`
- `autoCategories: List<AutoCategoryGroup> = emptyList()`
- `hiddenMediaUris: Set<String> = emptySet()`
- `hiddenFolderPaths: Set<String> = emptySet()`
- `hiddenEntries: List<HiddenItemEntry> = emptyList()`

### 4.4 `AnMusicViewModel` 公开方法签名
- 隐藏与恢复：
  - `fun hideMediaItems(uris: List<String>)`
  - `fun hideFolders(folderPaths: List<String>)`
  - `fun unhideMediaItem(uri: String)`
  - `fun unhideFolder(folderPath: String)`
  - `fun restoreAllHidden()`
- 文件夹批量操作：
  - `fun playFoldersAsQueue(folderPaths: List<String>)`
  - `fun addFoldersAsOverlayTracks(folderPaths: List<String>)`
  - `fun addFoldersToPlaylist(playlistId: String, folderPaths: List<String>)`
  - `suspend fun createPlaylistWithFolders(name: String, folderPaths: List<String>): String?`
  - `fun setExcludeFoldersBatch(folderPaths: List<String>, excluded: Boolean)`
- 自动分类：
  - `fun openCategory(categoryId: String?)`
- 视频播放增强：
  - `fun openVideo(item: LocalMediaItem, contextQueue: List<LocalMediaItem> = listOf(item))`
  - `fun videoNext()`
  - `fun videoPrevious()`
  - `fun cycleVideoLoopMode()`
  - `fun setVideoTemporarySpeed(speed: Float?)`

---

## 5. 后端语义与状态机不变量（Backend Worker 实现）

1. **隐藏过滤（绝不删物理文件）**：
   - `AppPersistenceRepository.PersistedState` 持久化：`hiddenMediaUris: Set<String>`、`hiddenFolderPaths: Set<String>`、`hiddenDisplayNames: Map<String, String>`（记录隐藏时的展示名，保证在设置页恢复列表里即便文件已被过滤也能显示清晰名称）。
   - 扫描结果进入 `AppUiState` 前统一过滤：若 `canonicalUri in hiddenMediaUris` 或 `item.folderPath in hiddenFolderPaths`（及 SAF 文件夹路径匹配，包含隐藏文件夹子路径前缀匹配以确保目录新增文件同样隐藏），则从 `allMedia`、`folders`、`folderMembers`、`autoCategories` 中剔除。
   - `hideMediaItems` / `hideFolders` 立即更新持久化与 UI 状态，发出带「撤销」按钮的 `UserFeedbackEvent`；若当前正处于被隐藏的文件夹详情页，自动退回文件夹列表。
   - `unhideMediaItem` / `unhideFolder` / `restoreAllHidden` 立即恢复并重建可见 `allMedia`/`folders`/`autoCategories`（无需重启 App，若有缓存原始扫描结果优先即时重算并按需补扫）。
2. **外放保护自动静音状态机（`AudioOutputGuard` + `MultiTrackPlaybackEngine`）**：
   - `AudioOutputGuard.gate(route, mode, request, confirmed)`：
     - `route == PRIVATE_HEADSET || mode == OFF` → `Allowed`
     - `mode == HEADPHONES_ONLY` → `BlockedHeadphonesOnly`
     - `mode == AUTO_MUTE` → 若 `!confirmed` 则返回 `AllowedAutoMuted(request.trackIds)`；若 `confirmed`（仅表示该路由下已允许）仍按轨道规则处理。
   - 引擎维护 `autoMutedByGuardIds: MutableSet<String>`：
     - 当 `mode == AUTO_MUTE` 且非私密耳机路由启动/恢复某些轨道（音频主轨、叠音轨或视频轨）时：不拦截播放；对其中**原本未手动静音**的轨道置静音并加入 `autoMutedByGuardIds`，正常通过前台服务和音频焦点开始播放，返回 `PlaybackGate.AllowedAutoMuted(newlyAutoMuted)`；ViewModel 收到后轻提示「未检测到耳机，已默认静音播放」。
     - 用户手动取消静音（`toggleTrackMute` / `toggleVideoMute` 解静音，或 `setTrackVolume`/`setVideoVolume` 从 0/静音态显式调大并解静音）→ 从 `autoMutedByGuardIds` 移除该轨并取消静音，直接外放，不再弹窗。
     - **热拔出耳机**（路由由 `PRIVATE_HEADSET` 变为非耳机，且有非静音轨在播）：在 `AUTO_MUTE` 和 `HEADPHONES_ONLY` 模式下**立即暂停所有正在发声播放的轨道**（防突然外放），不自动静音也不强行外放；下次点播若仍无耳机则按 `AUTO_MUTE` 自动静音播放。
     - **热插入耳机**（路由变为 `PRIVATE_HEADSET`）：遍历 `autoMutedByGuardIds` 中所有仍存在的轨道，自动取消静音并清空 `autoMutedByGuardIds`（用户自己手动静音、不在 `autoMutedByGuardIds` 中的轨道保持静音！）。
   - `AppPersistenceRepository` 反序列化旧 `"CONFIRM"` 时静默映射为 `SpeakerGuardMode.AUTO_MUTE`。
3. **文件元数据与自动分类器（`LocalMediaScanner` + `MediaAutoClassifier`）**：
   - `scanMediaStoreAudio` 增加读取 `ALBUM`、Android 11+ `GENRE`（兼容低版本降级为空）。
   - `scanMediaStoreVideo` 增加读取 `WIDTH`、`HEIGHT`、`ORIENTATION`（Android 10+ `MediaColumns.ORIENTATION` / 兼容低版本默认 0）。
   - SAF 扫描时顺带在 `MediaMetadataRetriever` 单次读取中提取时长、视频 `VIDEO_WIDTH` / `VIDEO_HEIGHT` / `VIDEO_ROTATION`、音频 `ARTIST` / `ALBUM` / `GENRE`。
   - 新建纯 Kotlin 可单测的 `MediaAutoClassifier.classify(media: List<LocalMediaItem>): List<AutoCategoryGroup>`：
     - `DURATION`（针对 `MediaKind.AUDIO`）：`短片段（<5分钟）`、`中长音频（5–30分钟）`、`长音频（>30分钟）`（仅输出非空组）。
     - `SPEC`：`无损音频（FLAC/WAV）`、`压缩音频（MP3/M4A/OGG等）`、`视频提取纯音（MP4/MOV/MKV等）`（仅输出非空组）。
     - `AUTHOR_SERIES`（针对 `MediaKind.AUDIO`）：优先按 `artist`（非空且非 `<unknown>`）归组，其次按 `album` 归组，其次提取文件名/目录中的作品编号前缀（如 `RJ\d+`、`VJ\d+`、`BJ\d+` 或通用 `[A-Za-z]{2,4}[-_]?\d{3,}` 系列归组，按前缀家族或目录名聚合），仅输出非空组，按文件数降序排列。
4. **视频队列、循环模式、临时 2x 倍速与真实分辨率**：
   - `TrackChannel` 在 `onVideoSizeChanged` 时记录当前实时 `videoWidth` / `videoHeight` 供 `VideoTrackState` 暴露（优先实时尺寸，否则回退 `media.effectiveVideoWidth/Height`）。
   - `MultiTrackPlaybackEngine.openVideo(media, queue)` 加载视频队列并支持 `videoNext()` / `videoPrevious()` / `cycleVideoLoopMode()`（`NONE` 播完停止 / `ONE` 单曲循环 / `LIST` 自动连播下一条）。
   - `setVideoTemporarySpeed(speed: Float?)`：传入非空时临时应用加速但不覆盖用户持久化的基准倍速；传入 `null` 时立刻恢复基准倍速；切视频或关闭视频时自动清理临时倍速。
5. **修复「混音 (1)」计数**：
   - `LibraryPlayback.audioTrackCount = mixer.allAudioTracks.size`。
   - `MixerUiState.activeTrackCount` 仍供高轨性能预警与前台服务通知使用，底部「混音」Tab 改用 `audioTrackCount`。

---

## 6. 前端 UI/UX 与无障碍规范（Frontend Worker 实现）

1. **视觉红线**：严格保持纯净素白（`#FFFFFF`）与静谧纯黑（`#0B0B0C`）极简风格，无底部迷你播放栏，无三个主页面左上角大标题（`曲库` / `混音台` / `视频` 全部删除），主页面功能栏直接置顶，所有可点控件保证 48dp 触控槽且零重叠。
2. **删除三页左上角标题 & 修复「混音 (1)」**：
   - `LibraryScreen`：非多选态直接展示顶部图标工具栏（少听推荐 / 统计 / 搜索 / 导入文件夹 / 设置），不再渲染 `Text("曲库")`。
   - `MixerScreen`：直接展示顶部工具栏（声道 / 定时 / 保存预设 / 全部暂停恢复），不再渲染 `Text("混音台")`。
   - `VideoScreen`：`LocalVideoPicker` 直接展示筛选与排序栏，不再渲染 `Text("视频")`。
   - `AnMusicRoot`：底部「混音」Tab 改为判断 `playback.audioTrackCount > 0`；移除旧的 `RequiresSpeakerConfirmation` 弹窗。
3. **曲库「分类」Tab、音频快捷筛选、隐藏操作与文件夹长按多选**：
   - 新增「分类」Tab 视图：按 `AutoCategoryKind` 分区展示简洁单色分组卡片（标题 + 文件数），点击进入该分组列表（支持返回、播放、少听推荐、长按多选）。
   - 「音频」Tab 顶部增加一行轻量化快捷筛选（全部 / <5分 / 5–30分 / >30分 / 无损），与现有搜索/收藏/排序自然协同。
   - 曲库音视频行 `⋮` 菜单新增「从列表隐藏（不删文件）」，多选底部栏/更多菜单新增「从列表隐藏」。
   - 「文件夹」Tab：支持 `combinedClickable` 长按进入文件夹多选模式！顶部显示「已选 X 个文件夹 · 共 Y 个文件」+ 全选/取消全选；底部批量栏提供全部 5 项操作：**隐藏**、**合并播放**、**批量叠音**、**加入歌单**、**排除/恢复推荐**。
4. **设置页「已隐藏项目」与精简外放保护**：
   - 外放保护展示 3 项：`未连耳机自动静音` / `仅耳机模式（禁止外放）` / `关闭`。
   - 新增「已隐藏项目（N）」区块/弹窗，分区列出已隐藏文件夹与文件，支持单项「恢复」与顶部「全部恢复」。
5. **沉浸式视频播放器（`VideoScreen.kt` + `MainActivity.kt`）**：
   - 打开视频后非全屏直接铺满视频页（黑色画布，仅保留底部 3 个导航 Tab），不再在视频外裸露任何控制条或后台音频列表。
   - 画面内浮层（顶部栏 + 底部控制栏）**默认隐藏**（`controlsVisible = false`），单击画面切换显示/隐藏，播放时 3.5 秒自动隐藏（无障碍开启或弹窗打开时不自动隐藏）。
   - 手势全部工作在视频画布上：
     - 单击：显示/隐藏浮层
     - 任意位置双击：播放/暂停（带居中反馈 HUD）
     - 长按：触发 `onSetVideoTemporarySpeed(2.0f)` 并顶部显示 `2.0x 倍速播放中`，松手/取消立即 `onSetVideoTemporarySpeed(null)`
     - 左右滑动：预览并拖动进度条
     - 左半屏上下滑：调节亮度
     - 右半屏上下滑：调节视频独立音量（0%–200%）
   - 浮层功能：顶部（关闭返回列表 / 视频标题 / 画面比例切换 `适应/铺满/拉伸` / 后台音频快捷混音抽屉 / 画中画）；底部（进度条 + 时间 / 上一集 / −15s / 播放暂停 / +15s / 下一集 / 倍速 / 循环模式 / 视频音量与后台音频开关弹窗 / 锁屏防误触 / 手动旋转横竖屏 / 全屏切换）。
   - `MainActivity.kt`：全屏模式按当前视频真实尺寸（`videoTrack.videoWidth` / `videoTrack.videoHeight`）自动判断方向——横屏视频切 `SENSOR_LANDSCAPE`，竖屏视频保持 `PORTRAIT` 并隐藏系统状态栏/导航栏与底部 Tab；支持前端传入手动旋转覆盖（`manualFullscreenLandscape: Boolean?`），退出全屏自动复位。
6. **视频列表页双列缩略图网格 + 筛选排序 + 长按多选**：
   - 未播放视频时展示顶部紧凑筛选与排序栏：方向（全部 / 竖屏 / 横屏）、时长（全部 / <3分 / 3–20分 / >20分）、文件夹（下拉或横向胶囊）、排序（最新修改 / 时长最长 / 文件最大 / 最少看）。
   - 下方为 2 列 `LazyVerticalGrid` 缩略图网格，新建 `VideoThumbnail.kt` 用协程 + LRU 缓存异步加载视频真实封面帧（`ContentResolver.loadThumbnail` API 29+ / `MediaMetadataRetriever` 降级），卡片角标显示时长、横/竖屏与分辨率（如 `1080P`），底部显示标题与目录。
   - 网格卡片支持单击播放（传入当前筛选排序后的视频列表作为播放队列！）、长按进入多选模式（顶部显示已选数量与总时长，底部支持 **从列表隐藏**、**加入歌单**、**纯音加入混音台**）。

---

## 7. 验收门禁

- 任一 Worker 提交前必须执行：`./gradlew testDebugUnitTest compileDebugKotlin`，保证 **0 错误、0 Kotlin 警告**且新增单测全部通过。
- 合流至 `main` 后执行：`./gradlew testDebugUnitTest assembleDebug` 全量通过，并完成跨端审查与真机安装验收。
