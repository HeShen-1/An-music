package com.anmusic.player

import com.anmusic.player.data.*
import com.anmusic.player.model.WebDavSource
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WebDavTransportTest {
    private fun source(base: String) = WebDavSource("scope-1", "Test", base, "user", "synthetic", "/music", true)
    private fun server() = HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
    private fun url(server: HttpServer) = "http://127.0.0.1:${server.address.port}"
    private fun row(href: String, status: Int = 200) = """<response><href>$href</href><propstat><prop><getcontenttype>audio/mpeg</getcontenttype></prop><status>HTTP/1.1 $status OK</status></propstat></response>"""
    private fun xml(rows: String) = """<multistatus xmlns="DAV:">$rows</multistatus>"""

    @Test fun propfindDepthFollowsCollectionAndResolvesEncodedChildrenOnce() = runBlocking {
        val http = server()
        val base = url(http)
        var method = ""
        var depth = ""
        var authed = false
        http.createContext("/dav/music/start/") { ex ->
            ex.responseHeaders.add("Location","/dav/music/nested/")
            ex.sendResponseHeaders(301,-1)
            ex.close()
        }
        val rows = row("A+B%20%C3%A9.mp3") + row("/dav/music/nested/A+B%20%C3%A9.mp3") +
            row("$base/dav/music/nested/track.mp3") + row("missing.mp3",404) + row("../outside.mp3") + row("file:///tmp/no.mp3")
        http.createContext("/dav/music/nested/") { ex ->
            method = ex.requestMethod
            depth = ex.requestHeaders.getFirst("Depth")
            authed = ex.requestHeaders.getFirst("Authorization") != null
            val bytes = xml(rows).toByteArray()
            ex.sendResponseHeaders(207,bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        http.start()
        try {
            val src = source("$base/dav")
            val result = WebDavClient.listDirectory(src,"/music/start")
            assertNull(result.errorMessage)
            assertEquals("PROPFIND",method)
            assertEquals("1",depth)
            assertTrue(authed)
            assertEquals(listOf("A+B é.mp3","track.mp3"),result.entries.map { it.name })
            val media = result.entries.first().mediaItem!!
            assertEquals(src.id,media.webDavSourceId)
            val (bound, target) = DavTransport.resolveMedia(media.uri,listOf(src,src.copy(id="other")))
            assertEquals(src,bound)
            assertEquals("/dav/music/nested/A+B%20%C3%A9.mp3",target.encodedPath)
        } finally { http.stop(0) }
    }

    @Test fun playbackRedirectSendsRangeButNoOriginCredentialsToAnotherPort() {
        val origin = server()
        val cdn = server()
        var firstAuth = false
        var secondAuth = true
        var range = ""
        val observed = mutableListOf<String>()
        cdn.createContext("/data") { ex ->
            secondAuth = ex.requestHeaders.containsKey("Authorization")
            range = ex.requestHeaders.getFirst("Range")
            ex.sendResponseHeaders(206,1)
            ex.responseBody.use { it.write(42) }
        }
        origin.createContext("/music/file") { ex ->
            firstAuth = ex.requestHeaders.containsKey("Authorization")
            observed.add(ex.requestHeaders.getFirst("Range"))
            ex.responseHeaders.add("Location",url(cdn) + "/data")
            ex.sendResponseHeaders(302,-1)
            ex.close()
        }
        origin.start(); cdn.start()
        try {
            val src = source(url(origin))
            for (offset in listOf(0,80)) {
                val expected = "bytes=$offset-"
                DavTransport.call(Request.Builder().header("Range",expected),src,(src.baseUrl + "/music/file").toHttpUrl(),false)
                    .execute().use { assertEquals(206,it.code) }
                assertTrue(firstAuth); assertFalse(secondAuth); assertEquals(expected,range)
            }
            assertEquals(listOf("bytes=0-","bytes=80-"),observed)
        } finally { origin.stop(0); cdn.stop(0) }
    }

    @Test fun tlsOriginAndCdnKeepRangeIsolateAuthAndForbidDowngradeWithOptIn() {
        val cert = okhttp3.tls.HeldCertificate.Builder().commonName("loopback").addSubjectAlternativeName("127.0.0.1").build()
        val serverKeys = okhttp3.tls.HandshakeCertificates.Builder().heldCertificate(cert).build()
        val trust = okhttp3.tls.HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        fun https() = com.sun.net.httpserver.HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            httpsConfigurator = com.sun.net.httpserver.HttpsConfigurator(serverKeys.sslContext())
        }
        val origin = https()
        val cdn = https()
        val clear = server()
        val originAuth = mutableListOf<Boolean>()
        val cdnAuth = mutableListOf<Boolean>()
        val ranges = mutableListOf<String>()
        var clearRequests = 0
        clear.createContext("/") { ex -> clearRequests++; ex.sendResponseHeaders(200,-1); ex.close() }
        cdn.createContext("/") { ex ->
            cdnAuth.add(ex.requestHeaders.containsKey("Authorization"))
            ranges.add(ex.requestHeaders.getFirst("Range"))
            ex.sendResponseHeaders(206,1); ex.responseBody.use { it.write(42) }
        }
        origin.createContext("/") { ex ->
            originAuth.add(ex.requestHeaders.containsKey("Authorization"))
            val location = if (ex.requestURI.path.endsWith("down")) url(clear) else "https://127.0.0.1:${cdn.address.port}/cdn"
            ex.responseHeaders.add("Location",location)
            ex.sendResponseHeaders(302,-1); ex.close()
        }
        origin.start(); cdn.start(); clear.start()
        try {
            val client = DavTransport.client.newBuilder().sslSocketFactory(trust.sslSocketFactory(),trust.trustManager).build()
            val src = source("https://127.0.0.1:${origin.address.port}")
            fun call(path: String, offset: Int) = client.newCall(DavTransport.call(Request.Builder().header("Range","bytes=$offset-"),
                src,(src.baseUrl + "/music/" + path).toHttpUrl(), false).request())
            for (offset in listOf(0,100)) call("audio",offset).execute().use { assertEquals(206,it.code) }
            assertThrows(IOException::class.java) { call("down",0).execute().close() }
            assertEquals(listOf(true,true,true),originAuth)
            assertEquals(listOf(false,false),cdnAuth)
            assertEquals(listOf("bytes=0-","bytes=100-"),ranges)
            assertEquals(0,clearRequests)
        } finally { clear.stop(0); cdn.stop(0); origin.stop(0) }
    }

    @Test fun scopeSchemeNamespaceDtdEntrySizeAndEncoding() {
        val src = source("https://host.test/dav")
        val dir = "https://host.test/dav/music/".toHttpUrl()
        assertFalse(DavTransport.inScope(src,"https://host.test.evil/dav/music/x".toHttpUrl()))
        assertFalse(DavTransport.inScope(src,"https://host.test/dav/music2/x".toHttpUrl()))
        assertFalse(DavTransport.inScope(src,dir.resolve("a%2Fb")!!))
        assertThrows(IOException::class.java) { DavTransport.checkRedirect(dir,"http://host.test/dav/music/".toHttpUrl()) }
        assertThrows(IllegalArgumentException::class.java) { WebDavClient.validateSource(src.copy(baseUrl="http://host.test",allowInsecureHttp=false)) }
        fun parse(text: String) = WebDavClient.parse(src,dir,text.byteInputStream())
        assertThrows(Exception::class.java) { parse("<multistatus/>") }
        assertThrows(Exception::class.java) { parse("<!DOCTYPE multistatus>" + xml("")) }
        assertThrows(Exception::class.java) { parse(xml(row("a.mp3").repeat(5002))) }
        assertThrows(Exception::class.java) { parse(xml(" ".repeat(WebDavClient.MAX_BYTES.toInt()))) }
        val utf16 = ("<?xml version=\"1.0\" encoding=\"UTF-16\"?>" + xml(row("新歌.mp3"))).toByteArray(Charsets.UTF_16)
        assertEquals("新歌.mp3", WebDavClient.parse(src,dir,utf16.inputStream()).single().name)
    }

    @Test fun navigationAndDeletionInvalidateOldRowsEvenWhenPreviousCallFinishesLate() = runBlocking {
        val start = CompletableDeferred<Unit>()
        val late = CompletableDeferred<Unit>()
        val browser = WebDavBrowser { _, path ->
            if (path == "/old") { start.complete(Unit); withContext(NonCancellable) { late.await() } }
            WebDavClient.ListResult(listOf(com.anmusic.player.model.WebDavEntry(path,path,path,false)))
        }
        val src = source("https://host.test")
        browser.navigate(this,src,"/old")
        start.await()
        browser.navigate(this,src,"/new")
        assertTrue(browser.listing.value.loading)
        assertTrue(browser.listing.value.entries.isEmpty())
        yield()
        assertEquals("/new",browser.listing.value.entries.single().name)
        browser.clear(src.id)
        late.complete(Unit); yield()
        assertNull(browser.listing.value.sourceId)
        assertTrue(browser.listing.value.entries.isEmpty())
    }

    @Test fun cancellationReleasesCallerWhileListingIsWaiting() = runBlocking {
        val http = server()
        val received = CountDownLatch(1)
        val finish = CountDownLatch(1)
        http.createContext("/") { ex -> received.countDown(); finish.await(5,TimeUnit.SECONDS); ex.close() }
        http.start()
        try {
            val job = launch(Dispatchers.Default) { WebDavClient.listDirectory(source(url(http)),"/music") }
            assertTrue(received.await(3,TimeUnit.SECONDS))
            withTimeout(1000) { job.cancelAndJoin() }
        } finally { finish.countDown(); http.stop(0) }
    }

    @Test fun asyncUnsafeRedirectFailsWithIoErrorInsteadOfCrashingDispatcherThread() = runBlocking {
        val http = server()
        http.createContext("/") { ex ->
            ex.responseHeaders.add("Location", "/music/#fragment")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        http.start()
        val uncaught = mutableListOf<Throwable>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> synchronized(uncaught) { uncaught.add(e) } }
        try {
            val src = source(url(http))
            val listResult = WebDavClient.listDirectory(src, "/")
            assertNotNull(listResult.errorMessage)
            val loader = RemoteImageLoader(this, { listOf(src) }, { it })
            assertNull(loader.load(src.id, "${src.baseUrl}/cover.jpg", 128))
            assertTrue("Unexpected uncaught exception on OkHttp dispatcher: $uncaught", uncaught.isEmpty())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
            http.stop(0)
        }
    }

    @Test fun parsesPrefixedPcShareXmlAcrossNestedFoldersAndIgnoresUnnamespacedPropstatChildren() {
        val src = WebDavSource("pc-1", "PC", "http://192.168.1.9:9836", "anmusic", "secret", "/", allowInsecureHttp = true, isLanPc = true)
        val rootUrl = "http://192.168.1.9:9836/".toHttpUrl()
        val prefixedXml = """<?xml version="1.0" encoding="UTF-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/</D:href><D:propstat><D:prop><D:displayname>/</D:displayname><D:getcontentlength>0</D:getcontentlength><D:getcontenttype>httpd/unix-directory</D:getcontenttype><D:resourcetype><D:collection></D:collection></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
              <D:response><D:href>/%E9%9F%B3%E4%B9%90/</D:href><D:propstat><D:prop><D:displayname>音乐</D:displayname><D:getcontentlength>0</D:getcontentlength><D:getcontenttype>httpd/unix-directory</D:getcontenttype><D:resourcetype><D:collection></D:collection></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
            </D:multistatus>"""
        val rootEntries = WebDavClient.parse(src, rootUrl, prefixedXml.byteInputStream())
        assertEquals(1, rootEntries.size)
        assertTrue(rootEntries.single().isDirectory)
        assertEquals("音乐", rootEntries.single().name)
        assertEquals("/%E9%9F%B3%E4%B9%90", rootEntries.single().path)

        val folderUrl = DavTransport.collection(src.baseUrl, rootEntries.single().path)
        val childXml = """<?xml version="1.0" encoding="UTF-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/%E9%9F%B3%E4%B9%90/</D:href><D:propstat><D:prop><D:displayname>音乐</D:displayname><D:getcontentlength>0</D:getcontentlength><D:getcontenttype>httpd/unix-directory</D:getcontenttype><D:resourcetype><D:collection></D:collection></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
              <D:response><D:href>/%E9%9F%B3%E4%B9%90/%E5%AD%90%E7%9B%AE%E5%BD%95/</D:href><D:propstat><D:prop><D:displayname>子目录</D:displayname><D:getcontentlength>0</D:getcontentlength><D:getcontenttype>httpd/unix-directory</D:getcontenttype><D:resourcetype><D:collection></D:collection></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
              <D:response><D:href>/%E9%9F%B3%E4%B9%90/%E6%AD%8C%E6%9B%B2.mp3</D:href><D:propstat><D:prop><D:displayname>歌曲.mp3</D:displayname><D:getcontentlength>1024</D:getcontentlength><D:getcontenttype>audio/mpeg</D:getcontenttype><D:resourcetype></D:resourcetype></D:prop><D:status>HTTP/1.1 200 OK</D:status><status>HTTP/1.1 404 Not Found</status></D:propstat></D:response>
            </D:multistatus>"""
        val childEntries = WebDavClient.parse(src, folderUrl, childXml.byteInputStream())
        assertEquals(2, childEntries.size)
        assertTrue(childEntries[0].isDirectory)
        assertEquals("子目录", childEntries[0].name)
        assertEquals("/%E9%9F%B3%E4%B9%90/%E5%AD%90%E7%9B%AE%E5%BD%95", childEntries[0].path)
        assertFalse(childEntries[1].isDirectory)
        assertEquals("歌曲.mp3", childEntries[1].name)
        val media = requireNotNull(childEntries[1].mediaItem)
        val (resolvedSrc, resolvedUrl) = DavTransport.resolveMedia(media.uri, listOf(src))
        assertEquals(src, resolvedSrc)
        assertEquals("/%E9%9F%B3%E4%B9%90/%E6%AD%8C%E6%9B%B2.mp3", resolvedUrl.encodedPath)
    }
}
