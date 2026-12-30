package com.anmusic.player.data

import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import com.anmusic.player.security.atomicWrite
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Lightweight local JSON index of audio files discovered across remote LAN PC / WebDAV directories.
 * Only stores metadata (title, path, URL, size); never downloads audio payloads.
 */
internal class RemoteAudioCatalogCache(
    private val file: File,
    private val maxEntries: Int = 8_000
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, LocalMediaItem>()
    private val _catalog = MutableStateFlow<Map<String, LocalMediaItem>>(emptyMap())
    val catalog = _catalog.asStateFlow()

    init {
        loadFromDisk()
    }

    private fun loadFromDisk() {
        if (!file.isFile || file.length() > 16L * 1024L * 1024L) return
        try {
            val arr = JSONArray(file.readText())
            synchronized(lock) {
                entries.clear()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val uri = obj.optString("uri")
                    val title = obj.optString("title")
                    val sourceId = obj.optString("source")
                    if (uri.isBlank() || title.isBlank() || sourceId.isBlank()) continue
                    val kind = runCatching {
                        MediaKind.valueOf(obj.optString("kind", MediaKind.AUDIO.name))
                    }.getOrDefault(MediaKind.AUDIO)
                    entries[uri] = LocalMediaItem(
                        id = uri,
                        uri = uri,
                        title = title,
                        folderName = obj.optString("folderName"),
                        folderPath = obj.optString("folder"),
                        mimeType = obj.optString("mime"),
                        formatLabel = obj.optString("format"),
                        sizeBytes = obj.optLong("size").coerceAtLeast(0L),
                        kind = kind,
                        isWebDav = true,
                        webDavSourceId = sourceId,
                        webDavRemotePath = obj.optString("remotePath").takeIf(String::isNotEmpty)
                    )
                }
                trimLocked()
                _catalog.value = entries.toMap()
            }
        } catch (_: Exception) {
            synchronized(lock) {
                entries.clear()
                _catalog.value = emptyMap()
            }
        }
    }

    fun mergeDirectory(sourceId: String, directoryPath: String, audioItems: List<LocalMediaItem>) {
        if (sourceId.isBlank()) return
        val normalizedDir = normalizeDirPath(directoryPath)
        synchronized(lock) {
            val before = entries.toMap()
            // Remove stale audio items from the exact same directory on this source.
            entries.entries.removeAll { (_, item) ->
                item.webDavSourceId == sourceId &&
                    normalizeDirPath(parentPathOf(item.webDavRemotePath)) == normalizedDir
            }
            for (item in audioItems) {
                entries.remove(item.uri)
                entries[item.uri] = item
            }
            trimLocked()
            if (entries != before) {
                persistLocked()
                _catalog.value = entries.toMap()
            }
        }
    }

    fun replaceSource(sourceId: String, audioItems: List<LocalMediaItem>) {
        if (sourceId.isBlank()) return
        synchronized(lock) {
            entries.entries.removeAll { (_, item) -> item.webDavSourceId == sourceId }
            for (item in audioItems) {
                entries.remove(item.uri)
                entries[item.uri] = item
            }
            trimLocked()
            persistLocked()
            _catalog.value = entries.toMap()
        }
    }

    fun pruneSources(validSourceIds: Set<String>) {
        synchronized(lock) {
            val removed = entries.entries.removeAll { (_, item) -> item.webDavSourceId !in validSourceIds }
            if (removed) {
                persistLocked()
                _catalog.value = entries.toMap()
            }
        }
    }

    fun removeSource(sourceId: String) {
        synchronized(lock) {
            val removed = entries.entries.removeAll { (_, item) -> item.webDavSourceId == sourceId }
            if (removed) {
                persistLocked()
                _catalog.value = entries.toMap()
            }
        }
    }

    private fun trimLocked() {
        while (entries.size > maxEntries) {
            entries.remove(entries.keys.first())
        }
    }

    private fun persistLocked() {
        try {
            val arr = JSONArray()
            entries.values.forEach { m ->
                arr.put(
                    JSONObject()
                        .put("uri", m.uri)
                        .put("source", m.webDavSourceId)
                        .put("remotePath", m.webDavRemotePath ?: "")
                        .put("title", m.title)
                        .put("folder", m.folderPath)
                        .put("folderName", m.folderName)
                        .put("mime", m.mimeType)
                        .put("size", m.sizeBytes)
                        .put("format", m.formatLabel)
                        .put("kind", m.kind.name)
                )
            }
            atomicWrite(file, arr.toString().toByteArray())
        } catch (_: Exception) {
            // Catalog cache is best-effort and can be rebuilt on browse or sync.
        }
    }

    private fun parentPathOf(remotePath: String?): String {
        val cleaned = remotePath?.trim()?.trimEnd('/').orEmpty()
        val idx = cleaned.lastIndexOf('/')
        return if (idx <= 0) "/" else cleaned.substring(0, idx)
    }

    private fun normalizeDirPath(path: String): String {
        val trimmed = path.trim().trimEnd('/')
        return if (trimmed.isEmpty()) "/" else if (trimmed.startsWith('/')) trimmed else "/$trimmed"
    }
}
