package com.s24fe.signalbar.engine;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.PowerManager;
import android.provider.Settings;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class SystemIconHelper {
    private static final String KEY_ICON_BLACKLIST = "icon_blacklist";

    // Also manage bluetooth/nfc/alarm_clock so they never shift right into our overlay in Quick Panel
    private static final List<String> MANAGED_ICON_SLOTS = Arrays.asList(
            "mobile",
            "mobile2",
            "stacked_mobile",
            "no_calling",
            "wifi",
            "mute",
            "volume",
            "power_saver",
            "bluetooth",
            "bluetooth_connected",
            "nfc",
            "alarm_clock"
    );

    private static final List<String> MANAGED_CARRIER_SLOTS = Arrays.asList(
            "slimindicator_lock_carrier",
            "slimindicator_home_carrier",
            "slimindicator_panel_carrier"
    );

    private SystemIconHelper() {}

    public static boolean hasWriteSecureSettings(Context context) {
        return context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean isIgnoringBatteryOptimizations(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    public static boolean applyBlacklist(Context context, boolean hideIcons, boolean hideCarrier) {
        if (!hasWriteSecureSettings(context)) {
            return false;
        }
        try {
            String raw = Settings.Secure.getString(context.getContentResolver(), KEY_ICON_BLACKLIST);
            Set<String> items = new LinkedHashSet<>();
            if (raw != null && !raw.isEmpty()) {
                for (String token : raw.split(",")) {
                    String t = token.trim();
                    if (!t.isEmpty()) {
                        items.add(t);
                    }
                }
            }

            if (hideIcons) {
                items.addAll(MANAGED_ICON_SLOTS);
            } else {
                items.removeAll(MANAGED_ICON_SLOTS);
            }

            if (hideCarrier) {
                items.addAll(MANAGED_CARRIER_SLOTS);
            } else {
                items.removeAll(MANAGED_CARRIER_SLOTS);
            }

            StringBuilder sb = new StringBuilder();
            boolean first = true;
            for (String item : items) {
                if (!first) sb.append(',');
                sb.append(item);
                first = false;
            }
            Settings.Secure.putString(context.getContentResolver(), KEY_ICON_BLACKLIST, sb.toString());
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
