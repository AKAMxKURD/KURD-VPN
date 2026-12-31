package com.kurd.vpn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.UpdateManager
import com.kurd.vpn.core.V2Settings
import com.kurd.vpn.core.Updater
import com.kurd.vpn.ui.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun SectionCard(
    title: String,
    value: String,
    open: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { onToggle() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    Modifier.weight(1f),
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                if (value.isNotBlank()) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) { Text(value, fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.86f)) }
                    Spacer(Modifier.size(8.dp))
                }
                if (open) KurdIconChevronDown(accent, 15.dp)
                else if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 14.dp)
                else KurdIconChevronRight(KurdColors.TextDim, 14.dp)
            }
            if (open) content()
        }
    }
}

@Composable
internal fun SwitchLine(title: String, key: String, def: Boolean = false, sub: String = "") {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = Color.White)
            if (sub.isNotBlank()) {
                Text(sub, fontSize = 11.5.sp, color = KurdColors.TextDim, lineHeight = 16.sp)
            }
        }
        KurdSwitch(
            checked = prefBool(key, def),
            onCheckedChange = { Prefs.setBool(key, it) },
            accent = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
internal fun TextLine(title: String, key: String, def: String, numeric: Boolean = false) {
    var value by remember(key) {
        mutableStateOf(
            if (numeric) Prefs.int(key, def.toIntOrNull() ?: 0).toString()
            else Prefs.str(key, def)
        )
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
        Text(title, fontSize = 13.5.sp, color = Color.White)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            OutlinedTextField(
                value,
                { v ->
                    value = v
                    if (numeric) {
                        v.trim().toIntOrNull()?.let { n ->
                            val ok = key != "local_port" || n in 1024..65520
                            if (ok) Prefs.setInt(key, n)
                        }
                    } else {
                        Prefs.setStr(key, v)
                    }
                },
                Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
            )
        }
    }
}

@Composable
private fun MtuGeneralField() {
    var mtuText by remember { mutableStateOf(com.kurd.vpn.core.Prefs.str("mtu_general", "")) }
    OutlinedTextField(
        value = mtuText,
        onValueChange = { v ->
            val clean = v.filter { it.isDigit() }.take(4)
            mtuText = clean
            com.kurd.vpn.core.Prefs.setStr("mtu_general", clean)
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(tr(
            "MTU (خالی = خودکار، مثلاً 1280)",
            "MTU (empty = auto, e.g. 1280)",
            "MTU (بەتاڵ = خۆکار)")) },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(accent: Color, openSub: (String) -> Unit, back: () -> Unit = {}) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf("") }
    var hotspotExpanded by remember { mutableStateOf(false) }
    var themeOpen by remember { mutableStateOf(false) }
    var langOpen by remember { mutableStateOf(false) }
    val update by UpdateManager.state.collectAsState()
    LaunchedEffect(Unit) { UpdateManager.checkQuiet(ctx) }

    val themeId = effectiveTheme(prefStr("accent", "red"))
    val customHex = prefStr("accent_custom", "#D91A32")
    val language = prefStr("language", "fa")
    val splitOn = prefBool("split_enabled", false)
    val hotspotOn = prefBool("hotspot_share", false)

    fun toggle(id: String) { open = if (open == id) "" else id }

    LazyColumn(
        state = SectionScroll.settings,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "head") {
            KurdPageHeader(
                title = L("settings"),
                accent = accent,
                onBack = back,
                showBack = false,
            )
        }


        // App update card at the VERY TOP of Settings, only when an update really exists
        if (update.info != null || update.downloading >= 0 ||
            update.readyPath.isNotBlank()) item(key = "update") {
            GlassCard(Modifier.fillMaxWidth(), horizontalPaddingDp = 16.dp, verticalPaddingDp = 14.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        KurdRedIconBox(46.dp, accent) {
                            KurdIconDownload(if (isLightColor(accent)) Color(0xFF141414) else Color.White, 23.dp)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(tr("بروزرسانی برنامه", "App update", "نوێکردنەوەی بەرنامە"), fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text("${tr("نسخه", "Version", "وەشان")} ${BuildConfig.VERSION_NAME}", fontSize = 12.sp, color = KurdColors.TextDim)
                            }
                        }
                    }
                    if (update.status.isNotBlank()) {
                        Text(update.status, fontSize = 12.sp, color = Color.White.copy(alpha = 0.85f))
                    }
                    KurdRedButton(
                        text = when {
                            update.downloading >= 0 -> {
                                val spd = if (update.speedBps > 0L) " · ${String.format(Locale.US, "%.1f", update.speedBps / 1048576.0)} MB/s" else ""
                                if (update.paused) "${tr("ادامه دانلود", "Resume download", "بەردەوامبوون")} ${update.downloading}%"
                                else "${tr("توقف دانلود", "Pause download", "وەستاندن")} · ${update.downloading}%$spd"
                            }
                            update.readyPath.isNotBlank() -> tr("نصب بروزرسانی", "Install update", "دامەزراندنی نوێکردنەوە")
                            update.info != null -> tr("دانلود بروزرسانی", "Download update", "داگرتنی نوێکردنەوە")
                            else -> tr("بررسی بروزرسانی", "Check for updates", "پشکنینی نوێکردنەوە")
                        },
                        enabled = true,
                        heightDp = 48.dp,
                        accent = accent,
                    ) {
                        when {
                            update.downloading >= 0 ->
                                if (update.paused)
                                    UpdateManager.startDownload(ctx)
                                else UpdateManager.pauseDownload(ctx)
                            update.readyPath.isNotBlank() -> ctx.startActivity(Updater.installIntent(ctx, File(update.readyPath)))
                            update.info != null -> UpdateManager.startDownload(ctx)
                            else -> {
                                UpdateManager.checkQuiet(ctx)
                                toast(ctx, tr("در حال بررسی نسخه جدید...", "Checking for updates...", "پشکنینی وەشانی نوێ..."))
                            }
                        }
                    }
                }
            }
        }

        item(key = "helpchip") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHelpChipCombined(listOf("settings", "update"))
            }
        }

        item(key = "cache") {
            val cacheAuto = prefBool("cache_auto_clean", true)
            var cacheMsg by remember { mutableStateOf("") }
            fun cacheSize(): Long = try {
                ctx.cacheDir.walkTopDown()
                    .filter { it.isFile }.sumOf { it.length() }
            } catch (_: Throwable) { 0L }
            var cacheBytes by remember { mutableStateOf(cacheSize()) }
            LaunchedEffect(cacheAuto) {
                if (cacheAuto && cacheSize() > 200_000_000L) {
                    try { ctx.cacheDir.deleteRecursively() }
                    catch (_: Throwable) {}
                    cacheBytes = cacheSize()
                    cacheMsg = tr("کش خودکار پاک شد",
                        "Cache auto-cleaned", "کاش خۆکار پاک کرایەوە")
                }
            }
            GlassCard(Modifier.fillMaxWidth(),
                horizontalPaddingDp = 16.dp,
                verticalPaddingDp = 14.dp) {
                Column(verticalArrangement =
                    Arrangement.spacedBy(10.dp)) {
                    Text(tr("مدیریت کش", "Cache management",
                        "بەڕێوەبردنی کاش"),
                        fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        color = Color.White)
                    Text(tr("حجم کش: ", "Cache size: ", "قەبارەی کاش: ") +
                        String.format(Locale.US, "%.1f MB",
                            cacheBytes / 1048576.0),
                        fontSize = 13.sp, color = KurdColors.TextDim)
                    Row(verticalAlignment =
                        Alignment.CenterVertically) {
                        Text(tr("پاک‌سازی خودکار وقتی از 200 مگ گذشت",
                            "Auto-clean over 200 MB",
                            "پاککردنەوەی خۆکار"),
                            Modifier.weight(1f), fontSize = 14.sp)
                        KurdSwitch(checked = cacheAuto,
                            onCheckedChange = {
                                Prefs.setBool("cache_auto_clean", it) },
                            accent = accent)
                    }
                    OutlinedButton(onClick = {
                        try { ctx.cacheDir.deleteRecursively() }
                        catch (_: Throwable) {}
                        cacheBytes = cacheSize()
                        cacheMsg = tr("کش پاک شد", "Cache cleaned",
                            "کاش پاک کرایەوە")
                    }) { Text(tr("پاک کردن کش الان",
                        "Clean cache now", "ئێستا کاش پاک بکە")) }
                    if (cacheMsg.isNotBlank())
                        Text(cacheMsg, fontSize = 13.sp)
                }
            }
        }

        // 1. Theme & appearance (exact match to reference: palette icon + 4 glowing rounded squares + "+ سفارشی" pill)
        item(key = "theme") {
            GlassCard(Modifier.fillMaxWidth(), horizontalPaddingDp = 16.dp, verticalPaddingDp = 14.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clickable { themeOpen = !themeOpen },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            tr("تم و ظاهر برنامه", "Theme & appearance", "ڕووکار و ڕەنگ"),
                            Modifier.weight(1f),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        KurdIconPalette(KurdColors.TextDim, 17.dp)
                        if (themeOpen) KurdIconChevronDown(accent, 15.dp)
                        else if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 14.dp)
                        else KurdIconChevronRight(KurdColors.TextDim, 14.dp)
                    }
                    if (themeOpen) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val customSel = themeId == "custom"
                        Box(
                            Modifier
                                .height(42.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (customSel) parseHexColor(customHex, accent).copy(alpha = 0.25f)
                                    else Color(0xFF1A1214)
                                )
                                .border(
                                    if (customSel) 1.5.dp else 1.dp,
                                    if (customSel) Color.White else Color.White.copy(alpha = 0.34f),
                                    RoundedCornerShape(14.dp),
                                )
                                .clickable { Prefs.setStr("accent", "custom") }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                tr("+ سفارشی", "+ Custom", "+ تایبەت"),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                            )
                        }
                        listOf(
                            "red" to Color(0xFFD91A32),
                            "white" to Color(0xFFFFFFFF),
                            "green" to Color(0xFF0E7446),
                            "yellow" to Color(0xFF9C6D14),
                        ).forEach { (id, color) ->
                            val sel = themeId == id
                            val shape = RoundedCornerShape(16.dp)
                            Box(
                                Modifier
                                    .size(54.dp)
                                    .shadow(
                                        if (sel) 16.dp else 10.dp,
                                        shape,
                                        clip = false,
                                        spotColor = color.copy(alpha = if (sel) 0.90f else 0.50f),
                                    )
                                    .clip(shape)
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(
                                                lerp(color, Color.White, if (id == "white") 0.05f else 0.16f),
                                                color,
                                                lerp(color, Color.Black, if (id == "white") 0.08f else 0.44f),
                                            )
                                        )
                                    )
                                    .border(
                                        if (sel) 2.4.dp else 1.dp,
                                        if (sel) Color.White else color.copy(alpha = 0.55f),
                                        shape,
                                    )
                                    .clickable { Prefs.setStr("accent", id) },
                            )
                        }
                    }

                    if (themeId == "custom") {
                        val base = parseHexColor(customHex, Color(0xFFD91A32))
                        val hsv = FloatArray(3)
                        android.graphics.Color.RGBToHSV(
                            (base.red * 255).toInt(),
                            (base.green * 255).toInt(),
                            (base.blue * 255).toInt(),
                            hsv,
                        )
                        fun setHsv(h: Float, sat: Float, v: Float) {
                            val c = android.graphics.Color.HSVToColor(floatArrayOf(h, sat, v))
                            Prefs.setStr(
                                "accent_custom",
                                hexColor(
                                    android.graphics.Color.red(c),
                                    android.graphics.Color.green(c),
                                    android.graphics.Color.blue(c),
                                ),
                            )
                        }
                        val hueColor = Color(android.graphics.Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f)))
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(165.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Brush.horizontalGradient(listOf(Color.White, hueColor)))
                                .pointerInput(hsv[0]) {
                                    detectDragGestures { change, _ ->
                                        setHsv(
                                            hsv[0],
                                            (change.position.x / size.width).coerceIn(0f, 1f),
                                            1f - (change.position.y / size.height).coerceIn(0f, 1f),
                                        )
                                    }
                                }
                                .pointerInput(hsv[0]) {
                                    detectTapGestures { pos ->
                                        setHsv(
                                            hsv[0],
                                            (pos.x / size.width).coerceIn(0f, 1f),
                                            1f - (pos.y / size.height).coerceIn(0f, 1f),
                                        )
                                    }
                                }
                        ) {
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black))))
                            Canvas(Modifier.fillMaxSize()) {
                                val cx = hsv[1] * size.width
                                val cy = (1f - hsv[2]) * size.height
                                drawCircle(Color.White, 22f, Offset(cx, cy), style = Stroke(width = 5f))
                                drawCircle(base, 17f, Offset(cx, cy))
                            }
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(30.dp)
                                .clip(RoundedCornerShape(15.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(
                                            Color(0xFFFF0000), Color(0xFFFFFF00), Color(0xFF00FF00),
                                            Color(0xFF00FFFF), Color(0xFF0000FF), Color(0xFFFF00FF),
                                            Color(0xFFFF0000),
                                        )
                                    )
                                )
                                .pointerInput(hsv[1], hsv[2]) {
                                    detectDragGestures { change, _ ->
                                        setHsv((change.position.x / size.width).coerceIn(0f, 1f) * 360f, hsv[1], hsv[2])
                                    }
                                }
                                .pointerInput(hsv[1], hsv[2]) {
                                    detectTapGestures { pos ->
                                        setHsv((pos.x / size.width).coerceIn(0f, 1f) * 360f, hsv[1], hsv[2])
                                    }
                                }
                        ) {
                            Canvas(Modifier.fillMaxSize()) {
                                val cx = hsv[0] / 360f * size.width
                                drawCircle(Color.White, 20f, Offset(cx, size.height / 2f), style = Stroke(width = 5f))
                                drawCircle(hueColor, 15f, Offset(cx, size.height / 2f))
                            }
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF100B0C))
                                .border(1.dp, base.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(Brush.verticalGradient(listOf(lerp(base, Color.White, 0.2f), base))),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("K", color = if (isLightColor(base)) Color.Black else Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                            }
                            Column(Modifier.weight(1f)) {
                                KurdBrandText(fontSizeSp = 13f, accent = base)
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(customHex.uppercase(Locale.US), color = base, fontSize = 11.5.sp)
                                }
                            }
                        }
                    }

                    Box(Modifier.fillMaxWidth().height(1.dp).background(KurdColors.Divider))
                    SwitchLine(
                        tr("نمایش سرعت در اعلان", "Show speed in notification", "پیشاندانی خێرایی لە ئاگادارکردنەوەدا"),
                        "speed_notification",
                        true,
                        tr("سرعت دانلود و آپلود روی اعلان اتصال", "Download/upload speed on notification", "خێرایی داگرتن و بارکردن"),
                    )
                    }
                }
            }
        }

        // 2. Language segmented pill (exact match to reference: فارسی | کوردی سورانی | English)
        item(key = "lang") {
            GlassCard(Modifier.fillMaxWidth(), horizontalPaddingDp = 16.dp, verticalPaddingDp = 14.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth().clickable { langOpen = !langOpen },
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("زبان", "Language", "زمان"), Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        if (langOpen) KurdIconChevronDown(accent, 15.dp)
                        else if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 14.dp)
                        else KurdIconChevronRight(KurdColors.TextDim, 14.dp)
                    }
                    if (langOpen) Row(
                        Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF130D0E))
                            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                            .padding(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val langs = listOf("fa" to "فارسی", "ckb" to "کوردی سورانی", "en" to "English")
                        langs.forEachIndexed { idx, (id, label) ->
                            val sel = language == id
                            val bg by animateColorAsState(if (sel) accent else Color.Transparent, tween(180), label = "langBg")
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (sel) Brush.verticalGradient(listOf(lerp(bg, Color(0xFFFF4D62), 0.25f), bg, lerp(bg, Color.Black, 0.36f)))
                                        else Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
                                    )
                                    .border(
                                        if (sel) 1.dp else 0.dp,
                                        if (sel) Color.White.copy(alpha = 0.38f) else Color.Transparent,
                                        RoundedCornerShape(12.dp),
                                    )
                                    .clickable { Prefs.setStr("language", id) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    label,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                    color = if (sel && isLightColor(accent)) Color(0xFF141414) else Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (idx < langs.lastIndex && !sel && language != langs[idx + 1].first) {
                                Box(Modifier.width(1.dp).height(20.dp).background(Color.White.copy(alpha = 0.12f)))
                            }
                        }
                    }
                }
            }
        }

        // 4. Hotspot VPN sharing card (exact match to reference: red icon box on left, < chevron on right)
        item(key = "hotspot") {
            GlassCard(Modifier.fillMaxWidth(), horizontalPaddingDp = 16.dp, verticalPaddingDp = 13.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clickable { hotspotExpanded = !hotspotExpanded },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        KurdRedIconBox(46.dp, accent) {
                            KurdIconRadar(if (isLightColor(accent)) Color(0xFF141414) else Color.White, 24.dp)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(tr("اشتراک VPN با هات‌اسپات و USB", "Hotspot & USB VPN sharing", "هاوبەشکردنی VPN بە هۆتسپۆت"), fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            Text(tr("اتصال همزمان با دستگاه‌های دیگر", "Share tunnel with other devices", "بۆ ئامێرەکانی تر"), fontSize = 11.5.sp, color = KurdColors.TextDim)
                        }
                        if (hotspotExpanded) KurdIconChevronDown(accent, 15.dp)
                        else if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 14.dp)
                        else KurdIconChevronRight(KurdColors.TextDim, 14.dp)
                    }
                    if (hotspotExpanded) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(KurdColors.Divider))
                        SwitchLine(
                            tr("فعال‌سازی اشتراک هات‌اسپات و USB", "Enable hotspot & USB sharing", "چالاککردنی هۆتسپۆت و USB"),
                            "hotspot_share",
                            false,
                            tr("فقط وقتی VPN وصل است کار می‌کند؛ رمز هات‌اسپات را قوی بگذار.", "Works only while VPN is connected.", "تەنیا کاتی پەیوەندی VPN کار دەکات."),
                        )
                        if (hotspotOn) {
                            val sdk = android.os.Build.VERSION.SDK_INT
                            Text(
                                if (sdk >= 31) {
                                    "1. اول با یک پروتکل وصل شو.\n" +
                                        "2. دکمه پایین را بزن و «VPN همیشه روشن» و «مسدودکردن اتصال بدون VPN» را برای KURD VPN روشن کن.\n" +
                                        "3. هات‌اسپات یا اشتراک USB را روشن کن و روی دستگاه دیگر IP را چک کن.\n" +
                                        "4. اگر IP دستگاه دیگر ایران بود، این گوشی اشتراک را از تونل رد نمی‌کند؛ از اشتراک شبکه محلی (LAN) پایین استفاده کن."
                                } else {
                                    "1. اندروید این گوشی قدیمی‌تر از 12 است؛ از «اشتراک با شبکه محلی (LAN)» داخل تنظیمات اتصال استفاده کن."
                                },
                                fontSize = 11.5.sp,
                                color = KurdColors.TextDim,
                                lineHeight = 18.sp,
                            )
                            KurdDarkButton(tr("باز کردن تنظیمات VPN گوشی", "Open phone VPN settings", "کردنەوەی ڕێکخستنی VPN"), Modifier.fillMaxWidth(), 44.dp) {
                                try { ctx.startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS)) }
                                catch (_: Throwable) { toast(ctx, "تنظیمات VPN گوشی باز نشد.") }
                            }
                        }
                    }
                }
            }
        }

        // 7. App Log card (exact match to reference)
        item(key = "log") {
            GlassCard(Modifier.fillMaxWidth().clickable { openSub("log") }, horizontalPaddingDp = 16.dp, verticalPaddingDp = 13.dp) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    KurdRedIconBox(46.dp, accent) {
                        KurdIconLogDoc(if (isLightColor(accent)) Color(0xFF141414) else Color.White, 23.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(tr("لاگ برنامه", "App log", "لۆگی بەرنامە"), fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text(
                            "${tr("مشاهده گزارش‌های سیستم", "View system logs", "بینینی ڕاپۆرتەکان")} (${LogStore.appCount()})",
                            fontSize = 11.5.sp,
                            color = KurdColors.TextDim,
                        )
                    }
                    if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 14.dp)
                    else KurdIconChevronRight(KurdColors.TextDim, 14.dp)
                }
            }
        }

        // 7b. Protocol logs card (akma: logs split in two)
        item(key = "protocol_logs") {
            GlassCard(Modifier.fillMaxWidth().clickable { openSub("logs") }, horizontalPaddingDp = 16.dp, verticalPaddingDp = 13.dp) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    KurdRedIconBox(46.dp, accent) {
                        KurdIconLogDoc(if (isLightColor(accent)) Color(0xFF141414) else Color.White, 23.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(tr("لاگ پروتکل‌ها", "Protocol logs", "لۆگی پرۆتۆکۆڵەکان"), fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text(
                            tr("لاگ هر پروتکل جدا؛ روی هر کدام بزن لاگ خودش را می‌بینی",
                                "Each protocol separate; tap one for its log",
                                "لۆگی هەر پرۆتۆکۆڵێک جیایە"),
                            fontSize = 11.5.sp,
                            color = KurdColors.TextDim,
                        )
                    }
                    if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 14.dp)
                    else KurdIconChevronRight(KurdColors.TextDim, 14.dp)
                }
            }
        }

        // 8. Preserved General settings accordion
        item(key = "general") {
            SectionCard(tr("تنظیمات عمومی", "General", "گشتی"), "", open == "general", { toggle("general") }) {
                SwitchLine(tr("بررسی خودکار بروزرسانی", "Auto-check for updates", "پشکنینی خۆکاری نوێکردنەوە"), "auto_update_check", true, tr("نسخه جدید هنگام باز کردن برنامه بررسی می‌شود.", "Checks on startup.", "پشکنین کاتی کردنەوە."))
                SwitchLine(tr("رفرش خودکار IP بعد از اتصال", "Auto-refresh IP after connect", "نوێکردنەوەی خۆکاری IP"), "auto_ip_refresh", true)
                SwitchLine(tr("لرزش هنگام وصل و قطع VPN", "Vibrate on connect/disconnect", "لەرین کاتی پەیوەندی و بڕین"), "vibrate_on_toggle", true)
                MtuGeneralField()
                SwitchLine(tr("نگهبان باتری", "Battery guard", "پارێزەری پاتری"), "battery_guard", true, tr("۲ دقیقه بعد از بستن برنامه موتورهای اضافه خاموش می‌شوند؛ وقتی VPN وصل است هرگز.", "Kills leftover engines 2 min after app close; never while connected.", "دوای داخستنی بەرنامە مۆتۆرەکان دەکوژێنەوە."))
            }
        }

        // 9. Preserved Connection settings accordion
        item(key = "conn") {
            SectionCard(
                tr("تنظیمات اتصال", "Connection", "پەیوەندی"),
                if (prefBool("proxy_only", false)) tr("پروکسی", "Proxy", "پرۆکسی") else tr("تونل کامل", "Full tunnel", "تونێلی تەواو"),
                open == "conn",
                { toggle("conn") },
            ) {
                SwitchLine(tr("قطع اضطراری (Kill Switch)", "Kill switch", "بڕینی ناچاری"), "kill_switch", false, tr("اگر VPN قطع شود اینترنت بسته می‌ماند.", "Blocks internet if VPN drops.", "ئینتەرنێت دەبڕێت ئەگەر VPN ببڕێت."))
                var showProxyWarn by remember { mutableStateOf(false) }
                val proxyOn = prefBool("proxy_only", false)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(L("proxy_mode"), fontSize = 14.5.sp, color = Color.White)
                        Text(tr("هشدار: کلید VPN نمی‌آید؛ فقط پروکسی 127.0.0.1 فعال می‌شود.", "Warning: no system VPN key; local proxy only.", "ئاگاداری: کلیلی VPN نایەت."), fontSize = 11.5.sp, color = KurdColors.Amber)
                    }
                    KurdSwitch(checked = proxyOn, onCheckedChange = { on -> if (on) showProxyWarn = true else Prefs.setBool("proxy_only", false) }, accent = accent)
                }
                if (showProxyWarn) {
                    AlertDialog(
                        onDismissRequest = { showProxyWarn = false },
                        containerColor = Color(0xFF1A1012),
                        title = { Text(tr("حالت پروکسی؟", "Proxy mode?", "دۆخی پرۆکسی؟")) },
                        text = { Text(tr("کلید VPN فعال نمی‌شود و اپ‌ها از پروکسی رد نمی‌شوند. مطمئنی؟", "No device VPN key appears. Sure?", "دڵنیایت؟")) },
                        confirmButton = { Button(onClick = { Prefs.setBool("proxy_only", true); showProxyWarn = false }) { Text(tr("بله، پروکسی", "Yes, proxy", "بەڵێ")) } },
                        dismissButton = { OutlinedButton(onClick = { showProxyWarn = false }) { Text(tr("نه، تونل کامل", "No, full tunnel", "نەخێر")) } },
                    )
                }
                SwitchLine(tr("اشتراک با شبکه محلی (LAN)", "Share on LAN", "هاوبەشکردن لە LAN"), "lan_share", false, tr("هر دستگاه در شبکه محلی به پروکسی دسترسی دارد.", "Anyone on LAN can use proxy.", "هەرکەس لە LAN دەتوانێت بەکاری بهێنێت."))
                if (prefBool("lan_share", false)) {
                    // Random LAN proxy credentials, generated once and
                    // stored in Prefs proxy_user/proxy_pass (mirrored to
                    // the v2kurd/free scopes the Xray core reads).
                    var lanUser by remember { mutableStateOf(Prefs.str("proxy_user", "")) }
                    var lanPass by remember { mutableStateOf(Prefs.str("proxy_pass", "")) }
                    fun saveLanCreds(u: String, pw: String) {
                        lanUser = u; lanPass = pw
                        Prefs.setStr("proxy_user", u)
                        Prefs.setStr("proxy_pass", pw)
                        V2Settings.setStr("v2kurd", "proxy_user", u)
                        V2Settings.setStr("v2kurd", "proxy_pass", pw)
                        V2Settings.setStr("free", "proxy_user", u)
                        V2Settings.setStr("free", "proxy_pass", pw)
                    }
                    LaunchedEffect(Unit) {
                        if (lanUser.isBlank() || lanPass.isBlank())
                            saveLanCreds(randomLanUser(), randomLanPass())
                    }
                    val lanIp = remember { localLanIp() }
                    val lanPort = Prefs.localPort
                    val lanText = "socks5://$lanUser:$lanPass@$lanIp:$lanPort"
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHelpChip("lan_share")
                        }
                        val bmp = remember(lanText) { qrBitmap(lanText) }
                        if (bmp != null) Image(bmp.asImageBitmap(),
                            contentDescription = "LAN QR",
                            modifier = Modifier.size(220.dp))
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("IP: $lanIp  Port: $lanPort", fontSize = 13.sp, color = Color.White)
                                Text("User: $lanUser", fontSize = 13.sp, color = Color.White)
                                Text("Pass: $lanPass", fontSize = 13.sp, color = Color.White)
                            }
                        }
                        Text(tr("1. دستگاه دیگر با اسکن QR یا همین مشخصات به پروکسی وصل می‌شود.\n2. QR و رمز را به کسی نده.\n3. رمز از اتصال بعدی روی مسیر Xray و v2kurd اعمال می‌شود.",
                            "1. Other device connects by QR or these details.\n2. Do not share the QR or password.\n3. Password applies from next connect on Xray/v2kurd paths.",
                            "1. ئامێری تر بە QR پەیوەست دەبێت.\n2. QR و وشەی نهێنی مەدە بە کەس."),
                            fontSize = 11.5.sp, color = KurdColors.TextDim, lineHeight = 17.sp)
                        KurdDarkButton(tr("ساخت رمز تازه", "New password", "وشەی نهێنی نوێ"), Modifier.fillMaxWidth(), 44.dp) {
                            saveLanCreds(randomLanUser(), randomLanPass())
                            toast(ctx, tr("رمز تازه ساخته شد؛ از اتصال بعدی اثر می‌گذارد.",
                                "New password made; applies from next connect.",
                                "وشەی نهێنی نوێ دروست کرا."))
                        }
                    }
                }
                TextLine(tr("پورت محلی", "Local port", "پۆرتی ناوخۆیی"), "local_port", "10808", numeric = true)
                Text(L("scan"), fontSize = 13.5.sp, color = Color.White)
                ChoiceChips(
                    listOf("turbo" to tr("توربو", "Turbo", "تۆربۆ"), "balanced" to L("balanced"), "thorough" to tr("کامل", "Thorough", "تەواو"), "verified" to tr("مطمئن", "Verified", "دڵنیا"), "ironclad" to tr("آهنین", "Ironclad", "ئاسنین")),
                    prefStr("scan_mode", "balanced"),
                ) { Prefs.setStr("scan_mode", it) }
                SwitchLine(tr("مسیریابی هوشمند ایران", "Smart Iran routing", "ڕێڕەوی زیرەکی ئێران"), "smart_iran", false, tr("سایت‌های .ir مستقیم، بقیه از تونل (روش‌های Xray)", ".ir sites direct, rest via tunnel (Xray)", "ماڵپەڕی .ir ڕاستەوخۆ."))
            }
        }

        // 10. Preserved Split tunnel accordion
        item(key = "split") {
            SectionCard(
                tr("تقسیم تونل (اپ‌ها)", "Split tunnel (apps)", "دابەشکردنی تونێل"),
                if (splitOn) "${Prefs.strSet("split_bypass").size}" else tr("خاموش", "Off", "کوژاوە"),
                open == "split",
                { toggle("split") },
            ) {
                SwitchLine(tr("تقسیم تونل", "Split tunnel", "دابەشکردنی تونێل"), "split_enabled", false, tr("روی همه پروتکل‌ها اعمال می‌شود.", "Applies to all protocols.", "لەسەر هەموو پرۆتۆکۆڵەکان جێبەجێ دەبێت."))
                ChoiceChips(
                    listOf("exclude" to tr("همه جز انتخاب‌شده‌ها", "All except selected", "هەموو جگە لە هەڵبژێردراوەکان"), "only" to tr("فقط انتخاب‌شده‌ها", "Only selected", "تەنیا هەڵبژێردراوەکان")),
                    prefStr("split_mode", "exclude"),
                ) { Prefs.setStr("split_mode", it) }
                KurdRedButton(tr("انتخاب برنامه‌ها", "Choose apps", "هەڵبژاردنی بەرنامەکان"), heightDp = 44.dp, accent = accent) { openSub("split") }
            }
        }


        // IPv6 guard + share app + reset settings (akma)
        item(key = "tools2") {
            SectionCard(tr("محافظ IPv6 و ابزارها", "IPv6 guard & tools", "پارێزەری IPv6"), "", open == "tools2", { toggle("tools2") }) {
                SwitchLine(tr("محافظ نشت IPv6", "IPv6 leak guard", "پارێزەری IPv6"), "ipv6_guard", true,
                    tr("1. روشن باشد IPv6 داخل تونل مهار می‌شود و بیرون نشت نمی‌کند.\n2. از اتصال بعدی اثر می‌گذارد.",
                       "1. IPv6 stays inside the tunnel.\n2. Applies from next connect.", "IPv6 لە ناو تونێل دەمێنێتەوە."))
                var ipv6Result by remember { mutableStateOf("") }
                val scope2 = rememberCoroutineScope()
                KurdDarkButton(tr("تست نشت IPv6", "Test IPv6 leak", "تاقیکردنەوەی IPv6"), Modifier.fillMaxWidth(), 44.dp) {
                    ipv6Result = "در حال تست…"
                    scope2.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val ip6 = try {
                            val c = java.net.URL("https://api6.ipify.org")
                                .openConnection() as java.net.HttpURLConnection
                            c.connectTimeout = 6000; c.readTimeout = 6000
                            val t = c.inputStream.bufferedReader().readText().trim()
                            c.disconnect(); t
                        } catch (_: Throwable) { "" }
                        val live = com.kurd.vpn.core.VpnState.state.value ==
                            com.kurd.vpn.core.ConnState.CONNECTED
                        ipv6Result = when {
                            ip6.isBlank() -> "🟡 نامشخص: شبکه‌ات IPv6 بیرونی نداد (یا بسته است)."
                            live -> "🟢 IPv6 از داخل تونل دیده شد: $ip6"
                            else -> "🔴 VPN وصل نیست و IPv6 مستقیم دیده شد: $ip6"
                        }
                    }
                }
                if (ipv6Result.isNotBlank())
                    Text(ipv6Result, fontSize = 12.5.sp, color = Color.White)
                val apkFile = remember { java.io.File(ctx.applicationInfo.sourceDir) }
                Text(tr("حجم برنامه: ${apkFile.length() / 1048576} مگابایت", "App size: ${apkFile.length() / 1048576} MB", "قەبارە: ${apkFile.length() / 1048576} MB"),
                    fontSize = 12.sp, color = KurdColors.TextDim)
                KurdDarkButton(tr("اشتراک‌گذاری برنامه (بدون اینترنت)", "Share app offline", "هاوبەشکردنی بەرنامە"), Modifier.fillMaxWidth(), 44.dp) {
                    try {
                        val copy = java.io.File(ctx.cacheDir,
                            "KURD-VPN.apk")
                        if (!copy.exists() ||
                            copy.length() != apkFile.length())
                            apkFile.inputStream().use { i ->
                                copy.outputStream().use { o ->
                                    i.copyTo(o) } }
                        val uri = FileProvider.getUriForFile(ctx,
                            ctx.packageName + ".files", copy)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "application/vnd.android.package-archive"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        ctx.startActivity(Intent.createChooser(send,
                            "فرستادن KURD VPN"))
                    } catch (t: Throwable) {
                        toast(ctx, "اشتراک‌گذاری نشد: ${t.message}")
                    }
                }
                Text(tr("1. با بلوتوث یا وای‌فای مستقیم بفرست.\n2. گوشی گیرنده روی فایل بزند و نصب کند.\n3. اگر اجازه خواست، «نصب از این منبع» را اجازه بده.",
                    "1. Send via Bluetooth/Wi-Fi Direct.\n2. Receiver taps the file to install.\n3. Allow install from this source if asked.",
                    "1. بە بلوتوث بینێرە.\n2. وەرگرەکە دایبمەزرێنێت."),
                    fontSize = 11.5.sp, color = KurdColors.TextDim, lineHeight = 17.sp)
                var showReset by remember { mutableStateOf(false) }
                KurdDarkButton(tr("ریست تنظیمات", "Reset settings", "ڕێکخستنەوە"), Modifier.fillMaxWidth(), 44.dp) {
                    showReset = true
                }
                if (showReset) AlertDialog(
                    onDismissRequest = { showReset = false },
                    containerColor = Color(0xFF1A1012),
                    title = { Text(tr("ریست تنظیمات؟", "Reset settings?", "ڕێکخستنەوە؟")) },
                    text = { Text(tr("فقط تنظیمات به پیش‌فرض برمی‌گردد. کانفیگ‌ها، حساب‌ها و کلیدهایت حذف نمی‌شوند.",
                        "Only settings reset. Configs, accounts and keys stay.",
                        "تەنیا ڕێکخستنەکان دەگەڕێنەوە.")) },
                    confirmButton = { Button(onClick = {
                        showReset = false
                        val keep = listOf("config_", "saved_configs_",
                            "geph", "freesocks", "firefox", "account",
                            "key", "token", "sub", "v2kurd", "free_",
                            "tg_proxy", "selected_method", "country")
                        try {
                            val sp = ctx.getSharedPreferences(
                                "kurd_vpn", android.content.Context.MODE_PRIVATE)
                            val ed = sp.edit()
                            sp.all.keys.filter { k ->
                                keep.none { k.contains(it, true) }
                            }.forEach { ed.remove(it) }
                            ed.apply()
                            ctx.cacheDir.deleteRecursively()
                        } catch (_: Throwable) {}
                        toast(ctx, tr("تنظیمات ریست شد؛ برنامه را ببند و باز کن.",
                            "Settings reset; reopen the app.", "ڕێکخرایەوە."))
                    }) { Text(tr("بله، ریست کن", "Yes, reset", "بەڵێ")) } },
                    dismissButton = { OutlinedButton(onClick = {
                        showReset = false }) {
                        Text(tr("نه", "No", "نەخێر")) } },
                )
            }
        }

        // Guide for every section, each row opens its numbered help
        item(key = "helpall") {
            SectionCard(tr("راهنمای همهٔ بخش‌ها", "Guide for all sections", "ڕێنمایی هەموو بەشەکان"), "", open == "helpall", { toggle("helpall") }) {
                var helpKey by remember { mutableStateOf("") }
                if (helpKey.isNotBlank())
                    SectionGuideDialog(helpKey) { helpKey = "" }
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("home" to "خانه", "protocols" to "پروتکل‌ها",
                        "speed" to "تست نت", "settings" to "تنظیمات")
                        .forEach { (k, t) ->
                            Box(Modifier.weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(accent.copy(alpha = 0.18f))
                                .clickable { helpKey = k }
                                .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center) {
                                Text(t, fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White)
                            }
                        }
                }
                Spacer(Modifier.height(8.dp))
                sectionHelpTitles.forEach { (key, title) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { helpKey = key }
                            .padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(title, Modifier.weight(1f), fontSize = 14.5.sp, color = Color.White)
                        Text("؟", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = accent)
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(KurdColors.Divider))
                Text(tr("راهنمای همهٔ پروتکل‌ها", "Guide for all protocols", "ڕێنمایی هەموو پرۆتۆکۆڵەکان"),
                    fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                var guideDef by remember {
                    mutableStateOf<com.kurd.vpn.core.MethodDef?>(null) }
                guideDef?.let { GuideDialog(it) { guideDef = null } }
                Methods.all.forEach { def ->
                    Row(
                        Modifier.fillMaxWidth().clickable { guideDef = def }
                            .padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(methodName(def), Modifier.weight(1f),
                            fontSize = 14.5.sp, color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text("؟", fontSize = 15.sp,
                            fontWeight = FontWeight.Bold, color = accent)
                    }
                }
            }
        }

        // 11. Preserved About accordion
        item(key = "about") {
            SectionCard(tr("درباره", "About", "دەربارە"), BuildConfig.VERSION_NAME, open == "about", { toggle("about") }) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text("${L("version")}: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", fontSize = 13.5.sp, color = Color.White)
                }
                Text("هەر بژی کورد", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = accent)
                Text(
                    tr(
                        "هسته‌های متن‌باز: aether، Xray، sing-box، hev-socks5-tunnel، Geph، Lantern Radiance و Tor از سورس رسمی. مجوزها: sing-box و Radiance (GPL-3.0)، Geph (MPL-2.0).",
                        "Open-source cores: aether, Xray, sing-box, hev-socks5-tunnel, Geph, Lantern Radiance and Tor. Licenses: sing-box/Radiance GPL-3.0, Geph MPL-2.0.",
                        "ناوکە کراوەکان لە سەرچاوەی فەرمی وەرگیراون.",
                    ),
                    fontSize = 11.5.sp,
                    color = KurdColors.TextDim,
                )
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

private fun randomLanUser(): String {
    val chars = "abcdefghjkmnpqrstuvwxyz23456789"
    val rnd = java.security.SecureRandom()
    return "kurd" + (1..6).map { chars[rnd.nextInt(chars.length)] }
        .joinToString("")
}

private fun randomLanPass(): String {
    val chars = "ABCDEFGHJKMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789"
    val rnd = java.security.SecureRandom()
    return (1..14).map { chars[rnd.nextInt(chars.length)] }
        .joinToString("")
}

/** First site-local IPv4 of this phone, for the LAN share QR. */
fun localLanIp(): String = try {
    java.net.NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }
        ?.hostAddress ?: "127.0.0.1"
} catch (_: Throwable) { "127.0.0.1" }

fun qrBitmap(text: String, sizePx: Int = 720): android.graphics.Bitmap? =
    try {
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
            text,
            com.google.zxing.BarcodeFormat.QR_CODE,
            sizePx,
            sizePx,
            mapOf(com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8", com.google.zxing.EncodeHintType.MARGIN to 2),
        )
        val bmp = android.graphics.Bitmap.createBitmap(sizePx, sizePx, android.graphics.Bitmap.Config.RGB_565)
        for (x in 0 until sizePx) for (y in 0 until sizePx) {
            bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
        bmp
    } catch (_: Throwable) { null }

@Composable
fun QrShareButton(configText: () -> String?) {
    var pending by remember { mutableStateOf<String?>(null) }
    var shown by remember { mutableStateOf<String?>(null) }
    KurdDarkButton(tr("اشتراک کانفیگ با QR", "Share config by QR", "هاوبەشکردنی کانفیگ بە QR"), Modifier.fillMaxWidth(), 46.dp) {
        pending = configText()?.trim().orEmpty()
    }
    pending?.let { cfg ->
        AlertDialog(
            onDismissRequest = { pending = null },
            containerColor = Color(0xFF1A1012),
            title = { Text(tr("هشدار", "Warning", "ئاگاداری")) },
            text = { Text(if (cfg.isBlank()) tr("کانفیگ ذخیره‌شده‌ای برای اشتراک نیست.", "No saved config yet.", "کانفیگ نییە.") else tr("این QR کانفیگ خصوصی توست؛ فقط به فرد مطمئن نشان بده.", "Private config QR. Share carefully.", "ئەم QRە تایبەتە.")) },
            confirmButton = { if (cfg.isNotBlank()) Button(onClick = { shown = cfg; pending = null }) { Text(tr("نشان بده", "Show", "پیشانی بدە")) } },
            dismissButton = { OutlinedButton(onClick = { pending = null }) { Text(tr("لغو", "Cancel", "هەڵوەشاندنەوە")) } },
        )
    }
    shown?.let { text ->
        AlertDialog(
            onDismissRequest = { shown = null },
            containerColor = Color(0xFF1A1012),
            title = { Text(tr("اشتراک با QR", "Share by QR", "هاوبەشکردن بە QR")) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val bmp = remember(text) { qrBitmap(text) }
                    if (bmp != null) Image(bmp.asImageBitmap(), contentDescription = "QR", modifier = Modifier.size(260.dp))
                    else Text(tr("QR ساخته نشد؛ متن طولانی است.", "QR could not be made.", "QR دروست نەبوو."))
                    Text(tr("با دوربین یا بخش کانفیگ اسکن شود.", "Scan with camera or config screen.", "بە کامێرا سکانی بکە."), fontSize = 12.sp)
                }
            },
            confirmButton = { Button(onClick = { shown = null }) { Text(tr("بستن", "Close", "داخستن")) } },
        )
    }
}

/** Settings -> protocol logs: every protocol its own row,
 *  tap opens only that protocol's log (akma). Live counts. */
@Composable
fun ProtocolLogsScreen(back: () -> Unit, openLog: (String) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    LaunchedEffect(Unit) { LogStore.flush() }
    val lines by LogStore.flow.collectAsState()
    val methods = remember { connectableMethods() }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        KurdPageHeader(
            title = tr("لاگ پروتکل‌ها", "Protocol logs", "لۆگی پرۆتۆکۆڵەکان"),
            subtitle = tr("روی هر پروتکل بزن، لاگ خودش را می‌بینی",
                "Tap a protocol for its own log", "لۆگی خۆی دەبینیت"),
            accent = accent, onBack = back, showBack = true,
        )
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(methods, key = { it.id }) { m ->
                val count = lines.count { it.method == m.id }
                val result = Prefs.str("test_result_${m.id}", "")
                GlassCard(Modifier.fillMaxWidth().clickable { openLog(m.id) },
                    horizontalPaddingDp = 13.dp, verticalPaddingDp = 11.dp) {
                    Row(Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MethodGlyph(m, 42)
                        Column(Modifier.weight(1f)) {
                            Text(methodName(m), fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold, color = Color.White,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                (if (result.isNotBlank() && !result.startsWith("…"))
                                    result.take(60) + " · " else "") +
                                    "$count " + tr("خط لاگ", "log lines", "دێڕ"),
                                fontSize = 11.5.sp, color = KurdColors.TextDim,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 14.dp)
                        else KurdIconChevronRight(KurdColors.TextDim, 14.dp)
                    }
                }
            }
            item(key = "foot") { Spacer(Modifier.height(10.dp)) }
        }
    }
}

@Composable
fun LogScreen(back: () -> Unit, methodId: String = "") {
    val ctx = LocalContext.current
    val accent = MaterialTheme.colorScheme.primary
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { LogStore.flush() }
    val lines by LogStore.flow.collectAsState()
    var filter by remember { mutableStateOf("ALL") }
    var showSimple by remember { mutableStateOf(false) }
    val shown = remember(lines, filter, methodId) {
        lines.filter {
            (if (methodId.isBlank()) it.method.isBlank() else it.method == methodId) &&
                (filter == "ALL" || it.tag == filter || (filter == "ERROR" && it.level == "error"))
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        KurdPageHeader(
            title = if (methodId.isBlank()) L("log") else tr("لاگ ", "Log: ", "لۆگی ") + methodName(Methods.byId(methodId)),
            accent = accent,
            onBack = back,
            showBack = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ALL" to tr("همه", "All", "هەموو"), "ERROR" to tr("خطاها", "Errors", "هەڵەکان"), "APP" to "APP", "VPN" to "VPN", "NET" to "NET").forEach { (id, label) ->
                val sel = filter == id
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (sel) accent else Color.White.copy(alpha = 0.08f))
                        .border(1.dp, if (sel) Color.White.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                        .clickable { filter = id }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) { Text(label, fontSize = 11.5.sp, color = if (sel && isLightColor(accent)) Color.Black else Color.White) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KurdDarkButton(L("copy"), Modifier.weight(1f), 40.dp) {
                scope.launch(Dispatchers.IO) {
                    val text = LogStore.dump(filter, methodId, appOnly = methodId.isBlank())
                    withContext(Dispatchers.Main) {
                        val ok = com.kurd.vpn.core.SafeCopy
                            .copy(ctx, "kurd-log", text)
                        toast(ctx, if (ok) "کپی شد"
                            else "کپی نشد؛ لاگ خیلی بزرگ است")
                    }
                }
            }
            KurdDarkButton(tr("توضیح ساده", "Explain", "سادە"), Modifier.weight(1f), 40.dp) { showSimple = true }
            KurdDarkButton(L("clear"), Modifier.weight(1f), 40.dp) {
                if (methodId.isBlank()) LogStore.clearApp() else LogStore.clearMethod(methodId)
            }
            KurdDarkButton(L("export"), Modifier.weight(1f), 40.dp) {
                scope.launch(Dispatchers.IO) {
                    try {
                        val file = File(ctx.cacheDir, "kurd-vpn-log.txt")
                        file.writeText(LogStore.dump(filter, methodId, appOnly = methodId.isBlank()))
                        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        withContext(Dispatchers.Main) { ctx.startActivity(Intent.createChooser(intent, L("export"))) }
                    } catch (e: Exception) {
                        withContext(Dispatchers.Main) { toast(ctx, "خطا: ${e.message}") }
                    }
                }
            }
        }
        if (showSimple) {
            val logText = shown.joinToString("\n") { it.text }
            val findings = com.kurd.vpn.core.Diagnose.fromLog(logText, if (methodId.isBlank()) "برنامه" else methodName(Methods.byId(methodId)))
            AlertDialog(
                onDismissRequest = { showSimple = false },
                containerColor = Color(0xFF1A1012),
                title = { Text(tr("توضیح ساده لاگ", "Log summary", "لۆگ بە سادەیی")) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (findings.isEmpty()) Text(tr("مشکل مشخصی در این لاگ دیده نشد.", "No clear issue in this log.", "کێشەیەک نەدۆزرایەوە."), fontSize = 13.5.sp)
                        findings.forEach { f ->
                            Text("علت: ${f.cause}", fontSize = 13.5.sp)
                            Text("راه حل: ${f.fix}", fontSize = 13.5.sp, color = KurdColors.Green)
                        }
                    }
                },
                confirmButton = { Button(onClick = { showSimple = false }) { Text(tr("بستن", "Close", "داخستن")) } },
            )
        }
        Spacer(Modifier.height(10.dp))
        GlassCard(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(shown, key = { it.id }) { line ->
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            "${line.time} [${line.tag}] ${line.text}",
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = if (line.level == "error") KurdColors.RedBright else Color.White.copy(alpha = 0.85f),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

data class AppEntry(val label: String, val pkg: String, val iranian: Boolean)

@Composable
fun SplitScreen(back: () -> Unit) {
    val ctx = LocalContext.current
    val accent = MaterialTheme.colorScheme.primary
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
            val irHints = listOf(
                ".ir", "ir.", "bank", "mellat", "melli", "saderat",
                "tejarat", "parsian", "pasargad", "snapp", "digikala", "aparat",
                "rubika", "eitaa", "bale", "soroush", "divar", "shaparak", "sepah",
                "refah", "maskan",
            )
            pm.getInstalledApplications(0)
                .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                .map { AppEntry(pm.getApplicationLabel(it).toString(), it.packageName, irHints.any { h -> it.packageName.contains(h, true) }) }
                .sortedWith(compareByDescending<AppEntry> { it.iranian }.thenBy { it.label.lowercase() })
        }
        loaded = true
    }
    val shown = remember(apps, query) {
        apps.filter { query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true) }
    }
    fun setBypass(next: Set<String>) {
        Prefs.setStrSet("split_bypass", next)
        if (next.isNotEmpty()) Prefs.setBool("split_enabled", true)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        KurdPageHeader(L("split"), accent = accent, onBack = back, showBack = true)
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SwitchLine(
                    tr("تقسیم تونل", "Split tunnel", "دابەشکردنی تونێل"),
                    "split_enabled",
                    false,
                    if (mode == "only") tr("فقط اپ‌های تیک‌خورده از VPN می‌روند.", "Only ticked apps use VPN.", "تەنیا هەڵبژێردراوەکان.")
                    else tr("اپ‌های تیک‌خورده مستقیم وصل می‌شوند.", "Ticked apps bypass VPN.", "هەڵبژێردراوەکان ڕاستەوخۆن."),
                )
                ChoiceChips(
                    listOf("exclude" to tr("همه جز انتخاب‌شده‌ها", "All except selected", "هەموو جگە لە هەڵبژێردراوەکان"), "only" to tr("فقط انتخاب‌شده‌ها", "Only selected", "تەنیا هەڵبژێردراوەکان")),
                    mode,
                ) { Prefs.setStr("split_mode", it) }
                Text("${bypass.size} / ${apps.size} ${tr("برنامه انتخاب شده", "apps selected", "بەرنامە هەڵبژێردراوە")}", fontSize = 12.sp, color = KurdColors.TextDim)
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text(L("search")) }, singleLine = true, shape = RoundedCornerShape(14.dp))
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KurdDarkButton(tr("همه", "All", "هەموو"), Modifier.weight(1f), 40.dp) { setBypass(bypass + shown.map { it.pkg }) }
            KurdDarkButton(tr("هیچ‌کدام", "None", "هیچ"), Modifier.weight(1f), 40.dp) { setBypass(bypass - shown.map { it.pkg }.toSet()) }
            KurdRedButton(tr("ایرانی‌ها", "Iranian", "ئێرانییەکان"), Modifier.weight(1.2f), heightDp = 40.dp, accent = accent) { setBypass(bypass + apps.filter { it.iranian }.map { it.pkg }) }
        }
        Spacer(Modifier.height(8.dp))
        if (!loaded) Text(tr("در حال خواندن برنامه‌ها...", "Loading apps...", "دەخوێنرێتەوە..."), fontSize = 13.sp, color = KurdColors.TextDim)
        else if (shown.isEmpty()) Text(tr("برنامه‌ای پیدا نشد.", "No app found.", "نەدۆزرایەوە."), fontSize = 13.sp, color = KurdColors.TextDim)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(shown, key = { it.pkg }) { app ->
                val on = app.pkg in bypass
                GlassCard(Modifier.fillMaxWidth().clickable { setBypass(if (on) bypass - app.pkg else bypass + app.pkg) }) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        KurdSmallIconBadge(38.dp, accent) {
                            Text(app.label.trim().firstOrNull()?.uppercase() ?: "?", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = Color.White)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(app.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(app.pkg, fontSize = 10.5.sp, color = KurdColors.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        KurdSwitch(checked = on, onCheckedChange = { c -> setBypass(if (c) bypass + app.pkg else bypass - app.pkg) }, accent = accent)
                    }
                }
            }
            item(key = "foot") { Spacer(Modifier.height(10.dp)) }
        }
    }
}
