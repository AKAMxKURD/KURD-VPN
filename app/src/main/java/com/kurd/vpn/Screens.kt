package com.kurd.vpn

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
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.ui.L
import kotlinx.coroutines.launch

fun flagEmoji(code: String): String {
    if (code.length != 2) return "🌍"
    val base = 0x1F1E6
    return String(Character.toChars(base + (code[0] - 'A'))) +
        String(Character.toChars(base + (code[1] - 'A')))
}

@Composable
fun HomeScreen(accent: Color, openCountries: () -> Unit) {
    val ctx = LocalContext.current
    val state by VpnState.state.collectAsState()
    val detail by VpnState.detail.collectAsState()
    val exitIp by VpnState.exitIp.collectAsState()
    val speed by VpnState.speed.collectAsState()
    val start = useVpnStarter()
    val method = Catalog.method(Prefs.method)
    val countryName = Catalog.countries.firstOrNull { it.first == Prefs.country }?.second ?: "auto"

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text("KURD VPN", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                if (Prefs.bool("header_traffic", true) && state == ConnState.CONNECTED) {
                    Text("↓ ${fmtSpeed(speed.first)}  ↑ ${fmtSpeed(speed.second)}", fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
                }
            }
        }
        item {
            Orb(accent, state) {
                if (state == ConnState.CONNECTED || state == ConnState.CONNECTING) stopVpn(ctx)
                else start(Prefs.method, Prefs.country, false, false)
            }
        }
        item {
            if (detail.isNotBlank()) Text(detail, textAlign = TextAlign.Center,
                color = if (state == ConnState.ERROR) Color(0xFFE53935)
                        else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f))
            if (exitIp.isNotBlank()) Text("${L("exit")}: $exitIp", fontSize = 14.sp)
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("🛡️ ${method.title}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(L("methods"), color = accent, fontSize = 13.sp)
                    }
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(accent.copy(alpha = 0.10f)).clickable { openCountries() }
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${flagEmoji(Prefs.country)}  ${L("country")}", fontSize = 15.sp)
                        Text(if (Prefs.country.isBlank()) L("auto") else countryName,
                            fontWeight = FontWeight.SemiBold, color = accent)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("⚡ ${L("scan")}", fontSize = 15.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("balanced" to L("balanced"), "turbo" to L("turbo")).forEach { (id, label) ->
                                Box(Modifier.clip(RoundedCornerShape(12.dp))
                                    .background(if (Prefs.scanMode == id) accent else accent.copy(alpha = 0.12f))
                                    .clickable { Prefs.setStr("scan_mode", id) }
                                    .padding(horizontal = 14.dp, vertical = 7.dp)) {
                                    Text(label, color = if (Prefs.scanMode == id) Color.White
                                        else MaterialTheme.colorScheme.onBackground, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            Button(
                onClick = {
                    if (state == ConnState.CONNECTED || state == ConnState.CONNECTING) stopVpn(ctx)
                    else start(Prefs.method, Prefs.country, false, false)
                },
                Modifier.fillMaxWidth().height(56.dp),
            ) {
                Text(if (state == ConnState.CONNECTED || state == ConnState.CONNECTING) L("disconnect")
                     else L("connect"), fontSize = 18.sp)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun MethodsScreen(accent: Color, openCountries: () -> Unit) {
    val start = useVpnStarter()
    val state by VpnState.state.collectAsState()
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(18.dp))
            Text("🛡️ ${L("methods")}", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(L("country_note"), fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(accent.copy(alpha = 0.10f)).clickable { openCountries() }
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("${flagEmoji(Prefs.country)} ${L("country")}")
                Text(if (Prefs.country.isBlank()) L("auto") else Prefs.country,
                    fontWeight = FontWeight.Bold, color = accent)
            }
        }
        items(Catalog.methods) { m ->
            val selected = Prefs.method == m.id
            GlassCard(Modifier.fillMaxWidth().clickable { Prefs.setStr("method", m.id) }) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(44.dp).clip(CircleShape)
                            .background(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.7f), accent.copy(alpha = 0.8f)))),
                            contentAlignment = Alignment.Center) {
                            Text(if (m.tor) "🧅" else if (m.psiphon) "🌐" else "☁️", fontSize = 20.sp)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(m.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                when {
                                    m.psiphon -> "Psiphon · ${if (Prefs.country.isBlank()) L("auto") else Prefs.country}"
                                    m.tor -> "Tor exit"
                                    else -> "Cloudflare WARP"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
                        }
                    }
                    if (selected) Text("✓", color = accent, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        item {
            Button(
                onClick = { start(Prefs.method, Prefs.country, false, false) },
                Modifier.fillMaxWidth().height(54.dp),
                enabled = state != ConnState.CONNECTING,
            ) { Text("⚡ ${L("connect")} · ${Catalog.method(Prefs.method).title}", fontSize = 16.sp) }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun CountryScreen(back: () -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹", fontSize = 30.sp, modifier = Modifier.clickable { back() }.padding(end = 10.dp))
                Text("${L("country")} 🌍", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Text(L("country_note"), fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
        }
        items(Catalog.countries) { (code, name) ->
            val selected = Prefs.country == code
            GlassCard(Modifier.fillMaxWidth().clickable { Prefs.setStr("country", code); back() }) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("${flagEmoji(code)}  ${if (code.isBlank()) L("auto") else name}", fontSize = 16.sp)
                    if (selected) Text("✓", color = MaterialTheme.colorScheme.primary,
                        fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
fun AiScreen(accent: Color) {
    val ctx = LocalContext.current
    val state by VpnState.state.collectAsState()
    val exitIp by VpnState.exitIp.collectAsState()
    val start = useVpnStarter()
    val scope = rememberCoroutineScope()
    var pingResult by remember { mutableStateOf("") }
    val aiOn = state == ConnState.CONNECTED && Prefs.bool("ai_active", false)

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Spacer(Modifier.height(18.dp))
            Text("✨ ${L("ai_title")}", fontSize = 28.sp, fontWeight = FontWeight.Bold,
                color = Color(0xFF9D6BFF))
            Text(L("ai_sub"), color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
            Text(L("ai_note"), fontSize = 13.sp, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
        }
        item {
            // Big friendly toggle
            Box(
                Modifier.width(190.dp).height(96.dp).clip(RoundedCornerShape(48.dp))
                    .background(if (aiOn) Color(0xFF7C4DFF) else Color.Gray.copy(alpha = 0.35f))
                    .clickable {
                        if (aiOn || state == ConnState.CONNECTING) { Prefs.setBool("ai_active", false); stopVpn(ctx) }
                        else {
                            Prefs.setBool("ai_active", true)
                            val m = Prefs.str("ai_method", "gool")
                            start(m, "US", true, false)
                        }
                    }
                    .padding(8.dp),
                contentAlignment = if (aiOn) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                Box(Modifier.size(80.dp).clip(CircleShape).background(Color.White),
                    contentAlignment = Alignment.Center) { Text("✨", fontSize = 34.sp) }
            }
            Spacer(Modifier.height(8.dp))
            Text(if (aiOn) L("connected") else L("not_connected"), fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold)
            if (exitIp.isNotBlank()) Text("${L("exit")}: $exitIp", fontSize = 13.sp)
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("🛣️ ${L("ai_route")}", fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("gool", "masque", "psiphon_gool").forEach { id ->
                                val sel = Prefs.str("ai_method", "gool") == id
                                Box(Modifier.clip(RoundedCornerShape(10.dp))
                                    .background(if (sel) accent else accent.copy(alpha = 0.12f))
                                    .clickable { Prefs.setStr("ai_method", id) }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)) {
                                    Text(Catalog.method(id).title.substringBefore(" ·"),
                                        fontSize = 12.sp, color = if (sel) Color.White
                                        else MaterialTheme.colorScheme.onBackground)
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = {
                            scope.launch {
                                pingResult = "…"
                                val p = NetTools.pingThroughSocks(Prefs.localPort)
                                pingResult = if (p >= 0) "$p ms" else "—"
                            }
                        }) { Text(L("test")) }
                        Spacer(Modifier.width(12.dp))
                        Text("${L("ping")}: $pingResult", fontSize = 15.sp)
                    }
                }
            }
        }
        item {
            Text(L("ai_services"), fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth())
        }
        items(Catalog.aiServices) { svc ->
            val key = "ai_svc_" + svc.replace(Regex("[^A-Za-z0-9]"), "_")
            GlassCard(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("🤖 $svc", fontSize = 15.sp)
                    Switch(checked = Prefs.bool(key, true),
                        onCheckedChange = { Prefs.setBool(key, it) })
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
fun GameScreen(accent: Color) {
    val ctx = LocalContext.current
    val state by VpnState.state.collectAsState()
    val exitIp by VpnState.exitIp.collectAsState()
    val start = useVpnStarter()
    val scope = rememberCoroutineScope()
    var pingResult by remember { mutableStateOf("") }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Spacer(Modifier.height(18.dp))
            Text("🎮 ${L("game_title")}", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = accent)
            Text(L("game_sub"), color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
            Text(L("game_note"), fontSize = 13.sp, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
        }
        item { Orb(accent, state) {
            if (state == ConnState.CONNECTED || state == ConnState.CONNECTING) stopVpn(ctx)
            else start(Prefs.str("game_method", "wg"), Prefs.str("game_country", ""), false, true)
        } }
        item {
            if (exitIp.isNotBlank()) Text("${L("exit")}: $exitIp", fontSize = 13.sp)
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("🛡️ ${L("methods")}", fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("wg", "masque", "gool").forEach { id ->
                            val sel = Prefs.str("game_method", "wg") == id
                            Box(Modifier.clip(RoundedCornerShape(12.dp))
                                .background(if (sel) accent else accent.copy(alpha = 0.12f))
                                .clickable { Prefs.setStr("game_method", id) }
                                .padding(horizontal = 14.dp, vertical = 8.dp)) {
                                Text(Catalog.method(id).title.substringBefore(" ·"), fontSize = 13.sp,
                                    color = if (sel) Color.White else MaterialTheme.colorScheme.onBackground)
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = {
                            scope.launch {
                                pingResult = "…"
                                val p = NetTools.pingThroughSocks(Prefs.localPort)
                                pingResult = if (p >= 0) "$p ms" else "—"
                            }
                        }) { Text("${L("ping")} ${L("test")}") }
                        Spacer(Modifier.width(12.dp))
                        Text(pingResult, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = accent)
                    }
                }
            }
        }
        item {
            Button(
                onClick = {
                    if (state == ConnState.CONNECTED || state == ConnState.CONNECTING) stopVpn(ctx)
                    else start(Prefs.str("game_method", "wg"), Prefs.str("game_country", ""), false, true)
                },
                Modifier.fillMaxWidth().height(56.dp),
            ) {
                Text(if (state == ConnState.CONNECTED || state == ConnState.CONNECTING) L("disconnect")
                     else "🎮 ${L("connect")}", fontSize = 18.sp)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
