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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import com.kurd.vpn.core.Xray
import com.kurd.vpn.ui.L
import kotlinx.coroutines.Dispatchers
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

@Composable
fun ChoiceChips(options: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
    val proxyOnly = prefBool("proxy_only", false)
    val splitOn = prefBool("split_enabled", false)
    var showCountries by remember { mutableStateOf(false) }

    if (showCountries) {
        CountryScreen { showCountries = false }
        return
    }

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
                    isThis && state == ConnState.CONNECTED -> L("disconnect")
                    isThis && state == ConnState.CONNECTING -> L("connecting")
                    def.kind == Kind.INFO -> "راه واقعی"
                    def.kind == Kind.TOOL -> "باز کردن"
                    else -> L("connect")
                }) {
                when {
                    isThis && (state == ConnState.CONNECTED ||
                        state == ConnState.CONNECTING) -> stopVpn(ctx)
                    def.kind == Kind.INFO -> toast(ctx, def.descFa)
                    def.kind == Kind.TOOL -> { /* tool UI is below on this page */ }
                    else -> start(def.id, country)
                }
            }
            Text(
                when {
                    isThis && state == ConnState.CONNECTED -> "متصل ✅"
                    isThis && state == ConnState.CONNECTING -> "در حال اتصال…"
                    isThis && state == ConnState.ERROR -> detail
                    else -> "آماده"
                },
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                color = if (isThis && state == ConnState.ERROR) Color(0xFFE53935)
                else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
            )
            if (isThis && state == ConnState.CONNECTED) ExitIpText()
        }
        item(key = "mode") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeChip(
                    if (proxyOnly) "حالت پروکسی: روشن"
                    else "حالت پروکسی: خاموش (تونل کامل)",
                    proxyOnly,
                ) { Prefs.setBool("proxy_only", !proxyOnly) }
                ModeChip(
                    if (splitOn) "تقسیم تونل: روشن" else "همهٔ برنامه‌ها از تونل",
                    splitOn,
                ) { openSub("split") }
            }
        }
        if (def.kind == Kind.AETHER || def.kind == Kind.AUTO ||
            def.kind == Kind.POOL || def.kind == Kind.GAME
        ) {
            item(key = "country") {
                GlassCard(Modifier.fillMaxWidth().clickable { showCountries = true }) {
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
        }
        item(key = "body") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (def.kind) {
                    Kind.AETHER -> AetherSettings(def, openSub)
                    Kind.XRAY -> ConfigBox(def)
                    Kind.POOL, Kind.AUTO -> PoolBox(def)
                    Kind.DNS -> DnsBox(openSub)
                    Kind.AI -> AiBody(accent)
                    Kind.GAME -> GameBody()
                    Kind.DIRECT -> DirectBody()
                    Kind.TOOL -> ToolBody(def, accent, openSub)
                    Kind.INFO -> InfoBody(def, openSub)
                }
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
                listOf("balanced" to L("balanced"), "turbo" to L("turbo")), scan,
            ) { Prefs.setStr("scan_mode", it) }
            if (def.id == "psiphon") {
                Text("حمل‌ونقل سایفون", fontSize = 14.sp)
                ChoiceChips(
                    listOf("auto" to "خودکار", "cdn" to "CDN", "direct" to "مستقیم"),
                    transport,
                ) { Prefs.setStr("psiphon_transport", it) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("تکه‌تکه‌کردن ClientHello", fontSize = 14.sp)
                    Text("برای دورزدن فیلتر SNI", fontSize = 12.sp,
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
                        val r = Aether.oneShot(ctx, listOf("--register", "all"))
                        toast(ctx, if (r.isSuccess) "کلید تازه ساخته شد ✅"
                        else "نشد: ${r.exceptionOrNull()?.message}")
                    }
                }) { Text("کلید تازهٔ وارپ") }
                OutlinedButton(onClick = { openSub("aether") }) {
                    Text(L("aether_manual"))
                }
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
            if (def.id == "proton") Text(
                "قدم‌ها: سایت پروتون ← حساب ← Downloads ← WireGuard configuration " +
                    "← فایل را بساز و متنش را اینجا بچسبان.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().height(130.dp),
                placeholder = { Text("vless://… یا متن فایل وایرگارد") },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    Prefs.setStr(key, text.trim())
                    toast(ctx, if (parsed != null)
                        "ذخیره شد ✅ ${parsed.name} · ${parsed.address}:${parsed.port}"
                    else "ذخیره شد، ولی کانفیگ خوانده نشد؛ متنش را بررسی کن")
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
    Text("این روش فقط DNS را عوض می‌کند؛ سایت فیلترشده باز نمی‌شود و ترافیک رمز نمی‌شود.",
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
fun DirectBody() {
    val fragment = prefBool("fragment_hello", false)
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("چطور کار می‌کند", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text("ترافیک مستقیم به خود سایت می‌رود و هستهٔ Xray ردّ فیلتر SNI را " +
                "می‌شکند. آی‌پی تو ایران می‌ماند؛ سایتی که آی‌پی ایران را تحریم کرده " +
                "باز نمی‌شود. برای آن، وارپ یا کانفیگ رایگان را بزن.",
                fontSize = 14.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("تکه‌تکه‌کردن ClientHello", Modifier.weight(1f), fontSize = 14.sp)
                Switch(fragment, { Prefs.setBool("fragment_hello", it) })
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
        "store" -> Text("از زبانهٔ «استور» پایین صفحه همهٔ روش‌ها را با دسته‌بندی ببین.",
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
                OutlinedButton(onClick = { openSub("aether") }) {
                    Text("اسکن سرور و کلید وارپ")
                }
            }
            OutlinedButton(onClick = { openSub("log") }) { Text("گزارش زنده") }
            Text("هسته‌ها: aether ${if (Aether.isInstalled(ctx)) "✅" else "❌"} · " +
                "Xray ${if (Xray.isInstalled(ctx)) "✅" else "❌"}",
                fontSize = 13.sp)
        }
    }
}

@Composable
fun StoreScreen(accent: Color, openDetail: (String) -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "head") {
            ScreenHeader("فروشگاه متدها")
            Text("هر روش با وضعیت واقعی‌اش: هسته‌های داخل برنامه همین حالا کار " +
                "می‌کنند؛ بقیه مسیر واقعی خودشان را دارند و صادقانه گفته شده.",
                fontSize = 13.5.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
        }
        Methods.categories.forEach { (catId, catTitle) ->
            val itemsInCat = Methods.all.filter { it.category == catId }
            if (itemsInCat.isNotEmpty()) {
                item(key = "cat_$catId") {
                    Text(catTitle, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                items(itemsInCat, key = { it.id }) { m ->
                    StoreRow(m) { openDetail(m.id) }
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun StoreRow(m: MethodDef, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val (status, size) = remember(m.id) {
        when (m.kind) {
            Kind.AETHER, Kind.AI, Kind.GAME -> {
                val f = File(ctx.applicationInfo.nativeLibraryDir, "libaether.so")
                (if (f.exists()) "نصب شده ✅" else "هسته نیست ❌") to f.length()
            }
            Kind.XRAY, Kind.POOL, Kind.AUTO, Kind.DIRECT -> {
                val f = File(ctx.applicationInfo.nativeLibraryDir, "libxray.so")
                (if (f.exists()) "نصب شده ✅" else "هسته نیست ❌") to f.length()
            }
            Kind.DNS, Kind.TOOL -> "داخل برنامه ✅" to 0L
            Kind.INFO -> "مسیر واقعی دارد" to 0L
        }
    }
    GlassCard(Modifier.fillMaxWidth().clickable { onClick() }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MethodGlyph(m, 44)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(m.fa, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(m.en, fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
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
fun AiScreen(accent: Color, openDetail: () -> Unit) {
    val ctx = LocalContext.current
    val start = useVpnStarter()
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val on = active == "ai" && state == ConnState.CONNECTED
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item(key = "head") {
            ScreenHeader(L("ai_title"))
            Text(L("ai_sub"),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
            Spacer(Modifier.height(8.dp))
            Orb(accent, if (active == "ai") state else ConnState.IDLE,
                if (on) L("disconnect") else L("connect")) {
                if (on || (active == "ai" && state == ConnState.CONNECTING)) stopVpn(ctx)
                else start("ai", "US")
            }
            Text(L("ai_note"), textAlign = TextAlign.Center, fontSize = 14.sp)
            if (on) ExitIpText()
        }
        item(key = "body") { AiBody(accent) }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun AiBody(accent: Color) {
    val route = prefStr("ai_method", "gool")
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(L("ai_route"), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            ChoiceChips(
                listOf("gool" to "وارپ در وارپ", "masque" to "ماسک",
                    "psiphon_gool" to "سایفون + وارپ"),
                route,
            ) { Prefs.setStr("ai_method", it) }
            Text("خروجی همیشه آمریکاست و با فیلتر واقعی هسته اعمال می‌شود.",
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
            Text("در این نسخه کل ترافیک از خروجی آمریکا می‌رود تا هیچ سرویس AI " +
                "آی‌پی ایران را نبیند؛ تیک‌ها برای تفکیک آینده ذخیره می‌شوند.",
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
        }
    }
}

@Composable
fun GameScreen(accent: Color, openDetail: () -> Unit) {
    val ctx = LocalContext.current
    val start = useVpnStarter()
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val on = active == "game" && state == ConnState.CONNECTED
    val scope = rememberCoroutineScope()
    var ping by remember { mutableStateOf("") }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item(key = "head") {
            ScreenHeader(L("game_title"))
            Text(L("game_sub"),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
            Spacer(Modifier.height(8.dp))
            Orb(Color(0xFFE53935), if (active == "game") state else ConnState.IDLE,
                if (on) L("disconnect") else L("connect")) {
                if (on || (active == "game" && state == ConnState.CONNECTING)) stopVpn(ctx)
                else start("game", Prefs.country)
            }
            Text(L("game_note"), textAlign = TextAlign.Center, fontSize = 14.sp)
            if (ping.isNotBlank()) Text(ping, fontWeight = FontWeight.SemiBold)
            OutlinedButton(onClick = {
                scope.launch {
                    ping = "در حال تست…"
                    val p = NetTools.pingThroughSocks(Prefs.localPort)
                    ping = if (p >= 0) "پینگ واقعی: $p ms"
                    else "اول وصل شو، بعد تست کن"
                }
            }) { Text("تست پینگ واقعی") }
        }
        item(key = "body") { GameBody() }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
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
                    "gool" to "وارپ در وارپ"),
                method,
            ) { Prefs.setStr("game_method", it) }
            Text("اسکن توربو و MTU پایین‌تر خودکار اعمال می‌شود تا پینگ و ریجستر " +
                "بهتر شود. تور و سایفون برای بازی نیستند.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
        }
    }
}
