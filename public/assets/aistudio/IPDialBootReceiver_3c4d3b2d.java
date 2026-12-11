package com.my.salam.caller;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class IPDialBootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String a = intent == null ? "" : intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) ||
            "android.intent.action.QUICKBOOT_POWERON".equals(a)) {
            IPDialBackgroundService.start(context);
        }
    }
}