package com.kurd.vpn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.Aether
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.FreeSocks
import com.kurd.vpn.core.GephEngine
import com.kurd.vpn.core.Kind
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.MethodDef
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.DnsScanner
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Pool
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.Readiness
import com.kurd.vpn.core.SecretStore
import com.kurd.vpn.core.SingBox
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.core.WarpAwg
import com.kurd.vpn.core.Xray
import com.kurd.vpn.ui.L
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * v6.2.0 protocols + Aether screens (Aimobix big-card list).
 *
 * Model contract (applied by the model team): [MethodDef] carries
 * group:String, hasConfig:Boolean, hasSettings:Boolean, countries:Boolean.
 * Only the Aether methods collect inside the Aether group card; every
 * other method is its own big card. aethon_config has NO list card: its
 * ready-config section lives inside the Aether page (and its detail page
 * still opens from Home when it is the selected protocol).
 * entries are gone from the catalog (filtered here too, defensively).
 * This file only reads that contract — it never invents a method.
 */

// tr(fa, en, ckb) is the shared three-language helper from MainActivity.kt.

/** Forces LTR layout for Latin fields/logs inside the RTL UI, so IPs,
 *  links, JSON and log lines never come out jumbled. */
@Composable
fun Ltr(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Ltr) { content() }
}

/** LTR text style for Latin field content (layout direction stays RTL). */
private val LtrTextStyle = TextStyle(textDirection = TextDirection.Ltr)

/** Method display name in the chosen language. Sorani names for
 *  the main protocols; the rest keep their Persian name (proper
 *  names like ماسک/سایفون read the same in Sorani). */
private val MethodCkb = mapOf(
    "quick" to "پەیوەندی خێرا", "smart" to "پەیوەندی زیرەک",
    "scout" to "گەڕان", "mae" to "هەڵبژاردنی خۆکار",
    "free" to "کانفیگی خۆڕایی", "v2kurd" to "کانفیگی خۆم",
    "telegram" to "پرۆکسی تێلێگرام", "ai" to "تایبەت بە AI",
    "game" to "بازی", "dns_changer" to "گۆڕەری DNS",
    "clean_ip" to "سکانی IPی پاک", "iran_config" to "کانفیگی ئێران",
    "wayout" to "KURD BRIDGE", "opera" to "ئۆپێرا",
    "wireguard_own" to "وایەرگارد (کانفیگی خۆم)",
    "aether_manual" to "دروستکردنی کانفیگی Aether",
)
fun methodName(def: MethodDef): String = when (L.lang) {
    "en" -> def.en
    "ckb" -> MethodCkb[def.id] ?: def.fa
    else -> def.fa
}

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
    "LU" to "لوکزامبورگ", "IS" to "ایسلند", "SI" to "اسلوونی",
    "US" to "آمریکا",
)

fun fmtDuration(ms: Long): String {
    val sec = (ms / 1000).coerceAtLeast(0)
    val h = sec / 3600; val m = (sec % 3600) / 60; val ss = sec % 60
    return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, ss)
    else String.format(java.util.Locale.US, "%02d:%02d", m, ss)
}

// ---------------------------------------------------------------------------
// 3D glass pieces (Aimobix/MLM feel, cheap: one gradient + one shadow,
// selection colour animates, press scales a touch — no blur, no lag).
// ---------------------------------------------------------------------------

private val GlassShape = RoundedCornerShape(24.dp)
private val Gold = Color(0xFFFF3B54)

@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    selectedRed: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    val red = selected && selectedRed
    val top by animateColorAsState(
        when {
            red -> lerp(accent, Color.Black, 0.16f)
            selected -> Color(0xFF281317)
            else -> KurdColors.CardTop
        },
        tween(200),
        label = "glassTop",
    )
    val bottom by animateColorAsState(
        when {
            red -> lerp(accent, Color.Black, 0.56f)
            selected -> Color(0xFF14090B)
            else -> KurdColors.CardBot
        },
        tween(200),
        label = "glassBottom",
    )
    val edge by animateColorAsState(
        when {
            red -> lerp(accent, Color.White, 0.30f)
            selected -> accent.copy(alpha = 0.78f)
            else -> KurdColors.BorderRose.copy(alpha = 0.42f)
        },
        tween(200),
        label = "glassEdge",
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var m = modifier
        .shadow(
            if (selected) 20.dp else 14.dp,
            GlassShape,
            clip = false,
            ambientColor = Color.Black,
            spotColor = accent.copy(alpha = if (selected) 0.58f else 0.22f),
        )
        .graphicsLayer {
            val sc = if (pressed && onClick != null) 0.98f else 1f
            scaleX = sc; scaleY = sc
        }
        .clip(GlassShape)
        .background(Brush.verticalGradient(listOf(top, bottom)))
        .background(
            Brush.verticalGradient(
                0.0f to Color.White.copy(alpha = 0.10f),
                0.32f to Color.Transparent,
                1.0f to Color.Transparent,
            )
        )
        .border(
            if (selected) 1.4.dp else 1.dp,
            Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.28f), edge, Color.White.copy(alpha = 0.06f))
            ),
            GlassShape,
        )
    if (onClick != null) {
        m = m.clickable(interactionSource = interaction, indication = null) { onClick() }
    }
    Box(m.padding(horizontal = 12.dp, vertical = 12.dp)) { content() }
}

/** Small pill button (test / guide / settings on a tile). */
@Composable
fun SmallChip(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(999.dp)
    Box(
        Modifier
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xFF28191C), Color(0xFF150E10))))
            .border(
                1.dp,
                if (enabled) accent.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.12f),
                shape,
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            color = Color.White.copy(alpha = if (enabled) 0.96f else 0.42f),
        )
    }
}

/** One choice inside the «افزودن کانفیگ» menu. */
data class AddConfigChoice(
    val label: String,
    val enabled: Boolean = true,
    val action: () -> Unit,
)

/**
 * Akam's order (config-add panel): ONE full-width «افزودن کانفیگ»
 * button in every config-adding panel; tapping it opens the ways
 * that protocol really supports (paste from clipboard / choose
 * file / QR from gallery / build config / …) as stacked
 * full-width choices. This replaces the old rows of 2–3 buttons:
 * in a Row the last button (e.g. «ساخت کانفیگ» next to file + QR
 * in the Outline panel) was squeezed to a few dp, its text wrapped
 * letter by letter and it became the long thin vertical empty
 * button in his screenshot. Stacked full-width choices with
 * maxLines = 1 can never squeeze like that. The panel's own
 * save/register button stays visible under this button, so the
 * name + config fields and their auto-clear after registering
 * work exactly as before.
 */
@Composable
fun AddConfigButton(
    label: String = tr("افزودن کانفیگ", "Add config",
        "زیادکردنی کانفیگ"),
    choices: List<AddConfigChoice>,
) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true },
        modifier = Modifier.fillMaxWidth().height(52.dp)) {
        Text("＋  $label", fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = {
            Text(label, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                choices.forEach { choice ->
                    OutlinedButton(
                        enabled = choice.enabled,
                        onClick = { open = false; choice.action() },
                        modifier = Modifier.fillMaxWidth()
                            .height(50.dp)) {
                        Text(choice.label, fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { open = false }) {
                Text(tr("بستن", "Close", "داخستن"))
            }
        },
    )
}

/**
 * Ping badge matching Screenshot 1 (dot + LTR ms number): success = green,
 * failure = red 0 ms, never tested = grey dash, testing = amber dots.
 */
@Composable
fun PingBadge(pingMs: Long?, testing: Boolean = false, reason: String = "") {
    val (text, color) = when {
        testing -> "..." to KurdColors.Amber
        pingMs == null -> ("— " + reason.ifBlank { tr("تست نشده", "Not tested", "تاقی نەکراوەتەوە") }) to KurdColors.TextDim
        pingMs in 1..400 -> "$pingMs ms" to KurdColors.Green
        pingMs in 401..900 -> "$pingMs ms" to KurdColors.Amber
        pingMs > 900 -> "$pingMs ms" to KurdColors.RedBright
        else -> ("— " + reason.ifBlank { tr("وصل نشد", "Failed", "پەیوەست نەبوو") }) to KurdColors.RedBright
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                color = color,
            )
        }
    }
}

/** v6.11.16 honest country ping: only the real tunnel ping stored
 *  after a connect whose proven exit was this country (7 days).
 *  Never measured = null = UI shows —, never a fake number. The old
 *  google.<cc> anycast TCP ping is gone. */
fun realCountryPingMs(code: String): Long? {
    if (code.isBlank()) return null
    val cc = code.uppercase()
    val ms = Prefs.long("country_real_ping_$cc", -1L)
    val age = System.currentTimeMillis() -
        Prefs.long("country_real_ping_at_$cc", 0L)
    return if (ms > 0 && age in 0L..(7L * 24 * 3600_000L)) ms else null
}

/** Country code hinted by a config name (flag emoji or CC token).
 *  A hint only — the real exit is always proven after connect. */
fun countryHintOf(name: String): String {
    val flag = Regex("[\\uD83C][\\uDDE6-\\uDDFF][\\uD83C][\\uDDE6-\\uDDFF]")
        .find(name)?.value
    if (flag != null && flag.length == 4) {
        val a = flag[1].code - 0xDDE6 + 'A'.code
        val b = flag[3].code - 0xDDE6 + 'A'.code
        if (a in 65..90 && b in 65..90)
            return "${a.toChar()}${b.toChar()}"
    }
    val known = setOf("DE","NL","FR","GB","US","TR","CA","CH","AT",
        "AU","BE","BR","DK","ES","ID","IE","IN","IT","JP","LT","PL",
        "RO","RS","SE","SG","RU","CN","NO","FI","CZ","HU","UA","AE")
    return name.uppercase().split(Regex("[^A-Z]+"))
        .firstOrNull { it in known } ?: ""
}

/** Saved real ping of a method: >0 ok, 0 failed/skipped, null untested. */
fun savedPingMs(methodId: String): Long? {
    val raw = Prefs.str("test_result_$methodId", "")
    if (raw.isBlank() || raw.startsWith("…")) return null
    val stored = if (Prefs.all().containsKey("test_ping_$methodId"))
        Prefs.long("test_ping_$methodId", 0L) else null
    if (stored != null && stored > 0) return stored
    // Connected in the test but no ping was measured: unknown (grey
    // dash), NEVER red 0 — red 0 is only for a failed test (v6.2.2).
    // v6.3.0: never parse a ping out of the result TEXT. Copied
    // same-mechanism results carried the representative's ping in
    // their text, so ai/game/iran_config showed another protocol's
    // number. Only this method's own measured test_ping_<id> counts.
    if (raw.startsWith("✅")) return null
    if (raw.startsWith("⏭") || raw.startsWith("⏹")) return null
    return 0L
}

/** Text guide dialog for one protocol (guideFa, falling back to descFa). */
@Composable
fun GuideDialog(def: MethodDef, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF1A1012),
        title = {
            Text(tr("راهنمای ", "Guide: ", "ڕێنمایی ") + methodName(def),
                fontWeight = FontWeight.Bold)
        },
        text = {
            Text(
                guideSections(def),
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


/** Section guide dialog (Home/Protocols/تست نت/Settings/...). */
@Composable
fun SectionGuideDialog(sectionKey: String, onClose: () -> Unit) {
    val title = sectionHelpTitles.firstOrNull { it.first == sectionKey }?.second
        ?: tr("راهنما", "Guide", "ڕێنمایی")
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF1A1012),
        title = {
            Text(tr("راهنمای ", "Guide: ", "ڕێنمایی ") + title,
                fontWeight = FontWeight.Bold)
        },
        text = {
            Text(
                sectionHelpText(sectionKey),
                fontSize = 14.5.sp,
                lineHeight = 22.sp,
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

/** Small reachable «راهنما» chip in the existing glass style. */
@Composable
fun SectionHelpChip(sectionKey: String) {
    var show by remember(sectionKey) { mutableStateOf(false) }
    if (show) SectionGuideDialog(sectionKey) { show = false }
    SmallChip(tr("؟ راهنما", "? Guide", "؟ ڕێنمایی")) { show = true }
}


/** One help button combining several sections (Akam). */
@Composable
fun SectionHelpChipCombined(keys: List<String>) {
    var show by remember(keys) { mutableStateOf(false) }
    if (show) {
        AlertDialog(
            onDismissRequest = { show = false },
            containerColor = Color(0xFF1A1012),
            title = { Text(tr("راهنما", "Guide", "ڕێنمایی"), fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    keys.joinToString("\n\n") { sectionHelpText(it) },
                    fontSize = 14.5.sp, lineHeight = 22.sp,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                Button(onClick = { show = false }) {
                    Text(tr("فهمیدم", "Got it", "تێگەیشتم"))
                }
            },
        )
    }
    SmallChip(tr("؟ راهنما", "? Guide", "؟ ڕێنمایی")) { show = true }
}

/** v6.11.19 (akma): explanatory texts that used to sit above/below
 *  the buttons inside protocol pages now live ONLY in the small
 *  guide button. Nothing is lost; the pages are tidy. */
fun guideExtra(id: String): String = when (id) {
    "lantern" -> "\n\nحساب و کانفیگ نمی‌خواهد؛ کشور خروجی را خودش " +
        "انتخاب می‌کند و در نسخهٔ رایگان انتخاب کشور نیست. اولین " +
        "اتصال ممکن است چند دقیقه طول بکشد."
    "ai" -> "\n\nفقط وقتی «متصل» می‌شود که خروجی آمریکا با آی‌پی " +
        "واقعی اثبات شود. بازشدن Gemini جدا در لاگ گفته می‌شود؛ اگر " +
        "خروجی آمریکا درست بود ولی Gemini باز نشد، مشکل از تمیزی " +
        "آی‌پی یا کش برنامهٔ Gemini است، نه از تونل."
    "game" -> "\n\nروش پیشنهادی: شروع اتصال از سایفون کشور انتخابی، " +
        "بعد مستقیم و UDP با پینگ پایین؛ کشور با خروجی واقعی اثبات " +
        "می‌شود و ایران قبول نمی‌شود. Hysteria2/TUIC از کانفیگ‌های " +
        "رایگان فقط با خروجی اثبات‌شدهٔ ترکیه/آلمان و UDP واقعی قبول " +
        "می‌شود؛ اسکن وارپ هم کشور را فقط با خروجی واقعی می‌گوید و " +
        "جعل نمی‌شود."
    "wayout" -> "\n\nاول وارد می‌شود (خودکار: وایرگارد وارپ، بعد " +
        "ماسک)، لیست کانفیگ را از داخل همان تونل می‌گیرد و خروجی " +
        "سالم را پشتش می‌نشاند؛ خروجی مستقیم وصل نمی‌شود."
    "freesocks" -> "\n\nحساب رایگان بدون ایمیل و کارت است؛ " +
        "بررسی انسانی در صفحهٔ رسمی انجام می‌شود و شمارهٔ حساب و " +
        "کلید فقط روی گوشی خودت می‌ماند. خروجی رایگان آمریکاست " +
        "و کشور انتخاب نمی‌شود."
    else -> ""
}

/**
 * Connection clock: ticks once a second, only while really connected
 * (connectedSince > 0). Isolated so the tick recomposes nothing else.
 */
/**
 * v6.8.6 (akma): label of what is actually connected, for Home.
 * Config-based methods show the config name; method-based ones show
 * the method name (e.g. «سایفون + وایرگارد»).
 */
fun connectedLabel(methodId: String): String {
    val def = Methods.byId(methodId)
    val cfgName = when (methodId) {
        "aether_manual" -> Prefs.str("aether_selected_config", "")
        "amneziawg", "openvpn" ->
            Prefs.str("config_${methodId}_selected_name", "")
        "dns_changer" -> Prefs.str("dns_selected_name", "")
        "free" -> {
            val txt = Prefs.str("config_free_selected", "")
            Xray.safeName(Xray.parseAny(txt)?.name
                ?: SingBox.parseAny(txt)?.name ?: "")
        }
        "v2kurd" -> {
            val txt = Prefs.str("config_v2kurd", "")
            Xray.safeName(Xray.parseAny(txt)?.name
                ?: SingBox.parseAny(txt)?.name ?: "")
        }
        "game" -> when (Prefs.str("game_method", "handshake")) {
            "hy2tuic" -> "Hysteria2/TUIC"
            "colo_scan" -> tr("اسکن وارپ", "WARP scan", "سکانى WARP")
            "psiphon_game" -> tr("سایفون + وایرگارد",
                "Psiphon + WireGuard", "سایفۆن + وایەرگارد")
            "wg" -> tr("وایرگارد", "WireGuard", "وایەرگارد")
            "masque" -> tr("ماسک", "MASQUE", "ماسک")
            "wgmasque" -> tr("وایرگارد روی ماسک",
                "WireGuard over MASQUE", "وایەرگارد لەسەر ماسک")
            "wiw" -> tr("وارپ در وارپ", "WARP in WARP", "وارپ لە وارپدا")
            else -> tr("کشور مستقیم کم‌پینگ", "Direct low-ping country",
                "وڵاتی ڕاستەوخۆ")
        }
        "ai" -> when (Prefs.str("ai_method", "auto")) {
            "psiphon_wg" -> "سایفون + وایرگارد"
            "psiphon_wgmasque" -> "سایفون + وایرگارد روی ماسک"
            "psiphon_masque" -> "سایفون + ماسک"
            else -> tr("خودکار", "Auto", "خۆکار")
        }
        else -> if (methodId.startsWith("psiphon"))
            when (Prefs.str("psiphon_transport", "auto")) {
                "cdn" -> "CDN"
                "direct" -> tr("مستقیم", "Direct", "ڕاستەوخۆ")
                else -> tr("خودکار", "Auto", "خۆکار")
            } else ""
    }.trim()
    return if (cfgName.isNotBlank() && cfgName != methodName(def))
        "${methodName(def)} · $cfgName"
    else methodName(def)
}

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
                    connectedLabel(active), fontSize = 14.sp,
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

/** v6.13.11 (akma): scroll position of every section is kept at
 *  app level — scroll down in Protocols, go Home, come back, and
 *  he is exactly where he was, not at the top. */
object SectionScroll {
    val home = LazyListState()
    val protocols = LazyListState()
    val speed = LazyListState()
    val settings = LazyListState()
    val aetherGroup = LazyListState()
}

@Composable
fun ScreenHeader(title: String, back: (() -> Unit)? = null) {
    KurdPageHeader(title = title, onBack = back)
}

@Composable
fun CloseButton(onClose: () -> Unit) {
    KurdBackButton(onClick = onClose, sizeDp = 38.dp)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChoiceChips(
    options: List<Pair<String, String>>,
    selected: String,
    dotKey: String? = null,
    onPick: (String) -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (id, label) ->
            val sel = selected == id
            val shape = RoundedCornerShape(999.dp)
            Box(
                Modifier
                    .shadow(
                        if (sel) 12.dp else 4.dp,
                        shape,
                        clip = false,
                        spotColor = accent.copy(alpha = if (sel) 0.65f else 0.12f),
                    )
                    .clip(shape)
                    .background(
                        if (sel) Brush.verticalGradient(
                            listOf(
                                lerp(accent, Color(0xFFFF4D62), 0.25f),
                                accent,
                                lerp(accent, Color.Black, 0.40f),
                            )
                        ) else Brush.verticalGradient(
                            listOf(Color(0xFF211619), Color(0xFF120C0E))
                        )
                    )
                    .border(
                        1.dp,
                        if (sel) Color.White.copy(alpha = 0.42f)
                        else KurdColors.BorderRose.copy(alpha = 0.34f),
                        shape,
                    )
                    .clickable { onPick(id) }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                if (dotKey != null) {
                    val dot = prefStr(
                        "method_dot_${dotKey}_$id", "")
                    if (dot == "ok" || dot == "fail") Box(
                        Modifier.size(8.dp).clip(CircleShape)
                            .background(if (dot == "ok")
                                Color(0xFF2ECC71)
                                else KurdColors.RedBright))
                }
                Text(
                    label,
                    fontSize = 13.5.sp,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (sel && isLightColor(accent)) Color(0xFF141414) else Color.White,
                )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Protocol page: the protocol's own settings/configs.
// ✕ at the top closes it; there is NO power/connect button here — after
// closing, the big K on Home connects the selected protocol.
// «کانفیگ‌ها» shows only when hasConfig, settings only when hasSettings,
// countries only when countries=true. Each protocol shows only its own.
// ---------------------------------------------------------------------------

@Composable
fun MethodDetailScreen(
    def: MethodDef,
    accent: Color,
    back: () -> Unit,
    openSub: (String) -> Unit,
    goHome: () -> Unit = back,
    onOpenMethod: ((String) -> Unit)? = null,
) {
    if (def.id == "clean_ip") { CleanIpScreen(back = back, goHome = goHome); return }
    if (def.id == "v2kurd") { V2KurdScreen(back, goHome); return }
    if (def.id == "free") { FreeConfigsScreen(back); return }
    if (def.id == "telegram") { TelegramProxyScreen(back); return }

    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val detail by VpnState.detail.collectAsState()
    val isThis = active == def.id
    LaunchedEffect(def.id) { LogStore.currentMethod = def.id }
    var showGuide by remember(def.id) { mutableStateOf(false) }
    var showCountries by remember(def.id) { mutableStateOf(false) }
    val testState by UiTaskController.testState.collectAsState()
    val testing = testState.running && testState.testingId == def.id
    val anyTesting = testState.running
    val selectedCfgName = prefStr("aether_selected_config", "")
    var tab by remember(def.id) {
        mutableStateOf(
            if (def.id == "aether_manual" || (def.hasConfig && !def.hasSettings)) "config"
            else "settings"
        )
    }
    val lastTest = prefStr("test_result_${def.id}", "")

    if (showGuide) GuideDialog(def) { showGuide = false }
    if (showCountries && def.countries && (def.id.startsWith("psiphon") || def.id in listOf("firefox", "vpngate"))) {
        CountryScreen(back = { showCountries = false }, methodId = def.id)
        return
    }

    val statusDot = when {
        isThis && (state == ConnState.CONNECTED || state == ConnState.PROXY) -> KurdColors.Green
        isThis && state == ConnState.CONNECTING -> KurdColors.Amber
        isThis && state == ConnState.ERROR -> KurdColors.RedBright
        else -> KurdColors.TextDim
    }
    val statusText = when {
        isThis && state == ConnState.CONNECTED -> tr("متصل", "Connected", "پەیوەستە")
        isThis && state == ConnState.PROXY -> tr("پروکسی محلی فعال", "Local proxy active", "پرۆکسی چالاکە")
        isThis && state == ConnState.CONNECTING -> L("connecting")
        isThis && state == ConnState.ERROR -> detail.ifBlank { L("error") }
        def.id == "aether_manual" && selectedCfgName.isNotBlank() -> selectedCfgName
        else -> tr("آماده", "Ready", "ئامادە")
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = androidx.compose.foundation.layout
            .PaddingValues(bottom = 120.dp),
    ) {
        item(key = "head") {
            // Reference header: protocol icon tile at start, centered
            // «تنظیمات <name>» + gray subtitle, status pill at end.
            // Back stays as a small circle beside the pill (the
            // reference has none, but navigation must not be lost).
            Column(Modifier.fillMaxWidth()
                .statusBarsPadding().padding(top = 14.dp)) {
                Row(Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MethodGlyph(def, 52)
                    Column(Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            tr("تنظیمات ", "Settings: ", "ڕێکخستنی ") +
                                methodName(def),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center)
                        Text(
                            tr("تنظیم اتصال و شخصی‌سازی پروتکل",
                                "Connection and protocol options",
                                "ڕێکخستنی پەیوەندی و پرۆتۆکۆڵ"),
                            fontSize = 12.5.sp, color = KurdColors.TextDim,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        KurdBackButton(back, 36.dp)
                        Box(Modifier.clip(RoundedCornerShape(999.dp))
                            .background(statusDot.copy(alpha = 0.16f))
                            .border(1.dp, statusDot.copy(alpha = 0.45f),
                                RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 3.dp)) {
                            Text(
                                if (isThis && (state == ConnState.CONNECTED ||
                                        state == ConnState.PROXY))
                                    tr("فعال", "Active", "چالاکە")
                                else statusText,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = statusDot, maxLines = 1)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Box(Modifier.fillMaxWidth().height(1.dp)
                    .background(Color.White.copy(alpha = 0.10f)))
                Row(Modifier.fillMaxWidth().padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PingBadge(savedPingMs(def.id), testing)
                    Spacer(Modifier.weight(1f))
                }
            }

            if (def.hasSettings && def.hasConfig && def.id != "aether_manual") {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF140D0E))
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("settings" to L("settings"), "config" to L("configs")).forEach { (id, label) ->
                        val sel = tab == id
                        Box(
                            Modifier
                                .weight(1f)
                                .height(38.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(
                                    if (sel) Brush.verticalGradient(
                                        listOf(
                                            lerp(accent, Color(0xFFFF4D62), 0.25f),
                                            accent,
                                            lerp(accent, Color.Black, 0.36f),
                                        )
                                    ) else Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
                                )
                                .clickable { tab = id },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                fontSize = 13.5.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                color = if (sel && isLightColor(accent)) Color(0xFF141414) else Color.White,
                            )
                        }
                    }
                }
            }

            if (def.kind != Kind.TOOL && def.kind != Kind.INFO) {
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SmallChip(
                        if (testing) tr("توقف تست", "Stop test", "وەستاندن")
                        else tr("تست این پروتکل", "Test protocol", "تاقیکردنەوە"),
                        enabled = testing || !anyTesting,
                    ) {
                        if (testing) UiTaskController.cancelTest()
                        else UiTaskController.startSingleTest(def)
                    }
                    if (lastTest.isNotBlank() && !testing) {
                        Text(
                            lastTest,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (lastTest.startsWith("✅")) KurdColors.Green else KurdColors.RedBright,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        item(key = "body") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    def.id == "aether_manual" -> AetherManualBody(openSub)
                    tab == "config" && def.hasConfig && def.hasSettings -> ProtocolConfigBody(def, openSub, goHome)
                    def.hasSettings -> ProtocolSettingsBody(def, accent, openSub, onOpenMethod, goHome)
                    def.hasConfig -> ProtocolConfigBody(def, openSub, goHome)
                    else -> Unit
                }
            }
        }

        // Bottom 2 dark-glass side-by-side buttons: راهنما | لاگ (Screenshot 3)
        item(key = "bottom_actions") {
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                KurdDarkButton(tr("راهنما", "Guide", "ڕێنمایی"), Modifier.weight(1f), 50.dp) {
                    showGuide = true
                }
                KurdDarkButton(tr("لاگ", "Log", "لۆگ"), Modifier.weight(1f), 50.dp) {
                    openSub("log:" + def.id)
                }
            }
        }
    }
}


/** Volume remaining + expiry, honest: known limit, remaining
 *  only when the service reports it, else «نامشخص». */
@Composable
fun AccountQuotaLine(def: MethodDef, inCard: Boolean = false) {
    val text = when (def.id) {
        "firefox" -> {
            val rem = Prefs.long("firefox_quota_remaining", -1L)
            val lim = Prefs.long("firefox_quota_limit", -1L)
            when {
                rem == -2L -> "حجم ماهانه: نامحدود · " +
                    "انقضا: ماهانه تازه می‌شود"
                rem >= 0 -> "حجم ماهانه: " +
                    (if (lim > 0) "${"%.0f".format(
                        java.util.Locale.US, lim / 1e9)} GB"
                    else "50 GB") +
                    " · حجم مانده: ${"%.1f".format(
                        java.util.Locale.US, rem / 1e9)} GB" +
                    " · انقضا: ماهانه تازه می‌شود"
                else -> "حجم ماهانه: 50 GB · حجم مانده: " +
                    "بعد از اولین اتصال معلوم می‌شود · " +
                    "انقضا: ماهانه تازه می‌شود"
            }
        }
        "freesocks" -> "حجم ماهانه: حدود 50 GB · حجم مانده: نامشخص · " +
            "انقضای کلید: حدود 90 روز از ساخت حساب"
        "geph" -> "حجم مانده: نامشخص (گف به برنامه نمی‌گوید) · " +
            "انقضا: نامشخص"
        "urnetwork" -> {
            val rem = Prefs.long("urnetwork_usage_remaining", -1L)
            if (rem >= 0) "حجم ماندهٔ امروز URnetwork: " +
                "${"%.2f".format(java.util.Locale.US, rem / 1e9)} GB · " +
                "سهمیهٔ رایگان هر روز تازه می‌شود"
            else "حجم URnetwork: سهمیهٔ رایگان روزانه؛ " +
                "برای دیدن مانده، در پنلش «بررسی حجم» را بزن"
        }
        "outline", "amneziawg", "openvpn", "wireguard_own" ->
            "حجم مانده و انقضا: نامشخص (صاحب سرور به برنامه نمی‌گوید؛ " +
                "اگر اشتراک داری در v2kurd نشان داده می‌شود)"
        else -> return
    }
    if (inCard) {
        Column(Modifier.fillMaxWidth().padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(tr("حجم و انقضا", "Quota and expiry", "قەبارە و بەسەرچوون"),
                fontSize = 16.5.sp, fontWeight = FontWeight.Bold,
                color = Color.White)
            Text(text, fontSize = 13.sp, lineHeight = 19.sp,
                color = KurdColors.TextDim)
        }
    } else GlassPanel(Modifier.fillMaxWidth()) {
        Text(text, fontSize = 12.5.sp, lineHeight = 19.sp,
            color = MaterialTheme.colorScheme.onSurface
                .copy(alpha = 0.85f))
    }
}

/** Config side of a protocol (only reached when hasConfig=true). */
@Composable
fun ProtocolConfigBody(def: MethodDef, openSub: (String) -> Unit,
    goHome: () -> Unit = {}) {
    AccountQuotaLine(def)
    ConfigSafetyCard(def)
    when {
        def.id == "lantern" -> LanternBody(openSub)
        def.id == "wayout" -> WayoutBody()
        def.id in listOf("tor_snowflake", "tor_webtunnel",
            "tor_obfs4", "tor_meek", "tor_conjure") -> TorPtBody(def)
        def.id == "tor_dnstt" -> DnsttBody()
        def.id == "freesocks" -> FreeSocksBody(goHome)
        def.id == "outline" -> Column(
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val outlineSel = prefStr(
                "config_outline_selected_name", "")
            if (outlineSel.isNotBlank()) GlassPanel(
                Modifier.fillMaxWidth()) {
                Text(tr("انتخاب‌شده: $outlineSel",
                    "Selected: $outlineSel",
                    "هەڵبژێردراو: $outlineSel"),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            FreeKeysPanel("outline") { imported ->
                val best = imported.firstOrNull()
                if (best != null) {
                    Prefs.setStr("config_outline", best[0] as String)
                    Prefs.setStr("config_outline_selected_name",
                        best[3] as String)
                    Prefs.setSelectedMethod("outline")
                }
                imported.size
            }
            ServerSpecBody(def)
        }
        def.id in listOf("brook", "hysteria2", "tuic", "shadowtls", "naiveproxy",
            "studio", "singbox", "private", "npv",
            "fronting") -> Column(
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ServerSpecBody(def)
            ConfigBox(def)
        }
        def.id == "aether_manual" -> AetherManualBody(openSub)
        def.id == "amneziawg" -> Column(
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FreeKeysPanel("amnezia") { imported ->
                val best = imported.firstOrNull()
                if (best != null) {
                    Prefs.setStr("config_amneziawg", best[0] as String)
                    Prefs.setStr("config_amneziawg_selected_name",
                        best[3] as String)
                    Prefs.setSelectedMethod("amneziawg")
                }
                imported.size
            }
            SavedConfigBody(def)
        }
        def.id in listOf("openvpn", "wireguard_own") -> Column(
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FreeKeysPanel(if (def.id == "openvpn") "openvpn" else "wireguard") { imported ->
                val best = imported.firstOrNull()
                if (best != null) {
                    Prefs.setStr("config_${def.id}", best[0] as String)
                    Prefs.setStr("config_${def.id}_selected_name", best[3] as String)
                    Prefs.setSelectedMethod(def.id)
                }
                imported.size
            }
            SavedConfigBody(def)
        }
        def.id == "telegram" -> TelegramBody()
        def.id in listOf("free") -> PoolBox(def)
        else -> ConfigBox(def)
    }
}


/** v6.13.55: clearly labelled config safety check (akma asked where). */
@Composable
fun ConfigSafetyCard(def: MethodDef) {
    var result by remember(def.id) { mutableStateOf("") }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("بررسی امنیت کانفیگ", "Config safety check",
                "پشکنینی سەلامەتی کۆنفیگ"),
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(tr("کانفیگ ذخیره‌شدهٔ این پروتکل را بررسی می‌کند: رمزنگاری، گواهی سرور و پورت.",
                "Checks this protocol's saved config.",
                "کۆنفیگی پاشەکەوتکراو دەپشکنێت."),
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurface
                    .copy(alpha = 0.65f))
            Button(onClick = {
                val cfg = listOf("config_${def.id}", "config_v2kurd")
                    .firstNotNullOfOrNull {
                        Prefs.str(it, "").takeIf { v -> v.isNotBlank() } }
                    ?: ""
                result = if (cfg.isBlank())
                    tr("اول یک کانفیگ ثبت کن، بعد بررسی را بزن.",
                        "Save a config first.", "سەرەتا کۆنفیگێک پاشەکەوت بکە.")
                else com.kurd.vpn.core.ConfigGuard.warnText(cfg)
                    .ifBlank { tr("✅ مشکلی دیده نشد.",
                        "No problem found.", "کێشە نەبینرا.") }
            }) { Text(tr("بررسی کن", "Check", "بپشکنە")) }
            if (result.isNotBlank()) Text(result, fontSize = 12.5.sp,
                lineHeight = 19.sp)
        }
    }
}


@Composable
fun ResidentialBody() {
    val ctx = LocalContext.current
    var user by remember { mutableStateOf(Prefs.str("residential_user", "")) }
    var pass by remember { mutableStateOf(SecretStore.get("residential_pass")) }
    val cc = prefStr("residential_country", "US")
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("آی‌پی‌ت لو می‌ره", fontSize = 17.sp,
                fontWeight = FontWeight.Bold, color = Color(0xFFFF5252))
            Button(onClick = {
                try {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://residentialvpn.io/")))
                } catch (_: Throwable) {}
            }, modifier = Modifier.fillMaxWidth()) {
                Text("residentialvpn.io")
            }
            Ltr { OutlinedTextField(user, { user = it },
                Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("username") }) }
            Ltr { OutlinedTextField(pass, { pass = it },
                Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("password") }) }
            ChoiceChips(
                listOf("US" to "US", "DE" to "DE", "NL" to "NL",
                    "GB" to "GB", "FR" to "FR", "TR" to "TR"),
                cc,
            ) { Prefs.setStr("residential_country", it) }
            Button(onClick = {
                Prefs.setStr("residential_user", user.trim())
                SecretStore.put("residential_pass", pass)
                toast(ctx, tr("ثبت شد", "Saved", "پاشەکەوت کرا"))
            }, modifier = Modifier.fillMaxWidth()) {
                Text(tr("ثبت", "Save", "پاشەکەوت"))
            }
        }
    }
}

/** Settings side: only this protocol's own relevant settings. */
@Composable
fun SettingsSectionTitle(title: String) {
    // Reference layout: small red section label at the start edge,
    // no pill/bar behind it. Own 3D-minimal style, softly animated.
    val accent = MaterialTheme.colorScheme.primary
    var shown by remember(title) { mutableStateOf(false) }
    LaunchedEffect(title) { shown = true }
    val alpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(350), label = "sectionIn")
    Text(title, Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp)
        .alpha(alpha),
        fontSize = 14.sp, fontWeight = FontWeight.Bold,
        color = lerp(accent, Color(0xFFFF5A6E), 0.35f),
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Reference card: ONE rounded card holding stacked rows with thin
 *  inset dividers. Own raised 3D minimal matte style (gradient +
 *  top highlight + soft shadow), animated in. No save button:
 *  every control auto-saves the moment it changes. */
@Composable
fun RefSettingsCard(content: @Composable () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val alpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(400), label = "cardIn")
    val shape = RoundedCornerShape(22.dp)
    Column(Modifier.fillMaxWidth().alpha(alpha)
        .shadow(14.dp, shape, clip = false,
            ambientColor = Color.Black,
            spotColor = accent.copy(alpha = 0.20f))
        .clip(shape)
        .background(Brush.verticalGradient(listOf(
            Color(0xFF211619), Color(0xFF130C0E))))
        .background(Brush.verticalGradient(
            0.0f to Color.White.copy(alpha = 0.09f),
            0.30f to Color.Transparent,
            1.0f to Color.Transparent))
        .border(1.dp, Brush.verticalGradient(listOf(
            Color.White.copy(alpha = 0.24f),
            KurdColors.BorderRose.copy(alpha = 0.38f),
            Color.White.copy(alpha = 0.05f))), shape)
        .padding(horizontal = 18.dp, vertical = 6.dp)) {
        content()
    }
}

@Composable
fun RefRowDivider() {
    Box(Modifier.fillMaxWidth().padding(vertical = 2.dp)
        .height(1.dp)
        .background(Color.White.copy(alpha = 0.10f)))
}

/** Reference row: bold title + gray subtitle at start, value
 *  (green pill or plain text) + chevron at end. */
@Composable
fun RefValueRow(
    title: String,
    subtitle: String = "",
    value: String = "",
    valuePill: Boolean = false,
    chevron: Boolean = false,
    ltrValue: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    var m = Modifier.fillMaxWidth()
    if (onClick != null) m = m.clickable { onClick() }
    Row(m.padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 16.5.sp,
                fontWeight = FontWeight.Bold, color = Color.White,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle,
                fontSize = 13.sp, lineHeight = 18.sp,
                color = KurdColors.TextDim, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
        }
        if (value.isNotBlank()) {
            if (valuePill) {
                Box(Modifier.clip(RoundedCornerShape(999.dp))
                    .background(Color(0xFF12351F))
                    .border(1.dp, KurdColors.Green.copy(alpha = 0.45f),
                        RoundedCornerShape(999.dp))
                    .padding(horizontal = 12.dp, vertical = 5.dp)) {
                    Text(value, fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = KurdColors.Green, maxLines = 1)
                }
            } else if (ltrValue) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(value, fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text(value, fontSize = 14.5.sp,
                    color = Color.White.copy(alpha = 0.88f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (chevron) {
            if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 15.dp)
            else KurdIconChevronRight(KurdColors.TextDim, 15.dp)
        }
    }
}

/** Reference toggle row: title + subtitle at start, switch at end. */
@Composable
fun RefToggleRow(
    title: String,
    subtitle: String = "",
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 16.5.sp,
                fontWeight = FontWeight.Bold, color = Color.White)
            if (subtitle.isNotBlank()) Text(subtitle,
                fontSize = 13.sp, lineHeight = 18.sp,
                color = KurdColors.TextDim)
        }
        KurdSwitch(checked, onCheckedChange,
            MaterialTheme.colorScheme.primary)
    }
}

/** Reference advanced header: sliders icon + title at start,
 *  chevron-down at end, gray note under it. Content stays visible
 *  under it (never tap-to-reveal, per Akam's earlier order). */
@Composable
fun RefAdvancedTitle(title: String) {
    val accent = MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KurdIconSliders(
                lerp(accent, Color(0xFFFF5A6E), 0.35f), 18.dp)
            Text(title, Modifier.weight(1f), fontSize = 16.5.sp,
                fontWeight = FontWeight.Bold, color = Color.White,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            KurdIconChevronDown(KurdColors.TextDim, 16.dp)
        }
        Spacer(Modifier.height(6.dp))
        Text(tr("گزینه‌های تخصصی این پروتکل؛ هر تغییری همان لحظه ذخیره می‌شود.",
            "Specialist options for this protocol; every change saves at once.",
            "هەڵبژاردنی تایبەتی ئەم پرۆتۆکۆڵە."),
            fontSize = 13.sp, lineHeight = 19.sp,
            color = KurdColors.TextDim)
    }
}

@Composable
fun ProtocolSettingsBody(
    def: MethodDef, accent: Color, openSub: (String) -> Unit,
    onOpenMethod: ((String) -> Unit)? = null,
    goHome: () -> Unit = {},
) {
    val country = prefStr(when (def.id) {
        "aethon_config" -> "aethon_country"
        "firefox" -> "firefox_country"
        "vpngate" -> "vpngate_country"
        else -> "country"
    }, "")
    val countryPage = def.countries &&
        (def.id.startsWith("psiphon") || def.id in listOf("firefox", "vpngate"))
    // Protocols whose country choice used to sit as chips in the
    // advanced body: now the reference main row, expanding in place.
    val chipCountry: Pair<String, List<Pair<String, String>>>? = when (def.id) {
        "quick" -> "quick_country" to listOf(
            "" to L("auto"), "DE" to "آلمان", "NL" to "هلند",
            "FR" to "فرانسه", "GB" to "بریتانیا",
            "US" to "آمریکا", "TR" to "ترکیه")
        "flux" -> "flux_country" to listOf(
            "" to L("auto"), "DE" to "آلمان", "NL" to "هلند",
            "FR" to "فرانسه", "GB" to "بریتانیا",
            "US" to "آمریکا", "TR" to "ترکیه", "JP" to "ژاپن")
        "gatepro" -> "gatepro_country" to listOf(
            "" to L("auto"), "JP" to "ژاپن", "KR" to "کره",
            "US" to "آمریکا", "DE" to "آلمان", "NL" to "هلند",
            "FR" to "فرانسه", "GB" to "بریتانیا")
        "mami" -> "mami_country" to listOf(
            "" to L("auto"), "DE" to "آلمان", "NL" to "هلند",
            "FR" to "فرانسه", "GB" to "بریتانیا",
            "US" to "آمریکا", "TR" to "ترکیه", "JP" to "ژاپن")
        else -> null
    }
    var countryOpen by remember(def.id) { mutableStateOf(false) }

    // Adjustable method/mode prefs: only these protocols get the
    // «خودکار» button. Others have no method row at all.
    val autoKeys: List<String> = when {
        def.id.startsWith("psiphon") -> listOf("psiphon_transport")
        def.kind == Kind.GAME -> listOf("game_method", "game_mode")
        def.kind == Kind.AI -> listOf("ai_method")
        else -> emptyList()
    }
    // ---- تنظیمات اصلی: one card, stacked rows, inset dividers.
    // No real-IP row (IP lives on Home with its country), no static
    // method row; «خودکار» is a button only where adjustable. ----
    if (countryPage || chipCountry != null || autoKeys.isNotEmpty()) {
    SettingsSectionTitle(tr("تنظیمات اصلی", "Main settings", "ڕێکخستنی سەرەکی"))
    RefSettingsCard {
        if (countryPage) {
            RefValueRow(
                title = tr("انتخاب کشور", "Choose country", "هەڵبژاردنی وڵات"),
                subtitle = tr("موقعیت سرور خروجی", "Exit server location",
                    "شوێنی ڕاژەی دەرچوون"),
                value = if (country.isBlank()) L("auto")
                    else "${flagEmoji(country)} " +
                        if (L.lang == "en") country else countryFaName(country),
                valuePill = country.isNotBlank(),
                chevron = true,
            ) { openSub("countries") }
            if (autoKeys.isNotEmpty()) RefRowDivider()
        } else if (chipCountry != null) {
            val (key, options) = chipCountry
            val sel = prefStr(key, "")
            RefValueRow(
                title = tr("انتخاب کشور", "Choose country", "هەڵبژاردنی وڵات"),
                subtitle = tr("موقعیت سرور خروجی", "Exit server location",
                    "شوێنی ڕاژەی دەرچوون"),
                value = if (sel.isBlank()) L("auto")
                    else "${flagEmoji(sel)} " + countryFaName(sel),
                valuePill = sel.isNotBlank(),
                chevron = true,
            ) { countryOpen = !countryOpen }
            if (countryOpen) {
                Column(Modifier.padding(bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChips(options, sel) { Prefs.setStr(key, it) }
                    Text(tr("کشور انتخابی با خروجی واقعی اثبات می‌شود؛ اگر سروری با آن کشور پیدا نشود اتصال قبول نمی‌شود.",
                        "The chosen country is proven from the real exit; no server in that country means no connect.",
                        "وڵاتی هەڵبژێردراو دەسەلمێنرێت."),
                        fontSize = 12.5.sp, lineHeight = 18.sp,
                        color = KurdColors.TextDim)
                }
            }
            if (autoKeys.isNotEmpty()) RefRowDivider()
        }
        if (autoKeys.isNotEmpty()) {
            val allAuto = autoKeys.all {
                prefStr(it, "auto") == "auto" }
            Row(Modifier.fillMaxWidth().padding(vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(tr("حالت اتصال", "Connection mode",
                        "دۆخی پەیوەندی"),
                        fontSize = 16.5.sp, fontWeight = FontWeight.Bold,
                        color = Color.White)
                    Text(tr("روش برقراری تونل؛ خودکار یعنی برنامه بهترین روش را خودش انتخاب می‌کند.",
                        "How the tunnel is built; Auto lets the app pick the best method.",
                        "شێوازی دروستکردنی تونێل."),
                        fontSize = 13.sp, lineHeight = 18.sp,
                        color = KurdColors.TextDim)
                }
                Box(Modifier.clip(RoundedCornerShape(999.dp))
                    .background(if (allAuto)
                        Color(0xFF2ECC71).copy(alpha = 0.18f)
                        else Color.White.copy(alpha = 0.06f))
                    .border(1.dp, if (allAuto)
                        Color(0xFF2ECC71).copy(alpha = 0.55f)
                        else KurdColors.BorderRose.copy(alpha = 0.40f),
                        RoundedCornerShape(999.dp))
                    .clickable {
                        autoKeys.forEach { Prefs.setStr(it, "auto") }
                    }
                    .padding(horizontal = 18.dp, vertical = 9.dp)) {
                    Text(tr("خودکار", "Auto", "خۆکار"),
                        fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        color = if (allAuto) Color(0xFF2ECC71)
                            else Color.White)
                }
            }
        }
    }
    if (countryPage) {
        Spacer(Modifier.height(8.dp))
        Text(L("country_note"), fontSize = 12.5.sp, lineHeight = 18.sp,
            color = KurdColors.TextDim)
    }
    }

    // ---- قابلیت‌ها: only this protocol's real toggles/quota ----
    val hasCaps = def.id in listOf("geph", "firefox", "freesocks",
        "urnetwork", "outline")
    if (hasCaps) {
        SettingsSectionTitle(tr("قابلیت‌ها", "Capabilities", "تواناکان"))
        RefSettingsCard {
            if (def.id == "outline") {
                RefToggleRow(
                    title = tr("تست واقعی قبل از اتصال",
                        "Real test before connect",
                        "تاقیکردنەوەی ڕاستەقینە"),
                    subtitle = tr("هر کلید سالم با دانلود و آپلود واقعی سنجیده می‌شود و بهترین می‌ماند؛ کمی طول می‌کشد و حجم کمی مصرف می‌کند.",
                        "Each working key is measured with real traffic; best stays.",
                        "هەر کلیلیک بە ترافیکی ڕاستەقینە دەپێورێت."),
                    checked = prefBool("outline_speed_test", true),
                ) { Prefs.setBool("outline_speed_test", it) }
            }
            if (def.id in listOf("geph", "firefox", "freesocks",
                    "urnetwork")) {
                if (def.id == "outline") RefRowDivider()
                AccountQuotaLine(def, inCard = true)
            }
        }
    }

    // ---- تنظیمات پیشرفته: reference header, own body visible ----
    RefAdvancedTitle(tr("تنظیمات پیشرفته", "Advanced settings",
        "ڕێکخستنی پێشکەوتوو"))
    when {
        def.id == "lantern" -> LanternBody(openSub)
        // v6.7.1: Geph has NO configs section; the account-key field
        // lives at the top of its own settings page (it was unreachable
        // before: both tabs routed to GephBody and ConfigBox was dead).
        def.id == "geph" -> Column(
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ConfigBox(def)
            GephBody()
        }
        def.id == "wayout" -> WayoutBody()
        def.id in listOf("opera", "veepn") -> FreeProxyBody(def)
        def.id == "firefox" -> FirefoxBody()
        def.id == "urnetwork" -> UrNetworkBody()
        def.id == "warp_country" -> WarpCountryBody()
        def.id == "jump" -> JumpBody()
        def.id == "mami" -> MamiBody()
        def.id == "gatepro" -> GateProBody()
        def.id == "revive" -> ReviveBody()
        def.id == "sni_spoof" -> SniSpoofBody()
        def.id in listOf("tor_snowflake", "tor_webtunnel",
            "tor_obfs4", "tor_meek", "tor_conjure") -> TorPtBody(def)
        def.id == "tor_dnstt" -> DnsttBody()
        def.id == "freesocks" -> FreeSocksBody(goHome)
        def.id == "residential" -> ResidentialBody()
        def.id == "outline" -> Column(
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Auto-fetch best free key; no add-config section.
            FreeKeysPanel("outline") { imported ->
                val best = imported.firstOrNull()
                if (best != null) {
                    Prefs.setStr("config_outline", best[0] as String)
                    Prefs.setStr("config_outline_selected_name",
                        best[3] as String)
                    Prefs.setSelectedMethod("outline")
                }
                imported.size
            }
            ServerSpecBody(def)
        }
        def.id in listOf("brook", "hysteria2", "tuic", "shadowtls", "naiveproxy",
            "studio", "singbox", "private", "npv",
            "fronting") -> ServerSpecBody(def)
        def.id == "aether_manual" -> AetherManualBody(openSub)
        def.id == "aethon_config" -> AethonBody(onOpenMethod)
        def.id == "dns_changer" -> DnsChangerBody()
        def.id == "dnscrypt" -> DnsCryptBody()
        def.id == "i2p" -> I2pBody()
        def.id == "cotten_dns" -> CottenBody()
        def.id == "firewall" -> FirewallBody()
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
    // v6.13.55 (akma): MTU only in general Settings, not here.
    // No save button anywhere: every control auto-saves at once.
}

/** Back-compat combined body: settings + configs of one protocol. */
@Composable
fun MethodBody(def: MethodDef, accent: Color, openSub: (String) -> Unit) {
    if (def.hasSettings) ProtocolSettingsBody(def, accent, openSub)
    if (def.hasConfig && def.id != "aether_manual") {
        ProtocolConfigBody(def, openSub)
    }
    // No settings/config: explanation lives in the guide button.
}

@Composable
fun ModeChip(text: String, on: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(999.dp)
    Box(
        Modifier
            .height(40.dp)
            .shadow(
                if (on) 14.dp else 4.dp,
                shape,
                clip = false,
                spotColor = accent.copy(alpha = if (on) 0.70f else 0.12f),
            )
            .clip(shape)
            .background(
                if (on) Brush.verticalGradient(
                    listOf(
                        lerp(accent, Color(0xFFFF4D62), 0.25f),
                        accent,
                        lerp(accent, Color.Black, 0.42f),
                    )
                ) else Brush.verticalGradient(
                    listOf(Color(0xFF1F1517), Color(0xFF120C0E))
                )
            )
            .border(
                1.dp,
                if (on) Color.White.copy(alpha = 0.45f)
                else KurdColors.BorderRose.copy(alpha = 0.35f),
                shape,
            )
            .clickable { onClick() }
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 13.5.sp,
            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            color = if (on && isLightColor(accent)) Color(0xFF141414) else Color.White,
        )
    }
}

/** Aether-family settings: scan for all; transport only Psiphon; H2/fragment
 *  only where MASQUE is the carrier. Nothing else leaks in. */
@Composable
fun AetherSettings(def: MethodDef, openSub: (String) -> Unit) {
    val scan = prefStr("scan_mode", "balanced")
    val transport = prefStr("psiphon_transport", "auto")
    val fragment = prefBool("fragment_hello", true)
    val h2 = prefBool("masque_h2", true)
    val isPsiphon = def.id.startsWith("psiphon")
    val masqueCarrier = def.id in listOf(
        "masque", "gool", "mim", "smart", "psiphon", "psiphon_masque",
        "tor", "tor_masque")
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Aether", fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp)
            Text(L("scan"), fontSize = 14.sp)
            ChoiceChips(scanOptions(), scan) { Prefs.setStr("scan_mode", it) }
            if (isPsiphon) {
                Text(tr("حمل‌ونقل سایفون", "Psiphon transport",
                    "گواستنەوەی سایفۆن"), fontSize = 14.sp)
                ChoiceChips(
                    listOf("auto" to L("auto"), "cdn" to "CDN",
                        "direct" to tr("مستقیم", "Direct", "ڕاستەوخۆ")),
                    transport, dotKey = "psiphon_transport",
                ) { Prefs.setStr("psiphon_transport", it) }
                if (def.id == "psiphon_beast") {
                    Text(tr("تلاش هم‌زمان Beast", "Beast parallel attempts",
                        "هەوڵی هاوکات"), fontSize = 14.sp)
                    ChoiceChips(
                        listOf("1" to "1", "2" to "2", "3" to "3",
                            "4" to "4", "6" to "6"),
                        prefStr("psiphon_beast_parallel", "3"),
                    ) { Prefs.setStr("psiphon_beast_parallel", it) }
                    Text(tr("عدد بیشتر = شاید زودتر وصل شود، ولی باتری و مصرف اینترنت بیشتر می‌شود. پیش‌فرض ۳ است.",
                        "Higher = may connect sooner, but uses more battery and data. Default is 3.",
                        "ژمارەی زیاتر = پاتری و داتای زیاتر."),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.6f))
                }
                // v6.13.44 item 3: slow Psiphon server auto-switch
                val psiSpeed = prefBool("psiphon_speed_switch", true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("تعویض خودکار سرور کند سایفون",
                            "Auto-switch slow Psiphon server",
                            "گۆڕینی خۆکارانەی سێرڤەری هێواش"),
                            fontSize = 14.sp)
                        Text(tr("بعد از اتصال سرعت واقعی سنجیده می‌شود؛ اگر کمتر از 0.9 Mbps بود سرور خودش عوض می‌شود.",
                            "Real speed is measured after connect; below 0.9 Mbps the server switches itself.",
                            "خێرایی ڕاستەقینە دەپێورێت."),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.6f))
                    }
                    Switch(psiSpeed,
                        { Prefs.setBool("psiphon_speed_switch", it) })
                }
                // psiphon:// config import/export + CDN scanner
                var psiCfg by remember { mutableStateOf("") }
                val psiCtx = LocalContext.current
                Text(tr("کانفیگ سایفون (psiphon://)",
                    "Psiphon config (psiphon://)",
                    "کانفیگی سایفۆن"), fontSize = 14.sp)
                Ltr {
                    OutlinedTextField(psiCfg, { psiCfg = it },
                        Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text(
                            "psiphon://country=DE&transport=cdn") })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val q = psiCfg.substringAfter("?", "")
                        var ok = false
                        q.split("&").forEach { kv ->
                            val k = kv.substringBefore("=")
                            val v = kv.substringAfter("=", "")
                            if (k == "country" && v.length == 2) {
                                Prefs.setStr("country", v.uppercase())
                                ok = true
                            }
                            if (k == "transport" &&
                                v in listOf("auto", "cdn", "direct")) {
                                Prefs.setStr("psiphon_transport", v)
                                ok = true
                            }
                        }
                        toast(psiCtx, if (ok) tr(
                            "کانفیگ سایفون اعمال شد",
                            "Psiphon config applied", "جێبەجێ کرا")
                        else tr("کانفیگ سایفون خوانده نشد",
                            "Psiphon config not understood",
                            "نەخوێندرایەوە"))
                    }) { Text(tr("اعمال کانفیگ", "Apply config",
                        "جێبەجێکردن")) }
                    OutlinedButton(onClick = {
                        val cm = psiCtx.getSystemService(
                            android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        val link = "psiphon://?country=" +
                            Prefs.str("country", "").ifBlank { "auto" } +
                            "&transport=" + transport
                        cm.setPrimaryClip(android.content.ClipData
                            .newPlainText("psiphon", link))
                        toast(psiCtx, tr("کانفیگ سایفون کپی شد",
                            "Psiphon config copied", "کۆپی کرا"))
                    }) { Text(tr("کپی کانفیگ من", "Copy my config",
                        "کۆپی کانفیگەکەم")) }
                }
                OutlinedButton(onClick = {
                    UiTaskController.startCleanIpScan()
                    toast(psiCtx, tr(
                        "اسکنر CDN شروع شد؛ نتیجه در کارت «اسکن IP تمیز» است",
                        "CDN scan started; see Clean IP card",
                        "سکان دەستی پێکرد"))
                }) { Text(tr("اسکنر CDN (IP تمیز)",
                    "CDN scanner (clean IP)", "سکانەری CDN")) }
            }
            if (def.id in listOf("tor", "tor_wg", "tor_masque")) {
                var torLines by remember(def.id) {
                    mutableStateOf(Prefs.str("tor_bridge_lines", ""))
                }
                val ctx = LocalContext.current
                Text(tr("خط‌های پل تور (خالی = بدون پل)",
                    "Tor bridge lines (empty = none)", "هێڵەکانی پردی تۆر"),
                    fontSize = 14.sp)
                Ltr {
                    OutlinedTextField(torLines, { torLines = it; Prefs.setStr("tor_bridge_lines", it.trim()) },
                        Modifier.fillMaxWidth().height(80.dp),
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            textDirection = TextDirection.Ltr),
                        placeholder = { Text("snowflake … / webtunnel … / obfs4 …",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis) })
                }
                TorBridgeManager { lines ->
                    torLines = lines
                    Prefs.setStr("tor_bridge_lines", lines)
                }
            }
            if (def.id in listOf("tor", "tor_wg", "tor_masque")) {
                TorCountryCards()
            }
            if (masqueCarrier) {
                val masqueV2 = prefBool("masque_v2", false)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("ترفندهای MASQUE v2",
                            "MASQUE v2 tricks", "فێڵەکانی MASQUE v2"),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold)
                        Text(tr("H2 اجباری + تکه‌های کوچک‌تر ClientHello + گیت‌وی موفق قبلی اول؛ برای اینترنت‌های سخت‌گیر.",
                            "Forced H2 + smaller ClientHello fragments + last good gateway first.",
                            "H2 و پارچەی بچووکتر."),
                            fontSize = 12.sp)
                    }
                    Switch(masqueV2, {
                        Prefs.setBool("masque_v2", it)
                        if (it) {
                            Prefs.setBool("masque_h2", true)
                            Prefs.setBool("fragment_hello", true)
                        }
                    })
                }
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
                // v6.13.6 (akma): clean-SNI finder (Bridge mechanism,
                // own code). Real TLS test of each candidate name on
                // his network; clean ones saved and rotated.
                val sniScope =
                    androidx.compose.runtime.rememberCoroutineScope()
                var sniRunning by remember { mutableStateOf(false) }
                var sniText by remember {
                    mutableStateOf(
                        com.kurd.vpn.core.MasqueSni.cleanNames()
                            .takeIf { it.isNotEmpty() }?.let {
                                tr("اسم‌های تمیز ذخیره‌شده: ",
                                    "Saved clean names: ",
                                    "ناوە پاکەکان: ") +
                                    it.joinToString("، ")
                            } ?: "")
                }
                Text(tr("اسم سرور ماسک (SNI)",
                    "MASQUE server name (SNI)", "ناوی سێرڤەری ماسک"),
                    fontSize = 14.sp)
                Text(tr("فیلترینگ اسم سرور ماسک را یاد می‌گیرد و قطعش می‌کند. این دکمه اسم‌ها را روی اینترنت خودت واقعی تست می‌کند، تمیزهاشان را نگه می‌دارد و ماسک خودش بینشان می‌چرخد.",
                    "Filtering learns the MASQUE server name and cuts it. This really tests names on your network, keeps the clean ones, and MASQUE rotates between them.",
                    "ناوەکان لەسەر ئینتەرنێتەکەی خۆت تاقی دەکرێنەوە."),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.65f))
                OutlinedButton(
                    enabled = !sniRunning,
                    onClick = {
                        sniRunning = true
                        sniText = tr("در حال تست اسم‌ها…",
                            "Testing names…", "تاقیکردنەوەی ناوەکان…")
                        sniScope.launch {
                            val r = try {
                                com.kurd.vpn.core.MasqueSni.find { d, t ->
                                    sniText = tr("در حال تست اسم‌ها… ",
                                        "Testing names… ",
                                        "تاقیکردنەوە… ") + "$d/$t"
                                }
                            } catch (t: Throwable) {
                                null
                            }
                            sniRunning = false
                            sniText = if (r == null) tr(
                                "تست اسم‌ها نشد؛ دوباره بزن.",
                                "Name test failed; tap again.",
                                "تاقیکردنەوەکە نەبوو.")
                            else r.message + if (r.clean.isNotEmpty())
                                "\n" + r.clean.joinToString("\n") {
                                    "✅ ${it.first} · ${it.second} ms"
                                } else ""
                        }
                    }) {
                    Text(tr("پیدا کردن اسم تمیز", "Find clean names",
                        "دۆزینەوەی ناوی پاک"))
                }
                if (sniText.isNotBlank())
                    Text(sniText, fontSize = 12.5.sp)
                // v6.13.62 endpoint history + fast reconnect note.
                val gwHist = listOf("masque", "wg").flatMap { k ->
                    listOf("wifi", "cell", "other").flatMap { n ->
                        com.kurd.vpn.core.Aether.gatewayHistory(k, n)
                            .map { "$k · $it" }
                    }
                }.distinct().take(8)
                if (gwHist.isNotEmpty()) {
                    Text(tr("تاریخچهٔ اندپوینت سالم (اتصال بعدی اول همین‌ها را امتحان می‌کند)",
                        "Healthy endpoint history",
                        "مێژووی ئێندپۆینت"), fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold)
                    gwHist.forEach { Text(it, fontSize = 12.5.sp) }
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


/** v6.13.62 Scout sites + quality lab: real YouTube/Gemini/ChatGPT
 * probe through the connected tunnel + 0..100 ranking of engines
 * from measured ping and saved site results. */
@Composable
fun ScoutSitesPanel() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    val active = Prefs.selectedMethod
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(tr("اسکات سایت‌ها: یوتیوب، Gemini، ChatGPT",
            "Site scout: YouTube, Gemini, ChatGPT",
            "گەڕانی سایتەکان"), fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold)
        Text(tr("اول با یک پروتکل وصل شو، بعد این دکمه را بزن؛ هر سه سایت از داخل همان تونل واقعی تست می‌شوند و نتیجه برای همان پروتکل ذخیره می‌شود.",
            "Connect first, then probe all three sites through the tunnel.",
            "سەرەتا پەیوەست ببە، دواتر تاقی بکەرەوە."), fontSize = 12.5.sp)
        Button(onClick = {
            if (busy) return@Button
            busy = true
            scope.launch {
                val res = kotlinx.coroutines.withContext(
                    kotlinx.coroutines.Dispatchers.IO) {
                    com.kurd.vpn.core.SiteScout.probeAll()
                }
                if (active.isNotBlank())
                    com.kurd.vpn.core.SiteScout.save(active, res)
                lines = res.map {
                    (if (it.ok) "✅ " else "❌ ") + it.name + " · " +
                        it.ms + " ms · " + it.noteFa
                }
                busy = false
            }
        }, enabled = !busy) {
            Text(if (busy) tr("در حال تست…", "Probing…", "تاقیکردنەوە…")
                else tr("تست هر سه سایت", "Probe all three sites",
                    "تاقیکردنەوەی هەر سێ سایت"))
        }
        lines.forEach { Text(it, fontSize = 13.sp) }
        Text(tr("آزمایشگاه کیفیت (نمره 0 تا 100، از پینگ واقعی و تست سایت‌ها)",
            "Quality lab (0-100)", "تاقیگەی کوالێتی"),
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        val ranked = Methods.all.filter { Methods.isTestable(it.id) }
            .map { m ->
                val ping = savedPingMs(m.id) ?: -1L
                m to com.kurd.vpn.core.SiteScout.qualityScore(m.id, ping)
            }.filter { it.second >= 0 }
            .sortedByDescending { it.second }.take(8)
        if (ranked.isEmpty()) Text(
            tr("هنوز نمره‌ای نیست؛ اول «تست» پروتکل‌ها را بزن تا پینگ واقعی گرفته شود.",
                "No scores yet; run protocol test first.",
                "هێشتا نمرە نییە."), fontSize = 12.5.sp)
        ranked.forEachIndexed { i, (m, score) ->
            val sites = com.kurd.vpn.core.SiteScout.saved(m.id)
            Text("${i + 1}. ${m.fa} · $score/100" +
                if (sites.isEmpty()) ""
                else " · سایت باز: " + sites.count { it.ok } + "/3",
                fontSize = 13.sp)
        }
    }
}

/** AUTO selectors (quick/scout/mae): real knobs only — pool
 *  subscriptions + exit country (quick), test depth (scout),
 *  learned method + clear (mae). */
@Composable
fun JumpBody() {
    val hop = prefBool("jump_hop", true)
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("پرش خودکار به سرور بعدی",
                        "Auto-hop to next server", "بازدان بۆ سێرڤەری داهاتوو"),
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(tr("سرور عمومی خراب شد، خودش سرور بعدی را تست و وصل می‌کند. حداکثر 10 پرش در 10 دقیقه.",
                        "Dead public server hops to the next, max 10 in 10 min.",
                        "سێرڤەرەکە خراپ بوو خۆی دەبازێت."),
                        fontSize = 12.5.sp)
                }
                Switch(hop, { Prefs.setBool("jump_hop", it) })
            }
            Text(tr("⚠️ صاحب سرور عمومی ناشناس است؛ برای بانک و کار حساس استفاده نکن.",
                "Public server owner unknown; not for sensitive use.",
                "خاوەنی سێرڤەر نەناسراوە."),
                fontSize = 13.sp, color = KurdColors.RedBright)
        }
    }
    PoolBox(Methods.byId("jump"))
}

@Composable
fun MamiBody() {
    // Country choice lives in the reference main row above.
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("چند ورودی قبل از اتصال با ترافیک واقعی تست می‌شوند؛ بهترین وصل می‌شود و خراب شد می‌پرد بعدی. ⚠️ صاحب سرور ناشناس؛ برای کار حساس نه.",
                "Entries pre-tested with real traffic; hop on failure.",
                "پێش پەیوەندی تاقی دەکرێنەوە."),
                fontSize = 13.sp, color = KurdColors.RedBright)
        }
    }
    PoolBox(Methods.byId("mami"))
}

@Composable
fun GateProBody() {
    // Country choice lives in the reference main row above.
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("لیست رلهٔ داوطلبانه، موتور داخل برنامه و بدون دانلود موتور. سرورها تست سرعت می‌شوند، خراب شد بعدی، و بهترین کشور روی هر شبکه یادش می‌ماند. ⚠️ صاحب سرور داوطلب؛ برای کار حساس نه.",
                "Volunteer relays, bundled engine, speed test, next on failure, per-network memory.",
                "مۆتۆرەکە لەناو بەرنامەکەدایە."),
                fontSize = 13.sp, color = KurdColors.RedBright)
        }
    }
}

@Composable
fun AutoBody(def: MethodDef) {
    val ctx = LocalContext.current
    // Country choice lives in the reference main row above
    // (quick/flux); here only the remaining own settings.
    if (def.id in listOf("scout", "flux", "mae")) {
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (def.id == "scout") {
                val limit = prefStr("scout_limit", "120")
                Text(tr("عمق تست (تعداد کانفیگ)", "Test depth (configs)", "قووڵایی تاقیکردنەوە"),
                    fontSize = 14.sp)
                ChoiceChips(
                    listOf("40" to "40", "80" to "80", "120" to "120",
                        "200" to "200"),
                    limit,
                ) { Prefs.setStr("scout_limit", it) }
            }
            if (def.id == "flux") {
                val ipv = prefStr("flux_ipver", "both")
                Text(tr("نسخهٔ IP", "IP version", "وەشانی IP"), fontSize = 14.sp)
                ChoiceChips(
                    listOf("both" to "هر دو", "4" to "IPv4", "6" to "IPv6"),
                    ipv,
                ) { Prefs.setStr("flux_ipver", it) }
                Text(tr("⚠️ کانفیگ‌ها از فهرست‌های عمومی رایگان می‌آیند و صاحب سرور ناشناس است؛ برای بانک، رمز مهم و کار حساس استفاده نکن. کشور با خروجی واقعی اثبات می‌شود، اسم کانفیگ ملاک نیست.",
                    "Configs are public and owners unknown; not for sensitive use.",
                    "کۆنفیگەکان گشتین و خاوەنەکەیان نەناسراوە."),
                    fontSize = 13.sp, color = KurdColors.RedBright)
                val standby = prefStr("flux_standby", "")
                if (standby.isNotBlank()) Text(
                    tr("مسیرهای آماده: ", "Standby paths: ", "ڕێگا ئامادەکان: ") + standby,
                    fontSize = 12.5.sp)
            }
            if (def.id == "scout") ScoutSitesPanel()
            if (def.id == "mae") {
                val learned = listOf("wifi", "cell", "other")
                    .mapNotNull { k ->
                        Prefs.str("mae_best_$k", "").takeIf { it.isNotBlank() }
                            ?.let { k to it }
                    }
                Text(if (learned.isEmpty())
                    tr("هنوز چیزی یاد نگرفته؛ بعد از اولین اتصال موفق یاد می‌گیرد.",
                        "Nothing learned yet; it learns after the first successful connect.",
                        "هێشتا هیچی فێر نەبووە.")
                else tr("یادگرفته: ", "Learned: ", "فێربووە: ") +
                    learned.joinToString(" · ") { "${it.first}=${it.second}" },
                    fontSize = 13.sp)
                if (learned.isNotEmpty()) OutlinedButton(onClick = {
                    listOf("wifi", "cell", "other").forEach {
                        Prefs.setStr("mae_best_$it", "")
                    }
                    toast(ctx, tr("حافظهٔ MAE پاک شد", "MAE memory cleared",
                        "بیرەوەریی MAE پاک کرایەوە"))
                }) { Text(tr("پاک‌کردن روش یادگرفته", "Clear learned method",
                    "پاککردنەوەی شێوازی فێربوو")) }
            }
        }
        }
    }
    if (def.id in listOf("quick", "scout", "flux")) PoolBox(def)
}

/** Big full-width selectable card (same shape as protocol cards);
 *  used for Psiphon transport / exit-country choices instead of the
 *  small chips akma rejected (v6.3.0). */
@Composable
fun BigChoiceCard(
    title: String, subtitle: String = "", glyph: String, color: Long,
    selected: Boolean, pingMs: Long? = null, onClick: () -> Unit,
) {
    GlassPanel(Modifier.fillMaxWidth(), selected = selected,
        selectedRed = true, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MethodGlyph(
                MethodDef("choice_$glyph", title, title, glyph, color,
                    Kind.AETHER, "", "aether"),
                54)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.5.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.7f))
            }
            if (pingMs != null) PingBadge(pingMs)
            if (selected) {
                Spacer(Modifier.width(10.dp))
                SelectedCheck()
            }
        }
    }
}

/** Psiphon transport as three big stacked cards (auto/CDN/direct).
 *  Writes the given pref key; the engine reads it on connect
 *  (--psiphon-mode), so the choice is real, not just visual. */
@Composable
fun PsiphonTransportCards(prefKey: String) {
    val transport = prefStr(prefKey, "auto")
    Text(tr("حمل‌ونقل سایفون", "Psiphon transport", "گواستنەوەی سایفۆن"),
        fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    BigChoiceCard(
        title = tr("خودکار", "Auto", "خۆکار"),
        subtitle = tr("خودش بهترین راه را پیدا می‌کند",
            "Finds the best route itself", "خۆی باشترین ڕێگا دەدۆزێتەوە"),
        glyph = "P", color = 0xFF42A5F5, selected = transport == "auto",
    ) { Prefs.setStr(prefKey, "auto") }
    BigChoiceCard(
        title = "CDN",
        subtitle = tr("از راه شبکهٔ تحویل محتوا",
            "Through a content-delivery network", "لە ڕێگای CDN"),
        glyph = "CDN", color = 0xFF1E88E5, selected = transport == "cdn",
    ) { Prefs.setStr(prefKey, "cdn") }
    BigChoiceCard(
        title = tr("مستقیم", "Direct", "ڕاستەوخۆ"),
        subtitle = tr("بدون واسطه به سرور سایفون",
            "Straight to a Psiphon server", "ڕاستەوخۆ بۆ ڕاژەی سایفۆن"),
        glyph = "➔", color = 0xFF0288D1, selected = transport == "direct",
    ) { Prefs.setStr(prefKey, "direct") }
    SwitchLine(
        tr("هندشیک Aether با کانفیگ وایرگارد ذخیره‌شده",
            "Aether handshake via saved WireGuard config",
            "دەستپێکردنی Aether بە کانفیگی وایەرگارد"),
        "aether_handshake_wg", false,
        tr("اول با کانفیگ وایرگارد/AmneziaWG ذخیره‌شده وصل می‌شود تا کشور خروجی واقعی همان کانفیگ باشد، بعد مستقیم ادامه می‌دهد. کانفیگ خارجی لازم است.",
            "Starts through your saved WireGuard/AmneziaWG config so the real exit country is that config's, then continues direct. A foreign config is needed.",
            "سەرەتا بە کانفیگە پاشەکەوتکراوەکە دەست پێدەکات."))
    Text(
        tr("اشتراک اینترنت سایفون (Conduit): برای روشن‌کردنش کانفیگ رسمی سایفون لازم است و فقط با اینترنت مستقیم خارجی کار می‌کند؛ داخل ایران یا از داخل فیلترشکن فایده ندارد، برای همین کلیدش فعلاً نیست.",
            "Psiphon Conduit sharing needs an official Psiphon config and only works on a direct foreign connection; no switch until that config exists.",
            "Conduit کانفیگی فەرمی سایفۆنی دەوێت."),
        fontSize = 12.sp, color = KurdColors.TextDim)
}

/** Exit-country choices as big stacked cards with flag + saved real
 *  country ping. Writes the given pref key (engine: --psiphon-region,
 *  exit country proven before CONNECTED). */
@Composable
fun CountryChoiceCards(prefKey: String) {
    val selected = prefStr(prefKey, "")
    Text(tr("کشور خروجی", "Exit country", "وڵاتی دەرچوون"),
        fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    Catalog.countries.forEach { (code, name) ->
        val ping = realCountryPingMs(code)
        BigChoiceCard(
            title = "${flagEmoji(code)}  " + when {
                code.isBlank() -> L("auto")
                L.lang == "en" -> name
                else -> countryFaName(code)
            },
            glyph = if (code.isBlank()) "🌐" else code,
            color = 0xFF3949AB, selected = selected == code,
            pingMs = ping,
        ) { Prefs.setStr(prefKey, code) }
    }
}


/**
 * v6.11.0 Tor exit-country choices: big stacked cards like the other
 * protocols, ping-test button on top, ONLY countries with real Tor
 * exits. Turkey/Japan are shown honestly as having no real exit and
 * are not selectable. Writes pref "tor_country"; the engine runs
 * classic tor with ExitNodes {cc} + StrictNodes and the real exit
 * IP/country is proven before CONNECTED (never a fake flag).
 */
@Composable
fun TorCountryCards() {
    val ctx = LocalContext.current
    val selected = prefStr("tor_country", "")
    val countryState by UiTaskController.countryState.collectAsState()
    val testing = countryState.running
    Text(tr("کشور خروج تور", "Tor exit country", "وڵاتی دەرچوونی تۆر"),
        fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    Button(enabled = !testing, onClick = {
        UiTaskController.startCountryPing()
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
    Text(tr("فقط کشورهایی که خروجی واقعی تور دارند. کشور انتخابی با " +
        "آی‌پی واقعی بعد از اتصال اثبات می‌شود؛ اگر خروجی آن کشور " +
        "نباشد اتصال قبول نمی‌شود و پرچم الکی نشان داده نمی‌شود. " +
        "«خودکار» سریع‌تر وصل می‌شود.",
        "Only countries with real Tor exits. The chosen country is " +
            "proven from the real exit IP after connecting; no exit " +
            "there means no connect and no fake flag. Auto connects faster.",
        "تەنیا وڵاتەکان کە دەرچوونی ڕاستەقینەی تۆریان هەیە."),
        fontSize = 12.5.sp,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
    if (countryState.message.isNotBlank()) Text(
        countryState.message, fontSize = 12.5.sp,
        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
    Catalog.torCountries.forEach { (code, name) ->
        val ping = if (testing) null
            else countryState.pings[code] ?: realCountryPingMs(code)
        BigChoiceCard(
            title = "${flagEmoji(code)}  " + when {
                code.isBlank() -> L("auto")
                L.lang == "en" -> name
                else -> countryFaName(code)
            },
            subtitle = if (code.isBlank()) tr(
                "خود تور بهترین خروجی را انتخاب می‌کند",
                "Tor picks the best exit itself",
                "تۆر خۆی باشترین دەرچوون هەڵدەبژێرێت") else "",
            glyph = if (code.isBlank()) "🌐" else code,
            color = 0xFF2E7D32, selected = selected == code,
            pingMs = ping,
        ) { Prefs.setStr("tor_country", code) }
    }
    // Honest non-options: no real Tor exit to promise.
    listOf("TR", "JP").forEach { code ->
        BigChoiceCard(
            title = "${flagEmoji(code)}  " + countryFaName(code),
            subtitle = tr("خروجی واقعی تور ندارد؛ وعده داده نمی‌شود",
                "No real Tor exit; not promised",
                "دەرچوونی ڕاستەقینەی تۆری نییە"),
            glyph = code, color = 0xFF616161, selected = false,
        ) {
            toast(ctx, tr(
                "تور در ${countryFaName(code)} خروجی واقعی ندارد؛ " +
                    "کشور دیگری انتخاب کن.",
                "Tor has no real exit in $code; pick another country.",
                "تۆر لەم وڵاتە دەرچوونی ڕاستەقینەی نییە."))
        }
    }
}

/**
 * Aethon-style configuration section: protocol (incl. Psiphon/Tor
 * chains), Psiphon transport + exit country (only for Psiphon
 * protocols), scan mode. Saved in the aethon_* pref keys.
 * v6.3.0: the two connection-mode buttons are gone (full tunnel only).
 */
@Composable
fun AethonBody(onOpenMethod: ((String) -> Unit)? = null) {
    val proto = prefStr("aethon_protocol", "masque")
    val scan = prefStr("scan_mode", "balanced")
    val isPsiphon = proto.startsWith("psiphon")
    val testState by UiTaskController.testState.collectAsState()
    var guideFor by remember { mutableStateOf<MethodDef?>(null) }
    guideFor?.let { GuideDialog(it) { guideFor = null } }
    // Aethon protocol id -> the real catalog card for it (logo, name,
    // readiness, saved ping, guide, test, settings). The two gool
    // chains have no catalog card, so they get a synthetic def with
    // their own glyph/colour and test through the aethon config itself.
    // v6.3.0: Persian names, no duplicate/mislabelled entry (the old
    // "gool / WARP in WARP" card was really WireGuard-over-MASQUE, so
    // WireGuard seemed to appear twice and WIW was missing).
    val protoCards: List<Pair<String, MethodDef>> = listOf(
        "masque" to Methods.byId("masque"),
        "wg" to Methods.byId("wg"),
        "wiw" to Methods.byId("wiw"),
        "gool" to Methods.byId("gool"),
        "mim" to Methods.byId("mim"),
        "psiphon_wg" to Methods.byId("psiphon_wg"),
        "psiphon_gool" to Methods.byId("psiphon_wg").copy(
            id = "psiphon_gool", fa = "سایفون + وایرگارد روی ماسک",
            en = "Psiphon + WireGuard over MASQUE", glyph = "P·G",
            color = 0xFF00838F, aetherId = "psiphon_gool"),
        "psiphon_masque" to Methods.byId("psiphon_masque"),
        "tor_wg" to Methods.byId("tor_wg"),
        "tor_gool" to Methods.byId("tor_wg").copy(
            id = "tor_gool", fa = "تور + وایرگارد روی ماسک",
            en = "Tor + WireGuard over MASQUE", glyph = "T·G",
            color = 0xFFAD1457, aetherId = "tor_gool"),
        "tor_masque" to Methods.byId("tor_masque"),
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(tr("پروتکل", "Protocol", "پرۆتۆکۆڵ"),
            fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        protoCards.forEach { (protoId, def) ->
            val catalog = def.id in Methods.all.map { it.id }
            ProtocolCard(
                def,
                selected = proto == protoId,
                selectedRed = true,
                pingMs = if (catalog) savedPingMs(def.id) else null,
                testingThis = testState.running &&
                    if (catalog) testState.testingId == def.id
                    else testState.testingId == "aethon_config" &&
                        proto == protoId,
                testEnabled = !testState.running,
                onTest = {
                    if (catalog) UiTaskController.startSingleTest(def)
                    else {
                        Prefs.setStr("aethon_protocol", protoId)
                        UiTaskController.startSingleTest(AethonReadyDef)
                    }
                },
                onGuide = { guideFor = def },
                onSettings = if (catalog)
                    onOpenMethod?.let { open -> ({ open(def.id) }) }
                    else null,
            ) { Prefs.setStr("aethon_protocol", protoId) }
        }
        if (isPsiphon) {
            PsiphonTransportCards("aethon_psiphon_transport")
            CountryChoiceCards("aethon_country")
        }
        if (proto.startsWith("tor")) {
            TorCountryCards()
        }
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(L("scan"), fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp)
                ChoiceChips(scanOptions(), scan) {
                    Prefs.setStr("scan_mode", it)
                }
            }
        }
    }
}

/** Big selectable connection-mode card (same shape as protocol cards). */
@Composable
fun AethonModeCard(
    title: String,
    subtitle: String,
    glyph: String,
    color: Long,
    selected: Boolean,
    onClick: () -> Unit,
) {
    GlassPanel(Modifier.fillMaxWidth(), selected = selected,
        selectedRed = true, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MethodGlyph(
                MethodDef("aethon_mode_$glyph", title, title, glyph, color,
                    Kind.AETHER, "", "aether"),
                54)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, fontSize = 12.5.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.7f))
            }
            if (selected) {
                Spacer(Modifier.width(10.dp))
                SelectedCheck()
            }
        }
    }
}

/**
 * DNS changer (v6.8.6, akma): anti-sanction DNS merged in here.
 * Home-like panel: selected DNS on top, preset list (anti-sanction +
 * public) kept connectable, «ثبت DNS» form (name + upper + lower DNS)
 * saved persistently, real ping test buttons. IP stays Iranian.
 */
@Composable
fun DnsChangerBody() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var primary by remember {
        mutableStateOf(Prefs.str("dns_changer_primary", "1.1.1.1"))
    }
    var secondary by remember {
        mutableStateOf(Prefs.str("dns_changer_secondary", "1.0.0.1"))
    }
    val scope = rememberCoroutineScope()
    var scanRunning by remember { mutableStateOf(false) }
    var scanResults by remember {
        mutableStateOf<List<Pair<String, Long>>>(emptyList()) }
    var scanDone by remember { mutableStateOf(false) }
    val dnsPing by UiTaskController.dnsChangerState.collectAsState()
    val dnsList by UiTaskController.dnsListState.collectAsState()
    val selectedName = remember(tick) {
        Prefs.str("dns_selected_name", "")
    }
    val saved = remember(tick) {
        Prefs.str("dns_saved_entries", "").lines()
            .mapNotNull { line ->
                val p = line.split("|")
                if (p.size == 3 && p[0].isNotBlank())
                    Triple(p[0], p[1], p[2]) else null
            }
    }
    fun selectDns(nm: String, up: String, down: String) {
        primary = up; secondary = down
        Prefs.setStr("dns_changer_primary", up.trim())
        Prefs.setStr("dns_changer_secondary", down.trim())
        Prefs.setStr("dns_selected_name", nm)
        tick++
        toast(ctx, tr("انتخاب شد: $nm؛ حالا وصل شو",
            "Selected: $nm; now connect", "هەڵبژێردرا: $nm"))
    }
    fun pairFor(ip: String): String = when (ip) {
        "178.22.122.100" -> "185.51.200.2"
        "185.51.200.2" -> "178.22.122.100"
        "78.157.42.100" -> "78.157.42.101"
        "78.157.42.101" -> "78.157.42.100"
        "1.1.1.1" -> "1.0.0.1"
        "8.8.8.8" -> "8.8.4.4"
        "9.9.9.9" -> "149.112.112.112"
        "94.140.14.14" -> "94.140.15.15"
        "208.67.222.222" -> "208.67.220.220"
        "114.114.114.114" -> "114.114.115.115"
        else -> ip
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("DNS انتخاب‌شده", "Selected DNS", "DNSی هەڵبژێردراو"),
                    fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(
                    if (selectedName.isNotBlank()) selectedName
                    else tr("هنوز انتخاب نشده", "None selected yet",
                        "هێشتا هەڵنەبژێردراوە"),
                    fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Ltr {
                    Text("$primary  ·  $secondary", fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.7f), maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                Text(tr("آی‌پی عوض نمی‌شود؛ فقط DNS عوض می‌شود.",
                    "IP does not change; only DNS changes.",
                    "IP ناگۆڕێت؛ تەنها DNS دەگۆڕێت."),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.65f))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !dnsPing.running, onClick = {
                        UiTaskController.startDnsChangerPing(
                            primary.trim(), secondary.trim())
                    }) {
                        Text(if (dnsPing.running)
                            tr("در حال تست…", "Testing…", "تاقیکردنەوە…")
                        else tr("تست DNS انتخاب‌شده", "Test selected DNS",
                            "تاقیکردنەوەی DNS"))
                    }
                    dnsPing.primaryMs?.let { PingBadge(it) }
                    dnsPing.secondaryMs?.let { PingBadge(it) }
                }
            }
        }
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("اسکن DNS", "DNS scan", "سکانی DNS"),
                        Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp)
                    SectionHelpChip("dns_changer")
                }
                Text(tr("1. سریع‌ترین DNSها روی اینترنت خودت پیدا می‌شوند.\n2. روی هر نتیجه بزن تا همان انتخاب و ذخیره شود.",
                    "1. Fastest DNS on your network.\n2. Tap a result to select and save it.",
                    "1. خێراترین DNS دەدۆزرێتەوە.\n2. دەست لە ئەنجامەکە بدە بۆ هەڵبژاردن."),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.65f))
                Button(enabled = !scanRunning, onClick = {
                    scanRunning = true; scanDone = false
                    scope.launch {
                        scanResults = try {
                            withContext(Dispatchers.IO) { DnsScanner.run() }
                        } catch (_: Throwable) { emptyList() }
                        scanRunning = false; scanDone = true
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (scanRunning)
                        tr("در حال اسکن DNS…", "Scanning DNS…", "سکانکردن…")
                    else tr("اسکن DNS", "Scan DNS", "سکانی DNS"))
                }
                if (scanDone && scanResults.isEmpty())
                    Text(tr("DNS سالمی پیدا نشد؛ اینترنت را چک کن و دوباره بزن.",
                        "No working DNS found; check connection and retry.",
                        "DNSی ساغ نەدۆزرایەوە."),
                        fontSize = 12.5.sp, color = Color(0xFFFFB74D))
                scanResults.forEach { (label, ms) ->
                    // DnsScanner returns "Name ip" to ms.
                    val ip = label.substringAfterLast(" ").trim()
                    val nm = DnsList.firstOrNull { it.ip == ip }?.name
                        ?: label.substringBeforeLast(" ").trim()
                            .ifBlank { tr("DNS اسکن‌شده", "Scanned DNS", "DNSی سکانکراو") }
                    GlassPanel(Modifier.fillMaxWidth(),
                        selected = primary == ip,
                        onClick = { selectDns(nm, ip, pairFor(ip)) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(nm, fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(8.dp))
                            Ltr {
                                Text(ip, Modifier.weight(1f), fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                            }
                            PingBadge(if (ms > 0L) ms else null)
                            if (primary == ip) Text("  ✅", fontSize = 16.sp)
                        }
                    }
                }
            }
        }
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("ثبت DNS", "Register DNS", "تۆمارکردنی DNS"),
                    fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                OutlinedTextField(name, { name = it },
                    Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text(tr("اسم DNS", "DNS name",
                        "ناوی DNS")) })
                Text(tr("DNS بالا", "Upper DNS", "DNSی سەرەوە"),
                    fontSize = 14.sp)
                Ltr {
                    OutlinedTextField(primary, { primary = it },
                        Modifier.fillMaxWidth(), singleLine = true,
                        textStyle = LtrTextStyle,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number),
                        placeholder = { Text("1.1.1.1") })
                }
                Text(tr("DNS پایین", "Lower DNS", "DNSی خوارەوە"),
                    fontSize = 14.sp)
                Ltr {
                    OutlinedTextField(secondary, { secondary = it },
                        Modifier.fillMaxWidth(), singleLine = true,
                        textStyle = LtrTextStyle,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number),
                        placeholder = { Text("1.0.0.1") })
                }
                Button(onClick = {
                    val nm = name.trim().replace("|", " ")
                    val up = primary.trim(); val down = secondary.trim()
                    if (nm.isBlank() || up.isBlank()) {
                        toast(ctx, tr("اسم و DNS بالا را بنویس",
                            "Write a name and the upper DNS",
                            "ناو و DNSی سەرەوە بنووسە"))
                    } else {
                        val entries = saved.filter { it.first != nm } +
                            Triple(nm, up, down.ifBlank { up })
                        Prefs.setStr("dns_saved_entries",
                            entries.joinToString("\n") {
                                "${it.first}|${it.second}|${it.third}"
                            })
                        name = ""
                        selectDns(nm, up, down.ifBlank { up })
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("ثبت DNS", "Register DNS", "تۆمارکردنی DNS"))
                }
            }
        }
        if (saved.isNotEmpty()) {
            Text(tr("DNSهای ثبت‌شدهٔ تو", "Your saved DNS",
                "DNSە تۆمارکراوەکانت"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            saved.forEach { (nm, up, down) ->
                GlassPanel(Modifier.fillMaxWidth(),
                    selected = selectedName == nm,
                    onClick = { selectDns(nm, up, down) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(nm, fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Ltr {
                                Text("$up · $down", fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme
                                        .onSurface.copy(alpha = 0.7f))
                            }
                        }
                        if (selectedName == nm) Text("✅  ",
                            fontSize = 16.sp)
                        OutlinedButton(onClick = {
                            val entries = saved.filter { it.first != nm }
                            Prefs.setStr("dns_saved_entries",
                                entries.joinToString("\n") {
                                    "${it.first}|${it.second}|${it.third}"
                                })
                            if (selectedName == nm)
                                Prefs.setStr("dns_selected_name", "")
                            tick++
                        }) {
                            Text(tr("حذف", "Delete", "سڕینەوە"))
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("لیست DNSها", "DNS list", "لیستی DNS"),
                Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp)
            OutlinedButton(enabled = !dnsList.running, onClick = {
                UiTaskController.startDnsListTest()
            }) {
                Text(if (dnsList.running)
                    tr("در حال تست…", "Testing…", "تاقیکردنەوە…")
                else tr("تست همه", "Test all", "تاقیکردنەوەی هەموو"))
            }
        }
        DnsList.forEach { e ->
            val sel = selectedName == e.name ||
                (selectedName.isBlank() && primary == e.ip)
            GlassPanel(Modifier.fillMaxWidth(), selected = sel,
                onClick = { selectDns(e.name, e.ip, pairFor(e.ip)) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.name, fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text("${e.ip} · ${e.note}", fontSize = 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.7f))
                    }
                    PingBadge(dnsList.pings[e.ip],
                        dnsList.running && dnsList.pings[e.ip] == null)
                    if (sel) Text("  ✅", fontSize = 16.sp)
                }
            }
        }
    }
}

/**
 * Speed test: ONLY the button (no title, no explanation). The run lives
 * in [UiTaskController] (app scope): leaving the page mid-test neither
 * cancels it nor loses the result. Through the tunnel when connected,
 * direct otherwise.
 */
@Composable
fun SpeedTestCard() {
    val speed by UiTaskController.speedState.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(
            enabled = !speed.running,
            onClick = { UiTaskController.startSpeedTest() },
            modifier = Modifier.fillMaxWidth().height(52.dp)
                .shadow(6.dp, RoundedCornerShape(18.dp), clip = false),
            shape = RoundedCornerShape(18.dp),
        ) {
            Text(
                if (speed.running) tr("در حال تست سرعت…", "Testing speed…",
                    "خێرایی تاقی دەکرێتەوە…")
                else tr("تست سرعت", "Speed test", "تاقیکردنەوەی خێرایی"),
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        if (speed.result.isNotBlank()) {
            Ltr {
                Text(speed.result, fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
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

/**
 * Named saved configs for AmneziaWG / OpenVPN (v6.8.6, akma):
 * name + save (persist, multiple), select/delete, real config test
 * (single-protocol test through the real connect path), and a file
 * picker for the ready .conf/.ovpn from phone files. The selected
 * config text stays in config_<id> where the engine reads it, and
 * its name in config_<id>_selected_name for Home.
 */
@Composable
fun SavedConfigBody(def: MethodDef) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var tick by remember(def.id) { mutableIntStateOf(0) }
    // v6.8.8 clear-fields fix: LazyColumn disposal re-created this
    // body and the initializer re-read config_<id>, so registered
    // name/text "came back". A persisted cleared flag keeps fields
    // empty across recomposition/re-entry until user picks/types.
    var fieldsCleared by remember(def.id) {
        mutableStateOf(Prefs.bool("cfg_fields_cleared_${def.id}"))
    }
    fun markCleared(v: Boolean) {
        fieldsCleared = v
        Prefs.setBool("cfg_fields_cleared_${def.id}", v)
    }
    var name by remember(def.id) { mutableStateOf("") }
    var text by remember(def.id) {
        mutableStateOf(if (Prefs.bool("cfg_fields_cleared_${def.id}"))
            "" else Prefs.str("config_${def.id}", ""))
    }
    var ovpnUser by remember(def.id) { mutableStateOf("") }
    var ovpnPass by remember(def.id) { mutableStateOf("") }
    val selectedName = remember(def.id, tick) {
        Prefs.str("config_${def.id}_selected_name", "")
    }
    val saved = remember(def.id, tick) {
        try {
            val arr = org.json.JSONArray(
                Prefs.str("saved_configs_${def.id}", "[]"))
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val n = o.optString("name"); val c = o.optString("text")
                if (n.isNotBlank() && c.isNotBlank()) n to c else null
            }
        } catch (_: Throwable) { emptyList() }
    }
    fun persist(list: List<Pair<String, String>>) {
        val arr = org.json.JSONArray()
        list.forEach { (n, c) ->
            arr.put(org.json.JSONObject().put("name", n).put("text", c))
        }
        Prefs.setStr("saved_configs_${def.id}", arr.toString())
    }
    fun select(nm: String, cfg: String) {
        // v6.12.0 (akma): selecting a saved config must NOT bring
        // its code back into the input fields. Selection lives in
        // prefs (the connect path reads it); fields stay empty.
        name = ""; text = ""
        ovpnUser = ""; ovpnPass = ""
        markCleared(true)
        Prefs.setStr("config_${def.id}", cfg)
        Prefs.setStr("config_${def.id}_selected_name", nm)
        tick++
    }
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val body = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.readText() ?: ""
                } catch (_: Throwable) { "" }
            }
            if (body.isBlank()) {
                toast(ctx, tr("فایل خوانده نشد", "File could not be read",
                    "فایلەکە نەخوێنرایەوە"))
            } else {
                markCleared(false); text = body
                if (name.isBlank()) {
                    name = uri.lastPathSegment
                        ?.substringAfterLast('/') ?: ""
                }
                toast(ctx, tr("فایل انتخاب شد؛ اسم بگذار و ثبت کن",
                    "File chosen; name it and register",
                    "فایل هەڵبژێردرا؛ ناو بنێ و تۆماری بکە"))
            }
        }
    }
    var showBuilder by remember(def.id) { mutableStateOf(false) }
    if (showBuilder) ConfigBuilderDialog(def,
        onClose = { showBuilder = false }) { nm, cfg ->
        showBuilder = false
        persist(saved.filter { it.first != nm } + (nm to cfg))
        Prefs.setStr("config_${def.id}", cfg)
        Prefs.setStr("config_${def.id}_selected_name", nm)
        name = ""; text = ""; ovpnUser = ""; ovpnPass = ""
        markCleared(true); tick++
        toast(ctx, tr("کانفیگ ساخته و ثبت شد ✅",
            "Config built & registered ✅",
            "کانفیگ دروست و تۆمار کرا ✅"))
    }
    // v6.8.7: QR from gallery.
    val qrLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                QrScan.decode(ctx, uri)
            }
            if (decoded.isNullOrBlank()) toast(ctx, tr(
                "توی این عکس QR پیدا نشد",
                "No QR code found in that image",
                "لەم وێنەیەدا QR نەدۆزرایەوە"))
            else {
                markCleared(false); text = decoded
                toast(ctx, tr(
                    "QR خوانده شد؛ اسم بگذار و ثبت کن",
                    "QR read; name it and register",
                    "QR خوێنرایەوە؛ ناو بنێ و تۆماری بکە"))
            }
        }
    }
    val testState by UiTaskController.testState.collectAsState()
    // v6.11.18 (akma): auto WARP config for AmneziaWG.
    var autoBusy by remember(def.id) { mutableStateOf(false) }
    var autoMsg by remember(def.id) { mutableStateOf("") }
    // AmneziaWG automatic WARP config: one choice inside the
    // «افزودن کانفیگ» menu now, same create/save/select path.
    fun createAutoWarp() {
        if (autoBusy) return
        autoBusy = true
        autoMsg = tr("در حال ساخت کانفیگ خودکار WARP…",
            "Creating automatic WARP config…",
            "دروستکردنی کانفیگی خۆکاری WARP…")
        scope.launch {
            try {
                val (nm, cfg) = WarpAwg.createConfig()
                val cur = try {
                    val arr = org.json.JSONArray(
                        Prefs.str(
                            "saved_configs_${def.id}",
                            "[]"))
                    (0 until arr.length()).mapNotNull { i ->
                        val o = arr.optJSONObject(i)
                            ?: return@mapNotNull null
                        val n = o.optString("name")
                        val c = o.optString("text")
                        if (n.isNotBlank() &&
                            c.isNotBlank()) n to c
                        else null
                    }
                } catch (_: Throwable) { saved }
                persist(cur.filter { it.first != nm } +
                    (nm to cfg))
                Prefs.setStr("config_${def.id}", cfg)
                Prefs.setStr(
                    "config_${def.id}_selected_name", nm)
                name = ""; text = ""
                markCleared(true); tick++
                autoMsg = tr(
                    "کانفیگ خودکار ساخته و انتخاب شد ✅ حالا برگرد صفحهٔ اصلی و وصل شو",
                    "Automatic config created & selected ✅ Go Home and connect",
                    "کانفیگی خۆکار دروست و هەڵبژێردرا ✅ بگەڕێوە سەرەکی و پەیوەست ببە")
            } catch (t: Throwable) {
                autoMsg = tr("نشد: ", "Failed: ",
                    "نەبوو: ") +
                    (t.message ?: t.javaClass.simpleName)
            } finally {
                autoBusy = false
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (def.id == "wireguard_own")
                        tr("کانفیگ وایرگارد خودم",
                            "My WireGuard config",
                            "کانفیگی وایەرگاردی خۆم")
                    else if (def.id == "amneziawg")
                        tr("کانفیگ AmneziaWG", "AmneziaWG config",
                            "کانفیگی AmneziaWG")
                    else tr("پروفایل OpenVPN", "OpenVPN profile",
                        "پرۆفایلی OpenVPN"),
                    fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                if (selectedName.isNotBlank()) {
                    Text(tr("انتخاب‌شده: $selectedName",
                        "Selected: $selectedName",
                        "هەڵبژێردراو: $selectedName"),
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedTextField(name,
                    { name = it; if (fieldsCleared) markCleared(false) },
                    Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text(tr("اسم کانفیگ",
                        "Config name", "ناوی کانفیگ")) })
                Ltr {
                    OutlinedTextField(text,
                        { text = it; if (fieldsCleared) markCleared(false) },
                        Modifier.fillMaxWidth().height(130.dp),
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            textDirection = TextDirection.Ltr),
                        placeholder = {
                            Text(if (def.id == "amneziawg")
                                "[Interface]\nPrivateKey = …\nJc = …"
                            else if (def.id == "wireguard_own")
                                "[Interface]\nPrivateKey = …\n[Peer]\nEndpoint = …"
                            else "client\nremote server 1194\n<ca>…</ca>",
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis)
                        })
                }
                if (def.id == "openvpn") {
                    // Optional only: cert-only profiles need neither.
                    OutlinedTextField(ovpnUser, { ovpnUser = it },
                        Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text(tr(
                            "نام کاربری OpenVPN (اگر دارد)",
                            "OpenVPN username (if it has one)",
                            "ناوی بەکارهێنەری OpenVPN (ئەگەر هەیە)")) })
                    OutlinedTextField(ovpnPass, { ovpnPass = it },
                        Modifier.fillMaxWidth(), singleLine = true,
                        visualTransformation =
                            PasswordVisualTransformation(),
                        placeholder = { Text(tr(
                            "رمز OpenVPN (اگر دارد)",
                            "OpenVPN password (if it has one)",
                            "وشەی نهێنی OpenVPN (ئەگەر هەیە)")) })
                    if (text.isNotBlank() &&
                        SingBox.openVpnNeedsAuth(text) &&
                        ovpnUser.isBlank()) Text(tr(
                        "این فایل خط نام کاربری دارد؛ اگر نام کاربری و رمز داری اینجا بنویس، اگر ندارد خالی بگذار.",
                        "This file has an auth line; fill username/password only if it has them.",
                        "ئەم فایلە هێڵی ناوی بەکارهێنەری هەیە؛ تەنها ئەگەر هەیە پڕی بکە."),
                        fontSize = 13.sp)
                }
                // One «افزودن کانفیگ» button; every way in is a
                // choice inside it (no squeezed button rows).
                AddConfigButton(choices = buildList {
                    add(AddConfigChoice(tr(
                        "چسباندن از کلیپ‌بورد",
                        "Paste from clipboard",
                        "لکاندن لە کلیپبۆرد")) {
                        val cm = ctx.getSystemService(
                            Context.CLIPBOARD_SERVICE)
                            as ClipboardManager
                        markCleared(false)
                        text = cm.primaryClip?.getItemAt(0)?.text
                            ?.toString() ?: ""
                    })
                    add(AddConfigChoice(tr(
                        "انتخاب فایل", "Choose file",
                        "هەڵبژاردنی فایل")) {
                        fileLauncher.launch(arrayOf("*/*"))
                    })
                    add(AddConfigChoice(tr(
                        "اسکن QR از گالری",
                        "Scan QR from gallery",
                        "سکانى QR لە گالێری")) {
                        qrLauncher.launch(arrayOf("image/*"))
                    })
                    add(AddConfigChoice(tr(
                        "ساخت کانفیگ", "Build config",
                        "دروستکردنی کانفیگ")) {
                        showBuilder = true
                    })
                    if (def.id == "amneziawg") add(AddConfigChoice(
                        if (autoBusy) tr("در حال ساخت…",
                            "Creating…", "دروستکردن…")
                        else tr("ساخت کانفیگ خودکار",
                            "Create automatic config",
                            "دروستکردنی کانفیگی خۆکار"),
                        enabled = !autoBusy) { createAutoWarp() })
                })
                if (def.id == "amneziawg" &&
                    autoMsg.isNotBlank()) {
                    Text(autoMsg, fontSize = 13.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(modifier = Modifier.weight(1f),
                        onClick = {
                        val nm = name.trim()
                        var cfg = text.trim()
                        if (def.id == "openvpn" &&
                            (ovpnUser.isNotBlank() ||
                                ovpnPass.isNotBlank())) {
                            cfg = cfg.lines().filterNot {
                                Regex("(?i)^\\s*(username|user|password|pass)\\s*=")
                                    .containsMatchIn(it)
                            }.joinToString("\n").trim() +
                                "\nusername=${ovpnUser.trim()}" +
                                "\npassword=${ovpnPass.trim()}"
                        }
                        if (nm.isBlank() || cfg.isBlank()) {
                            toast(ctx, tr("اسم و کانفیگ را بنویس",
                                "Write a name and the config",
                                "ناو و کانفیگ بنووسە"))
                        } else {
                            persist(saved.filter { it.first != nm } +
                                (nm to cfg))
                            Prefs.setStr("config_${def.id}", cfg)
                            Prefs.setStr(
                                "config_${def.id}_selected_name", nm)
                            // v6.8.7 (akma's photo): after registering,
                            // the name and config fields clear
                            // themselves; the saved config stays in
                            // the list below and stays selected.
                            name = ""; text = ""
                            ovpnUser = ""; ovpnPass = ""
                            markCleared(true); tick++
                            toast(ctx, tr("کانفیگ ثبت شد ✅",
                                "Config registered ✅",
                                "کانفیگ تۆمار کرا ✅"))
                        }
                    }) {
                        Text(tr("ثبت کانفیگ", "Register config",
                            "تۆمارکردنی کانفیگ"))
                    }
                    OutlinedButton(enabled = !testState.running,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val cfg = text.trim().ifBlank {
                                Prefs.str("config_${def.id}", "")
                            }
                            if (cfg.isBlank()) {
                                toast(ctx, tr("اول کانفیگ را بگذار",
                                    "Put a config first",
                                    "سەرەتا کانفیگ دابنێ"))
                            } else {
                                // Test the config in the box through
                                // the real connect path.
                                Prefs.setStr("config_${def.id}", cfg)
                                if (name.isNotBlank()) Prefs.setStr(
                                    "config_${def.id}_selected_name",
                                    name.trim())
                                UiTaskController.startSingleTest(def)
                            }
                        }) {
                        Text(if (testState.running &&
                            testState.testingId == def.id)
                            tr("در حال تست…", "Testing…",
                                "تاقیکردنەوە…")
                        else tr("تست کانفیگ", "Test config",
                            "تاقیکردنەوەی کانفیگ"))
                    }
                }
                if (testState.progress.isNotBlank()) {
                    Text(testState.progress, fontSize = 13.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                // Real measured ping of THIS config, from the real
                // connect-path test (never a fake number).
                val result = testState.results[def.id]
                    ?: Prefs.str("test_result_${def.id}", "")
                if (result.isNotBlank() && result != "…") {
                    Text(result, fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (result.startsWith("✅"))
                            Color(0xFF2ECC71) else Color(0xFFE57373))
                }
            }
        }
        if (saved.isNotEmpty()) {
            Text(tr("کانفیگ‌های ثبت‌شده", "Saved configs",
                "کانفیگە تۆمارکراوەکان"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            saved.forEach { (nm, cfg) ->
                GlassPanel(Modifier.fillMaxWidth(),
                    selected = selectedName == nm,
                    onClick = { select(nm, cfg) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(nm, Modifier.weight(1f),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        if (selectedName == nm) Text("✅  ",
                            fontSize = 16.sp)
                        OutlinedButton(onClick = {
                            select(nm, cfg)
                            UiTaskController.startSingleTest(def)
                        }) {
                            Text(tr("تست", "Test", "تاقیکردنەوە"))
                        }
                        Spacer(Modifier.width(6.dp))
                        OutlinedButton(onClick = {
                            persist(saved.filter { it.first != nm })
                            if (selectedName == nm) Prefs.setStr(
                                "config_${def.id}_selected_name", "")
                            tick++
                        }) {
                            Text(tr("حذف", "Delete", "سڕینەوە"))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ConfigBox(def: MethodDef) {
    val ctx = LocalContext.current
    val key = "config_${def.id}"
    var fieldsCleared by remember(def.id) {
        mutableStateOf(Prefs.bool("cfg_fields_cleared_${def.id}"))
    }
    fun markCleared(v: Boolean) {
        fieldsCleared = v
        Prefs.setBool("cfg_fields_cleared_${def.id}", v)
    }
    var text by remember(def.id) { mutableStateOf(
        // Geph account code is stored encrypted; never show the blob.
        // Cleared flag: after save fields stay empty (v6.8.8).
        if (def.id == "geph" ||
            Prefs.bool("cfg_fields_cleared_${def.id}")) ""
        else Prefs.str(key, "")) }
    val parsed = remember(text) {
        if (text.isBlank()) null else Xray.parseAny(text)
    }
    val parsedSb = remember(text) {
        if (text.isBlank()) null else SingBox.parseAny(text)
    }
    val isGeph = def.id == "geph"
    // v6.8.7 (akma): every file-config protocol gets a file picker
    // and QR-from-gallery like AmneziaWG/OpenVPN, plus its own
    // «ساخت کانفیگ» builder. Geph is an account key, not a config.
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var showBuilder by remember(def.id) { mutableStateOf(false) }
    if (showBuilder) ConfigBuilderDialog(def,
        onClose = { showBuilder = false }) { _, cfg ->
        showBuilder = false
        markCleared(false); text = cfg
        Prefs.setStr(key, cfg)
        if (def.id == "outline")
            com.kurd.vpn.core.FreeExtras
                .addManualOutlineKey(cfg)
        toast(ctx, tr("کانفیگ ساخته و ذخیره شد ✅",
            "Config built & saved ✅", "کانفیگ دروست و پاشەکەوت کرا ✅"))
    }
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val body = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.readText() ?: ""
                } catch (_: Throwable) { "" }
            }
            if (body.isBlank()) toast(ctx, tr(
                "فایل خوانده نشد", "File could not be read",
                "فایلەکە نەخوێنرایەوە"))
            else {
                markCleared(false); text = body
                toast(ctx, tr("فایل انتخاب شد؛ ذخیره را بزن",
                    "File chosen; tap Save",
                    "فایل هەڵبژێردرا؛ پاشەکەوت بکە"))
            }
        }
    }
    val qrLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                QrScan.decode(ctx, uri)
            }
            if (decoded.isNullOrBlank()) toast(ctx, tr(
                "توی این عکس QR پیدا نشد",
                "No QR code found in that image",
                "لەم وێنەیەدا QR نەدۆزرایەوە"))
            else {
                markCleared(false); text = decoded
                toast(ctx, tr("QR خوانده شد؛ ذخیره را بزن",
                    "QR read; tap Save",
                    "QR خوێنرایەوە؛ پاشەکەوت بکە"))
            }
        }
    }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                when (def.id) {
                    "geph" -> tr("کلید حساب گف را اینجا بگذار", "Put your Geph account key here",
                        "کلیلی هەژماری گەف")
                    "outline" -> tr("کلید اوتلاین (ss://)",
                        "Outline key (ss://)", "کلیلی ئاوتڵاین (ss://)")
                    "private" -> tr("اشتراک / کانفیگ اختصاصی تو",
                        "Your private subscription / config",
                        "بەشداری / کانفیگی تایبەتی خۆت")
                    "brook" -> tr("لینک brook:// یا مشخصات سرور Brook",
                        "brook:// link or Brook server fields",
                        "بەستەری brook://")
                    "amneziawg" -> tr("کانفیگ AmneziaWG (.conf)",
                        "AmneziaWG config (.conf)", "کانفیگی AmneziaWG")
                    "openvpn" -> tr("پروفایل OpenVPN (.ovpn)",
                        "OpenVPN profile (.ovpn)", "پرۆفایلی OpenVPN")
                    "hysteria2" -> "کانفیگ Hysteria2"
                    "tuic" -> "کانفیگ TUIC"
                    "shadowtls" -> "کانفیگ ShadowTLS"
                    "naiveproxy" -> "کانفیگ NaiveProxy"
                    else -> tr("کانفیگ ", "Config: ", "کانفیگی ") +
                        methodName(def)
                },
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
            )
            if (isGeph) {
                Text(
                    if (Prefs.str(key, "").isNotBlank())
                        tr("✅ کلید ذخیره شد", "✅ Key saved", "✅ کلیلەکە پاشەکەوت کرا")
                    else tr("❌ هنوز کلید نداری؛ بدون کلید وصل نمی‌شود",
                        "❌ No key yet; it cannot connect without one",
                        "❌ هێشتا کلیت نییە"),
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(tr("1. برنامهٔ رسمی گف را دانلود و نصب کن. 2. داخلش حساب رایگان بساز. 3. کلید حسابت را کپی کن. 4. اینجا بچسبان و «ذخیرهٔ کلید» را بزن. کلید را نگه دار؛ گم شود حساب گم می‌شود.",
                    "Create the free account in the official Geph app, copy the account key from there and paste it here. Keep the key safe.",
                    "هەژماری خۆڕایی لە بەرنامەی فەرمیی گەف دروست بکە."),
                    fontSize = 13.sp)
                OutlinedButton(onClick = {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://geph.io/en/download")))
                }) {
                    Text(tr("دانلود برنامهٔ رسمی گف", "Download the official Geph app",
                        "وەرگرتنی بەرنامەی فەرمیی گەف"))
                }
            }
            Ltr {
                OutlinedTextField(
                    value = text, onValueChange = {
                        text = it; if (fieldsCleared) markCleared(false)
                    },
                    modifier = Modifier.fillMaxWidth()
                        .height(if (isGeph) 64.dp else 130.dp),
                    singleLine = isGeph,
                    visualTransformation = if (isGeph)
                        PasswordVisualTransformation()
                    else VisualTransformation.None,
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace, fontSize = 12.5.sp,
                        textDirection = TextDirection.Ltr),
                    placeholder = {
                        Text(when (def.id) {
                            "geph" -> "کلید حساب گف را اینجا بچسبان"
                            "hysteria2" -> "hysteria2://…"
                            "tuic" -> "tuic://…"
                            "shadowtls" -> "shadowtls://…"
                            "naiveproxy" -> "naive+https://…"
                            "outline" -> "ss://…"
                            "brook" -> "brook://…  یا  server=host:port\npassword=…"
                            "amneziawg" -> "[Interface]\nPrivateKey = …\nJc = …"
                            "openvpn" -> "client\nremote server 1194\n<ca>…</ca>"
                            else -> "vless://… / vmess://… / trojan://… / ss://…"
                        }, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    },
                )
            }
            // One «افزودن کانفیگ» button (paste / file / QR /
            // build as choices inside it). Geph is an account
            // key, not a config: it keeps save-key + paste only.
            if (!isGeph) AddConfigButton(choices = buildList {
                add(AddConfigChoice(tr(
                    "چسباندن از کلیپ‌بورد",
                    "Paste from clipboard",
                    "لکاندن لە کلیپبۆرد")) {
                    val cm = ctx.getSystemService(
                        Context.CLIPBOARD_SERVICE)
                        as ClipboardManager
                    markCleared(false)
                    text = cm.primaryClip?.getItemAt(0)?.text
                        ?.toString() ?: ""
                })
                add(AddConfigChoice(tr(
                    "انتخاب فایل", "Choose file",
                    "هەڵبژاردنی فایل")) {
                    fileLauncher.launch(arrayOf("*/*"))
                })
                add(AddConfigChoice(tr(
                    "اسکن QR از گالری",
                    "Scan QR from gallery",
                    "سکانى QR لە گالێری")) {
                    qrLauncher.launch(arrayOf("image/*"))
                })
                if (def.id in BuilderMethodIds) add(AddConfigChoice(
                    tr("ساخت کانفیگ", "Build config",
                        "دروستکردنی کانفیگ")) {
                    showBuilder = true
                })
            })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(modifier = Modifier.weight(1f),
                    onClick = {
                    val value = text.trim()
                    if (isGeph) {
                        // Account key, not a config: validate format,
                        // never run it through a config parser.
                        if (value.matches(Regex("^[A-Za-z0-9+/=_-]{20,}$"))) {
                            SecretStore.put(key, value)
                            text = ""; markCleared(true)
                            toast(ctx, tr("کلید ذخیره شد", "Key saved",
                                "کلیلەکە پاشەکەوت کرا"))
                        } else {
                            toast(ctx, tr("کلید حساب گف درست نیست؛ کامل و بدون فاصله بچسبان",
                                "That Geph account key is not valid; paste it whole, no spaces",
                                "کلیلی هەژماری گەف دروست نییە"))
                        }
                    } else {
                        Prefs.setStr(key, value)
                        if (def.id == "outline")
                            com.kurd.vpn.core.FreeExtras
                                .addManualOutlineKey(value)
                        text = ""; markCleared(true)
                        toast(ctx, when {
                            parsed != null ->
                                "✅ ${Xray.safeName(parsed.name)} · ${parsed.address}:${parsed.port}"
                            parsedSb != null ->
                                "✅ ${Xray.safeName(parsedSb.name)} · ${parsedSb.address}:" +
                                    "${parsedSb.port} (sing-box)"
                            value.contains('=') || value.startsWith("tt://") ||
                                value.startsWith("brook://") ->
                                tr("ذخیره شد", "Saved", "پاشەکەوت کرا")
                            else -> tr("ذخیره شد، ولی کانفیگ خوانده نشد",
                                "Saved, but the config did not parse",
                                "پاشەکەوت کرا، بەڵام کانفیگەکە نەخوێنرایەوە")
                        })
                    }
                }) { Text(if (isGeph) tr("ذخیرهٔ کلید", "Save key",
                    "پاشەکەوتی کلیل") else tr("ذخیره", "Save", "پاشەکەوت")) }
                if (isGeph) OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                        as ClipboardManager
                    markCleared(false)
                    text = (cm.primaryClip?.getItemAt(0)?.text?.toString() ?: "").trim()
                }) { Text(tr("چسباندن", "Paste", "لکاندن")) }
            }
            if (!isGeph && parsed != null) Ltr {
                Text("✅ ${parsed.protocol} · ${parsed.address}:${parsed.port}",
                    fontSize = 13.sp, color = Color(0xFF2ECC71),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else if (!isGeph && parsedSb != null) Ltr {
                Text("✅ ${parsedSb.protocol} · ${parsedSb.address}:" +
                    "${parsedSb.port} · sing-box",
                    fontSize = 13.sp, color = Color(0xFF2ECC71),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!isGeph) QrShareButton {
                text.trim().ifBlank { Prefs.str(key, "") }
                    .lines().firstOrNull { it.contains("://") }
                    ?: text.trim().ifBlank { null }
            }
        }
    }
}

@Composable
fun PoolBox(def: MethodDef) {
    // Auto-fetch protocols (quick/scout/flux/jump/mami/free) fetch
    // the best config themselves: NO add-config / subscription
    // section here, only the fetch-and-test button (Akam).
    val pool by UiTaskController.poolState.collectAsState()
    val status = pool.status
    val busy = pool.running
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("استخر کانفیگ", "Config pool", "کۆگای کانفیگ"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr("خودش کانفیگ‌های رایگان را می‌گیرد، واقعی تست می‌کند و بهترین را نگه می‌دارد؛ کانفیگی لازم نیست بگذاری.",
                "It fetches free configs itself, tests them for real and keeps the best; nothing to add.",
                "خۆی کانفیگەکان دەهێنێت و باشترینەکە هەڵدەگرێت."),
                fontSize = 13.sp, lineHeight = 19.sp,
                color = KurdColors.TextDim)
            if (status.isNotBlank()) Text(status, fontSize = 14.sp)
            Button(enabled = !busy, onClick = {
                UiTaskController.startPoolFetch()
            }, modifier = Modifier.fillMaxWidth().height(54.dp)) {
                Text(tr("گرفتن و تست کانفیگ‌ها", "Fetch & test configs",
                    "وەرگرتن و تاقیکردنەوەی کانفیگەکان"))
            }
        }
    }
}

data class DnsEntry(val name: String, val ip: String, val note: String)

val DnsList = listOf(
    DnsEntry("شکن", "178.22.122.100", "ضدتحریم ایرانی"),
    DnsEntry("شکن 2", "185.51.200.2", "ضدتحریم ایرانی"),
    DnsEntry("الکترو", "78.157.42.100", "ضدتحریم ایرانی"),
    DnsEntry("الکترو 2", "78.157.42.101", "ضدتحریم ایرانی"),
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
    val selected = prefStr("dns_sanction_server", "178.22.122.100")
    val dnsState by UiTaskController.dnsListState.collectAsState()
    val pings = dnsState.pings
    val testing = dnsState.running
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "head") {
            ScreenHeader(tr("لیست DNS", "DNS list", "لیستی DNS"), back)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHelpChip("dns_changer")
            }
            Spacer(Modifier.height(8.dp))
            Button(enabled = !testing, onClick = {
                UiTaskController.startDnsListTest()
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
                Prefs.setStr("dns_changer_primary", e.ip)
                Prefs.setStr("dns_selected_name", e.name)
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.name, fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text("${e.ip} · ${e.note}", fontSize = 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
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
            if (def.id == "iran_config") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("تکه‌تکه‌کردن ClientHello",
                            "Fragment ClientHello", "پارچەکردنی ClientHello"),
                            fontSize = 14.sp)
                    }
                    Switch(fragment, { Prefs.setBool("sni_fragment", it) })
                }
                var fragLen by remember {
                    mutableStateOf(Prefs.str("sni_fragment_length", "100-200"))
                }
                var fragDelay by remember {
                    mutableStateOf(Prefs.str("sni_fragment_delay", "10-20"))
                }
                val ctx = LocalContext.current
                Text(tr("اندازهٔ تکه (بایت)", "Fragment size (bytes)", "قەبارەی پارچە"),
                    fontSize = 14.sp)
                Ltr {
                    OutlinedTextField(fragLen, { fragLen = it },
                        Modifier.fillMaxWidth(), singleLine = true,
                        textStyle = LtrTextStyle,
                        placeholder = { Text("100-200") })
                }
                Text(tr("تأخیر بین تکه‌ها (میلی‌ثانیه)", "Fragment delay (ms)", "دواکەوتنی پارچە"),
                    fontSize = 14.sp)
                Ltr {
                    OutlinedTextField(fragDelay, { fragDelay = it },
                        Modifier.fillMaxWidth(), singleLine = true,
                        textStyle = LtrTextStyle,
                        placeholder = { Text("10-20") })
                }
                Button(onClick = {
                    if (fragLen.trim().matches(Regex("^\\d+(-\\d+)?$")))
                        Prefs.setStr("sni_fragment_length", fragLen.trim())
                    if (fragDelay.trim().matches(Regex("^\\d+(-\\d+)?$")))
                        Prefs.setStr("sni_fragment_delay", fragDelay.trim())
                    toast(ctx, L("save"))
                }) { Text(tr("ذخیره", "Save", "پاشەکەوت")) }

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
            if (def.id in listOf(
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
        "telegram_local" -> TelegramLocalBody()
        "widget" -> WidgetBody()
        else -> ToolsBody(openSub)
    }
}

@Composable
fun TelegramLocalBody() {
    val ctx = LocalContext.current
    var running by remember {
        mutableStateOf(com.kurd.vpn.core.LocalTgProxy.running) }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("پروکسی تلگرام محلی",
                "Local Telegram proxy", "پرۆکسیی ناوخۆیی تەلەگرام"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr("1. روشنش کن.\n2. «باز کردن در تلگرام» را بزن و پروکسی را تأیید کن.\n3. KURD VPN را نبند؛ پروکسی روی خود گوشی کار می‌کند.\nفقط تلگرام از آن رد می‌شود؛ VPN کامل نیست و بقیهٔ برنامه‌ها فیلترشکن نمی‌شوند. کانال تبلیغاتی و پروکسی غریبه ندارد.",
                "1. Turn it on.\n2. Open in Telegram and confirm.\n3. Keep KURD VPN open.\nTelegram only, not a full VPN.",
                "تەنیا تەلەگرامە، VPNی تەواو نییە."),
                fontSize = 13.sp)
            Button(modifier = Modifier.fillMaxWidth()
                .height(50.dp), onClick = {
                if (running) {
                    com.kurd.vpn.core.LocalTgProxy.stop()
                    running = false
                } else {
                    val msg = com.kurd.vpn.core.LocalTgProxy.start()
                    running = com.kurd.vpn.core.LocalTgProxy.running
                    toast(ctx, msg)
                }
            }) {
                Text(if (running) tr("خاموش کن", "Turn off", "بیکوژێنەرەوە")
                    else tr("روشن کن", "Turn on", "هەڵیبکە"))
            }
            Button(modifier = Modifier.fillMaxWidth()
                .height(50.dp), enabled = running, onClick = {
                try {
                    ctx.startActivity(android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(
                            com.kurd.vpn.core.LocalTgProxy.link())))
                } catch (_: Throwable) {
                    toast(ctx, tr("تلگرام پیدا نشد",
                        "Telegram not found", "تەلەگرام نەدۆزرایەوە"))
                }
            }) {
                Text(tr("باز کردن در تلگرام", "Open in Telegram",
                    "لە تەلەگرام بیکەرەوە"))
            }
        }
    }
}

@Composable
fun TelegramBody() {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    // v6.8.7: QR from gallery + file picker for proxy links.
    val qrLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                QrScan.decode(ctx, uri)
            }
            if (decoded.isNullOrBlank()) toast(ctx, tr(
                "توی این عکس QR پیدا نشد",
                "No QR code found in that image",
                "لەم وێنەیەدا QR نەدۆزرایەوە"))
            else link = decoded
        }
    }
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val body = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.readText() ?: ""
                } catch (_: Throwable) { "" }
            }
            val found = Regex("tg://proxy\\?\\S+|https://t\\.me/proxy\\?\\S+")
                .find(body)?.value
            if (found == null) toast(ctx, tr(
                "توی این فایل لینک پروکسی پیدا نشد",
                "No proxy link in that file",
                "لەم فایلەدا بەستەری پرۆکسی نییە"))
            else link = found
        }
    }
    val saved = prefStr("tg_proxies", "")
    val proxies = remember(saved) { saved.lines().filter { it.isNotBlank() } }
    val pings by UiTaskController.telegramPings.collectAsState()
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("پروکسی‌های تلگرام", "Telegram proxies",
                "پرۆکسییەکانی تەلەگرام"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Ltr {
                OutlinedTextField(link, { link = it },
                    Modifier.fillMaxWidth(), textStyle = LtrTextStyle,
                    placeholder = {
                        Text("tg://proxy?server=…&port=…&secret=…",
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    })
            }
            // One «افزودن پروکسی» button; paste / QR / file are
            // choices inside it, ثبت پروکسی below saves it.
            AddConfigButton(
                label = tr("افزودن پروکسی", "Add proxy",
                    "زیادکردنی پرۆکسی"),
                choices = listOf(
                    AddConfigChoice(tr(
                        "چسباندن از کلیپ‌بورد",
                        "Paste from clipboard",
                        "لکاندن لە کلیپبۆرد")) {
                        val cm = ctx.getSystemService(
                            Context.CLIPBOARD_SERVICE)
                            as ClipboardManager
                        link = cm.primaryClip?.getItemAt(0)?.text
                            ?.toString()?.trim() ?: ""
                    },
                    AddConfigChoice(tr(
                        "اسکن QR از گالری",
                        "Scan QR from gallery",
                        "سکانى QR لە گالێری")) {
                        qrLauncher.launch(arrayOf("image/*"))
                    },
                    AddConfigChoice(tr(
                        "انتخاب فایل", "Choose file",
                        "هەڵبژاردنی فایل")) {
                        fileLauncher.launch(arrayOf("*/*"))
                    },
                ))
            Button(modifier = Modifier.fillMaxWidth()
                .height(50.dp), onClick = {
                val l = link.trim()
                if (l.contains("proxy")) {
                    Prefs.setStr("tg_proxies",
                        (proxies + l).distinct().joinToString("\n"))
                    link = ""
                } else toast(ctx, tr("لینک پروکسی درست نیست",
                    "That proxy link is not valid",
                    "بەستەری پرۆکسییەکە دروست نییە"))
            }) { Text(tr("ثبت پروکسی", "Register proxy",
                "تۆمارکردنی پرۆکسی")) }
        }
    }
    proxies.forEach { p ->
        val server = Regex("server=([^&]+)").find(p)?.groupValues?.get(1) ?: ""
        val port = Regex("port=(\\d+)").find(p)?.groupValues?.get(1)
            ?.toIntOrNull() ?: 443
        GlassPanel(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Ltr {
                        Text("$server:$port", fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    PingBadge(pings[p])
                }
                OutlinedButton(onClick = {
                    UiTaskController.startTelegramPing(p, server, port)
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
    val result by UiTaskController.toolResult.collectAsState()
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (result.isNotBlank()) Text(result, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    UiTaskController.startToolPing()
                }) { Text(tr("پینگ تونل", "Tunnel ping", "پینگی تونێل")) }
                OutlinedButton(onClick = {
                    UiTaskController.startToolExitInfo()
                }) { Text(tr("آی‌پی خروجی", "Exit IP", "IPی دەرچوون")) }
            }
            OutlinedButton(onClick = { openSub("dns") }) {
                Text(tr("تست DNSها", "Test DNS servers",
                    "تاقیکردنەوەی DNSەکان"))
            }
            SpeedTestCard()
        }
    }
    OperatorScannerCard()
}

@Composable
fun AiBody(accent: Color) {
    val route = prefStr("ai_method", "auto")
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(L("ai_route"), fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp)
            ChoiceChips(
                listOf("auto" to tr("خودکار — بهترین تنظیم",
                        "Auto — best settings", "خۆکار — باشترین"),
                    "psiphon_wg" to "سایفون + وایرگارد (آمریکا)",
                    "psiphon_wgmasque" to "سایفون + وایرگارد روی ماسک (آمریکا)",
                    "psiphon_masque" to "سایفون + ماسک (آمریکا)"),
                route, dotKey = "ai_method",
            ) { Prefs.setStr("ai_method", it) }
            Text(tr("1. اگر راه انتخابی وصل نشد، خودش راه‌های " +
                    "بعدی را امتحان می‌کند.\n" +
                    "2. راهی که روی همین شبکه وصل شد ذخیره " +
                    "می‌شود و دفعهٔ بعد اول همان می‌آید.",
                "1. Auto-fallback tries the next routes.\n" +
                    "2. The route that worked on this network " +
                    "is remembered and tried first.",
                "ڕێگای سەرکەوتوو دەپارێزرێت."),
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurface
                    .copy(alpha = 0.65f))
        }
    }
}

@Composable
fun GameBody() {
    val method = prefStr("game_method", "auto")
    val country = prefStr("game_country", "DE")
    val countrySupported = method in
        listOf("auto", "handshake", "psiphon_game")
    // Akam order 2027-01-02 (برعکس): game mode FIRST, then
    // the method (WireGuard-like) on top of it.
    Text(tr("می‌شود هر دو را با هم انتخاب کرد، می‌شود فقط یکی را تکی انتخاب کرد.",
        "Pick both together, or just one single.",
        "دەتوانیت هەردووکیان یان تەنیا یەکێک هەڵبژێریت."),
        fontSize = 13.sp)
    val gamePick = prefStr("game_pick", "both")
    ChoiceChips(
        listOf("both" to tr("هر دو با هم", "Both together", "هەردووک"),
            "method" to tr("فقط روش تکی", "Method only", "تەنیا ڕێگا"),
            "mode" to tr("فقط حالت تکی", "Mode only", "تەنیا شێواز")),
        gamePick,
    ) { Prefs.setStr("game_pick", it) }
    SettingsSectionTitle(tr("۱. حالت گیم", "1. Game mode",
        "١. شێوازی یاری"))
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("روش گیم", "Game route", "ڕێگای یاری"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            ChoiceChips(
                listOf("auto" to tr("خودکار — بهترین تنظیم",
                        "Auto — best settings", "خۆکار — باشترین"),
                    "handshake" to tr("کشور مستقیم کم‌پینگ (پیشنهادی)",
                        "Direct country, low ping (recommended)",
                        "وڵاتی ڕاستەوخۆ، پینگی کەم"),
                    "wg" to tr("وایرگارد", "WireGuard", "وایەرگارد"),
                    "masque" to tr("ماسک", "MASQUE", "ماسک"),
                    "wgmasque" to tr("وایرگارد روی ماسک",
                        "WireGuard over MASQUE", "وایەرگارد لەسەر ماسک"),
                    "wiw" to tr("وارپ در وارپ", "WARP in WARP",
                        "وارپ لە وارپدا"),
                    "psiphon_game" to tr("سایفون کشور گیمینگ",
                        "Psiphon gaming country", "سایفۆنی وڵاتی یاری"),
                    "hy2tuic" to "Hysteria2/TUIC ترکیه/آلمان",
                    "colo_scan" to tr("اسکن وارپ استانبول/دبی/فرانکفورت",
                        "WARP scan Istanbul/Dubai/Frankfurt",
                        "سکانى WARP")),
                method, dotKey = "game_method",
            ) { Prefs.setStr("game_method", it) }
            if (countrySupported) {
                Text(tr("کشور گیمینگ", "Gaming country",
                    "وڵاتی یاری"), fontSize = 14.sp)
                ChoiceChips(
                    listOf("DE" to "آلمان", "NL" to "هلند",
                        "FR" to "فرانسه", "GB" to "بریتانیا",
                        "AT" to "اتریش", "CH" to "سوئیس",
                        "PL" to "لهستان", "CZ" to "چک",
                        "SE" to "سوئد"),
                    country,
                ) { Prefs.setStr("game_country", it) }
            } else {
                Text(tr("این روش کشور انتخابی ندارد؛ کشور واقعی بعد از اتصال نشان داده می‌شود.",
                    "This route has no country choice; the real country shows after connecting.",
                    "ئەم ڕێگایە هەڵبژاردنی وڵاتی نییە."),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.65f))
            }
        }
    }
    SettingsSectionTitle(tr("۲. روش روی حالت گیم", "2. Method on top",
        "٢. ڕێگا لەسەر شێوازی یاری"))
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val tunnelMode = prefStr("game_tunnel_mode", "tunnel")
            Text(tr("حالت و راه اتصال", "Mode & path", "شێواز و ڕێگا"),
                fontSize = 14.sp)
            ChoiceChips(
                listOf("tunnel" to tr("تونل هوشمند · همهٔ بازی از کم‌پینگ‌ترین راه",
                        "Smart tunnel", "تونێلی زیرەک"),
                    "dns" to tr("DNS هوشمند · فقط ورود بازی، خود بازی با اینترنت تو",
                        "Smart DNS", "DNSی زیرەک")),
                tunnelMode, dotKey = "game_tunnel_mode",
            ) { Prefs.setStr("game_tunnel_mode", it) }
            val gameMode = prefStr("game_mode", "auto")
            Text(tr("حالت گیم", "Game mode", "شێوازی یاری"),
                fontSize = 14.sp)
            ChoiceChips(
                listOf("auto" to tr("خودکار", "Auto", "خۆکار"),
                    "pulse" to tr("پالس · پایدارترین", "Pulse · most stable", "پاڵس"),
                    "nitro" to tr("نیترو · سبک‌ترین", "Nitro · lightest", "نیتڕۆ"),
                    "shield" to tr("شیلد · اینترنت سخت‌گیر", "Shield · strict network", "شیلد"),
                    "hyper" to tr("هایپر · حجم کمتر", "Hyper · less data", "هایپەر")),
                gameMode, dotKey = "game_mode",
            ) {
                Prefs.setStr("game_mode", it)
                Prefs.setStr("game_method", when (it) {
                    "pulse" -> "handshake"
                    "nitro" -> "wg"
                    "shield" -> "wgmasque"
                    "hyper" -> "masque"
                    else -> "handshake"
                })
            }
        }
    }
    SettingsSectionTitle(tr("قابلیت‌های گیم", "Game features",
        "تواناکانی یاری"))
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val openAfter = prefBool("game_open_after", false)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("باز شدن بازی بعد از اتصال",
                    "Open game after connect", "کردنەوەی یاری دوای پەیوەندی"),
                    Modifier.weight(1f), fontSize = 14.sp)
                Switch(openAfter, {
                    Prefs.setBool("game_open_after", it) })
            }
            val adaptiveMtu = prefBool("game_adaptive_mtu", true)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("MTU تطبیقی گیم", "Adaptive game MTU",
                        "MTUی گونجاو"),
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(tr("با گم‌شدن بستهٔ زیاد، MTU خودکار کمتر می‌شود تا بازی روان‌تر شود.",
                        "High packet loss lowers MTU automatically.",
                        "بە لەدەستدانی پاکێت MTU کەم دەبێتەوە."),
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.65f))
                }
                Switch(adaptiveMtu, {
                    Prefs.setBool("game_adaptive_mtu", it) })
            }
            val gameOnly = prefBool("game_only_app", false)
            val gamePkg = prefStr("game_app_pkg", "com.tencent.ig")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("فقط بازی از تونل رد بشه",
                        "Only the game through the tunnel",
                        "تەنیا یارییەکە لە تونێلەوە بڕوات"),
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(tr("بقیهٔ برنامه‌ها مستقیم می‌روند تا پینگ بازی بهتر شود.",
                        "Other apps go direct for better game ping.",
                        "بەرنامەکانی تر ڕاستەوخۆ دەڕۆن."),
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.65f))
                }
                Switch(gameOnly, { Prefs.setBool("game_only_app", it) })
            }
            if (gameOnly) {
                ChoiceChips(
                    listOf("com.tencent.ig" to "PUBG Global",
                        "com.pubg.krmobile" to "PUBG Korea",
                        "com.vng.pubgmobile" to "PUBG VN",
                        "com.rekoo.pubgm" to "PUBG TW"),
                    gamePkg,
                ) { Prefs.setStr("game_app_pkg", it) }
                var pkgText by remember(gamePkg) {
                    mutableStateOf(gamePkg)
                }
                Ltr {
                    OutlinedTextField(pkgText, { pkgText = it },
                        Modifier.fillMaxWidth(), singleLine = true,
                        textStyle = LtrTextStyle,
                        placeholder = { Text("com.tencent.ig") })
                }
                OutlinedButton(onClick = {
                    if (pkgText.trim().isNotBlank())
                        Prefs.setStr("game_app_pkg", pkgText.trim())
                }) {
                    Text(tr("ثبت برنامهٔ بازی", "Save game app",
                        "تۆمارکردنی بەرنامەی یاری"))
                }
            }
        }
    }
    GameLagCard()
}

/** v6.13.44 (akma): why is the game lagging? Real measurements,
 *  numbered verdict, said once. */
@Composable
fun GameLagCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("وضعیت اتصال و پینگ · علت لگ بازی",
                "Connection status & ping · lag cause",
                "هۆکاری لگی یاری"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Button(enabled = !busy, modifier = Modifier.fillMaxWidth(),
                onClick = {
                    busy = true; result = tr("در حال اندازه‌گیری…",
                        "Measuring…", "پێوانە دەکرێت…")
                    scope.launch {
                        try {
                            val direct = com.kurd.vpn.core.NetTools
                                .pingThroughSocks(0, timeoutMs = 4_000)
                            val connected = VpnState.state.value in
                                listOf(ConnState.CONNECTED, ConnState.PROXY)
                            val samples = mutableListOf<Long>()
                            var sent = 0
                            if (connected) repeat(10) {
                                sent++
                                val p = com.kurd.vpn.core.NetTools
                                    .pingThroughSocks(Prefs.localPort,
                                        timeoutMs = 4_000)
                                if (p >= 0) samples += p
                            }
                            val tunnel = if (samples.isEmpty()) -1L
                                else samples.sorted()[samples.size / 2]
                            val jitter = if (samples.size >= 2)
                                samples.zipWithNext { a, b ->
                                    kotlin.math.abs(b - a) }
                                    .average().toLong() else -1L
                            val lossPct = if (sent > 0)
                                (sent - samples.size) * 100 / sent
                                else -1
                            if (lossPct >= 0)
                                Prefs.setLong("game_loss_pct",
                                    lossPct.toLong())
                            val exit = if (connected)
                                com.kurd.vpn.core.NetTools
                                    .exitInfoFull(Prefs.localPort, 5_000)
                                else null
                            val lines = mutableListOf<String>()
                            var n = 1
                            lines += "${n++}. پینگ مستقیم خط تو: " +
                                if (direct >= 0) "$direct ms"
                                else "جواب نداد (خط ضعیف/قطع)"
                            if (!connected) {
                                lines += "${n++}. بوستر وصل نیست؛ اول وصلش کن بعد تست لگ بگیر."
                            } else {
                                lines += "${n++}. پینگ داخل تونل: " +
                                    if (tunnel >= 0) "$tunnel ms"
                                    else "جواب نداد؛ تونل مرده است، دوباره وصل شو"
                                if (jitter >= 0) lines +=
                                    "${n++}. نوسان پینگ (جیتر): $jitter ms" +
                                    if (jitter > 60)
                                        " — زیاد است؛ همین لگ می‌سازد، روش/کشور نزدیک‌تر بزن"
                                    else " — خوب است"
                                if (lossPct >= 0) lines +=
                                    "${n++}. گم‌شدن بسته: $lossPct٪ " +
                                    "(${samples.size} از $sent رسید)" +
                                    when {
                                        lossPct == 0 -> " — عالی است"
                                        lossPct <= 10 ->
                                            " — قابل قبول است"
                                        else -> " — زیاد است؛ MTU " +
                                            "تطبیقی از اتصال بعدی " +
                                            "کمترش می‌کند"
                                    }
                                lines += "${n++}. کشور خروجی: " +
                                    (exit?.loc?.ifBlank { "نامشخص" }
                                        ?: "نامشخص") +
                                    if (exit?.loc in listOf("US", "CA"))
                                        " — دور است؛ آلمان/هلند برای بازی بهتر است"
                                    else ""
                                if (tunnel in 0..90 && jitter in 0..60 &&
                                    lossPct in 0..10)
                                    lines += "${n++}. تونل سالم است؛ لگ احتمالاً از سرور خود بازی یا شلوغی خط است."
                            }
                            result = lines.joinToString("\n")
                        } catch (t: Throwable) {
                            result = tr("نشد: ", "Failed: ", "نەبوو: ") +
                                (t.message ?: t.javaClass.simpleName)
                        } finally { busy = false }
                    }
                }) {
                Text(if (busy) "…" else tr("چرا بازی لگ دارد؟",
                    "Why is my game lagging?", "بۆچی یارییەکە لگ دەکات؟"))
            }
            if (result.isNotBlank()) Text(result, fontSize = 13.5.sp,
                lineHeight = 21.sp)
        }
    }
}

/** Lantern own settings: only real knobs. Free tier has no country
 *  choice in Radiance for this app; say so instead of faking one. */
@Composable
fun LanternBody(openSub: (String) -> Unit) {
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("تنظیمات لنترن", "Lantern settings", "ڕێکخستنی لانتێرن"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            val ctx = LocalContext.current
            OutlinedButton(onClick = {
                // Stale anonymous identity from earlier broken builds
                // can make config fetch fail forever; reset it.
                java.io.File(ctx.filesDir, "lantern").deleteRecursively()
                java.io.File(ctx.filesDir, "lantern-logs").deleteRecursively()
                Prefs.setStr("lantern_device_id", "")
                toast(ctx, tr("دادهٔ لنترن پاک شد؛ دوباره روشنش کن",
                    "Lantern data cleared; turn it on again",
                    "داتای لانتێرن پاک کرایەوە"))
            }) {
                Text(tr("پاک کردن دادهٔ لنترن", "Clear Lantern data",
                    "پاککردنەوەی داتای لانتێرن"))
            }
        }
    }
}


/** v6.13.44 item 11: WARP chosen country settings. */
@Composable
fun WarpCountryBody() {
    val cc = prefStr("warp_country_cc", "DE")
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("کشور خروجی وارپ", "WARP exit country",
                "وڵاتی دەرچوونی WARP"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr(
                "1. کشور را انتخاب کن و از صفحه اصلی وصل شو.\n" +
                    "2. اول وارپ وصل می‌شود، بعد پروکسی رایگان " +
                    "همان کشور پشتش می‌آید.\n" +
                    "3. کشور فقط با خروجی واقعی اثبات می‌شود؛ " +
                    "اگر اثبات نشد وصل نمی‌شود.",
                "1. Pick a country and connect from Home.\n" +
                    "2. WARP connects first, then a free proxy " +
                    "of that country chains after it.\n" +
                    "3. Country is proven from the real exit.",
                "1. وڵات هەڵبژێرە و لە سەرەکییەوە پەیوەست ببە."),
                fontSize = 13.sp)
            Text(tr(
                "⚠️ صاحب پروکسی رایگان ناشناس است و می‌تواند " +
                    "ترافیک رمزنشده را ببیند. برای بانک، حساب " +
                    "حساس و کار مهم استفاده نکن.",
                "⚠️ The free proxy owner is unknown and can " +
                    "see unencrypted traffic. Never use it for " +
                    "banking or sensitive accounts.",
                "⚠️ خاوەنی پرۆکسییە خۆڕاییەکە نەناسراوە."),
                fontSize = 13.sp, color = Color(0xFFFF4D62),
                fontWeight = FontWeight.Bold)
            ChoiceChips(
                listOf("DE", "NL", "FR", "GB", "US", "CA", "TR",
                    "JP", "SG", "SE", "CH", "PL", "IT", "ES")
                    .map { it to "${flagEmoji(it)} " +
                        countryFaName(it) },
                cc,
            ) { Prefs.setStr("warp_country_cc", it) }
            Text(tr("کشور انتخابی: ", "Chosen: ",
                "هەڵبژێردراو: ") + "${flagEmoji(cc)} " +
                countryFaName(cc), fontSize = 13.sp)
        }
    }
}

/** v6.13.44 item 2: Tor bridge manager. Fetches fresh lines
 *  when the official site gives them, tests each line on this
 *  network with real classic Tor, keeps the working one. */
@Composable
fun TorBridgeManager(onWorking: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember {
        mutableStateOf(Prefs.str("tor_bridge_status", ""))
    }
    Text(tr("مدیر پل تور (برای قطعی)",
        "Tor bridge manager (for shutdowns)",
        "بەڕێوەبەری پردی تۆر"),
        fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    Text(tr(
        "1. «تست پل‌ها» هر خط پل را روی اینترنت خودت واقعی " +
            "امتحان می‌کند و سالم را نگه می‌دارد.\n" +
            "2. اگر خطی نداری، از ربات تلگرام @GetBridgesBot " +
            "با /obfs4 یا /webtunnel پل بگیر و اینجا بچسبان.",
        "1. Test bridges really tries each line on your " +
            "network and keeps the working one.\n" +
            "2. No lines? Get them from @GetBridgesBot on " +
            "Telegram with /obfs4 or /webtunnel and paste here.",
        "1. پردەکان لەسەر ئینتەرنێتەکەی خۆت تاقی دەکرێنەوە."),
        fontSize = 12.5.sp,
        color = MaterialTheme.colorScheme.onSurface
            .copy(alpha = 0.65f))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !busy, onClick = {
            busy = true
            status = tr("در حال گرفتن پل تازه…",
                "Fetching fresh bridges…", "وەرگرتنی پرد…")
            scope.launch {
                val fresh = try {
                    com.kurd.vpn.core.FreeExtras.fetchTorBridges()
                } catch (_: Throwable) { emptyList() }
                busy = false
                status = if (fresh.isEmpty()) tr(
                    "سایت رسمی پل بدون بررسی انسانی نداد. از " +
                        "ربات تلگرام @GetBridgesBot پل بگیر و " +
                        "در خانه بالا بچسبان.",
                    "The official site gave no bridges without " +
                        "a human check. Get lines from " +
                        "@GetBridgesBot and paste them above.",
                    "پرد نەدرا؛ لە @GetBridgesBot وەریبگرە.")
                else {
                    onWorking(fresh.joinToString("\n"))
                    tr("${fresh.size} خط پل تازه ذخیره شد؛ " +
                        "حالا «تست پل‌ها» را بزن.",
                        "${fresh.size} fresh bridge lines " +
                            "saved; now tap Test bridges.",
                        "${fresh.size} هێڵی پرد پاشەکەوت کرا.")
                }
                Prefs.setStr("tor_bridge_status", status)
            }
        }) { Text(tr("گرفتن پل تازه", "Get fresh bridges",
            "وەرگرتنی پردی نوێ")) }
        OutlinedButton(enabled = !busy, onClick = {
            val lines = (Prefs.str("tor_bridge_lines", "").lines()
                .map { it.trim() }.filter { it.isNotEmpty() } +
                com.kurd.vpn.core.Aether.SNOWFLAKE_BRIDGES)
                .distinct().take(5)
            busy = true
            scope.launch {
                var working = ""
                for ((i, line) in lines.withIndex()) {
                    status = tr("تست پل ${i + 1} از " +
                        "${lines.size} روی اینترنت تو…",
                        "Testing bridge ${i + 1} of " +
                            "${lines.size} on your network…",
                        "تاقیکردنەوەی پرد ${i + 1}…")
                    val r = try {
                        com.kurd.vpn.core.TorClassic.start(
                            ctx, 19050, "",
                            bridgeLines = listOf(line),
                            deadlineMs = 75_000)
                    } catch (_: Throwable) {
                        Result.failure(IllegalStateException("x"))
                    }
                    com.kurd.vpn.core.TorClassic.stop()
                    if (r.isSuccess) { working = line; break }
                }
                busy = false
                status = if (working.isNotBlank()) {
                    onWorking(working)
                    tr("✅ پل سالم پیدا و ذخیره شد؛ تور با " +
                        "همین پل وصل می‌شود.",
                        "✅ Working bridge found and saved; " +
                            "Tor will use it.",
                        "✅ پردی ساغ دۆزرایەوە و پاشەکەوت کرا.")
                } else tr(
                    "هیچ پلی روی این اینترنت جواب نداد. پل " +
                        "تازه از @GetBridgesBot بگیر و دوباره " +
                        "تست کن.",
                    "No bridge answered on this network. Get " +
                        "fresh lines from @GetBridgesBot and " +
                        "test again.",
                    "هیچ پردێک وەڵامی نەدایەوە.")
                Prefs.setStr("tor_bridge_status", status)
            }
        }) { Text(tr("تست پل‌ها", "Test bridges",
            "تاقیکردنەوەی پردەکان")) }
    }
    if (status.isNotBlank()) Text(status, fontSize = 12.5.sp)
}

/** v6.13.6 Opera/VeePN own settings: exit region/location only.
 *  No account/config fields — guest sign-in is automatic. */

/** Firefox/Mozilla account fields (were missing: guide told the
 *  user to enter email/password but no field existed). Stored
 *  encrypted in SecretStore, never logged. */
@Composable
fun FirefoxBody() {
    val ctx = LocalContext.current
    var email by remember { mutableStateOf(SecretStore.get("firefox_email")) }
    var password by remember { mutableStateOf(SecretStore.get("firefox_password")) }
    var code by remember { mutableStateOf(SecretStore.get("firefox_code")) }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("حساب رایگان موزیلا (لازم است)", "Free Mozilla account (required)", "هەژماری خۆڕایی مۆزیلا (پێویستە)"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr("1. بدون حساب موزیلا وصل نمی‌شود؛ حساب رایگان است و کارت نمی‌خواهد (ماهی 50 گیگ).\n2. ایمیلت را وارد کن، بعد دکمهٔ «کپچا / بررسی موزیلا» را بزن.\n3. صفحهٔ واقعی ورود موزیلا داخل برنامه باز می‌شود؛ رمز و کپچا یا کد ایمیل را همان‌جا بزن.\n4. تمام شد خودش بسته می‌شود و اتصال ادامه پیدا می‌کند؛ دکمهٔ «تمام شد» لازم نیست.",
                "1. A free Mozilla account is required (50 GB/month, no card).\n2. Enter your email, tap the captcha button.\n3. Mozilla's real sign-in page opens in the app; password, captcha or email code go there.\n4. It closes itself and connecting continues.",
                "1. هەژماری خۆڕایی مۆزیلا پێویستە.\n2. ئیمەیڵەکەت بنووسە و دوگمەی کپچا بکە."),
                fontSize = 13.sp)
            if (prefBool("firefox_needs_activation", false)) {
                Text(tr("حساب تازه است و VPN رویش فعال نشده. قدم‌به‌قدم:\n1. مرورگر فایرفاکس را روی گوشی نصب و باز کن.\n2. با همان حساب موزیلا وارد شو.\n3. دکمهٔ VPN فایرفاکس را بزن و «Get started» را بزن.\n4. اگر دکمهٔ VPN نبود، در نوار آدرس about:config را بزن، browser.ipProtection.enabled را پیدا و true کن، بعد مرورگر را ببند و باز کن و قدم 3 را انجام بده.\n5. برگرد اینجا و دوباره وصل شو.",
                    "Fresh account: activate VPN once in the Firefox browser (VPN button, Get started; or about:config browser.ipProtection.enabled=true), then connect again here.",
                    "هەژمارەکە نوێیە؛ جارێک لە وێبگەڕی فایرفاکس VPN چالاک بکە."),
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            Ltr {
                OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("email@example.com") },
                    label = { Text(tr("ایمیل موزیلا", "Mozilla email", "ئیمەیڵی مۆزیلا")) })
            }
            Ltr {
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text(tr("رمز موزیلا", "Mozilla password", "وشەی نهێنی مۆزیلا")) })
            }
            Ltr {
                OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(tr("کد تأیید (فقط اگر خواست)", "Verification code (only if asked)", "کۆدی پشتڕاستکردنەوە")) })
            }
            val capImg = prefStr("firefox_captcha_img", "")
            if (capImg.isNotBlank()) {
                var capAns by remember(capImg) { mutableStateOf("") }
                Text(tr("کپچا: حروف عکس را بنویس", "Captcha: type the letters", "کپچا"),
                    fontWeight = FontWeight.Bold, fontSize = 15.sp)
                val bmp = remember(capImg) {
                    try {
                        val b64 = capImg.substringAfter("base64,", capImg)
                        val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    } catch (_: Throwable) { null }
                }
                if (bmp != null) Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "captcha",
                    modifier = Modifier.fillMaxWidth().height(90.dp))
                Ltr { OutlinedTextField(capAns, { capAns = it },
                    Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(tr("حروف کپچا", "Captcha letters", "پیتەکان")) }) }
                Button(onClick = {
                    Prefs.setStr("firefox_captcha_answer", capAns.trim()
                        .map { c -> when(c){'۰'->'0';'۱'->'1';'۲'->'2';'۳'->'3';'۴'->'4';'۵'->'5';'۶'->'6';'۷'->'7';'۸'->'8';'۹'->'9';else->c} }
                        .joinToString(""))
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("فرستادن کپچا", "Send captcha", "ناردن")) }
            }
            Button(
                onClick = {
                    if (email.isBlank()) {
                        toast(ctx, tr("اول ایمیل موزیلا را وارد کن",
                            "Enter Mozilla email first",
                            "سەرەتا ئیمەیڵی مۆزیلا بنووسە"))
                    } else {
                        SecretStore.put("firefox_email", email.trim())
                        SecretStore.put("firefox_password", password)
                        SecretStore.put("firefox_code", code.trim())
                        Prefs.setBool("firefox_manual_captcha", true)
                        toast(ctx, tr("صفحهٔ کپچای موزیلا باز می‌شود؛ ردش کن تا وصل شود",
                            "Mozilla captcha opens; pass it to connect",
                            "پەڕەی کپچا دەکرێتەوە"))
                        ConnectionController.start("firefox", Prefs.country)
                    }
                },
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                Text(tr("کپچا / بررسی موزیلا — بعدش وصل شو",
                    "Captcha / Mozilla check — then connect",
                    "کپچا / پشکنینی مۆزیلا — پاشان پەیوەست ببە"),
                    fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    SecretStore.put("firefox_email", email.trim())
                    SecretStore.put("firefox_password", password)
                    SecretStore.put("firefox_code", code.trim())
                    toast(ctx, tr("حساب فایرفاکس ذخیره شد", "Firefox account saved", "هەژمارەکە پاشەکەوت کرا"))
                }) { Text(tr("ذخیره حساب", "Save account", "پاشەکەوتکردن")) }
                OutlinedButton(onClick = {
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://accounts.firefox.com/signup")))
                    } catch (_: Throwable) {
                        toast(ctx, tr("مرورگر باز نشد", "Browser did not open", "وێبگەڕ نەکرایەوە"))
                    }
                }) { Text(tr("ساخت حساب رایگان موزیلا", "Create free Mozilla account", "دروستکردنی هەژمار")) }
            }
            if (SecretStore.get("firefox_email").isNotBlank())
                Text(tr("✅ ایمیل ذخیره شده است", "✅ Email saved", "✅ ئیمەیڵ پاشەکەوت کراوە"), fontSize = 13.sp)
            // Multi-account: add current fields as another
            // account; quota end auto-switches to next.
            var accounts by remember { mutableStateOf(
                com.kurd.vpn.core.FirefoxAccounts.list()) }
            Text(tr("حساب‌های ذخیره‌شده: ${accounts.size} — حجم یکی تموم شد خودش می‌ره بعدی",
                "Saved accounts: ${accounts.size} — auto-switch on quota",
                "هەژمارەکان: ${accounts.size}"), fontSize = 13.sp)
            accounts.forEach { acc ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(acc.email, fontSize = 12.5.sp,
                        modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = {
                        com.kurd.vpn.core.FirefoxAccounts.activate(acc)
                        email = acc.email; password = acc.password
                        code = acc.code
                        toast(ctx, tr("حساب فعال شد", "Account active", "چالاک بوو"))
                    }) { Text(tr("فعال کن", "Activate", "چالاک")) }
                    OutlinedButton(onClick = {
                        accounts = com.kurd.vpn.core
                            .FirefoxAccounts.remove(acc.email)
                    }) { Text(tr("حذف", "Delete", "سڕینەوە")) }
                }
            }
            OutlinedButton(onClick = {
                if (email.isNotBlank() && password.isNotBlank()) {
                    accounts = com.kurd.vpn.core.FirefoxAccounts.add(
                        com.kurd.vpn.core.FirefoxAccounts.Acc(
                            email.trim(), password, code.trim()))
                    toast(ctx, tr("حساب اضافه شد", "Account added", "زیاد کرا"))
                }
            }) { Text(tr("➕ افزودن این حساب به لیست", "➕ Add this account", "➕ زیادکردن")) }
        }
    }
}

/**
 * URnetwork own panel: instant account (seedphrase shown once,
 * never stored), country choice from the live provider feed,
 * daily usage, and sharing OFF locked (no switch exists).
 */
@Composable
fun UrNetworkBody() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var hasAccount by remember {
        mutableStateOf(com.kurd.vpn.core.UrEngine.hasAccount()) }
    var terms by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var seedphrase by remember { mutableStateOf("") }
    var seedConfirmed by remember { mutableStateOf(false) }
    var countries by remember {
        mutableStateOf(com.kurd.vpn.core.UrEngine.cachedCountries()) }
    val chosen = prefStr("urnetwork_country", "")
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("حساب فوری URnetwork", "URnetwork instant account",
                    "هەژماری دەستبەجێی URnetwork"),
                    fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(tr(
                    "1. ایمیل، شماره و کارت نمی‌خواهد؛ با یک دکمه حساب واقعی ساخته می‌شود.\n" +
                    "2. عبارت بازیابی فقط یک بار نشان داده می‌شود؛ کپی و جای امن نگهش دار، داخل برنامه ذخیره نمی‌شود.\n" +
                    "3. سهمیهٔ رایگان روزانه دارد و هر روز تازه می‌شود.",
                    "1. No email, phone or card; one tap creates a real account.\n" +
                    "2. The recovery phrase is shown once; copy and keep it safe. It is not stored in the app.\n" +
                    "3. Free daily allowance, refreshed every day.",
                    "ئیمەیڵ و کارت ناوێت؛ دەستەواژەی گەڕاندنەوە تەنها جارێک دەردەکەوێت."),
                    fontSize = 13.sp, lineHeight = 20.sp)
                if (hasAccount && seedphrase.isBlank()) {
                    Text(tr("✅ حساب ساخته شده است",
                        "✅ Account created", "✅ هەژمار دروست کراوە"),
                        fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                } else if (seedphrase.isBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = terms, onCheckedChange = { terms = it })
                        Text(tr("قوانین URnetwork را قبول دارم",
                            "I agree to the URnetwork terms",
                            "یاساکانی URnetwork قبوڵ دەکەم"),
                            fontSize = 13.5.sp,
                            modifier = Modifier.padding(start = 8.dp))
                    }
                    Button(
                        onClick = {
                            busy = "account"; status = ""
                            scope.launch {
                                val r = com.kurd.vpn.core.UrEngine
                                    .createAccount(terms)
                                busy = ""
                                r.onSuccess { seed ->
                                    seedphrase = seed
                                    hasAccount = true
                                }.onFailure {
                                    status = it.message ?: "نشد"
                                }
                            }
                        },
                        enabled = terms && busy.isBlank(),
                    ) {
                        Text(if (busy == "account")
                            tr("در حال ساخت حساب…", "Creating account…",
                                "هەژمار دروست دەکرێت…")
                        else tr("ساخت حساب فوری", "Create instant account",
                            "دروستکردنی هەژماری دەستبەجێ"))
                    }
                }
                if (seedphrase.isNotBlank()) {
                    Text(tr(
                        "⚠️ عبارت بازیابی — فقط همین یک بار نشان داده می‌شود:",
                        "⚠️ Recovery phrase — shown only this once:",
                        "⚠️ دەستەواژەی گەڕاندنەوە — تەنها ئەم جارە:"),
                        fontSize = 13.5.sp, fontWeight = FontWeight.Bold,
                        color = Color(0xFFFF5252))
                    Ltr {
                        Text(seedphrase, fontSize = 15.sp, lineHeight = 23.sp,
                            fontFamily = FontFamily.Monospace)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val cm = ctx.getSystemService(
                                Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText(
                                "URnetwork", seedphrase))
                            toast(ctx, tr("عبارت بازیابی کپی شد",
                                "Recovery phrase copied", "کۆپی کرا"))
                        }) { Text(tr("کپی عبارت", "Copy phrase", "کۆپیکردن")) }
                        OutlinedButton(onClick = {
                            seedConfirmed = true
                            seedphrase = ""
                            status = tr(
                                "✅ حساب آماده است؛ کشور را انتخاب کن و از صفحهٔ اصلی وصل شو.",
                                "✅ Account ready; pick a country and connect from Home.",
                                "✅ هەژمار ئامادەیە.")
                        }) {
                            Text(tr("نگهش داشتم، ببند", "Saved it, close",
                                "پاشەکەوتم کرد، دایبخە"))
                        }
                    }
                }
                if (status.isNotBlank())
                    Text(status, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
        // Sharing OFF, locked: shown so the user sees it, no switch.
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tr("🔒 اشتراک‌گذاری اینترنت: خاموش و قفل",
                    "🔒 Sharing your internet: OFF and locked",
                    "🔒 هاوبەشکردنی ئینتەرنێت: کوژاوە و قفڵە"),
                    fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(tr(
                    "گوشی تو هیچ‌وقت خروجی ترافیک دیگران نمی‌شود و دکمه‌ای برای روشن‌کردنش در این برنامه نیست.",
                    "Your phone never exits other people's traffic, and there is no switch to turn it on in this app.",
                    "مۆبایلەکەت هەرگیز دەرچووی ترافیکی کەسانی تر نابێت."),
                    fontSize = 12.5.sp, lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.75f))
            }
        }
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("کشور خروجی", "Exit country", "وڵاتی دەرچوو"),
                    fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(tr(
                    "کشورها از لیست زندهٔ خود URnetwork می‌آیند و عدد کنارشان ارائه‌دهندهٔ آنلاین همان لحظه است. اگر کشوری ارائه‌دهنده نداشت، وصل نمی‌شود و صادقانه گفته می‌شود.",
                    "Countries come from URnetwork's live feed; the number is online providers right now.",
                    "وڵاتەکان لە لیستی زیندووی URnetwork دێن."),
                    fontSize = 12.5.sp, lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.75f))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { Prefs.setStr("urnetwork_country", "") },
                        enabled = chosen.isNotBlank(),
                    ) { Text(tr("خودکار (بهترین موجود)",
                        "Auto (best available)", "خۆکار")) }
                    OutlinedButton(
                        onClick = {
                            busy = "countries"; status = ""
                            scope.launch {
                                val r = com.kurd.vpn.core.UrEngine
                                    .fetchCountries(ctx)
                                busy = ""
                                r.onSuccess { countries = it }
                                    .onFailure {
                                        status = it.message ?: "نشد" }
                            }
                        },
                        enabled = hasAccount && busy.isBlank(),
                    ) {
                        Text(if (busy == "countries")
                            tr("در حال گرفتن…", "Loading…", "دەهێنرێت…")
                        else tr("گرفتن لیست کشورها", "Get country list",
                            "لیستی وڵاتەکان"))
                    }
                }
                if (chosen.isNotBlank())
                    Text("${flagEmoji(chosen)}  " +
                        tr("انتخاب‌شده: ${countryFaName(chosen)} ($chosen)",
                            "Selected: $chosen", "هەڵبژێردراو: $chosen"),
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                countries.take(40).forEach { c ->
                    val sel = chosen == c.code
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (sel)
                                MaterialTheme.colorScheme.primary
                                    .copy(alpha = 0.22f)
                            else Color.Transparent)
                            .clickable {
                                Prefs.setStr("urnetwork_country", c.code)
                            }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${flagEmoji(c.code)}  ${countryFaName(c.code)}",
                            Modifier.weight(1f), fontSize = 14.sp,
                            fontWeight = if (sel) FontWeight.Bold
                                else FontWeight.Normal)
                        Text("${c.code} · ${c.providers}",
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.65f))
                    }
                }
                if (countries.isEmpty())
                    Text(tr(
                        "هنوز لیستی گرفته نشده؛ اول حساب بساز، بعد «گرفتن لیست کشورها» را بزن. بدون انتخاب هم روی «خودکار» وصل می‌شود.",
                        "No list yet; create the account, then get the country list. Auto works without choosing.",
                        "هێشتا لیست نەهێنراوە."),
                        fontSize = 12.5.sp, lineHeight = 19.sp)
            }
        }
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("حجم امروز", "Today's data", "قەبارەی ئەمڕۆ"),
                    fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                val rem = Prefs.long("urnetwork_usage_remaining", -1L)
                val start = Prefs.long("urnetwork_usage_start", -1L)
                Text(if (rem >= 0 && start > 0)
                    tr("مانده: ${"%.2f".format(java.util.Locale.US, rem / 1e9)} GB از ${"%.2f".format(java.util.Locale.US, start / 1e9)} GB سهمیهٔ امروز",
                        "Remaining: ${"%.2f".format(java.util.Locale.US, rem / 1e9)} GB of ${"%.2f".format(java.util.Locale.US, start / 1e9)} GB today",
                        "ماوە: ${"%.2f".format(java.util.Locale.US, rem / 1e9)} GB")
                else tr("هنوز بررسی نشده است.",
                    "Not checked yet.", "هێشتا نەپشکنراوە."),
                    fontSize = 13.5.sp)
                OutlinedButton(
                    onClick = {
                        busy = "usage"; status = ""
                        scope.launch {
                            val r = com.kurd.vpn.core.UrEngine.fetchUsage()
                            busy = ""
                            r.onFailure { status = it.message ?: "نشد" }
                        }
                    },
                    enabled = hasAccount && busy.isBlank(),
                ) {
                    Text(if (busy == "usage")
                        tr("در حال بررسی…", "Checking…", "دەپشکنرێت…")
                    else tr("بررسی حجم", "Check data", "پشکنینی قەبارە"))
                }
            }
        }
        if (seedConfirmed) Unit
    }
}

@Composable
fun FreeProxyBody(def: MethodDef) {
    val accent = MaterialTheme.colorScheme.primary
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (def.id == "opera") {
            val region = prefStr("opera_region", "")
            Text(
                tr("انتخاب منطقه", "Select region", "هەڵبژاردنی ناوچە"),
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    "" to (L("auto") to "AUTO"),
                    "EU" to (tr("اروپا", "Europe", "ئەورووپا") to "EU"),
                    "AM" to (tr("آمریکا", "Americas", "ئەمریکا") to "US"),
                    "AS" to (tr("آسیا", "Asia", "ئاسیا") to "AS"),
                ).forEach { (id, pair) ->
                    val label = pair.first
                    val tag = pair.second
                    val sel = region == id
                    val shape = RoundedCornerShape(20.dp)
                    Column(
                        Modifier
                            .weight(1f)
                            .height(148.dp)
                            .shadow(
                                if (sel) 18.dp else 8.dp,
                                shape,
                                clip = false,
                                spotColor = accent.copy(alpha = if (sel) 0.72f else 0.16f),
                            )
                            .clip(shape)
                            .background(
                                if (sel) Brush.verticalGradient(
                                    listOf(
                                        lerp(accent, Color(0xFFFF4D62), 0.25f),
                                        accent,
                                        lerp(accent, Color.Black, 0.45f),
                                    )
                                ) else Brush.verticalGradient(
                                    listOf(KurdColors.CardTop, KurdColors.CardBot)
                                )
                            )
                            .border(
                                if (sel) 1.5.dp else 1.dp,
                                if (sel) Color.White.copy(alpha = 0.50f)
                                else KurdColors.BorderRose.copy(alpha = 0.35f),
                                shape,
                            )
                            .clickable { Prefs.setStr("opera_region", id) }
                            .padding(vertical = 14.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        when (tag) {
                            "AUTO" -> Box(
                                Modifier
                                    .size(46.dp)
                                    .clip(CircleShape)
                                    .background(if (sel) Color.White.copy(alpha = 0.20f) else accent.copy(alpha = 0.20f))
                                    .border(1.2.dp, Color.White.copy(alpha = 0.42f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) { KurdIconGlobe(Color.White, 28.dp) }
                            "EU" -> KurdEuFlagCircle(46.dp)
                            "US" -> KurdUsFlagCircle(46.dp)
                            else -> KurdAsiaGlobeCircle(46.dp)
                        }
                        Text(
                            label,
                            fontSize = 13.5.sp,
                            fontWeight = if (sel) FontWeight.Bold else FontWeight.SemiBold,
                            color = if (sel && isLightColor(accent)) Color(0xFF141414) else Color.White,
                            maxLines = 1,
                        )
                        if (sel) {
                            Text(
                                "✓",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (isLightColor(accent)) Color(0xFF141414) else Color.White,
                            )
                        } else {
                            Spacer(Modifier.height(15.dp))
                        }
                    }
                }
            }
        } else {
            val region = prefStr("veepn_region", "")
            val free = prefStr("veepn_free_regions", "")
                .split(",")
                .mapNotNull {
                    val kv = it.split("=")
                    if (kv.size == 2 && kv[0].isNotBlank()) kv[0] to kv[1] else null
                }
            Text(
                tr("انتخاب مکان رایگان", "Select free location", "هەڵبژاردنی شوێنی خۆڕایی"),
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            ChoiceChips(
                listOf("" to L("auto")) + free.map {
                    it.first to (if (it.second.isNotBlank()) "${flagEmoji(it.second)} ${countryFaName(it.second)}" else it.first)
                },
                region,
            ) { Prefs.setStr("veepn_region", it) }
            Text(
                if (free.isEmpty()) tr(
                    "1. یک بار وصل شو تا مکان‌های رایگان واقعی VeePN نمایش داده شوند.",
                    "1. Connect once and VeePN's free locations appear here.",
                    "1. شوێنە خۆڕاییەکان دوای یەک پەیوەندی دەردەکەون.",
                ) else tr(
                    "1. فقط مکان‌هایی که خود شبکه رایگان اعلام کرده نشان داده می‌شوند.",
                    "1. Only locations announced as free by the network are shown.",
                    "1. تەنیا شوێنە خۆڕاییەکان پیشان دەدرێن.",
                ),
                fontSize = 11.5.sp,
                color = KurdColors.TextDim,
            )
        }
        Text(
            tr(
                "1. کشور دقیق داخل منطقه را سرور تعیین می‌کند و پس از اتصال با IP واقعی نمایش داده می‌شود.\n2. استفاده غیررسمی از شبکه رایگان است و ممکن است محدود شود.",
                "1. The server picks the exact country, shown from the exit IP after connecting.\n2. Unofficial free network use; availability may change.",
                "1. وڵاتی ڕاستەقینە دوای پەیوەندی دەردەکەوێت.\n2. بەکارهێنانی نافەرمیی تۆڕی خۆڕاییە.",
            ),
            fontSize = 11.5.sp,
            color = KurdColors.TextDim,
            lineHeight = 17.sp,
        )
    }
}

/** KURD BRIDGE own settings (v6.8.0): carrier, STUN opener, exit country
 *  (proven or refused), own subscription/configs for the exit. */
@Composable
fun WayoutBody() {
    val ctx = LocalContext.current
    val carrier = prefStr("wayout_carrier", "auto")
    val stun = prefBool("wayout_stun", true)
    val country = prefStr("wayout_country", "")
    var sub by remember { mutableStateOf(Prefs.str("wayout_sub_url", "")) }
    var own by remember { mutableStateOf(Prefs.str("config_wayout", "")) }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("تنظیمات KURD BRIDGE", "KURD BRIDGE settings", "ڕێکخستنی KURD BRIDGE"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr("حامل ورود", "Entry carrier", "هەڵگری چوونەژوورەوە"),
                fontSize = 14.sp)
            ChoiceChips(
                listOf("auto" to L("auto"),
                    "wg" to tr("وایرگارد", "WireGuard", "وایەرگارد"),
                    "h2" to "HTTP/2", "h3" to "HTTP/3"),
                carrier,
            ) { Prefs.setStr("wayout_carrier", it) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("STUN opener", fontSize = 14.sp)
                    Text(tr("قبل از HTTP/3 دو درخواست STUN می‌فرستد تا فایروال جریان UDP را نبندد",
                        "Two STUN requests before HTTP/3 so the firewall keeps the UDP flow",
                        "دوو داواکاری STUN پێش HTTP/3"),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.6f))
                }
                Switch(stun, { Prefs.setBool("wayout_stun", it) })
            }
            Text(tr("کشور خروجی", "Exit country", "وڵاتی دەرچوون"),
                fontSize = 14.sp)
            ChoiceChips(
                listOf("" to L("auto"), "DE" to "آلمان", "NL" to "هلند",
                    "FR" to "فرانسه", "GB" to "بریتانیا",
                    "US" to "آمریکا", "TR" to "ترکیه", "FI" to "فنلاند",
                    "SE" to "سوئد", "PL" to "لهستان", "CA" to "کانادا"),
                country,
            ) { Prefs.setStr("wayout_country", it) }
            Text(tr("کشور انتخابی با خروجی واقعی اثبات می‌شود؛ اگر کانفیگی با آن کشور جواب ندهد اتصال قبول نمی‌شود و کشور جعلی نشان داده نمی‌شود.",
                "The chosen country is proven from the real exit; no answering config in that country means no connect, never a faked country.",
                "وڵاتی هەڵبژێردراو دەسەلمێنرێت."),
                fontSize = 13.sp)
            Text(tr("اشتراک خودت (اختیاری)", "Your subscription (optional)",
                "بەشدارییەکەی خۆت"), fontSize = 14.sp)
            Ltr {
                OutlinedTextField(sub, { sub = it },
                    Modifier.fillMaxWidth().height(56.dp), singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp, textDirection = TextDirection.Ltr),
                    placeholder = { Text("https://…/sub.txt",
                        maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }
            Text(tr("کانفیگ‌های خودت برای خروجی (اختیاری، هر خط یکی)",
                "Your own exit configs (optional, one per line)",
                "کانفیگەکانی خۆت"), fontSize = 14.sp)
            Ltr {
                OutlinedTextField(own, { own = it },
                    Modifier.fillMaxWidth().height(80.dp),
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp, textDirection = TextDirection.Ltr),
                    placeholder = { Text("vless://… / vmess://… / trojan://… / ss://…",
                        maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }
            Button(onClick = {
                Prefs.setStr("wayout_sub_url", sub.trim())
                Prefs.setStr("config_wayout", own.trim())
                toast(ctx, tr("ذخیره شد", "Saved", "پاشەکەوت کرا"))
            }) { Text(tr("ذخیره", "Save", "پاشەکەوت")) }
        }
    }
}


/** v6.12.0 FreeSocks: official signup (human check there, never
 *  faked), account number + key/subscription stored encrypted,
 *  backup shown inline in this page, configs fetched in-app. */
@Composable
fun FreeSocksBody(goHome: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var account by remember(tick) {
        mutableStateOf(FreeSocks.accountNumber()) }
    var showAccount by remember { mutableStateOf(false) }
    var keyInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val hasCfg = remember(tick) { FreeSocks.hasConfig() }
    val days = remember(tick) { FreeSocks.daysLeft() }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("FreeSocks", fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp)
            Text(tr(
                "حساب رایگان بدون ایمیل و کارت؛ ماهی حدود 50 گیگ و خروجی آمریکا. اول در سایت رسمی حساب بساز، بعد شمارهٔ حساب و کلید را اینجا بگذار.",
                "Free account, no email or card; about 50 GB/month, US exit. Create the account on the official site, then put the account number and key here.",
                "هەژماری خۆڕایی بەبێ ئیمەیڵ و کارت."),
                fontSize = 13.sp)
            Button(onClick = {
                ctx.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse(FreeSocks.SIGNUP_URL)))
            }, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text(tr("ساخت حساب رایگان",
                    "Create free account", "دروستکردنی هەژماری خۆڕایی"),
                    fontSize = 15.sp)
            }
            Text(tr("شمارهٔ حساب (32 رقم)",
                "Account number (32 digits)", "ژمارەی هەژمار"),
                fontSize = 13.sp)
            Ltr {
                OutlinedTextField(account, { account = it },
                    Modifier.fillMaxWidth(), singleLine = true,
                    visualTransformation = if (showAccount)
                        VisualTransformation.None
                    else PasswordVisualTransformation(),
                    placeholder = { Text("0000 0000 0000 …") })
            }
            // Weighted + one line each: three buttons in this
            // row must never squeeze into a thin vertical button.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(modifier = Modifier.weight(2f), onClick = {
                    if (FreeSocks.saveAccount(account)) {
                        tick++
                        msg = tr("شمارهٔ حساب ذخیره شد ✅",
                            "Account number saved ✅",
                            "ژمارەی هەژمار پاشەکەوت کرا ✅")
                    } else msg = tr(
                        "شمارهٔ حساب درست نیست؛ کامل و فقط عدد بچسبان",
                        "Account number is not valid; paste digits only",
                        "ژمارەی هەژمار دروست نییە")
                }) { Text(tr("ذخیرهٔ شمارهٔ حساب",
                    "Save account number", "پاشەکەوتی ژمارەی هەژمار"),
                    maxLines = 1, overflow = TextOverflow.Ellipsis) }
                OutlinedButton(modifier = Modifier.weight(1f),
                    onClick = { showAccount = !showAccount }) {
                    Text(if (showAccount) tr("پنهان کن", "Hide", "بیشارەوە")
                    else tr("نمایش", "Show", "پیشاندان"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                if (account.isNotBlank()) OutlinedButton(
                    modifier = Modifier.weight(1f), onClick = {
                    copyText(ctx, account)
                    toast(ctx, tr("کپی شد", "Copied", "کۆپی کرا"))
                }) { Text(tr("کپی", "Copy", "کۆپی"),
                    maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Text(tr("کلید یا لینک اشتراک FreeSocks",
                "FreeSocks key or subscription link",
                "کلیل یان بەستەری FreeSocks"), fontSize = 13.sp)
            Ltr {
                OutlinedTextField(keyInput, { keyInput = it },
                    Modifier.fillMaxWidth().height(90.dp),
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        textDirection = TextDirection.Ltr),
                    placeholder = { Text("https://… یا vless://…") })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = {
                    busy = true
                    msg = tr("در حال گرفتن کانفیگ‌ها…",
                        "Fetching configs…", "وەرگرتنی کانفیگەکان…")
                    scope.launch {
                        try {
                            val n = FreeSocks.importKey(keyInput)
                            keyInput = ""; tick++
                            msg = tr(
                                "$n کانفیگ گرفته و ذخیره شد ✅ حالا برگرد صفحهٔ اصلی و وصل شو",
                                "$n configs fetched & saved ✅ Go Home and connect",
                                "$n کانفیگ وەرگیرا ✅")
                        } catch (t: Throwable) {
                            msg = tr("نشد: ", "Failed: ", "نەبوو: ") +
                                (t.message ?: t.javaClass.simpleName)
                        } finally { busy = false }
                    }
                }) {
                    Text(if (busy) tr("در حال گرفتن…", "Fetching…",
                        "وەرگرتن…")
                    else tr("گرفتن کانفیگ‌ها", "Fetch configs",
                        "وەرگرتنی کانفیگەکان"))
                }
                OutlinedButton(enabled = !busy, onClick = {
                    val cm = ctx.getSystemService(
                        Context.CLIPBOARD_SERVICE) as ClipboardManager
                    keyInput = cm.primaryClip?.getItemAt(0)?.text
                        ?.toString() ?: ""
                }) { Text(tr("چسباندن", "Paste", "لکاندن")) }
            }
            if (hasCfg) {
                Text(tr(
                    "✅ کانفیگ آماده است · کلید با استفاده زنده می‌ماند؛ 90 روز بی‌استفاده بماند باید دوباره وارد شوی",
                    "✅ Config ready · key stays alive while used",
                    "✅ کانفیگ ئامادەیە"),
                    fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF2ECC71))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !busy, onClick = {
                        busy = true
                        msg = tr("در حال تازه‌کردن کانفیگ‌ها…",
                            "Refreshing configs…",
                            "نوێکردنەوەی کانفیگەکان…")
                        scope.launch {
                            try {
                                val n = FreeSocks.refresh(); tick++
                                msg = tr("$n کانفیگ تازه گرفته شد ✅",
                                    "$n fresh configs fetched ✅",
                                    "$n کانفیگی نوێ وەرگیرا ✅")
                            } catch (t: Throwable) {
                                msg = tr("نشد: ", "Failed: ",
                                    "نەبوو: ") +
                                    (t.message
                                        ?: t.javaClass.simpleName)
                            } finally { busy = false }
                        }
                    }) { Text(tr("تازه‌کردن کانفیگ‌ها",
                        "Refresh configs", "نوێکردنەوەی کانفیگەکان")) }
                    Button(onClick = goHome) {
                        Text(tr("رفتن به صفحهٔ اصلی",
                            "Go to Home", "چوون بۆ سەرەکی"))
                    }
                }
            }
            if (msg.isNotBlank()) Text(msg, fontSize = 13.sp)
            Text(tr(
                "شمارهٔ حساب و کلید را به هیچ‌کس نده، حتی به ما. فقط روی گوشی خودت و رمزنگاری‌شده می‌ماند.",
                "Never give your account number or key to anyone. It stays encrypted on your phone only.",
                "ژمارەی هەژمار و کلیلەکە بە کەس مەدە."),
                fontSize = 12.5.sp, color = Color(0xFFE57373))
        }
    }
}

/** Geph own settings: exit country (free exits are limited; a chosen
 *  country is proven from the real exit or the connect is refused). */
@Composable
fun GephBody() {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var regBusy by remember { mutableStateOf(false) }
    var regMsg by remember { mutableStateOf("") }
    val hasKey = SecretStore.get("config_geph").isNotBlank()
    var showKeyConfirm by remember { mutableStateOf(false) }
    var shownKey by remember { mutableStateOf("") }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("حساب رایگان گف", "Free Geph account", "هەژماری خۆڕایی گەف"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(if (hasKey) tr("✅ حساب ذخیره شده؛ فقط اتصال را بزن.",
                    "Account saved; just connect.", "هەژمارەکە پاشەکەوت کراوە.")
                else tr("ایمیل و رمز نمی‌خواهد. یک بار این دکمه را بزن؛ حساب رایگان خودت ساخته و امن ذخیره می‌شود. ممکن است چند دقیقه طول بکشد.",
                    "No email or password. Tap once; your own free account is created and stored encrypted. It may take a few minutes.",
                    "ئیمەیل و پاسۆردی ناوێت."),
                fontSize = 13.sp)
            if (!hasKey) {
                Button(onClick = {
                    if (!regBusy) {
                        regBusy = true; regMsg = "در حال ساخت حساب… صبر کن"
                        scope.launch {
                            val r = GephEngine.registerFreeAccount(ctx) { pct ->
                                regMsg = "در حال ساخت حساب… $pct%"
                            }
                            regBusy = false
                            if (r.isSuccess) {
                                // v6.11.17: show the new key right
                                // here so he can back it up at once.
                                shownKey = SecretStore.get("config_geph").trim()
                                regMsg = "✅ حساب ساخته شد؛ کلیدت پایین آمده، کپی کن و جایی امن نگه دار. بعد اتصال را بزن."
                            } else regMsg = "❌ " +
                                (r.exceptionOrNull()?.message ?: "نشد")
                        }
                    }
                }, enabled = !regBusy, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("ساخت حساب رایگان گف", "Create free Geph account",
                        "دروستکردنی هەژماری خۆڕایی گەف"))
                }
            }
            if (regMsg.isNotBlank()) Text(regMsg, fontSize = 13.sp)
            if (hasKey) {
                // v6.11.17: account-key backup shown INLINE in this
                // panel after confirm (the second-dialog flow did not
                // appear on the user's phone). Same store the engine
                // reads: SecretStore "config_geph". Never logged.
                OutlinedButton(onClick = { showKeyConfirm = true },
                    modifier = Modifier.fillMaxWidth()) {
                    Text(tr("نمایش / کپی کلید حساب من (بکاپ)",
                        "Show / copy my account key (backup)",
                        "پیشاندان / کۆپیکردنی کلیلی هەژمارەکەم"))
                }
                Text(tr("کلید را جایی امن نگه دار؛ با آن حسابت برمی‌گردد. به کسی نده.",
                    "Keep the key somewhere safe; it restores your account. Do not share it.",
                    "کلیلەکە لە شوێنێکی سەلامەت هەڵبگرە؛ بە کەسی مەدە."),
                    fontSize = 12.sp)
                if (shownKey.isNotBlank()) {
                    Ltr {
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(shownKey, fontSize = 13.sp,
                                fontFamily = FontFamily.Monospace)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            copyText(ctx, shownKey)
                            toast(ctx, tr("کلید کپی شد ✅", "Key copied",
                                "کلیلەکە کۆپی کرا"))
                        }) { Text(tr("کپی کلید", "Copy key",
                            "کۆپیکردنی کلیل")) }
                        OutlinedButton(onClick = { shownKey = "" }) {
                            Text(tr("پنهان کن", "Hide", "بیشارەوە"))
                        }
                    }
                }
            }
        }
    }
    if (showKeyConfirm) {
        AlertDialog(onDismissRequest = { showKeyConfirm = false },
            containerColor = Color(0xFF1A1012),
            title = { Text(tr("کلید حسابت نشان داده شود؟",
                "Show your account key?", "کلیلی هەژمارەکەت پیشان بدرێت؟")) },
            text = { Text(tr("هر کس این کلید را داشته باشد حساب تو را دارد. فقط وقتی تنهایی بزن.",
                "Anyone with this key has your account. Only tap when alone.",
                "هەرکەس ئەم کلیلەی هەبێت هەژمارەکەتی هەیە.")) },
            confirmButton = {
                Button(onClick = {
                    shownKey = SecretStore.get("config_geph").trim()
                    showKeyConfirm = false
                    if (shownKey.isBlank()) regMsg = tr(
                        "کلیدی در گوشی پیدا نشد؛ حسابت پاک نشده. اول یک بار گف را وصل کن، بعد دوباره این دکمه را بزن.",
                        "No key found on this phone; your account is not deleted. Connect Geph once, then tap this again.",
                        "کلیل لەم مۆبایلە نەدۆزرایەوە.")
                }) { Text(tr("نشان بده", "Show", "پیشان بدە")) }
            },
            dismissButton = {
                OutlinedButton(onClick = { showKeyConfirm = false }) {
                    Text(tr("نه", "No", "نەخێر"))
                }
            })
    }
    val country = prefStr("geph_country", "")
    // v6.8.3: chips = genuinely free countries from the broker
    // (net_status cache), refreshed in background on open. US/JP/CH
    // are not free and are never offered.
    var freeCountries by remember {
        mutableStateOf(GephEngine.cachedFreeCountries()) }
    var freeMsg by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val stale = System.currentTimeMillis() -
            Prefs.long("geph_free_at", 0) > 24L * 3600_000
        if (freeCountries.isEmpty() || stale) {
            freeMsg = tr("در حال گرفتن کشورهای رایگان از سرور گف…",
                "Fetching free countries from Geph…", "…")
            val r = GephEngine.queryFreeCountries(ctx)
            if (r.isSuccess) {
                freeCountries = r.getOrDefault(emptyList())
                freeMsg = ""
            } else if (freeCountries.isEmpty()) {
                freeMsg = tr("لیست کشورهای رایگان گرفته نشد؛ «خودکار» مطمئن است.",
                    "Free-country list failed; Auto is safest.", "…")
            } else freeMsg = ""
        }
    }
    // v6.8.4: only broker-proven free countries (phone proof:
    // CA, LT, NL, PL). No guessed fallback list; until the broker
    // answers, only Auto is offered.
    val shown = freeCountries
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("کشور خروجی (اختیاری؛ خودکار بهتر است)", "Exit country (optional; auto is better)", "وڵاتی دەرچوون (ئارەزوومەندانە)"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            ChoiceChips(
                listOf("" to L("auto")) + shown.map { cc ->
                    cc to (CountryFa[cc] ?: cc) },
                country,
            ) { Prefs.setStr("geph_country", it) }
            if (freeMsg.isNotBlank()) Text(freeMsg, fontSize = 13.sp)
            Text(tr("فقط کشورهایی نشان داده می‌شوند که سرور گف برای حساب رایگان می‌دهد؛ آمریکا رایگان نیست. اگر فقط یک کشور رایگان باشد همان است و کشور جعلی نشان داده نمی‌شود. «خودکار» مطمئن‌تر است.",
                "Only countries the Geph broker gives free accounts are shown; US is not free. Auto is safest.",
                "هەژماری خۆڕایی هەموو وڵاتەکان نادات؛ خۆکار سەلامەتترە."),
                fontSize = 13.sp)
        }
    }
}

@Composable
fun SoftEtherBody() {
    val mode = prefStr("softether_mode", "native")
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("موتور SoftEther", "SoftEther engine", "مۆتۆری SoftEther"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            ChoiceChips(
                listOf("native" to tr("بومی (SSL-VPN + هاب)", "Native (SSL-VPN + hub)", "ڕەسەن"),
                    "sstp" to tr("SSTP (جایگزین)", "SSTP (fallback)", "SSTP")),
                mode,
            ) { Prefs.setStr("softether_mode", it) }
            Text(tr("بومی: پروتکل واقعی SoftEther با انتخاب هاب. SSTP: راه جایگزین روی همان سرور، بدون هاب. مشخصات سرور در بخش «کانفیگ‌ها»ست.",
                "Native: real SoftEther protocol with hub choice. SSTP: fallback path, no hub. Server fields are in Configs.",
                "ڕەسەن: پرۆتۆکۆڵی ڕاستەقینەی SoftEther."),
                fontSize = 13.sp)
        }
    }
}

@Composable
fun TrustTunnelBody() {
    val quic = prefBool("tt_quic", false)
    val insecure = prefBool("tt_insecure", false)
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("تنظیمات TrustTunnel", "TrustTunnel settings", "ڕێکخستنی TrustTunnel"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr("سرور شخصی خودت لازم است؛ سرور رایگان آماده ندارد. این دو گزینه برای مشخصات دستی‌اند؛ لینک tt:// تنظیمات خودش را دارد.",
                "Your own server is required; no free ready server. These toggles are for manual fields; a tt:// link carries its own.",
                "ڕاژەی تایبەتی خۆت پێویستە."),
                fontSize = 13.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("QUIC (HTTP/3)", Modifier.weight(1f), fontSize = 14.sp)
                Switch(quic, { Prefs.setBool("tt_quic", it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("نادیده‌گرفتن گواهی (ناامن)", "Skip certificate check (unsafe)", "پشتگوێخستنی بڕوانامە"),
                    Modifier.weight(1f), fontSize = 14.sp)
                Switch(insecure, { Prefs.setBool("tt_insecure", it) })
            }
        }
    }
}

/** Tor PT own settings: bridge line per transport. */
@Composable
fun TorPtBody(def: MethodDef) {
    val ctx = LocalContext.current
    val key = when (def.id) {
        "tor_snowflake" -> "tor_snowflake_bridge"
        "tor_webtunnel" -> "tor_webtunnel_bridge"
        "tor_obfs4" -> "tor_tor_obfs4_bridge"
        "tor_meek" -> "tor_tor_meek_bridge"
        "tor_conjure" -> "tor_conjure_bridge"
        else -> "tor_bridge_lines"
    }
    var text by remember(def.id) { mutableStateOf(
        // Geph account code is stored encrypted; never show the blob.
        if (def.id == "geph") "" else Prefs.str(key, "")) }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("خط پل", "Bridge line", "هێڵی پرد"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(when (def.id) {
                "tor_snowflake" -> tr("خالی بگذار تا خط پل پیش‌فرض رسمی تور استفاده شود؛ یا خط پل تازهٔ snowflake را بچسبان.",
                    "Leave empty for Tor's official default Snowflake line, or paste a fresh snowflake line.",
                    "بەتاڵ بهێڵە بۆ هێڵی بنەڕەتی.")
                "tor_webtunnel" -> tr("پل خودش خودکار از سرویس پل تور گرفته می‌شود؛ چسباندن خط دستی فقط راه جایگزین است. گرفتن پل از داخل تور نیست و سرویس پل تور آی‌پی تو را می‌بیند.",
                    "Bridges are fetched automatically from Tor's bridge service; pasting a line is only a fallback. The fetch is not through Tor and Tor's bridge service sees your IP.",
                    "پردەکە خۆکار وەردەگیرێت.")
                "tor_obfs4", "tor_meek" -> tr("پل خودش خودکار از سرویس پل تور گرفته می‌شود؛ چسباندن خط دستی فقط راه جایگزین است.",
                    "Bridges are fetched automatically from Tor's bridge service; pasting is only a fallback.",
                    "پردەکە خۆکار وەردەگیرێت.")
                "tor_conjure" -> tr("آزمایشی: موتور و پل عمومی Conjure داخل برنامه است و چیزی لازم نیست بچسبانی؛ خط دستی فقط جایگزین است. خود تیم تور می‌گوید ممکن است وصل نشود.",
                    "Experimental: Conjure engine and public bridge are built in; pasting is only a fallback. Tor says it may not connect.",
                    "تاقیکارییە؛ لەوانەیە پەیوەست نەبێت.")
                else -> tr("خط‌های پل تور (هر خط یکی)؛ خالی = بدون پل.",
                    "Tor bridge lines (one per line); empty = no bridges.",
                    "هێڵەکانی پردی تۆر.")
            }, fontSize = 13.sp)
            Ltr {
                OutlinedTextField(text, { text = it },
                    Modifier.fillMaxWidth().height(90.dp),
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp, textDirection = TextDirection.Ltr),
                    placeholder = { Text(when (def.id) {
                        "tor_snowflake" -> "snowflake 192.0.2.3:80 …"
                        "tor_webtunnel" -> "webtunnel … url=https://… ver=0.0.1"
                        "tor_obfs4" -> "obfs4 … cert=… iat-mode=0"
                        "tor_meek" -> "meek_lite … url=https://… front=…"
                        "tor_conjure" -> "conjure …"
                        else -> "obfs4 … / snowflake … / webtunnel …"
                    }, maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (def.id == "tor_webtunnel" &&
                        text.isNotBlank() &&
                        com.kurd.vpn.core.TorClassic
                            .sanitizeBridgeLines(text.lines(),
                                onlyTransport = "webtunnel")
                            .isEmpty()) {
                        toast(ctx, tr(
                            "این خط پل WebTunnel نیست؛ خط کامل با webtunnel و url= لازم است.",
                            "Not a WebTunnel line; need full webtunnel line with url=.",
                            "ئەمە هێڵی WebTunnel نییە."))
                        return@Button
                    }
                    Prefs.setStr(key, text.trim())
                    toast(ctx, tr("خط پل ذخیره شد", "Bridge line saved", "هێڵی پرد پاشەکەوت کرا"))
                }) { Text(tr("ذخیره", "Save", "پاشەکەوت")) }

                if (def.id == "tor_webtunnel") {
                    val scope = rememberCoroutineScope()
                    var fetching by remember { mutableStateOf(false) }
                    var fetchMsg by remember { mutableStateOf("") }
                    Column(verticalArrangement =
                        Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = {
                            if (!fetching) {
                                fetching = true
                                scope.launch {
                                    try {
                                        val r = com.kurd.vpn.core.Moat
                                            .fetchWebTunnel(ctx) {}
                                        if (r.webtunnel.isNotEmpty()) {
                                            Prefs.setStr(
                                                "tor_webtunnel_auto_bridge",
                                                r.webtunnel
                                                    .joinToString("\n"))
                                            Prefs.setLong(
                                                "tor_webtunnel_auto_at",
                                                System.currentTimeMillis())
                                            fetchMsg = tr(
                                                "${r.webtunnel.size} پل خودکار گرفته شد؛ حالا وصل شو.",
                                                "${r.webtunnel.size} bridges fetched; now connect.",
                                                "پرد وەرگیرا.")
                                        } else fetchMsg = tr(
                                            "سرویس پل تور برای ایران WebTunnel نداد؛ راه دستی تلگرام را بزن.",
                                            "No WebTunnel returned for Iran; use the Telegram route.",
                                            "WebTunnel نەدرا.")
                                    } catch (e: Throwable) {
                                        fetchMsg = tr(
                                            "گرفتن خودکار نشد: ${e.message}",
                                            "Auto-fetch failed: ${e.message}",
                                            "نەکرا.")
                                    }
                                    fetching = false
                                }
                            }
                        }) { Text(if (fetching)
                            tr("در حال گرفتن پل…", "Fetching…", "…")
                            else tr("گرفتن پل خودکار",
                                "Fetch bridges automatically",
                                "وەرگرتنی خۆکار")) }
                        val autoCount = Prefs.str(
                            "tor_webtunnel_auto_bridge", "")
                            .lines().count { it.isNotBlank() }
                        Text(fetchMsg.ifBlank {
                            if (autoCount > 0) tr(
                                "$autoCount پل خودکار ذخیره شده است.",
                                "$autoCount auto bridges saved.",
                                "$autoCount پرد هەیە.")
                            else tr("هنوز پل خودکار گرفته نشده.",
                                "No auto bridges yet.", "هێشتا نییە.")
                        }, fontSize = 12.5.sp)
                        Text(tr(
                            "راه دستی: ۱) در تلگرام @GetBridgesBot را باز کن. ۲) /webtunnel بفرست. ۳) خط کامل را اینجا بچسبان و ذخیره کن. خط پل را به کسی نده؛ اگر لو برود همان پل بسته می‌شود.",
                            "Manual: 1) Open @GetBridgesBot on Telegram. 2) Send /webtunnel. 3) Paste the full line here and save. Never share your bridge line.",
                            "ڕێگای دەستی: @GetBridgesBot لە تێلێگرام، /webtunnel بنێرە."),
                            fontSize = 12.5.sp, lineHeight = 19.sp)
                        OutlinedButton(onClick = {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW,
                                Uri.parse(
                                "https://bridges.torproject.org/options")))
                        }) { Text(tr(
                            "سایت رسمی پل تور",
                            "Official Tor bridges site",
                            "ماڵپەڕی فەرمی پردی تۆر")) }
                    }
                }
            }
        }
    }
    if (def.id == "tor_snowflake") {
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TorCountryCards()
        }
    }
}


/** Tor+DNSTT own settings: resolver choice only. Bridges are the
 *  public ones published for Iran; nothing to paste. */

/** DNSCrypt own panel: server choice/auto, honest IP note. */
@Composable
fun DnsCryptBody() {
    var server by remember { mutableStateOf(
        Prefs.str("dnscrypt_server", "")) }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("DNS رمزنگاری‌شده (DNSCrypt)",
                "Encrypted DNS (DNSCrypt)", "DNSی هەڵگیراو"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr("۱) پرسش‌های DNS با پروتکل واقعی DNSCrypt رمزنگاری و امضا می‌شوند؛ DoH نیست. ۲) رایگان و بدون حساب است. ۳) فقط DNS عوض می‌شود؛ آی‌پی عوض نمی‌شود و سایت فیلترشده باز نمی‌شود. ۴) اولین اتصال لیست سرورها گرفته می‌شود و کمی طول می‌کشد.",
                "1) Real DNSCrypt protocol, not DoH. 2) Free, no account. 3) DNS only; IP does not change. 4) First connect fetches the server list.",
                "١) DNSCryptی ڕاستەقینەیە. ٢) بەخۆڕاییە. ٣) تەنیا DNS دەگۆڕێت؛ IP ناگۆڕێت."),
                fontSize = 13.sp, lineHeight = 20.sp)
            Text(tr("سرور DNSCrypt", "DNSCrypt server", "سێرڤەر"),
                fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            for ((id, label) in
                com.kurd.vpn.core.DnscryptEngine.SERVERS) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .clickable {
                            server = id
                            Prefs.setStr("dnscrypt_server", id)
                        }.padding(vertical = 6.dp)) {
                    RadioButton(server == id, {
                        server = id
                        Prefs.setStr("dnscrypt_server", id)
                    })
                    Text(label, fontSize = 13.5.sp)
                }
            }
            Text(tr("تست و لاگ همین کارت در بالای صفحه است؛ اگر سروری جواب نداد «خودکار» را بزن.",
                "Test and log are at the top of this page; if a server fails, pick Auto.",
                "تاقیکردنەوە و لاگ لە سەرەوەیە."),
                fontSize = 12.sp, lineHeight = 18.sp)
        }
    }
}

/** I2P experimental own panel: honest limits, no fake exit. */
@Composable
fun I2pBody() {
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("I2P (آزمایشی)", "I2P (experimental)",
                "I2P (تاقیکردنەوە)"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr("۱) شبکهٔ واقعی I2P با موتور i2pd؛ رایگان، بدون حساب و کانفیگ. ۲) خیلی کند است و بیشتر برای سایت‌های داخلی ‎.i2p‎ است. ۳) اینترنت عادی و کشور خروجی قول داده نمی‌شود؛ خروجی جعلی هم نشان داده نمی‌شود. ۴) وصل‌شدن اول چند دقیقه طول می‌کشد؛ صبر کن. ۵) پروکسی وب ‎.i2p‎ روی 127.0.0.1:4444 است.",
                "1) Real I2P (i2pd), free, no account. 2) Very slow, mainly .i2p sites. 3) No clearnet/country promised or faked. 4) First connect takes minutes. 5) .i2p web proxy 127.0.0.1:4444.",
                "١) I2Pی ڕاستەقینەیە. ٢) زۆر خاوە. ٣) ئینتەرنێتی ئاسایی بەڵێن نادرێت."),
                fontSize = 13.sp, lineHeight = 20.sp)
            Text(tr("تست و لاگ همین کارت در بالای صفحه است؛ تستش طولانی است چون روتر باید به شبکه برسد.",
                "Test and log are at the top; its test is long because the router must reach the network.",
                "تاقیکردنەوەکەی درێژە."),
                fontSize = 12.sp, lineHeight = 18.sp)
        }
    }
}

/** CottenDNS own panel: domain+key/link, real modes, resolvers.
 *  No bundled third-party servers; honest free-route limit. */
@Composable
fun CottenBody() {
    val ctx = LocalContext.current
    var domain by remember { mutableStateOf(
        Prefs.str("cotten_domain", "")) }
    var key by remember { mutableStateOf(
        SecretStore.get("cotten_key")) }
    var link by remember { mutableStateOf("") }
    var resolvers by remember { mutableStateOf(
        Prefs.str("cotten_resolvers", "")) }
    var mode by remember { mutableStateOf(
        Prefs.str("cotten_mode", "auto")) }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("تونل DNS (کتون)", "DNS Tunnel (Cotten)",
                "تونێلی DNS"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr("۱) ترافیک داخل پرسش‌های DNS می‌رود؛ برای اینترنت ملی و فیلترینگ شدید است و کند است. ۲) سرور رایگان عمومی ندارد و سرور اختصاصی هیچ برنامه دیگری این‌جا نیست؛ دامنه و کلید سرور خودت لازم است. ۳) کلید رمزنگاری‌شده روی گوشی می‌ماند و در لاگ نمی‌آید. ۴) موتور CottenDNS متن‌باز MIT است (MasterDnsVPN/StormDNS).",
                "1) Traffic rides inside DNS queries; built for national-internet shutdowns, slow. 2) No free public server and no other app's dedicated servers; your own domain+key needed. 3) Key stays encrypted on the phone, never logged. 4) CottenDNS engine is MIT open source.",
                "١) هاتوچۆ لەناو DNS دەڕوات؛ خاوە. ٢) سێرڤەری بەخۆڕایی نییە؛ دۆمەین و کلیلی خۆت پێویستە."),
                fontSize = 13.sp, lineHeight = 20.sp)
            Ltr { OutlinedTextField(link, { link = it },
                Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("cotten://…") }) }
            Button(onClick = {
                val parsed = com.kurd.vpn.core.CottenEngine
                    .parseLink(link)
                if (parsed != null) {
                    domain = parsed.first; key = parsed.second
                    Prefs.setStr("cotten_domain", domain)
                    SecretStore.put("cotten_key", key)
                    toast(ctx, tr("لینک خوانده و ثبت شد",
                        "Link parsed and saved", "پاشەکەوت کرا"))
                } else toast(ctx, tr(
                    "این لینک خوانده نشد؛ دامنه و کلید را دستی بزن",
                    "Link not understood; enter domain and key",
                    "نەخوێنرایەوە"))
            }, modifier = Modifier.fillMaxWidth()) {
                Text(tr("خواندن لینک کلید", "Read key link",
                    "خوێندنەوەی لینک"))
            }
            Ltr { OutlinedTextField(domain, { domain = it },
                Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("domain: d.example.com") }) }
            Ltr { OutlinedTextField(key, { key = it },
                Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("encryption key") }) }
            Text(tr("حالت تونل", "Tunnel mode", "دۆخ"),
                fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            for ((id, label) in
                com.kurd.vpn.core.CottenEngine.MODES) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .clickable {
                            mode = id
                            Prefs.setStr("cotten_mode", id)
                        }.padding(vertical = 6.dp)) {
                    RadioButton(mode == id, {
                        mode = id
                        Prefs.setStr("cotten_mode", id)
                    })
                    Text(label, fontSize = 13.5.sp)
                }
            }
            Text(tr("رزولورهای خودت (هر خط یکی، خالی = لیست عمومی برنامه؛ سالم‌ها خودکار ذخیره می‌شوند)",
                "Your resolvers (one per line; empty = built-in public list; healthy ones are cached)",
                "ڕێزۆڵڤەرەکانی خۆت"),
                fontSize = 12.5.sp, lineHeight = 18.sp)
            Ltr { OutlinedTextField(resolvers, { resolvers = it },
                Modifier.fillMaxWidth(),
                placeholder = { Text("8.8.8.8") }) }
            Button(onClick = {
                Prefs.setStr("cotten_domain", domain.trim())
                SecretStore.put("cotten_key", key.trim())
                Prefs.setStr("cotten_resolvers", resolvers.trim())
                toast(ctx, tr("ثبت شد", "Saved", "پاشەکەوت کرا"))
            }, modifier = Modifier.fillMaxWidth()) {
                Text(tr("ثبت", "Save", "پاشەکەوت"))
            }
            Text(tr("تست و لاگ همین کارت در بالای صفحه است؛ وصل‌شدن چند دقیقه طول می‌کشد و سرعتش کم است، اول تلگرام و متن را امتحان کن.",
                "Test and log are at the top; connecting takes minutes and speed is low — try Telegram/text first.",
                "تاقیکردنەوە و لاگ لە سەرەوەیە."),
                fontSize = 12.sp, lineHeight = 18.sp)
        }
    }
}

/** Per-app firewall own panel: blocked-app picker + on/off. */
@Composable
fun FirewallBody() {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    val blocked = remember(tick) { Prefs.strSet("firewall_blocked") }
    val enabled = remember(tick) { Prefs.bool("firewall_enabled", false) }
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val firewallLive = state == ConnState.CONNECTED &&
        active == "firewall"
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            pm.getInstalledApplications(0)
                .filter { it.packageName != ctx.packageName &&
                    pm.getLaunchIntentForPackage(it.packageName) != null }
                .map { AppEntry(
                    pm.getApplicationLabel(it).toString(),
                    it.packageName, false) }
                .sortedBy { it.label.lowercase() }
        }
        loaded = true
    }
    val shown = remember(apps, query) {
        apps.filter { query.isBlank() ||
            it.label.contains(query, true) ||
            it.pkg.contains(query, true) }
    }
    fun setBlocked(next: Set<String>) {
        Prefs.setStrSet("firewall_blocked", next)
        tick++
        if (firewallLive) toast(ctx, tr(
            "لیست عوض شد؛ برای اعمال، فایروال را قطع و دوباره وصل کن.",
            "List changed; reconnect the firewall to apply.",
            "لیستەکە گۆڕا؛ دووبارە پەیوەست بکە."))
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("فایروال هر برنامه",
                    "Per-app firewall", "دیوارەئاگر"),
                    fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(tr("۱) برنامه‌هایی که تیک می‌زنی اینترنتشان کامل قطع می‌شود. ۲) بقیهٔ گوشی مستقیم کار می‌کند و آی‌پی عوض نمی‌شود. ۳) وقتی یک پروتکل وصل است فایروال جدا اعمال نمی‌شود (اندروید فقط یک تونل اجازه می‌دهد)؛ برای قطع واقعی، پروتکل را قطع و فایروال را وصل کن.",
                    "1) Ticked apps lose internet completely. 2) Rest stays direct, IP unchanged. 3) While a protocol is connected the firewall cannot apply separately (Android: one TUN).",
                    "١) هەڵبژێردراوەکان ئینتەرنێتیان دەبڕێت. ٢) IP ناگۆڕێت."),
                    fontSize = 13.sp, lineHeight = 20.sp)
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("فایروال روشن", "Firewall on",
                            "دیوارەئاگر چالاکە"),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.5.sp)
                        Text(if (firewallLive) tr(
                            "الان روشن است؛ اینترنت برنامه‌های تیک‌خورده قطع است.",
                            "On now; ticked apps are blocked.",
                            "ئێستا چالاکە.")
                            else tr("خاموش است.",
                            "Off.", "کوژاوەتەوە."),
                            fontSize = 12.5.sp,
                            color = KurdColors.TextDim)
                    }
                    Switch(checked = enabled || firewallLive,
                        onCheckedChange = { on ->
                            Prefs.setBool("firewall_enabled", on)
                            tick++
                            if (on) {
                                if (blocked.isEmpty()) toast(ctx, tr(
                                    "اول یک برنامه را تیک بزن.",
                                    "Tick an app first.",
                                    "سەرەتا بەرنامەیەک هەڵبژێرە."))
                                else if (state == ConnState.CONNECTED &&
                                    active != "firewall") toast(ctx, tr(
                                    "پروتکل وصل است؛ فایروال جدا اعمال نمی‌شود. پروتکل را قطع کن، بعد فایروال را وصل کن.",
                                    "A protocol is connected; disconnect it, then connect the firewall.",
                                    "پرۆتۆکۆڵ پەیوەستە."))
                                else {
                                    Prefs.setSelectedMethod("firewall")
                                    ConnectionController.start(
                                        "firewall", "")
                                }
                            } else if (firewallLive) {
                                ConnectionController.stop()
                            }
                        })
                }
                Text("${blocked.size} / ${apps.size} " + tr(
                    "برنامه برای قطع اینترنت انتخاب شده",
                    "apps selected to block", "بەرنامە هەڵبژێردراوە"),
                    fontSize = 12.sp, color = KurdColors.TextDim)
            }
        }
        OutlinedTextField(query, { query = it },
            Modifier.fillMaxWidth(), label = { Text(L("search")) },
            singleLine = true, shape = RoundedCornerShape(14.dp))
        if (!loaded) Text(tr("در حال خواندن برنامه‌ها...",
            "Loading apps...", "دەخوێنرێتەوە..."),
            fontSize = 13.sp, color = KurdColors.TextDim)
        else if (shown.isEmpty()) Text(tr("برنامه‌ای پیدا نشد.",
            "No app found.", "نەدۆزرایەوە."),
            fontSize = 13.sp, color = KurdColors.TextDim)
        for (app in shown) {
            val on = app.pkg in blocked
            GlassPanel(Modifier.fillMaxWidth().clickable {
                setBlocked(if (on) blocked - app.pkg
                    else blocked + app.pkg)
            }) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(app.label, fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text(app.pkg, fontSize = 11.5.sp,
                            color = KurdColors.TextDim, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    Switch(checked = on, onCheckedChange = {
                        setBlocked(if (it) blocked + app.pkg
                            else blocked - app.pkg)
                    })
                }
            }
        }
    }
}

@Composable
fun DnsttBody() {
    var resolver by remember { mutableStateOf(
        Prefs.str("tor_dnstt_resolver", "auto")) }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("تونل DNS اضطراری", "Emergency DNS tunnel",
                "تونێلی DNSی فریاکەوتن"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr("۱) چیزی لازم نیست بچسبانی؛ پل‌های عمومی تور برای ایران داخل برنامه‌اند. ۲) خیلی کند است؛ فقط وقتی روش‌های دیگر وصل نمی‌شوند. ۳) لازم نیست resolverها را خودت تست کنی؛ برنامه همه را خودکار تست می‌کند و هر کدام ترافیک رد کرد همان را برمی‌دارد.",
                "1) Nothing to paste; public Tor bridges for Iran are built in. 2) Very slow; only when other methods fail. 3) You never test resolvers by hand; the app tests them all and picks one that really carries traffic.",
                "١) هیچ پێویست نییە بچەسپێنیت. ٢) زۆر خاوە. ٣) resolver بگۆڕە."),
                fontSize = 13.sp, lineHeight = 20.sp)
            Text(tr("resolver (راه رسیدن به پل)", "Resolver",
                "resolver"), fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp)
            for ((id, label) in
                com.kurd.vpn.core.TorClassic.DNSTT_RESOLVERS) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .clickable {
                            resolver = id
                            Prefs.setStr("tor_dnstt_resolver", id)
                        }.padding(vertical = 6.dp)) {
                    RadioButton(resolver == id, {
                        resolver = id
                        Prefs.setStr("tor_dnstt_resolver", id)
                    })
                    Text(label, fontSize = 13.5.sp)
                }
            }
            Text(tr("پل‌ها: t.ruhnama.net · t2.bypasscensorship.org · t.arkadag.org (منتشرشده در انجمن رسمی تور برای ایران)",
                "Bridges: t.ruhnama.net · t2.bypasscensorship.org · t.arkadag.org (published on the Tor forum for Iran)",
                "پردەکان لە فۆڕۆمی تۆر بڵاوکراونەتەوە."),
                fontSize = 12.sp, lineHeight = 18.sp)
        }
    }
}

/** Account WireGuard protocols: official page + honest guide. */
/** Server-spec protocols: their real engine + field guide. */
@Composable
fun ServerSpecBody(def: MethodDef) {
    val engineName = when (def.engine) {
        "singbox" -> "sing-box"
        "brook" -> "Brook (libbrook.so)"
        else -> "Xray"
    }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("موتور: ", "Engine: ", "مۆتۆر: ") + engineName,
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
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
    "aether_psiphon_cdn_sets",
    "aether_psiphon_server_entries", "aether_manual_tor_mode",
    "aether_tor_bridges_mode", "aether_tor_bridge_lines", "aether_tor_relays",
    "aether_peer_addr", "aether_peer_port", "aether_outer", "aether_inner",
    "aether_gool_peer", "aether_nat64", "ip_version", "aether_dns",
    "aether_exit_loc", "local_port", "lan_share", "aether_api_address",
    "aether_api_sni", "aether_api_host", "aether_custom_command",
    "aether_handshake_via", "aether_psiphon_tactics",
    "aether_tor_bridge_source", "aether_tcp_user_timeout",
    "aether_target_strategy", "aether_remarks",
)
private val AetherCfgDefaults: Map<String, Any> = mapOf(
    "aether_manual_proto" to "masque", "aether_manual_transport" to "h2",
    "aether_masque_sni" to "www.chess.com,chatgpt.com",
    "aether_ech_dns" to "udp://1.1.1.1",
    "aether_ech_domain" to "cloudflare-ech.com",
    "aether_fingerprint" to "chrome120", "aether_opener" to "auto",
    "scan_mode" to "balanced", "aether_noize" to "auto",
    "aether_manual_psiphon_mode" to "off", "psiphon_transport" to "auto",
    "aether_psiphon_server_entries" to true,
    "aether_manual_tor_mode" to "off", "aether_tor_bridges_mode" to "auto",
    "ip_version" to "v4", "local_port" to 10808,
)

data class SavedAetherCfg(
    val name: String, val savedAt: Long, val fields: JSONObject,
    // Stable identity (v6.2.1): delete/edit target this id, not the
    // name string. Old saved configs have no id and fall back to name.
    val id: String = "",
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
                o.optJSONObject("fields") ?: JSONObject(),
                o.optString("id").trim())
        }
    } catch (_: Exception) { emptyList() }
}

private fun writeSavedAetherCfgs(list: List<SavedAetherCfg>) {
    val arr = JSONArray()
    list.forEach { cfg ->
        arr.put(JSONObject()
            .put("name", cfg.name)
            .put("savedAt", cfg.savedAt)
            .put("fields", cfg.fields)
            .put("id", cfg.id))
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
        parts += if (fields.optString("aether_manual_transport", "h2") == "h2")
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
    val outer = fields.optString("aether_outer").trim()
    val inner = fields.optString("aether_inner").trim()
    if (outer.isNotEmpty()) parts += "$outer → $inner"
    val gool = fields.optString("aether_gool_peer").trim()
    if (gool.isNotEmpty()) parts += gool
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

/** Names the user deleted: auto-save must never resurrect them. An
 *  explicit save of the same name clears the mark again. */
private fun deletedAetherCfgNames(): MutableSet<String> =
    Prefs.str("aether_deleted_config_names", "")
        .lines().map { it.trim() }.filter { it.isNotEmpty() }
        .toMutableSet()

private fun writeDeletedAetherCfgNames(names: Set<String>) {
    Prefs.setStr("aether_deleted_config_names", names.joinToString("\n"))
}

/**
 * Save the current builder fields under the remarks name (generated from
 * the protocol when remarks is blank). Same name replaces that entry;
 * nothing already saved is ever dropped. The saved config becomes the
 * selected one and aether_manual the selected protocol, so its name
 * shows on the Home card and the protocol card. Returns the saved name,
 * or "" when an auto-save was refused (blank/deleted remarks).
 */
fun saveCurrentAetherCfg(explicit: Boolean = true): String {
    val fields = currentAetherCfgFields()
    val existing = loadSavedAetherCfgs()
    var name = Prefs.str("aether_remarks", "").trim()
    if (!explicit && (name.isBlank() || name in deletedAetherCfgNames())) {
        return ""
    }
    if (name.isBlank()) {
        name = "Aether · " + aetherCfgSummary(fields)
            .substringBefore(" · ")
        if (existing.any { it.name == name }) {
            name += " · " + DateFormat.getTimeInstance(DateFormat.SHORT)
                .format(Date())
        }
    }
    fields.put("aether_remarks", name)
    // Keep the stable id when re-saving the same name; new configs
    // (and old id-less ones) get a fresh UUID.
    val keepId = existing.firstOrNull { it.name == name }?.id
        ?.takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString()
    writeSavedAetherCfgs(
        listOf(SavedAetherCfg(name, System.currentTimeMillis(), fields,
            keepId)) +
            existing.filter { it.name != name })
    writeDeletedAetherCfgNames(deletedAetherCfgNames() - name)
    Prefs.setStr("aether_remarks", name)
    Prefs.setStr("aether_selected_config", name)
    Prefs.setSelectedMethod("aether_manual")
    return name
}

/** Load a saved config into every builder field and select it. */
fun applySavedAetherCfg(cfg: SavedAetherCfg) {
    applyAetherCfgFields(cfg.fields)
    Prefs.setStr("aether_remarks", cfg.name)
    Prefs.setStr("aether_selected_config", cfg.name)
    Prefs.setSelectedMethod("aether_manual")
}

/**
 * Really delete a saved config: the entry, its ping/result keys, the
 * selection, the remarks field and any exit-node pointing at it are all
 * cleared, and the name is marked deleted so no auto-save (connected /
 * scan / register) can bring it back.
 */
fun deleteSavedAetherCfg(cfg: SavedAetherCfg) {
    val name = cfg.name
    // Delete by stable id when the config has one, so a same-name or
    // renamed entry can never be removed by mistake; old id-less
    // configs fall back to the exact name.
    writeSavedAetherCfgs(loadSavedAetherCfgs().filter {
        if (cfg.id.isNotBlank()) it.id != cfg.id else it.name != name
    })
    writeDeletedAetherCfgNames(deletedAetherCfgNames() + name)
    Prefs.setStr("aether_cfg_result_${name.hashCode()}", "")
    Prefs.setLong("aether_cfg_ping_${name.hashCode()}", 0L)
    if (Prefs.str("aether_selected_config", "") == name) {
        Prefs.setStr("aether_selected_config", "")
    }
    if (Prefs.str("aether_remarks", "").trim() == name) {
        Prefs.setStr("aether_remarks", "")
    }
    if (Prefs.str("aether_exit_node", "") == name) {
        Prefs.setStr("aether_exit_node", "")
    }
    if (Prefs.str("reg_exit_node", "") == name) {
        Prefs.setStr("reg_exit_node", "")
    }
}

/** finalMask must be blank or one JSON object (PattNG validation). */
private fun finalMaskValid(raw: String): Boolean {
    val v = raw.trim()
    if (v.isEmpty()) return true
    return try { JSONObject(v); true } catch (_: Exception) { false }
}

internal fun copyText(ctx: Context, text: String) {
    // v6.13.44: copy can never crash the app.
    val ok = com.kurd.vpn.core.SafeCopy.copy(ctx, "kurd", text)
    toast(ctx, if (ok) tr("کپی شد ✅", "Copied ✅", "کۆپی کرا ✅")
        else tr("کپی نشد؛ متن خیلی بزرگ است",
            "Copy failed; text too large", "کۆپی نەبوو"))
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
    ltr: Boolean = true,
) {
    var value by remember(prefKey) { mutableStateOf(Prefs.str(prefKey, def)) }
    val stored by Prefs.flow(prefKey).collectAsState()
    LaunchedEffect(stored) {
        val v = stored as? String
        if (v != null && v != value && v.trim() != value.trim()) value = v
    }
    Column {
        // Latin values (address/port/SNI/JSON/…) are forced LTR so they
        // never render jumbled inside the RTL page; remarks stay RTL.
        val field: @Composable () -> Unit = {
            OutlinedTextField(
                value = value,
                onValueChange = { v ->
                    value = v
                    Prefs.setStr(prefKey, v)
                },
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text(label, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                },
                singleLine = singleLine,
                minLines = if (singleLine) 1 else 2,
                textStyle = if (ltr) LtrTextStyle else TextStyle.Default,
                shape = RoundedCornerShape(8.dp),
            )
        }
        if (ltr) Ltr { field() } else field()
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
    Ltr {
        OutlinedTextField(
            value = value,
            onValueChange = { v ->
                value = v
                v.trim().toIntOrNull()?.let { n ->
                    if (n in 1024..65520) Prefs.setInt(prefKey, n)
                }
            },
            modifier = Modifier.fillMaxWidth(),
            label = {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            singleLine = true,
            textStyle = LtrTextStyle,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number),
            shape = RoundedCornerShape(8.dp),
        )
    }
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
        Box(Modifier.padding(top = 8.dp)) {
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
            // Floating label sits ON the border: offset in dp (not px),
            // with a surface-coloured pill behind it so the border line
            // never strikes through the text.
            Text(
                label, fontSize = 12.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.75f),
                modifier = Modifier.align(Alignment.TopStart)
                    .offset(x = 12.dp, y = (-8).dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 4.dp),
            )
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (id, text) ->
                    DropdownMenuItem(
                        text = {
                            Text(text, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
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
            val tail = lines.takeLast(500)
            if (tail.isEmpty()) {
                Text("—", color = Color.White.copy(alpha = 0.5f),
                    fontSize = 12.sp)
            } else {
                Ltr {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        tail.forEach { line ->
                            Text("${line.time} [${line.tag}] ${line.text}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                style = LtrTextStyle,
                                color = if (line.level == "error")
                                    Color(0xFFFF8A80)
                                else Color.White.copy(alpha = 0.88f))
                        }
                    }
                }
            }
        }
    }
}

/**
 * The aether_manual protocol body. Default page is the protocol page:
 * on/off for the selected config, «ساخت کانفیگ» and the saved configs.
 * The builder is its own page; saving there returns here, with the new
 * config already selected. [connect] lets Main route home after
 * connecting; without it the app-level starter connects in place.
 */
@Composable
fun AetherManualBody(
    openSub: (String) -> Unit,
    connect: ((String) -> Unit)? = null,
) {
    var page by remember { mutableStateOf("protocol") }
    val doConnect: (String) -> Unit = { methodId ->
        Prefs.setSelectedMethod(methodId)
        if (connect != null) connect(methodId)
        else ConnectionController.start(methodId, Prefs.country)
    }
    // A manual config that really connected is saved automatically —
    // but never a deleted one and never with blank remarks.
    val connState by VpnState.state.collectAsState()
    val activeMethod by VpnState.activeMethod.collectAsState()
    val connectedSince by VpnState.connectedSince.collectAsState()
    LaunchedEffect(connState, activeMethod, connectedSince) {
        if (connState == ConnState.CONNECTED &&
            activeMethod == "aether_manual") {
            saveCurrentAetherCfg(explicit = false)
        }
    }
    when (page) {
        "register" -> WarpKeysPage(back = { page = "builder" })
        // Builder is its own full form page (✓ AETHER ✕ header,
        // fields top-to-bottom, scan pill, command, log) — no extra
        // title/panel wrapping around it.
        "builder" -> Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            AetherBuilderFields(
                onRegister = { page = "register" },
                connect = doConnect,
                onSaved = { page = "protocol" },
            )
        }
        else -> {
            val selectedName = prefStr("aether_selected_config", "")
            val savedRaw = prefStr("aether_saved_configs", "")
            val selectedCfg = remember(savedRaw, selectedName) {
                loadSavedAetherCfgs().firstOrNull { it.name == selectedName }
            }
            val live = activeMethod == "aether_manual" &&
                connState in listOf(ConnState.CONNECTED, ConnState.PROXY,
                    ConnState.CONNECTING)
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                GlassPanel(Modifier.fillMaxWidth(),
                    selected = selectedCfg != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                selectedCfg?.name ?: tr(
                                    "کانفیگی انتخاب نشده",
                                    "No config selected",
                                    "هیچ کانفیگێک هەڵنەبژێردراوە"),
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Text(
                                selectedCfg?.let {
                                    aetherCfgSummary(it.fields)
                                } ?: tr(
                                    "یک کانفیگ بساز یا از پایین انتخاب کن.",
                                    "Build a config or pick one below.",
                                    "کانفیگێک دروست بکە یان لە خوارەوە " +
                                        "هەڵیبژێرە."),
                                fontSize = 13.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurface
                                    .copy(alpha = 0.7f))
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(horizontalAlignment =
                            Alignment.CenterHorizontally) {
                            Switch(live, { on ->
                                if (on) doConnect("aether_manual")
                                else ConnectionController.stop()
                            })
                            Text(
                                if (live) tr("روشن", "On", "چالاک")
                                else tr("خاموش", "Off", "کوژاوە"),
                                fontSize = 12.sp)
                        }
                    }
                }
                QrShareButton {
                    selectedCfg?.let {
                        "KURD-AETHER-CONFIG " + it.name + "\n" +
                            it.fields.toString() }
                }
                Button(onClick = { page = "builder" },
                    modifier = Modifier.fillMaxWidth().height(52.dp)) {
                    Text(tr("ساخت کانفیگ Aether", "Build Aether config",
                        "دروستکردنی کانفیگی Aether"),
                        fontSize = 16.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                SavedAetherConfigsSection(
                    connect = doConnect,
                    onEdit = { page = "builder" },
                )
            }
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
/** PattNG-style validation: exact reason, never silent drop.
 *  Not @Composable: click handlers call it. */
fun aetherBuilderError(ctx: android.content.Context): String? {
    if (Prefs.str("aether_remarks", "").isBlank())
        return "ملاحظات (اسم کانفیگ) اجباری است."
    val proto = Prefs.str("aether_manual_proto", "masque")
    val psi = Prefs.str("aether_manual_psiphon_mode", "off")
    val tor = Prefs.str("aether_manual_tor_mode", "off")
    val masque = proto in listOf("masque", "mim", "wgmasque")
    if (psi == "reverse" && !masque)
        return "سایفون حامل فقط با پروتکل روی MASQUE می‌شود."
    if (tor == "reverse" && !masque)
        return "تور حامل فقط با پروتکل روی MASQUE می‌شود."
    if (psi != "off" && tor != "off" &&
        !((psi == "chain" && tor == "reverse") ||
            (psi == "reverse" && tor == "chain")))
        return "سایفون و تور فقط تودرتو می‌شوند: یکی داخل تونل، یکی حامل."
    if (!finalMaskValid(Prefs.str("aether_final_mask", "")))
        return "finalMask باید خالی یا یک JSON درست باشد."
    val exit = Prefs.str("aether_exit_node", "").trim()
    if (exit.isNotBlank() && exit !in Xray.exitNodeNames())
        return "exit-node «$exit» پیدا نشد؛ اول آن کانفیگ را ذخیره کن."
    val addr = Prefs.str("aether_peer_addr", "").trim()
    val port = Prefs.str("aether_peer_port", "").trim()
    if ((addr.isBlank()) != (port.isBlank()))
        return "نشانی و پورت هر دو با هم، یا هر دو خالی (اسکن خودکار)."
    if (addr.isNotBlank() &&
        !addr.matches(Regex("""^(\d{1,3}\.){3}\d{1,3}$""")))
        return "نشانی تک‌هاپ باید IP باشد."
    if (port.isNotBlank() && (port.toIntOrNull() ?: 0) !in 1..65535)
        return "پورت درست نیست (1 تا 65535)."
    if (proto in listOf("wiw", "mim")) {
        val outer = Prefs.str("aether_outer", "").trim()
        val inner = Prefs.str("aether_inner", "").trim()
        if ((outer.isBlank()) != (inner.isBlank()))
            return "هر دو هاپ با هم، یا هر دو خالی (اسکن هر دو را پیدا می‌کند)."
        if (outer.isNotBlank() &&
            outer.substringBeforeLast(":") == inner.substringBeforeLast(":"))
            return "دو هاپ باید نشانی متفاوت داشته باشند."
    }
    if (Prefs.str("aether_tor_bridges_mode", "auto") == "own" &&
        tor != "off" &&
        Prefs.str("aether_tor_bridge_lines", "").lines()
            .none { it.isNotBlank() && !it.trim().startsWith("#") })
        return "دست‌کم یک خط پل شخصی لازم است."
    val tcp = Prefs.str("aether_tcp_user_timeout", "").trim()
    if (tcp.isNotBlank() && (tcp.toIntOrNull() ?: 0) <= 0)
        return "tcpUserTimeout باید عدد میلی‌ثانیه باشد."
    return null
}

@Composable
fun AetherBuilderFields(
    onRegister: () -> Unit,
    connect: (String) -> Unit,
    onSaved: () -> Unit = {},
) {
    val ctx = LocalContext.current
    var showOther by remember { mutableStateOf(false) }
    // Scan runs in the app-level controller: leaving the builder mid-scan
    // neither cancels it nor loses the found server / save button.
    val scanState by UiTaskController.aetherScanState.collectAsState()
    val busy = if (scanState.running) "scan" else ""
    val result = scanState.result

    val proto = prefStr("aether_manual_proto", "masque")
    val scan = prefStr("scan_mode", "balanced")
    val noize = prefStr("aether_noize", "auto")
    val psiMode = prefStr("aether_manual_psiphon_mode", "off")
    val torMode = prefStr("aether_manual_tor_mode", "off")
    val ipVersion = prefStr("ip_version", "v4")
    val exitNode = prefStr("aether_exit_node", "")
    val dialMode = prefStr("aether_dial_mode", "")
    val savedRaw = prefStr("aether_saved_configs", "")
    val savedNames = remember(savedRaw) { Xray.exitNodeNames() }

    // Recompute the displayed command when any field changes.
    val tick = listOf(proto, scan, noize, psiMode, torMode, ipVersion,
        exitNode, dialMode,
        prefStr("aether_manual_transport", "h2"),
        prefStr("aether_fingerprint", "chrome120"),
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
        prefStr("aether_tor_bridges_mode", "auto"),
        prefStr("aether_tor_bridge_lines", ""),
        prefStr("aether_api_address", ""), prefStr("aether_api_sni", ""),
        prefStr("aether_api_host", ""),
        prefStr("aether_final_mask", ""),
        prefBool("aether_ech", false).toString(),
        prefBool("aether_fragment", true).toString(),
        prefBool("aether_psiphon_server_entries", true).toString(),
        prefBool("aether_tor_relays", false).toString(),
        prefStr("aether_handshake_via", ""),
        prefStr("aether_psiphon_tactics", "auto"),
        prefStr("aether_tor_bridge_source", "both"),
        prefStr("aether_tcp_user_timeout", ""),
        prefStr("aether_target_strategy", ""),
        prefStr("local_port", "").toString(),
        prefBool("lan_share", false).toString()).joinToString("|")
    val command = remember(tick) {
        try { Aether.displayCommand(ctx, Aether.manualArgs(ctx)) }
        catch (_: Exception) { "" }
    }
    var editedCommand by remember(command) { mutableStateOf(command) }

    fun saveConfig() {
        val err = aetherBuilderError(ctx)
        if (err != null) { toast(ctx, err); return }
        Prefs.setStr("aether_custom_command",
            if (editedCommand.trim() != command.trim())
                editedCommand.trim() else "")
        if (!finalMaskValid(Prefs.str("aether_final_mask", ""))) {
            toast(ctx, "finalMask باید خالی یا یک JSON درست باشد")
        } else {
            val name = saveCurrentAetherCfg()
            UiTaskController.clearAetherScanReady()
            toast(ctx, "ذخیره شد: " +
                name + " ✅")
            // Back to the protocol page (on/off + saved configs), with
            // the new config already selected.
            onSaved()
        }
    }

    val warpVisible = psiMode != "only" && torMode != "only"
    val defaultLabel = "پیش‌فرض"
    val chainOptions = listOf(
        "off" to "خاموش",
        "chain" to "داخل تونل",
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
            Box(
                Modifier.size(38.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface
                        .copy(alpha = 0.08f))
                    .border(1.dp, Gold.copy(alpha = 0.35f), CircleShape)
                    .clickable { onSaved() },
                contentAlignment = Alignment.Center,
            ) {
                Text("✕", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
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
        PattTextField(tr("ملاحظات", "Remarks", "تێبینی"), "aether_remarks",
            ltr = false)
        if (warpVisible) {
            PattDropdown(
                tr("پروتکل", "Protocol", "پرۆتۆکۆڵ"),
                listOf("masque" to "MASQUE", "wg" to "WireGuard",
                    "wiw" to "WARP-in-WARP", "mim" to "MASQUE-in-MASQUE",
                    "wgmasque" to "WireGuard over MASQUE"),
                proto,
            ) { Prefs.setStr("aether_manual_proto", it) }
                if (proto in listOf("masque", "mim", "wgmasque")) {
                    PattDropdown(
                        tr("حمل‌ونقل MASQUE", "MASQUE transport",
                            "گواستنەوەی MASQUE"),
                        listOf("h3" to "HTTP/3", "h2" to "HTTP/2"),
                        prefStr("aether_manual_transport", "h2"),
                    ) { Prefs.setStr("aether_manual_transport", it) }
                    PattTextField("SNI MASQUE", "aether_masque_sni",
                        "www.chess.com,chatgpt.com")
                    if (prefStr("aether_manual_transport", "h2") == "h2")
                    PattSwitchRow(
                        tr("تکه‌تکه‌کردن ClientHello",
                            "Fragment ClientHello", "پارچەکردنی ClientHello"),
                        tr("فقط روی HTTP/2", "HTTP/2 only",
                            "تەنیا لەسەر HTTP/2"),
                        prefBool("aether_fragment", true),
                    ) { Prefs.setBool("aether_fragment", it) }
                    if (prefBool("aether_fragment", true)) {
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
                        prefStr("aether_fingerprint", "chrome120"),
                    ) { Prefs.setStr("aether_fingerprint", it) }
                    if (prefStr("aether_manual_transport", "h2") == "h3") {
                        PattDropdown(
                            "opener",
                            listOf("auto" to L("auto"), "stun" to "STUN",
                                "quic-v2" to "QUIC v2",
                                "off" to tr("خاموش", "Off", "کوژاوە")),
                            prefStr("aether_opener", "auto"),
                        ) { Prefs.setStr("aether_opener", it) }
                    }
                }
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
        }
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
        if (exitNode.isNotBlank()) Text(
            "finalMask و dialMode فقط با freedom کار می‌کنند و الان خاموش‌اند.",
            fontSize = 12.5.sp, color = Color(0xFFFFC107))
        if (exitNode.isBlank()) {
            PattDropdown(
                "exit-node dialMode",
                listOf("" to defaultLabel, "oob.0" to "oob.0",
                    "oob.0,0" to "oob.0,0", "ttl.10" to "ttl.10",
                    "Decoy222.auto.chatgpt.com" to
                        "Decoy222.auto.chatgpt.com"),
                dialMode, helper = defaultLabel,
            ) { Prefs.setStr("aether_dial_mode", it) }
            PattTextField("dialMode (متن آزاد)", "aether_dial_mode")
        }
        PattDropdown(tr("سایفون", "Psiphon", "سایفۆن"), chainOptions,
            psiMode) { Prefs.setStr("aether_manual_psiphon_mode", it) }
        if (proto in listOf("masque", "mim", "wgmasque") &&
            psiMode != "only" && torMode != "only" &&
            prefStr("aether_manual_transport", "h2") == "h3") {
            PattDropdown(
                tr("هندشیک از طریق سایفون (کشور)",
                    "Handshake via Psiphon (country)",
                    "هەندشێک لە ڕێگەی سایفۆن (وڵات)"),
                listOf("" to tr("خاموش", "Off", "کوژاوە")) +
                    Catalog.psiphonRegions.sorted().map {
                        it to "${flagEmoji(it)} ${countryFaName(it)} ($it)"
                    },
                prefStr("aether_handshake_via", ""),
            ) { Prefs.setStr("aether_handshake_via", it) }
        }
        // Psiphon settings appear IMMEDIATELY under the Psiphon dropdown.
        if (psiMode != "off" ||
            prefStr("aether_handshake_via", "").isNotBlank()) {
            PattDropdown(
                tr("حمل‌ونقل سایفون", "Psiphon transport",
                    "گواستنەوەی سایفۆن"),
                listOf("auto" to L("auto"), "cdn" to "CDN",
                    "direct" to tr("مستقیم", "Direct", "ڕاستەوخۆ")),
                prefStr("psiphon_transport", "auto"),
            ) { Prefs.setStr("psiphon_transport", it) }
            if (psiMode != "off") PattDropdown(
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
            // No tactics field: --psiphon-tactics is unverified in
            // aether v2.5.0 and an unknown flag kills the core.
            PattSwitchRow(
                tr("فهرست سرور داخلی سایفون",
                    "Built-in Psiphon server list",
                    "لیستی ڕاژەی ناوخۆیی سایفۆن"),
                "--psiphon-server-entries shipped-list",
                prefBool("aether_psiphon_server_entries", true),
            ) { Prefs.setBool("aether_psiphon_server_entries", it) }
            PattDropdown(
                tr("تاکتیک‌های سایفون", "Psiphon tactics",
                    "تاکتیکەکانی سایفۆن"),
                listOf("auto" to L("auto"),
                    "off" to tr("خاموش", "Off", "کوژاوە"),
                    "on" to tr("روشن", "On", "کراوە")),
                prefStr("aether_psiphon_tactics", "auto"),
            ) { Prefs.setStr("aether_psiphon_tactics", it) }
            OutlinedButton(onClick = {
                if (Aether.clearPsiphonData(ctx))
                    toast(ctx, "دادهٔ سایفون پاک شد ✅")
                else toast(ctx, "اول اتصال/اسکن را قطع کن.")
            }) { Text(tr("پاک‌کردن دادهٔ سایفون", "Clear Psiphon data",
                "پاککردنەوەی داتای سایفۆن")) }
        }
        PattDropdown(tr("تور (Tor)", "Tor", "تۆر (Tor)"), chainOptions,
            torMode) { Prefs.setStr("aether_manual_tor_mode", it) }
        // Tor settings likewise, right under the Tor dropdown.
        if (torMode != "off") {
            PattDropdown(
                tr("پل‌های تور", "Tor bridges", "پردەکانی تۆر"),
                listOf("auto" to tr("وقتی تور بسته است", "When Tor is blocked",
                        "کاتێک تۆر داخراوە"),
                    "on" to tr("از اول پل", "Bridges first",
                        "سەرەتا پرد"),
                    "off" to tr("بدون پل", "No bridges", "بەبێ پرد"),
                    "own" to tr("خط پل شخصی", "My own bridge lines",
                        "دێڕی پردی خۆم")),
                prefStr("aether_tor_bridges_mode", "auto"),
            ) { Prefs.setStr("aether_tor_bridges_mode", it) }
            if (prefStr("aether_tor_bridges_mode", "auto") in
                listOf("auto", "on")) {
                PattDropdown(
                    tr("منابع پل", "Bridge sources", "سەرچاوەکانی پرد"),
                    listOf("both" to "bridgedb + رله‌های عمومی",
                        "relays" to "فقط رله‌های عمومی",
                        "bridgedb" to "فقط bridgedb"),
                    prefStr("aether_tor_bridge_source", "both"),
                ) { Prefs.setStr("aether_tor_bridge_source", it) }
            }
            if (prefStr("aether_tor_bridges_mode", "auto") == "own") {
                PattTextField(tr("خط پل (هر خط یکی، حداکثر 6)",
                    "Bridge lines (one per line, max 6)",
                    "دێڕی پرد (هەر دێڕێک یەکێک)"),
                    "aether_tor_bridge_lines", singleLine = false)
            }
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
                PattTextField(tr("DNS داخل تونل", "Tunnel DNS",
                    "DNSی ناو تونێل"), "aether_dns")
                PattTextField(tr("کشور خروجی اجباری (مثل !IR)",
                    "Forced exit country (e.g. !IR)",
                    "وڵاتی دەرچوونی ناچاری (وەک !IR)"), "aether_exit_loc")
                PattTextField("tcpUserTimeout", "aether_tcp_user_timeout")
                PattDropdown(
                    "targetStrategy",
                    listOf("" to defaultLabel, "AsIs" to "AsIs",
                        "UseIP" to "UseIP", "UseIPv4" to "UseIPv4",
                        "UseIPv6" to "UseIPv6",
                        "ForceIP" to "ForceIP", "ForceIPv4" to "ForceIPv4",
                        "ForceIPv6" to "ForceIPv6",
                        "ForceIPv4v6" to "ForceIPv4v6",
                        "ForceIPv6v4" to "ForceIPv6v4"),
                    prefStr("aether_target_strategy", ""),
                ) { Prefs.setStr("aether_target_strategy", it) }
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

        // Scan pill (photo) + cancel while scanning. A successful scan
        // does NOT auto-save: the save button below appears and the user
        // saves (which returns to the protocol page).
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            PattPillButton(
                tr("اسکن برای یافتن سرور", "Scan for a server",
                    "سکان بۆ دۆزینەوەی ڕاژە"),
                enabled = busy.isEmpty(),
                modifier = Modifier.fillMaxWidth(0.62f),
            ) { UiTaskController.startAetherScan(ctx) }
            if (busy == "scan") {
                OutlinedButton(onClick = { Aether.cancelScan() }) {
                    Text(tr("لغو اسکن", "Cancel scan", "هەڵوەشاندنەوەی سکان"))
                }
            }
        }
        if (scanState.readyEndpoint.isNotBlank()) {
            Button(onClick = { saveConfig() },
                modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text(tr("ذخیرهٔ کانفیگ با سرور پیدا‌شده",
                    "Save config with the found server",
                    "پاشەکەوتکردنی کانفیگ بە ڕاژە دۆزراوەکە"),
                    fontSize = 15.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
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
                val err = aetherBuilderError(ctx)
                if (err != null) { toast(ctx, err); return@Button }
                if (!finalMaskValid(Prefs.str("aether_final_mask", ""))) {
                    toast(ctx, "finalMask باید خالی یا یک JSON درست باشد")
                    return@Button
                }
                Prefs.setStr("aether_custom_command",
                    if (editedCommand.trim() != command.trim())
                        editedCommand.trim() else "")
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
    "chrome_shuffle" to "Chrome (shuffle extensions)",
    "chrome120_shuffle" to "Chrome 120 (shuffle extensions)",
    "firefox_shuffle" to "Firefox (shuffle extensions)",
    "python_shuffle" to "Semi-Python (shuffle extensions)",
    "go_shuffle" to "Go (shuffle extensions)",
)

/**
 * WARP-keys page in PattNG photo-2 order and layout: key type radios,
 * API address / SNI / host, fragment + ECH toggles with descriptions,
 * fingerprint, exit-node, finalMask, dialMode, get-keys pill, command, log.
 */
@Composable
fun WarpKeysPage(back: () -> Unit) {
    val ctx = LocalContext.current
    val registerState by UiTaskController.registerState.collectAsState()
    val busy = registerState.running
    val result = registerState.result
    val choice = prefStr("aether_register_choice", "all")
    val fingerprint = prefStr("reg_fingerprint", "chrome")
    val exitNode = prefStr("reg_exit_node", "")
    val dialMode = prefStr("reg_dial_mode", "")
    val savedRaw = prefStr("aether_saved_configs", "")
    val savedNames = remember(savedRaw) { Xray.exitNodeNames() }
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
        PattTextField(tr("نشانی API (متن آزاد، IP یا دامنه:پورت)",
            "API address (free text)", "ناونیشانی API"), "reg_api_address")
        PattDropdown(tr("نام سرور API (SNI)", "API server name (SNI)",
            "ناوی ڕاژەی API (SNI)"),
            apiOptions(prefStr("reg_api_sni", "")),
            prefStr("reg_api_sni", ""), helper = defaultLabel,
        ) { Prefs.setStr("reg_api_sni", it) }
        PattTextField(tr("نام سرور API (متن آزاد)", "API SNI (free text)",
            "ناوی ڕاژەی API"), "reg_api_sni")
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
        if (exitNode.isNotBlank()) Text(
            "finalMask و dialMode فقط با freedom کار می‌کنند و الان خاموش‌اند.",
            fontSize = 12.5.sp, color = Color(0xFFFFC107))
        if (exitNode.isBlank()) {
            PattDropdown(
                "exit-node dialMode",
                listOf("" to defaultLabel, "oob.0" to "oob.0",
                    "oob.0,0" to "oob.0,0", "ttl.10" to "ttl.10",
                    "Decoy222.auto.chatgpt.com" to
                        "Decoy222.auto.chatgpt.com"),
                dialMode, helper = defaultLabel,
            ) { Prefs.setStr("reg_dial_mode", it) }
            PattTextField("dialMode (متن آزاد)", "reg_dial_mode")
        }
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
                    toast(ctx, "finalMask باید خالی یا یک JSON درست باشد")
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
                UiTaskController.startRegisterKeys(ctx, choice)
            }
        }
        if (busy) {
            OutlinedButton(onClick = { Aether.cancelRegister() },
                modifier = Modifier.fillMaxWidth()) {
                Text(tr("لغو دریافت کلید", "Cancel", "هەڵوەشاندنەوە"))
            }
        }
        if (result.isNotBlank()) Text(result, fontSize = 13.5.sp)
        Aether.keyStatusLines(ctx).forEach {
            Text(it, fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.75f))
        }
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
 * Really test one saved config, then restore the builder exactly as it
 * was (fields + selection + proxy), so testing never destroys work —
 * in a finally, so even a crash mid-test restores everything.
 */
suspend fun testSavedAetherCfg(
    cfg: SavedAetherCfg,
    cancelled: () -> Boolean,
): String {
    val def = Methods.byId("aether_manual")
    val snapshot = currentAetherCfgFields()
    val prevSelectedCfg = Prefs.str("aether_selected_config", "")
    val prevSelectedMethod = Prefs.selectedMethod
    val prevProxy = Prefs.proxyOnly
    var r = ""
    try {
        if (prevProxy) Prefs.setBool("proxy_only", false)
        applySavedAetherCfg(cfg)
        r = runOneTest(
            { m, c, t, d -> ConnectionController.start(m, c, t, d) },
            def, 15_000L, cancelled = cancelled)
        val ping = savedPingMs(def.id) ?: 0L
        Prefs.setLong("aether_cfg_ping_${cfg.name.hashCode()}", ping)
        Prefs.setStr("aether_cfg_result_${cfg.name.hashCode()}", r)
    } catch (t: Throwable) {
        r = "❌ " + tr("تست خطا داد: ", "Test error: ",
            "تاقیکردنەوە هەڵەی دا: ") + (t.message ?: t.javaClass.simpleName)
        Prefs.setStr("aether_cfg_result_${cfg.name.hashCode()}", r)
        Prefs.setLong("aether_cfg_ping_${cfg.name.hashCode()}", 0L)
    } finally {
        ConnectionController.stop()
        applyAetherCfgFields(snapshot)
        Prefs.setStr("aether_selected_config", prevSelectedCfg)
        Prefs.setSelectedMethod(prevSelectedMethod)
        if (prevProxy) Prefs.setBool("proxy_only", true)
    }
    return r
}

/**
 * Saved Aether configs inside the aether_manual protocol: name, its
 * protocols under it, ping, select / connect / edit / test / delete,
 * plus a test-all-configs button. Tapping a config selects it.
 * Persisted; never silently dropped, and deletion really deletes.
 * Tests run in [UiTaskController] (app scope).
 */
@Composable
fun SavedAetherConfigsSection(
    connect: (String) -> Unit,
    onEdit: () -> Unit,
) {
    val ctx = LocalContext.current
    val raw = prefStr("aether_saved_configs", "")
    val configs = remember(raw) { loadSavedAetherCfgs() }
    val selected = prefStr("aether_selected_config", "")
    var deleteCfg by remember { mutableStateOf<SavedAetherCfg?>(null) }
    var shareCfg by remember { mutableStateOf<SavedAetherCfg?>(null) }
    val testState by UiTaskController.testState.collectAsState()
    val testingAll = testState.running && testState.kind == "configs"
    val testingName = if (testState.running &&
        testState.kind in listOf("config", "configs"))
        testState.testingId else ""

    deleteCfg?.let { cfgToDelete ->
        AlertDialog(
            onDismissRequest = { deleteCfg = null },
            containerColor = Color(0xFF1A1012),
            title = { Text(tr("حذف کانفیگ؟", "Delete config?",
                "سڕینەوەی کانفیگ؟")) },
            text = {
                Text(tr("«${cfgToDelete.name}» برای همیشه حذف شود؟",
                    "Delete “${cfgToDelete.name}” for good?",
                    "«${cfgToDelete.name}» بۆ هەمیشە بسڕدرێتەوە؟"))
            },
            confirmButton = {
                Button(onClick = {
                    deleteSavedAetherCfg(cfgToDelete)
                    toast(ctx, tr("حذف شد", "Deleted", "سڕدرایەوە"))
                    deleteCfg = null
                }) { Text(tr("حذف", "Delete", "سڕینەوە")) }
            },
            dismissButton = {
                OutlinedButton(onClick = { deleteCfg = null }) {
                    Text(tr("نه", "No", "نا"))
                }
            },
        )
    }

    shareCfg?.let { cfg ->
        // Real config share (akma 2027-01-01): QR + link +
        // text code, all carrying this saved config itself.
        val cfgText = "KURD-AETHER-CONFIG " + cfg.name + "\n" +
            cfg.fields.toString()
        val cfgLink = "kurdvpn://aether-config?data=" +
            android.util.Base64.encodeToString(
                cfgText.toByteArray(Charsets.UTF_8),
                android.util.Base64.URL_SAFE or
                    android.util.Base64.NO_WRAP)
        AlertDialog(
            onDismissRequest = { shareCfg = null },
            containerColor = Color(0xFF1A1012),
            title = { Text(tr("اشتراک کانفیگ «${cfg.name}»",
                "Share config \"${cfg.name}\"",
                "هاوبەشکردنی کانفیگ")) },
            text = {
                Column(
                    horizontalAlignment =
                        Alignment.CenterHorizontally,
                    verticalArrangement =
                        Arrangement.spacedBy(8.dp)) {
                    Text(tr("⚠️ این کانفیگ خصوصی توست؛ " +
                        "عمومی منتشرش نکن، فقط به فرد " +
                        "مطمئن بده.",
                        "⚠️ Private config — share only " +
                            "with someone you trust.",
                        "⚠️ تایبەتە؛ تەنها بە کەسی " +
                            "متمانەپێکراو بدە."),
                        fontSize = 13.sp,
                        color = Color(0xFFE57373))
                    val bmp = remember(cfgText) {
                        qrBitmap(cfgText) }
                    if (bmp != null) Image(
                        bmp.asImageBitmap(),
                        contentDescription = "QR",
                        modifier = Modifier.size(240.dp))
                    else Text(tr("QR ساخته نشد؛ از لینک یا " +
                        "کد متنی استفاده کن.",
                        "QR failed; use link or text code.",
                        "QR دروست نەبوو."))
                    KurdDarkButton(tr("اشتراک با لینک",
                        "Share by link", "هاوبەشکردن بە لینک"),
                        Modifier.fillMaxWidth(), 44.dp) {
                        shareText(ctx, cfgLink)
                    }
                    KurdDarkButton(tr("کپی لینک", "Copy link",
                        "کۆپیکردنی لینک"),
                        Modifier.fillMaxWidth(), 44.dp) {
                        val cm = ctx.getSystemService(
                            Context.CLIPBOARD_SERVICE)
                            as ClipboardManager
                        cm.setPrimaryClip(ClipData
                            .newPlainText("config", cfgLink))
                        toast(ctx, tr("لینک کپی شد",
                            "Link copied", "لینک کۆپی کرا"))
                    }
                    KurdDarkButton(tr("اشتراک با کد متنی",
                        "Share by text code",
                        "هاوبەشکردن بە کۆد"),
                        Modifier.fillMaxWidth(), 44.dp) {
                        shareText(ctx, cfgText)
                    }
                    KurdDarkButton(tr("کپی کد متنی",
                        "Copy text code", "کۆپیکردنی کۆد"),
                        Modifier.fillMaxWidth(), 44.dp) {
                        val cm = ctx.getSystemService(
                            Context.CLIPBOARD_SERVICE)
                            as ClipboardManager
                        cm.setPrimaryClip(ClipData
                            .newPlainText("config", cfgText))
                        toast(ctx, tr("کد کانفیگ کپی شد",
                            "Config code copied",
                            "کۆد کۆپی کرا"))
                    }
                }
            },
            confirmButton = {
                Button(onClick = { shareCfg = null }) {
                    Text(tr("بستن", "Close", "داخستن")) }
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
                    "⏹ وەستاندنی تاقیکردنەوە")) {
                    UiTaskController.cancelTest()
                }
            } else if (configs.isNotEmpty()) {
                SmallChip(tr("تست کانفیگ‌ها", "Test configs",
                    "تاقیکردنەوەی کانفیگەکان"),
                    enabled = !testState.running) {
                    UiTaskController.startSavedConfigTests(configs)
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
            val resultText =
                Prefs.str("aether_cfg_result_${cfg.name.hashCode()}", "")
            val ping = if (resultText.isNotBlank())
                Prefs.long(pingKey, 0L) else null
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
                        // akma 2027-01-01: no connect button
                        // in the saved card; share (QR/link/
                        // code) takes its place.
                        SmallChip(tr("اشتراک کانفیگ با QR",
                            "Share config by QR",
                            "هاوبەشکردنی کانفیگ بە QR")) {
                            shareCfg = cfg
                        }
                        SmallChip(tr("ویرایش", "Edit", "دەستکاری")) {
                            applySavedAetherCfg(cfg)
                            onEdit()
                            toast(ctx, tr("ویرایش: ", "Editing: ",
                                "دەستکاری: ") + cfg.name)
                        }
                        SmallChip(L("test"),
                            enabled = !testState.running) {
                            UiTaskController.startSavedConfigTest(cfg)
                        }
                        SmallChip(tr("حذف", "Delete", "سڕینەوە")) {
                            deleteCfg = cfg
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
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

// ---------------------------------------------------------------------------
// Real protocol tests. Fast = representatives only, same-mechanism results
// copied, hard ~110s budget (<= ~2 min). Deep = every connectable protocol
// really connected one by one with longer caps, no copying. Ping written
// per method: test_ping_<id> (>0 ok, 0 failed) + test_result_<id> text.
// ---------------------------------------------------------------------------

// v6.3.0: no same-mechanism result copying at all. ai/game/iran_config
// are really tested like every other protocol, so each card's ping is
// its own measured number (copied text carried another ping — the
// "half the pings are wrong" bug).
private val TestSelectors = listOf("quick", "scout", "mae", "smart")
private val ConfigMethodIds = listOf(
    "v2kurd", "studio", "singbox", "outline", "private", "freesocks",
    "hysteria2", "tuic", "shadowtls", "naiveproxy",
    "geph", "openvpn", "amneziawg", "wireguard_own", "npv", "fronting",
    "brook")

/** Representatives in priority order (most likely to work first). */
// v6.13.0 (akma): test-all only tests real self-connecting
// methods. Config clients, own-config/account-key methods, tools,
// DNS changer and Telegram proxy are excluded (Methods.testableIds).
private val TestOrder = listOf(
    "wg", "masque", "psiphon_wg", "gool", "free",
    "wiw", "mim", "psiphon",
    "psiphon_masque", "tor_wg", "tor", "tor_masque", "ai", "game",
    "lantern", "wayout", "opera", "veepn", "tor_snowflake",
    "tor_webtunnel", "tor_dnstt", "tor_obfs4", "tor_meek", "tor_conjure",
    "dnscrypt", "i2p")

/** Catalog entries shown as cards (INFO/store/tools never appear;
 *  TOOL entries telegram/clean_ip are real protocols with own cards). */
fun connectableMethods(): List<MethodDef> = Methods.all.filter {
    it.kind != Kind.INFO && it.id != "store" && it.id != "tools" &&
        it.id !in Methods.v2kurdHiddenIds &&
        it.id !in Methods.aetherDuplicateIds
}

fun testTimeoutMs(def: MethodDef): Long =
    if (def.id == "tor_dnstt" || def.id == "i2p") 195_000L else
    // v6.11.2: matches the service caps (slow families 45s) plus a
    // real cleanup grace, so a queued test is not marked dead
    // before it even starts.
    if (def.id in listOf("lantern", "geph", "tor_snowflake",
            "tor_webtunnel", "tor_obfs4", "tor_meek", "tor_conjure", "tor", "tor_wg", "tor_masque",
            "wayout", "psiphon", "psiphon_wg", "psiphon_masque",
            "ai", "game", "smart", "quick", "scout", "mae", "free",
            "v2kurd", "aether_manual", "brook", "clean_ip", "freesocks", "opera", "veepn",
            "wg", "masque", "wiw", "gool", "mim", "openvpn",
            "amneziawg", "wireguard_own", "dnscrypt")) 75_000L
    else 30_000L // service hard cap 15s + cleanup grace

/** Deep test caps: patient enough for Psiphon/Tor to really come up. */
fun deepTestTimeoutMs(def: MethodDef): Long =
    if (def.id == "tor_dnstt" || def.id == "i2p") 315_000L else
    if (def.id in listOf("lantern", "geph", "tor_snowflake",
            "tor_webtunnel", "tor_obfs4", "tor_meek", "tor_conjure", "tor", "tor_wg", "tor_masque",
            "wayout", "psiphon", "psiphon_wg", "psiphon_masque",
            "ai", "game", "smart", "quick", "scout", "mae", "free",
            "v2kurd", "aether_manual", "brook", "clean_ip", "freesocks", "opera", "veepn",
            "wg", "masque", "wiw", "gool", "mim", "openvpn",
            "amneziawg", "wireguard_own", "vpngate", "urnetwork",
            "jumping", "mami", "gatepro", "outline")) 180_000L
        else if (def.id == "firefox") 900_000L
    else 90_000L // service hard cap 30s + cleanup grace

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
    startEx: (String, String, Boolean, String) -> Unit,
    def: MethodDef,
    timeoutMs: Long,
    depth: String = "fast",
    cancelled: () -> Boolean,
): String {
    LogStore.currentMethod = def.id
    fun save(r: String, ping: Long = 0L): String {
        // Reason always lands in THIS protocol's own log.
        LogStore.currentMethod = def.id
        LogStore.add("TEST", "نتیجه تست ${methodName(def)}: $r",
            if (r.startsWith("✅")) "info" else "error")
        Prefs.setStr("test_result_${def.id}", r)
        Prefs.setLong("test_ping_${def.id}", ping)
        // Status dot beside each method/mode button: green when
        // that exact method connected, red when it failed.
        if (r.startsWith("✅") || r.startsWith("❌")) {
            val dotVal = if (r.startsWith("✅")) "ok" else "fail"
            val keys = when {
                def.id.startsWith("psiphon") ->
                    listOf("psiphon_transport")
                def.id == "ai" -> listOf("ai_method")
                def.id == "game" -> listOf("game_method",
                    "game_mode", "game_tunnel_mode")
                else -> emptyList()
            }
            keys.forEach { k ->
                Prefs.setStr("method_dot_${k}_" +
                    Prefs.str(k, "auto"), dotVal)
            }
        }
        // v6.13.0: every tested protocol is recorded in the
        // speed-section history with how it was.
        TestHistory.record(def.id, ping, 0L, 0L, r)
        return r
    }
    // Clear the stale result the moment a new test starts, so an old
    // ping is never shown as the current one (v6.2.2).
    Prefs.setStr("test_result_${def.id}", "…")
    Prefs.setLong("test_ping_${def.id}", -1L)
    if (def.kind == Kind.INFO ||
        (def.kind == Kind.TOOL && def.id != "clean_ip"))
        return save("⏭ " + tr("تست اتصال ندارد", "No connection test",
            "تاقیکردنەوەی پەیوەندی نییە"))
    // Conjure tests through the real connect path (experimental).
    // WebTunnel auto-fetches its bridge via Moat during the test.
    // Honest skip reasons (never silently untested).
    if (def.id == "dns_changer")
        return save("⏭ " + tr("فقط DNS عوض می‌کند، تونل و پینگ ندارد",
            "DNS only, no tunnel/ping", "تەنیا DNS دەگۆڕێت"))
    if (def.id == "telegram")
        return save("⏭ " + tr("فقط پروکسی تلگرام است، تونل کامل نیست",
            "Telegram proxy only", "تەنیا پرۆکسی تێلێگرامە"))
    if (def.id == "revive")
        return save("⏭ " + tr("ابزار زنده‌کردن کانفیگ است، خودش وصل نمی‌شود",
            "Revive tool, does not connect itself", "ئامرازە"))
    if (def.id == "firefox" &&
        com.kurd.vpn.core.SecretStore.get("firefox_email").isBlank())
        return save("⏭ " + tr("حساب موزیلا وارد نشده؛ در تنظیمات فایرفاکس ایمیل را بزن",
            "No Mozilla account saved", "هەژماری مۆزیلا نییە"))
    if (def.id == "residential" &&
        (Prefs.str("residential_user", "").isBlank() ||
            com.kurd.vpn.core.SecretStore.get("residential_pass").isBlank()))
        return save("⏭ " + tr("حساب ندارد؛ اول در تنظیماتش نام کاربری و رمز حسابت را بزن",
            "No account saved", "هەژمار نییە"))
    if (def.id == "geph" &&
        com.kurd.vpn.core.SecretStore.get("config_geph").isBlank())
        return save("⏭ " + tr("کلید حساب گف وارد نشده؛ در تنظیمات گف حساب بساز",
            "No Geph account key saved", "کلیلی Geph نییە"))
    if (def.id == "freesocks" &&
        com.kurd.vpn.core.FreeSocks.config().isBlank())
        return save("⏭ " + tr("کانفیگ FreeSocks گرفته نشده؛ اول در تنظیماتش کانفیگ بگیر",
            "No FreeSocks config fetched", "کانفیگی FreeSocks نییە"))
    if (def.id in ConfigMethodIds && def.id != "amneziawg" &&
        def.id != "geph" && def.id != "outline" && !hasStoredConfig(def))
        return save("⏭ " + tr("کانفیگ ندارد؛ اول کانفیگش را وارد کن",
            "No config saved", "کانفیگی نییە"))
    LogStore.add("TEST", "شروع تست ${methodName(def)}…")
    ConnectionController.stop()
    // Wait for the previous cleanup to really finish (core tree-kill
    // can take >3s); starting into a half-closed tunnel/core churns
    // hev and ports and eats this protocol's budget.
    var idleWait = 0L
    while (VpnState.state.value != ConnState.IDLE && idleWait < 10_000L &&
        !cancelled()) {
        delay(100); idleWait += 100
    }
    if (cancelled()) return save("⏹ " + tr("تست متوقف شد", "Test stopped",
        "تاقیکردنەوە وەستا"))
    val country = if (def.id == "aethon_config")
        Prefs.str("aethon_country", "") else Prefs.country
    try {
        startEx(def.id, country, true, depth)
    } catch (t: Throwable) {
        // One failed start (e.g. app backgrounded mid-test) records a
        // failure for THIS protocol; the queue continues.
        return save("❌ " + tr("شروع تست نشد: ", "Test start failed: ",
            "دەستپێکردنی تاقیکردنەوە نەبوو: ") +
            (t.message ?: t.javaClass.simpleName))
    }
    // v6.13.72: per-protocol cap ALWAYS. timeoutMs<=0 used to mean
    // infinite, so first protocol (wg) hung test-all 900s+ and never
    // advanced. Deep cap is patient (105s slow / 45s others).
    val capMs = if (timeoutMs <= 0L) deepTestTimeoutMs(def) else timeoutMs
    val deadline = System.currentTimeMillis() + capMs
    var result = ""
    var resultPing = 0L
    while (System.currentTimeMillis() < deadline && !cancelled()) {
        delay(120)
        val st = VpnState.state.value
        if (VpnState.activeMethod.value != def.id) continue
        when (st) {
            ConnState.CONNECTED -> {
                // v6.3.0: always measure THIS method's ping fresh, right
                // now, through its own tunnel. VpnState.ping is a global
                // live value (proof/loop of whatever ran last) and
                // trusting it put other numbers on this card.
                var ping = -1L
                for (attempt in 1..6) {
                    ping = withTimeoutOrNull(4_000L) {
                        NetTools.pingThroughSocks(Prefs.localPort)
                    } ?: -1L
                    if (ping > 0) break
                    if (attempt < 6) delay(600)
                }
                // -1 = connected, ping unknown (dash, not red 0).
                // No stale global fallback: VpnState.ping may belong
                // to an earlier protocol/method.
                resultPing = if (ping > 0) ping else -1L
                val ip = VpnState.exitIp.value
                result = "✅ " + tr("وصل شد با روش ", "Connected via ",
                    "پەیوەست بوو بە ") + connectedLabel(def.id) +
                    (if (ping > 0) " · پینگ ${ping}ms"
                     else " · پینگ گرفته نشد (—)") +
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
    else "❌ " + tr("در ${com.kurd.vpn.core.fmtMinSec(capMs / 1000)} وصل نشد؛ بعدی",
        "No connect in ${capMs / 1000}s; next",
        "لە ${capMs / 1000} چرکەدا نەبوو")
    // Settle after a proven connect before tearing hev/TUN down:
    // rapid native start/stop cycling is the prime crash suspect,
    // and 1.5s of live tunnel also proves stability.
    if (result.startsWith("✅") && !cancelled()) delay(700L)
    ConnectionController.stop()
    return save(result, resultPing)
}

/**
 * Best full-tunnel method from saved test results (lowest real ping),
 * or null. DNS/direct/selectors never win auto-connect.
 */
fun bestTestedMethod(): MethodDef? {
    return connectableMethods()
        .filter { it.id !in TestSelectors && it.id !in listOf("dnscrypt", "firewall") }
        .filter { Methods.isTestable(it.id) }
        .mapNotNull { m ->
            val r = Prefs.str("test_result_${m.id}", "")
            if (!r.startsWith("✅")) null
            else m to (savedPingMs(m.id)?.takeIf { it > 0 } ?: 9_999L)
        }
        .minByOrNull { it.second }?.first
}

// ---------------------------------------------------------------------------
// App-level task controller (v6.2): protocol tests (all / single / group /
// saved configs), speed test, Aether scan/register, pool fetch, DNS and
// country pings and the clean-IP scan all run HERE — in a scope that is
// independent of any Composition, with persistent StateFlow state. Going
// to another section (or Home/Settings) never cancels a run and never
// loses its result; coming back shows the live/final state. Every job
// has a single-run guard and try/catch(Throwable)/finally that restores
// the previous selection and proxy mode.
// ---------------------------------------------------------------------------

object UiTaskController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    data class TestState(
        val running: Boolean = false,
        val kind: String = "",          // all-fast/all-deep/single/group/config/configs
        val testingId: String = "",     // method id, or config name for configs
        val progress: String = "",
        val done: Int = 0,
        val total: Int = 0,
        val results: Map<String, String> = emptyMap(),
    )
    data class SpeedState(val running: Boolean = false, val result: String = "")
    data class SimpleState(
        val running: Boolean = false, val result: String = "",
        val readyEndpoint: String = "",
    )
    data class PoolState(val running: Boolean = false, val status: String = "")
    data class DnsListState(
        val running: Boolean = false, val pings: Map<String, Long> = emptyMap(),
    )
    data class DnsChangerState(
        val running: Boolean = false,
        val primaryMs: Long? = null, val secondaryMs: Long? = null,
    )
    data class CountryState(
        val running: Boolean = false, val pings: Map<String, Long> = emptyMap(),
        val message: String = "",
    )
    data class CleanIpState(
        val running: Boolean = false, val progress: String = "",
        val results: List<Pair<String, Long>> = emptyList(),
    )

    private val _testState = MutableStateFlow(TestState())
    val testState: StateFlow<TestState> = _testState.asStateFlow()
    private val _speedState = MutableStateFlow(SpeedState())
    val speedState: StateFlow<SpeedState> = _speedState.asStateFlow()
    private val _aetherScanState = MutableStateFlow(
        SimpleState(readyEndpoint = try {
            Prefs.str("aether_scan_ready", "")
        } catch (_: Throwable) { "" }))
    val aetherScanState: StateFlow<SimpleState> = _aetherScanState.asStateFlow()
    private val _registerState = MutableStateFlow(SimpleState())
    val registerState: StateFlow<SimpleState> = _registerState.asStateFlow()
    private val _poolState = MutableStateFlow(PoolState())
    val poolState: StateFlow<PoolState> = _poolState.asStateFlow()
    private val _dnsListState = MutableStateFlow(DnsListState())
    val dnsListState: StateFlow<DnsListState> = _dnsListState.asStateFlow()
    private val _dnsChangerState = MutableStateFlow(DnsChangerState())
    val dnsChangerState: StateFlow<DnsChangerState> =
        _dnsChangerState.asStateFlow()
    private val _countryState = MutableStateFlow(CountryState())
    val countryState: StateFlow<CountryState> = _countryState.asStateFlow()
    private val _telegramPings =
        MutableStateFlow<Map<String, Long>>(emptyMap())
    val telegramPings: StateFlow<Map<String, Long>> =
        _telegramPings.asStateFlow()
    private val _toolResult = MutableStateFlow("")
    val toolResult: StateFlow<String> = _toolResult.asStateFlow()
    private val _cleanIpState = MutableStateFlow(
        CleanIpState(results = loadCleanIpResults()))
    val cleanIpState: StateFlow<CleanIpState> = _cleanIpState.asStateFlow()

    private val testGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    private val speedGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    private val scanGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    private val registerGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    private val poolGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    private val dnsGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    private val countryGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    private val cleanIpGuard = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile private var cancelRequested = false
    @Volatile var testPaused = false
    fun pauseTest(p: Boolean) { testPaused = p }
    @Volatile private var cleanIpCancel = false

    /** v6.13.44 (akma): honest test pause — if the direct line
     *  itself drops mid test-all, wait for it (max 2 min) instead
     *  of marking every remaining protocol broken. Returns false
     *  when the line never came back; caller stops the test and
     *  the untested cards keep «…», never a fake failure. */
    private suspend fun waitForNet(done: Int, total: Int): Boolean {
        if (com.kurd.vpn.core.NetAlive.directAlive()) return true
        val deadline = System.currentTimeMillis() + 120_000L
        while (System.currentTimeMillis() < deadline) {
            if (cancelRequested) return false
            report(done, total, _testState.value.testingId,
                tr("اینترنت خودت قطع شده؛ تست مکث کرده و منتظر " +
                    "برگشت نت است… (پروتکل‌ها خراب حساب نمی‌شوند)",
                    "Your internet dropped; test paused, waiting…",
                    "ئینتەرنێتەکەت بڕاوە؛ تاقیکردنەوە وەستاوە…"))
            kotlinx.coroutines.delay(5_000)
            if (com.kurd.vpn.core.NetAlive.directAlive()) {
                report(done, total, _testState.value.testingId,
                    tr("نت برگشت؛ تست ادامه دارد…",
                        "Internet back; test continues…",
                        "ئینتەرنێت گەڕایەوە؛ بەردەوامە…"))
                return true
            }
        }
        return false
    }

    fun cancelTest() {
        cancelRequested = true
        try { ConnectionController.stop() } catch (_: Throwable) {}
    }
    fun cancelCleanIpScan() { cleanIpCancel = true }

    private fun startEx(m: String, c: String, t: Boolean, d: String) =
        ConnectionController.start(m, c, t, d)

    private fun report(done: Int, total: Int, testingId: String,
                       progress: String) {
        _testState.update {
            it.copy(done = done, total = total, testingId = testingId,
                progress = progress)
        }
    }

    private fun putResult(id: String, r: String) {
        _testState.update { it.copy(results = it.results + (id to r)) }
    }

    /**
     * Single-run test job: snapshots selection/proxy, runs [block], and
     * ALWAYS restores them (finally), whatever happens. [onFinished]
     * runs after the restore (used to connect the best method).
     */
    private fun launchTest(
        kind: String, total: Int,
        onFinished: (() -> Unit)? = null,
        block: suspend () -> Unit,
    ): Boolean {
        if (!testGuard.compareAndSet(false, true)) return false
        cancelRequested = false
        _testState.value = TestState(running = true, kind = kind, total = total)
        // no second notification during test (Akam): top VPN notification only
        scope.launch {
            val prevSelected = Prefs.selectedMethod
            val prevProxy = Prefs.proxyOnly
            // v6.13.0 (akma): during/after test-all the Home
            // selection is «خودکار» (quick), never the last
            // tested protocol.
            val autoAfter = kind.startsWith("all") || kind == "group"
            if (autoAfter) {
                Prefs.setSelectedMethod("quick")
                Prefs.setBool("auto_connect", true)
            }
            try {
                if (prevProxy) Prefs.setBool("proxy_only", false)
                block()
            } catch (t: Throwable) {
                _testState.update {
                    it.copy(progress = "❌ " + tr("تست خطا داد: ",
                        "Test error: ", "تاقیکردنەوە هەڵەی دا: ") +
                        (t.message ?: t.javaClass.simpleName))
                }
            } finally {
                try { ConnectionController.stop() } catch (_: Throwable) {}
                try {
                    if (autoAfter) {
                        // Best tested (lowest ping, proof)
                        // stays default; quick only if none.
                        val bestId = Prefs.str("last_method", "")
                        Prefs.setSelectedMethod(
                            bestId.ifBlank { "quick" })
                        Prefs.setBool("auto_connect", true)
                    } else if (kind == "game-all" &&
                        Prefs.str("last_method", "") == "game")
                        Prefs.setSelectedMethod("game")
                    else Prefs.setSelectedMethod(prevSelected)
                } catch (_: Throwable) {}
                try {
                    if (prevProxy) Prefs.setBool("proxy_only", true)
                } catch (_: Throwable) {}
                _testState.update { it.copy(running = false, testingId = "") }
                testGuard.set(false)
            }
            try { onFinished?.invoke() } catch (_: Throwable) {}
        }
        return true
    }

    fun startSingleTest(def: MethodDef): Boolean =
        if (def.id == "game") launchTest("game-all", 13) {
            // Akam 2027-01-02: Game test = EVERY game method
            // and mode one by one, definite result, real
            // ping, lowest-ping becomes default, remembered.
            val origMode = Prefs.str("game_mode", "auto")
            val origMethod = Prefs.str("game_method", "auto")
            val origPick = Prefs.str("game_pick", "both")
            val variants = listOf(
                "auto" to "handshake", "pulse" to "handshake",
                "nitro" to "wg", "shield" to "wgmasque",
                "hyper" to "masque")
            val methods = listOf("handshake", "wg", "masque",
                "wgmasque", "wiw", "psiphon_game",
                "hy2tuic", "colo_scan")
            var done = 0
            var bestLabel = ""; var bestPing = Long.MAX_VALUE
            var bestMode = origMode; var bestMethod = origMethod
            var agg = ""
            suspend fun runVariant(label: String,
                mode: String, method: String, pick: String) {
                if (cancelRequested) return
                done++
                Prefs.setStr("game_mode", mode)
                Prefs.setStr("game_method", method)
                Prefs.setStr("game_pick", pick)
                Prefs.setStr("game_tunnel_mode", "tunnel")
                report(done, 13, def.id,
                    "تست گیم $done/13: $label…")
                LogStore.net("تست گیم: $label")
                val r = runOneTest(::startEx, def, 0L,
                    "deep") { cancelRequested }
                agg += (if (agg.isBlank()) "" else " · ") +
                    "$label: $r"
                val vp = Prefs.long("test_ping_game", -1L)
                // Best = successful connect + real traffic
                // proof first, then lowest ping among valid.
                if (r.startsWith("✅") && vp in 1 until bestPing) {
                    bestPing = vp; bestLabel = label
                    bestMode = mode; bestMethod = method
                }
            }
            for ((mode, method) in variants)
                runVariant("حالت $mode", mode, method, "mode")
            for (method in methods)
                runVariant("روش $method", "auto", method,
                    "method")
            if (!cancelRequested && bestLabel.isNotBlank()) {
                Prefs.setStr("game_mode", bestMode)
                Prefs.setStr("game_method", bestMethod)
                Prefs.setStr("game_pick", "both")
                Prefs.setSelectedMethod("game")
                Prefs.setStr("last_method", "game")
                LogStore.net("تست گیم: بهترین «$bestLabel» " +
                    "با پینگ $bestPing ms پیش‌فرض شد")
            } else {
                Prefs.setStr("game_mode", origMode)
                Prefs.setStr("game_method", origMethod)
                Prefs.setStr("game_pick", origPick)
            }
            putResult(def.id, agg)
            report(done, 13, "", if (cancelRequested)
                tr("تست متوقف شد.", "Test stopped.",
                    "تاقیکردنەوە وەستا.")
            else if (bestLabel.isNotBlank())
                "تست همهٔ روش‌ها و حالت‌های گیم تمام شد؛ " +
                    "بهترین: $bestLabel · $bestPing ms"
            else "تست همهٔ روش‌ها و حالت‌های گیم تمام شد؛ " +
                "هیچ‌کدام وصل نشد.")
        } else launchTest("single", 1) {
            report(0, 1, def.id, tr("تست", "Test", "تاقیکردنەوە") +
                " ${methodName(def)}…")
            putResult(def.id, runOneTest(::startEx, def,
                0L, "deep") { cancelRequested })
            report(1, 1, "", if (cancelRequested)
                tr("تست متوقف شد.", "Test stopped.", "تاقیکردنەوە وەستا.")
            else tr("تست", "Test", "تاقیکردنەوە") + " ${methodName(def)} " +
                tr("تمام شد.", "finished.", "تەواو بوو."))
        }

    fun startGroupTest(members: List<MethodDef>): Boolean =
        launchTest("group", members.size) {
            var done = 0
            for (m in members) {
                while (testPaused && !cancelRequested) kotlinx.coroutines.delay(500)
                    if (cancelRequested) break
                done++
                report(done, members.size, m.id,
                    tr("تست", "Test", "تاقیکردنەوە") +
                        " $done/${members.size}: ${methodName(m)}…")
                putResult(m.id, runOneTest(::startEx, m,
                    0L, "deep") { cancelRequested })
            }
            report(done, members.size, "", if (cancelRequested)
                tr("تست متوقف شد.", "Test stopped.", "تاقیکردنەوە وەستا.")
            else tr("تست گروه تمام شد.", "Group test finished.",
                "تاقیکردنەوەی گروپەکە تەواو بوو."))
        }

    fun startSavedConfigTest(cfg: SavedAetherCfg): Boolean =
        launchTest("config", 1) {
            report(0, 1, cfg.name, tr("تست کانفیگ", "Test config",
                "تاقیکردنەوەی کانفیگ") + " ${cfg.name}…")
            putResult(cfg.name, testSavedAetherCfg(cfg) { cancelRequested })
            report(1, 1, "", tr("تست کانفیگ تمام شد.",
                "Config test finished.", "تاقیکردنەوەی کانفیگ تەواو بوو."))
        }

    fun startSavedConfigTests(configs: List<SavedAetherCfg>): Boolean =
        launchTest("configs", configs.size) {
            var done = 0
            for (cfg in configs) {
                while (testPaused && !cancelRequested) kotlinx.coroutines.delay(500)
                    if (cancelRequested) break
                done++
                report(done, configs.size, cfg.name,
                    tr("تست کانفیگ", "Test config", "تاقیکردنەوەی کانفیگ") +
                        " $done/${configs.size}: ${cfg.name}…")
                putResult(cfg.name,
                    testSavedAetherCfg(cfg) { cancelRequested })
            }
            report(done, configs.size, "", if (cancelRequested)
                tr("تست متوقف شد.", "Test stopped.", "تاقیکردنەوە وەستا.")
            else tr("تست کانفیگ‌ها تمام شد.", "Config tests finished.",
                "تاقیکردنەوەی کانفیگەکان تەواو بوو."))
        }

    /**
     * Test all: fast = representatives + same-mechanism copies inside a
     * ~110s budget; deep = every connectable protocol, patient caps.
     * With [connectBestAfter], the best proven method is connected after
     * the restore and [onConnectBest] runs (navigation to Home).
     */
    fun startAllTests(
        deep: Boolean,
        connectBestAfter: Boolean,
        onConnectBest: (() -> Unit)? = null,
    ): Boolean {
        val methods = connectableMethods()
        var bestToConnect: MethodDef? = null
        var noBest = false
        return launchTest("all-deep", 0,
            onFinished = {
                val best = bestToConnect
                if (connectBestAfter && best != null) {
                    Prefs.setSelectedMethod(best.id)
                    Prefs.setStr("last_method", best.id)
                    ConnectionController.start(best.id,
                        if (best.id == "aethon_config")
                            Prefs.str("aethon_country", "") else Prefs.country)
                    onConnectBest?.invoke()
                } else if (connectBestAfter && noBest) {
                    Prefs.setBool("auto_connect", false)
                    ConnectionController.showToast(tr(
                        "روش سالمی برای اتصال خودکار پیدا نشد",
                        "No working method for auto-connect",
                        "شێوازی ساغ بۆ پەیوەندی خۆکار نەدۆزرایەوە"))
                }
            }) {
            // v6.13.12 (akma): ONE test button, deep behaviour —
            // every testable protocol, one by one sequentially.
            val ordered = TestOrder.mapNotNull { id ->
                methods.firstOrNull { it.id == id }
            }
            // v6.13.73 (akma): test-all covers EVERY protocol card
            // (except auto selectors quick/scout/mae, which only
            // re-test others). Config/account ones without their
            // config/account get an honest skip reason in result,
            // history and their own log — never silently untested.
            // v6.13.74: selectors (quick/scout/mae/smart) are tested
            // too, last. Before, their result was cleared here but
            // they were excluded from the queue, so their cards
            // stayed "—" forever (akma).
            val queue: List<MethodDef> = ordered + methods.filter {
                it !in ordered && it.id !in TestSelectors
            } + TestSelectors.mapNotNull { id ->
                methods.firstOrNull { it.id == id }
            }
            // Clear every stale result/ping up front (queue + selectors)
            // so no card keeps showing an old number during/after a run.
            (queue.map { it.id } + TestSelectors).forEach { id ->
                Prefs.setStr("test_result_$id", "…")
                Prefs.setLong("test_ping_$id", -1L)
            }
            var done = 0
            var netGone = false
            // Variants mutate game prefs; restore the user's own
            // game settings when test-all ends (any exit path).
            val origGameMode = Prefs.str("game_mode", "auto")
            val origGameMethod = Prefs.str("game_method", "auto")
            val origGameTunnel = Prefs.str("game_tunnel_mode",
                "tunnel")
            val origMasqueH2 = Prefs.bool("masque_h2", true)
            var bestGameVariant = ""
            var bestGamePing = Long.MAX_VALUE
            for (m in queue) {
                while (testPaused && !cancelRequested) kotlinx.coroutines.delay(500)
                    if (cancelRequested) break
                if (!waitForNet(done, queue.size)) {
                    netGone = true; break
                }
                done++
                report(done, queue.size, m.id,
                    tr("تست", "Test", "تاقیکردنەوە") +
                        " $done/${queue.size}: ${methodName(m)}…")
                // No per-protocol time limit: until it connects or
                // definitively fails, then the next one.
                // Every setting variant inside the protocol too
                // (akma): game paths, MASQUE H2/H3, tunnel/DNS.
                val variants: List<Pair<String, () -> Unit>> = when (m.id) {
                    "game" -> listOf("auto","pulse","nitro","shield","hyper")
                        .map { v -> v to { Prefs.setStr("game_mode", v)
                            Prefs.setStr("game_method", when(v){
                                "nitro"->"wg"; "shield"->"wgmasque"
                                "hyper"->"masque"; else->"handshake"})
                            Prefs.setStr("game_tunnel_mode", "tunnel") } } +
                        listOf("dns" to { Prefs.setStr("game_tunnel_mode", "dns") })
                    // H3 known blocked on Akam net: H2 success is
                    // whole result, no 3min H3 fail after it.
                    "masque" -> listOf(
                        "h2" to { Prefs.setBool("masque_h2", true) })
                    else -> listOf("" to {})
                }
                var agg = ""
                for ((vname, apply) in variants) {
                    if (cancelRequested) break
                    apply()
                    if (vname.isNotBlank()) LogStore.net(
                        "تست ${methodName(m)} — حالت $vname")
                    val r = runOneTest(::startEx, m,
                        0L, "deep") { cancelRequested }
                    if (vname.isBlank()) agg = r
                    else agg += (if (agg.isBlank()) "" else " · ") +
                        "$vname: $r"
                    if (m.id == "game" && vname.isNotBlank()) {
                        val vp = Prefs.long("test_ping_game", -1L)
                        if (r.startsWith("✅") &&
                            vp in 1 until bestGamePing) {
                            bestGamePing = vp
                            bestGameVariant = vname
                        }
                    }
                }
                putResult(m.id, agg)
            }
            Prefs.setStr("game_mode", origGameMode)
            Prefs.setStr("game_method", origGameMethod)
            Prefs.setStr("game_tunnel_mode", origGameTunnel)
            Prefs.setBool("masque_h2", origMasqueH2)
            val best = bestTestedMethod()
            if (best != null && !cancelRequested) {
                // Akam 2027-01-02: lowest real ping becomes
                // the default; reconnect reuses it fast.
                // User settings restored above, except this
                // chosen best default he asked for.
                Prefs.setStr("last_method", best.id)
                Prefs.setSelectedMethod(best.id)
                if (best.id == "game" &&
                    bestGameVariant.isNotBlank() &&
                    bestGameVariant != "dns") {
                    Prefs.setStr("game_mode", bestGameVariant)
                    Prefs.setStr("game_method",
                        when (bestGameVariant) {
                            "nitro" -> "wg"
                            "shield" -> "wgmasque"
                            "hyper" -> "masque"
                            else -> "handshake" })
                    Prefs.setStr("game_pick", "both")
                }
                LogStore.net("تست همه: بهترین روش با کمترین " +
                    "پینگ واقعی «${methodName(best)}» پیش‌فرض شد")
            }
            if (connectBestAfter && !cancelRequested && !netGone) {
                if (best != null) bestToConnect = best else noBest = true
            }
            report(done, queue.size, "", when {
                netGone -> tr(
                    "اینترنت برنگشت؛ تست نصفه ماند و بقیهٔ پروتکل‌ها " +
                        "تست‌نشده ماندند (خراب حساب نشدند).",
                    "Internet never returned; rest left untested.",
                    "ئینتەرنێت نەگەڕایەوە؛ ئەوانی تر تاقی نەکرانەوە.")
                cancelRequested -> tr("تست متوقف شد؛ اتصال قطع است.",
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
            })
        }
    }

    /** Speed test (through the tunnel when live, direct otherwise). */
    fun startSpeedTest(): Boolean {
        if (_testState.value.running) return false
        if (!speedGuard.compareAndSet(false, true)) return false
        val live = VpnState.state.value == ConnState.CONNECTED ||
            VpnState.state.value == ConnState.PROXY
        _speedState.value = SpeedState(running = true)
        scope.launch {
            try {
                val r = NetTools.speedTest(if (live) Prefs.localPort else 0)
                fun leg(bps: Long) = if (bps <= 0L)
                    tr("جواب نداد", "no answer", "وەڵامی نەدا")
                else "${String.format(java.util.Locale.US, "%.1f", bps / 1e6)} Mbps"
                _speedState.value = SpeedState(result =
                    if (r.first <= 0L && r.second <= 0L)
                        tr("تست سرعت جواب نداد؛ اتصال را بررسی کن.",
                            "Speed test got no answer; check the connection.",
                            "تاقیکردنەوەی خێرایی وەڵامی نەدا؛ " +
                                "پەیوەندییەکە بپشکنە.")
                    else "↓ ${leg(r.first)} · ↑ ${leg(r.second)}" +
                        if (live) "" else tr(" (مستقیم، بدون VPN)",
                            " (direct, no VPN)", " (ڕاستەوخۆ، بەبێ VPN)"))
            } catch (t: Throwable) {
                _speedState.value = SpeedState(result = tr(
                    "تست سرعت خطا داد: ", "Speed test error: ",
                    "تاقیکردنەوەی خێرایی هەڵەی دا: ") +
                    (t.message ?: t.javaClass.simpleName))
            } finally {
                _speedState.update { it.copy(running = false) }
                speedGuard.set(false)
            }
        }
        return true
    }

    /** Aether server scan. Success does NOT auto-save; it arms the
     *  save button (readyEndpoint, persisted across pages/restarts). */
    fun startAetherScan(ctx: Context): Boolean {
        // Scan/register/pool spawn their own cores on the same ports;
        // running them during test-all makes both kill each other.
        if (_testState.value.running) return false
        if (!scanGuard.compareAndSet(false, true)) return false
        val appCtx = ctx.applicationContext
        _aetherScanState.value = SimpleState(running = true, result = tr(
            "در حال اسکن سرور…", "Scanning for a server…",
            "سکانکردنی ڕاژە…"))
        scope.launch {
            try {
                val r = Aether.scanOnce(appCtx)
                val ep = r.getOrNull()
                if (ep != null) {
                    Prefs.setStr("aether_scan_ready", ep)
                    _aetherScanState.value = SimpleState(
                        result = tr(
                            "سرور پیدا شد و در نشانی/پورت نوشته شد: ",
                            "Server found, written to address/port: ",
                            "ڕاژە دۆزرایەوە و لە ناونیشان/پۆرت نووسرا: ") +
                            "$ep ✅",
                        readyEndpoint = ep)
                } else {
                    _aetherScanState.value = SimpleState(result = tr(
                        "اسکن نشد: ", "Scan failed: ", "سکان نەبوو: ") +
                        "${r.exceptionOrNull()?.message}")
                }
            } catch (t: Throwable) {
                _aetherScanState.value = SimpleState(result = tr(
                    "اسکن خطا داد: ", "Scan error: ", "سکان هەڵەی دا: ") +
                    (t.message ?: t.javaClass.simpleName))
            } finally {
                _aetherScanState.update { it.copy(running = false) }
                scanGuard.set(false)
            }
        }
        return true
    }

    fun clearAetherScanReady() {
        Prefs.setStr("aether_scan_ready", "")
        _aetherScanState.update { it.copy(readyEndpoint = "") }
    }

    /** WARP keys registration. No auto-save (a deleted config must stay
     *  deleted); the user saves explicitly from the builder. */
    fun startRegisterKeys(ctx: Context, choice: String): Boolean {
        if (_testState.value.running) return false
        if (!registerGuard.compareAndSet(false, true)) return false
        val appCtx = ctx.applicationContext
        _registerState.value = SimpleState(running = true, result = tr(
            "در حال گرفتن کلید جدید WARP…", "Getting new WARP keys…",
            "وەرگرتنی کلیلی نوێی WARP…"))
        scope.launch {
            try {
                val r = Aether.registerKeys(appCtx, choice)
                _registerState.value = SimpleState(result = r.getOrNull()
                    ?: tr("نشد: ", "Failed: ", "نەبوو: ") +
                        "${r.exceptionOrNull()?.message}")
            } catch (t: Throwable) {
                _registerState.value = SimpleState(result = tr(
                    "نشد: ", "Failed: ", "نەبوو: ") +
                    (t.message ?: t.javaClass.simpleName))
            } finally {
                _registerState.update { it.copy(running = false) }
                registerGuard.set(false)
            }
        }
        return true
    }

    fun startPoolFetch(): Boolean {
        if (_testState.value.running) return false
        if (!poolGuard.compareAndSet(false, true)) return false
        _poolState.value = PoolState(running = true, status = tr(
            "در حال گرفتن کانفیگ‌ها…", "Fetching configs…",
            "وەرگرتنی کانفیگەکان…"))
        scope.launch {
            try {
                val r = Pool.fetch()
                _poolState.value = PoolState(status = if (r.isSuccess) {
                    val alive = Pool.test(60)
                    tr("گرفته شد", "Fetched", "وەرگیرا") +
                        ": ${r.getOrNull()} · " +
                        tr("سالم", "alive", "ساغ") + ": ${alive.size}" +
                        (alive.firstOrNull()?.let {
                            // v6.12.0 (akma): never show the config
                            // source name; country + ping only.
                            val cc = countryHintOf(it.parsed.name)
                            " · " + (if (cc.isNotBlank())
                                "$cc ${flagEmoji(cc)}" else "—") +
                                " (${it.pingMs}ms)"
                        } ?: "")
                } else tr("نشد", "Failed", "نەبوو") +
                    ": ${r.exceptionOrNull()?.message}")
            } catch (t: Throwable) {
                _poolState.value = PoolState(status = tr(
                    "نشد: ", "Failed: ", "نەبوو: ") +
                    (t.message ?: t.javaClass.simpleName))
            } finally {
                _poolState.update { it.copy(running = false) }
                poolGuard.set(false)
            }
        }
        return true
    }

    fun startDnsListTest(): Boolean {
        if (!dnsGuard.compareAndSet(false, true)) return false
        _dnsListState.update { it.copy(running = true) }
        scope.launch {
            try {
                val found = mutableMapOf<String, Long>()
                for (e in DnsList) {
                    val ms = NetTools.dnsTest(e.ip)
                    found[e.ip] = if (ms >= 0) ms else 0L
                    _dnsListState.value =
                        DnsListState(running = true, pings = found.toMap())
                }
                val sanctionIps = DnsList
                    .filter { it.note.contains("ضدتحریم") }
                    .map { it.ip }.toSet()
                val best = found
                    .filter { it.value > 0 && it.key in sanctionIps }
                    .minByOrNull { it.value }
                if (best != null) {
                    Prefs.setStr("dns_sanction_server", best.key)
                    Prefs.setStr("dns_changer_primary", best.key)
                    DnsList.firstOrNull { it.ip == best.key }?.let {
                        Prefs.setStr("dns_selected_name", it.name)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                _dnsListState.update { it.copy(running = false) }
                dnsGuard.set(false)
            }
        }
        return true
    }

    fun startDnsChangerPing(primary: String, secondary: String): Boolean {
        if (!dnsGuard.compareAndSet(false, true)) return false
        _dnsChangerState.value = DnsChangerState(running = true)
        scope.launch {
            try {
                val a = NetTools.dnsTest(primary).let { if (it >= 0) it else 0L }
                val b = NetTools.dnsTest(secondary)
                    .let { if (it >= 0) it else 0L }
                _dnsChangerState.value =
                    DnsChangerState(primaryMs = a, secondaryMs = b)
            } catch (_: Throwable) {
                _dnsChangerState.value =
                    DnsChangerState(primaryMs = 0L, secondaryMs = 0L)
            } finally {
                _dnsChangerState.update { it.copy(running = false) }
                dnsGuard.set(false)
            }
        }
        return true
    }

    fun startCountryPing(): Boolean {
        if (!countryGuard.compareAndSet(false, true)) return false
        // v6.12.0: stale results clear the moment a test starts.
        _countryState.value = CountryState(running = true)
        scope.launch {
            try {
                // Honest measured ping only: the real tunnel ping
                // stored after a connect whose proven exit was
                // that country. No anycast google.<cc> fake ping;
                // unmeasured countries stay —.
                delay(400)
                val codes = (Catalog.countries + Catalog.torCountries)
                    .map { it.first }.filter { it.isNotBlank() }
                    .distinct()
                val found = codes.mapNotNull { code ->
                    realCountryPingMs(code)?.let { code to it }
                }.toMap()
                _countryState.value = CountryState(
                    pings = found,
                    message = if (found.isEmpty()) tr(
                        "هنوز پینگ واقعی هیچ کشوری اندازه گرفته نشده؛ " +
                            "یک بار با کشور دلخواه وصل شو تا پینگ واقعی‌اش اینجا بیاید.",
                        "No real country ping measured yet; connect " +
                            "once with a country and its real ping appears here.",
                        "هێشتا پینگی ڕاستەقینەی هیچ وڵاتێک نییە.")
                    else tr(
                        "پینگ واقعی ${found.size} کشور از اتصال‌های قبلی خوانده شد؛ بقیه «—» یعنی هنوز اندازه گرفته نشده.",
                        "Real ping of ${found.size} countries read from past connects; — means not measured yet.",
                        "پینگی ڕاستەقینە خوێنرایەوە."))
            } catch (_: Throwable) {
                _countryState.value = CountryState(message = tr(
                    "تست پینگ کشورها نشد؛ دوباره بزن.",
                    "Country ping test failed; tap again.",
                    "تاقیکردنەوەی پینگ نەبوو."))
            } finally {
                _countryState.update { it.copy(running = false) }
                countryGuard.set(false)
            }
        }
        return true
    }

    fun startTelegramPing(link: String, server: String, port: Int) {
        scope.launch {
            try {
                val ms = withContext(Dispatchers.IO) {
                    Pool.tcpPing(server, port)
                }
                _telegramPings.update {
                    it + (link to if (ms >= 0) ms else 0L)
                }
            } catch (_: Throwable) {
                _telegramPings.update { it + (link to 0L) }
            }
        }
    }

    fun startToolPing() {
        scope.launch {
            try {
                val p = NetTools.pingThroughSocks(Prefs.localPort)
                _toolResult.value = if (p >= 0) "${L("ping")}: $p ms"
                else tr("تونل وصل نیست یا جواب نداد",
                    "Tunnel is not connected or did not answer",
                    "تونێل پەیوەست نییە یان وەڵامی نەدایەوە")
            } catch (_: Throwable) {
                _toolResult.value = tr("تونل وصل نیست یا جواب نداد",
                    "Tunnel is not connected or did not answer",
                    "تونێل پەیوەست نییە یان وەڵامی نەدایەوە")
            }
        }
    }

    fun startToolExitInfo() {
        scope.launch {
            try {
                val info = NetTools.exitInfo(Prefs.localPort)
                _toolResult.value = if (info.isNotBlank())
                    "${L("exit")}: $info"
                else tr("تونل وصل نیست یا جواب نداد",
                    "Tunnel is not connected or did not answer",
                    "تونێل پەیوەست نییە یان وەڵامی نەدایەوە")
            } catch (_: Throwable) {
                _toolResult.value = tr("تونل وصل نیست یا جواب نداد",
                    "Tunnel is not connected or did not answer",
                    "تونێل پەیوەست نییە یان وەڵامی نەدایەوە")
            }
        }
    }

    // --- Clean-IP scan: real TCP ping to Cloudflare ranges ---------------
    private fun loadCleanIpResults(): List<Pair<String, Long>> = try {
        Prefs.str("clean_ip_results", "").split(";")
            .mapNotNull { part ->
                val kv = part.split("=")
                if (kv.size == 2) kv[0] to (kv[1].toLongOrNull() ?: 0L)
                else null
            }.filter { it.second > 0 }
    } catch (_: Throwable) { emptyList() }

    /** Save a clean IP as the chosen one (also into the Aether peer). */
    fun saveCleanIp(ip: String, pingMs: Long) {
        Prefs.setStr("clean_ip_best", ip)
        Prefs.setLong("clean_ip_best_ping", pingMs)
        Prefs.setStr("aether_peer_addr", ip)
        Prefs.setStr("aether_peer_port", "443")
        Prefs.setStr("aether_peer", "$ip:443")
    }

    /** Connect with the saved best clean IP (the service's clean_ip
     *  method reads clean_ip_best and connects via MASQUE). */
    fun connectBestCleanIp(): Boolean {
        val ip = Prefs.str("clean_ip_best", "").trim()
            .ifBlank { _cleanIpState.value.results.firstOrNull()?.first ?: "" }
        if (ip.isBlank()) return false
        saveCleanIp(ip, Prefs.long("clean_ip_best_ping", 0L))
        Prefs.setSelectedMethod("clean_ip")
        ConnectionController.start("clean_ip", Prefs.country)
        return true
    }

    fun startCleanIpScan(): Boolean {
        if (!cleanIpGuard.compareAndSet(false, true)) return false
        cleanIpCancel = false
        val candidates = cleanIpCandidates()
        _cleanIpState.value = CleanIpState(running = true, progress = tr(
            "در حال اسکن IPهای کلادفلر…", "Scanning Cloudflare IPs…",
            "سکانکردنی IPەکانی کلادفلەر…") + " 0/${candidates.size}")
        scope.launch {
            try {
                val doneCount = java.util.concurrent.atomic.AtomicInteger(0)
                val sem = Semaphore(8) // telegram proxy test: bounded parallel
                val found = withContext(Dispatchers.IO) {
                    candidates.map { ip ->
                        async {
                            sem.withPermit {
                                val ms = if (cleanIpCancel) -1L
                                    else Pool.tcpPing(ip, 443, 2_500)
                                val d = doneCount.incrementAndGet()
                                _cleanIpState.update {
                                    it.copy(progress = tr(
                                        "در حال اسکن IPهای کلادفلر…",
                                        "Scanning Cloudflare IPs…",
                                        "سکانکردنی IPەکانی کلادفلەر…") +
                                        " $d/${candidates.size}")
                                }
                                ip to ms
                            }
                        }
                    }.awaitAll()
                }
                val alive = found.filter { it.second > 0 }
                    .sortedBy { it.second }
                Prefs.setStr("clean_ip_results",
                    alive.take(40).joinToString(";") { "${it.first}=${it.second}" })
                alive.firstOrNull()?.let { saveCleanIp(it.first, it.second) }
                _cleanIpState.value = CleanIpState(
                    progress = when {
                        cleanIpCancel -> tr("اسکن متوقف شد.",
                            "Scan stopped.", "سکان وەستا.")
                        alive.isEmpty() -> tr(
                            "هیچ IP سالمی پیدا نشد؛ دوباره اسکن کن.",
                            "No working IP found; scan again.",
                            "هیچ IPیەکی ساغ نەدۆزرایەوە؛ دیسان سکان بکە.")
                        else -> tr("بهترین IP:", "Best IP:",
                            "باشترین IP:") +
                            " ${alive.first().first} · ${alive.first().second} ms"
                    },
                    results = alive)
            } catch (t: Throwable) {
                _cleanIpState.update {
                    it.copy(progress = "❌ " + tr("اسکن خطا داد: ",
                        "Scan error: ", "سکان هەڵەی دا: ") +
                        (t.message ?: t.javaClass.simpleName))
                }
            } finally {
                _cleanIpState.update { it.copy(running = false) }
                cleanIpGuard.set(false)
            }
        }
        return true
    }

    /** Cloudflare IPv4 ranges (public) sampled across each range, plus
     *  well-known WARP-edge addresses. Real ping decides; nothing here
     *  is promised to answer. */
    private fun cleanIpCandidates(): List<String> {
        val ranges = listOf(
            "173.245.48.0" to 20, "103.21.244.0" to 22,
            "103.22.200.0" to 22, "103.31.4.0" to 22,
            "141.101.64.0" to 18, "108.162.192.0" to 18,
            "190.93.240.0" to 20, "188.114.96.0" to 20,
            "197.234.240.0" to 22, "198.41.128.0" to 17,
            "162.158.0.0" to 15, "104.16.0.0" to 13,
            "104.24.0.0" to 14, "172.64.0.0" to 13,
            "131.0.72.0" to 22,
        )
        fun toLong(ip: String): Long =
            ip.split(".").fold(0L) { acc, part ->
                (acc shl 8) or (part.toLongOrNull() ?: 0L)
            }
        fun toIp(v: Long): String =
            listOf(24, 16, 8, 0).joinToString(".") {
                ((v shr it) and 0xFF).toString()
            }
        val rnd = kotlin.random.Random(
            System.currentTimeMillis() / 60_000L)
        val out = LinkedHashSet<String>()
        out += listOf(
            "162.159.192.1", "162.159.193.1", "162.159.195.1",
            "188.114.96.1", "188.114.97.1", "188.114.98.1",
            "188.114.99.1", "141.101.64.1", "172.64.0.1", "104.16.0.1")
        for ((base, prefix) in ranges) {
            val size = 1L shl (32 - prefix)
            val count = if (prefix <= 15) 14 else 9
            repeat(count) {
                val offset = 1L + rnd.nextLong(size - 2)
                out += toIp(toLong(base) + offset)
            }
        }
        return out.toList()
    }
}

// ---------------------------------------------------------------------------
// Protocols tab (Aimobix-style, v6.2): big full-width cards stacked
// vertically — rounded-square logo at the start, big name, ping +
// test/guide chips on the second row, orange check circle at the end of
// the selected card. ONLY the Aether methods collect inside the Aether
// group card; every other method is its own card (no group headers, no
// 3-per-row tiles). aethon_config has no card here: its ready-config
// section lives inside the Aether page. The clean-IP scan is its own
// protocol card at the end. Tapping a card selects it and goes Home,
// where the big K connects it and «پروتکل» opens its page.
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

/** Ready-config (Aethon) def: aethon_config has no catalog entry/card
 *  any more; this synthetic def drives its section inside the Aether
 *  page (test/guide/settings/connect all use the real service id). */
val AethonReadyDef = MethodDef(
    "aethon_config", "پیکربندی‌های آماده", "Ready Configs", "Æ☰",
    0xFF00ACC1, Kind.AETHER,
    "پیکربندی‌های آماده و ذخیره‌شده به سبک Aethon: ماسک، وایرگارد و وایرگارد روی ماسک با امتیازدهی واقعی (پینگ، DNS، خروجی) و بهترینِ ثابت‌شده وصل می‌شود.",
    "aether", "aethon",
    guideFa = "اگر نمی‌دانی کدام پیکربندی روی شبکه‌ات جواب می‌دهد همین را بزن؛ خودش تست می‌کند و بهترینِ ثابت‌شده را وصل می‌کند.",
    group = "aether", hasConfig = false, hasSettings = true,
    countries = true,
)

/** Synthetic def for the Aether group card logo. */
private val AetherGroupDef = MethodDef(
    "aether_group", "Aether", "Aether", "Æ", 0xFFFF6D00, Kind.AETHER,
    "همهٔ روش‌های Aether", "aether", group = "aether",
    guideFa = "همهٔ روش‌های Aether اینجاست: ماسک، وایرگارد، سایفون، " +
        "تور و ترکیب‌هایشان. هر کدام کارت خودش را دارد؛ تست، راهنما " +
        "و تنظیمات هر روش روی همان کارت است.",
    hasSettings = true,
)

fun protocolMatches(
    m: MethodDef?, aetherMembers: List<MethodDef>,
    query: String, filter: String,
): Boolean {
    fun one(d: MethodDef): Boolean {
        val q = query.trim().lowercase()
        if (q.isNotEmpty() && q !in d.fa.lowercase() &&
            q !in d.en.lowercase() && q !in d.id.lowercase())
            return false
        return when (filter) {
            "ready" -> Methods.readiness(d.id) == Readiness.READY
            "config" -> d.hasConfig ||
                Methods.readiness(d.id) == Readiness.CONFIG
            "account" -> Methods.readiness(d.id) == Readiness.ACCOUNT
            "country" -> d.countries
            "ipsame" -> Methods.readiness(d.id) == Readiness.IP_SAME
            else -> true
        }
    }
    return if (m == null) aetherMembers.any { one(it) } else one(m)
}

/** v6.13.0 (akma): ready profiles — suitable protocols per use,
 *  best first. Only real methods already in the app. */
fun profileIds(profile: String): List<String> = when (profile) {
    "game" -> listOf("game", "wg", "quick", "masque", "gool",
        "free", "wayout")
    "ai" -> listOf("ai", "psiphon", "psiphon_masque", "freesocks",
        "geph", "free", "wayout", "opera", "veepn")
    "download" -> listOf("wg", "quick", "free", "masque", "gool",
        "lantern", "wayout", "opera", "veepn")
    "social" -> listOf("quick", "masque", "wg", "free", "lantern",
        "psiphon_masque", "geph", "freesocks", "opera", "veepn")
    else -> emptyList()
}

fun profileBestId(profile: String): String {
    val ids = profileIds(profile)
    // Best = lowest real saved ping among suitable tested methods,
    // else the first suitable one (honest: labelled suggested).
    return ids.mapNotNull { id ->
        savedPingMs(id)?.takeIf { it > 0 }?.let { id to it }
    }.minByOrNull { it.second }?.first
        ?: ids.firstOrNull() ?: "quick"
}

@Composable
fun ProtocolsScreen(
    accent: Color,
    goHome: () -> Unit,
    openSub: (String) -> Unit,
    back: () -> Unit = goHome,
) {
    val ctx = LocalContext.current
    val selectedPref = prefStr("selected_method", "")
    val methodPref = prefStr("method", "masque")
    val selectedId = selectedPref.ifBlank { methodPref }
        .let { if (it == "aethon_config") "aether" else it }
    val selectedCfgName = prefStr("aether_selected_config", "")
    val cleanBestIp = prefStr("clean_ip_best", "")
    val testState by UiTaskController.testState.collectAsState()
    val testing = testState.running
    var guideFor by remember { mutableStateOf<MethodDef?>(null) }
    var profile by remember { mutableStateOf("") }
    var showFilters by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("all") }
    var openGroup by remember { mutableStateOf(false) }
    var detailId by remember { mutableStateOf("") }
    var showCleanIp by remember { mutableStateOf(false) }
    guideFor?.let { GuideDialog(it) { guideFor = null } }

    val methods = remember { connectableMethods() }
    val aetherMembers = remember(methods) { methods.filter { it.group == "aether" } }
    val rows = remember(methods) {
        val out = mutableListOf<Pair<String, MethodDef?>>()
        var groupPlaced = false
        for (m in methods) {
            when {
                m.id == "aethon_config" -> Unit
                m.group == "aether" -> if (!groupPlaced) {
                    out += "aether_group" to null
                    groupPlaced = true
                }
                else -> out += m.id to m
            }
        }
        out.toList()
    }

    if (detailId.isNotEmpty()) {
        MethodDetailScreen(
            if (detailId == "aethon_config") AethonReadyDef else Methods.byId(detailId),
            accent,
            back = { detailId = "" },
            openSub = openSub,
            goHome = goHome,
            onOpenMethod = { detailId = it },
        )
        return
    }
    if (showCleanIp) { CleanIpScreen(back = { showCleanIp = false }, goHome = goHome); return }

    fun selectAndGoHome(m: MethodDef) {
        if (testing) {
            toast(
                ctx,
                tr(
                    "تست در حال اجراست؛ اول آن را متوقف کن.",
                    "A test is running; stop it first.",
                    "تاقیکردنەوە لە کاردایە؛ سەرەتا بیوەستێنە.",
                ),
            )
            return
        }
        Prefs.setSelectedMethod(m.id)
        goHome()
    }

    @Composable
    fun methodCard(m: MethodDef) {
        ProtocolCard(
            m,
            selected = m.id == selectedId,
            pingMs = if (m.id == "clean_ip") {
                if (cleanBestIp.isNotBlank()) Prefs.long("clean_ip_best_ping", 0L).takeIf { it > 0 } else null
            } else savedPingMs(m.id),
            testingThis = testing && testState.testingId == m.id,
            testEnabled = !testing,
            subtitle = when {
                m.id == "aether_manual" && selectedCfgName.isNotBlank() -> selectedCfgName
                m.id == "clean_ip" && cleanBestIp.isNotBlank() -> cleanBestIp
                m.id == "clean_ip" -> L("clean_ip_sub")
                else -> ""
            },
            onTest = {
                when (m.id) {
                    "clean_ip" -> showCleanIp = true
                    "telegram" -> detailId = m.id
                    else -> UiTaskController.startSingleTest(m)
                }
            },
            onGuide = { guideFor = m },
            onSettings = if (m.hasSettings || m.hasConfig) ({
                if (m.id == "clean_ip") showCleanIp = true else detailId = m.id
            }) else null,
            configOnly = !m.hasSettings && m.hasConfig,
            showTest = Methods.isTestable(m.id),
        ) {
            if (m.id == "clean_ip") showCleanIp = true else selectAndGoHome(m)
        }
    }

    if (openGroup) {
        LazyColumn(
            state = SectionScroll.aetherGroup,
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "ghead") {
                KurdPageHeader(
                    title = "Aether",
                    accent = accent,
                    onBack = { openGroup = false },
                    showBack = true,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHelpChip("protocols")
                }
                Spacer(Modifier.height(8.dp))
                if (!testing) {
                    KurdRedButton(
                        tr("تست گروه", "Test group", "تاقیکردنەوەی گروپ"),
                        heightDp = 44.dp,
                        accent = accent,
                    ) { UiTaskController.startGroupTest(aetherMembers) }
                } else {
                    KurdDarkButton(
                        tr("توقف تست", "Stop test", "وەستاندن"),
                        Modifier.fillMaxWidth(),
                        44.dp,
                    ) { UiTaskController.cancelTest() }
                    if (testState.total > 0) {
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { testState.done.toFloat() / testState.total.toFloat() },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                            color = accent,
                        )
                    }
                }
                if (testState.progress.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        testState.progress,
                        fontSize = 12.sp,
                        color = KurdColors.TextDim,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            items(aetherMembers, key = { it.id }) { m -> methodCard(m) }
            item(key = "gfoot") { Spacer(Modifier.height(16.dp)) }
        }
        return
    }

    LazyColumn(
        state = SectionScroll.protocols,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        item(key = "head") {
            KurdPageHeader(
                title = L("protocols"),
                accent = accent,
                onBack = back,
                showBack = false,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHelpChipCombined(listOf("protocols", "auto_connect"))
            }
            Spacer(Modifier.height(10.dp))

            // For-you: last connected + best ping from history
            run {
                val lastId = Prefs.lastMethod
                val best = methods.mapNotNull { m ->
                    // Only a real measured ping counts; failed
                    // tests store 0 and must never win "best".
                    savedPingMs(m.id)?.takeIf { it > 0L }
                        ?.let { m to it }
                }.minByOrNull { it.second }
                if (lastId.isNotBlank() || best != null) {
                    Spacer(Modifier.height(10.dp))
                    GlassPanel(Modifier.fillMaxWidth()) {
                        Column(verticalArrangement =
                            Arrangement.spacedBy(6.dp)) {
                            Text(tr("آخرین اتصال و بهترین روش",
                                "Last connection & best method",
                                "دوایین پەیوەندی و باشترین ڕێگا"),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold)
                            if (lastId.isNotBlank()) Text(
                                tr("آخرین اتصال: ", "Last connected: ",
                                    "دوایین پەیوەندی: ") +
                                    methodName(Methods.byId(lastId)),
                                fontSize = 13.sp)
                            if (best != null) Text(
                                tr("بهترین از سابقه: ", "Best from history: ",
                                    "باشترین لە مێژوو: ") +
                                    methodName(best.first) +
                                    " · ${best.second} ms",
                                fontSize = 13.sp)
                            Row(horizontalArrangement =
                                Arrangement.spacedBy(8.dp)) {
                                if (lastId.isNotBlank())
                                    OutlinedButton(onClick = {
                                        selectAndGoHome(
                                            Methods.byId(lastId)) }) {
                                        Text(tr("همان قبلی",
                                            "Same as last", "هەمان پێشوو")) }
                                if (best != null)
                                    OutlinedButton(onClick = {
                                        selectAndGoHome(best.first) }) {
                                        Text(tr("بهترین سابقه",
                                            "Best history", "باشترین")) }
                            }
                        }
                    }
                }
            }
            if (showFilters) {
                Spacer(Modifier.height(8.dp))
                FlowRowChips {
                    listOf(
                        "all" to tr("همه", "All", "هەموو"),
                        "ready" to tr("بدون کانفیگ و حساب", "No config/account", "بەبێ کانفیگ و هەژمار"),
                        "config" to tr("کانفیگ می‌خواهند", "Need config", "کانفیگ دەوێت"),
                        "account" to tr("ساخت حساب می‌خواهند", "Need account", "هەژمار دەوێت"),
                        "country" to tr("کشور انتخابی", "Country choice", "هەڵبژاردنی وڵات"),
                        "ipsame" to tr("IP عوض نمی‌شود", "IP unchanged", "IP ناگۆڕێت"),
                    ).forEach { (id, label) -> ModeChip(label, filter == id) { filter = id } }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Large Auto-connect hero card matching Screenshot 1
            GlassPanel(
                Modifier.fillMaxWidth(),
                selected = selectedId == "quick",
                onClick = {
                    if (testing) {
                        toast(
                            ctx,
                            tr(
                                "تست در حال اجراست؛ اول آن را متوقف کن.",
                                "A test is running; stop it first.",
                                "تاقیکردنەوە لە کاردایە؛ سەرەتا بیوەستێنە.",
                            ),
                        )
                    } else {
                        Prefs.setBool("auto_connect", true)
                        Prefs.setSelectedMethod("quick")
                        goHome()
                        // Like a protocol card: tapping connects
                        // itself to the best protocol (akma).
                        ConnectionController.start("quick", Prefs.country)
                    }
                },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    KurdRedIconBox(64.dp, accent) {
                        KurdIconBolt(if (isLightColor(accent)) Color(0xFF141414) else Color.White, 34.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            tr("اتصال خودکار", "Auto-connect", "پەیوەندی خۆکار"),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            maxLines = 1,
                        )
                        Text(
                            tr(
                                "بهترین پروتکل اینترنتت را خودش انتخاب می‌کند",
                                "Finds the best working protocol automatically",
                                "باشترین پرۆتۆکۆڵ خۆی هەڵدەبژێرێت",
                            ),
                            fontSize = 11.5.sp,
                            color = KurdColors.TextDim,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (selectedId == "quick") SelectedCheck()
                    else if (L.rtl) KurdIconChevronLeft(Color.White.copy(alpha = 0.90f), 16.dp)
                    else KurdIconChevronRight(Color.White.copy(alpha = 0.90f), 16.dp)
                }
            }

            if (profile.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                val bestId = profileBestId(profile)
                Text(
                    "${tr("پروتکل‌های مناسب بالا آمدند؛ بهترین: ", "Suitable protocols on top; best: ", "باشترین پێشنیار: ")}${methodName(Methods.byId(bestId))}",
                    fontSize = 12.sp,
                    color = KurdColors.TextDim,
                )
            }

            Spacer(Modifier.height(8.dp))
            if (!testing) {
                KurdDarkButton(
                    tr("تست همه پروتکل‌ها", "Test all protocols", "تاقیکردنەوەی هەموو پرۆتۆکۆڵەکان"),
                    Modifier.fillMaxWidth(),
                    44.dp,
                ) { UiTaskController.startAllTests(deep = true, connectBestAfter = false) }
            } else {
                KurdRedButton(
                    tr("توقف تست", "Stop test", "وەستاندنی تاقیکردنەوە"),
                    heightDp = 44.dp,
                    accent = accent,
                ) { UiTaskController.cancelTest() }
                if (testState.total > 0) {
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { testState.done.toFloat() / testState.total.toFloat() },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                        color = accent,
                    )
                }
            }
            if (testState.progress.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    testState.progress,
                    fontSize = 12.sp,
                    color = KurdColors.TextDim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        items(
            rows.sortedWith(
                compareByDescending { (_, m) ->
                    val ids = if (m == null) aetherMembers.map { it.id } else listOf(m.id)
                    when {
                        profile.isNotBlank() && profileBestId(profile) in ids -> 3
                        profile.isNotBlank() && ids.any { it in profileIds(profile) } -> 2
                        profile.isBlank() && filter != "all" && protocolMatches(m, aetherMembers, "", filter) -> 1
                        else -> 0
                    }
                }
            ),
            key = { it.first },
        ) { (_, m) ->
            if (m == null) {
                val selMember = aetherMembers.firstOrNull { it.id == selectedId }
                GroupCard(
                    label = "Aether",
                    members = aetherMembers,
                    selected = selMember != null || selectedId == "aether",
                    subtitle = selMember?.let { methodName(it) } ?: if (selectedId == "aether") L("ready_configs") else "",
                    testing = testing && aetherMembers.any { it.id == testState.testingId },
                    testEnabled = !testing,
                    onTest = { UiTaskController.startGroupTest(aetherMembers) },
                    onGuide = { guideFor = AetherGroupDef },
                ) { openGroup = true }
            } else {
                methodCard(m)
            }
        }
        item(key = "foot") { Spacer(Modifier.height(16.dp)) }
    }
}

/** Crisp check circle matching the theme accent colour. */
@Composable
fun SelectedCheck() {
    val accent = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(accent)
            .border(1.2.dp, Color.White.copy(alpha = 0.60f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "✓",
            color = if (isLightColor(accent)) Color.Black else Color.White,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.ExtraBold,
        )
    }
}

/**
 * Honest readiness label (v6.2.1) under every protocol name: ready/free,
 * needs config, needs account, engine not included, or IP unchanged.
 */
@Composable
fun ReadinessLabel(methodId: String) {
    val (text, color) = when (Methods.readiness(methodId)) {
        Readiness.READY -> tr("آماده · رایگان", "Ready · free", "ئامادە · خۆڕایی") to Color(0xFF2ECC71)
        Readiness.CONFIG -> tr("نیاز به کانفیگ", "Needs config", "پێویستی بە کانفیگ هەیە") to Color(0xFFFFC107)
        Readiness.ACCOUNT -> tr("نیاز به حساب", "Needs account", "پێویستی بە هەژمار هەیە") to Color(0xFFFFC107)
        Readiness.NO_ENGINE -> tr("موتورش هنوز داخل برنامه نیست", "Engine not in the app yet", "مۆتۆرەکەی هێشتا لە بەرنامەکەدا نییە") to Color(0xFFE53935)
        Readiness.IP_SAME -> tr("آی‌پی عوض نمی‌شود", "IP does not change", "IP ناگۆڕێت") to Color(0xFF90CAF9)
    }
    Text(
        text,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        color = color,
    )
}

/**
 * Protocol card matching Screenshot 1 (sized carefully so names never get crushed on 360dp phones).
 */
@Composable
fun ProtocolCard(
    m: MethodDef,
    selected: Boolean,
    pingMs: Long?,
    testingThis: Boolean,
    modifier: Modifier = Modifier,
    testEnabled: Boolean = true,
    subtitle: String = "",
    onTest: () -> Unit,
    onGuide: () -> Unit,
    onSettings: (() -> Unit)?,
    configOnly: Boolean = false,
    selectedRed: Boolean = false,
    showTest: Boolean = true,
    onClick: () -> Unit,
) {
    GlassPanel(
        modifier.fillMaxWidth(),
        selected = selected,
        selectedRed = selectedRed,
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MethodGlyph(m, 50)
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        methodName(m),
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (selected) SelectedCheck()
                }
                if (showTest) {
                    val rawResult = prefStr("test_result_${m.id}", "")
                    val pingReason = when {
                        pingMs != null && pingMs > 0 -> ""
                        rawResult.startsWith("✅") -> tr("وصل شد، پینگ گرفته نشد", "Connected, no ping", "پەیوەست بوو، پینگ نەگیرا")
                        rawResult.startsWith("⏭") -> rawResult.removePrefix("⏭").trim().take(42)
                        rawResult.startsWith("❌") -> tr("وصل نشد؛ دلیل در لاگش", "Failed; see its log", "پەیوەست نەبوو")
                        rawResult.startsWith("⏹") -> tr("تست متوقف شد", "Test stopped", "تاقیکردنەوە وەستا")
                        rawResult.startsWith("…") -> tr("در حال تست", "Testing", "لە تاقیکردنەوەدایە")
                        else -> tr("تست نشده", "Not tested", "تاقی نەکراوەتەوە")
                    }
                    PingBadge(pingMs, testingThis, pingReason)
                } else ReadinessLabel(m.id)
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        fontSize = 11.sp,
                        color = KurdColors.TextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = if (subtitle.firstOrNull()?.isDigit() == true) LtrTextStyle else TextStyle.Default,
                    )
                }
            }
            if (onSettings != null) {
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF251B1E))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                        .clickable { onSettings() },
                    contentAlignment = Alignment.Center,
                ) {
                    if (configOnly) KurdIconLogDoc(Color.White.copy(alpha = 0.88f), 14.dp)
                    else KurdIconGear(Color.White.copy(alpha = 0.88f), 15.dp)
                }
            }
            Box(
                Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF251B1E))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                    .clickable { onGuide() },
                contentAlignment = Alignment.Center,
            ) {
                Text("?", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
            if (showTest) {
                Column(
                    Modifier
                        .width(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Brush.verticalGradient(listOf(Color(0xFF261A1D), Color(0xFF140E10))))
                        .border(1.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(14.dp))
                        .clickable(enabled = testEnabled && !testingThis) { onTest() }
                        .padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    KurdIconGauge(if (testingThis) KurdColors.Amber else Color.White.copy(alpha = 0.92f), 15.dp)
                    Text(
                        if (testingThis) "..." else L("test"),
                        fontSize = 10.sp,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** Big Aether group card matching Screenshot 1, opens the group page. */
@Composable
fun GroupCard(
    label: String,
    members: List<MethodDef>,
    selected: Boolean,
    subtitle: String = "",
    testing: Boolean,
    testEnabled: Boolean = true,
    onTest: () -> Unit,
    onGuide: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val pings = members.mapNotNull { savedPingMs(it.id) }
    val bestPing = pings.filter { it > 0L }.minOrNull() ?: if (pings.isNotEmpty()) 0L else null
    GlassPanel(Modifier.fillMaxWidth(), selected = selected, onClick = onClick) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MethodGlyph(AetherGroupDef, 50)
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        label,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    if (selected) SelectedCheck()
                }
                PingBadge(bestPing, testing)
                Text(
                    subtitle.ifBlank { tr("${members.size} روش", "${members.size} methods", "${members.size} شێواز") },
                    fontSize = 11.5.sp,
                    color = KurdColors.TextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onGuide != null) {
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF251B1E))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                        .clickable { onGuide() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("?", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
            Column(
                Modifier
                    .width(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xFF261A1D), Color(0xFF140E10))))
                    .border(1.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(14.dp))
                    .clickable(enabled = testEnabled && !testing) { onTest() }
                    .padding(vertical = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                KurdIconGauge(if (testing) KurdColors.Amber else Color.White.copy(alpha = 0.92f), 15.dp)
                Text(
                    if (testing) "..." else L("test"),
                    fontSize = 10.sp,
                    color = Color.White,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Back-compat row: same big card, no installed/size/description text. */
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
    ProtocolCard(
        m, selected = selected, pingMs = savedPingMs(m.id),
        testingThis = testingThis,
        onTest = onTest ?: {},
        onGuide = onGuide ?: {},
        onSettings = null,
        onClick = onClick,
    )
}

/**
 * Clean-IP scan protocol page: real TCP ping (443) to sampled
 * Cloudflare ranges, results sorted by ping, best auto-selected and
 * saved, tap any row to select+save it, connect with the best IP via
 * Aether MASQUE. The scan runs in [UiTaskController].
 */
@Composable
fun CleanIpScreen(back: () -> Unit, goHome: () -> Unit) {
    val ctx = LocalContext.current
    val clean by UiTaskController.cleanIpState.collectAsState()
    val testState by UiTaskController.testState.collectAsState()
    val bestIp = prefStr("clean_ip_best", "")
    val bestPing = if (bestIp.isNotBlank())
        Prefs.long("clean_ip_best_ping", 0L) else null
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "head") {
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CloseButton(back)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(L("clean_ip"), fontSize = 20.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Text(L("clean_ip_sub"), fontSize = 13.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onBackground
                            .copy(alpha = 0.65f))
                }
                MethodGlyph(Methods.byId("clean_ip"), 46)
                Spacer(Modifier.width(8.dp))
                SectionHelpChip("clean_ip")
            }
            Spacer(Modifier.height(12.dp))
            GlassPanel(Modifier.fillMaxWidth(),
                selected = bestIp.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("بهترین IP ذخیره‌شده", "Saved best IP",
                            "باشترین IPی پاشەکەوتکراو"),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.65f))
                        Ltr {
                            Text(bestIp.ifBlank { "—" }, fontSize = 19.sp,
                                fontWeight = FontWeight.Bold, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                    PingBadge(bestPing)
                    if (bestIp.isNotBlank()) {
                        Spacer(Modifier.width(10.dp))
                        SelectedCheck()
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    enabled = !clean.running,
                    onClick = { UiTaskController.startCleanIpScan() },
                    modifier = Modifier.weight(1f).height(52.dp),
                ) {
                    Text(
                        if (clean.running) tr("در حال اسکن…",
                            "Scanning…", "سکانکردن…")
                        else tr("اسکن", "Scan", "سکان"),
                        fontSize = 15.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                if (clean.running) {
                    OutlinedButton(
                        onClick = { UiTaskController.cancelCleanIpScan() },
                        modifier = Modifier.height(52.dp)) {
                        Text(tr("⏹ توقف", "⏹ Stop", "⏹ وەستان"),
                            maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    enabled = bestIp.isNotBlank() && !testState.running,
                    onClick = {
                        if (UiTaskController.connectBestCleanIp()) goHome()
                        else toast(ctx, tr("اول اسکن کن تا IP پیدا شود.",
                            "Scan first to find an IP.",
                            "سەرەتا سکان بکە بۆ دۆزینەوەی IP."))
                    },
                    modifier = Modifier.weight(1f).height(52.dp),
                ) {
                    Text(tr("اتصال با بهترین IP", "Connect with best IP",
                        "پەیوەندی بە باشترین IP"),
                        fontSize = 15.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    enabled = clean.results.isNotEmpty(),
                    onClick = {
                        val best = clean.results.first()
                        UiTaskController.saveCleanIp(best.first, best.second)
                        toast(ctx, tr("بهترین IP ذخیره شد: ",
                            "Best IP saved: ",
                            "باشترین IP پاشەکەوت کرا: ") + best.first)
                    },
                    modifier = Modifier.weight(1f).height(52.dp),
                ) {
                    Text(tr("انتخاب بهترین و ذخیره",
                        "Pick best & save",
                        "هەڵبژاردنی باشترین و پاشەکەوت"),
                        fontSize = 14.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
            if (clean.progress.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(clean.progress, fontSize = 13.5.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onBackground
                        .copy(alpha = 0.8f))
            }
            if (clean.results.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("همهٔ IPهای اسکن‌شده", "All scanned IPs",
                        "هەموو IPە سکانکراوەکان") +
                        " (${clean.results.size})",
                        Modifier.weight(1f), fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    OutlinedButton(onClick = {
                        val cm = ctx.getSystemService(
                            android.content.Context.CLIPBOARD_SERVICE)
                            as ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData
                            .newPlainText("clean-ips",
                                clean.results.joinToString("\n") {
                                    it.first }))
                        toast(ctx, tr("همهٔ IPها کپی شد",
                            "All IPs copied", "هەموو IPەکان کۆپی کران"))
                    }) {
                        Text(tr("کپی همه", "Copy all", "کۆپی هەموو"),
                            maxLines = 1)
                    }
                }
                Text(tr("مرتب‌شده با پینگ واقعی؛ روی هر IP بزن تا انتخاب و ذخیره شود.",
                    "Sorted by real ping; tap an IP to select and save it.",
                    "ڕیزکراو بە پینگی ڕاستەقینە."),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground
                        .copy(alpha = 0.65f))
            }
        }
        items(clean.results.withIndex().toList(),
            key = { it.value.first }) { (idx, pair) ->
            val (ip, ping) = pair
            val sel = ip == bestIp
            GlassPanel(Modifier.fillMaxWidth(), selected = sel, onClick = {
                UiTaskController.saveCleanIp(ip, ping)
                toast(ctx, tr("انتخاب و ذخیره شد: ", "Selected & saved: ",
                    "هەڵبژێردرا و پاشەکەوت کرا: ") + ip)
            }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${idx + 1}.", fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Ltr {
                        Text(ip, Modifier.weight(1f), fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    PingBadge(ping)
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = {
                        val cm = ctx.getSystemService(
                            android.content.Context.CLIPBOARD_SERVICE)
                            as ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData
                            .newPlainText("clean-ip", ip))
                        toast(ctx, tr("کپی شد: ", "Copied: ",
                            "کۆپی کرا: ") + ip)
                    }) {
                        Text(tr("کپی", "Copy", "کۆپی"), maxLines = 1)
                    }
                    if (sel) {
                        Spacer(Modifier.width(8.dp))
                        SelectedCheck()
                    }
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

// ---------------------------------------------------------------------------
// Countries — only for countries=true protocols. Top button really pings
// a test server in every country (parallel); selection is saved before
// connecting, and the core must prove that exit country before CONNECTED
// (core team's proof; this screen only wires selection + real ping).
// ---------------------------------------------------------------------------

@Composable
fun CountryScreen(back: () -> Unit, methodId: String = "") {
    val prefKey = when (methodId) {
        "aethon_config" -> "aethon_country"
        "firefox" -> "firefox_country"
        "vpngate" -> "vpngate_country"
        else -> "country"
    }
    val selected = prefStr(prefKey, "")
    // Country ping runs in the app-level controller; saved pings show
    // immediately, live results replace them when the run finishes.
    val countryState by UiTaskController.countryState.collectAsState()
    val testing = countryState.running
    val pings = remember(countryState.pings) {
        if (countryState.pings.isNotEmpty()) countryState.pings
        else Catalog.countries.mapNotNull { (code, _) ->
            realCountryPingMs(code)?.let { code to it }
        }.toMap()
    }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "head") {
            ScreenHeader(L("country"), back)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHelpChip("countries")
            }
            Spacer(Modifier.height(8.dp))
            Button(enabled = !testing, onClick = {
                UiTaskController.startCountryPing()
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
            if (countryState.message.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(countryState.message, fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onBackground
                        .copy(alpha = 0.75f))
            }
            Spacer(Modifier.height(6.dp))
            Text(tr("پینگ هر کشور فقط بعد از اتصال واقعی با خروجی همان " +
                "کشور اندازه گرفته و نشان داده می‌شود؛ کشوری که هنوز " +
                "وصل نشده «—» دارد، عدد الکی ندارد.",
                "A country's ping is shown only after a real connect " +
                    "with that exit; unmeasured countries show —.",
                "پینگی وڵات تەنیا دوای پەیوەندی ڕاستەقینە دەزانرێت."),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.6f))
        }
        if (methodId == "firefox") {
            item(key = "firefox_anycast") {
                val sel = selected.isBlank()
                GlassPanel(Modifier.fillMaxWidth(), selected = sel,
                    onClick = { Prefs.setStr(prefKey, "") }) {
                    Row(verticalAlignment =
                        androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("نزدیک‌ترین سرور موزیلا (خودکار)",
                                "Nearest Mozilla server (auto)",
                                "نزیکترین سێرڤەری مۆزیلا"),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold)
                            Text(tr("موزیلا خودش نزدیک‌ترین سرور را می‌دهد؛ کشور واقعی بعد از اتصال اندازه گرفته و نشان داده می‌شود، کشور الکی گفته نمی‌شود.",
                                "Mozilla picks the nearest server; the real country is measured and shown after connecting.",
                                "مۆزیلا خۆی نزیکترین سێرڤەر هەڵدەبژێرێت."),
                                fontSize = 12.sp)
                        }
                        if (sel) SelectedCheck()
                    }
                }
            }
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
                    if (sel) SelectedCheck()
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}


/** v6.13.60 (akma): revive tailored — steps, revive button, result.
 *  Not a generic client panel, no Home tab for this tool. */
@Composable
fun ReviveBody() {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(
        Prefs.str("config_revive_status", "")) }
    var winner by remember { mutableStateOf(
        Prefs.str("config_revive_winner", "")) }
    val running by com.kurd.vpn.core.AppScope.running.collectAsState()
    val busy = "revive" in running
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val body = withContext(Dispatchers.IO) {
                try { ctx.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.readText() ?: "" }
                catch (_: Throwable) { "" }
            }
            if (body.isBlank()) toast(ctx, tr("فایل خوانده نشد",
                "File could not be read", "فایلەکە نەخوێنرایەوە"))
            else text = body.trim()
        }
    }
    val qrLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                QrScan.decode(ctx, uri) }
            if (decoded.isNullOrBlank()) toast(ctx, tr(
                "توی این عکس QR پیدا نشد",
                "No QR code found in that image",
                "لەم وێنەیەدا QR نەدۆزرایەوە"))
            else text = decoded.trim()
        }
    }
    fun setStatus(v: String) {
        status = v; Prefs.setStr("config_revive_status", v)
    }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("♻ زنده‌کردن کانفیگ مرده",
                "♻ Revive a dead config",
                "♻ زیندووکردنەوەی کانفیگی مردوو"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr("کانفیگی که وصل نمی‌شود را تعمیر می‌کند: " +
                "پورت جایگزین و آی‌پی تمیز را با ترافیک واقعی " +
                "تست می‌کند؛ فقط نسخه‌ای که واقعاً جواب بدهد " +
                "زنده حساب می‌شود.",
                "Repairs a dead config and traffic-tests each fix.",
                "کانفیگە مردووەکە چاک دەکاتەوە."),
                fontSize = 13.sp, lineHeight = 20.sp)
            Text(tr("1) کانفیگ مرده را اینجا بچسبان",
                "1) Paste the dead config here",
                "1) کانفیگە مردووەکە لێرە بلکێنە"),
                fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Ltr {
                OutlinedTextField(text, { text = it },
                    Modifier.fillMaxWidth(), minLines = 2, maxLines = 4,
                    textStyle = LtrTextStyle,
                    placeholder = { Text("vless://…") })
            }
            AddConfigButton(choices = listOf(
                AddConfigChoice(tr("چسباندن از کلیپ‌بورد",
                    "Paste from clipboard", "لکاندن لە کلیپبۆرد")) {
                    text = try {
                        val cm = ctx.getSystemService(
                            ClipboardManager::class.java)
                        cm?.primaryClip?.getItemAt(0)?.text
                            ?.toString() ?: ""
                    } catch (_: Throwable) { "" }
                },
                AddConfigChoice(tr("انتخاب فایل", "Choose file",
                    "هەڵبژاردنی فایل")) {
                    fileLauncher.launch(arrayOf("*/*")) },
                AddConfigChoice(tr("اسکن QR از گالری",
                    "Scan QR from gallery",
                    "سکانى QR لە گالێری")) {
                    qrLauncher.launch(arrayOf("image/*")) },
            ))
            Text(tr("2) دکمهٔ زنده کن را بزن و صبر کن",
                "2) Tap Revive and wait",
                "2) دوگمەی زیندووکردنەوە دابگرە"),
                fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Button(enabled = !busy && (text.isNotBlank() ||
                    Prefs.str("config_revive", "").isNotBlank()),
                modifier = Modifier.fillMaxWidth().height(54.dp),
                onClick = {
                    val original = text.trim().ifBlank {
                        Prefs.str("config_revive", "").trim() }
                    if (original.isBlank()) return@Button
                    Prefs.setStr("config_revive", original)
                    val appCtx = ctx.applicationContext
                    com.kurd.vpn.core.AppScope.tryLaunch(
                        "revive", "زنده‌کردن کانفیگ") {
                        setStatus(tr("در حال تعمیر و تست واقعی…",
                            "Repairing and traffic-testing…",
                            "لە چاککردنەوەدایە…"))
                        val variants = com.kurd.vpn.core
                            .ConfigReviver.variants(original)
                        val candidates = listOf(
                            "کانفیگ اصلی" to original) +
                            variants.map { it.labelFa to it.text }
                        LogStore.net("زنده‌کردن کانفیگ: " +
                            "${variants.size} تعمیر ساخته شد؛ " +
                            "همه با ترافیک واقعی تست می‌شوند…")
                        val delays = com.kurd.vpn.core.RealDelay
                            .testAll(appCtx,
                                candidates.map { it.second },
                                onProgress = { done, total ->
                                setStatus(tr(
                                    "در حال تست تعمیرها: $done از $total",
                                    "Testing repairs: $done of $total",
                                    "تاقیکردنەوە: $done لە $total"))
                            })
                        val win = candidates
                            .map { it to (delays[it.second] ?: 0L) }
                            .filter { it.second > 0 }
                            .minByOrNull { it.second }
                        if (win == null) {
                            winner = ""
                            Prefs.setStr("config_revive_winner", "")
                            setStatus(tr(
                                "❌ زنده نشد؛ هیچ تعمیری ترافیک نداد. " +
                                    "سرورش مرده یا کلیدش تمام شده؛ " +
                                    "بدون سرور زنده نمی‌شود. کانفیگ تازه بگیر.",
                                "❌ No repair passed traffic.",
                                "❌ زیندوو نەبووەوە."))
                            LogStore.net("زنده‌کردن کانفیگ: هیچ " +
                                "تعمیرى ترافیک نداد")
                        } else {
                            winner = win.first.second
                            Prefs.setStr("config_revive_winner",
                                win.first.second)
                            setStatus(tr(
                                "✅ زنده شد · تعمیر برنده: " +
                                    "${win.first.first} · پینگ " +
                                    "${win.second} ms",
                                "✅ Revived · ${win.first.first} · " +
                                    "${win.second} ms",
                                "✅ زیندوو بووەوە · ${win.second} ms"))
                            LogStore.net("زنده شد ✅ تعمیر برنده: " +
                                "${win.first.first} · پینگ " +
                                "${win.second} ms")
                        }
                    }
                }) {
                Text(if (busy) tr("در حال زنده‌کردن…",
                    "Reviving…", "لە زیندووکردنەوەدایە…")
                    else tr("♻ زنده کن", "♻ Revive", "♻ زیندووی بکەرەوە"),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold)
            }
            Text(tr("3) نتیجه اینجا می‌آید",
                "3) The result appears here",
                "3) ئەنجامەکە لێرە دەردەکەوێت"),
                fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            if (status.isNotBlank()) Text(status, fontSize = 13.5.sp,
                lineHeight = 20.sp)
            if (winner.isNotBlank()) {
                Ltr {
                    OutlinedTextField(winner, {},
                        Modifier.fillMaxWidth(), readOnly = true,
                        minLines = 2, maxLines = 4,
                        textStyle = LtrTextStyle)
                }
                Button(
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    onClick = {
                        val list = V2Store.load()
                        var e = list.firstOrNull { it.text == winner }
                        if (e == null) {
                            e = V2Entry(java.util.UUID.randomUUID()
                                .toString(), tr("کانفیگ زنده‌شده",
                                "Revived config", "کانفیگی زیندوو"),
                                winner, source = "revive", saved = true)
                            list.add(0, e); V2Store.save(list)
                        }
                        Prefs.setStr("v2kurd_selected_id", e.id)
                        Prefs.setStr("config_v2kurd", winner)
                        Prefs.setStr("v2kurd_source", "revive")
                        Prefs.setSelectedMethod("v2kurd")
                        ConnectionController.start("v2kurd", "")
                        toast(ctx, tr("در حال وصل شدن با کانفیگ زنده…",
                            "Connecting with revived config…",
                            "پەیوەست دەبێت…"))
                    }) { Text(tr("▶ همین‌جا وصل شو",
                        "▶ Connect here", "▶ لێرە پەیوەست ببە"),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f).height(50.dp),
                        onClick = {
                            val cm = ctx.getSystemService(
                                ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText(
                                "kurd", winner))
                            toast(ctx, tr("کانفیگ زنده کپی شد ✅",
                                "Revived config copied ✅",
                                "کۆپی کرا ✅"))
                        }) { Text(tr("کپی کانفیگ زنده",
                            "Copy revived config", "کۆپی بکە"),
                            maxLines = 1) }
                    Button(
                        modifier = Modifier.weight(1f).height(50.dp),
                        onClick = {
                            val list = V2Store.load()
                            if (list.none { it.text == winner }) {
                                val e = V2Entry(
                                    java.util.UUID.randomUUID()
                                        .toString(),
                                    tr("کانفیگ زنده‌شده",
                                        "Revived config",
                                        "کانفیگی زیندوو"),
                                    winner, source = "revive",
                                    saved = true)
                                list.add(0, e); V2Store.save(list)
                                toast(ctx, tr(
                                    "به v2kurd اضافه شد ✅ از آنجا وصل شو",
                                    "Added to v2kurd ✅",
                                    "زیاد کرا ✅"))
                            } else toast(ctx, tr(
                                "این کانفیگ در v2kurd هست",
                                "Already in v2kurd", "هەیە"))
                        }) { Text(tr("افزودن به v2kurd",
                            "Add to v2kurd", "زیاد بکە"),
                            maxLines = 1) }
                }
            }
        }
    }
}

/** v6.13.44 (akma): MTU per protocol. Blank = automatic. */
@Composable
fun MtuCard(def: MethodDef) {
    val ctx = LocalContext.current
    val saved = prefStr("mtu_${def.id}", "")
    var text by remember(def.id, saved) { mutableStateOf(saved) }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("MTU این پروتکل", "MTU for this protocol",
                "MTUی ئەم پرۆتۆکۆڵە"),
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(tr(
                "خالی = خودکار (پیشنهادی). اگر وصل می‌شود ولی سایت‌ها " +
                    "نیمه‌باز می‌شوند، 1280 را امتحان کن.",
                "Blank = automatic. Try 1280 if sites half-load.",
                "بەتاڵ = خۆکار. 1280 تاقی بکەرەوە."),
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurface
                    .copy(alpha = 0.65f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Ltr {
                    OutlinedTextField(text, {
                        text = it.filter { c -> c.isDigit() }.take(4)
                    }, Modifier.weight(1f), singleLine = true,
                        textStyle = LtrTextStyle,
                        placeholder = { Text("auto") })
                }
                Button(onClick = {
                    val v = text.trim().toIntOrNull()
                    if (text.isBlank()) {
                        Prefs.setStr("mtu_${def.id}", "")
                        toast(ctx, tr("MTU خودکار شد",
                            "MTU automatic", "MTU خۆکار بوو"))
                    } else if (v != null && v in 1200..1500) {
                        Prefs.setStr("mtu_${def.id}", v.toString())
                        toast(ctx, "MTU = $v ✅")
                    } else toast(ctx, tr("عدد بین 1200 تا 1500 بزن",
                        "Enter 1200..1500", "ژمارەیەک بنووسە"))
                }) { Text(tr("ثبت", "Save", "پاشەکەوت")) }
            }
            ChoiceChips(
                listOf("" to tr("خودکار", "Auto", "خۆکار"),
                    "1280" to "1280", "1320" to "1320",
                    "1400" to "1400"),
                saved,
            ) { Prefs.setStr("mtu_${def.id}", it); text = it }
        }
    }
}

/**
 * v6.13.44 (akma): per-operator fragmentation profiles + auto
 * fragment size test on his line + WireGuard endpoint scanner.
 * Honest results only; nothing claimed before his line proves it.
 */
@Composable
fun OperatorScannerCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    val current = prefStr("operator_profile", "off")
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("روش خط + اسکنر وایرگارد",
                "Line method + WireGuard scanner",
                "ڕێگای هێڵ + سکانەری وایەرگارد"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr(
                "1. یک روش را انتخاب کن (بدون روت).\n" +
                    "2. «تست روی خط من» اندازهٔ درست تکه‌تکه‌کردن را " +
                    "روی اینترنت خودت پیدا و ذخیره می‌کند.\n" +
                    "3. اسکنر وایرگارد سریع‌ترین سرور وارپِ باز روی " +
                    "خط تو را پیدا می‌کند.",
                "Pick operator, test fragment size on your line, scan WireGuard endpoints.",
                "ئۆپەراتۆرەکەت هەڵبژێرە و تاقی بکەرەوە."),
                fontSize = 13.sp, lineHeight = 20.sp)
            ChoiceChips(
                com.kurd.vpn.core.OperatorProfiles.all
                    .mapIndexed { i, p ->
                        p.id to if (p.id == "off")
                            tr("خاموش", "Off", "کوژاوە")
                        else tr("روش ${i + 1}", "Method ${i + 1}",
                            "ڕێگا ${i + 1}")
                    }, current,
            ) { id ->
                com.kurd.vpn.core.OperatorProfiles.all
                    .firstOrNull { it.id == id }?.let {
                        com.kurd.vpn.core.OperatorProfiles.apply(it)
                        toast(ctx, tr("روش انتخابی اعمال شد",
                            "Profile applied", "پڕۆفایلەکە جێبەجێ کرا"))
                    }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = busy.isEmpty(),
                    modifier = Modifier.weight(1f), onClick = {
                        busy = "frag"
                        status = tr("تست روی خط تو…",
                            "Testing on your line…", "تاقیکردنەوە…")
                        scope.launch {
                            try {
                                val r = com.kurd.vpn.core
                                    .FragmentAutoTune.tune { size, ok ->
                                        status = tr(
                                            "اندازهٔ $size: " +
                                                if (ok) "✅ رد شد"
                                                else "❌ رد نشد",
                                            "Size $size: $ok",
                                            "قەبارە $size")
                                    }
                                status = if (r.size > 0) tr(
                                    "✅ اندازهٔ درست روی خط تو: ${r.size} " +
                                        "— ذخیره شد و از این به بعد " +
                                        "خودش استفاده می‌شود.",
                                    "✅ Best size ${r.size}, saved.",
                                    "✅ قەبارەی دروست ${r.size}")
                                else tr(
                                    "هیچ اندازه‌ای روی خط تو رد نشد؛ " +
                                        "فرگمنت برای این خط جواب نمی‌دهد.",
                                    "No size passed on your line.",
                                    "هیچ قەبارەیەک تێنەپەڕی.")
                            } catch (t: Throwable) {
                                status = tr("نشد: ", "Failed: ",
                                    "نەبوو: ") +
                                    (t.message ?: t.javaClass.simpleName)
                            } finally { busy = "" }
                        }
                    }) {
                    Text(if (busy == "frag") "…" else tr(
                        "تست روی خط من", "Test on my line",
                        "تاقیکردنەوە لەسەر هێڵەکەم"), fontSize = 13.sp)
                }
                Button(enabled = busy.isEmpty(),
                    modifier = Modifier.weight(1f), onClick = {
                        busy = "wg"
                        status = tr("اسکن سرورهای وایرگارد…",
                            "Scanning WireGuard endpoints…",
                            "سکانکردن…")
                        scope.launch {
                            try {
                                val hits = com.kurd.vpn.core
                                    .WgEndpointScanner.scan { done, total ->
                                        status = tr(
                                            "اسکن وایرگارد: $done از $total",
                                            "WG scan: $done/$total",
                                            "سکان: $done/$total")
                                    }
                                if (hits.isEmpty()) {
                                    status = tr(
                                        "هیچ سرور وایرگاردی روی خط تو " +
                                            "جواب نداد؛ وایرگارد روی این " +
                                            "خط بسته است.",
                                        "No WireGuard endpoint answered.",
                                        "هیچ ڕاژەیەک وەڵامی نەدایەوە.")
                                } else {
                                    val best = hits.first()
                                    Prefs.setStr("wg_scan_best",
                                        best.endpoint)
                                    Prefs.setStr("aether_scan_ready",
                                        best.endpoint)
                                    status = tr(
                                        "✅ ${hits.size} سرور باز است؛ " +
                                            "بهترین: ${best.endpoint} " +
                                            "(${best.ms} ms، نمره ${best.score}/100، ${best.layers}) — ذخیره شد.",
                                        "✅ Fastest ${best.endpoint} (${best.ms} ms), saved.",
                                        "✅ خێراترین ${best.endpoint}")
                                }
                            } catch (t: Throwable) {
                                status = tr("نشد: ", "Failed: ",
                                    "نەبوو: ") +
                                    (t.message ?: t.javaClass.simpleName)
                            } finally { busy = "" }
                        }
                    }) {
                    Text(if (busy == "wg") "…" else tr(
                        "اسکنر وایرگارد", "WireGuard scanner",
                        "سکانەری وایەرگارد"), fontSize = 13.sp)
                }
            }
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val on = !Prefs.bool("ff_auto", false)
                    Prefs.setBool("ff_auto", on)
                    if (on) {
                        com.kurd.vpn.core.OperatorProfiles.all
                            .firstOrNull { it.id == "mtn" }?.let {
                                com.kurd.vpn.core.OperatorProfiles
                                    .apply(it) }
                        Prefs.setStr("aether_fingerprint", "firefox")
                        Prefs.setStr("reg_fingerprint", "firefox")
                    }
                    status = if (on) tr(
                        "✅ F&F خودکار روشن شد: تکه‌تکه‌کردن tlshello + اثر انگشت و رمزهای محدود، برای فایروال ایرانسل. روی کانفیگ‌های TLS اعمال می‌شود.",
                        "✅ F&F auto on for Irancell-style firewall.",
                        "✅ F&F چالاک بوو.")
                    else tr("F&F خودکار خاموش شد.",
                        "F&F auto off.", "F&F کوژایەوە.")
                }) {
                Text(tr("F&F خودکار (فایروال ایرانسل)",
                    "F&F auto (Irancell firewall)", "F&F خۆکار"))
            }
            if (status.isNotBlank()) Text(status, fontSize = 13.sp,
                lineHeight = 20.sp)
        }
    }
}

/** SNI Spoofing own panel: config + decoy SNI, connect from Home. */
@Composable
fun SniSpoofBody() {
    val ctx = LocalContext.current
    var cfg by remember { mutableStateOf(
        Prefs.str("config_sni_spoof", "")) }
    var decoy by remember { mutableStateOf(
        Prefs.str("sni_spoof_decoy", "www.google.com")) }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("SNI Spoofing — اسم پوششی",
                "SNI Spoofing — decoy name", "SNI Spoofing"),
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(tr(
                "1. کانفیگ CDN/Worker خودت (vless/vmess/trojan) را بچسبان.\n" +
                "2. اسم پوششی سالم را انتخاب کن؛ فیلتر همین اسم را می‌بیند، نه اسم واقعی سرور را.\n" +
                "3. ذخیره کن و از صفحهٔ اصلی وصل شو. روی بعضی خط‌ها جواب نمی‌دهد؛ آن‌وقت اسم یا کانفیگ را عوض کن.",
                "Paste your CDN config, pick a decoy SNI, save, connect from Home.",
                "کانفیگەکەت بلکێنە و ناوی پوششی هەڵبژێرە."),
                fontSize = 13.sp, lineHeight = 20.sp)
            Ltr {
                OutlinedTextField(cfg, { cfg = it },
                    Modifier.fillMaxWidth().height(90.dp),
                    placeholder = { Text("vless://…") },
                    label = { Text(tr("کانفیگ CDN", "CDN config",
                        "کانفیگی CDN")) })
            }
            ChoiceChips(
                listOf("www.google.com" to "Google",
                    "www.microsoft.com" to "Microsoft",
                    "www.apple.com" to "Apple",
                    "cdn.jsdelivr.net" to "jsDelivr"),
                decoy) { decoy = it }
            Ltr {
                OutlinedTextField(decoy, { decoy = it },
                    Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(tr("اسم پوششی (SNI)",
                        "Decoy SNI", "ناوی پوششی")) })
            }
            Button(
                modifier = Modifier.fillMaxWidth().height(52.dp),
                onClick = {
                    Prefs.setStr("config_sni_spoof", cfg.trim())
                    Prefs.setStr("sni_spoof_decoy", decoy.trim())
                    toast(ctx, tr(
                        "ذخیره شد؛ از صفحهٔ اصلی وصل شو",
                        "Saved; connect from Home", "پاشەکەوت کرا"))
                }) {
                Text(tr("ذخیره", "Save", "پاشەکەوت"),
                    fontWeight = FontWeight.Bold)
            }
        }
    }
}
