<?php
declare(strict_types=1);
require_once __DIR__ . '/config.php';
start_secure_session('SALAM_ADMIN_SESSID');
$pdo = get_pdo();

if (admin_exists($pdo)) {
    http_response_code(403);
    ?>
    <!doctype html>
    <html lang="bn">
    <head>
      <meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
      <title>Setup Locked — Salam Callback</title>
      <link rel="stylesheet" href="assets/style.css">
    </head>
    <body>
      <div class="container auth-box">
        <div class="card">
          <h2>সেটআপ সম্পন্ন হয়েছে (Setup Locked)</h2>
          <p class="muted">অ্যাডমিন অ্যাকাউন্ট আগেই তৈরি করা হয়েছে। নিরাপত্তার জন্য setup.php বন্ধ রয়েছে।</p>
          <a class="btn" href="admin/">অ্যাডমিন লগইন প্যানেল</a>
        </div>
      </div>
    </body>
    </html>
    <?php
    exit;
}

$err = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    verify_csrf();
    $username = trim((string)($_POST['username'] ?? ''));
    $pass = (string)($_POST['password'] ?? '');
    $confirm = (string)($_POST['confirm_password'] ?? '');

    if (!preg_match('/^[a-zA-Z0-9_.-]{3,32}$/', $username)) {
        $err = 'ইউজারনেম ৩ থেকে ৩২ অক্ষরের মধ্যে (ইংরেজি অক্ষর/সংখ্যা) হতে হবে।';
    } elseif (strlen($pass) < 8) {
        $err = 'পাসওয়ার্ড কমপক্ষে ৮ অক্ষরের হতে হবে।';
    } elseif ($pass !== $confirm) {
        $err = 'দুটি পাসওয়ার্ড মেলেনি।';
    } else {
        $hash = password_hash($pass, PASSWORD_DEFAULT);
        $pdo->prepare("INSERT INTO admins (username, password_hash) VALUES (?, ?)")->execute([$username, $hash]);
        $pdo->prepare("INSERT INTO admin_log (admin_username, action, target, details) VALUES (?, 'setup_admin', ?, 'Initial admin created')")
            ->execute([$username, $username]);
        header('Location: admin/?setup=ok');
        exit;
    }
}
?>
<!doctype html>
<html lang="bn">
<head>
  <meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
  <title>First-Run Setup — Salam Callback</title>
  <link rel="stylesheet" href="assets/style.css">
</head>
<body>
  <div class="container auth-box">
    <div class="card">
      <h2>প্রথম সেটআপ — অ্যাডমিন অ্যাকাউন্ট তৈরি করুন</h2>
      <p class="muted">শুধুমাত্র প্রথমবার চালানোর জন্য। এরপর setup.php স্বয়ংক্রিয়ভাবে বন্ধ হয়ে যাবে।</p>
      <?php if ($err !== ''): ?><div class="alert alert-err"><?= h($err) ?></div><?php endif; ?>
      <form method="post">
        <input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>">
        <label>অ্যাডমিন ইউজারনেম</label>
        <input type="text" name="username" required minlength="3" maxlength="32" placeholder="admin">
        <label>পাসওয়ার্ড (কমপক্ষে ৮ অক্ষর)</label>
        <input type="password" name="password" required minlength="8">
        <label>পাসওয়ার্ড নিশ্চিত করুন</label>
        <input type="password" name="confirm_password" required minlength="8">
        <button class="btn" type="submit">অ্যাডমিন তৈরি করুন</button>
      </form>
    </div>
  </div>
</body>
</html>
