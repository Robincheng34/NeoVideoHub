package com.sourcehub.tv;

import android.content.Context;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;

/**
 * 整页滚动 + 遥控器导航容器。
 *
 * 系统 ScrollView 处理 DPAD_DOWN 的逻辑是「把视口下边缘之后的第一个可聚焦控件推进来」，
 * 而本项目的片库栏高度接近视口高度，于是会出现：一次按键跨过去两栏（4K片库被跳过），
 * 下一次焦点搜索又把人送回原栏，最后停在一屏只有一行、下面全是空白的位置。
 *
 * 这里把纵向导航改成以「栏」为单位：
 *  - 上下键在片库之间整栏对齐，栏标题正好落在钉住的顶栏下方，不被压住；
 *  - 换栏时按横向位置就近选卡片，符合遥控器直觉；
 *  - 翻页键按视口滚动，首/末栏继续交给系统（回到顶栏 / 不再空转）。
 */
public class TvScrollView extends ScrollView {

    public TvScrollView(Context ctx) {
        super(ctx);
    }

    /** 顶栏钉在页面上方，占位高度（topMargin 24 + 条高 58） */
    private int barReserve() { return Ui.dp(getContext(), 84); }

    /** 栏标题 + 标题到海报的间距 */
    private int headReserve() { return Ui.dp(getContext(), 30); }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return navShelf(1);
            case KeyEvent.KEYCODE_DPAD_UP:
                return navShelf(-1);
            case KeyEvent.KEYCODE_PAGE_DOWN:
                return page(1);
            case KeyEvent.KEYCODE_PAGE_UP:
                return page(-1);
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    // ================= 片库导航 =================

    /** 供 Activity 拦截遥控器按键：以「栏」为单位上下导航，成功消费返回 true */
    public boolean navShelf(int dir) {
        return moveShelf(dir);
    }

    /** 翻页键：按视口滚动 */
    public boolean pageScrollBy(int dir) {
        return page(dir);
    }

    /** 按页面顺序收集所有片库行（横向滚动容器） */
    private List<HorizontalScrollView> shelfRows() {
        List<HorizontalScrollView> out = new ArrayList<>();
        View root = getChildCount() > 0 ? getChildAt(0) : null;
        if (root != null) collect(root, out);
        return out;
    }

    private void collect(View v, List<HorizontalScrollView> out) {
        if (v.getVisibility() == View.GONE) return;
        if (v instanceof HorizontalScrollView) { out.add((HorizontalScrollView) v); return; }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out);
        }
    }

    private static boolean contains(ViewGroup parent, View child) {
        for (View v = child; v != null; ) {
            if (v == parent) return true;
            if (!(v.getParent() instanceof View)) break;
            v = (View) v.getParent();
        }
        return false;
    }

    private boolean moveShelf(int dir) {
        View focused = findFocus();
        if (focused == null || focused == this) return false;

        List<HorizontalScrollView> rows = shelfRows();
        if (rows.size() < 2) return false;

        int idx = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (contains(rows.get(i), focused)) { idx = i; break; }
        }
        if (idx < 0) return false;   // 焦点在顶栏/焦点图：交给系统

        int next = idx + dir;
        HorizontalScrollView row = null;
        View card = null;
        // 数据栏是异步灌入的，可能还是「加载中…」空行：跳过它们，别把遥控器按成死键
        while (next >= 0 && next < rows.size()) {
            HorizontalScrollView cand = rows.get(next);
            View c = pickCard(cand, focused);
            if (c != null) { row = cand; card = c; break; }
            next += dir;
        }
        if (row == null) return false;      // 上下都没有货：交回系统（回顶栏 / 停住）
        if (!card.requestFocus()) return false;
        alignRow(row);                      // 盖过 onChildFocus 的自动滚动
        return true;
    }

    /** 目标行里挑一张横向离当前焦点最近的卡片 */
    private View pickCard(HorizontalScrollView row, View from) {
        if (row.getChildCount() == 0) return null;
        ViewGroup list = (ViewGroup) row.getChildAt(0);
        if (list.getChildCount() == 0) return null;

        int[] fc = center(from);
        int best = Integer.MAX_VALUE, bi = -1;
        for (int i = 0; i < list.getChildCount(); i++) {
            View c = list.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE || !c.isFocusable()) continue;
            int[] cc = center(c);
            int d = Math.abs(cc[0] - fc[0]);
            if (d < best) { best = d; bi = i; }
        }
        if (bi < 0) return null;
        View v = list.getChildAt(bi);
        return (v != null && v.getVisibility() == View.VISIBLE) ? v : null;
    }

    private int[] center(View v) {
        int[] p = new int[2];
        v.getLocationInWindow(p);
        return new int[]{p[0] + v.getWidth() / 2, p[1] + v.getHeight() / 2};
    }

    /** 整栏对齐：栏标题贴在顶栏下沿，海报行完整落在视口内 */
    private void alignRow(HorizontalScrollView row) {
        final int top = offsetInContent(row);
        final int h = row.getHeight();
        if (h <= 0) return;

        int y = top - headReserve() - barReserve();
        // 行底别顶出视口（小屏时优先保住整行可见）
        int bottomFit = top + h + Ui.dp(getContext(), 14) - getHeight();
        if (y < bottomFit) y = bottomFit;

        int max = maxScroll();
        y = Math.max(0, Math.min(y, max));
        if (Math.abs(y - getScrollY()) > Ui.dp(getContext(), 4)) smoothScrollTo(0, y);
    }

    /** 视图顶端相对页面内容顶部的距离（跨越多层容器） */
    private int offsetInContent(View v) {
        View root = getChildCount() > 0 ? getChildAt(0) : null;
        if (root == null) return -1;
        int y = 0;
        View c = v;
        while (c != null && c != root) {
            y += c.getTop();
            if (!(c.getParent() instanceof View)) return -1;
            c = (View) c.getParent();
        }
        return c == root ? y : -1;
    }

    private int maxScroll() {
        View root = getChildCount() > 0 ? getChildAt(0) : null;
        if (root == null) return 0;
        return Math.max(0, root.getHeight() + getPaddingTop() + getPaddingBottom() - getHeight());
    }

    private boolean page(int dir) {
        int step = (int) (getHeight() * 0.82f);
        int y = Math.max(0, Math.min(getScrollY() + dir * step, maxScroll()));
        if (y == getScrollY()) return false;
        smoothScrollTo(0, y);
        return true;
    }

    /** 供外部把焦点交回页面时复用：滚动到某个视图 */
    public void reveal(View v) {
        if (v == null) return;
        int[] p = new int[2];
        v.getLocationInWindow(p);
        int y = getScrollY() + p[1] - barReserve();
        y = Math.max(0, Math.min(y, maxScroll()));
        smoothScrollTo(0, y);
    }

    /** 视口内可见矩形，便于调试 */
    public boolean visibleInViewport(View v, Rect out) {
        if (v == null) return false;
        int[] p = new int[2];
        v.getLocationInWindow(p);
        out.set(p[0], p[1], p[0] + v.getWidth(), p[1] + v.getHeight());
        return out.bottom > 0 && out.top < getHeight();
    }
}
