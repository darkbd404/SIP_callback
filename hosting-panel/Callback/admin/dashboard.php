<?php
declare(strict_types=1);
require_once __DIR__ . '/../config.php';
start_secure_session('SALAM_ADMIN_SESSID');
$pdo = get_pdo();

if (empty($_SESSION['admin_username'])) {
    header('Location: index.php');
    exit;
}

$adminUser = (string)$_SESSION['admin_username'];

if (isset($_GET['logout'])) {
    $_SESSION = [];
    session_destroy();
    header('Location: index.php');
    exit;
}

function log_admin_action(PDO $pdo, string $admin, string $action, string $target = '', string $details = ''): void {
    $pdo->prepare("INSERT INTO admin_log (admin_username, action, target, details) VALUES (?, ?, ?, ?)")
        ->execute([$admin, $action, $target, $details]);
}

function csv_safe(string $v): string {
    if ($v !== '' && in_array($v[0], ['=', '+', '-', '@', "\t", "\r"], true)) {
        return "'" . $v;
    }
    return $v;
}

// CSV Export for Call Logs
if (isset($_GET['export_csv'])) {
    $fUser = (int)($_GET['log_user'] ?? 0);
    $fRes = trim((string)($_GET['log_result'] ?? ''));
    $sql = "SELECT c.id, u.name, u.mobile, c.caller, c.destination, c.started_at, c.duration_s, c.result
            FROM call_logs c JOIN users u ON u.id = c.user_id WHERE 1=1";
    $params = [];
    if ($fUser > 0) { $sql .= " AND c.user_id = ?"; $params[] = $fUser; }
    if ($fRes !== '') { $sql .= " AND c.result = ?"; $params[] = $fRes; }
    $sql .= " ORDER BY c.id DESC LIMIT 5000";
    $st = $pdo->prepare($sql);
    $st->execute($params);

    header('Content-Type: text/csv; charset=UTF-8');
    header('Content-Disposition: attachment; filename="salam_call_logs_' . date('Ymd_His') . '.csv"');
    $out = fopen('php://output', 'w');
    fputcsv($out, ['ID', 'User', 'User Mobile', 'Caller', 'Destination', 'Started At (UTC)', 'Duration (s)', 'Result']);
    while ($r = $st->fetch()) {
        fputcsv($out, [
            $r['id'],
            csv_safe((string)$r['name']),
            csv_safe((string)$r['mobile']),
            csv_safe((string)$r['caller']),
            csv_safe((string)$r['destination']),
            csv_safe((string)$r['started_at']),
            $r['duration_s'],
            csv_safe((string)$r['result']),
        ]);
    }
    fclose($out);
    log_admin_action($pdo, $adminUser, 'export_csv', 'call_logs', 'Exported call logs CSV');
    exit;
}

$msg = '';
$err = '';
$tempPasswordBanner = '';

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    verify_csrf();
    $act = (string)($_POST['admin_action'] ?? '');
    $targetId = (int)($_POST['user_id'] ?? 0);

    if ($act === 'approve' && $targetId > 0) {
        $pdo->prepare("UPDATE users SET status = 'active' WHERE id = ?")->execute([$targetId]);
        log_admin_action($pdo, $adminUser, 'approve_user', (string)$targetId);
        $msg = 'ইউজার অনুমোদন করা হয়েছে।';
    } elseif ($act === 'block' && $targetId > 0) {
        $pdo->prepare("UPDATE users SET status = 'blocked' WHERE id = ?")->execute([$targetId]);
        log_admin_action($pdo, $adminUser, 'block_user', (string)$targetId);
        $msg = 'ইউজার ব্লক করা হয়েছে (৬০ সেকেন্ডের মধ্যে সার্ভিস বন্ধ হবে)।';
    } elseif ($act === 'unblock' && $targetId > 0) {
        $pdo->prepare("UPDATE users SET status = 'active' WHERE id = ?")->execute([$targetId]);
        log_admin_action($pdo, $adminUser, 'unblock_user', (string)$targetId);
        $msg = 'ইউজার আনব্লক করা হয়েছে।';
    } elseif ($act === 'reset_pw' && $targetId > 0) {
        $tempPw = substr(str_replace(['+', '/', '='], '', base64_encode(random_bytes(9))), 0, 10);
        $pdo->prepare("UPDATE users SET password_hash = ? WHERE id = ?")
            ->execute([password_hash($tempPw, PASSWORD_DEFAULT), $targetId]);
        log_admin_action($pdo, $adminUser, 'reset_password', (string)$targetId);
        $tempPasswordBanner = 'নতুন অস্থায়ী পাসওয়ার্ড (শুধু একবার দেখানো হচ্ছে): ' . $tempPw;
    } elseif ($act === 'regen_token' && $targetId > 0) {
        $tok = generate_device_token();
        $pdo->prepare("UPDATE devices SET token = ?, updated_at = ? WHERE user_id = ?")
            ->execute([$tok, gmdate('Y-m-d H:i:s'), $targetId]);
        log_admin_action($pdo, $adminUser, 'regen_token', (string)$targetId);
        $msg = 'ইউজারের ডিভাইস টোকেন রিজেনারেট করা হয়েছে।';
    } elseif ($act === 'edit_limits' && $targetId > 0) {
        $maxMin = max(1, min(240, (int)($_POST['max_session_minutes'] ?? 60)));
        $maxDay = max(0, (int)($_POST['max_sessions_per_day'] ?? 50));
        $pdo->prepare("UPDATE users SET max_session_minutes = ?, max_sessions_per_day = ? WHERE id = ?")
            ->execute([$maxMin, $maxDay, $targetId]);
        log_admin_action($pdo, $adminUser, 'edit_limits', (string)$targetId, "min=$maxMin day=$maxDay");
        $msg = 'ইউজারের লিমিট আপডেট করা হয়েছে।';
    } elseif ($act === 'delete_user' && $targetId > 0) {
        $pdo->prepare("DELETE FROM users WHERE id = ?")->execute([$targetId]);
        log_admin_action($pdo, $adminUser, 'delete_user', (string)$targetId);
        $msg = 'ইউজার মুছে ফেলা হয়েছে।';
    } elseif ($act === 'save_system_settings') {
        $motherRaw = trim((string)($_POST['mother_number'] ?? '09649230864'));
        $motherNorm = normalize_bd_number($motherRaw) ?? $motherRaw;
        set_setting($pdo, 'mother_number', $motherNorm);
        set_setting($pdo, 'auto_approve', !empty($_POST['auto_approve']) ? '1' : '0');
        set_setting($pdo, 'default_max_session_minutes', (string)max(1, (int)($_POST['default_max_session_minutes'] ?? 60)));
        set_setting($pdo, 'default_max_sessions_per_day', (string)max(0, (int)($_POST['default_max_sessions_per_day'] ?? 50)));
        set_setting($pdo, 'telegram_bot_token', trim((string)($_POST['telegram_bot_token'] ?? '')));
        set_setting($pdo, 'telegram_chat_id', trim((string)($_POST['telegram_chat_id'] ?? '')));
        log_admin_action($pdo, $adminUser, 'update_system_settings', 'settings');
        $msg = 'সিস্টেম সেটিংস সেভ করা হয়েছে।';
    } elseif ($act === 'change_admin_pw') {
        $curr = (string)($_POST['current_password'] ?? '');
        $newp = (string)($_POST['new_password'] ?? '');
        $conf = (string)($_POST['confirm_password'] ?? '');
        $st = $pdo->prepare("SELECT password_hash FROM admins WHERE username = ?");
        $st->execute([$adminUser]);
        $hash = (string)$st->fetchColumn();
        if (!password_verify($curr, $hash)) {
            $err = 'বর্তমান অ্যাডমিন পাসওয়ার্ড ভুল।';
        } elseif (strlen($newp) < 8) {
            $err = 'নতুন পাসওয়ার্ড কমপক্ষে ৮ অক্ষরের হতে হবে।';
        } elseif ($newp !== $conf) {
            $err = 'নতুন পাসওয়ার্ড দুটি মেলেনি।';
        } else {
            $pdo->prepare("UPDATE admins SET password_hash = ? WHERE username = ?")
                ->execute([password_hash($newp, PASSWORD_DEFAULT), $adminUser]);
            log_admin_action($pdo, $adminUser, 'change_admin_password', $adminUser);
            $msg = 'অ্যাডমিন পাসওয়ার্ড পরিবর্তন হয়েছে।';
        }
    }
}

$search = trim((string)($_GET['search'] ?? ''));
$monthPrefix = gmdate('Y-m');
$userSql = "
    SELECT u.*, d.last_seen, d.sip_registered, d.last_error,
           (SELECT COUNT(*) FROM call_logs cl WHERE cl.user_id = u.id AND cl.started_at LIKE ?) AS month_sessions
    FROM users u
    LEFT JOIN devices d ON d.user_id = u.id
    WHERE 1=1
";
$userParams = [$monthPrefix . '%'];
if ($search !== '') {
    $userSql .= " AND (u.name LIKE ? OR u.mobile LIKE ?)";
    $userParams[] = '%' . $search . '%';
    $userParams[] = '%' . $search . '%';
}
$userSql .= " ORDER BY u.id DESC";
$uStmt = $pdo->prepare($userSql);
$uStmt->execute($userParams);
$users = $uStmt->fetchAll();

$logUser = (int)($_GET['log_user'] ?? 0);
$logRes = trim((string)($_GET['log_result'] ?? ''));
$logSql = "SELECT c.*, u.name, u.mobile FROM call_logs c JOIN users u ON u.id = c.user_id WHERE 1=1";
$logParams = [];
if ($logUser > 0) { $logSql .= " AND c.user_id = ?"; $logParams[] = $logUser; }
if ($logRes !== '') { $logSql .= " AND c.result = ?"; $logParams[] = $logRes; }
$logSql .= " ORDER BY c.id DESC LIMIT 100";
$lStmt = $pdo->prepare($logSql);
$lStmt->execute($logParams);
$allLogs = $lStmt->fetchAll();

$adminLogs = $pdo->query("SELECT * FROM admin_log ORDER BY id DESC LIMIT 50")->fetchAll();
?>
<!doctype html>
<html lang="bn">
<head>
  <meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
  <title>অ্যাডমিন ড্যাশবোর্ড — Salam Callback</title>
  <link rel="stylesheet" href="../assets/style.css">
</head>
<body>
  <div class="container">
    <div class="topbar">
      <div class="brand">Salam Admin Panel <span class="badge badge-blue"><?= h($adminUser) ?></span></div>
      <div class="flex-row">
        <button type="button" class="btn btn-outline btn-sm" id="themeBtn">থিম</button>
        <a class="btn btn-red btn-sm" href="?logout=1">লগআউট</a>
      </div>
    </div>

    <?php if ($msg !== ''): ?><div class="alert alert-ok"><?= h($msg) ?></div><?php endif; ?>
    <?php if ($err !== ''): ?><div class="alert alert-err"><?= h($err) ?></div><?php endif; ?>
    <?php if ($tempPasswordBanner !== ''): ?><div class="alert alert-ok"><strong><?= h($tempPasswordBanner) ?></strong></div><?php endif; ?>

    <!-- Users Management -->
    <div class="card">
      <h3>ইউজার তালিকা (Users)</h3>
      <form method="get" class="flex-row" style="margin-bottom:12px;">
        <input type="text" name="search" value="<?= h($search) ?>" placeholder="নাম বা মোবাইল নম্বর..." style="max-width:260px;margin:0;">
        <button class="btn btn-sm" type="submit">খুঁজুন</button>
        <a class="btn btn-outline btn-sm" href="dashboard.php">রিসেট</a>
      </form>
      <div class="table-wrap">
        <table>
          <thead>
            <tr>
              <th>নাম / মোবাইল</th>
              <th>স্ট্যাটাস</th>
              <th>ফোন ও SIP</th>
              <th>এই মাসে</th>
              <th>লিমিট (মিনিট / দিন)</th>
              <th>অ্যাকশন</th>
            </tr>
          </thead>
          <tbody>
            <?php if (!$users): ?>
              <tr><td colspan="6" class="muted">কোনো ইউজার পাওয়া যায়নি।</td></tr>
            <?php else: foreach ($users as $u):
              $online = false;
              if (!empty($u['last_seen'])) {
                  $ts = strtotime($u['last_seen'] . ' UTC');
                  if ($ts !== false && (time() - $ts) <= 180) $online = true;
              }
            ?>
              <tr>
                <td>
                  <strong><?= h($u['name']) ?></strong><br>
                  <span class="muted"><?= h($u['mobile']) ?></span>
                </td>
                <td>
                  <span class="badge <?= $u['status'] === 'active' ? 'badge-green' : ($u['status'] === 'blocked' ? 'badge-red' : 'badge-amber') ?>">
                    <?= h($u['status']) ?>
                  </span>
                </td>
                <td>
                  <span class="badge <?= $online ? 'badge-green' : 'badge-red' ?>"><?= $online ? 'অনলাইন' : 'অফলাইন' ?></span>
                  <span class="badge <?= ((int)$u['sip_registered'] === 1) ? 'badge-blue' : 'badge-amber' ?>">
                    <?= ((int)$u['sip_registered'] === 1) ? 'SIP OK' : 'SIP Off' ?>
                  </span><br>
                  <span class="muted"><?= h($u['last_seen'] ?? '-') ?></span>
                  <?php if (!empty($u['last_error'])): ?><br><span class="muted" style="color:var(--red);"><?= h($u['last_error']) ?></span><?php endif; ?>
                </td>
                <td><?= (int)$u['month_sessions'] ?></td>
                <td>
                  <form method="post" class="flex-row">
                    <input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>">
                    <input type="hidden" name="admin_action" value="edit_limits">
                    <input type="hidden" name="user_id" value="<?= (int)$u['id'] ?>">
                    <input type="number" name="max_session_minutes" value="<?= (int)$u['max_session_minutes'] ?>" style="width:70px;margin:0;">
                    <input type="number" name="max_sessions_per_day" value="<?= (int)$u['max_sessions_per_day'] ?>" style="width:70px;margin:0;">
                    <button class="btn btn-outline btn-sm" type="submit">সেভ</button>
                  </form>
                </td>
                <td>
                  <div class="flex-row">
                    <?php if ($u['status'] === 'pending'): ?>
                      <form method="post"><input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>"><input type="hidden" name="admin_action" value="approve"><input type="hidden" name="user_id" value="<?= (int)$u['id'] ?>"><button class="btn btn-green btn-sm" type="submit">Approve</button></form>
                    <?php elseif ($u['status'] === 'active'): ?>
                      <form method="post"><input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>"><input type="hidden" name="admin_action" value="block"><input type="hidden" name="user_id" value="<?= (int)$u['id'] ?>"><button class="btn btn-red btn-sm" type="submit">Block</button></form>
                    <?php else: ?>
                      <form method="post"><input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>"><input type="hidden" name="admin_action" value="unblock"><input type="hidden" name="user_id" value="<?= (int)$u['id'] ?>"><button class="btn btn-green btn-sm" type="submit">Unblock</button></form>
                    <?php endif; ?>
                    <form method="post"><input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>"><input type="hidden" name="admin_action" value="reset_pw"><input type="hidden" name="user_id" value="<?= (int)$u['id'] ?>"><button class="btn btn-amber btn-sm" type="submit">Reset PW</button></form>
                    <form method="post"><input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>"><input type="hidden" name="admin_action" value="regen_token"><input type="hidden" name="user_id" value="<?= (int)$u['id'] ?>"><button class="btn btn-outline btn-sm" type="submit">New Token</button></form>
                    <form method="post" onsubmit="return confirm('এই ইউজার ও তার সব কল লগ মুছে ফেলতে চান?');"><input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>"><input type="hidden" name="admin_action" value="delete_user"><input type="hidden" name="user_id" value="<?= (int)$u['id'] ?>"><button class="btn btn-red btn-sm" type="submit">Delete</button></form>
                  </div>
                </td>
              </tr>
            <?php endforeach; endif; ?>
          </tbody>
        </table>
      </div>
    </div>

    <!-- All Call Logs + CSV Export -->
    <div class="card">
      <h3>সকল কল লগ ও CSV এক্সপোর্ট</h3>
      <form method="get" class="flex-row" style="margin-bottom:12px;">
        <select name="log_user" style="max-width:220px;margin:0;">
          <option value="0">সকল ইউজার</option>
          <?php foreach ($users as $u): ?>
            <option value="<?= (int)$u['id'] ?>" <?= $logUser === (int)$u['id'] ? 'selected' : '' ?>><?= h($u['name'] . ' (' . $u['mobile'] . ')') ?></option>
          <?php endforeach; ?>
        </select>
        <select name="log_result" style="max-width:180px;margin:0;">
          <option value="">সব ফলাফল</option>
          <option value="completed" <?= $logRes === 'completed' ? 'selected' : '' ?>>completed</option>
          <option value="busy" <?= $logRes === 'busy' ? 'selected' : '' ?>>busy</option>
          <option value="wrong_pin" <?= $logRes === 'wrong_pin' ? 'selected' : '' ?>>wrong_pin</option>
          <option value="timeout" <?= $logRes === 'timeout' ? 'selected' : '' ?>>timeout</option>
        </select>
        <button class="btn btn-sm" type="submit">ফিল্টার</button>
        <a class="btn btn-green btn-sm" href="?export_csv=1&log_user=<?= $logUser ?>&log_result=<?= urlencode($logRes) ?>">CSV ডাউনলোড</a>
      </form>
      <div class="table-wrap">
        <table>
          <thead><tr><th>ইউজার</th><th>সময় (UTC)</th><th>কলার</th><th>গন্তব্য</th><th>স্থায়িত্ব</th><th>ফলাফল</th></tr></thead>
          <tbody>
            <?php if (!$allLogs): ?>
              <tr><td colspan="6" class="muted">কোনো লগ নেই।</td></tr>
            <?php else: foreach ($allLogs as $l): ?>
              <tr>
                <td><?= h($l['name']) ?> (<?= h($l['mobile']) ?>)</td>
                <td><?= h($l['started_at']) ?></td>
                <td><?= h($l['caller']) ?></td>
                <td><?= h($l['destination'] ?: '-') ?></td>
                <td><?= (int)$l['duration_s'] ?>s</td>
                <td><span class="badge <?= $l['result'] === 'completed' ? 'badge-green' : 'badge-amber' ?>"><?= h($l['result']) ?></span></td>
              </tr>
            <?php endforeach; endif; ?>
          </tbody>
        </table>
      </div>
    </div>

    <!-- System Settings & Admin Password -->
    <div class="grid">
      <div class="card">
        <h3>সিস্টেম সেটিংস ও টেলিগ্রাম</h3>
        <form method="post">
          <input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>">
          <input type="hidden" name="admin_action" value="save_system_settings">
          <label>মাদার নাম্বার (Mother 096 Number)</label>
          <input type="text" name="mother_number" value="<?= h(get_setting($pdo, 'mother_number', '09649230864')) ?>" placeholder="09649230864">
          <label>
            <input type="checkbox" name="auto_approve" value="1" <?= get_setting($pdo, 'auto_approve', '0') === '1' ? 'checked' : '' ?> style="width:auto;margin-right:6px;">
            নতুন রেজিস্ট্রেশন অটো-অ্যাপ্রুভ (Auto-approve)
          </label>
          <label>ডিফল্ট সর্বোচ্চ কল সময় (মিনিট)</label>
          <input type="number" name="default_max_session_minutes" value="<?= h(get_setting($pdo, 'default_max_session_minutes', '60')) ?>">
          <label>ডিফল্ট দৈনিক সেশন লিমিট</label>
          <input type="number" name="default_max_sessions_per_day" value="<?= h(get_setting($pdo, 'default_max_sessions_per_day', '50')) ?>">
          <label>Telegram Bot Token (ঐচ্ছিক)</label>
          <input type="text" name="telegram_bot_token" value="<?= h(get_setting($pdo, 'telegram_bot_token', '')) ?>">
          <label>Telegram Chat ID (ঐচ্ছিক)</label>
          <input type="text" name="telegram_chat_id" value="<?= h(get_setting($pdo, 'telegram_chat_id', '')) ?>">
          <button class="btn btn-green" type="submit">সিস্টেম সেটিংস সেভ</button>
        </form>
      </div>

      <div class="card">
        <h3>অ্যাডমিন পাসওয়ার্ড পরিবর্তন</h3>
        <form method="post">
          <input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>">
          <input type="hidden" name="admin_action" value="change_admin_pw">
          <label>বর্তমান পাসওয়ার্ড</label>
          <input type="password" name="current_password" required>
          <label>নতুন পাসওয়ার্ড (কমপক্ষে ৮ অক্ষর)</label>
          <input type="password" name="new_password" required minlength="8">
          <label>নতুন পাসওয়ার্ড নিশ্চিত করুন</label>
          <input type="password" name="confirm_password" required minlength="8">
          <button class="btn" type="submit">পাসওয়ার্ড আপডেট</button>
        </form>
      </div>
    </div>

    <!-- Admin Activity Log -->
    <div class="card">
      <h3>অ্যাডমিন অ্যাক্টিভিটি লগ</h3>
      <div class="table-wrap">
        <table>
          <thead><tr><th>সময়</th><th>অ্যাডমিন</th><th>অ্যাকশন</th><th>টার্গেট</th><th>বিবরণ</th></tr></thead>
          <tbody>
            <?php foreach ($adminLogs as $al): ?>
              <tr>
                <td><?= h($al['created_at']) ?></td>
                <td><?= h($al['admin_username']) ?></td>
                <td><?= h($al['action']) ?></td>
                <td><?= h($al['target']) ?></td>
                <td><?= h($al['details']) ?></td>
              </tr>
            <?php endforeach; ?>
          </tbody>
        </table>
      </div>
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
