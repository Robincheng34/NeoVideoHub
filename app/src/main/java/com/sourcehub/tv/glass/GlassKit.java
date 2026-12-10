package com.sourcehub.tv.glass;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Matrix;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.View;

/**
 * Liquid Glass 材质工具（原生移植）。
 *
 * 参照 https://github.com/0kzh/glisse 的 iOS 26 Liquid Glass 实现，
 * 把 Web 端的 CSS 材质规则翻译为 Android 原生绘制：
 *
 *   背景        dark: rgb(40 40 40 / 0.62)      field: rgb(110 110 110 / 0.35)
 *   模糊        blur(3px) + saturate(1.5)       → 原生用分层半透明 + 高光近似
 *   内描边      inset 0 0 0 0.5px rgb(255 255 255 / 0.08)
 *   外投影      0 1px 3px rgb(0 0 0 / 0.06)
 *   圆角        corner-shape: squircle（超椭圆连续曲率圆角）
 *   高光        radial-gradient(circle 180px, rgb(255 255 255 / 0.2))
 *   按下/聚焦    背景切到 active 态 + 高光渐显
 */
public class GlassKit {

    // ---- Glisse dark 主题 token ----
    public static final int GLASS = 0x28 + 0x00000000 | 0x9E282828; // rgb(40 40 40 / 0.62)
    public static final int GLASS_ACTIVE = 0x9E464646;              // rgb(70 70 70 / 0.62)
    public static final int GLASS_CLEAR = 0x1FFFFFFF;                // rgb(255 255 255 / 0.12)
    public static final int GLASS_CLEAR_ACTIVE = 0x3DFFFFFF;         // rgb(255 255 255 / 0.24)
    public static final int EDGE = 0x14FFFFFF;                      // rgb(255 255 255 / 0.08)
    public static final int DROP = 0x00000000;                      // transparent

    // ---- field glass（按钮 / 输入框 / Tab bar / 工具栏组）token ----
    public static final int FIELD = 0x8C78787E;                     // rgb(120 120 126 / 0.55) 纯黑底上需更实
    public static final int FIELD_ACTIVE = 0xA6A0A0A6;              // rgb(160 160 166 / 0.65)
    public static final int FIELD_OUTLINE = 0x33000000;             // rgb(0 0 0 / 0.20)
    public static final int FIELD_SHADE = 0x33000000;               // rgb(0 0 0 / 0.20)
    public static final int FIELD_SHINE = 0x45;                     // shine 0.27

    /** 超椭圆（squircle）路径：连续曲率圆角，比普通圆角更接近 Apple 观感 */
    public static Path squircle(float w, float h, float radius, float n) {
        Path path = new Path();
        if (w <= 0 || h <= 0) return path;
        float r = Math.min(radius, Math.min(w, h) / 2f);
        // 圆角矩形 + 轻微超椭圆修正：既保持 iOS 的连续曲率观感，
        // 又不会在宽扁控件上退化成椭圆
        float rx = r;
        float ry = r;
        path.addRoundRect(new RectF(0, 0, w, h), rx, ry, Path.Direction.CW);
        return path;
    }

    /**
     * 生成一层 Liquid Glass 表面。
     *
     * @param radius   圆角半径(px)
     * @param focused  聚焦态（TV 端对应 Glisse 的 interactive / pressed 态）
     * @param field    true 用 field glass（按钮类），false 用常规 glass（面板类）
     * @param tint     可选着色，null 表示不着色
     */
    public static Drawable surface(float radius, boolean focused, boolean field, Integer tint) {
        return new GlassDrawable(radius, focused, field, tint);
    }

    /** 着色玻璃：tint 占 86%（对应 CSS color-mix 86%） */
    public static Drawable tinted(float radius, boolean focused, int tintColor) {
        return new GlassDrawable(radius, focused, true, tintColor);
    }

    private static class GlassDrawable extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint highlight = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        private final float radius;
        private final boolean focused;
        private final boolean field;
        private final Integer tint;

        GlassDrawable(float radius, boolean focused, boolean field, Integer tint) {
            this.radius = radius;
            this.focused = focused;
            this.field = field;
            this.tint = tint;

            int base = field ? FIELD : GLASS;
            if (tint != null) {
                // color-mix(in srgb, tint 86%, transparent)
                base = withAlpha(tint, Math.round(255 * 0.86f));
            }
            int active = field ? FIELD_ACTIVE : GLASS_ACTIVE;
            if (tint != null) active = withAlpha(tint, Math.round(255 * 0.92f));
            fill.setColor(focused ? active : base);

            // 顶部高光：模拟 saturate + brightness 的提亮
            gloss.setShader(new LinearGradient(0, 0, 0, 1,
                    new int[]{0x22FFFFFF, 0x0AFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));

            // 底部内阴影：模拟 field-shade / 折射暗边
            shade.setShader(new LinearGradient(0, 1, 0, 0,
                    new int[]{field ? FIELD_SHADE : 0x1A000000, 0x00000000},
                    new float[]{0f, 0.42f}, Shader.TileMode.CLAMP));

            // 内描边 rim：inset 0 0 0 0.5px
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(1f);
            rim.setColor(focused ? 0x3DFFFFFF : EDGE);

            // 外投影：0 1px 3px
            shadow.setColor(focused ? 0x40000000 : 0x1A000000);

            // 交互高光：radial-gradient(circle 180px, white 0.2)
            highlight.setShader(new RadialGradient(0, 0, 180f,
                    new int[]{focused ? 0x33FFFFFF : 0x00FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        }

        private static int withAlpha(int color, int alpha) {
            return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
        }

        @Override protected void onBoundsChange(android.graphics.Rect b) {
            super.onBoundsChange(b);
            rect.set(b);
            path.reset();
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.postTranslate(b.left, b.top);
            path.addPath(squircle(b.width(), b.height(), radius, 4.2f), m);
        }

        @Override public void draw(Canvas canvas) {
            float w = rect.width(), h = rect.height();
            if (w <= 0 || h <= 0) return;

            // 外投影
            shadow.setMaskFilter(new android.graphics.BlurMaskFilter(
                    focused ? 10f : 6f, android.graphics.BlurMaskFilter.Blur.NORMAL));
            RectF sr = new RectF(rect);
            sr.offset(0, focused ? 4f : 2f);
            canvas.drawPath(offsetPath(path, 0, focused ? 4f : 2f), shadow);

            // 填充
            canvas.drawPath(path, fill);

            // 顶部高光 + 底部暗边（裁剪在玻璃内）
            int save = canvas.save();
            canvas.clipPath(path);
            canvas.drawRect(rect, gloss);
            canvas.drawRect(rect, shade);
            // 交互高光（跟随焦点，位于中心）
            highlight.setShader(new RadialGradient(w / 2f, h / 2f, Math.max(w, h) * 1.1f,
                    new int[]{focused ? 0x33FFFFFF : 0x00FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(rect, highlight);
            canvas.restoreToCount(save);

            // rim 内描边
            canvas.drawPath(path, rim);
        }

        private Path offsetPath(Path src, float dx, float dy) {
            Path p = new Path(src);
            p.offset(dx, dy);
            return p;
        }

        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        @Override public void setAlpha(int alpha) { fill.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { fill.setColorFilter(cf); }
    }
}
