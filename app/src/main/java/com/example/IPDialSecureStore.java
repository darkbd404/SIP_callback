package com.example;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

// [ServerMode] Android Keystore (AES-256-GCM) encrypted store for SIP credentials & tokens
public final class IPDialSecureStore {

    private static final String TAG = "SALAM_SERVER";
    private static final String KEY_ALIAS = "salam_sip_master_key_v1";
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String PREF_SECURE = "sip_secure_store";
    private static final int GCM_TAG_BITS = 128;
    private static final int IV_LEN = 12;

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
        if (entry instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build();
        kg.init(spec);
        return kg.generateKey();
    }

    private static String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) return "";
        try {
            SecretKey key = getOrCreateKey();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ct, 0, combined, iv.length, ct.length);
            return Base64.encodeToString(combined, Base64.NO_WRAP);
        } catch (Exception e) {
            Log.e(TAG, "Encrypt error", e);
            return "";
        }
    }

    private static String decrypt(String encoded) {
        if (encoded == null || encoded.isEmpty()) return "";
        try {
            byte[] combined = Base64.decode(encoded, Base64.NO_WRAP);
            if (combined.length <= IV_LEN) return "";
            byte[] iv = new byte[IV_LEN];
            byte[] ct = new byte[combined.length - IV_LEN];
            System.arraycopy(combined, 0, iv, 0, IV_LEN);
            System.arraycopy(combined, IV_LEN, ct, 0, ct.length);
            SecretKey key = getOrCreateKey();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Exception e) {
            Log.e(TAG, "Decrypt error", e);
            return "";
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF_SECURE, Context.MODE_PRIVATE);
    }

    public static void putSecret(Context c, String key, String value) {
        if (value == null || value.isEmpty()) {
            prefs(c).edit().remove(key).apply();
        } else {
            prefs(c).edit().putString(key, encrypt(value)).apply();
        }
    }

    public static String getSecret(Context c, String key) {
        String enc = prefs(c).getString(key, "");
        return enc.isEmpty() ? "" : decrypt(enc);
    }

    public static void saveSipCredentials(Context c, String username, String password,
                                          String server, int port, String display) {
        putSecret(c, "sip_username", username == null ? "" : username.trim());
        putSecret(c, "sip_password", password == null ? "" : password);
        prefs(c).edit()
                .putString("sip_server", server == null ? "" : server.trim())
                .putInt("sip_port", port > 0 ? port : 5060)
                .putString("sip_display", display == null ? "" : display.trim())
                .apply();
    }

    // Migrates any legacy plaintext SIP password out of sip_config / sip_features into Android Keystore
    public static void migrateLegacyCredentialsIfNeeded(Context c) {
        SharedPreferences legacyCfg = c.getApplicationContext().getSharedPreferences("sip_config", Context.MODE_PRIVATE);
        SharedPreferences legacyFeat = c.getApplicationContext().getSharedPreferences("sip_features", Context.MODE_PRIVATE);

        String u = legacyCfg.getString("username", "");
        String p = legacyCfg.getString("password", "");
        String h = legacyCfg.getString("server", "");
        int port = 5060;
        try { port = legacyCfg.getInt("port", 5060); } catch (Exception ignored) {}
        String disp = legacyCfg.getString("display", "");

        if (!u.isEmpty() || !p.isEmpty()) {
            saveSipCredentials(c, u, p, h, port, disp);
            legacyCfg.edit()
                    .remove("username")
                    .remove("password")
                    .remove("server")
                    .remove("port")
                    .remove("display")
                    .apply();
        }

        String fp = legacyFeat.getString("sip_pass", "");
        if (!fp.isEmpty()) {
            if (getSipPassword(c).isEmpty()) {
                saveSipCredentials(c,
                        legacyFeat.getString("sip_user", ""),
                        fp,
                        legacyFeat.getString("sip_server", ""),
                        legacyFeat.getInt("sip_port", 5060),
                        legacyFeat.getString("account_name", ""));
            }
            legacyFeat.edit().remove("sip_pass").remove("sip_user").apply();
        }
    }

    public static String getSipUsername(Context c) {
        migrateLegacyCredentialsIfNeeded(c);
        return getSecret(c, "sip_username");
    }

    public static String getSipPassword(Context c) {
        migrateLegacyCredentialsIfNeeded(c);
        return getSecret(c, "sip_password");
    }

    public static String getSipServer(Context c) {
        migrateLegacyCredentialsIfNeeded(c);
        return prefs(c).getString("sip_server", "");
    }

    public static int getSipPort(Context c) {
        migrateLegacyCredentialsIfNeeded(c);
        return prefs(c).getInt("sip_port", 5060);
    }

    public static String getSipDisplay(Context c) {
        migrateLegacyCredentialsIfNeeded(c);
        return prefs(c).getString("sip_display", "Salam Caller");
    }

    public static void clearSipCredentials(Context c) {
        prefs(c).edit()
                .remove("sip_username")
                .remove("sip_password")
                .remove("sip_server")
                .remove("sip_port")
                .remove("sip_display")
                .apply();
    }

    public static void setDeviceToken(Context c, String token) {
        putSecret(c, "panel_device_token", token == null ? "" : token.trim());
    }

    public static String getDeviceToken(Context c) {
        return getSecret(c, "panel_device_token");
    }

    public static void setBalanceToken(Context c, String token) {
        putSecret(c, "balance_api_token", token == null ? "" : token.trim());
    }

    public static String getBalanceToken(Context c) {
        return getSecret(c, "balance_api_token");
    }

    private IPDialSecureStore() {}
}
