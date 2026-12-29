package com.anmusic.player.data

import com.anmusic.player.model.LanPairingInput

/**
 * Pure JVM-testable parser for LAN PC pairing codes and manual host:port addresses.
 * Full implementation lives in the backend workstream.
 */
object LanPairing {
    const val DEFAULT_PORT = 9836
    const val DISCOVERY_UDP_PORT = 9837
    const val DISCOVERY_PROBE_PAYLOAD = "ANMUSIC_DISCOVER_V1"
    const val DISCOVERY_REPLY_MAGIC = "ANMUSIC_PEER_V1"
    const val MDNS_SERVICE_TYPE = "_anmusic-dav._tcp."
    const val DEFAULT_USERNAME = "anmusic"
    const val SCHEME = "anmusic-lan"

    fun parse(raw: String): Result<LanPairingInput> =
        Result.failure(IllegalArgumentException("LAN pairing parser stub"))
}
