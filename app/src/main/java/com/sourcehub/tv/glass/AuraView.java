package com.sourcehub.tv.glass;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/**
 * 极光底：让玻璃「有东西可折射」。
 *
 * 纯黑画布上，任何半透明玻璃都只会变成一块灰——这是玻璃感的根，
 * 原版 tvOS 风用的是「黑 + 海报」，玻璃层自然显不出来。
 *
 * 这里铺一层缓慢漂移的色团（金 / 紫 / 青，取自 App 既有 C_GOLD 与 C_CYAN），
 * 玻璃胶囊半透明地压在上面，才读得出通透、弯折、边沿光。
 *
 * 代价控制：整屏 3 个径向渐变 + 20fps 上限，硬件加速下对 MT9655 这类芯片很轻。
 */
public class AuraView extends View {

    private static final int FPS_INTERVAL = 45;   // ≈22fps

    private final Paint base = new Paint();
    private final Paint blob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint vignette = new Paint(Paint.ANTI_ALIAS_FLAG);

    private long lastFrame = 0;
    private float t = 0f;

    // 色团定义：色相 / 相对半径 / 环绕中心与幅度
    private static final int[] COLORS = {0xFFD0813F, 0xFF7A46A8, 0xFF1D7E96};
    private static final float[][] ORBIT = {
            {0.26f, 0.18f, 0.075f, 0.05f, 0.00f},   // 金：左上方
            {0.74f, 0.22f, 0.070f, 0.06f, 2.10f},   // 紫：右上方
            {0.55f, 0.86f, 0.090f, 0.05f, 4.20f}    // 青：下方
    };

    public AuraView(Context c) {
        super(c);
        setWillNotDraw(false);
        base.setColor(0xFF07070B);
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        canvas.drawRect(0, 0, w, h, base);

        // 底色本身也带一点方向性，避免纯色平铺
        base.setShader(new LinearGradient(0, 0, w * 0.4f, h,
                new int[]{0xFF0B0A10, 0xFF05050A}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, base);
        base.setShader(null);

        for (int i = 0; i < ORBIT.length; i++) {
            float[] o = ORBIT[i];
            float cx = w * (o[0] + o[2] * (float) Math.sin(t + o[4]));
            float cy = h * (o[1] + o[3] * (float) Math.cos(t * 0.8f + o[4]));
            float r = Math.min(w, h) * (0.52f + 0.06f * (float) Math.sin(t * 0.6f + i));
            int c = COLORS[i];
            blob.setShader(new RadialGradient(cx, cy, r,
                    new int[]{
                            Color.argb(178, Color.red(c), Color.green(c), Color.blue(c)),
                            Color.argb(78, Color.red(c), Color.green(c), Color.blue(c)),
                            0x00000000
                    },
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, blob);
        }

        // 暗角：轻一点，让画面一直铺到电视物理边框，不留硬黑边
        vignette.setShader(new RadialGradient(w / 2f, h * 0.52f, Math.max(w, h) * 0.98f,
                new int[]{0x00000000, 0x2E000000, 0x66000000},
                new float[]{0f, 0.66f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, vignette);

        long now = SystemClock.uptimeMillis();
        if (now - lastFrame >= FPS_INTERVAL) {
            lastFrame = now;
            t += 0.0045f;
            postInvalidateOnAnimation();
        }
    }
}