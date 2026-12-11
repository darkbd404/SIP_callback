<?php
declare(strict_types=1);
require_once __DIR__ . '/config.php';

header('Content-Type: application/json; charset=UTF-8');

function json_fail(int $code, string $message): never {
    http_response_code($code);
    echo json_encode(['ok' => false, 'error' => $message], JSON_UNESCAPED_UNICODE);
    exit;
}

function get_bearer_token(): string {
    $hdr = $_SERVER['HTTP_AUTHORIZATION'] ?? $_SERVER['REDIRECT_HTTP_AUTHORIZATION'] ?? '';
    if ($hdr === '' && function_exists('apache_request_headers')) {
        $headers = apache_request_headers();
        $hdr = $headers['Authorization'] ?? $headers['authorization'] ?? '';
    }
    if (preg_match('/Bearer\s+([a-fA-F0-9]{16,128})/', $hdr, $m)) {
        return $m[1];
    }
    return '';
}

$pdo = get_pdo();
$token = get_bearer_token();
if ($token === '') {
    json_fail(401, 'Missing or invalid Bearer token');
}

// Per-token rate limit (max 60 requests / 60s)
$tokenHash = hash('sha256', $token);
$now = time();
$stmtRl = $pdo->prepare("SELECT window_start, req_count FROM api_rate_limits WHERE token_hash = ?");
$stmtRl->execute([$tokenHash]);
$rl = $stmtRl->fetch();
if ($rl && ($now - (int)$rl['window_start']) < 60) {
    if ((int)$rl['req_count'] >= 60) {
        json_fail(429, 'Rate limit exceeded');
    }
    $pdo->prepare("UPDATE api_rate_limits SET req_count = req_count + 1 WHERE token_hash = ?")->execute([$tokenHash]);
} else {
    $pdo->prepare("REPLACE INTO api_rate_limits (token_hash, window_start, req_count) VALUES (?, ?, 1)")
        ->execute([$tokenHash, $now]);
}

$stmt = $pdo->prepare("
    SELECT d.id AS device_id, d.user_id, u.name, u.mobile, u.status, u.server_enabled,
           u.pin, u.callback_delay, u.unknown_behavior, u.max_session_minutes, u.max_sessions_per_day
    FROM devices d
    JOIN users u ON u.id = d.user_id
    WHERE d.token = ?
");
$stmt->execute([$token]);
$device = $stmt->fetch();

if (!$device) {
    json_fail(401, 'Invalid device token');
}

if ($device['status'] !== 'active') {
    json_fail(403, 'Account is ' . $device['status']);
}

$rawBody = file_get_contents('php://input');
$input = json_decode($rawBody ?: '{}', true);
if (!is_array($input)) {
    json_fail(400, 'Invalid JSON body');
}

$action = (string)($input['action'] ?? $_POST['action'] ?? '');
$userId = (int)$device['user_id'];
$nowUtc = gmdate('Y-m-d H:i:s');

if ($action === 'config') {
    $pdo->prepare("UPDATE devices SET last_seen = ?, status = 'online', updated_at = ? WHERE id = ?")
        ->execute([$nowUtc, $nowUtc, (int)$device['device_id']]);

    $famStmt = $pdo->prepare("SELECT phone FROM family_numbers WHERE user_id = ? ORDER BY slot ASC LIMIT 5");
    $famStmt->execute([$userId]);
    $family = array_values(array_filter(array_map(fn($r) => (string)$r['phone'], $famStmt->fetchAll())));

    $spdStmt = $pdo->prepare("SELECT slot, phone FROM speed_dials WHERE user_id = ? ORDER BY slot ASC");
    $spdStmt->execute([$userId]);
    $speed = new stdClass();
    foreach ($spdStmt->fetchAll() as $row) {
        $slotKey = (string)(int)$row['slot'];
        if ((string)$row['phone'] !== '') {
            $speed->$slotKey = (string)$row['phone'];
        }
    }

    echo json_encode([
        'ok' => true,
        'blocked' => false,
        'enabled' => ((int)$device['server_enabled']) === 1,
        'pin' => (string)$device['pin'],
        'family' => $family,
        'speed' => $speed,
        'callback_delay' => (int)$device['callback_delay'],
        'unknown_behavior' => (string)$device['unknown_behavior'],
        'limits' => [
            'max_session_minutes' => (int)$device['max_session_minutes'],
            'max_sessions_per_day' => (int)$device['max_sessions_per_day'],
        ],
    ], JSON_UNESCAPED_UNICODE);
    exit;
}

if ($action === 'status') {
    $reg = !empty($input['registered']) ? 1 : 0;
    $lastError = substr(trim((string)($input['last_error'] ?? '')), 0, 250);
    $statusText = $reg ? 'online' : 'offline';

    $pdo->prepare("UPDATE devices SET last_seen = ?, sip_registered = ?, last_error = ?, status = ?, updated_at = ? WHERE id = ?")
        ->execute([$nowUtc, $reg, $lastError, $statusText, $nowUtc, (int)$device['device_id']]);

    if (!$reg && $lastError !== '') {
        send_telegram_alert($pdo, "Salam Callback Alert: {$device['name']} ({$device['mobile']}) SIP offline: {$lastError}");
    }

    echo json_encode(['ok' => true]);
    exit;
}

if ($action === 'log') {
    $caller = substr(trim((string)($input['caller'] ?? '')), 0, 32);
    $dest = substr(trim((string)($input['destination'] ?? '')), 0, 32);
    $startedAt = substr(trim((string)($input['started_at'] ?? $nowUtc)), 0, 40);
    $durationS = max(0, (int)($input['duration_s'] ?? 0));
    $result = substr(trim((string)($input['result'] ?? 'ended')), 0, 32);

    if ($caller === '') {
        json_fail(400, 'Missing caller');
    }

    $pdo->prepare("INSERT INTO call_logs (user_id, caller, destination, started_at, duration_s, result) VALUES (?, ?, ?, ?, ?, ?)")
        ->execute([$userId, $caller, $dest, $startedAt, $durationS, $result]);

    // Keep only the newest 1000 logs per user
    $pdo->prepare("DELETE FROM call_logs WHERE user_id = ? AND id NOT IN (SELECT id FROM (SELECT id FROM call_logs WHERE user_id = ? ORDER BY id DESC LIMIT 1000) t)")
        ->execute([$userId, $userId]);

    if (in_array($result, ['wrong_pin', 'busy', 'leg_a_failed'], true)) {
        send_telegram_alert($pdo, "Salam Callback ({$device['mobile']}): Caller {$caller} -> {$dest} [{$result}]");
    }

    echo json_encode(['ok' => true]);
    exit;
}

json_fail(400, 'Unknown action');
