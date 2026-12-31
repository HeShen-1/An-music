package com.anmusic.player.subtitle

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.anmusic.player.data.LanPairing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class PcSubtitleJobStatus(
    val jobId: String,
    val status: String,
    val stage: String,
    val progress: Float,
    val detectedLang: String?,
    val cueCount: Int,
    val fromCache: Boolean,
    val error: String?
)

data class PcGeneratedSubtitle(
    val parsed: ParsedSubtitle,
    val detectedLang: String?,
    val fromCache: Boolean
)

/**
 * Client for pc-share's /_anmusic/subtitles endpoints (TinyASR + LAN Ollama translation).
 * Enforces the same credential-free OPTIONS X-AnMusic-Device-Id preflight and no-redirect policy
 * as DavTransport before transmitting Basic Auth credentials or audio streams.
 */
object PcShareSubtitleClient {

    private const val MAX_JSON_BYTES = 256 * 1024

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.MINUTES)
            .readTimeout(2, TimeUnit.MINUTES)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }

    internal fun buildBasicAuth(username: String, password: String): String? {
        if (username.isEmpty() && password.isEmpty()) return null
        return Credentials.basic(username.ifEmpty { "anmusic" }, password, Charsets.UTF_8)
    }

    internal fun parseJobJson(jsonText: String): PcSubtitleJobStatus {
        val obj = JSONObject(jsonText)
        return PcSubtitleJobStatus(
            jobId = obj.optString("jobId"),
            status = obj.optString("status", "error"),
            stage = obj.optString("stage", ""),
            progress = obj.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f),
            detectedLang = obj.optString("detectedLang").takeIf { it.isNotBlank() },
            cueCount = obj.optInt("cueCount", 0),
            fromCache = obj.optBoolean("fromCache", false),
            error = obj.optString("error").takeIf { it.isNotBlank() }
        )
    }

    /**
     * Verifies X-AnMusic-Device-Id via credential-free OPTIONS before sending Basic Auth or audio.
     */
    internal fun verifyLanDeviceIdentity(baseUrl: String, expectedDeviceId: String?) {
        val expected = LanPairing.deviceId(expectedDeviceId) ?: return
        val probeUrl = "${baseUrl.trimEnd('/')}/".toHttpUrlOrNull()
            ?: throw IOException("局域网电脑地址无效")
        val probe = Request.Builder()
            .url(probeUrl)
            .method("OPTIONS", null)
            .build()
        client.newCall(probe).execute().use { resp ->
            val ids = resp.headers("X-AnMusic-Device-Id")
            if (ids.size > 1) throw IOException("电脑设备标识无效")
            val raw = ids.singleOrNull()
            val actual = LanPairing.deviceId(raw)
            if (raw != null && actual == null) throw IOException("电脑设备标识无效")
            if (actual == null) {
                val legacyAnMusicRealm = resp.code == 401 &&
                    resp.headers("WWW-Authenticate").any {
                        it.trim().equals("""Basic realm="AnMusicShare"""", ignoreCase = true)
                    }
                if (legacyAnMusicRealm) {
                    throw IOException("电脑端 pc-share 版本过旧，请更新到支持字幕服务的版本")
                }
                throw IOException("电脑设备标识不匹配，请重新确认地址")
            }
            if (!actual.equals(expected, ignoreCase = true)) {
                throw IOException("电脑设备标识不匹配，请重新确认地址")
            }
        }
    }

    suspend fun generateFromDavPath(
        baseUrl: String,
        expectedDeviceId: String?,
        username: String,
        password: String,
        davPath: String,
        lang: String,
        translateToZh: Boolean,
        cacheKey: String,
        onProgress: (PcSubtitleJobStatus) -> Unit
    ): PcGeneratedSubtitle = withContext(Dispatchers.IO) {
        val base = baseUrl.trimEnd('/')
        verifyLanDeviceIdentity(base, expectedDeviceId)
        val auth = buildBasicAuth(username, password)
        val payload = JSONObject()
            .put("davPath", davPath)
            .put("lang", lang)
            .put("translateToZh", translateToZh)
            .put("cacheKey", cacheKey)
            .toString()

        val req = Request.Builder()
            .url("$base/_anmusic/subtitles/jobs")
            .apply { if (auth != null) header("Authorization", auth) }
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val created = executeJobRequest(req)
        onProgress(created)
        pollAndFetchResult(base, expectedDeviceId, auth, created, onProgress)
    }

    suspend fun generateFromLocalVideo(
        context: Context,
        videoUri: Uri,
        fileName: String,
        baseUrl: String,
        expectedDeviceId: String?,
        username: String,
        password: String,
        lang: String,
        translateToZh: Boolean,
        cacheKey: String,
        onProgress: (PcSubtitleJobStatus) -> Unit
    ): PcGeneratedSubtitle = withContext(Dispatchers.IO) {
        val base = baseUrl.trimEnd('/')
        // Verify device identity BEFORE spending time extracting audio or sending credentials
        verifyLanDeviceIdentity(base, expectedDeviceId)
        val auth = buildBasicAuth(username, password)
        onProgress(
            PcSubtitleJobStatus(
                jobId = "",
                status = "extracting",
                stage = "正在从手机视频无损提取纯音轨…",
                progress = 0.04f,
                detectedLang = null,
                cueCount = 0,
                fromCache = false,
                error = null
            )
        )

        val tempAudio = File(context.cacheDir, "anmusic_sub_upload_${System.currentTimeMillis()}.m4a")
        try {
            val extracted = extractAudioTrackLosslessly(context, videoUri, tempAudio)
            if (!extracted || !tempAudio.isFile || tempAudio.length() == 0L) {
                throw IOException("无法从当前视频提取音轨（可能是不支持的封装格式）")
            }
            coroutineContext.ensureActive()
            val mb = (tempAudio.length() / (1024.0 * 1024.0))
            onProgress(
                PcSubtitleJobStatus(
                    jobId = "",
                    status = "uploading",
                    stage = String.format("正在上传纯音轨到局域网电脑 (%.1f MB)…", mb),
                    progress = 0.10f,
                    detectedLang = null,
                    cueCount = 0,
                    fromCache = false,
                    error = null
                )
            )
            val qLang = URLEncoder.encode(lang, "UTF-8")
            val qKey = URLEncoder.encode(cacheKey, "UTF-8")
            val qName = URLEncoder.encode(fileName.substringBeforeLast('.') + ".m4a", "UTF-8")
            val trFlag = if (translateToZh) "1" else "0"
            val url = "$base/_anmusic/subtitles/jobs?lang=$qLang&translate=$trFlag&cacheKey=$qKey&filename=$qName"

            // Re-verify right before transmitting credentials and audio bytes
            verifyLanDeviceIdentity(base, expectedDeviceId)
            val req = Request.Builder()
                .url(url)
                .apply { if (auth != null) header("Authorization", auth) }
                .post(tempAudio.asRequestBody("audio/mp4".toMediaType()))
                .build()

            val created = executeJobRequest(req)
            onProgress(created)
            pollAndFetchResult(base, expectedDeviceId, auth, created, onProgress)
        } finally {
            runCatching { tempAudio.delete() }
        }
    }

    private suspend fun pollAndFetchResult(
        base: String,
        expectedDeviceId: String?,
        auth: String?,
        initial: PcSubtitleJobStatus,
        onProgress: (PcSubtitleJobStatus) -> Unit
    ): PcGeneratedSubtitle {
        var current = initial
        while (current.status != "done") {
            if (current.status == "error") {
                throw IOException(current.error ?: "电脑端字幕生成失败")
            }
            coroutineContext.ensureActive()
            delay(800)
            val pollReq = Request.Builder()
                .url("$base/_anmusic/subtitles/jobs/${current.jobId}")
                .apply { if (auth != null) header("Authorization", auth) }
                .get()
                .build()
            current = executeJobRequest(pollReq)
            onProgress(current)
        }

        val resReq = Request.Builder()
            .url("$base/_anmusic/subtitles/jobs/${current.jobId}/result")
            .apply { if (auth != null) header("Authorization", auth) }
            .get()
            .build()
        val srtBytes = client.newCall(resReq).execute().use { resp ->
            if (resp.code in 300..399) throw IOException("字幕服务不允许重定向")
            if (!resp.isSuccessful) throw IOException("获取电脑端字幕结果失败 (HTTP ${resp.code})")
            verifyResponseDeviceId(resp.headers("X-AnMusic-Device-Id"), expectedDeviceId)
            val body = resp.body ?: throw IOException("字幕结果为空")
            if (body.contentLength() > SrtParser.MAX_SUBTITLE_BYTES) throw IOException("字幕文件过大")
            SrtParser.readBoundedBytes(body.byteStream(), SrtParser.MAX_SUBTITLE_BYTES)
                ?: throw IOException("字幕文件过大")
        }
        val parsed = SrtParser.parseAndNormalize(SrtParser.decodeBytes(srtBytes))
        if (parsed.cues.isEmpty()) throw IOException("电脑端返回的字幕不包含有效时间轴")
        return PcGeneratedSubtitle(
            parsed = parsed,
            detectedLang = current.detectedLang,
            fromCache = current.fromCache
        )
    }

    private fun verifyResponseDeviceId(headers: List<String>, expectedDeviceId: String?) {
        val expected = LanPairing.deviceId(expectedDeviceId) ?: return
        if (headers.size > 1) throw IOException("电脑设备标识无效")
        val actual = LanPairing.deviceId(headers.singleOrNull())
        if (actual == null || !actual.equals(expected, ignoreCase = true)) {
            throw IOException("电脑设备标识不匹配，请重新确认地址")
        }
    }

    private fun executeJobRequest(req: Request): PcSubtitleJobStatus {
        client.newCall(req).execute().use { resp ->
            if (resp.code in 300..399) throw IOException("字幕服务不允许重定向")
            val bodyBytes = resp.body?.let { SrtParser.readBoundedBytes(it.byteStream(), MAX_JSON_BYTES) }
            val body = bodyBytes?.toString(Charsets.UTF_8).orEmpty()
            if (!resp.isSuccessful) {
                val hint = when (resp.code) {
                    401 -> "局域网电脑认证失败，请检查共享密钥"
                    404 -> "电脑端 pc-share 版本过旧，请更新到支持字幕服务的版本"
                    413 -> "音频流超出上传大小上限"
                    429 -> "电脑端字幕队列已满，请稍后再试"
                    else -> body.trim().take(120).ifEmpty { "HTTP ${resp.code}" }
                }
                throw IOException(hint)
            }
            return parseJobJson(body)
        }
    }

    private fun extractAudioTrackLosslessly(context: Context, videoUri: Uri, outputFile: File): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            extractor.setDataSource(context, videoUri, null)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || audioFormat == null) return false

            extractor.selectTrack(audioTrackIndex)
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxTrack = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocate(256 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                info.offset = 0
                info.size = extractor.readSampleData(buffer, 0)
                if (info.size < 0) break
                info.presentationTimeUs = extractor.sampleTime
                info.flags = extractor.sampleFlags
                muxer.writeSampleData(muxTrack, buffer, info)
                extractor.advance()
            }
            return true
        } catch (_: Exception) {
            return false
        } finally {
            runCatching {
                if (muxerStarted) muxer?.stop()
            }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }
}
