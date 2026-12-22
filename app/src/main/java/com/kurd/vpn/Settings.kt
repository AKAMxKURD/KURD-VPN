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

@Composable
internal fun TextLine(title: String, key: String, def: String, numeric: Boolean = false) {
    var value by remember(key) { mutableStateOf(Prefs.str(key, def)) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value, { value = it }, Modifier.weight(1f),
                singleLine = true)
            Button(onClick = {
                if (numeric) Prefs.setInt(key, value.toIntOrNull() ?: def.toIntOrNull() ?: 0)
                else Prefs.setStr(key, value.trim())
            }) { Text("ذخیره") }
        }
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
                    "فقط در حالت پروکسی ممکن است")
            }
        }
        item(key = "conn") {
            SectionCard("اتصال", if (prefBool("proxy_only", false)) "پروکسی" else "تونل کامل",
                open == "conn", { toggle("conn") }) {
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
                SwitchLine("کلید قطع (fail-closed)", "fail_closed", false,
                    "اگر اتصال بمیرد، تونل مسدود می‌ماند تا نشت نکنی")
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
                OutlinedButton(onClick = { openSub("aether") }) {
                    Text(L("aether_manual"))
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
    val registerChoice = prefStr("aether_register_choice", "all")
    val regFingerprint = prefStr("reg_fingerprint", "chrome")
    // Recompute the displayed command when any field changes.
    val tick = listOf(proto, scan, noize, psiMode, torMode, ipVersion,
        transport, fingerprint, opener, custom,
        prefStr("aether_masque_sni", ""), prefStr("aether_peer_addr", ""),
        prefStr("aether_peer_port", ""), prefStr("country", ""),
        prefBool("aether_ech", false).toString(),
        prefBool("aether_fragment", false).toString()).joinToString("|")
    val command = remember(tick) {
        try { Aether.displayCommand(ctx, Aether.manualArgs(ctx)) }
        catch (_: Exception) { "" }
    }
    var editedCommand by remember(command) { mutableStateOf(command) }
    val registerCommand = remember(registerChoice, regFingerprint,
        prefStr("reg_api_host", ""), prefBool("reg_ech", false)) {
        try {
            Aether.displayCommand(ctx,
                listOf(Aether.binary(ctx).absolutePath) +
                    Aether.registerArgs(registerChoice))
        } catch (_: Exception) { "" }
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
                        if (editedCommand.trim() != command.trim()) {
                            Prefs.setStr("aether_custom_command", editedCommand.trim())
                        } else {
                            Prefs.setStr("aether_custom_command", "")
                        }
                        val methodId = when {
                            torMode in listOf("chain", "only") -> "tor"
                            psiMode in listOf("chain", "only") -> "psiphon"
                            proto == "wiw" -> "wiw"
                            proto == "wgmasque" -> "gool"
                            else -> proto
                        }
                        Prefs.setSelectedMethod(methodId)
                        Prefs.setBool("aether_manual_once", true)
                        connect(methodId)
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
                    Text("فرمان دریافت کلید", fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text(registerCommand, fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { copy(registerCommand) }) {
                            Text(L("copy"))
                        }
                        Button(enabled = busy.isEmpty(), onClick = {
                            busy = "register"; result = "در حال گرفتن کلید جدید WARP…"
                            scope.launch {
                                val r = Aether.registerKeys(ctx, registerChoice)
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
