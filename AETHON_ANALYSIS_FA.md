# تحلیل Aethon VPN v2.2.0 — برای KURD VPN

> روش: فقط بازرسی ایستا (مانیفست، رشته‌های dex و منابع، فهرست و نوع فایل‌های
> بومی). هیچ کد/دارایی از APK کپی نشده و هیچ رمز/کلیدی در این گزارش نیست.
> برنامه با R8 مبهم‌سازی شده؛ جاهایی که از رشته‌ها قطعی نیست، صریح گفته شده.

## خلاصه در یک جمله

Aethon یک رابط گرافیکی اندرویدی (Kotlin + Views/Material، نه Compose) برای
هستهٔ متن‌باز **Aether v2.3.0** است: هسته به‌صورت پروسهٔ جدا اجرا می‌شود و
SOCKS5/HTTP محلی می‌دهد؛ در حالت «VPN دستگاه» یک `VpnService` + پل
**hev-socks5-tunnel (JNI)** ترافیک TUN را به آن SOCKS می‌رساند. پروتکل‌ها
همه از خانوادهٔ WARP کلادفلرند (MASQUE / WireGuard / Gool / MIM) به‌علاوهٔ
زنجیرهٔ سایفون و Tor روی همان تونل. هیچ سرور/اشتراک پولی خودش ندارد.

## مشخصات APK

| مورد | مقدار |
|---|---|
| فایل | `Aethon-VPN-v2.2.0-Android-universal_2_xzbj.apk` (بازبینی مجدد 2026-12-23؛ تحلیل نخست روی نسخهٔ هم‌نام با پسوند `_5cq8` بود) |
| SHA-256 فایل | `20a909d50565ed9addd4de408507456cf27931858dc6ba8d2c2a6a908c1ff58f` |
| حجم | 70,548,401 بایت (67.28 MiB)؛ 817 فایل، بازشده 167,886,563 بایت (160.1 MiB) که 156.61 MiB آن فقط `lib/` است |
| پکیج | `io.github.hamvex.aethergui` — کلاس‌ها زیر `com.firstham.aethergui` |
| نسخه | versionName `2.2.0`، versionCode `29` |
| SDK | minSdk 26 (اندروید 8)، target/compile 35 |
| ABI | واقعاً universal: `arm64-v8a` + `armeabi-v7a` + `x86_64` (بدون x86) |
| dex | یک `classes.dex` به حجم 1.68 MiB، 1692 کلاس؛ R8 (نام کلاس‌ها/منابع کوتاه و مبهم، فقط نقاط ورود خوانا) |
| بیلد | AGP 8.7.3، Kotlin + coroutines 1.7.3، Material 1.12.0، AppCompat 1.7.0، Room 2.6.1، WorkManager 2.10.0 |
| زبان رابط | انگلیسی + فارسی کامل (با RTL و جابه‌جایی فوری) |
| پشتیبان‌گیری | `allowBackup=false`؛ خروجی تنظیمات JSON دستی (بدون اعتبارنامه) |

حجم بزرگ تقریباً تماماً از تکرار هسته‌ها برای ۳ ABI است؛ خود برنامه
(dex + منابع) کمتر از ۴ MiB است. برای KURD VPN یعنی: خروجی per-ABI
(split) حجم دانلود کاربر را به حدود یک‌سوم می‌رساند.

## هسته‌های بومی (`.so`ها)

در هر ABI دقیقاً ۴ فایل هست. نکتهٔ کلیدی: سه‌تای اول **کتابخانه نیستند؛
فایل اجرایی‌اند که با پسوند `.so` بسته‌بندی شده‌اند** تا اندروید آن‌ها را
در `nativeLibraryDir` استخراج کند (`extractNativeLibs=true`) و برنامه
بتواند اجراشان کند. فقط hev کتابخانهٔ JNI واقعی است.

| فایل | arm64-v8a | armeabi-v7a | x86_64 | ماهیت |
|---|---|---|---|---|
| `libaether.so` | 18.03 MiB | 12.76 MiB | 19.88 MiB | اجرایی PIE (Rust) — هستهٔ Aether **v2.3.0** |
| `libpsiphon-tunnel-core.so` | 19.94 MiB | 20.31 MiB | 21.48 MiB | اجرایی استاتیک Go (go1.26.3) — Psiphon Console Client |
| `liblyrebird.so` | 14.00 MiB | 13.56 MiB | 15.76 MiB | اجرایی استاتیک Go (go1.22.12) — پلاگین انتقال Tor (lyrebird) |
| `libhev-socks5-tunnel.so` | 0.33 MiB | 0.22 MiB | 0.33 MiB | کتابخانهٔ JNI واقعی (`hev/htproxy/TProxyService`) |

داخل `libaether.so` (از رشته‌هایش): MASQUE روی quiche/HTTP-3 و HTTP/2،
WireGuard روی boringtun، کلاینت Tor داخلی **arti** (Rust)، ECH، اسکن
دروازه، ثبت هویت WARP. یعنی Tor جدا باینری ندارد؛ فقط پلاگین‌های
انتقالش (lyrebird: ‏obfs4/meek_lite/snowflake/webtunnel) فایل جدا هستند.
نسخهٔ دقیق psiphon/lyrebird از رشته‌ها درنیامد (فقط نسخهٔ Go معلوم است).

`assets/` تقریباً خالی است: فقط فایل‌های لایسنس
(psiphon ‏GPL-3.0، hev ‏MIT، و xray/sing-box/tun2proxy/wintun) و
baseline profile. **هشدار:** با اینکه لایسنس Xray و sing-box داخل APK
هست، هیچ باینری/کد Xray یا sing-box در آن نیست (نه `.so` جدا، نه رشته‌ای
داخل aether)؛ این لایسنس‌ها به‌احتمال زیاد بقایای بستهٔ لایسنس‌های هسته
هستند. Aethon هیچ پروتکل Xrayای (VLESS/VMess/…) ندارد.

## مانیفست: سرویس‌ها و مجوزها

کامپوننت‌های خود برنامه (بقیه AndroidX/WorkManager/Room است):

- `MainActivity` (لانچر) و `AppSelectionActivity` (انتخاب برنامه برای
  تونل تقسیمی؛ با جستجو و نمایش برنامه‌های سیستمی).
- `AetherVpnService` — ‏`BIND_VPN_SERVICE`، فورگراند از نوع specialUse
  («Aethon VPN tunnel»)، `stopWithTask=false`.
- `AethonTileService` — کاشی تنظیمات سریع (toggle).
- `AethonWidgetProvider` — ویجت وصل/قطع.
- `AppUpdateReceiver` + `UpdateWorker` + FileProvider — به‌روزرسانی
  درون‌برنامه‌ای از ریلیزهای GitHub پروژهٔ خودش، با بررسی checksum و
  گواهی امضای APK قبل از نصب.
- مجوزها: `INTERNET`، `ACCESS_NETWORK_STATE`، `FOREGROUND_SERVICE` +
  `FOREGROUND_SERVICE_SPECIAL_USE`، `POST_NOTIFICATIONS`، `WAKE_LOCK`،
  `RECEIVE_BOOT_COMPLETED`، `REQUEST_INSTALL_PACKAGES` (برای آپدیت) و
  مجوز داخلی خودش. مجوز خطرناک دیگری (موقعیت/مخاطب/حافظه) ندارد.
- `usesCleartextTraffic=false` + networkSecurityConfig اختصاصی.

## چطور وصل می‌شود (معماری واقعی)

دو حالت اتصال دارد:

**۱) VPN دستگاه (پیش‌فرض):**

```
اپ‌ها → TUN (VpnService) → hev (JNI، فایل hev.yml) → SOCKS5 محلی 127.0.0.1:1819
      → پروسهٔ libaether.so → دروازهٔ WARP (MASQUE/WireGuard/…)
```

- برنامه هسته را با `ProcessBuilder` از `nativeLibraryDir/libaether.so`
  اجرا می‌کند و همهٔ تنظیمات را با **متغیر محیطی `AETHER_*`** به آن
  می‌دهد (فهرست پایین). قبل از اجرا، SHA-256 و ELF بودن هسته بررسی
  می‌شود («Aether Core integrity error») و پروسهٔ جاماندهٔ قبلی پاک
  می‌شود.
- مسیر باینری‌های کمکی صریح به هسته داده می‌شود:
  `AETHER_PSIPHON_BIN` ← ‏`nativeLibraryDir/libpsiphon-tunnel-core.so` و
  `AETHER_TOR_PT` ← ‏`nativeLibraryDir/liblyrebird.so`. هسته خودش آن‌ها
  را به‌عنوان پروسهٔ فرزند اجرا می‌کند. **همین نکته درمان خطای
  «psiphon-tunnel-core not found in nativeLibraryDir/pt/PATH» در KURD
  VPN است: نباید به PATH یا پوشهٔ `pt` تکیه کرد؛ مسیر مطلق فایل `.so`
  در nativeLibraryDir باید صریح پاس داده شود.**
- TUN: آدرس `198.18.0.1` و `fc00::1`، ‏MTU قابل تنظیم/خودکار،
  `addRoute`/`addDnsServer`/`addAllowedApplication`/
  `addDisallowedApplication` برای تونل تقسیمی. IPv6 هم داخل تونل
  گرفته می‌شود (`2000::/3`) وقتی شبکهٔ زیرین IPv6 سراسری دارد.
- hev با کانفیگ تولیدی `hev.yml` کار می‌کند: ‏`icmp: reply`،
  ‏`connect-timeout: 15000`، ‏`task-stack-size: 32768`، ‏`udp: udp`،
  لاگ warn. آمار ترافیک از `TProxyGetStats` خوانده می‌شود؛ توقف پل با
  مهلت ۴ ثانیه‌ای و انتظار برای آزاد شدن پورت‌ها مدیریت می‌شود.
- پورت‌های محلی ثابت‌اند: SOCKS5 ‏`1819`، HTTP ‏`1818`، Tor SOCKS
  ‏`1821` و پورت‌های داخلی زنجیرهٔ حریم خصوصی (1822/1824/1825 و…).
  قرارداد عمومی همیشه `127.0.0.1:1819` است و زنجیرهٔ سایفون/Tor پشت
  همان پورت قرار می‌گیرد تا TUN دست نخورد.
- «متصل» فقط بعد از اثبات ترافیک واقعی (HTTPS از داخل تونل) اعلام
  می‌شود، نه با باز شدن سوکت. کشور خروج بعد از اتصال فقط اطلاع‌رسانی
  است و معیار پذیرش نیست. هنگام خرابی: بازیابی خودکار با استفادهٔ
  مجدد از دروازهٔ سالم، تا ۴ بار «re-roll» نقطهٔ پایانی، بعد اتصال
  مجدد کامل؛ حالت fail-closed ترافیک را مسدود نگه می‌دارد تا نشت نکند.

**۲) حالت پروکسی:** بدون TUN و بدون مجوز VPN؛ فقط SOCKS5 ‏`1819` و
HTTP ‏`1818` محلی برای برنامه‌هایی که پروکسی می‌پذیرند. ترکیب‌های
«+سایفون/+تور» در این حالت پنهان‌اند.

## پروتکل‌ها و روش‌ها

| روش | مکانیزم | وضعیت در همین نسخه |
|---|---|---|
| Smart Connect | تست واقعی MASQUE و WireGuard و WARP-in-WARP و انتخاب بر اساس امتیاز (دست‌دهی/تأخیر/DNS/اتلاف/پایداری) | ✅ |
| MASQUE | WARP روی HTTP/3 (QUIC/UDP) یا HTTP/2 (TCP)؛ پیش‌فرض HTTP/2، افت خودکار H3→H2 | ✅ |
| WireGuard | WARP کلاسیک روی UDP | ✅ |
| gool / WIW | دو حالت: «Gool روی MASQUE» (هویت WireGuard داخل MASQUE، خروج معمولاً خارجی، پیش‌فرض نصب تازه) و «Gool کلاسیک» (WireGuard در WireGuard) | ✅ |
| MIM | MASQUE در MASQUE (دو پرش، IP دو پرش باید متفاوت باشد) | ✅ |
| ‏+ Psiphon (زنجیره) | کل ترافیک اول تونل WARP، بعد سایفون؛ خروج = سایفون. حمل‌ونقل Auto/Direct و انتخاب کشور خروج (فهرست کشور + کد دستی دوحرفی) | ✅ (Auto/Direct) |
| ‏+ Tor | Tor داخلی هسته (arti) که از داخل تونل حمل می‌شود؛ SOCKS جدا روی `1821` برای برنامه‌های سازگار — طبق متن خودش **کل ترافیک دستگاه را از Tor رد نمی‌کند** | ✅ پایه |
| Psiphon Only / CDN / Reverse | سایفون بدون WARP یا حمل‌ونقل CDN | ❌ صریحاً مسدود/غیرفعال («DNS bootstrap blocked»، ‏CDN ‏۰/۶) |
| Tor پیشرفته (پل‌ها، منابع رله، HTTP) | — | ❌ مسدود تا اعتبارسنجی بیشتر |
| Exit Location (اجبار کشور خروج WARP) | — | ❌ مسدود؛ باگ ترتیب راه‌اندازی هسته |
| Zero Trust سازمانی | حساب تیمی کلادفلر با توکن ثبت‌نام یا service token + دروازهٔ سازمان | ✅ ولی نیازمند حساب سازمانی خود کاربر |

پیش‌فرض نصب تازه/بازنشانی: **WireGuard + Psiphon**. هیچ سرور اختصاصی،
اشتراک، یا حساب کاربری برای استفادهٔ شخصی وجود ندارد؛ هویت WARP روی
دستگاه ثبت و نگه داشته می‌شود و اگر کلادفلر ردش کند خودکار تازه ثبت
می‌شود (قابل خاموش‌کردن).

## تنظیمات (از رشته‌های رابط و متغیرهای محیطی هسته)

بخش‌ها: اتصال/پیکربندی‌ها، پروتکل‌های پیشرفته، حریم خصوصی و امنیت،
شبکه و مسیریابی، پروکسی و زنجیره، عملکرد، سازمان/Zero Trust،
پشتیبان‌گیری، به‌روزرسانی، اعلان‌ها، پوسته/زبان، کاشی تنظیمات سریع.
برای هر کنترل راهنمای فارسی/انگلیسی داخل برنامه هست.

- **اتصال:** حالت (VPN دستگاه/پروکسی)، پروتکل، روش MASQUE ‏(H2/H3)،
  حالت اسکن دروازه (Turbo/Balanced/Thorough/Verified/Stealth/Ironclad)،
  اتصال هنگام باز شدن برنامه، بازیابی/اتصال مجدد سریع، رد کردن بررسی
  اتصال (پیش‌فرض خاموش)، زمان‌های اعتبارسنجی/راه‌اندازی/بازیابی.
- **دروازه‌های دستی:** peer سفارشی MASQUE/WireGuard، دروازهٔ HTTP/2،
  دو پرش WIW و MIM، endpoint داخلی Gool روی MASQUE.
- **پنهان‌سازی:** الگوی ترافیک WireGuard (سبک/متعادل/تهاجمی/آیرون‌کلد،
  با قفل‌کردن الگو)، شکستن ClientHello ‏HTTP/2 (اندازهٔ قطعه و تأخیر،
  شکستن داخل نام سرور)، ECH ‏(خودکار/خاموش/سفارشی base64 + resolver و
  دامنهٔ کلید)، GREASE، مجموعه‌رمز TLS 1.2، گروه‌های کلید TLS، بررسی
  گواهی با پین کلادفلر، دست‌دهی جایگزین HTTP/3، ‏QUIC v2، ‏API
  ثبت‌نام از مسیر شکسته‌شده.
- **شبکه/مسیریابی:** تونل تقسیمی شامل/حذف برنامه‌ها (+سیستمی)،
  DNS سفارشی و محافظت از نشت DNS، مسیریابی Private DNS، سنجش
  SNI/Host، قواعد مسدود/مستقیم مقصد (دامنه، `full:`، ‏`keyword:`،
  ‏CIDR، ‏`port:`، ‏`private`؛ مسدود مقدم است)، نوع آدرس
  (IPv4/IPv6/هر دو)، MTU خودکارِ سنجیده‌شده روی شبکه یا دستی 1280–1500.
- **پروکسی:** آدرس SOCKS/HTTP محلی قابل تغییر در حالت VPN، پروکسی
  بالادستی (`socks5://` یا `http://`، با هشدار رمزنگاری‌نشدن HTTP)،
  اشتراک LAN به‌صورت SOCKS5 با اعتبارنامهٔ یک‌بارمصرف و سقف ۲۴ اتصال.
- **عملکرد/پیشرفته:** پروفایل منابع هسته (خودکار/کم/متوسط/زیاد)،
  keepalive وایرگارد (پیش‌فرض ۵ث) و HTTP/2 ‏(۱۵/۲۰)، خنک‌شدن endpoint
  ‏(۳۰۰ث)، حد سکوت تونل (۱۰ث)، مهلت باز شدن اتصال (۳۰ث)، بازبینی کشور
  خروج (۶۰ث)، لاگ آمار هسته، آدرس ثبت‌نام WARP API، جایگزینی هویت
  ردشده.
- **امنیت:** کلید قطع/fail-closed (مسدود ماندن مسیرها اگر برنامه
  ناگهانی بایستد)، هشدار قطع محافظت، پشتیبان JSON بدون اعتبارنامه و
  بدون URL پروکسی بالادستی.
- **برنامه:** پوستهٔ روشن/تیره/سیستم، زبان EN/FA فوری، به‌روزرسانی
  خودکار (چک پس‌زمینه، دانلود روی Wi-Fi، نصب پس از تأیید checksum و
  گواهی)، کاشی QS، ویجت، بازنشانی تنظیمات با حفظ زبان/پوسته.

متغیرهای محیطی‌ای که رابط به هسته می‌دهد (نام‌ها؛ مقدارها تنظیم کاربر
است): `AETHER_PROTOCOL`، ‏`AETHER_SCAN`، ‏`AETHER_SOCKS`،
‏`AETHER_HTTP_PROXY`، ‏`AETHER_MASQUE_HTTP2` و خانوادهٔ
`AETHER_MASQUE_*` ‏(peer/fragment/keepalive/mtu/startup)،
‏`AETHER_WG_*` ‏(keepalive/cooldown/stale)، ‏`AETHER_GOOL_MODE/INNER`،
‏`AETHER_WIW_*`، ‏`AETHER_MIM_*`، ‏`AETHER_PEER`، ‏`AETHER_NOIZE`،
‏`AETHER_ECH*`، ‏`AETHER_TLS_*`، ‏`AETHER_DISABLE_GREASE`،
‏`AETHER_API_FRAGMENT`، ‏`AETHER_DNS`، ‏`AETHER_ROUTE_BLOCK/DIRECT/SNIFF`،
‏`AETHER_PSIPHON*` ‏(bin/bind/http/mode/region/dir)،
‏`AETHER_TOR*` ‏(bind/http/dir/pt/bridges/relays)، ‏`AETHER_UPSTREAM`،
‏`AETHER_TEAM` و توکن‌های سازمانی، ‏`AETHER_EXIT_LOC*`،
‏`AETHER_QUICK_RECONNECT`، ‏`AETHER_PERF_PROFILE`، ‏`AETHER_LOG_LEVEL`،
‏`AETHER_STATS`، ‏`AETHER_CONFIG` ‏(`aether.toml`).

## طراحی صفحه‌ها (تا حد قابل تشخیص از منابع)

- فریم‌ورک: Views سنتی + Material 3 (AppCompat، ‏BottomSheet/SideSheet،
  دراور ناوبری)، نه Compose. یک View سفارشی به نام `ConnectionOrbView`
  دارد — گوی/حلقهٔ مرکزی صفحهٔ خانه.
- صفحهٔ خانه: گوی اتصال + دکمهٔ CONNECT/DISCONNECT، وضعیت و مرحله‌های
  اتصال («اسکن دروازه»، «ایمن‌سازی مسیر»، «بررسی ترافیک»)، مکان/کشور
  خروج، شمارندهٔ دانلود/آپلود و زمان اتصال، پینگ.
- «پیکربندی‌ها» (پروتکل و روش MASQUE مستقیم زیر آن) و «تنظیمات بیشتر»
  با بخش‌های بالا؛ هر گزینه راهنمای متنی دارد و صفحهٔ «راهنما» توضیح
  همهٔ کنترل‌ها را یکجا می‌دهد. گزینه‌های ناموجود همان‌جا با برچسب
  «مسدود/غیرفعال» و دلیل نمایش داده می‌شوند، نه پنهان و نه جعلی.
- صفحهٔ انتخاب برنامه (جستجو، انتخاب همه/پاک‌کردن، نمایش سیستمی)،
  درباره (اعتبار Aether/CluvexStudio و سازندهٔ رابط)، لاگ اتصال.
- چیدمان/رنگ دقیق از منابع مبهم‌شده قابل بازیابی مطمئن نیست؛ برای
  دیدن ظاهر واقعی باید روی گوشی نصب و اسکرین‌شات گرفته شود.

## چه چیزهایی را می‌شود قانونی و درست به KURD VPN اضافه کرد

اصل: هسته‌ها را از **ریلیز رسمی خودشان هنگام بیلد** بگیر (مثل حالا)،
نه از داخل این APK استخراج کن؛ کد/متن/دارایی رابط Aethon کپی نشود.

1. **رفع باگ سایفون (مهم‌ترین):** مسیر مطلق
   `nativeLibraryDir/libpsiphon-tunnel-core.so` و
   `nativeLibraryDir/liblyrebird.so` را با `AETHER_PSIPHON_BIN` /
   `AETHER_TOR_PT` به هسته بده و `extractNativeLibs=true` نگه دار.
   Aethon دقیقاً همین کار را می‌کند و به PATH/`pt` تکیه ندارد.
2. **ترکیب‌های پروتکل به‌صورت یک اجرای هسته:** ‏MASQUE/WG/gool/MIM و
   «+سایفون»/«+تور» گزینه‌های همان پروسهٔ aetherند، نه هستهٔ جدا؛
   پیش‌فرض WireGuard+Psiphon و صادقانه مسدود نشان‌دادن
   Psiphon Only/CDN/Tor-پل/Exit-Location تا وقتی واقعاً تست نشده‌اند.
3. **تنظیمات نگاشت‌شده به env هسته** (فهرست بالا): اسکن، H2/H3 و
   افت خودکار، ECH، fragment، noize، قواعد route-block/direct/sniff،
   DNS، upstream، perf، زمان‌بندی‌ها — همه مکانیزم واقعی هسته‌اند و
   فقط UI می‌خواهند.
4. **Smart Connect امتیازی:** تست واقعی چند پروتکل و انتخاب با
   امتیاز شفاف (دست‌دهی/تأخیر/DNS/اتلاف/پایداری) + اعلام «متصل» فقط
   پس از اثبات HTTPS داخل تونل.
5. **MTU خودکار سنجیده‌شده** روی شبکهٔ فعلی + دستی 1280–1500.
6. **پایداری:** بررسی SHA-256/ELF هسته پیش از اجرا، پاک‌کردن پروسهٔ
   جامانده، انتظار آزادشدن پورت هنگام توقف، re-roll نقطهٔ پایانی و
   بازیابی با دروازهٔ سالم، fail-closed واقعی.
7. **حالت پروکسی** (بدون TUN) و **اشتراک LAN** با اعتبارنامهٔ
   یک‌بارمصرف و سقف اتصال، روی همان SOCKS هسته.
8. **پشتیبان/بازیابی JSON** بدون اعتبارنامه، کاشی QS و ویجت،
   به‌روزرسانی از ریلیز GitHub خودمان با تأیید checksum + گواهی امضا.
9. **خروجی per-ABI** برای کم‌کردن حجم (universal ‏۶۷ MiB است؛ نسخهٔ
   arm64 تنها حدود یک‌سوم آن می‌شود) و نگه‌داشتن لایسنس‌ها
   (Psiphon ‏GPL-3.0 با ذکر منبع، hev ‏MIT، لایسنس هستهٔ Aether طبق
   ریپوی خودش) داخل برنامه.

## بسته / غیرقابل استفاده

- **خود رابط Aethon** (کد، متن راهنما، دارایی و طراحی): لایسنسش از
  داخل APK مشخص نیست؛ کپی نشود، فقط ایده و مکانیزم.
- **باینری‌های داخل این APK** به‌عنوان منبع بیلد: از ریلیز رسمی
  بالادستی گرفته شوند، نه استخراج از APK ثالث.
- **ورودی‌های سرور سایفون** داخل هسته‌اند و استخراج/بازاستفاده از
  آن‌ها انجام نمی‌شود؛ سایفون فقط از مسیر رسمی هستهٔ aether فعال شود.
- **Zero Trust** بدون حساب سازمانی خود کاربر کار نمی‌کند؛ ورود
  ایمیلی در این رابط هم «غیرفعال» است.
- **Psiphon Only، CDN، Reverse، پل‌های Tor و اجبار کشور خروج** در
  همین نسخه توسط خود سازنده مسدودند؛ در KURD VPN هم نباید دکمهٔ
  فعال جعلی داشته باشند.
- **Xray/sing-box در این برنامه وجود ندارد** (فقط فایل لایسنشان هست)؛
  از Aethon چیزی برای آن روش‌ها به دست نمی‌آید.
- ثبت هویت WARP تابع شرایط کلادفلر است و فقط از مسیر خود هسته انجام
  می‌شود؛ دورزدن محدودیت‌های آن موضوع این تحلیل نیست.

## صادقانه: چه چیزهایی خوانا نبود

- کد برنامه R8 شده و دیکامپایل انجام نشده؛ ترتیب دقیق اجرای مراحل
  اتصال و مقادیر پیش‌فرض داخلی از رشته‌ها و متن راهنما بازسازی شده،
  نه از خواندن کد.
- نسخهٔ دقیق psiphon-tunnel-core و lyrebird، فهرست دقیق کشورهای
  سایفون، و رنگ/چیدمان دقیق صفحه‌ها از این بازرسی قطعی نیست.
- رفتار زمان اجرا روی دستگاه تست نشده؛ ادعاهای «مسدود/کار می‌کند»
  نقل متن خود برنامه است، نه نتیجهٔ آزمایش ما.
- گواهی امضای APK و هویت امضاکننده بررسی نشد.

## بازبینی مجدد فایل `_2_xzbj` (2026-12-23، فقط `unzip -l` و `strings`)

این فایل دوباره مستقل بررسی شد و با تحلیل بالا یکی است: حجم کل، تعداد
فایل‌ها (817)، اندازهٔ تک‌تک `.so`ها در هر ۳ ABI، `classes.dex`
(1,761,248 بایت) و فهرست `assets/` (فقط ۶ فایل لایسنس +
baseline profile، مجموع 62,625 بایت) دقیقاً با جدول‌های بالا برابرند؛
یعنی همان بیلد v2.2.0 است و فقط نام فایل فرق دارد. مواردی که در این
بازبینی مستقیم از رشته‌ها تأیید شدند:

- **پکیج/نسخه:** `io.github.hamvex.aethergui`، کلاس‌ها
  `com.firstham.aethergui`، رشتهٔ نسخهٔ رابط `2.2.0` و هستهٔ داخلی
  `aether 2.3.0` (رشتهٔ «Verified Aether Core v2.3.0 SHA-256…» در dex).
- **`.so`ها:** در هر ABI همان ۴ فایل جدول بالا. نوع ELF هم تأیید شد:
  `libaether.so` و `libhev-socks5-tunnel.so` از نوع DYN/PIE و
  `libpsiphon-tunnel-core.so` و `liblyrebird.so` از نوع EXEC (اجرایی
  مستقل Go؛ به‌ترتیب go1.26.3 و go1.22.12). پس سه‌تای اول اجرایی‌اند که
  با پسوند `.so` بسته‌بندی شده‌اند و فقط hev کتابخانهٔ JNI واقعی است.
- **سرویس‌ها/مجوزها (از رشته‌های مانیفست):** `MainActivity`،
  `AppSelectionActivity`، `AetherVpnService` با `BIND_VPN_SERVICE` و
  توضیح فورگراند «Aethon VPN tunnel»، `AethonTileService` (کاشی QS)،
  `AethonWidgetProvider`، `AppUpdateReceiver` و FileProvider؛ مجوزها:
  `INTERNET`، `ACCESS_NETWORK_STATE`، `FOREGROUND_SERVICE` +
  `FOREGROUND_SERVICE_SPECIAL_USE`، `POST_NOTIFICATIONS`، `WAKE_LOCK`،
  `RECEIVE_BOOT_COMPLETED`، `REQUEST_INSTALL_PACKAGES` و مجوز داخلی
  خودش. مجوز خطرناک دیگری دیده نشد.
- **پیکربندی (نام متغیرهای محیطی در dex؛ فقط نام‌ها، بدون مقدار):**
  `AETHER_PROTOCOL`، `AETHER_SCAN`، `AETHER_SOCKS`،
  `AETHER_HTTP_PROXY`، خانوادهٔ `AETHER_MASQUE_*`، `AETHER_WG_*`،
  `AETHER_GOOL_MODE/INNER`، `AETHER_WIW_*`، `AETHER_MIM_*`،
  `AETHER_PEER`/`AETHER_GATEWAY`، `AETHER_NOIZE`، `AETHER_ECH*`،
  `AETHER_TLS_*`، `AETHER_DNS`، `AETHER_ROUTE_BLOCK/DIRECT/SNIFF`،
  `AETHER_PSIPHON*` (از جمله `BIN`/`BIND`/`HTTP`/`MODE`/`REGION`)،
  `AETHER_TOR*` (از جمله `BIND`/`HTTP`/`PT`/`BRIDGES`/`RELAYS`)،
  `AETHER_EXIT_LOC*`، `AETHER_UPSTREAM`، `AETHER_TEAM` و متغیرهای
  اعتبار سازمانی Zero Trust (مقدارشان در گزارش نیامده)،
  `AETHER_QUICK_RECONNECT`، `AETHER_PERF_PROFILE`، `AETHER_CONFIG`.
- **روش‌ها/حالت اسکن در رشته‌ها:** `masque`، `gool` («Gool over
  MASQUE»)، `MASQUE-in-MASQUE`، کلیدهای `psiphon_chain_auto` /
  `psiphon_chain_direct` / `psiphon_chain_cdn` / `psiphon_only` /
  `psiphon_reverse` / `psiphon_region` و `tor_bridge`، و حالت‌های اسکن
  `turbo` / `balanced` / `thorough` / `verified` / `stealth` /
  `ironclad`. کشور خروج سایفون با `AETHER_PSIPHON_REGION` و کلید
  `psiphonTransport`/`psiphonRegion` در رابط است؛ اجبار کشور خروج WARP
  (`AETHER_EXIT_LOC`) طبق متن خود برنامه مسدود است (بخش پروتکل‌ها).
- **چطور وصل می‌شود (تأیید پورت‌ها از رشته‌ها):** قرارداد عمومی محلی
  SOCKS5 روی `127.0.0.1:1819` و HTTP روی `127.0.0.1:1818` است؛ پورت‌های
  داخلی زنجیره `1821`/`1822`/`1824`/`1825` هم در رشته‌ها هست و پیام
  هسته می‌گوید بعد از آماده‌شدن سایفون، همان `1819` از سایفون بیرون
  می‌رود (زنجیره پشت پورت ثابت، TUN دست‌نخورده). TUN با آدرس
  `198.18.0.1` و `fc00::1` و کانفیگ تولیدی `hev.yml` به SOCKS محلی
  پل می‌خورد؛ در حالت پروکسی TUN نیست و فقط همان دو پورت محلی بازند.
  فایل پیکربندی هسته `aether.toml` است.

در این بازبینی هیچ فایلی از APK استخراج/کپی نشد (فقط خواندن جریانی با
`unzip -p` + `strings`)، کد برنامهٔ KURD VPN دست نخورد و هیچ
رمز/کلیدی در گزارش نیست.
