package com.anmusic.player.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRouter
import android.os.Build
import com.anmusic.player.model.SpeakerGuardMode
import com.anmusic.player.model.TrackState

enum class OutputRoute { PRIVATE_HEADSET, SPEAKER, AMBIGUOUS_EXTERNAL }
internal data class RouteSelection(val route: OutputRoute, val deviceIds: Set<Int>)
data class SpeakerRequest(val id: Long, val trackIds: Set<String>)
sealed interface PlaybackGate {
    data object Allowed : PlaybackGate
    data class AllowedAutoMuted(val trackIds: Set<String>) : PlaybackGate
    data object BlockedHeadphonesOnly : PlaybackGate
    data class RequiresSpeakerConfirmation(val request: SpeakerRequest) : PlaybackGate
    data object ForegroundUnavailable : PlaybackGate
    data object FocusDenied : PlaybackGate
    data object OverlayLimitReached : PlaybackGate
    data object OverlayCreationFailed : PlaybackGate
}

object AudioOutputGuard {
    fun classify(types: List<Int>, @Suppress("UNUSED_PARAMETER") allOutputTypes: List<Int> = emptyList()): OutputRoute {
        if (types.any { it == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || it == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE ||
                it == AudioDeviceInfo.TYPE_BLE_SPEAKER }) return OutputRoute.SPEAKER
        // Classic Bluetooth A2DP cannot prove private headset output (car stereos, Bluetooth
        // speakers, and unrelated paired headsets can all expose SCO simultaneously).
        if (types.isNotEmpty() && types.all { it in privateTypes }) return OutputRoute.PRIVATE_HEADSET
        return OutputRoute.AMBIGUOUS_EXTERNAL
    }
    private val privateTypes = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)

    // API 26–32 before rendering: built-in outputs are always enumerated, even with a headset.
    internal fun classifyIdleOutputs(types: List<Int>, remote: Boolean): OutputRoute {
        if (remote) return OutputRoute.AMBIGUOUS_EXTERNAL
        val external = types.filterNot {
            it == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || it == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE ||
                it == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE || it == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }
        return if (external.isEmpty()) classify(types) else classify(external, types)
    }

    internal fun legacyRoute(renderingTypes: List<Int>, outputs: List<Int>, remote: () -> Boolean): OutputRoute =
        if (renderingTypes.isEmpty()) classifyIdleOutputs(outputs, remote()) else classify(renderingTypes, outputs)

    internal fun selection(context: Context, renderingTypes: List<Int> = emptyList()): RouteSelection {
        val am = context.getSystemService(AudioManager::class.java)
        return try {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val types = outputs.map { it.type }
            if (Build.VERSION.SDK_INT >= 33) {
                val devices = am.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                RouteSelection(classify(devices.map { it.type }, types), devices.map { it.id }.toSet())
            } else {
                val selected = legacyRoute(renderingTypes, types) {
                    val route = context.getSystemService(MediaRouter::class.java).getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
                    route.playbackType == MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE
                }
                RouteSelection(selected, outputs.map { it.id }.toSet())
            }
        } catch (_: RuntimeException) { RouteSelection(OutputRoute.AMBIGUOUS_EXTERNAL, emptySet()) }
    }
    fun isPrivateOutputConnected(context: Context) = selection(context).route == OutputRoute.PRIVATE_HEADSET
    fun gate(route: OutputRoute, mode: SpeakerGuardMode, request: SpeakerRequest, confirmed: Boolean = false): PlaybackGate = when {
        route == OutputRoute.PRIVATE_HEADSET || mode == SpeakerGuardMode.OFF -> PlaybackGate.Allowed
        mode == SpeakerGuardMode.HEADPHONES_ONLY -> PlaybackGate.BlockedHeadphonesOnly
        confirmed -> PlaybackGate.Allowed
        else -> PlaybackGate.AllowedAutoMuted(request.trackIds)
    }
}

internal val PlaybackGate.isAllowed: Boolean
    get() = this == PlaybackGate.Allowed || this is PlaybackGate.AllowedAutoMuted

/** Guard mute is a layer over user mute. Only the latter belongs in presets and undo snapshots. */
internal class PlaybackGuardState {
    private val autoMutedByGuardIds = mutableSetOf<String>()
    private val manualOverrides = mutableSetOf<String>()
    private var previousRoute: OutputRoute? = null
    private var previousDevices: Set<Int> = emptySet()
    private var previousMode: SpeakerGuardMode? = null

    enum class Change { NONE, REFRESH_GAIN, PAUSE }

    fun shouldPauseOnNoisy(mode: SpeakerGuardMode, unmutedPlaying: Set<String>): Boolean =
        mode != SpeakerGuardMode.OFF && unmutedPlaying.any { it !in autoMutedByGuardIds }

    fun observe(
        route: OutputRoute,
        mode: SpeakerGuardMode,
        unmutedPlaying: Set<String>,
        deviceIds: Set<Int> = emptySet()
    ): Change {
        val unplugged = (previousRoute == OutputRoute.PRIVATE_HEADSET && route != OutputRoute.PRIVATE_HEADSET) ||
            (previousRoute == OutputRoute.AMBIGUOUS_EXTERNAL && route == OutputRoute.SPEAKER)
        if (previousRoute != route || previousMode != mode || previousDevices != deviceIds) manualOverrides.clear()
        previousDevices = deviceIds
        val enabled = previousMode == SpeakerGuardMode.OFF && mode == SpeakerGuardMode.AUTO_MUTE
        previousRoute = route
        previousMode = mode
        if (route == OutputRoute.PRIVATE_HEADSET || mode == SpeakerGuardMode.OFF) {
            if (autoMutedByGuardIds.isEmpty()) return Change.NONE
            autoMutedByGuardIds.clear()
            return Change.REFRESH_GAIN
        }
        if (mode == SpeakerGuardMode.HEADPHONES_ONLY || unplugged) {
            if (shouldPauseOnNoisy(mode, unmutedPlaying)) return Change.PAUSE
        } else if (enabled && autoMutedByGuardIds.addAll(unmutedPlaying)) return Change.REFRESH_GAIN
        return Change.NONE
    }

    fun start(gate: PlaybackGate, manuallyMuted: Set<String>, alreadyChecked: Set<String> = emptySet()): PlaybackGate {
        if (gate !is PlaybackGate.AllowedAutoMuted) return gate
        manualOverrides.removeAll(gate.trackIds - alreadyChecked)
        val added = gate.trackIds - manuallyMuted - autoMutedByGuardIds - alreadyChecked
        autoMutedByGuardIds.addAll(added)
        return PlaybackGate.AllowedAutoMuted(added)
    }

    fun checkedForAdvance(id: String): Set<String> =
        if (id in manualOverrides && id !in autoMutedByGuardIds) setOf(id) else emptySet()

    fun checkedOverrides(ids: Iterable<String>): Set<String> =
        ids.filterTo(hashSetOf()) { it in manualOverrides && it !in autoMutedByGuardIds }

    fun toggleMute(id: String, manuallyMuted: Boolean): Boolean {
        val automatic = autoMutedByGuardIds.remove(id)
        val mute = !manuallyMuted && !automatic
        if (mute) manualOverrides.remove(id) else manualOverrides.add(id)
        return mute
    }

    fun volumeChanged(id: String, old: Int, new: Int, manuallyMuted: Boolean): Boolean {
        if (new <= old || new <= 0) return manuallyMuted
        if (autoMutedByGuardIds.remove(id) || manuallyMuted || old == 0) manualOverrides.add(id)
        return false
    }

    fun snapshot(track: TrackState, waiting: Boolean): TrackState {
        val automatic = isAutoMuted(track.trackId)
        return track.copy(playWhenReady = track.playWhenReady || waiting,
            isMuted = track.isMuted || automatic, isAutoMutedByGuard = automatic)
    }

    fun isAutoMuted(id: String) = id in autoMutedByGuardIds
    fun forget(id: String) {
        autoMutedByGuardIds.remove(id)
        manualOverrides.remove(id)
    }
}
