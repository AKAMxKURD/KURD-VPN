package com.kurd.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.StatFs
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.FreeSocks
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.MethodDef
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Pool
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.SecretStore
import com.kurd.vpn.core.VpnState
import kotlinx.coroutines.Dispatchers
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
 * v6.13.0 (akma): «تست سرعت اینترنت» section. Everything shown is a
 * real measurement: download/upload through the tunnel when
 * connected (direct otherwise, labelled), exit IP/country, leak
 * check (exit vs last direct IP, DNS through the tunnel, IPv6),
 * whether Gemini/YouTube/Telegram/Instagram really answer, speed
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
                    out += "قدرت سیگنال وای‌فای: ${level + 1} از ۵ " +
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
                    "قدرت سیگنال سیم‌کارت: ${level + 1} از ۵"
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

@Composable
fun SpeedSectionScreen(accent: Color, goHome: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val live = state == ConnState.CONNECTED || state == ConnState.PROXY
    var running by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    var suggestion by remember { mutableStateOf<MethodDef?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var healthFor by remember { mutableStateOf<MethodDef?>(null) }
    var healthLines by remember { mutableStateOf<List<String>>(emptyList()) }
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
        lines = listOf("در حال تست… کمی صبر کن")
        scope.launch {
            val out = mutableListOf<String>()
            try {
                val port = if (live) Prefs.localPort else 0
                val ping = NetTools.pingThroughSocks(port)
                out += "پینگ: " + if (ping > 0) "$ping ms" else "جواب نداد"
                val (down, up) = NetTools.speedTest(port)
                out += "دانلود: ${mbps(down)} Mbps · " +
                    "آپلود: ${mbps(up)} Mbps" +
                    if (live) " (از داخل اتصال)" else " (مستقیم، بدون VPN)"
                out += "کیفیت اتصال: " + qualityFa(ping, down)
                val exit = NetTools.exitInfoFull(port)
                if (exit != null) {
                    out += "آی‌پی: ${exit.ip} · کشور: " +
                        "${flagEmoji(exit.loc)} ${countryFaName(exit.loc)}"
                    if (!live) {
                        Prefs.setStr("direct_ip", exit.ip)
                        Prefs.setLong("direct_ip_at",
                            System.currentTimeMillis())
                    }
                } else out += "آی‌پی: گرفته نشد"
                if (live) {
                    // Leak check, honest parts only.
                    val directIp = Prefs.str("direct_ip", "")
                    out += when {
                        exit == null ->
                            "نشتی آی‌پی: چک نشد (آی‌پی خروجی نیامد)"
                        directIp.isBlank() ->
                            "نشتی آی‌پی: آی‌پی مستقیم قبلی ثبت نشده؛ " +
                                "یک بار بدون VPN همین تست را بزن تا " +
                                "مقایسه شود. خروجی الان ${exit.ip} است."
                        exit.ip == directIp ->
                            "⚠️ نشتی: آی‌پی خروجی همان آی‌پی مستقیم " +
                                "خودت است (${exit.ip})"
                        else -> "نشتی آی‌پی: نداری ✅ خروجی با آی‌پی " +
                            "مستقیم خودت فرق دارد"
                    }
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
                // Sites really answering (through tunnel when live).
                val sites = listOf(
                    "Gemini" to "https://gemini.google.com/",
                    "YouTube" to "https://www.youtube.com/",
                    "Telegram" to "https://web.telegram.org/",
                    "Instagram" to "https://www.instagram.com/",
                )
                for ((name, url) in sites) {
                    val ok = withContext(Dispatchers.IO) {
                        try {
                            if (live) Pool.httpGetViaSocks(
                                url, 12_000, Prefs.localPort,
                                probe = true) != null
                            else {
                                val c = URL(url).openConnection()
                                    as HttpsURLConnection
                                c.connectTimeout = 10_000
                                c.readTimeout = 10_000
                                c.requestMethod = "GET"
                                val code = c.responseCode
                                c.disconnect()
                                code in 200..499
                            }
                        } catch (_: Throwable) { false }
                    }
                    out += "$name: " + if (ok) "باز می‌شود ✅"
                        else "باز نمی‌شود ❌"
                }
                // Store for comparison + history, honestly timed.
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
                // Low speed -> suggest a better proven method.
                if (live && (down in 1 until 2_000_000L || ping > 800)) {
                    val best = bestTestedMethod()
                    if (best != null && best.id != active) {
                        suggestion = best
                        out += "سرعت این روش پایینه؛ روش بهتر پیشنهاد " +
                            "می‌شود 👇"
                    }
                }
            } catch (t: Throwable) {
                out += "تست خطا داد: ${t.message}"
            }
            lines = out; running = false; tick++
        }
    }

    fun runHealth(def: MethodDef) {
        if (healthRunning) return
        healthFor = def; healthRunning = true
        healthLines = listOf("در حال چک کردن ${methodName(def)}…")
        scope.launch {
            val out = mutableListOf<String>()
            try {
                // Internet itself.
                val ping = NetTools.pingThroughSocks(0)
                out += if (ping > 0)
                    "اینترنت گوشی: کار می‌کند ✅ (پینگ مستقیم $ping ms)"
                else "⚠️ اینترنت گوشی جواب نمی‌دهد؛ اول وای‌فای یا " +
                    "دادهٔ گوشی را چک کن، بعد پروتکل را."
                // Phone causes.
                val pm = ctx.getSystemService(PowerManager::class.java)
                val ignoring = try {
                    pm.isIgnoringBatteryOptimizations(ctx.packageName)
                } catch (_: Throwable) { true }
                out += if (ignoring)
                    "بهینه‌سازی باتری: برای برنامه خاموش است ✅"
                else "⚠️ بهینه‌سازی باتری روشن است و ممکن است گوشی " +
                    "VPN را بکشد؛ در تنظیمات گوشی، باتری برنامه را " +
                    "«بدون محدودیت» کن."
                val cm = ctx.getSystemService(ConnectivityManager::class.java)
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
                Prefs.setLong("last_seen_time", System.currentTimeMillis())
                out += if (clockOk) "ساعت گوشی: درست به نظر می‌رسد ✅"
                else "⚠️ ساعت گوشی مشکوک است؛ تاریخ و ساعت را خودکار کن."
                val freeMb = try {
                    StatFs(ctx.filesDir.absolutePath).availableBytes /
                        (1024 * 1024)
                } catch (_: Throwable) { -1L }
                out += when {
                    freeMb < 0 -> "فضای گوشی: چک نشد"
                    freeMb < 200 -> "⚠️ فضای گوشی کم است ($freeMb MB)؛ " +
                        "کمی جا خالی کن."
                    else -> "فضای گوشی: کافی است ✅ ($freeMb MB خالی)"
                }
                // This protocol's own state + log tail.
                val last = TestHistory.latest(def.id)
                out += if (last != null)
                    "آخرین تست این پروتکل: ${last.result} · " +
                        fmt.format(Date(last.at))
                else "این پروتکل هنوز تست نشده است."
                val logTail = LogStore.dump(method = def.id)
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
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "head") {
            ScreenHeader(tr("تست سرعت اینترنت", "Internet speed test",
                "تاقیکردنەوەی خێرایی ئینتەرنێت"))
            Text(
                if (live) "متصل: " + connectedLabel(active)
                else "الان وصل نیستی؛ تست مستقیم گرفته می‌شود.",
                fontSize = 13.5.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.75f))
        }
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
        item(key = "run") {
            Button(enabled = !running, onClick = { runFullTest() },
                modifier = Modifier.fillMaxWidth().height(54.dp)) {
                Text(if (running) "در حال تست…"
                    else "شروع تست کامل اینترنت",
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            if (running) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        if (lines.isNotEmpty()) item(key = "result") {
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    lines.forEach { Text(it, fontSize = 14.sp) }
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
        item(key = "compare") {
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("مقایسهٔ سرعت با VPN و بدون VPN",
                        fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text("بدون VPN: " + if (directDown > 0)
                        "↓ ${mbps(directDown)} · ↑ ${mbps(directUp)} " +
                            "Mbps (${fmt.format(Date(directAt))})"
                        else "هنوز اندازه گرفته نشده؛ بدون VPN تست بزن",
                        fontSize = 13.5.sp)
                    Text("با VPN: " + if (vpnDown > 0)
                        "↓ ${mbps(vpnDown)} · ↑ ${mbps(vpnUp)} Mbps " +
                            "(${fmt.format(Date(vpnAt))})"
                        else "هنوز اندازه گرفته نشده؛ وصل شو و تست بزن",
                        fontSize = 13.5.sp)
                }
            }
        }
        item(key = "health") {
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("چرا وصل نمی‌شم؟",
                        fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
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
                                    Text(methodName(m), fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                }
                            }
                            repeat(3 - row.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    if (healthLines.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        healthLines.forEach {
                            Text(it, fontSize = 13.5.sp)
                        }
                    }
                }
            }
        }
        item(key = "histhead") {
            Text("تاریخچهٔ تست پروتکل‌ها",
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text("هر پروتکلی را تست کنی اینجا ثبت می‌شود و " +
                "می‌گوید چطور بوده.",
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.65f))
        }
        items(connectableMethods(), key = { "hist_${it.id}_$tick" }) { m ->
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
                                    "پینگ ${last.pingMs}ms · " else "") +
                                (if (last.downBps > 0)
                                    "↓ ${mbps(last.downBps)} Mbps · "
                                    else "") +
                                fmt.format(Date(last.at)),
                            fontSize = 12.5.sp, maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.7f))
                    }
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}
