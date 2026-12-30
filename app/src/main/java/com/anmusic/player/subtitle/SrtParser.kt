package com.anmusic.player.subtitle

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class ParsedSubtitle(
    val normalizedSrt: String,
    val cues: List<SubtitleCue>,
    val chineseCharCount: Int,
    val fixedTimestampLines: Int
)

/**
 * Pure-Kotlin SRT/WebVTT parser, timestamp normalizer, bounded stream reader,
 * smart CJK encoding detector (UTF-8 / GB18030 / Big5), and exact cue lookup.
 */
object SrtParser {

    const val MAX_SUBTITLE_BYTES = 8 * 1024 * 1024

    // Supports standard HH:MM:SS,mmm --> HH:MM:SS,mmm, WebVTT MM:SS.mmm, and machine-translated full-width punctuation.
    private val timestampLineRegex = Regex(
        """^\s*(?:(\d{1,2})[:：])?(\d{1,2})[:：](\d{2})[,.，](\d{1,3})\s*[-–—]{1,2}>\s*(?:(\d{1,2})[:：])?(\d{1,2})[:：](\d{2})[,.，](\d{1,3})(?:\s+.*)?$"""
    )
    private val assTagRegex = Regex("""\{\\[^}]*\}""")
    private val htmlTagRegex = Regex("""</?(?:i|b|u|s|font|span|ruby|rt|rp|c(?:\.[^>\s]+)?)(?:\s+[^>]*)?>""", RegexOption.IGNORE_CASE)
    private val htmlBrRegex = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val chineseCharRegex = Regex("""[\u4E00-\u9FFF]""")
    private val sequenceNumberRegex = Regex("""^\d+$""")

    // High-frequency Chinese characters & punctuation used to distinguish GB18030 vs Big5 when both decode without error.
    private const val COMMON_ZH_CHARS =
        "的一是不了在人有我他这中大来上国个到说们为子和你地出道也时年得就那要下以生会自着去之过家学对可她里后小么心多天而能好都然没日于起还发成事只作当想看文无开手十用主行方又如前所本见经头面公同三已老从动两长知民样现分将外但身些与高意进把法此实回二理美点月明其种声全工己话儿者向情部正名定女问力机给等几很业最间新什打便位因重被走电四第门相次东政海口使教西再平真听世气信北少关并内加化由却代军产入先山五太水万市眼体别处总才场师书比住员九笑性通目华报立马命张活难神数常" +
            "這來國說們為時會著過學對裡後麼點發動兩長樣現將與進實開頭體處總師書員變無電門關產萬馬張難數常氣從讓該給還經種聲音愛聽見話試語請謝對沒覺麼嗎呢吧啊哦喔" +
            "，。！？、：；「」『』（）《》…"

    /**
     * Reads at most [maxBytes] from [input]. Returns null if stream exceeds [maxBytes].
     */
    fun readBoundedBytes(input: InputStream, maxBytes: Int = MAX_SUBTITLE_BYTES): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun decodeBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        // Check BOM first
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        // Strict UTF-8 check
        decodeStrict(bytes, Charsets.UTF_8)?.let { return it }

        // Compare GB18030 vs Big5 by plausible Chinese text score (GB18030 often accepts Big5 bytes as obscure glyphs)
        val candidates = listOf("GB18030", "Big5", "GBK").mapNotNull { name ->
            val cs = runCatching { Charset.forName(name) }.getOrNull() ?: return@mapNotNull null
            val decoded = decodeStrict(bytes, cs) ?: return@mapNotNull null
            decoded to scoreDecodedChinese(decoded)
        }
        if (candidates.isNotEmpty()) {
            return candidates.maxBy { it.second }.first
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = runCatching {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()

    private fun scoreDecodedChinese(text: String): Int {
        var score = 0
        val sampleLen = minOf(text.length, 4096)
        for (idx in 0 until sampleLen) {
            val ch = text[idx]
            when {
                ch == '\uFFFD' -> score -= 20
                ch in COMMON_ZH_CHARS -> score += 6
                ch in '\u4E00'..'\u9FFF' -> score += 1
                ch in '\u3400'..'\u4DBF' -> score -= 3 // Rare CJK Extension A (classic GBK/Big5 mojibake indicator)
                ch in '\uE000'..'\uF8FF' -> score -= 10 // Private Use Area
                ch.code >= 0x80 && ch !in '\u3000'..'\u30FF' && ch !in '\uFF00'..'\uFFEF' -> score -= 4
            }
        }
        return score
    }

    fun parseAndNormalize(rawText: String): ParsedSubtitle {
        val cleaned = rawText.removePrefix("\uFEFF").replace("\r\n", "\n").replace("\r", "\n")
        val lines = cleaned.split("\n")
        val cues = mutableListOf<SubtitleCue>()
        var fixedLines = 0
        var i = 0
        val n = lines.size

        while (i < n) {
            val line = lines[i].trim()
            if (line.isEmpty() || line.startsWith("WEBVTT", ignoreCase = true) ||
                line.startsWith("NOTE", ignoreCase = true) || line.startsWith("STYLE", ignoreCase = true)
            ) {
                if (line.startsWith("NOTE", ignoreCase = true) || line.startsWith("STYLE", ignoreCase = true)) {
                    while (i < n && lines[i].isNotBlank()) i++
                }
                i++
                continue
            }

            val tsMatch = timestampLineRegex.matchEntire(line)
            if (tsMatch != null) {
                val startMs = toMillis(
                    tsMatch.groupValues[1],
                    tsMatch.groupValues[2],
                    tsMatch.groupValues[3],
                    tsMatch.groupValues[4]
                )
                val endMs = toMillis(
                    tsMatch.groupValues[5],
                    tsMatch.groupValues[6],
                    tsMatch.groupValues[7],
                    tsMatch.groupValues[8]
                )
                val canonicalTs = "${formatSrtTime(startMs)} --> ${formatSrtTime(endMs)}"
                if (canonicalTs != line) fixedLines++

                i++
                val textLines = mutableListOf<String>()
                while (i < n) {
                    val contentLine = lines[i]
                    if (contentLine.isBlank()) break
                    if (timestampLineRegex.matches(contentLine.trim())) break
                    if (sequenceNumberRegex.matches(contentLine.trim()) &&
                        i + 1 < n && timestampLineRegex.matches(lines[i + 1].trim())
                    ) {
                        break
                    }
                    val sanitized = sanitizeCueLine(contentLine)
                    if (sanitized.isNotEmpty()) {
                        // Flatten any embedded blank lines so re-serialization never splits a single cue.
                        sanitized.split('\n').forEach { part ->
                            val trimmed = part.trim()
                            if (trimmed.isNotEmpty()) textLines.add(trimmed)
                        }
                    }
                    i++
                }
                if (endMs > startMs && textLines.isNotEmpty()) {
                    cues.add(SubtitleCue(startMs = startMs, endMs = endMs, text = textLines.joinToString("\n")))
                }
            } else {
                i++
            }
        }

        cues.sortWith(compareBy<SubtitleCue>({ it.startMs }, { it.endMs }))
        val normalized = buildString {
            cues.forEachIndexed { idx, cue ->
                append(idx + 1).append('\n')
                append(formatSrtTime(cue.startMs)).append(" --> ").append(formatSrtTime(cue.endMs)).append('\n')
                append(cue.text).append("\n\n")
            }
        }
        val zhCount = cues.sumOf { cue -> chineseCharRegex.findAll(cue.text).count() }
        return ParsedSubtitle(
            normalizedSrt = normalized,
            cues = cues,
            chineseCharCount = zhCount,
            fixedTimestampLines = fixedLines
        )
    }

    /**
     * Finds all active subtitle cues for [positionMs] adjusted by [offsetMs].
     * Positive [offsetMs] delays subtitles (they appear later); negative [offsetMs] advances them.
     * Scans all cues starting at or before effectiveMs without truncating long-duration cues.
     */
    fun findActiveCueText(cues: List<SubtitleCue>, positionMs: Long, offsetMs: Long = 0L): String? {
        if (cues.isEmpty()) return null
        val effectiveMs = positionMs - offsetMs
        if (effectiveMs < 0L) return null

        // Binary search for the last cue with startMs <= effectiveMs
        var lo = 0
        var hi = cues.lastIndex
        var upper = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= effectiveMs) {
                upper = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (upper < 0) return null

        var first: String? = null
        var builder: StringBuilder? = null
        for (idx in 0..upper) {
            val cue = cues[idx]
            if (effectiveMs < cue.endMs) {
                if (first == null) {
                    first = cue.text
                } else {
                    if (builder == null) {
                        builder = StringBuilder(first)
                    }
                    builder.append('\n').append(cue.text)
                }
            }
        }
        return builder?.toString() ?: first
    }

    fun formatOffsetLabel(offsetMs: Long): String {
        if (offsetMs == 0L) return "0.0s"
        val sign = if (offsetMs > 0L) "+" else "-"
        val absTenths = kotlin.math.abs(offsetMs) / 100L
        val secs = absTenths / 10L
        val tenths = absTenths % 10L
        return "$sign$secs.${tenths}s"
    }

    private fun sanitizeCueLine(raw: String): String {
        var s = htmlBrRegex.replace(raw, "\n")
        s = assTagRegex.replace(s, "")
        s = htmlTagRegex.replace(s, "")
        return s
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .trim()
    }

    private fun toMillis(hoursStr: String, minutesStr: String, secondsStr: String, millisStr: String): Long {
        val h = hoursStr.toLongOrNull() ?: 0L
        val m = minutesStr.toLongOrNull() ?: 0L
        val s = secondsStr.toLongOrNull() ?: 0L
        val ms = millisStr.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return ((h * 60L + m) * 60L + s) * 1000L + ms
    }

    fun formatSrtTime(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val minutes = (clamped % 3_600_000L) / 60_000L
        val seconds = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }
}
