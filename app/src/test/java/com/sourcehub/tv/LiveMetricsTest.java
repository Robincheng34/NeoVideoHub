package com.sourcehub.tv;

import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

/**
 * 直播质量埋点测试。
 *
 * @author AI-Generated
 */
public class LiveMetricsTest {
    @Before
    public void setUp() {
        LiveMetrics.reset();
    }

    @Test
    public void firstFrame_ignoresInvalidMs() {
        LiveMetrics.firstFrame(0);
        LiveMetrics.firstFrame(-1);
        LiveMetrics.firstFrame(60001);
        String line = LiveMetrics.buildDump("t");
        assertTrue(line.contains("firstFrame_n=0"));
        assertTrue(line.contains("p50=0ms p95=0ms"));
    }

    @Test
    public void firstFrame_recordsValidMsAndPercentiles() {
        LiveMetrics.firstFrame(1000);
        LiveMetrics.firstFrame(2000);
        LiveMetrics.firstFrame(3000);
        String line = LiveMetrics.buildDump("t");
        assertTrue(line.contains("firstFrame_n=3"));
        assertTrue(line.contains("p50=2000ms p95=3000ms"));
    }

    @Test
    public void counters_accumulateAndShowInDump() {
        LiveMetrics.rendered();
        LiveMetrics.rendered();
        LiveMetrics.played();
        LiveMetrics.firstFrameTimeout();
        LiveMetrics.switchedSource();
        LiveMetrics.switchedChannel();
        LiveMetrics.sourceFailed();
        LiveMetrics.throttled();
        String line = LiveMetrics.buildDump("tag");
        assertTrue(line.startsWith("[METRICS] tag"));
        assertTrue(line.contains("played=1"));
        assertTrue(line.contains("rendered=2"));
        assertTrue(line.contains("timeout=1"));
        assertTrue(line.contains("srcSwitch=1"));
        assertTrue(line.contains("chSwitch=1"));
        assertTrue(line.contains("srcFailed=1"));
        assertTrue(line.contains("throttled=1"));
        assertTrue(line.contains("directRatio=50%"));
    }

    @Test
    public void directRatio_withoutAnyEvent_isZero() {
        assertTrue(LiveMetrics.buildDump("t").contains("directRatio=0%"));
    }

    @Test
    public void reset_clearsAllCounters() {
        LiveMetrics.firstFrame(1500);
        LiveMetrics.rendered();
        LiveMetrics.played();
        LiveMetrics.firstFrameTimeout();
        LiveMetrics.switchedSource();
        LiveMetrics.reset();
        String line = LiveMetrics.buildDump("after");
        assertTrue(line.contains("firstFrame_n=0"));
        assertTrue(line.contains("played=0"));
        assertTrue(line.contains("rendered=0"));
        assertTrue(line.contains("timeout=0"));
        assertTrue(line.contains("srcSwitch=0"));
        assertTrue(line.contains("directRatio=0%"));
    }

    @Test
    public void dump_withoutContext_doesNotThrow() {
        LiveMetrics.dump("t");
    }
}
