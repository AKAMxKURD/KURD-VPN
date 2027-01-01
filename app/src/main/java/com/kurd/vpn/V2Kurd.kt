package com.kurd.vpn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.AppScope
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.RealDelay
import com.kurd.vpn.core.SingBox
import com.kurd.vpn.core.V2Settings
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.core.Xray
import com.kurd.vpn.ui.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.util.UUID
import java.net.HttpURLConnection

/**
 * v6.3.0 — v2kurd config client + the new Free Configs / Telegram Proxy
 * sections. Design learned from v2rayNG's config section only (latest
 * beta 2.4.8, GPL-3.0 — idea only, no code copied) and akma's photos:
 * top action panel, config list (name / address / protocol / ping),
 * big bottom connect pill. Every config-needing protocol of the app
 * lives here now; saved configs persist in Prefs JSON.
 *
 * Real engine support (honest): VLESS/VMess/Trojan/Shadowsocks/SOCKS/
 * HTTP/WireGuard .conf on Xray; TUIC/Hysteria2/Hysteria/AnyTLS/
 * ShadowTLS/NaiveProxy (+ the above) on sing-box; Brook/Chisel
 * on their bundled Go cores when present.
 * No engine in the app for: OpenVPN .ovpn, SoftEther native,
 * AmneziaWG obfuscation, TrustTunnel, Lantern/Geph native engines —
 * such entries are kept, labelled, and fail honestly on connect.
 */

data class V2Entry(
    val id: String,
    var name: String,
    var text: String,
    val source: String = "",      // hidden protocol id it came from
    val sub: String = "",         // subscription URL it came from
    var pingMs: Long = -1,        // -1 untested, 0 failed, >0 real TCP ping
    var saved: Boolean = false,
    val addedAt: Long = System.currentTimeMillis(),
)

object V2Store {
    private const val KEY = "v2kurd_configs"

    fun load(): MutableList<V2Entry> {
        val raw = Prefs.str(KEY, "")
        val out = mutableListOf<V2Entry>()
        if (raw.isNotBlank()) try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out += V2Entry(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    name = o.optString("name", ""),
                    text = o.optString("text", ""),
                    source = o.optString("source", ""),
                    sub = o.optString("sub", ""),
                    pingMs = o.optLong("ping", -1),
                    saved = o.optBoolean("saved", false),
                    addedAt = o.optLong("addedAt", 0),
                )
            }
        } catch (_: Throwable) { }
        // v6.13.38 (akma): all DNS tunnels deleted; drop old
        // WhiteDNS/CottenDNS/SlipNet/MasterDNS/VayDNS entries.
        val dnsSources = setOf("whitedns", "cottendns", "slipnet",
            "masterdns", "vaydns", "dnstt")
        if (out.removeAll { it.source in dnsSources }) save(out)
        // Migration (once per source): configs saved under the old
        // separate protocol cards move into v2kurd, tagged by source.
        var changed = false
        for (id in Methods.v2kurdHiddenIds) {
            val cfg = Prefs.str("config_$id", "").trim()
            if (cfg.isNotBlank() && out.none { it.text == cfg }) {
                out += V2Entry(
                    id = UUID.randomUUID().toString(),
                    name = Methods.byId(id).fa, text = cfg, source = id,
                    saved = true)
                changed = true
            }
        }
        if (changed) save(out)
        return out
    }

    fun save(list: List<V2Entry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(JSONObject()
                .put("id", e.id).put("name", e.name).put("text", e.text)
                .put("source", e.source).put("sub", e.sub)
                .put("ping", e.pingMs).put("saved", e.saved)
                .put("addedAt", e.addedAt))
        }
        Prefs.setStr(KEY, arr.toString())
    }

    private val linkPrefixes = listOf(
        "vless://", "vmess://", "trojan://", "ss://", "ssr://",
        "tuic://", "hysteria2://", "hy2://", "hysteria://", "anytls://",
        "naive://", "naive+https://", "naive+quic://", "shadowtls://",
        "socks://", "socks5://", "brook://", "tt://", "wireguard://",
        "ssh://", "openconnect://", "anyconnect://", "ikev2://",
        "mieru://", "mierus://", "juicity://", "shadowquic://",
        "sq://", "sudoku://", "trusttunnel://", "l2tp://",
    )

    /** Extract config links / WireGuard conf / raw text from pasted or
     *  fetched content (plain lines or base64 subscription body). */
    fun extract(text: String): List<String> {
        var body = text.trim()
        if (!body.contains("://") && !body.contains("[Interface]")) {
            try {
                val decoded = String(Base64.decode(
                    body.replace(Regex("\\s"), ""), Base64.DEFAULT))
                if (decoded.contains("://")) body = decoded
            } catch (_: Throwable) { }
        }
        if (body.contains("[Interface]")) return listOf(body)
        val links = body.lineSequence().map { it.trim() }
            .filter { line -> linkPrefixes.any { line.startsWith(it) } }
            .distinct().toList()
        if (links.isNotEmpty()) return links
        // Free-form config (Brook args, JSON, .ovpn…):
        // keep the whole text as one entry; engine routing decides.
        return if (body.isNotBlank()) listOf(body) else emptyList()
    }

    /** v6.13.55 auto-detect: "sub" / "config" / "invalid". */
    fun classifyInput(text: String): String {
        val t = text.trim()
        if (t.isBlank()) return "invalid"
        val lines = t.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size == 1 && (lines[0].startsWith("http://") ||
                lines[0].startsWith("https://")) &&
            linkPrefixes.none { lines[0].startsWith(it) }) return "sub"
        if (t.contains("[Interface]") ||
            linkPrefixes.any { t.contains(it) }) return "config"
        // base64 subscription body pasted directly
        try {
            val d = String(Base64.decode(
                t.replace(Regex("\\s"), ""), Base64.DEFAULT))
            if (linkPrefixes.any { d.contains(it) }) return "config"
        } catch (_: Throwable) {}
        if (t.startsWith("{") || t.contains("client") ||
            t.contains("[peer]")) return "config"
        return "invalid"
    }

    /** Display info: name / protocol / address:port from the real parsers. */
    fun info(e: V2Entry): Triple<String, String, String> {
        val t = e.text.trim()
        Xray.parseAny(t)?.let {
            return Triple(Xray.safeName(e.name.ifBlank { it.name }), it.protocol,
                "${it.address}:${it.port}")
        }
        SingBox.parseAny(t)?.let {
            return Triple(Xray.safeName(e.name.ifBlank { it.name }), it.protocol,
                "${it.address}:${it.port}")
        }
        val scheme = t.substringBefore("://", "")
            .ifBlank { e.source.ifBlank { "config" } }
        val hostPort = Regex("""([\w.\-]+\.[\w.\-]+|\d+\.\d+\.\d+\.\d+):(\d{2,5})""")
            .find(t)?.value ?: ""
        return Triple(e.name.ifBlank { scheme }, scheme, hostPort)
    }

    fun addressPort(e: V2Entry): Pair<String, Int>? {
        val t = e.text.trim()
        Xray.parseAny(t)?.let { return it.address to it.port }
        SingBox.parseAny(t)?.let { return it.address to it.port }
        val m = Regex("""([\w.\-]+\.[\w.\-]+|\d+\.\d+\.\d+\.\d+):(\d{2,5})""")
            .find(t) ?: return null
        return m.groupValues[1] to (m.groupValues[2].toIntOrNull() ?: 443)
    }

    suspend fun fetchText(url: String, timeoutMs: Int = 20_000): String? =
        withContext(Dispatchers.IO) {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = timeoutMs; conn.readTimeout = timeoutMs
                conn.setRequestProperty("User-Agent", "KURD-VPN")
                if (conn.responseCode != 200) {
                    conn.disconnect(); return@withContext null
                }
                val cap = 2_000_000
                val out = StringBuilder()
                conn.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(8192)
                    while (out.length < cap) {
                        val n = r.read(buf); if (n < 0) break
                        out.append(buf, 0, minOf(n, cap - out.length))
                    }
                }
                conn.disconnect(); out.toString()
            } catch (_: Throwable) { null }
        }

    /** Fetch a subscription AND its Subscription-Userinfo header
     *  (remaining volume/days, v6.13.44 akma). Header absent =
     *  usage stays blank, never invented. */
    suspend fun fetchSub(url: String, ctx: android.content.Context? = null): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 20_000; conn.readTimeout = 20_000
                conn.setRequestProperty("User-Agent", "KURD-VPN")
                if (conn.responseCode != 200) {
                    conn.disconnect(); return@withContext null
                }
                val subInfo = com.kurd.vpn.core.SubInfo.parse(
                    conn.getHeaderField("Subscription-Userinfo"))
                if (ctx != null) com.kurd.vpn.core.QuotaReminder
                    .maybeNotify(ctx, url, subInfo)
                val usage = subInfo?.fa() ?: ""
                val cap = 2_000_000
                val out = StringBuilder()
                conn.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(8192)
                    while (out.length < cap) {
                        val n = r.read(buf); if (n < 0) break
                        out.append(buf, 0, minOf(n, cap - out.length))
                    }
                }
                conn.disconnect(); out.toString() to usage
            } catch (_: Throwable) { null }
        }

    /** Real TCP ping to the config server (v2rayNG TCPing style). */
    suspend fun tcpPing(host: String, port: Int, timeoutMs: Int = 4_000): Long =
        withContext(Dispatchers.IO) {
            try {
                val t0 = System.currentTimeMillis()
                Socket().use {
                    it.connect(InetSocketAddress(host, port), timeoutMs)
                }
                System.currentTimeMillis() - t0
            } catch (_: Throwable) { 0L }
        }

    /** REAL delay through each config itself (v6.4.0), never a bare
     *  TCP connect to its server. 0 = the config did not carry
     *  traffic, however open its port was. */
    suspend fun pingAll(ctx: Context, list: List<V2Entry>,
        scope: String = "v2kurd") {
        val results = RealDelay.testAll(ctx, list.map { it.text },
            scope = scope)
        list.forEach { it.pingMs = results[it.text] ?: 0L }
    }
}


/**
 * App-level state for the v2kurd / free-configs / telegram-proxy
 * sections (v6.13.58 fix). Entries, busy flags and capsule ping
 * live here, NOT in composition: a fetch/ping job launched on
 * [AppScope] keeps running when the user leaves the section,
 * writes its result here + to Prefs, and returning shows the
 * live/final state instead of a cancelled, empty one.
 */
object SectionTasks {
    private val _v2 = MutableStateFlow<List<V2Entry>>(emptyList())
    private val _free = MutableStateFlow<List<V2Entry>>(emptyList())
    private val _tg = MutableStateFlow<List<V2Entry>>(emptyList())
    private var v2Loaded = false
    private var freeLoaded = false
    private var tgLoaded = false

    @Synchronized fun v2Flow(): StateFlow<List<V2Entry>> {
        if (!v2Loaded) { _v2.value = V2Store.load(); v2Loaded = true }
        return _v2.asStateFlow()
    }
    @Synchronized fun freeFlow(): StateFlow<List<V2Entry>> {
        if (!freeLoaded) {
            _free.value = FeedStore.load("free_configs_list")
            freeLoaded = true
        }
        return _free.asStateFlow()
    }
    @Synchronized fun tgFlow(
        load: () -> List<V2Entry>,
    ): StateFlow<List<V2Entry>> {
        if (!tgLoaded) { _tg.value = load(); tgLoaded = true }
        return _tg.asStateFlow()
    }
    fun setV2(list: List<V2Entry>) {
        synchronized(this) { v2Loaded = true }; _v2.value = list
    }
    fun setFree(list: List<V2Entry>) {
        synchronized(this) { freeLoaded = true }; _free.value = list
    }
    fun setTg(list: List<V2Entry>) {
        synchronized(this) { tgLoaded = true }; _tg.value = list
    }

    // Busy label per section key ("v2kurd"/"free"/"tg"/"subs_*"),
    // "" = idle. One guarded job per section at a time, held in
    // AppScope so leaving/returning cannot start a duplicate.
    private val _busy = MutableStateFlow<Map<String, String>>(emptyMap())
    val busy: StateFlow<Map<String, String>> = _busy.asStateFlow()

    fun tryJob(
        key: String, label: String, fgLabel: String,
        block: suspend () -> Unit,
    ): Boolean {
        var started = false
        _busy.update { cur ->
            if (cur[key].isNullOrEmpty()) {
                started = true; cur + (key to label)
            } else cur
        }
        if (!started) return false
        val ok = AppScope.tryLaunch(key, fgLabel) {
            try { block() } finally { _busy.update { it - key } }
        }
        if (!ok) _busy.update { it - key }
        return ok
    }

    // Bottom-capsule real ping per section: result survives
    // leaving the section and is shown on return.
    data class Capsule(val busy: Boolean = false, val ping: String = "")
    private val _capsule =
        MutableStateFlow<Map<String, Capsule>>(emptyMap())
    val capsule: StateFlow<Map<String, Capsule>> = _capsule.asStateFlow()

    fun tryCapsule(key: String): Boolean {
        var started = false
        _capsule.update { cur ->
            if (cur[key]?.busy == true) cur else {
                started = true
                cur + (key to Capsule(busy = true, ping = ""))
            }
        }
        return started
    }
    fun finishCapsule(key: String, ping: String) {
        _capsule.update { it + (key to Capsule(false, ping)) }
    }
}

fun copyText(ctx: Context, label: String, text: String) {
    val ok = com.kurd.vpn.core.SafeCopy.copy(ctx, label, text)
    toast(ctx, if (ok) tr("کپی شد", "Copied", "کۆپی کرا")
        else tr("کپی نشد؛ متن خیلی بزرگ است",
            "Copy failed; text too large", "کۆپی نەبوو"))
}

fun shareText(ctx: Context, text: String) {
    try {
        ctx.startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text), null))
    } catch (_: Throwable) { copyText(ctx, "config", text) }
}

/** Top action panel item (icon + label), v2rayNG-style. */
@Composable
fun TopAction(icon: String, label: String, enabled: Boolean = true,
              modifier: Modifier = Modifier,
              onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(icon, fontSize = 19.sp,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f))
        Text(label, fontSize = 11.sp, maxLines = 1, softWrap = false,
            overflow = TextOverflow.Ellipsis,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f))
    }
}

/** Big bottom connect pill (photo 2): status text + round play/stop. */
@Composable
fun ConnectPill(status: String, sub: String, connected: Boolean,
                busy: Boolean, accent: Color,
                onPing: () -> Unit = {}, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().shadow(8.dp, RoundedCornerShape(999.dp),
                clip = false)
            .clip(RoundedCornerShape(999.dp))
            .background(Brush.horizontalGradient(listOf(
                accent.copy(alpha = 0.85f),
                accent.copy(alpha = 0.45f),
                Color(0xFF1A1A20))))
            .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(999.dp))
            .clickable { onPing() }
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(status, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                color = Color.White, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(sub, fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.8f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(
            Modifier.size(52.dp).clip(CircleShape)
                .background(Color.White.copy(alpha = 0.92f))
                .clickable { onClick() },
            contentAlignment = Alignment.Center,
        ) {
            Text(when {
                busy -> "…"
                connected -> "⏹"
                else -> "▶"
            }, fontSize = 22.sp, color = Color(0xFF212121),
                fontWeight = FontWeight.Bold)
        }
    }
}


/** Bottom capsule: tap = re-ping selected config,
 *  play button = connect/disconnect. */
@Composable
fun V2Capsule(connected: Boolean, connecting: Boolean,
              selected: V2Entry?, capsulePing: String,
              capsuleBusy: Boolean, accent: Color,
              onPing: () -> Unit, onToggle: () -> Unit) {
    ConnectPill(
        status = when {
            connected -> tr("متصل است", "Connected", "پەیوەستە")
            connecting -> tr("در حال اتصال…", "Connecting…",
                "پەیوەست دەبێت…")
            selected != null -> V2Store.info(selected).first
            else -> tr("کانفیگی انتخاب نشده", "No config selected",
                "کانفیگ هەڵنەبژێردراوە")
        },
        sub = when {
            capsuleBusy -> tr("در حال پینگ…", "Pinging…",
                "پینگ دەکرێت…")
            capsulePing.isNotBlank() -> capsulePing
            connected || connecting ->
                tr("ضربه روی کپسول = پینگ · دکمهٔ پخش = قطع",
                    "Tap capsule = ping · play = disconnect",
                    "دەست لێدان = پینگ")
            selected != null -> tr(
                "ضربه روی کپسول = پینگ · دکمهٔ پخش = اتصال",
                "Tap capsule = ping · play = connect",
                "دەست لێدان = پینگ")
            else -> tr("از فهرست کانفیگ‌ها یکی را انتخاب کن",
                "Pick one from the config list", "یەکێک هەڵبژێرە")
        },
        connected = connected, busy = connecting,
        accent = accent,
        onPing = onPing,
    ) { onToggle() }
}

/** Share-config section as a dialog (akma: QR lives ONLY in
 *  share; the v6.13.58 «خانه» tab inside v2kurd/free-configs is
 *  removed, configs list stays as it was). Opened from a
 *  config's ⋮ menu (v2kurd) / share chip (free configs). */
@Composable
fun V2ShareDialog(entry: V2Entry, onClose: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF1A1012),
        title = {
            Text(tr("اشتراک‌گذاری کانفیگ", "Share config",
                "هاوبەشکردنی کانفیگ"))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(V2Store.info(entry).first, fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Text(tr("1. این کانفیگ خصوصی است؛ فقط به فرد مطمئن بده.",
                    "1. Private config; share only with someone trusted.",
                    "1. ئەم کانفیگە تایبەتە."),
                    fontSize = 12.sp, color = Color(0xFFFFB74D))
                QrShareButton { entry.text }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallChip(tr("کپی کانفیگ", "Copy config",
                        "کۆپی کانفیگ")) {
                        copyText(ctx, "config", entry.text) }
                    SmallChip(tr("اشتراک‌گذاری متنی", "Share as text",
                        "هاوبەشکردن")) {
                        shareText(ctx, entry.text) }
                }
            }
        },
        confirmButton = {
            Button(onClick = onClose) {
                Text(tr("بستن", "Close", "داخستن")) }
        },
    )
}

/** Protocol log as a dialog, opened from the small لاگ button
 *  beside the help chip (akma: not a big panel under the list). */
@Composable
fun V2LogDialog(method: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF1A1012),
        title = { Text(tr("لاگ پروتکل", "Protocol log", "لۆگی پرۆتۆکۆڵ")) },
        text = { V2LogPanel(method = method, startOpen = true) },
        confirmButton = {
            Button(onClick = onClose) {
                Text(tr("بستن", "Close", "داخستن")) }
        },
    )
}

/** Hidden-protocol source for an edited config text: when the type
 *  (scheme) changes in edit, source follows the new type. */
fun sourceForEditedText(text: String, oldSource: String): String {
    val scheme = text.trim().substringBefore("://", "").lowercase()
    return when (scheme) {
        "tuic" -> "tuic"
        "hysteria2", "hy2", "hysteria" -> "hysteria2"
        "shadowtls" -> "shadowtls"
        "naive", "naive+https", "naive+quic" -> "naiveproxy"
        "brook" -> "brook"
        "ss" -> if (oldSource == "outline") "outline" else "studio"
        "vless", "vmess", "trojan", "socks", "socks5" ->
            if (oldSource in listOf("private", "npv", "fronting"))
                oldSource else "studio"
        "anytls" -> "singbox"
        else -> oldSource
    }
}

// ---------------------------------------------------------------------------
// v2kurd screen
// ---------------------------------------------------------------------------

@Composable
fun V2KurdScreen(back: () -> Unit, goHome: () -> Unit) {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    // Entries/busy/capsule are app-level (SectionTasks): jobs
    // run on AppScope and survive leaving this section.
    val entries by remember { SectionTasks.v2Flow() }.collectAsState()
    val busyMap by SectionTasks.busy.collectAsState()
    val busy = busyMap["v2kurd"] ?: ""
    val capsuleState by SectionTasks.capsule.collectAsState()
    val capsulePing = capsuleState["v2kurd"]?.ping ?: ""
    val capsuleBusy = capsuleState["v2kurd"]?.busy == true
    var showAdd by remember { mutableStateOf(false) }
    var filterSub by remember { mutableStateOf("") } // ""=all "manual" "saved" or sub url
    var page by remember { mutableStateOf("") }
    var showLog by remember { mutableStateOf(false) }
    var editEntry by remember { mutableStateOf<V2Entry?>(null) }
    var deleteEntry by remember { mutableStateOf<V2Entry?>(null) }
    var shareEntry by remember { mutableStateOf<V2Entry?>(null) }
    val selectedId = prefStr("v2kurd_selected_id", "")
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val connected = active == "v2kurd" && state == ConnState.CONNECTED
    val connecting = active == "v2kurd" && state == ConnState.CONNECTING

    fun persist(list: List<V2Entry>) {
        V2Store.save(list); SectionTasks.setV2(list.toList())
        // Read selection fresh: a background job finishing after
        // the user left/returned must not clear a newer choice.
        val selNow = Prefs.str("v2kurd_selected_id", "")
        if (selNow.isNotBlank() && list.none { it.id == selNow }) {
            Prefs.setStr("v2kurd_selected_id", "")
            Prefs.setStr("config_v2kurd", "")
            Prefs.setStr("v2kurd_source", "")
        }
    }
    fun select(e: V2Entry) {
        Prefs.setStr("v2kurd_selected_id", e.id)
        Prefs.setStr("config_v2kurd", e.text)
        Prefs.setStr("v2kurd_source", e.source)
        Prefs.setSelectedMethod("v2kurd")
    }
    fun addTexts(texts: List<String>, sub: String = ""): Int {
        val cur = SectionTasks.v2Flow().value.toMutableList()
        var added = 0
        for (t in texts) {
            // Validate before adding: broken config is refused
            // at once with one clear reason, never stored.
            val invalid = com.kurd.vpn.core.ConfigValidator
                .validate(t)
            if (invalid != null) {
                toast(appCtx, invalid); continue
            }
            if (cur.any { it.text == t }) continue
            val e = V2Entry(UUID.randomUUID().toString(), "", t, sub = sub)
            e.name = V2Store.info(e).first
            cur.add(0, e); added++
        }
        persist(cur)
        val warn = texts.firstNotNullOfOrNull {
            com.kurd.vpn.core.ConfigGuard.warnText(it)
                .takeIf { w -> w.isNotBlank() } }
        if (warn != null) toast(appCtx, warn)
        return added
    }
    fun pingAll() {
        SectionTasks.tryJob("v2kurd", "ping",
            "پینگ کانفیگ‌ها در پس‌زمینه ادامه دارد") {
            val list = SectionTasks.v2Flow().value
                .map { it.copy(pingMs = -1) }
            persist(list)
            V2Store.pingAll(appCtx, list)
            // Merge into the CURRENT list: edits made while the
            // test ran (or while away) are not overwritten.
            val byId = list.associate { it.id to it.pingMs }
            var out = SectionTasks.v2Flow().value.map { e ->
                byId[e.id]?.let { e.copy(pingMs = it) } ?: e
            }
            if (V2Settings.bool("v2kurd", "delete_invalid_after_ping", false))
                out = out.filter { it.pingMs > 0 || it.saved }
            if (V2Settings.bool("v2kurd", "sort_after_ping", true))
                out = out.sortedBy {
                    if (it.pingMs > 0) it.pingMs else Long.MAX_VALUE
                }
            persist(out)
            toast(appCtx, tr("پینگ تمام شد", "Ping finished", "پینگ تەواو بوو"))
        }
    }
    fun updateSubs() {
        val subs = V2Settings.subs("v2kurd").filter { it.enabled }
        if (subs.isEmpty()) {
            toast(ctx, tr("اول از «اشتراک‌ها» یک اشتراک اضافه کن",
                "Add a subscription first in Subscriptions",
                "سەرەتا بەشدارییەک زیاد بکە"))
            return
        }
        SectionTasks.tryJob("v2kurd", "subs",
            "آپدیت اشتراک‌ها در پس‌زمینه ادامه دارد") {
            var added = 0
            var failed = 0
            for (sub in subs) {
                val fetchedSub = V2Store.fetchSub(sub.url, appCtx)
                if (fetchedSub == null) { failed++; continue }
                val (body, usage) = fetchedSub
                if (usage.isNotBlank()) sub.usage = usage
                val texts = V2Store.extract(body)
                if (texts.isEmpty()) continue
                val current = SectionTasks.v2Flow().value
                val kept = current.filter { it.sub != sub.url || it.saved }
                val oldByText = current.associateBy { it.text }
                val fresh = texts.filter { t -> kept.none { it.text == t } }
                    .map { t -> oldByText[t]?.copy(sub = sub.url)
                        ?: V2Entry(UUID.randomUUID().toString(), "", t,
                            sub = sub.url).also {
                            it.name = V2Store.info(it).first } }
                persist(fresh + kept)
                added += fresh.size
                sub.updatedAt = System.currentTimeMillis()
                V2Settings.saveSubs("v2kurd", V2Settings.subs("v2kurd")
                    .map { if (it.id == sub.id) sub else it })
            }
            toast(appCtx, tr(
                "اشتراک‌ها: $added کانفیگ تازه" +
                    if (failed > 0) " · $failed اشتراک دانلود نشد" else "",
                "Subs: $added new" +
                    if (failed > 0) " · $failed failed" else "",
                "بەشدارییەکان: $added"))
        }
    }


    fun addSubscription(urlIn: String) {
        val url = urlIn.trim()
        val subs = V2Settings.subs("v2kurd")
        val existing = subs.firstOrNull { it.url == url }
        val subName = existing?.name ?: V2Settings.nextSubName("v2kurd")
        if (existing == null) {
            subs.add(V2Settings.Sub(UUID.randomUUID().toString(),
                subName, url))
            V2Settings.saveSubs("v2kurd", subs)
        }
        val started = SectionTasks.tryJob("v2kurd", "subs",
            "دانلود اشتراک در پس‌زمینه ادامه دارد") {
            val fetched = V2Store.fetchSub(url, appCtx)
            val body = fetched?.first
            if (fetched != null && fetched.second.isNotBlank()) {
                val all = V2Settings.subs("v2kurd")
                all.firstOrNull { it.url == url }?.let {
                    it.usage = fetched.second
                    it.updatedAt = System.currentTimeMillis()
                    V2Settings.saveSubs("v2kurd", all)
                }
            }
            if (body == null) toast(appCtx, tr(
                "اشتراک $subName دانلود نشد؛ لینک را چک کن.",
                "Subscription $subName download failed.",
                "بەشدارییەکە دانەگیرا."))
            else {
                val n = addTexts(V2Store.extract(body), sub = url)
                toast(appCtx, tr(
                    "اشتراک $subName: $n کانفیگ آمد",
                    "$subName: $n configs", "$subName: $n کانفیگ"))
            }
        }
        if (!started) toast(ctx, tr(
            "یک کار در حال انجام است؛ تمام شد دوباره بزن.",
            "Another task is running; try again when it finishes.",
            "کارێک لە ئارادایە."))
    }

    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) AppScope.launch("افزودن کانفیگ از فایل") {
            val text = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.readText() ?: ""
                } catch (_: Throwable) { "" }
            }
            if (V2Store.classifyInput(text) == "sub") {
                addSubscription(text.trim()); return@launch
            }
            val n = addTexts(V2Store.extract(text))
            toast(ctx, tr("$n کانفیگ از فایل اضافه شد",
                "$n configs added from file", "$n کانفیگ زیاد کرا"))
        }
    }

    // v6.8.7: QR from gallery -> add config.
    val qrLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) AppScope.launch("افزودن کانفیگ از QR") {
            val decoded = withContext(Dispatchers.IO) {
                QrScan.decode(appCtx, uri)
            }
            if (decoded.isNullOrBlank()) toast(appCtx, tr(
                "توی این عکس QR پیدا نشد",
                "No QR code found in that image",
                "لەم وێنەیەدا QR نەدۆزرایەوە"))
            else {
                if (V2Store.classifyInput(decoded) == "sub") {
                    addSubscription(decoded.trim())
                } else {
                val n = addTexts(V2Store.extract(decoded))
                toast(ctx, tr("$n کانفیگ از QR اضافه شد",
                    "$n configs added from QR", "$n کانفیگ زیاد کرا"))
                }
            }
        }
    }

    if (showAdd) AddConfigDialog(
        onClose = { showAdd = false },
        onAddText = { text ->
            showAdd = false
            when (V2Store.classifyInput(text)) {
                "sub" -> addSubscription(text.trim())
                "config" -> {
                    val n = addTexts(V2Store.extract(text))
                    toast(ctx, tr("$n کانفیگ اضافه شد",
                        "$n configs added", "$n کانفیگ زیاد کرا"))
                }
                else -> toast(ctx, tr(
                    "این متن کانفیگ یا لینک اشتراک نیست؛ چیزی اضافه نشد.",
                    "Not a config or subscription link.",
                    "ئەمە کۆنفیگ یان بەستەری بەشداری نییە."))
            }
        },
        onAddSub = { url -> addSubscription(url) },
        onPickFile = { showAdd = false; fileLauncher.launch(arrayOf("*/*")) },
        onScanQr = { showAdd = false; qrLauncher.launch(arrayOf("image/*")) },
    )
    when (page) {
        "menu" -> { V2MenuScreen("v2kurd", "v2kurd",
            back = { page = "" }, open = { page = it }); return }
        "subs" -> { SubsScreen("v2kurd", back = { page = "menu" }) { sub ->
            val (body, usage) = V2Store.fetchSub(sub.url, appCtx)
                ?: return@SubsScreen -1
            if (usage.isNotBlank()) {
                sub.usage = usage
                V2Settings.saveSubs("v2kurd", V2Settings.subs("v2kurd")
                    .map { if (it.id == sub.id) sub else it })
            }
            val texts = V2Store.extract(body)
            val current = SectionTasks.v2Flow().value
            val kept = current.filter { it.sub != sub.url || it.saved }
            val oldByText = current.associateBy { it.text }
            val fresh = texts.filter { t -> kept.none { it.text == t } }
                .map { t -> oldByText[t]?.copy(sub = sub.url)
                    ?: V2Entry(UUID.randomUUID().toString(), "", t,
                        sub = sub.url).also {
                        it.name = V2Store.info(it).first } }
            persist(fresh + kept); fresh.size
        }; return }
        "routing" -> { RoutingScreen("v2kurd",
            back = { page = "menu" }); return }
        "settings" -> { V2SettingsScreen("v2kurd",
            back = { page = "menu" }); return }
    }
    editEntry?.let { e ->
        EditConfigDialog(e, onClose = { editEntry = null }) { name, text ->
            val list = entries.map {
                if (it.id == e.id) it.copy(name = name, text = text,
                    source = sourceForEditedText(text, it.source),
                    pingMs = -1) else it
            }
            persist(list)
            if (selectedId == e.id) list.firstOrNull { it.id == e.id }
                ?.let { select(it) }
            editEntry = null
        }
    }
    deleteEntry?.let { e ->
        AlertDialog(
            onDismissRequest = { deleteEntry = null },
            title = { Text(tr("حذف کانفیگ؟", "Delete config?",
                "سڕینەوەی کانفیگ؟")) },
            text = { Text(V2Store.info(e).first) },
            confirmButton = {
                Button(onClick = {
                    persist(entries.filter { it.id != e.id })
                    deleteEntry = null
                }) { Text(tr("حذف", "Delete", "سڕینەوە")) }
            },
            dismissButton = {
                TextButton(onClick = { deleteEntry = null }) {
                    Text(tr("نه", "No", "نەخێر"))
                }
            },
        )
    }

    val subList = remember(entries.size, busy) {
        V2Settings.subs("v2kurd") }
    val shown = when (filterSub) {
        "" -> entries
        "manual" -> entries.filter { it.sub.isBlank() }
        "saved" -> entries.filter { it.saved }
        else -> entries.filter { it.sub == filterSub }
    }
    val selected = entries.firstOrNull { it.id == selectedId }

    // Capsule: tap = re-ping selected, play = connect/disconnect.
    // Real ping runs on AppScope: leaving the section does not
    // cancel it; result is kept in SectionTasks for return.
    fun capsuleTap() {
        val sel = selected
        if (sel == null) toast(ctx, tr(
            "اول یک کانفیگ انتخاب کن",
            "Pick a config first", "سەرەتا کانفیگێک هەڵبژێرە"))
        else if (SectionTasks.tryCapsule("v2kurd")) {
            AppScope.launch("پینگ واقعی کانفیگ در پس‌زمینه ادامه دارد") {
                try {
                    val ms = RealDelay.testOne(appCtx, sel.text)
                    SectionTasks.finishCapsule("v2kurd", if (ms > 0)
                        tr("پینگ واقعی: $ms ms",
                            "Real ping: $ms ms", "پینگ: $ms ms")
                    else tr("پینگ جواب نداد",
                        "Ping failed", "پینگ وەڵامی نەدایەوە"))
                    persist(SectionTasks.v2Flow().value.map {
                        if (it.id == sel.id)
                            it.copy(pingMs = ms) else it })
                } catch (t: Throwable) {
                    SectionTasks.finishCapsule("v2kurd", tr(
                        "پینگ جواب نداد", "Ping failed",
                        "پینگ وەڵامی نەدایەوە"))
                    throw t
                }
            }
        }
    }
    fun capsuleToggle() {
        when {
            connected || connecting -> ConnectionController.stop()
            selected != null -> {
                select(selected)
                ConnectionController.start("v2kurd", Prefs.country)
            }
            else -> toast(ctx, tr("اول یک کانفیگ انتخاب کن",
                "Pick a config first", "سەرەتا کانفیگێک هەڵبژێرە"))
        }
    }
    if (showLog) V2LogDialog("v2kurd") { showLog = false }
    shareEntry?.let { e -> V2ShareDialog(e) { shareEntry = null } }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CloseButton(back)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("v2kurd", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(tr("${entries.size} کانفیگ · همهٔ پروتکل‌های کانفیگی اینجاست",
                    "${entries.size} configs · all config protocols live here",
                    "${entries.size} کانفیگ"),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onBackground
                        .copy(alpha = 0.65f))
            }
            SmallChip(tr("لاگ", "Log", "لۆگ")) { showLog = true }
            Spacer(Modifier.width(6.dp))
            SectionHelpChip("v2kurd")
        }
        Spacer(Modifier.height(10.dp))
        // Top panel — exact left-to-right order akma asked for:
        // تنظیمات، افزودن، آپدیت اشتراک، مرتب، پینگ، حذف بی‌پینگ‌ها
        GlassPanel(Modifier.fillMaxWidth()) {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TopAction("☰", tr("منو", "Menu", "مینو")) {
                        page = "menu"
                    }
                    TopAction("＋", tr("افزودن", "Add", "زیادکردن")) {
                        showAdd = true
                    }
                    TopAction("⟳", tr("آپدیت اشتراک", "Update subs",
                        "نوێکردنەوە"), enabled = busy.isEmpty()) {
                        updateSubs()
                    }
                    TopAction("⇅", tr("مرتب", "Sort", "ڕیزکردن")) {
                        if (entries.none { it.pingMs > 0 }) toast(ctx, tr(
                            "اول پینگ بزن؛ هنوز پینگی نیست که مرتب شود.",
                            "Ping first; nothing to sort yet.",
                            "سەرەتا پینگ بکە."))
                        else persist(entries.sortedBy {
                            if (it.pingMs > 0) it.pingMs else Long.MAX_VALUE
                        })
                    }
                    TopAction("⚡", tr("پینگ", "Ping", "پینگ"),
                        enabled = busy.isEmpty()) { pingAll() }
                    TopAction("🗑", tr("حذف بی‌پینگ‌ها", "Delete invalid",
                        "سڕینەوەی بێپینگ")) {
                        val keptList = entries.filter {
                            it.pingMs > 0L || it.saved }
                        persist(keptList)
                        toast(ctx, tr(
                            "${entries.size - keptList.size} کانفیگ بی‌پینگ حذف شد",
                            "${entries.size - keptList.size} invalid configs deleted",
                            "سڕایەوە"))
                    }
                }
            }
        }
        if (busy.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(tr("در حال انجام…", "Working…", "لە کاردایە…"),
                fontSize = 13.sp, color = Color(0xFFFFC107))
        }

        // v6.13.55: subscriptions separated with names (sub1/sub2…)
        if (subList.isNotEmpty() || entries.any { it.saved }) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = filterSub == "",
                    onClick = { filterSub = "" },
                    label = { Text(tr("همه", "All", "هەموو") +
                        " (${entries.size})") })
                FilterChip(selected = filterSub == "manual",
                    onClick = { filterSub = "manual" },
                    label = { Text(tr("دستی", "Manual", "دەستی") +
                        " (${entries.count { it.sub.isBlank() }})") })
                if (entries.any { it.saved }) FilterChip(
                    selected = filterSub == "saved",
                    onClick = { filterSub = "saved" },
                    label = { Text("★ (${entries.count { it.saved }})") })
                subList.forEach { sub ->
                    FilterChip(selected = filterSub == sub.url,
                        onClick = { filterSub = sub.url },
                        label = { Text(sub.name +
                            " (${entries.count { it.sub == sub.url }})") })
                }
                FilterChip(selected = false,
                    onClick = { page = "subs" },
                    label = { Text(tr("اشتراک‌ها", "Subscriptions",
                        "بەشدارییەکان")) })
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (shown.isEmpty()) item(key = "empty") {
                GlassPanel(Modifier.fillMaxWidth()) {
                    Text(tr("1. کانفیگی اینجا نیست.\n" +
                        "2. با «افزودن» کانفیگ یا لینک اشتراک بده، " +
                        "یا «آپدیت اشتراک» را بزن.",
                        "1. No configs here.\n2. Tap Add or Update subs.",
                        "1. کانفیگ نییە."),
                        fontSize = 13.5.sp, lineHeight = 20.sp)
                }
            }
            items(shown, key = { it.id }) { e ->
                val (name, proto, addr) = remember(e.id, e.text, e.name) {
                    V2Store.info(e)
                }
                val sel = e.id == selectedId
                GlassPanel(Modifier.fillMaxWidth(), selected = sel,
                    selectedRed = true, onClick = { select(e) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(name, fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Ltr {
                                    Text("$proto · $addr", fontSize = 12.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme
                                            .onSurface.copy(alpha = 0.65f))
                                }
                                val tagLine = listOfNotNull(
                                    e.source.takeIf { it.isNotBlank() }
                                        ?.let { Methods.byId(it).fa },
                                    e.sub.takeIf { it.isNotBlank() }?.let {
                                        tr("اشتراک ", "Subscription ",
                                            "بەشداری ") + (subList
                                            .firstOrNull { s2 ->
                                                s2.url == it }?.name ?: "")
                                    }).joinToString(" · ")
                                if (tagLine.isNotBlank()) Text(tagLine,
                                    fontSize = 11.5.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = Color(0xFFFFB74D))
                            }
                            PingBadge(
                                if (e.pingMs < 0) null else e.pingMs,
                                testing = busy == "ping" && e.pingMs < 0)
                            if (sel) {
                                Spacer(Modifier.width(8.dp)); SelectedCheck()
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            IconBtn(if (e.saved) "★" else "☆", "saved") {
                                persist(entries.map {
                                    if (it.id == e.id)
                                        it.copy(saved = !it.saved) else it
                                })
                            }
                            var menuOpen by remember(e.id) {
                                mutableStateOf(false) }
                            Box {
                                IconBtn("⋮", "more") { menuOpen = true }
                                DropdownMenu(expanded = menuOpen,
                                    onDismissRequest = {
                                        menuOpen = false }) {
                                    DropdownMenuItem(text = {
                                        Text(tr("اشتراک‌گذاری", "Share",
                                            "هاوبەشکردن")) },
                                        onClick = { menuOpen = false
                                            shareEntry = e })
                                    DropdownMenuItem(text = {
                                        Text(tr("ویرایش", "Edit",
                                            "دەستکاری")) },
                                        onClick = { menuOpen = false
                                            editEntry = e })
                                    DropdownMenuItem(text = {
                                        Text(tr("حذف", "Delete",
                                            "سڕینەوە")) },
                                        onClick = { menuOpen = false
                                            if (V2Settings.bool("v2kurd",
                                                    "confirm_delete", true))
                                                deleteEntry = e
                                            else persist(entries.filter {
                                                it.id != e.id }) })
                                }
                            }
                        }
                    }
                }
            }
            item(key = "foot") { Spacer(Modifier.height(8.dp)) }
        }
        Spacer(Modifier.height(10.dp))
        V2Capsule(connected, connecting, selected, capsulePing,
            capsuleBusy, Color(0xFF7C4DFF),
            onPing = { capsuleTap() },
            onToggle = { capsuleToggle() })
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
fun AddConfigDialog(onClose: () -> Unit, onAddText: (String) -> Unit,
                    onAddSub: (String) -> Unit, onPickFile: () -> Unit,
                    onScanQr: () -> Unit = {}) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tr("افزودن کانفیگ", "Add config", "زیادکردنی کانفیگ")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Ltr {
                    OutlinedTextField(
                        value = text, onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth().height(110.dp),
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                            textDirection = androidx.compose.ui.text.style
                                .TextDirection.Ltr),
                        placeholder = {
                            Text("vless://… یا https://…/sub",
                                maxLines = 2)
                        },
                    )
                }
                // Stacked full-width choices: three buttons in
                // one dialog Row squeeze into a thin vertical
                // button (Akam's screenshot bug).
                OutlinedButton(onClick = {
                    val cm = ctx.getSystemService(
                        Context.CLIPBOARD_SERVICE) as ClipboardManager
                    text = cm.primaryClip?.getItemAt(0)?.text
                        ?.toString() ?: ""
                }, modifier = Modifier.fillMaxWidth()
                    .height(50.dp)) {
                    Text(tr("چسباندن از کلیپ‌بورد",
                        "Paste from clipboard", "لکاندن لە کلیپبۆرد"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(onClick = onPickFile,
                    modifier = Modifier.fillMaxWidth()
                        .height(50.dp)) {
                    Text(tr("انتخاب فایل", "Choose file",
                        "هەڵبژاردنی فایل"), maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(onClick = onScanQr,
                    modifier = Modifier.fillMaxWidth()
                        .height(50.dp)) {
                    Text(tr("اسکن QR از گالری",
                        "Scan QR from gallery", "سکانى QR لە گالێری"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                Text(when (V2Store.classifyInput(text)) {
                    "sub" -> tr("تشخیص: لینک اشتراک است؛ خودش اشتراک تازه می‌سازد (sub1، sub2…).",
                        "Detected: subscription link.", "بەستەری بەشدارییە.")
                    "config" -> tr("تشخیص: کانفیگ است.",
                        "Detected: config.", "کۆنفیگە.")
                    else -> tr("کانفیگ یا لینک اشتراک را بچسبان؛ خودش تشخیص می‌دهد.",
                        "Paste a config or subscription link; auto-detected.",
                        "کۆنفیگ یان بەستەر بچەسپێنە.")
                }, fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.65f))
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onAddText(text) },
                    enabled = text.isNotBlank()) {
                    Text(tr("افزودن", "Add", "زیادکردن"))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onClose) {
                Text(tr("بستن", "Close", "داخستن"))
            }
        },
    )
}

@Composable
fun EditConfigDialog(e: V2Entry, onClose: () -> Unit,
                     onSave: (String, String) -> Unit) {
    var name by remember(e.id) { mutableStateOf(e.name) }
    var text by remember(e.id) { mutableStateOf(e.text) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tr("ویرایش کانفیگ", "Edit config", "دەستکاری کانفیگ")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it },
                    Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(tr("اسم", "Name", "ناو")) })
                Ltr {
                    OutlinedTextField(
                        value = text, onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth().height(130.dp),
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                            textDirection = androidx.compose.ui.text.style
                                .TextDirection.Ltr),
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(name.trim(), text.trim()) },
                enabled = text.isNotBlank()) {
                Text(tr("ذخیره", "Save", "پاشەکەوت"))
            }
        },
        dismissButton = {
            TextButton(onClick = onClose) {
                Text(tr("بستن", "Close", "داخستن"))
            }
        },
    )
}

/** v2kurd settings: only switches that really change engine behaviour. */
@Composable
fun V2SettingsDialog(onClose: () -> Unit) {
    val engine = prefStr("engine_v2kurd", "")
    val sniffing = prefBool("sniffing", true)
    val smartIran = prefBool("smart_iran", false)
    val lan = prefBool("lan_share", false)
    val sortAfter = prefBool("v2kurd_sort_after_ping", true)
    val deleteAfter = prefBool("v2kurd_delete_invalid_after_ping", false)
    val logLevel = prefStr("log_level", "warning")
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tr("تنظیمات v2kurd", "v2kurd settings",
            "ڕێکخستنی v2kurd")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(tr("موتور", "Engine", "مۆتۆر"),
                    fontWeight = FontWeight.SemiBold)
                ChoiceChips(
                    listOf("" to L("auto"), "xray" to "Xray",
                        "singbox" to "sing-box"),
                    engine,
                ) { Prefs.setStr("engine_v2kurd", it) }
                SettingSwitch(tr("تشخیص دامنه (Sniffing)", "Sniffing",
                    "Sniffing"), sniffing) { Prefs.setBool("sniffing", it) }
                SettingSwitch(tr("سایت‌های ایرانی مستقیم",
                    "Iranian sites direct", "ماڵپەڕە ئێرانییەکان ڕاستەوخۆ"),
                    smartIran) { Prefs.setBool("smart_iran", it) }
                SettingSwitch(tr("اشتراک پروکسی در شبکهٔ محلی",
                    "Share proxy on LAN", "هاوبەشکردن لە LAN"), lan) {
                    Prefs.setBool("lan_share", it)
                }
                SettingSwitch(tr("مرتب‌سازی خودکار بعد از پینگ",
                    "Auto-sort after ping", "ڕیزکردن دوای پینگ"),
                    sortAfter) {
                    Prefs.setBool("v2kurd_sort_after_ping", it)
                }
                SettingSwitch(tr("حذف خودکار بی‌پینگ‌ها بعد از پینگ",
                    "Auto-delete invalid after ping", "سڕینەوەی خۆکار"),
                    deleteAfter) {
                    Prefs.setBool("v2kurd_delete_invalid_after_ping", it)
                }
                Text(tr("سطح گزارش", "Log level", "ئاستی ڕاپۆرت"),
                    fontWeight = FontWeight.SemiBold)
                ChoiceChips(
                    listOf("warning" to "warning", "info" to "info",
                        "debug" to "debug", "error" to "error"),
                    logLevel,
                ) { Prefs.setStr("log_level", it) }
            }
        },
        confirmButton = {
            Button(onClick = onClose) {
                Text(tr("تمام", "Done", "تەواو"))
            }
        },
    )
}

@Composable
fun SettingSwitch(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 14.5.sp)
        Switch(on, onChange)
    }
}

// ---------------------------------------------------------------------------
// Free configs + Telegram proxy feeds (v6.3.0, new special designs)
// Sources checked live 2026-12-24: 0xRadikal top100 lists, retested and
// republished roughly every 15 minutes; free entries passed a real
// proxied request in all test runs, telegram entries relayed a real
// request to a Telegram DC. Update brings the newest 30; saved entries
// are never removed by an update, unsaved ones are replaced.
// ---------------------------------------------------------------------------

object FeedStore {
    fun load(key: String): MutableList<V2Entry> {
        val raw = Prefs.str(key, "")
        val out = mutableListOf<V2Entry>()
        if (raw.isNotBlank()) try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out += V2Entry(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    name = o.optString("name", ""),
                    text = o.optString("text", ""),
                    pingMs = o.optLong("ping", -1),
                    saved = o.optBoolean("saved", false),
                    addedAt = o.optLong("addedAt", 0),
                )
            }
        } catch (_: Throwable) { }
        return out
    }

    fun save(key: String, list: List<V2Entry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(JSONObject()
                .put("id", e.id).put("name", e.name).put("text", e.text)
                .put("ping", e.pingMs).put("saved", e.saved)
                .put("addedAt", e.addedAt))
        }
        Prefs.setStr(key, arr.toString())
    }

    /** Merge a fresh top-30: saved entries survive, unsaved replaced. */
    fun mergeFresh(current: List<V2Entry>, fresh: List<String>): List<V2Entry> {
        val savedByText = current.filter { it.saved }
            .associateBy { it.text }
        val out = mutableListOf<V2Entry>()
        for (t in fresh) {
            val old = savedByText[t]
            out += old ?: V2Entry(UUID.randomUUID().toString(), "", t)
        }
        for (e in current) {
            if (e.saved && out.none { it.text == e.text }) out += e
        }
        return out
    }
}

const val FREE_FEED =
    "https://raw.githubusercontent.com/patterniha/Free-Configs/main/configs.txt"
const val FREE_FEED_MIRROR =
    "https://cdn.jsdelivr.net/gh/patterniha/Free-Configs@main/configs.txt"
// 0xRadikal verified list (checked 2026-12-31): rebuilt
// ~15min, 3 real-traffic rounds, Iran-reachable first.
// Unknown operators still: warning stays in the panel.
const val FREE_FEED_RADIKAL =
    "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/top100.txt"
const val FREE_FEED_RADIKAL_MIRROR =
    "https://cdn.jsdelivr.net/gh/0xRadikal/Free-v2ray-Configs@main/top100.txt"
const val FREE_FEED_DERAFSH =
    "https://cdn.jsdelivr.net/gh/Mehinator/Derafsh@main/derafsh_servers.txt"
const val FREE_FEED_DERAFSH_MIRROR =
    "https://raw.githubusercontent.com/Mehinator/Derafsh/main/derafsh_servers.txt"
const val FREE_FEED_FALLBACK =
    "https://raw.githubusercontent.com/Alirewa/V2ray-Configs/main/sub1.txt"
const val TG_FEED =
    "https://raw.githubusercontent.com/0xRadikal/Free-Telegram-Proxy/main/top100.txt"
const val TG_FEED_MIRROR =
    "https://cdn.jsdelivr.net/gh/0xRadikal/Free-Telegram-Proxy@main/top100.txt"
const val FREE_FEED_FALLBACK_MIRROR =
    "https://cdn.jsdelivr.net/gh/Alirewa/V2ray-Configs@main/sub1.txt"
const val TG_FEED_RAW2 =
    "https://cdn.jsdelivr.net/gh/0xRadikal/Free-Telegram-Proxy@main/top100.txt"

suspend fun fetchFeed(urls: List<String>): String? {
    for (u in urls) V2Store.fetchText(u)?.let { return it }
    return null
}

fun feedTimeText(prefKey: String): String {
    val t = Prefs.long(prefKey, 0L)
    if (t <= 0) return tr("هنوز آپدیت نشده", "Not updated yet",
        "هێشتا نوێ نەکراوەتەوە")
    val mins = (System.currentTimeMillis() - t) / 60_000
    return when {
        mins < 1 -> tr("همین الان آپدیت شد", "Just updated", "ئێستا نوێکرایەوە")
        mins < 60 -> tr("$mins دقیقه پیش آپدیت شد",
            "Updated $mins min ago", "$mins خولەک پێش نوێکرایەوە")
        else -> tr("${mins / 60} ساعت پیش آپدیت شد",
            "Updated ${mins / 60} h ago", "${mins / 60} کاتژمێر پێش")
    }
}

/** Free configs: v2kurd-like list, cloud/free accent, own header. */
@Composable
fun FreeConfigsScreen(back: () -> Unit) {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    // App-level state (SectionTasks): jobs on AppScope survive
    // leaving this section; result shows on return.
    val entries by remember { SectionTasks.freeFlow() }.collectAsState()
    val busyMap by SectionTasks.busy.collectAsState()
    val busy = busyMap["free"]?.isNotEmpty() == true
    var page by remember { mutableStateOf("") }
    val selectedId = prefStr("free_selected_id", "")
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val connected = active == "free" && state == ConnState.CONNECTED
    val connecting = active == "free" && state == ConnState.CONNECTING

    fun persist(list: List<V2Entry>) {
        FeedStore.save("free_configs_list", list)
        SectionTasks.setFree(list.toList())
        val selNow = Prefs.str("free_selected_id", "")
        if (selNow.isNotBlank() && list.none { it.id == selNow }) {
            Prefs.setStr("free_selected_id", "")
            Prefs.setStr("config_free_selected", "")
        }
    }
    fun select(e: V2Entry) {
        Prefs.setStr("free_selected_id", e.id)
        Prefs.setStr("config_free_selected", e.text)
        Prefs.setSelectedMethod("free")
    }
    fun update() {
        // Manual only: update runs ONLY when user taps update.
        SectionTasks.tryJob("free", "update",
            "آپدیت کانفیگ رایگان در پس‌زمینه ادامه دارد") {
            val bodies = listOf(
                listOf(FREE_FEED_RADIKAL, FREE_FEED_RADIKAL_MIRROR),
                listOf(FREE_FEED, FREE_FEED_MIRROR),
                listOf(FREE_FEED_DERAFSH, FREE_FEED_DERAFSH_MIRROR),
                listOf(FREE_FEED_FALLBACK, FREE_FEED_FALLBACK_MIRROR),
            ).mapNotNull { fetchFeed(it) }
            val body = bodies.joinToString("\n").ifBlank { null }
            if (body == null) {
                toast(appCtx, tr("آپدیت نشد؛ اینترنت را بررسی کن",
                    "Update failed; check connection", "نوێنەکرایەوە"))
                return@tryJob
            }
            val candidates = V2Store.extract(body).distinct().take(300)
            if (candidates.isEmpty()) {
                toast(appCtx, tr("منبع خالی بود", "Source was empty",
                    "سەرچاوەکە بەتاڵ بوو"))
                return@tryJob
            }
            toast(appCtx, tr("تست واقعی ${candidates.size} کانفیگ…",
                "Real-testing ${candidates.size} configs…",
                "تاقیکردنەوە…"))
            val delays = com.kurd.vpn.core.RealDelay.testAll(
                appCtx, candidates, scope = "free")
            val proven = candidates
                .map { it to (delays[it] ?: 0L) }
                .filter { it.second > 0 }
                .sortedBy { it.second }.take(100)
            if (proven.isEmpty()) {
                toast(appCtx, tr(
                    "هیچ کانفیگی ترافیک واقعی نداد؛ چیزی اضافه نشد",
                    "None carried real traffic; nothing added",
                    "هیچیان کاری نەکرد"))
                return@tryJob
            }
            val pingByText = proven.toMap()
            val merged = FeedStore.mergeFresh(
                SectionTasks.freeFlow().value, proven.map { it.first })
                .map { e ->
                    val named = if (e.name.isBlank())
                        e.copy(name = V2Store.info(e).first) else e
                    val ms = pingByText[e.text]
                    if (ms != null) named.copy(pingMs = ms, saved = true)
                    else named
                }
            persist(merged)
            Prefs.setLong("free_feed_updated_at", System.currentTimeMillis())
            toast(appCtx, tr("${proven.size} کانفیگ سالم ذخیره شد",
                "${proven.size} working configs saved",
                "${proven.size} کۆنفیگی ساغ پاشەکەوت کرا"))
        }
    }
    fun pingAll() {
        SectionTasks.tryJob("free", "ping",
            "پینگ کانفیگ رایگان در پس‌زمینه ادامه دارد") {
            val list = SectionTasks.freeFlow().value
                .map { it.copy(pingMs = -1) }
            persist(list)
            V2Store.pingAll(appCtx, list, scope = "free")
            val byId = list.associate { it.id to it.pingMs }
            var out = SectionTasks.freeFlow().value.map { e ->
                byId[e.id]?.let { e.copy(pingMs = it) } ?: e
            }
            if (V2Settings.bool("free", "delete_invalid_after_ping", false))
                out = out.filter { it.pingMs > 0 || it.saved }
            if (V2Settings.bool("free", "sort_after_ping", true))
                out = out.sortedBy {
                    if (it.pingMs > 0) it.pingMs else Long.MAX_VALUE
                }
            persist(out)
        }
    }

    // v6.8.7: QR from gallery + file picker (added as saved).
    fun addOwn(texts: List<String>): Int {
        val cur = SectionTasks.freeFlow().value.toMutableList()
        var added = 0
        for (t in texts) {
            if (cur.any { it.text == t }) continue
            val e = V2Entry(UUID.randomUUID().toString(), "", t,
                saved = true)
            e.name = V2Store.info(e).first
            cur.add(0, e); added++
        }
        persist(cur); return added
    }
    val qrLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) AppScope.launch("افزودن کانفیگ از QR") {
            val decoded = withContext(Dispatchers.IO) {
                QrScan.decode(appCtx, uri)
            }
            if (decoded.isNullOrBlank()) toast(appCtx, tr(
                "توی این عکس QR پیدا نشد",
                "No QR code found in that image",
                "لەم وێنەیەدا QR نەدۆزرایەوە"))
            else {
                val n = addOwn(V2Store.extract(decoded))
                toast(appCtx, tr("$n کانفیگ از QR اضافه شد",
                    "$n configs added from QR", "$n کانفیگ زیاد کرا"))
            }
        }
    }
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) AppScope.launch("افزودن کانفیگ از فایل") {
            val body = withContext(Dispatchers.IO) {
                try {
                    appCtx.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.readText() ?: ""
                } catch (_: Throwable) { "" }
            }
            val n = addOwn(V2Store.extract(body))
            toast(appCtx, tr("$n کانفیگ از فایل اضافه شد",
                "$n configs added from file", "$n کانفیگ زیاد کرا"))
        }
    }

    var filterSub by remember { mutableStateOf("") }
    val capsuleState by SectionTasks.capsule.collectAsState()
    val capsulePing = capsuleState["free"]?.ping ?: ""
    val capsuleBusy = capsuleState["free"]?.busy == true
    var showLog by remember { mutableStateOf(false) }
    var shareEntry by remember { mutableStateOf<V2Entry?>(null) }

    val subList = remember(entries.size, busy) {
        V2Settings.subs("v2kurd") }
    val shown = when (filterSub) {
        "" -> entries
        "manual" -> entries.filter { it.sub.isBlank() }
        "saved" -> entries.filter { it.saved }
        else -> entries.filter { it.sub == filterSub }
    }
    val selected = entries.firstOrNull { it.id == selectedId }
    when (page) {
        "menu" -> { V2MenuScreen("free",
            tr("کانفیگ رایگان", "Free configs", "کانفیگی خۆڕایی"),
            back = { page = "" }, open = { page = it }); return }
        "subs" -> { SubsScreen("free", back = { page = "menu" }) { sub ->
            val (body, usage) = V2Store.fetchSub(sub.url, appCtx)
                ?: return@SubsScreen -1
            if (usage.isNotBlank()) {
                sub.usage = usage
                V2Settings.saveSubs("v2kurd", V2Settings.subs("v2kurd")
                    .map { if (it.id == sub.id) sub else it })
            }
            val texts = V2Store.extract(body)
            val kept = SectionTasks.freeFlow().value.filter { it.saved }
            val fresh = texts.filter { t -> kept.none { it.text == t } }
                .map { t -> V2Entry(UUID.randomUUID().toString(), "", t,
                    sub = sub.url).also { it.name = V2Store.info(it).first } }
            persist(fresh + kept); fresh.size
        }; return }
        "routing" -> { RoutingScreen("free",
            back = { page = "menu" }); return }
        "settings" -> { V2SettingsScreen("free",
            back = { page = "menu" }); return }
    }

    // Capsule: tap = re-ping selected, play = connect/disconnect.
    // Real ping on AppScope; result kept for return.
    fun capsuleTap() {
        val sel = selected
        if (sel == null) toast(ctx, tr(
            "اول یک کانفیگ انتخاب کن",
            "Pick a config first", "سەرەتا کانفیگێک هەڵبژێرە"))
        else if (SectionTasks.tryCapsule("free")) {
            AppScope.launch("پینگ واقعی کانفیگ در پس‌زمینه ادامه دارد") {
                try {
                    val ms = RealDelay.testOne(appCtx, sel.text,
                        scope = "free")
                    SectionTasks.finishCapsule("free", if (ms > 0)
                        tr("پینگ واقعی: $ms ms",
                            "Real ping: $ms ms", "پینگ: $ms ms")
                    else tr("پینگ جواب نداد",
                        "Ping failed", "پینگ وەڵامی نەدایەوە"))
                    persist(SectionTasks.freeFlow().value.map {
                        if (it.id == sel.id)
                            it.copy(pingMs = ms) else it })
                } catch (t: Throwable) {
                    SectionTasks.finishCapsule("free", tr(
                        "پینگ جواب نداد", "Ping failed",
                        "پینگ وەڵامی نەدایەوە"))
                    throw t
                }
            }
        }
    }
    fun capsuleToggle() {
        when {
            connected || connecting -> ConnectionController.stop()
            selected != null -> {
                select(selected)
                ConnectionController.start("free", Prefs.country)
            }
            else -> toast(ctx, tr("اول یک کانفیگ انتخاب کن",
                "Pick a config first", "سەرەتا کانفیگێک هەڵبژێرە"))
        }
    }
    if (showLog) V2LogDialog("free") { showLog = false }
    shareEntry?.let { e -> V2ShareDialog(e) { shareEntry = null } }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CloseButton(back)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("☁", fontSize = 22.sp, color = Color(0xFF26C6DA))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("کانفیگ رایگان", "Free configs", "کانفیگی خۆڕایی"),
                        fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                Text(feedTimeText("free_feed_updated_at") + " · " +
                    tr("منبع عمومیِ تست‌شده، هر آپدیت 100 تای سالم",
                        "Public tested source, 100 working per update",
                        "سەرچاوەی گشتی"),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground
                        .copy(alpha = 0.65f))
            }
            SmallChip(tr("لاگ", "Log", "لۆگ")) { showLog = true }
            Spacer(Modifier.width(6.dp))
            SectionHelpChip("free")
        }
        Spacer(Modifier.height(10.dp))
        GlassPanel(Modifier.fillMaxWidth()) {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TopAction("☰", tr("منو", "Menu", "مینو"),
                        modifier = Modifier.weight(1f)) {
                        page = "menu"
                    }
                    TopAction("⟳", tr("آپدیت 30 تا", "Update 30",
                        "نوێکردنەوە"), enabled = !busy,
                        modifier = Modifier.weight(1f)) { update() }
                    TopAction("⚡", tr("پینگ همه", "Ping all", "پینگ"),
                        enabled = !busy,
                        modifier = Modifier.weight(1f)) { pingAll() }
                    TopAction("⇅", tr("مرتب", "Sort", "ڕیزکردن"),
                        modifier = Modifier.weight(1f)) {
                        persist(entries.sortedBy {
                            if (it.pingMs > 0) it.pingMs else Long.MAX_VALUE
                        })
                    }
                    TopAction("★", tr("ذخیره‌شده‌ها", "Saved", "پاشەکەوتکراوەکان"),
                        modifier = Modifier.weight(1f)) {
                        toast(ctx, tr(
                            "${entries.count { it.saved }} کانفیگ ذخیره‌شده داری؛ " +
                                "با آپدیت پاک نمی‌شوند",
                            "${entries.count { it.saved }} saved; updates keep them",
                            "${entries.count { it.saved }} پاشەکەوتکراو"))
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Spacer(Modifier.height(8.dp))
        Text(tr("⚠ این کانفیگ‌ها مال صاحب ناشناس‌اند؛ برای کارهای حساس " +
            "استفاده نکن. ★ = ذخیره، با آپدیت نمی‌رود.",
            "⚠ Unknown owners; not for sensitive use. ★ = saved, survives updates.",
            "⚠ خاوەنەکانیان نەناسراون."),
            fontSize = 12.sp, color = Color(0xFFFFB74D))
        if (busy) {
            Spacer(Modifier.height(8.dp))
            Text(tr("در حال انجام…", "Working…", "لە کاردایە…"),
                fontSize = 13.sp, color = Color(0xFF26C6DA))
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (shown.isEmpty() && !busy) item(key = "empty") {
                GlassPanel(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("☁", fontSize = 44.sp, color = Color(0xFF26C6DA))
                        Text(tr("کانفیگی نیست؛ «آپدیت 30 تا» را بزن",
                            "No configs; tap Update 30",
                            "کانفیگ نییە؛ نوێکردنەوە دابگرە"),
                            fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            items(shown, key = { it.id }) { e ->
                val (name, proto, addr) = remember(e.id, e.text, e.name) {
                    V2Store.info(e)
                }
                val sel = e.id == selectedId
                GlassPanel(Modifier.fillMaxWidth(), selected = sel,
                    onClick = { select(e) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(38.dp).clip(CircleShape)
                                .background(Brush.verticalGradient(listOf(
                                    Color(0xFF26C6DA), Color(0xFF00838F)))),
                                contentAlignment = Alignment.Center) {
                                Text("☁", fontSize = 18.sp, color = Color.White)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(name, fontSize = 15.5.sp,
                                    fontWeight = FontWeight.Bold, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Ltr {
                                    Text("$proto · $addr", fontSize = 12.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme
                                            .onSurface.copy(alpha = 0.65f))
                                }
                            }
                            PingBadge(if (e.pingMs < 0) null else e.pingMs,
                                testing = busy && e.pingMs < 0)
                            if (sel) {
                                Spacer(Modifier.width(8.dp)); SelectedCheck()
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmallChip(if (e.saved)
                                tr("★ ذخیره شد", "★ Saved", "★ پاشەکەوتکرا")
                            else tr("☆ ذخیره", "☆ Save", "☆ پاشەکەوت")) {
                                persist(entries.map {
                                    if (it.id == e.id)
                                        it.copy(saved = !it.saved) else it
                                })
                            }
                            SmallChip(tr("اشتراک‌گذاری", "Share",
                                "هاوبەشکردن")) { shareEntry = e }
                            if (e.saved) SmallChip(tr("حذف", "Delete",
                                "سڕینەوە")) {
                                persist(entries.filter { it.id != e.id })
                            }
                        }
                    }
                }
            }
            item(key = "foot") { Spacer(Modifier.height(8.dp)) }
        }
        Spacer(Modifier.height(10.dp))
        V2Capsule(connected, connecting, selected, capsulePing,
            capsuleBusy, Color(0xFF00ACC1),
            onPing = { capsuleTap() },
            onToggle = { capsuleToggle() })
        Spacer(Modifier.height(14.dp))
    }
}

// ---------------------------------------------------------------------------
// Telegram proxy — own design: blue plane cards, test / open in Telegram /
// copy IP / port / secret / all specs / whole proxy link.
// ---------------------------------------------------------------------------

data class TgProxy(val server: String, val port: Int, val secret: String) {
    val link: String get() = "tg://proxy?server=$server&port=$port&secret=$secret"
    val typeFa: String get() = when {
        secret.startsWith("ee") -> "FakeTLS"
        secret.startsWith("dd") -> tr("امن (dd)", "Secure (dd)", "پارێزراو")
        else -> tr("کلاسیک", "Classic", "کلاسیک")
    }
}

fun parseTgProxy(text: String): TgProxy? {
    val t = text.trim()
    fun param(key: String): String? =
        Regex("[?&]$key=([^&\\s]+)").find(t)?.groupValues?.get(1)
            ?.let { try { URLDecoder.decode(it, "UTF-8") } catch (_: Throwable) { it } }
    val server = param("server") ?: return null
    val port = param("port")?.toIntOrNull() ?: return null
    val secret = param("secret") ?: return null
    if (server.isBlank() || secret.isBlank()) return null
    return TgProxy(server, port, secret)
}

@Composable
fun TelegramProxyScreen(back: () -> Unit) {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    // App-level state (SectionTasks): update/test jobs on
    // AppScope survive leaving this section.
    val entries by remember {
        SectionTasks.tgFlow {
            val loaded = FeedStore.load("tg_proxy_list")
            if (loaded.isEmpty()) {
                // Migrate manually added proxies as saved.
                Prefs.str("tg_proxies", "").lines().map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach {
                        loaded += V2Entry(
                            UUID.randomUUID().toString(), "", it,
                            saved = true)
                    }
                if (loaded.isNotEmpty())
                    FeedStore.save("tg_proxy_list", loaded)
            }
            loaded.toList()
        }
    }.collectAsState()
    val busyMap by SectionTasks.busy.collectAsState()
    val busyLabel = busyMap["tg"] ?: ""
    val busy = busyLabel.isNotEmpty()
    val testingId = busyLabel.takeIf {
        it.isNotEmpty() && it != "update" && it != "testall" } ?: ""
    var showAdd by remember { mutableStateOf(false) }
    var addText by remember { mutableStateOf("") }
    var showSecretId by remember { mutableStateOf("") }
    // v6.8.7: QR from gallery + file picker for proxy links.
    val qrLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) AppScope.launch("خواندن QR پروکسی") {
            val decoded = withContext(Dispatchers.IO) {
                QrScan.decode(appCtx, uri)
            }
            if (decoded.isNullOrBlank()) toast(appCtx, tr(
                "توی این عکس QR پیدا نشد",
                "No QR code found in that image",
                "لەم وێنەیەدا QR نەدۆزرایەوە"))
            else { addText = decoded; showAdd = true }
        }
    }
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) AppScope.launch("خواندن فایل پروکسی") {
            val body = withContext(Dispatchers.IO) {
                try {
                    appCtx.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.readText() ?: ""
                } catch (_: Throwable) { "" }
            }
            val found = Regex("tg://proxy\\?\\S+|https://t\\.me/proxy\\?\\S+")
                .find(body)?.value
            if (found == null) toast(appCtx, tr(
                "توی این فایل لینک پروکسی پیدا نشد",
                "No proxy link in that file",
                "لەم فایلەدا بەستەری پرۆکسی نییە"))
            else { addText = found; showAdd = true }
        }
    }

    fun persist(list: List<V2Entry>) {
        FeedStore.save("tg_proxy_list", list)
        SectionTasks.setTg(list.toList())
    }
    fun update() {
        // Manual only: update runs ONLY when user taps update.
        SectionTasks.tryJob("tg", "update",
            "آپدیت پروکسی تلگرام در پس‌زمینه ادامه دارد") {
            val bodies = listOf(
                listOf(TG_FEED, TG_FEED_MIRROR),
            ).mapNotNull { fetchFeed(it) }
            val body = bodies.joinToString("\n").ifBlank { null }
            if (body == null) {
                toast(appCtx, tr("آپدیت نشد؛ اینترنت را بررسی کن",
                    "Update failed; check connection", "نوێنەکرایەوە"))
                return@tryJob
            }
            val candidates = body.lineSequence().map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { parseTgProxy(it) }
                .distinctBy { it.link }.take(300).toList()
            if (candidates.isEmpty()) {
                toast(appCtx, tr("منبع خالی بود", "Source was empty",
                    "سەرچاوەکە بەتاڵ بوو"))
                return@tryJob
            }
            val proven = mutableListOf<Pair<TgProxy, Long>>()
            for (chunk in candidates.chunked(20)) {
                val results = coroutineScope {
                    chunk.map { proxy ->
                        async(Dispatchers.IO) {
                            proxy to V2Store.tcpPing(proxy.server, proxy.port)
                        }
                    }.map { it.await() }
                }
                proven += results.filter { it.second > 0 }
                if (proven.size >= 100) break
            }
            val best = proven.sortedBy { it.second }.take(100)
            if (best.isEmpty()) {
                toast(appCtx, tr(
                    "هیچ پروکسی جواب نداد؛ چیزی اضافه نشد",
                    "No proxy answered; nothing added",
                    "هیچیان وەڵامی نەدایەوە"))
                return@tryJob
            }
            val pingByLink = best.associate { it.first.link to it.second }
            val merged = FeedStore.mergeFresh(
                SectionTasks.tgFlow { emptyList() }.value,
                best.map { it.first.link })
                .map { e ->
                    val ms = pingByLink[e.text]
                    if (ms != null) e.copy(pingMs = ms, saved = true) else e
                }
            persist(merged)
            Prefs.setLong("tg_feed_updated_at", System.currentTimeMillis())
            toast(appCtx, tr("${best.size} پروکسی سالم ذخیره شد",
                "${best.size} working proxies saved",
                "${best.size} پرۆکسی ساغ پاشەکەوت کرا"))
        }
    }
    fun openInTelegram(p: TgProxy) {
        val intents = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse(p.link)),
            Intent(Intent.ACTION_VIEW, Uri.parse(
                "https://t.me/proxy?server=${p.server}&port=${p.port}" +
                    "&secret=${p.secret}")),
        )
        for (i in intents) {
            try { ctx.startActivity(i); return } catch (_: Throwable) { }
        }
        toast(ctx, tr("تلگرام پیدا نشد؛ لینک را کپی کن",
            "Telegram not found; copy the link", "تێلێگرام نەدۆزرایەوە"))
    }


    if (showAdd) AlertDialog(
        onDismissRequest = { showAdd = false },
        title = { Text(tr("افزودن پروکسی", "Add proxy", "زیادکردنی پرۆکسی")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Ltr {
                OutlinedTextField(
                    value = addText, onValueChange = { addText = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("tg://proxy?server=…&port=…&secret=…",
                        maxLines = 2) },
                )
            }
            // Stacked full-width choices, never a squeezed Row.
            OutlinedButton(onClick = {
                val cm = ctx.getSystemService(
                    Context.CLIPBOARD_SERVICE) as ClipboardManager
                addText = cm.primaryClip?.getItemAt(0)?.text
                    ?.toString()?.trim() ?: ""
            }, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text(tr("چسباندن از کلیپ‌بورد",
                    "Paste from clipboard", "لکاندن لە کلیپبۆرد"),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(onClick = {
                qrLauncher.launch(arrayOf("image/*"))
            }, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text(tr("اسکن QR از گالری",
                    "Scan QR from gallery", "سکانى QR لە گالێری"),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(onClick = {
                fileLauncher.launch(arrayOf("*/*"))
            }, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text(tr("انتخاب فایل", "Choose file",
                    "هەڵبژاردنی فایل"), maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            }
        },
        confirmButton = {
            Button(onClick = {
                val p = parseTgProxy(addText)
                if (p == null) toast(ctx, tr("لینک پروکسی درست نیست",
                    "Invalid proxy link", "بەستەرەکە دروست نییە"))
                else {
                    persist(listOf(V2Entry(UUID.randomUUID().toString(), "",
                        p.link, saved = true)) + entries)
                    showAdd = false; addText = ""
                }
            }) { Text(tr("افزودن", "Add", "زیادکردن")) }
        },
        dismissButton = {
            TextButton(onClick = { showAdd = false }) {
                Text(tr("بستن", "Close", "داخستن"))
            }
        },
    )

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CloseButton(back)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(34.dp).clip(CircleShape)
                        .background(Brush.verticalGradient(listOf(
                            Color(0xFF37AEE2), Color(0xFF1E96C8)))),
                        contentAlignment = Alignment.Center) {
                        Text("✈", fontSize = 18.sp, color = Color.White)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(tr("پروکسی تلگرام", "Telegram proxy",
                        "پرۆکسی تێلێگرام"),
                        fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                Text(feedTimeText("tg_feed_updated_at") + " · " +
                    tr("منبع عمومیِ تست‌شده، هر آپدیت 100 تای سالم",
                        "Public tested source, 100 working per update",
                        "سەرچاوەی گشتی"),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground
                        .copy(alpha = 0.65f))
            }
            SectionHelpChip("telegram")
        }
        Spacer(Modifier.height(10.dp))
        GlassPanel(Modifier.fillMaxWidth()) {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TopAction("⟳", tr("آپدیت 30 تا", "Update 30",
                        "نوێکردنەوە"), enabled = !busy) { update() }
                    TopAction("⚡", tr("تست همه", "Test all", "تاقیکردنەوە"),
                        enabled = !busy) {
                        SectionTasks.tryJob("tg", "testall",
                            "تست پروکسی‌ها در پس‌زمینه ادامه دارد") {
                                val list = SectionTasks.tgFlow { emptyList() }
                                    .value.map { it.copy(pingMs = -1) }
                                persist(list)
                                val sem = Semaphore(4)
                                coroutineScope {
                                    list.map { e ->
                                        async(Dispatchers.IO) {
                                            sem.withPermit {
                                                val p = parseTgProxy(e.text)
                                                e.pingMs = if (p == null) 0L
                                                    else V2Store.tcpPing(
                                                        p.server, p.port)
                                            }
                                        }
                                    }.awaitAll()
                                }
                                val byId = list.associate {
                                    it.id to it.pingMs }
                                persist(SectionTasks.tgFlow { emptyList() }
                                    .value.map { e ->
                                        byId[e.id]?.let {
                                            e.copy(pingMs = it) } ?: e
                                    }.sortedBy {
                                        if (it.pingMs > 0) it.pingMs
                                        else Long.MAX_VALUE
                                    })
                        }
                    }
                    TopAction("⇅", tr("مرتب", "Sort", "ڕیزکردن")) {
                        if (entries.none { it.pingMs > 0 }) toast(ctx, tr(
                            "اول پینگ بزن؛ هنوز پینگی نیست که مرتب شود.",
                            "Ping first; nothing to sort yet.",
                            "سەرەتا پینگ بکە."))
                        else persist(entries.sortedBy {
                            if (it.pingMs > 0) it.pingMs else Long.MAX_VALUE
                        })
                    }
                    TopAction("＋", tr("افزودن دستی", "Add manual",
                        "زیادکردن")) { showAdd = true }
                    TopAction("★", tr("ذخیره‌شده‌ها", "Saved",
                        "پاشەکەوتکراوەکان")) {
                        toast(ctx, tr(
                            "${entries.count { it.saved }} پروکسی ذخیره‌شده داری؛ " +
                                "با آپدیت پاک نمی‌شوند",
                            "${entries.count { it.saved }} saved; updates keep them",
                            "${entries.count { it.saved }} پاشەکەوتکراو"))
                    }
                }
            }
        }
        if (busy) {
            Spacer(Modifier.height(8.dp))
            Text(tr("در حال انجام…", "Working…", "لە کاردایە…"),
                fontSize = 13.sp, color = Color(0xFF37AEE2))
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (entries.isEmpty() && !busy) item(key = "empty") {
                GlassPanel(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("✈", fontSize = 44.sp, color = Color(0xFF37AEE2))
                        Text(tr("پروکسی‌ای نیست؛ «آپدیت 30 تا» را بزن",
                            "No proxies; tap Update 30",
                            "پرۆکسی نییە؛ نوێکردنەوە دابگرە"),
                            fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            items(entries, key = { it.id }) { e ->
                val p = remember(e.id, e.text) { parseTgProxy(e.text) }
                GlassPanel(Modifier.fillMaxWidth()) {
                    if (p == null) {
                        Text(e.text, fontSize = 13.sp, maxLines = 2)
                    } else Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(44.dp).clip(CircleShape)
                                .background(Brush.verticalGradient(listOf(
                                    Color(0xFF37AEE2), Color(0xFF1E96C8)))),
                                contentAlignment = Alignment.Center) {
                                Text("✈", fontSize = 22.sp, color = Color.White)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Ltr {
                                    Text(p.server, fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                }
                                Text(tr("پورت ${p.port} · ${p.typeFa}",
                                    "Port ${p.port} · ${p.typeFa}",
                                    "پۆرت ${p.port}"),
                                    fontSize = 12.5.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                        .copy(alpha = 0.65f))
                            }
                            PingBadge(if (e.pingMs < 0) null else e.pingMs,
                                testing = testingId == e.id ||
                                    (busy && e.pingMs < 0))
                        }
                        Ltr {
                            Text(
                                if (showSecretId == e.id) p.secret
                                else "••••••••" + p.secret.takeLast(4),
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurface
                                    .copy(alpha = 0.6f),
                                modifier = Modifier.clickable {
                                    showSecretId =
                                        if (showSecretId == e.id) "" else e.id
                                },
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                Modifier.weight(1.4f)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Brush.horizontalGradient(
                                        listOf(Color(0xFF37AEE2),
                                            Color(0xFF1E96C8))))
                                    .clickable { openInTelegram(p) }
                                    .padding(vertical = 11.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(tr("✈ انتقال به تلگرام",
                                    "✈ Open in Telegram", "✈ بردن بۆ تێلێگرام"),
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White)
                            }
                            Box(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(999.dp))
                                    .border(1.dp, Color(0xFF37AEE2),
                                        RoundedCornerShape(999.dp))
                                    .clickable {
                                        SectionTasks.tryJob("tg", e.id,
                                            "تست پروکسی در پس‌زمینه ادامه دارد") {
                                            val ms = V2Store.tcpPing(
                                                p.server, p.port)
                                            persist(SectionTasks
                                                .tgFlow { emptyList() }
                                                .value.map {
                                                    if (it.id == e.id)
                                                        it.copy(pingMs = ms)
                                                    else it
                                                })
                                        }
                                    }
                                    .padding(vertical = 11.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(tr("⚡ تست", "⚡ Test", "⚡ تاقیکردنەوە"),
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF37AEE2))
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmallChip(if (e.saved)
                                tr("★ ذخیره شد", "★ Saved", "★ پاشەکەوتکرا")
                            else tr("☆ ذخیره", "☆ Save", "☆ پاشەکەوت")) {
                                persist(entries.map {
                                    if (it.id == e.id)
                                        it.copy(saved = !it.saved) else it
                                })
                            }
                            SmallChip(tr("کپی آی‌پی", "Copy IP", "کۆپی IP")) {
                                copyText(ctx, "server", p.server)
                            }
                            SmallChip(tr("کپی پورت", "Copy port",
                                "کۆپی پۆرت")) {
                                copyText(ctx, "port", p.port.toString())
                            }
                            SmallChip(tr("کپی رمز", "Copy secret",
                                "کۆپی نهێنی")) {
                                copyText(ctx, "secret", p.secret)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmallChip(tr("کپی همهٔ مشخصات", "Copy all specs",
                                "کۆپی هەموو")) {
                                copyText(ctx, "proxy",
                                    "server: ${p.server}\nport: ${p.port}\n" +
                                        "secret: ${p.secret}\nlink: ${p.link}")
                            }
                            SmallChip(tr("کپی کل پروکسی", "Copy whole proxy",
                                "کۆپی پرۆکسی")) {
                                copyText(ctx, "proxy", p.link)
                            }
                            SmallChip(tr("اشتراک‌گذاری", "Share",
                                "هاوبەشکردن")) { shareText(ctx, p.link) }
                            if (e.saved) SmallChip(tr("حذف", "Delete",
                                "سڕینەوە")) {
                                persist(entries.filter { it.id != e.id })
                            }
                        }
                    }
                }
            }
            item(key = "foot") { Spacer(Modifier.height(10.dp)) }
        }
    }
}


/** v6.13.56: v2kurd protocol log (akma: v2kurd had no log).
 *  Numbered, secret-redacted by LogStore, auto-clears on app exit. */
@Composable
fun V2LogPanel(method: String = "v2kurd", startOpen: Boolean = false) {
    val ctx = LocalContext.current
    var open by remember(method, startOpen) { mutableStateOf(startOpen) }
    val lines by com.kurd.vpn.core.LogStore.flow.collectAsState()
    val mine = lines.filter { it.method == method }.takeLast(40)
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("لاگ پروتکل", "Protocol log",
                    "لۆگی پرۆتۆکۆڵ"), Modifier.weight(1f),
                    fontWeight = FontWeight.Bold, fontSize = 14.sp)
                TextButton(onClick = { open = !open }) {
                    Text(if (open) tr("بستن", "Close", "داخستن")
                        else tr("باز کن", "Open", "بکەرەوە"),
                        fontSize = 13.sp)
                }
                if (open) TextButton(onClick = {
                    copyText(ctx, "log",
                        com.kurd.vpn.core.LogStore.dump(method = method))
                }) { Text(tr("کپی", "Copy", "کۆپی"), fontSize = 13.sp) }
            }
            if (open) {
                if (mine.isEmpty()) Text(tr(
                    "1. هنوز لاگی نیست؛ اول وصل شو یا پینگ بگیر.\n" +
                        "2. دلیل وصل شدن یا نشدن اینجا شماره‌دار می‌آید.",
                    "No log yet; connect or ping first.",
                    "هێشتا لۆگ نییە."), fontSize = 12.5.sp,
                    lineHeight = 19.sp)
                else Column(
                    Modifier.fillMaxWidth().heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    mine.forEachIndexed { i, line ->
                        Text("${i + 1}. ${line.time} ${line.text}",
                            fontSize = 11.5.sp, lineHeight = 17.sp,
                            color = if (line.level == "error")
                                Color(0xFFFF8A80)
                            else Color.White.copy(alpha = 0.88f))
                    }
                }
            }
        }
    }
}

/**
 * v6.13.44 (akma items 4+5): free Outline keys + free Amnezia
 * inside their own protocol pages. Outline: fetch -> real
 * traffic test -> only proven keys imported. Amnezia: no
 * public free AWG server exists, so free = auto WARP-AWG
 * .conf variants saved inside AmneziaWG; the real traffic
 * test is at connect time, one by one (AwgEngine rotation),
 * because RealDelay cannot run a .conf. Layout/design
 * unchanged (Gemini); only text/behaviour is honest.
 */
/**
 * App-level free-keys job (v6.13.58 fix, akma: Outline fetched
 * 23 keys but navigating away cancelled the real test and no
 * config was delivered). Fetch + real-delay test run on
 * [AppScope] with state here + last status in Prefs: leaving
 * the section/app section does not cancel it, the proven
 * config is saved via onImport whenever it finishes, and
 * returning shows live progress or the final result.
 */
object FreeKeysTask {
    data class State(
        val runningKind: String = "",
        val status: Map<String, String> = emptyMap(),
    )
    private val _state = MutableStateFlow(State(status = mapOf(
        "outline" to Prefs.str("freekeys_status_outline", ""),
        "amnezia" to Prefs.str("freekeys_status_amnezia", ""),
    )))
    val state: StateFlow<State> = _state.asStateFlow()

    private fun setStatus(kind: String, text: String,
                          persist: Boolean = true) {
        _state.update { it.copy(status = it.status + (kind to text)) }
        if (persist) Prefs.setStr("freekeys_status_$kind", text)
    }

    fun start(
        ctx: Context, kind: String,
        onImport: (List<Array<Any>>) -> Int,
    ): Boolean {
        val appCtx = ctx.applicationContext
        return AppScope.tryLaunch("freekeys",
            "گرفتن و تست سرور رایگان در پس‌زمینه ادامه دارد") {
            _state.update { it.copy(runningKind = kind) }
            try {
                setStatus(kind, tr("در حال گرفتن لیست تازه…",
                    "Fetching fresh list…",
                    "لیستە نوێکە دەهێنرێت…"), persist = false)
                val keys = when (kind) {
                    "outline" -> com.kurd.vpn.core.FreeExtras.fetchOutlineKeys()
                    "wireguard" -> com.kurd.vpn.core.FreeExtras.fetchWireGuardFree()
                    "openvpn" -> com.kurd.vpn.core.FreeExtras.fetchOpenVpnFree(appCtx)
                    else -> com.kurd.vpn.core.FreeExtras.fetchAmneziaFree()
                }
                if (keys.isEmpty()) {
                    setStatus(kind, tr(
                        "لیست گرفته نشد؛ اینترنت را چک کن و دوباره بزن.",
                        "List fetch failed; check internet.",
                        "لیستەکە نەهات."))
                    return@tryLaunch
                }
                if (kind == "amnezia") {
                    // Already saved inside AmneziaWG by
                    // fetchAmneziaFree; connect tries each with
                    // a real traffic probe. No fake test here.
                    val n = onImport(keys.map {
                        arrayOf<Any>(it.link, kind, 0L, it.label)
                    })
                    setStatus(kind, tr(
                        "✅ $n کانفیگ رایگان WARP-AWG ساخته و " +
                            "داخل AmneziaWG ذخیره شد. برگرد " +
                            "خانه و K را بزن؛ هنگام اتصال " +
                            "یکی‌یکی با ترافیک واقعی تست " +
                            "می‌شوند و سالم‌ترین وصل می‌شود.",
                        "✅ $n free WARP-AWG configs saved in " +
                            "AmneziaWG. Connect from Home; each " +
                            "is traffic-tested in turn.",
                        "✅ $n کۆنفیگی خۆڕایی دروست کرا."))
                    return@tryLaunch
                }
                if (kind == "openvpn") {
                    val n = onImport(keys.map { arrayOf<Any>(it.link, kind, 0L, it.label) })
                    setStatus(kind, "✅ $n کانفیگ OpenVPN رایگان VPN Gate ذخیره شد؛ هنگام اتصال با ترافیک واقعی تست می‌شود. صاحب سرور داوطلب است؛ کار حساس نه.")
                    return@tryLaunch
                }
                setStatus(kind, tr(
                    "${keys.size} سرور آمد؛ تست واقعی ترافیک…",
                    "${keys.size} servers; real traffic test…",
                    "${keys.size} ڕاژە؛ تاقیکردنەوەی ڕاستەقینە…"),
                    persist = false)
                val proven = com.kurd.vpn.core.FreeExtras.testKeys(
                    appCtx, keys) { done, total ->
                    setStatus(kind, tr("تست واقعی: $done از $total",
                        "Real test: $done of $total",
                        "تاقیکردنەوە: $done لە $total"),
                        persist = false)
                }
                if (proven.isEmpty()) {
                    setStatus(kind, tr(
                        "هیچ‌کدام روی خط تو ترافیک نداد؛ بعداً دوباره بزن.",
                        "None carried traffic on your line.",
                        "هیچیان کاری نەکرد."))
                    return@tryLaunch
                }
                // Persist ALL proven keys (manual keys
                // survive), then deliver even if the user
                // is no longer on this screen.
                if (kind == "outline")
                    com.kurd.vpn.core.FreeExtras
                        .saveOutlineKeys(proven)
                val n = onImport(proven.map {
                    arrayOf<Any>(it.link, kind, it.delayMs,
                        (if (kind == "outline") "Outline " else "Amnezia ") +
                            it.label.ifBlank { it.country })
                })
                val best = proven.first()
                setStatus(kind, tr(
                    "✅ $n سرور سالم آمد؛ سریع‌ترین انتخاب شد " +
                        "(پینگ ${best.delayMs} ms" +
                        (if (best.country.isNotBlank())
                            " · ${best.country}" else "") +
                        "). از خانه دکمهٔ K را بزن.",
                    "✅ $n working; fastest selected. Tap connect.",
                    "✅ $n ڕاژەی ساغ هات؛ خێراترین هەڵبژێردرا."))
                com.kurd.vpn.core.LogStore.net("Outline اوتلاین رایگان: 3) $n کلید " +
                    "سالم تست و سریع‌ترین ذخیره و انتخاب شد " +
                    "(پینگ ${best.delayMs} ms).")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                setStatus(kind, tr("نشد: ", "Failed: ", "نەبوو: ") +
                    (t.message ?: t.javaClass.simpleName))
            } finally {
                _state.update { it.copy(runningKind = "") }
            }
        }
    }
}


@Composable
fun FreeKeysPanel(
    kind: String,
    onImport: (List<Array<Any>>) -> Int,
) {
    val ctx = LocalContext.current
    val taskState by FreeKeysTask.state.collectAsState()
    val busy = taskState.runningKind
    val status = taskState.status[kind] ?: ""
    var outlineTick by remember { mutableStateOf(0) }
    fun run(kind: String) {
        FreeKeysTask.start(ctx, kind, onImport)
    }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("سرور رایگان تست‌شده", "Tested free servers",
                "ڕاژەی خۆڕایی تاقیکراوە"),
                fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text(if (kind == "amnezia") tr(
                "1. سرور رایگان عمومی AmneziaWG در دنیا نیست؛ " +
                    "این پروتکل سرور شخصی می‌خواهد.\n" +
                    "2. راه رایگان واقعی اینجاست: چند کانفیگ " +
                    "خودکار WARP با مبهم‌سازی AmneziaWG ساخته " +
                    "و داخل همین پروتکل ذخیره می‌شود.\n" +
                    "3. هنگام اتصال یکی‌یکی با ترافیک واقعی تست " +
                    "می‌شوند؛ کشور بعد از اتصال واقعی نشان " +
                    "داده می‌شود. کانفیگ .conf خودت هم پایین " +
                    "قابل ثبت است.",
                "No public free AmneziaWG server exists. Free " +
                    "here = auto WARP-AWG configs saved in this " +
                    "protocol, traffic-tested at connect.",
                "ڕاژەی خۆڕایی AmneziaWG نییە؛ کۆنفیگی خۆکاری " +
                    "WARP-AWG دروست دەکرێت.")
            else tr(
                "1. سرور رایگان همین پروتکل اینجاست.\n" +
                    "2. همه با ترافیک واقعی تست می‌شوند؛ فقط سالم‌ها می‌آیند.\n" +
                    "3. صاحب این سرورها ناشناس/داوطلب است؛ برای بانک و کار حساس استفاده نکن.",
                "Tested free Outline. Unknown owners; not for sensitive use.",
                "خاوەنەکانیان نەناسراون؛ بۆ کاری هەستیار بەکاری مەهێنە."),
                fontSize = 12.5.sp, lineHeight = 19.sp,
                color = Color(0xFFFFB74D))
            Button(enabled = busy.isEmpty(),
                onClick = { run(kind) },
                modifier = Modifier.fillMaxWidth()) {
                Text(if (busy.isNotEmpty()) "…" else
                    when (kind) {
                        "outline" -> tr("گرفتن Outline رایگان", "Get free Outline", "Outline خۆڕایی")
                        "wireguard" -> tr("گرفتن WireGuard رایگان", "Get free WireGuard", "WireGuard خۆڕایی")
                        "openvpn" -> tr("گرفتن OpenVPN رایگان", "Get free OpenVPN", "OpenVPN خۆڕایی")
                        else -> tr("گرفتن Amnezia رایگان", "Get free Amnezia", "Amnezia خۆڕایی")
                    }, fontSize = 13.sp)
            }
            if (status.isNotBlank()) Text(status, fontSize = 13.sp)
            if (kind == "outline") {
                // Saved proven keys: name/country/delay only,
                // never the ss link. Tap = select.
                val keys = remember(status, busy, outlineTick) {
                    com.kurd.vpn.core.FreeExtras.outlineSavedKeys()
                }
                val selectedText = Prefs.str("config_outline", "")
                if (keys.isNotEmpty()) {
                    Text(tr("کلیدهای سالم ذخیره‌شده",
                        "Saved working keys",
                        "کلیلە ساغە پاشەکەوتکراوەکان"),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp)
                    keys.forEach { key ->
                        val sel = key.text == selectedText
                        GlassPanel(Modifier.fillMaxWidth(),
                            selected = sel, onClick = {
                                com.kurd.vpn.core.FreeExtras
                                    .selectOutlineKey(key)
                                outlineTick++
                            }) {
                            Row(verticalAlignment =
                                Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(key.name,
                                        fontWeight =
                                            FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        maxLines = 1)
                                    Text(buildString {
                                        if (key.country
                                                .isNotBlank())
                                            append(key.country)
                                        if (key.delayMs > 0) {
                                            if (isNotEmpty())
                                                append(" · ")
                                            append(
                                                "${key.delayMs} ms")
                                        }
                                        if (key.source ==
                                                "manual") {
                                            if (isNotEmpty())
                                                append(" · ")
                                            append(tr("کلید من",
                                                "my key",
                                                "کلیلی من"))
                                        }
                                    }.ifBlank { "—" },
                                        fontSize = 12.sp)
                                }
                                if (sel) Text("✅",
                                    fontSize = 15.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
