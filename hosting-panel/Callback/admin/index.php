<?php
declare(strict_types=1);
require_once __DIR__ . '/../config.php';
start_secure_session('SALAM_ADMIN_SESSID');
$pdo = get_pdo();

if (!admin_exists($pdo)) {
    header('Location: ../setup.php');
    exit;
}

if (!empty($_SESSION['admin_username'])) {
    header('Location: dashboard.php');
    exit;
}

$err = '';
$setupOk = isset($_GET['setup']);

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    verify_csrf();
    $user = trim((string)($_POST['username'] ?? ''));
    $pass = (string)($_POST['password'] ?? '');
    $acctKey = 'admin:' . $user;

    if (is_rate_limited($pdo, $acctKey)) {
        $err = 'অনেকবার ভুল চেষ্টা হয়েছে। ১৫ মিনিট পর আবার চেষ্টা করুন।';
    } else {
        $stmt = $pdo->prepare("SELECT username, password_hash FROM admins WHERE username = ?");
        $stmt->execute([$user]);
        $row = $stmt->fetch();

        if (!$row || !password_verify($pass, (string)$row['password_hash'])) {
            record_failed_login($pdo, $acctKey);
            $err = 'ইউজারনেম অথবা পাসওয়ার্ড ভুল।';
        } else {
            clear_failed_logins($pdo, $acctKey);
            session_regenerate_id(true);
            $_SESSION['admin_username'] = (string)$row['username'];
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
  <title>অ্যাডমিন লগইন — Salam Callback</title>
  <link rel="stylesheet" href="../assets/style.css">
</head>
<body>
  <div class="container auth-box">
    <div class="topbar">
      <div class="brand">Salam Admin</div>
      <a class="btn btn-outline btn-sm" href="../">ইউজার প্যানেল</a>
    </div>
    <div class="card">
      <h2>অ্যাডমিন লগইন</h2>
      <?php if ($setupOk): ?><div class="alert alert-ok">অ্যাডমিন অ্যাকাউন্ট তৈরি হয়েছে। এখন লগইন করুন।</div><?php endif; ?>
      <?php if ($err !== ''): ?><div class="alert alert-err"><?= h($err) ?></div><?php endif; ?>
      <form method="post">
        <input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>">
        <label>অ্যাডমিন ইউজারনেম</label>
        <input type="text" name="username" required>
        <label>পাসওয়ার্ড</label>
        <input type="password" name="password" required>
        <button class="btn" type="submit" style="width:100%;">লগইন করুন</button>
      </form>
    </div>
  </div>
  <script>
    document.documentElement.setAttribute('data-theme', localStorage.getItem('salam_theme') || 'dark');
  </script>
</body>
</html>
