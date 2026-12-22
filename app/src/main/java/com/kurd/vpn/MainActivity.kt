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
    val accentId = prefStr("accent", "red")
    val systemDark = isSystemInDarkTheme()
    val dark = when (darkMode) { "light" -> false; "system" -> systemDark; else -> true }
    val accent = remember(accentId) { Color(Catalog.accentColor(accentId)) }
    val scheme = remember(dark, accent) {
        if (dark) darkColorScheme(
            primary = accent, background = Color(0xFF000000), surface = Color(0xFF141419),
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

private val CardShape = RoundedCornerShape(20.dp)

@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val surface = MaterialTheme.colorScheme.surface
    val border = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    Box(
        modifier.clip(CardShape).background(surface)
            .border(1.dp, border, CardShape)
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
                subPage == "countries" -> CountryScreen { subPage = "" }
                subPage == "dns" -> DnsListScreen(accent) { subPage = "" }
                tab == "home" -> HomeScreen(
                    accent,
                    openDetail = { detailId = it },
                    openSub = { subPage = it },
                    goProtocols = { tab = "protocols" },
                )
                tab == "protocols" -> ProtocolsScreen(accent) { tab = "home" }
                else -> SettingsScreen(accent) { subPage = it }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                    RoundedCornerShape(26.dp))
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            listOf(
                "home" to "⌂", "protocols" to "≋", "settings" to "⚙",
            ).forEach { (id, icon) ->
                val selected = tab == id && subPage.isEmpty() && detailId.isEmpty()
                Column(
                    Modifier.clip(RoundedCornerShape(16.dp))
                        .background(if (selected) accent.copy(alpha = 0.20f) else Color.Transparent)
                        .clickable { tab = id; subPage = ""; detailId = "" }
                        .padding(horizontal = 22.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(icon, fontSize = 19.sp,
                        color = if (selected) accent
                        else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
                    Text(
                        when (id) {
                            "home" -> L("home")
                            "protocols" -> L("protocols")
                            else -> L("settings")
                        },
                        fontSize = 11.sp,
                        color = if (selected) accent
                        else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f),
                    )
                }
            }
        }
    }
}

/**
 * Home (Aimobix-style): KURD VPN header, one big 3D-looking K power button
 * for the selected method, «هەر بژی کورد» in the middle, live IP/ping/
 * download/upload in a small isolated component, Configs + Method-settings
 * buttons, then the selected method's own settings (shared MethodBody).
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
    val busy = isThis && (state == ConnState.CONNECTED || state == ConnState.CONNECTING)
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item(key = "head") {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(10.dp))
                Text("KURD VPN", fontSize = 27.sp, fontWeight = FontWeight.Bold)
                StatusLine()
            }
        }
        item(key = "orb") {
            Orb(
                accent,
                if (isThis) state else ConnState.IDLE,
                label = when {
                    busy && state == ConnState.CONNECTED -> L("disconnect")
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
            Text("هەر بژی کورد", fontSize = 23.sp, fontWeight = FontWeight.Bold,
                color = accent, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                MethodGlyph(def, 34)
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(if (L.lang == "en") def.en else def.fa,
                        fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(L("selected"), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
                }
            }
        }
        item(key = "stats") { LiveStats() }
        item(key = "buttons") {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(onClick = { openSub("aether") },
                    modifier = Modifier.weight(1f).height(50.dp)) {
                    Text(L("configs"), fontSize = 15.sp)
                }
                OutlinedButton(onClick = { openDetail(def.id) },
                    modifier = Modifier.weight(1f).height(50.dp)) {
                    Text(L("method_settings"), fontSize = 15.sp)
                }
            }
            OutlinedButton(onClick = goProtocols,
                modifier = Modifier.fillMaxWidth().height(46.dp)) {
                Text("${L("protocols")} ‹", fontSize = 15.sp)
            }
        }
        item(key = "body") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                MethodBody(def, accent, openSub)
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

/**
 * Live IP/country, ping, download/upload. Isolated component: the
 * per-second speed and 10-second ping recompose only this card.
 */
@Composable
fun LiveStats() {
    val state by VpnState.state.collectAsState()
    val exitIp by VpnState.exitIp.collectAsState()
    val ping by VpnState.ping.collectAsState()
    val speed by VpnState.speed.collectAsState()
    GlassCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            StatCell(L("exit"),
                if (state == ConnState.CONNECTED && exitIp.isNotBlank()) exitIp else "—")
            StatCell(L("ping"),
                if (state == ConnState.CONNECTED && ping >= 0) "$ping ms" else "—")
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            StatCell("↓ ${L("download")}",
                if (state == ConnState.CONNECTED) fmtSpeed(speed.first) else "—")
            StatCell("↑ ${L("upload")}",
                if (state == ConnState.CONNECTED) fmtSpeed(speed.second) else "—")
        }
    }
}

@Composable
private fun StatCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun StatusLine() {
    val state by VpnState.state.collectAsState()
    val detail by VpnState.detail.collectAsState()
    val text = when (state) {
        ConnState.CONNECTED -> L("connected")
        ConnState.CONNECTING -> L("connecting")
        ConnState.ERROR -> detail.ifBlank { L("error") }
        ConnState.IDLE -> L("not_connected")
    }
    Text(
        text, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        color = when (state) {
            ConnState.CONNECTED -> Color(0xFF2ECC71)
            ConnState.ERROR -> Color(0xFFE53935)
            else -> MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f)
        },
    )
}

@Composable
fun ExitIpText() {
    val exitIp by VpnState.exitIp.collectAsState()
    if (exitIp.isNotBlank()) {
        Text("${L("exit")}: $exitIp", fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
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
    val coreColor = when (state) {
        ConnState.CONNECTED -> Color(0xFF2ECC71)
        ConnState.CONNECTING -> Color(0xFFFFB300)
        ConnState.ERROR -> Color(0xFFE53935)
        ConnState.IDLE -> accent
    }
    val pulseState = if (state == ConnState.CONNECTING || state == ConnState.CONNECTED) {
        val transition = rememberInfiniteTransition(label = "orb")
        transition.animateFloat(
            1f, if (state == ConnState.CONNECTING) 1.05f else 1.02f,
            infiniteRepeatable(
                tween(if (state == ConnState.CONNECTING) 900 else 1800,
                    easing = LinearEasing),
                RepeatMode.Reverse),
            label = "pulse",
        )
    } else null
    Box(Modifier.size(220.dp).clickable { onClick() }, contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(220.dp).clip(CircleShape)
                .background(coreColor.copy(alpha = 0.14f))
                .border(2.dp, coreColor.copy(alpha = 0.55f), CircleShape)
        )
        Box(
            Modifier.size(196.dp).clip(CircleShape)
                .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
        )
        Box(
            Modifier.size(172.dp)
                .graphicsLayer {
                    val sc = pulseState?.value ?: 1f
                    scaleX = sc; scaleY = sc
                }
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            lerp(coreColor, Color.White, 0.45f),
                            coreColor,
                            lerp(coreColor, Color.Black, 0.45f),
                        ),
                    )
                )
                .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            // highlight, top-left, like light on a glass ball
            Box(
                Modifier.size(172.dp).clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.35f),
                                Color.Transparent,
                            ),
                            center = androidx.compose.ui.geometry.Offset(58f, 48f),
                            radius = 130f,
                        )
                    )
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("K", fontSize = 74.sp, fontWeight = FontWeight.Bold,
                    color = Color.White, lineHeight = 74.sp)
                Text(label, fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.92f), fontSize = 16.sp)
            }
        }
    }
}

@Composable
fun useVpnStarter(): (method: String, country: String) -> Unit {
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
    return { method, country ->
        val def = Methods.byId(method)
        if (def.kind == Kind.INFO || def.kind == Kind.TOOL) {
            toast(ctx, def.descFa)
        } else {
            val intent = Intent(ctx, KurdVpnService::class.java).apply {
                action = KurdVpnService.ACTION_START
                putExtra(KurdVpnService.EXTRA_METHOD, method)
                putExtra(KurdVpnService.EXTRA_COUNTRY, country)
            }
            if (Prefs.proxyOnly) {
                ContextCompat.startForegroundService(ctx, intent)
            } else {
                val prepare = VpnService.prepare(ctx)
                if (prepare != null) { pending = intent; launcher.launch(prepare) }
                else ContextCompat.startForegroundService(ctx, intent)
            }
        }
    }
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
