package com.kurd.vpn

import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.V2Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * v6.4.0 — V2RayNG-style sections akma asked for (photos 1000136507,
 * 1000136509/6510, 1000136514-6516, 1000136521/6523/6525): a simple
 * menu list with ONLY اشتراک‌ها / تنظیمات مسیریابی / تنظیمات, shared
 * by v2kurd and کانفیگ رایگان with separate stored data per scope.
 * Design learned from his screenshots only; no reference code copied.
 */

@Composable
fun V2MenuScreen(scope: String, title: String, back: () -> Unit,
                 open: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        MenuHeader(title, back)
        Spacer(Modifier.height(18.dp))
        MenuRow("▦", tr("اشتراک‌ها", "Subscriptions", "بەشدارییەکان")) {
            open("subs")
        }
        MenuRow("⑂", tr("تنظیمات مسیریابی", "Routing settings",
            "ڕێکخستنی ڕێڕەوی")) { open("routing") }
        MenuRow("⚙", tr("تنظیمات", "Settings", "ڕێکخستن")) {
            open("settings")
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHelpChip(if (scope == "free") "free" else "v2kurd")
        }
    }
}

@Composable
fun MenuHeader(title: String, back: () -> Unit,
               actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        CloseButton(back)
        Spacer(Modifier.width(12.dp))
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f), maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
private fun MenuRow(icon: String, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .clickable { onClick() }.padding(horizontal = 8.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(icon, fontSize = 22.sp, modifier = Modifier.width(44.dp))
        Text(label, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun IconBtn(glyph: String, desc: String, onClick: () -> Unit) {
    Box(Modifier.size(40.dp).clip(CircleShape).clickable { onClick() },
        contentAlignment = Alignment.Center) {
        Text(glyph, fontSize = 19.sp)
    }
}

// ---------------- subscriptions ----------------

@Composable
fun SubsScreen(scope: String, back: () -> Unit,
               onUpdate: suspend (V2Settings.Sub) -> Int) {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    var tick by remember { mutableIntStateOf(0) }
    val subs = remember(tick) { V2Settings.subs(scope) }
    var editSub by remember { mutableStateOf<V2Settings.Sub?>(null) }
    var deleteSub by remember { mutableStateOf<V2Settings.Sub?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    // Busy is app-level: subscription update runs on AppScope
    // and survives leaving this screen (v6.13.58 fix).
    val busyMap by SectionTasks.busy.collectAsState()
    val busy = busyMap["subs_$scope"] ?: ""

    fun persist(list: List<V2Settings.Sub>) {
        V2Settings.saveSubs(scope, list); tick++
    }
    fun updateOne(sub: V2Settings.Sub) {
        SectionTasks.tryJob("subs_$scope", sub.id,
            "آپدیت اشتراک در پس‌زمینه ادامه دارد") {
            val n = onUpdate(sub)
            if (n >= 0) {
                sub.updatedAt = System.currentTimeMillis()
                V2Settings.saveSubs(scope, V2Settings.subs(scope).map {
                    if (it.id == sub.id) sub else it })
                tick++
                toast(appCtx, tr("$n کانفیگ از اشتراک آمد",
                    "$n configs from subscription", "$n کانفیگ هات"))
            } else toast(appCtx, tr("اشتراک دانلود نشد",
                "Subscription download failed", "دانەگیرا"))
        }
    }
    fun updateAll() {
        SectionTasks.tryJob("subs_$scope", "all",
            "آپدیت اشتراک‌ها در پس‌زمینه ادامه دارد") {
            var total = 0
            for (sub in V2Settings.subs(scope).filter { it.enabled }) {
                val n = onUpdate(sub)
                if (n >= 0) {
                    total += n
                    sub.updatedAt = System.currentTimeMillis()
                    V2Settings.saveSubs(scope, V2Settings.subs(scope)
                        .map { if (it.id == sub.id) sub else it })
                }
            }
            tick++
            toast(appCtx, tr("اشتراک‌ها به‌روز شد: $total کانفیگ تازه",
                "Subscriptions updated: $total new configs",
                "نوێکرانەوە: $total"))
        }
    }

    if (showAdd || editSub != null) {
        val editing = editSub
        var name by remember(editing?.id) {
            mutableStateOf(editing?.name ?: "") }
        var url by remember(editing?.id) {
            mutableStateOf(editing?.url ?: "") }
        AlertDialog(
            onDismissRequest = { showAdd = false; editSub = null },
            title = { Text(if (editing == null)
                tr("افزودن اشتراک", "Add subscription", "زیادکردنی بەشداری")
                else tr("ویرایش اشتراک", "Edit subscription",
                    "دەستکاری بەشداری")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(name, { name = it },
                        label = { Text(tr("نام", "Name", "ناو")) },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(url, { url = it },
                        label = { Text("URL") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    val list = V2Settings.subs(scope)
                    if (editing == null) {
                        if (list.any { it.url == url.trim() }) {
                            toast(ctx, tr("این اشتراک قبلاً هست.",
                                "Already added.", "پێشتر هەیە."))
                        } else {
                            val ns = V2Settings.Sub(
                                UUID.randomUUID().toString(),
                                name.ifBlank {
                                    V2Settings.nextSubName(scope) },
                                url.trim())
                            list.add(ns)
                            persist(list)
                            updateOne(ns)
                        }
                    } else {
                        for (i in list.indices) if (list[i].id == editing.id)
                            list[i] = editing.copy(
                                name = name, url = url.trim())
                    }
                    persist(list); showAdd = false; editSub = null
                }, enabled = url.isNotBlank()) {
                    Text(tr("ذخیره", "Save", "پاشەکەوت"))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAdd = false; editSub = null }) {
                    Text(tr("لغو", "Cancel", "هەڵوەشاندنەوە"))
                }
            })
    }
    deleteSub?.let { sub ->
        AlertDialog(onDismissRequest = { deleteSub = null },
            title = { Text(tr("حذف اشتراک؟", "Delete subscription?",
                "سڕینەوەی بەشداری؟")) },
            text = { Text(sub.name + tr(
                "\nکانفیگ‌های این اشتراک هم حذف می‌شوند (ذخیره‌شده‌ها می‌مانند).",
                "\nIts configs are deleted too (saved stay).",
                "")) },
            confirmButton = {
                Button(onClick = {
                    persist(V2Settings.subs(scope)
                        .filter { it.id != sub.id })
                    if (scope == "v2kurd") {
                        val kept = V2Store.load()
                            .filter { it.sub != sub.url || it.saved }
                        V2Store.save(kept)
                    }
                    deleteSub = null
                }) { Text(tr("حذف", "Delete", "سڕینەوە")) }
            },
            dismissButton = {
                TextButton(onClick = { deleteSub = null }) {
                    Text(tr("نه", "No", "نەخێر"))
                }
            })
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        MenuHeader(tr("اشتراک‌ها", "Subscriptions", "بەشدارییەکان"), back) {
            IconBtn("＋", "add") { showAdd = true }
            Box {
                IconBtn("⋮", "menu") { menuOpen = true }
                DropdownMenu(menuOpen, { menuOpen = false }) {
                    DropdownMenuItem(text = { Text(tr(
                        "به‌روزرسانی گروه فعلی اشتراک",
                        "Update current subscription group",
                        "نوێکردنەوەی گرووپی ئێستا")) },
                        onClick = { menuOpen = false; updateAll() })
                }
            }
        }
        if (busy.isNotEmpty()) Text(
            tr("در حال به‌روزرسانی…", "Updating…", "نوێ دەکرێتەوە…"),
            color = Color(0xFFFFC107), fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (subs.isEmpty()) item(key = "empty") {
                GlassPanel(Modifier.fillMaxWidth()) {
                    Text(tr("اشتراکی نیست؛ با + یکی اضافه کن.",
                        "No subscriptions; add one with +.",
                        "بەشداری نییە؛ بە + یەکێک زیاد بکە."),
                        fontSize = 14.sp)
                }
            }
            items(subs, key = { it.id }) { sub ->
                GlassPanel(Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(sub.name, fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f), maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            IconBtn("⟳", "update") { updateOne(sub) }
                            IconBtn("↗", "share") { shareText(ctx, sub.url) }
                            IconBtn("✎", "edit") { editSub = sub }
                            IconBtn("🗑", "delete") { deleteSub = sub }
                        }
                        Ltr {
                            Text(sub.url, fontSize = 12.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurface
                                    .copy(alpha = 0.6f))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(sub.enabled, { on ->
                                persist(V2Settings.subs(scope).map {
                                    if (it.id == sub.id)
                                        it.copy(enabled = on) else it })
                            })
                            Spacer(Modifier.width(10.dp))
                            Column {
                                if (sub.usage.isNotBlank())
                                    Text(sub.usage, fontSize = 12.sp)
                                if (sub.updatedAt > 0) Text(
                                    SimpleDateFormat("yyyy-MM-dd HH:mm",
                                        Locale.US).format(Date(sub.updatedAt)),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme
                                        .onSurface.copy(alpha = 0.6f))
                            }
                        }
                    }
                }
            }
            item(key = "foot") { Spacer(Modifier.height(10.dp)) }
        }
    }
}

// ---------------- routing ----------------

@Composable
fun RoutingScreen(scope: String, back: () -> Unit) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val rules = remember(tick) { V2Settings.rules(scope) }
    var strategy by remember {
        mutableStateOf(V2Settings.domainStrategy(scope)) }
    var showStrategy by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var editRule by remember { mutableStateOf<V2Settings.Rule?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }
    var qrText by remember { mutableStateOf("") }
    val qrLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) com.kurd.vpn.core.AppScope.launch("خواندن QR") {
            val decoded = withContext(Dispatchers.IO) {
                QrScan.decode(ctx.applicationContext, uri)
            }
            if (decoded.isNullOrBlank()) toast(ctx.applicationContext, tr(
                "توی این عکس QR پیدا نشد",
                "No QR code found in that image",
                "لەم وێنەیەدا QR نەدۆزرایەوە"))
            else qrText = decoded
        }
    }

    fun persist(list: List<V2Settings.Rule>) {
        V2Settings.saveRules(scope, list); tick++
    }
    fun clipboardText(): String = try {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
            as ClipboardManager
        cm.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
    } catch (_: Throwable) { "" }
    fun importJson(text: String): Boolean = try {
        val arr = JSONArray(text.trim())
        val list = mutableListOf<V2Settings.Rule>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list += V2Settings.Rule(
                o.optString("id", UUID.randomUUID().toString()),
                o.optString("title", "rule"), o.optString("detail"),
                o.optString("action", "direct"),
                o.optBoolean("enabled", true))
        }
        if (list.isEmpty()) false else { persist(list); true }
    } catch (_: Throwable) { false }
    fun exportJson(): String {
        val arr = JSONArray()
        rules.forEach { r ->
            arr.put(JSONObject().put("id", r.id).put("title", r.title)
                .put("detail", r.detail).put("action", r.action)
                .put("enabled", r.enabled))
        }
        return arr.toString()
    }

    if (showStrategy) {
        AlertDialog(onDismissRequest = { showStrategy = false },
            title = { Text(tr("استراتژی دامنه", "Domain strategy",
                "ستراتیژی دۆمەین")) },
            text = {
                Column {
                    listOf("AsIs", "IPIfNonMatch", "IPOnDemand")
                        .forEach { opt ->
                            Row(Modifier.fillMaxWidth().clip(
                                RoundedCornerShape(12.dp)).clickable {
                                strategy = opt
                                V2Settings.setStr(scope,
                                    "domain_strategy", opt)
                                showStrategy = false
                            }.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(if (strategy == opt) "◉" else "○",
                                    fontSize = 20.sp)
                                Spacer(Modifier.width(12.dp))
                                Text(opt, fontSize = 16.sp)
                            }
                        }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showStrategy = false }) {
                    Text(tr("لغو", "Cancel", "هەڵوەشاندنەوە"))
                }
            })
    }
    if (showAdd || editRule != null) {
        val editing = editRule
        var title by remember(editing?.id) {
            mutableStateOf(editing?.title ?: "") }
        var detail by remember(editing?.id) {
            mutableStateOf(editing?.detail ?: "") }
        var action by remember(editing?.id) {
            mutableStateOf(editing?.action ?: "direct") }
        AlertDialog(
            onDismissRequest = { showAdd = false; editRule = null },
            title = { Text(tr("قانون مسیریابی", "Routing rule",
                "یاسای ڕێڕەوی")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(title, { title = it },
                        label = { Text(tr("نام", "Name", "ناو")) },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(detail, { detail = it },
                        label = { Text("domain:ir, ip:1.2.3.0/24, port:443") },
                        modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("direct", "block").forEach { a ->
                            SmallChip(if (action == a) "● $a" else a) {
                                action = a
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val list = V2Settings.rules(scope).toMutableList()
                    if (editing == null) list.add(V2Settings.Rule(
                        "custom_" + UUID.randomUUID().toString().take(8),
                        title.ifBlank { "rule" }, detail, action, true))
                    else for (i in list.indices)
                        if (list[i].id == editing.id) list[i] =
                            editing.copy(title = title, detail = detail,
                                action = action)
                    persist(list); showAdd = false; editRule = null
                }) { Text(tr("ذخیره", "Save", "پاشەکەوت")) }
            },
            dismissButton = {
                TextButton(onClick = { showAdd = false; editRule = null }) {
                    Text(tr("لغو", "Cancel", "هەڵوەشاندنەوە"))
                }
            })
    }
    if (showQr) {
        AlertDialog(onDismissRequest = { showQr = false },
            title = { Text(tr("وارد کردن مجموعه قوانین از کد QR",
                "Import rules from QR code", "هێنانی یاساکان لە QR")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr("1. با «QR از گالری» عکس کد را انتخاب کن تا خوانده شود.\n2. یا متن کد QR را اینجا بچسبان.",
                        "1. Pick the QR image from gallery.\n2. Or paste the QR text here.",
                        "1. وێنەی QR لە گالێری هەڵبژێرە.\n2. یان دەقەکە بچەسپێنە."),
                        fontSize = 13.sp)
                    Button(onClick = {
                        qrLauncher.launch(arrayOf("image/*"))
                    }) {
                        Text(tr("QR از گالری", "QR from gallery",
                            "QR لە گالێری"))
                    }
                    OutlinedTextField(qrText, { qrText = it },
                        modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    val ok = importJson(qrText); showQr = false; qrText = ""
                    toast(ctx, if (ok) tr("قوانین وارد شد", "Rules imported",
                        "یاساکان هێنران") else tr("متن قوانین درست نیست",
                        "Invalid rules text", "دەقەکە دروست نییە"))
                }) { Text(tr("وارد کردن", "Import", "هێنان")) }
            },
            dismissButton = {
                TextButton(onClick = { showQr = false }) {
                    Text(tr("لغو", "Cancel", "هەڵوەشاندنەوە"))
                }
            })
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        MenuHeader(tr("تنظیمات مسیریابی", "Routing settings",
            "ڕێکخستنی ڕێڕەوی"), back) {
            IconBtn("＋", "add") { showAdd = true }
            Box {
                IconBtn("⋮", "menu") { menuOpen = true }
                DropdownMenu(menuOpen, { menuOpen = false }) {
                    DropdownMenuItem(text = { Text(tr(
                        "وارد کردن مجموعه قوانین از پیش تعریف شده",
                        "Import predefined rules", "هێنانی یاسا ئامادەکان")) },
                        onClick = {
                            menuOpen = false
                            persist(V2Settings.defaultRules())
                        })
                    DropdownMenuItem(text = { Text(tr(
                        "وارد کردن مجموعه قوانین از کلیپ بورد",
                        "Import rules from clipboard",
                        "هێنانی یاساکان لە کلیپبۆرد")) },
                        onClick = {
                            menuOpen = false
                            val ok = importJson(clipboardText())
                            toast(ctx, if (ok) tr("قوانین وارد شد",
                                "Rules imported", "یاساکان هێنران")
                                else tr("متن قوانین درست نیست",
                                    "Invalid rules text", "دەقەکە دروست نییە"))
                        })
                    DropdownMenuItem(text = { Text(tr(
                        "وارد کردن مجموعه قوانین از کد QR",
                        "Import rules from QR code", "هێنانی یاساکان لە QR")) },
                        onClick = { menuOpen = false; showQr = true })
                    DropdownMenuItem(text = { Text(tr(
                        "صادر کردن مجموعه قوانین به کلیپ بورد",
                        "Export rules to clipboard",
                        "ناردنی یاساکان بۆ کلیپبۆرد")) },
                        onClick = {
                            menuOpen = false
                            copyText(ctx, "rules", exportJson())
                        })
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .clickable { showStrategy = true }.padding(12.dp)) {
            Text(tr("استراتژی دامنه", "Domain strategy", "ستراتیژی دۆمەین"),
                fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text(strategy, fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.6f))
        }
        Spacer(Modifier.height(8.dp))
        Text(tr("تنظیمات قانون مسیریابی", "Routing rule settings",
            "ڕێکخستنی یاسای ڕێڕەوی"), fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold)
        Text(tr("قانون‌ها واقعاً روی کانفیگ موتور اعمال می‌شوند. در sing-box قانون‌های geo با معادل داخلی اجرا می‌شوند.",
            "Rules really apply to the core config. On sing-box geo rules use built-in equivalents.",
            "یاساکان بەڕاستی جێبەجێ دەبن."),
            fontSize = 12.sp, color = MaterialTheme.colorScheme
                .onBackground.copy(alpha = 0.6f))
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(rules, key = { it.id }) { rule ->
                GlassPanel(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Ltr {
                                Text(rule.title, fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                            }
                            if (rule.detail.isNotBlank()) Ltr {
                                Text(rule.detail, fontSize = 12.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme
                                        .onSurface.copy(alpha = 0.65f))
                            }
                            Text(rule.action, fontSize = 12.5.sp,
                                color = Color(0xFFFF7A1A),
                                fontWeight = FontWeight.Bold)
                        }
                        IconBtn("✎", "edit") { editRule = rule }
                        Switch(rule.enabled, { on ->
                            persist(V2Settings.rules(scope).map {
                                if (it.id == rule.id)
                                    it.copy(enabled = on) else it })
                        })
                    }
                }
            }
            item(key = "foot") { Spacer(Modifier.height(10.dp)) }
        }
    }
}

// ---------------- settings ----------------

@Composable
private fun SectionTitle(text: String) {
    Spacer(Modifier.height(18.dp))
    Text(text, fontSize = 17.sp, fontWeight = FontWeight.Bold,
        color = Color(0xFFFFB74D))
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun SwitchRow(scope: String, name: String, label: String,
                      sub: String = "", def: Boolean = false,
                      enabled: Boolean = true, tick: () -> Unit) {
    var on by remember(scope, name) {
        mutableStateOf(V2Settings.bool(scope, name, def)) }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.5.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(
                    alpha = if (enabled) 1f else 0.45f))
            if (sub.isNotBlank()) Text(sub, fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.6f))
            if (!enabled && name !in listOf("root_mode", "root_share",
                    "hev_tun", "local_proxy"))
                Text(tr("فعلاً فعال نیست", "Not active yet",
                    "هێشتا چالاک نییە"), fontSize = 12.sp,
                    color = Color(0xFFFFB74D))
        }
        Switch(on, { v ->
            on = v; V2Settings.setBool(scope, name, v); tick()
        }, enabled = enabled)
    }
}

@Composable
private fun TextRow(scope: String, name: String, label: String,
                    def: String, tick: () -> Unit,
                    enabled: Boolean = true) {
    var value by remember(scope, name) {
        mutableStateOf(V2Settings.str(scope, name, def)) }
    var show by remember { mutableStateOf(false) }
    if (show) {
        var draft by remember { mutableStateOf(value) }
        AlertDialog(onDismissRequest = { show = false },
            title = { Text(label) },
            text = {
                OutlinedTextField(draft, { draft = it },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                Button(onClick = {
                    val n = draft.trim().toIntOrNull()
                    val ok = when (name) {
                        "local_port" -> n != null && n in 1024..65520
                        "mtu" -> draft.isBlank() ||
                            (n != null && n in 576..1500)
                        else -> true
                    }
                    if (ok) {
                        value = draft
                        V2Settings.setStr(scope, name, draft)
                        if (name == "local_port" && n != null)
                            Prefs.setInt("local_port", n)
                        show = false; tick()
                    }
                }) { Text(tr("ذخیره", "Save", "پاشەکەوت")) }
            },
            dismissButton = {
                TextButton(onClick = { show = false }) {
                    Text(tr("لغو", "Cancel", "هەڵوەشاندنەوە"))
                }
            })
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .clickable(enabled = enabled) { show = true }
        .padding(vertical = 10.dp)) {
        Text(label, fontSize = 15.5.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(
                alpha = if (enabled) 1f else 0.45f))
        if (!enabled) Text(tr("فعلاً فعال نیست", "Not active yet",
            "هێشتا چالاک نییە"), fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onBackground
                .copy(alpha = 0.6f))
        Ltr {
            Text(value.ifBlank { "—" }, fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.onBackground
                    .copy(alpha = 0.6f))
        }
    }
}

@Composable
private fun ChoiceRow(scope: String, name: String, label: String,
                      options: List<Pair<String, String>>, def: String,
                      tick: () -> Unit, enabled: Boolean = true,
                      onPick: ((String) -> Unit)? = null) {
    var value by remember(scope, name) {
        mutableStateOf(V2Settings.str(scope, name, def)) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(label, fontSize = 15.5.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(
                alpha = if (enabled) 1f else 0.45f))
        if (!enabled) Text(tr("فعلاً فعال نیست", "Not active yet",
            "هێشتا چالاک نییە"), fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onBackground
                .copy(alpha = 0.6f))
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (v, text) ->
                SmallChip(if (value == v) "● $text" else text) {
                    if (enabled) {
                        value = v; V2Settings.setStr(scope, name, v)
                        // v6.11.16: language really applies app-wide.
                        if (name == "language") Prefs.setStr("language", v)
                        onPick?.invoke(v)
                        tick()
                    }
                }
            }
        }
    }
}

@Composable
fun V2SettingsScreen(scope: String, back: () -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    val bump: () -> Unit = { tick++ }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        MenuHeader(tr("تنظیمات", "Settings", "ڕێکخستن"), back)
        LazyColumn(Modifier.weight(1f)) {
            item(key = "all") {
                SectionTitle(tr("تنظیمات رابط کاربری", "UI settings",
                    "ڕێکخستنی ڕووکار"))
                SwitchRow(scope, "ui_speed",
                    tr("فعال کردن نمایش سرعت", "Show speed",
                        "پیشاندانی خێرایی"),
                    tr("سرعت فعلی در اعلان و خانه نشان داده می‌شود.",
                        "Current speed in notification and home.",
                        "خێرایی ئێستا پیشان دەدرێت."), true, tick = bump)
                SwitchRow(scope, "confirm_delete",
                    tr("تایید حذف کانفیگ", "Confirm config deletion",
                        "پشتڕاستکردنەوەی سڕینەوە"),
                    tr("حذف کانفیگ نیاز به تایید دوم دارد.",
                        "Deleting a config needs a second confirm.",
                        "سڕینەوە پشتڕاستکردنەوەی دەوێت."), true, tick = bump)



                ChoiceRow(scope, "language",
                    tr("زبان", "Language", "زمان"),
                    listOf("fa" to "فارسی", "en" to "English",
                        "ckb" to "کوردی"), "fa", bump)

                SectionTitle(tr("تنظیمات VPN", "VPN settings",
                    "ڕێکخستنی VPN"))
                SwitchRow(scope, "ipv6", tr("فعال کردن IPv6",
                    "Enable IPv6", "چالاککردنی IPv6"),
                    tr("آدرس و مسیرهای IPv6 را به رابط VPN اضافه کنید.",
                        "Add IPv6 address/routes to the VPN interface.",
                        "ناونیشانی IPv6 زیاد بکە."), true, tick = bump)
                SwitchRow(scope, "quic_reject",
                    tr("جلوگیری از هنگ Gemini/YouTube",
                        "Stop Gemini/YouTube hanging",
                        "ڕێگری لە هەڵواسینی Gemini/YouTube"),
                    tr("مسیر مردهٔ QUIC سریع بسته می‌شود تا برنامه " +
                        "فوراً از راه سالم برود و هنگ نکند.",
                        "Dead QUIC path is cut fast; apps fall back at once.",
                        "ڕێگای مردووی QUIC خێرا دەبڕدرێت."),
                    true, tick = bump)
                SwitchRow(scope, "prefer_ipv6", tr("ترجیح دادن IPv6",
                    "Prefer IPv6", "پێشخستنی IPv6"),
                    tr("هنگام بازیابی نام دامنه، آدرس‌های IPv6 را ترجیح دهید.",
                        "Prefer IPv6 addresses when resolving domains.",
                        "ناونیشانی IPv6 پێش بخە."), false, tick = bump)

                SwitchRow(scope, "fakedns",
                    tr("DNS مجازی (FakeIP) — پیش‌فرض روشن", "FakeIP DNS (default on)",
                        "FakeIP DNS"),
                    tr("برنامه‌ها IP واقعی نمی‌گیرند؛ دامنه داخل تونل حل می‌شود و DNS جعلی/مسموم اتصال را خراب نمی‌کند.",
                        "Apps never hold real IPs; domains resolve inside the tunnel, poisoned DNS cannot break it.",
                        "IPی ساختە دەگەڕێنێتەوە."), true, tick = bump)
                if (scope == "v2kurd") {
                    SwitchRow(scope, "load_balance",
                        tr("تعادل بار چند کانفیگ", "Load balance configs",
                            "هاوسەنگی بار"),
                        tr("از سالم‌ترین کانفیگ‌های پینگ‌خورده، کم‌تأخیرترین سالم خودکار انتخاب و هنگام خرابی عوض می‌شود. اول پینگ بزن.",
                            "Picks the lowest-latency healthy config and fails over automatically. Ping first.",
                            "کەمترین دواکەوتن هەڵدەبژێرێت."), false, tick = bump)
                    TextRow(scope, "ssh_payload",
                        tr("قالب Payload برای SSH (خالی = خاموش؛ [host] [port] [crlf])",
                            "SSH payload template (blank = off)",
                            "SSH payload"), "", bump)
                    TextRow(scope, "ssh_remote_proxy",
                        tr("پروکسی راه دور SSH Payload (host:port)",
                            "SSH payload remote proxy (host:port)",
                            "SSH remote proxy"), "", bump)
                }
                TextRow(scope, "vpn_dns",
                    tr("VPN DNS (فقط IPv4/IPv6)", "VPN DNS", "VPN DNS"),
                    "8.8.8.8", bump)



                TextRow(scope, "mtu",
                    tr("VPN MTU (خالی = خودکار حدود 1400؛ 576 تا 1500)",
                        "VPN MTU (blank = auto ~1400; 576-1500)",
                        "VPN MTU (بەتاڵ = خۆکار نزیکەی 1400)"),
                    "", bump)

                ChoiceRow(scope, "hev_log",
                    tr("سطح گزارش‌های Hev TUN", "Hev TUN log level",
                        "ئاستی ڕاپۆرتی Hev"),
                    listOf("warn" to "warn", "info" to "info",
                        "debug" to "debug", "error" to "error"),
                    "warn", bump)
                TextRow(scope, "hev_timeout",
                    tr("مهلت خواندن/نوشتن Hev TUN (ثانیه؛ TCP/UDP: 300/60)",
                        "Hev TUN read/write timeout (TCP/UDP: 300/60)",
                        "کاتی Hev TUN"), "300,60", bump)

                SectionTitle(tr("تنظیمات هسته", "Core settings",
                    "ڕێکخستنی ناوک"))
                SwitchRow(scope, "sniffing",
                    tr("فعال‌سازی تشخیص دامنهٔ مقصد در ترافیک (Sniffing)",
                        "Sniffing", "Sniffing"),
                    tr("شناسایی دامنه‌های مقصد از ترافیک (به‌طور پیش‌فرض فعال است).",
                        "Detect destination domains from traffic (on by default).",
                        "دۆمەینی مەبەست دەدۆزێتەوە."), true, tick = bump)
                SwitchRow(scope, "route_only",
                    tr("فعال‌سازی routeOnly", "routeOnly", "routeOnly"),
                    tr("از نام دامنهٔ شناسایی‌شده فقط برای مسیریابی استفاده کنید.",
                        "Use sniffed domain only for routing.",
                        "تەنها بۆ ڕێڕەوی بەکاربهێنە."), false, tick = bump)

                SwitchRow(scope, "lan_share",
                    tr("اشتراک‌گذاری پروکسی در شبکهٔ محلی (LAN)",
                        "Share proxy on LAN", "هاوبەشکردن لە LAN"),
                    tr("دستگاه‌های دیگر می‌توانند با وارد کردن IP شما از پروکسی‌تان استفاده کنند.",
                        "Other devices can use your proxy by entering your IP.",
                        "ئامێرەکانی تر دەتوانن بەکاری بهێنن."),
                    false, tick = bump)

                TextRow(scope, "local_port",
                    tr("پورت پروکسی محلی (1024 تا 65520)",
                        "Local proxy port (1024-65520)",
                        "پۆرتی پڕۆکسی (1024 تا 65520)"), "10808", bump)
                TextRow(scope, "proxy_user",
                    tr("نام کاربری پروکسی محلی (اختیاری)",
                        "Local proxy username (optional)",
                        "ناوی بەکارهێنەر"), "", bump)
                TextRow(scope, "proxy_pass",
                    tr("رمز عبور پروکسی محلی (اختیاری)",
                        "Local proxy password (optional)",
                        "وشەی نهێنی"), "", bump)
                SwitchRow(scope, "socks_udp", "SOCKS5 UDP",
                    tr("احراز هویت SOCKS5 هنگام استفاده از UDP کاملاً ایمن نیست.",
                        "SOCKS5 auth with UDP is not fully safe.",
                        "SOCKS5 UDP"), true, tick = bump)

                TextRow(scope, "remote_dns",
                    tr("DNS راه دور (UDP/TCP/HTTPS/QUIC، اختیاری)",
                        "Remote DNS (optional)", "DNSی دوور"),
                    "https://8.8.8.8/dns-query", bump)
                TextRow(scope, "direct_dns",
                    tr("DNS مستقیم (اختیاری)", "Direct DNS (optional)",
                        "DNSی ڕاستەوخۆ"), "localhost", bump)



                TextRow(scope, "dns_hosts",
                    tr("نگاشت‌های میزبان DNS (قالب: domain:address,...)",
                        "DNS host mappings (domain:address,...)",
                        "نەخشەی DNS"), "", bump)
                ChoiceRow(scope, "log_level",
                    tr("سطح گزارشات", "Log level", "ئاستی ڕاپۆرت"),
                    listOf("warning" to "warning", "info" to "info",
                        "debug" to "debug", "error" to "error"),
                    "warning", bump)


                ChoiceRow(scope, "engine",
                    tr("موتور", "Engine", "مۆتۆر"),
                    listOf("" to tr("خودکار", "Auto", "خۆکار"),
                        "xray" to "Xray", "singbox" to "sing-box"),
                    "", bump)
                SwitchRow(scope, "sort_after_ping",
                    tr("مرتب‌سازی بر اساس پینگ", "Sort by ping",
                        "ڕیزکردن بەپێی پینگ"),
                    tr("بعد از تست پینگ، کانفیگ‌ها از کمترین پینگ مرتب می‌شوند.",
                        "After ping test, sort configs by lowest ping.",
                        "دوای پینگ بەپێی کەمترین پینگ ڕیز دەبن."),
                    true, tick = bump)
                SwitchRow(scope, "delete_invalid_after_ping",
                    tr("حذف خودکار بی‌پینگ‌ها بعد از پینگ",
                        "Auto-delete invalid after ping",
                        "سڕینەوەی خۆکاری بێپینگ"),
                    "", false, tick = bump)

                SectionTitle(tr("تنظیمات Mux", "Mux settings",
                    "ڕێکخستنی Mux"))
                SwitchRow(scope, "mux_enabled",
                    tr("فعال کردن Mux", "Enable Mux", "چالاککردنی Mux"),
                    tr("سریع‌تر است، اما ممکن است اتصال را ناپایدار کند.",
                        "Faster, but may make the connection unstable.",
                        "خێراترە بەڵام لەوانەیە ناجێگیر بێت."),
                    false, tick = bump)
                TextRow(scope, "mux_tcp",
                    tr("اتصالات TCP (محدوده 1- تا 1024)",
                        "TCP connections (-1 to 1024)", "پەیوەندی TCP"),
                    "8", bump)
                TextRow(scope, "mux_xudp",
                    tr("اتصالات XUDP (محدوده 1- تا 1024)",
                        "XUDP connections (-1 to 1024)", "پەیوەندی XUDP"),
                    "8", bump)
                ChoiceRow(scope, "mux_quic",
                    tr("مدیریت MUX در تونل QUIC", "QUIC mux handling",
                        "بەڕێوەبردنی QUIC"),
                    listOf("reject" to tr("رد کردن", "Reject", "ڕەتکردنەوە"),
                        "allow" to tr("اجازه", "Allow", "ڕێگەدان"),
                        "skip" to tr("رد شدن", "Skip", "تێپەڕین")),
                    "reject", bump)






                SectionTitle(tr("تنظیمات پیشرفته", "Advanced settings",
                    "ڕێکخستنی پێشکەوتوو"))
                Text(tr("1. مقادیر بالا مستقیم روی کانفیگ هسته اعمال می‌شوند و از اتصال بعدی اثر می‌گذارند.\n2. پل تونل همیشه hev و پروکسی محلی همیشه روشن است؛ خاموش کردنشان تونل را قطع می‌کند.\n3. این‌ها فعلاً فعال نیستند و دکمهٔ الکی ندارند: دو ستون، زبانهٔ همه، رنگ پویا، حالت روشن، DNS محلی و موازی، پروکسی HTTP، دورزدن LAN، پورت تصادفی، Observatory و حالت Root (بدون روت کار نمی‌کند).",
                    "1. Values above apply to the core config from the next connection.\n2. Hev tunnel and local proxy stay on.\n3. Not active yet, no fake switches: two columns, All tab, dynamic color, light mode, local/parallel DNS, HTTP proxy, LAN bypass, random port, Observatory, Root mode.",
                    "1. بەهاکان لە پەیوەندی داهاتووەوە جێبەجێ دەبن.\n2. هەندێک هەڵبژاردە هێشتا چالاک نین."),
                    fontSize = 12.5.sp, color = MaterialTheme
                        .colorScheme.onBackground.copy(alpha = 0.65f),
                    lineHeight = 19.sp)

                SectionTitle(tr("تنظیمات حالت", "Mode settings",
                    "ڕێکخستنی دۆخ"))
                ChoiceRow(scope, "mode",
                    tr("حالت", "Mode", "دۆخ"),
                    listOf("vpn" to "VPN",
                        "proxy" to tr("پروکسی", "Proxy", "پڕۆکسی")),
                    if (Prefs.bool("proxy_only", false)) "proxy" else "vpn",
                    bump,
                    onPick = { v ->
                        Prefs.setBool("proxy_only", v == "proxy")
                    })


                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

