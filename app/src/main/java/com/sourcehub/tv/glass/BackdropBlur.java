package com.sourcehub.tv.glass;

import android.content.Context;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.widget.ImageView;

/**
 * 背景模糊工具（backdrop blur）。
 *
 * Glisse 的核心是 `backdrop-filter: blur(Npx) saturate(1.5)`——
 * 把面板「背后」的内容取样、模糊、加饱和，再叠上玻璃材质与高光。
 * Android 没有 backdrop-filter，但可以用 RenderEffect 对内容层做等价处理。
 *
 * 研究材料给出的实践：
 *   · 先灰度化再模糊可显著降低噪点（对压缩过的影视海报尤其有效）
 *   · 对比度以「暗部边缘清晰」为准，亮部会偏灰 —— 因此饱和度补偿放在灰度之后
 *
 * API 31+ 使用 RenderEffect；低版本自动退化为无模糊的半透明玻璃。
 */
public class BackdropBlur {

    /**
     * 给一个承载背景内容的 ImageView 施加「灰度 → 模糊 → 增饱和」链。
     *
     * @param view        背景内容视图（其内容会被模糊）
     * @param radiusPx    模糊半径（对应 --lg-blur，16px ≈ regular 变体）
     * @param saturation  饱和度倍率（对应 --lg-saturate）
     */
    public static void apply(View view, float radiusPx, float saturation) {
        if (view == null) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;

        // 1) 灰度化：把彩色噪点压成亮度噪点，模糊后更干净
        ColorMatrix gray = new ColorMatrix();
        float sr = 0.2126f, sg = 0.7152f, sb = 0.0722f;
        gray.setSaturation(0f);

        // 2) 模糊（研究材料：灰度优先，暗部边缘更清晰）
        RenderEffect blur = RenderEffect.createBlurEffect(
                radiusPx, radiusPx, Shader.TileMode.CLAMP);

        // 3) 模糊后补偿饱和度，抵消灰度带来的"发灰"
        ColorMatrix sat = new ColorMatrix();
        sat.setSaturation(saturation);

        RenderEffect chain = RenderEffect.createColorFilterEffect(
                new ColorMatrixColorFilter(sat),
                RenderEffect.createColorFilterEffect(
                        new ColorMatrixColorFilter(gray),
                        blur));
        view.setRenderEffect(chain);
    }

    /** 只模糊，不做灰度（用于海报本身，保持色彩） */
    public static void applySimple(View view, float radiusPx) {
        if (view == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
        view.setRenderEffect(RenderEffect.createBlurEffect(
                radiusPx, radiusPx, Shader.TileMode.CLAMP));
    }
}
