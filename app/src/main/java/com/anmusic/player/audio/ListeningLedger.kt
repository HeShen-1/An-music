package com.anmusic.player.audio

import com.anmusic.player.data.AppPersistenceRepository.StatDelta
import com.anmusic.player.data.StatsRecommender

/** Monotonic wall time is charged to the previous rendering interval. Seek distance never enters the ledger. */
internal class ListeningLedger {
    data class Occurrence(val trackId: String, val serial: Long, val uri: String)
    private class Session(var elapsed: Long = 0, var counted: Boolean = false)
    private val sessions = mutableMapOf<Occurrence, Session>()
    private var active = emptyMap<String, Session>()
    private var last: Long? = null
    private val pending = mutableMapOf<String, StatDelta>()

    /** Returns true when an audible interval ends, including natural same-URI repeats. */
    fun observe(now: Long, wall: Long, live: Set<Occurrence>, audible: Set<Occurrence>): Boolean {
        val delta = last?.let { (now - it).coerceAtLeast(0) } ?: 0
        last = now
        if (delta > 0) for ((uri, session) in active) {
            session.elapsed += delta
            val count = !session.counted && session.elapsed >= StatsRecommender.EFFECTIVE_LISTEN_THRESHOLD_MS
            if (count) session.counted = true
            val old = pending[uri]
            pending[uri] = StatDelta((old?.playCountDelta ?: 0) + if (count) 1 else 0, (old?.listenMsDelta ?: 0) + delta, wall)
        }
        sessions.keys.retainAll(live)
        val next = audible.groupBy { it.uri }.mapValues { (_, occurrences) ->
            val session = occurrences.mapNotNull(sessions::get).maxByOrNull { it.elapsed } ?: Session()
            occurrences.forEach { sessions[it] = session }
            session
        }
        val ended = active.any { (uri, session) -> next[uri] !== session }
        active = next
        return ended
    }

    fun drain(): Map<String, StatDelta> = pending.toMap().also { pending.clear() }
}
