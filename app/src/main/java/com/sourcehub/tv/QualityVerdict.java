package com.sourcehub.tv;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 「实测分辨率」判定与持久化。
 *
 * 根因背景：上游 CMS 采集站大量条目片名带「4K」，实际码流却是 1080p + HDR10
 * （例："怪物史瑞克4K" 实测 2000x1080 / BT.2020 PQ）。只信标题 →
 * 用户在「4K片库」点进去却播到 1080p，感觉被骗，也无法分辨哪些是真的 4K。
 *
 * 本类把「证据」分两级存下来，供片库卡片、详情页、起播前预判共同使用：
 *   M = 真实解码高度（ExoPlayer onVideoSizeChanged 回报，最高权威）
 *   P = m3u8 主清单 RESOLUTION（起播前的清单证据，可被后续 M 覆盖，反之不行）
 * 键按「片名」与「码流地址」双写：片名给片库卡片用，地址精确到具体源，
 * 两者互不污染——同名不同码流的片子不会串味。
 *
 * 设计取舍：不在片库加载时逐个联网探测（会拖慢首屏），改为「播过即记录、越用越准」，
 * 起播时的清单探测作为补充证据。UI 只呈现有证据的结论，无证据一律标「未证实」，
 * 绝不用标题推断出「4K」字样。
 */
public final class QualityVerdict {
    private QualityVerdict() {}

    /** 无证据：既没解码实测，也没清单分辨率 */
    public static final int GRADE_UNKNOWN = -1;
    /** 有证据且实测/清单高度 <2160：标题的 4K 是噱头 */
    public static final int GRADE_NOT_4K = 0;
    /** 有证据且 ≥2160：证实的真 4K */
    public static final int GRADE_4K = 1;

    private static final String PREF = "sourcehub_quality_verdict";

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 片名键：刻意保留「4K」字样（否则真4K条目会与同名 1080p 条目互相污染），仅归一空白与大小写 */
    private static String tkey(String name) {
        if (name == null) return "";
        return name.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
    }

    /** 码流地址键：去掉时效签名 query，保留 host+path，保证同一源可复用 */
    private static String ukey(String url) {
        if (url == null || url.isEmpty()) return "";
        int q = url.indexOf('?');
        String s = q >= 0 ? url.substring(0, q) : url;
        s = s.replaceFirst("(?i)^https?://", "");
        return s.isEmpty() ? "" : s;
    }

    /** 从 playUrlRaw（组$$$、集#、name$url, 混合格式）里取第一条 http 码流地址 */
    public static String firstUrl(String playUrlRaw) {
        if (playUrlRaw == null || playUrlRaw.isEmpty()) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("https?://[^,#$\\s]+").matcher(playUrlRaw);
        return m.find() ? m.group() : "";
    }

    /** 解码实测（最高权威）：片名键 + 地址键双写 */
    public static void recordDecoded(Context ctx, String url, String name, int height) {
        write(ctx, height, 'M', url, name, true);
    }

    /** m3u8 主清单证据：仅在没有更权威的解码实测时写入 */
    public static void recordManifest(Context ctx, String url, String name, int height) {
        write(ctx, height, 'P', url, name, false);
    }

    private static void write(Context ctx, int height, char kind, String url, String name, boolean force) {
        if (ctx == null || height <= 0 || height > 8192) return;
        SharedPreferences sp = p(ctx);
        SharedPreferences.Editor ed = sp.edit();
        boolean touched = false;
        for (String k : new String[]{ukey(url), "t:" + tkey(name)}) {
            if (k == null || k.isEmpty() || k.length() < 3) continue;
            String nv = "" + kind + height;
            String old = sp.getString(k, null);
            if (nv.equals(old)) continue;                     // 同一证据不重复写盘
            // 解码实测(M) 是权威：清单证据(P) 不得覆盖它
            if (!force && old != null && old.charAt(0) == 'M') continue;
            ed.putString(k, nv);
            touched = true;
        }
        if (touched) {
            ed.apply();
            Api.debug("quality verdict: " + tkey(name) + " " + kind + height);
        }
    }

    /** 读最佳证据：优先地址键，其次片名键；返回 {height, 是否解码实测} */
    private static int[] evidence(Context ctx, String url, String name) {
        if (ctx == null) return new int[]{0, 0};
        SharedPreferences sp = p(ctx);
        int[] best = {0, 0};
        String[] keys = {ukey(url), "t:" + tkey(name)};
        for (int i = 0; i < keys.length && best[1] == 0; i++) {
            String v = keys[i] == null || keys[i].isEmpty() ? null : sp.getString(keys[i], null);
            if (v == null || v.length() < 2) continue;
            try {
                int h = Integer.parseInt(v.substring(1));
                boolean decoded = v.charAt(0) == 'M';
                if (h > 0 && (best[0] == 0 || (decoded && best[1] == 0))) {
                    best[0] = h;
                    best[1] = decoded ? 1 : 0;
                }
            } catch (NumberFormatException ignore) { }
        }
        return best;
    }

    /** 分级：GRADE_4K / GRADE_NOT_4K / GRADE_UNKNOWN */
    public static int grade(Context ctx, String url, String name) {
        int[] e = evidence(ctx, url, name);
        if (e[0] <= 0) return GRADE_UNKNOWN;
        return e[0] >= 2160 ? GRADE_4K : GRADE_NOT_4K;
    }

    /** 标题是否「自称 4K」（独立的 4K/2160 标记，排除 24K/2024K 这类数字误匹配） */
    public static boolean claims4K(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(java.util.Locale.ROOT);
        String probe = n.replaceAll("[0-9]4k", "");     // 去掉 24k/2024k 形态
        return probe.contains("4k") || n.contains("2160");
    }

    /**
     * 证据标注文案（供卡片/详情如实呈现）：
     *   真4K / 实测1080P / 清单1080P / ""（无证据）
     */
    public static String label(Context ctx, String url, String name) {
        int[] e = evidence(ctx, url, name);
        if (e[0] <= 0) return "";
        if (e[0] >= 2160) return "真4K";
        return (e[1] == 1 ? "实测" : "清单") + e[0] + "P";
    }

    /** 给「自称4K」条目的诚实副标：真4K / 实测1080P·标4K / 未证实4K */
    public static String honest4KTag(Context ctx, String url, String name) {
        if (!claims4K(name)) return "";
        int g = grade(ctx, url, name);
        if (g == GRADE_UNKNOWN) return "未证实4K";
        String l = label(ctx, url, name);
        return g == GRADE_4K ? "真4K" : l + "·标4K";
    }
}
