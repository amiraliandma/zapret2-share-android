# Zapret Share (Android, arm64-v8a)

اپ اندروید سبک برای اشتراک اینترنت ضدDPI روی شبکهٔ محلی، بر پایهٔ [zapret2](https://github.com/bol-van/zapret2).

- فقط یک دکمه: **اتصال / قطع اتصال**
- هیچ تنظیمی ندارد؛ همیشه روی پورت **10808** و روی همهٔ اینترفیس‌ها (`0.0.0.0`) شیر می‌کند
- بعد از وصل شدن، آدرس لَن زیر دکمه نوشته می‌شود، مثل `192.168.1.103:10808`
- اپ روی گوشی یک پروکسی **SOCKS5 + HTTP** باز می‌کند (فقط TCP، بدون احراز هویت) و ترافیک خروجی را از `nfqws2` (zapret2) عبور می‌دهد

## دانلود و نصب

از صفحهٔ ریلیزها APK را بگیرید: [zapret-share-arm64-v8a.apk](https://github.com/amiraliandma/zapret2-share-android/releases/latest/download/zapret-share-arm64-v8a.apk) (حدود ۳۷۰ کیلوبایت)

یا از artifact آخرین اجرای [Actions](https://github.com/amiraliandma/zapret2-share-android/actions) (فایل zip را باز کنید و APK داخلش را نصب کنید).

## پیش‌نیازها

- گوشی **arm64-v8a** با اندروید ۷ به بالا
- **روت (Magisk / KernelSU / APatch)** — `nfqws2` به‌عنوان root و با iptables/NFQUEUE کار می‌کند. بار اول که اتصال را بزنید، سوپرنویسور درخواست دسترسی root می‌دهد؛ Allow کنید.

## نحوهٔ استفاده

1. اپ را نصب و باز کنید.
2. **اتصال** را بزنید و درخواست root را تأیید کنید.
3. زیر دکمه آدرسی مثل `192.168.1.103:10808` ظاهر می‌شود.
4. بقیهٔ دستگاه‌های همان وای‌فای این آدرس را به‌عنوان پروکسی **SOCKS5** یا **HTTP** بدهند:

```
curl -x socks5h://192.168.1.103:10808 https://example.com
curl -x http://192.168.1.103:10808 https://example.com
```

برای خاموش کردن، دکمهٔ **قطع اتصال** را بزنید (پروکسی بسته می‌شود، `nfqws2` کشته می‌شود و قواعد iptables حذف می‌شوند).

## چه چیزی داخل اپ است

| بخش | توضیح |
|---|---|
| `nfqws2` | باینری رسمی zapret2 v1.0.9 برای arm64-v8a (توسط GitHub Actions از سورس رسمی بیلد می‌شود) |
| `assets/lua/` | `zapret-lib.lua` و `zapret-antidpi.lua` از مخزن رسمی v1.0.9 |
| `assets/nfqws2.args` | استراتژی نمونهٔ رسمی (`preset2_example.cmd`) سازگارشده برای NFQUEUE: HTTP، TLS یوتیوب، TLS عمومی، QUIC |
| `assets/start.sh` / `stop.sh` | ساخت/حذف قواعد iptables (mangle، زنجیره‌های `ZAPRET2_POST`/`ZAPRET2_PRE`، صف ۲۰۰) و اجرای `nfqws2` |
| `ProxyServer.java` | پروکسی SOCKS5 (CONNECT) + HTTP (CONNECT و فوروارد ساده) با سوکت‌های خالص |
| `MainActivity.java` | همان یک دکمه |

اپ در `/data/local/tmp/zapret2` کپی و اجرا می‌شود؛ لاگ `nfqws2` در همان مسیر (`nfqws2.log`) است و با `logcat -s nfqws2` هم می‌توانید ببینید.

## ساخت (GitHub Actions)

ورک‌فلوی `.github/workflows/build.yml` در هر push روی `main`:

1. سورس `bol-van/zapret2` را در تگ `v1.0.9` می‌گیرد.
2. با NDK، باینری `nfqws2` را برای `arm64-v8a` می‌سازد (luajit2 و libmnl/libnfnetlink/libnetfilter_queue استاتیک، با `-Oz` و LTO).
3. باینری + فایل‌های lua را داخل assets اپ می‌گذارد.
4. با Gradle 8.11.1 / AGP 8.7.3 / JDK 17، APK ریلیز را با R8 (minify + shrinkResources) می‌سازد.
5. `zapret-share-arm64-v8a.apk` را به‌عنوان artifact آپلود می‌کند.

## نکات و محدودیت‌ها

- **فقط TCP** از طریق پروکسی به اشتراک گذاشته می‌شود؛ UDP (تماس صوتی دیسکورد، بازی‌ها) پشتیبانی نمی‌شود. خود گوشی چون `nfqws2` روی خروجی‌اش فعال است از QUIC هم عبور می‌کند.
- **بدون احراز هویت**: هر کسی در همان شبکه می‌تواند از پروکسی استفاده کند. پورت را روی اینترنت باز نکنید.
- **پریست نمونه است**: ممکن است روی اپراتور شما نیاز به تیون با `blockcheck2` داشته باشد. آرگومان‌ها در `app/src/main/assets/nfqws2.args` هستند (هر خط یک آرگومان).
- قواعد iptables روی همهٔ گوشی‌ها یکسان نیست (مثلاً ماژول `connbytes` یا `iptables` نسخهٔ قدیمی). اگر اتصال برقرار نشد، محتوای `/data/local/tmp/zapret2/nfqws2.log` و `logcat` را ببینید.
- اپ هیچ کتابخانهٔ خارجی ندارد (فقط `android.jar`) و برای کم‌حجم ماندن با Java خالص نوشته شده است.

## اعتبار

zapret2 © bol-van — مجوز MIT. این پروژه فقط یک پوستهٔ اندرویدی برای آن است.
