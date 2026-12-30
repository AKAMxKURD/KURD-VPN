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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.CrashStore
import com.kurd.vpn.core.Kind
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.MethodDef
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.UpdateManager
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
        ConnectionController.init(this)
        // v6.9.0 (akma): first-ever entry defaults to auto-connect
        // (quick = finds the best method itself) and asks once for
        // unrestricted battery so the phone does not kill the VPN.
        if (!Prefs.bool("first_entry_done", false)) {
            Prefs.setBool("first_entry_done", true)
            if (Prefs.str("selected_method", "").isBlank())
                Prefs.setSelectedMethod("quick")
            Prefs.setBool("auto_connect", true)
            Prefs.setBool("battery_ask_pending", true)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent { KurdApp() }
        if (Prefs.bool("auto_update_check", true)) {
            // Quiet: the Settings update card appears only when a
            // newer release really exists (v6.11.19).
            UpdateManager.checkQuiet(this)
        }
        // v6.13.0 (akma): silent FreeSocks/Geph expiry warning.
        ExpiryWatch.checkAndNotify(this)
    }

    override fun onDestroy() {
        // v6.11.19 (akma): ALL logs auto-clear on app exit.
        if (isFinishing) LogStore.clear()
        super.onDestroy()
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

/** Three-language label helper for strings not (yet) in Strings.kt. */
internal fun tr(fa: String, en: String, ckb: String): String = when (L.lang) {
    "en" -> en
    "ckb" -> ckb
    else -> fa
}

/** v6.1 themes ONLY: red / white / green / yellow / custom (Aimobix-style).
 *  Any older accent id (gold, blue, ...) falls back instead of surviving. */
internal fun effectiveTheme(id: String): String = when (id) {
    "red", "white", "green", "yellow", "custom" -> id
    "gold", "orange" -> "yellow"
    else -> "red"
}

internal fun parseHexColor(raw: String, fallback: Color): Color {
    val hex = raw.trim().removePrefix("#")
    val v = hex.toLongOrNull(16) ?: return fallback
    return if (hex.length == 6) Color(0xFF000000 or v) else fallback
}

internal fun hexColor(r: Int, g: Int, b: Int): String {
    val digits = "0123456789ABCDEF"
    fun two(v: Int) = "" + digits[(v shr 4) and 15] + digits[v and 15]
    return "#" + two(r) + two(g) + two(b)
}

internal fun themeAccent(id: String, customHex: String): Color =
    when (effectiveTheme(id)) {
        "white" -> Color(0xFFF5F5F5)
        "green" -> Color(0xFF43A047)
        "yellow" -> Color(0xFFFDD835)
        "custom" -> parseHexColor(customHex, Color(0xFFE53935))
        else -> Color(0xFFE53935)
    }

@Composable
fun KurdApp() {
    val lang = prefStr("language", "fa")
    L.lang = lang
    val accentId = prefStr("accent", "red")
    val customHex = prefStr("accent_custom", "#E53935")
    val accent = remember(accentId, customHex) { themeAccent(accentId, customHex) }
    // Background is always black (Aimobix); the theme only picks the accent.
    val scheme = remember(accent) {
        val lum = 0.299f * accent.red + 0.587f * accent.green + 0.114f * accent.blue
        darkColorScheme(
            primary = accent,
            onPrimary = if (lum > 0.6f) Color(0xFF141414) else Color.White,
            background = Color.Black, surface = Color(0xFF17171C),
            onBackground = Color(0xFFF2F2F7), onSurface = Color(0xFFF2F2F7),
        )
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalLayoutDirection provides if (L.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                var splash by remember { mutableStateOf(true) }
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(3000)
                    splash = false
                }
                if (splash) SplashScreen()
                else if (!prefBool("welcomed", false)) WelcomeScreen()
                else MainScaffold(accent)
                BatteryDialog()
                CrashDialog()
            }
        }
    }
}

/** Splash v6.13.26 (akma): small 3-second loading — white
 *  rabbit at the start of a red line, red eagle with white head
 *  swoops down from above, rabbit runs and the red line follows
 *  it, percent 0-100 at the end of the line. Own drawn shapes. */
@Composable
fun SplashScreen() {
    var t by remember { mutableStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = System.currentTimeMillis()
        while (true) {
            val e = (System.currentTimeMillis() - start) / 3000f
            t = e.coerceIn(0f, 1f)
            if (e >= 1f) break
            kotlinx.coroutines.delay(16)
        }
    }
    val pct = (t * 100).toInt()
    Box(Modifier.fillMaxSize().background(Color.Black),
        contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("KURD ", fontSize = 36.sp,
                        fontWeight = FontWeight.Bold, color = Color.White)
                    Text("VPN", fontSize = 36.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFE53935))
                }
            }
            Text("هەر بژی کورد", fontSize = 18.sp,
                color = Color.White.copy(alpha = 0.85f))
            Canvas(Modifier.fillMaxWidth(0.96f).height(310.dp)) {
                val w = size.width; val h = size.height
                val lineY = h * 0.86f
                val startX = w * 0.05f; val endX = w * 0.86f
                drawLine(Color.White.copy(alpha = 0.14f),
                    androidx.compose.ui.geometry.Offset(startX, lineY),
                    androidx.compose.ui.geometry.Offset(endX, lineY),
                    strokeWidth = 8f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round)
                val run = ((t - 0.22f) / 0.78f).coerceIn(0f, 1f)
                val rx = startX + (endX - startX) * run
                val hop = kotlin.math.abs(kotlin.math.sin(run * 26f)) *
                    14f * if (run in 0.01f..0.99f) 1f else 0f
                drawLine(Color(0xFFE53935),
                    androidx.compose.ui.geometry.Offset(startX, lineY),
                    androidx.compose.ui.geometry.Offset(rx, lineY),
                    strokeWidth = 8f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round)
                // ---- white rabbit, side view, running ----
                // Detailed drawn rabbit: long ears swept back with
                // pink inner ear, stretched body, powerful hind leg
                // with long foot, front legs reaching, fluffy tail,
                // eye + pink nose + whiskers.
                val ry = lineY - 26f - hop
                val white = Color.White
                val shade = Color(0xFFD9D9E2)
                val pink = Color(0xFFFF8A80)
                val swing = kotlin.math.sin(run * 26f)
                val legSwing = swing * 16f
                fun limb(x0: Float, y0: Float, x1: Float, y1: Float,
                         x2: Float, y2: Float, c: Color, wdt: Float) {
                    drawLine(c, androidx.compose.ui.geometry.Offset(x0, y0),
                        androidx.compose.ui.geometry.Offset(x1, y1),
                        strokeWidth = wdt,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    drawLine(c, androidx.compose.ui.geometry.Offset(x1, y1),
                        androidx.compose.ui.geometry.Offset(x2, y2),
                        strokeWidth = wdt * 0.8f,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
                withTransform({ scale(2.4f, 2.4f,
                    androidx.compose.ui.geometry.Offset(rx, lineY)) }) {
                // far legs (shaded, opposite phase)
                limb(rx - 14f, ry + 12f, rx - 30f + legSwing, ry + 26f,
                    rx - 46f + legSwing, lineY - hop * 0.3f, shade, 10f)
                limb(rx + 20f, ry + 12f, rx + 34f - legSwing, ry + 24f,
                    rx + 48f - legSwing, lineY - hop * 0.3f, shade, 8f)
                // long ears swept back (far ear first)
                fun ear(baseX: Float, baseY: Float, tipX: Float,
                        tipY: Float, c: Color, inner: Boolean) {
                    val p = androidx.compose.ui.graphics.Path().apply {
                        moveTo(baseX, baseY)
                        quadraticBezierTo(baseX - 26f, baseY - 26f,
                            tipX, tipY)
                        quadraticBezierTo(tipX + 16f, tipY + 12f,
                            baseX + 8f, baseY + 6f)
                        close()
                    }
                    drawPath(p, c)
                    if (inner) {
                        val q = androidx.compose.ui.graphics.Path().apply {
                            moveTo(baseX - 2f, baseY - 4f)
                            quadraticBezierTo(baseX - 22f, baseY - 22f,
                                tipX + 8f, tipY + 5f)
                            quadraticBezierTo(baseX - 8f, baseY - 8f,
                                baseX + 4f, baseY + 2f)
                            close()
                        }
                        drawPath(q, pink.copy(alpha = 0.75f))
                    }
                }
                ear(rx + 34f, ry - 24f, rx - 22f, ry - 58f, shade, false)
                // stretched body with haunch
                val rabbitBody = androidx.compose.ui.graphics.Path().apply {
                    moveTo(rx - 34f, ry + 2f)
                    quadraticBezierTo(rx - 38f, ry - 20f, rx - 12f, ry - 24f)
                    quadraticBezierTo(rx + 16f, ry - 28f, rx + 32f, ry - 14f)
                    quadraticBezierTo(rx + 40f, ry + 2f, rx + 24f, ry + 14f)
                    quadraticBezierTo(rx - 4f, ry + 22f, rx - 26f, ry + 16f)
                    quadraticBezierTo(rx - 36f, ry + 12f, rx - 34f, ry + 2f)
                    close()
                }
                drawPath(rabbitBody, white)
                // haunch shading curve
                val haunch = androidx.compose.ui.graphics.Path().apply {
                    moveTo(rx - 28f, ry - 14f)
                    quadraticBezierTo(rx - 8f, ry - 4f, rx - 14f, ry + 14f)
                    quadraticBezierTo(rx - 30f, ry + 8f, rx - 28f, ry - 14f)
                    close()
                }
                drawPath(haunch, shade.copy(alpha = 0.55f))
                // fluffy tail (cluster of circles)
                drawCircle(white, 11f,
                    androidx.compose.ui.geometry.Offset(rx - 38f, ry - 6f))
                drawCircle(white, 8f,
                    androidx.compose.ui.geometry.Offset(rx - 44f, ry + 2f))
                drawCircle(shade, 7f,
                    androidx.compose.ui.geometry.Offset(rx - 34f, ry + 4f))
                // near hind leg: big thigh + long foot
                val thigh = androidx.compose.ui.graphics.Path().apply {
                    moveTo(rx - 24f, ry - 8f)
                    quadraticBezierTo(rx - 2f, ry - 2f, rx - 6f, ry + 16f)
                    quadraticBezierTo(rx - 24f, ry + 20f, rx - 30f, ry + 6f)
                    close()
                }
                drawPath(thigh, white)
                limb(rx - 14f, ry + 16f, rx - 34f - legSwing, ry + 28f,
                    rx - 56f - legSwing, lineY - hop * 0.3f, white, 10f)
                // near front leg reaching forward
                limb(rx + 24f, ry + 12f, rx + 40f + legSwing, ry + 24f,
                    rx + 58f + legSwing, lineY - hop * 0.3f, white, 8f)
                // head: skull, muzzle, cheek
                val rabbitHead = androidx.compose.ui.graphics.Path().apply {
                    moveTo(rx + 28f, ry - 26f)
                    quadraticBezierTo(rx + 46f, ry - 32f, rx + 56f, ry - 20f)
                    quadraticBezierTo(rx + 66f, ry - 12f, rx + 60f, ry - 2f)
                    quadraticBezierTo(rx + 50f, ry + 6f, rx + 38f, ry + 2f)
                    quadraticBezierTo(rx + 26f, ry - 8f, rx + 28f, ry - 26f)
                    close()
                }
                drawPath(rabbitHead, white)
                // near ear over head, pink inside
                ear(rx + 40f, ry - 28f, rx - 12f, ry - 64f, white, true)
                // eye, nose, mouth, whiskers
                drawCircle(Color(0xFF212121), 4f,
                    androidx.compose.ui.geometry.Offset(rx + 50f, ry - 18f))
                drawCircle(Color.White, 1.6f,
                    androidx.compose.ui.geometry.Offset(rx + 51.5f, ry - 19.5f))
                drawCircle(pink, 3.6f,
                    androidx.compose.ui.geometry.Offset(rx + 63f, ry - 8f))
                drawLine(shade,
                    androidx.compose.ui.geometry.Offset(rx + 62f, ry - 4f),
                    androidx.compose.ui.geometry.Offset(rx + 56f, ry + 1f),
                    strokeWidth = 2.5f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round)
                for (i in 0..2) {
                    drawLine(Color.White.copy(alpha = 0.7f),
                        androidx.compose.ui.geometry.Offset(rx + 58f, ry - 8f + i * 4f),
                        androidx.compose.ui.geometry.Offset(rx + 82f, ry - 14f + i * 7f),
                        strokeWidth = 1.8f,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
                }
                // ---- red eagle, white head, swooping ----
                // Detailed drawn eagle: layered feathered wings
                // with finger feathers, fanned tail, white head
                // with brow, hooked yellow beak, talons with claws.
                val swoop = (t / 0.5f).coerceIn(0f, 1f)
                val ex = w * 0.10f + (rx - w * 0.10f) * swoop * 0.80f
                val ey = h * 0.14f + (lineY - 190f - h * 0.14f) * swoop +
                    kotlin.math.sin(t * 18f) * 3f
                val flap = kotlin.math.sin(t * 30f) * 16f
                val red = Color(0xFFC62828)
                val darkRed = Color(0xFF7F1010)
                val bright = Color(0xFFE53935)
                fun feather(x0: Float, y0: Float, x1: Float, y1: Float,
                            x2: Float, y2: Float, c: Color) {
                    val p = androidx.compose.ui.graphics.Path().apply {
                        moveTo(x0, y0)
                        quadraticBezierTo((x0 + x1) / 2f, y1 - 7f, x1, y1)
                        quadraticBezierTo((x1 + x2) / 2f, y2 + 7f, x2, y2)
                        close()
                    }
                    drawPath(p, c)
                }
                withTransform({ scale(2.4f, 2.4f,
                    androidx.compose.ui.geometry.Offset(ex, ey)) }) {
                // far wing: 5 long primary feathers fanning back-up
                for (i in 0..4) {
                    val f = i / 4f
                    feather(ex - 4f, ey - 2f,
                        ex - 58f - 34f * (1f - f),
                        ey - 44f - flap - 26f * f,
                        ex - 34f - 20f * (1f - f), ey + 2f + 8f * f,
                        if (i % 2 == 0) darkRed else red)
                }
                // fanned tail feathers
                for (i in 0..4) {
                    val f = i / 4f
                    feather(ex - 20f, ey + 10f,
                        ex - 62f, ey + 18f + 26f * f,
                        ex - 26f, ey + 24f + 6f * f,
                        if (i % 2 == 0) red else darkRed)
                }
                // body with chest shading
                val ebody = androidx.compose.ui.graphics.Path().apply {
                    moveTo(ex - 30f, ey + 2f)
                    quadraticBezierTo(ex - 14f, ey - 20f, ex + 14f, ey - 16f)
                    quadraticBezierTo(ex + 36f, ey - 12f, ex + 38f, ey + 4f)
                    quadraticBezierTo(ex + 30f, ey + 24f, ex + 2f, ey + 28f)
                    quadraticBezierTo(ex - 24f, ey + 26f, ex - 30f, ey + 2f)
                    close()
                }
                drawPath(ebody, red)
                val chest = androidx.compose.ui.graphics.Path().apply {
                    moveTo(ex + 6f, ey - 12f)
                    quadraticBezierTo(ex + 32f, ey - 8f, ex + 34f, ey + 6f)
                    quadraticBezierTo(ex + 26f, ey + 22f, ex + 6f, ey + 24f)
                    quadraticBezierTo(ex + 16f, ey + 4f, ex + 6f, ey - 12f)
                    close()
                }
                drawPath(chest, bright)
                // near wing: covert layer + 6 primaries
                for (i in 0..5) {
                    val f = i / 5f
                    feather(ex - 2f, ey - 8f,
                        ex - 52f - 44f * (1f - f),
                        ey - 66f - flap - 30f * (1f - f),
                        ex - 30f - 24f * (1f - f), ey - 2f + 12f * f,
                        if (i % 2 == 0) bright else red)
                }
                val covert = androidx.compose.ui.graphics.Path().apply {
                    moveTo(ex + 8f, ey - 12f)
                    quadraticBezierTo(ex - 22f, ey - 44f - flap,
                        ex - 58f, ey - 52f - flap)
                    quadraticBezierTo(ex - 34f, ey - 20f, ex - 16f, ey - 6f)
                    quadraticBezierTo(ex - 2f, ey + 4f, ex + 10f, ey + 2f)
                    close()
                }
                drawPath(covert, Color(0xFFFF5252).copy(alpha = 0.85f))
                // white head: skull, fierce brow, hooked beak
                val head = androidx.compose.ui.graphics.Path().apply {
                    moveTo(ex + 22f, ey - 22f)
                    quadraticBezierTo(ex + 38f, ey - 30f, ex + 48f, ey - 20f)
                    quadraticBezierTo(ex + 54f, ey - 10f, ex + 48f, ey + 2f)
                    quadraticBezierTo(ex + 38f, ey + 10f, ex + 26f, ey + 4f)
                    quadraticBezierTo(ex + 18f, ey - 8f, ex + 22f, ey - 22f)
                    close()
                }
                drawPath(head, Color.White)
                // neck feathers (white spikes into red body)
                for (i in 0..2) {
                    feather(ex + 26f - i * 7f, ey + 2f,
                        ex + 16f - i * 8f, ey + 18f + i * 3f,
                        ex + 30f - i * 7f, ey + 8f, Color.White)
                }
                val beak = androidx.compose.ui.graphics.Path().apply {
                    moveTo(ex + 46f, ey - 20f)
                    quadraticBezierTo(ex + 64f, ey - 18f, ex + 66f, ey - 8f)
                    quadraticBezierTo(ex + 64f, ey + 2f, ex + 56f, ey + 6f)
                    quadraticBezierTo(ex + 58f, ey - 2f, ex + 52f, ey - 4f)
                    quadraticBezierTo(ex + 46f, ey - 8f, ex + 44f, ey - 14f)
                    close()
                }
                drawPath(beak, Color(0xFFFFC107))
                drawLine(Color(0xFF8E1414),
                    androidx.compose.ui.geometry.Offset(ex + 34f, ey - 20f),
                    androidx.compose.ui.geometry.Offset(ex + 48f, ey - 15f),
                    strokeWidth = 5f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round)
                drawCircle(Color(0xFF212121), 4f,
                    androidx.compose.ui.geometry.Offset(ex + 42f, ey - 14f))
                drawCircle(Color.White, 1.6f,
                    androidx.compose.ui.geometry.Offset(ex + 43.5f, ey - 15.5f))
                // legs + talons with claws reaching for the rabbit
                for (dx in listOf(16f, 0f)) {
                    drawLine(Color(0xFFFFC107),
                        androidx.compose.ui.geometry.Offset(ex + dx, ey + 24f),
                        androidx.compose.ui.geometry.Offset(ex + dx + 10f, ey + 42f),
                        strokeWidth = 6f,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    for (c in 0..2) {
                        val a = -0.5f + c * 0.5f
                        drawLine(Color(0xFF212121),
                            androidx.compose.ui.geometry.Offset(
                                ex + dx + 10f, ey + 42f),
                            androidx.compose.ui.geometry.Offset(
                                ex + dx + 10f + kotlin.math.sin(a) * 14f,
                                ey + 42f + kotlin.math.cos(a) * 14f),
                            strokeWidth = 3.5f,
                            cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    }
                }
                }
            }
            Text("$pct%", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                color = Color(0xFFFF5252))
        }
    }
}

/** v6.9.0: one-time unrestricted-battery request on first entry. */
@Composable
fun BatteryDialog() {
    val ctx = LocalContext.current
    var show by remember {
        mutableStateOf(Prefs.bool("battery_ask_pending", false))
    }
    if (!show) return
    val pm = ctx.getSystemService(android.os.PowerManager::class.java)
    if (pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true) {
        Prefs.setBool("battery_ask_pending", false); return
    }
    AlertDialog(
        onDismissRequest = {
            Prefs.setBool("battery_ask_pending", false); show = false
        },
        title = { Text(tr("باتری نامحدود", "Unrestricted battery",
            "پاتری بێ سنوور")) },
        text = { Text(tr(
            "برای اینکه گوشی وسط کار فیلترشکن را نخواباند و قطع نشود، " +
                "باتری برنامه را روی «نامحدود / بدون محدودیت» بگذار.",
            "Set the app battery to Unrestricted so the phone does " +
                "not kill the VPN mid-connection.",
            "پاتریی بەرنامەکە بێ سنوور بکە تا پەیوەندی نەبڕێت.")) },
        confirmButton = {
            TextButton(onClick = {
                Prefs.setBool("battery_ask_pending", false); show = false
                try {
                    ctx.startActivity(Intent(
                        android.provider.Settings
                            .ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:" + ctx.packageName)))
                } catch (_: Throwable) {
                    try {
                        ctx.startActivity(Intent(android.provider.Settings
                            .ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (_: Throwable) { /* honest no-op */ }
                }
            }) { Text(tr("نامحدودش کن", "Make unrestricted",
                "بێ سنووری بکە")) }
        },
        dismissButton = {
            TextButton(onClick = {
                Prefs.setBool("battery_ask_pending", false); show = false
            }) { Text(tr("بعداً", "Later", "دواتر")) }
        },
    )
}

/**
 * Last-crash dialog (v6.2.1): if the previous run died with a
 * Java/Kotlin error, CrashStore saved its exact text; show it once
 * with copy + clear so it can be sent for a real fix instead of
 * guessing. Dismissing keeps the record; clear deletes it.
 */
@Composable
fun CrashDialog() {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var crash by remember { mutableStateOf(CrashStore.read(ctx)) }
    if (crash.isBlank()) return
    AlertDialog(
        onDismissRequest = { crash = "" },
        title = {
            Text(tr("برنامه دفعهٔ قبل پرید بیرون",
                "The app crashed last time",
                "بەرنامەکە جاری پێشوو کەوت"))
        },
        text = {
            Column {
                Text(tr("متن دقیق خطا اینجاست. «کپی» را بزن و برای میوز بفرست تا علت واقعی درست شود.",
                    "The exact error is below. Tap Copy and send it so the real cause can be fixed.",
                    "هەڵە ڕاستەکە لێرەیە. کۆپی دابگرە و بینێرە."))
                Spacer(Modifier.height(8.dp))
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(crash, fontSize = 11.sp,
                        modifier = Modifier.heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(crash))
                toast(ctx, tr("کپی شد ✅", "Copied ✅", "کۆپی کرا ✅"))
            }) { Text(L("copy")) }
        },
        dismissButton = {
            TextButton(onClick = {
                CrashStore.clear(ctx)
                crash = ""
            }) { Text(L("clear")) }
        },
    )
}

private val CardShape = RoundedCornerShape(30.dp)

@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val surface = MaterialTheme.colorScheme.surface
    val rim = MaterialTheme.colorScheme.primary
    Box(
        modifier
            .shadow(16.dp, CardShape, clip = false,
                spotColor = Color(0xFFE53935).copy(alpha = 0.28f))
            .clip(CardShape)
            .background(Brush.verticalGradient(listOf(
                Color(0xFF1B1719), Color(0xFF100E10),
                Color(0xFF08080A))))
            .background(Brush.verticalGradient(listOf(
                Color.White.copy(alpha = 0.08f),
                Color.White.copy(alpha = 0.02f),
                Color.Transparent)))
            .border(1.dp, Brush.verticalGradient(listOf(
                Color.White.copy(alpha = 0.22f),
                rim.copy(alpha = 0.5f),
                Color.White.copy(alpha = 0.04f))), CardShape)
            .padding(20.dp)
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
            val ctx2 = LocalContext.current
            val logo = remember {
                runCatching {
                    ctx2.assets.open("icon.png").use {
                        android.graphics.BitmapFactory.decodeStream(it)
                    }?.asImageBitmap()
                }.getOrNull()
            }
            if (logo != null) {
                androidx.compose.foundation.Image(
                    bitmap = logo, contentDescription = "KURD VPN",
                    modifier = Modifier.size(120.dp)
                        .clip(RoundedCornerShape(28.dp)))
            } else Text("K", fontSize = 48.sp,
                fontWeight = FontWeight.Bold, color = Color(0xFFE53935))
            Text(L("welcome"), fontSize = 26.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center)
            Text(L("welcome_sub"), textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
            Spacer(Modifier.height(6.dp))
            Text(L("methods_list"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
        items(Methods.all.filter {
                it.id != "store" && it.id != "tools" &&
                    it.id != "aethon_config"
            },
            key = { it.id }) { m ->
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MethodGlyph(m, 40)
                    Spacer(Modifier.size(12.dp))
                    Text(if (L.lang == "en") m.en else m.fa, fontSize = 16.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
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

/** Unique logo per protocol id: its own glyph AND its own colour, so no
 *  two protocols ever share a logo (the catalog glyph/colour repeat). */
private val MethodLogos: Map<String, Pair<String, Long>> = mapOf(
    "quick" to ("⚡" to 0xFFFFB300), "scout" to ("⌖" to 0xFF26A69A),
    "mae" to ("✦" to 0xFFEC407A), "smart" to ("◈" to 0xFFFF8F00),
    "masque" to ("MQ" to 0xFF29B6F6), "wg" to ("WG" to 0xFF66BB6A),
    "wiw" to ("W²" to 0xFFAB47BC), "gool" to ("W/M" to 0xFF7E57C2),
    "mim" to ("M²" to 0xFF5C6BC0), "psiphon" to ("P" to 0xFF42A5F5),
    "psiphon_wg" to ("P·W" to 0xFF1E88E5),
    "psiphon_masque" to ("P·M" to 0xFF0288D1),
    "psiphon_gool" to ("P·G" to 0xFF00838F),
    "tor" to ("To" to 0xFF8E24AA), "tor_wg" to ("T·W" to 0xFF6A1B9A),
    "tor_masque" to ("T·M" to 0xFF7B1FA2),
    "tor_gool" to ("T·G" to 0xFFAD1457),
    "aether_manual" to ("Æ✎" to 0xFFFFA000),
    "aethon_config" to ("Æ☰" to 0xFF00ACC1),
    "aether_group" to ("Æ" to 0xFFFF6D00),
    "free" to ("☁" to 0xFF26C6DA), "v2kurd" to ("V2" to 0xFF7C4DFF), "studio" to ("✎" to 0xFFFFCA28),
    "outline" to ("◍" to 0xFF4DB6AC), "private" to ("⛨" to 0xFF607D8B),
    "iran_config" to ("IR" to 0xFF43A047), "singbox" to ("SB" to 0xFF00838F),
    "hysteria2" to ("H2" to 0xFF9575CD), "tuic" to ("TU" to 0xFF00B8D4),
    "shadowtls" to ("ST" to 0xFF37474F),
    "naiveproxy" to ("NP" to 0xFF00897B),
    "freesocks" to ("FS" to 0xFF00ACC1),
    "dns_changer" to ("D⇄" to 0xFF1565C0),
    "ai" to ("AI" to 0xFFBA68C8), "game" to ("G▶" to 0xFFE53935),
    "clean_ip" to ("IP" to 0xFF00E5FF),
    "lantern" to ("La" to 0xFFFF7043), "geph" to ("Ge" to 0xFF8BC34A), "openvpn" to ("OV" to 0xFFEF6C00),
    "softether" to ("SE" to 0xFF6D4C41),
    "amneziawg" to ("AW" to 0xFF3949AB), "npv" to ("NPV" to 0xFF7CB342),
    "fronting" to ("Fr" to 0xFF0097A7),
    "whitedns" to ("WD" to 0xFF78909C),
    "cottendns" to ("CD" to 0xFF455A64), "slipnet" to ("Sl" to 0xFF00BCD4),
    "telegram" to ("✈" to 0xFF229ED9), "brook" to ("Br" to 0xFF1DE9B6),
    "trusttunnel" to ("TT" to 0xFF673AB7),
    "tor_snowflake" to ("❄" to 0xFF4FC3F7),
    "tor_webtunnel" to ("WT" to 0xFF26A69A),
    "tor_conjure" to ("CJ" to 0xFFAB47BC),
    "opera" to ("O" to 0xFFE53935), "veepn" to ("Ve" to 0xFFE53935),
)

@Composable
fun MethodGlyph(m: MethodDef, sizeDp: Int) {
    val (glyph, argb) = MethodLogos[m.id] ?: (m.glyph to m.color)
    val base = Color(0xFFE53935) // Claude design: red icon square
    val shape = RoundedCornerShape((sizeDp * 0.30f).dp)
    Box(
        Modifier.size(sizeDp.dp)
            .shadow(10.dp, shape, clip = false,
                spotColor = base.copy(alpha = 0.85f))
            .clip(shape)
            .background(Brush.verticalGradient(listOf(
                lerp(base, Color.White, 0.45f), base,
                lerp(base, Color.Black, 0.42f))))
            .background(Brush.verticalGradient(listOf(
                Color.White.copy(alpha = 0.28f), Color.Transparent)))
            .border(1.dp, Brush.verticalGradient(listOf(
                Color.White.copy(alpha = 0.55f),
                Color.White.copy(alpha = 0.08f))), shape),
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, color = Color.White, fontWeight = FontWeight.Bold,
            fontSize = (sizeDp * if (glyph.length > 2) 0.30f
                else if (glyph.length > 1) 0.36f else 0.44f).sp,
            maxLines = 1, softWrap = false)
    }
}

@Composable
fun MainScaffold(accent: Color) {
    RegisterVpnStarter()
    val start = useVpnStarter()
    var tab by rememberSaveable { mutableStateOf("home") }
    var subPage by rememberSaveable { mutableStateOf("") }
    var detailId by rememberSaveable { mutableStateOf("") }
    // v6.13.11 (akma): back button at the top of every section —
    // one tap goes back exactly one step.
    var tabHistory by remember { mutableStateOf<List<String>>(emptyList()) }
    fun goTab(next: String) {
        if (next != tab) tabHistory = (tabHistory + tab).takeLast(20)
        tab = next; subPage = ""; detailId = ""
    }
    fun backOne() {
        when {
            detailId.isNotEmpty() -> detailId = ""
            subPage.isNotEmpty() -> subPage = ""
            tabHistory.isNotEmpty() -> {
                tab = tabHistory.last()
                tabHistory = tabHistory.dropLast(1)
            }
            tab != "home" -> tab = "home"
        }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            when {
                detailId.isNotEmpty() -> MethodDetailScreen(
                    if (detailId == "aethon_config") AethonReadyDef
                    else Methods.byId(detailId), accent,
                    back = { detailId = "" },
                    openSub = { subPage = it; detailId = "" },
                    goHome = { detailId = ""; tab = "home" },
                    onOpenMethod = { detailId = it },
                )
                subPage == "log" -> LogScreen(back = { subPage = "" })
                subPage.startsWith("log:") -> LogScreen(
                    back = { subPage = "" },
                    methodId = subPage.removePrefix("log:"))
                subPage == "split" -> SplitScreen { subPage = "" }
                subPage == "aether" -> AetherConfigBuilderScreen(
                    back = { subPage = "" },
                    connect = { methodId ->
                        subPage = ""; tab = "home"
                        start(methodId, Prefs.country)
                    },
                )
                subPage == "aether_configs" -> AetherConfigBuilderScreen(
                    back = { subPage = "" },
                    connect = { methodId ->
                        subPage = ""; tab = "home"
                        start(methodId, Prefs.country)
                    },
                )
                subPage == "countries" -> CountryScreen(back = { subPage = "" })
                subPage == "dns" -> DnsListScreen(accent) { subPage = "" }
                tab == "home" -> HomeScreen(
                    accent,
                    openDetail = { detailId = it },
                    openSub = { subPage = it },
                    goProtocols = { goTab("protocols") },
                    goSpeed = { goTab("speed") },
                    back = { backOne() },
                    canBack = tabHistory.isNotEmpty(),
                )
                tab == "protocols" -> ProtocolsScreen(accent,
                    goHome = { goTab("home") },
                    openSub = { subPage = it },
                    back = { backOne() })
                tab == "speed" -> SpeedSectionScreen(accent,
                    goHome = { goTab("home") },
                    back = { backOne() })
                else -> SettingsScreen(accent,
                    openSub = { subPage = it },
                    back = { backOne() })
            }
        }
        // v6.13.6 (akma): dock redesigned — floating 3D glass
        // black/red pill matching «تست نت», 4 sections RTL:
        // خانه، پروتکل‌ها، تست نت، تنظیمات.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Box(Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(
                    Modifier.fillMaxWidth()
                        .shadow(26.dp, RoundedCornerShape(32.dp),
                            clip = false)
                        .clip(RoundedCornerShape(32.dp))
                        .background(Brush.verticalGradient(listOf(
                            Color(0xFF1B1719), Color(0xFF0D0C0E),
                            Color(0xFF120607))))
                        .border(1.dp, Brush.verticalGradient(listOf(
                            Color.White.copy(alpha = 0.28f),
                            Color(0xFFE53935).copy(alpha = 0.55f),
                            Color.White.copy(alpha = 0.06f))),
                            RoundedCornerShape(32.dp))
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DockItem("⌂", L("home"),
                        tab == "home" && subPage.isEmpty() &&
                            detailId.isEmpty(), accent,
                        Modifier.weight(1f)) {
                        goTab("home")
                    }
                    DockItem("≋", tr("پروتکل‌ها", "Protocols",
                        "پڕۆتۆکۆڵەکان"),
                        tab == "protocols" && subPage.isEmpty() &&
                            detailId.isEmpty(), accent,
                        Modifier.weight(1f)) {
                        goTab("protocols")
                    }
                    DockItem("◔", tr("تست نت", "Net test",
                        "تاقیکردنەوەی نێت"),
                        tab == "speed" && subPage.isEmpty() &&
                            detailId.isEmpty(), accent,
                        Modifier.weight(1f)) {
                        goTab("speed")
                    }
                    DockItem("⧉", L("settings"),
                        tab == "settings" && subPage.isEmpty() &&
                            detailId.isEmpty(), accent,
                        Modifier.weight(1f)) {
                        goTab("settings")
                    }
                }
            }
        }
    }
}

@Composable
fun DockItem(
    icon: String, label: String, selected: Boolean, accent: Color,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val glow by androidx.compose.animation.animateColorAsState(
        if (selected) Color(0xFFE53935) else Color.Transparent,
        tween(260), label = "dockGlow")
    Column(
        modifier
            .clip(RoundedCornerShape(24.dp))
            .clickable { onClick() }
            .padding(horizontal = 4.dp, vertical = 11.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(icon, fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = if (selected) Color(0xFFFF5252)
            else MaterialTheme.colorScheme.onBackground
                .copy(alpha = 0.55f))
        Text(label, fontSize = 13.sp, maxLines = 1,
            softWrap = false,
            fontWeight = if (selected) FontWeight.Bold
                else FontWeight.Normal,
            color = if (selected) Color(0xFFFF5252)
            else MaterialTheme.colorScheme.onBackground
                .copy(alpha = 0.55f))
    }
}

/**
 * Home (Aimobix-style): KURD VPN + «هەر بژی کورد» on top, one big animated
 * 3D K button, the protocol selected in Protocols shown as its own card
 * (its «پروتکل» button opens that protocol's own page), connection clock,
 * clean exit IP + flag + country, and a lone speed-test button.
 * No tools button.
 */
@Composable
fun HomeScreen(
    accent: Color,
    openDetail: (String) -> Unit,
    openSub: (String) -> Unit,
    goProtocols: () -> Unit = {},
    goSpeed: () -> Unit = {},
    back: () -> Unit = {},
    canBack: Boolean = false,
) {
    val ctx = LocalContext.current
    val start = useVpnStarter()
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val selectedPref = prefStr("selected_method", "")
    val methodPref = prefStr("method", "masque")
    val rawId = selectedPref.ifBlank { methodPref }
    // store/tools were removed in v6.1; never let an old selection
    // strand Home. ("aether"/aethon_config resolve to smart in byId.)
    val def = Methods.byId(
        if (rawId == "store" || rawId == "tools") "masque" else rawId)
    val selectedCfgName = prefStr("aether_selected_config", "")
    val country = prefStr("country", "")
    val isThis = active == def.id
    val busy = isThis && state in
        listOf(ConnState.CONNECTED, ConnState.PROXY, ConnState.CONNECTING)
    val openOnly = def.kind == Kind.INFO ||
        (def.kind == Kind.TOOL && def.id != "clean_ip")
    fun toggle() {
        when {
            busy -> stopVpn(ctx)
            openOnly -> openDetail(def.id)
            else -> start(def.id, country)
        }
    }
    // v6.4.0 (akma): for ONLY free / v2kurd / telegram proxy, Home is
    // that protocol's own panel (the section behind «تنظیمات»), not
    // the generic K home. Every other protocol keeps the K home.
    when (def.id) {
        "free", "v2kurd", "telegram" -> {
            Column(Modifier.fillMaxSize()) {
                OutlinedButton(onClick = goSpeed,
                    modifier = Modifier.fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .height(44.dp)) {
                    Text(tr("⚡ تست نت",
                        "⚡ Internet speed test",
                        "⚡ تاقیکردنەوەی خێرایی ئینتەرنێت"),
                        fontSize = 14.sp, maxLines = 1,
                        softWrap = false)
                }
                Box(Modifier.weight(1f)) {
                    when (def.id) {
                        "free" -> FreeConfigsScreen(back = goProtocols)
                        "v2kurd" -> V2KurdScreen(back = goProtocols,
                            goHome = {})
                        else -> TelegramProxyScreen(back = goProtocols)
                    }
                }
            }
            return
        }
    }
    // Compact one-screen Home (akma): no scrolling top-to-bottom.
    Column(
        modifier = Modifier.fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        run {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(4.dp))
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("KURD ", fontSize = 27.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White, maxLines = 1,
                            softWrap = false)
                        Text("VPN", fontSize = 27.sp,
                            fontWeight = FontWeight.Bold, color = accent,
                            maxLines = 1, softWrap = false)
                    }
                }
                Text("هەر بژی کورد", fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onBackground
                        .copy(alpha = 0.85f),
                    maxLines = 1, softWrap = false)
            }
        }
        run {
            Orb(
                accent,
                if (isThis) state else ConnState.IDLE,
                label = when {
                    busy && state != ConnState.CONNECTING -> L("disconnect")
                    busy -> L("connecting")
                    openOnly -> tr("باز کردن", "Open", "کردنەوە")
                    else -> L("connect")
                },
            ) { toggle() }
        }
        run {
            val st by VpnState.state.collectAsState()
            val txt = when (st) {
                ConnState.CONNECTED, ConnState.PROXY ->
                    tr("متصل است", "Connected", "پەیوەستە")
                ConnState.CONNECTING ->
                    tr("در حال اتصال…", "Connecting…", "پەیوەست دەبێت…")
                ConnState.ERROR -> tr("خطا", "Error", "هەڵە")
                else -> tr("وصل نیست", "Not connected", "پەیوەست نییە")
            }
            Row(Modifier.clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.06f))
                .border(1.dp, Color.White.copy(alpha = 0.14f),
                    RoundedCornerShape(50))
                .padding(horizontal = 14.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(
                    if (st == ConnState.CONNECTED ||
                        st == ConnState.PROXY) Color(0xFF2ECC71)
                    else Color(0xFFFF5252)))
                Spacer(Modifier.width(8.dp))
                Text(txt, fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold)
            }
        }
        ConnectTimer()
        // تست نت از داک پایین؛ خانه خلوت می‌ماند.
        // v6.3.0: Psiphon transport + exit country live on Home when a
        // Psiphon protocol is selected, as big full-width stacked cards
        // (not the small chips). Both write the prefs the engine reads
        // on connect (--psiphon-mode / --psiphon-region).
        if (def.id.startsWith("psiphon")) {
            run {
                var showCountries by remember(def.id) {
                    mutableStateOf(false)
                }
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PsiphonTransportCards("psiphon_transport")
                    BigChoiceCard(
                        title = "${flagEmoji(country)}  " +
                            tr("کشور خروجی", "Exit country",
                                "وڵاتی دەرچوون"),
                        subtitle = if (country.isBlank()) L("auto")
                            else countryFaName(country),
                        glyph = if (country.isBlank()) "🌐" else country,
                        color = 0xFF3949AB, selected = showCountries,
                    ) { showCountries = !showCountries }
                    if (showCountries) CountryChoiceCards("country")
                }
            }
        }
        HomeStatusCard(def.id) { openDetail(def.id) }
        if (!def.id.startsWith("psiphon")) RouteMapCard()
    }
}


/**
 * v6.12.0 (akma) connect timer under the big K button: elapsed
 * seconds counting up, current stage, approximate remaining from
 * this protocol's previous successful connect (labelled
 * approximate, never fake-exact), honest longer-than-usual note,
 * and «در X ثانیه وصل شد» on success. State lives in VpnState
 * (app level), so navigation never cancels or loses it.
 */
@Composable
fun ConnectTimer() {
    val state by VpnState.state.collectAsState()
    val startedAt by VpnState.connectStartedAt.collectAsState()
    val stage by VpnState.connectStage.collectAsState()
    val lastSec by VpnState.lastConnectSec.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val connecting = state == ConnState.CONNECTING && startedAt > 0L
    val justConnected = (state == ConnState.CONNECTED ||
        state == ConnState.PROXY) && lastSec > 0L
    if (!connecting && !justConnected) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(connecting, startedAt) {
        while (connecting) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(500)
        }
    }
    val usual = if (active.isNotBlank())
        Prefs.long("connect_time_$active", 0L) else 0L
    GlassCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (justConnected && !connecting) {
                Text(tr("در $lastSec ثانیه وصل شد ✅",
                    "Connected in $lastSec seconds ✅",
                    "لە $lastSec چرکەدا پەیوەست بوو ✅"),
                    fontSize = 16.sp, fontWeight = FontWeight.Bold,
                    color = Color(0xFF2ECC71))
            } else {
                val elapsed = ((now - startedAt) / 1000L)
                    .coerceAtLeast(0L)
                Text("⏱ $elapsed " + tr("ثانیه", "sec", "چرکە"),
                    fontSize = 22.sp, fontWeight = FontWeight.Bold)
                if (stage.isNotBlank()) Text(stage, fontSize = 13.5.sp,
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.75f))
                when {
                    usual > 0L && elapsed < usual -> Text(
                        tr("حدود ${usual - elapsed} ثانیهٔ دیگر " +
                            "(تقریبی؛ معمولاً $usual ثانیه طول می‌کشد)",
                            "About ${usual - elapsed}s more " +
                            "(approximate; usually $usual s)",
                            "نزیکەی ${usual - elapsed} چرکەی تر"),
                        fontSize = 13.sp)
                    usual > 0L -> Text(
                        tr("بیشتر از معمول طول کشید، هنوز داره تلاش می‌کنه",
                            "Taking longer than usual, still trying",
                            "لە ئاسایی زیاتر خایاند، هێشتا هەوڵ دەدات"),
                        fontSize = 13.sp, color = Color(0xFFFFC107))
                    else -> Text(
                        tr("اولین اتصال این پروتکل است؛ زمان تقریبی هنوز نداریم",
                            "First connect of this protocol; no estimate yet",
                            "یەکەم پەیوەندیی ئەم پڕۆتۆکۆڵەیە"),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.65f))
                }
            }
        }
    }
}

/** Speed test on Home is just this button (result appears under it).
 *  The run lives in [UiTaskController] (app scope), so leaving Home
 *  mid-test neither cancels it nor loses the result. */
@Composable
fun SpeedTestButton() {
    val speed by UiTaskController.speedState.collectAsState()
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        OutlinedButton(
            enabled = !speed.running,
            onClick = { UiTaskController.startSpeedTest() },
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            Text(
                if (speed.running) tr("در حال تست سرعت…", "Testing speed…",
                    "خێرایی تاقی دەکرێتەوە…")
                else tr("تست سرعت", "Speed test", "تاقیکردنەوەی خێرایی"),
                fontSize = 15.sp, maxLines = 1, softWrap = false)
        }
        if (speed.result.isNotBlank()) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(speed.result, fontSize = 13.5.sp,
                    textAlign = TextAlign.Center)
            }
        }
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
            val accentLine = MaterialTheme.colorScheme.primary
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
                line(history.map { it.second }, accentLine)
            }
            if (!live || history.isEmpty()) {
                Text(tr("آماده — بدون ترافیک زنده", "Ready — no live traffic",
                        "ئامادە — بەبێ هاتوچۆی زیندوو"), fontSize = 12.sp,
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
                StatCell(tr("مجموع دانلود جلسه", "Session download", "کۆی داگرتنی دانیشتن"),
                    if (live) fmtBytes(sessionDown) else "—", ltr = true)
                StatCell(tr("مجموع آپلود جلسه", "Session upload", "کۆی بارکردنی دانیشتن"),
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
        ConnState.IDLE -> accent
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
    Box(Modifier.size(218.dp).clickable { onClick() }, contentAlignment = Alignment.Center) {
        // warm halo behind the button (static radial gradient, no blur)
        Box(Modifier.size(218.dp).clip(CircleShape).background(
            Brush.radialGradient(listOf(
                accent.copy(alpha = 0.30f), Color.Transparent))))
        Box(Modifier.size(214.dp).clip(CircleShape)
            .border(1.dp, accent.copy(alpha = 0.35f), CircleShape))
        Box(
            Modifier.size(190.dp)
                .shadow(40.dp, CircleShape, clip = false,
                    spotColor = accent.copy(alpha = 0.9f))
                .graphicsLayer {
                    val sc = pulseState?.value ?: 1f
                    scaleX = sc; scaleY = sc
                }
                .clip(CircleShape)
                .background(Brush.radialGradient(
                    colors = listOf(lerp(accent, Color.White, 0.18f),
                        accent, lerp(accent, Color.Black, 0.35f)),
                    center = androidx.compose.ui.geometry.Offset(270f, 165f),
                    radius = 345f))
                .border(2.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.08f))), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            // glass highlight, top
            Box(Modifier.size(190.dp).clip(CircleShape).background(
                Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.30f), Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(270f, 90f),
                    radius = 225f)))
            // glowing arc along the bottom
            Canvas(Modifier.size(168.dp)) {
                drawArc(
                    color = stateColor.copy(alpha = 0.85f),
                    startAngle = 25f, sweepAngle = 130f, useCenter = false,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 7f,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("K", fontSize = 86.sp, fontWeight = FontWeight.Bold,
                    lineHeight = 86.sp, color = Color.White)
                Text(label, fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.92f), fontSize = 16.sp)
            }
        }
    }
}


/** v6.13.14 (akma): connection route map — own drawn graphic
 *  (no external map service, nothing leaks), Iran -> measured
 *  exit country. Coordinates are country centres, honest label
 *  from the measured exit only. */
private val CountryXY = mapOf(
    "IR" to (53f to 32f), "DE" to (10f to 51f), "NL" to (5f to 52f),
    "GB" to (-2f to 54f), "FR" to (2f to 47f), "US" to (-98f to 39f),
    "CA" to (-106f to 56f), "TR" to (35f to 39f), "AE" to (54f to 24f),
    "JP" to (138f to 37f), "SG" to (104f to 1f), "AU" to (134f to -25f),
    "CH" to (8f to 47f), "SE" to (15f to 62f), "FI" to (25f to 62f),
    "NO" to (8f to 61f), "DK" to (10f to 56f), "PL" to (19f to 52f),
    "LT" to (24f to 56f), "LV" to (25f to 57f), "EE" to (25f to 59f),
    "AT" to (14f to 47f), "BE" to (4f to 50f), "ES" to (-4f to 40f),
    "IT" to (12f to 42f), "PT" to (-8f to 39f), "CZ" to (15f to 49f),
    "RO" to (25f to 46f), "BG" to (25f to 42f), "HR" to (16f to 45f),
    "RS" to (21f to 44f), "SK" to (19f to 48f), "HU" to (19f to 47f),
    "RU" to (90f to 60f), "CN" to (105f to 35f), "IN" to (78f to 21f),
    "ID" to (107f to -6f), "BR" to (-52f to -10f), "MX" to (-102f to 23f),
    "IQ" to (44f to 33f), "PK" to (70f to 30f), "KZ" to (67f to 48f),
)


/** v6.13.26 (akma): rough country outlines (own simplified
 *  polygons, lon/lat) so the route map shows Iran and the
 *  destination country itself, not only an arc. */
private val CountryShapes = mapOf(
    "IR" to listOf(44f to 39.5f, 46f to 39f, 48.5f to 38.5f,
        50f to 37.5f, 54f to 38f, 56f to 38f, 58f to 37.5f,
        61f to 36.5f, 63f to 34f, 63f to 30f, 61.5f to 29f,
        61f to 25.5f, 59f to 26.5f, 57f to 27f, 55f to 26.5f,
        52f to 26f, 50f to 27f, 49f to 30f, 48f to 30f,
        47f to 32f, 46f to 34f, 45f to 37f, 44f to 38.5f),
    "FR" to listOf(-5f to 48f, 0f to 50f, 5f to 50f, 8f to 49f,
        7f to 44f, 3f to 43f, -2f to 44f),
    "DE" to listOf(6f to 54f, 10f to 54f, 14f to 54f, 14f to 51f,
        12f to 48f, 8f to 47f, 6f to 50f),
    "NL" to listOf(3f to 51f, 6f to 53f, 7f to 53f, 6f to 51f),
    "GB" to listOf(-5f to 50f, -3f to 53f, -5f to 58f, -2f to 58f,
        0f to 53f, 1f to 51f),
    "US" to listOf(-124f to 48f, -117f to 49f, -104f to 49f,
        -97f to 49f, -92f to 48f, -84f to 47f, -79f to 43f,
        -71f to 45f, -67f to 45f, -70f to 42f, -74f to 40f,
        -76f to 35f, -79f to 33f, -81f to 31f, -81f to 26f,
        -82f to 28f, -84f to 30f, -89f to 29f, -94f to 29f,
        -97f to 26f, -99f to 27f, -104f to 29f, -106f to 32f,
        -111f to 31f, -117f to 33f, -120f to 34f, -122f to 37f,
        -124f to 42f, -124f to 46f),
    "CA" to listOf(-141f to 70f, -110f to 68f, -85f to 66f,
        -65f to 60f, -60f to 46f, -75f to 45f, -95f to 49f,
        -125f to 49f, -132f to 56f),
    "TR" to listOf(26f to 42f, 35f to 42f, 44f to 39f, 42f to 37f,
        36f to 36f, 30f to 36f, 27f to 37f),
    "AE" to listOf(51f to 25f, 56f to 26f, 56f to 24f, 52f to 24f),
    "JP" to listOf(130f to 31f, 133f to 34f, 137f to 35f,
        140f to 36f, 141f to 40f, 142f to 44f, 140f to 42f,
        138f to 38f, 135f to 34f, 131f to 33f),
    "SG" to listOf(103f to 1f, 104f to 2f, 104f to 1f),
    "AU" to listOf(113f to -22f, 114f to -32f, 118f to -35f,
        130f to -32f, 138f to -35f, 146f to -39f, 150f to -37f,
        153f to -27f, 146f to -19f, 142f to -11f, 136f to -15f,
        132f to -11f, 126f to -14f, 122f to -17f, 117f to -20f),
    "CH" to listOf(6f to 47f, 8f to 48f, 10f to 47f, 9f to 46f,
        7f to 46f),
    "SE" to listOf(12f to 56f, 17f to 56f, 18f to 59f, 21f to 63f,
        24f to 66f, 20f to 69f, 15f to 64f, 12f to 59f),
    "PL" to listOf(14f to 54f, 19f to 55f, 23f to 54f, 24f to 50f,
        19f to 49f, 15f to 51f),
    "LT" to listOf(21f to 56f, 24f to 56f, 26f to 56f, 25f to 54f,
        22f to 55f),
    "ES" to listOf(-9f to 44f, -2f to 44f, 3f to 42f, 0f to 39f,
        -2f to 37f, -6f to 36f, -9f to 37f),
    "IT" to listOf(8f to 44f, 12f to 46f, 14f to 46f, 13f to 42f,
        16f to 40f, 18f to 40f, 16f to 38f, 13f to 41f, 10f to 44f),
    "RU" to listOf(30f to 60f, 50f to 68f, 90f to 70f, 130f to 72f,
        170f to 66f, 160f to 55f, 130f to 48f, 90f to 50f,
        50f to 52f, 35f to 55f),
    "CN" to listOf(78f to 40f, 85f to 47f, 100f to 50f,
        120f to 50f, 130f to 45f, 122f to 38f, 120f to 30f,
        110f to 20f, 100f to 22f, 90f to 28f, 80f to 33f),
    "IN" to listOf(68f to 24f, 72f to 20f, 76f to 10f, 80f to 8f,
        80f to 15f, 88f to 22f, 92f to 24f, 88f to 28f, 78f to 32f,
        70f to 30f),
)

/** ChatGPT-home style status card: flag + country / IP / ping with
 *  signal bars (bars from the real measured ping; none = dim). */
@Composable
fun HomeStatusCard(defId: String, openSettings: () -> Unit = {}) {
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val ip by VpnState.exitIp.collectAsState()
    val cc by VpnState.exitCountry.collectAsState()
    val city by VpnState.exitCity.collectAsState()
    var ipHidden by remember { mutableStateOf(false) }
    val connected = state == ConnState.CONNECTED ||
        state == ConnState.PROXY
    val livePing by VpnState.ping.collectAsState()
    val speed by VpnState.speed.collectAsState()
    val since by VpnState.connectedSince.collectAsState()
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(connected, since) {
        while (connected && since > 0L) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }
    val ping = if (connected && livePing > 0) livePing.toInt()
        else (savedPingMs(if (active.isNotBlank()) active else defId)?.toInt() ?: -1)
    val def = Methods.byId(defId)
    val dur = if (connected && since > 0L)
        ((nowMs - since) / 1000).coerceAtLeast(0) else -1L
    @Composable
    fun Cell(label: String, value: String, modifier: Modifier = Modifier,
             ltr: Boolean = false, onTap: (() -> Unit)? = null) {
        Column(modifier.then(
            if (onTap != null) Modifier.clickable { onTap() } else Modifier)) {
            Text(label, fontSize = 13.sp, maxLines = 1, softWrap = false,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            Spacer(Modifier.height(4.dp))
            if (ltr) CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(value, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, softWrap = false)
            } else Text(value, fontSize = 18.sp,
                fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
    @Composable
    fun Divider() {
        Box(Modifier.fillMaxWidth().height(1.dp)
            .background(Color.White.copy(alpha = 0.09f)))
    }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Sample home: protocol | country+flag in one card.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable { openSettings() },
                    verticalAlignment = Alignment.CenterVertically) {
                    MethodGlyph(def, 44)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(tr("پروتکل", "Protocol", "پڕۆتۆکۆڵ"),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.6f))
                        Text(
                            if (connected && active.isNotBlank())
                                connectedLabel(active)
                            else if (L.lang == "en") def.en else def.fa,
                            fontSize = 18.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("⚙ " + L("settings"), fontSize = 12.sp,
                            color = Color(0xFFFF5252))
                    }
                }
                Box(Modifier.width(1.dp).height(56.dp)
                    .background(Color.White.copy(alpha = 0.12f)))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("کشور", "Country", "وڵات"), fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.6f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when {
                                connected && cc.isNotBlank() ->
                                    countryFaName(cc) +
                                        if (city.isNotBlank()) " · $city" else ""
                                connected -> tr("کشور نامشخص",
                                    "Country unknown", "وڵات نادیارە")
                                else -> tr("وصل نیست", "Not connected",
                                    "پەیوەست نییە")
                            },
                            fontSize = 18.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f))
                        Text(if (connected && cc.isNotBlank())
                            flagEmoji(cc) else "🌐", fontSize = 30.sp)
                    }
                }
            }
            Divider()
            Row(Modifier.fillMaxWidth()) {
                Cell(tr("پینگ", "Ping", "پینگ"),
                    if (ping > 0) "$ping ms" else "—",
                    Modifier.weight(1f), ltr = true)
                Cell("IP",
                    if (connected && ip.isNotBlank())
                        if (ipHidden) "•••.•••.•••.•••" else ip else "—",
                    Modifier.weight(1.4f), ltr = true,
                    onTap = {
                        if (connected && ip.isNotBlank())
                            ipHidden = !ipHidden
                    })
                Cell(tr("کیفیت", "Quality", "کوالێتی"),
                    when {
                        !connected || ping <= 0 -> "—"
                        ping < 150 -> tr("عالی", "Great", "زۆر باش")
                        ping < 350 -> tr("خوب", "Good", "باش")
                        ping < 700 -> tr("متوسط", "Fair", "مامناوەند")
                        else -> tr("ضعیف", "Weak", "لاواز")
                    }, Modifier.weight(0.8f))
            }
            Divider()
            Row(Modifier.fillMaxWidth()) {
                Cell("↓ " + tr("دانلود", "Download", "داگرتن"),
                    if (connected) fmtSpeed(speed.first) else "—",
                    Modifier.weight(1f), ltr = true)
                Cell("↑ " + tr("آپلود", "Upload", "بارکردن"),
                    if (connected) fmtSpeed(speed.second) else "—",
                    Modifier.weight(1f), ltr = true)
                Cell(tr("مدت", "Duration", "ماوە"),
                    if (dur >= 0) "%d:%02d:%02d".format(
                        dur / 3600, (dur % 3600) / 60, dur % 60)
                    else "—", Modifier.weight(1f), ltr = true)
            }
        }
    }
}


@Composable
fun RouteMapCard() {
    val state by VpnState.state.collectAsState()
    val exitCountry by VpnState.exitCountry.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val connectedNow = state == ConnState.CONNECTED ||
        state == ConnState.PROXY
    val code = if (connectedNow)
        exitCountry.trim().uppercase() else ""
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("مسیر اتصال", "Connection route", "ڕێگای پەیوەندی"),
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Canvas(Modifier.fillMaxWidth().height(116.dp)) {
                fun pt(lon: Float, lat: Float) =
                    androidx.compose.ui.geometry.Offset(
                        (lon + 180f) / 360f * size.width,
                        (90f - lat) / 180f * size.height)
                // dotted world grid (own graphic)
                var gx = -150f
                while (gx <= 180f) {
                    var gy = -60f
                    while (gy <= 75f) {
                        drawCircle(Color.White.copy(alpha = 0.10f),
                            2.2f, pt(gx, gy))
                        gy += 15f
                    }
                    gx += 15f
                }
                val iran = CountryXY["IR"]!!
                val dest = CountryXY[code]
                val a = pt(iran.first, iran.second)
                // Country shapes + names (akma): Iran in gold,
                // destination in red; unknown shape = labelled
                // marker only, never a fake outline.
                fun drawShape(cc: String, fill: Color) {
                    val poly = CountryShapes[cc] ?: return
                    val path = androidx.compose.ui.graphics.Path()
                    poly.forEachIndexed { i, (lon, lat) ->
                        val q = pt(lon, lat)
                        if (i == 0) path.moveTo(q.x, q.y)
                        else path.lineTo(q.x, q.y)
                    }
                    path.close()
                    drawPath(path, fill.copy(alpha = 0.35f))
                    drawPath(path, fill,
                        style = androidx.compose.ui.graphics
                            .drawscope.Stroke(width = 2.5f))
                }
                fun drawLabel(text: String,
                        at: androidx.compose.ui.geometry.Offset,
                        color: Color) {
                    drawContext.canvas.nativeCanvas.apply {
                        val paint = android.graphics.Paint().apply {
                            isAntiAlias = true
                            textSize = 26f
                            this.color = android.graphics.Color
                                .argb(255, (color.red * 255).toInt(),
                                    (color.green * 255).toInt(),
                                    (color.blue * 255).toInt())
                            typeface = android.graphics.Typeface
                                .create(android.graphics.Typeface
                                    .DEFAULT,
                                    android.graphics.Typeface.BOLD)
                            textAlign = android.graphics.Paint
                                .Align.CENTER
                            setShadowLayer(6f, 0f, 0f,
                                android.graphics.Color.BLACK)
                        }
                        drawText(text, at.x, at.y - 18f, paint)
                    }
                }

                // All continents faint (akma): every country area
                // visible dim; Iran + connected country bright.
                val continents = listOf(
                    // North America (recognisable: Alaska, Canada,
                    // USA, Mexico, Central America)
                    listOf(-168f to 65f,-158f to 71f,-140f to 70f,-125f to 70f,-110f to 68f,-95f to 69f,-85f to 66f,-78f to 62f,-65f to 60f,-55f to 52f,-60f to 46f,-70f to 42f,-74f to 39f,-76f to 35f,-81f to 31f,-81f to 25f,-84f to 30f,-89f to 29f,-94f to 29f,-97f to 26f,-97f to 22f,-94f to 18f,-87f to 21f,-88f to 16f,-83f to 9f,-78f to 8f,-83f to 15f,-90f to 14f,-95f to 16f,-102f to 18f,-105f to 20f,-110f to 24f,-114f to 30f,-117f to 33f,-122f to 37f,-124f to 46f,-130f to 54f,-145f to 60f,-158f to 58f,-165f to 60f),
                    // South America
                    listOf(-78f to 7f,-72f to 12f,-64f to 10f,-52f to 5f,-44f to -3f,-35f to -8f,-39f to -15f,-40f to -22f,-48f to -28f,-52f to -33f,-58f to -39f,-65f to -41f,-67f to -46f,-69f to -52f,-72f to -54f,-74f to -48f,-73f to -37f,-71f to -30f,-70f to -20f,-70f to -18f,-75f to -15f,-79f to -8f,-81f to -4f,-80f to 1f),
                    // Europe
                    listOf(-9f to 37f,-9f to 43f,-2f to 44f,-1f to 46f,-5f to 48f,-1f to 50f,2f to 51f,5f to 53f,8f to 54f,8f to 57f,10f to 59f,5f to 59f,5f to 62f,10f to 65f,14f to 68f,20f to 70f,28f to 71f,32f to 68f,30f to 62f,28f to 59f,24f to 58f,21f to 56f,18f to 56f,14f to 54f,19f to 55f,24f to 58f,28f to 59f,30f to 55f,28f to 50f,24f to 48f,28f to 45f,28f to 41f,23f to 40f,22f to 37f,19f to 42f,15f to 44f,12f to 46f,10f to 44f,8f to 44f,7f to 44f,3f to 43f,3f to 42f,0f to 39f,-2f to 37f),
                    // Britain + Ireland
                    listOf(-5f to 50f,-3f to 53f,-5f to 55f,-6f to 58f,-3f to 59f,-1f to 57f,0f to 53f,1f to 51f),
                    listOf(-10f to 52f,-8f to 55f,-6f to 55f,-6f to 52f,-8f to 51f),
                    // Africa
                    listOf(-6f to 35f,0f to 36f,10f to 37f,11f to 34f,20f to 32f,30f to 31f,32f to 31f,34f to 28f,35f to 24f,38f to 20f,40f to 15f,43f to 12f,48f to 11f,51f to 12f,51f to 10f,48f to 5f,42f to -2f,40f to -10f,36f to -20f,33f to -26f,28f to -33f,20f to -35f,17f to -32f,15f to -27f,12f to -18f,13f to -12f,9f to -1f,9f to 4f,4f to 6f,-3f to 5f,-8f to 5f,-13f to 8f,-17f to 15f,-17f to 21f,-15f to 25f,-10f to 31f),
                    // Asia (Arabia, India, SE Asia, China, Siberia)
                    listOf(28f to 41f,36f to 36f,42f to 37f,44f to 39f,48f to 30f,50f to 26f,52f to 25f,55f to 24f,58f to 23f,60f to 25f,57f to 27f,61f to 25f,66f to 25f,68f to 23f,72f to 20f,73f to 16f,76f to 10f,77f to 8f,80f to 13f,80f to 15f,84f to 18f,88f to 22f,92f to 22f,92f to 16f,94f to 17f,97f to 16f,98f to 10f,100f to 6f,103f to 1f,104f to 8f,107f to 12f,109f to 15f,106f to 20f,110f to 20f,114f to 22f,118f to 25f,121f to 28f,122f to 31f,120f to 34f,122f to 38f,124f to 40f,127f to 40f,130f to 42f,132f to 43f,137f to 46f,140f to 48f,142f to 52f,140f to 56f,142f to 60f,150f to 60f,156f to 52f,162f to 58f,170f to 66f,178f to 66f,170f to 70f,150f to 72f,130f to 72f,110f to 74f,90f to 75f,70f to 72f,55f to 69f,45f to 68f,35f to 65f,32f to 60f,30f to 55f,28f to 50f,28f to 45f),
                    // Indonesia / Papua
                    listOf(95f to 5f,100f to 0f,104f to -3f,106f to -6f,110f to -7f,114f to -8f,119f to -9f,125f to -10f,131f to -4f,136f to -2f,141f to -3f,146f to -6f,150f to -9f,147f to -9f,142f to -8f,136f to -7f,131f to -9f,125f to -9f,119f to -10f,114f to -9f,106f to -8f,100f to -2f,96f to 2f),
                    // Australia + NZ
                    listOf(113f to -22f,114f to -28f,115f to -34f,118f to -35f,124f to -33f,130f to -32f,134f to -33f,136f to -35f,138f to -36f,140f to -38f,145f to -38f,147f to -39f,150f to -37f,153f to -32f,153f to -27f,151f to -24f,149f to -20f,146f to -19f,143f to -15f,142f to -11f,142f to -17f,140f to -18f,136f to -15f,136f to -12f,132f to -11f,130f to -13f,126f to -14f,122f to -17f,118f to -20f,114f to -22f),
                    listOf(167f to -46f,171f to -42f,174f to -41f,176f to -38f,178f to -37f,175f to -37f,173f to -39f,169f to -43f,167f to -45f),
                    // Japan
                    listOf(130f to 31f,132f to 33f,135f to 34f,137f to 35f,139f to 35f,140f to 36f,141f to 40f,142f to 44f,143f to 43f,141f to 42f,140f to 39f,138f to 38f,136f to 35f,133f to 34f,131f to 33f),
                )
                continents.forEach { poly ->
                    val path = androidx.compose.ui.graphics.Path()
                    poly.forEachIndexed { i, (lon, lat) ->
                        val q = pt(lon, lat)
                        if (i == 0) path.moveTo(q.x, q.y)
                        else path.lineTo(q.x, q.y)
                    }
                    path.close()
                    drawPath(path, Color.White.copy(alpha = 0.07f))
                    drawPath(path, Color.White.copy(alpha = 0.22f),
                        style = androidx.compose.ui.graphics
                            .drawscope.Stroke(width = 1.6f))
                }
                // Sample route: big Iran shape (right) and big
                // destination shape (left), dotted arc between.
                fun bigShape(cc: String, cx: Float, fill: Color) {
                    val poly = CountryShapes[cc] ?: return
                    val minLon = poly.minOf { it.first }
                    val maxLon = poly.maxOf { it.first }
                    val minLat = poly.minOf { it.second }
                    val maxLat = poly.maxOf { it.second }
                    val bw = size.width * 0.30f
                    val bh = size.height * 0.72f
                    val sc = minOf(bw / (maxLon - minLon).coerceAtLeast(1f),
                        bh / (maxLat - minLat).coerceAtLeast(1f))
                    val ox = cx - (maxLon - minLon) * sc / 2f
                    val oy = size.height * 0.08f +
                        (bh - (maxLat - minLat) * sc) / 2f
                    val path = androidx.compose.ui.graphics.Path()
                    poly.forEachIndexed { i, (lon, lat) ->
                        val x = ox + (lon - minLon) * sc
                        val y = oy + (maxLat - lat) * sc
                        if (i == 0) path.moveTo(x, y)
                        else path.lineTo(x, y)
                    }
                    path.close()
                    drawPath(path, fill.copy(alpha = 0.22f))
                    drawPath(path, fill,
                        style = androidx.compose.ui.graphics
                            .drawscope.Stroke(width = 3f))
                }
                bigShape("IR", size.width * 0.82f, Color(0xFFFF5252))
                if (code.isNotBlank() && code != "IR")
                    bigShape(code, size.width * 0.18f, Color(0xFFFF5252))
                drawCircle(Color(0xFFFFC107), 9f, a)
                drawCircle(Color.White, 4f, a)
                drawLabel(tr("ایران", "Iran", "ئێران"), a,
                    Color(0xFFFFC107))
                if (dest != null && code != "IR") {
                    val b = pt(dest.first, dest.second)
                    val mid = androidx.compose.ui.geometry.Offset(
                        (a.x + b.x) / 2f,
                        minOf(a.y, b.y) - size.height * 0.28f)
                    val path = androidx.compose.ui.graphics.Path().apply {
                        moveTo(a.x, a.y)
                        quadraticBezierTo(mid.x, mid.y, b.x, b.y)
                    }
                    drawPath(path, Color(0xFFFF5252),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(
                            width = 4.5f,
                            cap = androidx.compose.ui.graphics.StrokeCap.Round,
                            pathEffect = androidx.compose.ui.graphics
                                .PathEffect.dashPathEffect(
                                    floatArrayOf(0.1f, 14f), 0f)))
                    drawCircle(Color(0xFFE53935), 11f, b)
                    drawCircle(Color.White, 5f, b)
                    drawLabel(countryFaName(code), b,
                        Color(0xFFFF5252))
                }
            }
            Text(
                "🇮🇷 " + tr("ایران", "Iran", "ئێران") + "  ←  " +
                    (if (connectedNow && active.isNotBlank()) connectedLabel(active) else tr("وصل نیست", "Not connected", "پەیوەست نییە")) + "  ←  " +
                    if (code.isBlank())
                        tr("کشور نامشخص", "Country unknown", "وڵات نادیارە")
                    else if (code == "IR")
                        tr("خروجی ایران", "Exit: Iran", "دەرچوون: ئێران")
                    else flagEmoji(code) + " " + countryFaName(code),
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * App-level connection starter: starting a connection never depends on
 * which page is on screen. The application context is registered in
 * [MainActivity.onCreate]; only the VPN-permission launcher needs an
 * Activity, and that is registered once from the root scaffold
 * ([RegisterVpnStarter]) — page changes never unregister it, and a
 * pending start intent survives navigation.
 */
object ConnectionController {
    private var appCtx: Context? = null
    private var permissionRequest: ((Intent) -> Unit)? = null
    private var pending: Intent? = null

    fun init(ctx: Context) { appCtx = ctx.applicationContext }

    fun registerPermissionRequest(request: (Intent) -> Unit) {
        permissionRequest = request
    }

    /** Permission dialog answered; start the pending connection if granted. */
    fun onPermissionResult(granted: Boolean) {
        val intent = pending
        pending = null
        val ctx = appCtx ?: return
        if (granted && intent != null) {
            try {
                ContextCompat.startForegroundService(ctx, intent)
            } catch (t: Throwable) {
                toast(ctx, "شروع اتصال نشد: ${t.message}")
            }
        } else if (!granted) {
            toast(ctx, "اجازهٔ VPN داده نشد")
        }
    }

    fun start(method: String, country: String,
              testMode: Boolean = false, depth: String = "fast") {
        val ctx = appCtx ?: return
        val def = Methods.byId(method)
        if (def.kind == Kind.INFO ||
            (def.kind == Kind.TOOL && method != "clean_ip")) {
            toast(ctx, def.descFa)
            return
        }
        // A manual connect must not fight a running protocol test (the
        // test itself starts through here with testMode=true).
        if (!testMode && UiTaskController.testState.value.running) {
            toast(ctx, tr("تست پروتکل در حال اجراست؛ اول آن را متوقف کن.",
                "A protocol test is running; stop it first.",
                "تاقیکردنەوەی پرۆتۆکۆڵ لە کاردایە؛ سەرەتا بیوەستێنە."))
            return
        }
        val intent = Intent(ctx, KurdVpnService::class.java).apply {
            action = KurdVpnService.ACTION_START
            putExtra(KurdVpnService.EXTRA_METHOD, method)
            putExtra(KurdVpnService.EXTRA_COUNTRY, country)
            if (testMode) {
                putExtra("test_mode", true)
                putExtra(KurdVpnService.EXTRA_TEST_DEPTH, depth)
            }
        }
        // A test must prove the full device tunnel, never proxy-only.
        // startForegroundService can throw when the app is backgrounded
        // (Android 12+); that must be an honest error, never a crash.
        fun startService() {
            try {
                ContextCompat.startForegroundService(ctx, intent)
            } catch (t: Throwable) {
                if (testMode) throw t
                toast(ctx, "شروع اتصال نشد؛ برنامه را باز نگه دار و دوباره بزن.")
            }
        }
        if (Prefs.proxyOnly && !testMode) {
            startService()
            return
        }
        val prepare = VpnService.prepare(ctx)
        if (prepare == null) {
            startService()
        } else {
            pending = intent
            val request = permissionRequest
            if (request != null) request(prepare)
            else toast(ctx, "اجازهٔ VPN داده نشد")
        }
    }

    fun stop() {
        appCtx?.let { stopVpn(it) }
    }

    fun showToast(msg: String) {
        appCtx?.let { toast(it, msg) }
    }
}

/** Registers the Activity-result launcher for VPN permission at the root
 *  of the UI tree, once, for [ConnectionController]. */
@Composable
fun RegisterVpnStarter() {
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        ConnectionController.onPermissionResult(
            res.resultCode == Activity.RESULT_OK)
    }
    ConnectionController.registerPermissionRequest { launcher.launch(it) }
}

/**
 * Extended starter: testMode=true puts the "test_mode" extra on the start
 * intent so the service runs a short/fast connect for protocol tests.
 * Delegates to the app-level [ConnectionController], so the caller page
 * can leave the screen without affecting the start.
 */
@Composable
fun useVpnStarterEx(): (method: String, country: String, testMode: Boolean, depth: String) -> Unit =
    { method, country, testMode, depth ->
        ConnectionController.start(method, country, testMode, depth)
    }

@Composable
fun useVpnStarter(): (method: String, country: String) -> Unit =
    { method, country -> ConnectionController.start(method, country) }

fun stopVpn(ctx: Context) {
    try {
        ctx.startService(Intent(ctx, KurdVpnService::class.java)
            .setAction(KurdVpnService.ACTION_STOP))
    } catch (_: Exception) {
        // Service was not running; nothing to stop.
    }
}

fun fmtBytes(b: Long): String = when {
    b >= 1_000_000_000 -> String.format(java.util.Locale.US, "%.2f GB", b / 1e9)
    b >= 1_000_000 -> String.format(java.util.Locale.US, "%.1f MB", b / 1e6)
    b >= 1_000 -> String.format(java.util.Locale.US, "%.0f KB", b / 1e3)
    else -> "$b B"
}
fun fmtSpeed(bps: Long): String = fmtBytes(bps) + "/s"
