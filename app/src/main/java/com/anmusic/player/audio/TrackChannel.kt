package com.anmusic.player.audio

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import kotlin.math.roundToInt
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.anmusic.player.model.AbLoopRange
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.LoopMode
import com.anmusic.player.model.TrackState

internal inline fun retryPlayback(
    state: Int, hasError: Boolean, clearError: () -> Unit, restart: () -> Unit, prepare: () -> Unit
) {
    val needsPrepare = state == Player.STATE_IDLE || hasError
    if (needsPrepare || state == Player.STATE_ENDED) clearError()
    if (state == Player.STATE_ENDED) restart()
    if (needsPrepare) prepare()
}

internal fun videoDimensions(width: Int, height: Int, pixelRatio: Float, rotation: Int): Pair<Int, Int> {
    val displayWidth = (width * pixelRatio).roundToInt()
    return if (rotation % 180 != 0) height to displayWidth else displayWidth to height
}

/**
 * Encapsulates a single independent Media3 ExoPlayer channel.
 * - handleAudioFocus = false (internal channels NEVER interrupt each other)
 * - Custom GainAudioProcessor for 101%..200% boost + global Mono downmix + L/R balance
 * - WebDAV-aware DataSource.Factory for seamless local & OpenList/AList streaming
 * - Per-track A-B loop support
 */
@UnstableApi
class TrackChannel(
    context: Context,
    dataSourceFactory: DataSource.Factory,
    val trackId: String,
    val isPrimary: Boolean,
    var label: String,
    val audioOnly: Boolean,
    initialMedia: LocalMediaItem,
    initialQueue: List<LocalMediaItem> = listOf(initialMedia),
    initialQueueIndex: Int = 0,
    private val onStateChanged: () -> Unit,
    private val onRouteChanged: () -> Unit,
    initialPositionMs: Long = 0L,
    private val onCompleted: (String) -> Unit = {},
    private val resumePosition: (String) -> Long = { 0L },
    private val onAutoAdvance: (TrackChannel) -> Unit = {}
) {
    private val gainProcessor = GainAudioProcessor()

    @Volatile private var outputTrack: android.media.AudioTrack? = null
    private val routeListener = android.media.AudioRouting.OnRoutingChangedListener { onRouteChanged() }
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    val routedType: Int? get() = runCatching { outputTrack?.routedDevice?.type }.getOrNull()

    val player: ExoPlayer

    var queue: List<LocalMediaItem> = initialQueue.ifEmpty { listOf(initialMedia) }
        private set
    var queueIndex: Int = initialQueueIndex.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
        private set
    var currentMedia: LocalMediaItem = queue[queueIndex]
        private set

    var videoWidth: Int = 0
        private set
    var videoHeight: Int = 0
        private set
    var volumePercent: Int = 100
        private set
    var speed: Float = 1.0f
        private set
    var loopMode: LoopMode = if (isPrimary) LoopMode.LIST else LoopMode.ONE
        private set
    var isMuted: Boolean = false
        private set
    var isSolo: Boolean = false
        private set
    var abLoop: AbLoopRange? = null
        private set
    var errorMessage: String? = null
        private set

    private companion object { val serials = java.util.concurrent.atomic.AtomicLong() }
    var occurrence = 0L
        private set
    private var endedSession = false
    private var loopMessage: androidx.media3.exoplayer.PlayerMessage? = null
    val rendersAudio get() = player.isPlaying && player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) && player.volume > 0f

    init {
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                ctx: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                @Suppress("DEPRECATION")
                val pcmSink = DefaultAudioSink.Builder(ctx)
                    .setAudioTrackProvider { config, attributes, sessionId, trackContext ->
                        DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, sessionId, trackContext)
                            .also { track ->
                                outputTrack?.removeOnRoutingChangedListener(routeListener)
                                outputTrack = track
                                track.addOnRoutingChangedListener(routeListener, mainHandler)
                            }
                    }
                    .setAudioProcessors(arrayOf(gainProcessor))
                    .build()
                return object : ForwardingAudioSink(pcmSink) {
                    override fun supportsFormat(format: Format) =
                        format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)

                    override fun getFormatSupport(format: Format) =
                        if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
                        else AudioSink.SINK_FORMAT_UNSUPPORTED

                    override fun getFormatOffloadSupport(format: Format) =
                        AudioOffloadSupport.DEFAULT_UNSUPPORTED
                }
            }
        }

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(if (audioOnly) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        player = ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setHandleAudioBecomingNoisy(false)
            .build()

        try {
            initializePlayer(initialPositionMs)
        } catch (failure: Exception) {
            release()
            throw failure
        }
    }

    private fun initializePlayer(initialPositionMs: Long) {
        if (audioOnly) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .build()
        }

        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                @Suppress("DEPRECATION")
                val (width, height) = videoDimensions(videoSize.width, videoSize.height,
                    videoSize.pixelWidthHeightRatio, videoSize.unappliedRotationDegrees)
                videoWidth = width
                videoHeight = height
                onStateChanged()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                onStateChanged()
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) = onStateChanged()

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    errorMessage = null
                    if (validateLoop(abLoop, player.duration) != LoopResult.APPLIED) setAbLoop(null)
                }
                if (playbackState == Player.STATE_ENDED) {
                    val range = abLoop
                    if (range?.isActive == true && player.playWhenReady) player.seekTo(queueIndex, range.startMs)
                    else {
                        // Clear playWhenReady on audio tracks so seeking after natural completion
                        // cannot auto-resume past guards/focus; video completion handles its own loop/pause.
                        endedSession = true
                        if (audioOnly) player.playWhenReady = false
                        onCompleted(currentMedia.uri)
                    }
                }
                onStateChanged()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val idx = player.currentMediaItemIndex
                if (idx in queue.indices) {
                    val natural = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
                    val range = abLoop
                    if (range?.isActive == true && natural) {
                        player.seekTo(queueIndex, range.startMs)
                        return
                    }
                    if (!natural && idx == queueIndex) {
                        onStateChanged()
                        return
                    }
                    occurrence = serials.incrementAndGet()
                    val leaving = currentMedia
                    queueIndex = idx
                    currentMedia = queue[idx]
                    clearLoop()
                    if (natural) {
                        if (currentMedia.uri != leaving.uri && player.playWhenReady) onAutoAdvance(this@TrackChannel)
                        onCompleted(leaving.uri)
                        val start = resumePosition(currentMedia.uri)
                        if (start > 0L) player.seekTo(idx, start)
                    }
                }
                onStateChanged()
            }

            override fun onPlayerError(error: PlaybackException) {
                errorMessage = "无法播放此文件（${error.errorCodeName}）"
                onStateChanged()
            }
        })

        applyLoopMode(loopMode)
        loadQueue(queue, queueIndex, startPositionMs = initialPositionMs)
    }

    fun loadQueue(
        newQueue: List<LocalMediaItem>,
        startIndex: Int,
        startPositionMs: Long = 0L
    ) {
        if (newQueue.isEmpty()) return
        endedSession = false
        occurrence = serials.incrementAndGet()
        videoWidth = 0
        videoHeight = 0
        queue = newQueue
        queueIndex = startIndex.coerceIn(0, queue.lastIndex)
        currentMedia = queue[queueIndex]
        clearLoop()
        errorMessage = null

        val items = queue.map { item ->
            MediaItem.Builder()
                .setUri(Uri.parse(item.uri))
                .setMediaId(item.id)
                .build()
        }
        player.pause()
        player.setMediaItems(items, queueIndex, startPositionMs.coerceAtLeast(0L))
        player.playbackParameters = PlaybackParameters(speed, 1.0f)
        player.prepare()
        onStateChanged()
    }

    fun switchToQueueIndex(index: Int, resumePosMs: Long = 0L) {
        if (index !in queue.indices) return
        endedSession = false
        occurrence = serials.incrementAndGet()
        queueIndex = index
        currentMedia = queue[index]
        clearLoop()
        errorMessage = null
        player.seekTo(index, resumePosMs.coerceAtLeast(0L))
        onStateChanged()
    }

    fun play() {
        var restarted = false
        retryPlayback(player.playbackState, player.playerError != null,
            clearError = { errorMessage = null },
            restart = {
                restarted = true
                occurrence = serials.incrementAndGet()
                player.seekTo(abLoop?.startMs ?: 0L)
            },
            prepare = { player.prepare() }
        )
        if (endedSession) {
            endedSession = false
            if (!restarted) occurrence = serials.incrementAndGet()
        }
        player.playWhenReady = true
        onStateChanged()
    }

    fun pause() {
        player.playWhenReady = false
        onStateChanged()
    }

    fun restartForLoop() {
        occurrence = serials.incrementAndGet()
        seekTo(0L)
    }

    fun seekTo(positionMs: Long) {
        val dur = player.duration.takeIf { it > 0 } ?: currentMedia.durationMs
        val target = if (dur > 0) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        if (abLoop?.let { it.isActive && (target < it.startMs || target >= it.endMs!!) } == true) setAbLoop(null)
        player.seekTo(target)
        onStateChanged()
    }

    fun seekBy(deltaMs: Long) {
        seekTo(player.currentPosition + deltaMs)
    }

    fun setSpeed(newSpeed: Float) {
        speed = newSpeed.coerceIn(MixerMath.MIN_SPEED, MixerMath.MAX_SPEED)
        player.playbackParameters = PlaybackParameters(speed, 1.0f)
        onStateChanged()
    }

    fun setVolumePercent(percent: Int) {
        volumePercent = percent.coerceIn(MixerMath.MIN_VOLUME_PERCENT, MixerMath.MAX_VOLUME_PERCENT)
    }

    fun setMuted(muted: Boolean) {
        isMuted = muted
    }

    fun setSolo(solo: Boolean) {
        isSolo = solo
    }

    fun setLoopMode(mode: LoopMode) {
        loopMode = mode
        applyLoopMode(mode)
        onStateChanged()
    }

    private fun clearLoop() {
        loopMessage?.cancel()
        loopMessage = null
        abLoop = null
    }

    fun setAbLoop(range: AbLoopRange?): LoopResult {
        val validation = validateLoop(range, player.duration.takeIf { it > 0 } ?: currentMedia.durationMs)
        if (validation != LoopResult.APPLIED) return validation
        clearLoop()
        abLoop = range
        if (range != null && range.isActive) {
            loopMessage = player.createMessage { _, _ ->
                if (abLoop === range && player.playWhenReady) player.seekTo(queueIndex, range.startMs)
            }.setPosition(queueIndex, range.endMs!!).setLooper(player.applicationLooper).setDeleteAfterDelivery(false).send()
            val pos = player.currentPosition
            if (pos < range.startMs || pos >= range.endMs) {
                player.seekTo(range.startMs)
            }
        }
        onStateChanged()
        return LoopResult.APPLIED
    }

    fun enforceAbLoopIfNeeded() {
        val range = abLoop ?: return
        val end = range.endMs ?: return
        if (!range.isActive) return
        if (player.isPlaying && player.currentPosition >= end) {
            player.seekTo(range.startMs)
        }
    }

    fun applyStereoConfig(monoDownmix: Boolean, stereoBalance: Float) {
        gainProcessor.setStereoConfig(monoDownmix, stereoBalance)
    }

    private fun applyLoopMode(mode: LoopMode) {
        player.repeatMode = when (mode) {
            LoopMode.NONE -> Player.REPEAT_MODE_OFF
            LoopMode.ONE -> Player.REPEAT_MODE_ONE
            LoopMode.LIST -> Player.REPEAT_MODE_ALL
        }
    }

    fun applyEffectiveGain(effectiveGain: Float) {
        val clamped = effectiveGain.coerceIn(0f, 2f)
        if (clamped <= 1.0f) {
            player.volume = clamped
            gainProcessor.setGain(1.0f)
        } else {
            player.volume = 1.0f
            gainProcessor.setGain(clamped)
        }
    }

    fun wantsPlayback(): Boolean =
        player.playWhenReady && player.playerError == null && player.playbackState != Player.STATE_ENDED

    fun snapshot(): TrackState {
        val rawDuration = player.duration
        val resolvedDuration = if (rawDuration > 0L && rawDuration != C.TIME_UNSET) {
            rawDuration
        } else {
            currentMedia.durationMs
        }
        return TrackState(
            trackId = trackId,
            isPrimary = isPrimary,
            label = label,
            media = currentMedia,
            queue = queue,
            queueIndex = queueIndex,
            isPlaying = player.isPlaying,
            isAudible = rendersAudio,
            playWhenReady = wantsPlayback(),
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = resolvedDuration,
            volumePercent = volumePercent,
            speed = speed,
            loopMode = loopMode,
            isMuted = isMuted,
            isSolo = isSolo,
            isBuffering = player.playbackState == Player.STATE_BUFFERING,
            errorMessage = errorMessage,
            abLoop = abLoop
        )
    }

    fun release() {
        try {
            clearLoop()
            outputTrack?.removeOnRoutingChangedListener(routeListener)
        } finally {
            outputTrack = null
            player.release()
        }
    }
}
