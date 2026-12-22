package com.kurd.vpn.core

import android.content.Context
import android.os.ParcelFileDescriptor

/** A real connection method. Implementations are added per phase (sing-box/Xray, WARP, ...).
 *  A plugin must never fake a connection: start() returns failure if its core/config is missing. */
interface MethodPlugin {
    val manifest: MethodManifest
    /** Start the core so it listens on config.localPort (SOCKS5). Called before TUN is created. */
    suspend fun startCore(context: Context, config: TunnelConfig): Result<Unit>
    /** Hand the established TUN fd to the core / tun2socks bridge. Ownership stays with the service. */
    suspend fun attachTun(tunFd: ParcelFileDescriptor, config: TunnelConfig): Result<Unit>
    suspend fun stopCore()
    fun protectSocket(socket: java.net.Socket, protector: (java.net.Socket) -> Boolean): Boolean = protector(socket)
}

object MethodRegistry {
    private val plugins = linkedMapOf<String, MethodPlugin>()
    @Synchronized fun register(plugin: MethodPlugin) { plugins[plugin.manifest.id] = plugin }
    @Synchronized fun get(id: String): MethodPlugin? = plugins[id]
    @Synchronized fun all(): List<MethodManifest> = plugins.values.map { it.manifest }
}
