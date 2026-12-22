package com.kurd.vpn

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.Aether
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.Updater
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.ui.L
import com.kurd.vpn.vpn.KurdVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent { KurdApp() }
        if (Prefs.bool("auto_update_check", true)) {
            Thread {
                kotlinx.coroutines.runBlocking {
                    Updater.check().getOrNull()?.let { Updater.notifyUpdate(this@MainActivity, it) }
                }
            }.start()
        }
    }
}

fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

@Composable
fun KurdApp() {
    val prefsVersion by Prefs.version.collectAsState()
    @Suppress("UNUSED_EXPRESSION") prefsVersion
    L.lang = Prefs.language
    val systemDark = isSystemInDarkTheme()
    val dark = when (Prefs.darkMode) { "light" -> false; "system" -> systemDark; else -> true }
    val accent = Color(Catalog.accentColor(Prefs.accent))
    val scheme = if (dark) darkColorScheme(
        primary = accent, background = Color(0xFF07070C), surface = Color(0xFF12121C),
        onBackground = Color(0xFFF2F2F7), onSurface = Color(0xFFF2F2F7),
    ) else lightColorScheme(
        primary = accent, background = Color(0xFFF4F4F8), surface = Color.White,
        onBackground = Color(0xFF14141C), onSurface = Color(0xFF14141C),
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalLayoutDirection provides if (L.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                if (!Prefs.bool("welcomed", false)) WelcomeScreen()
                else MainScaffold(accent, dark)
            }
        }
    }
}

private fun Color.luminance(): Float = 0.299f * red + 0.587f * green + 0.114f * blue

@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Box(
        modifier.clip(RoundedCornerShape(22.dp))
            .background(if (dark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f))
            .border(1.dp, if (dark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f), RoundedCornerShape(22.dp))
            .padding(16.dp)
    ) { content() }
}

@Composable
fun WelcomeScreen() {
    LazyColumn(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Spacer(Modifier.height(30.dp))
            Text("☀️", fontSize = 54.sp)
            Text(L("welcome"), fontSize = 28.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(L("welcome_sub"), textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
            Spacer(Modifier.height(8.dp))
            Text(L("methods_list"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
        items(Catalog.methods) { m ->
            GlassCard(Modifier.fillMaxWidth()) { Text("🛡️  ${m.title}", fontSize = 16.sp) }
        }
        item {
            Button(onClick = { Prefs.setBool("welcomed", true) }, Modifier.fillMaxWidth().height(54.dp)) {
                Text(L("start"), fontSize = 18.sp)
            }
            Spacer(Modifier.height(10.dp))
            Text("هەر بژی کورد", fontSize = 22.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
            Spacer(Modifier.height(30.dp))
        }
    }
}

@Composable
fun MainScaffold(accent: Color, dark: Boolean) {
    var tab by remember { mutableStateOf("home") }
    var subPage by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            when {
                subPage == "log" -> LogScreen { subPage = "" }
                subPage == "split" -> SplitScreen { subPage = "" }
                subPage == "aether" -> AetherManualScreen { subPage = "" }
                subPage == "countries" -> CountryScreen { subPage = "" }
                tab == "home" -> HomeScreen(accent) { subPage = "countries" }
                tab == "methods" -> MethodsScreen(accent) { subPage = "countries" }
                tab == "ai" -> AiScreen(accent)
                tab == "game" -> GameScreen(accent)
                else -> SettingsScreen(accent) { subPage = it }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f))
                .border(1.dp, if (dark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f), RoundedCornerShape(28.dp))
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            listOf("home" to "🏠", "methods" to "🛡️", "ai" to "✨", "game" to "🎮", "settings" to "⚙️").forEach { (id, icon) ->
                Column(
                    Modifier.clip(RoundedCornerShape(18.dp))
                        .background(if (tab == id && subPage.isEmpty()) accent.copy(alpha = 0.22f) else Color.Transparent)
                        .clickable { tab = id; subPage = "" }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(icon, fontSize = 20.sp)
                    Text(L(id), fontSize = 11.sp,
                        color = if (tab == id) accent else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
                }
            }
        }
    }
}

@Composable
fun Orb(accent: Color, state: ConnState, onClick: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "orb")
    val pulse by transition.animateFloat(1f, if (state == ConnState.CONNECTED) 1.07f else 1.03f,
        infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Reverse), label = "pulse")
    val spin by transition.animateFloat(0f, 360f,
        infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Restart), label = "spin")
    val coreColor = when (state) {
        ConnState.CONNECTED -> Color(0xFF2ECC71)
        ConnState.CONNECTING -> Color(0xFFFFB300)
        ConnState.ERROR -> Color(0xFFE53935)
        ConnState.IDLE -> accent
    }
    Box(Modifier.size(230.dp).clickable { onClick() }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().rotate(spin)) {
            drawCircle(
                brush = Brush.sweepGradient(listOf(coreColor.copy(alpha = 0f), coreColor.copy(alpha = 0.55f), coreColor.copy(alpha = 0f))),
                radius = size.minDimension / 2f,
            )
        }
        Box(
            Modifier.size(190.dp).scale(pulse).clip(CircleShape)
                .background(Brush.radialGradient(
                    listOf(Color.White.copy(alpha = 0.85f), coreColor.copy(alpha = 0.75f),
                        coreColor.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.35f)),
                    center = Offset(0.32f, 0.28f), radius = 340f))
                .border(1.5.dp, Color.White.copy(alpha = 0.35f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("☀️", fontSize = 30.sp)
                Text("KURD VPN", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 19.sp)
                Text(
                    when (state) {
                        ConnState.CONNECTED -> L("connected"); ConnState.CONNECTING -> L("connecting")
                        ConnState.ERROR -> L("error"); ConnState.IDLE -> L("not_connected")
                    },
                    color = Color.White.copy(alpha = 0.92f), fontSize = 14.sp,
                )
            }
        }
    }
}

@Composable
fun useVpnStarter(): (method: String, country: String, ai: Boolean, game: Boolean) -> Unit {
    val ctx = LocalContext.current
    var pending by remember { mutableStateOf<Intent?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) pending?.let { ctx.startService(it) }
        else toast(ctx, "اجازهٔ VPN داده نشد")
        pending = null
    }
    return { method, country, ai, game ->
        val intent = Intent(ctx, KurdVpnService::class.java).apply {
            action = KurdVpnService.ACTION_START
            putExtra(KurdVpnService.EXTRA_METHOD, method)
            putExtra(KurdVpnService.EXTRA_COUNTRY, country)
            putExtra(KurdVpnService.EXTRA_AI, ai)
            putExtra(KurdVpnService.EXTRA_GAME, game)
        }
        if (Prefs.proxyOnly) ctx.startService(intent)
        else {
            val prepare = VpnService.prepare(ctx)
            if (prepare != null) { pending = intent; launcher.launch(prepare) }
            else ctx.startService(intent)
        }
    }
}

fun stopVpn(ctx: Context) {
    ctx.startService(Intent(ctx, KurdVpnService::class.java).setAction(KurdVpnService.ACTION_STOP))
}

fun fmtBytes(b: Long): String = when {
    b >= 1_000_000_000 -> String.format("%.2f GB", b / 1e9)
    b >= 1_000_000 -> String.format("%.1f MB", b / 1e6)
    b >= 1_000 -> String.format("%.0f KB", b / 1e3)
    else -> "$b B"
}
fun fmtSpeed(bps: Long): String = fmtBytes(bps) + "/s"
