package com.kurd.vpn.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Persistent settings (SharedPreferences "kurd_vpn", same keys as v1).
 *
 * v2 lag fix: v1 bumped one global version flow on EVERY write, so the whole
 * UI recomposed on every toggle — and twice a second while connected (usage
 * stats). Now each key has its own flow and only readers of that key update.
 */
object Prefs {
    private lateinit var sp: SharedPreferences
    private val flows = ConcurrentHashMap<String, MutableStateFlow<Any?>>()

    fun init(ctx: Context) {
        if (!::sp.isInitialized) {
            sp = ctx.applicationContext.getSharedPreferences("kurd_vpn", Context.MODE_PRIVATE)
        }
    }

    /** Per-key observable value for Compose: collect only what you display. */
    fun flow(key: String): StateFlow<Any?> =
        flows.getOrPut(key) { MutableStateFlow(sp.all[key]) }.asStateFlow()

    private fun publish(key: String, v: Any?) {
        val f = flows[key] ?: return
        if (f.value != v) f.value = v
    }

    fun bool(key: String, def: Boolean = false): Boolean =
        try { sp.getBoolean(key, def) } catch (_: ClassCastException) { def }
    fun int(key: String, def: Int = 0): Int =
        try { sp.getInt(key, def) } catch (_: ClassCastException) {
            sp.getString(key, null)?.toIntOrNull() ?: def
        }
    fun long(key: String, def: Long = 0L): Long =
        try { sp.getLong(key, def) } catch (_: ClassCastException) { def }
    fun str(key: String, def: String = ""): String =
        try { sp.getString(key, def) ?: def } catch (_: ClassCastException) { def }
    fun strSet(key: String): Set<String> =
        try { sp.getStringSet(key, emptySet()) ?: emptySet() } catch (_: ClassCastException) { emptySet() }

    fun setBool(key: String, v: Boolean) {
        if (bool(key, !v) == v && sp.contains(key)) return
        sp.edit().putBoolean(key, v).apply(); publish(key, v)
    }
    fun setInt(key: String, v: Int) {
        sp.edit().putInt(key, v).apply(); publish(key, v)
    }
    fun setLong(key: String, v: Long) {
        sp.edit().putLong(key, v).apply(); publish(key, v)
    }
    fun setStr(key: String, v: String) {
        if (str(key, "\u0000") == v) return
        sp.edit().putString(key, v).apply(); publish(key, v)
    }
    fun setStrSet(key: String, v: Set<String>) {
        sp.edit().putStringSet(key, v).apply(); publish(key, v)
    }

    fun all(): Map<String, Any?> = sp.all
    fun importAll(map: Map<String, Any?>) {
        val e = sp.edit(); e.clear()
        for ((k, v) in map) when (v) {
            is Boolean -> e.putBoolean(k, v)
            is Int -> e.putInt(k, v)
            is Long -> e.putLong(k, v)
            is Double -> e.putLong(k, v.toLong())
            is String -> e.putString(k, v)
            is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
            is List<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
        }
        e.apply()
        flows.forEach { (k, f) -> f.value = sp.all[k] }
    }

    // Frequently used keys (unchanged from v1)
    val language: String get() = str("language", "fa")
    val darkMode: String get() = str("dark_mode", "dark")
    val accent: String get() = str("accent", "red")
    val method: String get() = str("method", "masque")
    /** Method chosen on the Protocols tab; the big K button connects this one. */
    val selectedMethod: String get() = str("selected_method", "").ifBlank { method }
    fun setSelectedMethod(id: String) { setStr("selected_method", id); setStr("method", id) }
    val country: String get() = str("country", "")
    val localPort: Int get() = int("local_port", 10808).coerceIn(1024, 65534) // +1 is used by Tor mode
    val dnsServer: String get() = str("dns_server", "1.1.1.1").ifBlank { "1.1.1.1" }
    val mtu: Int get() = int("mtu", 1400).coerceIn(576, 1500)
    val proxyOnly: Boolean get() = bool("proxy_only", false)
    val lanShare: Boolean get() = bool("lan_share", false)
    val scanMode: String get() = str("scan_mode", "balanced")
}

/** One aether-backed protocol combination (ids unchanged from v1). */
data class Method(
    val id: String,
    val title: String,
    val protocol: String,
    val psiphon: Boolean = false,
    val tor: Boolean = false,
    val udpFriendly: Boolean = true,
)

object Catalog {
    val methods = listOf(
        Method("masque", "MASQUE", "masque"),
        Method("wg", "WireGuard", "wg"),
        Method("gool", "gool · WARP-in-WARP", "gool"),
        Method("mim", "MIM · MASQUE-in-MASQUE", "mim"),
        Method("psiphon_wg", "Psiphon + WireGuard", "wg", psiphon = true),
        Method("psiphon_gool", "Psiphon + gool", "gool", psiphon = true),
        Method("psiphon_masque", "Psiphon + MASQUE", "masque", psiphon = true),
        Method("tor_wg", "Tor + WireGuard", "wg", tor = true, udpFriendly = false),
        Method("tor_gool", "Tor + gool", "gool", tor = true, udpFriendly = false),
        Method("tor_masque", "Tor + MASQUE", "masque", tor = true, udpFriendly = false),
    )
    fun method(id: String): Method = methods.firstOrNull { it.id == id } ?: methods[0]

    val countries = listOf(
        "" to "auto", "AT" to "Austria", "AU" to "Australia", "BE" to "Belgium",
        "BR" to "Brazil", "CA" to "Canada", "CH" to "Switzerland", "DE" to "Germany",
        "DK" to "Denmark", "ES" to "Spain", "FR" to "France", "GB" to "United Kingdom",
        "ID" to "Indonesia", "IE" to "Ireland", "IN" to "India", "IT" to "Italy",
        "JP" to "Japan", "LT" to "Lithuania", "NL" to "Netherlands", "RO" to "Romania",
        "RS" to "Serbia", "SE" to "Sweden", "SG" to "Singapore", "US" to "United States",
        "IR" to "Iran", "RU" to "Russia", "TR" to "Turkey",
    )

    val aiServices = listOf(
        "ChatGPT", "Claude", "Gemini", "Google Flow (Veo)", "Perplexity", "Grok",
        "DeepSeek", "Copilot / Cursor", "Midjourney", "Poe", "Character.ai",
        "Suno / ElevenLabs / Video AI", "Meta AI / Kimi / Qwen / HF",
    )

    val accents = listOf(
        "red" to 0xFFE53935, "white" to 0xFFF5F5F5, "black" to 0xFF9E9E9E,
        "blue" to 0xFF1E88E5, "yellow" to 0xFFFDD835, "green" to 0xFF43A047,
        "pink" to 0xFFEC407A, "gold" to 0xFFFFB300, "orange" to 0xFFFB8C00,
        "purple" to 0xFF8E24AA, "teal" to 0xFF00897B, "emerald" to 0xFF00C853,
        "ocean" to 0xFF039BE5, "ruby" to 0xFFD81B60, "neon" to 0xFF76FF03,
        "platinum" to 0xFFB0BEC5,
    )
    fun accentColor(id: String): Long = accents.firstOrNull { it.first == id }?.second ?: 0xFFE53935
}

enum class ConnState { IDLE, CONNECTING, CONNECTED, ERROR }

object VpnState {
    private val _state = MutableStateFlow(ConnState.IDLE)
    val state: StateFlow<ConnState> = _state.asStateFlow()
    private val _detail = MutableStateFlow("")
    val detail: StateFlow<String> = _detail.asStateFlow()
    private val _exitIp = MutableStateFlow("")
    val exitIp: StateFlow<String> = _exitIp.asStateFlow()
    private val _speed = MutableStateFlow(0L to 0L)
    val speed: StateFlow<Pair<Long, Long>> = _speed.asStateFlow()
    private val _activeMethod = MutableStateFlow("")
    val activeMethod: StateFlow<String> = _activeMethod.asStateFlow()
    private val _activeEngine = MutableStateFlow("")
    val activeEngine: StateFlow<String> = _activeEngine.asStateFlow()
    private val _ping = MutableStateFlow(-1L)
    val ping: StateFlow<Long> = _ping.asStateFlow()

    fun set(s: ConnState, detail: String = "") {
        _state.value = s
        _detail.value = detail
        if (s != ConnState.CONNECTED) _ping.value = -1L
        if (s == ConnState.IDLE || s == ConnState.ERROR) {
            _exitIp.value = ""
            _speed.value = 0L to 0L
            if (s == ConnState.IDLE) { _activeMethod.value = ""; _activeEngine.value = "" }
        }
    }
    fun setActiveMethod(id: String) { _activeMethod.value = id }
    fun setActiveEngine(id: String) { _activeEngine.value = id }
    fun setPing(ms: Long) { if (_ping.value != ms) _ping.value = ms }
    fun setExitIp(ip: String) { _exitIp.value = ip }
    fun setSpeed(down: Long, up: Long) {
        val v = down to up
        if (_speed.value != v) _speed.value = v
    }
}
