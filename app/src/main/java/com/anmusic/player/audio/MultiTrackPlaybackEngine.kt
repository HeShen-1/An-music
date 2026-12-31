package com.anmusic.player.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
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
import com.anmusic.player.model.SpeakerGuardMode
import com.anmusic.player.model.TrackState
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

/** Main-thread rendezvous between focus callbacks and PREPARE_PLAYBACK. */
internal class ForegroundRequests<T> {
    val waiting = mutableSetOf<String>()
    val awaitingService = mutableMapOf<String, T>()
    var serviceRequested = false
        private set

    fun enqueue(batch: Map<String, T>, userInitiated: Boolean): Boolean {
        // Automatic focus gain can reuse an in-flight start. A new tap after pause may need a fresh one.
        val start = !serviceRequested || (userInitiated && awaitingService.isEmpty())
        waiting.addAll(batch.keys)
        awaitingService.putAll(batch)
        serviceRequested = true
        return start
    }

    fun interrupted(targets: Set<String>, transient: Boolean) {
        awaitingService.clear()
        if (transient) waiting.addAll(targets) else waiting.clear()
    }

    fun resumeAfterInterruption(request: (Set<String>) -> Unit) {
        // A prior start may still be in flight with an empty batch.
        if (waiting.isNotEmpty()) request(waiting.toSet())
    }

    fun finish(): Map<String, T> {
        serviceRequested = false
        return awaitingService.toMap().also { awaitingService.clear() }
    }

    fun destroyed() {
        serviceRequested = false
        waiting.clear()
        awaitingService.clear()
    }
}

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
        val inPauseSnapshot: Boolean,
        val isPrimary: Boolean = false,
        val primaryGeneration: Long? = null,
        val wasSoloPaused: Boolean = false,
        val releasedSoloPausedIds: Set<String> = emptySet()
    )

    data class PresetRestoreResult(
        val restoredCount: Int,
        val missingCount: Int,
        val gate: PlaybackGate = PlaybackGate.Allowed,
        val skippedOverlays: Int = 0
    )

    data class OverlayStart(val trackId: String?, val gate: PlaybackGate)

    private val ledger = ListeningLedger()
    private var videoForegroundOrPipEligible = true
    private var nextRequestId = 0L
    private val gateState = MutableStateFlow<PlaybackGate>(PlaybackGate.Allowed)
    val playbackGate = gateState.asStateFlow()
    private data class Target(
        val channel: TrackChannel,
        val serial: Long,
        val route: RouteSelection,
        val mode: SpeakerGuardMode,
        val userInitiated: Boolean
    )
    private val guard = PlaybackGuardState()
    private var video = VideoPlayback()
    private val foreground = ForegroundRequests<Target>()
    private val awaitingService = foreground.awaitingService
    private val routeManager = context.getSystemService(AudioManager::class.java)
    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (released || intent.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            val mode = persistence.loadedSettings?.speakerGuardMode ?: return
            val unmuted = allChannels().filter { !it.isMuted && (it.wantsPlayback() || it.trackId in waiting) }
                .mapTo(hashSetOf()) { it.trackId }
            if (guard.shouldPauseOnNoisy(mode, unmuted)) pauseAll()
        }
    }
    private val routeCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>) = checkActiveRoute()
        override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>) = checkActiveRoute()
    }

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val dataSourceFactory = WebDavAwareDataSourceFactory(context, persistence::sourceForAccess) {
        persistence.load().webDavSources
    }

    private var primaryChannel: TrackChannel? = null
    private var primaryTrackGeneration = 0L
    private val overlayChannels = mutableListOf<TrackChannel>()
    private var videoChannel: TrackChannel? = null
    private var overlayCounter = 0

    private var duckMultiplier: Float = 1.0f
    private var sleepFadeMultiplier: Float = 1.0f
    private var sleepTimerDeadlineElapsedMs: Long? = null
    private var globalMonoDownmix: Boolean = false
    private var globalStereoBalance: Float = 0.0f

    private var globalPauseSnapshot: Set<String>? = null
    private var pendingResumeSnapshot: Set<String>? = null
    private val soloPausedIds = mutableSetOf<String>()
    private val lastActiveTickByTrack = mutableMapOf<String, Long>()
    private var activeTickCounter = 0L
    private val waiting = foreground.waiting
    private var released = false
    private var replacingScene = false
    private var defaultVideoBackground = persistence.loadedSettings?.keepVideoAudioInBackground ?: false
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
            foreground.interrupted(targets, transient)
            dismissSpeakerRequest()
            if (!transient && targets.isNotEmpty()) globalPauseSnapshot = targets
            pauseSpecificChannels(targets)
            publishState()
        },
        onResumeFromTransientInterruption = {
            foreground.resumeAfterInterruption {
                requestPlayback(it, userInitiated = false, preserveManualOverrides = true)
            }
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
        // Main.immediate applies warm settings synchronously. Only a cold start suspends for IO.
        scope.launch {
            val settings = persistence.loadedSettings ?: persistence.awaitLoaded().settings
            updateExternalFocusPolicy(settings.audioFocusPolicy)
            updateDefaultVideoBackgroundAudio(settings.keepVideoAudioInBackground)
        }
        audioFocusCoordinator.startMonitoring()
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(becomingNoisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(becomingNoisyReceiver, filter)
        }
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
                        val activeIds = captureAllPlayingIds()
                        activeIds.forEach { lastActiveTickByTrack[it] = ++activeTickCounter }
                        flushListeningStats(positionsOf(activeIds))
                    }
                }
            }
        }
    }

    fun getVideoExoPlayer(): ExoPlayer? = videoChannel?.player

    fun updateExternalFocusPolicy(policy: ExternalAudioFocusPolicy) {
        val targets = captureAllPlayingIds() + waiting
        audioFocusCoordinator.updatePolicy(policy)
        if (targets.isNotEmpty()) requestPlayback(targets, preserveManualOverrides = true)
    }

    fun updateDefaultVideoBackgroundAudio(enabled: Boolean) {
        defaultVideoBackground = enabled
        videoBackgroundAudioEnabled = enabled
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
        primaryTrackGeneration++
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
                resumePosition = persistence::playbackBookmark,
                onAutoAdvance = ::guardAutoAdvance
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
        if (MixerMath.remainingOverlaySlots(overlayChannels.size) == 0) {
            gateState.value = PlaybackGate.OverlayLimitReached
            return OverlayStart(null, PlaybackGate.OverlayLimitReached)
        }
        val id = "overlay_${UUID.randomUUID()}"
        ensureEngineActive()
        if (autoPlay) {
            val route = selectedRoute()
            val mode = persistence.load().settings.speakerGuardMode
            val preGate = AudioOutputGuard.gate(route.route, mode, SpeakerRequest(++nextRequestId, setOf(id)))
            if (!preGate.isAllowed) {
                gateState.value = preGate
                publishState()
                return OverlayStart(null, preGate)
            }
        }
        val resumePos = explicitStartPositionMs ?: persistence.playbackBookmark(media.uri)
        val normalizedQueue = queue.ifEmpty { listOf(media) }
        val safeIndex = startIndex.coerceIn(0, normalizedQueue.lastIndex)

        var channel: TrackChannel? = null
        try {
            channel = TrackChannel(
                context = context,
                dataSourceFactory = dataSourceFactory,
                trackId = id,
                isPrimary = false,
                label = "叠加音轨 ${overlayCounter + 1}",
                audioOnly = true,
                initialMedia = normalizedQueue[safeIndex],
                initialQueue = normalizedQueue,
                initialQueueIndex = safeIndex,
                onRouteChanged = ::checkActiveRoute,
                onStateChanged = ::publishState,
                initialPositionMs = resumePos,
                onCompleted = ::clearResumePosition,
                resumePosition = persistence::playbackBookmark,
                onAutoAdvance = ::guardAutoAdvance
            )
            channel.setVolumePercent(volumePercent)
            channel.setSpeed(speed)
            channel.setLoopMode(loopMode)
            channel.setMuted(muted)
            channel.setSolo(solo)
            channel.applyStereoConfig(globalMonoDownmix, globalStereoBalance)
        } catch (_: Exception) {
            channel?.release()
            gateState.value = PlaybackGate.OverlayCreationFailed
            return OverlayStart(null, PlaybackGate.OverlayCreationFailed)
        }

        val previousSnapshot = globalPauseSnapshot
        val previousPendingResume = pendingResumeSnapshot
        val previousSoloIds = audioChannels().filter { it.isSolo }.map { it.trackId }.toSet()
        val previousSoloPaused = soloPausedIds.toSet()

        overlayCounter++
        overlayChannels.add(channel)
        val outcome = if (autoPlay) {
            if (!solo) clearSoloIfNonSoloStarted(setOf(id))
            globalPauseSnapshot = null
            pendingResumeSnapshot = null
            requestPlayback(setOf(id))
        } else PlaybackGate.Allowed
        if (autoPlay && !outcome.isAllowed) {
            overlayChannels.remove(channel)
            overlayCounter = (overlayCounter - 1).coerceAtLeast(0)
            guard.forget(id)
            awaitingService.remove(id)
            waiting.remove(id)
            lastActiveTickByTrack.remove(id)
            channel.release()
            globalPauseSnapshot = previousSnapshot
            pendingResumeSnapshot = previousPendingResume
            audioChannels().forEach { it.setSolo(it.trackId in previousSoloIds) }
            soloPausedIds.clear()
            soloPausedIds.addAll(previousSoloPaused)
            reapplyAllEffectiveGains()
            publishState()
            return OverlayStart(null, outcome)
        }
        lastActiveTickByTrack[id] = ++activeTickCounter
        reapplyAllEffectiveGains()
        publishState()
        return OverlayStart(id, outcome)
    }

    fun removeAudioTrack(trackId: String): RemovedOverlayMemento? {
        val isPrimary = primaryChannel?.trackId == trackId
        val channel = if (isPrimary) {
            primaryChannel?.also { primaryChannel = null }
        } else {
            val idx = overlayChannels.indexOfFirst { it.trackId == trackId }
            if (idx < 0) null else overlayChannels.removeAt(idx)
        } ?: return null

        val inSnapshot = trackId in globalPauseSnapshot.orEmpty() || trackId in pendingResumeSnapshot.orEmpty()
        val wasSoloPaused = trackId in soloPausedIds
        val removedPrimaryGeneration = if (isPrimary) ++primaryTrackGeneration else null
        globalPauseSnapshot = globalPauseSnapshot?.minus(trackId)
        pendingResumeSnapshot = pendingResumeSnapshot?.minus(trackId)
        soloPausedIds.remove(trackId)
        lastActiveTickByTrack.remove(trackId)
        guard.forget(trackId)
        awaitingService.remove(trackId)
        val wasPlaying = channel.wantsPlayback() || trackId in waiting
        waiting.remove(trackId)
        flushListeningStats()
        val snap = channel.snapshot()
        persistChannelPosition(channel)
        channel.release()

        val remainingAudio = audioChannels()
        val releasedSoloPaused = if (snap.isSolo && remainingAudio.none { it.isSolo } && soloPausedIds.isNotEmpty()) {
            val remainingIds = remainingAudio.map { it.trackId }.toSet()
            val toRestore = soloPausedIds.intersect(remainingIds)
            soloPausedIds.clear()
            if (wasPlaying && toRestore.isNotEmpty()) {
                requestPlayback(toRestore)
            } else if (toRestore.isNotEmpty() && globalPauseSnapshot != null) {
                globalPauseSnapshot = globalPauseSnapshot.orEmpty() + toRestore
            }
            toRestore
        } else {
            emptySet()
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
            label = snap.label,
            abLoop = snap.abLoop,
            inPauseSnapshot = inSnapshot,
            isPrimary = isPrimary,
            primaryGeneration = removedPrimaryGeneration,
            wasSoloPaused = wasSoloPaused,
            releasedSoloPausedIds = releasedSoloPaused
        )
    }

    fun removeOverlayTrack(trackId: String): RemovedOverlayMemento? = removeAudioTrack(trackId)

    fun restoreAudioTrack(memento: RemovedOverlayMemento): PlaybackGate {
        val id: String
        if (memento.isPrimary) {
            if (!canRestorePrimaryTrack(primaryChannel != null, memento.primaryGeneration, primaryTrackGeneration)) {
                return PlaybackGate.Allowed
            }
            ensureEngineActive()
            val normalizedQueue = memento.queue.ifEmpty { listOf(memento.media) }
            val safeIndex = memento.queueIndex.coerceIn(0, normalizedQueue.lastIndex)
            var restored: TrackChannel? = null
            try {
                restored = TrackChannel(
                    context = context,
                    dataSourceFactory = dataSourceFactory,
                    trackId = PRIMARY_TRACK_ID,
                    isPrimary = true,
                    label = memento.label.ifBlank { "主播放器" },
                    audioOnly = true,
                    initialMedia = normalizedQueue[safeIndex],
                    initialQueue = normalizedQueue,
                    initialQueueIndex = safeIndex,
                    onRouteChanged = ::checkActiveRoute,
                    onStateChanged = ::publishState,
                    initialPositionMs = memento.positionMs,
                    onCompleted = ::clearResumePosition,
                    resumePosition = persistence::playbackBookmark,
                    onAutoAdvance = ::guardAutoAdvance
                )
                restored.setVolumePercent(memento.volumePercent)
                restored.setSpeed(memento.speed)
                restored.setLoopMode(memento.loopMode)
                restored.setMuted(memento.isMuted)
                restored.setSolo(memento.isSolo)
                restored.applyStereoConfig(globalMonoDownmix, globalStereoBalance)
            } catch (_: Exception) {
                restored?.release()
                gateState.value = PlaybackGate.OverlayCreationFailed
                return PlaybackGate.OverlayCreationFailed
            }
            primaryChannel = restored
            id = PRIMARY_TRACK_ID
            lastActiveTickByTrack[id] = ++activeTickCounter
        } else {
            val result = addOverlayTrack(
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
            )
            id = result.trackId ?: return result.gate
        }
        findAudioChannel(id)?.setAbLoop(memento.abLoop)
        if (memento.inPauseSnapshot && globalPauseSnapshot != null) {
            globalPauseSnapshot = globalPauseSnapshot.orEmpty() + id
        }
        if (memento.wasSoloPaused && audioChannels().any { it.trackId != id && it.isSolo }) {
            soloPausedIds.add(id)
        }
        if (memento.isSolo) {
            val otherPlaying = audioChannels()
                .filter { it.trackId != id && !it.isSolo && (it.wantsPlayback() || it.trackId in waiting) }
                .map { it.trackId }
                .toSet()
            if (otherPlaying.isNotEmpty()) {
                waiting.removeAll(otherPlaying)
                awaitingService.keys.removeAll(otherPlaying)
                pauseSpecificChannels(otherPlaying)
                persistPositions(otherPlaying)
                flushListeningStats()
                soloPausedIds.addAll(otherPlaying)
            }
            if (memento.releasedSoloPausedIds.isNotEmpty()) {
                val survivingNonSolo = audioChannels()
                    .filter { it.trackId != id && !it.isSolo && it.trackId in memento.releasedSoloPausedIds }
                    .map { it.trackId }
                    .toSet()
                if (survivingNonSolo.isNotEmpty()) {
                    soloPausedIds.addAll(survivingNonSolo)
                    globalPauseSnapshot = globalPauseSnapshot?.minus(survivingNonSolo)
                }
            }
        }
        reapplyAllEffectiveGains()
        publishState()
        return if (memento.wasPlaying) {
            if (!memento.isSolo) clearSoloIfNonSoloStarted(setOf(id))
            requestPlayback(setOf(id))
        } else PlaybackGate.Allowed
    }

    fun restoreOverlayTrack(memento: RemovedOverlayMemento): PlaybackGate = restoreAudioTrack(memento)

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
        setChannelVolume(findAudioChannel(trackId) ?: return, volumePercent)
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

    private fun setChannelVolume(channel: TrackChannel, percent: Int) {
        channel.setMuted(guard.volumeChanged(channel.trackId, channel.volumePercent, percent, channel.isMuted))
        channel.setVolumePercent(percent)
    }

    private fun toggleMute(channel: TrackChannel) {
        channel.setMuted(guard.toggleMute(channel.trackId, channel.isMuted))
    }

    fun toggleTrackMute(trackId: String) {
        val ch = findAudioChannel(trackId) ?: return
        toggleMute(ch)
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
            currentSoloPausedIds = soloPausedIds,
            globalPaused = globalPauseSnapshot != null && playingAudioIds.isEmpty()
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
        globalPauseSnapshot = null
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
        globalPauseSnapshot = null
        val outcome = requestPlayback(setOf(trackId))
        publishState()
        return outcome
    }

    // ==================== DEDICATED VIDEO PLAYER ====================

    fun openVideo(media: LocalMediaItem, queue: List<LocalMediaItem> = listOf(media)): PlaybackGate {
        ensureEngineActive()
        video.open(media, queue)
        return playVideoItem(media, reload = videoChannel?.currentMedia?.uri != media.uri)
    }

    fun videoNext(): PlaybackGate = navigateVideo(1)

    fun videoPrevious(): PlaybackGate = navigateVideo(-1)

    private fun navigateVideo(delta: Int): PlaybackGate {
        val item = video.move(delta) { videoChannel?.seekTo(0L) }
        if (item != null) return playVideoItem(item)
        videoChannel?.let { channel ->
            if (channel.speed != video.speed) channel.setSpeed(video.speed)
        }
        return PlaybackGate.Allowed
    }

    fun cycleVideoLoopMode() {
        video.cycleLoop()
        publishState()
    }

    private fun completeVideo(uri: String) {
        clearResumePosition(uri)
        val channel = videoChannel ?: return
        if (!channel.player.playWhenReady || channel.currentMedia.uri != uri) return
        // STATE_ENDED no longer counts as wantsPlayback, but a loop still intends to play.
        if (video.loopMode != LoopMode.NONE &&
            !syncRoute(selectedRoute(), persistence.load().settings.speakerGuardMode, channel)
        ) return channel.pause()
        val next = video.completed() ?: return channel.pause()
        if (video.loopMode == LoopMode.ONE) channel.restartForLoop()
        else playVideoItem(next, completed = true)
    }

    private fun playVideoItem(media: LocalMediaItem, reload: Boolean = true, completed: Boolean = false): PlaybackGate {
        val existing = videoChannel
        val same = existing?.currentMedia?.uri == media.uri
        val resumePos = if (completed && same) 0L else persistence.playbackBookmark(media.uri)
        if (!same) videoBackgroundAudioEnabled = defaultVideoBackground
        if (existing == null) {
            videoChannel = TrackChannel(
                context = context,
                dataSourceFactory = dataSourceFactory,
                trackId = VIDEO_TRACK_ID,
                isPrimary = false,
                label = "视频",
                audioOnly = false,
                initialMedia = media,
                initialPositionMs = resumePos,
                onCompleted = ::completeVideo,
                onRouteChanged = ::checkActiveRoute,
                onStateChanged = ::publishState
            ).also { ch ->
                ch.setLoopMode(LoopMode.NONE)
                ch.applyStereoConfig(globalMonoDownmix, globalStereoBalance)
            }
        } else {
            if (!completed) persistChannelPosition(existing)
            flushListeningStats()
            if (reload) existing.loadQueue(listOf(media), 0, resumePos)
            existing.setSpeed(video.speed)
        }
        globalPauseSnapshot = null
        val outcome = requestPlayback(setOf(VIDEO_TRACK_ID), autoAdvance = completed)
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
        setChannelVolume(videoChannel ?: return, volumePercent)
        reapplyAllEffectiveGains()
        publishState()
    }

    fun setVideoSpeed(speed: Float) {
        val channel = videoChannel ?: return
        video.setSpeed(speed)
        channel.setSpeed(video.speed)
    }

    fun setVideoTemporarySpeed(speed: Float?) {
        val channel = videoChannel ?: return
        video.setTemporarySpeed(speed)
        channel.setSpeed(video.speed)
    }

    fun toggleVideoMute() {
        val ch = videoChannel ?: return
        toggleMute(ch)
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
        video = VideoPlayback()
        guard.forget(VIDEO_TRACK_ID)
        awaitingService.remove(VIDEO_TRACK_ID)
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

    internal fun onServiceDestroyed() {
        // Service shutdown can follow a failed start. Keep the failure visible until acknowledged.
        pauseChannels()
        foreground.destroyed()
    }

    fun pauseAll() {
        dismissSpeakerRequest()
        pauseChannels()
    }

    private fun pauseChannels() {
        val playingIds = captureAllPlayingIds() + waiting
        pendingResumeSnapshot = null
        if (playingIds.isNotEmpty() || globalPauseSnapshot == null) globalPauseSnapshot = playingIds
        foreground.interrupted(playingIds, transient = false)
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
        val savedSnapshot = globalPauseSnapshot
        val rawTargets = MixerMath.resolveResumeTargets(allIds, savedSnapshot)
        val targets = if (anySolo) {
            val nonSoloAudioIds = audio.filterNot { it.isSolo }.map { it.trackId }.toSet()
            rawTargets - nonSoloAudioIds
        } else {
            rawTargets
        }
        val outcome = requestPlayback(targets)
        if (outcome.isAllowed) {
            // Retain the snapshot until foreground service and audio focus actually grant playback.
            pendingResumeSnapshot = savedSnapshot
            globalPauseSnapshot = null
        }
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

    fun captureCurrentMixPreset(name: String): MixPreset? = captureCurrentMixPresetWithMedia(name)?.preset

    internal fun captureCurrentMixPresetWithMedia(name: String): CapturedMixPreset? =
        captureMixPreset(name, audioChannels().map { it.snapshot() }, globalPauseSnapshot.orEmpty(), waiting, soloPausedIds)

    fun restoreMixPreset(
        preset: MixPreset,
        mediaByUri: Map<String, LocalMediaItem>
    ): PresetRestoreResult {
        val available = persistence.load().mediaLookup(mediaByUri.values.toList()) + mediaByUri
        var hasPrimary = false
        var overlays = 0
        var skippedOverlays = 0
        val resolved = preset.tracks.mapNotNull { snap ->
            val item = available[snap.mediaUri] ?: return@mapNotNull null
            if (snap.isPrimary && hasPrimary) return@mapNotNull null
            if (snap.isPrimary) hasPrimary = true
            else if (MixerMath.remainingOverlaySlots(overlays) == 0) {
                skippedOverlays++
                return@mapNotNull null
            } else overlays++
            snap to item
        }
        val missing = preset.tracks.size - resolved.size - skippedOverlays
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
                    resumePosition = persistence::playbackBookmark,
                    onAutoAdvance = ::guardAutoAdvance
                )
                staged.add(channel to snap.wasPlaying)
                channel.setAbLoop(snap.abLoop)
                channel.setVolumePercent(snap.volumePercent)
                channel.setSpeed(snap.speed)
                channel.setLoopMode(snap.loopMode)
                channel.setMuted(snap.muted)
                channel.setSolo(snap.solo)
                channel.applyStereoConfig(globalMonoDownmix, globalStereoBalance)
            }
        } catch (_: Exception) {
            staged.forEach { it.first.release() }
            gateState.value = PlaybackGate.OverlayCreationFailed
            return PresetRestoreResult(0, missing, PlaybackGate.OverlayCreationFailed)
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
        primaryTrackGeneration++
        overlayChannels.clear()
        overlayChannels.addAll(staged.map { it.first }.filterNot { it.isPrimary })
        overlayCounter = overlayChannels.size
        old.forEach {
            guard.forget(it.trackId)
            awaitingService.remove(it.trackId)
            it.release()
        }
        soloPausedIds.clear()
        val anyRestoredSolo = staged.any { it.first.isSolo }
        val startIds = if (anyRestoredSolo) {
            soloPausedIds.addAll(
                staged.zip(resolved)
                    .filter { (pair, res) -> !pair.first.isSolo && (pair.second || res.first.pausedBySolo) }
                    .map { it.first.first.trackId }
            )
            staged.filter { it.second && it.first.isSolo }.map { it.first.trackId }.toSet()
        } else {
            staged.filter { it.second }.map { it.first.trackId }.toSet()
        }
        reapplyAllEffectiveGains()
        val outcome = requestPlayback(startIds)
        abandonIfIdle()
        publishState()
        return PresetRestoreResult(staged.size, missing, outcome, skippedOverlays)
    }

    // ==================== EFFECTIVE LISTENING STATS ====================

    private fun updateLedger() {
        val channels = allChannels()
        val persisted = persistence.load()
        val live = mutableSetOf<ListeningLedger.Occurrence>()
        val audible = mutableSetOf<ListeningLedger.Occurrence>()
        for (ch in channels) {
            val canonicalUri = persisted.canonicalUri(ch.currentMedia.uri)
            val key = ListeningLedger.Occurrence(ch.trackId, ch.occurrence, canonicalUri)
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
                isMuted = ch.isMuted || guard.isAutoMuted(ch.trackId),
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
                isMuted = v.isMuted || guard.isAutoMuted(v.trackId),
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
        gateState.value = PlaybackGate.Allowed
    }

    @Suppress("UNUSED_PARAMETER")
    fun confirmSpeakerRequest(id: Long): PlaybackGate = gateState.value

    private fun selectedRoute() = AudioOutputGuard.selection(context,
        allChannels().filter { it.player.isPlaying }.mapNotNull { it.routedType })

    internal fun checkActiveRoute() {
        val settings = persistence.loadedSettings ?: return
        if (!released) syncRoute(selectedRoute(), settings.speakerGuardMode)
    }

    private fun syncRoute(selection: RouteSelection, mode: SpeakerGuardMode, continuing: TrackChannel? = null): Boolean {
        val route = selection.route
        val active = allChannels().filter { it == continuing || it.wantsPlayback() || it.trackId in waiting }
        val unmuted = active.filterNot { it.isMuted }.mapTo(hashSetOf()) { it.trackId }
        val change = guard.observe(route, mode, unmuted, selection.deviceIds)
        if (route == OutputRoute.PRIVATE_HEADSET && gateState.value == PlaybackGate.BlockedHeadphonesOnly) {
            dismissSpeakerRequest()
        }
        if (change == PlaybackGuardState.Change.PAUSE ||
            (mode == SpeakerGuardMode.HEADPHONES_ONLY && route != OutputRoute.PRIVATE_HEADSET && active.isNotEmpty())
        ) {
            pauseAll()
            return false
        }
        if (change == PlaybackGuardState.Change.REFRESH_GAIN) {
            reapplyAllEffectiveGains()
            publishState()
        }
        return true
    }

    private fun block(outcome: PlaybackGate, channels: List<TrackChannel>): PlaybackGate {
        val ids = channels.map { it.trackId }.toSet()
        waiting.removeAll(ids)
        awaitingService.keys.removeAll(ids)
        pauseSpecificChannels(ids)
        ids.forEach(guard::forget)
        gateState.value = outcome
        publishState()
        return outcome
    }

    private fun applyGuard(
        channels: List<TrackChannel>,
        route: OutputRoute,
        mode: SpeakerGuardMode,
        alreadyChecked: Set<String> = emptySet()
    ): PlaybackGate {
        val targets = channels.mapTo(hashSetOf()) { it.trackId }
        val gate = AudioOutputGuard.gate(route, mode, SpeakerRequest(++nextRequestId, targets))
        val manual = channels.filter { it.isMuted }.mapTo(hashSetOf()) { it.trackId }
        val outcome = guard.start(gate, manual, alreadyChecked)
        // Apply both layers before a renderer can start.
        if (outcome.isAllowed) reapplyAllEffectiveGains()
        return outcome
    }

    // Media3 advances audio playlists within the existing service and focus session.
    private fun guardAutoAdvance(channel: TrackChannel) {
        if (released || channel !in audioChannels()) return
        val route = selectedRoute()
        val mode = persistence.load().settings.speakerGuardMode
        if (!syncRoute(route, mode) || !channel.wantsPlayback()) return
        val outcome = applyGuard(listOf(channel), route.route, mode, guard.checkedForAdvance(channel.trackId))
        if (!outcome.isAllowed) block(outcome, listOf(channel))
    }

    private fun requestPlayback(
        ids: Set<String>,
        autoAdvance: Boolean = false,
        userInitiated: Boolean = !autoAdvance,
        preserveManualOverrides: Boolean = autoAdvance
    ): PlaybackGate {
        // Replacing a stale focus request also invalidates its pending gain callback.
        val channels = validTargets(if (userInitiated && audioFocusCoordinator.focusBlocked) ids + waiting else ids)
        if (channels.isEmpty()) return PlaybackGate.Allowed
        val route = selectedRoute()
        val mode = persistence.load().settings.speakerGuardMode
        val continuing = if (autoAdvance) channels.single() else null
        val safe = syncRoute(route, mode, continuing)
        if (continuing != null && !safe) return PlaybackGate.Allowed
        val checked = if (preserveManualOverrides) {
            guard.checkedOverrides(channels.map { it.trackId })
        } else emptySet()
        val outcome = applyGuard(channels, route.route, mode, checked)
        if (!outcome.isAllowed) return block(outcome, channels)
        dismissSpeakerRequest()
        val batch = channels.associate { ch ->
            ch.trackId to Target(ch, ch.occurrence, route, mode, userInitiated)
        }
        if (foreground.enqueue(batch, userInitiated)) {
            try {
                context.startForegroundService(Intent(context, PlaybackForegroundService::class.java)
                    .setAction(PlaybackForegroundService.PREPARE_PLAYBACK))
            } catch (_: RuntimeException) { return foregroundFailed() }
        }
        publishState()
        return outcome
    }

    internal fun foregroundFailed(): PlaybackGate {
        val targets = foreground.finish().keys
        restorePendingResumeSnapshotIfNeeded()
        return block(PlaybackGate.ForegroundUnavailable, validTargets(targets))
    }

    private fun restorePendingResumeSnapshotIfNeeded() {
        val pending = pendingResumeSnapshot ?: return
        pendingResumeSnapshot = null
        if (globalPauseSnapshot == null) {
            val existing = allChannels().mapTo(hashSetOf()) { it.trackId }
            val valid = pending.intersect(existing)
            if (valid.isNotEmpty()) globalPauseSnapshot = valid
        }
    }

    /** Called on main after startForeground returned successfully. Recheck route, identity and video eligibility. */
    internal fun foregroundReady() {
        val mode = persistence.loadedSettings?.speakerGuardMode ?: run {
            // A cold service restart has no pending playback request.
            foreground.finish()
            return
        }
        val route = selectedRoute()
        // A disconnect while the service was starting must cancel the batch before it is copied.
        syncRoute(route, mode)
        val batch = foreground.finish()
        val channels = validTargets(batch.keys.intersect(waiting)).filter { ch ->
            val pending = batch.getValue(ch.trackId)
            pending.channel === ch && pending.serial == ch.occurrence
        }
        waiting.removeAll(batch.keys)
        if (channels.isEmpty()) { publishState(); return }
        val targets = channels.map { it.trackId }.toSet()
        // Preserve manual overrides only for the same request, actual output devices and policy.
        val checked = targets.filterTo(hashSetOf()) { id ->
            val pending = batch.getValue(id)
            pending.route == route && pending.mode == mode
        }
        val outcome = applyGuard(channels, route.route, mode, checked)
        if (!outcome.isAllowed) { block(outcome, channels); return }
        val userInitiated = targets.any { batch.getValue(it).userInitiated }
        when (audioFocusCoordinator.requestFocusIfNeeded(userInitiated)) {
            AppAudioFocusCoordinator.Decision.GRANTED -> {
                pendingResumeSnapshot = null
                targets.forEach { lastActiveTickByTrack[it] = ++activeTickCounter }
                resumeSpecificChannels(targets)
            }
            AppAudioFocusCoordinator.Decision.WAIT -> { waiting.addAll(targets); pauseSpecificChannels(targets) }
            AppAudioFocusCoordinator.Decision.DENIED -> {
                restorePendingResumeSnapshotIfNeeded()
                block(PlaybackGate.FocusDenied, channels)
            }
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
        lastActiveTickByTrack[ch.trackId] = ++activeTickCounter
        val owner = allChannels().lastOrNull { it.currentMedia.uri == ch.currentMedia.uri && it.wantsPlayback() } ?: ch
        position(owner)?.let { persistence.enqueuePositions(mapOf(it)) }
    }

    fun persistAllResumePositions() {
        val ordered = allChannels()
            .filter { it.player.playbackState != androidx.media3.common.Player.STATE_ENDED }
            .sortedWith(compareBy<TrackChannel> { it.wantsPlayback() }.thenBy { lastActiveTickByTrack[it.trackId] ?: 0L })
        persistence.enqueuePositions(ordered.mapNotNull(::position).toMap())
    }

    private fun persistPositions(targetIds: Set<String>) {
        if (targetIds.isEmpty()) return
        targetIds.forEach { lastActiveTickByTrack[it] = ++activeTickCounter }
        persistence.enqueuePositions(positionsOf(targetIds))
    }

    private fun positionsOf(targetIds: Set<String>): Map<String, Long> =
        allChannels()
            .filter { it.trackId in targetIds }
            .sortedBy { lastActiveTickByTrack[it.trackId] ?: 0L }
            .mapNotNull(::position)
            .toMap()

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
                queue = video.queue,
                queueIndex = video.index,
                loopMode = video.loopMode,
                videoWidth = ch.videoWidth.takeIf { it > 0 } ?: s.media.effectiveVideoWidth,
                videoHeight = ch.videoHeight.takeIf { it > 0 } ?: s.media.effectiveVideoHeight,
                isAutoMutedByGuard = s.isAutoMutedByGuard,
                isPlaying = s.isPlaying,
                isAudible = s.isAudible,
                playWhenReady = s.playWhenReady,
                isBuffering = s.isBuffering,
                positionMs = s.positionMs,
                durationMs = s.durationMs,
                volumePercent = s.volumePercent,
                speed = video.baseSpeed,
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

    private fun snapshot(channel: TrackChannel) = guard.snapshot(channel.snapshot(), channel.trackId in waiting)

    fun release() {
        if (released) return
        flushListeningStats()
        released = true
        context.unregisterReceiver(becomingNoisyReceiver)
        routeManager.unregisterAudioDeviceCallback(routeCallback)
        foreground.destroyed()
        dismissSpeakerRequest()
        scope.cancel()
        duckMultiplier = 1f
        sleepFadeMultiplier = 1f
        sleepTimerDeadlineElapsedMs = null
        overlayCounter = 0
        globalPauseSnapshot = null
        pendingResumeSnapshot = null
        soloPausedIds.clear()
        lastActiveTickByTrack.clear()
        persistAllResumePositions()
        flushListeningStats()
        audioFocusCoordinator.release()
        ledger.observe(SystemClock.elapsedRealtime(), System.currentTimeMillis(), emptySet(), emptySet())
        writeLedger(emptyMap())
        allChannels().forEach {
            guard.forget(it.trackId)
            it.release()
        }
        video = VideoPlayback()
        primaryChannel = null
        primaryTrackGeneration++
        overlayChannels.clear()
        videoChannel = null
        _uiState.value = MixerUiState()
    }

    companion object {
        const val PRIMARY_TRACK_ID = "primary_track"
        const val VIDEO_TRACK_ID = "video_track"
    }
}

internal fun canRestorePrimaryTrack(
    hasPrimary: Boolean,
    mementoGeneration: Long?,
    currentGeneration: Long
): Boolean = !hasPrimary && (mementoGeneration == null || mementoGeneration == currentGeneration)

internal data class CapturedMixPreset(val preset: MixPreset, val remoteMedia: Map<String, LocalMediaItem>)

internal fun captureMixPreset(
    name: String,
    tracks: List<TrackState>,
    paused: Set<String>,
    waiting: Set<String>,
    soloPaused: Set<String> = emptySet()
): CapturedMixPreset? {
    if (tracks.isEmpty()) return null
    val remote = mutableMapOf<String, LocalMediaItem>()
    val snapshots = tracks.map { snap ->
        for (item in snap.queue) if (item.isWebDav) remote[item.uri] = item
        if (snap.media.isWebDav) remote[snap.media.uri] = snap.media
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
            abLoop = snap.abLoop,
            inPauseSnapshot = snap.trackId in paused,
            wasPlaying = snap.playWhenReady || snap.trackId in waiting,
            pausedBySolo = snap.trackId in soloPaused
        )
    }
    return CapturedMixPreset(MixPreset(name = name.trim().ifBlank { "未命名混音场景" }, tracks = snapshots), remote)
}
