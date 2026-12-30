package com.anmusic.player

import com.anmusic.player.data.AppPersistenceRepository
import com.anmusic.player.model.AbLoopRange
import com.anmusic.player.model.AppSettings
import com.anmusic.player.model.ExternalAudioFocusPolicy
import com.anmusic.player.model.ImportedFolder
import com.anmusic.player.model.LoopMode
import com.anmusic.player.model.MixPreset
import com.anmusic.player.model.MixTrackSnapshot
import com.anmusic.player.model.Playlist
import com.anmusic.player.model.ThemeMode
import org.junit.Assert.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersistenceRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun roundTripPersistence_preservesSettingsPlaylistsPresetsFoldersAndResumePositions() = runBlocking {
        val dir = tempFolder.newFolder("state")
        val repo1 = AppPersistenceRepository(dir)

        val playlist = Playlist(
            id = "pl_1",
            name = "专注学习",
            mediaUris = listOf("content://media/1", "content://media/2")
        )
        val preset = MixPreset(
            id = "pr_1",
            name = "雨声 + 钢琴",
            tracks = listOf(
                MixTrackSnapshot(
                    mediaUri = "content://media/1",
                    fallbackTitle = "夜曲",
                    isPrimary = true,
                    volumePercent = 90,
                    speed = 1.0f,
                    loopMode = LoopMode.LIST,
                    muted = false,
                    solo = false,
                    queueUris = listOf("other", "content://media/1"),
                    queueIndex = 1,
                    wasPlaying = false,
                    positionMs = 45_000L
                ),
                MixTrackSnapshot(
                    mediaUri = "content://media/2",
                    fallbackTitle = "雨声",
                    isPrimary = false,
                    volumePercent = 150,
                    speed = 1.25f,
                    loopMode = LoopMode.ONE,
                    muted = false,
                    solo = false,
                    positionMs = 12_000L
                )
            )
        )

        repo1.update {
            it.copy(
                settings = AppSettings(
                    themeMode = ThemeMode.DARK,
                    audioFocusPolicy = ExternalAudioFocusPolicy.IGNORE,
                    keepVideoAudioInBackground = false,
                    minAudioDurationSec = 30
                ),
                playlists = listOf(playlist),
                mixPresets = listOf(preset),
                importedFolders = listOf(ImportedFolder("content://tree/abc", "Courses"))
            )
        }
        repo1.saveResumePosition("content://media/1", 98_500L)

        // Load from a fresh repository instance reading disk
        val repo2 = AppPersistenceRepository(dir)
        val loaded = repo2.load()

        assertEquals(preset, loaded.mixPresets.single())
        assertEquals(ThemeMode.DARK, loaded.settings.themeMode)
        assertEquals(ExternalAudioFocusPolicy.IGNORE, loaded.settings.audioFocusPolicy)
        assertEquals(false, loaded.settings.keepVideoAudioInBackground)
        assertEquals(30, loaded.settings.minAudioDurationSec)
        assertEquals(1, loaded.playlists.size)
        assertEquals("专注学习", loaded.playlists.first().name)
        assertEquals(2, loaded.playlists.first().mediaUris.size)
        assertEquals(1, loaded.mixPresets.size)
        assertEquals(150, loaded.mixPresets.first().tracks[1].volumePercent)
        assertEquals(1.25f, loaded.mixPresets.first().tracks[1].speed, 0.001f)
        assertEquals("Courses", loaded.importedFolders.first().displayName)
        assertEquals(98_500L, repo2.getResumePosition("content://media/1"))
    }

    @Test
    fun failedWriteLeavesCacheAndDiskAtPreviousCommit() = runBlocking {
        val dir = tempFolder.newFolder()
        val repo = AppPersistenceRepository(dir)
        repo.saveResumePosition("a", 10)
        check(File(dir, "anmusic_state_v1.tmp").mkdir())
        val error = runCatching { repo.saveResumePosition("a", 80) }.exceptionOrNull()
        org.junit.Assert.assertTrue(error is java.io.IOException)
        assertEquals(10, repo.getResumePosition("a"))
        assertEquals(10, AppPersistenceRepository(dir).getResumePosition("a"))
    }

    @Test
    fun corruptMainRecoversBackupAndPreservesOriginalBytesPrivately() = runBlocking {
        val dir = tempFolder.newFolder()
        val repo = AppPersistenceRepository(dir)
        repo.saveResumePosition("a", 10)
        repo.saveResumePosition("a", 20)
        File(dir, "anmusic_state_v1.json").writeText("damaged")
        val secrets = TestCredentials()
        val recovered = AppPersistenceRepository(dir, credentials = secrets)
        assertEquals(10, recovered.getResumePosition("a"))
        recovered.saveResumePosition("b", 30)
        org.junit.Assert.assertFalse(dir.listFiles()!!.any { ".corrupt-" in it.name })
        val archived = secrets.values.filterKeys { it.startsWith("recovery-") }.values.single()
        assertEquals("damaged", java.util.Base64.getDecoder().decode(archived).decodeToString())
        assertEquals(10, AppPersistenceRepository(dir).getResumePosition("a"))
    }

    @Test
    fun olderPresetsRestoreAsSinglePlayingItems() {
        val legacy = org.json.JSONObject("""{"mixPresets":[{"tracks":[{"mediaUri":"old"}]}]}""")
        val track = AppPersistenceRepository.fromJson(legacy).mixPresets.single().tracks.single()
        assertEquals(listOf("old"), track.queueUris)
        assertEquals(0, track.queueIndex)
        assertEquals(true, track.wasPlaying)
    }

    @Test fun pendingBookmarksShareCanonicalKeysAndClearBeforeCommit() = runBlocking {
        val dir = tempFolder.newFolder()
        val repo = AppPersistenceRepository(dir)
        repo.update { it.copy(aliases = mapOf("saf" to "store", "old" to "store"),
            resumePositionsMs = mapOf("store" to 10L)) }
        val done = CompletableDeferred<Unit>()
        // Hold the serial writer so none of these assertions can pass via a disk commit.
        repo.update { state ->
            repo.enqueuePositions(mapOf("store" to 20L))
            assertEquals(20L, repo.playbackBookmark("saf"))
            repo.enqueuePositions(mapOf("saf" to 30L))
            assertEquals(30L, repo.playbackBookmark("old"))
            assertEquals(30L, repo.playbackBookmark("store"))
            repo.enqueuePlayback(mapOf("old" to 0L), emptyMap()) { done.complete(Unit) }
            assertEquals(0L, repo.playbackBookmark("saf"))
            assertEquals(10L, repo.getResumePosition("saf"))
            state
        }
        withTimeout(3000) { done.await() }
        assertEquals(0L, AppPersistenceRepository(dir).playbackBookmark("old"))
    }

    @Test fun explicitNullLoopEndpointsDoNotQuarantinePresets() = runBlocking {
        val dir = tempFolder.newFolder()
        val tracks = (1..3).map { MixTrackSnapshot("u$it", "track", false, 100, 1f, LoopMode.ONE, false, false) }
        AppPersistenceRepository(dir).update { it.copy(mixPresets = listOf(MixPreset(name = "mix", tracks = tracks))) }
        val file = File(dir, "anmusic_state_v1.json")
        val json = JSONObject(file.readText())
        val rows = json.getJSONArray("mixPresets").getJSONObject(0).getJSONArray("tracks")
        rows.getJSONObject(0).put("a", JSONObject.NULL).put("b", 500)
        rows.getJSONObject(1).put("a", 100).put("b", JSONObject.NULL)
        rows.getJSONObject(2).put("a", 0).put("b", 500)
        file.writeText(json.toString())
        val credentials = TestCredentials()
        val loaded = AppPersistenceRepository(dir, credentials = credentials).load()
        assertEquals(listOf(null, AbLoopRange(100, null), AbLoopRange(0, 500)),
            loaded.mixPresets.single().tracks.map { it.abLoop })
        assertEquals(emptyMap<String, String>(), credentials.values)
        assertEquals(true, file.isFile)
    }

    @Test fun malformedPlaybackCheckpointWithMatchingRevisionDoesNotWipePrimaryStats() = runBlocking {
        val dir = tempFolder.newFolder()
        val repo = AppPersistenceRepository(dir)
        repo.update {
            it.copy(
                mediaStats = mapOf("u" to com.anmusic.player.model.MediaStat("u", playCount = 2, totalListenMs = 90_000L, lastPlayedAtMs = 1000L)),
                resumePositionsMs = mapOf("u" to 40_000L)
            )
        }
        val mainJson = JSONObject(File(dir, "anmusic_state_v1.json").readText())
        val rev = mainJson.getString("revision")
        // Write a truncated/missing-fields playback checkpoint with the same revision
        File(dir, "anmusic_playback_v1.json").writeText(JSONObject().put("revision", rev).toString())
        val reopened = AppPersistenceRepository(dir, credentials = TestCredentials()).load()
        assertEquals(2, reopened.mediaStats["u"]?.playCount)
        assertEquals(40_000L, reopened.resumePositionsMs["u"])
    }

    @Test fun failedLegacyCredentialMigrationPreservesOriginalFileOnDisk() {
        val dir = tempFolder.newFolder()
        val legacyFile = File(dir, "anmusic_state_v1.json")
        val legacy = JSONObject()
            .put("settings", JSONObject().put("themeMode", "DARK"))
            .put("playlists", org.json.JSONArray())
            .put("mixPresets", org.json.JSONArray())
            .put("webDavSources", org.json.JSONArray().put(
                JSONObject()
                    .put("id", "src1")
                    .put("name", "NAS")
                    .put("baseUrl", "https://nas.example")
                    .put("username", "user")
                    .put("password", "legacy-secret")
                    .put("rootPath", "/")
            ))
        legacyFile.writeText(legacy.toString())
        val failingStore = object : com.anmusic.player.security.CredentialStore {
            override fun put(ref: String, password: String) { throw java.io.IOException("Keystore unavailable") }
            override fun get(ref: String): String? = null
            override fun delete(ref: String) {}
            override fun prune(liveRefs: Set<String>) {}
        }
        val loaded = AppPersistenceRepository(dir, credentials = failingStore).load()
        // In-memory plaintext is scrubbed and marked unmigrated, while disk keeps the legacy file intact for retry.
        assertEquals("", loaded.webDavSources.single().password)
        org.junit.Assert.assertTrue(legacyFile.readText().contains("legacy-secret"))
    }

    @Test fun pausedBySoloFlagRoundTripsInMixPresetJson() {
        val trackA = MixTrackSnapshot("a", "A", true, 100, 1f, LoopMode.LIST, false, solo = true, wasPlaying = true)
        val trackB = MixTrackSnapshot("b", "B", false, 100, 1f, LoopMode.ONE, false, solo = false, wasPlaying = false, pausedBySolo = true)
        val trackC = MixTrackSnapshot("c", "C", false, 100, 1f, LoopMode.ONE, false, solo = false, wasPlaying = false, pausedBySolo = false)
        val state = AppPersistenceRepository.PersistedState(
            mixPresets = listOf(MixPreset(name = "SoloScene", tracks = listOf(trackA, trackB, trackC)))
        )
        val roundTripped = AppPersistenceRepository.fromJson(AppPersistenceRepository.toJson(state)).mixPresets.single()
        assertEquals(listOf(false, true, false), roundTripped.tracks.map { it.pausedBySolo })
    }
}
