package com.sourcehub.tv;

import android.app.Activity;
import android.app.Dialog;
import android.content.pm.ActivityInfo;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/** 统一屏幕策略：横屏、全屏与弹窗安全区，兼容 Android 8-17 */
public final class Ui {
    // ================= 设备形态画像（32 位老电视适配的核心）=================
    /**
     * dp→px 的额外补偿系数。
     * 两台 1080p 电视的 density 可以差很多：小米 MiTV-ASTR0 是 320dpi（横向 960dp），
     * TCL x32a0 是 240dpi（横向 1280dp）。界面全按固定 dp 摆时，同样 116dp 的海报
     * 在前者是 232px、在后者只有 174px——TCL 上整屏内容会小一圈、字也更小。
     * 这里把「横向 dp 空间 / 960dp 设计基准」作为补偿系数，让两台的物理观感一致。
     */
    private static float sDpScale = 1f;
    private static final float DESIGN_DP_W = 960f;

    /** 当前 dp 补偿系数（1.0 = 无需补偿） */
    public static float dpScale() { return sDpScale; }

    /** 是否 32 位进程：Amlogic T962/T972 这类电视 abilist64 为空、只有 zygote32 */
    public static boolean is32Bit() {
        try { return !android.os.Process.is64Bit(); } catch (Throwable t) { return false; }
    }

    /** 进程堆上限（MB）：32 位进程明显小于 64 位，是收窄缓存的直接依据 */
    public static int heapLimitMb() {
        return (int) (Runtime.getRuntime().maxMemory() >> 20);
    }

    /** 内存是否紧张（系统标记 lowRam 或物理内存 ≤2.5GB）——TCL x32a0 只有 2.05GB */
    public static boolean isMemTight(android.content.Context ctx) {
        if (sMemTight != null) return sMemTight;
        boolean tight = false;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    ctx.getApplicationContext().getSystemService(android.content.Context.ACTIVITY_SERVICE);
            if (am != null) {
                tight = am.isLowRamDevice();
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                if (mi.totalMem > 0 && mi.totalMem <= 2_600L * 1024 * 1024) tight = true;
            }
        } catch (Throwable ignore) { }
        if (is32Bit()) tight = true;          // 32 位进程地址空间受限，一律按紧张处理
        sMemTight = tight;
        return tight;
    }

    /** 存储是否紧张（可用 <500MB）——TCL 内置 11GB 只剩 2.0GB 可用 */
    public static boolean isStorageTight(android.content.Context ctx) {
        try {
            java.io.File dir = ctx.getFilesDir();
            long free = dir != null ? dir.getUsableSpace() : Long.MAX_VALUE;
            return free < 500L * 1024 * 1024;
        } catch (Throwable t) { return false; }
    }

    private static volatile Boolean sMemTight;

    /** 统一 dp→px：所有界面都应走这里，保证不同 density 的电视观感一致 */
    public static int dp(android.content.Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density * sDpScale);
    }

    public static float dpF(android.content.Context ctx, double v) {
        return (float) (v * ctx.getResources().getDisplayMetrics().density * sDpScale);
    }

    public static void setup(Activity a) {
        android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
        int wpx = Math.max(dm.widthPixels, dm.heightPixels);   // 电视以横屏为基准
        float dpW = wpx / Math.max(0.5f, dm.density);
        // 只在 dp 空间比设计基准更宽时放大（低端低 dpi 电视），上限 1.35 防固定宽度布局溢出
        sDpScale = Math.max(1f, Math.min(1.35f, dpW / DESIGN_DP_W));
        a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        Window w = a.getWindow();
        WindowCompat.setDecorFitsSystemWindows(w, false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            w.setStatusBarColor(0xFF000000);
            w.setNavigationBarColor(0xFF000000);
        }
        hideBars(w);
        unclipFocusTree(a);
    }

    /** 打印设备画像：32 位、density、堆上限、内存与存储余量，排障时一眼可辨 */
    public static void logProfile(Activity a) {
        try {
            android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
            android.app.ActivityManager am = (android.app.ActivityManager)
                    a.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            long total = 0;
            boolean lowRam = false;
            if (am != null) {
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                total = mi.totalMem >> 20;
                lowRam = am.isLowRamDevice();
            }
            Api.debug("device profile arch32=" + is32Bit() + " dpi=" + dm.densityDpi
                    + " dpW=" + Math.round(dm.widthPixels / dm.density) + "x"
                    + Math.round(dm.heightPixels / dm.density)
                    + " dpScale=" + String.format(java.util.Locale.ROOT, "%.2f", sDpScale)
                    + " heapMb=" + heapLimitMb() + " ramMb=" + total + " lowRam=" + lowRam
                    + " freeStoreMb=" + (a.getFilesDir().getUsableSpace() >> 20));
            // 原生库自检：32 位包最容易踩「装得上但 so 加载失败」这类隐病。
            // FFmpeg 轻（几百 KB）且音频链路本来就要用，随时探；
            // ncnn_ai 连带 libncnn 几 MB，只在 debug 包里探，不改发行版懒加载行为。
            boolean ffmpeg = false, ncnn = false;
            try { ffmpeg = androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable(); }
            catch (Throwable ignore) { }
            boolean dbg = (a.getApplicationInfo().flags
                    & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
            if (dbg) {
                try { System.loadLibrary("ncnn_ai"); ncnn = true; } catch (Throwable ignore) { }
            }
            Api.debug("native probe ffmpeg=" + ffmpeg + " ncnn_ai=" + ncnn + " dbg=" + dbg);
        } catch (Throwable ignore) { }
    }

    /**
     * 全局修复「焦点放大被左右裁切」：TV 卡片/选项行聚焦时会 scale 放大（1.02~1.07），
     * 若焦点 View 到根之间任意一层 ViewGroup 仍 clipChildren=true，放大的左右边缘就会被切掉，
     * 表现为「左右两边遮挡选中的内容」。此处在首帧布局完成后递归关闭整棵视图树的裁切，
     * 一次覆盖全部页面（Detail/History/Search/Quality 等），无需逐页处理。
     * 只在首帧执行一次：动态重建的子树（如首页 Shelf）由各页面自行保证 clip=false。
     */
    private static void unclipFocusTree(final Activity a) {
        final View decor = a.getWindow().getDecorView();
        decor.getViewTreeObserver().addOnGlobalLayoutListener(
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override public void onGlobalLayout() {
                        unclip(decor);
                        decor.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                    }
                });
    }

    private static void unclip(View v) {
        if (!(v instanceof ViewGroup)) return;
        ViewGroup g = (ViewGroup) v;
        g.setClipChildren(false);
        g.setClipToPadding(false);
        for (int i = 0; i < g.getChildCount(); i++) {
            unclip(g.getChildAt(i));
        }
    }

    /** 隐藏状态栏与导航栏；Android 16 走 WindowInsetsController，旧版本保留 SystemUI flag */
    private static void hideBars(Window w) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            int flags = View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            w.getDecorView().setSystemUiVisibility(flags);
        }
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(w, w.getDecorView());
        if (c != null) {
            c.hide(WindowInsetsCompat.Type.systemBars());
            c.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    /**
     * 弹窗适配 Android 16：Dialog 不延伸进系统栏，内容避开刘海与输入法。
     *
     * @param d 目标弹窗
     */
    public static void fitDialog(Dialog d) {
        if (d == null) return;
        Window w = d.getWindow();
        if (w == null) return;
        WindowCompat.setDecorFitsSystemWindows(w, true);
        View decor = w.getDecorView();
        ViewCompat.setOnApplyWindowInsetsListener(decor, (v, wi) -> {
            androidx.core.graphics.Insets bars = wi.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    /**
     * 水平安全留白（px）：兼顾挖孔屏/圆角屏安全区与 TV overscan，避免贴近左右边缘的内容被切割。
     */
    public static int safeMarginH(Activity a, int baseDp) {
        float d = a.getResources().getDisplayMetrics().density;
        int base = Math.round(baseDp * d);
        int inset = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.view.WindowInsets wi = a.getWindowManager().getCurrentWindowMetrics().getWindowInsets();
            if (wi != null && wi.getDisplayCutout() != null) {
                inset = Math.max(wi.getDisplayCutout().getSafeInsetLeft(),
                        wi.getDisplayCutout().getSafeInsetRight());
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            android.view.WindowInsets wi = a.getWindow().getDecorView().getRootWindowInsets();
            if (wi != null && wi.getDisplayCutout() != null) {
                inset = Math.max(wi.getDisplayCutout().getSafeInsetLeft(),
                        wi.getDisplayCutout().getSafeInsetRight());
            }
        }
        return Math.max(base, inset + Math.round(16 * d));
    }
}
