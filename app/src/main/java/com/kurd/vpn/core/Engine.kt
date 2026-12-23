package com.kurd.vpn.core

import android.content.Context
import java.io.File

/**
 * Unified engine layer (v4), our own design inspired by the multi-engine
 * idea: every core is an "engine" behind one contract — start, stop,
 * running, installed — and every engine hands the shared tunnel the same
 * thing: a local SOCKS5 on the chosen port. The VpnService + hev bridge,
 * traffic proof, ping and exit-IP probes stay engine-agnostic on that port.
 *
 * Engines: aether (WARP family), Xray (configs), sing-box (TUIC/AnyTLS/
 * full Hysteria2 + rule-set routing). No engine code is copied from any
 * other app; each core is the official upstream binary run as a process.
 */
/** Test-all depth (v6.1): hard per-protocol cap, same connect+proof path
 *  as a manual connect, only deadlines/attempts scaled to the cap.
 *  FAST = 15s/protocol, DEEP = 30s/protocol (manual scan + one recovery
 *  attempt inside the budget). UI sends it as the "test_depth" extra
 *  ("fast"/"deep") on KurdVpnService.ACTION_START; the legacy boolean
 *  "test_mode" extra still works and means FAST. */
enum class TestDepth(val capMs: Long) { FAST(15_000L), DEEP(30_000L) }

enum class EngineId(val fa: String, val libName: String) {
    AETHER("aether", "libaether.so"),
    XRAY("Xray", "libxray.so"),
    SINGBOX("sing-box", "libsingbox.so"),
}

interface Engine {
    val id: EngineId
    fun isInstalled(ctx: Context): Boolean
    fun isRunning(): Boolean
    fun stop()
    /** Size of the core binary inside the APK, 0 when absent (store UI). */
    fun coreBytes(ctx: Context): Long =
        File(ctx.applicationInfo.nativeLibraryDir, id.libName)
            .let { if (it.exists()) it.length() else 0L }
}

object AetherEngine : Engine {
    override val id = EngineId.AETHER
    override fun isInstalled(ctx: Context) = Aether.isInstalled(ctx)
    override fun isRunning() = Aether.isRunning()
    override fun stop() = Aether.stop()
}

object XrayEngine : Engine {
    override val id = EngineId.XRAY
    override fun isInstalled(ctx: Context) = Xray.isInstalled(ctx)
    override fun isRunning() = Xray.isRunning()
    override fun stop() = Xray.stop()
}

object SingBoxEngine : Engine {
    override val id = EngineId.SINGBOX
    override fun isInstalled(ctx: Context) = SingBox.isInstalled(ctx)
    override fun isRunning() = SingBox.isRunning()
    override fun stop() = SingBox.stop()
}

object Engines {
    val all: List<Engine> = listOf(AetherEngine, XrayEngine, SingBoxEngine)
    fun byId(id: EngineId): Engine = all.first { it.id == id }

    /** Which engine a method runs on (explicit field wins, else by kind). */
    fun forMethod(def: MethodDef): EngineId = when {
        // v6 method ids route by id first, whatever kind the catalog uses.
        def.id in listOf("hysteria2", "tuic", "shadowtls", "naiveproxy") -> EngineId.SINGBOX
        def.id == "aethon_config" -> EngineId.AETHER
        def.id == "dns_changer" -> EngineId.XRAY
        def.engine == "singbox" -> EngineId.SINGBOX
        def.engine == "xray" -> EngineId.XRAY
        def.engine == "aether" -> EngineId.AETHER
        else -> when (def.kind) {
            Kind.AETHER, Kind.AI, Kind.GAME -> EngineId.AETHER
            else -> EngineId.XRAY
        }
    }

    /**
     * AmneziaWG config detection: its obfuscation parameters (Jc/Jmin/
     * Jmax, S1-S4, H1-H4, I1-I5) need the AmneziaWG core, which is not
     * bundled in this APK. Such a config must fail honestly instead of
     * being run as plain WireGuard (that would be a fake connection).
     */
    fun isAmneziaConfig(text: String): Boolean =
        Regex("""(?im)^\s*(Jc|Jmin|Jmax|S[1-4]|H[1-4]|I[1-5])\s*=""")
            .containsMatchIn(text)

    /**
     * Engine for a user config: TUIC/AnyTLS/Hysteria links only sing-box
     * understands; the user's per-method choice (engine_<id>) wins when set.
     */
    fun forConfig(methodId: String, configText: String): EngineId {
        if (SingBox.isSingBoxOnlyLink(configText)) return EngineId.SINGBOX
        // XHTTP only exists on Xray; ss plugins only on sing-box.
        if (configText.contains("type=xhttp") ||
            configText.contains("type=splithttp")) return EngineId.XRAY
        if (configText.trim().startsWith("ss://") &&
            configText.contains("plugin=")) return EngineId.SINGBOX
        return when (Prefs.str("engine_$methodId", "")) {
            "singbox" -> EngineId.SINGBOX
            "xray" -> EngineId.XRAY
            else -> EngineId.XRAY
        }
    }

    fun stopAll() {
        // One engine failing to stop must not leave the others running.
        all.forEach { try { it.stop() } catch (_: Throwable) {} }
        try { Xray.stopExitHop() } catch (_: Throwable) {}
    }
    fun anyRunning(): Boolean = all.any { it.isRunning() }
    fun running(): Engine? = all.firstOrNull { it.isRunning() }
}
