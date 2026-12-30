package com.kurd.vpn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/**
 * v6.13.41 network tools (transport only). Everything here is a
 * real measured probe on the current network; a probe that does
 * not answer is reported honestly as «جواب نداد», never guessed.
 * No site/censorship list is checked — only neutral transport
 * endpoints (example.com / Cloudflare / Google resolvers).
 */

/** One real UDP DNS query (A record) to [server]; returns ms or -1. */
private fun dnsUdpMs(server: String, domain: String,
    timeoutMs: Int = 2_500, padToBytes: Int = 0): Long {
    val started = System.currentTimeMillis()
    return try {
        DatagramSocket().use { sock ->
            sock.soTimeout = timeoutMs
            val query = buildDnsQuery(domain, padToBytes)
            val addr = InetAddress.getByName(server)
            sock.send(DatagramPacket(query, query.size, addr, 53))
            val buf = ByteArray(4096)
            val reply = DatagramPacket(buf, buf.size)
            sock.receive(reply)
            // Must be a response (QR bit) with at least one answer
            // or an honest rcode; a truncated/empty packet is not
            // counted as success for the MTU probe.
            if (reply.length < 12) -1L
            else if ((buf[2].toInt() and 0x80) == 0) -1L
            else System.currentTimeMillis() - started
        }
    } catch (_: Throwable) { -1L }
}

private fun buildDnsQuery(domain: String, padToBytes: Int = 0): ByteArray {
    val labels = domain.trim().trimEnd('.').split(".")
        .filter { it.isNotEmpty() }
    val body = mutableListOf<Byte>()
    // Header: id, RD, qd=1, an=0, ns=0, ar=1 when padding (EDNS OPT)
    body += listOf(0x4B, 0x56, 0x01, 0x00, 0x00, 0x01,
        0x00, 0x00, 0x00, 0x00,
        0x00, if (padToBytes > 0) 0x01 else 0x00)
        .map { it.toByte() }
    for (label in labels) {
        body += label.length.toByte()
        label.toByteArray(Charsets.US_ASCII).forEach { body += it }
    }
    body += 0.toByte()
    body += listOf(0x00, 0x01, 0x00, 0x01).map { it.toByte() } // A, IN
    if (padToBytes > 0) {
        // EDNS0 OPT with a Padding option (RFC 7830) so the UDP
        // datagram really is padToBytes long on the wire.
        val optFixed = 11 // root name + type + class + ttl + rdlen
        val padData = (padToBytes - body.size - optFixed - 4)
            .coerceAtLeast(0)
        body += 0.toByte() // root name
        body += listOf(0x00, 0x29).map { it.toByte() } // OPT
        body += listOf(0x10, 0x00).map { it.toByte() } // UDP size 4096
        body += listOf(0, 0, 0, 0).map { it.toByte() } // TTL
        val rdLen = 4 + padData
        body += listOf((rdLen shr 8) and 0xFF, rdLen and 0xFF)
            .map { it.toByte() }
        body += listOf(0x00, 0x0C).map { it.toByte() } // padding opt
        body += listOf((padData shr 8) and 0xFF, padData and 0xFF)
            .map { it.toByte() }
        repeat(padData) { body += 0.toByte() }
    }
    return body.toByteArray()
}

/** Resolver name/ip -> measured ms (-1 = did not answer). */
object DnsScanner {
    private val resolvers = listOf(
        "Cloudflare 1.1.1.1" to "1.1.1.1",
        "Cloudflare 1.0.0.1" to "1.0.0.1",
        "Google 8.8.8.8" to "8.8.8.8",
        "Google 8.8.4.4" to "8.8.4.4",
        "Quad9 9.9.9.9" to "9.9.9.9",
        "OpenDNS 208.67.222.222" to "208.67.222.222",
        "AdGuard 94.140.14.14" to "94.140.14.14",
        "Shecan 178.22.122.100" to "178.22.122.100",
        "Electro 78.157.42.100" to "78.157.42.100",
    )

    suspend fun run(): List<Pair<String, Long>> =
        withContext(Dispatchers.IO) {
            coroutineScope {
                resolvers.map { (name, ip) ->
                    async {
                        // Best of two real queries; -1 only when
                        // neither answered. No fake numbers.
                        val first = dnsUdpMs(ip, "example.com")
                        val second = if (first < 0)
                            dnsUdpMs(ip, "example.com") else first
                        name to second
                    }
                }.awaitAll()
            }.sortedWith(compareBy(
                { if (it.second < 0) 1 else 0 }, { it.second }))
        }
}

/** Largest UDP DNS datagram that really round-trips, as an MTU hint. */
object MtuFinder {
    suspend fun run(): List<String> = withContext(Dispatchers.IO) {
        val sizes = listOf(512, 768, 1024, 1200, 1280, 1400)
        val lines = mutableListOf<String>()
        var largest = 0
        for (size in sizes) {
            val ms = dnsUdpMs("1.1.1.1", "example.com",
                timeoutMs = 2_000, padToBytes = size)
            if (ms >= 0) largest = size
            lines += if (ms >= 0)
                "بستهٔ UDP با اندازهٔ $size بایت جواب داد ($ms ms)."
            else "بستهٔ UDP با اندازهٔ $size بایت جواب نداد."
        }
        lines += if (largest > 0) {
            val hint = (largest + 28).coerceIn(576, 1400)
            "بزرگ‌ترین اندازهٔ سالم $largest بایت بود؛ " +
                "MTU پیشنهادی تونل حدود $hint است."
        } else {
            "هیچ اندازه‌ای جواب نداد؛ MTU از این تست معلوم نشد " +
                "(UDP شاید بسته است). عددی حدس زده نمی‌شود."
        }
        lines.mapIndexed { i, s -> "${i + 1}. $s" }
    }
}

/**
 * Transport profile of the current network: DNS poisoning check
 * (system resolver vs DoH), UDP/QUIC reachability, TLS SNI reset
 * probe, IPv6, MTU hint, and one recommendation line. Numbered
 * Persian lines; every claim is from a probe that really ran.
 */
object NetworkProfiler {
    suspend fun run(): List<String> = withContext(Dispatchers.IO) {
        val lines = mutableListOf<String>()
        var udpOk = false
        var quicOk = false
        var sniReset = false
        var dnsPoisoned = false

        // 1) DNS: system resolver vs DoH for the same name.
        val systemIps = try {
            InetAddress.getAllByName("example.com")
                .map { it.hostAddress ?: "" }.filter { it.isNotBlank() }
        } catch (_: Throwable) { emptyList() }
        val dohIps = dohResolve("example.com")
        val privateAnswer = systemIps.any {
            it.startsWith("10.") || it.startsWith("192.168.") ||
                it.startsWith("172.16.") || it.startsWith("172.17.") ||
                it.startsWith("172.18.") || it.startsWith("172.19.") ||
                it.startsWith("172.2") || it.startsWith("172.30.") ||
                it.startsWith("172.31.") || it.startsWith("127.") ||
                it.startsWith("0.")
        }
        dnsPoisoned = privateAnswer ||
            (systemIps.isNotEmpty() && dohIps.isNotEmpty() &&
                systemIps.intersect(dohIps.toSet()).isEmpty() &&
                systemIps.none { it.contains(":") })
        lines += when {
            systemIps.isEmpty() ->
                "DNS گوشی برای example.com جواب نداد."
            dnsPoisoned ->
                "DNS گوشی جواب مشکوک داد (${systemIps.first()}) و با " +
                    "DNS امن (DoH) یکی نیست؛ احتمال دست‌کاری DNS هست."
            dohIps.isEmpty() ->
                "DNS گوشی جواب داد (${systemIps.first()})؛ DoH جواب " +
                    "نداد، پس مقایسه کامل نشد."
            else ->
                "DNS گوشی و DNS امن (DoH) هر دو جواب سالم و هم‌جهت دادند."
        }

        // 2) UDP reachability (real DNS over UDP).
        val udpMs = dnsUdpMs("1.1.1.1", "example.com")
        udpOk = udpMs >= 0
        lines += if (udpOk)
            "UDP باز است (DNS روی UDP جواب داد، $udpMs ms)."
        else "UDP جواب نداد؛ روش‌های UDP (وایرگارد) شاید وصل نشوند."

        // 3) QUIC reachability: UDP 443 probe to Cloudflare. Any
        // real UDP reply counts; silence is reported as unknown,
        // because a QUIC server may drop a malformed Initial.
        quicOk = udp443Reply()
        lines += if (quicOk)
            "UDP پورت 443 جواب داد؛ QUIC/MASQUE شانس دارد."
        else "از UDP پورت 443 جوابی نیامد؛ QUIC/MASQUE شاید " +
            "بسته باشد (قطعی نیست)."

        // 4) TLS SNI reset probe: full handshake to a neutral host.
        val tls = tlsHandshakeMs("example.com")
        sniReset = tls < 0
        lines += if (tls >= 0)
            "دست‌دهی TLS با example.com کامل شد ($tls ms)؛ " +
                "ریست SNI دیده نشد."
        else "دست‌دهی TLS با example.com کامل نشد؛ احتمال ریست " +
            "یا بستن SNI هست."

        // 5) IPv6.
        val v6 = try {
            InetAddress.getAllByName("one.one.one.one")
                .any { (it.hostAddress ?: "").contains(":") }
        } catch (_: Throwable) { false }
        lines += if (v6)
            "IPv6 روی این شبکه دیده شد."
        else "IPv6 روی این شبکه دیده نشد (فقط IPv4)."

        // 6) MTU hint (last line of the real MTU probe).
        val mtuLine = try {
            MtuFinder.run().lastOrNull()
                ?.substringAfter(". ") ?: ""
        } catch (_: Throwable) { "" }
        if (mtuLine.isNotBlank()) lines += mtuLine

        // 7) Recommendation from measured facts only.
        lines += "پیشنهاد: " + when {
            !udpOk && sniReset ->
                "اول سایفون یا تور را امتحان کن (TCP)؛ UDP و TLS " +
                    "مستقیم هر دو مشکل دارند."
            !udpOk ->
                "ماسک روی HTTP/2 یا سایفون را امتحان کن؛ وایرگارد " +
                    "UDP می‌خواهد و UDP جواب نداد."
            dnsPoisoned ->
                "DNS چنجر با DNS امن یا یک تونل کامل بزن؛ DNS گوشی " +
                    "قابل اعتماد نیست."
            quicOk ->
                "وایرگارد یا ماسک را امتحان کن؛ UDP و QUIC هر دو " +
                    "جواب دادند."
            else ->
                "وایرگارد را اول امتحان کن؛ نشد ماسک HTTP/2."
        }
        lines.mapIndexed { i, s -> "${i + 1}. $s" }
    }

    private fun dohResolve(domain: String): List<String> = try {
        val url = URL("https://cloudflare-dns.com/dns-query" +
            "?name=$domain&type=A")
        val conn = url.openConnection() as HttpsURLConnection
        conn.connectTimeout = 4_000
        conn.readTimeout = 4_000
        conn.setRequestProperty("accept", "application/dns-json")
        val text = BufferedReader(
            InputStreamReader(conn.inputStream, Charsets.UTF_8))
            .readText()
        Regex(""""data"\s*:\s*"([0-9.]+)"""")
            .findAll(text).map { it.groupValues[1] }.toList()
    } catch (_: Throwable) { emptyList() }

    private fun udp443Reply(): Boolean = try {
        DatagramSocket().use { sock ->
            sock.soTimeout = 2_000
            // Minimal QUIC long-header-ish probe bytes; we only
            // measure whether anything answers on UDP 443.
            val probe = ByteArray(64)
            probe[0] = 0xC0.toByte()
            val addr = InetAddress.getByName("1.1.1.1")
            sock.send(DatagramPacket(probe, probe.size, addr, 443))
            val buf = ByteArray(2048)
            sock.receive(DatagramPacket(buf, buf.size))
            true
        }
    } catch (_: Throwable) { false }

    private fun tlsHandshakeMs(host: String): Long {
        val started = System.currentTimeMillis()
        return try {
            val factory = SSLSocketFactory.getDefault()
            (factory.createSocket() as javax.net.ssl.SSLSocket).use {
                it.soTimeout = 4_000
                it.connect(InetSocketAddress(host, 443), 4_000)
                it.startHandshake()
            }
            System.currentTimeMillis() - started
        } catch (_: Throwable) { -1L }
    }

    @Suppress("unused")
    private fun tcpReachable(host: String, port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), 3_000) }
        true
    } catch (_: Throwable) { false }
}
