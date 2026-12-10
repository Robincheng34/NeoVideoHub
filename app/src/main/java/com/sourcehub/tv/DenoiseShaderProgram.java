package com.sourcehub.tv;

import android.content.Context;
import android.opengl.GLES20;

import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.GlProgram;
import androidx.media3.common.util.GlUtil;
import androidx.media3.common.util.Size;
import androidx.media3.effect.BaseGlShaderProgram;

import java.io.IOException;

/**
 * 基础画质层 GLSL 单帧滤镜：Deblock 去块 + 双边降噪（保边）+ 色度降噪。
 * 单帧处理、无跨帧参考缓存 → 直播低延迟，切台无残影。
 *
 * 处理顺序（严格）：先亮度双边降噪/去块，再色度降噪，避免噪点扩散。
 * 强度由 uniform uStrength 控制：0=关闭(直通)，1=轻度，2=中度，3=强力。
 */
final class DenoiseShaderProgram extends BaseGlShaderProgram {

    // 与 Media3 标准变换顶点着色器一致
    private static final String VERTEX_SHADER =
            "#version 100\n"
            + "attribute vec4 aFramePosition;\n"
            + "uniform mat4 uTransformationMatrix;\n"
            + "uniform mat4 uTexTransformationMatrix;\n"
            + "varying vec2 vTexSamplingCoord;\n"
            + "void main() {\n"
            + "  gl_Position = uTransformationMatrix * aFramePosition;\n"
            + "  vec4 texturePosition = vec4(aFramePosition.x * 0.5 + 0.5,\n"
            + "                              aFramePosition.y * 0.5 + 0.5, 0.0, 1.0);\n"
            + "  vTexSamplingCoord = (uTexTransformationMatrix * texturePosition).xy;\n"
            + "}\n";

    /**
     * 片元着色器：
     *  - 3x3 高斯加权做亮度去块/去颗粒（Deblock），中心权重按强度提升以保边（近似双边）
     *  - 色度通道用更宽的均值滤波单独降噪（chroma denoise），不糊亮度细节与字幕边缘
     *  - uTexel = 1/分辨率，保证物理像素域滤波，4K/720P 强度观感一致
     */
    private static final String FRAGMENT_SHADER =
            "#version 100\n"
            + "precision highp float;\n"
            + "uniform sampler2D uTexSampler;\n"
            + "uniform vec2 uTexel;\n"
            + "uniform float uStrength;\n"
            + "uniform float uChroma;\n"
            + "varying vec2 vTexSamplingCoord;\n"
            + "const vec3 LUMA = vec3(0.299, 0.587, 0.114);\n"
            + "float luma(vec3 c) { return dot(c, LUMA); }\n"
            + "void main() {\n"
            + "  if (uStrength <= 0.0) {\n"
            + "    gl_FragColor = texture2D(uTexSampler, vTexSamplingCoord);\n"
            + "    return;\n"
            + "  }\n"
            + "  vec2 t = uTexel;\n"
            + "  vec2 uv = vTexSamplingCoord;\n"
            + "  vec3 c  = texture2D(uTexSampler, uv).rgb;\n"
            + "  vec3 n = texture2D(uTexSampler, uv + vec2(0.0, -t.y)).rgb;\n"
            + "  vec3 s = texture2D(uTexSampler, uv + vec2(0.0,  t.y)).rgb;\n"
            + "  vec3 w = texture2D(uTexSampler, uv + vec2(-t.x, 0.0)).rgb;\n"
            + "  vec3 e = texture2D(uTexSampler, uv + vec2( t.x, 0.0)).rgb;\n"
            + "  vec3 nw = texture2D(uTexSampler, uv + vec2(-t.x, -t.y)).rgb;\n"
            + "  vec3 ne = texture2D(uTexSampler, uv + vec2( t.x, -t.y)).rgb;\n"
            + "  vec3 sw = texture2D(uTexSampler, uv + vec2(-t.x,  t.y)).rgb;\n"
            + "  vec3 se = texture2D(uTexSampler, uv + vec2( t.x,  t.y)).rgb;\n"
            + "  float lc = luma(c);\n"
            + "  // 双边权重：邻域与中心亮度差越大，权重越低 → 保边缘\n"
            + "  float dW = exp(-abs(luma(w) - lc) * 14.0);\n"
            + "  float dE = exp(-abs(luma(e) - lc) * 14.0);\n"
            + "  float dN = exp(-abs(luma(n) - lc) * 14.0);\n"
            + "  float dS = exp(-abs(luma(s) - lc) * 14.0);\n"
            + "  float center = 4.0;\n"
            + "  vec3 sum = c * center\n"
            + "           + n * (1.0 + dN) + s * (1.0 + dS)\n"
            + "           + w * (1.0 + dW) + e * (1.0 + dE)\n"
            + "           + (nw + ne + sw + se) * 0.5;\n"
            + "  float total = center + (2.0 + dN) + (2.0 + dS)\n"
            + "                + (2.0 + dW) + (2.0 + dE) + 2.0;\n"
            + "  vec3 denoised = sum / total;\n"
            + "  // 强度混合：轻/中/强分别不同混合比\n"
            + "  float mixL = uStrength <= 1.0 ? 0.30 : (uStrength <= 2.0 ? 0.55 : 0.80);\n"
            + "  vec3 outL = mix(c, denoised, mixL);\n"
            + "  // 色度降噪：邻域均值只替换 Cb/Cr，亮度保持 outL 的细节\n"
            + "  vec3 cAvg = (n + s + w + e) * 0.25;\n"
            + "  float lOut = luma(outL);\n"
            + "  vec3 chromaOut = cAvg + vec3(lOut - luma(cAvg));\n"
            + "  vec3 outC = mix(outL, chromaOut, uChroma);\n"
            + "  gl_FragColor = vec4(outC, 1.0);\n"
            + "}\n";

    private final GlProgram glProgram;
    private int inputWidth = 0;
    private int inputHeight = 0;
    private final float strength;
    private final float chroma;

    DenoiseShaderProgram(Context context, int level, boolean useHdr)
            throws VideoFrameProcessingException {
        super(/* useHighPrecisionColorComponents= */ useHdr, /* texturePoolCapacity= */ 1);
        if (useHdr) {
            // HDR 走线性 BT.2020，双边阈值需重标定；基础降噪对 HDR 收益有限，直通更稳
            strength = 0f;
            chroma = 0f;
        } else {
            strength = level;
            // 色度降噪强度略低于亮度，避免老台彩色细节发糊
            chroma = level <= 0 ? 0f : (level == 1 ? 0.25f : (level == 2 ? 0.45f : 0.6f));
        }
        try {
            glProgram = new GlProgram(VERTEX_SHADER, FRAGMENT_SHADER);
        } catch (GlUtil.GlException e) {
            throw new VideoFrameProcessingException(e);
        }
        glProgram.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE);
        float[] identity = GlUtil.create4x4IdentityMatrix();
        glProgram.setFloatsUniform("uTransformationMatrix", identity);
        glProgram.setFloatsUniform("uTexTransformationMatrix", identity);
        // 强度类 uniform 走 GlProgram 缓存，避免被 bindAttributesAndUniforms() 用默认值覆盖
        glProgram.setFloatUniform("uStrength", strength);
        glProgram.setFloatUniform("uChroma", chroma);
    }

    @Override
    public Size configure(int inputWidth, int inputHeight) {
        this.inputWidth = inputWidth;
        this.inputHeight = inputHeight;
        // 纹理像素尺寸写入缓存，bind 时随其他 uniform 一起生效
        glProgram.setFloatsUniform("uTexel", new float[]{
                1f / Math.max(1, inputWidth), 1f / Math.max(1, inputHeight)});
        return new Size(inputWidth, inputHeight);
    }

    @Override
    public void drawFrame(int inputTexId, long presentationTimeUs)
            throws VideoFrameProcessingException {
        try {
            glProgram.use();
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0);
            glProgram.bindAttributesAndUniforms();
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        } catch (GlUtil.GlException e) {
            throw new VideoFrameProcessingException(e, presentationTimeUs);
        }
    }

    @Override
    public void release() throws VideoFrameProcessingException {
        super.release();
        try {
            glProgram.delete();
        } catch (GlUtil.GlException e) {
            throw new VideoFrameProcessingException(e);
        }
    }
}
