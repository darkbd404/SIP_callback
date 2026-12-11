package com.example;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

public class IPDialBackgroundService extends Service {

    private static final String TAG = "SALAM_SERVER";
    public static final String ACTION_START = "com.example.BG_START";
    public static final String ACTION_STOP = "com.example.BG_STOP";
    private static final String CHANNEL = "sip_background";
    private static final int NOTIFICATION_ID = 4101;

    private Handler handler;
    private Runnable balanceTask;
    // [ServerMode] Sync, WakeLock, WifiLock, NetworkCallback
    private Runnable panelSyncTask;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private ConnectivityManager.NetworkCallback networkCallback;
    private IPDialServerMode serverMode;

    @Override public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
        createChannel();
        tryStartForeground();
        // [ServerMode] Initialize SIP + Server Mode & network callback
        initServerModeIfNeeded();
        registerNetworkMonitor();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            releaseLocks();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        tryStartForeground();
        scheduleBalanceRefresh();
        // [ServerMode]
        initServerModeIfNeeded();
        schedulePanelSync();
        updateLocks();
        return START_STICKY;
    }

    // [ServerMode]
    private void initServerModeIfNeeded() {
        try {
            IPDialCore.start(this);
            SipEngine sip = IPDialCore.sip(this);
            serverMode = IPDialServerMode.getInstance(this);
            serverMode.setStatusObserver(new IPDialServerMode.StatusObserver() {
                @Override public void onServerStatusChanged(final String statusText) {
                    handler.post(new Runnable() {
                        @Override public void run() {
                            updateNotification(statusText);
                        }
                    });
                }
            });

            if (!sip.isRegistered()) {
                String u = IPDialSecureStore.getSipUsername(this);
                String p = IPDialSecureStore.getSipPassword(this);
                String h = IPDialSecureStore.getSipServer(this);
                int port = IPDialSecureStore.getSipPort(this);
                if (!u.isEmpty() && !p.isEmpty() && !h.isEmpty()) {
                    sip.login(u, p, h, port);
                }
            }
            updateNotification(serverMode.getStatusSummary());
        } catch (Exception e) {
            Log.e(TAG, "initServerModeIfNeeded error: " + e.getMessage());
        }
    }

    // [ServerMode] Acquire PARTIAL_WAKE_LOCK & WIFI_MODE_FULL_HIGH_PERF while Server Mode is on
    private void updateLocks() {
        boolean active = IPDialFeatureStore.isServerModeEnabled(this);
        if (active) {
            try {
                if (wakeLock == null) {
                    PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                    if (pm != null) {
                        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SalamCaller:ServerWakeLock");
                    }
                }
                if (wakeLock != null && !wakeLock.isHeld()) {
                    wakeLock.acquire();
                }
                if (wifiLock == null) {
                    WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                    if (wm != null) {
                        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SalamCaller:ServerWifiLock");
                    }
                }
                if (wifiLock != null && !wifiLock.isHeld()) {
                    wifiLock.acquire();
                }
            } catch (Exception e) {
                Log.w(TAG, "Lock acquire failed: " + e.getMessage());
            }
        } else {
            releaseLocks();
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Exception ignored) {}
    }

    // [ServerMode] Monitor Wi-Fi/network drop and restore -> re-register SIP & report offline/online
    private void registerNetworkMonitor() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null || networkCallback != null) return;
            NetworkRequest req = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    Log.d(TAG, "Network available -> triggering SIP re-register & panel sync");
                    IPDialCore.sip(IPDialBackgroundService.this).triggerReRegister();
                    if (IPDialFeatureStore.isServerModeEnabled(IPDialBackgroundService.this)) {
                        IPDialServerSync.syncConfigAndHeartbeat(IPDialBackgroundService.this, null);
                    }
                }

                @Override public void onLost(Network network) {
                    Log.w(TAG, "Network lost -> reporting offline");
                    if (IPDialFeatureStore.isServerModeEnabled(IPDialBackgroundService.this)) {
                        IPDialServerSync.postStatus(IPDialBackgroundService.this, false, "Network lost");
                        handler.post(new Runnable() {
                            @Override public void run() {
                                updateNotification("Offline • Network lost");
                            }
                        });
                    }
                }
            };
            cm.registerNetworkCallback(req, networkCallback);
        } catch (Exception e) {
            Log.w(TAG, "NetworkCallback registration failed: " + e.getMessage());
        }
    }

    // [ServerMode] 60-second heartbeat & config sync
    private void schedulePanelSync() {
        if (panelSyncTask != null) handler.removeCallbacks(panelSyncTask);
        panelSyncTask = new Runnable() {
            @Override public void run() {
                if (IPDialFeatureStore.isServerModeEnabled(IPDialBackgroundService.this)) {
                    IPDialServerSync.syncConfigAndHeartbeat(IPDialBackgroundService.this, new IPDialServerSync.SyncCallback() {
                        @Override public void onComplete(boolean ok, String message) {
                            SipEngine sip = IPDialCore.sip(IPDialBackgroundService.this);
                            IPDialServerSync.postStatus(
                                    IPDialBackgroundService.this,
                                    sip.isRegistered(),
                                    ok ? "" : message
                            );
                            if (serverMode != null) {
                                handler.post(new Runnable() {
                                    @Override public void run() {
                                        updateNotification(serverMode.getStatusSummary());
                                    }
                                });
                            }
                        }
                    });
                }
                handler.postDelayed(this, 60_000L);
            }
        };
        handler.post(panelSyncTask);
    }

    private void tryStartForeground() {
        String text = serverMode != null ? serverMode.getStatusSummary() : "SIP VoIP Service is active";
        try {
            Notification n = notification(text);
            if (Build.VERSION.SDK_INT >= 29) {
                int type = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL;
                if (Build.VERSION.SDK_INT >= 34) {
                    type |= android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
                }
                startForeground(NOTIFICATION_ID, n, type);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
        } catch (Exception e) {
            try {
                startForeground(NOTIFICATION_ID, notification(text));
            } catch (Exception ignored) {}
        }
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, notification(text));
            }
        } catch (Exception ignored) {}
    }

    private void scheduleBalanceRefresh() {
        if (balanceTask != null) handler.removeCallbacks(balanceTask);
        balanceTask = new Runnable() {
            @Override public void run() {
                if (IPDialFeatureStore.getBalanceApi(IPDialBackgroundService.this).length() > 0) {
                    IPDialBalanceManager.refresh(IPDialBackgroundService.this, null);
                }
                handler.postDelayed(this, 30000L);
            }
        };
        handler.post(balanceTask);
    }

    private Notification notification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT |
                (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));

        String title = IPDialFeatureStore.isServerModeEnabled(this)
                ? "Salam Caller • Server Mode"
                : "Salam Caller";

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.sym_action_call)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .setCategory(Notification.CATEGORY_SERVICE)
                    .build();
        } else {
            return new Notification.Builder(this)
                    .setSmallIcon(android.R.drawable.sym_action_call)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL, "SIP & Server Mode Service",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Keeps SIP registration and Server Mode active in the background.");
            ch.setShowBadge(false);
            NotificationManager nm =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
        }
    }

    @Override public void onDestroy() {
        if (handler != null) {
            if (balanceTask != null) handler.removeCallbacks(balanceTask);
            if (panelSyncTask != null) handler.removeCallbacks(panelSyncTask);
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm != null && networkCallback != null) {
                cm.unregisterNetworkCallback(networkCallback);
                networkCallback = null;
            }
        } catch (Exception ignored) {}
        releaseLocks();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    public static void start(Context c) {
        if (!IPDialFeatureStore.isBackgroundEnabled(c)) return;
        Intent i = new Intent(c, IPDialBackgroundService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {}
    }

    public static void stop(Context c) {
        try { c.stopService(new Intent(c, IPDialBackgroundService.class)); }
        catch (Exception ignored) {}
    }
}
