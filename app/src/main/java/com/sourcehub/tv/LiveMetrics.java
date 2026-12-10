package com.sourcehub.tv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 直播质量埋点（轻量、零依赖）：内存聚合关键指标，按需落 debug.log / metrics.json。
 * 自用场景不接远端上报，指标用于真机排障与优化效果量化。
 */
public final class LiveMetrics {
    private LiveMetrics() {}

    private static final Object LOCK = new Object();
    private static final List<Integer> firstFrameMs = new ArrayList<>();   // 首帧耗时采样
    private static int playSuccess = 0;      // 成功起播次数
    private static int sourceSwitch = 0;     // 自动换源次数
    private static int channelSwitch = 0;    // 频道切换次数
    private static int sourceFailed = 0;     // 源播放失败次数
    private static int errorThrottled = 0;   // 被节流的重复错误
    private static long sessionStart = System.currentTimeMillis();

    /** 记录一次首帧耗时（ms） */
    public static void firstFrame(long ms) {
        if (ms <= 0 || ms > 60000) return;
        synchronized (LOCK) { firstFrameMs.add((int) ms); }
    }

    /** 成功起播 */
    public static void played() { synchronized (LOCK) { playSuccess++; } }
    /** 自动换源 */
    public static void switchedSource() { synchronized (LOCK) { sourceSwitch++; } }
    /** 频道切换 */
    public static void switchedChannel() { synchronized (LOCK) { channelSwitch++; } }
    /** 源播放失败 */
    public static void sourceFailed() { synchronized (LOCK) { sourceFailed++; } }
    /** 错误被节流 */
    public static void throttled() { synchronized (LOCK) { errorThrottled++; } }

    /** 输出一行聚合指标到 debug.log（前缀 [METRICS] 便于检索） */
    public static void dump(String tag) {
        synchronized (LOCK) {
            List<Integer> sorted = new ArrayList<>(firstFrameMs);
            Collections.sort(sorted);
            int p50 = percentile(sorted, 50);
            int p95 = percentile(sorted, 95);
            int n = sorted.size();
            int successRate = (sourceSwitch + playSuccess) > 0
                    ? (int) (playSuccess * 100L / (playSuccess + sourceSwitch)) : 0;
            String line = "[METRICS] " + tag
                    + " session=" + ((System.currentTimeMillis() - sessionStart) / 1000) + "s"
                    + " firstFrame_n=" + n + " p50=" + p50 + "ms p95=" + p95 + "ms"
                    + " played=" + playSuccess + " srcSwitch=" + sourceSwitch
                    + " chSwitch=" + channelSwitch + " srcFailed=" + sourceFailed
                    + " throttled=" + errorThrottled + " playRatio=" + successRate + "%";
            Api.debug(line);
        }
    }

    private static int percentile(List<Integer> sorted, int p) {
        if (sorted.isEmpty()) return 0;
        int idx = (int) Math.ceil(sorted.size() * p / 100.0) - 1;
        if (idx < 0) idx = 0;
        if (idx >= sorted.size()) idx = sorted.size() - 1;
        return sorted.get(idx);
    }

    /** 重置会话计数（进入直播页时调用） */
    public static void reset() {
        synchronized (LOCK) {
            firstFrameMs.clear();
            playSuccess = 0; sourceSwitch = 0; channelSwitch = 0;
            sourceFailed = 0; errorThrottled = 0;
            sessionStart = System.currentTimeMillis();
        }
    }
}
