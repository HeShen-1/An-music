package com.anmusic.player.data

import com.anmusic.player.security.atomicWrite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class JavVideoMetadata(
    val code: String,
    val title: String = "",
    val actresses: List<String> = emptyList(),
    val studio: String = "",
    val fetchedAtMs: Long = System.currentTimeMillis()
)

/**
 * Lightweight local cache for manually-fetched JAV code metadata (actresses, title, studio).
 */
internal class JavMetadataCache(
    private val file: File,
    private val maxEntries: Int = 4_000
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, JavVideoMetadata>()
    private val _metadata = MutableStateFlow<Map<String, JavVideoMetadata>>(emptyMap())
    val metadata = _metadata.asStateFlow()

    init {
        loadFromDisk()
    }

    private fun loadFromDisk() {
        if (!file.isFile || file.length() > 8L * 1024L * 1024L) return
        try {
            val arr = JSONArray(file.readText())
            synchronized(lock) {
                entries.clear()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val code = normalizeCodeKey(obj.optString("code"))
                    if (code.isEmpty()) continue
                    val actressesArr = obj.optJSONArray("actresses")
                    val actresses = buildList {
                        if (actressesArr != null) {
                            for (j in 0 until actressesArr.length()) {
                                actressesArr.optString(j)?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                            }
                        }
                    }
                    entries[code] = JavVideoMetadata(
                        code = code,
                        title = obj.optString("title", ""),
                        actresses = actresses,
                        studio = obj.optString("studio", ""),
                        fetchedAtMs = obj.optLong("fetchedAtMs", 0L)
                    )
                }
                trimLocked()
                _metadata.value = entries.toMap()
            }
        } catch (_: Exception) {
            synchronized(lock) {
                entries.clear()
                _metadata.value = emptyMap()
            }
        }
    }

    fun putAll(items: Collection<JavVideoMetadata>) {
        if (items.isEmpty()) return
        synchronized(lock) {
            var changed = false
            for (item in items) {
                val key = normalizeCodeKey(item.code)
                if (key.isEmpty()) continue
                val normalized = item.copy(code = key)
                if (entries[key] != normalized) {
                    entries.remove(key)
                    entries[key] = normalized
                    changed = true
                }
            }
            if (changed) {
                trimLocked()
                persistLocked()
                _metadata.value = entries.toMap()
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
            entries.values.forEach { item ->
                arr.put(
                    JSONObject()
                        .put("code", item.code)
                        .put("title", item.title)
                        .put("actresses", JSONArray(item.actresses))
                        .put("studio", item.studio)
                        .put("fetchedAtMs", item.fetchedAtMs)
                )
            }
            atomicWrite(file, arr.toString().toByteArray())
        } catch (_: Exception) {
            // Cache persistence is best-effort.
        }
    }

    companion object {
        fun normalizeCodeKey(code: String): String = code.trim().uppercase(Locale.ROOT)
    }
}

/**
 * Polite, manual-trigger public metadata lookup for JAV codes (no anti-bot bypass, gzip enabled).
 */
internal object JavMetadataScraper {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val articleSplitRegex = Regex("""<article\b""", RegexOption.IGNORE_CASE)
    private val articleEndRegex = Regex("""</article\s*>""", RegexOption.IGNORE_CASE)
    private val codeTagRegex = Regex("""<i\s+class="fa fa-circle-o"\s*></i>\s*([^<\s]+)""", RegexOption.IGNORE_CASE)
    private val actressLiRegex = Regex("""<li\s+class="actress-name"[^>]*>(.*?)</li>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val anchorTextRegex = Regex("""<a[^>]*>([^<]+)</a>""", RegexOption.IGNORE_CASE)
    private val studioRegex = Regex("""<i\s+class="fa fa-clone"\s*></i>\s*<a[^>]*>([^<]+)</a>""", RegexOption.IGNORE_CASE)
    private val imgAltRegex = Regex("""<img[^>]+alt="([^"]+)"""", RegexOption.IGNORE_CASE)
    private val headerTitleRegex = Regex("""<h2\s+class="archive-header-title"[^>]*>.*?<a[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val htmlTagRegex = Regex("""<[^>]+>""")
    private val nonAlnumRegex = Regex("""[^A-Z0-9]""")
    private val numericEntityRegex = Regex("""&#(\d+);""")
    private val hexEntityRegex = Regex("""&#x([0-9a-fA-F]+);""")

    suspend fun lookup(code: String): JavVideoMetadata? = withContext(Dispatchers.IO) {
        val cleanCode = JavMetadataCache.normalizeCodeKey(code)
        if (cleanCode.isEmpty()) return@withContext null
        val encoded = URLEncoder.encode(cleanCode, "UTF-8")
        val url = "https://av-wiki.net/?s=$encoded"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            .header("Accept", "text/html,application/xhtml+xml")
            .build()

        for (attempt in 0..1) {
            coroutineContext.ensureActive()
            val html = try {
                client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) null else resp.body?.string()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (!html.isNullOrBlank()) {
                return@withContext parseAvWikiSearchHtml(html, cleanCode)
            }
        }
        null
    }

    internal fun parseAvWikiSearchHtml(html: String, targetCode: String): JavVideoMetadata? {
        val targetCompact = nonAlnumRegex.replace(targetCode.uppercase(Locale.ROOT), "")
        if (targetCompact.isEmpty()) return null

        val parts = articleSplitRegex.split(html)
        if (parts.size < 2) return null

        for (i in 1 until parts.size) {
            val card = articleEndRegex.split(parts[i], limit = 2).firstOrNull().orEmpty()
            val foundCodeRaw = codeTagRegex.find(card)?.groupValues?.get(1)?.trim() ?: continue
            val foundCompact = nonAlnumRegex.replace(foundCodeRaw.uppercase(Locale.ROOT), "")
            if (foundCompact != targetCompact) continue

            val actresses = buildList {
                actressLiRegex.findAll(card).forEach { liMatch ->
                    anchorTextRegex.findAll(liMatch.groupValues[1]).forEach { aMatch ->
                        val name = unescapeHtml(aMatch.groupValues[1]).trim()
                        if (name.isNotEmpty() && name !in this) add(name)
                    }
                }
            }
            val studioRaw = studioRegex.find(card)?.groupValues?.get(1)?.let(::unescapeHtml)?.trim().orEmpty()
            val rawTitle = imgAltRegex.find(card)?.groupValues?.get(1)
                ?: headerTitleRegex.find(card)?.groupValues?.get(1)?.let { htmlTagRegex.replace(it, "") }
                ?: ""
            val title = unescapeHtml(rawTitle).trim()

            if (actresses.isEmpty() && title.isEmpty() && studioRaw.isEmpty()) return null
            return JavVideoMetadata(
                code = JavMetadataCache.normalizeCodeKey(targetCode),
                title = title,
                actresses = actresses,
                studio = studioRaw
            )
        }
        return null
    }

    internal fun unescapeHtml(text: String): String {
        var out = text
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#039;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
        out = numericEntityRegex.replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull()
            if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
        }
        out = hexEntityRegex.replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull(16)
            if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
        }
        return out
    }
}
