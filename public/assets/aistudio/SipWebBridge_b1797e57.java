package com.my.salam.caller;

import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.os.Handler;
import android.os.Looper;

public class SipWebBridge {
    private final WebView webView;
    private final SipEngine engine;
    private final Handler main = new Handler(Looper.getMainLooper());

    public SipWebBridge(WebView webView) {
        this.webView = webView;
        this.engine = SipEngine.get(webView.getContext());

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

    @JavascriptInterface
    public boolean isRegistered() {
        return engine.isRegistered();
    }

    @JavascriptInterface
    public void logout() {
        engine.logout();
    }
}
