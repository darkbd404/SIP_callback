package com.my.salam.caller;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.Build;
import android.provider.ContactsContract;
import java.util.ArrayList;

public final class IPDialContactReader {

    public static class ContactItem {
        public String name;
        public String number;
        public ContactItem(String n, String p) {
            name = n != null ? n : "Unknown";
            number = p != null ? p : "";
        }
    }

    public static boolean hasPermission(Activity a) {
        return Build.VERSION.SDK_INT < 23 ||
            a.checkSelfPermission(Manifest.permission.READ_CONTACTS)
            == PackageManager.PERMISSION_GRANTED;
    }

    public static ArrayList<ContactItem> read(Activity a) {
        ArrayList<ContactItem> list = new ArrayList<ContactItem>();
        if (!hasPermission(a)) return list;

        Cursor c = null;
        try {
            c = a.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                }, null, null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");

            if (c != null) {
                while (c.moveToNext()) {
                    list.add(new ContactItem(c.getString(0), c.getString(1)));
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return list;
    }

    private IPDialContactReader() {}
}