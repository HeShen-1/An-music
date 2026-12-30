package com.anmusic.player.data

import com.anmusic.player.model.LanDiscoveredPeer
import com.anmusic.player.model.LanPairingInput
import com.anmusic.player.model.WebDavSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

object LanPairing {
    internal const val SUPERSEDED_MESSAGE = "该电脑的旧局域网地址已被其他设备占用，请重新扫描或更新地址"
    const val DEFAULT_PORT = 9836
    const val DISCOVERY_UDP_PORT = 9837
    const val DISCOVERY_PROBE_PAYLOAD = "ANMUSIC_DISCOVER_V1"
    const val DISCOVERY_REPLY_MAGIC = "ANMUSIC_PEER_V1"
    const val MDNS_SERVICE_TYPE = "_anmusic-dav._tcp."
    const val DEFAULT_USERNAME = "anmusic"
    const val SCHEME = "anmusic-lan"

    private val deviceIdPattern = Regex("[A-Za-z0-9-]{1,64}")

    internal fun deviceId(value: String?): String? = value?.trim()?.takeIf(deviceIdPattern::matches)

    internal fun normalizedBaseUrl(baseUrl: String): String =
        (baseUrl.toHttpUrlOrNull()?.toString() ?: baseUrl.trim()).trimEnd('/').lowercase()

    internal fun isSupersededAddress(saved: WebDavSource?, address: String): Boolean =
        saved?.endpointSuperseded == true && normalizedBaseUrl(saved.baseUrl) == normalizedBaseUrl(address)

    /** Transient conflict signal when discovery observes a different PC occupying a saved PC's address. */
    internal fun findConflictingPeer(
        source: WebDavSource,
        discoveredPeers: List<LanDiscoveredPeer>
    ): LanDiscoveredPeer? {
        if (!source.isLanPc) return null
        val expectedId = deviceId(source.deviceId) ?: return null
        val srcBase = normalizedBaseUrl(source.baseUrl)
        if (discoveredPeers.any { peer ->
                normalizedBaseUrl(peer.baseUrl) == srcBase &&
                    deviceId(peer.deviceId)?.equals(expectedId, ignoreCase = true) == true
            }
        ) return null
        return discoveredPeers.firstOrNull { peer ->
            normalizedBaseUrl(peer.baseUrl) == srcBase &&
                deviceId(peer.deviceId)?.let { !it.equals(expectedId, ignoreCase = true) } == true
        }
    }

    fun parse(raw: String): Result<LanPairingInput> = runCatching {
        val text = raw.trim()
        require(text.isNotBlank() && text.none(Char::isISOControl)) { "请输入有效的电脑地址或配对码" }
        val shorthand = !text.startsWith("$SCHEME://", true) && !text.startsWith("http://", true)
        if (shorthand) {
            require("://" !in text && text.substringBefore(':', "").lowercase() !in reservedSchemes) {
                "只支持 HTTP 地址和 AnMusic 配对码"
            }
        }
        val uri = try {
            URI(if (shorthand) "$SCHEME://$text" else text)
        } catch (_: Exception) {
            throw IllegalArgumentException("电脑地址或配对码格式错误")
        }
        val authority = requireNotNull(uri.rawAuthority) { "缺少电脑地址" }
        require(uri.rawUserInfo == null && uri.rawFragment == null && !authority.endsWith(':')) { "电脑地址无效" }
        val host = requireNotNull(uri.host) { "电脑地址或端口无效" }
        require('%' !in host) { "电脑地址无效" }
        val port = if (uri.port != -1) uri.port else if (uri.scheme.equals("http", true)) 80 else DEFAULT_PORT
        require(port in 1..65535) { "端口必须在 1 到 65535 之间" }
        val query = uri.rawQuery.orEmpty().split('&').associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
        }
        val key = query["key"].orEmpty()
        require(key.none(Char::isISOControl)) { "密钥含有无效字符" }
        LanPairingInput(
            name = cleanName(query["name"], host),
            baseUrl = "http://$host:$port",
            rootPath = checkedRoot(query["root"] ?: uri.path),
            key = key, host = host, port = port, deviceId = deviceId(query["id"])
        )
    }

    internal fun cleanName(name: String?, host: String): String =
        name.orEmpty().filterNot(Char::isISOControl).trim().take(128).ifBlank { host }

    internal fun checkedRoot(path: String): String {
        val root = "/" + path.ifBlank { "/" }.trimStart('/')
        // DavTransport consumes encoded path segments. Check escaped separators and dot segments too.
        var decoded = root
        repeat(4) {
            require(decoded.none(Char::isISOControl) && '\\' !in decoded &&
                decoded.split('/').none { it == "." || it == ".." }) { "共享目录路径无效" }
            if (!escape.containsMatchIn(decoded)) return root
            decoded = URLDecoder.decode(decoded.replace("+", "%2B"), "UTF-8")
        }
        throw IllegalArgumentException("共享目录路径编码过多")
    }

    private val reservedSchemes = setOf("javascript", "file", "data", "ftp", "https", "http", SCHEME)
    private val escape = Regex("%[0-9a-fA-F]{2}")

    internal fun mdnsPeer(name: String?, host: String, port: Int, txt: Map<String, ByteArray>): LanDiscoveredPeer {
        val rawRoot = txt["root"]?.decodeToString(throwOnInvalidSequence = true)
        val root = if (rawRoot == null) "/" else checkedRoot(rawRoot)
        val version = txt["version"]?.decodeToString(throwOnInvalidSequence = true)?.trim()?.toIntOrNull() ?: 1
        require(version >= 1) { "不支持的局域网发现版本" }
        val keyRequired = txt["key"]?.decodeToString(throwOnInvalidSequence = true)?.trim() != "0"
        return LanDiscoveredPeer(
            cleanName(name, host), host, port,
            rootPath = root,
            version = version,
            keyRequired = keyRequired,
            deviceId = deviceId(txt["id"]?.toString(Charsets.UTF_8))
        )
    }

    fun parseDiscoveryReply(json: String, senderHost: String): LanDiscoveredPeer? = runCatching {
        val reply = JSONObject(json)
        require(reply.getString("magic") == DISCOVERY_REPLY_MAGIC)
        val version = (reply.get("version") as Number).toString().toInt()
        val port = (reply.get("port") as Number).toString().toInt()
        require(version >= 1 && port in 1..65535 && senderHost.isNotBlank())
        val host = if (':' in senderHost && !senderHost.startsWith('[')) "[$senderHost]" else senderHost
        require('%' !in host)
        require(URI("http://$host:$port").host == host)
        LanDiscoveredPeer(
            name = cleanName(reply.opt("name") as? String, host),
            host = host, port = port,
            rootPath = checkedRoot(reply.opt("root") as? String ?: "/"),
            version = version, keyRequired = reply.optBoolean("keyRequired", true),
            deviceId = deviceId(reply.opt("deviceId") as? String)
        )
    }.getOrNull()
}
