package com.example;

import android.content.Context;

public class IPDialCore {

    private static SipEngine engine;

    public static void start(Context context) {
        try {
            if (engine == null) {
                engine = SipEngine.get(context);
            }
            // [ServerMode] Ensure Server Mode listener is attached before engine starts
            IPDialServerMode.getInstance(context);
            engine.start();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static SipEngine sip(Context context) {
        if (engine == null) {
            engine = SipEngine.get(context);
            IPDialServerMode.getInstance(context);
        }
        return engine;
    }
}
