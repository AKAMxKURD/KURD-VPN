package com.kurd.vpn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import java.util.Locale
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

    override fun onStart() {
        super.onStart()
        try {
            Prefs.setLong("app_last_foreground",
                System.currentTimeMillis())
        } catch (_: Throwable) {}
    }

    override fun onStop() {
        super.onStop()
        // v6.13.44 battery guard: 2 min after leaving the app,
        // leftover engines die (never while VPN connected).
        try {
            Prefs.setLong("app_last_foreground",
                System.currentTimeMillis())
            com.kurd.vpn.core.BatteryGuardReceiver.schedule(this)
        } catch (_: Throwable) {}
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
        "green" -> Color(0xFF2ECC71)
        "yellow" -> Color(0xFFEAB308)
        "custom" -> parseHexColor(customHex, Color(0xFFD91A32))
        else -> Color(0xFFD91A32)
    }

/** Shared design palette measured directly from all 8 reference screenshots. */
internal object KurdColors {
    val BgTop = Color(0xFF170709)
    val BgMid = Color(0xFF0A0607)
    val BgBot = Color(0xFF050405)
    val CardTop = Color(0xFF231618)
    val CardMid = Color(0xFF150F11)
    val CardBot = Color(0xFF0F0B0D)
    val CardDark = Color(0xFF120C0E)
    val Red = Color(0xFFD91A32)
    val RedBright = Color(0xFFFF2E46)
    val RedMid = Color(0xFFB10921)
    val RedDark = Color(0xFF6E0514)
    val RedDeep = Color(0xFF3E050C)
    val BorderHighlight = Color(0x52FFFFFF)
    val BorderRose = Color(0xFF75464D)
    val Green = Color(0xFF22D968)
    val Amber = Color(0xFFFFC107)
    val TextMain = Color(0xFFF6F4F5)
    val TextDim = Color(0xFFACA2A5)
    val DockBgTop = Color(0xFF1E191B)
    val DockBgMid = Color(0xFF120F10)
    val DockBgBot = Color(0xFF160D0F)
    val Divider = Color(0x22FFFFFF)
}

internal fun isLightColor(c: Color): Boolean =
    (0.299f * c.red + 0.587f * c.green + 0.114f * c.blue) > 0.62f

/** Helper to keep English brand text ("KURD VPN") & numbers strictly LTR. */
@Composable
fun KurdBrandText(
    fontSizeSp: Float = 28f,
    accent: Color = MaterialTheme.colorScheme.primary,
    subtle: Boolean = false,
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        if (subtle) {
            Text(
                "KURD VPN",
                fontSize = fontSizeSp.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.9.sp,
                color = lerp(accent, Color(0xFFF2C2C7), 0.50f).copy(alpha = 0.86f),
                maxLines = 1,
                softWrap = false,
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "KURD ",
                    fontSize = fontSizeSp.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 2.4.sp,
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    "VPN",
                    fontSize = fontSizeSp.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 2.4.sp,
                    color = lerp(accent, Color(0xFFFF2F48), 0.35f),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
fun KurdApp() {
    val lang = prefStr("language", "fa")
    L.lang = lang
    val accentId = prefStr("accent", "red")
    val customHex = prefStr("accent_custom", "#E5192E")
    val accent = remember(accentId, customHex) { themeAccent(accentId, customHex) }
    val scheme = remember(accent) {
        darkColorScheme(
            primary = accent,
            onPrimary = if (isLightColor(accent)) Color(0xFF141414) else Color.White,
            background = Color(0xFF070405),
            surface = Color(0xFF150D0F),
            onBackground = KurdColors.TextMain,
            onSurface = KurdColors.TextMain,
        )
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalLayoutDirection provides if (L.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            listOf(
                                lerp(KurdColors.BgTop, accent, 0.10f),
                                KurdColors.BgMid,
                                KurdColors.BgBot,
                            )
                        )
                    )
                ) {
                    // Subtle atmospheric crimson ambient glows matching reference screenshots
                    Canvas(Modifier.fillMaxSize()) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(accent.copy(alpha = 0.15f), accent.copy(alpha = 0.04f), Color.Transparent),
                                center = Offset(size.width * 0.50f, size.height * 0.16f),
                                radius = size.width * 0.85f,
                            ),
                            radius = size.width * 0.85f,
                            center = Offset(size.width * 0.50f, size.height * 0.16f),
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(accent.copy(alpha = 0.09f), Color.Transparent),
                                center = Offset(size.width * 0.85f, size.height * 0.94f),
                                radius = size.width * 0.65f,
                            ),
                            radius = size.width * 0.65f,
                            center = Offset(size.width * 0.85f, size.height * 0.94f),
                        )
                    }
                    var splash by remember { mutableStateOf(true) }
                    LaunchedEffect(Unit) {
                        kotlinx.coroutines.delay(3000)
                        splash = false
                    }
                    if (splash) SplashScreen(accent)
                    else if (!prefBool("welcomed", false)) WelcomeScreen()
                    else MainScaffold(accent)
                    BatteryDialog()
                    CrashDialog()
                    FirefoxCheckDialog()
                }
            }
        }
    }
}

/**
 * Splash v7 (3 seconds exact): detailed shaded crimson bald eagle (pure white
 * feathered head & ruff, layered flight feathers, hooked amber beak, golden talons)
 * swooping down from above, flying along a glowing
 * red progress line with English 0%..100% readout.
 */
@Composable
fun SplashScreen(accent: Color = KurdColors.Red) {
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
    val pct = (t * 100).toInt().coerceIn(0, 100)
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                listOf(Color(0xFF140406), Color(0xFF060304), Color.Black)
            )
        ),
        contentAlignment = Alignment.Center,
    ) {
        // Subtle radial crimson backlight behind the chase scene
        Box(
            Modifier.size(340.dp).background(
                Brush.radialGradient(
                    listOf(accent.copy(alpha = 0.24f), Color.Transparent)
                )
            )
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            KurdBrandText(fontSizeSp = 32f, accent = accent)
            Text(
                "هەر بژی کورد",
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White.copy(alpha = 0.85f),
            )
            Spacer(Modifier.height(10.dp))
            // v6.13.43: his exact eagle image itself travels the red line,
            // simple and clean (no drawn shapes, no rabbit, not oversized).
            val splashCtx = LocalContext.current
            val eagle = remember {
                runCatching {
                    splashCtx.assets.open("loading_eagle.png").use {
                        android.graphics.BitmapFactory.decodeStream(it)
                    }?.asImageBitmap()
                }.getOrNull()
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            BoxWithConstraints(Modifier.fillMaxWidth().height(238.dp)) {
                val trackW = maxWidth
                val eagleSize = 84.dp
                // v6.13.59: eagle centre sits exactly on the line tip
                // (line runs 4%..96% of width, same t), so neither leads.
                val lineTip = trackW * (0.04f + 0.92f * t.coerceIn(0f, 1f))
                val eagleX = lineTip - eagleSize / 2
                val bob = 0f
                // Soft red glow following the eagle
                Box(
                    Modifier
                        .offset(x = eagleX, y = (96 + bob).dp)
                        .size(eagleSize)
                        .background(
                            Brush.radialGradient(
                                listOf(accent.copy(alpha = 0.42f), Color.Transparent)
                            )
                        )
                )
                if (eagle != null) {
                    androidx.compose.foundation.Image(
                        bitmap = eagle,
                        contentDescription = "KURD VPN",
                        modifier = Modifier
                            .offset(x = eagleX, y = (92 + bob).dp)
                            .size(eagleSize),
                    )
                }
                // Red progress line under the eagle, start to end
                Canvas(Modifier.fillMaxWidth().height(238.dp)) {
                    val w = size.width
                    val lineY = size.height * 0.90f
                    val startX = w * 0.04f
                    val endX = w * 0.96f
                    val rx = startX + (endX - startX) * t.coerceIn(0f, 1f)
                    drawLine(
                        color = Color.White.copy(alpha = 0.14f),
                        start = Offset(startX, lineY),
                        end = Offset(endX, lineY),
                        strokeWidth = 9f,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = accent.copy(alpha = 0.32f),
                        start = Offset(startX, lineY),
                        end = Offset(rx, lineY),
                        strokeWidth = 20f,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        brush = Brush.horizontalGradient(
                            listOf(KurdColors.RedDark, accent, KurdColors.RedBright),
                            startX = startX,
                            endX = maxOf(startX + 1f, rx),
                        ),
                        start = Offset(startX, lineY),
                        end = Offset(rx, lineY),
                        strokeWidth = 9f,
                        cap = StrokeCap.Round,
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Color.White, accent, Color.Transparent),
                            center = Offset(rx, lineY),
                            radius = 20f,
                        ),
                        radius = 20f,
                        center = Offset(rx, lineY),
                    )
                }
            }
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    "$pct%",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = lerp(accent, Color.White, 0.25f),
                )
            }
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
        containerColor = Color(0xFF1A1012),
        title = {
            Text(tr("باتری نامحدود", "Unrestricted battery", "پاتری بێ سنوور"))
        },
        text = {
            Text(
                tr(
                    "1. برای اینکه گوشی وسط کار VPN را قطع نکند، باتری برنامه را روی «بدون محدودیت» بگذار.",
                    "1. Set the app battery to Unrestricted so Android does not stop the VPN.",
                    "1. پاتریی بەرنامەکە بێ سنوور بکە تا پەیوەندی نەبڕێت.",
                )
            )
        },
        confirmButton = {
            TextButton(onClick = {
                Prefs.setBool("battery_ask_pending", false); show = false
                try {
                    ctx.startActivity(
                        Intent(
                            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            android.net.Uri.parse("package:" + ctx.packageName),
                        )
                    )
                } catch (_: Throwable) {
                    try {
                        ctx.startActivity(
                            Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        )
                    } catch (_: Throwable) { }
                }
            }) { Text(tr("نامحدودش کن", "Make unrestricted", "بێ سنووری بکە")) }
        },
        dismissButton = {
            TextButton(onClick = {
                Prefs.setBool("battery_ask_pending", false); show = false
            }) { Text(tr("بعداً", "Later", "دواتر")) }
        },
    )
}

/** v6.13.55: Mozilla check in a SEPARATE process activity.
 *  The in-process WebView killed the whole app on Akam's phone;
 *  now only the check page can die, main app falls back. */
@Composable
fun FirefoxCheckDialog() {
    val req by com.kurd.vpn.core.FirefoxCheck.request
        .collectAsState()
    val r = req ?: return
    val ctx = LocalContext.current
    LaunchedEffect(r.id) {
        try {
            ctx.startActivity(
                android.content.Intent(ctx,
                    FirefoxCheckActivity::class.java)
                    .putExtra("reqId", r.id)
                    .putExtra("port", r.entryPort)
                    .putExtra("url", r.url))
        } catch (e: Throwable) {
            com.kurd.vpn.core.LogStore.net(
                "فایرفاکس: باز شدن صفحهٔ بررسی نشد: " +
                    (e.message ?: e.javaClass.simpleName))
            com.kurd.vpn.core.FirefoxCheck.complete(false)
        }
    }
    AlertDialog(
        onDismissRequest = { /* captcha page stays */ },
        title = { Text(tr("بررسی موزیلا", "Mozilla check",
            "پشکنینی مۆزیلا")) },
        text = { Text(tr(
            "1. صفحهٔ بررسی موزیلا باز شد؛ کپچا را رد کن.\n" +
                "2. تمام شد «تمام شد» را بزن تا ورود ادامه پیدا کند.\n" +
                "3. اگر صفحه بسته شد، برنامه خروجی بعدی را امتحان می‌کند.",
            "Mozilla check page opened; type nothing. It finishes by itself.",
            "پەڕەی پشکنین کرایەوە؛ هیچ مەنووسە.")) },
        confirmButton = {
            TextButton(onClick = {
                com.kurd.vpn.core.FirefoxCheck.complete(false)
            }) { Text(tr("رد کن", "Skip", "بپەڕە")) }
        },
    )
}

@Composable
fun CrashDialog() {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var crash by remember { mutableStateOf(CrashStore.read(ctx)) }
    if (crash.isBlank()) return
    AlertDialog(
        onDismissRequest = { crash = "" },
        containerColor = Color(0xFF1A1012),
        title = {
            Text(tr("برنامه دفعه قبل بسته شد", "The app crashed last time", "بەرنامەکە جاری پێشوو داخرا"))
        },
        text = {
            Column {
                Text(
                    tr(
                        "1. متن دقیق خطا اینجاست؛ «کپی» را بزن تا علت واقعی بررسی شود.",
                        "1. Exact error below. Tap Copy to review the real cause.",
                        "1. هەڵە ڕاستەکە لێرەیە. کۆپی دابگرە.",
                    )
                )
                Spacer(Modifier.height(8.dp))
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        crash,
                        fontSize = 11.sp,
                        modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                try { clipboard.setText(AnnotatedString(crash.take(90_000))) } catch (_: Throwable) {}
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

private val CardShape = RoundedCornerShape(22.dp)

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    horizontalPaddingDp: Dp = 14.dp,
    verticalPaddingDp: Dp = 13.dp,
    selected: Boolean = false,
    content: @Composable () -> Unit,
) {
    val rim = MaterialTheme.colorScheme.primary
    Box(
        modifier
            .shadow(
                if (selected) 18.dp else 14.dp,
                CardShape,
                clip = false,
                ambientColor = Color.Black,
                spotColor = rim.copy(alpha = if (selected) 0.45f else 0.22f),
            )
            .clip(CardShape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        if (selected) lerp(KurdColors.CardTop, rim, 0.20f) else KurdColors.CardTop,
                        KurdColors.CardMid,
                        KurdColors.CardBot,
                    )
                )
            )
            .background(
                Brush.verticalGradient(
                    0.0f to Color.White.copy(alpha = 0.11f),
                    0.28f to Color.White.copy(alpha = 0.02f),
                    1.0f to Color.Transparent,
                )
            )
            .border(
                if (selected) 1.25.dp else 1.dp,
                Brush.verticalGradient(
                    listOf(
                        if (selected) Color.White.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.28f),
                        lerp(rim, KurdColors.BorderRose, 0.35f).copy(alpha = if (selected) 0.72f else 0.44f),
                        Color.White.copy(alpha = 0.08f),
                    )
                ),
                CardShape,
            )
            .padding(horizontal = horizontalPaddingDp, vertical = verticalPaddingDp)
    ) { content() }
}

/** Raised glowing 3D crimson primary button matching Screenshots 2, 5, 6, 7. */
@Composable
fun KurdRedButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    heightDp: Dp = 52.dp,
    cornerDp: Dp = 16.dp,
    accent: Color = MaterialTheme.colorScheme.primary,
    leadingIcon: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(cornerDp)
    val topTone = lerp(accent, Color(0xFFFF4D62), 0.30f)
    val midTone = lerp(accent, Color.Black, 0.12f)
    val botTone = lerp(accent, Color.Black, 0.44f)
    val textColor = if (isLightColor(accent) && enabled) Color(0xFF141414) else Color.White
    Box(
        modifier
            .fillMaxWidth()
            .height(heightDp)
            .shadow(
                if (enabled) 18.dp else 4.dp,
                shape,
                clip = false,
                spotColor = accent.copy(alpha = if (enabled) 0.78f else 0.15f),
            )
            .clip(shape)
            .background(
                if (enabled) {
                    Brush.verticalGradient(listOf(topTone, midTone, botTone))
                } else {
                    Brush.verticalGradient(listOf(Color(0xFF3A3436), Color(0xFF231E20)))
                }
            )
            .background(
                Brush.verticalGradient(
                    0.0f to Color.White.copy(alpha = if (enabled) 0.24f else 0.05f),
                    0.40f to Color.Transparent,
                    1.0f to Color.Black.copy(alpha = 0.18f),
                )
            )
            .border(
                1.dp,
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (enabled) 0.50f else 0.14f),
                        accent.copy(alpha = if (enabled) 0.75f else 0.18f),
                        Color.Black.copy(alpha = 0.22f),
                    )
                ),
                shape,
            )
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (leadingIcon != null) leadingIcon()
            Text(
                text,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Raised dark 3D smoked-glass secondary button matching Screenshot 3 bottom buttons. */
@Composable
fun KurdDarkButton(
    text: String,
    modifier: Modifier = Modifier,
    heightDp: Dp = 50.dp,
    cornerDp: Dp = 18.dp,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(cornerDp)
    Box(
        modifier
            .height(heightDp)
            .shadow(10.dp, shape, clip = false, ambientColor = Color.Black)
            .clip(shape)
            .background(
                Brush.verticalGradient(listOf(Color(0xFF261A1D), Color(0xFF150F11), Color(0xFF100B0C)))
            )
            .background(
                Brush.verticalGradient(
                    0.0f to Color.White.copy(alpha = 0.10f),
                    0.42f to Color.Transparent,
                    1.0f to Color.Transparent,
                )
            )
            .border(
                1.dp,
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.26f),
                        KurdColors.BorderRose.copy(alpha = 0.32f),
                        Color.White.copy(alpha = 0.08f),
                    )
                ),
                shape,
            )
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            maxLines = 1,
        )
    }
}

/** Circular glass back button matching Screenshots 3, 4, 5, 6 (RTL right chevron). */
@Composable
fun KurdBackButton(onClick: () -> Unit, sizeDp: Dp = 38.dp) {
    Box(
        Modifier
            .size(sizeDp)
            .shadow(8.dp, CircleShape, clip = false, spotColor = KurdColors.Red.copy(alpha = 0.28f))
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(Color(0xFF2A191D), Color(0xFF140D0F))))
            .border(
                1.dp,
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.32f),
                        KurdColors.BorderRose.copy(alpha = 0.55f),
                        Color.White.copy(alpha = 0.10f),
                    )
                ),
                CircleShape,
            )
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        if (L.rtl) KurdIconChevronRight(Color.White, 16.dp)
        else KurdIconChevronLeft(Color.White, 16.dp)
    }
}

/** Glossy 3D ruby-red rounded-square icon badge matching Screenshots 1, 3, 4, 7. */
@Composable
fun KurdRedIconBox(
    sizeDp: Dp = 48.dp,
    accent: Color = MaterialTheme.colorScheme.primary,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(sizeDp * 0.28f)
    Box(
        Modifier
            .size(sizeDp)
            .shadow(12.dp, shape, clip = false, spotColor = accent.copy(alpha = 0.78f))
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        lerp(accent, Color(0xFFFF4F64), 0.34f),
                        lerp(accent, Color.Black, 0.08f),
                        lerp(accent, Color.Black, 0.45f),
                    )
                )
            )
            .background(
                Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.24f), Color.Transparent),
                    center = Offset(sizeDp.value * 1.1f, sizeDp.value * 0.35f),
                    radius = sizeDp.value * 1.8f,
                )
            )
            .border(
                1.1.dp,
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.58f),
                        accent.copy(alpha = 0.65f),
                        Color.White.copy(alpha = 0.10f),
                    )
                ),
                shape,
            ),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** Dark ruby glass rounded-square icon badge matching Screenshots 0, 2, 4, 6, 7. */
@Composable
fun KurdSmallIconBadge(
    sizeDp: Dp = 34.dp,
    accent: Color = MaterialTheme.colorScheme.primary,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(sizeDp * 0.28f)
    Box(
        Modifier
            .size(sizeDp)
            .shadow(6.dp, shape, clip = false, spotColor = accent.copy(alpha = 0.40f))
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(lerp(accent, Color(0xFF28080D), 0.74f), Color(0xFF140709))
                )
            )
            .border(
                1.dp,
                Brush.verticalGradient(
                    listOf(
                        lerp(accent, Color.White, 0.25f).copy(alpha = 0.65f),
                        accent.copy(alpha = 0.42f),
                        accent.copy(alpha = 0.16f),
                    )
                ),
                shape,
            ),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * Standard page top bar matching Screenshots 1–7:
 * - Root tabs (showBack=false): bold white title on right, subtle KURD VPN on left.
 * - Sub-pages (showBack=true): circular '>' back button next to title on right, KURD VPN on left.
 */
@Composable
fun KurdPageHeader(
    title: String,
    subtitle: String = "",
    accent: Color = MaterialTheme.colorScheme.primary,
    onBack: (() -> Unit)? = null,
    showBack: Boolean = onBack != null,
) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(top = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBack && onBack != null) {
            KurdBackButton(onBack, 46.dp)
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = if (showBack) 22.sp else 25.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    color = KurdColors.TextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        KurdBrandText(fontSizeSp = 12.5f, accent = accent, subtle = true)
    }
}

/** Glowing 3D toggle switch matching Screenshots 3 & 7 (white knob right when ON). */
@Composable
fun KurdSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    val thumbOffset by animateFloatAsState(
        if (checked) 1f else 0f,
        tween(200),
        label = "swThumb",
    )
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier
                .width(56.dp)
                .height(32.dp)
                .shadow(
                    if (checked) 12.dp else 3.dp,
                    CircleShape,
                    clip = false,
                    spotColor = if (checked) accent.copy(alpha = 0.78f) else Color.Black,
                )
                .clip(CircleShape)
                .background(
                    if (checked) {
                        Brush.horizontalGradient(
                            listOf(
                                lerp(accent, Color.Black, 0.42f),
                                lerp(accent, Color.Black, 0.08f),
                                lerp(accent, Color(0xFFFF4D62), 0.30f),
                            )
                        )
                    } else {
                        Brush.horizontalGradient(listOf(Color(0xFF211A1C), Color(0xFF2E2528)))
                    }
                )
                .border(
                    1.dp,
                    if (checked) Color(0xFFFF8896).copy(alpha = 0.58f) else Color.White.copy(alpha = 0.18f),
                    CircleShape,
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onCheckedChange(!checked) }
                .padding(3.dp),
        ) {
            Box(
                Modifier
                    .size(26.dp)
                    .graphicsLayer { translationX = thumbOffset * 24.dp.toPx() }
                    .shadow(5.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Color.White)
            )
        }
    }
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
                    bitmap = logo,
                    contentDescription = "KURD VPN",
                    modifier = Modifier.size(110.dp).clip(RoundedCornerShape(26.dp)),
                )
            } else {
                KurdRedIconBox(88.dp) {
                    Text("K", fontSize = 44.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
            Spacer(Modifier.height(10.dp))
            KurdBrandText(fontSizeSp = 28f)
            Text(L("welcome"), fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(
                L("welcome_sub"),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.72f),
            )
            Spacer(Modifier.height(6.dp))
            Text(L("methods_list"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
        items(
            Methods.all.filter {
                it.id != "store" && it.id != "tools" && it.id != "aethon_config"
            },
            key = { it.id },
        ) { m ->
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MethodGlyph(m, 42)
                    Spacer(Modifier.size(12.dp))
                    Text(
                        if (L.lang == "en") m.en else m.fa,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        item(key = "foot") {
            KurdRedButton(L("start")) { Prefs.setBool("welcomed", true) }
            Spacer(Modifier.height(12.dp))
            Text(
                "هەر بژی کورد",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(36.dp))
        }
    }
}

/** Unique logo per protocol id. */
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
    "telegram" to ("✈" to 0xFF229ED9), "brook" to ("Br" to 0xFF1DE9B6),
    "trusttunnel" to ("TT" to 0xFF673AB7),
    "tor_snowflake" to ("❄" to 0xFF4FC3F7),
    "tor_webtunnel" to ("WT" to 0xFF26A69A),
    "tor_dnstt" to ("DNS" to 0xFF8E24AA),
    "tor_obfs4" to ("OB" to 0xFF5E35B1),
    "tor_meek" to ("MK" to 0xFF00897B),
    "tor_conjure" to ("CJ" to 0xFFAB47BC),
    "opera" to ("O" to 0xFFE5192E), "veepn" to ("Ve" to 0xFFE5192E),
)

@Composable
fun MethodGlyph(m: MethodDef, sizeDp: Int) {
    val (glyph, _) = MethodLogos[m.id] ?: (m.glyph to m.color)
    val base = MaterialTheme.colorScheme.primary
    val fg = if (isLightColor(base)) Color(0xFF141414) else Color.White
    val shape = RoundedCornerShape((sizeDp * 0.28f).dp)
    Box(
        Modifier
            .size(sizeDp.dp)
            .shadow(12.dp, shape, clip = false, spotColor = base.copy(alpha = 0.80f))
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        lerp(base, Color(0xFFFF5066), 0.34f),
                        lerp(base, Color.Black, 0.08f),
                        lerp(base, Color.Black, 0.44f),
                    )
                )
            )
            .background(
                Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.24f), Color.Transparent),
                    center = Offset(sizeDp.toFloat() * 1.15f, sizeDp.toFloat() * 0.45f),
                    radius = sizeDp.toFloat() * 1.85f,
                )
            )
            .border(
                1.1.dp,
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.62f),
                        base.copy(alpha = 0.58f),
                        Color.White.copy(alpha = 0.12f),
                    )
                ),
                shape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        when (m.id) {
            "quick" -> KurdIconBolt(fg, (sizeDp * 0.54f).dp)
            "opera" -> Canvas(Modifier.size((sizeDp * 0.58f).dp)) {
                val w = size.width; val h = size.height
                drawOval(
                    color = fg.copy(alpha = 0.55f),
                    topLeft = Offset(w * 0.14f, h * 0.06f),
                    size = Size(w * 0.72f, h * 0.88f),
                    style = Stroke(width = w * 0.15f),
                )
                drawOval(
                    color = fg,
                    topLeft = Offset(w * 0.07f, h * 0.04f),
                    size = Size(w * 0.86f, h * 0.92f),
                    style = Stroke(width = w * 0.13f),
                )
                drawOval(
                    color = fg,
                    topLeft = Offset(w * 0.28f, h * 0.14f),
                    size = Size(w * 0.44f, h * 0.72f),
                    style = Stroke(width = w * 0.07f),
                )
            }
            "tor" -> Canvas(Modifier.size((sizeDp * 0.56f).dp)) {
                val c = Offset(size.width / 2f, size.height / 2f)
                drawCircle(fg, size.minDimension * 0.44f, c, style = Stroke(width = size.minDimension * 0.095f))
                drawCircle(fg, size.minDimension * 0.27f, c, style = Stroke(width = size.minDimension * 0.095f))
                drawCircle(fg, size.minDimension * 0.11f, c)
            }
            "psiphon" -> Canvas(Modifier.size((sizeDp * 0.48f).dp)) {
                val sw = size.minDimension * 0.155f
                drawLine(fg, Offset(size.width * 0.16f, size.height * 0.84f), Offset(size.width * 0.84f, size.height * 0.16f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(fg, Offset(size.width * 0.36f, size.height * 0.16f), Offset(size.width * 0.84f, size.height * 0.16f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(fg, Offset(size.width * 0.84f, size.height * 0.16f), Offset(size.width * 0.84f, size.height * 0.64f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            "masque" -> Canvas(Modifier.size((sizeDp * 0.62f).dp)) {
                val w = size.width; val h = size.height
                val p = Path().apply {
                    moveTo(w * 0.06f, h * 0.48f)
                    cubicTo(w * 0.10f, h * 0.20f, w * 0.40f, h * 0.22f, w * 0.50f, h * 0.42f)
                    cubicTo(w * 0.60f, h * 0.22f, w * 0.90f, h * 0.20f, w * 0.94f, h * 0.48f)
                    cubicTo(w * 0.92f, h * 0.80f, w * 0.62f, h * 0.80f, w * 0.50f, h * 0.60f)
                    cubicTo(w * 0.38f, h * 0.80f, w * 0.08f, h * 0.80f, w * 0.06f, h * 0.48f)
                    close()
                }
                drawPath(p, fg, style = Stroke(width = h * 0.11f, join = StrokeJoin.Round))
                drawOval(fg, topLeft = Offset(w * 0.19f, h * 0.42f), size = Size(w * 0.22f, h * 0.18f), style = Stroke(width = h * 0.085f))
                drawOval(fg, topLeft = Offset(w * 0.59f, h * 0.42f), size = Size(w * 0.22f, h * 0.18f), style = Stroke(width = h * 0.085f))
            }
            "veepn" -> Canvas(Modifier.size((sizeDp * 0.54f).dp)) {
                val w = size.width; val h = size.height
                val p = Path().apply {
                    moveTo(w * 0.10f, h * 0.16f)
                    lineTo(w * 0.49f, h * 0.88f)
                    lineTo(w * 0.88f, h * 0.16f)
                    lineTo(w * 0.70f, h * 0.16f)
                    lineTo(w * 0.50f, h * 0.56f)
                    lineTo(w * 0.32f, h * 0.16f)
                    close()
                }
                drawPath(p, fg)
                drawArc(
                    color = fg,
                    startAngle = 200f,
                    sweepAngle = 70f,
                    useCenter = false,
                    topLeft = Offset(w * 0.46f, h * 0.10f),
                    size = Size(w * 0.46f, h * 0.36f),
                    style = Stroke(width = w * 0.09f, cap = StrokeCap.Round),
                )
            }
            else -> Text(
                glyph,
                color = fg,
                fontWeight = FontWeight.Bold,
                fontSize = (sizeDp * if (glyph.length > 2) 0.28f else if (glyph.length > 1) 0.34f else 0.43f).sp,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
fun MainScaffold(accent: Color) {
    RegisterVpnStarter()
    val start = useVpnStarter()
    var tab by rememberSaveable { mutableStateOf("home") }
    var subPage by rememberSaveable { mutableStateOf("") }
    var detailId by rememberSaveable { mutableStateOf("") }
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
    BackHandler(enabled = detailId.isNotEmpty() || subPage.isNotEmpty() || tab != "home") {
        backOne()
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Box(Modifier.weight(1f)) {
            when {
                detailId.isNotEmpty() -> MethodDetailScreen(
                    if (detailId == "aethon_config") AethonReadyDef else Methods.byId(detailId),
                    accent,
                    back = { detailId = "" },
                    openSub = { subPage = it; detailId = "" },
                    goHome = { detailId = ""; tab = "home" },
                    onOpenMethod = { detailId = it },
                )
                subPage == "history" -> ProtocolHistoryScreen(
                    accent = accent,
                    back = { subPage = "" },
                    openDetail = { subPage = ""; detailId = it },
                    openLog = { subPage = "log:$it" },
                )
                subPage == "signal" -> SignalFinderScreen(
                    accent = accent,
                    back = { subPage = "" },
                )
                subPage == "emergency" -> EmergencyScreen(
                    accent = accent,
                    back = { subPage = "" },
                )
                subPage == "iphunt" -> IpHuntScreen(
                    accent = accent,
                    back = { subPage = "" },
                )
                subPage == "why" -> WhyCantConnectScreen(
                    accent = accent,
                    back = { subPage = "" },
                    goHome = { subPage = ""; tab = "home" },
                    openDetail = { subPage = ""; detailId = it },
                )
                subPage == "logs" -> ProtocolLogsScreen(
                    back = { subPage = "" },
                    openLog = { subPage = "log:$it" },
                )
                subPage == "log" -> LogScreen(back = { subPage = "" })
                subPage.startsWith("log:") -> LogScreen(
                    back = { subPage = "logs" },
                    methodId = subPage.removePrefix("log:"),
                )
                subPage == "split" -> SplitScreen { subPage = "" }
                subPage == "aether" || subPage == "aether_configs" -> AetherConfigBuilderScreen(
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
                    canBack = false,
                )
                tab == "protocols" -> ProtocolsScreen(
                    accent,
                    goHome = { goTab("home") },
                    openSub = { subPage = it },
                    back = { backOne() },
                )
                tab == "speed" -> SpeedSectionScreen(
                    accent,
                    goHome = { goTab("home") },
                    back = { backOne() },
                    openSub = { subPage = it },
                )
                else -> SettingsScreen(
                    accent,
                    openSub = { subPage = it },
                    back = { backOne() },
                )
            }
        }
        // Floating 3D smoked-glass bottom dock matching all 8 screenshots (RTL: خانه، پروتکل‌ها، تست نت، تنظیمات)
        val activeDock = when {
            detailId.isNotEmpty() -> "protocols"
            subPage in listOf("history", "signal", "why", "emergency", "iphunt") -> "speed"
            subPage in listOf("log", "split") || subPage.startsWith("log:") -> "settings"
            else -> tab
        }
        if (detailId != "revive") CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(66.dp)
                        .shadow(
                            24.dp,
                            RoundedCornerShape(30.dp),
                            clip = false,
                            ambientColor = Color.Black,
                            spotColor = accent.copy(alpha = 0.28f),
                        )
                        .clip(RoundedCornerShape(30.dp))
                        .background(
                            Brush.verticalGradient(
                                listOf(KurdColors.DockBgTop, KurdColors.DockBgMid, KurdColors.DockBgBot)
                            )
                        )
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color.White.copy(alpha = 0.12f),
                                0.26f to Color.Transparent,
                                1.0f to accent.copy(alpha = 0.06f),
                            )
                        )
                        .border(
                            1.1.dp,
                            Brush.verticalGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.30f),
                                    KurdColors.BorderRose.copy(alpha = 0.42f),
                                    accent.copy(alpha = 0.36f),
                                )
                            ),
                            RoundedCornerShape(30.dp),
                        )
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DockItem(
                        label = L("home"),
                        selected = activeDock == "home",
                        accent = accent,
                        modifier = Modifier.weight(1f),
                        icon = { c -> KurdIconHouse(c, 22.dp) },
                    ) { goTab("home") }
                    DockItem(
                        label = tr("پروتکل‌ها", "Protocols", "پرۆتۆکۆڵەکان"),
                        selected = activeDock == "protocols",
                        accent = accent,
                        modifier = Modifier.weight(1f),
                        icon = { c -> KurdIconLayers(c, 22.dp) },
                    ) { goTab("protocols") }
                    DockItem(
                        label = tr("تست نت", "Net test", "تاقیکردنەوەی نێت"),
                        selected = activeDock == "speed",
                        accent = accent,
                        modifier = Modifier.weight(1f),
                        icon = { c -> KurdIconGauge(c, 22.dp) },
                    ) { goTab("speed") }
                    DockItem(
                        label = L("settings"),
                        selected = activeDock == "settings",
                        accent = accent,
                        modifier = Modifier.weight(1f),
                        icon = { c -> KurdIconSliders(c, 22.dp) },
                    ) { goTab("settings") }
                }
            }
        }
    }
}

@Composable
fun DockItem(
    label: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
) {
    val activeColor = lerp(accent, Color(0xFFFF4F60), 0.38f)
    val tint by animateColorAsState(
        if (selected) activeColor else Color(0xFFCFC8CA),
        tween(200),
        label = "dockTint",
    )
    Box(
        modifier
            .fillMaxHeight()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            // Soft bottom-rising radial crimson glow (NO boxed pill behind tab, matching all 8 screenshots)
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.42f), accent.copy(alpha = 0.14f), Color.Transparent),
                        center = Offset(size.width / 2f, size.height * 0.92f),
                        radius = size.width * 0.72f,
                    ),
                    radius = size.width * 0.72f,
                    center = Offset(size.width / 2f, size.height * 0.92f),
                )
            }
            // Crisp thin glowing bottom accent line right inside dock bottom rim
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .width(30.dp)
                    .height(2.5.dp)
                    .clip(CircleShape)
                    .background(activeColor)
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            icon(tint)
            Text(
                label,
                fontSize = 11.sp,
                maxLines = 1,
                softWrap = false,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = tint,
            )
        }
    }
}

/**
 * Single-screen, non-scrolling Home matching Photo 1:
 * KURD VPN (LTR) + هەر بژی کورد, balanced 3D K button, status pill,
 * compact unified glass status card (protocol, country, ping, IP, download,
 * upload, duration, quality + settings trigger), and large Iran->destination
 * route map card. Special panels for free/v2kurd/telegram stay untouched.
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
    val def = Methods.byId(if (rawId == "store" || rawId == "tools") "masque" else rawId)
    val country = prefStr("country", "")
    val isThis = active == def.id
    val busy = isThis && state in listOf(ConnState.CONNECTED, ConnState.PROXY, ConnState.CONNECTING)
    val openOnly = def.kind == Kind.INFO || (def.kind == Kind.TOOL && def.id != "clean_ip")

    fun toggle() {
        when {
            busy -> stopVpn(ctx)
            openOnly -> openDetail(def.id)
            else -> start(def.id, country)
        }
    }

    // Preserve dedicated full panels for free / v2kurd / telegram unchanged.
    when (def.id) {
        "free", "v2kurd", "telegram" -> {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    when (def.id) {
                        "free" -> FreeConfigsScreen(back = goProtocols)
                        "v2kurd" -> V2KurdScreen(back = goProtocols, goHome = {})
                        else -> TelegramProxyScreen(back = goProtocols)
                    }
                }
            }
            return
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val h = maxHeight
        val orbSize = (h * 0.168f).coerceIn(112.dp, 140.dp)
        val mapHeight = (h * 0.175f).coerceIn(116.dp, 132.dp)
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = if (h < 680.dp) 4.dp else 7.dp, bottom = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // 1. Header: KURD VPN (LTR) + هەر بژی کورد
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                if (canBack) {
                    Box(Modifier.align(Alignment.CenterStart)) {
                        KurdBackButton(back, 34.dp)
                    }
                }
                Box(Modifier.align(Alignment.CenterEnd)) {
                    SectionHelpChip("home")
                }
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    KurdBrandText(fontSizeSp = if (h < 680.dp) 25f else 28f, accent = accent)
                    Text(
                        "هەر بژی کورد",
                        fontSize = if (h < 680.dp) 13.5.sp else 15.5.sp,
                        color = Color(0xFFDCD6D8),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            // 2. K Orb over a faint route map (no bottom map card)
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                RouteMapCard(accent = accent,
                    mapHeight = orbSize + 44.dp, faint = true)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Orb(
                    accent = if (isThis &&
                        (state == ConnState.CONNECTED ||
                            state == ConnState.PROXY))
                        Color(0xFF2ECC71) else accent,
                    state = if (isThis) state else ConnState.IDLE,
                    label = when {
                        busy && state != ConnState.CONNECTING -> L("disconnect")
                        busy -> L("connecting")
                        openOnly -> tr("باز کردن", "Open", "کردنەوە")
                        else -> L("connect")
                    },
                    sizeDp = orbSize,
                ) { toggle() }
                CompactConnectTimer()
                val healthStage by VpnState.healthStage.collectAsState()
                if (healthStage.isNotBlank() && healthStage != "قطع") {
                    Text(
                        tr("مرحلهٔ سلامت تونل: ", "Tunnel health: ",
                            "قۆناغی تونێل: ") + healthStage,
                        fontSize = 11.sp,
                        color = KurdColors.TextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            }
            // 3. Two swipe pages (Instagram-style carousel):
            // page 1 = current stats, page 2 = live connect stages.
            // Smooth finger-following swipe: both pages sit side
            // by side, the row tracks the finger 1:1, then springs
            // to the nearest page. Dots grow/shrink with progress.
            val pagerScope = androidx.compose.runtime.rememberCoroutineScope()
            var homePage by remember { mutableStateOf(0) }
            // Offset is plain synchronous state: drag events set it
            // directly on the UI thread. (Before, every drag event
            // launched an async snapTo coroutine; a queued snap could
            // run after drag-end and cancel the settle spring, leaving
            // the pager stuck half-way with both panels cut off.)
            var pagerOffsetPx by remember { mutableStateOf(0f) }
            var pagerWidthPx by remember { mutableStateOf(0f) }
            var pagerSettleJob by remember {
                mutableStateOf<kotlinx.coroutines.Job?>(null) }
            var pagerGen by remember { mutableStateOf(0) }
            val pagerProgress by remember {
                derivedStateOf {
                    if (pagerWidthPx > 0f) {
                        val pos = -pagerOffsetPx / pagerWidthPx - 1f
                        ((pos % 2f) + 2f) % 2f
                    } else 0f
                }
            }
            var dragTotal by remember { mutableStateOf(0f) }
            fun settlePager(targetIndex: Int) {
                val w = pagerWidthPx
                if (w <= 0f) return
                val gen = ++pagerGen
                pagerSettleJob?.cancel()
                val anim = Animatable(pagerOffsetPx)
                pagerSettleJob = pagerScope.launch {
                    try {
                        anim.animateTo(-targetIndex * w,
                            spring(dampingRatio = 0.85f,
                                stiffness = 220f)) {
                            if (gen == pagerGen)
                                pagerOffsetPx = value
                        }
                    } finally {
                        // Never rest between pages: if this settle is
                        // still the current one, land exactly on the
                        // normalized middle copy of the target page.
                        if (gen == pagerGen) {
                            val norm = when (targetIndex) {
                                0 -> 2; 3 -> 1; else -> targetIndex
                            }
                            pagerOffsetPx = -norm * w
                        }
                    }
                }
            }
            fun goHomePage(page: Int) {
                homePage = page
                settlePager(page + 1)
            }
            BoxWithConstraints(Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))) {
                val pageWidthPx = with(LocalDensity.current) {
                    maxWidth.toPx() }
                LaunchedEffect(pageWidthPx) {
                    val first = pagerWidthPx == 0f
                    pagerWidthPx = pageWidthPx
                    if (pageWidthPx > 0f && (first ||
                            pagerOffsetPx == 0f)) {
                        // Start on the middle copy of page 1 (stats),
                        // exactly one full page wide, nothing cut.
                        pagerOffsetPx = -(homePage + 1) * pageWidthPx
                    }
                }
                fun goToPage(page: Int) = goHomePage(page)
                val pageWidthDp = maxWidth
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(Modifier.requiredWidth(pageWidthDp * 4)
                        .offset { IntOffset(
                            pagerOffsetPx.roundToInt(), 0) }
                        .pointerInput(pageWidthPx) {
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    dragTotal = 0f
                                    // Finger owns the pager now: stop
                                    // any settle so it cannot fight or
                                    // be cancelled half-way later.
                                    pagerGen++
                                    pagerSettleJob?.cancel()
                                },
                                onDragEnd = {
                                    // Circular: either direction
                                    // flips page1<->page2 forever.
                                    val startIndex = homePage + 1
                                    val targetIndex = when {
                                        dragTotal < -60f ->
                                            startIndex + 1
                                        dragTotal > 60f ->
                                            startIndex - 1
                                        else -> startIndex
                                    }.coerceIn(0, 3)
                                    homePage = (targetIndex + 1) % 2
                                    settlePager(targetIndex)
                                },
                                onDragCancel = { goToPage(homePage) },
                            ) { change, amount ->
                                change.consume()
                                dragTotal += amount
                                pagerOffsetPx = (pagerOffsetPx + amount)
                                    .coerceIn(-pageWidthPx * 3, 0f)
                            }
                        }) {
                        Box(Modifier.requiredWidth(pageWidthDp)) {
                            CompositionLocalProvider(
                                LocalLayoutDirection provides
                                    if (L.rtl) LayoutDirection.Rtl
                                    else LayoutDirection.Ltr) {
                                HomeStagesCard(accent = accent,
                                    defId = def.id)
                            }
                        }
                        Box(Modifier.requiredWidth(pageWidthDp)) {
                            CompositionLocalProvider(
                                LocalLayoutDirection provides
                                    if (L.rtl) LayoutDirection.Rtl
                                    else LayoutDirection.Ltr) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp)
                .shadow(18.dp, RoundedCornerShape(24.dp), clip = false,
                    spotColor = accent.copy(alpha = 0.35f))
                .border(1.dp, Brush.verticalGradient(listOf(
                    accent.copy(alpha = 0.55f),
                    Color.White.copy(alpha = 0.10f),
                    accent.copy(alpha = 0.30f))),
                    RoundedCornerShape(24.dp))) {
                HomeStatusCard(
                    defId = def.id,
                    accent = accent,
                    onOpenSettings = { openDetail(def.id) },
                )
            }

            // Wide row on top (sample server-select shape) =
            // protocol settings button; badges stay below it.
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(18.dp))
                .shadow(10.dp, RoundedCornerShape(18.dp), clip = false,
                    spotColor = accent.copy(alpha = 0.30f))
                .background(Color(0xFF171113))
                .border(1.dp, accent.copy(alpha = 0.40f),
                    RoundedCornerShape(18.dp))
                .clickable { openDetail(def.id) }
                .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    KurdSmallIconBadge(42.dp, accent) {
                        KurdIconGear(lerp(accent,
                            Color(0xFFFF4D62), 0.30f), 23.dp)
                    }
                    Column {
                        Text(tr("تنظیمات پروتکل",
                            "Protocol settings", "ڕێکخستنی پرۆتۆکۆڵ"),
                            fontSize = 11.sp,
                            color = KurdColors.TextDim)
                        Text(methodName(def), fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
                Text("‹", fontSize = 26.sp, color = accent,
                    fontWeight = FontWeight.Bold)
            }
            HomeBadges(accent = accent,
                onLastConnect = { id ->
                    com.kurd.vpn.core.Prefs.setStr(
                        "selected_method", id)
                    com.kurd.vpn.core.Prefs.setStr("method", id)
                    start(id, country)
                })
            }
                            }
                        }
                        Box(Modifier.requiredWidth(pageWidthDp)) {
                            CompositionLocalProvider(
                                LocalLayoutDirection provides
                                    if (L.rtl) LayoutDirection.Rtl
                                    else LayoutDirection.Ltr) {
                                HomeStagesCard(accent = accent,
                                    defId = def.id)
                            }
                        }
                        Box(Modifier.requiredWidth(pageWidthDp)) {
                            CompositionLocalProvider(
                                LocalLayoutDirection provides
                                    if (L.rtl) LayoutDirection.Rtl
                                    else LayoutDirection.Ltr) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp)
                .shadow(18.dp, RoundedCornerShape(24.dp), clip = false,
                    spotColor = accent.copy(alpha = 0.35f))
                .border(1.dp, Brush.verticalGradient(listOf(
                    accent.copy(alpha = 0.55f),
                    Color.White.copy(alpha = 0.10f),
                    accent.copy(alpha = 0.30f))),
                    RoundedCornerShape(24.dp))) {
                HomeStatusCard(
                    defId = def.id,
                    accent = accent,
                    onOpenSettings = { openDetail(def.id) },
                )
            }

            // Wide row on top (sample server-select shape) =
            // protocol settings button; badges stay below it.
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp)
                .clip(RoundedCornerShape(18.dp))
                .shadow(10.dp, RoundedCornerShape(18.dp), clip = false,
                    spotColor = accent.copy(alpha = 0.30f))
                .background(Color(0xFF171113))
                .border(1.dp, accent.copy(alpha = 0.40f),
                    RoundedCornerShape(18.dp))
                .clickable { openDetail(def.id) }
                .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    KurdSmallIconBadge(42.dp, accent) {
                        KurdIconGear(lerp(accent,
                            Color(0xFFFF4D62), 0.30f), 23.dp)
                    }
                    Column {
                        Text(tr("تنظیمات پروتکل",
                            "Protocol settings", "ڕێکخستنی پرۆتۆکۆڵ"),
                            fontSize = 11.sp,
                            color = KurdColors.TextDim)
                        Text(methodName(def), fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
                Text("‹", fontSize = 26.sp, color = accent,
                    fontWeight = FontWeight.Bold)
            }
            HomeBadges(accent = accent,
                onLastConnect = { id ->
                    com.kurd.vpn.core.Prefs.setStr(
                        "selected_method", id)
                    com.kurd.vpn.core.Prefs.setStr("method", id)
                    start(id, country)
                })
            }
                            }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                for (i in 0..1) {
                    val dist = kotlin.math.abs(pagerProgress - i)
                    val closeness = 1f - minOf(dist, 2f - dist)
                    Box(Modifier
                        .size((5f + 3f * closeness).dp)
                        .clip(CircleShape)
                        .background(accent.copy(
                            alpha = 0.30f + 0.70f * closeness))
                        .clickable { goHomePage(i) })
                }
            }
            Spacer(Modifier.height(10.dp))
            if (busy && state == ConnState.CONNECTED) {
                Text(tr("مسیر ترافیک: 📱 گوشی ← 🛡 VPN ← 🌐 اینترنت",
                    "Traffic path: phone ← VPN ← internet",
                    "ڕێڕەوی ترافیک: مۆبایل ← VPN ← ئینتەرنێت"),
                    fontSize = 11.5.sp, color = Color(0xFF2ECC71),
                    fontWeight = FontWeight.SemiBold)
            }
        }
    }
}


/** v6.13.55: ping capsule beside connect (like v2rayNG bottom panel).
 *  Tap = re-ping current protocol/config through tunnel if connected,
 *  else direct line ping. Honest result only. */
@Composable
fun PingCapsule(methodId: String, accent: Color) {
    val state by VpnState.state.collectAsState()
    var text by remember(methodId) {
        mutableStateOf(savedPingMs(methodId)?.takeIf { it > 0 }
            ?.let { "$it ms" } ?: "پینگ")
    }
    var busy by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Box(
        Modifier.clip(CircleShape)
            .background(Brush.verticalGradient(
                listOf(Color(0xFF281F21), Color(0xFF171213))))
            .border(1.dp, accent.copy(alpha = 0.55f), CircleShape)
            .clickable(enabled = !busy) {
                busy = true; text = "…"
                scope.launch {
                    val connected = state == ConnState.CONNECTED ||
                        state == ConnState.PROXY
                    val port = if (connected) Prefs.localPort else 0
                    val samples = mutableListOf<Long>()
                    repeat(3) {
                        val v = try {
                            com.kurd.vpn.core.NetTools
                                .pingThroughSocks(port, timeoutMs = 3_000)
                        } catch (_: Throwable) { -1L }
                        if (v >= 0) samples += v
                    }
                    val med = if (samples.isEmpty()) -1L
                        else samples.sorted()[samples.size / 2]
                    text = if (med >= 0) "$med ms" else "—"
                    if (med > 0 && connected) {
                        Prefs.setLong("test_ping_$methodId", med)
                    }
                    busy = false
                }
            }
            .padding(horizontal = 14.dp, vertical = 5.dp),
    ) {
        Text("⚡ $text", fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold, color = Color.White,
            maxLines = 1)
    }
}

@Composable
private fun StatusPill() {
    val state by VpnState.state.collectAsState()
    val detail by VpnState.detail.collectAsState()
    val (label, dotColor) = when (state) {
        ConnState.CONNECTED -> tr("متصل است", "Connected", "پەیوەستە") to Color(0xFFF3ECEE)
        ConnState.PROXY -> tr("پروکسی محلی فعال", "Local proxy active", "پرۆکسی چالاکە") to KurdColors.Amber
        ConnState.CONNECTING -> L("connecting") to KurdColors.Amber
        ConnState.ERROR -> (detail.ifBlank { L("error") }).take(34) to KurdColors.RedBright
        ConnState.IDLE -> L("not_connected") to Color.White.copy(alpha = 0.42f)
    }
    // Sample style below K: big status text + three dots.
    // Same label text, design only.
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                label,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                color = if (state == ConnState.ERROR)
                    KurdColors.RedBright else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier
                    .size(8.dp)
                    .shadow(6.dp, CircleShape, spotColor = dotColor)
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(26.dp).height(1.dp)
                .background(KurdColors.Red.copy(alpha = 0.55f)))
            Box(Modifier.size(5.dp).clip(CircleShape)
                .background(KurdColors.Red))
            Box(Modifier.size(4.dp).clip(CircleShape)
                .background(Color.White.copy(alpha = 0.35f)))
            Box(Modifier.size(4.dp).clip(CircleShape)
                .background(Color.White.copy(alpha = 0.18f)))
            Box(Modifier.width(26.dp).height(1.dp)
                .background(KurdColors.Red.copy(alpha = 0.55f)))
        }
    }
}

/** Compact one-line timer inside Home so it never breaks single-screen fit. */
@Composable
private fun CompactConnectTimer() {
    val state by VpnState.state.collectAsState()
    val startedAt by VpnState.connectStartedAt.collectAsState()
    val lastSec by VpnState.lastConnectSec.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val connecting = state == ConnState.CONNECTING && startedAt > 0L
    val justConnected = (state == ConnState.CONNECTED || state == ConnState.PROXY) && lastSec > 0L
    if (!connecting && !justConnected) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(connecting, startedAt) {
        while (connecting) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(500)
        }
    }
    val usual = if (active.isNotBlank()) Prefs.long("connect_time_$active", 0L) else 0L
    val text = if (justConnected && !connecting) {
        tr("در ${com.kurd.vpn.core.fmtMinSec(lastSec)} وصل شد ✅", "Connected in ${lastSec}s ✅", "لە $lastSec چرکەدا پەیوەست بوو ✅")
    } else {
        val elapsed = ((now - startedAt) / 1000L).coerceAtLeast(0L)
        if (usual > 0L && elapsed < usual) {
            "${com.kurd.vpn.core.fmtMinSec(elapsed)} · " + tr("حدود ${com.kurd.vpn.core.fmtMinSec(usual - elapsed)} مانده", "~${usual - elapsed}s left", "~${usual - elapsed}s ماوە")
        } else {
            "${com.kurd.vpn.core.fmtMinSec(elapsed)} · " + tr("در حال تلاش…", "Still trying…", "هێشتا هەوڵ دەدات…")
        }
    }
    Text(
        text,
        fontSize = 11.5.sp,
        color = if (justConnected && !connecting) KurdColors.Green else KurdColors.Amber,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Kept public for compatibility if referenced elsewhere. */
@Composable
fun ConnectTimer() {
    CompactConnectTimer()
}

/** Speed test button kept for compatibility. */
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
                if (speed.running) tr("در حال تست سرعت…", "Testing speed…", "خێرایی تاقی دەکرێتەوە…")
                else tr("تست سرعت", "Speed test", "تاقیکردنەوەی خێرایی"),
                fontSize = 15.sp,
                maxLines = 1,
                softWrap = false,
            )
        }
        if (speed.result.isNotBlank()) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(speed.result, fontSize = 13.5.sp, textAlign = TextAlign.Center)
            }
        }
    }
}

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
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (live) flagEmoji(exitCountry) else "🌍", fontSize = 24.sp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            if (live && exitIp.isNotBlank()) exitIp else "—",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Text(
                        if (live) countryFaName(exitCountry) else L("not_connected"),
                        fontSize = 12.5.sp,
                        color = KurdColors.TextDim,
                    )
                }
                StatCell(L("ping"), if (live && ping >= 0) "$ping ms" else "—", ltr = true)
            }
            Spacer(Modifier.height(8.dp))
            val accentLine = MaterialTheme.colorScheme.primary
            Canvas(Modifier.fillMaxWidth().height(50.dp)) {
                val maxV = (history.maxOfOrNull { maxOf(it.first, it.second) } ?: 1L).coerceAtLeast(1L).toFloat()
                fun line(values: List<Long>, color: Color) {
                    if (values.size < 2) return
                    val stepX = size.width / 59f
                    var prevX = 0f
                    var prevY = size.height - (values.first() / maxV) * size.height
                    values.drop(1).forEachIndexed { i, v ->
                        val x = (i + 1) * stepX
                        val y = size.height - (v / maxV) * size.height
                        drawLine(color, Offset(prevX, prevY), Offset(x, y), strokeWidth = 3f)
                        prevX = x; prevY = y
                    }
                }
                line(history.map { it.first }, KurdColors.Green)
                line(history.map { it.second }, accentLine)
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                StatCell("↓ ${L("download")}", if (live) fmtSpeed(speed.first) else "—", ltr = true)
                StatCell("↑ ${L("upload")}", if (live) fmtSpeed(speed.second) else "—", ltr = true)
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                StatCell(tr("مجموع دانلود", "Session down", "کۆی داگرتن"), if (live) fmtBytes(sessionDown) else "—", ltr = true)
                StatCell(tr("مجموع آپلود", "Session up", "کۆی بارکردن"), if (live) fmtBytes(sessionUp) else "—", ltr = true)
            }
        }
    }
}

@Composable
private fun StatCell(label: String, value: String, ltr: Boolean = false) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 11.sp, maxLines = 1, softWrap = false, color = KurdColors.TextDim)
        if (ltr) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(value, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        } else {
            Text(value, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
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
        text,
        fontSize = 13.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        color = when (state) {
            ConnState.CONNECTED -> KurdColors.Green
            ConnState.PROXY -> KurdColors.Amber
            ConnState.ERROR -> KurdColors.RedBright
            else -> KurdColors.TextDim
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
                Text(exitIp, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
            Spacer(Modifier.width(8.dp))
            Text(countryFaName(exitCountry), fontSize = 13.sp, maxLines = 1, softWrap = false, color = KurdColors.TextDim)
        }
    }
}

/**
 * Balanced 3D glossy K orb matching Screenshot 0: soft ambient crimson glow,
 * thin translucent glass outer halo ring, deep glowing ruby sphere with crisp
 * top inner bevel highlight, bold floating white K with subtle drop shadow.
 */
@Composable
fun Orb(
    accent: Color,
    state: ConnState,
    label: String,
    sizeDp: Dp = 210.dp,
    onClick: () -> Unit,
) {
    val ringTint = when (state) {
        ConnState.CONNECTED -> lerp(accent, Color(0xFFE99AA4), 0.35f)
        ConnState.PROXY, ConnState.CONNECTING -> KurdColors.Amber
        ConnState.ERROR -> KurdColors.RedBright
        ConnState.IDLE -> lerp(accent, Color(0xFF9E6E76), 0.45f)
    }
    val pulseState = if (state == ConnState.CONNECTING || state == ConnState.CONNECTED) {
        val transition = rememberInfiniteTransition(label = "orb")
        transition.animateFloat(
            1f,
            if (state == ConnState.CONNECTING) 1.035f else 1.015f,
            infiniteRepeatable(
                tween(if (state == ConnState.CONNECTING) 850 else 1900, easing = LinearEasing),
                RepeatMode.Reverse,
            ),
            label = "pulse",
        )
    } else null
    val outer = sizeDp
    val inner = sizeDp * 0.77f
    val kColor = if (isLightColor(accent)) Color(0xFF1A1A1F) else Color.White

    Box(
        Modifier
            .size(outer)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        // Ambient crimson glow halo behind sphere
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.42f), accent.copy(alpha = 0.14f), Color.Transparent),
                    center = Offset(size.width / 2f, size.height / 2f),
                    radius = size.width * 0.50f,
                ),
                radius = size.width * 0.50f,
                center = Offset(size.width / 2f, size.height / 2f),
            )
        }
        // Thin translucent glass outer ring (Screenshot 0)
        Box(
            Modifier
                .size(outer * 0.94f)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.045f), accent.copy(alpha = 0.05f), Color.Transparent)
                    )
                )
                .border(
                    1.3.dp,
                    Brush.verticalGradient(
                        listOf(ringTint.copy(alpha = 0.60f), accent.copy(alpha = 0.30f), Color.White.copy(alpha = 0.10f))
                    ),
                    CircleShape,
                )
        )
        // Glossy 3D crimson sphere
        Box(
            Modifier
                .size(inner)
                .graphicsLayer {
                    val sc = pulseState?.value ?: 1f
                    scaleX = sc; scaleY = sc
                }
                .shadow(28.dp, CircleShape, clip = false, spotColor = accent.copy(alpha = 0.88f))
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            lerp(accent, Color(0xFFFF3B54), 0.28f),
                            lerp(accent, Color.Black, 0.10f),
                            lerp(accent, Color.Black, 0.48f),
                        ),
                        center = Offset(inner.value * 1.15f, inner.value * 0.65f),
                        radius = inner.value * 2.25f,
                    )
                )
                .border(
                    1.8.dp,
                    Brush.verticalGradient(
                        listOf(
                            lerp(accent, Color.White, 0.45f).copy(alpha = 0.78f),
                            accent.copy(alpha = 0.40f),
                            Color.Black.copy(alpha = 0.45f),
                        )
                    ),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            // Subtle top specular inner glow
            Canvas(Modifier.fillMaxSize()) {
                drawArc(
                    brush = Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.28f), Color.Transparent),
                        startY = 0f,
                        endY = size.height * 0.42f,
                    ),
                    startAngle = 195f,
                    sweepAngle = 150f,
                    useCenter = false,
                    topLeft = Offset(size.width * 0.04f, size.height * 0.03f),
                    size = Size(size.width * 0.92f, size.height * 0.92f),
                    style = Stroke(width = 4f, cap = StrokeCap.Round),
                )
            }
            Text(
                "K",
                fontSize = (inner.value * 0.50f).sp,
                fontWeight = FontWeight.ExtraBold,
                color = kColor,
                style = androidx.compose.ui.text.TextStyle(
                    shadow = androidx.compose.ui.graphics.Shadow(
                        color = Color.Black.copy(alpha = 0.48f),
                        offset = Offset(4f, 9f),
                        blurRadius = 12f,
                    )
                ),
            )
        }
    }
}

/** Own country centers (lon/lat) used for real exit label fallback. */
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

/** Own simplified country outlines (lon/lat) rendered LARGE & clearly on Home route map. */
private val CountryShapes = mapOf(
    "IR" to listOf(
        44.1f to 39.3f, 46.5f to 39.1f, 48.8f to 38.4f, 50.6f to 37.3f, 53.8f to 36.8f,
        55.6f to 37.8f, 59.3f to 37.5f, 61.2f to 35.6f, 60.8f to 33.4f, 61.8f to 31.1f,
        63.2f to 29.2f, 61.8f to 25.4f, 58.6f to 25.7f, 56.4f to 26.8f, 54.0f to 26.5f,
        51.6f to 27.6f, 49.4f to 30.1f, 48.1f to 30.4f, 47.4f to 31.9f, 45.6f to 33.6f,
        45.2f to 35.8f, 44.3f to 37.3f,
    ),
    "FR" to listOf(-4.8f to 48.2f, -1.6f to 49.6f, 2.5f to 51.0f, 5.2f to 50.0f, 8.2f to 48.9f, 7.2f to 46.1f, 7.5f to 43.7f, 4.9f to 43.3f, 3.1f to 42.4f, -1.7f to 43.3f, -2.2f to 46.4f),
    "DE" to listOf(8.5f to 54.9f, 11.2f to 54.3f, 14.3f to 53.9f, 14.9f to 51.1f, 12.6f to 49.5f, 13.7f to 47.9f, 10.2f to 47.3f, 7.6f to 47.6f, 6.1f to 50.0f, 6.9f to 52.3f, 7.1f to 53.6f),
    "NL" to listOf(3.4f to 51.4f, 4.8f to 52.8f, 6.4f to 53.4f, 7.2f to 53.2f, 6.9f to 51.9f, 5.8f to 50.8f, 4.3f to 51.3f),
    "GB" to listOf(-5.6f to 50.1f, -3.4f to 51.5f, -4.4f to 53.3f, -3.2f to 54.9f, -5.8f to 57.6f, -3.1f to 58.6f, -1.8f to 57.3f, -0.3f to 54.2f, 1.7f to 52.6f, 1.3f to 51.1f, -1.6f to 50.7f),
    "US" to listOf(
        -124.7f to 48.4f, -117.0f to 49.0f, -104.0f to 49.0f, -95.0f to 49.2f, -84.0f to 46.5f,
        -75.0f to 45.0f, -67.0f to 44.8f, -70.1f to 41.8f, -75.5f to 37.8f, -78.5f to 34.0f,
        -80.2f to 25.3f, -82.0f to 26.2f, -84.5f to 30.0f, -89.2f to 29.1f, -94.0f to 29.6f,
        -97.2f to 26.0f, -101.2f to 29.5f, -106.5f to 31.8f, -111.0f to 31.3f, -117.1f to 32.5f,
        -120.6f to 34.6f, -122.4f to 37.8f, -124.5f to 42.0f,
    ),
    "CA" to listOf(-140.9f to 69.5f, -120f to 69.0f, -95f to 68.5f, -80f to 64.0f, -64f to 59.5f, -56f to 52.0f, -60f to 46.0f, -71f to 45.0f, -83f to 42.0f, -95f to 49.0f, -123f to 49.0f, -133f to 55.5f, -140.9f to 60.5f),
    "TR" to listOf(26.1f to 40.6f, 29.0f to 41.2f, 35.2f to 42.0f, 41.6f to 41.5f, 44.7f to 39.7f, 44.2f to 37.1f, 36.1f to 36.2f, 32.8f to 36.1f, 29.0f to 36.6f, 26.4f to 38.4f),
    "AE" to listOf(51.6f to 24.4f, 54.4f to 24.5f, 56.3f to 25.9f, 56.2f to 24.2f, 54.8f to 22.8f, 51.8f to 22.9f),
    "JP" to listOf(130.0f to 31.2f, 132.4f to 33.8f, 135.8f to 34.0f, 139.8f to 35.2f, 141.9f to 39.5f, 144.8f to 43.8f, 141.6f to 45.2f, 139.9f to 41.5f, 137.0f to 37.0f, 133.0f to 35.2f, 129.6f to 33.2f),
    "SG" to listOf(103.6f to 1.25f, 103.8f to 1.46f, 104.05f to 1.38f, 103.9f to 1.24f),
    "AU" to listOf(114f to -22f, 115f to -34f, 124f to -34f, 131f to -31.8f, 139f to -36.5f, 147f to -38.5f, 152.5f to -31f, 153f to -26f, 146f to -19f, 142f to -11f, 136f to -13f, 128f to -14f, 122f to -18f),
    "CH" to listOf(6.0f to 46.2f, 7.6f to 47.6f, 9.6f to 47.5f, 10.4f to 46.6f, 8.9f to 45.9f, 6.8f to 46.0f),
    "SE" to listOf(12.2f to 56.0f, 16.5f to 56.3f, 18.8f to 59.3f, 21.5f to 63.8f, 24.0f to 66.2f, 20.5f to 68.8f, 17.5f to 66.0f, 13.8f to 61.5f, 11.4f to 58.6f),
    "NO" to listOf(5.8f to 58.9f, 7.8f to 58.0f, 11.0f to 59.2f, 14.5f to 64.5f, 20.0f to 68.5f, 28.0f to 71.0f, 30.8f to 69.5f, 17.0f to 65.5f, 11.2f to 62.5f, 5.2f to 61.0f),
    "FI" to listOf(21.4f to 60.5f, 25.0f to 60.4f, 28.2f to 61.5f, 30.6f to 63.5f, 29.0f to 68.5f, 25.5f to 69.8f, 21.0f to 69.0f, 21.5f to 63.0f),
    "PL" to listOf(14.2f to 53.9f, 18.6f to 54.6f, 23.4f to 54.3f, 24.1f to 50.8f, 22.8f to 49.0f, 18.8f to 49.6f, 15.0f to 51.0f),
    "LT" to listOf(21.0f to 55.3f, 21.2f to 56.1f, 25.0f to 56.4f, 26.8f to 55.7f, 25.6f to 54.0f, 23.3f to 54.0f),
    "ES" to listOf(-9.2f to 43.0f, -5.0f to 43.6f, -1.8f to 43.3f, 3.2f to 42.3f, -0.3f to 39.2f, -2.1f to 36.7f, -5.6f to 36.0f, -7.4f to 37.2f, -6.9f to 40.5f),
    "IT" to listOf(7.2f to 45.2f, 10.5f to 46.5f, 13.8f to 46.0f, 12.6f to 43.5f, 16.0f to 41.8f, 18.5f to 40.1f, 16.2f to 38.0f, 13.8f to 40.8f, 10.4f to 43.7f, 7.6f to 43.8f),
    "RU" to listOf(30f to 60f, 45f to 68f, 80f to 72f, 125f to 72f, 170f to 66f, 156f to 54f, 132f to 46f, 95f to 50f, 55f to 51f, 34f to 54f),
    "CN" to listOf(75f to 39f, 88f to 48f, 110f to 46f, 128f to 50f, 134f to 45f, 121f to 38f, 121f to 29f, 111f to 20f, 100f to 22f, 89f to 28f, 78f to 34f),
    "IN" to listOf(68.2f to 23.8f, 72.5f to 20.5f, 76.5f to 9.0f, 79.8f to 9.5f, 82.0f to 16.5f, 88.2f to 22.0f, 95.5f to 27.5f, 88.0f to 27.8f, 78.0f to 32.5f, 72.0f to 29.0f),
    "RO" to listOf(20.5f to 46.0f, 23.0f to 48.1f, 27.0f to 48.2f, 29.6f to 45.2f, 28.4f to 43.7f, 23.5f to 43.8f, 20.5f to 44.8f),
    "AT" to listOf(9.5f to 47.4f, 13.5f to 48.5f, 17.0f to 48.4f, 16.5f to 46.8f, 12.2f to 46.7f),
)


/** Home page 2: live connection stages — what is done, what is
 *  happening now, what remains, percent and elapsed/remaining time.
 *  Derived only from real VpnState (healthStage/connectStage/detail). */
@Composable
fun HomeStagesCard(accent: Color, defId: String) {
    val state by VpnState.state.collectAsState()
    val detail by VpnState.detail.collectAsState()
    val health by VpnState.healthStage.collectAsState()
    val stageText by VpnState.connectStage.collectAsState()
    val startedAt by VpnState.connectStartedAt.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val exitCountry by VpnState.exitCountry.collectAsState()
    val ping by VpnState.ping.collectAsState()
    val ctx = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val stageStart = remember { mutableMapOf<Int, Long>() }
    val stageDur = remember { mutableMapOf<Int, Long>() }
    LaunchedEffect(state, startedAt) {
        while (state == ConnState.CONNECTING) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(500)
        }
        now = System.currentTimeMillis()
    }
    val steps = listOf(
        tr("شروع و پیدا کردن سرور", "Start & find server", "دەستپێک"),
        tr("روشن شدن موتور", "Engine starting", "مۆتۆر"),
        tr("پروکسی محلی", "Local proxy", "پرۆکسی"),
        tr("ترافیک واقعی و کشور خروجی", "Real traffic & exit country", "ترافیک"),
        tr("DNS", "DNS", "DNS"),
        tr("ساختن تونل و اتصال کامل", "Tunnel & full connect", "تونێل"),
    )
    val current = when {
        state == ConnState.CONNECTED || state == ConnState.PROXY -> 6
        state == ConnState.IDLE -> -1
        health == "تونل" -> 5
        health == "DNS" -> 4
        health == "ترافیک" -> 3
        health == "پروکسی" -> 2
        health == "موتور" -> 1
        else -> 0
    }
    val doneCount = when {
        current >= 6 -> 6
        current < 0 -> 0
        else -> current
    }
    val percent = doneCount * 100 / 6
    LaunchedEffect(current, startedAt) {
        if (startedAt > 0L && current >= 0) {
            val t = System.currentTimeMillis()
            for (i in 0 until minOf(current, 6)) {
                val st = stageStart[i]
                if (st != null && stageDur[i] == null)
                    stageDur[i] = ((t - st) / 1000L).coerceAtLeast(0L)
            }
            if (current in 0..5 && stageStart[current] == null)
                stageStart[current] = t
        }
        if (state == ConnState.IDLE) {
            stageStart.clear(); stageDur.clear()
        }
    }
    val statusColor = when (state) {
        ConnState.CONNECTED, ConnState.PROXY -> Color(0xFF2ECC71)
        ConnState.ERROR -> KurdColors.RedBright
        else -> accent
    }
    val elapsed = if (startedAt > 0L &&
        (state == ConnState.CONNECTING ||
            state == ConnState.CONNECTED || state == ConnState.PROXY))
        ((now - startedAt) / 1000L).coerceAtLeast(0L) else 0L
    val usual = if (active.isNotBlank())
        Prefs.long("connect_time_$active", 0L) else 0L
    val remainText = when {
        state == ConnState.CONNECTED || state == ConnState.PROXY ->
            tr("تمام شد ✅", "Done ✅", "تەواو بوو ✅")
        state == ConnState.ERROR ->
            tr("خطا خورد؛ دوباره تلاش کن", "Failed; try again", "هەڵە")
        state == ConnState.IDLE ->
            tr("هنوز شروع نشده", "Not started yet", "دەستی پێنەکردووە")
        usual > elapsed && usual > 0L ->
            tr("حدود ${com.kurd.vpn.core.fmtMinSec(usual - elapsed)} مانده",
                "~${usual - elapsed}s left", "ماوە")
        else -> tr("در حال تلاش…", "Still trying…", "هەوڵ دەدات…")
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)
        .heightIn(min = 296.dp)
        .clip(RoundedCornerShape(24.dp))
        .background(Color(0xFF171113))
        .border(1.dp, statusColor.copy(alpha = 0.55f),
            RoundedCornerShape(24.dp))
        .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("مراحل اتصال", "Connection stages", "قۆناغەکانی پەیوەندی"),
                    fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    color = Color.White)
                Text(methodName(Methods.byId(
                    active.ifBlank { defId })),
                    fontSize = 11.5.sp, color = KurdColors.TextDim,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (active.isNotBlank() && active != defId) {
                    Text(tr("روش عوض شد: ", "Method changed: ",
                        "شێواز گۆڕا: ") +
                        methodName(Methods.byId(active)),
                        fontSize = 11.sp, color = KurdColors.Amber,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text("$percent%", fontSize = 26.sp,
                fontWeight = FontWeight.ExtraBold, color = statusColor)
        }
        Box(Modifier.fillMaxWidth().height(7.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.10f))) {
            Box(Modifier.fillMaxWidth(percent / 100f).height(7.dp)
                .clip(RoundedCornerShape(50)).background(statusColor))
        }
        Row(Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(tr("گذشته: ", "Elapsed: ", "تێپەڕیوە: ") +
                com.kurd.vpn.core.fmtMinSec(elapsed),
                fontSize = 11.5.sp, color = KurdColors.TextDim)
            Text(remainText, fontSize = 11.5.sp,
                color = statusColor, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        steps.forEachIndexed { i, label ->
            val done = i < doneCount || current >= 6
            val doing = i == current && current in 0..5 &&
                state == ConnState.CONNECTING
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(when {
                    done -> "✓"
                    doing -> "●"
                    state == ConnState.ERROR && i == current -> "✕"
                    else -> "○"
                }, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    color = when {
                        done -> Color(0xFF2ECC71)
                        doing -> KurdColors.Amber
                        state == ConnState.ERROR && i == current ->
                            KurdColors.RedBright
                        else -> Color.White.copy(alpha = 0.30f)
                    })
                Text(label, Modifier.weight(1f), fontSize = 13.sp,
                    fontWeight = if (doing) FontWeight.Bold
                        else FontWeight.Normal,
                    color = when {
                        done -> Color.White
                        doing -> Color.White
                        else -> Color.White.copy(alpha = 0.45f)
                    }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val durSec = stageDur[i] ?: if (doing)
                    ((now - (stageStart[i] ?: now)) / 1000L)
                        .coerceAtLeast(0L) else null
                Text(when {
                    done -> tr("انجام شد", "Done", "کرا") +
                        (durSec?.let { " · " +
                            com.kurd.vpn.core.fmtMinSec(it) } ?: "")
                    doing -> tr("در حال انجام…", "Doing…", "دەکرێت…") +
                        " · " + com.kurd.vpn.core.fmtMinSec(durSec ?: 0L)
                    else -> tr("مانده", "Remaining", "ماوە")
                }, fontSize = 11.sp, color = when {
                    done -> Color(0xFF2ECC71)
                    doing -> KurdColors.Amber
                    else -> KurdColors.TextDim
                })
            }
        }
        val liveLine = when {
            state == ConnState.CONNECTED || state == ConnState.PROXY ->
                tr("متصل", "Connected", "پەیوەستە") +
                    (if (exitCountry.isNotBlank())
                        " · ${countryFaName(exitCountry)}" else "") +
                    (if (ping > 0) " · $ping ms" else "")
            detail.isNotBlank() -> detail
            stageText.isNotBlank() -> stageText
            else -> tr("دکمهٔ اتصال را بزن؛ مراحل اینجا زنده دیده می‌شود.",
                "Tap connect; stages appear here live.",
                "دوگمەی پەیوەندی دابگرە.")
        }
        if (state == ConnState.CONNECTED ||
            state == ConnState.PROXY) {
            Text(tr("وصل شد ✅", "Connected ✅", "پەیوەست بوو ✅"),
                fontSize = 16.sp, fontWeight = FontWeight.ExtraBold,
                color = Color(0xFF2ECC71))
        }
        if (state == ConnState.ERROR) {
            Text(tr("وصل نشد ✕", "Failed ✕", "پەیوەست نەبوو ✕"),
                fontSize = 16.sp, fontWeight = FontWeight.ExtraBold,
                color = KurdColors.RedBright)
        }
        Text(liveLine, fontSize = 12.sp, color = KurdColors.TextDim,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (state == ConnState.CONNECTING) {
            OutlinedButton(onClick = { stopVpn(ctx) },
                modifier = Modifier.fillMaxWidth().height(42.dp)) {
                Text(tr("توقف تلاش", "Stop attempt", "وەستاندنی هەوڵ"),
                    color = KurdColors.RedBright, maxLines = 1)
            }
        }
    }
}

/** Unified Home status card matching Screenshot 0 (100% real data, English digits, zero fake placeholders). */
@Composable
fun HomeStatusCard(
    defId: String,
    accent: Color = MaterialTheme.colorScheme.primary,
    onOpenSettings: () -> Unit = {},
) {
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val ip by VpnState.exitIp.collectAsState()
    val cc by VpnState.exitCountry.collectAsState()
    val livePing by VpnState.ping.collectAsState()
    val speed by VpnState.speed.collectAsState()
    val since by VpnState.connectedSince.collectAsState()
    var ipHidden by remember { mutableStateOf(false) }
    var rePinging by remember { mutableStateOf(false) }
    val homeCtx = androidx.compose.ui.platform.LocalContext.current
    val homeScope = androidx.compose.runtime.rememberCoroutineScope()
    val connected = state == ConnState.CONNECTED || state == ConnState.PROXY
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(connected, since) {
        while (connected && since > 0L) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }
    val def = Methods.byId(if (connected && active.isNotBlank()) active else defId)
    val ping = if (connected && livePing > 0) livePing.toInt()
    else (savedPingMs(if (active.isNotBlank()) active else defId)?.toInt() ?: -1)
    val bars = when {
        !connected || ping <= 0 -> 0
        ping < 180 -> 4
        ping < 400 -> 3
        ping < 800 -> 2
        else -> 1
    }
    val durSec = if (connected && since > 0L) ((nowMs - since) / 1000L).coerceAtLeast(0L) else -1L
    val durStr = if (durSec >= 0L) String.format(
        Locale.US, "%02d:%02d:%02d", durSec / 3600L, (durSec % 3600L) / 60L, durSec % 60L
    ) else "—"
    val qualityText = when {
        !connected || ping <= 0 -> "—"
        ping < 180 -> tr("عالی", "Great", "زۆر باش")
        ping < 400 -> tr("خوب", "Good", "باش")
        ping < 800 -> tr("متوسط", "Fair", "مامناوەند")
        else -> tr("ضعیف", "Weak", "لاواز")
    }
    val barColor = when {
        !connected || ping <= 0 -> Color.White.copy(alpha = 0.22f)
        ping < 400 -> lerp(accent, KurdColors.RedBright, 0.30f)
        ping < 800 -> KurdColors.Amber
        else -> KurdColors.RedBright
    }

    // 3D minimal matte card (ours, not glass): sample grid layout.
    Column(
        Modifier.fillMaxWidth().shadow(16.dp, RoundedCornerShape(22.dp),
            clip = false, spotColor = accent.copy(alpha = 0.30f))
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.verticalGradient(listOf(
                Color(0xFF211619), Color(0xFF120C0E))))
            .border(1.dp, accent.copy(alpha = 0.45f),
                RoundedCornerShape(22.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.clip(RoundedCornerShape(50))
                .background(Color(0xFF1B1214))
                .border(1.dp, accent.copy(alpha = 0.40f),
                    RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).clip(CircleShape)
                    .background(accent))
                Text(tr("وضعیت", "Status", "دۆخ"),
                    fontSize = 11.5.sp, color = Color.White)
            }
            Row(Modifier.clip(RoundedCornerShape(50))
                .background(Color(0xFF1B1214))
                .border(1.dp, accent.copy(alpha = 0.45f),
                    RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).clip(CircleShape)
                    .background(if (connected)
                        Color(0xFF2ECC71) else accent))
                Text(if (connected)
                    tr("متصل شده", "Connected", "پەیوەستە") else
                    tr("قطع شده", "Disconnected", "پچڕاوە"),
                    fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                    color = if (connected) Color.White else accent)
            }
        }
        Row(Modifier.fillMaxWidth()) {
            HomeMetricCell(Modifier.weight(1f),
                tr("پروتکل", "Protocol", "پرۆتۆکۆڵ"),
                if (connected && active.isNotBlank())
                    connectedLabel(active) else methodName(def),
                accent) { KurdIconGear(accent, 20.dp) }
            HomeMetricCell(Modifier.weight(1f),
                tr("کشور", "Country", "وڵات"),
                when {
                    connected && cc.isNotBlank() ->
                        if (L.lang == "en") cc else countryFaName(cc)
                    connected -> tr("نامشخص", "Unknown", "نادیار")
                    else -> "—"
                }, accent) {
                KurdCountryFlagRect(
                    if (connected && cc.isNotBlank()) cc else "",
                    34.dp, 23.dp) }
            HomeMetricCell(Modifier.weight(1f),
                tr("پینگ", "Ping", "پینگ"),
                if (connected && ping > 0) "$ping ms" else "—",
                accent) { KurdIconSignalBars(
                    bars = bars.coerceAtMost(3), barCount = 3,
                    activeColor = barColor, heightDp = 16.dp) }
            HomeMetricCell(Modifier.weight(1f).clickable {
                    if (connected && ip.isNotBlank())
                        ipHidden = !ipHidden },
                "IP",
                if (connected && ip.isNotBlank()) {
                    if (ipHidden) "•••.•••.•••.•••" else ip
                } else "—", accent) {
                Text("◎", fontSize = 18.sp, color = accent) }
        }
        Box(Modifier.fillMaxWidth().height(1.dp)
            .background(KurdColors.Divider))
        Row(Modifier.fillMaxWidth()) {
            HomeMetricCell(Modifier.weight(1f),
                tr("دانلود", "Download", "داگرتن"),
                if (connected)
                    fmtSpeed(speed.first) else "—", accent) {
                KurdIconDownload(accent, 17.dp) }
            HomeMetricCell(Modifier.weight(1f),
                tr("آپلود", "Upload", "بارکردن"),
                if (connected)
                    fmtSpeed(speed.second) else "—", accent) {
                KurdIconUpload(accent, 17.dp) }
            HomeMetricCell(Modifier.weight(1f),
                tr("مدت", "Duration", "ماوە"), durStr, accent) {
                KurdIconClock(accent, 17.dp) }
            HomeMetricCell(Modifier.weight(1f).clickable(
                    enabled = connected && !rePinging) {
                    rePinging = true
                    val oldIp = ip
                    homeScope.launch {
                        try {
                            val port = com.kurd.vpn.core.Prefs.localPort
                            var p = -1L
                            for (i in 1..3) {
                                p = com.kurd.vpn.core.NetTools
                                    .pingThroughSocks(port)
                                if (p > 0) break
                            }
                            if (p > 0) VpnState.setPing(p)
                            val exit = com.kurd.vpn.core.NetTools
                                .exitInfoFull(port)
                            if (exit != null && exit.ip.isNotBlank()) {
                                VpnState.setExitIp(exit.ip)
                                if (exit.loc.isNotBlank())
                                    VpnState.setExitCountry(exit.loc)
                                toast(homeCtx, when {
                                    oldIp.isNotBlank() &&
                                        exit.ip != oldIp ->
                                        "آی‌پی عوض شد: ${exit.ip}" +
                                            if (p > 0)
                                                " · پینگ $p ms" else ""
                                    p > 0 -> "پینگ تازه: $p ms · " +
                                        "آی‌پی همان قبلی است"
                                    else -> "آی‌پی همان قبلی است؛ " +
                                        "پینگ گرفته نشد"
                                })
                            } else toast(homeCtx,
                                if (p > 0) "پینگ تازه: $p ms"
                                else "پینگ گرفته نشد")
                        } catch (_: Throwable) {
                            toast(homeCtx, "پینگ گرفته نشد")
                        }
                        rePinging = false
                    }
                },
                tr("کیفیت", "Quality", "کوالێتی"),
                if (rePinging) "…" else qualityText, accent) {
                KurdIconSignalBars(bars = bars.coerceAtMost(3),
                    barCount = 3, activeColor = barColor,
                    heightDp = 16.dp) }
        }
    }
}

@Composable
private fun HomeMetricCell(
    modifier: Modifier, label: String, value: String,
    accent: Color, icon: @Composable () -> Unit,
) {
    Column(modifier.padding(horizontal = 3.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        icon()
        Text(label, fontSize = 10.5.sp, color = KurdColors.TextDim,
            maxLines = 1)
        CompositionLocalProvider(
            LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(value, fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold, color = Color.White,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable
private fun HomeMiniMetric(
    label: String,
    value: String,
    icon: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            icon()
            Text(label, fontSize = 10.5.sp, color = KurdColors.TextDim, maxLines = 1)
        }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                value,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Large zoomed Iran + Destination route map matching Screenshot 0 & Rule 7:
 * - Background fine grid & world continents are faint/dim.
 * - Iran (right) is rendered large & clear with vertical crimson fill & glowing border.
 * - Destination country (left) + white->red dotted arc + tilted paper plane + "Route" pill
 *   are shown ONLY when connected AND real exit country is known AND != IR.
 */
@Composable
fun RouteMapCard(
    accent: Color = MaterialTheme.colorScheme.primary,
    mapHeight: Dp = 122.dp,
    faint: Boolean = false,
) {
    val state by VpnState.state.collectAsState()
    val exitCountry by VpnState.exitCountry.collectAsState()
    val exitCity by VpnState.exitCity.collectAsState()
    val connectedNow = state == ConnState.CONNECTED || state == ConnState.PROXY
    val code = if (connectedNow) exitCountry.trim().uppercase() else ""
    val hasDest = connectedNow && code.isNotBlank() && code != "IR"

    Box(
        Modifier
            .fillMaxWidth()
            .height(mapHeight)
            .alpha(if (faint) 0.32f else 1f)
            .then(if (faint) Modifier else Modifier
                .shadow(14.dp, RoundedCornerShape(22.dp), clip = false, spotColor = accent.copy(alpha = 0.24f))
                .clip(RoundedCornerShape(22.dp))
                .background(
                    Brush.verticalGradient(listOf(Color(0xFF1A1315), Color(0xFF0E0A0B), Color(0xFF0B0809)))
                )
                .border(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.24f), KurdColors.BorderRose.copy(alpha = 0.42f), Color.White.copy(alpha = 0.08f))
                    ),
                    RoundedCornerShape(22.dp),
                ))
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // Fine tactical grid lines matching Screenshot 0
            val gridStep = 28f
            var gx = gridStep
            while (gx < w) {
                drawLine(Color.White.copy(alpha = 0.028f), Offset(gx, 0f), Offset(gx, h), strokeWidth = 1f)
                gx += gridStep
            }
            var gy = gridStep
            while (gy < h) {
                drawLine(Color.White.copy(alpha = 0.028f), Offset(0f, gy), Offset(w, gy), strokeWidth = 1f)
                gy += gridStep
            }

            // Faint dim world map silhouettes in background
            fun worldPt(lon: Float, lat: Float) = Offset((lon + 180f) / 360f * w, (85f - lat) / 160f * h)
            val dimContinents = listOf(
                listOf(-168f to 66f, -158f to 71f, -140f to 70f, -125f to 70f, -110f to 68f, -95f to 69f, -85f to 66f, -80f to 62f, -78f to 58f, -65f to 50f, -60f to 46f, -70f to 42f, -74f to 39f, -76f to 35f, -81f to 31f, -81f to 25f, -84f to 30f, -89f to 29f, -94f to 29f, -97f to 26f, -97f to 22f, -94f to 18f, -90f to 21f, -87f to 21f, -88f to 16f, -83f to 9f, -79f to 9f, -83f to 15f, -92f to 15f, -97f to 16f, -102f to 18f, -105f to 20f, -110f to 24f, -114f to 29f, -117f to 33f, -122f to 37f, -124f to 42f, -124f to 47f, -130f to 54f, -140f to 60f, -152f to 58f, -162f to 61f),
                listOf(-79f to 9f, -72f to 12f, -64f to 10f, -52f to 5f, -44f to -3f, -35f to -8f, -39f to -15f, -40f to -22f, -48f to -26f, -52f to -33f, -58f to -39f, -65f to -41f, -65f to -45f, -67f to -50f, -69f to -54f, -71f to -54f, -74f to -50f, -74f to -44f, -72f to -37f, -70f to -30f, -70f to -20f, -75f to -15f, -77f to -12f, -80f to -5f, -80f to 1f, -77f to 4f),
                listOf(-9f to 37f, -9f to 43f, -2f to 44f, -1f to 46f, -5f to 48f, 0f to 49f, 2f to 51f, 5f to 53f, 8f to 54f, 8f to 57f, 10f to 59f, 5f to 59f, 5f to 61f, 10f to 64f, 14f to 67f, 18f to 69f, 25f to 71f, 31f to 70f, 40f to 68f, 45f to 66f, 40f to 60f, 32f to 55f, 28f to 50f, 28f to 45f, 23f to 40f, 22f to 37f, 19f to 40f, 15f to 38f, 16f to 40f, 12f to 44f, 8f to 44f, 3f to 43f, 3f to 42f, 0f to 39f, -2f to 37f),
                listOf(-6f to 35f, 0f to 36f, 10f to 37f, 11f to 34f, 20f to 32f, 30f to 31f, 32f to 31f, 34f to 28f, 35f to 24f, 38f to 20f, 40f to 15f, 43f to 12f, 48f to 11f, 51f to 12f, 51f to 10f, 48f to 5f, 42f to -2f, 40f to -10f, 38f to -18f, 35f to -24f, 32f to -29f, 27f to -34f, 20f to -35f, 17f to -32f, 15f to -27f, 13f to -18f, 12f to -12f, 13f to -5f, 9f to 0f, 9f to 4f, 4f to 6f, -2f to 5f, -8f to 5f, -13f to 8f, -17f to 15f, -17f to 21f, -16f to 24f, -13f to 28f, -10f to 31f),
                listOf(30f to 46f, 36f to 45f, 40f to 43f, 47f to 42f, 48f to 38f, 54f to 38f, 54f to 34f, 61f to 34f, 66f to 35f, 71f to 36f, 74f to 37f, 78f to 35f, 80f to 31f, 85f to 28f, 88f to 28f, 92f to 24f, 92f to 21f, 89f to 22f, 86f to 20f, 82f to 16f, 80f to 13f, 77f to 8f, 75f to 13f, 72f to 19f, 70f to 22f, 66f to 25f, 61f to 25f, 57f to 26f, 52f to 26f, 50f to 29f, 48f to 30f, 50f to 26f, 55f to 24f, 59f to 22f, 55f to 17f, 52f to 15f, 45f to 12f, 43f to 12f, 40f to 15f, 38f to 21f, 35f to 28f, 34f to 31f, 36f to 36f, 30f to 36f, 27f to 37f, 27f to 41f, 30f to 46f, 38f to 47f, 47f to 47f, 51f to 51f, 55f to 51f, 60f to 55f, 70f to 55f, 80f to 55f, 90f to 55f, 100f to 56f, 110f to 54f, 120f to 53f, 127f to 50f, 132f to 48f, 135f to 45f, 132f to 43f, 129f to 40f, 126f to 38f, 122f to 38f, 120f to 34f, 122f to 31f, 118f to 25f, 110f to 20f, 108f to 15f, 109f to 12f, 106f to 9f, 103f to 6f, 100f to 6f, 98f to 10f, 97f to 16f, 94f to 17f, 92f to 21f),
                listOf(113f to -22f, 114f to -28f, 115f to -34f, 118f to -35f, 124f to -33f, 130f to -32f, 135f to -35f, 138f to -36f, 140f to -38f, 145f to -38f, 150f to -37f, 153f to -32f, 153f to -27f, 151f to -24f, 149f to -20f, 146f to -19f, 143f to -15f, 142f to -11f, 142f to -14f, 141f to -17f, 140f to -18f, 136f to -15f, 136f to -12f, 132f to -11f, 130f to -13f, 126f to -14f, 122f to -17f, 118f to -20f, 114f to -22f),
            )
            dimContinents.forEach { poly ->
                val p = Path()
                poly.forEachIndexed { i, (lon, lat) ->
                    val q = worldPt(lon, lat)
                    if (i == 0) p.moveTo(q.x, q.y) else p.lineTo(q.x, q.y)
                }
                p.close()
                drawPath(p, Color.White.copy(alpha = 0.045f))
                drawPath(p, Color.White.copy(alpha = 0.09f), style = Stroke(width = 1f))
            }

            fun drawCountryInset(
                poly: List<Pair<Float, Float>>,
                boxLeft: Float,
                boxTop: Float,
                boxW: Float,
                boxH: Float,
                strokeColor: Color,
            ): Offset {
                val minLon = poly.minOf { it.first }
                val maxLon = poly.maxOf { it.first }
                val minLat = poly.minOf { it.second }
                val maxLat = poly.maxOf { it.second }
                val spanLon = (maxLon - minLon).coerceAtLeast(1f)
                val spanLat = (maxLat - minLat).coerceAtLeast(1f)
                val scale = minOf(boxW / spanLon, boxH / spanLat)
                val cx = boxLeft + boxW / 2f
                val cy = boxTop + boxH / 2f
                val midLon = (minLon + maxLon) / 2f
                val midLat = (minLat + maxLat) / 2f
                val path = Path()
                poly.forEachIndexed { i, (lon, lat) ->
                    val x = cx + (lon - midLon) * scale
                    val y = cy - (lat - midLat) * scale
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                drawPath(
                    path,
                    Brush.verticalGradient(
                        listOf(strokeColor.copy(alpha = 0.30f), strokeColor.copy(alpha = 0.08f)),
                        startY = boxTop,
                        endY = boxTop + boxH,
                    ),
                )
                drawPath(path, strokeColor.copy(alpha = 0.16f), style = Stroke(width = 10f, join = StrokeJoin.Round))
                drawPath(path, strokeColor.copy(alpha = 0.34f), style = Stroke(width = 5f, join = StrokeJoin.Round))
                drawPath(path, lerp(strokeColor, Color(0xFFFF5C70), 0.35f), style = Stroke(width = 2.0f, join = StrokeJoin.Round))
                return Offset(cx, cy)
            }

            val irPoly = CountryShapes["IR"]!!
            // Connected: Iran inset right. Disconnected: Iran at
            // true geographic position/size on the world map
            // (small, red outline) - never a huge centre shape.
            val irLeft = w * 0.65f
            val irWidth = w * 0.30f
            val irCenter = if (hasDest) {
                drawCountryInset(
                    irPoly, irLeft, h * 0.07f, irWidth, h * 0.52f,
                    accent,
                )
            } else {
                val ip = Path()
                irPoly.forEachIndexed { i, (lon, lat) ->
                    val q = worldPt(lon, lat)
                    if (i == 0) ip.moveTo(q.x, q.y) else ip.lineTo(q.x, q.y)
                }
                ip.close()
                drawPath(ip, accent.copy(alpha = 0.35f))
                drawPath(ip, KurdColors.RedBright, style = Stroke(width = 2f, join = StrokeJoin.Round))
                worldPt(53.7f, 32.4f)
            }
            val irAnchor = if (hasDest) Offset(irCenter.x - irWidth * 0.34f, irCenter.y - h * 0.02f) else irCenter
            drawCircle(accent.copy(alpha = 0.42f), 14f, irAnchor)
            drawCircle(KurdColors.RedBright, 5.5f, irAnchor)
            drawCircle(Color.White, 2.5f, irAnchor)

            // Destination country + dotted arc + paper plane ONLY when connected AND known AND != IR
            if (hasDest) {
                val dPoly = CountryShapes[code]
                val destLeft = w * 0.04f
                val destWidth = w * 0.30f
                val destCenter = if (dPoly != null) {
                    drawCountryInset(dPoly, destLeft, h * 0.07f, destWidth, h * 0.52f, accent)
                } else {
                    val c = Offset(destLeft + destWidth / 2f, h * 0.40f)
                    drawCircle(accent.copy(alpha = 0.22f), h * 0.24f, c)
                    drawCircle(accent.copy(alpha = 0.72f), h * 0.24f, c, style = Stroke(width = 2.2f))
                    c
                }
                val destAnchor = Offset(destCenter.x + destWidth * 0.34f, destCenter.y - h * 0.01f)
                drawCircle(accent.copy(alpha = 0.42f), 14f, destAnchor)
                drawCircle(KurdColors.RedBright, 5.5f, destAnchor)
                drawCircle(Color.White, 2.5f, destAnchor)

                val midX = (irAnchor.x + destAnchor.x) / 2f
                val midY = minOf(irAnchor.y, destAnchor.y) - h * 0.24f
                val arcPath = Path().apply {
                    moveTo(irAnchor.x, irAnchor.y)
                    quadraticBezierTo(midX, midY, destAnchor.x, destAnchor.y)
                }
                drawPath(arcPath, accent.copy(alpha = 0.26f), style = Stroke(width = 7f, cap = StrokeCap.Round))
                drawPath(
                    arcPath,
                    Brush.horizontalGradient(
                        listOf(Color.White.copy(alpha = 0.94f), Color(0xFFFFA5B0), accent),
                        startX = destAnchor.x,
                        endX = irAnchor.x,
                    ),
                    style = Stroke(
                        width = 2.8f,
                        cap = StrokeCap.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 9f), 0f),
                    ),
                )
                // Tilted white paper-plane icon right beneath the curve peak
                val apexY = 0.25f * irAnchor.y + 0.5f * midY + 0.25f * destAnchor.y
                val px = midX
                val py = apexY + 18f
                val plane = Path().apply {
                    moveTo(px - 11f, py + 2f)
                    lineTo(px + 10f, py - 6f)
                    lineTo(px + 4f, py + 8f)
                    lineTo(px + 1f, py + 1.5f)
                    close()
                }
                drawPath(plane, Color.White.copy(alpha = 0.95f))
            }
        }

        // Bottom country labels forced LTR to match physical Canvas coordinates (dest LEFT, Iran RIGHT)
        if (faint) {
            // Behind the K button: map only, no labels.
        } else if (hasDest) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (L.lang == "en") code else countryFaName(code),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        if (exitCity.isNotBlank()) {
                            Text(exitCity, fontSize = 9.5.sp, color = KurdColors.TextDim, maxLines = 1)
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(tr("ایران", "Iran", "ئێران"), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        } else {
            Column(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(tr("ایران", "Iran", "ئێران"), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(
                    if (connectedNow) tr("کشور مقصد نامشخص است", "Destination unknown", "وڵاتی مەبەست نادیارە")
                    else tr("پس از اتصال، مسیر نمایش داده می‌شود", "Route appears after connecting", "دوای پەیوەندی ڕێگا دەردەکەوێت"),
                    fontSize = 10.sp,
                    color = KurdColors.TextDim,
                )
            }
        }
    }
}


/** Home badges: 1) IP cleanliness (proxy/hosting flags via ip-api,
 *  through the tunnel when connected; tap rechecks), 2) last
 *  connection shown; tap auto-connects to it. */
@Composable
fun HomeBadges(accent: Color, onLastConnect: (String) -> Unit) {
    val state by VpnState.state.collectAsState()
    val exitIp by VpnState.exitIp.collectAsState()
    val connected = state == ConnState.CONNECTED ||
        state == ConnState.PROXY
    var clean by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun check() {
        if (checking) return
        checking = true
        scope.launch {
            clean = kotlinx.coroutines.withContext(
                kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val proxy = if (connected) java.net.Proxy(
                        java.net.Proxy.Type.SOCKS,
                        java.net.InetSocketAddress("127.0.0.1",
                            com.kurd.vpn.core.Prefs.localPort))
                    else java.net.Proxy.NO_PROXY
                    val conn = java.net.URL(
                        "http://ip-api.com/json/?fields=status,proxy,hosting,mobile")
                        .openConnection(proxy) as
                        java.net.HttpURLConnection
                    conn.connectTimeout = 6000
                    conn.readTimeout = 6000
                    val body = conn.inputStream.bufferedReader()
                        .readText()
                    val j = org.json.JSONObject(body)
                    when {
                        j.optString("status") != "success" -> null
                        j.optBoolean("proxy") ||
                            j.optBoolean("hosting") -> "dirty"
                        else -> "clean"
                    }
                }.getOrNull()
            }
            checking = false
        }
    }
    LaunchedEffect(connected, exitIp) { check() }
    val lastId = com.kurd.vpn.core.Prefs.lastMethod
    val lastDef = if (lastId.isNotBlank())
        Methods.byId(lastId) else null
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp).heightIn(min = 62.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
            .shadow(8.dp, RoundedCornerShape(16.dp), clip = false,
                spotColor = accent.copy(alpha = 0.28f))
            .background(Color(0xFF171113))
            .border(1.dp, accent.copy(alpha = 0.35f),
                RoundedCornerShape(16.dp))
            .clickable { check() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(
                when (clean) {
                    "clean" -> Color(0xFF2ECC71)
                    "dirty" -> KurdColors.RedBright
                    else -> Color.White.copy(alpha = 0.35f)
                }))
            Column {
                Text(tr("تمیزی آی‌پی", "IP cleanliness",
                    "پاکی IP"), fontSize = 10.5.sp,
                    color = KurdColors.TextDim)
                Text(when {
                    checking -> tr("در حال بررسی…", "Checking…",
                        "پشکنین…")
                    clean == "clean" -> tr("تمیز ✅", "Clean ✅",
                        "پاکە ✅")
                    clean == "dirty" -> tr("مشکوک ⚠️",
                        "Suspicious ⚠️", "گوماناوی ⚠️")
                    else -> tr("نامشخص", "Unknown", "نادیار")
                }, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    color = Color.White)
            }
        }
        Row(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
            .shadow(8.dp, RoundedCornerShape(16.dp), clip = false,
                spotColor = accent.copy(alpha = 0.28f))
            .background(Color(0xFF171113))
            .border(1.dp, accent.copy(alpha = 0.35f),
                RoundedCornerShape(16.dp))
            .clickable(enabled = lastDef != null) {
                if (lastDef != null) onLastConnect(lastDef.id)
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("↺", fontSize = 16.sp, color = accent,
                fontWeight = FontWeight.Bold)
            Column {
                Text(tr("آخرین اتصال", "Last connection",
                    "دوایین پەیوەندی"), fontSize = 10.5.sp,
                    color = KurdColors.TextDim)
                Text(lastDef?.let { methodName(it) }
                    ?: tr("ندارد", "None", "نییە"),
                    fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    color = Color.White, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Shared 270-degree speedometer gauge with glowing red arc & crisp white needle (Screenshots 2 & 5). */
@Composable
fun KurdSpeedGauge(
    mbps: Double,
    maxMbps: Double = 50.0,
    running: Boolean = false,
    accent: Color = MaterialTheme.colorScheme.primary,
    subtitle: String = tr("سرعت فعلی", "Current speed", "خێرایی ئێستا"),
    sizeDp: Dp = 216.dp,
    displayText: String? = null,
) {
    val targetFrac = if (mbps <= 0.0) 0f else {
        (kotlin.math.log10(mbps + 1.0) / kotlin.math.log10(maxMbps + 1.0)).toFloat().coerceIn(0f, 1f)
    }
    val sweepFrac by animateFloatAsState(
        targetValue = if (running && mbps <= 0.0) 0.12f else targetFrac,
        animationSpec = tween(durationMillis = if (running) 220 else 500),
        label = "kurdGauge",
    )
    val mainStr = displayText ?: when {
        mbps < 0.0 -> "—"
        mbps >= 10.0 -> String.format(Locale.US, "%.0f", mbps)
        else -> String.format(Locale.US, "%.1f", mbps)
    }
    Box(Modifier.size(width = sizeDp, height = sizeDp * 0.94f), contentAlignment = Alignment.TopCenter) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = sizeDp.toPx() * 0.092f
            val inset = stroke / 2f + 12f
            val arcDia = minOf(size.width, size.height) - inset * 2f
            val topLeft = Offset((size.width - arcDia) / 2f, inset)
            val arcSize = Size(arcDia, arcDia)
            val cx = topLeft.x + arcDia / 2f
            val cy = topLeft.y + arcDia / 2f
            val radius = arcDia / 2f

            // Dim background track
            drawArc(
                color = Color.White.copy(alpha = 0.09f),
                startAngle = 135f,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            // Glowing crimson active arc
            if (sweepFrac > 0.005f) {
                drawArc(
                    color = accent.copy(alpha = 0.30f),
                    startAngle = 135f,
                    sweepAngle = 270f * sweepFrac,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke * 1.55f, cap = StrokeCap.Round),
                )
                drawArc(
                    brush = Brush.sweepGradient(
                        listOf(
                            lerp(accent, Color.Black, 0.25f),
                            accent,
                            lerp(accent, Color(0xFFFF5066), 0.38f),
                            accent,
                        ),
                        center = Offset(cx, cy),
                    ),
                    startAngle = 135f,
                    sweepAngle = 270f * sweepFrac,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
            // Crisp white tapered needle pointing strictly to measured angle
            val angRad = Math.toRadians(135.0 + 270.0 * sweepFrac)
            val tipX = cx + (radius * 0.72f) * kotlin.math.cos(angRad).toFloat()
            val tipY = cy + (radius * 0.72f) * kotlin.math.sin(angRad).toFloat()
            drawLine(
                color = Color.Black.copy(alpha = 0.45f),
                start = Offset(cx, cy + 4f),
                end = Offset(tipX, tipY + 4f),
                strokeWidth = sizeDp.toPx() * 0.026f,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = Color.White,
                start = Offset(cx, cy),
                end = Offset(tipX, tipY),
                strokeWidth = sizeDp.toPx() * 0.023f,
                cap = StrokeCap.Round,
            )
            // Center red pivot circle with crisp white rim
            val pivotR = sizeDp.toPx() * 0.068f
            drawCircle(accent.copy(alpha = 0.36f), pivotR * 1.55f, Offset(cx, cy))
            drawCircle(accent, pivotR, Offset(cx, cy))
            drawCircle(Color.White.copy(alpha = 0.92f), pivotR, Offset(cx, cy), style = Stroke(width = 2.6f))
        }
        // Readout cleanly positioned BELOW pivot dot (exact match to Screenshots 2 & 5)
        Column(
            modifier = Modifier.align(Alignment.TopCenter).padding(top = sizeDp * 0.56f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    mainStr,
                    fontSize = (sizeDp.value * 0.195f).sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    lineHeight = (sizeDp.value * 0.205f).sp,
                )
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text("Mbps", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.90f))
            }
            Text(subtitle, fontSize = 12.sp, color = KurdColors.TextDim)
        }
    }
}

// ===========================================================================
// Lightweight custom Canvas vector icons (zero extra Gradle dependencies)
// ===========================================================================

@Composable
fun KurdIconHouse(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val p = Path().apply {
        moveTo(w * 0.14f, h * 0.48f)
        lineTo(w * 0.50f, h * 0.16f)
        lineTo(w * 0.86f, h * 0.48f)
        lineTo(w * 0.86f, h * 0.86f)
        lineTo(w * 0.14f, h * 0.86f)
        close()
    }
    drawPath(p, color, style = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
fun KurdIconLayers(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.08f
    val top = Path().apply {
        moveTo(w * 0.50f, h * 0.16f); lineTo(w * 0.86f, h * 0.34f)
        lineTo(w * 0.50f, h * 0.52f); lineTo(w * 0.14f, h * 0.34f); close()
    }
    drawPath(top, color, style = Stroke(sw, join = StrokeJoin.Round))
    val m1 = Path().apply {
        moveTo(w * 0.16f, h * 0.54f); lineTo(w * 0.50f, h * 0.70f); lineTo(w * 0.84f, h * 0.54f)
    }
    val m2 = Path().apply {
        moveTo(w * 0.16f, h * 0.72f); lineTo(w * 0.50f, h * 0.88f); lineTo(w * 0.84f, h * 0.72f)
    }
    drawPath(m1, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(m2, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
fun KurdIconGauge(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.085f
    drawArc(
        color, startAngle = 155f, sweepAngle = 230f, useCenter = false,
        topLeft = Offset(w * 0.12f, h * 0.18f), size = Size(w * 0.76f, h * 0.76f),
        style = Stroke(sw, cap = StrokeCap.Round),
    )
    drawLine(color, Offset(w * 0.50f, h * 0.62f), Offset(w * 0.69f, h * 0.38f), strokeWidth = sw, cap = StrokeCap.Round)
    drawCircle(color, w * 0.06f, Offset(w * 0.50f, h * 0.62f))
}

@Composable
fun KurdIconSliders(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.08f
    drawLine(color, Offset(w * 0.14f, h * 0.32f), Offset(w * 0.86f, h * 0.32f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.14f, h * 0.68f), Offset(w * 0.86f, h * 0.68f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.64f, h * 0.18f), Offset(w * 0.64f, h * 0.46f), sw * 1.1f, StrokeCap.Round)
    drawLine(color, Offset(w * 0.36f, h * 0.54f), Offset(w * 0.36f, h * 0.82f), sw * 1.1f, StrokeCap.Round)
}

@Composable
fun KurdIconShield(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val p = Path().apply {
        moveTo(w * 0.50f, h * 0.12f)
        lineTo(w * 0.84f, h * 0.25f)
        cubicTo(w * 0.84f, h * 0.58f, w * 0.68f, h * 0.78f, w * 0.50f, h * 0.88f)
        cubicTo(w * 0.32f, h * 0.78f, w * 0.16f, h * 0.58f, w * 0.16f, h * 0.25f)
        close()
    }
    drawPath(p, color, style = Stroke(w * 0.09f, join = StrokeJoin.Round))
    drawCircle(color, w * 0.08f, Offset(w * 0.50f, h * 0.48f))
}

@Composable
fun KurdIconBolt(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val p = Path().apply {
        moveTo(w * 0.58f, h * 0.10f)
        lineTo(w * 0.24f, h * 0.54f)
        lineTo(w * 0.50f, h * 0.54f)
        lineTo(w * 0.42f, h * 0.90f)
        lineTo(w * 0.76f, h * 0.44f)
        lineTo(w * 0.50f, h * 0.44f)
        close()
    }
    drawPath(p, color)
}

@Composable
fun KurdIconDownload(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.10f
    drawLine(color, Offset(w * 0.50f, h * 0.16f), Offset(w * 0.50f, h * 0.68f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.28f, h * 0.48f), Offset(w * 0.50f, h * 0.70f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.72f, h * 0.48f), Offset(w * 0.50f, h * 0.70f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.20f, h * 0.86f), Offset(w * 0.80f, h * 0.86f), sw, StrokeCap.Round)
}

@Composable
fun KurdIconUpload(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.10f
    drawLine(color, Offset(w * 0.50f, h * 0.84f), Offset(w * 0.50f, h * 0.30f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.28f, h * 0.50f), Offset(w * 0.50f, h * 0.28f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.72f, h * 0.50f), Offset(w * 0.50f, h * 0.28f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.20f, h * 0.14f), Offset(w * 0.80f, h * 0.14f), sw, StrokeCap.Round)
}

@Composable
fun KurdIconClock(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.10f
    drawCircle(color, w * 0.38f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw))
    drawLine(color, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.5f, h * 0.28f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.68f, h * 0.58f), sw, StrokeCap.Round)
}

@Composable
fun KurdIconSignalBars(
    bars: Int,
    activeColor: Color,
    heightDp: Dp = 16.dp,
    barCount: Int = 4,
) {
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.5.dp)) {
        for (i in 1..barCount) {
            val frac = (0.36f + (i.toFloat() / barCount.toFloat()) * 0.64f).coerceIn(0.36f, 1f)
            Box(
                Modifier
                    .width(3.5.dp)
                    .height(heightDp * frac)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (i <= bars) activeColor else Color.White.copy(alpha = 0.20f))
            )
        }
    }
}

/** Crisp rectangular rounded flag badge matching Screenshot 0 (fallback to emoji/globe for uncommon codes). */
@Composable
fun KurdCountryFlagRect(code: String, widthDp: Dp = 38.dp, heightDp: Dp = 26.dp) {
    val cc = code.trim().uppercase(Locale.US)
    val shape = RoundedCornerShape(4.dp)
    if (cc.isBlank()) {
        Box(
            Modifier.size(width = widthDp, height = heightDp).clip(shape).background(Color.White.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) { KurdIconGlobe(KurdColors.TextDim, 17.dp) }
        return
    }
    val drawn = cc in setOf("US", "DE", "NL", "FR", "GB", "TR", "IR", "CA", "CH", "SE", "IT", "PL", "AT", "RO", "JP", "ES", "FI", "NO")
    if (!drawn) {
        Box(
            Modifier.size(width = widthDp, height = heightDp).clip(shape).background(Color.White.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center,
        ) { Text(flagEmoji(cc), fontSize = 18.sp) }
        return
    }
    Canvas(
        Modifier
            .size(width = widthDp, height = heightDp)
            .clip(shape)
            .border(0.6.dp, Color.White.copy(alpha = 0.22f), shape)
    ) {
        val w = size.width; val h = size.height
        when (cc) {
            "US" -> {
                drawRect(Color.White)
                val sh = h / 13f
                for (i in 0 until 13 step 2) {
                    drawRect(Color(0xFFB22234), Offset(0f, i * sh), Size(w, sh + 0.5f))
                }
                drawRect(Color(0xFF3C3B6E), Offset(0f, 0f), Size(w * 0.44f, sh * 7f))
                for (r in 0..2) for (c in 0..3) {
                    drawCircle(Color.White, w * 0.018f, Offset(w * (0.06f + c * 0.10f), sh * (1.2f + r * 2.2f)))
                }
            }
            "DE" -> {
                drawRect(Color(0xFF1A1A1A), Offset(0f, 0f), Size(w, h / 3f))
                drawRect(Color(0xFFDD0000), Offset(0f, h / 3f), Size(w, h / 3f))
                drawRect(Color(0xFFFFCE00), Offset(0f, 2f * h / 3f), Size(w, h / 3f + 1f))
            }
            "NL" -> {
                drawRect(Color(0xFFAE1C28), Offset(0f, 0f), Size(w, h / 3f))
                drawRect(Color.White, Offset(0f, h / 3f), Size(w, h / 3f))
                drawRect(Color(0xFF21468B), Offset(0f, 2f * h / 3f), Size(w, h / 3f + 1f))
            }
            "FR" -> {
                drawRect(Color(0xFF002395), Offset(0f, 0f), Size(w / 3f, h))
                drawRect(Color.White, Offset(w / 3f, 0f), Size(w / 3f, h))
                drawRect(Color(0xFFED2939), Offset(2f * w / 3f, 0f), Size(w / 3f + 1f, h))
            }
            "IT" -> {
                drawRect(Color(0xFF009246), Offset(0f, 0f), Size(w / 3f, h))
                drawRect(Color.White, Offset(w / 3f, 0f), Size(w / 3f, h))
                drawRect(Color(0xFFCE2B37), Offset(2f * w / 3f, 0f), Size(w / 3f + 1f, h))
            }
            "TR" -> {
                drawRect(Color(0xFFE30A17))
                drawCircle(Color.White, h * 0.28f, Offset(w * 0.36f, h * 0.5f))
                drawCircle(Color(0xFFE30A17), h * 0.22f, Offset(w * 0.42f, h * 0.5f))
                drawCircle(Color.White, h * 0.08f, Offset(w * 0.60f, h * 0.5f))
            }
            "IR" -> {
                drawRect(Color(0xFF239F40), Offset(0f, 0f), Size(w, h / 3f))
                drawRect(Color.White, Offset(0f, h / 3f), Size(w, h / 3f))
                drawRect(Color(0xFFDA0000), Offset(0f, 2f * h / 3f), Size(w, h / 3f + 1f))
                drawCircle(Color(0xFFDA0000), h * 0.11f, Offset(w * 0.5f, h * 0.5f), style = Stroke(2f))
            }
            "CH" -> {
                drawRect(Color(0xFFD52B1E))
                drawRect(Color.White, Offset(w * 0.43f, h * 0.20f), Size(w * 0.14f, h * 0.60f))
                drawRect(Color.White, Offset(w * 0.28f, h * 0.38f), Size(w * 0.44f, h * 0.24f))
            }
            "PL" -> {
                drawRect(Color.White, Offset(0f, 0f), Size(w, h / 2f))
                drawRect(Color(0xFFDC143C), Offset(0f, h / 2f), Size(w, h / 2f + 1f))
            }
            "AT" -> {
                drawRect(Color(0xFFED2939), Offset(0f, 0f), Size(w, h / 3f))
                drawRect(Color.White, Offset(0f, h / 3f), Size(w, h / 3f))
                drawRect(Color(0xFFED2939), Offset(0f, 2f * h / 3f), Size(w, h / 3f + 1f))
            }
            "SE" -> {
                drawRect(Color(0xFF006AA7))
                drawRect(Color(0xFFFECC00), Offset(w * 0.28f, 0f), Size(w * 0.14f, h))
                drawRect(Color(0xFFFECC00), Offset(0f, h * 0.40f), Size(w, h * 0.20f))
            }
            "FI" -> {
                drawRect(Color.White)
                drawRect(Color(0xFF003580), Offset(w * 0.28f, 0f), Size(w * 0.15f, h))
                drawRect(Color(0xFF003580), Offset(0f, h * 0.40f), Size(w, h * 0.20f))
            }
            "NO" -> {
                drawRect(Color(0xFFBA0C2F))
                drawRect(Color.White, Offset(w * 0.26f, 0f), Size(w * 0.18f, h))
                drawRect(Color.White, Offset(0f, h * 0.36f), Size(w, h * 0.28f))
                drawRect(Color(0xFF00205B), Offset(w * 0.31f, 0f), Size(w * 0.08f, h))
                drawRect(Color(0xFF00205B), Offset(0f, h * 0.44f), Size(w, h * 0.12f))
            }
            "CA" -> {
                drawRect(Color(0xFFFF0000), Offset(0f, 0f), Size(w * 0.26f, h))
                drawRect(Color.White, Offset(w * 0.26f, 0f), Size(w * 0.48f, h))
                drawRect(Color(0xFFFF0000), Offset(w * 0.74f, 0f), Size(w * 0.26f, h))
                drawCircle(Color(0xFFFF0000), h * 0.17f, Offset(w * 0.5f, h * 0.5f))
            }
            "RO" -> {
                drawRect(Color(0xFF002B7F), Offset(0f, 0f), Size(w / 3f, h))
                drawRect(Color(0xFFFCD116), Offset(w / 3f, 0f), Size(w / 3f, h))
                drawRect(Color(0xFFCE1126), Offset(2f * w / 3f, 0f), Size(w / 3f + 1f, h))
            }
            "ES" -> {
                drawRect(Color(0xFFAA151B), Offset(0f, 0f), Size(w, h * 0.25f))
                drawRect(Color(0xFFF1BF00), Offset(0f, h * 0.25f), Size(w, h * 0.50f))
                drawRect(Color(0xFFAA151B), Offset(0f, h * 0.75f), Size(w, h * 0.25f + 1f))
            }
            "JP" -> {
                drawRect(Color.White)
                drawCircle(Color(0xFFBC002D), h * 0.28f, Offset(w * 0.5f, h * 0.5f))
            }
            "GB" -> {
                drawRect(Color(0xFF012169))
                drawLine(Color.White, Offset(0f, 0f), Offset(w, h), strokeWidth = h * 0.22f)
                drawLine(Color.White, Offset(w, 0f), Offset(0f, h), strokeWidth = h * 0.22f)
                drawLine(Color(0xFFC8102E), Offset(0f, 0f), Offset(w, h), strokeWidth = h * 0.10f)
                drawLine(Color(0xFFC8102E), Offset(w, 0f), Offset(0f, h), strokeWidth = h * 0.10f)
                drawRect(Color.White, Offset(w * 0.39f, 0f), Size(w * 0.22f, h))
                drawRect(Color.White, Offset(0f, h * 0.35f), Size(w, h * 0.30f))
                drawRect(Color(0xFFC8102E), Offset(w * 0.44f, 0f), Size(w * 0.12f, h))
                drawRect(Color(0xFFC8102E), Offset(0f, h * 0.42f), Size(w, h * 0.16f))
            }
        }
    }
}

/** Circular EU flag badge matching Screenshot 3 (deep blue circle + 12 golden stars). */
@Composable
fun KurdEuFlagCircle(sizeDp: Dp = 44.dp) = Canvas(Modifier.size(sizeDp).clip(CircleShape).border(0.8.dp, Color.White.copy(alpha = 0.25f), CircleShape)) {
    drawCircle(Color(0xFF003399))
    val r = size.minDimension * 0.32f
    val c = Offset(size.width / 2f, size.height / 2f)
    for (i in 0 until 12) {
        val ang = Math.toRadians(i * 30.0)
        drawCircle(
            Color(0xFFFFCC00),
            size.minDimension * 0.048f,
            Offset(c.x + r * kotlin.math.cos(ang).toFloat(), c.y + r * kotlin.math.sin(ang).toFloat()),
        )
    }
}

/** Circular US flag badge matching Screenshot 3. */
@Composable
fun KurdUsFlagCircle(sizeDp: Dp = 44.dp) = Canvas(Modifier.size(sizeDp).clip(CircleShape).border(0.8.dp, Color.White.copy(alpha = 0.25f), CircleShape)) {
    val w = size.width; val h = size.height
    drawCircle(Color.White)
    val sh = h / 11f
    for (i in 0 until 11 step 2) {
        drawRect(Color(0xFFB22234), Offset(0f, i * sh), Size(w, sh + 0.5f))
    }
    drawRect(Color(0xFF3C3B6E), Offset(0f, 0f), Size(w * 0.52f, h * 0.54f))
    for (r in 0..2) for (col in 0..2) {
        drawCircle(Color.White, w * 0.035f, Offset(w * (0.14f + col * 0.13f), h * (0.14f + r * 0.14f)))
    }
}

/** Circular green-teal Earth badge matching Screenshot 3 "آسیا". */
@Composable
fun KurdAsiaGlobeCircle(sizeDp: Dp = 44.dp) = Canvas(Modifier.size(sizeDp).clip(CircleShape).border(0.8.dp, Color.White.copy(alpha = 0.25f), CircleShape)) {
    val w = size.width; val h = size.height
    drawCircle(
        Brush.radialGradient(
            colors = listOf(Color(0xFF63E6BE), Color(0xFF1A8F6B), Color(0xFF0A2E2A)),
            center = Offset(w * 0.38f, h * 0.32f),
            radius = w * 0.72f,
        )
    )
    // Stylized land continents matching Screenshot 3
    val land1 = Path().apply {
        moveTo(w * 0.22f, h * 0.24f)
        cubicTo(w * 0.52f, h * 0.12f, w * 0.80f, h * 0.24f, w * 0.72f, h * 0.44f)
        cubicTo(w * 0.56f, h * 0.54f, w * 0.38f, h * 0.46f, w * 0.22f, h * 0.24f)
        close()
    }
    val land2 = Path().apply {
        moveTo(w * 0.48f, h * 0.56f)
        cubicTo(w * 0.70f, h * 0.54f, w * 0.78f, h * 0.74f, w * 0.60f, h * 0.84f)
        cubicTo(w * 0.44f, h * 0.76f, w * 0.44f, h * 0.62f, w * 0.48f, h * 0.56f)
        close()
    }
    drawPath(land1, Color(0xFF0E4036).copy(alpha = 0.65f))
    drawPath(land2, Color(0xFF0E4036).copy(alpha = 0.65f))
    drawCircle(Color.White.copy(alpha = 0.22f), w * 0.46f, Offset(w * 0.5f, h * 0.5f), style = Stroke(width = 1.5f))
}

@Composable
fun KurdIconRadar(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.085f
    drawCircle(color, w * 0.10f, Offset(w * 0.5f, h * 0.5f))
    drawArc(color, -45f, 90f, false, Offset(w * 0.24f, h * 0.24f), Size(w * 0.52f, h * 0.52f), style = Stroke(sw, cap = StrokeCap.Round))
    drawArc(color, 135f, 90f, false, Offset(w * 0.24f, h * 0.24f), Size(w * 0.52f, h * 0.52f), style = Stroke(sw, cap = StrokeCap.Round))
    drawArc(color, -45f, 90f, false, Offset(w * 0.08f, h * 0.08f), Size(w * 0.84f, h * 0.84f), style = Stroke(sw, cap = StrokeCap.Round))
    drawArc(color, 135f, 90f, false, Offset(w * 0.08f, h * 0.08f), Size(w * 0.84f, h * 0.84f), style = Stroke(sw, cap = StrokeCap.Round))
}

@Composable
fun KurdIconAntenna(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.085f
    drawCircle(color, w * 0.08f, Offset(w * 0.5f, h * 0.42f))
    drawLine(color, Offset(w * 0.5f, h * 0.48f), Offset(w * 0.30f, h * 0.88f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.5f, h * 0.48f), Offset(w * 0.70f, h * 0.88f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.38f, h * 0.72f), Offset(w * 0.62f, h * 0.72f), sw, StrokeCap.Round)
    drawArc(color, -50f, 100f, false, Offset(w * 0.22f, h * 0.14f), Size(w * 0.56f, h * 0.56f), style = Stroke(sw, cap = StrokeCap.Round))
    drawArc(color, 130f, 100f, false, Offset(w * 0.22f, h * 0.14f), Size(w * 0.56f, h * 0.56f), style = Stroke(sw, cap = StrokeCap.Round))
}

@Composable
fun KurdIconHelpCircle(color: Color, size: Dp) = Box(Modifier.size(size), contentAlignment = Alignment.Center) {
    Canvas(Modifier.fillMaxSize()) {
        drawCircle(color, this.size.minDimension * 0.42f, style = Stroke(this.size.minDimension * 0.085f))
    }
    Text("?", fontSize = (size.value * 0.56f).sp, fontWeight = FontWeight.Bold, color = color)
}

@Composable
fun KurdIconPulse(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val p = Path().apply {
        moveTo(w * 0.08f, h * 0.55f)
        lineTo(w * 0.28f, h * 0.55f)
        lineTo(w * 0.40f, h * 0.22f)
        lineTo(w * 0.58f, h * 0.80f)
        lineTo(w * 0.70f, h * 0.48f)
        lineTo(w * 0.92f, h * 0.48f)
    }
    drawPath(p, color, style = Stroke(w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
fun KurdIconCalendar(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.085f
    drawRoundRect(color, Offset(w * 0.14f, h * 0.24f), Size(w * 0.72f, h * 0.64f), CornerRadius(w * 0.12f, w * 0.12f), style = Stroke(sw))
    drawLine(color, Offset(w * 0.14f, h * 0.44f), Offset(w * 0.86f, h * 0.44f), sw)
    drawLine(color, Offset(w * 0.34f, h * 0.12f), Offset(w * 0.34f, h * 0.30f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.66f, h * 0.12f), Offset(w * 0.66f, h * 0.30f), sw, StrokeCap.Round)
}

@Composable
fun KurdIconTrophy(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.085f
    val cup = Path().apply {
        moveTo(w * 0.26f, h * 0.18f); lineTo(w * 0.74f, h * 0.18f)
        lineTo(w * 0.66f, h * 0.56f)
        quadraticBezierTo(w * 0.50f, h * 0.66f, w * 0.34f, h * 0.56f)
        close()
    }
    drawPath(cup, color, style = Stroke(sw, join = StrokeJoin.Round))
    drawLine(color, Offset(w * 0.50f, h * 0.62f), Offset(w * 0.50f, h * 0.82f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.30f, h * 0.84f), Offset(w * 0.70f, h * 0.84f), sw, StrokeCap.Round)
}

@Composable
fun KurdIconWarning(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val p = Path().apply {
        moveTo(w * 0.50f, h * 0.14f)
        lineTo(w * 0.88f, h * 0.84f)
        lineTo(w * 0.12f, h * 0.84f)
        close()
    }
    drawPath(p, color, style = Stroke(w * 0.09f, join = StrokeJoin.Round))
    drawLine(color, Offset(w * 0.50f, h * 0.38f), Offset(w * 0.50f, h * 0.60f), w * 0.09f, StrokeCap.Round)
    drawCircle(color, w * 0.05f, Offset(w * 0.50f, h * 0.72f))
}

@Composable
fun KurdIconRefresh(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.095f
    drawArc(color, 35f, 280f, false, Offset(w * 0.16f, h * 0.16f), Size(w * 0.68f, h * 0.68f), style = Stroke(sw, cap = StrokeCap.Round))
    drawLine(color, Offset(w * 0.72f, h * 0.16f), Offset(w * 0.76f, h * 0.38f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.76f, h * 0.38f), Offset(w * 0.56f, h * 0.36f), sw, StrokeCap.Round)
}

@Composable
fun KurdIconCheckCircle(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.09f
    drawCircle(color, w * 0.40f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw))
    drawLine(color, Offset(w * 0.31f, h * 0.52f), Offset(w * 0.45f, h * 0.66f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.45f, h * 0.66f), Offset(w * 0.70f, h * 0.36f), sw, StrokeCap.Round)
}

@Composable
fun KurdIconGlobe(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.085f
    drawCircle(color, w * 0.40f, Offset(w * 0.5f, h * 0.5f), style = Stroke(sw))
    drawOval(color, Offset(w * 0.30f, h * 0.10f), Size(w * 0.40f, h * 0.80f), style = Stroke(sw * 0.85f))
    drawLine(color, Offset(w * 0.12f, h * 0.50f), Offset(w * 0.88f, h * 0.50f), sw * 0.85f)
}

@Composable
fun KurdIconGear(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val c = Offset(w * 0.5f, h * 0.5f)
    val sw = w * 0.09f
    drawCircle(color, w * 0.24f, c, style = Stroke(sw))
    for (i in 0 until 8) {
        val ang = Math.toRadians(i * 45.0)
        val x1 = c.x + w * 0.29f * kotlin.math.cos(ang).toFloat()
        val y1 = c.y + h * 0.29f * kotlin.math.sin(ang).toFloat()
        val x2 = c.x + w * 0.42f * kotlin.math.cos(ang).toFloat()
        val y2 = c.y + h * 0.42f * kotlin.math.sin(ang).toFloat()
        drawLine(color, Offset(x1, y1), Offset(x2, y2), sw, StrokeCap.Round)
    }
}

@Composable
fun KurdIconPalette(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    drawCircle(color, w * 0.40f, Offset(w * 0.5f, h * 0.5f), style = Stroke(w * 0.09f))
    drawCircle(color, w * 0.07f, Offset(w * 0.34f, h * 0.38f))
    drawCircle(color, w * 0.07f, Offset(w * 0.56f, h * 0.30f))
    drawCircle(color, w * 0.07f, Offset(w * 0.68f, h * 0.48f))
    drawCircle(color, w * 0.07f, Offset(w * 0.40f, h * 0.64f))
}

@Composable
fun KurdIconLogDoc(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val sw = w * 0.085f
    drawRoundRect(color, Offset(w * 0.18f, h * 0.12f), Size(w * 0.64f, h * 0.76f), CornerRadius(w * 0.10f, w * 0.10f), style = Stroke(sw))
    drawLine(color, Offset(w * 0.32f, h * 0.36f), Offset(w * 0.68f, h * 0.36f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.32f, h * 0.54f), Offset(w * 0.68f, h * 0.54f), sw, StrokeCap.Round)
    drawLine(color, Offset(w * 0.32f, h * 0.72f), Offset(w * 0.56f, h * 0.72f), sw, StrokeCap.Round)
}

@Composable
fun KurdIconBarChart(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    drawRoundRect(color, Offset(w * 0.14f, h * 0.54f), Size(w * 0.18f, h * 0.32f), CornerRadius(4f, 4f))
    drawRoundRect(color, Offset(w * 0.41f, h * 0.28f), Size(w * 0.18f, h * 0.58f), CornerRadius(4f, 4f))
    drawRoundRect(color, Offset(w * 0.68f, h * 0.42f), Size(w * 0.18f, h * 0.44f), CornerRadius(4f, 4f))
}

@Composable
fun KurdIconChevronRight(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val p = Path().apply {
        moveTo(w * 0.36f, h * 0.20f); lineTo(w * 0.68f, h * 0.50f); lineTo(w * 0.36f, h * 0.80f)
    }
    drawPath(p, color, style = Stroke(w * 0.13f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
fun KurdIconChevronLeft(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val p = Path().apply {
        moveTo(w * 0.64f, h * 0.20f); lineTo(w * 0.32f, h * 0.50f); lineTo(w * 0.64f, h * 0.80f)
    }
    drawPath(p, color, style = Stroke(w * 0.13f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
fun KurdIconChevronDown(color: Color, size: Dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val p = Path().apply {
        moveTo(w * 0.20f, h * 0.36f); lineTo(w * 0.50f, h * 0.68f); lineTo(w * 0.80f, h * 0.36f)
    }
    drawPath(p, color, style = Stroke(w * 0.13f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

// ===========================================================================
// App-level ConnectionController (preserved untouched)
// ===========================================================================

object ConnectionController {
    private var appCtx: Context? = null
    private var permissionRequest: ((Intent) -> Unit)? = null
    private var pending: Intent? = null

    fun init(ctx: Context) { appCtx = ctx.applicationContext }

    fun registerPermissionRequest(request: (Intent) -> Unit) {
        permissionRequest = request
    }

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
            toast(ctx, "اجازه VPN داده نشد")
        }
    }

    fun start(
        method: String,
        country: String,
        testMode: Boolean = false,
        depth: String = "fast",
    ) {
        val ctx = appCtx ?: return
        val def = Methods.byId(method)
        if (def.kind == Kind.INFO || (def.kind == Kind.TOOL && method != "clean_ip")) {
            toast(ctx, def.descFa)
            return
        }
        if (!testMode && UiTaskController.testState.value.running) {
            toast(
                ctx,
                tr(
                    "تست پروتکل در حال اجراست؛ اول آن را متوقف کن.",
                    "A protocol test is running; stop it first.",
                    "تاقیکردنەوەی پرۆتۆکۆڵ لە کاردایە؛ سەرەتا بیوەستێنە.",
                ),
            )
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
            else toast(ctx, "اجازه VPN داده نشد")
        }
    }

    fun stop() {
        appCtx?.let { stopVpn(it) }
    }

    fun showToast(msg: String) {
        appCtx?.let { toast(it, msg) }
    }
}

@Composable
fun RegisterVpnStarter() {
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        ConnectionController.onPermissionResult(res.resultCode == Activity.RESULT_OK)
    }
    ConnectionController.registerPermissionRequest { launcher.launch(it) }
}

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
        ctx.startForegroundService(Intent(ctx, KurdVpnService::class.java).setAction(KurdVpnService.ACTION_STOP))
    } catch (_: Exception) {
    }
}

fun fmtBytes(b: Long): String = when {
    b >= 1_000_000_000 -> String.format(Locale.US, "%.2f GB", b / 1e9)
    b >= 1_000_000 -> String.format(Locale.US, "%.1f MB", b / 1e6)
    b >= 1_000 -> String.format(Locale.US, "%.0f KB", b / 1e3)
    else -> "$b B"
}

fun fmtSpeed(bps: Long): String = fmtBytes(bps) + "/s"
