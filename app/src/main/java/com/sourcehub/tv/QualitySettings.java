package com.sourcehub.tv;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 画质增强配置中心：设备分级 + 直播/点播独立档位 + 持久化。
 *
 * 档位：
 *   基础降噪 denoise: 0关 1轻 2中 3强
 *   AI画质修复 aiMode: 0关 1智能 2强力（仅高端设备可见）
 *   AI插帧 frame: 0关 1=60帧 2=120帧（仅中高端设备可见）
 *
 * 设计：所有 getter 都经过 deviceTier() 和场景过滤，低端机强制关闭 AI 层，
 * 直播场景默认只开基础降噪，避免照搬方案里的高负载翻车点。
 */
public final class QualitySettings {
    private QualitySettings() {}

    private static final String PREF = "quality_enhance";
    private static final String K_DENOISE_LIVE = "denoise_live";
    private static final String K_DENOISE_VOD = "denoise_vod";
    private static final String K_AI = "ai_mode";
    private static final String K_FRAME = "frame";

    /** 设备档位：0低端 1中端 2高端 */
    public static final int TIER_LOW = 0, TIER_MID = 1, TIER_HIGH = 2;

    private static SharedPreferences p(Context ctx) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /**
     * 设备分级（对应方案第五节）：
     *   高端：RK3588 / S928X / 旗舰（hardwareCount>=30 且 支持AV1/HDR，或已知旗舰芯片）
     *   中端：4K 盒子（有硬解，数量中等）
     *   低端：S905X3 及以下（硬解少、无AV1/HDR）
     */
    public static int deviceTier(Context ctx) {
        TvCodec.Device d = TvCodec.detect(ctx);
        int hw = d == null ? 0 : d.hardwareCount;
        String chip = d == null ? "" : (d.chip == null ? "" : d.chip.toUpperCase());
        boolean flagship = chip.contains("RK3588") || chip.contains("S928X")
                || chip.contains("MT9655") || chip.contains("MT9952")
                || chip.contains("AMLOGIC T9") || chip.contains("S905X4");
        if (flagship) return TIER_HIGH;
        boolean av1 = d != null && d.decoderAv1;
        boolean hdr = d != null && d.decoderHdr10;
        if (hw >= 20 || (av1 && hdr)) return TIER_HIGH;
        if (hw >= 8 || av1 || hdr) return TIER_MID;
        return TIER_LOW;
    }

    public static String tierName(int tier) {
        if (tier == TIER_HIGH) return "高端";
        if (tier == TIER_MID) return "中端";
        return "低端";
    }

    // ===== Vulkan / AI 能力检测（P2 AI 超分与插帧的硬件前提，纯系统特性查询零开销）=====
    /** Vulkan API 版本：1.1.0=0x00401000、1.0.0=0x00400000；不支持=0 */
    public static int vulkanVersion(Context ctx) {
        android.content.pm.PackageManager pm = ctx.getPackageManager();
        if (!pm.hasSystemFeature("android.hardware.vulkan.version")) return 0;
        if (pm.hasSystemFeature("android.hardware.vulkan.version", 0x00401000)) return 0x00401000;
        if (pm.hasSystemFeature("android.hardware.vulkan.version", 0x00400000)) return 0x00400000;
        return 1;   // 声明支持但版本未知，按 1.0 处理
    }

    /** Vulkan compute 特性（ncnn VK 推理吞吐关键，缺失时 AI 层降级） */
    public static boolean vulkanCompute(Context ctx) {
        return ctx.getPackageManager().hasSystemFeature("android.hardware.vulkan.compute");
    }

    /** 设备是否具备运行 ncnn AI 层的最低门槛：高端档 + Vulkan 1.0+ + 未被运行时守卫关闭。
     *  MT9655/mt5877 等芯片 ncnn-Vulkan 在 load_model 阶段挂死（实测），
     *  由 AiRuntimeGuard 黑名单拦截，避免用户开启后卡死。 */
    public static boolean aiCapable(Context ctx) {
        if (!AiRuntimeGuard.canUseAiSuperRes(ctx)) return false;
        return deviceTier(ctx) == TIER_HIGH && vulkanVersion(ctx) >= 0x00400000;
    }

    /** 能力摘要（画质增强面板设备行展示用），如 "高端 · Vulkan 1.1 · 4K" */
    public static String capabilitySummary(Context ctx) {
        StringBuilder sb = new StringBuilder(tierName(deviceTier(ctx)));
        int vk = vulkanVersion(ctx);
        if (vk >= 0x00401000) sb.append(" · Vulkan 1.1");
        else if (vk >= 0x00400000) sb.append(" · Vulkan 1.0");
        else sb.append(" · 无Vulkan");
        return sb.toString();
    }

    // ===== 基础降噪（全设备可用）=====
    /** 默认：直播轻度(1)，点播中度(2)；1080P+ 自动降档在读取处处理 */
    public static int denoise(Context ctx, boolean live) {
        String k = live ? K_DENOISE_LIVE : K_DENOISE_VOD;
        return p(ctx).getInt(k, live ? 1 : 2);
    }

    public static void setDenoise(Context ctx, boolean live, int level) {
        String k = live ? K_DENOISE_LIVE : K_DENOISE_VOD;
        p(ctx).edit().putInt(k, clamp(level, 0, 3)).apply();
    }

    /**
     * 按片源实际分辨率修正降噪强度（方案 3.1 规则）：
     *   1080P 及以上：自动降低一档，避免画面发雾
     *   ≤576P：自动推荐中轻度（不低于 1）
     * @param sourceHeight 片源真实高度（从解码 Format 获取）
     */
    public static int effectiveDenoise(Context ctx, boolean live, int sourceHeight) {
        int base = denoise(ctx, live);
        if (base == 0) return 0;
        if (sourceHeight >= 1000 && base > 1) return base - 1; // 1080P+ 降一档
        if (sourceHeight > 0 && sourceHeight <= 576 && base < 1) return 1; // 低清保底轻度
        return base;
    }

    // ===== AI 画质修复（中高端）=====
    public static int aiMode(Context ctx) {
        if (deviceTier(ctx) == TIER_LOW) return 0; // 低端机强制关
        return p(ctx).getInt(K_AI, 1);            // 默认智能
    }

    public static void setAiMode(Context ctx, int mode) {
        p(ctx).edit().putInt(K_AI, clamp(mode, 0, 2)).apply();
    }

    /** 直播场景 AI 增强永远关闭（方案 3.2 硬性规则），仅点播生效 */
    public static int effectiveAi(Context ctx, boolean live) {
        if (live) return 0;
        return aiMode(ctx);
    }

    // ===== AI 插帧（中高端，直播默认关）=====
    public static int frame(Context ctx) {
        int tier = deviceTier(ctx);
        if (tier == TIER_LOW) return 0;
        int v = p(ctx).getInt(K_FRAME, 0);        // 默认关
        // 插帧上限受屏幕刷新率约束：仅真 60Hz 屏把 120 帧降到 60。
        // 注意 VIDAA/海信高刷走私有 HAL，标准 API 只报 60，须靠 TvDisplay 读 prop 才能识别极速模式。
        if (!TvDisplay.supports120Hz(ctx) && v > 1) v = 1;
        if (tier == TIER_MID && v > 1) return 1;  // 中端机封顶 60 帧
        return v;
    }

    public static void setFrame(Context ctx, int mode) {
        p(ctx).edit().putInt(K_FRAME, clamp(mode, 0, 2)).apply();
    }

    /** 直播场景插帧永远关闭（方案 4 + 3.3） */
    public static int effectiveFrame(Context ctx, boolean live) {
        if (live) return 0;
        return frame(ctx);
    }

    /** 是否应走 surface_direct 直通、不挂 GLSL 特效管线。
     *  真机实测：骁龙/Adreno GPU 上 setVideoEffects(DenoiseEffect) 强制 GL 纹理后处理，
     *  每帧 GPU 合成开销大 → Janky 6~10%；关掉后降到 2.7%、GPU帧时间全面下降。
     *  中低端设备同样算力有限，一并直通。高端电视（MT9655/旗舰）保留画质增强。 */
    public static boolean preferDirectRender(Context ctx) {
        if (TvCodec.isSnapdragon()) return true;          // 骁龙/Adreno：GPU 后处理收益低、卡顿高
        return deviceTier(ctx) < TIER_HIGH;                // 中低端：算力不足，直通为主
    }

    /** 是否存在任何生效的增强（用于决定要不要挂 Effect 管线，零开销直通） */
    public static boolean anyActive(Context ctx, boolean live, int sourceHeight) {
        if (preferDirectRender(ctx)) return false;
        if (effectiveDenoise(ctx, live, sourceHeight) > 0) return true;
        if (effectiveAi(ctx, live) > 0) return true;
        if (effectiveFrame(ctx, live) > 0) return true;
        return false;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    public static String denoiseName(int level) {
        switch (level) {
            case 1: return "轻度";
            case 2: return "中度";
            case 3: return "强力";
            default: return "关闭";
        }
    }

    public static String aiName(int mode) {
        switch (mode) {
            case 1: return "智能";
            case 2: return "强力";
            default: return "关闭";
        }
    }

    public static String frameName(int mode) {
        switch (mode) {
            case 1: return "60 帧";
            case 2: return "120 帧";
            default: return "关闭";
        }
    }
}
