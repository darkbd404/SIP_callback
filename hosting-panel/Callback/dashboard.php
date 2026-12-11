<?php
declare(strict_types=1);
require_once __DIR__ . '/config.php';
start_secure_session('SALAM_USER_SESSID');
$pdo = get_pdo();

if (empty($_SESSION['user_id'])) {
    header('Location: index.php');
    exit;
}

$uid = (int)$_SESSION['user_id'];

if (isset($_GET['logout'])) {
    $_SESSION = [];
    session_destroy();
    header('Location: index.php');
    exit;
}

$msg = '';
$err = '';

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    verify_csrf();
    $action = (string)($_POST['form_action'] ?? '');

    if ($action === 'toggle_server') {
        $nextVal = !empty($_POST['next_enabled']) ? 1 : 0;
        $pdo->prepare("UPDATE users SET server_enabled = ? WHERE id = ?")->execute([$nextVal, $uid]);
        $msg = $nextVal ? 'সার্ভার মোড চালু করা হয়েছে!' : 'সার্ভার মোড সাময়িকভাবে বন্ধ করা হয়েছে।';
    } elseif ($action === 'save_settings') {
        $enabled = !empty($_POST['server_enabled']) ? 1 : 0;
        $pin = trim((string)($_POST['pin'] ?? ''));
        $delay = max(1, min(30, (int)($_POST['callback_delay'] ?? 2)));
        $unk = ($_POST['unknown_behavior'] ?? 'ring') === 'reject' ? 'reject' : 'ring';

        if ($pin !== '' && !preg_match('/^\d{4}$/', $pin)) {
            $err = 'পিন অবশ্যই ৪ ডিজিটের হতে হবে অথবা খালি রাখুন।';
        } else {
            $pdo->prepare("UPDATE users SET server_enabled = ?, pin = ?, callback_delay = ?, unknown_behavior = ? WHERE id = ?")
                ->execute([$enabled, $pin, $delay, $unk, $uid]);

            // Save 5 family numbers
            $pdo->prepare("DELETE FROM family_numbers WHERE user_id = ?")->execute([$uid]);
            $famInputs = $_POST['family'] ?? [];
            $slot = 1;
            $insFam = $pdo->prepare("INSERT INTO family_numbers (user_id, phone, slot) VALUES (?, ?, ?)");
            foreach ($famInputs as $rawNum) {
                if ($slot > 5) break;
                $norm = normalize_bd_number((string)$rawNum);
                if ($norm !== null) {
                    $insFam->execute([$uid, $norm, $slot]);
                    $slot++;
                }
            }

            // Save up to 50 speed dials
            $pdo->prepare("DELETE FROM speed_dials WHERE user_id = ?")->execute([$uid]);
            $spdPhones = $_POST['speed_phone'] ?? [];
            $spdLabels = $_POST['speed_label'] ?? [];
            $insSpd = $pdo->prepare("INSERT INTO speed_dials (user_id, slot, phone, label) VALUES (?, ?, ?, ?)");
            for ($i = 1; $i <= 50; $i++) {
                $norm = normalize_bd_number((string)($spdPhones[$i] ?? ''));
                $lbl = substr(trim((string)($spdLabels[$i] ?? '')), 0, 50);
                if ($norm !== null) {
                    $insSpd->execute([$uid, $i, $norm, $lbl]);
                }
            }

            $msg = 'সেটিংস সফলভাবে সেভ করা হয়েছে!';
        }
    } elseif ($action === 'regen_token') {
        $newTok = generate_device_token();
        $pdo->prepare("UPDATE devices SET token = ?, updated_at = ? WHERE user_id = ?")
            ->execute([$newTok, gmdate('Y-m-d H:i:s'), $uid]);
        $msg = 'নতুন ডিভাইস টোকেন তৈরি হয়েছে। অ্যাপে আপডেট করুন।';
    } elseif ($action === 'change_password') {
        $curr = (string)($_POST['current_password'] ?? '');
        $newp = (string)($_POST['new_password'] ?? '');
        $conf = (string)($_POST['confirm_password'] ?? '');

        $uRow = $pdo->prepare("SELECT password_hash FROM users WHERE id = ?");
        $uRow->execute([$uid]);
        $hash = (string)$uRow->fetchColumn();

        if (!password_verify($curr, $hash)) {
            $err = 'বর্তমান পাসওয়ার্ড ভুল।';
        } elseif (strlen($newp) < 8) {
            $err = 'নতুন পাসওয়ার্ড কমপক্ষে ৮ অক্ষরের হতে হবে।';
        } elseif ($newp !== $conf) {
            $err = 'নতুন পাসওয়ার্ড দুটি মেলেনি।';
        } else {
            $pdo->prepare("UPDATE users SET password_hash = ? WHERE id = ?")
                ->execute([password_hash($newp, PASSWORD_DEFAULT), $uid]);
            $msg = 'পাসওয়ার্ড পরিবর্তন সফল হয়েছে।';
        }
    }
}

$uStmt = $pdo->prepare("SELECT * FROM users WHERE id = ?");
$uStmt->execute([$uid]);
$user = $uStmt->fetch();
if (!$user || $user['status'] !== 'active') {
    $_SESSION = [];
    session_destroy();
    header('Location: index.php');
    exit;
}

$dStmt = $pdo->prepare("SELECT * FROM devices WHERE user_id = ?");
$dStmt->execute([$uid]);
$device = $dStmt->fetch();
$motherNumber = get_setting($pdo, 'mother_number', '09649230864');

$isOnline = false;
if ($device && !empty($device['last_seen'])) {
    $ts = strtotime($device['last_seen'] . ' UTC');
    if ($ts !== false && (time() - $ts) <= 180) {
        $isOnline = true;
    }
}

$famStmt = $pdo->prepare("SELECT slot, phone FROM family_numbers WHERE user_id = ? ORDER BY slot ASC");
$famStmt->execute([$uid]);
$familyMap = [];
foreach ($famStmt->fetchAll() as $r) $familyMap[(int)$r['slot']] = $r['phone'];

$spdStmt = $pdo->prepare("SELECT slot, phone, label FROM speed_dials WHERE user_id = ? ORDER BY slot ASC");
$spdStmt->execute([$uid]);
$speedMap = [];
foreach ($spdStmt->fetchAll() as $r) $speedMap[(int)$r['slot']] = $r;

// Usage summary (today & this month)
$todayPrefix = gmdate('Y-m-d');
$monthPrefix = gmdate('Y-m');
$todayStats = $pdo->prepare("SELECT COUNT(*) AS cnt, COALESCE(SUM(duration_s), 0) AS sec FROM call_logs WHERE user_id = ? AND started_at LIKE ?");
$todayStats->execute([$uid, $todayPrefix . '%']);
$todayRow = $todayStats->fetch();

$monthStats = $pdo->prepare("SELECT COUNT(*) AS cnt, COALESCE(SUM(duration_s), 0) AS sec FROM call_logs WHERE user_id = ? AND started_at LIKE ?");
$monthStats->execute([$uid, $monthPrefix . '%']);
$monthRow = $monthStats->fetch();

// Call log filters
$fResult = trim((string)($_GET['result'] ?? ''));
$fQuery = trim((string)($_GET['q'] ?? ''));
$logSql = "SELECT * FROM call_logs WHERE user_id = ?";
$logParams = [$uid];
if ($fResult !== '') {
    $logSql .= " AND result = ?";
    $logParams[] = $fResult;
}
if ($fQuery !== '') {
    $logSql .= " AND (caller LIKE ? OR destination LIKE ?)";
    $logParams[] = '%' . $fQuery . '%';
    $logParams[] = '%' . $fQuery . '%';
}
$logSql .= " ORDER BY id DESC LIMIT 100";
$logStmt = $pdo->prepare($logSql);
$logStmt->execute($logParams);
$logs = $logStmt->fetchAll();
?>
<!doctype html>
<html lang="bn">
<head>
  <meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
  <title>ড্যাশবোর্ড — Salam Callback</title>
  <link rel="stylesheet" href="assets/style.css">
</head>
<body>
  <div class="container">
    <div class="topbar">
      <div class="brand">
        <span>Salam Callback</span>
        <span class="badge <?= $isOnline ? 'badge-green' : 'badge-red' ?>"><?= $isOnline ? 'ফোন অনলাইন' : 'ফোন অফলাইন' ?></span>
        <?php if ($device): ?>
          <span class="badge <?= ((int)$device['sip_registered'] === 1) ? 'badge-blue' : 'badge-amber' ?>">
            <?= ((int)$device['sip_registered'] === 1) ? 'SIP রেজিস্টার্ড' : 'SIP অফলাইন' ?>
          </span>
        <?php endif; ?>
      </div>
      <div class="flex-row">
        <span class="muted"><?= h($user['name']) ?> (<?= h($user['mobile']) ?>)</span>
        <button type="button" class="btn btn-outline btn-sm" id="themeBtn">থিম</button>
        <a class="btn btn-red btn-sm" href="?logout=1">লগআউট</a>
      </div>
    </div>

    <?php if ($msg !== ''): ?><div class="alert alert-ok"><?= h($msg) ?></div><?php endif; ?>
    <?php if ($err !== ''): ?><div class="alert alert-err"><?= h($err) ?></div><?php endif; ?>
    <?php if ($device && !empty($device['last_error'])): ?>
      <div class="alert alert-err">সর্বশেষ ত্রুটি: <?= h($device['last_error']) ?></div>
    <?php endif; ?>

    <!-- Mother Number & 1-Click Server Toggle -->
    <div class="hero-card" style="padding:18px 20px;">
      <div class="flex-row" style="justify-content:space-between;">
        <div>
          <div class="mother-pill" style="margin-bottom:6px;">মাদার নাম্বার: <?= h($motherNumber) ?></div>
          <div style="font-weight:700;font-size:1.05rem;">নিবন্ধিত ফ্যামিলি নাম্বার থেকে <?= h($motherNumber) ?>-এ মিসড কল দিন (০ টাকা)</div>
          <div class="muted">কল ২ সেকেন্ড পর আপনার SIP গেটওয়ে থেকে আসবে; অপর প্রান্ত ব্যস্ত থাকলে রি-ডায়াল লুপে অন্য নাম্বার চাপতে পারবেন।</div>
        </div>
        <form method="post">
          <input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>">
          <input type="hidden" name="form_action" value="toggle_server">
          <input type="hidden" name="next_enabled" value="<?= ((int)$user['server_enabled'] === 1) ? '0' : '1' ?>">
          <button type="submit" class="btn <?= ((int)$user['server_enabled'] === 1) ? 'btn-red' : 'btn-green' ?>">
            <?= ((int)$user['server_enabled'] === 1) ? '১-ক্লিকে Disable করুন' : '১-ক্লিকে Enable করুন' ?>
          </button>
        </form>
      </div>
    </div>

    <!-- Usage Summary -->
    <div class="grid" style="margin-bottom:16px;">
      <div class="stat-card">
        <div class="stat-label">আজকের সেশন</div>
        <div class="stat-value"><?= (int)$todayRow['cnt'] ?> <span class="muted">/ <?= (int)$user['max_sessions_per_day'] ?></span></div>
      </div>
      <div class="stat-card">
        <div class="stat-label">আজকের টকটাইম</div>
        <div class="stat-value"><?= round(((int)$todayRow['sec']) / 60, 1) ?> মিনিট</div>
      </div>
      <div class="stat-card">
        <div class="stat-label">এই মাসের সেশন</div>
        <div class="stat-value"><?= (int)$monthRow['cnt'] ?></div>
      </div>
      <div class="stat-card">
        <div class="stat-label">এই মাসের টকটাইম</div>
        <div class="stat-value"><?= round(((int)$monthRow['sec']) / 60, 1) ?> মিনিট</div>
      </div>
    </div>

    <!-- Smart Shortcodes Quick Reference -->
    <div class="grid" style="margin-bottom:16px;">
      <div class="shortcode-box">
        <div class="shortcode-key">000#</div>
        <div><strong>অটো রি-ডায়াল</strong><div class="muted">সর্বশেষ কল করা নাম্বারে ডায়াল</div></div>
      </div>
      <div class="shortcode-box">
        <div class="shortcode-key">001#</div>
        <div><strong>মিসড কল ব্যাক</strong><div class="muted">সর্বশেষ ইনকামিং কলারকে কল</div></div>
      </div>
      <div class="shortcode-box">
        <div class="shortcode-key">1#–50#</div>
        <div><strong>স্পিড ডায়াল</strong><div class="muted">সেভ করা শর্ট কোড কল</div></div>
      </div>
      <div class="shortcode-box">
        <div class="shortcode-key">*</div>
        <div><strong>ইনপুট মুছুন</strong><div class="muted">ভুল ডিজিট মুছে পুনরায় দিন</div></div>
      </div>
    </div>

    <!-- Device Token Card -->
    <div class="card">
      <h3>ডিভাইস টোকেন (App Sync Token)</h3>
      <div class="token-box" id="deviceTokenBox"><?= h($device['token'] ?? '') ?></div>
      <div class="flex-row">
        <button type="button" class="btn btn-sm" onclick="copyToken()">টোকেন কপি করুন</button>
        <form method="post" style="display:inline;" onsubmit="return confirm('নতুন টোকেন তৈরি করলে পুরনো টোকেন কাজ করবে না। নিশ্চিত?');">
          <input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>">
          <input type="hidden" name="form_action" value="regen_token">
          <button type="submit" class="btn btn-amber btn-sm">নতুন টোকেন তৈরি করুন</button>
        </form>
        <span class="muted">সর্বশেষ সিঙ্ক: <?= h($device['last_seen'] ?? 'কখনোই না') ?> UTC</span>
      </div>
    </div>

    <!-- Server Mode & Numbers Config -->
    <div class="card">
      <h3>সার্ভার মোড সেটিংস</h3>
      <form method="post">
        <input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>">
        <input type="hidden" name="form_action" value="save_settings">

        <div class="grid">
          <div>
            <label>
              <input type="checkbox" name="server_enabled" value="1" <?= ((int)$user['server_enabled'] === 1) ? 'checked' : '' ?> style="width:auto;margin-right:6px;">
              সার্ভার মোড চালু (Enabled)
            </label>
          </div>
          <div>
            <label>৪-ডিজিট PIN (ঐচ্ছিক, না চাইলে খালি রাখুন)</label>
            <input type="text" name="pin" maxlength="4" pattern="\d{4}|" value="<?= h($user['pin']) ?>" placeholder="যেমন: 1234">
          </div>
          <div>
            <label>কলব্যাক অপেক্ষা (সেকেন্ড)</label>
            <input type="number" name="callback_delay" min="1" max="30" value="<?= (int)$user['callback_delay'] ?>">
          </div>
          <div>
            <label>অজানা নম্বর কল করলে কী হবে?</label>
            <select name="unknown_behavior">
              <option value="ring" <?= $user['unknown_behavior'] === 'ring' ? 'selected' : '' ?>>স্বাভাবিক রিং হবে (Ring normally)</option>
              <option value="reject" <?= $user['unknown_behavior'] === 'reject' ? 'selected' : '' ?>>কেটে দেবে (Reject 486)</option>
            </select>
          </div>
        </div>

        <h4 style="margin-bottom:8px;">ফ্যামিলি নম্বরসমূহ (সর্বোচ্চ ৫টি — মিসড কল দিলে কলব্যাক পাবে)</h4>
        <div class="grid">
          <?php for ($i = 1; $i <= 5; $i++): ?>
            <div>
              <label>ফ্যামিলি #<?= $i ?></label>
              <input type="text" name="family[]" value="<?= h($familyMap[$i] ?? '') ?>" placeholder="017XXXXXXXX">
            </div>
          <?php endfor; ?>
        </div>

        <details style="margin:10px 0 16px 0;">
          <summary>স্পিড ডায়াল ১–৫০ (ক্লিক করে খুলুন)</summary>
          <div class="grid" style="margin-top:10px;">
            <?php for ($s = 1; $s <= 50; $s++): ?>
              <div class="stat-card">
                <label>স্পিড #<?= $s ?> (ডায়াল <?= $s ?>#)</label>
                <input type="text" name="speed_phone[<?= $s ?>]" value="<?= h($speedMap[$s]['phone'] ?? '') ?>" placeholder="01XXXXXXXXX">
                <input type="text" name="speed_label[<?= $s ?>]" value="<?= h($speedMap[$s]['label'] ?? '') ?>" placeholder="নাম (ঐচ্ছিক)">
              </div>
            <?php endfor; ?>
          </div>
        </details>

        <button class="btn btn-green" type="submit">সেটিংস সেভ করুন</button>
      </form>
    </div>

    <!-- Recent Call Logs -->
    <div class="card">
      <h3>সাম্প্রতিক কল লগ</h3>
      <form method="get" class="flex-row" style="margin-bottom:12px;">
        <input type="text" name="q" value="<?= h($fQuery) ?>" placeholder="নম্বর খুঁজুন..." style="max-width:220px;margin:0;">
        <select name="result" style="max-width:180px;margin:0;">
          <option value="">সব ফলাফল</option>
          <option value="completed" <?= $fResult === 'completed' ? 'selected' : '' ?>>completed</option>
          <option value="busy" <?= $fResult === 'busy' ? 'selected' : '' ?>>busy</option>
          <option value="wrong_pin" <?= $fResult === 'wrong_pin' ? 'selected' : '' ?>>wrong_pin</option>
          <option value="timeout" <?= $fResult === 'timeout' ? 'selected' : '' ?>>timeout</option>
          <option value="caller_no_answer" <?= $fResult === 'caller_no_answer' ? 'selected' : '' ?>>caller_no_answer</option>
        </select>
        <button class="btn btn-sm" type="submit">ফিল্টার</button>
        <a class="btn btn-outline btn-sm" href="dashboard.php">রিসেট</a>
      </form>
      <div class="table-wrap">
        <table>
          <thead><tr><th>সময় (UTC)</th><th>কলার</th><th>গন্তব্য</th><th>স্থায়িত্ব</th><th>ফলাফল</th></tr></thead>
          <tbody>
            <?php if (!$logs): ?>
              <tr><td colspan="5" class="muted">কোনো কল লগ পাওয়া যায়নি।</td></tr>
            <?php else: foreach ($logs as $l): ?>
              <tr>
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

    <!-- How-to & Password Change -->
    <div class="grid">
      <div class="card">
        <h3>ব্যবহারবিধি (সংক্ষিপ্ত)</h3>
        <ol class="muted" style="padding-left:18px;margin:0;">
          <li>উপরের ডিভাইস টোকেন কপি করে ফোনের <strong>Salam Caller -> Settings -> Server Mode</strong> এ পেস্ট করুন।</li>
          <li>ফ্যামিলি নম্বরে আপনার পরিবারের নম্বর দিন (সর্বোচ্চ ৫টি)।</li>
          <li>ফ্যামিলি নম্বর থেকে আপনার ০৯৬ নম্বরে কল দিলে ফোন না ধরেই কেটে দেবে ও ২ সেকেন্ড পর কলব্যাক করবে।</li>
          <li>কল ধরে পিন (যদি সেট থাকে) ও # চাপুন, তারপর গন্তব্য নম্বর (বা 1#-50#, 000# রিডায়াল, 001# শেষ কলার) চাপুন।</li>
          <li>ভুল চাপলে * চেপে মুছে আবার দিন।</li>
        </ol>
      </div>
      <div class="card">
        <h3>পাসওয়ার্ড পরিবর্তন</h3>
        <form method="post">
          <input type="hidden" name="csrf_token" value="<?= h(csrf_token()) ?>">
          <input type="hidden" name="form_action" value="change_password">
          <label>বর্তমান পাসওয়ার্ড</label>
          <input type="password" name="current_password" required>
          <label>নতুন পাসওয়ার্ড (কমপক্ষে ৮ অক্ষর)</label>
          <input type="password" name="new_password" required minlength="8">
          <label>নতুন পাসওয়ার্ড নিশ্চিত করুন</label>
          <input type="password" name="confirm_password" required minlength="8">
          <button class="btn" type="submit">পাসওয়ার্ড আপডেট করুন</button>
        </form>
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
    function copyToken() {
      const txt = document.getElementById('deviceTokenBox').innerText.trim();
      navigator.clipboard.writeText(txt).then(() => alert('টোকেন কপি করা হয়েছে!'));
    }
  </script>
</body>
</html>
