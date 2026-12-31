package com.anmusic.player

import android.app.Notification
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.media3.common.C
import androidx.media3.common.Player
import com.anmusic.player.audio.*
import com.anmusic.player.data.AppPersistenceRepository
import com.anmusic.player.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PlaybackBackendTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun transientFocusAndAmbiguousRoutesNeverPermitDuckOrPrivatePlayback() {
        assertFalse(AppAudioFocusCoordinator.shouldDuck(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,ExternalAudioFocusPolicy.DUCK))
        assertTrue(AppAudioFocusCoordinator.shouldDuck(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,ExternalAudioFocusPolicy.DUCK))
        val headphones = AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        assertEquals(OutputRoute.PRIVATE_HEADSET,AudioOutputGuard.classify(listOf(headphones)))
        assertEquals(OutputRoute.SPEAKER,AudioOutputGuard.classify(listOf(headphones,AudioDeviceInfo.TYPE_BLE_SPEAKER)))
        assertEquals(OutputRoute.AMBIGUOUS_EXTERNAL,AudioOutputGuard.classify(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)))
        val request = SpeakerRequest(42,setOf("overlay"))
        for (route in listOf(OutputRoute.SPEAKER,OutputRoute.AMBIGUOUS_EXTERNAL)) {
            assertEquals(PlaybackGate.BlockedHeadphonesOnly,AudioOutputGuard.gate(route,SpeakerGuardMode.HEADPHONES_ONLY,request,true))
            assertEquals(PlaybackGate.AllowedAutoMuted(request.trackIds),AudioOutputGuard.gate(route,SpeakerGuardMode.AUTO_MUTE,request))
            assertEquals(PlaybackGate.Allowed,AudioOutputGuard.gate(route,SpeakerGuardMode.AUTO_MUTE,request,true))
        }
    }

    @Test fun pausedServiceMaskSettingsPublishWithoutMixerChanges() = runBlocking {
        val repo = AppPersistenceRepository(temp.newFolder())
        repo.load()
        val paused = MixerUiState()
        val seen = async(start = CoroutineStart.UNDISPATCHED) { repo.privacyMask.drop(1).first() }
        repo.update { it.copy(settings = it.settings.copy(privacyMaskTitle = "Private")) }
        assertEquals("Private",withTimeout(1000) { seen.await() }.title)
        assertFalse(paused.hasPlayIntent)
        val main = TrackState("1",true,"",LocalMediaItem("a","a","Paused"))
        val overlay = main.copy(trackId="2",media=LocalMediaItem("b","b","Audible"),isPrimary=false,isAudible=true,isPlaying=true)
        assertEquals("Audible",representativeTitle(paused.copy(primaryTrack=main,overlayTracks=listOf(overlay))))
    }

    @Test fun ledgerUnionsOverlappingChannelsAndCountsNewOccurrences() {
        val ledger = ListeningLedger()
        val a = ListeningLedger.Occurrence("main",1,"u")
        val b = a.copy(trackId="overlay")
        val next = a.copy(serial=2)
        ledger.observe(0,0,setOf(a,b),setOf(a,b))
        ledger.observe(30_250,30_250,setOf(a,b),emptySet())
        ledger.observe(40_000,40_000,setOf(next),setOf(next))
        ledger.observe(70_100,70_100,emptySet(),emptySet())
        val result = ledger.drain().getValue("u")
        assertEquals(2,result.playCountDelta)
        assertEquals(60_350L,result.listenMsDelta)
        assertTrue(ledger.drain().isEmpty())
    }

    @Test fun ledgerPreservesSessionAcrossCanonicalMigrationAndNeverDoubleCounts() {
        val ledger = ListeningLedger()
        // Track 1 starts under SAF URI, then scan migrates it to canonical MediaStore URI while Track 2 overlaps.
        val t1Before = ListeningLedger.Occurrence("main", 1, "content://saf/1")
        val t1After = ListeningLedger.Occurrence("main", 1, "content://media/1")
        val t2 = ListeningLedger.Occurrence("overlay", 2, "content://media/1")
        ledger.observe(0, 0, setOf(t1Before), setOf(t1Before))
        ledger.observe(15_000, 15_000, setOf(t1After, t2), setOf(t1After, t2))
        ledger.observe(31_000, 31_000, emptySet(), emptySet())
        val deltas = ledger.drain()
        assertEquals(0, deltas["content://saf/1"]?.playCountDelta ?: 0)
        assertEquals(15_000L, deltas["content://saf/1"]?.listenMsDelta ?: 0L)
        assertEquals(1, deltas["content://media/1"]?.playCountDelta)
        assertEquals(16_000L, deltas["content://media/1"]?.listenMsDelta)
    }

    @Test fun shortTransitionsPauseAndSilentIntervals() {
        val ledger = ListeningLedger()
        val a = ListeningLedger.Occurrence("p",1,"a")
        val b = a.copy(serial=2,uri="b")
        val silent = a.copy(trackId="video",uri="silent")
        ledger.observe(0,0,setOf(a,silent),setOf(a))
        assertTrue(ledger.observe(122,122,setOf(b,silent),setOf(b)))
        ledger.observe(234,234,setOf(b,silent),emptySet())
        ledger.observe(555,555,emptySet(),emptySet())
        val delta = ledger.drain()
        assertEquals(122L,delta["a"]?.listenMsDelta)
        assertEquals(112L,delta["b"]?.listenMsDelta)
        assertNull(delta["silent"])
    }

    @Test fun retriesFailedStatsAndCoalescesPositionsExactlyOnce() = runBlocking {
        val dir = temp.newFolder()
        val repo = AppPersistenceRepository(dir)
        repo.load()
        val obstacle = File(dir,"anmusic_state_v1.tmp")
        assertTrue(obstacle.mkdir())
        val ack = CompletableDeferred<Unit>()
        repo.enqueuePlayback(mapOf("u" to 4000L),mapOf("u" to AppPersistenceRepository.StatDelta(1,31_000,80))) { ack.complete(Unit) }
        delay(400)
        assertTrue(repo.load().mediaStats.isEmpty())
        repo.enqueuePlayback(mapOf("u" to 5000L),mapOf("u" to AppPersistenceRepository.StatDelta(0,99,81)))
        obstacle.delete()
        withTimeout(6000) { ack.await() }
        val state = AppPersistenceRepository(dir).load()
        assertEquals(1,state.mediaStats["u"]?.playCount)
        assertEquals(31_099L,state.mediaStats["u"]?.totalListenMs)
        assertEquals(5000L,state.resumePositionsMs["u"])
    }

    @Test fun periodicStatsAndPositionsUseOneRevisionBoundCheckpoint() = runBlocking {
        val dir = temp.newFolder()
        val repo = AppPersistenceRepository(dir)
        repo.saveResumePosition("a",2000)
        val main = File(dir,"anmusic_state_v1.json")
        val before = main.readText()
        val ack = CompletableDeferred<Unit>()
        repo.enqueuePlayback(mapOf("a" to 4000L),mapOf("a" to AppPersistenceRepository.StatDelta(1,30000,1))) { ack.complete(Unit) }
        withTimeout(1000) { ack.await() }
        assertEquals(before,main.readText())
        val reopened = AppPersistenceRepository(dir)
        assertEquals(4000L,reopened.load().resumePositionsMs["a"])
        assertEquals(1,reopened.load().mediaStats["a"]?.playCount)
        reopened.update { it.copy(mediaStats=emptyMap()) }
        assertTrue(AppPersistenceRepository(dir).load().mediaStats.isEmpty())
    }

    @Test fun abBoundsAndPresetRoundTrip() {
        assertEquals(LoopResult.APPLIED,validateLoop(AbLoopRange(700,1000),1000))
        assertEquals(LoopResult.SPAN_TOO_SHORT,validateLoop(AbLoopRange(700,999),1000))
        assertEquals(LoopResult.OUTSIDE_DURATION,validateLoop(AbLoopRange(600,1100),1000))
        assertEquals(LoopResult.OUTSIDE_DURATION,validateLoop(AbLoopRange(-1,400),1000))
        val tr = MixTrackSnapshot("u","t",false,100,1f,LoopMode.ONE,false,false,abLoop=AbLoopRange(10,400),inPauseSnapshot=true)
        val state = AppPersistenceRepository.PersistedState(mixPresets=listOf(MixPreset(name="p",tracks=listOf(tr))))
        assertEquals(tr,AppPersistenceRepository.fromJson(AppPersistenceRepository.toJson(state)).mixPresets.single().tracks.single())
    }

    @Test fun pcmMonoBalanceSurroundAndSplitFrames() {
        fun buffer(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.nativeOrder())
        val mono = PcmFrames(1,C.ENCODING_PCM_16BIT)
        val data = buffer(2).putShort(16384).array()
        val out = buffer(8)
        mono.process(ByteBuffer.wrap(data,0,1),out,1f,StereoConfig(false,1f))
        assertEquals(0,out.position())
        mono.process(ByteBuffer.wrap(data,1,1),out,1f,StereoConfig(false,1f))
        assertEquals(0,out.getShort(0).toInt())
        assertEquals(16384,out.getShort(2).toInt())
        mono.process(ByteBuffer.wrap(data,0,1),out,1f,StereoConfig(false,0f))
        mono.clear()
        assertEquals(0,mono.outputBytes(1))
        val surround = PcmFrames(6,C.ENCODING_PCM_FLOAT)
        val frame = buffer(24)
        repeat(6) { frame.putFloat(if (it < 3) 1f else 0f) }
        frame.flip()
        val mixed = buffer(24)
        surround.process(frame,mixed,1f,StereoConfig(true,0f))
        repeat(6) { assertEquals(0.5f,mixed.getFloat(it*4),0.00001f) }
    }

    @Test fun sessionSnapshotSkipsPositionTicksAndTracksEveryNotificationInput() = runBlocking {
        val media = LocalMediaItem("u", "u", "track")
        val track = TrackState("p", true, "primary", media)
        val video = VideoTrackState(media = media.copy(title = "video", kind = MediaKind.VIDEO))
        val state = MixerUiState(primaryTrack = track, videoTrack = video, activeTrackCount = 2)
        val changes = listOf(
            state.copy(activeTrackCount = 3), state.copy(audibleAudioCount = 1), state.copy(anyMediaPlaying = true),
            state.copy(primaryTrack = track.copy(playWhenReady = true)),
            state.copy(primaryTrack = track.copy(media = media.copy(title = "next"))),
            state.copy(primaryTrack = track.copy(isBuffering = true)),
            state.copy(primaryTrack = track.copy(errorMessage = "failed")),
            state.copy(videoTrack = video.copy(isBuffering = true)),
            state.copy(videoTrack = video.copy(isAudible = true)),
            state.copy(videoTrack = video.copy(errorMessage = "failed"))
        )
        changes.forEach { assertNotEquals(state.sessionSnapshot(), it.sessionSnapshot()) }
        val ticks = (0L..10L).map { i ->
            state.copy(primaryTrack = track.copy(positionMs = i * 250), videoTrack = video.copy(positionMs = i * 250),
                sleepTimerRemainingMs = 10000 - i * 250)
        }
        val snapshots = (ticks + changes.first()).asFlow().map { it.sessionSnapshot() }.distinctUntilChanged().toList()
        assertEquals(listOf(state.sessionSnapshot(), changes.first().sessionSnapshot()), snapshots)
    }

    @Test fun coldSessionStartsMaskedWithoutLoadingThenUsesPublishedSettings() = runBlocking {
        val dir = temp.newFolder()
        val saved = AppPersistenceRepository(dir).update {
            it.copy(settings = it.settings.copy(privacyMaskNotification = false,
                privacyMaskTitle = "private", keepVideoAudioInBackground = false))
        }
        val repo = AppPersistenceRepository(dir)
        assertNull(repo.loadedSettings)
        assertTrue(repo.privacyMask.value.enabled)
        assertNull(repo.loadedSettings)
        repo.awaitLoaded()
        assertEquals(saved.settings, repo.loadedSettings)
        assertEquals(AppPersistenceRepository.PrivacyMask(false, "private"), repo.privacyMask.value)
    }

    @Test fun retryClearsErrorsBeforeRestartAndPrepare() {
        fun actions(state: Int, error: Boolean) = buildList {
            retryPlayback(state, error, { add("clear") }, { add("restart") }, { add("prepare") })
        }
        assertEquals(listOf("clear", "prepare"), actions(Player.STATE_IDLE, false))
        assertEquals(listOf("clear", "prepare"), actions(Player.STATE_READY, true))
        assertEquals(listOf("clear", "restart"), actions(Player.STATE_ENDED, false))
        assertEquals(listOf("clear", "restart", "prepare"), actions(Player.STATE_ENDED, true))
        assertTrue(actions(Player.STATE_BUFFERING, false).isEmpty())
        assertTrue(actions(Player.STATE_READY, false).isEmpty())
    }

    @Test fun activePlaybackNotificationSanitizesDeleteIntentAndOngoingFlag() {
        var cleared = false
        var updatedFlags = Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_ONLY_ALERT_ONCE
        sanitizeMediaNotification(
            playWhenReady = true,
            flags = updatedFlags,
            clearDeleteIntent = { cleared = true },
            setFlags = { updatedFlags = it }
        )
        assertTrue(cleared)
        assertTrue((updatedFlags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertTrue((updatedFlags and Notification.FLAG_FOREGROUND_SERVICE) != 0)

        var pausedCleared = false
        var pausedFlags = Notification.FLAG_ONLY_ALERT_ONCE
        sanitizeMediaNotification(
            playWhenReady = false,
            flags = pausedFlags,
            clearDeleteIntent = { pausedCleared = true },
            setFlags = { pausedFlags = it }
        )
        assertFalse(pausedCleared)
        assertEquals(Notification.FLAG_ONLY_ALERT_ONCE, pausedFlags)
    }

    @Test fun preparePlaybackTitleRespectsPrivacyMaskAndStopPausesWithoutRelease() {
        assertEquals("AnMusic", resolvePreparePlaybackTitle(AppPersistenceRepository.PrivacyMask(false, "Hidden")))
        assertEquals("专注白噪音", resolvePreparePlaybackTitle(AppPersistenceRepository.PrivacyMask(true, "   ")))
        assertEquals("夜听雨声", resolvePreparePlaybackTitle(AppPersistenceRepository.PrivacyMask(true, "  夜听雨声  ")))

        val steps = mutableListOf<String>()
        handleSessionStop(
            pauseAll = { steps += "pauseAll" },
            detachSession = { steps += "detachSession" },
            stopService = { steps += "stopService" }
        )
        assertEquals(listOf("pauseAll", "detachSession", "stopService"), steps)
    }

    @Test fun transientFocusResumePreservesManualSpeakerOverridesUntilRouteChanges() {
        val guard = PlaybackGuardState()
        val speakerDevices = setOf(10)
        guard.observe(OutputRoute.SPEAKER, SpeakerGuardMode.AUTO_MUTE, emptySet(), speakerDevices)
        val initialGate = AudioOutputGuard.gate(
            OutputRoute.SPEAKER, SpeakerGuardMode.AUTO_MUTE, SpeakerRequest(1, setOf("A", "B"))
        )
        guard.start(initialGate, manuallyMuted = emptySet())
        assertTrue(guard.isAutoMuted("A"))
        assertTrue(guard.isAutoMuted("B"))

        // User explicitly unmutes track A on speaker while track B stays auto-muted.
        assertFalse(guard.toggleMute("A", manuallyMuted = false))
        assertFalse(guard.isAutoMuted("A"))
        assertTrue(guard.isAutoMuted("B"))

        // Transient interruption ends on the same speaker route/devices -> preserve A's override.
        guard.observe(OutputRoute.SPEAKER, SpeakerGuardMode.AUTO_MUTE, setOf("A"), speakerDevices)
        val checkedSameRoute = guard.checkedOverrides(listOf("A", "B"))
        assertEquals(setOf("A"), checkedSameRoute)
        val resumeOutcome = guard.start(
            AudioOutputGuard.gate(OutputRoute.SPEAKER, SpeakerGuardMode.AUTO_MUTE, SpeakerRequest(2, setOf("A", "B"))),
            manuallyMuted = emptySet(),
            alreadyChecked = checkedSameRoute
        )
        assertEquals(PlaybackGate.AllowedAutoMuted(emptySet()), resumeOutcome)
        assertFalse(guard.isAutoMuted("A"))
        assertTrue(guard.isAutoMuted("B"))

        // Output device set changes -> manual overrides must clear and track A is re-auto-muted.
        guard.observe(OutputRoute.SPEAKER, SpeakerGuardMode.AUTO_MUTE, setOf("A"), setOf(20))
        assertTrue(guard.checkedOverrides(listOf("A", "B")).isEmpty())
        guard.start(
            AudioOutputGuard.gate(OutputRoute.SPEAKER, SpeakerGuardMode.AUTO_MUTE, SpeakerRequest(3, setOf("A"))),
            manuallyMuted = emptySet(),
            alreadyChecked = guard.checkedOverrides(listOf("A"))
        )
        assertTrue(guard.isAutoMuted("A"))
    }

    @Test fun primaryTrackUndoOnlyRestoresWhenEmptyAndGenerationMatches() {
        assertTrue(canRestorePrimaryTrack(hasPrimary = false, mementoGeneration = 5L, currentGeneration = 5L))
        assertTrue(canRestorePrimaryTrack(hasPrimary = false, mementoGeneration = null, currentGeneration = 5L))
        // Replacing primary track (hasPrimary = true) or advancing generation (new play / preset / release) invalidates undo.
        assertFalse(canRestorePrimaryTrack(hasPrimary = true, mementoGeneration = 5L, currentGeneration = 5L))
        assertFalse(canRestorePrimaryTrack(hasPrimary = false, mementoGeneration = 5L, currentGeneration = 6L))
        assertFalse(canRestorePrimaryTrack(hasPrimary = true, mementoGeneration = 5L, currentGeneration = 6L))
    }
}
