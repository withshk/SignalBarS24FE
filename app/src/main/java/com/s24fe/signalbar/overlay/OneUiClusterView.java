package com.s24fe.signalbar.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import com.s24fe.signalbar.model.SignalConfig;

/**
 * Hardware-accelerated dual-layer container:
 *   - topBarView: renders normal top status bar icons ONCE into its GPU RenderNode.
 *   - shadeBarView: renders Quick Panel header icons ONCE into its GPU RenderNode.
 * During pull-down / swipe transitions, ONLY setAlpha() and setTranslationY() are touched
 * (0.02ms GPU property updates — zero onDraw, zero saveLayerAlpha, pure 120Hz fluidity).
 */
public class OneUiClusterView extends FrameLayout {
    private static final int SHADE_WHITE = Color.parseColor("#FFFFFFFF");

    public interface OutsideTouchListener {
        void onOutsideTouch();
    }

    private final SystemUiDrawableLoader loader;
    private final LayerView topBarView;
    private final LayerView shadeBarView;
    private OutsideTouchListener outsideTouchListener;

    private SignalConfig config = new SignalConfig();
    private int level = 4;
    private boolean upActive = true;
    private boolean downActive = true;
    private boolean wifiConnected = false;
    private int ringerMode = AudioManager.RINGER_MODE_NORMAL;
    private boolean powerSave = false;
    private boolean nfcEnabled = false;
    private boolean bluetoothEnabled = false;
    private int normalFgColor = Color.parseColor("#4B4B4B");

    private float baseCenterYPx = 58f;
    private float defaultShadeCenterYPx = 126f;

    public OneUiClusterView(Context context, SystemUiDrawableLoader loader) {
        super(context);
        this.loader = loader;

        topBarView = new LayerView(context, false);
        shadeBarView = new LayerView(context, true);
        shadeBarView.setAlpha(0f);
        shadeBarView.setVisibility(INVISIBLE);

        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
        addView(topBarView, lp);
        addView(shadeBarView, lp);
    }

    public void setOutsideTouchListener(OutsideTouchListener listener) {
        this.outsideTouchListener = listener;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event != null && event.getAction() == MotionEvent.ACTION_OUTSIDE) {
            if (outsideTouchListener != null) {
                outsideTouchListener.onOutsideTouch();
            }
        }
        return false;
    }

    public void setGeometry(float baseCenterYPx, float defaultShadeCenterYPx) {
        this.baseCenterYPx = Math.max(baseCenterYPx, 20f);
        this.defaultShadeCenterYPx = Math.max(defaultShadeCenterYPx, 60f);
        topBarView.invalidate();
        shadeBarView.invalidate();
    }

    /**
     * Ultra-fast GPU-only transform update (zero invalidation / zero redraw!).
     */
    public void setGpuLayerTransform(float topAlpha, float shadeAlpha, float shadeCenterYPx) {
        float ta = clamp01(topAlpha);
        float sa = clamp01(shadeAlpha);

        if (ta <= 0.005f) {
            if (topBarView.getVisibility() != INVISIBLE) {
                topBarView.setAlpha(0f);
                topBarView.setVisibility(INVISIBLE);
            }
        } else {
            if (topBarView.getVisibility() != VISIBLE) {
                topBarView.setVisibility(VISIBLE);
            }
            if (Math.abs(topBarView.getAlpha() - ta) > 0.002f) {
                topBarView.setAlpha(ta);
            }
        }

        if (sa <= 0.005f) {
            if (shadeBarView.getVisibility() != INVISIBLE) {
                shadeBarView.setAlpha(0f);
                shadeBarView.setVisibility(INVISIBLE);
            }
        } else {
            if (shadeBarView.getVisibility() != VISIBLE) {
                shadeBarView.setVisibility(VISIBLE);
            }
            if (Math.abs(shadeBarView.getAlpha() - sa) > 0.002f) {
                shadeBarView.setAlpha(sa);
            }
            float ty = shadeCenterYPx - defaultShadeCenterYPx;
            if (Math.abs(shadeBarView.getTranslationY() - ty) > 0.2f) {
                shadeBarView.setTranslationY(ty);
            }
        }
    }

    public void updateState(
            SignalConfig config,
            int level,
            boolean upActive,
            boolean downActive,
            boolean wifiConnected,
            int ringerMode,
            boolean powerSave,
            boolean nfcEnabled,
            boolean bluetoothEnabled,
            int normalFgColor
    ) {
        this.config = config;
        this.level = Math.max(1, Math.min(4, level));
        this.upActive = upActive;
        this.downActive = downActive;
        this.wifiConnected = wifiConnected;
        this.ringerMode = ringerMode;
        this.powerSave = powerSave;
        this.nfcEnabled = nfcEnabled;
        this.bluetoothEnabled = bluetoothEnabled;
        this.normalFgColor = normalFgColor;
        topBarView.invalidate();
        shadeBarView.invalidate();
    }

    private float dpToPx(float dp) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics());
    }

    private final class LayerView extends View {
        private final boolean isShade;

        LayerView(Context context, boolean isShade) {
            super(context);
            this.isShade = isShade;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float width = getWidth();
            if (width <= 0f) return;
            float centerY = isShade ? defaultShadeCenterYPx : baseCenterYPx;
            int tint = isShade ? SHADE_WHITE : normalFgColor;
            drawCluster(canvas, width, centerY, tint, isShade);
        }
    }

    private void drawCluster(Canvas canvas, float rightEdge, float centerY, int tintColor, boolean isShade) {
        float scale = config.scalePercent / 100f;
        float slotH = dpToPx(13.87f) * scale;
        float iconGap = dpToPx(1.5f) * scale;

        float cursorX = rightEdge;

        // 1. Mobile Signal Bars (stat_sys_signal_1..4, Samsung native 37x39px)
        Drawable signalDr = loader.getSignalBarDrawable(level);
        if (signalDr != null) {
            cursorX = drawNativeDrawable(canvas, signalDr, cursorX, centerY, slotH, tintColor);
        }

        // 2. Network Type (39x39) + Data Arrows (45x39), both dead-centered horizontally
        Drawable typeDr = loader.getSystemUiDrawable(
                config.networkType.sysUiDrawableName, "stat_sys_data_connected_5g");
        Drawable actDr = config.showDataArrows
                ? loader.getDataActivityDrawable(downActive, upActive)
                : null;

        if (typeDr != null) {
            float typeW = calcWidth(typeDr, slotH);
            float actW = actDr != null ? calcWidth(actDr, slotH) : (slotH * (45f / 39f));
            float containerW = Math.max(typeW, actW);
            float containerLeft = cursorX - containerW;
            float containerCenterX = containerLeft + containerW * 0.5f;

            drawNativeDrawableCentered(canvas, typeDr, containerCenterX, centerY, slotH, tintColor);
            if (actDr != null) {
                drawNativeDrawableCentered(canvas, actDr, containerCenterX, centerY, slotH, tintColor);
            }
            cursorX = containerLeft;
        }

        // 3. Wi-Fi (native 53x39px)
        if (wifiConnected) {
            Drawable wifiDr = loader.getWifiSignalDrawable();
            if (wifiDr != null) {
                float wifiRight = cursorX - iconGap;
                float wifiW = calcWidth(wifiDr, slotH);
                float wifiLeft = wifiRight - wifiW;
                float wifiCenterX = wifiLeft + wifiW * 0.5f;
                drawNativeDrawableCentered(canvas, wifiDr, wifiCenterX, centerY, slotH, tintColor);
                if (config.showDataArrows) {
                    Drawable wifiAct = loader.getWifiActivityDrawable();
                    if (wifiAct != null) {
                        drawNativeDrawableCentered(canvas, wifiAct, wifiCenterX, centerY, slotH, tintColor);
                    }
                }
                cursorX = wifiLeft;
            }
        }

        // 4. Silent / Vibrate icon
        if (ringerMode != AudioManager.RINGER_MODE_NORMAL) {
            Drawable ringerDr = loader.getRingerDrawable(ringerMode == AudioManager.RINGER_MODE_SILENT);
            if (ringerDr != null) {
                cursorX = drawNativeDrawable(canvas, ringerDr, cursorX - iconGap, centerY, slotH, tintColor);
            }
        }

        // 5. Power Saver icon
        if (powerSave) {
            Drawable psDr = loader.getPowerSaverDrawable();
            if (psDr != null) {
                cursorX = drawNativeDrawable(canvas, psDr, cursorX - iconGap, centerY, slotH, tintColor);
            }
        }

        // 6. Quick Panel-only icons (NFC & Bluetooth)
        if (isShade) {
            if (nfcEnabled) {
                Drawable nfcDr = loader.getNfcDrawable();
                if (nfcDr != null) {
                    cursorX = drawNativeDrawable(canvas, nfcDr, cursorX - iconGap, centerY, slotH, tintColor);
                }
            }
            if (bluetoothEnabled) {
                Drawable btDr = loader.getBluetoothDrawable(false);
                if (btDr != null) {
                    drawNativeDrawable(canvas, btDr, cursorX - iconGap, centerY, slotH, tintColor);
                }
            }
        }
    }

    private float calcWidth(Drawable d, float targetH) {
        int iw = d.getIntrinsicWidth();
        int ih = d.getIntrinsicHeight();
        return (iw > 0 && ih > 0) ? (targetH * ((float) iw / (float) ih)) : targetH;
    }

    private float drawNativeDrawable(
            Canvas canvas, Drawable d, float rightX, float centerY, float targetH, int tintColor) {
        float drawW = calcWidth(d, targetH);
        int left = Math.round(rightX - drawW);
        int right = Math.round(rightX);
        int top = Math.round(centerY - targetH * 0.5f);
        int bottom = Math.round(centerY + targetH * 0.5f);

        d.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN);
        d.setBounds(left, top, right, bottom);
        d.draw(canvas);
        return left;
    }

    private void drawNativeDrawableCentered(
            Canvas canvas, Drawable d, float centerX, float centerY, float targetH, int tintColor) {
        float drawW = calcWidth(d, targetH);
        int left = Math.round(centerX - drawW * 0.5f);
        int right = Math.round(centerX + drawW * 0.5f);
        int top = Math.round(centerY - targetH * 0.5f);
        int bottom = Math.round(centerY + targetH * 0.5f);

        d.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN);
        d.setBounds(left, top, right, bottom);
        d.draw(canvas);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }
}
