package com.sourcehub.tv;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.AsyncTask;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.Space;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.fragment.app.FragmentActivity;

import com.sourcehub.tv.glass.GlassControl;
import com.sourcehub.tv.glass.GlassCapsule;
import com.sourcehub.tv.glass.GlassRing;
import com.sourcehub.tv.glass.GlassKit;
import com.sourcehub.tv.glass.BackdropBlur;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

/** 影片详情：全屏剧照底 + 海报 + 信息 + 选集，遥控器直接播放 */
public class DetailActivity extends FragmentActivity {

    private Api.Movie movie;
    private ImageView backdrop;
    private PosterFitView poster;
    private ScrollView pageScroll;
    private String cmsSiteUrl;   // 采集站来源（非空时走 CmsApi）
    private TextView title, meta, desc, epTitle, epCount;
    private LinearLayout epGrid;
    private GlassControl epOrderBtn;
    private boolean epDesc;                 // 选集倒序
    private java.util.List<Api.Ep> epRaw;   // 原始剧集（排序源）
    private Api.Ep selectedEp;
    private GlassControl playBtn, favBtn, qualityBtn;
    private FrameLayout actShell;
    private GlassCapsule actBg, actLens;
    private int actIndex = 0;

    // 画质档位：0=蓝光(普通源) 1=4K(4K源库) 2=智能(优先4K，失败退普通)
    private static final String PREF_QUALITY_MODE = "sourcehub_quality_mode";
    private static final String[] QUALITY_LABELS = {"蓝光", "4K", "智能"};
    private int qualityMode = 0;
    private String fallbackNid;   // 智能档：4K源播放失败时回退的普通源URL
    private ProgressBar loading;
    private SharedPreferences favPrefs;

    // ---- tvOS 设计 token ----
    private static final int C_CANVAS = 0xFF000000;
    private static final int C_SURFACE = 0xFF141416;
    private static final int C_ELEVATED = 0xFF1C1C1E;
    private static final int C_BORDER = 0xFF48484A;
    private static final int C_TEXT = 0xFFFFFFFF;
    private static final int C_TEXT2 = 0xFF9A9AA0;
    private static final int C_TEXT3 = 0xFF6E6E73;
    private static final int C_GOLD = 0xFFE8C480;
    private static final int C_CYAN = 0xFF8BE3FF;

    private static final Typeface SERIF = Typeface.create("serif", Typeface.NORMAL);
    private static final Typeface SERIF_BOLD = Typeface.create("serif", Typeface.BOLD);

    public static void open(FragmentActivity from, Api.Movie m, View shared) {
        Bundle b = new Bundle();
        b.putInt("id", m.id);
        b.putString("name", m.name);
        b.putString("pic", m.pic);
        b.putString("class", m.class_);
        b.putString("year", m.year);
        b.putString("area", m.area);
        b.putString("desc", m.desc);
        if (m.sourceUrl != null) b.putString("cmsSiteUrl", m.sourceUrl);
        // CMS 片（如4K片库）常有大整数 vod_id，int 传参溢出；
        // 搜索结果已自带播放地址，直接带过去用，无需按 id 二次查详情。
        if (m.playUrlRaw != null) b.putString("playUrlRaw", m.playUrlRaw);
        else b.putString("playUrlRaw", "");
        Intent i = new Intent(from, DetailActivity.class);
        i.putExtras(b);
        from.startActivity(i);
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.setup(this);
        favPrefs = getSharedPreferences("sourcehub_fav", MODE_PRIVATE);
        qualityMode = getSharedPreferences(PREF_QUALITY_MODE, MODE_PRIVATE).getInt("mode", 0);
        fallbackNid = null;
        cmsSiteUrl = getIntent().getStringExtra("cmsSiteUrl");
        movie = fromIntent();
        setContentView(build());
        bind();
        loadDetail();
        actShell.postDelayed(() -> { if (actShell != null) { actShell.requestFocus(); paintActions(); moveActLens(false); } }, 500);
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    /** 浮点 dp，用于字号 */
    private float dpF(double v) { return (float) (v * getResources().getDisplayMetrics().density); }

    private static String shortYear(String y) {
        if (y == null || y.isEmpty()) return "";
        return y.length() >= 4 ? y.substring(0, 4) : y;
    }

    private Api.Movie fromIntent() {
        Bundle b = getIntent().getExtras();
        Api.Movie m = new Api.Movie();
        if (b == null) return m;
        m.id = b.getInt("id");
        m.name = b.getString("name");
        m.pic = b.getString("pic");
        m.class_ = b.getString("class");
        m.year = b.getString("year");
        m.area = b.getString("area");
        m.desc = b.getString("desc");
        m.playUrlRaw = b.getString("playUrlRaw");   // 恢复卡片自带播放源（4K片库/智能档回退用）
        return m;
    }

    private View build() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(C_CANVAS);

        backdrop = new ImageView(this);
        backdrop.setScaleType(ImageView.ScaleType.CENTER_CROP);
        backdrop.setAlpha(0.55f);
        root.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
        // 玻璃背板：先灰度再模糊可降噪，模糊后补偿饱和度抵消发灰
        BackdropBlur.applySimple(backdrop, dp(6));

        View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xE6000000, 0xB3000000, 0x66000000}));
        root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        // 顶部渐变遮罩（先加，保证在内容之下）
        View topScrim = new View(this);
        topScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xCC000000, 0x66000000, 0x00000000}));
        FrameLayout.LayoutParams tsLp = new FrameLayout.LayoutParams(-1, dp(70));
        tsLp.gravity = Gravity.TOP;
        tsLp.height = dp(96);
        root.addView(topScrim, tsLp);

        pageScroll = new ScrollView(this);
        pageScroll.setClipChildren(false);
        pageScroll.setClipToPadding(false);
        pageScroll.setFillViewport(true);
        pageScroll.setVerticalScrollBarEnabled(false);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);

        content.addView(buildMain(), new LinearLayout.LayoutParams(-1, -2));
        content.addView(buildRelated(), new LinearLayout.LayoutParams(-1, -2));
        pageScroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        int safeH = Ui.safeMarginH(this, 48);
        pageScroll.setPadding(safeH, dp(78), safeH, dp(56));   // 顶部让出固定栏，左右留足安全区防裁切
        root.addView(pageScroll, new FrameLayout.LayoutParams(-1, -1));
        // Neo Video Hub 品牌 + 返回键固定在顶部：必须在 pageScroll 之后添加，
        // 否则全屏 ScrollView 会盖在顶栏上吞掉触摸事件
        View topBar = buildTopBar();
        topBar.setClickable(true);            // 吃掉自身区域触摸，不透传给下层
        FrameLayout.LayoutParams tblp = new FrameLayout.LayoutParams(-1, dp(44), Gravity.TOP);
        tblp.topMargin = dp(26);
        root.addView(topBar, tblp);


        loading = new ProgressBar(this);
        loading.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(C_GOLD));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(36), dp(36));
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.rightMargin = dp(32);
        lp.bottomMargin = dp(32);
        root.addView(loading, lp);

        TextView hint = new TextView(this);
        hint.setText("遥控器  ·  确认 播放   返回 退出");
        hint.setTextSize(9.5f);
        hint.setTextColor(C_TEXT3);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-2, -2);
        hp.gravity = Gravity.BOTTOM | Gravity.RIGHT;
        hp.rightMargin = dp(48);
        hp.bottomMargin = dp(40);
        root.addView(hint, hp);
        return root;
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        int safeH = Ui.safeMarginH(this, 48);
        bar.setPadding(safeH, 0, safeH, 0);
        GlassControl back = new GlassControl(this);
        back.setLabel("");
        back.setIcon(2);          // 返回箭头
        back.setGhostMode(true);  // 平时只显示箭头，无药丸底框
        back.setTextSizePx(dpF(11.5));
        back.setTextColor(C_TEXT2);
        back.setRadiusPx(dp(15));
        back.setPadH(dp(12));
        back.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(dp(64), dp(26));
        backLp.leftMargin = dp(-10);
        bar.addView(back, backLp);
        View spacer = new View(this);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView brand = new TextView(this);
        brand.setText("Neo Video Hub");
        brand.setTextSize(10.5f);
        brand.setTextColor(C_TEXT3);
        brand.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        bar.addView(brand, new LinearLayout.LayoutParams(-2, -2));
        return bar;
    }

    private View buildMain() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.topMargin = dp(6);

        FrameLayout posterBox = new FrameLayout(this);
        GradientDrawable pbg = new GradientDrawable();
        pbg.setCornerRadius(dp(10));
        pbg.setColor(C_ELEVATED);
        posterBox.setBackground(pbg);
        posterBox.setClipToOutline(true);
        poster = new PosterFitView(this);
        poster.fitToFrame(posterBox, dp(162), dp(186));
        posterBox.addView(poster, new FrameLayout.LayoutParams(-1, -1));
        // 顺序调整见下方：先把 info 加入，再加海报与氛围图
        // 海报与氛围图在信息区之后加入

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setClipChildren(false);
        // info 区固定宽度，按钮行才不会溢出压到海报上
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, -2, 1f);
        // 与返回按钮块左边缘对齐（scroll padding dp(32) + 返回按钮无额外 margin）
        ip.leftMargin = dp(0);
        ip.rightMargin = dp(16);
        ip.weight = 1f;

        title = new TextView(this);
        title.setTextSize(24);
        title.setTextColor(C_TEXT);
        title.setTypeface(SERIF_BOLD);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title, new LinearLayout.LayoutParams(-1, -2));

        meta = new TextView(this);
        meta.setTextSize(11.5f);
        meta.setTextColor(C_TEXT2);
        meta.setPadding(0, dp(8), 0, 0);
        info.addView(meta, new LinearLayout.LayoutParams(-1, -2));

        desc = new TextView(this);
        desc.setTextSize(11.5f);
        desc.setTextColor(C_TEXT2);
        desc.setLineSpacing(dp(4), 1f);
        desc.setMaxLines(3);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        desc.setPadding(0, dp(10), 0, 0);
        info.addView(desc, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);
        actions.setPadding(0, dp(12), 0, dp(4));

        // 一整块玻璃：播放 / 收藏 / 蓝光 三个功能共用一条胶囊，上下各留 5dp 空间让镜片完整探出不被裁切
        final int actH = dp(34);
        final int actPadV = dp(5);
        FrameLayout actShellLocal = new FrameLayout(this);
        actShell = actShellLocal;
        actShell.setClipChildren(false);
        actShell.setClipToPadding(false);

        actBg = new GlassCapsule(this).strength(0.42f).frost(0.62f).radius(actH / 2f);
        FrameLayout.LayoutParams bgLp = new FrameLayout.LayoutParams(dp(316), actH);
        bgLp.topMargin = actPadV;
        actShell.addView(actBg, bgLp);

        actLens = new GlassCapsule(this).strength(1f).frost(0.86f).radius((actH + dp(6)) / 2f);
        FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(dp(112), actH + dp(6));
        actShell.addView(actLens, alp);

        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        actRow.setGravity(Gravity.CENTER_VERTICAL);
        actRow.setPadding(dp(3), dp(2), dp(8), dp(2));
        actRow.setClipChildren(false);

        playBtn = new GlassControl(this);
        playBtn.setLabel("▶  播放");
        playBtn.setTextSizePx(dpF(11.5));
        playBtn.setTextColor(0xFF23272E);
        playBtn.setLitTextColor(0xFF0B0D11);
        playBtn.setRadiusPx(actH / 2);
        playBtn.setPadH(dp(16));
        playBtn.setGhostMode(true);
        playBtn.setFlatFocus(true);
        playBtn.setFocusable(false);
        playBtn.setOnClickListener(v -> playFirst());
        actRow.addView(playBtn, new LinearLayout.LayoutParams(dp(106), actH));

        favBtn = new GlassControl(this);
        favBtn.setLabel("收藏");
        favBtn.setTextSizePx(dpF(11.5));
        favBtn.setTextColor(0xFF5C636D);
        favBtn.setLitTextColor(0xFF0B0D11);
        favBtn.setRadiusPx(actH / 2);
        favBtn.setPadH(dp(16));
        favBtn.setGhostMode(true);
        favBtn.setFlatFocus(true);
        favBtn.setFocusable(false);
        favBtn.setOnClickListener(v -> toggleFav());
        actRow.addView(favBtn, new LinearLayout.LayoutParams(dp(96), actH));

        qualityBtn = new GlassControl(this);
        qualityBtn.setTextSizePx(dpF(10.5));
        qualityBtn.setTextColor(0xFF2F6C86);
        qualityBtn.setRadiusPx(dp(15));
        qualityBtn.setPadH(dp(12));
        qualityBtn.setGhostMode(true);
        qualityBtn.setFlatFocus(true);
        qualityBtn.setFocusable(false);
        qualityBtn.setOnClickListener(v -> switchQualityMode());
        actRow.addView(qualityBtn, new LinearLayout.LayoutParams(dp(86), actH));
        FrameLayout.LayoutParams rowLp = new FrameLayout.LayoutParams(-2, actH);
        rowLp.topMargin = actPadV;
        actShell.addView(actRow, rowLp);

        actShell.setFocusable(true);
        actShell.setFocusableInTouchMode(true);
        actShell.setClickable(true);
        actShell.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        actShell.setOnFocusChangeListener((v, f) -> paintActions());
        // 手机触摸适配：左半点播放、右半点收藏（TV 遥控器逻辑不变）
        actShell.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == android.view.MotionEvent.ACTION_UP) {
                int x = (int) ev.getX();
                int w = v.getWidth();
                // 三等分：播放 / 收藏 / 画质档
                actIndex = x < w / 3 ? 0 : (x < w * 2 / 3 ? 1 : 2);
                paintActions();
                moveActLens(true);
                if (actIndex == 0) playFirst();
                else if (actIndex == 1) toggleFav();
                else switchQualityMode();
                v.performClick();
            }
            return true;
        });
        actShell.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && actIndex > 0) {
                actIndex--;
                paintActions();
                moveActLens(true);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && actIndex < 2) {
                actIndex++;
                paintActions();
                moveActLens(true);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (actIndex == 0) playFirst();
                else if (actIndex == 1) toggleFav();
                else switchQualityMode();
                return true;
            }
            return false;
        });

        actions.addView(actShell, new LinearLayout.LayoutParams(dp(316), actH + actPadV * 2));
        info.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams epLp = new LinearLayout.LayoutParams(-1, -2);
        epLp.topMargin = dp(8);
        info.addView(buildEpisodes(), epLp);

        row.addView(info, ip);

        // 右侧海报：2:3 竖版比例，FIT_CENTER 完整显示，无裁切无黑边
        LinearLayout.LayoutParams posterLp = new LinearLayout.LayoutParams(dp(116), dp(175));
        row.addView(posterBox, posterLp);
        return row;
    }

    private View buildEpisodes() {
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = dp(8);
        section.setClipChildren(false);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        epTitle = new TextView(this);
        epTitle.setText("选集");
        epTitle.setTextSize(13.5f);
        epTitle.setTextColor(C_TEXT);
        epTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        head.addView(epTitle, new LinearLayout.LayoutParams(-2, -2));
        epCount = new TextView(this);
        epCount.setText("正在加载…");
        epCount.setTextSize(10.5f);
        epCount.setTextColor(C_TEXT3);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
        cp.leftMargin = dp(10);
        head.addView(epCount, cp);

        // 右侧弹性留白
        View gap = new View(this);
        head.addView(gap, new LinearLayout.LayoutParams(0, 1, 1f));

        epOrderBtn = new GlassControl(this);
        epOrderBtn.setLabel(epDesc ? "倒序 ↓" : "正序 ↑");
        epOrderBtn.setTextSizePx(dpF(10.5));
        epOrderBtn.setTextColor(C_TEXT2);
        epOrderBtn.setLitTextColor(0xFF0B0D11);
        epOrderBtn.setBaseColor(0x1AFFFFFF);
        epOrderBtn.setActiveColor(0xFFE2B65A);
        epOrderBtn.setRadiusPx(dp(12));
        epOrderBtn.setPadH(dp(12));
        epOrderBtn.setOnClickListener(v -> {
            epDesc = !epDesc;
            epOrderBtn.setLabel(epDesc ? "倒序 ↓" : "正序 ↑");
            if (epRaw != null) renderEpisodes(epRaw);
        });
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(-2, dp(26));
        head.addView(epOrderBtn, op);

        section.addView(head, new LinearLayout.LayoutParams(-1, -2));

        epGrid = new LinearLayout(this);
        epGrid.setOrientation(LinearLayout.VERTICAL);
        epGrid.setClipChildren(false);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, -2);
        gp.topMargin = dp(4);
        section.addView(epGrid, gp);
        return section;
    }


    /**
     * 聚焦卡片放大 1.07 后若底部溢出屏幕底缘，整页自动上滚补偿，
     * 保证片名文字完整可见（屏幕边缘裁切与相邻行遮挡是两回事）。
     */
    private void revealVertical(final View v) {
        if (pageScroll == null) return;
        v.postDelayed(() -> {
            if (v.getWindowToken() == null) return;
            int[] loc = new int[2];
            v.getLocationInWindow(loc);
            int h = getWindow().getDecorView().getHeight();
            float grow = 1.07f;
            int overY = (int) (v.getHeight() * (grow - 1f) / 2f) + dp(10);
            int bottom = loc[1] + v.getHeight();
            int need = bottom + overY - (h - dp(10));
            if (need > 0) {
                pageScroll.smoothScrollBy(0, need);
            } else {
                int topNeed = dp(10) - (loc[1] - overY);
                if (topNeed > 0 && pageScroll.getScrollY() > 0) {
                    pageScroll.smoothScrollBy(0, -Math.min(topNeed, pageScroll.getScrollY()));
                }
            }
        }, 240);
    }

    /** 相关推荐：横向 Shelf，遥控器左右切换 */
    private View buildRelated() {
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.VERTICAL);
        section.setClipChildren(false);

        TextView title = new TextView(this);
        title.setText("相关推荐");
        title.setTextSize(13.5f);
        title.setTextColor(C_TEXT);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        section.addView(title, new LinearLayout.LayoutParams(-1, -2));

        // 每行 6 项，超出换行（纵向多行容器）
        relatedGrid = new LinearLayout(this);
        relatedGrid.setOrientation(LinearLayout.VERTICAL);
        relatedGrid.setClipChildren(false);
        section.addView(relatedGrid, new LinearLayout.LayoutParams(-1, -2));

        loadRelated();
        return section;
    }

    private LinearLayout relatedGrid;

    /** 相关推荐：拉取真实片单（与当前类型相关） */
    private void loadRelated() {
        if (relatedGrid == null) return;
        new AsyncTask<Void, Void, List<Api.Movie>>() {
            @Override protected List<Api.Movie> doInBackground(Void... v) {
                try { return Api.list(1, 1); } catch (Exception e) { return null; }
            }
            @Override protected void onPostExecute(List<Api.Movie> result) {
                if (result == null || relatedGrid == null) return;
                relatedGrid.removeAllViews();

                final int cols = 6;
                // 过滤掉当前影片；不足 12 项时循环补足，保证两行各 6 项
                List<Api.Movie> pool = new java.util.ArrayList<>();
                for (Api.Movie mm : result) {
                    if (mm != null && mm.id != movie.id) pool.add(mm);
                }
                if (pool.isEmpty()) return;
                List<Api.Movie> items = new java.util.ArrayList<>();
                for (int i = 0; i < 12; i++) items.add(pool.get(i % pool.size()));

                LinearLayout row = null;
                int inRow = 0;
                int shown = 0;
                for (Api.Movie mm : items) {
                    if (shown >= 12) break;               // 最多两行，共 12 项
                    if (mm == null || mm.id == movie.id) continue;
                    if (row == null || inRow == cols) {
                        row = new LinearLayout(DetailActivity.this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setClipChildren(false);
                        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
                        if (shown > 0) rp.topMargin = dp(10);
                        relatedGrid.addView(row, rp);
                        inRow = 0;
                    }
                    View card = buildRelItem(mm);
                    card.setTag(R.id.tag_row, row);   // 记录所在行，聚焦时抬升整行 Z
                    // 等权自适应宽度：6 列完整落在左右安全区内，不再超出右边界被切割
                    LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(0, -2, 1f);
                    if (inRow < cols - 1) itemLp.rightMargin = dp(8);
                    row.addView(card, itemLp);
                    inRow++;
                    shown++;
                }
                if (row != null && inRow > 0 && inRow < cols) {
                    for (int k = inRow; k < cols; k++) {
                        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, 1, 1f);
                        if (k < cols - 1) spLp.rightMargin = dp(8);
                        row.addView(new Space(DetailActivity.this), spLp);
                    }
                }
            }
        }.execute();
    }

    private View buildRelItem(final Api.Movie m) {
        String n = m.name;
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setClipChildren(false);
        item.setFocusable(true);
        item.setClickable(true);
        item.setDefaultFocusHighlightEnabled(false);
        item.setPadding(dp(5), dp(5), dp(5), dp(5));

        FrameLayout box = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(C_ELEVATED);
        box.setBackground(bg);
        box.setClipToOutline(true);
        PosterFitView ph = new PosterFitView(this);
        ph.setCornerRadius(dp(10));
        box.addView(ph, new FrameLayout.LayoutParams(-1, -1));

        // 焦点玻璃环：贴在卡片边沿的一圈折射亮边
        GlassRing ring = new GlassRing(this).radius(dp(10)).accent(0xFFE8C480);
        ring.setAlpha(0f);
        box.addView(ring, new FrameLayout.LayoutParams(-1, -1));
        item.addView(box, new LinearLayout.LayoutParams(-1, dp(192)));

        TextView t = new TextView(this);
        t.setText(n);
        t.setTextSize(11);
        t.setTextColor(C_TEXT);
        t.setTypeface(SERIF_BOLD);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = dp(6);
        item.addView(t, tlp);

        TextView mm = new TextView(this);
        mm.setText(shortYear(m.year));
        mm.setTextSize(9.5f);
        mm.setTextColor(C_TEXT2);
        item.addView(mm, new LinearLayout.LayoutParams(-1, -2));

        loadImage(ph, m.pic);

        item.setOnFocusChangeListener((v, f) -> {
            v.animate().scaleX(f ? 1.07f : 1f).scaleY(f ? 1.07f : 1f)
                    .setDuration(220).start();
            box.setElevation(f ? dp(18) : 0);
            // 聚焦时把整行 Z 抬升：放大溢出的部分悬浮在相邻行/标题之上，不被压
            Object tag = item.getTag(R.id.tag_row);
            if (tag instanceof LinearLayout) {
                ((LinearLayout) tag).setTranslationZ(f ? dp(20) : 0);
            }
            if (f) revealVertical(v);
            ring.animate().alpha(f ? 1f : 0f).setDuration(180).start();
            t.setTextColor(f ? C_GOLD : C_TEXT);
        });
        item.setOnClickListener(v -> DetailActivity.open(this, m, ph));

        return item;
    }

    /** 画质档三档循环切换：蓝光 → 4K → 智能 → 蓝光。切换后按新档位重新取源。 */
    private void switchQualityMode() {
        qualityMode = (qualityMode + 1) % QUALITY_LABELS.length;
        getSharedPreferences(PREF_QUALITY_MODE, MODE_PRIVATE).edit()
                .putInt("mode", qualityMode).apply();
        if (qualityBtn != null) qualityBtn.setLabel(QUALITY_LABELS[qualityMode]);
        paintActions();
        String tip = qualityMode == 0 ? "蓝光 · 普通高清源"
                : qualityMode == 1 ? "4K · 超清源库" : "智能 · 优先4K失败自动退普通";
        Toast.makeText(this, tip, Toast.LENGTH_SHORT).show();
        Api.debug("quality mode -> " + QUALITY_LABELS[qualityMode]);
        // 按新档位重新解析播放源
        loadDetail();
    }

    private void paintActions() {
        if (playBtn == null || favBtn == null) return;
        boolean focused = actShell != null && actShell.isFocused();
        playBtn.setTextColor(actIndex == 0 && focused ? 0xFF0B0D11 : 0xFF23272E);
        favBtn.setTextColor(actIndex == 1 && focused ? 0xFF0B0D11 : 0xFF5C636D);
        if (qualityBtn != null) {
            qualityBtn.setLabel(QUALITY_LABELS[qualityMode]);
            qualityBtn.setTextColor(actIndex == 2 && focused ? 0xFF0B0D11 : 0xFF2F6C86);
            qualityBtn.invalidate();
        }
        playBtn.invalidate();
        favBtn.invalidate();
    }

    /** 焦点镜片：位置与宽度一起插值，带一点过冲 */
    private void moveActLens(boolean animate) {
        if (actLens == null) return;
        final int actH = dp(34);
        // 三格镜片位置：播放/收藏/画质档，宽度跟随三格布局
        final int toW = actIndex == 0 ? dp(110) : (actIndex == 1 ? dp(100) : dp(90));
        final float toX = actIndex == 0 ? dp(1) : (actIndex == 1 ? dp(107) : dp(203));
        if (!animate) { applyActLens(toX, toW, actH); return; }
        final float fromX = actLens.getX();
        final int fromW = actLens.getLayoutParams().width;
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(220);
        a.setInterpolator(new android.view.animation.OvershootInterpolator(0.6f));
        a.addUpdateListener(an -> {
            float k = (float) an.getAnimatedValue();
            applyActLens(fromX + (toX - fromX) * k, (int) (fromW + (toW - fromW) * k), actH);
        });
        a.start();
    }

    private void applyActLens(float x, int w, int actH) {
        ViewGroup.LayoutParams lp = actLens.getLayoutParams();
        lp.width = Math.max(dp(24), w);
        lp.height = actH + dp(6);
        actLens.setLayoutParams(lp);
        actLens.setX(x);
        actLens.setY(dp(2));
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(radius));
        d.setColor(color);
        return d;
    }

    private GradientDrawable pill(int color, boolean focused) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(20));
        d.setColor(color);
        if (focused) d.setStroke(dp(2), Color.WHITE);
        else d.setStroke(dp(1), C_BORDER);
        return d;
    }

    private GradientDrawable buttonBg(int color, boolean focused) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(20));
        d.setColor(color);
        if (focused) d.setStroke(dp(2), Color.WHITE);
        else if (color != C_TEXT) d.setStroke(dp(1), C_BORDER);
        return d;
    }

    private GradientDrawable tagBg() {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(15));
        d.setColor(C_ELEVATED);
        d.setStroke(dp(1), C_BORDER);
        return d;
    }

    private void bind() {
        title.setText(movie.name == null ? "" : movie.name);
        String yr = shortYear(movie.year);
        StringBuilder mb = new StringBuilder(join(movie.class_, movie.area, yr));
        if (movie.score > 0) {
            if (mb.length() > 0) mb.append("  ");
            mb.append("★").append(movie.score == (int) movie.score
                    ? String.valueOf((int) movie.score) : String.valueOf(movie.score));
        }
        meta.setText(mb.toString());
        StringBuilder db = new StringBuilder();
        if (movie.actor != null && !movie.actor.isEmpty()) db.append("主演：").append(movie.actor);
        if (movie.director != null && !movie.director.isEmpty()) {
            if (db.length() > 0) db.append("\n");
            db.append("导演：").append(movie.director);
        }
        if (db.length() > 0) db.append("\n");
        db.append(movie.desc == null ? "" : movie.desc);
        desc.setText(db.toString());
        loadImage(backdrop, movie.pic);
        loadImage(poster, movie.pic);
        updateFav();
    }

    private String join(String... parts) {
        StringBuilder b = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isEmpty()) continue;
            if (b.length() > 0) b.append("  ·  ");
            b.append(p);
        }
        return b.toString();
    }

    private void loadDetail() {
        // 卡片自带的播放地址（4K片库等 CMS 片）：vod_id 可能是超出 int 的大数，
        // 直接用搜索结果里的 playUrlRaw 构造选集，避免按 id 二次查询失败。
        final String carriedPlayUrl = getIntent().getStringExtra("playUrlRaw");
        new AsyncTask<Void, Void, Api.Movie>() {
            @Override protected Api.Movie doInBackground(Void... v) {
                try {
                    // 4K档/智能档：按片名优先取 4K 源库的版本
                    if (qualityMode == 1 || qualityMode == 2) {
                        // 智能档先记下普通源作为回退：优先卡片自带源，
                        // 再兜底读 intent extras（fromIntent 恢复前的入口）。
                        if (qualityMode == 2) {
                            String normalRaw = movie.playUrlRaw;
                            if (normalRaw == null || normalRaw.isEmpty()) {
                                normalRaw = getIntent().getStringExtra("playUrlRaw");
                            }
                            if (normalRaw != null && !normalRaw.isEmpty()) {
                                List<Api.Ep> normalEps = CmsApi.episodes(normalRaw);
                                if (!normalEps.isEmpty()) fallbackNid = normalEps.get(0).nid;
                            }
                            // 主站片没有 playUrlRaw：按 id 查普通源第一集作为回退
                            if (fallbackNid == null && movie.id > 0) {
                                try {
                                    Api.Movie normal = Api.detail(movie.id);
                                    if (normal != null && normal.episodes != null && !normal.episodes.isEmpty()) {
                                        fallbackNid = normal.episodes.get(0).nid;
                                    }
                                } catch (Exception ignore) { }
                            }
                        }
                        Api.Movie k4 = CmsApi.find4KByTitle(movie.name);
                        if (k4 != null && k4.playUrlRaw != null && !k4.playUrlRaw.isEmpty()) {
                            List<Api.Ep> eps = CmsApi.episodes(k4.playUrlRaw);
                            if (!eps.isEmpty()) {
                                // 回退源不能等于首选4K源首集，否则回退无意义
                                if (fallbackNid != null && fallbackNid.equals(eps.get(0).nid)) fallbackNid = null;
                                k4.episodes = eps;
                                Api.debug("loadDetail quality=4K mode=" + qualityMode
                                        + " src=" + k4.name + " hasFallback=" + (fallbackNid != null));
                                return k4;
                            }
                        }
                        Api.debug("loadDetail 4K not found, fallback普通 mode=" + qualityMode);
                    }
                    if (cmsSiteUrl != null && !cmsSiteUrl.isEmpty()) {
                        // 优先用卡片自带播放源（治本：绕开大 id 二次查询）
                        if (carriedPlayUrl != null && !carriedPlayUrl.isEmpty()) {
                            movie.playUrlRaw = carriedPlayUrl;
                            movie.episodes = CmsApi.episodes(carriedPlayUrl);
                            if (!movie.episodes.isEmpty()) return movie;
                        }
                        // 兜底：仍尝试按 id 查详情（老 CMS 片 id 在 int 范围内时可用）
                        CmsApi.Site site = new CmsApi.Site("采集站", cmsSiteUrl);
                        Api.Movie m = CmsApi.detail(site, movie.id);
                        if (m != null) {
                            m.episodes = CmsApi.episodes(m.playUrlRaw);
                            return m;
                        }
                    }
                    return Api.detail(movie.id);
                } catch (Exception e) { return null; }
            }
            @Override protected void onPostExecute(Api.Movie m) {
                if (loading != null) loading.setVisibility(View.GONE);
                boolean offline = false;
                if (m == null) {
                    m = DetailCache.load(DetailActivity.this, movie.id);
                    if (m == null) {
                        epCount.setText("暂无播放源");
                        return;
                    }
                    offline = true;
                } else {
                    DetailCache.save(DetailActivity.this, m);
                }
                movie = m;
                bind();
                renderEpisodes(m.episodes);
                if (offline) {
                    epCount.setText("离线内容 · " + (m.episodes == null ? 0 : m.episodes.size()) + " 集");
                    Toast.makeText(DetailActivity.this, "网络不可用，显示已缓存内容", Toast.LENGTH_SHORT).show();
                }
                updateFav();   // 集数就绪后再判更新提醒
                FavoritesStorage.Entry fav = FavoritesStorage.get(DetailActivity.this, m.id);
                if (fav != null && m.episodes != null && m.episodes.size() > fav.epCount
                        && fav.epCount > 0) {
                    Toast.makeText(DetailActivity.this, "《" + m.name + "》更新至 " + m.episodes.size() + " 集",
                            Toast.LENGTH_LONG).show();
                    FavoritesStorage.touchEpCount(DetailActivity.this, m.id, m.episodes.size());
                }
            }
        }.execute();
    }

    private void renderEpisodes(List<Api.Ep> raw) {
        epGrid.removeAllViews();
        if (raw == null || raw.isEmpty()) {
            epCount.setText("暂无播放源");
            return;
        }
        epRaw = raw;
        // 按当前排序方向生成显示列表（不改变原始数据）
        java.util.List<Api.Ep> eps = new java.util.ArrayList<>(raw);
        if (epDesc) java.util.Collections.reverse(eps);
        if (selectedEp == null) selectedEp = eps.get(0);
        // 画质标签：证据优先——解码实测 / 主清单分辨率才是真值，揭穿"标称4K实则1080p"。
        // 无证据时不拿标题推断 4K，只说「未证实4K」；播过一次即回填实测，下次进来就准。
        boolean cmsSource = movie.playUrlRaw != null && !movie.playUrlRaw.isEmpty();
        String netQ = NetworkQuality.label(NetworkQuality.maxResolution(this));
        String vUrl = QualityVerdict.firstUrl(movie.playUrlRaw);
        boolean claims = QualityVerdict.claims4K(movie.name);
        String vTag = claims ? QualityVerdict.honest4KTag(this, vUrl, movie.name) : "";
        String sourceQ;
        if ("真4K".equals(vTag)) {
            sourceQ = "真4K（已证实）";
        } else if (!vTag.isEmpty() && !"未证实4K".equals(vTag)) {
            sourceQ = vTag;                       // 实测1080P·标4K / 清单1080P·标4K
        } else if ("未证实4K".equals(vTag)) {
            sourceQ = "未证实4K（起播后以实测为准）";
        } else {
            String lbl = cmsSource ? CmsApi.qualityLabel(movie.playUrlRaw) : "按网络自适应";
            // 分组名字写 4K 也只是上游标称，未播过之前同样不当作事实
            sourceQ = "4K".equals(lbl) ? "标4K（未证实）" : lbl;
        }
        epCount.setText("全 " + eps.size() + " 集  ·  网络画质 " + netQ + "  ·  " + sourceQ);
        epCount.setTextColor(!vTag.isEmpty() && !"真4K".equals(vTag) ? 0xFFE0A94A : C_TEXT3);
        // 按可用宽度计算选集列数，防止选集行溢出右侧被裁切
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int safeH = Ui.safeMarginH(this, 48);
        int availEpW = Math.max(dp(300), screenW - safeH * 2 - dp(116) - dp(16));
        int cols = Math.max(4, Math.min(8, availEpW / dp(80)));
        for (int i = 0; i < eps.size(); i += cols) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setClipChildren(false);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.topMargin = dp(8);
            for (int j = 0; j < cols; j++) {
                int idx = i + j;
                if (idx >= eps.size()) break;
                final Api.Ep ep = eps.get(idx);
                GlassControl chip = new GlassControl(this);
                String label = ep.name != null && ep.name.matches("\\d+") ? ep.name
                        : ("蓝光".equals(ep.name) || ep.name == null ? "正片" : ep.name);
                chip.setLabel(label);
                chip.setTextSizePx(dpF(11.5));
                chip.setTag(ep);
                boolean sel = selectedEp != null && selectedEp.nid != null && selectedEp.nid.equals(ep.nid);
                styleEpChip(chip, sel);
                chip.setOnClickListener(v -> {
                    selectedEp = ep;
                    refreshEpChips();
                    play(ep);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(72), dp(44));
                lp.rightMargin = dp(8);
                row.addView(chip, lp);
            }
            epGrid.addView(row, rlp);
        }
    }

    private boolean isSelected(Api.Ep ep) {
        return selectedEp != null && selectedEp.nid != null && selectedEp.nid.equals(ep.nid);
    }

    private void refreshEpChips() {
        for (int r = 0; r < epGrid.getChildCount(); r++) {
            LinearLayout row = (LinearLayout) epGrid.getChildAt(r);
            for (int c = 0; c < row.getChildCount(); c++) {
                GlassControl chip = (GlassControl) row.getChildAt(c);
                Api.Ep ep = (Api.Ep) chip.getTag();
                if (ep != null) styleEpChip(chip, isSelected(ep));
            }
        }
    }

    /** 集数块：焦点白玻璃、正在播放金色玻璃、其余普通玻璃 */
    private void styleEpChip(GlassControl chip, boolean selected) {
        if (selected) {
            chip.setBaseColor(C_GOLD);
            chip.setActiveColor(C_GOLD);
            chip.setTextColor(C_CANVAS);
        } else {
            chip.setBaseColor(GlassKit.FIELD);
            chip.setActiveColor(GlassKit.FIELD_ACTIVE);
            chip.setTextColor(C_TEXT2);
        }
        chip.setRadiusPx(dp(10));
        chip.invalidate();
    }

    private void playFirst() {
        if (movie.episodes == null || movie.episodes.isEmpty()) {
            Toast.makeText(this, "剧集还在加载，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        play(selectedEp != null ? selectedEp : movie.episodes.get(0));
    }

    private void play(Api.Ep ep) {
        Intent i = new Intent(this, PlaybackActivity.class);
        i.putExtra("id", movie.id);
        i.putExtra("nid", ep.nid);
        i.putExtra("name", movie.name);
        i.putExtra("ep", ep.name);
        i.putExtra("pic", movie.pic);
        // CMS 片（4K片库等）自带播放地址：透传给播放页本地建选集，
        // 避免用巨量站大 id 去主站查详情失败导致 nids=null、播几秒就退出。
        if (movie.playUrlRaw != null) i.putExtra("playUrlRaw", movie.playUrlRaw);
        if (cmsSiteUrl != null) i.putExtra("cmsSiteUrl", cmsSiteUrl);
        if (fallbackNid != null) i.putExtra("fallbackNid", fallbackNid);
        startActivity(i);
    }

    private void toggleFav() {
        boolean has = FavoritesStorage.has(this, movie.id);
        if (has) {
            FavoritesStorage.remove(this, movie.id);
            favPrefs.edit().remove(String.valueOf(movie.id)).apply();   // 兼容旧键
        } else {
            int n = movie.episodes == null ? 0 : movie.episodes.size();
            FavoritesStorage.save(this, movie.id, movie.name, movie.pic,
                    n > 0 ? ("全" + n + "集") : "", n);
            favPrefs.edit().putBoolean(String.valueOf(movie.id), true).apply(); // 兼容旧键
        }
        updateFav();
        Toast.makeText(this, has ? "已取消追剧" : "已加入追剧", Toast.LENGTH_SHORT).show();
    }

    private void updateFav() {
        FavoritesStorage.Entry fav = FavoritesStorage.get(this, movie.id);
        boolean has = fav != null || favPrefs.getBoolean(String.valueOf(movie.id), false);
        int n = movie.episodes == null ? 0 : movie.episodes.size();
        String label = has ? "已追剧" : "追剧";
        // 更新提醒：收藏时集数 < 当前集数 → 有新剧集
        if (fav != null && n > fav.epCount && fav.epCount > 0) label += " · 更新";
        favBtn.setLabel(label);
    }

    private void loadImage(final ImageView iv, final String url) {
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
            @Override protected void onPostExecute(Bitmap b) {
                if (b != null) iv.setImageBitmap(b);
            }
        }.execute();
    }

    private void loadImage(final PosterFitView pv, final String url) {
        if (url == null || url.isEmpty()) { pv.setBitmap(null); return; }
        new AsyncTask<Void, Void, Bitmap>() {
            @Override protected Bitmap doInBackground(Void... v) {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(12000);
                    c.setReadTimeout(12000);
                    InputStream in = c.getInputStream();
                    Bitmap b = decodeScaled(in, 720);
                    in.close();
                    return b;
                } catch (Exception e) { return null; }
            }
            @Override protected void onPostExecute(Bitmap b) {
                if (b != null) pv.setBitmap(b);
            }
        }.execute();
    }

    /** 按目标宽度降采样解码：600×900 原图贴 208px 小卡会浪费 8 倍显存带宽 */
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
        } catch (Exception e) {
            return null;
        }
    }

    private void loadImage(final TopCropImageView cv, final String url) {
        if (url == null || url.isEmpty()) { cv.setBitmap(null); return; }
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
            @Override protected void onPostExecute(Bitmap b) {
                if (b != null) cv.setBitmap(b);
            }
        }.execute();
    }

    private class TriangleDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        TriangleDrawable(int color) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
        }
        @Override public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float w = b.width(), h = b.height();
            path.reset();
            path.moveTo(b.left + w * 0.16f, b.top + h * 0.10f);
            path.lineTo(b.left + w * 0.88f, b.top + h * 0.50f);
            path.lineTo(b.left + w * 0.16f, b.top + h * 0.90f);
            path.close();
            canvas.drawPath(path, paint);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
        @Override public int getIntrinsicWidth() { return dp(14); }
        @Override public int getIntrinsicHeight() { return dp(14); }
    }
}
