package com.anmusic.player

import android.graphics.Bitmap
import com.anmusic.player.data.AppPersistenceRepository
import com.anmusic.player.data.LanPairing
import com.anmusic.player.data.RemoteImageLoader
import com.anmusic.player.data.WebDavClient
import com.anmusic.player.data.useForProbe
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.WebDavSource
import com.anmusic.player.security.EncryptedCredentialStore
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import javax.crypto.KeyGenerator

class V4LanShareTest {
    @get:Rule val temp = TemporaryFolder()
    private val source = WebDavSource(
        id = "desktop", name = "Home", baseUrl = "http://pc.local:9836", rootPath = "/share",
        username = LanPairing.DEFAULT_USERNAME, allowInsecureHttp = true, isLanPc = true
    )

    @Test fun fullPairingDecodesUtf8AndPreservesKeyCharacters() {
        val result = LanPairing.parse(
            " \nanmusic-lan://pc.local:1234?name=%E7%94%B5%E8%84%91+PC&key=a%2Bb%26%3D%25&root=%2FMy%20Music\r\n"
        ).getOrThrow()
        assertEquals("电脑 PC", result.name)
        assertEquals("a+b&=%", result.key)
        assertEquals("/My Music", result.rootPath)
        assertEquals("http://pc.local:1234", result.baseUrl)
        assertEquals(1234, result.port)
    }

    @Test fun keylessManualAndIpv6UseSchemeSpecificDefaults() {
        val bare = LanPairing.parse("pc.local").getOrThrow()
        assertEquals("http://pc.local:9836", bare.baseUrl)
        assertEquals("pc.local", bare.name)
        assertEquals("/", bare.rootPath)
        assertEquals("", bare.key)
        assertEquals(bare, LanPairing.parse("anmusic-lan://pc.local?name=").getOrThrow())
        assertEquals("http://192.168.1.10:1122", LanPairing.parse("192.168.1.10:1122").getOrThrow().baseUrl)
        assertEquals("http://pc:80", LanPairing.parse("http://pc/").getOrThrow().baseUrl)
        val http = LanPairing.parse("http://pc:8080/a+b").getOrThrow()
        assertEquals("http://pc:8080", http.baseUrl)
        assertEquals("/a+b", http.rootPath)
        assertEquals("http://[::1]:9836", LanPairing.parse("anmusic-lan://[::1]").getOrThrow().baseUrl)
        assertEquals("http://[::1]:65535", LanPairing.parse("[::1]:65535").getOrThrow().baseUrl)
    }

    @Test fun rejectsUnsafeAuthoritiesPortsSchemesAndTraversals() {
        listOf(
            "", "  \n", "anmusic-lan://", "http://user:secret@host", "user@host:9836", "http://pc#frag",
            "https://host", "javascript:alert(1)", "javascript:123", "file:80", "file:///tmp", "ftp://host", "pc:", "pc:0", "pc:65536",
            "pc:-1", "host:abc", "http://pc/a/../b", "http://pc/%2e%2e/b", "anmusic-lan://pc?root=../music",
            "anmusic-lan://pc?root=%2F%252e%252e%2Fx", "anmusic-lan://pc?root=%2Fabc%00def",
            "anmusic-lan://pc?root=%5C..%5Cabc", "anmusic-lan://pc?key=a%0Ab"
        ).forEach { assertTrue(it, LanPairing.parse(it).isFailure) }
    }

    @Test fun discoveryTrustsPacketSenderAndCleansDisplayMetadata() {
        val json = """{"magic":"ANMUSIC_PEER_V1","version":2,"name":"  My\nPC  ","port":9836,"root":"music","host":"attacker","keyRequired":false}"""
        val peer = requireNotNull(LanPairing.parseDiscoveryReply(json, "192.168.1.2"))
        assertEquals("MyPC", peer.name)
        assertEquals("192.168.1.2:9836", peer.addressKey)
        assertEquals("/music", peer.rootPath)
        assertEquals(2, peer.version)
        assertFalse(peer.keyRequired)
        assertNull(LanPairing.parseDiscoveryReply(json, " "))
        val minimal = """{"magic":"ANMUSIC_PEER_V1","version":1,"port":1}"""
        val fallback = requireNotNull(LanPairing.parseDiscoveryReply(minimal, "10.0.0.1"))
        assertEquals("10.0.0.1", fallback.name)
        assertTrue(fallback.keyRequired)
        assertEquals("/", fallback.rootPath)
        for (invalid in listOf("not json", "{}", json.replace("PEER", "OTHER"), json.replace(":2,", ":0,"),
            json.replace("9836", "0"), json.replace("9836", "65536"), json.replace("9836", "1.5"),
            json.replace("music", "../escape"))) {
            assertNull(invalid, LanPairing.parseDiscoveryReply(invalid, "10.0.0.1"))
        }
    }

    @Test fun discoveryRejectsScopedIpv6ButAcceptsUnscopedIpv6() {
        val json = """{"magic":"ANMUSIC_PEER_V1","version":1,"port":9836}"""
        for (host in listOf("fe80::1%wlan0", "[fe80::1%3]", "fe80::1%25wlan0")) {
            assertNull(host, LanPairing.parseDiscoveryReply(json, host))
        }
        assertEquals("http://[2001:db8::1]:9836", LanPairing.parseDiscoveryReply(json, "2001:db8::1")?.baseUrl)
    }

    @Test fun cancellingProbeClosesSocketAndInterruptsReceive() = runBlocking {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { socket ->
            socket.soTimeout = 5000
            val ready = CompletableDeferred<Unit>()
            val receiver = launch(Dispatchers.IO) {
                try {
                    socket.useForProbe {
                        ready.complete(Unit)
                        it.receive(DatagramPacket(ByteArray(1), 1))
                    }
                } catch (e: SocketException) {
                    ensureActive()
                    throw e
                }
            }
            withTimeout(2000) {
                ready.await()
                receiver.cancelAndJoin()
            }
            assertTrue(socket.isClosed)
        }
    }

    @Test fun mixedListingKeepsImagesOutOfMediaItemsAndRejectsSvg() {
        fun row(path: String, mime: String = "", directory: Boolean = false) = """
            <response><href>$path</href><propstat><prop>
            <resourcetype>${if (directory) "<collection/>" else ""}</resourcetype>
            <getcontenttype>$mime</getcontenttype><getcontentlength>123</getcontentlength>
            </prop><status>HTTP/1.1 200 OK</status></propstat></response>"""
        val images = listOf("B.JPG", "d.jpeg", "e.png", "f.webp", "g.Gif", "h.bmp", "i.heic", "j.heif")
        val rows = row("z.jpg/", directory = true) + row("a.mp3", "audio/mpeg") + row("C.mp4", "video/mp4") +
            images.reversed().joinToString("") { row(it) } + row("k.dat", "IMAGE/AVIF; q=1") +
            row("l.mp3", "image/png") + row("icon.svg", "image/png") + row("unsafe.jpg", "IMAGE/SVG+XML; charset=UTF-8") +
            row("hidden.svg") + row("setup.exe") + row("archive.zip") + row("../outside.jpg")
        val xml = """<multistatus xmlns="DAV:">$rows</multistatus>"""
        val entries = WebDavClient.parse(source, "${source.baseUrl}/share/".toHttpUrl(), xml.byteInputStream())
        assertEquals(listOf("z.jpg", "a.mp3", "B.JPG", "C.mp4") + images.drop(1) + listOf("k.dat", "l.mp3"),
            entries.map { it.name })
        assertTrue(entries.first().isDirectory)
        assertFalse(entries.first().isImage)
        assertEquals(listOf(MediaKind.AUDIO, MediaKind.VIDEO), entries.mapNotNull { it.mediaItem?.kind })
        assertEquals(images + listOf("k.dat", "l.mp3"), entries.filter { it.isImage }.map { it.name })
        entries.filter { it.isImage }.forEach {
            assertNull(it.mediaItem)
            assertEquals(123L, it.sizeBytes)
            assertEquals("${source.baseUrl}/share/${it.name}", it.fullUrl)
        }
    }

    @Test fun testConnectionPreservesAuthAndThrottleErrors() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val errors = mapOf(401 to "密钥或账号密码错误 (HTTP 401)", 429 to "尝试次数过多，请稍后重试 (HTTP 429)")
        errors.keys.forEach { status ->
            server.createContext("/$status/") { it.sendResponseHeaders(status, -1); it.close() }
        }
        server.start()
        try {
            errors.forEach { (status, message) ->
                val pc = source.copy(baseUrl = "http://127.0.0.1:${server.address.port}", rootPath = "/$status")
                assertEquals(message, WebDavClient.testConnection(pc).exceptionOrNull()?.message)
            }
        } finally {
            server.stop(0)
        }
    }

    @Test fun lanFlagRoundTripsAndOldJsonDefaultsToWebDav() {
        val state = AppPersistenceRepository.PersistedState(webDavSources = listOf(source))
        val json = AppPersistenceRepository.toJson(state)
        assertEquals(source, AppPersistenceRepository.fromJson(json).webDavSources.single())
        json.getJSONArray("webDavSources").getJSONObject(0).remove("isLanPc")
        assertEquals(source.copy(isLanPc = false), AppPersistenceRepository.fromJson(json).webDavSources.single())
    }

    @Test fun encryptedPasswordRotationReplacesOnlyCommittedCredentials() = runBlocking {
        val dir = temp.newFolder()
        val secrets = temp.newFolder()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = EncryptedCredentialStore(secrets) { key }
        val repo = AppPersistenceRepository(dir, credentials = store)
        suspend fun save(draft: WebDavSource) = repo.update { it.copy(webDavSources = listOf(draft)) }.webDavSources.single()
        val first = save(source.copy(password = "synthetic-old"))
        val renamed = save(first.copy(name = "Office"))
        assertEquals(first.credentialRef, renamed.credentialRef)
        val second = save(renamed.copy(password = "synthetic-new"))
        assertTrue(second.isLanPc)
        assertNotEquals(first.credentialRef, second.credentialRef)
        assertNull(store.get(requireNotNull(first.credentialRef)))
        assertEquals("", second.password)
        assertEquals("synthetic-new", repo.sourceForAccess(second).password)
        assertFalse(listOf(dir, secrets).flatMap { it.listFiles().orEmpty().toList() }.filter(File::isFile)
            .any { "synthetic-" in it.readText() })

        assertTrue(File(dir, "anmusic_state_v1.tmp").mkdir())
        assertTrue(runCatching { save(second.copy(password = "synthetic-failed")) }.isFailure)
        assertEquals(listOf(second.credentialRef), secrets.list()?.toList())
        val reopened = AppPersistenceRepository(dir, credentials = store)
        assertEquals(second, reopened.load().webDavSources.single())
        assertEquals("synthetic-new", reopened.sourceForAccess(second).password)
    }

    @Test fun imageEvictionReturnsNullToAllActiveWaiters() = runBlocking {
        val task = CompletableDeferred<Bitmap?>()
        val waiters = List(2) {
            async(start = CoroutineStart.UNDISPATCHED) { RemoteImageLoader.awaitImage(task) }
        }
        task.cancel() // The same shared task cancellation used by evictSource.
        waiters.forEach { assertNull(it.await()) }
    }

    @Test fun imageWaitDoesNotSwallowCallerCancellation() = runBlocking {
        val task = CompletableDeferred<Bitmap?>()
        val caller = launch(start = CoroutineStart.UNDISPATCHED) {
            RemoteImageLoader.awaitImage(task)
            fail("A cancelled caller must not continue loading images")
        }
        caller.cancelAndJoin()
        assertTrue(task.isActive)
        task.cancel()
    }

    @Test fun imageScopeRejectsOtherHostsPortsAndEscapes() {
        val base = source.baseUrl
        assertNotNull(RemoteImageLoader.scopedUrl(source, "$base/share/album/art%20work.jpg"))
        listOf("file:///share/image.jpg", "$base/share2/a.jpg", "$base/share/../x.jpg", "$base/share/a%2Fb.jpg",
            "http://user@pc.local:9836/share/a.jpg", "http://pc.local/share/a.jpg", "http://elsewhere:9836/share/a.jpg",
            "https://pc.local:9836/share/a.jpg").forEach { assertNull(it, RemoteImageLoader.scopedUrl(source, it)) }
    }

    @Test fun imageBucketClampsBeforeRounding() {
        assertEquals(96, RemoteImageLoader.imageBucket(96))
        assertEquals(320, RemoteImageLoader.imageBucket(383))
        assertEquals(4096, RemoteImageLoader.imageBucket(4096))
        assertEquals(4096, RemoteImageLoader.imageBucket(Int.MAX_VALUE))
    }

    @Test fun sampleSizesRoundUpWithoutOverflow() {
        assertEquals(1, RemoteImageLoader.sampleSize(80, 120, 120))
        assertEquals(3, RemoteImageLoader.sampleSize(500, 1025, 512))
        assertEquals(4, RemoteImageLoader.sampleSize(1025, 500, 512, powerOfTwo = true))
        assertEquals(8, RemoteImageLoader.sampleSize(4096, 10, 512, powerOfTwo = true))
        assertEquals(2, RemoteImageLoader.sampleSize(Int.MAX_VALUE, 1, Int.MAX_VALUE - 1))
        assertThrows(IllegalArgumentException::class.java) { RemoteImageLoader.sampleSize(1, 1, 0) }
    }

    @Test fun imageLimitAppliesToDeclaredAndActualStreamLengths() {
        val limit = 20 * 1024 * 1024
        assertEquals(limit.toLong(), RemoteImageLoader.MAX_IMAGE_BYTES)
        val data = ByteArray(limit + 1)
        val untouched = data.inputStream()
        assertNull(RemoteImageLoader.readBounded(untouched, limit + 1L))
        assertEquals(data.size, untouched.available())
        assertNull(RemoteImageLoader.readBounded(data.inputStream(), -1))
        assertNull(RemoteImageLoader.readBounded(data.inputStream(), limit.toLong()))
        assertEquals(limit, RemoteImageLoader.readBounded(data.inputStream(0, limit), limit.toLong())?.size)
        val small = "small".toByteArray()
        assertArrayEquals(small, RemoteImageLoader.readBounded(small.inputStream(), 1))
    }
}
