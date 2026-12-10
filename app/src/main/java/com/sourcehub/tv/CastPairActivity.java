package com.sourcehub.tv;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.sourcehub.tv.glass.AuraView;
import com.sourcehub.tv.glass.GlassCapsule;
import com.sourcehub.tv.glass.GlassControl;

/**
 * 电视端投屏配对页：展示配对码、服务状态与设备操作。
 *
 * @author AI-Generated
 */
public class CastPairActivity extends Activity {
    private static final int C_GOLD = 0xFFE8C480;
    private static final int C_CYAN = 0xFF8BE3FF;
    private static final int C_TEXT = 0xFFF2F4F8;
    private static final int C_SUB = 0xFF9AA1AC;
    private static final int C_DIM = 0xFF6E747E;

    private TextView mCodeView;
    private TextView mServiceState;
    private TextView mPairState;
    private ImageView mQrIv;
    private Bitmap mQrBitmap;
    private GlassControl mRefreshBtn;
    private GlassControl mClearBtn;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.setup(this);
        setContentView(buildPage());
        refreshCode();
        mRefreshBtn.postDelayed(() -> mRefreshBtn.requestFocus(), 160);
    }

    @Override protected void onResume() {
        super.onResume();
        updateState();
    }

    /** 构建整页：极光底 + 标题 + 配对卡 + 步骤卡 + 操作区 */
    private FrameLayout buildPage() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF05060A);
        root.addView(new AuraView(this), new FrameLayout.LayoutParams(-1, -1));

        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        sc.setClipToPadding(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipToPadding(false);
        int safe = Ui.safeMarginH(this, 48);
        col.setPadding(safe, dp(4), safe, dp(10));

        col.addView(buildTopBar(), new LinearLayout.LayoutParams(-1, dp(48)));
        col.addView(buildPairCard());
        col.addView(buildQrCard());
        col.addView(buildStepsCard());
        col.addView(buildActions());
        sc.addView(col, new ScrollView.LayoutParams(-1, -2));
        root.addView(sc, new FrameLayout.LayoutParams(-1, -1));
        return root;
    }

    /** 顶栏：返回 + 标题 + 设备名 */
    private LinearLayout buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);

        GlassControl back = new GlassControl(this);
        back.setIcon(2);
        back.setLabel("");
        back.setGhostMode(true);
        back.setNoShadow(true);
        back.setTextColor(0xFFC9CDD4);
        back.setLitTextColor(0xFF101014);
        back.setRadiusPx(dp(12));
        back.setOnClickListener(v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(dp(64), dp(30)));

        TextView title = new TextView(this);
        title.setText("投屏配对");
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(20));
        title.setTextColor(C_TEXT);
        title.setTypeface(Typeface.create("serif", Typeface.BOLD));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = dp(12);
        bar.addView(title, tl);

        TextView sub = new TextView(this);
        sub.setText(CastConfig.deviceName(this));
        sub.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(11));
        sub.setTextColor(C_DIM);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
        sl.leftMargin = dp(16);
        bar.addView(sub, sl);
        return bar;
    }

    /** 主卡：6 位配对码与服务状态 */
    private FrameLayout buildPairCard() {
        FrameLayout card = card();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(32), dp(14), dp(32), dp(14));

        TextView label = new TextView(this);
        label.setText("配对码 · 6 位数字");
        label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(12));
        label.setTextColor(C_GOLD);
        label.setLetterSpacing(0.08f);
        box.addView(label);

        mCodeView = new TextView(this);
        mCodeView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(36));
        mCodeView.setTextColor(C_TEXT);
        mCodeView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        mCodeView.setGravity(Gravity.CENTER);
        mCodeView.setLetterSpacing(0.22f);
        box.addView(mCodeView, new LinearLayout.LayoutParams(-1, -2));

        TextView tip = new TextView(this);
        tip.setText("手机投屏时输入此码，本次启动内有效");
        tip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(12));
        tip.setTextColor(C_DIM);
        tip.setGravity(Gravity.CENTER);
        box.addView(tip, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout status = new LinearLayout(this);
        status.setOrientation(LinearLayout.HORIZONTAL);
        status.setGravity(Gravity.CENTER);
        status.setClipChildren(false);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = dp(10);
        mServiceState = pill("● 服务运行中", C_CYAN);
        mPairState = pill("● 等待配对", C_SUB);
        status.addView(mServiceState, new LinearLayout.LayoutParams(-2, -2));
        status.addView(new View(this), new LinearLayout.LayoutParams(dp(10), -2));
        status.addView(mPairState, new LinearLayout.LayoutParams(-2, -2));
        box.addView(status, sp);

        card.addView(box, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        card.setLayoutParams(lp);
        return card;
    }

    /** 扫码卡：手机扫码直接配对，无需手输 6 位码 */
    private FrameLayout buildQrCard() {
        FrameLayout card = card();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(24), dp(12), dp(24), dp(14));

        QrInfo info = new QrInfo(this);
        info.addLine("手机扫码 · 一键配对", C_GOLD, 12, true);
        info.addLine("扫码后手机点「一键配对」即可连接", C_TEXT, 11, false);
        info.addLine("无需输入 6 位码，与电视同一局域网", C_SUB, 10, false);
        box.addView(info, new LinearLayout.LayoutParams(-1, -2));

        mQrIv = new ImageView(this);
        mQrIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mQrIv.setBackground(rounded(0xFFFFFFFF, 8));
        mQrIv.setContentDescription("手机扫码直接配对二维码");
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(dp(112), dp(112));
        qrLp.gravity = Gravity.CENTER_HORIZONTAL;
        qrLp.topMargin = dp(10);
        box.addView(mQrIv, qrLp);

        card.addView(box, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        card.setLayoutParams(lp);
        return card;
    }

    /** 扫码卡说明文案：整组水平居中 */
    private static final class QrInfo extends LinearLayout {
        QrInfo(android.content.Context ctx) {
            super(ctx);
            setOrientation(LinearLayout.VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            setClipChildren(false);
        }

        void addLine(String text, int color, float sp, boolean bold) {
            TextView t = new TextView(getContext());
            t.setText(text);
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(getContext(), sp));
            t.setTextColor(color);
            t.setGravity(Gravity.CENTER);
            if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            addView(t, new LinearLayout.LayoutParams(-1, -2));
        }

        private float dpF(android.content.Context ctx, double v) {
            return (float) (v * ctx.getResources().getDisplayMetrics().density);
        }
    }

    /** 步骤卡：三步完成连接 */
    private FrameLayout buildStepsCard() {
        FrameLayout card = card();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(32), dp(14), dp(32), dp(16));

        TextView label = new TextView(this);
        label.setText("手机连接三步");
        label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(12));
        label.setTextColor(C_GOLD);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        box.addView(label);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        String[] nums = {"01", "02", "03"};
        String[] texts = {"手机打开投屏入口", "输入上方 6 位配对码", "选择影片送到电视"};
        for (int i = 0; i < nums.length; i++) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            TextView num = new TextView(this);
            num.setText(nums[i]);
            num.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(12));
            num.setTextColor(C_GOLD);
            num.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            item.addView(num);
            TextView txt = new TextView(this);
            txt.setText(texts[i]);
            txt.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(12));
            txt.setTextColor(C_TEXT);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
            tl.topMargin = dp(2);
            item.addView(txt, tl);
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i < nums.length - 1) il.rightMargin = dp(10);
            row.addView(item, il);
        }
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = dp(8);
        box.addView(row, sl);

        card.addView(box, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        card.setLayoutParams(lp);
        return card;
    }

    /** 操作区：刷新配对码为主按钮，清除配对为次按钮 */
    private LinearLayout buildActions() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);

        mRefreshBtn = action("刷新配对码", true);
        mRefreshBtn.setOnClickListener(v -> {
            refreshCode();
            Toast.makeText(this, "配对码已刷新", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        rLp.rightMargin = dp(12);
        row.addView(mRefreshBtn, rLp);

        mClearBtn = action("清除已配对设备", false);
        mClearBtn.setNextFocusLeftId(mRefreshBtn.getId());
        mClearBtn.setNextFocusRightId(mRefreshBtn.getId());
        mRefreshBtn.setNextFocusRightId(mClearBtn.getId());
        mRefreshBtn.setNextFocusLeftId(mClearBtn.getId());
        mClearBtn.setOnClickListener(v -> confirmClear());
        row.addView(mClearBtn, new LinearLayout.LayoutParams(0, dp(40), 1f));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        row.setLayoutParams(lp);
        return row;
    }

    /** 操作按钮：主按钮常亮金色，次按钮聚焦时长出玻璃 */
    private GlassControl action(String text, boolean primary) {
        GlassControl b = new GlassControl(this);
        b.setId(View.generateViewId());
        b.setLabel(text);
        b.setTextSizePx(dpF(13));
        b.setTextColor(primary ? 0xFF101014 : C_SUB);
        b.setLitTextColor(0xFF101014);
        b.setBaseColor(primary ? C_GOLD : 0xB8FFFFFF);
        b.setActiveColor(primary ? 0xFFFFFFFF : 0xF2FFFFFF);
        b.setGhostMode(!primary);
        b.setNoShadow(true);
        b.setRadiusPx(dp(18));
        return b;
    }

    /** 玻璃卡片容器 */
    private FrameLayout card() {
        FrameLayout c = new FrameLayout(this);
        c.setClipChildren(false);
        c.addView(new GlassCapsule(this).strength(0.42f).radius(dp(26)),
                new FrameLayout.LayoutParams(-1, -2));
        return c;
    }

    /** 状态胶囊：文字与圆点同时表达状态 */
    private TextView pill(String text, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(11));
        t.setTextColor(color);
        t.setBackground(rounded(0xFF1E2430, 10000f));
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        return t;
    }

    /** 刷新配对码并同步服务状态 */
    private void refreshCode() {
        String code = CastConfig.newCode(this);
        mCodeView.setText(code);
        renderQr(code);
        updateState();
    }

    /** 生成扫码直连二维码：URL 携带本次启动的配对码 */
    private void renderQr(String code) {
        String url = "http://" + SearchBridge.localIp(this) + ":" + CastServer.HTTP_PORT
                + "/pairpage?code=" + code;
        Api.debug("pair qr " + url);
        new Thread(() -> {
            Bitmap b = SearchBridge.qrBitmap(url, dp(96));
            if (b != null && !isFinishing()) runOnUiThread(() -> {
                mQrBitmap = b;
                mQrIv.setImageBitmap(b);
            });
        }, "pair-qr").start();
        mQrIv.setOnClickListener(v -> {
            if (mQrBitmap == null) return;
            ImageView big = new ImageView(this);
            big.setImageBitmap(mQrBitmap);
            big.setBackgroundColor(0xFFFFFFFF);
            big.setPadding(dp(12), dp(12), dp(12), dp(12));
            AlertDialog d = new AlertDialog.Builder(this).setTitle("扫码直接配对")
                    .setView(big).setPositiveButton("关闭", null).create();
            Ui.fitDialog(d);
            d.show();
        });
    }

    /** 清除配对二次确认 */
    private void confirmClear() {
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("清除已配对设备")
                .setMessage("清除后手机需要重新输入配对码")
                .setPositiveButton("清除", (dlg, w) -> {
                    CastConfig.clearToken(this);
                    Toast.makeText(this, "已清除配对", Toast.LENGTH_SHORT).show();
                    updateState();
                })
                .setNegativeButton("取消", null)
                .create();
        Ui.fitDialog(d);
        d.show();
    }

    /** 刷新服务运行状态与配对状态 */
    private void updateState() {
        boolean running = CastServer.isRunning() || isServiceRunning();
        boolean paired = !CastConfig.token(this).isEmpty();
        mServiceState.setText(running ? "● 服务运行中" : "● 服务启动中…");
        mServiceState.setTextColor(running ? C_CYAN : C_GOLD);
        mPairState.setText(paired ? "● 已配对手机" : "● 等待配对");
        mPairState.setTextColor(paired ? C_CYAN : C_SUB);
        if (running) return;
        Intent i = new Intent(this, CastServer.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i);
        } else {
            startService(i);
        }
    }

    /** 检测投屏服务是否运行 */
    private boolean isServiceRunning() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) return false;
        for (ActivityManager.RunningServiceInfo info : am.getRunningServices(Integer.MAX_VALUE)) {
            if (CastServer.class.getName().equals(info.service.getClassName())) return true;
        }
        return false;
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private float dpF(double v) { return (float) (v * getResources().getDisplayMetrics().density); }

    private GradientDrawable rounded(int color, float r) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(r);
        return d;
    }
}
