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
import androidx.compose.runtime.rememberCoroutineScope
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


/** v6.13.58 (akma): inside v2kurd / free-configs, two clear tabs.
 *  خانه = status + selected config + share section + capsule.
 *  کانفیگ‌ها = the list with full room. Default tab is the list so
 *  configs are visible at once. */
@Composable
fun V2TabRow(tab: String, onTab: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = tab == "home",
            onClick = { onTab("home") },
            modifier = Modifier.weight(1f),
            label = { Text(tr("خانه", "Home", "ماڵ")) })
        FilterChip(selected = tab == "configs",
            onClick = { onTab("configs") },
            modifier = Modifier.weight(1f),
            label = { Text(tr("کانفیگ‌ها", "Configs", "کانفیگەکان")) })
    }
}

/** Bottom capsule, same in both tabs: tap = re-ping selected
 *  config, play button = connect/disconnect. */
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
            else -> tr("از تب «کانفیگ‌ها» یکی را انتخاب کن",
                "Pick one in the Configs tab", "یەکێک هەڵبژێرە")
        },
        connected = connected, busy = connecting,
        accent = accent,
        onPing = onPing,
    ) { onToggle() }
}

/** خانه tab inside v2kurd / free-configs, like the main Home:
 *  status, selected config, traffic path when connected, the
 *  share-config section (QR lives ONLY here), connect capsule. */
@Composable
fun V2HomeTab(connected: Boolean, connecting: Boolean,
              selected: V2Entry?, accent: Color,
              capsulePing: String, capsuleBusy: Boolean,
              onPing: () -> Unit, onToggle: () -> Unit,
              modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val exitIp by VpnState.exitIp.collectAsState()
    val exitCountry by VpnState.exitCountry.collectAsState()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassPanel(Modifier.fillMaxWidth(), selected = connected,
            selectedRed = true) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(when {
                    connected -> tr("متصل است", "Connected", "پەیوەستە")
                    connecting -> tr("در حال اتصال…", "Connecting…",
                        "پەیوەست دەبێت…")
                    else -> tr("قطع است", "Disconnected", "پچڕاوە")
                }, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    color = if (connected) Color(0xFF2ECC71)
                        else Color.White)
                if (selected == null) {
                    Text(tr("1. هنوز کانفیگی انتخاب نشده.\n" +
                        "2. از تب «کانفیگ‌ها» یکی را لمس کن.\n" +
                        "3. برگرد اینجا و دکمهٔ پخش کپسول را بزن.",
                        "1. No config selected.\n2. Pick one in Configs.\n" +
                            "3. Come back and tap play.",
                        "1. کانفیگ هەڵنەبژێردراوە."),
                        fontSize = 13.sp, lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.75f))
                } else {
                    val (name, proto, addr) = V2Store.info(selected)
                    Text("1. " + tr("کانفیگ انتخاب‌شده: ", "Selected: ",
                        "هەڵبژێردراو: ") + name,
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Ltr {
                        Text("2. $proto · $addr", fontSize = 12.5.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.65f))
                    }
                    Text("3. " + tr("پینگ کانفیگ: ", "Config ping: ",
                        "پینگ: ") + when {
                            selected.pingMs > 0 -> "${selected.pingMs} ms"
                            selected.pingMs == 0L ->
                                tr("جواب نداد", "failed", "وەڵامی نەدایەوە")
                            else -> tr("تست نشده؛ روی کپسول ضربه بزن",
                                "untested; tap the capsule",
                                "تاقی نەکراوەتەوە")
                        }, fontSize = 13.sp)
                    if (connected && exitCountry.isNotBlank()) {
                        Text("4. " + tr("خروجی: ", "Exit: ", "دەرچوون: ") +
                            countryFaName(exitCountry) +
                            if (exitIp.isNotBlank()) " · $exitIp" else "",
                            fontSize = 13.sp)
                    }
                }
            }
        }
        if (connected) {
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(tr("مسیر ترافیک", "Traffic path",
                        "ڕێڕەوی ترافیک"), fontSize = 14.sp,
                        fontWeight = FontWeight.Bold)
                    Text(tr("گوشی ← VPN ← اینترنت",
                        "Phone ← VPN ← Internet",
                        "مۆبایل ← VPN ← ئینتەرنێت"),
                        fontSize = 13.sp, color = Color(0xFF2ECC71),
                        fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (selected != null) {
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr("اشتراک‌گذاری کانفیگ", "Share config",
                        "هاوبەشکردنی کانفیگ"), fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold)
                    Text(tr("1. این کانفیگ خصوصی است؛ فقط به فرد مطمئن بده.",
                        "1. Private config; share only with someone trusted.",
                        "1. ئەم کانفیگە تایبەتە."),
                        fontSize = 12.sp, color = Color(0xFFFFB74D))
                    QrShareButton { selected.text }
                    Row(horizontalArrangement =
                        Arrangement.spacedBy(8.dp)) {
                        SmallChip(tr("کپی کانفیگ", "Copy config",
                            "کۆپی کانفیگ")) {
                            copyText(ctx, "config", selected.text) }
                        SmallChip(tr("اشتراک‌گذاری متنی", "Share as text",
                            "هاوبەشکردن")) {
                            shareText(ctx, selected.text) }
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        V2Capsule(connected, connecting, selected, capsulePing,
            capsuleBusy, accent, onPing, onToggle)
        Spacer(Modifier.height(14.dp))
    }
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
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<V2Entry>>(V2Store.load()) }
    var busy by remember { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }
    var filterSub by remember { mutableStateOf("") } // ""=all "manual" "saved" or sub url
    var capsulePing by remember { mutableStateOf("") }
    var capsuleBusy by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf("configs") }
    var showLog by remember { mutableStateOf(false) }
    var editEntry by remember { mutableStateOf<V2Entry?>(null) }
    var deleteEntry by remember { mutableStateOf<V2Entry?>(null) }
    val selectedId = prefStr("v2kurd_selected_id", "")
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val connected = active == "v2kurd" && state == ConnState.CONNECTED
    val connecting = active == "v2kurd" && state == ConnState.CONNECTING

    fun persist(list: List<V2Entry>) {
        V2Store.save(list); entries = list.toList()
        if (selectedId.isNotBlank() && list.none { it.id == selectedId }) {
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
        val cur = entries.toMutableList()
        var added = 0
        for (t in texts) {
            if (cur.any { it.text == t }) continue
            val e = V2Entry(UUID.randomUUID().toString(), "", t, sub = sub)
            e.name = V2Store.info(e).first
            cur.add(0, e); added++
        }
        persist(cur)
        val warn = texts.firstNotNullOfOrNull {
            com.kurd.vpn.core.ConfigGuard.warnText(it)
                .takeIf { w -> w.isNotBlank() } }
        if (warn != null) toast(ctx, warn)
        return added
    }
    fun pingAll() {
        if (busy.isNotEmpty()) return
        busy = "ping"
        scope.launch {
            val list = entries.toMutableList()
            list.forEach { it.pingMs = -1 }
            persist(list)
            V2Store.pingAll(ctx, list)
            var out = list.toList()
            if (V2Settings.bool("v2kurd", "delete_invalid_after_ping", false))
                out = out.filter { it.pingMs > 0 || it.saved }
            if (V2Settings.bool("v2kurd", "sort_after_ping", true))
                out = out.sortedBy {
                    if (it.pingMs > 0) it.pingMs else Long.MAX_VALUE
                }
            persist(out); busy = ""
            toast(ctx, tr("پینگ تمام شد", "Ping finished", "پینگ تەواو بوو"))
        }
    }
    fun updateSubs() {
        if (busy.isNotEmpty()) return
        val subs = V2Settings.subs("v2kurd").filter { it.enabled }
        if (subs.isEmpty()) {
            toast(ctx, tr("اول از «اشتراک‌ها» یک اشتراک اضافه کن",
                "Add a subscription first in Subscriptions",
                "سەرەتا بەشدارییەک زیاد بکە"))
            return
        }
        busy = "subs"
        scope.launch {
            var added = 0
            var failed = 0
            var current = entries
            for (sub in subs) {
                val fetchedSub = V2Store.fetchSub(sub.url, ctx)
                if (fetchedSub == null) { failed++; continue }
                val (body, usage) = fetchedSub
                if (usage.isNotBlank()) sub.usage = usage
                val texts = V2Store.extract(body)
                if (texts.isEmpty()) continue
                val kept = current.filter { it.sub != sub.url || it.saved }
                val oldByText = current.associateBy { it.text }
                val fresh = texts.filter { t -> kept.none { it.text == t } }
                    .map { t -> oldByText[t]?.copy(sub = sub.url)
                        ?: V2Entry(UUID.randomUUID().toString(), "", t,
                            sub = sub.url).also {
                            it.name = V2Store.info(it).first } }
                current = fresh + kept
                added += fresh.size
                sub.updatedAt = System.currentTimeMillis()
                V2Settings.saveSubs("v2kurd", V2Settings.subs("v2kurd")
                    .map { if (it.id == sub.id) sub else it })
            }
            persist(current)
            busy = ""
            toast(ctx, tr(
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
        busy = "subs"
        com.kurd.vpn.core.TaskFg.acquire(ctx,
            "دانلود اشتراک در پس‌زمینه ادامه دارد")
        scope.launch {
            try {
                val fetched = V2Store.fetchSub(url, ctx)
                val body = fetched?.first
                if (fetched != null && fetched.second.isNotBlank()) {
                    val all = V2Settings.subs("v2kurd")
                    all.firstOrNull { it.url == url }?.let {
                        it.usage = fetched.second
                        it.updatedAt = System.currentTimeMillis()
                        V2Settings.saveSubs("v2kurd", all)
                    }
                }
                if (body == null) toast(ctx, tr(
                    "اشتراک $subName دانلود نشد؛ لینک را چک کن.",
                    "Subscription $subName download failed.",
                    "بەشدارییەکە دانەگیرا."))
                else {
                    val n = addTexts(V2Store.extract(body), sub = url)
                    toast(ctx, tr(
                        "اشتراک $subName: $n کانفیگ آمد",
                        "$subName: $n configs", "$subName: $n کانفیگ"))
                }
            } finally {
                busy = ""
                com.kurd.vpn.core.TaskFg.release()
            }
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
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
        if (uri != null) scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                QrScan.decode(ctx, uri)
            }
            if (decoded.isNullOrBlank()) toast(ctx, tr(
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
            val (body, usage) = V2Store.fetchSub(sub.url, ctx)
                ?: return@SubsScreen -1
            if (usage.isNotBlank()) {
                sub.usage = usage
                V2Settings.saveSubs("v2kurd", V2Settings.subs("v2kurd")
                    .map { if (it.id == sub.id) sub else it })
            }
            val texts = V2Store.extract(body)
            val kept = entries.filter { it.sub != sub.url || it.saved }
            val oldByText = entries.associateBy { it.text }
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
    fun capsuleTap() {
        val sel = selected
        if (sel == null) toast(ctx, tr(
            "اول یک کانفیگ انتخاب کن",
            "Pick a config first", "سەرەتا کانفیگێک هەڵبژێرە"))
        else if (!capsuleBusy) {
            capsuleBusy = true; capsulePing = ""
            scope.launch {
                val ms = RealDelay.testOne(ctx, sel.text)
                capsuleBusy = false
                capsulePing = if (ms > 0)
                    tr("پینگ واقعی: $ms ms",
                        "Real ping: $ms ms", "پینگ: $ms ms")
                else tr("پینگ جواب نداد",
                    "Ping failed", "پینگ وەڵامی نەدایەوە")
                persist(entries.map {
                    if (it.id == sel.id)
                        it.copy(pingMs = ms) else it })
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
        V2TabRow(tab) { tab = it }
        Spacer(Modifier.height(10.dp))
        if (tab == "home") {
            V2HomeTab(connected, connecting, selected,
                Color(0xFF7C4DFF), capsulePing, capsuleBusy,
                onPing = { capsuleTap() },
                onToggle = { capsuleToggle() },
                modifier = Modifier.weight(1f))
        } else {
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
                        val before = entries.size
                        persist(entries.filter { it.pingMs > 0L || it.saved })
                        toast(ctx, tr(
                            "${before - entries.size} کانفیگ بی‌پینگ حذف شد",
                            "${before - entries.size} invalid configs deleted",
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
        } // else configs tab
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val cm = ctx.getSystemService(
                            Context.CLIPBOARD_SERVICE) as ClipboardManager
                        text = cm.primaryClip?.getItemAt(0)?.text
                            ?.toString() ?: ""
                    }) { Text(tr("چسباندن", "Paste", "لکاندن")) }
                    OutlinedButton(onClick = onPickFile) {
                        Text(tr("از فایل", "From file", "لە فایلەوە"))
                    }
                    OutlinedButton(onClick = onScanQr) {
                        Text(tr("QR از گالری", "QR from gallery",
                            "QR لە گالێری"))
                    }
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
    "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/top100.txt"
const val FREE_FEED_MIRROR =
    "https://cdn.jsdelivr.net/gh/0xRadikal/Free-v2ray-Configs@main/top100.txt"
const val FREE_FEED_FALLBACK =
    "https://raw.githubusercontent.com/Alirewa/V2ray-Configs/main/sub1.txt"
const val TG_FEED =
    "https://raw.githubusercontent.com/0xRadikal/Free-Telegram-Proxy/main/top100.txt"
const val TG_FEED_MIRROR =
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
    val scope = rememberCoroutineScope()
    var entries by remember {
        mutableStateOf<List<V2Entry>>(FeedStore.load("free_configs_list"))
    }
    var busy by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf("") }
    val selectedId = prefStr("free_selected_id", "")
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val connected = active == "free" && state == ConnState.CONNECTED
    val connecting = active == "free" && state == ConnState.CONNECTING

    fun persist(list: List<V2Entry>) {
        FeedStore.save("free_configs_list", list); entries = list.toList()
        if (selectedId.isNotBlank() && list.none { it.id == selectedId }) {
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
        if (busy) return
        busy = true
        scope.launch {
            val body = fetchFeed(listOf(FREE_FEED, FREE_FEED_MIRROR,
                FREE_FEED_FALLBACK))
            busy = false
            if (body == null) {
                toast(ctx, tr("آپدیت نشد؛ اینترنت را بررسی کن",
                    "Update failed; check connection", "نوێنەکرایەوە"))
                return@launch
            }
            val fresh = V2Store.extract(body).take(30)
            if (fresh.isEmpty()) {
                toast(ctx, tr("منبع خالی بود", "Source was empty",
                    "سەرچاوەکە بەتاڵ بوو"))
                return@launch
            }
            val merged = FeedStore.mergeFresh(entries, fresh)
                .map { e ->
                    if (e.name.isBlank())
                        e.copy(name = V2Store.info(e).first) else e
                }
            persist(merged)
            Prefs.setLong("free_feed_updated_at", System.currentTimeMillis())
            toast(ctx, tr("30 کانفیگ تازه آمد", "30 fresh configs arrived",
                "30 کانفیگی نوێ هات"))
        }
    }
    fun pingAll() {
        if (busy) return
        busy = true
        scope.launch {
            val list = entries.map { it.copy(pingMs = -1) }
            persist(list)
            V2Store.pingAll(ctx, list, scope = "free")
            var out = list.toList()
            if (V2Settings.bool("free", "delete_invalid_after_ping", false))
                out = out.filter { it.pingMs > 0 || it.saved }
            if (V2Settings.bool("free", "sort_after_ping", true))
                out = out.sortedBy {
                    if (it.pingMs > 0) it.pingMs else Long.MAX_VALUE
                }
            persist(out)
            busy = false
        }
    }

    // v6.8.7: QR from gallery + file picker (added as saved).
    fun addOwn(texts: List<String>): Int {
        val cur = entries.toMutableList(); var added = 0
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
        if (uri != null) scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                QrScan.decode(ctx, uri)
            }
            if (decoded.isNullOrBlank()) toast(ctx, tr(
                "توی این عکس QR پیدا نشد",
                "No QR code found in that image",
                "لەم وێنەیەدا QR نەدۆزرایەوە"))
            else {
                val n = addOwn(V2Store.extract(decoded))
                toast(ctx, tr("$n کانفیگ از QR اضافه شد",
                    "$n configs added from QR", "$n کانفیگ زیاد کرا"))
            }
        }
    }
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val body = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.readText() ?: ""
                } catch (_: Throwable) { "" }
            }
            val n = addOwn(V2Store.extract(body))
            toast(ctx, tr("$n کانفیگ از فایل اضافه شد",
                "$n configs added from file", "$n کانفیگ زیاد کرا"))
        }
    }

    LaunchedEffect(Unit) { if (entries.isEmpty()) update() }
    var filterSub by remember { mutableStateOf("") }
    var capsulePing by remember { mutableStateOf("") }
    var capsuleBusy by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf("configs") }
    var showLog by remember { mutableStateOf(false) }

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
            val (body, usage) = V2Store.fetchSub(sub.url, ctx)
                ?: return@SubsScreen -1
            if (usage.isNotBlank()) {
                sub.usage = usage
                V2Settings.saveSubs("v2kurd", V2Settings.subs("v2kurd")
                    .map { if (it.id == sub.id) sub else it })
            }
            val texts = V2Store.extract(body)
            val kept = entries.filter { it.saved }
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

    // Capsule: tap = re-ping selected (was missing here), play =
    // connect/disconnect.
    fun capsuleTap() {
        val sel = selected
        if (sel == null) toast(ctx, tr(
            "اول یک کانفیگ انتخاب کن",
            "Pick a config first", "سەرەتا کانفیگێک هەڵبژێرە"))
        else if (!capsuleBusy) {
            capsuleBusy = true; capsulePing = ""
            scope.launch {
                val ms = RealDelay.testOne(ctx, sel.text, scope = "free")
                capsuleBusy = false
                capsulePing = if (ms > 0)
                    tr("پینگ واقعی: $ms ms",
                        "Real ping: $ms ms", "پینگ: $ms ms")
                else tr("پینگ جواب نداد",
                    "Ping failed", "پینگ وەڵامی نەدایەوە")
                persist(entries.map {
                    if (it.id == sel.id)
                        it.copy(pingMs = ms) else it })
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
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.clip(RoundedCornerShape(999.dp))
                        .background(Color(0xFF26C6DA))
                        .padding(horizontal = 8.dp, vertical = 2.dp)) {
                        Text(tr("رایگان", "FREE", "خۆڕایی"), fontSize = 11.sp,
                            fontWeight = FontWeight.Bold, color = Color.Black)
                    }
                }
                Text(feedTimeText("free_feed_updated_at") + " · " +
                    tr("منبع عمومیِ تست‌شده، هر آپدیت 30 تای تازه",
                        "Public tested source, 30 fresh per update",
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
        V2TabRow(tab) { tab = it }
        Spacer(Modifier.height(10.dp))
        if (tab == "home") {
            V2HomeTab(connected, connecting, selected,
                Color(0xFF00ACC1), capsulePing, capsuleBusy,
                onPing = { capsuleTap() },
                onToggle = { capsuleToggle() },
                modifier = Modifier.weight(1f))
        } else {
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
                    TopAction("▦", tr("QR گالری", "QR gallery",
                        "QR گالێری"), modifier = Modifier.weight(1f)) {
                        qrLauncher.launch(arrayOf("image/*"))
                    }
                    TopAction("▤", tr("از فایل", "From file",
                        "لە فایلەوە"), modifier = Modifier.weight(1f)) {
                        fileLauncher.launch(arrayOf("*/*"))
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
        } // else configs tab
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
    val scope = rememberCoroutineScope()
    var entries by remember {
        val loaded = FeedStore.load("tg_proxy_list")
        if (loaded.isEmpty()) {
            // Migrate manually added proxies from the old section as saved.
            Prefs.str("tg_proxies", "").lines().map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach {
                    loaded += V2Entry(UUID.randomUUID().toString(), "", it,
                        saved = true)
                }
            if (loaded.isNotEmpty()) FeedStore.save("tg_proxy_list", loaded)
        }
        mutableStateOf(loaded.toList())
    }
    var busy by remember { mutableStateOf(false) }
    var testingId by remember { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }
    var addText by remember { mutableStateOf("") }
    var showSecretId by remember { mutableStateOf("") }
    // v6.8.7: QR from gallery + file picker for proxy links.
    val qrLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                QrScan.decode(ctx, uri)
            }
            if (decoded.isNullOrBlank()) toast(ctx, tr(
                "توی این عکس QR پیدا نشد",
                "No QR code found in that image",
                "لەم وێنەیەدا QR نەدۆزرایەوە"))
            else { addText = decoded; showAdd = true }
        }
    }
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val body = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.readText() ?: ""
                } catch (_: Throwable) { "" }
            }
            val found = Regex("tg://proxy\\?\\S+|https://t\\.me/proxy\\?\\S+")
                .find(body)?.value
            if (found == null) toast(ctx, tr(
                "توی این فایل لینک پروکسی پیدا نشد",
                "No proxy link in that file",
                "لەم فایلەدا بەستەری پرۆکسی نییە"))
            else { addText = found; showAdd = true }
        }
    }

    fun persist(list: List<V2Entry>) {
        FeedStore.save("tg_proxy_list", list); entries = list.toList()
    }
    fun update() {
        if (busy) return
        busy = true
        scope.launch {
            val body = fetchFeed(listOf(TG_FEED, TG_FEED_MIRROR))
            busy = false
            if (body == null) {
                toast(ctx, tr("آپدیت نشد؛ اینترنت را بررسی کن",
                    "Update failed; check connection", "نوێنەکرایەوە"))
                return@launch
            }
            val fresh = body.lineSequence().map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { parseTgProxy(it)?.link }
                .distinct().take(30).toList()
            if (fresh.isEmpty()) {
                toast(ctx, tr("منبع خالی بود", "Source was empty",
                    "سەرچاوەکە بەتاڵ بوو"))
                return@launch
            }
            persist(FeedStore.mergeFresh(entries, fresh))
            Prefs.setLong("tg_feed_updated_at", System.currentTimeMillis())
            toast(ctx, tr("30 پروکسی تازه آمد", "30 fresh proxies arrived",
                "30 پرۆکسی نوێ هات"))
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

    LaunchedEffect(Unit) {
        if (entries.none { !it.saved }) update()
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    qrLauncher.launch(arrayOf("image/*"))
                }) {
                    Text(tr("QR از گالری", "QR from gallery",
                        "QR لە گالێری"))
                }
                OutlinedButton(onClick = {
                    fileLauncher.launch(arrayOf("*/*"))
                }) {
                    Text(tr("از فایل", "From file", "لە فایلەوە"))
                }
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
                    tr("منبع عمومیِ تست‌شده، هر آپدیت 30 تای تازه",
                        "Public tested source, 30 fresh per update",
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
                        if (!busy) {
                            busy = true
                            scope.launch {
                                val list = entries.map { it.copy(pingMs = -1) }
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
                                persist(list.sortedBy {
                                    if (it.pingMs > 0) it.pingMs
                                        else Long.MAX_VALUE
                                })
                                busy = false
                            }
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
                                        if (testingId.isEmpty()) {
                                            testingId = e.id
                                            scope.launch {
                                                val ms = V2Store.tcpPing(
                                                    p.server, p.port)
                                                persist(entries.map {
                                                    if (it.id == e.id)
                                                        it.copy(pingMs = ms)
                                                    else it
                                                })
                                                testingId = ""
                                            }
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
 * servers INSIDE v2kurd (config rule: no separate card). Fetch ->
 * real traffic test -> only proven keys imported, fastest
 * selected; connect with the pill below. Volunteer/unknown-owner
 * warning shown plainly.
 */
@Composable
fun FreeKeysPanel(
    kind: String,
    onImport: (List<Array<Any>>) -> Int,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    fun run(kind: String) {
        if (busy.isNotEmpty()) return
        busy = kind
        status = tr("در حال گرفتن لیست تازه…", "Fetching fresh list…",
            "لیستە نوێکە دەهێنرێت…")
        scope.launch {
            try {
                val keys = if (kind == "outline")
                    com.kurd.vpn.core.FreeExtras.fetchOutlineKeys()
                else com.kurd.vpn.core.FreeExtras.fetchAmneziaFree()
                if (keys.isEmpty()) {
                    status = tr(
                        "لیست گرفته نشد؛ اینترنت را چک کن و دوباره بزن.",
                        "List fetch failed; check internet.",
                        "لیستەکە نەهات.")
                    return@launch
                }
                status = tr(
                    "${keys.size} سرور آمد؛ تست واقعی ترافیک…",
                    "${keys.size} servers; real traffic test…",
                    "${keys.size} ڕاژە؛ تاقیکردنەوەی ڕاستەقینە…")
                val proven = com.kurd.vpn.core.FreeExtras.testKeys(
                    ctx, keys) { done, total ->
                    status = tr("تست واقعی: $done از $total",
                        "Real test: $done of $total",
                        "تاقیکردنەوە: $done لە $total")
                }
                if (proven.isEmpty()) {
                    status = tr(
                        "هیچ‌کدام روی خط تو ترافیک نداد؛ بعداً دوباره بزن.",
                        "None carried traffic on your line.",
                        "هیچیان کاری نەکرد.")
                    return@launch
                }
                val n = onImport(proven.map {
                    arrayOf<Any>(it.link, kind, it.delayMs,
                        (if (kind == "outline") "Outline " else "Amnezia ") +
                            it.label.ifBlank { it.country })
                })
                val best = proven.first()
                status = tr(
                    "✅ $n سرور سالم آمد؛ سریع‌ترین انتخاب شد " +
                        "(پینگ ${best.delayMs} ms" +
                        (if (best.country.isNotBlank())
                            " · ${best.country}" else "") +
                        "). از خانه دکمهٔ K را بزن.",
                    "✅ $n working; fastest selected. Tap connect.",
                    "✅ $n ڕاژەی ساغ هات؛ خێراترین هەڵبژێردرا.")
            } catch (t: Throwable) {
                status = tr("نشد: ", "Failed: ", "نەبوو: ") +
                    (t.message ?: t.javaClass.simpleName)
            } finally { busy = "" }
        }
    }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("سرور رایگان تست‌شده", "Tested free servers",
                "ڕاژەی خۆڕایی تاقیکراوە"),
                fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text(tr(
                "1. سرور رایگان همین پروتکل اینجاست.\n" +
                    "2. همه با ترافیک واقعی تست می‌شوند؛ فقط سالم‌ها می‌آیند.\n" +
                    "3. صاحب این سرورها ناشناس/داوطلب است؛ برای بانک و کار حساس استفاده نکن.",
                "Tested free Outline/Amnezia. Unknown owners; not for sensitive use.",
                "خاوەنەکانیان نەناسراون؛ بۆ کاری هەستیار بەکاری مەهێنە."),
                fontSize = 12.5.sp, lineHeight = 19.sp,
                color = Color(0xFFFFB74D))
            Button(enabled = busy.isEmpty(),
                onClick = { run(kind) },
                modifier = Modifier.fillMaxWidth()) {
                Text(if (busy.isNotEmpty()) "…" else
                    if (kind == "outline")
                        tr("گرفتن Outline رایگان", "Get free Outline",
                            "Outline خۆڕایی")
                    else tr("گرفتن Amnezia رایگان", "Get free Amnezia",
                        "Amnezia خۆڕایی"), fontSize = 13.sp)
            }
            if (status.isNotBlank()) Text(status, fontSize = 13.sp)
        }
    }
}
