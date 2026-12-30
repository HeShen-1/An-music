package com.anmusic.player.subtitle

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class OnlineSubtitleCandidate(
    val title: String,
    val detailPath: String,
    val sourceLanguage: String,
    val rating: Int, // +1 good, -1 bad, 0 neutral
    val downloads: Int,
    val sizeLabel: String,
    val score: Int
)

data class OnlineSubtitleResult(
    val candidate: OnlineSubtitleCandidate,
    val langTag: String,
    val parsed: ParsedSubtitle
)

/**
 * Polite, manual-trigger public subtitle lookup on subtitlecat.com (no anti-bot/CAPTCHA bypass).
 * Strictly restricts requests to https://www.subtitlecat.com with redirects disabled and bounded reads.
 */
object SubtitleCatScraper {

    private const val ALLOWED_HOST = "www.subtitlecat.com"
    private const val BASE_URL = "https://$ALLOWED_HOST"
    private const val MAX_HTML_BYTES = 2 * 1024 * 1024
    private const val MAX_SRT_BYTES = 4 * 1024 * 1024

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val tbodyRegex = Regex("""<tbody[^>]*>(.*?)</tbody>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val rowRegex = Regex("""<tr[^>]*>(.*?)</tr>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val linkCellRegex = Regex("""<a[^>]+href="(subs/[^"]+)"[^>]*>(.*?)</a>(.*?)</td>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val htmlTagRegex = Regex("""<[^>]+>""")
    private val translatedFromRegex = Regex("""translated from\s+([A-Za-z -]+)""", RegexOption.IGNORE_CASE)
    private val downloadsRegex = Regex("""(\d+)\s*<span[^>]*>\s*downloads""", RegexOption.IGNORE_CASE)
    private val sizeKbRegex = Regex("""(\d+(?:\.\d+)?)\s*KB""", RegexOption.IGNORE_CASE)
    private val codeTokenRegex = Regex("""(?i)(?<![a-z0-9])([a-z]{2,5})-?0*(\d{2,5})(?![a-z0-9])""")

    suspend fun search(query: String, targetCode: String? = null): List<OnlineSubtitleCandidate> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return@withContext emptyList()
        val firstHtml = fetchText("$BASE_URL/index.php?search=${URLEncoder.encode(cleanQuery, "UTF-8")}")
        val first = firstHtml?.let { parseSearchHtml(it, targetCode) }.orEmpty()
        if (first.isNotEmpty()) return@withContext first

        val compact = cleanQuery.replace("-", "")
        if (compact != cleanQuery) {
            coroutineContext.ensureActive()
            val secondHtml = fetchText("$BASE_URL/index.php?search=${URLEncoder.encode(compact, "UTF-8")}")
            return@withContext secondHtml?.let { parseSearchHtml(it, targetCode) }.orEmpty()
        }
        emptyList()
    }

    suspend fun downloadChineseSrt(candidate: OnlineSubtitleCandidate): OnlineSubtitleResult? = withContext(Dispatchers.IO) {
        val detailUrl = buildSafeUrl(candidate.detailPath) ?: return@withContext null
        val detailHtml = fetchText(detailUrl) ?: return@withContext null
        val srtLinks = extractChineseSrtLinks(detailHtml)
        for ((langTag, href) in srtLinks) {
            coroutineContext.ensureActive()
            val srtUrl = buildSafeUrl(href) ?: continue
            val bytes = fetchBytes(srtUrl, MAX_SRT_BYTES) ?: continue
            val parsed = SrtParser.parseAndNormalize(SrtParser.decodeBytes(bytes))
            if (parsed.cues.size >= 5 && parsed.chineseCharCount >= 20) {
                return@withContext OnlineSubtitleResult(
                    candidate = candidate,
                    langTag = langTag,
                    parsed = parsed
                )
            }
        }
        null
    }

    suspend fun searchAndDownloadBest(
        query: String,
        targetCode: String? = null
    ): Pair<List<OnlineSubtitleCandidate>, OnlineSubtitleResult?> = withContext(Dispatchers.IO) {
        val candidates = search(query, targetCode)
        for (cand in candidates.take(4)) {
            coroutineContext.ensureActive()
            val downloaded = downloadChineseSrt(cand)
            if (downloaded != null) {
                return@withContext candidates to downloaded
            }
        }
        candidates to null
    }

    internal fun parseSearchHtml(html: String, targetCode: String?): List<OnlineSubtitleCandidate> {
        if (isBlockedByAntiBot(html)) return emptyList()
        val tbody = tbodyRegex.find(html)?.groupValues?.get(1) ?: return emptyList()
        val targetKeys = targetCode?.let(::codeMatchKeys)
        val out = mutableListOf<OnlineSubtitleCandidate>()

        for (rowMatch in rowRegex.findAll(tbody)) {
            val tr = rowMatch.groupValues[1]
            val linkMatch = linkCellRegex.find(tr) ?: continue
            val href = linkMatch.groupValues[1].trim()
            val title = htmlTagRegex.replace(linkMatch.groupValues[2], "").trim()
            val tail = htmlTagRegex.replace(linkMatch.groupValues[3], "").trim()
            if (href.isEmpty() || title.isEmpty()) continue

            if (targetKeys != null && targetKeys.isNotEmpty()) {
                val foundKeys = extractCodeKeys(title)
                if (foundKeys.none { it in targetKeys }) continue
            }

            var score = 0
            val srcLang = translatedFromRegex.find(tail)?.groupValues?.get(1)?.trim().orEmpty().ifEmpty { "Unknown" }
            val srcLower = srcLang.lowercase(Locale.ROOT)
            when {
                "chinese" in srcLower -> score += 1000
                "japanese" in srcLower -> score += 300
                "english" in srcLower -> score += 100
            }

            val rating = when {
                "Rated good" in tr || "👍" in tr -> { score += 200; 1 }
                "Rated bad" in tr || "👎" in tr -> { score -= 300; -1 }
                else -> 0
            }

            val downloads = downloadsRegex.find(tr)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            score += downloads.coerceAtMost(120)

            val sizeKb = sizeKbRegex.find(tr)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val sizeLabel = if (sizeKb > 0) "${sizeKb.toInt()} KB" else ""
            when {
                sizeKb in 10.0..400.0 -> score += 50
                sizeKb in 0.1..2.9 -> score -= 200
            }

            out.add(
                OnlineSubtitleCandidate(
                    title = title,
                    detailPath = href,
                    sourceLanguage = srcLang,
                    rating = rating,
                    downloads = downloads,
                    sizeLabel = sizeLabel,
                    score = score
                )
            )
        }
        return out.sortedByDescending { it.score }
    }

    internal fun extractChineseSrtLinks(detailHtml: String): List<Pair<String, String>> {
        if (isBlockedByAntiBot(detailHtml)) return emptyList()
        val results = mutableListOf<Pair<String, String>>()
        for (langTag in listOf("zh-CN", "zh-TW")) {
            val byId = Regex("""id="download_${Regex.escape(langTag)}"[^>]*href="([^"]+\.srt)"""", RegexOption.IGNORE_CASE)
                .find(detailHtml)?.groupValues?.get(1)
            val byHref = byId ?: Regex("""href="([^"]*-${Regex.escape(langTag)}\.srt)"""", RegexOption.IGNORE_CASE)
                .find(detailHtml)?.groupValues?.get(1)
            if (!byHref.isNullOrBlank()) {
                results.add(langTag to byHref)
            }
        }
        return results
    }

    private fun isBlockedByAntiBot(html: String): Boolean {
        val lower = html.take(4096).lowercase(Locale.ROOT)
        return "cf-challenge" in lower || "turnstile" in lower || "<title>just a moment" in lower
    }

    private fun codeMatchKeys(code: String): Set<String> {
        val m = codeTokenRegex.find(code) ?: return emptySet()
        val p = m.groupValues[1].uppercase(Locale.ROOT)
        val num = m.groupValues[2].toIntOrNull() ?: return emptySet()
        return setOf("$p-${num.toString().padStart(3, '0')}", "$p-$num")
    }

    private fun extractCodeKeys(text: String): Set<String> {
        val out = hashSetOf<String>()
        for (m in codeTokenRegex.findAll(text)) {
            val p = m.groupValues[1].uppercase(Locale.ROOT)
            val num = m.groupValues[2].toIntOrNull() ?: continue
            out.add("$p-${num.toString().padStart(3, '0')}")
            out.add("$p-$num")
        }
        return out
    }

    /**
     * Resolves [relativeOrAbsolute] strictly within https://www.subtitlecat.com; rejects off-origin or unsafe URLs.
     */
    internal fun buildSafeUrl(relativeOrAbsolute: String): String? {
        val trimmed = relativeOrAbsolute.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.any(Char::isISOControl) || '\\' in trimmed) return null
        val full = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> return null
            trimmed.startsWith("/") -> "$BASE_URL$trimmed"
            else -> "$BASE_URL/$trimmed"
        }
        val rawPath = full.substringAfter("://", "").substringAfter("/", "").substringBefore('?').substringBefore('#')
        if (rawPath.split('/').any { seg ->
                val lower = seg.lowercase(Locale.ROOT)
                seg == "." || seg == ".." || lower == "%2e" || lower == "%2e%2e" || lower == ".%2e" || lower == "%2e."
            }
        ) {
            return null
        }
        val ascii = runCatching {
            val parsed = URI(full.replace(" ", "%20"))
            URI(parsed.scheme, parsed.userInfo, parsed.host, parsed.port, parsed.path, parsed.query, null).toASCIIString()
        }.getOrNull() ?: return null

        val httpUrl = ascii.toHttpUrlOrNull() ?: return null
        if (!httpUrl.isHttps || !httpUrl.host.equals(ALLOWED_HOST, ignoreCase = true) || httpUrl.port != 443) {
            return null
        }
        if (httpUrl.encodedUsername.isNotEmpty() || httpUrl.encodedPassword.isNotEmpty()) return null
        if (httpUrl.pathSegments.any { it == "." || it == ".." || '\\' in it }) return null
        return httpUrl.toString()
    }

    private fun fetchText(url: String): String? = fetchBytes(url, MAX_HTML_BYTES)?.toString(Charsets.UTF_8)

    private fun fetchBytes(url: String, maxBytes: Int): ByteArray? {
        val safeUrl = buildSafeUrl(url) ?: return null
        val req = Request.Builder()
            .url(safeUrl)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36")
            .header("Accept", "text/html,application/xhtml+xml,*/*")
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                if (body.contentLength() > maxBytes) return@use null
                SrtParser.readBoundedBytes(body.byteStream(), maxBytes)
            }
        }.getOrNull()
    }
}
