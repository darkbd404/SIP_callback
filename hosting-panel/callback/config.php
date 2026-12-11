<?php
// Salam Callback - Shared Configuration, PDO Auto-Schema, Security & Helpers
declare(strict_types=1);

// Database driver: 'sqlite' (default, zero config) or 'mysql'
const DB_DRIVER = 'sqlite';
const SQLITE_PATH = __DIR__ . '/data/salam_callback.sqlite';

// Optional MySQL settings (used only if DB_DRIVER === 'mysql')
const MYSQL_HOST = 'localhost';
const MYSQL_DB   = 'salam_callback';
const MYSQL_USER = 'db_user';
const MYSQL_PASS = 'db_pass';

function get_pdo(): PDO {
    static $pdo = null;
    if ($pdo !== null) return $pdo;

    if (DB_DRIVER === 'mysql') {
        $dsn = 'mysql:host=' . MYSQL_HOST . ';dbname=' . MYSQL_DB . ';charset=utf8mb4';
        $pdo = new PDO($dsn, MYSQL_USER, MYSQL_PASS, [
            PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
            PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
            PDO::ATTR_EMULATE_PREPARES => false,
        ]);
    } else {
        $dir = dirname(SQLITE_PATH);
        if (!is_dir($dir)) {
            mkdir($dir, 0750, true);
        }
        $pdo = new PDO('sqlite:' . SQLITE_PATH, null, null, [
            PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
            PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
        ]);
        $pdo->exec('PRAGMA journal_mode = WAL;');
        $pdo->exec('PRAGMA foreign_keys = ON;');
    }

    init_schema($pdo);
    return $pdo;
}

function init_schema(PDO $pdo): void {
    $isSqlite = (DB_DRIVER === 'sqlite');
    $autoInc = $isSqlite ? 'INTEGER PRIMARY KEY AUTOINCREMENT' : 'INT AUTO_INCREMENT PRIMARY KEY';

    $pdo->exec("CREATE TABLE IF NOT EXISTS admins (
        id $autoInc,
        username VARCHAR(64) NOT NULL UNIQUE,
        password_hash VARCHAR(255) NOT NULL,
        created_at DATETIME DEFAULT CURRENT_TIMESTAMP
    )");

    $pdo->exec("CREATE TABLE IF NOT EXISTS users (
        id $autoInc,
        name VARCHAR(120) NOT NULL,
        mobile VARCHAR(20) NOT NULL UNIQUE,
        password_hash VARCHAR(255) NOT NULL,
        status VARCHAR(20) NOT NULL DEFAULT 'pending',
        server_enabled TINYINT NOT NULL DEFAULT 1,
        pin VARCHAR(8) NOT NULL DEFAULT '',
        callback_delay INT NOT NULL DEFAULT 2,
        unknown_behavior VARCHAR(16) NOT NULL DEFAULT 'ring',
        max_session_minutes INT NOT NULL DEFAULT 60,
        max_sessions_per_day INT NOT NULL DEFAULT 50,
        created_at DATETIME DEFAULT CURRENT_TIMESTAMP
    )");

    $pdo->exec("CREATE TABLE IF NOT EXISTS devices (
        id $autoInc,
        user_id INT NOT NULL UNIQUE,
        token VARCHAR(128) NOT NULL UNIQUE,
        last_seen DATETIME NULL,
        sip_registered TINYINT NOT NULL DEFAULT 0,
        last_error VARCHAR(255) NOT NULL DEFAULT '',
        status VARCHAR(32) NOT NULL DEFAULT 'offline',
        updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    )");

    $pdo->exec("CREATE TABLE IF NOT EXISTS family_numbers (
        id $autoInc,
        user_id INT NOT NULL,
        phone VARCHAR(20) NOT NULL,
        slot INT NOT NULL,
        UNIQUE(user_id, slot),
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    )");

    $pdo->exec("CREATE TABLE IF NOT EXISTS speed_dials (
        id $autoInc,
        user_id INT NOT NULL,
        slot INT NOT NULL,
        phone VARCHAR(20) NOT NULL,
        label VARCHAR(60) NOT NULL DEFAULT '',
        UNIQUE(user_id, slot),
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    )");

    $pdo->exec("CREATE TABLE IF NOT EXISTS call_logs (
        id $autoInc,
        user_id INT NOT NULL,
        caller VARCHAR(32) NOT NULL,
        destination VARCHAR(32) NOT NULL DEFAULT '',
        started_at VARCHAR(40) NOT NULL,
        duration_s INT NOT NULL DEFAULT 0,
        result VARCHAR(32) NOT NULL,
        created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    )");

    $pdo->exec("CREATE TABLE IF NOT EXISTS settings (
        skey VARCHAR(64) PRIMARY KEY,
        svalue TEXT NOT NULL
    )");

    $pdo->exec("CREATE TABLE IF NOT EXISTS login_attempts (
        id $autoInc,
        ip VARCHAR(64) NOT NULL,
        account_key VARCHAR(64) NOT NULL,
        attempted_at INT NOT NULL
    )");

    $pdo->exec("CREATE TABLE IF NOT EXISTS admin_log (
        id $autoInc,
        admin_username VARCHAR(64) NOT NULL,
        action VARCHAR(80) NOT NULL,
        target VARCHAR(120) NOT NULL DEFAULT '',
        details TEXT NOT NULL DEFAULT '',
        created_at DATETIME DEFAULT CURRENT_TIMESTAMP
    )");

    $pdo->exec("CREATE TABLE IF NOT EXISTS api_rate_limits (
        token_hash VARCHAR(64) NOT NULL,
        window_start INT NOT NULL,
        req_count INT NOT NULL DEFAULT 1,
        PRIMARY KEY (token_hash)
    )");

    // Seed default system settings
    $defaults = [
        'mother_number' => '09649230864',
        'auto_approve' => '0',
        'default_max_session_minutes' => '60',
        'default_max_sessions_per_day' => '50',
        'telegram_bot_token' => '',
        'telegram_chat_id' => '',
    ];
    $stmt = $pdo->prepare("INSERT OR IGNORE INTO settings (skey, svalue) VALUES (?, ?)");
    if (!$isSqlite) {
        $stmt = $pdo->prepare("INSERT IGNORE INTO settings (skey, svalue) VALUES (?, ?)");
    }
    foreach ($defaults as $k => $v) {
        $stmt->execute([$k, $v]);
    }
}

function start_secure_session(string $sessionName = 'SALAM_USER_SESSID'): void {
    if (session_status() === PHP_SESSION_ACTIVE) return;
    $isHttps = (!empty($_SERVER['HTTPS']) && $_SERVER['HTTPS'] !== 'off')
        || (($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? '') === 'https');
    session_name($sessionName);
    session_set_cookie_params([
        'lifetime' => 0,
        'path' => '/',
        'domain' => '',
        'secure' => $isHttps,
        'httponly' => true,
        'samesite' => 'Lax',
    ]);
    session_start();
}

function csrf_token(): string {
    if (empty($_SESSION['csrf_token'])) {
        $_SESSION['csrf_token'] = bin2hex(random_bytes(32));
    }
    return $_SESSION['csrf_token'];
}

function verify_csrf(): void {
    $token = $_POST['csrf_token'] ?? '';
    if (!is_string($token) || empty($_SESSION['csrf_token']) || !hash_equals($_SESSION['csrf_token'], $token)) {
        http_response_code(403);
        exit('Invalid CSRF token. Please refresh and try again.');
    }
}

function h(?string $s): string {
    return htmlspecialchars((string)$s, ENT_QUOTES | ENT_SUBSTITUTE, 'UTF-8');
}

function normalize_bd_number(?string $raw): ?string {
    $digits = preg_replace('/[^0-9]/', '', (string)$raw);
    if (str_starts_with($digits, '880') && strlen($digits) >= 13) {
        $digits = substr($digits, 2);
    } elseif (str_starts_with($digits, '00880') && strlen($digits) >= 15) {
        $digits = substr($digits, 4);
    }
    if (preg_match('/^01[3-9]\d{8}$/', $digits)) return $digits;
    if (preg_match('/^09\d{8,10}$/', $digits)) return $digits;
    return null;
}

function client_ip(): string {
    return substr((string)($_SERVER['REMOTE_ADDR'] ?? '0.0.0.0'), 0, 64);
}

function is_rate_limited(PDO $pdo, string $accountKey): bool {
    $cutoff = time() - 900; // 15 minutes
    $pdo->prepare("DELETE FROM login_attempts WHERE attempted_at < ?")->execute([$cutoff]);

    $ip = client_ip();
    $stmtIp = $pdo->prepare("SELECT COUNT(*) FROM login_attempts WHERE ip = ? AND attempted_at >= ?");
    $stmtIp->execute([$ip, $cutoff]);
    if ((int)$stmtIp->fetchColumn() >= 5) return true;

    $stmtAcct = $pdo->prepare("SELECT COUNT(*) FROM login_attempts WHERE account_key = ? AND attempted_at >= ?");
    $stmtAcct->execute([$accountKey, $cutoff]);
    return (int)$stmtAcct->fetchColumn() >= 5;
}

function record_failed_login(PDO $pdo, string $accountKey): void {
    $pdo->prepare("INSERT INTO login_attempts (ip, account_key, attempted_at) VALUES (?, ?, ?)")
        ->execute([client_ip(), $accountKey, time()]);
}

function clear_failed_logins(PDO $pdo, string $accountKey): void {
    $pdo->prepare("DELETE FROM login_attempts WHERE ip = ? OR account_key = ?")
        ->execute([client_ip(), $accountKey]);
}

function get_setting(PDO $pdo, string $key, string $default = ''): string {
    $stmt = $pdo->prepare("SELECT svalue FROM settings WHERE skey = ?");
    $stmt->execute([$key]);
    $val = $stmt->fetchColumn();
    return $val === false ? $default : (string)$val;
}

function set_setting(PDO $pdo, string $key, string $value): void {
    $stmt = $pdo->prepare("REPLACE INTO settings (skey, svalue) VALUES (?, ?)");
    $stmt->execute([$key, $value]);
}

function generate_device_token(): string {
    return bin2hex(random_bytes(32));
}

function send_telegram_alert(PDO $pdo, string $text): void {
    $botToken = trim(get_setting($pdo, 'telegram_bot_token', ''));
    $chatId = trim(get_setting($pdo, 'telegram_chat_id', ''));
    if ($botToken === '' || $chatId === '') return;

    $url = 'https://api.telegram.org/bot' . urlencode($botToken) . '/sendMessage';
    $payload = http_build_query([
        'chat_id' => $chatId,
        'text' => $text,
    ]);
    $ctx = stream_context_create([
        'http' => [
            'method' => 'POST',
            'header' => "Content-Type: application/x-www-form-urlencoded\r\n",
            'content' => $payload,
            'timeout' => 5,
        ],
    ]);
    @file_get_contents($url, false, $ctx);
}

function admin_exists(PDO $pdo): bool {
    return (int)$pdo->query("SELECT COUNT(*) FROM admins")->fetchColumn() > 0;
}
