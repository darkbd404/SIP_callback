<?php
declare(strict_types=1);
require_once __DIR__ . '/config.php';
start_secure_session('SALAM_USER_SESSID');
$pdo = get_pdo();

if (!admin_exists($pdo)) {
    header('Location: setup.php');
    exit;
}

$err = '';
$ok = '';

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    verify_csrf();
    $name = trim((string)($_POST['name'] ?? ''));
    $mobile = normalize_bd_number((string)($_POST['mobile'] ?? ''));
    $pass = (string)($_POST['password'] ?? '');
    $confirm = (string)($_POST['confirm_password'] ?? '');

    if (strlen($name) < 2 || strlen($name) > 80) {
        $err = 'সঠিক নাম লিখুন (২-৮০ অক্ষর)।';
    } elseif ($mobile === null) {
        $err = 'সঠিক বাংলাদেশি মোবাইল নম্বর দিন (যেমন 017XXXXXXXX বা 09XXXXXXXXX)।';
    } elseif (strlen($pass) < 8) {
        $err = 'পাসওয়ার্ড কমপক্ষে ৮ অক্ষরের হতে হবে।';
    } elseif ($pass !== $confirm) {
        $err = 'পাসওয়ার্ড দুটি মেলেনি।';
    } else {
        $exists = $pdo->prepare("SELECT id FROM users WHERE mobile = ?");
        $exists->execute([$mobile]);
        if ($exists->fetch()) {
            $err = 'এই মোবাইল নম্বর দিয়ে আগেই অ্যাকাউন্ট খোলা হয়েছে।';
        } else {
            $autoApprove = get_setting($pdo, 'auto_approve', '0') === '1';
            $status = $autoApprove ? 'active' : 'pending';
            $defMin = (int)get_setting($pdo, 'default_max_session_minutes', '60');
            $defDay = (int)get_setting($pdo, 'default_max_sessions_per_day', '50');
            $hash = password_hash($pass, PASSWORD_DEFAULT);

            $pdo->beginTransaction();
            try {
                $pdo->prepare("INSERT INTO users (name, mobile, password_hash, status, max_session_minutes, max_sessions_per_day) VALUES (?, ?, ?, ?, ?, ?)")
                    ->execute([$name, $mobile, $hash, $status, $defMin, $defDay]);
                $uid = (int)$pdo->lastInsertId();
                $token = generate_device_token();
                $pdo->prepare("INSERT INTO devices (user_id, token) VALUES (?, ?)")->execute([$uid, $token]);
                $pdo->commit();

                send_telegram_alert($pdo, "নতুন ইউজার রেজিস্ট্রেশন: {$name} ({$mobile}) — স্ট্যাটাস: {$status}");
                $ok = $autoApprove
                    ? 'রেজিস্ট্রেশন সফল হয়েছে! এখন লগইন করতে পারবেন।'
                    : 'রেজিস্ট্রেশন সফল হয়েছে! অ্যাডমিন অনুমোদন করার পর লগইন করতে পারবেন।';
            } catch (Throwable $e) {
                $pdo->rollBack();
                $err = 'রেজিস্ট্রেশন ব্যর্থ হয়েছে।';
            }
        }
    }
}
?>
<!doctype html>
<html lang="bn">
<head>
  <meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
  <title>রেজিস্ট্রেশন — Salam Callback</title>
  <link rel="stylesheet" href="assets/style.css">
</head>
<body>
  <div class="container auth-box">
    <div class="topbar">
      <div class="brand">Salam Callback</div>
      <a class="btn btn-outline btn-sm" href="index.php">লগইন</a>
    </div>
    <div class="card">
      <h2>নতুন অ্যাকাউন্ট তৈরি করুন</h2>
      <?php if ($err !== ''): ?><div class="alert alert-err"><?= h($err) ?></div><?php endif; ?>
      <?php if ($ok !== ''): ?><div class="alert alert-ok"><?= h($ok) ?></div><?php endif; ?>
      <form method="post">
        <input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>">
        <label>আপনার নাম</label>
        <input type="text" name="name" required minlength="2" maxlength="80">
        <label>মোবাইল নম্বর (BD ফরম্যাট)</label>
        <input type="text" name="mobile" required placeholder="017XXXXXXXX">
        <label>পাসওয়ার্ড (কমপক্ষে ৮ অক্ষর)</label>
        <input type="password" name="password" required minlength="8">
        <label>পাসওয়ার্ড নিশ্চিত করুন</label>
        <input type="password" name="confirm_password" required minlength="8">
        <button class="btn btn-green" type="submit" style="width:100%;">রেজিস্টার করুন</button>
      </form>
    </div>
  </div>
  <script>
    document.documentElement.setAttribute('data-theme', localStorage.getItem('salam_theme') || 'dark');
  </script>
</body>
</html>
