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
     *  由 AiRuntimeGuard 黑名单拦截，避免用户开启后卡死。
     *  32 位机型一律不走 AI 超分：进程地址空间与堆上限受限，
     *  入口级 Mali（G31/G57）在 1080p 逐帧推理也远跟不上实时。*/
    public static boolean aiCapable(Context ctx) {
        if (Ui.is32Bit()) return false;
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

    // ============ GPU 特效能力运行时自适应（不按"是不是骁龙"一刀切）============
    // 实测：骁龙8至尊(Adreno 830)能正常处理 BT.2020 PQ 特效(强制level=2播HDR零错误)；
    // 只有老 Adreno(如 SM8150/Adreno 640)才 GLSL 帧处理失败。故改为:
    // 主=运行时探测(默认开特效,真失败才降级并记住); 备=已知老型号预置直通。
    private static final String K_GPU_EFFECT_UNSUPPORTED = "gpu_effect_unsupported";

    public static boolean gpuEffectUnsupported(Context ctx) {
        return p(ctx).getBoolean(K_GPU_EFFECT_UNSUPPORTED, false);
    }

    public static void markGpuEffectUnsupported(Context ctx) {
        p(ctx).edit().putBoolean(K_GPU_EFFECT_UNSUPPORTED, true).apply();
    }

    /** 已知老 Adreno(GLSL 帧处理不支持 HDR/BT.2020)，预置直通避免首播崩一次 */
    private static boolean isLegacyAdreno() {
        String b = (android.os.Build.BOARD + " " + android.os.Build.HARDWARE + " "
                + android.os.Build.MODEL).toLowerCase(java.util.Locale.ROOT);
        return b.contains("sm8150") || b.contains("sm8250") || b.contains("sm8350")
                || b.contains("msmnile") || b.contains("msm8998");
    }

    /** 是否应走 surface_direct 直通、不挂 GLSL 特效管线 */
    public static boolean preferDirectRender(Context ctx) {
        if (gpuEffectUnsupported(ctx)) return true;   // 运行时已判定不支持 → 永久直通
        if (isLegacyAdreno()) return true;            // 已知老 Adreno → 预置直通
        // 32 位进程（Amlogic T962/T972 等老电视）：入口级 Mali + 小地址空间，
        // 逐帧 GLSL 特效既跑不动也容易在 BT.2020 输出上碰壁，默认直通。
        if (Ui.is32Bit()) return true;
        if (!TvCodec.isSnapdragon() && deviceTier(ctx) < TIER_HIGH) return true; // 非骁龙中低端
        return false;                                 // 其余(含新骁龙旗舰/高端TV)默认尝试特效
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
