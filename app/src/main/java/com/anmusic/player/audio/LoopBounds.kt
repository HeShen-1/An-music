package com.anmusic.player.audio

import com.anmusic.player.model.AbLoopRange

enum class LoopResult { APPLIED, TRACK_MISSING, START_REQUIRED, OUTSIDE_DURATION, SPAN_TOO_SHORT }

internal fun validateLoop(range: AbLoopRange?, duration: Long): LoopResult {
    if (range == null) return LoopResult.APPLIED
    val a = range.startMs
    val b = range.endMs
    if (a < 0 || (duration > 0 && (a >= duration || (b != null && b > duration)))) return LoopResult.OUTSIDE_DURATION
    if (b != null && (b < a || b - a < 300)) return LoopResult.SPAN_TOO_SHORT
    return LoopResult.APPLIED
}
