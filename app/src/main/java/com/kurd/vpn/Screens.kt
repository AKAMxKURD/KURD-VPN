package com.kurd.vpn

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.Aether
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.Kind
import com.kurd.vpn.core.MethodDef
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Pool
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.core.Engines
import com.kurd.vpn.core.SingBox
import com.kurd.vpn.core.Xray
import com.kurd.vpn.ui.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

fun flagEmoji(code: String): String {
    if (code.length != 2) return "🌍"
    val c = code.uppercase()
    return String(Character.toChars(0x1F1E6 + (c[0] - 'A'))) +
        String(Character.toChars(0x1F1E6 + (c[1] - 'A')))
}

@Composable
fun ScreenHeader(title: String, back: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null) {
            Text("‹", fontSize = 30.sp,
                modifier = Modifier.clip(CircleShape).clickable { back() }
                    .padding(horizontal = 10.dp))
        }
        Text(title, fontSize = 21.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChoiceChips(options: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (id, label) ->
            val sel = selected == id
            Box(
                Modifier.clip(RoundedCornerShape(14.dp))
                    .background(
                        if (sel) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                    .clickable { onPick(id) }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Text(label, fontSize = 14.sp,
                    color = if (sel) Color.White else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

/**
 * Detail page for every method: big connect orb, status, proxy/tunnel,
 * country/server, account/config, all small+big settings of that method,
 * and the connection report. INFO methods explain the real path instead of
 * pretending to connect.
 */
@Composable
fun MethodDetailScreen(
    def: MethodDef, accent: Color, back: () -> Unit, openSub: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val start = useVpnStarter()
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val detail by VpnState.detail.collectAsState()
    val isThis = active == def.id
    val country = prefStr("country", "")

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item(key = "head") {
            ScreenHeader(if (L.lang == "en") def.en else def.fa, back)
            Text(def.en, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                fontSize = 14.sp)
            Spacer(Modifier.height(6.dp))
            Text(def.descFa, textAlign = TextAlign.Center, fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f))
        }
        item(key = "orb") {
            val orbState = if (isThis) state else ConnState.IDLE
            Orb(Color(def.color), orbState,
                label = when {
                    isThis && state in listOf(ConnState.CONNECTED, ConnState.PROXY) ->
                        L("disconnect")
                    isThis && state == ConnState.CONNECTING -> L("connecting")
                    def.kind == Kind.INFO -> "راه واقعی"
                    def.kind == Kind.TOOL -> "باز کردن"
                    else -> L("connect")
                }) {
                when {
                    isThis && state in listOf(ConnState.CONNECTED, ConnState.PROXY,
                        ConnState.CONNECTING) -> stopVpn(ctx)
                    def.kind == Kind.INFO -> toast(ctx, def.descFa)
                    def.kind == Kind.TOOL -> { /* tool UI is below on this page */ }
                    else -> start(def.id, country)
                }
            }
            Text(
                when {
                    isThis && state == ConnState.CONNECTED -> "متصل ✅"
                    isThis && state == ConnState.PROXY ->
                        "پروکسی محلی فعال — بدون VPN دستگاه (کلید نمی‌آید)"
                    isThis && state == ConnState.CONNECTING -> "در حال اتصال…"
                    isThis && state == ConnState.ERROR -> detail
                    else -> "آماده"
                },
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                color = if (isThis && state == ConnState.ERROR) Color(0xFFE53935)
                else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
            )
            if (isThis && state in listOf(ConnState.CONNECTED, ConnState.PROXY))
                ExitIpText()
        }
        item(key = "body") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MethodBody(def, accent, openSub)
            }
        }
        item(key = "adv") {
            GlassCard(Modifier.fillMaxWidth().clickable { openSub("log") }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("گزارش اتصال", Modifier.weight(1f), fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text("‹", fontSize = 20.sp)
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}


/**
 * The selected method's own settings (detail page only, never Home).
 * No proxy chip here: proxy mode lives in Settings with a clear warning
 * (the v4 chip silently killed the device tunnel).
 */
@Composable
fun MethodBody(def: MethodDef, accent: Color, openSub: (String) -> Unit) {
    val country = prefStr("country", "")
    val splitOn = prefBool("split_enabled", false)
    ModeChip(
        if (splitOn) "تقسیم تونل: روشن" else "همهٔ برنامه‌ها از تونل",
        splitOn,
    ) { openSub("split") }
    if (def.id.startsWith("psiphon")) {
        GlassCard(Modifier.fillMaxWidth().clickable { openSub("countries") }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${flagEmoji(country)}  ${L("country")}",
                    Modifier.weight(1f), fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold)
                Text(
                    if (country.isBlank()) L("auto")
                    else Catalog.countries.firstOrNull { it.first == country }
                        ?.second ?: country,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                )
                Text("  ‹", fontSize = 20.sp)
            }
        }
        Text(L("country_note"), fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
    }
    when (def.kind) {
        Kind.AETHER -> AetherSettings(def, openSub)
        Kind.XRAY -> ConfigBox(def)
        Kind.POOL, Kind.AUTO -> PoolBox(def)
        Kind.DNS -> DnsBox(openSub)
        Kind.AI -> AiBody(accent)
        Kind.GAME -> GameBody()
        Kind.DIRECT -> DirectBody(def)
        Kind.TOOL -> ToolBody(def, accent, openSub)
        Kind.INFO -> InfoBody(def, openSub)
    }
}

@Composable
fun ModeChip(text: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(16.dp))
            .background(
                if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                else MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) { Text(text, fontSize = 12.5.sp) }
}

@Composable
fun AetherSettings(def: MethodDef, openSub: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val scan = prefStr("scan_mode", "balanced")
    val transport = prefStr("psiphon_transport", "auto")
    val fragment = prefBool("fragment_hello", false)
    val h2 = prefBool("masque_h2", false)
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("تنظیمات این روش", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(L("scan"), fontSize = 14.sp)
            ChoiceChips(
                listOf("turbo" to "توربو", "balanced" to L("balanced"),
                    "thorough" to "کامل", "verified" to "مطمئن",
                    "ironclad" to "آهنین"), scan,
            ) { Prefs.setStr("scan_mode", it) }
            if (def.id.startsWith("psiphon")) {
                Text("حمل‌ونقل سایفون", fontSize = 14.sp)
                ChoiceChips(
                    listOf("auto" to "خودکار", "cdn" to "CDN", "direct" to "مستقیم"),
                    transport,
                ) { Prefs.setStr("psiphon_transport", it) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("تکه‌تکه‌کردن ClientHello", fontSize = 14.sp)
                    Text("فقط همراه ماسک روی HTTP/2 کار می‌کند", fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
                Switch(fragment, { Prefs.setBool("fragment_hello", it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("ماسک روی HTTP/2", fontSize = 14.sp)
                    Text("وقتی QUIC بسته است", fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
                Switch(h2, { Prefs.setBool("masque_h2", it) })
            }
        }
    }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("هویت وارپ", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text("در اولین اتصال خودش ساخته می‌شود و روی گوشی می‌ماند.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        toast(ctx, "در حال ساخت کلید تازه…")
                        val r = Aether.registerKeys(ctx, "all")
                        toast(ctx, r.getOrNull()
                            ?: "نشد: ${r.exceptionOrNull()?.message}")
                    }
                }) { Text("کلید تازهٔ وارپ") }
            }
        }
    }
}

@Composable
fun ConfigBox(def: MethodDef) {
    val ctx = LocalContext.current
    val key = "config_${def.id}"
    var text by remember(def.id) { mutableStateOf(Prefs.str(key, "")) }
    val parsed = remember(text) { if (text.isBlank()) null else Xray.parseAny(text) }
    val parsedSb = remember(text) { if (text.isBlank()) null else SingBox.parseAny(text) }
    val engineChoice = prefStr("engine_${def.id}", "")
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                when (def.id) {
                    "proton" -> "فایل وایرگارد پروتون"
                    "windscribe" -> "کانفیگ وینداسکرایب"
                    "outline" -> "کلید اوتلاین (ss://)"
                    "private" -> "اشتراک / کانفیگ اختصاصی تو"
                    else -> "کانفیگ تو"
                },
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
            )
            if (def.id == "proton") {
                Text(
                    "قدم‌ها: دکمهٔ زیر صفحهٔ رسمی پروتون را در مرورگر خودت باز می‌کند " +
                        "← وارد حسابت شو ← Downloads ← WireGuard configuration " +
                        "← فایل را بساز و متنش را اینجا بچسبان. رمزت هرگز داخل این برنامه نمی‌آید.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                OutlinedButton(onClick = {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://account.protonvpn.com/downloads")))
                }) { Text("باز کردن صفحهٔ رسمی پروتون") }
            }
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().height(130.dp),
                placeholder = { Text("vless://… / tuic://… / hysteria2://… یا متن فایل وایرگارد") },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    Prefs.setStr(key, text.trim())
                    toast(ctx, when {
                        parsed != null ->
                            "ذخیره شد ✅ ${parsed.name} · ${parsed.address}:${parsed.port}"
                        parsedSb != null ->
                            "ذخیره شد ✅ ${parsedSb.name} · ${parsedSb.address}:${parsedSb.port} (sing-box)"
                        else -> "ذخیره شد، ولی کانفیگ خوانده نشد؛ متنش را بررسی کن"
                    })
                }) { Text("ذخیره") }
                OutlinedButton(onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                        as ClipboardManager
                    text = cm.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
                }) { Text("چسباندن") }
            }
            if (parsed != null) Text(
                "شناخته شد: ${parsed.protocol} · ${parsed.address}:${parsed.port}",
                fontSize = 13.sp, color = Color(0xFF2ECC71))
            else if (parsedSb != null) Text(
                "شناخته شد: ${parsedSb.protocol} · ${parsedSb.address}:${parsedSb.port} · موتور sing-box",
                fontSize = 13.sp, color = Color(0xFF2ECC71))
            Text("موتور این کانفیگ", fontSize = 14.sp)
            ChoiceChips(
                listOf("" to "خودکار", "xray" to "Xray", "singbox" to "sing-box"),
                engineChoice,
            ) { Prefs.setStr("engine_${def.id}", it) }
            Text("TUIC و AnyTLS و Hysteria2 خودکار با sing-box وصل می‌شوند.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        }
    }
}

@Composable
fun PoolBox(def: MethodDef) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var subs by remember { mutableStateOf(Prefs.str("pool_subs", "")) }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("استخر کانفیگ", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text("کانفیگ‌ها گرفته و واقعی تست می‌شوند؛ اتصال فقط به کانفیگی است که " +
                "جواب داده و ترافیک از آن رد شده.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
            if (status.isNotBlank()) Text(status, fontSize = 14.sp)
            Button(enabled = !busy, onClick = {
                busy = true; status = "در حال گرفتن کانفیگ‌ها…"
                scope.launch {
                    val r = Pool.fetch()
                    status = if (r.isSuccess) {
                        val alive = Pool.test(60)
                        "گرفته شد: ${r.getOrNull()} · سالم: ${alive.size}" +
                            (alive.firstOrNull()?.let {
                                " · بهترین: ${it.parsed.name} (${it.pingMs}ms)"
                            } ?: "")
                    } else "نشد: ${r.exceptionOrNull()?.message}"
                    busy = false
                }
            }) { Text("گرفتن و تست کانفیگ‌ها") }
            Text("آدرس اشتراک‌های خودت (هر خط یکی؛ خالی = پیش‌فرض)", fontSize = 13.sp)
            OutlinedTextField(subs, { subs = it },
                Modifier.fillMaxWidth().height(80.dp),
                placeholder = { Text("https://…/sub.txt") })
            OutlinedButton(onClick = {
                Prefs.setStr("pool_subs", subs.trim()); toast(ctx, L("save"))
            }) { Text("ذخیرهٔ اشتراک‌ها") }
        }
    }
}

data class DnsEntry(val name: String, val ip: String, val note: String)

val DnsList = listOf(
    DnsEntry("شکن", "178.22.122.100", "ضدتحریم ایرانی"),
    DnsEntry("شکن ۲", "185.51.200.2", "ضدتحریم ایرانی"),
    DnsEntry("الکترو", "78.157.42.100", "ضدتحریم ایرانی"),
    DnsEntry("الکترو ۲", "78.157.42.101", "ضدتحریم ایرانی"),
    DnsEntry("114DNS", "114.114.114.114", "عمومی"),
    DnsEntry("Cloudflare", "1.1.1.1", "عمومی و سریع"),
    DnsEntry("Google", "8.8.8.8", "عمومی"),
    DnsEntry("Quad9", "9.9.9.9", "امنیت و ضدبدافزار"),
    DnsEntry("AdGuard", "94.140.14.14", "ضدتبلیغات"),
    DnsEntry("OpenDNS", "208.67.222.222", "عمومی"),
)

@Composable
fun DnsBox(openSub: (String) -> Unit) {
    val selected = prefStr("dns_sanction_server", "178.22.122.100")
    GlassCard(Modifier.fillMaxWidth().clickable { openSub("dns") }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("سرور DNS", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(DnsList.firstOrNull { it.ip == selected }
                    ?.let { "${it.name} · ${it.ip}" } ?: selected, fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
            }
            Text("لیست و پینگ ‹", fontSize = 14.sp)
        }
    }
    Text("این روش فقط DNS را عوض می‌کند؛ ترافیک مستقیم می‌رود، سایت فیلترشده باز نمی‌شود و ترافیک رمز نمی‌شود.",
        fontSize = 12.5.sp,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
}

@Composable
fun DnsListScreen(accent: Color, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val selected = prefStr("dns_sanction_server", "178.22.122.100")
    val pings = remember { mutableStateMapOf<String, Long>() }
    var testing by remember { mutableStateOf(false) }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "head") {
            ScreenHeader("لیست DNS", back)
            Button(enabled = !testing, onClick = {
                testing = true
                scope.launch {
                    DnsList.forEach { e -> pings[e.ip] = NetTools.dnsTest(e.ip) }
                    val best = pings.filter { it.value >= 0 }.minByOrNull { it.value }
                    if (best != null) Prefs.setStr("dns_sanction_server", best.key)
                    testing = false
                }
            }, modifier = Modifier.fillMaxWidth()) {
                Text(if (testing) "در حال تست…" else "تست همه و انتخاب سریع‌ترین")
            }
        }
        items(DnsList, key = { it.ip }) { e ->
            val sel = selected == e.ip
            GlassCard(Modifier.fillMaxWidth().clickable {
                Prefs.setStr("dns_sanction_server", e.ip)
                Prefs.setStr("dns_server", e.ip)
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text("${e.ip} · ${e.note}", fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                    }
                    val p = pings[e.ip]
                    Text(
                        when { p == null -> ""; p < 0 -> "جواب نداد"; else -> "$p ms" },
                        color = if (p != null && p >= 0) Color(0xFF2ECC71)
                        else Color(0xFFE53935),
                        fontSize = 14.sp,
                    )
                    if (sel) Text("  ✅", fontSize = 16.sp)
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun DirectBody(def: MethodDef) {
    val fragment = prefBool("sni_fragment", true)
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("چطور کار می‌کند", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(when (def.id) {
                "sni" -> "ترافیک مستقیم به خود سایت می‌رود و هستهٔ Xray پیام اول " +
                    "TLS (ClientHello) را واقعاً تکه‌تکه می‌کند تا فیلتر اسم سایت " +
                    "را نبیند. آی‌پی تو ایران می‌ماند؛ سایتی که آی‌پی ایران را " +
                    "تحریم کرده باز نمی‌شود."
                "iran_config" -> "مثل ضدفیلتر SNI، به‌علاوهٔ DNS ضدتحریم. آی‌پی " +
                    "ایران می‌ماند؛ فقط برای دورزدن فیلتر SNI و تحریم DNS است."
                else -> "ترافیک مستقیم به خود سایت می‌رود، بدون سرور و بدون " +
                    "تکه‌تکه‌کردن. آی‌پی عوض نمی‌شود و فیلتر SNI شکسته نمی‌شود."
            }, fontSize = 14.sp)
            if (def.id in listOf("sni", "iran_config")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("تکه‌تکه‌کردن ClientHello", fontSize = 14.sp)
                        Text("واقعاً در کانفیگ Xray اعمال می‌شود", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    }
                    Switch(fragment, { Prefs.setBool("sni_fragment", it) })
                }
            }
        }
    }
}

@Composable
fun InfoBody(def: MethodDef, openSub: (String) -> Unit) {
    val ctx = LocalContext.current
    var note by remember(def.id) { mutableStateOf(Prefs.str("note_${def.id}", "")) }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("راه واقعی این روش", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(def.descFa, fontSize = 14.sp)
            if (def.id in listOf("whitedns", "cottendns", "slipnet", "openvpn")) {
                Text("پروفایل / مشخصات سرورت را اینجا نگه دار:", fontSize = 13.sp)
                OutlinedTextField(note, { note = it },
                    Modifier.fillMaxWidth().height(100.dp))
                Button(onClick = {
                    Prefs.setStr("note_${def.id}", note.trim()); toast(ctx, L("save"))
                }) { Text("ذخیره") }
            }
        }
    }
}

@Composable
fun ToolBody(def: MethodDef, accent: Color, openSub: (String) -> Unit) {
    when (def.id) {
        "telegram" -> TelegramBody()
        "widget" -> WidgetBody()
        "store" -> Text("از زبانهٔ «پروتکل‌ها» پایین صفحه همهٔ روش‌ها را با دسته‌بندی ببین؛ انتخاب هر روش آن را روی خانه می‌گذارد و دکمهٔ K همان را وصل می‌کند.",
            fontSize = 14.sp)
        else -> ToolsBody(openSub)
    }
}

@Composable
fun TelegramBody() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    val saved = prefStr("tg_proxies", "")
    val proxies = remember(saved) { saved.lines().filter { it.isNotBlank() } }
    val pings = remember { mutableStateMapOf<String, Long>() }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("پروکسی‌های تلگرام", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text("لینک tg://proxy یا t.me/proxy را اضافه کن؛ تست واقعی می‌شود و با " +
                "یک لمس تلگرام باز می‌شود. صاحب پروکسی آی‌پی تو را می‌بیند.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
            OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(),
                placeholder = { Text("tg://proxy?server=…&port=…&secret=…") })
            Button(onClick = {
                val l = link.trim()
                if (l.contains("proxy")) {
                    Prefs.setStr("tg_proxies", (proxies + l).distinct().joinToString("\n"))
                    link = ""
                } else toast(ctx, "لینک پروکسی درست نیست")
            }) { Text("افزودن") }
        }
    }
    proxies.forEach { p ->
        val server = Regex("server=([^&]+)").find(p)?.groupValues?.get(1) ?: ""
        val port = Regex("port=(\\d+)").find(p)?.groupValues?.get(1)?.toIntOrNull() ?: 443
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("$server:$port", fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold)
                    val ping = pings[p]
                    Text(when { ping == null -> "تست نشده"; ping < 0 -> "جواب نداد"
                        else -> "$ping ms" }, fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                }
                OutlinedButton(onClick = {
                    scope.launch(Dispatchers.IO) { pings[p] = Pool.tcpPing(server, port) }
                }) { Text(L("test")) }
                Spacer(Modifier.width(6.dp))
                Button(onClick = {
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p)))
                    } catch (_: Exception) { toast(ctx, "تلگرام پیدا نشد") }
                }) { Text("باز کردن") }
            }
        }
    }
}

@Composable
fun WidgetBody() {
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("ویجت و کاشی", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text("ویجت KURD VPN را از صفحهٔ اصلی گوشی اضافه کن: روی جای خالی نگه دار " +
                "← ویجت‌ها ← KURD VPN. کاشی «KURD VPN» هم در تنظیمات سریع (پنل بالای " +
                "گوشی) هست؛ اگر نبود، از ویرایش کاشی‌ها اضافه‌اش کن. اولین اتصال که " +
                "اجازهٔ VPN می‌خواهد از داخل برنامه انجام می‌شود.",
                fontSize = 14.sp)
        }
    }
}

@Composable
fun ToolsBody(openSub: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf("") }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("ابزارهای واقعی", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            if (result.isNotBlank()) Text(result, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        result = "در حال تست…"
                        val p = NetTools.pingThroughSocks(Prefs.localPort)
                        result = if (p >= 0) "پینگ از داخل تونل: $p ms"
                        else "تونل وصل نیست یا جواب نداد"
                    }
                }) { Text("پینگ تونل") }
                OutlinedButton(onClick = {
                    scope.launch {
                        result = "در حال گرفتن آی‌پی خروجی…"
                        val info = NetTools.exitInfo(Prefs.localPort)
                        result = if (info.isNotBlank()) "خروجی: $info"
                        else "تونل وصل نیست یا جواب نداد"
                    }
                }) { Text("آی‌پی خروجی") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { openSub("dns") }) { Text("تست DNSها") }
            }
            OutlinedButton(onClick = { openSub("log") }) { Text("گزارش زنده") }
            Text("هسته‌ها: aether ${if (Aether.isInstalled(ctx)) "✅" else "❌"} · " +
                "Xray ${if (Xray.isInstalled(ctx)) "✅" else "❌"} · " +
                "sing-box ${if (SingBox.isInstalled(ctx)) "✅" else "❌"}",
                fontSize = 13.sp)
        }
    }
}

/**
 * Protocols tab: every method, categorized, with its real core status.
 * Tapping one selects it and returns Home; the big K button connects it.
 * "ساخت کانفیگ Aether" is its own independent method here (v5.1): tapping
 * it opens its manual-config page, not another method's settings.
 * "تست همه" really connects each method one by one (full tunnel, traffic
 * proof, exit IP, ping) and writes the honest result on its card.
 */
@Composable
fun ProtocolsScreen(accent: Color, goHome: () -> Unit, openSub: (String) -> Unit) {
    val ctx = LocalContext.current
    val start = useVpnStarter()
    val scope = rememberCoroutineScope()
    val selectedPref = prefStr("selected_method", "")
    val methodPref = prefStr("method", "masque")
    val selectedId = selectedPref.ifBlank { methodPref }
    var testing by remember { mutableStateOf(false) }
    var testProgress by remember { mutableStateOf("") }
    var cancelTest by remember { mutableStateOf(false) }
    val results = remember { mutableStateMapOf<String, String>() }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "head") {
            ScreenHeader(L("protocols"))
            Text("یک روش را انتخاب کن؛ روی خانه می‌نشیند و دکمهٔ بزرگ K همان را " +
                "وصل و قطع می‌کند. وضعیت هر هسته واقعی است.",
                fontSize = 13.5.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
            Spacer(Modifier.height(10.dp))
            if (!testing) {
                Button(onClick = {
                    testing = true; cancelTest = false
                    scope.launch {
                        val prevSelected = Prefs.selectedMethod
                        val prevProxy = Prefs.proxyOnly
                        if (prevProxy) Prefs.setBool("proxy_only", false)
                        val testable = Methods.all.filter {
                            it.kind != Kind.INFO && it.kind != Kind.TOOL
                        }
                        var done = 0
                        for (m in testable) {
                            if (cancelTest) break
                            done++
                            testProgress = "تست $done از ${testable.size}: ${m.fa}…"
                            val noConfig = m.kind == Kind.XRAY &&
                                Prefs.str("config_${m.id}", "").isBlank() &&
                                Prefs.str("config_studio", "").isBlank()
                            if (noConfig) {
                                results[m.id] = "⏭ کانفیگ ندارد"
                                Prefs.setStr("test_result_${m.id}", results[m.id]!!)
                                continue
                            }
                            stopVpn(ctx)
                            var waitIdle = 0
                            while (VpnState.state.value != ConnState.IDLE &&
                                waitIdle < 20 && !cancelTest) {
                                delay(500); waitIdle++
                            }
                            if (cancelTest) break
                            start(m.id, Prefs.country)
                            val timeoutSec = when (m.kind) {
                                Kind.AETHER, Kind.AI, Kind.POOL, Kind.AUTO -> 170
                                else -> 70
                            }
                            var waited = 0
                            var result = ""
                            while (waited < timeoutSec && !cancelTest) {
                                delay(1000); waited++
                                val st = VpnState.state.value
                                val active = VpnState.activeMethod.value
                                if (active == m.id && st == ConnState.CONNECTED) {
                                    result = "✅ وصل شد · پینگ ${VpnState.ping.value}ms · " +
                                        VpnState.exitIp.value
                                    break
                                }
                                if (active == m.id && st == ConnState.ERROR) {
                                    result = "❌ وصل نشد: " +
                                        VpnState.detail.value.take(90)
                                    break
                                }
                            }
                            if (result.isEmpty()) {
                                result = if (cancelTest) "⏹ تست متوقف شد"
                                    else "❌ در ${timeoutSec} ثانیه وصل نشد"
                            }
                            results[m.id] = result
                            Prefs.setStr("test_result_${m.id}", result)
                            stopVpn(ctx)
                        }
                        stopVpn(ctx)
                        Prefs.setSelectedMethod(prevSelected)
                        if (prevProxy) Prefs.setBool("proxy_only", true)
                        testProgress = if (cancelTest) "تست متوقف شد؛ اتصال قطع است."
                            else "تست همه تمام شد؛ اتصال قطع است. نتیجه روی هر کارت نوشته شده."
                        testing = false
                    }
                }, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                    Text("تست همهٔ پروتکل‌ها (واقعی)", fontSize = 15.sp)
                }
            } else {
                OutlinedButton(onClick = { cancelTest = true },
                    modifier = Modifier.fillMaxWidth().height(50.dp)) {
                    Text("توقف تست", fontSize = 15.sp)
                }
            }
            if (testProgress.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(testProgress, fontSize = 13.5.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f))
                Text("تست‌ها پشت سر هم و واقعی‌اند و ممکن است چند دقیقه طول بکشد؛ " +
                    "در این مدت اینترنت گوشی از تونل‌های تست رد می‌شود.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
            }
        }
        Methods.categories.forEach { (catId, catTitle) ->
            val itemsInCat = Methods.all.filter { it.category == catId }
            if (itemsInCat.isNotEmpty()) {
                item(key = "cat_$catId") {
                    Text(catTitle, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                items(itemsInCat, key = { it.id }) { m ->
                    StoreRow(m, selected = m.id == selectedId,
                        testResult = results[m.id]
                            ?: Prefs.str("test_result_${m.id}", "")) {
                        if (testing) return@StoreRow
                        if (m.id == "aether_manual") {
                            Prefs.setSelectedMethod(m.id)
                            openSub("aether")
                        } else {
                            Prefs.setSelectedMethod(m.id)
                            goHome()
                        }
                    }
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun StoreRow(m: MethodDef, selected: Boolean = false, testResult: String = "", onClick: () -> Unit) {
    val ctx = LocalContext.current
    val (status, size) = remember(m.id) {
        when (m.kind) {
            Kind.TOOL -> "داخل برنامه ✅" to 0L
            Kind.INFO -> "مسیر واقعی دارد" to 0L
            else -> {
                val engine = Engines.byId(Engines.forMethod(m))
                val bytes = engine.coreBytes(ctx)
                (if (engine.isInstalled(ctx)) "نصب شده ✅ · ${engine.id.fa}"
                 else "هسته نیست ❌") to bytes
            }
        }
    }
    // Aimobix method-sheet style: big card; selected = gold + check.
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
            .background(if (selected) Color(0xFF2E2113)
                        else MaterialTheme.colorScheme.surface)
            .border(if (selected) 1.5.dp else 1.dp,
                if (selected) Color(0xFFFFB74D)
                else Color(0xFFFFB74D).copy(alpha = 0.14f),
                RoundedCornerShape(26.dp))
            .clickable { onClick() }
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MethodGlyph(m, 52)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(m.fa, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(m.en, fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                if (testResult.isNotBlank()) Text(testResult, fontSize = 12.5.sp,
                    color = if (testResult.startsWith("✅")) Color(0xFF66BB6A)
                        else Color(0xFFE57373))
            }
            if (selected) Box(
                Modifier.size(30.dp).clip(CircleShape)
                    .background(Color(0xFFFFB300)),
                contentAlignment = Alignment.Center,
            ) { Text("✓", color = Color.Black, fontWeight = FontWeight.Bold,
                fontSize = 17.sp) }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(status, fontSize = 13.sp)
                if (size > 0) Text(fmtBytes(size), fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
fun CountryScreen(back: () -> Unit) {
    val selected = prefStr("country", "")
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "head") {
            ScreenHeader(L("country"), back)
            Text(L("country_note"), fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
        }
        items(Catalog.countries, key = { it.first }) { (code, name) ->
            val sel = selected == code
            GlassCard(Modifier.fillMaxWidth().clickable {
                Prefs.setStr("country", code); back()
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${flagEmoji(code)}  ${if (code.isBlank()) L("auto") else name}",
                        Modifier.weight(1f), fontSize = 16.sp)
                    if (sel) Text("✅")
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun AiBody(accent: Color) {
    val route = prefStr("ai_method", "psiphon_wg")
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(L("ai_route"), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            ChoiceChips(
                listOf("psiphon_wgmasque" to "سایفون + وایرگارد روی ماسک (آمریکا)",
                    "psiphon_wiw" to "سایفون + وارپ در وارپ (آمریکا)",
                    "wiw" to "وارپ در وارپ", "masque" to "ماسک"),
                route,
            ) { Prefs.setStr("ai_method", it) }
            Text("فقط سایفون خروجی آمریکا را می‌دهد و قبل از «متصل» اثبات " +
                "می‌شود؛ اگر خروجی آمریکا نبود، اتصال قبول نمی‌شود.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
        }
    }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(L("ai_services"), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Catalog.aiServices.forEach { svc ->
                val key = "ai_svc_" + svc.replace(Regex("[^A-Za-z0-9]"), "_")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(svc, Modifier.weight(1f), fontSize = 14.5.sp)
                    Switch(prefBool(key, true), { Prefs.setBool(key, it) })
                }
            }
            Text("کل ترافیک از همین راه می‌رود تا هیچ سرویس AI آی‌پی ایران را " +
                "نبیند؛ تیک‌ها برای تفکیک آینده ذخیره می‌شوند و فعلاً اثری ندارند.",
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
        }
    }
}

@Composable
fun GameBody() {
    val method = prefStr("game_method", "wg")
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("روش گیم", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            ChoiceChips(
                listOf("wg" to "وایرگارد", "masque" to "ماسک",
                    "wgmasque" to "وایرگارد روی ماسک", "wiw" to "وارپ در وارپ"),
                method,
            ) { Prefs.setStr("game_method", it) }
            Text("اسکن توربو و MTU پایین‌تر خودکار اعمال می‌شود تا پینگ و ریجستر " +
                "بهتر شود. تور و سایفون برای بازی نیستند.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
        }
    }
}
