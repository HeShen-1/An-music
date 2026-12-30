package com.anmusic.player

import com.anmusic.player.subtitle.PcShareSubtitleClient
import com.anmusic.player.subtitle.SrtParser
import com.anmusic.player.subtitle.SubtitleCatScraper
import com.anmusic.player.subtitle.SubtitleCue
import com.anmusic.player.subtitle.SubtitleRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.ServerSocket
import java.nio.charset.Charset

class SubtitleModuleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesStandardSrtAndWebVttAndStripsTags() {
        val raw = """
            WEBVTT

            NOTE comment block to ignore

            00:01.200 --> 00:03.500 align:start
            <i>你好</i>，{\an8}世界！

            00:00:05,000 --> 00:00:08,250
            第二行字幕<br/><br/>换行测试
        """.trimIndent()

        val parsed = SrtParser.parseAndNormalize(raw)
        assertEquals(2, parsed.cues.size)
        assertEquals(1_200L, parsed.cues[0].startMs)
        assertEquals(3_500L, parsed.cues[0].endMs)
        assertEquals("你好，世界！", parsed.cues[0].text)
        assertEquals("第二行字幕\n换行测试", parsed.cues[1].text)
        assertTrue(parsed.chineseCharCount >= 10)
        assertTrue(parsed.normalizedSrt.contains("00:00:01,200 --> 00:00:03,500"))

        // M1 regression: re-parsing normalized SRT containing <br><br> must preserve all lines in 1 cue
        val reparsed = SrtParser.parseAndNormalize(parsed.normalizedSrt)
        assertEquals(2, reparsed.cues.size)
        assertEquals("第二行字幕\n换行测试", reparsed.cues[1].text)
    }

    @Test
    fun repairsMachineTranslatedFullWidthTimestamps() {
        val malformed = """
            1
            00：00：20.270-> 00：00：38.420
              你好，这是修复测试。

            2
            00：00：38.420—> 00：00：53.790
              第二句对话。
        """.trimIndent()

        val parsed = SrtParser.parseAndNormalize(malformed)
        assertEquals(2, parsed.cues.size)
        assertEquals(2, parsed.fixedTimestampLines)
        assertEquals(20_270L, parsed.cues[0].startMs)
        assertEquals(38_420L, parsed.cues[0].endMs)
        assertTrue(parsed.normalizedSrt.contains("00:00:20,270 --> 00:00:38,420"))
    }

    @Test
    fun decodesUtf8BomGb18030AndBig5BytesAndEnforcesStreamBounds() {
        val text = "1\n00:00:01,000 --> 00:00:03,000\n中文字幕编码测试\n"
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)
        assertEquals(text, SrtParser.decodeBytes(utf8Bom))

        val gbkBytes = text.toByteArray(Charset.forName("GB18030"))
        assertEquals(text, SrtParser.decodeBytes(gbkBytes))

        // M1 regression: Big5 traditional Chinese must decode cleanly instead of mojibake under GB18030
        val trad = "1\n00:00:01,000 --> 00:00:03,000\n這是繁體中文字幕測試，請問準備好了嗎？\n"
        val big5Bytes = trad.toByteArray(Charset.forName("Big5"))
        assertEquals(trad, SrtParser.decodeBytes(big5Bytes))

        // H7/H8 regression: bounded stream read rejects oversized streams early
        val ok = SrtParser.readBoundedBytes(ByteArrayInputStream(ByteArray(100)), maxBytes = 100)
        assertNotNull(ok)
        assertNull(SrtParser.readBoundedBytes(ByteArrayInputStream(ByteArray(101)), maxBytes = 100))
    }

    @Test
    fun findsActiveCueWithOffsetOverlapsAndLongDurationCues() {
        val parsed = SrtParser.parseAndNormalize(
            """
            1
            00:00:10,000 --> 00:00:12,000
            第一句

            2
            00:00:11,000 --> 00:00:13,000
            同时出现的第二句
            """.trimIndent()
        )
        assertEquals("第一句", SrtParser.findActiveCueText(parsed.cues, 10_500L, offsetMs = 0L))
        assertEquals("第一句\n同时出现的第二句", SrtParser.findActiveCueText(parsed.cues, 11_500L, offsetMs = 0L))
        assertNull(SrtParser.findActiveCueText(parsed.cues, 10_500L, offsetMs = 1_000L))
        assertEquals("第一句", SrtParser.findActiveCueText(parsed.cues, 11_500L, offsetMs = 1_000L))
        assertEquals("第一句", SrtParser.findActiveCueText(parsed.cues, 9_500L, offsetMs = -1_000L))

        // M1 regression: long cue spanning >60s and >12 intervening short cues must remain visible
        val longList = mutableListOf(SubtitleCue(0L, 120_000L, "长时标题"))
        for (i in 1..15) {
            longList.add(SubtitleCue(i * 1_000L, i * 1_000L + 500L, "短句$i"))
        }
        assertEquals("长时标题", SrtParser.findActiveCueText(longList, 16_000L))
        assertEquals("长时标题", SrtParser.findActiveCueText(longList, 75_000L))

        assertEquals("0.0s", SrtParser.formatOffsetLabel(0L))
        assertEquals("+0.5s", SrtParser.formatOffsetLabel(500L))
        assertEquals("-2.0s", SrtParser.formatOffsetLabel(-2_000L))
    }

    @Test
    fun repositoryPersistsCacheGuardsDurationFallbackAndDerivesSafParent() {
        val dir = tempFolder.newFolder("subtitles")
        val repo1 = SubtitleRepository(dir)
        val parsed = SrtParser.parseAndNormalize("1\n00:00:01,000 --> 00:00:04,000\n持久化测试字幕\n")

        val saved = repo1.saveNormalizedSubtitle(
            canonicalUri = "content://media/external/video/media/1001",
            javCode = "SONE-340",
            label = "SubtitleCat (zh-CN)",
            source = "online",
            normalizedSrt = parsed.normalizedSrt,
            durationMs = 7_200_000L,
            fileSizeBytes = 2_000_000_000L
        )
        assertNotNull(saved)
        repo1.updateOffset(saved!!.mediaKey, 1_500L)
        repo1.updateEnabled(saved.mediaKey, false)

        val repo2 = SubtitleRepository(dir)
        val reloaded = repo2.getRecord("content://media/external/video/media/1001")
        assertNotNull(reloaded)
        assertEquals(1_500L, reloaded!!.offsetMs)
        assertEquals(false, reloaded.enabled)
        assertEquals(1, repo2.readCuesForRecord(reloaded).size)

        // Compatible duration (~same cut) matches by JAV code fallback
        val sameCut = repo2.getRecord("content://media/external/video/media/9999", javCode = "sone-340", durationMs = 7_205_000L)
        assertNotNull(sameCut)

        // H8 regression: wildly different duration (e.g. 10-min clip of same JAV code) must NOT reuse mismatched subtitle
        val diffCut = repo2.getRecord("content://media/external/video/media/8888", javCode = "sone-340", durationMs = 600_000L)
        assertNull(diffCut)

        // H7 regression: SAF nested subfolder parent derivation
        assertEquals("primary:Download/Subfolder", SubtitleRepository.deriveParentSafDocId("primary:Download/Subfolder/video.mp4"))
        assertEquals("primary:", SubtitleRepository.deriveParentSafDocId("primary:video.mp4"))

        repo2.remove("content://media/external/video/media/1001")
        assertNull(repo2.getRecord("content://media/external/video/media/1001"))
    }

    @Test
    fun parsesSubtitleCatSearchTableAndEnforcesSameOriginUrls() {
        val html = """
            <table><tbody>
              <tr>
                <td><a href="subs/535/SSNI-497%20AZER.html">SSNI-497 AZER</a> (translated from Japanese)</td>
                <td class="sub-table__stars"><span title="Rated bad by users">👎</span></td>
                <td>96 KB</td>
                <td>15 <span class="sub-table__metric-unit">downloads</span></td>
              </tr>
              <tr>
                <td><a href="subs/373/SSNI-497-4K60fps-C.html">SSNI-497-4K60fps-C</a> (translated from Chinese)</td>
                <td class="sub-table__stars"><span title="Rated good by users">👍</span></td>
                <td>73 KB</td>
                <td>17 <span class="sub-table__metric-unit">downloads</span></td>
              </tr>
              <tr>
                <td><a href="subs/999/SSNI-4970.html">SSNI-4970 Unrelated</a> (translated from Chinese)</td>
                <td class="sub-table__stars"><span title="Rated good by users">👍</span></td>
                <td>80 KB</td>
                <td>99 <span class="sub-table__metric-unit">downloads</span></td>
              </tr>
            </tbody></table>
        """.trimIndent()

        val candidates = SubtitleCatScraper.parseSearchHtml(html, targetCode = "SSNI-497")
        assertEquals(2, candidates.size)
        assertEquals("SSNI-497-4K60fps-C", candidates[0].title)
        assertEquals("Chinese", candidates[0].sourceLanguage)
        assertEquals(1, candidates[0].rating)

        val blocked = SubtitleCatScraper.parseSearchHtml("<html><title>Just a moment...</title>cf-challenge</html>", "SSNI-497")
        assertTrue(blocked.isEmpty())

        val detailHtml = """
            <a id="download_zh-TW" href="/subs/579/SSNI-497-zh-TW.srt">Download</a>
            <a id="download_zh-CN" href="/subs/537/SSNI-497-zh-CN.srt">Download</a>
        """.trimIndent()
        val links = SubtitleCatScraper.extractChineseSrtLinks(detailHtml)
        assertEquals(listOf("zh-CN" to "/subs/537/SSNI-497-zh-CN.srt", "zh-TW" to "/subs/579/SSNI-497-zh-TW.srt"), links)

        // H6 regression: reject off-origin, plaintext http, protocol-relative, and traversal URLs
        assertNotNull(SubtitleCatScraper.buildSafeUrl("/subs/537/SSNI-497-zh-CN.srt"))
        assertNull(SubtitleCatScraper.buildSafeUrl("https://evil.example/subs/a.srt"))
        assertNull(SubtitleCatScraper.buildSafeUrl("http://www.subtitlecat.com/subs/a.srt"))
        assertNull(SubtitleCatScraper.buildSafeUrl("//evil.example/subs/a.srt"))
        assertNull(SubtitleCatScraper.buildSafeUrl("/subs/../secret.srt"))
    }

    @Test
    fun pcShareClientVerifiesDeviceIdentityBeforeSendingCredentials() {
        val status = PcShareSubtitleClient.parseJobJson(
            """{"jobId":"abc123","status":"translating","stage":"正在使用 Ollama 翻译 (20/100)","progress":0.68,"detectedLang":"ja","cueCount":100,"fromCache":false}"""
        )
        assertEquals("abc123", status.jobId)
        assertEquals("translating", status.status)
        assertEquals("ja", status.detectedLang)
        assertEquals(100, status.cueCount)
        assertEquals(0.68f, status.progress, 0.001f)
        assertNull(status.error)

        assertNull(PcShareSubtitleClient.buildBasicAuth("", ""))
        val header = PcShareSubtitleClient.buildBasicAuth("", "ABCD-1234")
        assertNotNull(header)
        assertTrue(header!!.startsWith("Basic "))

        // H1 regression: credential-free OPTIONS preflight accepts matching deviceId and rejects wrong deviceId
        val serverSocket = ServerSocket(0)
        val port = serverSocket.localPort
        val seenAuth = java.util.concurrent.atomic.AtomicBoolean(false)
        val responder = Thread {
            repeat(2) { idx ->
                serverSocket.accept().use { sock ->
                    val reader = sock.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Authorization:", ignoreCase = true)) seenAuth.set(true)
                    }
                    val devId = if (idx == 0) "11111111-2222-4333-8444-555555555555" else "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
                    val resp = "HTTP/1.1 401 Unauthorized\r\nX-AnMusic-Device-Id: $devId\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    sock.getOutputStream().write(resp.toByteArray())
                    sock.getOutputStream().flush()
                }
            }
        }
        responder.start()
        try {
            PcShareSubtitleClient.verifyLanDeviceIdentity(
                baseUrl = "http://127.0.0.1:$port",
                expectedDeviceId = "11111111-2222-4333-8444-555555555555"
            )
            assertFalse("OPTIONS preflight must not send Authorization header", seenAuth.get())

            var mismatchThrew = false
            try {
                PcShareSubtitleClient.verifyLanDeviceIdentity(
                    baseUrl = "http://127.0.0.1:$port",
                    expectedDeviceId = "11111111-2222-4333-8444-555555555555"
                )
            } catch (_: IOException) {
                mismatchThrew = true
            }
            assertTrue("Mismatched X-AnMusic-Device-Id must be rejected", mismatchThrew)
        } finally {
            responder.join(3_000)
            serverSocket.close()
        }
    }
}
