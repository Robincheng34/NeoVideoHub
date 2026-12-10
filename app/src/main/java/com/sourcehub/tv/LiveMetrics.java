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
    private static final List<Integer> firstFrameMs = new ArrayList<>();   // 真实首帧耗时采样
    private static int playSuccess = 0;         // 真实出帧成功次数
    private static int renderedFrames = 0;      // 真实渲染出帧次数
    private static int firstFrameTimeouts = 0;  // 首帧超时次数
    private static int sourceSwitch = 0;        // 自动换源次数
    private static int channelSwitch = 0;       // 频道切换次数
    private static int sourceFailed = 0;        // 源播放失败次数
    private static int errorThrottled = 0;      // 被节流的重复错误
    private static int stallDetected = 0;       // 播放中卡顿检出次数
    private static int stallRecover1 = 0;       // 卡顿恢复-L1 原地重播
    private static int stallRecover2 = 0;       // 卡顿恢复-L2 同频道换源
    private static int stallRecover3 = 0;       // 卡顿恢复-L3 换台
    private static int fakeAlive = 0;           // 假活震荡源判定次数
    private static int netLost = 0;             // 断网次数
    private static int netReplayed = 0;         // 联网后自动重播次数
    private static long sessionStart = System.currentTimeMillis();

    /** 记录一次真实首帧耗时（ms） */
    public static void firstFrame(long ms) {
        if (ms <= 0 || ms > 60000) return;
        synchronized (LOCK) { firstFrameMs.add((int) ms); }
    }

    /** 真实渲染出帧 */
    public static void rendered() { synchronized (LOCK) { renderedFrames++; } }
    /** 真实出帧成功 */
    public static void played() { synchronized (LOCK) { playSuccess++; } }
    /** 首帧超时 */
    public static void firstFrameTimeout() { synchronized (LOCK) { firstFrameTimeouts++; } }
    /** 自动换源 */
    public static void switchedSource() { synchronized (LOCK) { sourceSwitch++; } }
    /** 频道切换 */
    public static void switchedChannel() { synchronized (LOCK) { channelSwitch++; } }
    /** 源播放失败 */
    public static void sourceFailed() { synchronized (LOCK) { sourceFailed++; } }
    /** 错误被节流 */
    public static void throttled() { synchronized (LOCK) { errorThrottled++; } }
    /** 播放中卡顿检出 */
    public static void stallDetected() { synchronized (LOCK) { stallDetected++; } }
    /** 假活震荡源判定（短窗口反复 ready→buffering） */
    public static void fakeAlive() { synchronized (LOCK) { fakeAlive++; } }
    /** 卡顿分级恢复：level=1 原地重播 / 2 换源 / 3 换台 */
    public static void stallRecover(int level) {
        synchronized (LOCK) {
            if (level == 1) stallRecover1++;
            else if (level == 2) stallRecover2++;
            else if (level == 3) stallRecover3++;
        }
    }
    /** 断网 */
    public static void networkLost() { synchronized (LOCK) { netLost++; } }
    /** 联网后自动重播 */
    public static void networkReplayed() { synchronized (LOCK) { netReplayed++; } }

    /** 输出一行聚合指标到 debug.log（前缀 [METRICS] 便于检索） */
    public static void dump(String tag) { Api.debug(buildDump(tag)); }

    /** 生成聚合指标行 */
    static String buildDump(String tag) {
        synchronized (LOCK) {
            List<Integer> sorted = new ArrayList<>(firstFrameMs);
            Collections.sort(sorted);
            int p50 = percentile(sorted, 50);
            int p95 = percentile(sorted, 95);
            int n = sorted.size();
            // 首源直接出帧占比
            int directRatio = (sourceSwitch + playSuccess) > 0
                    ? (int) (playSuccess * 100L / (playSuccess + sourceSwitch)) : 0;
            return "[METRICS] " + tag
                    + " session=" + ((System.currentTimeMillis() - sessionStart) / 1000) + "s"
                    + " firstFrame_n=" + n + " p50=" + p50 + "ms p95=" + p95 + "ms"
                    + " played=" + playSuccess + " rendered=" + renderedFrames
                    + " timeout=" + firstFrameTimeouts
                    + " srcSwitch=" + sourceSwitch + " chSwitch=" + channelSwitch
                    + " srcFailed=" + sourceFailed + " throttled=" + errorThrottled
                    + " stall=" + stallDetected
                    + " fakeAlive=" + fakeAlive
                    + " stallRec(L1/L2/L3)=" + stallRecover1 + "/" + stallRecover2 + "/" + stallRecover3
                    + " netLost=" + netLost + " netReplay=" + netReplayed
                    + " directRatio=" + directRatio + "%";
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
            playSuccess = 0; renderedFrames = 0; firstFrameTimeouts = 0;
            sourceSwitch = 0; channelSwitch = 0;
            sourceFailed = 0; errorThrottled = 0;
            stallDetected = 0; stallRecover1 = 0; stallRecover2 = 0; stallRecover3 = 0;
            netLost = 0; netReplayed = 0;
            sessionStart = System.currentTimeMillis();
        }
    }
}
