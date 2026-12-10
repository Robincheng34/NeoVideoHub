package com.sourcehub.tv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 画质增强性能埋点（L4，最小闭环，对应《TV 端播放统计与埋点体系设计方案》第 6 节）。
 *
 * 设计原则（严格遵循埋点文档）：
 *   - 统计不拖慢播放：采集点只做 nanoTime 与整形累加，无 IO / 无 JSON / 无锁竞争以外的开销；
 *   - 口径唯一：耗时统一 ms，分位数统一 P50/P95，取不到填 -1；
 *   - 能归因：按 render_path / module / engine 分组，字段与文档 enhance_perf 对齐。
 *
 * 与 LiveMetrics 同构：内存聚合，dump 到 debug.log，不接远端上报（自用排障场景）。
 * 后续若接服务端，只需在 dump 处换成事件上报，采集点无需改动。
 */
public final class EnhanceMetrics {
    private EnhanceMetrics() {}

    private static final Object LOCK = new Object();
    private static final int CAP = 512;   // 采样上限，防止长会话无界增长

    private static final List<Integer> inferMs = new ArrayList<>();
    private static int outFrames = 0;      // 实际输出帧数
    private static int skipFrames = 0;     // 因超时/降级跳过的帧数
    private static int degradeCount = 0;   // 性能降级次数
    private static String degradeReason = "unknown";  // 最近一次降级原因
    private static String renderPath = "surface_direct";
    private static String module = "off";
    private static String engine = "unknown";
    private static long sessionStart = System.currentTimeMillis();

    /** 设置本会话渲染通路（管线初始化时调用一次），取值见埋点文档 6.0 */
    public static void setRenderPath(String path) {
        if (path == null) return;
        synchronized (LOCK) { renderPath = path; }
    }

    /** 设置增强模块与引擎，如 ("superres", "vulkan") */
    public static void setModule(String m, String e) {
        synchronized (LOCK) {
            module = m == null ? "unknown" : m;
            engine = e == null ? "unknown" : e;
        }
    }

    /** 记录一次增强处理耗时（ms）。采集点零 IO。 */
    public static void frame(long costMs, boolean skipped) {
        if (costMs < 0 || costMs > 60000) return;
        synchronized (LOCK) {
            if (!skipped && inferMs.size() < CAP) inferMs.add((int) costMs);
            if (skipped) skipFrames++; else outFrames++;
        }
    }

    /** 记录一次性能降级，reason 取文档 6.2 的 degrade_reason 口径 */
    public static void degrade(String reason) {
        synchronized (LOCK) {
            degradeCount++;
            if (reason != null) degradeReason = reason;
        }
    }

    /** 聚合输出一行 [ENH-PERF]，字段与 enhance_perf 事件对齐 */
    public static void dump(String tag) {
        synchronized (LOCK) {
            List<Integer> sorted = new ArrayList<>(inferMs);
            Collections.sort(sorted);
            int p50 = percentile(sorted, 50);
            int p95 = percentile(sorted, 95);
            int skipPct = (outFrames + skipFrames) > 0
                    ? (int) (skipFrames * 100L / (outFrames + skipFrames)) : 0;
            String line = "[ENH-PERF] " + tag
                    + " render_path=" + renderPath
                    + " module=" + module + " engine=" + engine
                    + " session=" + ((System.currentTimeMillis() - sessionStart) / 1000) + "s"
                    + " out_frames=" + outFrames + " skip_frames=" + skipFrames
                    + " skip_pct=" + skipPct + "%"
                    + " infer_ms_p50=" + p50 + "ms infer_ms_p95=" + p95 + "ms"
                    + " degrade_count=" + degradeCount
                    + " degrade_reason=" + degradeReason;
            Api.debug(line);
        }
    }

    /** 分位数口径（public 供本地单测）：入参须已升序；空列表返回 -1（文档约定） */
    public static int percentileOf(List<Integer> sorted, int p) {
        if (sorted.isEmpty()) return -1;   // 文档：取不到填 -1，禁止填 0 混淆口径
        int idx = (int) Math.ceil(sorted.size() * p / 100.0) - 1;
        if (idx < 0) idx = 0;
        if (idx >= sorted.size()) idx = sorted.size() - 1;
        return sorted.get(idx);
    }

    private static int percentile(List<Integer> sorted, int p) {
        return percentileOf(sorted, p);
    }

    /** 重置会话计数（进入播放页时调用） */
    public static void reset() {
        synchronized (LOCK) {
            inferMs.clear();
            outFrames = 0; skipFrames = 0; degradeCount = 0;
            degradeReason = "unknown";
            sessionStart = System.currentTimeMillis();
        }
    }
}
