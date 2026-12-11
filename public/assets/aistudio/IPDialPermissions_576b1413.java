package com.my.salam.caller;

import android.Manifest;
import android.app.Activity;
import android.os.Build;
import android.content.pm.PackageManager;
import java.util.ArrayList;

public class IPDialPermissions {

    public static final int REQUEST = 7001;

    public static void request(Activity activity) {
        if (Build.VERSION.SDK_INT < 23) return;

        ArrayList<String> list = new ArrayList<String>();

        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            list.add(Manifest.permission.RECORD_AUDIO);
        }

        if (activity.checkSelfPermission(Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) {
            list.add(Manifest.permission.READ_CONTACTS);
        }

        if (activity.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                != PackageManager.PERMISSION_GRANTED) {
            list.add(Manifest.permission.READ_PHONE_STATE);
        }

        if (Build.VERSION.SDK_INT >= 33 &&
                activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            list.add(Manifest.permission.POST_NOTIFICATIONS);
        }

        if (list.size() > 0) {
            activity.requestPermissions(
                    list.toArray(new String[0]),
                    REQUEST
            );
        }
    }
}