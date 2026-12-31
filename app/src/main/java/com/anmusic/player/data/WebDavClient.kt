package com.anmusic.player.data

import com.anmusic.player.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.InputStream
import java.io.FilterInputStream
import java.util.Base64
import java.util.Locale
import kotlin.coroutines.resume

object WebDavClient {
    data class ListResult(val entries: List<WebDavEntry>, val errorMessage: String? = null, val deviceId: String? = null)

    fun validateSource(source: WebDavSource) = DavTransport.validate(source)
    fun basicAuthHeader(username: String, password: String): String? =
        if (username.isEmpty() && password.isEmpty()) null else
            "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray())

    fun buildTargetUrl(baseUrl: String, relativePath: String) = DavTransport.collection(baseUrl, relativePath).toString()

    suspend fun testConnection(source: WebDavSource): Result<Int> {
        val result = listDirectory(source, source.rootPath)
        return result.errorMessage?.let { Result.failure(IOException(it)) } ?: Result.success(result.entries.size)
    }

    suspend fun listDirectory(source: WebDavSource, relativePath: String): ListResult = try {
        val startedAt = System.nanoTime()
        val url = DavTransport.collection(source.baseUrl, relativePath)
        val body = """<propfind xmlns="DAV:"><prop><displayname/><getcontentlength/><getcontenttype/><resourcetype/></prop></propfind>"""
        val call = DavTransport.call(Request.Builder().method("PROPFIND", body.toRequestBody("application/xml".toMediaType()))
            .header("Depth", "1"), source, url, true)
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val message = e.message?.takeIf {
                        it == "电脑设备标识无效" || it == "电脑设备标识不匹配，请重新确认地址" ||
                            it == LanPairing.SUPERSEDED_MESSAGE || it == DavTransport.LEGACY_PC_SHARE_MESSAGE ||
                            it.contains("HTTP 429")
                    } ?: "目录连接失败"
                    cont.resume(ListResult(emptyList(), message))
                }
                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            check(it.code == 207) {
                                when (it.code) {
                                    401 -> "密钥或账号密码错误 (HTTP 401)"
                                    429 -> "尝试次数过多，请稍后重试 (HTTP 429)"
                                    else -> "WebDAV HTTP ${it.code}"
                                }
                            }
                            val data = requireNotNull(it.body)
                            val entries = parse(source, it.request.url, data.byteStream(), data.contentType()?.charset()?.name()) {
                                check(cont.isActive && System.nanoTime() - startedAt < 25_000_000_000L) { "目录请求已取消或超时" }
                            }
                            val ids = it.headers("X-AnMusic-Device-Id")
                            val deviceId = LanPairing.deviceId(ids.singleOrNull())
                            check(!source.isLanPc || ids.isEmpty() || deviceId != null) { "电脑设备标识无效" }
                            val expectedId = LanPairing.deviceId(source.deviceId)
                            if (source.isLanPc && expectedId != null) {
                                check(deviceId != null && deviceId.equals(expectedId, ignoreCase = true)) {
                                    "电脑设备标识不匹配，请重新确认地址"
                                }
                            }
                            ListResult(entries, deviceId = deviceId)
                        }
                    } catch (e: Exception) { ListResult(emptyList(), e.message ?: "目录无效") }
                    cont.resume(result)
                }
            })
        }
    } catch (e: CancellationException) { throw e }
      catch (e: Exception) { ListResult(emptyList(), e.message ?: "目录无效") }

    internal const val MAX_BYTES = 4L * 1024 * 1024
    private data class Props(var name: String = "", var mime: String = "", var size: Long = 0, var directory: Boolean = false)

    internal fun parse(source: WebDavSource, finalUrl: HttpUrl, input: InputStream, encoding: String? = null,
                       checkActive: () -> Unit = {}): List<WebDavEntry> {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        val limited = object : FilterInputStream(input) {
            var remaining = MAX_BYTES
            private fun count(n: Int): Int {
                if (n > 0) remaining -= n
                if (remaining < 0) throw IOException("目录响应过大")
                return n
            }
            override fun read(): Int = super.read().also { if (it >= 0) count(1) }
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                count(super.read(b, off, minOf(len.toLong(), remaining + 1).toInt()))
        }
        parser.setInput(limited, encoding)
        val parent = DavTransport.collection(finalUrl.toString(), "/")
        val baseSegments = DavTransport.collection(source.baseUrl, "/").pathSegments.dropLastWhile(String::isEmpty).size
        val parentSegments = parent.pathSegments.dropLastWhile(String::isEmpty)
        val entries = linkedMapOf<List<String>, WebDavEntry>()
        var responses = 0
        var href = ""
        var status = ""
        var props = Props()
        var accepted: Props? = null
        val path = mutableListOf<String>()
        val value = StringBuilder()
        while (true) {
            checkActive()
            when (parser.nextToken()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.DOCDECL -> throw IOException("禁止 DTD")
                XmlPullParser.START_TAG -> {
                    path.add(if (parser.namespace == "DAV:") parser.name else "")
                    require(path.size <= 64)
                    value.setLength(0)
                    if (path.size == 1) require(path[0] == "multistatus")
                    if (path == responsePath) {
                        require(++responses <= 5001) { "目录条目过多" }
                        href = ""
                        accepted = null
                    }
                    if (path == propstatPath) { props = Props(); status = "" }
                    if (path == propPath + listOf("resourcetype", "collection")) props.directory = true
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> value.append(parser.text.orEmpty())
                XmlPullParser.END_TAG -> {
                    when (path) {
                        responsePath + "href" -> href = value.toString().trim()
                        propstatPath + "status" -> status = value.toString().trim()
                        propPath + "displayname" -> props.name = value.toString()
                        propPath + "getcontentlength" -> props.size = value.toString().trim().toLongOrNull() ?: 0
                        propPath + "getcontenttype" -> props.mime = value.toString().trim()
                        propstatPath -> if (okStatus.matches(status)) {
                            val old = accepted
                            accepted = if (old == null) props else Props(props.name.ifBlank { old.name },
                                props.mime.ifBlank { old.mime }, maxOf(props.size, old.size), old.directory || props.directory)
                        }
                        responsePath -> {
                            val url = parent.resolve(href)
                            val p = accepted
                            if (url != null && href.isNotBlank() && p != null && url.query == null && DavTransport.inScope(source, url)) {
                                val segments = url.pathSegments.dropLastWhile(String::isEmpty)
                                if (segments.size == parentSegments.size + 1 && segments.dropLast(1) == parentSegments) {
                                    val encoded = "/" + url.encodedPathSegments.drop(baseSegments).dropLastWhile(String::isEmpty).joinToString("/")
                                    val name = p.name.ifBlank { segments.last() }
                                    val ext = segments.last().substringAfterLast('.', "").lowercase(Locale.ROOT)
                                    val mime = p.mime.substringBefore(';').trim().lowercase(Locale.ROOT)
                                    val svg = ext == "svg" || ext == "svgz" || mime == "image/svg+xml"
                                    val image = !p.directory && !svg && (ext in imageExtensions || mime.startsWith("image/"))
                                    val kind = if (p.directory || image || svg) null else LocalMediaScanner.classifyKind(ext, mime)
                                    val uri = DavTransport.mediaUri(source.id, encoded)
                                    val item = kind?.let {
                                        LocalMediaItem(id = uri, uri = uri, title = name.substringBeforeLast('.'),
                                            folderName = parentSegments.lastOrNull() ?: source.name,
                                            folderPath = uri.substringBeforeLast('/'), mimeType = p.mime,
                                            formatLabel = ext.uppercase(Locale.ROOT), sizeBytes = p.size, kind = it,
                                            isWebDav = true, webDavSourceId = source.id, webDavRemotePath = encoded)
                                    }
                                    if (p.directory || image || item != null) entries.putIfAbsent(segments,
                                        WebDavEntry(name, encoded, url.toString(), p.directory, p.size, p.mime, item, isImage = image))
                                }
                            }
                        }
                    }
                    path.removeAt(path.lastIndex)
                    value.setLength(0)
                }
            }
        }
        return entries.values.sortedWith(compareByDescending<WebDavEntry> { it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) })
    }

    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    private val responsePath = listOf("multistatus", "response")
    private val propstatPath = responsePath + "propstat"
    private val propPath = propstatPath + "prop"
    private val okStatus = Regex("""HTTP/\d+(?:\.\d+)?\s+2\d\d(?:\s+.*)?""")
}
