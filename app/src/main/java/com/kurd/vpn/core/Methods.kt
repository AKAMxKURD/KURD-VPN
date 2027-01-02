package com.kurd.vpn.core

/**
 * Every protocol/method on the Protocols tab (v6.2.0), each as its OWN
 * separate entry — only the Aether methods are gathered in the "aether"
 * group (aether_manual keeps its own separate card). Exact duplicates
 * that differed only by name stay merged (warp=wg, flux=quick,
 * argo=mami=free); everything else that was removed in v6.1.0 is back
 * as a separate protocol with the config it really needs and the engine
 * that really runs it — never a fake connection and never a vague
 * placeholder explanation:
 *  AETHER  -> aether core protocol (see Catalog.methods)
 *  XRAY    -> config stored for this method, run on the engine named in
 *             the engine field: "xray" / "singbox" (config link or file),
 *             or a dedicated Go core built from source at build time:
 *             "brook" (libbrook.so), "chisel" (libchisel.so). If that core is missing from the APK the
 *             service must error honestly, never connect something else.
 *  POOL    -> free-config pool: fetch subscriptions, real-test, connect best
 *  AUTO    -> real-test pool + remembered winner, connect the winner
 *  DNS     -> DNS-only tunnel (anti-sanction / changer; IP stays Iranian)
 *  DIRECT  -> Xray freedom outbound, optionally ClientHello fragmentation
 *  AI/GAME -> aether presets (US Psiphon exit / turbo UDP path)
 *  TOOL    -> not a full tunnel: telegram (MTProto proxy, Telegram only)
 *             and clean_ip (clean-IP scanner).
 * aethon_config is gone as a separate entry in v6.2.0; Prefs maps a
 * saved aethon_config selection to "aether" (the Aether group, whose
 * representative method is smart — see byId).
 *
 * group is the parent protocol the UI groups methods under (see
 * Methods.groups): "aether" for Aether methods, otherwise the method's
 * own id, so every other protocol stands alone.
 * hasConfig: the method takes a user config (config_<id>).
 * hasSettings: the method has its own protocol-settings panel.
 * countries: a real exit country is selectable or fixed by the config/
 * server; false means the exit country is whatever the core/network
 * gives and must not be promised.
 */
enum class Kind { AETHER, XRAY, POOL, AUTO, DNS, DIRECT, AI, GAME, TOOL, INFO }

/**
 * Honest readiness of a method (v6.2.1), from the actual dispatch in
 * KurdVpnService.startCore + the Xray/SingBox parsers, not from the
 * description text. Shown as a small label on every protocol card so
 * a config/account/engine-less card is never presented as ready:
 *  READY     self-connecting, no config/account needed (20)
 *  CONFIG    needs the user's own config/link/server (17)
 *  ACCOUNT   needs an account-issued WireGuard file (7)
 *  NO_ENGINE the named protocol's engine/parser is not in the app;
 *            pasting its described config format cannot connect (7)
 *  IP_SAME   direct/DNS/SNI: works, but the IP does not change (5)
 */
enum class Readiness { READY, CONFIG, ACCOUNT, NO_ENGINE, IP_SAME }

data class MethodDef(
    val id: String,
    val fa: String,
    val en: String,
    val glyph: String,          // short letters shown on the tile (no emoji font cost)
    val color: Long,
    val kind: Kind,
    val descFa: String,
    val category: String,       // == group, kept for older callers
    val aetherId: String = "",  // for Kind.AETHER
    val engine: String = "",    // "aether"|"xray"|"singbox"|"brook"|"chisel" ("" = by kind)
    val guideFa: String = "",   // short Persian how-to
    val group: String = "",     // parent protocol id (Methods.groups)
    val hasConfig: Boolean = false,
    val hasSettings: Boolean = false,
    val countries: Boolean = false,
)

object Methods {
    val all: List<MethodDef> = listOf(
        // --- smart: auto selectors (pool + remembered winner) ---
        MethodDef("quick", "اتصال سریع", "Quick Connect", "⚡", 0xFFCE3B3B, Kind.AUTO,
            "بهترین راه سالم را خودش پیدا و وصل می‌کند: کانفیگ‌های رایگان را واقعی تست می‌کند و سریع‌ترین را می‌گیرد؛ اگر کانفیگی نبود با ماسک وصل می‌شود.", "quick",
            guideFa = "وقتی نمی‌دانی کدام روش جواب می‌دهد همین را بزن و صبر کن تست تمام شود؛ کشور خروجی بعد از اتصال معلوم می‌شود.",
            group = "quick", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("scout", "اسکات", "Scout", "◎", 0xFF3B66CE, Kind.AUTO,
            "همهٔ راه‌ها را روی اینترنت خودت واقعی تست و رتبه‌بندی می‌کند، بعد به بهترین وصل می‌شود.", "scout",
            guideFa = "برای پیدا کردن بهترین روش روی یک وای‌فای یا سیم‌کارت تازه؛ همهٔ راه‌ها را واقعی تست و رتبه‌بندی می‌کند.",
            group = "scout", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("flux", "FLUX انتخاب هوشمند", "FLUX", "F", 0xFF7C3BCE, Kind.AUTO,
            "کشور و نسخهٔ IP را انتخاب می‌کنی؛ برنامه از کانفیگ‌های عمومی رایگان چندتا را با ترافیک واقعی مسابقه می‌دهد، بهترینِ اثبات‌شده را وصل می‌کند و دو مسیر آماده نگه می‌دارد. صاحب سرور ناشناس است؛ برای بانک و کار حساس استفاده نکن.", "flux",
            guideFa = "1) در تنظیمات FLUX کشور و IPv4 یا IPv6 را انتخاب کن. 2) برگرد خانه و وصل شو. 3) کشور فقط وقتی قبول می‌شود که خروجی واقعی همان کشور اثبات شود. سرور عمومی و صاحبش ناشناس است؛ برای کار حساس استفاده نکن.",
            group = "flux", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("jump", "جامپینگ", "Jumping", "↗", 0xFF3B9BCE, Kind.POOL,
            "سرور عمومی سالم پیدا می‌کند و وصل می‌شود؛ اگر وسط کار خراب شد خودش می‌پرد سرور بعدی. صاحب سرور ناشناس است؛ برای بانک و کار حساس استفاده نکن.", "jump",
            guideFa = "1) وصل شو. 2) اگر سرور وسط کار قطع شد، برنامه خودش سرور بعدی را تست و وصل می‌کند. برای بانک استفاده نکن.",
            group = "jump", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("mami", "مامی", "Mami", "Ma", 0xFFCE3B7A, Kind.POOL,
            "چند ورودی عمومی را قبل از اتصال با ترافیک واقعی تست می‌کند، بهترین را وصل می‌کند و اگر خراب شد می‌پرد بعدی. کشور خروجی را انتخاب می‌کنی و با خروجی واقعی اثبات می‌شود. صاحب سرور ناشناس؛ برای کار حساس نه.", "mami",
            guideFa = "1) در تنظیمات مامی کشور را انتخاب کن. 2) وصل شو؛ چند ورودی تست و بهترین وصل می‌شود. 3) خراب شد خودش می‌پرد بعدی.",
            group = "mami", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("mae", "موتور هوشمند", "MAE", "✦", 0xFF91CE3B, Kind.AUTO,
            "یاد می‌گیرد روی این شبکه کدام روش جواب داد و دفعهٔ بعد همان را اول امتحان می‌کند.", "mae",
            guideFa = "بعد از چند بار استفاده خودش یاد می‌گیرد روی این شبکه کدام روش جواب داد و سریع‌تر وصل می‌شود؛ کاری لازم نیست بکنی.",
            group = "mae", hasConfig = false, hasSettings = true, countries = false),
        // --- Aether protocol: every aether-based method ---
        MethodDef("smart", "اتصال هوشمند", "Smart Connect", "☆", 0xFFCE3BBC, Kind.AETHER,
            "مثل Aethon: ماسک، وایرگارد و وایرگارد روی ماسک را واقعی تست و امتیاز می‌دهد (پینگ، DNS، خروجی) و بهترینِ ثابت‌شده را وصل می‌کند.", "aether", "smart",
            guideFa = "انتخاب پیش‌فرض خوب برای خانوادهٔ وارپ وقتی نمی‌دانی UDP باز است یا نه؛ ماسک و وایرگارد را تست و بهترین را وصل می‌کند.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("masque", "ماسک", "MASQUE", "M", 0xFF3BCEB5, Kind.AETHER,
            "وارپ کلادفلر روی ماسک؛ جایی که UDP بسته است هم جواب می‌دهد.", "aether", "masque",
            guideFa = "وقتی UDP بسته است یا وایرگارد وصل نمی‌شود اول ماسک را امتحان کن؛ روی HTTP/2 تقریباً همیشه راه دارد ولی کمی کندتر است. انتخاب کشور ندارد.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("wg", "وایرگارد", "WireGuard", "W", 0xFFCE8B3B, Kind.AETHER,
            "تونل مستقیم وارپ؛ سریع‌ترین گزینه هرجا UDP بسته نشده باشد.", "aether", "wg",
            guideFa = "سریع‌ترین گزینه هرجا UDP باز است؛ برای بازی و دانلود اول این را تست کن. انتخاب کشور ندارد.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("wiw", "وارپ در وارپ", "WARP in WARP", "◎◎", 0xFF603BCE, Kind.AETHER,
            "دو تونل وایرگارد وارپ داخل هم (gool کلاسیک). کشور خروجی را هسته انتخاب می‌کند و قطعی وعده داده نمی‌شود؛ بعد از اتصال خروجی واقعی نشان داده می‌شود.", "aether", "wiw",
            guideFa = "وقتی وارپ ساده خروجی ایران می‌دهد و کشور خارجی می‌خواهی ولی کشور دقیق مهم نیست؛ خروجی واقعی بعد از اتصال نشان داده می‌شود.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("gool", "وایرگارد روی ماسک", "WireGuard over MASQUE", "⦿", 0xFF41CE3B, Kind.AETHER,
            "وایرگارد داخل ماسک (همان --gool در هستهٔ جدید). خروجی معمولاً کشور دیگری است ولی قطعی نیست و بعد از اتصال اثبات می‌شود.", "aether", "wgmasque",
            guideFa = "وقتی UDP بسته است ولی باز خروجی خارجی می‌خواهی؛ کشور دقیق انتخابی و قطعی نیست.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("mim", "ماسک در ماسک", "MIM", "M²", 0xFFCE3B6C, Kind.AETHER,
            "ماسک داخل ماسک؛ برای شبکه‌هایی که وارپ ساده را می‌بندند.", "aether", "mim",
            guideFa = "آخرین تیر خانوادهٔ وارپ وقتی ماسک و وایرگارد روی ماسک هم جواب نمی‌دهند؛ کندتر است و کشور دقیقش قطعی نیست.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("psiphon", "سایفون", "Psiphon", "P", 0xFF3B97CE, Kind.AETHER,
            "سایفون تنها: اول مستقیم وصل می‌شود، اگر نشد خودکار از داخل وایرگارد وارپ می‌رود. کشور خروجی قابل انتخاب است و بعد از اتصال با خروجی واقعی چک می‌شود.", "aether", "psiphon_wg",
            guideFa = "برای کشور مشخص (مثلاً آمریکا برای AI) کشور را انتخاب کن و وصل شو؛ کمی صبر می‌خواهد. فقط TCP رد می‌کند، UDP بازی نه.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("psiphon_wg", "سایفون + وایرگارد", "Psiphon + WireGuard", "PW", 0xFFC2CE3B, Kind.AETHER,
            "سایفون داخل وایرگارد وارپ؛ کشور خروجی قابل انتخاب و اثبات‌شده.", "aether", "psiphon_wg",
            guideFa = "وقتی UDP باز است این ترکیب از سایفون+ماسک سریع‌تر است؛ کشور خروجی را خودت انتخاب می‌کنی.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("psiphon_masque", "سایفون + ماسک", "Psiphon + MASQUE", "PM", 0xFFAF3BCE, Kind.AETHER,
            "سایفون داخل ماسک؛ جایی که UDP بسته است هم شانس دارد. کشور خروجی قابل انتخاب است.", "aether", "psiphon_masque",
            guideFa = "وقتی وایرگارد وصل نمی‌شود ولی کشور مشخص می‌خواهی؛ کشور را انتخاب کن و صبر کن.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("psiphon_beast", "سایفون Beast", "Psiphon Beast Mode", "PB", 0xFFFF5722, Kind.AETHER,
            "چند راه سایفون هم‌زمان امتحان می‌شود؛ اولین راهی که ترافیک واقعی بدهد می‌ماند و بقیه بسته می‌شوند. کشور خروجی قابل انتخاب است.", "aether", "psiphon_wg",
            guideFa = "وقتی سایفون معمولی دیر وصل می‌شود این را بزن؛ CDN و مستقیم و خودکار هم‌زمان مسابقه می‌دهند.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("tor", "تور", "Tor", "🧅", 0xFF3BCE84, Kind.AETHER,
            "تور تنها: اول مستقیم وصل می‌شود، اگر نشد خودکار از داخل وایرگارد وارپ می‌رود. کندتر ولی ناشناس‌تر؛ UDP بازی از تور رد نمی‌شود.", "aether", "tor_wg",
            guideFa = "برای ناشناسی بیشتر و کارهای سبک؛ برای دانلود و بازی نیست. کشور خروج را در تنظیماتش انتخاب کن؛ فقط کشورهایی که خروجی واقعی تور دارند و بعد از اتصال با آی‌پی واقعی اثبات می‌شود.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("tor_wg", "تور + وایرگارد", "Tor + WireGuard", "TW", 0xFFCE5A3B, Kind.AETHER,
            "تور داخل وایرگارد وارپ.", "aether", "tor_wg",
            guideFa = "تور داخل وایرگارد وارپ؛ وقتی UDP باز است. کشور خروج تور در تنظیماتش قابل انتخاب است.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("tor_masque", "تور + ماسک", "Tor + MASQUE", "TM", 0xFF3B48CE, Kind.AETHER,
            "تور داخل ماسک؛ وقتی UDP بسته است.", "aether", "tor_masque",
            guideFa = "تور داخل ماسک؛ وقتی UDP بسته است ولی تور می‌خواهی. کشور خروج تور در تنظیماتش قابل انتخاب است.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        // v6.7.0 Tor pluggable transports: honest Tor+PT cards (lyrebird
        // in the APK carries snowflake+webtunnel; conjure is NOT in
        // lyrebird and stays experimental/no-engine, never fake).
        MethodDef("tor_snowflake", "تور + Snowflake", "Tor + Snowflake", "❄", 0xFF4FC3F7, Kind.AETHER,
            "تور از راه Snowflake (پروکسی داوطلبانهٔ WebRTC، موتور lyrebird داخل برنامه). خط پل پیش‌فرض رسمی تور آماده است و در تنظیماتش می‌توانی عوضش کنی. کندتر از تور معمولی است و UDP بازی رد نمی‌شود.", "aether", "tor_wg",
            guideFa = "خط پل نمی‌خواهد؛ برنامه خودش خودکار می‌گیرد. فقط روشنش کن و صبر کن. خط دستی فقط اگر خودکار نشد، در تنظیماتش.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("tor_webtunnel", "تور + WebTunnel", "Tor + WebTunnel", "WT", 0xFF26A69A, Kind.AETHER,
            "تور از راه WebTunnel: ترافیک دقیقاً شبیه بازدید یک سایت HTTPS معمولی است و برای فیلترینگ سخت ساخته شده. رایگان و بدون حساب است؛ خط پلش خودش خودکار از سرویس پل تور (Moat) گرفته می‌شود و لازم نیست چیزی بچسبانی. اگر خودکار نشد، راه دستی در تنظیماتش هست (@GetBridgesBot). موتور lyrebird داخل برنامه است.",
            "aether", "tor_wg",
            guideFa = "خط پل نمی‌خواهد؛ برنامه خودش خودکار می‌گیرد. فقط روشنش کن. خط دستی فقط اگر خودکار نشد: @GetBridgesBot و /webtunnel، بعد در تنظیمات همین کارت بچسبان. خط پل را به کسی نده.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("tor_dnstt", "تور + DNSTT", "Tor + DNSTT", "DNS", 0xFF8E24AA, Kind.AETHER,
            "تور از راه تونل DNS (dnstt): وقتی تقریباً همه‌چیز بسته است، ترافیک تور داخل پرسش‌های DNS رد می‌شود و به پل‌های عمومی منتشرشده برای ایران می‌رسد. رایگان، بدون حساب و بدون کانفیگ است؛ موتور dnstt داخل برنامه است. خیلی کند و فقط اضطراری است؛ کشور خروج همان کشور خروجی واقعی تور است و از قبل قول داده نمی‌شود.",
            "aether", "tor_wg",
            guideFa = "خط پل نمی‌خواهد؛ برنامه خودش خودکار می‌گیرد. فقط روشنش کن و چند دقیقه صبر کن؛ resolverها هم خودکار تست می‌شوند. خیلی کند و فقط اضطراری است.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("tor_obfs4", "تور + obfs4", "Tor + obfs4", "OB", 0xFF5E35B1, Kind.AETHER,
            "تور از راه پل obfs4: ترافیک شبیه دادهٔ تصادفی است و فیلتر سخت‌تر پیدایش می‌کند. رایگان و بدون حساب است؛ خط پل خودش خودکار از سرویس پل تور (Moat) گرفته می‌شود. موتور lyrebird داخل برنامه است.",
            "aether", "tor_wg",
            guideFa = "خط پل نمی‌خواهد؛ برنامه خودش خودکار می‌گیرد. فقط روشنش کن. خط دستی فقط اگر خودکار نشد، در تنظیماتش.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("tor_meek", "تور + meek", "Tor + meek", "MK", 0xFF00897B, Kind.AETHER,
            "تور از راه meek: ترافیک از داخل یک CDN بزرگ رد می‌شود و شبیه بازدید سایت معمولی است. رایگان و بدون حساب است؛ خط پل خودش خودکار از سرویس پل تور گرفته می‌شود. کند است؛ برای وقتی که بقیه بسته‌اند. موتور lyrebird داخل برنامه است.",
            "aether", "tor_wg",
            guideFa = "خط پل نمی‌خواهد؛ برنامه خودش خودکار می‌گیرد. فقط روشنش کن و صبر کن. خط دستی فقط اگر خودکار نشد: @GetBridgesBot و /meek. کند است.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("tor_conjure", "تور + Conjure (آزمایشی)", "Tor + Conjure (experimental)", "CJ", 0xFFAB47BC, Kind.AETHER,
            "تور از راه Conjure: پروکسی خیالی داخل شبکهٔ ارائه‌دهنده‌های اینترنت همکار ساخته می‌شود. رایگان و بدون حساب است و موتور و پل عمومی‌اش داخل برنامه است، ولی خود تیم تور می‌گوید هنوز آزمایشی و کم‌ظرفیت است، ثبت‌نامش ممکن است روی این اینترنت جواب ندهد و وصل نشود؛ روی آن حساب نکن.",
            "aether", "tor_wg",
            guideFa = "خط پل نمی‌خواهد؛ برنامه خودش خودکار می‌گیرد. فقط روشنش کن و صبر کن. آزمایشی است؛ اگر وصل نشد WebTunnel را بزن.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        // --- separate protocols: manual Aether config / Aethon configs ---
        MethodDef("aether_manual", "ساخت کانفیگ Aether", "Aether Manual Config", "Æ", 0xFF73CE3B, Kind.AETHER,
            "بخش مستقل ساخت دستی کانفیگ Aether مثل PattNG: پروتکل، اسکن، مبهم‌سازی، سایفون/تور، نشانی و پورت، اسکن سرور و کلید تازهٔ WARP؛ با همان کانفیگ وصل می‌شود.", "aether_manual", "manual",
            guideFa = "برای کاربر حرفه‌ای: یک بار کانفیگ خوب بساز، اسکن کن، ذخیره کن و بعد همیشه با همان وصل شو. هر کانفیگ ساخته‌شده ذخیره و ماندگار می‌ماند.",
            group = "aether_manual", hasConfig = true, hasSettings = true, countries = true),
        // --- Xray protocol: pool + user configs + direct/fragment ---
        MethodDef("free", "کانفیگ رایگان", "Free Configs", "☁", 0xFFCE3B9D, Kind.POOL,
            "کانفیگ‌های رایگان عمومی را می‌گیرد، واقعی تست می‌کند و سریع‌ترین سالم را وصل می‌کند. صاحب سرور ناشناس است؛ برای کار حساس استفاده نکن.", "free",
            guideFa = "برای کار عادی خوب است؛ صاحب سرور ناشناس است، برای بانک و حساب حساس استفاده نکن. اسم کشور داخل کانفیگ همیشه راست نیست.",
            group = "free", hasConfig = false, hasSettings = true, countries = true),
        // v6.13.58 (akma: "where is Outline?"): own prominent card
        // right after Free Configs, NOT hidden in v2kurd, named in
        // both scripts so it is findable in the Protocols list.
        MethodDef("outline", "Outline اوتلاین", "Outline", "◍", 0xFFCEA93B, Kind.XRAY,
            "اوتلاین (Outline) با کلید ss:// وصل می‌شود (همان شادوساکس، موتور Xray). کلید رایگان تست‌شده داخل تنظیمات همین کارت است: «گرفتن Outline رایگان» را بزن، سالم‌ترین کلید خودش انتخاب می‌شود؛ یا کلید خودت را بچسبان. صاحب کلید رایگان ناشناس است؛ برای کار حساس استفاده نکن.", "outline",
            guideFa = "1) تنظیمات همین کارت «Outline اوتلاین» را باز کن. 2) «گرفتن Outline رایگان» را بزن تا کلیدهای رایگان با ترافیک واقعی تست و سریع‌ترین انتخاب شود؛ یا کلید ss:// خودت را بچسبان. 3) برگرد صفحهٔ اصلی و وصل شو. کلید را مثل رمز نگه دار و به کسی نده.",
            group = "outline", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("residential", "Residential اضطراری", "Residential Emergency", "R", 0xFFFF9800, Kind.XRAY,
            "آی‌پی‌ت لو می‌ره", "residential",
            guideFa = "آی‌پی‌ت لو می‌ره",
            group = "residential", hasConfig = false, hasSettings = true, countries = false),
        // v6.3.0: every config-needing protocol lives inside v2kurd
        // (see V2KurdHiddenIds); their defs stay for engine routing and
        // migration of already-saved config_<id> values, but they have
        // no separate card any more.
        MethodDef("v2kurd", "v2kurd", "v2kurd", "V2", 0xFF7C4DFF, Kind.XRAY,
            "کلاینت کانفیگ مثل V2Ray و V2Box: همهٔ کانفیگ‌هایت اینجاست؛ لینک، اشتراک، فایل یا متن را وارد کن، پینگ بگیر، مرتب کن و با بهترین وصل شو. همهٔ پروتکل‌های کانفیگی برنامه داخل همین بخش‌اند.",
            "v2kurd",
            guideFa = "با دکمهٔ افزودن کانفیگ یا اشتراک را وارد کن، پینگ را بزن تا سالم‌ها معلوم شوند، روی یک کانفیگ بزن تا انتخاب شود و بعد دکمهٔ پایین را بزن.",
            group = "v2kurd", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("studio", "کانفیگ استدیو", "Config Studio", "✎", 0xFF3BC8CE, Kind.XRAY,
            "کانفیگ خودت را بساز یا لینک vless/vmess/trojan/ss را وارد کن؛ با هستهٔ Xray وصل می‌شود.", "studio",
            guideFa = "لینک را کامل بچسبان و وصل شو؛ اگر خطا داد، لینک را از منبع دوباره کپی کن. کشور همان کشور سرور کانفیگ است.",
            group = "studio", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("private", "بخش اختصاصی", "Private", "🔒", 0xFF7E3BCE, Kind.XRAY,
            "اشتراک یا کانفیگ اختصاصی خودت را اینجا بگذار؛ فقط مال خودت است و جایی فرستاده نمی‌شود.", "private",
            guideFa = "کانفیگ خریداری یا شخصی‌ات را اینجا بگذار، نه در کانفیگ رایگان؛ فقط روی گوشی خودت می‌ماند.",
            group = "private", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("iran_config", "کانفیگ ایران", "Iran Config", "🇮🇷", 0xFF3BCE53, Kind.DIRECT,
            "بدون سرور واسط: تکه‌تکه‌کردن واقعی ClientHello در Xray + DNS ضدتحریم. آی‌پی ایران می‌ماند؛ فقط برای دورزدن فیلتر SNI و تحریم DNS است، فیلترشکن کامل نیست.", "iran_config",
            guideFa = "برای سایت تحریمی یا فیلتر SNI سبک؛ آی‌پی ایران می‌ماند و برای سایت فیلترشدهٔ واقعی جواب نمی‌دهد.",
            group = "iran_config", hasConfig = false, hasSettings = true, countries = false),
        // --- sing-box protocol ---
        MethodDef("singbox", "sing-box", "sing-box", "SB", 0xFFA4CE3B, Kind.XRAY,
            "هستهٔ sing-box: کانفیگ TUIC و AnyTLS و Hysteria2 و ShadowTLS و NaiveProxy و بقیهٔ پروتکل‌ها را اینجا بگذار.", "singbox", engine = "singbox",
            guideFa = "کانفیگی که Xray نمی‌فهمد (TUIC و AnyTLS و Hysteria2 کامل) را اینجا بگذار؛ کشور همان کشور سرور کانفیگ است.",
            group = "singbox", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("hysteria2", "Hysteria2", "Hysteria2", "H2", 0xFFCE3BCE, Kind.XRAY,
            "پروتکل روی QUIC برای شبکه‌های پراتلاف؛ کنترل ازدحام تهاجمی سرعت را نگه می‌دارد و Salamander بسته‌ها را مبهم می‌کند. لینک hysteria2:// را وارد کن؛ با هستهٔ sing-box وصل می‌شود و UDP لازم دارد.", "hysteria2", engine = "singbox",
            guideFa = "روی اینترنت ضعیف و پرقطعی عالی است؛ اگر UDP بسته است اصلاً وصل نمی‌شود. کشور همان کشور سرور کانفیگ است.",
            group = "hysteria2", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("tuic", "TUIC", "TUIC", "T", 0xFF3BCEA3, Kind.XRAY,
            "پروتکل QUIC سبک با UUID و رمز؛ TCP و UDP را رد می‌کند و مبهم‌سازی داخلی ندارد. لینک tuic:// را وارد کن؛ با هستهٔ sing-box وصل می‌شود.", "tuic", engine = "singbox",
            guideFa = "مثل Hysteria2 ولی آرام‌تر؛ برای بازی روی UDP خوب است. کشور همان کشور سرور کانفیگ است.",
            group = "tuic", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("shadowtls", "ShadowTLS", "ShadowTLS", "ST", 0xFFCE783B, Kind.XRAY,
            "ترافیک را داخل دست‌دهی واقعی TLS یک سایت واقعی پنهان می‌کند تا فیلتر فقط همان سایت را ببیند؛ خودش رمزنگاری ندارد و باید روی یک پروکسی (مثل شادوساکس) سوار شود. لینک یا مشخصات سرور ShadowTLS خودت را وارد کن؛ با هستهٔ sing-box وصل می‌شود.", "shadowtls", engine = "singbox",
            guideFa = "مشخصات سرور ShadowTLS خودت (نشانی، رمز، نسخه و سایت پوششی SNI) را وارد کن و وصل شو؛ کشور همان کشور سرور کانفیگ است. اگر سایت پوششی عوض شود یا سرور درست تنظیم نشده باشد وصل نمی‌شود.",
            group = "shadowtls", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("naiveproxy", "NaiveProxy", "NaiveProxy", "N", 0xFF4D3BCE, Kind.XRAY,
            "پروکسی روی HTTP/2 و HTTP/3 با همان موتور شبکهٔ کروم (Cronet)؛ از بیرون دقیقاً شبیه ترافیک عادی مرورگر است و اثر انگشت پروکسی ندارد. لینک naive+https یا مشخصات سرور Naive خودت را وارد کن؛ با هستهٔ sing-box وصل می‌شود.", "naiveproxy", engine = "singbox",
            guideFa = "لینک سرور Naive خودت را وارد کن و وصل شو؛ کشور همان کشور سرور کانفیگ است. سرور باید گواهی معتبر و دامنهٔ واقعی داشته باشد.",
            group = "naiveproxy", hasConfig = true, hasSettings = true, countries = true),
        // --- DNS protocol (DNS-only, IP stays Iranian) ---
        // v6.8.6 (akma): anti-sanction DNS merged INTO DNS changer;
        // no separate dns_sanction card. Its presets (Shecan etc.)
        // live in the changer list, plus named saved DNS entries.
        MethodDef("dns_changer", "DNS چنجر", "DNS Changer", "DC", 0xFF9C3BCE, Kind.DNS,
            "فقط سرور DNS گوشی عوض می‌شود؛ DNSهای ضدتحریم (مثل شکن) و عمومی داخل لیستش هست و DNS خودت را هم با اسم ثبت می‌کنی. ترافیک از سرور دوردست نمی‌رود، آی‌پی عوض نمی‌شود و سایت فیلترشده باز نمی‌شود.", "dns_changer",
            guideFa = "از لیست یک DNS انتخاب کن یا با «ثبت DNS» اسم و DNS بالا و پایین خودت را ذخیره کن، تست بگیر و وصل شو. برای سایت تحریمی ضدتحریم‌ها را بزن؛ آی‌پی عوض نمی‌شود.",
            group = "dns_changer", hasConfig = false, hasSettings = true, countries = false),
        // v6.14.36 (akma): real DNSCrypt (dnscrypt-proxy, ISC),
        // DNSCrypt protocol only — DoH/ODoH off in generated config.
        MethodDef("dnscrypt", "DNSCrypt", "DNSCrypt", "DCr", 0xFF7B3BCE, Kind.DNS,
            "پروتکل واقعی DNSCrypt با موتور dnscrypt-proxy: پرسش‌های DNS رمزنگاری و امضاشده به سرور DNSCrypt می‌روند تا فیلتر DNS و جعل جواب سخت شود. رایگان و بدون حساب است. فقط DNS عوض می‌شود؛ آی‌پی عوض نمی‌شود و سایت فیلترشده باز نمی‌شود.",
            "dnscrypt", engine = "dnscrypt",
            guideFa = "1) در تنظیماتش سرور را روی «خودکار (بهترین)» بگذار یا یک سرور انتخاب کن. 2) برگرد صفحهٔ اصلی و وصل شو؛ اولین بار لیست سرورها گرفته می‌شود و کمی طول می‌کشد. 3) آی‌پی عوض نمی‌شود؛ فقط DNS رمزنگاری می‌شود.",
            group = "dnscrypt", hasConfig = false, hasSettings = true, countries = false),
        // v6.14.75: CottenDNS real DNS tunnel (MIT engine).
        // Connected weak on Akam phone via Dr.Net dedicated
        // servers in national internet; we bundle NO third-party
        // servers/keys — user's own domain+key only, honest.
        MethodDef("cotten_dns", "تونل DNS (کتون)", "DNS Tunnel (Cotten)", "CT", 0xFF8B3BCE, Kind.XRAY,
            "تونل واقعی DNS با موتور CottenDNS (متن‌باز MIT): ترافیک داخل پرسش‌های DNS از رزولورها به سرور تونل می‌رود؛ برای اینترنت ملی و فیلترینگ شدید ساخته شده و کند است. سرور رایگان عمومی ندارد: دامنه و کلید سرور خودت لازم است؛ سرور اختصاصی هیچ برنامه دیگری داخلش نیست و جعل نمی‌شود.",
            "cotten_dns", engine = "cotten",
            guideFa = "1) در تنظیماتش دامنه تونل و کلید سرورت را بزن، یا لینک cotten:// را بچسبان. 2) حالت را روی خودکار بگذار. 3) وصل شو و چند دقیقه صبر کن؛ تونل DNS کند است و تلگرام/متن زودتر از ویدیو می‌آید.",
            group = "cotten_dns", hasConfig = true, hasSettings = true, countries = false),
        // --- special modes (aether presets) ---
        MethodDef("ai", "مخصوص AI", "AI Mode", "AI", 0xFF3BCE72, Kind.AI,
            "برای ChatGPT و Gemini و بقیهٔ هوش مصنوعی‌ها. پیش‌فرض با سایفون از آمریکا خارج می‌شود؛ اگر راه دیگری انتخاب کنی کشور خروجی دست ما نیست.", "ai",
            guideFa = "روشنش کن، صبر کن خروجی آمریکا اثبات شود، بعد برنامهٔ AI را باز کن؛ اگر باز خطای کشور داد کوکی و کش برنامهٔ AI را پاک کن.",
            group = "ai", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("game", "گیم بوستر", "Game Booster", "🎮", 0xFFCE473B, Kind.GAME,
            "پابجی و بازی آنلاین: کشور مستقیم کم‌پینگ (آلمان و کشورهای نزدیک) با MASQUE H3 و UDP مستقیم؛ شروع از سایفون همان کشور و بعد مستقیم. ترکیه رایگان و واقعی با این هسته‌ها نیست و جعل نمی‌شود. خروجی ایران قبول نمی‌شود و کشور با خروجی واقعی اثبات می‌شود.", "game",
            guideFa = "اول بوستر را وصل کن، بعد بازی را باز کن و پینگ داخل بازی را ببین؛ اگر بدتر شد قطعش کن. تور و سایفون برای بازی نیستند.",
            group = "game", hasConfig = false, hasSettings = true, countries = true),
        // --- restored in v6.2.0: each its own separate protocol ---
        MethodDef("lantern", "لنترن", "Lantern", "La", 0xFF3B5ACE, Kind.XRAY,
            "موتور واقعی لنترن (Radiance) داخل برنامه است و بدون حساب با سرورهای رایگان خودش وصل می‌شود؛ کشور خروجی را خودش انتخاب می‌کند و در نسخهٔ رایگان انتخاب کشور نیست. اگر سرورش به این برنامه سرویس ندهد، صادقانه خطا می‌دهد.",
            "lantern", engine = "lantern",
            guideFa = "فقط روشنش کن و صبر کن وصل شود؛ حساب و کانفیگ نمی‌خواهد. اولین اتصال ممکن است طول بکشد. کشور را خودش انتخاب می‌کند.",
            group = "lantern", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("geph", "گف", "Geph", "Ge", 0xFF85CE3B, Kind.XRAY,
            "موتور واقعی گف داخل برنامه است. در تنظیماتش دکمهٔ «ساخت حساب رایگان گف» را بزن؛ حساب رایگان خودت ساخته می‌شود و کلید لازم نیست. اگر حساب داری، کلیدش را هم می‌توانی بچسبانی.",
            "geph", engine = "geph",
            guideFa = "1) برنامهٔ رسمی گف را نصب کن و حساب رایگان بساز (ایمیل نمی‌خواهد). 2) کلید حساب را از همان برنامه کپی کن. 3) اینجا بچسبان و وصل شو. کلید را نگه دار؛ گم شود حساب گم می‌شود.",
            group = "geph", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("freesocks", "FreeSocks", "FreeSocks", "FS", 0xFF00ACC1, Kind.XRAY,
            "سرویس رایگان ضدفیلتر: حساب رایگان بدون ایمیل و کارت، کلید اتصال و کانفیگ VLESS. حجم رایگان ماهی حدود 50 گیگ است و خروجی رایگانش آمریکاست؛ کشور انتخاب نمی‌شود و خروجی واقعی بعد از اتصال نشان داده می‌شود.",
            "freesocks", engine = "xray",
            guideFa = "1) دکمهٔ «ساخت حساب رایگان» را بزن؛ صفحهٔ رسمی FreeSocks باز می‌شود و بررسی انسانی را همان‌جا رد کن. 2) شمارهٔ حساب 32 رقمی و کلید/لینک اشتراک را کپی کن. 3) برگرد و اینجا بچسبان تا کانفیگ‌ها گرفته شوند. 4) برگرد صفحهٔ اصلی و وصل شو. شمارهٔ حساب و کلید را به هیچ‌کس نده.",
            group = "freesocks", hasConfig = false, hasSettings = true, countries = false),
        // v6.13.6 (akma, from Bridge-app review): Opera + VeePN free
        // networks, guest sign-in automatic, no account/card. Own
        // code (FreeProxy.kt); unofficial use, may be closed by the
        // service. HTTPS CONNECT proxies on bundled sing-box.
        MethodDef("opera", "اپرا", "Opera", "O", 0xFFCE3B3B, Kind.XRAY,
            "فیلترشکن رایگان داخل مرورگر اپرا، بدون حساب و کانفیگ: برنامه خودش مهمان می‌سازد و به سرورهای رایگان اپرا وصل می‌شود. منطقهٔ خروجی (اروپا/آمریکا/آسیا) در تنظیماتش است و کشور واقعی بعد از اتصال اثبات می‌شود. استفادهٔ غیررسمی است و ممکن است اپرا یک روز جلویش را بگیرد.",
            "opera", engine = "singbox",
            guideFa = "فقط روشنش کن و صبر کن؛ حساب و کانفیگ نمی‌خواهد. اگر منطقهٔ خاصی می‌خواهی در تنظیماتش اروپا، آمریکا یا آسیا را انتخاب کن. فقط TCP رد می‌کند؛ بازی و تماس روی آن خوب نیست.",
            group = "opera", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("veepn", "VeePN", "VeePN", "Ve", 0xFF3BCE8B, Kind.XRAY,
            "شبکهٔ رایگان افزونهٔ مرورگر VeePN، بدون حساب و کانفیگ: برنامه خودش مهمان می‌سازد و فقط به مکان‌های رایگانش وصل می‌شود. مکان خروجی در تنظیماتش است و کشور واقعی بعد از اتصال اثبات می‌شود. استفادهٔ غیررسمی است و ممکن است VeePN یک روز جلویش را بگیرد.",
            "veepn", engine = "singbox",
            guideFa = "فقط روشنش کن و صبر کن؛ حساب و کانفیگ نمی‌خواهد. مکان را در تنظیماتش عوض کن یا روی خودکار بگذار تا بهترین مکان رایگان انتخاب شود. فقط TCP رد می‌کند؛ بازی و تماس روی آن خوب نیست.",
            group = "veepn", hasConfig = false, hasSettings = true, countries = true),
        // v6.13.37 (akma): Firefox/Mozilla free VPN. NOT no-account:
        // Mozilla IP Protection needs a free Mozilla account
        // (50 GB/month). Arman core (GPL-3.0) runs unmodified as a
        // separate process, like Bridge does; own UI/service code.
        MethodDef("firefox", "فایرفاکس", "Firefox", "Fx", 0xFFCE6B3B, Kind.XRAY,
            "فیلترشکن رایگان موزیلا (Firefox) با حساب رایگان موزیلا: ماهی 50 گیگ، بدون کارت. اول در تنظیماتش ایمیل و رمز حساب موزیلایت را وارد کن؛ ورود از داخل یک تونل خارجی انجام می‌شود چون موزیلا آی‌پی ایران را قبول نمی‌کند و کشور واقعی بعد از اتصال اثبات می‌شود. استفادهٔ غیررسمی است و ممکن است موزیلا یک روز جلویش را بگیرد.",
            "firefox", engine = "firefox",
            guideFa = "1) اگر حساب موزیلا نداری با دکمهٔ «ساخت حساب رایگان موزیلا» بساز (ایمیل و رمز، کارت نمی‌خواهد). 2) ایمیل و رمز را در تنظیمات فایرفاکس وارد و ذخیره کن. 3) برگرد صفحهٔ اصلی و وصل شو؛ اگر کد ایمیل یا کد تأیید خواست، کد را در همان تنظیمات وارد کن و دوباره وصل شو. کپچا هیچ‌وقت نشان داده نمی‌شود: اگر موزیلا روی یک خروجی کپچا بخواهد، برنامه خودش خروجی تمیز بعدی را امتحان می‌کند. رمزت فقط روی گوشی خودت و رمزنگاری‌شده می‌ماند.",
            group = "firefox", hasConfig = false, hasSettings = true, countries = true),
        // v6.13.40 (akma): VPN Gate free volunteer OpenVPN servers,
        // official list, no account. Country = real server country.
        MethodDef("vpngate", "VPN Gate", "VPN Gate", "VG", 0xFF3BCEC1, Kind.XRAY,
            "سرورهای رایگان داوطلبانهٔ VPN Gate (ژاپن، کره و چند کشور دیگر) بدون حساب و کانفیگ: برنامه لیست رسمی را می‌گیرد و بهترین سرور را با موتور OpenVPN وصل می‌کند. کشور همان کشور واقعی سرور است و بعد از اتصال اثبات می‌شود. سرورها مال داوطلب‌ها هستند؛ برای کار حساس استفاده نکن.",
            "vpngate", engine = "singbox",
            guideFa = "فقط روشنش کن؛ لیست رسمی سرورها گرفته می‌شود و بهترین سرور امتحان می‌شود. اگر کشور خاصی می‌خواهی در تنظیماتش انتخاب کن؛ فقط کشورهایی که سرور دارند قبول می‌شوند.",
            group = "vpngate", hasConfig = false, hasSettings = true, countries = true),
        // URnetwork (akma): official SDK (MPL-2.0), instant account
        // with no email/card, exit = member devices in the chosen
        // country. Sharing/provide is OFF and locked in our build:
        // this phone never exits other people's traffic.
        MethodDef("gatepro", "Gate Pro", "Gate Pro", "GP", 0xFF3BCEC1, Kind.XRAY,
            "لیست رله‌های داوطلبانهٔ VPN Gate با موتور داخل برنامه (بدون دانلود موتور): کشور انتخاب، تست سرعت، سرور بعدی خودکار و حافظهٔ بهترین روی هر شبکه. صاحب سرور داوطلب و ناشناس؛ برای کار حساس نه.",
            "gatepro", engine = "singbox",
            guideFa = "1) در تنظیمات Gate Pro کشور را انتخاب کن. 2) وصل شو؛ سرورها تست و بهترین وصل می‌شود، خراب شد بعدی. روی هر شبکه بهترین یادش می‌ماند.",
            group = "gatepro", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("argo", "Argo", "Argo", "Ar", 0xFF888888, Kind.INFO,
            "Argo رایگان قانونی بدون سرور خودش نیست: سرور و کلیدش مال سرویس خودش است و استفاده از آن در برنامهٔ دیگر طبق قوانینش ممنوع است. برای همین اینجا فقط توضیح است و اتصال جعلی ساخته نمی‌شود. به‌جایش مامی، جامپینگ یا کانفیگ رایگان را بزن.", "argo",
            guideFa = "Argo را نمی‌شود قانونی و رایگان داخل برنامهٔ ما آورد؛ مامی یا جامپینگ را بزن.",
            group = "argo", hasConfig = false, hasSettings = false, countries = false),
        MethodDef("urnetwork", "URnetwork", "URnetwork", "UR", 0xFF3BCE72, Kind.XRAY,
            "شبکهٔ همتا‌به‌همتای URnetwork با SDK رسمی: حساب فوری بدون ایمیل و کارت داخل تنظیمات همین کارت ساخته می‌شود، خروجی دستگاه اعضای شبکه در کشور انتخابی توست (آی‌پی مسکونی) و سهمیهٔ رایگان روزانه دارد. اشتراک‌گذاری اینترنت تو خاموش و قفل است؛ گوشی تو خروجی دیگران نمی‌شود.",
            "urnetwork", engine = "urnetwork",
            guideFa = "1) تنظیمات همین کارت را باز کن و تیک قوانین را بزن. 2) «ساخت حساب فوری» را بزن؛ عبارت بازیابی فقط یک بار نشان داده می‌شود، کپی و جای امن نگهش دار. 3) کشور را انتخاب کن یا روی خودکار بگذار. 4) برگرد صفحهٔ اصلی و وصل شو. اگر کشوری ارائه‌دهندهٔ آنلاین نداشت، کشور نزدیک یا خودکار را بزن.",
            group = "urnetwork", hasConfig = false, hasSettings = true, countries = true),
        // v6.14.36 (akma): I2P experimental, real i2pd router
        // (Purple I2P, BSD-3). Internal .i2p network mainly; no
        // clearnet exit is promised or faked.
        MethodDef("i2p", "I2P (آزمایشی)", "I2P (experimental)", "I2P", 0xFF3BCEA8, Kind.XRAY,
            "شبکهٔ واقعی I2P با موتور i2pd، رایگان و بدون حساب و کانفیگ. آزمایشی و خیلی کند است و بیشتر برای سایت‌های داخلی ‎.i2p‎ است؛ اینترنت عادی از آن قول داده نمی‌شود و کشور/خروجی جعلی ندارد. وصل‌شدن اول چند دقیقه طول می‌کشد.",
            "i2p", engine = "i2p",
            guideFa = "1) وصل شو و چند دقیقه صبر کن تا روتر I2P به شبکه وصل شود. 2) سایت‌های ‎.i2p‎ از مرورگر باز می‌شوند؛ سایت عادی ممکن است باز نشود، این طبیعی است. 3) اگر وصل نشد لاگ همین کارت علت را می‌گوید.",
            group = "i2p", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("openvpn", "OpenVPN", "OpenVPN", "OV", 0xFF3BCEC1, Kind.XRAY,
            "پروفایل .ovpn خودت (سرور، گواهی و کلید داخل همان فایل) را وارد کن؛ موتور واقعی OpenVPN داخل برنامه است (endpoint رسمی sing-box) و با همان وصل می‌شود. سرور رایگان آماده ندارد.", "openvpn", engine = "singbox",
            guideFa = "متن کامل فایل .ovpn را بچسبان و وصل شو؛ اگر نام کاربری و رمز جدا دارد دو خط username= و password= را هم به همان متن اضافه کن. کشور همان کشور سرور پروفایل است.",
            group = "openvpn", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("amneziawg", "AmneziaWG", "AmneziaWG", "AW", 0xFF6B3BCE, Kind.XRAY,
            "موتور واقعی AmneziaWG داخل برنامه است. سرور رایگان عمومی AmneziaWG در دنیا نیست (این پروتکل سرور شخصی می‌خواهد)، پس رایگان داخل خودش ساخته می‌شود: چند کانفیگ خودکار WARP با مبهم‌سازی AmneziaWG، هنگام اتصال یکی‌یکی با ترافیک واقعی تست می‌شوند. کانفیگ .conf خودت با پارامترهای مبهم‌سازی (Jc و Jmin و Jmax و S1 تا S4 و H1 تا H4) هم قابل ثبت است.", "amneziawg", engine = "awg",
            guideFa = "1) بدون کانفیگ هم وصل شو: کانفیگ‌های رایگان WARP-AWG خودکار ساخته و یکی‌یکی تست می‌شوند؛ یا در همین صفحه «گرفتن Amnezia رایگان» را بزن. 2) کانفیگ .conf خودت را کامل و بدون حذف خط‌های مبهم‌سازی بچسبان و ثبت کن؛ آن‌وقت همان استفاده می‌شود. 3) اگر هندشیک جواب نداد، مجموعهٔ رایگان تازه بساز یا کانفیگ تازه از سرورت بگیر. کشور، کشور واقعی خروجی بعد از اتصال است.",
            group = "amneziawg", hasConfig = true, hasSettings = false, countries = true),
        // v6.8.7 (akma): own WireGuard config card, like the
        // official WireGuard app. Distinct from the WARP WireGuard
        // card above (that one needs no config).
        MethodDef("wireguard_own", "وایرگارد (کانفیگ خودم)",
            "WireGuard (my config)", "WG", 0xFFCE3B3B, Kind.XRAY,
            "کانفیگ وایرگارد خودت (فایل .conf) را وارد کن و وصل شو؛ مثل برنامهٔ رسمی وایرگارد. موتور واقعی وایرگارد داخل برنامه است. با کارت «وایرگارد» وارپ فرق دارد؛ آن یکی کانفیگ نمی‌خواهد، این یکی کانفیگ سرور خودت است.",
            "wireguard_own", engine = "singbox",
            guideFa = "کانفیگ را بچسبان، از فایل گوشی انتخاب کن، با QR از گالری بیاور یا با «ساخت کانفیگ» خودت بساز؛ اسم بگذار و ثبت کن، تست بگیر و وصل شو. کشور همان کشور سرور کانفیگ است.",
            group = "wireguard_own", hasConfig = true,
            hasSettings = false, countries = true),
        MethodDef("npv", "NPV Tunnel", "NPV Tunnel", "NP", 0xFFB6CE3B, Kind.XRAY,
            "کانفیگ NPV خودت (لینک vless/vmess/trojan/ss یا مشخصات سرور و پیلود) را وارد کن؛ با هستهٔ Xray وصل می‌شود. سرور آماده ندارد و کانفیگ مال خودت است.", "npv", engine = "xray",
            guideFa = "لینک یا مشخصات کانفیگ NPV را کامل بچسبان و وصل شو؛ کشور همان کشور سرور کانفیگ است.",
            group = "npv", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("fronting", "دامین فرانتینگ", "Domain Fronting", "Fr", 0xFFBB3BCE, Kind.XRAY,
            "کانفیگ فرانتینگ خودت (دامنهٔ جلویی CDN، هاست واقعی و مسیر WebSocket روی TLS) را وارد کن؛ با هستهٔ Xray وصل می‌شود تا فیلتر فقط دامنهٔ جلویی را ببیند.", "fronting", engine = "xray",
            guideFa = "دامنهٔ جلویی باید روی همان CDN سرورت باشد وگرنه وصل نمی‌شود؛ مشخصات را دقیق از کانفیگ سرورت کپی کن. کشور همان کشور سرور است.",
            group = "fronting", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("chisel", "Chisel", "Chisel", "Ch", 0xFF3B97CE, Kind.XRAY,
            "کانفیگ Chisel سرور خودت؛ داخل v2kurd استفاده می‌شود.", "chisel", engine = "chisel",
            guideFa = "سرور و نام کاربری و رمز را وارد کن:\nserver=https://example.com\nusername=user\npassword=pass",
            group = "chisel", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("telegram", "پروکسی تلگرام", "Telegram Proxy", "✈", 0xFFCE3B92, Kind.TOOL,
            "لینک MTProto پروکسی تلگرام (tg://proxy) را وارد کن؛ فقط خود تلگرام از پروکسی رد می‌شود و بقیهٔ گوشی و برنامه‌ها فیلترشکن نمی‌شوند.", "telegram",
            guideFa = "لینک tg://proxy را بچسبان و در تلگرام تأییدش کن؛ این روش فقط برای تلگرام است، نه کل گوشی.",
            group = "telegram", hasConfig = true, hasSettings = true, countries = false),
        MethodDef("telegram_local", "پروکسی تلگرام محلی", "Local Telegram Proxy", "✈", 0xFF2AABEE, Kind.TOOL,
            "پروکسی MTProto روی خود گوشی (127.0.0.1) با کد خودمان؛ کانال تبلیغاتی و پروکسی غریبه ندارد. فقط خود تلگرام از آن رد می‌شود، VPN کامل نیست و بقیهٔ برنامه‌ها فیلترشکن نمی‌شوند.",
            "telegram_local",
            guideFa = "1. روشنش کن.\n2. «باز کردن در تلگرام» را بزن و پروکسی را تأیید کن.\n3. برنامهٔ KURD VPN را نبند؛ پروکسی روی خود گوشی کار می‌کند.\nفقط تلگرام است، نه کل گوشی.",
            group = "telegram_local", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("brook", "بروک", "Brook", "Br", 0xFF3BBDCE, Kind.XRAY,
            "لینک brook:// یا مشخصات سرور Brook خودت (نشانی و رمز) را وارد کن؛ با هستهٔ Brook (libbrook.so) وصل می‌شود. شبکهٔ رایگان آماده ندارد و سرور مال خودت است.", "brook", engine = "brook",
            guideFa = "لینک brook:// را کامل بچسبان یا نشانی و رمز سرورت را وارد کن؛ کشور همان کشور سرور Brook توست.",
            group = "brook", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("wayout", "KURD BRIDGE", "KURD BRIDGE", "KB", 0xFF00BFA5, Kind.XRAY,
            "روش زنجیره‌ای با کد خودمان: اول با وارپ روی ماسک (HTTP/3 و HTTP/2) وارد می‌شود، لیست کانفیگ را از داخل همان تونل می‌گیرد، کانفیگ‌ها را واقعی تست می‌کند و اولی که جواب بده و کشورش اثبات شود خروجی می‌شود؛ خروجی مستقیم شماره‌گیری نمی‌شود. چند خروجی آمادهٔ جایگزین هم نگه می‌دارد.",
            "wayout", engine = "wayout",
            guideFa = "فقط روشنش کن؛ ورود با وارپ و خروجی با کانفیگ سالم خودش انجام می‌شود. اگر کشور انتخاب کنی فقط خروجی همان کشور قبول می‌شود. صاحب سرور کانفیگ ناشناس است؛ برای کار حساس استفاده نکن.",
            group = "wayout", hasConfig = false, hasSettings = true, countries = true),
        // v6.13.44 (akma item 11): WARP + free proxy chain for a
        // chosen country. Country proven by real exit trace;
        // free proxy owner unknown, red warning in settings.
        MethodDef("warp_country", "کشور دلخواه وارپ", "WARP Country", "WC", 0xFFCE5A3B, Kind.XRAY,
            "کشور خروجی را خودت انتخاب می‌کنی: اول وارپ وصل می‌شود، بعد یک پروکسی رایگان همان کشور پشتش زنجیره می‌شود و کشور با خروجی واقعی اثبات می‌شود. صاحب پروکسی رایگان ناشناس است و می‌تواند ترافیک رمزنشده را ببیند؛ برای بانک و کار حساس استفاده نکن.",
            "warp_country", engine = "singbox",
            guideFa = "1) در تنظیماتش کشور را انتخاب کن. 2) هشدار قرمز را بخوان. 3) از صفحه اصلی وصل شو؛ کشور فقط وقتی قبول می‌شود که خروجی واقعی همان کشور اثبات شود. برای کار حساس استفاده نکن.",
            group = "warp_country", hasConfig = false, hasSettings = true, countries = true),
        // v6.13.44 (akma): revive a dead config as its OWN card.
        MethodDef("revive", "زنده‌کردن کانفیگ", "Revive Config", "♻", 0xFF3BCE9C, Kind.XRAY,
            "کانفیگ مرده‌ات را بچسبان؛ برنامه نسخه‌های تعمیرشده می‌سازد (پورت جایگزین و آی‌پی تمیز با همان SNI)، همه را با ترافیک واقعی تست می‌کند و فقط نسخه‌ای که واقعاً جواب داد وصل می‌شود. اگر هیچ‌کدام جواب نداد، صادقانه می‌گوید نشد.",
            "revive", engine = "xray",
            guideFa = "1) در تنظیمات «زنده‌کردن کانفیگ» کانفیگ مرده را بچسبان. 2) دکمهٔ «زنده کن» را بزن. 3) نتیجه همان‌جا می‌آید؛ کانفیگ زنده را کپی کن یا به v2kurd اضافه کن.",
            group = "revive", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("sni_spoof", "SNI Spoofing", "SNI Spoofing", "SN", 0xFF3BCEC1, Kind.XRAY,
            "اسم سایتِ دیده‌شده توسط فیلتر (SNI) با یک اسم سالمِ پوششی عوض و دست‌دهی TLS تکه‌تکه می‌شود تا فیلتر اسم واقعی سرور را نبیند. کانفیگ CDN/Worker خودت (vless/vmess/trojan) و اسم پوششی را در تنظیماتش بگذار؛ سرور آماده ندارد و روی بعضی خط‌ها جواب نمی‌دهد.",
            "sni_spoof", engine = "xray",
            guideFa = "1) کانفیگ CDN خودت را در تنظیمات همین کارت بچسبان. 2) اسم پوششی سالم را انتخاب یا وارد کن. 3) برگرد صفحهٔ اصلی و وصل شو؛ اگر وصل نشد اسم پوششی یا کانفیگ را عوض کن.",
            group = "sni_spoof", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("clean_ip", "اسکن IP تمیز", "Clean IP Scan", "IP", 0xFFCE3B42, Kind.TOOL,
            "آی‌پی‌های تمیز کلادفلر را روی اینترنت خودت واقعی اسکن و رتبه‌بندی می‌کند (پینگ و سالم‌بودن) تا بهترین را در کانفیگ‌ها و Aether استفاده کنی؛ خودش تونل نیست و به‌تنهایی وصل نمی‌کند.", "clean_ip",
            guideFa = "اسکن را بزن و صبر کن تمام شود؛ آی‌پی‌های سالم با پینگ کمتر را بردار و در کانفیگ یا ساخت کانفیگ Aether بگذار.",
            group = "clean_ip", hasConfig = false, hasSettings = true, countries = false),
        // v6.14.36 (akma): per-app firewall. Real blackhole TUN
        // containing ONLY the blocked apps; everything else direct.
        MethodDef("firewall", "فایروال هر برنامه", "Per-app firewall", "FW", 0xFFCE3B5A, Kind.DIRECT,
            "اینترنت برنامه‌هایی که انتخاب می‌کنی کامل قطع می‌شود (همهٔ ترافیکشان داخل یک تونل مسدود می‌رود و دور ریخته می‌شود) و بقیهٔ گوشی مستقیم کار می‌کند. آی‌پی عوض نمی‌شود. وقتی یک پروتکل وصل است، فایروال جدا اعمال نمی‌شود؛ اندروید فقط یک تونل اجازه می‌دهد.",
            "firewall",
            guideFa = "1) در تنظیماتش برنامه‌هایی که اینترنتشان قطع شود را تیک بزن. 2) کلید فایروال را روشن کن یا از صفحهٔ اصلی وصل شو. 3) برای برگشت اینترنت آن برنامه‌ها فایروال را خاموش/قطع کن.",
            group = "firewall", hasConfig = false, hasSettings = true, countries = false),
    )

    /** Pure config/server-config protocols: no separate card, they live
     *  inside v2kurd (user instruction). Defs remain for engine routing
     *  and for migrating saved config_<id> values into the v2kurd list.
     *  Engine-needing (lantern, geph, openvpn, softether, amneziawg,
     *  trusttunnel) and account/email/Cloudflare
     *  (mullvad, urnetwork, zerotrust, mozilla,
     *  fenix) protocols are NOT here: restored as separate cards in
     *  v6.4.2 per user correction — he only moved config ones. */
    /** Exact duplicates inside Aether (v6.8.0): "psiphon" alone already
     *  falls back to Psiphon+WireGuard and "tor" alone to Tor+WireGuard,
     *  so psiphon_wg/tor_wg cards were the same connection twice (user
     *  saw two WireGuards). Defs stay for Aethon ready-configs, AI/game
     *  internal routes and saved selections; no duplicate card. */
    val aetherDuplicateIds: Set<String> = emptySet()

    val v2kurdHiddenIds: Set<String> = setOf(
        "studio", "private", "singbox", "hysteria2", "tuic",
        "shadowtls", "naiveproxy", "npv", "fronting",
        "brook", "chisel",
    )

    /** Parent protocols in display order: the Aether group plus every
     *  other protocol standing alone under its own id. */
    val groups: List<Pair<String, String>> =
        all.map { it.group to if (it.group == "aether") "Aether" else it.fa }
            .distinctBy { it.first }

    fun byGroup(group: String): List<MethodDef> = all.filter { it.group == group }

    fun byId(id: String): MethodDef = when (id) {
        // "aether" is the Aether group (Prefs maps a saved aethon_config
        // selection to it); its representative method is smart.
        "aether", "aethon_config" -> all.first { it.id == "smart" }
        // v6.8.6: dns_sanction merged into dns_changer.
        "dns_sanction" -> all.first { it.id == "dns_changer" }
        // v6.12.0 (akma): Proton/Windscribe/KURD TUNNEL deleted;
        // an old saved selection lands on WireGuard (my config) /
        // quick connect instead of stranding Home.
        "proton", "windscribe" -> all.first { it.id == "wireguard_own" }
        "kurd_tunnel" -> all.first { it.id == "quick" }
        // v6.13.38 (akma): all DNS tunnels deleted.
        "whitedns", "cottendns", "slipnet", "masterdns",
        "vaydns", "dnstt" -> all.first { it.id == "quick" }
        else -> all.firstOrNull { it.id == id } ?: run {
            // Unknown id is an explicit error, never a silent swap.
            LogStore.error("METHOD",
                "شناسهٔ پروتکل ناشناخته: $id — به‌جای آن چیزی وصل نمی‌شود")
            all.first { it.id == "quick" }
        }
    }

    /** Older name for [groups]; same list. */
    val categories = groups

    /** v6.13.0 (akma): only real self-connecting methods get a
     *  ping/test. Config clients, own-config and account-key
     *  methods, tools, DNS changer and Telegram proxy have no
     *  ping/test button and are excluded from test-all. */
    val testableIds: Set<String> = setOf(
        "quick", "scout", "flux", "jump", "mami", "mae", "smart", "masque", "wg", "wiw",
        "gool", "mim", "psiphon", "psiphon_wg", "psiphon_masque", "psiphon_beast",
        "tor", "tor_wg", "tor_masque", "tor_snowflake", "tor_webtunnel", "tor_dnstt", "tor_obfs4", "tor_meek", "tor_conjure",
        "free", "ai", "game", "lantern", "wayout", "opera", "veepn",
        // v6.13.41: Firefox (saved Mozilla account) and VPN Gate
        // (free volunteer list) are testable like Opera/VeePN.
        "firefox", "vpngate", "gatepro", "warp_country", "urnetwork",
        "geph", "freesocks", "dnscrypt", "i2p",
    )
    fun isTestable(id: String): Boolean = id in testableIds

    /** v6.13.41 Opera region -> real country set the exit must
     *  prove (region chosen in opera_region; blank = auto, no set).
     *  The exact country inside the region is the server's choice
     *  and is shown from the measured exit, never promised. */
    fun operaRegionCountries(region: String): Set<String> =
        when (region.trim().uppercase()) {
            "EU" -> setOf("AT", "BE", "BG", "HR", "CY", "CZ", "DK",
                "EE", "FI", "FR", "DE", "GR", "HU", "IE", "IT", "LV",
                "LT", "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI",
                "ES", "SE", "GB", "CH", "NO", "IS")
            "AM" -> setOf("US", "CA", "MX", "BR", "AR", "CL", "CO",
                "PE", "VE", "EC", "UY", "PY", "BO", "CR", "PA", "GT",
                "DO", "PR")
            "AS" -> setOf("JP", "KR", "SG", "HK", "TW", "IN", "ID",
                "MY", "TH", "VN", "PH", "AU", "NZ", "CN", "PK", "BD",
                "LK", "NP", "KH", "MM", "LA", "BN", "MO")
            else -> emptySet()
        }

    /** v6.13.41 VeePN region -> country code, from the free-location
     *  map the network itself announced (veepn_free_regions,
     *  "region=CC,..."). Blank when unmapped: no country promised. */
    fun veepnRegionCountry(region: String): String {
        val want = region.trim()
        if (want.isBlank()) return ""
        return Prefs.str("veepn_free_regions", "").split(",")
            .mapNotNull {
                val kv = it.split("=")
                if (kv.size == 2) kv[0].trim() to
                    kv[1].trim().uppercase() else null
            }.firstOrNull { it.first == want }?.second
            ?.takeIf { it.matches(Regex("^[A-Z]{2}$")) } ?: ""
    }

    /** Honest readiness label category for [id] (see [Readiness]). */
    fun readiness(id: String): Readiness = when (id) {
        // Aether family + pool/auto + presets + clean-IP scan:
        // self-connecting with bundled cores, nothing to paste.
        "quick", "scout", "flux", "jump", "mami", "mae", "free", "smart", "masque", "wg", "wiw",
        "gool", "mim", "psiphon", "psiphon_wg", "psiphon_masque", "psiphon_beast", "tor",
        "tor_wg", "tor_masque", "psiphon_gool", "tor_gool",
        "tor_snowflake", "tor_webtunnel", "tor_dnstt",
        "tor_obfs4", "tor_meek",
        "aether_manual", "ai", "game", "wayout",
        "clean_ip",
        // v6.6.0: real Radiance engine, free, no account.
        "lantern",
        // v6.13.6: Opera/VeePN guest sign-in, free, no account.
        "opera", "veepn",
        // v6.13.41: VPN Gate free volunteer list, no account.
        "vpngate", "gatepro", "warp_country",
        // URnetwork: instant account created in its own panel.
        "urnetwork", "i2p" -> Readiness.READY
        // Own config/link/server required, with a real engine in the
        // app that runs that config (Xray/sing-box/bundled Go cores).
        "v2kurd", "revive", "outline", "studio", "private", "singbox", "hysteria2", "tuic",
        "shadowtls", "naiveproxy", "npv", "fronting",
        "brook",
        // v6.5.0 real engines: AmneziaWG (libawg.so) and the sing-box
        // openvpn-client / sstp-client endpoints.
        "amneziawg", "openvpn", "wireguard_own",
        "telegram" -> Readiness.CONFIG
        "telegram_local" -> Readiness.READY
        // Account required (own account/key, entered in its panel):
        // never shown as ready/free or plain config.
        "freesocks", "firefox", "residential", "geph" ->
            Readiness.ACCOUNT
        // No engine for the named brand/protocol in the app (v6.2.2):
        // Lantern/Geph must NOT say "needs config" as if pasting a
        // config made Lantern/Geph itself work — their own engine and
        // servers are not in this app yet (see
        // LANTERN_GEPH_ENGINE_FA.md). Same for the rest here.
        "tor_conjure" -> Readiness.READY
        // Direct/DNS/SNI: real, but the exit IP stays Iranian.
        "iran_config",
        "dns_changer", "dnscrypt", "firewall" -> Readiness.IP_SAME
        else -> Readiness.CONFIG
    }
}
