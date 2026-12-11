package com.example;

import android.content.Context;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.os.Handler;
import android.os.Looper;

public class SipWebBridge {
    private final WebView webView;
    private final SipEngine engine;
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());

    public SipWebBridge(WebView webView) {
        this.webView = webView;
        this.context = webView.getContext().getApplicationContext();
        this.engine = SipEngine.get(this.context);

        engine.setListener(new SipEngine.SipListener() {
            @Override public void onState(final String value) {
                emit("sipState", value);
            }

            @Override public void onRegistration(final int code, final String message) {
                emit("sipRegistration", code + "|" + message);
            }

            @Override public void onCallState(final String state) {
                emit("sipCallState", state);
            }

            @Override public void onIncomingCall(final String number) {
                emit("sipIncoming", number == null ? "Unknown" : number);
            }

            @Override public void onBalance(final String value) {
                emit("sipBalance", value == null ? "" : value);
            }
        });
    }

    private void emit(final String event, final String value) {
        final String safe = value == null ? "" :
                value.replace("\\", "\\\\")
                     .replace("'", "\\'")
                     .replace("\r", " ")
                     .replace("\n", " ");
        main.post(new Runnable() {
            @Override public void run() {
                if (webView == null) return;
                webView.evaluateJavascript(
                    "window.SipUI && window.SipUI._event('" +
                    event + "','" + safe + "')", null
                );
            }
        });
    }

    @JavascriptInterface
    public void login(String username, String password, String server, int port) {
        try {
            engine.login(username, password, server, port);
        } catch (Exception e) {
            emit("sipError", e.getMessage());
        }
    }

    @JavascriptInterface
    public void call(String number) {
        try {
            engine.call(number);
        } catch (Exception e) {
            emit("sipError", e.getMessage());
        }
    }

    @JavascriptInterface
    public void answer() {
        engine.answer();
    }

    @JavascriptInterface
    public void reject() {
        engine.reject();
    }

    @JavascriptInterface
    public void hangup() {
        engine.hangup();
    }

    @JavascriptInterface
    public void mute(boolean value) {
        engine.setMute(value);
    }

    @JavascriptInterface
    public void speaker(boolean value) {
        engine.setSpeaker(value);
    }

    // [ServerMode] DTMF & Server Mode JS bridge helpers
    @JavascriptInterface
    public void sendDtmf(String digit) {
        if (digit != null && digit.length() > 0) {
            engine.sendDtmf(digit.charAt(0));
        }
    }

    @JavascriptInterface
    public boolean isServerModeEnabled() {
        return IPDialFeatureStore.isServerModeEnabled(context);
    }

    @JavascriptInterface
    public void setServerModeEnabled(boolean enabled) {
        IPDialFeatureStore.setServerModeEnabled(context, enabled);
        if (enabled) IPDialBackgroundService.start(context);
    }

    @JavascriptInterface
    public String getServerModeStatus() {
        return IPDialServerMode.getInstance(context).getStatusSummary();
    }

    @JavascriptInterface
    public boolean isRegistered() {
        return engine.isRegistered();
    }

    @JavascriptInterface
    public void logout() {
        engine.logout();
    }
}
