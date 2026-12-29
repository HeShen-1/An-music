package com.anmusic.player

import com.anmusic.player.data.AppPersistenceRepository
import com.anmusic.player.data.AppPersistenceRepository.PersistedState
import com.anmusic.player.data.LocalMediaScanner.ScanResult
import com.anmusic.player.data.MediaAutoClassifier
import com.anmusic.player.data.hiddenEntries
import com.anmusic.player.data.hideItems
import com.anmusic.player.data.reconcileScan
import com.anmusic.player.data.restoreHidden
import com.anmusic.player.data.visibleTo
import com.anmusic.player.model.*
import com.anmusic.player.viewmodel.AppUiState
import com.anmusic.player.viewmodel.folderItems
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class V3LibraryTest {
    @get:Rule val temp = TemporaryFolder()
    private fun item(id: String, path: String = "Music") =
        LocalMediaItem(id, id, id, folderPath = path, folderName = path.substringAfterLast('/'))

    private fun scan(vararg items: LocalMediaItem): ScanResult {
        val members = items.groupBy { it.folderPath }.mapValues { (_, group) -> group.map { it.uri }.toSet() }
        val folders = members.map { (path, files) -> MediaFolder(path, path.substringAfterLast('/'), files.size) }
        return ScanResult(items.toList(), folders, emptyMap(), emptySet(), emptyMap(), members)
    }

    @Test fun hideAndUndoChangeOnlyNewCanonicalEntriesAndRecountFolders() {
        val raw = scan(item("a"), item("b"), item("c"))
        val old = PersistedState(aliases = mapOf("alias" to "b")).hideItems(mapOf("a" to "Original"), false)
        val hidden = old.hideItems(mapOf("a" to "Wrong", "alias" to "Second"), false)
        val visible = raw.visibleTo(hidden)
        assertEquals(listOf(item("c")), visible.allMedia)
        assertEquals(setOf("c"), visible.folderMembers["Music"])
        assertEquals(1, visible.folders.single().itemCount)
        assertEquals(setOf("c"), MediaAutoClassifier.classify(visible.allMedia).flatMap { it.mediaUris }.toSet())
        val undo = hidden.restoreHidden(hidden.hiddenMediaUris - old.hiddenMediaUris, emptySet())
        assertEquals(old, undo)
        assertEquals(listOf(item("b"), item("c")), raw.visibleTo(undo).allMedia)
        assertEquals(3, raw.allMedia.size)
    }

    @Test fun directoryMatchesBoundariesAndFutureDescendantsAcrossScans() {
        val path = "mediastore://primary/Music"
        val hidden = PersistedState().hideItems(mapOf("$path/" to "音乐"), true)
        assertTrue(scan(item("old", path)).visibleTo(hidden).folders.isEmpty())
        val sibling = item("sibling", "${path}2")
        val otherVolume = item("card", "mediastore://card/Music")
        val raw = scan(item("new", "$path/sub/a"), sibling, otherVolume)
        assertEquals(listOf(sibling, otherVolume), raw.visibleTo(hidden).allMedia)
        assertEquals(raw, raw.visibleTo(hidden.restoreHidden()))
    }

    @Test fun safMembershipAlsoHidesCanonicalMediaStoreItemAndOpaqueDescendants() {
        val root = "content://provider/tree/123/document/primary%3AMusic"
        val opaque = "content://provider/tree/123/document/456"
        val raw = scan(item("store"), item("safe"), item("child", "$root%2Fnew"))
        val joined = raw.copy(folderMembers = raw.folderMembers + (opaque to setOf("store")),
            folders = raw.folders + MediaFolder(opaque, "SAF", 1, true),
            safParents = mapOf(opaque to "intermediate", "intermediate" to root))
        val visible = joined.visibleTo(PersistedState(hiddenFolderPaths = setOf(root)))
        assertEquals(listOf(item("safe")), visible.allMedia)
        assertEquals(mapOf("Music" to setOf("safe")), visible.folderMembers)
        assertEquals(1, visible.folders.single().itemCount)
    }

    @Test fun identityMigrationPreservesNamesAndUndoCanUseAnOlderAlias() = runBlocking {
        val repo = AppPersistenceRepository(temp.newFolder())
        repo.update { it.hideItems(mapOf("saf" to "歌曲"), false).hideItems(mapOf("path" to "目录"), true) }
        val result = scan(item("store")).copy(aliases = mapOf("saf" to "store"))
        val saved = repo.reconcileScan(result)
        assertEquals(listOf(HiddenItemEntry("path", "目录", true), HiddenItemEntry("store", "歌曲", false)),
            saved.hiddenEntries())
        assertTrue(result.visibleTo(saved).allMedia.isEmpty())
        val restored = saved.restoreHidden(setOf("saf"), emptySet())
        assertEquals(setOf("path"), restored.hiddenFolderPaths)
        assertEquals(mapOf("path" to "目录"), restored.hiddenDisplayNames)
        assertEquals(result.allMedia, result.visibleTo(restored).allMedia)
    }

    @Test fun hiddenStatePersistsThroughReopenAndDamagedPrimaryFallsBackToBackup() = runBlocking {
        val dir = temp.newFolder()
        val repo = AppPersistenceRepository(dir)
        val saved = repo.update { it.hideItems(mapOf("a" to "音频"), false).hideItems(mapOf("f" to "目录"), true) }
        val reopened = AppPersistenceRepository(dir)
        assertEquals(saved.hiddenEntries(), reopened.load().hiddenEntries())
        reopened.update { it.restoreHidden() }
        assertTrue(AppPersistenceRepository(dir).load().hiddenEntries().isEmpty())
        val file = File(dir, "anmusic_state_v1.json")
        file.writeText(JSONObject(file.readText()).put("hiddenMediaUris", "broken").toString())
        val recovered = AppPersistenceRepository(dir).load()
        assertEquals(saved.hiddenMediaUris, recovered.hiddenMediaUris)
        assertEquals(saved.hiddenFolderPaths, recovered.hiddenFolderPaths)
        assertEquals(saved.hiddenDisplayNames, recovered.hiddenDisplayNames)
    }

    @Test fun oldSchemaDefaultsHiddenFieldsAndMigratesConfirm() {
        val json = AppPersistenceRepository.toJson(PersistedState())
        listOf("hiddenMediaUris", "hiddenFolderPaths", "hiddenDisplayNames").forEach { json.remove(it) }
        json.getJSONObject("settings").put("speakerGuardMode", "CONFIRM")
        val saved = AppPersistenceRepository.fromJson(json)
        assertTrue(saved.hiddenEntries().isEmpty())
        assertEquals(SpeakerGuardMode.AUTO_MUTE, saved.settings.speakerGuardMode)
        assertEquals("AUTO_MUTE", AppPersistenceRepository.toJson(saved).getJSONObject("settings").getString("speakerGuardMode"))
    }

    @Test fun folderBatchUsesFolderOrderCurrentSortAndDeduplicatesAliases() {
        val video = item("v", "Videos").copy(kind = MediaKind.VIDEO)
        val raw = scan(item("a"), item("b"), video)
        val ui = AppUiState(allMedia = raw.allMedia, folders = raw.folders,
            folderMembers = raw.folderMembers + ("Videos" to setOf("alias", "v")), aliases = mapOf("alias" to "b"),
            sortMode = LibrarySortMode.MOST_PLAYED, mediaStats = mapOf("b" to MediaStat("b", playCount = 3)))
        val batch = ui.folderItems(listOf("Videos", "Music", "Music", "missing"))
        assertEquals(listOf(item("b"), item("a"), video), batch)
        assertEquals(listOf(item("b"), item("a")), batch.filter { it.kind == MediaKind.AUDIO })
    }

    @Test fun durationUsesInclusiveMiddleBoundsAndExcludesVideos() {
        val files = listOf(299_999L, 300_000L, 1_800_000L, 1_800_001L).map { item("$it").copy(durationMs = it) }
        val groups = MediaAutoClassifier.classify(files + item("v").copy(kind = MediaKind.VIDEO))
            .filter { it.kind == AutoCategoryKind.DURATION }
        assertEquals(listOf("短片段（<5分钟）", "中长音频（5–30分钟）", "长音频（>30分钟）"), groups.map { it.title })
        assertEquals(listOf(listOf("299999"), listOf("300000", "1800000"), listOf("1800001")), groups.map { it.mediaUris })
    }

    @Test fun specGroupsAreNonemptyAndMutuallyExclusive() {
        assertTrue(MediaAutoClassifier.classify(emptyList()).isEmpty())
        val files = listOf("flac", "WAV", "MP3", "OGG").map { item(it).copy(formatLabel = it) }
        val groups = MediaAutoClassifier.classify(files + item("movie").copy(kind = MediaKind.VIDEO))
            .filter { it.kind == AutoCategoryKind.SPEC }
        assertEquals(listOf(listOf("flac", "WAV"), listOf("MP3", "OGG"), listOf("movie")), groups.map { it.mediaUris })
        assertEquals(1, MediaAutoClassifier.classify(listOf(item("movie").copy(kind = MediaKind.VIDEO))).size)
    }

    @Test fun taggedTitleDoesNotLoseTheFileNameSeries() {
        val track = item("id", "BJ789").copy(title = "第一章")
        val groups = MediaAutoClassifier.classify(listOf(track), mapOf("id" to "[RJ12345] chapter.flac"))
        assertEquals("RJ 系列", groups.single { it.kind == AutoCategoryKind.AUTHOR_SERIES }.title)
    }

    @Test fun artistAlbumSeriesThenDirectoryWithDeterministicTies() {
        val files = listOf(item("RJ42").copy(artist = " A ", album = "B"),
            item("RJ43").copy(artist = "<unknown>", album = "B"), item("RJ44"), item("rj123"),
            item("track", "Volumes/VJ1"), item("BJ88"), item("ABCD-123"), item("ABCD_125"),
            item("plain", "Series"), item("unnamed", ""), item("video").copy(kind = MediaKind.VIDEO))
        fun groups(items: List<LocalMediaItem>) = MediaAutoClassifier.classify(items).filter { it.kind == AutoCategoryKind.AUTHOR_SERIES }
        val groups = groups(files)
        assertEquals(groups.map { it.id }, groups(files.reversed()).map { it.id })
        assertEquals(listOf(2, 2, 1, 1, 1, 1, 1), groups.map { it.mediaUris.size })
        val byName = groups.associate { it.title to it.mediaUris }
        assertEquals(listOf("RJ42"), byName["A"])
        assertEquals(listOf("RJ43"), byName["B"])
        assertEquals(listOf("RJ44", "rj123"), byName["RJ 系列"])
        assertEquals(listOf("track"), byName["VJ 系列"])
        assertEquals(listOf("BJ88"), byName["BJ 系列"])
        assertEquals(listOf("ABCD-123", "ABCD_125"), byName["ABCD 系列"])
        assertEquals(listOf("plain"), byName["Series"])
    }
}
