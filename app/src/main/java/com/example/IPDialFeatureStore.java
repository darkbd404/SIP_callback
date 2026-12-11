package com.example;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class IPDialFeatureStore {

    private static final String PREF = "sip_features";

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static void setSipProfile(Context c, String user, String pass,
                                      String server, int port, String accountName) {
        // [ServerMode] Store SIP credentials in Android Keystore via IPDialSecureStore
        IPDialSecureStore.saveSipCredentials(c, user, pass, server, port, accountName);
        p(c).edit().putString("account_name",
                accountName == null ? "" : accountName.trim()).apply();
    }

    public static void setSipProfile(Context c, String user, String pass,
                                      String server, int port) {
        IPDialSecureStore.saveSipCredentials(c, user, pass, server, port, getAccountName(c));
    }

    public static String getSipUser(Context c) {
        return IPDialSecureStore.getSipUsername(c);
    }

    public static String getSipPass(Context c) {
        return IPDialSecureStore.getSipPassword(c);
    }

    public static String getSipServer(Context c) {
        String s = IPDialSecureStore.getSipServer(c);
        return s.isEmpty() ? p(c).getString("sip_server", "") : s;
    }

    public static int getSipPort(Context c) {
        return IPDialSecureStore.getSipPort(c);
    }

    public static void setAutoRecord(Context c, boolean v) {
        p(c).edit().putBoolean("auto_record", v).apply();
    }

    public static boolean isAutoRecord(Context c) {
        return p(c).getBoolean("auto_record", false);
    }

    public static void setBackgroundEnabled(Context c, boolean v) {
        p(c).edit().putBoolean("background", v).apply();
    }

    public static boolean isBackgroundEnabled(Context c) {
        return p(c).getBoolean("background", true) || isServerModeEnabled(c);
    }

    public static void setTheme(Context c, String v) {
        p(c).edit().putString("theme", v).apply();
    }

    public static String getTheme(Context c) {
        return p(c).getString("theme", "Light");
    }

    public static void setLanguage(Context c, String v) {
        p(c).edit().putString("language", v).apply();
        // [ServerMode] Sync short code used by MainActivity
        p(c).edit().putString("lang", "বাংলা".equals(v) || "bn".equalsIgnoreCase(v) ? "bn" : "en").apply();
    }

    public static String getLanguage(Context c) {
        return p(c).getString("language", "English");
    }

    public static void setDialpadStyle(Context c, String v) {
        p(c).edit().putString("dialpad_style", v).apply();
    }

    public static String getDialpadStyle(Context c) {
        return p(c).getString("dialpad_style", "Modern Round");
    }

    public static void setIconPack(Context c, String v) {
        p(c).edit().putString("icon_pack", v).apply();
    }

    public static String getIconPack(Context c) {
        return p(c).getString("icon_pack", "Default");
    }

    public static void setProfileMode(Context c, String v) {
        p(c).edit().putString("profile_mode", v).apply();
    }

    public static String getProfileMode(Context c) {
        return p(c).getString("profile_mode", "Professional");
    }

    public static void setBalanceApi(Context c, String url, String token) {
        // [ServerMode] Enforce HTTPS and store token in Keystore
        IPDialSecureStore.setBalanceToken(c, token);
        p(c).edit()
                .putString("balance_url", url == null ? "" : url.trim())
                .remove("balance_token")
                .apply();
    }

    public static String getBalanceApi(Context c) {
        return p(c).getString("balance_url", "");
    }

    public static String getBalanceToken(Context c) {
        String legacy = p(c).getString("balance_token", "");
        if (!legacy.isEmpty()) {
            IPDialSecureStore.setBalanceToken(c, legacy);
            p(c).edit().remove("balance_token").apply();
            return legacy;
        }
        return IPDialSecureStore.getBalanceToken(c);
    }

    public static void setBalance(Context c, String balance, String currency) {
        p(c).edit()
                .putString("last_balance", balance == null ? "" : balance)
                .putString("last_currency", currency == null ? "" : currency)
                .apply();
    }

    public static String getBalance(Context c) {
        return p(c).getString("last_balance", "");
    }

    public static String getBalanceCurrency(Context c) {
        return p(c).getString("last_currency", "");
    }

    public static String getAccountName(Context c) {
        return p(c).getString("account_name", "");
    }

    public static void clearSipProfile(Context c) {
        IPDialSecureStore.clearSipCredentials(c);
        p(c).edit()
                .remove("sip_user")
                .remove("sip_pass")
                .remove("sip_server")
                .remove("sip_port")
                .remove("account_name")
                .apply();
    }

    // ==================== [ServerMode] Settings & Sync Cache ====================

    public static void setServerModeEnabled(Context c, boolean enabled) {
        p(c).edit().putBoolean("server_mode_enabled", enabled).apply();
    }

    public static boolean isServerModeEnabled(Context c) {
        return p(c).getBoolean("server_mode_enabled", false);
    }

    public static void setPanelEnabled(Context c, boolean enabled) {
        p(c).edit().putBoolean("panel_enabled", enabled).apply();
    }

    public static boolean isPanelEnabled(Context c) {
        return p(c).getBoolean("panel_enabled", true);
    }

    public static void setServerBlockedByPanel(Context c, boolean blocked) {
        p(c).edit().putBoolean("panel_blocked", blocked).apply();
    }

    public static boolean isServerBlockedByPanel(Context c) {
        return p(c).getBoolean("panel_blocked", false);
    }

    public static void setServerPin(Context c, String pin) {
        p(c).edit().putString("server_pin", pin == null ? "" : pin.trim()).apply();
    }

    public static String getServerPin(Context c) {
        return p(c).getString("server_pin", "");
    }

    public static void setCallbackDelaySec(Context c, int sec) {
        p(c).edit().putInt("server_cb_delay", Math.max(1, Math.min(30, sec))).apply();
    }

    public static int getCallbackDelaySec(Context c) {
        return p(c).getInt("server_cb_delay", 2);
    }

    public static void setUnknownCallerBehavior(Context c, String behavior) {
        p(c).edit().putString("server_unknown_behavior",
                "reject".equalsIgnoreCase(behavior) ? "reject" : "ring").apply();
    }

    public static String getUnknownCallerBehavior(Context c) {
        return p(c).getString("server_unknown_behavior", "ring");
    }

    public static void setMaxSessionMinutes(Context c, int mins) {
        p(c).edit().putInt("server_max_session_min", Math.max(1, Math.min(240, mins))).apply();
    }

    public static int getMaxSessionMinutes(Context c) {
        return p(c).getInt("server_max_session_min", 60);
    }

    public static void setMaxSessionsPerDay(Context c, int max) {
        p(c).edit().putInt("server_max_sessions_day", Math.max(0, max)).apply();
    }

    public static int getMaxSessionsPerDay(Context c) {
        return p(c).getInt("server_max_sessions_day", 50);
    }

    public static void setFamilyNumbers(Context c, List<String> numbers) {
        JSONArray arr = new JSONArray();
        if (numbers != null) {
            for (String n : numbers) {
                if (n != null && !n.trim().isEmpty()) arr.put(n.trim());
            }
        }
        p(c).edit().putString("server_family_json", arr.toString()).apply();
    }

    public static List<String> getFamilyNumbers(Context c) {
        ArrayList<String> list = new ArrayList<String>();
        try {
            JSONArray arr = new JSONArray(p(c).getString("server_family_json", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String n = arr.optString(i, "").trim();
                if (!n.isEmpty()) list.add(n);
            }
        } catch (Exception ignored) {}
        return list;
    }

    public static void setSpeedDialsJson(Context c, JSONObject obj) {
        p(c).edit().putString("server_speed_json", obj == null ? "{}" : obj.toString()).apply();
    }

    public static Map<Integer, String> getSpeedDials(Context c) {
        HashMap<Integer, String> map = new HashMap<Integer, String>();
        try {
            JSONObject obj = new JSONObject(p(c).getString("server_speed_json", "{}"));
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                int slot = Integer.parseInt(k);
                String num = obj.optString(k, "").trim();
                if (slot >= 1 && slot <= 50 && !num.isEmpty()) {
                    map.put(slot, num);
                }
            }
        } catch (Exception ignored) {}
        return map;
    }

    public static void setLastDestination(Context c, String dest) {
        p(c).edit().putString("server_last_dest", dest == null ? "" : dest).apply();
    }

    public static String getLastDestination(Context c) {
        return p(c).getString("server_last_dest", "");
    }

    public static void setLastIncomingForCaller(Context c, String familyNum, String otherNum) {
        if (familyNum == null || otherNum == null) return;
        p(c).edit().putString("last_caller_for_" + familyNum, otherNum).apply();
    }

    public static String getLastIncomingForCaller(Context c, String familyNum) {
        return p(c).getString("last_caller_for_" + familyNum, "");
    }

    public static int getTodaySessionsCount(Context c) {
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        String savedDate = p(c).getString("server_sessions_date", "");
        if (!today.equals(savedDate)) return 0;
        return p(c).getInt("server_sessions_today", 0);
    }

    public static void incrementTodaySessionsCount(Context c) {
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        String savedDate = p(c).getString("server_sessions_date", "");
        int count = today.equals(savedDate) ? p(c).getInt("server_sessions_today", 0) : 0;
        p(c).edit()
                .putString("server_sessions_date", today)
                .putInt("server_sessions_today", count + 1)
                .apply();
    }

    public static void setLastSyncResult(Context c, boolean ok, String error) {
        p(c).edit()
                .putLong("server_last_sync_ms", System.currentTimeMillis())
                .putBoolean("server_last_sync_ok", ok)
                .putString("server_last_sync_err", error == null ? "" : error)
                .apply();
    }

    public static long getLastSyncTimeMs(Context c) {
        return p(c).getLong("server_last_sync_ms", 0L);
    }

    public static boolean getLastSyncOk(Context c) {
        return p(c).getBoolean("server_last_sync_ok", false);
    }

    public static String getLastSyncError(Context c) {
        return p(c).getString("server_last_sync_err", "");
    }

    public static String getPanelBaseUrl(Context c) {
        String url = p(c).getString("panel_base_url", "https://salam864.shop/Callback/");
        if ("https://salam864.shop/callback/".equals(url)) {
            return "https://salam864.shop/Callback/";
        }
        return url;
    }

    public static void setPanelBaseUrl(Context c, String url) {
        if (url == null || !url.trim().toLowerCase(Locale.US).startsWith("https://")) return;
        String clean = url.trim();
        if (!clean.endsWith("/")) clean += "/";
        p(c).edit().putString("panel_base_url", clean).apply();
    }

    private IPDialFeatureStore() {}
}
