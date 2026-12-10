package com.sourcehub.tv;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/**
 * 画质增强设置面板：TV DPAD 自管焦点。
 * 基础降噪即时生效；AI 修复与插帧为 P2 预留档位。
 */
public class QualityActivity extends Activity {
    private static final int C_BG = 0xFF000000;
    private static final int C_GROUP = 0xFF1C1C1E;
    private static final int C_FOCUS = 0xFF2C2C2E;
    private static final int C_ACCENT = 0xFF0A84FF;
    private static final int C_TITLE = 0xFFFFFFFF;
    private static final int C_SUB = 0xFF98989D;
    private static final int C_FAINT = 0xFF6E6E73;
    private static final int DP_PAD = 88;
    private static final int DP_ROW_H = 92;
    private static final int DP_ROW_R = 18;
    private static final PathInterpolator EASE = new PathInterpolator(0.2f, 0.8f, 0.2f, 1f);

    private final List<OptionRow> mRows = new ArrayList<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.setup(this);
        setContentView(buildPage());
        updateFocus();
    }

    private View buildPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(C_BG);
        LinearLeft root = new LinearLeft(this);
        root.setPadding(dp(DP_PAD), dp(56), dp(DP_PAD), dp(64));
        buildHeader(root);
        buildBasicSection(root);
        buildAiSection(root);
        buildSystemSection(root);
        buildFooter(root);
        scroll.addView(root, new ScrollView.LayoutParams(-1, -2));
        return scroll;
    }

    private void buildHeader(LinearLayout root) {
        root.addView(text("画质增强", C_TITLE, 44, true));
        TextView sub = text("调整画面处理方式，更改即时生效", C_SUB, 15, false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = dp(8);
        root.addView(sub, slp);

        TvCodec.Device dev = TvCodec.detect(getApplicationContext());
        String chip = dev == null ? "" : (dev.chip == null ? "" : dev.chip);
        String info = QualitySettings.capabilitySummary(this)
                + (chip.isEmpty() ? "" : " · " + chip);
        TextView meta = text(info, C_FAINT, 13, false);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
        mlp.topMargin = dp(14);
        root.addView(meta, mlp);
    }

    private void buildBasicSection(LinearLayout root) {
        LinearLayout group = group(root, "基础画质");
        addRow(group, "直播基础降噪", "去块 / 双边降噪 / 色度降噪，低延迟",
                new String[]{"关闭", "轻度", "中度", "强力"},
                QualitySettings.denoise(this, true),
                idx -> QualitySettings.denoiseName(idx),
                idx -> QualitySettings.setDenoise(this, true, idx));
        addRow(group, "点播基础降噪", "1080P 及以上自动降一档，避免发雾",
                new String[]{"关闭", "轻度", "中度", "强力"},
                QualitySettings.denoise(this, false),
                idx -> QualitySettings.denoiseName(idx),
                idx -> QualitySettings.setDenoise(this, false, idx));
    }

    private void buildAiSection(LinearLayout root) {
        int tier = QualitySettings.deviceTier(this);
        // 用 aiCapable 而非仅看档位：MT9655/mt5877 等 ncnn-Vulkan 不兼容芯片虽判为高端，
        // 但实测 load_model 会挂死，必须隐藏入口（含运行时守卫的永久关闭状态）。
        if (!QualitySettings.aiCapable(this)) {
            TextView note = text("当前设备不支持 AI 增强，已自动隐藏", C_FAINT, 14, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(24);
            root.addView(note, lp);
            return;
        }
        LinearLayout group = group(root, "AI 增强");
        addRow(group, "AI 画质修复", "Real-CUGAN 轻量超分 · P2 预览",
                new String[]{"关闭", "智能", "强力"},
                QualitySettings.aiMode(this),
                idx -> QualitySettings.aiName(idx),
                idx -> QualitySettings.setAiMode(this, idx));
        String[] frames = tier == QualitySettings.TIER_MID
                ? new String[]{"关闭", "60 帧"}
                : new String[]{"关闭", "60 帧", "120 帧"};
        addRow(group, "AI 插帧", "直播强制关闭 · P2 预览",
                frames,
                Math.min(QualitySettings.frame(this), frames.length - 1),
                idx -> QualitySettings.frameName(idx),
                idx -> QualitySettings.setFrame(this, idx));
    }

    private void buildSystemSection(LinearLayout root) {
        LinearLayout group = group(root, "系统");
        addRow(group, "MEMC 冲突提示", "检测到电视双重画质增强时提醒关闭",
                new String[]{"关闭", "开启"},
                QualitySettings.memcTip(this) ? 1 : 0,
                idx -> idx == 1 ? "开启" : "关闭",
                idx -> QualitySettings.setMemcTip(this, idx == 1));
    }

    private void buildFooter(LinearLayout root) {
        TextView hint = text("◀ ▶  调整档位        返回  保存退出", C_FAINT, 13, false);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(32);
        root.addView(hint, lp);
    }

    private LinearLayout group(LinearLayout parent, String name) {
        TextView label = text(name, C_SUB, 13, true);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-2, -2);
        llp.topMargin = dp(32);
        llp.bottomMargin = dp(12);
        parent.addView(label, llp);

        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        parent.addView(g, new LinearLayout.LayoutParams(-1, -2));
        return g;
    }

    private void addRow(LinearLayout g, String name, String desc, String[] options,
                        int initIdx, IntFunction<String> labeler, IntConsumer onPick) {
        OptionRow row = new OptionRow(name, desc, options, initIdx, labeler, onPick);
        mRows.add(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(DP_ROW_H));
        lp.bottomMargin = dp(10);
        g.addView(row.mView, lp);
    }

    /** 一行设置：标题说明 + 当前值，左右键切换档位 */
    private final class OptionRow {
        final View mView;
        final TextView mValue;
        final GradientDrawable mRowBg;
        final String[] mOptions;
        final IntFunction<String> mLabeler;
        final IntConsumer mOnPick;
        int mIndex;

        OptionRow(String name, String desc, String[] opts, int initIdx,
                  IntFunction<String> label, IntConsumer pick) {
            mOptions = opts;
            mIndex = initIdx;
            mLabeler = label;
            mOnPick = pick;

            LinearLayout row = new LinearLayout(QualityActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(24), dp(8), dp(24), dp(8));
            mRowBg = rounded(C_GROUP, dpF(DP_ROW_R));
            row.setBackground(mRowBg);
            row.setClickable(true);
            row.setFocusable(true);
            row.setDefaultFocusHighlightEnabled(false);

            LinearLeft info = new LinearLeft(QualityActivity.this);
            info.addLine(name, C_TITLE, 20, true);
            info.addLine(desc, C_SUB, 14, false);
            row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

            mValue = text(mLabeler.apply(mIndex), C_SUB, 18, false);
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(-2, -2);
            vp.rightMargin = dp(6);
            row.addView(mValue, vp);
            row.addView(text("›", C_FAINT, 26, false));

            row.setOnFocusChangeListener((v, f) -> onFocus(f, row));
            row.setOnClickListener(v -> step(1));
            row.setOnKeyListener((v, code, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) { step(-1); return true; }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_CENTER
                        || code == KeyEvent.KEYCODE_ENTER) { step(1); return true; }
                return false;
            });
            mView = row;
        }

        private void onFocus(boolean focused, View row) {
            mRowBg.setColor(focused ? C_FOCUS : C_GROUP);
            mValue.setTextColor(focused ? C_ACCENT : C_SUB);
            float scale = focused ? 1.02f : 1f;
            row.animate().scaleX(scale).scaleY(scale).setDuration(180)
                    .setInterpolator(EASE).start();
        }

        void step(int d) {
            mIndex = (mIndex + d + mOptions.length) % mOptions.length;
            mValue.setText(mLabeler.apply(mIndex));
            mOnPick.accept(mIndex);
        }
    }

    private void updateFocus() {
        if (!mRows.isEmpty()) mRows.get(0).mView.requestFocus();
    }

    @Override
    public void onBackPressed() {
        Toast.makeText(this, "画质设置已保存", Toast.LENGTH_SHORT).show();
        finish();
    }

    private TextView text(String s, int color, float sizeDp, boolean medium) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
        t.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return t;
    }

    private static final class LinearLeft extends LinearLayout {
        LinearLeft(Context ctx) {
            super(ctx);
            setOrientation(LinearLayout.VERTICAL);
        }
        void addLine(String s, int color, float sizeDp, boolean medium) {
            TextView t = new TextView(getContext());
            t.setText(s);
            t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
            t.setTextColor(color);
            t.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
            addView(t, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private GradientDrawable rounded(int color, float r) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(r);
        return d;
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private float dpF(float v) { return v * getResources().getDisplayMetrics().density; }
}
