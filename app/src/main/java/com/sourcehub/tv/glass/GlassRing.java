package com.sourcehub.tv.glass;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * 焦点玻璃环：贴在卡片边缘的一圈光。
 *
 * TV 上没有鼠标悬浮，卡片的「选中」只能靠焦点。与其把整张卡片泡进玻璃
 * （海报本来就不透明，盖上去会糊），不如只做边缘：外发光 + 一圈由亮到暗的
 * 折射边 + 顶部细高光，卡片本体不变，但一看就知道它浮起来了。
 */
public class GlassRing extends View {

    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint topLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    private float radius = 0f;
    private int accent = 0xFFFFFFFF;

    public GlassRing(Context c) {
        super(c);
        setWillNotDraw(false);
    }

    public GlassRing radius(float px) { radius = px; invalidate(); return this; }
    public GlassRing accent(int color) { accent = color; invalidate(); return this; }

    private float dpF(float v) { return v * getResources().getDisplayMetrics().density; }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float r = radius > 0 ? radius : dpF(8f);
        // 严格内缩半线宽并保持圆角一致，去掉易在硬件层裁出直角的 BlurMaskFilter，确保四角始终是干净圆弧
        float outerInset = dpF(2.2f);
        rect.set(outerInset, outerInset, w - outerInset, h - outerInset);
        float outerR = Math.max(dpF(2f), r - dpF(1.2f));
        path.reset();
        path.addRoundRect(rect, outerR, outerR, Path.Direction.CW);

        glow.setStyle(Paint.Style.STROKE);
        glow.setStrokeWidth(dpF(4.2f));
        glow.setMaskFilter(null);
        glow.setShader(new LinearGradient(0, 0, w, h,
                new int[]{0x55FFC27A, 0x38FFFFFF, 0x5590D8FF},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawPath(path, glow);
        glow.setShader(null);

        // 清晰折射圆角描边：紧贴卡片圆弧边缘，四角圆滑
        float inset = dpF(1.0f);
        rect.set(inset, inset, w - inset, h - inset);
        float innerR = Math.max(dpF(2f), r - dpF(0.6f));
        path.reset();
        path.addRoundRect(rect, innerR, innerR, Path.Direction.CW);

        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dpF(1.8f));
        stroke.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0xFFFFFFFF, 0xCCFFFFFF, 0x73FFFFFF},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawPath(path, stroke);
        stroke.setShader(null);

        // 顶部细高光（严格留在圆角弧度内部，不刺出圆角）
        float linePad = Math.max(r, dpF(10f));
        if (w > linePad * 2) {
            topLine.setColor(0xE6FFFFFF);
            topLine.setStrokeWidth(dpF(1.4f));
            topLine.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(linePad, dpF(1.4f), w - linePad, dpF(1.4f), topLine);
        }
    }
}