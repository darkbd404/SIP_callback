<?php
declare(strict_types=1);
require_once __DIR__ . '/config.php';
start_secure_session('SALAM_USER_SESSID');
$pdo = get_pdo();

if (!admin_exists($pdo)) {
    header('Location: setup.php');
    exit;
}

if (!empty($_SESSION['user_id'])) {
    header('Location: dashboard.php');
    exit;
}

$motherNumber = get_setting($pdo, 'mother_number', '09649230864');

$err = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    verify_csrf();
    $mobileRaw = trim((string)($_POST['mobile'] ?? ''));
    $pass = (string)($_POST['password'] ?? '');
    $mobile = normalize_bd_number($mobileRaw) ?? $mobileRaw;
    $acctKey = 'user:' . $mobile;

    if (is_rate_limited($pdo, $acctKey)) {
        $err = 'অনেকবার ভুল চেষ্টা করা হয়েছে। অনুগ্রহ করে ১৫ মিনিট পর আবার চেষ্টা করুন।';
    } else {
        $stmt = $pdo->prepare("SELECT id, password_hash, status FROM users WHERE mobile = ?");
        $stmt->execute([$mobile]);
        $user = $stmt->fetch();

        if (!$user || !password_verify($pass, (string)$user['password_hash'])) {
            record_failed_login($pdo, $acctKey);
            $err = 'মোবাইল নম্বর অথবা পাসওয়ার্ড ভুল হয়েছে।';
        } elseif ($user['status'] === 'blocked') {
            $err = 'আপনার অ্যাকাউন্ট ব্লক করা হয়েছে। অ্যাডমিনের সাথে যোগাযোগ করুন।';
        } elseif ($user['status'] === 'pending') {
            $err = 'আপনার অ্যাকাউন্টটি এখনো অ্যাডমিনের অনুমোদনের অপেক্ষায় রয়েছে।';
        } else {
            clear_failed_logins($pdo, $acctKey);
            session_regenerate_id(true);
            $_SESSION['user_id'] = (int)$user['id'];
            header('Location: dashboard.php');
            exit;
        }
    }
}
?>
<!doctype html>
<html lang="bn">
<head>
  <meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
  <title>Salam Callback — জিরো-কস্ট মিসড-কল কলব্যাক</title>
  <link rel="stylesheet" href="assets/style.css">
</head>
<body>
  <div class="container">
    <div class="topbar">
      <div class="brand">
        <span>Salam Callback</span>
        <span class="badge badge-green">মাদার নাম্বার: <?= h($motherNumber) ?></span>
      </div>
      <div class="flex-row">
        <button type="button" class="btn btn-outline btn-sm" id="themeBtn">থিম</button>
        <a class="btn btn-green btn-sm" href="register.php">রেজিস্টার</a>
        <a class="btn btn-outline btn-sm" href="admin/">অ্যাডমিন</a>
      </div>
    </div>

    <!-- Hero + Login Grid -->
    <div class="hero-card">
      <div class="hero-grid">
        <div>
          <div class="mother-pill">মাদার নাম্বার: <?= h($motherNumber) ?> • Salam Callback</div>
          <h1 style="margin:0 0 10px 0;font-size:1.75rem;">ইন্টারনেট ছাড়াই জিরো-কস্ট মিসড কল ও নিজস্ব IP নাম্বারে কলব্যাক</h1>
          <p class="muted" style="margin:0 0 14px 0;">
            আপনার নিবন্ধিত বা ফ্যামিলির ৫টি নাম্বার থেকে শুধু <strong><?= h($motherNumber) ?></strong> নাম্বারে একটি মিসড কল দিন—সিম থেকে ১ পয়সাও কাটবে না! ২ সেকেন্ডের মধ্যেই আপনার নিজস্ব SIP/IP নাম্বার থেকে কলব্যাক আসবে।
          </p>
          <div class="flex-row">
            <a class="btn btn-green" href="register.php">নতুন অ্যাকাউন্ট খুলুন</a>
            <a class="btn btn-outline" style="color:#f8fafc;border-color:#475569;" href="#how-it-works">সিস্টেম কীভাবে কাজ করে?</a>
          </div>
        </div>

        <div class="card" style="margin-bottom:0;color:var(--text);">
          <h3 style="margin-bottom:10px;">ইউজার লগইন</h3>
          <?php if ($err !== ''): ?><div class="alert alert-err"><?= h($err) ?></div><?php endif; ?>
          <form method="post">
            <input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>">
            <label>মোবাইল নম্বর (BD)</label>
            <input type="text" name="mobile" required placeholder="017XXXXXXXX">
            <label>পাসওয়ার্ড</label>
            <input type="password" name="password" required>
            <button class="btn" type="submit" style="width:100%;">লগইন করুন</button>
          </form>
          <div style="margin-top:12px;display:flex;justify-content:space-between;flex-wrap:wrap;gap:8px;">
            <a class="muted" href="register.php">নতুন অ্যাকাউন্ট খুলুন</a>
            <a class="muted" href="#" onclick="alert('পাসওয়ার্ড ভুলে গেলে অনুগ্রহ করে অ্যাডমিনের সাথে যোগাযোগ করুন (Contact admin).');return false;">পাসওয়ার্ড ভুলে গেছেন?</a>
          </div>
        </div>
      </div>
    </div>

    <!-- 4-Step Guide -->
    <div class="card" id="how-it-works">
      <h3>সিস্টেমটি কীভাবে কাজ করে?</h3>
      <div class="step-grid">
        <div class="step-card">
          <div class="step-num">১</div>
          <strong>মিসড কল দিন (০ টাকা)</strong>
          <p class="muted" style="margin:6px 0 0 0;">আপনার নিবন্ধিত ফ্যামিলি নাম্বার থেকে <?= h($motherNumber) ?>-এ কল দিন। অ্যাপ রিং না ধরেই কেটে দেবে (SIP 486)—সিম থেকে কোনো চার্জ কাটবে না।</p>
        </div>
        <div class="step-card">
          <div class="step-num">২</div>
          <strong>২ সেকেন্ডে কলব্যাক</strong>
          <p class="muted" style="margin:6px 0 0 0;">কল কাটার ২ সেকেন্ডের মধ্যেই (কনফিগার অনুযায়ী) আপনার নিজস্ব SIP/IP নাম্বার থেকে ফোনে কলব্যাক আসবে।</p>
        </div>
        <div class="step-card">
          <div class="step-num">৩</div>
          <strong>PIN ও বাংলা নির্দেশনা</strong>
          <p class="muted" style="margin:6px 0 0 0;">নিরাপত্তার জন্য ৪-ডিজিট PIN সেট থাকলে PIN ও # দিন; সাথে সাথে বাংলায় ভয়েস নির্দেশনা শুনতে পাবেন।</p>
        </div>
        <div class="step-card">
          <div class="step-num">৪</div>
          <strong>নাম্বার বা শর্ট কোড + #</strong>
          <p class="muted" style="margin:6px 0 0 0;">যেকোনো দেশীয় নাম্বার (01XXXXXXXXX#) বা স্পিড ডায়াল (1#–50#) চাপুন—অরিজিনাল রিংব্যাক ও রি-ডায়াল সুবিধাসহ কল সংযুক্ত হবে।</p>
        </div>
      </div>
    </div>

    <!-- Feature Highlights & Smart Shortcodes -->
    <div class="grid">
      <div class="card">
        <h3>মূল সুবিধাসমূহ</h3>
        <div class="grid">
          <div class="stat-card">
            <strong>৫টি ফ্যামিলি নাম্বার যুক্ত</strong>
            <div class="muted" style="margin-top:4px;">একই অ্যাকাউন্টের অধীনে পরিবারের সর্বোচ্চ ৫টি মোবাইল নাম্বার যুক্ত করতে পারবেন।</div>
          </div>
          <div class="stat-card">
            <strong>Server Mode ১ ক্লিকে Enable/Disable</strong>
            <div class="muted" style="margin-top:4px;">ড্যাশবোর্ড থেকেই নিজস্ব Server Mode চালু বা বন্ধ করুন এবং সরাসরি কল লগ দেখুন।</div>
          </div>
          <div class="stat-card">
            <strong>৫০টি স্মার্ট স্পিড ডায়াল</strong>
            <div class="muted" style="margin-top:4px;">বেশি ডায়াল করা ১ থেকে ৫০টি নাম্বার সেভ রাখুন—ফোন থেকে শুধু 1#, 2# চাপলেই কল যাবে।</div>
          </div>
          <div class="stat-card">
            <strong>অরিজিনাল রিং ও রি-ডায়াল লুপ</strong>
            <div class="muted" style="margin-top:4px;">অরিজিনাল রিংব্যাক সাউন্ড এবং অপর প্রান্ত ব্যস্ত থাকলে পুনরায় অন্য নাম্বার ডায়াল করার সুবিধা।</div>
          </div>
        </div>
      </div>

      <div class="card">
        <h3>স্মার্ট শর্টকোড</h3>
        <div class="shortcode-box" style="margin-bottom:10px;">
          <div class="shortcode-key">000#</div>
          <div>
            <strong>অটো রি-ডায়াল</strong>
            <div class="muted">সর্বশেষ কল করা নাম্বারে সাথে সাথে পুনরায় কল যাবে।</div>
          </div>
        </div>
        <div class="shortcode-box" style="margin-bottom:10px;">
          <div class="shortcode-key">001#</div>
          <div>
            <strong>মিসড কল ব্যাক</strong>
            <div class="muted">সর্বশেষ ইনকামিং বা মিসড কলারকে অটো কল ব্যাক করবে।</div>
          </div>
        </div>
        <div class="shortcode-box">
          <div class="shortcode-key">*</div>
          <div>
            <strong>ইনপুট মুছুন</strong>
            <div class="muted">ভুল ডিজিট চাপলে * চেপে মুছে নতুন করে নাম্বার দিন।</div>
          </div>
        </div>
      </div>
    </div>

    <!-- FAQ -->
    <div class="card">
      <h3>সাধারণ প্রশ্নোত্তর (FAQ)</h3>
      <details class="faq-item" open>
        <summary>১. ইন্টারনেট বা সিম ব্যালেন্স ছাড়া কি সত্যিই কল করা যায়?</summary>
        <p class="muted">হ্যাঁ! আপনার ফ্যামিলি নাম্বার থেকে <?= h($motherNumber) ?> নাম্বারে কল দিলে Salam Caller Server Mode কল রিসিভ না করেই (SIP 486) কেটে দেয়—তাই সিম থেকে ১ পয়সাও কাটে না। সার্ভার ফোনটি Wi-Fi-এ যুক্ত থাকে এবং ২ সেকেন্ড পর আপনাকে কলব্যাক করে।</p>
      </details>
      <details class="faq-item">
        <summary>২. নিজের SIP অ্যাকাউন্ট ও ডিভাইস টোকেন কীভাবে যুক্ত করবো?</summary>
        <p class="muted">ফোনের Salam Caller অ্যাপের Settings-এ আপনার নিজস্ব SIP অ্যাকাউন্ট (যেমন sip.amarip.net) সেভ করুন, ড্যাশবোর্ড থেকে Device Token কপি করে Server Mode কার্ডে পেস্ট করুন এবং সুইচ অন করুন।</p>
      </details>
      <details class="faq-item">
        <summary>৩. কলব্যাক রিসিভ করার পর কীভাবে স্পিড ডায়াল ও গন্তব্য চাপবো?</summary>
        <p class="muted">PIN সেট থাকলে ৪ ডিজিট + # চাপুন। এরপর ১১ ডিজিটের মোবাইল নাম্বার + # অথবা ১ থেকে ৫০ পর্যন্ত স্পিড ডায়াল কোড (যেমন 1#) চাপুন।</p>
      </details>
    </div>
  </div>
  <script>
    const t = localStorage.getItem('salam_theme') || 'dark';
    document.documentElement.setAttribute('data-theme', t);
    document.getElementById('themeBtn').onclick = () => {
      const next = document.documentElement.getAttribute('data-theme') === 'dark' ? 'light' : 'dark';
      document.documentElement.setAttribute('data-theme', next);
      localStorage.setItem('salam_theme', next);
    };
  </script>
</body>
</html>
