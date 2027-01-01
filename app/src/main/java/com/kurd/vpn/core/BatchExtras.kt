package com.kurd.vpn.core

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * v6.13.44 batch (Akam-chosen, own code; method learned from MLM
 * review only — no MLM code/names/lists copied):
 *  - SoftEther native client as VPN Gate second path only.
 *  - Subscription remaining volume/days parsing.
 *  - Direct-net alive probe for honest test pause/resume.
 *  - Per-operator fragmentation profiles (no root) + line test data.
 *  - WireGuard/WARP endpoint scanner (real UDP handshake probe).
 *  - Revive-dead-config transforms (clean IP / SNI / port / fragment).
 *  - Safe clipboard copy that can never crash the app.
 * Secrets are never logged here.
 */

/** Copy that never crashes: huge text is capped, every failure is
 *  swallowed and reported as false so the UI can say so honestly. */
object SafeCopy {
    fun copy(ctx: Context, label: String, text: String): Boolean { return try {
        // Android clipboard cap ~1MB: reject huge text honestly
        // instead of silently copying a truncated half.
        if (text.length > 300_000) return false
        val safe = text
        val cm = ctx.getSystemService(ClipboardManager::class.java)
            ?: return false
        cm.setPrimaryClip(ClipData.newPlainText(label, safe))
        true
    } catch (_: Throwable) { false } }
}

/** Subscription-Userinfo header: upload/download/total/expire. */
object SubInfo {
    data class Info(
        val upload: Long, val download: Long,
        val total: Long, val expireSec: Long,
    ) {
        val remainingBytes: Long
            get() = if (total > 0) (total - upload - download)
                .coerceAtLeast(0) else -1
        val remainingDays: Long
            get() = if (expireSec > 0)
                ((expireSec * 1000 - System.currentTimeMillis()) /
                    86_400_000L).coerceAtLeast(0) else -1
        fun fa(): String {
            val parts = mutableListOf<String>()
            if (total == 0L && (upload > 0 || download > 0))
                parts += "حجم: نامحدود"
            else if (remainingBytes >= 0) parts += "حجم مانده: " +
                String.format(java.util.Locale.US, "%.2f",
                    remainingBytes / 1e9) + " GB"
            if (remainingDays >= 0) parts += "روز مانده: $remainingDays"
            return parts.joinToString(" · ")
        }
    }

    fun parse(header: String?): Info? {
        if (header.isNullOrBlank()) return null
        var up = 0L; var down = 0L; var total = 0L; var expire = 0L
        var seen = false
        for (part in header.split(';', ',')) {
            val kv = part.trim().split('=', limit = 2)
            if (kv.size != 2) continue
            val v = kv[1].trim().toDoubleOrNull()?.toLong() ?: continue
            when (kv[0].trim().lowercase()) {
                "upload" -> { up = v; seen = true }
                "download" -> { down = v; seen = true }
                "total" -> { total = v; seen = true }
                "expire" -> { expire = v; seen = true }
            }
        }
        return if (seen) Info(up, down, total, expire) else null
    }
}

/** Config security check: simple numbered warnings, never blocks. */
object ConfigGuard {
    fun check(text: String): List<String> {
        val t = text.trim(); val w = mutableListOf<String>()
        if (t.isBlank()) return listOf("کانفیگ خالی است.")
        val known = listOf("vless://","vmess://","trojan://","ss://",
            "hysteria2://","hy2://","tuic://","wireguard","openvpn",
            "[Interface]","client","socks","http")
        if (known.none { t.lowercase().contains(it.lowercase()) })
            w += "قالب کانفیگ شناخته نشد؛ شاید خراب باشد."
        if (t.contains("allowInsecure=true", true) ||
            t.contains("\"allowInsecure\":true", true) ||
            t.contains("insecure=1"))
            w += "بررسی گواهی سرور خاموش است (allowInsecure)؛ امنیت کمتر است."
        if ((t.startsWith("vless://") || t.startsWith("vmess://")) &&
            !t.contains("security=tls", true) &&
            !t.contains("security=reality", true) &&
            !t.contains("\"tls\"", true))
            w += "رمزنگاری TLS دیده نشد؛ ترافیک شاید خوانا باشد."
        val port = Regex(":(\\d{2,5})(?:[/?#]|$)").find(t)
            ?.groupValues?.get(1)?.toIntOrNull()
        if (port != null && port !in listOf(443,80,8443,2053,2083,
                2087,2096,53,1194,51820,8388,1080,8080,3128,9000,10000))
            w += "پورت $port غیرمعمول است؛ مطمئن شو درست است."
        if (t.contains("@") && !Regex("@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
                .containsMatchIn(t) &&
            !Regex("@\\d+\\.\\d+\\.\\d+\\.\\d+")
                .containsMatchIn(t))
            w += "آدرس سرور واضح نیست."
        return w
    }
    fun warnText(text: String): String {
        val w = check(text)
        return if (w.isEmpty()) "" else
            "⚠️ بررسی امنیت کانفیگ:\n" + w.mapIndexed { i, x ->
                "${i + 1}. $x" }.joinToString("\n") +
            "\nبا آگاهی ادامه می‌دهی."
    }
}

/** Low volume / near-expiry reminder (silent, once a day per sub). */
object QuotaReminder {
    fun maybeNotify(ctx: android.content.Context, name: String,
                    info: SubInfo.Info?) {
        if (info == null) return
        val lowGb = info.remainingBytes in 0 until 5_000_000_000L
        val lowDays = info.remainingDays in 0..3
        if (!lowGb && !lowDays) return
        try {
            Prefs.init(ctx)
            val key = "quota_remind_" + name.hashCode()
            val today = System.currentTimeMillis() / 86_400_000L
            if (Prefs.str(key, "") == today.toString()) return
            Prefs.setStr(key, today.toString())
            val nm = ctx.getSystemService(
                android.app.NotificationManager::class.java)
            nm.createNotificationChannel(android.app.NotificationChannel(
                "quota_silent", "یادآوری حجم (بی‌صدا)",
                android.app.NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null); enableVibration(false) })
            // Tapping opens the app (it did nothing before).
            // Unique code 7102 + unique data URI.
            val open = android.app.PendingIntent.getActivity(ctx, 7102,
                android.content.Intent(ctx,
                    com.kurd.vpn.MainActivity::class.java)
                    .setData(android.net.Uri.parse("kurdvpn://open/quota"))
                    .addFlags(
                        android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                            android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                    android.app.PendingIntent.FLAG_IMMUTABLE)
            nm.notify(7100 + (name.hashCode() and 0xFF),
                android.app.Notification.Builder(ctx, "quota_silent")
                    .setSound(null).setOnlyAlertOnce(true)
                    .setContentTitle("حجم/زمان اشتراک کم شده")
                    .setContentText(info.fa())
                    .setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentIntent(open)
                    .setAutoCancel(true).build())
        } catch (_: Throwable) {}
    }
}

/** Is the direct (no-VPN) internet alive right now? Used to pause
 *  test-all honestly when the line itself drops mid-test. */
object NetAlive {
    suspend fun directAlive(timeoutMs: Int = 4_000): Boolean =
        withContext(Dispatchers.IO) {
            // Two independent TCP targets; either answering = alive.
            val targets = listOf("1.1.1.1" to 443, "8.8.8.8" to 53)
            targets.any { (host, port) ->
                try {
                    Socket().use {
                        it.connect(InetSocketAddress(host, port), timeoutMs)
                    }
                    true
                } catch (_: Throwable) { false }
            }
        }
}

/**
 * Native SoftEther SSL-VPN client (our Go core in app/softether,
 * govpn MIT) behind local SOCKS5. ONLY used as VPN Gate's second
 * path when its OpenVPN servers all fail. The caller must prove
 * real traffic + country through the SOCKS before calling it
 * connected; this object never claims success by itself.
 */
object SoftEtherEngine : Engine {
    override val id = EngineId.SOFTETHER
    @Volatile private var proc: Process? = null

    override fun isInstalled(ctx: Context): Boolean =
        File(ctx.applicationInfo.nativeLibraryDir, "libsoftether.so")
            .let { it.isFile && it.length() > 500_000 }

    override fun isRunning(): Boolean = proc?.isAlive == true

    override fun stop() {
        val p = proc; proc = null
        if (p != null) try {
            CoreProcesses.killTree(p)
        } catch (_: Throwable) {
            try { p.destroyForcibly() } catch (_: Throwable) {}
        }
    }

    /** Start against one server; returns once the SOCKS port answers
     *  TCP (traffic proof is the caller's job) or fails honestly. */
    suspend fun start(
        ctx: Context, serverIp: String, serverPort: Int,
        socksPort: Int, cancelled: () -> Boolean,
        waitMs: Long = 25_000,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        stop()
        val bin = File(ctx.applicationInfo.nativeLibraryDir,
            "libsoftether.so")
        if (!bin.isFile) return@withContext Result.failure(
            IllegalStateException(
                "موتور SoftEther داخل این نسخه نیست"))
        try {
            val pb = ProcessBuilder(
                bin.absolutePath,
                "-server", serverIp,
                "-port", serverPort.toString(),
                "-hub", "VPNGATE",
                "-username", "vpn",
                "-socks", "127.0.0.1:$socksPort",
                "-insecure",
            )
            // Public VPN Gate password via env, never argv/logs.
            pb.environment()["KURD_SE_PASSWORD"] = "vpn"
            pb.redirectErrorStream(true)
            val p = pb.start()
            proc = p
            CoreProcesses.protect(p)
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        if (line.isNotBlank() &&
                            !line.contains("password", true))
                            LogStore.net("SoftEther: " +
                                line.take(180))
                    }
                } catch (_: Throwable) {}
            }.apply { isDaemon = true }.start()
            val deadline = System.currentTimeMillis() + waitMs
            while (System.currentTimeMillis() < deadline) {
                if (cancelled()) {
                    stop()
                    return@withContext Result.failure(
                        IllegalStateException("اتصال لغو شد"))
                }
                if (!p.isAlive) return@withContext Result.failure(
                    IllegalStateException(
                        "SoftEther به سرور $serverIp:$serverPort وصل نشد"))
                val socksUp = try {
                    Socket().use {
                        it.connect(
                            InetSocketAddress("127.0.0.1", socksPort),
                            800)
                    }
                    true
                } catch (_: Throwable) { false }
                if (socksUp) return@withContext Result.success(Unit)
                delay(700)
            }
            stop()
            Result.failure(IllegalStateException(
                "SoftEther در ${fmtMinSec(waitMs / 1000)} آماده نشد"))
        } catch (t: Throwable) {
            stop()
            Result.failure(IllegalStateException(
                "SoftEther شروع نشد: " +
                    (t.message ?: t.javaClass.simpleName)))
        }
    }
}

/**
 * Per-operator fragmentation profiles (no root): TLS ClientHello
 * fragment size/delay presets tuned per carrier, applied through
 * the existing Aether fragment prefs. The in-app line test tries
 * each profile with a real MASQUE handshake on Akam's own line and
 * reports honestly which one worked — no profile is claimed good
 * before his phone proves it.
 */
object OperatorProfiles {
    data class Profile(
        val id: String, val fa: String,
        val size: String, val delay: String,
    )

    val all = listOf(
        Profile("mci", "همراه اول", "10-30", "2-5"),
        Profile("mtn", "ایرانسل", "30-60", "1-3"),
        Profile("rightel", "رایتل", "20-40", "2-4"),
        Profile("wifi", "وای‌فای / ثابت", "40-80", "0-2"),
        Profile("off", "بدون تکه‌تکه‌کردن", "", ""),
    )

    fun apply(p: Profile) {
        if (p.id == "off") {
            Prefs.setBool("fragment_hello", false)
            Prefs.setStr("operator_profile", "off")
            return
        }
        Prefs.setBool("fragment_hello", true)
        Prefs.setStr("aether_fragment_size", p.size)
        Prefs.setStr("aether_fragment_delay", p.delay)
        Prefs.setStr("reg_fragment_size", p.size)
        Prefs.setStr("reg_fragment_delay", p.delay)
        Prefs.setStr("operator_profile", p.id)
        LogStore.net("پروفایل اپراتور «${p.fa}» اعمال شد " +
            "(تکه ${p.size}، مکث ${p.delay})")
    }

    fun current(): Profile = all.firstOrNull {
        it.id == Prefs.str("operator_profile", "")
    } ?: all.last()
}

/**
 * WireGuard endpoint scanner: sends a real WireGuard handshake
 * initiation (148-byte type-1 packet with random ephemeral fields;
 * the server cannot complete it without our static key, but a live
 * endpoint answers with a handshake response or cookie reply,
 * which proves the endpoint is reachable and unfiltered on this
 * line). Fastest answering endpoint is saved for WARP/Aether.
 * Honest: this proves reachability, not a full tunnel.
 */
object WgEndpointScanner {
    data class Hit(val endpoint: String, val ms: Long, val score: Int = 40, val layers: String = "UDP")

    private val hosts = listOf(
        "engage.cloudflareclient.com",
        "162.159.192.1", "162.159.192.2", "162.159.192.3",
        "162.159.192.4", "162.159.192.5", "162.159.192.6",
        "162.159.192.7", "162.159.192.8", "162.159.192.9",
        "162.159.192.10", "162.159.193.1", "162.159.193.2",
        "162.159.193.3", "162.159.193.4", "162.159.193.5",
        "162.159.193.6", "162.159.193.7", "162.159.193.8",
        "162.159.193.9", "162.159.193.10",
        "188.114.96.1", "188.114.97.1", "188.114.98.1",
        "188.114.99.1", "188.114.96.2", "188.114.97.2",
    )
    private val ports = listOf(
        2408, 500, 1701, 4500, 4443, 8443, 8095, 53, 123, 8886,
        7152, 7281, 7512, 8319, 8787,
    )

    private fun handshakePacket(): ByteArray {
        val rnd = SecureRandom()
        val pkt = ByteArray(148)
        pkt[0] = 1 // handshake initiation
        // sender index + ephemeral + encrypted static/timestamp:
        // random filler; a live endpoint still replies (cookie or
        // handshake response) which is the reachability proof.
        val tail = ByteArray(144).also { rnd.nextBytes(it) }
        System.arraycopy(tail, 0, pkt, 4, 144)
        return pkt
    }

    private fun probe(host: String, port: Int, timeoutMs: Int): Long {
        val t0 = System.currentTimeMillis()
        return try {
            DatagramSocket().use { sock ->
                sock.soTimeout = timeoutMs
                val addr = InetAddress.getByName(host)
                val pkt = handshakePacket()
                sock.send(DatagramPacket(pkt, pkt.size, addr, port))
                val buf = ByteArray(256)
                val resp = DatagramPacket(buf, buf.size)
                sock.receive(resp)
                if (resp.length >= 32 &&
                    (buf[0].toInt() == 2 || buf[0].toInt() == 3))
                    System.currentTimeMillis() - t0 else -1L
            }
        } catch (_: Throwable) { -1L }
    }

    /** Scan in bounded parallel; returns answering endpoints
     *  fastest first. [onProgress] gets (done, total). */
    suspend fun scan(
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): List<Hit> = coroutineScope {
        val combos = hosts.flatMap { h -> ports.map { p -> h to p } }
            .shuffled().take(220)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        val sem = kotlinx.coroutines.sync.Semaphore(24)
        val udpHits = combos.map { (host, port) ->
            async(Dispatchers.IO) {
                sem.acquire()
                try {
                    val ms = probe(host, port, 2_500)
                    onProgress(done.incrementAndGet(), combos.size)
                    if (ms >= 0) Hit("$host:$port", ms) else null
                } finally { sem.release() }
            }
        }.awaitAll().filterNotNull().sortedBy { it.ms }
        // Layered scan (Omni idea, own code): top UDP hits also
        // get real TCP + TLS probes; score 40/30/30, best first.
        val layered = udpHits.take(20).map { hit ->
            async(Dispatchers.IO) {
                val host = hit.endpoint.substringBeforeLast(":")
                var score = 40; val layers = mutableListOf("UDP")
                try {
                    java.net.Socket().use { sock ->
                        sock.connect(java.net.InetSocketAddress(host, 443), 2_500)
                        score += 30; layers += "TCP"
                        val factory = javax.net.ssl.SSLSocketFactory
                            .getDefault() as javax.net.ssl.SSLSocketFactory
                        (factory.createSocket(sock, "www.cloudflare.com",
                            443, true) as javax.net.ssl.SSLSocket).use { tls ->
                            tls.soTimeout = 3_000
                            tls.startHandshake()
                            score += 30; layers += "TLS"
                        }
                    }
                } catch (_: Throwable) { }
                hit.copy(score = score, layers = layers.joinToString("+"))
            }
        }.awaitAll()
        (layered + udpHits.drop(20))
            .sortedWith(compareByDescending<Hit> { it.score }
                .thenBy { it.ms })
    }
}

/**
 * Revive a dead config: produce repaired variants of the user's own
 * pasted config — clean-IP swap (Cloudflare-fronted configs),
 * alternate ports, SNI kept intact — each variant is then really
 * traffic-tested by the caller; only a proven variant is offered.
 * The original config text is never logged.
 */
object ConfigReviver {
    data class Variant(val labelFa: String, val text: String)

    private val cleanIps = listOf(
        "104.16.132.229", "104.17.148.22", "104.18.32.7",
        "104.19.230.21", "104.20.23.154", "104.21.45.67",
        "104.22.10.5", "104.24.100.1", "104.25.200.3",
        "104.26.5.9", "172.64.150.10", "172.67.180.20",
    )
    private val altPorts = listOf(443, 8443, 2053, 2083, 2087, 2096)

    fun variants(config: String): List<Variant> {
        val text = config.trim()
        val out = mutableListOf<Variant>()
        // Legacy vmess://base64(json): address lives inside the
        // JSON; swap "add" to clean IPs, sni/host preserved.
        if (text.startsWith("vmess://")) {
            try {
                val json = String(android.util.Base64.decode(
                    text.removePrefix("vmess://").substringBefore("#"),
                    android.util.Base64.DEFAULT))
                val obj = org.json.JSONObject(json)
                val add = obj.optString("add", "")
                if (add.isNotBlank() &&
                    !add.matches(Regex("""\d+\.\d+\.\d+\.\d+"""))) {
                    for (ip in cleanIps.take(6)) {
                        val copy = org.json.JSONObject(json)
                        copy.put("add", ip)
                        if (copy.optString("sni").isBlank())
                            copy.put("sni", add)
                        if (copy.optString("host").isBlank())
                            copy.put("host", add)
                        val enc = android.util.Base64.encodeToString(
                            copy.toString().toByteArray(),
                            android.util.Base64.NO_WRAP)
                        out += Variant("آی‌پی تمیز $ip", "vmess://$enc")
                    }
                }
                val port = obj.optString("port", "443")
                    .toIntOrNull() ?: 443
                for (p in altPorts) {
                    if (p == port) continue
                    val copy = org.json.JSONObject(json)
                    copy.put("port", p.toString())
                    val enc = android.util.Base64.encodeToString(
                        copy.toString().toByteArray(),
                        android.util.Base64.NO_WRAP)
                    out += Variant("پورت جایگزین $p", "vmess://$enc")
                }
            } catch (_: Throwable) {}
            return out.distinctBy { it.text }.take(14)
        }
        // host:port inside a link config
        val m = Regex("""://(?:[^@/]+@)?(\[[^\]]+\]|[\w.\-]+):(\d{2,5})""")
            .find(text) ?: return out
        val host = m.groupValues[1]
        val port = m.groupValues[2].toIntOrNull() ?: 443
        val isIp = host.matches(Regex("""\d+\.\d+\.\d+\.\d+"""))
        // 1) alternate Cloudflare ports, same host/SNI
        for (p in altPorts) {
            if (p == port) continue
            out += Variant("پورت جایگزین $p",
                text.replaceFirst(":$port", ":$p"))
        }
        // 2) clean-IP swap only when host is a domain (SNI/host
        //    header inside the config stays the real domain).
        if (!isIp && !host.startsWith("[")) {
            for (ip in cleanIps.take(6)) {
                out += Variant("آی‌پی تمیز $ip",
                    text.replaceFirst(host, ip))
            }
        }
        return out.distinctBy { it.text }.take(14)
    }
}

/** Kill leftover engine processes (battery guard). Never call
 *  while a tunnel is connected — the caller checks that. */
object BatteryGuard {
    fun killLeftoverEngines() {
        try { CoreProcesses.killOrphans() } catch (_: Throwable) {}
        try { SoftEtherEngine.stop() } catch (_: Throwable) {}
    }
}

/**
 * Faster config connect (v6.13.44, akma): resolve the config host
 * to ALL its IPs, race TCP connects to the config port in
 * parallel, and hand the core the fastest answering IP. SNI/host
 * inside the config is untouched, so TLS identity is unchanged.
 * No answering IP = null and the core dials the domain as before.
 */
object FastConnect {
    suspend fun fastestIp(host: String, port: Int): String? =
        withContext(Dispatchers.IO) {
            if (host.matches(Regex("""\d+\.\d+\.\d+\.\d+""")) ||
                host.contains(':')) return@withContext null
            val allIps = try {
                InetAddress.getAllByName(host)
                    .map { it.hostAddress ?: "" }
                    .filter { it.matches(Regex("""\d+\.\d+\.\d+\.\d+""")) }
                    .distinct()
            } catch (_: Throwable) { emptyList() }
            // Reject fake/poisoned DNS answers (10.10.x.x etc.):
            // dialing them can never reach the real server.
            val ips = allIps.filter { !DnsGuard.isFakeAnswer(it) }
                .take(8)
            if (allIps.isNotEmpty() && ips.isEmpty())
                LogStore.error("NET",
                    "DNS جعلی رد شد: جواب نام سرور نشانی واقعی نبود؛ " +
                        "موتور خودش با DNS امن حل می‌کند.")
            if (ips.size < 2) return@withContext null
            coroutineScope {
                val results = ips.map { ip ->
                    async(Dispatchers.IO) {
                        val t0 = System.currentTimeMillis()
                        try {
                            Socket().use {
                                it.connect(
                                    InetSocketAddress(ip, port), 1_500)
                            }
                            ip to (System.currentTimeMillis() - t0)
                        } catch (_: Throwable) { null }
                    }
                }.awaitAll().filterNotNull()
                val best = results.minByOrNull { it.second }
                if (best != null) LogStore.net(
                    "اتصال سریع: ${ips.size} آی‌پی مسابقه دادند؛ " +
                        "سریع‌ترین ${best.first} (${best.second} ms)")
                best?.first
            }
        }

    /** Replace every "address"/"server" value equal to [host] with
     *  [ip] in a core outbound JSON (deep walk, SNI untouched). */
    fun swapAddress(node: org.json.JSONObject, host: String, ip: String) {
        val keys = node.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            when (val v = node.opt(k)) {
                is org.json.JSONObject -> swapAddress(v, host, ip)
                is org.json.JSONArray -> swapArray(v, host, ip)
                is String -> if ((k == "address" || k == "server") &&
                    v.equals(host, true)) node.put(k, ip)
            }
        }
    }

    private fun swapArray(arr: org.json.JSONArray, host: String, ip: String) {
        for (i in 0 until arr.length()) {
            when (val v = arr.opt(i)) {
                is org.json.JSONObject -> swapAddress(v, host, ip)
                is org.json.JSONArray -> swapArray(v, host, ip)
            }
        }
    }
}

/** Battery guard receiver (v6.13.44, akma): 2 minutes after the
 *  app leaves the foreground, kill leftover engines — NEVER while
 *  a VPN is connected/connecting, never while the app is open. */
class BatteryGuardReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: android.content.Intent?) {
        try {
            Prefs.init(ctx)
            if (!Prefs.bool("battery_guard", true)) return
            val lastFg = Prefs.long("app_last_foreground", 0L)
            if (System.currentTimeMillis() - lastFg < 110_000L) return
            val st = VpnState.state.value
            if (st == ConnState.CONNECTED ||
                st == ConnState.CONNECTING ||
                st == ConnState.PROXY) return
            // Background work must continue when leaving the app:
            // between test protocols the state is IDLE/ERROR, so
            // this guard used to kill the test's (or speed test's)
            // engines 2 minutes after backgrounding. A running
            // test / speed test / update download wins; leftover
            // engines are reaped on a later pass instead.
            try {
                if (com.kurd.vpn.UiTaskController.testState.value.running ||
                    com.kurd.vpn.UiTaskController.speedState.value.running)
                    return
                val upd = UpdateManager.state.value
                if (upd.downloading >= 0 && !upd.paused) return
            } catch (_: Throwable) {}
            BatteryGuard.killLeftoverEngines()
            LogStore.net("نگهبان باتری: موتورهای اضافه بعد از " +
                "بستن برنامه خاموش شدند")
        } catch (_: Throwable) {}
    }

    companion object {
        fun schedule(ctx: Context) {
            try {
                val am = ctx.getSystemService(
                    android.app.AlarmManager::class.java) ?: return
                // Unique code 7401 + unique action/data URI.
                val pi = android.app.PendingIntent.getBroadcast(
                    ctx, 7401,
                    android.content.Intent(ctx,
                        BatteryGuardReceiver::class.java)
                        .setAction("com.kurd.vpn.BATTERY_GUARD")
                        .setData(android.net.Uri.parse(
                            "kurdvpn://action/com.kurd.vpn.BATTERY_GUARD")),
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                        android.app.PendingIntent.FLAG_IMMUTABLE)
                am.setAndAllowWhileIdle(
                    android.app.AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + 120_000L, pi)
            } catch (_: Throwable) {}
        }
    }
}

/**
 * Auto fragmentation size (v6.13.44, akma): send a real TLS
 * ClientHello to a Cloudflare host split into fragments of each
 * candidate size on HIS line; a ServerHello back proves that size
 * passes his filter. Largest passing size wins (least overhead)
 * and is saved for Aether/MASQUE. Honest result either way.
 */
object FragmentAutoTune {
    private fun clientHello(sni: String): ByteArray {
        // Minimal TLS 1.2 ClientHello with SNI (own construction).
        val rnd = SecureRandom()
        val random = ByteArray(32).also { rnd.nextBytes(it) }
        val sniBytes = sni.toByteArray(Charsets.US_ASCII)
        val ext = java.io.ByteArrayOutputStream()
        // SNI extension
        val sniData = java.io.ByteArrayOutputStream()
        sniData.write(byteArrayOf(
            ((sniBytes.size + 3) shr 8).toByte(),
            (sniBytes.size + 3).toByte(), 0,
            (sniBytes.size shr 8).toByte(), sniBytes.size.toByte()))
        sniData.write(sniBytes)
        val sniExt = sniData.toByteArray()
        ext.write(byteArrayOf(0, 0,
            (sniExt.size shr 8).toByte(), sniExt.size.toByte()))
        ext.write(sniExt)
        val extBytes = ext.toByteArray()
        val body = java.io.ByteArrayOutputStream()
        body.write(byteArrayOf(0x03, 0x03)) // TLS1.2
        body.write(random)
        body.write(0) // session id len
        val ciphers = byteArrayOf(
            0x13, 0x01, 0x13, 0x02, 0x13, 0x03,
            0xC0.toByte(), 0x2B, 0xC0.toByte(), 0x2F)
        body.write(byteArrayOf(0, ciphers.size.toByte()))
        body.write(ciphers)
        body.write(byteArrayOf(1, 0)) // compression: null
        body.write(byteArrayOf(
            (extBytes.size shr 8).toByte(), extBytes.size.toByte()))
        body.write(extBytes)
        val bodyBytes = body.toByteArray()
        val hs = java.io.ByteArrayOutputStream()
        hs.write(1) // client_hello
        hs.write(byteArrayOf(
            (bodyBytes.size shr 16).toByte(),
            (bodyBytes.size shr 8).toByte(), bodyBytes.size.toByte()))
        hs.write(bodyBytes)
        val hsBytes = hs.toByteArray()
        val rec = java.io.ByteArrayOutputStream()
        rec.write(byteArrayOf(0x16, 0x03, 0x01,
            (hsBytes.size shr 8).toByte(), hsBytes.size.toByte()))
        rec.write(hsBytes)
        return rec.toByteArray()
    }

    private fun trySize(size: Int, delayMs: Long): Boolean = try {
        Socket().use { sock ->
            sock.connect(InetSocketAddress("www.cloudflare.com", 443),
                5_000)
            sock.soTimeout = 5_000
            val hello = clientHello("www.cloudflare.com")
            val out = sock.getOutputStream()
            var i = 0
            while (i < hello.size) {
                val n = minOf(size, hello.size - i)
                out.write(hello, i, n); out.flush()
                i += n
                if (delayMs > 0 && i < hello.size)
                    Thread.sleep(delayMs)
            }
            val first = sock.getInputStream().read()
            first == 0x16 // ServerHello record
        }
    } catch (_: Throwable) { false }

    data class Result(val size: Int, val tested: List<Pair<Int, Boolean>>)

    suspend fun tune(
        onProgress: (Int, Boolean) -> Unit = { _, _ -> },
    ): Result = withContext(Dispatchers.IO) {
        val sizes = listOf(5, 10, 20, 30, 50, 80, 120, 200)
        val tested = mutableListOf<Pair<Int, Boolean>>()
        var best = -1
        for (size in sizes) {
            val ok = trySize(size, if (size <= 20) 3 else 1)
            tested += size to ok
            onProgress(size, ok)
            if (ok) best = size
        }
        if (best > 0) {
            val range = "$best-${best + 10}"
            Prefs.setBool("fragment_hello", true)
            Prefs.setStr("aether_fragment_size", range)
            Prefs.setStr("reg_fragment_size", range)
            LogStore.net("فرگمنت خودکار: اندازهٔ $best روی خط تو " +
                "جواب داد و ذخیره شد")
        }
        Result(best, tested)
    }
}
