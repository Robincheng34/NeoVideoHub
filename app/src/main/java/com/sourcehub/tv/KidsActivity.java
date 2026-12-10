package com.sourcehub.tv;

import android.app.AlertDialog;
import android.content.Intent;
import android.widget.EditText;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.fragment.app.FragmentActivity;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

/** 少儿专区：只展示动漫内容，顶部显示剩余观看时长，超限自动退出 */
public class KidsActivity extends FragmentActivity {

    private LinearLayout grid;
    private TextView remain;
    private TextView status;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.setup(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF07080C);
        setContentView(root);
        root.addView(new com.sourcehub.tv.glass.AuraView(this), new FrameLayout.LayoutParams(-1, -1));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        root.addView(col, new FrameLayout.LayoutParams(-1, -2));

        int safeH = Ui.safeMarginH(this, 48);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(safeH, dp(26), safeH, 0);
        TextView back = new TextView(this);
        back.setText("‹ 返回");
        back.setTextSize(13);
        back.setTextColor(0xFFC9CDD4);
        back.setPadding(dp(10), dp(6), dp(10), dp(6));
        back.setClickable(true);
        back.setFocusable(true);
        back.setOnClickListener(v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(-2, -2));
        TextView title = new TextView(this);
        title.setText("少儿专区");
        title.setTextSize(17);
        title.setTextColor(0xFFEDEFF3);
        title.setTypeface(Typeface.create("serif", Typeface.BOLD));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
        tlp.leftMargin = dp(20);
        bar.addView(title, tlp);
        remain = new TextView(this);
        remain.setTextSize(11);
        remain.setTextColor(0xFFE2B65A);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, -2);
        rlp.leftMargin = dp(24);
        bar.addView(remain, rlp);
        col.addView(bar, new LinearLayout.LayoutParams(-1, dp(64)));

        status = new TextView(this);
        status.setTextSize(11);
        status.setTextColor(0xFF9BA1AB);
        status.setPadding(safeH, 0, safeH, dp(8));
        col.addView(status, new LinearLayout.LayoutParams(-1, -2));

        TextView liveBtn = new TextView(this);
        liveBtn.setText("看儿童电视");
        liveBtn.setTextSize(12);
        liveBtn.setGravity(Gravity.CENTER);
        liveBtn.setPadding(dp(20), dp(10), dp(20), dp(10));
        liveBtn.setBackground(rounded(0xFFE2B65A, 100));
        liveBtn.setTextColor(0xFF0B0D11);
        liveBtn.setClickable(true);
        liveBtn.setFocusable(true);
        liveBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, PlaybackActivity.class);
            i.putExtra("isLive", true);
            startActivity(i);
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
        blp.leftMargin = safeH;
        col.addView(liveBtn, blp);

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setPadding(safeH, dp(20), safeH, dp(48));
        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        sc.setClipChildren(false);
        sc.addView(grid, new ScrollView.LayoutParams(-1, -2));
        col.addView(sc, new LinearLayout.LayoutParams(-1, 0, 1f));

        updateRemain();
        load();
    }

    @Override protected void onResume() {
        super.onResume();
        updateRemain();
        if (KidsMode.isTimeUp(this)) {
            Toast.makeText(this, "今日观看时长已用完", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    /** 退出少儿专区需家长 PIN */
    @Override public void onBackPressed() {
        if (!KidsMode.isOn(this)) { super.onBackPressed(); return; }
        EditText et = new EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        et.setGravity(Gravity.CENTER);
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("家长验证")
                .setMessage("输入 PIN 退出少儿专区")
                .setView(et)
                .setPositiveButton("退出", (dlg, w) -> {
                    if (KidsMode.checkPin(this, et.getText().toString().trim())) {
                        KidsMode.setOn(this, false);
                        finish();
                    } else {
                        Toast.makeText(this, "PIN 错误", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        Ui.fitDialog(d);
        d.show();
    }

    private void updateRemain() {
        remain.setText("剩余 " + KidsMode.remainMin(this) + " 分钟");
        status.setText("每日限额 " + KidsMode.limitMin(this) + " 分钟 · 退出需家长 PIN");
    }

    private void load() {
        new AsyncTask<Void, Void, List<Api.Movie>>() {
            @Override protected List<Api.Movie> doInBackground(Void... v) {
                try { return Api.shelf(4, "3", "1", 1, 20); }
                catch (Exception e) { return null; }
            }
            @Override protected void onPostExecute(List<Api.Movie> items) {
                if (items == null || items.isEmpty()) {
                    status.setText("内容加载失败，请检查网络");
                    return;
                }
                render(items);
            }
        }.execute();
    }

    private void render(List<Api.Movie> items) {
        grid.removeAllViews();
        final int cols = 5;
        LinearLayout row = null;
        int inRow = 0;
        for (Api.Movie m : items) {
            if (row == null || inRow == cols) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setClipChildren(false);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
                if (inRow > 0 || grid.getChildCount() > 0) rp.topMargin = dp(12);
                grid.addView(row, rp);
                inRow = 0;
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (inRow < cols - 1) lp.rightMargin = dp(12);
            row.addView(buildCard(m), lp);
            inRow++;
        }
    }

    private View buildCard(final Api.Movie m) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setClipChildren(false);
        item.setFocusable(true);
        item.setClickable(true);
        item.setDefaultFocusHighlightEnabled(false);
        item.setPadding(dp(5), dp(5), dp(5), dp(5));
        FrameLayout box = new FrameLayout(this);
        box.setBackground(rounded(0xFF1C1C1E, 10));
        box.setClipToOutline(true);
        PosterFitView ph = new PosterFitView(this);
        ph.setCornerRadius(dp(10));
        box.addView(ph, new FrameLayout.LayoutParams(-1, -1));
        item.addView(box, new LinearLayout.LayoutParams(-1, dp(210)));
        TextView t = new TextView(this);
        t.setText(m.name);
        t.setTextSize(11);
        t.setTextColor(0xFFEDEFF3);
        t.setTypeface(Typeface.create("serif", Typeface.BOLD));
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = dp(6);
        item.addView(t, tlp);
        loadPoster(ph, m.pic);
        item.setOnClickListener(v -> DetailActivity.open(this, m, ph));
        return item;
    }

    private GradientDrawable rounded(int color, float r) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp((int) r));
        d.setColor(color);
        return d;
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private void loadPoster(final PosterFitView pv, final String url) {
        if (url == null || url.isEmpty()) return;
        new AsyncTask<Void, Void, Bitmap>() {
            @Override protected Bitmap doInBackground(Void... v) {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(12000);
                    c.setReadTimeout(12000);
                    InputStream in = c.getInputStream();
                    Bitmap b = BitmapFactory.decodeStream(in);
                    in.close();
                    return b;
                } catch (Exception e) { return null; }
            }
            @Override protected void onPostExecute(Bitmap b) { if (b != null) pv.setBitmap(b); }
        }.execute();
    }
}
