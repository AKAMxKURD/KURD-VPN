package com.kurd.vpn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.kurd.vpn.core.Aether
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.Updater
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.ui.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date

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
                Text(if (open) "▲" else "▼", fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.primary)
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
        Switch(prefBool(key, def), { Prefs.setBool(key, it) })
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
                        val ok = when (key) {
                            "local_port" -> n in 1024..65532
                            "mtu" -> n in 576..1500
                            else -> true
                        }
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
fun SettingsScreen(accent: Color, openSub: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf("") }
    var updateStatus by remember { mutableStateOf("") }
    var downloading by remember { mutableStateOf(-1) }

    val darkMode = prefStr("dark_mode", "dark")
    val accentId = prefStr("accent", "red")
    val language = prefStr("language", "fa")
    val splitOn = prefBool("split_enabled", false)
    val adblock = prefBool("adblock", false)
    val dnsMode = prefStr("dns_mode", "auto")
    val savedConfigsRaw = prefStr("aether_saved_configs", "")
    val savedConfigsCount = remember(savedConfigsRaw) { savedAetherConfigs().size }

    fun toggle(id: String) { open = if (open == id) "" else id }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "head") {
            ScreenHeader(L("settings"))
            Text("KURD VPN ${BuildConfig.VERSION_NAME}",
                color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        }
        item(key = "theme") {
            SectionCard("تم و ظاهر برنامه",
                when (darkMode) { "light" -> "سفید"; "system" -> "سیستم"; else -> "مشکی" },
                open == "theme", { toggle("theme") }) {
                ChoiceChips(
                    listOf("dark" to L("dark"), "light" to L("light"),
                        "system" to L("system")),
                    darkMode,
                ) { Prefs.setStr("dark_mode", it) }
                Text("رنگ برنامه", fontSize = 14.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Catalog.accents.forEach { (id, color) ->
                        Box(
                            Modifier.size(38.dp).clip(CircleShape)
                                .background(Color(color))
                                .clickable { Prefs.setStr("accent", id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (accentId == id) Text("✓", color = Color.White,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                }
                SwitchLine("ترافیک لحظه‌ای در هدر", "header_traffic", true)
                SwitchLine("نمایش سرعت در اعلان", "speed_notification", false)
            }
        }
        item(key = "general") {
            SectionCard("تنظیمات عمومی",
                when (language) { "en" -> "English"; "ckb" -> "کوردی"; else -> "فارسی" },
                open == "general", { toggle("general") }) {
                Text(L("language"), fontSize = 14.sp)
                ChoiceChips(
                    listOf("fa" to "فارسی", "en" to "English", "ckb" to "کوردی سۆرانی"),
                    language,
                ) { Prefs.setStr("language", it) }
                SwitchLine("بررسی خودکار به‌روزرسانی", "auto_update_check", true,
                    "نسخهٔ جدید که بیاید اعلان می‌آید")
                if (updateStatus.isNotBlank()) Text(updateStatus, fontSize = 13.5.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        updateStatus = "در حال بررسی…"
                        scope.launch {
                            val r = Updater.check()
                            updateStatus = when {
                                r.isFailure -> "نشد: ${r.exceptionOrNull()?.message}"
                                r.getOrNull() != null ->
                                    "نسخهٔ جدید: ${r.getOrNull()!!.versionName}"
                                else -> L("up_to_date")
                            }
                        }
                    }) { Text(L("check_update")) }
                    val apkUrl = Prefs.str("update_apk_url", "")
                    if (apkUrl.isNotBlank()) {
                        Button(onClick = {
                            scope.launch {
                                downloading = 0
                                val r = Updater.downloadAndInstall(ctx, apkUrl) {
                                    downloading = it
                                }
                                downloading = -1
                                if (r.isFailure) toast(ctx,
                                    "دانلود نشد: ${r.exceptionOrNull()?.message}")
                            }
                        }) {
                            Text(if (downloading >= 0) "٪$downloading"
                            else L("download_install"))
                        }
                    }
                }
                SwitchLine("رفرش خودکار آی‌پی بعد از اتصال", "auto_ip_refresh", true)
                SwitchLine("اتصال بعد از روشن‌شدن گوشی", "boot_connect", false,
                    "اگر اجازهٔ VPN قبلاً داده شده باشد خودش وصل می‌شود")
            }
        }
        item(key = "conn") {
            SectionCard("اتصال", if (prefBool("proxy_only", false)) "پروکسی" else "تونل کامل",
                open == "conn", { toggle("conn") }) {
                SwitchLine("اتصال خودکار", "auto_connect", false,
                    "با بازکردن برنامه یا روشن‌شدن گوشی خودش به آخرین روش وصل " +
                        "می‌شود (اجازهٔ VPN باید قبلاً داده شده باشد)")
                SwitchLine("قطع اضطراری (Kill Switch)", "kill_switch", false,
                    "اگر VPN قطع شود اینترنت گوشی کامل قطع می‌ماند تا هیچ " +
                        "برنامه‌ای بدون VPN وصل نشود؛ با وصل‌کردن دوبارهٔ VPN " +
                        "اینترنت برمی‌گردد")
                var showProxyWarn by remember { mutableStateOf(false) }
                val proxyOn = prefBool("proxy_only", false)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(L("proxy_mode"), fontSize = 15.sp)
                        Text("هشدار: کلید VPN نمی‌آید و برنامه‌ها از آن رد نمی‌شوند؛ " +
                            "فقط برنامه‌ای که خودش پروکسی 127.0.0.1 را بگیرد کار می‌کند. " +
                            "پیش‌فرض و درست برای گوشی: خاموش (تونل کامل).",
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
                        title = { Text("حالت پروکسی؟") },
                        text = { Text("در این حالت کلید VPN بالای گوشی نمی‌آید و " +
                            "برنامه‌ها از پروکسی رد نمی‌شوند؛ اینترنت گوشی عوض نمی‌شود. " +
                            "مطمئنی؟") },
                        confirmButton = {
                            Button(onClick = {
                                Prefs.setBool("proxy_only", true)
                                showProxyWarn = false
                            }) { Text("بله، پروکسی") }
                        },
                        dismissButton = {
                            OutlinedButton(onClick = { showProxyWarn = false }) {
                                Text("نه، تونل کامل")
                            }
                        },
                    )
                }
                SwitchLine("اشتراک با شبکهٔ محلی (LAN)", "lan_share", false,
                    "هشدار: هر کس در شبکهٔ تو به پروکسی دسترسی دارد")
                TextLine("پورت محلی", "local_port", "10808", numeric = true)
                Text(L("scan"), fontSize = 14.sp)
                ChoiceChips(
                    listOf("turbo" to "توربو", "balanced" to L("balanced"),
                        "thorough" to "کامل", "verified" to "مطمئن",
                        "ironclad" to "آهنین"),
                    prefStr("scan_mode", "balanced"),
                ) { Prefs.setStr("scan_mode", it) }
                SwitchLine("مسیریابی هوشمند ایران", "smart_iran", false,
                    "سایت‌های .ir مستقیم، بقیه از تونل (روش‌های Xray)")
                Text("کشور خروجی وارپ اجباری نمی‌شود و اتصال مجدد سریع هسته " +
                    "خاموش است؛ هر دو اتصال را گیر می‌انداختند.", fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
            }
        }
        item(key = "split") {
            SectionCard("تقسیم تونل (اپ‌ها)",
                if (splitOn) "${Prefs.strSet("split_bypass").size} مستثنی‌شده" else "خاموش",
                open == "split", { toggle("split") }) {
                SwitchLine("تقسیم تونل", "split_enabled", false,
                    "روی همهٔ روش‌ها اعمال می‌شود")
                Text("حالت تقسیم", fontSize = 14.sp)
                ChoiceChips(
                    listOf("exclude" to "همه جز انتخاب‌شده‌ها",
                        "only" to "فقط انتخاب‌شده‌ها"),
                    prefStr("split_mode", "exclude"),
                ) { Prefs.setStr("split_mode", it) }
                OutlinedButton(onClick = { openSub("split") }) {
                    Text("انتخاب برنامه‌ها")
                }
            }
        }
        item(key = "adblock") {
            SectionCard("فیلتر تبلیغات و اسپم", if (adblock) "روشن" else "خاموش",
                open == "adblock", { toggle("adblock") }) {
                SwitchLine("فیلتر تبلیغات", "adblock", false,
                    "داخل هستهٔ sing-box با فهرست رسمی تبلیغات اعمال می‌شود")
                Text("روی روش‌های sing-box واقعی کار می‌کند؛ برای بقیهٔ روش‌ها " +
                    "در لیست DNS گزینهٔ AdGuard را انتخاب کن.",
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                OutlinedButton(onClick = { openSub("dns") }) { Text("لیست DNS") }
            }
        }
        item(key = "dns") {
            SectionCard("تنظیمات DNS و MTU", dnsMode.uppercase(),
                open == "dns", { toggle("dns") }) {
                TextLine("سرور DNS", "dns_server", "1.1.1.1")
                TextLine("DNS چنجر · DNS اول", "dns_changer_primary", "1.1.1.1")
                TextLine("DNS چنجر · DNS دوم", "dns_changer_secondary", "1.0.0.1")
                Text("DNS چنجر فقط DNS را عوض می‌کند؛ آی‌پی عوض نمی‌شود و " +
                    "سایت فیلترشده باز نمی‌شود.", fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                SwitchLine("MTU خودکار سنجیده", "mtu_auto", true,
                    "از شبکهٔ فعلی اندازه گرفته می‌شود")
                TextLine("MTU دستی", "mtu", "1400", numeric = true)
                SwitchLine("IPv6 داخل تونل", "ipv6", true,
                    "روشن بماند تا IPv6 نشت نکند")
                var dnsResult by remember { mutableStateOf("") }
                if (dnsResult.isNotBlank()) Text(dnsResult, fontSize = 13.5.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            dnsResult = "در حال تست…"
                            val p = NetTools.dnsTest(Prefs.dnsServer)
                            dnsResult = if (p >= 0) "DNS جواب داد: $p ms"
                            else "DNS جواب نداد"
                        }
                    }) { Text("تست DNS") }
                    OutlinedButton(onClick = { openSub("dns") }) {
                        Text("لیست DNS با پینگ")
                    }
                }
            }
        }
        item(key = "core") {
            SectionCard("پیشرفتهٔ هسته", "", open == "core", { toggle("core") }) {
                SwitchLine("Sniffing (تشخیص دامنه)", "sniffing", true)
                SwitchLine("تکه‌تکه‌کردن ClientHello", "fragment_hello", false)
                SwitchLine("ماسک روی HTTP/2", "masque_h2", false)
                Text("سطح گزارش هسته", fontSize = 14.sp)
                ChoiceChips(
                    listOf("warning" to "warning", "info" to "info",
                        "error" to "error"),
                    prefStr("log_level", "warning"),
                ) { Prefs.setStr("log_level", it) }
                Text("ساخت کانفیگ Aether بخش مستقل خودش را در زبانهٔ «پروتکل‌ها» دارد.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
            }
        }
        item(key = "aether_configs") {
            SectionCard("کانفیگ‌های Aether",
                if (savedConfigsCount > 0) "$savedConfigsCount ذخیره‌شده" else "خالی",
                open == "aether_configs", { toggle("aether_configs") }) {
                Text("هر کانفیگ دستی که بسازی یا با آن وصل شوی خودکار ذخیره " +
                    "و ماندگار می‌ماند؛ از اینجا انتخاب، وصل یا حذفش کن.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                Button(onClick = { openSub("aether_configs") },
                    modifier = Modifier.fillMaxWidth()) {
                    Text("کانفیگ‌های ذخیره‌شدهٔ Aether")
                }
                OutlinedButton(onClick = { openSub("aether") },
                    modifier = Modifier.fillMaxWidth()) {
                    Text("ساخت کانفیگ دستی Aether")
                }
            }
        }
        item(key = "cf") {
            SectionCard("حساب کلادفلر", "", open == "cf", { toggle("cf") }) {
                Text("برای ساخت سرور شخصی روی حساب خودت. فقط روی گوشی می‌ماند و " +
                    "جایی فرستاده نمی‌شود.", fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                TextLine("ایمیل کلادفلر", "cf_email", "")
                TextLine("توکن API", "cf_token", "")
            }
        }
        item(key = "usage") {
            SectionCard("مصرف و پشتیبان", "", open == "usage", { toggle("usage") }) {
                val down = Prefs.long("usage_total_down")
                val up = Prefs.long("usage_total_up")
                Text("${L("usage")}: ↓ ${fmtBytes(down)} · ↑ ${fmtBytes(up)}",
                    fontSize = 15.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        scope.launch(Dispatchers.IO) {
                            val json = JSONObject()
                            for ((k, v) in Prefs.all()) {
                                if (k in listOf("cf_token", "proxy_pass")) continue
                                when (v) {
                                    is Set<*> -> json.put(k,
                                        org.json.JSONArray(v.toList()))
                                    else -> json.put(k, v)
                                }
                            }
                            withContext(Dispatchers.Main) {
                                val cm = ctx.getSystemService(
                                    ClipboardManager::class.java)
                                cm.setPrimaryClip(ClipData.newPlainText(
                                    "kurd-backup", json.toString()))
                                toast(ctx, "پشتیبان در کلیپ‌بورد کپی شد ✅")
                            }
                        }
                    }) { Text(L("backup")) }
                    OutlinedButton(onClick = {
                        scope.launch(Dispatchers.IO) {
                            try {
                                val cm = ctx.getSystemService(
                                    ClipboardManager::class.java)
                                val text = cm.primaryClip?.getItemAt(0)
                                    ?.text?.toString() ?: ""
                                val json = JSONObject(text)
                                val map = mutableMapOf<String, Any?>()
                                json.keys().forEach { k -> map[k] = json.get(k) }
                                Prefs.importAll(map)
                                withContext(Dispatchers.Main) {
                                    toast(ctx, "بازگردانی شد ✅")
                                }
                            } catch (e: Exception) {
                                withContext(Dispatchers.Main) {
                                    toast(ctx, "پشتیبان خوانده نشد")
                                }
                            }
                        }
                    }) { Text(L("restore")) }
                }
                OutlinedButton(onClick = { Prefs.setBool("welcomed", false) }) {
                    Text("بازنشانی چیدمان صفحهٔ اصلی")
                }
            }
        }
        item(key = "log") {
            SectionCard("گزارش زنده (Log)", "${LogStore.count()}",
                open == "log", { toggle("log") }) {
                OutlinedButton(onClick = { openSub("log") }) {
                    Text("باز کردن گزارش")
                }
            }
        }
        item(key = "about") {
            SectionCard("درباره", BuildConfig.VERSION_NAME,
                open == "about", { toggle("about") }) {
                Text("${L("version")}: ${BuildConfig.VERSION_NAME} " +
                    "(${BuildConfig.VERSION_CODE})", fontSize = 14.sp)
                Text("هەر بژی کورد", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    color = accent)
                Text("هسته‌های متن‌باز: aether و Xray و sing-box و hev-socks5-tunnel " +
                    "از ریلیز رسمی خودشان گرفته شده‌اند. سورس sing-box: " +
                    "github.com/SagerNet/sing-box (GPL-3.0)",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
fun LogScreen(back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { LogStore.flush() }
    val lines by LogStore.flow.collectAsState()
    var filter by remember { mutableStateOf("ALL") }
    val shown = remember(lines, filter) {
        lines.filter {
            filter == "ALL" || it.tag == filter ||
                (filter == "ERROR" && it.level == "error")
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ScreenHeader(L("log"), back)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ALL" to "همه", "ERROR" to "خطاها", "APP" to "APP",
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
                    val text = LogStore.dump(filter)
                    withContext(Dispatchers.Main) {
                        val cm = ctx.getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText("kurd-log", text))
                        toast(ctx, "کپی شد ✅")
                    }
                }
            }) { Text(L("copy")) }
            Button(onClick = { LogStore.clear() }) { Text(L("clear")) }
            Button(onClick = {
                scope.launch(Dispatchers.IO) {
                    try {
                        val file = File(ctx.cacheDir, "kurd-vpn-log.txt")
                        file.writeText(LogStore.dump(filter))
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
    val bypassFlow by Prefs.flow("split_bypass").collectAsState()
    @Suppress("UNCHECKED_CAST")
    val bypass = (bypassFlow as? Set<String>) ?: Prefs.strSet("split_bypass")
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
                .sortedBy { it.label.lowercase() }
        }
    }
    val shown = remember(apps, query) {
        apps.filter {
            query.isBlank() || it.label.contains(query, true) ||
                it.pkg.contains(query, true)
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ScreenHeader(L("split"), back)
        Text("برنامه‌های تیک‌خورده از VPN رد نمی‌شوند (مستقیم وصل می‌شوند).",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
            label = { Text(L("search")) }, singleLine = true)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                Prefs.setStrSet("split_bypass",
                    bypass + apps.filter { it.iranian }.map { it.pkg })
                Prefs.setBool("split_enabled", true)
            }) { Text(L("select_iranian"), fontSize = 13.sp) }
            Button(onClick = { Prefs.setStrSet("split_bypass", emptySet()) }) {
                Text(L("clear_all"), fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(shown, key = { it.pkg }) { app ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text((if (app.iranian) "🇮🇷 " else "") + app.label,
                                fontSize = 15.sp)
                            Text(app.pkg, fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onBackground
                                    .copy(alpha = 0.55f))
                        }
                        Switch(app.pkg in bypass, { on ->
                            Prefs.setStrSet("split_bypass",
                                if (on) bypass + app.pkg else bypass - app.pkg)
                        })
                    }
                }
            }
            item(key = "foot") { Spacer(Modifier.height(16.dp)) }
        }
    }
}


/**
 * Saved manual Aether configs (v6): every config the user builds or
 * connects with is snapshotted (ALL manual fields) into
 * Prefs "aether_saved_configs" as a JSON array:
 * [{"name": remarks, "savedAt": epochMs, "fields": {prefKey: value}}].
 * Newest first; saving under an existing name replaces that entry, so a
 * config is never lost and never duplicated by auto-save.
 */
private val AETHER_BOOL_KEYS = setOf(
    "aether_fragment", "aether_ech", "aether_psiphon_server_entries",
    "aether_tor_relays", "lan_share",
)
private val AETHER_INT_KEYS = setOf("local_port")
private val AETHER_FIELD_KEYS = listOf(
    "aether_remarks", "aether_manual_proto", "aether_manual_transport",
    "aether_masque_sni", "aether_fragment", "aether_fragment_size",
    "aether_fragment_delay", "aether_ech", "aether_ech_dns",
    "aether_ech_domain", "aether_fingerprint", "aether_opener",
    "scan_mode", "aether_noize", "aether_exit_node", "aether_final_mask",
    "aether_dial_mode", "aether_tcp_user_timeout", "aether_target_strategy",
    "aether_manual_psiphon_mode", "psiphon_transport", "country",
    "aether_psiphon_cdn_ips", "aether_psiphon_cdn_sni",
    "aether_psiphon_cdn_sets", "aether_psiphon_tactics",
    "aether_psiphon_server_entries", "aether_manual_tor_mode",
    "aether_tor_bridges_mode", "aether_tor_bridge_lines", "aether_tor_relays",
    "aether_peer_addr", "aether_peer_port", "aether_outer", "aether_inner",
    "aether_gool_peer", "aether_nat64", "ip_version", "aether_dns",
    "aether_exit_loc", "local_port", "lan_share", "aether_api_address",
    "aether_api_sni", "aether_api_host", "aether_custom_command",
)
private val AETHER_FIELD_DEFAULTS: Map<String, Any> = mapOf(
    "aether_manual_proto" to "masque", "aether_manual_transport" to "h3",
    "aether_masque_sni" to "www.cloudflare.com",
    "aether_ech_dns" to "udp://1.1.1.1",
    "aether_ech_domain" to "cloudflare-ech.com",
    "aether_fingerprint" to "chrome", "aether_opener" to "auto",
    "scan_mode" to "balanced", "aether_noize" to "auto",
    "aether_manual_psiphon_mode" to "off", "psiphon_transport" to "auto",
    "aether_psiphon_server_entries" to true,
    "aether_manual_tor_mode" to "off", "aether_tor_bridges_mode" to "auto",
    "ip_version" to "v4", "local_port" to 10808,
)

data class SavedAetherConfig(val name: String, val savedAt: Long, val fields: JSONObject)

fun savedAetherConfigs(): List<SavedAetherConfig> {
    val raw = Prefs.str("aether_saved_configs", "")
    if (raw.isBlank()) return emptyList()
    return try {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name").trim()
            if (name.isEmpty()) null
            else SavedAetherConfig(name, o.optLong("savedAt", 0L),
                o.optJSONObject("fields") ?: JSONObject())
        }
    } catch (_: Exception) { emptyList() }
}

private fun writeSavedAetherConfigs(list: List<SavedAetherConfig>) {
    val arr = JSONArray()
    list.forEach { cfg ->
        arr.put(JSONObject()
            .put("name", cfg.name)
            .put("savedAt", cfg.savedAt)
            .put("fields", cfg.fields))
    }
    Prefs.setStr("aether_saved_configs", arr.toString())
}

/** Snapshot of every manual-Aether field exactly as it stands now. */
fun currentAetherFields(): JSONObject {
    val all = Prefs.all()
    val fields = JSONObject()
    for (key in AETHER_FIELD_KEYS) {
        val v = all[key] ?: AETHER_FIELD_DEFAULTS[key]
            ?: if (key in AETHER_BOOL_KEYS) false else ""
        fields.put(key, v)
    }
    return fields
}

private fun sameAetherFields(a: JSONObject, b: JSONObject): Boolean =
    AETHER_FIELD_KEYS.all { key ->
        if (key == "aether_remarks") true
        else a.opt(key)?.toString() == b.opt(key)?.toString()
    }

private fun aetherProtoLabel(proto: String): String = when (proto) {
    "wg" -> "WireGuard"; "wiw" -> "WARP-in-WARP"; "mim" -> "MASQUE-in-MASQUE"
    "wgmasque" -> "WireGuard over MASQUE"; else -> "MASQUE"
}

/** One-line protocol summary shown under a saved config's name. */
fun aetherConfigSummary(fields: JSONObject): String {
    val parts = mutableListOf<String>()
    val proto = fields.optString("aether_manual_proto", "masque")
    parts += aetherProtoLabel(proto)
    if (proto in listOf("masque", "mim", "wgmasque")) {
        parts += if (fields.optString("aether_manual_transport", "h3") == "h2")
            "HTTP/2" else "HTTP/3"
    }
    fun modeLabel(mode: String): String = when (mode) {
        "chain" -> "داخل تونل"; "reverse" -> "حامل تونل"; "only" -> "تنها"
        else -> ""
    }
    modeLabel(fields.optString("aether_manual_psiphon_mode", "off"))
        .takeIf { it.isNotEmpty() }?.let { parts += "سایفون: $it" }
    modeLabel(fields.optString("aether_manual_tor_mode", "off"))
        .takeIf { it.isNotEmpty() }?.let { parts += "تور: $it" }
    val addr = fields.optString("aether_peer_addr").trim()
    val port = fields.optString("aether_peer_port").trim()
    if (addr.isNotEmpty()) parts += "سرور: $addr" + if (port.isNotEmpty()) ":$port" else ""
    val scan = fields.optString("scan_mode", "balanced")
    if (scan.isNotBlank() && scan != "balanced") parts += "اسکن: $scan"
    return parts.joinToString(" · ")
}

/**
 * Save the current manual fields under the remarks name (generated from
 * the protocol when remarks is blank). Returns the saved name. Called by
 * the explicit «ذخیرهٔ کانفیگ» button and automatically on build/connect.
 */
fun saveCurrentAetherConfig(): String {
    val fields = currentAetherFields()
    val existing = savedAetherConfigs()
    var name = Prefs.str("aether_remarks", "").trim()
    if (name.isBlank()) {
        existing.firstOrNull { sameAetherFields(it.fields, fields) }?.let {
            Prefs.setStr("aether_selected_config", it.name)
            return it.name
        }
        name = "Aether · " + aetherConfigSummary(fields)
            .substringBefore(" · سرور")
        if (existing.any { it.name == name }) {
            name += " · " + DateFormat.getTimeInstance(DateFormat.SHORT)
                .format(Date())
        }
    }
    fields.put("aether_remarks", name)
    writeSavedAetherConfigs(
        listOf(SavedAetherConfig(name, System.currentTimeMillis(), fields)) +
            existing.filter { it.name != name })
    Prefs.setStr("aether_remarks", name)
    Prefs.setStr("aether_selected_config", name)
    return name
}

/** Load a saved config back into every manual field and select it. */
fun applySavedAetherConfig(cfg: SavedAetherConfig) {
    for (key in AETHER_FIELD_KEYS) {
        if (!cfg.fields.has(key)) continue
        when {
            key in AETHER_BOOL_KEYS ->
                Prefs.setBool(key, cfg.fields.optBoolean(key, false))
            key in AETHER_INT_KEYS ->
                Prefs.setInt(key, cfg.fields.optInt(key, 10808))
            else -> Prefs.setStr(key, cfg.fields.optString(key, ""))
        }
    }
    Prefs.setStr("aether_remarks", cfg.name)
    Prefs.setStr("aether_selected_config", cfg.name)
    Prefs.setSelectedMethod("aether_manual")
}

fun deleteSavedAetherConfig(name: String) {
    writeSavedAetherConfigs(savedAetherConfigs().filter { it.name != name })
    if (Prefs.str("aether_selected_config", "") == name) {
        Prefs.setStr("aether_selected_config", "")
    }
}

/** finalMask must be blank or one JSON object (PattNG validation). */
fun aetherFinalMaskValid(raw: String): Boolean {
    val v = raw.trim()
    if (v.isEmpty()) return true
    return try { JSONObject(v); true } catch (_: Exception) { false }
}

/**
 * Route "aether_configs": saved manual Aether configs — name, its
 * protocols under it, select / connect / delete. Persisted in
 * "aether_saved_configs"; nothing here is ever thrown away silently.
 */
@Composable
fun AetherConfigsScreen(
    back: () -> Unit,
    connect: (String) -> Unit,
    openSub: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val raw = prefStr("aether_saved_configs", "")
    val configs = remember(raw) { savedAetherConfigs() }
    val selected = prefStr("aether_selected_config", "")
    var deleteName by remember { mutableStateOf("") }

    if (deleteName.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { deleteName = "" },
            title = { Text("حذف کانفیگ؟") },
            text = { Text("«$deleteName» برای همیشه حذف شود؟") },
            confirmButton = {
                Button(onClick = {
                    deleteSavedAetherConfig(deleteName)
                    toast(ctx, "حذف شد")
                    deleteName = ""
                }) { Text("حذف") }
            },
            dismissButton = {
                OutlinedButton(onClick = { deleteName = "" }) { Text("نه") }
            },
        )
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "head") {
            ScreenHeader("کانفیگ‌های ذخیره‌شدهٔ Aether", back)
            Text("هر کانفیگی که بسازی یا با آن وصل شوی اینجا می‌ماند. " +
                "روی کانفیگ بزن تا انتخاب شود، یا مستقیم با همان وصل شو.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
            Spacer(Modifier.height(10.dp))
            Button(onClick = { openSub("aether") },
                modifier = Modifier.fillMaxWidth()) {
                Text("ساخت کانفیگ دستی جدید")
            }
        }
        if (configs.isEmpty()) {
            item(key = "empty") {
                GlassCard(Modifier.fillMaxWidth()) {
                    Text("هنوز کانفیگ ذخیره‌شده‌ای نیست. یک کانفیگ دستی بساز؛ " +
                        "هنگام ساخت و اتصال خودش ذخیره می‌شود.",
                        fontSize = 14.sp)
                }
            }
        }
        items(configs, key = { it.name }) { cfg ->
            val isSelected = cfg.name == selected
            GlassCard(Modifier.fillMaxWidth().clickable {
                applySavedAetherConfig(cfg)
                toast(ctx, "انتخاب شد: ${cfg.name}")
            }) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(cfg.name, Modifier.weight(1f), fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold)
                        if (isSelected) Text("✅ انتخاب‌شده", fontSize = 13.sp,
                            color = Color(0xFF2ECC71))
                    }
                    Text(aetherConfigSummary(cfg.fields), fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                            .copy(alpha = 0.7f))
                    if (cfg.savedAt > 0) {
                        Text("ذخیره‌شده: " + DateFormat
                            .getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(cfg.savedAt)),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                                .copy(alpha = 0.55f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            applySavedAetherConfig(cfg)
                            connect("aether_manual")
                        }) { Text("اتصال") }
                        OutlinedButton(onClick = {
                            applySavedAetherConfig(cfg)
                            toast(ctx, "انتخاب شد: ${cfg.name}")
                        }) { Text("انتخاب") }
                        OutlinedButton(onClick = { deleteName = cfg.name }) {
                            Text("حذف")
                        }
                    }
                }
            }
        }
        item(key = "foot") { Spacer(Modifier.height(24.dp)) }
    }
}

/** Alias with the other natural name, same screen. */
@Composable
fun AetherSavedConfigsScreen(
    back: () -> Unit,
    connect: (String) -> Unit,
    openSub: (String) -> Unit = {},
) = AetherConfigsScreen(back, connect, openSub)

/**
 * Manual Aether config + WARP key registration (PattNG-style fields,
 * our own code). Everything here really reaches the core: protocol
 * (WIW=gool-classic, WG-over-MASQUE=gool), transport, MASQUE SNI,
 * fragment, ECH, scan, noize, fingerprint TLS flags, opener,
 * exit-node/finalMask/dialMode through the Xray secondary-socks hop,
 * Psiphon/Tor off/chain/reverse/only with correct port allocation,
 * address/port, two-hop peers, IP version, real scan that writes the
 * found endpoint back, editable command, and safe key registration in
 * a separate folder with atomic replacement.
 */
@Composable
fun AetherManualScreen(back: () -> Unit, connect: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }

    val proto = prefStr("aether_manual_proto", "masque")
    val scan = prefStr("scan_mode", "balanced")
    val noize = prefStr("aether_noize", "auto")
    val psiMode = prefStr("aether_manual_psiphon_mode", "off")
    val torMode = prefStr("aether_manual_tor_mode", "off")
    val ipVersion = prefStr("ip_version", "v4")
    val transport = prefStr("aether_manual_transport", "h3")
    val fingerprint = prefStr("aether_fingerprint", "chrome")
    val opener = prefStr("aether_opener", "auto")
    val custom = prefStr("aether_custom_command", "")
    // v6: a manual config that really connected is saved automatically.
    val connState by VpnState.state.collectAsState()
    val activeMethod by VpnState.activeMethod.collectAsState()
    val connectedSince by VpnState.connectedSince.collectAsState()
    LaunchedEffect(connState, activeMethod, connectedSince) {
        if (connState == ConnState.CONNECTED && activeMethod == "aether_manual") {
            saveCurrentAetherConfig()
        }
    }
    val registerChoice = prefStr("aether_register_choice", "all")
    val regFingerprint = prefStr("reg_fingerprint", "chrome")
    // Recompute the displayed command when any field changes.
    val tick = listOf(proto, scan, noize, psiMode, torMode, ipVersion,
        transport, fingerprint, opener, custom,
        prefStr("aether_masque_sni", ""), prefStr("aether_peer_addr", ""),
        prefStr("aether_peer_port", ""), prefStr("country", ""),
        prefStr("aether_outer", ""), prefStr("aether_inner", ""),
        prefStr("aether_gool_peer", ""), prefStr("aether_nat64", ""),
        prefStr("aether_dns", ""), prefStr("aether_exit_loc", ""),
        prefStr("aether_fragment_size", ""), prefStr("aether_fragment_delay", ""),
        prefStr("aether_ech_dns", ""), prefStr("aether_ech_domain", ""),
        prefStr("psiphon_transport", "auto"),
        prefStr("aether_psiphon_cdn_ips", ""), prefStr("aether_psiphon_cdn_sni", ""),
        prefStr("aether_psiphon_cdn_sets", ""), prefStr("aether_psiphon_tactics", ""),
        prefStr("aether_tor_bridges_mode", "auto"),
        prefStr("aether_tor_bridge_lines", ""),
        prefStr("aether_api_address", ""), prefStr("aether_api_sni", ""),
        prefStr("aether_api_host", ""),
        prefBool("aether_ech", false).toString(),
        prefBool("aether_fragment", false).toString(),
        prefBool("aether_psiphon_server_entries", true).toString(),
        prefBool("aether_tor_relays", false).toString()).joinToString("|")
    val command = remember(tick) {
        try { Aether.displayCommand(ctx, Aether.manualArgs(ctx)) }
        catch (_: Exception) { "" }
    }
    var editedCommand by remember(command) { mutableStateOf(command) }
    val registerCommand = remember(registerChoice, regFingerprint,
        prefStr("reg_api_address", ""), prefStr("reg_api_sni", ""),
        prefStr("reg_api_host", ""), prefBool("reg_fragment", false),
        prefStr("reg_fragment_size", ""), prefStr("reg_fragment_delay", ""),
        prefBool("reg_ech", false), prefStr("reg_ech_dns", ""),
        prefStr("reg_ech_domain", "")) {
        try {
            Aether.displayCommand(ctx,
                listOf(Aether.binary(ctx).absolutePath) +
                    Aether.registerArgs(registerChoice))
        } catch (_: Exception) { "" }
    }

    var editedRegisterCommand by remember(registerCommand) {
        mutableStateOf(registerCommand)
    }

    fun copy(text: String) {
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("kurd-aether", text))
        toast(ctx, "کپی شد ✅")
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "head") {
            ScreenHeader(L("aether_manual"), back)
            Text(
                if (Aether.isInstalled(ctx)) "هستهٔ aether داخل برنامه هست ✅"
                else "هستهٔ aether داخل برنامه نیست ❌",
                fontSize = 13.5.sp,
            )
            Spacer(Modifier.height(8.dp))
            TextLine("ملاحظات (اسم این کانفیگ)", "aether_remarks", "")
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                if (!aetherFinalMaskValid(Prefs.str("aether_final_mask", ""))) {
                    toast(ctx, "finalMask باید خالی یا یک JSON درست باشد")
                } else {
                    toast(ctx, "ذخیره شد: ${saveCurrentAetherConfig()} ✅")
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("ذخیرهٔ کانفیگ") }
            Text("همهٔ فیلدها خودکار ذخیره می‌شوند و این کانفیگ هنگام ساخت " +
                "و اتصال موفق هم خودش در «کانفیگ‌های ذخیره‌شده» می‌نشیند.",
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
        }
        item(key = "proto") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("پروتکل", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    ChoiceChips(
                        listOf("masque" to "MASQUE", "wg" to "WireGuard",
                            "wiw" to "WARP-in-WARP", "mim" to "MASQUE-in-MASQUE",
                            "wgmasque" to "WireGuard over MASQUE"),
                        proto,
                    ) { Prefs.setStr("aether_manual_proto", it) }
                    if (proto in listOf("masque", "mim", "wgmasque")) {
                        Text("حمل‌ونقل MASQUE", fontSize = 14.sp)
                        ChoiceChips(
                            listOf("h3" to "HTTP/3", "h2" to "HTTP/2"), transport,
                        ) { Prefs.setStr("aether_manual_transport", it) }
                        TextLine("SNI ماسک", "aether_masque_sni", "www.cloudflare.com")
                        ChoiceChips(
                            listOf("www.cloudflare.com" to "www.cloudflare.com",
                                "chatgpt.com" to "chatgpt.com"),
                            prefStr("aether_masque_sni", "www.cloudflare.com"),
                        ) { Prefs.setStr("aether_masque_sni", it) }
                        SwitchLine("تکه‌تکه‌کردن ClientHello", "aether_fragment",
                            false, "فقط روی HTTP/2")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) {
                                TextLine("اندازهٔ تکه", "aether_fragment_size", "")
                            }
                            Box(Modifier.weight(1f)) {
                                TextLine("تأخیر تکه", "aether_fragment_delay", "")
                            }
                        }
                        SwitchLine("ECH", "aether_ech", false,
                            "ClientHello رمز‌شده (--ech auto)")
                        TextLine("DNS برای ECH", "aether_ech_dns", "udp://1.1.1.1")
                        TextLine("دامنهٔ ECH", "aether_ech_domain", "cloudflare-ech.com")
                        Text("اثر انگشت", fontSize = 14.sp)
                        ChoiceChips(
                            listOf("chrome" to "Chrome", "chrome120" to "Chrome 120",
                                "firefox" to "Firefox", "python" to "Semi-Python",
                                "go" to "Go"),
                            fingerprint,
                        ) { Prefs.setStr("aether_fingerprint", it) }
                        if (transport == "h3") {
                            Text("opener", fontSize = 14.sp)
                            ChoiceChips(
                                listOf("auto" to "خودکار", "stun" to "STUN",
                                    "quic-v2" to "QUIC v2", "off" to "خاموش"),
                                opener,
                            ) { Prefs.setStr("aether_opener", it) }
                        }
                    }
                    Text(L("scan"), fontSize = 14.sp)
                    ChoiceChips(
                        listOf("turbo" to "توربو", "balanced" to L("balanced"),
                            "thorough" to "کامل", "verified" to "مطمئن",
                            "ironclad" to "آهنین"),
                        scan,
                    ) { Prefs.setStr("scan_mode", it) }
                    Text("مبهم‌سازی", fontSize = 14.sp)
                    ChoiceChips(
                        listOf("auto" to "خودکار", "off" to "خاموش",
                            "light" to "سبک", "firewall" to "فایروال",
                            "balanced" to "متعادل", "gfw" to "GFW",
                            "aggressive" to "تهاجمی"),
                        noize,
                    ) { Prefs.setStr("aether_noize", it) }
                }
            }
        }
        item(key = "exit") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("exit-node / finalMask / dialMode",
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text("واقعی‌اند: هسته از هاپ Xray (پورت+۳) بیرون می‌رود و " +
                        "این‌ها روی همان خروجی اعمال می‌شوند. exit-node خالی یعنی " +
                        "freedom؛ یا اسم یک کانفیگ ذخیره‌شده را بنویس.",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                    TextLine("exit-node", "aether_exit_node", "")
                    TextLine("finalMask (JSON خام)", "aether_final_mask", "")
                    TextLine("dialMode", "aether_dial_mode", "")
                    ChoiceChips(
                        listOf("" to "dialMode خالی", "oob.0" to "oob.0"),
                        prefStr("aether_dial_mode", ""),
                    ) { Prefs.setStr("aether_dial_mode", it) }
                    TextLine("tcpUserTimeout", "aether_tcp_user_timeout", "")
                    TextLine("targetStrategy", "aether_target_strategy", "")
                }
            }
        }
        item(key = "chains") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("سایفون", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    ChoiceChips(
                        listOf("off" to "خاموش", "chain" to "داخل تونل",
                            "reverse" to "حامل تونل", "only" to "فقط سایفون"),
                        psiMode,
                    ) { Prefs.setStr("aether_manual_psiphon_mode", it) }
                    if (psiMode != "off") {
                        Text("حمل‌ونقل سایفون", fontSize = 14.sp)
                        ChoiceChips(
                            listOf("auto" to "خودکار", "cdn" to "CDN",
                                "direct" to "مستقیم"),
                            prefStr("psiphon_transport", "auto"),
                        ) { Prefs.setStr("psiphon_transport", it) }
                        TextLine("کشور سایفون (کد دوحرفی، خالی=خودکار)",
                            "country", "")
                        TextLine("CDN IPs", "aether_psiphon_cdn_ips", "")
                        TextLine("CDN SNI", "aether_psiphon_cdn_sni", "")
                        TextLine("CDN sets", "aether_psiphon_cdn_sets", "")
                        TextLine("tactics (0/1)", "aether_psiphon_tactics", "")
                        SwitchLine("فهرست سرور داخلی سایفون",
                            "aether_psiphon_server_entries", true,
                            "--psiphon-server-entries shipped-list")
                    }
                    Text("تور", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    ChoiceChips(
                        listOf("off" to "خاموش", "chain" to "داخل تونل",
                            "reverse" to "حامل تونل", "only" to "فقط تور"),
                        torMode,
                    ) { Prefs.setStr("aether_manual_tor_mode", it) }
                    if (torMode != "off") {
                        Text("پل‌های تور", fontSize = 14.sp)
                        ChoiceChips(
                            listOf("auto" to "خودکار", "on" to "از اول پل",
                                "off" to "بدون پل"),
                            prefStr("aether_tor_bridges_mode", "auto"),
                        ) { Prefs.setStr("aether_tor_bridges_mode", it) }
                        TextLine("خط پل (هر خط یکی)", "aether_tor_bridge_lines", "")
                        SwitchLine("رله‌های تور", "aether_tor_relays", false)
                    }
                }
            }
        }
        item(key = "peer") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("سرور و شبکه", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) {
                            TextLine("نشانی سرور", "aether_peer_addr", "")
                        }
                        Box(Modifier.weight(1f)) {
                            TextLine("پورت سرور", "aether_peer_port", "")
                        }
                    }
                    Text("خالی = اسکن خودکار سرور", fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    if (proto in listOf("wiw", "mim")) {
                        TextLine("هاپ بیرونی (آی‌پی:پورت)", "aether_outer", "")
                        TextLine("هاپ داخلی (آی‌پی:پورت)", "aether_inner", "")
                    }
                    if (proto == "wgmasque") {
                        TextLine("اندپوینت وایرگارد داخلی", "aether_gool_peer", "")
                        TextLine("NAT64 (کشور یا off)", "aether_nat64", "")
                    }
                    Text("نسخهٔ IP", fontSize = 14.sp)
                    ChoiceChips(
                        listOf("v4" to "IPv4", "v6" to "IPv6", "both" to "هر دو"),
                        ipVersion,
                    ) { Prefs.setStr("ip_version", it) }
                    TextLine("DNS داخل تونل", "aether_dns", "")
                    TextLine("کشور خروجی اجباری (مثل !IR)", "aether_exit_loc", "")
                    TextLine("پورت شنود", "local_port", "10808", numeric = true)
                    Text("نشانی شنود", fontSize = 14.sp)
                    ChoiceChips(
                        listOf("local" to "127.0.0.1", "lan" to "0.0.0.0 (شبکهٔ محلی)"),
                        if (prefBool("lan_share", false)) "lan" else "local",
                    ) { Prefs.setBool("lan_share", it == "lan") }
                }
            }
        }
        item(key = "api") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("API وارپ (خالی = خود هسته تصمیم می‌گیرد)",
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    TextLine("نشانی API", "aether_api_address", "")
                    TextLine("نام سرور SNI", "aether_api_sni", "")
                    TextLine("میزبان API", "aether_api_host", "")
                    ChoiceChips(
                        listOf("" to "خودکار (پیشنهادی)",
                            "api.devices.cloudflare.com" to "api.devices.cloudflare.com",
                            "api.cloudflareclient.com" to "api.cloudflareclient.com"),
                        prefStr("aether_api_host", ""),
                    ) { Prefs.setStr("aether_api_host", it) }
                }
            }
        }
        item(key = "cmd") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("فرمان Aether", fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = editedCommand,
                        onValueChange = { editedCommand = it },
                        modifier = Modifier.fillMaxWidth().height(110.dp),
                        textStyle = androidx.compose.ui.text.TextStyle(
                            fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    )
                    Text("اگر فرمان را دستی عوض کنی، همان اجرا می‌شود؛ " +
                        "«استفاده از تنظیمات» برش می‌گرداند.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { copy(editedCommand) }) {
                            Text(L("copy"))
                        }
                        OutlinedButton(onClick = {
                            Prefs.setStr("aether_custom_command", "")
                            editedCommand = command
                        }) { Text("استفاده از تنظیمات") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = busy.isEmpty(), onClick = {
                            busy = "scan"; result = "در حال اسکن سرور… (تا ۸ دقیقه)"
                            scope.launch {
                                val r = Aether.scanOnce(ctx)
                                if (r.isSuccess) saveCurrentAetherConfig()
                                result = r.getOrNull()?.let {
                                    "سرور پیدا شد و در فیلد نشانی/پورت نوشته شد: $it ✅"
                                } ?: "اسکن نشد: ${r.exceptionOrNull()?.message}"
                                busy = ""
                            }
                        }) { Text("اسکن سرور") }
                        if (busy == "scan") {
                            OutlinedButton(onClick = { Aether.cancelScan() }) {
                                Text("لغو اسکن")
                            }
                        }
                    }
                    Button(onClick = {
                        if (!aetherFinalMaskValid(
                                Prefs.str("aether_final_mask", ""))) {
                            toast(ctx, "finalMask باید خالی یا یک JSON درست باشد")
                            return@Button
                        }
                        if (editedCommand.trim() != command.trim()) {
                            Prefs.setStr("aether_custom_command", editedCommand.trim())
                        } else {
                            Prefs.setStr("aether_custom_command", "")
                        }
                        // v6: building/connecting saves the config by itself.
                        saveCurrentAetherConfig()
                        // v5.1: manual Aether is its own independent method.
                        Prefs.setSelectedMethod("aether_manual")
                        connect("aether_manual")
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text("اتصال با همین کانفیگ دستی")
                    }
                    if (result.isNotBlank()) Text(result, fontSize = 13.5.sp)
                }
            }
        }
        item(key = "register") {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("دریافت کلیدهای جدید WARP",
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text("کلید تازه در پوشهٔ جدا ساخته می‌شود و فقط بعد از موفقیت " +
                        "جای کلید قبلی می‌نشیند؛ هنگام اتصال زنده ممنوع است.",
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                    ChoiceChips(
                        listOf(
                            "all" to "همه", "wg" to "WireGuard",
                            "masque" to "MASQUE", "wiw" to "WARP-in-WARP",
                            "mim" to "MASQUE-in-MASQUE",
                            "gool" to "WireGuard over MASQUE",
                        ),
                        registerChoice,
                    ) { Prefs.setStr("aether_register_choice", it) }
                    TextLine("نشانی API", "reg_api_address", "")
                    TextLine("نام سرور SNI", "reg_api_sni", "")
                    TextLine("میزبان API (خالی=خودکار)", "reg_api_host", "")
                    ChoiceChips(
                        listOf("" to "خودکار (پیشنهادی)",
                            "api.devices.cloudflare.com" to "api.devices.cloudflare.com",
                            "api.cloudflareclient.com" to "api.cloudflareclient.com"),
                        prefStr("reg_api_host", ""),
                    ) { Prefs.setStr("reg_api_host", it) }
                    SwitchLine("تکه‌تکه‌کردن ClientHello", "reg_fragment", false,
                        "روی تماس‌های API وارپ")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) {
                            TextLine("اندازهٔ تکه", "reg_fragment_size", "")
                        }
                        Box(Modifier.weight(1f)) {
                            TextLine("تأخیر تکه", "reg_fragment_delay", "")
                        }
                    }
                    SwitchLine("ECH", "reg_ech", false, "--ech auto روی API")
                    TextLine("DNS برای ECH", "reg_ech_dns", "udp://1.1.1.1")
                    TextLine("دامنهٔ ECH", "reg_ech_domain", "cloudflare-ech.com")
                    Text("اثر انگشت", fontSize = 14.sp)
                    ChoiceChips(
                        listOf("chrome" to "Chrome", "chrome120" to "Chrome 120",
                            "firefox" to "Firefox", "python" to "Semi-Python",
                            "go" to "Go"),
                        regFingerprint,
                    ) { Prefs.setStr("reg_fingerprint", it) }
                    TextLine("exit-node", "reg_exit_node", "")
                    TextLine("finalMask (JSON خام)", "reg_final_mask", "")
                    TextLine("dialMode", "reg_dial_mode", "")
                    ChoiceChips(
                        listOf("" to "dialMode خالی", "oob.0" to "oob.0"),
                        prefStr("reg_dial_mode", ""),
                    ) { Prefs.setStr("reg_dial_mode", it) }
                    TextLine("tcpUserTimeout", "reg_tcp_user_timeout", "")
                    TextLine("targetStrategy", "reg_target_strategy", "")
                    Text("فرمان دریافت کلید", fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = editedRegisterCommand,
                        onValueChange = { editedRegisterCommand = it },
                        modifier = Modifier.fillMaxWidth().height(90.dp),
                        textStyle = androidx.compose.ui.text.TextStyle(
                            fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    )
                    Text("اگر فرمان را دستی عوض کنی باید --register داشته باشد؛ " +
                        "«استفاده از تنظیمات» برش می‌گرداند.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { copy(editedRegisterCommand) }) {
                            Text(L("copy"))
                        }
                        OutlinedButton(onClick = {
                            Prefs.setStr("reg_custom_command", "")
                            editedRegisterCommand = registerCommand
                        }) { Text("استفاده از تنظیمات") }
                        Button(enabled = busy.isEmpty(), onClick = {
                            if (!aetherFinalMaskValid(
                                    Prefs.str("reg_final_mask", ""))) {
                                toast(ctx,
                                    "finalMask باید خالی یا یک JSON درست باشد")
                                return@Button
                            }
                            val edited = editedRegisterCommand.trim()
                            if (edited != registerCommand.trim()) {
                                if (!edited.contains("--register")) {
                                    toast(ctx, "فرمان دستی باید --register داشته باشد")
                                    return@Button
                                }
                                Prefs.setStr("reg_custom_command", edited)
                            } else {
                                Prefs.setStr("reg_custom_command", "")
                            }
                            busy = "register"; result = "در حال گرفتن کلید جدید WARP…"
                            scope.launch {
                                val r = Aether.registerKeys(ctx, registerChoice)
                                if (r.isSuccess) saveCurrentAetherConfig()
                                result = r.getOrNull()
                                    ?: "نشد: ${r.exceptionOrNull()?.message}"
                                busy = ""
                            }
                        }) { Text("دریافت کلید") }
                    }
                }
            }
        }
        item(key = "log") {
            val lines by LogStore.flow.collectAsState()
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("لاگ", Modifier.weight(1f),
                            fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        OutlinedButton(onClick = { copy(LogStore.dump("ALL")) }) {
                            Text(L("copy"))
                        }
                    }
                    lines.takeLast(40).forEach { line ->
                        Text("${line.time} [${line.tag}] ${line.text}",
                            fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                            color = if (line.level == "error") Color(0xFFE53935)
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f))
                    }
                    if (lines.isEmpty()) Text("هنوز لاگی نیست.", fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
