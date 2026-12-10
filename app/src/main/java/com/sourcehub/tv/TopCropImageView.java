package com.sourcehub.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * 顶部对齐裁切海报控件（自绘）。
 *
 * 背景：影视源站的海报比例不统一（有 2:3、也有更宽的方图/横图），
 * 统一用 CENTER_CROP 会把人物头顶切掉，统一用 FIT_CENTER 又会留黑边、参差不齐。
 *
 * 规则：按「短边铺满」等比缩放，水平居中，垂直顶部对齐——
 *       多余部分只从底部裁掉，人物的上半身与头顶永远保留。
 */
public class TopCropImageView extends View {

    private Bitmap bitmap;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final Paint bgPaint = new Paint();
    private int bgColor = Color.TRANSPARENT;

    public TopCropImageView(Context context) { super(context); init(); }

    public TopCropImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public TopCropImageView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init();
    }

    private void init() {
        setWillNotDraw(false);
    }

    public void setBgColor(int color) {
        bgColor = color;
        invalidate();
    }

    /** 设置图片（来自网络加载结果） */
    public void setBitmap(Bitmap bm) {
        this.bitmap = bm;
        invalidate();
    }

    public Bitmap getBitmap() { return bitmap; }

    @Override protected void onDraw(Canvas canvas) {
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) return;

        if (bgColor != Color.TRANSPARENT) {
            bgPaint.setColor(bgColor);
            canvas.drawRect(0, 0, vw, vh, bgPaint);
        }

        Bitmap bm = bitmap;
        if (bm == null || bm.getWidth() <= 0 || bm.getHeight() <= 0) return;

        int iw = bm.getWidth();
        int ih = bm.getHeight();

        // 短边铺满：取较大的缩放比，保证覆盖整个框
        float scale = Math.max((float) vw / (float) iw, (float) vh / (float) ih);

        float drawnW = iw * scale;
        float drawnH = ih * scale;

        float left = (vw - drawnW) / 2f;
        float top = 0f;                                // 顶部对齐：多余部分从底部裁掉
        if (drawnH < vh) top = (vh - drawnH) / 2f;     // 极端宽图才垂直居中

        src.set(0, 0, iw, ih);
        dst.set(left, top, left + drawnW, top + drawnH);

        canvas.drawBitmap(bm, src, dst, paint);
    }
}
