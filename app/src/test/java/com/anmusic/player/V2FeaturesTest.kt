package com.anmusic.player

import com.anmusic.player.audio.MixerMath
import com.anmusic.player.data.AppPersistenceRepository
import com.anmusic.player.data.StatsRecommender
import com.anmusic.player.data.WebDavClient
import com.anmusic.player.model.AppSettings
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaStat
import com.anmusic.player.model.SpeakerGuardMode
import com.anmusic.player.model.TimestampBookmark
import com.anmusic.player.model.WebDavSource
import com.anmusic.player.security.SecurityUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class V2FeaturesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun fourDigitPinValidationAndSaltedHashing() {
        assertTrue(SecurityUtils.isValidFourDigitPin("0429"))
        assertFalse(SecurityUtils.isValidFourDigitPin("123"))
        assertFalse(SecurityUtils.isValidFourDigitPin("12345"))
        assertFalse(SecurityUtils.isValidFourDigitPin("12a4"))

        val salt = SecurityUtils.generateSaltHex()
        val hash = SecurityUtils.hashSecret("1357", salt)
        assertTrue(SecurityUtils.verifySecret("1357", salt, hash))
        assertFalse(SecurityUtils.verifySecret("1358", salt, hash))
    }

    @Test
    fun stereoMonoDownmixBalanceAndSleepFadeMath() {
        // Mono downmix merges left-only binaural audio equally into both ears
        val (mL, mR) = MixerMath.processStereoFrame(left = 0.8f, right = 0.0f, gain = 1.0f, monoDownmix = true, balance = 0f)
        assertEquals(0.4f, mL, 0.001f)
        assertEquals(0.4f, mR, 0.001f)

        // Full right balance attenuates left to 0 while keeping right intact
        val (bL, bR) = MixerMath.processStereoFrame(left = 0.6f, right = 0.6f, gain = 1.0f, monoDownmix = false, balance = 1.0f)
        assertEquals(0.0f, bL, 0.001f)
        assertEquals(0.6f, bR, 0.001f)

        // Sleep fade-out ramps smoothly over final 15s
        assertEquals(1.0f, MixerMath.computeSleepFadeFactor(null), 0.001f)
        assertEquals(1.0f, MixerMath.computeSleepFadeFactor(30_000L), 0.001f)
        assertEquals(0.5f, MixerMath.computeSleepFadeFactor(7_500L), 0.001f)
        assertEquals(0.0f, MixerMath.computeSleepFadeFactor(0L), 0.001f)
    }

    @Test
    fun underListenedRecommender_prefersNeverPlayedAndRespectsExclusions() {
        val items = listOf(
            LocalMediaItem(id = "1", uri = "u1", title = "常听A", folderPath = "F1"),
            LocalMediaItem(id = "2", uri = "u2", title = "未听B", folderPath = "F1"),
            LocalMediaItem(id = "3", uri = "u3", title = "雨声白噪音", folderPath = "Ambient")
        )
        val stats = mapOf(
            "u1" to MediaStat("u1", playCount = 12, totalListenMs = 600_000L, lastPlayedAtMs = 1_000L)
        )
        val picked = StatsRecommender.pickUnderListened(
            candidates = items,
            statsByUri = stats,
            excludedFolders = setOf("Ambient"),
            random = Random(42)
        )
        assertNotNull(picked)
        assertEquals("u2", picked!!.uri)

        // When all remaining are excluded, returns null cleanly
        val empty = StatsRecommender.pickUnderListened(
            candidates = items,
            statsByUri = stats,
            excludedUris = setOf("u1", "u2"),
            excludedFolders = setOf("Ambient")
        )
        assertNull(empty)
    }

    @Test
    fun webDavTargetUrlBuilder_encodesChinesePathsCleanly() {
        val url = WebDavClient.buildTargetUrl("http://192.168.1.5:5244/dav/", "/quark/中文 目录")
        assertTrue(url.startsWith("http://192.168.1.5:5244/dav/quark/"))
        assertFalse(url.contains(" "))
    }

    @Test
    fun persistenceRoundTrip_preservesV2PrivacyStatsBookmarksTagsAndWebDav() = runBlocking {
        val dir = tempFolder.newFolder("v2state")
        val repo1 = AppPersistenceRepository(dir, credentials = TestCredentials())
        repo1.load()
        assertEquals(com.anmusic.player.security.AuthResult.Committed, repo1.security.enrollPin("0123", "Q?", "answer"))
        repo1.update { st ->
            st.copy(
                settings = AppSettings(
                    relockTimeoutSec = 60,
                    speakerGuardMode = SpeakerGuardMode.HEADPHONES_ONLY,
                    privacyMaskNotification = true,
                    privacyMaskTitle = "英语听力",
                    flagSecureEnabled = true,
                    recommendDirectPlay = true
                ),
                mediaStats = mapOf("u1" to MediaStat("u1", playCount = 3, totalListenMs = 120_000L, lastPlayedAtMs = 999L)),
                bookmarksByUri = mapOf("u1" to listOf(TimestampBookmark("b1", 45_000L, "耳语段"))),
                favoriteUris = setOf("u1"),
                tagsByUri = mapOf("u1" to listOf("助眠", "双耳")),
                excludedRecommendFolders = setOf("Ambient"),
                webDavSources = listOf(WebDavSource("w1", "夸克", "http://192.168.1.2:5244/dav", "admin", "pw", "/quark", allowInsecureHttp = true))
            )
        }

        val loaded = AppPersistenceRepository(dir).load()
        assertTrue(loaded.settings.pinConfigured)
        assertEquals(60, loaded.settings.relockTimeoutSec)
        assertEquals(SpeakerGuardMode.HEADPHONES_ONLY, loaded.settings.speakerGuardMode)
        assertEquals("英语听力", loaded.settings.privacyMaskTitle)
        assertEquals(3, loaded.mediaStats["u1"]?.playCount)
        assertEquals("耳语段", loaded.bookmarksByUri["u1"]?.first()?.label)
        assertTrue("u1" in loaded.favoriteUris)
        assertEquals(listOf("助眠", "双耳"), loaded.tagsByUri["u1"])
        assertTrue("Ambient" in loaded.excludedRecommendFolders)
        assertEquals("夸克", loaded.webDavSources.first().name)
    }
}
