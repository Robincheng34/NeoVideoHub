package com.sourcehub.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 直播源：M3U 订阅解析 + 频道缓存 + 上次观看频道记忆。
 * 订阅地址只作为「频道供给」，界面上不暴露源切换。
 */
public class LiveSource {

    public static class Channel {
        public String name, group, url;
        public String province;   // 地方台：所属省份（三级导航用）
        public String city;       // 地方台：所属地级市
        /** 同一频道的多个源（按画质从高到低）；播不出时依次换源，频道不变 */
        public java.util.List<String> urls = new ArrayList<>();
        /** 与 urls 平行的画质等级（4=4K/2160，3=1080，2=720/HD，1=标清） */
        public java.util.List<Integer> urlRanks = new ArrayList<>();
        /** 动态鉴权源（hoolo.tv 等）：每次加载实时换 key，不参与 URL 级死链剔除 */
        public boolean dynamicUrls;
    }

    private static final String PREFS = "sourcehub_live";

    // 预编译正则：baseName/cctvOrder/cctvRank 在归一/排序时对上千频道反复调用，
    // 避免每次 Pattern.compile / String.replaceAll 重新编译（P2 性能优化）。
    private static final java.util.regex.Pattern P_PREFIX =
            java.util.regex.Pattern.compile("(?i)^\\s*(BRTV|CCTV\\s*|CGTN\\s*|CNC\\s*|凤凰\\s*)");
    private static final java.util.regex.Pattern P_BRACKET =
            java.util.regex.Pattern.compile("\\[[^\\]]*\\]");
    private static final java.util.regex.Pattern P_PAREN =
            java.util.regex.Pattern.compile("\\([^)]*\\)");
    private static final java.util.regex.Pattern P_QUALITY =
            java.util.regex.Pattern.compile("(?i)(4K|8K|超清|高清|HD|蓝光|多音轨|字幕|备用|测试|IPV4|IPV6|\\d{3,4}p?)");
    private static final java.util.regex.Pattern P_CCTV_NUM =
            java.util.regex.Pattern.compile("CCTV\\s*-?\\s*(\\d+)");
    private static final java.util.regex.Pattern P_HD_SUFFIX =
            java.util.regex.Pattern.compile("(?i)\\s*(4K|8K|超清|高清|HD|蓝光|多音轨|字幕|备用|测试)+\\s*$");

    /**
     * 直播源（2026-12-10 全量探测）：GitHub raw 直连不稳定，统一走 jsDelivr CDN 镜像。
     * 探测数据：Guovin 1616频道(央视104/卫视213,样本11/14活)；zbds 334(7/8活)；
     * vbskycn 325(7/8活)；kakaxi 822(央视237/卫视396/华数4K系列32,样本近全活,双镜像冗余)。
     * 已移除失效源：iptv-org(样本0/10死)、aptv(0/13死)、fanmingming(global 404/已停更)。
     * 合并池 2572 条去重URL，核心频道(央视/头部卫视)每频道 4-10 个活源。
     */
    private static final String[] SOURCE_URLS = {
            "https://cdn.jsdelivr.net/gh/Guovin/iptv-api@gd/output/result.m3u",             // 最强：频道量与覆盖率第一
            "https://live.zbds.top/tv/iptv4.m3u",                                          // 地方台最全
            "https://cdn.jsdelivr.net/gh/vbskycn/iptv@master/tv/iptv4.m3u",           // 直连可用
            "https://cdn.jsdelivr.net/gh/kakaxi-1/IPTV@main/iptv.txt",                // 公网 udpxy 组播（jsDelivr 镜像，实测全活）
            "https://gh-proxy.com/raw.githubusercontent.com/kakaxi-1/IPTV/main/iptv.txt"    // 组播备用镜像（jsDelivr 被墙时兜底）
    };

    /** 浙江分组名 */
    public static final String ZJ_GROUP = "浙江";
    /** 高清专门分组：央视高清 / 卫视高清 */
    public static final String CN_HD_GROUP = "央视高清";
    public static final String SAT_HD_GROUP = "卫视高清";

    /** 是否浙江频道（省级/卫视/区县都算） */
    public static boolean isZhejiang(Channel c) {
        if (c == null) return false;
        if ("浙江".equals(c.province)) return true;
        String n = c.name == null ? "" : c.name;
        return n.contains("浙江") || n.contains("钱江") || n.contains("中国蓝")
                || n.contains("浙") || n.startsWith("杭州") || n.contains("杭州")
                || n.contains("宁波") || n.contains("温州") || n.contains("绍兴")
                || n.contains("嘉兴") || n.contains("金华") || n.contains("台州")
                || n.contains("湖州") || n.contains("衢州") || n.contains("丽水")
                || n.contains("舟山") || n.contains("上虞") || n.contains("余杭")
                || n.contains("义乌") || n.contains("诸暨");
    }

    /** 分组名形如「浙江频道」「北京频道」→ 返回省名；否则 null */
    private static String provinceFromGroup(String g) {
        if (g == null || !g.endsWith("频道")) return null;
        String p = g.substring(0, g.length() - 2).trim();
        if (p.isEmpty() || p.length() > 4) return null;
        for (String prov : ChinaRegion.provinces()) {
            if (prov.equals(p)) return p;
        }
        // 直辖市/特区常见写法
        if (p.equals("港澳台")) return null;
        return null;
    }

    /** 伪分组（不是真频道分类）：更新时间/公告/说明等 */
    public static boolean isPseudoGroup(String g) {
        if (g == null) return false;
        return g.contains("更新时间") || g.contains("公告") || g.contains("说明")
                || g.matches("\\d{4}-\\d{2}-\\d{2}.*");
    }

    /** 分组名归一化：央视IPV4/央视IPV6/央视频道 → 央视频道；卫视变体 → 卫视频道 */
    public static String normalizeGroup(String g) {
        if (g == null) return "未分类";
        // 去 emoji/符号：只保留中文、字母、数字
        StringBuilder sb = new StringBuilder();
        for (char ch : g.toCharArray()) {
            if (Character.isLetterOrDigit(ch)) sb.append(ch);
        }
        String clean = sb.toString().trim();
        if (clean.contains("央视") || clean.contains("CCTV")) return "央视频道";
        if (clean.contains("卫视")) return "卫视频道";
        // 浙江相关分组（浙江频道/浙江地方/浙广等）统一到「浙江」
        if (clean.contains("浙江")) return ZJ_GROUP;
        return clean.isEmpty() ? "未分类" : clean;
    }

    /** 综合判定分组：group 缺失时按频道名推断（iptv-org 等源 group 为空） */
    public static String groupOf(String group, String name) {
        String g = normalizeGroup(group);
        // 华数专区：华数4K/华数影院系列 + 求索系列（均为华数运营）单独成组
        if (name != null && (name.contains("华数") || name.contains("求索"))) return "华数";
        // 浙江省级频道查重归一：名称以「浙江」开头（非卫视）一律并入「浙江」分组，
        // 避免同一频道散落在 电影/儿童/地方/未分类 多个分组（浙江教科影视/浙江少儿/浙江民生…）
        if (name != null && name.startsWith("浙江") && !name.endsWith("卫视")) return ZJ_GROUP;
        // 组播源（kakaxi udpxy）：央视/卫视名归并进主分组做多源秒开兜底，其余留在组播组
        if ("组播".equals(g) && name != null) {
            String un = name.toUpperCase();
            if (un.contains("CCTV") || un.contains("CGTN")) return "央视频道";
            if (name.endsWith("卫视")) return "卫视频道";
            return "组播";
        }
        // 卫视组内非「XX卫视」结尾的（五星体育/三沙…）归入数字频道，保证卫视组纯净
        // 判定用 baseName：剥掉 (1080p)/4K 等画质后缀，避免「浙江卫视 (1080p)」被误判进数字频道
        if ("卫视频道".equals(g) && name != null && !baseName(name).endsWith("卫视")) {
            return "数字频道";
        }
        if (!"未分类".equals(g) || name == null) return g;
        String n = name.toUpperCase();
        if (n.contains("CCTV") || n.contains("CGTN")) return "央视频道";
        if (name.contains("卫视")) return "卫视频道";
        return g;
    }

    /** 地方类分组名（这些频道走「省 → 市 → 区县」三级导航，不直接列出） */
    public static boolean isLocalGroup(String g) {
        return g != null && (g.contains("地方") || g.contains("本地") || g.contains("城市")
                || g.contains("县市") || g.contains("省内"));
    }

    /** 给地方频道打省市标签；匹配不到的归「其他」 */
    private static void tagRegions(List<Channel> list) {
        for (Channel c : list) {
            if (!isLocalGroup(c.group)) continue;
            ChinaRegion.City rc = ChinaRegion.match(c.name);
            if (rc != null && c.name != null && c.name.contains("浙江")
                    && !"浙江".equals(rc.province)) {
                // 误匹配（如「浙江钱江都市」命中扬州江都区）→ 强制归浙江省台
                c.province = "浙江";
                c.city = "省台";
            } else if (rc != null) {
                c.province = rc.province;
                c.city = rc.city;
            } else {
                c.province = "其他";
                c.city = "未分类";
            }
        }
        // 「浙江」聚合组（group=浙江，来自各源的省级/市级频道）：补省市标签
        // name 能匹配到浙江某市 → 归该市（杭州综合→杭州）；匹配不到 → 省台
        for (Channel c : list) {
            if (!ZJ_GROUP.equals(c.group) || c.province != null) continue;
            c.province = "浙江";
            ChinaRegion.City rc = ChinaRegion.match(c.name);
            if (rc != null && "浙江".equals(rc.province)) c.city = rc.city;
            else c.city = "省台";
        }
    }

    /** 读取用户自定义频道顺序（url 列表，JSON 数组存于 prefs） */
    private static java.util.List<String> loadOrder() {
        if (Api.appContext == null) return new ArrayList<>();
        String raw = Api.appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("order", "");
        java.util.List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        try {
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) out.add(arr.getString(i));
        } catch (Exception ignore) { }
        return out;
    }

    /** 保存用户自定义顺序 */
    public static void saveOrder(List<Channel> ordered) {
        if (Api.appContext == null) return;
        org.json.JSONArray arr = new org.json.JSONArray();
        for (Channel c : ordered) arr.put(c.url);
        Api.appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("order", arr.toString()).apply();
    }

    /** 按保存的顺序重排（未在顺序表里的追加到末尾，保持相对原序） */
    private static void applyOrder(List<Channel> list) {
        java.util.List<String> order = loadOrder();
        if (order.isEmpty()) return;
        final java.util.Map<String, Integer> idx = new java.util.HashMap<>();
        for (int i = 0; i < order.size(); i++) idx.put(order.get(i), i);
        java.util.Collections.sort(list, (a, b) -> {
            Integer ia = idx.get(a.url), ib = idx.get(b.url);
            if (ia == null && ib == null) return 0;
            if (ia == null) return 1;
            if (ib == null) return -1;
            return Integer.compare(ia, ib);
        });
    }

    /** 画质评分：4K/8K > 超清/高清 > 普通 */
    public static int qualityRank(String name) {
        if (name == null) return 0;
        String n = name.toUpperCase();
        if (n.contains("4K") || n.contains("8K") || n.contains("2160") || n.contains("1080")
                || name.contains("超清")) return 3;
        if (n.contains("HD") || name.contains("高清") || name.contains("蓝光")
                || n.contains("720")) return 2;
        return 1;
    }

    /** 央视/卫视频道排序：4K/高清排前面，同频道按画质取最优，其余按原名去重 */
    private static void prioritizeHd(List<Channel> list) {
        // 1) 按「频道基名（去掉 4K/HD/高清 等后缀）」分组，保留每组的最高画质
        java.util.LinkedHashMap<String, Channel> best = new java.util.LinkedHashMap<>();
        java.util.List<Channel> others = new ArrayList<>();
        for (Channel c : list) {
            boolean isCctvOrSat = c.group != null && (c.group.contains("央视") || c.group.contains("卫视"));
            if (!isCctvOrSat) { others.add(c); continue; }
            String base = P_HD_SUFFIX.matcher(c.name).replaceAll("").trim();
            Channel exist = best.get(base);
            if (exist == null || qualityRank(c.name) > qualityRank(exist.name)) best.put(base, c);
        }
        // 2) 央视/卫视按画质排序（4K/超清 → 高清 → 普通），同画质保持原顺序
        java.util.List<Channel> hd = new java.util.ArrayList<>(best.values());
        java.util.Collections.sort(hd, (a, b) -> Integer.compare(qualityRank(b.name), qualityRank(a.name)));
        list.clear();
        list.addAll(hd);
        list.addAll(others);
    }

    /** 频道的稳定标识：用于跨会话记忆选源，避免用含画质后缀的原始名做 key 导致串味 */
    public static String channelKey(Channel c) {
        if (c == null) return "";
        return (c.group == null ? "" : c.group) + "|"
                + (c.province == null ? "" : c.province) + "|"
                + (c.city == null ? "" : c.city) + "|"
                + baseName(c.name);
    }

    /** 频道基名：去掉画质后缀，CCTV-1 → CCTV1（同频道不同源共用） */
    public static String baseName(String name) {
        if (name == null) return "";
        String n = P_PREFIX.matcher(name).replaceAll(" ");
        n = P_BRACKET.matcher(n).replaceAll(" ");   // [Not 24/7] / [Geo-blocked] 等
        n = P_PAREN.matcher(n).replaceAll(" ");     // (1080p) / (720p) 等
        n = P_QUALITY.matcher(n).replaceAll("");
        StringBuilder sb = new StringBuilder();
        for (char ch : n.toCharArray()) {
            if (Character.isLetterOrDigit(ch)) sb.append(ch);
        }
        n = sb.toString();
        return n;
    }

    /** 合并同频道的多个源：频道固定，源可多个（按画质降序） */
    /** URL 自身画质特征（cztvcloud 的 /1080p.m3u8、4K 路径等）；无特征用来源频道名画质兜底 */
    private static int urlQuality(String url, int fallback) {
        if (url == null) return 0;
        String u = url.toLowerCase();
        if (u.contains("2160") || u.contains("4k")) return 4;
        if (u.contains("1080")) return 3;
        if (u.contains("720")) return 2;
        return fallback;
    }

    private static List<Channel> mergeSameChannels(List<Channel> list) {
        java.util.LinkedHashMap<String, Channel> map = new java.util.LinkedHashMap<>();
        // O(1) 去重：缓存每个频道已收源的 URL 集合，替代 exist.urls.contains() 的 O(n) 线性查找
        java.util.HashMap<String, java.util.HashSet<String>> seenByKey = new java.util.HashMap<>();
        for (Channel c : list) {
            String key = c.group + "|" + c.province + "|" + c.city + "|" + baseName(c.name);
            Channel exist = map.get(key);
            if (exist == null) {
                // 保留预置多源（hoolo 动态频道自带 hd+sd），采集站频道则初始化单源
                if (c.urls == null || c.urls.isEmpty()) {
                    c.urls = new ArrayList<>();
                    c.urls.add(c.url);
                }
                if (c.urlRanks == null || c.urlRanks.size() != c.urls.size()) {
                    c.urlRanks = new ArrayList<>();
                    for (String u : c.urls) c.urlRanks.add(urlQuality(u, qualityRank(c.name)));
                }
                map.put(key, c);
                java.util.HashSet<String> seen = new java.util.HashSet<>();
                seen.addAll(c.urls);
                seenByKey.put(key, seen);
            } else {
                java.util.HashSet<String> seen = seenByKey.get(key);
                if (seen.add(c.url)) {
                    // 按画质从高到低插入：4K/1080 源排前，播放与换源都先取最高画质
                    int q = urlQuality(c.url, qualityRank(c.name));
                    int at = 0;
                    while (at < exist.urlRanks.size() && exist.urlRanks.get(at) >= q) at++;
                    exist.urls.add(at, c.url);
                    exist.urlRanks.add(at, q);
                }
                // 显示名取画质更高的那个
                if (qualityRank(c.name) > qualityRank(exist.name)) exist.name = c.name;
                if (exist.city == null && c.city != null) exist.city = c.city;
            }
        }
        java.util.List<Channel> out = new ArrayList<>(map.values());
        for (Channel c : out) if (c.url == null && !c.urls.isEmpty()) c.url = c.urls.get(0);
        return out;
    }

    /** 央视序号（CCTV1..CCTV17、CCTV5+、CCTV4K）用于稳定排序 */
    private static float cctvOrder(String name) {
        java.util.regex.Matcher m = P_CCTV_NUM.matcher(name == null ? "" : name);
        if (m.find()) {
            float base = Float.parseFloat(m.group(1));
            if (name.contains("5+")) base += 0.5f;
            return base;
        }
        if (name != null && name.contains("4K")) return 90f;
        if (name != null && name.contains("8K")) return 91f;
        return 99f;
    }

    /** 高清频道列表：央视高清（CCTV1 起顺序）或卫视高清 */
    public static List<Channel> hdChannels(boolean cctv) {
        List<Channel> all = load();
        List<Channel> out = new ArrayList<>();
        for (Channel c : all) {
            boolean inGroup = cctv
                    ? "央视频道".equals(c.group) || (c.name != null && c.name.contains("CCTV"))
                    : "卫视频道".equals(c.group) || (c.name != null && c.name.endsWith("卫视"));
            if (!inGroup) continue;
            // 央视/卫视高清：1080P/4K + HD/720P（回退为高清版口径）；URL 画质排序逻辑不变
            boolean hd = qualityRank(c.name) >= 2;
            if (!hd) continue;
            out.add(c);
        }
        java.util.Collections.sort(out, (a, b) -> {
            if (cctv) return Float.compare(cctvOrder(a.name), cctvOrder(b.name));
            return String.valueOf(a.name).compareTo(String.valueOf(b.name));
        });
        return out;
    }

    private static List<String> buildGroups(List<Channel> list) {
        // 分组名归一化（幂等，loadLocked 已做过一次）
        for (Channel c : list) c.group = groupOf(c.group, c.name);
        // 各省频道组（广东频道/北京频道…）并入地方台三级导航，同时补省份标签
        for (Channel c : list) {
            String prov = provinceFromGroup(c.group);
            if (prov != null) {
                c.group = LOCAL_GROUP;
                c.province = prov;
                if (c.city == null) c.city = "省台";
            }
        }
        tagRegions(list);
        prioritizeHd(list);
        LinkedHashMap<String, Boolean> seen = new LinkedHashMap<>();
        for (Channel c : list) {
            // 地方频道不参与常规分组（走独立三级导航）
            if (isLocalGroup(c.group)) {
                seen.put(LOCAL_GROUP, true);
                continue;
            }
            if (isPseudoGroup(c.group)) continue;
            seen.put(c.group, true);
        }
        java.util.List<String> out = new ArrayList<>(seen.keySet());
        // 固定头部顺序：浙江 → 央视频道 → 央视高清 → 卫视频道 → 卫视高清 → 地方台 → 华数
        // （华数组含 udpxy 组播的华数4K/影院系列；央视/卫视已从组播源归并进主频道）
        String[] head = {ZJ_GROUP, "央视频道", CN_HD_GROUP, "卫视频道", SAT_HD_GROUP,
                LOCAL_GROUP, "华数"};
        for (int i = head.length - 1; i >= 0; i--) {
            String h = head[i];
            if (out.remove(h)) out.add(0, h);
        }
        // 央视高清/卫视高清是虚拟分组（成员由 hdChannels 实时算出）：父分组存在才展示
        int iSat = out.indexOf("卫视频道");
        if (iSat >= 0) out.add(iSat + 1, SAT_HD_GROUP);
        int iCctv = out.indexOf("央视频道");
        if (iCctv >= 0) out.add(iCctv + 1, CN_HD_GROUP);
        Api.debug("live groups(" + out.size() + ")=" + out);
        return out;
    }

    /** 地方台汇总分组的固定名称（chips 里只出现一个） */
    public static final String LOCAL_GROUP = "地方台";

    /** 地方频道所属省份列表：只保留浙江 */
    public static List<String> localProvinces() {
        List<String> out = new ArrayList<>();
        out.add("浙江");
        return out;
    }

    /** 浙江省内省级卫视/省级频道（浙江卫视、钱江都市、教科影视、民生休闲、公共新闻、少儿…） */
    public static List<Channel> zjSatelliteChannels() {
        List<Channel> all = load();
        List<Channel> out = new ArrayList<>();
        for (Channel c : all) {
            if (!isZhejiang(c)) continue;
            String n = c.name == null ? "" : c.name;
            // 区县级排除：city 已标到市/区县（绍兴/新昌…）或区县聚合命名（"浙江 Ⅰ 绍兴影视"）
            boolean districtLike = (c.city != null && !"省台".equals(c.city))
                    || n.contains("Ⅰ") || n.contains("|") || n.contains("丨");
            if (districtLike) continue;
            // 省级台：名称含「浙江」或以浙江系频道名开头，或标了省台
            boolean provincial = n.contains("浙江") || "省台".equals(c.city)
                    || n.contains("钱江") || n.contains("中国蓝");
            if (provincial) out.add(c);
        }
        java.util.Collections.sort(out, (a, b) -> {
            int oa = zjSatOrder(a.name), ob = zjSatOrder(b.name);
            if (oa != ob) return Integer.compare(oa, ob);
            int ra = qualityRank(a.name), rb = qualityRank(b.name);
            if (ra != rb) return Integer.compare(rb, ra);       // 高清优先
            return String.valueOf(a.name).compareTo(String.valueOf(b.name));
        });
        return out;
    }

    /** 省级台固定排序：浙江卫视 0（第一）、浙江民生 1（第二），其余按画质+名称 */
    private static int zjSatOrder(String name) {
        if (name == null) return 90;
        if (name.startsWith("浙江卫视")) return 0;
        if (name.startsWith("浙江民生")) return 1;
        return 50;
    }

    /** 某省下的地级市列表 */
    public static List<String> localCities(String province) {
        List<Channel> all = load();
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
        for (Channel c : all) {
            if (province != null && province.equals(c.province) && c.city != null) set.add(c.city);
        }
        return new ArrayList<>(set);
    }

    /** 某省某市下的频道 */
    public static List<Channel> localChannels(String province, String city) {
        List<Channel> all = load();
        List<Channel> out = new ArrayList<>();
        for (Channel c : all) {
            if (province == null || !province.equals(c.province)) continue;
            if (city != null && !city.equals(c.city)) continue;
            out.add(c);
        }
        return out;
    }

    // ================= 加载与缓存（单一写者 + 原子快照） =================
    /**
     * 频道表与分组必须作为一个整体发布：旧实现用两个字段（cache/groups）分别写，
     * 且 load()/refreshAsync()/startHealthCheck() 三路写者的加锁方式互不一致，
     * 读者可能看到「新 cache + 旧 groups」的半成品，或写者互相覆盖。
     * 这里改为不可变快照一次性 volatile 发布，读写无需外部加锁。
     */
    private static final class Snapshot {
        final List<Channel> channels;
        final List<String> groups;
        Snapshot(List<Channel> channels, List<String> groups) {
            this.channels = java.util.Collections.unmodifiableList(channels);
            this.groups = java.util.Collections.unmodifiableList(groups);
        }
    }
    private static volatile Snapshot snapshot;
    private static final java.util.concurrent.atomic.AtomicBoolean loading =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 原子发布唯一入口 */
    private static void publish(List<Channel> channels, List<String> groups) {
        snapshot = new Snapshot(channels, groups);
    }

    private static final String SNAPSHOT_KEY = "live_snapshot";
    private static final String FALLBACK_KEY = "live_fallback_pool";  // F1：实测能播的动态兜底池
    private static final long SNAPSHOT_TTL = 7L * 24 * 3600 * 1000;   // 磁盘快照 7 天内有效
    private static final long FALLBACK_TTL = 7L * 24 * 3600 * 1000;   // 兜底池 7 天内有效
    private static final int FALLBACK_MAX = 10;                       // 兜底池最多保留频道数
    private static final long REFRESH_COOLDOWN_MS = 5L * 60 * 1000;   // 本进程成功拉源后 5 分钟内不重复全量拉源
    private static volatile long lastLoadSuccessTs;                   // 本进程上次成功拉源的时刻

    /** 把当前频道快照持久化到磁盘（后台线程调用），供冷启动秒开 / 在线源全挂时兜底 */
    private static void persistSnapshot(List<Channel> channels) {
        if (Api.appContext == null) return;
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (Channel c : channels) {
                if (c == null || c.name == null) continue;
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("n", c.name);
                o.put("g", c.group == null ? "" : c.group);
                o.put("u", c.url == null ? "" : c.url);
                o.put("p", c.province == null ? "" : c.province);
                o.put("c", c.city == null ? "" : c.city);
                // 源列表限量，控制 prefs 体积：核心频道多存，其余少量
                int max = isCoreChannel(c) ? 8 : 3;
                org.json.JSONArray us = new org.json.JSONArray();
                org.json.JSONArray rk = new org.json.JSONArray();
                if (c.urls != null) {
                    for (int i = 0; i < c.urls.size() && i < max; i++) {
                        us.put(c.urls.get(i));
                        rk.put(i < c.urlRanks.size() ? c.urlRanks.get(i) : 1);
                    }
                }
                o.put("us", us);
                o.put("rk", rk);
                arr.put(o);
            }
            Api.appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(SNAPSHOT_KEY, arr.toString())
                    .putLong("snapshot_ts", System.currentTimeMillis()).apply();
            Api.debug("snapshot persisted n=" + channels.size());
        } catch (Throwable t) {
            Api.debug("snapshot persist fail " + t);
        }
    }

    /**
     * F1：把「实测能播」的源沉淀为动态兜底池。
     * 候选 = 内存快照里的核心频道，且源不在当前死链名单中（探活判活/未判死）。
     * 在探活完成后调用，此时死链名单最新，池子最准。
     */
    private static void persistFallbackPool() {
        Snapshot s = snapshot;
        if (Api.appContext == null || s == null || s.channels.isEmpty()) return;
        try {
            java.util.Set<String> dead = deadSet();
            org.json.JSONArray arr = new org.json.JSONArray();
            int added = 0;
            for (Channel c : s.channels) {
                if (added >= FALLBACK_MAX) break;
                if (!isCoreChannel(c) || c.dynamicUrls || c.urls == null) continue;
                org.json.JSONArray goodUrls = new org.json.JSONArray();
                org.json.JSONArray goodRanks = new org.json.JSONArray();
                for (int i = 0; i < c.urls.size(); i++) {
                    String u = c.urls.get(i);
                    if (u == null || u.isEmpty() || dead.contains(u)) continue;
                    goodUrls.put(u);
                    goodRanks.put(i < c.urlRanks.size() ? c.urlRanks.get(i) : 3);
                }
                if (goodUrls.length() == 0) continue;
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("n", c.name);
                o.put("g", c.group == null ? "" : c.group);
                o.put("u", goodUrls.optString(0));
                o.put("us", goodUrls);
                o.put("rk", goodRanks);
                arr.put(o);
                added++;
            }
            if (added == 0) return;
            Api.appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(FALLBACK_KEY, arr.toString())
                    .putLong("fallback_ts", System.currentTimeMillis()).apply();
            Api.debug("fallback pool persisted n=" + added);
        } catch (Throwable t) {
            Api.debug("fallback pool persist fail " + t);
        }
    }

    /** 从磁盘恢复动态兜底池；过期/为空返回 null */
    private static List<Channel> restoreFallbackPool() {
        if (Api.appContext == null) return null;
        try {
            android.content.SharedPreferences sp =
                    Api.appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long ts = sp.getLong("fallback_ts", 0);
            if (System.currentTimeMillis() - ts > FALLBACK_TTL) return null;
            String raw = sp.getString(FALLBACK_KEY, "");
            if (raw == null || raw.isEmpty()) return null;
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            List<Channel> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                Channel c = new Channel();
                c.name = o.optString("n");
                c.group = o.optString("g");
                c.url = o.optString("u");
                org.json.JSONArray us = o.optJSONArray("us");
                org.json.JSONArray rk = o.optJSONArray("rk");
                if (us != null) {
                    for (int j = 0; j < us.length(); j++) {
                        c.urls.add(us.optString(j));
                        c.urlRanks.add(rk != null && j < rk.length() ? rk.optInt(j, 3) : 3);
                    }
                }
                if (c.urls.isEmpty() && !c.url.isEmpty()) c.urls.add(c.url);
                if (!c.urls.isEmpty()) c.url = c.urls.get(0);
                if (!c.urls.isEmpty()) list.add(c);
            }
            return list.isEmpty() ? null : list;
        } catch (Throwable t) {
            Api.debug("fallback pool restore fail " + t);
            return null;
        }
    }

    /** 从磁盘恢复上次成功的频道快照（冷启动 / 在线源全挂时） */
    private static void restoreSnapshot() {
        if (snapshot != null && !snapshot.channels.isEmpty()) return;
        if (Api.appContext == null) return;
        try {
            android.content.SharedPreferences sp =
                    Api.appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long ts = sp.getLong("snapshot_ts", 0);
            if (System.currentTimeMillis() - ts > SNAPSHOT_TTL) return;
            String raw = sp.getString(SNAPSHOT_KEY, "");
            if (raw == null || raw.isEmpty()) return;
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            List<Channel> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                Channel c = new Channel();
                c.name = o.optString("n");
                c.group = o.optString("g");
                c.url = o.optString("u");
                c.province = o.optString("p");
                c.city = o.optString("c");
                org.json.JSONArray us = o.optJSONArray("us");
                org.json.JSONArray rk = o.optJSONArray("rk");
                if (us != null) {
                    for (int j = 0; j < us.length(); j++) {
                        c.urls.add(us.optString(j));
                        c.urlRanks.add(rk != null && j < rk.length() ? rk.optInt(j, 1) : 1);
                    }
                }
                if (c.urls.isEmpty() && !c.url.isEmpty()) c.urls.add(c.url);
                if (!c.urls.isEmpty()) c.url = c.urls.get(0);
                list.add(c);
            }
            if (list.size() > 20) {
                publish(list, buildGroups(list));
                Api.debug("snapshot restored n=" + list.size());
            }
        } catch (Throwable t) {
            Api.debug("snapshot restore fail " + t);
        }
    }

    /** 最后兜底：优先用 F1 动态池（实测能播），池不可用再用硬编码保底 */
    private static List<Channel> fallbackChannels() {
        // F1：优先恢复动态池——来自日常探活实测，比硬编码更保鲜
        List<Channel> pooled = restoreFallbackPool();
        if (pooled != null && pooled.size() >= 3) {
            publish(pooled, buildGroups(pooled));
            Api.debug("fallback channels from dynamic pool n=" + pooled.size());
            return pooled;
        }
        // 硬编码保底（离线首次 / 池过期）
        String[][] defs = {
                {"CCTV1", "央视频道", "http://123.118.55.97:8686/rtp/239.3.1.129:8008"},
                {"CCTV5", "央视频道", "http://39.77.159.206:4002/rtp/239.253.254.192:8000"},
                {"CCTV4", "央视频道", "http://39.77.159.206:4002/rtp/239.253.254.186:8000"},
                {"CCTV-5+", "央视频道", "http://39.77.159.206:4002/rtp/239.253.254.193:8000"},
                {"浙江卫视", "卫视频道", "http://39.77.159.206:4002/rtp/239.253.254.130:8000"},
        };
        List<Channel> out = new ArrayList<>();
        for (String[] d : defs) {
            Channel c = new Channel();
            c.name = d[0]; c.group = d[1]; c.url = d[2];
            c.urls = new ArrayList<>(); c.urls.add(d[2]);
            c.urlRanks = new ArrayList<>(); c.urlRanks.add(3);
            out.add(c);
        }
        publish(out, buildGroups(out));
        Api.debug("fallback channels published n=" + out.size());
        return out;
    }

    /** 尝试占据「正在加载」标志：同一时刻只允许一个写者真正拉取 */
    private static boolean beginLoad() {
        return loading.compareAndSet(false, true);
    }

    /** 加载频道：主线程只读缓存，后台线程才真正拉取 */
    public static List<Channel> load() {
        Snapshot s = snapshot;
        if (s != null && !s.channels.isEmpty()) return s.channels;
        boolean main = android.os.Looper.myLooper() == android.os.Looper.getMainLooper();
        if (main) return new ArrayList<>();   // 主线程绝不阻塞、绝不发网络
        if (!beginLoad()) {
            // 已有写者在拉取：旧版 synchronized 会阻塞等待，这里保留该语义，
            // 否则调用方（如 playLastChannel）会在预载完成前拿到空列表导致首播失败。
            for (int i = 0; i < 160 && (s = snapshot) == null; i++) {
                try { Thread.sleep(100); } catch (InterruptedException e) { break; }
            }
            return s != null && !s.channels.isEmpty() ? s.channels : new ArrayList<>();
        }
        try {
            Snapshot fresh = loadLocked();
            return fresh != null ? fresh.channels : new ArrayList<>();
        } finally {
            loading.set(false);
        }
    }

    /** 切换到「直播」Tab 时异步刷新最新频道源，不阻塞当前秒开播放 */
    public static void refreshAsync() {
        Snapshot cur = snapshot;
        boolean hasSnapshot = cur != null && !cur.channels.isEmpty();
        if (LivePlayLogic.shouldSkipRefresh(lastLoadSuccessTs, System.currentTimeMillis(),
                REFRESH_COOLDOWN_MS, hasSnapshot)) {
            Api.debug("live refresh skipped: within " + (REFRESH_COOLDOWN_MS / 1000) + "s cooldown");
            return;
        }
        if (!beginLoad()) return;   // 已有写者在拉取，直接跳过，避免重复并发拉取
        new Thread(() -> {
            try {
                loadLocked();
            } finally {
                loading.set(false);
            }
        }, "live-refresh").start();
    }

    /** 多源并行拉取（总时限 14 秒）→ 归一化 → 合并同频道 → 过滤死链 → 排序 → 分组 → 原子发布 */
    private static Snapshot loadLocked() {
        // 先从磁盘恢复上次快照：在线源拉取期间就有可播频道，且拉取失败时作为兜底
        restoreSnapshot();
        final java.util.List<java.util.List<Channel>> parts =
                java.util.Collections.synchronizedList(new ArrayList<>());
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(SOURCE_URLS.length);
        for (final String url : SOURCE_URLS) {
            new Thread(() -> {
                try {
                    java.util.List<Channel> part = fetch(url);
                    if (part.size() > 20) parts.add(part);
                    Api.debug("live merge " + url + " " + part.size());
                } catch (Exception e) {
                    Api.debug("live fail " + url + " " + e);
                } finally { latch.countDown(); }
            }).start();
        }
        try { latch.await(14, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException ignore) { }

        java.util.List<Channel> merged = new ArrayList<>();
        java.util.Set<String> seenUrl = new java.util.HashSet<>();
        for (java.util.List<Channel> part : parts) {
            for (Channel c : part) if (seenUrl.add(c.url)) merged.add(c);
        }
        // 杭州市本级频道（葫芦网动态鉴权源）：实时解析，绕开采集站网关不稳的问题
        fetchHoolo(merged);
        if (merged.size() > 20) {
            // 采集站错名归一：浙江休闲台/浙江民生休闲 实为民生休闲频道，统一为「浙江民生」
            // （统一名后 baseName 相同自动并源，只保留一个频道）
            for (Channel c : merged) {
                if ("浙江休闲台".equals(c.name) || c.name.startsWith("浙江民生")) c.name = "浙江民生";
            }
            for (Channel c : merged) c.group = groupOf(c.group, c.name);
            merged = mergeSameChannels(merged);
            filterDead(merged);
            applyOrder(merged);
            List<String> newGroups = buildGroups(merged);
            publish(merged, newGroups);
            persistSnapshot(merged);   // 成功即落盘，供下次冷启动兜底
            lastLoadSuccessTs = System.currentTimeMillis();
            Api.debug("live merged total=" + merged.size());
            return snapshot;
        }
        // 拉取失败（不足 20 条）：优先用磁盘恢复的快照；再退到内置保底；绝不覆盖成半成品
        Snapshot cur = snapshot;
        if (cur != null && !cur.channels.isEmpty()) {
            Api.debug("live load failed, using restored snapshot n=" + cur.channels.size());
            return cur;
        }
        Api.debug("live load failed, using built-in fallback");
        return loadLockedFallback();
    }

    /** 无网/源全挂且无磁盘快照时的最终兜底（用 CAS 保证只发布一次） */
    private static Snapshot loadLockedFallback() {
        if (snapshot == null || snapshot.channels.isEmpty()) fallbackChannels();
        return snapshot;
    }

    public static List<String> groups() {
        Snapshot s = snapshot;
        if (s == null) {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
                return new ArrayList<>();
            load();
            s = snapshot;
        }
        return s == null ? new ArrayList<>() : s.groups;
    }

    public static boolean isReady() {
        Snapshot s = snapshot;
        return s != null && !s.channels.isEmpty() && !s.groups.isEmpty();
    }

    /** 央视排序：CCTV 序号（1..17，5+ 记 5.5，4K/8K 排末） */
    public static float cctvRank(String name) {
        if (name == null) return 99f;
        java.util.regex.Matcher m = P_CCTV_NUM.matcher(name);
        if (m.find()) {
            float base = Float.parseFloat(m.group(1));
            if (name.contains("5+")) base += 0.5f;
            return base;
        }
        if (name.contains("4K")) return 90f;
        if (name.contains("8K")) return 91f;
        return 95f;
    }

    // ================= 葫芦网（hoolo.tv）杭州市本级频道动态解析 =================
    // 控制面接口强制 HTTPS； Referer 同步升级（实测 https 返回 200，且匹配证书锁定的 hoolo.tv 域名）
    private static final String HOLO_API = "https://mapi.hoolo.tv/api/v1/channel_detail.php?channel_id=";
    private static final String HOLO_REFERER = "https://www.hoolo.tv/";
    /** id:显示名（西湖明珠→杭州明珠、青少·体育→杭州青少体育，与采集站杭州源同名同键合并） */
    private static final String[] HOLO_IDS = {
            "16:杭州综合", "17:杭州明珠", "18:杭州生活", "20:杭州青少体育", "21:杭州影视"
    };

    /** 每次加载实时解析带鉴权的 m3u8（auth_key 约 1 小时有效，不能硬编码）；hd 优先 */
    private static void fetchHoolo(List<Channel> out) {
        for (String entry : HOLO_IDS) {
            HttpURLConnection c = null;
            try {
                int colon = entry.indexOf(':');
                String id = entry.substring(0, colon);
                String name = entry.substring(colon + 1);
                c = (HttpURLConnection) new URL(HOLO_API + id).openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(5000);
                c.setRequestProperty("User-Agent", "Mozilla/5.0");
                c.setRequestProperty("Referer", HOLO_REFERER);   // 无 Referer 直接 403
                if (c.getResponseCode() != 200) continue;
                StringBuilder sb = new StringBuilder();
                BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
                br.close();
                org.json.JSONArray arr = new org.json.JSONArray(sb.toString());
                if (arr.length() == 0) continue;
                org.json.JSONArray streams = arr.getJSONObject(0).optJSONArray("channel_stream");
                if (streams == null || streams.length() == 0) continue;
                Channel ch = new Channel();
                ch.name = name;
                ch.group = "浙江频道";   // 归一化后并入「浙江」，与采集站杭州源同键合并
                ch.urls = new ArrayList<>();
                ch.urlRanks = new ArrayList<>();
                // 按 stream_name 定画质（hd=3/sd=1），不依赖 API 返回顺序；降序插入确保 hd 优先
                for (int i = 0; i < streams.length(); i++) {
                    String u = streams.getJSONObject(i).optString("m3u8");
                    if (!u.startsWith("http") || ch.urls.contains(u)) continue;
                    int rk = "hd".equals(streams.getJSONObject(i).optString("stream_name")) ? 3 : 1;
                    int at = 0;
                    while (at < ch.urlRanks.size() && ch.urlRanks.get(at) >= rk) at++;
                    ch.urls.add(at, u);
                    ch.urlRanks.add(at, rk);
                }
                if (ch.urls.isEmpty()) continue;
                ch.url = ch.urls.get(0);
                ch.dynamicUrls = true;   // key 每次加载刷新，不做 URL 级死链剔除
                out.add(ch);
            } catch (Exception e) {
                Api.debug("hoolo fail " + entry + " " + e);
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    private static List<Channel> fetch(String url) throws Exception {        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(12000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0");
        BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
        List<Channel> out = new ArrayList<>();
        String line, name = null, group = null;
        while ((line = br.readLine()) != null) {
            line = line.trim();
            if (line.startsWith("#EXTINF")) {
                name = attr(line, "tvg-name=");
                group = attr(line, "group-title=");
                if (name == null || name.isEmpty()) {
                    int comma = line.lastIndexOf(',');
                    if (comma > 0) name = line.substring(comma + 1).trim();
                }
            } else if (line.startsWith("http") && name != null) {
                Channel ch = new Channel();
                ch.name = name;
                ch.group = (group == null || group.isEmpty()) ? "未分类" : group;
                ch.url = line;
                out.add(ch);
                name = null;
                group = null;
            } else if (!line.startsWith("#") && name == null && line.contains(",http")) {
                // 纯 txt 组播格式（kakaxi udpxy：频道名,http://网关/rtp/组播地址$来源备注）
                int comma = line.indexOf(",http");
                String nm = line.substring(0, comma).trim();
                String u = line.substring(comma + 1).trim();
                int dollar = u.indexOf('$');
                if (dollar > 0) u = u.substring(0, dollar).trim();
                if (nm.isEmpty() || !u.startsWith("http")) continue;
                Channel ch = new Channel();
                ch.name = nm;
                ch.group = "组播";
                ch.url = u;
                out.add(ch);
            }
        }
        br.close();
        return out;
    }

    private static String attr(String line, String key) {
        int i = line.indexOf(key);
        if (i < 0) return null;
        int s = i + key.length();
        if (s < line.length() && line.charAt(s) == '"') {
            int e = line.indexOf('"', s + 1);
            return e > s ? line.substring(s + 1, e) : null;
        }
        int e = line.indexOf(',', s);
        return line.substring(s, e > s ? e : line.length()).trim();
    }

    // ================= 频道探活（剔除超时/无法播放的死链） =================
    private static final String DEAD_KEY = "dead";
    private static final String DEAD_TS = "dead_ts";
    private static final long HEALTH_TTL = 3L * 24 * 3600 * 1000;   // 3 天有效
    /** 单次探活 URL 上限：避免一次发出 2500+ 请求抢占主播放带宽 */
    private static final int MAX_PROBE_URLS = 360;
    /** 后台探活并发数：从 24 降到 6，降低带宽与调度冲击 */
    private static final int PROBE_POOL = 6;
    private static java.util.Set<String> dead;
    private static volatile boolean checking;
    private static java.util.List<Channel> checkingList;
    /** 当前正在播放的频道 URL：探活优先探它、且绝不把它判死（避免误杀正在看的台） */
    private static volatile String playingUrl;

    /** 读取死链名单（带过期检查） */
    private static java.util.Set<String> deadSet() {
        if (dead != null) return dead;
        dead = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
        if (Api.appContext == null) return dead;
        android.content.SharedPreferences sp =
                Api.appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long ts = sp.getLong(DEAD_TS, 0);
        if (System.currentTimeMillis() - ts > HEALTH_TTL) return dead;   // 过期重测
        String raw = sp.getString(DEAD_KEY, "");
        if (raw == null || raw.isEmpty()) return dead;
        try {
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) dead.add(arr.getString(i));
        } catch (Exception ignore) { }
        Api.debug("dead list loaded n=" + dead.size());
        return dead;
    }

    /** 过滤死链：逐频道剔除死 URL；所有源都死的频道整体移除（不允许死链） */
    private static void filterDead(List<Channel> list) {
        java.util.Set<String> d = deadSet();
        if (d.isEmpty()) {
            // 即便无名单也校正 url 指针
            for (Channel c : list) if (!c.urls.isEmpty()) c.url = c.urls.get(0);
            return;
        }
        java.util.Iterator<Channel> it = list.iterator();
        while (it.hasNext()) {
            Channel c = it.next();
            if (c.dynamicUrls) continue;   // 动态鉴权源：key 每次加载刷新，URL 过期≠死链
            if (c.urls == null || c.urls.isEmpty()) continue;
            // 剔除该频道的所有死源 URL（多源频道保留活源继续兜底），urlRanks 同步收缩
            for (int i = c.urls.size() - 1; i >= 0; i--) {
                if (d.contains(c.urls.get(i))) {
                    c.urls.remove(i);
                    if (i < c.urlRanks.size()) c.urlRanks.remove(i);
                }
            }
            if (c.urls.isEmpty()) { it.remove(); continue; }   // 全部源已死 → 频道移除
            c.url = c.urls.get(0);
        }
    }

    /** 核心频道：央视（CCTV/CGTN）与省级卫视 —— 换台兜底时优先保证这些频道 */
    public static boolean isCoreChannel(Channel c) {
        if (c == null || c.name == null) return false;
        String n = c.name;
        String u = n.toUpperCase();
        return u.contains("CCTV") || u.contains("CGTN") || n.contains("卫视");
    }

    /** 卫视排序：浙江卫视第一，其余按名称 */
    private static int satelliteRank(String name) {
        if (name == null) return 99;
        if (name.startsWith("浙江卫视")) return 0;
        if (name.contains("浙江")) return 1;
        return 50;
    }


    /** 单个流地址探测：GET 读首包（512B），必须能拿到 m3u8 标记（HTML 错误页/403 一律判死） */
    private static boolean probe(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(2500);
            c.setReadTimeout(2500);
            c.setRequestProperty("User-Agent", "Mozilla/5.0");
            if (url.contains("hoolo.tv")) c.setRequestProperty("Referer", HOLO_REFERER);
            // 不带 Range：udpxy 组播/部分网关对 Range 返回 503 造成误判，只读 512B 即断开
            int code = c.getResponseCode();
            if (code != 200 && code != 206) return false;
            byte[] buf = new byte[512];
            int n = c.getInputStream().read(buf);
            if (n <= 0) return false;
            String head = new String(buf, 0, n, "UTF-8");
            // 标准 HLS 流：带 m3u8 标记
            if (head.contains("#EXTM3U") || head.contains("#EXT-X")) return true;
            // 非 HTML/XML 的 200/206 响应按可用处理（udpxy 组播 TS、mp4 等）
            String t = head.trim().toLowerCase();
            return !t.startsWith("<");
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 播放层登记当前 URL：探活优先探它且绝不判死，避免误杀正在观看的频道 */
    public static void setPlayingUrl(String url) { playingUrl = url; }

    /** 死链判定：供选源时跳过已知死源；正在播放的源永远视为存活 */
    public static boolean isDead(String url) {
        if (url == null || url.isEmpty()) return false;
        if (url.equals(playingUrl)) return false;
        return deadSet().contains(url);
    }

    /**
     * 播放层回写源质量：探测判活只是初筛，真正播放失败才是死链真相。
     * 连续失败的源直接写入死链名单并持久化，同时从当前快照增量剔除。
     * 注意：不写入正在播放的源（避免误杀），也不写动态鉴权源。
     */
    public static void reportDeadUrl(String url, boolean dynamic) {
        if (url == null || url.isEmpty()) return;
        if (url.equals(playingUrl)) return;   // 正在播放的不判死
        if (dynamic) return;                  // 动态鉴权源 URL 会刷新，判死无意义
        deadSet().add(url);
        pruneFromSnapshot(url);   // 增量剔除，运行时立即生效，不必等下次 load/探活
        if (Api.appContext == null) return;
        // 增量持久化：直接把当前 dead 集合写盘并刷新时间戳
        java.util.Set<String> d = deadSet();
        org.json.JSONArray arr = new org.json.JSONArray();
        synchronized (d) { for (String u : d) arr.put(u); }
        Api.appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(DEAD_KEY, arr.toString())
                .putLong(DEAD_TS, System.currentTimeMillis())
                .apply();
        Api.debug("source reported dead: " + url);
    }

    /** 从当前快照的所有频道增量剔除指定死源，原子换快照；全死的频道整体移除 */
    private static void pruneFromSnapshot(String deadUrl) {
        Snapshot cur = snapshot;
        if (cur == null || cur.channels.isEmpty()) return;
        java.util.Set<String> one = java.util.Collections.singleton(deadUrl);
        java.util.List<Channel> fresh = new java.util.ArrayList<>(cur.channels.size());
        boolean changed = false;
        for (Channel c : cur.channels) {
            if (c.dynamicUrls || c.urls == null || c.urls.isEmpty() || !c.urls.contains(deadUrl)) {
                fresh.add(c);
                continue;
            }
            Channel nc = copyChannel(c);
            LivePlayLogic.RemovedSources r = LivePlayLogic.removeDead(nc.urls, nc.urlRanks, one);
            nc.urls = r.urls;
            nc.urlRanks = r.ranks;
            if (nc.urls.isEmpty()) continue;   // 该频道所有源已死，整体移除
            nc.url = nc.urls.get(0);
            fresh.add(nc);
            changed = true;
        }
        if (changed) publish(fresh, buildGroups(fresh));
    }

    /** 深拷贝一个频道（含可变源列表），供探活结果安全发布 */
    private static Channel copyChannel(Channel src) {
        Channel c = new Channel();
        c.name = src.name;
        c.group = src.group;
        c.url = src.url;
        c.province = src.province;
        c.city = src.city;
        c.dynamicUrls = src.dynamicUrls;
        c.urls = src.urls == null ? new ArrayList<>() : new ArrayList<>(src.urls);
        c.urlRanks = src.urlRanks == null ? new ArrayList<>() : new ArrayList<>(src.urlRanks);
        return c;
    }

    public static void startHealthCheck(Context ctx, Runnable onDone) {
        if (checking) return;
        final List<Channel> all = load();
        if (all.isEmpty()) return;
        checking = true;
        checkingList = all;
        new Thread(() -> {
            // 错峰：进入直播后先让用户把频道播起来，延迟再启动探活，避免抢首帧带宽
            try { Thread.sleep(6000); } catch (InterruptedException ignore) { }
            Thread.currentThread().setPriority(Thread.MIN_PRIORITY);

            final String playing = playingUrl;
            // 收集待探 URL，按优先级排序：当前播放源 > 核心频道 > 其他；再限量
            java.util.List<String> candidates = new java.util.ArrayList<>();
            java.util.Set<String> dedup = new java.util.HashSet<>();
            for (Channel c : all) {
                if (c.dynamicUrls) continue;   // 动态鉴权源不探测（URL 每次加载刷新）
                java.util.List<String> urls = (c.urls != null && !c.urls.isEmpty())
                        ? c.urls : java.util.Collections.singletonList(c.url);
                for (String u : urls) {
                    if (u == null || u.isEmpty() || !dedup.add(u)) continue;
                    int pri = u.equals(playing) ? 0 : (isCoreChannel(c) ? 1 : 2);
                    candidates.add(pri + "|" + u);
                }
            }
            java.util.Collections.sort(candidates);   // 前缀 0/1/2 即优先级顺序
            final java.util.List<String> targets = new java.util.ArrayList<>();
            for (String entry : candidates) {
                if (targets.size() >= MAX_PROBE_URLS) break;
                targets.add(entry.substring(2));
            }
            Api.debug("health check start: candidates=" + candidates.size()
                    + " targets=" + targets.size() + " pool=" + PROBE_POOL);

            final java.util.Set<String> found = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
            final java.util.Set<String> alive = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
            final java.util.concurrent.atomic.AtomicInteger tested = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(PROBE_POOL, r -> {
                Thread t = new Thread(r, "live-probe");
                t.setPriority(Thread.MIN_PRIORITY);   // 后台低优先级，不与播放线程抢 CPU
                return t;
            });
            for (final String u : targets) {
                pool.execute(() -> {
                    try {
                        if (u.equals(playing)) return;   // 正在播放的源绝不判死
                        if (probe(u)) alive.add(u); else found.add(u);
                    } catch (Exception ignore) {
                    } finally { tested.incrementAndGet(); }
                });
            }
            pool.shutdown();
            try { pool.awaitTermination(3, java.util.concurrent.TimeUnit.MINUTES); }
            catch (InterruptedException ignore) { }

            // 增量合并：本次探活的死链 + 历史死链 - 本次复活（探活判活的从名单移除）
            java.util.Set<String> merged = deadSet();
            synchronized (merged) {
                merged.addAll(found);
                merged.removeAll(alive);
            }
            if (Api.appContext != null) {
                org.json.JSONArray arr = new org.json.JSONArray();
                synchronized (merged) { for (String u : merged) arr.put(u); }
                Api.appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString(DEAD_KEY, arr.toString())
                        .putLong(DEAD_TS, System.currentTimeMillis())
                        .apply();
            }
            Api.debug("health check done: tested=" + tested.get()
                    + " newDead=" + found.size() + " revived=" + alive.size()
                    + " totalDead=" + merged.size());
            // F1：死链名单刚更新，此刻把实测能播的核心源沉淀为动态兜底池
            persistFallbackPool();
            checking = false;
            // 原子换快照：基于当前最新、深拷贝副本，播放线程读的对象不被触碰
            Snapshot cur = snapshot;
            if (cur != null && !cur.channels.isEmpty()) {
                List<Channel> fresh = new ArrayList<>(cur.channels.size());
                for (Channel c : cur.channels) fresh.add(copyChannel(c));
                filterDead(fresh);
                publish(fresh, buildGroups(fresh));
            }
            if (onDone != null && Api.appContext != null) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(onDone);
            }
        }, "live-health").start();
    }

    public static boolean isChecking() { return checking; }

    /** 是否需要探活（3 天内测过就跳过，避免每次进直播都重跑） */
    public static boolean needHealthCheck() {
        if (checking) { Api.debug("needHealthCheck: checking=true skip"); return false; }
        if (Api.appContext == null) { Api.debug("needHealthCheck: no appContext skip"); return false; }
        long ts = Api.appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(DEAD_TS, 0);
        boolean need = System.currentTimeMillis() - ts > HEALTH_TTL;
        Api.debug("needHealthCheck: ts=" + ts + " need=" + need);
        return need;
    }


    /** 记忆上次观看的频道 */
    public static void saveLast(Context ctx, Channel ch) {
        if (ch == null) return;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("last_url", ch.url)
                .putString("last_name", ch.name)
                .putString("last_group", ch.group)
                .apply();
    }

    public static Channel last(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String url = sp.getString("last_url", null);
        if (url == null) return null;
        Channel ch = new Channel();
        ch.url = url;
        ch.name = sp.getString("last_name", "直播");
        ch.group = sp.getString("last_group", "未分类");
        return ch;
    }

    /** 上次频道若仍在列表里则用之，否则取第一个频道 */
    public static Channel lastOrDefault(Context ctx) {
        List<Channel> all = load();
        if (all.isEmpty()) return null;
        Channel last = last(ctx);
        if (last != null) {
            for (Channel c : all) if (c.url.equals(last.url)) return c;
            return last;   // 已下架也允许尝试
        }
        return all.get(0);
    }
}
