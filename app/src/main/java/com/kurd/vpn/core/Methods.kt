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
 *             "brook" (libbrook.so), "cottendns" (libcottendns.so,
 *             also runs WhiteDNS profiles), "dnstt" (libdnstt.so,
 *             SlipNet). If that core is missing from the APK the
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
    val engine: String = "",    // "aether"|"xray"|"singbox"|"brook"|"cottendns"|"dnstt" ("" = by kind)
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
        MethodDef("tor", "تور", "Tor", "🧅", 0xFF3BCE84, Kind.AETHER,
            "تور تنها: اول مستقیم وصل می‌شود، اگر نشد خودکار از داخل وایرگارد وارپ می‌رود. کندتر ولی ناشناس‌تر؛ UDP بازی از تور رد نمی‌شود.", "aether", "tor_wg",
            guideFa = "برای ناشناسی بیشتر و کارهای سبک؛ برای دانلود و بازی نیست و کشور خروجی دست شبکهٔ تور است.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("tor_wg", "تور + وایرگارد", "Tor + WireGuard", "TW", 0xFFCE5A3B, Kind.AETHER,
            "تور داخل وایرگارد وارپ.", "aether", "tor_wg",
            guideFa = "تور داخل وایرگارد وارپ؛ وقتی UDP باز است. کشور خروجی انتخابی نیست.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("tor_masque", "تور + ماسک", "Tor + MASQUE", "TM", 0xFF3B48CE, Kind.AETHER,
            "تور داخل ماسک؛ وقتی UDP بسته است.", "aether", "tor_masque",
            guideFa = "تور داخل ماسک؛ وقتی UDP بسته است ولی تور می‌خواهی. کشور خروجی انتخابی نیست.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        // v6.7.0 Tor pluggable transports: honest Tor+PT cards (lyrebird
        // in the APK carries snowflake+webtunnel; conjure is NOT in
        // lyrebird and stays experimental/no-engine, never fake).
        MethodDef("tor_snowflake", "تور + Snowflake", "Tor + Snowflake", "❄", 0xFF4FC3F7, Kind.AETHER,
            "تور از راه Snowflake (پروکسی داوطلبانهٔ WebRTC، موتور lyrebird داخل برنامه). خط پل پیش‌فرض رسمی تور آماده است و در تنظیماتش می‌توانی عوضش کنی. کندتر از تور معمولی است و UDP بازی رد نمی‌شود.", "aether", "tor_wg",
            guideFa = "فقط روشنش کن و صبر کن؛ خط پل نمی‌خواهد. اگر وصل نشد، در تنظیماتش خط پل تازه بگذار.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("tor_webtunnel", "تور + WebTunnel", "Tor + WebTunnel", "WT", 0xFF26A69A, Kind.AETHER,
            "تور از راه WebTunnel (موتور lyrebird داخل برنامه)؛ ترافیک شبیه وب معمولی دیده می‌شود. خط پل WebTunnel لازم دارد: از bridges.torproject.org بگیر و در تنظیماتش بچسبان.", "aether", "tor_wg",
            guideFa = "اول خط پل webtunnel را در تنظیمات همین پروتکل بچسبان، بعد وصل شو. بدون خط پل وصل نمی‌شود و جعل هم نمی‌شود.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("tor_conjure", "تور + Conjure (آزمایشی)", "Tor + Conjure (experimental)", "CJ", 0xFFAB47BC, Kind.XRAY,
            "Conjure آزمایشی است و موتورش هنوز داخل برنامه نیست: در lyrebird نیست و به libConjure جدا + ثبت‌نام پل نیاز دارد؛ تا وقتی موتور واقعی‌اش نیاید اتصال جعلی ساخته نمی‌شود. خط پلت را در تنظیماتش نگه دار.", "tor_conjure", engine = "conjure",
            guideFa = "فعلاً وصل نمی‌شود؛ دلیل دقیق: موتور Conjure در lyrebird نیست و باینری جدا می‌خواهد. برای تورِ کارکردنی Snowflake یا WebTunnel را بزن.",
            group = "tor_conjure", hasConfig = false, hasSettings = true, countries = false),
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
        MethodDef("outline", "اوتلاین", "Outline", "◍", 0xFFCEA93B, Kind.XRAY,
            "کلید ss:// اوتلاین را وارد کن؛ همان شادوساکس است و با Xray وصل می‌شود.", "outline",
            guideFa = "کلید ss:// را بچسبان و وصل شو؛ کلید را مثل رمز نگه دار و به کسی نده.",
            group = "outline", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("private", "بخش اختصاصی", "Private", "🔒", 0xFF7E3BCE, Kind.XRAY,
            "اشتراک یا کانفیگ اختصاصی خودت را اینجا بگذار؛ فقط مال خودت است و جایی فرستاده نمی‌شود.", "private",
            guideFa = "کانفیگ خریداری یا شخصی‌ات را اینجا بگذار، نه در کانفیگ رایگان؛ فقط روی گوشی خودت می‌ماند.",
            group = "private", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("iran_config", "کانفیگ ایران", "Iran Config", "🇮🇷", 0xFF3BCE53, Kind.DIRECT,
            "بدون سرور واسط: تکه‌تکه‌کردن واقعی ClientHello در Xray + DNS ضدتحریم. آی‌پی ایران می‌ماند؛ فقط برای دورزدن فیلتر SNI و تحریم DNS است، فیلترشکن کامل نیست.", "iran_config",
            guideFa = "برای سایت تحریمی یا فیلتر SNI سبک؛ آی‌پی ایران می‌ماند و برای سایت فیلترشدهٔ واقعی جواب نمی‌دهد.",
            group = "iran_config", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("sni", "ضد فیلتر SNI", "Anti SNI", "SNI", 0xFFCE3B4E, Kind.DIRECT,
            "تکه‌تکه‌کردن واقعی ClientHello در هستهٔ Xray تا فیلتر اسم سایت را نبیند. سرور واسط ندارد و آی‌پی ایران می‌ماند.", "sni",
            guideFa = "وقتی سایت فقط با اسمش فیلتر شده و آی‌پی‌اش باز است؛ اگر وصل نشد اندازهٔ تکه را کوچک‌تر کن. آی‌پی ایران می‌ماند.",
            group = "sni", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("direct", "اتصال مستقیم", "Direct", "➔", 0xFF3B79CE, Kind.DIRECT,
            "مستقیم به خود سایت، بدون سرور، بدون تکه‌تکه‌کردن و بدون عوض‌شدن آی‌پی. فیلتر SNI را نمی‌شکند؛ فقط مسیر مستقیم داخل تونل است.", "direct",
            guideFa = "برای بانک و سایت داخلی که با VPN باز نمی‌شود؛ فیلتر SNI را نمی‌شکند و آی‌پی عوض نمی‌شود.",
            group = "direct", hasConfig = false, hasSettings = true, countries = false),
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
        // --- accounts: official WireGuard file of your own account ---
        MethodDef("proton", "پروتون", "Proton VPN", "Pr", 0xFF54CE3B, Kind.XRAY,
            "فایل وایرگارد رسمی حساب پروتونت (حتی رایگان) را وارد کن؛ با همان حساب خودت وصل می‌شود. ورود داخل برنامه انجام نمی‌شود تا رمزت دست هیچ برنامه‌ای نیفتد؛ صفحهٔ رسمی پروتون در مرورگر خودت باز می‌شود.", "proton",
            guideFa = "حساب رایگان بساز، فایل وایرگارد سرور دلخواه را از سایت رسمی پروتون بگیر و اینجا وارد کن؛ کشور همان سرور می‌شود.",
            group = "proton", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("windscribe", "وینداسکرایب", "Windscribe", "Ws", 0xFFCE3B7F, Kind.XRAY,
            "کانفیگ رسمی وینداسکرایب فقط برای حساب پولی داده می‌شود؛ فایلش را اینجا وارد کن.", "windscribe",
            guideFa = "رایگان را در اپ خودش استفاده کن؛ برای داخل این برنامه حساب پولی و فایل کانفیگ رسمی لازم است.",
            group = "windscribe", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("mullvad", "مولواد", "Mullvad", "Mu", 0xFF3BAACE, Kind.XRAY,
            "فایل وایرگارد رسمی حساب مولواد خودت را وارد کن؛ با همان حساب وصل می‌شود.", "mullvad",
            guideFa = "فایل وایرگارد سرور دلخواه را از حساب مولواد بگیر و اینجا وارد کن؛ کشور همان سرور می‌شود.",
            group = "mullvad", hasConfig = true, hasSettings = true, countries = true),
        // --- DNS protocol (DNS-only, IP stays Iranian) ---
        MethodDef("dns_sanction", "DNS تحریم", "Anti-Sanction DNS", "DS", 0xFFCEC73B, Kind.DNS,
            "فقط DNS عوض می‌شود (مثل شکن) تا تحریم آی‌پی دور زده شود؛ فیلترشکن نیست، ترافیک مستقیم می‌رود و رمز نمی‌شود. لیست DNS با پینگ زنده داخلش است.", "dns_sanction",
            guideFa = "برای سایت یا بازی تحریمی روشنش کن؛ اگر سایت فیلتر است این روش به‌تنهایی بازش نمی‌کند و آی‌پی عوض نمی‌شود.",
            group = "dns_sanction", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("dns_changer", "DNS چنجر", "DNS Changer", "DC", 0xFF9C3BCE, Kind.DNS,
            "فقط سرور DNS گوشی عوض می‌شود (DNS اول و دوم خودت، مثل کلادفلر یا گوگل)؛ ترافیک از سرور دوردست نمی‌رود، آی‌پی عوض نمی‌شود و سایت فیلترشده باز نمی‌شود.", "dns_changer",
            guideFa = "برای سرعت و پایداری DNS و ردکردن DNS خراب اپراتور؛ برای بازکردن سایت فیلترشده نیست.",
            group = "dns_changer", hasConfig = false, hasSettings = true, countries = false),
        // --- special modes (aether presets) ---
        MethodDef("ai", "مخصوص AI", "AI Mode", "AI", 0xFF3BCE72, Kind.AI,
            "برای ChatGPT و Gemini و بقیهٔ هوش مصنوعی‌ها. پیش‌فرض با سایفون از آمریکا خارج می‌شود؛ اگر راه دیگری انتخاب کنی کشور خروجی دست ما نیست.", "ai",
            guideFa = "روشنش کن، صبر کن خروجی آمریکا اثبات شود، بعد برنامهٔ AI را باز کن؛ اگر باز خطای کشور داد کوکی و کش برنامهٔ AI را پاک کن.",
            group = "ai", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("game", "گیم بوستر", "Game Booster", "🎮", 0xFFCE473B, Kind.GAME,
            "پابجی و بازی آنلاین: مسیر UDP کم‌تأخیر (وارپ) یا خروجی کشور گیمینگ با سایفون (آلمان و کشورهای نزدیک؛ سایفون ترکیه ندارد و ترکیه جعل نمی‌شود). خروجی ایران یا نامشخص قبول نمی‌شود و کشور انتخابی با خروجی واقعی اثبات می‌شود.", "game",
            guideFa = "اول بوستر را وصل کن، بعد بازی را باز کن و پینگ داخل بازی را ببین؛ اگر بدتر شد قطعش کن. تور و سایفون برای بازی نیستند.",
            group = "game", hasConfig = false, hasSettings = true, countries = true),
        // --- restored in v6.2.0: each its own separate protocol ---
        MethodDef("lantern", "لنترن", "Lantern", "La", 0xFF3B5ACE, Kind.XRAY,
            "موتور واقعی لنترن (Radiance) داخل برنامه است و بدون حساب با سرورهای رایگان خودش وصل می‌شود؛ کشور خروجی را خودش انتخاب می‌کند و در نسخهٔ رایگان انتخاب کشور نیست. اگر سرورش به این برنامه سرویس ندهد، صادقانه خطا می‌دهد.",
            "lantern", engine = "lantern",
            guideFa = "فقط روشنش کن و صبر کن وصل شود؛ حساب و کانفیگ نمی‌خواهد. اولین اتصال ممکن است طول بکشد. کشور را خودش انتخاب می‌کند.",
            group = "lantern", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("geph", "گف", "Geph", "Ge", 0xFF85CE3B, Kind.XRAY,
            "موتور واقعی گف (geph5-client) داخل برنامه است. حساب رایگان گف می‌خواهد: کلید حساب خودت را بچسبان تا با همان وصل شود. حساب مشترک و ساخت خودکار حساب نداریم، چون قوانین گف ممنوعش کرده.",
            "geph", engine = "geph",
            guideFa = "۱) برنامهٔ رسمی گف را نصب کن و حساب رایگان بساز (ایمیل نمی‌خواهد). ۲) کلید حساب را از همان برنامه کپی کن. ۳) اینجا بچسبان و وصل شو. کلید را نگه دار؛ گم شود حساب گم می‌شود.",
            group = "geph", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("urnetwork", "URnetwork", "URnetwork", "UR", 0xFFCE3BB0, Kind.XRAY,
            "پروفایل WireGuard حساب URnetwork خودت (از بخش Proxies در ur.io، معمولاً مخصوص حساب Pro) را وارد کن؛ با هستهٔ sing-box وصل می‌شود و خروجی از شبکهٔ URnetwork می‌آید.", "urnetwork", engine = "singbox",
            guideFa = "در ur.io یک پروکسی WireGuard بساز، کشور را همان‌جا انتخاب کن و فایل .conf را اینجا بچسبان؛ فایل فقط یک بار نشان داده می‌شود، نگهش دار.",
            group = "urnetwork", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("openvpn", "OpenVPN", "OpenVPN", "OV", 0xFF3BCEC1, Kind.XRAY,
            "پروفایل .ovpn خودت (سرور، گواهی و کلید داخل همان فایل) را وارد کن؛ موتور واقعی OpenVPN داخل برنامه است (endpoint رسمی sing-box) و با همان وصل می‌شود. سرور رایگان آماده ندارد.", "openvpn", engine = "singbox",
            guideFa = "متن کامل فایل .ovpn را بچسبان و وصل شو؛ اگر نام کاربری و رمز جدا دارد دو خط username= و password= را هم به همان متن اضافه کن. کشور همان کشور سرور پروفایل است.",
            group = "openvpn", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("softether", "SoftEther", "SoftEther", "SE", 0xFFCE963B, Kind.XRAY,
            "با موتور واقعی SSTP به سرور SoftEther خودت یا سرورهای رایگان VPN Gate وصل می‌شود (SSTP همان پروتکلی است که سرورهای SoftEther روی پورت ۴۴۳ حرف می‌زنند؛ پروتکل بومی SSL-VPN و انتخاب هاب نیست). مشخصات سرور را خط‌به‌خط وارد کن: server= و username= و password=؛ برای VPN Gate معمولاً هر دو vpn است.", "softether", engine = "singbox",
            guideFa = "خط‌ها را بنویس: server=نشانی سرور، port=443، hub=VPNGATE، username=vpn، password=vpn (برای VPN Gate). در تنظیمات پروتکل می‌توانی بین موتور بومی و SSTP انتخاب کنی؛ کشور همان کشور سرور است.",
            group = "softether", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("amneziawg", "AmneziaWG", "AmneziaWG", "AW", 0xFF6B3BCE, Kind.XRAY,
            "کانفیگ AmneziaWG خودت با پارامترهای مبهم‌سازی (Jc و Jmin و Jmax و S1 تا S4 و H1 تا H4) را وارد کن؛ موتور واقعی AmneziaWG داخل برنامه است (wireproxy-awg روی amneziawg-go) و با همان وصل می‌شود تا وایرگارد از فیلتر رد شود.", "amneziawg", engine = "awg",
            guideFa = "کانفیگ را کامل و بدون حذف خط‌های مبهم‌سازی بچسبان؛ اگر آن خط‌ها حذف شوند وایرگارد ساده می‌شود و شاید فیلتر شود. کشور همان کشور سرور کانفیگ است.",
            group = "amneziawg", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("zerotrust", "Zero Trust", "Zero Trust", "ZT", 0xFF3BCE41, Kind.XRAY,
            "کانفیگ WireGuard حساب Cloudflare Zero Trust / WARP خودت را وارد کن؛ با هستهٔ sing-box وصل می‌شود. ورود به حساب داخل برنامه انجام نمی‌شود.", "zerotrust", engine = "singbox",
            guideFa = "کانفیگ وایرگارد تیم Zero Trust خودت را از پنل کلادفلر بگیر و اینجا بچسبان؛ کشور خروجی را کلادفلر انتخاب می‌کند و بعد از اتصال نشان داده می‌شود.",
            group = "zerotrust", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("mozilla", "موزیلا VPN", "Mozilla VPN", "Mz", 0xFFCE3B61, Kind.XRAY,
            "فایل WireGuard حساب Mozilla VPN خودت را وارد کن؛ با هستهٔ sing-box وصل می‌شود. ورود داخل برنامه انجام نمی‌شود تا رمزت دست هیچ برنامه‌ای نیفتد.", "mozilla", engine = "singbox",
            guideFa = "فایل وایرگارد سرور دلخواه را از حساب موزیلا بگیر و اینجا بچسبان؛ کشور همان سرور می‌شود.",
            group = "mozilla", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("fenix", "فنیکس", "Fenix VPN", "Fx", 0xFF3B8CCE, Kind.XRAY,
            "کانفیگ WireGuard یا OpenVPN حساب Fenix خودت را وارد کن؛ با هستهٔ sing-box وصل می‌شود. ورود داخل برنامه انجام نمی‌شود.", "fenix", engine = "singbox",
            guideFa = "کانفیگ سرور دلخواه را از حساب فنیکس بگیر و اینجا بچسبان؛ کشور همان سرور می‌شود.",
            group = "fenix", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("npv", "NPV Tunnel", "NPV Tunnel", "NP", 0xFFB6CE3B, Kind.XRAY,
            "کانفیگ NPV خودت (لینک vless/vmess/trojan/ss یا مشخصات سرور و پیلود) را وارد کن؛ با هستهٔ Xray وصل می‌شود. سرور آماده ندارد و کانفیگ مال خودت است.", "npv", engine = "xray",
            guideFa = "لینک یا مشخصات کانفیگ NPV را کامل بچسبان و وصل شو؛ کشور همان کشور سرور کانفیگ است.",
            group = "npv", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("fronting", "دامین فرانتینگ", "Domain Fronting", "Fr", 0xFFBB3BCE, Kind.XRAY,
            "کانفیگ فرانتینگ خودت (دامنهٔ جلویی CDN، هاست واقعی و مسیر WebSocket روی TLS) را وارد کن؛ با هستهٔ Xray وصل می‌شود تا فیلتر فقط دامنهٔ جلویی را ببیند.", "fronting", engine = "xray",
            guideFa = "دامنهٔ جلویی باید روی همان CDN سرورت باشد وگرنه وصل نمی‌شود؛ مشخصات را دقیق از کانفیگ سرورت کپی کن. کشور همان کشور سرور است.",
            group = "fronting", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("whitedns", "WhiteDNS", "WhiteDNS", "WD", 0xFFCE653B, Kind.XRAY,
            "پروفایل WhiteDNS خودت (دامنهٔ تونل، کلید و رزولورها) را وارد کن؛ با هستهٔ CottenDNS (libcottendns.so) داخل DNS تونل می‌زند. کندتر از VPN معمولی است و برای وقتی است که فقط DNS باز است.", "whitedns", engine = "cottendns",
            guideFa = "دامنه و کلید پروفایل WhiteDNS را دقیق بچسبان؛ اولین اتصال اسکن رزولور طول می‌کشد. کشور همان کشور سرور تونل است.",
            group = "whitedns", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("cottendns", "CottenDNS", "CottenDNS", "CD", 0xFF3B3CCE, Kind.XRAY,
            "کانفیگ CottenDNS خودت (دامنهٔ تونل، کلید و رزولورها، به شکل TOML یا مشخصات سرور) را وارد کن؛ با هستهٔ CottenDNS (libcottendns.so) ترافیک داخل پرسش‌های DNS رد می‌شود.", "cottendns", engine = "cottendns",
            guideFa = "کانفیگ کلاینت CottenDNS سرور خودت را بچسبان؛ اسکن رزولور در اولین اتصال طول می‌کشد و سرعت DNS تونل پایین است. کشور همان کشور سرور است.",
            group = "cottendns", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("slipnet", "SlipNet", "SlipNet (dnstt)", "Sl", 0xFF67CE3B, Kind.XRAY,
            "مشخصات سرور dnstt خودت (دامنهٔ تونل، کلید عمومی سرور و رزولور DoH/DoT/UDP) را وارد کن؛ با هستهٔ dnstt (libdnstt.so) ترافیک داخل DNS رد می‌شود.", "slipnet", engine = "dnstt",
            guideFa = "دامنهٔ تونل و کلید عمومی سرور dnstt را دقیق بچسبان؛ کلید خصوصی سرور را هیچ‌وقت اینجا نگذار. سرعتش پایین است و کشور همان کشور سرور است.",
            group = "slipnet", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("telegram", "پروکسی تلگرام", "Telegram Proxy", "✈", 0xFFCE3B92, Kind.TOOL,
            "لینک MTProto پروکسی تلگرام (tg://proxy) را وارد کن؛ فقط خود تلگرام از پروکسی رد می‌شود و بقیهٔ گوشی و برنامه‌ها فیلترشکن نمی‌شوند.", "telegram",
            guideFa = "لینک tg://proxy را بچسبان و در تلگرام تأییدش کن؛ این روش فقط برای تلگرام است، نه کل گوشی.",
            group = "telegram", hasConfig = true, hasSettings = true, countries = false),
        MethodDef("brook", "بروک", "Brook", "Br", 0xFF3BBDCE, Kind.XRAY,
            "لینک brook:// یا مشخصات سرور Brook خودت (نشانی و رمز) را وارد کن؛ با هستهٔ Brook (libbrook.so) وصل می‌شود. شبکهٔ رایگان آماده ندارد و سرور مال خودت است.", "brook", engine = "brook",
            guideFa = "لینک brook:// را کامل بچسبان یا نشانی و رمز سرورت را وارد کن؛ کشور همان کشور سرور Brook توست.",
            group = "brook", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("trusttunnel", "TrustTunnel", "TrustTunnel", "TT", 0xFFCEB53B, Kind.XRAY,
            "موتور واقعی TrustTunnel داخل برنامه است (sing-trusttunnel). سرور آماده و رایگان ندارد؛ سرور شخصی خودت لازم است. لینک tt:// سرورت را بچسبان یا مشخصات را خط‌به‌خط بنویس: server= و port=443 و username= و password= و server_name= و quic=1. اتصال فقط با عبور واقعی ترافیک «متصل» می‌شود.", "trusttunnel", engine = "trusttunnel",
            guideFa = "لینک tt:// را کامل بچسبان یا مشخصات سرور شخصی‌ات را خط‌به‌خط بنویس و وصل شو؛ کشور همان کشور سرور توست. سرور رایگان آماده ندارد.",
            group = "trusttunnel", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("ikev2", "IKEv2", "IKEv2", "IK", 0xFF8A3BCE, Kind.XRAY,
            "مشخصات IKEv2 خودت (سرور و نام کاربری/رمز یا کلید PSK) را خط‌به‌خط وارد کن؛ موتور واقعی IKEv2 داخل برنامه است (endpoint رسمی sing-box) و با همان وصل می‌شود. سرور رایگان آماده ندارد و UDP 500/4500 در ایران اغلب فیلتر است؛ transport=tcp هم اگر سرور قبول کند کار می‌کند.", "ikev2", engine = "singbox",
            guideFa = "خط‌ها را بنویس: server=نشانی، username=نام کاربری، password=رمز؛ یا به‌جای آن دو psk=کلید. کشور همان کشور سرور است.",
            group = "ikev2", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("clean_ip", "اسکن IP تمیز", "Clean IP Scan", "IP", 0xFFCE3B42, Kind.TOOL,
            "آی‌پی‌های تمیز کلادفلر را روی اینترنت خودت واقعی اسکن و رتبه‌بندی می‌کند (پینگ و سالم‌بودن) تا بهترین را در کانفیگ‌ها و Aether استفاده کنی؛ خودش تونل نیست و به‌تنهایی وصل نمی‌کند.", "clean_ip",
            guideFa = "اسکن را بزن و صبر کن تمام شود؛ آی‌پی‌های سالم با پینگ کمتر را بردار و در کانفیگ یا ساخت کانفیگ Aether بگذار.",
            group = "clean_ip", hasConfig = false, hasSettings = true, countries = false),
    )

    /** Pure config/server-config protocols: no separate card, they live
     *  inside v2kurd (user instruction). Defs remain for engine routing
     *  and for migrating saved config_<id> values into the v2kurd list.
     *  Engine-needing (lantern, geph, openvpn, softether, amneziawg,
     *  trusttunnel, ikev2) and account/email/Cloudflare
     *  (proton, windscribe, mullvad, urnetwork, zerotrust, mozilla,
     *  fenix) protocols are NOT here: restored as separate cards in
     *  v6.4.2 per user correction — he only moved config ones. */
    val v2kurdHiddenIds: Set<String> = setOf(
        "studio", "outline", "private", "singbox", "hysteria2", "tuic",
        "shadowtls", "naiveproxy", "npv", "fronting",
        "whitedns", "cottendns", "slipnet", "brook",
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
        else -> all.firstOrNull { it.id == id } ?: all[0]
    }

    /** Older name for [groups]; same list. */
    val categories = groups

    /** Honest readiness label category for [id] (see [Readiness]). */
    fun readiness(id: String): Readiness = when (id) {
        // Aether family + pool/auto + presets + clean-IP scan:
        // self-connecting with bundled cores, nothing to paste.
        "quick", "scout", "mae", "free", "smart", "masque", "wg", "wiw",
        "gool", "mim", "psiphon", "psiphon_wg", "psiphon_masque", "tor",
        "tor_wg", "tor_masque", "psiphon_gool", "tor_gool",
        "tor_snowflake", "tor_webtunnel",
        "aether_manual", "ai", "game",
        "clean_ip",
        // v6.6.0: real Radiance engine, free, no account.
        "lantern" -> Readiness.READY
        // Own config/link/server required, with a real engine in the
        // app that runs that config (Xray/sing-box/bundled Go cores).
        "v2kurd", "studio", "outline", "private", "singbox", "hysteria2", "tuic",
        "shadowtls", "naiveproxy", "npv", "fronting",
        "whitedns", "cottendns", "slipnet", "brook",
        // v6.5.0 real engines: AmneziaWG (libawg.so) and the sing-box
        // openvpn-client / ikev2-client / sstp-client endpoints.
        "amneziawg", "openvpn", "ikev2", "softether", "trusttunnel",
        "telegram" -> Readiness.CONFIG
        // Account-issued WireGuard file required; no in-app login.
        "proton", "windscribe", "mullvad", "urnetwork", "zerotrust",
        "mozilla", "fenix",
        // v6.6.0: real geph5 engine in app; own account secret needed.
        "geph" -> Readiness.ACCOUNT
        // No engine for the named brand/protocol in the app (v6.2.2):
        // Lantern/Geph must NOT say "needs config" as if pasting a
        // config made Lantern/Geph itself work — their own engine and
        // servers are not in this app yet (see
        // LANTERN_GEPH_ENGINE_FA.md). Same for the rest here.
        "tor_conjure" ->
            Readiness.NO_ENGINE
        // Direct/DNS/SNI: real, but the exit IP stays Iranian.
        "direct", "sni", "iran_config", "dns_sanction",
        "dns_changer" -> Readiness.IP_SAME
        else -> Readiness.CONFIG
    }
}
