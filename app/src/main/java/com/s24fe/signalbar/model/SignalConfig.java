package com.s24fe.signalbar.model;

public class SignalConfig {
    public enum NetworkType {
        FIVE_G("5G", "5G", "stat_sys_data_connected_5g"),
        FIVE_G_AVAIL("5G", "5G 외곽", "stat_sys_data_connected_5g_available"),
        LTE("LTE", "LTE", "stat_sys_data_connected_lte"),
        LTE_PLUS("LTE+", "LTE+", "stat_sys_data_connected_lte_plus");

        public final String label;
        public final String chipLabel;
        public final String sysUiDrawableName;

        NetworkType(String label, String chipLabel, String sysUiDrawableName) {
            this.label = label;
            this.chipLabel = chipLabel;
            this.sysUiDrawableName = sysUiDrawableName;
        }

        public static NetworkType fromName(String name) {
            if (name != null) {
                for (NetworkType t : values()) {
                    if (t.name().equals(name)) return t;
                }
            }
            return FIVE_G;
        }
    }

    public enum SignalMode {
        FIXED("고정"),
        AUTO("자동 변동");

        public final String label;
        SignalMode(String label) { this.label = label; }

        public static SignalMode fromName(String name) {
            if (name != null) {
                for (SignalMode m : values()) {
                    if (m.name().equals(name)) return m;
                }
            }
            return FIXED;
        }
    }

    public enum AutoRange {
        HIGH("3~4칸", 3, 4),
        MEDIUM("2~4칸", 2, 4),
        FULL("1~4칸", 1, 4);

        public final String label;
        public final int minLevel;
        public final int maxLevel;

        AutoRange(String label, int minLevel, int maxLevel) {
            this.label = label;
            this.minLevel = minLevel;
            this.maxLevel = maxLevel;
        }

        public static AutoRange fromName(String name) {
            if (name != null) {
                for (AutoRange r : values()) {
                    if (r.name().equals(name)) return r;
                }
            }
            return HIGH;
        }
    }

    public enum AutoSpeed {
        SLOW("느리게", 6000L, 12000L),
        NORMAL("보통", 3000L, 7000L),
        FAST("빠르게", 1200L, 3000L);

        public final String label;
        public final long minDelayMs;
        public final long maxDelayMs;

        AutoSpeed(String label, long minDelayMs, long maxDelayMs) {
            this.label = label;
            this.minDelayMs = minDelayMs;
            this.maxDelayMs = maxDelayMs;
        }

        public static AutoSpeed fromName(String name) {
            if (name != null) {
                for (AutoSpeed s : values()) {
                    if (s.name().equals(name)) return s;
                }
            }
            return NORMAL;
        }
    }

    public enum IconTint {
        AUTO("자동 감지"),
        LIGHT("흰색 고정"),
        DARK("검정 고정");

        public final String label;
        IconTint(String label) { this.label = label; }

        public static IconTint fromName(String name) {
            if (name != null) {
                for (IconTint t : values()) {
                    if (t.name().equals(name)) return t;
                }
            }
            return AUTO;
        }
    }

    // 100% = exact native Samsung SystemUI vector drawable size (39px slot height on S24 FE)
    public static final int DEFAULT_SCALE_PERCENT = 100;
    public static final int DEFAULT_OFFSET_RIGHT_DELTA_DP = 0;
    public static final int DEFAULT_OFFSET_TOP_PX = 0;

    public boolean active = false;
    public NetworkType networkType = NetworkType.FIVE_G;
    public SignalMode signalMode = SignalMode.FIXED;
    public int fixedLevel = 4;
    public AutoRange autoRange = AutoRange.HIGH;
    public AutoSpeed autoSpeed = AutoSpeed.NORMAL;
    public IconTint iconTint = IconTint.AUTO;
    public boolean hideOriginalIcons = true;
    public boolean hideCarrierText = true;
    public boolean showDataArrows = true;
    public int scalePercent = DEFAULT_SCALE_PERCENT;
    public int offsetRightDeltaDp = DEFAULT_OFFSET_RIGHT_DELTA_DP;
    public int offsetTopPx = DEFAULT_OFFSET_TOP_PX;
}
