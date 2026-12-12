package com.sourcehub.tv;

import android.app.AlertDialog;
import android.widget.EditText;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.AsyncTask;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.fragment.app.FragmentActivity;

import com.sourcehub.tv.glass.AuraView;
import com.sourcehub.tv.glass.GlassCapsule;
import com.sourcehub.tv.glass.GlassRing;
import com.sourcehub.tv.glass.GlassControl;
import com.sourcehub.tv.glass.GlassKit;

import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Neo Video Hub · 电视端主页
 * 设计语言：Apple TV / tvOS —— 纯黑画布、横向 Shelf 分区、衬线片名、焦点用「放大 + 投影」。
 */
public class MainActivity extends FragmentActivity {
    public static final String[] CAT_NAMES = {"电影", "电视剧", "综艺", "动漫", "短剧"};
    public static final int[] CAT_IDS = {1, 2, 3, 4, 88};
    private static final String[] TAB_NAMES = {"电影", "电视剧", "综艺", "动漫", "短剧", "直播"};
    private static final int LIVE_TAB = TAB_NAMES.length - 1;
    private static final String[] FILTERS = {"全部", "剧情", "喜剧", "动作", "爱情", "悬疑"};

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

    private LinearLayout root;
    private ScrollView pageScroll;
    private LinearLayout content;

    private LinearLayout topBarExtra;
    private LinearLayout titleRow;      // 大标题行（类型筛选入口挂这里，避开 Tab）
    private FrameLayout tabShell;
    private com.sourcehub.tv.glass.LiquidTabStrip tabStrip;
    private TextView bigTitle;
    private TextView sectionCount;

    private LinearLayout heroRow;
    private HeroHolder hero;

    private LinearLayout shelfWrap;
    private LinearLayout shelfA, shelfB;

    private ProgressBar loading;
    private TextView empty;
    private GlassControl filterEntry;
    private GlassControl searchBtn, mineBtn, mQualityBtn;
    private FrameLayout filterOverlay;
    private final GlassControl[] filterChips = new GlassControl[FILTERS.length];
    private final List<TabBox> tabBoxes = new ArrayList<>();

    private int current = 0;
    private int loadSeq = 0;
    private List<Api.Movie> allMovies = new ArrayList<>();
    private List<Api.Movie> movies = new ArrayList<>();
    private int shelfAPage = 1, shelfBPage = 1;   // 各行已加载页码
    private boolean shelfAEnd, shelfBEnd, loadingMoreA, loadingMoreB;
    private HorizontalScrollView hsvA, hsvB;
    private String activeFilter = "全部";

    private static class TabBox {
        GlassControl box;
        GlassControl label;
        View focusDot;
    }

    private static final LruCache<String, Bitmap> POSTER_CACHE = new LruCache<>(posterCacheBytes());

    /** 海报缓存预算：按本进程堆上限自适应。
     *  32 位电视（如 2GB 内存的 TCL x32a0）堆上限往往只有 64~128MB，
     *  固定 16MB 缓存加几屏海报就会顶到 OOM / 被 LMK 杀，这里按上限的 1/12~1/8 收。*/
    private static int posterCacheBytes() {
        long max = Runtime.getRuntime().maxMemory();
        int div = max < 96L * 1024 * 1024 ? 12 : 8;
        return (int) Math.max(3L * 1024 * 1024, Math.min(max / div, 16L * 1024 * 1024));
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.setup(this);
        Api.appContext = getApplicationContext();
        Api.debug("app start (tvOS)");
        Ui.logProfile(this);              // 32/64 位、density、内存存储余量：排障一眼可辨
        Api.trimStorageIfNeeded();        // 小存储电视（TCL 仅剩 2GB）先回收可再生缓存
        // 启动即后台预载直播频道列表：进直播秒开（避免点开直播再等 14 秒拉源合并）
        new Thread(() -> LiveSource.load(), "live-prefetch").start();

        rootFrame();
        buildTopBar();
        buildBigTitleRow();
        buildHero();
        buildShelves();

        buildFilterEntry();        buildFilterPanel();

        selectTab(0);
        tabShell.postDelayed(() -> {
            if (tabShell != null) tabShell.requestFocus();
        }, 700);
    }

    private int tabIndex = 0;

    private FrameLayout rootFrame;

    private void rootFrame() {
        rootFrame = new FrameLayout(this);
        rootFrame.setBackgroundColor(C_CANVAS);

        // 极光底：玻璃必须有内容可折射，否则半透明层只会变成一块灰
        AuraView aura = new AuraView(this);
        rootFrame.addView(aura, new FrameLayout.LayoutParams(-1, -1));

        pageScroll = new TvScrollView(this);
        pageScroll.setFillViewport(true);
        pageScroll.setVerticalScrollBarEnabled(false);
        pageScroll.setClipChildren(false);
        pageScroll.setClipToPadding(false);
        pageScroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        pageScroll.setBackgroundColor(Color.TRANSPARENT);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        // 水平方向通栏（各分区自行设安全留白，让横向 Shelf 滚动和聚焦放大不被 48dp 隐形边切割）
        // 底部留白要小：否则滚到底时最后一栏标题会被悬浮顶栏压住，还会多出一条空白
        content.setPadding(0, dp(96), 0, dp(20));
        pageScroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        rootFrame.addView(pageScroll, new FrameLayout.LayoutParams(-1, -1));

        // 顶栏下方的渐隐过渡：内容滚到玻璃条底下时被吃掉，不至于硬切
        View topFade = new View(this);
        topFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF20A0A12, 0xD60A0A12, 0x700A0A12, 0x000A0A12}));
        rootFrame.addView(topFade, new FrameLayout.LayoutParams(-1, dp(112)));

        setContentView(rootFrame);
    }

    private int dp(int v) { return Ui.dp(this, v); }

    /** 浮点 dp，用于字号 */
    private float dpF(double v) { return Ui.dpF(this, v); }

    private static String shortYear(String year) {
        if (year == null || year.isEmpty()) return "";
        return year.length() >= 4 ? year.substring(0, 4) : year;
    }

    // ================= 顶栏 =================
    private void buildTopBar() {
        FrameLayout bar = new FrameLayout(this);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);

        TextView brand = new TextView(this);
        brand.setText("Neo Video Hub");
        brand.setTextSize(15);
        brand.setTextColor(C_TEXT);
        brand.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        FrameLayout.LayoutParams brandLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL);
        bar.addView(brand, brandLp);

        // 频道 Tab：整条玻璃 + 镜片（镜内文字真放大），整条居中
        tabShell = new FrameLayout(this);
        tabShell.setClipChildren(false);
        tabShell.setClipToPadding(false);
        // TV：TAB 行到头后方向键不外跳（左右自指，焦点留在 TAB 行内横向移动）
        tabShell.setId(View.generateViewId());
        tabShell.setNextFocusRightId(tabShell.getId());
        tabShell.setNextFocusLeftId(tabShell.getId());

        tabStrip = new com.sourcehub.tv.glass.LiquidTabStrip(this);
        tabStrip.labels(TAB_NAMES);
        tabShell.addView(tabStrip, new FrameLayout.LayoutParams(-1, -1));

        // bar 左右已各内缩 safeH，此处按 bar 实际宽度计算，避免 safe 被重复计入
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int safeH = Ui.safeMarginH(this, 48);
        int barW = screenW - safeH * 2;
        int iconZoneW = dp(216);                 // 右侧 5 个图标的占位宽（搜索/历史/少儿/投屏/画质）
        int edgeGap = dp(12);                    // Tab 与图标区的最小间距
        // 视觉居中：Tab 中心对齐 bar 中心；同时限制宽度使右缘不侵入图标区
        int maxCenteredW = Math.max(dp(180), barW - iconZoneW * 2 - edgeGap * 2);
        int tabW = Math.min(dp(492), maxCenteredW);
        FrameLayout.LayoutParams tbLp = new FrameLayout.LayoutParams(tabW, dp(56));
        tbLp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL;
        bar.addView(tabShell, tbLp);

        // 整条玻璃自己吃焦点：左右键换频道，镜片跟着滑（关闭系统默认直角高亮）
        tabShell.setFocusable(true);
        tabShell.setFocusableInTouchMode(false);
        tabShell.setDefaultFocusHighlightEnabled(false);
        tabShell.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        tabShell.setOnFocusChangeListener((v, f) -> {
            if (!f && tabIndex == LIVE_TAB) {
                // 焦点只是横移到「搜索」时镜片停留在「直播」；去了内容区等别处才复位到当前分类
                tabShell.post(() -> {
                    if (tabShell.isFocused() || searchBtn == null || searchBtn.isFocused()) return;
                    if (tabIndex == LIVE_TAB) {
                        tabIndex = current;
                        moveTabLens(current, false);
                    }
                });
            }
            paintTabs();
        });
        // 手机触摸适配：按住滑动实时跟手切 Tab（直播在松手时进入，避免滑过误触）
        tabShell.setOnTouchListener((v, ev) -> {
            int action = ev.getAction();
            int x = (int) ev.getX();
            int picked = Math.max(0, Math.min(TAB_NAMES.length - 1,
                    x * TAB_NAMES.length / Math.max(1, v.getWidth())));
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                if (tabStrip != null) tabStrip.setPress(true);
                if (picked == LIVE_TAB) {
                    tabIndex = LIVE_TAB;
                    moveTabLens(LIVE_TAB, false);
                } else if (picked != tabIndex) {
                    tabIndex = picked;
                    selectTab(tabIndex);
                }
            } else if (action == android.view.MotionEvent.ACTION_MOVE) {
                // 跟手：手指滑到哪个 Tab 就立即切到哪个
                if (picked == LIVE_TAB) {
                    if (tabIndex != LIVE_TAB) {
                        tabIndex = LIVE_TAB;
                        moveTabLens(LIVE_TAB, false);
                    }
                } else if (picked != tabIndex) {
                    tabIndex = picked;
                    selectTab(tabIndex);
                }
            } else if (action == android.view.MotionEvent.ACTION_UP) {
                if (tabStrip != null) tabStrip.setPress(false);
                if (picked == LIVE_TAB) {
                    openLive();
                }
                v.performClick();
            } else if (action == android.view.MotionEvent.ACTION_CANCEL) {
                if (tabStrip != null) tabStrip.setPress(false);
                if (tabIndex == LIVE_TAB) {
                    tabIndex = current;
                    moveTabLens(current, false);
                }
            }
            return true;
        });
        tabShell.setOnKeyListener((v, code, ev) -> {
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (tabStrip != null) tabStrip.setPress(ev.getAction() == KeyEvent.ACTION_DOWN);
                if (ev.getAction() == KeyEvent.ACTION_UP && tabIndex == LIVE_TAB) {
                    openLive();
                }
                return true;
            }
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && tabIndex > 0) {
                tabIndex--;
                if (tabIndex != current) selectTab(tabIndex);
                else moveTabLens(tabIndex, false);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && tabIndex < TAB_NAMES.length - 1) {
                tabIndex++;
                if (tabIndex == LIVE_TAB) {
                    moveTabLens(LIVE_TAB, false);
                } else {
                    selectTab(tabIndex);
                }
                return true;
            }
            // 光标在「直播」再向右：保持顶栏横移到「搜索」按钮
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && tabIndex == TAB_NAMES.length - 1) {
                if (searchBtn != null) searchBtn.requestFocus();
                return true;
            }
            return false;
        });

        topBarExtra = new LinearLayout(this);
        topBarExtra.setOrientation(LinearLayout.HORIZONTAL);
        topBarExtra.setGravity(Gravity.CENTER_VERTICAL);
        topBarExtra.setClipChildren(false);
        FrameLayout.LayoutParams extraLp =
                new FrameLayout.LayoutParams(-2, dp(30), Gravity.END | Gravity.CENTER_VERTICAL);
        bar.addView(topBarExtra, extraLp);

        GlassControl search = iconButton(0);
        searchBtn = search;
        search.setId(View.generateViewId());
        search.setOnClickListener(v -> startActivity(new Intent(this, SearchActivity.class)));
        topBarExtra.addView(search, new LinearLayout.LayoutParams(dp(40), dp(30)));

        GlassControl mine = iconButton(1);
        mineBtn = mine;
        mine.setId(View.generateViewId());
        mine.setOnClickListener(v -> startActivity(new Intent(this, HistoryActivity.class)));
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(dp(40), dp(30));
        mLp.leftMargin = dp(4);
        topBarExtra.addView(mine, mLp);

        GlassControl kids = iconButton(4);
        kids.setId(View.generateViewId());
        kids.setOnClickListener(v -> openKids());
        LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(dp(40), dp(30));
        kLp.leftMargin = dp(4);
        topBarExtra.addView(kids, kLp);

        GlassControl cast = iconButton(5);
        cast.setId(View.generateViewId());
        cast.setOnClickListener(v -> startActivity(new Intent(this, CastPairActivity.class)));
        LinearLayout.LayoutParams castLp = new LinearLayout.LayoutParams(dp(40), dp(30));
        castLp.leftMargin = dp(4);
        topBarExtra.addView(cast, castLp);

        GlassControl quality = iconButton(6);
        quality.setId(View.generateViewId());
        quality.setOnClickListener(v -> startActivity(new Intent(this, QualityActivity.class)));
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(dp(40), dp(30));
        qLp.leftMargin = dp(4);
        topBarExtra.addView(quality, qLp);
        mQualityBtn = quality;

        // 顶栏横向双向导航：直播 ↔ 搜索 ↔ 历史 ↔ 少儿 ↔ 投屏 ↔ 画质（到头不乱跳）
        search.setNextFocusLeftId(tabShell.getId());
        search.setNextFocusRightId(mine.getId());
        mine.setNextFocusLeftId(search.getId());
        mine.setNextFocusRightId(kids.getId());
        kids.setNextFocusLeftId(mine.getId());
        kids.setNextFocusRightId(cast.getId());
        cast.setNextFocusLeftId(kids.getId());
        cast.setNextFocusRightId(quality.getId());
        quality.setNextFocusLeftId(cast.getId());
        quality.setNextFocusRightId(quality.getId());
        search.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                tabIndex = LIVE_TAB;
                tabShell.requestFocus();
                moveTabLens(LIVE_TAB, false);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_UP) {
                // 离开顶栏进入内容区：Tab 索引复位到当前分类，避免下次回到 Tab 栏时错位到「直播」
                tabIndex = current;
                tabShell.post(() -> moveTabLens(current, false));
            }
            return false;
        });

        // 顶栏钉在页面之上：滚动时内容从它下面穿过，玻璃条才像个常驻的坞
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(-1, dp(58));
        barLp.topMargin = dp(24);
        barLp.leftMargin = safeH;
        barLp.rightMargin = safeH;
        rootFrame.addView(bar, barLp);
    }

    /** 顶栏图标按钮：统一奶白玻璃胶囊样式 */
    private GlassControl iconButton(int icon) {
        GlassControl b = new GlassControl(this);
        b.setIcon(icon);
        b.setLabel("");
        b.setTextSizePx(dpF(12));
        b.setTextColor(0xD9E6EBF2);
        b.setLitTextColor(0xFF0B0D11);
        b.setBaseColor(0xB8FFFFFF);
        b.setActiveColor(0xF2FFFFFF);
        b.setGhostMode(true);
        b.setNoShadow(true);
        b.setRadiusPx(dp(15));
        return b;
    }

    /** 少儿专区入口：首次设置 PIN，之后校验 PIN 进入 */
    private void openKids() {
        boolean first = !KidsMode.hasPin(this);
        EditText et = new EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        et.setHint(first ? "设置4位家长PIN" : "输入家长PIN");
        et.setGravity(Gravity.CENTER);
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(first ? "设置家长锁" : "家长验证")
                .setMessage(first ? "用于退出少儿专区，请牢记" : "输入 PIN 进入少儿专区")
                .setView(et)
                .setPositiveButton("确定", (dlg, w) -> {
                    String pin = et.getText().toString().trim();
                    if (pin.length() < 4) {
                        Toast.makeText(this, "PIN 至少 4 位", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (first) {
                        KidsMode.setPin(this, pin);
                        KidsMode.setOn(this, true);
                        startActivity(new Intent(this, KidsActivity.class));
                    } else if (KidsMode.checkPin(this, pin)) {
                        KidsMode.setOn(this, true);
                        startActivity(new Intent(this, KidsActivity.class));
                    } else {
                        Toast.makeText(this, "PIN 错误", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .create();
        Ui.fitDialog(d);
        d.show();
    }

    // ================= 大标题行 =================
    private void buildBigTitleRow() {
        LinearLayout row = new LinearLayout(this);
        titleRow = row;
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);

        bigTitle = new TextView(this);
        bigTitle.setText(CAT_NAMES[0]);
        bigTitle.setTextSize(26);
        bigTitle.setTextColor(C_TEXT);
        bigTitle.setTypeface(SERIF_BOLD);
        bigTitle.setSingleLine(true);
        row.addView(bigTitle, new LinearLayout.LayoutParams(0, -2, 1f));

        sectionCount = new TextView(this);
        sectionCount.setText("正在加载…");
        sectionCount.setTextSize(10.5f);
        sectionCount.setTextColor(C_TEXT3);
        sectionCount.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        row.addView(sectionCount, new LinearLayout.LayoutParams(-2, -2));

        int safeH = Ui.safeMarginH(this, 48);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, dp(36));
        rp.topMargin = dp(10);
        rp.leftMargin = safeH;
        rp.rightMargin = safeH;
        content.addView(row, rp);
    }

    // ================= 精选 Hero =================
    private void buildHero() {
        heroRow = new LinearLayout(this);
        heroRow.setOrientation(LinearLayout.HORIZONTAL);
        heroRow.setClipChildren(false);
        hero = buildHeroView();
        heroRow.addView(hero.shell, new LinearLayout.LayoutParams(-1, dp(200)));
        int safeH = Ui.safeMarginH(this, 48);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, dp(200));
        hp.topMargin = dp(6);
        hp.leftMargin = safeH;
        hp.rightMargin = safeH;
        content.addView(heroRow, hp);
    }

    private HeroHolder buildHeroView() {
        FrameLayout shell = new FrameLayout(this);
        shell.setBackground(rounded(C_SURFACE, 14));
        shell.setFocusable(true);
        shell.setClickable(true);
        shell.setDefaultFocusHighlightEnabled(false);
        shell.setClipChildren(false);
        shell.setClipToPadding(false);

        FrameLayout card = new FrameLayout(this);
        card.setBackground(rounded(C_SURFACE, 14));
        card.setClipToOutline(true);
        card.setClipChildren(false);

        // 海报横向铺满整个长条：单层 CENTER_CROP + 轻模糊（无竖图居中）
        ImageView heroBg = new ImageView(this);
        heroBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroBg.setAlpha(0.75f);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            heroBg.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                    14f, 14f, android.graphics.Shader.TileMode.CLAMP));
        }
        card.addView(heroBg, new FrameLayout.LayoutParams(-1, -1));

        // 左右渐变压暗：保证文字与右侧海报可读
        final View heroScrim = new View(this);
        heroScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xD9000000, 0xA6000000, 0x2E000000}));
        card.addView(heroScrim, new FrameLayout.LayoutParams(-1, -1));

        // 玻璃薄层：顶部一点湿润高光 + 底部折射暗边，让 200dp 的长条不是一块平色
        View sheen = new View(this);
        sheen.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x1CFFFFFF, 0x0AFFFFFF, 0x00000000, 0x26000000}));
        card.addView(sheen, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setGravity(Gravity.CENTER_VERTICAL);
        textCol.setPadding(dp(22), dp(14), dp(14), dp(14));

        TextView tag = new TextView(this);
        tag.setText("首播");
        tag.setTextSize(9.5f);
        tag.setTextColor(C_GOLD);
        tag.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));

        TextView title = new TextView(this);
        title.setTextSize(26);
        title.setTextColor(C_TEXT);
        title.setTypeface(SERIF_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);

        TextView meta = new TextView(this);
        meta.setTextSize(11);
        meta.setTextColor(C_TEXT2);
        meta.setMaxLines(2);
        meta.setEllipsize(TextUtils.TruncateAt.END);

        TextView desc = new TextView(this);
        desc.setTextSize(11);
        desc.setTextColor(C_TEXT2);
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.END);

        textCol.addView(tag, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(-1, -2);
        tLp.topMargin = dp(4);
        textCol.addView(title, tLp);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
        mLp.topMargin = dp(4);
        textCol.addView(meta, mLp);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-1, -2);
        dLp.topMargin = dp(3);
        textCol.addView(desc, dLp);

        card.addView(textCol, new FrameLayout.LayoutParams(dp(340), -1));

        // 右侧清晰原图（背景已在整条上模糊铺满）
        FrameLayout art = new FrameLayout(this);
        final float heroRad = dp(10);
        art.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), heroRad);
            }
        });
        art.setClipToOutline(true);
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.addView(image, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout.LayoutParams artLp = new FrameLayout.LayoutParams(dp(124), dp(186));
        artLp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        artLp.rightMargin = dp(14);
        card.addView(art, artLp);

        shell.addView(card, new FrameLayout.LayoutParams(-1, -1));

        final GlassRing heroRing = new GlassRing(this).radius(dp(14));
        heroRing.setAlpha(0.5f);
        card.addView(heroRing, new FrameLayout.LayoutParams(-1, -1));

        shell.setOnFocusChangeListener((v, hasFocus) -> {
            // Hero 长条聚焦：不缩放（避免超出屏幕被边缘裁切），用提亮 + 投影区分焦点
            v.animate().scaleX(1f).scaleY(1f).setDuration(160).start();
            card.setElevation(hasFocus ? dp(26) : 0);
            card.setBackground(rounded(hasFocus ? 0xFF1C1F26 : C_SURFACE, 14));
            heroScrim.setAlpha(hasFocus ? 0.55f : 1f);
            heroRing.animate().alpha(hasFocus ? 1f : 0.5f).setDuration(200).start();
        });

        HeroHolder h = new HeroHolder();
        h.shell = shell;
        h.card = card;
        h.bg = heroBg;
        h.image = image;
        h.tag = tag;
        h.title = title;
        h.meta = meta;
        h.desc = desc;
        return h;
    }

    // ================= 内容校验（防串类） =================
    /** 特摄/超英真人剧（易被服务端误归进电视剧） */
    private static final String[] TOKUSATSU_KW = {
            "奥特曼", "奥特", "假面骑士", "超级战队", "战队", "铠甲勇士", "巨神战击队",
            "巴啦啦", "蒙面", "特摄", "恐龙战队", "牙狼", "宇宙战队", "铁甲小宝",
            // 港台译法的奥特曼系列（超人艾斯/超人太郎/超人七号…）
            "超人艾斯", "超人太郎", "超人七号", "超人吉田", "超人帝拿", "超人佳亚",
            "超人梅比斯", "超人迪加", "超人ZERO", "超人胜利", "奥特Q"
    };
    /** 动画特征 */
    private static final String[] ANIME_KW = {
            "动画", "动漫", "剧场版", "OVA", "OAD", "TV版", "第", "话", "番外"
    };
    /** 综艺特征 */
    private static final String[] VARIETY_KW = {
            "真人秀", "脱口秀", "综艺", "第", "期", "节目", "欢乐喜剧人", "脱口"
    };

    private static boolean hasAny(String text, String[] keys) {
        if (text == null) return false;
        for (String k : keys) {
            if (text.contains(k)) return true;
        }
        return false;
    }

    /** 分类归属校验：字段 + 内容双重判定，避免「超人艾斯」这类特摄混进电视剧 */
    private boolean belongsToCategory(Api.Movie m, int catIndex) {
        if (m == null) return false;
        if (m.typeId1 != CAT_IDS[Math.min(catIndex, CAT_IDS.length - 1)]) return false;
        String name = m.name == null ? "" : m.name;
        String cls = m.class_ == null ? "" : m.class_;

        // 所有分类都排除特摄/超英真人剧（它们不属于电影/电视剧/综艺/短剧任一常规类）
        if (hasAny(name, TOKUSATSU_KW)) return false;

        switch (catIndex) {
            case 0:   // 电影：排除剧集化的东西
                if (name.contains("剧场版") || name.contains("OVA")) return false;
                if (name.contains("第") && (name.contains("集") || name.contains("话"))) return false;
                return true;
            case 1:   // 电视剧：排除动画、电影版、特摄
                if (hasAny(name, new String[]{"动画", "动漫", "剧场版", "剧场", "OVA", "OAD"})) return false;
                if (cls.contains("动画")) return false;
                if (name.contains("超人") || name.contains("假面骑士") || name.contains("奥特")) return false;
                return true;
            case 3:   // 动漫：typeId1 已保证，仅排除真人特摄类
                return true;
            case 2:   // 综艺：排除剧集/电影
                if (name.contains("剧场版")) return false;
                return !hasAny(name, new String[]{"奥特曼", "假面骑士", "动画", "动漫"});
            case 4:   // 短剧：排除动画/特摄
                return !hasAny(name, new String[]{"动画", "动漫", "奥特曼", "假面骑士"});
            default:
                return true;
        }
    }

    // ================= Shelf 分区 =================
    /**
     * 各分类的栏目定义：{标题, sort, sortBy}
     * 实测排序语义：1/1 最新上架 · 1/2 年份最老（怀旧） · 2/2 高分 · 3/1 热度
     */
    private static final String[][][] SHELF_DEFS = {
            // 0 电影
            {{"蓝光片库", null, null}, {"高分推荐", "2", "2"}, {"怀旧经典", "1", "2"},
             {"最新上线", "1", "1"}, {"热门动作", "3", "1"}},
            // 1 电视剧
            {{"热播剧集", null, null}, {"高分好剧", "2", "2"}, {"经典老剧", "1", "2"},
             {"最新上线", "1", "1"}, {"人气剧集", "3", "1"}},
            // 2 综艺
            {{"热门综艺", null, null}, {"高分综艺", "2", "2"}, {"经典综艺", "1", "2"},
             {"最新上线", "1", "1"}},
            // 3 动漫
            {{"热门动漫", null, null}, {"高分神作", "2", "2"}, {"怀旧经典", "1", "2"},
             {"最新更新", "1", "1"}},
            // 4 短剧
            {{"热门短剧", null, null}, {"高分短剧", "2", "2"}, {"最新上线", "1", "1"}}
    };
    private void buildShelves() {
        shelfWrap = new LinearLayout(this);
        shelfWrap.setOrientation(LinearLayout.VERTICAL);
        shelfWrap.setClipChildren(false);
        shelfWrap.setClipToPadding(false);

        shelfA = new LinearLayout(this);
        shelfB = new LinearLayout(this);
        shelfWrap.addView(shelfA, new LinearLayout.LayoutParams(-1, -2));
        shelfWrap.addView(shelfB, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = dp(20);
        content.addView(shelfWrap, sp);
    }

    /** 分区标题 */
    private TextView shelfTitle(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15);
        t.setTextColor(C_TEXT);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    /** 横向 Shelf：通栏滚动 + 内部安全留白，卡片滑动与放大均不被左右边界硬切 */
    private LinearLayout buildShelfRow(String title, boolean wide) {
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.VERTICAL);
        section.setClipChildren(false);
        section.setClipToPadding(false);

        int safeH = Ui.safeMarginH(this, 48);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(-1, -2);
        titleLp.leftMargin = safeH;
        titleLp.rightMargin = safeH;
        section.addView(shelfTitle(title), titleLp);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setClipChildren(false);
        hsv.setClipToPadding(false);
        hsv.setFillViewport(false);
        hsv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        // 左右留出安全区 padding 并关闭 clipToPadding：静置对齐基准线，滚动/放大时不切割海报
        // 底部留 12dp 余量：卡片文字/海报底部不贴 hsv 边界，避免被滚动容器裁切
        hsv.setPadding(safeH, dp(6), safeH, dp(12));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        hsv.addView(row, new HorizontalScrollView.LayoutParams(-2, -2));

        // 高度按卡片实际高度给足：海报 174 + 文案 ~46 + 内边距 10 = ~221dp，
        // 再留 1.06 倍放大的溢出余量与上下 padding。旧值 286dp 会在每栏底部留下 ~47dp 死白，
        // 让「一屏只装得下一栏」，遥控器上下键因此跨栏失稳。
        int rowH = dp(252);
        LinearLayout.LayoutParams hsvLp = new LinearLayout.LayoutParams(-1, rowH);
        hsvLp.topMargin = dp(8);
        section.addView(hsv, hsvLp);
        return section;
    }

    private void rebuildShelves() {
        // 清掉上一次分类的动态栏目（保留 shelfA / shelfB 两个容器）
        for (int i = shelfWrap.getChildCount() - 1; i >= 0; i--) {
            View ch = shelfWrap.getChildAt(i);
            if (ch != shelfA && ch != shelfB) shelfWrap.removeViewAt(i);
        }
        shelfA.removeAllViews();
        shelfB.removeAllViews();
        // 游标重置：每切一次频道从第 1 页重新计
        shelfAPage = 1;
        shelfBPage = 1;
        shelfAEnd = shelfBEnd = false;
        loadingMoreA = loadingMoreB = false;

        // 第一行：16:9 宽卡（用首屏数据，保证立即可见）
        int ci = Math.min(Math.max(current, 0), SHELF_DEFS.length - 1);
        String[][] defs = SHELF_DEFS[ci];
        int catId = CAT_IDS[Math.min(Math.max(current, 0), CAT_IDS.length - 1)];

        LinearLayout secA = buildShelfRow(defs[0][0], true);
        LinearLayout rowA = (LinearLayout) ((HorizontalScrollView) secA.getChildAt(1)).getChildAt(0);
        int n = Math.min(movies.size(), 12);
        for (int i = 0; i < n; i++) rowA.addView(buildWideCard(movies.get(i)));
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(-1, -2);
        shelfA.addView(secA, aLp);
        hsvA = (HorizontalScrollView) secA.getChildAt(1);
        hsvA.setOnScrollChangeListener((v, sx, sy, osx, osy) -> maybeLoadMoreA());

        // 电影 Tab：在「蓝光片库」之后插入「4K片库」——实时调用上游 CMS 4K 源库，不落地
        if (ci == 0) add4KShelf();

        // 其余栏目：各用不同排序拉数据（高分/怀旧/最新/热度），按分类不同标题
        for (int d = 1; d < defs.length; d++) {
            addDataShelf(defs[d][0], catId, defs[d][1], defs[d][2], d);
        }

        if (movies.isEmpty()) {
            shelfA.setVisibility(View.GONE);
            shelfB.setVisibility(View.GONE);
        } else {
            shelfA.setVisibility(View.VISIBLE);
            shelfB.setVisibility(View.VISIBLE);
        }
    }

    /** 4K片库：实时调用上游 CMS 4K 源库（search4K），精确过滤后竖版海报横滑行。
     *  卡片自带 sourceUrl，点击详情/播放自动走 CMS 链路；失败或空则整行隐藏。 */
    private void add4KShelf() {
        final int seq = loadSeq;
        final LinearLayout section = buildShelfRow("4K片库", false);
        final LinearLayout row = (LinearLayout)
                ((HorizontalScrollView) section.getChildAt(1)).getChildAt(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(20);
        shelfWrap.addView(section, lp);

        TextView loading = new TextView(this);
        loading.setText("4K 片库加载中…");
        loading.setTextSize(11);
        loading.setTextColor(C_TEXT3);
        loading.setPadding(dp(8), dp(12), dp(8), dp(12));
        row.addView(loading);

        new AsyncTask<Void, Void, List<Api.Movie>>() {
            @Override protected List<Api.Movie> doInBackground(Void... v) {
                try { return CmsApi.search4K(20); }
                catch (Exception e) {
                    Api.debug("4K shelf fail " + e);
                    return null;
                }
            }
            @Override protected void onPostExecute(List<Api.Movie> list) {
                if (seq != loadSeq) return;
                row.removeAllViews();
                if (list == null || list.isEmpty()) {
                    section.setVisibility(View.GONE);
                    return;
                }
                // 按证据分级排序：证实真4K → 待播放证实 → 实测非4K（不删片，只是把靠得住的排前）
                java.util.Collections.sort(list, (a, b) ->
                        Integer.compare(rank4K(b), rank4K(a)));
                int nReal = 0, nFake = 0, nUnknown = 0;
                for (Api.Movie m : list) {
                    int g = rank4K(m);
                    if (g == 2) nReal++;
                    else if (g == 0) nFake++;
                    else nUnknown++;
                    row.addView(buildPosterCard(m));
                }
                // 标题如实反映证据情况，不再笼统自称一片「4K」
                if (section.getChildAt(0) instanceof TextView) {
                    StringBuilder sb = new StringBuilder("4K片库");
                    if (nReal > 0) sb.append("  ·  真4K ").append(nReal);
                    if (nFake > 0) sb.append("  ·  实测非4K ").append(nFake);
                    if (nUnknown > 0) sb.append("  ·  待播放证实 ").append(nUnknown);
                    ((TextView) section.getChildAt(0)).setText(sb);
                }
                Api.debug("4K shelf ready n=" + list.size()
                        + " real=" + nReal + " fake=" + nFake + " unknown=" + nUnknown);
            }
        }.execute();
    }

    /** 4K片库排序权重：2=证实真4K，1=暂无证据，0=实测非4K（噱头源垫底） */
    private int rank4K(Api.Movie m) {
        int g = QualityVerdict.grade(this, QualityVerdict.firstUrl(m.playUrlRaw), m.name);
        return g == QualityVerdict.GRADE_4K ? 2 : g == QualityVerdict.GRADE_UNKNOWN ? 1 : 0;
    }

    /** 数据栏目：异步按排序拉取，填充为竖版海报行 */
    private void addDataShelf(final String title, final int catId,
                              final String sort, final String sortBy, final int order) {
        final int seq = loadSeq;
        final LinearLayout section = buildShelfRow(title, false);
        final LinearLayout row = (LinearLayout)
                ((HorizontalScrollView) section.getChildAt(1)).getChildAt(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(20);   // 栏目之间统一间距
        shelfWrap.addView(section, lp);

        // 加载占位（避免高度跳动）
        TextView loading = new TextView(this);
        loading.setText("加载中…");
        loading.setTextSize(11);
        loading.setTextColor(C_TEXT3);
        loading.setPadding(dp(8), dp(12), dp(8), dp(12));
        row.addView(loading);

        new AsyncTask<Void, Void, List<Api.Movie>>() {
            @Override protected List<Api.Movie> doInBackground(Void... v) {
                try { return Api.shelf(catId, sort, sortBy, 1, 14); }
                catch (Exception e) {
                    Api.debug("shelf " + title + " fail " + e);
                    return null;
                }
            }
            @Override protected void onPostExecute(List<Api.Movie> list) {
                if (seq != loadSeq) return;
                row.removeAllViews();
                if (list == null || list.isEmpty()) {
                    TextView empty = new TextView(MainActivity.this);
                    empty.setText("暂无内容");
                    empty.setTextSize(11);
                    empty.setTextColor(C_TEXT3);
                    empty.setPadding(dp(8), dp(12), dp(8), dp(12));
                    row.addView(empty);
                    return;
                }
                int shown = 0;
                for (Api.Movie m : list) {
                    if (!belongsToCategory(m, Math.min(Math.max(current, 0), CAT_IDS.length - 1)))
                        continue;
                    row.addView(buildPosterCard(m));
                    shown++;
                }
                if (shown == 0) {
                    TextView empty = new TextView(MainActivity.this);
                    empty.setText("暂无内容");
                    empty.setTextSize(11);
                    empty.setTextColor(C_TEXT3);
                    empty.setPadding(dp(8), dp(12), dp(8), dp(12));
                    row.addView(empty);
                }
            }
        }.execute();
    }

    /** 16:9 横向卡片 */
    private View buildWideCard(final Api.Movie m) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setClipChildren(false);
        item.setFocusable(true);
        item.setClickable(true);
        item.setDefaultFocusHighlightEnabled(false);
        item.setPadding(dp(5), dp(5), dp(5), dp(5));

        FrameLayout thumb = new FrameLayout(this);
        thumb.setBackground(rounded(C_ELEVATED, 10));
        thumb.setClipToOutline(true);

        PosterFitView img = new PosterFitView(this);
        img.setCornerRadius(dp(10));
        thumb.addView(img, new FrameLayout.LayoutParams(-1, -1));

        GlassRing ring = new GlassRing(this).radius(dp(10));
        ring.setAlpha(0f);
        thumb.addView(ring, new FrameLayout.LayoutParams(-1, -1));

        item.addView(thumb, new LinearLayout.LayoutParams(dp(116), dp(174)));

        TextView title = new TextView(this);
        title.setText(m.name);
        title.setTextSize(11.5f);
        title.setTextColor(C_TEXT);
        title.setTypeface(SERIF_BOLD);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(dp(116), -2);
        tLp.topMargin = dp(8);
        item.addView(title, tLp);

        TextView meta = new TextView(this);
        meta.setText(metaOf(m));
        meta.setTextSize(9.5f);
        meta.setTextColor(C_TEXT2);
        meta.setMaxLines(1);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(dp(116), -2);
        mLp.topMargin = dp(3);
        item.addView(meta, mLp);

        loadPoster(img, m.pic);
        item.setOnClickListener(v -> DetailActivity.open(this, m, img));
        item.setOnFocusChangeListener((v, f) -> {
            v.animate().scaleX(f ? 1.06f : 1f).scaleY(f ? 1.06f : 1f)
                    .setDuration(220).start();
            thumb.setElevation(f ? dp(18) : 0);
            ring.animate().alpha(f ? 1f : 0f).setDuration(200).start();
            title.setTextColor(f ? C_GOLD : C_TEXT);
            if (f) revealInShelf(v);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(126), -2);
        lp.rightMargin = dp(12);
        return item;
    }

    /** 2:3 竖版海报卡片 */
    private View buildPosterCard(final Api.Movie m) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setClipChildren(false);
        item.setFocusable(true);
        item.setClickable(true);
        item.setDefaultFocusHighlightEnabled(false);
        item.setPadding(dp(5), dp(5), dp(5), dp(5));

        FrameLayout box = new FrameLayout(this);
        box.setBackground(rounded(C_ELEVATED, 10));
        box.setClipToOutline(true);

        PosterFitView img = new PosterFitView(this);
        img.setCornerRadius(dp(10));
        box.addView(img, new FrameLayout.LayoutParams(-1, -1));

        GlassRing ring = new GlassRing(this).radius(dp(10));
        ring.setAlpha(0f);
        box.addView(ring, new FrameLayout.LayoutParams(-1, -1));

        item.addView(box, new LinearLayout.LayoutParams(dp(116), dp(174)));

        TextView title = new TextView(this);
        title.setText(m.name);
        title.setTextSize(11);
        title.setTextColor(C_TEXT);
        title.setTypeface(SERIF_BOLD);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(dp(116), -2);
        tLp.topMargin = dp(7);
        item.addView(title, tLp);

        TextView meta = new TextView(this);
        // 实测标注：揭穿"标称4K实则1080p"。只信解码实测/清单证据，不用标题推断，避免误导
        String vUrl = QualityVerdict.firstUrl(m.playUrlRaw);
        if (vUrl.isEmpty() && m.sourceUrl != null && m.sourceUrl.startsWith("http")) vUrl = m.sourceUrl;
        String tag4K = QualityVerdict.claims4K(m.name)
                ? QualityVerdict.honest4KTag(this, vUrl, m.name) : "";
        if ("真4K".equals(tag4K)) {
            meta.setText("真4K · " + shortYear(m.year));
            meta.setTextColor(0xFF5BC08A);           // 绿=证据证实的真4K
        } else if (tag4K.isEmpty()) {
            meta.setText(shortYear(m.year));
            meta.setTextColor(C_TEXT2);
        } else {
            meta.setText(tag4K);                     // 实测1080P·标4K / 未证实4K
            meta.setTextColor(tag4K.startsWith("未证实") ? C_TEXT3 : 0xFFE0A94A);
        }
        meta.setTextSize(9.5f);
        meta.setMaxLines(1);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(dp(116), -2);
        mLp.topMargin = dp(2);
        item.addView(meta, mLp);

        loadPoster(img, m.pic);
        item.setOnClickListener(v -> DetailActivity.open(this, m, img));
        item.setOnFocusChangeListener((v, f) -> {
            v.animate().scaleX(f ? 1.06f : 1f).scaleY(f ? 1.06f : 1f)
                    .setDuration(220).start();
            box.setElevation(f ? dp(18) : 0);
            ring.animate().alpha(f ? 1f : 0f).setDuration(200).start();
            title.setTextColor(f ? C_GOLD : C_TEXT);
            if (f) revealInShelf(v);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(126), -2);
        lp.rightMargin = dp(12);
        return item;
    }

    private String metaOf(Api.Movie m) {
        int eps = m.episodes == null ? 0 : m.episodes.size();
        StringBuilder sb = new StringBuilder();
        if (m.class_ != null && !m.class_.isEmpty()) sb.append(m.class_);
        String yr = shortYear(m.year);
        if (!yr.isEmpty()) { if (sb.length() > 0) sb.append(" · "); sb.append(yr); }
        if (eps > 0) { if (sb.length() > 0) sb.append(" · "); sb.append(eps).append("集"); }
        return sb.toString();
    }

    // ================= 频道 Tab =================
    /** 顶栏配色：镜片是否显亮取决于顶栏有没有焦点 */
    private void paintTabs() {
        if (tabStrip != null) tabStrip.setBarFocused(tabShell != null && tabShell.isFocused());
    }

    /** 镜片滑到某个 tab：位置 + 宽度一起插值，带一点过冲（松手回弹的手感） */
    private void moveTabLens(int i, boolean instant) {
        if (tabStrip != null) tabStrip.select(i, !instant);
    }

    // ================= 筛选 =================
    private GradientDrawable pill(int color, boolean focused, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(radius));
        d.setColor(color);
        if (focused) d.setStroke(dp(2), Color.WHITE);
        else d.setStroke(dp(1), C_BORDER);
        return d;
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(radius));
        d.setColor(color);
        return d;
    }

    private void buildFilterEntry() {
        filterEntry = new GlassControl(this);
        filterEntry.setLabel("类型筛选：" + activeFilter);
        filterEntry.setTextSizePx(dpF(10.5));
        filterEntry.setTextColor(0xFFC9CDD4);
        filterEntry.setLitTextColor(0xFFFFFFFF);
        filterEntry.setBaseColor(0x1AFFFFFF);
        filterEntry.setActiveColor(0x33FFFFFF);
        filterEntry.setGhostMode(false);
        filterEntry.setRadiusPx(dp(12));
        filterEntry.setPadH(dp(14));
        filterEntry.setOnClickListener(v -> openFilterPanel());
        filterEntry.setNextFocusUpId(tabShell != null ? tabShell.getId() : View.NO_ID);
        // 挂到大标题行：彻底避免与居中 Tab 重叠
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(26));
        lp.rightMargin = dp(14);
        if (titleRow != null) titleRow.addView(filterEntry, 1, lp);
    }

    private void buildFilterPanel() {
        filterOverlay = new FrameLayout(this);
        filterOverlay.setBackgroundColor(0xD9000000);
        filterOverlay.setVisibility(View.GONE);
        filterOverlay.setFocusable(true);
        filterOverlay.setFocusableInTouchMode(true);
        filterOverlay.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(GlassKit.surface(dp(20), false, false, null));
        panel.setPadding(dp(24), dp(20), dp(24), dp(20));

        TextView title = new TextView(this);
        title.setText("类型筛选");
        title.setTextSize(14);
        title.setTextColor(C_TEXT);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        panel.addView(title, new LinearLayout.LayoutParams(-2, -2));

        int cols = 3;
        for (int i = 0; i < FILTERS.length; i += cols) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = 0; j < cols && i + j < FILTERS.length; j++) {
                final String label = FILTERS[i + j];
                GlassControl chip = new GlassControl(this);
                chip.setLabel(label);
                chip.setTextSizePx(dpF(11.5));
                chip.setTextColor(label.equals(activeFilter) ? C_CANVAS : C_TEXT2);
                chip.setRadiusPx(dp(10));
                chip.setPadH(dp(8));
                chip.setBaseColor(label.equals(activeFilter) ? C_GOLD : GlassKit.FIELD);
                chip.setActiveColor(label.equals(activeFilter) ? C_GOLD : GlassKit.FIELD_ACTIVE);
                chip.setOnClickListener(v -> { setFilter(label); closeFilterPanel(); });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
                lp.leftMargin = j == 0 ? 0 : dp(8);
                lp.topMargin = dp(10);
                row.addView(chip, lp);
                filterChips[i + j] = chip;
            }
            panel.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }

        GlassControl cancel = new GlassControl(this);
        cancel.setLabel("取消");
        cancel.setTextSizePx(dpF(11.5));
        cancel.setTextColor(C_TEXT2);
        cancel.setRadiusPx(dp(20));
        cancel.setPadH(dp(16));
        cancel.setOnClickListener(v -> closeFilterPanel());
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-1, dp(40));
        cLp.topMargin = dp(16);
        panel.addView(cancel, cLp);

        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(dp(420), -2);
        panelLp.gravity = Gravity.CENTER;
        filterOverlay.addView(panel, panelLp);
        rootFrame.addView(filterOverlay, new FrameLayout.LayoutParams(-1, -1));

        loading = new ProgressBar(this);
        loading.setIndeterminateTintList(ColorStateList.valueOf(C_GOLD));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(40), dp(40));
        lp.gravity = Gravity.CENTER;
        rootFrame.addView(loading, lp);

        empty = new TextView(this);
        empty.setText("暂无影片 · 请检查网络后重试");
        empty.setTextSize(12);
        empty.setTextColor(C_TEXT2);
        empty.setGravity(Gravity.CENTER);
        empty.setVisibility(View.GONE);
        rootFrame.addView(empty, new FrameLayout.LayoutParams(-1, -1));
    }

    private void openFilterPanel() {
        if (filterOverlay == null) return;
        if (content != null) content.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        filterOverlay.setVisibility(View.VISIBLE);
        for (int i = 0; i < filterChips.length; i++) {
            if (FILTERS[i].equals(activeFilter) && filterChips[i] != null) {
                filterChips[i].requestFocus();
                return;
            }
        }
        if (filterChips.length > 0 && filterChips[0] != null) filterChips[0].requestFocus();
    }

    private void closeFilterPanel() {
        if (filterOverlay != null) filterOverlay.setVisibility(View.GONE);
        if (content != null) content.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (filterEntry != null) filterEntry.requestFocus();
    }

    private long lastBackTs;
    @Override public boolean dispatchKeyEvent(KeyEvent ev) {
        // 遥控器上下键：整栏对齐导航。系统默认只会「把下一个可聚焦控件推进视口」，
        // 栏高接近视口高时会跨栏、回退、最整卡在半屏空白处。
        if (ev.getAction() == KeyEvent.ACTION_DOWN && pageScroll instanceof TvScrollView) {
            TvScrollView tv = (TvScrollView) pageScroll;
            int kc = ev.getKeyCode();
            if (kc == KeyEvent.KEYCODE_DPAD_DOWN && tv.navShelf(1)) return true;
            if (kc == KeyEvent.KEYCODE_DPAD_UP && tv.navShelf(-1)) return true;
            if (kc == KeyEvent.KEYCODE_PAGE_DOWN && tv.pageScrollBy(1)) return true;
            if (kc == KeyEvent.KEYCODE_PAGE_UP && tv.pageScrollBy(-1)) return true;
        }
        return super.dispatchKeyEvent(ev);
    }

    @Override public void onBackPressed() {
        if (filterOverlay != null && filterOverlay.getVisibility() == View.VISIBLE) {
            closeFilterPanel();
            return;
        }
        // 首页返回：屏幕中间弹退出提示（2 秒内再按一次才退出）
        long now = System.currentTimeMillis();
        if (now - lastBackTs < 2000) {
            finish();
            return;
        }
        lastBackTs = now;
        Toast t = Toast.makeText(this, "再按一次返回退出应用", Toast.LENGTH_SHORT);
        t.setGravity(Gravity.CENTER, 0, 0);
        t.show();
    }

    private void setFilter(String label) {
        activeFilter = label;
        if (filterEntry != null) filterEntry.setLabel("类型筛选：" + label);
        for (int i = 0; i < filterChips.length; i++) {
            GlassControl c = filterChips[i];
            if (c == null) continue;
            boolean on = FILTERS[i].equals(label);
            c.setBaseColor(on ? C_GOLD : GlassKit.FIELD);
            c.setActiveColor(on ? C_GOLD : GlassKit.FIELD_ACTIVE);
            c.setTextColor(on ? C_CANVAS : C_TEXT2);
            c.invalidate();
        }
        applyFilter();
    }

    private void applyFilter() {
        movies.clear();
        if ("全部".equals(activeFilter)) {
            movies.addAll(allMovies);
        } else {
            for (Api.Movie m : allMovies) {
                if (m.class_ != null && m.class_.contains(activeFilter)) movies.add(m);
            }
        }
        rebuildShelves();
        if (sectionCount != null) sectionCount.setText("共 " + movies.size() + " 部");
        if (empty != null) {
            boolean none = movies.isEmpty() && !loadingIsVisible();
            empty.setText("全部".equals(activeFilter)
                    ? "暂无影片 · 请检查网络后重试"
                    : "该分类暂无「" + activeFilter + "」影片");
            empty.setVisibility(none ? View.VISIBLE : View.GONE);
        }
    }

    private boolean loadingIsVisible() { return loading != null && loading.getVisibility() == View.VISIBLE; }

    // ================= Shelf 无限加载 =================
    /** 蓝光片库：滚到行尾 85% 自动追加下一页（page2 起） */
    private void maybeLoadMoreA() {
        if (hsvA == null || loadingMoreA || shelfAEnd) return;
        LinearLayout row = (LinearLayout) hsvA.getChildAt(0);
        int tail = row.getWidth() - hsvA.getScrollX() - hsvA.getWidth();
        if (tail > hsvA.getWidth() * 0.85f) return;
        loadingMoreA = true;
        final int page = shelfAPage + 1;
        new AsyncTask<Integer, Void, List<Api.Movie>>() {
            @Override protected List<Api.Movie> doInBackground(Integer... pg) {
                try { return Api.list(CAT_IDS[current], pg[0]); } catch (Exception e) { return null; }
            }
            @Override protected void onPostExecute(List<Api.Movie> result) {
                if (result == null || result.isEmpty()) { shelfAEnd = true; }
                else {
                    LinearLayout row = (LinearLayout) hsvA.getChildAt(0);
                    for (Api.Movie m : result) row.addView(buildWideCard(m));
                    shelfAPage = page;
                }
                loadingMoreA = false;
            }
        }.execute(page);
    }

    /** 热播推荐：滚到行尾 85% 自动追加下一页 */
    private void maybeLoadMoreB() {
        if (hsvB == null || loadingMoreB || shelfBEnd) return;
        LinearLayout row = (LinearLayout) hsvB.getChildAt(0);
        int tail = row.getWidth() - hsvB.getScrollX() - hsvB.getWidth();
        if (tail > hsvB.getWidth() * 0.85f) return;
        loadingMoreB = true;
        final int page = shelfBPage + 1;
        new AsyncTask<Integer, Void, List<Api.Movie>>() {
            @Override protected List<Api.Movie> doInBackground(Integer... pg) {
                try { return Api.list(CAT_IDS[current], pg[0]); } catch (Exception e) { return null; }
            }
            @Override protected void onPostExecute(List<Api.Movie> result) {
                if (result == null || result.isEmpty()) { shelfBEnd = true; }
                else {
                    LinearLayout row = (LinearLayout) hsvB.getChildAt(0);
                    for (Api.Movie m : result) row.addView(buildPosterCard(m));
                    shelfBPage = page;
                }
                loadingMoreB = false;
            }
        }.execute(page);
    }

    // ================= Hero 跑马灯 =================
    private android.os.Handler marqueeHandler;
    private Runnable marqueeRun;
    private int heroCursor = -1;
    private Api.Movie heroMovie;

    /** Hero 每 5 秒随机平移切换到另一部内容（首播推荐轮播） */
    private void startHeroMarquee() {
        if (hero == null || allMovies == null || allMovies.isEmpty()) return;
        stopHeroMarquee();
        heroCursor = -1;
        showNextHero();
        marqueeHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        marqueeRun = new Runnable() {
            @Override public void run() {
                showNextHero();
                if (marqueeHandler != null) marqueeHandler.postDelayed(this, 5000);
            }
        };
        marqueeHandler.postDelayed(marqueeRun, 5000);
    }

    private void showNextHero() {
        if (hero == null || allMovies == null || allMovies.isEmpty()) return;
        // 随机选一个与当前不同的
        int pick = heroCursor;
        if (allMovies.size() > 1) {
            java.util.Random rnd = new java.util.Random();
            while (pick == heroCursor) pick = rnd.nextInt(allMovies.size());
        } else {
            pick = 0;
        }
        heroCursor = pick;
        Api.Movie m = allMovies.get(pick);
        heroMovie = m;
        hero.shell.setVisibility(View.VISIBLE);
        hero.tag.setText(m.class_ != null && m.class_.contains("动作") ? "首播" : "热播");
        hero.title.setText(m.name);
        hero.meta.setText(metaOf(m));
        hero.desc.setText(m.desc == null ? "" : m.desc);
        loadPoster(hero.bg, m.pic);
        loadPoster(hero.image, m.pic);
        hero.shell.setOnClickListener(v -> DetailActivity.open(MainActivity.this, m, hero.image));
        // 平移入场：轻微位移动画，制造轮播感
        hero.shell.setAlpha(0.35f);
        hero.shell.animate().alpha(1f).setDuration(420).start();
    }

    private void stopHeroMarquee() {
        if (marqueeHandler != null && marqueeRun != null) {
            marqueeHandler.removeCallbacks(marqueeRun);
            marqueeHandler = null;
            marqueeRun = null;
        }
    }

    /** 直播：直接播放上次频道，同时后台刷新最新频道源 */
    private void openLive() {
        LiveSource.refreshAsync();
        Intent li = new Intent(this, PlaybackActivity.class);
        li.putExtra("id", 0);
        li.putExtra("nid", "");
        li.putExtra("name", "直播");
        li.putExtra("ep", "直播");
        li.putExtra("pic", "");
        li.putExtra("isLive", true);
        startActivity(li);
    }

    @Override protected void onResume() {
        super.onResume();
        if (tabIndex == LIVE_TAB) {
            tabIndex = current;
            if (tabShell != null) tabShell.post(() -> moveTabLens(current, false));
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        stopHeroMarquee();
    }

    private void selectTab(int i) {
        current = i;
        tabIndex = i;
        final int seq = ++loadSeq;
        // 每次切换 Tab 清除该分类缓存，强制向服务端实时拉取最新资源
        Api.clearCategoryCache(CAT_IDS[i]);
        stopHeroMarquee();
        if (pageScroll != null) pageScroll.scrollTo(0, 0);
        if (bigTitle != null) bigTitle.setText(CAT_NAMES[i]);
        // 立即清空上一频道内容（含全部动态栏目），等待新数据，避免残留
        if (hero != null) {
            hero.shell.setVisibility(View.INVISIBLE);
            hero.bg.setImageDrawable(null);
            hero.image.setImageDrawable(null);
            hero.title.setText("");
            hero.meta.setText("");
            hero.desc.setText("");
        }
        if (shelfWrap != null) {
            for (int k = shelfWrap.getChildCount() - 1; k >= 0; k--) {
                View ch = shelfWrap.getChildAt(k);
                if (ch != shelfA && ch != shelfB) shelfWrap.removeViewAt(k);
            }
        }
        if (shelfA != null) shelfA.removeAllViews();
        if (shelfB != null) shelfB.removeAllViews();
        if (sectionCount != null) sectionCount.setText("加载中…");
        paintTabs();
        // 镜片跟随「当前选中的频道」，焦点在别处时也不让镜子跑丢
        if (tabShell != null) tabShell.post(() -> moveTabLens(i, false));
        load(i, seq);
    }

    private void load(final int index, final int seq) {
        if (loading != null) loading.setVisibility(View.VISIBLE);
        if (empty != null) empty.setVisibility(View.GONE);
        new AsyncTask<Void, Void, List<Api.Movie>>() {
            @Override protected List<Api.Movie> doInBackground(Void... v) {
                try { return Api.list(CAT_IDS[index], 1); }
                catch (Exception e) {
                    Api.debug("list " + CAT_NAMES[index] + " EX: " + e);
                    return new ArrayList<>();
                }
            }
            @Override protected void onPostExecute(List<Api.Movie> result) {
                if (index != current || seq != loadSeq) return;
                if (loading != null) loading.setVisibility(View.GONE);
                List<Api.Movie> raw = result == null ? new ArrayList<>() : result;
                // 严格把控：只保留本分类内容（typeId1 与 Tab 分类一一对应），杜绝串类
                allMovies = new ArrayList<>();
                for (Api.Movie m : raw) {
                    if (belongsToCategory(m, index)) allMovies.add(m);
                }
                // 顺序随机动态更换（全量保留，质量不减）
                java.util.Collections.shuffle(allMovies, new java.util.Random());
                if (!allMovies.isEmpty() && hero != null) {
                    startHeroMarquee();
                }
                applyFilter();
                Api.debug("adapter " + CAT_NAMES[index] + " size=" + allMovies.size());
                if (allMovies.isEmpty()) Toast.makeText(MainActivity.this, "加载失败，请检查网络", Toast.LENGTH_LONG).show();
            }
        }.execute();
    }

    // ================= 海报加载 =================
    /** 加载海报到普通 ImageView（背景氛围层用，CENTER_CROP） */
    private static void loadPoster(final ImageView iv, final String url) {
        if (url == null || url.isEmpty()) {
            iv.setImageDrawable(null);
            return;
        }
        iv.setTag(url);
        Bitmap cached = POSTER_CACHE.get(url);
        if (cached != null) { iv.setImageBitmap(cached); return; }
        iv.setImageDrawable(null);
        new PosterTask(iv, url).execute(url);
    }

    /** 加载海报到顶部对齐裁切控件（前景完整图，铺满不切头顶） */
    private static void loadPoster(final TopCropImageView cv, final String url) {
        if (url == null || url.isEmpty()) {
            cv.setBitmap(null);
            return;
        }
        cv.setTag(url);
        Bitmap cached = POSTER_CACHE.get(url);
        if (cached != null) { cv.setBitmap(cached); return; }
        cv.setBitmap(null);
        new CropPosterTask(cv, url).execute(url);
    }

    private static class PosterTask extends AsyncTask<String, Void, Bitmap> {
        private final WeakReference<ImageView> viewRef;
        private final String key;
        PosterTask(ImageView iv, String key) { viewRef = new WeakReference<>(iv); this.key = key; }
        @Override protected Bitmap doInBackground(String... urls) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(urls[0]).openConnection();
                c.setConnectTimeout(12000);
                c.setReadTimeout(12000);
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12; TV)");
                InputStream in = c.getInputStream();
                Bitmap b = decodeScaled(in, 480);
                in.close();
                if (b != null) POSTER_CACHE.put(key, b);
                return b;
            } catch (Exception e) { return null; }
        }
        @Override protected void onPostExecute(Bitmap b) {
            ImageView iv = viewRef.get();
            if (iv != null && b != null && key.equals(iv.getTag())) iv.setImageBitmap(b);
        }
    }

    /** 加载海报到自适应容器：背景模糊铺满 + 前景完整显示，共用同一 bitmap */
    private static void loadPoster(final PosterFitView pv, final String url) {
        if (url == null || url.isEmpty()) {
            pv.setBitmap(null);
            return;
        }
        pv.setTag(url);
        Bitmap cached = POSTER_CACHE.get(url);
        if (cached != null) { pv.setBitmap(cached); return; }
        pv.setBitmap(null);
        new FitPosterTask(pv, url).execute(url);
    }

    private static class FitPosterTask extends AsyncTask<String, Void, Bitmap> {
        private final WeakReference<PosterFitView> viewRef;
        private final String key;
        FitPosterTask(PosterFitView pv, String key) { viewRef = new WeakReference<>(pv); this.key = key; }
        @Override protected Bitmap doInBackground(String... urls) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(urls[0]).openConnection();
                c.setConnectTimeout(12000);
                c.setReadTimeout(12000);
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12; TV)");
                InputStream in = c.getInputStream();
                Bitmap b = decodeScaled(in, 480);
                in.close();
                if (b != null) POSTER_CACHE.put(key, b);
                return b;
            } catch (Exception e) { return null; }
        }
        @Override protected void onPostExecute(Bitmap b) {
            PosterFitView pv = viewRef.get();
            if (pv != null && b != null && key.equals(pv.getTag())) pv.setBitmap(b);
        }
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
            // 低内存 / 32 位机型用 RGB_565：海报无透明通道，内存直接省一半
            if (Api.appContext != null && Ui.isMemTight(Api.appContext)) {
                o2.inPreferredConfig = Bitmap.Config.RGB_565;
                o2.inDither = true;
            }
            return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
        } catch (Exception e) {
            return null;
        }
    }

    private static class CropPosterTask extends AsyncTask<String, Void, Bitmap> {
        private final WeakReference<TopCropImageView> viewRef;
        private final String key;
        CropPosterTask(TopCropImageView cv, String key) { viewRef = new WeakReference<>(cv); this.key = key; }
        @Override protected Bitmap doInBackground(String... urls) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(urls[0]).openConnection();
                c.setConnectTimeout(12000);
                c.setReadTimeout(12000);
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12; TV)");
                InputStream in = c.getInputStream();
                Bitmap b = decodeScaled(in, 480);
                in.close();
                if (b != null) POSTER_CACHE.put(key, b);
                return b;
            } catch (Exception e) { return null; }
        }
        @Override protected void onPostExecute(Bitmap b) {
            TopCropImageView cv = viewRef.get();
            if (cv != null && b != null && key.equals(cv.getTag())) cv.setBitmap(b);
        }
    }


    /**
     * 聚焦卡片在横向 Shelf 里被屏幕左右边缘裁切时，自动滚动到完整可见。
     * 需要为放大后的卡片留出溢出余量（9%），否则卡片头尾仍会被切掉。
     */
    private void revealInShelf(final View v) {
        if (v.getParent() == null || v.getParent().getParent() == null) return;
        final Object grand = v.getParent().getParent();
        if (!(grand instanceof android.widget.HorizontalScrollView)) return;
        final android.widget.HorizontalScrollView hsv = (android.widget.HorizontalScrollView) grand;

        hsv.postDelayed(() -> {
            if (v.getParent() == null) return;
            int margin = dp(16);                 // 放大 1.06 倍后的溢出余量
            int vw = v.getWidth();
            int left = v.getLeft();
            int right = left + vw;
            int scrollX = hsv.getScrollX();
            int padL = hsv.getPaddingLeft();
            int padR = hsv.getPaddingRight();
            int visibleW = hsv.getWidth() - padL - padR;
            int visibleL = scrollX;
            int visibleR = scrollX + visibleW;

            int target = scrollX;
            if (left - margin < visibleL) {
                target = left - margin;
            } else if (right + margin > visibleR) {
                target = right + margin - visibleW;
            }
            if (target != scrollX) {
                int maxScroll = Math.max(0, hsv.getChildAt(0).getWidth() - visibleW);
                target = Math.max(0, Math.min(target, maxScroll));
                hsv.smoothScrollTo(target, 0);
            }
        }, 200);
    }

    private static class HeroHolder {
        FrameLayout shell; FrameLayout card; ImageView bg; ImageView image;
        TextView tag, title, meta, desc;
    }
}
