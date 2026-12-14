package com.s24fe.signalbar.model;

import android.content.Context;
import android.content.SharedPreferences;

public final class SignalPrefs {
    public static final String PREF_NAME = "signal_bar_s24fe_prefs";

    private SignalPrefs() {}

    public static SignalConfig load(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        SignalConfig c = new SignalConfig();
        c.active = sp.getBoolean("active", false);
        c.networkType = SignalConfig.NetworkType.fromName(sp.getString("network_type_v3", "FIVE_G"));
        c.signalMode = SignalConfig.SignalMode.fromName(sp.getString("signal_mode", "FIXED"));
        c.fixedLevel = clampInt(sp.getInt("fixed_level", 4), 1, 4);
        c.autoRange = SignalConfig.AutoRange.fromName(sp.getString("auto_range", "HIGH"));
        c.autoSpeed = SignalConfig.AutoSpeed.fromName(sp.getString("auto_speed", "NORMAL"));
        c.iconTint = SignalConfig.IconTint.fromName(sp.getString("icon_tint", "AUTO"));
        c.hideOriginalIcons = sp.getBoolean("hide_original_icons", true);
        c.hideCarrierText = sp.getBoolean("hide_carrier_text", true);
        c.showDataArrows = sp.getBoolean("show_data_arrows", true);
        c.scalePercent = clampInt(
                sp.getInt("scale_percent_v3", SignalConfig.DEFAULT_SCALE_PERCENT), 70, 140);
        c.offsetRightDeltaDp = clampInt(
                sp.getInt("offset_right_delta_dp_v3", SignalConfig.DEFAULT_OFFSET_RIGHT_DELTA_DP), -40, 40);
        c.offsetTopPx = clampInt(
                sp.getInt("offset_top_px_v3", SignalConfig.DEFAULT_OFFSET_TOP_PX), -30, 30);
        return c;
    }

    public static void save(Context context, SignalConfig c) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean("active", c.active)
                .putString("network_type_v3", c.networkType.name())
                .putString("signal_mode", c.signalMode.name())
                .putInt("fixed_level", clampInt(c.fixedLevel, 1, 4))
                .putString("auto_range", c.autoRange.name())
                .putString("auto_speed", c.autoSpeed.name())
                .putString("icon_tint", c.iconTint.name())
                .putBoolean("hide_original_icons", c.hideOriginalIcons)
                .putBoolean("hide_carrier_text", c.hideCarrierText)
                .putBoolean("show_data_arrows", c.showDataArrows)
                .putInt("scale_percent_v3", clampInt(c.scalePercent, 70, 140))
                .putInt("offset_right_delta_dp_v3", clampInt(c.offsetRightDeltaDp, -40, 40))
                .putInt("offset_top_px_v3", clampInt(c.offsetTopPx, -30, 30))
                .apply();
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
