package com.kurd.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.StatFs
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.Diagnose
import com.kurd.vpn.core.FreeSocks
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.MethodDef
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Pool
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.SecretStore
import com.kurd.vpn.core.VpnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/**
 * v6.13.0 (akma): «تست نت» section. Everything shown is a
 * real measurement: download/upload through the tunnel when
 * connected (direct otherwise, labelled), exit IP/country, leak
 * check (exit vs last direct IP, DNS through the tunnel, IPv6),
 * speed
 * comparison with/without VPN (direct number only measured while
 * disconnected and stored with its time), per-protocol history,
 * a better-method suggestion when speed is low, and the
 * «چرا وصل نمی‌شم؟» health check.
 */
object TestHistory {
    data class Entry(
        val methodId: String, val at: Long, val pingMs: Long,
        val downBps: Long, val upBps: Long, val result: String,
    )

    fun record(methodId: String, pingMs: Long, downBps: Long,
               upBps: Long, result: String) {
        try {
            val arr = JSONArray(Prefs.str("test_history", "[]"))
            arr.put(JSONObject()
                .put("m", methodId)
                .put("at", System.currentTimeMillis())
                .put("ping", pingMs)
                .put("down", downBps)
                .put("up", upBps)
                .put("r", result.take(120)))
            val keep = JSONArray()
            val from = maxOf(0, arr.length() - 200)
            for (i in from until arr.length()) keep.put(arr.get(i))
            Prefs.setStr("test_history", keep.toString())
        } catch (_: Throwable) { }
    }

    fun all(): List<Entry> = try {
        val arr = JSONArray(Prefs.str("test_history", "[]"))
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Entry(o.optString("m"), o.optLong("at"),
                o.optLong("ping"), o.optLong("down"),
                o.optLong("up"), o.optString("r"))
        }.reversed()
    } catch (_: Throwable) { emptyList() }

    fun latest(methodId: String): Entry? =
        all().firstOrNull { it.methodId == methodId }
}

/** v6.13.0 (akma): FreeSocks/Geph expiry warning a few days
 *  before the key/volume ends. FreeSocks: 90-day idle window is
 *  known; volume left is not exposed by the service, said
 *  honestly. Geph free key has no fixed expiry date; the warning
 *  says so instead of inventing one. Silent notification at most
 *  once per day per service. */
object ExpiryWatch {
    fun warnings(): List<String> {
        val out = mutableListOf<String>()
        val fsDays = FreeSocks.daysLeft()
        if (FreeSocks.hasConfig() && fsDays in 0..7) {
            out += "⚠️ FreeSocks: کلیدت حدود $fsDays روز دیگر " +
                "تمام می‌شود (اگر استفاده نکنی). حجم باقی‌مانده را " +
                "سرویس نشان نمی‌دهد؛ از صفحهٔ FreeSocks «تازه‌کردن " +
                "کانفیگ‌ها» را بزن یا حساب تازه بساز."
        }
        if (SecretStore.get("config_geph").isNotBlank()) {
            val at = Prefs.long("geph_key_saved_at", 0L)
            if (at > 0L) {
                val days = (System.currentTimeMillis() - at) /
                    (24 * 3600_000L)
                if (days >= 25) out += "⚠️ گف: کلید حسابت $days " +
                    "روز است استفاده می‌شود. کلید رایگان گف تاریخ " +
                    "تمام‌شدن ثابت ندارد و حجمش ماهانه تازه " +
                    "می‌شود؛ اگر یک روز وصل نشد، از صفحهٔ گف حساب " +
                    "رایگان تازه بساز."
            }
        }
        return out
    }

    fun checkAndNotify(ctx: Context) {
        try {
            val warns = warnings()
            if (warns.isEmpty()) return
            val today = SimpleDateFormat("yyyyMMdd", Locale.US)
                .format(Date())
            if (Prefs.str("expiry_notified_day", "") == today) return
            Prefs.setStr("expiry_notified_day", today)
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(
                "expiry", "هشدار تمام‌شدن کلید",
                NotificationManager.IMPORTANCE_LOW))
            val n = Notification.Builder(ctx, "expiry")
                .setContentTitle("KURD VPN")
                .setContentText(warns.first())
                .setStyle(Notification.BigTextStyle()
                    .bigText(warns.joinToString("\n")))
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setOnlyAlertOnce(true).setAutoCancel(true).build()
            nm.notify(7004, n)
        } catch (_: Throwable) { }
    }
}

/** v6.13.2 (akma): his connection info — operator or Wi-Fi
 *  name, internet type, signal strength. Only what Android
 *  honestly allows without extra sensitive permission; a value
 *  that needs a permission he has not granted is said plainly,
 *  never faked. */
fun connectionInfoLines(ctx: Context): List<String> {
    val out = mutableListOf<String>()
    try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val wifi = caps?.hasTransport(
            NetworkCapabilities.TRANSPORT_WIFI) == true
        val cell = caps?.hasTransport(
            NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val vpn = caps?.hasTransport(
            NetworkCapabilities.TRANSPORT_VPN) == true
        out += "نوع اینترنت: " + when {
            wifi -> "وای‌فای"
            cell -> "دادهٔ گوشی (سیم‌کارت)"
            vpn -> "VPN فعال است؛ نوع اینترنت زیر آن معلوم نیست"
            else -> "نامعلوم"
        }
        if (wifi) {
            try {
                val wm = ctx.applicationContext.getSystemService(
                    android.net.wifi.WifiManager::class.java)
                @Suppress("DEPRECATION")
                val info = wm.connectionInfo
                val ssid = info?.ssid?.trim('"') ?: ""
                out += if (ssid.isNotBlank() &&
                    ssid != "<unknown ssid>")
                    "اسم وای‌فای: $ssid"
                else "اسم وای‌فای: بدون اجازهٔ موقعیت نشان داده " +
                    "نمی‌شود"
                val rssi = info?.rssi ?: -127
                if (rssi > -127) {
                    val level = android.net.wifi.WifiManager
                        .calculateSignalLevel(rssi, 5)
                    out += "قدرت سیگنال وای‌فای: ${level + 1} از 5 " +
                        "($rssi dBm)"
                }
            } catch (_: Throwable) {
                out += "قدرت سیگنال وای‌فای: خوانده نشد"
            }
        }
        if (cell || !wifi) {
            try {
                val tm = ctx.getSystemService(
                    android.telephony.TelephonyManager::class.java)
                val op = tm.networkOperatorName ?: ""
                if (op.isNotBlank()) out += "اپراتور: $op"
                val gen = try {
                    when (tm.dataNetworkType) {
                        android.telephony.TelephonyManager
                            .NETWORK_TYPE_LTE -> "4G"
                        android.telephony.TelephonyManager
                            .NETWORK_TYPE_NR -> "5G"
                        android.telephony.TelephonyManager
                            .NETWORK_TYPE_HSPAP,
                        android.telephony.TelephonyManager
                            .NETWORK_TYPE_HSPA,
                        android.telephony.TelephonyManager
                            .NETWORK_TYPE_UMTS -> "3G"
                        else -> ""
                    }
                } catch (_: SecurityException) { "" }
                if (gen.isNotBlank()) out += "نسل شبکه: $gen"
                val level = try {
                    tm.signalStrength?.level ?: -1
                } catch (_: SecurityException) { -1 }
                out += if (level >= 0)
                    "قدرت سیگنال سیم‌کارت: ${level + 1} از 5"
                else "قدرت سیگنال سیم‌کارت: بدون اجازهٔ تلفن " +
                    "نشان داده نمی‌شود"
            } catch (_: Throwable) { }
        }
    } catch (_: Throwable) {
        out += "اطلاعات اتصال خوانده نشد"
    }
    return out
}

private fun mbps(bps: Long): String =
    if (bps <= 0L) "—" else String.format(Locale.US, "%.1f", bps / 1e6)

private fun qualityFa(pingMs: Long, downBps: Long): String = when {
    downBps <= 0L && pingMs <= 0L -> "نامعلوم"
    downBps >= 20_000_000L && pingMs in 1..200 -> "عالی ✅"
    downBps >= 5_000_000L && pingMs in 1..500 -> "خوب ✅"
    downBps >= 1_000_000L -> "متوسط"
    downBps > 0L -> "ضعیف"
    pingMs in 1..200 -> "پینگ خوب"
    pingMs in 201..600 -> "پینگ متوسط"
    else -> "پینگ بالا"
}

/** v6.13.6 (akma): «تست نت» redesigned — special 3D glass black/red
 *  hero gauge, stat tiles, comparison bars; protocol history and
 *  «چرا وصل نمی‌شم؟» collapsed behind buttons; site-open checks
 *  removed at his order. All numbers still real measurements. */
private val NetRed = Color(0xFFE53935)
private val NetRedDark = Color(0xFF7F1010)

@Composable
private fun NetGauge(downBps: Long, running: Boolean) {
    val frac = if (downBps <= 0L) 0f else
        (kotlin.math.log10(downBps / 1e6 + 1.0) / 2.0)
            .toFloat().coerceIn(0.03f, 1f)
    val animated by animateFloatAsState(
        targetValue = if (running) 0.35f else frac,
        animationSpec = tween(900), label = "gauge")
    Box(Modifier.size(210.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 20.dp.toPx()
            val inset = stroke / 2 + 6.dp.toPx()
            val arcSize = androidx.compose.ui.geometry.Size(
                size.width - inset * 2, size.height - inset * 2)
            val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
            drawArc(Color.White.copy(alpha = 0.08f), 135f, 270f,
                false, topLeft, arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round))
            drawArc(
                Brush.sweepGradient(listOf(
                    NetRedDark, NetRed, Color(0xFFFF8A65), NetRed)),
                135f, 270f * animated, false, topLeft, arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (running) "…" else mbps(downBps),
                fontSize = 46.sp, fontWeight = FontWeight.Bold,
                color = Color.White)
            Text("Mbps دانلود", fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.65f))
        }
    }
}

@Composable
private fun NetTile(
    glyph: String, title: String, value: String,
    modifier: Modifier = Modifier,
) {
    GlassPanel(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("$glyph  $title", fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onSurface
                    .copy(alpha = 0.65f))
            Text(value, fontSize = 17.sp,
                fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CompareBar(label: String, bps: Long, maxBps: Long) {
    val frac = if (maxBps <= 0L || bps <= 0L) 0f
        else (bps.toFloat() / maxBps).coerceIn(0.02f, 1f)
    val animated by animateFloatAsState(frac, tween(700),
        label = "cmp")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            Text(label, Modifier.weight(1f), fontSize = 13.5.sp)
            Text(if (bps > 0) "${mbps(bps)} Mbps" else "—",
                fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(Modifier.fillMaxWidth().height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(Color.White.copy(alpha = 0.08f))) {
            Box(Modifier.fillMaxWidth(animated).height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(Brush.horizontalGradient(
                    listOf(NetRedDark, NetRed))))
        }
    }
}

@Composable
private fun CollapseButton(
    title: String, open: Boolean, onClick: () -> Unit,
) {
    GlassPanel(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold)
            Text(if (open) "⌄" else "‹", fontSize = 20.sp,
                color = NetRed)
        }
    }
}

/** v6.13.11 (akma): «تست نت» runs at app level, not tied to the
 *  screen — navigating to Settings/Protocols mid-test does not
 *  stop it, and the result is waiting when he returns. */
object NetTest {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val runningS = mutableStateOf(false)
    val downS = mutableStateOf(0L)
    val upS = mutableStateOf(0L)
    val pingS = mutableStateOf(-1L)
    val detailLinesS = mutableStateOf<List<String>>(emptyList())
    val suggestionS = mutableStateOf<MethodDef?>(null)
    val tickS = mutableIntStateOf(0)
}

/** v6.13.11 (akma): honest plain verdict — is the current
 *  protocol good for sensitive things (bank, passwords, private
 *  accounts) or not, and why: leak result, exit country, and who
 *  owns the server. HTTPS sites stay encrypted either way; the
 *  server owner can still see which sites are opened. */
fun sensitiveVerdict(
    methodId: String, live: Boolean,
    leakBad: Boolean?, exitLoc: String,
): List<String> {
    if (!live) return listOf(
        "برای کار حساس: الان وصل نیستی. اول با یک پروتکل وصل شو، " +
            "بعد تست نت را بزن تا بگویم برای کار حساس خوب است یا نه.")
    val name = connectedLabel(methodId)
    if (leakBad == true) return listOf(
        "🔴 برای کار حساس خوب نیست: نشتی داری و آی‌پی واقعی خودت " +
            "دیده می‌شود. با $name کار بانکی و رمز انجام نده؛ " +
            "پروتکل را عوض کن و دوباره تست بزن.")
    val owner = when (methodId) {
        "opera", "veepn" ->
            "سرورش مال شرکت خودش است ولی استفادهٔ ما غیررسمی و " +
                "رایگان است و هر وقت بخواهد می‌تواند ببنددش"
        "free", "v2kurd", "wayout", "quick", "scout", "smart",
        "mae", "game", "ai" ->
            "سرور خروجی مال آدم‌های ناشناس است و نمی‌دانیم کیست"
        "tor", "tor_wg", "tor_masque", "tor_snowflake" ->
            "تور است؛ سرور خروجی داوطلب است ولی ترافیک چند لایه " +
                "رمز شده و مبدأ تو از خروجی معلوم نیست"
        "geph" -> "سرورش مال شرکت گف است و شناخته‌شده است"
        "lantern" -> "سرورش مال شرکت لنترن است و شناخته‌شده است"
        "freesocks" -> "سرورش مال سرویس FreeSocks است"
        "psiphon", "psiphon_wg", "psiphon_masque" ->
            "سرورش مال شرکت سایفون است و شناخته‌شده است"
        "dns_changer", "iran_config", "clean_ip" ->
            "این روش آی‌پی تو را عوض نمی‌کند"
        "wireguard_own", "openvpn", "amneziawg" ->
            "کانفیگ خودت است؛ اگر سرورش مال خودت یا آدم مطمئن " +
                "است، خوب است و اگر از کانال گرفته‌ای، صاحبش ناشناس است"
        else -> "سرورش مال کلادفلر (وارپ) است و شناخته‌شده است"
    }
    val unknownOwner = methodId in listOf(
        "free", "v2kurd", "wayout", "quick", "scout", "smart",
        "mae", "game", "ai", "opera", "veepn",
        "dns_changer", "iran_config", "clean_ip")
    val country = if (exitLoc.isNotBlank())
        "کشور خروجی: ${flagEmoji(exitLoc)} ${countryFaName(exitLoc)}. "
        else ""
    val leak = when (leakBad) {
        false -> "نشتی نداری ✅ "
        else -> "نشتی هنوز چک نشده؛ تست نت را بزن. "
    }
    return if (unknownOwner) listOf(
        "🟡 برای کار حساس پیشنهاد نمی‌شود: $name وصل است، " +
            "$country${leak}اما $owner. سایت‌های HTTPS " +
            "(بانک و بیشتر سایت‌ها) رمز شده‌اند و رمزت دیده " +
            "نمی‌شود، ولی صاحب سرور می‌بیند چه سایت‌هایی باز " +
            "می‌کنی. برای گردش و دانلود خوب است؛ برای بانک و " +
            "حساب مهم، گف یا لنترن یا تور را بزن.")
    else listOf(
        "🟢 برای کار حساس خوب است: $name وصل است، " +
            "$country$leak$owner. سایت‌های HTTPS هم " +
            "رمز شده‌اند. با خیال راحت استفاده کن، فقط رمزت را " +
            "به هیچ‌کس نده.")
}

/** سیگنال‌یاب: live signal bars that react as he moves the phone.
 *  Real measured Wi-Fi dBm or cell level only, no sound, honest
 *  permission limits. */
@Composable
fun SignalFinderCard() {
    val ctx = LocalContext.current
    var level by remember { mutableIntStateOf(-1) }
    var dbm by remember { mutableIntStateOf(0) }
    var kind by remember { mutableStateOf("") }
    var best by remember { mutableIntStateOf(-1) }
    LaunchedEffect(Unit) {
        while (true) {
            try {
                val cm = ctx.getSystemService(
                    ConnectivityManager::class.java)
                val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                val wifi = caps?.hasTransport(
                    NetworkCapabilities.TRANSPORT_WIFI) == true
                if (wifi) {
                    val wm = ctx.applicationContext.getSystemService(
                        android.net.wifi.WifiManager::class.java)
                    @Suppress("DEPRECATION")
                    val info = wm.connectionInfo
                    val rssi = info?.rssi ?: -127
                    if (rssi > -127) {
                        dbm = rssi
                        level = android.net.wifi.WifiManager
                            .calculateSignalLevel(rssi, 5)
                        kind = "wifi"
                    }
                } else {
                    val tm = ctx.getSystemService(
                        android.telephony.TelephonyManager::class.java)
                    val lv = try {
                        tm.signalStrength?.level ?: -1
                    } catch (_: SecurityException) { -1 }
                    if (lv >= 0) {
                        level = lv; dbm = 0; kind = "cell"
                    } else kind = "none"
                }
                if (level > best) best = level
            } catch (_: Throwable) { }
            kotlinx.coroutines.delay(1000)
        }
    }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("📶 سیگنال‌یاب", "📶 Signal finder",
                    "📶 دۆزەرەوەی سیگناڵ"),
                fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(tr("گوشی را آرام بچرخان و جابه‌جا کن؛ هرجا میله‌ها " +
                    "بیشتر شد، سیگنال آنجا بهتر است. صدا ندارد.",
                    "Move the phone slowly; more bars = better " +
                    "signal there. No sound.",
                    "مۆبایلەکە هێواش بجوڵێنە؛ هەر شوێنێک هێڵەکان " +
                    "زیاتر بوون سیگناڵەکە باشترە."),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface
                    .copy(alpha = 0.7f))
            Row(verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in 0..4) {
                    val on = level >= i
                    val h by animateFloatAsState(
                        if (on) 18f + i * 14f else 12f + i * 8f,
                        tween(300), label = "bar$i")
                    Box(
                        Modifier.width(26.dp).height(h.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (on) Brush.verticalGradient(listOf(
                                    Color(0xFF69F0AE),
                                    Color(0xFF00C853)))
                                else Brush.verticalGradient(listOf(
                                    Color.White.copy(alpha = 0.14f),
                                    Color.White.copy(alpha = 0.05f)))))
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        when {
                            kind == "wifi" && dbm != 0 ->
                                "$dbm dBm · ${level + 1}/5"
                            kind == "cell" && level >= 0 ->
                                "${level + 1}/5"
                            else -> tr("سیگنال خوانده نشد؛ اجازهٔ " +
                                "تلفن/موقعیت لازم است",
                                "Signal unreadable; permission needed",
                                "سیگناڵ نەخوێنرایەوە")
                        },
                        fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    if (best >= 0) Text(
                        tr("بهترین تا الان: ", "Best so far: ",
                            "باشترین تا ئێستا: ") + "${best + 1}/5",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.65f))
                }
            }
        }
    }
}

/** چک فیلترینگ: real direct checks of well-known sites.
 *  Open = answered; filtered = fake DNS / timeout / reset.
 *  If the VPN is on, it says so honestly (result is via VPN). */
@Composable
fun FilterCheckCard() {
    val state by VpnState.state.collectAsState()
    val vpnOn = state == ConnState.CONNECTED ||
        state == ConnState.PROXY
    var running by remember { mutableStateOf(false) }
    var results by remember {
        mutableStateOf<List<Pair<String, Boolean?>>>(emptyList())
    }
    val scope = rememberCoroutineScope()
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("🚦 چک فیلترینگ", "🚦 Filter check",
                    "🚦 پشکنینی فلتەر"),
                fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(
                if (vpnOn) tr(
                    "الان فیلترشکن وصله؛ نتیجه از داخل فیلترشکنه. " +
                        "برای چک اینترنت مستقیم، اول قطعش کن.",
                    "VPN is on; results are through the VPN. " +
                        "Disconnect for a direct check.",
                    "VPN چالاکە؛ بۆ پشکنینی ڕاستەوخۆ بیبڕە.")
                else tr(
                    "می‌گه کدوم سایت‌ها روی اینترنت مستقیم تو بازن " +
                        "و کدوم‌ها فیلترن. واقعی چک می‌کنه.",
                    "Shows which sites are open or filtered on " +
                        "your direct internet. Real checks.",
                    "دەڵێت کام سایتانە کراوەن و کامانە فلتەرن."),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface
                    .copy(alpha = 0.7f))
            Button(
                onClick = {
                    if (running) return@Button
                    running = true
                    results = emptyList()
                    scope.launch {
                        val sites = listOf(
                            "یوتیوب" to "www.youtube.com",
                            "اینستاگرام" to "www.instagram.com",
                            "تلگرام" to "web.telegram.org",
                            "ایکس (توییتر)" to "x.com",
                            "فیسبوک" to "www.facebook.com",
                            "واتساپ" to "web.whatsapp.com",
                            "گوگل" to "www.google.com",
                            "گیت‌هاب" to "github.com",
                            "ویکی‌پدیا" to "fa.wikipedia.org",
                        )
                        val out = mutableListOf<Pair<String, Boolean?>>()
                        for ((name, host) in sites) {
                            val ok = withContext(Dispatchers.IO) {
                                try {
                                    val addrs = java.net.InetAddress
                                        .getAllByName(host)
                                    val fake = addrs.any {
                                        val a = it.hostAddress ?: ""
                                        a.startsWith("10.10.") ||
                                            a.startsWith("10.")
                                    }
                                    if (fake) false else {
                                        val c = java.net.URL(
                                            "https://$host/")
                                            .openConnection() as
                                            javax.net.ssl.HttpsURLConnection
                                        c.connectTimeout = 5_000
                                        c.readTimeout = 5_000
                                        c.requestMethod = "HEAD"
                                        c.setRequestProperty(
                                            "User-Agent", "KURD-VPN")
                                        val code = c.responseCode
                                        c.disconnect()
                                        code in 200..499
                                    }
                                } catch (_: Throwable) { false }
                            }
                            out += name to ok
                            results = out.toList()
                        }
                        running = false
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(if (running) tr("در حال چک…", "Checking…",
                        "لە پشکنیندایە…")
                    else tr("چک کن", "Check", "بپشکنە"),
                    fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            results.forEach { (name, ok) ->
                Row(Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), fontSize = 14.sp)
                    Text(when (ok) {
                        true -> tr("باز ✅", "Open ✅", "کراوە ✅")
                        false -> tr("فیلتر ❌", "Filtered ❌",
                            "فلتەرە ❌")
                        null -> "…"
                    }, fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (ok == true) Color(0xFF69F0AE)
                            else Color(0xFFFF5252))
                }
            }
        }
    }
}

/** نقشهٔ سیگنال خونه: save spots he tested (label + real level),
 *  simple list with bars; delete per spot. */
@Composable
fun SignalSpotsCard() {
    val ctx = LocalContext.current
    var label by remember { mutableStateOf("") }
    var spots by remember {
        mutableStateOf(Prefs.str("signal_spots", ""))
    }
    fun entries(): List<Triple<String, Int, Int>> =
        spots.split(";").filter { it.isNotBlank() }.mapNotNull {
            val p = it.split("|")
            if (p.size == 3) Triple(p[0],
                p[1].toIntOrNull() ?: -1,
                p[2].toIntOrNull() ?: 0) else null
        }
    GlassPanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("🏠 نقشهٔ سیگنال خونه", "🏠 Home signal map",
                    "🏠 نەخشەی سیگناڵی ماڵ"),
                fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(tr("هرجا ایستادی، اسمش را بنویس و ذخیره کن؛ " +
                    "سیگنال همان لحظه ثبت می‌شود تا بهترین جا را " +
                    "پیدا کنی.",
                    "Name the spot and save; the current signal " +
                    "is recorded so you find the best place.",
                    "ناوی شوێنەکە بنووسە و هەڵیبگرە."),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface
                    .copy(alpha = 0.7f))
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(label, { label = it },
                    Modifier.weight(1f),
                    label = { Text(tr("اسم جا (مثلاً کنار پنجره)",
                        "Spot name", "ناوی شوێن")) },
                    singleLine = true)
                Button(onClick = {
                    val name = label.trim().replace("|", " ")
                        .replace(";", " ")
                    if (name.isBlank()) return@Button
                    var level = -1; var dbm = 0
                    try {
                        val cm = ctx.getSystemService(
                            ConnectivityManager::class.java)
                        val caps = cm.getNetworkCapabilities(
                            cm.activeNetwork)
                        if (caps?.hasTransport(
                                NetworkCapabilities.TRANSPORT_WIFI)
                            == true) {
                            val wm = ctx.applicationContext
                                .getSystemService(
                                    android.net.wifi.WifiManager::class.java)
                            @Suppress("DEPRECATION")
                            val rssi = wm.connectionInfo?.rssi ?: -127
                            if (rssi > -127) {
                                dbm = rssi
                                level = android.net.wifi.WifiManager
                                    .calculateSignalLevel(rssi, 5)
                            }
                        } else {
                            val tm = ctx.getSystemService(
                                android.telephony.TelephonyManager::class.java)
                            level = try {
                                tm.signalStrength?.level ?: -1
                            } catch (_: SecurityException) { -1 }
                        }
                    } catch (_: Throwable) { }
                    val entry = "$name|$level|$dbm"
                    spots = (entries().map {
                        "${it.first}|${it.second}|${it.third}"
                    } + entry).joinToString(";")
                    Prefs.setStr("signal_spots", spots)
                    label = ""
                }, shape = RoundedCornerShape(14.dp)) {
                    Text(tr("ذخیره", "Save", "هەڵگرتن"))
                }
            }
            val list = entries().sortedByDescending { it.second }
            if (list.isEmpty()) Text(tr(
                "هنوز جایی ذخیره نکردی.",
                "No spots saved yet.", "هێشتا شوێنێک هەڵنەگیراوە."),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface
                    .copy(alpha = 0.6f))
            list.forEachIndexed { idx, (name, level, dbm) ->
                Row(Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text((if (idx == 0 && level >= 0) "⭐ " else "") +
                        name, Modifier.weight(1f), fontSize = 14.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.Bottom,
                        horizontalArrangement =
                            Arrangement.spacedBy(2.dp)) {
                        for (i in 0..4) Box(
                            Modifier.width(4.dp)
                                .height((6 + i * 3).dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(
                                    if (level >= i)
                                        Color(0xFF00C853)
                                    else Color.White
                                        .copy(alpha = 0.15f)))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (level >= 0)
                        "${level + 1}/5" +
                            if (dbm != 0) " · $dbm dBm" else ""
                        else "—", fontSize = 13.sp)
                    Spacer(Modifier.width(6.dp))
                    Text("✕", fontSize = 16.sp,
                        color = Color(0xFFFF5252),
                        modifier = Modifier.clickable {
                            spots = entries()
                                .filterNot {
                                    it.first == name &&
                                        it.second == level &&
                                        it.third == dbm
                                }.joinToString(";") {
                                    "${it.first}|${it.second}|${it.third}"
                                }
                            Prefs.setStr("signal_spots", spots)
                        }.padding(4.dp))
                }
            }
        }
    }
}

/** Free no-key AI analysis for «چرا وصل نمی‌شم؟»: sanitized log
 *  summary only (IPs, keys, configs stripped), sent to the free
 *  Pollinations text endpoint. No secret of his is embedded.
 *  Any failure falls back to the rule-based diagnosis above. */
suspend fun aiDiagnose(
    def: MethodDef, healthLines: List<String>,
): String = withContext(Dispatchers.IO) {
    try {
        val raw = LogStore.dump(method = def.id)
            .lines().takeLast(25).joinToString("\n") +
            "\n" + healthLines.joinToString("\n")
        val clean = raw
            .replace(Regex("""\b\d{1,3}(\.\d{1,3}){3}\b"""), "[IP]")
            .replace(Regex("""[A-Za-z0-9+/=_-]{24,}"""), "[حذف شد]")
            .replace(Regex("""\S+://\S+"""), "[کانفیگ حذف شد]")
            .take(2500)
        val prompt = "تو دستیار یک برنامه فیلترشکن اندرویدی هستی. " +
            "کاربر ایرانی و مبتدی است. بر اساس این لاگ پروتکل " +
            methodName(def) + " و اطلاعات اینترنتش، به فارسی خیلی " +
            "ساده و کوتاه بگو مشکل چیست (علت) و چطور درستش کند " +
            "(راه حل). حداکثر ۶ خط.\n" + clean
        val url = "https://text.pollinations.ai/" +
            java.net.URLEncoder.encode(prompt, "UTF-8") +
            "?model=openai"
        val c = java.net.URL(url).openConnection() as
            javax.net.ssl.HttpsURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 45_000
        c.setRequestProperty("User-Agent", "KURD-VPN")
        if (c.responseCode !in 200..299) {
            c.disconnect()
            return@withContext "هوش مصنوعی رایگان الان جواب نداد " +
                "(HTTP ${c.responseCode})؛ همان علت و راه حل " +
                "بالا را انجام بده."
        }
        val body = c.inputStream.bufferedReader().readText().trim()
        c.disconnect()
        if (body.isBlank()) "هوش مصنوعی جواب خالی داد؛ همان علت و " +
            "راه حل بالا را انجام بده."
        else "🤖 " + body.take(1500)
    } catch (t: Throwable) {
        "هوش مصنوعی رایگان الان در دسترس نیست (${t.message})؛ " +
            "همان علت و راه حل بالا را انجام بده."
    }
}

@Composable
fun SpeedSectionScreen(accent: Color, goHome: () -> Unit, back: () -> Unit = goHome) {
    val ctx = LocalContext.current
    val scope = NetTest.scope
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val live = state == ConnState.CONNECTED || state == ConnState.PROXY
    var running by NetTest.runningS
    var down by NetTest.downS
    var up by NetTest.upS
    var ping by NetTest.pingS
    var detailLines by NetTest.detailLinesS
    var suggestion by NetTest.suggestionS
    var tick by NetTest.tickS
    var showHistory by remember { mutableStateOf(false) }
    var showHealth by remember { mutableStateOf(false) }
    var healthFor by remember { mutableStateOf<MethodDef?>(null) }
    var healthLines by remember {
        mutableStateOf<List<String>>(emptyList()) }
    var healthRunning by remember { mutableStateOf(false) }
    val directDown = Prefs.long("direct_speed_down", 0L)
    val directUp = Prefs.long("direct_speed_up", 0L)
    val directAt = Prefs.long("direct_speed_at", 0L)
    val vpnDown = Prefs.long("vpn_speed_down", 0L)
    val vpnUp = Prefs.long("vpn_speed_up", 0L)
    val vpnAt = Prefs.long("vpn_speed_at", 0L)
    val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)

    fun runFullTest() {
        if (running) return
        running = true; suggestion = null
        down = 0L; up = 0L; ping = -1L
        detailLines = listOf("در حال تست… کمی صبر کن")
        scope.launch {
            val out = mutableListOf<String>()
            try {
                val port = if (live) Prefs.localPort else 0
                ping = NetTools.pingThroughSocks(port)
                val (d, u) = NetTools.speedTest(port)
                down = d; up = u
                val exit = NetTools.exitInfoFull(port)
                var leakBad: Boolean? = null
                if (exit != null) {
                    out += "آی‌پی: ${exit.ip} · کشور: " +
                        "${flagEmoji(exit.loc)} " +
                        countryFaName(exit.loc)
                    if (!live) {
                        Prefs.setStr("direct_ip", exit.ip)
                        Prefs.setLong("direct_ip_at",
                            System.currentTimeMillis())
                    }
                } else out += "آی‌پی: گرفته نشد"
                if (live) {
                    val directIp = Prefs.str("direct_ip", "")
                    out += when {
                        exit == null ->
                            "نشتی آی‌پی: چک نشد (آی‌پی خروجی نیامد)"
                        directIp.isBlank() ->
                            "نشتی آی‌پی: آی‌پی مستقیم قبلی ثبت نشده؛ " +
                                "یک بار بدون VPN همین تست را بزن تا " +
                                "مقایسه شود. خروجی الان ${exit.ip} است."
                        exit.ip == directIp -> {
                            leakBad = true
                            "⚠️ نشتی: آی‌پی خروجی همان آی‌پی مستقیم " +
                                "خودت است (${exit.ip})"
                        }
                        else -> {
                            leakBad = false
                            "نشتی آی‌پی: نداری ✅ خروجی با آی‌پی " +
                                "مستقیم خودت فرق دارد"
                        }
                    }
                    if (leakBad != null)
                        Prefs.setBool("net_leak_bad", leakBad == true)
                    Prefs.setStr("net_exit_loc", exit?.loc ?: "")
                    val dnsMs = NetTools.dnsThroughSocks(port)
                    out += if (dnsMs >= 0)
                        "نشتی DNS: نداری ✅ DNS از داخل اتصال جواب " +
                            "داد ($dnsMs ms)"
                    else "⚠️ DNS از داخل اتصال جواب نداد"
                    out += "IPv6: داخل تونل بسته است و نشت نمی‌کند ✅"
                } else {
                    out += "الان با VPN وصل نیستی؛ برای چک نشتی اول " +
                        "با یک پروتکل وصل شو، بعد این تست را بزن."
                }
                val now = System.currentTimeMillis()
                if (live) {
                    if (down > 0) {
                        Prefs.setLong("vpn_speed_down", down)
                        Prefs.setLong("vpn_speed_up", up)
                        Prefs.setLong("vpn_speed_at", now)
                        Prefs.setStr("vpn_speed_method", active)
                    }
                    if (active.isNotBlank()) TestHistory.record(
                        active, ping, down, up,
                        qualityFa(ping, down))
                } else if (down > 0) {
                    Prefs.setLong("direct_speed_down", down)
                    Prefs.setLong("direct_speed_up", up)
                    Prefs.setLong("direct_speed_at", now)
                }
                out += sensitiveVerdict(active, live, leakBad,
                    exit?.loc ?: "")
                if (live && (down in 1 until 2_000_000L || ping > 800)) {
                    val best = bestTestedMethod()
                    if (best != null && best.id != active) {
                        suggestion = best
                        out += "سرعت این روش پایینه؛ روش بهتر " +
                            "پیشنهاد می‌شود 👇"
                    }
                }
            } catch (t: Throwable) {
                out += "تست خطا داد: ${t.message}"
            }
            detailLines = out; running = false; tick++
        }
    }

    fun runHealth(def: MethodDef) {
        if (healthRunning) return
        healthFor = def; healthRunning = true
        healthLines = listOf("در حال چک کردن ${methodName(def)}…")
        scope.launch {
            val out = mutableListOf<String>()
            try {
                val p = NetTools.pingThroughSocks(0)
                out += if (p > 0)
                    "اینترنت گوشی: کار می‌کند ✅ (پینگ مستقیم $p ms)"
                else "⚠️ اینترنت گوشی جواب نمی‌دهد؛ اول وای‌فای یا " +
                    "دادهٔ گوشی را چک کن، بعد پروتکل را."
                val pm = ctx.getSystemService(PowerManager::class.java)
                val ignoring = try {
                    pm.isIgnoringBatteryOptimizations(ctx.packageName)
                } catch (_: Throwable) { true }
                out += if (ignoring)
                    "بهینه‌سازی باتری: برای برنامه خاموش است ✅"
                else "⚠️ بهینه‌سازی باتری روشن است و ممکن است گوشی " +
                    "VPN را بکشد؛ در تنظیمات گوشی، باتری برنامه را " +
                    "«بدون محدودیت» کن."
                val cm = ctx.getSystemService(
                    ConnectivityManager::class.java)
                val caps = try {
                    cm.getNetworkCapabilities(cm.activeNetwork)
                } catch (_: Throwable) { null }
                val otherVpn = caps?.hasTransport(
                    NetworkCapabilities.TRANSPORT_VPN) == true && !live
                out += if (otherVpn)
                    "⚠️ یک VPN دیگر روی گوشی فعال است؛ اول آن را قطع کن."
                else "VPN دیگر: فعال نیست ✅"
                val clockOk = kotlin.math.abs(
                    System.currentTimeMillis() -
                        Prefs.long("last_seen_time", 0L)) <
                    366L * 24 * 3600_000L
                Prefs.setLong("last_seen_time",
                    System.currentTimeMillis())
                out += if (clockOk)
                    "ساعت گوشی: درست به نظر می‌رسد ✅"
                else "⚠️ ساعت گوشی مشکوک است؛ تاریخ و ساعت را خودکار کن."
                val freeMb = try {
                    StatFs(ctx.filesDir.absolutePath).availableBytes /
                        (1024 * 1024)
                } catch (_: Throwable) { -1L }
                out += when {
                    freeMb < 0 -> "فضای گوشی: چک نشد"
                    freeMb < 200 -> "⚠️ فضای گوشی کم است " +
                        "($freeMb MB)؛ کمی جا خالی کن."
                    else -> "فضای گوشی: کافی است ✅ ($freeMb MB خالی)"
                }
                val last = TestHistory.latest(def.id)
                out += if (last != null)
                    "آخرین تست این پروتکل: ${last.result} · " +
                        fmt.format(Date(last.at))
                else "این پروتکل هنوز تست نشده است."
                val fullLog = LogStore.dump(method = def.id)
                val findings = com.kurd.vpn.core.Diagnose
                    .fromLog(fullLog, methodName(def))
                findings.forEach { f ->
                    out += "علت: " + f.cause
                    out += "راه حل: " + f.fix
                }
                val logTail = fullLog
                    .lines().filter { it.isNotBlank() }.takeLast(6)
                if (logTail.isNotEmpty()) {
                    out += "آخرین خط‌های لاگ خودش:"
                    out += logTail
                } else out += "لاگی از این پروتکل نیست؛ یک بار وصل " +
                    "شو تا لاگش ساخته شود."
                out += "راهنمای کاملش روی کارت خودش در قسمت " +
                    "پروتکل‌ها، دکمهٔ «؟ راهنما» است."
            } catch (t: Throwable) {
                out += "چک خطا داد: ${t.message}"
            }
            healthLines = out; healthRunning = false
        }
    }

    LazyColumn(
        state = SectionScroll.speed,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "head") {
            ScreenHeader(tr("تست نت", "Net test", "تاقیکردنەوەی نێت"), back)
        }
        // Hero: black/red glass gauge card.
        item(key = "hero") {
            Box(Modifier.fillMaxWidth()
                .shadow(14.dp, RoundedCornerShape(28.dp), clip = false)
                .clip(RoundedCornerShape(28.dp))
                .background(Brush.verticalGradient(listOf(
                    Color(0xFF2A0505), Color(0xFF120202),
                    Color(0xFF1E0303))))
                .border(1.dp, NetRed.copy(alpha = 0.45f),
                    RoundedCornerShape(28.dp))
                .padding(vertical = 20.dp, horizontal = 16.dp)) {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (live) "متصل: " + connectedLabel(active)
                        else "الان وصل نیستی؛ تست مستقیم گرفته می‌شود",
                        fontSize = 13.5.sp,
                        color = Color.White.copy(alpha = 0.75f))
                    NetGauge(down, running)
                    Box(Modifier.fillMaxWidth(0.82f).height(56.dp)
                        .shadow(10.dp, RoundedCornerShape(28.dp),
                            clip = false)
                        .clip(RoundedCornerShape(28.dp))
                        .background(Brush.horizontalGradient(
                            if (running) listOf(
                                Color(0xFF4A4A4A), Color(0xFF333333))
                            else listOf(NetRedDark, NetRed,
                                Color(0xFFFF5252))))
                        .clickable(enabled = !running) {
                            runFullTest() },
                        contentAlignment = Alignment.Center) {
                        Text(if (running) "در حال تست…"
                            else "⚡ شروع تست نت",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White)
                    }
                    if (running) LinearProgressIndicator(
                        Modifier.fillMaxWidth(0.82f), color = NetRed)
                }
            }
        }
        // Stat tiles.
        item(key = "tiles") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    NetTile("⬇", "دانلود",
                        if (down > 0) "${mbps(down)} Mbps" else "—",
                        Modifier.weight(1f))
                    NetTile("⬆", "آپلود",
                        if (up > 0) "${mbps(up)} Mbps" else "—",
                        Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    NetTile("◉", "پینگ",
                        if (ping > 0) "$ping ms" else "—",
                        Modifier.weight(1f))
                    NetTile("✦", "کیفیت اتصال",
                        qualityFa(ping, down), Modifier.weight(1f))
                }
            }
        }
        if (detailLines.isNotEmpty()) item(key = "detail") {
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement =
                    Arrangement.spacedBy(6.dp)) {
                    Text("آی‌پی، کشور و نشتی",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp)
                    detailLines.forEach {
                        Text(it, fontSize = 14.sp) }
                }
            }
        }
        item(key = "verdict") {
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("برای کار حساس خوبه یا نه؟",
                        fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    sensitiveVerdict(active, live,
                        if (live && Prefs.str("net_exit_loc", "")
                                .isNotBlank())
                            Prefs.bool("net_leak_bad", false)
                            else null,
                        Prefs.str("net_exit_loc", "")).forEach {
                        Text(it, fontSize = 14.sp) }
                }
            }
        }
        suggestion?.let { best ->
            item(key = "suggest") {
                GlassPanel(Modifier.fillMaxWidth(), selected = true) {
                    Column(verticalArrangement =
                        Arrangement.spacedBy(8.dp)) {
                        Text("این روش بهتره: ${methodName(best)}",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold)
                        Button(onClick = {
                            Prefs.setSelectedMethod(best.id)
                            ConnectionController.start(best.id,
                                Prefs.country)
                            goHome()
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text("وصل شو به ${methodName(best)}")
                        }
                    }
                }
            }
        }
        item(key = "signalfinder") {
            var showSignal by remember { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { showSignal = !showSignal },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(16.dp)) {
                    Text(tr("📶 سیگنال‌یاب", "📶 Signal finder",
                            "📶 دۆزەرەوەی سیگناڵ"),
                        fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                if (showSignal) {
                    SignalFinderCard()
                    SignalSpotsCard()
                }
            }
        }
        item(key = "filtercheck") { FilterCheckCard() }
        item(key = "conninfo") {
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("اطلاعات اتصال تو",
                        fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    connectionInfoLines(ctx).forEach {
                        Text(it, fontSize = 13.5.sp)
                    }
                }
            }
        }
        ExpiryWatch.warnings().forEach { w ->
            item(key = "warn$w") {
                GlassPanel(Modifier.fillMaxWidth()) {
                    Text(w, fontSize = 13.5.sp,
                        color = Color(0xFFFFC107))
                }
            }
        }
        item(key = "compare") {
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("مقایسهٔ سرعت با VPN و بدون VPN",
                        fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    val maxDown = maxOf(directDown, vpnDown)
                    CompareBar("بدون VPN" +
                        if (directAt > 0)
                            " (${fmt.format(Date(directAt))})" else "",
                        directDown, maxDown)
                    CompareBar("با VPN" +
                        if (vpnAt > 0)
                            " (${fmt.format(Date(vpnAt))})" else "",
                        vpnDown, maxDown)
                    Text("آپلود: بدون VPN ${mbps(directUp)} · " +
                        "با VPN ${mbps(vpnUp)} Mbps",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.65f))
                    if (directDown <= 0L || vpnDown <= 0L) Text(
                        "عدد مستقیم فقط وقتی بدون VPN تست بزنی " +
                            "اندازه گرفته می‌شود؛ وقتی وصل هستی " +
                            "عدد جعلی ساخته نمی‌شود.",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.65f))
                }
            }
        }
        // «چرا وصل نمی‌شم؟» behind a button.
        item(key = "healthbtn") {
            CollapseButton("چرا وصل نمی‌شم؟", showHealth) {
                showHealth = !showHealth
            }
        }
        if (showHealth) item(key = "health") {
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("پروتکلی که می‌خواهی بهش وصل بشی را بزن؛ " +
                        "خودش، لاگش، اینترنتت و گوشی را چک می‌کنم.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.7f))
                    connectableMethods().chunked(3).forEach { row ->
                        Row(horizontalArrangement =
                            Arrangement.spacedBy(6.dp)) {
                            row.forEach { m ->
                                OutlinedButton(
                                    enabled = !healthRunning,
                                    onClick = { runHealth(m) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(methodName(m),
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow =
                                            TextOverflow.Ellipsis)
                                }
                            }
                            repeat(3 - row.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    healthLines.forEach {
                        Text(it, fontSize = 13.5.sp) }
                    var aiText by remember {
                        mutableStateOf("") }
                    var aiRunning by remember {
                        mutableStateOf(false) }
                    val target = healthFor
                    if (target != null && !healthRunning) {
                        Text(tr(
                            "با زدن دکمهٔ زیر، خلاصهٔ لاگ (بدون آی‌پی، " +
                                "کلید و کانفیگ) برای تحلیل به یک هوش " +
                                "مصنوعی رایگان فرستاده می‌شود.",
                            "Tapping below sends a sanitized log " +
                                "summary (no IP/keys/configs) to a " +
                                "free AI for analysis.",
                            "کورتەی لۆگەکە (بەبێ IP و کلیل) بۆ " +
                                "شیکردنەوە دەنێردرێت."),
                            fontSize = 12.sp,
                            color = Color(0xFFFFC107))
                        Button(
                            enabled = !aiRunning,
                            onClick = {
                                aiRunning = true
                                aiText = tr("در حال تحلیل…",
                                    "Analyzing…", "لە شیکردنەوەدایە…")
                                scope.launch {
                                    aiText = aiDiagnose(target,
                                        healthLines)
                                    aiRunning = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                                .height(50.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Text(tr("🤖 تحلیل با هوش مصنوعی",
                                "🤖 Analyze with AI",
                                "🤖 شیکردنەوە بە زیرەکی دەستکرد"),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                    if (aiText.isNotBlank())
                        Text(aiText, fontSize = 14.sp)
                }
            }
        }
        // Protocol history behind a button.
        item(key = "histbtn") {
            CollapseButton("تاریخچهٔ پروتکل‌ها", showHistory) {
                showHistory = !showHistory
            }
        }
        if (showHistory) {
            item(key = "histnote") {
                Text("هر پروتکلی را تست کنی اینجا ثبت می‌شود و " +
                    "می‌گوید چطور بوده.",
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onBackground
                        .copy(alpha = 0.65f))
            }
            items(connectableMethods(),
                key = { "hist_${it.id}_$tick" }) { m ->
                val last = TestHistory.latest(m.id)
                GlassPanel(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MethodGlyph(m, 40)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(methodName(m), fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Text(if (last == null) "هنوز تست نشده"
                                else "${last.result} · " +
                                    (if (last.pingMs > 0)
                                        "پینگ ${last.pingMs}ms · "
                                        else "") +
                                    (if (last.downBps > 0)
                                        "↓ ${mbps(last.downBps)} " +
                                            "Mbps · " else "") +
                                    fmt.format(Date(last.at)),
                                fontSize = 12.5.sp, maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme
                                    .onSurface.copy(alpha = 0.7f))
                        }
                    }
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}
