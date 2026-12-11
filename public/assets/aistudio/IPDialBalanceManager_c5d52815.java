package com.my.salam.caller;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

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

        new Thread(new Runnable() {
            @Override public void run() {
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(endpoint);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(8000);
                    conn.setRequestMethod("GET");
                    conn.setRequestProperty("Accept", "application/json");
                    if (token != null && token.trim().length() > 0) {
                        conn.setRequestProperty("Authorization", "Bearer " + token.trim());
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
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder b = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) b.append(line);
        r.close();
        return b.toString();
    }

    private static String first(JSONObject o, String... keys) {
        if (o == null) return null;
        for (int i = 0; i < keys.length; i++) {
            if (o.has(keys[i]) && !o.isNull(keys[i]))
                return o.optString(keys[i], null);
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