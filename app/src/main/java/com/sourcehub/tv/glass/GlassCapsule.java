package com.sourcehub.tv.glass;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * 玻璃胶囊：一整条玻璃 / 焦点镜片共用同一个绘制体。
 *
 * 和 GlassControl（控件自带底）不同，这个 View 只负责「玻璃本身」，
 * 通常放在内容下层：分类条放一条，镜片再叠一枚，文字在它们上面，
 * 于是镜片能把被选中的文字包在中间，形成放大镜观感。
 *
 * 视觉令牌与 Web 端 glass.css 对齐：
 *   填充  顶白 26% → 主体 12% → 底 5.5%
 *   边沿  inset 1px 白 56%（镜片更亮）
 *   高光  左上斜向柔光 + 顶部细亮线
 *
 * @param strength 0=很淡（背景条） 1=很亮（镜片）
 */
public class GlassCapsule extends View {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint slash = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    private float radius = 0f;          // 0 = 全圆角（胶囊）
    private float strength = 1f;
    private float frost = 0f;           // 0=透（背后极光可见） 1=奶白（深色文字压得住）
    private int tint = 0;
    private boolean tinted = false;

    public GlassCapsule(Context c) {
        super(c);
        setWillNotDraw(false);
    }

    public GlassCapsule radius(float px) { radius = px; invalidate(); return this; }
    public GlassCapsule strength(float s) { strength = s; invalidate(); return this; }
    public GlassCapsule frost(float f) { frost = f; invalidate(); return this; }
    public GlassCapsule tint(int color) { tint = color; tinted = true; invalidate(); return this; }

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private void buildPath(int w, int h) {
        path.reset();
        rect.set(0, 0, w, h);
        float r = radius > 0 ? radius : h / 2f;
        path.addRoundRect(rect, r, r, Path.Direction.CW);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        buildPath(w, h);
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        buildPath(w, h);

        float s = Math.max(0f, Math.min(1f, strength));

        // ---- 外投影：只落在形状外侧 ----
        // 直接画会被半透明填充透出来，镜片里就发灰发脏，所以先把形状挖掉再画
        shadow.setColor(Color.argb((int) (46 + 54 * s), 0, 0, 0));
        shadow.setMaskFilter(new android.graphics.BlurMaskFilter(dp(5 + 9 * s),
                android.graphics.BlurMaskFilter.Blur.NORMAL));
        Path sp = new Path(path);
        sp.offset(0, dp(3 + 5 * s));

        Path outside = new Path();
        outside.addRect(-dp(40), -dp(40), w + dp(40), h + dp(40), Path.Direction.CW);
        outside.op(path, Path.Op.DIFFERENCE);
        int sSave = canvas.save();
        canvas.clipPath(outside);
        canvas.drawPath(sp, shadow);
        canvas.restoreToCount(sSave);

        // ---- 填充：顶亮 → 中透 → 底稍亮 ----
        int topA = (int) (26 + 54 * s);
        int midA = (int) (12 + 20 * s);
        int botA = (int) (4 + 12 * s);
        fill.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{
                        Color.argb(topA, 255, 255, 255),
                        Color.argb(midA, 255, 255, 255),
                        Color.argb(botA, 255, 255, 255)
                },
                new float[]{0f, 0.46f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawPath(path, fill);
        fill.setShader(null);

        // ---- 折射色差：左暖右冷，像把背后的极光吸了一层进来 ----
        int ra = (int) (10 + 24 * s);
        fill.setShader(new LinearGradient(0, 0, w, 0,
                new int[]{
                        Color.argb(ra, 255, 186, 120),
                        Color.argb((int) (ra * 0.45f), 200, 190, 220),
                        Color.argb(ra, 120, 210, 255)
                },
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawPath(path, fill);
        fill.setShader(null);

        if (frost > 0f) {
            // 奶白层：把背后的极光压淡，玻璃变成「磨砂白」，深色文字才读得清
            Paint f = new Paint(Paint.ANTI_ALIAS_FLAG);
            f.setColor(Color.argb((int) (255 * Math.min(1f, frost)), 249, 250, 252));
            canvas.drawPath(path, f);
        }

        if (tinted) {
            Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
            t.setColor(Color.argb((int) (30 + 40 * s),
                    Color.red(tint), Color.green(tint), Color.blue(tint)));
            canvas.drawPath(path, t);
        }

        int save = canvas.save();
        canvas.clipPath(path);

        // ---- 顶部高光 ----
        gloss.setShader(new LinearGradient(0, 0, 0, h * 0.7f,
                new int[]{Color.argb((int) (30 + 60 * s), 255, 255, 255), 0x00FFFFFF},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(rect, gloss);

        // ---- 左上斜向柔光（液体的那点“湿润感”） ----
        slash.setShader(new RadialGradient(w * 0.26f, -h * 0.2f, Math.max(w, h) * 0.9f,
                new int[]{Color.argb((int) (40 + 70 * s), 255, 255, 255), 0x00FFFFFF},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(rect, slash);

        // ---- 底部折射暗边 ----
        shade.setShader(new LinearGradient(0, h, 0, h * 0.74f,
                new int[]{Color.argb((int) (18 + 26 * s), 0, 0, 0), 0x00000000},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(rect, shade);

        canvas.restoreToCount(save);

        // ---- 顶部细亮线 ----
        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setColor(Color.argb((int) (46 + 96 * s), 255, 255, 255));
        line.setStrokeWidth(dp(1.2f));
        line.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(w * 0.14f, dp(1.2f), w * 0.86f, dp(1.2f), line);

        // ---- 边沿光 ----
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(dp(1 + 0.5f * s));
        rim.setColor(Color.argb((int) (48 + 118 * s), 255, 255, 255));
        canvas.drawPath(path, rim);
    }
}