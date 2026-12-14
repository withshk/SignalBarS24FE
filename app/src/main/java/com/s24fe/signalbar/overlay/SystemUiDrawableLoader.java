package com.s24fe.signalbar.overlay;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;

/**
 * Loads official Samsung One UI status bar vector drawables directly from
 * com.android.systemui and com.samsung.android.nfc at runtime so icons match
 * the device's native status bar 100% pixel-for-pixel.
 */
public final class SystemUiDrawableLoader {
    private static final String TAG = "SignalBarLoader";
    private static final String PKG_SYSTEMUI = "com.android.systemui";
    private static final String PKG_SEC_NFC = "com.samsung.android.nfc";

    private Context sysUiContext;
    private Resources sysUiRes;
    private Context nfcContext;
    private Resources nfcRes;
    private final Map<String, Drawable> cache = new HashMap<>();

    public SystemUiDrawableLoader(Context appContext) {
        try {
            sysUiContext = appContext.createPackageContext(
                    PKG_SYSTEMUI, Context.CONTEXT_IGNORE_SECURITY);
            sysUiRes = sysUiContext.getResources();
            Log.i(TAG, "Loaded SystemUI resources successfully");
        } catch (Exception e) {
            Log.w(TAG, "Failed to load SystemUI resources: " + e.getMessage());
        }
        try {
            nfcContext = appContext.createPackageContext(
                    PKG_SEC_NFC, Context.CONTEXT_IGNORE_SECURITY);
            nfcRes = nfcContext.getResources();
        } catch (Exception e) {
            Log.w(TAG, "Failed to load SecNfc resources: " + e.getMessage());
        }
        preloadProbe();
    }

    private void preloadProbe() {
        String[] names = {
                "stat_sys_signal_4",
                "stat_sys_data_connected_5g",
                "stat_sys_data_connected_5g_available",
                "stat_sys_data_connected_5g_connected_kt",
                "stat_sys_data_connected_lte",
                "stat_sys_data_connected_lte_plus",
                "stat_sys_data_inout",
                "stat_sys_data_in",
                "stat_sys_data_out",
                "stat_sys_data_no_inout",
                "stat_sys_wifi_signal_4",
                "stat_sys_wifi_signal_no_inout",
                "sec_stat_sys_ringer_silent",
                "sec_stat_sys_ringer_vibrate",
                "stat_sys_power_saver",
                "sec_stat_sys_data_bluetooth"
        };
        for (String n : names) {
            getSystemUiDrawable(n);
        }
        getNfcDrawable();
    }

    public Drawable getSystemUiDrawable(String... candidateNames) {
        if (sysUiRes == null) return null;
        for (String name : candidateNames) {
            String key = "sysui:" + name;
            if (cache.containsKey(key)) {
                Drawable cached = cache.get(key);
                if (cached != null) return cached;
                continue;
            }
            try {
                int id = sysUiRes.getIdentifier(name, "drawable", PKG_SYSTEMUI);
                if (id != 0) {
                    Drawable d = sysUiRes.getDrawable(id, sysUiContext.getTheme());
                    if (d != null) {
                        Drawable mutated = d.mutate();
                        cache.put(key, mutated);
                        Log.i(TAG, "Loaded " + name + " ("
                                + mutated.getIntrinsicWidth() + "x" + mutated.getIntrinsicHeight() + ")");
                        return mutated;
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Error loading " + name + ": " + e.getMessage());
            }
            cache.put(key, null);
        }
        return null;
    }

    public Drawable getNfcDrawable() {
        if (nfcRes != null) {
            String key = "nfc:stat_sys_nfc_on";
            if (cache.containsKey(key)) {
                return cache.get(key);
            }
            try {
                int id = nfcRes.getIdentifier("stat_sys_nfc_on", "drawable", PKG_SEC_NFC);
                if (id != 0) {
                    Drawable d = nfcRes.getDrawable(id, nfcContext.getTheme());
                    if (d != null) {
                        Drawable mutated = d.mutate();
                        cache.put(key, mutated);
                        Log.i(TAG, "Loaded stat_sys_nfc_on ("
                                + mutated.getIntrinsicWidth() + "x" + mutated.getIntrinsicHeight() + ")");
                        return mutated;
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Error loading stat_sys_nfc_on: " + e.getMessage());
            }
            cache.put(key, null);
        }
        return getSystemUiDrawable("ic_qs_nfc");
    }

    public Drawable getSignalBarDrawable(int level) {
        int clamped = Math.max(0, Math.min(4, level));
        return getSystemUiDrawable("stat_sys_signal_" + clamped);
    }

    public Drawable getDataActivityDrawable(boolean downActive, boolean upActive) {
        if (downActive && upActive) {
            return getSystemUiDrawable("stat_sys_data_inout");
        } else if (downActive) {
            return getSystemUiDrawable("stat_sys_data_in");
        } else if (upActive) {
            return getSystemUiDrawable("stat_sys_data_out");
        } else {
            return getSystemUiDrawable("stat_sys_data_no_inout");
        }
    }

    public Drawable getWifiSignalDrawable() {
        return getSystemUiDrawable("stat_sys_wifi_signal_4");
    }

    public Drawable getWifiActivityDrawable() {
        return getSystemUiDrawable("stat_sys_wifi_signal_no_inout");
    }

    public Drawable getRingerDrawable(boolean isSilent) {
        if (isSilent) {
            return getSystemUiDrawable("sec_stat_sys_ringer_silent", "stat_sys_ringer_silent");
        } else {
            return getSystemUiDrawable("sec_stat_sys_ringer_vibrate", "stat_sys_ringer_vibrate");
        }
    }

    public Drawable getPowerSaverDrawable() {
        return getSystemUiDrawable("stat_sys_power_saver");
    }

    public Drawable getBluetoothDrawable(boolean connected) {
        if (connected) {
            return getSystemUiDrawable(
                    "sec_stat_sys_data_bluetooth_connected",
                    "stat_sys_data_bluetooth_connected",
                    "sec_stat_sys_data_bluetooth");
        }
        return getSystemUiDrawable("sec_stat_sys_data_bluetooth", "stat_sys_data_bluetooth");
    }
}
