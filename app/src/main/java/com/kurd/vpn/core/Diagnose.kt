package com.kurd.vpn.core

/**
 * «چرا وصل نمی‌شم؟» diagnosis like reading his log by hand — real
 * rules over the protocol's own log patterns, each with علت (cause)
 * + راه حل (fix) in plain Persian, specific to what the log actually
 * shows. No generic filler: a rule only fires when its pattern is
 * in the log.
 *
 * [Finding.stage] is the exact failure stage for the failure card
 * (e.g. «ورود به حساب», «گرفتن لیست سرور»); it defaults to "" so
 * existing Finding(cause, fix) callers keep compiling. [stageCard]
 * returns the first (most specific) finding for that card.
 */
object Diagnose {
    data class Finding(
        val cause: String,
        val fix: String,
        val stage: String = "",
    )

    /** First finding = the exact failure-stage card data, or null
     *  when the log matches no rule. */
    fun stageCard(log: String, methodFa: String): Finding? =
        fromLog(log, methodFa).firstOrNull()

    fun fromLog(log: String, methodFa: String): List<Finding> {
        val out = mutableListOf<Finding>()
        fun has(vararg needles: String): Boolean =
            needles.any { log.contains(it, ignoreCase = true) }
        val isOpera = methodFa.contains("اپرا") ||
            has("sec-tunnel", "No Available Proxies")
        val isFirefox = methodFa.contains("فایرفاکس") ||
            has("Firefox", "موزیلا", "Mozilla")
        val isVpnGate = methodFa.contains("VPN Gate") ||
            has("VPN Gate", "vpngate")
        val isGeph = methodFa.contains("گف") ||
            has("Geph:", "geph5_client", "گف:")
        val isLantern = methodFa.contains("لنترن") ||
            has("Lantern", "lantern", "radiance")
        val isOpenVpn = methodFa.contains("OpenVPN") ||
            has("openvpn", "AUTH_FAILED", "VERIFY ERROR")
        val isAwg = methodFa.contains("AmneziaWG") ||
            has("AmneziaWG", "awg", "handshake did not complete")

        // Residential: single diagnosis, warning only
        // «آی‌پی‌ت لو می‌ره» (akma order), no generic line.
        if (methodFa.contains("Residential") &&
            has("حساب Residential وارد نشده"))
            out += Finding(
                "حساب وارد نشده است. آی‌پی‌ت لو می‌ره",
                "در تنظیمات همین کارت نام کاربری و رمز را بزن. آی‌پی‌ت لو می‌ره",
                stage = "حساب Residential")

        // ---------- Firefox / Mozilla ----------
        if (isFirefox && has("need_captcha", "captcha", "کپچا",
                "تأیید انسانی"))
            out += Finding(
                "موزیلا روی خروجی‌های امتحان‌شده کپچا خواسته؛ " +
                    "صفحهٔ بررسی موزیلا داخل برنامه باز می‌شود تا ردش کنی.",
                "صفحهٔ بررسی که باز شد ردش کن؛ اگر باز نشد کمی بعد دوباره بزن.",
                stage = "ورود به حساب موزیلا (کپچا)")
        if (isFirefox && has("need_email_link", "email_link",
                "لینک ایمیل"))
            out += Finding(
                "موزیلا لینک تأیید به ایمیل فرستاده و منتظر کلیک " +
                    "روی همان لینک است؛ کد داخل برنامه کافی نیست.",
                "ایمیلت را باز کن و روی لینک تأیید موزیلا بزن، " +
                    "بعد اینجا دوباره وصل شو.",
                stage = "ورود به حساب موزیلا (لینک ایمیل)")
        if (isFirefox && has("wrong_password", "no_account",
                "no_password", "ایمیل یا رمز موزیلا درست نیست"))
            out += Finding(
                "موزیلا ایمیل یا رمز را قبول نکرده؛ یا رمز عوض " +
                    "شده یا حساب با این ایمیل ساخته نشده است.",
                "در تنظیمات فایرفاکس ایمیل و رمز را دوباره چک " +
                    "کن؛ اول با مرورگر وارد حسابت شو تا مطمئن شوی.",
                stage = "ورود به حساب موزیلا (رمز)")
        if (isFirefox && has("accounts=0", "accounts = 0",
                "حسابی آماده نیست", "need_email_code", "need_totp",
                "کد تأیید می‌خواهد"))
            out += Finding(
                "هستهٔ فایرفاکس بالا آمده ولی هنوز حسابی واردش " +
                    "نشده (accounts=0)؛ معمولاً کد تأیید ایمیل یا " +
                    "برنامهٔ تأیید لازم است.",
                "کد تازه را در تنظیمات فایرفاکس وارد کن و " +
                    "دوباره وصل شو؛ کدهای قبلی یک‌بارمصرف‌اند.",
                stage = "ورود به حساب موزیلا (کد تأیید)")
        if (isFirefox && has("dashboard API never answered",
                "داشبورد داخلی‌اش جواب نداده", "api timeout") &&
            !has("dashboard API ready", "کپچا", "captcha"))
            out += Finding(
                "هستهٔ فایرفاکس شروع شده ولی داشبورد داخلی‌اش " +
                    "جواب نداده؛ ورود به حساب اصلاً شروع نشده است.",
                "یک بار برنامه را ببند و باز کن و دوباره بزن. " +
                    "اگر باز همین بود، آخرین خط‌های لاگ فایرفاکس " +
                    "را بفرست.",
                stage = "آماده شدن هستهٔ فایرفاکس")
        if (isFirefox && has("451", "قبول نمی‌کند", "blocked",
                "token_blocked"))
            out += Finding(
                "موزیلا این آی‌پی خروجی را قبول نمی‌کند (ایران " +
                    "یا آی‌پی علامت‌خورده)؛ حساب و رمز مشکل ندارند.",
                "برنامه خودش ورود را از داخل تونل خارجی " +
                    "(سایفون/گف/لنترن) می‌برد. اگر باز نشد، " +
                    "کمی بعد دوباره بزن تا خروجی عوض شود.",
                stage = "قبول آی‌پی توسط موزیلا")
        if (isFirefox && has("پروکسی فایرفاکس آماده نشد",
                "power", "روشن نشد") &&
            has("نشد", "failed", "HTTP"))
            out += Finding(
                "حساب وارد شده ولی پروکسی موزیلا روشن نشده؛ " +
                    "ممکن است حجم رایگان ماهانه (50 گیگ) تمام " +
                    "شده یا کشور انتخابی سرور نداشته باشد.",
                "حجم ماهانهٔ حسابت را چک کن و کشور را " +
                    "«خودکار» کن و دوباره بزن.",
                stage = "روشن شدن پروکسی موزیلا")

        // ---------- Psiphon / Beast ----------
        if (has("meek round trip", "psiphon") &&
            has("timed out", "timeout"))
            out += Finding(
                "سایفون به سرورهایش نرسیده (meek timeout)؛ " +
                    "مسیر مستقیم سایفون روی این اینترنت بسته است، " +
                    "مشکل از گف نیست.",
                "برنامه سایفون را از داخل حامل ماسک/وایرگارد " +
                    "می‌برد و سرور تازه می‌گیرد؛ همان راه قبلی " +
                    "تکرار نمی‌شود. اگر باز نشد اینترنت را عوض کن.",
                stage = "رسیدن سایفون به سرور (meek)")

        // ---------- VPN Gate ----------
        if (isVpnGate && has("لیست سرورهای VPN Gate گرفته نشد",
                "لیست سرورهای VPN Gate خالی",
                "هیچ منبعی جواب نداد"))
            out += Finding(
                "لیست سرورهای VPN Gate گرفته نشده؛ سایت رسمی و " +
                    "آینه‌هایش روی این اینترنت جواب نداده‌اند. " +
                    "اینترنت تو آدرس‌هایشان را با آی‌پی جعلی یا " +
                    "قطع جواب می‌دهد.",
                "برنامه آینه‌های HTTPS و بعد سایت رسمی را " +
                    "امتحان می‌کند و اگر لیست ذخیره‌شده‌ای باشد " +
                    "از همان استفاده می‌کند. با اینترنت دیگر " +
                    "یا کمی بعد دوباره بزن.",
                stage = "گرفتن لیست سرور VPN Gate")
        if (isVpnGate && has("سرور") &&
            has("نشد", "جواب نداد", "failed", "timeout") &&
            !has("لیست"))
            out += Finding(
                "سرورهای داوطلب VPN Gate که امتحان شدند روی " +
                    "این اینترنت جواب نداده‌اند؛ این سرورها " +
                    "خانگی‌اند و زیاد خاموش/شلوغ می‌شوند.",
                "دوباره بزن تا سرورهای بعدی لیست امتحان شوند، " +
                    "یا کشور را عوض کن/«خودکار» کن.",
                stage = "اتصال به سرور VPN Gate")

        // ---------- Geph ----------
        if (isGeph && has("no exits", "خروجی رایگان", "کشور") &&
            has("نیست", "ندارد", "no ", "قبول"))
            out += Finding(
                "گف برای حساب رایگان در کشور انتخابی خروجی " +
                    "ندارد؛ حساب رایگان فقط چند کشور محدود دارد " +
                    "(مثل کانادا، لیتوانی، هلند، لهستان) و آمریکا " +
                    "رایگان نیست.",
                "کشور را «خودکار» کن یا یکی از کشورهای رایگان " +
                    "گف را انتخاب کن.",
                stage = "انتخاب کشور خروجی گف")
        if (isGeph && has("broker", "بروکر") &&
            has("failed", "نشد", "timeout", "جواب نداد", "error"))
            out += Finding(
                "گف به واسطه‌اش (broker) نرسیده؛ فیلترینگ راه " +
                    "واسطه را بسته یا خیلی کند کرده است.",
                "دوباره بزن؛ گف چند راه واسطه را خودش امتحان " +
                    "می‌کند. اگر همیشه همین است، اینترنت را " +
                    "عوض کن یا پروتکل دیگری بزن.",
                stage = "رسیدن گف به واسطه")
        if (isGeph && has("ساخت حساب", "registration") &&
            has("نشد", "تمام نشد", "timeout", "failed"))
            out += Finding(
                "ساخت حساب رایگان گف تمام نشده؛ این کار روی " +
                    "گوشی چند دقیقه طول می‌کشد و اینترنت ضعیف " +
                    "قطعش می‌کند.",
                "با اینترنت بهتر دوباره دکمهٔ ساخت حساب را " +
                    "بزن و صبر کن، یا کلید حساب خودت را بچسبان.",
                stage = "ساخت حساب رایگان گف")

        // ---------- Lantern ----------
        if (isLantern && has("netlink"))
            out += Finding(
                "هستهٔ لنترن روی اندروید شروع نشده (محدودیت " +
                    "netlink اندروید)؛ مشکل از اینترنت یا حساب " +
                    "تو نیست و با دوباره زدن درست نمی‌شود.",
                "پروتکل دیگری بزن (سایفون، گف یا ماسک). این " +
                    "خطا از خود هسته است.",
                stage = "شروع هستهٔ لنترن")
        if (isLantern && has("هسته آماده نشد", "config", "کانفیگ") &&
            has("400", "نشد", "failed", "error"))
            out += Finding(
                "لنترن کانفیگش را از سرور نگرفته یا قبول " +
                    "نکرده (خطای 400)؛ هسته بالا آمده ولی آمادهٔ " +
                    "اتصال نشده است.",
                "یک بار برنامه را ببند و باز کن و دوباره بزن. " +
                    "اگر باز همین بود، اینترنت را عوض کن.",
                stage = "گرفتن کانفیگ لنترن")
        if (isLantern && has("دستور اتصال") &&
            has("جواب نگرفت", "قبول نکرد", "HTTP 5", "نشد"))
            out += Finding(
                "هستهٔ لنترن آماده شده ولی دستور اتصال را قبول " +
                    "نکرده یا جواب نداده؛ سرورهای رایگانش روی " +
                    "این اینترنت در دسترس نیستند.",
                "کمی بعد دوباره بزن یا اینترنت را عوض کن؛ " +
                    "لنترن کشور و سرور را خودش انتخاب می‌کند.",
                stage = "دستور اتصال لنترن")

        // ---------- OpenVPN ----------
        if (isOpenVpn && has("AUTH_FAILED", "authentication failed"))
            out += Finding(
                "سرور OpenVPN نام کاربری/رمز کانفیگ را قبول " +
                    "نکرده؛ یا کانفیگ قدیمی است یا رمز عوض شده.",
                "کانفیگ تازه از همان سرویس بگیر و دوباره وارد " +
                    "کن. رمز را به کسی نده.",
                stage = "ورود OpenVPN")
        if (isOpenVpn && has("VERIFY ERROR", "certificate verify",
                "TLS Error", "tls handshake failed"))
            out += Finding(
                "گواهی سرور OpenVPN تأیید نشده یا دست‌دادن امن " +
                    "قطع شده؛ یا کانفیگ دست‌کاری شده یا فیلترینگ " +
                    "وسط راه است.",
                "کانفیگ را فقط از منبع رسمی خودش دوباره بگیر. " +
                    "اگر باز همین بود، شبکهٔ دیگر را امتحان کن.",
                stage = "دست‌دادن امن OpenVPN")
        if (isOpenVpn && has("route", "TUN", "TAP") &&
            has("failed", "error", "نشد"))
            out += Finding(
                "OpenVPN وصل شده ولی مسیر ترافیک (route) ساخته " +
                    "نشده؛ معمولاً از VPN دیگری است که هنوز روی " +
                    "گوشی روشن است.",
                "VPN دیگر روی گوشی را قطع کن، یک بار قطع و " +
                    "وصل کن و دوباره بزن.",
                stage = "ساخت مسیر OpenVPN")

        // ---------- AmneziaWG ----------
        if (isAwg && has("handshake did not complete",
                "no handshake", "دست‌دادن") &&
            has("نشد", "failed", "timeout", "did not", "no "))
            out += Finding(
                "دست‌دادن AmneziaWG کامل نشده؛ سرور کانفیگ روی " +
                    "این اینترنت جواب نمی‌دهد یا پارامترهای " +
                    "ضدفیلتر کانفیگ با سرور نمی‌خواند.",
                "اول همان کانفیگ را در برنامهٔ رسمی AmneziaWG " +
                    "امتحان کن؛ اگر آنجا هم نشد کانفیگ/سرور " +
                    "خراب است و کانفیگ تازه لازم است.",
                stage = "دست‌دادن AmneziaWG")
        if (isAwg && has("endpoint", "نشانی سرور") &&
            has("نشد", "invalid", "failed", "جواب نداد"))
            out += Finding(
                "نشانی سرور در کانفیگ AmneziaWG خوانده نشده یا " +
                    "جواب نمی‌دهد؛ ممکن است اسم سرور فیلتر شده " +
                    "باشد.",
                "کانفیگ را کامل و بدون تغییر دوباره وارد کن؛ " +
                    "اگر نشانی اسم است، نسخهٔ آی‌پی‌دار کانفیگ " +
                    "را از سرویس بگیر.",
                stage = "نشانی سرور AmneziaWG")

        // Filtered/fake DNS answer (his MCI Opera log: 10.10.34.35).
        if ((Regex("""\b10\.10\.\d+\.\d+\b""").containsMatchIn(log) ||
            has("DNS فیلتر", "آدرس واقعی", "نام سرور ورود جواب نداد")) &&
            // meek front 502 (akma 2027-01-02): DNS worked,
            // the CDN front itself refused; fake-IP item is
            // wrong there, single correct diagnosis below.
            !(methodFa.contains("meek") && has("502")) &&
            !methodFa.contains("I2P"))
            out += Finding(
                "فیلترینگ اسم سرور $methodFa را با یک آدرس جعلی " +
                    "(10.10.x.x) جواب داده؛ یعنی اسمش روی اینترنت تو " +
                    "بسته است و مستقیم به سرورش نمی‌رسی.",
                if (isOpera)
                    "برنامه خودش اول آدرس واقعی را از DoH می‌گیرد " +
                        "و اگر مستقیم نشد، ورود اپرا را از داخل " +
                        "تونل خارجی (سایفون/گف/لنترن) می‌برد؛ " +
                        "وارپ به درد اپرا نمی‌خورد چون خروجی‌اش " +
                        "ایران است و اپرا قبول نمی‌کند. اگر باز " +
                        "نشد، با اینترنت دیگر امتحان کن."
                else
                    "برنامه خودش اول آدرس واقعی را از DoH می‌گیرد " +
                        "و اگر مستقیم نشد، از داخل تونل ورود " +
                        "می‌رود. اگر باز نشد، یک بار با وای‌فای " +
                        "یا اینترنت دیگر امتحان کن یا پروتکل " +
                        "دیگری بزن.",
                stage = "پیدا کردن آدرس واقعی سرور")
        // Opera 801: guest made but no free proxies for this exit
        // (his 2026-12-29 log through WARP IR exit). This is NOT a
        // WARP-tunnel problem to retry through WARP: Opera refuses
        // the Iranian exit itself, so the entry must exit abroad.
        if (has("No Available Proxies", "801"))
            out += Finding(
                "اپرا حساب مهمان را ساخت ولی برای خروجی فعلی " +
                    "سرور رایگان نداد؛ خروجی ایران را قبول نمی‌کند. " +
                    "تونل وارپ اینجا کمکی نمی‌کند چون خروجی وارپ " +
                    "هم ایران است.",
                "برنامه خودش ورود اپرا را از داخل تونل خارجی " +
                    "(سایفون/گف/لنترن) می‌برد، نه وارپ. اگر باز " +
                    "نشد، کمی بعد دوباره بزن تا خروجی عوض شود.",
                stage = "گرفتن سرور رایگان اپرا")
        // Snowflake DataChannel.
        if (methodFa.contains("Snowflake") &&
            has("DataChannel", "snowflake") &&
            has("timeout", "timed out", "8%", "stuck", "قطع"))
            out += Finding(
                "مسیر Snowflake روی اینترنت تو بسته است؛ واسطه جواب " +
                    "می‌دهد ولی کانال داده باز نمی‌شود و روی 8% می‌ماند.",
                "این از گوشی تو نیست. تور تنها یا تور + ماسک را بزن؛ " +
                    "Snowflake را بعداً روی اینترنت دیگر امتحان کن.",
                stage = "کانال دادهٔ Snowflake")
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
                    "وصل شدن اول بعد از آپدیت معمولاً طول می‌کشد.",
                stage = "پیدا کردن سرور ماسک")
        if (has("Outline") && has("DNS از داخل اتصال جواب نداد"))
            out += Finding(
                "کلید Outline ترافیک را رد کرد ولی DNS از داخل " +
                    "همان کلید جواب نداد؛ آن سرور برای DNS کند/بسته است.",
                "برنامه خودش کلید بعدی را امتحان می‌کند؛ اگر همه " +
                    "نشد «گرفتن Outline رایگان» را دوباره بزن.",
                stage = "DNS کلید Outline")
        // TLS reset / handshake.
        if (has("first record does not look like a TLS handshake",
                "connection reset", "reset by peer", "handshake failure",
                "TLS handshake", "ssl handshake", "eof", "broken pipe"))
            out += Finding(
                "فیلترینگ وسط دست‌دادن امن (TLS) اتصال را قطع کرده؛ " +
                    "سرور دیده شده ولی راهش بسته شده است.",
                "دوباره بزن؛ برنامه راه و اسم دیگری امتحان می‌کند. " +
                    "اگر همیشه همین است، روش زنجیره‌ای بزن: سایفون + " +
                    "ماسک، تور + ماسک یا KURD BRIDGE.",
                stage = "دست‌دادن امن (TLS)")
        // Auth / key.
        if (has("authentication failed", "auth failed",
                "unauthorized", "invalid key") &&
            has("failed", "نشد", "خطا", "error", "قبول") &&
            !isFirefox && !isOpenVpn)
            out += Finding(
                "سرور کلید یا ورود را قبول نکرده؛ کلید قدیمی/تمام‌شده " +
                    "است یا حساب مهمان از کار افتاده.",
                "از صفحهٔ خود پروتکل کلید/حساب تازه بساز یا کانفیگ " +
                    "تازه بگیر و دوباره وصل شو. کلید را به کسی نده.",
                stage = "قبول کلید/ورود")
        // Country mismatch.
        if (has("کشور خروجی اثبات نشد", "country mismatch") &&
            !isGeph)
            out += Finding(
                "اتصال برقرار شده ولی کشور خروجی آن کشوری نیست که " +
                    "انتخاب کرده‌ای، برای همین برنامه قبولش نکرده " +
                    "تا کشور جعلی نشان ندهد.",
                "دوباره بزن تا سرور دیگری پیدا شود، یا کشور را " +
                    "«خودکار» کن. برای کشور دقیق: تور با انتخاب کشور " +
                    "یا گف.",
                stage = "اثبات کشور خروجی")
        // Server no-answer (all servers dead).
        if (has("هیچ‌کدام از", "جواب ندادند", "no answer",
                "servers did not", "همهٔ سرور"))
            out += Finding(
                "سرورهای رایگان این پروتکل روی اینترنت تو جواب " +
                    "نداده‌اند؛ یا فیلتر شده‌اند یا الان شلوغ/خراب‌اند.",
                if (isOpera)
                    "برنامه همهٔ منطقه‌های رایگان اپرا را امتحان " +
                        "می‌کند و بعد ورود را از داخل تونل خارجی " +
                        "(سایفون/گف/لنترن) می‌برد، نه وارپ. اگر " +
                        "باز نشد، کمی بعد دوباره بزن."
                else
                    "برنامه همهٔ مکان‌های رایگان را امتحان می‌کند " +
                        "و بعد از داخل تونل ورود می‌رود. اگر باز " +
                        "نشد، کمی بعد دوباره بزن یا پروتکل دیگری " +
                        "انتخاب کن.",
                stage = "جواب سرورهای رایگان")
        // Tor: diagnosis must match the ACTUAL stage and the
        // ACTUAL transport's bot command (akma logs 2027-01-01:
        // obfs4 bootstrapped 100% then DNS failed, but diagnosis
        // said stuck 0% and told him /webtunnel; meek got the
        // same wrong text).
        if ((methodFa.contains("Conjure") || has("conjure")) &&
            has("10%", "۱۰٪", "آماده‌سازی", "Bootstrapped",
                "ثبت‌نام", "registration", "نشد"))
            out += Finding(
                "Conjure روی آماده‌سازی کم (حدود 10٪) مانده؛ " +
                    "ثبت‌نام یا ایستگاه Conjure جواب نداده. " +
                    "این روش آزمایشی و کم‌ظرفیت است و خود تیم " +
                    "تور می‌گوید ممکن است وصل نشود.",
                "روش مطمئن‌تری بزن: WebTunnel یا Snowflake. " +
                    "Conjure را بعداً دوباره امتحان کن؛ پل " +
                    "دستی لازم ندارد.",
                stage = "ثبت‌نام Conjure (آزمایشی)")
        if ((methodFa.contains("meek") || has("meek_lite")) &&
            has("lookup", "[::1]:53", "connection refused"))
            out += Finding(
                "تور + meek روی 10٪ ماند؛ اسم جبههٔ meek از " +
                    "DNS گوشی پیدا نشد (DNS سیستم رد می‌کند). " +
                    "برنامه حالا اسم‌ها را از DNS عمومی پیدا " +
                    "می‌کند؛ اگر باز نشد جبهه روی این اینترنت " +
                    "بسته است.",
                "دوباره بزن؛ اگر نشد پل دستی بگیر: " +
                    "@GetBridgesBot در تلگرام /meek، یا " +
                    "WebTunnel بزن.",
                stage = "DNS جبههٔ meek")
        else if ((methodFa.contains("meek") || has("meek_lite")) &&
            has("10%", "۱۰٪", "502", "abort", "جبهه"))
            out += Finding(
                "تور + meek روی آماده‌سازی کم (حدود 10٪) " +
                    "مانده؛ جبهه‌های meek روی این اینترنت " +
                    "جواب نداده‌اند (502/abort). روی 0% " +
                    "نمانده بود و پل پیش‌فرض رسمی امتحان شد.",
                "پل دستی بگیر: @GetBridgesBot در تلگرام " +
                    "/meek، بعد خط کامل را در تنظیمات همین " +
                    "کارت بچسبان. یا WebTunnel/Snowflake بزن.",
                stage = "جبههٔ meek")
        val torCmd = when {
            methodFa.contains("obfs4") || has("obfs4") -> "/obfs4"
            methodFa.contains("meek") || has("meek_lite") -> "/meek"
            methodFa.contains("WebTunnel") ||
                has("webtunnel") -> "/webtunnel"
            methodFa.contains("Snowflake") ||
                has("snowflake") -> "/snowflake"
            else -> "/bridges"
        }
        val torBoot100 = has("Bootstrapped 100%",
            "آماده‌سازی 100٪", "آماده‌سازی ۱۰۰٪")
        val torExitProved = has("خروجی واقعی:")
        if (torBoot100 && has("تست ترافیک/خروجی جواب نداد") &&
            !torExitProved)
            // Boot 100% but NO traffic/exit proof this time —
            // never claim the exit was proved (akma obfs4 log
            // 2027-01-01, diagnosis contradicted itself).
            out += Finding(
                "تور به پل رسید و آماده‌سازی 100٪ شد، ولی " +
                    "ترافیک از مدار/خروجی تور رد نشد و خروجی " +
                    "اثبات نشد؛ مشکل از پل یا مجوز VPN نیست.",
                "دوباره بزن؛ برنامه خودش مدار تازه می‌سازد و " +
                    "چند سرور سبک را تست می‌کند. اگر باز نشد " +
                    "WebTunnel یا Snowflake را بزن.",
                stage = "ترافیک تور بعد از آماده‌سازی 100٪")
        else if (torBoot100 && torExitProved &&
            has("DNS از داخل", "DNS"))
            out += Finding(
                "تور کامل وصل شده (آماده‌سازی 100٪) و خروجی " +
                    "اثبات شده؛ فقط تست DNS داخل تور جواب " +
                    "نداده بود. روی 0% نمانده بود.",
                "دوباره وصل شو؛ حالا اتصال سالم تور به‌خاطر " +
                    "یک تست DNS رد نمی‌شود و DNS اپ‌ها از " +
                    "واسط تور می‌رود.",
                stage = "DNS داخل تور (بعد از وصل شدن)")
        else if (!torBoot100 && !methodFa.contains("Conjure") &&
            !methodFa.contains("meek") &&
            has("Bootstrapped 0%", "tor", "تور") &&
            has("guard", "bridge", "پل", "timed out", "timeout") &&
            has("0%", "stuck", "نشد", "failed"))
            out += Finding(
                "تور به پلش نرسیده و روی 0% مانده؛ پل جواب نداده " +
                    "یا خط پل درست نیست. مشکل از مجوز VPN نیست.",
                "پل تازه بگیر: در تنظیمات همین کارت «گرفتن پل " +
                    "خودکار» را بزن، یا از @GetBridgesBot در " +
                    "تلگرام $torCmd بگیر و خط کامل را بچسبان. " +
                    "خط پل را به کسی نده.",
                stage = "رسیدن تور به پل")
        if (has("nothing can speak", "parse", "key=value") &&
            has("bridge", "پل", "transport"))
            out += Finding(
                "خط پل خوانده نشده؛ متن اضافه یا خط پل اشتباه " +
                    "(مثلاً obfs4 به‌جای webtunnel) داخلش بوده است.",
                "فقط خط کامل پل را بچسبان، بدون هیچ متن اضافه " +
                    "قبل یا بعدش.",
                stage = "خواندن خط پل")
        if ((methodFa.contains("I2P") || has("i2pd")) &&
            has("RouterInfo", "sahil", "تونل خروجی",
                "outbound tunnel", "گرم‌شدن") &&
            !has("totally failed"))
            out += Finding(
                "reseed شبکهٔ I2P انجام شد و روترها بارگذاری " +
                    "شدند؛ شبکه هنوز در حال گرم‌شدن بود " +
                    "(تونل ورودی/همتا کم) و سایت داخلی ‎.i2p‎ " +
                    "در وقت تست جواب نداد. این خرابی reseed نیست.",
                "دوباره بزن و چند دقیقه صبر کن؛ I2P آزمایشی " +
                    "و خیلی کند است و بیشتر برای سایت‌های " +
                    "داخلی ‎.i2p‎ است، اینترنت عادی قول " +
                    "داده نمی‌شود.",
                stage = "گرم‌شدن شبکهٔ I2P")
        else if ((methodFa.contains("I2P") || has("i2pd", "reseed")) &&
            has("reseed", "0 روتر", "totally failed"))
            out += Finding(
                "روتر I2P در مرحلهٔ reseed ماند: سرورهای رسمی " +
                    "reseed روی این اینترنت جواب ندادند و هیچ " +
                    "روتری شناخته نشد (0 روتر)، برای همین شبکهٔ " +
                    "‎.i2p‎ بالا نیامد. علت از لاگ معلوم است.",
                "اینترنت را عوض کن (وای‌فای/دیتا) و دوباره بزن؛ " +
                    "حالا همهٔ سرورهای رسمی reseed یکی‌یکی " +
                    "امتحان می‌شوند و بعد از یک reseed موفق، " +
                    "روترها ذخیره می‌مانند. I2P آزمایشی، خیلی " +
                    "کند و بیشتر داخلی است.",
                stage = "reseed شبکهٔ I2P")
        // Timeout: stage-specific, and not swallowed just because
        // another rule matched — but never duplicated when a more
        // specific stage above already explains the same timeout.
        val timeoutish = has("timeout", "timed out",
            "connect timed out", "در سقف زمانی", "unreachable")
        val alreadyExplained = out.any {
            it.stage.contains("تور") ||
            it.stage.contains("TLS") || it.stage.contains("Snowflake") ||
                it.stage.contains("ماسک") || it.stage.contains("واسطه") ||
                it.stage.contains("دست‌دادن") ||
                it.stage.contains("reseed") ||
                it.stage.contains("Conjure") }
        if (timeoutish && !alreadyExplained)
            out += Finding(
                "سرور $methodFa در زمان خودش جواب نداده؛ روی این " +
                    "اینترنت مسیرش بسته یا خیلی کند است. این " +
                    "«طول کشیدن» با «رد شدن» فرق دارد: سرور اصلاً " +
                    "جوابی نداده است.",
                "یک بار دیگر بزن و صبر کن؛ تست حالا سقف زمانی " +
                    "ندارد. اگر نشد، اتصال خودکار را بزن تا بهترین " +
                    "روش اینترنتت را پیدا کند، یا اینترنت را " +
                    "عوض کن (وای‌فای/دیتا).",
                stage = "زمان جواب سرور (timeout)")
        else if (out.isEmpty() && has("وصل نشد",
                "failed to connect"))
            out += Finding(
                "اتصال $methodFa برقرار نشده و علت دقیق‌تری در " +
                    "لاگ نیست؛ سرور یا مسیرش روی این اینترنت " +
                    "جواب نداده است.",
                "یک بار دیگر بزن؛ اگر نشد اتصال خودکار را بزن " +
                    "تا بهترین روش اینترنتت را پیدا کند.",
                stage = "برقراری اتصال")
        if (has("هیچ پروکسی رایگانی خروجی"))
            out += Finding(
                "وارپ وصل شد ولی هیچ پروکسی رایگانی خروجی کشور " +
                    "انتخابی را اثبات نکرد؛ پروکسی‌های رایگان " +
                    "زود می‌میرند و کشور جعل نمی‌شود.",
                "دوباره بزن تا لیست تازه گرفته شود، یا کشور " +
                    "دیگری انتخاب کن؛ آمریکا و هلند معمولاً " +
                    "پروکسی رایگان بیشتری دارند.",
                stage = "پروکسی کشور دلخواه")
        if (has("DNSTT جلو نرفت", "ترافیک تور را از پل‌های DNSTT",
                "راه DNS تونل بسته", "پل‌های عمومی DNSTT الان جواب"))
            out += Finding(
                "پل‌های عمومی DNSTT الان جواب نمی‌دهند " +
                    "(سرورهای DNS خود پل‌ها خاموش‌اند)؛ " +
                    "resolverها خودکار تست شدند و لازم نیست " +
                    "خودت یکی‌یکی تست کنی.",
                "WebTunnel یا Snowflake را بزن؛ DNSTT فقط " +
                    "اضطراری و خیلی کند است.",
                stage = "تونل DNS (DNSTT)")
        // Port busy.
        if (has("address already in use", "bind failed", "پورت گرفته شده"))
            out += Finding(
                "پورت داخلی برنامه گرفته شده بود؛ معمولاً از اتصال " +
                    "قبلی یا برنامهٔ دیگری است.",
                "یک بار برنامه را ببند و باز کن و دوباره وصل شو؛ " +
                    "VPN دیگر روی گوشی را هم قطع کن.",
                stage = "پورت داخلی برنامه")
        // Only findings for THIS method, max 3, most specific
        // first. Generic rules (Opera/country/port/TLS) must not
        // pollute a Firefox captcha or VPN Gate server failure.
        val noGenericTls = if (out.any {
                it.stage.contains("تور") ||
                    it.stage.contains("Conjure") ||
                    it.stage.contains("meek") })
            out.filter { !it.stage.contains("TLS") &&
                !it.stage.contains("دست‌دادن") &&
                !it.cause.contains("اپرا") &&
                !it.fix.contains("اپرا") } else out
        val scoped = when {
            isFirefox -> out.filter {
                it.stage.contains("موزیلا") ||
                    it.stage.contains("فایرفاکس") }
            isVpnGate -> out.filter {
                it.stage.contains("VPN Gate") }
            else -> noGenericTls
        }
        // Tor transport cards: ONE correct diagnosis, never a
        // pile of generic items (akma logs 2027-01-01).
        val torCard = listOf("meek", "obfs4", "WebTunnel",
            "DNSTT", "Conjure", "Snowflake").any {
            methodFa.contains(it, true) }
        return scoped.distinctBy { it.stage }
            .take(if (torCard ||
                methodFa.contains("Residential")) 1 else 3)
    }

    /** Plain lines for the protocol's own log / health screen. */
    fun lines(log: String, methodFa: String): List<String> {
        val findings = fromLog(log, methodFa)
        if (findings.isEmpty()) return listOf(
            "مشکل دقیق از لاگ معلوم نیست؛ آخرین خط‌های لاگ را " +
                "بفرست تا دقیق بگویم.")
        return findings.flatMapIndexed { i, f ->
            val head = if (f.stage.isNotBlank())
                "${i + 1}. مرحله: ${f.stage} — مشکل: ${f.cause}"
            else "${i + 1}. مشکل: ${f.cause}"
            listOf(head, "   راه حل: ${f.fix}", "")
        }
    }
}
