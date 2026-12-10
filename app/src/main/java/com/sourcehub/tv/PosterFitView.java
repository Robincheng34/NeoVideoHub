package com.sourcehub.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.graphics.Outline;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * 海报自适应容器（全站统一图片方案）。
 *
 * 目标：海报「不裁剪」且「框被铺满」，两者不靠猜比例，靠量出来。
 *
 * 做法：
 *   fitToFrame(frame, minH, maxH) 告诉容器「我坐在哪个框里」，
 *   图片解码完成后按 图高/图宽 把 frame 的高度改成同比例（夹在 minH..maxH），
 *   于是同一张图放进去，比例天然吻合，FIT_CENTER 既不裁内容也不留空。
 *
 * 兜底层：万一比例被 clamp 挡在外侧（极端长图/横图），底层用同一张图
 * CENTER_CROP + 模糊压暗铺满框，上层仍是完整图，框永远不会出现空洞。
 */
public class PosterFitView extends FrameLayout {

    private final ImageView bg;
    private final ImageView fg;

    private View frame;
    private float ratio = 0f;          // 图高 / 图宽
    private int minH = 0, maxH = 0;

    public PosterFitView(Context context) {
        this(context, null);
    }

    public PosterFitView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setClipChildren(true);
        setClipToOutline(true);

        bg = new ImageView(context);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bg.setAlpha(0.42f);
        addView(bg, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bg.setRenderEffect(RenderEffect.createBlurEffect(50f, 50f, Shader.TileMode.CLAMP));
        }

        fg = new ImageView(context);
        // 统一 CENTER_CROP 铺满固定框：海报尺寸一致、无空隙；底部关键内容由 crop 锚点保留
        fg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        addView(fg, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        bg.setVisibility(GONE);   // 前景已铺满，无空洞，不需要模糊底
    }

    /** 自带圆角轮廓：不依赖外部背景，任何状态四角都是圆弧 */
    public void setCornerRadius(float r) {
        final float rad = r;
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), rad);
            }
        });
        setClipToOutline(true);
    }

    /**
     * 保持卡片框固定整洁比例，铺满显示不留上下空洞。
     */
    public void fitToFrame(View frame, int minH, int maxH) {
        this.frame = frame;
        this.minH = minH;
        this.maxH = maxH;
    }

    /** 铺满模式（旧接口保留）：fill=true 裁切铺满；fill=false 完整显示 */
    public void setFillMode(boolean fill) {
        fg.setScaleType(fill ? ImageView.ScaleType.CENTER_CROP
                             : ImageView.ScaleType.FIT_CENTER);
        bg.setVisibility(fill ? GONE : VISIBLE);
    }

    public void setCropAnchor(float anchorY) { this.cropAnchorY = anchorY; }
    private float cropAnchorY = 0.62f;

    public ImageView getFront() { return fg; }
    public ImageView getBackdrop() { return bg; }

    /** 本地直接设图：统一框 + CENTER_CROP 锚点偏上（保住海报底部标题/LOGO 不被裁） */
    public void setBitmap(Bitmap bm) {
        current = bm;
        fg.setImageBitmap(bm);
        if (bg.getVisibility() == VISIBLE) bg.setImageBitmap(bm);
        if (bm != null) {
            fg.post(() -> {
                int vw = fg.getWidth(), vh = fg.getHeight();
                if (vw <= 0 || vh <= 0 || current == null) return;
                float scale = Math.max(vw / (float) current.getWidth(),
                                       vh / (float) current.getHeight());
                float dx = (vw - current.getWidth() * scale) / 2f;
                // 纵向锚点：比正中略偏下取景，海报底部标题与顶部主视觉都保留
                float dy = (vh - current.getHeight() * scale) * cropAnchorY;
                android.graphics.Matrix m = new android.graphics.Matrix();
                m.setScale(scale, scale);
                m.postTranslate(dx, dy);
                fg.setScaleType(ImageView.ScaleType.MATRIX);
                fg.setImageMatrix(m);
            });
        }
    }

    private Bitmap current;

    /** 统一卡片尺寸：框高固定，不随图片比例变化（避免海报长短不一） */
    private void applyAspect() {
        // no-op：保留接口兼容，尺寸由 buildWideCard/buildPosterCard 的固定 LayoutParams 决定
    }

    public Object getTag() { return fg.getTag(); }
    public void setTag(Object tag) { fg.setTag(tag); }
}