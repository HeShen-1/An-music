package com.anmusic.player.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import com.anmusic.player.model.LanDiscoveredPeer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import kotlin.coroutines.resume

/** Main-thread lifecycle. Each scan owns its callbacks so late results cannot repopulate a stopped scan. */
internal class LanDiscoveryManager(private val context: Context, private val scope: CoroutineScope) {
    private val found = MutableStateFlow<List<LanDiscoveredPeer>>(emptyList())
    val peers = found.asStateFlow()
    private val scanning = MutableStateFlow(false)
    val isDiscovering = scanning.asStateFlow()
    private var scan: Job? = null
    private val resolver = Mutex()

    fun start() {
        val previous = scan
        if (previous?.isActive == true) return
        scan = scope.launch {
            // A second refresh must not interrupt the first refresh's wait for teardown.
            if (previous != null) {
                withContext(NonCancellable) { previous.cancelAndJoin() }
                ensureActive()
            }
            val lock = runCatching {
                context.getSystemService(WifiManager::class.java)?.createMulticastLock("AnMusic:discovery")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
            try {
                found.value = emptyList()
                val results = mutableMapOf<String, LanDiscoveredPeer>()
                fun update(id: String, peer: LanDiscoveredPeer?) {
                    if (!isActive) return
                    if (peer == null) {
                        removeDiscoveredPeer(results, id)
                    } else {
                        results[id] = peer
                    }
                    found.value = results.values
                        .sortedBy { it.deviceId == null }
                        .distinctBy { it.deviceId?.lowercase() ?: it.addressKey }
                        .distinctBy { it.addressKey }
                        .sortedWith(compareBy({ it.name }, { it.addressKey }))
                }
                scanning.value = true
                launch { discoverServices { key, peer -> update("mdns:$key", peer) } }
                launch {
                    try {
                        probe { peer -> launch { update("udp:${peer.addressKey}", peer) } }
                    } catch (_: Exception) {
                        ensureActive() // UDP may be unavailable while DNS-SD still works.
                    }
                    if (isActive) {
                        if (results.isEmpty()) found.value = emptyList()
                        scanning.value = false
                    }
                }
                awaitCancellation() // Keep watching for DNS-SD changes while the list is visible.
            } finally {
                runCatching { lock?.release() }
            }
        }
    }

    fun stop() {
        scan?.cancel()
        scanning.value = false
        found.value = emptyList()
    }

    fun refresh() {
        stop()
        start()
    }

    private suspend fun discoverServices(update: (String, LanDiscoveredPeer?) -> Unit) = coroutineScope {
        val manager = runCatching { context.getSystemService(NsdManager::class.java) }.getOrNull()
            ?: return@coroutineScope
        val services = mutableMapOf<String, Job>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit

            override fun onServiceFound(info: NsdServiceInfo) {
                launch {
                    val name = info.serviceName ?: return@launch
                    if (services[name]?.isActive == true) return@launch
                    services[name] = launch {
                        try {
                            if (Build.VERSION.SDK_INT >= 34) {
                                observe(manager, info) { update(name, it) }
                            } else {
                                val resolved = resolver.withLock { resolve(manager, info) }
                                update(name, resolved?.let(::peer))
                            }
                        } catch (_: Exception) {
                            ensureActive()
                        }
                    }
                }
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                launch {
                    val name = info.serviceName ?: return@launch
                    services.remove(name)?.cancel()
                    update(name, null)
                }
            }
        }
        try {
            manager.discoverServices(LanPairing.MDNS_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            awaitCancellation()
        } catch (_: Exception) {
            ensureActive()
        } finally {
            runCatching { manager.stopServiceDiscovery(listener) }
        }
    }

    @RequiresApi(34)
    private suspend fun observe(manager: NsdManager, info: NsdServiceInfo, update: (LanDiscoveredPeer?) -> Unit) {
        val job = currentCoroutineContext().job
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = job.cancel()
            override fun onServiceInfoCallbackUnregistered() = job.cancel()
            override fun onServiceLost() { if (job.isActive) update(null) }
            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                if (job.isActive) peer(serviceInfo)?.let(update)
            }
        }
        manager.registerServiceInfoCallback(info, context.mainExecutor, callback)
        try {
            awaitCancellation()
        } finally {
            runCatching { manager.unregisterServiceInfoCallback(callback) }
        }
    }

    private fun canStopServiceResolution(): Boolean =
        Build.VERSION.SDK_INT >= 34 ||
            (Build.VERSION.SDK_INT == 33 &&
                android.os.ext.SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= 7)

    @Suppress("DEPRECATION")
    private suspend fun resolve(manager: NsdManager, info: NsdServiceInfo): NsdServiceInfo? {
        val supportsStop = canStopServiceResolution()
        // Older systems may still be finishing the previous scan's non-cancellable resolution.
        val retries = if (supportsStop) 3 else 20
        for (attempt in 0..retries) {
            val result = withTimeoutOrNull(5000) {
                suspendCancellableCoroutine<Pair<NsdServiceInfo?, Int>> { cont ->
                    val listener = object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) =
                            cont.resume(null to errorCode)
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) = cont.resume(serviceInfo to 0)
                    }
                    manager.resolveService(info, listener)
                    if (supportsStop) cont.invokeOnCancellation {
                        runCatching { manager.stopServiceResolution(listener) }
                    }
                }
            } ?: return null
            if (result.second != NsdManager.FAILURE_ALREADY_ACTIVE) return result.first
            if (attempt < retries) delay(250)
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun peer(info: NsdServiceInfo): LanDiscoveredPeer? = runCatching {
        val address = if (Build.VERSION.SDK_INT >= 34) {
            info.hostAddresses.firstOrNull { it is Inet4Address }
                ?: info.hostAddresses.firstOrNull { ip -> ip.hostAddress?.let { '%' !in it } == true }
        } else info.host
        val ip = requireNotNull(address?.hostAddress)
        val host = if (':' in ip) "[$ip]" else ip
        require(info.port in 1..65535 && '%' !in host)
        LanPairing.mdnsPeer(info.serviceName, host, info.port, info.attributes)
    }.getOrNull()

    private suspend fun probe(onPeer: (LanDiscoveredPeer) -> Unit) = withContext(Dispatchers.IO) {
        val targets = mutableSetOf(InetAddress.getByName("255.255.255.255"))
        runCatching {
            for (network in NetworkInterface.getNetworkInterfaces()) {
                if (network.isUp && !network.isLoopback) {
                    network.interfaceAddresses.mapNotNullTo(targets) { it.broadcast as? Inet4Address }
                }
            }
        }
        DatagramSocket().useForProbe { socket ->
            socket.broadcast = true
            val payload = LanPairing.DISCOVERY_PROBE_PAYLOAD.toByteArray()
            val buffer = ByteArray(4096)
            runProbeWindow(send = {
                for (address in targets) {
                    ensureActive()
                    runCatching {
                        socket.send(DatagramPacket(payload, payload.size, address, LanPairing.DISCOVERY_UDP_PORT))
                    }
                }
            }) { timeout ->
                ensureActive()
                socket.soTimeout = timeout
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    val json = String(buffer, packet.offset, packet.length, Charsets.UTF_8)
                    val host = packet.address.hostAddress ?: return@runProbeWindow
                    LanPairing.parseDiscoveryReply(json, host)?.let(onPeer)
                } catch (_: SocketTimeoutException) {
                    // The next deadline is either the retry or the end of this scan.
                }
            }
        }
    }
}

internal fun removeDiscoveredPeer(results: MutableMap<String, LanDiscoveredPeer>, id: String) {
    results.remove(id)?.let { removed ->
        val udpKey = "udp:${removed.addressKey}"
        if (results.entries.none { (key, value) -> key != udpKey && value.addressKey == removed.addressKey }) {
            results.remove(udpKey)
        }
    }
}

// Keep one socket open for both bursts. Continuous replies must not postpone the retry.
internal fun runProbeWindow(
    nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    send: () -> Unit,
    receive: (timeoutMs: Int) -> Unit
) {
    val start = nowMs()
    for (deadline in listOf(700L, 2500L)) {
        if (nowMs() - start >= 2500L) break
        send()
        while (true) {
            val remaining = deadline - (nowMs() - start)
            if (remaining <= 0) break
            receive(remaining.toInt())
        }
    }
}

// The blocked receiver cannot complete until receive returns. A child job with no work
// completes immediately on parent cancellation, closing the socket from the cancelling thread.
internal suspend fun DatagramSocket.useForProbe(block: (DatagramSocket) -> Unit) {
    val closer = Job(currentCoroutineContext().job)
    closer.invokeOnCompletion { runCatching { close() } }
    try {
        block(this)
    } finally {
        closer.complete()
    }
}
