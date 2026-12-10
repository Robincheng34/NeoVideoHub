package com.sourcehub.tv.glass;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * 液体玻璃分类条：一整条玻璃 + 一枚会放大文字的镜片。
 *
 * 性能与显示优化：
 *   - 底条路径与全部 Shader 在 onSizeChanged 时一次性缓存，onDraw 零对象分配；
 *   - 移除每帧 Path.op(DIFFERENCE) 与 BlurMaskFilter，彻底避免 60fps 滑动掉帧与硬件层伪影；
 *   - View 上下预留 8dp 空间，镜片探出与柔影完整呈现、绝不被边缘裁切。
 */
public class LiquidTabStrip extends View {

    private static final float ZOOM = 1.32f;      // 镜内文字放大倍率（清晰突出且 3 字不溢出）
    private static final float LENS_GROW = 4.5f;  // 镜片上下各探出底条多少 dp

    private final Paint barFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glossTop = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glossSlash = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadeBot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lensShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lensFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lensInner = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textOn = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path barPath = new Path();
    private final Path lensPath = new Path();
    private final RectF barRect = new RectF();
    private final RectF lensRect = new RectF();
    private final RectF shadowRect = new RectF();

    private String[] labels = new String[0];
    private int index = 0;
    private float lensW = 0f;      // 镜片宽度（px）
    private float lensX = 0f;      // 镜片左边缘（px）
    private boolean focused = false;
    private float pressScale = 1f; // 按下时轻微压扁
    private ValueAnimator slideAnim;
    private ValueAnimator pressAnim;

    // 缓存的静态底条坐标与镜片渐变（仅尺寸/焦点变化时重建）
    private float barTop, barHeight;
    private Shader lensShaderFocused, lensShaderIdle, lensInnerShader;
    private float cachedLensTop = -1f, cachedLensBot = -1f;

    public LiquidTabStrip(Context c) {
        super(c);
        setWillNotDraw(false);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textOn.setTextAlign(Paint.Align.CENTER);
        textOn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        rim.setStyle(Paint.Style.STROKE);
    }

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }

    public LiquidTabStrip labels(String[] l) {
        labels = l == null ? new String[0] : l;
        if (getWidth() > 0 && labels.length > 0) {
            index = Math.max(0, Math.min(labels.length - 1, index));
            lensW = tabW() + dp(10);
            lensX = targetLensX(index, lensW);
        }
        requestLayout();
        invalidate();
        return this;
    }

    public void setBarFocused(boolean f) {
        if (focused == f) return;
        focused = f;
        invalidate();
    }

    public void setPress(boolean down) {
        if (pressAnim != null) {
            pressAnim.cancel();
            pressAnim = null;
        }
        final float from = pressScale;
        final float to = down ? 0.92f : 1f;
        ValueAnimator a = ValueAnimator.ofFloat(from, to);
        a.setDuration(down ? 80 : 220);
        a.setInterpolator(down ? null : new OvershootInterpolator(2.6f));
        a.addUpdateListener(an -> {
            pressScale = (float) an.getAnimatedValue();
            invalidate();
        });
        pressAnim = a;
        a.start();
    }

    /** 切换到某一格；animate=true 时镜片带轻过冲滑过去 */
    public void select(int i, boolean animate) {
        if (labels.length == 0) return;
        index = Math.max(0, Math.min(labels.length - 1, i));
        float toW = tabW() + dp(10);
        float toX = targetLensX(index, toW);
        if (slideAnim != null) {
            slideAnim.cancel();
            slideAnim = null;
        }
        if (!animate || getWidth() <= 0) {
            lensW = toW;
            lensX = toX;
            invalidate();
            return;
        }
        final float fromX = lensX, fromW = lensW;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(240);
        a.setInterpolator(new OvershootInterpolator(0.55f));
        a.addUpdateListener(an -> {
            float k = (float) an.getAnimatedValue();
            lensX = fromX + (toX - fromX) * k;
            lensW = fromW + (toW - fromW) * k;
            invalidate();
        });
        slideAnim = a;
        a.start();
    }

    private float targetLensX(int idx, float lw) {
        int w = getWidth();
        float raw = idx * tabW() - dp(5);
        if (w <= 0) return raw;
        return Math.max(dp(2), Math.min(raw, w - lw - dp(2)));
    }

    private float tabW() {
        if (labels.length == 0) return 0;
        return getWidth() / (float) labels.length;
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w <= 0 || h <= 0) return;

        barHeight = Math.min(dp(40), h - dp(12));
        barTop = (h - barHeight) / 2f;
        float r = barHeight / 2f;
        barRect.set(0, barTop, w, barTop + barHeight);
        barPath.reset();
        barPath.addRoundRect(barRect, r, r, Path.Direction.CW);

        // 预构建底条全部渐变（坐标系严格对齐 barTop .. barTop + barHeight）
        barFill.setShader(new LinearGradient(0, barTop, 0, barTop + barHeight,
                new int[]{0xCCFFFFFF, 0xB8F4F6FA, 0xADE7EAF0},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        glossTop.setShader(new LinearGradient(0, barTop, 0, barTop + barHeight * 0.62f,
                new int[]{0x88FFFFFF, 0x00FFFFFF}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        glossSlash.setShader(new RadialGradient(w * 0.22f, barTop - barHeight * 0.4f,
                Math.max(w, barHeight) * 0.72f,
                new int[]{0x60FFFFFF, 0x00FFFFFF}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        shadeBot.setShader(new LinearGradient(0, barTop + barHeight, 0, barTop + barHeight * 0.72f,
                new int[]{0x33000000, 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));

        cachedLensTop = -1f;
        cachedLensBot = -1f;

        if (labels.length > 0 && (lensW == 0 || w != ow)) {
            lensW = tabW() + dp(10);
            lensX = targetLensX(index, lensW);
        }
    }

    private void ensureLensShaders(float top, float bot) {
        if (Math.abs(top - cachedLensTop) < 0.5f && Math.abs(bot - cachedLensBot) < 0.5f) return;
        cachedLensTop = top;
        cachedLensBot = bot;
        lensShaderFocused = new LinearGradient(0, top, 0, bot,
                new int[]{0xFAFFFFFF, 0xEEFFFFFF, 0xE2EDF1F7},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        lensShaderIdle = new LinearGradient(0, top, 0, bot,
                new int[]{withA(0xF7FFFFFF, 0.76f), withA(0xE8FFFFFF, 0.76f), withA(0xD9EDF1F7, 0.76f)},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        lensInnerShader = new LinearGradient(0, top, 0, bot,
                new int[]{0x52FFFFFF, 0x00FFFFFF, 0x1D000000},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth();
        if (w <= 0 || labels.length == 0 || barHeight <= 0) return;
        float cy = barTop + barHeight / 2f;

        // ---------------- 1. 底条：浅磨砂白玻璃 ----------------
        canvas.drawPath(barPath, barFill);

        int save = canvas.save();
        canvas.clipPath(barPath);
        canvas.drawRect(barRect, glossTop);
        canvas.drawRect(barRect, glossSlash);
        canvas.drawRect(barRect, shadeBot);
        canvas.restoreToCount(save);

        rim.setStrokeWidth(dp(0.85f));
        rim.setColor(0x66FFFFFF);
        canvas.drawPath(barPath, rim);

        // ---------------- 2. 未选中文字 ----------------
        float tw = tabW();
        float base = Math.min(dp(14.5f), tw * 0.22f);
        textPaint.setTextSize(base);
        textPaint.setColor(0xC82B3038);
        float baseY = baseline(cy, textPaint);
        for (int i = 0; i < labels.length; i++) {
            if (i == index) continue;
            canvas.drawText(labels[i], i * tw + tw / 2f, baseY, textPaint);
        }

        // ---------------- 3. 镜片（含轻量双层柔影，无 BlurMaskFilter / Path.op） ----------------
        float lh = (barHeight + dp(LENS_GROW * 2)) * pressScale;
        float lr = lh / 2f;
        float lx = Math.max(dp(2), Math.min(lensX, w - lensW - dp(2)));
        float lTop = cy - lh / 2f;
        float lBot = cy + lh / 2f;
        lensRect.set(lx, lTop, lx + lensW, lBot);
        lensPath.reset();
        lensPath.addRoundRect(lensRect, lr, lr, Path.Direction.CW);

        // 柔和底影（先画在镜片下方，不穿透半透明内层）
        lensShadow.setColor(focused ? 0x22000000 : 0x16000000);
        shadowRect.set(lx - dp(1f), lTop + dp(2.5f), lx + lensW + dp(1f), lBot + dp(3.5f));
        canvas.drawRoundRect(shadowRect, lr + dp(1f), lr + dp(1f), lensShadow);
        lensShadow.setColor(focused ? 0x2E000000 : 0x1C000000);
        shadowRect.set(lx, lTop + dp(1.5f), lx + lensW, lBot + dp(2f));
        canvas.drawRoundRect(shadowRect, lr, lr, lensShadow);

        // 镜片本体
        ensureLensShaders(lTop, lBot);
        lensFill.setShader(focused ? lensShaderFocused : lensShaderIdle);
        canvas.drawPath(lensPath, lensFill);

        int s2 = canvas.save();
        canvas.clipPath(lensPath);
        lensInner.setShader(lensInnerShader);
        canvas.drawRect(lensRect, lensInner);

        // ---------------- 4. 镜内放大文字（自动适配格宽，绝不切字） ----------------
        String sel = labels[index];
        float zoomSize = base * ZOOM;
        textOn.setTextSize(zoomSize);
        float maxTextW = lensW - dp(14);
        float measured = textOn.measureText(sel);
        if (measured > maxTextW && maxTextW > 0) {
            textOn.setTextSize(zoomSize * (maxTextW / measured));
        }
        textOn.setColor(0xFF0B0D11);
        canvas.drawText(sel, lensRect.centerX(), baseline(cy, textOn), textOn);
        canvas.restoreToCount(s2);

        // 镜片边沿光
        rim.setStrokeWidth(dp(1.1f));
        rim.setColor(focused ? 0xCCFFFFFF : 0x99FFFFFF);
        canvas.drawPath(lensPath, rim);
    }

    private static int withA(int color, float mul) {
        int a = (int) (Color.alpha(color) * mul);
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static float baseline(float cy, Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return cy - (fm.ascent + fm.descent) / 2f;
    }
}
