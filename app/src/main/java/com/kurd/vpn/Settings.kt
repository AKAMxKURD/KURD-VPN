package com.kurd.vpn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.UpdateManager
import com.kurd.vpn.core.Updater
import com.kurd.vpn.ui.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Sectioned settings (Aimobix-style accordion): one big card per section
 * with its current value; tapping opens that section's settings. Only one
 * section open at a time, LazyColumn with keys, solid cards — light on A05s.
 */

@Composable
internal fun SectionCard(
    title: String, value: String, open: Boolean, onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { onToggle() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, Modifier.weight(1f), fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold)
                if (value.isNotBlank()) {
                    Box(
                        Modifier.clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) { Text(value, fontSize = 12.5.sp) }
                    Spacer(Modifier.size(8.dp))
                }
                if (open) KurdIconChevronDown(MaterialTheme.colorScheme.primary, 15.dp) else KurdIconChevronLeft(KurdColors.TextDim, 14.dp)
            }
            if (open) content()
        }
    }
}

@Composable
internal fun SwitchLine(title: String, key: String, def: Boolean = false, sub: String = "") {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            if (sub.isNotBlank()) Text(sub, fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        }
        KurdSwitch(checked = prefBool(key, def), onCheckedChange = { Prefs.setBool(key, it) }, accent = MaterialTheme.colorScheme.primary)
    }
}

/**
 * Text field that saves itself: every keystroke goes straight to Prefs
 * (v6, no separate "ذخیره" button), and external writes (e.g. the server
 * scan filling address/port) flow back into the field.
 */
@Composable
internal fun TextLine(title: String, key: String, def: String, numeric: Boolean = false) {
    var value by remember(key) {
        mutableStateOf(
            if (numeric) Prefs.int(key, def.toIntOrNull() ?: 0).toString()
            else Prefs.str(key, def))
    }
    val stored by Prefs.flow(key).collectAsState()
    LaunchedEffect(stored) {
        val v = when (stored) {
            is String -> stored as String
            is Int -> (stored as Int).toString()
            else -> null
        }
        if (v != null && v != value && v.trim() != value.trim()) value = v
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, fontSize = 14.sp)
        OutlinedTextField(
            value,
            { v ->
                value = v
                if (numeric) {
                    v.trim().toIntOrNull()?.let { n ->
                        val ok = key != "local_port" || n in 1024..65532
                        if (ok) Prefs.setInt(key, n)
                    }
                } else {
                    Prefs.setStr(key, v)
                }
            },
            Modifier.fillMaxWidth(),
            singleLine = true,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(accent: Color, openSub: (String) -> Unit, back: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf("theme") }
    // v6.11.19: update state is app-level (UpdateManager); this
    // screen only reads it. Card appears ONLY when a newer release
    // really exists or a download is running/finished.
    val update by UpdateManager.state.collectAsState()
    LaunchedEffect(Unit) { UpdateManager.checkQuiet(ctx) }

    val themeId = effectiveTheme(prefStr("accent", "red"))
    val customHex = prefStr("accent_custom", "#E53935")
    val language = prefStr("language", "fa")
    val splitOn = prefBool("split_enabled", false)
    val cfEmail = prefStr("cf_email", "")

    fun toggle(id: String) { open = if (open == id) "" else id }
    fun themeName(id: String) = when (id) {
        "white" -> tr("سفید", "White", "سپی")
        "green" -> tr("سبز", "Green", "سەوز")
        "yellow" -> tr("زرد", "Yellow", "زەرد")
        "custom" -> tr("سفارشی +", "Custom +", "تایبەت +")
        else -> tr("قرمز", "Red", "سوور")
    }

    LazyColumn(
        state = SectionScroll.settings,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "head") {
            KurdPageHeader(title = L("settings"), accent = accent, onBack = back)
        }
        if (update.info != null || update.downloading >= 0 ||
            update.readyPath.isNotBlank()) {
        item(key = "update") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr("بروزرسانی برنامه", "Update app",
                        "نوێکردنەوەی بەرنامە"),
                        fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(tr("نسخهٔ فعلی: ${BuildConfig.VERSION_NAME}",
                        "Current version: ${BuildConfig.VERSION_NAME}",
                        "وەشانی ئێستا: ${BuildConfig.VERSION_NAME}"),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.65f))
                    if (update.status.isNotBlank())
                        Text(update.status, fontSize = 13.5.sp)
                    Button(
                        onClick = {
                            when {
                                update.downloading >= 0 -> Unit
                                update.readyPath.isNotBlank() ->
                                    ctx.startActivity(Updater.installIntent(
                                        ctx, File(update.readyPath)))
                                else -> UpdateManager.startDownload(ctx)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(when {
                            update.downloading >= 0 -> tr(
                                "در حال دانلود… ${update.downloading}%" +
                                    if (update.speedBps > 0) " · " +
                                        String.format(java.util.Locale.US, "%.1f مگابایت/ثانیه",
                                            update.speedBps / 1048576.0)
                                    else "",
                                "Downloading… ${update.downloading}%",
                                "دادەگیرێت… ${update.downloading}%")
                            update.readyPath.isNotBlank() -> tr(
                                "نصب بروزرسانی", "Install update",
                                "دامەزراندنی نوێکردنەوە")
                            else -> tr("بروزرسانی برنامه", "Update app",
                                "نوێکردنەوەی بەرنامە")
                        })
                    }
                }
            }
        }
        }
        item(key = "theme") {
            SectionCard(tr("تم و ظاهر برنامه", "Theme & appearance", "ڕووکار"),
                themeName(themeId), open == "theme", { toggle("theme") }) {
                Text(tr("رنگ برنامه (پس‌زمینه همیشه مشکی است)",
                    "App colour (background stays black)",
                    "ڕەنگی بەرنامە (پاشبنەما هەمیشە ڕەشە)"), fontSize = 14.sp)
                // v6.1 themes ONLY: red / white / green / yellow / custom.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(
                        "red" to Color(0xFFE53935),
                        "white" to Color(0xFFF5F5F5),
                        "green" to Color(0xFF43A047),
                        "yellow" to Color(0xFFFDD835),
                        "custom" to parseHexColor(customHex, Color(0xFFE53935)),
                    ).forEach { (id, color) ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier.size(62.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .border(
                                        if (themeId == id) 2.5.dp else 1.dp,
                                        if (themeId == id) Color.White
                                        else Color.White.copy(alpha = 0.18f),
                                        RoundedCornerShape(20.dp))
                                    .background(
                                        if (id == "custom")
                                            androidx.compose.ui.graphics.Brush
                                                .sweepGradient(listOf(
                                                    Color(0xFFE53935), Color(0xFFFDD835),
                                                    Color(0xFF43A047), Color(0xFF1E88E5),
                                                    Color(0xFFE53935)))
                                        else androidx.compose.ui.graphics.Brush
                                            .verticalGradient(listOf(
                                                color, color.copy(alpha = 0.75f))))
                                    .clickable { Prefs.setStr("accent", id) },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (themeId == id) Text("✓",
                                    color = if (id == "white" || id == "yellow")
                                        Color.Black else Color.White,
                                    fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(themeName(id), fontSize = 12.sp,
                                color = if (themeId == id) accent
                                else MaterialTheme.colorScheme.onSurface
                                    .copy(alpha = 0.65f))
                        }
                    }
                }
                if (themeId == "custom") {
                    val base = parseHexColor(customHex, Color(0xFFE53935))
                    val hsv = FloatArray(3)
                    android.graphics.Color.RGBToHSV(
                        (base.red * 255).toInt(),
                        (base.green * 255).toInt(),
                        (base.blue * 255).toInt(), hsv)
                    fun setHsv(h: Float, sat: Float, v: Float) {
                        val c = android.graphics.Color.HSVToColor(
                            floatArrayOf(h, sat, v))
                        Prefs.setStr("accent_custom", hexColor(
                            android.graphics.Color.red(c),
                            android.graphics.Color.green(c),
                            android.graphics.Color.blue(c)))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(44.dp)
                            .shadow(10.dp, RoundedCornerShape(14.dp),
                                clip = false, spotColor = base)
                            .clip(RoundedCornerShape(14.dp))
                            .background(androidx.compose.ui.graphics
                                .Brush.verticalGradient(listOf(
                                    base.copy(alpha = 0.75f), base)))
                            .border(1.dp,
                                Color.White.copy(alpha = 0.35f),
                                RoundedCornerShape(14.dp)))
                        Spacer(Modifier.size(12.dp))
                        Column {
                            Text(tr("رنگ سفارشی تو",
                                "Your custom colour", "ڕەنگی تایبەتی تۆ"),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold)
                            Text(customHex.uppercase(),
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme
                                    .onSurface.copy(alpha = 0.65f))
                        }
                    }
                    // v6.13.26 (akma): Aimobix-style colour making —
                    // saturation/brightness square + rainbow hue bar
                    // with finger drag and a live preview, instead
                    // of three plain sliders.
                    val hueColor = Color(android.graphics.Color
                        .HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))
                    Box(Modifier.fillMaxWidth().height(190.dp)
                        .shadow(10.dp, RoundedCornerShape(18.dp),
                            clip = false, spotColor = base)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Brush.horizontalGradient(
                            listOf(Color.White, hueColor)))
                        .pointerInput(hsv[0]) {
                            detectDragGestures { change, _ ->
                                val sat = (change.position.x /
                                    size.width).coerceIn(0f, 1f)
                                val v = 1f - (change.position.y /
                                    size.height).coerceIn(0f, 1f)
                                setHsv(hsv[0], sat, v)
                            }
                        }
                        .pointerInput(hsv[0]) {
                            detectTapGestures { pos ->
                                setHsv(hsv[0],
                                    (pos.x / size.width)
                                        .coerceIn(0f, 1f),
                                    1f - (pos.y / size.height)
                                        .coerceIn(0f, 1f))
                            }
                        }) {
                        Box(Modifier.fillMaxSize()
                            .background(Brush.verticalGradient(
                                listOf(Color.Transparent,
                                    Color.Black))))
                        Canvas(Modifier.fillMaxSize()) {
                            val cx = hsv[1] * size.width
                            val cy = (1f - hsv[2]) * size.height
                            drawCircle(Color.White, 26f,
                                androidx.compose.ui.geometry
                                    .Offset(cx, cy),
                                style = androidx.compose.ui.graphics
                                    .drawscope.Stroke(width = 5f))
                            drawCircle(base, 20f,
                                androidx.compose.ui.geometry
                                    .Offset(cx, cy))
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(34.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(Brush.horizontalGradient(listOf(
                            Color(0xFFFF0000), Color(0xFFFFFF00),
                            Color(0xFF00FF00), Color(0xFF00FFFF),
                            Color(0xFF0000FF), Color(0xFFFF00FF),
                            Color(0xFFFF0000))))
                        .pointerInput(hsv[1], hsv[2]) {
                            detectDragGestures { change, _ ->
                                setHsv((change.position.x /
                                    size.width).coerceIn(0f, 1f) *
                                    360f, hsv[1], hsv[2])
                            }
                        }
                        .pointerInput(hsv[1], hsv[2]) {
                            detectTapGestures { pos ->
                                setHsv((pos.x / size.width)
                                    .coerceIn(0f, 1f) * 360f,
                                    hsv[1], hsv[2])
                            }
                        }) {
                        Canvas(Modifier.fillMaxSize()) {
                            val cx = hsv[0] / 360f * size.width
                            drawCircle(Color.White, 24f,
                                androidx.compose.ui.geometry.Offset(
                                    cx, size.height / 2f),
                                style = androidx.compose.ui.graphics
                                    .drawscope.Stroke(width = 5f))
                            drawCircle(hueColor, 18f,
                                androidx.compose.ui.geometry.Offset(
                                    cx, size.height / 2f))
                        }
                    }
                    // Live preview: mini home mock in chosen colour.
                    Row(Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xFF101014))
                        .border(1.dp, base.copy(alpha = 0.6f),
                            RoundedCornerShape(18.dp))
                        .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(54.dp)
                            .shadow(12.dp, CircleShape, clip = false,
                                spotColor = base)
                            .clip(CircleShape)
                            .background(Brush.verticalGradient(
                                listOf(base.copy(alpha = 0.7f),
                                    base))),
                            contentAlignment = Alignment.Center) {
                            Text("K", color = Color.White,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("KURD VPN", color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp)
                            Text(tr("پیش‌نمایش رنگ تو",
                                "Your colour preview",
                                "پێشبینی ڕەنگەکەت") +
                                " · " + customHex.uppercase(),
                                color = base, fontSize = 12.5.sp)
                        }
                        Box(Modifier.clip(RoundedCornerShape(12.dp))
                            .background(base)
                            .padding(horizontal = 14.dp,
                                vertical = 8.dp)) {
                            Text(tr("اتصال", "Connect", "پەیوەندی"),
                                color = Color.White, fontSize = 13.sp,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                }
                SwitchLine(tr("نمایش سرعت در اعلان", "Show speed in notification",
                    "خێرایی لە ئاگادارکردنەوەدا پیشان بدە"),
                    "speed_notification", true,
                    tr("سرعت دانلود و آپلود روی اعلان اتصال دیده می‌شود",
                        "Download/upload speed on the connection notification",
                        "خێرایی داگرتن و بارکردن لە ئاگادارکردنەوەکەدا دەبینرێت"))
            }
        }
        item(key = "general") {
            SectionCard(tr("تنظیمات عمومی", "General", "گشتی"),
                when (language) { "en" -> "English"; "ckb" -> "کوردی"; else -> "فارسی" },
                open == "general", { toggle("general") }) {
                Text(L("language"), fontSize = 14.sp)
                ChoiceChips(
                    listOf("fa" to "فارسی", "en" to "English", "ckb" to "کوردی سۆرانی"),
                    language,
                ) { Prefs.setStr("language", it) }
                SwitchLine(tr("بررسی خودکار به‌روزرسانی", "Auto-check for updates",
                    "پشکنینی خۆکاری نوێکردنەوە"), "auto_update_check", true,
                    tr("نسخهٔ جدید که بیاید اعلان می‌آید",
                        "You get a notification when a new version arrives",
                        "کاتێک وەشانی نوێ دێت ئاگادار دەکرێیتەوە"))
                SwitchLine(tr("رفرش خودکار آی‌پی بعد از اتصال",
                    "Auto-refresh IP after connecting",
                    "نوێکردنەوەی خۆکاری IP دوای پەیوەندی"),
                    "auto_ip_refresh", true)
                SwitchLine(tr("لرزش هنگام روشن/خاموش شدن فیلترشکن",
                    "Vibrate when the VPN turns on/off",
                    "لەرین کاتێک VPN دەکرێتەوە/دەکوژێتەوە"),
                    "vibrate_on_toggle", true,
                    tr("فقط موقع وصل‌شدن و قطع‌کردن می‌لرزد، نه جای دیگر",
                        "Only on connect and disconnect, nowhere else",
                        "تەنیا کاتی پەیوەندی و بڕین دەلەرێت"))
                SwitchLine(tr("حالت صرفه‌جویی اینترنت",
                    "Data saver mode", "دۆخی پاشەکەوتکردنی ئینتەرنێت"),
                    "data_saver", false,
                    tr("تست نت با حجم کمتر انجام می‌شود (۲ مگابایت به جای ۸) تا اینترنتت کمتر مصرف شود؛ سرعت اتصال خود فیلترشکن عوض نمی‌شود",
                        "Net test uses less data (2 MB instead of 8); VPN speed itself is unchanged",
                        "تاقیکردنەوەی خێرایی بە قەبارەی کەمتر دەکرێت"))
            }
        }
        item(key = "usage") {
            val day = java.text.SimpleDateFormat("yyyyMMdd",
                java.util.Locale.US).format(java.util.Date())
            val d = Prefs.long("usage_${day}_down", 0L)
            val u = Prefs.long("usage_${day}_up", 0L)
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement =
                    Arrangement.spacedBy(6.dp)) {
                    Text(tr("حجم مصرف امروز از فیلترشکن",
                        "Today's VPN data usage",
                        "قەبارەی بەکارهێنانی ئەمڕۆ"),
                        fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text("↓ " + tr("دانلود: ", "Download: ",
                            "داگرتن: ") + fmtBytes(d) +
                        "    ↑ " + tr("آپلود: ", "Upload: ",
                            "بارکردن: ") + fmtBytes(u),
                        fontSize = 14.sp)
                    Box(Modifier.fillMaxWidth().height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.White.copy(alpha = 0.10f))) {
                        Box(Modifier.fillMaxWidth(
                            ((d + u).toFloat() / (1024f * 1024f * 1024f))
                                .coerceIn(0.02f, 1f)).height(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Brush.horizontalGradient(
                                listOf(Color(0xFFB71C1C), Color(0xFFFF5252)))))
                    }
                    Text(tr("فقط ترافیکی که از داخل فیلترشکن رد شده؛ " +
                            "از امروز شروع به شمردن می‌کند.",
                            "Only traffic through the VPN; counting " +
                            "starts today.",
                            "تەنیا ئەو هاتوچۆیەی بە VPNدا ڕۆیشتووە."),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.65f))
                }
            }
        }
        item(key = "conn") {
            SectionCard(tr("اتصال", "Connection", "پەیوەندی"),
                if (prefBool("proxy_only", false)) tr("پروکسی", "Proxy", "پرۆکسی")
                else tr("تونل کامل", "Full tunnel", "تونێلی تەواو"),
                open == "conn", { toggle("conn") }) {
                SwitchLine(tr("قطع اضطراری (Kill Switch)", "Kill switch",
                    "بڕینی ناچاری"), "kill_switch", false,
                    tr("اگر VPN قطع شود اینترنت گوشی کامل قطع می‌ماند تا هیچ " +
                        "برنامه‌ای بدون VPN وصل نشود؛ با وصل‌کردن دوبارهٔ VPN " +
                        "اینترنت برمی‌گردد",
                        "If the VPN drops, the phone stays offline until you " +
                            "connect again, so nothing leaks outside the VPN",
                        "ئەگەر VPN ببڕێت ئینتەرنێت دەبڕێت تا دووبارە پەیوەست دەبیت"))
                var showProxyWarn by remember { mutableStateOf(false) }
                val proxyOn = prefBool("proxy_only", false)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(L("proxy_mode"), fontSize = 15.sp)
                        Text(tr("هشدار: کلید VPN نمی‌آید و برنامه‌ها از آن رد " +
                            "نمی‌شوند؛ فقط برنامه‌ای که خودش پروکسی 127.0.0.1 را " +
                            "بگیرد کار می‌کند. پیش‌فرض و درست برای گوشی: خاموش " +
                            "(تونل کامل).",
                            "Warning: no VPN key appears and apps do not go " +
                                "through it; only an app using the 127.0.0.1 proxy " +
                                "itself works. Correct default: off (full tunnel).",
                            "ئاگاداری: کلیلی VPN نایەت و بەرنامەکان پێیدا ناڕۆن؛ " +
                                "باشترە کوژاوە بێت (تونێلی تەواو)."),
                            fontSize = 12.sp, color = Color(0xFFFFC107))
                    }
                    Switch(proxyOn, { on ->
                        if (on) showProxyWarn = true
                        else Prefs.setBool("proxy_only", false)
                    })
                }
                if (showProxyWarn) {
                    AlertDialog(
                        onDismissRequest = { showProxyWarn = false },
                        title = { Text(tr("حالت پروکسی؟", "Proxy mode?",
                            "دۆخی پرۆکسی؟")) },
                        text = { Text(tr("در این حالت کلید VPN بالای گوشی نمی‌آید " +
                            "و برنامه‌ها از پروکسی رد نمی‌شوند؛ اینترنت گوشی عوض " +
                            "نمی‌شود. مطمئنی؟",
                            "No VPN key appears and apps do not use the proxy; " +
                                "your connection does not change. Sure?",
                            "کلیلی VPN نایەت و ئینتەرنێتەکەت ناگۆڕێت. دڵنیایت؟")) },
                        confirmButton = {
                            Button(onClick = {
                                Prefs.setBool("proxy_only", true)
                                showProxyWarn = false
                            }) { Text(tr("بله، پروکسی", "Yes, proxy", "بەڵێ، پرۆکسی")) }
                        },
                        dismissButton = {
                            OutlinedButton(onClick = { showProxyWarn = false }) {
                                Text(tr("نه، تونل کامل", "No, full tunnel",
                                    "نەخێر، تونێلی تەواو"))
                            }
                        },
                    )
                }
                SwitchLine(tr("اشتراک با شبکهٔ محلی (LAN)", "Share on local network (LAN)",
                    "هاوبەشکردن لە تۆڕی ناوخۆیی"), "lan_share", false,
                    tr("هشدار: هر کس در شبکهٔ تو به پروکسی دسترسی دارد",
                        "Warning: anyone on your network can use the proxy",
                        "ئاگاداری: هەرکەس لە تۆڕەکەتدا دەتوانێت پرۆکسییەکە بەکاربهێنێت"))
                // v6.13.0 (akma): share the VPN itself over the
                // phone hotspot/USB, no root. Different from LAN
                // share above (that one is only a proxy other
                // devices must be set to use).
                SwitchLine(tr("اشتراک VPN با هات‌اسپات و USB",
                    "Share VPN via hotspot & USB",
                    "هاوبەشکردنی VPN بە هۆتسپۆت و USB"),
                    "hotspot_share", false,
                    tr("دستگاه وصل‌شده به هات‌اسپات گوشی از تونل تو رد می‌شود و روی آن چیزی تنظیم نمی‌شود. فقط وقتی VPN وصل است کار می‌کند. ⚠️ هر کس به هات‌اسپات تو وصل شود از اینترنت و آی‌پی تو استفاده می‌کند؛ رمز هات‌اسپات را قوی بگذار و به غریبه نده.",
                        "Devices on your hotspot use your tunnel, nothing to set on them. Works only while the VPN is connected. Warning: anyone on your hotspot uses your connection and IP.",
                        "ئامێرەکانی هۆتسپۆتەکەت لە تونێلەکەت دەڕۆن. ئاگاداری: هەرکەس پەیوەست بێت ئینتەرنێت و IPی تۆ بەکاردەهێنێت."))
                if (prefBool("hotspot_share", false)) {
                    val sdk = android.os.Build.VERSION.SDK_INT
                    Text(
                        if (sdk >= 31)
                            "راهنما (یک بار تنظیم، اندروید 12 به بالا):\n" +
                            "1) اول با یک پروتکل وصل شو.\n" +
                            "2) دکمهٔ زیر را بزن، روی KURD VPN بزن و «VPN همیشه روشن» و «مسدودکردن اتصال بدون VPN» را روشن کن.\n" +
                            "3) هات‌اسپات یا اشتراک USB گوشی را روشن کن و دستگاه دیگر را وصل کن؛ روی آن چیزی تنظیم نکن.\n" +
                            "4) روی دستگاه دیگر آی‌پی را چک کن؛ باید آی‌پی VPN دیده شود. اگر آی‌پی واقعی خودت دیده شد، گوشی‌ات این روش را پشتیبانی نمی‌کند؛ آن وقت از «اشتراک با شبکهٔ محلی (LAN)» بالا استفاده کن و پروکسی را روی دستگاه دیگر تنظیم کن."
                        else
                            "⚠️ اندروید گوشی‌ات قدیمی‌تر از 12 است؛ اشتراک مستقیم VPN از هات‌اسپات روی آن پشتیبانی نمی‌شود. از «اشتراک با شبکهٔ محلی (LAN)» بالا استفاده کن و پروکسی را روی دستگاه دیگر تنظیم کن.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.8f))
                    OutlinedButton(onClick = {
                        try {
                            ctx.startActivity(Intent(
                                android.provider.Settings
                                    .ACTION_VPN_SETTINGS))
                        } catch (_: Throwable) {
                            toast(ctx, "تنظیمات VPN گوشی باز نشد؛ " +
                                "از تنظیمات گوشی، بخش VPN را باز کن.")
                        }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(tr("باز کردن تنظیمات VPN گوشی",
                            "Open phone VPN settings",
                            "کردنەوەی ڕێکخستنی VPN"))
                    }
                }
                TextLine(tr("پورت محلی", "Local port", "پۆرتی ناوخۆیی"),
                    "local_port", "10808", numeric = true)
                Text(L("scan"), fontSize = 14.sp)
                ChoiceChips(
                    listOf("turbo" to tr("توربو", "Turbo", "تۆربۆ"),
                        "balanced" to L("balanced"),
                        "thorough" to tr("کامل", "Thorough", "تەواو"),
                        "verified" to tr("مطمئن", "Verified", "دڵنیا"),
                        "ironclad" to tr("آهنین", "Ironclad", "ئاسنین")),
                    prefStr("scan_mode", "balanced"),
                ) { Prefs.setStr("scan_mode", it) }
                SwitchLine(tr("مسیریابی هوشمند ایران", "Smart Iran routing",
                    "ڕێڕەوی زیرەکی ئێران"), "smart_iran", false,
                    tr("سایت‌های .ir مستقیم، بقیه از تونل (روش‌های Xray)",
                        ".ir sites direct, the rest through the tunnel (Xray)",
                        "ماڵپەڕەکانی .ir ڕاستەوخۆ، ئەوانی تر لە تونێلەوە"))
                Text(tr("کشور خروجی وارپ اجباری نمی‌شود و اتصال مجدد سریع هسته " +
                    "خاموش است؛ هر دو اتصال را گیر می‌انداختند.",
                    "The WARP exit country is never forced and fast core " +
                        "reconnect stays off; both used to stall connections.",
                    "وڵاتی دەرچوونی وارپ ناچار ناکرێت."),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
            }
        }
        item(key = "split") {
            SectionCard(tr("تقسیم تونل (اپ‌ها)", "Split tunnel (apps)",
                "دابەشکردنی تونێل"),
                if (splitOn) tr("${Prefs.strSet("split_bypass").size} انتخاب‌شده",
                    "${Prefs.strSet("split_bypass").size} selected",
                    "${Prefs.strSet("split_bypass").size} هەڵبژێردراو")
                else tr("خاموش", "Off", "کوژاوە"),
                open == "split", { toggle("split") }) {
                SwitchLine(tr("تقسیم تونل", "Split tunnel", "دابەشکردنی تونێل"),
                    "split_enabled", false,
                    tr("روی همهٔ پروتکل‌ها اعمال می‌شود",
                        "Applies to every protocol",
                        "لەسەر هەموو پڕۆتۆکۆڵەکان جێبەجێ دەبێت"))
                Text(tr("حالت تقسیم", "Split mode", "دۆخی دابەشکردن"),
                    fontSize = 14.sp)
                ChoiceChips(
                    listOf("exclude" to tr("همه جز انتخاب‌شده‌ها",
                        "All except selected", "هەموو جگە لە هەڵبژێردراوەکان"),
                        "only" to tr("فقط انتخاب‌شده‌ها", "Only selected",
                            "تەنیا هەڵبژێردراوەکان")),
                    prefStr("split_mode", "exclude"),
                ) { Prefs.setStr("split_mode", it) }
                Button(onClick = { openSub("split") },
                    modifier = Modifier.fillMaxWidth()) {
                    Text(tr("انتخاب برنامه‌ها", "Choose apps", "هەڵبژاردنی بەرنامەکان"))
                }
            }
        }
        // v6.9.0 (akma): Cloudflare account section removed from app
        // settings; no panel/token section remains.
        item(key = "log") {
            SectionCard(tr("گزارش زنده (Log)", "Live log", "لۆگی زیندوو"),
                "${LogStore.appCount()}", open == "log", { toggle("log") }) {
                OutlinedButton(onClick = { openSub("log") }) {
                    Text(tr("باز کردن گزارش", "Open log", "کردنەوەی لۆگ"))
                }
            }
        }
        item(key = "about") {
            SectionCard(tr("درباره", "About", "دەربارە"), BuildConfig.VERSION_NAME,
                open == "about", { toggle("about") }) {
                Text("${L("version")}: ${BuildConfig.VERSION_NAME} " +
                    "(${BuildConfig.VERSION_CODE})", fontSize = 14.sp)
                Text("هەر بژی کورد", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    color = accent)
                Text(tr("هسته‌های متن‌باز: aether و Xray و sing-box و " +
                    "hev-socks5-tunnel و Geph و Lantern Radiance و " +
                    "Tor از سورس یا نسخهٔ رسمی خودشان ساخته " +
                    "شده‌اند. مجوزها: sing-box و Radiance ‏GPL-3.0، " +
                    "‏Geph ‏MPL-2.0. سورس: " +
                    "github.com/SagerNet/sing-box و " +
                    "github.com/getlantern/radiance و " +
                    "github.com/geph-official/geph5",
                    "Open-source cores: aether, Xray, sing-box, " +
                        "hev-socks5-tunnel, Geph, Lantern Radiance " +
                        "and Tor, built from their official source " +
                        "or releases. Licenses: sing-box and " +
                        "Radiance GPL-3.0, Geph MPL-2.0. Source: " +
                        "github.com/SagerNet/sing-box, " +
                        "github.com/getlantern/radiance, " +
                        "github.com/geph-official/geph5",
                    "ناوکە کراوەکان: aether و Xray و sing-box لە بڵاوکراوەی " +
                        "فەرمی خۆیان وەرگیراون."),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

/** v6.13.14 (akma): share by QR — a config or the app settings
 *  (theme/language only, never account keys) as a QR a friend can
 *  scan/import. Private configs warn first; account keys
 *  (Geph/FreeSocks) are never put in a QR by default. */
fun qrBitmap(text: String, sizePx: Int = 720): android.graphics.Bitmap? =
    try {
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
            text, com.google.zxing.BarcodeFormat.QR_CODE, sizePx, sizePx,
            mapOf(com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8",
                com.google.zxing.EncodeHintType.MARGIN to 2))
        val bmp = android.graphics.Bitmap.createBitmap(
            sizePx, sizePx, android.graphics.Bitmap.Config.RGB_565)
        for (x in 0 until sizePx) for (y in 0 until sizePx)
            bmp.setPixel(x, y, if (matrix[x, y])
                android.graphics.Color.BLACK
                else android.graphics.Color.WHITE)
        bmp
    } catch (_: Throwable) { null }

/** v6.13.26 (akma): QR share lives ONLY where configs live —
 *  v2kurd, Aether config-making and config protocols. Not in
 *  general Settings. Private-config warning first; account
 *  keys (Geph/FreeSocks) never go in a QR. */
@Composable
fun QrShareButton(configText: () -> String?) {
    var pending by remember { mutableStateOf<String?>(null) }
    var shown by remember { mutableStateOf<String?>(null) }
    OutlinedButton(onClick = {
        pending = configText()?.trim().orEmpty()
    }, modifier = Modifier.fillMaxWidth()) {
        Text(tr("اشتراک کانفیگ با QR", "Share config by QR",
            "هاوبەشکردنی کانفیگ بە QR"))
    }
    pending?.let { cfg ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(tr("هشدار", "Warning", "ئاگاداری")) },
            text = { Text(if (cfg.isBlank())
                tr("کانفیگ ذخیره‌شده‌ای برای اشتراک نیست؛ اول " +
                    "کانفیگ را ثبت کن.",
                    "No saved config to share yet.",
                    "کانفیگێکی هەڵگیراو نییە بۆ هاوبەشکردن.")
                else tr("این QR کانفیگ خصوصی توست. هر کس اسکنش " +
                    "کند می‌تواند از آن استفاده کند و سرورش را " +
                    "می‌بیند. فقط به آدم مطمئن نشان بده.",
                    "This QR is your private config. Anyone who " +
                    "scans it can use it. Show it only to someone " +
                    "you trust.",
                    "ئەم QRە کانفیگی تایبەتی تۆیە.")) },
            confirmButton = {
                if (cfg.isNotBlank()) Button(onClick = {
                    shown = cfg; pending = null
                }) { Text(tr("نشان بده", "Show", "پیشانی بدە")) }
            },
            dismissButton = {
                OutlinedButton(onClick = { pending = null }) {
                    Text(tr("لغو", "Cancel", "هەڵوەشاندنەوە"))
                }
            },
        )
    }
    shown?.let { text ->
        AlertDialog(
            onDismissRequest = { shown = null },
            title = { Text(tr("اشتراک با QR", "Share by QR",
                "هاوبەشکردن بە QR")) },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val bmp = remember(text) { qrBitmap(text) }
                    if (bmp != null) Image(bmp.asImageBitmap(),
                        contentDescription = "QR",
                        modifier = Modifier.size(260.dp))
                    else Text(tr("QR ساخته نشد؛ متن خیلی طولانی است.",
                        "QR could not be made; text too long.",
                        "QR دروست نەبوو."))
                    Text(tr("دوستت با دوربین یا قسمت کانفیگ برنامه " +
                            "اسکنش کند.",
                            "Your friend scans it with the camera or " +
                            "the app config section.",
                            "هاوڕێکەت بە کامێرا سکانی دەکات."),
                        fontSize = 12.5.sp)
                }
            },
            confirmButton = {
                Button(onClick = { shown = null }) {
                    Text(tr("بستن", "Close", "داخستن")) }
            },
        )
    }
}

@Composable
fun LogScreen(back: () -> Unit, methodId: String = "") {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { LogStore.flush() }
    val lines by LogStore.flow.collectAsState()
    var filter by remember { mutableStateOf("ALL") }
    var showSimple by remember { mutableStateOf(false) }
    val shown = remember(lines, filter, methodId) {
        lines.filter {
            // v6.11.19: Settings log = app log only (method="");
            // a protocol log shows only that protocol's lines.
            (if (methodId.isBlank()) it.method.isBlank()
             else it.method == methodId) &&
                (filter == "ALL" || it.tag == filter ||
                    (filter == "ERROR" && it.level == "error"))
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ScreenHeader(
            if (methodId.isBlank()) L("log")
            else tr("لاگ ", "Log: ", "لۆگی ") +
                methodName(Methods.byId(methodId)), back)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ALL" to tr("همه", "All", "هەموو"),
                "ERROR" to tr("خطاها", "Errors", "هەڵەکان"), "APP" to "APP",
                "VPN" to "VPN", "NET" to "NET").forEach { (id, label) ->
                val sel = filter == id
                Box(Modifier.clip(RoundedCornerShape(10.dp))
                    .background(if (sel) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
                    .clickable { filter = id }
                    .padding(horizontal = 10.dp, vertical = 6.dp)) {
                    Text(label, fontSize = 12.sp,
                        color = if (sel) Color.White
                        else MaterialTheme.colorScheme.onBackground)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch(Dispatchers.IO) {
                    val text = LogStore.dump(filter, methodId, appOnly = methodId.isBlank())
                    withContext(Dispatchers.Main) {
                        val cm = ctx.getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText("kurd-log", text))
                        toast(ctx, "کپی شد ✅")
                    }
                }
            }) { Text(L("copy")) }
            Button(onClick = { showSimple = true }) {
                Text(tr("توضیح ساده", "Simple explanation",
                    "ڕوونکردنەوەی سادە"))
            }
            Button(onClick = {
                if (methodId.isBlank()) LogStore.clearApp()
                else LogStore.clearMethod(methodId)
            }) { Text(L("clear")) }
            Button(onClick = {
                scope.launch(Dispatchers.IO) {
                    try {
                        val file = File(ctx.cacheDir, "kurd-vpn-log.txt")
                        file.writeText(LogStore.dump(filter, methodId, appOnly = methodId.isBlank()))
                        val uri = FileProvider.getUriForFile(
                            ctx, ctx.packageName + ".files", file)
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        withContext(Dispatchers.Main) {
                            ctx.startActivity(Intent.createChooser(intent, L("export")))
                        }
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) { toast(ctx, "خطا: ${e.message}") }
                    }
                }
            }) { Text(L("export")) }
        }
        if (showSimple) {
            val logText = shown.joinToString("\n") { it.text }
            val findings = com.kurd.vpn.core.Diagnose.fromLog(
                logText,
                if (methodId.isBlank()) "برنامه"
                else methodName(Methods.byId(methodId)))
            AlertDialog(
                onDismissRequest = { showSimple = false },
                title = { Text(tr("توضیح سادهٔ لاگ",
                    "Log in simple words", "لۆگ بە زمانی سادە")) },
                text = {
                    Column(verticalArrangement =
                        Arrangement.spacedBy(8.dp)) {
                        if (findings.isEmpty()) Text(tr(
                            "در این لاگ مشکل مشخصی دیده نمی‌شود؛ " +
                                "اگر وصل نشدی، لاگ همان پروتکل را " +
                                "باز کن و دوباره «توضیح ساده» را بزن.",
                            "No clear problem in this log.",
                            "کێشەیەکی ڕوون لەم لۆگەدا نییە."),
                            fontSize = 14.sp)
                        findings.forEach { f ->
                            Text("علت: " + f.cause, fontSize = 14.sp)
                            Text("راه حل: " + f.fix, fontSize = 14.sp,
                                color = Color(0xFF69F0AE))
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = { showSimple = false }) {
                        Text(tr("بستن", "Close", "داخستن"))
                    }
                },
            )
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(shown, key = { it.id }) { line ->
                Text("${line.time} [${line.tag}] ${line.text}", fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (line.level == "error") Color(0xFFE53935)
                    else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f))
            }
            item(key = "foot") { Spacer(Modifier.height(16.dp)) }
        }
    }
}

data class AppEntry(val label: String, val pkg: String, val iranian: Boolean)

@Composable
fun SplitScreen(back: () -> Unit) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    val bypassFlow by Prefs.flow("split_bypass").collectAsState()
    @Suppress("UNCHECKED_CAST")
    val bypass = (bypassFlow as? Set<String>) ?: Prefs.strSet("split_bypass")
    val mode = prefStr("split_mode", "exclude")
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            val irHints = listOf(".ir", "ir.", "bank", "mellat", "melli", "saderat",
                "tejarat", "parsian", "pasargad", "snapp", "digikala", "aparat",
                "rubika", "eitaa", "bale", "soroush", "divar", "shaparak", "sepah",
                "refah", "maskan")
            pm.getInstalledApplications(0)
                .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                .map {
                    AppEntry(
                        pm.getApplicationLabel(it).toString(), it.packageName,
                        irHints.any { h -> it.packageName.contains(h, true) },
                    )
                }
                .sortedWith(compareByDescending<AppEntry> { it.iranian }
                    .thenBy { it.label.lowercase() })
        }
        loaded = true
    }
    val shown = remember(apps, query) {
        apps.filter {
            query.isBlank() || it.label.contains(query, true) ||
                it.pkg.contains(query, true)
        }
    }
    fun setBypass(next: Set<String>) {
        Prefs.setStrSet("split_bypass", next)
        if (next.isNotEmpty()) Prefs.setBool("split_enabled", true)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ScreenHeader(L("split"), back)
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchLine(tr("تقسیم تونل", "Split tunnel", "دابەشکردنی تونێل"),
                    "split_enabled", false,
                    if (mode == "only")
                        tr("فقط برنامه‌های تیک‌خورده از VPN رد می‌شوند؛ بقیه مستقیم‌اند.",
                            "Only ticked apps go through the VPN; the rest are direct.",
                            "تەنیا بەرنامە هەڵبژێردراوەکان لە VPN دەڕۆن.")
                    else
                        tr("برنامه‌های تیک‌خورده از VPN رد نمی‌شوند و مستقیم وصل می‌شوند؛ بقیه از تونل می‌روند.",
                            "Ticked apps bypass the VPN and connect directly; the rest use the tunnel.",
                            "بەرنامە هەڵبژێردراوەکان لە VPN ناڕۆن و ڕاستەوخۆ پەیوەست دەبن."))
                ChoiceChips(
                    listOf("exclude" to tr("همه جز انتخاب‌شده‌ها",
                        "All except selected", "هەموو جگە لە هەڵبژێردراوەکان"),
                        "only" to tr("فقط انتخاب‌شده‌ها", "Only selected",
                            "تەنیا هەڵبژێردراوەکان")),
                    mode,
                ) { Prefs.setStr("split_mode", it) }
                Text(
                    tr("${bypass.size} برنامه انتخاب شده از ${apps.size} برنامه",
                        "${bypass.size} of ${apps.size} apps selected",
                        "${bypass.size} لە ${apps.size} بەرنامە هەڵبژێردراوە"),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
            label = { Text(L("search")) }, singleLine = true)
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { setBypass(bypass + shown.map { it.pkg }) },
                modifier = Modifier.weight(1f),
            ) {
                Text(tr("انتخاب همه", "Select all", "هەمووی هەڵبژێرە"),
                    fontSize = 13.sp, maxLines = 1, softWrap = false)
            }
            OutlinedButton(
                onClick = { setBypass(bypass - shown.map { it.pkg }.toSet()) },
                modifier = Modifier.weight(1f),
            ) {
                Text(tr("هیچ‌کدام", "Select none", "هیچیان"),
                    fontSize = 13.sp, maxLines = 1, softWrap = false)
            }
            Button(
                onClick = {
                    setBypass(bypass + apps.filter { it.iranian }.map { it.pkg })
                },
                modifier = Modifier.weight(1.15f),
            ) {
                Text(tr("اپ‌های ایرانی 🇮🇷", "Iranian apps 🇮🇷",
                    "بەرنامە ئێرانییەکان 🇮🇷"),
                    fontSize = 13.sp, maxLines = 1, softWrap = false)
            }
        }
        Spacer(Modifier.height(10.dp))
        if (!loaded) {
            Text(tr("در حال خواندن برنامه‌ها…", "Loading apps…",
                "بەرنامەکان دەخوێنرێنەوە…"), fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
        } else if (shown.isEmpty()) {
            Text(tr("برنامه‌ای با این اسم پیدا نشد.", "No app matches that name.",
                "بەرنامەیەک بەو ناوە نەدۆزرایەوە."), fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(shown, key = { it.pkg }) { app ->
                val on = app.pkg in bypass
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable {
                            setBypass(if (on) bypass - app.pkg else bypass + app.pkg)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape)
                            .background(
                                if (on) MaterialTheme.colorScheme.primary
                                    .copy(alpha = 0.22f)
                                else MaterialTheme.colorScheme.onSurface
                                    .copy(alpha = 0.10f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(app.label.trim().firstOrNull()?.uppercase() ?: "?",
                            fontWeight = FontWeight.Bold, fontSize = 16.sp,
                            color = if (on) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface)
                    }
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text((if (app.iranian) "🇮🇷 " else "") + app.label,
                            fontSize = 15.sp, maxLines = 1)
                        Text(app.pkg, fontSize = 11.sp, maxLines = 1,
                            color = MaterialTheme.colorScheme.onBackground
                                .copy(alpha = 0.55f))
                    }
                    Switch(on, { checked ->
                        setBypass(if (checked) bypass + app.pkg else bypass - app.pkg)
                    })
                }
            }
            item(key = "foot") { Spacer(Modifier.height(16.dp)) }
        }
    }
}

