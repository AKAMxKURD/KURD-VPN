package com.kurd.vpn.core

enum class TunnelState { IDLE, PREPARING, CONNECTING, CONNECTED, RECONNECTING, STOPPING, ERROR }
enum class SplitMode { ALL_APPS, ALL_EXCEPT_SELECTED }

data class TunnelConfig(
    val methodId: String,
    val localPort: Int = 10808,
    val dnsServer: String = "1.1.1.1",
    val mtu: Int = 1400,
    val splitMode: SplitMode = SplitMode.ALL_APPS,
    val bypassPackages: Set<String> = emptySet(),
) {
    init {
        require(methodId.isNotBlank()) { "methodId is blank" }
        require(localPort in 1024..65535) { "localPort out of range" }
        require(mtu in 576..1500) { "mtu out of range" }
        require(dnsServer.isNotBlank()) { "dnsServer is blank" }
    }
}

data class MethodManifest(
    val id: String,
    val displayName: String,
    val category: String,
    val version: String,
    val supportsUdp: Boolean,
    val supportsIpv6: Boolean,
    val licenseName: String,
)
