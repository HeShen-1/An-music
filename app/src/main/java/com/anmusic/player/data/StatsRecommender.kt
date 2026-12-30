package com.anmusic.player.data

import com.anmusic.player.model.FolderStatSummary
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaStat
import kotlin.random.Random

/**
 * Pure JVM-testable listening stats aggregation and under-listened weighted random recommender.
 */
object StatsRecommender {

    const val EFFECTIVE_LISTEN_THRESHOLD_MS = 30_000L

    /**
     * Picks one under-listened item from [candidates], excluding opted-out URIs/folders
     * and avoiding [lastRecommendedUri] when alternatives exist.
     *
     * Strategy:
     * 1. Strongly favors never-played items (playCount == 0).
     * 2. Otherwise uses inverse-play-count & staleness weights among the least-played tier.
     */
    fun pickUnderListened(
        candidates: List<LocalMediaItem>,
        statsByUri: Map<String, MediaStat>,
        excludedUris: Set<String> = emptySet(),
        excludedFolders: Set<String> = emptySet(),
        lastRecommendedUri: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        random: Random = Random.Default,
        folderMembers: Map<String, Set<String>> = emptyMap()
    ): LocalMediaItem? {
        val excludedMembers = excludedFolders.flatMap { folderMembers[it].orEmpty() }.toSet()
        val eligible = candidates.distinctBy { it.uri }.filter { item ->
            item.uri !in excludedUris && item.uri !in excludedMembers &&
                (item.folderPath.isBlank() || item.folderPath !in excludedFolders)
        }
        if (eligible.isEmpty()) return null

        val pool = if (eligible.size > 1 && lastRecommendedUri != null) {
            eligible.filterNot { it.uri == lastRecommendedUri }.ifEmpty { eligible }
        } else {
            eligible
        }

        val neverPlayed = pool.filter { (statsByUri[it.uri]?.playCount ?: 0) == 0 }
        if (neverPlayed.isNotEmpty()) {
            return neverPlayed[random.nextInt(neverPlayed.size)]
        }

        // All items have been played at least once: focus on the bottom 60% least-played items
        // with inverse-play-count + staleness weighting.
        val ranking = compareBy<LocalMediaItem>(
                { statsByUri[it.uri]?.playCount ?: 0 },
                { statsByUri[it.uri]?.totalListenMs ?: 0L },
                { (statsByUri[it.uri]?.lastPlayedAtMs ?: 0L).coerceAtMost(nowMs) }
            )
        val sortedByLeast = pool.sortedWith(ranking)
        val tierSize = ((sortedByLeast.size * 3 + 4) / 5).coerceAtLeast(1)
        val cutoff = sortedByLeast[tierSize - 1]
        val tier = sortedByLeast.takeWhile { ranking.compare(it, cutoff) <= 0 }

        val weights = tier.map { item ->
            val st = statsByUri[item.uri]
            val plays = (st?.playCount ?: 0).coerceAtLeast(0)
            val clampedLastPlayed = (st?.lastPlayedAtMs ?: 0L).coerceAtMost(nowMs)
            val daysSince = if (clampedLastPlayed > 0L) {
                ((nowMs - clampedLastPlayed).coerceAtLeast(0L) / 86_400_000.0).coerceAtMost(30.0)
            } else {
                30.0
            }
            val baseWeight = 1.0 / (1.0 + plays * 2.5)
            val stalenessBonus = 1.0 + (daysSince / 15.0)
            (baseWeight * stalenessBonus).coerceAtLeast(0.01)
        }

        val totalWeight = weights.sum()
        var target = random.nextDouble() * totalWeight
        for (i in tier.indices) {
            target -= weights[i]
            if (target <= 0.0) return tier[i]
        }
        return tier.last()
    }

    data class Overview(val totalFiles: Int, val listenedFiles: Int, val totalPlays: Long, val totalListenMs: Long,
                        val topMedia: List<LocalMediaItem>, val folders: List<FolderStatSummary>)

    fun overview(local: List<LocalMediaItem>, state: AppPersistenceRepository.PersistedState,
                 folderMembers: Map<String, Set<String>> = emptyMap(), folderNames: Map<String, String> = emptyMap()): Overview {
        val items = (local + state.remoteMedia.values).distinctBy { it.uri }
        val stats = items.mapNotNull { state.mediaStats[it.uri] }
        return Overview(items.size, stats.count { it.playCount > 0 }, stats.sumOf { it.playCount.toLong() },
            stats.sumOf { it.totalListenMs }, items.filter { (state.mediaStats[it.uri]?.totalListenMs ?: 0) > 0 }.sortedByDescending {
                state.mediaStats[it.uri]?.totalListenMs
            }, summarizeFolders(items, state.mediaStats, folderMembers, folderNames))
    }

    fun summarizeFolders(
        allMedia: List<LocalMediaItem>,
        statsByUri: Map<String, MediaStat>,
        folderMembers: Map<String, Set<String>> = emptyMap(),
        folderNames: Map<String, String> = emptyMap()
    ): List<FolderStatSummary> {
        val byUri = allMedia.associateBy { it.uri }
        val groups = allMedia.groupBy { it.folderPath.ifBlank { it.folderName.ifBlank { "内部存储" } } } +
            folderMembers.mapValues { (_, members) -> members.mapNotNull(byUri::get) }
        return groups.filterValues { it.isNotEmpty() }
            .map { (path, items) ->
                var listenedFiles = 0
                var totalPlays = 0
                var totalListenMs = 0L
                items.forEach { item ->
                    val st = statsByUri[item.uri]
                    if (st != null && st.playCount > 0) {
                        listenedFiles++
                        totalPlays += st.playCount
                    }
                    totalListenMs += st?.totalListenMs ?: 0L
                }
                FolderStatSummary(
                    folderPath = path,
                    folderName = folderNames[path] ?: items.first().folderName.ifBlank { path.substringAfterLast('/') },
                    totalFiles = items.size,
                    listenedFiles = listenedFiles,
                    totalPlays = totalPlays,
                    totalListenMs = totalListenMs
                )
            }
            .sortedWith(compareByDescending<FolderStatSummary> { it.totalListenMs }.thenByDescending { it.totalPlays })
    }
}
