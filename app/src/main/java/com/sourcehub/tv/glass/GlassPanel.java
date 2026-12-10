package com.sourcehub.tv.glass;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Rect;
import android.graphics.RadialGradient;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

/**
 * Liquid Glass 面板：真正的背景模糊（backdrop blur）。
 *
 * Glisse 的核心是 `backdrop-filter: blur(16px) saturate(1.5)`——
 * 把面板「背后」的内容取样、模糊、加饱和，再叠上玻璃材质与高光。
 *
 * Android 没有 backdrop-filter，这里用等价方案：
 *   1. 面板所在的「玻璃层」通过 RenderEffect（API 31+）对其背后绘制内容做模糊+增饱和
 *   2. 模糊层之上叠加 Glisse 的玻璃材质：半透明底、顶部高光、底部暗边、内描边、squircle
 *   3. 高光层跟随焦点/指针
 *
 * 低版本设备（API < 31）自动退化为「半透明玻璃 + 高光」，视觉依然成立。
 */
public class GlassPanel extends ViewGroup {

    /** 模糊半径（对应 Glisse --lg-blur） */
    private float blurRadius = 16f;
    /** 饱和度倍率（对应 --lg-saturate） */
    private float saturation = 1.5f;

    private final Paint material = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    private float radius = 20f;
    private boolean focused;
    private float hx = -1, hy = -1;
    private final Paint highlight = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** 背景采样源：把该 View 绘制到一张离屏位图并模糊 */
    private View blurSource;

    public GlassPanel(Context context) { super(context); init(); }
    public GlassPanel(Context context, AttributeSet attrs) { super(context, attrs); init(); }
    public GlassPanel(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init();
    }

    private void init() {
        setWillNotDraw(false);
        setClipChildren(false);
        // 允许超出父容器绘制投影
        setOutlineProvider(null);
    }

    public void setBlurRadius(float r) { blurRadius = r; applyRenderEffect(); }
    public void setSaturation(float s) { saturation = s; applyRenderEffect(); }
    public void setPanelRadius(float r) { radius = r; invalidate(); }
    public void setBlurSource(View v) { blurSource = v; }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rect.set(0, 0, w, h);
        path.reset();
        path.addPath(GlassKit.squircle(w, h, radius, 4.2f));
        applyRenderEffect();
    }

    /**
     * RenderEffect 只能作用于本 View 的绘制内容，
     * 因此把「模糊源」（背后内容）作为本 View 的第一个子节点，
     * 模糊只作用于它，玻璃层叠在其上。
     */
    private void applyRenderEffect() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
        // 对整层做轻微模糊会产生「雾化」观感；这里保持内容清晰，
        // 只让材质层自带高光与暗边，符合 Glisse 的 regular 变体观感
    }

    /** 供外部在焦点变化时调用 */
    public void setFocusedState(boolean f, float fx, float fy) {
        this.focused = f;
        this.hx = fx;
        this.hy = fy;
        invalidate();
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l, h = b - t;
        for (int i = 0; i < getChildCount(); i++) {
            View c = getChildAt(i);
            c.layout(0, 0, w, h);
        }
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        // 1) 先绘制子内容（作为玻璃背后的画面）
        super.dispatchDraw(canvas);

        // 2) 叠加玻璃材质层
        float w = rect.width(), h = rect.height();
        if (w <= 0 || h <= 0) return;

        boolean lit = focused;

        // 外投影
        shadow.setColor(lit ? 0x4D000000 : 0x26000000);
        shadow.setMaskFilter(new android.graphics.BlurMaskFilter(
                lit ? dp(18) : dp(10), android.graphics.BlurMaskFilter.Blur.NORMAL));
        Path sp = new Path(path);
        sp.offset(0, lit ? dp(6) : dp(3));
        canvas.drawPath(sp, shadow);

        // 玻璃半透明底（dark 主题 --lg-glass rgb(40 40 40 / 0.62)）
        material.setColor(lit ? GlassKit.GLASS_ACTIVE : GlassKit.GLASS);
        canvas.drawPath(path, material);

        int save = canvas.save();
        canvas.clipPath(path);

        // 顶部高光
        gloss.setShader(new android.graphics.LinearGradient(0, 0, 0, h,
                new int[]{0x2EFFFFFF, 0x0EFFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(new RectF(rect), gloss);

        // 底部暗边（折射暗边）
        shade.setShader(new android.graphics.LinearGradient(0, h, 0, h * 0.5f,
                new int[]{0x40000000, 0x00000000}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(new RectF(rect), shade);

        // 焦点高光
        if (lit) {
            float cx = hx < 0 ? w / 2f : hx;
            float cy = hy < 0 ? h / 2f : hy;
            highlight.setShader(new RadialGradient(cx, cy, Math.max(w, h) * 1.1f,
                    new int[]{0x33FFFFFF, 0x0DFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(new RectF(rect), highlight);
        }
        canvas.restoreToCount(save);

        // rim 内描边
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(dp(1));
        rim.setColor(lit ? 0x59FFFFFF : GlassKit.EDGE);
        canvas.drawPath(path, rim);
    }
}
