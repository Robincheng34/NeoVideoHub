package com.sourcehub.tv;

import android.content.Context;

import androidx.media3.common.Effect;
import androidx.media3.exoplayer.ExoPlayer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 画质增强总线：统一管理基础降噪 Effect 的挂载/卸载，落实方案核心规则。
 *
 * 处理顺序（管线）：解码 → 基础降噪(GLSL) → [AI层/P2] → [插帧/P2] → 渲染
 * 当前 P0+P1 只挂基础降噪层；AI/插帧档位由 QualitySettings 管理，P2 接入。
 *
 * 场景切换检测：换源/切台瞬间会调用 onSourceSwitch()，短暂降低增强强度，
 * 待新源画面稳定后恢复——避免切台瞬间的编码噪声被增强放大（方案 3.4）。
 */
public final class QualityController {
    private static final String TAG = "QualityEnhance";

    private final Context ctx;
    private final ExoPlayer player;
    private final boolean live;
    private int sourceHeight = 0;
    private boolean switchCooling = false;
    private int appliedLevel = -1;   // 已挂载档位，-1=未挂

    public QualityController(Context ctx, ExoPlayer player, boolean live) {
        this.ctx = ctx;
        this.player = player;
        this.live = live;
    }

    /** 片源真实高度回报（来自 onVideoSizeChanged / Format.height） */
    public void setSourceHeight(int h) {
        if (h == sourceHeight) return;
        sourceHeight = h;
        apply();
    }

    /**
     * 场景切换检测：换源/切台/转场时调用。
     * 冷却期内降一档增强，1.2 秒后恢复，防止切台瞬间的马赛克被降噪放大成糊块。
     */
    public void onSourceSwitch() {
        switchCooling = true;
        apply();
        // 主线程延时恢复
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            switchCooling = false;
            apply();
        }, 1200);
    }

    /** 重新计算并应用增强管线（幂等：档位没变则不重复设置） */
    public void apply() {
        if (player == null) return;
        int level = QualitySettings.effectiveDenoise(ctx, live, sourceHeight);
        // 骁龙/Adreno 与中低端设备：跳过 GLSL 后处理，走 surface_direct 直通。
        // 真机实测这样能让 Janky 从 6~10% 降到 2.7%，根治 GPU 合成卡顿。
        if (QualitySettings.preferDirectRender(ctx)) level = 0;
        if (switchCooling && level > 0) level = Math.max(0, level - 1); // 切台冷却降一档
        if (level == appliedLevel) return;

        List<Effect> effects = new ArrayList<>();
        if (level > 0) effects.add(new DenoiseEffect(level));
        // AI 层 / 插帧层（P2）：enabled 时在此按顺序追加
        //   if (ai > 0) effects.add(new AiSuperResEffect(ai));
        //   if (frame > 0) effects.add(new FrameInterpEffect(frame));
        try {
            player.setVideoEffects(effects.isEmpty()
                    ? Collections.emptyList() : effects);
            appliedLevel = level;
            Api.debug(TAG + " apply live=" + live + " level=" + level
                    + " h=" + sourceHeight + " cooling=" + switchCooling
                    + " tier=" + QualitySettings.deviceTier(ctx));
        } catch (Exception e) {
            Api.debug(TAG + " apply fail " + e.getMessage());
        }
    }

    /** 释放（切页面时把特效清掉，播放器复用不残留） */
    public void release() {
        if (player == null) return;
        try {
            player.setVideoEffects(Collections.emptyList());
        } catch (Exception ignore) { }
        appliedLevel = -1;
    }
}
