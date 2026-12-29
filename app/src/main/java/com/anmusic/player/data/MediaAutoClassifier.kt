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

    private fun authorOrSeries(item: LocalMediaItem, fileName: String?): String? {
        for (tag in listOf(item.artist, item.album)) {
            val name = tag.trim()
            if (name.isNotEmpty() && !name.equals("<unknown>", ignoreCase = true)) return name
        }
        for (text in listOfNotNull(fileName, item.title, item.folderName, item.folderPath)) {
            val match = series.find(text) ?: continue
            return (match.groupValues[1] + match.groupValues[2]).uppercase() + " 系列"
        }
        return item.folderName.trim().ifBlank { item.folderPath.trimEnd('/').substringAfterLast('/') }
            .takeIf { it.isNotBlank() }
    }
}
