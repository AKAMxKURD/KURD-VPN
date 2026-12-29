package com.kurd.vpn.core

/**
 * v6.13.13 (akma): «چرا وصل نمی‌شم؟» diagnosis like reading his
 * log by hand — real rules over the protocol's own log patterns,
 * each with علت (cause) + راه حل (fix) in plain Persian, specific
 * to what the log actually shows. No generic filler: a rule only
 * fires when its pattern is in the log.
 */
object Diagnose {
    data class Finding(val cause: String, val fix: String)

    fun fromLog(log: String, methodFa: String): List<Finding> {
        val out = mutableListOf<Finding>()
        fun has(vararg needles: String): Boolean =
            needles.any { log.contains(it, ignoreCase = true) }

        // Filtered/fake DNS answer (his MCI Opera log: 10.10.34.35).
        if (Regex("""\b10\.10\.\d+\.\d+\b""").containsMatchIn(log) ||
            has("DNS فیلتر", "آدرس واقعی", "نام سرور ورود جواب نداد"))
            out += Finding(
                "فیلترینگ اسم سرور $methodFa را با یک آدرس جعلی " +
                    "(10.10.x.x) جواب داده؛ یعنی اسمش روی اینترنت تو " +
                    "بسته است و مستقیم به سرورش نمی‌رسی.",
                "برنامه خودش اول آدرس واقعی را از DoH می‌گیرد و اگر " +
                    "مستقیم نشد، از داخل تونل وارپ وارد می‌شود. اگر باز " +
                    "نشد، یک بار با وای‌فای یا اینترنت دیگر امتحان کن " +
                    "یا پروتکل دیگری بزن.")
        // Opera 801: guest made but no free proxies for this exit
        // (his 2026-12-29 log through WARP IR exit).
        if (has("No Available Proxies", "801"))
            out += Finding(
                "اپرا حساب مهمان را ساخت ولی برای خروجی فعلی " +
                    "سرور رایگان نداد؛ خروجی ایران را قبول نمی‌کند.",
                "برنامه خودش ورود اپرا را از داخل تونل خارجی " +
                    "(سایفون/گف/لنترن) می‌برد. اگر باز نشد، کمی " +
                    "بعد دوباره بزن.")
        // Snowflake DataChannel.
        if (has("DataChannel", "snowflake") &&
            has("timeout", "timed out", "8%", "stuck", "قطع"))
            out += Finding(
                "مسیر Snowflake روی اینترنت تو بسته است؛ واسطه جواب " +
                    "می‌دهد ولی کانال داده باز نمی‌شود و روی 8% می‌ماند.",
                "این از گوشی تو نیست. تور تنها یا تور + ماسک را بزن؛ " +
                    "Snowflake را بعداً روی اینترنت دیگر امتحان کن.")
        // MASQUE gateway scan slow.
        if (has("masque", "ماسک") &&
            has("scan", "اسکن", "gateway", "گیت‌وی") &&
            has("timeout", "slow", "طول", "نشد", "failed"))
            out += Finding(
                "پیدا کردن سرور ماسک روی اینترنت تو طول کشیده یا " +
                    "سرورهای پیدا شده جواب نداده‌اند؛ فیلترینگ اسم " +
                    "سرور ماسک را یاد گرفته است.",
                "یک بار دیگر بزن تا اسم تمیز بعدی امتحان شود؛ از " +
                    "تنظیمات ماسک «پیدا کردن اسم تمیز» را هم بزن. " +
                    "وصل شدن اول بعد از آپدیت معمولاً طول می‌کشد.")
        // TLS reset / handshake.
        if (has("first record does not look like a TLS handshake",
                "connection reset", "reset by peer", "handshake failure",
                "TLS handshake", "ssl handshake", "eof", "broken pipe"))
            out += Finding(
                "فیلترینگ وسط دست‌دادن امن (TLS) اتصال را قطع کرده؛ " +
                    "سرور دیده شده ولی راهش بسته شده است.",
                "دوباره بزن؛ برنامه راه و اسم دیگری امتحان می‌کند. " +
                    "اگر همیشه همین است، روش زنجیره‌ای بزن: سایفون + " +
                    "ماسک، تور + ماسک یا KURD BRIDGE.")
        // Auth / key.
        if (has("authentication failed", "auth failed", "401", "403",
                "unauthorized", "invalid key", "کلید", "رمز") &&
            has("failed", "نشد", "خطا", "error", "قبول"))
            out += Finding(
                "سرور کلید یا ورود را قبول نکرده؛ کلید قدیمی/تمام‌شده " +
                    "است یا حساب مهمان از کار افتاده.",
                "از صفحهٔ خود پروتکل کلید/حساب تازه بساز یا کانفیگ " +
                    "تازه بگیر و دوباره وصل شو. کلید را به کسی نده.")
        // Country mismatch.
        if (has("کشور", "country") &&
            has("نیست", "mismatch", "قبول نمی‌شود", "نامشخص"))
            out += Finding(
                "اتصال برقرار شده ولی کشور خروجی آن کشوری نیست که " +
                    "انتخاب کرده‌ای، برای همین برنامه قبولش نکرده " +
                    "تا کشور جعلی نشان ندهد.",
                "دوباره بزن تا سرور دیگری پیدا شود، یا کشور را " +
                    "«خودکار» کن. برای کشور دقیق: تور با انتخاب کشور " +
                    "یا گف.")
        // Server no-answer (all servers dead).
        if (has("هیچ‌کدام از", "جواب ندادند", "no answer",
                "servers did not", "همهٔ سرور"))
            out += Finding(
                "سرورهای رایگان این پروتکل روی اینترنت تو جواب " +
                    "نداده‌اند؛ یا فیلتر شده‌اند یا الان شلوغ/خراب‌اند.",
                "برنامه همهٔ مکان‌های رایگان را امتحان می‌کند و بعد " +
                    "از داخل تونل وارپ می‌رود. اگر باز نشد، کمی بعد " +
                    "دوباره بزن یا پروتکل دیگری انتخاب کن.")
        // Timeout generic (only if nothing more specific matched).
        if (out.isEmpty() && has("timeout", "timed out",
                "در سقف زمانی", "وصل نشد", "failed to connect",
                "connect timed out", "unreachable"))
            out += Finding(
                "سرور $methodFa در زمان خودش جواب نداده؛ روی این " +
                    "اینترنت مسیرش بسته یا خیلی کند است.",
                "یک بار دیگر بزن و صبر کن؛ تست حالا سقف زمانی " +
                    "ندارد. اگر نشد، اتصال خودکار را بزن تا بهترین " +
                    "روش اینترنتت را پیدا کند.")
        // Port busy.
        if (has("پورت", "address already in use", "bind"))
            out += Finding(
                "پورت داخلی برنامه گرفته شده بود؛ معمولاً از اتصال " +
                    "قبلی یا برنامهٔ دیگری است.",
                "یک بار برنامه را ببند و باز کن و دوباره وصل شو؛ " +
                    "VPN دیگر روی گوشی را هم قطع کن.")
        return out
    }

    /** Plain lines for the protocol's own log / health screen. */
    fun lines(log: String, methodFa: String): List<String> {
        val findings = fromLog(log, methodFa)
        if (findings.isEmpty()) return listOf(
            "مشکل دقیق از لاگ معلوم نیست؛ آخرین خط‌های لاگ را " +
                "بفرست تا دقیق بگویم.")
        return findings.flatMapIndexed { i, f -> listOf(
            "${i + 1}. مشکل: ${f.cause}",
            "   راه حل: ${f.fix}", "") }
    }
}
