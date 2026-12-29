package com.anmusic.player.audio

import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.LoopMode
import com.anmusic.player.model.MediaKind

/** The video channel loads one item at a time. REPEAT_MODE_OFF on a full playlist would
 * still advance through every item, even in the user's "stop after this video" mode. */
internal class VideoPlayback {
    var queue: List<LocalMediaItem> = emptyList()
        private set
    var index = 0
        private set
    var loopMode = LoopMode.NONE
        private set
    var baseSpeed = 1f
        private set
    private var temporarySpeed: Float? = null
    val speed get() = temporarySpeed ?: baseSpeed

    fun open(item: LocalMediaItem, context: List<LocalMediaItem>) {
        val videos = context.filter { it.kind == MediaKind.VIDEO }.distinctBy { it.uri }
        val start = videos.indexOfFirst { it.uri == item.uri }
        queue = if (start < 0) listOf(item) else videos
        index = start.coerceAtLeast(0)
        temporarySpeed = null
    }

    fun move(delta: Int, seekToStart: () -> Unit = {}): LocalMediaItem? {
        temporarySpeed = null
        if (queue.size <= 1) {
            if (queue.size == 1 && delta < 0) seekToStart()
            return null
        }
        index = Math.floorMod(index + delta, queue.size)
        return queue[index]
    }

    fun completed(): LocalMediaItem? = when (loopMode) {
        LoopMode.NONE -> null
        LoopMode.ONE -> queue.getOrNull(index)
        LoopMode.LIST -> move(1) ?: queue.singleOrNull()
    }

    fun cycleLoop() { loopMode = loopMode.next() }

    fun setSpeed(value: Float) {
        baseSpeed = value.coerceIn(MixerMath.MIN_SPEED, MixerMath.MAX_SPEED)
    }

    fun setTemporarySpeed(value: Float?) {
        temporarySpeed = value?.coerceIn(MixerMath.MIN_SPEED, MixerMath.MAX_SPEED)
    }
}
