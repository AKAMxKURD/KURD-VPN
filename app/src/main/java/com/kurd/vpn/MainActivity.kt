package com.kurd.vpn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.Kind
import com.kurd.vpn.core.MethodDef
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.Updater
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.ui.L
import com.kurd.vpn.vpn.KurdVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent { KurdApp() }
        if (Prefs.bool("auto_update_check", true)) {
            CoroutineScope(Dispatchers.IO).launch {
                Updater.check().getOrNull()?.let { Updater.notifyUpdate(this@MainActivity, it) }
            }
        }
    }
}

fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

/** Reactive per-key pref readers: only composables reading a key recompose. */
@Composable
fun prefBool(key: String, def: Boolean): Boolean {
    val v by Prefs.flow(key).collectAsState()
    return (v as? Boolean) ?: Prefs.bool(key, def)
}

@Composable
fun prefStr(key: String, def: String): String {
    val v by Prefs.flow(key).collectAsState()
    return (v as? String) ?: Prefs.str(key, def)
}

@Composable
fun prefInt(key: String, def: Int): Int {
    val v by Prefs.flow(key).collectAsState()
    return (v as? Int) ?: Prefs.int(key, def)
}

@Composable
fun KurdApp() {
    val lang = prefStr("language", "fa")
    L.lang = lang
    val darkMode = prefStr("dark_mode", "dark")
    val accentId = prefStr("accent", "gold")
    val systemDark = isSystemInDarkTheme()
    val dark = when (darkMode) { "light" -> false; "system" -> systemDark; else -> true }
    val accent = remember(accentId) { Color(Catalog.accentColor(accentId)) }
    val scheme = remember(dark, accent) {
        if (dark) darkColorScheme(
            primary = accent, background = Color(0xFF0B0705), surface = Color(0xFF1E1A17),
            onBackground = Color(0xFFF2F2F7), onSurface = Color(0xFFF2F2F7),
        ) else lightColorScheme(
            primary = accent, background = Color(0xFFF4F4F8), surface = Color.White,
            onBackground = Color(0xFF14141C), onSurface = Color(0xFF14141C),
        )
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalLayoutDirection provides if (L.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                if (!prefBool("welcomed", false)) WelcomeScreen()
                else MainScaffold(accent, dark)
            }
        }
    }
}

private val CardShape = RoundedCornerShape(26.dp)

@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val surface = MaterialTheme.colorScheme.surface
    val border = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    Box(
        modifier.clip(CardShape).background(surface)
            .border(1.dp, Color(0xFFFFB74D).copy(alpha = 0.16f), CardShape)
            .padding(16.dp)
    ) { content() }
}

@Composable
fun WelcomeScreen() {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "head") {
            Spacer(Modifier.height(36.dp))
            Text("☀️", fontSize = 48.sp)
            Text(L("welcome"), fontSize = 26.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center)
            Text(L("welcome_sub"), textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
            Spacer(Modifier.height(6.dp))
            Text(L("methods_list"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
        items(Methods.all, key = { it.id }) { m ->
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MethodGlyph(m, 40)
                    Spacer(Modifier.size(12.dp))
                    Text(if (L.lang == "en") m.en else m.fa, fontSize = 16.sp)
                }
            }
        }
        item(key = "foot") {
            Button(onClick = { Prefs.setBool("welcomed", true) },
                modifier = Modifier.fillMaxWidth().height(54.dp)) {
                Text(L("start"), fontSize = 18.sp)
            }
            Spacer(Modifier.height(12.dp))
            Text("هەر بژی کورد", fontSize = 22.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
            Spacer(Modifier.height(36.dp))
        }
    }
}

@Composable
fun MethodGlyph(m: MethodDef, sizeDp: Int) {
    Box(
        Modifier.size(sizeDp.dp).clip(RoundedCornerShape(12.dp))
            .background(Color(m.color)),
        contentAlignment = Alignment.Center,
    ) {
        Text(m.glyph, color = Color.White, fontWeight = FontWeight.Bold,
            fontSize = (sizeDp * 0.38f).sp, maxLines = 1)
    }
}

@Composable
fun MainScaffold(accent: Color, dark: Boolean) {
    val start = useVpnStarter()
    var tab by rememberSaveable { mutableStateOf("home") }
    var subPage by rememberSaveable { mutableStateOf("") }
    var detailId by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            when {
                detailId.isNotEmpty() -> MethodDetailScreen(
                    Methods.byId(detailId), accent,
                    back = { detailId = "" },
                    openSub = { subPage = it; detailId = "" },
                )
                subPage == "log" -> LogScreen { subPage = "" }
                subPage == "split" -> SplitScreen { subPage = "" }
                subPage == "aether" -> AetherManualScreen(
                    back = { subPage = "" },
                    connect = { methodId ->
                        subPage = ""; tab = "home"
                        start(methodId, Prefs.country)
                    },
                )
                subPage == "aether_configs" -> AetherConfigsScreen(
                    back = { subPage = "" },
                    connect = { methodId ->
                        subPage = ""; tab = "home"
                        start(methodId, Prefs.country)
                    },
                    openSub = { subPage = it },
                )
                subPage == "countries" -> CountryScreen { subPage = "" }
                subPage == "dns" -> DnsListScreen(accent) { subPage = "" }
                tab == "home" -> HomeScreen(
                    accent,
                    openDetail = { detailId = it },
                    openSub = { subPage = it },
                    goProtocols = { tab = "protocols" },
                )
                tab == "protocols" -> ProtocolsScreen(accent,
                    goHome = { tab = "home" }, openSub = { subPage = it })
                else -> SettingsScreen(accent) { subPage = it }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xFF14100D))
                .border(1.dp, Color(0xFFFFB74D).copy(alpha = 0.18f),
                    RoundedCornerShape(999.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // RTL: first item sits on the right.
            DockItem("≋", if (L.lang == "en") "Protocols" else if (L.lang == "ckb") "پڕۆتۆکۆڵ" else "پروتکل",
                tab == "protocols" && subPage.isEmpty() && detailId.isEmpty(), accent) {
                tab = "protocols"; subPage = ""; detailId = ""
            }
            // Home in the middle: circular K button.
            val homeSel = tab == "home" && subPage.isEmpty() && detailId.isEmpty()
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(60.dp).clip(CircleShape)
                        .background(Brush.radialGradient(listOf(
                            Color(0xFF3A2415), Color(0xFF120B07))))
                        .border(1.5.dp,
                            if (homeSel) Color(0xFFFFB74D) else Color(0xFFFFB74D).copy(alpha = 0.35f),
                            CircleShape)
                        .clickable { tab = "home"; subPage = ""; detailId = "" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("K", fontSize = 28.sp, fontWeight = FontWeight.Bold,
                        style = TextStyle(brush = Brush.verticalGradient(listOf(
                            Color(0xFFFFD54F), Color(0xFFFF9E2C), Color(0xFFFF5722)))))
                }
                Text(L("home"), fontSize = 11.sp,
                    color = if (homeSel) Color(0xFFFFB74D)
                    else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
            }
            DockItem("⚙", L("settings"),
                tab == "settings" && subPage.isEmpty() && detailId.isEmpty(), accent) {
                tab = "settings"; subPage = ""; detailId = ""
            }
        }
    }
}

@Composable
fun DockItem(icon: String, label: String, selected: Boolean, accent: Color, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(999.dp))
            .background(if (selected) Color(0xFF2A211B) else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 26.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(icon, fontSize = 19.sp,
            color = if (selected) Color(0xFFFFB74D)
            else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
        Text(label, fontSize = 11.sp,
            color = if (selected) Color(0xFFFFB74D)
            else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
    }
}

/**
 * Home (Aimobix-style, clean): KURD VPN top-right, «هەر بژی کورد» top-left
 * with safe padding, one big animated 3D K button, exit IP/flag/country/
 * ping, Configs + Method-settings buttons, live traffic card. No method
 * settings and no proxy chip on Home (v5: those misled the user).
 */
@Composable
fun HomeScreen(
    accent: Color,
    openDetail: (String) -> Unit,
    openSub: (String) -> Unit,
    goProtocols: () -> Unit,
) {
    val ctx = LocalContext.current
    val start = useVpnStarter()
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val selectedPref = prefStr("selected_method", "")
    val methodPref = prefStr("method", "masque")
    val selectedId = selectedPref.ifBlank { methodPref }
    val def = Methods.byId(selectedId)
    val country = prefStr("country", "")
    val isThis = active == def.id
    val busy = isThis && state in
        listOf(ConnState.CONNECTED, ConnState.PROXY, ConnState.CONNECTING)
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item(key = "head") {
            Column {
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // RTL: first item is on the right.
                    Text("KURD VPN", fontSize = 24.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, softWrap = false,
                        style = TextStyle(brush = Brush.horizontalGradient(listOf(
                            Color(0xFFFFD54F), Color(0xFFFF9E2C), Color(0xFFFF5722)))))
                    Spacer(Modifier.weight(1f))
                    Text("هەر بژی کورد", fontSize = 16.sp,
                        fontWeight = FontWeight.Bold, color = Color(0xFFFFB74D),
                        maxLines = 1, softWrap = false,
                        modifier = Modifier.padding(start = 8.dp))
                }
                Spacer(Modifier.height(4.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    StatusLine()
                }
            }
        }
        item(key = "orb") {
            Orb(
                accent,
                if (isThis) state else ConnState.IDLE,
                label = when {
                    busy && state != ConnState.CONNECTING -> L("disconnect")
                    busy -> L("connecting")
                    def.kind == Kind.INFO -> "راه واقعی"
                    def.kind == Kind.TOOL -> "ابزار"
                    else -> L("connect")
                },
            ) {
                when {
                    busy -> stopVpn(ctx)
                    def.kind == Kind.INFO || def.kind == Kind.TOOL ->
                        toast(ctx, def.descFa)
                    else -> start(def.id, country)
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                MethodGlyph(def, 34)
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(if (L.lang == "en") def.en else def.fa,
                        fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(L("selected"), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
                }
            }
        }
        item(key = "stats") { LiveStats() }
        item(key = "speedtest") { SpeedTestCard() }
        item(key = "buttons") {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(onClick = { goProtocols() },
                    modifier = Modifier.weight(1f).height(50.dp)) {
                    Text(L("configs"), fontSize = 15.sp, maxLines = 1)
                }
                OutlinedButton(onClick = { openDetail(def.id) },
                    modifier = Modifier.weight(1f).height(50.dp)) {
                    Text(L("method_settings"), fontSize = 15.sp, maxLines = 1)
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

/**
 * Live exit IP/flag/country, ping, download/upload and a light traffic
 * chart (Canvas, max 60 points). Isolated component: per-second speed
 * recomposes only this card.
 */
@Composable
fun LiveStats() {
    val state by VpnState.state.collectAsState()
    val exitIp by VpnState.exitIp.collectAsState()
    val exitCountry by VpnState.exitCountry.collectAsState()
    val ping by VpnState.ping.collectAsState()
    val speed by VpnState.speed.collectAsState()
    val history by VpnState.history.collectAsState()
    val sessionDown by VpnState.sessionDown.collectAsState()
    val sessionUp by VpnState.sessionUp.collectAsState()
    val live = state == ConnState.CONNECTED || state == ConnState.PROXY
    GlassCard(Modifier.fillMaxWidth()) {
        Column {
            // Clean exit line: flag + IP (forced LTR, never truncated) +
            // Persian country name; ping on the other side.
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (live) flagEmoji(exitCountry) else "🌍", fontSize = 26.sp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            if (live && exitIp.isNotBlank()) exitIp else "—",
                            fontSize = 18.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, softWrap = false,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Text(
                        if (live) countryFaName(exitCountry) else L("not_connected"),
                        fontSize = 13.sp, maxLines = 1, softWrap = false,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                    )
                }
                Spacer(Modifier.width(10.dp))
                StatCell(L("ping"),
                    if (live && ping >= 0) "$ping ms" else "—", ltr = true)
            }
            Spacer(Modifier.height(10.dp))
            // Live traffic chart: two polylines, draw-phase only.
            Canvas(Modifier.fillMaxWidth().height(56.dp)) {
                val maxV = (history.maxOfOrNull { maxOf(it.first, it.second) } ?: 1L)
                    .coerceAtLeast(1L).toFloat()
                fun line(values: List<Long>, color: Color) {
                    if (values.size < 2) return
                    val stepX = size.width / 59f
                    var prevX = 0f
                    var prevY = size.height - (values.first() / maxV) * size.height
                    values.drop(1).forEachIndexed { i, v ->
                        val x = (i + 1) * stepX
                        val y = size.height - (v / maxV) * size.height
                        drawLine(color, androidx.compose.ui.geometry.Offset(prevX, prevY),
                            androidx.compose.ui.geometry.Offset(x, y), strokeWidth = 3f)
                        prevX = x; prevY = y
                    }
                }
                line(history.map { it.first }, Color(0xFF2ECC71))
                line(history.map { it.second }, Color(0xFFFFB74D))
            }
            if (!live || history.isEmpty()) {
                Text("آماده — بدون ترافیک زنده", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                StatCell("↓ ${L("download")}",
                    if (state == ConnState.CONNECTED) fmtSpeed(speed.first) else "—",
                    ltr = true)
                StatCell("↑ ${L("upload")}",
                    if (state == ConnState.CONNECTED) fmtSpeed(speed.second) else "—",
                    ltr = true)
            }
            Spacer(Modifier.height(8.dp))
            // Session totals (whole connection, from VpnState).
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                StatCell("مجموع دانلود جلسه",
                    if (live) fmtBytes(sessionDown) else "—", ltr = true)
                StatCell("مجموع آپلود جلسه",
                    if (live) fmtBytes(sessionUp) else "—", ltr = true)
            }
        }
    }
}

@Composable
private fun StatCell(label: String, value: String, ltr: Boolean = false) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 12.sp, maxLines = 1, softWrap = false,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        if (ltr) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, softWrap = false)
            }
        } else {
            Text(value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, softWrap = false)
        }
    }
}

@Composable
fun StatusLine() {
    val state by VpnState.state.collectAsState()
    val detail by VpnState.detail.collectAsState()
    val text = when (state) {
        ConnState.CONNECTED -> L("connected")
        ConnState.PROXY -> detail.ifBlank { L("proxy_active") }
        ConnState.CONNECTING -> L("connecting")
        ConnState.ERROR -> detail.ifBlank { L("error") }
        ConnState.IDLE -> L("not_connected")
    }
    Text(
        text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        color = when (state) {
            ConnState.CONNECTED -> Color(0xFF2ECC71)
            ConnState.PROXY -> Color(0xFFFFC107)
            ConnState.ERROR -> Color(0xFFE53935)
            else -> MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f)
        },
    )
}

@Composable
fun ExitIpText() {
    val exitIp by VpnState.exitIp.collectAsState()
    val exitCountry by VpnState.exitCountry.collectAsState()
    if (exitIp.isNotBlank()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(flagEmoji(exitCountry), fontSize = 18.sp)
            Spacer(Modifier.width(8.dp))
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(exitIp, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, softWrap = false)
            }
            Spacer(Modifier.width(8.dp))
            Text(countryFaName(exitCountry), fontSize = 13.sp, maxLines = 1,
                softWrap = false,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
        }
    }
}

/**
 * Big K power button, 3D-looking without heavy blur: radial gradient,
 * a soft highlight, and an outer ring. Gentle pulse only while connecting
 * or connected, read in the draw phase (graphicsLayer) so the page never
 * recomposes for the animation. Signature unchanged from v2.
 */
@Composable
fun Orb(accent: Color, state: ConnState, label: String, onClick: () -> Unit) {
    val stateColor = when (state) {
        ConnState.CONNECTED -> Color(0xFF2ECC71)
        ConnState.PROXY -> Color(0xFFFFB74D)
        ConnState.CONNECTING -> Color(0xFFFFC107)
        ConnState.ERROR -> Color(0xFFE53935)
        ConnState.IDLE -> Color(0xFFFF9E2C)
    }
    val pulseState = if (state == ConnState.CONNECTING || state == ConnState.CONNECTED) {
        val transition = rememberInfiniteTransition(label = "orb")
        transition.animateFloat(
            1f, if (state == ConnState.CONNECTING) 1.03f else 1.015f,
            infiniteRepeatable(
                tween(if (state == ConnState.CONNECTING) 900 else 1800,
                    easing = LinearEasing),
                RepeatMode.Reverse),
            label = "pulse",
        )
    } else null
    Box(Modifier.size(248.dp).clickable { onClick() }, contentAlignment = Alignment.Center) {
        // warm halo behind the button (static radial gradient, no blur)
        Box(Modifier.size(248.dp).clip(CircleShape).background(
            Brush.radialGradient(listOf(
                stateColor.copy(alpha = 0.28f), Color.Transparent))))
        Box(
            Modifier.size(232.dp)
                .graphicsLayer {
                    val sc = pulseState?.value ?: 1f
                    scaleX = sc; scaleY = sc
                }
                .clip(CircleShape)
                .background(Brush.radialGradient(
                    colors = listOf(Color(0xFF3A2415), Color(0xFF1B110A), Color(0xFF120B07)),
                    center = androidx.compose.ui.geometry.Offset(360f, 220f),
                    radius = 460f))
                .border(1.5.dp, stateColor.copy(alpha = 0.40f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            // glass highlight, top
            Box(Modifier.size(232.dp).clip(CircleShape).background(
                Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(360f, 120f),
                    radius = 300f)))
            // glowing arc along the bottom
            Canvas(Modifier.size(204.dp)) {
                drawArc(
                    color = stateColor.copy(alpha = 0.85f),
                    startAngle = 25f, sweepAngle = 130f, useCenter = false,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 7f,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("K", fontSize = 96.sp, fontWeight = FontWeight.Bold,
                    lineHeight = 96.sp,
                    style = TextStyle(brush = Brush.verticalGradient(listOf(
                        Color(0xFFFFD54F), Color(0xFFFF9E2C), Color(0xFFFF5722)))))
                Text(label, fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.92f), fontSize = 16.sp)
            }
        }
    }
}

/**
 * Extended starter: testMode=true puts the "test_mode" extra on the start
 * intent so the service runs a short/fast connect for protocol tests.
 * The plain useVpnStarter() below keeps the old signature for every
 * existing caller.
 */
@Composable
fun useVpnStarterEx(): (method: String, country: String, testMode: Boolean) -> Unit {
    val ctx = LocalContext.current
    var pending by remember { mutableStateOf<Intent?>(null) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) pending?.let {
            ContextCompat.startForegroundService(ctx, it)
        } else toast(ctx, "اجازهٔ VPN داده نشد")
        pending = null
    }
    return { method, country, testMode ->
        val def = Methods.byId(method)
        if (def.kind == Kind.INFO || def.kind == Kind.TOOL) {
            toast(ctx, def.descFa)
        } else {
            val intent = Intent(ctx, KurdVpnService::class.java).apply {
                action = KurdVpnService.ACTION_START
                putExtra(KurdVpnService.EXTRA_METHOD, method)
                putExtra(KurdVpnService.EXTRA_COUNTRY, country)
                if (testMode) putExtra("test_mode", true)
            }
            // A test must prove the full device tunnel, never proxy-only.
            if (Prefs.proxyOnly && !testMode) {
                ContextCompat.startForegroundService(ctx, intent)
            } else {
                val prepare = VpnService.prepare(ctx)
                if (prepare != null) { pending = intent; launcher.launch(prepare) }
                else ContextCompat.startForegroundService(ctx, intent)
            }
        }
    }
}

@Composable
fun useVpnStarter(): (method: String, country: String) -> Unit {
    val startEx = useVpnStarterEx()
    return { method, country -> startEx(method, country, false) }
}

fun stopVpn(ctx: Context) {
    try {
        ctx.startService(Intent(ctx, KurdVpnService::class.java)
            .setAction(KurdVpnService.ACTION_STOP))
    } catch (_: Exception) {
        // Service was not running; nothing to stop.
    }
}

fun fmtBytes(b: Long): String = when {
    b >= 1_000_000_000 -> String.format("%.2f GB", b / 1e9)
    b >= 1_000_000 -> String.format("%.1f MB", b / 1e6)
    b >= 1_000 -> String.format("%.0f KB", b / 1e3)
    else -> "$b B"
}
fun fmtSpeed(bps: Long): String = fmtBytes(bps) + "/s"
