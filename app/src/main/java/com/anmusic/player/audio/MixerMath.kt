package com.anmusic.player.audio

import kotlin.math.abs
import kotlin.math.tanh

/**
 * Pure, JVM-testable math & state rules for AnMusic's multi-track mixer.
 */
object MixerMath {

    const val MIN_VOLUME_PERCENT = 0
    const val MAX_VOLUME_PERCENT = 200
    const val MIN_SPEED = 0.25f
    const val MAX_SPEED = 3.0f
    const val SEEK_DELTA_MS = 15_000L
    const val HIGH_TRACK_WARNING_THRESHOLD = 6
    const val MAX_OVERLAY_TRACKS = 8

    fun remainingOverlaySlots(overlayCount: Int): Int =
        (MAX_OVERLAY_TRACKS - overlayCount).coerceIn(0, MAX_OVERLAY_TRACKS)
    const val SLEEP_FADE_DURATION_MS = 15_000L

    /**
     * Computes effective linear gain in [0.0, 2.0] for an audio track,
     * factoring in per-track Mute, global Solo state, external ducking, and sleep fade-out.
     */
    fun computeEffectiveGain(
        volumePercent: Int,
        isMuted: Boolean,
        isSolo: Boolean,
        anyTrackSoloed: Boolean,
        duckMultiplier: Float = 1.0f,
        sleepFadeMultiplier: Float = 1.0f
    ): Float {
        if (isMuted) return 0f
        if (anyTrackSoloed && !isSolo) return 0f
        val clampedVol = volumePercent.coerceIn(MIN_VOLUME_PERCENT, MAX_VOLUME_PERCENT)
        val clampedDuck = duckMultiplier.coerceIn(0f, 1f)
        val clampedFade = sleepFadeMultiplier.coerceIn(0f, 1f)
        return (clampedVol / 100f) * clampedDuck * clampedFade
    }

    /**
     * Applies linear gain up to 2.0x with smooth tanh soft-limiting above 0.85
     * so 101%–200% boost stays clean without harsh digital clipping.
     */
    fun applyGainWithSoftLimit(normalizedSample: Float, gain: Float): Float {
        val amplified = normalizedSample * gain
        if (gain <= 1.0f) return amplified.coerceIn(-1f, 1f)
        val absVal = abs(amplified)
        if (absVal <= 0.85f) return amplified
        val sign = if (amplified >= 0f) 1f else -1f
        val excess = absVal - 0.85f
        val limited = (sign * (0.85f + 0.15f * tanh((excess / 0.15f).toDouble()).toFloat())).coerceIn(-1f, 1f)
        // Smoothly introduce soft-limiting above unity so crossing 100% never causes a sharp peak jump.
        val blend = ((gain - 1.0f) / 0.15f).coerceIn(0f, 1f)
        val linearClamped = amplified.coerceIn(-1f, 1f)
        return (linearClamped * (1f - blend) + limited * blend).coerceIn(-1f, 1f)
    }

    /**
     * Processes one stereo frame with optional Mono downmix (for side-sleeping single earbud),
     * L/R balance (-1.0 full left .. 0.0 center .. +1.0 full right), and soft-limited gain.
     */
    fun processStereoFrame(
        left: Float,
        right: Float,
        gain: Float,
        monoDownmix: Boolean,
        balance: Float
    ): Pair<Float, Float> {
        val b = balance.coerceIn(-1f, 1f)
        val baseL = if (monoDownmix) (left + right) * 0.5f else left
        val baseR = if (monoDownmix) (left + right) * 0.5f else right
        val leftBal = if (b > 0f) 1f - b else 1f
        val rightBal = if (b < 0f) 1f + b else 1f
        val outL = applyGainWithSoftLimit(baseL * leftBal, gain)
        val outR = applyGainWithSoftLimit(baseR * rightBal, gain)
        return outL to outR
    }

    fun computeSleepFadeFactor(remainingMs: Long?): Float {
        if (remainingMs == null) return 1.0f
        if (remainingMs <= 0L) return 0.0f
        if (remainingMs >= SLEEP_FADE_DURATION_MS) return 1.0f
        return (remainingMs.toFloat() / SLEEP_FADE_DURATION_MS.toFloat()).coerceIn(0f, 1f)
    }

    fun capturePlayingSnapshot(playingStates: Map<String, Boolean>): Set<String> {
        return playingStates.filterValues { it }.keys
    }

    fun resolveResumeTargets(
        currentTrackIds: Collection<String>,
        savedSnapshot: Set<String>?
    ): Set<String> {
        return savedSnapshot?.intersect(currentTrackIds.toSet()) ?: currentTrackIds.toSet()
    }

    data class SoloTransition(
        val tracksToPause: Set<String>,
        val tracksToResume: Set<String>,
        val nextSoloPausedIds: Set<String>,
        val moveToGlobalPauseSnapshot: Set<String> = emptySet()
    )

    /**
     * Resolves which audio tracks should be paused or resumed when Solo is toggled on a track.
     * Non-solo tracks are paused (never merely muted to 0%) and remembered so un-soloing restores
     * only the tracks that were actually playing prior to Solo.
     */
    fun resolveSoloTransition(
        toggledTrackId: String,
        nowSolo: Boolean,
        allAudioTrackIds: Set<String>,
        soloTrackIds: Set<String>,
        playingTrackIds: Set<String>,
        currentSoloPausedIds: Set<String>,
        globalPaused: Boolean = false
    ): SoloTransition {
        val validSoloPaused = currentSoloPausedIds.intersect(allAudioTrackIds)
        val audioPlaying = playingTrackIds.intersect(allAudioTrackIds)

        return if (nowSolo) {
            val toPause = audioPlaying.filter { it !in soloTrackIds }.toSet()
            val nextSoloPaused = (validSoloPaused + toPause) - toggledTrackId
            if (globalPaused && audioPlaying.isEmpty()) {
                val moveToGlobal = if (toggledTrackId in validSoloPaused) setOf(toggledTrackId) else emptySet()
                SoloTransition(
                    tracksToPause = emptySet(),
                    tracksToResume = emptySet(),
                    nextSoloPausedIds = nextSoloPaused,
                    moveToGlobalPauseSnapshot = moveToGlobal
                )
            } else {
                val shouldResumeToggled = toggledTrackId in validSoloPaused ||
                    (toggledTrackId !in audioPlaying && toPause.isNotEmpty())
                SoloTransition(
                    tracksToPause = toPause,
                    tracksToResume = if (shouldResumeToggled) setOf(toggledTrackId) else emptySet(),
                    nextSoloPausedIds = nextSoloPaused
                )
            }
        } else if (soloTrackIds.isNotEmpty()) {
            val toPause = if (toggledTrackId in audioPlaying) setOf(toggledTrackId) else emptySet()
            SoloTransition(
                tracksToPause = toPause,
                tracksToResume = emptySet(),
                nextSoloPausedIds = validSoloPaused + toPause
            )
        } else if (audioPlaying.isNotEmpty()) {
            SoloTransition(
                tracksToPause = emptySet(),
                tracksToResume = validSoloPaused - audioPlaying,
                nextSoloPausedIds = emptySet()
            )
        } else {
            SoloTransition(
                tracksToPause = emptySet(),
                tracksToResume = emptySet(),
                nextSoloPausedIds = emptySet(),
                moveToGlobalPauseSnapshot = validSoloPaused
            )
        }
    }

    fun normalizeResumePosition(positionMs: Long, durationMs: Long): Long? {
        if (durationMs < 15_000L) return null
        if (positionMs < 2_000L || positionMs >= durationMs - 3_000L) return 0L
        return positionMs.coerceIn(0L, durationMs)
    }
}
