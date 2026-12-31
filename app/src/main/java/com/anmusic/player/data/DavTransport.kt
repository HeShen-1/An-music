package com.anmusic.player.data

import com.anmusic.player.model.WebDavSource
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

internal object DavTransport {
    internal const val LEGACY_PC_SHARE_MESSAGE = "电脑端 anmusic-share 版本过旧，请更新到最新版后重试"
    private const val RATE_LIMITED_MESSAGE = "尝试次数过多，请稍后重试 (HTTP 429)"
    private val probeClient = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
        .build()

    internal fun checkPreAuthOptionsProbe(probeResponse: okhttp3.Response, expectedId: String) {
        val ids = probeResponse.headers("X-AnMusic-Device-Id")
        if (ids.size > 1) throw IOException("电脑设备标识无效")
        val raw = ids.singleOrNull()
        val actualId = LanPairing.deviceId(raw)
        if (raw != null && actualId == null) throw IOException("电脑设备标识无效")
        if (actualId != null) {
            if (!actualId.equals(expectedId, ignoreCase = true)) {
                throw IOException("电脑设备标识不匹配，请重新确认地址")
            }
            return
        }
        if (probeResponse.code == 429) {
            throw IOException(RATE_LIMITED_MESSAGE)
        }
        val legacyAnMusicRealm = probeResponse.code == 401 &&
            probeResponse.headers("WWW-Authenticate").any {
                it.trim().equals("""Basic realm="AnMusicShare"""", ignoreCase = true)
            }
        if (legacyAnMusicRealm) {
            throw IOException(LEGACY_PC_SHARE_MESSAGE)
        }
        throw IOException("电脑设备标识不匹配，请重新确认地址")
    }

    internal fun verifyLanPreAuthDeviceId(baseUrl: String, expectedDeviceId: String) {
        val expected = LanPairing.deviceId(expectedDeviceId) ?: throw IOException("电脑设备标识无效")
        val url = collection(baseUrl, "/")
        val probe = Request.Builder().url(url).method("OPTIONS", null).build()
        probeClient.newCall(probe).execute().use { resp ->
            checkPreAuthOptionsProbe(resp, expected)
        }
    }

    internal val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            var request = chain.request()
            val policy = requireNotNull(request.tag(Policy::class.java))
            if (policy.source.isLanPc) {
                val expectedId = LanPairing.deviceId(policy.source.deviceId)
                if (expectedId != null) {
                    val probe = Request.Builder()
                        .url(request.url)
                        .method("OPTIONS", null)
                        .build()
                    chain.proceed(probe).use { probeResponse ->
                        checkPreAuthOptionsProbe(probeResponse, expectedId)
                    }
                }
            }
            var mayAuthorize = true
            var hops = 0
            while (true) {
                val response = chain.proceed(request)
                if (response.code !in redirectCodes) return@addInterceptor response
                response.use {
                    if (++hops > 5) throw IOException("重定向次数过多")
                    val location = it.header("Location") ?: throw IOException("缺少重定向地址")
                    val next = request.url.resolve(location) ?: throw IOException("无效的重定向地址")
                    if (!isSafeUrl(next)) throw IOException("无效的重定向地址")
                    checkRedirect(request.url, next)
                    mayAuthorize = mayAuthorize && inScope(policy.source, next)
                    if (policy.listing && !inScope(policy.source, next)) throw IOException("目录重定向超出范围")
                    val builder = request.newBuilder().url(next).removeHeader("Authorization")
                    request = (if (mayAuthorize) authorizedOrIo(builder, policy.source, next) else builder).build()
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("redirect loop")
        }.build()
    internal val streamingClient = client.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()

    private val redirectCodes = setOf(301, 302, 303, 307, 308)
    private data class Policy(val source: WebDavSource, val listing: Boolean)

    internal fun checkRedirect(from: HttpUrl, to: HttpUrl) {
        if (from.isHttps && !to.isHttps) throw IOException("禁止 HTTPS 降级")
    }

    private fun isSafeUrl(url: HttpUrl): Boolean =
        url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty() && url.fragment == null &&
            url.pathSegments.none { '/' in it || '\\' in it || it.any(Char::isISOControl) || it == "." || it == ".." }

    private fun requireSafeUrl(url: HttpUrl) {
        require(isSafeUrl(url))
    }

    fun collection(base: String, path: String): HttpUrl {
        val url = base.trim().toHttpUrl()
        requireSafeUrl(url)
        require(url.query == null)
        val b = url.newBuilder()
        if (path.trim('/').isNotEmpty()) b.addEncodedPathSegments(path.trim('/'))
        val result = b.build()
        requireSafeUrl(result)
        return if (result.encodedPath.endsWith('/')) result else result.newBuilder().addPathSegment("").build()
    }

    fun validate(source: WebDavSource) {
        require(source.id.isNotBlank() && source.id != "." && source.id != ".." && '/' !in source.id)
        val root = collection(source.baseUrl, source.rootPath)
        require(root.isHttps || source.allowInsecureHttp) { "HTTP 需要明确授权" }
        require(within(collection(source.baseUrl, "/"), root))
    }

    private fun within(root: HttpUrl, url: HttpUrl): Boolean {
        val segments = root.pathSegments.dropLastWhile(String::isEmpty)
        return root.scheme == url.scheme && root.host == url.host && root.port == url.port &&
            url.pathSegments.take(segments.size) == segments
    }

    fun inScope(source: WebDavSource, url: HttpUrl): Boolean = runCatching {
        requireSafeUrl(url)
        validate(source)
        within(collection(source.baseUrl, source.rootPath), url)
    }.getOrDefault(false)

    private fun authorized(builder: Request.Builder, source: WebDavSource, url: HttpUrl): Request.Builder {
        builder.removeHeader("Authorization")
        if (inScope(source, url)) {
            require(source.credentialRef == null || source.password.isNotEmpty()) { "请重新输入 WebDAV 凭据" }
            WebDavClient.basicAuthHeader(source.username, source.password)?.let { builder.header("Authorization", it) }
        }
        return builder
    }

    private fun authorizedOrIo(builder: Request.Builder, source: WebDavSource, url: HttpUrl): Request.Builder =
        try {
            authorized(builder, source, url)
        } catch (e: IllegalArgumentException) {
            throw IOException(e.message ?: "WebDAV 凭据无效", e)
        }

    fun call(builder: Request.Builder, source: WebDavSource, url: HttpUrl, listing: Boolean, streaming: Boolean = false): Call {
        require(inScope(source, url)) { "WebDAV 地址超出范围或需要 HTTPS" }
        val request = authorized(builder.url(url), source, url).tag(Policy::class.java, Policy(source, listing)).build()
        val transport = if (streaming && !listing) streamingClient else client
        return transport.newCall(request).apply { if (listing) timeout().timeout(25, TimeUnit.SECONDS) }
    }

    fun mediaUri(sourceId: String, encodedPath: String): String =
        "anmusic-dav://media/" + okhttp3.HttpUrl.Builder().scheme("https").host("media")
            .addPathSegment(sourceId).addEncodedPathSegments(encodedPath.trimStart('/')).build().encodedPath.trimStart('/')

    fun resolveMedia(uri: String, sources: List<WebDavSource>): Pair<WebDavSource, HttpUrl> {
        if (uri.startsWith("anmusic-dav://media/")) {
            val ref = uri.replaceFirst("anmusic-dav://", "https://").toHttpUrl()
            val source = sources.singleOrNull { it.id == ref.pathSegments.first() } ?: throw IOException("网盘不可用")
            val path = ref.encodedPathSegments.drop(1).joinToString("/")
            val url = collection(source.baseUrl, "/").resolve("./" + path) ?: throw IOException("无效路径")
            require(inScope(source, url))
            return source to url
        }
        val url = uri.toHttpUrl()
        return (sources.singleOrNull { inScope(it, url) } ?: throw IOException("无法确定网盘来源")) to url
    }
}
