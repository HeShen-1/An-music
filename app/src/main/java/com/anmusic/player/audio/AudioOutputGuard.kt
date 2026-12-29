package com.anmusic.player.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRouter
import android.os.Build
import com.anmusic.player.model.SpeakerGuardMode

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
}

object AudioOutputGuard {
    fun classify(types: List<Int>): OutputRoute {
        if (types.any { it == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || it == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE ||
                it == AudioDeviceInfo.TYPE_BLE_SPEAKER }) return OutputRoute.SPEAKER
        if (types.isNotEmpty() && types.all { it in privateTypes }) return OutputRoute.PRIVATE_HEADSET
        return OutputRoute.AMBIGUOUS_EXTERNAL
    }
    private val privateTypes = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)

    internal fun selection(context: Context, renderingTypes: List<Int> = emptyList()): RouteSelection {
        val am = context.getSystemService(AudioManager::class.java)
        return try {
            if (Build.VERSION.SDK_INT >= 33) {
                val devices = am.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                RouteSelection(classify(devices.map { it.type }), devices.map { it.id }.toSet())
            } else if (renderingTypes.isNotEmpty()) {
                RouteSelection(classify(renderingTypes), am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.id }.toSet())
            } else {
                val route = context.getSystemService(MediaRouter::class.java).getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
                val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                val types = devices.map { it.type }
                val selected = when {
                    route.playbackType == MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE -> OutputRoute.AMBIGUOUS_EXTERNAL
                    types.all { it in privateTypes } -> classify(types)
                    types.all { it == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || it == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE } -> OutputRoute.SPEAKER
                    else -> OutputRoute.AMBIGUOUS_EXTERNAL
                }
                RouteSelection(selected, devices.map { it.id }.toSet())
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
