package com.anmusic.player.audio

import com.anmusic.player.model.MixerUiState

internal fun representativeTitle(ui: MixerUiState): String {
    val audio = ui.allAudioTracks
    return audio.firstOrNull { it.isAudible }?.media?.title
        ?: ui.videoTrack.takeIf { it.isAudible }?.media?.title
        ?: audio.firstOrNull { it.isPlaying }?.media?.title
        ?: ui.videoTrack.takeIf { it.isPlaying }?.media?.title
        ?: ui.primaryTrack?.media?.title ?: ui.videoTrack.media?.title ?: audio.firstOrNull()?.media?.title ?: "AnMusic"
}
