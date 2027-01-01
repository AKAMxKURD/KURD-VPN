package com.kurd.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.content.Intent
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.Diagnose
import com.kurd.vpn.core.FreeSocks
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.MethodDef
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.Aether
import com.kurd.vpn.core.MtuFinder
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.NetworkProfiler
import com.kurd.vpn.core.Pool
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.SecretStore
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.ui.L
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Calendar
import java.util.Locale

object TestHistory {
    data class Entry(
        val methodId: String,
        val at: Long,
        val pingMs: Long,
        val downBps: Long,
        val upBps: Long,
        val result: String,
    )

    fun record(methodId: String, pingMs: Long, downBps: Long, upBps: Long, result: String) {
        try {
            val arr = JSONArray(Prefs.str("test_history", "[]"))
            arr.put(
                JSONObject()
                    .put("m", methodId)
                    .put("at", System.currentTimeMillis())
                    .put("ping", pingMs)
                    .put("down", downBps)
                    .put("up", upBps)
                    .put("r", result.take(120))
            )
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
            Entry(o.optString("m"), o.optLong("at"), o.optLong("ping"), o.optLong("down"), o.optLong("up"), o.optString("r"))
        }.reversed()
    } catch (_: Throwable) { emptyList() }

    fun latest(methodId: String): Entry? = all().firstOrNull { it.methodId == methodId }
}

object ExpiryWatch {
    fun warnings(): List<String> {
        val out = mutableListOf<String>()
        val fsDays = FreeSocks.daysLeft()
        if (FreeSocks.hasConfig() && fsDays in 0..7) {
            out += "FreeSocks: کلید حدود $fsDays روز دیگر منقضی می‌شود (در صورت عدم استفاده). از صفحه FreeSocks تازه‌کردن را بزن."
        }
        if (SecretStore.get("config_geph").isNotBlank()) {
            val at = Prefs.long("geph_key_saved_at", 0L)
            if (at > 0L) {
                val days = (System.currentTimeMillis() - at) / (24 * 3600_000L)
                if (days >= 25) out += "گف: $days روز از ذخیره کلید می‌گذرد. تاریخ انقضای ثابت ندارد و حجم ماهانه تازه می‌شود."
            }
        }
        return out
    }

    fun checkAndNotify(ctx: Context) {
        try {
            val warns = warnings()
            if (warns.isEmpty()) return
            val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
            if (Prefs.str("expiry_notified_day", "") == today) return
            Prefs.setStr("expiry_notified_day", today)
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("expiry", "هشدار تمام‌شدن کلید", NotificationManager.IMPORTANCE_LOW))
            val n = Notification.Builder(ctx, "expiry")
                .setContentTitle("KURD VPN")
                .setContentText(warns.first())
                .setStyle(Notification.BigTextStyle().bigText(warns.joinToString("\n")))
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build()
            nm.notify(7004, n)
        } catch (_: Throwable) { }
    }
}

fun connectionInfoLines(ctx: Context): List<String> {
    val out = mutableListOf<String>()
    try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val vpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        out += "نوع اینترنت: " + when {
            wifi -> "وای‌فای"
            cell -> "داده گوشی (سیم‌کارت)"
            vpn -> "VPN فعال (شبکه زیرین نامشخص)"
            else -> "نامشخص"
        }
        if (wifi) {
            try {
                val wm = ctx.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                @Suppress("DEPRECATION")
                val info = wm.connectionInfo
                val ssid = info?.ssid?.trim('"') ?: ""
                out += if (ssid.isNotBlank() && ssid != "<unknown ssid>") "وای‌فای: $ssid" else "وای‌فای: نیاز به مجوز موقعیت برای نام شبکه"
                val rssi = info?.rssi ?: -127
                if (rssi > -127) {
                    val level = android.net.wifi.WifiManager.calculateSignalLevel(rssi, 5)
                    out += "سیگنال وای‌فای: ${level + 1}/5 ($rssi dBm)"
                }
            } catch (_: Throwable) { out += "سیگنال وای‌فای: خوانده نشد" }
        }
        if (cell || !wifi) {
            try {
                val tm = ctx.getSystemService(android.telephony.TelephonyManager::class.java)
                val op = tm.networkOperatorName ?: ""
                val gen = try {
                    when (tm.dataNetworkType) {
                        android.telephony.TelephonyManager.NETWORK_TYPE_LTE -> "4G"
                        android.telephony.TelephonyManager.NETWORK_TYPE_NR -> "5G"
                        android.telephony.TelephonyManager.NETWORK_TYPE_HSPAP,
                        android.telephony.TelephonyManager.NETWORK_TYPE_HSPA,
                        android.telephony.TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
                        else -> ""
                    }
                } catch (_: SecurityException) { "" }
                if (gen.isNotBlank()) out += "نسل شبکه: $gen"
                val level = try { tm.signalStrength?.level ?: -1 } catch (_: SecurityException) { -1 }
                out += if (level >= 0) "سیگنال سیم‌کارت: ${level + 1}/5" else "سیگنال سیم‌کارت: نیاز به مجوز تلفن"
            } catch (_: Throwable) { }
        }
    } catch (_: Throwable) { out += "اطلاعات اتصال خوانده نشد" }
    return out
}

private fun mbps(bps: Long): String = if (bps <= 0L) "—" else String.format(Locale.US, "%.1f", bps / 1e6)

private fun qualityTextOf(pingMs: Long, downBps: Long): String = when {
    downBps <= 0L && pingMs <= 0L -> "نامشخص"
    downBps >= 20_000_000L && pingMs in 1..200 -> "عالی"
    downBps >= 5_000_000L && pingMs in 1..500 -> "خوب"
    downBps >= 1_000_000L -> "متوسط"
    downBps > 0L -> "ضعیف"
    pingMs in 1..200 -> "پینگ خوب"
    pingMs in 201..600 -> "پینگ متوسط"
    else -> "پینگ بالا"
}

private fun speedQualityColor(speedMbps: Double): Color = when {
    speedMbps < 0.0 -> KurdColors.TextDim
    speedMbps >= 15.0 -> KurdColors.Green
    speedMbps >= 6.0 -> Color(0xFF4ADE80)
    speedMbps >= 2.0 -> KurdColors.Amber
    else -> KurdColors.RedBright
}

private fun speedQualityLabel(speedMbps: Double): String = when {
    speedMbps < 0.0 -> "—"
    speedMbps >= 15.0 -> tr("عالی", "Great", "زۆر باش")
    speedMbps >= 6.0 -> tr("خوب", "Good", "باش")
    speedMbps >= 2.0 -> tr("متوسط", "Fair", "مامناوەند")
    else -> tr("ضعیف", "Weak", "لاواز")
}

enum class TestPhase { IDLE, PING, DOWNLOAD, UPLOAD, LEAK, DONE }

object NetTest {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val runningS = mutableStateOf(false)
    val downS = mutableStateOf(0L)
    val upS = mutableStateOf(0L)
    val pingS = mutableStateOf(-1L)
    val detailLinesS = mutableStateOf<List<String>>(emptyList())
    val suggestionS = mutableStateOf<MethodDef?>(null)
    val tickS = mutableIntStateOf(0)
    val liveDownS = mutableStateOf(0L)
    val liveUpS = mutableStateOf(0L)
    val phaseS = mutableStateOf(TestPhase.IDLE)
    val jitterS = mutableStateOf(-1L)
}

/**
 * «شکار آی‌پی بدون فیلتر» (own code, no Shizuku/root): keeps probing
 * Telegram / YouTube / Instagram over IPv4 and IPv6 with a real TLS
 * handshake (SNI included, so an SNI-blocked path fails honestly).
 * When all three answer on one family it notifies with sound and
 * vibration. It cannot toggle airplane mode itself; the card guides
 * the user to do it by hand and the loop retests automatically as
 * soon as the network comes back with (hopefully) a fresh IP.
 */
/** Coarse network identity for direct-IP freshness: transport
 *  type only (no permission, no SSID). */
fun directNetKey(ctx: Context): String = try {
    val cm = ctx.getSystemService(ConnectivityManager::class.java)
    val net = cm?.activeNetwork
    val caps = if (net != null) cm.getNetworkCapabilities(net) else null
    when {
        caps == null -> "none"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth"
        else -> "other"
    }
} catch (_: Throwable) { "unknown" }

object IpHunt {
    data class SiteResult(
        val name: String,
        val v4: Long,   // ms, -1 = failed, -2 = no IPv4 address
        val v6: Long,   // ms, -1 = failed, -2 = no IPv6 address
    )

    val runningS = mutableStateOf(false)
    val resultsS = mutableStateOf<List<SiteResult>>(emptyList())
    val attemptS = mutableIntStateOf(0)
    val foundS = mutableStateOf("")
    val noteS = mutableStateOf("")

    private val sites = listOf(
        "تلگرام" to "telegram.org",
        "یوتیوب" to "www.youtube.com",
        "اینستاگرام" to "www.instagram.com",
    )

    private fun probeFamily(host: String, v6: Boolean): Long {
        val t0 = System.currentTimeMillis()
        return try {
            val addrs = InetAddress.getAllByName(host).filter {
                if (v6) it is Inet6Address else it is Inet4Address
            }
            if (addrs.isEmpty()) return -2L
            var lastErr: Throwable? = null
            for (addr in addrs.take(3)) {
                try {
                    Socket().use { raw ->
                        raw.connect(InetSocketAddress(addr, 443), 4_000)
                        raw.soTimeout = 4_000
                        val ssl = (SSLSocketFactory.getDefault()
                            as SSLSocketFactory)
                            .createSocket(raw, host, 443, true)
                            as SSLSocket
                        ssl.use { s ->
                            s.soTimeout = 4_000
                            val params = s.sslParameters
                            params.serverNames = listOf(SNIHostName(host))
                            s.sslParameters = params
                            s.startHandshake()
                        }
                    }
                    return (System.currentTimeMillis() - t0)
                        .coerceAtLeast(1L)
                } catch (t: Throwable) { lastErr = t }
            }
            if (lastErr != null) -1L else -1L
        } catch (_: Throwable) { -1L }
    }

    private suspend fun probeAll(): List<SiteResult> =
        withContext(Dispatchers.IO) {
            sites.map { (name, host) ->
                SiteResult(name, probeFamily(host, false),
                    probeFamily(host, true))
            }
        }

    private fun networkUp(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val net = cm?.activeNetwork
        val caps = if (net != null) cm.getNetworkCapabilities(net)
            else null
        caps != null && (caps.hasTransport(
            NetworkCapabilities.TRANSPORT_CELLULAR) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    } catch (_: Throwable) { false }

    private fun alertFound(ctx: Context, family: String) {
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val sound = RingtoneManager.getDefaultUri(
                RingtoneManager.TYPE_NOTIFICATION)
            val ch = NotificationChannel("ip_hunt",
                "شکار آی‌پی بدون فیلتر",
                NotificationManager.IMPORTANCE_HIGH)
            ch.setSound(sound, null)
            ch.enableVibration(true)
            ch.vibrationPattern = longArrayOf(0, 250, 120, 250)
            nm.createNotificationChannel(ch)
            val n = Notification.Builder(ctx, "ip_hunt")
                .setContentTitle("KURD VPN")
                .setContentText("آی‌پی بدون فیلتر پیدا شد ($family): " +
                    "تلگرام، یوتیوب و اینستاگرام پاسخ دادند.")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setSound(sound)
                .setVibrate(longArrayOf(0, 250, 120, 250))
                .setAutoCancel(true)
                .build()
            nm.notify(7006, n)
        } catch (_: Throwable) { }
        if (Prefs.bool("vibrate_on_toggle", true)) {
            try {
                val vibrator: Vibrator? =
                    if (Build.VERSION.SDK_INT >= 31) {
                        ctx.getSystemService(VibratorManager::class.java)
                            ?.defaultVibrator
                    } else {
                        @Suppress("DEPRECATION")
                        ctx.getSystemService(Vibrator::class.java)
                    }
                vibrator?.vibrate(VibrationEffect.createWaveform(
                    longArrayOf(0, 250, 120, 250), -1))
            } catch (_: Throwable) { }
        }
    }

    private var job: kotlinx.coroutines.Job? = null

    fun start(ctx: Context) {
        if (runningS.value) return
        runningS.value = true
        foundS.value = ""
        attemptS.intValue = 0
        noteS.value = ""
        val appCtx = ctx.applicationContext
        job = NetTest.scope.launch {
            var wasDown = false
            try {
                while (runningS.value) {
                    if (!networkUp(appCtx)) {
                        wasDown = true
                        noteS.value = "شبکه قطع است؛ " +
                            "به محض برگشتن، خودکار دوباره تست می‌شود."
                        delay(1_500)
                        continue
                    }
                    if (wasDown) {
                        wasDown = false
                        noteS.value = "شبکه برگشت؛ " +
                            "با آی‌پی تازه دوباره تست شد."
                    }
                    attemptS.intValue += 1
                    val res = probeAll()
                    resultsS.value = res
                    val v4Ok = res.all { it.v4 > 0L }
                    val v6Ok = res.all { it.v6 > 0L }
                    if (v4Ok || v6Ok) {
                        val family = if (v4Ok) "IPv4" else "IPv6"
                        foundS.value = family
                        noteS.value = "پیدا شد؛ همین آی‌پی را نگه دار " +
                            "و حالت پرواز را دیگر نزن."
                        alertFound(appCtx, family)
                        break
                    }
                    // Wait, but retest at once if the network drops
                    // and returns (manual airplane toggle = new IP).
                    var waited = 0L
                    while (runningS.value && waited < 8_000L) {
                        delay(500); waited += 500
                        if (!networkUp(appCtx)) { wasDown = true; break }
                    }
                }
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                noteS.value = "خطا: ${t.message ?: t.javaClass.simpleName}"
            }
            runningS.value = false
        }
    }

    fun stop() {
        runningS.value = false
        job?.cancel()
        job = null
        noteS.value = "شکار آی‌پی متوقف شد."
    }
}

fun sensitiveVerdict(methodId: String, live: Boolean, leakBad: Boolean?, exitLoc: String): List<String> {
    if (!live) return listOf("1. الان وصل نیستی؛ اول با یک پروتکل وصل شو.")
    val name = connectedLabel(methodId)
    if (leakBad == true) {
        return listOf("1. برای کار حساس مناسب نیست؛ نشتی IP وجود دارد.", "2. با $name کار بانکی انجام نده و پروتکل را عوض کن.")
    }
    val unknownOwner = methodId in listOf(
        "free", "v2kurd", "wayout", "quick", "scout", "smart",
        "mae", "game", "ai", "opera", "veepn",
        "dns_changer", "iran_config", "clean_ip",
    )
    val country = if (exitLoc.isNotBlank()) countryFaName(exitLoc) else "نامشخص"
    val leak = if (leakBad == false) "بدون نشتی" else "نشتی بررسی نشده"
    return if (unknownOwner) {
        listOf(
            "1. برای کار حساس پیشنهاد نمی‌شود ($name · $country · $leak).",
            "2. برای وبگردی و دانلود مناسب است.",
            "3. برای بانک و حساب مهم از Geph، Lantern یا Tor استفاده کن؛ هشدار: هیچ فیلترشکنی حکم قطعی «امن برای بانک» نمی‌گیرد و اینترنت مستقیم خودت امن‌تر است.",
        )
    } else {
        listOf("1. برای کار حساس مناسب است ($name · $country · $leak).", "2. هشدار: این حکم قطعی نیست؛ برای بانک اینترنت مستقیم خودت امن‌تر است و رمز عبور را در اختیار کسی نگذار.")
    }
}

// ===========================================================================
// 1. «تست نت» Screen (exact match to Screenshot 2 — ZERO Filter Check)
// ===========================================================================

@Composable
fun SpeedSectionScreen(
    accent: Color,
    goHome: () -> Unit,
    back: () -> Unit = goHome,
    openSub: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = NetTest.scope
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val exitIp by VpnState.exitIp.collectAsState()
    val exitCountry by VpnState.exitCountry.collectAsState()
    val since by VpnState.connectedSince.collectAsState()
    val live = state == ConnState.CONNECTED || state == ConnState.PROXY
    var running by NetTest.runningS
    var down by NetTest.downS
    var up by NetTest.upS
    var ping by NetTest.pingS
    var detailLines by NetTest.detailLinesS
    var tick by NetTest.tickS
    var liveDown by NetTest.liveDownS
    var liveUp by NetTest.liveUpS
    var phase by NetTest.phaseS
    var jitter by NetTest.jitterS

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(live, since) {
        while (live && since > 0L) {
            nowMs = System.currentTimeMillis()
            delay(1000)
        }
    }

    // IPv6 shown here in تست نت (not Settings): tunnel exit via
    // SOCKS when connected, direct network IPv6 when not. The
    // label always says which path answered, nothing is guessed.
    var ipv6Shown by remember { mutableStateOf("…") }
    LaunchedEffect(live, tick) {
        ipv6Shown = try {
            withContext(Dispatchers.IO) {
                val port = if (live) Prefs.localPort else 0
                val v6 = Pool.httpGetViaSocks(
                    "https://api6.ipify.org", 6_000, port,
                    probe = true)?.trim().orEmpty()
                when {
                    v6.contains(":") && live -> "$v6 (تونل)"
                    v6.contains(":") -> "$v6 (مستقیم)"
                    live -> "ندارد (تونل IPv6 نداد)"
                    else -> "ندارد (شبکه IPv6 نداد)"
                }
            }
        } catch (_: Throwable) { "بررسی نشد" }
    }

    // Comparison is per network (wifi/cell): a direct result from
    // another network is never compared against this one.
    val netKey = remember(tick) { Aether.networkKey(ctx) }
    val directDown = Prefs.long("direct_speed_down_$netKey", 0L)
    val directAt = Prefs.long("direct_speed_at_$netKey", 0L)
    val vpnDown = Prefs.long("vpn_speed_down_$netKey", 0L)
    val vpnAt = Prefs.long("vpn_speed_at_$netKey", 0L)
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }

    fun runFullTest() {
        if (running) return
        running = true
        com.kurd.vpn.core.TaskFg.acquire(ctx,
            "تست نت در پس‌زمینه ادامه دارد")
        phase = TestPhase.PING
        down = 0L
        up = 0L
        liveDown = 0L
        liveUp = 0L
        ping = -1L
        jitter = -1L
        detailLines = listOf("در حال اندازه‌گیری واقعی سرعت و نشتی...")
        scope.launch {
            val out = mutableListOf<String>()
            try {
                val port = if (live) Prefs.localPort else 0
                // Jitter from real repeated ping samples (median ping).
                val samples = mutableListOf<Long>()
                repeat(3) {
                    val ms = NetTools.pingThroughSocks(port)
                    if (ms > 0L) samples += ms
                }
                if (samples.isNotEmpty()) {
                    ping = samples.sorted()[samples.size / 2]
                    jitter = if (samples.size > 1)
                        samples.zipWithNext { a, b -> kotlin.math.abs(b - a) }
                            .average().toLong() else -1L
                } else ping = -1L
                phase = TestPhase.DOWNLOAD
                val (d, u) = NetTools.speedTest(port) { ld, lu ->
                    // Live callbacks arrive on IO; gauge state only
                    // changes on Main. First upload sample resets
                    // liveDown so the needle follows the upload.
                    scope.launch {
                        if (lu > 0L) {
                            if (phase != TestPhase.UPLOAD) {
                                phase = TestPhase.UPLOAD
                                liveDown = 0L
                            }
                            liveUp = lu; up = lu
                        } else if (ld > 0L) {
                            phase = TestPhase.DOWNLOAD
                            liveDown = ld; down = ld
                        }
                    }
                }
                phase = TestPhase.LEAK
                down = d
                up = u
                liveDown = 0L
                liveUp = 0L
                val exit = NetTools.exitInfoFull(port)
                var leakBad: Boolean? = null
                if (exit != null) {
                    out += "IP خروجی: ${exit.ip} (${countryFaName(exit.loc)})"
                    if (!live) {
                        Prefs.setStr("direct_ip", exit.ip)
                        Prefs.setLong("direct_ip_at", System.currentTimeMillis())
                        Prefs.setStr("direct_ip_net", directNetKey(ctx))
                    }
                } else {
                    out += "IP خروجی: دریافت نشد"
                }
                if (live) {
                    val directFresh = System.currentTimeMillis() -
                        Prefs.long("direct_ip_at", 0L) < 30 * 60_000L &&
                        Prefs.str("direct_ip_net", "") == directNetKey(ctx)
                    val directIp = if (directFresh)
                        Prefs.str("direct_ip", "") else ""
                    out += when {
                        exit == null -> "نشتی IP: بررسی نشد"
                        directIp.isBlank() -> "نشتی IP: آی‌پی مستقیم تازه‌ای از همین شبکه نیست؛ یک بار بدون VPN تست بزن تا مقایسه شود"
                        exit.ip == directIp -> { leakBad = true; "نشتی IP: وجود دارد (${exit.ip})" }
                        else -> { leakBad = false; "نشتی IP: ندارد" }
                    }
                    if (leakBad != null) Prefs.setBool("net_leak_bad", leakBad == true)
                    Prefs.setStr("net_exit_loc", exit?.loc ?: "")
                    val dnsMs = NetTools.dnsThroughSocks(port)
                    out += if (dnsMs >= 0) "DNS از داخل تونل جواب داد ($dnsMs ms)؛ این به‌تنهایی نبودِ نشتی DNS را ثابت نمی‌کند" else "DNS از داخل تونل پاسخی نداد"
                    val v6 = try {
                        withContext(Dispatchers.IO) {
                            Pool.httpGetViaSocks(
                                "https://api6.ipify.org", 6_000, port,
                                probe = true)?.trim().orEmpty()
                        }
                    } catch (_: Throwable) { "" }
                    // v6.13.58 (akma): "unknown" IPv6 read as a leak.
                    // No external IPv6 answer = nothing leaked, safe.
                    // Each line is auto-numbered once in the UI.
                    // Honest: this probe goes through the tunnel
                    // SOCKS, so it only proves the tunnel's IPv6
                    // exit. It does not by itself prove no leak;
                    // the guard claim rests on the ::/0 TUN route.
                    if (v6.contains(":")) {
                        out += "IPv6 خروجی تونل: $v6"
                        out += "این فقط خروجی تونل را نشان می‌دهد؛ " +
                            "مهار نشتی با مسیر ::/0 داخل تونل است."
                    } else {
                        out += "IPv6 خروجی تونل: ندارد؛ این پروتکل " +
                            "IPv6 بیرونی نداد و IPv6 برنامه‌ها داخل " +
                            "تونل مهار می‌شود."
                    }
                } else {
                    out += "بررسی نشتی فقط هنگام اتصال VPN انجام می‌شود."
                }
                val now = System.currentTimeMillis()
                if (live) {
                    if (down > 0) {
                        Prefs.setLong("vpn_speed_down_$netKey", down)
                        Prefs.setLong("vpn_speed_up_$netKey", up)
                        Prefs.setLong("vpn_speed_at_$netKey", now)
                        Prefs.setStr("vpn_speed_method", active)
                    }
                    if (active.isNotBlank()) TestHistory.record(active, ping, down, up, qualityTextOf(ping, down))
                } else if (down > 0) {
                    Prefs.setLong("direct_speed_down_$netKey", down)
                    Prefs.setLong("direct_speed_up_$netKey", up)
                    Prefs.setLong("direct_speed_at_$netKey", now)
                }
            } catch (t: Throwable) {
                out += "خطا در تست: ${t.message ?: t.javaClass.simpleName}"
            }
            detailLines = out
            phase = TestPhase.DONE
            running = false
                com.kurd.vpn.core.TaskFg.release()
            tick++
        }
    }

    val durSec = if (live && since > 0L) ((nowMs - since) / 1000L).coerceAtLeast(0L) else -1L
    val durStr = if (durSec >= 0L) String.format(Locale.US, "%02d:%02d:%02d", durSec / 3600L, (durSec % 3600L) / 60L, durSec % 60L) else "—"
    val downMbps = if (down > 0L) down / 1e6 else 0.0
    val liveMbps = when {
        running && phase == TestPhase.UPLOAD -> liveUp / 1e6
        running && phase == TestPhase.DOWNLOAD -> liveDown / 1e6
        running -> 0.0
        else -> downMbps
    }
    val gaugeMax = maxOf(50.0, liveMbps * 1.15, downMbps * 1.15)
    val maxCompare = maxOf(directDown, vpnDown)

    LazyColumn(
        state = SectionScroll.speed,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        item(key = "head") {
            KurdPageHeader(
                title = tr("تست نت", "Net test", "تاقیکردنەوەی نێت"),
                accent = accent,
                onBack = back,
                showBack = false,
            )
        }

        item(key = "helpchip") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHelpChipCombined(listOf("speed", "mtu"))
            }
        }

        // Hero speed gauge card (Screenshot 2)
        item(key = "hero") {
            GlassCard(Modifier.fillMaxWidth(), horizontalPaddingDp = 12.dp, verticalPaddingDp = 14.dp) {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    KurdSpeedGauge(
                        mbps = if (running) liveMbps else if (down > 0L) downMbps else if (up > 0L) up / 1e6 else -1.0,
                        maxMbps = gaugeMax,
                        running = running,
                        accent = accent,
                        subtitle = when {
                            running && phase == TestPhase.UPLOAD -> tr("آپلود...", "Upload...", "بارکردن...")
                            running && phase == TestPhase.PING -> tr("پینگ...", "Ping...", "پینگ...")
                            running && phase == TestPhase.LEAK -> tr("بررسی نشتی...", "Leak check...", "پشکنینی دزەکردن...")
                            running -> tr("دانلود...", "Download...", "داگرتن...")
                            else -> tr("سرعت فعلی", "Current speed", "خێرایی ئێستا")
                        },
                        sizeDp = 224.dp,
                        displayText = if (running && down <= 0L && up <= 0L) "…" else if (down <= 0L && up <= 0L) "—" else null,
                    )
                    if (running) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(0.76f).height(4.dp).clip(CircleShape),
                            color = accent,
                            trackColor = Color.White.copy(alpha = 0.12f),
                        )
                    }
                }
            }
        }

        // 2 side-by-side Download / Upload tiles (Screenshot 2)
        item(key = "tiles") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SpeedStatTile(
                    label = tr("دانلود", "Download", "داگرتن"),
                    value = mbps(down),
                    unit = "Mbps",
                    accentBar = if (down > 0L) accent else accent.copy(alpha = 0.45f),
                    modifier = Modifier.weight(1f),
                    icon = { KurdIconDownload(KurdColors.TextDim, 14.dp) },
                )
                SpeedStatTile(
                    label = tr("آپلود", "Upload", "بارکردن"),
                    value = mbps(up),
                    unit = "Mbps",
                    accentBar = if (up > 0L) accent else Color.Transparent,
                    modifier = Modifier.weight(1f),
                    icon = { KurdIconUpload(KurdColors.TextDim, 14.dp) },
                )
            }
        }

        // Full-width glowing crimson Start button (Screenshot 2)
        item(key = "startbtn") {
            KurdRedButton(
                text = if (running) tr("در حال تست...", "Testing...", "لە تاقیکردنەوەدایە...") else tr("شروع تست", "Start test", "دەستپێکردنی تاقیکردنەوە"),
                enabled = !running,
                heightDp = 50.dp,
                accent = accent,
            ) { runFullTest() }
        }


        item(key = "emergency_iphunt_btns") {
            Row(Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ShortcutGlassTile(
                    title = tr("حالت اضطراری", "Emergency mode",
                        "دۆخی فریاکەوتن"),
                    accent = accent,
                    modifier = Modifier.weight(1f),
                    icon = { KurdIconShield(lerp(accent,
                        Color(0xFFFF4D62), 0.3f), 19.dp) },
                ) { openSub("emergency") }
                ShortcutGlassTile(
                    title = tr("شکار آی‌پی", "IP hunt",
                        "گەڕان بەدوای IP"),
                    accent = accent,
                    modifier = Modifier.weight(1f),
                    icon = { KurdIconRadar(lerp(accent,
                        Color(0xFFFF4D62), 0.3f), 19.dp) },
                ) { openSub("iphunt") }
            }
        }

        // Connection Info Card (Screenshot 2 exact rows & badges)
        item(key = "conninfo") {
            GlassCard(Modifier.fillMaxWidth(), horizontalPaddingDp = 14.dp, verticalPaddingDp = 13.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(tr("اطلاعات اتصال", "Connection info", "زانیاری پەیوەندی"), fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        KurdSmallIconBadge(32.dp, accent) { KurdIconAntenna(lerp(accent, Color(0xFFFF4D62), 0.3f), 17.dp) }
                    }
                    InfoRowItem(
                        label = tr("سرور", "Server", "سێرڤەر"),
                        value = if (live && exitCountry.isNotBlank()) "${flagEmoji(exitCountry)}  ${countryFaName(exitCountry)}" else "—",
                        accent = accent,
                        icon = { KurdIconGlobe(KurdColors.TextDim, 14.dp) },
                    )
                    InfoRowItem(
                        label = tr("آدرس IP", "IP address", "ناونیشانی IP"),
                        value = if (live && exitIp.isNotBlank()) exitIp else Prefs.str("direct_ip", "—").ifBlank { "—" },
                        ltrValue = true,
                        accent = accent,
                        icon = { KurdIconGlobe(KurdColors.TextDim, 14.dp) },
                    )
                    InfoRowItem(
                        label = "IPv6",
                        value = ipv6Shown,
                        ltrValue = true,
                        accent = accent,
                        icon = { KurdIconGlobe(KurdColors.TextDim, 14.dp) },
                    )
                    InfoRowItem(
                        label = tr("پروتکل", "Protocol", "پرۆتۆکۆڵ"),
                        value = if (live && active.isNotBlank()) connectedLabel(active) else "—",
                        accent = accent,
                        statusBadge = if (live) tr("متصل", "On", "چالاک") else null,
                        icon = { KurdIconShield(KurdColors.TextDim, 14.dp) },
                    )
                    InfoRowItem(
                        label = tr("زمان اتصال", "Duration", "ماوەی پەیوەندی"),
                        value = durStr,
                        ltrValue = true,
                        accent = accent,
                        icon = { KurdIconClock(KurdColors.TextDim, 14.dp) },
                    )
                    InfoRowItem(
                        label = tr("پینگ / کیفیت", "Ping / Quality", "پینگ / کوالێتی"),
                        value = (if (ping > 0L) "$ping ms" else "—") +
                            (if (jitter >= 0L) " · جیتر $jitter ms" else "") +
                            " · " + qualityTextOf(ping, down),
                        accent = accent,
                        icon = { KurdIconPulse(KurdColors.TextDim, 14.dp) },
                    )
                    val sysLines = remember(tick, live) { connectionInfoLines(ctx) }
                    if (sysLines.isNotEmpty()) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(KurdColors.Divider))
                        sysLines.forEachIndexed { idx, line ->
                            Text("${idx + 1}. $line", fontSize = 11.5.sp, color = KurdColors.TextDim)
                        }
                    }
                }
            }
        }

        // Speed Comparison Card (Screenshot 2 glowing bar + dashed track extension, 100% real data)
        item(key = "compare") {
            GlassCard(Modifier.fillMaxWidth(), horizontalPaddingDp = 14.dp, verticalPaddingDp = 13.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(tr("مقایسه سرعت", "Speed comparison", "بەراوردی خێرایی"), fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        KurdSmallIconBadge(32.dp, accent) { KurdIconBarChart(lerp(accent, Color(0xFFFF4D62), 0.3f), 17.dp) }
                    }
                    GlowingCompareBar(
                        label = tr("بدون VPN", "Without VPN", "بەبێ VPN") + if (directAt > 0L) " (${fmt.format(Date(directAt))})" else "",
                        bps = directDown,
                        maxBps = maxCompare,
                        accent = accent,
                    )
                    GlowingCompareBar(
                        label = tr("با VPN", "With VPN", "بە VPN") + if (vpnAt > 0L) " (${fmt.format(Date(vpnAt))})" else "",
                        bps = vpnDown,
                        maxBps = maxCompare,
                        accent = accent,
                    )
                    if (directDown <= 0L || vpnDown <= 0L) {
                        Text("1. برای مقایسه واقعی، یک بار بدون VPN و یک بار با VPN تست بگیر.", fontSize = 11.sp, color = KurdColors.TextDim)
                    }
                }
            }
        }

        // Real leak / IP check results
        if (detailLines.isNotEmpty()) {
            item(key = "detail") {
                GlassCard(Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(tr("آی‌پی، کشور و نشتی", "IP, country & leaks", "IP و وڵات و دزەکردن"), fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        detailLines.forEachIndexed { i, line ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("${i + 1}.", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = accent)
                                Text(line, fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.90f), modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        // Sensitive-task verdict
        item(key = "verdict") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(tr("مناسب برای کار حساس؟", "Safe for sensitive tasks?", "گونجاوە بۆ کاری هەستیار؟"), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    sensitiveVerdict(
                        active,
                        live,
                        if (live && Prefs.str("net_exit_loc", "").isNotBlank()) Prefs.bool("net_leak_bad", false) else null,
                        Prefs.str("net_exit_loc", ""),
                    ).forEach { Text(it, fontSize = 12.sp, color = KurdColors.TextDim) }
                }
            }
        }

        ExpiryWatch.warnings().forEach { w ->
            item(key = "warn_$w") {
                GlassCard(Modifier.fillMaxWidth()) { Text(w, fontSize = 12.5.sp, color = KurdColors.Amber) }
            }
        }

        item(key = "mtu") {
            var mtuRunning by remember { mutableStateOf(false) }
            var mtuLines by remember { mutableStateOf<List<String>>(emptyList()) }
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("پیدا کردن MTU", "Find MTU", "دۆزینەوەی MTU"),
                            Modifier.weight(1f), fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold, color = Color.White)
                        SectionHelpChip("mtu")
                    }
                    KurdDarkButton(
                        if (mtuRunning) tr("در حال پیدا کردن MTU…", "Finding MTU…", "دەدۆزرێتەوە…")
                        else tr("پیدا کردن MTU", "Find MTU", "دۆزینەوەی MTU"),
                        Modifier.fillMaxWidth(), 46.dp,
                    ) {
                        if (!mtuRunning) {
                            mtuRunning = true
                            scope.launch {
                                mtuLines = try {
                                    withContext(Dispatchers.IO) { MtuFinder.run() }
                                } catch (t: Throwable) {
                                    listOf("1. پیدا کردن MTU نشد: ${t.message ?: t.javaClass.simpleName}")
                                }
                                mtuRunning = false
                            }
                        }
                    }
                    mtuLines.forEach { line ->
                        Text(line, fontSize = 12.5.sp,
                            color = Color.White.copy(alpha = 0.90f),
                            lineHeight = 19.sp)
                    }
                }
            }
        }

        // Bottom shortcut tiles matching Screenshot 2 (NO Filter Check!)
        item(key = "shortcuts") {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ShortcutGlassTile(
                        title = tr("سیگنال‌یاب", "Signal finder", "دۆزەرەوەی سیگناڵ"),
                        accent = accent,
                        modifier = Modifier.weight(1f),
                        icon = { KurdIconRadar(lerp(accent, Color(0xFFFF4D62), 0.3f), 19.dp) },
                    ) { openSub("signal") }
                    ShortcutGlassTile(
                        title = tr("تاریخچه پروتکل‌ها", "Protocol history", "مێژووی پرۆتۆکۆڵەکان"),
                        accent = accent,
                        modifier = Modifier.weight(1f),
                        icon = { KurdIconLayers(lerp(accent, Color(0xFFFF4D62), 0.3f), 19.dp) },
                    ) { openSub("history") }
                }
                ShortcutGlassTile(
                    title = tr("چرا وصل نمی‌شم؟", "Why can't I connect?", "بۆچی پەیوەست نابم؟"),
                    accent = accent,
                    modifier = Modifier.fillMaxWidth(),
                    icon = { KurdIconHelpCircle(lerp(accent, Color(0xFFFF4D62), 0.3f), 19.dp) },
                ) { openSub("why") }
            }
        }

        item(key = "foot") { Spacer(Modifier.height(10.dp)) }
    }
}


@Composable
fun EmergencyScreen(accent: Color, back: () -> Unit) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)) {
        item(key = "head") {
            KurdPageHeader(
                title = tr("حالت اضطراری اینترنت ملی",
                    "National-net emergency mode", "دۆخی فریاکەوتن"),
                accent = accent, onBack = back, showBack = true)
        }
        item(key = "body") {
        var emRunning by remember { mutableStateOf(false) }
        var emCancel by remember { mutableStateOf(false) }
        var emLines by remember { mutableStateOf<List<String>>(emptyList()) }
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("حالت اضطراری اینترنت ملی",
                    "National-net emergency mode",
                    "دۆخی فریاکەوتن"),
                    fontSize = 15.5.sp, fontWeight = FontWeight.Bold,
                    color = Color(0xFFFF5252))
                KurdRedButton(
                    text = if (emRunning) tr("توقف اضطراری",
                        "Stop emergency", "وەستاندن")
                    else tr("شروع اضطراری — همهٔ راه‌ها",
                        "Start emergency — all paths",
                        "دەستپێکردنی فریاکەوتن"),
                    enabled = true, heightDp = 50.dp, accent = accent,
                ) {
                    if (emRunning) {
                        emCancel = true
                        ConnectionController.stop()
                    } else {
                        emRunning = true; emCancel = false
                        emLines = emptyList()
                        scope.launch {
                            val order = listOf(
                                "free", "psiphon_beast", "psiphon",
                                "masque", "wg", "gool", "lantern",
                                "opera", "veepn", "vpngate",
                                "outline", "amneziawg",
                                "tor_snowflake", "residential",
                                "iran_config", "dns_changer")
                            var won = ""
                            for ((idx, id) in order.withIndex()) {
                                if (emCancel) break
                                val def = Methods.byId(id)
                                emLines = emLines +
                                    "${idx + 1}. ${def.fa} …"
                                ConnectionController.stop()
                                var waitIdle = 0L
                                while (VpnState.state.value !=
                                    ConnState.IDLE && waitIdle < 8_000 &&
                                    !emCancel) {
                                    delay(150); waitIdle += 150
                                }
                                if (emCancel) break
                                Prefs.setSelectedMethod(id)
                                ConnectionController.start(
                                    id, Prefs.country)
                                val cap = if (id in listOf(
                                        "psiphon_beast", "psiphon",
                                        "tor_snowflake", "lantern",
                                        "vpngate", "free"))
                                    90_000L else 50_000L
                                val deadline =
                                    System.currentTimeMillis() + cap
                                while (System.currentTimeMillis() <
                                    deadline && !emCancel) {
                                    delay(250)
                                    if (VpnState.activeMethod.value == id &&
                                        VpnState.state.value ==
                                        ConnState.CONNECTED) {
                                        won = id; break
                                    }
                                    if (VpnState.activeMethod.value == id &&
                                        VpnState.state.value ==
                                        ConnState.ERROR) break
                                }
                                if (won.isNotBlank()) {
                                    emLines = emLines +
                                        "✅ ${def.fa} وصل شد؛ همین می‌ماند."
                                    break
                                }
                                emLines = emLines +
                                    "❌ ${def.fa} نشد؛ بعدی…"
                            }
                            if (won.isBlank() && !emCancel) {
                                ConnectionController.stop()
                                emLines = emLines +
                                    "هیچ راهی وصل نشد."
                            }
                            emRunning = false
                        }
                    }
                }
                emLines.takeLast(18).forEach { line ->
                    Text(line, fontSize = 12.5.sp,
                        color = Color.White.copy(alpha = 0.9f),
                        lineHeight = 18.sp)
                }
            }
        }        }
        item(key = "foot") { Spacer(Modifier.height(10.dp)) }
    }
}

@Composable
fun IpHuntScreen(accent: Color, back: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val state by VpnState.state.collectAsState()
    val live = state == ConnState.CONNECTED ||
        state == ConnState.PROXY
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp)) {
        item(key = "head") {
            KurdPageHeader(
                title = tr("شکار آی‌پی بدون فیلتر",
                    "Unfiltered IP hunt", "گەڕان بەدوای IP"),
                accent = accent, onBack = back, showBack = true)
        }
        item(key = "body") {
        val huntRunning by IpHunt.runningS
        val huntResults by IpHunt.resultsS
        val huntAttempt by IpHunt.attemptS
        val huntFound by IpHunt.foundS
        val huntNote by IpHunt.noteS
        GlassCard(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("شکار آی‌پی بدون فیلتر",
                    "Unfiltered IP hunt", "گەڕان بەدوای IP"),
                    fontSize = 15.5.sp, fontWeight = FontWeight.Bold,
                    color = Color.White)
                Text("1. بدون VPN شروع کن؛ تلگرام، یوتیوب و " +
                    "اینستاگرام پیوسته تست می‌شوند.",
                    fontSize = 12.sp, color = KurdColors.TextDim)
                Text("2. اگر پاسخ ندادند، حالت پرواز را روشن و " +
                    "خاموش کن تا آی‌پی عوض شود؛ تست خودش ادامه دارد.",
                    fontSize = 12.sp, color = KurdColors.TextDim)
                Text("3. هر سه که پاسخ دادند، با صدا و لرزش خبر می‌دهم.",
                    fontSize = 12.sp, color = KurdColors.TextDim)
                if (live) {
                    Text("الان VPN وصل است؛ برای شکار آی‌پی اول " +
                        "VPN را قطع کن، وگرنه تست از داخل تونل می‌رود.",
                        fontSize = 12.sp, color = KurdColors.Amber)
                }
                KurdRedButton(
                    text = if (huntRunning)
                        tr("توقف شکار", "Stop hunt", "وەستاندن")
                    else tr("شروع شکار آی‌پی", "Start IP hunt",
                        "دەستپێکردن"),
                    enabled = true, heightDp = 50.dp, accent = accent,
                ) {
                    if (huntRunning) IpHunt.stop()
                    else IpHunt.start(ctx)
                }
                if (huntAttempt > 0) {
                    Text("تلاش $huntAttempt" +
                        if (huntRunning) " · در حال تست…" else "",
                        fontSize = 12.sp, color = KurdColors.TextDim)
                }
                huntResults.forEach { r ->
                    fun cell(ms: Long): String = when {
                        ms > 0L -> "پاسخ داد ($ms ms)"
                        ms == -2L -> "ندارد"
                        else -> "وصل نشد"
                    }
                    Row(Modifier.fillMaxWidth(),
                        horizontalArrangement =
                            Arrangement.SpaceBetween) {
                        Text(r.name, fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White)
                        Text("IPv4: ${cell(r.v4)}",
                            fontSize = 12.sp,
                            color = if (r.v4 > 0L)
                                Color(0xFF4ADE80)
                            else Color(0xFFFF5252))
                        Text("IPv6: ${cell(r.v6)}",
                            fontSize = 12.sp,
                            color = if (r.v6 > 0L)
                                Color(0xFF4ADE80)
                            else Color(0xFFFF5252))
                    }
                }
                if (huntFound.isNotBlank()) {
                    Text("✅ آی‌پی بدون فیلتر پیدا شد ($huntFound).",
                        fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        color = Color(0xFF4ADE80))
                }
                if (huntNote.isNotBlank()) {
                    Text(huntNote, fontSize = 12.sp,
                        color = KurdColors.TextDim)
                }
            }
        }        }
        item(key = "foot") { Spacer(Modifier.height(10.dp)) }
    }
}

@Composable
private fun SpeedStatTile(
    label: String,
    value: String,
    unit: String,
    accentBar: Color,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier
            .shadow(10.dp, shape, clip = false, ambientColor = Color.Black)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(KurdColors.CardTop, KurdColors.CardBot)))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), KurdColors.BorderRose.copy(alpha = 0.28f), Color.White.copy(alpha = 0.06f))), shape)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(label, fontSize = 12.sp, color = KurdColors.TextDim)
                icon()
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(value, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 1)
                Text(unit, fontSize = 11.5.sp, color = KurdColors.TextDim)
            }
        }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(0.46f)
                .height(3.dp)
                .clip(CircleShape)
                .background(accentBar)
        )
    }
}

@Composable
private fun InfoRowItem(
    label: String,
    value: String,
    accent: Color,
    ltrValue: Boolean = false,
    statusBadge: String? = null,
    icon: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(label, fontSize = 12.5.sp, color = KurdColors.TextDim, modifier = Modifier.width(84.dp), maxLines = 1)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            if (ltrValue) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(value, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text(value, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (statusBadge != null) {
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.22f))
                    .border(1.dp, accent.copy(alpha = 0.65f), CircleShape)
                    .padding(horizontal = 9.dp, vertical = 2.dp)
            ) {
                Text(statusBadge, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = lerp(accent, Color.White, 0.28f))
            }
        } else {
            Box(
                Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center,
            ) { icon() }
        }
    }
}

@Composable
private fun GlowingCompareBar(label: String, bps: Long, maxBps: Long, accent: Color) {
    val frac = if (maxBps <= 0L || bps <= 0L) 0f else (bps.toFloat() / maxBps).coerceIn(0.04f, 1f)
    val animated by animateFloatAsState(frac, tween(600), label = "cmpBar")
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.90f), modifier = Modifier.width(96.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Canvas(Modifier.weight(1f).height(9.dp)) {
            val h = size.height
            val w = size.width
            // Dashed background extension matching Screenshot 2
            drawLine(
                color = Color.White.copy(alpha = 0.16f),
                start = Offset(0f, h / 2f),
                end = Offset(w, h / 2f),
                strokeWidth = h * 0.72f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f),
            )
            if (animated > 0f) {
                val fillW = w * animated
                drawRoundRect(
                    color = accent.copy(alpha = 0.28f),
                    topLeft = Offset(0f, -2f),
                    size = Size(fillW, h + 4f),
                    cornerRadius = CornerRadius(h / 2f, h / 2f),
                )
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        listOf(lerp(accent, Color.Black, 0.35f), accent, lerp(accent, Color(0xFFFF6B7D), 0.32f)),
                        startX = 0f,
                        endX = fillW.coerceAtLeast(1f),
                    ),
                    topLeft = Offset.Zero,
                    size = Size(fillW, h),
                    cornerRadius = CornerRadius(h / 2f, h / 2f),
                )
            }
        }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(if (bps > 0L) "${mbps(bps)} Mbps" else "—", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.width(66.dp), maxLines = 1)
        }
    }
}

@Composable
private fun ShortcutGlassTile(
    title: String,
    accent: Color,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier
            .height(54.dp)
            .shadow(10.dp, shape, clip = false, spotColor = accent.copy(alpha = 0.20f))
            .clip(shape)
            .background(Brush.verticalGradient(listOf(KurdColors.CardTop, KurdColors.CardBot)))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), KurdColors.BorderRose.copy(alpha = 0.35f), Color.White.copy(alpha = 0.06f))), shape)
            .clickable { onClick() }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        KurdSmallIconBadge(32.dp, accent) { icon() }
        Text(title, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 14.dp)
        else KurdIconChevronRight(KurdColors.TextDim, 14.dp)
    }
}

// ===========================================================================
// 2. «تاریخچه پروتکل‌ها» Screen (EXACT single-row horizontal card matching Screenshot 4!)
// ===========================================================================

@Composable
fun ProtocolHistoryScreen(accent: Color, back: () -> Unit, openDetail: (String) -> Unit = {}, openLog: (String) -> Unit = openDetail) {
    var filter by remember { mutableStateOf("all") }
    val methods = remember { connectableMethods() }
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US) }

    data class HistRow(val def: MethodDef, val status: String, val pingMs: Long, val downBps: Long, val at: Long)

    // Live: recompute while test-all runs (and every 2s) so
    // connected/failed appears as each protocol finishes.
    val testState by UiTaskController.testState.collectAsState()
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(testState.running) {
        while (true) { kotlinx.coroutines.delay(2000); tick++ }
    }
    val allRows = remember(methods, tick, testState.done, testState.results) {
        methods.map { m ->
            val entry = TestHistory.latest(m.id)
            val savedRaw = Prefs.str("test_result_${m.id}", "")
            val pingSaved = savedPingMs(m.id) ?: -1L
            val isOk = entry?.result?.let { it.startsWith("✅") || it.contains("عالی") || it.contains("خوب") || it.contains("متوسط") } == true || savedRaw.startsWith("✅")
            val isFail = !isOk && ((entry != null && (entry.result.startsWith("❌") || entry.result.contains("وصل نشد") || entry.result.contains("خطا"))) || savedRaw.startsWith("❌"))
            val testingNow = testState.running && testState.testingId == m.id
            val status = when { testingNow -> "testing"; isOk -> "ok"; isFail -> "fail"; else -> "none" }
            val ping = when { entry != null && entry.pingMs > 0L -> entry.pingMs; pingSaved > 0L -> pingSaved; else -> -1L }
            HistRow(m, status, ping, entry?.downBps ?: 0L, entry?.at ?: 0L)
        }.sortedWith(compareByDescending<HistRow> { it.at }.thenBy { it.status == "none" })
    }

    val okCount = allRows.count { it.status == "ok" }
    val failCount = allRows.count { it.status == "fail" }
    val testedCount = okCount + failCount
    val shown = when (filter) { "ok" -> allRows.filter { it.status == "ok" }; "fail" -> allRows.filter { it.status == "fail" }; else -> allRows }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        KurdPageHeader(
            title = tr("تاریخچه پروتکل‌ها", "Protocol history", "مێژووی پرۆتۆکۆڵەکان"),
            subtitle = tr("آخرین وضعیت اتصال پروتکل‌ها", "Latest connection status", "دوایین دۆخی پەیوەندی"),
            accent = accent,
            onBack = back,
            showBack = true,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHelpChip("history")
        }
        Spacer(Modifier.height(6.dp))

        // 3-segment glass tab bar (Screenshot 4)
        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF140D0E))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            HistoryTabPill(tr("همه", "All", "هەموو"), null, filter == "all", accent, Modifier.weight(1f)) { filter = "all" }
            HistoryTabPill(tr("متصل", "Connected", "پەیوەست"), KurdColors.Green, filter == "ok", accent, Modifier.weight(1f)) { filter = "ok" }
            HistoryTabPill(tr("ناموفق", "Failed", "سەرنەکەوتوو"), KurdColors.RedBright, filter == "fail", accent, Modifier.weight(1f)) { filter = "fail" }
        }

        Spacer(Modifier.height(10.dp))

        // Offline best-hour heatmap from own TestHistory only.
        run {
            val entries = remember { TestHistory.all() }
            val byHour = remember(entries) {
                val cal = Calendar.getInstance()
                (0..23).map { h ->
                    val inHour = entries.filter {
                        cal.timeInMillis = it.at
                        cal.get(Calendar.HOUR_OF_DAY) == h
                    }
                    val downs = inHour.map { it.downBps }.filter { it > 0L }
                    val ok = inHour.count {
                        it.result.startsWith("✅") || it.downBps > 0L }
                    Triple(h, if (downs.isNotEmpty())
                        downs.average() else 0.0, ok)
                }
            }
            val bestHour = byHour.filter { it.second > 0.0 }
                .maxByOrNull { it.second }
                ?: byHour.filter { it.third > 0 }.maxByOrNull { it.third }
            val maxScore = byHour.maxOfOrNull {
                if (it.second > 0.0) it.second else it.third * 1e6
            } ?: 0.0
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("بهترین ساعت اتصال", "Best connection hour", "باشترین کات"),
                            Modifier.weight(1f), fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold, color = Color.White)
                        Text(
                            if (bestHour == null)
                                tr("هنوز تست کافی نیست", "Not enough tests yet", "هێشتا تاقیکردنەوە کەمە")
                            else String.format(Locale.US, "%02d:00", bestHour.first),
                            fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            color = accent)
                    }
                    CompositionLocalProvider(
                        LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            byHour.forEach { (h, avg, ok) ->
                                val score = if (avg > 0.0) avg else ok * 1e6
                                val frac = if (maxScore > 0.0)
                                    (score / maxScore).toFloat() else 0f
                                Column(
                                    Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth()
                                            .height((6 + 34 * frac).dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(
                                                if (bestHour?.first == h) accent
                                                else accent.copy(
                                                    alpha = 0.12f + 0.55f * frac))
                                    )
                                    if (h % 6 == 0) Text("$h",
                                        fontSize = 9.sp,
                                        color = KurdColors.TextDim)
                                }
                            }
                        }
                    }
                    Text(tr("1. از تست‌های خودت روی همین گوشی ساخته می‌شود و اینترنت نمی‌خواهد.\n2. ساعت روشن‌تر یعنی سرعت یا اتصال موفق بیشتر در آن ساعت.",
                        "1. Built offline from your own tests.\n2. Brighter hour = faster or more successful.",
                        "1. لە تاقیکردنەوەکانی خۆت دروست دەبێت."),
                        fontSize = 11.5.sp, color = KurdColors.TextDim,
                        lineHeight = 17.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (shown.isEmpty()) {
                item(key = "empty") {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text(tr("موردی در این فیلتر ثبت نشده است.", "No records in this filter yet.", "هیچ تۆمارێک نییە."), fontSize = 13.5.sp, color = KurdColors.TextDim)
                    }
                }
            }
            items(shown, key = { it.def.id }) { row ->
                val statusColor = when (row.status) { "ok" -> KurdColors.Green; "fail" -> KurdColors.RedBright; "testing" -> KurdColors.Amber; else -> KurdColors.TextDim }
                val statusLabel = when (row.status) { "ok" -> tr("متصل", "Connected", "پەیوەست"); "fail" -> tr("ناموفق", "Failed", "شکستخواردوو"); "testing" -> tr("در حال تست…", "Testing…", "تاقی دەکرێتەوە…"); else -> tr("تست نشده", "Untested", "نەپشکنراوە") }
                // EXACT Screenshot 4 single-row horizontal layout!
                GlassCard(
                    Modifier.fillMaxWidth().clickable { openLog(row.def.id) },
                    horizontalPaddingDp = 11.dp,
                    verticalPaddingDp = 11.dp,
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // Col 1 (Right): Glossy icon + status dot/label underneath
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            MethodGlyph(row.def, 48)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                Box(Modifier.size(6.5.dp).clip(CircleShape).background(statusColor))
                                Text(statusLabel, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = statusColor, maxLines = 1)
                            }
                        }

                        // Col 2: Name + tiny English subtitle
                        Column(Modifier.weight(1.1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(methodName(row.def), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val reason = Prefs.str("test_result_${row.def.id}", "")
                            Text(if (reason.isNotBlank() && !reason.startsWith("…")) reason.take(70)
                                else row.def.en.uppercase(Locale.US),
                                fontSize = 9.5.sp, color = KurdColors.TextDim,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }

                        // Col 3: Last ping
                        HistoryColStat(
                            label = tr("آخرین پینگ", "Ping", "پینگ"),
                            value = if (row.pingMs > 0L) "${row.pingMs}" else "—",
                            unit = "ms",
                            icon = { KurdIconPulse(KurdColors.TextDim, 12.dp) },
                            modifier = Modifier.weight(0.75f),
                        )

                        // Col 4: Download speed
                        HistoryColStat(
                            label = tr("سرعت دانلود", "Download", "داگرتن"),
                            value = if (row.downBps > 0L) mbps(row.downBps) else "—",
                            unit = "Mbps",
                            icon = { KurdIconDownload(KurdColors.TextDim, 12.dp) },
                            modifier = Modifier.weight(0.8f),
                        )

                        // Col 5: Date
                        HistoryColStat(
                            label = tr("تاریخ", "Date", "بەروار"),
                            value = if (row.at > 0L) dateFmt.format(Date(row.at)) else "—",
                            unit = "",
                            icon = { KurdIconCalendar(KurdColors.TextDim, 12.dp) },
                            modifier = Modifier.weight(0.95f),
                            smallValue = true,
                        )

                        if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 12.dp)
                        else KurdIconChevronRight(KurdColors.TextDim, 12.dp)
                    }
                }
            }
        }

        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                "$testedCount ${tr("تست‌شده", "tested", "تاقیکراوە")} • $okCount ${tr("متصل", "ok", "پەیوەست")} • $failCount ${tr("ناموفق", "failed", "سەرنەکەوتوو")}",
                fontSize = 12.sp,
                color = KurdColors.TextDim,
            )
        }
    }
}

@Composable
private fun HistoryTabPill(label: String, dotColor: Color?, selected: Boolean, accent: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(13.dp)
    Box(
        modifier
            .fillMaxSize()
            .shadow(if (selected) 10.dp else 0.dp, shape, clip = false, spotColor = accent.copy(alpha = 0.65f))
            .clip(shape)
            .background(
                if (selected) Brush.verticalGradient(listOf(lerp(accent, Color(0xFFFF4D62), 0.25f), accent, lerp(accent, Color.Black, 0.36f)))
                else Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
            )
            .border(if (selected) 1.dp else 0.dp, if (selected) Color.White.copy(alpha = 0.42f) else Color.Transparent, shape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (dotColor != null) Box(Modifier.size(7.dp).clip(CircleShape).background(if (selected) Color.White else dotColor))
            Text(label, fontSize = 12.5.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = if (selected && isLightColor(accent)) Color(0xFF141414) else Color.White, maxLines = 1)
        }
    }
}

@Composable
private fun HistoryColStat(
    label: String,
    value: String,
    unit: String,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    smallValue: Boolean = false,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        icon()
        Text(label, fontSize = 8.5.sp, color = KurdColors.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(value, fontSize = if (smallValue) 9.5.sp else 12.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
            if (unit.isNotBlank()) Text(unit, fontSize = 8.5.sp, color = KurdColors.TextDim, maxLines = 1)
        }
    }
}

// ===========================================================================
// 3. «سیگنال‌یاب» Screen (Screenshot 5 — fast real needle, NO save button / fake rooms)
// ===========================================================================

/** Real cell signal. v6.13.55: TelephonyManager.signalStrength
 *  works without location on most phones; allCellInfo (band)
 *  needs fine location. Honest unknown when neither answers. */
fun cellSignalLine(ctx: Context): String {
    val tm = try { ctx.getSystemService(
        android.telephony.TelephonyManager::class.java) }
        catch (_: Throwable) { null }
        ?: return "1. قدرت سلول: خوانده نشد"
    // 1) SignalStrength (no location needed)
    try {
        val ss = tm.signalStrength
        val parts = ss?.cellSignalStrengths.orEmpty()
        for (c in parts) {
            when (c) {
                is android.telephony.CellSignalStrengthLte ->
                    if (c.rsrp != Int.MAX_VALUE && c.rsrp != 0)
                        return "1. سلول LTE: RSRP ${c.rsrp} dBm · " +
                            "RSRQ ${c.rsrq} dB · سطح ${c.level}/4"
                is android.telephony.CellSignalStrengthNr ->
                    if (c.ssRsrp != Int.MAX_VALUE && c.ssRsrp != 0)
                        return "1. سلول 5G: RSRP ${c.ssRsrp} dBm · " +
                            "RSRQ ${c.ssRsrq} dB · سطح ${c.level}/4"
                is android.telephony.CellSignalStrengthWcdma ->
                    return "1. سلول 3G: قدرت ${c.dbm} dBm · " +
                        "سطح ${c.level}/4"
                is android.telephony.CellSignalStrengthGsm ->
                    return "1. سلول 2G: قدرت ${c.dbm} dBm · " +
                        "سطح ${c.level}/4"
                else -> {}
            }
        }
        val lvl = ss?.level ?: -1
        if (lvl >= 0) return "1. قدرت سلول: سطح $lvl از 4"
    } catch (_: Throwable) {}
    // 2) allCellInfo with location permission (adds band)
    val granted = ctx.checkSelfPermission(
        android.Manifest.permission.ACCESS_FINE_LOCATION) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
    if (!granted) return "1. قدرت سلول: نامشخص؛ دسترسی مکان را " +
        "بده تا قدرت آنتن خوانده شود (دکمهٔ پایین)."
    return try {
        val info = tm.allCellInfo?.firstOrNull { it.isRegistered }
            ?: tm.allCellInfo?.firstOrNull()
        when (info) {
            is android.telephony.CellInfoLte -> {
                val c = info.cellSignalStrength
                val bands = try {
                    info.cellIdentity.bands.joinToString(",")
                } catch (_: Throwable) { "" }
                "1. سلول LTE: RSRP ${c.rsrp} dBm · RSRQ ${c.rsrq} dB" +
                    if (bands.isNotBlank()) " · باند $bands" else ""
            }
            is android.telephony.CellInfoNr -> {
                val c = info.cellSignalStrength as?
                    android.telephony.CellSignalStrengthNr
                if (c == null) "1. قدرت سلول: نامشخص"
                else "1. سلول 5G: RSRP ${c.ssRsrp} dBm · " +
                    "RSRQ ${c.ssRsrq} dB"
            }
            null -> "1. قدرت سلول: نامشخص (سلولی پیدا نشد)"
            else -> "1. قدرت سلول: نامشخص"
        }
    } catch (_: Throwable) {
        "1. قدرت سلول: نامشخص"
    }
}

/** Signal finder runs in app scope: leaving the section/app never
 *  cancels it; only its stop button does (akma). */
object SignalBg {
    data class St(val running: Boolean = false, val mbps: Double = -1.0,
        val ping: Long = -1L, val best: Double = 0.0,
        val samples: List<Double> = emptyList(), val bytes: Long = 0L)
    private val _st = kotlinx.coroutines.flow.MutableStateFlow(St())
    val st: kotlinx.coroutines.flow.StateFlow<St> = _st
    private var job: kotlinx.coroutines.Job? = null
    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() +
            kotlinx.coroutines.Dispatchers.IO)
    fun start() {
        if (job?.isActive == true) return
        com.kurd.vpn.core.TaskFg.acquire(null,
            "سیگنال‌یاب در پس‌زمینه ادامه دارد")
        _st.value = _st.value.copy(running = true)
        job = scope.launch {
            val sources = listOf(
                "https://speed.cloudflare.com/__down?bytes=1500000",
                "https://cachefly.cachefly.net/10mb.test",
                "https://proof.ovh.net/files/10Mb.dat")
            while (_st.value.running) {
                try {
                    val t0 = System.currentTimeMillis()
                    val pc = java.net.URL(
                        "https://www.gstatic.com/generate_204")
                        .openConnection() as java.net.HttpURLConnection
                    pc.connectTimeout = 2500; pc.readTimeout = 2500
                    pc.responseCode; pc.disconnect()
                    if (_st.value.running) _st.value = _st.value.copy(
                        ping = System.currentTimeMillis() - t0)
                } catch (_: Throwable) {}
                var got = false
                for (src in sources) {
                    if (got || !_st.value.running) break
                    try {
                        val c = java.net.URL(src).openConnection()
                            as java.net.HttpURLConnection
                        c.instanceFollowRedirects = true
                        c.connectTimeout = 3000; c.readTimeout = 4500
                        c.setRequestProperty("User-Agent", "KURD-VPN")
                        c.setRequestProperty("Cache-Control", "no-store")
                        val ts = System.nanoTime(); var tot = 0L
                        var counted = 0L; var lastEmit = ts
                        try {
                            c.inputStream.use { input ->
                                val buf = ByteArray(16 * 1024)
                                while (_st.value.running &&
                                    tot < 1_500_000L) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    tot += n
                                    val now = System.nanoTime()
                                    val el = (now - ts) / 1e9
                                    if (tot >= 32_000L && el >= 0.08 &&
                                        now - lastEmit >= 120_000_000L) {
                                        lastEmit = now
                                        val delta = tot - counted
                                        counted = tot
                                        if (_st.value.running)
                                        _st.value = _st.value.copy(
                                            mbps = tot * 8.0 / el / 1e6,
                                            bytes = _st.value.bytes + delta)
                                    }
                                }
                            }
                        } finally { c.disconnect() }
                        val sec = (System.nanoTime() - ts) / 1e9
                        if (tot >= 8_000L && sec >= 0.04 &&
                            _st.value.running) {
                            val m = tot * 8.0 / sec / 1e6
                            _st.value = _st.value.copy(mbps = m,
                                best = maxOf(_st.value.best, m),
                                samples = (_st.value.samples + m)
                                    .takeLast(14),
                                bytes = _st.value.bytes + tot - counted)
                            try { com.kurd.vpn.core.Prefs.setStr(
                                "signal_live_mbps",
                                String.format(java.util.Locale.US,
                                    "%.2f", m)) } catch (_: Throwable) {}
                            got = true
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Throwable) {}
                }
                kotlinx.coroutines.delay(if (got) 220L else 600L)
            }
        }
    }
    fun stop() { if (_st.value.running)
            com.kurd.vpn.core.TaskFg.release()
        _st.value = _st.value.copy(running = false)
        job?.cancel(); job = null }
    fun toggle() { if (_st.value.running) stop() else start() }
}

@Composable
fun SignalFinderScreen(accent: Color, back: () -> Unit) {
    val sig by SignalBg.st.collectAsState()
    val running = sig.running
    val mbpsLive = sig.mbps
    val pingMs = sig.ping
    val best = sig.best
    val samples = sig.samples
    val sessionBytes = sig.bytes
    // v6.13.55: signal finder starts only on Start button.
    // v6.13.58 (akma): buttons were pushed off-screen by the tall
    // fixed Column. Now a scroll list with clear شروع/توقف buttons
    // right under the header; nothing auto-starts on open.
    val ctx = LocalContext.current
    val state by VpnState.state.collectAsState()
    val vpnOn = state == ConnState.CONNECTED || state == ConnState.PROXY

    val gaugeMax = maxOf(50.0, best * 1.15)
    val avg = if (samples.isNotEmpty()) samples.average() else -1.0
    val qColor = speedQualityColor(mbpsLive)

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "head") {
            KurdPageHeader(
                title = tr("سیگنال‌یاب", "Signal finder", "دۆزەرەوەی سیگناڵ"),
                accent = accent,
                onBack = back,
                showBack = true,
            )
        }
        item(key = "startstop") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) {
                        KurdRedButton(
                            text = tr("شروع", "Start", "دەستپێکردن"),
                            enabled = !running,
                            heightDp = 50.dp,
                            accent = accent,
                            leadingIcon = { KurdIconRadar(
                                if (isLightColor(accent)) Color(0xFF141414)
                                else Color.White, 18.dp) },
                        ) { SignalBg.start() }
                    }
                    Box(Modifier.weight(1f)) {
                        KurdRedButton(
                            text = tr("توقف", "Stop", "وەستان"),
                            enabled = running,
                            heightDp = 50.dp,
                            accent = accent,
                        ) { SignalBg.stop() }
                    }
                }
                Text(
                    if (running) tr("1. در حال اندازه‌گیری است؛ «توقف» آن را قطع می‌کند.",
                        "1. Measuring; Stop ends it.", "1. دەپێورێت.")
                    else tr("1. متوقف است؛ برای شروع دکمهٔ «شروع» را بزن.",
                        "1. Stopped; tap Start.", "1. وەستاوە."),
                    fontSize = 12.sp, color = KurdColors.TextDim)
            }
        }
        item(key = "gauge") {
            GlassCard(Modifier.fillMaxWidth(),
                horizontalPaddingDp = 12.dp, verticalPaddingDp = 14.dp) {
                Column(Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    KurdSpeedGauge(
                        mbps = mbpsLive,
                        maxMbps = gaugeMax,
                        running = running,
                        accent = accent,
                        subtitle = if (running && mbpsLive < 0.0)
                            tr("در حال اندازه‌گیری...", "Measuring...",
                                "دەپێورێت...")
                            else tr("سرعت فعلی", "Current speed",
                                "خێرایی ئێستا"),
                        sizeDp = 224.dp,
                        displayText = if (mbpsLive < 0.0) "—" else null,
                    )
                    Text(
                        if (vpnOn) tr("سرعت واقعی از داخل فیلترشکن اندازه گرفته می‌شود.",
                            "Measured live through the VPN.",
                            "لە ناو تونێلی VPN دەپێورێت.")
                        else tr("گوشی را آرام جابه‌جا کن؛ عقربه لحظه‌ای سرعت واقعی را نشان می‌دهد.",
                            "Move slowly; needle shows live speed.",
                            "مۆبایلەکە بجوڵێنە؛ دەرزییەکە خێرایی پیشان دەدات."),
                        fontSize = 11.sp,
                        color = KurdColors.TextDim,
                    )
                }
            }
        }
        item(key = "tiles") {
            Row(Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SignalStatTile(tr("پینگ", "Ping", "پینگ"),
                    if (pingMs >= 0L) "$pingMs ms" else "—", Color.White,
                    Modifier.weight(1f),
                    icon = { KurdIconPulse(accent, 14.dp) })
                SignalStatTile(
                    tr("کیفیت", "Quality", "کوالێتی"),
                    speedQualityLabel(mbpsLive),
                    qColor,
                    Modifier.weight(1f),
                    showDot = mbpsLive >= 0.0,
                    icon = { KurdIconSignalBars(
                        bars = if (mbpsLive >= 15) 4
                            else if (mbpsLive >= 6) 3
                            else if (mbpsLive >= 2) 2
                            else if (mbpsLive > 0) 1 else 0,
                        activeColor = qColor, heightDp = 12.dp) },
                )
                SignalStatTile(tr("بیشترین سرعت", "Peak", "بەرزترین"),
                    if (best > 0.0)
                        String.format(Locale.US, "%.1f Mbps", best)
                    else "—", Color.White, Modifier.weight(1f),
                    icon = { KurdIconTrophy(accent, 14.dp) })
            }
        }
        item(key = "session") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("حجم مصرف این جلسه", "Session data used",
                            "بەکارهێنانی ئەم دانیشتنە"),
                            Modifier.weight(1f), fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold, color = Color.White)
                        SectionHelpChip("signal")
                    }
                    CompositionLocalProvider(
                        LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(fmtBytes(sessionBytes), fontSize = 15.sp,
                            fontWeight = FontWeight.Bold, color = accent)
                    }
                    val cellLine = remember(samples.size / 5) {
                        cellSignalLine(ctx) }
                    Text(cellLine, fontSize = 12.sp,
                        color = KurdColors.TextDim, lineHeight = 18.sp)
                    val locGranted = ctx.checkSelfPermission(
                        android.Manifest.permission
                            .ACCESS_FINE_LOCATION) ==
                        android.content.pm.PackageManager
                            .PERMISSION_GRANTED
                    val permLauncher =
                        androidx.activity.compose
                            .rememberLauncherForActivityResult(
                            androidx.activity.result.contract
                                .ActivityResultContracts
                                .RequestPermission()) { }
                    if (!locGranted) {
                        Button(onClick = { permLauncher.launch(
                            android.Manifest.permission
                                .ACCESS_FINE_LOCATION) }) {
                            Text(tr("دسترسی مکان برای قدرت سلول",
                                "Location permission for cell power",
                                "دەستڕاگەیشتنی شوێن"))
                        }
                    }
                    Text(tr("قدرت سلول یعنی چی؟\n1. قدرت آنتن سیم‌کارت تا دکل را نشان می‌دهد.\n2. عدد RSRP به صفر نزدیک‌تر باشد، آنتن بهتر است؛ مثلاً ‎-80‎ خوب و ‎-115‎ ضعیف است.\n3. گوشی را جابه‌جا کن؛ جایی که عدد بهتر و سرعت بالاتر است، بهترین نقطه است.\n4. حجم مصرف این جلسه یعنی همین تست چقدر اینترنت مصرف کرده.",
                        "Cell power: signal strength to the tower. RSRP closer to 0 is better (-80 good, -115 weak). Move the phone to find the best spot. Session data is what this test used.",
                        "هێزی سێڵ: هێزی ئانتێنە؛ ژمارەکە نزیکتر لە سفر بێت باشترە."),
                        fontSize = 11.5.sp, color = KurdColors.TextDim,
                        lineHeight = 17.sp)
                }
            }
        }
        item(key = "trend") {
            GlassCard(Modifier.fillMaxWidth().height(200.dp)) {
                Column(Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(tr("روند سرعت لحظه‌ای", "Live speed trend",
                            "ئاراستەی خێرایی زیندوو"), fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold, color = Color.White)
                        CompositionLocalProvider(
                            LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(if (avg > 0.0)
                                "AVG ${String.format(Locale.US, "%.1f", avg)} Mbps"
                                else "${samples.size} samples",
                                fontSize = 11.5.sp,
                                color = KurdColors.TextDim)
                        }
                    }
                    if (samples.isEmpty()) {
                        Box(Modifier.fillMaxWidth().weight(1f),
                            contentAlignment = Alignment.Center) {
                            Text(if (running)
                                tr("در حال ثبت اولین نمونه واقعی...",
                                    "Waiting for first real sample...",
                                    "چاوەڕێی یەکەم نمونە...")
                                else tr("برای شروع دکمهٔ «شروع» را بزن.",
                                    "Tap Start.", "دوگمەی دەستپێکردن دابگرە."),
                                fontSize = 12.5.sp,
                                color = KurdColors.TextDim)
                        }
                    } else {
                        val peakSample = maxOf(samples.maxOrNull() ?: 1.0, 1.0)
                        Canvas(Modifier.fillMaxWidth().weight(1f)) {
                            val w = size.width; val h = size.height
                            val count = samples.size
                            val slot = w / maxOf(count, 10).toFloat()
                            val barW = slot * 0.60f
                            val startX = w - count * slot
                            samples.forEachIndexed { idx, s ->
                                val frac = (s / peakSample).toFloat()
                                    .coerceIn(0.06f, 1f)
                                val bh = h * frac * 0.88f
                                val x = startX + idx * slot +
                                    (slot - barW) / 2f
                                drawRoundRect(
                                    brush = Brush.verticalGradient(
                                        listOf(lerp(accent,
                                            Color(0xFFFF5066), 0.30f),
                                            accent,
                                            lerp(accent, Color.Black,
                                                0.45f)),
                                        startY = h - bh, endY = h),
                                    topLeft = Offset(x, h - bh),
                                    size = Size(barW, bh),
                                    cornerRadius = CornerRadius(6f, 6f),
                                )
                            }
                            if (avg > 0.0) {
                                val ay = h - (avg / peakSample).toFloat()
                                    .coerceIn(0.05f, 0.95f) * h * 0.88f
                                drawLine(Color.White.copy(alpha = 0.28f),
                                    Offset(0f, ay), Offset(w, ay),
                                    strokeWidth = 2f,
                                    pathEffect = PathEffect.dashPathEffect(
                                        floatArrayOf(8f, 8f), 0f))
                            }
                        }
                    }
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
fun SignalFinderCard() {
    val accent = MaterialTheme.colorScheme.primary
    // v6.13.58: never auto-start on open.
    var running by remember { mutableStateOf(false) }
    var mbpsLive by remember { mutableStateOf(-1.0) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        while (running) {
            val measured = withContext(Dispatchers.IO) {
                try {
                    val c = URL("https://speed.cloudflare.com/__down?bytes=800000").openConnection() as HttpURLConnection
                    c.instanceFollowRedirects = true
                    c.connectTimeout = 3000; c.readTimeout = 4500
                    c.setRequestProperty("User-Agent", "KURD-VPN")
                    val t0 = System.nanoTime()
                    var got = 0L
                    c.inputStream.use { inp ->
                        val buf = ByteArray(16 * 1024)
                        while (running) { val n = inp.read(buf); if (n < 0) break; got += n }
                    }
                    c.disconnect()
                    val sec = (System.nanoTime() - t0) / 1e9
                    if (got > 25_000L && sec > 0.05) got * 8.0 / sec / 1e6 else -1.0
                } catch (e: CancellationException) { throw e }
                catch (_: Throwable) { -1.0 }
            }
            if (measured >= 0.0) mbpsLive = measured
            delay(350)
        }
    }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("سیگنال‌یاب سرعت اینترنت", "Internet speed finder", "دۆزەرەوەی خێرایی ئینتەرنێت"), fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
            KurdSpeedGauge(mbps = mbpsLive, running = running, accent = accent, sizeDp = 172.dp, displayText = if (mbpsLive < 0.0) "—" else null)
            KurdRedButton(if (running) tr("توقف", "Stop", "وەستان") else tr("شروع", "Start", "دەستپێکردن"), heightDp = 42.dp, accent = accent) { running = !running }
        }
    }
}

@Composable
private fun SignalStatTile(label: String, value: String, valueColor: Color, modifier: Modifier = Modifier, showDot: Boolean = false, icon: @Composable () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .height(74.dp)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(KurdColors.CardTop, KurdColors.CardBot)))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), KurdColors.BorderRose.copy(alpha = 0.28f), Color.White.copy(alpha = 0.06f))), shape)
            .padding(horizontal = 6.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            icon()
            Text(label, fontSize = 10.5.sp, color = KurdColors.TextDim, maxLines = 1)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (showDot) Box(Modifier.size(7.dp).clip(CircleShape).background(valueColor))
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(value, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = valueColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// ===========================================================================
// 4. «چرا وصل نمی‌شم؟» Screen (Screenshot 6 — ZERO Filter Check!)
// ===========================================================================

@Composable
fun WhyCantConnectScreen(accent: Color, back: () -> Unit, goHome: () -> Unit, openDetail: (String) -> Unit = {}) {
    val ctx = LocalContext.current
    val state by VpnState.state.collectAsState()
    val active by VpnState.activeMethod.collectAsState()
    val selectedPref = prefStr("selected_method", "masque")
    val live = state == ConnState.CONNECTED || state == ConnState.PROXY
    val methods = remember { connectableMethods() }

    val operators = listOf(
        "all" to tr("همه", "All", "هەموو"),
        "mci" to tr("همراه اول", "MCI", "هەمڕاه ئەوەل"),
        "irancell" to tr("ایرانسل", "Irancell", "ئێرانسل"),
        "rightel" to tr("رایتل", "Rightel", "ڕایتێل"),
        "wifi" to tr("وای‌فای", "Wi-Fi", "وای‌فای"),
    )

    val selectedOp = "all" // operator picker removed by order; always all, never shown
    var opMenuOpen by remember { mutableStateOf(false) }
    var protoMenuOpen by remember { mutableStateOf(false) }
    var targetId by remember { mutableStateOf(if (active.isNotBlank()) active else selectedPref.ifBlank { "masque" }) }
    val targetDef = remember(targetId) { Methods.byId(targetId) }
    var showGuide by remember { mutableStateOf(false) }
    if (showGuide) GuideDialog(targetDef) { showGuide = false }

    val whyScope = androidx.compose.runtime.rememberCoroutineScope()
    var profilerRunning by remember { mutableStateOf(false) }
    var profilerLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var checking by remember { mutableStateOf(false) }
    var issueText by remember { mutableStateOf("در حال بررسی اتصال و لاگ...") }
    var fixText by remember { mutableStateOf("منتظر پایان بررسی...") }
    var resultLines by remember { mutableStateOf<List<String>>(emptyList()) }

    suspend fun runDiagnostics() {
        checking = true
        val checks = mutableListOf<String>()
        var mainIssue = ""
        var mainFix = ""
        try {
            val directPing = NetTools.pingThroughSocks(0)
            checks += if (directPing > 0L) "اینترنت گوشی: فعال ($directPing ms)" else "اینترنت گوشی: بدون پاسخ"
            if (directPing <= 0L) {
                mainIssue = "اینترنت گوشی پاسخ نمی‌دهد."
                mainFix = "حالت پرواز را یک بار روشن و خاموش کن یا وای‌فای/داده را تغییر بده."
            }
            val pm = ctx.getSystemService(PowerManager::class.java)
            val ignoring = try { pm.isIgnoringBatteryOptimizations(ctx.packageName) } catch (_: Throwable) { true }
            checks += if (ignoring) "باتری: بدون محدودیت" else "باتری: بهینه‌سازی فعال است"
            if (mainIssue.isEmpty() && !ignoring) {
                mainIssue = "بهینه‌سازی باتری گوشی ممکن است VPN را قطع کند."
                mainFix = "در تنظیمات گوشی، باتری KURD VPN را روی «بدون محدودیت» بگذار."
            }
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val caps = try { cm.getNetworkCapabilities(cm.activeNetwork) } catch (_: Throwable) { null }
            val otherVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true && !live
            checks += if (otherVpn) "VPN دیگر: فعال است" else "VPN دیگر: غیرفعال"
            if (mainIssue.isEmpty() && otherVpn) {
                mainIssue = "یک فیلترشکن دیگر روی گوشی روشن است."
                mainFix = "فیلترشکن دیگر را خاموش کن و دوباره اتصال را بزن."
            }
            // Clock: TLS fails when phone time is far off.
            val autoTime = try { android.provider.Settings.Global
                .getInt(ctx.contentResolver,
                    android.provider.Settings.Global.AUTO_TIME, 1) == 1
            } catch (_: Throwable) { true }
            checks += if (autoTime) "عیب‌یاب ساعت گوشی: ساعت خودکار است"
                else "عیب‌یاب ساعت گوشی: خودکار نیست"
            if (!autoTime) {
                if (mainIssue.isEmpty()) {
                    mainIssue = "ساعت/تاریخ گوشی خودکار نیست؛ گواهی سرورها رد می‌شود."
                    mainFix = "1. تنظیمات گوشی ← تاریخ و ساعت\n2. «تنظیم خودکار» را روشن کن\n3. دوباره وصل شو."
                }
            }
            // Private DNS
            val pdns = try { android.provider.Settings.Global
                .getString(ctx.contentResolver, "private_dns_mode")
            } catch (_: Throwable) { null }
            checks += if (pdns == "hostname")
                "عیب‌یاب Private DNS: دستی روشن است"
                else "عیب‌یاب Private DNS: خودکار است"
            if (pdns == "hostname") {
                if (mainIssue.isEmpty()) {
                    mainIssue = "Private DNS دستی ممکن است DNS تونل را خراب کند."
                    mainFix = "1. تنظیمات گوشی ← شبکه ← Private DNS\n2. روی «خودکار» بگذار\n3. دوباره وصل شو."
                }
            }
            val freeMb = try { StatFs(ctx.filesDir.absolutePath).availableBytes / (1024 * 1024) } catch (_: Throwable) { -1L }
            if (freeMb >= 0L) checks += "حافظه آزاد: $freeMb MB"
            if (mainIssue.isEmpty() && freeMb in 0L..199L) {
                mainIssue = "فضای خالی گوشی کم است ($freeMb MB)."
                mainFix = "حداقل 200 MB فضا آزاد کن و دوباره امتحان کن."
            }
            val fullLog = LogStore.dump(method = targetDef.id)
            val findings = Diagnose.fromLog(fullLog, methodName(targetDef))
            if (findings.isNotEmpty()) {
                val f = findings.first()
                mainIssue = f.cause
                mainFix = f.fix
            }
            if (mainIssue.isEmpty()) {
                val opHint = "پروتکل فعلی را با دکمه اتصال مجدد یا پروتکل دیگری تست کن."
                mainIssue = if (live) "اتصال برقرار است و خطای فوری در لاگ دیده نشد." else "اینترنت گوشی سالم است ولی ${methodName(targetDef)} هنوز متصل نشده."
                mainFix = opHint
            }
            val last = TestHistory.latest(targetDef.id)
            checks += if (last != null) "آخرین تست ${methodName(targetDef)}: ${last.result}" else "برای ${methodName(targetDef)} هنوز تستی ثبت نشده."
        } catch (t: Throwable) {
            mainIssue = "خطا در بررسی: ${t.message ?: t.javaClass.simpleName}"
            mainFix = "دوباره بررسی را اجرا کن یا لاگ پروتکل را باز کن."
        }
        issueText = mainIssue
        fixText = mainFix
        resultLines = checks
        checking = false
    }

    LaunchedEffect(targetId, selectedOp) { runDiagnostics() }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        KurdPageHeader(
            title = tr("چرا وصل نمی‌شم؟", "Why can't I connect?", "بۆچی پەیوەست نابم؟"),
            accent = accent,
            onBack = back,
            showBack = true,
        )

        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "path") {
                // v6.13.58 (akma screenshot): GlassCard is a Box, so
                // direct children stacked on each other. One Column,
                // no emoji clutter, each step on its own line area.
                GlassCard(Modifier.fillMaxWidth()) {
                    val netOk = resultLines.any {
                        it.contains("اینترنت گوشی: فعال") }
                    val vpnOk = live
                    Column(Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(tr("مسیر ترافیک", "Traffic path",
                            "ڕێڕەوی ترافیک"),
                            fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            color = Color.White)
                        Row(Modifier.fillMaxWidth(),
                            horizontalArrangement =
                                Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            PathStep(tr("گوشی", "Phone", "مۆبایل"),
                                netOk || vpnOk)
                            Text("←", color = KurdColors.TextDim,
                                fontSize = 16.sp)
                            PathStep("VPN", vpnOk)
                            Text("←", color = KurdColors.TextDim,
                                fontSize = 16.sp)
                            PathStep(tr("اینترنت", "Internet",
                                "ئینتەرنێت"), vpnOk)
                        }
                        Text("1. " + if (vpnOk)
                            "مسیر کامل است: گوشی از VPN به اینترنت می‌رسد."
                            else if (netOk)
                            "اینترنت گوشی هست ولی VPN وصل نیست؛ " +
                                "قطع وسط راه همین‌جاست."
                            else
                            "اینترنت گوشی پاسخ نمی‌دهد؛ اول نت گوشی " +
                                "را درست کن.",
                            fontSize = 12.5.sp, color = KurdColors.TextDim,
                            lineHeight = 19.sp)
                    }
                }
            }
            item(key = "proto") {
                GlassCard(Modifier.fillMaxWidth()) {
                Box {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.05f))
                            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                            .clickable { protoMenuOpen = true }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(tr("پروتکل مورد بررسی: ", "Checking protocol: ", "پرۆتۆکۆڵ: ") + methodName(targetDef), fontSize = 12.sp, color = Color.White)
                        KurdIconChevronDown(KurdColors.TextDim, 14.dp)
                    }
                    DropdownMenu(expanded = protoMenuOpen, onDismissRequest = { protoMenuOpen = false }) {
                        methods.forEach { m ->
                            DropdownMenuItem(text = { Text(methodName(m)) }, onClick = { targetId = m.id; protoMenuOpen = false })
                        }
                    }
                }
                }
            }

            if (checking) {
                item(key = "prog") {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape), color = accent, trackColor = Color.White.copy(alpha = 0.10f))
                }
            }

            item(key = "step1") { DiagStepCard("1", tr("مشکل", "Issue", "کێشە"), issueText, accent) { KurdIconWarning(lerp(accent, Color(0xFFFF4D62), 0.3f), 19.dp) } }
            item(key = "step2") { DiagStepCard("2", tr("راه حل", "Solution", "چارەسەر"), fixText, accent) { KurdIconRefresh(lerp(accent, Color(0xFFFF4D62), 0.3f), 19.dp) } }
            item(key = "step3") {
                DiagStepCard(
                    "3",
                    tr("نتیجه", "Result", "ئەنجام"),
                    if (resultLines.isEmpty()) tr("در حال دریافت نتایج...", "Gathering checks...", "کۆدەکرێتەوە...")
                    else resultLines.mapIndexed { idx, s -> "${idx + 1}. $s" }.joinToString("\n"),
                    accent,
                ) { KurdIconCheckCircle(lerp(accent, Color(0xFFFF4D62), 0.3f), 19.dp) }
            }

            item(key = "profiler") {
                GlassCard(Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("بررسی شبکه", "Network check", "پشکنینی تۆڕ"),
                                Modifier.weight(1f), fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold, color = Color.White)
                            SectionHelpChipCombined(listOf("profiler", "why"))
                        }
                        KurdDarkButton(
                            if (profilerRunning) tr("در حال بررسی شبکه…", "Checking network…", "دەپشکنرێت…")
                            else tr("بررسی شبکه", "Check network", "پشکنینی تۆڕ"),
                            Modifier.fillMaxWidth(), 46.dp,
                        ) {
                            if (!profilerRunning) {
                                profilerRunning = true
                                whyScope.launch {
                                    profilerLines = try {
                                        withContext(Dispatchers.IO) {
                                            NetworkProfiler.run()
                                        }
                                    } catch (t: Throwable) {
                                        listOf("1. بررسی شبکه نشد: ${t.message ?: t.javaClass.simpleName}")
                                    }
                                    profilerRunning = false
                                }
                            }
                        }
                        profilerLines.forEach { line ->
                            Text(line, fontSize = 12.5.sp,
                                color = Color.White.copy(alpha = 0.90f),
                                lineHeight = 19.sp)
                        }
                    }
                }
            }
            item(key = "diagActions") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    KurdDarkButton(tr("تنظیمات پروتکل", "Protocol settings", "ڕێکخستنی پرۆتۆکۆڵ"), Modifier.weight(1f), 46.dp) { openDetail(targetDef.id) }
                    KurdDarkButton(tr("راهنما", "Guide", "ڕێنمایی"), Modifier.weight(1f), 46.dp) { showGuide = true }
                }
            }
            // v6.13.58: retry lives INSIDE the scroll list (last
            // item) so it never covers/clips the result card.
            item(key = "retry") {
                KurdRedButton(
                    text = tr("تلاش برای اتصال مجدد",
                        "Try reconnecting", "هەوڵدانەوە بۆ پەیوەندی"),
                    heightDp = 50.dp,
                    accent = accent,
                    leadingIcon = { KurdIconRefresh(
                        if (isLightColor(accent)) Color(0xFF141414)
                        else Color.White, 18.dp) },
                ) {
                    Prefs.setSelectedMethod(targetDef.id)
                    ConnectionController.start(targetDef.id, Prefs.country)
                    goHome()
                }
            }
            item(key = "sp") { Spacer(Modifier.height(16.dp)) }
        }
    }
}

/** One traffic-path step: name + honest ok/cut state, no emoji. */
@Composable
private fun PathStep(label: String, ok: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label,
            color = if (ok) Color(0xFF2ECC71) else Color(0xFFFF5066),
            fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(if (ok) tr("سالم", "OK", "ساغ")
            else tr("قطع", "Cut", "پچڕاو"),
            color = KurdColors.TextDim, fontSize = 10.5.sp, maxLines = 1)
    }
}

@Composable
private fun DiagStepCard(number: String, title: String, body: String, accent: Color, icon: @Composable () -> Unit) {
    GlassCard(Modifier.fillMaxWidth(), horizontalPaddingDp = 14.dp, verticalPaddingDp = 13.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            Box(
                Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF2B0A10))
                    .border(1.3.dp, lerp(accent, Color.White, 0.25f).copy(alpha = 0.78f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(number, fontSize = 13.5.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(body, fontSize = 12.5.sp, color = KurdColors.TextDim, lineHeight = 18.sp)
            }
            KurdSmallIconBadge(40.dp, accent) { icon() }
        }
    }
}
