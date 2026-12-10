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
    public static void setup(Activity a) {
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
