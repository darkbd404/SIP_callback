package com.example;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public final class IPDialBalanceManager {

    public interface Listener {
        void onBalance(String balance, String currency);
        void onError(String message);
    }

    public static void refresh(final Context context, final Listener listener) {
        final String endpoint = IPDialFeatureStore.getBalanceApi(context);
        final String token = IPDialFeatureStore.getBalanceToken(context);

        if (endpoint == null || endpoint.trim().length() == 0) {
            if (listener != null) postError(listener, "Balance API URL is not configured");
            return;
        }

        // [ServerMode] Security fix: enforce HTTPS and never send SIP credentials in URL query string
        if (!endpoint.trim().toLowerCase(Locale.US).startsWith("https://")) {
            if (listener != null) postError(listener, "Balance API must use HTTPS");
            return;
        }

        new Thread(new Runnable() {
            @Override public void run() {
                HttpURLConnection conn = null;
                try {
                    String cleanUrl = endpoint.trim();
                    int qIdx = cleanUrl.indexOf('?');
                    if (qIdx > 0) {
                        cleanUrl = cleanUrl.substring(0, qIdx);
                    }

                    URL url = new URL(cleanUrl);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(10000);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Accept", "application/json");
                    conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

                    String deviceToken = IPDialSecureStore.getDeviceToken(context);
                    String effectiveToken = (token != null && token.trim().length() > 0)
                            ? token.trim() : deviceToken;
                    if (effectiveToken != null && !effectiveToken.isEmpty()) {
                        conn.setRequestProperty("Authorization", "Bearer " + effectiveToken);
                    }

                    JSONObject payload = new JSONObject();
                    String sipUser = IPDialSecureStore.getSipUsername(context);
                    String sipPass = IPDialSecureStore.getSipPassword(context);
                    if (!sipUser.isEmpty()) payload.put("username", sipUser);
                    if (!sipPass.isEmpty()) payload.put("password", sipPass);

                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
                    }

                    int code = conn.getResponseCode();
                    InputStream in = code >= 200 && code < 300
                            ? conn.getInputStream() : conn.getErrorStream();
                    String body = read(in);

                    if (code < 200 || code >= 300)
                        throw new Exception("HTTP " + code);

                    JSONObject o = new JSONObject(body);
                    String value = first(o, "balance", "credit", "amount", "points", "balance_text");
                    String currency = first(o, "currency", "unit", "currency_code", "symbol");

                    if (value == null) {
                        JSONObject data = o.optJSONObject("data");
                        if (data != null) {
                            value = first(data, "balance", "credit", "amount", "points", "balance_text");
                            currency = first(data, "currency", "unit", "currency_code", "symbol");
                            JSONObject client = data.optJSONObject("client");
                            if (client != null && value == null) {
                                value = first(client, "balance", "credit", "amount", "points", "balance_text");
                                currency = first(client, "currency", "unit", "currency_code", "symbol");
                            }
                        }
                    }

                    if (value == null) throw new Exception("API response has no balance field");

                    IPDialFeatureStore.setBalance(context, value, currency == null ? "" : currency);
                    if (listener != null) postBalance(listener, value, currency == null ? "" : currency);

                } catch (final Exception e) {
                    if (listener != null) postError(listener,
                            e.getMessage() == null ? "Balance request failed" : e.getMessage());
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }, "SIP-BALANCE").start();
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return "";
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder b = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) b.append(line);
        r.close();
        return b.toString();
    }

    private static String first(JSONObject o, String... keys) {
        if (o == null) return null;
        for (String key : keys) {
            if (o.has(key) && !o.isNull(key))
                return o.optString(key, null);
        }
        return null;
    }

    private static void postBalance(final Listener l, final String b, final String c) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            public void run() { l.onBalance(b, c); }
        });
    }

    private static void postError(final Listener l, final String e) {
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            public void run() { l.onError(e); }
        });
    }

    private IPDialBalanceManager() {}
}
