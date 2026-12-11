package com.my.salam.caller;

import android.content.Context;
import android.content.SharedPreferences;

public final class IPDialFeatureStore {

    private static final String PREF = "sip_features";

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static void setSipProfile(Context c, String user, String pass,
                                      String server, int port, String accountName) {
        setSipProfile(c, user, pass, server, port);
        p(c).edit().putString("account_name",
                accountName == null ? "" : accountName.trim()).apply();
    }

    public static void setSipProfile(Context c, String user, String pass,
                                      String server, int port) {
        p(c).edit()
                .putString("sip_user", user == null ? "" : user.trim())
                .putString("sip_pass", pass == null ? "" : pass)
                .putString("sip_server", server == null ? "" : server.trim())
                .putInt("sip_port", port > 0 ? port : 5060)
                .apply();
    }

    public static String getSipUser(Context c) {
        return p(c).getString("sip_user", "");
    }

    public static String getSipPass(Context c) {
        return p(c).getString("sip_pass", "");
    }

    public static String getSipServer(Context c) {
        return p(c).getString("sip_server", "");
    }

    public static int getSipPort(Context c) {
        return p(c).getInt("sip_port", 5060);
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
        return p(c).getBoolean("background", true);
    }

    public static void setTheme(Context c, String v) {
        p(c).edit().putString("theme", v).apply();
    }

    public static String getTheme(Context c) {
        return p(c).getString("theme", "Light");
    }

    public static void setLanguage(Context c, String v) {
        p(c).edit().putString("language", v).apply();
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
        p(c).edit()
                .putString("balance_url", url == null ? "" : url.trim())
                .putString("balance_token", token == null ? "" : token)
                .apply();
    }

    public static String getBalanceApi(Context c) {
        return p(c).getString("balance_url", "");
    }

    public static String getBalanceToken(Context c) {
        return p(c).getString("balance_token", "");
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
        p(c).edit()
                .remove("sip_user")
                .remove("sip_pass")
                .remove("sip_server")
                .remove("sip_port")
                .remove("account_name")
                .apply();
    }

    private IPDialFeatureStore() {}
}
