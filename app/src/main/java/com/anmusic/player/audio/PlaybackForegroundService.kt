package com.anmusic.player.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.anmusic.player.AnMusicApp
import com.anmusic.player.MainActivity
import com.anmusic.player.data.AppPersistenceRepository
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal inline fun sanitizeMediaNotification(
    playWhenReady: Boolean,
    flags: Int,
    clearDeleteIntent: () -> Unit,
    setFlags: (Int) -> Unit
) {
    if (playWhenReady) {
        clearDeleteIntent()
        setFlags(flags or Notification.FLAG_ONGOING_EVENT)
    }
}

internal fun resolvePreparePlaybackTitle(mask: AppPersistenceRepository.PrivacyMask): String =
    if (mask.enabled) mask.title.trim().ifBlank { "专注白噪音" } else "AnMusic"

internal inline fun handleSessionStop(
    pauseAll: () -> Unit,
    detachSession: () -> Unit,
    stopService: () -> Unit
) {
    pauseAll()
    detachSession()
    stopService()
}

/**
 * Media3 MediaSessionService backing background playback, lockscreen controls,
 * notification media card, Bluetooth headset buttons, and lockscreen privacy masking.
 */
@UnstableApi
class PlaybackForegroundService : MediaSessionService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaSession: MediaSession? = null
    private var sessionContentIntent: PendingIntent? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as AnMusicApp
        val engine = app.playbackEngine
        val proxyPlayer = GlobalControlSessionPlayer(
            looper = Looper.getMainLooper(),
            engine = engine,
            persistence = app.persistenceRepository
        ) {
            handleSessionStop(
                pauseAll = engine::pauseAll,
                detachSession = { mediaSession?.let(::removeSession) },
                stopService = ::pauseAllPlayersAndStopSelf
            )
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        sessionContentIntent = sessionActivity

        val baseProvider = DefaultMediaNotificationProvider(this)
        setMediaNotificationProvider(object : MediaNotification.Provider {
            private fun sanitize(
                session: MediaSession,
                mediaNotification: MediaNotification
            ): MediaNotification {
                // OEM SystemUIs (e.g. MIUI/HyperOS) may cancel a MediaStyle shade row with
                // REASON_CANCEL while migrating/updating the player card. Suppress deleteIntent
                // and keep FLAG_ONGOING_EVENT while playback is active so that cancel cannot
                // dispatch a spurious KEYCODE_MEDIA_STOP.
                sanitizeMediaNotification(
                    playWhenReady = session.player.playWhenReady,
                    flags = mediaNotification.notification.flags,
                    clearDeleteIntent = { mediaNotification.notification.deleteIntent = null },
                    setFlags = { mediaNotification.notification.flags = it }
                )
                return mediaNotification
            }

            override fun createNotification(
                mediaSession: MediaSession,
                customLayout: ImmutableList<CommandButton>,
                actionFactory: MediaNotification.ActionFactory,
                onNotificationChangedCallback: MediaNotification.Provider.Callback
            ): MediaNotification {
                val wrappedCallback = MediaNotification.Provider.Callback { updated ->
                    onNotificationChangedCallback.onNotificationChanged(sanitize(mediaSession, updated))
                }
                return sanitize(
                    mediaSession,
                    baseProvider.createNotification(
                        mediaSession,
                        customLayout,
                        actionFactory,
                        wrappedCallback
                    )
                )
            }

            override fun handleCustomCommand(
                session: MediaSession,
                action: String,
                extras: Bundle
            ): Boolean = baseProvider.handleCustomCommand(session, action, extras)

            override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
                baseProvider.notificationChannelInfo
        })

        mediaSession = MediaSession.Builder(this, proxyPlayer)
            .setSessionActivity(sessionActivity)
            .build().also(::addSession)

        serviceScope.launch {
            app.persistenceRepository.privacyMask.drop(1).collect {
                proxyPlayer.refreshFromEngine()
                triggerNotificationUpdate()
            }
        }
        serviceScope.launch {
            engine.uiState.map { it.sessionSnapshot() }.distinctUntilChanged().drop(1).collect {
                proxyPlayer.refreshFromEngine()
            }
        }
    }

    companion object {
        const val PREPARE_PLAYBACK = "com.anmusic.player.PREPARE_PLAYBACK"
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val result = super.onStartCommand(intent, flags, startId)
        if (intent?.action == PREPARE_PLAYBACK) {
            val app = application as AnMusicApp
            val channel = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
            try {
                getSystemService(NotificationManager::class.java).createNotificationChannel(
                    NotificationChannel(channel, "正在播放", NotificationManager.IMPORTANCE_LOW)
                )
                val title = resolvePreparePlaybackTitle(app.persistenceRepository.privacyMask.value)
                val builder = Notification.Builder(this, channel)
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle(title)
                    .setOnlyAlertOnce(true)
                    .setOngoing(true)
                sessionContentIntent?.let(builder::setContentIntent)
                mediaSession?.let { session ->
                    builder.setStyle(Notification.MediaStyle().setMediaSession(session.platformToken))
                }
                startForeground(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, builder.build())
            } catch (_: RuntimeException) {
                app.playbackEngine.foregroundFailed()
                mediaSession?.let(::removeSession)
                pauseAllPlayersAndStopSelf()
                return result
            }
            app.playbackEngine.foregroundReady()
            if (!app.playbackEngine.uiState.value.hasPlayIntent) {
                // Detach session and disable Media3's user-engaged timeout so pending
                // startSelfIntent / PlayerInfoChanged messages cannot resurrect the FGS.
                mediaSession?.let(::removeSession)
                pauseAllPlayersAndStopSelf()
            } else {
                mediaSession?.let { if (it !in sessions) addSession(it) }
                triggerNotificationUpdate()
            }
        }
        return result
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val engine = (application as AnMusicApp).playbackEngine
        if (!engine.uiState.value.hasPlayIntent) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        mediaSession?.release()
        mediaSession = null
        (application as AnMusicApp).playbackEngine.onServiceDestroyed()
        super.onDestroy()
    }

    private class GlobalControlSessionPlayer(
        looper: Looper,
        private val engine: MultiTrackPlaybackEngine,
        private val persistence: AppPersistenceRepository,
        private val stopSession: () -> Unit
    ) : SimpleBasePlayer(looper) {

        fun refreshFromEngine() {
            invalidateState()
        }

        override fun getState(): State {
            val ui = engine.uiState.value.sessionSnapshot()
            val mask = persistence.privacyMask.value
            val activeCount = ui.activeTrackCount
            val masked = mask.enabled
            val title = if (masked) mask.title.trim().ifBlank { "专注白噪音" } else ui.representativeTitle
            val audibleVideo = ui.videoAudible
            val playingCount = ui.audibleAudioCount + if (audibleVideo) 1 else 0
            val subtitle = if (masked) {
                when {
                    activeCount <= 0 -> "未在播放"
                    ui.anyMediaPlaying -> "正在播放"
                    ui.hasPlayIntent -> "准备播放"
                    else -> "已暂停"
                }
            } else {
                when {
                    activeCount <= 0 -> "未在播放"
                    ui.anyMediaPlaying -> "共 $playingCount 轨同步播放中（总计 $activeCount 轨）"
                    ui.hasPlayIntent -> "等待播放（$activeCount 轨）"
                    else -> "已全部暂停（$activeCount 轨）"
                }
            }

            val commandsBuilder = Player.Commands.Builder()
                .addAll(
                    Player.COMMAND_PLAY_PAUSE,
                    Player.COMMAND_STOP,
                    Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_METADATA
                )
            if (ui.canSkipPrimary) {
                commandsBuilder.addAll(
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
                )
            }
            val commands = commandsBuilder.build()

            val playbackState = when {
                ui.anyMediaPlaying -> Player.STATE_READY
                ui.hasPlayIntent || ui.videoBuffering || ui.audioBuffering -> Player.STATE_BUFFERING
                ui.hasHealthyAudio || ui.hasHealthyVideo -> Player.STATE_READY
                else -> Player.STATE_IDLE
            }

            val builder = State.Builder()
                .setAvailableCommands(commands)
                .setPlayWhenReady(ui.hasPlayIntent, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(playbackState)

            if (activeCount > 0) {
                val metadata = MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(subtitle)
                    .setDisplayTitle(title)
                    .setSubtitle(subtitle)
                    .build()

                val mediaItem = MediaItem.Builder()
                    .setMediaId("anmusic_global_mix")
                    .setMediaMetadata(metadata)
                    .build()

                val itemData = MediaItemData.Builder("anmusic_global_mix")
                    .setMediaItem(mediaItem)
                    .setMediaMetadata(metadata)
                    .setIsDynamic(true)
                    .build()

                builder.setPlaylist(listOf(itemData))
                builder.setCurrentMediaItemIndex(0)
            } else {
                builder.setPlaylist(emptyList())
            }

            return builder.build()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            if (!playWhenReady) {
                engine.pauseAll()
                return Futures.immediateVoidFuture()
            }
            return gateFuture(engine.resumeAll())
        }

        override fun handleSeek(
            mediaItemIndex: Int,
            positionMs: Long,
            seekCommand: @Player.Command Int
        ): ListenableFuture<*> {
            val outcome = when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> engine.primaryNext()
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> engine.primaryPrevious()
                else -> PlaybackGate.Allowed
            }
            return gateFuture(outcome)
        }

        private fun gateFuture(result: PlaybackGate): ListenableFuture<*> =
            if (result.isAllowed) Futures.immediateVoidFuture()
            else Futures.immediateFailedFuture<Void>(IllegalStateException("Playback needs a safe route or foreground authorization"))

        override fun handleStop(): ListenableFuture<*> {
            stopSession()
            return Futures.immediateVoidFuture()
        }
    }
}
