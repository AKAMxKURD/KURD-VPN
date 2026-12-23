package com.kurd.vpn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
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
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.MethodDef
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Pool
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.SingBox
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.core.Xray
import com.kurd.vpn.ui.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * v6.1.0 protocols + Aether screens.
 *
 * Model contract (applied by the model team): [MethodDef] carries
 * group:String, hasConfig:Boolean, hasSettings:Boolean, countries:Boolean.
 * Aether methods collect under the "Aether" group; aether_manual and
 * aethon_config are their own entries; store/tools and non-connecting INFO
 * entries are gone from the catalog (filtered here too, defensively).
 * This file only reads that contract — it never invents a method.
 */

// tr(fa, en, ckb) is the shared three-language helper from MainActivity.kt.

/** Method display name: en name in English, fa name otherwise (no ckb field). */
fun methodName(def: MethodDef): String = if (L.lang == "en") def.en else def.fa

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

// ---------------------------------------------------------------------------
// 3D glass pieces (Aimobix/MLM feel, cheap: one gradient + one shadow,
// selection colour animates, press scales a touch — no blur, no lag).
// ---------------------------------------------------------------------------

private val GlassShape = RoundedCornerShape(22.dp)
private val Gold = Color(0xFFFFB74D)

@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val surface = MaterialTheme.colorScheme.surface
    val top by animateColorAsState(
        if (selected) Color(0xFF3A2812) else surface.copy(alpha = 0.96f),
        tween(220), label = "glassTop")
    val bottom by animateColorAsState(
        if (selected) Color(0xFF241708) else surface.copy(alpha = 0.72f),
        tween(220), label = "glassBottom")
    val edge by animateColorAsState(
        if (selected) Gold else Gold.copy(alpha = 0.16f),
        tween(220), label = "glassEdge")
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var m = modifier
        .shadow(if (selected) 10.dp else 5.dp, GlassShape, clip = false)
        .graphicsLayer {
            val s = if (pressed && onClick != null) 0.975f else 1f
            scaleX = s; scaleY = s
        }
        .clip(GlassShape)
        .background(Brush.verticalGradient(listOf(top, bottom)))
        .border(if (selected) 1.5.dp else 1.dp, edge, GlassShape)
    if (onClick != null) {
        m = m.clickable(interactionSource = interaction, indication = null) {
            onClick()
        }
    }
    Box(m.padding(14.dp)) { content() }
}

/** Small pill button (test / guide / settings on a tile). */
@Composable
fun SmallChip(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(999.dp))
            .background(Brush.verticalGradient(listOf(
                MaterialTheme.colorScheme.onSurface.copy(
                    alpha = if (enabled) 0.14f else 0.05f),
                MaterialTheme.colorScheme.onSurface.copy(
                    alpha = if (enabled) 0.07f else 0.03f))))
            .border(1.dp, Gold.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(text, fontSize = 12.sp, maxLines = 1, softWrap = false,
            color = MaterialTheme.colorScheme.onSurface.copy(
                alpha = if (enabled) 1f else 0.45f))
    }
}

/**
 * Ping badge: success = green with the real number, failure = red 0,
 * never tested = grey dash, testing = amber dots. Numbers stay LTR.
 */
@Composable
fun PingBadge(pingMs: Long?, testing: Boolean = false) {
    val (label, color) = when {
        testing -> "…" to Color(0xFFFFC107)
        pingMs == null -> "—" to
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
        pingMs > 0 -> "$pingMs" to Color(0xFF2ECC71)
        else -> "0" to Color(0xFFE53935)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier.clip(RoundedCornerShape(999.dp))
                .background(color.copy(alpha = 0.16f))
                .border(1.dp, color.copy(alpha = 0.55f),
                    RoundedCornerShape(999.dp))
                .padding(horizontal = 8.dp, vertical = 2.dp),
        ) {
            Text(if (pingMs != null && !testing) "$label ms" else label,
                fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, softWrap = false, color = color)
        }
    }
}

/** Saved real ping of a method: >0 ok, 0 failed/skipped, null untested. */
fun savedPingMs(methodId: String): Long? {
    val raw = Prefs.str("test_result_$methodId", "")
    if (raw.isBlank()) return null
    if (Prefs.all().containsKey("test_ping_$methodId")) {
        return Prefs.long("test_ping_$methodId", 0L)
    }
    if (!raw.startsWith("✅")) return 0L
    return Regex("پینگ (\\d+)ms").find(raw)?.groupValues?.get(1)
        ?.toLongOrNull() ?: 0L
}

/** Text guide dialog for one protocol (guideFa, falling back to descFa). */
@Composable
fun GuideDialog(def: MethodDef, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Text(tr("راهنمای ", "Guide: ", "ڕێنمایی ") + methodName(def),
                fontWeight = FontWeight.Bold)
        },
        text = {
            Text(
                def.guideFa.ifBlank { def.descFa },
                fontSize = 14.5.sp,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            Button(onClick = onClose) {
                Text(tr("فهمیدم", "Got it", "تێگەیشتم"))
            }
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
    val live = (state == ConnState.CONNECTED || state == ConnState.PROXY) &&
        since > 0L
    if (!live) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    GlassPanel(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("⏱", fontSize = 20.sp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(tr("مدت اتصال", "Connected for", "ماوەی پەیوەندی"),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                Text(
                    methodName(Methods.byId(active)), fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Ltr) {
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
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null) {
            Text("‹", fontSize = 30.sp,
                modifier = Modifier.clip(CircleShape).clickable { back() }
                    .padding(horizontal = 10.dp))
        }
        Text(title, fontSize = 21.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Round ✕ close button (protocol settings / group page top). */
@Composable
fun CloseButton(onClose: () -> Unit) {
    Box(
        Modifier.size(38.dp).shadow(4.dp, CircleShape, clip = false)
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(
                MaterialTheme.colorScheme.surface,
                MaterialTheme.colorScheme.surface.copy(alpha = 0.7f))))
            .border(1.dp, Gold.copy(alpha = 0.4f), CircleShape)
            .clickable { onClose() },
        contentAlignment = Alignment.Center,
    ) {
        Text("✕", fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChoiceChips(
    options: List<Pair<String, String>>,
    selected: String,
    onPick: (String) -> Unit,
) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (id, label) ->
            val sel = selected == id
            val bg by animateColorAsState(
                if (sel) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                tween(180), label = "chip")
            Box(
                Modifier.shadow(if (sel) 5.dp else 2.dp,
                        RoundedCornerShape(14.dp), clip = false)
                    .clip(RoundedCornerShape(14.dp))
                    .background(bg)
                    .border(1.dp,
                        if (sel) Gold.copy(alpha = 0.6f)
                        else Gold.copy(alpha = 0.14f),
                        RoundedCornerShape(14.dp))
                    .clickable { onPick(id) }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Text(label, fontSize = 14.sp,
                    color = if (sel) Color.White
                    else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Protocol settings page («تنظیمات پروتکل»).
// ✕ at the top closes it; there is NO power/connect button here — after
// closing, the big K on Home connects the selected protocol.
// «کانفیگ‌ها» shows only when hasConfig, settings only when hasSettings,
// countries only when countries=true. Each protocol shows only its own.
// ---------------------------------------------------------------------------

@Composable
fun MethodDetailScreen(
    def: MethodDef, accent: Color, back: () -> Unit, openSub: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val startEx = useVpnStarterEx()
    val scope = rememberCoroutineScope()
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val detail by VpnState.detail.collectAsState()
    val isThis = active == def.id
    var showGuide by remember(def.id) { mutableStateOf(false) }
    var showCountries by remember(def.id) { mutableStateOf(false) }
    var testing by remember(def.id) { mutableStateOf(false) }
    var cancelTest by remember(def.id) { mutableStateOf(false) }
    // Default tab: configs when there are no settings (or Aether builder),
    // otherwise the protocol's own settings.
    var tab by remember(def.id) {
        mutableStateOf(
            if (def.id == "aether_manual" || (def.hasConfig && !def.hasSettings))
                "config" else "settings")
    }
    val lastTest = prefStr("test_result_${def.id}", "")
    if (showGuide) GuideDialog(def) { showGuide = false }
    if (showCountries && def.countries &&
        def.id.startsWith("psiphon")) {
        CountryScreen(back = { showCountries = false }, methodId = def.id)
        return
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "head") {
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CloseButton(back)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        tr("تنظیمات پروتکل", "Protocol settings",
                            "ڕێکخستنی پرۆتۆکۆڵ"),
                        fontSize = 20.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(methodName(def), fontSize = 13.5.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onBackground
                            .copy(alpha = 0.65f))
                }
                PingBadge(savedPingMs(def.id), testing)
                Spacer(Modifier.width(8.dp))
                SmallChip(tr("؟ راهنما", "? Guide", "؟ ڕێنمایی")) {
                    showGuide = true
                }
            }
            // Live status only (never a connect button on this page).
            if (isThis && state != ConnState.IDLE) {
                Spacer(Modifier.height(8.dp))
                Text(
                    when (state) {
                        ConnState.CONNECTED ->
                            tr("متصل ✅", "Connected ✅", "پەیوەستە ✅")
                        ConnState.PROXY -> tr(
                            "پروکسی محلی فعال — بدون VPN دستگاه",
                            "Local proxy active — no device VPN",
                            "پرۆکسی ناوخۆیی چالاکە — بەبێ VPNی ئامێر")
                        ConnState.CONNECTING -> L("connecting")
                        ConnState.ERROR -> detail
                        ConnState.IDLE -> ""
                    },
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    color = if (state == ConnState.ERROR) Color(0xFFE53935)
                    else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
                )
                if (state == ConnState.CONNECTED ||
                    state == ConnState.PROXY) ExitIpText()
            }
            Spacer(Modifier.height(12.dp))
            // Action row: each button exists only when the contract says so.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (def.hasSettings) {
                    val sel = tab == "settings"
                    if (sel) Button(onClick = { tab = "settings" },
                        modifier = Modifier.weight(1f).height(48.dp)) {
                        Text(tr("تنظیمات پروتکل", "Protocol settings",
                            "ڕێکخستنی پرۆتۆکۆڵ"), fontSize = 14.sp, maxLines = 1)
                    } else OutlinedButton(onClick = { tab = "settings" },
                        modifier = Modifier.weight(1f).height(48.dp)) {
                        Text(tr("تنظیمات پروتکل", "Protocol settings",
                            "ڕێکخستنی پرۆتۆکۆڵ"), fontSize = 14.sp, maxLines = 1)
                    }
                }
                if (def.hasConfig) {
                    val sel = tab == "config"
                    if (sel) Button(onClick = { tab = "config" },
                        modifier = Modifier.weight(1f).height(48.dp)) {
                        Text(L("configs"), fontSize = 14.sp, maxLines = 1)
                    } else OutlinedButton(onClick = { tab = "config" },
                        modifier = Modifier.weight(1f).height(48.dp)) {
                        Text(L("configs"), fontSize = 14.sp, maxLines = 1)
                    }
                }
                // Picker only where selectable (Psiphon). countries=true
                // on config/AI/manual means fixed-by-config/US/builder —
                // promising a picker there would be a fake promise.
                if (def.countries && def.id.startsWith("psiphon")) {
                    OutlinedButton(onClick = { showCountries = true },
                        modifier = Modifier.weight(1f).height(48.dp)) {
                        Text(L("country"), fontSize = 14.sp, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SmallChip(
                    if (testing) tr("⏹ توقف تست", "⏹ Stop test",
                        "⏹ وەستاندنی تاقیکردنەوە")
                    else tr("تست این پروتکل", "Test this protocol",
                        "تاقیکردنەوەی ئەم پرۆتۆکۆڵە"),
                ) {
                    if (testing) {
                        cancelTest = true
                    } else {
                        testing = true; cancelTest = false
                        scope.launch {
                            val prevSelected = Prefs.selectedMethod
                            val prevProxy = Prefs.proxyOnly
                            if (prevProxy) Prefs.setBool("proxy_only", false)
                            runOneTest(ctx, startEx, def,
                                testTimeoutMs(def)) { cancelTest }
                            stopVpn(ctx)
                            Prefs.setSelectedMethod(prevSelected)
                            if (prevProxy) Prefs.setBool("proxy_only", true)
                            testing = false
                        }
                    }
                }
                if (testing) {
                    Spacer(Modifier.width(10.dp))
                    Text(tr("در حال تست واقعی…", "Real test running…",
                        "تاقیکردنەوەی ڕاستەقینە…"), fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onBackground
                            .copy(alpha = 0.7f))
                }
            }
            if (lastTest.isNotBlank() && !testing) {
                Spacer(Modifier.height(6.dp))
                Text(lastTest, fontSize = 13.sp,
                    color = if (lastTest.startsWith("✅")) Color(0xFF66BB6A)
                    else Color(0xFFE57373))
            }
        }
        item(key = "body") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    tab == "config" && def.hasConfig ->
                        ProtocolConfigBody(def, openSub)
                    def.hasSettings ->
                        ProtocolSettingsBody(def, accent, openSub)
                    def.hasConfig -> ProtocolConfigBody(def, openSub)
                    else -> GlassPanel(Modifier.fillMaxWidth()) {
                        Text(def.guideFa.ifBlank { def.descFa },
                            fontSize = 14.sp)
                    }
                }
            }
        }
        item(key = "adv") {
            GlassPanel(Modifier.fillMaxWidth(), onClick = { openSub("log") }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("گزارش اتصال", "Connection log", "ڕاپۆرتی پەیوەندی"),
                        Modifier.weight(1f), fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text("‹", fontSize = 20.sp)
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

/** Config side of a protocol (only reached when hasConfig=true). */
@Composable
fun ProtocolConfigBody(def: MethodDef, openSub: (String) -> Unit) {
    when {
        def.id == "aether_manual" -> AetherManualBody(openSub)
        def.id in listOf("free") -> PoolBox(def)
        else -> ConfigBox(def)
    }
}

/** Settings side: only this protocol's own relevant settings. */
@Composable
fun ProtocolSettingsBody(def: MethodDef, accent: Color, openSub: (String) -> Unit) {
    val country = prefStr(
        if (def.id == "aethon_config") "aethon_country" else "country", "")
    val splitOn = prefBool("split_enabled", false)
    // Split tunnel is a tunnel setting: not for DNS-only methods.
    if (def.kind != Kind.DNS && def.id != "dns_changer" &&
        def.kind != Kind.INFO && def.kind != Kind.TOOL) {
        ModeChip(
            if (splitOn) tr("تقسیم تونل: روشن", "Split tunnel: on",
                "دابەشکردنی تونێل: چالاک")
            else tr("همهٔ برنامه‌ها از تونل", "All apps via tunnel",
                "هەموو بەرنامەکان لە تونێلەوە"),
            splitOn,
        ) { openSub("split") }
    }
    // Country picker only where countries=true. Aethon keeps its own
    // country field inside its settings (it depends on its protocol).
    if (def.countries && def.id.startsWith("psiphon")) {
        GlassPanel(Modifier.fillMaxWidth(),
            onClick = { openSub("countries") }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${flagEmoji(country)}  ${L("country")}",
                    Modifier.weight(1f), fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold)
                Text(
                    if (country.isBlank()) L("auto")
                    else if (L.lang == "en") country
                    else countryFaName(country),
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.7f),
                )
                Text("  ‹", fontSize = 20.sp)
            }
        }
        Text(L("country_note"), fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
    }
    when {
        def.id == "aether_manual" -> AetherManualBody(openSub)
        def.id == "aethon_config" -> AethonBody()
        def.id == "dns_changer" -> DnsChangerBody()
        def.id == "dns_sanction" -> DnsBox(openSub)
        def.kind == Kind.AETHER -> AetherSettings(def, openSub)
        def.kind == Kind.AUTO -> AutoBody(def)
        def.kind == Kind.AI -> AiBody(accent)
        def.kind == Kind.GAME -> GameBody()
        def.kind == Kind.DIRECT -> DirectBody(def)
        def.kind == Kind.DNS -> DnsBox(openSub)
        def.kind == Kind.XRAY -> EngineChoiceCard(def)
        def.kind == Kind.POOL -> PoolBox(def)
        def.kind == Kind.TOOL -> ToolBody(def, accent, openSub)
        def.kind == Kind.INFO -> InfoBody(def, openSub)
        else -> AutoBody(def)
    }
}

/** Back-compat combined body: settings + configs of one protocol. */
@Composable
fun MethodBody(def: MethodDef, accent: Color, openSub: (String) -> Unit) {
    if (def.hasSettings) ProtocolSettingsBody(def, accent, openSub)
    if (def.hasConfig && def.id != "aether_manual") {
        ProtocolConfigBody(def, openSub)
    }
    if (!def.hasSettings && !def.hasConfig) {
        GlassPanel(Modifier.fillMaxWidth()) {
            Text(def.guideFa.ifBlank { def.descFa }, fontSize = 14.sp)
        }
    }
}

@Composable
fun ModeChip(text: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.shadow(3.dp, RoundedCornerShape(16.dp), clip = false)
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.verticalGradient(listOf(
                if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)
                else MaterialTheme.colorScheme.surface,
                if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                else MaterialTheme.colorScheme.surface.copy(alpha = 0.7f))))
            .border(1.dp, Gold.copy(alpha = if (on) 0.55f else 0.16f),
                RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) { Text(text, fontSize = 12.5.sp) }
}

/** Aether-family settings: scan for all; transport only Psiphon; H2/fragment
 *  only where MASQUE is the carrier. Nothing else leaks in. */
@Composable
fun AetherSettings(def: MethodDef, openSub: (String) -> Unit) {
    val scan = prefStr("scan_mode", "balanced")
    val transport = prefStr("psiphon_transport", "auto")
    val fragment = prefBool("fragment_hello", false)
    val h2 = prefBool("masque_h2", false)
    val isPsiphon = def.id.startsWith("psiphon")
    val masqueCarrier = def.id in listOf(
        "masque", "gool", "mim", "smart", "psiphon", "psiphon_masque",
        "tor", "tor_masque")
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("تنظیمات پروتکل", "Protocol settings",
                "ڕێکخستنی پرۆتۆکۆڵ"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(L("scan"), fontSize = 14.sp)
            ChoiceChips(scanOptions(), scan) { Prefs.setStr("scan_mode", it) }
            if (isPsiphon) {
                Text(tr("حمل‌ونقل سایفون", "Psiphon transport",
                    "گواستنەوەی سایفۆن"), fontSize = 14.sp)
                ChoiceChips(
                    listOf("auto" to L("auto"), "cdn" to "CDN",
                        "direct" to tr("مستقیم", "Direct", "ڕاستەوخۆ")),
                    transport,
                ) { Prefs.setStr("psiphon_transport", it) }
            }
            if (masqueCarrier) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("ماسک روی HTTP/2", "MASQUE over HTTP/2",
                            "MASQUE لەسەر HTTP/2"), fontSize = 14.sp)
                        Text(tr("وقتی QUIC بسته است", "When QUIC is blocked",
                            "کاتێک QUIC داخراوە"), fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.6f))
                    }
                    Switch(h2, { Prefs.setBool("masque_h2", it) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("تکه‌تکه‌کردن ClientHello",
                            "Fragment ClientHello",
                            "پارچەکردنی ClientHello"), fontSize = 14.sp)
                        Text(tr("فقط همراه ماسک روی HTTP/2 کار می‌کند",
                            "Only works with MASQUE over HTTP/2",
                            "تەنیا لەگەڵ MASQUE لەسەر HTTP/2 کار دەکات"),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.6f))
                    }
                    Switch(fragment, { Prefs.setBool("fragment_hello", it) })
                }
            }
        }
    }
}

fun scanOptions(): List<Pair<String, String>> = listOf(
    "turbo" to tr("توربو", "Turbo", "توربۆ"),
    "balanced" to tr("متعادل", "Balanced", "هاوسەنگ"),
    "thorough" to tr("کامل", "Thorough", "تەواو"),
    "verified" to tr("مطمئن", "Verified", "دڵنیا"),
    "ironclad" to tr("آهنین", "Ironclad", "ئاسنین"),
)

/** AUTO selectors: short how-to only, no pool box, no description wall. */
@Composable
fun AutoBody(def: MethodDef) {
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("چطور کار می‌کند", "How it works", "چۆن کار دەکات"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(def.guideFa.ifBlank { def.descFa }, fontSize = 14.sp)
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
    val mode = prefStr("aethon_mode", "vpn")
    val proto = prefStr("aethon_protocol", "masque")
    val transport = prefStr("aethon_psiphon_transport", "auto")
    val country = prefStr("aethon_country", "")
    val scan = prefStr("aethon_scan", "balanced")
    val isPsiphon = proto.startsWith("psiphon")
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("حالت اتصال", "Connection mode", "دۆخی پەیوەندی"),
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            ChoiceChips(
                listOf("vpn" to tr("دستگاه VPN (تونل کامل)",
                        "Device VPN (full tunnel)", "VPNی ئامێر (تونێلی تەواو)"),
                    "proxy" to tr("پروکسی (بدون کلید VPN)",
                        "Proxy (no VPN key)", "پرۆکسی (بەبێ کلیلی VPN)")),
                mode,
            ) { Prefs.setStr("aethon_mode", it) }
            if (mode == "proxy") Text(
                tr("در حالت پروکسی فقط برنامه‌هایی که پروکسی محلی را بگیرند " +
                    "از تونل رد می‌شوند؛ کلید VPN نمی‌آید.",
                    "In proxy mode only apps using the local proxy go " +
                    "through; no VPN key appears.",
                    "لە دۆخی پرۆکسیدا تەنیا بەرنامەکانی پرۆکسی ناوخۆیی " +
                    "دەڕۆن؛ کلیلی VPN نایەت."),
                fontSize = 12.5.sp, color = Color(0xFFFFC107))
            Text(tr("پروتکل", "Protocol", "پرۆتۆکۆڵ"),
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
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
                Text(tr("حمل‌ونقل سایفون", "Psiphon transport",
                    "گواستنەوەی سایفۆن"),
                    fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                ChoiceChips(
                    listOf("auto" to L("auto"), "cdn" to "CDN",
                        "direct" to tr("مستقیم", "Direct", "ڕاستەوخۆ")),
                    transport,
                ) { Prefs.setStr("aethon_psiphon_transport", it) }
                Text(L("country"), fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp)
                ChoiceChips(
                    listOf("" to L("auto")) + Catalog.countries
                        .filter { it.first.isNotBlank() }
                        .map { it.first to
                            "${flagEmoji(it.first)} ${countryFaName(it.first)}" },
                    country,
                ) { Prefs.setStr("aethon_country", it) }
            }
            Text(L("scan"), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            ChoiceChips(scanOptions(), scan) {
                Prefs.setStr("aethon_scan", it)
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
    var pingPrimary by remember { mutableStateOf<Long?>(null) }
    var pingSecondary by remember { mutableStateOf<Long?>(null) }
    var testing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (Prefs.str("dns_changer_primary", "").isBlank())
            Prefs.setStr("dns_changer_primary", primary.trim())
        if (Prefs.str("dns_changer_secondary", "").isBlank())
            Prefs.setStr("dns_changer_secondary", secondary.trim())
    }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("سرورهای DNS", "DNS servers", "ڕاژەکانی DNS"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            ChoiceChips(
                listOf("cf" to "Cloudflare", "gg" to "Google",
                    "q9" to "Quad9"),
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
            Text(tr("DNS بالا (اصلی)", "Primary DNS", "DNSی سەرەکی"),
                fontSize = 14.sp)
            OutlinedTextField(primary, { primary = it },
                Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("1.1.1.1") })
            pingPrimary?.let { PingBadge(it) }
            Text(tr("DNS پایین (دوم)", "Secondary DNS", "DNSی دووەم"),
                fontSize = 14.sp)
            OutlinedTextField(secondary, { secondary = it },
                Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("1.0.0.1") })
            pingSecondary?.let { PingBadge(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    Prefs.setStr("dns_changer_primary", primary.trim())
                    Prefs.setStr("dns_changer_secondary", secondary.trim())
                    toast(ctx, L("save"))
                }) { Text(tr("ذخیره", "Save", "پاشەکەوت")) }
                OutlinedButton(enabled = !testing, onClick = {
                    testing = true
                    scope.launch {
                        pingPrimary = NetTools.dnsTest(primary.trim())
                            .let { if (it >= 0) it else 0L }
                        pingSecondary = NetTools.dnsTest(secondary.trim())
                            .let { if (it >= 0) it else 0L }
                        testing = false
                    }
                }) {
                    Text(if (testing) tr("در حال تست…", "Testing…",
                        "تاقیکردنەوە…")
                    else tr("تست پینگ هر دو", "Ping both",
                        "پینگی هەردووکیان"))
                }
            }
        }
    }
}

/**
 * Speed test: ONLY the button (no title, no explanation). The measured
 * result line appears under it after a run — that is the outcome, not
 * instructions. Through the tunnel when connected, direct otherwise.
 */
@Composable
fun SpeedTestCard() {
    val scope = rememberCoroutineScope()
    val state by VpnState.state.collectAsState()
    val live = state == ConnState.CONNECTED || state == ConnState.PROXY
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(
            enabled = !testing,
            onClick = {
                testing = true; result = ""
                scope.launch {
                    val r = NetTools.speedTest(if (live) Prefs.localPort else 0)
                    fun leg(bps: Long) = if (bps <= 0L) "0"
                        else "${String.format("%.1f", bps / 1e6)} Mbps"
                    result = "↓ ${leg(r.first)} · ↑ ${leg(r.second)}"
                    testing = false
                }
            },
            modifier = Modifier.fillMaxWidth().height(52.dp)
                .shadow(6.dp, RoundedCornerShape(18.dp), clip = false),
            shape = RoundedCornerShape(18.dp),
        ) {
            Text(
                if (testing) tr("در حال تست سرعت…", "Testing speed…",
                    "تاقیکردنەوەی خێرایی…")
                else tr("تست سرعت", "Speed test", "تاقیکردنەوەی خێرایی"),
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        if (result.isNotBlank()) {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(result, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    color = Color(0xFF2ECC71))
            }
        }
    }
}

/** Engine choice card (Xray/sing-box) — settings side of config protocols. */
@Composable
fun EngineChoiceCard(def: MethodDef) {
    val engineChoice = prefStr("engine_${def.id}", "")
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("موتور این کانفیگ", "Engine for this config",
                "مۆتۆری ئەم کانفیگە"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            if (def.id in listOf("studio", "singbox", "private")) {
                ChoiceChips(
                    listOf("" to L("auto"), "xray" to "Xray",
                        "singbox" to "sing-box"),
                    engineChoice,
                ) { Prefs.setStr("engine_${def.id}", it) }
            } else if (def.id in listOf("hysteria2", "tuic",
                    "shadowtls", "naiveproxy")) {
                Text("sing-box · UDP", fontSize = 14.sp)
            } else {
                Text("Xray", fontSize = 14.sp)
            }
        }
    }
}

@Composable
fun ConfigBox(def: MethodDef) {
    val ctx = LocalContext.current
    val key = "config_${def.id}"
    var text by remember(def.id) { mutableStateOf(Prefs.str(key, "")) }
    val parsed = remember(text) {
        if (text.isBlank()) null else Xray.parseAny(text)
    }
    val parsedSb = remember(text) {
        if (text.isBlank()) null else SingBox.parseAny(text)
    }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                when (def.id) {
                    "proton" -> tr("فایل وایرگارد پروتون",
                        "Proton WireGuard file", "فایلی وایەرگاردی پرۆتۆن")
                    "windscribe" -> tr("کانفیگ وینداسکرایب",
                        "Windscribe config", "کانفیگی ویندسکرایب")
                    "outline" -> tr("کلید اوتلاین (ss://)",
                        "Outline key (ss://)", "کلیلی ئاوتڵاین (ss://)")
                    "private" -> tr("اشتراک / کانفیگ اختصاصی تو",
                        "Your private subscription / config",
                        "بەشداری / کانفیگی تایبەتی خۆت")
                    "hysteria2" -> "کانفیگ Hysteria2"
                    "tuic" -> "کانفیگ TUIC"
                    "shadowtls" -> "کانفیگ ShadowTLS"
                    "naiveproxy" -> "کانفیگ NaiveProxy"
                    "mullvad" -> tr("فایل وایرگارد مولواد",
                        "Mullvad WireGuard file", "فایلی وایەرگاردی مولڤاد")
                    else -> tr("کانفیگ تو", "Your config", "کانفیگەکەت")
                },
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
            )
            if (def.id == "proton") {
                OutlinedButton(onClick = {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://account.protonvpn.com/downloads")))
                }) {
                    Text(tr("باز کردن صفحهٔ رسمی پروتون",
                        "Open official Proton page",
                        "کردنەوەی پەڕەی فەرمی پرۆتۆن"))
                }
            }
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().height(130.dp),
                placeholder = {
                    Text(when (def.id) {
                        "hysteria2" -> "hysteria2://…"
                        "tuic" -> "tuic://…"
                        "shadowtls" -> "shadowtls://…"
                        "naiveproxy" -> "naive+https://…"
                        "outline" -> "ss://…"
                        else -> "vless://… / vmess://… / trojan://… / ss://…"
                    })
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    Prefs.setStr(key, text.trim())
                    toast(ctx, when {
                        parsed != null ->
                            "✅ ${parsed.name} · ${parsed.address}:${parsed.port}"
                        parsedSb != null ->
                            "✅ ${parsedSb.name} · ${parsedSb.address}:" +
                                "${parsedSb.port} (sing-box)"
                        else -> tr("ذخیره شد، ولی کانفیگ خوانده نشد",
                            "Saved, but the config did not parse",
                            "پاشەکەوت کرا، بەڵام کانفیگەکە نەخوێنرایەوە")
                    })
                }) { Text(tr("ذخیره", "Save", "پاشەکەوت")) }
                OutlinedButton(onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                        as ClipboardManager
                    text = cm.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
                }) { Text(tr("چسباندن", "Paste", "لکاندن")) }
            }
            if (parsed != null) Text(
                "✅ ${parsed.protocol} · ${parsed.address}:${parsed.port}",
                fontSize = 13.sp, color = Color(0xFF2ECC71))
            else if (parsedSb != null) Text(
                "✅ ${parsedSb.protocol} · ${parsedSb.address}:" +
                    "${parsedSb.port} · sing-box",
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
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("استخر کانفیگ", "Config pool", "کۆگای کانفیگ"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            if (status.isNotBlank()) Text(status, fontSize = 14.sp)
            Button(enabled = !busy, onClick = {
                busy = true
                status = tr("در حال گرفتن کانفیگ‌ها…", "Fetching configs…",
                    "وەرگرتنی کانفیگەکان…")
                scope.launch {
                    val r = Pool.fetch()
                    status = if (r.isSuccess) {
                        val alive = Pool.test(60)
                        tr("گرفته شد", "Fetched", "وەرگیرا") +
                            ": ${r.getOrNull()} · " +
                            tr("سالم", "alive", "ساغ") + ": ${alive.size}" +
                            (alive.firstOrNull()?.let {
                                " · ${it.parsed.name} (${it.pingMs}ms)"
                            } ?: "")
                    } else tr("نشد", "Failed", "نەبوو") +
                        ": ${r.exceptionOrNull()?.message}"
                    busy = false
                }
            }) {
                Text(tr("گرفتن و تست کانفیگ‌ها", "Fetch & test configs",
                    "وەرگرتن و تاقیکردنەوەی کانفیگەکان"))
            }
            Text(tr("آدرس اشتراک‌های خودت (هر خط یکی؛ خالی = پیش‌فرض)",
                "Your subscription URLs (one per line; empty = default)",
                "ناونیشانی بەشدارییەکانت (هەر دێڕێک یەکێک؛ بەتاڵ = بنەڕەتی)"),
                fontSize = 13.sp)
            OutlinedTextField(subs, { subs = it },
                Modifier.fillMaxWidth().height(80.dp),
                placeholder = { Text("https://…/sub.txt") })
            OutlinedButton(onClick = {
                Prefs.setStr("pool_subs", subs.trim()); toast(ctx, L("save"))
            }) {
                Text(tr("ذخیرهٔ اشتراک‌ها", "Save subscriptions",
                    "پاشەکەوتکردنی بەشدارییەکان"))
            }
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
    GlassPanel(Modifier.fillMaxWidth(), onClick = { openSub("dns") }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("سرور DNS", "DNS server", "ڕاژەی DNS"),
                    fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(DnsList.firstOrNull { it.ip == selected }
                    ?.let { "${it.name} · ${it.ip}" } ?: selected,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.7f))
            }
            Text(tr("لیست و پینگ ‹", "List & ping ‹", "لیست و پینگ ‹"),
                fontSize = 14.sp)
        }
    }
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
            ScreenHeader(tr("لیست DNS", "DNS list", "لیستی DNS"), back)
            Button(enabled = !testing, onClick = {
                testing = true
                scope.launch {
                    DnsList.forEach { e ->
                        val ms = NetTools.dnsTest(e.ip)
                        pings[e.ip] = if (ms >= 0) ms else 0L
                    }
                    val sanctionIps = DnsList
                        .filter { it.note.contains("ضدتحریم") }
                        .map { it.ip }.toSet()
                    val best = pings
                        .filter { it.value > 0 && it.key in sanctionIps }
                        .minByOrNull { it.value }
                    if (best != null)
                        Prefs.setStr("dns_sanction_server", best.key)
                    testing = false
                }
            }, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text(if (testing) tr("در حال تست…", "Testing…",
                        "تاقیکردنەوە…")
                    else tr("تست همه و انتخاب سریع‌ترین",
                        "Test all & pick fastest",
                        "تاقیکردنەوەی هەموو و هەڵبژاردنی خێراترین"))
            }
        }
        items(DnsList, key = { it.ip }) { e ->
            val sel = selected == e.ip
            GlassPanel(Modifier.fillMaxWidth(), selected = sel, onClick = {
                Prefs.setStr("dns_sanction_server", e.ip)
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.name, fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp)
                        Text("${e.ip} · ${e.note}", fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.7f))
                    }
                    PingBadge(pings[e.ip], testing && pings[e.ip] == null)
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
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("چطور کار می‌کند", "How it works", "چۆن کار دەکات"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(def.guideFa.ifBlank { def.descFa }, fontSize = 14.sp)
            if (def.id in listOf("sni", "iran_config")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("تکه‌تکه‌کردن ClientHello",
                            "Fragment ClientHello", "پارچەکردنی ClientHello"),
                            fontSize = 14.sp)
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
    var note by remember(def.id) {
        mutableStateOf(Prefs.str("note_${def.id}", ""))
    }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(def.guideFa.ifBlank { def.descFa }, fontSize = 14.sp)
            if (def.id in listOf("whitedns", "cottendns", "slipnet",
                    "openvpn")) {
                OutlinedTextField(note, { note = it },
                    Modifier.fillMaxWidth().height(100.dp))
                Button(onClick = {
                    Prefs.setStr("note_${def.id}", note.trim())
                    toast(ctx, L("save"))
                }) { Text(tr("ذخیره", "Save", "پاشەکەوت")) }
            }
        }
    }
}

@Composable
fun ToolBody(def: MethodDef, accent: Color, openSub: (String) -> Unit) {
    when (def.id) {
        "telegram" -> TelegramBody()
        "widget" -> WidgetBody()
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
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("پروکسی‌های تلگرام", "Telegram proxies",
                "پرۆکسییەکانی تەلەگرام"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(),
                placeholder = {
                    Text("tg://proxy?server=…&port=…&secret=…")
                })
            Button(onClick = {
                val l = link.trim()
                if (l.contains("proxy")) {
                    Prefs.setStr("tg_proxies",
                        (proxies + l).distinct().joinToString("\n"))
                    link = ""
                } else toast(ctx, tr("لینک پروکسی درست نیست",
                    "That proxy link is not valid",
                    "بەستەری پرۆکسییەکە دروست نییە"))
            }) { Text(tr("افزودن", "Add", "زیادکردن")) }
        }
    }
    proxies.forEach { p ->
        val server = Regex("server=([^&]+)").find(p)?.groupValues?.get(1) ?: ""
        val port = Regex("port=(\\d+)").find(p)?.groupValues?.get(1)
            ?.toIntOrNull() ?: 443
        GlassPanel(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("$server:$port", fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold)
                    PingBadge(pings[p])
                }
                OutlinedButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        val ms = Pool.tcpPing(server, port)
                        pings[p] = if (ms >= 0) ms else 0L
                    }
                }) { Text(L("test")) }
                Spacer(Modifier.width(6.dp))
                Button(onClick = {
                    try {
                        ctx.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(p)))
                    } catch (_: Exception) {
                        toast(ctx, tr("تلگرام پیدا نشد", "Telegram not found",
                            "تەلەگرام نەدۆزرایەوە"))
                    }
                }) { Text(tr("باز کردن", "Open", "کردنەوە")) }
            }
        }
    }
}

@Composable
fun WidgetBody() {
    GlassPanel(Modifier.fillMaxWidth()) {
        Text(
            tr("ویجت KURD VPN را از صفحهٔ اصلی گوشی اضافه کن: روی جای خالی " +
                "نگه دار ← ویجت‌ها ← KURD VPN. کاشی «KURD VPN» هم در تنظیمات " +
                "سریع هست.",
                "Add the KURD VPN widget from your home screen: long-press " +
                "empty space → Widgets → KURD VPN. The quick-settings tile " +
                "is there too.",
                "ویجێتی KURD VPN لە پەڕەی سەرەکی زیاد بکە: دەست لە شوێنی " +
                "بەتاڵ ڕابگرە ← ویجێتەکان ← KURD VPN."),
            fontSize = 14.sp)
    }
}

@Composable
fun ToolsBody(openSub: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf("") }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (result.isNotBlank()) Text(result, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        val p = NetTools.pingThroughSocks(Prefs.localPort)
                        result = if (p >= 0) "${L("ping")}: $p ms"
                        else tr("تونل وصل نیست یا جواب نداد",
                            "Tunnel is not connected or did not answer",
                            "تونێل پەیوەست نییە یان وەڵامی نەدایەوە")
                    }
                }) { Text(tr("پینگ تونل", "Tunnel ping", "پینگی تونێل")) }
                OutlinedButton(onClick = {
                    scope.launch {
                        val info = NetTools.exitInfo(Prefs.localPort)
                        result = if (info.isNotBlank()) "${L("exit")}: $info"
                        else tr("تونل وصل نیست یا جواب نداد",
                            "Tunnel is not connected or did not answer",
                            "تونێل پەیوەست نییە یان وەڵامی نەدایەوە")
                    }
                }) { Text(tr("آی‌پی خروجی", "Exit IP", "IPی دەرچوون")) }
            }
            OutlinedButton(onClick = { openSub("dns") }) {
                Text(tr("تست DNSها", "Test DNS servers",
                    "تاقیکردنەوەی DNSەکان"))
            }
            SpeedTestCard()
            OutlinedButton(onClick = { openSub("log") }) {
                Text(tr("گزارش زنده", "Live log", "ڕاپۆرتی زیندوو"))
            }
        }
    }
}

@Composable
fun AiBody(accent: Color) {
    val route = prefStr("ai_method", "psiphon_wg")
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(L("ai_route"), fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp)
            ChoiceChips(
                listOf("psiphon_wg" to "سایفون + وایرگارد (آمریکا)",
                    "psiphon_wgmasque" to "سایفون + وایرگارد روی ماسک (آمریکا)",
                    "psiphon_masque" to "سایفون + ماسک (آمریکا)"),
                route,
            ) { Prefs.setStr("ai_method", it) }
        }
    }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(L("ai_services"), fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp)
            Catalog.aiServices.forEach { svc ->
                val key = "ai_svc_" + svc.replace(Regex("[^A-Za-z0-9]"), "_")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(svc, Modifier.weight(1f), fontSize = 14.5.sp)
                    Switch(prefBool(key, true), { Prefs.setBool(key, it) })
                }
            }
        }
    }
}

@Composable
fun GameBody() {
    val method = prefStr("game_method", "wg")
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("روش گیم", "Game route", "ڕێگای یاری"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            ChoiceChips(
                listOf("wg" to tr("وایرگارد", "WireGuard", "وایەرگارد"),
                    "masque" to tr("ماسک", "MASQUE", "ماسک"),
                    "wgmasque" to tr("وایرگارد روی ماسک",
                        "WireGuard over MASQUE", "وایەرگارد لەسەر ماسک"),
                    "wiw" to tr("وارپ در وارپ", "WARP in WARP",
                        "وارپ لە وارپدا")),
                method,
            ) { Prefs.setStr("game_method", it) }
        }
    }
}

// ---------------------------------------------------------------------------
// Aether manual config builder (PattNG layout, our own code) + saved
// configs INSIDE the aether_manual protocol (not in VPN settings).
// Persistence: Prefs "aether_saved_configs" JSON array
// [{"name":…,"savedAt":…,"fields":{prefKey:value}}], newest first — the
// same schema/key as before, so existing saved configs survive.
// ---------------------------------------------------------------------------

private val AetherCfgBoolKeys = setOf(
    "aether_fragment", "aether_ech", "aether_psiphon_server_entries",
    "aether_tor_relays", "lan_share",
)
private val AetherCfgIntKeys = setOf("local_port")
private val AetherCfgFieldKeys = listOf(
    "aether_remarks", "aether_manual_proto", "aether_manual_transport",
    "aether_masque_sni", "aether_fragment", "aether_fragment_size",
    "aether_fragment_delay", "aether_ech", "aether_ech_dns",
    "aether_ech_domain", "aether_fingerprint", "aether_opener",
    "scan_mode", "aether_noize", "aether_exit_node", "aether_final_mask",
    "aether_dial_mode", "aether_tcp_user_timeout", "aether_target_strategy",
    "aether_manual_psiphon_mode", "psiphon_transport", "country",
    "aether_psiphon_cdn_ips", "aether_psiphon_cdn_sni",
    "aether_psiphon_cdn_sets", "aether_psiphon_tactics",
    "aether_psiphon_server_entries", "aether_manual_tor_mode",
    "aether_tor_bridges_mode", "aether_tor_bridge_lines", "aether_tor_relays",
    "aether_peer_addr", "aether_peer_port", "aether_outer", "aether_inner",
    "aether_gool_peer", "aether_nat64", "ip_version", "aether_dns",
    "aether_exit_loc", "local_port", "lan_share", "aether_api_address",
    "aether_api_sni", "aether_api_host", "aether_custom_command",
)
private val AetherCfgDefaults: Map<String, Any> = mapOf(
    "aether_manual_proto" to "masque", "aether_manual_transport" to "h3",
    "aether_masque_sni" to "www.cloudflare.com",
    "aether_ech_dns" to "udp://1.1.1.1",
    "aether_ech_domain" to "cloudflare-ech.com",
    "aether_fingerprint" to "chrome", "aether_opener" to "auto",
    "scan_mode" to "balanced", "aether_noize" to "auto",
    "aether_manual_psiphon_mode" to "off", "psiphon_transport" to "auto",
    "aether_psiphon_server_entries" to true,
    "aether_manual_tor_mode" to "off", "aether_tor_bridges_mode" to "auto",
    "ip_version" to "v4", "local_port" to 10808,
)

data class SavedAetherCfg(
    val name: String, val savedAt: Long, val fields: JSONObject,
)

fun loadSavedAetherCfgs(): List<SavedAetherCfg> {
    val raw = Prefs.str("aether_saved_configs", "")
    if (raw.isBlank()) return emptyList()
    return try {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name").trim()
            if (name.isEmpty()) null
            else SavedAetherCfg(name, o.optLong("savedAt", 0L),
                o.optJSONObject("fields") ?: JSONObject())
        }
    } catch (_: Exception) { emptyList() }
}

private fun writeSavedAetherCfgs(list: List<SavedAetherCfg>) {
    val arr = JSONArray()
    list.forEach { cfg ->
        arr.put(JSONObject()
            .put("name", cfg.name)
            .put("savedAt", cfg.savedAt)
            .put("fields", cfg.fields))
    }
    Prefs.setStr("aether_saved_configs", arr.toString())
}

private fun currentAetherCfgFields(): JSONObject {
    val all = Prefs.all()
    val fields = JSONObject()
    for (key in AetherCfgFieldKeys) {
        val v = all[key] ?: AetherCfgDefaults[key]
            ?: if (key in AetherCfgBoolKeys) false else ""
        fields.put(key, v)
    }
    return fields
}

private fun applyAetherCfgFields(fields: JSONObject) {
    for (key in AetherCfgFieldKeys) {
        if (!fields.has(key)) continue
        when {
            key in AetherCfgBoolKeys ->
                Prefs.setBool(key, fields.optBoolean(key, false))
            key in AetherCfgIntKeys ->
                Prefs.setInt(key, fields.optInt(key, 10808))
            else -> Prefs.setStr(key, fields.optString(key, ""))
        }
    }
}

private fun aetherProtoLabel(proto: String): String = when (proto) {
    "wg" -> "WireGuard"
    "wiw" -> "WARP-in-WARP"
    "mim" -> "MASQUE-in-MASQUE"
    "wgmasque" -> "WireGuard over MASQUE"
    else -> "MASQUE"
}

/** Protocols under a saved config's name (one line). */
fun aetherCfgSummary(fields: JSONObject): String {
    val parts = mutableListOf<String>()
    val proto = fields.optString("aether_manual_proto", "masque")
    parts += aetherProtoLabel(proto)
    if (proto in listOf("masque", "mim", "wgmasque")) {
        parts += if (fields.optString("aether_manual_transport", "h3") == "h2")
            "HTTP/2" else "HTTP/3"
    }
    fun modeLabel(mode: String): String = when (mode) {
        "chain" -> tr("داخل تونل", "in tunnel", "لە تونێلدا")
        "reverse" -> tr("حامل تونل", "carrier", "هەڵگری تونێل")
        "only" -> tr("تنها", "only", "تەنیا")
        else -> ""
    }
    modeLabel(fields.optString("aether_manual_psiphon_mode", "off"))
        .takeIf { it.isNotEmpty() }?.let {
            parts += tr("سایفون", "Psiphon", "سایفۆن") + ": $it"
        }
    modeLabel(fields.optString("aether_manual_tor_mode", "off"))
        .takeIf { it.isNotEmpty() }?.let {
            parts += tr("تور", "Tor", "تۆر") + ": $it"
        }
    val addr = fields.optString("aether_peer_addr").trim()
    val port = fields.optString("aether_peer_port").trim()
    if (addr.isNotEmpty()) parts += addr +
        if (port.isNotEmpty()) ":$port" else ""
    val scan = fields.optString("scan_mode", "balanced")
    if (scan.isNotBlank() && scan != "balanced") {
        parts += tr("اسکن", "scan", "سکان") + ": $scan"
    }
    return parts.joinToString(" · ")
}

/**
 * Save the current builder fields under the remarks name (generated from
 * the protocol when remarks is blank). Same name replaces that entry;
 * nothing already saved is ever dropped. Returns the saved name.
 */
fun saveCurrentAetherCfg(): String {
    val fields = currentAetherCfgFields()
    val existing = loadSavedAetherCfgs()
    var name = Prefs.str("aether_remarks", "").trim()
    if (name.isBlank()) {
        name = "Aether · " + aetherCfgSummary(fields)
            .substringBefore(" · ")
        if (existing.any { it.name == name }) {
            name += " · " + DateFormat.getTimeInstance(DateFormat.SHORT)
                .format(Date())
        }
    }
    fields.put("aether_remarks", name)
    writeSavedAetherCfgs(
        listOf(SavedAetherCfg(name, System.currentTimeMillis(), fields)) +
            existing.filter { it.name != name })
    Prefs.setStr("aether_remarks", name)
    Prefs.setStr("aether_selected_config", name)
    return name
}

/** Load a saved config into every builder field and select it. */
fun applySavedAetherCfg(cfg: SavedAetherCfg) {
    applyAetherCfgFields(cfg.fields)
    Prefs.setStr("aether_remarks", cfg.name)
    Prefs.setStr("aether_selected_config", cfg.name)
    Prefs.setSelectedMethod("aether_manual")
}

fun deleteSavedAetherCfg(name: String) {
    writeSavedAetherCfgs(loadSavedAetherCfgs().filter { it.name != name })
    if (Prefs.str("aether_selected_config", "") == name) {
        Prefs.setStr("aether_selected_config", "")
    }
}

/** finalMask must be blank or one JSON object (PattNG validation). */
private fun finalMaskValid(raw: String): Boolean {
    val v = raw.trim()
    if (v.isEmpty()) return true
    return try { JSONObject(v); true } catch (_: Exception) { false }
}

private fun copyText(ctx: Context, text: String) {
    val cm = ctx.getSystemService(ClipboardManager::class.java)
    cm.setPrimaryClip(ClipData.newPlainText("kurd-aether", text))
    toast(ctx, tr("کپی شد ✅", "Copied ✅", "کۆپی کرا ✅"))
}

// --- PattNG-style field pieces ---------------------------------------------

/** Outlined field with floating label, saves itself to Prefs per keystroke. */
@Composable
fun PattTextField(
    label: String,
    prefKey: String,
    def: String = "",
    singleLine: Boolean = true,
    helper: String = "",
) {
    var value by remember(prefKey) { mutableStateOf(Prefs.str(prefKey, def)) }
    val stored by Prefs.flow(prefKey).collectAsState()
    LaunchedEffect(stored) {
        val v = stored as? String
        if (v != null && v != value && v.trim() != value.trim()) value = v
    }
    Column {
        OutlinedTextField(
            value = value,
            onValueChange = { v ->
                value = v
                Prefs.setStr(prefKey, v)
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label) },
            singleLine = singleLine,
            minLines = if (singleLine) 1 else 2,
            shape = RoundedCornerShape(8.dp),
        )
        if (helper.isNotBlank()) {
            Text(helper, fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.55f),
                modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** Integer pref field (local_port keeps its Int type). */
@Composable
fun PattIntField(label: String, prefKey: String, def: Int) {
    var value by remember(prefKey) {
        mutableStateOf(Prefs.int(prefKey, def).toString())
    }
    OutlinedTextField(
        value = value,
        onValueChange = { v ->
            value = v
            v.trim().toIntOrNull()?.let { n ->
                if (n in 1024..65532) Prefs.setInt(prefKey, n)
            }
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(8.dp),
    )
}

/**
 * Outlined dropdown like PattNG: floating label on the border, bold value,
 * ▼ on the far side. Options open as a menu; nothing heavy is composed
 * while closed.
 */
@Composable
fun PattDropdown(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    helper: String = "",
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val valueLabel = options.firstOrNull { it.first == selected }?.second
        ?: selected
    Column {
        Box {
            Box(
                Modifier.fillMaxWidth().height(58.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.background
                        .copy(alpha = 0.35f))
                    .border(1.dp,
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                        RoundedCornerShape(8.dp))
                    .clickable { open = true }
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(valueLabel, fontSize = 16.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    Text("▼", fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.7f))
                }
            }
            Text(
                label, fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.75f),
                modifier = Modifier.align(Alignment.TopStart)
                    .padding(start = 12.dp)
                    .background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = 4.dp)
                    .graphicsLayer { translationY = -22f },
            )
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (id, text) ->
                    DropdownMenuItem(
                        text = {
                            Text(text,
                                fontWeight = if (id == selected)
                                    FontWeight.Bold else FontWeight.Normal)
                        },
                        onClick = { open = false; onPick(id) },
                    )
                }
            }
        }
        if (helper.isNotBlank()) {
            Text(helper, fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.55f),
                modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** Toggle row like PattNG photo 2: title + description, switch far side. */
@Composable
fun PattSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (desc.isNotBlank()) Text(desc, fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.65f))
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked, onChange)
    }
}

/** Light pill button (PattNG scan / get-keys actions). */
@Composable
fun PattPillButton(
    text: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick, enabled = enabled,
        modifier = modifier.height(48.dp)
            .shadow(5.dp, RoundedCornerShape(999.dp), clip = false),
        shape = RoundedCornerShape(999.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFFB9C6FE),
            contentColor = Color(0xFF10131F),
            disabledContainerColor = Color(0xFFB9C6FE).copy(alpha = 0.4f),
            disabledContentColor = Color(0xFF10131F).copy(alpha = 0.5f),
        ),
    ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
}

/** Editable generated command box («فرمان Aether») + copy / use-settings. */
@Composable
fun AetherCommandBox(
    command: String,
    edited: String,
    onEdited: (String) -> Unit,
    onUseSettings: () -> Unit,
) {
    val ctx = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(tr("فرمان Aether", "Aether command", "فەرمانی Aether"),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
        CompositionLocalProvider(
            LocalLayoutDirection provides LayoutDirection.Ltr) {
            OutlinedTextField(
                value = edited,
                onValueChange = onEdited,
                modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp),
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace, fontSize = 12.5.sp),
                shape = RoundedCornerShape(8.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallChip(L("copy")) { copyText(ctx, edited) }
            SmallChip(tr("استفاده از تنظیمات", "Use settings",
                "بەکارهێنانی ڕێکخستنەکان")) { onUseSettings() }
        }
        if (edited.trim() != command.trim()) {
            Text(tr("فرمان دستی اجرا می‌شود؛ «استفاده از تنظیمات» برش می‌گرداند.",
                "The hand-edited command will run; “Use settings” restores it.",
                "فەرمانە دەستییەکە جێبەجێ دەبێت؛ «بەکارهێنانی ڕێکخستنەکان» " +
                    "دەیگەڕێنێتەوە."),
                fontSize = 12.sp, color = Color(0xFFFFC107))
        }
    }
}

/** Live log box («لاگ» + «کپی») like both PattNG photos. */
@Composable
fun AetherLogBox() {
    val ctx = LocalContext.current
    val lines by LogStore.flow.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("لاگ", "Log", "لۆگ"), Modifier.weight(1f),
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            SmallChip(L("copy")) { copyText(ctx, LogStore.dump("ALL")) }
        }
        Box(
            Modifier.fillMaxWidth().heightIn(min = 90.dp, max = 230.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF2A2A2E))
                .border(1.dp, Gold.copy(alpha = 0.14f),
                    RoundedCornerShape(14.dp))
                .padding(12.dp),
        ) {
            val tail = lines.takeLast(30)
            if (tail.isEmpty()) {
                Text("—", color = Color.White.copy(alpha = 0.5f),
                    fontSize = 12.sp)
            } else {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    tail.forEach { line ->
                        Text("${line.time} [${line.tag}] ${line.text}",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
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
 * The aether_manual protocol body: builder (photo 1) or WARP-keys page
 * (photo 2), then the saved configs — all inside this protocol.
 * [connect] lets Main route home after connecting; without it the local
 * starter connects in place.
 */
@Composable
fun AetherManualBody(
    openSub: (String) -> Unit,
    connect: ((String) -> Unit)? = null,
) {
    val start = useVpnStarter()
    var page by remember { mutableStateOf("builder") }
    val doConnect: (String) -> Unit = { methodId ->
        Prefs.setSelectedMethod(methodId)
        if (connect != null) connect(methodId)
        else start(methodId, Prefs.country)
    }
    // A manual config that really connected is saved automatically.
    val connState by VpnState.state.collectAsState()
    val activeMethod by VpnState.activeMethod.collectAsState()
    val connectedSince by VpnState.connectedSince.collectAsState()
    LaunchedEffect(connState, activeMethod, connectedSince) {
        if (connState == ConnState.CONNECTED &&
            activeMethod == "aether_manual") {
            saveCurrentAetherCfg()
        }
    }
    if (page == "register") {
        WarpKeysPage(back = { page = "builder" })
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            AetherBuilderFields(
                onRegister = { page = "register" },
                connect = doConnect,
            )
            SavedAetherConfigsSection(
                connect = doConnect,
                onEdit = { page = "builder" },
            )
        }
    }
}

/** Standalone builder screen (Main can route subPage "aether" here). */
@Composable
fun AetherConfigBuilderScreen(back: () -> Unit, connect: (String) -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "head") {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                CloseButton(back)
            }
        }
        item(key = "body") {
            AetherManualBody(openSub = {}, connect = connect)
        }
        item(key = "foot") { Spacer(Modifier.height(28.dp)) }
    }
}

/**
 * Builder fields in PattNG photo-1 order and layout:
 * ✓ / AETHER header, WARP-keys pill, remarks, protocol, scan, noize,
 * exit-node, finalMask, dialMode, Psiphon, Tor, address, port, IP
 * version, other settings (collapsed), scan pill, command, log.
 */
@Composable
fun AetherBuilderFields(onRegister: () -> Unit, connect: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var showOther by remember { mutableStateOf(false) }

    val proto = prefStr("aether_manual_proto", "masque")
    val scan = prefStr("scan_mode", "balanced")
    val noize = prefStr("aether_noize", "auto")
    val psiMode = prefStr("aether_manual_psiphon_mode", "off")
    val torMode = prefStr("aether_manual_tor_mode", "off")
    val ipVersion = prefStr("ip_version", "v4")
    val exitNode = prefStr("aether_exit_node", "")
    val dialMode = prefStr("aether_dial_mode", "")
    val savedRaw = prefStr("aether_saved_configs", "")
    val savedNames = remember(savedRaw) { loadSavedAetherCfgs().map { it.name } }

    // Recompute the displayed command when any field changes.
    val tick = listOf(proto, scan, noize, psiMode, torMode, ipVersion,
        exitNode, dialMode,
        prefStr("aether_manual_transport", "h3"),
        prefStr("aether_fingerprint", "chrome"),
        prefStr("aether_opener", "auto"),
        prefStr("aether_custom_command", ""),
        prefStr("aether_masque_sni", ""), prefStr("aether_peer_addr", ""),
        prefStr("aether_peer_port", ""), prefStr("country", ""),
        prefStr("aether_outer", ""), prefStr("aether_inner", ""),
        prefStr("aether_gool_peer", ""), prefStr("aether_nat64", ""),
        prefStr("aether_dns", ""), prefStr("aether_exit_loc", ""),
        prefStr("aether_fragment_size", ""),
        prefStr("aether_fragment_delay", ""),
        prefStr("aether_ech_dns", ""), prefStr("aether_ech_domain", ""),
        prefStr("psiphon_transport", "auto"),
        prefStr("aether_psiphon_cdn_ips", ""),
        prefStr("aether_psiphon_cdn_sni", ""),
        prefStr("aether_psiphon_cdn_sets", ""),
        prefStr("aether_psiphon_tactics", ""),
        prefStr("aether_tor_bridges_mode", "auto"),
        prefStr("aether_tor_bridge_lines", ""),
        prefStr("aether_api_address", ""), prefStr("aether_api_sni", ""),
        prefStr("aether_api_host", ""),
        prefStr("aether_final_mask", ""),
        prefBool("aether_ech", false).toString(),
        prefBool("aether_fragment", false).toString(),
        prefBool("aether_psiphon_server_entries", true).toString(),
        prefBool("aether_tor_relays", false).toString()).joinToString("|")
    val command = remember(tick) {
        try { Aether.displayCommand(ctx, Aether.manualArgs(ctx)) }
        catch (_: Exception) { "" }
    }
    var editedCommand by remember(command) { mutableStateOf(command) }

    fun saveConfig() {
        if (!finalMaskValid(Prefs.str("aether_final_mask", ""))) {
            toast(ctx, tr("finalMask باید خالی یا یک JSON درست باشد",
                "finalMask must be empty or one valid JSON object",
                "finalMask دەبێت بەتاڵ بێت یان JSONێکی دروست"))
        } else {
            toast(ctx, tr("ذخیره شد: ", "Saved: ", "پاشەکەوت کرا: ") +
                saveCurrentAetherCfg() + " ✅")
        }
    }

    val defaultLabel = tr("پیش‌فرض", "Default", "بنەڕەتی")
    val chainOptions = listOf(
        "off" to tr("خاموش", "Off", "کوژاوە"),
        "chain" to tr("داخل تونل", "Inside tunnel", "لە تونێلدا"),
        "reverse" to tr("حامل تونل", "Tunnel carrier", "هەڵگری تونێل"),
        "only" to tr("تنها", "Only", "تەنیا"),
    )

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Photo header: ✓ (save) · AETHER · (✕/back lives outside)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(38.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.08f))
                    .border(1.dp, Gold.copy(alpha = 0.35f), CircleShape)
                    .clickable { saveConfig() },
                contentAlignment = Alignment.Center,
            ) {
                Text("✓", fontSize = 19.sp, fontWeight = FontWeight.Bold,
                    color = Color(0xFF2ECC71))
            }
            Text("AETHER", Modifier.weight(1f), fontSize = 21.sp,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.width(38.dp))
        }
        // WARP-keys pill -> photo-2 page.
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            OutlinedButton(onClick = onRegister,
                shape = RoundedCornerShape(999.dp)) {
                Text(tr("دریافت کلیدهای جدید WARP…",
                    "Get new WARP keys…", "وەرگرتنی کلیلی نوێی WARP…"),
                    fontSize = 14.5.sp)
            }
        }
        PattTextField(tr("ملاحظات", "Remarks", "تێبینی"), "aether_remarks")
        PattDropdown(
            tr("پروتکل", "Protocol", "پرۆتۆکۆڵ"),
            listOf("wg" to "WireGuard", "masque" to "MASQUE",
                "wiw" to "WARP-in-WARP", "mim" to "MASQUE-in-MASQUE",
                "wgmasque" to "WireGuard over MASQUE"),
            proto,
        ) { Prefs.setStr("aether_manual_proto", it) }
        PattDropdown(L("scan"), scanOptions(), scan) {
            Prefs.setStr("scan_mode", it)
        }
        PattDropdown(
            tr("مبهم‌سازی", "Obfuscation (noize)", "تێکەڵکردن"),
            listOf("auto" to L("auto"),
                "off" to tr("خاموش", "Off", "کوژاوە"),
                "light" to tr("سبک", "Light", "سووک"),
                "firewall" to tr("فایروال", "Firewall", "دیواری ئاگر"),
                "balanced" to tr("متعادل", "Balanced", "هاوسەنگ"),
                "gfw" to "GFW",
                "aggressive" to tr("تهاجمی", "Aggressive", "هێرشکار")),
            noize,
        ) { Prefs.setStr("aether_noize", it) }
        PattDropdown(
            "exit-node",
            listOf("" to "freedom ($defaultLabel)") +
                savedNames.map { it to it } +
                if (exitNode.isNotBlank() && exitNode !in savedNames)
                    listOf(exitNode to exitNode) else emptyList(),
            exitNode,
        ) { Prefs.setStr("aether_exit_node", it) }
        PattTextField(
            tr("JSON خام finalMask برای exit-node، قالب: { FinalMaskObject }",
                "Raw finalMask JSON for exit-node, template: " +
                    "{ FinalMaskObject }",
                "JSONی خاوی finalMask بۆ exit-node، قالب: " +
                    "{ FinalMaskObject }"),
            "aether_final_mask", singleLine = false, helper = defaultLabel)
        PattDropdown(
            "exit-node dialMode",
            listOf("" to defaultLabel, "oob.0" to "oob.0") +
                if (dialMode.isNotBlank() && dialMode != "oob.0")
                    listOf(dialMode to dialMode) else emptyList(),
            dialMode, helper = defaultLabel,
        ) { Prefs.setStr("aether_dial_mode", it) }
        PattDropdown(tr("سایفون", "Psiphon", "سایفۆن"), chainOptions,
            psiMode) { Prefs.setStr("aether_manual_psiphon_mode", it) }
        PattDropdown(tr("تور (Tor)", "Tor", "تۆر (Tor)"), chainOptions,
            torMode) { Prefs.setStr("aether_manual_tor_mode", it) }
        PattTextField(tr("نشانی", "Address", "ناونیشان"), "aether_peer_addr")
        PattTextField(tr("پورت", "Port", "پۆرت"), "aether_peer_port")
        PattDropdown(
            tr("نسخهٔ IP", "IP version", "وەشانی IP"),
            listOf("v4" to "IPv4", "v6" to "IPv6",
                "both" to tr("هر دو", "Both", "هەردووکیان")),
            ipVersion,
        ) { Prefs.setStr("ip_version", it) }

        // «تنظیمات دیگر» collapsible: every other real field lives here.
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .clickable { showOther = !showOther }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(tr("تنظیمات دیگر", "Other settings", "ڕێکخستنی تر"),
                Modifier.weight(1f), fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold)
            Text(if (showOther) "▲" else "▼", fontSize = 14.sp)
        }
        if (showOther) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (proto in listOf("masque", "mim", "wgmasque")) {
                    PattDropdown(
                        tr("حمل‌ونقل MASQUE", "MASQUE transport",
                            "گواستنەوەی MASQUE"),
                        listOf("h3" to "HTTP/3", "h2" to "HTTP/2"),
                        prefStr("aether_manual_transport", "h3"),
                    ) { Prefs.setStr("aether_manual_transport", it) }
                    PattTextField("SNI MASQUE", "aether_masque_sni",
                        "www.cloudflare.com")
                    PattSwitchRow(
                        tr("تکه‌تکه‌کردن ClientHello",
                            "Fragment ClientHello", "پارچەکردنی ClientHello"),
                        tr("فقط روی HTTP/2", "HTTP/2 only",
                            "تەنیا لەسەر HTTP/2"),
                        prefBool("aether_fragment", false),
                    ) { Prefs.setBool("aether_fragment", it) }
                    if (prefBool("aether_fragment", false)) {
                        PattTextField(tr("اندازهٔ تکه", "Fragment size",
                            "قەبارەی پارچە"), "aether_fragment_size")
                        PattTextField(tr("تأخیر تکه", "Fragment delay",
                            "دواکەوتنی پارچە"), "aether_fragment_delay")
                    }
                    PattSwitchRow(
                        "Encrypted Client Hello (ECH)", "",
                        prefBool("aether_ech", false),
                    ) { Prefs.setBool("aether_ech", it) }
                    if (prefBool("aether_ech", false)) {
                        PattTextField(tr("DNS برای ECH", "ECH DNS",
                            "DNS بۆ ECH"), "aether_ech_dns", "udp://1.1.1.1")
                        PattTextField(tr("دامنهٔ ECH", "ECH domain",
                            "دۆمەینی ECH"), "aether_ech_domain",
                            "cloudflare-ech.com")
                    }
                    PattDropdown(
                        tr("اثر انگشت", "Fingerprint", "پەنجەمۆر"),
                        fingerprintOptions(),
                        prefStr("aether_fingerprint", "chrome"),
                    ) { Prefs.setStr("aether_fingerprint", it) }
                    if (prefStr("aether_manual_transport", "h3") == "h3") {
                        PattDropdown(
                            "opener",
                            listOf("auto" to L("auto"), "stun" to "STUN",
                                "quic-v2" to "QUIC v2",
                                "off" to tr("خاموش", "Off", "کوژاوە")),
                            prefStr("aether_opener", "auto"),
                        ) { Prefs.setStr("aether_opener", it) }
                    }
                }
                if (psiMode != "off") {
                    PattDropdown(
                        tr("حمل‌ونقل سایفون", "Psiphon transport",
                            "گواستنەوەی سایفۆن"),
                        listOf("auto" to L("auto"), "cdn" to "CDN",
                            "direct" to tr("مستقیم", "Direct", "ڕاستەوخۆ")),
                        prefStr("psiphon_transport", "auto"),
                    ) { Prefs.setStr("psiphon_transport", it) }
                    PattDropdown(
                        L("country"),
                        listOf("" to L("auto")) + Catalog.countries
                            .filter { it.first.isNotBlank() }
                            .map { it.first to
                                "${flagEmoji(it.first)} " +
                                    countryFaName(it.first) },
                        prefStr("country", ""),
                    ) { Prefs.setStr("country", it) }
                    PattTextField("CDN IPs", "aether_psiphon_cdn_ips")
                    PattTextField("CDN SNI", "aether_psiphon_cdn_sni")
                    PattTextField("CDN sets", "aether_psiphon_cdn_sets")
                    PattTextField("tactics (0/1)", "aether_psiphon_tactics")
                    PattSwitchRow(
                        tr("فهرست سرور داخلی سایفون",
                            "Built-in Psiphon server list",
                            "لیستی ڕاژەی ناوخۆیی سایفۆن"),
                        "--psiphon-server-entries shipped-list",
                        prefBool("aether_psiphon_server_entries", true),
                    ) { Prefs.setBool("aether_psiphon_server_entries", it) }
                }
                if (torMode != "off") {
                    PattDropdown(
                        tr("پل‌های تور", "Tor bridges", "پردەکانی تۆر"),
                        listOf("auto" to L("auto"),
                            "on" to tr("از اول پل", "Bridges first",
                                "سەرەتا پرد"),
                            "off" to tr("بدون پل", "No bridges", "بەبێ پرد")),
                        prefStr("aether_tor_bridges_mode", "auto"),
                    ) { Prefs.setStr("aether_tor_bridges_mode", it) }
                    PattTextField(tr("خط پل (هر خط یکی)",
                        "Bridge lines (one per line)",
                        "دێڕی پرد (هەر دێڕێک یەکێک)"),
                        "aether_tor_bridge_lines", singleLine = false)
                    PattSwitchRow(tr("رله‌های تور", "Tor relays",
                        "ڕێڵەکانی تۆر"), "",
                        prefBool("aether_tor_relays", false),
                    ) { Prefs.setBool("aether_tor_relays", it) }
                }
                if (proto in listOf("wiw", "mim")) {
                    PattTextField(tr("هاپ بیرونی (آی‌پی:پورت)",
                        "Outer hop (ip:port)", "هۆپی دەرەکی (ip:port)"),
                        "aether_outer")
                    PattTextField(tr("هاپ داخلی (آی‌پی:پورت)",
                        "Inner hop (ip:port)", "هۆپی ناوەکی (ip:port)"),
                        "aether_inner")
                }
                if (proto == "wgmasque") {
                    PattTextField(tr("اندپوینت وایرگارد داخلی",
                        "Inner WireGuard endpoint",
                        "خاڵی کۆتایی وایەرگاردی ناوەکی"), "aether_gool_peer")
                    PattTextField("NAT64", "aether_nat64")
                }
                PattTextField(tr("DNS داخل تونل", "Tunnel DNS",
                    "DNSی ناو تونێل"), "aether_dns")
                PattTextField(tr("کشور خروجی اجباری (مثل !IR)",
                    "Forced exit country (e.g. !IR)",
                    "وڵاتی دەرچوونی ناچاری (وەک !IR)"), "aether_exit_loc")
                PattTextField("tcpUserTimeout", "aether_tcp_user_timeout")
                PattTextField("targetStrategy", "aether_target_strategy")
                PattTextField(tr("نشانی API", "API address",
                    "ناونیشانی API"), "aether_api_address")
                PattTextField(tr("نام سرور API (SNI)", "API server name (SNI)",
                    "ناوی ڕاژەی API (SNI)"), "aether_api_sni")
                PattTextField(tr("میزبان API", "API host", "خانەخوێی API"),
                    "aether_api_host")
                PattIntField(tr("پورت شنود", "Listen port", "پۆرتی گوێگرتن"),
                    "local_port", 10808)
                PattSwitchRow(
                    tr("نشانی شنود شبکهٔ محلی (0.0.0.0)",
                        "LAN listen address (0.0.0.0)",
                        "ناونیشانی گوێگرتنی تۆڕی ناوخۆیی (0.0.0.0)"),
                    "", prefBool("lan_share", false),
                ) { Prefs.setBool("lan_share", it) }
            }
        }

        // Scan pill (photo) + cancel while scanning.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            PattPillButton(
                tr("اسکن برای یافتن سرور", "Scan for a server",
                    "سکان بۆ دۆزینەوەی ڕاژە"),
                enabled = busy.isEmpty(),
                modifier = Modifier.fillMaxWidth(0.62f),
            ) {
                busy = "scan"
                result = tr("در حال اسکن سرور…", "Scanning for a server…",
                    "سکانکردنی ڕاژە…")
                scope.launch {
                    val r = Aether.scanOnce(ctx)
                    if (r.isSuccess) saveCurrentAetherCfg()
                    result = r.getOrNull()?.let {
                        tr("سرور پیدا شد و در نشانی/پورت نوشته شد: ",
                            "Server found, written to address/port: ",
                            "ڕاژە دۆزرایەوە و لە ناونیشان/پۆرت نووسرا: ") +
                            "$it ✅"
                    } ?: tr("اسکن نشد: ", "Scan failed: ",
                        "سکان نەبوو: ") + "${r.exceptionOrNull()?.message}"
                    busy = ""
                }
            }
            if (busy == "scan") {
                OutlinedButton(onClick = { Aether.cancelScan() }) {
                    Text(tr("لغو اسکن", "Cancel scan", "هەڵوەشاندنەوەی سکان"))
                }
            }
        }
        AetherCommandBox(command, editedCommand,
            onEdited = { editedCommand = it },
            onUseSettings = {
                Prefs.setStr("aether_custom_command", "")
                editedCommand = command
            })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (!finalMaskValid(Prefs.str("aether_final_mask", ""))) {
                    toast(ctx, tr(
                        "finalMask باید خالی یا یک JSON درست باشد",
                        "finalMask must be empty or one valid JSON object",
                        "finalMask دەبێت بەتاڵ بێت یان JSONێکی دروست"))
                    return@Button
                }
                Prefs.setStr("aether_custom_command",
                    if (editedCommand.trim() != command.trim())
                        editedCommand.trim() else "")
                saveCurrentAetherCfg()
                connect("aether_manual")
            }, modifier = Modifier.weight(1f).height(50.dp)) {
                Text(tr("اتصال با همین کانفیگ", "Connect with this config",
                    "پەیوەندی بەم کانفیگە"), fontSize = 15.sp, maxLines = 1)
            }
            OutlinedButton(onClick = { saveConfig() },
                modifier = Modifier.weight(1f).height(50.dp)) {
                Text(tr("ذخیرهٔ کانفیگ", "Save config",
                    "پاشەکەوتکردنی کانفیگ"), fontSize = 15.sp, maxLines = 1)
            }
        }
        if (result.isNotBlank()) Text(result, fontSize = 13.5.sp)
        AetherLogBox()
    }
}

fun fingerprintOptions(): List<Pair<String, String>> = listOf(
    "chrome" to "Chrome", "chrome120" to "Chrome 120",
    "firefox" to "Firefox", "python" to "Semi-Python", "go" to "Go",
)

/**
 * WARP-keys page in PattNG photo-2 order and layout: key type radios,
 * API address / SNI / host, fragment + ECH toggles with descriptions,
 * fingerprint, exit-node, finalMask, dialMode, get-keys pill, command, log.
 */
@Composable
fun WarpKeysPage(back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val choice = prefStr("aether_register_choice", "all")
    val fingerprint = prefStr("reg_fingerprint", "chrome")
    val exitNode = prefStr("reg_exit_node", "")
    val dialMode = prefStr("reg_dial_mode", "")
    val savedRaw = prefStr("aether_saved_configs", "")
    val savedNames = remember(savedRaw) { loadSavedAetherCfgs().map { it.name } }
    val defaultLabel = tr("پیش‌فرض", "Default", "بنەڕەتی")

    val tick = listOf(choice, fingerprint, exitNode, dialMode,
        prefStr("reg_api_address", ""), prefStr("reg_api_sni", ""),
        prefStr("reg_api_host", ""), prefStr("reg_final_mask", ""),
        prefStr("reg_fragment_size", ""), prefStr("reg_fragment_delay", ""),
        prefStr("reg_ech_dns", ""), prefStr("reg_ech_domain", ""),
        prefBool("reg_fragment", false).toString(),
        prefBool("reg_ech", false).toString()).joinToString("|")
    val command = remember(tick) {
        try {
            Aether.displayCommand(ctx,
                listOf(Aether.binary(ctx).absolutePath) +
                    Aether.registerArgs(choice))
        } catch (_: Exception) { "" }
    }
    var editedCommand by remember(command) { mutableStateOf(command) }

    fun apiOptions(current: String): List<Pair<String, String>> =
        listOf("" to defaultLabel,
            "api.devices.cloudflare.com" to "api.devices.cloudflare.com",
            "api.cloudflareclient.com" to "api.cloudflareclient.com") +
            if (current.isNotBlank() &&
                current !in listOf("api.devices.cloudflare.com",
                    "api.cloudflareclient.com"))
                listOf(current to current) else emptyList()

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(38.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.08f))
                    .border(1.dp, Gold.copy(alpha = 0.35f), CircleShape)
                    .clickable { back() },
                contentAlignment = Alignment.Center,
            ) {
                Text(if (L.rtl) "→" else "←", fontSize = 19.sp,
                    fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(10.dp))
            Text(tr("دریافت کلیدهای جدید WARP", "Get new WARP keys",
                "وەرگرتنی کلیلی نوێی WARP"),
                fontSize = 20.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(tr("دریافت کلید جدید برای", "Get a new key for",
            "وەرگرتنی کلیلی نوێ بۆ"), fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f))
        Column {
            listOf(
                "all" to tr("همه", "All", "هەموو"),
                "wg" to "WireGuard",
                "masque" to "MASQUE",
                "wiw" to "WARP-in-WARP",
                "mim" to "MASQUE-in-MASQUE",
                "gool" to "WireGuard over MASQUE",
            ).forEach { (id, label) ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .clickable {
                            Prefs.setStr("aether_register_choice", id)
                        }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = choice == id, onClick = {
                        Prefs.setStr("aether_register_choice", id)
                    })
                    Text(label, fontSize = 16.sp,
                        fontWeight = if (choice == id) FontWeight.Bold
                        else FontWeight.Normal)
                }
            }
        }
        PattDropdown(tr("نشانی API", "API address", "ناونیشانی API"),
            apiOptions(prefStr("reg_api_address", "")),
            prefStr("reg_api_address", ""), helper = defaultLabel,
        ) { Prefs.setStr("reg_api_address", it) }
        PattDropdown(tr("نام سرور API (SNI)", "API server name (SNI)",
            "ناوی ڕاژەی API (SNI)"),
            apiOptions(prefStr("reg_api_sni", "")),
            prefStr("reg_api_sni", ""), helper = defaultLabel,
        ) { Prefs.setStr("reg_api_sni", it) }
        PattDropdown(tr("میزبان API", "API host", "خانەخوێی API"),
            apiOptions(prefStr("reg_api_host", "")),
            prefStr("reg_api_host", ""),
            helper = tr(
                "خالی بگذارید تا api.devices.cloudflare.com استفاده شود؛ اگر " +
                    "پاسخی ندهد و نام سرور هم خالی باشد، " +
                    "api.cloudflareclient.com استفاده می‌شود. Cloudflare نام " +
                    "سروری را که با میزبان فرق داشته باشد نمی‌پذیرد.",
                "Leave empty to use api.devices.cloudflare.com; if it does " +
                    "not answer and the server name is also empty, " +
                    "api.cloudflareclient.com is used. Cloudflare rejects a " +
                    "server name that differs from the host.",
                "بەتاڵی بهێڵە بۆ api.devices.cloudflare.com؛ ئەگەر وەڵام " +
                    "نەداتەوە و ناوی ڕاژەش بەتاڵ بێت، " +
                    "api.cloudflareclient.com بەکاردێت."),
        ) { Prefs.setStr("reg_api_host", it) }
        PattSwitchRow(
            tr("تکه‌تکه کردن ClientHello", "Fragment ClientHello",
                "پارچەکردنی ClientHello"),
            tr("ClientHello درخواست‌های WARP API را تکه‌تکه می‌فرستد، برای " +
                "شبکه‌هایی که نام API را فیلتر می‌کنند.",
                "Fragments the ClientHello of WARP API requests, for " +
                    "networks that filter the API name.",
                "ClientHelloی داواکارییەکانی WARP API پارچە دەکات، بۆ " +
                    "تۆڕەکان کە ناوی API فلتەر دەکەن."),
            prefBool("reg_fragment", false),
        ) { Prefs.setBool("reg_fragment", it) }
        if (prefBool("reg_fragment", false)) {
            PattTextField(tr("اندازهٔ تکه", "Fragment size", "قەبارەی پارچە"),
                "reg_fragment_size")
            PattTextField(tr("تأخیر تکه", "Fragment delay",
                "دواکەوتنی پارچە"), "reg_fragment_delay")
        }
        PattSwitchRow(
            "Encrypted Client Hello (ECH)",
            tr("نام سرور را در درخواست‌های WARP API پنهان می‌کند؛ بدون کلید " +
                "ECH قابل استفاده، هیچ کلید WARP درخواست نمی‌شود.",
                "Hides the server name in WARP API requests; without a " +
                    "usable ECH key, no WARP key is requested.",
                "ناوی ڕاژە لە داواکارییەکانی WARP API دەشارێتەوە؛ بەبێ " +
                    "کلیلی ECHی بەکارهێنراو، هیچ کلیلی WARP داوا ناکرێت."),
            prefBool("reg_ech", false),
        ) { Prefs.setBool("reg_ech", it) }
        if (prefBool("reg_ech", false)) {
            PattTextField(tr("DNS برای ECH", "ECH DNS", "DNS بۆ ECH"),
                "reg_ech_dns", "udp://1.1.1.1")
            PattTextField(tr("دامنهٔ ECH", "ECH domain", "دۆمەینی ECH"),
                "reg_ech_domain", "cloudflare-ech.com")
        }
        PattDropdown(tr("اثر انگشت", "Fingerprint", "پەنجەمۆر"),
            fingerprintOptions(), fingerprint,
        ) { Prefs.setStr("reg_fingerprint", it) }
        PattDropdown(
            "exit-node",
            listOf("" to "freedom ($defaultLabel)") +
                savedNames.map { it to it } +
                if (exitNode.isNotBlank() && exitNode !in savedNames)
                    listOf(exitNode to exitNode) else emptyList(),
            exitNode,
        ) { Prefs.setStr("reg_exit_node", it) }
        PattTextField(
            tr("JSON خام finalMask برای exit-node، قالب: { FinalMaskObject }",
                "Raw finalMask JSON for exit-node, template: " +
                    "{ FinalMaskObject }",
                "JSONی خاوی finalMask بۆ exit-node، قالب: " +
                    "{ FinalMaskObject }"),
            "reg_final_mask", singleLine = false, helper = defaultLabel)
        PattDropdown(
            "exit-node dialMode",
            listOf("" to defaultLabel, "oob.0" to "oob.0") +
                if (dialMode.isNotBlank() && dialMode != "oob.0")
                    listOf(dialMode to dialMode) else emptyList(),
            dialMode, helper = defaultLabel,
        ) { Prefs.setStr("reg_dial_mode", it) }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            PattPillButton(
                if (busy) tr("در حال دریافت کلید…", "Getting keys…",
                    "وەرگرتنی کلیڵ…")
                else tr("دریافت کلیدهای جدید WARP", "Get new WARP keys",
                    "وەرگرتنی کلیلی نوێی WARP"),
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(0.72f),
            ) {
                if (!finalMaskValid(Prefs.str("reg_final_mask", ""))) {
                    toast(ctx, tr(
                        "finalMask باید خالی یا یک JSON درست باشد",
                        "finalMask must be empty or one valid JSON object",
                        "finalMask دەبێت بەتاڵ بێت یان JSONێکی دروست"))
                    return@PattPillButton
                }
                val edited = editedCommand.trim()
                if (edited != command.trim()) {
                    if (!edited.contains("--register")) {
                        toast(ctx, tr("فرمان دستی باید --register داشته باشد",
                            "The hand-edited command must contain --register",
                            "فەرمانە دەستییەکە دەبێت --registerی تێدابێت"))
                        return@PattPillButton
                    }
                    Prefs.setStr("reg_custom_command", edited)
                } else {
                    Prefs.setStr("reg_custom_command", "")
                }
                busy = true
                result = tr("در حال گرفتن کلید جدید WARP…",
                    "Getting new WARP keys…", "وەرگرتنی کلیلی نوێی WARP…")
                scope.launch {
                    val r = Aether.registerKeys(ctx, choice)
                    if (r.isSuccess) saveCurrentAetherCfg()
                    result = r.getOrNull()
                        ?: tr("نشد: ", "Failed: ", "نەبوو: ") +
                            "${r.exceptionOrNull()?.message}"
                    busy = false
                }
            }
        }
        if (result.isNotBlank()) Text(result, fontSize = 13.5.sp)
        AetherCommandBox(command, editedCommand,
            onEdited = { editedCommand = it },
            onUseSettings = {
                Prefs.setStr("reg_custom_command", "")
                editedCommand = command
            })
        AetherLogBox()
    }
}

/**
 * Saved Aether configs inside the aether_manual protocol: name, its
 * protocols under it, ping, select / connect / edit / test / delete,
 * plus a test-all-configs button. Persisted; never silently dropped.
 */
@Composable
fun SavedAetherConfigsSection(
    connect: (String) -> Unit,
    onEdit: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val startEx = useVpnStarterEx()
    val raw = prefStr("aether_saved_configs", "")
    val configs = remember(raw) { loadSavedAetherCfgs() }
    val selected = prefStr("aether_selected_config", "")
    var deleteName by remember { mutableStateOf("") }
    var testingName by remember { mutableStateOf("") }
    var testingAll by remember { mutableStateOf(false) }
    var cancelTest by remember { mutableStateOf(false) }
    val results = remember { mutableStateMapOf<String, String>() }

    // Really test one saved config, then restore the builder exactly as
    // it was (fields + selection), so testing never destroys work.
    suspend fun testOne(cfg: SavedAetherCfg) {
        val def = Methods.byId("aether_manual")
        val snapshot = currentAetherCfgFields()
        val prevSelectedCfg = Prefs.str("aether_selected_config", "")
        val prevSelectedMethod = Prefs.selectedMethod
        val prevProxy = Prefs.proxyOnly
        if (prevProxy) Prefs.setBool("proxy_only", false)
        applySavedAetherCfg(cfg)
        testingName = cfg.name
        val r = runOneTest(ctx, startEx, def, 15_000L) { cancelTest }
        stopVpn(ctx)
        val ping = savedPingMs(def.id) ?: 0L
        Prefs.setLong("aether_cfg_ping_${cfg.name.hashCode()}", ping)
        Prefs.setStr("aether_cfg_result_${cfg.name.hashCode()}", r)
        results[cfg.name] = r
        applyAetherCfgFields(snapshot)
        Prefs.setStr("aether_selected_config", prevSelectedCfg)
        Prefs.setSelectedMethod(prevSelectedMethod)
        if (prevProxy) Prefs.setBool("proxy_only", true)
        testingName = ""
    }

    if (deleteName.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { deleteName = "" },
            title = { Text(tr("حذف کانفیگ؟", "Delete config?",
                "سڕینەوەی کانفیگ؟")) },
            text = {
                Text(tr("«$deleteName» برای همیشه حذف شود؟",
                    "Delete “$deleteName” for good?",
                    "«$deleteName» بۆ هەمیشە بسڕدرێتەوە؟"))
            },
            confirmButton = {
                Button(onClick = {
                    deleteSavedAetherCfg(deleteName)
                    toast(ctx, tr("حذف شد", "Deleted", "سڕدرایەوە"))
                    deleteName = ""
                }) { Text(tr("حذف", "Delete", "سڕینەوە")) }
            },
            dismissButton = {
                OutlinedButton(onClick = { deleteName = "" }) {
                    Text(tr("نه", "No", "نا"))
                }
            },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("کانفیگ‌های ذخیره‌شده", "Saved configs",
                "کانفیگە پاشەکەوتکراوەکان"),
                Modifier.weight(1f), fontWeight = FontWeight.Bold,
                fontSize = 17.sp)
            if (testingAll || testingName.isNotBlank()) {
                SmallChip(tr("⏹ توقف تست", "⏹ Stop test",
                    "⏹ وەستاندنی تاقیکردنەوە")) { cancelTest = true }
            } else if (configs.isNotEmpty()) {
                SmallChip(tr("تست کانفیگ‌ها", "Test configs",
                    "تاقیکردنەوەی کانفیگەکان")) {
                    testingAll = true; cancelTest = false
                    scope.launch {
                        for (cfg in configs) {
                            if (cancelTest) break
                            testOne(cfg)
                        }
                        testingAll = false
                    }
                }
            }
        }
        if (configs.isEmpty()) {
            GlassPanel(Modifier.fillMaxWidth()) {
                Text(tr("هنوز کانفیگ ذخیره‌شده‌ای نیست. بالا یک کانفیگ بساز " +
                    "و ذخیره کن؛ اینجا می‌ماند.",
                    "No saved config yet. Build one above and save it; " +
                        "it stays here.",
                    "هێشتا کانفیگی پاشەکەوتکراو نییە. لە سەرەوە یەکێک " +
                        "دروست بکە و پاشەکەوتی بکە؛ لێرە دەمێنێتەوە."),
                    fontSize = 14.sp)
            }
        }
        configs.forEach { cfg ->
            val isSelected = cfg.name == selected
            val pingKey = "aether_cfg_ping_${cfg.name.hashCode()}"
            val ping = if (Prefs.str(pingKey, "").isNotBlank() ||
                Prefs.all().containsKey(pingKey))
                Prefs.long(pingKey, 0L) else null
            val resultText = results[cfg.name]
                ?: Prefs.str("aether_cfg_result_${cfg.name.hashCode()}", "")
            GlassPanel(Modifier.fillMaxWidth(), selected = isSelected,
                onClick = {
                    applySavedAetherCfg(cfg)
                    toast(ctx, tr("انتخاب شد: ", "Selected: ",
                        "هەڵبژێردرا: ") + cfg.name)
                }) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(cfg.name, Modifier.weight(1f), fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        PingBadge(ping, testingName == cfg.name)
                        if (isSelected) Text("  ✅", fontSize = 15.sp)
                    }
                    Text(aetherCfgSummary(cfg.fields), fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.72f))
                    if (cfg.savedAt > 0) {
                        Text(DateFormat.getDateTimeInstance(
                            DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(cfg.savedAt)),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.5f))
                    }
                    if (resultText.isNotBlank() &&
                        testingName != cfg.name) {
                        Text(resultText, fontSize = 12.5.sp,
                            color = if (resultText.startsWith("✅"))
                                Color(0xFF66BB6A) else Color(0xFFE57373))
                    }
                    FlowRowChips {
                        SmallChip(tr("انتخاب", "Select", "هەڵبژاردن")) {
                            applySavedAetherCfg(cfg)
                            toast(ctx, tr("انتخاب شد: ", "Selected: ",
                                "هەڵبژێردرا: ") + cfg.name)
                        }
                        SmallChip(L("connect")) {
                            applySavedAetherCfg(cfg)
                            connect("aether_manual")
                        }
                        SmallChip(tr("ویرایش", "Edit", "دەستکاری")) {
                            applySavedAetherCfg(cfg)
                            onEdit()
                            toast(ctx, tr("ویرایش: ", "Editing: ",
                                "دەستکاری: ") + cfg.name)
                        }
                        SmallChip(L("test"),
                            enabled = testingName.isBlank() && !testingAll) {
                            cancelTest = false
                            scope.launch { testOne(cfg) }
                        }
                        SmallChip(tr("حذف", "Delete", "سڕینەوە")) {
                            deleteName = cfg.name
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FlowRowChips(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

// ---------------------------------------------------------------------------
// Real protocol tests. Fast = representatives only, same-mechanism results
// copied, hard ~110s budget (<= ~2 min). Deep = every connectable protocol
// really connected one by one with longer caps, no copying. Ping written
// per method: test_ping_<id> (>0 ok, 0 failed) + test_result_<id> text.
// ---------------------------------------------------------------------------

private val TestDuplicates = mapOf(
    "ai" to "psiphon_wg",
    "game" to "wg",
    "iran_config" to "sni",
)
private val TestSelectors = listOf("quick", "scout", "mae", "smart")
private val ConfigMethodIds = listOf(
    "studio", "singbox", "outline", "private", "proton", "windscribe",
    "mullvad", "hysteria2", "tuic", "shadowtls", "naiveproxy")

/** Representatives in priority order (most likely to work first). */
private val TestOrder = listOf(
    "wg", "masque", "psiphon_wg", "gool", "free", "dns_sanction",
    "dns_changer", "sni", "direct", "wiw", "mim", "psiphon",
    "psiphon_masque", "tor_wg", "tor", "tor_masque", "aether_manual",
    "aethon_config") + ConfigMethodIds

/** Connectable catalog entries (store/tools/INFO never appear). */
fun connectableMethods(): List<MethodDef> = Methods.all.filter {
    it.kind != Kind.INFO && it.kind != Kind.TOOL &&
        it.id != "store" && it.id != "tools"
}

fun testTimeoutMs(def: MethodDef): Long = 18_000L // service hard cap 15s + stop grace

/** Deep test caps: patient enough for Psiphon/Tor to really come up. */
fun deepTestTimeoutMs(def: MethodDef): Long = 33_000L // service hard cap 30s + stop grace

private fun hasStoredConfig(def: MethodDef): Boolean =
    Prefs.str("config_${def.id}", "").isNotBlank() ||
        (def.id == "aether_manual" &&
            Prefs.str("aether_saved_configs", "").isNotBlank())

/**
 * Really connect one method in test_mode and report honestly.
 * Saves test_result_<id> + test_ping_<id>; caller restores
 * selection/proxy afterwards.
 */
suspend fun runOneTest(
    ctx: Context,
    startEx: (String, String, Boolean, String) -> Unit,
    def: MethodDef,
    timeoutMs: Long,
    depth: String = "fast",
    cancelled: () -> Boolean,
): String {
    fun save(r: String, ping: Long = 0L): String {
        Prefs.setStr("test_result_${def.id}", r)
        Prefs.setLong("test_ping_${def.id}", ping)
        return r
    }
    if (def.kind == Kind.INFO || def.kind == Kind.TOOL)
        return save("⏭ " + tr("تست اتصال ندارد", "No connection test",
            "تاقیکردنەوەی پەیوەندی نییە"))
    if (def.id in ConfigMethodIds && !hasStoredConfig(def))
        return save("⏭ " + tr("کانفیگ ندارد", "No config", "کانفیگی نییە"))
    stopVpn(ctx)
    var idleWait = 0L
    while (VpnState.state.value != ConnState.IDLE && idleWait < 3_000L &&
        !cancelled()) {
        delay(200); idleWait += 200
    }
    if (cancelled()) return save("⏹ " + tr("تست متوقف شد", "Test stopped",
        "تاقیکردنەوە وەستا"))
    val country = if (def.id == "aethon_config")
        Prefs.str("aethon_country", "") else Prefs.country
    startEx(def.id, country, true, depth)
    val deadline = System.currentTimeMillis() + timeoutMs
    var result = ""
    var resultPing = 0L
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
                resultPing = if (ping > 0) ping else 0L
                val ip = VpnState.exitIp.value
                result = "✅ " + tr("وصل شد", "Connected", "پەیوەست بوو") +
                    (if (ping > 0) " · پینگ ${ping}ms" else "") +
                    (if (ip.isNotBlank())
                        " · ${flagEmoji(VpnState.exitCountry.value)} $ip"
                    else "")
                break
            }
            ConnState.PROXY -> {
                result = "❌ " + tr("فقط پروکسی محلی شد، تونل کامل نشد",
                    "Only local proxy, no full tunnel",
                    "تەنیا پرۆکسی ناوخۆیی بوو، تونێلی تەواو نەبوو")
                break
            }
            ConnState.ERROR -> {
                result = "❌ " + tr("وصل نشد: ", "Failed: ", "نەبوو: ") +
                    VpnState.detail.value.take(80)
                break
            }
            else -> Unit
        }
    }
    if (result.isEmpty()) result = if (cancelled())
        "⏹ " + tr("تست متوقف شد", "Test stopped", "تاقیکردنەوە وەستا")
    else "❌ " + tr("در ${timeoutMs / 1000} ثانیه وصل نشد",
        "Did not connect in ${timeoutMs / 1000}s",
        "لە ${timeoutMs / 1000} چرکەدا پەیوەست نەبوو")
    stopVpn(ctx)
    return save(result, resultPing)
}

/**
 * Best full-tunnel method from saved test results (lowest real ping),
 * or null. DNS/direct/selectors never win auto-connect.
 */
fun bestTestedMethod(): MethodDef? {
    return connectableMethods()
        .filter { it.id !in TestSelectors && it.id !in TestDuplicates.keys }
        .filter {
            it.kind == Kind.AETHER || it.kind == Kind.XRAY ||
                it.kind == Kind.POOL || it.id == "aethon_config" ||
                it.id in ConfigMethodIds
        }
        .mapNotNull { m ->
            val r = Prefs.str("test_result_${m.id}", "")
            if (!r.startsWith("✅")) null
            else m to (savedPingMs(m.id)?.takeIf { it > 0 } ?: 9_999L)
        }
        .minByOrNull { it.second }?.first
}

// ---------------------------------------------------------------------------
// Protocols tab (Aimobix-style menu): auto-connect + fast/deep test on top,
// then small group buttons with small protocol names. Aether methods live
// inside the Aether group; aether_manual / aethon_config stand alone.
// Tapping a single protocol selects it (saved) and goes Home, where the
// big K connects it and «تنظیمات پروتکل» opens its settings. Inside a
// group its methods sit side by side, each selectable / testable alone.
// Tiles show ping + test + guide only — no installed/size/description.
// ---------------------------------------------------------------------------

/** Group label: known keys get three languages, anything else is shown raw. */
fun groupLabel(group: String, members: List<MethodDef>): String {
    if (members.size == 1 &&
        (group == members[0].id || group.isBlank())) {
        return methodName(members[0])
    }
    return when (group.lowercase()) {
        "aether", "cloudflare", "warp" -> "Aether"
        "smart", "auto" -> tr("هوشمند", "Smart", "زیرەک")
        "xray", "config", "configs" -> "Xray"
        "dns" -> "DNS"
        "accounts", "account" -> tr("حساب‌ها", "Accounts", "هەژمارەکان")
        "independent" -> tr("مستقل", "Independent", "سەربەخۆ")
        "modes", "mode" -> tr("حالت‌ها", "Modes", "دۆخەکان")
        "singbox" -> "sing-box"
        "psiphon" -> tr("سایفون", "Psiphon", "سایفۆن")
        "tor" -> tr("تور", "Tor", "تۆر")
        else -> group
    }
}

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
    var openGroup by remember { mutableStateOf("") }
    var detailId by remember { mutableStateOf("") }
    val results = remember { mutableStateMapOf<String, String>() }
    guideFor?.let { GuideDialog(it) { guideFor = null } }

    val methods = remember { connectableMethods() }
    // Ordered groups exactly as the model declares them.
    val groups = remember(methods) {
        val byGroup = LinkedHashMap<String, MutableList<MethodDef>>()
        methods.forEach { m ->
            byGroup.getOrPut(m.group.ifBlank { m.id }) { mutableListOf() }
                .add(m)
        }
        // Model-declared display order first, unknown groups after.
        val ordered = Methods.groups.map { it.first }
            .filter { byGroup.containsKey(it) }
            .map { it to byGroup.getValue(it).toList() }
        val rest = byGroup.entries
            .filter { e -> Methods.groups.none { it.first == e.key } }
            .map { it.key to it.value.toList() }
        ordered + rest
    }

    // Settings of one protocol, opened from its tile (✕ returns here).
    if (detailId.isNotEmpty()) {
        MethodDetailScreen(
            Methods.byId(detailId), accent,
            back = { detailId = "" },
            openSub = openSub,
        )
        return
    }

    fun launchTestAll(deep: Boolean, connectBestAfter: Boolean) {
        if (testing) return
        testing = true; cancelTest = false
        scope.launch {
            val prevSelected = Prefs.selectedMethod
            val prevProxy = Prefs.proxyOnly
            if (prevProxy) Prefs.setBool("proxy_only", false)
            val queue: List<MethodDef> = if (deep) {
                // Every connectable protocol, priority order first.
                val ordered = TestOrder.mapNotNull { id ->
                    methods.firstOrNull { it.id == id }
                }
                ordered + methods.filter { it !in ordered }
            } else {
                TestOrder.mapNotNull { id ->
                    methods.firstOrNull { it.id == id }
                }
            }
            testTotal = queue.size; testDone = 0
            val budgetEnd = System.currentTimeMillis() +
                if (deep) 20 * 60_000L else 110_000L
            for (m in queue) {
                if (cancelTest) break
                testDone++
                testingId = m.id
                val remaining = budgetEnd - System.currentTimeMillis()
                if (remaining < 4_000L) {
                    val r = "⏭ " + tr("به سقف زمانی تست رسید",
                        "Test time budget reached",
                        "گەیشتە سنووری کاتی تاقیکردنەوە")
                    results[m.id] = r
                    Prefs.setStr("test_result_${m.id}", r)
                    Prefs.setLong("test_ping_${m.id}", 0L)
                    continue
                }
                testProgress = tr("تست", "Test", "تاقیکردنەوە") +
                    " $testDone/${queue.size}: ${methodName(m)}…"
                val cap = if (deep) deepTestTimeoutMs(m)
                    else testTimeoutMs(m)
                results[m.id] = runOneTest(
                    ctx, startEx, m, minOf(cap, remaining),
                    if (deep) "deep" else "fast") { cancelTest }
            }
            testingId = ""
            if (!deep) {
                // Same-mechanism duplicates copy the representative result.
                TestDuplicates.forEach { (dup, rep) ->
                    val r = results[rep] ?: Prefs.str("test_result_$rep", "")
                    if (r.isNotBlank()) {
                        val copied = r + " (" + tr("هم‌مکانیزم با",
                            "same mechanism as", "هەمان میکانیزم لەگەڵ") +
                            " ${methodName(Methods.byId(rep))})"
                        results[dup] = copied
                        Prefs.setStr("test_result_$dup", copied)
                        Prefs.setLong("test_ping_$dup",
                            savedPingMs(rep) ?: 0L)
                    }
                }
                val best0 = bestTestedMethod()
                TestSelectors.forEach { id ->
                    val r = if (best0 != null)
                        "⏭ " + tr("بهترین روش تست‌شده:",
                            "Best tested method:",
                            "باشترین شێوازی تاقیکراوە:") +
                            " ${methodName(best0)}"
                    else "⏭ " + tr("روش سالمی در تست پیدا نشد",
                        "No working method found in the test",
                        "هیچ شێوازێکی ساغ نەدۆزرایەوە")
                    results[id] = r
                    Prefs.setStr("test_result_$id", r)
                }
            }
            val best = bestTestedMethod()
            if (best != null && !cancelTest)
                Prefs.setStr("last_method", best.id)
            stopVpn(ctx)
            Prefs.setSelectedMethod(prevSelected)
            if (prevProxy) Prefs.setBool("proxy_only", true)
            testProgress = when {
                cancelTest -> tr("تست متوقف شد؛ اتصال قطع است.",
                    "Test stopped; disconnected.",
                    "تاقیکردنەوە وەستا؛ پەیوەندی بڕاوە.")
                connectBestAfter && best != null ->
                    tr("بهترین روش:", "Best method:", "باشترین شێواز:") +
                        " ${methodName(best)}…"
                connectBestAfter -> tr(
                    "روش سالمی پیدا نشد؛ اتصال خودکار خاموش شد.",
                    "No working method found; auto-connect turned off.",
                    "شێوازی ساغ نەدۆزرایەوە؛ پەیوەندی خۆکار کوژایەوە.")
                else -> tr("تست تمام شد؛ پینگ هر پروتکل روی خودش است.",
                    "Test finished; each protocol shows its ping.",
                    "تاقیکردنەوە تەواو بوو؛ پینگی هەر پرۆتۆکۆڵێک " +
                        "لەسەر خۆیەتی.")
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
                    toast(ctx, tr(
                        "روش سالمی برای اتصال خودکار پیدا نشد",
                        "No working method for auto-connect",
                        "شێوازی ساغ بۆ پەیوەندی خۆکار نەدۆزرایەوە"))
                }
            }
        }
    }

    fun launchSingleTest(m: MethodDef) {
        if (testing) return
        testing = true; cancelTest = false
        testTotal = 1; testDone = 0; testingId = m.id
        testProgress = tr("تست", "Test", "تاقیکردنەوە") +
            " ${methodName(m)}…"
        scope.launch {
            val prevSelected = Prefs.selectedMethod
            val prevProxy = Prefs.proxyOnly
            if (prevProxy) Prefs.setBool("proxy_only", false)
            results[m.id] = runOneTest(ctx, startEx, m,
                testTimeoutMs(m)) { cancelTest }
            testDone = 1; testingId = ""
            stopVpn(ctx)
            Prefs.setSelectedMethod(prevSelected)
            if (prevProxy) Prefs.setBool("proxy_only", true)
            testProgress = if (cancelTest)
                tr("تست متوقف شد.", "Test stopped.",
                    "تاقیکردنەوە وەستا.")
            else tr("تست", "Test", "تاقیکردنەوە") +
                " ${methodName(m)} " +
                tr("تمام شد.", "finished.", "تەواو بوو.")
            testing = false
        }
    }

    fun launchGroupTest(members: List<MethodDef>) {
        if (testing) return
        testing = true; cancelTest = false
        testTotal = members.size; testDone = 0
        scope.launch {
            val prevSelected = Prefs.selectedMethod
            val prevProxy = Prefs.proxyOnly
            if (prevProxy) Prefs.setBool("proxy_only", false)
            for (m in members) {
                if (cancelTest) break
                testDone++; testingId = m.id
                testProgress = tr("تست", "Test", "تاقیکردنەوە") +
                    " $testDone/${members.size}: ${methodName(m)}…"
                results[m.id] = runOneTest(ctx, startEx, m,
                    testTimeoutMs(m)) { cancelTest }
            }
            testingId = ""
            stopVpn(ctx)
            Prefs.setSelectedMethod(prevSelected)
            if (prevProxy) Prefs.setBool("proxy_only", true)
            testProgress = if (cancelTest)
                tr("تست متوقف شد.", "Test stopped.",
                    "تاقیکردنەوە وەستا.")
            else tr("تست گروه تمام شد.", "Group test finished.",
                "تاقیکردنەوەی گروپەکە تەواو بوو.")
            testing = false
        }
    }

    fun selectAndGoHome(m: MethodDef) {
        if (testing) return
        Prefs.setSelectedMethod(m.id)
        goHome()
    }

    // Inside a group: its methods side by side.
    val openMembers = groups.firstOrNull { it.first == openGroup }?.second
    if (openGroup.isNotEmpty() && openMembers != null &&
        openMembers.size > 1) {
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "ghead") {
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CloseButton { openGroup = "" }
                    Spacer(Modifier.width(12.dp))
                    Text(groupLabel(openGroup, openMembers),
                        Modifier.weight(1f), fontSize = 21.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    SmallChip(
                        if (testing) tr("⏹ توقف", "⏹ Stop", "⏹ وەستان")
                        else tr("تست گروه", "Test group",
                            "تاقیکردنەوەی گروپ"),
                    ) {
                        if (testing) cancelTest = true
                        else launchGroupTest(openMembers)
                    }
                }
                if (testProgress.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(testProgress, fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onBackground
                            .copy(alpha = 0.8f))
                }
                if (testing && testTotal > 0) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = {
                            testDone.toFloat() / testTotal.toFloat()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            items(openMembers.chunked(3), key = { row ->
                row.joinToString("-") { it.id }
            }) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { m ->
                        ProtocolTile(
                            m, selected = m.id == selectedId,
                            pingMs = savedPingMs(m.id),
                            testingThis = testing && testingId == m.id,
                            modifier = Modifier.weight(1f),
                            onTest = { launchSingleTest(m) },
                            onGuide = { guideFor = m },
                            onSettings = if (m.hasSettings || m.hasConfig)
                                ({ detailId = m.id }) else null,
                            configOnly = !m.hasSettings && m.hasConfig,
                        ) { selectAndGoHome(m) }
                    }
                    repeat(3 - row.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
            item(key = "gfoot") { Spacer(Modifier.height(24.dp)) }
        }
        return
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "head") {
            ScreenHeader(L("protocols"))
            // Auto-connect + fast/deep test buttons above the menu.
            GlassPanel(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("اتصال خودکار", "Auto-connect",
                            "پەیوەندی خۆکار"),
                            fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(tr("بهترین روش برای اینترنت تو را پیدا و وصل می‌کند.",
                            "Finds and connects the best method for your " +
                                "network.",
                            "باشترین شێواز بۆ ئینتەرنێتەکەت دەدۆزێتەوە و " +
                                "پەیوەست دەبێت."),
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
                            val memory = methods.firstOrNull {
                                it.id == Prefs.str("last_method", "")
                            }?.takeIf {
                                it.kind == Kind.AETHER ||
                                    it.kind == Kind.XRAY ||
                                    it.kind == Kind.POOL ||
                                    it.id == "aethon_config" ||
                                    it.id in ConfigMethodIds
                            }
                            val pick = best ?: memory
                            if (pick != null) {
                                Prefs.setSelectedMethod(pick.id)
                                Prefs.setStr("last_method", pick.id)
                                toast(ctx, tr("اتصال خودکار: ",
                                    "Auto-connect: ", "پەیوەندی خۆکار: ") +
                                    methodName(pick))
                                start(pick.id,
                                    if (pick.id == "aethon_config")
                                        Prefs.str("aethon_country", "")
                                    else Prefs.country)
                                goHome()
                            } else {
                                toast(ctx, tr(
                                    "اول روش‌ها را سریع تست می‌کنم…",
                                    "Quick-testing methods first…",
                                    "سەرەتا شێوازەکان خێرا تاقی دەکەمەوە…"))
                                launchTestAll(deep = false,
                                    connectBestAfter = true)
                            }
                        }
                    })
                }
            }
            Spacer(Modifier.height(10.dp))
            ConnectedClock()
            Spacer(Modifier.height(10.dp))
            if (!testing) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            launchTestAll(deep = false,
                                connectBestAfter = false)
                        },
                        modifier = Modifier.weight(1f).height(50.dp)
                            .shadow(6.dp, RoundedCornerShape(16.dp),
                                clip = false),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(tr("تست سریع", "Fast test",
                            "تاقیکردنەوەی خێرا"),
                            fontSize = 15.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            launchTestAll(deep = true,
                                connectBestAfter = false)
                        },
                        modifier = Modifier.weight(1f).height(50.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(tr("تست عمیق", "Deep test",
                            "تاقیکردنەوەی قووڵ"),
                            fontSize = 15.sp, maxLines = 1)
                    }
                }
            } else {
                OutlinedButton(onClick = { cancelTest = true },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(16.dp)) {
                    Text(tr("⏹ توقف تست", "⏹ Stop test",
                        "⏹ وەستاندنی تاقیکردنەوە"), fontSize = 15.sp)
                }
                if (testTotal > 0) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = {
                            testDone.toFloat() / testTotal.toFloat()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (testProgress.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(testProgress, fontSize = 13.5.sp,
                    color = MaterialTheme.colorScheme.onBackground
                        .copy(alpha = 0.8f))
            }
        }
        // Small group buttons, three side by side (Aimobix menu).
        items(groups.chunked(3), key = { row ->
            row.joinToString("-") { it.first }
        }) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (group, members) ->
                    if (members.size == 1) {
                        val m = members[0]
                        ProtocolTile(
                            m, selected = m.id == selectedId,
                            pingMs = savedPingMs(m.id),
                            testingThis = testing && testingId == m.id,
                            modifier = Modifier.weight(1f),
                            onTest = { launchSingleTest(m) },
                            onGuide = { guideFor = m },
                            onSettings = if (m.hasSettings || m.hasConfig)
                                ({ detailId = m.id }) else null,
                            configOnly = !m.hasSettings && m.hasConfig,
                        ) { selectAndGoHome(m) }
                    } else {
                        GroupTile(
                            label = groupLabel(group, members),
                            members = members,
                            selected = members.any { it.id == selectedId },
                            testing = testing &&
                                members.any { it.id == testingId },
                            modifier = Modifier.weight(1f),
                            onTest = { launchGroupTest(members) },
                        ) { if (!testing) openGroup = group }
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

/** Small protocol button: glyph, small name, ping, test/guide/settings. */
@Composable
fun ProtocolTile(
    m: MethodDef,
    selected: Boolean,
    pingMs: Long?,
    testingThis: Boolean,
    modifier: Modifier = Modifier,
    onTest: () -> Unit,
    onGuide: () -> Unit,
    onSettings: (() -> Unit)?,
    configOnly: Boolean = false,
    onClick: () -> Unit,
) {
    GlassPanel(modifier, selected = selected, onClick = onClick) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(contentAlignment = Alignment.TopEnd) {
                MethodGlyph(m, 44)
                if (selected) {
                    Box(
                        Modifier.size(20.dp).clip(CircleShape)
                            .background(Color(0xFFFFB300))
                            .border(1.dp, Gold, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("✓", color = Color.Black, fontSize = 12.sp,
                            fontWeight = FontWeight.Bold)
                    }
                }
            }
            Text(methodName(m), fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.heightIn(min = 32.dp))
            PingBadge(pingMs, testingThis)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                SmallChip(
                    if (testingThis) "…" else L("test"),
                    enabled = !testingThis,
                ) { onTest() }
                SmallChip("؟") { onGuide() }
                if (onSettings != null) SmallChip(
                    if (configOnly) tr("کانفیگ", "Cfg", "کانفیگ") else "⚙",
                ) { onSettings() }
            }
        }
    }
}

/** Small group button (e.g. Aether): best member ping + group test. */
@Composable
fun GroupTile(
    label: String,
    members: List<MethodDef>,
    selected: Boolean,
    testing: Boolean,
    modifier: Modifier = Modifier,
    onTest: () -> Unit,
    onClick: () -> Unit,
) {
    val pings = members.mapNotNull { savedPingMs(it.id) }
    val bestPing = pings.filter { it > 0 }.minOrNull()
        ?: if (pings.isNotEmpty()) 0L else null
    val rep = members.firstOrNull { it.id == Prefs.selectedMethod }
        ?: members[0]
    GlassPanel(modifier, selected = selected, onClick = onClick) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(contentAlignment = Alignment.TopEnd) {
                MethodGlyph(rep, 44)
                if (selected) {
                    Box(
                        Modifier.size(20.dp).clip(CircleShape)
                            .background(Color(0xFFFFB300))
                            .border(1.dp, Gold, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("✓", color = Color.Black, fontSize = 12.sp,
                            fontWeight = FontWeight.Bold)
                    }
                }
            }
            Text(label, fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.heightIn(min = 32.dp))
            PingBadge(bestPing, testing)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                SmallChip(if (testing) "…" else L("test"),
                    enabled = !testing) { onTest() }
                SmallChip("›") { onClick() }
            }
        }
    }
}

/** Back-compat row: same small tile, no installed/size/description text. */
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
    ProtocolTile(
        m, selected = selected, pingMs = savedPingMs(m.id),
        testingThis = testingThis,
        onTest = onTest ?: {},
        onGuide = onGuide ?: {},
        onSettings = null,
        onClick = onClick,
    )
}

// ---------------------------------------------------------------------------
// Countries — only for countries=true protocols. Top button really pings
// a test server in every country (parallel); selection is saved before
// connecting, and the core must prove that exit country before CONNECTED
// (core team's proof; this screen only wires selection + real ping).
// ---------------------------------------------------------------------------

@Composable
fun CountryScreen(back: () -> Unit, methodId: String = "") {
    val prefKey = if (methodId == "aethon_config") "aethon_country"
        else "country"
    val selected = prefStr(prefKey, "")
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    val pings = remember {
        mutableStateMapOf<String, Long>().apply {
            Catalog.countries.forEach { (code, _) ->
                if (code.isNotBlank() &&
                    Prefs.all().containsKey("country_ping_$code")) {
                    put(code, Prefs.long("country_ping_$code", 0L))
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
                        val v = if (ms >= 0) ms else 0L
                        pings[code] = v
                        Prefs.setLong("country_ping_$code", v)
                    }
                    testing = false
                }
            }, modifier = Modifier.fillMaxWidth().height(52.dp)
                .shadow(6.dp, RoundedCornerShape(16.dp), clip = false),
                shape = RoundedCornerShape(16.dp)) {
                Text(
                    if (testing) tr("در حال تست پینگ کشورها…",
                        "Pinging countries…", "پینگکردنی وڵاتەکان…")
                    else tr("تست پینگ همهٔ کشورها",
                        "Ping all countries", "پینگی هەموو وڵاتەکان"),
                    fontSize = 15.sp)
            }
            Spacer(Modifier.height(6.dp))
            Text(tr("پینگ واقعی به سرور تست همان کشور است؛ پینگ واقعی " +
                "سایفون فقط بعد از اتصال معلوم می‌شود.",
                "Real ping to that country's test server; the real " +
                    "Psiphon ping is only known after connecting.",
                "پینگی ڕاستەقینە بۆ ڕاژەی تاقیکردنەوەی هەمان وڵاتە؛ " +
                    "پینگی ڕاستەقینەی سایفۆن تەنیا دوای پەیوەندی دەزانرێت."),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.6f))
        }
        items(Catalog.countries, key = { it.first }) { (code, name) ->
            val sel = selected == code
            GlassPanel(Modifier.fillMaxWidth(), selected = sel, onClick = {
                // Saved selection; core reads it and must prove this exit
                // country before announcing CONNECTED.
                Prefs.setStr(prefKey, code)
                back()
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${flagEmoji(code)}  " + when {
                            code.isBlank() -> L("auto")
                            L.lang == "en" -> name
                            else -> countryFaName(code)
                        },
                        Modifier.weight(1f), fontSize = 16.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (code.isNotBlank()) {
                        PingBadge(pings[code],
                            testing && pings[code] == null)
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
