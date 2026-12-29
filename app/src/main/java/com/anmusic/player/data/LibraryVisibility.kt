package com.anmusic.player.data

import com.anmusic.player.data.AppPersistenceRepository.PersistedState
import com.anmusic.player.data.LocalMediaScanner.ScanResult
import com.anmusic.player.model.HiddenItemEntry

internal fun PersistedState.hideItems(names: Map<String, String>, folders: Boolean): PersistedState {
    val entries = if (folders) names else names.mapKeys { canonicalUri(it.key) }
    val existing = if (folders) hiddenFolderPaths else hiddenMediaUris
    val added = entries.filterKeys { it.isNotBlank() && it !in existing }
    return copy(
        hiddenFolderPaths = if (folders) hiddenFolderPaths + added.keys else hiddenFolderPaths,
        hiddenMediaUris = if (folders) hiddenMediaUris else hiddenMediaUris + added.keys,
        hiddenDisplayNames = hiddenDisplayNames + added
    )
}

internal fun PersistedState.restoreHidden(
    uris: Set<String> = hiddenMediaUris,
    paths: Set<String> = hiddenFolderPaths
): PersistedState {
    val media = hiddenMediaUris - uris.map(::canonicalUri).toSet()
    val folders = hiddenFolderPaths - paths
    return copy(hiddenMediaUris = media, hiddenFolderPaths = folders,
        hiddenDisplayNames = hiddenDisplayNames.filterKeys { it in media || it in folders })
}

internal fun PersistedState.hiddenEntries(): List<HiddenItemEntry> {
    fun entries(ids: Set<String>, folder: Boolean) = ids.map { id ->
        val name = hiddenDisplayNames[id]?.takeIf { it.isNotBlank() }
            ?: id.trimEnd('/').substringAfterLast('/').ifBlank { id }
        HiddenItemEntry(id, name, folder)
    }.sortedBy { it.displayName }
    return entries(hiddenFolderPaths, true) + entries(hiddenMediaUris, false)
}

internal fun ScanResult.visibleTo(state: PersistedState): ScanResult {
    if (state.hiddenMediaUris.isEmpty() && state.hiddenFolderPaths.isEmpty()) return this
    // SAF document IDs may use encoded separators or be opaque. Keep the actual traversal edges too.
    fun normalized(path: String): String {
        val value = if (path.startsWith("content://")) path.replace("%2F", "/", ignoreCase = true) else path
        return value.trimEnd('/')
    }
    val hidden = state.hiddenFolderPaths.filter { it.isNotBlank() }.mapTo(hashSetOf(), ::normalized)
    fun hiddenPath(path: String): Boolean {
        if (hidden.isEmpty()) return false
        var current = path
        val visited = hashSetOf<String>()
        while (visited.add(current)) {
            val folder = normalized(current)
            if (folder in hidden) return true
            var separator = folder.lastIndexOf('/')
            while (separator >= 0) {
                if (folder.substring(0, separator) in hidden) return true
                separator = folder.lastIndexOf('/', separator - 1)
            }
            current = safParents[current] ?: break
        }
        return false
    }
    val blockedPaths = (folderMembers.keys + allMedia.map { it.folderPath }).filterTo(hashSetOf(), ::hiddenPath)
    val blocked = state.hiddenMediaUris.mapTo(hashSetOf(), state::canonicalUri)
    // A canonical MediaStore item can also be a member of one or more imported SAF folders.
    for (path in blockedPaths) folderMembers[path]?.mapTo(blocked, state::canonicalUri)
    val visible = allMedia.filter { it.folderPath !in blockedPaths && state.canonicalUri(it.uri) !in blocked }
    val ids = visible.mapTo(hashSetOf()) { state.canonicalUri(it.uri) }
    val members = folderMembers.filterKeys { it !in blockedPaths }.mapValues { (_, uris) ->
        uris.mapTo(linkedSetOf(), state::canonicalUri).intersect(ids)
    }.filterValues { it.isNotEmpty() }
    return copy(allMedia = visible, folderMembers = members, folders = folders.mapNotNull { folder ->
        members[folder.path]?.let { folder.copy(itemCount = it.size) }
    })
}
