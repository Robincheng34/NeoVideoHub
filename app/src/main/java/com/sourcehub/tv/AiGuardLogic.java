package com.sourcehub.tv;

import java.util.Locale;

/**
 * AI 运行时守卫的纯逻辑核心（无 Android 依赖，可本地 JVM 单测）。
 * 黑名单匹配 + 失败计数状态机都在这里，AiRuntimeGuard 仅负责 Android 侧读写。
 */
public final class AiGuardLogic {
    /** 连续失败达到该次数即永久关闭本机 AI 增强 */
    public static final int MAX_CONSECUTIVE_FAILS = 5;

    /** ncnn-Vulkan 已知不兼容的芯片关键字（小写匹配），实测 MT9655/mt5877 load_model 挂死 */
    private static final String[] VULKAN_BLACKLIST = {
            "mt9655", "mt5877", "mt9952"
    };

    private AiGuardLogic() {}

    /** 芯片名是否命中 Vulkan 黑名单 */
    public static boolean isBlacklistedForVulkan(String chipModel) {
        if (chipModel == null) return false;
        String s = chipModel.toLowerCase(Locale.US);
        for (String k : VULKAN_BLACKLIST) {
            if (s.contains(k)) return true;
        }
        return false;
    }

    /** 给定当前连败次数，本次失败后是否应永久关闭 */
    public static boolean shouldDisableAfterFail(int currentFailsBeforeThis) {
        return currentFailsBeforeThis + 1 >= MAX_CONSECUTIVE_FAILS;
    }

    /** 一次成功后连败计数归零 */
    public static int failsAfterSuccess(int currentFails) {
        return 0;
    }
}
