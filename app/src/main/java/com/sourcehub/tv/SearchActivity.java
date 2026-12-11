package com.sourcehub.tv;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.util.LruCache;
import androidx.fragment.app.FragmentActivity;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 搜索：软键盘输入关键词，结果网格展示（常规电视视频软件交互） */
public class SearchActivity extends FragmentActivity {
    private static final int CMS_DEADLINE_MS = 6000;
    private static final ExecutorService NET = Executors.newFixedThreadPool(12);
    private static final LruCache<String, Bitmap> POSTER_CACHE =
            new LruCache<>((int) (Runtime.getRuntime().maxMemory() / 8));

    private LinearLayout grid;
    private TextView empty, hint;
    private EditText input;
    private String lastQuery = "";
    private LinearLayout suggestions;
    private String mSid = "";
    private Bitmap mQrBitmap;
    private volatile boolean mDestroyed;
    private int mSearchSeq;
    private List<Api.Movie> mPhoneMovies = new ArrayList<>();

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.setup(this);
        if (!CastServer.isRunning()) startService(new Intent(this, CastServer.class));
        mSid = SearchBridge.newSession();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF07080C);
        setContentView(root);

        root.addView(new com.sourcehub.tv.glass.AuraView(this), new FrameLayout.LayoutParams(-1, -1));

        // 整页滚动：顶栏 + 结果都在同一个 ScrollView 里，上滑时整页一起滚走，
        // 顶栏滑出屏幕、结果占满全屏，不会出现「结果挤在底部小块区域」。
        ScrollView page = new ScrollView(this);
        page.setVerticalScrollBarEnabled(false);
        page.setFillViewport(true);
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        page.addView(col, new ScrollView.LayoutParams(-1, -2));

        // 顶栏：返回箭头 + 输入框 + 放大镜搜索按钮
        int safeH = Ui.safeMarginH(this, 48);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        bar.setPadding(safeH, dp(26), safeH, dp(0));

        com.sourcehub.tv.glass.GlassControl back = new com.sourcehub.tv.glass.GlassControl(this);
        back.setLabel("");
        back.setIcon(2);
        back.setGhostMode(true);
        back.setNoShadow(true);
        back.setTextColor(0xFFC9CDD4);
        back.setLitTextColor(0xFF101014);
        back.setRadiusPx(dp(12));
        back.setOnClickListener(v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(dp(64), dp(26)));

        input = new EditText(this);
        input.setHint("输入影片名 / 演员名");
        input.setTextColor(0xFF15181D);
        input.setHintTextColor(0xB3272E36);
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dpF(14));
        input.setTypeface(Typeface.create("serif", Typeface.BOLD));
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setBackground(null);
        input.setPadding(dp(18), dp(6), dp(18), dp(6));
        // 输入框坐在一块奶白玻璃上：字与玻璃同一层，空输入时也像一颗玻璃胶囊
        FrameLayout inputShell = new FrameLayout(this);
        inputShell.setClipChildren(false);
        com.sourcehub.tv.glass.GlassCapsule inputBg =
                new com.sourcehub.tv.glass.GlassCapsule(this).strength(0.62f).frost(0.55f).radius(dp(20));
        inputShell.addView(inputBg, new FrameLayout.LayoutParams(-1, -1));
        inputShell.addView(input, new FrameLayout.LayoutParams(-1, -1));
        input.setOnFocusChangeListener((v, f) -> inputBg.strength(f ? 0.95f : 0.62f));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(0, dp(40), 1f);
        il.leftMargin = dp(16);
        bar.addView(inputShell, il);
        // 搜索按钮：平时只有放大镜，选中时才长出一块白玻璃
        com.sourcehub.tv.glass.GlassControl go = new com.sourcehub.tv.glass.GlassControl(this);
        go.setIcon(0);
        go.setLabel("");
        go.setTextSizePx(dpF(12));
        go.setGhostMode(true);
        go.setNoShadow(true);
        go.setTextColor(0xFFC9CDD4);
        go.setLitTextColor(0xFF101014);
        go.setBaseColor(0x1AFFFFFF);
        go.setActiveColor(0xF2FFFFFF);
        go.setRadiusPx(dp(15));
        go.setOnClickListener(v -> doSearch());
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(dp(44), dp(30));
        gl.leftMargin = dp(12);
        bar.addView(go, gl);

        col.addView(bar, new LinearLayout.LayoutParams(-1, dp(104)));

        LinearLayout qrRow = new LinearLayout(this);
        qrRow.setOrientation(LinearLayout.HORIZONTAL);
        qrRow.setGravity(Gravity.CENTER_VERTICAL);
        qrRow.setPadding(safeH, dp(6), safeH, dp(2));
        TextView qrTip = new TextView(this);
        qrTip.setText("手机扫码输入\n输入内容实时显示在电视搜索框");
        qrTip.setTextSize(11);
        qrTip.setTextColor(0xFF9BA1AB);
        qrTip.setLineSpacing(dp(4), 1f);
        qrRow.addView(qrTip, new LinearLayout.LayoutParams(0, -2, 1f));
        ImageView qrIv = new ImageView(this);
        qrIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrIv.setBackground(rounded(0xFFFFFFFF, 10));
        qrIv.setFocusable(true);
        qrIv.setClickable(true);
        qrIv.setContentDescription("手机扫码输入二维码");
        String qrUrl = "http://" + SearchBridge.localIp(this) + ":" + CastServer.HTTP_PORT
                + "/searchpage?sid=" + mSid;
        NET.execute(() -> {
            Bitmap b = SearchBridge.qrBitmap(qrUrl, dp(180));
            if (b == null || mDestroyed) return;
            mQrBitmap = b;
            runOnUiThread(() -> qrIv.setImageBitmap(b));
        });
        Api.debug("search qr " + qrUrl);
        qrIv.setOnClickListener(v -> {
            if (mQrBitmap == null) return;
            ImageView big = new ImageView(this);
            big.setImageBitmap(mQrBitmap);
            big.setBackgroundColor(0xFFFFFFFF);
            big.setPadding(dp(12), dp(12), dp(12), dp(12));
            AlertDialog d = new AlertDialog.Builder(this).setTitle("手机扫码输入")
                    .setView(big).setPositiveButton("关闭", null).create();
            Ui.fitDialog(d);
            d.show();
        });
        qrRow.addView(qrIv, new LinearLayout.LayoutParams(dp(76), dp(76)));
        col.addView(qrRow, new LinearLayout.LayoutParams(-1, -2));
        startPhoneSync();

        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { doSearch(); return true; }
            return false;
        });

        hint = new TextView(this);
        hint.setText("遥控器输入或手机扫码输入，点放大镜开始");
        hint.setTextSize(10);
        hint.setTextColor(0xFF6E747E);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-1, -2);
        hl.leftMargin = safeH;
        hl.rightMargin = safeH;
        col.addView(hint, hl);

        suggestions = new LinearLayout(this);
        suggestions.setOrientation(LinearLayout.VERTICAL);
        suggestions.setClipChildren(false);
        suggestions.setPadding(safeH, dp(14), safeH, 0);
        col.addView(suggestions, new LinearLayout.LayoutParams(-1, -2));

        empty = new TextView(this);
        empty.setVisibility(View.GONE);
        empty.setTextSize(12);
        empty.setTextColor(0xFF9BA1AB);
        empty.setGravity(Gravity.CENTER);

        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setPadding(safeH, dp(16), safeH, dp(48));
        // 结果网格直接进整页 col，不再单独包一层 ScrollView
        col.addView(grid, new LinearLayout.LayoutParams(-1, -2));
        root.addView(empty, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        renderSuggestions();
        input.setFocusable(true);
        input.setFocusableInTouchMode(true);
        input.postDelayed(() -> input.requestFocus(), 120);
    }

    /** 历史搜索 + 热门搜索词云，点击热词直接搜索 */
    private void renderSuggestions() {
        suggestions.removeAllViews();
        List<String> history = SearchHistoryStorage.list(this);
        if (!history.isEmpty()) {
            suggestions.addView(sectionLabel("历史搜索", true));
            suggestions.addView(wordRow(history.subList(0, Math.min(8, history.size()))));
        }
        NET.execute(() -> {
            List<String> hot = Api.hotSearch();
            if (hot == null || hot.isEmpty() || mDestroyed) return;
            runOnUiThread(() -> {
                suggestions.addView(sectionLabel("热门搜索", false));
                suggestions.addView(wordRow(hot.subList(0, Math.min(10, hot.size()))));
            });
        });
    }

    private TextView sectionLabel(String text, boolean withClear) {
        TextView t = new TextView(this);
        t.setText(withClear ? (text + "   · 清空") : text);
        t.setTextSize(11);
        t.setTextColor(0xFFE2B65A);
        t.setTypeface(Typeface.create("serif", Typeface.BOLD));
        t.setPadding(0, dp(4), 0, dp(8));
        if (withClear) {
            t.setOnClickListener(v -> {
                SearchHistoryStorage.clear(this);
                renderSuggestions();
            });
        }
        return t;
    }

    private LinearLayout wordRow(List<String> words) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        for (String w : words) {
            TextView chip = new TextView(this);
            chip.setText(w);
            chip.setTextSize(10);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(14), dp(8), dp(14), dp(8));
            chip.setBackground(rounded(0xFF24272E, 14));
            chip.setTextColor(0xFFC9CDD4);
            chip.setClickable(true);
            chip.setFocusable(true);
            chip.setOnClickListener(v -> {
                input.setText(w);
                lastQuery = "";
                doSearch();
            });
            chip.setOnFocusChangeListener((v, f) -> {
                chip.setTextColor(f ? 0xFF0B0D11 : 0xFFC9CDD4);
                ((android.graphics.drawable.GradientDrawable) chip.getBackground())
                        .setColor(f ? 0xFFE2B65A : 0xFF24272E);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(30));
            lp.rightMargin = dp(8);
            lp.bottomMargin = dp(4);
            row.addView(chip, lp);
        }
        return row;
    }

    @Override protected void onDestroy() {
        mDestroyed = true;
        SearchBridge.remove(mSid);
        super.onDestroy();
    }

    /** 手机扫码会话：文本变化立即写入搜索框，搜索指令直接触发检索 */
    private void startPhoneSync() {
        Thread t = new Thread(() -> {
            int v = 0;
            while (!mDestroyed) {
                try {
                    JSONObject j = new JSONObject(SearchBridge.poll(mSid, v));
                    if (j.optBoolean("expired", false)) break;
                    v = j.optInt("v", v);
                    final String text = j.optString("text", "");
                    final int go = j.optInt("go", 0);
                    final boolean fire = go > 0 && j.optInt("ack", 0) < go;
                    if (fire) SearchBridge.ack(mSid, go);
                    final int pick = j.optInt("pick", 0);
                    final int pickIdx = j.optInt("pickIdx", -1);
                    final boolean openPick = pick > 0 && j.optInt("pickAck", 0) < pick;
                    if (openPick) SearchBridge.ackPick(mSid, pick);
                    final boolean changed = !text.equals(input.getText().toString());
                    if (!changed && !fire && !openPick) continue;
                    runOnUiThread(() -> {
                        if (mDestroyed) return;
                        if (changed) {
                            input.setText(text);
                            input.setSelection(text.length());
                        }
                        if (fire) doSearch(true);
                        if (openPick && pickIdx >= 0 && pickIdx < mPhoneMovies.size()) {
                            DetailActivity.open(this, mPhoneMovies.get(pickIdx), null);
                        }
                    });
                } catch (JSONException e) {
                    Api.debug("phone sync parse fail " + e.getMessage());
                }
            }
        }, "search-phone-sync");
        t.setDaemon(true);
        t.start();
    }

    private void doSearch() {
        doSearch(false);
    }

    private void doSearch(boolean force) {
        String kw = input.getText().toString().trim();
        if (kw.isEmpty() || (!force && kw.equals(lastQuery))) return;
        lastQuery = kw;
        SearchHistoryStorage.save(this, kw);
        hint.setText("正在搜索：" + kw);
        empty.setVisibility(View.GONE);
        grid.removeAllViews();
        input.clearFocus();
        // 收起软键盘，避免挡住结果
        try {
            android.view.inputmethod.InputMethodManager im =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (im != null) im.hideSoftInputFromWindow(input.getWindowToken(), 0);
        } catch (Exception ignore) { }
        final int seq = ++mSearchSeq;
        NET.execute(() -> {
            List<Api.Movie> result;
            try { result = Api.search(kw); } catch (Exception e) {
                Api.debug("station search fail " + e);
                result = null;
            }
            final List<Api.Movie> station = result;
            runOnUiThread(() -> {
                if (mDestroyed || seq != mSearchSeq) return;
                final java.util.List<Api.Movie> shown = new java.util.ArrayList<>();
                if (station != null && !station.isEmpty()) {
                    shown.addAll(station);
                    hint.setText("「" + kw + "」共 " + shown.size() + " 条结果（正在补充更多源…）");
                    render(shown);
                } else {
                    hint.setText("主站未命中，正在尝试其他源…");
                }
                supplementWithCms(kw, seq, shown);
            });
        });
    }

    /** CMS 采集站并行补全：一次统一截止时间，先到先收，不再逐站串行等待 */
    private void supplementWithCms(String kw, int seq, java.util.List<Api.Movie> already) {
        final java.util.List<Api.Movie> cms = java.util.Collections.synchronizedList(
                new java.util.ArrayList<>());
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(CmsApi.SITES.length);
        for (final CmsApi.Site site : CmsApi.SITES) {
            NET.execute(() -> {
                try {
                    cms.addAll(CmsApi.search(site, kw));
                } catch (Exception ignore) {
                    Api.debug("cms skip " + site.name);
                } finally {
                    latch.countDown();
                }
            });
        }
        NET.execute(() -> {
            try { latch.await(CMS_DEADLINE_MS, java.util.concurrent.TimeUnit.MILLISECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            runOnUiThread(() -> {
                if (mDestroyed || seq != mSearchSeq) return;
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (Api.Movie m : already) {
                    String key = m.name == null ? "" : m.name.replaceAll("\\s+", "");
                    if (!key.isEmpty()) seen.add(key);
                }
                for (Api.Movie m : cms) {
                    String key = m.name == null ? "" : m.name.replaceAll("\\s+", "");
                    if (key.isEmpty() || !seen.add(key)) continue;
                    already.add(m);
                }
                hint.setText("「" + kw + "」共 " + already.size() + " 条结果");
                render(already);
            });
        });
    }

    private void render(List<Api.Movie> items) {
        // 4K/超清片源优先展示（画质优先）
        java.util.Collections.sort(items, (a, b) -> {
            boolean a4 = CmsApi.is4K(a), b4 = CmsApi.is4K(b);
            if (a4 != b4) return a4 ? -1 : 1;
            return 0;
        });
        grid.removeAllViews();
        publishPhoneResults(items);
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
        if (row != null && inRow > 0 && inRow < cols) {
            for (int k = inRow; k < cols; k++) {
                LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, 1, 1f);
                if (k < cols - 1) spLp.rightMargin = dp(12);
                row.addView(new android.widget.Space(this), spLp);
            }
        }
    }

    /** 下发结果给手机端：仅传展示所需字段，上限 40 条 */
    private void publishPhoneResults(List<Api.Movie> items) {
        mPhoneMovies = new ArrayList<>();
        org.json.JSONArray arr = new org.json.JSONArray();
        int limit = Math.min(40, items.size());
        for (int i = 0; i < limit; i++) {
            Api.Movie m = items.get(i);
            mPhoneMovies.add(m);
            try {
                arr.put(new org.json.JSONObject()
                        .put("name", m.name == null ? "" : m.name)
                        .put("pic", m.pic == null ? "" : m.pic)
                        .put("meta", ((m.class_ == null ? "" : m.class_) + " "
                                + (m.year == null ? "" : m.year)).trim()));
            } catch (org.json.JSONException ignore) { }
        }
        SearchBridge.setResults(mSid, arr.toString());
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
        com.sourcehub.tv.glass.GlassRing ring =
                new com.sourcehub.tv.glass.GlassRing(this).radius(dp(10)).accent(0xFF8BE3FF);
        ring.setAlpha(0f);
        box.addView(ring, new FrameLayout.LayoutParams(-1, -1));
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

        TextView meta = new TextView(this);
        String cls = m.class_ == null ? "" : m.class_;
        String yr = m.year == null ? "" : m.year;
        meta.setText((cls + " · " + yr).replaceFirst("^ · ", ""));
        meta.setTextSize(9.5f);
        meta.setTextColor(0xFF9BA1AB);
        item.addView(meta, new LinearLayout.LayoutParams(-1, -2));

        loadPoster(ph, m.pic);

        item.setOnFocusChangeListener((v, f) -> {
            // 不用 elevation：抬高 Z 会让卡片进入独立绘制层、绕过 ScrollView 裁剪，
            // 滚动时溢出盖住顶栏。焦点态只用描边环+变暖文字表达。
            ring.animate().alpha(f ? 1f : 0f).setDuration(180).start();
            t.setTextColor(f ? 0xFFE2B65A : 0xFFEDEFF3);
        });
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
    private float dpF(double v) { return (float) (v * getResources().getDisplayMetrics().density); }

    private void loadPoster(final PosterFitView pv, final String url) {
        if (url == null || url.isEmpty()) return;
        Bitmap cached = POSTER_CACHE.get(url);
        if (cached != null) { pv.setBitmap(cached); return; }
        NET.execute(() -> {
            Bitmap b = null;
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(6000);
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12)");
                InputStream in = c.getInputStream();
                b = decodeScaled(in, 480);
                in.close();
            } catch (Exception ignore) {
                Api.debug("poster fail " + url);
            } finally {
                if (c != null) c.disconnect();
            }
            if (b == null) return;
            POSTER_CACHE.put(url, b);
            final Bitmap bitmap = b;
            if (!mDestroyed) runOnUiThread(() -> pv.setBitmap(bitmap));
        });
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
