package com.anmusic.player

import com.anmusic.player.data.*
import com.anmusic.player.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

class LibraryBackendTest {
    @get:Rule val temp = TemporaryFolder()
    private fun item(uri: String) = LocalMediaItem(uri, uri, uri,folderPath="Music",folderName="Music")

    @Test fun tiesRemainReachableAndSafMembershipControlsExclusionsAndStats() {
        assertTrue(LocalMediaScanner.includeDuration(0,10000))
        assertFalse(LocalMediaScanner.includeDuration(9999,10000))
        assertTrue(LocalMediaScanner.includeDuration(10000,10000))
        val files = (1..10).map { item(it.toString()) }
        val stats = files.associate { it.uri to MediaStat(it.uri,1,30000,10) }
        val picks = (0 until 200).mapNotNull { StatsRecommender.pickUnderListened(files,stats,random=Random(it))?.uri }.toSet()
        assertEquals(files.map { it.uri }.toSet(),picks)
        val members = mapOf("saf-folder" to setOf("1","2"))
        assertNull(StatsRecommender.pickUnderListened(files.take(2),stats,excludedFolders=setOf("saf-folder"),folderMembers=members))
        val summary = StatsRecommender.summarizeFolders(files,stats,members,mapOf("saf-folder" to "SAF")).single { it.folderPath == "saf-folder" }
        assertEquals("SAF",summary.folderName)
        assertEquals(2,summary.totalFiles)
        assertEquals(60000,summary.totalListenMs)
        assertNotEquals(LocalMediaScanner.volumeFolderPath("card","Music"), LocalMediaScanner.volumeFolderPath("primary","Music"))
    }

    @Test fun identityFollowsPermissionChangesAndMergesHistory() = runBlocking {
        val dir = temp.newFolder()
        val repo = AppPersistenceRepository(dir)
        repo.update { it.copy(favoriteUris=setOf("saf"), excludedRecommendUris=setOf("saf"),
            tagsByUri=mapOf("saf" to listOf("a"), "store" to listOf("b")), bookmarksByUri=mapOf("saf" to listOf(TimestampBookmark("id",2,"t"))),
            mediaStats=mapOf("saf" to MediaStat("saf",1,10,3),"store" to MediaStat("store",2,20,8)),
            resumePositionsMs=mapOf("saf" to 10L,"store" to 20L),
            playlists=listOf(Playlist(name="p",mediaUris=listOf("saf")))) }
        fun scan(id: String, pairs: Map<String,String>) = LocalMediaScanner.ScanResult(listOf(item(id)),emptyList(),emptyMap(),emptySet(),pairs,emptyMap())
        val state = repo.reconcileScan(scan("store",mapOf("saf" to "store")))
        assertEquals(setOf("store"),state.favoriteUris)
        assertEquals(setOf("store"),state.excludedRecommendUris)
        assertEquals(setOf("a","b"),state.tagsByUri["store"]?.toSet())
        assertEquals("id",state.bookmarksByUri["store"]?.single()?.id)
        assertEquals(3,state.mediaStats["store"]?.playCount)
        assertEquals(20L,repo.playbackBookmark("saf"))
        val reopened = AppPersistenceRepository(dir)
        val back = reopened.reconcileScan(scan("saf",emptyMap()))
        assertEquals(setOf("saf"),back.favoriteUris)
        assertEquals(listOf("saf"),back.playlists.single().mediaUris)
        assertEquals(30L,back.mediaStats["saf"]?.totalListenMs)
    }

    @Test fun legacyPlaylistAndStatsRegainCloudIdentityWithoutBrowsing() {
        val dir = temp.newFolder()
        val old = "http://nas.test/dav/music/a+b.mp3"
        java.io.File(dir,"anmusic_state_v1.json").writeText("""{"settings":{"pinConfigured":false},
            "playlists":[{"id":"p","mediaUris":["$old"]}],"mediaStats":{"$old":{"playCount":1}},
            "webDavSources":[{"id":"s","baseUrl":"http://nas.test/dav","rootPath":"/music"}]}""")
        val state = AppPersistenceRepository(dir).load()
        val uri = state.playlists.single().mediaUris.single()
        assertNotEquals(old,uri)
        assertEquals("a+b",state.mediaLookup(emptyList())[old]?.title)
        assertEquals("/music/a+b.mp3",state.remoteMedia[uri]?.webDavRemotePath)
        assertEquals(1,state.mediaStats[uri]?.playCount)
        assertFalse(state.webDavSources.single().allowInsecureHttp)
    }

    @Test fun cloudReferencesPersistAcrossListingChangesAndSourceDeletion() = runBlocking {
        val dir = temp.newFolder()
        val repo = AppPersistenceRepository(dir)
        val src = WebDavSource("one","Cloud","https://dav.test")
        val uri = DavTransport.mediaUri(src.id,"/子目录/a+b.mp3")
        val track = item(uri).copy(isWebDav=true,webDavSourceId=src.id)
        repo.update { it.copy(webDavSources=listOf(src),remoteMedia=mapOf(uri to track),
            playlists=listOf(Playlist(name="p",mediaUris=listOf(uri))),mediaStats=mapOf(uri to MediaStat(uri,1,30000,1))) }
        val state = AppPersistenceRepository(dir).load()
        assertEquals(track,state.remoteMedia[state.playlists.single().mediaUris.single()])
        val overview = StatsRecommender.overview(emptyList(),state)
        assertEquals(1,overview.listenedFiles)
        assertEquals(1L,overview.totalPlays)
        assertEquals(track,overview.topMedia.single())
        assertEquals(1,StatsRecommender.summarizeFolders(state.remoteMedia.values.toList(),state.mediaStats).single().listenedFiles)
        assertEquals("/子目录/a+b.mp3",DavTransport.resolveMedia(uri,state.webDavSources).second.toUri().path)
        assertTrue(repo.update { it.copy(webDavSources=emptyList()) }.remoteMedia.isEmpty())
    }

    @Test fun reconcileIdentityDoesNotMergeDistinctVisibleMediaWhenHistoricalSafAliasRemaps() {
        val doc = "content://com.android.externalstorage.documents/document/primary%3AMusic%2Ftrack.mp3"
        val a = "content://media/external/audio/media/101"
        val b = "content://media/external/audio/media/202"
        val initial = AppPersistenceRepository.PersistedState(
            aliases = mapOf(doc to a),
            playlists = listOf(Playlist(name = "Mix", mediaUris = listOf(a, b))),
            mediaStats = mapOf(
                a to MediaStat(a, playCount = 2, totalListenMs = 60_000L),
                b to MediaStat(b, playCount = 7, totalListenMs = 210_000L)
            ),
            hiddenMediaUris = setOf(a),
            favoriteUris = setOf(a)
        )
        // Current scan proves doc now points to B while both A and B remain visible.
        val migrated = reconcileIdentity(initial, proven = mapOf(doc to b), visible = setOf(a, b))
        assertEquals(mapOf(doc to b), migrated.aliases)
        assertEquals(listOf(a, b), migrated.playlists.single().mediaUris)
        assertEquals(2, migrated.mediaStats[a]?.playCount)
        assertEquals(7, migrated.mediaStats[b]?.playCount)
        assertEquals(setOf(a), migrated.hiddenMediaUris)
        assertEquals(setOf(a), migrated.favoriteUris)

        // Even when the historical edge was reversed (A -> doc), visible A and B must remain separate.
        val reversed = reconcileIdentity(initial.copy(aliases = mapOf(a to doc)), proven = mapOf(doc to b), visible = setOf(a, b))
        assertEquals(mapOf(doc to b), reversed.aliases)
        assertEquals(listOf(a, b), reversed.playlists.single().mediaUris)

        // When MediaStore permission temporarily disappears (only doc visible), historical equivalence is preserved.
        val revoked = reconcileIdentity(initial, proven = emptyMap(), visible = setOf(doc))
        assertEquals(mapOf(a to doc), revoked.aliases)
        assertEquals(2, revoked.mediaStats[doc]?.playCount)
    }
}
