package com.sourcehub.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.util.Locale;

/**
 * AI 增强运行时守卫（P2 兜底架构，对应 ncnn 排查任务单阶段 6）。
 *
 * 职责：
 *   1. 能力门：已知 ncnn-Vulkan 不兼容的芯片（MT9655/mt5877 等）直接判 AI 超分不可用，
 *      从源头避免用户开启后卡死。这是最有效的一道闸。
 *   2. 超时降级：连续失败计数达到阈值永久关闭并写入本地配置（带设备指纹 + chip_model），
 *      重启不再尝试。
 *   3. 状态可查：供设置面板 / 播放链路查询 AI 是否允许启用。
 *
 * 纯判定逻辑在 {@link AiGuardLogic}，可本地 JVM 单测；本类只负责 Android 侧读写。
 */
public final class AiRuntimeGuard {
    private static final String PREF = "ai_runtime_guard";
    private static final String K_DISABLED = "disabled";
    private static final String K_CHIP = "chip_model";
    private static final String K_DEVICE = "device_fingerprint";
    private static final String K_FAILS = "consecutive_fails";

    private AiRuntimeGuard() {}

    private static SharedPreferences p(Context ctx) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static String fingerprint() {
        // 不含 IMEI/MAC/Android ID 原始值：仅用板级型号 + 硬件品牌做粗粒度指纹
        return (Build.BOARD + "|" + Build.HARDWARE + "|" + Build.MODEL).toLowerCase(Locale.US);
    }

    /** 当前芯片指纹（用于持久化时校验是否同一台设备） */
    public static String chipModel() {
        return TvCodec.chipName();
    }

    /**
     * AI 超分在当前设备是否可用（能力门 + 运行时永久关闭状态）。
     * 黑名单芯片或已被永久关闭，均返回 false。
     */
    public static boolean canUseAiSuperRes(Context ctx) {
        if (AiGuardLogic.isBlacklistedForVulkan(chipModel())) return false;
        SharedPreferences sp = p(ctx);
        if (!sp.getBoolean(K_DISABLED, false)) return true;
        // 设备/芯片变了（换机或系统升级）允许重新评估一次
        String savedChip = sp.getString(K_CHIP, "");
        String savedDev = sp.getString(K_DEVICE, "");
        return !savedChip.equals(chipModel()) || !savedDev.equals(fingerprint());
    }

    /** 记录一次推理成功：连败计数归零 */
    public static void recordSuccess(Context ctx) {
        p(ctx).edit().putInt(K_FAILS, 0).apply();
    }

    /**
     * 记录一次推理失败/超时。达到阈值则永久关闭本机 AI 增强。
     * @return 本次失败后是否已被永久关闭
     */
    public static boolean recordFail(Context ctx) {
        SharedPreferences sp = p(ctx);
        int before = sp.getInt(K_FAILS, 0);
        int fails = before + 1;
        SharedPreferences.Editor e = sp.edit().putInt(K_FAILS, fails);
        boolean disabled = AiGuardLogic.shouldDisableAfterFail(before);
        if (disabled) {
            e.putBoolean(K_DISABLED, true)
                    .putString(K_CHIP, chipModel())
                    .putString(K_DEVICE, fingerprint());
        }
        e.apply();
        Api.debug("AiRuntimeGuard fail=" + fails + " disabled=" + disabled
                + " chip=" + chipModel());
        return disabled;
    }

    /** 复位（设置面板用户主动重试时调用） */
    public static void reset(Context ctx) {
        p(ctx).edit().clear().apply();
    }
}
