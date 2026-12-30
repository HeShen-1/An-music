package com.anmusic.player

import com.anmusic.player.audio.MixerMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixerLogicTest {

    @Test
    fun effectiveGain_respectsMuteSoloBoostAndDucking() {
        // Normal 100%
        assertEquals(
            1.0f,
            MixerMath.computeEffectiveGain(100, isMuted = false, isSolo = false, anyTrackSoloed = false),
            0.0001f
        )
        // Boosted 180%
        assertEquals(
            1.8f,
            MixerMath.computeEffectiveGain(180, isMuted = false, isSolo = false, anyTrackSoloed = false),
            0.0001f
        )
        // Clamped above 200%
        assertEquals(
            2.0f,
            MixerMath.computeEffectiveGain(250, isMuted = false, isSolo = false, anyTrackSoloed = false),
            0.0001f
        )
        // Muted track always 0 even if soloed
        assertEquals(
            0f,
            MixerMath.computeEffectiveGain(150, isMuted = true, isSolo = true, anyTrackSoloed = true),
            0.0001f
        )
        // Non-soloed track silenced when another track is soloed
        assertEquals(
            0f,
            MixerMath.computeEffectiveGain(100, isMuted = false, isSolo = false, anyTrackSoloed = true),
            0.0001f
        )
        // Soloed track plays with ducking applied
        assertEquals(
            0.4f,
            MixerMath.computeEffectiveGain(160, isMuted = false, isSolo = true, anyTrackSoloed = true, duckMultiplier = 0.25f),
            0.0001f
        )
    }

    @Test
    fun softLimiter_preservesLowSignalsAndPreventsClippingAboveUnity() {
        // Low amplitude sample boosted cleanly without distortion
        assertEquals(0.4f, MixerMath.applyGainWithSoftLimit(0.2f, 2.0f), 0.0001f)
        // High amplitude sample at 200% gain smoothly compressed strictly within [-1.0, 1.0]
        val loudPos = MixerMath.applyGainWithSoftLimit(0.95f, 2.0f)
        assertTrue("Expected positive boosted sample > 0.85 and <= 1.0, got $loudPos", loudPos > 0.85f && loudPos <= 1.0f)

        val loudNeg = MixerMath.applyGainWithSoftLimit(-0.95f, 2.0f)
        assertTrue("Expected negative boosted sample < -0.85 and >= -1.0, got $loudNeg", loudNeg < -0.85f && loudNeg >= -1.0f)
    }

    @Test
    fun globalPauseSnapshot_restoresOnlyPreviouslyPlayingTracks() {
        val snapshot = MixerMath.capturePlayingSnapshot(
            mapOf("primary" to true, "overlay_1" to false, "overlay_2" to true, "video" to true)
        )
        assertEquals(setOf("primary", "overlay_2", "video"), snapshot)

        // If overlay_2 was removed while paused, restore only surviving previously playing tracks
        val targets = MixerMath.resolveResumeTargets(
            currentTrackIds = listOf("primary", "overlay_1", "video"),
            savedSnapshot = snapshot
        )
        assertEquals(setOf("primary", "video"), targets)

        assertEquals(emptySet<String>(), MixerMath.resolveResumeTargets(listOf("paused"), emptySet()))
        assertEquals(emptySet<String>(), MixerMath.resolveResumeTargets(listOf("paused"), setOf("removed")))

        // If no snapshot exists, resume all current tracks
        val fallback = MixerMath.resolveResumeTargets(
            currentTrackIds = listOf("primary", "overlay_1"),
            savedSnapshot = null
        )
        assertEquals(setOf("primary", "overlay_1"), fallback)
    }

    @Test
    fun soloTransition_pausesOtherPlayingTracksAndRestoresOnlySoloPausedOnUnsolo() {
        val all = setOf("primary", "overlay_1", "overlay_2")

        // primary & overlay_1 are playing; overlay_2 was already paused
        val enableSolo = MixerMath.resolveSoloTransition(
            toggledTrackId = "primary",
            nowSolo = true,
            allAudioTrackIds = all,
            soloTrackIds = setOf("primary"),
            playingTrackIds = setOf("primary", "overlay_1"),
            currentSoloPausedIds = emptySet()
        )
        assertEquals(setOf("overlay_1"), enableSolo.tracksToPause)
        assertEquals(emptySet<String>(), enableSolo.tracksToResume)
        assertEquals(setOf("overlay_1"), enableSolo.nextSoloPausedIds)

        // Enabling Solo on a second track resumes that solo-paused track
        val multiSolo = MixerMath.resolveSoloTransition(
            toggledTrackId = "overlay_1",
            nowSolo = true,
            allAudioTrackIds = all,
            soloTrackIds = setOf("primary", "overlay_1"),
            playingTrackIds = setOf("primary"),
            currentSoloPausedIds = enableSolo.nextSoloPausedIds
        )
        assertEquals(emptySet<String>(), multiSolo.tracksToPause)
        assertEquals(setOf("overlay_1"), multiSolo.tracksToResume)
        assertEquals(emptySet<String>(), multiSolo.nextSoloPausedIds)

        // Turning Solo off on overlay_1 while primary is still soloed pauses overlay_1 again
        val removeOneSolo = MixerMath.resolveSoloTransition(
            toggledTrackId = "overlay_1",
            nowSolo = false,
            allAudioTrackIds = all,
            soloTrackIds = setOf("primary"),
            playingTrackIds = setOf("primary", "overlay_1"),
            currentSoloPausedIds = emptySet()
        )
        assertEquals(setOf("overlay_1"), removeOneSolo.tracksToPause)
        assertEquals(emptySet<String>(), removeOneSolo.tracksToResume)
        assertEquals(setOf("overlay_1"), removeOneSolo.nextSoloPausedIds)

        // Turning off the last Solo resumes overlay_1, leaving pre-paused overlay_2 paused
        val disableLastSolo = MixerMath.resolveSoloTransition(
            toggledTrackId = "primary",
            nowSolo = false,
            allAudioTrackIds = all,
            soloTrackIds = emptySet(),
            playingTrackIds = setOf("primary"),
            currentSoloPausedIds = removeOneSolo.nextSoloPausedIds
        )
        assertEquals(emptySet<String>(), disableLastSolo.tracksToPause)
        assertEquals(setOf("overlay_1"), disableLastSolo.tracksToResume)
        assertEquals(emptySet<String>(), disableLastSolo.nextSoloPausedIds)

        // Turning off Solo while globally paused does not auto-resume; moves tracks into global pause snapshot
        val disableWhilePaused = MixerMath.resolveSoloTransition(
            toggledTrackId = "primary",
            nowSolo = false,
            allAudioTrackIds = all,
            soloTrackIds = emptySet(),
            playingTrackIds = emptySet(),
            currentSoloPausedIds = setOf("overlay_1")
        )
        assertEquals(emptySet<String>(), disableWhilePaused.tracksToResume)
        assertEquals(setOf("overlay_1"), disableWhilePaused.moveToGlobalPauseSnapshot)

        // Adding another Solo track while globally paused must NOT auto-start playback
        val addSoloWhilePaused = MixerMath.resolveSoloTransition(
            toggledTrackId = "overlay_1",
            nowSolo = true,
            allAudioTrackIds = all,
            soloTrackIds = setOf("primary", "overlay_1"),
            playingTrackIds = emptySet(),
            currentSoloPausedIds = setOf("overlay_1"),
            globalPaused = true
        )
        assertEquals(emptySet<String>(), addSoloWhilePaused.tracksToResume)
        assertEquals(emptySet<String>(), addSoloWhilePaused.nextSoloPausedIds)
        assertEquals(setOf("overlay_1"), addSoloWhilePaused.moveToGlobalPauseSnapshot)
    }

    @Test
    fun resumePosition_skipsVeryShortClipsAndResetsNearStartOrEnd() {
        assertNull(MixerMath.normalizeResumePosition(5_000L, 10_000L))
        assertEquals(0L, MixerMath.normalizeResumePosition(1_500L, 60_000L))
        assertEquals(0L, MixerMath.normalizeResumePosition(58_000L, 60_000L))
        assertEquals(32_000L, MixerMath.normalizeResumePosition(32_000L, 60_000L))
    }
}
