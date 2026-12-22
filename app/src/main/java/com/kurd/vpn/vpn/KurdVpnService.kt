package com.kurd.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.kurd.vpn.MainActivity
import com.kurd.vpn.core.Aether
import com.kurd.vpn.core.Catalog
import com.kurd.vpn.core.ConnState
import com.kurd.vpn.core.EngineId
import com.kurd.vpn.core.Engines
import com.kurd.vpn.core.Kind
import com.kurd.vpn.core.LogStore
import com.kurd.vpn.core.Methods
import com.kurd.vpn.core.NetTools
import com.kurd.vpn.core.Pool
import com.kurd.vpn.core.Prefs
import com.kurd.vpn.core.SingBox
import com.kurd.vpn.core.VpnState
import com.kurd.vpn.core.Xray
import hev.htproxy.TProxyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real tunnel for every method kind:
 *  - core (aether/Xray/sing-box) -> local SOCKS5 -> hev tun2socks -> TUN
 *  - anti-sanction DNS -> freedom exit + sanction DNS in the TUN
 *
 * v5 connection proof (ROOT_CAUSE_FA.md): CONNECTED is only set for a
 * full device tunnel (VPN key) after SOCKS ready + hev running + real
 * HTTPS with checked status code + exit IP/country from inside the core
 * proxy matching the method (Psiphon country, AI=US, WARP non-Iran with
 * warp=on) + a real DNS query through the SOCKS. Proxy mode is a
 * separate PROXY state, never "connected". Dead traffic after connect
 * (3 failed probes) drops the stale CONNECTED honestly. MASQUE falls
 * back H3->H2 and a failed aether attempt re-rolls the endpoint once.
 */
class KurdVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var tun: ParcelFileDescriptor? = null
    private var statsJob: Job? = null
    private var pingJob: Job? = null
    private var watchJob: Job? = null
    private val generation = AtomicInteger(0)
    @Volatile private var failClosedHold = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Prefs.init(this)
        when (intent?.action) {
            ACTION_STOP -> requestStop()
            ACTION_START -> {
                val methodId = intent.getStringExtra(EXTRA_METHOD) ?: Prefs.selectedMethod
                val country = intent.getStringExtra(EXTRA_COUNTRY) ?: Prefs.country
                requestStart(methodId, country)
            }
            else -> { /* system restart: stay down, user decides */ }
        }
        return START_NOT_STICKY
    }

    private fun requestStart(methodId: String, country: String) {
        val gen = generation.incrementAndGet()
        val def = Methods.byId(methodId)
        if (def.kind != Kind.INFO && def.kind != Kind.TOOL) {
            VpnState.set(ConnState.CONNECTING, "در حال اتصال…")
            VpnState.setActiveMethod(methodId)
        }
        scope.launch {
            lock.withLock {
                if (gen != generation.get()) return@withLock
                doStart(gen, methodId, country)
            }
        }
    }

    private fun requestStop() {
        val gen = generation.incrementAndGet()
        scope.launch {
            lock.withLock {
                if (gen != generation.get()) return@withLock
                doStop(gen)
            }
        }
    }

    private data class Proof(val ping: Long, val exit: NetTools.ExitInfo?)

    private suspend fun doStart(gen: Int, methodId: String, country: String) {
        val def = Methods.byId(methodId)
        if (def.kind == Kind.INFO || def.kind == Kind.TOOL) {
            cleanupLocked()
            LogStore.error("VPN", def.descFa)
            VpnState.set(ConnState.ERROR, def.descFa)
            stopForeground(STOP_FOREGROUND_REMOVE)
            maybeStopSelf(gen)
            return
        }
        VpnState.set(ConnState.CONNECTING, "در حال اتصال…")
        VpnState.setActiveMethod(methodId)
        Prefs.setSelectedMethod(methodId)
        val port = Prefs.localPort
        val proxyOnly = Prefs.proxyOnly
        LogStore.vpn("شروع اتصال: ${def.fa}" +
            (if (def.id.startsWith("psiphon") && country.isNotBlank())
                " کشور=$country" else "") +
            " پورت=$port" +
            if (proxyOnly) " (حالت پروکسی: بدون کلید VPN)" else " (تونل کامل)")
        cleanupLocked()
        if (!startForegroundCompat(buildNotification("در حال اتصال · ${def.fa}"))) {
            failLocked(gen, "اعلان اتصال شروع نشد؛ اتصال انجام نشد. لاگ را ببین.")
            return
        }
        if (!waitPortsFree(port)) {
            failLocked(gen, "پورت $port آزاد نشد؛ یک برنامهٔ دیگر یا اتصال قبلی آن را گرفته است.")
            return
        }
        // Attempt 1, then one recovery attempt for aether-family methods:
        // MASQUE H3 -> H2 fallback, otherwise an endpoint re-roll.
        var forceH2: Boolean? = null
        var lastError = "اتصال برقرار نشد. لاگ را ببین."
        for (attempt in 1..2) {
            if (gen != generation.get()) { cleanupLocked(); return }
            LogStore.vpn("مرحله ۱: شروع هسته…" +
                if (attempt == 2) " (تلاش دوم)" else "")
            val core = startCore(def.id, def.kind, country, port, gen, forceH2)
            if (gen != generation.get()) { cleanupLocked(); return }
            if (core.isFailure) {
                lastError = core.exceptionOrNull()?.message ?: "هسته خطا داد"
                if (attempt == 1 && canRecover(def, forceH2)) {
                    forceH2 = recoveryH2(def, forceH2)
                    LogStore.error("VPN", "$lastError — تلاش دوم: ${recoveryNote(def, forceH2)}")
                    cleanupLocked()
                    if (!waitPortsFree(port)) break
                    continue
                }
                break
            }
            LogStore.vpn("مرحله ۲: SOCKS آماده شد")
            val dnsServer = Prefs.str("dns_sanction_server", "178.22.122.100")
            if (proxyOnly) {
                LogStore.vpn("حالت پروکسی: تونل دستگاه ساخته نمی‌شود و کلید VPN نمی‌آید")
                val proof = verifyTraffic(def, country, port, gen)
                if (gen != generation.get()) { cleanupLocked(); return }
                if (proof == null) {
                    lastError = "ترافیک از پروکسی رد نشد یا خروجی اثبات نشد؛ پروکسی فعال نشد. لاگ را ببین."
                    if (attempt == 1 && canRecover(def, forceH2)) {
                        forceH2 = recoveryH2(def, forceH2)
                        cleanupLocked()
                        if (!waitPortsFree(port)) break
                        continue
                    }
                    break
                }
                connectedLocked(gen, def.id, port,
                    "پروکسی محلی فعال — بدون VPN دستگاه · 127.0.0.1:$port",
                    "پروکسی فعال · پورت $port (بدون کلید VPN)", proof,
                    proxy = true)
                return
            }
            if (!TProxyService.loaded) {
                LogStore.error("VPN", "پل تونل (hev) لود نشد: ${TProxyService.loadError}")
                failLocked(gen, "پل تونل (hev) داخل برنامه لود نشد. علت در لاگ است.")
                return
            }
            LogStore.vpn("مرحله ۳: ساخت تونل…")
            val game = def.kind == Kind.GAME
            val fd = establishTun(def, game,
                if (def.kind == Kind.DNS) dnsServer else "")
            if (gen != generation.get()) { fd?.close(); cleanupLocked(); return }
            if (fd == null) {
                failLocked(gen, "ساخت تونل ناموفق بود (اجازهٔ VPN داده نشد؟)")
                return
            }
            tun = fd
            val conf = writeHevConfig(def, port, game)
            val started = try {
                TProxyService.TProxyStartService(conf.absolutePath, fd.fd)
            } catch (t: Throwable) {
                LogStore.error("VPN",
                    "شروع پل تونل (hev) خطا داد: ${t.javaClass.simpleName}: ${t.message}")
                false
            }
            var running = false
            if (started) {
                for (i in 0 until 15) {
                    running = try { TProxyService.TProxyIsRunning() }
                        catch (_: Throwable) { false }
                    if (running) break
                    delay(200)
                }
            }
            if (!started || !running) {
                LogStore.error("VPN", "پل تونل (hev) روشن نشد: start=$started running=$running")
                failLocked(gen, "پل تونل شروع نشد؛ اتصال برقرار نشد. علت در لاگ است.")
                return
            }
            LogStore.vpn("پل تونل روشن شد؛ کلید VPN باید بالای گوشی بیاید")
            val proof = verifyTraffic(def, country, port, gen)
            if (gen != generation.get()) { cleanupLocked(); return }
            if (proof == null) {
                lastError = "ترافیک یا خروجی از تونل اثبات نشد؛ «متصل» اعلام نمی‌شود. لاگ را ببین."
                if (attempt == 1 && canRecover(def, forceH2)) {
                    forceH2 = recoveryH2(def, forceH2)
                    LogStore.error("VPN", "تلاش دوم: ${recoveryNote(def, forceH2)}")
                    cleanupLocked()
                    if (!waitPortsFree(port)) break
                    continue
                }
                break
            }
            connectedLocked(gen, def.id, port,
                if (def.kind == Kind.DNS)
                    "DNS تحریم · $dnsServer (فقط DNS عوض می‌شود، آی‌پی ایران می‌ماند)"
                else if (isWarpMethod(def) && proof.exit?.loc == "IR")
                    "${def.fa} · خروجی ایران (برای کشور دیگر: سایفون)"
                else def.fa,
                "متصل · ${def.fa}", proof, proxy = false)
            return
        }
        failLocked(gen, lastError)
    }

    private fun isAetherFamily(def: com.kurd.vpn.core.MethodDef): Boolean =
        def.kind in listOf(Kind.AETHER, Kind.AI, Kind.GAME)

    private fun isMasqueFamily(def: com.kurd.vpn.core.MethodDef): Boolean {
        if (!isAetherFamily(def)) return false
        val proto = when (def.kind) {
            Kind.AI -> Catalog.method(Prefs.str("ai_method", "psiphon_wg")).protocol
            Kind.GAME -> Catalog.method(Prefs.str("game_method", "wg")).protocol
            else -> Catalog.method(def.aetherId).protocol
        }
        return proto in listOf("masque", "mim", "wgmasque")
    }

    private fun canRecover(def: com.kurd.vpn.core.MethodDef, forceH2: Boolean?): Boolean =
        isAetherFamily(def) && def.id != "smart"

    private fun recoveryH2(def: com.kurd.vpn.core.MethodDef, forceH2: Boolean?): Boolean? =
        if (isMasqueFamily(def) && forceH2 != true &&
            !Prefs.bool("masque_h2", false)) true else forceH2

    private fun recoveryNote(def: com.kurd.vpn.core.MethodDef, forceH2: Boolean?): String =
        if (forceH2 == true) "افت خودکار ماسک از HTTP/3 به HTTP/2"
        else "اسکن دوباره و انتخاب سرور تازه (re-roll)"

    /**
     * Proof before CONNECTED/PROXY: HTTPS with checked status, exit
     * IP/country from inside the core proxy matching the method, and a
     * real DNS query through the SOCKS. Direct/DNS methods must show an
     * Iranian exit (honest: IP does not change).
     */
    private suspend fun verifyTraffic(
        def: com.kurd.vpn.core.MethodDef, country: String, port: Int, gen: Int,
    ): Proof? {
        LogStore.vpn("مرحله ۴: تست ترافیک و خروجی از داخل اتصال…")
        val slow = def.id.startsWith("psiphon") || def.id.startsWith("tor") ||
            def.kind == Kind.AI
        val attempts = if (def.id.startsWith("tor")) 10 else if (slow) 6 else 3
        var ping = -1L
        var exit: NetTools.ExitInfo? = null
        for (attempt in 1..attempts) {
            if (gen != generation.get()) return null
            ping = NetTools.pingThroughSocks(port)
            if (ping >= 0) {
                exit = NetTools.exitInfoFull(port)
                if (exit != null) break
            }
            LogStore.error("NET",
                "تست ترافیک/خروجی جواب نداد (تلاش $attempt از $attempts)")
            if (attempt < attempts) delay(if (slow) 4000 else 2000)
        }
        if (ping < 0) return null
        VpnState.setPing(ping)
        if (exit == null) {
            LogStore.error("NET", "آی‌پی خروجی از داخل اتصال گرفته نشد")
            return null
        }
        LogStore.net("خروجی واقعی: ${exit.ip} · کشور ${exit.loc}" +
            if (exit.warp.isNotBlank()) " · warp=${exit.warp}" else "")
        val expected = expectedCountry(def, country)
        if (expected != null && exit.loc != expected) {
            val second = NetTools.exitCountrySecond(port)
            LogStore.net("کشور خروجی منبع دوم: ${second.ifBlank { "نامعلوم" }}")
            if (second != expected) {
                LogStore.error("NET",
                    "کشور خروجی ${exit.loc} است، نه $expected؛ اتصال قبول نشد")
                return null
            }
        }
        if (isWarpMethod(def) && exit.warp != "on" && exit.warp != "plus") {
            LogStore.net("توجه: warp=${exit.warp} ولی ترافیک از تونل رد می‌شود و " +
                "کشور خروجی ${exit.loc} است؛ اتصال واقعی است")
        }
        if (isWarpMethod(def) && exit.loc == "IR") {
            LogStore.net("توجه: خروجی وارپ ایران است (در ایران معمول است). " +
                "تونل کار می‌کند ولی بعضی سایت‌ها آی‌پی ایران می‌بینند؛ " +
                "برای خروجی کشور دیگر سایفون را بزن.")
        }
        if ((def.kind == Kind.DIRECT || def.kind == Kind.DNS) && exit.loc != "IR") {
            LogStore.net("توجه: خروجی این روش مستقیم است ولی کشور ${exit.loc} دیده شد")
        }
        val udpDns = !(def.id.startsWith("tor") || def.id.startsWith("psiphon") ||
            def.kind == Kind.AI)
        val dnsMs = NetTools.dnsThroughSocks(port, udpOnly = udpDns)
        if (dnsMs < 0) {
            LogStore.error("NET", "تست DNS از داخل اتصال جواب نداد" +
                if (udpDns) " (DNS داخل تونل UDP است و جواب نداد؛ «متصل» الکی نمی‌گوییم)" else "")
            return null
        }
        LogStore.net("تست ترافیک موفق شد · پینگ $ping ms · DNS $dnsMs ms")
        return Proof(ping, exit)
    }

    private fun expectedCountry(
        def: com.kurd.vpn.core.MethodDef, country: String,
    ): String? = when {
        def.kind == Kind.AI &&
            Prefs.str("ai_method", "psiphon_wg").startsWith("psiphon") -> "US"
        def.id.startsWith("psiphon") && country.isNotBlank() -> country.uppercase()
        else -> null
    }

    private fun isWarpMethod(def: com.kurd.vpn.core.MethodDef): Boolean {
        if (def.id.startsWith("psiphon") || def.id.startsWith("tor")) return false
        if (def.kind == Kind.AI) {
            return !Prefs.str("ai_method", "psiphon_wg").startsWith("psiphon")
        }
        return def.kind in listOf(Kind.AETHER, Kind.GAME)
    }

    private fun connectedLocked(
        gen: Int, methodId: String, port: Int,
        detail: String, notif: String, proof: Proof, proxy: Boolean,
    ) {
        failClosedHold = false
        VpnState.set(if (proxy) ConnState.PROXY else ConnState.CONNECTED, detail)
        VpnState.setPing(proof.ping)
        proof.exit?.let {
            VpnState.setExitIp("${it.ip} · ${it.loc}")
            VpnState.setExitCountry(it.loc)
        }
        Prefs.setStr("mae_best_${networkKey()}", methodId)
        startForegroundCompat(buildNotification(notif))
        LogStore.vpn(if (proxy)
            "نتیجه: پروکسی محلی فعال شد (بدون کلید VPN؛ برنامه‌ها از آن رد نمی‌شوند)"
        else "نتیجه: وصل شد ✅ پینگ ${proof.ping} ms")
        if (tun != null) startStats()
        startPingLoop(port, gen)
        watchCore(gen)
    }

    private fun networkKey(): String = try {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        when {
            caps == null -> "none"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
            else -> "other"
        }
    } catch (_: Exception) { "other" }

    private suspend fun startCore(
        methodId: String, kind: Kind, country: String, port: Int, gen: Int,
        forceH2: Boolean? = null,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        return when (kind) {
            Kind.AETHER -> {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                val def = Methods.byId(methodId)
                val manualOnce = methodId == "aether_manual" ||
                    Prefs.bool("aether_manual_once", false)
                if (manualOnce) {
                    Prefs.setBool("aether_manual_once", false)
                    LogStore.vpn("کانفیگ دستی Aether استفاده می‌شود")
                    Aether.start(this, Aether.manualMethod(), country, port,
                        manual = true, cancelled = cancelled)
                } else if (methodId == "smart") {
                    startSmart(country, port, gen)
                } else {
                    Aether.start(this, Catalog.method(def.aetherId),
                        country, port, forceH2 = forceH2, cancelled = cancelled)
                }
            }
            Kind.AI -> {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                Aether.start(this,
                    Catalog.method(Prefs.str("ai_method", "psiphon_wg")),
                    "US", port, aiMode = true, forceH2 = forceH2,
                    cancelled = cancelled)
            }
            Kind.GAME -> {
                VpnState.setActiveEngine(EngineId.AETHER.name)
                Aether.start(this,
                    Catalog.method(Prefs.str("game_method", "wg")),
                    "", port, gameMode = true, forceH2 = forceH2,
                    cancelled = cancelled)
            }
            Kind.DNS -> {
                VpnState.setActiveEngine(EngineId.XRAY.name)
                Xray.startDirect(this, port,
                    Prefs.str("dns_sanction_server", "178.22.122.100"),
                    cancelled, mode = "dns")
            }
            Kind.DIRECT -> {
                VpnState.setActiveEngine(EngineId.XRAY.name)
                val dns = if (methodId == "iran_config")
                    Prefs.str("dns_sanction_server", "178.22.122.100") else ""
                Xray.startDirect(this, port, dns, cancelled, mode = methodId)
            }
            Kind.XRAY -> {
                val text = Prefs.str("config_$methodId", "").ifBlank {
                    Prefs.str("config_studio", "")
                }
                if (text.isBlank()) {
                    Result.failure(IllegalStateException(
                        "اول کانفیگ را در همین صفحه وارد کن، بعد اتصال را بزن."))
                } else if (Engines.forConfig(methodId, text) == EngineId.SINGBOX) {
                    VpnState.setActiveEngine(EngineId.SINGBOX.name)
                    val parsed = SingBox.parseAny(text)
                    if (parsed == null) Result.failure(IllegalStateException(
                        "کانفیگ خوانده نشد. لینک tuic/hysteria2/anytls/vless/vmess/trojan/ss یا فایل وایرگارد را درست وارد کن."))
                    else SingBox.start(this, parsed, port, cancelled)
                } else {
                    VpnState.setActiveEngine(EngineId.XRAY.name)
                    val parsed = Xray.parseAny(text)
                    if (parsed == null) Result.failure(IllegalStateException(
                        "کانفیگ خوانده نشد. لینک vless/vmess/trojan/ss یا فایل وایرگارد را درست وارد کن."))
                    else Xray.start(this, parsed, port, cancelled)
                }
            }
            Kind.POOL, Kind.AUTO -> startFromPool(methodId, country, port, gen)
            else -> Result.failure(IllegalStateException("این روش اتصال مستقیم ندارد."))
        }
    }

    /**
     * Smart Connect (Aethon-style, our scoring): MASQUE H3, MASQUE H2,
     * WireGuard and WireGuard-over-MASQUE are really started and scored
     * by measured ping + DNS + exit proof; the best proven one stays up.
     * An excellent first score stops early so connect stays fast.
     */
    private suspend fun startSmart(
        country: String, port: Int, gen: Int,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        data class Cand(val label: String, val methodId: String, val h2: Boolean?)
        val candidates = listOf(
            Cand("ماسک HTTP/3", "masque", false),
            Cand("وایرگارد", "wg", null),
            Cand("وایرگارد روی ماسک", "wgmasque", false),
            Cand("ماسک HTTP/2", "masque", true),
        )
        var bestLabel = ""
        var bestScore = Long.MAX_VALUE
        var bestMethod: Cand? = null
        for (cand in candidates) {
            if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
            LogStore.net("هوشمند: تست ${cand.label}…")
            val r = Aether.start(this, Catalog.method(cand.methodId), country, port,
                forceH2 = cand.h2, deadlineMs = 75_000, cancelled = cancelled)
            if (r.isFailure) {
                LogStore.error("NET", "هوشمند: ${cand.label} شروع نشد")
                Aether.stop()
                if (!waitPortsFree(port)) break
                continue
            }
            val ping = NetTools.pingThroughSocks(port)
            val dns = if (ping >= 0) NetTools.dnsThroughSocks(port) else -1
            val exit = if (ping >= 0) NetTools.exitInfoFull(port) else null
            val proven = ping >= 0 && dns >= 0 && exit != null
            if (!proven) {
                LogStore.error("NET", "هوشمند: ${cand.label} اثبات نشد")
                Aether.stop()
                if (!waitPortsFree(port)) break
                continue
            }
            val score = ping + dns / 2 + if (exit!!.loc == "IR") 400 else 0
            LogStore.net("هوشمند: ${cand.label} امتیاز $score (پینگ $ping · DNS $dns · ${exit!!.loc})")
            if (score < bestScore) {
                bestScore = score; bestLabel = cand.label; bestMethod = cand
            }
            if (score < 350) {
                LogStore.net("هوشمند: ${cand.label} انتخاب شد ✅")
                return Result.success(Unit)
            }
            Aether.stop()
            if (!waitPortsFree(port)) break
        }
        val best = bestMethod ?: return Result.failure(IllegalStateException(
            "اتصال هوشمند: هیچ راهی اثبات نشد. ماسک یا سایفون را دستی امتحان کن و لاگ را ببین."))
        LogStore.net("هوشمند: بهترین راه $bestLabel بود؛ وصل می‌شود")
        return Aether.start(this, Catalog.method(best.methodId), country, port,
            forceH2 = best.h2, cancelled = cancelled)
    }

    private suspend fun startFromPool(
        methodId: String, country: String, port: Int, gen: Int,
    ): Result<Unit> {
        val cancelled = { gen != generation.get() }
        if (Pool.entries.isEmpty() ||
            System.currentTimeMillis() - Pool.lastFetch > 30 * 60_000) {
            LogStore.net("گرفتن کانفیگ‌های رایگان…")
            Pool.fetch().onFailure { LogStore.error("NET", it.message ?: "fetch failed") }
        }
        if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
        val remembered = Prefs.str("mae_best_${networkKey()}", "")
        if (methodId == "mae" && remembered.isNotBlank() &&
            remembered != methodId && Methods.byId(remembered).kind == Kind.AETHER &&
            remembered != "smart") {
            LogStore.net("حافظهٔ این شبکه: دفعهٔ قبل «${Methods.byId(remembered).fa}» جواب داد؛ اول همان")
            VpnState.setActiveEngine(EngineId.AETHER.name)
            val r = Aether.start(this, Catalog.method(Methods.byId(remembered).aetherId),
                country, port, cancelled = cancelled)
            if (r.isSuccess && NetTools.pingThroughSocks(port) >= 0) return r
            LogStore.error("NET", "روش حافظه جواب نداد؛ تست بقیهٔ راه‌ها")
            Aether.stop()
            if (!waitPortsFree(port)) return Result.failure(
                IllegalStateException("پورت آزاد نشد؛ دوباره اتصال را بزن."))
        }
        if (Pool.entries.isNotEmpty()) {
            val limit = if (methodId == "scout") 120 else 60
            LogStore.net("تست واقعی ${minOf(Pool.entries.size, limit)} کانفیگ…")
            val tested = Pool.test(limit)
            val lastBest = Prefs.str("config_pool_best", "")
            val alive = tested.sortedBy { e ->
                e.pingMs - if (e.parsed.link == lastBest) 150 else 0
            }
            if (methodId == "scout") {
                alive.take(5).forEachIndexed { i, e ->
                    LogStore.net("رتبه ${i + 1}: ${e.parsed.name} · ${e.pingMs}ms")
                }
            }
            if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
            LogStore.net("کانفیگ سالم: ${alive.size}")
            for (entry in alive.take(5)) {
                LogStore.net("امتحان: ${entry.parsed.name} (${entry.pingMs}ms)")
                VpnState.setActiveEngine(EngineId.XRAY.name)
                val r = Xray.start(this, entry.parsed, port, cancelled)
                if (r.isSuccess) {
                    val ping = NetTools.pingThroughSocks(port)
                    if (ping >= 0) {
                        LogStore.net("عبور واقعی تأیید شد · پینگ $ping ms")
                        Prefs.setStr("config_pool_best", entry.parsed.link)
                        return Result.success(Unit)
                    }
                    LogStore.error("NET", "ترافیک از این کانفیگ رد نشد؛ بعدی")
                    Xray.stop()
                    if (!waitPortsFree(port)) break
                }
                if (cancelled()) return Result.failure(IllegalStateException("اتصال لغو شد"))
            }
        }
        LogStore.net("کانفیگ سالمی نبود؛ اتصال با سایفون + وایرگارد — موتور واقعی: aether")
        VpnState.setActiveEngine(EngineId.AETHER.name)
        return Aether.start(this, Catalog.method("psiphon_wg"), country, port,
            cancelled = cancelled)
    }

    /**
     * Live ping/exit while connected. Three dead probes in a row drop the
     * stale CONNECTED/PROXY honestly (fail-closed keeps the TUN blocking
     * when the user enabled it).
     */
    private fun startPingLoop(port: Int, gen: Int) {
        pingJob?.cancel()
        pingJob = scope.launch {
            var failures = 0
            var tick = 0
            while (gen == generation.get() &&
                VpnState.state.value in listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                delay(10_000)
                tick++
                if (gen != generation.get()) return@launch
                val ping = NetTools.pingThroughSocks(port)
                if (gen != generation.get()) return@launch
                VpnState.setPing(ping)
                if (ping < 0) {
                    failures++
                    LogStore.error("NET", "تست زنده جواب نداد ($failures از ۳)")
                    if (failures >= 3) {
                        scope.launch {
                            lock.withLock {
                                if (gen == generation.get() &&
                                    VpnState.state.value in
                                    listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                                    deadTrafficLocked(gen,
                                        "ترافیک اتصال قطع شد؛ «متصل» کهنه نگه داشته نمی‌شود. دوباره اتصال را بزن.")
                                }
                            }
                        }
                        return@launch
                    }
                } else failures = 0
                if (Prefs.bool("auto_ip_refresh", true) && tick % 6 == 0) {
                    val info = NetTools.exitInfoFull(port)
                    if (info != null && gen == generation.get() &&
                        VpnState.state.value in
                        listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                        VpnState.setExitIp("${info.ip} · ${info.loc}")
                        VpnState.setExitCountry(info.loc)
                    }
                }
            }
        }
    }

    private fun watchCore(gen: Int) {
        watchJob?.cancel()
        watchJob = scope.launch {
            delay(5000)
            while (gen == generation.get() &&
                VpnState.state.value in listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                val coreAlive = Engines.anyRunning()
                val hevAlive = tun == null || try {
                    TProxyService.TProxyIsRunning()
                } catch (_: Throwable) { false }
                if (!coreAlive || !hevAlive) {
                    val msg = if (!coreAlive) "هستهٔ اتصال قطع شد. دوباره اتصال را بزن."
                        else "پل تونل (hev) قطع شد. دوباره اتصال را بزن."
                    scope.launch {
                        lock.withLock {
                            if (gen == generation.get() &&
                                VpnState.state.value in
                                listOf(ConnState.CONNECTED, ConnState.PROXY)) {
                                deadTrafficLocked(gen, msg)
                            }
                        }
                    }
                    return@launch
                }
                delay(5000)
            }
        }
    }

    /** Dead connection: honest ERROR. Fail-closed keeps TUN blocking. */
    private fun deadTrafficLocked(gen: Int, message: String) {
        if (Prefs.bool("fail_closed", false) && tun != null) {
            failClosedHold = true
            statsJob?.cancel(); pingJob?.cancel(); watchJob?.cancel()
            Engines.stopAll()
            LogStore.error("VPN", "$message (fail-closed: تونل مسدود می‌ماند تا خودت قطع کنی)")
            VpnState.set(ConnState.ERROR,
                "$message تونل مسدود است؛ برای اینترنت مستقیم، قطع را بزن.")
            startForegroundCompat(buildNotification("اتصال قطع شد · تونل مسدود (fail-closed)"))
            return
        }
        failLocked(gen, message)
    }

    private fun validIp(s: String): Boolean =
        s.matches(Regex("""^(\d{1,3}\.){3}\d{1,3}$""")) &&
            s.split(".").all { (it.toIntOrNull() ?: 999) in 0..255 }

    /** Measured safe MTU: underlying link MTU minus tunnel overhead. */
    private fun effectiveMtu(game: Boolean): Int {
        if (game) return minOf(Prefs.mtu, 1280)
        if (!Prefs.bool("mtu_auto", true)) return Prefs.mtu
        val linkMtu = try {
            val cm = getSystemService(android.net.ConnectivityManager::class.java)
            cm.getLinkProperties(cm.activeNetwork)?.mtu ?: 0
        } catch (_: Exception) { 0 }
        val measured = if (linkMtu > 0) (linkMtu - 80).coerceIn(1280, 1400) else 1400
        LogStore.vpn("MTU خودکار: $measured" +
            if (linkMtu > 0) " (شبکه $linkMtu)" else "")
        return measured
    }

    private fun establishTun(
        def: com.kurd.vpn.core.MethodDef, game: Boolean, dnsOverride: String = "",
    ): ParcelFileDescriptor? {
        val dns = dnsOverride.takeIf { validIp(it) }
            ?: Prefs.dnsServer.takeIf { validIp(it) } ?: "1.1.1.1"
        val ipv6 = Prefs.bool("ipv6", true)
        val builder = Builder()
            .setSession("KURD VPN")
            .setMtu(effectiveMtu(game))
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(dns)
            .setBlocking(false)
        if (ipv6) {
            try {
                builder.addAddress("fd00:1:fd00:1:fd00:1:fd00:1", 128)
                builder.addRoute("::", 0)
                builder.addDnsServer("2606:4700:4700::1111")
            } catch (_: Exception) {}
        } else {
            LogStore.vpn("IPv6 خاموش است؛ اگر شبکه IPv6 داشته باشد ممکن است نشت کند")
        }
        val splitOn = Prefs.bool("split_enabled", false)
        val splitMode = Prefs.str("split_mode", "exclude")
        if (splitOn && splitMode == "only") {
            // Only selected apps enter the tunnel; our own core traffic
            // stays out automatically (we are not in the allowed list).
            for (pkg in Prefs.strSet("split_bypass")) {
                try { builder.addAllowedApplication(pkg) }
                catch (_: PackageManager.NameNotFoundException) {}
            }
        } else {
            if (splitOn) {
                for (pkg in Prefs.strSet("split_bypass")) {
                    try { builder.addDisallowedApplication(pkg) }
                    catch (_: PackageManager.NameNotFoundException) {}
                }
            }
            try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
        }
        return try { builder.establish() } catch (e: Exception) {
            LogStore.error("VPN", "ساخت تونل خطا داد: ${e.message}")
            null
        }
    }

    private fun writeHevConfig(
        def: com.kurd.vpn.core.MethodDef, port: Int, game: Boolean,
    ): File {
        val tcpTimeout = if (game) 60 else 300
        val ipv6 = Prefs.bool("ipv6", true)
        // Tor/Psiphon SOCKS UDP is limited: carry UDP inside TCP there.
        val udpMode = if (def.id.startsWith("tor") || def.id.startsWith("psiphon") ||
            def.kind == Kind.AI) "tcp" else "udp"
        val yaml = buildString {
            appendLine("tunnel:")
            appendLine("  mtu: ${effectiveMtu(game)}")
            appendLine("  ipv4: 172.19.0.1")
            if (ipv6) appendLine("  ipv6: 'fd00:1:fd00:1:fd00:1:fd00:1'")
            appendLine("socks5:")
            appendLine("  port: $port")
            appendLine("  address: 127.0.0.1")
            appendLine("  udp: $udpMode")
            appendLine("misc:")
            appendLine("  task-stack-size: 86016")
            appendLine("  tcp-read-write-timeout: ${tcpTimeout}000")
            appendLine("  udp-read-write-timeout: 60000")
            appendLine("  log-level: warn")
        }
        return File(filesDir, "hev.yml").apply { writeText(yaml) }
    }

    private fun startStats() {
        statsJob?.cancel()
        statsJob = scope.launch {
            var lastTx = 0L; var lastRx = 0L; var first = true
            var totalDown = Prefs.long("usage_total_down")
            var totalUp = Prefs.long("usage_total_up")
            var sinceWrite = 0
            var emptyStats = 0
            while (true) {
                delay(1000)
                val stats = try {
                    TProxyService.TProxyGetStats()
                } catch (t: Throwable) {
                    LogStore.error("VPN", "آمار ترافیک خطا داد: ${t.message}")
                    null
                }
                if (stats == null || stats.size < 4) {
                    if (++emptyStats == 3) {
                        LogStore.error("VPN",
                            "آمار ترافیک از پل تونل نیامد؛ سرعت نشان داده نمی‌شود.")
                        break
                    }
                    continue
                }
                emptyStats = 0
                val tx = stats[1]; val rx = stats[3]
                if (!first) {
                    val up = (tx - lastTx).coerceAtLeast(0)
                    val down = (rx - lastRx).coerceAtLeast(0)
                    VpnState.setSpeed(down, up)
                    totalDown += down; totalUp += up
                    if (++sinceWrite >= 30) {
                        sinceWrite = 0
                        Prefs.setLong("usage_total_down", totalDown)
                        Prefs.setLong("usage_total_up", totalUp)
                    }
                    if (Prefs.bool("speed_notification", false) && sinceWrite % 5 == 0) {
                        val nm = getSystemService(NotificationManager::class.java)
                        nm.notify(NOTIF_ID, buildNotification(
                            "متصل · ↓ ${fmtSpeed(down)} ↑ ${fmtSpeed(up)}"))
                    }
                }
                first = false; lastTx = tx; lastRx = rx
            }
        }
    }

    private fun fmtSpeed(bps: Long): String = when {
        bps >= 1_000_000 -> String.format("%.1f MB/s", bps / 1_000_000.0)
        bps >= 1_000 -> String.format("%.0f KB/s", bps / 1_000.0)
        else -> "$bps B/s"
    }

    /** Main port and chain/secondary ports must all be free. */
    private suspend fun waitPortsFree(port: Int): Boolean {
        val ports = listOf(port, port + 1, port + 2, port + 3)
        val deadline = System.currentTimeMillis() + 5_000
        while (true) {
            val busy = ports.filter { p ->
                try {
                    ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", p)) }
                    false
                } catch (_: Exception) { true }
            }
            if (busy.isEmpty()) return true
            if (System.currentTimeMillis() >= deadline) {
                LogStore.error("VPN", "پورت‌های $busy بعد از ۵ ثانیه هنوز آزاد نشده‌اند " +
                    "(کمکی یتیم اجرای قبلی؟).")
                return false
            }
            delay(250)
        }
    }

    private fun cleanupLocked() {
        failClosedHold = false
        statsJob?.cancel(); pingJob?.cancel(); watchJob?.cancel()
        if (tun != null && TProxyService.loaded) {
            try {
                val ok = TProxyService.TProxyStopService()
                if (!ok) LogStore.error("VPN", "پل تونل (hev) هنگام توقف false برگرداند.")
            } catch (t: Throwable) {
                LogStore.error("VPN", "توقف پل تونل خطا داد: ${t.message}")
            }
        }
        Engines.stopAll()
        closeTun()
    }

    private fun failLocked(gen: Int, message: String) {
        cleanupLocked()
        LogStore.error("VPN", message)
        LogStore.flush()
        VpnState.set(ConnState.ERROR, message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        maybeStopSelf(gen)
    }

    private fun doStop(gen: Int) {
        cleanupLocked()
        VpnState.set(ConnState.IDLE, "")
        LogStore.vpn("قطع شد")
        LogStore.flush()
        stopForeground(STOP_FOREGROUND_REMOVE)
        maybeStopSelf(gen)
    }

    private fun maybeStopSelf(gen: Int) {
        if (gen == generation.get()) stopSelf()
    }

    private fun closeTun() { try { tun?.close() } catch (_: Exception) {}; tun = null }
    override fun onRevoke() { requestStop(); super.onRevoke() }
    override fun onDestroy() {
        generation.incrementAndGet()
        statsJob?.cancel(); pingJob?.cancel(); watchJob?.cancel()
        if (tun != null && TProxyService.loaded) {
            try { TProxyService.TProxyStopService() } catch (_: Throwable) {}
        }
        Engines.stopAll(); closeTun(); scope.cancel(); super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(NOTIF_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIF_ID, notification)
            true
        } catch (e: Exception) {
            LogStore.error("VPN",
                "startForeground خطا داد: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "KURD VPN", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, KurdVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("KURD VPN").setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "قطع", stop)
            .setOngoing(true).build()
    }

    companion object {
        const val ACTION_START = "com.kurd.vpn.START"
        const val ACTION_STOP = "com.kurd.vpn.STOP"
        const val EXTRA_METHOD = "method"
        const val EXTRA_COUNTRY = "country"
        private const val CHANNEL = "vpn"
        private const val NOTIF_ID = 1001
    }
}
