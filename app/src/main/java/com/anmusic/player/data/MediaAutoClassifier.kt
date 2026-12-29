package com.anmusic.player.data

import com.anmusic.player.model.AutoCategoryGroup
import com.anmusic.player.model.AutoCategoryKind
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind

object MediaAutoClassifier {
    private val series = Regex("""(?i)(?<![a-z])(?:(RJ|VJ|BJ)\d+|([a-z]{2,4})[-_]?\d{3,})""")

    fun classify(media: List<LocalMediaItem>): List<AutoCategoryGroup> = classify(media, emptyMap())

    internal fun classify(media: List<LocalMediaItem>, audioFileNames: Map<String, String>): List<AutoCategoryGroup> = buildList {
        val audio = media.filter { it.kind == MediaKind.AUDIO }
        fun group(kind: AutoCategoryKind, id: String, title: String, items: List<LocalMediaItem>) {
            if (items.isNotEmpty()) add(AutoCategoryGroup(id, kind, title, mediaUris = items.map { it.uri }))
        }
        val duration = AutoCategoryKind.DURATION
        group(duration, "duration:short", "短片段（<5分钟）", audio.filter { it.durationMs < 300_000L })
        group(duration, "duration:medium", "中长音频（5–30分钟）", audio.filter { it.durationMs in 300_000L..1_800_000L })
        group(duration, "duration:long", "长音频（>30分钟）", audio.filter { it.durationMs > 1_800_000L })

        val spec = AutoCategoryKind.SPEC
        val (lossless, compressed) = audio.partition { it.isLosslessAudio }
        group(spec, "spec:lossless", "无损音频（FLAC/WAV）", lossless)
        group(spec, "spec:compressed", "压缩音频（MP3/M4A/OGG等）", compressed)
        group(spec, "spec:video", "视频提取纯音（MP4/MOV/MKV等）", media.filter { it.kind == MediaKind.VIDEO })

        val authors = linkedMapOf<String, MutableList<LocalMediaItem>>()
        for (item in audio) {
            val name = authorOrSeries(item, audioFileNames[item.uri]) ?: continue
            authors.getOrPut(name) { mutableListOf() }.add(item)
        }
        authors.entries.sortedWith(compareByDescending<Map.Entry<String, List<LocalMediaItem>>> { it.value.size }
            .thenBy { it.key }).forEach { (name, items) ->
            group(AutoCategoryKind.AUTHOR_SERIES, "author:$name", name, items)
        }
    }

    private fun seriesName(text: String): String? {
        val match = series.find(text) ?: return null
        return (match.groupValues[1] + match.groupValues[2]).uppercase() + " 系列"
    }

    private fun authorOrSeries(item: LocalMediaItem, fileName: String?): String? {
        fun tag(value: String) = value.trim().takeIf { it.isNotEmpty() && !it.equals("<unknown>", ignoreCase = true) }
        tag(item.artist)?.let { return it }
        val folder = item.folderName.trim()
        val album = tag(item.album)
        if (album != null && !album.equals(folder, ignoreCase = true)) return album

        // MediaStore may synthesize an album from the folder name when the file lacks a tag.
        fileName?.let(::seriesName)?.let { return it }
        seriesName(item.title)?.let { return it }
        if (album != null) return album
        val path = when {
            item.folderPath.startsWith("content://") -> ""
            item.folderPath.startsWith("mediastore://") ->
                item.folderPath.removePrefix("mediastore://").substringAfter('/', "")
            else -> item.folderPath
        }
        return seriesName(folder) ?: seriesName(path)
            ?: folder.ifBlank { path.trimEnd('/').substringAfterLast('/') }.takeIf { it.isNotBlank() }
    }
}
