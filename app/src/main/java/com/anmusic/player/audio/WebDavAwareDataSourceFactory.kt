package com.anmusic.player.audio

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.*
import com.anmusic.player.data.DavTransport
import com.anmusic.player.model.WebDavSource
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

@UnstableApi
class WebDavAwareDataSourceFactory(context: Context, private val resolveCredentials: (WebDavSource) -> WebDavSource = { it }, sources: () -> List<WebDavSource>) : DataSource.Factory {
    private val factory = DefaultDataSource.Factory(context) { DavDataSource(sources, resolveCredentials) }
    override fun createDataSource(): DataSource = factory.createDataSource()
}

@UnstableApi
private class DavDataSource(private val sources: () -> List<WebDavSource>, private val resolve: (WebDavSource) -> WebDavSource) : BaseDataSource(true) {
    private var media: DavMediaStream? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        try {
            val stream = DavMediaStream(dataSpec.uri.toString(), sources, resolve)
            val range = dataSpec.httpRequestHeaders.entries.firstOrNull { it.key.equals("Range", true) }?.value
            val remaining = stream.open(dataSpec.position, dataSpec.length, range)
            media = stream
            transferStarted(dataSpec)
            return remaining
        } catch (e: Exception) {
            close()
            if (e is IOException) throw e
            throw IOException("无法打开网盘媒体", e)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = media?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
        if (count > 0) bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = media?.response?.request?.url?.let { Uri.parse(it.toString()) }
    override fun getResponseHeaders(): Map<String, List<String>> = media?.response?.headers?.toMultimap().orEmpty()
    override fun close() {
        val current = media ?: return
        media = null
        current.close()
        transferEnded()
    }
}

/** A reconnect continues the same Media3 transfer and never replays bytes already delivered. */
internal class DavMediaStream(
    private val uri: String,
    private val sources: () -> List<WebDavSource>,
    private val resolve: (WebDavSource) -> WebDavSource
) : java.io.Closeable {
    var response: Response? = null
        private set
    private var input: InputStream? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    private var position = 0L
    private var transferred = false
    private var retried = false
    private var boundSourceId: String? = null
    private var boundUrl: String? = null
    private var entityTag: String? = null
    private var lastModified: String? = null
    private var knownTotalLength: Long? = null

    fun open(start: Long, length: Long, range: String? = null): Long {
        remaining = length
        val useCustomRange = start == 0L && length == C.LENGTH_UNSET.toLong()
        val header = if (useCustomRange) range else {
            val end = if (length > 0) (start + length - 1).toString() else ""
            "bytes=$start-$end"
        }
        val requestedStart = if (useCustomRange && range != null) {
            Regex("""^bytes=(\d+)-""", RegexOption.IGNORE_CASE).find(range.trimStart())
                ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        } else start
        position = requestedStart
        connect(header)
        return remaining
    }

    private fun parseContentRange(header: String?): Triple<Long, Long, Long?>? {
        val m = header?.let(CONTENT_RANGE_REGEX::matchEntire) ?: return null
        val start = m.groupValues[1].toLongOrNull() ?: return null
        val end = m.groupValues[2].toLongOrNull() ?: return null
        val total = m.groupValues[3].takeIf { it != "*" }?.toLongOrNull()
        if (end < start) return null
        if (total != null && end >= total) return null
        return Triple(start, end, total)
    }

    private fun strongEtag(header: String?): String? {
        val trimmed = header?.trim() ?: return null
        return trimmed.takeIf { it.length >= 2 && it.startsWith('"') && it.endsWith('"') }
    }

    private fun connect(range: String?) {
        val (source, url) = DavTransport.resolveMedia(uri, sources())
        if (retried && (source.id != boundSourceId || url.toString() != boundUrl)) {
            throw IOException("网盘媒体来源已变更")
        }
        val builder = Request.Builder().header("Accept-Encoding", "identity")
        if (range != null) builder.header("Range", range)
        val validator = if (retried) entityTag ?: lastModified else null
        if (validator != null && range != null) {
            builder.header("If-Range", validator)
        }
        val result = DavTransport.call(builder, resolve(source), url, listing = false, streaming = true).execute()
        response = result
        try {
            val contentRange = result.header("Content-Range")
            if (result.code == 416 && contentRange == "bytes */$position" && (!retried || remaining < 0L)) {
                remaining = 0
                return
            }
            if (!result.isSuccessful) throw IOException("WebDAV HTTP ${result.code}")
            val body = result.body ?: throw EOFException()
            val responseEtag = strongEtag(result.header("ETag"))
            val responseLastMod = result.header("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
            var responseTotal: Long? = null
            var deliveredLength: Long? = null
            var hitResourceEnd = false

            if (result.code == 206) {
                val parsed = parseContentRange(contentRange)
                    ?: throw IOException("网盘返回了错误的音频范围")
                val (start, end, total) = parsed
                if (start != position) throw IOException("网盘返回了错误的音频范围")
                val span = end - start + 1
                if (body.contentLength() >= 0 && body.contentLength() != span) {
                    throw IOException("网盘返回了长度不匹配的音频范围")
                }
                deliveredLength = span
                responseTotal = total
                hitResourceEnd = total != null && end == total - 1
            } else if (result.code == 200) {
                if (retried && validator != null) {
                    throw IOException("媒体文件已更新，无法续传")
                }
                if (body.contentLength() >= 0) {
                    responseTotal = body.contentLength()
                    hitResourceEnd = true
                }
            }

            if (!retried) {
                boundSourceId = source.id
                boundUrl = url.toString()
                entityTag = responseEtag
                lastModified = responseLastMod
                knownTotalLength = responseTotal
            } else {
                if (entityTag != null && responseEtag != entityTag) {
                    throw IOException("媒体文件已更新，无法续传")
                }
                if (entityTag == null && lastModified != null && responseLastMod != lastModified) {
                    throw IOException("媒体文件已更新，无法续传")
                }
                if (knownTotalLength != null && responseTotal != null && responseTotal != knownTotalLength) {
                    throw IOException("媒体文件大小已变化，无法续传")
                }
            }

            val stream = body.byteStream()
            val skip = if (result.code == 200) position else 0L
            var left = skip
            while (left > 0) {
                val skipped = stream.skip(left)
                if (skipped > 0) left -= skipped else {
                    if (stream.read() < 0) throw EOFException()
                    left--
                }
            }
            val available = when {
                deliveredLength != null -> deliveredLength
                body.contentLength() >= 0 -> (body.contentLength() - skip).coerceAtLeast(0)
                else -> null
            }
            if (remaining < 0 && available != null) {
                remaining = available
            } else if (remaining > 0 && hitResourceEnd && available != null && available < remaining) {
                // Bounded range legitimately reached EOF before requested length; clamp remaining.
                remaining = available
            }
            input = stream
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (remaining != 0L) {
            val stream = input ?: return C.RESULT_END_OF_INPUT
            try {
                val size = if (remaining < 0) length else minOf(length.toLong(), remaining).toInt()
                val count = stream.read(buffer, offset, size)
                if (count < 0 && remaining > 0) throw EOFException("媒体数据不完整")
                if (count > 0) {
                    transferred = true
                    position += count
                    if (remaining >= 0) remaining -= count
                }
                return count
            } catch (e: IOException) {
                if (!transferred || retried || Thread.currentThread().isInterrupted) throw e
                retried = true
                close()
                connect("bytes=$position-")
            }
        }
        return C.RESULT_END_OF_INPUT
    }

    override fun close() {
        input = null
        response?.close()
        response = null
    }

    private companion object {
        val CONTENT_RANGE_REGEX = Regex("""^bytes (\d+)-(\d+)/(\d+|\*)$""")
    }
}
