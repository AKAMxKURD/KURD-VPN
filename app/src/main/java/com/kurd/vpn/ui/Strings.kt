package com.kurd.vpn.ui

/** Instant in-app localization: fa (RTL), en (LTR), ckb Kurdish Sorani (RTL). */
object L {
    var lang: String = "fa"
    val rtl: Boolean get() = lang != "en"

    private val fa = mapOf(
        "welcome" to "به KURD VPN خوش آمدی 🌄",
        "welcome_sub" to "یک لمس، اتصال آزاد. روش دلخواهت را انتخاب کن و دکمهٔ بزرگ را بزن.",
        "methods_list" to "فیلترشکن‌ها",
        "home" to "خانه", "methods" to "روش‌ها", "ai" to "AI", "game" to "گیم",
        "settings" to "تنظیمات", "tools" to "ابزارها",
        "connect" to "اتصال", "disconnect" to "قطع", "connecting" to "در حال اتصال…",
        "connected" to "متصل", "not_connected" to "وصل نیست", "error" to "خطا",
        "country" to "کشور خروجی", "auto" to "خودکار",
        "country_note" to "کشور با فیلتر واقعی خروجی هسته اعمال می‌شود؛ اگر آن کشور در دسترس نباشد، هسته دوباره اسکن می‌کند.",
        "exit" to "خروجی", "ping" to "پینگ", "test" to "تست",
        "ai_title" to "مخصوص AI", "ai_sub" to "فقط سرویس‌های AI · خروجی آمریکا",
        "ai_note" to "برای ChatGPT و Gemini و بقیهٔ هوش مصنوعی‌ها؛ خروجی آمریکا تا خطای منطقه و تحریم نگیری.",
        "ai_services" to "سرویس‌ها", "ai_route" to "راه اتصال",
        "game_title" to "حالت گیم", "game_sub" to "پابجی و بازی آنلاین · پینگ پایین، بدون لگ",
        "game_note" to "اسکن توربو و مسیر UDP کم‌تأخیر برای ریجستر بهتر. نزدیک‌ترین خروجی خودکار انتخاب می‌شود.",
        "scan" to "حالت اسکن", "balanced" to "متعادل", "turbo" to "توربو",
        "proxy_mode" to "حالت پروکسی (بدون VPN دستگاه)",
        "split" to "تقسیم تونل", "log" to "گزارش زنده", "copy" to "کپی",
        "clear" to "پاک کردن", "export" to "فایل txt",
        "aether_manual" to "ساخت دستی کانفیگ Aether",
        "update" to "به‌روزرسانی", "check_update" to "بررسی نسخهٔ جدید",
        "download_install" to "دانلود و نصب", "up_to_date" to "آخرین نسخه را داری ✅",
        "language" to "زبان برنامه", "theme" to "تم و رنگ",
        "dark" to "مشکی", "light" to "سفید", "system" to "سیستم",
        "save" to "ذخیره شد ✅", "search" to "جستجو…",
        "select_iranian" to "انتخاب خودکار ایرانی‌ها 🇮🇷", "clear_all" to "لغو همه",
        "usage" to "مصرف کل", "backup" to "پشتیبان‌گیری", "restore" to "بازگردانی",
        "version" to "نسخه", "start" to "شروع",
    )
    private val en = mapOf(
        "welcome" to "Welcome to KURD VPN 🌄",
        "welcome_sub" to "One tap to a free connection. Pick a method and press the big button.",
        "methods_list" to "Methods",
        "home" to "Home", "methods" to "Methods", "ai" to "AI", "game" to "Game",
        "settings" to "Settings", "tools" to "Tools",
        "connect" to "Connect", "disconnect" to "Disconnect", "connecting" to "Connecting…",
        "connected" to "Connected", "not_connected" to "Not connected", "error" to "Error",
        "country" to "Exit country", "auto" to "Automatic",
        "country_note" to "Country is enforced by the core's real exit filter; if unavailable, the core rescans.",
        "exit" to "Exit", "ping" to "Ping", "test" to "Test",
        "ai_title" to "AI Mode", "ai_sub" to "AI services only · US exit",
        "ai_note" to "For ChatGPT, Gemini and other AI services; US exit to avoid region errors.",
        "ai_services" to "Services", "ai_route" to "Connection route",
        "game_title" to "Game Mode", "game_sub" to "PUBG & online games · low ping, no lag",
        "game_note" to "Turbo scan and low-latency UDP path for better hit registration.",
        "scan" to "Scan mode", "balanced" to "Balanced", "turbo" to "Turbo",
        "proxy_mode" to "Proxy mode (no device VPN)",
        "split" to "Split tunnel", "log" to "Live log", "copy" to "Copy",
        "clear" to "Clear", "export" to "txt file",
        "aether_manual" to "Manual Aether config",
        "update" to "Update", "check_update" to "Check for updates",
        "download_install" to "Download & install", "up_to_date" to "You have the latest version ✅",
        "language" to "Language", "theme" to "Theme & color",
        "dark" to "Dark", "light" to "Light", "system" to "System",
        "save" to "Saved ✅", "search" to "Search…",
        "select_iranian" to "Auto-select Iranian apps 🇮🇷", "clear_all" to "Clear all",
        "usage" to "Total usage", "backup" to "Backup", "restore" to "Restore",
        "version" to "Version", "start" to "Start",
    )
    private val ckb = mapOf(
        "welcome" to "بەخێربێیت بۆ KURD VPN 🌄",
        "welcome_sub" to "یەک دەست لێدان، پەیوەندی ئازاد. شێوازەکەت هەڵبژێرە و دوگمە گەورەکە دابگرە.",
        "methods_list" to "شێوازەکان",
        "home" to "ماڵەوە", "methods" to "شێوازەکان", "ai" to "AI", "game" to "یاری",
        "settings" to "ڕێکخستنەکان", "tools" to "ئامرازەکان",
        "connect" to "پەیوەندی", "disconnect" to "بڕین", "connecting" to "پەیوەندی دەبەسترێت…",
        "connected" to "پەیوەستە", "not_connected" to "پەیوەست نییە", "error" to "هەڵە",
        "country" to "وڵاتی دەرچوون", "auto" to "خۆکار",
        "country_note" to "وڵات بە فلتەری ڕاستەقینەی دەرچوونی ناوکەکە جێبەجێ دەکرێت.",
        "exit" to "دەرچوون", "ping" to "پینگ", "test" to "تاقیکردنەوە",
        "ai_title" to "تایبەت بە AI", "ai_sub" to "تەنیا خزمەتگوزارییەکانی AI · دەرچوونی ئەمریکا",
        "ai_note" to "بۆ ChatGPT و Gemini و AIەکانی تر؛ دەرچوونی ئەمریکا.",
        "ai_services" to "خزمەتگوزارییەکان", "ai_route" to "ڕێگای پەیوەندی",
        "game_title" to "دۆخی یاری", "game_sub" to "پابجی و یاری ئۆنلاین · پینگی نزم",
        "game_note" to "سکانی تۆربۆ و ڕێگای UDPی خێرا.",
        "scan" to "دۆخی سکان", "balanced" to "هاوسەنگ", "turbo" to "تۆربۆ",
        "proxy_mode" to "دۆخی پرۆکسی",
        "split" to "دابەشکردنی تونێل", "log" to "لۆگی زیندوو", "copy" to "کۆپی",
        "clear" to "پاککردنەوە", "export" to "فایلی txt",
        "aether_manual" to "دروستکردنی دەستی کانفیگی Aether",
        "update" to "نوێکردنەوە", "check_update" to "پشکنینی وەشانی نوێ",
        "download_install" to "داگرتن و دامەزراندن", "up_to_date" to "دوایین وەشانت هەیە ✅",
        "language" to "زمان", "theme" to "ڕووکار و ڕەنگ",
        "dark" to "ڕەش", "light" to "سپی", "system" to "سیستەم",
        "save" to "پاشەکەوت کرا ✅", "search" to "گەڕان…",
        "select_iranian" to "هەڵبژاردنی خۆکاری ئێرانییەکان 🇮🇷", "clear_all" to "هەمووی بسڕەوە",
        "usage" to "بەکارهێنانی گشتی", "backup" to "پاشەکەوت", "restore" to "گەڕاندنەوە",
        "version" to "وەشان", "start" to "دەستپێکردن",
    )

    operator fun invoke(key: String): String = when (lang) {
        "en" -> en[key] ?: fa[key] ?: key
        "ckb" -> ckb[key] ?: fa[key] ?: key
        else -> fa[key] ?: key
    }
}
