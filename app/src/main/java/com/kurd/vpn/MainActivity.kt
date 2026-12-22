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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Color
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
                subPage == "aether" -> AetherManualScreen { subPage = "" }
                subPage == "countries" -> CountryScreen { subPage = "" }
                subPage == "dns" -> DnsListScreen(accent) { subPage = "" }
                tab == "home" -> HomeScreen(accent) { detailId = it }
                tab == "ai" -> AiScreen(accent) { detailId = "ai" }
                tab == "game" -> GameScreen(accent) { detailId = "game" }
                tab == "store" -> StoreScreen(accent) { detailId = it }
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
                "home" to "⌂", "ai" to "✦", "game" to "🎮",
                "store" to "🛒", "settings" to "⚙",
            ).forEach { (id, icon) ->
                val selected = tab == id && subPage.isEmpty() && detailId.isEmpty()
                Column(
                    Modifier.clip(RoundedCornerShape(16.dp))
                        .background(if (selected) accent.copy(alpha = 0.20f) else Color.Transparent)
                        .clickable { tab = id; subPage = ""; detailId = "" }
                        .padding(horizontal = 14.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(icon, fontSize = 19.sp,
                        color = if (selected) accent
                        else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
                    Text(
                        when (id) {
                            "home" -> L("home"); "ai" -> L("ai"); "game" -> L("game")
                            "store" -> "استور"; else -> L("settings")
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

/** Home: MLMVPN-style grid of method tiles on black, KURD VPN header, no support button. */
@Composable
fun HomeScreen(accent: Color, openDetail: (String) -> Unit) {
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("KURD VPN", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                StatusLine()
            }
            SpeedText()
        }
        if (state == ConnState.CONNECTED || state == ConnState.CONNECTING) {
            val ctx = LocalContext.current
            GlassCard(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (state == ConnState.CONNECTED)
                            "متصل · ${Methods.byId(active).fa}" else "در حال اتصال…",
                        Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                    )
                    Button(onClick = { stopVpn(ctx) }) { Text(L("disconnect")) }
                }
                ExitIpText()
            }
            Spacer(Modifier.height(10.dp))
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(Methods.all, key = { it.id }) { m ->
                Column(
                    Modifier.clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(
                            if (active == m.id && state == ConnState.CONNECTED) 2.dp else 1.dp,
                            if (active == m.id && state == ConnState.CONNECTED)
                                Color(0xFF2ECC71)
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                            RoundedCornerShape(16.dp),
                        )
                        .clickable { openDetail(m.id) }
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    MethodGlyph(m, 46)
                    Spacer(Modifier.height(7.dp))
                    Text(
                        if (L.lang == "en") m.en else m.fa,
                        fontSize = 11.5.sp, maxLines = 2, textAlign = TextAlign.Center,
                        overflow = TextOverflow.Ellipsis, lineHeight = 14.sp,
                    )
                }
            }
        }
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

/** Isolated so the per-second speed update recomposes only this text. */
@Composable
fun SpeedText() {
    if (!prefBool("header_traffic", true)) return
    val state by VpnState.state.collectAsState()
    if (state != ConnState.CONNECTED) return
    val speed by VpnState.speed.collectAsState()
    Text("↓ ${fmtSpeed(speed.first)}\n↑ ${fmtSpeed(speed.second)}",
        fontSize = 12.sp, textAlign = TextAlign.End,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f))
}

/**
 * Big connect orb. v2 lag fix: completely static when idle/connected/error;
 * a gentle pulse only while connecting, read in the draw phase
 * (graphicsLayer) so it never recomposes. No rotating gradients.
 */
@Composable
fun Orb(accent: Color, state: ConnState, label: String, onClick: () -> Unit) {
    val coreColor = when (state) {
        ConnState.CONNECTED -> Color(0xFF2ECC71)
        ConnState.CONNECTING -> Color(0xFFFFB300)
        ConnState.ERROR -> Color(0xFFE53935)
        ConnState.IDLE -> accent
    }
    Box(Modifier.size(210.dp).clickable { onClick() }, contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(210.dp).clip(CircleShape)
                .background(coreColor.copy(alpha = 0.16f))
                .border(1.dp, coreColor.copy(alpha = 0.45f), CircleShape)
        )
        val pulseState = if (state == ConnState.CONNECTING) {
            val transition = rememberInfiniteTransition(label = "orb")
            transition.animateFloat(
                1f, 1.05f,
                infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
                label = "pulse",
            )
        } else null
        Box(
            Modifier.size(168.dp)
                .graphicsLayer {
                    val s = pulseState?.value ?: 1f
                    scaleX = s; scaleY = s
                }
                .clip(CircleShape)
                .background(coreColor),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("☀️", fontSize = 30.sp)
                Text(label, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 19.sp)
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
            if (Prefs.proxyOnly && def.kind != Kind.DNS) {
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
        ContextCompat.startForegroundService(
            ctx, Intent(ctx, KurdVpnService::class.java).setAction(KurdVpnService.ACTION_STOP))
    } catch (_: Exception) {
        ctx.startService(Intent(ctx, KurdVpnService::class.java)
            .setAction(KurdVpnService.ACTION_STOP))
    }
}

fun fmtBytes(b: Long): String = when {
    b >= 1_000_000_000 -> String.format("%.2f GB", b / 1e9)
    b >= 1_000_000 -> String.format("%.1f MB", b / 1e6)
    b >= 1_000 -> String.format("%.0f KB", b / 1e3)
    else -> "$b B"
}
fun fmtSpeed(bps: Long): String = fmtBytes(bps) + "/s"
