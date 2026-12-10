package com.sourcehub.tv.glass;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.animation.DecelerateInterpolator;

/**
 * Liquid Glass 交互控件（原生移植）。
 *
 * 参照 https://github.com/0kzh/glisse 的 Liquid Glass 材质模型，
 * 并落实研究材料中的三条实践原则：
 *
 *  1. 分层阴影：环境光（ambient，大而柔）+ 主光（key，中等）+ 接触阴影（contact，紧实贴地）
 *     —— 单层阴影会显得「贴纸」，三层才像真实玻璃悬浮在内容之上。
 *  2. 动态高光：highlight 跟随焦点/指针位置（对应 CSS 里的 --lg-x / --lg-y），
 *     材质随高光位置实时变化，而不是固定的静态渐变。
 *  3. 轻微色差（chromatic aberration）：聚焦时在边缘做极小的红/青位移，
 *     模拟玻璃折射真实场景时的色散，幅度控制在 1px 内以免廉价。
 *
 * 交互态在 TV 端等价于 Web 的 pressed / interactive 态：焦点块永远跟着遥控器走。
 */
public class GlassControl extends android.widget.FrameLayout {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowAmbient = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowKey = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowContact = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint highlight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chromaticR = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chromaticC = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF bounds = new RectF();

    /** 高光中心（跟随焦点/指针） */
    private float hx = -1, hy = -1;
    /** 高光强度 0..1 */
    private float hl = 0f;

    private float radius;
    private boolean focused;
    private boolean pressed;
    private int baseColor = GlassKit.FIELD;
    private int activeColor = GlassKit.FIELD_ACTIVE;
    private int textColor = 0xFFFFFFFF;
    private float textSize = 11.5f;
    private boolean squircle = true;
    private float cornerN = 4.2f;
    /** 文字左右内边距(px) */
    private float padH = 0f;
    /** 幽灵模式：未选中不画底框只留文字，焦点态才亮起胶囊（tvOS 文字导航） */
    private boolean ghost = false;
    /** 激活态文字色（白底胶囊上用深色） */
    private int litTextColor = 0xFF101014;
    /** 图标模式：-1 无，0 放大镜，1 历史时钟，2 返回箭头 */
    private int icon = -1;
    /** 扁平焦点：玻璃底由外部（整条玻璃 + 镜片）提供，自己只画文字，焦点态不再套一层玻璃 */
    private boolean flatFocus = false;
    /** 无投影：贴在顶栏这类已经很亮的位置，投影只会显得脏 */
    private boolean noShadow = false;

    private ValueAnimator hlAnim;

    public GlassControl(Context context) { super(context); init(); }
    public GlassControl(Context context, AttributeSet attrs) { super(context, attrs); init(); }
    public GlassControl(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init();
    }

    protected void init() {
        setWillNotDraw(false);
        setClipChildren(false);
        setClipToPadding(false);
        setClipToOutline(false);
        // 圆角轮廓：translationZ 抬升时阴影与玻璃形状一致，避免矩形阴影/边缘异常
        setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(android.view.View view, android.graphics.Outline out) {
                out.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        setClickable(true);
        setFocusable(true);
        // 焦点态全由自己绘制：关掉系统默认焦点高亮、前景与状态动画，
        // 否则真机上会在文字中间露出一条系统灰亮横条
        setDefaultFocusHighlightEnabled(false);
        setForeground(null);
        setStateListAnimator(null);
        // 焦点只落在玻璃控件本身，内部文字不参与焦点搜索
        setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(dp(1));
        shadowAmbient.setColor(0x26000000);
        shadowKey.setColor(0x33000000);
        shadowContact.setColor(0x40000000);
    }

    protected int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    /** 浮点 dp，用于阴影半径与色差等亚像素参数 */
    protected float dpF(double v) { return (float) (v * getResources().getDisplayMetrics().density); }

    /** 按系数缩放颜色 alpha */
    protected static int alpha(int color, float k) {
        int a = (color >>> 24) & 0xFF;
        int r = (color >> 16) & 0xFF, g = (color >> 8) & 0xFF, b = color & 0xFF;
        return (Math.round(a * k) << 24) | (r << 16) | (g << 8) | b;
    }

    public void setRadiusPx(int r) { radius = r; invalidate(); }
    public void setTextSizePx(float s) {
        textSize = s;
        requestLayout();
        invalidate();
    }
    public void setTextColor(int c) {
        textColor = c;
        invalidate();
    }
    public void setBaseColor(int c) { baseColor = c; invalidate(); }
    public void setActiveColor(int c) { activeColor = c; invalidate(); }
    public void setUseSquircle(boolean s) { squircle = s; invalidate(); }
    public void setPadH(float p) { padH = p; requestLayout(); invalidate(); }
    public void setGhostMode(boolean g) { ghost = g; invalidate(); }
    public void setLitTextColor(int c) { litTextColor = c; invalidate(); }
    public void setFlatFocus(boolean f) { flatFocus = f; invalidate(); }
    public void setNoShadow(boolean s) {
        noShadow = s;
        if (s) {
            setTranslationZ(0f);
            setElevation(0f);
        }
        invalidate();
    }
    public void setIcon(int i) { icon = i; requestLayout(); invalidate(); }

    protected String label = "";
    public void setLabel(String s) {
        label = s == null ? "" : s;
        requestLayout();
        invalidate();
    }

    // ---------------- 测量 ----------------
    private android.graphics.Typeface font(boolean bold) {
        return android.graphics.Typeface.create("sans-serif-medium",
                bold ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
    }

    private float measureText() {
        if (label.isEmpty()) return padH * 2f;
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setTextSize(textSize);
        tp.setTypeface(font(true));
        float w = tp.measureText(label);
        tp.setTypeface(font(false));
        return Math.max(w, tp.measureText(label)) + padH * 2f;
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int wMode = MeasureSpec.getMode(widthMeasureSpec);
        int hMode = MeasureSpec.getMode(heightMeasureSpec);
        int wSize = MeasureSpec.getSize(widthMeasureSpec);
        int hSize = MeasureSpec.getSize(heightMeasureSpec);

        boolean iconOnly = icon >= 0 && label.isEmpty();
        int desiredW = iconOnly ? (int) Math.ceil(textSize * 1.6f) + dp(8)
                : (int) Math.ceil(measureText()) + dp(4);
        int desiredH = (int) Math.ceil(textSize * 1.6f) + dp(4);

        int w = wMode == MeasureSpec.EXACTLY ? wSize : desiredW;
        int h = hMode == MeasureSpec.EXACTLY ? hSize : desiredH;
        int finalW = Math.max(w, dp(24));
        int finalH = Math.max(h, dp(20));
        setMeasuredDimension(finalW, finalH);

    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        bounds.set(0, 0, w, h);
        rebuildPath();
    }

    protected void rebuildPath() {
        path.reset();
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (squircle) {
            path.addPath(GlassKit.squircle(w, h, radius, cornerN));
        } else {
            path.addRoundRect(new RectF(0, 0, w, h), radius, radius, Path.Direction.CW);
        }
    }

    // ---------------- 交互 ----------------
    @Override protected void onFocusChanged(boolean gainFocus, int direction, Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        focused = gainFocus;
        // noShadow 模式不抬升 Z 轴，避免系统硬件渲染在胶囊四周投出阴影
        setTranslationZ(!noShadow && gainFocus ? dp(20) : 0);
        if (gainFocus) {
            hx = getWidth() / 2f;
            hy = getHeight() / 2f;
            animateHighlight(1f);
        } else {
            animateHighlight(0f);
        }
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                hx = event.getX();
                hy = event.getY();
                animateHighlight(1f);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                animateHighlight(focused ? 1f : 0f);
                invalidate();
                if (event.getActionMasked() == MotionEvent.ACTION_UP && isShown()) performClick();
                return true;
        }
        return super.onTouchEvent(event);
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    private void animateHighlight(float target) {
        if (hlAnim != null) hlAnim.cancel();
        hlAnim = ValueAnimator.ofFloat(hl, target);
        hlAnim.setDuration(220);
        hlAnim.setInterpolator(new DecelerateInterpolator());
        hlAnim.addUpdateListener(a -> {
            hl = (float) a.getAnimatedValue();
            invalidate();
        });
        hlAnim.start();
    }

    // ---------------- 绘制 ----------------
    @Override protected void dispatchDraw(Canvas canvas) {
        drawGlass(canvas);
        super.dispatchDraw(canvas);
    }

    @Override protected void onDraw(Canvas canvas) {
        drawGlass(canvas);
    }

    private void drawGlass(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        rebuildPath();

        boolean lit = focused || pressed;

        // 幽灵模式未激活态：无底框，文字/图标浅色直接绘制
        // flatFocus：底由外部整条玻璃提供，焦点态也只画文字（否则会和镜片叠成两层玻璃）
        if (ghost && (!lit || flatFocus)) {
            int c = lit ? litTextColor : textColor;
            if (!label.isEmpty()) drawLabel(canvas, w, h, c, lit);
            if (icon >= 0) drawIcon(canvas, w / 2f, h / 2f, dp(10), c);
            return;
        }

        // ============ 1) 分层阴影：环境 + 主光 + 接触 ============
        if (!noShadow) {
        // 环境光：大范围柔光，营造悬浮感
        shadowAmbient.setMaskFilter(new android.graphics.BlurMaskFilter(dp(16), android.graphics.BlurMaskFilter.Blur.NORMAL));
        shadowAmbient.setColor(lit ? 0x33000000 : 0x1F000000);
        Path pa = new Path(path);
        pa.offset(0, dp(4));
        canvas.drawPath(pa, shadowAmbient);

        // 主光：中等投影，方向与主光一致（向下）
        shadowKey.setMaskFilter(new android.graphics.BlurMaskFilter(dp(7), android.graphics.BlurMaskFilter.Blur.NORMAL));
        shadowKey.setColor(lit ? 0x4D000000 : 0x33000000);
        Path pk = new Path(path);
        pk.offset(0, dpF(2.5));
        canvas.drawPath(pk, shadowKey);

        // 接触阴影：紧贴底边最暗，制造离屏间隙
        shadowContact.setMaskFilter(new android.graphics.BlurMaskFilter(dpF(2.5), android.graphics.BlurMaskFilter.Blur.NORMAL));
        shadowContact.setColor(lit ? 0x59000000 : 0x40000000);
        Path pc = new Path(path);
        pc.offset(0, dp(1));
        canvas.drawPath(pc, shadowContact);
        }

        // ============ 2) 玻璃底色 ============
        fill.setColor(lit ? activeColor : baseColor);
        canvas.drawPath(path, fill);

        int save = canvas.save();
        canvas.clipPath(path);

        // 顶部高光：模拟 saturate/brightness 的提亮
        gloss.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{lit ? 0x40FFFFFF : 0x26FFFFFF, 0x12FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(bounds, gloss);

        // 底部暗边：模拟折射暗边（field-shade）
        shade.setShader(new LinearGradient(0, h, 0, h * 0.55f,
                new int[]{lit ? 0x4D000000 : 0x33000000, 0x00000000},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(bounds, shade);

        // ============ 3) 动态高光：跟随焦点/指针位置 ============
        if (hl > 0.01f) {
            float cx = hx < 0 ? w / 2f : hx;
            float cy = hy < 0 ? h / 2f : hy;
            highlight.setShader(new RadialGradient(cx, cy, Math.max(w, h) * 1.15f,
                    new int[]{alpha(0x50FFFFFF, hl), alpha(0x16FFFFFF, hl), 0x00FFFFFF},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(bounds, highlight);
        }
        canvas.restoreToCount(save);

        // ============ 4) 轻微色差：聚焦时边缘 1px 内的红/青色散（noShadow 洁净胶囊不画） ============
        boolean chromaticOk = !noShadow && !(focused && (litTextColor == 0xFF101014 || litTextColor == 0xFF0B0D11));
        if (lit && chromaticOk) {
            float a = hl * dpF(0.9);
            chromaticR.setStyle(Paint.Style.STROKE);
            chromaticR.setStrokeWidth(dp(1));
            chromaticR.setColor(alpha(0xFFFF5A5A, a));
            Path pr = new Path(path);
            pr.offset(-dpF(0.6), 0);
            canvas.drawPath(pr, chromaticR);

            chromaticC.setStyle(Paint.Style.STROKE);
            chromaticC.setStrokeWidth(dp(1));
            chromaticC.setColor(alpha(0xFF5AE8FF, a));
            Path pc2 = new Path(path);
            pc2.offset(dpF(0.6), 0);
            canvas.drawPath(pc2, chromaticC);
        }

        // 内描边 rim
        rim.setColor(lit ? 0x80FFFFFF : 0x33FFFFFF);
        canvas.drawPath(path, rim);

        // 文字与图标与玻璃同一层绘制——一个整体，不存在跨层裁剪
        if (!label.isEmpty()) {
            drawLabel(canvas, w, h, lit ? litTextColor : textColor, lit);
        }
        if (icon >= 0) {
            drawIcon(canvas, w / 2f, h / 2f, dp(10), lit ? litTextColor : textColor);
        }
    }

    /** 自绘文字：与玻璃同一 canvas 层，颜色随焦点状态 */
    private void drawLabel(Canvas canvas, float w, float h, int color, boolean bold) {
        if (label.isEmpty()) return;
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(color);
        tp.setTextSize(textSize);
        tp.setTextAlign(Paint.Align.CENTER);
        tp.setTypeface(font(bold));
        Paint.FontMetrics fm = tp.getFontMetrics();
        float baseline = h / 2f - (fm.ascent + fm.descent) / 2f;
        float maxW = w - dp(10);
        String text = label;
        if (tp.measureText(text) > maxW) {
            while (text.length() > 1 && tp.measureText(text + "…") > maxW) {
                text = text.substring(0, text.length() - 1);
            }
            text += "…";
        }
        canvas.drawText(text, w / 2f, baseline, tp);
    }

    /** 0 放大镜 1 历史时钟 2 返回 3 播放 4 少儿 5 投屏 6 画质增强 */
    private void drawIcon(Canvas canvas, float cx, float cy, float r, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r * 0.18f);
        p.setColor(color);
        p.setStrokeCap(Paint.Cap.ROUND);
        if (icon == 0) {
            // 放大镜：圆 + 45° 手柄
            canvas.drawCircle(cx - r * 0.12f, cy - r * 0.12f, r * 0.72f, p);
            canvas.drawLine(cx + r * 0.4f, cy + r * 0.4f,
                    cx + r * 0.95f, cy + r * 0.95f, p);
        } else if (icon == 3) {
            // 直播：播放三角
            android.graphics.Path tri = new android.graphics.Path();
            tri.moveTo(cx - r * 0.5f, cy - r * 0.7f);
            tri.lineTo(cx + r * 0.75f, cy);
            tri.lineTo(cx - r * 0.5f, cy + r * 0.7f);
            tri.close();
            p.setStyle(Paint.Style.FILL);
            canvas.drawPath(tri, p);
        } else if (icon == 2) {
            // 返回箭头：横线 + 左箭头头部
            canvas.drawLine(cx - r * 0.2f, cy, cx + r * 0.85f, cy, p);
            canvas.drawLine(cx - r * 0.2f, cy, cx + r * 0.25f, cy - r * 0.55f, p);
            canvas.drawLine(cx - r * 0.2f, cy, cx + r * 0.25f, cy + r * 0.55f, p);
        } else if (icon == 4) {
            // 少儿：笑脸
            canvas.drawCircle(cx, cy, r * 0.8f, p);
            canvas.drawCircle(cx - r * 0.28f, cy - r * 0.15f, r * 0.07f, p);
            canvas.drawCircle(cx + r * 0.28f, cy - r * 0.15f, r * 0.07f, p);
            canvas.drawArc(cx - r * 0.45f, cy - r * 0.1f, cx + r * 0.45f, cy + r * 0.62f,
                    10f, 160f, false, p);
        } else if (icon == 5) {
            // 投屏：屏幕 + 信号弧
            canvas.drawRect(cx - r * 0.85f, cy - r * 0.7f, cx + r * 0.2f, cy + r * 0.55f, p);
            canvas.drawLine(cx - r * 0.33f, cy + r * 0.55f, cx - r * 0.33f, cy + r * 0.82f, p);
            canvas.drawLine(cx - r * 0.7f, cy + r * 0.82f, cx + r * 0.05f, cy + r * 0.82f, p);
            canvas.drawArc(cx + r * 0.15f, cy - r * 0.45f, cx + r * 0.95f, cy + r * 0.35f,
                    -50f, 100f, false, p);
        } else if (icon == 6) {
            // 画质增强：三条滑块（均衡器），每条带一个滑钮
            canvas.drawLine(cx - r * 0.8f, cy - r * 0.45f, cx + r * 0.8f, cy - r * 0.45f, p);
            canvas.drawLine(cx - r * 0.8f, cy, cx + r * 0.8f, cy, p);
            canvas.drawLine(cx - r * 0.8f, cy + r * 0.45f, cx + r * 0.8f, cy + r * 0.45f, p);
            p.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx - r * 0.25f, cy - r * 0.45f, r * 0.2f, p);
            canvas.drawCircle(cx + r * 0.35f, cy, r * 0.2f, p);
            canvas.drawCircle(cx - r * 0.05f, cy + r * 0.45f, r * 0.2f, p);
        } else {
            // 历史时钟：只画圆 + 时分针（原左下实心箭头渲染异常，已移除）
            canvas.drawCircle(cx, cy, r * 0.8f, p);
            canvas.drawLine(cx, cy, cx, cy - r * 0.5f, p);
            canvas.drawLine(cx, cy, cx + r * 0.35f, cy + r * 0.1f, p);
        }
    }


}
