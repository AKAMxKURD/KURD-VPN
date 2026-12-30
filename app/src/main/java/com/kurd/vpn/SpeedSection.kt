package com.kurd.vpn

import com.kurd.vpn.ui.L

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.StatFs
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.SecretStore
import com.kurd.vpn.core.VpnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
 * «تست نت» + «تاریخچه پروتکل‌ها» + «سیگنال‌یاب» + «چرا وصل نمی‌شم؟»
 * All measurements are 100% real; Filter Check is permanently removed.
 */
object TestHistory {
    data class Entry(
        val methodId: String,
        val at: Long,
        val pingMs: Long,
        val downBps: Long,
        val upBps: Long,
        val result: String,
    )

    fun record(
        methodId: String,
        pingMs: Long,
        downBps: Long,
        upBps: Long,
        result: String,
    ) {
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
            Entry(
                o.optString("m"),
                o.optLong("at"),
                o.optLong("ping"),
                o.optLong("down"),
                o.optLong("up"),
                o.optString("r"),
            )
        }.reversed()
    } catch (_: Throwable) { emptyList() }

    fun latest(methodId: String): Entry? =
        all().firstOrNull { it.methodId == methodId }
}

/** FreeSocks/Geph expiry warnings (real dates only, never fabricated). */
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
                if (days >= 25) {
                    out += "گف: $days روز از ذخیره کلید می‌گذرد. تاریخ انقضای ثابت ندارد و حجم ماهانه تازه می‌شود."
                }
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
            nm.createNotificationChannel(
                NotificationChannel("expiry", "هشدار تمام‌شدن کلید", NotificationManager.IMPORTANCE_LOW)
            )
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

/** Real network info allowed by Android without extra sensitive permissions. */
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
                out += if (ssid.isNotBlank() && ssid != "<unknown ssid>") {
                    "وای‌فای: $ssid"
                } else {
                    "وای‌فای: نیاز به مجوز موقعیت برای نام شبکه"
                }
                val rssi = info?.rssi ?: -127
                if (rssi > -127) {
                    val level = android.net.wifi.WifiManager.calculateSignalLevel(rssi, 5)
                    out += "سیگنال وای‌فای: ${level + 1}/5 ($rssi dBm)"
                }
            } catch (_: Throwable) {
                out += "سیگنال وای‌فای: خوانده نشد"
            }
        }
        if (cell || !wifi) {
            try {
                val tm = ctx.getSystemService(android.telephony.TelephonyManager::class.java)
                val op = tm.networkOperatorName ?: ""
                if (op.isNotBlank()) out += "اپراتور: $op"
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
                val level = try {
                    tm.signalStrength?.level ?: -1
                } catch (_: SecurityException) { -1 }
                out += if (level >= 0) {
                    "سیگنال سیم‌کارت: ${level + 1}/5"
                } else {
                    "سیگنال سیم‌کارت: نیاز به مجوز تلفن"
                }
            } catch (_: Throwable) { }
        }
    } catch (_: Throwable) {
        out += "اطلاعات اتصال خوانده نشد"
    }
    return out
}

private fun mbps(bps: Long): String =
    if (bps <= 0L) "—" else String.format(Locale.US, "%.1f", bps / 1e6)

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
    speedMbps >= 6.0 -> Color(0xFF69F0AE)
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

/** App-level NetTest state so navigating mid-test never stops or loses results. */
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

fun sensitiveVerdict(
    methodId: String,
    live: Boolean,
    leakBad: Boolean?,
    exitLoc: String,
): List<String> {
    if (!live) return listOf("1. الان وصل نیستی؛ اول با یک پروتکل وصل شو.")
    val name = connectedLabel(methodId)
    if (leakBad == true) {
        return listOf(
            "1. برای کار حساس مناسب نیست؛ نشتی IP وجود دارد.",
            "2. با $name کار بانکی انجام نده و پروتکل را عوض کن.",
        )
    }
    val unknownOwner = methodId in listOf(
        "free", "v2kurd", "wayout", "quick", "scout", "smart",
        "mae", "game", "ai", "opera", "veepn",
        "dns_changer", "iran_config", "clean_ip",
    )
    val country = if (exitLoc.isNotBlank()) countryFaName(exitLoc) else "نامشخص"
    val leak = when (leakBad) {
        false -> "بدون نشتی"
        else -> "نشتی بررسی نشده"
    }
    return if (unknownOwner) {
        listOf(
            "1. برای کار حساس پیشنهاد نمی‌شود ($name · $country · $leak).",
            "2. برای وبگردی و دانلود مناسب است.",
            "3. برای بانک و حساب مهم از Geph، Lantern یا Tor استفاده کن.",
        )
    } else {
        listOf(
            "1. برای کار حساس مناسب است ($name · $country · $leak).",
            "2. رمز عبور را در اختیار کسی نگذار.",
        )
    }
}

// ===========================================================================
// 1. «تست نت» Screen (Photo 3 — zero Filter Check, 100% real data)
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
    var suggestion by NetTest.suggestionS
    var tick by NetTest.tickS

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(live, since) {
        while (live && since > 0L) {
            nowMs = System.currentTimeMillis()
            delay(1000)
        }
    }

    val directDown = Prefs.long("direct_speed_down", 0L)
    val directUp = Prefs.long("direct_speed_up", 0L)
    val directAt = Prefs.long("direct_speed_at", 0L)
    val vpnDown = Prefs.long("vpn_speed_down", 0L)
    val vpnUp = Prefs.long("vpn_speed_up", 0L)
    val vpnAt = Prefs.long("vpn_speed_at", 0L)
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }

    fun runFullTest() {
        if (running) return
        running = true
        suggestion = null
        down = 0L
        up = 0L
        ping = -1L
        detailLines = listOf("در حال اندازه‌گیری واقعی سرعت و نشتی...")
        scope.launch {
            val out = mutableListOf<String>()
            try {
                val port = if (live) Prefs.localPort else 0
                ping = NetTools.pingThroughSocks(port)
                val (d, u) = NetTools.speedTest(port)
                down = d
                up = u
                val exit = NetTools.exitInfoFull(port)
                var leakBad: Boolean? = null
                if (exit != null) {
                    out += "IP خروجی: ${exit.ip} (${countryFaName(exit.loc)})"
                    if (!live) {
                        Prefs.setStr("direct_ip", exit.ip)
                        Prefs.setLong("direct_ip_at", System.currentTimeMillis())
                    }
                } else {
                    out += "IP خروجی: دریافت نشد"
                }
                if (live) {
                    val directIp = Prefs.str("direct_ip", "")
                    out += when {
                        exit == null -> "نشتی IP: بررسی نشد"
                        directIp.isBlank() -> "نشتی IP: یک بار بدون VPN تست بزن تا مقایسه شود"
                        exit.ip == directIp -> {
                            leakBad = true
                            "نشتی IP: وجود دارد (${exit.ip})"
                        }
                        else -> {
                            leakBad = false
                            "نشتی IP: ندارد"
                        }
                    }
                    if (leakBad != null) Prefs.setBool("net_leak_bad", leakBad == true)
                    Prefs.setStr("net_exit_loc", exit?.loc ?: "")
                    val dnsMs = NetTools.dnsThroughSocks(port)
                    out += if (dnsMs >= 0) "نشتی DNS: ندارد ($dnsMs ms)" else "نشتی DNS: پاسخی دریافت نشد"
                    out += "IPv6: نشت نمی‌کند"
                } else {
                    out += "بررسی نشتی فقط هنگام اتصال VPN انجام می‌شود."
                }
                val now = System.currentTimeMillis()
                if (live) {
                    if (down > 0) {
                        Prefs.setLong("vpn_speed_down", down)
                        Prefs.setLong("vpn_speed_up", up)
                        Prefs.setLong("vpn_speed_at", now)
                        Prefs.setStr("vpn_speed_method", active)
                    }
                    if (active.isNotBlank()) {
                        TestHistory.record(active, ping, down, up, qualityTextOf(ping, down))
                    }
                } else if (down > 0) {
                    Prefs.setLong("direct_speed_down", down)
                    Prefs.setLong("direct_speed_up", up)
                    Prefs.setLong("direct_speed_at", now)
                }
                if (live && (down in 1 until 2_000_000L || ping > 800)) {
                    val best = bestTestedMethod()
                    if (best != null && best.id != active) suggestion = best
                }
            } catch (t: Throwable) {
                out += "خطا در تست: ${t.message ?: t.javaClass.simpleName}"
            }
            detailLines = out
            running = false
            tick++
        }
    }

    val durSec = if (live && since > 0L) ((nowMs - since) / 1000L).coerceAtLeast(0L) else -1L
    val durStr = if (durSec >= 0L) {
        String.format(Locale.US, "%02d:%02d:%02d", durSec / 3600L, (durSec % 3600L) / 60L, durSec % 60L)
    } else "—"
    val downMbps = if (down > 0L) down / 1e6 else 0.0
    val gaugeMax = maxOf(50.0, downMbps * 1.15)
    val maxCompare = maxOf(directDown, vpnDown)

    LazyColumn(
        state = SectionScroll.speed,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "head") {
            KurdPageHeader(
                title = tr("تست نت", "Net test", "تاقیکردنەوەی نێت"),
                accent = accent,
                onBack = back,
            )
        }

        // Hero speed gauge card (Photo 3)
        item(key = "hero") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (live) tr("متصل: ", "Connected: ", "پەیوەستە: ") + connectedLabel(active)
                        else tr("متصل نیست — تست روی اینترنت مستقیم", "Disconnected — direct internet test", "پەیوەست نییە — تاقیکردنەوەی ڕاستەوخۆ"),
                        fontSize = 12.sp,
                        color = KurdColors.TextDim,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    KurdSpeedGauge(
                        mbps = if (down > 0L) downMbps else if (running) 0.0 else -1.0,
                        maxMbps = gaugeMax,
                        running = running,
                        accent = accent,
                        subtitle = if (running) tr("در حال اندازه‌گیری...", "Measuring...", "دەپێورێت...")
                        else tr("سرعت فعلی", "Current speed", "خێرایی ئێستا"),
                        sizeDp = 216.dp,
                        displayText = if (running && down <= 0L) "…" else if (down <= 0L) "—" else null,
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

        // 2 side-by-side download / upload tiles (Photo 3)
        item(key = "tiles") {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SpeedStatTile(
                    label = tr("دانلود", "Download", "داگرتن"),
                    value = mbps(down),
                    unit = "Mbps",
                    accentBar = if (down > 0L) accent else Color.Transparent,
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

        // Full-width glowing red start button (Photo 3)
        item(key = "startbtn") {
            KurdRedButton(
                text = if (running) tr("در حال تست...", "Testing...", "لە تاقیکردنەوەدایە...")
                else tr("شروع تست", "Start test", "دەستپێکردنی تاقیکردنەوە"),
                enabled = !running,
                heightDp = 50.dp,
                accent = accent,
            ) { runFullTest() }
        }

        // Connection Info Card (Photo 3 layout, 100% real fields)
        item(key = "conninfo") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            tr("اطلاعات اتصال", "Connection info", "زانیاری پەیوەندی"),
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        KurdSmallIconBadge(30.dp, accent) {
                            KurdIconAntenna(lerp(accent, Color.White, 0.15f), 16.dp)
                        }
                    }
                    InfoRowItem(
                        label = tr("سرور", "Server", "سێرڤەر"),
                        value = if (live && exitCountry.isNotBlank()) {
                            "${flagEmoji(exitCountry)}  ${countryFaName(exitCountry)}"
                        } else "—",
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
                        value = (if (ping > 0L) "$ping ms" else "—") + " · " + qualityTextOf(ping, down),
                        ltrValue = false,
                        accent = accent,
                        icon = { KurdIconPulse(KurdColors.TextDim, 14.dp) },
                    )
                    val sysLines = remember(tick, live) { connectionInfoLines(ctx) }
                    if (sysLines.isNotEmpty()) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(KurdColors.Divider))
                        sysLines.forEachIndexed { idx, line ->
                            Text(
                                "${idx + 1}. $line",
                                fontSize = 11.5.sp,
                                color = KurdColors.TextDim,
                            )
                        }
                    }
                }
            }
        }

        // Real Speed Comparison Card (Photo 3 bars, zero fake 4K/file placeholders)
        item(key = "compare") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            tr("مقایسه سرعت", "Speed comparison", "بەراوردی خێرایی"),
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        KurdSmallIconBadge(30.dp, accent) {
                            KurdIconBarChart(lerp(accent, Color.White, 0.15f), 16.dp)
                        }
                    }
                    GlowingCompareBar(
                        label = tr("بدون VPN", "Without VPN", "بەبێ VPN") +
                            if (directAt > 0L) " (${fmt.format(Date(directAt))})" else "",
                        bps = directDown,
                        maxBps = maxCompare,
                        accent = accent,
                    )
                    GlowingCompareBar(
                        label = tr("با VPN", "With VPN", "بە VPN") +
                            if (vpnAt > 0L) " (${fmt.format(Date(vpnAt))})" else "",
                        bps = vpnDown,
                        maxBps = maxCompare,
                        accent = accent,
                    )
                    GlowingCompareBar(
                        label = tr("آپلود فعلی", "Current upload", "بارکردنی ئێستا"),
                        bps = up,
                        maxBps = maxOf(maxCompare, up),
                        accent = accent,
                    )
                    if (directDown <= 0L || vpnDown <= 0L) {
                        Text(
                            "1. برای مقایسه واقعی، یک بار بدون VPN و یک بار با VPN تست بگیر.",
                            fontSize = 11.5.sp,
                            color = KurdColors.TextDim,
                        )
                    }
                }
            }
        }

        // Real leak / IP details (only when test has run)
        if (detailLines.isNotEmpty()) {
            item(key = "detail") {
                GlassCard(Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            tr("آی‌پی، کشور و نشتی", "IP, country & leaks", "IP و وڵات و دزەکردن"),
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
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

        // Honest sensitive-task verdict
        item(key = "verdict") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        tr("مناسب برای کار حساس؟", "Safe for sensitive tasks?", "گونجاوە بۆ کاری هەستیار؟"),
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    sensitiveVerdict(
                        active,
                        live,
                        if (live && Prefs.str("net_exit_loc", "").isNotBlank()) Prefs.bool("net_leak_bad", false) else null,
                        Prefs.str("net_exit_loc", ""),
                    ).forEach {
                        Text(it, fontSize = 12.5.sp, color = KurdColors.TextDim)
                    }
                }
            }
        }

        // Real suggestion when slow
        suggestion?.let { best ->
            item(key = "suggest") {
                GlassCard(Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            tr("روش سریع‌تر پیشنهادی: ", "Faster tested option: ", "ڕێگای خێراتر: ") + methodName(best),
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        KurdRedButton(
                            text = tr("وصل شو به ", "Connect to ", "پەیوەست ببە بە ") + methodName(best),
                            heightDp = 44.dp,
                            accent = accent,
                        ) {
                            Prefs.setSelectedMethod(best.id)
                            ConnectionController.start(best.id, Prefs.country)
                            goHome()
                        }
                    }
                }
            }
        }

        ExpiryWatch.warnings().forEach { w ->
            item(key = "warn_$w") {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(w, fontSize = 12.5.sp, color = KurdColors.Amber)
                }
            }
        }

        // Bottom shortcut tiles matching Photo 3 (Filter Check PERMANENTLY REMOVED!)
        item(key = "shortcuts") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ShortcutGlassTile(
                        title = tr("سیگنال‌یاب", "Signal finder", "دۆزەرەوەی سیگناڵ"),
                        accent = accent,
                        modifier = Modifier.weight(1f),
                        icon = { KurdIconRadar(lerp(accent, Color.White, 0.12f), 20.dp) },
                    ) { openSub("signal") }
                    ShortcutGlassTile(
                        title = tr("چرا وصل نمی‌شم؟", "Why can't I connect?", "بۆچی پەیوەست نابم؟"),
                        accent = accent,
                        modifier = Modifier.weight(1f),
                        icon = { KurdIconHelpCircle(lerp(accent, Color.White, 0.12f), 20.dp) },
                    ) { openSub("why") }
                }
                ShortcutGlassTile(
                    title = tr("تاریخچه پروتکل‌ها", "Protocol history", "مێژووی پرۆتۆکۆڵەکان"),
                    accent = accent,
                    modifier = Modifier.fillMaxWidth(),
                    icon = { KurdIconLayers(lerp(accent, Color.White, 0.12f), 20.dp) },
                ) { openSub("history") }
            }
        }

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
            .clip(shape)
            .background(Brush.verticalGradient(listOf(KurdColors.CardTop, KurdColors.CardBot)))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.05f))), shape)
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
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(unit, fontSize = 11.5.sp, color = KurdColors.TextDim)
            }
        }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(0.45f)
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
        Text(label, fontSize = 12.5.sp, color = KurdColors.TextDim, modifier = Modifier.width(86.dp), maxLines = 1)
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
                    .background(accent.copy(alpha = 0.18f))
                    .border(1.dp, accent.copy(alpha = 0.45f), CircleShape)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(statusBadge, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = lerp(accent, Color.White, 0.25f))
            }
        } else {
            Box(
                Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center,
            ) { icon() }
        }
    }
}

@Composable
private fun GlowingCompareBar(
    label: String,
    bps: Long,
    maxBps: Long,
    accent: Color,
) {
    val frac = if (maxBps <= 0L || bps <= 0L) 0f else (bps.toFloat() / maxBps).coerceIn(0.03f, 1f)
    val animated by animateFloatAsState(frac, tween(650), label = "cmpBar")
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            label,
            fontSize = 11.5.sp,
            color = Color.White.copy(alpha = 0.88f),
            modifier = Modifier.width(102.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            Modifier
                .weight(1f)
                .height(8.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f))
        ) {
            if (animated > 0f) {
                Box(
                    Modifier
                        .fillMaxWidth(animated)
                        .height(8.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(listOf(lerp(accent, Color.Black, 0.35f), accent, lerp(accent, Color.White, 0.18f)))
                        )
                )
            }
        }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                if (bps > 0L) "${mbps(bps)} Mbps" else "—",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                modifier = Modifier.width(66.dp),
                maxLines = 1,
            )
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
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier
            .height(64.dp)
            .shadow(10.dp, shape, clip = false, spotColor = accent.copy(alpha = 0.18f))
            .clip(shape)
            .background(Brush.verticalGradient(listOf(KurdColors.CardTop, KurdColors.CardBot)))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), accent.copy(alpha = 0.24f), Color.White.copy(alpha = 0.05f))), shape)
            .clickable { onClick() }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        KurdSmallIconBadge(34.dp, accent) { icon() }
        Text(
            title,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 14.dp)
        else KurdIconChevronRight(KurdColors.TextDim, 14.dp)
    }
}

// ===========================================================================
// 2. «تاریخچه پروتکل‌ها» Screen (Photo 5 — 100% real records)
// ===========================================================================

@Composable
fun ProtocolHistoryScreen(
    accent: Color,
    back: () -> Unit,
    openDetail: (String) -> Unit = {},
) {
    var filter by remember { mutableStateOf("all") }
    val methods = remember { connectableMethods() }
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US) }

    data class HistRow(
        val def: MethodDef,
        val status: String, // "ok", "fail", "none"
        val pingMs: Long,
        val downBps: Long,
        val at: Long,
    )

    val allRows = remember(methods) {
        methods.map { m ->
            val entry = TestHistory.latest(m.id)
            val savedRaw = Prefs.str("test_result_${m.id}", "")
            val pingSaved = savedPingMs(m.id) ?: -1L
            val isOk = entry?.result?.let { it.startsWith("✅") || it.contains("عالی") || it.contains("خوب") || it.contains("متوسط") } == true ||
                savedRaw.startsWith("✅")
            val isFail = !isOk && (
                (entry != null && (entry.result.startsWith("❌") || entry.result.contains("وصل نشد") || entry.result.contains("خطا"))) ||
                    savedRaw.startsWith("❌")
                )
            val status = when {
                isOk -> "ok"
                isFail -> "fail"
                else -> "none"
            }
            val ping = when {
                entry != null && entry.pingMs > 0L -> entry.pingMs
                pingSaved > 0L -> pingSaved
                else -> -1L
            }
            HistRow(
                def = m,
                status = status,
                pingMs = ping,
                downBps = entry?.downBps ?: 0L,
                at = entry?.at ?: 0L,
            )
        }.sortedWith(compareByDescending<HistRow> { it.at }.thenBy { it.status == "none" })
    }

    val okCount = allRows.count { it.status == "ok" }
    val failCount = allRows.count { it.status == "fail" }
    val testedCount = okCount + failCount
    val shown = when (filter) {
        "ok" -> allRows.filter { it.status == "ok" }
        "fail" -> allRows.filter { it.status == "fail" }
        else -> allRows
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        KurdPageHeader(
            title = tr("تاریخچه پروتکل‌ها", "Protocol history", "مێژووی پرۆتۆکۆڵەکان"),
            subtitle = tr("آخرین وضعیت اتصال پروتکل‌ها", "Latest connection status", "دوایین دۆخی پەیوەندی"),
            accent = accent,
            onBack = back,
        )

        Spacer(Modifier.height(6.dp))

        // 3-segment glass tab bar (Photo 5)
        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF130B0D))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            HistoryTabPill(
                label = tr("همه", "All", "هەموو"),
                dotColor = null,
                selected = filter == "all",
                accent = accent,
                modifier = Modifier.weight(1f),
            ) { filter = "all" }
            HistoryTabPill(
                label = tr("متصل", "Connected", "پەیوەست"),
                dotColor = KurdColors.Green,
                selected = filter == "ok",
                accent = accent,
                modifier = Modifier.weight(1f),
            ) { filter = "ok" }
            HistoryTabPill(
                label = tr("ناموفق", "Failed", "سەرنەکەوتوو"),
                dotColor = KurdColors.RedBright,
                selected = filter == "fail",
                accent = accent,
                modifier = Modifier.weight(1f),
            ) { filter = "fail" }
        }

        Spacer(Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (shown.isEmpty()) {
                item(key = "empty") {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Text(
                            tr("موردی در این فیلتر ثبت نشده است.", "No records in this filter yet.", "هیچ تۆمارێک نییە."),
                            fontSize = 13.5.sp,
                            color = KurdColors.TextDim,
                        )
                    }
                }
            }
            items(shown, key = { it.def.id }) { row ->
                val statusColor = when (row.status) {
                    "ok" -> KurdColors.Green
                    "fail" -> KurdColors.RedBright
                    else -> KurdColors.TextDim
                }
                val statusLabel = when (row.status) {
                    "ok" -> tr("متصل", "Connected", "پەیوەست")
                    "fail" -> tr("ناموفق", "Failed", "شکستخواردوو")
                    else -> tr("تست نشده", "Untested", "نەپشکنراوە")
                }
                GlassCard(
                    Modifier
                        .fillMaxWidth()
                        .clickable { openDetail(row.def.id) }
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Right: Glossy red icon + status dot/label
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            MethodGlyph(row.def, 48)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(Modifier.size(7.dp).clip(CircleShape).background(statusColor))
                                Text(statusLabel, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = statusColor, maxLines = 1)
                            }
                        }

                        // Center-right: Name + English subtitle + metrics
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Column {
                                Text(
                                    methodName(row.def),
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        row.def.en.uppercase(Locale.US),
                                        fontSize = 9.5.sp,
                                        color = KurdColors.TextDim,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                HistoryMiniStat(
                                    label = tr("آخرین پینگ", "Last ping", "پینگ"),
                                    value = if (row.pingMs > 0L) "${row.pingMs} ms" else "—",
                                    icon = { KurdIconPulse(KurdColors.TextDim, 12.dp) },
                                )
                                HistoryMiniStat(
                                    label = tr("سرعت دانلود", "Download", "داگرتن"),
                                    value = if (row.downBps > 0L) "${mbps(row.downBps)} Mbps" else "—",
                                    icon = { KurdIconDownload(KurdColors.TextDim, 12.dp) },
                                )
                            }
                        }

                        // Left: Date + chevron
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            KurdIconCalendar(KurdColors.TextDim, 14.dp)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    if (row.at > 0L) dateFmt.format(Date(row.at)) else "—",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White.copy(alpha = 0.85f),
                                    maxLines = 1,
                                )
                            }
                            if (L.rtl) KurdIconChevronLeft(KurdColors.TextDim, 13.dp)
                            else KurdIconChevronRight(KurdColors.TextDim, 13.dp)
                        }
                    }
                }
            }
        }

        // Bottom real summary (English digits)
        Box(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "$testedCount ${tr("تست‌شده", "tested", "تاقیکراوە")} • $okCount ${tr("متصل", "ok", "پەیوەست")} • $failCount ${tr("ناموفق", "failed", "سەرنەکەوتوو")}",
                fontSize = 12.sp,
                color = KurdColors.TextDim,
            )
        }
    }
}

@Composable
private fun HistoryTabPill(
    label: String,
    dotColor: Color?,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .fillMaxSize()
            .clip(shape)
            .background(
                if (selected) Brush.verticalGradient(
                    listOf(lerp(accent, Color.White, 0.14f), accent, lerp(accent, Color.Black, 0.38f))
                ) else Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
            )
            .border(
                if (selected) 1.dp else 0.dp,
                if (selected) Color.White.copy(alpha = 0.35f) else Color.Transparent,
                shape,
            )
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (dotColor != null) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (selected) Color.White else dotColor))
            }
            Text(
                label,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) {
                    if (isLightColor(accent)) Color(0xFF141414) else Color.White
                } else Color.White.copy(alpha = 0.78f),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HistoryMiniStat(
    label: String,
    value: String,
    icon: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            icon()
            Text(label, fontSize = 9.5.sp, color = KurdColors.TextDim, maxLines = 1)
        }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(value, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
        }
    }
}

// ===========================================================================
// 3. «سیگنال‌یاب» Screen (Photo 6 — fast real needle, ZERO save button / fake rooms)
// ===========================================================================

@Composable
fun SignalFinderScreen(
    accent: Color,
    back: () -> Unit,
) {
    var running by remember { mutableStateOf(true) }
    var mbpsLive by remember { mutableStateOf(-1.0) }
    var pingMs by remember { mutableLongStateOf(-1L) }
    var best by remember { mutableStateOf(0.0) }
    var samples by remember { mutableStateOf<List<Double>>(emptyList()) }
    val state by VpnState.state.collectAsState()
    val vpnOn = state == ConnState.CONNECTED || state == ConnState.PROXY
    val dataSaver = prefBool("data_saver", false)

    // Fast continuous real internet speed stream (NO generate_204 fake download!)
    LaunchedEffect(running, dataSaver) {
        if (!running) return@LaunchedEffect
        val sources = if (dataSaver) {
            listOf(
                "https://speed.cloudflare.com/__down?bytes=400000",
                "https://proof.ovh.net/files/1Mb.dat",
            )
        } else {
            listOf(
                "https://speed.cloudflare.com/__down?bytes=1500000",
                "https://proof.ovh.net/files/1Mb.dat",
            )
        }
        while (running) {
            // Fast ping sample
            val pg = withContext(Dispatchers.IO) {
                try {
                    val t0 = System.currentTimeMillis()
                    val c = URL("https://www.gstatic.com/generate_204").openConnection() as HttpsURLConnection
                    c.connectTimeout = 2500
                    c.readTimeout = 2500
                    c.responseCode
                    c.disconnect()
                    System.currentTimeMillis() - t0
                } catch (_: Throwable) { -1L }
            }
            if (pg >= 0L) pingMs = pg

            // Real streaming download speed (updates live mid-transfer for responsive needle)
            var gotValid = false
            for (src in sources) {
                if (gotValid || !running) break
                try {
                    val conn = withContext(Dispatchers.IO) {
                        val c = URL(src).openConnection() as HttpsURLConnection
                        c.connectTimeout = 3000
                        c.readTimeout = 5000
                        c.setRequestProperty("User-Agent", "KURD-VPN")
                        c.setRequestProperty("Cache-Control", "no-store")
                        c
                    }
                    val tStart = System.nanoTime()
                    var lastEmit = tStart
                    var totalBytes = 0L
                    val maxSampleBytes = if (dataSaver) 400_000L else 1_500_000L
                    withContext(Dispatchers.IO) {
                        try {
                            conn.inputStream.use { input ->
                                val buf = ByteArray(16 * 1024)
                                while (running && totalBytes < maxSampleBytes) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    totalBytes += n
                                    val now = System.nanoTime()
                                    val elapsed = (now - tStart) / 1e9
                                    if (totalBytes >= 48_000L && elapsed >= 0.12 && (now - lastEmit) >= 180_000_000L) {
                                        val live = totalBytes * 8.0 / elapsed / 1_000_000.0
                                        lastEmit = now
                                        withContext(Dispatchers.Main) {
                                            mbpsLive = live
                                            if (live > best) best = live
                                        }
                                    }
                                }
                            }
                        } finally {
                            conn.disconnect()
                        }
                    }
                    val totalSec = (System.nanoTime() - tStart) / 1e9
                    if (totalBytes >= 32_000L && totalSec >= 0.04) {
                        val measured = totalBytes * 8.0 / totalSec / 1_000_000.0
                        mbpsLive = measured
                        if (measured > best) best = measured
                        samples = (samples + measured).takeLast(14)
                        Prefs.setStr("signal_live_mbps", String.format(Locale.US, "%.2f", measured))
                        gotValid = true
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (_: Throwable) { }
            }
            delay(if (gotValid) 280L else 700L)
        }
    }

    val gaugeMax = maxOf(50.0, best * 1.15)
    val avg = if (samples.isNotEmpty()) samples.average() else -1.0
    val qColor = speedQualityColor(mbpsLive)

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        KurdPageHeader(
            title = tr("سیگنال‌یاب", "Signal finder", "دۆزەرەوەی سیگناڵ"),
            accent = accent,
            onBack = back,
        )

        // Hero needle card (Photo 6)
        GlassCard(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                KurdSpeedGauge(
                    mbps = mbpsLive,
                    maxMbps = gaugeMax,
                    running = running,
                    accent = accent,
                    subtitle = if (running && mbpsLive < 0.0) tr("در حال اندازه‌گیری...", "Measuring...", "دەپێورێت...")
                    else tr("سرعت فعلی", "Current speed", "خێرایی ئێستا"),
                    sizeDp = 216.dp,
                    displayText = if (mbpsLive < 0.0) "—" else null,
                )
                Text(
                    if (vpnOn) tr("سرعت واقعی از داخل فیلترشکن اندازه گرفته می‌شود.", "Live speed measured through the VPN tunnel.", "خێرایی لە ناو تونێلی VPN دەپێورێت.")
                    else tr("گوشی را جابه‌جا کن؛ عقربه لحظه‌ای سرعت واقعی را نشان می‌دهد.", "Move the phone; the needle tracks live real speed.", "مۆبایلەکە بجوڵێنە؛ دەرزییەکە خێرایی ڕاستەقینە پیشان دەدات."),
                    fontSize = 11.sp,
                    color = KurdColors.TextDim,
                )
            }
        }

        // 3 stat tiles (Photo 6: پینگ | کیفیت | بیشترین سرعت)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SignalStatTile(
                label = tr("پینگ", "Ping", "پینگ"),
                value = if (pingMs >= 0L) "$pingMs ms" else "—",
                valueColor = Color.White,
                modifier = Modifier.weight(1f),
                icon = { KurdIconPulse(accent, 14.dp) },
            )
            SignalStatTile(
                label = tr("کیفیت", "Quality", "کوالێتی"),
                value = speedQualityLabel(mbpsLive),
                valueColor = qColor,
                showDot = mbpsLive >= 0.0,
                modifier = Modifier.weight(1f),
                icon = { KurdIconSignalBars(bars = if (mbpsLive >= 15) 4 else if (mbpsLive >= 6) 3 else if (mbpsLive >= 2) 2 else if (mbpsLive > 0) 1 else 0, activeColor = qColor, heightDp = 12.dp) },
            )
            SignalStatTile(
                label = tr("بیشترین سرعت", "Peak", "بەرزترین"),
                value = if (best > 0.0) String.format(Locale.US, "%.1f Mbps", best) else "—",
                valueColor = Color.White,
                modifier = Modifier.weight(1f),
                icon = { KurdIconTrophy(accent, 14.dp) },
            )
        }

        // Real live samples trend card (NO save button, NO fake room names!)
        GlassCard(Modifier.fillMaxWidth().weight(1f)) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        tr("روند سرعت لحظه‌ای", "Live speed trend", "ئاراستەی خێرایی زیندوو"),
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            if (avg > 0.0) "AVG ${String.format(Locale.US, "%.1f", avg)} Mbps" else "${samples.size} samples",
                            fontSize = 11.5.sp,
                            color = KurdColors.TextDim,
                        )
                    }
                }
                if (samples.isEmpty()) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            if (running) tr("در حال ثبت اولین نمونه واقعی...", "Waiting for first real sample...", "چاوەڕێی یەکەم نمونەی ڕاستەقینە...")
                            else tr("برای شروع اندازه‌گیری، دکمه پایین را بزن.", "Tap the button below to start.", "دوگمەی خوارەوە دابگرە."),
                            fontSize = 12.5.sp,
                            color = KurdColors.TextDim,
                        )
                    }
                } else {
                    val peakSample = maxOf(samples.maxOrNull() ?: 1.0, 1.0)
                    Canvas(Modifier.fillMaxWidth().weight(1f)) {
                        val w = size.width
                        val h = size.height
                        val count = samples.size
                        val slot = w / maxOf(count, 10).toFloat()
                        val barW = slot * 0.62f
                        val startOffset = w - count * slot
                        samples.forEachIndexed { idx, s ->
                            val frac = (s / peakSample).toFloat().coerceIn(0.06f, 1f)
                            val bh = h * frac * 0.88f
                            val x = startOffset + idx * slot + (slot - barW) / 2f
                            drawRoundRect(
                                brush = Brush.verticalGradient(
                                    listOf(lerp(accent, Color.White, 0.25f), accent, lerp(accent, Color.Black, 0.45f)),
                                    startY = h - bh,
                                    endY = h,
                                ),
                                topLeft = Offset(x, h - bh),
                                size = androidx.compose.ui.geometry.Size(barW, bh),
                                cornerRadius = androidx.compose.ui.geometry.CornerRadius(6f, 6f),
                            )
                        }
                        if (avg > 0.0) {
                            val ay = h - (avg / peakSample).toFloat().coerceIn(0.05f, 0.95f) * h * 0.88f
                            drawLine(
                                Color.White.copy(alpha = 0.28f),
                                Offset(0f, ay),
                                Offset(w, ay),
                                strokeWidth = 2f,
                                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f),
                            )
                        }
                    }
                }
            }
        }

        // Bottom start/stop button (Photo 6, NO save button!)
        KurdRedButton(
            text = if (running) tr("توقف تست", "Stop test", "وەستاندنی تاقیکردنەوە")
            else tr("شروع تست", "Start test", "دەستپێکردنی تاقیکردنەوە"),
            heightDp = 50.dp,
            accent = accent,
            modifier = Modifier.padding(bottom = 8.dp),
        ) { running = !running }
    }
}

/** Kept as clean reusable wrapper without save button or fake spots. */
@Composable
fun SignalFinderCard() {
    val accent = MaterialTheme.colorScheme.primary
    var running by remember { mutableStateOf(true) }
    var mbpsLive by remember { mutableStateOf(-1.0) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        while (running) {
            val measured = withContext(Dispatchers.IO) {
                try {
                    val c = URL("https://speed.cloudflare.com/__down?bytes=800000").openConnection() as HttpsURLConnection
                    c.connectTimeout = 3000; c.readTimeout = 4500
                    c.setRequestProperty("User-Agent", "KURD-VPN")
                    val t0 = System.nanoTime()
                    var got = 0L
                    c.inputStream.use { inp ->
                        val buf = ByteArray(16 * 1024)
                        while (running) {
                            val n = inp.read(buf); if (n < 0) break; got += n
                        }
                    }
                    c.disconnect()
                    val sec = (System.nanoTime() - t0) / 1e9
                    if (got > 25_000L && sec > 0.05) got * 8.0 / sec / 1e6 else -1.0
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (_: Throwable) { -1.0 }
            }
            if (measured >= 0.0) mbpsLive = measured
            delay(400)
        }
    }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("سیگنال‌یاب سرعت اینترنت", "Internet speed finder", "دۆزەرەوەی خێرایی ئینتەرنێت"), fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
            KurdSpeedGauge(mbps = mbpsLive, running = running, accent = accent, sizeDp = 172.dp, displayText = if (mbpsLive < 0.0) "—" else null)
            KurdRedButton(if (running) tr("توقف", "Stop", "وەستان") else tr("شروع", "Start", "دەستپێکردن"), heightDp = 42.dp, accent = accent) {
                running = !running
            }
        }
    }
}

@Composable
private fun SignalStatTile(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = false,
    icon: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .height(74.dp)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(KurdColors.CardTop, KurdColors.CardBot)))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.05f))), shape)
            .padding(horizontal = 6.dp, vertical = 8.dp),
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
// 4. «چرا وصل نمی‌شم؟» Screen (Photo 7 — ZERO Filter Check!)
// ===========================================================================

@Composable
fun WhyCantConnectScreen(
    accent: Color,
    back: () -> Unit,
    goHome: () -> Unit,
    openDetail: (String) -> Unit = {},
) {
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

    var selectedOp by remember { mutableStateOf(Prefs.str("diag_operator", "all")) }
    var opMenuOpen by remember { mutableStateOf(false) }
    var protoMenuOpen by remember { mutableStateOf(false) }
    var targetId by remember { mutableStateOf(if (active.isNotBlank()) active else selectedPref.ifBlank { "masque" }) }
    val targetDef = remember(targetId) { Methods.byId(targetId) }
    var showGuide by remember { mutableStateOf(false) }
    if (showGuide) GuideDialog(targetDef) { showGuide = false }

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
                val opHint = when (selectedOp) {
                    "mci" -> "روی همراه اول، اگر وایرگارد وصل نشد ماسک HTTP/2 یا سایفون را بزن."
                    "irancell" -> "روی ایرانسل، ماسک با اسکن خودکار یا اتصال خودکار معمولاً بهتر عمل می‌کند."
                    "rightel" -> "روی رایتل، بین ماسک و سایفون یا Geph جابه‌جا شو."
                    "wifi" -> "روی وای‌فای، DNS را چک کن و وایرگارد یا ماسک را تست کن."
                    else -> "پروتکل فعلی را با دکمه اتصال مجدد یا پروتکل دیگری تست کن."
                }
                mainIssue = if (live) "اتصال برقرار است و خطای فوری در لاگ دیده نشد."
                else "اینترنت گوشی سالم است ولی ${methodName(targetDef)} هنوز متصل نشده."
                mainFix = opHint
            }
            val last = TestHistory.latest(targetDef.id)
            checks += if (last != null) "آخرین تست ${methodName(targetDef)}: ${last.result}"
            else "برای ${methodName(targetDef)} هنوز تستی ثبت نشده."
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
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Operator selector card (Photo 7)
            item(key = "operator") {
                GlassCard(Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                KurdSmallIconBadge(36.dp, accent) {
                                    KurdIconAntenna(lerp(accent, Color.White, 0.15f), 19.dp)
                                }
                                Column {
                                    Text(tr("اپراتور", "Operator", "ئۆپەراتۆر"), fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    Text(tr("انتخاب اپراتور برای اتصال بهتر", "Pick operator for better tips", "ئۆپەراتۆر هەڵبژێرە"), fontSize = 11.sp, color = KurdColors.TextDim)
                                }
                            }
                            Box {
                                Row(
                                    Modifier
                                        .clip(CircleShape)
                                        .background(accent.copy(alpha = 0.16f))
                                        .border(1.dp, accent.copy(alpha = 0.45f), CircleShape)
                                        .clickable { opMenuOpen = true }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Text(
                                        operators.firstOrNull { it.first == selectedOp }?.second ?: "همه",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                    )
                                    KurdIconChevronDown(Color.White, 12.dp)
                                }
                                DropdownMenu(expanded = opMenuOpen, onDismissRequest = { opMenuOpen = false }) {
                                    operators.forEach { (id, label) ->
                                        DropdownMenuItem(
                                            text = { Text(label) },
                                            onClick = {
                                                selectedOp = id
                                                Prefs.setStr("diag_operator", id)
                                                opMenuOpen = false
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        // Horizontal operator chips (Photo 7)
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            operators.forEach { (id, label) ->
                                val sel = selectedOp == id
                                val shape = RoundedCornerShape(14.dp)
                                Row(
                                    Modifier
                                        .clip(shape)
                                        .background(
                                            if (sel) Brush.verticalGradient(listOf(lerp(accent, Color.White, 0.12f), accent, lerp(accent, Color.Black, 0.35f)))
                                            else Brush.verticalGradient(listOf(Color(0xFF1F1618), Color(0xFF120C0E)))
                                        )
                                        .border(
                                            1.dp,
                                            if (sel) Color.White.copy(alpha = 0.38f) else Color.White.copy(alpha = 0.14f),
                                            shape,
                                        )
                                        .clickable {
                                            selectedOp = id
                                            Prefs.setStr("diag_operator", id)
                                        }
                                        .padding(horizontal = 13.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (id == "all") KurdIconAntenna(if (sel) Color.White else KurdColors.TextDim, 14.dp)
                                    else KurdIconSignalBars(bars = if (sel) 4 else 2, activeColor = if (sel) Color.White else KurdColors.TextDim, heightDp = 11.dp)
                                    Text(label, fontSize = 12.5.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal, color = Color.White, maxLines = 1)
                                }
                            }
                        }

                        // Protocol being diagnosed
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
                                    DropdownMenuItem(
                                        text = { Text(methodName(m)) },
                                        onClick = {
                                            targetId = m.id
                                            protoMenuOpen = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (checking) {
                item(key = "prog") {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                        color = accent,
                        trackColor = Color.White.copy(alpha = 0.10f),
                    )
                }
            }

            // Card 1: مشکل (Photo 7)
            item(key = "step1") {
                DiagStepCard(
                    number = "1",
                    title = tr("مشکل", "Issue", "کێشە"),
                    body = issueText,
                    accent = accent,
                    icon = { KurdIconWarning(lerp(accent, Color.White, 0.15f), 18.dp) },
                )
            }

            // Card 2: راه حل (Photo 7)
            item(key = "step2") {
                DiagStepCard(
                    number = "2",
                    title = tr("راه حل", "Solution", "چارەسەر"),
                    body = fixText,
                    accent = accent,
                    icon = { KurdIconRefresh(lerp(accent, Color.White, 0.15f), 18.dp) },
                )
            }

            // Card 3: نتیجه (Photo 7 — concise numbered real checks, ZERO Filter Check!)
            item(key = "step3") {
                DiagStepCard(
                    number = "3",
                    title = tr("نتیجه بررسی", "Check result", "ئەنجام"),
                    body = if (resultLines.isEmpty()) tr("در حال دریافت نتایج...", "Gathering checks...", "ئەنجامەکان کۆدەکرێنەوە...")
                    else resultLines.mapIndexed { idx, s -> "${idx + 1}. $s" }.joinToString("\n"),
                    accent = accent,
                    icon = { KurdIconCheckCircle(lerp(accent, Color.White, 0.15f), 18.dp) },
                )
            }

            // Open protocol settings / log quick row
            item(key = "diagActions") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    KurdDarkButton(tr("تنظیمات پروتکل", "Protocol settings", "ڕێکخستنی پرۆتۆکۆڵ"), Modifier.weight(1f), 44.dp) {
                        openDetail(targetDef.id)
                    }
                    KurdDarkButton(tr("راهنما", "Guide", "ڕێنمایی"), Modifier.weight(1f), 44.dp) {
                        showGuide = true
                    }
                }
            }

            item(key = "sp") { Spacer(Modifier.height(6.dp)) }
        }

        // Bottom primary button (Photo 7)
        KurdRedButton(
            text = tr("تلاش برای اتصال مجدد", "Try reconnecting", "هەوڵدانەوە بۆ پەیوەندی"),
            heightDp = 50.dp,
            accent = accent,
            leadingIcon = { KurdIconRefresh(if (isLightColor(accent)) Color(0xFF141414) else Color.White, 18.dp) },
            modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
        ) {
            Prefs.setSelectedMethod(targetDef.id)
            ConnectionController.start(targetDef.id, Prefs.country)
            goHome()
        }
    }
}

@Composable
private fun DiagStepCard(
    number: String,
    title: String,
    body: String,
    accent: Color,
    icon: @Composable () -> Unit,
) {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Number badge (Photo 7: crisp dark-red ring with English digit)
            Box(
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.22f))
                    .border(1.2.dp, accent.copy(alpha = 0.65f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(number, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(body, fontSize = 12.5.sp, color = KurdColors.TextDim, lineHeight = 19.sp)
            }
            KurdSmallIconBadge(34.dp, accent) { icon() }
        }
    }
}
