package com.sourcehub.tv;

import android.content.Context;

import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.effect.GlEffect;
import androidx.media3.effect.GlShaderProgram;

/**
 * 基础降噪 Effect：把 {@link DenoiseShaderProgram} 包装成 Media3 视频特效。
 * level=0 时 isNoOp 返回 true，Effect 管线直通，零 GPU 开销。
 */
final class DenoiseEffect implements GlEffect {
    private final int level;

    DenoiseEffect(int level) {
        this.level = level;
    }

    @Override
    public GlShaderProgram toGlShaderProgram(Context context, boolean useHdr)
            throws VideoFrameProcessingException {
        return new DenoiseShaderProgram(context, level, useHdr);
    }

    @Override
    public boolean isNoOp(int inputWidth, int inputHeight) {
        return level <= 0;
    }
}
