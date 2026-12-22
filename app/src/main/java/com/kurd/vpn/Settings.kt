package com.kurd.vpn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.kurd.vpn.core.Aether
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.Updater
import com.kurd.vpn.ui.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

@Composable
fun SectionTitle(text: String) {
    Spacer(Modifier.height(10.dp))
    Text(text, fontSize = 17.sp, fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary)
}

@Composable
fun SwitchRow(icon: String, title: String, key: String, def: Boolean = false, sub: String = "") {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("$icon $title", fontSize = 15.sp)
                if (sub.isNotBlank()) Text(sub, fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
            }
            Switch(checked = Prefs.bool(key, def), onCheckedChange = { Prefs.setBool(key, it) })
        }
    }
}

@Composable
fun TextRow(icon: String, title: String, key: String, def: String, numeric: Boolean = false) {
    var value by remember(key) { mutableStateOf(Prefs.str(key, def)) }
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("$icon $title", fontSize = 15.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = value, onValueChange = { value = it },
                    modifier = Modifier.weight(1f), singleLine = true)
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    if (numeric) Prefs.setInt(key, value.toIntOrNull() ?: def.toIntOrNull() ?: 0)
                    else Prefs.setStr(key, value.trim())
                }) { Text("✓") }
            }
        }
    }
}

@Composable
fun ChoiceRow(icon: String, title: String, key: String, def: String, options: List<Pair<String, String>>) {
    GlassCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("$icon $title", fontSize = 15.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                options.forEach { (id, label) ->
                    val sel = Prefs.str(key, def) == id
                    Box(Modifier.clip(RoundedCornerShape(10.dp))
                        .background(if (sel) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                        .clickable { Prefs.setStr(key, id) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text(label, fontSize = 12.sp,
                            color = if (sel) Color.White else MaterialTheme.colorScheme.onBackground)
                    }
                }
            }
        }
    }
}

@Composable
fun NavRow(icon: String, title: String, sub: String = "", onClick: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth().clickable { onClick() }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("$icon $title", fontSize = 15.sp)
                if (sub.isNotBlank()) Text(sub, fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
            }
            Text("›", fontSize = 22.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun SettingsScreen(accent: Color, openSub: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var updateMsg by remember { mutableStateOf("") }
    var downloading by remember { mutableStateOf(-1) }
    var showImport by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Spacer(Modifier.height(18.dp))
            Text("⚙️ ${L("settings")}", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }

        item { SectionTitle("🌐 ${L("language")} · ${L("theme")}") }
        item {
            ChoiceRow("🗣️", L("language"), "language", "fa",
                listOf("fa" to "فارسی", "en" to "English", "ckb" to "کوردی"))
        }
        item {
            ChoiceRow("🌓", L("theme"), "dark_mode", "dark",
                listOf("dark" to L("dark"), "light" to L("light"), "system" to L("system")))
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("🎨 رنگ", fontSize = 15.sp)
                    Catalog.accents.chunked(8).forEach { rowColors ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            rowColors.forEach { (id, argb) ->
                                Box(Modifier.size(34.dp).clip(CircleShape)
                                    .background(Color(argb))
                                    .border(if (Prefs.accent == id) 3.dp else 1.dp,
                                        if (Prefs.accent == id) MaterialTheme.colorScheme.onBackground
                                        else Color.Gray.copy(alpha = 0.4f), CircleShape)
                                    .clickable { Prefs.setStr("accent", id) })
                            }
                        }
                    }
                }
            }
        }
        item { SwitchRow("📊", "نمایش ترافیک لحظه‌ای در هدر", "header_traffic", true) }
        item { SwitchRow("🔔", "نمایش سرعت در اعلان", "speed_notification", false) }
        item { SwitchRow("🌈", "رنگ پویا (اندروید ۱۲+)", "dynamic_color", false) }
        item { SwitchRow("▦", "نمایش دو ستون کانفیگ‌ها", "two_column", false) }
        item { SwitchRow("🗂️", "نمایش زبانهٔ «همه»", "all_tab", false) }

        item { SectionTitle("🛡️ اتصال و شبکه") }
        item { SwitchRow("🔌", L("proxy_mode"), "proxy_only", false, "فقط پروکسی محلی SOCKS5، بدون تونل دستگاه") }
        item { SwitchRow("🏠", "اشتراک پروکسی در شبکهٔ محلی (LAN)", "lan_share", false, "دستگاه‌های دیگر با آی‌پی گوشی وصل شوند") }
        item { TextRow("🚪", "پورت محلی", "local_port", "10808", numeric = true) }
        item { SwitchRow("🎲", "پورت متغیر پروکسی محلی", "random_port", false) }
        item { TextRow("👤", "نام کاربری پروکسی محلی (اختیاری)", "proxy_user", "") }
        item { TextRow("🔑", "رمز پروکسی محلی (اختیاری)", "proxy_pass", "") }
        item { SwitchRow("📦", "SOCKS5 UDP", "socks_udp", true) }
        item { ChoiceRow("🧭", L("scan"), "scan_mode", "balanced",
            listOf("balanced" to L("balanced"), "turbo" to L("turbo"))) }
        item { ChoiceRow("🌐", "حمل‌ونقل سایفون", "psiphon_transport", "auto",
            listOf("auto" to L("auto"), "cdn" to "CDN", "direct" to "Direct")) }
        item { SwitchRow("☁️", "بهینه‌سازی اتصال کلادفلر", "cf_optimize", true, "تست واقعی و انتخاب روش مناسب هر شبکه") }
        item { SwitchRow("🤖", "رفع مشکل جمنای و برنامه‌های گوگل", "gemini_fix", true, "خروجی غیرایرانی برای گوگل") }
        item { SwitchRow("🇺🇸", "خروجی آمریکا برای جمنای", "gemini_us", false) }
        item { SwitchRow("🇮🇷", "مسیریابی هوشمند ایران", "iran_smart", false, "سایت‌های ایرانی مستقیم") }
        item { SwitchRow("🔄", "رفرش خودکار آی‌پی بعد از اتصال/قطع", "auto_ip_refresh", true) }
        item { SwitchRow("⚡", "اتصال سریع خودکار (بهترین روش)", "smart_connect", true) }
        item { SwitchRow("🔁", "اتصال مجدد سریع", "quick_reconnect", true) }
        item { SwitchRow("🚀", "اتصال پس از راه‌اندازی دستگاه", "boot_connect", false) }

        item { SectionTitle("🧩 تقسیم تونل و تبلیغات") }
        item { SwitchRow("✂️", L("split"), "split_enabled", false, "برنامه‌های انتخاب‌شده از VPN رد نشوند") }
        item { NavRow("📱", "انتخاب برنامه‌ها", "همهٔ روش‌ها") { openSub("split") } }
        item { SwitchRow("🚫", "فیلتر تبلیغات و اسپم", "adblock", false, "به‌روزرسانی خودکار هر ۱۵ دقیقه") }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("🛑 دامنهٔ مسدودشده: ${Prefs.int("adblock_count", 0)}", fontSize = 14.sp)
                    Button(onClick = { toast(ctx, "در نسخهٔ بعدی با هستهٔ مسیریابی فعال می‌شود") }) {
                        Text("به‌روزرسانی")
                    }
                }
            }
        }

        item { SectionTitle("📡 DNS و MTU") }
        item { TextRow("🧭", "سرور DNS", "dns_server", "1.1.1.1") }
        item { TextRow("📏", "MTU", "mtu", "1400", numeric = true) }
        item { ChoiceRow("🔐", "حالت DNS", "dns_mode", "auto",
            listOf("auto" to "AUTO", "dot" to "DoT", "doh" to "DoH", "v4" to "IPv4", "v6" to "IPv6")) }
        item { SwitchRow("6️⃣", "فعال کردن IPv6", "ipv6", true) }
        item { SwitchRow("↗️", "ترجیح دادن IPv6", "ipv6_prefer", false) }
        item { SwitchRow("🏠", "DNS محلی", "local_dns", true) }
        item { SwitchRow("🎭", "DNS مجازی (FakeDNS)", "fake_dns", false) }
        item { TextRow("🌍", "DNS راه دور (DoH)", "remote_dns", "https://8.8.8.8/dns-query") }
        item { TextRow("📍", "DNS مستقیم", "direct_dns", "localhost") }
        item { SwitchRow("⚡", "DNS Parallel Query", "dns_parallel", false) }
        item { SwitchRow("🕰️", "DNS Serve Stale", "dns_stale", false) }
        item { SwitchRow("🗺️", "Validate Region", "dns_validate", false) }
        item {
            var dnsMsg by remember { mutableStateOf("") }
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        scope.launch {
                            dnsMsg = "…"
                            val ms = NetTools.dnsTest(Prefs.dnsServer)
                            dnsMsg = if (ms >= 0) "$ms ms ✅" else "پاسخ نداد ❌"
                        }
                    }) { Text("تست DNS") }
                    Spacer(Modifier.width(12.dp)); Text(dnsMsg)
                }
            }
        }

        item { SectionTitle("🔧 پیشرفتهٔ هسته") }
        item { NavRow("🛠️", L("aether_manual"), "پروتکل، اسکن، کلید WARP، ClientHello/ECH") { openSub("aether") } }
        item { SwitchRow("👃", "تشخیص دامنهٔ مقصد (Sniffing)", "sniffing", true) }
        item { SwitchRow("🧭", "routeOnly", "route_only", false) }
        item { SwitchRow("🌐", "پروکسی HTTP روی VPN", "http_proxy_vpn", false) }
        item { SwitchRow("🏠", "عبور از شبکهٔ محلی", "bypass_lan", true) }
        item { TextRow("📍", "آدرس واسط VPN", "tun_addr", "172.19.0.1") }
        item { SwitchRow("🧱", "استفاده از Hev TUN", "hev_tun", true) }
        item { ChoiceRow("📜", "سطح گزارش‌ها", "log_level", "warning",
            listOf("debug" to "debug", "info" to "info", "warning" to "warning", "error" to "error")) }
        item { TextRow("⏱️", "Port Hopping (ثانیه)", "port_hopping", "30", numeric = true) }
        item { SwitchRow("🔀", "Mux", "mux", false, "سریع‌تر، ممکن است ناپایدار شود") }
        item { TextRow("🔢", "اتصالات TCP در Mux", "mux_tcp", "8", numeric = true) }
        item { TextRow("🔢", "اتصالات XUDP در Mux", "mux_xudp", "8", numeric = true) }
        item { TextRow("👁️", "فاصلهٔ leastPing", "obs_ping", "3m") }
        item { TextRow("👁️", "فاصلهٔ leastLoad", "obs_load", "5m") }
        item { TextRow("🔗", "URL آزمایش تأخیر", "ping_url", "https://www.gstatic.com/generate_204") }
        item { TextRow("🔗", "URL اطلاعات اتصال", "ip_url", "https://api.ip.sb/geoip") }
        item { SwitchRow("🗑️", "حذف خودکار کانفیگ نامعتبر بعد از پینگ", "prune_invalid", false) }
        item { SwitchRow("↕️", "مرتب‌سازی خودکار بعد از پینگ", "sort_ping", false) }
        item { SwitchRow("🛑", "تأیید حذف کانفیگ", "confirm_delete", true) }
        item { SwitchRow("📴", "رفتار هنگام خاموش شدن صفحه: اتصال بماند", "keep_screen_off", true) }
        item { SwitchRow("👑", "حالت Root", "root_mode", false, "فقط گوشی روت‌شده") }
        item { NavRow("📜", L("log"), "فیلتر، کپی، خروجی txt") { openSub("log") } }

        item { SectionTitle("☁️ حساب کلادفلر") }
        item { TextRow("📧", "ایمیل کلادفلر", "cf_email", "") }
        item { TextRow("🔑", "توکن API کلادفلر", "cf_token", "") }
        item { NavRow("🧰", "منابع حساب (Worker / KV / D1)", "ساخت سرور شخصی") {
            toast(ctx, "با توکن API در نسخهٔ بعدی فعال می‌شود")
        } }
        item { SwitchRow("🪪", "هویت وارپ از راه ورکر", "warp_via_worker", false) }

        item { SectionTitle("💾 مصرف و پشتیبان") }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column {
                    Text("📊 ${L("usage")}", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text("↓ ${fmtBytes(Prefs.long("usage_total_down"))}   ↑ ${fmtBytes(Prefs.long("usage_total_up"))}",
                        fontSize = 14.sp)
                }
            }
        }
        item { SwitchRow("📈", "ثبت و مانیتورینگ مصرف", "usage_monitor", true) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = {
                    val json = JSONObject()
                    Prefs.all().forEach { (k, v) -> if (v != null && v !is Set<*>) json.put(k, v) }
                    val cm = ctx.getSystemService(ClipboardManager::class.java)
                    cm.setPrimaryClip(ClipData.newPlainText("kurd-vpn-backup", json.toString()))
                    toast(ctx, "پشتیبان در کلیپ‌بورد کپی شد ✅")
                }, Modifier.weight(1f)) { Text("💾 ${L("backup")}") }
                Button(onClick = { showImport = true }, Modifier.weight(1f)) { Text("♻️ ${L("restore")}") }
            }
        }
        item { NavRow("🧹", "بازنشانی چیدمان صفحهٔ اصلی") {
            Prefs.setBool("welcomed", false); toast(ctx, "انجام شد")
        } }

        item { SectionTitle("⬆️ ${L("update")}") }
        item { SwitchRow("🔔", "بررسی خودکار نسخهٔ جدید", "auto_update_check", true, "اعلان می‌آید؛ با لمس دانلود می‌شود") }
        item { TextRow("🔗", "نشانی بررسی به‌روزرسانی", "update_url",
            "https://api.github.com/repos/AKAMxKURD/KURD-VPN/releases/latest") }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${L("version")}: ${BuildConfig.VERSION_NAME}", fontSize = 14.sp)
                    val available = Prefs.str("update_available", "")
                    if (available.isNotBlank()) Text("نسخهٔ جدید: $available 🎉", color = accent,
                        fontWeight = FontWeight.Bold)
                    if (updateMsg.isNotBlank()) Text(updateMsg, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = {
                            scope.launch {
                                updateMsg = "…"
                                val r = Updater.check()
                                updateMsg = when {
                                    r.isFailure -> "خطا: ${r.exceptionOrNull()?.message}"
                                    r.getOrNull() != null -> "نسخهٔ جدید ${r.getOrNull()!!.versionName} هست 🎉"
                                    else -> L("up_to_date")
                                }
                            }
                        }) { Text(L("check_update")) }
                        if (available.isNotBlank()) {
                            Button(onClick = {
                                scope.launch {
                                    downloading = 0
                                    val r = Updater.downloadAndInstall(ctx, Prefs.str("update_apk_url", "")) {
                                        downloading = it
                                    }
                                    downloading = -1
                                    if (r.isFailure) toast(ctx, "دانلود ناموفق: ${r.exceptionOrNull()?.message}")
                                }
                            }) {
                                Text(if (downloading >= 0) "$downloading٪" else L("download_install"))
                            }
                        }
                    }
                }
            }
        }
        item { SwitchRow("🐞", "ارسال خودکار گزارش خطا", "auto_crash", false, "بدون کانفیگ و ترافیک") }
        item { NavRow("📩", "گزارش مشکل اتصال", "بدون آدرس و رمز") { openSub("log") } }
        item {
            Spacer(Modifier.height(8.dp))
            Text("KURD VPN ${BuildConfig.VERSION_NAME}", fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f))
            Text("هەر بژی کورد", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = accent)
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showImport) {
        AlertDialog(
            onDismissRequest = { showImport = false },
            title = { Text(L("restore")) },
            text = {
                OutlinedTextField(value = importText, onValueChange = { importText = it },
                    label = { Text("متن پشتیبان را بچسبان") }, modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                TextButton(onClick = {
                    try {
                        val json = JSONObject(importText)
                        val map = mutableMapOf<String, Any?>()
                        json.keys().forEach { k -> map[k] = json.get(k) }
                        Prefs.importAll(map)
                        toast(ctx, "بازگردانی شد ✅")
                    } catch (e: Exception) { toast(ctx, "متن پشتیبان درست نیست") }
                    showImport = false
                }) { Text("✓") }
            },
            dismissButton = { TextButton(onClick = { showImport = false }) { Text("✕") } },
        )
    }
}

@Composable
fun LogScreen(back: () -> Unit) {
    val ctx = LocalContext.current
    val lines by LogStore.flow.collectAsState()
    var filter by remember { mutableStateOf("ALL") }
    val shown = lines.filter {
        filter == "ALL" || it.tag == filter || (filter == "ERROR" && it.level == "error")
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("‹", fontSize = 30.sp, modifier = Modifier.clickable { back() }.padding(end = 10.dp))
            Text("📜 ${L("log")}", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ALL" to "همه", "ERROR" to "خطاها", "APP" to "APP", "VPN" to "VPN", "NET" to "NET")
                .forEach { (id, label) ->
                    val sel = filter == id
                    Box(Modifier.clip(RoundedCornerShape(10.dp))
                        .background(if (sel) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                        .clickable { filter = id }.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text(label, fontSize = 12.sp,
                            color = if (sel) Color.White else MaterialTheme.colorScheme.onBackground)
                    }
                }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val cm = ctx.getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("kurd-log", LogStore.dump(filter)))
                toast(ctx, "کپی شد ✅")
            }) { Text(L("copy")) }
            Button(onClick = { LogStore.clear() }) { Text(L("clear")) }
            Button(onClick = {
                try {
                    val file = File(ctx.cacheDir, "kurd-vpn-log.txt")
                    file.writeText(LogStore.dump(filter))
                    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"; putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    ctx.startActivity(Intent.createChooser(intent, L("export")))
                } catch (e: Exception) { toast(ctx, "خطا: ${e.message}") }
            }) { Text(L("export")) }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(shown) { line ->
                Text("${line.time} [${line.tag}] ${line.text}", fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (line.level == "error") Color(0xFFE53935)
                            else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f))
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

data class AppEntry(val label: String, val pkg: String, val iranian: Boolean)

@Composable
fun SplitScreen(back: () -> Unit) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            val irHints = listOf(".ir", "ir.", "bank", "mellat", "melli", "saderat", "tejarat",
                "parsian", "pasargad", "snapp", "digikala", "aparat", "rubika", "eitaa",
                "bale", "soroush", "divar", "shaparak", "sepah", "refah", "maskan")
            pm.getInstalledApplications(0)
                .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                .map {
                    val label = pm.getApplicationLabel(it).toString()
                    AppEntry(label, it.packageName,
                        irHints.any { h -> it.packageName.contains(h, true) })
                }
                .sortedBy { it.label.lowercase() }
        }
    }
    val bypass = Prefs.strSet("split_bypass")
    val shown = apps.filter {
        query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("‹", fontSize = 30.sp, modifier = Modifier.clickable { back() }.padding(end = 10.dp))
            Text("✂️ ${L("split")}", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Text("برنامه‌های تیک‌خورده از VPN رد نمی‌شوند (مستقیم وصل می‌شوند).", fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = query, onValueChange = { query = it },
            label = { Text(L("search")) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                Prefs.setStrSet("split_bypass", bypass + apps.filter { it.iranian }.map { it.pkg })
                Prefs.setBool("split_enabled", true)
            }) { Text(L("select_iranian"), fontSize = 13.sp) }
            Button(onClick = { Prefs.setStrSet("split_bypass", emptySet()) }) {
                Text(L("clear_all"), fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(shown) { app ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text((if (app.iranian) "🇮🇷 " else "") + app.label, fontSize = 15.sp)
                            Text(app.pkg, fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f))
                        }
                        Switch(checked = app.pkg in bypass, onCheckedChange = { on ->
                            Prefs.setStrSet("split_bypass",
                                if (on) bypass + app.pkg else bypass - app.pkg)
                        })
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
fun AetherManualScreen(back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf("") }
    val method = Catalog.method(Prefs.method)
    val command = remember(Prefs.version.collectAsState().value) {
        try {
            Aether.buildArgs(ctx, method, Prefs.country, Prefs.localPort)
                .joinToString(" ").replace(Aether.binary(ctx).absolutePath, "aether")
        } catch (_: Exception) { "" }
    }
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹", fontSize = 30.sp, modifier = Modifier.clickable { back() }.padding(end = 10.dp))
                Text("🛠️ Aether", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Text(if (Aether.isInstalled(ctx)) "هستهٔ aether داخل برنامه هست ✅"
                 else "هستهٔ aether داخل برنامه نیست ❌ (دانلود هنگام ساخت ناموفق بوده)",
                fontSize = 13.sp)
        }
        item {
            ChoiceRow("🛡️", "پروتکل", "method", "masque",
                Catalog.methods.map { it.id to it.title.substringBefore(" ·") }.distinctBy { it.second })
        }
        item { ChoiceRow("🧭", L("scan"), "scan_mode", "balanced",
            listOf("balanced" to L("balanced"), "turbo" to L("turbo"))) }
        item { ChoiceRow("🎭", "مبهم‌سازی", "obfuscation", "auto",
            listOf("auto" to L("auto"), "firewall" to "Firewall", "gfw" to "GFW")) }
        item { ChoiceRow("🚪", "exit-node", "exit_node", "freedom",
            listOf("freedom" to "freedom", "custom" to "سفارشی")) }
        item { TextRow("📍", "نشانی سرور (peer)", "aether_peer", "") }
        item { ChoiceRow("🔢", "نسخهٔ IP", "ip_version", "v4",
            listOf("v4" to "IPv4", "v6" to "IPv6")) }
        item { SwitchRow("🧩", "تکه‌تکه کردن ClientHello", "fragment_hello", false,
            "برای شبکه‌هایی که نام سرور WARP را فیلتر می‌کنند") }
        item { SwitchRow("🔒", "Encrypted Client Hello (ECH)", "ech", false) }
        item { SwitchRow("🌐", "MASQUE روی HTTP/2", "masque_h2", false, "وقتی UDP بسته است") }
        item { ChoiceRow("👆", "اثر انگشت", "fingerprint", "chrome",
            listOf("chrome" to "Chrome", "firefox" to "Firefox", "safari" to "Safari")) }
        item { TextRow("🔗", "نشانی API", "api_addr", "") }
        item { TextRow("🏷️", "نام سرور API (SNI)", "api_sni", "") }
        item { TextRow("🖥️", "میزبان API", "api_host", "api.cloudflareclient.com") }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("⌨️ فرمان Aether", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(command, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    Button(onClick = {
                        val cm = ctx.getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText("aether-cmd", command))
                        toast(ctx, "کپی شد ✅")
                    }) { Text(L("copy")) }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    scope.launch {
                        busy = "در حال اسکن سرور…"
                        val r = Aether.oneShot(ctx, listOf("--protocol", method.protocol,
                            "--scan", Prefs.scanMode, "--bind", "127.0.0.1:${Prefs.localPort}"), 60_000)
                        busy = if (r.isSuccess) "اسکن تمام شد ✅" else "خطا: ${r.exceptionOrNull()?.message}"
                    }
                }, Modifier.weight(1f)) { Text("🔍 اسکن سرور", fontSize = 13.sp) }
                Button(onClick = {
                    scope.launch {
                        busy = "در حال گرفتن کلید جدید WARP…"
                        val r = Aether.oneShot(ctx, listOf("--register", "all"))
                        busy = if (r.isSuccess) "کلید جدید گرفته شد ✅" else "خطا: ${r.exceptionOrNull()?.message}"
                    }
                }, Modifier.weight(1f)) { Text("🔑 کلید جدید WARP", fontSize = 13.sp) }
            }
            if (busy.isNotBlank()) Text(busy, fontSize = 13.sp)
            Spacer(Modifier.height(16.dp))
        }
    }
}
