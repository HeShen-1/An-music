package com.anmusic.player

import com.anmusic.player.data.AppPersistenceRepository
import com.anmusic.player.data.AudioPreferenceEngine
import com.anmusic.player.data.AudioPreferenceEngine.PreferenceTagDimension
import com.anmusic.player.data.AudioPreferenceEngine.StatsDurationBucket
import com.anmusic.player.data.AudioPreferenceEngine.StatsMediaScope
import com.anmusic.player.data.JavMetadataCache
import com.anmusic.player.data.JavMetadataScraper
import com.anmusic.player.data.JavVideoMetadata
import com.anmusic.player.data.RemoteAudioCatalogCache
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.MediaStat
import com.anmusic.player.model.Playlist
import com.anmusic.player.ui.screens.formatStatsSummaryDuration
import com.anmusic.player.viewmodel.AppUiState
import com.anmusic.player.viewmodel.LibraryTab
import com.anmusic.player.viewmodel.MainDestination
import com.anmusic.player.viewmodel.PlaybackNavigation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StatsScreenTest {

    private fun sampleMedia(
        id: String,
        title: String,
        kind: MediaKind = MediaKind.AUDIO,
        artist: String = "",
        album: String = "",
        folderName: String = "",
        folderPath: String = "",
        remotePath: String? = null,
        isWebDav: Boolean = false,
        sourceId: String? = null,
        durationMs: Long = 10 * 60_000L
    ) = LocalMediaItem(
        id = id,
        uri = if (isWebDav) "dav://$sourceId/$id" else "content://media/${kind.name.lowercase()}/$id",
        title = title,
        artist = artist,
        album = album,
        folderName = folderName,
        folderPath = folderPath,
        durationMs = durationMs,
        kind = kind,
        isWebDav = isWebDav,
        webDavSourceId = sourceId,
        webDavRemotePath = remotePath
    )

    @Test
    fun formatStatsSummaryDurationCoversSecondsMinutesAndHours() {
        assertEquals("0 秒", formatStatsSummaryDuration(0L))
        assertEquals("45 秒", formatStatsSummaryDuration(45_000L))
        assertEquals("5 分钟", formatStatsSummaryDuration(5 * 60_000L))
        assertEquals("5分 12秒", formatStatsSummaryDuration(5 * 60_000L + 12_000L))
        assertEquals("2 小时", formatStatsSummaryDuration(2 * 3_600_000L))
        assertEquals("2小时 15分", formatStatsSummaryDuration(2 * 3_600_000L + 15 * 60_000L))
    }

    @Test
    fun taxonomyHandlesRealAudioPatternsUrlDecodingSpamStrippingAndBoundaries() {
        // Noise brackets & words like "volume", "asmr", "tracks", "harp" must NOT trigger bogus tags
        val noisy = sampleMedia(
            id = "n1",
            title = "01_volume_tracks_harp [某某汉化组] [2026.01.01] [自购分享]",
            album = "b9a07531d81b0cb3842daa18c166b198",
            folderName = "b9a07531d81b0cb3842daa18c166b198",
            folderPath = "Download/QuarkDownloads/CloudDrive/b9a07531d81b0cb3842daa18c166b198"
        )
        val noisyFeatures = AudioPreferenceEngine.extractFeatures(noisy)
        assertTrue("Expected zero bogus tags, got ${noisyFeatures.allTags}", noisyFeatures.allTags.isEmpty())
        assertNull(noisyFeatures.authorOrSeries)

        // Real Chinese NTR + digits + trailing author + TG spam album
        val ntrAudio = sampleMedia(
            id = "a_ntr",
            title = "No.51妈妈的嫉妒心 NTR21min-摇摇星光",
            album = "TG@lwasmr",
            folderName = "b9a07531d81b0cb3842daa18c166b198"
        )
        val ntrFeat = AudioPreferenceEngine.extractFeatures(ntrAudio)
        assertTrue("NTR背德" in ntrFeat.allTags)
        assertTrue("妈妈/母亲" in ntrFeat.allTags)
        assertEquals("摇摇星光", ntrFeat.authorOrSeries)

        // Real artist with TG spam + obfuscated emoji heart + zw/qj abbreviations
        val obfuscated = sampleMedia(
            id = "a_obf",
            title = "意外召唤𩲙♡魔，出现的却是妈妈？！",
            artist = "江夫人/TG@Jingluoasmr",
            album = "tg@laowangasmrs"
        )
        val obfFeat = AudioPreferenceEngine.extractFeatures(obfuscated)
        assertTrue("魅魔" in obfFeat.allTags)
        assertTrue("妈妈/母亲" in obfFeat.allTags)
        assertEquals("江夫人", obfFeat.authorOrSeries)

        val zwAudio = sampleMedia(
            id = "a_zw",
            title = "一边zw一边打屁股（大宝）",
            artist = "大宝;tg@asmrgay",
            album = "ASMR基佬中心"
        )
        val zwFeat = AudioPreferenceEngine.extractFeatures(zwAudio)
        assertTrue("自慰实录" in zwFeat.allTags)
        assertTrue("调教支配" in zwFeat.allTags)
        assertEquals("大宝", zwFeat.authorOrSeries)

        val qjAudio = sampleMedia(
            id = "a_qj",
            title = "女老师在卫生间被学生家长qj（大宝）",
            artist = "大宝;tg@asmrgay"
        )
        val qjFeat = AudioPreferenceEngine.extractFeatures(qjAudio)
        assertTrue("老师/主任" in qjFeat.allTags)
        assertFalse("学姐学妹" in qjFeat.allTags)
        assertTrue("场景/公共" in qjFeat.allTags)
        assertTrue("强制胁迫" in qjFeat.allTags)

        // Male listener / non-matching role words must not pollute persona tags
        assertFalse("学姐学妹" in AudioPreferenceEngine.extractFeatures(sampleMedia("m_s1", "学生的便器（大宝）")).allTags)
        assertFalse("学姐学妹" in AudioPreferenceEngine.extractFeatures(sampleMedia("m_s2", "同学的妈妈")).allTags)
        assertFalse("学姐学妹" in AudioPreferenceEngine.extractFeatures(sampleMedia("m_s3", "18岁大学生与30岁房东太太")).allTags)
        assertFalse("职场OL" in AudioPreferenceEngine.extractFeatures(sampleMedia("m_ol1", "领导的太太在厨房给你炒菜")).allTags)
        assertFalse("职场OL" in AudioPreferenceEngine.extractFeatures(sampleMedia("m_ol2", "No.44高傲老板娘x男下属第二部NTR34min-摇摇星光")).allTags)
        assertFalse("仙子师尊" in AudioPreferenceEngine.extractFeatures(sampleMedia("m_xz", "搜查官恶堕")).allTags)
        assertFalse("老师/主任" in AudioPreferenceEngine.extractFeatures(sampleMedia("m_psy", "对心理咨询师阿姨的宣泄")).allTags)

        // URL-encoded remote path decodes folder name cleanly
        val remoteAudio = sampleMedia(
            id = "r_enc",
            title = "N006教育妈妈6：履行契约2",
            folderName = "小野猫",
            remotePath = "/%E9%9F%B3%E5%A3%B0/%E5%B0%8F%E9%87%8E%E7%8C%AB/N006%E6%95%99%E8%82%B2%E5%A6%88%E5%A6%886.ogg",
            isWebDav = true,
            sourceId = "lan-1"
        )
        val remoteFeat = AudioPreferenceEngine.extractFeatures(remoteAudio)
        assertTrue("妈妈/母亲" in remoteFeat.allTags)
        assertTrue("剧情向" in remoteFeat.allTags)
        assertEquals("小野猫", remoteFeat.authorOrSeries)
    }

    @Test
    fun taxonomyTagsVideosWithStudiosActressesCreatorsAndGuaranteesAutoTags() {
        val jav = sampleMedia("v1", "kfa55.com@STARS-818C", kind = MediaKind.VIDEO)
        val javFeat = AudioPreferenceEngine.extractFeatures(jav)
        val javTags = AudioPreferenceEngine.computeAutoTagsForItem(jav)
        assertTrue("日本AV" in javTags)
        assertTrue("中文字幕" in javTags)
        assertTrue("SOD" in javTags)
        assertTrue("SOD" in javFeat.tagsByDimension[PreferenceTagDimension.STUDIO].orEmpty())
        assertNull(javFeat.authorOrSeries)

        val s1Actress = sampleMedia("v_s1", "SONE-248 K罩杯的秘书被社长-凪光 - MissAV", kind = MediaKind.VIDEO)
        val s1Feat = AudioPreferenceEngine.extractFeatures(s1Actress)
        assertTrue("S1" in s1Feat.tagsByDimension[PreferenceTagDimension.STUDIO].orEmpty())
        assertTrue("凪光" in s1Feat.tagsByDimension[PreferenceTagDimension.ACTRESS].orEmpty())
        assertTrue("职场OL" in s1Feat.tagsByDimension[PreferenceTagDimension.PERSONA].orEmpty())
        assertNull(s1Feat.authorOrSeries) // Actress stays in ACTRESS dimension without duplicating author

        val asmrVid = sampleMedia(
            "v2",
            "#ASMR #日南 #Canan 下播后欲求未满の爆乳大姐姐 ASMRLIB",
            kind = MediaKind.VIDEO
        )
        val asmrFeat = AudioPreferenceEngine.extractFeatures(asmrVid)
        assertTrue("ASMR视频" in asmrFeat.allTags)
        assertTrue("御姐/姐姐" in asmrFeat.allTags)
        assertTrue("反差/痴女" in asmrFeat.allTags)
        assertEquals("日南", asmrFeat.authorOrSeries)

        val creatorVid = sampleMedia(
            "v3",
            "人气女神 SweetieFox 新作 COS生化危机艾达王 超大假肉棒自慰 白虎粉穴",
            kind = MediaKind.VIDEO
        )
        val creatorFeat = AudioPreferenceEngine.extractFeatures(creatorVid)
        assertTrue("福利姬/网红" in creatorFeat.allTags)
        assertTrue("角色扮演" in creatorFeat.allTags)
        assertTrue("自慰实录" in creatorFeat.allTags)
        assertTrue("道具play" in creatorFeat.allTags)
        assertFalse("青涩少女" in creatorFeat.allTags)
        assertEquals("SweetieFox", creatorFeat.authorOrSeries)

        val remoteControl = sampleMedia("v4", "remote_control (2)", kind = MediaKind.VIDEO)
        assertTrue("道具play" in AudioPreferenceEngine.computeAutoTagsForItem(remoteControl))

        val anime = sampleMedia("v5", "The Peak (ZZZ) - H動漫裏番線上看 - Hanime1", kind = MediaKind.VIDEO)
        assertTrue("里番/动画" in AudioPreferenceEngine.computeAutoTagsForItem(anime))

        // Fallback tags guarantee 100% coverage without fabricating fake R18 tropes
        val music = sampleMedia("m1", "nm_ringtone_1655367306967", folderPath = "netease/cloudmusic/cloudMusicRingtone")
        assertEquals(listOf("普通音乐"), AudioPreferenceEngine.computeAutoTagsForItem(music))

        val opaqueVid = sampleMedia("v6", "74277", kind = MediaKind.VIDEO)
        assertEquals(listOf("收藏视频"), AudioPreferenceEngine.computeAutoTagsForItem(opaqueVid))

        // 5-digit non-AV IDs like STP23550 must NOT be treated as JAV codes
        val fiveDigitClip = sampleMedia("v_stp", "STP23550", kind = MediaKind.VIDEO)
        assertNull(AudioPreferenceEngine.extractJavCodeForMedia(fiveDigitClip))
        assertFalse("日本AV" in AudioPreferenceEngine.computeAutoTagsForItem(fiveDigitClip))
    }

    @Test
    fun javMetadataScraperParsesAvWikiHtmlAndEnrichesBareCodes() {
        val sampleHtml = """
            <html><body>
            <article class="post">
              <img alt="wrong" />
              <header class="archive-header">
                <ul class="post-meta">
                  <li class="actress-name"><a href="/av-actress/other/">別女優</a></li>
                  <li><i class="fa fa-circle-o"></i>HND-999</li>
                </ul>
              </header>
            </article >
            <article class="post">
              <img alt="サキュバス&amp;連続射精で寝取って中出し！！ 深田えいみ" />
              <header class="archive-header">
                <h2 class="archive-header-title"><a href="#">truncated</a></h2>
                <ul class="post-meta">
                  <li class="actress-name"><i class="fa fa-venus"></i><a href="/av-actress/fukada/">深田えいみ</a><a href="/av-actress/newcomer/">未知新人</a></li>
                  <li><i class="fa fa-clone"></i><a href="/maker/">本中 - HND</a></li>
                  <li><i class="fa fa-circle-o"></i>HND-863</li>
                </ul>
              </header>
            </article >
            </body></html>
        """.trimIndent()

        val parsed = requireNotNull(JavMetadataScraper.parseAvWikiSearchHtml(sampleHtml, "HND-863"))
        assertEquals("HND-863", parsed.code)
        assertEquals(listOf("深田えいみ", "未知新人"), parsed.actresses)
        assertEquals("本中 - HND", parsed.studio)
        assertTrue(parsed.title.contains("サキュバス&連続射精"))

        val bareVideo = sampleMedia("v_hnd", "HND863C", kind = MediaKind.VIDEO)
        assertEquals("HND-863", AudioPreferenceEngine.extractJavCodeForMedia(bareVideo))

        val metaMap = mapOf("HND-863" to parsed)
        val enriched = AudioPreferenceEngine.extractFeatures(
            item = bareVideo,
            manualTags = listOf("未知新人"),
            javMetadataByCode = metaMap
        )
        val actresses = enriched.tagsByDimension[PreferenceTagDimension.ACTRESS].orEmpty()
        assertTrue("深田咏美" in actresses)
        assertTrue("未知新人" in actresses)
        assertFalse("未知新人" in enriched.tagsByDimension[PreferenceTagDimension.CUSTOM].orEmpty())
        assertTrue("本中" in enriched.tagsByDimension[PreferenceTagDimension.STUDIO].orEmpty())
        assertTrue("魅魔" in enriched.tagsByDimension[PreferenceTagDimension.PERSONA].orEmpty())
        assertTrue("NTR背德" in enriched.tagsByDimension[PreferenceTagDimension.THEME].orEmpty())
        assertTrue("中出内射" in enriched.tagsByDimension[PreferenceTagDimension.PLAY].orEmpty())
        assertTrue("榨精" in enriched.tagsByDimension[PreferenceTagDimension.PLAY].orEmpty())

        // Cache persistence round-trip
        val dir = Files.createTempDirectory("anmusic-jav-cache-test").toFile()
        try {
            val file = File(dir, "jav_metadata_cache_v1.json")
            val cache = JavMetadataCache(file)
            cache.putAll(listOf(parsed))
            val reloaded = JavMetadataCache(file).metadata.value
            assertEquals(parsed.actresses, reloaded["HND-863"]?.actresses)
            assertEquals(parsed.title, reloaded["HND-863"]?.title)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun dashboardSupportsScopesClickCountsCrossDimensionFilteringAndPersonalization() {
        val video = sampleMedia("v1", "STARS-818C", kind = MediaKind.VIDEO)
        val a1 = sampleMedia("a1", "01 舔耳 催眠 人妻 NTR", artist = "CV甲")
        val a2 = sampleMedia("a2", "02 耳舐め 人妻 寝取られ", artist = "CV甲")
        val a3 = sampleMedia("a3", "03 耳舐め 雌小鬼 言葉責め", artist = "CV乙")
        val a4 = sampleMedia("a4", "04 女仆 侍奉 实用向", artist = "CV丙")

        val stats = mapOf(
            a1.uri to MediaStat(a1.uri, playCount = 0, totalListenMs = 0L, lastPlayedAtMs = 2000L, openCount = 4),
            video.uri to MediaStat(video.uri, playCount = 0, totalListenMs = 0L, lastPlayedAtMs = 3000L, openCount = 2)
        )

        val audioDash = AudioPreferenceEngine.buildDashboard(
            audioItems = listOf(video, a1, a2, a3, a4),
            statsByUri = stats,
            favoriteUris = setOf(a1.uri),
            playlists = listOf(Playlist(name = "夜间", mediaUris = listOf(a1.uri, a2.uri))),
            scope = StatsMediaScope.AUDIO
        )
        assertEquals(4, audioDash.totalAudioCount)
        assertEquals(1, audioDash.listenedAudioCount)
        assertEquals(4L, audioDash.totalPlays)
        assertEquals(a2.uri, audioDash.similarItems.first().uri)

        val videoDash = AudioPreferenceEngine.buildDashboard(
            audioItems = listOf(video, a1, a2, a3, a4),
            statsByUri = stats,
            scope = StatsMediaScope.VIDEO
        )
        assertEquals(1, videoDash.totalAudioCount)
        assertEquals(2L, videoDash.totalPlays)
        assertTrue(videoDash.tagsByDimension[PreferenceTagDimension.VIDEO_TYPE].orEmpty().any { it.label == "日本AV" })
        assertEquals(1, videoDash.durationCounts[StatsDurationBucket.MEDIUM])
        assertFalse(PreferenceTagDimension.STUDIO in audioDash.tagsByDimension)
        assertFalse(PreferenceTagDimension.ACTRESS in audioDash.tagsByDimension)
        assertFalse(PreferenceTagDimension.VIDEO_TYPE in audioDash.tagsByDimension)

        // Video duration filter combined with studio filter
        val shortVid = sampleMedia("v_short", "SONE-101", kind = MediaKind.VIDEO, durationMs = 2 * 60_000L)
        val longVid = sampleMedia("v_long", "SONE-202", kind = MediaKind.VIDEO, durationMs = 90 * 60_000L)
        val filteredLongS1 = AudioPreferenceEngine.buildDashboard(
            audioItems = listOf(shortVid, longVid),
            statsByUri = emptyMap(),
            scope = StatsMediaScope.VIDEO,
            activeTagFilters = mapOf(PreferenceTagDimension.STUDIO to "S1"),
            activeDurationFilter = StatsDurationBucket.LONG
        )
        assertEquals(listOf(longVid.uri), filteredLongS1.similarItems.map { it.uri })
        assertTrue(filteredLongS1.similarReason.contains("S1"))
        assertTrue(filteredLongS1.similarReason.contains(">20分"))

        val crossFiltered = AudioPreferenceEngine.buildDashboard(
            audioItems = listOf(a1, a2, a3, a4),
            statsByUri = stats,
            scope = StatsMediaScope.AUDIO,
            activeTagFilters = mapOf(
                PreferenceTagDimension.PLAY to "耳舐",
                PreferenceTagDimension.PERSONA to "雌小鬼"
            )
        )
        assertEquals(listOf(a3.uri), crossFiltered.similarItems.map { it.uri })
    }

    @Test
    fun remoteAudioCatalogCachePersistsAudioAndVideoAndPrunesSources() {
        val dir = Files.createTempDirectory("anmusic-catalog-test").toFile()
        try {
            val file = File(dir, "remote_audio_catalog_v1.json")
            val cache = RemoteAudioCatalogCache(file)
            val a1 = sampleMedia("r1", "音频1", kind = MediaKind.AUDIO, remotePath = "/dirA/1.mp3", isWebDav = true, sourceId = "src-1")
            val v1 = sampleMedia("r2", "视频1", kind = MediaKind.VIDEO, remotePath = "/dirA/2.mp4", isWebDav = true, sourceId = "src-1")
            val b1 = sampleMedia("r3", "音频3", kind = MediaKind.AUDIO, remotePath = "/dirB/3.mp3", isWebDav = true, sourceId = "src-2")

            cache.mergeDirectory("src-1", "/dirA", listOf(a1, v1))
            cache.mergeDirectory("src-2", "/dirB", listOf(b1))
            assertEquals(3, cache.catalog.value.size)

            val reloaded = RemoteAudioCatalogCache(file)
            assertEquals(MediaKind.VIDEO, reloaded.catalog.value[v1.uri]?.kind)

            reloaded.mergeDirectory("src-1", "/dirA", listOf(v1))
            assertEquals(setOf(v1.uri, b1.uri), reloaded.catalog.value.keys)

            reloaded.pruneSources(setOf("src-2"))
            assertEquals(setOf(b1.uri), reloaded.catalog.value.keys)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun persistenceRoundTripsOpenCountAndPreferenceKeywords() = runBlocking {
        val dir = Files.createTempDirectory("anmusic-pref-persist-test").toFile()
        try {
            val repo = AppPersistenceRepository(dir)
            repo.update { state ->
                state.copy(
                    mediaStats = mapOf("u1" to MediaStat("u1", playCount = 1, totalListenMs = 40_000L, lastPlayedAtMs = 500L, openCount = 3)),
                    customPreferenceKeywords = listOf("CV测试", "耳边轻语"),
                    blockedPreferenceKeywords = setOf("噪音词")
                )
            }
            val reloaded = AppPersistenceRepository(dir).load()
            assertEquals(3, reloaded.mediaStats["u1"]?.openCount)
            assertEquals(3, reloaded.mediaStats["u1"]?.totalPlayCount)
            assertEquals(listOf("CV测试", "耳边轻语"), reloaded.customPreferenceKeywords)
            assertEquals(setOf("噪音词"), reloaded.blockedPreferenceKeywords)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun playbackNavigationClosesAndRestoresStatsScreenAroundVideoPlayback() {
        // From LIBRARY -> Stats -> Video -> Close -> Stats
        val state = MutableStateFlow(
            AppUiState(
                destination = MainDestination.LIBRARY,
                libraryTab = LibraryTab.AUDIO,
                showStatsScreen = true
            )
        )
        val nav = PlaybackNavigation(state)

        nav.openingVideo()
        nav.setDestination(MainDestination.VIDEO)
        assertEquals(MainDestination.VIDEO, state.value.destination)
        assertFalse(state.value.showStatsScreen)

        nav.closeVideoAndReturn(close = {}, navigate = { _, _ -> })
        assertEquals(MainDestination.LIBRARY, state.value.destination)
        assertEquals(LibraryTab.AUDIO, state.value.libraryTab)
        assertTrue(state.value.showStatsScreen)

        // From VIDEO -> Stats -> Video -> Close -> Stats
        state.value = AppUiState(
            destination = MainDestination.VIDEO,
            showStatsScreen = true,
            statsScope = StatsMediaScope.VIDEO
        )
        nav.openingVideo()
        nav.setDestination(MainDestination.VIDEO)
        assertFalse(state.value.showStatsScreen)

        nav.closeVideoAndReturn(close = {}, navigate = { _, _ -> })
        assertEquals(MainDestination.VIDEO, state.value.destination)
        assertTrue(state.value.showStatsScreen)
        assertEquals(StatsMediaScope.VIDEO, state.value.statsScope)
    }
}
