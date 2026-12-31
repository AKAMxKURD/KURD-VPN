package com.kurd.vpn.core

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import com.bringyour.sdk.ConnectLocation
import com.bringyour.sdk.ConnectLocationId
import com.bringyour.sdk.DeviceLocal
import com.bringyour.sdk.IoLoop
import com.bringyour.sdk.NetworkSpace
import com.bringyour.sdk.Sdk
import com.bringyour.sdk.Sub
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * URnetwork (official SDK, MPL-2.0, AAR pinned in build.gradle.kts).
 * Own integration code; the SDK owns the packet path: KurdVpnService
 * establishes the TUN and hands the detached fd to Sdk.newIoLoop,
 * which pumps packets inside Go. This path never touches hev/SOCKS.
 *
 * Account: instant account via networkCreate with NO auth method
 * (no email/phone/password/card). The server returns a seedphrase
 * exactly once; it is handed to the UI once and NEVER stored or
 * logged here. byJwt / byClientJwt live encrypted in SecretStore.
 * The network space uses NoStorage so the SDK does not persist
 * credentials in plaintext local state; everything the device needs
 * (provide OFF, routeLocal, connect location) is set on each start.
 *
 * Sharing/provide is OFF and locked: ProvideModeNone +
 * providePaused=true on every device creation, and no UI switch
 * exists to turn it on. The phone never exits other people's
 * traffic.
 */
object UrEngine {
    private const val KEY_BY_JWT = "urnetwork_by_jwt"
    private const val KEY_CLIENT_JWT = "urnetwork_client_jwt"

    private val lock = Any()
    private var space: NetworkSpace? = null
    private var device: DeviceLocal? = null
    private var ioLoop: IoLoop? = null
    private var jwtSub: Sub? = null
    private var logoutSub: Sub? = null

    @Volatile var lastCountry: String = ""
        private set
    @Volatile var lastProviderCount: Long = 0
        private set

    data class Country(val code: String, val name: String, val providers: Int)
    data class Usage(
        val startBytes: Long, val remainingBytes: Long,
        val usedBytes: Long, val openBytes: Long,
    )
    data class TunnelInfo(
        val ipv4: String, val ipv6: String,
        val dns4: List<String>, val dns6: List<String>,
        val mtu: Int, val ipv6Prefix: Int,
        val country: String, val providers: Long,
    )

    fun hasAccount(): Boolean = SecretStore.get(KEY_BY_JWT).isNotBlank()

    fun isAlive(): Boolean = synchronized(lock) { device != null } &&
        try {
            val ws = synchronized(lock) { device }?.windowStatus
            ws != null && ws.providerStateAdded > 0
        } catch (_: Throwable) { false }

    private fun ensureSpace(): NetworkSpace = synchronized(lock) {
        space?.let { return it }
        val manager = Sdk.newNetworkSpaceManagerNoStorage()
        val key = Sdk.newNetworkSpaceKey("ur.network", "main")
        // Production derivation prefers migrationHostName; the
        // shipping apps reach api.bringyour.com (ur.io SDK guide).
        val created = manager.updateNetworkSpace(key) { values ->
            values.migrationHostName = "bringyour.com"
        } ?: throw IllegalStateException("URnetwork network space ساخته نشد")
        space = created
        created
    }

    private fun instanceId(): com.bringyour.sdk.Id {
        val saved = Prefs.str("urnetwork_instance_id", "").trim()
        if (saved.isNotBlank()) {
            try { return Sdk.parseId(saved) } catch (_: Throwable) {}
        }
        val fresh = Sdk.newId()
        Prefs.setStr("urnetwork_instance_id", fresh.toString())
        return fresh
    }

    /**
     * Instant account. [termsAgreed] must come from the user's own
     * tick in the panel; without it nothing is sent. Returns the
     * one-time seedphrase for the UI to show/copy once. The phrase
     * is not stored anywhere in this app.
     */
    suspend fun createAccount(termsAgreed: Boolean): Result<String> {
        if (!termsAgreed) return Result.failure(IllegalStateException(
            "اول تیک قبول قوانین URnetwork را بزن."))
        if (hasAccount()) return Result.failure(IllegalStateException(
            "حساب URnetwork از قبل ساخته شده است."))
        return withContext(Dispatchers.IO) {
            try {
                val api = ensureSpace().api
                    ?: return@withContext Result.failure(
                        IllegalStateException("URnetwork API آماده نشد"))
                val args = com.bringyour.sdk.NetworkCreateArgs().apply {
                    // Compatibility name; newer servers generate
                    // their own instant-account name and ignore it.
                    networkName = "guest-${UUID.randomUUID()}"
                    terms = true
                    productUpdatesOptOut = true
                    // No userAuth/password/wallet: this is the
                    // seedphrase instant-account path.
                }
                val answer = withTimeoutOrNull(60_000L) {
                    suspendCancellableCoroutine<Result<String>> { cont ->
                        val done = AtomicBoolean(false)
                        api.networkCreate(args) { result, err ->
                            if (!done.compareAndSet(false, true)) return@networkCreate
                            // Read SDK objects on its own thread;
                            // never log seedphrase or JWTs.
                            val seed = result?.seedphrase
                                ?.takeIf { it.isNotBlank() }
                            val byJwt = result?.network?.byJwt
                                ?.takeIf { it.isNotBlank() }
                            val refusal = result?.error?.message
                            cont.resume(when {
                                err != null -> Result.failure(
                                    IllegalStateException(
                                        "ساخت حساب URnetwork جواب نداد؛ " +
                                            "اینترنت را چک کن و دوباره بزن."))
                                refusal != null -> Result.failure(
                                    IllegalStateException(
                                        "URnetwork حساب را قبول نکرد: $refusal"))
                                seed != null && byJwt != null -> {
                                    // Persist the token BEFORE the
                                    // one-time phrase reaches the UI,
                                    // so a rotation/back press can
                                    // never orphan the account.
                                    if (SecretStore.put(KEY_BY_JWT, byJwt)) {
                                        try { api.byJwt = byJwt }
                                        catch (_: Throwable) {}
                                        LogStore.net(
                                            "URnetwork: حساب فوری ساخته شد " +
                                                "(بدون ایمیل و کارت)")
                                        Result.success(seed)
                                    } else Result.failure(
                                        IllegalStateException(
                                            "حساب ساخته شد ولی ذخیرهٔ امن " +
                                                "توکن نشد؛ عبارت بازیابی را " +
                                                "از دست نده و دوباره تلاش نکن " +
                                                "تا حساب دوم ساخته نشود."))
                                }
                                else -> Result.failure(
                                    IllegalStateException(
                                        "URnetwork جواب کامل نداد؛ " +
                                            "دوباره تلاش کن."))
                            })
                        }
                    }
                } ?: Result.failure(IllegalStateException(
                    "ساخت حساب URnetwork طول کشید و جواب نیامد؛ " +
                        "اینترنت را چک کن و دوباره بزن."))
                answer
            } catch (t: Throwable) {
                LogStore.error("NET",
                    "URnetwork ساخت حساب خطا داد: ${t.javaClass.simpleName}")
                Result.failure(IllegalStateException(
                    "ساخت حساب URnetwork خطا داد؛ لاگ را ببین."))
            }
        }
    }

    /** byJwt -> byClientJwt (the device constructor's token). */
    private suspend fun ensureClientJwt(): String {
        val saved = SecretStore.get(KEY_CLIENT_JWT)
        if (saved.isNotBlank()) return saved
        val byJwt = SecretStore.get(KEY_BY_JWT)
        if (byJwt.isBlank()) throw IllegalStateException(
            "اول در تنظیمات URnetwork دکمهٔ «ساخت حساب فوری» را بزن.")
        val api = ensureSpace().api
            ?: throw IllegalStateException("URnetwork API آماده نشد")
        try { api.byJwt = byJwt } catch (_: Throwable) {}
        val args = com.bringyour.sdk.AuthNetworkClientArgs().apply {
            deviceDescription = "KURD VPN"
            deviceSpec = Build.MODEL ?: "Android"
            timeZone = java.util.TimeZone.getDefault().id
            locale = java.util.Locale.getDefault().toLanguageTag()
        }
        val clientJwt = withTimeoutOrNull(45_000L) {
            suspendCancellableCoroutine<String?> { cont ->
                val done = AtomicBoolean(false)
                api.authNetworkClient(args) { result, err ->
                    if (!done.compareAndSet(false, true)) return@authNetworkClient
                    cont.resume(
                        if (err == null && result?.error == null)
                            result?.byClientJwt?.takeIf { it.isNotBlank() }
                        else null)
                }
            }
        } ?: throw IllegalStateException(
            "ورود دستگاه به URnetwork جواب نداد؛ اینترنت را چک کن.")
        SecretStore.put(KEY_CLIENT_JWT, clientJwt)
        return clientJwt
    }

    private suspend fun ensureDevice(ctx: Context): DeviceLocal {
        synchronized(lock) { device?.let { return it } }
        val clientJwt = ensureClientJwt()
        val appVersion = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0)
                .versionName ?: "6.13"
        } catch (_: Throwable) { "6.13" }
        val created = withContext(Dispatchers.IO) {
            Sdk.newDeviceLocalWithMemoryTarget(
                ensureSpace(), clientJwt, "KURD VPN",
                Build.MODEL ?: "Android", appVersion, instanceId(),
                /* enableRpc */ false,
                /* keyMaterial: pure client, never provides */ null,
                64L * 1024 * 1024,
            ) ?: throw IllegalStateException("دستگاه URnetwork ساخته نشد")
        }
        // Sharing OFF, locked, before anything can connect.
        try {
            created.providePaused = true
            created.provideMode = Sdk.ProvideModeNone
            created.provideControlMode = Sdk.ProvideControlModeNever
            // Fail closed: no local fallback when the window is down.
            created.routeLocal = false
            created.offline = true
        } catch (t: Throwable) {
            try { created.close() } catch (_: Throwable) {}
            throw IllegalStateException(
                "تنظیم دستگاه URnetwork نشد (${t.javaClass.simpleName})")
        }
        val jwtListener = try {
            created.addJwtRefreshListener { refreshed ->
                if (!refreshed.isNullOrBlank())
                    SecretStore.put(KEY_CLIENT_JWT, refreshed)
            }
        } catch (_: Throwable) { null }
        val logoutListener = try {
            created.addAuthLogoutListener {
                // Server rejected the client token: drop it so the
                // next connect re-auths from the account token.
                SecretStore.put(KEY_CLIENT_JWT, "")
                LogStore.error("NET",
                    "URnetwork: ورود دستگاه رد شد؛ دفعهٔ بعد دوباره " +
                        "وارد می‌شود.")
            }
        } catch (_: Throwable) { null }
        synchronized(lock) {
            if (device != null) {
                try { created.close() } catch (_: Throwable) {}
                return device!!
            }
            device = created
            jwtSub = jwtListener
            logoutSub = logoutListener
        }
        LogStore.net("URnetwork: دستگاه آماده شد · اشتراک‌گذاری خاموش و قفل")
        return created
    }

    private fun readCountries(dev: DeviceLocal): List<Country> {
        val vc = dev.openLocationsViewController() ?: return emptyList()
        try {
            vc.start()
            // The feed loads async; poll the snapshot briefly.
            val deadline = System.currentTimeMillis() + 20_000L
            while (System.currentTimeMillis() < deadline) {
                val list = try {
                    vc.snapshot?.locations?.countries
                } catch (_: Throwable) { null }
                if (list != null && list.len() > 0) {
                    val out = mutableListOf<Country>()
                    for (i in 0 until list.len()) {
                        val loc = list.get(i) ?: continue
                        val cc = loc.countryCode?.trim()?.uppercase()
                            .orEmpty()
                        if (cc.length != 2) continue
                        out += Country(cc, loc.name?.trim().orEmpty()
                            .ifBlank { cc }, loc.providerCount)
                    }
                    if (out.isNotEmpty()) return out
                        .distinctBy { it.code }
                        .sortedByDescending { it.providers }
                }
                Thread.sleep(500)
            }
            return emptyList()
        } finally {
            try { vc.stop() } catch (_: Throwable) {}
            try { dev.closeViewController(vc) } catch (_: Throwable) {}
        }
    }

    private fun findCountryLocation(
        dev: DeviceLocal, cc: String,
    ): ConnectLocation? {
        val vc = dev.openLocationsViewController() ?: return null
        try {
            vc.start()
            val deadline = System.currentTimeMillis() + 25_000L
            while (System.currentTimeMillis() < deadline) {
                val list = try {
                    vc.snapshot?.locations?.countries
                } catch (_: Throwable) { null }
                if (list != null && list.len() > 0) {
                    var any = false
                    for (i in 0 until list.len()) {
                        val loc = list.get(i) ?: continue
                        any = true
                        if (loc.countryCode?.trim()?.uppercase() == cc)
                            return loc
                    }
                    if (any) return null // feed loaded, country absent
                }
                Thread.sleep(500)
            }
            return null
        } finally {
            try { vc.stop() } catch (_: Throwable) {}
            try { dev.closeViewController(vc) } catch (_: Throwable) {}
        }
    }

    /** Live country list for the panel; also cached for offline UI. */
    suspend fun fetchCountries(ctx: Context): Result<List<Country>> =
        try {
            val dev = ensureDevice(ctx)
            val list = withContext(Dispatchers.IO) { readCountries(dev) }
            if (list.isEmpty()) Result.failure(IllegalStateException(
                "لیست کشورهای URnetwork نیامد؛ اینترنت را چک کن."))
            else {
                Prefs.setStr("urnetwork_countries_cache",
                    list.joinToString(";") {
                        "${it.code}|${it.name.replace(";", " ")
                            .replace("|", " ")}|${it.providers}"
                    })
                Prefs.setLong("urnetwork_countries_at",
                    System.currentTimeMillis())
                Result.success(list)
            }
        } catch (t: Throwable) {
            Result.failure(IllegalStateException(
                t.message ?: "لیست کشورها نیامد"))
        }

    fun cachedCountries(): List<Country> =
        Prefs.str("urnetwork_countries_cache", "").split(";")
            .mapNotNull { row ->
                val p = row.split("|")
                if (p.size == 3 && p[0].length == 2)
                    Country(p[0], p[1], p[2].toIntOrNull() ?: 0)
                else null
            }

    /** Daily free allowance / usage from the account balance. */
    suspend fun fetchUsage(): Result<Usage> = try {
        val byJwt = SecretStore.get(KEY_BY_JWT)
        if (byJwt.isBlank()) throw IllegalStateException(
            "اول حساب فوری URnetwork را بساز.")
        val api = ensureSpace().api
            ?: throw IllegalStateException("URnetwork API آماده نشد")
        try { api.byJwt = byJwt } catch (_: Throwable) {}
        val usage = withTimeoutOrNull(30_000L) {
            suspendCancellableCoroutine<Usage?> { cont ->
                val done = AtomicBoolean(false)
                api.subscriptionBalance(
                    com.bringyour.sdk.SubscriptionBalanceCallback {
                            result, err ->
                        if (!done.compareAndSet(false, true))
                            return@SubscriptionBalanceCallback
                        cont.resume(if (err == null && result != null)
                            Usage(
                                startBytes = result.startBalanceByteCount,
                                remainingBytes = result.balanceByteCount,
                                usedBytes = (result.startBalanceByteCount -
                                    result.balanceByteCount)
                                    .coerceAtLeast(0),
                                openBytes = result.openTransferByteCount,
                            ) else null)
                    })
            }
        } ?: throw IllegalStateException(
            "حجم URnetwork جواب نداد؛ اینترنت را چک کن.")
        Prefs.setLong("urnetwork_usage_start", usage.startBytes)
        Prefs.setLong("urnetwork_usage_remaining", usage.remainingBytes)
        Prefs.setLong("urnetwork_usage_at", System.currentTimeMillis())
        Result.success(usage)
    } catch (t: Throwable) {
        Result.failure(IllegalStateException(
            t.message ?: "حجم URnetwork نیامد"))
    }

    /**
     * Point the device at [countryCc] (blank = best available) and
     * wait until the provider window is really satisfied. Proof is
     * the SDK window itself: minSatisfied with providers Added, no
     * insufficient-balance contract, and (for a chosen country) the
     * connect location's own country code. Own-app traffic bypasses
     * the TUN, so a direct IP check from this process would lie and
     * is never used as proof.
     */
    suspend fun startAndProve(
        ctx: Context, countryCc: String, timeoutMs: Long,
        cancelled: () -> Boolean,
    ): TunnelInfo {
        val dev = ensureDevice(ctx)
        val cc = countryCc.trim().uppercase()
        val location: ConnectLocation = if (cc.isBlank()) {
            ConnectLocation().apply {
                connectLocationId = ConnectLocationId().apply {
                    bestAvailable = true
                }
            }
        } else {
            withContext(Dispatchers.IO) { findCountryLocation(dev, cc) }
                ?: throw IllegalStateException(
                    "الان ارائه‌دهندهٔ آنلاین در کشور $cc نیست؛ " +
                        "کشور نزدیک دیگری یا «خودکار» را بزن.")
        }
        withContext(Dispatchers.IO) {
            dev.providePaused = true
            dev.provideMode = Sdk.ProvideModeNone
            dev.routeLocal = false
            dev.connectLocation = location
            dev.offline = false
        }
        LogStore.net("URnetwork: مقصد " +
            if (cc.isBlank()) "خودکار (بهترین موجود)" else "کشور $cc" +
            " · در انتظار ارائه‌دهنده…")
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastLogAt = 0L
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw IllegalStateException("اتصال لغو شد")
            val contract = try { dev.contractStatus } catch (_: Throwable) { null }
            if (contract?.insufficientBalance == true)
                throw IllegalStateException(
                    "حجم رایگان امروز URnetwork تمام شده است؛ " +
                        "فردا تازه می‌شود یا در پنل حجم را ببین.")
            val ws = try { dev.windowStatus } catch (_: Throwable) { null }
            val added = ws?.providerStateAdded ?: 0L
            if (ws != null && ws.minSatisfied && added > 0) {
                val locCc = try {
                    dev.connectLocation?.countryCode?.trim()?.uppercase()
                        .orEmpty()
                } catch (_: Throwable) { "" }
                if (cc.isNotBlank() && locCc.isNotBlank() && locCc != cc)
                    throw IllegalStateException(
                        "خروجی URnetwork کشور $locCc شد، نه $cc؛ " +
                            "«متصل» گفته نمی‌شود.")
                lastCountry = locCc.ifBlank { cc }
                lastProviderCount = added
                LogStore.net("URnetwork: پنجرهٔ اتصال ثابت شد · " +
                    "$added ارائه‌دهنده · کشور " +
                    lastCountry.ifBlank { "نامشخص" })
                return tunnelInfo(dev)
            }
            val now = System.currentTimeMillis()
            if (now - lastLogAt > 10_000L) {
                lastLogAt = now
                LogStore.net("URnetwork: هنوز ارائه‌دهنده کامل نشده " +
                    "(اضافه‌شده: $added" +
                    (ws?.stallReason?.takeIf { it.isNotBlank() }
                        ?.let { " · علت: $it" } ?: "") + ")")
            }
            delay(700)
        }
        throw IllegalStateException(
            "URnetwork در این زمان ارائه‌دهنده پیدا نکرد؛ کشور " +
                "دیگری یا «خودکار» را امتحان کن.")
    }

    private fun stringList(list: com.bringyour.sdk.StringList?): List<String> {
        if (list == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until list.len()) {
            list.get(i)?.trim()?.takeIf { it.isNotEmpty() }?.let { out += it }
        }
        return out
    }

    private fun tunnelInfo(dev: DeviceLocal): TunnelInfo {
        val ipv4 = try { dev.tunnelLocalAddress()?.trim().orEmpty() }
            catch (_: Throwable) { "" }
        val ipv6 = try { dev.tunnelLocalAddressIpv6()?.trim().orEmpty() }
            catch (_: Throwable) { "" }
        val dns4 = try { stringList(dev.tunnelDnsAddressesIpv4()) }
            catch (_: Throwable) { emptyList() }
        val dns6 = try { stringList(dev.tunnelDnsAddressesIpv6()) }
            catch (_: Throwable) { emptyList() }
        return TunnelInfo(
            ipv4 = ipv4.ifBlank { "192.0.2.1" },
            ipv6 = ipv6,
            dns4 = dns4.ifEmpty { listOf("65.49.70.65") },
            dns6 = dns6,
            mtu = try { Sdk.getDefaultTunnelMtu() }
                catch (_: Throwable) { 1280 },
            ipv6Prefix = try {
                Sdk.getTunnelLocalPrefixLengthIpv6().toInt()
            } catch (_: Throwable) { 64 },
            country = lastCountry,
            providers = lastProviderCount,
        )
    }

    /**
     * Hand the TUN fd to the SDK pump. Takes ownership of the
     * detached fd; the caller must not touch it again.
     */
    fun attachTun(pfd: ParcelFileDescriptor) {
        val dev = synchronized(lock) { device }
            ?: throw IllegalStateException("دستگاه URnetwork آماده نیست")
        val loop = Sdk.newIoLoop(dev, pfd.detachFd()) {
            LogStore.net("URnetwork: پمپ تونل پایان یافت")
        } ?: throw IllegalStateException("پمپ تونل URnetwork شروع نشد")
        synchronized(lock) { ioLoop = loop }
    }

    /** Stop pump + device. Safe to call repeatedly / when idle. */
    fun stop() {
        val loop: IoLoop?
        val dev: DeviceLocal?
        val js: Sub?
        val ls: Sub?
        synchronized(lock) {
            loop = ioLoop; ioLoop = null
            dev = device; device = null
            js = jwtSub; jwtSub = null
            ls = logoutSub; logoutSub = null
        }
        try { js?.close() } catch (_: Throwable) {}
        try { ls?.close() } catch (_: Throwable) {}
        // Close the IoLoop (not the fd): Go closes the fd on exit.
        try { loop?.close() } catch (_: Throwable) {}
        try {
            dev?.offline = true
            dev?.provideMode = Sdk.ProvideModeNone
        } catch (_: Throwable) {}
        try { dev?.close() } catch (_: Throwable) {}
        lastProviderCount = 0
    }
}
