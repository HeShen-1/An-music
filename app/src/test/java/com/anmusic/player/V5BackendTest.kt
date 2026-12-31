package com.anmusic.player

import android.media.AudioDeviceInfo
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.anmusic.player.audio.*
import com.anmusic.player.audio.AppAudioFocusCoordinator.Decision
import com.anmusic.player.data.*
import com.anmusic.player.model.*
import com.anmusic.player.viewmodel.*
import com.anmusic.player.security.EncryptedCredentialStore
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

class V5BackendTest {
    @get:Rule val temp = TemporaryFolder()

    private val pc = WebDavSource("pc", "Home", "http://192.168.1.8:9836", "anmusic",
        isLanPc = true, allowInsecureHttp = true)

    @Test fun legacyRouteWaitsForTheFirstReportedDeviceWithoutSimulatingUnplug() {
        val headset = AudioDeviceInfo.TYPE_WIRED_HEADSET
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val guard = PlaybackGuardState()
        fun observe(vararg reports: Int?) = guard.observe(
            AudioOutputGuard.legacyRoute(reports.filterNotNull(), listOf(speaker, headset)) { false },
            SpeakerGuardMode.AUTO_MUTE, setOf("playing")
        )
        assertEquals(PlaybackGuardState.Change.NONE, observe())
        assertEquals(PlaybackGuardState.Change.NONE, observe(null, null))
        assertEquals(PlaybackGuardState.Change.NONE, observe(null, headset))
        assertEquals(PlaybackGuardState.Change.PAUSE, observe(null, speaker))
    }

    @Test fun a2dpStaysAmbiguousEvenWithScoAndEachSpeakerOverlayStartsMuted() {
        val a2dp = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        val request = SpeakerRequest(1, setOf("one"))
        val route = AudioOutputGuard.classify(listOf(a2dp))
        assertEquals(OutputRoute.AMBIGUOUS_EXTERNAL, route)
        assertEquals(PlaybackGate.BlockedHeadphonesOnly, AudioOutputGuard.gate(route, SpeakerGuardMode.HEADPHONES_ONLY, request))
        assertEquals(PlaybackGate.AllowedAutoMuted(request.trackIds), AudioOutputGuard.gate(route, SpeakerGuardMode.AUTO_MUTE, request))
        val outputs = listOf(a2dp, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        // Presence of any SCO profile/device does not prove the active A2DP route is private.
        assertEquals(OutputRoute.AMBIGUOUS_EXTERNAL, AudioOutputGuard.classify(listOf(a2dp), outputs))
        val legacy = PlaybackGuardState()
        for (report in listOf(null, a2dp, null)) {
            val selected = AudioOutputGuard.legacyRoute(listOfNotNull(report), outputs) { false }
            assertEquals(OutputRoute.AMBIGUOUS_EXTERNAL, selected)
            assertEquals(PlaybackGuardState.Change.NONE, legacy.observe(selected, SpeakerGuardMode.AUTO_MUTE, request.trackIds))
        }
        val bleOutputs = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET)
        assertEquals(OutputRoute.PRIVATE_HEADSET, AudioOutputGuard.classify(bleOutputs, bleOutputs))
        for (speaker in listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
            AudioDeviceInfo.TYPE_BLE_SPEAKER)) {
            val guard = PlaybackGuardState()
            val output = AudioOutputGuard.classify(listOf(a2dp, speaker))
            assertEquals(OutputRoute.SPEAKER, output)
            fun start(id: String) = guard.start(AudioOutputGuard.gate(output, SpeakerGuardMode.AUTO_MUTE,
                SpeakerRequest(2, setOf(id))), emptySet())
            start("one")
            guard.toggleMute("one", false)
            start("two")
            assertFalse(guard.isAutoMuted("one"))
            assertTrue(guard.isAutoMuted("two"))
        }
    }

    @Test fun explicitPlayReplacesBlockedRequestButAutomaticResumeAndPhoneCallsWait() {
        val calls = mutableListOf<String>()
        fun request(active: Boolean, user: Boolean) = AppAudioFocusCoordinator.requestFocus(active, true, user,
            { calls.add("abandon") }, { calls.add("request"); Decision.GRANTED })
        assertEquals(Decision.WAIT, request(active = true, user = true))
        assertEquals(Decision.WAIT, request(active = false, user = false))
        assertTrue(calls.isEmpty())
        assertEquals(Decision.GRANTED, request(active = false, user = true))
        assertEquals(listOf("abandon", "request"), calls)
    }

    @Test fun resumeWorksOnEitherSideOfForegroundReady() {
        for (readyFirst in listOf(true, false)) {
            val starts = ForegroundRequests<Int>()
            assertTrue(starts.enqueue(mapOf("one" to 1), userInitiated = true))
            assertFalse(starts.enqueue(mapOf("two" to 2), userInitiated = true))
            starts.interrupted(setOf("playing"), transient = true)
            assertTrue(starts.serviceRequested)
            if (readyFirst) assertTrue(starts.finish().isEmpty())
            starts.resumeAfterInterruption { ids ->
                assertEquals(readyFirst, starts.enqueue(ids.associateWith { 3 }, userInitiated = false))
            }
            assertEquals(setOf("one", "two", "playing"), starts.finish().keys)
        }
    }

    @Test fun preparingServiceCanBeRestartedAfterPauseOrDestruction() {
        val starts = ForegroundRequests<Int>()
        starts.enqueue(mapOf("one" to 1), userInitiated = true)
        starts.interrupted(emptySet(), transient = false)
        assertTrue(starts.enqueue(mapOf("two" to 2), userInitiated = true))
        starts.destroyed()
        assertFalse(starts.serviceRequested)
        starts.resumeAfterInterruption { fail("Stale resume") }
        assertTrue(starts.enqueue(mapOf("three" to 3), userInitiated = true))
        assertEquals(mapOf("three" to 3), starts.finish())
    }

    @Test fun gainProcessorConvertsAllPcmWidthsAndCarriesPartialFrames() {
        val samples = listOf(
            C.ENCODING_PCM_8BIT to byteArrayOf(192.toByte(), 96),
            C.ENCODING_PCM_16BIT to byteArrayOf(0, 64, 0, -32),
            C.ENCODING_PCM_24BIT to byteArrayOf(0, 0, 64, 0, 0, -32),
            C.ENCODING_PCM_32BIT to byteArrayOf(0, 0, 0, 64, 0, 0, 0, -32),
            C.ENCODING_PCM_FLOAT to ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putFloat(.5f).putFloat(-.25f).array()
        )
        for ((encoding, bytes) in samples) {
            val processor = GainAudioProcessor()
            val format = processor.configure(AudioProcessor.AudioFormat(48000, 2, encoding))
            val sixteen = encoding == C.ENCODING_PCM_8BIT || encoding == C.ENCODING_PCM_16BIT
            assertEquals(if (sixteen) C.ENCODING_PCM_16BIT else C.ENCODING_PCM_FLOAT, format.encoding)
            processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
            fun queue(start: Int, length: Int) {
                processor.queueInput(ByteBuffer.wrap(bytes, start, length).order(ByteOrder.nativeOrder()))
            }
            fun verify(l: Float, r: Float) {
                val output = processor.output.order(ByteOrder.nativeOrder())
                fun sample() = if (sixteen) output.short / 32768f else output.float
                assertEquals(l, sample(), .00004f)
                assertEquals(r, sample(), .00004f)
                assertFalse(output.hasRemaining())
            }
            queue(0, bytes.size)
            verify(.5f, -.25f)
            processor.setStereoConfig(true, .5f)
            processor.setGain(2f)
            queue(0, 1)
            assertFalse(processor.output.hasRemaining())
            queue(1, bytes.size - 1)
            verify(.125f, .25f)
            processor.setStereoConfig(false, 0f)
            queue(0, bytes.size)
            verify(MixerMath.applyGainWithSoftLimit(.5f, 2f), -.5f)
            processor.reset()
        }
    }

    @Test fun remotePathAndListingSurviveLibraryTabsMixerAndVideoReturn() {
        val listing = DirectoryListing(pc.id, "/music/live", 10)
        val origin = AppUiState(libraryTab = LibraryTab.WEBDAV, webDavSources = listOf(pc),
            activeWebDavSourceId = pc.id, webDavPathStack = listOf("/", "/music", listing.path),
            directoryListing = listing)
        val ui = MutableStateFlow(origin)
        val navigation = PlaybackNavigation(ui)
        navigation.setLibraryTab(LibraryTab.AUDIO)
        navigation.setLibraryTab(LibraryTab.WEBDAV)
        navigation.setDestination(MainDestination.MIXER)
        navigation.setDestination(MainDestination.VIDEO)
        navigation.setDestination(MainDestination.LIBRARY)
        assertEquals(origin, ui.value)
        navigation.openingVideo()
        navigation.setDestination(MainDestination.VIDEO)
        navigation.setDestination(MainDestination.MIXER)
        navigation.setDestination(MainDestination.VIDEO)
        var closed = false
        navigation.closeVideoAndReturn({ closed = true }) { _, _ -> fail("Unnecessary fetch") }
        assertTrue(closed)
        assertEquals(origin, ui.value)
        assertSame(listing, ui.value.directoryListing)

        navigation.openingVideo()
        ui.value = AppUiState(destination = MainDestination.VIDEO, webDavSources = listOf(pc))
        var restored = false
        navigation.closeVideoAndReturn({}) { source, stack ->
            assertEquals(pc, source)
            assertEquals(origin.webDavPathStack, stack)
            restored = true
        }
        assertTrue(restored)
        assertEquals(MainDestination.LIBRARY, ui.value.destination)
        assertEquals(LibraryTab.WEBDAV, ui.value.libraryTab)

        ui.value = origin
        navigation.openingVideo()
        ui.value = AppUiState(destination = MainDestination.VIDEO)
        navigation.closeVideoAndReturn({}) { _, _ -> fail("Reopened a deleted source") }
        assertNull(ui.value.activeWebDavSourceId)
    }

    @Test fun videoOriginSurvivesMixerAndClearsOnCloseOrOpeningFromVideoGrid() {
        val ui = MutableStateFlow(AppUiState())
        val navigation = PlaybackNavigation(ui)
        fun open() {
            navigation.openingVideo()
            navigation.setDestination(MainDestination.VIDEO)
        }
        fun close() = navigation.closeVideoAndReturn({}) { _, _ -> fail("Unexpected WebDAV") }
        for (origin in listOf(AppUiState(libraryTab = LibraryTab.FOLDERS, selectedFolderPath = "Music"),
            AppUiState(libraryTab = LibraryTab.CATEGORIES, selectedCategoryId = "movies"),
            AppUiState(libraryTab = LibraryTab.PLAYLISTS, selectedPlaylistId = "queue"),
            AppUiState(destination = MainDestination.MIXER))) {
            ui.value = origin
            open()
            navigation.setLibraryTab(LibraryTab.ALL)
            close()
            assertEquals(origin, ui.value)
        }
        open()
        open()
        close()
        assertEquals(MainDestination.VIDEO, ui.value.destination)
        navigation.setDestination(MainDestination.LIBRARY)
        open()
        navigation.setDestination(MainDestination.MIXER)
        navigation.setDestination(MainDestination.VIDEO)
        close()
        assertEquals(MainDestination.LIBRARY, ui.value.destination)
        open()
        navigation.clearVideoOrigin()
        close()
        assertEquals(MainDestination.VIDEO, ui.value.destination)
    }

    @Test fun overlayTapUsesOneItemAndEmitsEvenForRepeatedDuplicatesAndLimitFailures() {
        val item = LocalMediaItem("a", "uri", "Rain")
        val mixer = MutableStateFlow(MixerUiState())
        val events = mutableListOf<String>()
        fun tap(gate: PlaybackGate) = addSingleOverlay(item, mixer, { queue, start ->
            assertEquals(listOf(item), queue)
            assertEquals(0, start)
            if (gate.isAllowed) {
                val tracks = mixer.value.overlayTracks
                val track = TrackState("o${tracks.size}", false, "o", item, queue)
                mixer.value = mixer.value.copy(overlayTracks = tracks + track)
            }
            gate
        }, events::add)
        repeat(7) { tap(PlaybackGate.Allowed) }
        tap(PlaybackGate.AllowedAutoMuted(setOf("o7")))
        repeat(2) { tap(PlaybackGate.OverlayLimitReached) }
        assertEquals("已加入混音台（共 1 轨）", events.first())
        assertEquals("已加入混音台（Rain ×7，共 7 轨）", events[6])
        assertTrue(events[7].contains("共 8 轨，外放已自动静音"))
        assertEquals(10, events.size)
        assertEquals(List(2) { PlaybackGate.OverlayLimitReached.failureMessage() }, events.takeLast(2))
        assertEquals(mapOf(item.uri to 8), libraryPlaybackOf(mixer.value).overlayCounts)
        val subset = mixer.value.copy(overlayTracks = mixer.value.overlayTracks.take(6))
        val added = mutableListOf<LocalMediaItem>()
        val partial = subset.addOverlayBatch(List(3) { item }, { added.add(it); PlaybackGate.Allowed }, {})
        assertEquals(listOf(item, item), added)
        assertTrue(partial!!.contains("8 条") && partial.contains("跳过"))
    }

    @Test fun pairingAndDiscoveryUseOptionalValidatedIds() {
        val url = "anmusic-lan://pc.local:9836?key=abc&id="
        assertEquals("A-123", LanPairing.parse(url + "%20A-123%20").getOrThrow().deviceId)
        val json = """{"magic":"ANMUSIC_PEER_V1","version":1,"port":9836,"deviceId":"A-123"}"""
        assertEquals("A-123", LanPairing.parseDiscoveryReply(json, "192.168.1.9")?.deviceId)
        for (bad in listOf("", "bad/id", "bad_name", "x".repeat(65))) {
            assertNull(LanPairing.parse(url + bad).getOrThrow().deviceId)
            assertNull(requireNotNull(LanPairing.parseDiscoveryReply(json.replace("A-123", bad), "192.168.1.9")).deviceId)
        }
        assertNull(LanPairing.parse("pc.local").getOrThrow().deviceId)
    }

    @Test fun discoveryOnlyOffersCandidatesAndConfirmedMoveKeepsEncryptedCredential() = runBlocking {
        val dir = temp.newFolder()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = EncryptedCredentialStore(temp.newFolder()) { key }
        val repo = AppPersistenceRepository(dir, credentials = store)
        val second = pc.copy(id = "second", baseUrl = "http://192.168.1.9:9000", deviceId = "other")
        val sources = repo.update {
            it.copy(webDavSources = listOf(pc.copy(password = "test-key", deviceId = "desktop-1"), second))
        }.webDavSources
        val first = sources.first()
        val requests = mutableListOf<Pair<String, String?>>()
        serve({ ex ->
            requests.add(ex.requestURI.path to ex.requestHeaders.getFirst("Authorization"))
            directory(ex)
        }) { target ->
            val peer = LanDiscoveredPeer("New name", "127.0.0.1", java.net.URI(target.baseUrl).port,
                rootPath = "/shared", deviceId = "desktop-1")
            assertEquals(second, sources.matchingLanSource(second.id, peer.deviceId, pc.baseUrl))
            assertEquals(first, sources.matchingLanSource(null, peer.deviceId, second.baseUrl))
            assertEquals(second, sources.matchingLanSource(null, null, second.baseUrl))
            assertNull(sources.matchingLanSource(null, null, peer.baseUrl))
            val ui = AppUiState(webDavSources = sources).withDiscoveredLanPeers(listOf(peer))
            assertEquals(listOf(peer), ui.discoveredLanPeers)
            assertEquals(sources, ui.webDavSources)
            assertTrue(runCatching {
                repo.update { it.copy(webDavSources = listOf(first.copy(baseUrl = peer.baseUrl))) }
            }.isFailure)
            assertTrue(runCatching { repo.migrateLanPcEndpoint(first, peer.copy(deviceId = "other")) }.isFailure)
            assertEquals(sources, repo.load().webDavSources)
            assertTrue(requests.isEmpty())

            val updated = repo.migrateLanPcEndpoint(first, peer).webDavSources
            // Pre-auth OPTIONS probe must happen without credentials before sending Basic auth.
            assertEquals(listOf("/shared/" to null, "/shared/" to WebDavClient.basicAuthHeader("anmusic", "test-key")), requests)
            assertEquals(listOf(first.copy(baseUrl = peer.baseUrl, rootPath = peer.rootPath), second), updated)
            val reopened = AppPersistenceRepository(dir, credentials = store)
            assertEquals(updated, reopened.load().webDavSources)
            assertNotNull(first.credentialRef)
            assertEquals(first.credentialRef, updated.first().credentialRef)
            assertEquals("test-key", reopened.sourceForAccess(updated.first()).password)
            assertFalse(File(dir, "anmusic_state_v1.json").readText().contains("test-key"))
        }
    }

    @Test fun failedMigrationRejectsWrongOrMalformedIdsAndHttpFailuresWithoutSaving() = runBlocking {
        val dir = temp.newFolder()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = EncryptedCredentialStore(temp.newFolder()) { key }
        val repo = AppPersistenceRepository(dir, credentials = store)
        val original = repo.update {
            it.copy(webDavSources = listOf(pc.copy(deviceId = "desktop-1", password = "secret-key")))
        }.webDavSources.single()
        val authedPaths = mutableListOf<String>()
        serve({ ex ->
            if (ex.requestHeaders.getFirst("Authorization") != null) authedPaths.add(ex.requestURI.path)
            when (ex.requestURI.path) {
                "/wrong/" -> directory(ex, "desktop-2")
                "/invalid/" -> directory(ex, "invalid/id")
                "/missing/" -> directory(ex, null)
                "/denied/" -> {
                    if (ex.requestMethod == "OPTIONS") ex.responseHeaders.add("X-AnMusic-Device-Id", "desktop-1")
                    ex.sendResponseHeaders(401, -1)
                }
                else -> ex.sendResponseHeaders(401, -1)
            }
        }) { target ->
            val peer = LanDiscoveredPeer("PC", "127.0.0.1", java.net.URI(target.baseUrl).port, deviceId = original.deviceId)
            for (path in listOf("/wrong", "/invalid", "/missing", "/denied")) {
                val failure = runCatching { repo.migrateLanPcEndpoint(original, peer.copy(rootPath = path)) }.exceptionOrNull()
                assertTrue(failure is IOException)
                assertTrue(failure!!.message!!.contains(if (path == "/denied") "401" else "设备标识"))
                assertEquals(original, repo.load().webDavSources.single())
                assertEquals(original, AppPersistenceRepository(dir, credentials = store).load().webDavSources.single())
            }
            // Wrong, malformed, or missing device IDs must NEVER receive Basic credentials.
            assertEquals(listOf("/denied/"), authedPaths)
        }
    }

    @Test fun reusedIpWithAnotherAdvertisedOrProbedIdCreatesSeparateSavedPcs() = runBlocking {
        serve(::directory) { target ->
            for (incomingId in listOf("desktop-1", null)) {
                val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                val store = EncryptedCredentialStore(temp.newFolder()) { key }
                val repo = AppPersistenceRepository(temp.newFolder(), credentials = store)
                val original = repo.update {
                    it.copy(webDavSources = listOf(target.copy(deviceId = "original", password = "first")))
                }.webDavSources.single()
                val ui = MutableStateFlow(AppUiState(webDavSources = listOf(original)))
                val incoming = target.copy(id = java.util.UUID.randomUUID().toString(), deviceId = incomingId, password = "second")
                val error = ui.testAndSave(incoming, null, openRoot = true) { bound, existing, _ ->
                    assertNull(existing)
                    assertEquals(incoming.id, bound.id)
                    repo.update { it.copy(webDavSources = it.webDavSources + bound) }
                    null
                }
                assertNull(error)
                val saved = repo.load().webDavSources
                assertEquals(2, saved.size)
                assertEquals(original.copy(endpointSuperseded = true), saved.first())
                assertEquals("desktop-1", saved.last().deviceId)
                assertEquals(target.baseUrl, saved.last().baseUrl)
                assertNotEquals(original.credentialRef, saved.last().credentialRef)
                assertThrows(IOException::class.java) { repo.sourceForAccess(original) }
                assertThrows(IOException::class.java) { repo.sourceForAccess(saved.first()) }
                assertEquals("first", store.get(requireNotNull(original.credentialRef)))
                assertEquals("second", repo.sourceForAccess(saved.last()).password)
                assertEquals(saved.last(), saved.matchingLanSource(null, null, target.baseUrl))
            }
        }
    }

    @Test fun reusedAddressBlocksStaleDirectoryImageAndMediaRangeReconnectBeforeHttp() = runBlocking {
        val requests = AtomicInteger()
        serve({ ex ->
            requests.incrementAndGet()
            if (ex.requestMethod == "OPTIONS") {
                ex.responseHeaders.add("X-AnMusic-Device-Id", "A")
                ex.sendResponseHeaders(401, -1)
                return@serve
            }
            ex.responseHeaders.add("Content-Range", "bytes 0-0/4")
            ex.sendResponseHeaders(206, 1)
            ex.responseBody.write(42)
        }) { target ->
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = EncryptedCredentialStore(temp.newFolder()) { key }
            val repo = AppPersistenceRepository(temp.newFolder(), credentials = store)
            val original = repo.update {
                it.copy(webDavSources = listOf(target.copy(deviceId = "A", password = "first")))
            }.webDavSources.single()
            val uri = DavTransport.mediaUri(original.id, "/a.mp3")
            // Hold the pre-pairing snapshot even across the retry.
            fun stream() = DavMediaStream(uri, { listOf(original) }, repo::sourceForAccess)
            stream().use { playing ->
                val bytes = ByteArray(4)
                playing.open(0, 4)
                assertEquals(1, playing.read(bytes, 0, 4))
                assertEquals(2, requests.get()) // 1 unauthenticated OPTIONS probe + 1 GET

                val other = target.copy(id = "other", deviceId = "B", baseUrl = target.baseUrl + "/", password = "second")
                repo.update { it.copy(webDavSources = it.webDavSources + other) }
                val message = "该电脑的旧局域网地址已被其他设备占用，请重新扫描或更新地址"
                val blocked = repo.load().webDavSources.first()
                val samePeer = LanDiscoveredPeer("PC", "127.0.0.1", java.net.URI(target.baseUrl).port, deviceId = "A")
                val failure = runCatching { repo.migrateLanPcEndpoint(blocked, samePeer) }.exceptionOrNull()
                assertTrue(failure is IOException)
                assertEquals(message, failure?.message)
                assertEquals(message, assertThrows(IOException::class.java) { repo.sourceForAccess(original) }.message)
                assertEquals(message, repo.listDirectory(original, "/").errorMessage)
                val loader = RemoteImageLoader(this, { listOf(original) }, repo::sourceForAccess)
                assertNull(loader.load(original.id, "${original.baseUrl}/cover.jpg", 100))
                assertEquals(message, assertThrows(IOException::class.java) { stream().use { it.open(0, 4) } }.message)
                assertEquals(message, assertThrows(IOException::class.java) { playing.read(bytes, 1, 3) }.message)
                assertEquals(2, requests.get())
            }
        }
    }

    @Test fun discoveredConflictingPeerBlocksOldCredentialsWithoutPersistingTrustChange() = runBlocking {
        val requests = AtomicInteger()
        serve({ ex ->
            requests.incrementAndGet()
            directory(ex, "B")
        }) { target ->
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = EncryptedCredentialStore(temp.newFolder()) { key }
            val repo = AppPersistenceRepository(temp.newFolder(), credentials = store)
            val original = repo.update {
                it.copy(webDavSources = listOf(target.copy(deviceId = "A", password = "secret-a")))
            }.webDavSources.single()
            val port = java.net.URI(target.baseUrl).port
            val conflictingPeer = LanDiscoveredPeer("Guest-PC", "127.0.0.1", port, deviceId = "B")
            // Discovery sees device B at device A's saved address before user ever pairs B.
            repo.updateDiscoveredLanPeers(listOf(conflictingPeer))
            assertEquals(LanPairing.SUPERSEDED_MESSAGE, assertThrows(IOException::class.java) { repo.sourceForAccess(original) }.message)
            assertEquals(LanPairing.SUPERSEDED_MESSAGE, repo.listDirectory(original, "/").errorMessage)
            val loader = RemoteImageLoader(this, { listOf(original) }, repo::sourceForAccess)
            assertNull(loader.load(original.id, "${original.baseUrl}/cover.jpg", 100))
            assertEquals(0, requests.get())
            // Transient discovery signal must not permanently rewrite persisted endpointSuperseded.
            assertFalse(repo.load().webDavSources.single().endpointSuperseded)

            // Even if discovery list is cleared, pre-auth OPTIONS probe rejects device B with 0 Basic headers sent.
            repo.updateDiscoveredLanPeers(emptyList())
            val authedRequests = AtomicInteger()
            serve({ ex ->
                if (ex.requestHeaders.getFirst("Authorization") != null) authedRequests.incrementAndGet()
                directory(ex, "B")
            }) { reassigned ->
                val movedSource = original.copy(baseUrl = reassigned.baseUrl)
                val result = WebDavClient.listDirectory(movedSource.copy(password = "secret-a"), "/")
                assertTrue(result.errorMessage?.contains("设备标识") == true)
                assertEquals(0, authedRequests.get())
            }
        }
    }

    @Test fun confirmedMoveRestoresOnlyTheNewAddressAndSupersedesItsPriorOwner() = runBlocking {
        val dir = temp.newFolder()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = EncryptedCredentialStore(temp.newFolder()) { key }
        val repo = AppPersistenceRepository(dir, credentials = store)
        val requests = mutableListOf<String?>()
        serve({ ex ->
            requests.add(ex.requestHeaders.getFirst("Authorization"))
            directory(ex, "A")
        }) { target ->
            val uri = DavTransport.mediaUri(pc.id, "/a.mp3")
            val track = MixTrackSnapshot(uri, "track", false, 100, 1f, LoopMode.ONE, false, false)
            val initial = repo.update {
                it.copy(webDavSources = listOf(pc.copy(deviceId = "A", password = "first"),
                    target.copy(id = "third", deviceId = "C", password = "third")),
                    playlists = listOf(Playlist(name = "p", mediaUris = listOf(uri))),
                    mediaStats = mapOf(uri to MediaStat(uri, 3)), favoriteUris = setOf(uri),
                    mixPresets = listOf(MixPreset(name = "mix", tracks = listOf(track))))
            }
            val (original, third) = initial.webDavSources
            val paired = repo.update {
                it.copy(webDavSources = it.webDavSources + pc.copy(id = "other", deviceId = "B", password = "second"))
            }
            val reopened = AppPersistenceRepository(dir, credentials = store)
            assertThrows(IOException::class.java) { reopened.sourceForAccess(original) }
            val saved = reopened.load().webDavSources
            assertEquals(paired.webDavSources, saved)
            val blocked = saved.first()
            assertEquals(original.copy(endpointSuperseded = true), blocked)
            val peer = LanDiscoveredPeer("PC", "127.0.0.1", java.net.URI(target.baseUrl).port, deviceId = "A")
            val migrated = reopened.migrateLanPcEndpoint(blocked, peer)
            val active = migrated.webDavSources.first()
            assertEquals(original.copy(baseUrl = peer.baseUrl), active)
            assertEquals(third.copy(endpointSuperseded = true), migrated.webDavSources[1])
            assertEquals(saved.last(), migrated.webDavSources.last())
            assertEquals(initial.playlists, migrated.playlists)
            assertEquals(initial.mediaStats, migrated.mediaStats)
            assertEquals(initial.favoriteUris, migrated.favoriteUris)
            assertEquals(initial.mixPresets, migrated.mixPresets)
            assertThrows(IOException::class.java) { reopened.sourceForAccess(third) }
            assertThrows(IOException::class.java) { reopened.sourceForAccess(original) }
            assertThrows(IOException::class.java) { reopened.sourceForAccess(blocked) }
            assertEquals("first", reopened.sourceForAccess(active).password)
            assertNull(reopened.listDirectory(active, "/").errorMessage)
            val basic = WebDavClient.basicAuthHeader("anmusic", "first")
            assertEquals(listOf(null, basic, null, basic), requests)
            assertEquals(migrated.webDavSources, AppPersistenceRepository(dir, credentials = store).load().webDavSources)
        }
    }

    @Test fun explicitReconnectRequiresANewAddressAndClaimsItForTheExistingId() = runBlocking {
        val requests = AtomicInteger()
        serve({ ex ->
            requests.incrementAndGet()
            directory(ex, "A")
        }) { target ->
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = EncryptedCredentialStore(temp.newFolder()) { key }
            val repo = AppPersistenceRepository(temp.newFolder(), credentials = store)
            val sources = repo.update {
                it.copy(webDavSources = listOf(pc.copy(deviceId = "A"), pc.copy(id = "other", deviceId = "B"),
                    target.copy(id = "third", deviceId = "C")))
            }.webDavSources
            val blocked = sources.first()
            assertTrue(blocked.endpointSuperseded)
            val ui = MutableStateFlow(AppUiState(webDavSources = sources))
            suspend fun reconnect(url: String) = ui.testAndSave(
                blocked.copy(baseUrl = url, password = "fresh"), blocked, openRoot = true
            ) { bound, old, _ ->
                repo.update { state -> state.copy(webDavSources = state.webDavSources.map { if (it == old) bound else it }) }
                null
            }
            assertEquals(LanPairing.SUPERSEDED_MESSAGE, reconnect(blocked.baseUrl + "/"))
            assertNull(reconnect(target.baseUrl))
            assertEquals(2, requests.get()) // 1 unauthenticated OPTIONS probe + 1 PROPFIND
            val saved = repo.load().webDavSources
            assertEquals(blocked.id, saved.first().id)
            assertFalse(saved.first().endpointSuperseded)
            assertEquals("fresh", repo.sourceForAccess(saved.first()).password)
            assertEquals(sources[1], saved[1])
            assertTrue(saved.last().endpointSuperseded)
        }
    }

    @Test fun supersededEndpointJsonRoundTripsAndLegacySourcesDefaultToActive() {
        val blocked = pc.copy(deviceId = "A", endpointSuperseded = true)
        val state = AppPersistenceRepository.PersistedState(webDavSources = listOf(blocked))
        val json = AppPersistenceRepository.toJson(state)
        assertEquals(blocked, AppPersistenceRepository.fromJson(json).webDavSources.single())
        json.getJSONArray("webDavSources").getJSONObject(0).remove("endpointSuperseded")
        assertEquals(blocked.copy(endpointSuperseded = false), AppPersistenceRepository.fromJson(json).webDavSources.single())
    }

    private suspend fun serve(handler: (HttpExchange) -> Unit, test: suspend (WebDavSource) -> Unit) {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { ex -> ex.use(handler) }
        http.start()
        try {
            test(pc.copy(baseUrl = "http://127.0.0.1:${http.address.port}"))
        } finally {
            http.stop(0)
        }
    }

    private fun directory(ex: HttpExchange, deviceId: String? = "desktop-1") {
        val rows = (0..9).joinToString("") {
            """<response><href>$it.mp3</href><propstat><prop><getcontenttype>audio/mpeg</getcontenttype></prop>
                <status>HTTP/1.1 200 OK</status></propstat></response>"""
        }
        val xml = """<multistatus xmlns="DAV:">$rows</multistatus>""".toByteArray()
        if (deviceId != null) ex.responseHeaders.add("X-AnMusic-Device-Id", deviceId)
        ex.sendResponseHeaders(207, xml.size.toLong())
        ex.responseBody.write(xml)
    }

    @Test fun firstPropfindLearnsIdThenBrowsingIsMemoryOnlyAndReferencesSurviveRestart() = runBlocking {
        serve(::directory) { source ->
            val dir = temp.newFolder()
            val repo = AppPersistenceRepository(dir)
            repo.update { it.copy(webDavSources = listOf(source)) }
            val result = repo.listDirectory(source, "/")
            assertNull(result.errorMessage)
            assertEquals("desktop-1", result.deviceId)
            val bound = AppPersistenceRepository(dir).load().webDavSources.single()
            assertEquals("desktop-1", bound.deviceId)
            val file = File(dir, "anmusic_state_v1.json")
            val before = file.readText()
            val listing = repo.listDirectory(bound, "/next")
            val uris = listing.entries.map { requireNotNull(it.mediaItem).uri }
            assertEquals(10, uris.size)
            assertEquals(before, file.readText())
            assertTrue(repo.load().mediaLookup(emptyList()).keys.containsAll(uris))
            assertTrue(AppPersistenceRepository(dir).load().remoteMedia.isEmpty())
            val track = MixTrackSnapshot(uris[1], "track", false, 100, 1f, LoopMode.ONE, false, false,
                queueUris = listOf(uris[2]))
            repo.update {
                it.copy(playlists = listOf(Playlist(name = "p", mediaUris = listOf(uris[0]))),
                    mixPresets = listOf(MixPreset(name = "preset", tracks = listOf(track))),
                    favoriteUris = setOf(uris[3]), tagsByUri = mapOf(uris[4] to listOf("tag")),
                    bookmarksByUri = mapOf(uris[5] to listOf(TimestampBookmark(positionMs = 50, label = "b"))),
                    mediaStats = mapOf(uris[6] to MediaStat(uris[6], 1)), excludedRecommendUris = setOf(uris[7]),
                    resumePositionsMs = mapOf(uris[8] to 123L))
            }
            assertEquals(uris.take(9).toSet(), AppPersistenceRepository(dir).load().remoteMedia.keys)
            assertTrue(repo.load().mediaLookup(emptyList()).containsKey(uris[9]))
            repo.update { it.copy(favoriteUris = emptySet()) }
            assertEquals(uris.take(9).toSet() - uris[3], AppPersistenceRepository(dir).load().remoteMedia.keys)
            repo.update { it.copy(webDavSources = emptyList()) }
            assertTrue(repo.load().mediaLookup(emptyList()).isEmpty())
        }
    }

    @Test fun firstPlaybackCheckpointPromotesBrowsedRemoteTrack() = runBlocking {
        serve(::directory) { source ->
            val dir = temp.newFolder()
            val repo = AppPersistenceRepository(dir)
            val bound = source.copy(deviceId = "desktop-1")
            repo.update { it.copy(webDavSources = listOf(bound)) }
            val item = requireNotNull(repo.listDirectory(bound, "/").entries.first().mediaItem)
            val done = CompletableDeferred<Unit>()
            repo.enqueuePlayback(mapOf(item.uri to 3000L), emptyMap()) { done.complete(Unit) }
            withTimeout(3000) { done.await() }
            val saved = AppPersistenceRepository(dir).load()
            assertEquals(item, saved.remoteMedia[item.uri])
            assertEquals(3000L, saved.resumePositionsMs[item.uri])
        }
    }

    @Test fun imageAuthFailuresStopQueuedRequestsUntilSourceEviction() = runBlocking {
        for (status in listOf(401, 429)) {
            val calls = AtomicInteger()
            serve({ ex ->
                calls.incrementAndGet()
                ex.sendResponseHeaders(status, -1)
            }) { source ->
                val other = source.copy(id = "other")
                val loader = RemoteImageLoader(this, { listOf(source, other) }, { it })
                suspend fun load(id: String, index: Int) = loader.load(id, "${source.baseUrl}/$index.jpg", 100)
                withTimeout(5000) {
                    List(20) { async { load(source.id, it) } }.awaitAll().forEach { assertNull(it) }
                }
                val blocked = calls.get()
                assertTrue("Expected at most the 3 initial requests, got $blocked", blocked in 1..3)
                assertNull(load(source.id, 21))
                assertEquals(blocked, calls.get())
                assertNull(load(other.id, 22))
                assertEquals(blocked + 1, calls.get())
                loader.evictSource(source.id)
                assertNull(load(source.id, 23))
                assertEquals(blocked + 2, calls.get())
                assertNull(load(other.id, 24))
                assertEquals(blocked + 2, calls.get())
            }
        }
    }

    @Test fun streamingReconnectStartsAtDeliveredOffsetAndStopsAtRequestedEnd() = runBlocking {
        assertEquals(20_000, DavTransport.client.readTimeoutMillis)
        assertEquals(90_000, DavTransport.streamingClient.readTimeoutMillis)
        for (honorsRange in listOf(true, false)) {
            val ranges = mutableListOf<String>()
            serve({ ex ->
                ranges.add(ex.requestHeaders.getFirst("Range"))
                val (start, end) = when {
                    ranges.size == 1 -> 2 to 4
                    honorsRange -> 5 to 9
                    else -> 0 to 9
                }
                val body = "0123456789".substring(start, end + 1).toByteArray()
                if (start > 0) ex.responseHeaders.add("Content-Range", "bytes $start-$end/10")
                ex.sendResponseHeaders(if (start > 0) 206 else 200, body.size.toLong())
                ex.responseBody.write(body)
            }) { source ->
                DavMediaStream(DavTransport.mediaUri(source.id, "/a.mp3"), { listOf(source) }, { it }).use { media ->
                    assertEquals(6L, media.open(2, 6))
                    val bytes = ByteArray(10)
                    var n = 0
                    while (true) {
                        val count = media.read(bytes, n, bytes.size - n)
                        if (count < 0) break
                        n += count
                    }
                    assertEquals("234567", String(bytes, 0, n))
                    assertEquals(listOf("bytes=2-7", "bytes=5-"), ranges)
                }
            }
        }
    }

    @Test fun streamingReconnectAbortsInsteadOfSplicingWhenEtagChangesOrIfRangeFails() = runBlocking {
        // Case 1: Server ignores If-Range and serves a different ETag on reconnect -> must fail.
        var reqCount = 0
        val seenIfRanges = mutableListOf<String?>()
        serve({ ex ->
            reqCount++
            seenIfRanges.add(ex.requestHeaders.getFirst("If-Range"))
            if (reqCount == 1) {
                ex.responseHeaders.add("ETag", "\"v1\"")
                ex.responseHeaders.add("Content-Range", "bytes 0-1/4")
                ex.sendResponseHeaders(206, 2)
                ex.responseBody.write("AA".toByteArray())
            } else {
                ex.responseHeaders.add("ETag", "\"v2\"")
                ex.responseHeaders.add("Content-Range", "bytes 2-3/4")
                ex.sendResponseHeaders(206, 2)
                ex.responseBody.write("BB".toByteArray())
            }
        }) { source ->
            DavMediaStream(DavTransport.mediaUri(source.id, "/a.mp3"), { listOf(source) }, { it }).use { media ->
                media.open(0, 4)
                val buf = ByteArray(4)
                assertEquals(2, media.read(buf, 0, 4))
                assertThrows(IOException::class.java) { media.read(buf, 2, 2) }
                assertEquals(listOf(null, "\"v1\""), seenIfRanges)
            }
        }

        // Case 2: Bounded Range crossing EOF clamps remaining and finishes cleanly without 416.
        var eofRequests = 0
        serve({ ex ->
            eofRequests++
            ex.responseHeaders.add("Content-Range", "bytes 8-9/10")
            ex.sendResponseHeaders(206, 2)
            ex.responseBody.write("89".toByteArray())
        }) { source ->
            DavMediaStream(DavTransport.mediaUri(source.id, "/a.mp3"), { listOf(source) }, { it }).use { media ->
                assertEquals(2L, media.open(8, 5))
                val buf = ByteArray(5)
                assertEquals(2, media.read(buf, 0, 5))
                assertEquals("89", String(buf, 0, 2))
                assertEquals(C.RESULT_END_OF_INPUT, media.read(buf, 2, 3))
                assertEquals(1, eofRequests)
            }
        }
    }

    @Test fun imageRateLimit429RecoversAfterRetryAfterCooldownWhile401StaysBlocked() = runBlocking {
        var nowMs = 1_000L
        val calls = AtomicInteger()
        serve({ ex ->
            calls.incrementAndGet()
            ex.responseHeaders.add("Retry-After", "5")
            ex.sendResponseHeaders(429, -1)
        }) { source ->
            val loader = RemoteImageLoader(this, { listOf(source) }, { it }, clockMs = { nowMs })
            assertNull(loader.load(source.id, "${source.baseUrl}/1.jpg", 100))
            assertEquals(1, calls.get())
            assertTrue(loader.blockReason(source.id) is RemoteImageLoader.BlockReason.RateLimited)
            // Blocked during cooldown
            nowMs += 4_000L
            assertNull(loader.load(source.id, "${source.baseUrl}/2.jpg", 100))
            assertEquals(1, calls.get())
            // Automatically recovers once Retry-After expires
            nowMs += 1_500L
            assertNull(loader.blockReason(source.id))
            assertNull(loader.load(source.id, "${source.baseUrl}/3.jpg", 100))
            assertEquals(2, calls.get())
        }
    }

    @Test fun streamingRetriesAtMostOnceAndRejectsWrongResumeOffset() = runBlocking {
        for (wrongOffset in listOf(false, true)) {
            val calls = AtomicInteger()
            serve({ ex ->
                val n = calls.incrementAndGet()
                val start = if (n == 1 || wrongOffset) 0 else 1
                ex.responseHeaders.add("Content-Range", "bytes $start-$start/4")
                ex.sendResponseHeaders(206, 1)
                ex.responseBody.write(42)
            }) { source ->
                DavMediaStream("${source.baseUrl}/a.mp3", { listOf(source) }, { it }).use { media ->
                    val bytes = ByteArray(4)
                    media.open(0, 4)
                    assertEquals(1, media.read(bytes, 0, 4))
                    if (!wrongOffset) assertEquals(1, media.read(bytes, 1, 3))
                    assertThrows(IOException::class.java) { media.read(bytes, 2, 2) }
                    assertEquals(2, calls.get())
                }
            }
        }
    }

    @Test fun mdnsAcceptsUtf8RootAndOptionalIdAndValidatesPaths() {
        val txt = mapOf("root" to "/音乐".toByteArray(), "id" to " pc-3 ".toByteArray())
        val peer = LanPairing.mdnsPeer("pc", "192.168.1.9", 1234, txt)
        assertEquals("/音乐", peer.rootPath)
        assertEquals("pc-3", peer.deviceId)
        val legacy = LanPairing.mdnsPeer("pc", peer.host, peer.port, emptyMap())
        assertNull(legacy.deviceId)
        assertEquals("/", legacy.rootPath)
        assertThrows(IllegalArgumentException::class.java) { LanPairing.checkedRoot("/../unsafe") }
        // Explicit invalid root values must be rejected consistently with UDP discovery instead of widening to "/".
        for (bad in listOf("/../unsafe".toByteArray(), "/%2e%2e".toByteArray(), byteArrayOf(-1))) {
            assertThrows(Exception::class.java) {
                LanPairing.mdnsPeer(null, peer.host, peer.port, txt + ("root" to bad))
            }
        }
    }

    @Test fun probeRetriesOnceWithinTheOriginalWindowWithOrWithoutReplies() {
        for (maxWait in listOf(37, 5000)) {
            var time = 50L
            val sent = mutableListOf<Long>()
            runProbeWindow({ time }, { sent.add(time) }) { timeout ->
                assertTrue(timeout > 0)
                time += minOf(timeout, maxWait)
            }
            assertEquals(listOf(50L, 750L), sent)
            assertEquals(2550L, time)
        }
    }

    @Test fun presetCapturesEvictedQueueMediaAcrossTracksAndRestarts() = runBlocking {
        serve(::directory) { source ->
            val dir = temp.newFolder()
            val repo = AppPersistenceRepository(dir)
            val bound = source.copy(deviceId = "desktop-1")
            repo.update { it.copy(webDavSources = listOf(bound)) }
            val original = repo.listDirectory(bound, "/").entries.map { requireNotNull(it.mediaItem) }
            val local = LocalMediaItem("l", "l", "local")
            val tracks = listOf(
                TrackState("p", true, "p", original[0], listOf(original[1], original[0], local), 1),
                TrackState("o", false, "o", original[2], listOf(original[2], original[3]))
            )
            // Fill the recent list, then use the real listing path to evict the active media.
            repo.update { state ->
                val full = LinkedHashMap(state.currentBrowsedRemoteMedia)
                repeat(9992) { i ->
                    val uri = DavTransport.mediaUri(bound.id, "/other/$i.mp3")
                    full[uri] = original.first().copy(id = uri, uri = uri)
                }
                state.copy(currentBrowsedRemoteMedia = full)
            }
            val next = repo.listDirectory(bound, "/next")
            assertNull(next.errorMessage)
            assertTrue(original.none { it.uri in repo.load().currentBrowsedRemoteMedia })
            assertTrue(repo.load().remoteMedia.isEmpty())
            val capture = requireNotNull(captureMixPreset(" mix ", tracks, setOf("o"), setOf("p")))
            assertEquals(original.take(4).associateBy { it.uri }, capture.remoteMedia)
            assertTrue(capture.preset.tracks.first().wasPlaying)
            assertTrue(capture.preset.tracks.last().inPauseSnapshot)
            repo.saveMixPreset(capture.preset, capture.remoteMedia)
            val reopened = AppPersistenceRepository(dir).load()
            assertEquals(capture.preset, reopened.mixPresets.single())
            assertEquals(capture.remoteMedia, reopened.remoteMedia)
            val lookup = reopened.mediaLookup(listOf(local))
            reopened.mixPresets.single().tracks.zip(tracks).forEach { (snapshot, track) ->
                assertEquals(track.media, lookup.getValue(snapshot.mediaUri))
                assertEquals(track.queue, snapshot.queueUris.map(lookup::getValue))
            }
        }
    }

    @Test fun rangeRequestsValidateExactStartIncludingZeroAndCustomHeaders() = runBlocking {
        val headers = mutableListOf<List<String>>()
        var reply: String? = null
        serve({ ex ->
            headers.add(ex.requestHeaders["Range"].orEmpty())
            reply?.let { ex.responseHeaders.add("Content-Range", it) }
            ex.sendResponseHeaders(206, 6)
            ex.responseBody.write("012345".toByteArray())
        }) { source ->
            fun open(start: Long, length: Long, custom: String?) =
                DavMediaStream("${source.baseUrl}/a.mp3", { listOf(source) }, { it }).use {
                    it.open(start, length, custom)
                }
            reply = "bytes 10-15/100"
            val wrong = assertThrows(IOException::class.java) { open(0, 6, "bytes=10-15") }
            assertEquals("网盘返回了错误的音频范围", wrong.message)
            assertEquals(listOf("bytes=0-5"), headers.last())
            assertThrows(IOException::class.java) { open(0, -1, "bytes=0-") }
            assertEquals(6L, open(0, -1, "bytes=10-15"))
            assertEquals(listOf("bytes=10-15"), headers.last())
            reply = "bytes 0-5/100"
            assertThrows(IOException::class.java) { open(0, -1, "bytes=10-") }
            assertEquals(6L, open(0, 6, null))
            assertEquals(6L, open(0, -1, null))
            assertTrue(headers.last().isEmpty())
            reply = null
            assertThrows(IOException::class.java) { open(0, 6, null) }
        }
    }

    @Test fun supersededLanPcCanReclaimOriginalIpViaVerifiedRepairAndTestTargetKeepsDeviceId() = runBlocking {
        serve({ ex -> directory(ex, "AABBCC") }) { target ->
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val store = EncryptedCredentialStore(temp.newFolder()) { key }
            val repo = AppPersistenceRepository(temp.newFolder(), credentials = store)
            val pcA = target.copy(id = "pc-a", deviceId = "aabbcc")
            val pcB = target.copy(id = "pc-b", deviceId = "DDEEFF")
            val seeded = repo.update { it.copy(webDavSources = listOf(pcA, pcB)) }.webDavSources
            assertTrue(seeded.first { it.id == "pc-a" }.endpointSuperseded)
            assertFalse(seeded.first { it.id == "pc-b" }.endpointSuperseded)

            // Unverified rename/update cannot clear endpointSuperseded on pc-a
            val unverified = repo.update { state ->
                state.copy(webDavSources = state.webDavSources.map {
                    if (it.id == "pc-a") it.copy(name = "Renamed", endpointSuperseded = false) else it
                })
            }.webDavSources
            assertTrue(unverified.first { it.id == "pc-a" }.endpointSuperseded)

            // Fresh re-pairing via + 配对连接 (old == null) verifies X-AnMusic-Device-Id case-insensitively
            // and reclaims the original IP, superseding pc-b.
            val ui = MutableStateFlow(AppUiState(webDavSources = unverified))
            val fresh = target.copy(id = "temp-new", password = "new-key", deviceId = "AABBCC")
            val err = ui.testAndSave(fresh, old = null, openRoot = true) { bound, existing, _ ->
                assertEquals("pc-a", bound.id)
                assertEquals("pc-a", existing?.id)
                repo.saveVerifiedLanSource(bound.id) { state ->
                    state.copy(webDavSources = state.webDavSources.map { if (it.id == bound.id) bound else it })
                }
                null
            }
            assertNull(err)
            val afterReclaim = repo.load().webDavSources
            assertFalse(afterReclaim.first { it.id == "pc-a" }.endpointSuperseded)
            assertTrue(afterReclaim.first { it.id == "pc-b" }.endpointSuperseded)

            // Editing a bound LAN PC's baseUrl in WebDavSourceDialog clears deviceId; resolveWebDavTestTarget
            // must re-attach old.deviceId and reject conflicting discovered peers.
            val activePcA = afterReclaim.first { it.id == "pc-a" }
            val editedDraft = activePcA.copy(baseUrl = "http://192.168.1.99:9836", deviceId = null)
            val resolved = resolveWebDavTestTarget(editedDraft, activePcA, emptyList()).getOrThrow()
            assertEquals(activePcA.deviceId, resolved.deviceId)

            val conflictingPeer = LanDiscoveredPeer("Other", "192.168.1.99", 9836, "/", deviceId = "OTHER99")
            val conflictErr = resolveWebDavTestTarget(editedDraft, activePcA, listOf(conflictingPeer)).exceptionOrNull()
            assertEquals(LanPairing.SUPERSEDED_MESSAGE, conflictErr?.message)
        }
    }

    @Test fun legacyPcShareWithoutPreAuthDeviceIdIsBlockedBeforeSendingCredentials() = runBlocking {
        // Legacy pc-share (pre-2cd3b01): 401 Basic realm="AnMusicShare" without X-AnMusic-Device-Id on unauth OPTIONS.
        // Bound LAN PCs must NEVER send Basic credentials (directory, image, or media stream) and must prompt upgrade.
        val authedCount = AtomicInteger()
        serve({ ex ->
            if (ex.requestHeaders.getFirst("Authorization") != null) authedCount.incrementAndGet()
            if (ex.requestMethod == "OPTIONS") {
                ex.responseHeaders.add("WWW-Authenticate", """Basic realm="AnMusicShare"""")
                ex.sendResponseHeaders(401, -1)
                return@serve
            }
            directory(ex, "legacy-pc-1")
        }) { target ->
            val bound = target.copy(deviceId = "legacy-pc-1", password = "secret")
            val listRes = WebDavClient.listDirectory(bound, "/")
            assertEquals(DavTransport.LEGACY_PC_SHARE_MESSAGE, listRes.errorMessage)

            val loader = RemoteImageLoader(this, { listOf(bound) }, { it })
            assertNull(loader.load(bound.id, "${bound.baseUrl}/cover.jpg", 128))

            val streamErr = assertThrows(IOException::class.java) {
                DavMediaStream(DavTransport.mediaUri(bound.id, "/a.mp3"), { listOf(bound) }, { it }).use {
                    it.open(0, 4)
                }
            }
            assertEquals(DavTransport.LEGACY_PC_SHARE_MESSAGE, streamErr.message)
            assertEquals(0, authedCount.get())

            // Manual pairing without advertised deviceId learns deviceId on PROPFIND, then fails pre-auth OPTIONS check
            // before saving so the app never saves a source that immediately fails on reopen.
            val ui = MutableStateFlow(AppUiState())
            var savedCalled = false
            val pairErr = ui.testAndSave(target.copy(deviceId = null, password = "secret"), old = null, openRoot = true) { _, _, _ ->
                savedCalled = true
                null
            }
            assertEquals(DavTransport.LEGACY_PC_SHARE_MESSAGE, pairErr)
            assertFalse(savedCalled)
        }

        // Unrelated HTTP server returning 401 with a different realm must NEVER receive Basic credentials.
        val otherAuthedCount = AtomicInteger()
        serve({ ex ->
            if (ex.requestHeaders.getFirst("Authorization") != null) otherAuthedCount.incrementAndGet()
            ex.responseHeaders.add("WWW-Authenticate", """Basic realm="OtherServer"""")
            ex.sendResponseHeaders(401, -1)
        }) { target ->
            val result = WebDavClient.listDirectory(target.copy(deviceId = "desktop-1", password = "secret"), "/")
            assertEquals("电脑设备标识不匹配，请重新确认地址", result.errorMessage)
            assertEquals(0, otherAuthedCount.get())
        }

        // HTTP 429 on OPTIONS probe reports rate limiting rather than device-id mismatch.
        serve({ ex ->
            ex.responseHeaders.add("Retry-After", "30")
            ex.sendResponseHeaders(429, -1)
        }) { target ->
            val result = WebDavClient.listDirectory(target.copy(deviceId = "desktop-1", password = "secret"), "/")
            assertTrue(result.errorMessage?.contains("HTTP 429") == true)
        }
    }

    @Test fun manualPairWithUnidentifiedServerDoesNotInheritExistingDeviceIdAndVerifiedPairPrunesStalePeer() = runBlocking {
        // Server returns 207 with NO X-AnMusic-Device-Id at an address already saved with deviceId="previous-pc".
        serve({ ex -> directory(ex, deviceId = null) }) { target ->
            val existingBound = target.copy(id = "saved-prev", deviceId = "previous-pc")
            val ui = MutableStateFlow(AppUiState(webDavSources = listOf(existingBound)))
            var savedBound: WebDavSource? = null
            var savedExisting: WebDavSource? = existingBound
            val err = ui.testAndSave(target.copy(id = "fresh-new", deviceId = null, password = "secret"), old = null, openRoot = true) { bound, existing, _ ->
                savedBound = bound
                savedExisting = existing
                null
            }
            assertNull(err)
            assertNull(savedExisting)
            assertEquals("fresh-new", savedBound?.id)
            assertNull(savedBound?.deviceId)
        }

        // Removing an mDNS entry must also evict the matching stale UDP entry for the same addressKey.
        val peer = LanDiscoveredPeer("PC", "192.168.1.10", 9836, "/", deviceId = "old-pc")
        val results = mutableMapOf(
            "mdns:PC-old" to peer,
            "udp:${peer.addressKey}" to peer
        )
        removeDiscoveredPeer(results, "mdns:PC-old")
        assertTrue(results.isEmpty())

        // Verified pairing prunes only stale conflicting peers at the same normalized address.
        val otherHostPeer = LanDiscoveredPeer("Other", "192.168.1.20", 9836, "/", deviceId = "other-pc")
        val verified = WebDavSource("new", "NewPC", "http://192.168.1.10:9836", "anmusic", "", "/", allowInsecureHttp = true, isLanPc = true, deviceId = "new-pc")
        val pruned = pruneConflictingPeersForVerifiedSource(listOf(peer, otherHostPeer), verified)
        assertEquals(listOf(otherHostPeer), pruned)
    }
}
