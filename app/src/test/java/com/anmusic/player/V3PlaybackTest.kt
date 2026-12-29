package com.anmusic.player

import com.anmusic.player.audio.*
import com.anmusic.player.audio.PlaybackGuardState.Change
import com.anmusic.player.model.*
import com.anmusic.player.viewmodel.libraryPlaybackOf
import org.junit.Assert.*
import org.junit.Test

class V3PlaybackTest {
    private val speaker = OutputRoute.SPEAKER
    private val headset = OutputRoute.PRIVATE_HEADSET
    private val auto = SpeakerGuardMode.AUTO_MUTE
    private val request = SpeakerRequest(1, setOf("main", "overlay", "video"))
    private val manual = setOf("overlay")
    private val guard = PlaybackGuardState()
    private val video = VideoPlayback()
    private val videos = listOf("a", "b", "c").map { LocalMediaItem(it, it, it, kind = MediaKind.VIDEO) }

    @Test fun autoMuteAllowsAllTargetsButReportsOnlyNewGuardMutes() {
        for (route in listOf(speaker, OutputRoute.AMBIGUOUS_EXTERNAL)) {
            val state = PlaybackGuardState()
            val gate = AudioOutputGuard.gate(route, auto, request)
            assertTrue(gate.isAllowed)
            assertEquals(PlaybackGate.AllowedAutoMuted(setOf("main", "video")), state.start(gate, manual))
            assertFalse(state.isAutoMuted("overlay"))
            assertEquals(PlaybackGate.AllowedAutoMuted(emptySet()), state.start(gate, manual))
            assertTrue(state.isAutoMuted("main"))
            assertTrue(state.isAutoMuted("video"))
        }
    }

    @Test fun manualUnmuteSurvivesPollingAndOnlyNextStartMutesAgain() {
        guard.observe(speaker, auto, emptySet())
        val gate = AudioOutputGuard.gate(speaker, auto, request)
        guard.start(gate, manual)
        assertFalse(guard.toggleMute("main", manuallyMuted = false))
        assertFalse(guard.isAutoMuted("main"))
        assertEquals(Change.NONE, guard.observe(speaker, auto, setOf("main", "video")))
        assertFalse(guard.isAutoMuted("main"))
        assertTrue(guard.isAutoMuted("video"))
        assertEquals(PlaybackGate.AllowedAutoMuted(setOf("main")), guard.start(gate, manual))
    }

    @Test fun foregroundRecheckKeepsAnOverrideOnlyForPreviouslyCheckedTargets() {
        val gate = AudioOutputGuard.gate(speaker, auto, request)
        guard.start(gate, manual)
        guard.toggleMute("main", false)
        guard.toggleMute("video", false)
        val result = guard.start(gate, manual, alreadyChecked = setOf("main"))
        assertEquals(PlaybackGate.AllowedAutoMuted(setOf("video")), result)
        assertFalse(guard.isAutoMuted("main"))
        assertTrue(guard.isAutoMuted("video"))
    }

    @Test fun onlyAnExplicitVolumeIncreaseRemovesMute() {
        guard.start(AudioOutputGuard.gate(speaker, auto, request), manual)
        guard.volumeChanged("video", 100, 60, false)
        assertTrue(guard.isAutoMuted("video"))
        assertFalse(guard.volumeChanged("video", 60, 65, false))
        assertFalse(guard.isAutoMuted("video"))
        assertTrue(guard.volumeChanged("overlay", 100, 0, true))
        assertFalse(guard.volumeChanged("overlay", 0, 1, true))
    }

    @Test fun pluggingInClearsOnlyGuardLayerEvenForPausedTracks() {
        guard.observe(speaker, auto, emptySet())
        guard.start(AudioOutputGuard.gate(speaker, auto, request), manual)
        val main = TrackState("main", true, "main", videos.first())
        val overlay = main.copy(trackId = "overlay", isPrimary = false, isMuted = true)
        val waiting = guard.snapshot(main, waiting = true)
        assertTrue(waiting.playWhenReady && waiting.isMuted && waiting.isAutoMutedByGuard)
        assertFalse(guard.snapshot(overlay, waiting = false).isAutoMutedByGuard)
        assertEquals(Change.REFRESH_GAIN, guard.observe(headset, auto, emptySet()))
        assertTrue(request.trackIds.none(guard::isAutoMuted))
        assertFalse(guard.snapshot(main, waiting = false).isMuted)
        assertTrue(guard.snapshot(overlay, waiting = false).isMuted)
        assertEquals(Change.NONE, guard.observe(headset, auto, request.trackIds))
    }

    @Test fun disconnectPausesPlayingAndPendingTargetsWithoutConvertingToMute() {
        for (mode in listOf(auto, SpeakerGuardMode.HEADPHONES_ONLY)) {
            for (route in listOf(speaker, OutputRoute.AMBIGUOUS_EXTERNAL)) {
                guard.observe(headset, mode, request.trackIds)
                assertEquals(Change.PAUSE, guard.observe(route, mode, request.trackIds))
                assertTrue(request.trackIds.none(guard::isAutoMuted))
                val next = AudioOutputGuard.gate(route, mode, request)
                if (mode == auto) assertTrue(next is PlaybackGate.AllowedAutoMuted)
                else assertEquals(PlaybackGate.BlockedHeadphonesOnly, next)
            }
        }
    }

    @Test fun unplugWithNothingAudibleOrGuardOffDoesNotInterrupt() {
        guard.observe(headset, auto, emptySet())
        assertEquals(Change.NONE, guard.observe(speaker, auto, emptySet()))
        guard.observe(headset, SpeakerGuardMode.OFF, request.trackIds)
        assertEquals(Change.NONE, guard.observe(speaker, SpeakerGuardMode.OFF, request.trackIds))
        assertEquals(PlaybackGate.Allowed, AudioOutputGuard.gate(speaker, SpeakerGuardMode.OFF, request))
        assertEquals(PlaybackGate.Allowed, AudioOutputGuard.gate(headset, SpeakerGuardMode.HEADPHONES_ONLY, request))
        assertFalse(PlaybackGate.FocusDenied.isAllowed)
        assertFalse(PlaybackGate.ForegroundUnavailable.isAllowed)
    }

    @Test fun queueRetainsFilteredOrderWrapsAndFallsBackToClickedItem() {
        val mixed = listOf(videos[2], LocalMediaItem("x", "x", "audio"), videos[0], videos[2], videos[1])
        video.open(videos[0], mixed)
        assertEquals(listOf(videos[2], videos[0], videos[1]), video.queue)
        assertEquals(1, video.index)
        assertEquals(videos[1], video.move(1))
        assertEquals(videos[2], video.move(1))
        assertEquals(videos[1], video.move(-1))
        video.open(videos[0], videos.drop(1))
        assertEquals(listOf(videos[0]), video.queue)
        assertEquals(0, video.index)
    }

    @Test fun stopIsPerItemOneRepeatsAndListAdvancesThenWraps() {
        video.open(videos[1], videos)
        assertEquals(LoopMode.NONE, video.loopMode)
        assertNull(video.completed())
        video.cycleLoop()
        assertEquals(LoopMode.ONE, video.loopMode)
        assertEquals(videos[1], video.completed())
        video.cycleLoop()
        assertEquals(LoopMode.LIST, video.loopMode)
        assertEquals(videos[2], video.completed())
        assertEquals(videos[0], video.completed())
        video.cycleLoop()
        assertNull(video.completed())
    }

    @Test fun holdTemporarilyOverridesBaseAndReleaseOrSwitchRestoresIt() {
        video.open(videos[0], videos)
        video.setSpeed(1.25f)
        video.setTemporarySpeed(2f)
        assertEquals(2f, video.speed)
        assertEquals(1.25f, video.baseSpeed)
        video.setTemporarySpeed(null)
        assertEquals(1.25f, video.speed)
        video.setTemporarySpeed(2f)
        video.setSpeed(1.5f)
        assertEquals(2f, video.speed)
        video.move(1)
        assertEquals(1.5f, video.speed)
        video.setTemporarySpeed(2f)
        video.open(videos[2], videos)
        assertEquals(1.5f, video.speed)
        video.cycleLoop()
        video.cycleLoop()
        video.setTemporarySpeed(2f)
        video.completed()
        assertEquals(1.5f, video.speed)
    }

    @Test fun videoOnlyCountsInNotificationButNeverInMixerBadge() {
        val movie = videos.first().copy(videoWidth = 1920, videoHeight = 1080, videoRotation = 90)
        val mixer = MixerUiState(videoTrack = VideoTrackState(media = movie, isPlaying = true), activeTrackCount = 1)
        val playback = libraryPlaybackOf(mixer)
        assertEquals(1, playback.activeTrackCount)
        assertEquals(0, playback.audioTrackCount)
        assertEquals(setOf(movie.uri), playback.playingUris)
        assertEquals(1080, mixer.videoTrack.videoWidth)
        val mixed = mixer.copy(overlayTracks = listOf(TrackState("overlay", false, "音轨", movie)), activeTrackCount = 2)
        assertEquals(1, libraryPlaybackOf(mixed).audioTrackCount)
        assertEquals(2, libraryPlaybackOf(mixed).activeTrackCount)
    }
}
