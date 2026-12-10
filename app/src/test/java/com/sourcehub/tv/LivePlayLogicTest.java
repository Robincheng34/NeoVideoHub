package com.sourcehub.tv;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 直播换源纯逻辑单元测试。
 *
 * @author AI-Generated
 */
public class LivePlayLogicTest {

    @Test
    public void tokenInvalidatesOnChange() {
        assertTrue(LivePlayLogic.isTokenValid(3, 3));
        assertFalse(LivePlayLogic.isTokenValid(3, 4));
        assertFalse(LivePlayLogic.isTokenValid(0, 1));
    }

    @Test
    public void firstAliveSource_skipsDeadRemembered() {
        Set<String> dead = new HashSet<>(Collections.singletonList("u2"));
        int idx = LivePlayLogic.firstAliveSource(2,
                Arrays.asList("u0", "u1", "u2", "u3"), dead::contains);
        assertEquals(3, idx);
    }

    @Test
    public void firstAliveSource_keepsAliveRemembered() {
        Set<String> dead = new HashSet<>(Collections.singletonList("u0"));
        int idx = LivePlayLogic.firstAliveSource(1,
                Arrays.asList("u0", "u1", "u2"), dead::contains);
        assertEquals(1, idx);
    }

    @Test
    public void firstAliveSource_wrapsAround() {
        Set<String> dead = new HashSet<>(Arrays.asList("u2", "u3"));
        int idx = LivePlayLogic.firstAliveSource(2,
                Arrays.asList("u0", "u1", "u2", "u3"), dead::contains);
        assertEquals(0, idx);
    }

    @Test
    public void firstAliveSource_allDeadReturnsMinusOne() {
        Set<String> dead = new HashSet<>(Arrays.asList("u0", "u1"));
        int idx = LivePlayLogic.firstAliveSource(0,
                Arrays.asList("u0", "u1"), dead::contains);
        assertEquals(-1, idx);
    }

    @Test
    public void firstAliveSource_handlesInvalidInputs() {
        Set<String> dead = Collections.emptySet();
        assertEquals(-1, LivePlayLogic.firstAliveSource(0, null, dead::contains));
        assertEquals(-1, LivePlayLogic.firstAliveSource(0, Collections.emptyList(), dead::contains));
        assertEquals(0, LivePlayLogic.firstAliveSource(-1,
                Arrays.asList("a", "b"), dead::contains));
        assertEquals(0, LivePlayLogic.firstAliveSource(9,
                Arrays.asList("a", "b"), dead::contains));
    }

    @Test
    public void removeDead_keepsRanksAligned() {
        Set<String> dead = new HashSet<>(Collections.singletonList("u1"));
        LivePlayLogic.RemovedSources r = LivePlayLogic.removeDead(
                Arrays.asList("u0", "u1", "u2", "u3"),
                Arrays.asList(4, 3, 2, 1), dead);
        assertEquals(1, r.removed);
        assertEquals(Arrays.asList("u0", "u2", "u3"), r.urls);
        assertEquals(Arrays.asList(4, 2, 1), r.ranks);
    }

    @Test
    public void removeDead_nullRanksUsesZero() {
        Set<String> dead = new HashSet<>(Collections.singletonList("u0"));
        LivePlayLogic.RemovedSources r = LivePlayLogic.removeDead(
                Arrays.asList("u0", "u1"), null, dead);
        assertEquals(1, r.removed);
        assertEquals(Collections.singletonList("u1"), r.urls);
        assertEquals(Collections.singletonList(0), r.ranks);
    }

    @Test
    public void removeDead_noneDeadKeepsAll() {
        Set<String> dead = Collections.emptySet();
        LivePlayLogic.RemovedSources r = LivePlayLogic.removeDead(
                Arrays.asList("u0", "u1"), Arrays.asList(3, 2), dead);
        assertEquals(0, r.removed);
        assertEquals(Arrays.asList("u0", "u1"), r.urls);
        assertEquals(Arrays.asList(3, 2), r.ranks);
    }

    @Test
    public void shouldSkipRefresh_withinCooldownAndHasSnapshot() {
        assertTrue(LivePlayLogic.shouldSkipRefresh(1000, 1000 + 60_000, 300_000, true));
        assertFalse(LivePlayLogic.shouldSkipRefresh(1000, 1000 + 60_000, 300_000, false));
        assertFalse(LivePlayLogic.shouldSkipRefresh(0, 1000, 300_000, true));
        assertFalse(LivePlayLogic.shouldSkipRefresh(1000, 1000 + 400_000, 300_000, true));
    }

    @Test
    public void pickFallbackIndex_prefersNearestPlayedAndNotFailed() {
        java.util.List<String> keys = Arrays.asList("c0", "c1", "c2", "c3", "c4");
        Set<String> failed = new HashSet<>(Arrays.asList("c4", "c3"));
        Set<String> played = new HashSet<>(Arrays.asList("c1", "c2"));
        assertEquals(2, LivePlayLogic.pickFallbackIndex(keys, 4, failed, played));
        assertEquals(2, LivePlayLogic.pickFallbackIndex(keys, 3, failed, played));
        assertEquals(1, LivePlayLogic.pickFallbackIndex(keys, 2, failed, played));
    }

    @Test
    public void pickFallbackIndex_fallsBackToAnyNotFailed() {
        java.util.List<String> keys = Arrays.asList("c0", "c1", "c2");
        Set<String> failed = Collections.emptySet();
        Set<String> played = Collections.emptySet();
        assertEquals(1, LivePlayLogic.pickFallbackIndex(keys, 2, failed, played));
    }

    @Test
    public void pickFallbackIndex_allFailedReturnsMinusOne() {
        java.util.List<String> keys = Arrays.asList("c0", "c1");
        Set<String> failed = new HashSet<>(Arrays.asList("c0", "c1"));
        Set<String> played = new HashSet<>(Arrays.asList("c0", "c1"));
        assertEquals(-1, LivePlayLogic.pickFallbackIndex(keys, 0, failed, played));
        assertEquals(-1, LivePlayLogic.pickFallbackIndex(null, 0, failed, played));
    }

    @Test
    public void parseCodecList_usesFallbackAndNormalizes() {
        Set<String> parsed = LivePlayLogic.parseCodecList(" Audio/MPEG-L2 , C2.MTK.MP3 ", "fallback/x");
        assertTrue(parsed.contains("audio/mpeg-l2"));
        assertTrue(parsed.contains("c2.mtk.mp3"));
        assertEquals(2, parsed.size());
        assertEquals(Collections.singleton("audio/mpeg-l2"),
                LivePlayLogic.parseCodecList("  ", "audio/mpeg-L2"));
        assertEquals(Collections.emptySet(), LivePlayLogic.parseCodecList(null, null));
    }

    @Test
    public void isSilentAudio_requiresBothMimeAndDecoder() {
        Set<String> mimes = Collections.singleton("audio/mpeg-l2");
        Set<String> decoders = Collections.singleton("c2.mtk.mpeg.decoder");
        assertTrue(LivePlayLogic.isSilentAudio("audio/mpeg-L2", "c2.mtk.mpeg.decoder", mimes, decoders));
        assertFalse(LivePlayLogic.isSilentAudio("audio/mpeg-L2", "c2.android.mp3", mimes, decoders));
        assertFalse(LivePlayLogic.isSilentAudio("audio/aac", "c2.mtk.mpeg.decoder", mimes, decoders));
        assertFalse(LivePlayLogic.isSilentAudio(null, "c2.mtk.mpeg.decoder", mimes, decoders));
        assertFalse(LivePlayLogic.isSilentAudio("audio/mpeg-L2", null, mimes, decoders));
    }
}
