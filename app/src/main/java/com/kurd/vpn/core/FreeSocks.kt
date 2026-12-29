package com.kurd.vpn.core

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * v6.12.0 (akma): FreeSocks — free anti-censorship service by the
 * Unredacted non-profit. Free account needs no email/password/card;
 * the official site does a human check and issues a 32-digit
 * account number plus a key/subscription with VLESS+REALITY and
 * VLESS-WS configs (~50 GB/month, free exit in the USA, key about
 * 90 days). The human check is NOT automated or faked here: the
 * user does it on the official site, then pastes the account
 * number and key/subscription URL into the app. Account number,
 * key and subscription URL are stored encrypted (SecretStore)
 * and are never logged.
 */
object FreeSocks {
    const val SIGNUP_URL = "https://freesocks.org/"
    private const val ACCOUNT_KEY = "freesocks_account"
    private const val SUB_KEY = "freesocks_sub"
    private const val LINKS_KEY = "freesocks_links"

    fun accountNumber(): String = SecretStore.get(ACCOUNT_KEY)
    fun subscription(): String = SecretStore.get(SUB_KEY)
    fun hasAccount(): Boolean = accountNumber().isNotBlank()
    fun hasConfig(): Boolean =
        Prefs.str("config_freesocks", "").isNotBlank()

    /** Stable hashed device id for the one-device free key
     *  (x-hwid); random once, stored encrypted, never logged. */
    private fun hwid(): String {
        val saved = SecretStore.get("freesocks_hwid")
        if (saved.isNotBlank()) return saved
        val v = java.util.UUID.randomUUID().toString()
            .replace("-", "")
        SecretStore.put("freesocks_hwid", v)
        return v
    }

    /** Days of the 90-day idle window left; -1 unknown. An
     *  actively used key does not expire. */
    fun daysLeft(): Long {
        val at = Prefs.long("freesocks_saved_at", 0L)
        if (at <= 0L) return -1L
        val left = at + 90L * 24 * 3600_000L -
            System.currentTimeMillis()
        return if (left <= 0L) 0L else left / (24 * 3600_000L)
    }

    fun saveAccount(number: String): Boolean {
        val v = number.trim().replace(" ", "").replace("-", "")
        if (!v.matches(Regex("""\d{16,40}"""))) return false
        return SecretStore.put(ACCOUNT_KEY, v)
    }

    private fun linksFrom(text: String): List<String> {
        val body = if (text.contains("://")) text else try {
            String(Base64.decode(
                text.replace("\\s".toRegex(), ""), Base64.DEFAULT))
        } catch (_: Throwable) { text }
        return body.lineSequence().map { it.trim() }
            .filter {
                it.startsWith("vless://") || it.startsWith("vmess://") ||
                    it.startsWith("trojan://") || it.startsWith("ss://")
            }
            .distinct().take(50).toList()
    }

    /**
     * Accept a pasted subscription URL, a pasted key/config link, or
     * a whole pasted subscription body. Fetches the URL when given,
     * stores the configs encrypted, selects the first VLESS config
     * for Home connect. Returns config count or throws Persian.
     */
    suspend fun importKey(input: String): Int =
        withContext(Dispatchers.IO) {
            val raw = input.trim()
            if (raw.isBlank()) throw IllegalStateException(
                "کلید یا لینک اشتراک FreeSocks را بچسبان")
            val links = when {
                raw.startsWith("http://") ||
                    raw.startsWith("https://") -> {
                    val url = raw.lineSequence().first().trim()
                    // Xray-family UA gets the base64 vless list;
                    // x-hwid satisfies the one-device free key.
                    val body = Pool.fetchText(url, 25_000, mapOf(
                        "User-Agent" to "v2rayNG/1.10.0",
                        "x-hwid" to hwid(),
                        "x-device-os" to "Android",
                    ))
                        ?: throw IllegalStateException(
                            "لینک اشتراک FreeSocks گرفته نشد؛ " +
                                "اینترنت را چک کن و دوباره بزن")
                    if (!SecretStore.put(SUB_KEY, url))
                        throw IllegalStateException(
                            "ذخیرهٔ امن لینک اشتراک نشد؛ دوباره بزن")
                    linksFrom(body)
                }
                else -> linksFrom(raw)
            }
            val usable = links.filter { Xray.parseLink(it) != null }
            if (usable.isEmpty()) throw IllegalStateException(
                "توی این متن کانفیگ VLESS پیدا نشد؛ کلید یا لینک " +
                    "اشتراک را کامل از سایت رسمی کپی کن")
            if (!SecretStore.put(LINKS_KEY, usable.joinToString("\n")))
                throw IllegalStateException(
                    "ذخیرهٔ امن کانفیگ‌ها نشد؛ دوباره بزن")
            // Prefer VLESS+REALITY, then VLESS-WS, then any.
            val best = usable.firstOrNull {
                it.contains("security=reality", ignoreCase = true)
            } ?: usable.firstOrNull {
                it.contains("type=ws", ignoreCase = true)
            } ?: usable.first()
            Prefs.setStr("config_freesocks", best)
            Prefs.setLong("freesocks_saved_at",
                System.currentTimeMillis())
            Prefs.setInt("freesocks_count", usable.size)
            LogStore.net(
                "FreeSocks: ${usable.size} کانفیگ گرفته و ذخیره شد ✅")
            usable.size
        }

    /** Re-fetch configs from the saved subscription URL. */
    suspend fun refresh(): Int {
        val sub = subscription()
        if (sub.isBlank()) throw IllegalStateException(
            "لینک اشتراکی ذخیره نشده؛ اول کلید را وارد کن")
        return importKey(sub)
    }
}
