package com.kurd.vpn

import android.util.Base64
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurd.vpn.core.MethodDef
import java.net.URLEncoder
import java.security.KeyPairGenerator

/**
 * v6.8.7 (akma): «ساخت کانفیگ» — manual config builder like the
 * official WireGuard create-tunnel form (his photo), but each
 * protocol gets ONLY its own fields: WireGuard interface/peer,
 * AmneziaWG adds Jc/Jmin/Jmax/S1-S4/H1-H4/I1-I5/header protection,
 * OpenVPN remote/proto/port/auth/certs, and the server-spec
 * protocols their own server fields. The built text is handed to
 * the caller, which saves it into that protocol's saved list /
 * config box so it can connect and test like any other config.
 * No generic shared form, no fake fields.
 */

/** Protocols where manual building makes sense. */
val BuilderMethodIds = setOf(
    "wireguard_own", "amneziawg", "openvpn", "proton", "windscribe",
    "outline", "hysteria2", "tuic", "brook", "whitedns",
    "cottendns", "slipnet", "npv", "fronting", "shadowtls",
    "naiveproxy", "studio", "singbox", "private",
)

/** Generate a real WireGuard X25519 keypair (private, public) base64. */
private fun wgKeyPair(): Pair<String, String>? = try {
    val kp = KeyPairGenerator.getInstance("X25519").generateKeyPair()
    // PKCS8 private: last 32 bytes are the raw scalar; X.509 public:
    // last 32 bytes are the raw public key.
    val priv = kp.private.encoded.takeLast(32).toByteArray()
    // WireGuard clamping.
    priv[0] = (priv[0].toInt() and 248).toByte()
    priv[31] = (priv[31].toInt() and 127).toByte()
    priv[31] = (priv[31].toInt() or 64).toByte()
    val pub = kp.public.encoded.takeLast(32).toByteArray()
    Base64.encodeToString(priv, Base64.NO_WRAP) to
        Base64.encodeToString(pub, Base64.NO_WRAP)
} catch (_: Throwable) { null }

private fun enc(s: String): String =
    URLEncoder.encode(s, "UTF-8").replace("+", "%20")

@Composable
private fun BField(
    label: String, value: String, onChange: (String) -> Unit,
    placeholder: String = "", tall: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        Ltr {
            OutlinedTextField(
                value, onChange,
                Modifier.fillMaxWidth()
                    .then(if (tall) Modifier.height(90.dp) else Modifier),
                singleLine = !tall,
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace, fontSize = 12.5.sp,
                    textDirection = TextDirection.Ltr),
                placeholder = { Text(placeholder) })
        }
    }
}

@Composable
fun ConfigBuilderDialog(
    def: MethodDef,
    onClose: () -> Unit,
    onBuilt: (name: String, text: String) -> Unit,
) {
    val ctx = LocalContext.current
    val fields = remember(def.id) {
        mutableStateOf(mutableMapOf<String, String>())
    }
    var tick by remember(def.id) { mutableStateOf(0) }
    fun get(k: String): String = fields.value[k] ?: ""
    fun set(k: String, v: String) {
        fields.value[k] = v; tick++
    }
    // tick read so recomposition sees field changes.
    @Suppress("UNUSED_EXPRESSION") tick

    fun build(): Pair<String, String>? {
        val name = get("name").trim().ifBlank { methodName(def) }
        fun req(vararg ks: String): Boolean =
            ks.all { get(it).isNotBlank() }
        val text: String? = when (def.id) {
            "wireguard_own", "proton", "windscribe", "amneziawg" -> {
                if (!req("priv", "addr", "pub", "endpoint")) null
                else buildString {
                    appendLine("[Interface]")
                    appendLine("PrivateKey = ${get("priv").trim()}")
                    appendLine("Address = ${get("addr").trim()}")
                    if (get("dns").isNotBlank())
                        appendLine("DNS = ${get("dns").trim()}")
                    if (get("mtu").isNotBlank())
                        appendLine("MTU = ${get("mtu").trim()}")
                    if (get("listen").isNotBlank())
                        appendLine("ListenPort = ${get("listen").trim()}")
                    if (def.id == "amneziawg") {
                        for (k in listOf("Jc", "Jmin", "Jmax", "S1",
                            "S2", "S3", "S4", "H1", "H2", "H3", "H4",
                            "I1", "I2", "I3", "I4", "I5",
                            "HeaderProtectionKey",
                            "ContentPaddingAddition")) {
                            if (get(k).isNotBlank())
                                appendLine("$k = ${get(k).trim()}")
                        }
                    }
                    appendLine()
                    appendLine("[Peer]")
                    appendLine("PublicKey = ${get("pub").trim()}")
                    if (get("psk").isNotBlank())
                        appendLine("PresharedKey = ${get("psk").trim()}")
                    appendLine("Endpoint = ${get("endpoint").trim()}")
                    appendLine("AllowedIPs = " +
                        get("allowed").trim()
                            .ifBlank { "0.0.0.0/0, ::/0" })
                    if (get("keepalive").isNotBlank())
                        appendLine("PersistentKeepalive = " +
                            get("keepalive").trim())
                }
            }
            "openvpn" -> {
                if (!req("remote")) null else buildString {
                    appendLine("client")
                    appendLine("dev tun")
                    appendLine("proto " +
                        get("proto").trim().ifBlank { "udp" })
                    appendLine("remote ${get("remote").trim()} " +
                        get("port").trim().ifBlank { "1194" })
                    appendLine("resolv-retry infinite")
                    appendLine("nobind")
                    appendLine("persist-key")
                    appendLine("persist-tun")
                    if (get("auth").isNotBlank())
                        appendLine("auth ${get("auth").trim()}")
                    if (get("cipher").isNotBlank())
                        appendLine("data-ciphers ${get("cipher").trim()}")
                    if (get("user").isNotBlank()) {
                        appendLine("username=${get("user").trim()}")
                        appendLine("password=${get("pass").trim()}")
                    }
                    if (get("ca").isNotBlank()) {
                        appendLine("<ca>")
                        appendLine(get("ca").trim())
                        appendLine("</ca>")
                    }
                    if (get("cert").isNotBlank()) {
                        appendLine("<cert>")
                        appendLine(get("cert").trim())
                        appendLine("</cert>")
                    }
                    if (get("key").isNotBlank()) {
                        appendLine("<key>")
                        appendLine(get("key").trim())
                        appendLine("</key>")
                    }
                    if (get("tlskey").isNotBlank()) {
                        appendLine("<tls-crypt>")
                        appendLine(get("tlskey").trim())
                        appendLine("</tls-crypt>")
                    }
                }
            }
            "outline" -> {
                if (!req("server", "pass")) null else
                    "ss://${enc(get("method").trim()
                        .ifBlank { "chacha20-ietf-poly1305" })}:" +
                        "${enc(get("pass").trim())}@" +
                        "${get("server").trim()}:" +
                        get("port").trim().ifBlank { "8388" } +
                        "#" + enc(name)
            }
            "hysteria2" -> {
                if (!req("server", "pass")) null else
                    "hysteria2://${enc(get("pass").trim())}@" +
                        "${get("server").trim()}:" +
                        get("port").trim().ifBlank { "443" } +
                        "/?sni=" + enc(get("sni").trim()
                            .ifBlank { get("server").trim() }) +
                        (if (get("insecure") == "1") "&insecure=1"
                         else "") + "#" + enc(name)
            }
            "tuic" -> {
                if (!req("server", "uuid", "pass")) null else
                    "tuic://${get("uuid").trim()}:" +
                        "${enc(get("pass").trim())}@" +
                        "${get("server").trim()}:" +
                        get("port").trim().ifBlank { "443" } +
                        "?sni=" + enc(get("sni").trim()
                            .ifBlank { get("server").trim() }) +
                        "&congestion_control=" +
                        get("cc").trim().ifBlank { "bbr" } +
                        "#" + enc(name)
            }
            "brook" -> {
                if (!req("server", "pass")) null else
                    "brook://${get("server").trim()}:" +
                        get("port").trim().ifBlank { "9999" } +
                        "?password=" + enc(get("pass").trim())
            }
            "whitedns", "cottendns" -> {
                if (!req("domain", "key")) null else buildString {
                    appendLine("domain=${get("domain").trim()}")
                    appendLine("key=${get("key").trim()}")
                    appendLine("resolver=" +
                        get("resolver").trim().ifBlank { "8.8.8.8:53" })
                }
            }
            "slipnet" -> {
                if (!req("domain", "pubkey")) null else buildString {
                    appendLine("domain=${get("domain").trim()}")
                    appendLine("pubkey=${get("pubkey").trim()}")
                    appendLine("resolver=" +
                        get("resolver").trim().ifBlank { "8.8.8.8:53" })
                }
            }
            "naiveproxy" -> {
                if (!req("server", "user", "pass")) null else
                    "naive+https://${enc(get("user").trim())}:" +
                        "${enc(get("pass").trim())}@" +
                        "${get("server").trim()}:" +
                        get("port").trim().ifBlank { "443" } +
                        "#" + enc(name)
            }
            // npv / fronting / shadowtls / studio / singbox / private:
            // their own server link fields (vless-style URI builder).
            else -> {
                if (!req("server", "uuid")) null else
                    "${get("proto").trim().ifBlank { "vless" }}://" +
                        "${get("uuid").trim()}@${get("server").trim()}:" +
                        get("port").trim().ifBlank { "443" } +
                        "?type=" + get("net").trim().ifBlank { "ws" } +
                        "&security=tls&sni=" +
                        enc(get("sni").trim()
                            .ifBlank { get("server").trim() }) +
                        (if (get("host").isNotBlank())
                            "&host=" + enc(get("host").trim()) else "") +
                        (if (get("path").isNotBlank())
                            "&path=" + enc(get("path").trim()) else "") +
                        "#" + enc(name)
            }
        }
        return text?.let { name to it }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Text(tr("ساخت کانفیگ ", "Build config: ",
                "دروستکردنی کانفیگ ") + methodName(def))
        },
        text = {
            Column(
                Modifier.height(460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BField(tr("اسم کانفیگ", "Config name", "ناوی کانفیگ"),
                    get("name"), { set("name", it) }, methodName(def))
                when (def.id) {
                    "wireguard_own", "proton", "windscribe",
                    "amneziawg" -> {
                        Text(tr("رابط (Interface)", "Interface",
                            "ڕووکار"), fontWeight = FontWeight.Bold)
                        BField(tr("کلید خصوصی", "Private key",
                            "کلیلی تایبەت"), get("priv"),
                            { set("priv", it) }, "…=")
                        Row(horizontalArrangement =
                            Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                val kp = wgKeyPair()
                                if (kp == null) toast(ctx, tr(
                                    "ساخت کلید نشد؛ کلید را دستی بگذار",
                                    "Key generation failed",
                                    "دروستکردنی کلیل سەرکەوتوو نەبوو"))
                                else {
                                    set("priv", kp.first)
                                    set("pubown", kp.second)
                                }
                            }) {
                                Text(tr("ساخت کلید تازه",
                                    "Generate key", "کلیلی نوێ"))
                            }
                        }
                        if (get("pubown").isNotBlank()) BField(
                            tr("کلید عمومی تو (برای سرور)",
                                "Your public key (for the server)",
                                "کلیلی گشتیی تۆ"),
                            get("pubown"), { set("pubown", it) })
                        BField(tr("نشانی‌ها (Address)", "Addresses",
                            "ناونیشانەکان"), get("addr"),
                            { set("addr", it) }, "10.0.0.2/32")
                        BField(tr("سرورهای DNS", "DNS servers",
                            "ڕاژەکانی DNS"), get("dns"),
                            { set("dns", it) }, "1.1.1.1")
                        Row(horizontalArrangement =
                            Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                BField("MTU", get("mtu"),
                                    { set("mtu", it) },
                                    if (def.id == "amneziawg") "1280"
                                    else "1420")
                            }
                            Column(Modifier.weight(1f)) {
                                BField(tr("شنود پورت",
                                    "Listen port", "پۆرتی گوێگرتن"),
                                    get("listen"),
                                    { set("listen", it) }, "تصادفی")
                            }
                        }
                        if (def.id == "amneziawg") {
                            Text(tr("پارامترهای مبهم‌سازی AmneziaWG",
                                "AmneziaWG obfuscation",
                                "پارامەتەرەکانی AmneziaWG"),
                                fontWeight = FontWeight.Bold)
                            for (k in listOf("Jc", "Jmin", "Jmax",
                                "S1", "S2", "S3", "S4", "H1", "H2",
                                "H3", "H4", "I1", "I2", "I3", "I4",
                                "I5", "HeaderProtectionKey",
                                "ContentPaddingAddition")) {
                                BField(k, get(k), { set(k, it) })
                            }
                        }
                        Text(tr("همتا (Peer)", "Peer", "هاوتا"),
                            fontWeight = FontWeight.Bold)
                        BField(tr("کلید عمومی سرور",
                            "Server public key", "کلیلی گشتیی ڕاژە"),
                            get("pub"), { set("pub", it) }, "…=")
                        BField(tr("کلید از پیش تقسیم‌شده (دلخواه)",
                            "Preshared key (optional)",
                            "کلیلی پێشوەختە"), get("psk"),
                            { set("psk", it) })
                        BField(tr("نقطهٔ پایان (Endpoint)",
                            "Endpoint", "خاڵی کۆتایی"),
                            get("endpoint"), { set("endpoint", it) },
                            "server.example.com:51820")
                        BField(tr("IPهای مجاز (AllowedIPs)",
                            "Allowed IPs", "IPە ڕێگەپێدراوەکان"),
                            get("allowed"), { set("allowed", it) },
                            "0.0.0.0/0, ::/0")
                        BField(tr("زنده نگه‌داشتن پیوسته (ثانیه)",
                            "Persistent keepalive (s)",
                            "زیندوو هێشتنەوە"), get("keepalive"),
                            { set("keepalive", it) }, "25")
                    }
                    "openvpn" -> {
                        BField(tr("سرور (remote)", "Server (remote)",
                            "ڕاژە"), get("remote"),
                            { set("remote", it) }, "vpn.example.com")
                        Row(horizontalArrangement =
                            Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                BField(tr("پورت", "Port", "پۆرت"),
                                    get("port"), { set("port", it) },
                                    "1194")
                            }
                            Column(Modifier.weight(1f)) {
                                BField(tr("پروتکل (udp/tcp)",
                                    "Protocol (udp/tcp)", "پرۆتۆکۆڵ"),
                                    get("proto"), { set("proto", it) },
                                    "udp")
                            }
                        }
                        BField(tr("نام کاربری (اگر دارد)",
                            "Username (if any)", "ناوی بەکارهێنەر"),
                            get("user"), { set("user", it) })
                        BField(tr("رمز (اگر دارد)", "Password (if any)",
                            "وشەی نهێنی"), get("pass"),
                            { set("pass", it) })
                        BField("auth", get("auth"), { set("auth", it) },
                            "SHA256")
                        BField("data-ciphers", get("cipher"),
                            { set("cipher", it) }, "AES-256-GCM")
                        BField(tr("گواهی CA", "CA certificate",
                            "بڕوانامەی CA"), get("ca"),
                            { set("ca", it) },
                            "-----BEGIN CERTIFICATE-----",
                            tall = true)
                        BField(tr("گواهی کاربر (cert)",
                            "Client certificate", "بڕوانامەی بەکارهێنەر"),
                            get("cert"), { set("cert", it) },
                            tall = true)
                        BField(tr("کلید کاربر (key)", "Client key",
                            "کلیلی بەکارهێنەر"), get("key"),
                            { set("key", it) }, tall = true)
                        BField("tls-crypt", get("tlskey"),
                            { set("tlskey", it) }, tall = true)
                    }
                    "outline" -> {
                        BField(tr("سرور", "Server", "ڕاژە"),
                            get("server"), { set("server", it) })
                        BField(tr("پورت", "Port", "پۆرت"),
                            get("port"), { set("port", it) }, "8388")
                        BField(tr("رمز", "Password", "وشەی نهێنی"),
                            get("pass"), { set("pass", it) })
                        BField(tr("روش رمزنگاری", "Cipher", "شێوازی نهێنی"),
                            get("method"), { set("method", it) },
                            "chacha20-ietf-poly1305")
                    }
                    "hysteria2" -> {
                        BField(tr("سرور", "Server", "ڕاژە"),
                            get("server"), { set("server", it) })
                        BField(tr("پورت", "Port", "پۆرت"),
                            get("port"), { set("port", it) }, "443")
                        BField(tr("رمز", "Password", "وشەی نهێنی"),
                            get("pass"), { set("pass", it) })
                        BField("SNI", get("sni"), { set("sni", it) })
                        BField(tr("گواهی خودامضا؟ (۱ = بله)",
                            "Self-signed cert? (1 = yes)",
                            "بڕوانامەی خۆواژۆ؟"), get("insecure"),
                            { set("insecure", it) }, "0")
                    }
                    "tuic" -> {
                        BField(tr("سرور", "Server", "ڕاژە"),
                            get("server"), { set("server", it) })
                        BField(tr("پورت", "Port", "پۆرت"),
                            get("port"), { set("port", it) }, "443")
                        BField("UUID", get("uuid"), { set("uuid", it) })
                        BField(tr("رمز", "Password", "وشەی نهێنی"),
                            get("pass"), { set("pass", it) })
                        BField("SNI", get("sni"), { set("sni", it) })
                        BField(tr("کنترل ازدحام", "Congestion control",
                            "کۆنترۆڵی قەرەباڵغی"), get("cc"),
                            { set("cc", it) }, "bbr")
                    }
                    "brook" -> {
                        BField(tr("سرور", "Server", "ڕاژە"),
                            get("server"), { set("server", it) })
                        BField(tr("پورت", "Port", "پۆرت"),
                            get("port"), { set("port", it) }, "9999")
                        BField(tr("رمز", "Password", "وشەی نهێنی"),
                            get("pass"), { set("pass", it) })
                    }
                    "whitedns", "cottendns" -> {
                        BField(tr("دامنهٔ تونل", "Tunnel domain",
                            "دۆمەینی تونێل"), get("domain"),
                            { set("domain", it) }, "t.example.com")
                        BField(tr("کلید", "Key", "کلیل"),
                            get("key"), { set("key", it) })
                        BField(tr("رزولور", "Resolver", "چارەسەرکەر"),
                            get("resolver"), { set("resolver", it) },
                            "8.8.8.8:53")
                    }
                    "slipnet" -> {
                        BField(tr("دامنهٔ تونل", "Tunnel domain",
                            "دۆمەینی تونێل"), get("domain"),
                            { set("domain", it) }, "t.example.com")
                        BField(tr("کلید عمومی سرور",
                            "Server public key", "کلیلی گشتیی ڕاژە"),
                            get("pubkey"), { set("pubkey", it) })
                        BField(tr("رزولور", "Resolver", "چارەسەرکەر"),
                            get("resolver"), { set("resolver", it) },
                            "8.8.8.8:53")
                    }
                    "naiveproxy" -> {
                        BField(tr("سرور", "Server", "ڕاژە"),
                            get("server"), { set("server", it) })
                        BField(tr("پورت", "Port", "پۆرت"),
                            get("port"), { set("port", it) }, "443")
                        BField(tr("نام کاربری", "Username",
                            "ناوی بەکارهێنەر"), get("user"),
                            { set("user", it) })
                        BField(tr("رمز", "Password", "وشەی نهێنی"),
                            get("pass"), { set("pass", it) })
                    }
                    else -> {
                        BField(tr("پروتکل (vless/vmess/trojan)",
                            "Protocol", "پرۆتۆکۆڵ"), get("proto"),
                            { set("proto", it) }, "vless")
                        BField(tr("سرور", "Server", "ڕاژە"),
                            get("server"), { set("server", it) })
                        BField(tr("پورت", "Port", "پۆرت"),
                            get("port"), { set("port", it) }, "443")
                        BField("UUID / رمز", get("uuid"),
                            { set("uuid", it) })
                        BField(tr("شبکه (ws/grpc/tcp)", "Network",
                            "تۆڕ"), get("net"), { set("net", it) },
                            "ws")
                        BField("SNI", get("sni"), { set("sni", it) })
                        BField(tr("دامنهٔ جلویی (Host)",
                            "Front domain (Host)", "دۆمەینی پێشەوە"),
                            get("host"), { set("host", it) })
                        BField(tr("مسیر (Path)", "Path", "ڕێڕەو"),
                            get("path"), { set("path", it) }, "/ws")
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val built = build()
                if (built == null) toast(ctx, tr(
                    "خانه‌های لازم را پر کن",
                    "Fill the required fields",
                    "خانە پێویستەکان پڕ بکەرەوە"))
                else onBuilt(built.first, built.second)
            }) {
                Text(tr("ساخت و ثبت کانفیگ", "Build & register",
                    "دروستکردن و تۆمارکردن"))
            }
        },
        dismissButton = {
            TextButton(onClick = onClose) {
                Text(tr("بستن", "Close", "داخستن"))
            }
        },
    )
}

