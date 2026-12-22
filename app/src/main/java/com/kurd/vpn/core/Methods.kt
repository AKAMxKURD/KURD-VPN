package com.kurd.vpn.core

/**
 * Every method tile on the home grid (MLMVPN-style), with its REAL mechanism.
 * kind decides what actually happens on connect — never a fake connection:
 *  AETHER  -> aether core protocol (see Catalog.methods)
 *  XRAY    -> Xray core with the config stored for this method / pool best
 *  POOL    -> free-config pool: fetch subscriptions, real-test, connect best
 *  AUTO    -> scout/flux: real-test pool + DNS, connect the winner
 *  DNS     -> anti-sanction Smart DNS (DNS-only tunnel, traffic stays direct)
 *  DIRECT  -> Xray freedom outbound (no server; IP stays Iranian)
 *  AI/GAME -> aether with US exit / turbo scan
 *  TOOL    -> a real tool screen (telegram proxy, widget, tools, store)
 *  INFO    -> honest explanation + the real path (import/account/guide);
 *             the connect button explains instead of pretending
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
    val category: String,       // store category
    val aetherId: String = "",  // for Kind.AETHER
    val engine: String = "",    // v4: "aether" | "xray" | "singbox" ("" = by kind)
)

object Methods {
    val all: List<MethodDef> = listOf(
        // --- auto / smart ---
        MethodDef("quick", "اتصال سریع", "Quick Connect", "⚡", 0xFFFFB300, Kind.AUTO,
            "بهترین راه سالم را خودش پیدا و وصل می‌کند: کانفیگ‌های رایگان را واقعی تست می‌کند و سریع‌ترین را می‌گیرد؛ اگر کانفیگی نبود با ماسک وصل می‌شود.", "smart"),
        MethodDef("scout", "اسکات", "Scout", "◎", 0xFF26A69A, Kind.AUTO,
            "همهٔ راه‌ها را روی اینترنت خودت واقعی تست و رتبه‌بندی می‌کند، بعد به بهترین وصل می‌شود.", "smart"),
        MethodDef("flux", "فلوکس", "FLUX", "≋", 0xFF7E57C2, Kind.AUTO,
            "چند راه را هم‌زمان مسابقه می‌دهد و بعد از اتصال، خروجی واقعی (آی‌پی و کشور) را اثبات می‌کند.", "smart"),
        MethodDef("mae", "موتور هوشمند", "MAE", "✦", 0xFFEC407A, Kind.AUTO,
            "یاد می‌گیرد روی این شبکه کدام روش جواب داد و دفعهٔ بعد همان را اول امتحان می‌کند.", "smart"),
        MethodDef("smart", "اتصال هوشمند", "Smart Connect", "✦", 0xFFFFB300, Kind.AETHER,
            "مثل Aethon: ماسک، وایرگارد و وایرگارد روی ماسک را واقعی تست و امتیاز می‌دهد (پینگ، DNS، خروجی) و بهترینِ ثابت‌شده را وصل می‌کند.", "smart", "smart"),
        // --- cloudflare / warp (aether) ---
        MethodDef("masque", "ماسک", "MASQUE", "M", 0xFF29B6F6, Kind.AETHER,
            "وارپ کلادفلر روی ماسک؛ جایی که UDP بسته است هم جواب می‌دهد.", "cloudflare", "masque"),
        MethodDef("wg", "وایرگارد", "WireGuard", "W", 0xFF66BB6A, Kind.AETHER,
            "تونل مستقیم وارپ؛ سریع‌ترین گزینه هرجا UDP بسته نشده باشد.", "cloudflare", "wg"),
        MethodDef("warp", "وارپ", "WARP", "1.1", 0xFFFF7043, Kind.AETHER,
            "وارپ خود کلادفلر با حساب و هویت خودش؛ در اولین اتصال ساخته می‌شود.", "cloudflare", "wg"),
        MethodDef("wiw", "وارپ در وارپ", "WARP in WARP", "◎◎", 0xFFAB47BC, Kind.AETHER,
            "دو تونل وایرگارد وارپ داخل هم (gool کلاسیک). کشور خروجی را هسته انتخاب می‌کند و قطعی وعده داده نمی‌شود؛ بعد از اتصال خروجی واقعی نشان داده می‌شود.", "cloudflare", "wiw"),
        MethodDef("gool", "وایرگارد روی ماسک", "WireGuard over MASQUE", "◎", 0xFF7E57C2, Kind.AETHER,
            "وایرگارد داخل ماسک (همان --gool در هستهٔ جدید). خروجی معمولاً کشور دیگری است ولی قطعی نیست و بعد از اتصال اثبات می‌شود.", "cloudflare", "wgmasque"),
        MethodDef("mim", "ماسک در ماسک", "MIM", "M²", 0xFF5C6BC0, Kind.AETHER,
            "ماسک داخل ماسک؛ برای شبکه‌هایی که وارپ ساده را می‌بندند.", "cloudflare", "mim"),
        MethodDef("psiphon", "سایفون", "Psiphon", "P", 0xFF42A5F5, Kind.AETHER,
            "سایفون داخل تونل وارپ؛ کشور خروجی قابل انتخاب است و بعد از اتصال با خروجی واقعی چک می‌شود.", "independent", "psiphon_wgmasque"),
        MethodDef("psiphon_wg", "سایفون + وایرگارد", "Psiphon + WireGuard", "P", 0xFF42A5F5, Kind.AETHER,
            "سایفون داخل وایرگارد وارپ؛ کشور خروجی قابل انتخاب و اثبات‌شده.", "independent", "psiphon_wg"),
        MethodDef("psiphon_masque", "سایفون + ماسک", "Psiphon + MASQUE", "P", 0xFF29B6F6, Kind.AETHER,
            "سایفون داخل ماسک؛ جایی که UDP بسته است هم شانس دارد. کشور خروجی قابل انتخاب است.", "independent", "psiphon_masque"),
        MethodDef("tor", "تور", "Tor", "🧅", 0xFF8E24AA, Kind.AETHER,
            "تور داخل تونل وارپ؛ کندتر ولی ناشناس‌تر. UDP بازی از تور رد نمی‌شود.", "independent", "tor_wgmasque"),
        MethodDef("tor_wg", "تور + وایرگارد", "Tor + WireGuard", "🧅", 0xFF8E24AA, Kind.AETHER,
            "تور داخل وایرگارد وارپ.", "independent", "tor_wg"),
        MethodDef("tor_masque", "تور + ماسک", "Tor + MASQUE", "🧅", 0xFF7B1FA2, Kind.AETHER,
            "تور داخل ماسک؛ وقتی UDP بسته است.", "independent", "tor_masque"),
        MethodDef("aether_manual", "ساخت کانفیگ Aether", "Aether Manual Config", "Æ", 0xFFFFB300, Kind.AETHER,
            "بخش مستقل ساخت دستی کانفیگ Aether مثل PattNG: پروتکل، اسکن، مبهم‌سازی، سایفون/تور، نشانی و پورت، اسکن سرور و کلید تازهٔ WARP؛ با همان کانفیگ وصل می‌شود.", "cloudflare", "manual"),
        // --- xray configs ---
        MethodDef("free", "کانفیگ رایگان", "Free Configs", "☁", 0xFF26C6DA, Kind.POOL,
            "کانفیگ‌های رایگان عمومی را می‌گیرد، واقعی تست می‌کند و سریع‌ترین سالم را وصل می‌کند. صاحب سرور ناشناس است؛ برای کار حساس استفاده نکن.", "xray"),
        MethodDef("studio", "کانفیگ استدیو", "Config Studio", "✎", 0xFFFFCA28, Kind.XRAY,
            "کانفیگ خودت را بساز یا لینک vless/vmess/trojan/ss را وارد کن؛ با هستهٔ Xray وصل می‌شود.", "xray"),
        MethodDef("singbox", "sing-box", "sing-box", "S", 0xFF00897B, Kind.XRAY,
            "هستهٔ sing-box: کانفیگ TUIC و AnyTLS و Hysteria2 کامل و بقیهٔ پروتکل‌ها را اینجا بگذار؛ فیلتر تبلیغات هم داخل خود هسته کار می‌کند.", "xray", engine = "singbox"),
        MethodDef("outline", "اوتلاین", "Outline", "◍", 0xFF4DB6AC, Kind.XRAY,
            "کلید ss:// اوتلاین را وارد کن؛ همان شادوساکس است و با Xray وصل می‌شود.", "xray"),
        MethodDef("iran_config", "کانفیگ ایران", "Iran Config", "🇮🇷", 0xFF66BB6A, Kind.DIRECT,
            "بدون سرور واسط: تکه‌تکه‌کردن واقعی ClientHello در Xray + DNS ضدتحریم. آی‌پی ایران می‌ماند؛ فقط برای دورزدن فیلتر SNI و تحریم DNS است، فیلترشکن کامل نیست.", "xray"),
        MethodDef("sni", "ضد فیلتر SNI", "Anti SNI", "S", 0xFF9CCC65, Kind.DIRECT,
            "تکه‌تکه‌کردن واقعی ClientHello در هستهٔ Xray تا فیلتر اسم سایت را نبیند. سرور واسط ندارد و آی‌پی ایران می‌ماند.", "xray"),
        MethodDef("direct", "اتصال مستقیم", "Direct", "➔", 0xFF90A4AE, Kind.DIRECT,
            "مستقیم به خود سایت، بدون سرور، بدون تکه‌تکه‌کردن و بدون عوض‌شدن آی‌پی. فیلتر SNI را نمی‌شکند؛ فقط مسیر مستقیم داخل تونل است.", "xray"),
        MethodDef("argo", "آرگو", "Argo", "A", 0xFFFFA726, Kind.POOL,
            "معادل واقعی آرگو: استخر کانفیگ روی کلادفلر + تست واقعی + سریع‌ترین. روی زیرساخت بستهٔ دیگران سوار نمی‌شویم.", "xray"),
        MethodDef("mami", "مامی", "Mami", "M", 0xFFEF5350, Kind.POOL,
            "معادل واقعی مامی: فهرست سرور، تست واقعی، اتصال به سریع‌ترین و رفتن خودکار به بعدی اگر قطع شد.", "xray"),
        MethodDef("private", "بخش اختصاصی", "Private", "🔒", 0xFF78909C, Kind.XRAY,
            "اشتراک یا کانفیگ اختصاصی خودت را اینجا بگذار؛ فقط مال خودت است و جایی فرستاده نمی‌شود.", "xray"),
        MethodDef("npv", "NPV", "NPV", "N", 0xFFBDBDBD, Kind.INFO,
            "فایل NPV قفل‌دار و رمز‌شده است و فرمت عمومی ندارد؛ نمی‌شود صادقانه بازش کرد. از صاحب کانفیگ لینک vless یا اشتراک بگیر و در کانفیگ استدیو بگذار.", "xray"),
        MethodDef("amnezia", "آمنزیا", "Amnezia", "A", 0xFFE53935, Kind.INFO,
            "آمنزیا وایرگارد مبهم‌سازی خاص خودش را دارد و هسته‌های داخل برنامه آن را نمی‌فهمند؛ وصل‌کردنش بدون هستهٔ خودش یعنی اتصال جعلی. کانفیگ وایرگارد معمولی را در کانفیگ استدیو می‌شود وصل کرد.", "xray"),
        // --- accounts / profiles ---
        MethodDef("proton", "پروتون", "Proton VPN", "P", 0xFF7C4DFF, Kind.XRAY,
            "فایل وایرگارد رسمی حساب پروتونت (حتی رایگان) را وارد کن؛ با همان حساب خودت وصل می‌شود. ورود داخل برنامه انجام نمی‌شود تا رمزت دست هیچ برنامه‌ای نیفتد؛ صفحهٔ رسمی پروتون در مرورگر خودت باز می‌شود.", "accounts"),
        MethodDef("windscribe", "وینداسکرایب", "Windscribe", "W", 0xFF29B6F6, Kind.XRAY,
            "کانفیگ رسمی وینداسکرایب فقط برای حساب پولی داده می‌شود؛ فایلش را اینجا وارد کن.", "accounts"),
        MethodDef("openvpn", "OpenVPN", "OpenVPN", "O", 0xFFFF7043, Kind.INFO,
            "پروفایل .ovpn را اینجا نگه دار. موتور OpenVPN باینری آماده ندارد و باید از سورس ساخته شود؛ تا آن فاز، این بخش پروفایل را مدیریت می‌کند و وانمود به اتصال نمی‌کند. پروتون فایل وایرگارد هم می‌دهد که همین حالا کار می‌کند.", "accounts"),
        MethodDef("zerotrust", "Zero Trust کلادفلر", "Cloudflare Zero Trust", "Z", 0xFFF6821F, Kind.INFO,
            "حساب سازمانی کلادفلر خودت لازم دارد (تیم + توکن ثبت‌نام). بدون حساب سازمانی کار نمی‌کند و دکمهٔ جعلی ندارد؛ مشخصات تیمت را در تنظیمات دستی Aether نگه دار.", "accounts"),
        MethodDef("mullvad", "مولواد", "Mullvad", "M", 0xFF294D73, Kind.XRAY,
            "فایل وایرگارد رسمی حساب مولواد خودت را وارد کن؛ با همان حساب وصل می‌شود.", "accounts"),
        MethodDef("softether", "SoftEther", "SoftEther", "S", 0xFF5E35B1, Kind.INFO,
            "پروتکل SoftEther سرور خودش را می‌خواهد و هستهٔ آمادهٔ اندرویدی قابل باندل ندارد؛ مشخصات سرورت را اینجا نگه دار. معادل واقعی داخل برنامه: کانفیگ وایرگارد یا Xray سرور خودت.", "accounts"),
        MethodDef("fenix", "فنیکس", "FENIX", "F", 0xFFFF9800, Kind.INFO,
            "VPN رایگان فایرفاکس رسماً فقط داخل خود مرورگر کار می‌کند و راه رسمی برای برنامهٔ دیگر ندارد. نزدیک‌ترین راه واقعی و رایگان: حساب پروتون + فایل وایرگارد در بخش پروتون.", "accounts"),
        MethodDef("mozilla", "موزیلا", "Mozilla VPN", "M", 0xFF424242, Kind.INFO,
            "موزیلا VPN پولی است و کانفیگ دستی رسمی نمی‌دهد. معادل واقعی‌اش پروتون رایگان یا حساب مستقیم Mullvad با کانفیگ وایرگارد است.", "accounts"),
        // --- dns ---
        MethodDef("dns_sanction", "DNS تحریم", "Anti-Sanction DNS", "D", 0xFF26A69A, Kind.DNS,
            "فقط DNS عوض می‌شود (مثل شکن) تا تحریم آی‌پی دور زده شود؛ فیلترشکن نیست، ترافیک مستقیم می‌رود و رمز نمی‌شود. لیست DNS با پینگ زنده داخلش است.", "dns"),
        MethodDef("whitedns", "وایت DNS", "WhiteDNS", "W", 0xFFECEFF1, Kind.INFO,
            "تانل DNS است و سرور خودش را می‌خواهد. پروفایل یا مشخصات سرورت را اینجا ذخیره کن؛ بدون سرور، هیچ خروجی‌ای ندارد و دکمهٔ اتصال جعلی نمی‌گذاریم.", "dns"),
        MethodDef("cottendns", "CottenDNS", "CottenDNS", "C", 0xFF8D6E63, Kind.INFO,
            "موتور تانل DNS متن‌باز؛ برای وقتی اینترنت فقط DNS دارد. سرور (VPS + دامنه) لازم دارد؛ مشخصات سرورت را اینجا نگه دار.", "dns"),
        MethodDef("slipnet", "اسلیپ‌نت", "SlipNet", "S", 0xFF546E7A, Kind.INFO,
            "کلاینت تانل DNS/SSH که سرور خودش را می‌خواهد و مجوزی برای باندل‌کردن در برنامهٔ دیگر ندارد. کانفیگ slipnet:// را اینجا نگه دار.", "dns"),
        // --- independent networks ---
        MethodDef("geph", "گف", "Geph", "G", 0xFF5E35B1, Kind.INFO,
            "شبکهٔ مستقل گف؛ هسته‌اش باید از سورس برای اندروید ساخته شود و حساب گف می‌خواهد. در فروشگاه متدها وضعیتش را ببین.", "independent"),
        MethodDef("lantern", "لنترن", "Lantern", "L", 0xFFFFB300, Kind.INFO,
            "لنترن موتور آمادهٔ رسمی برای برنامه‌های دیگر منتشر نمی‌کند و به سرورهای خودش وابسته است؛ سوارشدن روی آن درست نیست. معادل واقعی‌اش هستهٔ sing-box داخل همین برنامه است. اگر خود لنترن را می‌خواهی، برنامهٔ رسمی‌اش را نصب کن.", "independent"),
        MethodDef("urnetwork", "URnetwork", "URnetwork", "U", 0xFF00ACC1, Kind.INFO,
            "شبکهٔ همتا‌به‌همتای داوطلبان با SDK رسمی؛ تمیزترین گزینهٔ باندل‌کردن است و در فاز بعد می‌آید. وضعیتش در فروشگاه متدها هست.", "independent"),
        MethodDef("github_tunnel", "گیت‌هاب تانل", "GitHub Tunnel", "G", 0xFF616161, Kind.INFO,
            "اجرای سرور روی سهمیهٔ رایگان گیت‌هاب خلاف شرایط استفادهٔ گیت‌هاب است و حساب خودت را به خطر می‌اندازد؛ انجامش نمی‌دهیم. معادل تمیزش ورکر کلادفلر خودت است.", "other"),
        MethodDef("gscript", "گوگل اسکریپت", "Google Script", "G", 0xFF43A047, Kind.INFO,
            "Apps Script سوکت خام ندارد؛ فقط رلهٔ HTTP کند می‌شود و تونل کامل نیست. برای روش اضطراری آخر نگه داشته شده.", "other"),
        MethodDef("fronting", "دامین فرانتینگ", "Domain Fronting", "D", 0xFF78909C, Kind.INFO,
            "فرانتینگ کلاسیک روی CDNها بسته شده و نسخهٔ دیگرش نصب گواهی روی گوشی می‌خواهد که امن نیست. معادل مدرنش ECH و ورکر کلادفلر است.", "other"),
        // --- modes & tools ---
        MethodDef("ai", "مخصوص AI", "AI Mode", "✦", 0xFFAB47BC, Kind.AI,
            "برای ChatGPT و Gemini و بقیهٔ هوش مصنوعی‌ها. پیش‌فرض با سایفون از آمریکا خارج می‌شود؛ اگر راه دیگری انتخاب کنی کشور خروجی دست ما نیست.", "modes"),
        MethodDef("game", "گیم بوستر", "Game Booster", "🎮", 0xFFE53935, Kind.GAME,
            "پابجی و بازی آنلاین: اسکن توربو، مسیر UDP کم‌تأخیر، پینگ پایین و ریجستر بهتر.", "modes"),
        MethodDef("telegram", "پروکسی تلگرام", "Telegram Proxy", "✈", 0xFF29B6F6, Kind.TOOL,
            "فهرست پروکسی‌های MTProto، تست واقعی و بازکردن تلگرام با یک لمس. فقط برای خود تلگرام است.", "tools"),
        MethodDef("widget", "ویجت استدیو", "Widget Studio", "▦", 0xFF26C6DA, Kind.TOOL,
            "ویجت صفحهٔ اصلی و کاشی تنظیمات سریع برای وصل و قطع با یک لمس.", "tools"),
        MethodDef("tools", "ابزارها", "Tools", "🛠", 0xFF90A4AE, Kind.TOOL,
            "پینگ، تست DNS، آی‌پی خروجی، اسکن سرور و کلید تازهٔ وارپ.", "tools"),
        MethodDef("store", "استور", "Method Store", "🛒", 0xFFFFCA28, Kind.TOOL,
            "همهٔ روش‌ها با دسته‌بندی، وضعیت نصب و حجم واقعی هسته‌شان؛ همان لیست زبانهٔ «پروتکل‌ها».", "tools"),
    )

    fun byId(id: String): MethodDef = all.firstOrNull { it.id == id } ?: all[0]

    val categories = listOf(
        "smart" to "هوشمند و خودکار",
        "cloudflare" to "کلادفلر و وارپ",
        "xray" to "متدهای Xray و کانفیگ",
        "accounts" to "حساب و پروفایل",
        "dns" to "DNS و تانل DNS",
        "independent" to "شبکه‌های ضدسانسور مستقل",
        "modes" to "حالت‌های ویژه",
        "tools" to "ابزارها",
        "other" to "بخش‌های دیگر",
    )
}
