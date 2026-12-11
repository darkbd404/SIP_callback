package com.example;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.*;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.*;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.text.*;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {

    private static int BG = Color.parseColor("#F8FAFC"), SURFACE = Color.WHITE, SURFACE_VAR = Color.parseColor("#F1F5F9");
    private static int TEXT = Color.parseColor("#0F172A"), MUTED = Color.parseColor("#64748B"), BORDER = Color.parseColor("#E2E8F0");
    private static final int PRIMARY = Color.parseColor("#2563EB"), CYAN = Color.parseColor("#0284C7"), GREEN = Color.parseColor("#10B981"), RED = Color.parseColor("#EF4444");

    private LinearLayout root, nav, contactSuggestions;
    private FrameLayout body;
    private final ArrayList<LinearLayout> navItems = new ArrayList<LinearLayout>();
    private int currentPage = 0;
    private EditText number;
    private SipEngine sip;
    private SharedPreferences prefs;
    private Handler handler = new Handler(Looper.getMainLooper()), balanceHandler = new Handler(Looper.getMainLooper());
    private long callStart = 0L, activeCallStartedAt = 0L;
    private Runnable timer, balanceRunnable;
    private TextView dialerBalanceValue, dialerStatusValue, accountState, callClock;
    private boolean holdActive = false, recordingNow = false, activeCallConnected = false, activeCallLogged = false;
    private String activeCallNumber = "", activeCallDirection = "Outgoing", liveBalance = "", currentRecPath = "";
    private AudioManager audioManager;
    private Ringtone ringtone;
    private MediaPlayer mediaPlayer;
    private MediaRecorder customRecorder;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private BroadcastReceiver incReceiver;

    private boolean isBangla() {
        return "bn".equalsIgnoreCase(getSharedPreferences("sip_features", MODE_PRIVATE).getString("lang", "en"))
                || "বাংলা".equals(IPDialFeatureStore.getLanguage(this));
    }

    private String tr(String en, String bn) {
        return isBangla() ? bn : en;
    }

    private void applySelectedTheme() {
        String t = IPDialFeatureStore.getTheme(this);
        if (t.toLowerCase(Locale.US).contains("dark") || t.toLowerCase(Locale.US).contains("obsidian") || t.toLowerCase(Locale.US).contains("cyberpunk") || t.toLowerCase(Locale.US).contains("luxury")) {
            BG = Color.parseColor("#090D16");
            SURFACE = Color.parseColor("#131B2E");
            SURFACE_VAR = Color.parseColor("#1E293B");
            TEXT = Color.parseColor("#F8FAFC");
            MUTED = Color.parseColor("#94A3B8");
            BORDER = Color.parseColor("#334155");
        } else if (t.toLowerCase(Locale.US).contains("quartz")) {
            BG = Color.parseColor("#F1F5F9");
            SURFACE = Color.WHITE;
            SURFACE_VAR = Color.parseColor("#E2E8F0");
            TEXT = Color.parseColor("#1E293B");
            MUTED = Color.parseColor("#64748B");
            BORDER = Color.parseColor("#CBD5E1");
        } else {
            BG = Color.parseColor("#F8FAFC");
            SURFACE = Color.WHITE;
            SURFACE_VAR = Color.parseColor("#F1F5F9");
            TEXT = Color.parseColor("#0F172A");
            MUTED = Color.parseColor("#64748B");
            BORDER = Color.parseColor("#E2E8F0");
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("sip_config", MODE_PRIVATE);
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);

        // [ServerMode] Migrate any legacy plaintext SIP credentials to Android Keystore
        IPDialSecureStore.migrateLegacyCredentialsIfNeeded(this);
        applySelectedTheme();

        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) { wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SIP:WLock"); wakeLock.acquire(600000L); }
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) { wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SIP:WifiLock"); wifiLock.acquire(); }
        } catch (Exception ignored) {}

        IPDialPermissions.request(this);
        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 9401);
        }
        IPDialCore.start(this);
        sip = IPDialCore.sip(this);
        registerIncomingCallReceiver();

        sip.setListener(new SipEngine.SipListener() {
            @Override public void onState(final String v) { runOnUiThread(new Runnable() { public void run() { updateAccountState(v); handleRealtimeCallState(v); } }); }
            @Override public void onRegistration(int c, String m) { runOnUiThread(new Runnable() { public void run() { if (sip != null && sip.isRegistered()) { updateAccountState("REGISTERED"); refreshRealBalance(); startBalanceAutoRefresh(); } } }); }
            @Override public void onCallState(final String s) {
                runOnUiThread(new Runnable() {
                    public void run() {
                        handleRealtimeCallState(s);
                        if (s != null && (s.equalsIgnoreCase("Call ended") || s.equalsIgnoreCase("Connected"))) {
                            cancelIncomingCallNotification();
                        }
                    }
                });
            }
            @Override public void onBalance(final String value) {
                if (value != null && value.length() > 0) {
                    liveBalance = value;
                }
            }
            @Override public void onIncomingCall(final String n) {
                final String num = (n == null || n.trim().length() == 0) ? "Unknown" : n;
                activeCallNumber = num; activeCallDirection = "Incoming"; activeCallConnected = false; activeCallLogged = false; activeCallStartedAt = 0L; callStart = 0L;
                runOnUiThread(new Runnable() {
                    public void run() {
                        showIncomingCall(num);
                        showIncomingCallNotification(num);
                    }
                });
            }
        });

        buildApp();
        IPDialBackgroundService.start(this);
        showDialer();
        autoLoginSavedAccount();
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void handleIncomingIntent(Intent i) {
        if (i == null) return;

        String action = i.getStringExtra("incoming_action");
        String c = i.getStringExtra("caller");
        if (c == null) c = i.getStringExtra("number");

        if (action != null && action.length() > 0) {
            final String num = (c == null || c.length() == 0) ? activeCallNumber : c;
            if ("ANSWER".equals(action)) {
                cancelIncomingCallNotification();
                stopIncomingRingtone();
                startHDCallAudio();
                try { sip.answer(); } catch (Exception ignored) {}
                activeCallNumber = num == null || num.length() == 0 ? "Unknown" : num;
                activeCallDirection = "Incoming";
                activeCallConnected = false;
                activeCallStartedAt = 0L;
                callStart = 0L;
                showCall(activeCallNumber);
            } else if ("REJECT".equals(action)) {
                cancelIncomingCallNotification();
                stopIncomingRingtone();
                try { sip.reject(); } catch (Exception ignored) {}
                resetCallAudio();
                showDialer();
            }
            return;
        }

        if (c != null && c.length() > 0) {
            activeCallNumber = c; activeCallDirection = "Incoming"; activeCallConnected = false; activeCallLogged = false; activeCallStartedAt = 0L; callStart = 0L;
            showIncomingCall(c);
            showIncomingCallNotification(c);
        }
    }

    private static final int INCOMING_NOTIFICATION_ID = 9064;
    private static final String INCOMING_CHANNEL_ID = "sip_incoming_calls";

    private void showIncomingCallNotification(final String caller) {
        try {
            if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                return;
            }

            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;

            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        INCOMING_CHANNEL_ID,
                        "Incoming SIP Calls",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("Incoming SIP call alerts");
                ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                nm.createNotificationChannel(ch);
            }

            Intent open = new Intent(this, MainActivity.class);
            open.putExtra("caller", caller);
            open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent content = PendingIntent.getActivity(this, 9100, open, pendingIntentFlags());

            Intent answer = new Intent(this, MainActivity.class);
            answer.putExtra("caller", caller);
            answer.putExtra("incoming_action", "ANSWER");
            answer.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent answerPi = PendingIntent.getActivity(this, 9101, answer, pendingIntentFlags());

            Intent reject = new Intent(this, MainActivity.class);
            reject.putExtra("caller", caller);
            reject.putExtra("incoming_action", "REJECT");
            reject.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent rejectPi = PendingIntent.getActivity(this, 9102, reject, pendingIntentFlags());

            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(this, INCOMING_CHANNEL_ID)
                    : new Notification.Builder(this);

            b.setSmallIcon(android.R.drawable.ic_menu_call)
                    .setContentTitle("Incoming SIP Call")
                    .setContentText(caller == null ? "Unknown" : caller)
                    .setCategory(Notification.CATEGORY_CALL)
                    .setPriority(Notification.PRIORITY_MAX)
                    .setOngoing(true)
                    .setAutoCancel(false)
                    .setContentIntent(content)
                    .setFullScreenIntent(content, true)
                    .addAction(android.R.drawable.sym_action_call, "Answer", answerPi)
                    .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Reject", rejectPi);

            nm.notify(INCOMING_NOTIFICATION_ID, b.build());
        } catch (Exception ignored) {}
    }

    private int pendingIntentFlags() {
        int f = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) f |= PendingIntent.FLAG_IMMUTABLE;
        return f;
    }

    private void cancelIncomingCallNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(INCOMING_NOTIFICATION_ID);
        } catch (Exception ignored) {}
    }

    private void registerIncomingCallReceiver() {
        try {
            IntentFilter f = new IntentFilter();
            f.addAction("android.net.sip.action.SIP_INCOMING_CALL");
            f.addAction("com.example.INCOMING_CALL");
            incReceiver = new BroadcastReceiver() {
                @Override public void onReceive(Context ctx, Intent it) { MainActivity.this.handleIncomingIntent(it); }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(incReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(incReceiver, f);
            }
        } catch (Exception ignored) {}
    }

    private void showPersistentServiceNotification(boolean isOnline) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            String chId = "sip_service_channel";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(chId, "SIP Service", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            Intent it = new Intent(this, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(this, 0, it,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);

            Notification.Builder nb = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    ? new Notification.Builder(this, chId)
                    : new Notification.Builder(this);

            nb.setContentTitle("Salam Caller");
            nb.setContentText(isOnline ? tr("SIP Online • Ready", "অনলাইন • প্রস্তুত") : tr("SIP Connecting...", "সংযুক্ত হচ্ছে..."));
            nb.setSmallIcon(android.R.drawable.sym_action_call);
            nb.setOngoing(true);
            nb.setContentIntent(pi);
            nm.notify(1001, nb.build());
        } catch (Exception ignored) {}
    }

    private class ModernIconView extends View {
        private final int kind;
        private int iconColor = Color.WHITE;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ModernIconView(int k) { super(MainActivity.this); kind = k; paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND); setLayerType(View.LAYER_TYPE_SOFTWARE, null); }
        void setIconColor(int c) { iconColor = c; invalidate(); }
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float w=getWidth(), h=getHeight(), cx=w/2f, cy=h/2f, u=Math.min(w,h)/60f;
            paint.setColor(iconColor); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth((kind==0 ? 2.7f : 3.0f)*u); paint.setStrokeCap(Paint.Cap.ROUND);
            if(kind==0){
                float q=u*0.70f;
                android.graphics.Path p=new android.graphics.Path();
                p.moveTo(cx-15*q,cy-11*q); p.lineTo(cx-9*q,cy-16*q); p.quadTo(cx-6*q,cy-18*q,cx-3*q,cy-15*q); p.lineTo(cx+2*q,cy-9*q); p.quadTo(cx+4*q,cy-6*q,cx+1*q,cy-4*q); p.lineTo(cx-2*q,cy-2*q); p.quadTo(cx+4*q,cy+8*q,cx+14*q,cy+12*q); p.lineTo(cx+16*q,cy+8*q); p.quadTo(cx+18*q,cy+5*q,cx+21*q,cy+8*q); p.lineTo(cx+27*q,cy+14*q); p.quadTo(cx+30*q,cy+17*q,cx+27*q,cy+20*q); p.lineTo(cx+23*q,cy+24*q); p.quadTo(cx+20*q,cy+27*q,cx+14*q,cy+24*q); p.quadTo(cx-5*q,cy+16*q,cx-15*q,cy-2*q); p.quadTo(cx-18*q,cy-8*q,cx-15*q,cy-11*q); c.drawPath(p,paint);
            } else if(kind==1){
                c.drawRoundRect(cx-7*u,cy-20*u,cx+7*u,cy+9*u,8*u,8*u,paint); c.drawArc(cx-15*u,cy-2*u,cx+15*u,cy+18*u,0,180,false,paint); c.drawLine(cx,cy+18*u,cx,cy+25*u,paint); c.drawLine(cx-8*u,cy+25*u,cx+8*u,cy+25*u,paint);
            } else if(kind==2){
                android.graphics.Path p=new android.graphics.Path(); p.moveTo(cx-20*u,cy-6*u); p.lineTo(cx-11*u,cy-6*u); p.lineTo(cx-1*u,cy-15*u); p.lineTo(cx-1*u,cy+15*u); p.lineTo(cx-11*u,cy+6*u); p.lineTo(cx-20*u,cy+6*u); p.close(); c.drawPath(p,paint); c.drawArc(cx-4*u,cy-13*u,cx+18*u,cy+13*u,-55,110,false,paint); c.drawArc(cx-4*u,cy-20*u,cx+29*u,cy+20*u,-48,96,false,paint);
            } else if(kind==3){ c.drawLine(cx-9*u,cy-15*u,cx-9*u,cy+15*u,paint); c.drawLine(cx+9*u,cy-15*u,cx+9*u,cy+15*u,paint); }
            else if(kind==4){ for(int r=-1;r<=1;r++) for(int col=-1;col<=1;col++) c.drawCircle(cx+col*10*u,cy+r*10*u,2.2f*u,paint); }
            else if(kind==5){ c.drawCircle(cx,cy,13*u,paint); c.drawCircle(cx,cy,4*u,paint); }
            else if(kind==6){ c.drawLine(cx-17*u,cy-12*u,cx+5*u,cy-12*u,paint); c.drawLine(cx-17*u,cy, cx+13*u,cy,paint); c.drawLine(cx-17*u,cy+12*u,cx+20*u,cy+12*u,paint); }
            else if(kind==7){ c.drawLine(cx-13*u,cy-13*u,cx+13*u,cy+13*u,paint); c.drawLine(cx+13*u,cy-13*u,cx-13*u,cy+13*u,paint); }
            else if(kind==8){ c.drawLine(cx-16*u,cy-5*u,cx+2*u,cy-5*u,paint); c.drawLine(cx+2*u,cy-5*u,cx+2*u,cy-12*u,paint); c.drawLine(cx+2*u,cy-12*u,cx+17*u,cy,paint); c.drawLine(cx+17*u,cy,cx+2*u,cy+12*u,paint); c.drawLine(cx+2*u,cy+12*u,cx+2*u,cy+5*u,paint); c.drawLine(cx+2*u,cy+5*u,cx-16*u,cy+5*u,paint); }
            else if(kind==9){
                android.graphics.Path p=new android.graphics.Path(); p.moveTo(cx-13*u,cy-18*u); p.lineTo(cx-7*u,cy-21*u); p.quadTo(cx-3*u,cy-22*u,cx-1*u,cy-18*u); p.lineTo(cx+4*u,cy-9*u); p.quadTo(cx+6*u,cy-6*u,cx+3*u,cy-4*u); p.lineTo(cx-2*u,cy-1*u); p.quadTo(cx+4*u,cy+9*u,cx+14*u,cy+14*u); p.lineTo(cx+18*u,cy+9*u); p.quadTo(cx+20*u,cy+6*u,cx+24*u,cy+9*u); p.lineTo(cx+29*u,cy+15*u); p.quadTo(cx+31*u,cy+18*u,cx+28*u,cy+21*u); p.lineTo(cx+23*u,cy+25*u); p.quadTo(cx+19*u,cy+28*u,cx+13*u,cy+25*u); p.quadTo(cx-7*u,cy+16*u,cx-17*u,cy-2*u); p.quadTo(cx-20*u,cy-10*u,cx-13*u,cy-18*u); c.drawPath(p,paint);
            } else if(kind==10){
                c.drawCircle(cx,cy,19*u,paint); c.drawLine(cx,cy,cx,cy-11*u,paint); c.drawLine(cx,cy,cx+8*u,cy+6*u,paint); c.drawLine(cx-20*u,cy-2*u,cx-26*u,cy-2*u,paint); c.drawLine(cx-26*u,cy-2*u,cx-22*u,cy-7*u,paint);
            } else if(kind==11){
                c.drawCircle(cx,cy-9*u,7*u,paint); c.drawArc(cx-17*u,cy+2*u,cx+17*u,cy+24*u,195,150,false,paint); c.drawRoundRect(cx-21*u,cy-23*u,cx+21*u,cy+28*u,7*u,7*u,paint);
            } else if(kind==12){
                c.drawCircle(cx,cy,8*u,paint); c.drawCircle(cx,cy,3*u,paint); for(int a=0;a<8;a++){double q=a*Math.PI/4; float x1=cx+(13*u)*(float)Math.cos(q), y1=cy+(13*u)*(float)Math.sin(q); float x2=cx+(22*u)*(float)Math.cos(q), y2=cy+(22*u)*(float)Math.sin(q); c.drawLine(x1,y1,x2,y2,paint);}
            } else if(kind==13){
                c.drawRoundRect(cx-23*u,cy-16*u,cx+23*u,cy+17*u,5*u,5*u,paint); c.drawLine(cx-23*u,cy-7*u,cx+23*u,cy-7*u,paint); c.drawCircle(cx+10*u,cy+3*u,2*u,paint);
            } else if(kind==14){
                android.graphics.Path p=new android.graphics.Path(); p.moveTo(cx-22*u,cy); p.lineTo(cx-9*u,cy-15*u); p.lineTo(cx+21*u,cy-15*u); p.lineTo(cx+21*u,cy+15*u); p.lineTo(cx-9*u,cy+15*u); p.close(); c.drawPath(p,paint); c.drawLine(cx-1*u,cy-7*u,cx+12*u,cy+7*u,paint); c.drawLine(cx+12*u,cy-7*u,cx-1*u,cy+7*u,paint);
            }
        }
    }

    private int dp(int n) { return (int)(n * getResources().getDisplayMetrics().density + 0.5f); }
    private GradientDrawable shape(int c, int r) { GradientDrawable g = new GradientDrawable(); g.setColor(c); g.setCornerRadius(dp(r)); return g; }
    private GradientDrawable shapeWithBorder(int c, int s, int sw, int r) { GradientDrawable g = shape(c, r); g.setStroke(dp(sw), s); return g; }
    private RippleDrawable rippleDrawable(int n, int p, int r) { return new RippleDrawable(ColorStateList.valueOf(p), shape(n, r), shape(p, r)); }

    private TextView text(String v, float sz, int c) {
        TextView t = new TextView(this); t.setText(v); t.setTextSize(sz); t.setTextColor(c); return t;
    }
    private Button action(String l, int c) {
        Button b = new Button(this); b.setText(l); b.setTextSize(14); b.setTextColor(Color.WHITE); b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setAllCaps(false); b.setGravity(Gravity.CENTER); b.setBackground(rippleDrawable(c, Color.parseColor("#33FFFFFF"), 16));
        b.setPadding(dp(12), dp(10), dp(12), dp(10)); b.setMinimumHeight(dp(48)); return b;
    }
    private EditText input(String h) {
        EditText e = new EditText(this); e.setHint(h); e.setHintTextColor(MUTED); e.setTextColor(TEXT); e.setTextSize(15);
        e.setSingleLine(true); e.setPadding(dp(16), dp(12), dp(16), dp(12)); e.setBackground(shapeWithBorder(SURFACE, BORDER, 1, 14)); e.setMinimumHeight(dp(48)); return e;
    }
    private LinearLayout.LayoutParams margin(int t, int b) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.setMargins(0, dp(t), 0, dp(b)); return p; }
    private LinearLayout screen() { LinearLayout s = new LinearLayout(this); s.setOrientation(LinearLayout.VERTICAL); s.setPadding(dp(16), dp(10), dp(16), dp(16)); return s; }
    private TextView section(String v) { TextView t = text(v.toUpperCase(Locale.US), 11, MUTED); t.setTypeface(Typeface.DEFAULT, Typeface.BOLD); t.setPadding(dp(4), dp(16), 0, dp(8)); return t; }

    private void startHDCallAudio() {
        try {
            if (audioManager == null) audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            audioManager.setMicrophoneMute(false); audioManager.setSpeakerphoneOn(false);
            audioManager.setStreamVolume(AudioManager.STREAM_VOICE_CALL, (int)(audioManager.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) * 0.90), 0);
        } catch (Exception ignored) {}
    }
    private void resetCallAudio() {
        try { if (audioManager != null) { audioManager.setMode(AudioManager.MODE_NORMAL); audioManager.setMicrophoneMute(false); audioManager.setSpeakerphoneOn(false); } } catch (Exception ignored) {}
    }
    private void playIncomingRingtone() {
        try { if (ringtone == null) ringtone = RingtoneManager.getRingtone(getApplicationContext(), RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)); if (ringtone != null) ringtone.play(); } catch (Exception ignored) {}
    }
    private void stopIncomingRingtone() {
        try { if (ringtone != null && ringtone.isPlaying()) ringtone.stop(); } catch (Exception ignored) {}
    }

    private void startCallRecording(String num) {
        try {
            File d = new File(getExternalFilesDir(null), "SIP_Recordings"); if (!d.exists()) d.mkdirs();
            File out = new File(d, "REC_" + (num.isEmpty() ? "Unknown" : num) + "_" + System.currentTimeMillis() + ".m4a");
            currentRecPath = out.getAbsolutePath();
            customRecorder = new MediaRecorder();
            customRecorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            customRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            customRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            customRecorder.setOutputFile(currentRecPath);
            customRecorder.prepare(); customRecorder.start(); recordingNow = true;
        } catch (Exception e) { try { IPDialCallRecorder.startMicrophoneFallback(this, num); recordingNow = true; } catch (Exception ignored) {} }
    }
    private void stopCallRecording(String num) {
        try { if (customRecorder != null) { customRecorder.stop(); customRecorder.release(); customRecorder = null; } } catch (Exception ignored) {}
        try { IPDialCallRecorder.stop(); } catch (Exception ignored) {}
        recordingNow = false;
        if (currentRecPath != null && currentRecPath.length() > 0) {
            File f = new File(currentRecPath);
            if (f.exists() && f.length() > 0) saveRecordedCallMetadata(num, currentRecPath);
        }
    }

    private void buildApp() {
        getWindow().setStatusBarColor(BG);
        if (Build.VERSION.SDK_INT >= 23) {
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            if (BG == Color.parseColor("#090D16")) {
                getWindow().getDecorView().setSystemUiVisibility(flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
            } else {
                getWindow().getDecorView().setSystemUiVisibility(flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
            }
        }

        navItems.clear();
        root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(BG);
        // [ServerMode] Respect safe drawing / system bars insets
        if (Build.VERSION.SDK_INT >= 20) {
            root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    v.setPadding(
                        insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom()
                    );
                    return insets.consumeSystemWindowInsets();
                }
            });
        }
        accountState = text("", 1, Color.TRANSPARENT); accountState.setVisibility(View.GONE); root.addView(accountState);
        body = new FrameLayout(this); root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        nav = new LinearLayout(this); nav.setGravity(Gravity.CENTER); nav.setPadding(dp(12), dp(6), dp(12), dp(8)); nav.setBackgroundColor(SURFACE); nav.setElevation(dp(16));
        navItem(9, tr("Dialer", "ডায়ালার"), 0);
        navItem(10, tr("History", "হিস্টোরি"), 1);
        navItem(11, tr("Contacts", "কন্টাক্টস"), 2);
        navItem(12, tr("Settings", "সেটিংস"), 3);
        root.addView(nav, new LinearLayout.LayoutParams(-1, dp(68)));
        setContentView(root);
    }

    private void navItem(int iconKind, String label, final int page) {
        final LinearLayout item = new LinearLayout(this); item.setOrientation(LinearLayout.VERTICAL); item.setGravity(Gravity.CENTER); item.setPadding(dp(2), dp(1), dp(2), dp(1));
        LinearLayout pill = new LinearLayout(this); pill.setGravity(Gravity.CENTER); pill.setPadding(dp(14), dp(2), dp(14), dp(2));
        ModernIconView i = new ModernIconView(iconKind); i.setIconColor(MUTED); pill.addView(i, new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView l = text(label, 11, MUTED); l.setGravity(Gravity.CENTER); l.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        item.addView(pill, new LinearLayout.LayoutParams(-2, dp(31))); item.addView(l, new LinearLayout.LayoutParams(-1, dp(20)));
        item.setTag(new Object[]{pill, i, l}); navItems.add(item);
        item.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (page == 0) showDialer(); else if (page == 1) showHistory(); else if (page == 2) showContacts(); else showSettings();
            }
        });
        nav.addView(item, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void selectNav(int page) {
        currentPage = page;
        for (int i = 0; i < navItems.size(); i++) {
            Object[] views = (Object[]) navItems.get(i).getTag();
            boolean sel = (i == page);
            ((LinearLayout) views[0]).setBackground(shape(sel ? Color.parseColor("#E0E7FF") : Color.TRANSPARENT, 14));
            ((ModernIconView) views[1]).setIconColor(sel ? PRIMARY : MUTED);
            ((TextView) views[2]).setTextColor(sel ? PRIMARY : MUTED);
        }
    }

    private void updateAccountState(String value) {
        boolean reg = (sip != null && sip.isRegistered());
        if (dialerStatusValue != null) {
            dialerStatusValue.setText(reg ? tr("\u25CF Active", "\u25CF সক্রিয়") : tr("\u25CF Offline", "\u25CF অফলাইন"));
            dialerStatusValue.setTextColor(reg ? GREEN : MUTED);
        }
        if (accountState != null) accountState.setText(reg ? "ONLINE" : "OFFLINE");
    }

    private void autoLoginSavedAccount() {
        // [ServerMode] Read SIP credentials from Keystore-backed IPDialSecureStore
        final String u = IPDialSecureStore.getSipUsername(this);
        final String p = IPDialSecureStore.getSipPassword(this);
        final String h = IPDialSecureStore.getSipServer(this);
        final int port = IPDialSecureStore.getSipPort(this);
        if (u.length() == 0 || p.length() == 0 || h.length() == 0) return;
        new Thread(new Runnable() {
            @Override public void run() { try { sip.login(u, p, h, port); } catch (Exception ignored) {} }
        }).start();
    }

    private void showDialer() {
        selectNav(0); body.removeAllViews();

        LinearLayout s = new LinearLayout(this);
        s.setOrientation(LinearLayout.VERTICAL);
        s.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        s.setPadding(dp(16), dp(12), dp(16), dp(8));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(16), dp(10), dp(16), dp(10));
        topBar.setBackground(shapeWithBorder(SURFACE, BORDER, 1, 18));
        topBar.setElevation(dp(2));

        LinearLayout leftAcct = new LinearLayout(this);
        leftAcct.setOrientation(LinearLayout.VERTICAL);
        String savedUser = IPDialSecureStore.getSipUsername(this);
        String savedServer = IPDialSecureStore.getSipServer(this);
        TextView userDomain = text((savedUser.isEmpty() ? tr("No User", "ইউজার নেই") : savedUser) + " \u2022 " + (savedServer.isEmpty() ? "sip.amarip.net" : savedServer), 13, TEXT);
        userDomain.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        leftAcct.addView(userDomain);
        dialerStatusValue = text((sip != null && sip.isRegistered()) ? tr("\u25CF Active", "\u25CF সক্রিয়") : tr("\u25CF Offline", "\u25CF অফলাইন"), 11,
                (sip != null && sip.isRegistered()) ? GREEN : MUTED);
        dialerStatusValue.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        leftAcct.addView(dialerStatusValue);
        if (IPDialFeatureStore.isServerModeEnabled(this)) {
            TextView smBadge = text(tr("Server Mode ON", "সার্ভার মোড চালু"), 10, PRIMARY);
            smBadge.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            leftAcct.addView(smBadge);
        }
        topBar.addView(leftAcct, new LinearLayout.LayoutParams(0, -2, 1));

        LinearLayout rightBal = new LinearLayout(this);
        rightBal.setOrientation(LinearLayout.VERTICAL);
        rightBal.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        final TextView bv = text(liveBalance.length() == 0 ? "-- BDT" : liveBalance, 15, PRIMARY);
        dialerBalanceValue = bv;
        bv.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        rightBal.addView(bv);
        TextView sync = text(tr("Tap to sync", "সিঙ্ক করতে ট্যাপ"), 10, MUTED);
        rightBal.addView(sync);
        rightBal.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { bv.setText("Syncing..."); refreshRealBalance(); }
        });
        topBar.addView(rightBal);
        s.addView(topBar, new LinearLayout.LayoutParams(-1, dp(68)));

        LinearLayout nc = new LinearLayout(this);
        nc.setOrientation(LinearLayout.VERTICAL);
        nc.setGravity(Gravity.CENTER);
        nc.setPadding(dp(4), dp(10), dp(4), 0);
        TextView enter = text(tr("Enter number", "নম্বর লিখুন"), 24, MUTED);
        enter.setGravity(Gravity.CENTER);
        enter.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        nc.addView(enter, new LinearLayout.LayoutParams(-1, dp(38)));
        number = new EditText(this);
        number.setHint("");
        number.setHintTextColor(MUTED);
        number.setTextColor(TEXT);
        number.setGravity(Gravity.CENTER);
        number.setTextSize(26);
        number.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        number.setSingleLine(true);
        number.setInputType(InputType.TYPE_CLASS_PHONE);
        number.setBackground(null);
        nc.addView(number, new LinearLayout.LayoutParams(-1, dp(48)));
        contactSuggestions = new LinearLayout(this);
        contactSuggestions.setOrientation(LinearLayout.VERTICAL);
        contactSuggestions.setBackground(shapeWithBorder(SURFACE, BORDER, 1, 16));
        contactSuggestions.setVisibility(View.GONE);
        nc.addView(contactSuggestions, margin(0, 2));
        s.addView(nc, new LinearLayout.LayoutParams(-1, -2));

        number.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence x, int a, int b, int c) {}
            public void onTextChanged(CharSequence x, int a, int b, int c) { updateDialSuggestions(x == null ? "" : x.toString().trim()); }
            public void afterTextChanged(Editable e) {}
        });

        s.addView(new Space(this), new LinearLayout.LayoutParams(1, 0, 1));

        String[][] keys = {{"1","2","3"},{"4","5","6"},{"7","8","9"},{"*","0","#"}};
        String[][] subKeys = {{"","ABC","DEF"},{"GHI","JKL","MNO"},{"PQRS","TUV","WXYZ"},{",","+",";"}};
        LinearLayout dpGrid = new LinearLayout(this);
        dpGrid.setOrientation(LinearLayout.VERTICAL);
        dpGrid.setGravity(Gravity.CENTER);

        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER);
            for (int c = 0; c < 3; c++) {
                final String kStr = keys[r][c], sub = subKeys[r][c];
                LinearLayout kl = new LinearLayout(this);
                kl.setOrientation(LinearLayout.VERTICAL);
                kl.setGravity(Gravity.CENTER);
                kl.setBackground(rippleDrawable(SURFACE, Color.parseColor("#CBD5E1"), 38));
                kl.setElevation(dp(2));
                TextView kt = text(kStr, 25, TEXT); kt.setGravity(Gravity.CENTER); kt.setTypeface(Typeface.DEFAULT, Typeface.BOLD); kl.addView(kt);
                if (sub.length() > 0) { TextView st = text(sub, 9, MUTED); st.setGravity(Gravity.CENTER); st.setTypeface(Typeface.DEFAULT, Typeface.BOLD); kl.addView(st); }
                kl.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { number.append(kStr); } });
                LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(dp(70), dp(70));
                kp.setMargins(dp(13), dp(5), dp(13), dp(5)); row.addView(kl, kp);
            }
            dpGrid.addView(row, new LinearLayout.LayoutParams(-1, dp(80)));
        }
        s.addView(dpGrid, new LinearLayout.LayoutParams(-1, dp(320)));

        LinearLayout callRow = new LinearLayout(this);
        callRow.setGravity(Gravity.CENTER);
        callRow.setPadding(0, dp(8), 0, dp(4));
        ModernIconView call = new ModernIconView(0); call.setIconColor(Color.WHITE); call.setBackground(rippleDrawable(GREEN, Color.parseColor("#059669"), 38)); call.setElevation(dp(5));
        call.setContentDescription("Call");
        call.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { makeCall(); } });
        callRow.addView(call, new LinearLayout.LayoutParams(dp(62), dp(62)));
        ModernIconView erase = new ModernIconView(14); erase.setIconColor(TEXT); erase.setBackground(rippleDrawable(SURFACE_VAR, Color.parseColor("#CBD5E1"), 38));
        erase.setContentDescription("Backspace");
        erase.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { String n=number.getText().toString(); if(n.length()>0) number.setText(n.substring(0,n.length()-1)); } });
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(dp(58), dp(58)); ep.setMargins(dp(34), dp(2), 0, 0); callRow.addView(erase, ep);
        s.addView(callRow, new LinearLayout.LayoutParams(-1, dp(84)));

        body.addView(s);
    }

    private void updateDialSuggestions(String query) {
        if (contactSuggestions == null) return;
        contactSuggestions.removeAllViews();
        if (query == null || query.length() < 2) { contactSuggestions.setVisibility(View.GONE); return; }
        Cursor c = null; int shown = 0; String q = query.toLowerCase(Locale.US);
        try {
            c = getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER}, null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");
            if (c != null) {
                while (c.moveToNext() && shown < 4) {
                    final String n = c.getString(0) == null ? "" : c.getString(0), p = c.getString(1) == null ? "" : c.getString(1);
                    if (!n.toLowerCase(Locale.US).contains(q) && !p.toLowerCase(Locale.US).contains(q)) continue;
                    LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(14), dp(10), dp(14), dp(10));
                    TextView info = text(n + " (" + p + ")", 13, TEXT); info.setTypeface(Typeface.DEFAULT, Typeface.BOLD); r.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
                    TextView u = text("USE", 11, PRIMARY); u.setTypeface(Typeface.DEFAULT, Typeface.BOLD); r.addView(u);
                    r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { number.setText(p); number.setSelection(p.length()); contactSuggestions.setVisibility(View.GONE); } });
                    contactSuggestions.addView(r); shown++;
                }
            }
        } catch (Exception ignored) {} finally { if (c != null) c.close(); }
        contactSuggestions.setVisibility(shown > 0 ? View.VISIBLE : View.GONE);
    }

    private void makeCall() {
        String n = (number == null) ? "" : number.getText().toString().trim();
        if (n.length() == 0) { Toast.makeText(this, tr("Enter a SIP number", "একটি নম্বর দিন"), Toast.LENGTH_SHORT).show(); return; }
        if (sip == null || !sip.isRegistered()) { Toast.makeText(this, tr("SIP account not registered", "SIP রেজিস্টার করা নেই"), Toast.LENGTH_SHORT).show(); showSettings(); return; }
        try {
            activeCallNumber = n; activeCallDirection = "Outgoing"; activeCallConnected = false; activeCallLogged = false; activeCallStartedAt = 0L; callStart = 0L;
            startHDCallAudio();
            sip.call(n);
            if (IPDialFeatureStore.isAutoRecord(this)) startCallRecording(activeCallNumber);
            callStart = 0L;
            showCall(n);
        } catch (Exception e) { resetCallAudio(); Toast.makeText(this, "Call failed: " + e.getMessage(), Toast.LENGTH_LONG).show(); }
    }

    private void showIncomingCall(final String callerNumber) {
        body.removeAllViews(); playIncomingRingtone();
        LinearLayout s = new LinearLayout(this); s.setOrientation(LinearLayout.VERTICAL); s.setGravity(Gravity.CENTER); s.setBackgroundColor(Color.parseColor("#0B1220"));
        LinearLayout content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL); content.setGravity(Gravity.CENTER_HORIZONTAL); content.setPadding(dp(24),dp(20),dp(24),dp(20));
        TextView top=text("INCOMING SIP CALL",13,GREEN); top.setGravity(Gravity.CENTER); top.setTypeface(Typeface.DEFAULT,Typeface.BOLD); content.addView(top,new LinearLayout.LayoutParams(-1,dp(28)));
        TextView av=text(callerNumber.length()>0?callerNumber.substring(0,1).toUpperCase(Locale.US):"S",34,Color.WHITE); av.setGravity(Gravity.CENTER); av.setTypeface(Typeface.DEFAULT,Typeface.BOLD); av.setBackground(shape(PRIMARY,50)); LinearLayout.LayoutParams ap=new LinearLayout.LayoutParams(dp(92),dp(92)); ap.setMargins(0,dp(18),0,dp(16)); content.addView(av,ap);
        TextView who=text(callerNumber,26,Color.WHITE); who.setGravity(Gravity.CENTER); who.setTypeface(Typeface.DEFAULT,Typeface.BOLD); content.addView(who,new LinearLayout.LayoutParams(-1,dp(42)));
        TextView status=text(tr("Ringing...", "রিং হচ্ছে..."),16,Color.parseColor("#94A3B8")); status.setGravity(Gravity.CENTER); content.addView(status,new LinearLayout.LayoutParams(-1,dp(34)));
        LinearLayout acts=new LinearLayout(this); acts.setGravity(Gravity.CENTER); acts.setPadding(0,dp(18),0,0);
        ModernIconView dec=new ModernIconView(7); dec.setIconColor(Color.WHITE); dec.setBackground(rippleDrawable(RED,Color.parseColor("#B91C1C"),40)); dec.setElevation(dp(4)); dec.setContentDescription("Reject"); dec.setOnClickListener(new View.OnClickListener(){public void onClick(View v){cancelIncomingCallNotification();stopIncomingRingtone();try{sip.reject();}catch(Exception ignored){}resetCallAudio();showDialer();}}); acts.addView(dec,new LinearLayout.LayoutParams(dp(64),dp(64)));
        acts.addView(new Space(this),new LinearLayout.LayoutParams(dp(64),1));
        ModernIconView ans=new ModernIconView(0); ans.setIconColor(Color.WHITE); ans.setBackground(rippleDrawable(GREEN,Color.parseColor("#059669"),40)); ans.setElevation(dp(4)); ans.setContentDescription("Answer"); ans.setOnClickListener(new View.OnClickListener(){public void onClick(View v){cancelIncomingCallNotification();stopIncomingRingtone();startHDCallAudio();try{sip.answer();}catch(Exception ignored){}if(IPDialFeatureStore.isAutoRecord(MainActivity.this))startCallRecording(callerNumber);activeCallConnected=false;activeCallStartedAt=0L;callStart=0L;showCall(callerNumber);}}); acts.addView(ans,new LinearLayout.LayoutParams(dp(64),dp(64)));
        content.addView(acts,new LinearLayout.LayoutParams(-1,dp(104))); s.addView(content,new LinearLayout.LayoutParams(-1,-2)); body.addView(s);
    }

    private void showCall(final String target) {
        body.removeAllViews();
        LinearLayout s=new LinearLayout(this); s.setOrientation(LinearLayout.VERTICAL); s.setGravity(Gravity.CENTER); s.setBackgroundColor(Color.parseColor("#0B1220"));
        LinearLayout content=new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL); content.setGravity(Gravity.CENTER_HORIZONTAL); content.setPadding(dp(22),dp(16),dp(22),dp(18));
        TextView top=text("SIP HD CALL",13,GREEN); top.setGravity(Gravity.CENTER); top.setTypeface(Typeface.DEFAULT,Typeface.BOLD); content.addView(top,new LinearLayout.LayoutParams(-1,dp(28)));
        TextView av=text(target.length()>0?target.substring(0,1).toUpperCase(Locale.US):"S",34,Color.WHITE); av.setGravity(Gravity.CENTER); av.setTypeface(Typeface.DEFAULT,Typeface.BOLD); av.setBackground(shape(PRIMARY,50)); LinearLayout.LayoutParams ap=new LinearLayout.LayoutParams(dp(92),dp(92)); ap.setMargins(0,dp(12),0,dp(14)); content.addView(av,ap);
        TextView who=text(target,27,Color.WHITE); who.setGravity(Gravity.CENTER); who.setTypeface(Typeface.DEFAULT,Typeface.BOLD); content.addView(who,new LinearLayout.LayoutParams(-1,dp(42)));
        TextView state=text(tr("Call Connected", "কল সংযুক্ত"),16,Color.parseColor("#94A3B8")); state.setGravity(Gravity.CENTER); content.addView(state,new LinearLayout.LayoutParams(-1,dp(34)));
        callClock=text("00:00",22,Color.WHITE); callClock.setTypeface(Typeface.DEFAULT,Typeface.BOLD); callClock.setGravity(Gravity.CENTER); content.addView(callClock,new LinearLayout.LayoutParams(-1,dp(44)));
        callClock.setText("00:00"); if (activeCallConnected && callStart > 0L) startCallDurationTimer();
        LinearLayout controls=new LinearLayout(this); controls.setOrientation(LinearLayout.VERTICAL); controls.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout r1=new LinearLayout(this); r1.setGravity(Gravity.CENTER); addCallTool(r1,"Mute",1,0); addCallTool(r1,"Speaker",2,1); addCallTool(r1,"Hold",3,2); controls.addView(r1,new LinearLayout.LayoutParams(-1,dp(96)));
        LinearLayout r2=new LinearLayout(this); r2.setGravity(Gravity.CENTER); addCallTool(r2,"Keypad",4,3); addCallTool(r2,"Record",5,4); addCallTool(r2,"Balance",6,5); controls.addView(r2,new LinearLayout.LayoutParams(-1,dp(96)));
        content.addView(controls,new LinearLayout.LayoutParams(-1,dp(192)));
        ModernIconView end=new ModernIconView(7); end.setIconColor(Color.WHITE); end.setBackground(rippleDrawable(RED,Color.parseColor("#B91C1C"),38)); end.setElevation(dp(5)); end.setContentDescription("Hangup"); end.setOnClickListener(new View.OnClickListener(){public void onClick(View v){forceEndCall();}}); LinearLayout.LayoutParams endp=new LinearLayout.LayoutParams(dp(76),dp(76)); endp.setMargins(0,dp(8),0,0); content.addView(end,endp);
        s.addView(content,new LinearLayout.LayoutParams(-1,-2)); body.addView(s);
    }

    private void showInCallDtmfDialog() {
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("DTMF Keypad");
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), dp(12), dp(16), dp(12));
        final TextView entered = text("", 20, TEXT);
        entered.setGravity(Gravity.CENTER);
        entered.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        l.addView(entered, margin(0, 10));

        String[][] rows = {{"1","2","3"},{"4","5","6"},{"7","8","9"},{"*","0","#"}};
        for (String[] row : rows) {
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER);
            for (final String d : row) {
                Button btn = action(d, SURFACE_VAR);
                btn.setTextColor(TEXT);
                btn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        entered.append(d);
                        if (sip != null) sip.sendDtmf(d.charAt(0));
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(64), dp(52));
                lp.setMargins(dp(6), dp(4), dp(6), dp(4));
                r.addView(btn, lp);
            }
            l.addView(r);
        }
        b.setView(l);
        b.setPositiveButton("Close", null);
        b.show();
    }

    private void forceEndCall() {
        cancelIncomingCallNotification();
        stopIncomingRingtone(); resetCallAudio();
        new Thread(new Runnable() { @Override public void run() { try { if (sip != null) sip.hangup(); } catch (Exception ignored) {} } }).start();
        if (recordingNow) stopCallRecording(activeCallNumber);
        holdActive = false; callStart = 0L; if (timer != null) handler.removeCallbacks(timer);
        showDialer();
    }

    private void addCallTool(LinearLayout row, final String label, int iconKind, final int type) {
        final LinearLayout it=new LinearLayout(this); it.setOrientation(LinearLayout.VERTICAL); it.setGravity(Gravity.CENTER); it.setPadding(0,dp(2),0,0);
        final ModernIconView i=new ModernIconView(iconKind); i.setIconColor(Color.WHITE); i.setBackground(shape(Color.parseColor("#172235"),32)); i.setElevation(dp(2)); i.setContentDescription(label); it.addView(i,new LinearLayout.LayoutParams(dp(58),dp(58)));
        TextView t=text(label,11,Color.parseColor("#94A3B8")); t.setGravity(Gravity.CENTER); t.setTypeface(Typeface.DEFAULT,Typeface.BOLD); t.setPadding(0,dp(6),0,0); it.addView(t,new LinearLayout.LayoutParams(-1,dp(24)));
        it.setOnClickListener(new View.OnClickListener(){public void onClick(View v){try{
            if(type==0){boolean m=!audioManager.isMicrophoneMute();audioManager.setMicrophoneMute(m);sip.setMute(m);i.setBackground(shape(m?RED:Color.parseColor("#172235"),32));}
            else if(type==1){boolean spk=!audioManager.isSpeakerphoneOn();audioManager.setSpeakerphoneOn(spk);sip.setSpeaker(spk);i.setBackground(shape(spk?GREEN:Color.parseColor("#172235"),32));}
            else if(type==2){holdActive=!holdActive;sip.setMute(holdActive);i.setBackground(shape(holdActive?Color.parseColor("#EAB308"):Color.parseColor("#172235"),32));}
            else if(type==3){showInCallDtmfDialog();}
            else if(type==4){if(recordingNow){stopCallRecording(activeCallNumber);i.setBackground(shape(Color.parseColor("#172235"),32));}else{startCallRecording(activeCallNumber);i.setBackground(shape(RED,32));}}
            else Toast.makeText(MainActivity.this,"Balance: "+liveBalance,Toast.LENGTH_SHORT).show();
        }catch(Exception ignored){}}}); row.addView(it,new LinearLayout.LayoutParams(0,-2,1));
    }

    private void showHistory() {
        selectNav(1); body.removeAllViews(); ScrollView sv = new ScrollView(this); sv.setFillViewport(true);
        LinearLayout s = screen();
        LinearLayout h = new LinearLayout(this); h.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text(tr("Call History", "কল হিস্টোরি"), 24, TEXT); t.setTypeface(Typeface.DEFAULT, Typeface.BOLD); h.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView r = text("\u21BB", 20, PRIMARY); r.setGravity(Gravity.CENTER); r.setBackground(rippleDrawable(SURFACE, Color.parseColor("#E2E8F0"), 20));
        r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showHistory(); } });
        h.addView(r, new LinearLayout.LayoutParams(dp(48), dp(48))); s.addView(h, margin(4, 12));

        JSONArray arr = getHistoryArray();
        if (arr.length() == 0) s.addView(text(tr("No Calls Recorded", "কোনো কল রেকর্ড নেই"), 16, MUTED), margin(100, 0));
        else {
            for (int i = 0; i < arr.length(); i++) {
                try {
                    JSONObject o = arr.getJSONObject(i);
                    String dir = o.optString("direction", "Outgoing"), num = o.optString("number", "");
                    long ts = o.optLong("timestamp", System.currentTimeMillis()), dur = o.optLong("duration", 0);
                    int col = "Incoming".equals(dir) ? CYAN : ("Missed".equals(dir) ? RED : GREEN);
                    addHistory(s, "Incoming".equals(dir) ? "\u2199" : ("Missed".equals(dir) ? "X" : "\u2197"), dir, num, formatHistoryTime(ts) + " \u2022 " + formatDuration(dur), col);
                } catch (Exception ignored) {}
            }
        }
        sv.addView(s); body.addView(sv);
    }

    private JSONArray getHistoryArray() {
        try { return new JSONArray(prefs.getString("sip_history", "[]")); } catch (Exception e) { return new JSONArray(); }
    }
    private void saveHistoryEntry(String dir, String num, long st, long dur, boolean conn) {
        if (num == null || num.trim().length() == 0) return;
        try {
            JSONArray old = getHistoryArray(), out = new JSONArray();
            JSONObject item = new JSONObject(); item.put("direction", dir); item.put("number", num); item.put("timestamp", System.currentTimeMillis()); item.put("duration", dur); item.put("connected", conn);
            out.put(item);
            for (int i = 0; i < old.length() && out.length() < 51; i++) out.put(old.getJSONObject(i));
            prefs.edit().putString("sip_history", out.toString()).apply();
            if (body != null && currentPage == 1) showHistory();
        } catch (Exception ignored) {}
    }

    private void startCallDurationTimer() {
        try {
            if (timer != null) handler.removeCallbacks(timer);
            if (callClock == null || callStart <= 0L || !activeCallConnected) return;
            callClock.setText("00:00");
            timer = new Runnable() {
                @Override public void run() {
                    if (callStart > 0L && activeCallConnected) {
                        long sec = (System.currentTimeMillis() - callStart) / 1000L;
                        if (callClock != null) callClock.setText(String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60));
                        handler.postDelayed(this, 1000L);
                    }
                }
            };
            handler.post(timer);
        } catch (Exception ignored) {}
    }

    private void handleRealtimeCallState(String state) {
        if (state == null) return;
        String v = state.toLowerCase(Locale.US);
        if (v.contains("calling") || v.contains("ringing")) { startHDCallAudio(); }
        if (v.contains("connected")) { stopIncomingRingtone(); startHDCallAudio(); activeCallConnected = true; activeCallStartedAt = System.currentTimeMillis(); callStart = activeCallStartedAt; startCallDurationTimer(); }
        if (v.contains("call ended") || v.contains("busy") || v.contains("error") || v.contains("terminated")) {
            stopIncomingRingtone(); resetCallAudio();
            if (!activeCallLogged && activeCallNumber.length() > 0) {
                long d = activeCallConnected ? (System.currentTimeMillis() - activeCallStartedAt) / 1000L : 0L;
                saveHistoryEntry(activeCallConnected ? activeCallDirection : ("Incoming".equals(activeCallDirection) ? "Missed" : "Outgoing"), activeCallNumber, activeCallStartedAt, d, activeCallConnected);
                activeCallLogged = true;
            }
            if (recordingNow) stopCallRecording(activeCallNumber);
            activeCallNumber = ""; activeCallStartedAt = 0L; callStart = 0L; if (timer != null) handler.removeCallbacks(timer);
        }
    }

    private String formatDuration(long s) { return String.format(Locale.US, "%02d:%02d", s / 60, s % 60); }
    private String formatHistoryTime(long t) { return SimpleDateFormat.getDateTimeInstance(SimpleDateFormat.SHORT, SimpleDateFormat.SHORT).format(new Date(t)); }

    private void addHistory(LinearLayout s, String icon, String title, final String num, String when, int col) {
        LinearLayout c = new LinearLayout(this); c.setGravity(Gravity.CENTER_VERTICAL); c.setPadding(dp(16), dp(14), dp(14), dp(14));
        c.setBackground(shapeWithBorder(SURFACE, BORDER, 1, 18)); c.setElevation(dp(1));
        TextView i = text(icon, 16, col); i.setGravity(Gravity.CENTER); i.setBackground(shape(SURFACE_VAR, 12));
        c.addView(i, new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout inf = new LinearLayout(this); inf.setOrientation(LinearLayout.VERTICAL); inf.setPadding(dp(12), 0, 0, 0);
        TextView a = text(num, 15, TEXT); a.setTypeface(Typeface.DEFAULT, Typeface.BOLD); inf.addView(a); inf.addView(text(title + " \u2022 " + when, 12, MUTED));
        c.addView(inf, new LinearLayout.LayoutParams(0, -2, 1));
        TextView cb = text("\u260E", 16, GREEN); cb.setGravity(Gravity.CENTER); cb.setBackground(rippleDrawable(Color.parseColor("#ECFDF5"), Color.parseColor("#A7F3D0"), 12));
        cb.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showDialer(); number.setText(num); makeCall(); } });
        c.addView(cb, new LinearLayout.LayoutParams(dp(44), dp(44)));
        s.addView(c, margin(6, 0));
    }

    private void showContacts() {
        selectNav(2); body.removeAllViews(); ScrollView sv = new ScrollView(this); sv.setFillViewport(true);
        LinearLayout s = screen();
        TextView t = text(tr("Contacts", "কন্টাক্টস"), 24, TEXT); t.setTypeface(Typeface.DEFAULT, Typeface.BOLD); s.addView(t);
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            Button g = action(tr("Allow Contacts Access", "কন্টাক্ট অনুমতি দিন"), PRIMARY);
            g.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 7003); } });
            s.addView(g, margin(18, 0)); sv.addView(s); body.addView(sv); return;
        }
        final EditText search = input(tr("Search contacts or number", "নাম বা নম্বর খুঁজুন")); s.addView(search, margin(12, 10));
        final LinearLayout list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL); s.addView(list);
        loadPhoneContacts(list, "");
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence x, int a, int b, int c) {}
            public void onTextChanged(CharSequence x, int a, int b, int c) { list.removeAllViews(); loadPhoneContacts(list, x == null ? "" : x.toString().trim()); }
            public void afterTextChanged(Editable e) {}
        });
        sv.addView(s); body.addView(sv);
    }

    private void loadPhoneContacts(LinearLayout list, String filter) {
        Cursor c = null;
        try {
            c = getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER}, null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");
            String q = filter.toLowerCase(Locale.US);
            if (c != null) {
                while (c.moveToNext()) {
                    final String n = c.getString(0) == null ? "Unknown" : c.getString(0), p = c.getString(1) == null ? "" : c.getString(1);
                    if (q.length() > 0 && !n.toLowerCase(Locale.US).contains(q) && !p.toLowerCase(Locale.US).contains(q)) continue;
                    LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(14), dp(12), dp(12), dp(12));
                    row.setBackground(shapeWithBorder(SURFACE, BORDER, 1, 18));
                    TextView av = text(n.length() > 0 ? n.substring(0, 1).toUpperCase(Locale.US) : "#", 15, Color.WHITE); av.setGravity(Gravity.CENTER); av.setTypeface(Typeface.DEFAULT, Typeface.BOLD); av.setBackground(shape(PRIMARY, 50));
                    row.addView(av, new LinearLayout.LayoutParams(dp(42), dp(42)));
                    LinearLayout inf = new LinearLayout(this); inf.setOrientation(LinearLayout.VERTICAL); inf.setPadding(dp(12), 0, 0, 0);
                    TextView nn = text(n, 14, TEXT); nn.setTypeface(Typeface.DEFAULT, Typeface.BOLD); inf.addView(nn); inf.addView(text(p, 12, MUTED));
                    row.addView(inf, new LinearLayout.LayoutParams(0, -2, 1));
                    TextView cb = text("\u260E", 14, Color.WHITE); cb.setGravity(Gravity.CENTER); cb.setBackground(rippleDrawable(GREEN, Color.parseColor("#059669"), 10));
                    cb.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showDialer(); number.setText(p); makeCall(); } });
                    row.addView(cb, new LinearLayout.LayoutParams(dp(44), dp(44)));
                    list.addView(row, margin(6, 0));
                }
            }
        } catch (Exception ignored) {} finally { if (c != null) c.close(); }
    }

    private void showSettings() {
        selectNav(3); body.removeAllViews(); ScrollView sv = new ScrollView(this);
        LinearLayout s = screen();
        TextView t = text(tr("Settings & Server Mode", "সেটিংস ও সার্ভার মোড"), 24, TEXT); t.setTypeface(Typeface.DEFAULT, Typeface.BOLD); s.addView(t);

        // [ServerMode] Server Mode Card
        s.addView(section(tr("Server Mode / কলব্যাক সার্ভার", "সার্ভার মোড / Server Mode")));
        addServerModeCard(s);

        s.addView(section(tr("Recordings", "কল রেকর্ডিং")));
        addFeatureRow(s, tr("Call Recordings Player", "কল রেকর্ডিং প্লেয়ার"), tr("Listen to recorded calls by number", "রেকর্ড করা কল শুনুন"), new View.OnClickListener() { @Override public void onClick(View v) { showRecordingsDialog(); } });

        s.addView(section(tr("SIP Account", "SIP অ্যাকাউন্ট")));
        final EditText user = input(tr("Username / Extension (e.g. 09649230864)", "ইউজারনেম / নম্বর"));
        user.setText(IPDialSecureStore.getSipUsername(this)); s.addView(user, margin(4, 6));
        final EditText pass = input(tr("Password", "পাসওয়ার্ড"));
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pass.setText(IPDialSecureStore.getSipPassword(this)); s.addView(pass, margin(0, 6));
        final EditText host = input(tr("SIP Domain / Server", "SIP ডোমেইন / সার্ভার"));
        String savedHost = IPDialSecureStore.getSipServer(this);
        host.setText(savedHost.isEmpty() ? "sip.amarip.net" : savedHost); s.addView(host, margin(0, 6));
        final EditText port = input("Port (5060)");
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        port.setText(String.valueOf(IPDialSecureStore.getSipPort(this))); s.addView(port, margin(0, 6));
        final EditText display = input(tr("Display Name", "ডিসপ্লে নাম"));
        display.setText(IPDialSecureStore.getSipDisplay(this)); s.addView(display, margin(0, 8));

        final TextView reg = text((sip != null && sip.isRegistered()) ? "\u25CF ACTIVE / REGISTERED" : "\u25CB NOT REGISTERED", 12, (sip != null && sip.isRegistered()) ? GREEN : MUTED);
        reg.setTypeface(Typeface.DEFAULT, Typeface.BOLD); s.addView(reg, margin(2, 8));

        Button save = action(tr("Save & Register Account", "সেভ ও রেজিস্টার করুন"), PRIMARY);
        save.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { registerAndSave(user, pass, host, port, display, reg); } });
        s.addView(save, margin(0, 6));

        Button logout = action(tr("Logout Account", "লগআউট"), RED);
        logout.setBackground(rippleDrawable(Color.parseColor("#FEE2E2"), Color.parseColor("#FECACA"), 16)); logout.setTextColor(RED);
        logout.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { logoutAccount(); } });
        s.addView(logout, margin(0, 10));

        s.addView(section(tr("Preferences", "অ্যাপ সেটিংস")));
        addFeatureRow(s, tr("Language / ভাষা", "ভাষা / Language"), IPDialFeatureStore.getLanguage(this), new View.OnClickListener() {
            @Override public void onClick(View v) { IPDialSettingsController.showLanguage(MainActivity.this, new IPDialSettingsController.ChoiceListener() { public void onSelected(String val) { IPDialFeatureStore.setLanguage(MainActivity.this, val); buildApp(); showSettings(); } }); }
        });
        addFeatureRow(s, tr("Theme", "থিম"), IPDialFeatureStore.getTheme(this), new View.OnClickListener() {
            @Override public void onClick(View v) { IPDialSettingsController.showTheme(MainActivity.this, new IPDialSettingsController.ChoiceListener() { public void onSelected(String val) { IPDialFeatureStore.setTheme(MainActivity.this, val); applySelectedTheme(); buildApp(); showSettings(); } }); }
        });
        addFeatureRow(s, tr("Auto Call Record", "অটো কল রেকর্ড"), IPDialFeatureStore.isAutoRecord(this) ? "Enabled (Auto)" : "Disabled", new View.OnClickListener() {
            @Override public void onClick(View v) { IPDialSettingsController.showAutoRecord(MainActivity.this, new IPDialSettingsController.ChoiceListener() { public void onSelected(String val) { IPDialFeatureStore.setAutoRecord(MainActivity.this, "On".equalsIgnoreCase(val)); showSettings(); } }); }
        });

        sv.addView(s); body.addView(sv);
    }

    // [ServerMode] Settings card: toggle, token input, status, today's sessions, Web Panel & Admin buttons
    private void addServerModeCard(LinearLayout parent) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setBackground(shapeWithBorder(SURFACE, BORDER, 1, 18));
        card.setElevation(dp(2));

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView cardTitle = text(tr("Server Mode (Missed-Call Callback)", "সার্ভার মোড (মিসড-কল কলব্যাক)"), 15, TEXT);
        cardTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titleCol.addView(cardTitle);
        TextView cardSub = text(IPDialServerMode.getInstance(this).getStatusSummary(), 12,
                IPDialFeatureStore.isServerModeEnabled(this) ? GREEN : MUTED);
        titleCol.addView(cardSub);
        headerRow.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1));

        final Switch sw = new Switch(this);
        sw.setChecked(IPDialFeatureStore.isServerModeEnabled(this));
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                boolean wasEverEnabled = getSharedPreferences("sip_features", MODE_PRIVATE).getBoolean("server_mode_onboarded", false);
                IPDialFeatureStore.setServerModeEnabled(MainActivity.this, isChecked);
                if (isChecked) {
                    IPDialBackgroundService.start(MainActivity.this);
                    IPDialServerSync.syncConfigAndHeartbeat(MainActivity.this, null);
                    if (!wasEverEnabled) {
                        getSharedPreferences("sip_features", MODE_PRIVATE).edit().putBoolean("server_mode_onboarded", true).apply();
                        promptBatteryAndAutoStart();
                    }
                } else {
                    IPDialServerMode.getInstance(MainActivity.this).stopAll();
                }
                showSettings();
            }
        });
        headerRow.addView(sw);
        card.addView(headerRow, margin(0, 10));

        // Connection status & Today's sessions
        boolean sipOk = sip != null && sip.isRegistered();
        boolean syncOk = IPDialFeatureStore.getLastSyncOk(this);
        long lastSyncMs = IPDialFeatureStore.getLastSyncTimeMs(this);
        String syncTimeStr = lastSyncMs > 0
                ? SimpleDateFormat.getTimeInstance(SimpleDateFormat.SHORT).format(new Date(lastSyncMs))
                : tr("Never", "কখনোই না");
        int todayCount = IPDialFeatureStore.getTodaySessionsCount(this);
        int famCount = IPDialFeatureStore.getFamilyNumbers(this).size();

        String statusInfo = String.format(Locale.US,
                "%s: %s  •  %s: %s (%s)\n%s: %d  •  %s: %d/5",
                tr("SIP", "এসআইপি"), sipOk ? tr("Registered", "রেজিস্টার্ড") : tr("Offline", "অফলাইন"),
                tr("Panel Sync", "প্যানেল সিঙ্ক"), syncOk ? "OK" : tr("Pending/Error", "অপেক্ষমান"), syncTimeStr,
                tr("Today's Sessions", "আজকের সেশন"), todayCount,
                tr("Family", "ফ্যামিলি"), famCount);
        TextView infoTv = text(statusInfo, 12, MUTED);
        infoTv.setPadding(dp(10), dp(8), dp(10), dp(8));
        infoTv.setBackground(shape(SURFACE_VAR, 12));
        card.addView(infoTv, margin(0, 10));

        // Device Token field
        final EditText tokenEt = input(tr("Paste Device Token from Web Panel", "ওয়েব প্যানেল থেকে ডিভাইস টোকেন দিন"));
        tokenEt.setText(IPDialSecureStore.getDeviceToken(this));
        card.addView(tokenEt, margin(0, 8));

        LinearLayout syncRow = new LinearLayout(this);
        syncRow.setGravity(Gravity.CENTER);
        Button saveSyncBtn = action(tr("Save Token & Sync", "টোকেন সেভ ও সিঙ্ক"), PRIMARY);
        saveSyncBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String tok = tokenEt.getText().toString().trim();
                IPDialSecureStore.setDeviceToken(MainActivity.this, tok);
                Toast.makeText(MainActivity.this, tr("Syncing with panel...", "প্যানেলের সাথে সিঙ্ক হচ্ছে..."), Toast.LENGTH_SHORT).show();
                IPDialServerSync.syncConfigAndHeartbeat(MainActivity.this, new IPDialServerSync.SyncCallback() {
                    @Override public void onComplete(final boolean ok, final String message) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                Toast.makeText(MainActivity.this,
                                        ok ? tr("Panel synced successfully!", "প্যানেল সিঙ্ক সফল!") : ("Sync: " + message),
                                        Toast.LENGTH_SHORT).show();
                                showSettings();
                            }
                        });
                    }
                });
            }
        });
        syncRow.addView(saveSyncBtn, new LinearLayout.LayoutParams(0, -2, 1));
        syncRow.addView(new Space(this), new LinearLayout.LayoutParams(dp(8), 1));

        Button batteryBtn = action(tr("Keep Alive", "ব্যাটারি/অটো-স্টার্ট"), Color.parseColor("#0F766E"));
        batteryBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { promptBatteryAndAutoStart(); }
        });
        syncRow.addView(batteryBtn, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(syncRow, margin(0, 8));

        // Web Panel & Admin buttons
        LinearLayout webRow = new LinearLayout(this);
        webRow.setGravity(Gravity.CENTER);
        Button webPanelBtn = action(tr("Open Web Panel", "ওয়েব প্যানেল"), GREEN);
        webPanelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openWebPanel(IPDialFeatureStore.getPanelBaseUrl(MainActivity.this), tr("Web Panel", "ওয়েব প্যানেল"));
            }
        });
        webRow.addView(webPanelBtn, new LinearLayout.LayoutParams(0, -2, 1));
        webRow.addView(new Space(this), new LinearLayout.LayoutParams(dp(8), 1));

        Button adminBtn = action(tr("Admin", "অ্যাডমিন"), Color.parseColor("#4F46E5"));
        adminBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openWebPanel(IPDialFeatureStore.getPanelBaseUrl(MainActivity.this) + "admin/", tr("Admin Panel", "অ্যাডমিন প্যানেল"));
            }
        });
        webRow.addView(adminBtn, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(webRow, margin(0, 2));

        parent.addView(card, margin(4, 6));
    }

    // [ServerMode] Open user or admin panel in WebView (no admin password stored in APK)
    private void openWebPanel(String url, String title) {
        Intent it = new Intent(this, WebPanelActivity.class);
        it.putExtra(WebPanelActivity.EXTRA_URL, url);
        it.putExtra(WebPanelActivity.EXTRA_TITLE, title);
        startActivity(it);
    }

    // [ServerMode] Guide user to disable battery optimization and allow OEM auto-start
    private void promptBatteryAndAutoStart() {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                    Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                }
            }
        } catch (Exception ignored) {}

        new AlertDialog.Builder(this)
                .setTitle(tr("Keep Server Mode Alive", "সার্ভার মোড চালু রাখার নিয়ম"))
                .setMessage(tr(
                        "1. Set Battery Saver to 'No Restrictions' for Salam Caller.\n" +
                        "2. On Xiaomi / Oppo / Vivo / Realme phones, enable 'Auto-start' in App Info or Security app.\n" +
                        "3. Keep Wi-Fi set to always stay on during sleep.",
                        "১. ফোনের Settings -> Apps -> Salam Caller -> Battery তে 'No Restrictions' দিন।\n" +
                        "২. Xiaomi / Oppo / Vivo / Realme ফোনে 'Auto-start' (অটো-স্টার্ট) চালু করুন।\n" +
                        "৩. Wi-Fi সবসময় চালু রাখুন।"))
                .setPositiveButton(tr("App Info", "অ্যাপ সেটিংস"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        try {
                            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                            i.setData(Uri.parse("package:" + getPackageName()));
                            startActivity(i);
                        } catch (Exception ignored) {}
                    }
                })
                .setNegativeButton(tr("OK", "ঠিক আছে"), null)
                .show();
    }

    private void saveRecordedCallMetadata(String num, String path) {
        if (num == null || num.trim().length() == 0) return;
        try {
            JSONArray arr = new JSONArray(prefs.getString("sip_call_recordings", "[]"));
            JSONObject obj = new JSONObject(); obj.put("number", num); obj.put("date", new SimpleDateFormat("dd MMM, hh:mm a", Locale.US).format(new Date())); obj.put("path", path);
            arr.put(obj); prefs.edit().putString("sip_call_recordings", arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    private void showRecordingsDialog() {
        AlertDialog.Builder b = new AlertDialog.Builder(this); b.setTitle(tr("Call Recordings", "কল রেকর্ডিং"));
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(dp(16), dp(10), dp(16), dp(10));
        try {
            JSONArray arr = new JSONArray(prefs.getString("sip_call_recordings", "[]"));
            if (arr.length() == 0) l.addView(text(tr("No recordings found.", "কোনো রেকর্ডিং পাওয়া যায়নি।"), 13, MUTED));
            else {
                for (int i = arr.length() - 1; i >= 0; i--) {
                    JSONObject obj = arr.getJSONObject(i);
                    final String recNum = obj.optString("number", "Unknown"), recDate = obj.optString("date", ""), recPath = obj.optString("path", "");
                    LinearLayout it = new LinearLayout(this); it.setGravity(Gravity.CENTER_VERTICAL); it.setPadding(dp(12), dp(10), dp(12), dp(10)); it.setBackground(shapeWithBorder(SURFACE, BORDER, 1, 14));
                    LinearLayout inf = new LinearLayout(this); inf.setOrientation(LinearLayout.VERTICAL);
                    TextView t1 = text("REC: " + recNum, 14, TEXT); t1.setTypeface(Typeface.DEFAULT, Typeface.BOLD); inf.addView(t1); inf.addView(text("Saved: " + recDate, 11, MUTED));
                    it.addView(inf, new LinearLayout.LayoutParams(0, -2, 1));
                    final TextView playBtn = text("> Play", 12, Color.WHITE); playBtn.setBackground(rippleDrawable(PRIMARY, Color.parseColor("#1D4ED8"), 10)); playBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
                    playBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { playAudioRecording(recPath, recNum, playBtn); } });
                    it.addView(playBtn); l.addView(it, margin(6, 0));
                }
            }
        } catch (Exception e) { l.addView(text("Error loading recordings.", 13, RED)); }
        ScrollView sv = new ScrollView(this); sv.addView(l); b.setView(sv);
        b.setPositiveButton("Close", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int w) { stopAudioPlayback(); } });
        b.show();
    }

    private void playAudioRecording(String path, String num, final TextView btn) {
        if (mediaPlayer != null && mediaPlayer.isPlaying()) { stopAudioPlayback(); btn.setText("> Play"); return; }
        stopAudioPlayback();
        try {
            File f = new File(path);
            if (f.exists() && f.length() > 0) {
                mediaPlayer = new MediaPlayer(); mediaPlayer.setAudioStreamType(AudioManager.STREAM_MUSIC);
                mediaPlayer.setDataSource(f.getAbsolutePath()); mediaPlayer.prepare(); mediaPlayer.start(); btn.setText("|| Pause");
                mediaPlayer.setOnCompletionListener(new MediaPlayer.OnCompletionListener() { @Override public void onCompletion(MediaPlayer mp) { btn.setText("> Play"); stopAudioPlayback(); } });
                Toast.makeText(this, "Playing: " + num, Toast.LENGTH_SHORT).show();
            } else { Toast.makeText(this, "Recording file empty or missing.", Toast.LENGTH_SHORT).show(); }
        } catch (Exception e) { Toast.makeText(this, "Playback error: " + e.getMessage(), Toast.LENGTH_SHORT).show(); }
    }
    private void stopAudioPlayback() {
        if (mediaPlayer != null) { try { if (mediaPlayer.isPlaying()) mediaPlayer.stop(); mediaPlayer.release(); } catch (Exception ignored) {} mediaPlayer = null; }
    }

    private void addFeatureRow(LinearLayout s, String title, String val, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL); r.setPadding(dp(16), dp(14), dp(14), dp(14));
        r.setBackground(shapeWithBorder(SURFACE, BORDER, 1, 16)); r.setOnClickListener(l);
        LinearLayout inf = new LinearLayout(this); inf.setOrientation(LinearLayout.VERTICAL);
        TextView a = text(title, 14, TEXT); a.setTypeface(Typeface.DEFAULT, Typeface.BOLD); inf.addView(a); inf.addView(text(val, 12, MUTED));
        r.addView(inf, new LinearLayout.LayoutParams(0, -2, 1)); r.addView(text(">", 18, MUTED));
        s.addView(r, margin(6, 0));
    }

    private void startBalanceAutoRefresh() {
        if (balanceRunnable != null) balanceHandler.removeCallbacks(balanceRunnable);
        balanceRunnable = new Runnable() {
            @Override public void run() { if (sip != null && sip.isRegistered()) refreshRealBalance(); balanceHandler.postDelayed(this, 30000L); }
        };
        balanceHandler.postDelayed(balanceRunnable, 30000L);
    }

    private void refreshRealBalance() {
        if (dialerBalanceValue != null) dialerBalanceValue.setText("Syncing...");
        // [ServerMode] Read credentials securely from Android Keystore
        final String u = IPDialSecureStore.getSipUsername(this);
        final String p = IPDialSecureStore.getSipPassword(this);
        final String h = IPDialSecureStore.getSipServer(this).toLowerCase(Locale.US).trim();
        if (u.length() == 0 || p.length() == 0 || h.length() == 0) return;

        // If custom Balance API URL is configured, use secure POST + Bearer manager
        if (!IPDialFeatureStore.getBalanceApi(this).isEmpty()) {
            IPDialBalanceManager.refresh(this, new IPDialBalanceManager.Listener() {
                @Override public void onBalance(String balance, String currency) {
                    liveBalance = currency.isEmpty() ? balance : (balance + " " + currency);
                    if (dialerBalanceValue != null) dialerBalanceValue.setText(liveBalance);
                }
                @Override public void onError(String message) {
                    if (dialerBalanceValue != null) dialerBalanceValue.setText("Unavailable");
                }
            });
            return;
        }

        new Thread(new Runnable() {
            @Override public void run() {
                HttpURLConnection conn = null;
                try {
                    String api = (h.contains("webvoice") || h.contains("103.129.202.202")) ? "https://billing.webvoice.net/api/mobile/login" : "https://sip.amarip.net/api/mobile/login";
                    URL url = new URL(api); conn = (HttpURLConnection) url.openConnection(); conn.setConnectTimeout(10000); conn.setReadTimeout(10000); conn.setRequestMethod("POST");
                    conn.setRequestProperty("Content-Type", "application/json"); conn.setDoOutput(true);
                    JSONObject login = new JSONObject(); login.put("username", u); login.put("password", p);
                    OutputStream os = conn.getOutputStream();
                    os.write(login.toString().getBytes("UTF-8"));
                    os.close();
                    if (conn.getResponseCode() == 200) {
                        BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                        StringBuilder sb = new StringBuilder();
                        String ln;
                        while ((ln = br.readLine()) != null) sb.append(ln);
                        br.close();
                        JSONObject cl = new JSONObject(sb.toString()).optJSONObject("data");
                        final String bal = (cl == null || cl.optJSONObject("client") == null)
                                ? ""
                                : cl.optJSONObject("client").optString("balance_text", "");
                        MainActivity.this.runOnUiThread(new Runnable() {
                            @Override public void run() {
                                MainActivity.this.liveBalance = bal;
                                if (MainActivity.this.dialerBalanceValue != null) {
                                    MainActivity.this.dialerBalanceValue.setText(bal.isEmpty() ? "Unavailable" : bal);
                                }
                            }
                        });
                    }
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }).start();
    }

    private void registerAndSave(final EditText user, final EditText pass, final EditText host,
                                 final EditText port, final EditText display, final TextView reg) {
        final String u = user.getText().toString().trim();
        final String p = pass.getText().toString();
        final String h = host.getText().toString().trim();
        int po = 5060;
        try {
            po = Integer.parseInt(port.getText().toString().trim());
        } catch (Exception ignored) {}
        if (u.length() == 0 || p.length() == 0 || h.length() == 0) {
            Toast.makeText(this, tr("Required credentials missing", "সব তথ্য দিন"), Toast.LENGTH_SHORT).show();
            return;
        }
        final int finalPort = po;
        // [ServerMode] Store credentials encrypted via Android Keystore
        IPDialSecureStore.saveSipCredentials(this, u, p, h, finalPort, display.getText().toString());
        reg.setText("\u25CF CONNECTING...");
        reg.setTextColor(CYAN);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    MainActivity.this.sip.login(u, p, h, finalPort);
                    MainActivity.this.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            MainActivity.this.refreshRealBalance();
                            MainActivity.this.startBalanceAutoRefresh();
                        }
                    });
                } catch (final Exception e) {
                    MainActivity.this.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            reg.setText("\u25CF FAILED");
                            reg.setTextColor(RED);
                            Toast.makeText(MainActivity.this, "Failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    private void logoutAccount() {
        try {
            if (sip != null) sip.logout();
        } catch (Exception ignored) {}
        // [ServerMode] Clear Keystore-backed credentials
        IPDialSecureStore.clearSipCredentials(this);
        prefs.edit()
                .remove("username")
                .remove("password")
                .remove("server")
                .remove("port")
                .remove("display")
                .apply();
        showPersistentServiceNotification(false);
        cancelIncomingCallNotification();
        Toast.makeText(this, tr("SIP account logged out.", "লগআউট সম্পন্ন।"), Toast.LENGTH_SHORT).show();
        showSettings();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (sip != null && sip.isRegistered()) {
            updateAccountState("REGISTERED");
            refreshRealBalance();
            startBalanceAutoRefresh();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            if (timer != null) handler.removeCallbacks(timer);
            if (balanceRunnable != null) balanceHandler.removeCallbacks(balanceRunnable);
        } catch (Exception ignored) {}
        stopIncomingRingtone();
        stopAudioPlayback();
        resetCallAudio();
        cancelIncomingCallNotification();
        try {
            if (incReceiver != null) unregisterReceiver(incReceiver);
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Exception ignored) {}
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        super.onRequestPermissionsResult(rc, p, r);
        if (rc == 7003 && r != null && r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) {
            showContacts();
        }
        if (rc == 9007 && r != null && r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) {
            if (activeCallNumber != null && activeCallNumber.length() > 0) {
                showIncomingCallNotification(activeCallNumber);
            }
        }
    }
}
