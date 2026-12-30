package com.anmusic.player.data

import com.anmusic.player.model.MediaStat

/** Apply only aliases proved by a scan. Keep equivalence when a permission disappears. */
suspend fun AppPersistenceRepository.reconcileScan(scan: LocalMediaScanner.ScanResult) = update { state ->
    val migrated = reconcileIdentity(state, scan.aliases, scan.allMedia.mapTo(hashSetOf()) { it.uri })
    val volumeFolders = scan.folders.filter { it.path.startsWith("mediastore://") }.groupBy {
        it.path.removePrefix("mediastore://").substringAfter('/')
    }
    migrated.copy(excludedRecommendFolders = migrated.excludedRecommendFolders.flatMap { id ->
        volumeFolders[id]?.map { it.path } ?: listOf(id)
    }.toSet())
}

internal fun reconcileIdentity(state: AppPersistenceRepository.PersistedState, proven: Map<String, String>, visible: Set<String>): AppPersistenceRepository.PersistedState {
    val groups = mutableMapOf<String, MutableSet<String>>()
    fun union(alias: String, target: String) {
        val a = groups.getOrPut(alias) { mutableSetOf(alias) }
        val b = groups.getOrPut(target) { mutableSetOf(target) }
        if (a !== b) {
            val larger = if (a.size >= b.size) a else b
            val smaller = if (larger === a) b else a
            for (uri in smaller) { larger.add(uri); groups[uri] = larger }
        }
    }
    // Current scan proof takes precedence over historical aliases.
    for ((alias, target) in proven) union(alias, target)
    // Retain historical equivalence only when the alias was not remapped by the current scan
    // and merging does not collapse two distinct currently-visible media items together.
    for ((alias, target) in state.aliases) {
        if (alias in proven) continue
        val groupA = groups[alias]
        val groupB = groups[target]
        if (groupA != null && groupA === groupB) continue
        val aHasVisible = groupA?.any { it in visible } ?: (alias in visible)
        val bHasVisible = groupB?.any { it in visible } ?: (target in visible)
        if (aHasVisible && bHasVisible) continue
        union(alias, target)
    }
    val aliases = mutableMapOf<String, String>()
    val scanTargets = proven.values.toSet()
    val oldTargets = state.aliases.values.toSet()
    for (group in groups.values.distinctBy { it.first() }) {
        val target = group.firstOrNull { it in visible && it in scanTargets } ?: group.firstOrNull { it in visible }
            ?: group.firstOrNull { it in oldTargets } ?: group.first()
        for (uri in group) if (uri != target) aliases[uri] = target
    }
    fun id(uri: String) = aliases[uri] ?: uri
    val stats = state.mediaStats.values.groupBy { id(it.mediaUri) }.mapValues { (uri, values) ->
        MediaStat(
            uri,
            values.sumOf { it.playCount },
            values.sumOf { it.totalListenMs },
            values.maxOf { it.lastPlayedAtMs },
            values.sumOf { it.openCount }
        )
    }
    return state.copy(aliases = aliases, mediaStats = stats,
        hiddenMediaUris = state.hiddenMediaUris.map(::id).toSet(),
        hiddenDisplayNames = state.hiddenDisplayNames.mapKeys { (key, _) ->
            if (key in state.hiddenMediaUris) id(key) else key
        },
        favoriteUris = state.favoriteUris.map(::id).toSet(), excludedRecommendUris = state.excludedRecommendUris.map(::id).toSet(),
        tagsByUri = state.tagsByUri.entries.groupBy { id(it.key) }.mapValues { (_, v) -> v.flatMap { it.value }.distinct() },
        bookmarksByUri = state.bookmarksByUri.entries.groupBy { id(it.key) }.mapValues { (_, v) ->
            v.flatMap { it.value }.distinctBy { it.id }.sortedBy { it.positionMs } },
        resumePositionsMs = state.resumePositionsMs.entries.groupBy { id(it.key) }.mapValues { (_, v) -> v.maxOf { it.value } },
        playlists = state.playlists.map { it.copy(mediaUris = it.mediaUris.map(::id)) },
        mixPresets = state.mixPresets.map { preset -> preset.copy(tracks = preset.tracks.map {
            it.copy(mediaUri = id(it.mediaUri), queueUris = it.queueUris.map(::id)) }) })
}
