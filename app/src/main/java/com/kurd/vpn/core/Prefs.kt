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

/** «2 دقیقه 30 ثانیه» instead of «150 ثانیه» (akma). */
fun fmtMinSec(totalSec: Long): String {
    val sec = totalSec.coerceAtLeast(0L)
    val m = sec / 60L
    val r = sec % 60L
    return when {
        m <= 0L -> "$r ثانیه"
        r == 0L -> "$m دقیقه"
        else -> "$m دقیقه $r ثانیه"
    }
}

object Prefs {
    @Volatile var appCtx: Context? = null
    private lateinit var sp: SharedPreferences
    private val flows = ConcurrentHashMap<String, MutableStateFlow<Any?>>()

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        if (!::sp.isInitialized) {
            sp = ctx.applicationContext.getSharedPreferences("kurd_vpn", Context.MODE_PRIVATE)
            // v5 migration (once): v4's home proxy chip could leave proxy
            // mode silently on, so connections showed no VPN key. Default
            // is full tunnel again; proxy mode is opt-in from Settings.
            // The old red accent becomes the Aimobix-style fiery gold.
            if (!sp.getBoolean("v5_migrated", false)) {
                val e = sp.edit()
                e.putBoolean("proxy_only", false)
                if (sp.getString("accent", "gold") == "red") e.putString("accent", "gold")
                if (sp.getString("ai_method", "") in listOf("psiphon_gool", "gool"))
                    e.putString("ai_method", "psiphon_wgmasque")
                if (sp.getString("game_method", "") == "gool")
                    e.putString("game_method", "wiw")
                e.putBoolean("v5_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v51_migrated", false)) {
                val e = sp.edit()
                // v5.1: wg+psiphon is the proven-working path on akma's phone;
                // AI defaults to it (US exit still proven before CONNECTED).
                if (sp.getString("ai_method", "") in
                    listOf("", "psiphon_wgmasque", "psiphon_gool", "gool"))
                    e.putString("ai_method", "psiphon_wg")
                e.putBoolean("v51_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v6_migrated", false)) {
                val e = sp.edit()
                // v6: kill switch key renamed (legacy fail_closed kept as
                // an alias in Prefs.killSwitch).
                if (sp.contains("fail_closed") && !sp.contains("kill_switch"))
                    e.putBoolean("kill_switch", sp.getBoolean("fail_closed", false))
                // The sanction-DNS screen used to also write dns_server, so
                // every method (AI included) inherited the Shecan resolver.
                // Un-pollute it once; sanction DNS lives only in
                // dns_sanction_server from now on.
                val sanction = sp.getString("dns_sanction_server", "") ?: ""
                if (sanction.isNotBlank() &&
                    sp.getString("dns_server", "") == sanction)
                    e.putString("dns_server", "1.1.1.1")
                if ((sp.getString("ai_method", "") ?: "").isBlank())
                    e.putString("ai_method", "psiphon_wg")
                // Saved Psiphon country that Psiphon does not actually
                // offer (old list had BR/ID/LT/IR/TR/RU/CN) -> auto,
                // instead of a connect that can never prove that country.
                val savedCountry = (sp.getString("country", "") ?: "").uppercase()
                if (savedCountry.isNotBlank() &&
                    savedCountry !in Catalog.psiphonRegions)
                    e.putString("country", "")
                val aethonCountry = (sp.getString("aethon_country", "") ?: "").uppercase()
                if (aethonCountry.isNotBlank() &&
                    aethonCountry !in Catalog.psiphonRegions)
                    e.putString("aethon_country", "")
                e.putBoolean("v6_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v61_migrated", false)) {
                val e = sp.edit()
                // v6.1: exact duplicates merged and non-connecting tiles
                // removed from Methods. A saved selection pointing at a
                // gone id must land on its representative (or quick),
                // never crash or silently connect something else.
                // v6.2 note: lantern/geph/urnetwork/openvpn/softether/
                // amneziawg/zerotrust/mozilla/fenix/npv/gscript/fronting/
                // whitedns/cottendns/slipnet/telegram are real separate
                // protocols again, so they are NOT remapped here any
                // more (a device jumping straight from v6.0 to v6.2
                // keeps its saved selection). Only exact duplicates and
                // truly gone tiles land on their representative.
                val remap = mapOf(
                    "warp" to "wg", "flux" to "quick",
                    "argo" to "free", "mami" to "free",
                    "store" to "quick", "tools" to "quick",
                    "widget" to "quick", "github_tunnel" to "quick",
                )
                for (key in listOf("selected_method", "method", "last_method")) {
                    val cur = sp.getString(key, "") ?: ""
                    remap[cur]?.let { e.putString(key, it) }
                }
                // Removed settings must not keep acting invisibly:
                // ad/spam filter, boot connect, auto connect and the
                // header-traffic toggle are gone from Settings in v6.1.
                // (speed_notification replaces header_traffic; its old
                // value is kept as-is, default off.)
                e.remove("adblock")
                e.remove("boot_connect")
                e.remove("auto_connect")
                e.remove("header_traffic")
                // Themes are only red/white/green/yellow/custom now;
                // map any older accent to its nearest survivor.
                val accentMap = mapOf(
                    "gold" to "yellow", "orange" to "yellow",
                    "emerald" to "green", "neon" to "green",
                    "teal" to "green", "platinum" to "white",
                    "black" to "white", "blue" to "red", "pink" to "red",
                    "purple" to "red", "ocean" to "red", "ruby" to "red",
                )
                val accent = sp.getString("accent", "") ?: ""
                accentMap[accent]?.let { e.putString("accent", it) }
                e.putBoolean("v61_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v62_migrated", false)) {
                val e = sp.edit()
                // v6.2: aethon_config is no longer a separate entry;
                // a saved selection pointing at it lands on "aether"
                // (the Aether group; Methods.byId resolves it to the
                // group's representative, smart). aethon_* settings
                // keys are kept untouched for the Aether settings UI.
                for (key in listOf("selected_method", "method", "last_method")) {
                    if (sp.getString(key, "") == "aethon_config")
                        e.putString(key, "aether")
                }
                e.putBoolean("v62_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v622_migrated", false)) {
                val e = sp.edit()
                // v6.2.2 (akma's phone, 2026-12-24): every MASQUE/H3 path
                // failed while WireGuard paths worked. MASQUE defaults
                // to HTTP/2 (TCP 443) now; the settings switch can still
                // turn H3 back on. AI defaults to the one proven route
                // (Psiphon+WireGuard); Game defaults to WARP-in-WARP
                // (UDP, usually non-Iran exit) instead of plain WG whose
                // Iran exit does not enter games.
                if (!sp.contains("masque_h2")) e.putBoolean("masque_h2", true)
                if ((sp.getString("ai_method", "") ?: "") in
                    listOf("", "psiphon_wgmasque", "psiphon_masque",
                        "psiphon_gool", "gool", "masque"))
                    e.putString("ai_method", "psiphon_wg")
                if ((sp.getString("game_method", "") ?: "") in
                    listOf("", "wg", "masque", "wgmasque", "gool"))
                    e.putString("game_method", "wiw")
                e.putBoolean("v622_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v621_migrated", false)) {
                val e = sp.edit()
                // v6.2.1: fold legacy fail_closed into kill_switch once
                // and delete it, so the Settings toggle really controls
                // the kill switch again.
                if (sp.contains("fail_closed") && !sp.contains("kill_switch"))
                    e.putBoolean("kill_switch",
                        sp.getBoolean("fail_closed", false))
                e.remove("fail_closed")
                e.putBoolean("v621_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v63_migrated", false)) {
                val e = sp.edit()
                // v6.3.0: config-needing protocols moved inside v2kurd;
                // a saved selection on one of them lands on v2kurd.
                val hidden = setOf(
                    "studio", "outline", "private", "singbox", "hysteria2",
                    "tuic", "shadowtls", "naiveproxy", "proton",
                    "windscribe", "lantern", "geph",
                    "openvpn", "amneziawg",
                    "npv", "fronting",
                    "gscript", "whitedns", "cottendns", "slipnet", "brook",
                    "trusttunnel", "ikev2", "lokinet")
                for (key in listOf("selected_method", "method", "last_method")) {
                    if (sp.getString(key, "") in hidden)
                        e.putString(key, "v2kurd")
                }
                // The two Aethon mode buttons are gone; full tunnel only.
                e.putString("aethon_mode", "vpn")
                // Copied same-mechanism test results (ai/game/iran_config)
                // carried another protocol's ping in their text; clear
                // them so no card shows a ping that is not its own.
                for (id in listOf("ai", "game", "iran_config",
                    "quick", "scout", "mae", "smart")) {
                    e.remove("test_result_$id"); e.remove("test_ping_$id")
                }
                e.putBoolean("v63_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v66_migrated", false)) {
                val e = sp.edit()
                // v6.6.0: Lokinet and Google Script deleted entirely
                // (user order). A saved selection on them lands on
                // quick; their saved configs/settings are removed.
                for (key in listOf("selected_method", "method", "last_method")) {
                    if (sp.getString(key, "") in listOf("lokinet", "gscript"))
                        e.putString(key, "quick")
                }
                for (id in listOf("lokinet", "gscript")) {
                    e.remove("config_$id"); e.remove("engine_$id")
                    e.remove("test_result_$id"); e.remove("test_ping_$id")
                }
                e.putBoolean("v66_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v68_migrated", false)) {
                val e = sp.edit()
                // v6.8.0: IKEv2 deleted (user order: needs a server).
                // Aether exact duplicates psiphon_wg/tor_wg lose their
                // cards; a saved selection lands on psiphon/tor, which
                // already fall back to the same WireGuard carrier.
                for (key in listOf("selected_method", "method", "last_method")) {
                    when (sp.getString(key, "")) {
                        "ikev2" -> e.putString(key, "quick")
                        "psiphon_wg" -> e.putString(key, "psiphon")
                        "tor_wg" -> e.putString(key, "tor")
                    }
                }
                e.remove("config_ikev2"); e.remove("engine_ikev2")
                e.remove("test_result_ikev2"); e.remove("test_ping_ikev2")
                e.putBoolean("v68_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v612_migrated", false)) {
                val e = sp.edit()
                // v6.12.0 (akma): Proton/Windscribe/KURD TUNNEL
                // deleted. A saved selection lands on WireGuard
                // (my config) / quick; their stored configs, panel
                // data and tokens are wiped from the phone.
                for (key in listOf("selected_method", "method",
                    "last_method")) {
                    when (sp.getString(key, "")) {
                        "proton", "windscribe" ->
                            e.putString(key, "wireguard_own")
                        "kurd_tunnel" -> e.putString(key, "quick")
                    }
                }
                for (id in listOf("proton", "windscribe",
                    "kurd_tunnel")) {
                    e.remove("config_$id"); e.remove("engine_$id")
                    e.remove("test_result_$id")
                    e.remove("test_ping_$id")
                    e.remove("saved_configs_$id")
                    e.remove("config_${id}_selected_name")
                }
                for (k in sp.all.keys) {
                    if (k.startsWith("kurd_tunnel_") ||
                        k.startsWith("kt_")) e.remove(k)
                }
                e.putBoolean("v612_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v61338_migrated", false)) {
                val e = sp.edit()
                // v6.13.38 (akma): ALL DNS tunnels deleted
                // (WhiteDNS/CottenDNS/SlipNet/MasterDNS/VayDNS).
                // Saved selection lands on quick; stored configs
                // and test results are wiped.
                val dnsIds = listOf("whitedns", "cottendns",
                    "slipnet", "masterdns", "vaydns", "dnstt")
                for (key in listOf("selected_method", "method",
                    "last_method")) {
                    if (sp.getString(key, "") in dnsIds)
                        e.putString(key, "quick")
                }
                for (id in dnsIds) {
                    e.remove("config_$id"); e.remove("engine_$id")
                    e.remove("test_result_$id")
                    e.remove("test_ping_$id")
                    e.remove("saved_configs_$id")
                    e.remove("config_${id}_selected_name")
                }
                if (sp.getString("v2kurd_source", "") in dnsIds)
                    e.putString("v2kurd_source", "")
                e.putBoolean("v61338_migrated", true)
                e.apply()
            }
            if (!sp.getBoolean("v61341_migrated", false)) {
                val e = sp.edit()
                // v6.13.41 (akma): dead keys removed for good —
                // auto_connect (no such setting), kt_ech_doh (KURD
                // TUNNEL leftover) and every usage_* total (the
                // «حجم مصرف امروز» computation/storage is deleted;
                // session totals in VpnState stay).
                e.remove("auto_connect")
                e.remove("kt_ech_doh")
                for (k in sp.all.keys) {
                    if (k.startsWith("usage_")) e.remove(k)
                }
                e.putBoolean("v61341_migrated", true)
                e.apply()
            }
        }
    }

    /** Per-key observable value for Compose: collect only what you display. */
    fun flow(key: String): StateFlow<Any?> =
        flows.getOrPut(key) { MutableStateFlow(sp.all[key]) }.asStateFlow()

    private fun publish(key: String, v: Any?) {
        val f = flows[key] ?: return
        if (f.value != v) f.value = v
    }

    /** True when the user (or a migration) ever wrote this key. */
    fun has(key: String): Boolean = try { sp.contains(key) }
        catch (_: Exception) { false }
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

    /** Synchronous write for secrets/accounts: apply() can lose the
     *  value if the process dies before the async disk flush. */
    fun setStrSync(key: String, v: String): Boolean {
        val ok = sp.edit().putString(key, v).commit()
        publish(key, v)
        return ok
    }
    fun setStrSet(key: String, v: Set<String>) {
        sp.edit().putStringSet(key, v).apply(); publish(key, v)
    }
    fun remove(key: String) {
        sp.edit().remove(key).apply(); publish(key, null)
    }

    /** v6.13.41 smart-route memory: best proven method per network
     *  key (operator/Wi-Fi hashed by the service), with success and
     *  failure counts. Only a proven connect records success. */
    fun smartRouteBest(netKey: String): String =
        str("smart_route_${netKey}_best", "")
    fun recordSmartRoute(netKey: String, methodId: String,
        success: Boolean) {
        if (netKey.isBlank() || methodId.isBlank()) return
        if (success) {
            setStr("smart_route_${netKey}_best", methodId)
            setLong("smart_route_${netKey}_ok",
                long("smart_route_${netKey}_ok", 0L) + 1L)
            setLong("smart_route_${netKey}_at",
                System.currentTimeMillis())
        } else {
            setLong("smart_route_${netKey}_fail",
                long("smart_route_${netKey}_fail", 0L) + 1L)
        }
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
    /** Theme accent: only red/white/green/yellow/custom (Catalog.accents);
     *  "custom" reads its ARGB color from accent_custom. */
    val accent: String get() = str("accent", "red")
    /** v6.2: aethon_config is gone as a separate entry; any saved or
     *  imported selection naming it means the Aether group ("aether"). */
    fun normalizeMethodId(id: String): String = when (id) {
        "aethon_config" -> "aether"
        // v6.7.1: deleted at akma's order (server-needed / not free /
        // not working); a saved selection falls back to quick.
        // tor_webtunnel / tor_conjure are restored real cards;
        // never map them to quick connect.
        "trusttunnel", "lokinet", "gscript" -> "quick"
        else -> id
    }
    val method: String get() = normalizeMethodId(str("method", "masque"))
    /** Method chosen on the Protocols tab; the big K button connects this one. */
    val selectedMethod: String
        get() = normalizeMethodId(str("selected_method", "").ifBlank { method })
    fun setSelectedMethod(id: String) {
        val v = normalizeMethodId(id); setStr("selected_method", v); setStr("method", v)
    }
    val country: String get() = str("country", "")
    // Cap 65520: the widest chain binds port+11 (KURD BRIDGE probe),
    // so the main port must leave room up to 65531.
    val localPort: Int get() = int("local_port", 10808).coerceIn(1024, 65520)
    // Engine-internal only in v6.1: DNS/MTU are no longer general
    // Settings items (per-protocol DNS lives in the DNS protocol), but
    // the cores still need a value, so the saved/default one is honored.
    val dnsServer: String get() = str("dns_server", "1.1.1.1").ifBlank { "1.1.1.1" }
    val mtu: Int get() = int("mtu", 1400).coerceIn(576, 1500)
    /** Show live speed in the notification (replaces header traffic). */
    val speedNotification: Boolean get() = bool("speed_notification", true)
    // Cloudflare account, entered ONCE in Settings; every protocol that
    // needs it reads these same keys (cf_token / cf_email / cf_account_id).
    val cfToken: String get() = str("cf_token", "")
    val cfEmail: String get() = str("cf_email", "")
    val cfAccountId: String get() = str("cf_account_id", "")
    val hasCloudflareAccount: Boolean
        get() = cfToken.isNotBlank() && cfAccountId.isNotBlank()
    val proxyOnly: Boolean get() = bool("proxy_only", false)
    val lanShare: Boolean get() = bool("lan_share", false)
    val scanMode: String get() = str("scan_mode", "balanced")

    // v6 shared-contract keys (exact names; UI/other workers use these).
    /** Kill switch: unexpected drop keeps the TUN blackholed. Legacy
     *  fail_closed is honored as an alias so old settings keep working. */
    // v6.2.1: kill_switch is the ONLY key. The old
    // `bool("kill_switch") || bool("fail_closed")` alias meant a legacy
    // fail_closed=true could never be turned off in Settings.
    val killSwitch: Boolean get() =
        bool("kill_switch", bool("fail_closed", false))
    // v6.1: auto_connect / boot_connect settings removed (keys cleared
    // by the v61 migration); there is deliberately no accessor.
    val lastMethod: String get() = str("last_method", "")
    fun setLastMethod(id: String) = setStr("last_method", normalizeMethodId(id))
    /** JSON string of saved manual Aether configs (UI owns the schema). */
    val aetherSavedConfigs: String get() = str("aether_saved_configs", "")
    val dnsChangerPrimary: String get() = str("dns_changer_primary", "")
    val dnsChangerSecondary: String get() = str("dns_changer_secondary", "")
    /** Anti-sanction DNS server; deliberately separate from dns_server. */
    val dnsSanctionServer: String get() =
        str("dns_sanction_server", "178.22.122.100").ifBlank { "178.22.122.100" }
    val aethonMode: String get() = str("aethon_mode", "")
    val aethonProtocol: String get() = str("aethon_protocol", "")
    val aethonPsiphonTransport: String get() = str("aethon_psiphon_transport", "")
    val aethonCountry: String get() = str("aethon_country", "")
    val aethonScan: String get() = str("aethon_scan", "")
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
    // Protocol ids are OUR names; Aether.buildArgs maps them to core flags.
    // Since aether 2.3, --gool means WireGuard-over-MASQUE and classic
    // WARP-in-WARP is --gool-classic, so "wiw" and "wgmasque" are distinct.
    val methods = listOf(
        Method("masque", "MASQUE", "masque"),
        Method("wg", "WireGuard", "wg"),
        Method("wiw", "WARP-in-WARP", "wiw"),
        Method("wgmasque", "WireGuard over MASQUE", "wgmasque"),
        Method("gool", "WireGuard over MASQUE", "wgmasque"), // legacy id
        Method("mim", "MIM · MASQUE-in-MASQUE", "mim"),
        Method("psiphon_wg", "Psiphon + WireGuard", "wg", psiphon = true, udpFriendly = false),
        Method("psiphon_wiw", "Psiphon + WARP-in-WARP", "wiw", psiphon = true, udpFriendly = false),
        Method("psiphon_wgmasque", "Psiphon + WireGuard over MASQUE", "wgmasque", psiphon = true, udpFriendly = false),
        Method("psiphon_gool", "Psiphon + WireGuard over MASQUE", "wgmasque", psiphon = true, udpFriendly = false),
        Method("psiphon_masque", "Psiphon + MASQUE", "masque", psiphon = true, udpFriendly = false),
        Method("tor_wg", "Tor + WireGuard", "wg", tor = true, udpFriendly = false),
        Method("tor_wiw", "Tor + WARP-in-WARP", "wiw", tor = true, udpFriendly = false),
        Method("tor_wgmasque", "Tor + WireGuard over MASQUE", "wgmasque", tor = true, udpFriendly = false),
        Method("tor_gool", "Tor + WireGuard over MASQUE", "wgmasque", tor = true, udpFriendly = false),
        Method("tor_masque", "Tor + MASQUE", "masque", tor = true, udpFriendly = false),
    )
    fun method(id: String): Method = methods.firstOrNull { it.id == id } ?: methods[0]

    // Psiphon exit countries ONLY (research: PROTOCOLS_DEEP_RESEARCH_FA.md
    // section 3). Country selection is real only for Psiphon
    // (--psiphon-region); other methods must not promise a country.
    // akma's requested list, limited to real Psiphon regions: BR, IR, ID,
    // LT, TR, RU and CN were REMOVED because Psiphon has no exit there —
    // offering them would promise a country that can never be proven.
    // Extra real Psiphon regions added: BG, CZ, EE, FI, HR, HU, LV, NO,
    // PT, SK. Availability of a given region at a given moment is still
    // proven from the real exit IP before CONNECTED is announced.
    val countries = listOf(
        "" to "auto", "AT" to "Austria", "AU" to "Australia", "BE" to "Belgium",
        "CA" to "Canada", "CH" to "Switzerland", "DE" to "Germany",
        "DK" to "Denmark", "ES" to "Spain", "FR" to "France", "GB" to "United Kingdom",
        "IE" to "Ireland", "IN" to "India", "IT" to "Italy",
        "JP" to "Japan", "NL" to "Netherlands", "PL" to "Poland", "RO" to "Romania",
        "RS" to "Serbia", "SE" to "Sweden", "SG" to "Singapore", "US" to "United States",
        "BG" to "Bulgaria", "CZ" to "Czechia", "EE" to "Estonia", "FI" to "Finland",
        "HR" to "Croatia", "HU" to "Hungary", "LV" to "Latvia", "NO" to "Norway",
        "PT" to "Portugal", "SK" to "Slovakia",
    )
    /** Valid --psiphon-region codes (everything except auto). */
    val psiphonRegions: Set<String> =
        countries.map { it.first }.filter { it.isNotBlank() }.toSet()

    // v6.11.0 Tor exit countries: ONLY countries with real Tor exit
    // relays in meaningful numbers (exit capacity is concentrated in
    // DE/NL/US/FR/GB/CA/CH/SE...). Turkey has effectively no exits
    // and Japan only a couple, so they are NOT offered — promising
    // them would be a fake country. Selection runs on classic tor
    // with ExitNodes {cc} + StrictNodes 1 (TorClassic), and the real
    // exit IP/country is proven before CONNECTED like Psiphon.
    val torCountries = listOf(
        "" to "auto", "DE" to "Germany", "NL" to "Netherlands",
        "US" to "United States", "FR" to "France",
        "GB" to "United Kingdom", "CA" to "Canada",
        "CH" to "Switzerland", "SE" to "Sweden", "AT" to "Austria",
        "FI" to "Finland", "NO" to "Norway", "DK" to "Denmark",
        "BE" to "Belgium", "PL" to "Poland", "CZ" to "Czechia",
        "RO" to "Romania", "ES" to "Spain", "IT" to "Italy",
        "IE" to "Ireland", "LU" to "Luxembourg", "IS" to "Iceland",
        "EE" to "Estonia", "LV" to "Latvia", "LT" to "Lithuania",
        "PT" to "Portugal", "HU" to "Hungary", "SK" to "Slovakia",
        "SI" to "Slovenia", "HR" to "Croatia", "BG" to "Bulgaria",
        "AU" to "Australia", "SG" to "Singapore",
    )
    /** Valid Tor ExitNodes country codes (everything except auto). */
    val torExitRegions: Set<String> =
        torCountries.map { it.first }.filter { it.isNotBlank() }.toSet()

    val aiServices = listOf(
        "ChatGPT", "Claude", "Gemini", "Google Flow (Veo)", "Perplexity", "Grok",
        "DeepSeek", "Copilot / Cursor", "Midjourney", "Poe", "Character.ai",
        "Suno / ElevenLabs / Video AI", "Meta AI / Kimi / Qwen / HF",
    )

    // v6.1 themes: only red / white / green / yellow / custom.
    // "custom" has no fixed color here; accentColor reads the user's
    // ARGB value from the accent_custom pref (red until they pick one).
    val accents = listOf(
        "red" to 0xFFE53935, "white" to 0xFFF5F5F5,
        "green" to 0xFF43A047, "yellow" to 0xFFFDD835,
        "custom" to 0xFFE53935,
    )
    fun accentColor(id: String): Long =
        if (id == "custom") try {
            val hex = Prefs.str("accent_custom", "#E53935")
                .trim().removePrefix("#")
            val v = hex.toLongOrNull(16) ?: 0xE53935L
            if (hex.length <= 6) 0xFF000000L or v else v
        } catch (_: Exception) { 0xFFE53935 }
        else accents.firstOrNull { it.first == id }?.second ?: 0xFFE53935
}

// CONNECTED means full device tunnel with the VPN key, proven. PROXY is a
// local SOCKS only: no key, apps do not go through it. Never conflated.
enum class ConnState { IDLE, CONNECTING, CONNECTED, PROXY, ERROR }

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
    private val _exitCountry = MutableStateFlow("")
    val exitCountry: StateFlow<String> = _exitCountry.asStateFlow()
    private val _exitCity = MutableStateFlow("")
    val exitCity: StateFlow<String> = _exitCity.asStateFlow()
    /** Epoch ms when the current connection was proven; 0 when not connected. */
    private val _connectedSince = MutableStateFlow(0L)
    val connectedSince: StateFlow<Long> = _connectedSince.asStateFlow()
    /** v6.12.0 connect timer: tap time + current stage + last proven
     *  connect duration of the active method (seconds, 0 = unknown). */
    private val _connectStartedAt = MutableStateFlow(0L)
    val connectStartedAt: StateFlow<Long> = _connectStartedAt.asStateFlow()
    private val _connectStage = MutableStateFlow("")
    val connectStage: StateFlow<String> = _connectStage.asStateFlow()
    /** v6.13.41 health stage for the Home status line, one of:
     *  «موتور» (engine starting), «پروکسی» (local SOCKS proof),
     *  «ترافیک» (real traffic/exit proof), «DNS» (DNS proof),
     *  «تونل» (TUN building), «متصل» (proven), «خطا», «قطع». */
    private val _healthStage = MutableStateFlow("قطع")
    val healthStage: StateFlow<String> = _healthStage.asStateFlow()
    fun setHealthStage(stage: String) {
        if (_healthStage.value != stage) _healthStage.value = stage
    }
    private val _lastConnectSec = MutableStateFlow(0L)
    val lastConnectSec: StateFlow<Long> = _lastConnectSec.asStateFlow()
    /** Session totals in bytes (raw deltas, not the averaged speed). */
    private val _sessionDown = MutableStateFlow(0L)
    val sessionDown: StateFlow<Long> = _sessionDown.asStateFlow()
    private val _sessionUp = MutableStateFlow(0L)
    val sessionUp: StateFlow<Long> = _sessionUp.asStateFlow()
    /** Last ~60 one-second speed samples (down, up) for the live chart. */
    private val _history = MutableStateFlow<List<Pair<Long, Long>>>(emptyList())
    val history: StateFlow<List<Pair<Long, Long>>> = _history.asStateFlow()

    fun set(s: ConnState, detail: String = "") {
        _state.value = s
        _detail.value = detail
        if (s != ConnState.CONNECTED && s != ConnState.PROXY) {
            _ping.value = -1L
            _connectedSince.value = 0L
        }
        if (s == ConnState.CONNECTING) {
            _healthStage.value = "موتور"
            _connectStartedAt.value = System.currentTimeMillis()
            _connectStage.value = "در حال پیدا کردن سرور"
            _lastConnectSec.value = 0L
            // New session: totals/history start from zero so a reconnect
            // never inherits the previous connection's numbers.
            _sessionDown.value = 0L
            _sessionUp.value = 0L
            _speed.value = 0L to 0L
            _history.value = emptyList()
            _exitIp.value = ""
            _exitCountry.value = ""
            _exitCity.value = ""
        }
        if (s == ConnState.CONNECTED || s == ConnState.PROXY) {
            _healthStage.value = "متصل"
        }
        if (s == ConnState.IDLE || s == ConnState.ERROR) {
            _healthStage.value =
                if (s == ConnState.ERROR) "خطا" else "قطع"
            _exitIp.value = ""
            _exitCountry.value = ""
            _exitCity.value = ""
            _speed.value = 0L to 0L
            _history.value = emptyList()
            // Session totals intentionally survive disconnect (final
            // numbers stay visible); they reset on the next CONNECTING.
            if (s == ConnState.IDLE) { _activeMethod.value = ""; _activeEngine.value = "" }
        }
    }
    fun setActiveMethod(id: String) { _activeMethod.value = id }
    fun setActiveEngine(id: String) { _activeEngine.value = id }
    fun setPing(ms: Long) { if (_ping.value != ms) _ping.value = ms }
    /** exitIp is the pure IP only; country lives in exitCountry. Any
     *  legacy "ip · CC" value is stripped here so callers cannot mix them. */
    fun setExitIp(ip: String) {
        _exitIp.value = ip.trim().substringBefore(" ").substringBefore("·").trim()
    }
    fun setExitCountry(cc: String) {
        val v = cc.trim().uppercase()
        _exitCountry.value = if (v.matches(Regex("""^[A-Z]{2}$"""))) v else ""
    }
    fun setExitCity(city: String) {
        _exitCity.value = city.trim().take(40)
    }
    fun setConnectedSince(epochMs: Long) { _connectedSince.value = epochMs }
    fun setConnectStage(stage: String) { _connectStage.value = stage }
    fun setLastConnectSec(sec: Long) { _lastConnectSec.value = sec }
    fun setSessionTotals(downBytes: Long, upBytes: Long) {
        // Session totals only. The daily-usage («حجم مصرف امروز»)
        // computation/storage was deleted in v6.13.41 (akma) and
        // must not come back here.
        if (_sessionDown.value != downBytes) _sessionDown.value = downBytes
        if (_sessionUp.value != upBytes) _sessionUp.value = upBytes
    }
    fun setSpeed(down: Long, up: Long) {
        val v = down to up
        if (_speed.value != v) _speed.value = v
        _history.value = (_history.value + v).takeLast(60)
    }
}
