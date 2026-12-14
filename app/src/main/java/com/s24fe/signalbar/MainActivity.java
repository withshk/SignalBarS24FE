package com.s24fe.signalbar;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.s24fe.signalbar.engine.SystemIconHelper;
import com.s24fe.signalbar.model.SignalConfig;
import com.s24fe.signalbar.model.SignalPrefs;
import com.s24fe.signalbar.overlay.SignalOverlayService;

import java.util.Locale;

public class MainActivity extends Activity {

    private SignalConfig config;
    private boolean isDark;
    private int bgColor;
    private int cardColor;
    private int textPrimary;
    private int textSecondary;
    private int accentColor;
    private int chipBg;

    private TextView statusBadgeAccessibility;
    private TextView statusBadgeSecure;
    private Switch masterSwitch;
    private LinearLayout fixedLevelSection;
    private LinearLayout autoModeSection;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        config = SignalPrefs.load(this);

        int nightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        isDark = (nightMode == Configuration.UI_MODE_NIGHT_YES);
        bgColor = isDark ? Color.parseColor("#0E1013") : Color.parseColor("#F3F5F8");
        cardColor = isDark ? Color.parseColor("#1B1F26") : Color.parseColor("#FFFFFF");
        textPrimary = isDark ? Color.parseColor("#F2F4F8") : Color.parseColor("#16181D");
        textSecondary = isDark ? Color.parseColor("#9AA4B2") : Color.parseColor("#636C7A");
        accentColor = Color.parseColor("#2B7AF7");
        chipBg = isDark ? Color.parseColor("#282E38") : Color.parseColor("#E9EEF5");

        setContentView(buildUi());
        if (getWindow() != null) {
            getWindow().setStatusBarColor(bgColor);
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController ctrl = getWindow().getInsetsController();
                if (ctrl != null) {
                    int lightMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
                    ctrl.setSystemBarsAppearance(isDark ? 0 : lightMask, lightMask);
                }
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        config = SignalPrefs.load(this);
        updateStatusBadges();
        if (masterSwitch != null && masterSwitch.isChecked() != config.active) {
            masterSwitch.setChecked(config.active);
        }
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(bgColor);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, dp(20), pad, dp(36));
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("신호바 S24FE");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(textPrimary);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("삼성 SystemUI 공식 벡터 아이콘 직접 로드 · 더보기 창 페이드 전환");
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        subtitle.setTextColor(textSecondary);
        subtitle.setPadding(0, dp(4), 0, dp(16));
        root.addView(subtitle);

        // 1. Master Switch Card
        LinearLayout masterCard = makeCard();
        LinearLayout masterRow = new LinearLayout(this);
        masterRow.setOrientation(LinearLayout.HORIZONTAL);
        masterRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout masterTexts = new LinearLayout(this);
        masterTexts.setOrientation(LinearLayout.VERTICAL);
        masterTexts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView masterTitle = new TextView(this);
        masterTitle.setText("신호바 표시 켜기");
        masterTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        masterTitle.setTypeface(Typeface.DEFAULT_BOLD);
        masterTitle.setTextColor(textPrimary);
        masterTexts.addView(masterTitle);

        TextView masterSub = new TextView(this);
        masterSub.setText("기기에 내장된 삼성 순정 5G/LTE 아이콘을 그대로 사용합니다");
        masterSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        masterSub.setTextColor(textSecondary);
        masterTexts.addView(masterSub);

        masterSwitch = new Switch(this);
        masterSwitch.setChecked(config.active);
        masterSwitch.setOnCheckedChangeListener((btn, checked) -> {
            if (checked && !SignalOverlayService.isEnabled(this)) {
                btn.setChecked(false);
                Toast.makeText(this, "먼저 접근성에서 '신호바 S24FE'를 켜주세요.", Toast.LENGTH_SHORT).show();
                openAccessibilitySettings();
                return;
            }
            config.active = checked;
            saveAndRefresh();
        });

        masterRow.addView(masterTexts);
        masterRow.addView(masterSwitch);
        masterCard.addView(masterRow);
        root.addView(masterCard);

        // 2. Network Type & Signal Bars Card
        LinearLayout signalCard = makeCard();
        addSectionHeader(signalCard, "네트워크 & 안테나 설정");

        addSubLabel(signalCard, "네트워크 표시 (삼성 순정 아이콘)");
        SignalConfig.NetworkType[] netValues = SignalConfig.NetworkType.values();
        String[] netLabels = new String[netValues.length];
        for (int i = 0; i < netValues.length; i++) netLabels[i] = netValues[i].chipLabel;
        signalCard.addView(makeChipRow(
                netLabels,
                config.networkType.ordinal(),
                idx -> {
                    config.networkType = netValues[idx];
                    saveAndRefresh();
                }
        ));

        addSubLabel(signalCard, "안테나 동작 모드");
        signalCard.addView(makeChipRow(
                new String[]{"고정", "자동 변동"},
                config.signalMode.ordinal(),
                idx -> {
                    config.signalMode = SignalConfig.SignalMode.values()[idx];
                    updateModeVisibility();
                    saveAndRefresh();
                }
        ));

        fixedLevelSection = new LinearLayout(this);
        fixedLevelSection.setOrientation(LinearLayout.VERTICAL);
        addSubLabel(fixedLevelSection, "안테나 칸 수");
        fixedLevelSection.addView(makeChipRow(
                new String[]{"1칸", "2칸", "3칸", "4칸"},
                config.fixedLevel - 1,
                idx -> {
                    config.fixedLevel = idx + 1;
                    saveAndRefresh();
                }
        ));
        signalCard.addView(fixedLevelSection);

        autoModeSection = new LinearLayout(this);
        autoModeSection.setOrientation(LinearLayout.VERTICAL);
        addSubLabel(autoModeSection, "변동 범위");
        autoModeSection.addView(makeChipRow(
                new String[]{"3~4칸", "2~4칸", "1~4칸"},
                config.autoRange.ordinal(),
                idx -> {
                    config.autoRange = SignalConfig.AutoRange.values()[idx];
                    saveAndRefresh();
                }
        ));
        addSubLabel(autoModeSection, "변동 속도");
        autoModeSection.addView(makeChipRow(
                new String[]{"느리게", "보통", "빠르게"},
                config.autoSpeed.ordinal(),
                idx -> {
                    config.autoSpeed = SignalConfig.AutoSpeed.values()[idx];
                    saveAndRefresh();
                }
        ));
        signalCard.addView(autoModeSection);
        updateModeVisibility();

        addSubLabel(signalCard, "아이콘 색상");
        signalCard.addView(makeChipRow(
                new String[]{"자동 감지", "흰색 고정", "검정 고정"},
                config.iconTint.ordinal(),
                idx -> {
                    config.iconTint = SignalConfig.IconTint.values()[idx];
                    saveAndRefresh();
                }
        ));

        signalCard.addView(makeToggleRow(
                "데이터 송수신 화살표(↓↑)",
                "5G/LTE 아래 순정 송수신 화살표 표시",
                config.showDataArrows,
                checked -> {
                    config.showDataArrows = checked;
                    saveAndRefresh();
                }
        ));
        root.addView(signalCard);

        // 3. Size & Position Fine-Tuning Card
        LinearLayout sizeCard = makeCard();
        addSectionHeader(sizeCard, "크기 & 위치 미세조정 (100% = 삼성 순정 원본)");

        TextView scaleLabel = makeSliderLabel();
        sizeCard.addView(scaleLabel);
        SeekBar scaleSeek = new SeekBar(this);
        scaleSeek.setMax(70); // 70%..140%
        scaleSeek.setProgress(config.scalePercent - 70);
        updateScaleLabel(scaleLabel, config.scalePercent);
        scaleSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                config.scalePercent = 70 + progress;
                updateScaleLabel(scaleLabel, config.scalePercent);
                saveAndRefresh();
            }
        });
        sizeCard.addView(scaleSeek);

        TextView rightLabel = makeSliderLabel();
        sizeCard.addView(rightLabel);
        SeekBar rightSeek = new SeekBar(this);
        rightSeek.setMax(80);
        rightSeek.setProgress(config.offsetRightDeltaDp + 40);
        updateRightLabel(rightLabel, config.offsetRightDeltaDp);
        rightSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                config.offsetRightDeltaDp = progress - 40;
                updateRightLabel(rightLabel, config.offsetRightDeltaDp);
                saveAndRefresh();
            }
        });
        sizeCard.addView(rightSeek);

        TextView topLabel = makeSliderLabel();
        sizeCard.addView(topLabel);
        SeekBar topSeek = new SeekBar(this);
        topSeek.setMax(60);
        topSeek.setProgress(config.offsetTopPx + 30);
        updateTopLabel(topLabel, config.offsetTopPx);
        topSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                config.offsetTopPx = progress - 30;
                updateTopLabel(topLabel, config.offsetTopPx);
                saveAndRefresh();
            }
        });
        sizeCard.addView(topSeek);

        Button resetBtn = makeSecondaryButton("삼성 순정 원본(100%)으로 초기화");
        resetBtn.setOnClickListener(v -> {
            config.scalePercent = SignalConfig.DEFAULT_SCALE_PERCENT;
            config.offsetRightDeltaDp = SignalConfig.DEFAULT_OFFSET_RIGHT_DELTA_DP;
            config.offsetTopPx = SignalConfig.DEFAULT_OFFSET_TOP_PX;
            scaleSeek.setProgress(config.scalePercent - 70);
            rightSeek.setProgress(config.offsetRightDeltaDp + 40);
            topSeek.setProgress(config.offsetTopPx + 30);
            updateScaleLabel(scaleLabel, config.scalePercent);
            updateRightLabel(rightLabel, config.offsetRightDeltaDp);
            updateTopLabel(topLabel, config.offsetTopPx);
            saveAndRefresh();
        });
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resetLp.topMargin = dp(10);
        resetBtn.setLayoutParams(resetLp);
        sizeCard.addView(resetBtn);
        root.addView(sizeCard);

        // 4. System Cleanup Card
        LinearLayout hideCard = makeCard();
        addSectionHeader(hideCard, "유심 없음 표시 숨기기");

        hideCard.addView(makeToggleRow(
                "제한구역 서비스 문구 숨기기",
                "잠금화면/상태바/알림창의 통신사·제한구역 문구 제거",
                config.hideCarrierText,
                checked -> {
                    config.hideCarrierText = checked;
                    saveAndRefresh();
                }
        ));

        hideCard.addView(makeToggleRow(
                "기존 유심 없음/중복 아이콘 숨기기",
                "원래 모바일·Wi-Fi·무음·NFC·블루투스 겹침 방지",
                config.hideOriginalIcons,
                checked -> {
                    config.hideOriginalIcons = checked;
                    saveAndRefresh();
                }
        ));
        root.addView(hideCard);

        // 5. Permission Status Card
        LinearLayout permCard = makeCard();
        addSectionHeader(permCard, "권한 상태");

        statusBadgeAccessibility = new TextView(this);
        statusBadgeAccessibility.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusBadgeAccessibility.setPadding(0, dp(4), 0, dp(4));
        permCard.addView(statusBadgeAccessibility);

        statusBadgeSecure = new TextView(this);
        statusBadgeSecure.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusBadgeSecure.setPadding(0, dp(4), 0, dp(8));
        permCard.addView(statusBadgeSecure);

        Button accBtn = makeSecondaryButton("접근성 설정 열기");
        accBtn.setOnClickListener(v -> openAccessibilitySettings());
        permCard.addView(accBtn);
        root.addView(permCard);

        updateStatusBadges();
        return scroll;
    }

    private void updateModeVisibility() {
        boolean isFixed = (config.signalMode == SignalConfig.SignalMode.FIXED);
        if (fixedLevelSection != null) {
            fixedLevelSection.setVisibility(isFixed ? View.VISIBLE : View.GONE);
        }
        if (autoModeSection != null) {
            autoModeSection.setVisibility(isFixed ? View.GONE : View.VISIBLE);
        }
    }

    private void updateStatusBadges() {
        boolean accOk = SignalOverlayService.isEnabled(this);
        boolean secOk = SystemIconHelper.hasWriteSecureSettings(this);
        if (statusBadgeAccessibility != null) {
            statusBadgeAccessibility.setText(accOk
                    ? "● 접근성 서비스: 켜짐 (정상)"
                    : "○ 접근성 서비스: 꺼짐 (설정에서 켜주세요)");
            statusBadgeAccessibility.setTextColor(accOk ? Color.parseColor("#2EC27E") : Color.parseColor("#E05D5D"));
        }
        if (statusBadgeSecure != null) {
            statusBadgeSecure.setText(secOk
                    ? "● 시스템 아이콘/제한구역 숨김 권한: 허용됨 (정상)"
                    : "○ WRITE_SECURE_SETTINGS 권한 필요 (ADB 1회 부여)");
            statusBadgeSecure.setTextColor(secOk ? Color.parseColor("#2EC27E") : Color.parseColor("#E0A82E"));
        }
    }

    private void saveAndRefresh() {
        SignalPrefs.save(this, config);
        SignalOverlayService.requestRefresh(this);
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Exception ignored) {}
    }

    private void updateScaleLabel(TextView tv, int pct) {
        tv.setText(String.format(Locale.US, "아이콘 크기 배율: %d%% (기본 100%% = 삼성 순정)", pct));
    }

    private void updateRightLabel(TextView tv, int deltaDp) {
        tv.setText(String.format(Locale.US, "가로 미세조정: %+d dp (기본 0 dp)", deltaDp));
    }

    private void updateTopLabel(TextView tv, int pxVal) {
        tv.setText(String.format(Locale.US, "세로 미세조정: %+d px (기본 0 px)", pxVal));
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cardColor);
        bg.setCornerRadius(dp(18));
        card.setBackground(bg);
        int p = dp(16);
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        card.setLayoutParams(lp);
        return card;
    }

    private void addSectionHeader(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(textPrimary);
        tv.setPadding(0, 0, 0, dp(10));
        parent.addView(tv);
    }

    private void addSubLabel(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(textSecondary);
        tv.setPadding(0, dp(10), 0, dp(6));
        parent.addView(tv);
    }

    private TextView makeSliderLabel() {
        TextView tv = new TextView(this);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTextColor(textPrimary);
        tv.setPadding(0, dp(8), 0, dp(4));
        return tv;
    }

    private View makeToggleRow(String title, String sub, boolean checked, OnToggleListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(4));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setTextColor(textPrimary);
        texts.addView(t);

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        s.setTextColor(textSecondary);
        texts.addView(s);

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((b, isChecked) -> listener.onToggle(isChecked));

        row.addView(texts);
        row.addView(sw);
        return row;
    }

    private View makeChipRow(String[] labels, int selectedIdx, OnChipSelected listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] chips = new TextView[labels.length];

        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView chip = new TextView(this);
            chip.setText(labels[i]);
            chip.setGravity(Gravity.CENTER);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            chip.setPadding(dp(6), dp(9), dp(6), dp(9));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(6);
            chip.setLayoutParams(lp);
            styleChip(chip, i == selectedIdx);
            chip.setOnClickListener(v -> {
                for (int j = 0; j < chips.length; j++) {
                    styleChip(chips[j], j == index);
                }
                listener.onSelect(index);
            });
            chips[i] = chip;
            row.addView(chip);
        }
        return row;
    }

    private void styleChip(TextView chip, boolean selected) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(selected ? accentColor : chipBg);
        chip.setBackground(bg);
        chip.setTextColor(selected ? Color.WHITE : textPrimary);
        chip.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private Button makeSecondaryButton(String text) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(textPrimary);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(chipBg);
        btn.setBackground(bg);
        return btn;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private interface OnChipSelected {
        void onSelect(int index);
    }

    private interface OnToggleListener {
        void onToggle(boolean checked);
    }

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar seekBar) {}
        @Override public void onStopTrackingTouch(SeekBar seekBar) {}
    }
}
