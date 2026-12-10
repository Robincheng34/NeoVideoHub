package com.sourcehub.tv;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 直播换源纯逻辑：操作代次判定与活源选择。无 Android 依赖，便于 JVM 单测。
 *
 * @author AI-Generated
 */
public final class LivePlayLogic {

    private LivePlayLogic() {}

    /**
     * 判断延迟回调是否过期。
     *
     * @param captured 回调发起时记录的代次
     * @param current 当前代次
     * @return 代次一致返回 true
     */
    public static boolean isTokenValid(int captured, int current) {
        return captured == current;
    }

    /**
     * 从记忆源下标出发，环形选出第一个存活的源下标。
     *
     * @param remembered 记忆源下标
     * @param urls 频道源列表
     * @param isDead 死链判定
     * @return 可用源下标；全死或非法入参返回 -1
     */
    public static int firstAliveSource(int remembered, List<String> urls, Predicate<String> isDead) {
        if (urls == null || urls.isEmpty()) return -1;
        int n = urls.size();
        int start = remembered >= 0 && remembered < n ? remembered : 0;
        for (int k = 0; k < n; k++) {
            int idx = (start + k) % n;
            if (!isDead.test(urls.get(idx))) return idx;
        }
        return -1;
    }

    /**
     * URL 是否 HLS（m3u8）流。实测组播 rtp/udp 是卡顿主因，HLS 稳定得多。
     * 判断前去掉 query，避免参数里的 m3u8 字样误判。
     */
    public static boolean isHlsSource(String url) {
        if (url == null) return false;
        String u = url.toLowerCase(java.util.Locale.ROOT);
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        return u.contains(".m3u8");
    }

    /**
     * 选源下标：用户主动记忆的活源优先（尊重手动选择）；否则优先 HLS 活源；
     * 无活 HLS 退回任意活源；全死则返回记忆源下标或 0。
     *
     * @param picked 记忆的源 URL，可为空
     * @param urls 频道源列表（通常已按画质降序）
     * @param isDead 死链判定
     * @return 应选的源下标
     */
    public static int pickSourceIndex(String picked, List<String> urls,
                                      Predicate<String> isDead, Predicate<String> isPreferred) {
        if (urls == null || urls.isEmpty()) return 0;
        int n = urls.size();
        // 1) 用户主动记忆源且未死：最高优先级，尊重手动选择
        if (picked != null) {
            for (int i = 0; i < n; i++) {
                if (picked.equals(urls.get(i))) {
                    if (!isDead.test(urls.get(i))) return i;
                    break;   // 记忆源已死，走优选逻辑
                }
            }
        }
        // 2) 首选协议（HLS）里的第一个活源（urls 已按画质降序，故为最高画质 HLS）
        for (int i = 0; i < n; i++) {
            if (isPreferred.test(urls.get(i)) && !isDead.test(urls.get(i))) return i;
        }
        // 3) 退回任意活源
        for (int i = 0; i < n; i++) {
            if (!isDead.test(urls.get(i))) return i;
        }
        // 4) 全死：返回记忆源下标或 0，交给上层换源/换台兜底
        if (picked != null) {
            for (int i = 0; i < n; i++) if (picked.equals(urls.get(i))) return i;
        }
        return 0;
    }

    /**
     * 从源列表与画质等级中移除指定死源，返回新列表（不修改入参）。
     *
     * @param urls 源列表
     * @param ranks 画质等级列表，可为空
     * @param dead 要剔除的死源集合
     * @return 剔除结果
     */
    public static RemovedSources removeDead(List<String> urls, List<Integer> ranks, Set<String> dead) {
        java.util.List<String> newUrls = new java.util.ArrayList<>();
        java.util.List<Integer> newRanks = new java.util.ArrayList<>();
        int removed = 0;
        for (int i = 0; i < urls.size(); i++) {
            String u = urls.get(i);
            if (u != null && dead.contains(u)) {
                removed++;
                continue;
            }
            newUrls.add(u);
            newRanks.add(ranks != null && i < ranks.size() ? ranks.get(i) : 0);
        }
        return new RemovedSources(newUrls, newRanks, removed);
    }

    /**
     * 判断本次进直播是否可跳过拉源刷新。
     *
     * @param lastSuccessTs 上次成功拉取时间戳，未拉取过传 0
     * @param now 当前时间戳
     * @param cooldownMs 冷却时长
     * @param hasSnapshot 当前是否已有频道快照
     * @return 冷却期内且已有快照返回 true
     */
    public static boolean shouldSkipRefresh(long lastSuccessTs, long now, long cooldownMs,
                                            boolean hasSnapshot) {
        return hasSnapshot && lastSuccessTs > 0 && now - lastSuccessTs < cooldownMs;
    }

    /**
     * 挑一个可播的兜底频道下标：优先离当前最近、未失败且曾起播的频道，其次任意未失败频道。
     *
     * @param keys 频道稳定 key 列表
     * @param currentIdx 当前频道下标，非法时从 0 起
     * @param failed 会话内失败频道 key 集合
     * @param everPlayed 曾成功起播的频道 key 集合
     * @return 兜底频道下标，无可用返回 -1
     */
    public static int pickFallbackIndex(List<String> keys, int currentIdx,
                                        Set<String> failed, Set<String> everPlayed) {
        if (keys == null || keys.isEmpty()) return -1;
        int n = keys.size();
        int start = currentIdx >= 0 && currentIdx < n ? currentIdx : 0;
        for (int k = 1; k <= n; k++) {
            int idx = (start - k + n) % n;
            if (!failed.contains(keys.get(idx)) && everPlayed.contains(keys.get(idx))) return idx;
        }
        for (int k = 1; k <= n; k++) {
            int idx = (start - k + n) % n;
            if (!failed.contains(keys.get(idx))) return idx;
        }
        return -1;
    }

    /**
     * 解析逗号分隔的编码名单配置。
     *
     * @param raw 原始配置串，可为空
     * @param fallback 配置为空时使用的默认串
     * @return 去空的小写集合
     */
    public static Set<String> parseCodecList(String raw, String fallback) {
        Set<String> out = new HashSet<>();
        String src = (raw == null || raw.trim().isEmpty()) ? fallback : raw;
        if (src == null) return out;
        for (String part : src.split(",")) {
            String v = part.trim().toLowerCase();
            if (!v.isEmpty()) out.add(v);
        }
        return out;
    }

    /**
     * 双条件判断选中音轨是否为无声源。
     *
     * @param mime 选中音轨 MIME，可为空
     * @param decoder 本机该 MIME 的解码器名，可为空
     * @param mimeList 无声 MIME 名单（小写）
     * @param decoderList 无声解码器名单（小写）
     * @return 两项同时命中返回 true
     */
    public static boolean isSilentAudio(String mime, String decoder,
                                        Set<String> mimeList, Set<String> decoderList) {
        if (mime == null || decoder == null) return false;
        return mimeList.contains(mime.toLowerCase()) && decoderList.contains(decoder.toLowerCase());
    }

    /** 死源剔除结果 */
    public static final class RemovedSources {
        public final List<String> urls;
        public final List<Integer> ranks;
        public final int removed;

        RemovedSources(List<String> urls, List<Integer> ranks, int removed) {
            this.urls = urls;
            this.ranks = ranks;
            this.removed = removed;
        }
    }
}
