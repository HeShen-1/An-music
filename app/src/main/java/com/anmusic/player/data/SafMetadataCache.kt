package com.anmusic.player.data

import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import com.anmusic.player.security.atomicWrite
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Only retriever results are cached. Titles, paths and other provider fields stay live. */
internal class SafMetadataCache(private val file: File, private val limit: Int = 10_000) {
    private data class Entry(
        val modifiedMs: Long, val size: Long, val kind: MediaKind, val duration: Long,
        val width: Int, val height: Int, val rotation: Int,
        val artist: String, val album: String, val genre: String
    )

    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var dirty = false

    init {
        try {
            if (file.isFile && file.length() <= 16L * 1024 * 1024) {
                val rows = JSONArray(file.readText())
                for (i in (rows.length() - limit).coerceAtLeast(0) until rows.length()) {
                    val row = rows.getJSONObject(i)
                    entries[row.getString("uri")] = Entry(
                        row.getLong("modified"), row.getLong("size"), MediaKind.valueOf(row.getString("kind")),
                        row.getLong("duration"), row.getInt("width"), row.getInt("height"), row.getInt("rotation"),
                        row.getString("artist"), row.getString("album"), row.getString("genre")
                    )
                }
            }
        } catch (_: Exception) {
            entries.clear()
        }
    }

    fun resolve(item: LocalMediaItem, modifiedMs: Long, probe: () -> LocalMediaItem?): LocalMediaItem {
        val hit = synchronized(this) { entries[item.uri] }
        if (hit != null && hit.modifiedMs == modifiedMs && hit.size == item.sizeBytes && hit.kind == item.kind) {
            return item.copy(durationMs = hit.duration, videoWidth = hit.width, videoHeight = hit.height,
                videoRotation = hit.rotation, artist = hit.artist, album = hit.album, genre = hit.genre)
        }
        val result = probe() ?: return item
        synchronized(this) {
            entries[item.uri] = Entry(modifiedMs, item.sizeBytes, item.kind, result.durationMs,
                result.videoWidth, result.videoHeight, result.videoRotation, result.artist, result.album, result.genre)
            if (entries.size > limit) entries.remove(entries.keys.first())
            dirty = true
        }
        return result
    }

    @Synchronized
    fun flush() {
        if (!dirty) return
        try {
            val rows = JSONArray()
            entries.forEach { (uri, e) ->
                rows.put(JSONObject().put("uri", uri).put("modified", e.modifiedMs).put("size", e.size)
                    .put("kind", e.kind.name).put("duration", e.duration).put("width", e.width)
                    .put("height", e.height).put("rotation", e.rotation).put("artist", e.artist)
                    .put("album", e.album).put("genre", e.genre))
            }
            atomicWrite(file, rows.toString().toByteArray())
            dirty = false
        } catch (_: Exception) {
            // Cache storage is optional. Retry on the next scan.
        }
    }
}
