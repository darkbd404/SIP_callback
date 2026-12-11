# Salam Callback — ব্যক্তিগত মিসড-কল কলব্যাক সিস্টেম

**Salam Caller** Android অ্যাপ + **salam864.shop/callback/** PHP 8 ওয়েব ও অ্যাডমিন প্যানেল।

---

## ১. cPanel / Shared Hosting-এ ওয়েব প্যানেল আপলোড করার নিয়ম

প্রজেক্টে হোস্টিং প্যানেলের কোড ও Android APK কোড আলাদা রাখা হয়েছে:
- **হোস্টিং প্যানেল কোড**: `hosting-panel/` ফোল্ডারে (`hosting-panel/callback/` এবং সরাসরি আপলোডের জন্য `hosting-panel/salam-callback-cpanel.zip`)।
- **Android APK কোড**: রুট ফোল্ডারের `app/`, `gradle/`, `build.gradle.kts`, `settings.gradle.kts`।

1. সবচেয়ে সহজ উপায়: Namecheap cPanel File Manager-এ `/public_html/`-এ গিয়ে `hosting-panel/salam-callback-cpanel.zip` আপলোড করে **Extract** করুন (এতে অটোমেটিক `/public_html/callback/` তৈরি হবে এবং দুটি `.htaccess` ফাইলও ঠিকমতো যাবে)। অথবা `hosting-panel/callback/` ফোল্ডারের সব ফাইল `/public_html/callback/`-এ আপলোড করুন।
2. নিশ্চিত করুন সার্ভারটি **PHP 8.0+** এবং **PDO SQLite** এক্সটেনশন চালু আছে (cPanel -> Select PHP Version -> `pdo_sqlite` চেক করুন)।
3. `data/` ফোল্ডারের পারমিশন `0750` বা `0755` রাখুন যেন PHP সেখানে `salam_callback.sqlite` তৈরি করতে পারে। `data/.htaccess` সরাসরি ব্রাউজার থেকে ডাটাবেস ডাউনলোড বন্ধ রাখবে।
4. MySQL ব্যবহার করতে চাইলে `config.php`-এ `DB_DRIVER = 'mysql'` এবং MySQL তথ্য বসিয়ে দিন।

---

## ২. প্রথমবার অ্যাডমিন সেটআপ (First-Run Setup)

1. ব্রাউজারে যান: `https://salam864.shop/callback/setup.php`
2. ইউজারনেম ও কমপক্ষে **৮ অক্ষরের শক্তিশালী পাসওয়ার্ড** দিয়ে অ্যাডমিন অ্যাকাউন্ট তৈরি করুন।
3. একবার অ্যাডমিন তৈরি হয়ে গেলে `setup.php` নিজেই লক হয়ে যাবে।
4. এরপর `https://salam864.shop/callback/admin/` থেকে অ্যাডমিন প্যানেলে লগইন করতে পারবেন।

---

## ৩. অ্যাপের সাথে ডিভাইস টোকেন সংযুক্ত করা

1. `https://salam864.shop/callback/register.php` থেকে ইউজার অ্যাকাউন্ট তৈরি করুন (অ্যাডমিন প্যানেল থেকে Approve করুন, অথবা `Auto-approve` চালু রাখুন)।
2. ইউজার ড্যাশবোর্ডে (`dashboard.php`) লগইন করে:
   - **ফ্যামিলি নম্বর** (সর্বোচ্চ ৫টি, যেমন `017XXXXXXXX`) যোগ করুন।
   - চাইলে ৪ ডিজিটের **PIN** ও **১–৫০ স্পিড ডায়াল** সেট করুন।
   - উপরের বক্স থেকে **Device Token** কপি করুন।
3. ফোনে **Salam Caller** অ্যাপ খুলুন -> **Settings (সেটিংস)**:
   - আপনার SIP অ্যাকাউন্ট (`sip.amarip.net`, `09649230864`, পাসওয়ার্ড) দিয়ে **Save & Register** করুন।
   - **Server Mode** কার্ডে টোকেন পেস্ট করে **Save Token & Sync** চাপুন।
   - **Server Mode** সুইচ অন করুন।

---

## ৪. ফোনের জরুরি সেটিংস (যেন ব্যাকগ্রাউন্ডে বন্ধ না হয়)

- **Battery Optimization**: অ্যাপ প্রথমবার Server Mode চালু করলে `Ignore Battery Optimizations` চাইবে — **Allow** দিন।
- **Xiaomi / MIUI / Poco**: *Settings -> Apps -> Manage apps -> Salam Caller -> Autostart ON* এবং *Battery saver -> No restrictions*।
- **Oppo / Realme / ColorOS**: *App Info -> Battery usage -> Allow background activity & Allow auto-launch*।
- **Vivo / FuntouchOS**: *iManager -> App manager -> Autostart* চালু করুন ও ব্যাকগ্রাউন্ডে লক করে রাখুন।
- **Wi-Fi**: *Keep Wi-Fi on during sleep -> Always* রাখুন ও ফোন চার্জারে লাগিয়ে রাখুন।

---

## ৫. নিজের বাংলা ভয়েস প্রম্পট (WAV) বসানোর নিয়ম

ডিফল্টভাবে `app/src/main/assets/prompts/` ফোল্ডারে ৮টি WAV ফাইল আছে:
`welcome.wav`, `enter_pin.wav`, `wrong_pin.wav`, `enter_number.wav`, `invalid_number.wav`, `connecting.wav`, `busy.wav`, `goodbye.wav`

নিজের বাংলা ভয়েস বসাতে চাইলে:
- প্রতিটি অডিও **8000 Hz, Mono, 16-bit PCM WAV** ফরম্যাটে রেকর্ড/কনভার্ট করুন (যেমন `ffmpeg -i input.mp3 -ar 8000 -ac 1 -sample_fmt s16 welcome.wav`)।
- কম্পিউটার থেকে ফোনের `Android/data/com.aistudio.salamcaller.v8k2mr/files/prompts/` ফোল্ডারে রাখুন অথবা `app/src/main/assets/prompts/` রিপ্লেস করে APK বিল্ড করুন।

---

## ৬. সমস্যা সমাধান (Troubleshooting)

- **Logcat ট্যাগ**: Android Studio-তে `SALAM_SIP` ও `SALAM_SERVER` ট্যাগ দিয়ে সব কল, DTMF, এবং সিঙ্ক লগ দেখা যাবে।
- **amarip.net ২টি কল**: নিশ্চিত হোন আপনার SIP অ্যাকাউন্টে একসাথে **অন্তত ২টি concurrent call** চালু আছে, নইলে Leg A ও Leg B একসাথে ব্রিজ হবে না।
- **প্যানেলে ফোন Offline দেখায়**: নিশ্চিত করুন টোকেন সঠিক, ফোনে ইন্টারনেট চালু এবং cPanel `.htaccess`-এ `HTTP_AUTHORIZATION` চালু আছে।
- **ভয়েস শোনা যায় না / একদিকে শোনা যায়**: NAT latching স্বয়ংক্রিয়ভাবে কাজ করে; তারপরও সমস্যা হলে Wi-Fi রাউটারে SIP ALG বন্ধ করে দেখুন।

---

## ৭. টেস্টিং চেকলিস্ট (Verification Checklist)

1. ফ্যামিলি নম্বর থেকে ০৯৬ নম্বরে কল -> কলারের ফোন রিং ছাড়াই কেটে যাবে (৪৮৬), সিমের টাকা কাটবে না।
2. ২ সেকেন্ড পর (কনফিগার অনুযায়ী) ফ্যামিলি নম্বরে কলব্যাক আসবে।
3. PIN সঠিক/ভুল ও ৩ বার ভুল পিনে কল কেটে লগ হবে।
4. সরাসরি `01XXXXXXXXX#`, স্পিড ডায়াল `1#..50#`, `000#` রিডায়াল, `001#` শেষ কলার, ভুল নম্বরে `invalid_number`, `*` দিয়ে ইনপুট মুছে ফেলা কাজ করবে।
5. দুই প্রান্তের কথা ৫ মিনিট পর্যন্ত পরিষ্কার শোনা যাবে, সার্ভার ফোনের স্পিকার/মাইক বন্ধ থাকবে।
6. যেকোনো এক পাশ কাটলে অন্য পাশ কেটে যাবে ও প্যানেলে লগ দেখাবে।
7. কল চলাকালীন দ্বিতীয় ফ্যামিলি কল আসলে `486 Busy Here` দিয়ে কেটে `busy` হিসেবে লগ হবে।
8. Wi-Fi বন্ধ করে আবার চালু করলে SIP পুনরায় রেজিস্টার হবে ও প্যানেলে offline -> online দেখাবে।
9. ফোন রিস্টার্ট দিলে Server Mode নিজে থেকেই চালু হবে।
10. Server Mode বন্ধ থাকলে স্বাভাবিক কল, হিস্টোরি, কন্টাক্টস ও রেকর্ডিং আগের মতোই কাজ করবে।
11. অ্যাডমিন প্যানেল থেকে Approve, Block (৬০ সেকেন্ডে সার্ভিস বন্ধ), Reset Password ও CSV এক্সপোর্ট কাজ করবে।
