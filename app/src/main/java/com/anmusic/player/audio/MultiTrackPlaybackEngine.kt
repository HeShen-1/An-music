package com.anmusic.player.audio

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.anmusic.player.data.AppPersistenceRepository
import com.anmusic.player.model.AbLoopRange
import com.anmusic.player.model.ExternalAudioFocusPolicy
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.LoopMode
import com.anmusic.player.model.MediaStat
import com.anmusic.player.model.MixPreset
import com.anmusic.player.model.MixTrackSnapshot
import com.anmusic.player.model.MixerUiState
import com.anmusic.player.model.VideoTrackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Core multi-track audio + independent video playback engine.
 * Supports:
 * - Primary + N Overlays + Dedicated Video simultaneous mixing
 * - 0%..200% gain, global Mono downmix & L/R stereo balance
 * - Per-track A-B loop & bookmarks
 * - Sleep timer with 15-second smooth fade-out
 * - 30-second effective listening stats tracking
 * - Local MediaStore / SAF + WebDAV (302 redirect & Basic Auth) streaming
 */
@UnstableApi
class MultiTrackPlaybackEngine(
    private val context: Context,
    private val persistence: AppPersistenceRepository
) {
    data class RemovedOverlayMemento(
        val media: LocalMediaItem,
        val queue: List<LocalMediaItem>,
        val queueIndex: Int,
        val positionMs: Long,
        val volumePercent: Int,
        val speed: Float,
        val loopMode: LoopMode,
        val isMuted: Boolean,
        val isSolo: Boolean,
        val wasPlaying: Boolean,
        val label: String,
        val abLoop: AbLoopRange?,
        val inPauseSnapshot: Boolean
    )

    data class PresetRestoreResult(
        val restoredCount: Int,
        val missingCount: Int,
        val gate: PlaybackGate = PlaybackGate.Allowed
    )

    data class OverlayStart(val trackId: String, val gate: PlaybackGate)

    private val ledger = ListeningLedger()
    private var videoForegroundOrPipEligible = true
    private var nextRequestId = 0L
    private val gateState = MutableStateFlow<PlaybackGate>(PlaybackGate.Allowed)
    val playbackGate = gateState.asStateFlow()
    private data class Target(val channel: TrackChannel, val serial: Long)
    private var pendingConfirmation = emptySet<Target>()
    private var confirmedRoute: RouteSelection? = null
    private var requestedRoute: RouteSelection? = null
    private val awaitingService = mutableMapOf<String, Target>()
    private var serviceRequested = false
    private val routeManager = context.getSystemService(android.media.AudioManager::class.java)
    private val routeCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>) = checkActiveRoute()
        override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>) = checkActiveRoute()
    }

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val dataSourceFactory = WebDavAwareDataSourceFactory(context, persistence::sourceForAccess) {
        persistence.load().webDavSources
    }

    private var primaryChannel: TrackChannel? = null
    private val overlayChannels = mutableListOf<TrackChannel>()
    private var videoChannel: TrackChannel? = null
    private var overlayCounter = 0

    private var duckMultiplier: Float = 1.0f
    private var sleepFadeMultiplier: Float = 1.0f
    private var sleepTimerDeadlineElapsedMs: Long? = null
    private var globalMonoDownmix: Boolean = false
    private var globalStereoBalance: Float = 0.0f

    private var globalPauseSnapshot: Set<String>? = null
    private val soloPausedIds = mutableSetOf<String>()
    private val waiting = mutableSetOf<String>()
    private var released = false
    private var replacingScene = false
    private var defaultVideoBackground = persistence.load().settings.keepVideoAudioInBackground
    private var videoBackgroundAudioEnabled = defaultVideoBackground

    val mediaStats: StateFlow<Map<String, MediaStat>> = persistence.mediaStats

    private val _uiState = MutableStateFlow(
        MixerUiState(
            videoTrack = VideoTrackState(isBackgroundAudioEnabled = videoBackgroundAudioEnabled)
        )
    )
    val uiState: StateFlow<MixerUiState> = _uiState.asStateFlow()

    private val audioFocusCoordinator = AppAudioFocusCoordinator(
        context = context,
        onPauseAllForInterruption = { transient ->
            val targets = captureAllPlayingIds() + waiting
            confirmedRoute = null
            awaitingService.clear()
            dismissSpeakerRequest()
            if (transient) waiting.addAll(targets)
            else {
                if (targets.isNotEmpty()) globalPauseSnapshot = targets
                waiting.clear()
            }
            pauseSpecificChannels(targets)
            publishState()
        },
        onResumeFromTransientInterruption = {
            if (waiting.isNotEmpty() && !serviceRequested) requestPlayback(waiting.toSet())
        },
        onDuckFactorChanged = { factor ->
            scope.launch {
                duckMultiplier = factor
                reapplyAllEffectiveGains()
            }
        }
    )

    init {
        startMonitoring()
    }

    private fun startMonitoring() {
        audioFocusCoordinator.updatePolicy(persistence.load().settings.audioFocusPolicy)
        audioFocusCoordinator.startMonitoring()
        routeManager.registerAudioDeviceCallback(routeCallback, android.os.Handler(android.os.Looper.getMainLooper()))

        scope.launch {
            var tickCount = 0
            while (isActive) {
                delay(250L)
                val nowElapsed = SystemClock.elapsedRealtime()
                if (_uiState.value.hasPlayIntent) checkActiveRoute()
                if (_uiState.value.hasPlayIntent && android.os.Build.VERSION.SDK_INT < 31) {
                    audioFocusCoordinator.checkCallMode()
                }
                if (audioFocusCoordinator.hasRequest && !_uiState.value.hasPlayIntent) abandonIfIdle()

                // Enforce per-track A-B loops
                allChannels().forEach { it.enforceAbLoopIfNeeded() }

                // Update sleep timer & 15s smooth fade-out
                updateSleepTimer(nowElapsed)

                // Accumulate effective listening stats
                updateLedger()

                val state = _uiState.value
                if (state.anyMediaPlaying || sleepTimerDeadlineElapsedMs != null) {
                    publishState()
                    tickCount++
                    if (tickCount % 20 == 0) {
                        flushListeningStats(positions(captureAllPlayingIds()))
                    }
                }
            }
        }
    }

    fun getVideoExoPlayer(): ExoPlayer? = videoChannel?.player

    fun updateExternalFocusPolicy(policy: ExternalAudioFocusPolicy) {
        val targets = captureAllPlayingIds() + waiting
        audioFocusCoordinator.updatePolicy(policy)
        if (targets.isNotEmpty()) requestPlayback(targets)
    }

    fun updateDefaultVideoBackgroundAudio(enabled: Boolean) {
        defaultVideoBackground = enabled
        if (videoChannel == null) videoBackgroundAudioEnabled = enabled
        publishState()
    }

    fun notifyPrivacySettingsChanged() {
        publishState()
    }

    // ==================== GLOBAL STEREO (MONO + BALANCE) ====================

    fun setGlobalStereoConfig(monoDownmix: Boolean, stereoBalance: Float) {
        globalMonoDownmix = monoDownmix
        globalStereoBalance = stereoBalance.coerceIn(-1.0f, 1.0f)
        allChannels().forEach { it.applyStereoConfig(globalMonoDownmix, globalStereoBalance) }
        publishState()
    }

    // ==================== SLEEP TIMER WITH 15S SMOOTH FADE-OUT ====================

    fun startSleepTimer(minutes: Int): Int {
        ensureEngineActive()
        val safeMin = minutes.coerceIn(1, 360)
        sleepTimerDeadlineElapsedMs = SystemClock.elapsedRealtime() + safeMin * 60_000L
        sleepFadeMultiplier = 1.0f
        reapplyAllEffectiveGains()
        publishState()
        return safeMin
    }

    fun cancelSleepTimer() {
        sleepTimerDeadlineElapsedMs = null
        sleepFadeMultiplier = 1.0f
        reapplyAllEffectiveGains()
        publishState()
    }

    private fun updateSleepTimer(nowElapsed: Long) {
        val deadline = sleepTimerDeadlineElapsedMs ?: return
        val remaining = deadline - nowElapsed
        if (remaining <= 0L) {
            sleepTimerDeadlineElapsedMs = null
            pauseAll()
            sleepFadeMultiplier = 1.0f
            reapplyAllEffectiveGains()
            publishState()
        } else {
            val nextFade = MixerMath.computeSleepFadeFactor(remaining)
            if (kotlin.math.abs(nextFade - sleepFadeMultiplier) > 0.005f) {
                sleepFadeMultiplier = nextFade
                reapplyAllEffectiveGains()
            }
        }
    }

    // ==================== PRIMARY PLAYER ====================

    fun playPrimary(
        media: LocalMediaItem,
        queue: List<LocalMediaItem> = listOf(media),
        startIndex: Int = queue.indexOfFirst { it.uri == media.uri }.coerceAtLeast(0),
        explicitStartPositionMs: Long? = null,
        autoPlay: Boolean = true
    ): PlaybackGate {
        ensureEngineActive()
        val resumePos = explicitStartPositionMs ?: persistence.playbackBookmark(media.uri)
        val normalizedQueue = queue.ifEmpty { listOf(media) }
        val safeIndex = startIndex.coerceIn(0, normalizedQueue.lastIndex)

        val existing = primaryChannel
        if (existing == null) {
            primaryChannel = TrackChannel(
                context = context,
                dataSourceFactory = dataSourceFactory,
                trackId = PRIMARY_TRACK_ID,
                isPrimary = true,
                label = "主播放器",
                audioOnly = true,
                initialMedia = normalizedQueue[safeIndex],
                initialQueue = normalizedQueue,
                initialQueueIndex = safeIndex,
                onRouteChanged = ::checkActiveRoute,
                onStateChanged = ::publishState,
                initialPositionMs = resumePos,
                onCompleted = ::clearResumePosition,
                resumePosition = persistence::playbackBookmark
            ).also { it.applyStereoConfig(globalMonoDownmix, globalStereoBalance) }
        } else {
            persistChannelPosition(existing)
            flushListeningStats()
            existing.loadQueue(normalizedQueue, safeIndex, resumePos)
        }

        if (!autoPlay) waiting.remove(PRIMARY_TRACK_ID)
        val outcome = if (autoPlay) {
            clearSoloIfNonSoloStarted(setOf(PRIMARY_TRACK_ID))
            globalPauseSnapshot = null
            requestPlayback(setOf(PRIMARY_TRACK_ID))
        } else PlaybackGate.Allowed
        reapplyAllEffectiveGains()
        publishState()
        return outcome
    }

    fun primaryNext(): PlaybackGate {
        val channel = primaryChannel ?: return PlaybackGate.Allowed
        return if (channel.queue.size > 1) switchTrackQueueIndex(channel.trackId, (channel.queueIndex + 1) % channel.queue.size) else PlaybackGate.Allowed
    }

    fun primaryPrevious(): PlaybackGate {
        val channel = primaryChannel ?: return PlaybackGate.Allowed
        if (channel.queue.size == 1) { channel.seekTo(0); return PlaybackGate.Allowed }
        return switchTrackQueueIndex(channel.trackId, (channel.queueIndex + channel.queue.size - 1) % channel.queue.size)
    }

    // ==================== OVERLAY AUDIO TRACKS ====================

    fun addOverlayTrack(
        media: LocalMediaItem,
        queue: List<LocalMediaItem> = listOf(media),
        startIndex: Int = queue.indexOfFirst { it.uri == media.uri }.coerceAtLeast(0),
        volumePercent: Int = 100,
        speed: Float = 1.0f,
        loopMode: LoopMode = LoopMode.ONE,
        muted: Boolean = false,
        solo: Boolean = false,
        explicitStartPositionMs: Long? = null,
        autoPlay: Boolean = true
    ): OverlayStart {
        overlayCounter++
        val id = "overlay_${UUID.randomUUID()}"
        ensureEngineActive()
        val resumePos = explicitStartPositionMs ?: persistence.playbackBookmark(media.uri)
        val normalizedQueue = queue.ifEmpty { listOf(media) }
        val safeIndex = startIndex.coerceIn(0, normalizedQueue.lastIndex)

        val channel = TrackChannel(
            context = context,
            dataSourceFactory = dataSourceFactory,
            trackId = id,
            isPrimary = false,
            label = "叠加音轨 $overlayCounter",
            audioOnly = true,
            initialMedia = normalizedQueue[safeIndex],
            initialQueue = normalizedQueue,
            initialQueueIndex = safeIndex,
            onRouteChanged = ::checkActiveRoute,
            onStateChanged = ::publishState,
            initialPositionMs = resumePos,
            onCompleted = ::clearResumePosition,
            resumePosition = persistence::playbackBookmark
        )
        channel.setVolumePercent(volumePercent)
        channel.setSpeed(speed)
        channel.setLoopMode(loopMode)
        channel.setMuted(muted)
        channel.setSolo(solo)
        channel.applyStereoConfig(globalMonoDownmix, globalStereoBalance)

        overlayChannels.add(channel)
        val outcome = if (autoPlay) {
            if (!solo) clearSoloIfNonSoloStarted(setOf(id))
            globalPauseSnapshot = null
            requestPlayback(setOf(id))
        } else PlaybackGate.Allowed
        reapplyAllEffectiveGains()
        publishState()
        return OverlayStart(id, outcome)
    }

    fun removeOverlayTrack(trackId: String): RemovedOverlayMemento? {
        val idx = overlayChannels.indexOfFirst { it.trackId == trackId }
        if (idx < 0) return null
        val inSnapshot = trackId in globalPauseSnapshot.orEmpty()
        globalPauseSnapshot = globalPauseSnapshot?.minus(trackId)
        soloPausedIds.remove(trackId)
        val channel = overlayChannels.removeAt(idx)
        val wasPlaying = channel.wantsPlayback() || trackId in waiting
        waiting.remove(trackId)
        flushListeningStats()
        val snap = channel.snapshot()
        persistChannelPosition(channel)
        channel.release()

        val remainingAudio = audioChannels()
        if (snap.isSolo && remainingAudio.none { it.isSolo } && soloPausedIds.isNotEmpty()) {
            val remainingIds = remainingAudio.map { it.trackId }.toSet()
            val toRestore = soloPausedIds.intersect(remainingIds)
            soloPausedIds.clear()
            if (wasPlaying && toRestore.isNotEmpty()) {
                requestPlayback(toRestore)
            } else if (toRestore.isNotEmpty() && globalPauseSnapshot != null) {
                globalPauseSnapshot = globalPauseSnapshot.orEmpty() + toRestore
            }
        }
        abandonIfIdle()

        reapplyAllEffectiveGains()
        publishState()
        return RemovedOverlayMemento(
            media = snap.media,
            queue = snap.queue,
            queueIndex = snap.queueIndex,
            positionMs = snap.positionMs,
            volumePercent = snap.volumePercent,
            speed = snap.speed,
            loopMode = snap.loopMode,
            isMuted = snap.isMuted,
            isSolo = snap.isSolo,
            wasPlaying = wasPlaying,
            label = snap.label, abLoop = snap.abLoop, inPauseSnapshot = inSnapshot
        )
    }

    fun restoreOverlayTrack(memento: RemovedOverlayMemento): PlaybackGate {
        val id = addOverlayTrack(
            media = memento.media,
            queue = memento.queue,
            startIndex = memento.queueIndex,
            volumePercent = memento.volumePercent,
            speed = memento.speed,
            loopMode = memento.loopMode,
            muted = memento.isMuted,
            solo = memento.isSolo,
            explicitStartPositionMs = memento.positionMs,
            autoPlay = false
        ).trackId
        findAudioChannel(id)?.setAbLoop(memento.abLoop)
        if (memento.inPauseSnapshot) globalPauseSnapshot = globalPauseSnapshot.orEmpty() + id
        publishState()
        return if (memento.wasPlaying) {
            if (!memento.isSolo) clearSoloIfNonSoloStarted(setOf(id))
            requestPlayback(setOf(id))
        } else PlaybackGate.Allowed
    }

    // ==================== PER-TRACK AUDIO CONTROLS & A-B LOOP ====================

    private fun findAudioChannel(trackId: String): TrackChannel? {
        if (primaryChannel?.trackId == trackId) return primaryChannel
        return overlayChannels.firstOrNull { it.trackId == trackId }
    }

    fun toggleTrackPlay(trackId: String): PlaybackGate {
        val channel = findAudioChannel(trackId) ?: return PlaybackGate.Allowed
        val outcome = toggleChannel(channel)
        reapplyAllEffectiveGains()
        publishState()
        return outcome
    }

    fun seekTrack(trackId: String, positionMs: Long) {
        findAudioChannel(trackId)?.seekTo(positionMs)
        publishState()
    }

    fun seekTrackBy(trackId: String, deltaMs: Long) {
        findAudioChannel(trackId)?.seekBy(deltaMs)
        publishState()
    }

    fun setTrackVolume(trackId: String, volumePercent: Int) {
        findAudioChannel(trackId)?.setVolumePercent(volumePercent)
        reapplyAllEffectiveGains()
        publishState()
    }

    fun setTrackSpeed(trackId: String, speed: Float) {
        findAudioChannel(trackId)?.setSpeed(speed)
        publishState()
    }

    fun cycleTrackLoop(trackId: String) {
        val ch = findAudioChannel(trackId) ?: return
        ch.setLoopMode(ch.loopMode.next())
        publishState()
    }

    fun toggleTrackMute(trackId: String) {
        val ch = findAudioChannel(trackId) ?: return
        ch.setMuted(!ch.isMuted)
        reapplyAllEffectiveGains()
        publishState()
    }

    fun toggleTrackSolo(trackId: String): PlaybackGate {
        val ch = findAudioChannel(trackId) ?: return PlaybackGate.Allowed
        val audio = audioChannels()
        val audioIds = audio.map { it.trackId }.toSet()
        val playingAudioIds = audio.filter { it.wantsPlayback() || it.trackId in waiting }.map { it.trackId }.toSet()

        val nowSolo = !ch.isSolo
        ch.setSolo(nowSolo)
        val soloIds = audio.filter { it.isSolo }.map { it.trackId }.toSet()
        val transition = MixerMath.resolveSoloTransition(
            toggledTrackId = trackId,
            nowSolo = nowSolo,
            allAudioTrackIds = audioIds,
            soloTrackIds = soloIds,
            playingTrackIds = playingAudioIds,
            currentSoloPausedIds = soloPausedIds
        )

        soloPausedIds.clear()
        soloPausedIds.addAll(transition.nextSoloPausedIds)

        if (transition.tracksToPause.isNotEmpty()) {
            waiting.removeAll(transition.tracksToPause)
            awaitingService.keys.removeAll(transition.tracksToPause)
            pauseSpecificChannels(transition.tracksToPause)
            persistPositions(transition.tracksToPause)
            flushListeningStats()
        }
        if (transition.moveToGlobalPauseSnapshot.isNotEmpty() && globalPauseSnapshot != null) {
            globalPauseSnapshot = globalPauseSnapshot.orEmpty() + transition.moveToGlobalPauseSnapshot
        }

        val outcome = if (transition.tracksToResume.isNotEmpty()) {
            globalPauseSnapshot = null
            requestPlayback(transition.tracksToResume)
        } else {
            abandonIfIdle()
            PlaybackGate.Allowed
        }
        reapplyAllEffectiveGains()
        publishState()
        return outcome
    }

    fun setTrackAbStart(trackId: String, startMs: Long): LoopResult {
        val ch = findAudioChannel(trackId) ?: return LoopResult.TRACK_MISSING
        return ch.setAbLoop(AbLoopRange(startMs, ch.abLoop?.endMs))
    }

    fun setTrackAbEnd(trackId: String, endMs: Long): LoopResult {
        val ch = findAudioChannel(trackId) ?: return LoopResult.TRACK_MISSING
        val start = ch.abLoop?.startMs ?: return LoopResult.START_REQUIRED
        return ch.setAbLoop(AbLoopRange(start, endMs))
    }

    fun jumpToBookmark(trackId: String, positionMs: Long): PlaybackGate {
        seekTrack(trackId, positionMs)
        clearSoloIfNonSoloStarted(setOf(trackId))
        return requestPlayback(setOf(trackId))
    }

    fun clearTrackAbLoop(trackId: String) {
        findAudioChannel(trackId)?.setAbLoop(null)
        publishState()
    }

    fun switchTrackMedia(trackId: String, media: LocalMediaItem, queue: List<LocalMediaItem>): PlaybackGate {
        val ch = findAudioChannel(trackId) ?: return PlaybackGate.Allowed
        persistChannelPosition(ch)
        flushListeningStats()
        val idx = queue.indexOfFirst { it.uri == media.uri }.coerceAtLeast(0)
        val resumePos = persistence.playbackBookmark(media.uri)
        ch.loadQueue(queue.ifEmpty { listOf(media) }, idx, resumePos)
        clearSoloIfNonSoloStarted(setOf(trackId))
        globalPauseSnapshot = null
        val outcome = requestPlayback(setOf(trackId))
        reapplyAllEffectiveGains()
        publishState()
        return outcome
    }

    fun switchTrackQueueIndex(trackId: String, index: Int): PlaybackGate {
        val ch = findAudioChannel(trackId) ?: return PlaybackGate.Allowed
        persistChannelPosition(ch)
        flushListeningStats()
        val targetMedia = ch.queue.getOrNull(index) ?: return PlaybackGate.Allowed
        ch.pause()
        ch.switchToQueueIndex(index, persistence.playbackBookmark(targetMedia.uri))
        clearSoloIfNonSoloStarted(setOf(trackId))
        val outcome = requestPlayback(setOf(trackId))
        publishState()
        return outcome
    }

    // ==================== DEDICATED VIDEO PLAYER ====================

    fun openVideo(media: LocalMediaItem): PlaybackGate {
        ensureEngineActive()
        val resumePos = persistence.playbackBookmark(media.uri)
        val existing = videoChannel
        if (existing?.currentMedia?.uri != media.uri) videoBackgroundAudioEnabled = defaultVideoBackground
        if (existing == null) {
            videoChannel = TrackChannel(
                context = context,
                dataSourceFactory = dataSourceFactory,
                trackId = VIDEO_TRACK_ID,
                isPrimary = false,
                label = "视频",
                audioOnly = false,
                initialMedia = media,
                initialQueue = listOf(media),
                initialQueueIndex = 0,
                initialPositionMs = resumePos,
                onCompleted = ::clearResumePosition,
                onRouteChanged = ::checkActiveRoute,
                onStateChanged = ::publishState
            ).also { ch ->
                ch.setLoopMode(LoopMode.NONE)
                ch.applyStereoConfig(globalMonoDownmix, globalStereoBalance)
            }
        } else {
            persistChannelPosition(existing)
            flushListeningStats()
            if (existing.currentMedia.uri != media.uri) {
                existing.loadQueue(listOf(media), 0, resumePos)
            }
        }
        globalPauseSnapshot = null
        val outcome = requestPlayback(setOf(VIDEO_TRACK_ID))
        reapplyAllEffectiveGains()
        publishState()
        return outcome
    }

    fun toggleVideoPlay(): PlaybackGate {
        val ch = videoChannel ?: return PlaybackGate.Allowed
        val outcome = toggleChannel(ch)
        publishState()
        return outcome
    }

    fun retryVideo() = requestPlayback(setOf(VIDEO_TRACK_ID))

    private fun toggleChannel(channel: TrackChannel): PlaybackGate {
        if (channel.wantsPlayback() || channel.trackId in waiting) {
            waiting.remove(channel.trackId)
            channel.pause()
            persistChannelPosition(channel)
            flushListeningStats()
            abandonIfIdle()
            return PlaybackGate.Allowed
        } else {
            if (channel.audioOnly) clearSoloIfNonSoloStarted(setOf(channel.trackId))
            globalPauseSnapshot = null
            return requestPlayback(setOf(channel.trackId))
        }
    }

    fun seekVideo(positionMs: Long) {
        videoChannel?.seekTo(positionMs)
        publishState()
    }

    fun seekVideoBy(deltaMs: Long) {
        videoChannel?.seekBy(deltaMs)
        publishState()
    }

    fun setVideoVolume(volumePercent: Int) {
        videoChannel?.setVolumePercent(volumePercent)
        reapplyAllEffectiveGains()
        publishState()
    }

    fun setVideoSpeed(speed: Float) {
        videoChannel?.setSpeed(speed)
        publishState()
    }

    fun toggleVideoMute() {
        val ch = videoChannel ?: return
        ch.setMuted(!ch.isMuted)
        reapplyAllEffectiveGains()
        publishState()
    }

    fun setVideoBackgroundAudioEnabled(enabled: Boolean) {
        videoBackgroundAudioEnabled = enabled
        if (!enabled && !videoForegroundOrPipEligible) { waiting.remove(VIDEO_TRACK_ID); videoChannel?.pause(); abandonIfIdle() }
        publishState()
    }

    fun closeVideo() {
        videoChannel?.let {
            persistChannelPosition(it)
            flushListeningStats()
            it.release()
        }
        videoChannel = null
        videoBackgroundAudioEnabled = defaultVideoBackground
        waiting.remove(VIDEO_TRACK_ID)
        abandonIfIdle()
        publishState()
    }

    fun onAppForegrounded() { videoForegroundOrPipEligible = true }

    fun onAppEnteredBackground(isInPictureInPicture: Boolean) {
        videoForegroundOrPipEligible = isInPictureInPicture
        dismissSpeakerRequest()
        persistAllResumePositions()
        flushListeningStats()
        if (!isInPictureInPicture && !videoBackgroundAudioEnabled) {
            waiting.remove(VIDEO_TRACK_ID)
            videoChannel?.pause()
            abandonIfIdle()
            publishState()
        }
    }

    // ==================== GLOBAL PAUSE / RESUME ====================

    fun pauseAll() {
        dismissSpeakerRequest()
        confirmedRoute = null
        val playingIds = captureAllPlayingIds() + waiting
        if (playingIds.isNotEmpty() || globalPauseSnapshot == null) globalPauseSnapshot = playingIds
        waiting.clear()
        awaitingService.clear()
        pauseSpecificChannels(playingIds)
        audioFocusCoordinator.abandonFocus()
        persistPositions(playingIds)
        flushListeningStats()
        publishState()
    }

    fun resumeAll(): PlaybackGate {
        val allIds = allChannels().map { it.trackId }
        if (allIds.isEmpty()) return PlaybackGate.Allowed
        val audio = audioChannels()
        val anySolo = audio.any { it.isSolo }
        val rawTargets = MixerMath.resolveResumeTargets(allIds, globalPauseSnapshot)
        val targets = if (anySolo) {
            val nonSoloAudioIds = audio.filterNot { it.isSolo }.map { it.trackId }.toSet()
            rawTargets - nonSoloAudioIds
        } else {
            rawTargets
        }
        val outcome = requestPlayback(targets)
        if (outcome == PlaybackGate.Allowed) globalPauseSnapshot = null
        reapplyAllEffectiveGains()
        publishState()
        return outcome
    }

    fun toggleGlobalPauseResume() {
        if (_uiState.value.hasPlayIntent) {
            pauseAll()
        } else {
            resumeAll()
        }
    }

    // ==================== MIX SCENE PRESETS ====================

    fun captureCurrentMixPreset(name: String): MixPreset? {
        val channels = listOfNotNull(primaryChannel) + overlayChannels
        if (channels.isEmpty()) return null
        val snapshots = channels.map { ch ->
            val snap = ch.snapshot()
            MixTrackSnapshot(
                mediaUri = snap.media.uri,
                fallbackTitle = snap.media.title,
                isPrimary = snap.isPrimary,
                volumePercent = snap.volumePercent,
                speed = snap.speed,
                loopMode = snap.loopMode,
                muted = snap.isMuted,
                solo = snap.isSolo,
                positionMs = snap.positionMs,
                queueUris = snap.queue.map { it.uri },
                queueIndex = snap.queueIndex,
                abLoop = snap.abLoop, inPauseSnapshot = ch.trackId in globalPauseSnapshot.orEmpty(),
                wasPlaying = ch.wantsPlayback() || ch.trackId in waiting
            )
        }
        return MixPreset(name = name.trim().ifBlank { "未命名混音场景" }, tracks = snapshots)
    }

    fun restoreMixPreset(
        preset: MixPreset,
        mediaByUri: Map<String, LocalMediaItem>
    ): PresetRestoreResult {
        val available = persistence.load().mediaLookup(mediaByUri.values.toList()) + mediaByUri
        var hasPrimary = false
        val resolved = preset.tracks.mapNotNull { snap ->
            val item = available[snap.mediaUri] ?: return@mapNotNull null
            if (snap.isPrimary && hasPrimary) return@mapNotNull null
            if (snap.isPrimary) hasPrimary = true
            snap to item
        }
        val missing = preset.tracks.size - resolved.size
        if (resolved.isEmpty()) return PresetRestoreResult(0, missing)
        ensureEngineActive()
        val staged = mutableListOf<Pair<TrackChannel, Boolean>>()
        replacingScene = true
        try {
            for ((snap, item) in resolved) {
                val indexed = snap.queueUris.mapIndexedNotNull { index, uri -> available[uri]?.let { index to it } }
                val queue = indexed.map { it.second }.takeIf { item in it } ?: listOf(item)
                val idx = indexed.indexOfFirst { it.first == snap.queueIndex && it.second == item }
                val channel = TrackChannel(
                    context = context,
                    dataSourceFactory = dataSourceFactory,
                    trackId = if (snap.isPrimary) PRIMARY_TRACK_ID else "overlay_${UUID.randomUUID()}",
                    isPrimary = snap.isPrimary,
                    label = if (snap.isPrimary) "主播放器" else "叠加音轨 ${staged.count { !it.first.isPrimary } + 1}",
                    audioOnly = true,
                    initialMedia = item,
                    initialQueue = queue,
                    initialQueueIndex = if (idx >= 0) idx else queue.indexOf(item),
                    onRouteChanged = ::checkActiveRoute,
                    onStateChanged = ::publishState,
                    initialPositionMs = snap.positionMs,
                    onCompleted = ::clearResumePosition,
                    resumePosition = persistence::playbackBookmark
                )
                channel.setAbLoop(snap.abLoop)
                staged.add(channel to snap.wasPlaying)
                channel.setVolumePercent(snap.volumePercent)
                channel.setSpeed(snap.speed)
                channel.setLoopMode(snap.loopMode)
                channel.setMuted(snap.muted)
                channel.setSolo(snap.solo)
                channel.applyStereoConfig(globalMonoDownmix, globalStereoBalance)
            }
        } catch (e: Exception) {
            staged.forEach { it.first.release() }
            throw e
        } finally {
            replacingScene = false
        }
        persistAllResumePositions()
        flushListeningStats()
        val old = listOfNotNull(primaryChannel) + overlayChannels
        waiting.removeAll(old.map { it.trackId }.toSet())
        globalPauseSnapshot = null
        globalPauseSnapshot = staged.zip(resolved).filter { it.second.first.inPauseSnapshot }.map { it.first.first.trackId }.toSet().takeIf { it.isNotEmpty() }
        primaryChannel = staged.firstOrNull { it.first.isPrimary }?.first
        overlayChannels.clear()
        overlayChannels.addAll(staged.map { it.first }.filterNot { it.isPrimary })
        overlayCounter = overlayChannels.size
        old.forEach { it.release() }
        soloPausedIds.clear()
        val anyRestoredSolo = staged.any { it.first.isSolo }
        val startIds = if (anyRestoredSolo) {
            soloPausedIds.addAll(staged.filter { it.second && !it.first.isSolo }.map { it.first.trackId })
            staged.filter { it.second && it.first.isSolo }.map { it.first.trackId }.toSet()
        } else {
            staged.filter { it.second }.map { it.first.trackId }.toSet()
        }
        reapplyAllEffectiveGains()
        val outcome = requestPlayback(startIds)
        abandonIfIdle()
        publishState()
        return PresetRestoreResult(staged.size, missing, outcome)
    }

    // ==================== EFFECTIVE LISTENING STATS ====================

    private fun updateLedger() {
        val channels = allChannels()
        val live = mutableSetOf<ListeningLedger.Occurrence>()
        val audible = mutableSetOf<ListeningLedger.Occurrence>()
        for (ch in channels) {
            val key = ListeningLedger.Occurrence(ch.trackId, ch.occurrence, ch.currentMedia.uri)
            live.add(key)
            if (ch.rendersAudio && !ch.isMuted && ch.volumePercent > 0) audible.add(key)
        }
        if (ledger.observe(SystemClock.elapsedRealtime(), System.currentTimeMillis(), live, audible)) writeLedger(emptyMap())
    }

    private fun writeLedger(positions: Map<String, Long>) {
        persistence.enqueuePlayback(positions, ledger.drain())
    }

    private fun flushListeningStats(positions: Map<String, Long> = emptyMap()) {
        updateLedger()
        writeLedger(positions)
    }

    // ==================== INTERNALS ====================

    private fun audioChannels(): List<TrackChannel> =
        listOfNotNull(primaryChannel) + overlayChannels

    private fun allChannels(): List<TrackChannel> =
        audioChannels() + listOfNotNull(videoChannel)

    private fun clearSoloIfNonSoloStarted(targetIds: Set<String>) {
        val audio = audioChannels()
        if (audio.none { it.isSolo }) {
            soloPausedIds.removeAll(targetIds)
            return
        }
        val startingNonSolo = audio.any { it.trackId in targetIds && !it.isSolo }
        if (startingNonSolo) {
            audio.forEach { it.setSolo(false) }
            soloPausedIds.clear()
        } else {
            soloPausedIds.removeAll(targetIds)
        }
    }

    private fun captureAllPlayingIds(): Set<String> {
        val map = allChannels().associate { it.trackId to it.wantsPlayback() }
        return MixerMath.capturePlayingSnapshot(map)
    }

    private fun pauseSpecificChannels(ids: Set<String>) {
        allChannels().forEach { ch ->
            if (ch.trackId in ids) ch.pause()
        }
    }

    private fun resumeSpecificChannels(ids: Set<String>) {
        allChannels().forEach { ch ->
            if (ch.trackId in ids) ch.play()
        }
    }

    private fun reapplyAllEffectiveGains() {
        val audioChannels = audioChannels()
        audioChannels.forEach { ch ->
            val gain = MixerMath.computeEffectiveGain(
                volumePercent = ch.volumePercent,
                isMuted = ch.isMuted,
                isSolo = ch.isSolo,
                anyTrackSoloed = false,
                duckMultiplier = duckMultiplier,
                sleepFadeMultiplier = sleepFadeMultiplier
            )
            ch.applyEffectiveGain(gain)
        }
        videoChannel?.let { v ->
            val vGain = MixerMath.computeEffectiveGain(
                volumePercent = v.volumePercent,
                isMuted = v.isMuted,
                isSolo = false,
                anyTrackSoloed = false,
                duckMultiplier = duckMultiplier,
                sleepFadeMultiplier = sleepFadeMultiplier
            )
            v.applyEffectiveGain(vGain)
        }
    }

    private fun ensureEngineActive() {
        if (!released) return
        released = false
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        startMonitoring()
    }

    private fun validTargets(ids: Set<String>) = allChannels().filter { it.trackId in ids &&
        (it.audioOnly || videoBackgroundAudioEnabled || videoForegroundOrPipEligible) }

    fun dismissSpeakerRequest() {
        pendingConfirmation = emptySet()
        requestedRoute = null
        gateState.value = PlaybackGate.Allowed
    }

    fun confirmSpeakerRequest(id: Long): PlaybackGate {
        val request = (gateState.value as? PlaybackGate.RequiresSpeakerConfirmation)?.request
        if (request?.id != id) return gateState.value
        val targets = pendingConfirmation.filter { it.channel in allChannels() && it.channel.occurrence == it.serial }
        val expectedRoute = requestedRoute
        dismissSpeakerRequest()
        if (targets.isEmpty()) return gateState.value
        confirmedRoute = expectedRoute
        return requestPlayback(targets.map { it.channel.trackId }.toSet(), confirmed = true)
    }

    private fun selectedRoute(): RouteSelection = AudioOutputGuard.selection(context,
        allChannels().filter { it.player.isPlaying }.map { it.routedType ?: android.media.AudioDeviceInfo.TYPE_UNKNOWN })

    private fun checkActiveRoute() {
        val targets = captureAllPlayingIds() + waiting
        if (targets.isEmpty()) return
        val route = selectedRoute()
        if (route.route == OutputRoute.PRIVATE_HEADSET) confirmedRoute = null
        val outcome = AudioOutputGuard.gate(route.route, persistence.load().settings.speakerGuardMode,
            SpeakerRequest(nextRequestId + 1, targets), route == confirmedRoute)
        if (outcome != PlaybackGate.Allowed) {
            pauseAll()
            block(outcome, validTargets(targets), route)
        }
    }

    private fun block(outcome: PlaybackGate, channels: List<TrackChannel>, route: RouteSelection? = null): PlaybackGate {
        if (outcome is PlaybackGate.RequiresSpeakerConfirmation) {
            requestedRoute = route
            nextRequestId = outcome.request.id
            pendingConfirmation = channels.map { Target(it, it.occurrence) }.toSet()
        } else pendingConfirmation = emptySet()
        val ids = channels.map { it.trackId }.toSet()
        waiting.removeAll(ids)
        awaitingService.keys.removeAll(ids)
        pauseSpecificChannels(ids)
        gateState.value = outcome
        publishState()
        return outcome
    }

    private fun requestPlayback(ids: Set<String>, confirmed: Boolean = false): PlaybackGate {
        val channels = validTargets(ids)
        if (channels.isEmpty()) return PlaybackGate.Allowed
        val targets = channels.map { it.trackId }.toSet()
        val route = selectedRoute()
        val outcome = AudioOutputGuard.gate(route.route, persistence.load().settings.speakerGuardMode,
            SpeakerRequest(++nextRequestId, targets), confirmed && confirmedRoute == route)
        if (outcome != PlaybackGate.Allowed) return block(outcome, channels, route)
        dismissSpeakerRequest()
        if (route.route == OutputRoute.PRIVATE_HEADSET) confirmedRoute = null
        for (ch in channels) awaitingService[ch.trackId] = Target(ch, ch.occurrence)
        waiting.addAll(targets)
        if (!serviceRequested) {
            serviceRequested = true
            try {
                context.startForegroundService(Intent(context, PlaybackForegroundService::class.java)
                    .setAction(PlaybackForegroundService.PREPARE_PLAYBACK))
            } catch (_: RuntimeException) { return foregroundFailed() }
        }
        publishState()
        return PlaybackGate.Allowed
    }

    internal fun foregroundFailed(): PlaybackGate {
        serviceRequested = false
        val targets = awaitingService.keys.toSet()
        awaitingService.clear()
        return block(PlaybackGate.ForegroundUnavailable, validTargets(targets))
    }

    /** Called on main after startForeground returned successfully. Recheck route, identity and video eligibility. */
    internal fun foregroundReady() {
        serviceRequested = false
        val batch = awaitingService.toMap()
        awaitingService.clear()
        val channels = validTargets(batch.keys.intersect(waiting)).filter { batch[it.trackId] == Target(it, it.occurrence) }
        waiting.removeAll(batch.keys)
        if (channels.isEmpty()) { publishState(); return }
        val targets = channels.map { it.trackId }.toSet()
        val route = selectedRoute()
        val outcome = AudioOutputGuard.gate(route.route, persistence.load().settings.speakerGuardMode,
            SpeakerRequest(++nextRequestId, targets), confirmedRoute == route)
        if (outcome != PlaybackGate.Allowed) { block(outcome, channels, route); return }
        when (audioFocusCoordinator.requestFocusIfNeeded()) {
            AppAudioFocusCoordinator.Decision.GRANTED -> resumeSpecificChannels(targets)
            AppAudioFocusCoordinator.Decision.WAIT -> { waiting.addAll(targets); pauseSpecificChannels(targets) }
            AppAudioFocusCoordinator.Decision.DENIED -> block(PlaybackGate.FocusDenied, channels)
        }
        publishState()
    }

    private fun abandonIfIdle() {
        if (waiting.isEmpty() && captureAllPlayingIds().isEmpty()) audioFocusCoordinator.abandonFocus()
    }

    private fun clearResumePosition(uri: String) = persistence.enqueuePositions(mapOf(uri to 0L))

    private fun position(ch: TrackChannel): Pair<String, Long>? {
        val snap = ch.snapshot()
        return MixerMath.normalizeResumePosition(snap.positionMs, snap.durationMs)?.let { snap.media.uri to it }
    }

    private fun persistChannelPosition(ch: TrackChannel) {
        val owner = allChannels().lastOrNull { it.currentMedia.uri == ch.currentMedia.uri && it.wantsPlayback() } ?: ch
        position(owner)?.let { persistence.enqueuePositions(mapOf(it)) }
    }

    fun persistAllResumePositions() = persistPositions(captureAllPlayingIds())

    private fun persistPositions(preferredIds: Set<String>) {
        persistence.enqueuePositions(positions(preferredIds))
    }

    private fun positions(preferredIds: Set<String>): Map<String, Long> = allChannels().sortedBy { it.trackId in preferredIds }.mapNotNull(::position).toMap()

    private fun publishState() {
        if (replacingScene || released) return
        updateLedger()
        val primarySnap = primaryChannel?.let(::snapshot)
        val overlaySnaps = overlayChannels.map(::snapshot)
        val audioSnaps = listOfNotNull(primarySnap) + overlaySnaps

        val audibleAudioCount = audioSnaps.count { tr ->
            tr.isAudible && MixerMath.computeEffectiveGain(
                volumePercent = tr.volumePercent,
                isMuted = tr.isMuted,
                isSolo = tr.isSolo,
                anyTrackSoloed = false
            ) > 0f
        }
        val anyAudioPlaying = audioSnaps.any { it.isPlaying }

        val videoSnap = videoChannel?.let { ch ->
            val s = snapshot(ch)
            VideoTrackState(
                media = s.media,
                isPlaying = s.isPlaying,
                isAudible = s.isAudible,
                playWhenReady = s.playWhenReady,
                isBuffering = s.isBuffering,
                positionMs = s.positionMs,
                durationMs = s.durationMs,
                volumePercent = s.volumePercent,
                speed = s.speed,
                isMuted = s.isMuted,
                isBackgroundAudioEnabled = videoBackgroundAudioEnabled,
                errorMessage = s.errorMessage
            )
        } ?: VideoTrackState(isBackgroundAudioEnabled = videoBackgroundAudioEnabled)

        val anyMediaPlaying = anyAudioPlaying || videoSnap.isPlaying
        val activeTrackCount = audioSnaps.size + if (videoSnap.media != null) 1 else 0
        val remainingSleep = sleepTimerDeadlineElapsedMs?.let { (it - SystemClock.elapsedRealtime()).coerceAtLeast(0L) }

        _uiState.value = MixerUiState(
            primaryTrack = primarySnap,
            overlayTracks = overlaySnaps,
            videoTrack = videoSnap,
            anyAudioPlaying = anyAudioPlaying,
            anyMediaPlaying = anyMediaPlaying,
            audibleAudioCount = audibleAudioCount,
            activeTrackCount = activeTrackCount,
            hasGlobalPauseSnapshot = globalPauseSnapshot != null,
            showHighTrackCountWarning = activeTrackCount > MixerMath.HIGH_TRACK_WARNING_THRESHOLD,
            monoDownmix = globalMonoDownmix,
            stereoBalance = globalStereoBalance,
            sleepTimerRemainingMs = remainingSleep
        )
    }

    private fun snapshot(channel: TrackChannel): com.anmusic.player.model.TrackState {
        val state = channel.snapshot()
        return if (channel.trackId in waiting) state.copy(playWhenReady = true) else state
    }

    fun release() {
        if (released) return
        flushListeningStats()
        released = true
        routeManager.unregisterAudioDeviceCallback(routeCallback)
        awaitingService.clear()
        serviceRequested = false
        confirmedRoute = null
        dismissSpeakerRequest()
        scope.cancel()
        duckMultiplier = 1f
        sleepFadeMultiplier = 1f
        sleepTimerDeadlineElapsedMs = null
        overlayCounter = 0
        globalPauseSnapshot = null
        soloPausedIds.clear()
        waiting.clear()
        persistAllResumePositions()
        flushListeningStats()
        audioFocusCoordinator.release()
        ledger.observe(SystemClock.elapsedRealtime(), System.currentTimeMillis(), emptySet(), emptySet())
        writeLedger(emptyMap())
        allChannels().forEach { it.release() }
        primaryChannel = null
        overlayChannels.clear()
        videoChannel = null
        _uiState.value = MixerUiState()
    }

    companion object {
        const val PRIMARY_TRACK_ID = "primary_track"
        const val VIDEO_TRACK_ID = "video_track"
    }
}
