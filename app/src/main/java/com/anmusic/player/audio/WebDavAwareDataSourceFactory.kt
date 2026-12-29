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
    private var response: Response? = null
    private var stream: InputStream? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        try {
            val (source, url) = DavTransport.resolveMedia(dataSpec.uri.toString(), sources())
            val builder = Request.Builder().header("Accept-Encoding", "identity")
            dataSpec.httpRequestHeaders.entries.firstOrNull { it.key.equals("Range", true) }?.value?.let { builder.header("Range", it) }
            if (dataSpec.position != 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
                val end = if (dataSpec.length > 0) (dataSpec.position + dataSpec.length - 1).toString() else ""
                builder.header("Range", "bytes=${dataSpec.position}-$end")
            }
            val result = DavTransport.call(builder, resolve(source), url, false).execute()
            response = result
            if (result.code == 416 && result.header("Content-Range") == "bytes */${dataSpec.position}") {
                remaining = 0
                stream = java.io.ByteArrayInputStream(ByteArray(0))
                transferStarted(dataSpec)
                return 0
            }
            if (!result.isSuccessful) throw IOException("WebDAV HTTP ${result.code}")
            if (result.code == 206 && dataSpec.position > 0 &&
                result.header("Content-Range")?.startsWith("bytes ${dataSpec.position}-") != true) throw IOException("网盘返回了错误的音频范围")
            val body = result.body ?: throw EOFException()
            val input = body.byteStream()
            val skip = if (result.code == 200) dataSpec.position else 0L
            var left = skip
            while (left > 0) {
                val skipped = input.skip(left)
                if (skipped > 0) left -= skipped else {
                    if (input.read() < 0) throw EOFException()
                    left--
                }
            }
            remaining = if (dataSpec.length >= 0) dataSpec.length else
                body.contentLength().let { if (it >= 0) (it - skip).coerceAtLeast(0) else it }
            stream = input
            transferStarted(dataSpec)
            return remaining
        } catch (e: Exception) {
            close()
            throw IOException("无法打开网盘媒体", e)
        }
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val count = stream?.read(buffer, offset, if (remaining < 0) length else minOf(length.toLong(), remaining).toInt()) ?: -1
        if (count < 0 && remaining > 0) throw EOFException("媒体数据不完整")
        if (count > 0) {
            if (remaining >= 0) remaining -= count
            bytesTransferred(count)
        }
        return count
    }
    override fun getUri(): Uri? = response?.request?.url?.let { Uri.parse(it.toString()) }
    override fun getResponseHeaders(): Map<String, List<String>> = response?.headers?.toMultimap().orEmpty()
    override fun close() {
        response?.close()
        response = null
        if (stream != null) {
            stream = null
            transferEnded()
        }
    }
}
