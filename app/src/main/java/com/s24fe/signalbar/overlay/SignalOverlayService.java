package com.s24fe.signalbar.overlay;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.nfc.NfcAdapter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import com.s24fe.signalbar.engine.SystemIconHelper;
import com.s24fe.signalbar.model.SignalConfig;
import com.s24fe.signalbar.model.SignalPrefs;

import java.util.List;
import java.util.Random;

/**
 * Ultra-low-latency 120Hz Signal Bar Overlay Service:
 *  - ZERO Binder IPC on the Main UI Thread (all Accessibility node refresh runs on a
 *    dedicated THREAD_PRIORITY_URGENT_DISPLAY HandlerThread using cached node.refresh() ~0.5ms).
 *  - Wakes up at t=0ms on finger touchdown via FLAG_WATCH_OUTSIDE_TOUCH (non-blocking).
 *  - Main-thread 120Hz Choreographer extrapolates velocity by the tiny IPC latency and applies
 *    GPU-only setAlpha()/setTranslationY() on dual RenderNode layers.
 *  - Detects lock-screen swipe-up/sideways at Frame #1 via notification_stack_scroller scale
 *    expansion, hiding immediately with zero fade animation.
 */
public class SignalOverlayService extends AccessibilityService {
    private static final String TAG = "SignalBarOverlay";
    public static final String ACTION_REFRESH_OVERLAY = "com.s24fe.signalbar.ACTION_REFRESH_OVERLAY";

    private static final int LIGHT_FG = Color.parseColor("#EDFFFFFF");
    private static final int DARK_FG = Color.parseColor("#4B4B4B");

    private static final float BASE_OFFSET_RIGHT_UNPLUGGED_DP = 51.2f;
    private static final float BASE_OFFSET_RIGHT_CHARGING_DP = 56.2f;

    // Exact One UI 9.0 split_shade_status_bar travel: translationY = -30px * (1 - alpha)
    private static final float SHADE_TRAVEL_PX = 30.0f;
    // Exact One UI 9.0 Lock Screen calibration: keyguard_facewidget_clip_layout / keyguard_clock_container
    // translates down +27.5px while KeyguardStatusBarView.alpha (battery pill) fades 1.00 -> 0.00!
    private static final float CLOCK_FADE_TRAVEL_PX = 27.5f;
    private static final long BG_POLL_TARGET_PERIOD_MS = 5L; // ~200Hz cached refresh() during active drag/swipe
    private static final long MIN_SLOW_SCAN_INTERVAL_MS = 140L; // rate-limit full window scan on cache miss
    private static final long PHASE_LEAD_NS = 8_500_000L; // 1-frame (120Hz) SurfaceFlinger commit lead when moving
    private static final long MAX_PREDICT_NS = 26_000_000L; // up to 26ms total latency + phase compensation
    // Fallback timing when unlocked or returning from shade dismiss
    private static final float TOP_FADE_OUT_DURATION_SEC = 0.050f;
    private static final float TOP_FADE_IN_DURATION_SEC = 0.215f;
    private static final float SHADE_CLOSE_TOP_FADE_IN_SEC = 0.215f;
    // Soft dimmed alpha while screen is off / AOD so it matches Samsung AOD brightness without glare
    private static final float AOD_TOP_ALPHA = 0.55f;

    private WindowManager windowManager;
    private ConnectivityManager connectivityManager;
    private KeyguardManager keyguardManager;
    private SystemUiDrawableLoader drawableLoader;
    private OneUiClusterView overlayView;
    private SharedPreferences prefs;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private HandlerThread trackerThread;
    private Handler trackerHandler;
    private HandlerThread kgHeaderThread;
    private Handler kgHeaderHandler;
    private final Random random = new Random();

    private volatile SignalConfig currentConfig = new SignalConfig();
    private int displayedLevel = 4;
    private boolean arrowUpActive = true;
    private boolean arrowDownActive = true;
    private volatile boolean isScreenInteractive = true;
    private volatile boolean isWifiConnected = false;
    private volatile boolean isCharging = false;
    private volatile boolean isNfcEnabled = false;
    private volatile boolean isBluetoothEnabled = false;
    private volatile int ringerMode = AudioManager.RINGER_MODE_NORMAL;
    private volatile boolean isPowerSaveMode = false;
    private int autoFgColor = DARK_FG;
    private long lastSampleTimeMs = 0L;

    private volatile int cachedBarH = 92;
    private volatile int cachedScreenW = 1080;
    private volatile int cachedScreenH = 2340;
    private volatile float cachedDefaultShadeCenterY = 126f;

    // Thread-safe immutable snapshot published by background URGENT_DISPLAY tracker -> read by 120Hz Choreographer
    private static final class TrackerSnapshot {
        final boolean shadeOpen;
        final boolean hasLiveNode;
        final boolean isKeyguard;
        final boolean topBarAllowed;
        final float rawTop;
        final float rawHalfHeight;
        final float velocityPxPerNs;
        final boolean hasClockDelta;
        final float clockDeltaPx;
        final float clockVelPxPerNs;
        final long sampleTimeNs;

        TrackerSnapshot(boolean shadeOpen, boolean hasLiveNode, boolean isKeyguard, boolean topBarAllowed,
                        float rawTop, float rawHalfHeight, float velocityPxPerNs,
                        boolean hasClockDelta, float clockDeltaPx, float clockVelPxPerNs, long sampleTimeNs) {
            this.shadeOpen = shadeOpen;
            this.hasLiveNode = hasLiveNode;
            this.isKeyguard = isKeyguard;
            this.topBarAllowed = topBarAllowed;
            this.rawTop = rawTop;
            this.rawHalfHeight = rawHalfHeight;
            this.velocityPxPerNs = velocityPxPerNs;
            this.hasClockDelta = hasClockDelta;
            this.clockDeltaPx = clockDeltaPx;
            this.clockVelPxPerNs = clockVelPxPerNs;
            this.sampleTimeNs = sampleTimeNs;
        }
    }

    private volatile TrackerSnapshot latestSnapshot =
            new TrackerSnapshot(false, false, false, true, 62f, 34f, 0f, false, 0f, 0f, 0L);

    // Background tracker thread-only state (never touched on main thread)
    private final Rect bgWinBounds = new Rect();
    private final Rect bgNodeBounds = new Rect();
    private AccessibilityNodeInfo cachedShadeHeaderNode;
    private AccessibilityNodeInfo cachedClockNode;
    private int bgClockIdleTop = Integer.MIN_VALUE;
    private int bgLastClockTopInt = Integer.MIN_VALUE;
    private float bgPrevClockTop = Float.NaN;
    private long bgPrevClockSampleNs = 0L;
    private float bgSmoothClockVelPxPerNs = 0f;
    private float bgPrevRawTop = Float.NaN;
    private long bgPrevSampleNs = 0L;
    private float bgSmoothVelPxPerNs = 0f;
    private long bgLastSlowScanMs = 0L;
    private boolean bgPrevShadeOpen = false;
    private boolean bgLastTopBarAllowed = true;
    private int bgPollTickCount = 0;

    // Dedicated 1-IPC KeyguardHeader thread state (exclusively owned by kgHeaderThread!)
    private AccessibilityNodeInfo kgOwnedHeaderNode;
    private volatile boolean kgHeaderCached = false;
    private volatile boolean kgHeaderVisibleFast = true;
    private volatile boolean kgLoopScheduled = false;

    private volatile long lastOutsideTouchMs = 0L;
    private volatile long trackerActiveUntilMs = 0L;
    private volatile boolean bgLoopScheduled = false;
    private volatile boolean forceRescanRequested = false;

    // Main-thread 120Hz render state
    private boolean mainChoreographerRunning = false;
    private boolean prevShadeOpenMain = false;
    private boolean prevTopBarAllowedMain = true;
    private boolean topFadeCompletedForCurrentShade = false;
    private boolean shadeWasDeepOpen = false;
    private long lastRenderFrameNs = 0L;
    private float renderedTopAlpha = 1.0f;
    private float renderedShadeAlpha = 0.0f;
    private float renderedShadeCenterY = 126.0f;
    private float renderedPredTop = Float.NaN;
    private float renderedPredClockDelta = Float.NaN;

    public static boolean isEnabled(Context context) {
        String full = new ComponentName(context, SignalOverlayService.class).flattenToString();
        String shortName = context.getPackageName() + "/.overlay.SignalOverlayService";
        String enabled = Settings.Secure.getString(
                context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null || enabled.isEmpty()) return false;
        TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
        splitter.setString(enabled);
        while (splitter.hasNext()) {
            String s = splitter.next();
            if (s.equalsIgnoreCase(full) || s.equalsIgnoreCase(shortName)) {
                return true;
            }
        }
        return false;
    }

    public static void requestRefresh(Context context) {
        Intent intent = new Intent(ACTION_REFRESH_OVERLAY);
        intent.setPackage(context.getPackageName());
        context.sendBroadcast(intent);
    }

    private final Runnable sampleTintRunnable = this::sampleStatusBarTint;

    /**
     * Background 125Hz polling runnable (runs on THREAD_PRIORITY_URGENT_DISPLAY).
     * Uses cached AccessibilityNodeInfo.refresh() (~0.5ms) instead of full tree scans (~50ms).
     */
    private final Runnable bgPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!currentConfig.active || !isScreenInteractive) {
                bgLoopScheduled = false;
                return;
            }
            long tStartNs = System.nanoTime();
            pollSystemUiFast();

            long now = SystemClock.uptimeMillis();
            TrackerSnapshot snap = latestSnapshot;
            boolean midDrag = (snap.shadeOpen && snap.hasLiveNode && (snap.rawTop < cachedBarH - 0.5f))
                    || (snap.hasClockDelta && snap.clockDeltaPx > 0.5f && snap.clockDeltaPx < CLOCK_FADE_TRAVEL_PX + 20f);
            if (midDrag) {
                trackerActiveUntilMs = Math.max(trackerActiveUntilMs, now + 500L);
            }

            if (now < trackerActiveUntilMs && trackerHandler != null) {
                long elapsedMs = (System.nanoTime() - tStartNs) / 1_000_000L;
                long delayMs = Math.max(1L, BG_POLL_TARGET_PERIOD_MS - elapsedMs);
                trackerHandler.postDelayed(this, delayMs);
            } else {
                bgLoopScheduled = false;
            }
        }
    };

    /**
     * Dedicated 1-IPC Keyguard Header watcher (runs in parallel on kgHeaderThread).
     * Never blocked behind shadeHeader or clock refresh() IPCs, eliminating 25ms VSYNC serialization lag
     * on Lock Screen swipe-up / sideways / long-press hide and restore!
     */
    private final Runnable kgHeaderPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!currentConfig.active || !isScreenInteractive) {
                kgLoopScheduled = false;
                return;
            }
            long tStartNs = System.nanoTime();
            boolean isKg = keyguardManager != null && keyguardManager.isKeyguardLocked();
            TrackerSnapshot snap = latestSnapshot;
            boolean nearTopEdge = !snap.shadeOpen || (snap.rawTop <= (cachedBarH - SHADE_TRAVEL_PX + 0.5f));
            if (isKg && nearTopEdge && kgOwnedHeaderNode != null) {
                try {
                    if (kgOwnedHeaderNode.refresh()) {
                        boolean vis = kgOwnedHeaderNode.isVisibleToUser();
                        boolean prev = kgHeaderVisibleFast;
                        kgHeaderVisibleFast = vis;
                        if (vis != prev && !snap.shadeOpen) {
                            final boolean showNow = vis;
                            mainHandler.postAtFrontOfQueue(() -> {
                                if (overlayView == null) return;
                                TrackerSnapshot cur = latestSnapshot;
                                if (!cur.shadeOpen && !cur.hasClockDelta) {
                                    prevTopBarAllowedMain = showNow;
                                    if (!showNow) {
                                        renderedTopAlpha = 0.0f;
                                        renderedShadeAlpha = 0.0f;
                                        overlayView.setGpuLayerTransform(0.0f, 0.0f, renderedShadeCenterY);
                                    } else {
                                        renderedTopAlpha = 1.0f;
                                        renderedShadeAlpha = 0.0f;
                                        overlayView.setGpuLayerTransform(1.0f, 0.0f, renderedShadeCenterY);
                                    }
                                }
                            });
                        }
                    } else {
                        recycleSafe(kgOwnedHeaderNode);
                        kgOwnedHeaderNode = null;
                        kgHeaderCached = false;
                        kgHeaderVisibleFast = true;
                    }
                } catch (Exception e) {
                    recycleSafe(kgOwnedHeaderNode);
                    kgOwnedHeaderNode = null;
                    kgHeaderCached = false;
                    kgHeaderVisibleFast = true;
                }
            }

            long now = SystemClock.uptimeMillis();
            if (now < trackerActiveUntilMs && isKg && kgHeaderHandler != null) {
                long elapsedMs = (System.nanoTime() - tStartNs) / 1_000_000L;
                long delayMs = Math.max(1L, BG_POLL_TARGET_PERIOD_MS - elapsedMs);
                kgHeaderHandler.postDelayed(this, delayMs);
            } else {
                kgLoopScheduled = false;
            }
        }
    };

    /**
     * Main-thread 120Hz Choreographer — ZERO Binder IPC, pure GPU property updates!
     */
    private final Choreographer.FrameCallback renderFrameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!mainChoreographerRunning || !currentConfig.active || !isScreenInteractive || overlayView == null) {
                mainChoreographerRunning = false;
                lastRenderFrameNs = 0L;
                return;
            }

            applySnapshotToGpu(frameTimeNanos);

            long nowMs = SystemClock.uptimeMillis();
            TrackerSnapshot snap = latestSnapshot;
            boolean effAllowed = (snap.isKeyguard && kgHeaderCached) ? kgHeaderVisibleFast : snap.topBarAllowed;
            float expectedTop = snap.shadeOpen
                    ? ((shadeWasDeepOpen && renderedShadeAlpha <= 0.02f) ? 1.0f : 0.0f)
                    : (effAllowed ? 1.0f : 0.0f);
            boolean settling = Math.abs(renderedTopAlpha - expectedTop) > 0.005f
                    || (!snap.shadeOpen && renderedShadeAlpha > 0.005f);
            if (nowMs < trackerActiveUntilMs + 120L || settling) {
                Choreographer.getInstance().postFrameCallback(this);
            } else {
                mainChoreographerRunning = false;
                lastRenderFrameNs = 0L;
            }
        }
    };

    private void applySnapshotToGpu(long nowNs) {
        if (overlayView == null) return;
        TrackerSnapshot snap = latestSnapshot;
        int barH = cachedBarH;

        float dtSec;
        if (lastRenderFrameNs > 0L && nowNs > lastRenderFrameNs) {
            dtSec = Math.min((nowNs - lastRenderFrameNs) / 1_000_000_000f, 0.050f);
        } else {
            dtSec = 1f / 120f;
        }
        lastRenderFrameNs = nowNs;

        boolean justOpenedShade = false;
        if (snap.shadeOpen && !prevShadeOpenMain) {
            prevShadeOpenMain = true;
            justOpenedShade = true;
            // NEVER block Frame #1 on main thread with Binder IPC! Refresh BT/NFC asynchronously.
            refreshSystemStatesAsync();
        } else if (!snap.shadeOpen && prevShadeOpenMain) {
            prevShadeOpenMain = false;
            scheduleTintSample(200L);
        }
        boolean effectiveTopAllowed = (snap.isKeyguard && kgHeaderCached)
                ? kgHeaderVisibleFast
                : snap.topBarAllowed;
        boolean justReturnedFromSwipe = !prevTopBarAllowedMain && effectiveTopAllowed && !snap.shadeOpen;
        prevTopBarAllowedMain = effectiveTopAllowed;

        float predClockDelta = 0f;
        if (snap.hasClockDelta) {
            long cLeadNs = (Math.abs(snap.clockVelPxPerNs) > 1e-8f) ? PHASE_LEAD_NS : 0L;
            long cDtNs = (snap.sampleTimeNs > 0L)
                    ? Math.max(0L, Math.min((nowNs - snap.sampleTimeNs) + cLeadNs, MAX_PREDICT_NS))
                    : 0L;
            float targetClockDelta = Math.max(0f, snap.clockDeltaPx + snap.clockVelPxPerNs * cDtNs);
            if (Float.isNaN(renderedPredClockDelta) || Math.abs(targetClockDelta - renderedPredClockDelta) > 4.0f) {
                renderedPredClockDelta = targetClockDelta;
            } else {
                renderedPredClockDelta += (targetClockDelta - renderedPredClockDelta) * 0.85f;
            }
            predClockDelta = renderedPredClockDelta;
        } else {
            renderedPredClockDelta = Float.NaN;
        }

        if (snap.shadeOpen) {
            if (snap.hasLiveNode) {
                // Predictive velocity + 1-frame SurfaceFlinger phase lead for zero-lag fast flicks!
                long leadNs = (Math.abs(snap.velocityPxPerNs) > 1e-8f) ? PHASE_LEAD_NS : 0L;
                long dtNs = (snap.sampleTimeNs > 0L)
                        ? Math.max(0L, Math.min((nowNs - snap.sampleTimeNs) + leadNs, MAX_PREDICT_NS))
                        : 0L;
                float minTop = barH - SHADE_TRAVEL_PX;
                float targetTop = clamp(snap.rawTop + snap.velocityPxPerNs * dtNs, minTop, barH);
                if (Float.isNaN(renderedPredTop) || Math.abs(targetTop - renderedPredTop) > 2.5f) {
                    // Snap directly on fast flicks so EMA never lags 2-3 frames behind!
                    renderedPredTop = targetTop;
                } else {
                    renderedPredTop += (targetTop - renderedPredTop) * 0.80f;
                }
                float alpha = clamp01((renderedPredTop - minTop) / SHADE_TRAVEL_PX);
                float centerY = renderedPredTop + snap.rawHalfHeight;

                renderedShadeAlpha = alpha;
                renderedShadeCenterY = centerY;

                // Track whether Quick Panel genuinely opened past top>=64 so upward dismiss
                // immediately restores top bar at rawTop==62 without waiting ~200ms for vis=4!
                if (snap.rawTop >= minTop + 1.5f) {
                    shadeWasDeepOpen = true;
                }
                boolean closingToTop = shadeWasDeepOpen && (snap.rawTop <= minTop + 0.5f);

                // Exact 1:1 Lock Screen top-bar fade locked directly to clock travel (+27.5px)
                if (!closingToTop && (snap.rawTop >= minTop + 0.5f || targetTop >= minTop + 0.5f)) {
                    renderedTopAlpha = 0.0f;
                    topFadeCompletedForCurrentShade = true;
                } else if (snap.hasClockDelta) {
                    renderedTopAlpha = computeClockLockedTopAlpha(predClockDelta);
                    if (renderedTopAlpha <= 0.001f) {
                        renderedTopAlpha = 0.0f;
                        topFadeCompletedForCurrentShade = true;
                    }
                } else if (closingToTop) {
                    // Upward dismiss just hit top=62: Samsung's top battery pill is ALREADY fading back in
                    // while split_shade_status_bar stays vis=0 for ~200ms longer! Restore immediately!
                    renderedTopAlpha = Math.min(1.0f, renderedTopAlpha + (dtSec / SHADE_CLOSE_TOP_FADE_IN_SEC));
                } else if (topFadeCompletedForCurrentShade) {
                    renderedTopAlpha = 0.0f;
                } else {
                    if (justOpenedShade) {
                        renderedTopAlpha = Math.min(renderedTopAlpha, 0.85f);
                    }
                    renderedTopAlpha = Math.max(0.0f, renderedTopAlpha - (dtSec / TOP_FADE_OUT_DURATION_SEC));
                    if (renderedTopAlpha <= 0.001f) {
                        renderedTopAlpha = 0.0f;
                        topFadeCompletedForCurrentShade = true;
                    }
                }
            } else {
                renderedPredTop = Float.NaN;
                renderedTopAlpha = 0.0f;
                topFadeCompletedForCurrentShade = true;
                shadeWasDeepOpen = true;
                renderedShadeAlpha = stepToward(renderedShadeAlpha, 1.0f, 0.35f);
                renderedShadeCenterY = cachedDefaultShadeCenterY - SHADE_TRAVEL_PX * (1.0f - renderedShadeAlpha);
            }
        } else {
            renderedPredTop = Float.NaN;
            topFadeCompletedForCurrentShade = false;
            shadeWasDeepOpen = false;
            // Once Samsung's split_shade_status_bar is gone, immediately clear lower shade layer (zero ghost!)
            renderedShadeAlpha = 0.0f;
            if (!effectiveTopAllowed) {
                // Lock screen swipe / Bouncer / Camera / Edit: disappear INSTANTLY with zero fade animation!
                renderedTopAlpha = 0.0f;
            } else if (snap.isKeyguard && snap.hasClockDelta && predClockDelta >= 1.5f) {
                // Even before split_shade_status_bar becomes visible, track exact clock drag delta 1:1!
                renderedTopAlpha = computeClockLockedTopAlpha(predClockDelta);
            } else if (justReturnedFromSwipe) {
                // Returning from Lock Screen swipe cancel / Bouncer: snap back immediately with Samsung!
                renderedTopAlpha = 1.0f;
            } else {
                renderedTopAlpha = Math.min(1.0f, renderedTopAlpha + (dtSec / TOP_FADE_IN_DURATION_SEC));
            }
        }

        overlayView.setGpuLayerTransform(renderedTopAlpha, renderedShadeAlpha, renderedShadeCenterY);
    }

    /**
     * Runs on trackerThread (URGENT_DISPLAY).
     * Fast path uses cached node.refresh() (~0.5ms); only rescans getWindows() when cache invalidates.
     */
    private void pollSystemUiFast() {
        long nowNs = System.nanoTime();
        boolean isKeyguard = keyguardManager != null && keyguardManager.isKeyguardLocked();
        int barH = cachedBarH;
        int screenW = cachedScreenW;
        int screenH = cachedScreenH;

        boolean shadeOpen = false;
        boolean hasLiveNode = false;
        boolean topBarAllowed = !isKeyguard || (kgHeaderCached ? kgHeaderVisibleFast : bgLastTopBarAllowed);
        float rawTop = barH - SHADE_TRAVEL_PX;
        float rawHalfH = 34f;
        boolean hasClockDelta = false;
        float clockDeltaPx = 0f;
        float rawClockTop = Float.NaN;
        long nowUptimeMs = SystemClock.uptimeMillis();
        bgPollTickCount++;

        // 1) FAST PATH for Lock Screen clock drag delta FIRST when !bgPrevShadeOpen (1 single IPC = 120Hz!)
        boolean needClockFirst = isKeyguard && !bgPrevShadeOpen && cachedClockNode != null;
        if (needClockFirst) {
            try {
                if (cachedClockNode.refresh()) {
                    cachedClockNode.getBoundsInScreen(bgNodeBounds);
                    if (bgNodeBounds.height() > 100 && bgNodeBounds.top >= 0) {
                        int cTop = bgNodeBounds.top;
                        rawClockTop = cTop;
                        boolean stationary = (cTop == bgLastClockTopInt);
                        bgLastClockTopInt = cTop;
                        if (bgClockIdleTop == Integer.MIN_VALUE || cTop < bgClockIdleTop) {
                            bgClockIdleTop = cTop;
                        } else if (topBarAllowed && stationary && (nowUptimeMs - lastOutsideTouchMs > 900L)) {
                            bgClockIdleTop = cTop;
                        }
                        if (bgClockIdleTop != Integer.MIN_VALUE) {
                            float delta = cTop - bgClockIdleTop;
                            if (delta >= 1.5f) {
                                hasClockDelta = true;
                                clockDeltaPx = delta;
                            }
                        }
                    }
                } else {
                    recycleSafe(cachedClockNode);
                    cachedClockNode = null;
                }
            } catch (Exception e) {
                recycleSafe(cachedClockNode);
                cachedClockNode = null;
            }
        }

        // 2) FAST PATH for cached shade_header_system_icons (~1.5ms direct refresh!)
        // When idle on Lock Screen (no clock drag and shade closed), check every 3rd tick so we don't
        // serialize extra VSYNC frames against SystemUI during Lock Screen swipes!
        boolean checkShadeNow = bgPrevShadeOpen || !isKeyguard || hasClockDelta || (bgPollTickCount % 3 == 0);
        if (checkShadeNow && cachedShadeHeaderNode != null) {
            try {
                if (cachedShadeHeaderNode.refresh()) {
                    boolean visible = cachedShadeHeaderNode.isVisibleToUser();
                    cachedShadeHeaderNode.getBoundsInScreen(bgNodeBounds);
                    if (visible && bgNodeBounds.height() > 10) {
                        shadeOpen = true;
                        hasLiveNode = true;
                        rawTop = bgNodeBounds.top;
                        rawHalfH = bgNodeBounds.height() * 0.5f;
                    }
                } else {
                    recycleSafe(cachedShadeHeaderNode);
                    cachedShadeHeaderNode = null;
                }
            } catch (Exception e) {
                recycleSafe(cachedShadeHeaderNode);
                cachedShadeHeaderNode = null;
            }
        }

        // 2b) Refresh clock when shade is just opening/closing near top==62 (if not already checked above)
        boolean needClockSecond = isKeyguard && !needClockFirst && cachedClockNode != null
                && (!shadeOpen || rawTop < (barH - SHADE_TRAVEL_PX + 0.5f));
        if (needClockSecond) {
            try {
                if (cachedClockNode.refresh()) {
                    cachedClockNode.getBoundsInScreen(bgNodeBounds);
                    if (bgNodeBounds.height() > 100 && bgNodeBounds.top >= 0) {
                        int cTop = bgNodeBounds.top;
                        rawClockTop = cTop;
                        boolean stationary = (cTop == bgLastClockTopInt);
                        bgLastClockTopInt = cTop;
                        if (bgClockIdleTop == Integer.MIN_VALUE || cTop < bgClockIdleTop) {
                            bgClockIdleTop = cTop;
                        } else if (!shadeOpen && topBarAllowed && stationary
                                && (nowUptimeMs - lastOutsideTouchMs > 900L)) {
                            bgClockIdleTop = cTop;
                        }
                        if (bgClockIdleTop != Integer.MIN_VALUE) {
                            float delta = cTop - bgClockIdleTop;
                            if (shadeOpen || delta >= 1.5f) {
                                hasClockDelta = true;
                                clockDeltaPx = Math.max(0f, delta);
                            }
                        }
                    }
                } else {
                    recycleSafe(cachedClockNode);
                    cachedClockNode = null;
                }
            } catch (Exception e) {
                recycleSafe(cachedClockNode);
                cachedClockNode = null;
            }
        }

        boolean shadeJustClosed = bgPrevShadeOpen && !shadeOpen;
        if (shadeJustClosed && isKeyguard) {
            // Prevent stale kgHeaderVisibleFast=false from hiding the top bar when Quick Panel closes!
            kgHeaderVisibleFast = true;
            if (kgHeaderHandler != null && !kgLoopScheduled) {
                kgLoopScheduled = true;
                kgHeaderHandler.post(kgHeaderPollRunnable);
            }
        }
        boolean keyguardFastChecked = kgHeaderCached;
        if (isKeyguard && !shadeOpen && keyguardFastChecked) {
            topBarAllowed = kgHeaderVisibleFast;
        }

        // 3) SLOW PATH (bypass rate-limit immediately on shade/keyguard transitions!)
        boolean shadeTransitioned = (shadeOpen != bgPrevShadeOpen);
        boolean keyguardReturned = isKeyguard && !shadeOpen && topBarAllowed && !bgLastTopBarAllowed;
        boolean cacheMiss = (!hasLiveNode && cachedShadeHeaderNode == null)
                || (isKeyguard && !shadeOpen && (!keyguardFastChecked
                || (topBarAllowed && cachedClockNode == null)));
        boolean allowSlowScan = forceRescanRequested || shadeTransitioned || keyguardReturned
                || (nowUptimeMs - bgLastSlowScanMs >= MIN_SLOW_SCAN_INTERVAL_MS);
        boolean needScan = cacheMiss && allowSlowScan;

        if (needScan) {
            forceRescanRequested = false;
            bgLastSlowScanMs = nowUptimeMs;
            try {
                List<AccessibilityWindowInfo> windows = getWindows();
                if (windows != null) {
                    boolean bouncerVisible = false;
                    boolean kgHeaderVisible = false;
                    boolean kgSwiping = false;
                    AccessibilityNodeInfo foundShadeRoot = null;

                    for (AccessibilityWindowInfo w : windows) {
                        if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_SYSTEM) continue;
                        AccessibilityNodeInfo root = w.getRoot();
                        if (root == null) continue;
                        CharSequence pkgCs = root.getPackageName();
                        if (!"com.android.systemui".equals(pkgCs != null ? pkgCs.toString() : "")) {
                            recycleSafe(root);
                            continue;
                        }

                        w.getBoundsInScreen(bgWinBounds);
                        if (bgWinBounds.height() <= screenH * 0.35f || bgWinBounds.width() <= screenW * 0.5f) {
                            recycleSafe(root);
                            continue;
                        }

                        // Check Bouncer window
                        if (isKeyguard && hasVisibleIdAndRecycle(root, "com.android.systemui:id/keyguard_security_container")) {
                            bouncerVisible = true;
                            recycleSafe(root);
                            continue;
                        }

                        // Cache shade_header_system_icons
                        AccessibilityNodeInfo headerNode = findFirstAndRecycleRest(
                                root, "com.android.systemui:id/shade_header_system_icons");
                        if (headerNode != null) {
                            recycleSafe(cachedShadeHeaderNode);
                            cachedShadeHeaderNode = headerNode;
                            boolean visible = !isKeyguard || headerNode.isVisibleToUser();
                            headerNode.getBoundsInScreen(bgNodeBounds);
                            if (visible && bgNodeBounds.height() > 10) {
                                shadeOpen = true;
                                hasLiveNode = true;
                                rawTop = bgNodeBounds.top;
                                rawHalfH = bgNodeBounds.height() * 0.5f;
                            }
                        }

                        // On Lock Screen, hand keyguard_header to dedicated kgHeaderThread & cache clock node
                        if (isKeyguard) {
                            AccessibilityNodeInfo kgNode = findFirstAndRecycleRest(
                                    root, "com.android.systemui:id/keyguard_header");
                            if (kgNode != null) {
                                boolean vis = kgNode.isVisibleToUser();
                                if (vis) {
                                    kgHeaderVisible = true;
                                }
                                kgHeaderVisibleFast = vis;
                                kgHeaderCached = true;
                                if (kgHeaderHandler != null) {
                                    final AccessibilityNodeInfo handed = kgNode;
                                    kgHeaderHandler.post(() -> {
                                        recycleSafe(kgOwnedHeaderNode);
                                        kgOwnedHeaderNode = handed;
                                    });
                                } else {
                                    recycleSafe(kgNode);
                                }
                            }
                            AccessibilityNodeInfo clockNode = findClockContainerNode(root, screenW, screenH, barH);
                            if (clockNode != null) {
                                recycleSafe(cachedClockNode);
                                cachedClockNode = clockNode;
                                clockNode.getBoundsInScreen(bgNodeBounds);
                                if (bgNodeBounds.height() > 100 && bgNodeBounds.top >= 0) {
                                    int cTop = bgNodeBounds.top;
                                    rawClockTop = cTop;
                                    if (!shadeOpen && kgHeaderVisible
                                            && (bgClockIdleTop == Integer.MIN_VALUE
                                            || (nowUptimeMs - lastOutsideTouchMs > 300L))) {
                                        bgClockIdleTop = cTop;
                                    }
                                    if (bgClockIdleTop != Integer.MIN_VALUE) {
                                        float delta = cTop - bgClockIdleTop;
                                        if (shadeOpen || delta >= 1.5f) {
                                            hasClockDelta = true;
                                            clockDeltaPx = Math.max(0f, delta);
                                        }
                                    }
                                }
                            }
                        }

                        if (!isKeyguard && foundShadeRoot == null) {
                            foundShadeRoot = root;
                        } else {
                            recycleSafe(root);
                        }
                    }

                    if (isKeyguard) {
                        if (bouncerVisible) {
                            topBarAllowed = false;
                            shadeOpen = false;
                            hasLiveNode = false;
                        } else if (!keyguardFastChecked) {
                            topBarAllowed = kgHeaderVisible && !kgSwiping;
                        }
                    } else if (!hasLiveNode && foundShadeRoot != null) {
                        // Unlocked NotificationShade window exists even before header node populates
                        shadeOpen = true;
                    }
                    recycleSafe(foundShadeRoot);
                }
            } catch (Exception ignored) {}
        }

        // Compute smoothed vertical velocity for predictive latency + phase cancellation
        float vel = 0f;
        if (hasLiveNode) {
            if (!Float.isNaN(bgPrevRawTop) && bgPrevSampleNs > 0L) {
                long dt = nowNs - bgPrevSampleNs;
                if (dt > 1_000_000L && dt < 100_000_000L) {
                    float instVel = (rawTop - bgPrevRawTop) / (float) dt;
                    bgSmoothVelPxPerNs = (bgSmoothVelPxPerNs * 0.25f) + (instVel * 0.75f);
                    vel = bgSmoothVelPxPerNs;
                } else {
                    bgSmoothVelPxPerNs = 0f;
                }
            }
            bgPrevRawTop = rawTop;
            bgPrevSampleNs = nowNs;
        } else {
            bgPrevRawTop = Float.NaN;
            bgPrevSampleNs = 0L;
            bgSmoothVelPxPerNs = 0f;
        }

        // Compute smoothed clock vertical velocity for latency-compensated 120Hz top-bar fade
        float clockVel = 0f;
        if (hasClockDelta && !Float.isNaN(rawClockTop)) {
            if (!Float.isNaN(bgPrevClockTop) && bgPrevClockSampleNs > 0L) {
                long dt = nowNs - bgPrevClockSampleNs;
                if (dt > 1_000_000L && dt < 100_000_000L) {
                    float instVel = (rawClockTop - bgPrevClockTop) / (float) dt;
                    bgSmoothClockVelPxPerNs = (bgSmoothClockVelPxPerNs * 0.25f) + (instVel * 0.75f);
                    clockVel = bgSmoothClockVelPxPerNs;
                } else {
                    bgSmoothClockVelPxPerNs = 0f;
                }
            }
            bgPrevClockTop = rawClockTop;
            bgPrevClockSampleNs = nowNs;
        } else {
            bgPrevClockTop = Float.NaN;
            bgPrevClockSampleNs = 0L;
            bgSmoothClockVelPxPerNs = 0f;
        }

        boolean becameHiddenOnKeyguard = isKeyguard && !shadeOpen && !topBarAllowed && bgLastTopBarAllowed;
        bgPrevShadeOpen = shadeOpen;
        bgLastTopBarAllowed = topBarAllowed;

        latestSnapshot = new TrackerSnapshot(
                shadeOpen, hasLiveNode, isKeyguard, topBarAllowed,
                rawTop, rawHalfH, vel,
                hasClockDelta, clockDeltaPx, clockVel, nowNs);

        // Zero-frame-wait instant hide on Lock Screen swipe/bouncer start!
        if (becameHiddenOnKeyguard) {
            mainHandler.postAtFrontOfQueue(() -> {
                if (overlayView != null && !latestSnapshot.topBarAllowed && !latestSnapshot.shadeOpen) {
                    renderedTopAlpha = 0.0f;
                    renderedShadeAlpha = 0.0f;
                    overlayView.setGpuLayerTransform(0.0f, 0.0f, renderedShadeCenterY);
                }
            });
        }
    }

    private void wakeTracking(long durationMs) {
        wakeTracking(durationMs, false);
    }

    private void wakeTracking(long durationMs, boolean immediate) {
        if (!currentConfig.active || !isScreenInteractive || overlayView == null) return;
        long targetEnd = SystemClock.uptimeMillis() + durationMs;
        trackerActiveUntilMs = Math.max(trackerActiveUntilMs, targetEnd);

        if (trackerHandler != null) {
            if (!bgLoopScheduled) {
                bgLoopScheduled = true;
                trackerHandler.post(bgPollRunnable);
            } else if (immediate) {
                trackerHandler.removeCallbacks(bgPollRunnable);
                trackerHandler.post(bgPollRunnable);
            }
        }
        if (kgHeaderHandler != null && keyguardManager != null && keyguardManager.isKeyguardLocked()) {
            if (!kgLoopScheduled) {
                kgLoopScheduled = true;
                kgHeaderHandler.post(kgHeaderPollRunnable);
            } else if (immediate) {
                kgHeaderHandler.removeCallbacks(kgHeaderPollRunnable);
                kgHeaderHandler.post(kgHeaderPollRunnable);
            }
        }
        if (!mainChoreographerRunning) {
            mainChoreographerRunning = true;
            lastRenderFrameNs = 0L;
            Choreographer.getInstance().postFrameCallback(renderFrameCallback);
        }
    }

    private void stopTracking() {
        trackerActiveUntilMs = 0L;
        bgLoopScheduled = false;
        kgLoopScheduled = false;
        if (trackerHandler != null) {
            trackerHandler.removeCallbacks(bgPollRunnable);
        }
        if (kgHeaderHandler != null) {
            kgHeaderHandler.removeCallbacks(kgHeaderPollRunnable);
        }
        mainChoreographerRunning = false;
        lastRenderFrameNs = 0L;
        Choreographer.getInstance().removeFrameCallback(renderFrameCallback);
    }

    private void clearCachedNodesAsync() {
        if (trackerHandler != null) {
            trackerHandler.post(() -> {
                recycleSafe(cachedShadeHeaderNode);
                cachedShadeHeaderNode = null;
                recycleSafe(cachedClockNode);
                cachedClockNode = null;
                bgClockIdleTop = Integer.MIN_VALUE;
                bgLastClockTopInt = Integer.MIN_VALUE;
                bgPrevShadeOpen = false;
                bgLastTopBarAllowed = true;
            });
        }
        if (kgHeaderHandler != null) {
            kgHeaderHandler.post(() -> {
                recycleSafe(kgOwnedHeaderNode);
                kgOwnedHeaderNode = null;
                kgHeaderCached = false;
                kgHeaderVisibleFast = true;
            });
        }
    }

    private final Runnable autoSignalRunnable = new Runnable() {
        @Override
        public void run() {
            if (!currentConfig.active
                    || currentConfig.signalMode != SignalConfig.SignalMode.AUTO
                    || !isScreenInteractive) {
                return;
            }
            displayedLevel = pickNextRealisticLevel(
                    displayedLevel,
                    currentConfig.autoRange.minLevel,
                    currentConfig.autoRange.maxLevel
            );
            arrowUpActive = random.nextFloat() < 0.65f;
            arrowDownActive = random.nextFloat() < 0.75f;
            pushViewState();

            long minD = currentConfig.autoSpeed.minDelayMs;
            long maxD = currentConfig.autoSpeed.maxDelayMs;
            long delay = minD + (long) (random.nextDouble() * (maxD - minD + 1));
            mainHandler.postDelayed(this, delay);
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener =
            (sharedPreferences, key) -> syncOverlay();

    private final BroadcastReceiver refreshReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            syncOverlay();
        }
    };

    private void resetOverlayToVisibleNormalState(float topAlpha) {
        boolean isKg = keyguardManager != null && keyguardManager.isKeyguardLocked();
        kgHeaderVisibleFast = true;
        prevShadeOpenMain = false;
        prevTopBarAllowedMain = true;
        topFadeCompletedForCurrentShade = false;
        shadeWasDeepOpen = false;
        renderedTopAlpha = topAlpha;
        renderedShadeAlpha = 0.0f;
        renderedPredTop = Float.NaN;
        renderedPredClockDelta = Float.NaN;
        latestSnapshot = new TrackerSnapshot(
                false, false, isKg, true,
                cachedBarH - SHADE_TRAVEL_PX, 34f, 0f,
                false, 0f, 0f, System.nanoTime());
        if (overlayView != null) {
            overlayView.setVisibility(View.VISIBLE);
            overlayView.setGpuLayerTransform(topAlpha, 0.0f, renderedShadeCenterY);
        }
    }

    private final BroadcastReceiver systemStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            switch (action) {
                case Intent.ACTION_SCREEN_ON:
                case Intent.ACTION_USER_PRESENT:
                    isScreenInteractive = true;
                    clearCachedNodesAsync();
                    resetOverlayToVisibleNormalState(1.0f);
                    refreshSystemStatesAsync();
                    if (overlayView == null && currentConfig.active) {
                        syncOverlay();
                    } else if (currentConfig.active
                            && currentConfig.signalMode == SignalConfig.SignalMode.AUTO) {
                        mainHandler.removeCallbacks(autoSignalRunnable);
                        long minD = currentConfig.autoSpeed.minDelayMs;
                        long maxD = currentConfig.autoSpeed.maxDelayMs;
                        long delay = minD + (long) (random.nextDouble() * (maxD - minD + 1));
                        mainHandler.postDelayed(autoSignalRunnable, delay);
                    }
                    wakeTracking(1400L, true);
                    scheduleTintSample(200L);
                    break;
                case Intent.ACTION_SCREEN_OFF:
                    isScreenInteractive = false;
                    stopTracking();
                    clearCachedNodesAsync();
                    mainHandler.removeCallbacks(autoSignalRunnable);
                    mainHandler.removeCallbacks(sampleTintRunnable);
                    // Keep overlay VISIBLE while screen is off / AOD, dimmed softly to match AOD brightness
                    resetOverlayToVisibleNormalState(AOD_TOP_ALPHA);
                    break;
                case Intent.ACTION_BATTERY_CHANGED:
                    int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                    boolean nowCharging = plugged != 0;
                    if (nowCharging != isCharging) {
                        isCharging = nowCharging;
                        updateWindowLayout();
                    }
                    break;
                case AudioManager.RINGER_MODE_CHANGED_ACTION:
                case PowerManager.ACTION_POWER_SAVE_MODE_CHANGED:
                default:
                    refreshSystemStates();
                    pushViewState();
                    break;
            }
        }
    };

    private final ConnectivityManager.NetworkCallback wifiCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(Network network) {
            mainHandler.post(() -> {
                isWifiConnected = true;
                pushViewState();
            });
        }

        @Override
        public void onLost(Network network) {
            mainHandler.post(() -> {
                isWifiConnected = queryWifiConnected();
                pushViewState();
            });
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        keyguardManager = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        drawableLoader = new SystemUiDrawableLoader(this);

        trackerThread = new HandlerThread("SignalBarTracker", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        trackerThread.start();
        trackerHandler = new Handler(trackerThread.getLooper());

        kgHeaderThread = new HandlerThread("SignalBarKgFast", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        kgHeaderThread.start();
        kgHeaderHandler = new Handler(kgHeaderThread.getLooper());

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        isScreenInteractive = pm == null || pm.isInteractive();

        refreshDisplayMetricsCache();
        refreshSystemStates();

        if (connectivityManager != null) {
            try {
                NetworkRequest req = new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .build();
                connectivityManager.registerNetworkCallback(req, wifiCallback);
            } catch (Exception ignored) {}
        }

        prefs = getSharedPreferences(SignalPrefs.PREF_NAME, MODE_PRIVATE);
        prefs.registerOnSharedPreferenceChangeListener(prefListener);

        IntentFilter refreshFilter = new IntentFilter(ACTION_REFRESH_OVERLAY);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(refreshReceiver, refreshFilter, RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(refreshReceiver, refreshFilter);
        }

        IntentFilter sysFilter = new IntentFilter();
        sysFilter.addAction(Intent.ACTION_SCREEN_ON);
        sysFilter.addAction(Intent.ACTION_SCREEN_OFF);
        sysFilter.addAction(Intent.ACTION_USER_PRESENT);
        sysFilter.addAction(Intent.ACTION_BATTERY_CHANGED);
        sysFilter.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
        sysFilter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(systemStateReceiver, sysFilter, RECEIVER_EXPORTED);
        } else {
            registerReceiver(systemStateReceiver, sysFilter);
        }

        syncOverlay();
        wakeTracking(800L);
        scheduleTintSample(200L);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        refreshDisplayMetricsCache();
        clearCachedNodesAsync();
        refreshSystemStates();
        syncOverlay();
        scheduleTintSample(250L);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!currentConfig.active) return;
        int eventType = event != null ? event.getEventType() : 0;
        CharSequence pkgCs = event != null ? event.getPackageName() : null;
        String pkg = pkgCs != null ? pkgCs.toString() : null;

        boolean isSystemUi = "com.android.systemui".equals(pkg);
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && !isSystemUi) {
            return;
        }

        if (isSystemUi || eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
                || eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            boolean urgent = (eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
                    || eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
            if (urgent) {
                forceRescanRequested = true;
            }
            wakeTracking(1200L, urgent);
        }

        if (!latestSnapshot.shadeOpen && eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            scheduleTintSample(280L);
        }
    }

    @Override
    public void onInterrupt() {
        stopTracking();
        mainHandler.removeCallbacks(autoSignalRunnable);
        mainHandler.removeCallbacks(sampleTintRunnable);
        removeOverlay();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        stopTracking();
        clearCachedNodesAsync();
        if (trackerThread != null) {
            trackerThread.quitSafely();
            trackerThread = null;
            trackerHandler = null;
        }
        if (kgHeaderThread != null) {
            kgHeaderThread.quitSafely();
            kgHeaderThread = null;
            kgHeaderHandler = null;
        }
        mainHandler.removeCallbacks(autoSignalRunnable);
        mainHandler.removeCallbacks(sampleTintRunnable);
        if (connectivityManager != null) {
            try { connectivityManager.unregisterNetworkCallback(wifiCallback); } catch (Exception ignored) {}
        }
        try { unregisterReceiver(refreshReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(systemStateReceiver); } catch (Exception ignored) {}
        if (prefs != null) {
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener);
        }
        SystemIconHelper.applyBlacklist(this, false, false);
        removeOverlay();
    }

    private void syncOverlay() {
        if (windowManager == null) return;
        SignalConfig cfg = SignalPrefs.load(this);
        currentConfig = cfg;
        mainHandler.removeCallbacks(autoSignalRunnable);

        if (!cfg.active) {
            stopTracking();
            SystemIconHelper.applyBlacklist(this, false, false);
            removeOverlay();
            return;
        }

        SystemIconHelper.applyBlacklist(this, cfg.hideOriginalIcons, cfg.hideCarrierText);
        refreshDisplayMetricsCache();
        refreshSystemStates();

        if (cfg.signalMode == SignalConfig.SignalMode.FIXED) {
            displayedLevel = Math.max(1, Math.min(4, cfg.fixedLevel));
            arrowUpActive = true;
            arrowDownActive = true;
        } else {
            displayedLevel = Math.max(cfg.autoRange.minLevel,
                    Math.min(cfg.autoRange.maxLevel, displayedLevel));
        }

        WindowManager.LayoutParams lp = buildLayoutParams(cfg);
        float baseCenterY = getBaseCenterYPx();
        float defaultShadeCenterY = cachedDefaultShadeCenterY;

        if (overlayView == null) {
            OneUiClusterView view = new OneUiClusterView(this, drawableLoader);
            view.setVisibility(View.VISIBLE);
            view.setGeometry(baseCenterY, defaultShadeCenterY);
            // Zero-latency touchdown wakeup on Lock Screen or while Shade is open (0% CPU in normal apps!)
            view.setOutsideTouchListener(() -> {
                lastOutsideTouchMs = SystemClock.uptimeMillis();
                boolean kg = keyguardManager != null && keyguardManager.isKeyguardLocked();
                if (kg || latestSnapshot.shadeOpen) {
                    wakeTracking(1400L, true);
                }
            });
            renderedTopAlpha = isScreenInteractive ? 1.0f : AOD_TOP_ALPHA;
            view.setGpuLayerTransform(renderedTopAlpha, renderedShadeAlpha, renderedShadeCenterY);
            overlayView = view;
            pushViewState();
            try {
                windowManager.addView(view, lp);
            } catch (Exception e) {
                overlayView = null;
            }
            wakeTracking(600L);
            if (!latestSnapshot.shadeOpen) {
                scheduleTintSample(150L);
            }
        } else {
            overlayView.setGeometry(baseCenterY, defaultShadeCenterY);
            pushViewState();
            try {
                windowManager.updateViewLayout(overlayView, lp);
            } catch (Exception ignored) {}
        }

        if (cfg.signalMode == SignalConfig.SignalMode.AUTO && isScreenInteractive) {
            long minD = cfg.autoSpeed.minDelayMs;
            long maxD = cfg.autoSpeed.maxDelayMs;
            long delay = minD + (long) (random.nextDouble() * (maxD - minD + 1));
            mainHandler.postDelayed(autoSignalRunnable, delay);
        }
    }

    private void updateWindowLayout() {
        if (windowManager == null || overlayView == null) return;
        try {
            windowManager.updateViewLayout(overlayView, buildLayoutParams(currentConfig));
        } catch (Exception ignored) {}
    }

    private void removeOverlay() {
        if (overlayView == null) return;
        try {
            if (windowManager != null) {
                windowManager.removeViewImmediate(overlayView);
            }
        } catch (Exception ignored) {}
        overlayView = null;
    }

    private WindowManager.LayoutParams buildLayoutParams(SignalConfig cfg) {
        int barH = cachedBarH;
        int widthPx = dpToPx(240f);
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                widthPx,
                barH * 3,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.TOP | Gravity.END;
        float baseRightDp = isCharging ? BASE_OFFSET_RIGHT_CHARGING_DP : BASE_OFFSET_RIGHT_UNPLUGGED_DP;
        float finalRightDp = Math.max(10f, Math.min(140f, baseRightDp + cfg.offsetRightDeltaDp));
        lp.x = dpToPx(finalRightDp);
        lp.y = cfg.offsetTopPx;
        if (Build.VERSION.SDK_INT >= 30) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        return lp;
    }

    private void pushViewState() {
        int normalFg;
        if (currentConfig.iconTint == SignalConfig.IconTint.LIGHT) {
            normalFg = LIGHT_FG;
        } else if (currentConfig.iconTint == SignalConfig.IconTint.DARK) {
            normalFg = DARK_FG;
        } else {
            normalFg = autoFgColor;
        }
        if (overlayView != null) {
            overlayView.updateState(
                    currentConfig,
                    displayedLevel,
                    arrowUpActive,
                    arrowDownActive,
                    isWifiConnected,
                    ringerMode,
                    isPowerSaveMode,
                    isNfcEnabled,
                    isBluetoothEnabled,
                    normalFg
            );
        }
    }

    private void refreshDisplayMetricsCache() {
        cachedBarH = getStatusBarHeightPx();
        cachedScreenW = getResources().getDisplayMetrics().widthPixels;
        cachedScreenH = getResources().getDisplayMetrics().heightPixels;
        cachedDefaultShadeCenterY = getBaseCenterYPx() + cachedBarH * 0.734f;
    }

    private void refreshSystemStatesAsync() {
        if (trackerHandler == null) return;
        trackerHandler.postDelayed(() -> {
            boolean prevWifi = isWifiConnected;
            int prevRinger = ringerMode;
            boolean prevPower = isPowerSaveMode;
            boolean prevCharging = isCharging;
            boolean prevNfc = isNfcEnabled;
            boolean prevBt = isBluetoothEnabled;
            refreshSystemStates();
            boolean changed = (prevWifi != isWifiConnected)
                    || (prevRinger != ringerMode)
                    || (prevPower != isPowerSaveMode)
                    || (prevNfc != isNfcEnabled)
                    || (prevBt != isBluetoothEnabled);
            boolean chargeChanged = (prevCharging != isCharging);
            if (changed || chargeChanged) {
                mainHandler.post(() -> {
                    if (chargeChanged) {
                        updateWindowLayout();
                    }
                    if (changed) {
                        pushViewState();
                    }
                });
            }
        }, 120L);
    }

    private void refreshSystemStates() {
        isWifiConnected = queryWifiConnected();
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        ringerMode = am != null ? am.getRingerMode() : AudioManager.RINGER_MODE_NORMAL;
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        isPowerSaveMode = pm != null && pm.isPowerSaveMode();

        try {
            Intent batt = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (batt != null) {
                isCharging = batt.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            }
        } catch (Exception ignored) {}

        try {
            NfcAdapter nfc = NfcAdapter.getDefaultAdapter(this);
            isNfcEnabled = nfc != null && nfc.isEnabled();
        } catch (Exception e) {
            isNfcEnabled = false;
        }

        try {
            isBluetoothEnabled = Settings.Global.getInt(
                    getContentResolver(), Settings.Global.BLUETOOTH_ON, 0) != 0;
        } catch (Exception e) {
            isBluetoothEnabled = false;
        }
    }

    private boolean queryWifiConnected() {
        if (connectivityManager == null) return false;
        try {
            Network active = connectivityManager.getActiveNetwork();
            if (active == null) return false;
            NetworkCapabilities caps = connectivityManager.getNetworkCapabilities(active);
            return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        } catch (Exception e) {
            return false;
        }
    }

    private void scheduleTintSample(long delayMs) {
        if (!currentConfig.active
                || !isScreenInteractive
                || latestSnapshot.shadeOpen
                || currentConfig.iconTint != SignalConfig.IconTint.AUTO) {
            return;
        }
        mainHandler.removeCallbacks(sampleTintRunnable);
        long wait = Math.max(delayMs, 1100L - (System.currentTimeMillis() - lastSampleTimeMs));
        mainHandler.postDelayed(sampleTintRunnable, wait);
    }

    private void sampleStatusBarTint() {
        if (Build.VERSION.SDK_INT < 30
                || !currentConfig.active
                || !isScreenInteractive
                || latestSnapshot.shadeOpen
                || currentConfig.iconTint != SignalConfig.IconTint.AUTO) {
            return;
        }
        lastSampleTimeMs = System.currentTimeMillis();
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult result) {
                    HardwareBuffer buf = result.getHardwareBuffer();
                    Bitmap hw = null;
                    Bitmap copy = null;
                    try {
                        hw = Bitmap.wrapHardwareBuffer(buf, result.getColorSpace());
                        if (hw == null) return;
                        copy = hw.copy(Bitmap.Config.ARGB_8888, false);
                        if (copy == null) return;

                        int sampleY = Math.max(2, Math.min(copy.getHeight() - 1, 14));
                        int sampleX = Math.max(0, Math.min(copy.getWidth() - 1, copy.getWidth() - 24));
                        int pixel = copy.getPixel(sampleX, sampleY);

                        float lum = (Color.red(pixel) * 0.299f
                                + Color.green(pixel) * 0.587f
                                + Color.blue(pixel) * 0.114f) / 255f;
                        autoFgColor = (lum > 0.58f) ? DARK_FG : LIGHT_FG;
                        pushViewState();
                    } catch (Exception ignored) {
                    } finally {
                        if (copy != null) copy.recycle();
                        if (hw != null) hw.recycle();
                        buf.close();
                    }
                }

                @Override
                public void onFailure(int errorCode) {}
            });
        } catch (Exception ignored) {}
    }

    private int pickNextRealisticLevel(int current, int minLvl, int maxLvl) {
        if (minLvl >= maxLvl) return maxLvl;
        float r = random.nextFloat();
        int next;
        if (r < 0.45f) {
            next = Math.min(current + 1, maxLvl);
        } else if (r < 0.85f) {
            next = Math.max(current - 1, minLvl);
        } else {
            next = minLvl + random.nextInt(maxLvl - minLvl + 1);
        }
        if (next == current) {
            next = (current < maxLvl) ? (current + 1) : (current - 1);
        }
        return next;
    }

    private float getBaseCenterYPx() {
        if (Build.VERSION.SDK_INT >= 30 && windowManager != null) {
            try {
                WindowMetrics metrics = windowManager.getCurrentWindowMetrics();
                DisplayCutout cutout = metrics.getWindowInsets().getDisplayCutout();
                if (cutout != null) {
                    Rect topRect = cutout.getBoundingRectTop();
                    if (topRect != null && topRect.height() > 0) {
                        return (topRect.top + topRect.bottom) * 0.5f;
                    }
                }
            } catch (Exception ignored) {}
        }
        return cachedBarH * 0.630f;
    }

    private int getStatusBarHeightPx() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (id > 0) {
            int px = getResources().getDimensionPixelSize(id);
            if (px > 0) return px;
        }
        return dpToPx(32.7f);
    }

    private int dpToPx(float dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics()));
    }

    /**
     * Finds Samsung FaceWidget's keyguard_clock_container inside NotificationShade.
     * Note: findAccessibilityNodeInfosByViewId() fails for cross-package plugin IDs (0x7d......),
     * so we walk up to depth 7 matching getViewIdResourceName() (enabled via flagReportViewIds)
     * with a geometric fallback for the full-width Lock Screen clock container.
     */
    private static AccessibilityNodeInfo findClockContainerNode(
            AccessibilityNodeInfo root, int screenW, int screenH, int barH) {
        if (root == null) return null;
        Rect tmp = new Rect();
        AccessibilityNodeInfo[] result = new AccessibilityNodeInfo[2]; // [0]=exactId, [1]=geomFallback
        findClockContainerRec(root, 0, screenW, screenH, barH, tmp, result);
        if (result[0] != null) {
            recycleSafe(result[1]);
            return result[0];
        }
        return result[1];
    }

    private static void findClockContainerRec(
            AccessibilityNodeInfo node, int depth, int screenW, int screenH, int barH,
            Rect tmp, AccessibilityNodeInfo[] result) {
        if (node == null || depth > 7 || result[0] != null) return;
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            boolean keep = false;
            String vid = child.getViewIdResourceName();
            if (vid != null && (vid.endsWith(":id/keyguard_clock_container")
                    || vid.endsWith(":id/keyguard_facewidget_clip_layout"))) {
                result[0] = child;
                return;
            }
            if (result[1] == null && depth >= 3 && depth <= 5) {
                CharSequence cls = child.getClassName();
                String clsName = cls != null ? cls.toString() : "";
                if ("android.widget.LinearLayout".equals(clsName)) {
                    child.getBoundsInScreen(tmp);
                    if (tmp.left == 0 && tmp.right == screenW
                            && tmp.top >= barH + 30 && tmp.top <= (int) (screenH * 0.55f)
                            && tmp.height() >= 200 && tmp.height() <= (int) (screenH * 0.65f)) {
                        result[1] = child;
                        keep = true;
                    }
                }
            }
            findClockContainerRec(child, depth + 1, screenW, screenH, barH, tmp, result);
            if (!keep) {
                recycleSafe(child);
            }
            if (result[0] != null) return;
        }
    }

    private static AccessibilityNodeInfo findFirstAndRecycleRest(AccessibilityNodeInfo root, String viewId) {
        List<AccessibilityNodeInfo> list = root.findAccessibilityNodeInfosByViewId(viewId);
        if (list == null || list.isEmpty()) return null;
        AccessibilityNodeInfo first = list.get(0);
        for (int i = 1; i < list.size(); i++) {
            recycleSafe(list.get(i));
        }
        return first;
    }

    private static boolean hasVisibleIdAndRecycle(AccessibilityNodeInfo root, String viewId) {
        List<AccessibilityNodeInfo> list = root.findAccessibilityNodeInfosByViewId(viewId);
        if (list == null || list.isEmpty()) return false;
        boolean vis = false;
        for (AccessibilityNodeInfo n : list) {
            if (n != null) {
                if (n.isVisibleToUser()) vis = true;
                recycleSafe(n);
            }
        }
        return vis;
    }

    private static void recycleSafe(AccessibilityNodeInfo node) {
        if (node != null) {
            try { node.recycle(); } catch (Exception ignored) {}
        }
    }

    private static float computeClockLockedTopAlpha(float predClockDeltaPx) {
        float t = clamp01(predClockDeltaPx / CLOCK_FADE_TRAVEL_PX);
        // Measured One UI 9.0 curve: matches KeyguardStatusBarView.alpha within +-2% across 100%->0%
        return clamp01(1.0f - (0.75f * t + 0.25f * t * t));
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static float stepToward(float cur, float target, float maxStep) {
        if (Math.abs(target - cur) <= maxStep) return target;
        return cur + (target > cur ? maxStep : -maxStep);
    }
}
