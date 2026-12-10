package com.sourcehub.tv;

import android.content.Intent;
import androidx.fragment.app.FragmentActivity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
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
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

/** 观看历史：按时间倒序展示播放过的内容与进度，点击回详情页续播 */
public class HistoryActivity extends FragmentActivity {

    private LinearLayout grid;
    private TextView empty;
    private TextView title;
    private TextView tabHistory, tabFav;
    private boolean favMode;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.setup(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF07080C);
        setContentView(root);

        // 极光底：给玻璃一点可折射的内容，纯黑底玻璃只会变灰块
        root.addView(new com.sourcehub.tv.glass.AuraView(this), new FrameLayout.LayoutParams(-1, -1));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(26), 0, 0);
        root.addView(col, new FrameLayout.LayoutParams(-1, -2));

        // 顶栏：返回 + 标题
        int safeH = Ui.safeMarginH(this, 48);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);
        bar.setPadding(safeH, 0, safeH, 0);
        com.sourcehub.tv.glass.GlassControl back = new com.sourcehub.tv.glass.GlassControl(this);
        back.setLabel("");
        back.setIcon(2);
        back.setGhostMode(true);
        back.setNoShadow(true);
        back.setTextSizePx(dpF(11.5));
        back.setTextColor(0xFFC9CDD4);
        back.setRadiusPx(dp(15));
        back.setOnClickListener(v -> finish());
LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(dp(56), dp(30));
        bar.addView(back, backLp);
        TextView title = new TextView(this);
        title.setText("观看历史");
        title.setTextSize(15);
        title.setTextColor(0xFFEDEFF3);
        title.setTypeface(Typeface.create("serif", Typeface.BOLD));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = dp(20);
        bar.addView(title, tl);
        TextView logBtn = new TextView(this);
        logBtn.setText("日志");
        logBtn.setTextSize(11);
        logBtn.setTextColor(0xFF9BA1AB);
        logBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        logBtn.setClickable(true);
        logBtn.setFocusable(true);
        logBtn.setOnClickListener(v -> {
            try {
                startActivity(android.content.Intent.createChooser(Api.shareLogIntent(this), "导出日志"));
            } catch (Exception e) {
                android.widget.Toast.makeText(this, "没有可用的分享应用", android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(-2, -2);
        logLp.leftMargin = dp(12);
        bar.addView(logBtn, logLp);
        TextView exportBtn = new TextView(this);
        exportBtn.setText("导出进度");
        exportBtn.setTextSize(11);
        exportBtn.setTextColor(0xFF9BA1AB);
        exportBtn.setPadding(dp(8), dp(6), dp(8), dp(6));
        exportBtn.setClickable(true);
        exportBtn.setFocusable(true);
        exportBtn.setOnClickListener(v -> exportProgress());
        LinearLayout.LayoutParams expLp = new LinearLayout.LayoutParams(-2, -2);
        expLp.leftMargin = dp(12);
        bar.addView(exportBtn, expLp);
        TextView importBtn = new TextView(this);
        importBtn.setText("导入进度");
        importBtn.setTextSize(11);
        importBtn.setTextColor(0xFF9BA1AB);
        importBtn.setPadding(dp(8), dp(6), dp(8), dp(6));
        importBtn.setClickable(true);
        importBtn.setFocusable(true);
        importBtn.setOnClickListener(v -> importProgress());
        LinearLayout.LayoutParams impLp = new LinearLayout.LayoutParams(-2, -2);
        impLp.leftMargin = dp(12);
        bar.addView(importBtn, impLp);
        col.addView(bar, new LinearLayout.LayoutParams(-1, dp(52)));

        // 双 Tab：观看历史 / 我的追剧
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(safeH, 0, safeH, dp(8));
        tabHistory = makeTab("观看历史", true);
        tabFav = makeTab("我的追剧", false);
        LinearLayout.LayoutParams tbp = new LinearLayout.LayoutParams(dp(120), dp(32));
        tbp.rightMargin = dp(10);
        tabs.addView(tabHistory, tbp);
        tabs.addView(tabFav, new LinearLayout.LayoutParams(dp(120), dp(32)));
        col.addView(tabs, new LinearLayout.LayoutParams(-1, -2));

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setPadding(safeH, dp(16), safeH, dp(48));
        ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        sc.setClipChildren(false);
        sc.setClipToPadding(false);
        sc.addView(grid, new ScrollView.LayoutParams(-1, -2));
        col.addView(sc, new LinearLayout.LayoutParams(-1, -2));

        empty = new TextView(this);
        empty.setText("还没有观看记录");
        empty.setTextSize(12);
        empty.setTextColor(0xFF9BA1AB);
        empty.setGravity(Gravity.CENTER);
        root.addView(empty, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));

        favMode = getIntent() != null && getIntent().getBooleanExtra("favMode", false);
        if (favMode) switchTabs();
        render();
    }

    private TextView makeTab(String label, boolean on) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(11);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(10), dp(6), dp(10), dp(6));
        t.setBackground(capsule(on ? 0xFFE2B65A : 0xFF24272E));
        t.setTextColor(on ? 0xFF0B0D11 : 0xFFC9CDD4);
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(v -> {
            favMode = "我的追剧".equals(label);
            switchTabs();
            grid.post(this::render);   // 下一帧渲染，避免与触摸派发同帧阻塞导致 ANR
        });
        return t;
    }

    private void switchTabs() {
        applyTab(tabHistory, !favMode);
        applyTab(tabFav, favMode);
        title.setText(favMode ? "我的追剧" : "观看历史");
        empty.setText(favMode ? "还没有追剧，去详情页点「追剧」" : "还没有观看记录");
    }

    private void applyTab(TextView t, boolean on) {
        t.setBackground(capsule(on ? 0xFFE2B65A : 0xFF24272E));
        t.setTextColor(on ? 0xFF0B0D11 : 0xFFC9CDD4);
    }

    private void render() {
        if (favMode) { renderFav(); return; }
        List<HistoryStorage.Entry> items = HistoryStorage.list(this);
        if (items.isEmpty()) {
            empty.setVisibility(View.VISIBLE);
            return;
        }
        empty.setVisibility(View.GONE);
        grid.removeAllViews();

        final int cols = 5;
        LinearLayout row = null;
        int inRow = 0;
        for (HistoryStorage.Entry e : items) {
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
            row.addView(buildCard(e), lp);
            inRow++;
        }
        if (row != null && inRow > 0 && inRow < cols) {
            for (int k = inRow; k < cols; k++) {
                LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, 1, 1f);
                if (k < cols - 1) spLp.rightMargin = dp(12);
                row.addView(new android.widget.Space(this), spLp);
            }
        }
    }

    /** 我的追剧：收藏列表，显示收藏时集数与当前集数更新提示 */
    private void renderFav() {
        List<FavoritesStorage.Entry> items = FavoritesStorage.list(this);
        if (items.isEmpty()) { empty.setVisibility(View.VISIBLE); return; }
        empty.setVisibility(View.GONE);
        grid.removeAllViews();
        final int cols = 5;
        LinearLayout row = null;
        int inRow = 0;
        for (FavoritesStorage.Entry e : items) {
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
            row.addView(buildFavCard(e), lp);
            inRow++;
        }
        if (row != null && inRow > 0 && inRow < cols) {
            for (int k = inRow; k < cols; k++) {
                LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, 1, 1f);
                if (k < cols - 1) spLp.rightMargin = dp(12);
                row.addView(new android.widget.Space(this), spLp);
            }
        }
    }

    private View buildFavCard(final FavoritesStorage.Entry e) {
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
        com.sourcehub.tv.glass.GlassRing ring =
                new com.sourcehub.tv.glass.GlassRing(this).radius(dp(10)).accent(0xFFE8C480);
        ring.setAlpha(0f);
        box.addView(ring, new FrameLayout.LayoutParams(-1, -1));
        item.addView(box, new LinearLayout.LayoutParams(-1, dp(210)));
        TextView t = new TextView(this);
        t.setText(e.name);
        t.setTextSize(11);
        t.setTextColor(0xFFEDEFF3);
        t.setTypeface(Typeface.create("serif", Typeface.BOLD));
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = dp(6);
        item.addView(t, tlp);
        TextView ep = new TextView(this);
        ep.setText(e.epCount > 0 ? ("追剧时 " + e.epCount + " 集 · 点进去看更新") : "点击继续追剧");
        ep.setTextSize(9.5f);
        ep.setTextColor(0xFF9BA1AB);
        item.addView(ep, new LinearLayout.LayoutParams(-1, -2));
        loadPoster(ph, e.pic);
        item.setOnFocusChangeListener((v, f) -> {
            v.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f)
                    .setDuration(220).start();
            box.setElevation(f ? dp(18) : 0);
            ring.animate().alpha(f ? 1f : 0f).setDuration(180).start();
            t.setTextColor(f ? 0xFFE2B65A : 0xFFEDEFF3);
        });
        item.setOnClickListener(v -> {
            Api.Movie m = new Api.Movie();
            m.id = e.id;
            m.name = e.name;
            m.pic = e.pic;
            DetailActivity.open(this, m, ph);
        });
        return item;
    }

    private View buildCard(final HistoryStorage.Entry e) {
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
        com.sourcehub.tv.glass.GlassRing ring =
                new com.sourcehub.tv.glass.GlassRing(this).radius(dp(10)).accent(0xFFE8C480);
        ring.setAlpha(0f);
        box.addView(ring, new FrameLayout.LayoutParams(-1, -1));
        item.addView(box, new LinearLayout.LayoutParams(-1, dp(210)));

        TextView t = new TextView(this);
        t.setText(e.name);
        t.setTextSize(11);
        t.setTextColor(0xFFEDEFF3);
        t.setTypeface(Typeface.create("serif", Typeface.BOLD));
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = dp(6);
        item.addView(t, tlp);

        TextView ep = new TextView(this);
        ep.setText(e.ep.isEmpty() ? "已观看" : "看到 " + e.ep + " · " + e.percent() + "%");
        ep.setTextSize(9.5f);
        ep.setTextColor(0xFF9BA1AB);
        item.addView(ep, new LinearLayout.LayoutParams(-1, -2));

        // 进度条：底条 + 前条按比例权重
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        View bgv = new View(this);
        GradientDrawable bgd = new GradientDrawable();
        bgd.setCornerRadius(dp(2));
        bgd.setColor(0x26FFFFFF);
        bgv.setBackground(bgd);
        int pct = Math.max(2, e.percent());
        bar.addView(bgv, new LinearLayout.LayoutParams(0, -1, 100 - pct));
        View fgv = new View(this);
        GradientDrawable fgd = new GradientDrawable();
        fgd.setCornerRadius(dp(2));
        fgd.setColor(0xFFE2B65A);
        fgv.setBackground(fgd);
        bar.addView(fgv, new LinearLayout.LayoutParams(0, -1, pct));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(3));
        blp.topMargin = dp(5);
        item.addView(bar, blp);

        loadPoster(ph, e.pic);

        item.setOnFocusChangeListener((v, f) -> {
            v.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f)
                    .setDuration(220).start();
            box.setElevation(f ? dp(18) : 0);
            ring.animate().alpha(f ? 1f : 0f).setDuration(180).start();
            t.setTextColor(f ? 0xFFE2B65A : 0xFFEDEFF3);
        });
        item.setOnClickListener(v -> {
            Api.Movie m = new Api.Movie();
            m.id = e.id;
            m.name = e.name;
            m.pic = e.pic;
            DetailActivity.open(this, m, ph);
        });
        return item;
    }

    private GradientDrawable rounded(int color, float r) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp((int) r));
        d.setColor(color);
        return d;
    }

    /** 胶囊圆角背景 */
    private GradientDrawable capsule(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(10000f);
        d.setColor(color);
        return d;
    }

    private java.io.File progressFile() {
        java.io.File dir = getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS);
        return new java.io.File(dir, "neo-progress.json");
    }

    /** 导出进度到应用下载目录（无 SAF 依赖，TV 可用；文件可经 adb / U 盘跨设备传输） */
    private void exportProgress() {
        try {
            java.io.File f = progressFile();
            java.io.FileOutputStream out = new java.io.FileOutputStream(f);
            out.write(ProgressSync.exportJson(this).getBytes("UTF-8"));
            out.close();
            Toast.makeText(this, "进度已导出：" + f.getName(), Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "导出失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** 从应用下载目录导入进度 */
    private void importProgress() {
        try {
            java.io.File f = progressFile();
            if (!f.exists()) {
                Toast.makeText(this, "未找到 progress 文件", Toast.LENGTH_SHORT).show();
                return;
            }
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            int cnt = ProgressSync.importJson(this, new String(bos.toByteArray(), "UTF-8"));
            Toast.makeText(this, cnt < 0 ? "文件格式错误" : ("已导入 " + cnt + " 条进度"),
                    Toast.LENGTH_SHORT).show();
            render();
        } catch (Exception e) {
            Toast.makeText(this, "导入失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
    private float dpF(double v) { return (float) (v * getResources().getDisplayMetrics().density); }

    private void loadPoster(final PosterFitView pv, final String url) {
        if (url == null || url.isEmpty()) return;
        new AsyncTask<Void, Void, Bitmap>() {
            @Override protected Bitmap doInBackground(Void... v) {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(12000);
                    c.setReadTimeout(12000);
                    InputStream in = c.getInputStream();
                    Bitmap b = decodeScaled(in, 480);
                    in.close();
                    return b;
                } catch (Exception e) { return null; }
            }
            @Override protected void onPostExecute(Bitmap b) { if (b != null) pv.setBitmap(b); }
        }.execute();
    }

    private static Bitmap decodeScaled(InputStream in, int targetW) {
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            byte[] data = bos.toByteArray();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0) return null;
            int sample = 1;
            while (o.outWidth / (sample * 2) >= targetW) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
        } catch (Exception e) { return null; }
    }
}
