# تحقیق موتورهای جدید KURD VPN — نسخهٔ 6.1.0

تاریخ تحقیق: ۲۰۲۶-۱۲-۲۳
مبنای پروژه: `app/build.gradle.kts` فعلی (نسخهٔ 6.0.0) — هسته‌های پین‌شده:
aether v2.5.0 (AGPL-3.0)، hev-socks5-tunnel 2.21.0 (MIT)، Xray-core v26.11.9،
sing-box v1.14.10 (GPL-3.0-or-later، با SHA-256 پین‌شده)، هر دو ABI
`arm64-v8a` + `armeabi-v7a`، دانلود باینری رسمی در زمان بیلد و اجرا به‌صورت
`lib*.so` از `nativeLibraryDir`. هر موتور جدید باید با همین الگو جور شود یا
دلیل محکمی برای شکستن الگو داشته باشد.

قانون این سند: «ممکن» یعنی در GitHub Actions (بدون PC کاربر) قابل ساخت/دانلود
است و روی گوشی واقعی قابل اثبات است؛ نه اینکه فقط کامپایل شود. هیچ‌کدام از
این‌ها هنوز روی گوشی کاربر تست نشده‌اند. از کد MLMVPN (GPLv3) هیچ کپی‌ای
نمی‌شود؛ فقط روش یاد گرفته می‌شود.

---

## خلاصهٔ صادقانه

| موتور | حکم | دلیل یک‌خطی |
|---|---|---|
| ShadowTLS | ✅ همین حالا | داخل sing-box پین‌شده هست؛ فقط کانفیگ لازم دارد |
| NaiveProxy | ✅ همین حالا (با تست) | outbound رسمی sing-box روی اندروید؛ اگر باینری پین‌شده stub بود، باینری مستقل klzgrad |
| Brook | ✅ شدنی | Go خالص، ساخت از سورس برای android/arm64+arm در Actions |
| Geph (geph5) | 🟡 شدنی، فاز بعد | Rust، اسکریپت PREBUILD رسمی اندروید دارد؛ حساب رایگان لازم است |
| URnetwork | 🟡 شدنی، فاز بعد | SDK رسمی اندروید (AAR آماده)؛ ولی معماری VpnService خودش را می‌خواهد |
| TrustTunnel | 🟡 شدنی، سخت | کتابخانهٔ اندروید رسمی Apache-2.0؛ ولی VpnService جدا و سرور شخصی لازم دارد |
| OpenVPN | 🟡 شدنی، سخت | AAR رسمی آماده نیست؛ ساخت از سورس ics-openvpn/OpenVPN3 |
| IKEv2 (strongSwan) | 🟠 ممکن ولی سنگین | کتابخانهٔ آماده نیست؛ کل فرانت‌اند اندروید + OpenSSL باید ساخته شود |
| Lantern | 🟠 ممکن ولی پرریسک | هستهٔ جدید radiance = sing-box دوم + وابستگی به بک‌اند خودشان |
| SoftEther | 🟠 نامطمئن | کلاینت اندروید رسمی تازه و آزمایشی است؛ ماژول شخص ثالث GPLv3 |
| Lokinet | ❌ برای 6.1 نه | باینری/AAR آماده نیست، خروجی اینترنت عملاً یک exit آزمایشی |
| MASQUE دیتاگرام | ✅ از قبل هست | Aether روی HTTP/3 همین حالا IP را با QUIC DATAGRAM می‌برد؛ CONNECT-UDP چیز دیگری است و سرور خودش را می‌خواهد |

---

## sing-box پین‌شده (v1.14.10) چه outboundهایی دارد؟

طبق مستندات رسمی sing-box، فهرست outboundها شامل این‌هاست:
`direct, bridge, block, socks, http, shadowsocks, vmess, trojan, wireguard,
hysteria, vless, shadowtls, tuic, hysteria2, anytls, snell, dns, selector,
urltest, naive` (و در نسخه‌های جدیدتر tailcat/tor/ssh هم در فهرست دیده می‌شوند).
منبع: https://sing-box.sagernet.org/configuration/outbound/

یعنی **naive، shadowtls، tuic، hysteria2 و anytls هر پنج‌تا داخل همان
باینری‌ای هستند که پروژه همین حالا دانلود می‌کند**؛ برای هیچ‌کدام هستهٔ جدا
لازم نیست. نکتهٔ مهم فقط NaiveProxy است (پایین). برای بقیه (tuic/hysteria2/
anytls/shadowtls) بیلد رسمی اندروید کافی است و فقط تولید کانفیگ JSON لازم است.

هشدار صادقانه: این فهرست از مستندات نسخهٔ جاری sing-box خوانده شده، نه از
اجرای `sing-box version`/تست کانفیگ روی باینری پین‌شدهٔ پروژه. قبل از اعلام
«کار می‌کند» باید روی گوشی (یا در Actions با اجرای باینری arm64 زیر
qemu/امولاتور) برای هر outbound یک `sing-box check` و اتصال واقعی گرفته شود.

---

## ۱) Lantern

- **حکم:** 🟠 از نظر فنی ممکن، برای 6.1.0 توصیه نمی‌شود.
- **واقعیت امروز:** `getlantern/flashlight` و `getlantern/lantern-client`
  (Flutter + `make android` برای ساخت `liblantern-all.aar`) نسل قدیمی‌اند.
  نسل فعلی: کلاینت `getlantern/lantern` با هستهٔ Go به نام
  `getlantern/radiance` که خودش sing-box + Outline SDK + پروتکل‌های خودشان
  (Samizdat, Reflex, WATER, AmneziaWG, Hysteria2X از طریق
  `getlantern/lantern-box`) را یکجا دارد و TUN را با sing-tun می‌سازد.
  - https://github.com/getlantern/lantern
  - https://github.com/getlantern/radiance
  - https://github.com/getlantern/lantern-box
  - https://github.com/getlantern/lantern-client (قدیمی، GPL-3.0)
- **مجوز:** GPL-3.0 (lantern، radiance، lantern-box، lantern-client).
- **ABI/حجم:** باینری آمادهٔ قابل دانلود برای جاسازی وجود ندارد؛ باید با
  gomobile از سورس AAR ساخته شود. چون radiance خودش یک sing-box کامل است،
  حجم تقریبی AAR چند ده مگابایت (برآورد ۳۰–۶۰MB برای دو ABI) و عملاً
  **sing-box دوم** داخل APK می‌نشیند؛ با sing-box فعلی تداخل پورت/روتینگ و
  حجم دوبرابر می‌آورد.
- **روش ادغام در Actions:** کلون radiance/lantern در تگ پین‌شده، نصب Go+NDK،
  `gomobile bind` برای arm64/arm، تحویل AAR به ماژول اپ. ساخت سنگین و شکننده
  (وابستگی‌های زیاد، codegen، Git LFS در کلاینت قدیمی).
- **سرور/حساب:** پلن رایگان بدون حساب کار می‌کند و سقف روزانه دارد (در بعضی
  کشورهای سانسورشده بدون سقف اعلام شده)؛ انتخاب کشور و دیتای نامحدود Pro است.
  اما نکتهٔ اصلی: radiance برای گرفتن فهرست سرورهای Lantern به بک‌اند
  خودشان (پروویژنینگ/کانفیگ امضاشده) وابسته است. جاسازی آن در اپ شخص ثالث
  یعنی استفاده از زیرساخت رایگانشان بیرون از اپ رسمی؛ هم از نظر شرایط
  استفاده خاکستری است، هم هر تغییر سمت سرورشان می‌تواند بی‌خبر بشکندش.
  حالت «سرور خصوصی» خودشان (lantern-box روی VPS کاربر) تمیز است ولی آن وقت
  دیگر مزیت Lantern (سرور آماده) وجود ندارد و همان sing-box فعلی کافی است.
- **توصیه:** در 6.1.0 نیاید. اگر روزی آمد، فقط به‌صورت «سرور خصوصی lantern-box
  با کانفیگ کاربر» یا با اجازه/شرایط روشن از خودشان؛ نه با تکیه بر فلیت
  رایگانشان.

## ۲) NaiveProxy

- **حکم:** ✅ شدنی؛ بهترین مسیر از داخل sing-box فعلی.
- **منبع رسمی:**
  - outbound رسمی sing-box: https://sing-box.sagernet.org/configuration/outbound/naive/
  - بیلد از سورس و تگ `with_naive_outbound` (پیش‌فرض روشن برای اندروید):
    https://sing-box.sagernet.org/installation/build-from-source/
  - پروژهٔ اصلی: https://github.com/klzgrad/naiveproxy (BSD-3-Clause)
- **جزئیات مهم:** NaiveProxy outbound از sing-box 1.13 به بعد هست و فقط روی
  Apple/Android/Windows و بعضی بیلدهای Linux کار می‌کند. روی اندروید با
  CGO+NDK ساخته می‌شود (cronet داخل باینری لینک می‌شود؛ برخلاف Linux/Windows
  که `libcronet.so/.dll` جدا کنار باینری لازم است). پس باینری اندروید رسمی
  v1.14.10 که پروژه دانلود می‌کند **باید** naive را داشته باشد — ولی این
  «باید» است، نه اثبات: اولین قدم پیاده‌سازی، تست یک کانفیگ naive واقعی روی
  گوشی است. اگر خطای stub/not included داد، پلن B آماده است:
- **پلن B (باینری مستقل):** ریلیزهای klzgrad/naiveproxy برای اندروید به‌صورت
  APK پلاگین (برای Exclave/husi/NekoBox) منتشر می‌شوند، هر چهار ABI
  (armeabi-v7a, arm64-v8a, x86, x86_64). در Actions می‌شود APK پلاگین تگ
  پین‌شده را دانلود کرد، `libnaive.so` هر ABI را بیرون کشید و مثل بقیهٔ
  هسته‌ها اجرا کرد؛ خروجی‌اش SOCKS5 محلی است و با hev فعلی جور می‌شود.
  حجم تقریبی: استک شبکهٔ Chromium است؛ برآورد ۱۰–۲۰MB برای هر ABI
  (قبل از پین‌کردن، حجم asset واقعی ریلیز چک شود).
- **مجوز:** BSD-3-Clause (خود NaiveProxy)؛ sing-box GPL-3.0-or-later.
- **سرور/کانفیگ:** سرور آمادهٔ رایگان ندارد. سرور = Caddy با فورک
  forwardproxy (شاخهٔ naive) + دامنه و گواهی معتبر واقعی (گواهی self-signed
  رفتار ترافیک را عوض می‌کند و هدف NaiveProxy را خراب می‌کند؛ مستندات
  sing-box صریحاً هشدار داده). یعنی این روش «کانفیگی» است: کاربر آدرس،
  یوزر/پسورد و SNI می‌دهد. TLS اجباری است؛ فقط `server_name/certificate/
  certificate_path/ech` پشتیبانی می‌شود. حالت QUIC (HTTP/3) هم دارد.
- **توصیه:** در 6.1.0 به‌عنوان نوع کانفیگ جدید روی sing-box اضافه شود
  (بدون هستهٔ جدید، بدون حجم اضافه). تست اول روی گوشی تعیین می‌کند پلن B
  لازم است یا نه.

## ۳) ShadowTLS

- **حکم:** ✅ شدنی و ساده؛ همین حالا داخل sing-box هست.
- **منبع:** https://sing-box.sagernet.org/configuration/outbound/ (نوع
  `shadowtls`) و صفحهٔ outbound آن در همان مستندات.
- **مجوز/ABI/حجم:** همان sing-box (GPL-3.0-or-later)، هر دو ABI فعلی، حجم
  اضافه صفر.
- **مکانیزم و کانفیگ:** ShadowTLS به‌تنهایی پروکسی نیست؛ لایهٔ حمل است.
  outbound داخلی (معمولاً Shadowsocks) با `detour` به outbound ‏shadowtls
  وصل می‌شود؛ shadowtls دست‌دهی TLS واقعی با یک سایت پوششی (SNI) انجام
  می‌دهد. نسخهٔ ۳ توصیه می‌شود (پسورد لایهٔ بیرونی + کلید پروکسی داخلی، دو
  راز جدا). UDP از راه UDP-over-TCP داخل Shadowsocks می‌گذرد.
- **سرور:** سرور شخصی لازم است (sing-box سمت سرور با inbound ‏shadowtls v3 +
  inbound داخلی روی loopback). سرور رایگان آماده ندارد؛ روش کانفیگی است.
- **توصیه:** در 6.1.0 کنار NaiveProxy به‌عنوان نوع کانفیگ اضافه شود؛ ارزان‌ترین
  برد این فهرست است.

## ۴) Brook

- **حکم:** ✅ شدنی با ساخت از سورس.
- **منبع رسمی:** https://github.com/txthinking/brook — GPL-3.0.
- **واقعیت باینری آماده:** ریلیزهای جدید Brook عمدتاً APK اندروید (یونیورسال،
  حدود ۱۴۳MB در ریلیز v20270101 طبق فهرست assetها) و باینری ویندوز می‌دهند؛
  باینری CLI جدا برای android/arm64 مثل قدیم (`brook_linux_arm64` و
  `brook_linux_arm7` در ریلیزهای ۲۰۱۷–۲۰۱۸) دیگر مسیر اصلی نیست. پس دانلود
  مستقیم باینری اندروید از ریلیز رسمی قابل اتکا نیست.
- **روش درست در Actions:** Brook یک برنامهٔ Go است؛ در تگ پین‌شده کلون و با
  `GOOS=android GOARCH=arm64` و `GOARCH=arm GOARM=7` (CGO خاموش) باینری CLI
  ساخته و به‌صورت `libbrook.so` بسته‌بندی شود؛ دقیقاً مثل الگوی فعلی هسته‌ها.
  مسیر دقیق پکیج CLI در تگ انتخابی باید هنگام پیاده‌سازی از ساختار ریپو
  خوانده شود (در فورک‌های اندرویدی `cli/brook` دیده می‌شود) و بیلد باید
  fail شود اگر باینری ساخته نشد. خروجی کلاینت SOCKS5 محلی می‌دهد
  (`brook client -s host:port -p pass --socks5 127.0.0.1:...`) و با hev
  فعلی کار می‌کند. حالت‌های ws/wss/quic هم دارد.
- **حجم تقریبی:** باینری Go استریپ‌شده برآورد ۸–۱۵MB برای هر ABI (پکیج
  Termux آن حدود ۶.۳MB فشرده برای aarch64 است؛ عدد نهایی بعد از اولین بیلد
  معلوم می‌شود).
- **سرور/کانفیگ:** سرور شخصی Brook (`brook server -l :9999 -p ...`) یا لینک
  `brook://` لازم است؛ شبکهٔ رایگان آماده ندارد. روش کانفیگی است.
- **توصیه:** کاندیدای خوب 6.1.0 یا بلافاصله بعدش؛ تنها موتور این فهرست که هم
  هستهٔ جدا می‌آورد هم ساختش ساده و قابل پیش‌بینی است.

## ۵) TrustTunnel (AdGuard)

- **حکم:** 🟡 شدنی ولی معماری‌اش با الگوی فعلی اپ فرق دارد؛ فاز بعد.
- **منبع رسمی:**
  - پروتکل و سرور: https://github.com/TrustTunnel/TrustTunnel (Apache-2.0)
  - کتابخانه و CLI کلاینت: https://github.com/TrustTunnel/TrustTunnelClient
    (Apache-2.0) — شامل آداپتر اندروید در `platform/android/lib`
  - اپ Flutter: https://github.com/TrustTunnel/TrustTunnelFlutterClient
    (Apache-2.0)
  - معرفی رسمی: https://adguard-vpn.com/en/blog/adguard-vpn-protocol-goes-open-source-meet-trusttunnel.html
- **کتابخانهٔ اندروید:** بله، رسمی است: AAR با namespace ‏`com.adguard.trusttunnel`،
  minSdk 26، compileSdk 35، NDK و CMake، هستهٔ C++ ‏(`trusttunnel_android`).
  انتشارش روی GitHub Packages با مختصات
  `com.adguard.trusttunnel:trusttunnel-client-android` است و گرفتنش از
  GitHub Packages نیازمند توکن (PAT با read:packages) است — برای بیلد عمومی
  کاربر دردسر دارد. مسیر تمیزتر در Actions: ساخت همان ماژول
  `platform/android/lib` از سورس در تگ پین‌شده (NDK+CMake روی رانر هست).
- **مشکل معماری:** کتابخانه VpnService خودش را دارد و TUN را خودش می‌سازد؛
  مثل هسته‌های فعلی «SOCKS5 بده، hev وصل کند» نیست. یعنی یا باید VpnService
  دوم با هماهنگی کامل با `KurdVpnService` فعلی بیاید (فقط یکی در هر لحظه
  فعال است؛ اندروید همین را تحمیل می‌کند) یا حالت پروکسی‌اش بررسی شود.
  این بزرگ‌ترین هزینهٔ ادغامش است، نه بیلدش.
- **حجم تقریبی:** AAR با هستهٔ C++ برای دو ABI برآورد ۵–۱۵MB.
- **سرور/کانفیگ:** سرور TrustTunnel شخصی (Linux/macOS) + فایل کانفیگ TOML
  endpoint لازم است. کلاینت‌های موبایل رسمی گواهی self-signed را قبول
  نمی‌کنند؛ گواهی معتبر عمومی لازم است. به سرورهای AdGuard VPN وصل نمی‌شود
  (آن سرویس حساب خودش را می‌خواهد و این پروتکلِ باز، راه ورود به آن نیست).
- **توصیه:** پروتکل خوبی است (TLS روی HTTP/2 و HTTP/3، TCP+UDP+ICMP) و
  مجوزش بهترین این فهرست است؛ ولی برای وقتی که معماری «موتور با VpnService
  خودش» یک بار برای URnetwork/TrustTunnel طراحی شود. در 6.1.0 نیاید.

## ۶) IKEv2 با strongSwan

- **حکم:** 🟠 ممکن، ولی سنگین‌ترین ادغام این فهرست بعد از Lokinet.
- **منبع رسمی:** https://github.com/strongswan/strongswan — GPL-2.0-or-later
  (با استثنای لینک OpenSSL). مستند ساخت اپ اندروید:
  https://docs.strongswan.org/docs/6.0/os/androidVpnClientBuild.html
- **کتابخانهٔ آماده:** ندارد. چیزی که هست اپ کامل اندروید در
  `src/frontends/android` است. ساختش در Actions یعنی: آماده‌سازی سورس
  (`./autogen.sh && ./configure && make dist`)، ساخت استاتیک OpenSSL برای
  همهٔ ABIها با اسکریپت رسمی `src/frontends/android/openssl/build.sh`
  (متغیرهای `ANDROID_NDK_ROOT` و `OPENSSL_SRC`، پیش‌فرض با Docker و با
  `NO_DOCKER` بدون آن)، بعد ndk-build و Gradle. خود strongSwan در CI خودش
  (GitHub Actions) نسخهٔ اندروید را می‌سازد، پس شدنی بودنش ثابت شده؛ اما
  برداشتن فقط کتابخانه‌ها (libcharon و دوستان) و نوشتن چسب Java/Kotlin
  دورشان یعنی عملاً بازسازی بخش بزرگی از اپ رسمی، زیر GPL.
- **ABI/حجم:** هر دو ABI فعلی شدنی است؛ حجم بومی برآورد چند مگابایت برای هر
  ABI (OpenSSL استاتیک داخلش است).
- **سرور/کانفیگ:** پروفایل IKEv2 لازم است: سرور، هویت، EAP یوزر/پسورد یا
  گواهی کلاینت. سرور رایگان آماده ندارد (بعضی VPNهای رایگان پروفایل IKEv2
  می‌دهند ولی کانفیگشان دستی وارد می‌شود). UDP 500/4500 در ایران اغلب
  فیلتر/محدود است؛ ارزش ضدسانسورش از بقیهٔ فهرست کمتر است.
- **توصیه:** در 6.1.0 نیاید. فقط اگر کاربر مشخصاً پروفایل IKEv2 داشته باشد و
  بخواهد، به‌عنوان پروژهٔ جدا با زمان خودش.

## ۷) SoftEther

- **حکم:** 🟠 نامطمئن؛ کلاینت اندروید رسمی تازه است.
- **منبع رسمی:** https://github.com/SoftEtherVPN/SoftEtherVPN (نسخهٔ
  Developer، Apache-2.0) که حالا پوشهٔ `SoftEtherVPN-Android` و فایل
  `BUILD_ANDROID.md` دارد؛ نسخهٔ Stable:
  https://github.com/SoftEtherVPN/SoftEtherVPN_Stable (Apache-2.0) و
  دانلودها در https://www.softether-download.com/ — سرور روی
  Windows/Linux/Mac/FreeBSD/Solaris است و اندروید در فهرست «پشتیبانی‌شده»
  آمده، اما این عمدتاً یعنی وصل‌شدن با پروتکل‌های دیگر (L2TP/OpenVPN/SSTP).
- **ساخت اندروید رسمی:** طبق BUILD_ANDROID.md نیازمند JDK 21، SDK/NDK جدید
  (android-36، NDK 30، CMake 4.1.2) و vcpkg برای ساخت
  openssl/libsodium/zlib برای bionic است؛ بیلد اول حدود ده دقیقه فقط برای
  vcpkg. روی Actions شدنی است ولی با toolchain فعلی پروژه (compileSdk 35)
  ناهماهنگ و خروجی‌اش اپ کامل است، نه کتابخانهٔ تمیز.
- **گزینهٔ شخص ثالث:** ماژول
  https://github.com/hoang-rio/SoftEther-Android-Module (کد اصلی GPLv3،
  OpenSSL 3.6.5 از پیش ساخته‌شده برای arm64-v8a/armeabi-v7a/x86/x86_64،
  TCP و UDP/RUDP) که در اپ VPN Gate Connector استفاده می‌شود. کار می‌کند
  ولی وابستگی به پروژهٔ کوچک شخص ثالث + باینری OpenSSL کامیت‌شده، برای
  هستهٔ امنیتی انتخاب خوبی نیست مگر با بازبینی کامل.
- **سرور/کانفیگ:** سرور SoftEther شخصی یا سرورهای عمومی VPN Gate (رایگان،
  کیفیت و امنیتشان متغیر، DHCP لازم). روش کانفیگی/سرورمحور است.
- **توصیه:** در 6.1.0 نیاید. اگر روزی آمد، اول یک spike جدا: ساخت
  SoftEtherVPN-Android رسمی در Actions و تست اتصال واقعی به یک سرور
  VPN Gate؛ تا آن تست رد نشده هیچ قولی داده نشود.

## ۸) Lokinet

- **حکم:** ❌ برای 6.1.0 نه؛ عملاً ناممکن در چارچوب این پروژه.
- **منبع رسمی:** https://github.com/oxen-io/lokinet — GPL-3.0، C++، پوشهٔ
  `jni` دارد و README از APK اندروید با VpnService حرف می‌زند، اما باینری یا
  AAR آماده و پایدار برای جاسازی منتشر نمی‌شود؛ ساختش یعنی کلون recursive و
  کامپایل کل استک C++ (CMake + وابستگی‌ها) برای دو ABI در Actions، با
  ریسک بالای شکست و حجم بزرگ (برآورد ده‌ها مگابایت).
- **مشکل اصلی حتی اگر ساخته شود:** Lokinet شبکهٔ `.loki` است، نه VPN آماده.
  اینترنت معمولی فقط از «exit node» می‌گذرد و خروجی عمومی شناخته‌شده عملاً
  همان `exit.loki` آزمایشی بنیاد Oxen است (برای وب‌گردی پایه؛ بعضی exitها
  کد احراز می‌خواهند). یعنی یک نقطهٔ شکست و گلوگاه واحد، سرعت پایین
  onion-routing، و هیچ انتخاب کشوری. منبع:
  https://github.com/oxen-io/oxen-docs-gitbook/blob/HEAD/products-built-on-oxen/lokinet/exit-nodes.md
  و https://www.lokinet.org/faq
- **توصیه:** رد شود. اگر کاربر اصرار داشت، صادقانه گفته شود چرا: نه باینری
  آماده دارد، نه خروجی اینترنت قابل اتکا.

## ۹) MASQUE دیتاگرام

- **حکم:** ✅ از قبل داخل Aether هست؛ چیز جدیدی برای اضافه‌کردن نیست، فقط
  اسم‌گذاری باید درست شود.
- **توضیح:** MASQUE خانوادهٔ مکانیزم است:
  - **CONNECT-IP** (RFC 9484): بسته‌های خام IP داخل HTTP؛ روی HTTP/3 به‌صورت
    **QUIC DATAGRAM frame** و روی HTTP/2 به‌صورت DATAGRAM capsule. این همان
    چیزی است که WARP کلادفلر و Aether فعلی استفاده می‌کنند
    (`--masque`، و روی H2 با کپسول). پس «دیتاگرام» روی H3 همین حالا فعال است
    و UDP داخل تونل بدون retransmit اضافه می‌گذرد.
  - **CONNECT-UDP** (RFC 9298): فقط یک فلو UDP به یک مقصد مشخص، برای
    پروکسی‌کردن QUIC مرورگر و مانند آن. endpoint وارپ کلادفلر CONNECT-IP
    است، نه CONNECT-UDP؛ Aether هم فلگی برای CONNECT-UDP ندارد و اضافه‌کردنش
    یعنی سرور MASQUE شخصی خودمان، بدون هیچ مزیت برای کاربر نسبت به
    CONNECT-IP فعلی.
  - منابع: https://blog.cloudflare.com/masque-now-powers-1-1-1-1-and-warp-apps-dex-available-with-remote-captures
    و https://github.com/CluvexStudio/Aether
- **توصیه:** در UI/مستندات، MASQUE روی H3 با عنوان درست «دیتاگرام (QUIC)»
  معرفی شود و روی H2 «کپسول (TCP)»؛ موتور تازه‌ای ساخته نشود. اگر روزی
  سرور شخصی MASQUE مطرح شد، CONNECT-UDP آن وقت معنا پیدا می‌کند.

## ۱۰) OpenVPN

- **حکم:** 🟡 شدنی با ساخت از سورس؛ AAR رسمی آماده وجود ندارد.
- **منابع رسمی:**
  - OpenVPN for Android (ics-openvpn): https://github.com/schwabe/ics-openvpn
    — GPL-2.0؛ خودش صریح می‌گوید «کتابخانه برای پروژه‌های دیگر نیست» و هر
    ساخت روی آن باید سورسش را طبق GPL منتشر کند.
  - OpenVPN3 (هستهٔ OpenVPN Connect): سورس در
    https://github.com/OpenVPN/openvpn3 ، مجوز AGPL-3.0 یا MPL-2.0
    (https://openvpn.github.io/openvpn3/md_LICENSE.html). بایندینگ Java با
    SWIG دارد ولی AAR رسمی آماده منتشر نمی‌شود.
  - AARهای شخص ثالث روی Maven (مثل `io.github.tim06:openvpn`) وجود دارند و
    هر چهار ABI را دارند، اما منبعشان رسمی نیست؛ برای هستهٔ امنیتی بدون
    بازبینی کامل سورس و بازسازی از روی آن، توصیه نمی‌شوند.
- **روش ادغام در Actions:** کلون ics-openvpn در تگ پین‌شده با ساب‌ماژول‌ها،
  نصب SDK/NDK/CMake و swig، ساخت بخش بومی (minivpn + libopenvpn) برای
  arm64/arm و برداشتن باینری‌ها به‌صورت `lib*.so`؛ چسب مدیریت (management
  interface، دادن fd تون به پروسه) باید در اپ نوشته شود و این بخش، کار
  اصلی است نه بیلد. حجم برآوردی چند مگابایت برای هر ABI.
- **سرور/کانفیگ:** فایل `.ovpn` کاربر (با گواهی‌های inline) یا سرورهای
  عمومی VPN Gate. روش کانفیگی است؛ UDP و TCP هر دو.
- **توصیه:** ارزشش واقعی است (کانفیگ‌های OpenVPN زیادند) ولی بعد از
  بردهای ارزان 6.1.0. فاز جدا با تست روی چند کانفیگ واقعی (از جمله
  cipherهای قدیمی که OpenVPN3 رد می‌کند و ics-openvpn قبول می‌کند؛ همین
  دلیل انتخاب ics-openvpn به‌جای OpenVPN3 است).

## ۱۱) Geph (geph5)

- **حکم:** 🟡 شدنی؛ بهترین کاندیدای «شبکهٔ آمادهٔ رایگان» بعد از بردهای ارزان.
- **منابع رسمی:**
  - هسته: https://github.com/geph-official/geph5 — Rust، مجوز کلی MPL-2.0
    (کتابخانه‌های سطح پایین ISC)؛ باینری‌ها: `geph5-client`, `geph5-exit`,
    `geph5-bridge`, `geph5-broker`.
  - اپ اندروید: https://github.com/geph-official/geph-android — Kotlin،
    ساب‌ماژول geph5 و اسکریپت `PREBUILD.sh` که باینری‌های بومی را می‌سازد و
    در `jniLibs` می‌گذارد؛ ABIهایش armeabi-v7a و arm64-v8a است، دقیقاً
    همان دو ABI پروژه.
- **باینری آماده:** ریلیزهای geph5 برای اندروید باینری جدا نمی‌دهند (آخرین
  ریلیز کلاینت قدیمی است)؛ مسیر درست ساخت از سورس است: در Actions نصب Rust
  و NDK، اجرای منطق PREBUILD رسمی (یا cargo با تارگت‌های
  `aarch64-linux-android` و `armv7-linux-androideabi`) و بسته‌بندی
  `geph5-client` به‌صورت `libgeph.so`. خروجی کلاینت SOCKS5/HTTP محلی است و
  با hev فعلی جور می‌شود. حجم برآوردی باینری Rust استریپ‌شده ۱۰–۲۰MB برای
  هر ABI؛ زمان بیلد Rust در Actions قابل توجه است و باید کش شود.
- **حساب/سرور:** شبکهٔ آمادهٔ خودشان است (bridge + exit). حساب لازم است ولی
  رایگان و بدون ایمیل/شماره ساخته می‌شود (یوزر/پسورد یا راز حساب)؛ پلن
  رایگان سرعت محدود و سرور کمتر دارد. کانفیگ YAML کلاینت شامل
  `exit_constraint` (کشور یا auto)، broker و credentials است؛ یعنی اپ باید
  صفحهٔ ورود Geph و انتخاب کشور داشته باشد و راز حساب فقط روی گوشی کاربر
  بماند.
- **توصیه:** فاز بعد از 6.1.0، به‌عنوان روش مستقل «Geph» با ورود کاربر.
  قبل از پیاده‌سازی، یک spike بیلد در Actions برای سنجش زمان/حجم و تست
  اتصال با حساب رایگان واقعی لازم است؛ بدون آن تست، قول اتصال داده نشود.

## ۱۲) URnetwork

- **حکم:** 🟡 شدنی و رسمی‌ترین SDK این فهرست؛ هزینه‌اش معماری است.
- **منابع رسمی:**
  - SDK: https://github.com/urnetwork/sdk — MPL-2.0، فایل
    `build-android.sh` دارد.
  - پروتکل/کلاینت: https://github.com/urnetwork/connect — MPL-2.0.
  - راهنمای SDK: https://ur.io/docs/getting-started-sdk
- **کتابخانهٔ اندروید:** بله، AAR آمادهٔ رسمی: asset ریلیزهای
  `github.com/urnetwork/build` با نام `URnetworkSdk-<version>.aar`، پکیج
  `com.bringyour.sdk`، حداقل API 24، و کتابخانه‌های arm64-v8a،
  armeabi-v7a و x86_64 داخلش است. در Actions فقط دانلود AAR پین‌شده و
  چک‌سام لازم است؛ ساخت از سورس هم ممکن است (gomobile + NDK) ولی لازم نیست.
  حجم AAR برآوردی چند ده مگابایت برای سه ABI است (عدد دقیق از asset ریلیز
  پین‌شده خوانده شود؛ x86_64 را می‌شود هنگام بسته‌بندی حذف کرد تا حجم کم شود).
- **معماری:** برعکس هسته‌های فعلی، SDK خودش موتور اتصال است: اپ VpnService
  را اعلام می‌کند، `establish()` می‌گیرد و fd تون را به SDK می‌دهد و
  `IoLoop` داخل Go پمپ می‌کند. یعنی باید داخل `KurdVpnService` فعلی شاخهٔ
  جدا برای URnetwork طراحی شود و با مسیر hev/SOCKS قاطی نشود.
- **حساب/سرور:** شبکهٔ آمادهٔ خودشان با خروجی دستگاه‌های اعضا؛ انتخاب
  کشور/شهر واقعی است ولی به آنلاین‌بودن ارائه‌دهنده بستگی دارد. حساب لازم
  است؛ Instant Account با یک ضربه و بدون ایمیل ساخته می‌شود (عبارت
  بازیابی دارد) و پلن رایگان سقف روزانه دارد. حالت «ارائه» (اشتراک
  پهنای باند کاربر) پیش‌فرض خاموش است و در ادغام ما باید خاموش بماند و
  فقط با انتخاب صریح کاربر روشن شود.
- **توصیه:** فاز بعد، هم‌زمان با طراحی «موتور با TUN خودش» که TrustTunnel
  هم از آن سود می‌برد. برای 6.1.0 که هدفش برد سریع و کم‌ریسک است، نیاید.

---

## توصیهٔ نهایی برای 6.1.0

1. **ShadowTLS + NaiveProxy به‌عنوان نوع کانفیگ روی sing-box فعلی** — بدون
   هستهٔ جدید، بدون حجم اضافه، فقط تولید کانفیگ و UI. اول تست naive روی
   گوشی؛ اگر باینری پین‌شده naive نداشت، پلن B (باینری klzgrad از APK
   پلاگین رسمی) اجرا شود.
2. **Brook با ساخت از سورس Go در Actions** — تنها هستهٔ تازهٔ این نسخه؛
   الگویش دقیقاً مثل هسته‌های فعلی است (SOCKS5 + hev).
3. **اصلاح نام‌گذاری MASQUE** — H3 یعنی دیتاگرام از قبل هست؛ موتور تازه‌ای
   برای «MASQUE دیتاگرام» ساخته نشود.
4. **فاز بعد (6.2 به بعد):** Geph (ساخت Rust + ورود حساب رایگان)، بعد
   URnetwork و TrustTunnel با طراحی مشترک «موتور با TUN خودش»، بعد OpenVPN
   از سورس ics-openvpn.
5. **رد یا تعویق نامحدود:** Lokinet (رد)، Lantern روی فلیت رایگانشان (رد؛
   فقط سرور خصوصی)، IKEv2 و SoftEther (فقط با درخواست مشخص و spike جدا).

نکتهٔ مجوز کلی: پروژه همین حالا sing-box (GPL-3.0-or-later) و aether
(AGPL-3.0) را پخش می‌کند؛ اضافه‌شدن Brook (GPL-3.0) یا strongSwan
(GPL-2.0-or-later) از نظر جنس مجوز چیز تازه‌ای تحمیل نمی‌کند، به شرطی که
سورس اپ و اطلاعیه‌های مجوز همراه APK منتشر شوند. TrustTunnel (Apache-2.0)،
NaiveProxy (BSD-3-Clause)، Geph و URnetwork (MPL-2.0) از این نظر سبک‌ترند.
