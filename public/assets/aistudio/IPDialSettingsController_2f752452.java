package com.my.salam.caller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;

public final class IPDialSettingsController {

    public interface ChoiceListener {
        void onSelected(String value);
    }

    public static void showTheme(Activity a, final ChoiceListener l) {
        final String[] items = {"Dark Obsidian", "Cyberpunk Dark", "Emerald Luxury", "Deep Quartz", "Modern Frost Light"};
        show(a, "Select App Theme", items, IPDialFeatureStore.getTheme(a), new ChoiceListener() {
            public void onSelected(String value) { l.onSelected(value); }
        });
    }

    public static void showLanguage(Activity a, final ChoiceListener l) {
        final String[] items = {"English", "বাংলা"};
        show(a, "Language / ভাষা", items, IPDialFeatureStore.getLanguage(a), l);
    }

    public static void showDialpad(Activity a, final ChoiceListener l) {
        final String[] items = {"Modern Round", "Minimal Classic", "Neomorphic", "Compact"};
        show(a, "Dial Pad Style", items, IPDialFeatureStore.getDialpadStyle(a), l);
    }

    public static void showAutoRecord(Activity a, final ChoiceListener l) {
        final String[] items = {"Off", "On"};
        show(a, "Auto Call Record", items,
                IPDialFeatureStore.isAutoRecord(a) ? "On" : "Off", l);
    }

    public static void showBackground(Activity a, final ChoiceListener l) {
        final String[] items = {"Enabled", "Disabled"};
        show(a, "Background SIP Service", items,
                IPDialFeatureStore.isBackgroundEnabled(a) ? "Enabled" : "Disabled", l);
    }

    private static void show(Activity a, String title, String[] items,
                             String current, final ChoiceListener listener) {
        int checked = 0;
        for (int i = 0; i < items.length; i++) {
            if (items[i].equalsIgnoreCase(current)) {
                checked = i;
                break;
            }
        }

        final String[] values = items;
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle(title)
                .setSingleChoiceItems(items, checked, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        listener.onSelected(values[which]);
                        dialog.dismiss();
                    }
                })
                .setNegativeButton("Cancel", null)
                .create();
        d.show();
    }

    private IPDialSettingsController() {}
}