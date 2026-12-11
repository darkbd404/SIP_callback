package com.my.salam.caller;

import android.content.Context;

public class IPDialCore {

    private static SipEngine engine;

    public static void start(Context context) {
        try {
            if (engine == null) {
                engine = SipEngine.get(context);
            }
            engine.start();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static SipEngine sip(Context context) {
        if (engine == null) {
            engine = SipEngine.get(context);
        }
        return engine;
    }
}