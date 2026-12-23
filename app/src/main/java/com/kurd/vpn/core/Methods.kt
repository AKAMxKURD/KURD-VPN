package com.kurd.vpn.core

/**
 * Every protocol/method on the Protocols tab (v6.1.0), with its REAL
 * mechanism. kind decides what actually happens on connect — never a fake
 * connection and never a "real path exists" explanation tile:
 *  AETHER  -> aether core protocol (see Catalog.methods)
 *  XRAY    -> config stored for this method, run on Xray or sing-box
 *             (engine field / link type decides; see Engines.forConfig)
 *  POOL    -> free-config pool: fetch subscriptions, real-test, connect best
 *  AUTO    -> real-test pool + remembered winner, connect the winner
 *  DNS     -> DNS-only tunnel (anti-sanction / changer; IP stays Iranian)
 *  DIRECT  -> Xray freedom outbound, optionally ClientHello fragmentation
 *  AI/GAME -> aether presets (US Psiphon exit / turbo UDP path)
 * INFO/TOOL stay in the enum only so older callers keep compiling; no
 * method uses them any more — anything that could not really connect or
 * take a real config was removed in v6.1.0 (store, tools, telegram proxy,
 * widget tile, npv, github_tunnel, gscript, fronting, fenix, mozilla,
 * softether, openvpn, amneziawg, zerotrust, geph, lantern, urnetwork,
 * whitedns, cottendns, slipnet) and exact duplicates were merged
 * (warp=wg, flux=quick, argo=mami=free).
 *
 * group is the parent protocol the UI groups methods under (see
 * Methods.groups); aether_manual and aethon_config are their own groups.
 * hasConfig: the method takes a user config (config_<id>).
 * hasSettings: the method has its own protocol-settings panel.
 * countries: a real exit country is selectable or fixed by the config/
 * server (Psiphon family, AI=US, config methods); false means the exit
 * country is whatever the core/network gives and must not be promised.
 */
enum class Kind { AETHER, XRAY, POOL, AUTO, DNS, DIRECT, AI, GAME, TOOL, INFO }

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
    val engine: String = "",    // "aether" | "xray" | "singbox" ("" = by kind)
    val guideFa: String = "",   // short Persian how-to
    val group: String = "",     // parent protocol id (Methods.groups)
    val hasConfig: Boolean = false,
    val hasSettings: Boolean = false,
    val countries: Boolean = false,
)

object Methods {
    /** Parent protocols in display order: id to Persian title. */
    val groups = listOf(
        "smart" to "هوشمند و خودکار",
        "aether" to "Aether",
        "aether_manual" to "ساخت کانفیگ Aether",
        "aethon_config" to "پیکربندی‌ها",
        "xray" to "Xray",
        "singbox" to "sing-box",
        "accounts" to "حساب‌ها",
        "dns" to "DNS",
        "modes" to "حالت‌های ویژه",
    )

    fun byGroup(group: String): List<MethodDef> = all.filter { it.group == group }

    val all: List<MethodDef> = listOf(
        // --- smart: auto selectors (pool + remembered winner) ---
        MethodDef("quick", "اتصال سریع", "Quick Connect", "⚡", 0xFFFFB300, Kind.AUTO,
            "بهترین راه سالم را خودش پیدا و وصل می‌کند: کانفیگ‌های رایگان را واقعی تست می‌کند و سریع‌ترین را می‌گیرد؛ اگر کانفیگی نبود با ماسک وصل می‌شود.", "smart",
            guideFa = "وقتی نمی‌دانی کدام روش جواب می‌دهد همین را بزن و صبر کن تست تمام شود؛ کشور خروجی بعد از اتصال معلوم می‌شود.",
            group = "smart", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("scout", "اسکات", "Scout", "◎", 0xFF26A69A, Kind.AUTO,
            "همهٔ راه‌ها را روی اینترنت خودت واقعی تست و رتبه‌بندی می‌کند، بعد به بهترین وصل می‌شود.", "smart",
            guideFa = "برای پیدا کردن بهترین روش روی یک وای‌فای یا سیم‌کارت تازه؛ همهٔ راه‌ها را واقعی تست و رتبه‌بندی می‌کند.",
            group = "smart", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("mae", "موتور هوشمند", "MAE", "✦", 0xFFEC407A, Kind.AUTO,
            "یاد می‌گیرد روی این شبکه کدام روش جواب داد و دفعهٔ بعد همان را اول امتحان می‌کند.", "smart",
            guideFa = "بعد از چند بار استفاده خودش یاد می‌گیرد روی این شبکه کدام روش جواب داد و سریع‌تر وصل می‌شود؛ کاری لازم نیست بکنی.",
            group = "smart", hasConfig = false, hasSettings = true, countries = false),
        // --- Aether protocol: every aether-based method ---
        MethodDef("smart", "اتصال هوشمند", "Smart Connect", "✦", 0xFFFFB300, Kind.AETHER,
            "مثل Aethon: ماسک، وایرگارد و وایرگارد روی ماسک را واقعی تست و امتیاز می‌دهد (پینگ، DNS، خروجی) و بهترینِ ثابت‌شده را وصل می‌کند.", "aether", "smart",
            guideFa = "انتخاب پیش‌فرض خوب برای خانوادهٔ وارپ وقتی نمی‌دانی UDP باز است یا نه؛ ماسک و وایرگارد را تست و بهترین را وصل می‌کند.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("masque", "ماسک", "MASQUE", "M", 0xFF29B6F6, Kind.AETHER,
            "وارپ کلادفلر روی ماسک؛ جایی که UDP بسته است هم جواب می‌دهد.", "aether", "masque",
            guideFa = "وقتی UDP بسته است یا وایرگارد وصل نمی‌شود اول ماسک را امتحان کن؛ روی HTTP/2 تقریباً همیشه راه دارد ولی کمی کندتر است. انتخاب کشور ندارد.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("wg", "وایرگارد", "WireGuard", "W", 0xFF66BB6A, Kind.AETHER,
            "تونل مستقیم وارپ؛ سریع‌ترین گزینه هرجا UDP بسته نشده باشد.", "aether", "wg",
            guideFa = "سریع‌ترین گزینه هرجا UDP باز است؛ برای بازی و دانلود اول این را تست کن. انتخاب کشور ندارد.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("wiw", "وارپ در وارپ", "WARP in WARP", "◎◎", 0xFFAB47BC, Kind.AETHER,
            "دو تونل وایرگارد وارپ داخل هم (gool کلاسیک). کشور خروجی را هسته انتخاب می‌کند و قطعی وعده داده نمی‌شود؛ بعد از اتصال خروجی واقعی نشان داده می‌شود.", "aether", "wiw",
            guideFa = "وقتی وارپ ساده خروجی ایران می‌دهد و کشور خارجی می‌خواهی ولی کشور دقیق مهم نیست؛ خروجی واقعی بعد از اتصال نشان داده می‌شود.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("gool", "وایرگارد روی ماسک", "WireGuard over MASQUE", "◎", 0xFF7E57C2, Kind.AETHER,
            "وایرگارد داخل ماسک (همان --gool در هستهٔ جدید). خروجی معمولاً کشور دیگری است ولی قطعی نیست و بعد از اتصال اثبات می‌شود.", "aether", "wgmasque",
            guideFa = "وقتی UDP بسته است ولی باز خروجی خارجی می‌خواهی؛ کشور دقیق انتخابی و قطعی نیست.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("mim", "ماسک در ماسک", "MIM", "M²", 0xFF5C6BC0, Kind.AETHER,
            "ماسک داخل ماسک؛ برای شبکه‌هایی که وارپ ساده را می‌بندند.", "aether", "mim",
            guideFa = "آخرین تیر خانوادهٔ وارپ وقتی ماسک و وایرگارد روی ماسک هم جواب نمی‌دهند؛ کندتر است و کشور دقیقش قطعی نیست.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("psiphon", "سایفون", "Psiphon", "P", 0xFF42A5F5, Kind.AETHER,
            "سایفون داخل تونل وارپ؛ کشور خروجی قابل انتخاب است و بعد از اتصال با خروجی واقعی چک می‌شود.", "aether", "psiphon_wgmasque",
            guideFa = "برای کشور مشخص (مثلاً آمریکا برای AI) کشور را انتخاب کن و وصل شو؛ کمی صبر می‌خواهد. فقط TCP رد می‌کند، UDP بازی نه.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("psiphon_wg", "سایفون + وایرگارد", "Psiphon + WireGuard", "P", 0xFF42A5F5, Kind.AETHER,
            "سایفون داخل وایرگارد وارپ؛ کشور خروجی قابل انتخاب و اثبات‌شده.", "aether", "psiphon_wg",
            guideFa = "وقتی UDP باز است این ترکیب از سایفون+ماسک سریع‌تر است؛ کشور خروجی را خودت انتخاب می‌کنی.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("psiphon_masque", "سایفون + ماسک", "Psiphon + MASQUE", "P", 0xFF29B6F6, Kind.AETHER,
            "سایفون داخل ماسک؛ جایی که UDP بسته است هم شانس دارد. کشور خروجی قابل انتخاب است.", "aether", "psiphon_masque",
            guideFa = "وقتی وایرگارد وصل نمی‌شود ولی کشور مشخص می‌خواهی؛ کشور را انتخاب کن و صبر کن.",
            group = "aether", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("tor", "تور", "Tor", "🧅", 0xFF8E24AA, Kind.AETHER,
            "تور داخل تونل وارپ؛ کندتر ولی ناشناس‌تر. UDP بازی از تور رد نمی‌شود.", "aether", "tor_wgmasque",
            guideFa = "برای ناشناسی بیشتر و کارهای سبک؛ برای دانلود و بازی نیست و کشور خروجی دست شبکهٔ تور است.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("tor_wg", "تور + وایرگارد", "Tor + WireGuard", "🧅", 0xFF8E24AA, Kind.AETHER,
            "تور داخل وایرگارد وارپ.", "aether", "tor_wg",
            guideFa = "تور داخل وایرگارد وارپ؛ وقتی UDP باز است. کشور خروجی انتخابی نیست.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("tor_masque", "تور + ماسک", "Tor + MASQUE", "🧅", 0xFF7B1FA2, Kind.AETHER,
            "تور داخل ماسک؛ وقتی UDP بسته است.", "aether", "tor_masque",
            guideFa = "تور داخل ماسک؛ وقتی UDP بسته است ولی تور می‌خواهی. کشور خروجی انتخابی نیست.",
            group = "aether", hasConfig = false, hasSettings = true, countries = false),
        // --- separate protocols: manual Aether config / Aethon configs ---
        MethodDef("aether_manual", "ساخت کانفیگ Aether", "Aether Manual Config", "Æ", 0xFFFFB300, Kind.AETHER,
            "بخش مستقل ساخت دستی کانفیگ Aether مثل PattNG: پروتکل، اسکن، مبهم‌سازی، سایفون/تور، نشانی و پورت، اسکن سرور و کلید تازهٔ WARP؛ با همان کانفیگ وصل می‌شود.", "aether_manual", "manual",
            guideFa = "برای کاربر حرفه‌ای: یک بار کانفیگ خوب بساز، اسکن کن، ذخیره کن و بعد همیشه با همان وصل شو. هر کانفیگ ساخته‌شده ذخیره و ماندگار می‌ماند.",
            group = "aether_manual", hasConfig = true, hasSettings = true, countries = true),
        MethodDef("aethon_config", "پیکربندی‌ها", "Aethon Configs", "Æ", 0xFF00ACC1, Kind.AETHER,
            "پیکربندی‌های آماده و ذخیره‌شده به سبک Aethon: ماسک، وایرگارد و وایرگارد روی ماسک با امتیازدهی واقعی (پینگ، DNS، خروجی) و بهترینِ ثابت‌شده وصل می‌شود؛ تنظیماتش با کلیدهای aethon_ نگه داشته می‌شود.", "aethon_config", "aethon",
            guideFa = "اگر نمی‌دانی کدام پیکربندی روی شبکه‌ات جواب می‌دهد همین را بزن؛ خودش تست می‌کند و بهترینِ ثابت‌شده را وصل می‌کند.",
            group = "aethon_config", hasConfig = false, hasSettings = true, countries = true),
        // --- Xray protocol: pool + user configs + direct/fragment ---
        MethodDef("free", "کانفیگ رایگان", "Free Configs", "☁", 0xFF26C6DA, Kind.POOL,
            "کانفیگ‌های رایگان عمومی را می‌گیرد، واقعی تست می‌کند و سریع‌ترین سالم را وصل می‌کند. صاحب سرور ناشناس است؛ برای کار حساس استفاده نکن.", "xray",
            guideFa = "برای کار عادی خوب است؛ صاحب سرور ناشناس است، برای بانک و حساب حساس استفاده نکن. اسم کشور داخل کانفیگ همیشه راست نیست.",
            group = "xray", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("studio", "کانفیگ استدیو", "Config Studio", "✎", 0xFFFFCA28, Kind.XRAY,
            "کانفیگ خودت را بساز یا لینک vless/vmess/trojan/ss را وارد کن؛ با هستهٔ Xray وصل می‌شود.", "xray",
            guideFa = "لینک را کامل بچسبان و وصل شو؛ اگر خطا داد، لینک را از منبع دوباره کپی کن. کشور همان کشور سرور کانفیگ است.",
            group = "xray", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("outline", "اوتلاین", "Outline", "◍", 0xFF4DB6AC, Kind.XRAY,
            "کلید ss:// اوتلاین را وارد کن؛ همان شادوساکس است و با Xray وصل می‌شود.", "xray",
            guideFa = "کلید ss:// را بچسبان و وصل شو؛ کلید را مثل رمز نگه دار و به کسی نده.",
            group = "xray", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("private", "بخش اختصاصی", "Private", "🔒", 0xFF78909C, Kind.XRAY,
            "اشتراک یا کانفیگ اختصاصی خودت را اینجا بگذار؛ فقط مال خودت است و جایی فرستاده نمی‌شود.", "xray",
            guideFa = "کانفیگ خریداری یا شخصی‌ات را اینجا بگذار، نه در کانفیگ رایگان؛ فقط روی گوشی خودت می‌ماند.",
            group = "xray", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("iran_config", "کانفیگ ایران", "Iran Config", "🇮🇷", 0xFF66BB6A, Kind.DIRECT,
            "بدون سرور واسط: تکه‌تکه‌کردن واقعی ClientHello در Xray + DNS ضدتحریم. آی‌پی ایران می‌ماند؛ فقط برای دورزدن فیلتر SNI و تحریم DNS است، فیلترشکن کامل نیست.", "xray",
            guideFa = "برای سایت تحریمی یا فیلتر SNI سبک؛ آی‌پی ایران می‌ماند و برای سایت فیلترشدهٔ واقعی جواب نمی‌دهد.",
            group = "xray", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("sni", "ضد فیلتر SNI", "Anti SNI", "S", 0xFF9CCC65, Kind.DIRECT,
            "تکه‌تکه‌کردن واقعی ClientHello در هستهٔ Xray تا فیلتر اسم سایت را نبیند. سرور واسط ندارد و آی‌پی ایران می‌ماند.", "xray",
            guideFa = "وقتی سایت فقط با اسمش فیلتر شده و آی‌پی‌اش باز است؛ اگر وصل نشد اندازهٔ تکه را کوچک‌تر کن. آی‌پی ایران می‌ماند.",
            group = "xray", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("direct", "اتصال مستقیم", "Direct", "➔", 0xFF90A4AE, Kind.DIRECT,
            "مستقیم به خود سایت، بدون سرور، بدون تکه‌تکه‌کردن و بدون عوض‌شدن آی‌پی. فیلتر SNI را نمی‌شکند؛ فقط مسیر مستقیم داخل تونل است.", "xray",
            guideFa = "برای بانک و سایت داخلی که با VPN باز نمی‌شود؛ فیلتر SNI را نمی‌شکند و آی‌پی عوض نمی‌شود.",
            group = "xray", hasConfig = false, hasSettings = false, countries = false),
        // --- sing-box protocol ---
        MethodDef("singbox", "sing-box", "sing-box", "S", 0xFF00897B, Kind.XRAY,
            "هستهٔ sing-box: کانفیگ TUIC و AnyTLS و Hysteria2 و ShadowTLS و NaiveProxy و بقیهٔ پروتکل‌ها را اینجا بگذار.", "singbox", engine = "singbox",
            guideFa = "کانفیگی که Xray نمی‌فهمد (TUIC و AnyTLS و Hysteria2 کامل) را اینجا بگذار؛ کشور همان کشور سرور کانفیگ است.",
            group = "singbox", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("hysteria2", "Hysteria2", "Hysteria2", "H2", 0xFF7E57C2, Kind.XRAY,
            "پروتکل روی QUIC برای شبکه‌های پراتلاف؛ کنترل ازدحام تهاجمی سرعت را نگه می‌دارد و Salamander بسته‌ها را مبهم می‌کند. لینک hysteria2:// را وارد کن؛ با هستهٔ sing-box وصل می‌شود و UDP لازم دارد.", "singbox", engine = "singbox",
            guideFa = "روی اینترنت ضعیف و پرقطعی عالی است؛ اگر UDP بسته است اصلاً وصل نمی‌شود. کشور همان کشور سرور کانفیگ است.",
            group = "singbox", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("tuic", "TUIC", "TUIC", "T", 0xFF00897B, Kind.XRAY,
            "پروتکل QUIC سبک با UUID و رمز؛ TCP و UDP را رد می‌کند و مبهم‌سازی داخلی ندارد. لینک tuic:// را وارد کن؛ با هستهٔ sing-box وصل می‌شود.", "singbox", engine = "singbox",
            guideFa = "مثل Hysteria2 ولی آرام‌تر؛ برای بازی روی UDP خوب است. کشور همان کشور سرور کانفیگ است.",
            group = "singbox", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("shadowtls", "ShadowTLS", "ShadowTLS", "ST", 0xFF546E7A, Kind.XRAY,
            "ترافیک را داخل دست‌دهی واقعی TLS یک سایت واقعی پنهان می‌کند تا فیلتر فقط همان سایت را ببیند؛ خودش رمزنگاری ندارد و باید روی یک پروکسی (مثل شادوساکس) سوار شود. لینک یا مشخصات سرور ShadowTLS خودت را وارد کن؛ با هستهٔ sing-box وصل می‌شود.", "singbox", engine = "singbox",
            guideFa = "مشخصات سرور ShadowTLS خودت (نشانی، رمز، نسخه و سایت پوششی SNI) را وارد کن و وصل شو؛ کشور همان کشور سرور کانفیگ است. اگر سایت پوششی عوض شود یا سرور درست تنظیم نشده باشد وصل نمی‌شود.",
            group = "singbox", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("naiveproxy", "NaiveProxy", "NaiveProxy", "N", 0xFF00897B, Kind.XRAY,
            "پروکسی روی HTTP/2 و HTTP/3 با همان موتور شبکهٔ کروم (Cronet)؛ از بیرون دقیقاً شبیه ترافیک عادی مرورگر است و اثر انگشت پروکسی ندارد. لینک naive+https یا مشخصات سرور Naive خودت را وارد کن؛ با هستهٔ sing-box وصل می‌شود.", "singbox", engine = "singbox",
            guideFa = "لینک سرور Naive خودت را وارد کن و وصل شو؛ کشور همان کشور سرور کانفیگ است. سرور باید گواهی معتبر و دامنهٔ واقعی داشته باشد.",
            group = "singbox", hasConfig = true, hasSettings = false, countries = true),
        // --- accounts: official WireGuard file of your own account ---
        MethodDef("proton", "پروتون", "Proton VPN", "P", 0xFF7C4DFF, Kind.XRAY,
            "فایل وایرگارد رسمی حساب پروتونت (حتی رایگان) را وارد کن؛ با همان حساب خودت وصل می‌شود. ورود داخل برنامه انجام نمی‌شود تا رمزت دست هیچ برنامه‌ای نیفتد؛ صفحهٔ رسمی پروتون در مرورگر خودت باز می‌شود.", "accounts",
            guideFa = "حساب رایگان بساز، فایل وایرگارد سرور دلخواه را از سایت رسمی پروتون بگیر و اینجا وارد کن؛ کشور همان سرور می‌شود.",
            group = "accounts", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("windscribe", "وینداسکرایب", "Windscribe", "W", 0xFF29B6F6, Kind.XRAY,
            "کانفیگ رسمی وینداسکرایب فقط برای حساب پولی داده می‌شود؛ فایلش را اینجا وارد کن.", "accounts",
            guideFa = "رایگان را در اپ خودش استفاده کن؛ برای داخل این برنامه حساب پولی و فایل کانفیگ رسمی لازم است.",
            group = "accounts", hasConfig = true, hasSettings = false, countries = true),
        MethodDef("mullvad", "مولواد", "Mullvad", "M", 0xFF294D73, Kind.XRAY,
            "فایل وایرگارد رسمی حساب مولواد خودت را وارد کن؛ با همان حساب وصل می‌شود.", "accounts",
            guideFa = "فایل وایرگارد سرور دلخواه را از حساب مولواد بگیر و اینجا وارد کن؛ کشور همان سرور می‌شود.",
            group = "accounts", hasConfig = true, hasSettings = false, countries = true),
        // --- DNS protocol (DNS-only, IP stays Iranian) ---
        MethodDef("dns_sanction", "DNS تحریم", "Anti-Sanction DNS", "D", 0xFF26A69A, Kind.DNS,
            "فقط DNS عوض می‌شود (مثل شکن) تا تحریم آی‌پی دور زده شود؛ فیلترشکن نیست، ترافیک مستقیم می‌رود و رمز نمی‌شود. لیست DNS با پینگ زنده داخلش است.", "dns",
            guideFa = "برای سایت یا بازی تحریمی روشنش کن؛ اگر سایت فیلتر است این روش به‌تنهایی بازش نمی‌کند و آی‌پی عوض نمی‌شود.",
            group = "dns", hasConfig = false, hasSettings = true, countries = false),
        MethodDef("dns_changer", "DNS چنجر", "DNS Changer", "D", 0xFF1E88E5, Kind.DNS,
            "فقط سرور DNS گوشی عوض می‌شود (DNS اول و دوم خودت، مثل کلادفلر یا گوگل)؛ ترافیک از سرور دوردست نمی‌رود، آی‌پی عوض نمی‌شود و سایت فیلترشده باز نمی‌شود.", "dns",
            guideFa = "برای سرعت و پایداری DNS و ردکردن DNS خراب اپراتور؛ برای بازکردن سایت فیلترشده نیست.",
            group = "dns", hasConfig = false, hasSettings = true, countries = false),
        // --- special modes (aether presets) ---
        MethodDef("ai", "مخصوص AI", "AI Mode", "✦", 0xFFAB47BC, Kind.AI,
            "برای ChatGPT و Gemini و بقیهٔ هوش مصنوعی‌ها. پیش‌فرض با سایفون از آمریکا خارج می‌شود؛ اگر راه دیگری انتخاب کنی کشور خروجی دست ما نیست.", "modes",
            guideFa = "روشنش کن، صبر کن خروجی آمریکا اثبات شود، بعد برنامهٔ AI را باز کن؛ اگر باز خطای کشور داد کوکی و کش برنامهٔ AI را پاک کن.",
            group = "modes", hasConfig = false, hasSettings = true, countries = true),
        MethodDef("game", "گیم بوستر", "Game Booster", "🎮", 0xFFE53935, Kind.GAME,
            "پابجی و بازی آنلاین: اسکن توربو، مسیر UDP کم‌تأخیر، پینگ پایین و ریجستر بهتر.", "modes",
            guideFa = "اول بوستر را وصل کن، بعد بازی را باز کن و پینگ داخل بازی را ببین؛ اگر بدتر شد قطعش کن. تور و سایفون برای بازی نیستند.",
            group = "modes", hasConfig = false, hasSettings = true, countries = false),
    )

    fun byId(id: String): MethodDef = all.firstOrNull { it.id == id } ?: all[0]

    /** Older name for [groups]; same list. */
    val categories = groups
}
