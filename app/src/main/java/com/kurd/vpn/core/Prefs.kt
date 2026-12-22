package com.kurd.vpn.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Real persistent settings store (SharedPreferences). Every UI control writes here. */
object Prefs {
    private lateinit var sp: SharedPreferences
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    fun init(ctx: Context) {
        if (!::sp.isInitialized) sp = ctx.applicationContext.getSharedPreferences("kurd_vpn", Context.MODE_PRIVATE)
    }
    fun bool(key: String, def: Boolean = false): Boolean = sp.getBoolean(key, def)
    fun int(key: String, def: Int = 0): Int = sp.getInt(key, def)
    fun long(key: String, def: Long = 0L): Long = sp.getLong(key, def)
    fun str(key: String, def: String = ""): String = sp.getString(key, def) ?: def
    fun setBool(key: String, v: Boolean) { sp.edit().putBoolean(key, v).apply(); bump() }
    fun setInt(key: String, v: Int) { sp.edit().putInt(key, v).apply(); bump() }
    fun setLong(key: String, v: Long) { sp.edit().putLong(key, v).apply(); bump() }
    fun setStr(key: String, v: String) { sp.edit().putString(key, v).apply(); bump() }
    fun strSet(key: String): Set<String> = sp.getStringSet(key, emptySet()) ?: emptySet()
    fun setStrSet(key: String, v: Set<String>) { sp.edit().putStringSet(key, v).apply(); bump() }
    fun all(): Map<String, Any?> = sp.all
    fun importAll(map: Map<String, Any?>) {
        val e = sp.edit(); e.clear()
        for ((k, v) in map) when (v) {
            is Boolean -> e.putBoolean(k, v); is Int -> e.putInt(k, v)
            is Long -> e.putLong(k, v); is String -> e.putString(k, v)
            is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
        }
        e.apply(); bump()
    }
    private fun bump() { _version.value += 1 }

    // Frequently used keys
    val language: String get() = str("language", "fa")
    val darkMode: String get() = str("dark_mode", "dark") // dark | light | system
    val accent: String get() = str("accent", "red")
    val method: String get() = str("method", "masque")
    val country: String get() = str("country", "") // "" = auto
    val localPort: Int get() = int("local_port", 10808).coerceIn(1024, 65535)
    val dnsServer: String get() = str("dns_server", "1.1.1.1").ifBlank { "1.1.1.1" }
    val mtu: Int get() = int("mtu", 1400).coerceIn(576, 1500)
    val proxyOnly: Boolean get() = bool("proxy_only", false)
    val lanShare: Boolean get() = bool("lan_share", false)
    val scanMode: String get() = str("scan_mode", "balanced")
}

/** One connection method backed by the real aether core. */
data class Method(
    val id: String,
    val title: String,
    val protocol: String,          // wg | masque | gool | mim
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

    /** Exit countries requested by akma. Applied for real via aether
     *  --exit-loc (WARP exit filter) and/or --psiphon-region where the core supports it. */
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
        "red" to 0xFFE53935, "white" to 0xFFF5F5F5, "black" to 0xFF212121,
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
    private val _speed = MutableStateFlow(0L to 0L) // down B/s, up B/s
    val speed: StateFlow<Pair<Long, Long>> = _speed.asStateFlow()
    fun set(s: ConnState, detail: String = "") { _state.value = s; if (detail.isNotEmpty()) _detail.value = detail }
    fun setExitIp(ip: String) { _exitIp.value = ip }
    fun setSpeed(down: Long, up: Long) { _speed.value = down to up }
}
