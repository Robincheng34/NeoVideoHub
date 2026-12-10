package com.sourcehub.tv;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * 投屏面板：发现在线电视、配对码校验、推送播放与反向遥控。
 *
 * @author AI-Generated
 */
public class CastDialog extends Dialog {
    private final Context mCtx;
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private LinearLayout mDeviceBox;
    private TextView mStatus;
    private CastClient.Device mSelected;
    private int mId;
    private String mNid, mName, mPic, mEp;
    private int mEpIndex;
    private long mPosMs;

    public CastDialog(Context ctx, int id, String nid, String name, String pic,
                      String ep, int epIndex, long posMs) {
        super(ctx, android.R.style.Theme_Translucent_NoTitleBar);
        mCtx = ctx;
        mId = id;
        mNid = nid;
        mName = name;
        mPic = pic;
        mEp = ep;
        mEpIndex = epIndex;
        mPosMs = posMs;
        setContentView(buildView());
        Window w = getWindow();
        if (w != null) {
            w.setLayout(FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT);
            w.setDimAmount(0.65f);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        setCanceledOnTouchOutside(true);
        Ui.fitDialog(this);
        discover();
    }

    /** 构建面板视图 */
    private View buildView() {
        FrameLayout root = new FrameLayout(mCtx);
        root.setBackgroundColor(0x90000000);
        root.setOnClickListener(v -> dismiss());

        LinearLayout card = new LinearLayout(mCtx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(rounded(0xFF1B1E24, 20));
        card.setPadding(dp(28), dp(24), dp(28), dp(24));
        card.setOnClickListener(v -> { });
        int w = Math.min(dp(520), (int) (mCtx.getResources().getDisplayMetrics().widthPixels * 0.86f));
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(w,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(card, cardLp);

        TextView title = new TextView(mCtx);
        title.setText("投放到电视");
        title.setTextSize(18);
        title.setTextColor(0xFFF2F4F8);
        title.setGravity(Gravity.CENTER);
        card.addView(title, new LinearLayout.LayoutParams(-1, -2));

        mStatus = new TextView(mCtx);
        mStatus.setText("正在搜索同一局域网的电视…");
        mStatus.setTextSize(12);
        mStatus.setTextColor(0xFF9AA1AC);
        mStatus.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
        stLp.topMargin = dp(6);
        stLp.bottomMargin = dp(16);
        card.addView(mStatus, stLp);

        mDeviceBox = new LinearLayout(mCtx);
        mDeviceBox.setOrientation(LinearLayout.VERTICAL);
        card.addView(mDeviceBox, new LinearLayout.LayoutParams(-1, -2));

        TextView hint = new TextView(mCtx);
        hint.setText("请确保电视已开机且投屏服务已开启");
        hint.setTextSize(11);
        hint.setTextColor(0xFF6F7681);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(-1, -2);
        hLp.topMargin = dp(14);
        card.addView(hint, hLp);
        return root;
    }

    /** 发起 UDP 发现 */
    private void discover() {
        CastClient.discoverAsync(new CastClient.DiscoverCb() {
            @Override public void onFound(CastClient.Device d) {
                mUi.post(() -> addDevice(d));
            }
            @Override public void onDone(List<CastClient.Device> list) {
                mUi.post(() -> {
                    if (list.isEmpty()) {
                        mStatus.setText("未发现在线电视，请检查网络与电视投屏服务");
                    } else {
                        mStatus.setText("发现 " + list.size() + " 台电视，点击连接");
                    }
                });
            }
        });
    }

    /** 添加设备卡片 */
    private void addDevice(CastClient.Device d) {
        TextView item = new TextView(mCtx);
        item.setText(d.name + "\n" + d.ip + (d.paired ? "  · 已配对" : "  · 未配对"));
        item.setTextSize(13);
        item.setTextColor(0xFFE6E9EE);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(16), dp(12), dp(16), dp(12));
        item.setBackground(rounded(0xFF2A2E36, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        mDeviceBox.addView(item, lp);
        item.setOnClickListener(v -> connect(d));
    }

    /** 连接设备：已配对直接推送，未配对弹出配对码输入 */
    private void connect(CastClient.Device d) {
        mSelected = d;
        String token = CastClient.token(mCtx, d.ip);
        if (!token.isEmpty()) {
            sendPlay();
        } else {
            showPairInput();
        }
    }

    /** 弹出配对码输入框 */
    private void showPairInput() {
        LinearLayout box = new LinearLayout(mCtx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(20), dp(24), dp(20));
        box.setBackground(rounded(0xFF22262D, 16));
        TextView t = new TextView(mCtx);
        t.setText("输入电视上显示的 6 位配对码");
        t.setTextSize(14);
        t.setTextColor(0xFFE6E9EE);
        box.addView(t);
        EditText et = new EditText(mCtx);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setMaxLines(1);
        et.setTextColor(0xFFF2F4F8);
        et.setHint("000000");
        et.setGravity(Gravity.CENTER);
        et.setTextSize(22);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(-1, -2);
        etLp.topMargin = dp(12);
        box.addView(et, etLp);
        TextView ok = new TextView(mCtx);
        ok.setText("确认配对");
        ok.setTextSize(14);
        ok.setTextColor(0xFF0B0D11);
        ok.setBackground(rounded(0xFFE2B65A, 22));
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(-1, -2);
        okLp.topMargin = dp(14);
        box.addView(ok, okLp);
        final Dialog pairDlg = new Dialog(mCtx, android.R.style.Theme_Translucent_NoTitleBar);
        pairDlg.setContentView(box);
        ok.setOnClickListener(v -> {
            String code = et.getText().toString().trim();
            if (code.length() != 6) {
                Toast.makeText(mCtx, "请输入 6 位配对码", Toast.LENGTH_SHORT).show();
                return;
            }
            String token = CastClient.pair(mCtx, mSelected.ip, code);
            if (token.isEmpty()) {
                Toast.makeText(mCtx, "配对失败，请确认电视上的配对码", Toast.LENGTH_SHORT).show();
                return;
            }
            pairDlg.dismiss();
            Toast.makeText(mCtx, "配对成功", Toast.LENGTH_SHORT).show();
            sendPlay();
        });
        Ui.fitDialog(pairDlg);
        pairDlg.show();
    }

    /** 推送当前播放内容到电视 */
    private void sendPlay() {
        boolean ok = CastClient.play(mCtx, mSelected.ip, mId, mNid, mName,
                mPic, mEp, mEpIndex, mPosMs);
        Toast.makeText(mCtx, ok ? "已发送到 " + mSelected.name : "发送失败，请检查电视连接",
                Toast.LENGTH_SHORT).show();
        if (ok) showRemote();
    }

    /** 显示反向遥控面板 */
    private void showRemote() {
        LinearLayout remote = new LinearLayout(mCtx);
        remote.setOrientation(LinearLayout.HORIZONTAL);
        remote.setGravity(Gravity.CENTER);
        String[] labels = {"暂停", "播放", "-10s", "+10s", "下一集"};
        final String[] actions = {"pause", "play", "seek", "seek", "next"};
        final long[] values = {0, 0, -10000, 10000, 0};
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView b = new TextView(mCtx);
            b.setText(labels[i]);
            b.setTextSize(12);
            b.setTextColor(0xFFE6E9EE);
            b.setBackground(rounded(0xFF343941, 18));
            b.setPadding(dp(12), dp(9), dp(12), dp(9));
            b.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = i < labels.length - 1 ? dp(6) : 0;
            remote.addView(b, lp);
            b.setOnClickListener(v -> {
                boolean ok = CastClient.command(mCtx, mSelected.ip, actions[idx], values[idx]);
                if (!ok) Toast.makeText(mCtx, "电视连接已断开", Toast.LENGTH_SHORT).show();
            });
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(16);
        mDeviceBox.removeAllViews();
        mDeviceBox.addView(remote, lp);
        mStatus.setText("正在 " + mSelected.name + " 上播放 · 可用下方遥控");
    }

    private int dp(float v) { return Math.round(v * mCtx.getResources().getDisplayMetrics().density); }

    private GradientDrawable rounded(int color, float r) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(r));
        return d;
    }
}
