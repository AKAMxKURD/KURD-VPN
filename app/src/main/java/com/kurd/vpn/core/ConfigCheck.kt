package com.kurd.vpn.core

import org.json.JSONObject
import java.util.Base64

/**
 * Own-code config validation + fake-DNS rejection (2027-01-02,
 * ideas from Nexus/1FTunnel reviews; no code copied, no names
 * in app). Validation runs BEFORE an engine starts so a broken
 * config fails at once with one clear Persian reason instead of
 * a long timeout. It never rejects a config merely for being
 * unusual: only structural breakage (unparseable, no host, bad
 * port, bad UUID/key) is a hard reject.
 */
object DnsGuard {
    /** True when [ip] cannot be a real public answer for a
     *  public hostname: loopback, RFC1918, link-local, CGNAT,
     *  benchmarking/FakeIP range, multicast, unspecified and
     *  the 10.10.x.x filtered-DNS answers seen on MCI. Explicit
     *  user-entered LAN servers are never passed through here. */
    fun isFakeAnswer(ip: String): Boolean {
        val p = ip.trim().split(".").map { it.toIntOrNull() ?: return true }
        if (p.size != 4 || p.any { it !in 0..255 }) return true
        val (a, b) = p[0] to p[1]
        return a == 0 || a == 10 || a == 127 ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 100 && b in 64..127) ||
            (a == 198 && b in 18..19) ||
            a >= 224
    }
}

object ConfigValidator {
    /** Null = structurally OK. Otherwise one clear reason. */
    fun validate(text: String): String? {
        val t = text.trim()
        if (t.isBlank()) return "کانفیگ خالی است؛ چیزی وارد نشده."
        // WireGuard / AmneziaWG .conf
        if (t.contains("[Interface]")) {
            val priv = Regex("(?im)^\\s*PrivateKey\\s*=\\s*(\\S+)")
                .find(t)?.groupValues?.get(1)
                ?: return "کانفیگ وایرگارد کلید خصوصی (PrivateKey) ندارد."
            val raw = try {
                Base64.getDecoder().decode(priv)
            } catch (_: Throwable) { null }
            if (raw == null || raw.size != 32)
                return "کلید خصوصی وایرگارد درست نیست؛ باید ۳۲ بایت Base64 باشد."
            if (!t.contains("[Peer]"))
                return "کانفیگ وایرگارد بخش [Peer] ندارد."
            if (!Regex("(?im)^\\s*Endpoint\\s*=\\s*\\S+:\\d+")
                    .containsMatchIn(t))
                return "کانفیگ وایرگارد Endpoint با پورت ندارد."
            return null
        }
        // OpenVPN profile
        if (SingBox.isOpenVpnProfile(t)) {
            if (!Regex("(?im)^\\s*remote\\s+\\S+").containsMatchIn(t))
                return "پروفایل OpenVPN خط remote ندارد."
            return null
        }
        // Raw JSON (sing-box / Xray)
        if (t.startsWith("{")) {
            try { JSONObject(t) } catch (_: Throwable) {
                return "JSON کانفیگ خراب است و خوانده نمی‌شود."
            }
            if (SingBox.parseAny(t) == null && Xray.parseAny(t) == null)
                return "JSON خوانده شد ولی خروجی قابل اجرایی ندارد."
            return null
        }
        val sp = SingBox.parseAny(t)
        val xp = if (sp == null) Xray.parseAny(t) else null
        val host = sp?.address ?: xp?.address ?: ""
        val port = sp?.port ?: xp?.port ?: 0
        if (sp == null && xp == null)
            return "قالب کانفیگ شناخته نشد؛ لینک کامل را با پیشوند درست (مثل vless://) وارد کن."
        if (host.isBlank())
            return "آدرس سرور در کانفیگ خالی است."
        if (port !in 1..65535)
            return "پورت کانفیگ درست نیست ($port)؛ باید بین ۱ تا ۶۵۵۳۵ باشد."
        val proto = (sp?.protocol ?: xp?.protocol ?: "").lowercase()
        if (proto in listOf("vless", "vmess")) {
            val uuid = Regex(
                "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-" +
                    "[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
            val decoded = if (t.startsWith("vmess://")) try {
                String(Xray.b64Decode(
                    t.removePrefix("vmess://").substringBefore("#")
                        .substringBefore("?")), Charsets.UTF_8)
            } catch (_: Throwable) { "" } else t
            if (!uuid.containsMatchIn(decoded))
                return "شناسهٔ کاربر (UUID) در کانفیگ ${proto.uppercase()} درست نیست."
        }
        if (proto == "ssh") {
            val user = t.substringAfter("://").substringBefore("@", "")
            if (user.isBlank())
                return "کانفیگ SSH نام کاربری ندارد؛ شکل درست: ssh://user:pass@host:22"
        }
        return null
    }
}
