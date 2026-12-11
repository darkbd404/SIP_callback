package com.example;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// [ServerMode] HTTPS-only client for https://salam864.shop/callback/api.php (heartbeat, config sync, offline log queue)
public final class IPDialServerSync {

    private static final String TAG = "SALAM_SERVER";
    private static final String PREF_QUEUE = "server_log_queue";
    private static final String KEY_QUEUE = "pending_logs";
    private static final int TIMEOUT_MS = 10000;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    public interface SyncCallback {
        void onComplete(boolean ok, String message);
    }

    public static void syncConfigAndHeartbeat(final Context ctx, final SyncCallback cb) {
        EXECUTOR.execute(new Runnable() {
            @Override public void run() {
                String token = IPDialSecureStore.getDeviceToken(ctx);
                if (token.isEmpty()) {
                    IPDialFeatureStore.setLastSyncResult(ctx, false, "Device token not set");
                    if (cb != null) cb.onComplete(false, "Device token not set");
                    return;
                }
                try {
                    JSONObject body = new JSONObject();
                    body.put("action", "config");
                    ApiResponse resp = postApi(ctx, token, body);
                    if (resp.code == 403) {
                        IPDialFeatureStore.setServerBlockedByPanel(ctx, true);
                        IPDialFeatureStore.setLastSyncResult(ctx, false, resp.error.isEmpty() ? "Blocked/Pending (403)" : resp.error);
                        Log.w(TAG, "Panel rejected device with 403; disabling Server Mode serving");
                        if (cb != null) cb.onComplete(false, resp.error);
                        return;
                    }
                    if (!resp.ok || resp.json == null) {
                        IPDialFeatureStore.setLastSyncResult(ctx, false, resp.error);
                        if (cb != null) cb.onComplete(false, resp.error);
                        return;
                    }

                    JSONObject cfg = resp.json;
                    IPDialFeatureStore.setServerBlockedByPanel(ctx, cfg.optBoolean("blocked", false));
                    IPDialFeatureStore.setPanelEnabled(ctx, cfg.optBoolean("enabled", true));
                    IPDialFeatureStore.setServerPin(ctx, cfg.optString("pin", ""));
                    IPDialFeatureStore.setCallbackDelaySec(ctx, cfg.optInt("callback_delay", 2));
                    if (cfg.has("unknown_behavior")) {
                        IPDialFeatureStore.setUnknownCallerBehavior(ctx, cfg.optString("unknown_behavior", "ring"));
                    }

                    JSONObject limits = cfg.optJSONObject("limits");
                    if (limits != null) {
                        IPDialFeatureStore.setMaxSessionMinutes(ctx, limits.optInt("max_session_minutes", 60));
                        IPDialFeatureStore.setMaxSessionsPerDay(ctx, limits.optInt("max_sessions_per_day", 50));
                    }

                    ArrayList<String> fam = new ArrayList<String>();
                    JSONArray famArr = cfg.optJSONArray("family");
                    if (famArr != null) {
                        for (int i = 0; i < famArr.length() && i < 5; i++) {
                            String n = famArr.optString(i, "").trim();
                            if (!n.isEmpty()) fam.add(n);
                        }
                    }
                    IPDialFeatureStore.setFamilyNumbers(ctx, fam);

                    JSONObject speedObj = cfg.optJSONObject("speed");
                    IPDialFeatureStore.setSpeedDialsJson(ctx, speedObj);

                    IPDialFeatureStore.setLastSyncResult(ctx, true, "");
                    Log.d(TAG, "Panel config synced OK: family=" + fam.size() + " enabled=" + cfg.optBoolean("enabled", true));

                    // Flush any queued offline logs after successful heartbeat
                    flushLogsInternal(ctx, token);

                    if (cb != null) cb.onComplete(true, "Synced");
                } catch (Exception e) {
                    String err = e.getMessage() == null ? "Sync failed" : e.getMessage();
                    IPDialFeatureStore.setLastSyncResult(ctx, false, err);
                    Log.w(TAG, "Panel sync error: " + err);
                    if (cb != null) cb.onComplete(false, err);
                }
            }
        });
    }

    public static void postStatus(final Context ctx, final boolean registered, final String lastError) {
        EXECUTOR.execute(new Runnable() {
            @Override public void run() {
                String token = IPDialSecureStore.getDeviceToken(ctx);
                if (token.isEmpty()) return;
                try {
                    JSONObject body = new JSONObject();
                    body.put("action", "status");
                    body.put("registered", registered);
                    body.put("last_error", lastError == null ? "" : lastError);
                    ApiResponse resp = postApi(ctx, token, body);
                    Log.d(TAG, "Status reported (" + registered + "): ok=" + resp.ok);
                } catch (Exception e) {
                    Log.w(TAG, "Status post failed: " + e.getMessage());
                }
            }
        });
    }

    public static void enqueueLog(final Context ctx, final String caller, final String destination,
                                  final String startedAtIso, final int durationS, final String result) {
        try {
            JSONObject entry = new JSONObject();
            entry.put("caller", caller == null ? "" : caller);
            entry.put("destination", destination == null ? "" : destination);
            entry.put("started_at", startedAtIso == null ? "" : startedAtIso);
            entry.put("duration_s", Math.max(0, durationS));
            entry.put("result", result == null ? "ended" : result);

            synchronized (IPDialServerSync.class) {
                SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_QUEUE, Context.MODE_PRIVATE);
                JSONArray q = new JSONArray(sp.getString(KEY_QUEUE, "[]"));
                q.put(entry);
                sp.edit().putString(KEY_QUEUE, q.toString()).apply();
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to queue log", e);
        }

        EXECUTOR.execute(new Runnable() {
            @Override public void run() {
                String token = IPDialSecureStore.getDeviceToken(ctx);
                if (!token.isEmpty()) {
                    flushLogsInternal(ctx, token);
                }
            }
        });
    }

    private static void flushLogsInternal(Context ctx, String token) {
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_QUEUE, Context.MODE_PRIVATE);
        JSONArray queue;
        synchronized (IPDialServerSync.class) {
            try {
                queue = new JSONArray(sp.getString(KEY_QUEUE, "[]"));
            } catch (Exception e) {
                queue = new JSONArray();
            }
        }
        if (queue.length() == 0) return;

        JSONArray remaining = new JSONArray();
        boolean stopSending = false;
        for (int i = 0; i < queue.length(); i++) {
            JSONObject item = queue.optJSONObject(i);
            if (item == null) continue;
            if (stopSending) {
                remaining.put(item);
                continue;
            }
            try {
                JSONObject payload = new JSONObject(item.toString());
                payload.put("action", "log");
                ApiResponse resp = postApi(ctx, token, payload);
                if (!resp.ok) {
                    remaining.put(item);
                    if (resp.code == 0 || resp.code >= 500) {
                        stopSending = true;
                    }
                } else {
                    Log.d(TAG, "Uploaded call log: " + item.optString("result") + " dur=" + item.optInt("duration_s"));
                }
            } catch (Exception e) {
                remaining.put(item);
                stopSending = true;
            }
        }

        synchronized (IPDialServerSync.class) {
            sp.edit().putString(KEY_QUEUE, remaining.toString()).apply();
        }
    }

    private static class ApiResponse {
        boolean ok;
        int code;
        String error = "";
        JSONObject json;
    }

    private static ApiResponse postApi(Context ctx, String token, JSONObject body) throws Exception {
        String baseUrl = IPDialFeatureStore.getPanelBaseUrl(ctx);
        String endpoint = baseUrl + "api.php";
        if (!endpoint.toLowerCase().startsWith("https://")) {
            throw new SecurityException("Only HTTPS endpoints are permitted");
        }

        ApiResponse res = new ApiResponse();
        HttpURLConnection conn = null;
        try {
            URL url = new URL(endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Authorization", "Bearer " + token);

            byte[] out = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(out);
            }

            res.code = conn.getResponseCode();
            InputStream in = (res.code >= 200 && res.code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String raw = readStream(in);
            if (!raw.isEmpty()) {
                JSONObject obj = new JSONObject(raw);
                res.json = obj;
                res.ok = (res.code >= 200 && res.code < 300) && obj.optBoolean("ok", true);
                res.error = obj.optString("error", res.ok ? "" : ("HTTP " + res.code));
            } else {
                res.ok = res.code >= 200 && res.code < 300;
                res.error = res.ok ? "" : ("HTTP " + res.code);
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
        return res;
    }

    private static String readStream(InputStream in) throws Exception {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    private IPDialServerSync() {}
}
