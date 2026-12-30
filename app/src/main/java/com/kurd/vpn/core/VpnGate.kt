package com.kurd.vpn.core

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

/**
 * VPN Gate (v6.13.40, akma's order from ZavroNC review): free
 * volunteer OpenVPN servers, official list from vpngate.net.
 * No account, no card. Servers are run by volunteers: the exit
 * country is the real server's country, proven after connect by
 * the shared traffic/exit check; never fake. Do not use for
 * sensitive work - the volunteer sees the traffic metadata.
 *
 * The official HTTPS endpoint answers empty from some networks
 * (verified 2026-12-30); the same list over plain HTTP works, so
 * it is fetched with a raw socket (Android cleartext policy only
 * governs HttpURLConnection). The list is public data; each
 * server config still carries its own CA certificate.
 */
object VpnGateEngine {
    data class Server(
        val host: String, val ip: String, val score: Long,
        val pingMs: Long, val countryLong: String,
        val countryShort: String, val config: String,
    )

    private fun fetchList(): List<Server> {
        Socket().use { sock ->
            sock.connect(InetSocketAddress("www.vpngate.net", 80), 15_000)
            sock.soTimeout = 30_000
            sock.getOutputStream().write(
                ("GET /api/iphone/ HTTP/1.0\r\n" +
                    "Host: www.vpngate.net\r\n" +
                    "User-Agent: KURD-VPN\r\n\r\n")
                    .toByteArray(Charsets.US_ASCII))
            val reader = BufferedReader(
                InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
            val out = mutableListOf<Server>()
            var inBody = false
            reader.forEachLine { line ->
                if (!inBody) {
                    if (line.isBlank()) inBody = true
                    return@forEachLine
                }
                if (line.startsWith("*") || line.startsWith("#") ||
                    line.isBlank()) return@forEachLine
                val f = line.split(",")
                if (f.size < 15) return@forEachLine
                val cfg = try {
                    String(Base64.decode(f[14].trim(), Base64.DEFAULT),
                        Charsets.UTF_8)
                } catch (_: Throwable) { "" }
                if (!cfg.contains("<ca>")) return@forEachLine
                out += Server(
                    host = f[0], ip = f[1],
                    score = f[2].toLongOrNull() ?: 0,
                    pingMs = f[3].toLongOrNull() ?: -1,
                    countryLong = f[5], countryShort = f[6],
                    config = cfg)
            }
            return out
        }
    }

    /**
     * Fetch the official list, then try the best-scored servers
     * (chosen country first when set) through the real OpenVPN
     * endpoint in sing-box. Caller proves traffic + exit country.
     */
    suspend fun start(
        ctx: Context, port: Int, country: String,
        cancelled: () -> Boolean, dnsOverride: String,
        deadlineMs: Long,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val servers = try {
            fetchList()
        } catch (t: Throwable) {
            return@withContext Result.failure(IllegalStateException(
                "لیست سرورهای VPN Gate گرفته نشد (${t.message})؛ " +
                    "اینترنت را چک کن و دوباره بزن."))
        }
        if (servers.isEmpty()) {
            return@withContext Result.failure(IllegalStateException(
                "لیست سرورهای VPN Gate خالی برگشت؛ دوباره بزن."))
        }
        val want = country.trim().uppercase()
        val pool = servers
            .filter { want.isBlank() || it.countryShort == want }
            .sortedByDescending { it.score }
        if (pool.isEmpty()) {
            val have = servers.map { it.countryShort }.distinct()
                .joinToString("، ")
            return@withContext Result.failure(IllegalStateException(
                "سرور VPN Gate برای کشور انتخابی نیست؛ " +
                    "کشورهای موجود الان: $have"))
        }
        LogStore.net("VPN Gate: ${servers.size} سرور در لیست رسمی؛ " +
            "بهترین‌ها امتحان می‌شوند" +
            if (want.isNotBlank()) " (کشور $want)" else "")
        var lastError = ""
        for (server in pool.take(5)) {
            if (cancelled()) return@withContext Result.failure(
                IllegalStateException("اتصال لغو شد"))
            LogStore.net("VPN Gate: سرور ${server.countryLong} " +
                "(${server.countryShort}) ${server.ip} " +
                "پینگ لیست ${server.pingMs}ms امتحان می‌شود…")
            val parsed = SingBox.parseAny(server.config)
                ?.takeIf { it.protocol == "openvpn" }
            if (parsed == null) {
                lastError = "کانفیگ سرور ${server.ip} خوانده نشد"
                continue
            }
            val r = SingBox.start(ctx, parsed, port, cancelled,
                dnsOverride = dnsOverride, deadlineMs = deadlineMs)
            if (r.isSuccess) {
                LogStore.net("VPN Gate: سرور ${server.countryLong} " +
                    "وصل شد؛ کشور خروجی واقعی اثبات می‌شود")
                return@withContext r
            }
            lastError = r.exceptionOrNull()?.message ?: ""
            LogStore.error("NET",
                "VPN Gate: سرور ${server.ip} نشد؛ سرور بعدی…")
            SingBox.stop()
        }
        Result.failure(IllegalStateException(
            "VPN Gate وصل نشد؛ 5 سرور بهترین لیست امتحان شدند. " +
                lastError.take(160)))
    }
}
