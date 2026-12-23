package com.kurd.vpn

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** Only a real [A-Z]{2} code becomes a flag; anything else is 🌍. */
fun flagEmoji(code: String): String {
    val c = code.trim().uppercase()
    if (!c.matches(Regex("[A-Z]{2}"))) return "🌍"
    return String(Character.toChars(0x1F1E6 + (c[0] - 'A'))) +
        String(Character.toChars(0x1F1E6 + (c[1] - 'A')))
}

/** Persian country name for an exit-country code ("" / unknown = honest text). */
fun countryFaName(code: String): String {
    val c = code.trim().uppercase()
    if (!c.matches(Regex("[A-Z]{2}"))) return "کشور نامشخص"
    return CountryFa[c] ?: c
}

private val CountryFa = mapOf(
    "AT" to "اتریش", "AU" to "استرالیا", "BE" to "بلژیک", "BG" to "بلغارستان",
    "BR" to "برزیل", "CA" to "کانادا", "CH" to "سوئیس", "CZ" to "چک",
    "DE" to "آلمان", "DK" to "دانمارک", "EE" to "استونی", "ES" to "اسپانیا",
    "FI" to "فنلاند", "FR" to "فرانسه", "GB" to "انگلیس", "HR" to "کرواسی",
    "HU" to "مجارستان", "ID" to "اندونزی", "IE" to "ایرلند", "IN" to "هند",
    "IR" to "ایران", "IT" to "ایتالیا", "JP" to "ژاپن", "LT" to "لیتوانی",
    "LV" to "لتونی", "NL" to "هلند", "NO" to "نروژ", "PL" to "لهستان",
    "PT" to "پرتغال", "RO" to "رومانی", "RS" to "صربستان", "RU" to "روسیه",
    "SE" to "سوئد", "SG" to "سنگاپور", "SK" to "اسلواکی", "TR" to "ترکیه",
    "US" to "آمریکا",
)

fun fmtDuration(ms: Long): String {
    val sec = (ms / 1000).coerceAtLeast(0)
    val h = sec / 3600; val m = (sec % 3600) / 60; val ss = sec % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, ss)
    else String.format("%02d:%02d", m, ss)
}

/** Small pill button used for guide / single-test actions. */
@Composable
fun SmallChip(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(
                alpha = if (enabled) 0.10f else 0.04f))
            .border(1.dp, Color(0xFFFFB74D).copy(alpha = 0.30f),
                RoundedCornerShape(999.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(text, fontSize = 12.5.sp, maxLines = 1, softWrap = false,
            color = MaterialTheme.colorScheme.onSurface.copy(
                alpha = if (enabled) 1f else 0.45f))
    }
}

/** Text guide dialog for one protocol (guideFa, falling back to descFa). */
@Composable
fun GuideDialog(def: MethodDef, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("راهنمای ${def.fa}", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                def.guideFa.ifBlank { def.descFa },
                fontSize = 14.5.sp,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            Button(onClick = onClose) { Text("فهمیدم") }
        },
    )
}

/**
 * Connection clock: ticks once a second, only while really connected
 * (connectedSince > 0). Isolated so the tick recomposes nothing else.
 */
@Composable
fun ConnectedClock() {
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val since by VpnState.connectedSince.collectAsState()
    val live = (state == ConnState.CONNECTED || state == ConnState.PROXY) && since > 0L
    if (!live) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("⏱", fontSize = 20.sp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("مدت اتصال", fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                Text(
                    Methods.byId(active).fa, fontSize = 14.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(fmtDuration(now - since), fontSize = 22.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                    color = Color(0xFF2ECC71))
            }
        }
    }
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
    val startEx = useVpnStarterEx()
    val scope = rememberCoroutineScope()
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val detail by VpnState.detail.collectAsState()
    val isThis = active == def.id
    val country = prefStr("country", "")
    var showGuide by remember(def.id) { mutableStateOf(false) }
    var testing by remember(def.id) { mutableStateOf(false) }
    var cancelTest by remember(def.id) { mutableStateOf(false) }
    val lastTest = prefStr("test_result_${def.id}", "")
    if (showGuide) GuideDialog(def) { showGuide = false }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item(key = "head") {
            ScreenHeader(if (L.lang == "en") def.en else def.fa, back)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(def.en, fontSize = 14.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                    modifier = Modifier.weight(1f))
                SmallChip("؟ راهنما") { showGuide = true }
            }
            Spacer(Modifier.height(6.dp))
            Text(def.descFa, textAlign = TextAlign.Center, fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f))
            if (def.kind != Kind.INFO && def.kind != Kind.TOOL) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmallChip(
                        if (testing) "⏹ توقف تست" else "تست این روش",
                    ) {
                        if (testing) {
                            cancelTest = true
                        } else {
                            testing = true; cancelTest = false
                            scope.launch {
                                val prevSelected = Prefs.selectedMethod
                                val prevProxy = Prefs.proxyOnly
                                if (prevProxy) Prefs.setBool("proxy_only", false)
                                runOneTest(ctx, startEx, def, testTimeoutMs(def)) {
                                    cancelTest
                                }
                                stopVpn(ctx)
                                Prefs.setSelectedMethod(prevSelected)
                                if (prevProxy) Prefs.setBool("proxy_only", true)
                                testing = false
                            }
                        }
                    }
                    if (testing) {
                        Spacer(Modifier.width(10.dp))
                        Text("در حال تست واقعی…", fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onBackground
                                .copy(alpha = 0.7f))
                    }
                }
                if (lastTest.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(lastTest, fontSize = 13.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                        color = if (lastTest.startsWith("✅")) Color(0xFF66BB6A)
                            else Color(0xFFE57373))
                }
            }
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
    // Split tunnel is a tunnel setting: not shown for tools/info/DNS-only.
    if (def.kind != Kind.INFO && def.kind != Kind.TOOL && def.kind != Kind.DNS &&
        def.id != "dns_changer") {
        ModeChip(
            if (splitOn) "تقسیم تونل: روشن" else "همهٔ برنامه‌ها از تونل",
            splitOn,
        ) { openSub("split") }
    }
    // Country picker only where the exit country is really selectable:
    // the Psiphon family (Aethon has its own country field, AI is fixed US).
    if (def.id.startsWith("psiphon")) {
        GlassCard(Modifier.fillMaxWidth().clickable { openSub("countries") }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${flagEmoji(country)}  ${L("country")}",
                    Modifier.weight(1f), fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold)
                Text(
                    if (country.isBlank()) L("auto") else countryFaName(country),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                )
                Text("  ‹", fontSize = 20.sp)
            }
        }
        Text(L("country_note"), fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
    }
    when {
        // Pool box ONLY for the three pool methods; AUTO selectors and
        // everything else never show it.
        def.id in listOf("free", "argo", "mami") -> PoolBox(def)
        def.id == "aether_manual" -> AetherManualBody(openSub)
        def.id == "aethon_config" -> AethonBody()
        def.id == "dns_changer" -> DnsChangerBody()
        def.id == "dns_sanction" -> DnsBox(openSub)
        // Config box only for config methods (incl. the new sing-box ones).
        def.id in listOf("hysteria2", "tuic", "amneziawg") -> ConfigBox(def)
        def.kind == Kind.AETHER -> AetherSettings(def, openSub)
        def.kind == Kind.XRAY -> ConfigBox(def)
        def.kind == Kind.AUTO -> AutoBody(def)
        def.kind == Kind.DNS -> DnsBox(openSub)
        def.kind == Kind.AI -> AiBody(accent)
        def.kind == Kind.GAME -> GameBody()
        def.kind == Kind.DIRECT -> DirectBody(def)
        def.kind == Kind.TOOL -> ToolBody(def, accent, openSub)
        def.kind == Kind.INFO -> InfoBody(def, openSub)
        else -> AutoBody(def)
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
    val isPsiphon = def.id.startsWith("psiphon")
    // MASQUE-carrier methods are the only ones where H2/fragment apply.
    val masqueCarrier = def.id in listOf(
        "masque", "gool", "mim", "smart", "psiphon", "psiphon_masque",
        "tor", "tor_masque")
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("تنظیمات این روش", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(L("scan"), fontSize = 14.sp)
            ChoiceChips(
                listOf("turbo" to "توربو", "balanced" to L("balanced"),
                    "thorough" to "کامل", "verified" to "مطمئن",
                    "ironclad" to "آهنین"), scan,
            ) { Prefs.setStr("scan_mode", it) }
            if (isPsiphon) {
                Text("حمل‌ونقل سایفون", fontSize = 14.sp)
                ChoiceChips(
                    listOf("auto" to "خودکار", "cdn" to "CDN", "direct" to "مستقیم"),
                    transport,
                ) { Prefs.setStr("psiphon_transport", it) }
            }
            if (masqueCarrier) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("ماسک روی HTTP/2", fontSize = 14.sp)
                        Text("وقتی QUIC بسته است", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    }
                    Switch(h2, { Prefs.setBool("masque_h2", it) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("تکه‌تکه‌کردن ClientHello", fontSize = 14.sp)
                        Text("فقط همراه ماسک روی HTTP/2 کار می‌کند", fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    }
                    Switch(fragment, { Prefs.setBool("fragment_hello", it) })
                }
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

/** AUTO selectors (quick/scout/flux/mae): explanation only, no pool box. */
@Composable
fun AutoBody(def: MethodDef) {
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("چطور کار می‌کند", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(def.descFa, fontSize = 14.sp)
            Text("این روش خودش راه سالم را روی اینترنت تو واقعی تست و انتخاب " +
                "می‌کند؛ استخر کانفیگ جدا ندارد. برای تست دستی همهٔ روش‌ها " +
                "از دکمهٔ «تست همه» در صفحهٔ پروتکل‌ها استفاده کن.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
        }
    }
}

/**
 * Aether manual entry (like every other method: orb on/off on top of the
 * detail page, then these two buttons). Config creation + WARP key live
 * in Settings.kt; here we only navigate: "aether" = existing manual page,
 * "aether_configs" = saved configs.
 */
@Composable
fun AetherManualBody(openSub: (String) -> Unit) {
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("کانفیگ دستی Aether", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text("یک بار کانفیگ خوب بساز و ذخیره کن، بعد با دکمهٔ بالا با همان " +
                "وصل شو. هر کانفیگی که بسازی ذخیره می‌ماند.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { openSub("aether") },
                    modifier = Modifier.weight(1f).height(50.dp)) {
                    Text("ساخت کانفیگ", fontSize = 15.sp, maxLines = 1)
                }
                OutlinedButton(onClick = { openSub("aether_configs") },
                    modifier = Modifier.weight(1f).height(50.dp)) {
                    Text("کانفیگ‌ها", fontSize = 15.sp, maxLines = 1)
                }
            }
        }
    }
}

/**
 * Aethon-style configuration section: connection mode, protocol (incl.
 * Psiphon/Tor chains), Psiphon transport + exit country (only for Psiphon
 * protocols), scan mode. Saved in the aethon_* pref keys.
 */
@Composable
fun AethonBody() {
    var open by remember { mutableStateOf(true) }
    val mode = prefStr("aethon_mode", "vpn")
    val proto = prefStr("aethon_protocol", "masque")
    val transport = prefStr("aethon_psiphon_transport", "auto")
    val country = prefStr("aethon_country", "")
    val scan = prefStr("aethon_scan", "balanced")
    val isPsiphon = proto.startsWith("psiphon")
    Button(onClick = { open = !open },
        modifier = Modifier.fillMaxWidth().height(50.dp)) {
        Text(if (open) "پیکربندی‌ها ‹" else "پیکربندی‌ها", fontSize = 15.sp)
    }
    if (open) {
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("حالت اتصال", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                ChoiceChips(
                    listOf("vpn" to "دستگاه VPN (تونل کامل)",
                        "proxy" to "پروکسی (بدون کلید VPN)"),
                    mode,
                ) { Prefs.setStr("aethon_mode", it) }
                if (mode == "proxy") Text(
                    "در حالت پروکسی فقط برنامه‌هایی که پروکسی محلی را بگیرند از " +
                        "تونل رد می‌شوند؛ کلید VPN نمی‌آید.",
                    fontSize = 12.5.sp,
                    color = Color(0xFFFFC107))
                Text("پروتکل", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                ChoiceChips(
                    listOf(
                        "masque" to "MASQUE",
                        "wg" to "WireGuard",
                        "gool" to "gool / وارپ در وارپ (WIW)",
                        "mim" to "MIM (ماسک در ماسک)",
                        "psiphon_wg" to "سایفون + WireGuard",
                        "psiphon_gool" to "سایفون + gool",
                        "psiphon_masque" to "سایفون + MASQUE",
                        "tor_wg" to "تور + WireGuard",
                        "tor_gool" to "تور + gool",
                        "tor_masque" to "تور + MASQUE",
                    ),
                    proto,
                ) { Prefs.setStr("aethon_protocol", it) }
                if (isPsiphon) {
                    Text("حمل‌ونقل سایفون", fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp)
                    ChoiceChips(
                        listOf("auto" to "خودکار", "cdn" to "CDN",
                            "direct" to "مستقیم"),
                        transport,
                    ) { Prefs.setStr("aethon_psiphon_transport", it) }
                    Text("کشور خروجی", fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp)
                    ChoiceChips(
                        listOf("" to "خودکار") + Catalog.countries
                            .filter { it.first.isNotBlank() }
                            .map { it.first to "${flagEmoji(it.first)} ${countryFaName(it.first)}" },
                        country,
                    ) { Prefs.setStr("aethon_country", it) }
                } else {
                    Text("کشور خروجی در این پروتکل انتخابی نیست؛ خروجی نزدیک " +
                        "مکان واقعی است و بعد از اتصال نشان داده می‌شود. برای " +
                        "کشور مشخص، پروتکل سایفون را انتخاب کن.",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                }
                Text("حالت اسکن", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                ChoiceChips(
                    listOf("turbo" to "توربو", "balanced" to "متعادل",
                        "thorough" to "کامل", "verified" to "مطمئن",
                        "ironclad" to "آهنین"),
                    scan,
                ) { Prefs.setStr("aethon_scan", it) }
            }
        }
    }
}

/** DNS changer body: primary/secondary fields + real ping test for each. */
@Composable
fun DnsChangerBody() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var primary by remember {
        mutableStateOf(Prefs.str("dns_changer_primary", "1.1.1.1"))
    }
    var secondary by remember {
        mutableStateOf(Prefs.str("dns_changer_secondary", "1.0.0.1"))
    }
    var pingPrimary by remember { mutableStateOf("") }
    var pingSecondary by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (Prefs.str("dns_changer_primary", "").isBlank())
            Prefs.setStr("dns_changer_primary", primary.trim())
        if (Prefs.str("dns_changer_secondary", "").isBlank())
            Prefs.setStr("dns_changer_secondary", secondary.trim())
    }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("سرورهای DNS", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text("فقط DNS گوشی عوض می‌شود؛ آی‌پی و کشور عوض نمی‌شود و سایت " +
                "فیلترشده باز نمی‌شود.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
            ChoiceChips(
                listOf("cf" to "Cloudflare", "gg" to "Google", "q9" to "Quad9"),
                when (primary) {
                    "1.1.1.1" -> "cf"; "8.8.8.8" -> "gg"; "9.9.9.9" -> "q9"
                    else -> ""
                },
            ) {
                when (it) {
                    "cf" -> { primary = "1.1.1.1"; secondary = "1.0.0.1" }
                    "gg" -> { primary = "8.8.8.8"; secondary = "8.8.4.4" }
                    else -> { primary = "9.9.9.9"; secondary = "149.112.112.112" }
                }
            }
            Text("DNS بالا (اصلی)", fontSize = 14.sp)
            OutlinedTextField(primary, { primary = it },
                Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("1.1.1.1") })
            if (pingPrimary.isNotBlank()) Text(pingPrimary, fontSize = 13.sp)
            Text("DNS پایین (دوم)", fontSize = 14.sp)
            OutlinedTextField(secondary, { secondary = it },
                Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("1.0.0.1") })
            if (pingSecondary.isNotBlank()) Text(pingSecondary, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    Prefs.setStr("dns_changer_primary", primary.trim())
                    Prefs.setStr("dns_changer_secondary", secondary.trim())
                    toast(ctx, L("save"))
                }) { Text("ذخیره") }
                OutlinedButton(enabled = !testing, onClick = {
                    testing = true
                    pingPrimary = "در حال تست…"; pingSecondary = "در حال تست…"
                    scope.launch {
                        val p1 = NetTools.dnsTest(primary.trim())
                        pingPrimary = if (p1 >= 0) "پینگ واقعی DNS بالا: $p1 ms"
                            else "DNS بالا جواب نداد"
                        val p2 = NetTools.dnsTest(secondary.trim())
                        pingSecondary = if (p2 >= 0) "پینگ واقعی DNS پایین: $p2 ms"
                            else "DNS پایین جواب نداد"
                        testing = false
                    }
                }) { Text(if (testing) "در حال تست…" else "تست پینگ هر دو") }
            }
        }
    }
}

/**
 * Real speed test through the tunnel (NetTools.speedTest on the local
 * SOCKS port): download/upload result + testing state. Disabled with an
 * honest hint while not connected.
 */
@Composable
fun SpeedTestCard() {
    val scope = rememberCoroutineScope()
    val state by VpnState.state.collectAsState()
    val live = state == ConnState.CONNECTED || state == ConnState.PROXY
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("تست سرعت واقعی", fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp)
                    Text(
                        if (live) "از داخل تونل فعلی اندازه گرفته می‌شود."
                        else "وصل نیستی؛ سرعت اینترنت مستقیم اندازه گرفته می‌شود.",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                }
                Button(enabled = !testing, onClick = {
                    testing = true; result = "در حال تست سرعت…"
                    scope.launch {
                        // speedTest: (downloadBps, uploadBps) bits/sec,
                        // 0 = that leg failed; port 0 = direct.
                        val r = NetTools.speedTest(
                            if (live) Prefs.localPort else 0)
                        fun leg(bps: Long) = if (bps <= 0L) "جواب نداد"
                            else "${String.format("%.1f", bps / 1e6)} Mbps " +
                                "(${fmtSpeed(bps / 8)})"
                        result = if (r.first <= 0L && r.second <= 0L)
                            "تست سرعت جواب نداد؛ اتصال را بررسی کن."
                        else "↓ دانلود: ${leg(r.first)} · ↑ آپلود: ${leg(r.second)}"
                        testing = false
                    }
                }) { Text(if (testing) "در حال تست…" else "تست سرعت") }
            }
            if (result.isNotBlank()) Text(result, fontSize = 14.sp)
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
                    "hysteria2" -> "کانفیگ Hysteria2"
                    "tuic" -> "کانفیگ TUIC"
                    "amneziawg" -> "کانفیگ AmneziaWG"
                    "mullvad" -> "فایل وایرگارد مولواد"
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
                placeholder = {
                    Text(when (def.id) {
                        "hysteria2" -> "hysteria2://…"
                        "tuic" -> "tuic://…"
                        "amneziawg" -> "متن کانفیگ AmneziaWG (با پارامترهای Jc/S1/H1…)"
                        "outline" -> "ss://…"
                        else -> "vless://… / vmess://… / trojan://… / ss://… یا متن فایل وایرگارد"
                    })
                },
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
            // Engine choice only where both engines can really run it.
            if (def.id in listOf("studio", "singbox", "private")) {
                Text("موتور این کانفیگ", fontSize = 14.sp)
                ChoiceChips(
                    listOf("" to "خودکار", "xray" to "Xray", "singbox" to "sing-box"),
                    engineChoice,
                ) { Prefs.setStr("engine_${def.id}", it) }
                Text("TUIC و AnyTLS و Hysteria2 خودکار با sing-box وصل می‌شوند.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            } else if (def.id in listOf("hysteria2", "tuic")) {
                Text("این پروتکل با هستهٔ sing-box وصل می‌شود؛ UDP لازم دارد.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            } else if (def.id == "amneziawg") {
                Text("پارامترهای مبهم‌سازی آمنزیا (Jc/Jmin/Jmax و S1 تا S4 و " +
                    "H1 تا H4) باید دقیقاً مثل سرور باشد.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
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
                    val sanctionIps = DnsList.filter { it.note.contains("ضدتحریم") }.map { it.ip }.toSet()
                    val best = pings.filter { it.value >= 0 && it.key in sanctionIps }.minByOrNull { it.value }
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
            SpeedTestCard()
            OutlinedButton(onClick = { openSub("log") }) { Text("گزارش زنده") }
            Text("هسته‌ها: aether ${if (Aether.isInstalled(ctx)) "✅" else "❌"} · " +
                "Xray ${if (Xray.isInstalled(ctx)) "✅" else "❌"} · " +
                "sing-box ${if (SingBox.isInstalled(ctx)) "✅" else "❌"}",
                fontSize = 13.sp)
        }
    }
}

/**
 * Fast protocol test engine (v6).
 *
 * Same-mechanism duplicates are not re-tested: their result is copied from
 * the representative (warp=wg, argo/mami=free pool, ai/game ride psiphon_wg
 * / wg, iran_config = sni+dns). AUTO selectors are not tested either; they
 * get the best tested method written on their card. Each representative
 * gets a short cap (<=15s, test_mode extra for a fast connect) and the
 * whole run has a hard ~110s budget, so "test all" always ends within
 * about two minutes. Ping in the result is the real measured ping.
 */
private val TestDuplicates = mapOf(
    "warp" to "wg",
    "argo" to "free",
    "mami" to "free",
    "ai" to "psiphon_wg",
    "game" to "wg",
    "iran_config" to "sni",
)
private val TestSelectors = listOf("quick", "scout", "flux", "mae", "smart")
private val ConfigMethodIds = listOf(
    "studio", "singbox", "outline", "private", "proton", "windscribe",
    "mullvad", "hysteria2", "tuic", "amneziawg")

/** Representatives in priority order (most likely to work first). */
private val TestOrder = listOf(
    "wg", "masque", "psiphon_wg", "gool", "free", "dns_sanction",
    "dns_changer", "sni", "direct", "wiw", "mim", "psiphon",
    "psiphon_masque", "tor_wg", "tor", "tor_masque", "aether_manual",
    "aethon_config") + ConfigMethodIds

fun testTimeoutMs(def: MethodDef): Long = when {
    def.id.startsWith("psiphon") || def.id.startsWith("tor") -> 15_000L
    def.id in listOf("free", "argo", "mami") -> 15_000L
    def.kind == Kind.DNS || def.kind == Kind.DIRECT ||
        def.id == "dns_changer" -> 8_000L
    def.id in ConfigMethodIds -> 10_000L
    else -> 12_000L
}

private fun hasConfig(def: MethodDef): Boolean =
    Prefs.str("config_${def.id}", "").isNotBlank() ||
        (def.id == "studio" && Prefs.str("config_studio", "").isNotBlank())

/**
 * Really connect one method in test_mode and report honestly.
 * Saves test_result_<id>; caller restores selection/proxy afterwards.
 */
suspend fun runOneTest(
    ctx: Context,
    startEx: (String, String, Boolean) -> Unit,
    def: MethodDef,
    timeoutMs: Long,
    cancelled: () -> Boolean,
): String {
    fun save(r: String): String {
        Prefs.setStr("test_result_${def.id}", r)
        return r
    }
    if (def.kind == Kind.INFO || def.kind == Kind.TOOL)
        return save("⏭ تست اتصال ندارد")
    if (def.id in ConfigMethodIds && !hasConfig(def))
        return save("⏭ کانفیگ ندارد")
    stopVpn(ctx)
    var idleWait = 0L
    while (VpnState.state.value != ConnState.IDLE && idleWait < 3_000L &&
        !cancelled()) {
        delay(200); idleWait += 200
    }
    if (cancelled()) return save("⏹ تست متوقف شد")
    val country = if (def.id == "aethon_config")
        Prefs.str("aethon_country", "") else Prefs.country
    startEx(def.id, country, true)
    val deadline = System.currentTimeMillis() + timeoutMs
    var result = ""
    while (System.currentTimeMillis() < deadline && !cancelled()) {
        delay(250)
        val st = VpnState.state.value
        if (VpnState.activeMethod.value != def.id) continue
        when (st) {
            ConnState.CONNECTED -> {
                var ping = VpnState.ping.value
                if (ping < 0) {
                    ping = withTimeoutOrNull(3_000L) {
                        NetTools.pingThroughSocks(Prefs.localPort)
                    } ?: -1L
                }
                val ip = VpnState.exitIp.value
                result = "✅ وصل شد" +
                    (if (ping >= 0) " · پینگ ${ping}ms" else "") +
                    (if (ip.isNotBlank())
                        " · ${flagEmoji(VpnState.exitCountry.value)} $ip" else "")
                break
            }
            ConnState.PROXY -> {
                result = "❌ فقط پروکسی محلی شد، تونل کامل نشد"
                break
            }
            ConnState.ERROR -> {
                result = "❌ وصل نشد: " + VpnState.detail.value.take(80)
                break
            }
            else -> Unit
        }
    }
    if (result.isEmpty()) result = if (cancelled()) "⏹ تست متوقف شد"
        else "❌ در ${timeoutMs / 1000} ثانیه وصل نشد"
    stopVpn(ctx)
    return save(result)
}

/**
 * Best full-tunnel method from saved test results (lowest real ping),
 * or null. DNS/direct/selectors never win auto-connect.
 */
fun bestTestedMethod(): MethodDef? {
    val pingRe = Regex("پینگ (\\d+)ms")
    return Methods.all
        .filter { it.id !in TestSelectors && it.id !in TestDuplicates.keys }
        .filter {
            it.kind == Kind.AETHER || it.kind == Kind.XRAY ||
                it.kind == Kind.POOL || it.id == "aethon_config" ||
                it.id in ConfigMethodIds
        }
        .mapNotNull { m ->
            val r = Prefs.str("test_result_${m.id}", "")
            if (!r.startsWith("✅")) null
            else m to (pingRe.find(r)?.groupValues?.get(1)?.toLongOrNull()
                ?: 9_999L)
        }
        .minByOrNull { it.second }?.first
}

/**
 * Protocols tab: auto-connect switch + connection clock on top, fast
 * "test all" (<= ~2 min, progress + stop, result on every card), then
 * every method categorized. Tapping a card selects it and returns Home;
 * the small test/guide chips on each card act without selecting.
 */
@Composable
fun ProtocolsScreen(accent: Color, goHome: () -> Unit, openSub: (String) -> Unit) {
    val ctx = LocalContext.current
    val start = useVpnStarter()
    val startEx = useVpnStarterEx()
    val scope = rememberCoroutineScope()
    val selectedPref = prefStr("selected_method", "")
    val methodPref = prefStr("method", "masque")
    val selectedId = selectedPref.ifBlank { methodPref }
    val autoConnect = prefBool("auto_connect", false)
    var testing by remember { mutableStateOf(false) }
    var testingId by remember { mutableStateOf("") }
    var testProgress by remember { mutableStateOf("") }
    var testDone by remember { mutableStateOf(0) }
    var testTotal by remember { mutableStateOf(0) }
    var cancelTest by remember { mutableStateOf(false) }
    var guideFor by remember { mutableStateOf<MethodDef?>(null) }
    val results = remember { mutableStateMapOf<String, String>() }
    guideFor?.let { GuideDialog(it) { guideFor = null } }

    // Fast test-all; optionally connect the winner afterwards (auto-connect).
    fun launchTestAll(connectBestAfter: Boolean) {
        if (testing) return
        testing = true; cancelTest = false
        scope.launch {
            val prevSelected = Prefs.selectedMethod
            val prevProxy = Prefs.proxyOnly
            if (prevProxy) Prefs.setBool("proxy_only", false)
            val reps = TestOrder.mapNotNull { id ->
                Methods.all.firstOrNull { it.id == id }
            }.filter { it.kind != Kind.INFO && it.kind != Kind.TOOL }
            testTotal = reps.size; testDone = 0
            val budgetEnd = System.currentTimeMillis() + 110_000L
            for (m in reps) {
                if (cancelTest) break
                testDone++
                testingId = m.id
                val remaining = budgetEnd - System.currentTimeMillis()
                if (remaining < 4_000L) {
                    val r = "⏭ به سقف زمانی تست (۲ دقیقه) رسید"
                    results[m.id] = r
                    Prefs.setStr("test_result_${m.id}", r)
                    continue
                }
                testProgress = "تست $testDone از ${reps.size}: ${m.fa}…"
                results[m.id] = runOneTest(
                    ctx, startEx, m,
                    minOf(testTimeoutMs(m), remaining),
                ) { cancelTest }
            }
            testingId = ""
            // Copy results to same-mechanism duplicates (no re-test).
            TestDuplicates.forEach { (dup, rep) ->
                val r = results[rep] ?: Prefs.str("test_result_$rep", "")
                if (r.isNotBlank()) {
                    val copied = r + " (هم‌مکانیزم با ${Methods.byId(rep).fa})"
                    results[dup] = copied
                    Prefs.setStr("test_result_$dup", copied)
                }
            }
            Methods.all.filter {
                it.id in ConfigMethodIds && it.kind == Kind.INFO
            }.forEach { m ->
                val r = "⏭ هستهٔ خودش داخل برنامه نیست؛ کانفیگ فقط نگه داشته می‌شود"
                results[m.id] = r
                Prefs.setStr("test_result_${m.id}", r)
            }
            val best = bestTestedMethod()
            TestSelectors.forEach { id ->
                val r = if (best != null)
                    "⏭ انتخاب‌گر است؛ بهترین روش تست‌شده: ${best.fa}"
                else "⏭ انتخاب‌گر است؛ روش سالمی در تست پیدا نشد"
                results[id] = r
                Prefs.setStr("test_result_$id", r)
            }
            if (best != null && !cancelTest)
                Prefs.setStr("last_method", best.id)
            stopVpn(ctx)
            Prefs.setSelectedMethod(prevSelected)
            if (prevProxy) Prefs.setBool("proxy_only", true)
            testProgress = when {
                cancelTest -> "تست متوقف شد؛ اتصال قطع است."
                connectBestAfter && best != null ->
                    "بهترین روش: ${best.fa}؛ در حال اتصال…"
                connectBestAfter ->
                    "روش سالمی پیدا نشد؛ اتصال خودکار خاموش شد."
                else -> "تست همه تمام شد؛ نتیجه روی هر کارت نوشته شده."
            }
            testing = false
            if (connectBestAfter && !cancelTest) {
                if (best != null) {
                    Prefs.setSelectedMethod(best.id)
                    Prefs.setStr("last_method", best.id)
                    start(best.id, if (best.id == "aethon_config")
                        Prefs.str("aethon_country", "") else Prefs.country)
                    goHome()
                } else {
                    Prefs.setBool("auto_connect", false)
                    toast(ctx, "روش سالمی برای اتصال خودکار پیدا نشد")
                }
            }
        }
    }

    fun launchSingleTest(m: MethodDef) {
        if (testing) return
        testing = true; cancelTest = false
        testTotal = 1; testDone = 0; testingId = m.id
        testProgress = "تست ${m.fa}…"
        scope.launch {
            val prevSelected = Prefs.selectedMethod
            val prevProxy = Prefs.proxyOnly
            if (prevProxy) Prefs.setBool("proxy_only", false)
            results[m.id] = runOneTest(ctx, startEx, m, testTimeoutMs(m)) {
                cancelTest
            }
            testDone = 1; testingId = ""
            stopVpn(ctx)
            Prefs.setSelectedMethod(prevSelected)
            if (prevProxy) Prefs.setBool("proxy_only", true)
            testProgress = if (cancelTest) "تست متوقف شد."
                else "تست ${m.fa} تمام شد."
            testing = false
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "head") {
            ScreenHeader(L("protocols"))
            // Auto-connect: best method for this network, from test
            // results / network memory (last_method); tests first if
            // there is no memory yet. Turning it off disconnects.
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("اتصال خودکار", fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp)
                        Text("بهترین روش برای اینترنت تو را پیدا و وصل می‌کند.",
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.65f))
                    }
                    Switch(autoConnect, { on ->
                        Prefs.setBool("auto_connect", on)
                        if (!on) {
                            cancelTest = true
                            stopVpn(ctx)
                        } else if (!testing) {
                            val best = bestTestedMethod()
                            val memory = Methods.all.firstOrNull {
                                it.id == Prefs.str("last_method", "")
                            }?.takeIf {
                                it.kind == Kind.AETHER || it.kind == Kind.XRAY ||
                                    it.kind == Kind.POOL ||
                                    it.id == "aethon_config" ||
                                    it.id in ConfigMethodIds
                            }
                            val pick = best ?: memory
                            if (pick != null) {
                                Prefs.setSelectedMethod(pick.id)
                                Prefs.setStr("last_method", pick.id)
                                toast(ctx, "اتصال خودکار: ${pick.fa}")
                                start(pick.id, if (pick.id == "aethon_config")
                                    Prefs.str("aethon_country", "")
                                    else Prefs.country)
                                goHome()
                            } else {
                                toast(ctx, "اول روش‌ها را سریع تست می‌کنم…")
                                launchTestAll(connectBestAfter = true)
                            }
                        }
                    })
                }
            }
            Spacer(Modifier.height(10.dp))
            ConnectedClock()
            Spacer(Modifier.height(10.dp))
            Text("یک روش را انتخاب کن؛ روی خانه می‌نشیند و دکمهٔ بزرگ K همان را " +
                "وصل و قطع می‌کند. وضعیت هر هسته واقعی است.",
                fontSize = 13.5.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
            Spacer(Modifier.height(10.dp))
            if (!testing) {
                Button(onClick = { launchTestAll(connectBestAfter = false) },
                    modifier = Modifier.fillMaxWidth().height(50.dp)) {
                    Text("تست همهٔ پروتکل‌ها (سریع، حداکثر ۲ دقیقه)",
                        fontSize = 15.sp)
                }
            } else {
                OutlinedButton(onClick = { cancelTest = true },
                    modifier = Modifier.fillMaxWidth().height(50.dp)) {
                    Text("توقف تست", fontSize = 15.sp)
                }
                if (testTotal > 0) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = {
                            if (testTotal == 0) 0f
                            else testDone.toFloat() / testTotal.toFloat()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (testProgress.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(testProgress, fontSize = 13.5.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f))
                if (testing) Text(
                    "تست‌ها واقعی و پشت سر هم‌اند؛ روش‌های هم‌مکانیزم دوباره " +
                        "تست نمی‌شوند تا کل تست از ۲ دقیقه بیشتر نشود.",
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
                    StoreRow(
                        m, selected = m.id == selectedId,
                        testResult = results[m.id]
                            ?: Prefs.str("test_result_${m.id}", ""),
                        testingThis = testing && testingId == m.id,
                        onTest = if (m.kind != Kind.INFO && m.kind != Kind.TOOL)
                            ({ launchSingleTest(m) }) else null,
                        onGuide = { guideFor = m },
                    ) {
                        if (testing) return@StoreRow
                        // Every method (incl. aether_manual) enters the
                        // same way: select it, Home orb connects it, its
                        // own page holds its buttons/settings.
                        Prefs.setSelectedMethod(m.id)
                        goHome()
                    }
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun StoreRow(
    m: MethodDef,
    selected: Boolean = false,
    testResult: String = "",
    testingThis: Boolean = false,
    onTest: (() -> Unit)? = null,
    onGuide: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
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
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MethodGlyph(m, 52)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(m.fa, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(m.en, fontSize = 12.5.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
                if (selected) Box(
                    Modifier.size(30.dp).clip(CircleShape)
                        .background(Color(0xFFFFB300)),
                    contentAlignment = Alignment.Center,
                ) { Text("✓", color = Color.Black, fontWeight = FontWeight.Bold,
                    fontSize = 17.sp) }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(status, fontSize = 13.sp, maxLines = 1,
                        softWrap = false)
                    if (size > 0) Text(fmtBytes(size), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
            }
            if (testResult.isNotBlank() || testingThis) {
                Spacer(Modifier.height(8.dp))
                Text(
                    if (testingThis) "در حال تست واقعی…" else testResult,
                    fontSize = 12.5.sp,
                    color = when {
                        testingThis -> Color(0xFFFFC107)
                        testResult.startsWith("✅") -> Color(0xFF66BB6A)
                        testResult.startsWith("⏭") ->
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        else -> Color(0xFFE57373)
                    },
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onTest != null) SmallChip(
                    if (testingThis) "در حال تست…" else "تست",
                    enabled = !testingThis,
                ) { onTest() }
                if (onGuide != null) SmallChip("؟ راهنما") { onGuide() }
            }
        }
    }
}

/**
 * Country picker (only reached from Psiphon methods, where the exit
 * country is real). "Ping all" measures a real TCP ping to a test server
 * in each country (that country's Google host) in parallel and saves it
 * as country_ping_<CC>; it is honestly NOT the Psiphon ping, which is
 * only known after connecting.
 */
@Composable
fun CountryScreen(back: () -> Unit) {
    val selected = prefStr("country", "")
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    val pings = remember {
        mutableStateMapOf<String, Long>().apply {
            Catalog.countries.forEach { (code, _) ->
                if (code.isNotBlank()) {
                    val v = Prefs.long("country_ping_$code", -2L)
                    if (v != -2L) put(code, v)
                }
            }
        }
    }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "head") {
            ScreenHeader(L("country"), back)
            Text(L("country_note"), fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
            Spacer(Modifier.height(10.dp))
            Button(enabled = !testing, onClick = {
                testing = true
                scope.launch {
                    val codes = Catalog.countries.map { it.first }
                        .filter { it.isNotBlank() }
                    val found = withContext(Dispatchers.IO) {
                        codes.map { code ->
                            async {
                                code to Pool.tcpPing(
                                    countryTestHost(code), 443, 3_000)
                            }
                        }.awaitAll()
                    }
                    found.forEach { (code, ms) ->
                        pings[code] = ms
                        Prefs.setLong("country_ping_$code", ms)
                    }
                    testing = false
                }
            }, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text(
                    if (testing) "در حال تست پینگ کشورها…"
                    else "تست پینگ همهٔ کشورها",
                    fontSize = 15.sp)
            }
            Spacer(Modifier.height(6.dp))
            Text("پینگ واقعی به سرور تست همان کشور است (گوگل همان کشور)، " +
                "نه پینگ خود سایفون؛ پینگ واقعی سایفون فقط بعد از اتصال " +
                "معلوم می‌شود.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
        }
        items(Catalog.countries, key = { it.first }) { (code, name) ->
            val sel = selected == code
            GlassCard(Modifier.fillMaxWidth().clickable {
                Prefs.setStr("country", code); back()
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${flagEmoji(code)}  " +
                            if (code.isBlank()) L("auto")
                            else countryFaName(code),
                        Modifier.weight(1f), fontSize = 16.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (code.isNotBlank()) {
                        val p = pings[code]
                        Text(
                            when {
                                testing && p == null -> "…"
                                p == null -> ""
                                p < 0 -> "جواب نداد"
                                else -> "$p ms"
                            },
                            fontSize = 13.5.sp, maxLines = 1, softWrap = false,
                            color = if (p != null && p >= 0) Color(0xFF66BB6A)
                                else Color(0xFFE57373),
                        )
                    }
                    if (sel) Text("  ✅")
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

/** Real per-country test host (that country's Google domain, port 443). */
private fun countryTestHost(code: String): String = when (code.uppercase()) {
    "AU" -> "www.google.com.au"
    "BR" -> "www.google.com.br"
    "GB" -> "www.google.co.uk"
    "ID" -> "www.google.co.id"
    "IN" -> "www.google.co.in"
    "JP" -> "www.google.co.jp"
    "SG" -> "www.google.com.sg"
    "TR" -> "www.google.com.tr"
    "US", "IR" -> "www.google.com"
    else -> "www.google.${code.lowercase()}"
}

@Composable
fun AiBody(accent: Color) {
    val route = prefStr("ai_method", "psiphon_wg")
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(L("ai_route"), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            ChoiceChips(
                listOf("psiphon_wg" to "سایفون + وایرگارد (آمریکا)",
                    "psiphon_wgmasque" to "سایفون + وایرگارد روی ماسک (آمریکا)",
                    "psiphon_masque" to "سایفون + ماسک (آمریکا)"),
                route,
            ) { Prefs.setStr("ai_method", it) }
            Text("فقط سایفون خروجی آمریکا را می‌دهد و قبل از «متصل» اثبات " +
                "می‌شود؛ اگر خروجی آمریکا نبود، اتصال قبول نمی‌شود. وارپ " +
                "تنها کشور آمریکا را نمی‌دهد، برای همین اینجا نیست.",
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
