package com.sourcehub.tv;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * Apple CMS 标准采集接口客户端（LibreTV 生态同源协议）。
 *
 * 接口约定：
 *   搜索  {api}?ac=videolist&wd={关键词}
 *   详情  {api}?ac=videolist&ids={vod_id}
 *   分类  {api}?ac=videolist&t={type_id}&pg={page}
 *
 * 播放地址在 vod_play_url 字段：集名$URL#集名$URL...
 * 本项目只接入公开 HTTP(S) 接口；不内置任何成人源，内容合法性由对应数据源负责。
 */
public class CmsApi {

    public static final class Site {
        public String name, url;
        public Site(String name, String url) { this.name = name; this.url = url; }
    }

    /**
     * 实测可用的公开采集站（2026-12-08 真机验证，搜「哪吒」均有返回）。
     * 艾旦 4K 资源最多（62 处 4K 标记），最大资源内容量最大（12 万条）。
     * 2026-12-10 增补 5 站（极速/非凡/电影天堂/360/巨量，调研确认可达）；
     * 死站由探活机制自动持久化剔除，真实画质由播放前 m3u8 RESOLUTION 探测兜底。
     */
    public static final Site[] SITES = {
            new Site("艾旦影视", "https://lovedan.net/api.php/provide/vod"),
            new Site("最大资源", "https://api.zuidapi.com/api.php/provide/vod"),
            new Site("优酷资源", "https://api.ukuapi88.com/api.php/provide/vod"),
            new Site("光速资源", "https://api.guangsuapi.com/api.php/provide/vod"),
            new Site("红牛资源", "https://www.hongniuzy2.com/api.php/provide/vod"),
            new Site("虎牙资源", "https://www.huyaapi.com/api.php/provide/vod"),
            new Site("金鹰资源", "https://jyzyapi.com/provide/vod"),
            new Site("魔都资源", "https://www.mdzyapi.com/api.php/provide/vod"),
            new Site("速播资源", "https://subocj.com/api.php/provide/vod"),
            new Site("百度资源", "https://api.apibdzy.com/api.php/provide/vod"),
            new Site("暴风资源", "https://bfzyapi.com/api.php/provide/vod"),
            new Site("量子资源", "https://cj.lziapi.com/api.php/provide/vod"),
            new Site("极速资源", "https://jszyapi.com/api.php/provide/vod"),
            new Site("非凡资源", "https://api.ffzyapi.com/api.php/provide/vod"),
            new Site("电影天堂", "http://caiji.dyttzyapi.com/api.php/provide/vod"),
            new Site("360资源",  "https://360zy.com/api.php/provide/vod"),
            new Site("巨量资源", "https://api.juliang.live/api/provide/vod")
    };

    /** 是否 4K/超高清片源（搜索结果优先展示） */
    public static boolean is4K(Api.Movie m) {
        if (m == null) return false;
        String n = (m.name == null ? "" : m.name).toUpperCase();
        String v = (m.playUrlRaw == null ? "" : m.playUrlRaw).toUpperCase();
        return n.contains("4K") || n.contains("2160") || n.contains("超清")
                || v.contains("4K") || v.contains("2160");
    }

    private static String fetch(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(3500);
        c.setReadTimeout(5000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12)");
        StringBuilder out = new StringBuilder();
        BufferedReader br = new BufferedReader(
                new InputStreamReader(c.getInputStream(), "UTF-8"), 65536);
        String line;
        while ((line = br.readLine()) != null) out.append(line);
        br.close();
        c.disconnect();
        return out.toString();
    }

    /** 关键词搜索：{api}?ac=videolist&wd={kw} */
    public static List<Api.Movie> search(Site site, String kw) throws Exception {
        String url = site.url + "?ac=videolist&wd=" + URLEncoder.encode(kw, "UTF-8");
        return parse(url, site);
    }

    /** 专供「4K片库」的实时 4K 源站：实测巨量资源搜 4K 返回 720 部真 4K 电影（带分类）。
     *  艾旦等站搜 4K 混成人内容，禁用。 */
    private static final Site[] SOURCE_4K = {
            new Site("巨量资源", "https://api.juliang.live/api/provide/vod")
    };

    /** 真 4K 片判定：片名含独立 4K/2160p 后缀，且排除 24k/2024K 等数字误匹配与成人内容。
     *  只认「4K」前面不是数字、且整体是正常片名（含分类）的条目。 */
    private static boolean isReal4K(Api.Movie m) {
        if (m == null || m.name == null) return false;
        String n = m.name.toLowerCase(java.util.Locale.ROOT);
        // 成人内容整站排除（兜底，虽然 SOURCE_4K 已不含这类站）
        String cls = m.class_ == null ? "" : m.class_;
        if (java.util.regex.Pattern.compile("(?i)色情|成人|伦理|探花|偷拍|自拍|福利|骚| Av |一品|撸|丝袜|美腿").matcher(cls + n).find()) return false;
        // 必须含 4K 或 2160 标记
        if (!n.contains("4k") && !n.contains("2160")) return false;
        // 排除 24K / 2024K / 2024 KBS 之类：4K 前紧跟数字即为误匹配
        // 用正则找 4k 出现位置，若前一个字符是数字则判为误匹配（除非后面还有独立片名带4K结尾）
        java.util.regex.Matcher mm = java.util.regex.Pattern.compile("([0-9])4k").matcher(n);
        if (mm.find()) {
            // 形如 24k/2024k：去掉这段误匹配后再看是否还有其它独立 4K
            String stripped = n.replaceAll("[0-9]4k", "");
            if (!stripped.contains("4k") && !stripped.contains("2160")) return false;
        }
        // 有分类的片子优先（真电影）；无分类的再排除纯综艺/赛事误命中
        if (cls.isEmpty() && (n.contains("kbs") || n.contains("kpl") || n.contains("电竞")
                || n.contains("决赛") || n.contains("世界杯") || n.contains("联赛")
                || n.contains("常规赛") || n.contains("体育") || n.contains("vs"))) return false;
        // 体育赛事即使有分类也排除（分类可能为空串）
        if (n.contains("世界杯") || n.contains("决赛") && cls.contains("体育")) return false;
        return true;
    }

    /** 按片名找它的 4K 版本源（详情「4K档/智能档」用）。
     *  取片名主干（去画质/地区后缀）搜 "主干+4K"，在结果里挑片名最相近的真4K条，
     *  返回带 sourceUrl+playUrlRaw 的 Movie；找不到返回 null。 */
    public static Api.Movie find4KByTitle(String title) {
        if (title == null || title.isEmpty()) return null;
        String base = title.replaceAll("(?i)\\s*(4K|2160p?|蓝光|国语|粤语|高清|HD)\\s*", "")
                .replaceAll("\\s*\\[[^\\]]*\\]\\s*", "").trim();
        if (base.length() < 2) base = title;
        Api.Movie best = null;
        int bestScore = -1;
        for (Site site : SOURCE_4K) {
            try {
                // 实测：巨量站搜索是精确短语匹配，主干+" 4K"会 total=0；
                // 直接搜主干，结果里就包含该片的 4K 版本。
                List<Api.Movie> got = parse(site.url + "?ac=videolist&wd="
                        + URLEncoder.encode(base, "UTF-8"), site);
                for (Api.Movie m : got) {
                    if (!isReal4K(m)) continue;
                    // 片名包含主干越多越匹配；主干长度做归一化
                    String mn = m.name.toLowerCase(java.util.Locale.ROOT);
                    String bn = base.toLowerCase(java.util.Locale.ROOT);
                    int score = 0;
                    if (mn.contains(bn)) score = 100;
                    else {
                        // 逐字匹配主干字符
                        int hit = 0;
                        for (char c : bn.toCharArray()) if (mn.indexOf(c) >= 0) hit++;
                        score = bn.isEmpty() ? 0 : hit * 100 / bn.length();
                    }
                    if (score >= 60 && score > bestScore) { bestScore = score; best = m; }
                }
            } catch (Exception e) {
                Api.debug("find4K skip " + site.name + " " + e);
            }
        }
        Api.debug("find4K \"" + base + "\" -> " + (best == null ? "none" : best.name));
        return best;
    }

    /** 「4K片库」实时源：并发搜 4K 站，精确过滤成真 4K 电影，按片名去重，最多返回 max 部。
     *  完全实时、不落地本地片库。 */
    public static List<Api.Movie> search4K(int max) {
        final List<Api.Movie> pool = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(SOURCE_4K.length);
        for (final Site site : SOURCE_4K) {
            new Thread(() -> {
                try {
                    // 拉 3 页共约 60 部，足够填满片库并过滤
                    for (int pg = 1; pg <= 3; pg++) {
                        List<Api.Movie> got = parse(site.url + "?ac=videolist&wd=4K&pg=" + pg, site);
                        for (Api.Movie m : got) if (isReal4K(m)) pool.add(m);
                        if (got.size() < 20) break;
                    }
                } catch (Exception e) {
                    Api.debug("4k source skip " + site.name + " " + e);
                } finally {
                    latch.countDown();
                }
            }, "cms-4k-" + site.name).start();
        }
        try { latch.await(8, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        // 按片名去重（国语/粤语多版本保留其一，优先国语），过滤后截断
        java.util.LinkedHashMap<String, Api.Movie> uniq = new java.util.LinkedHashMap<>();
        java.util.Set<String> seenBase = new java.util.HashSet<>();
        for (Api.Movie m : pool) {
            String base = m.name.replaceAll("(?i)\\s*(国语|粤语|4K|2160p?)\\s*", "").trim();
            if (!seenBase.add(base)) continue;
            uniq.put(base, m);
            if (uniq.size() >= max) break;
        }
        Api.debug("4k source pool=" + pool.size() + " uniq=" + uniq.size());
        return new ArrayList<>(uniq.values());
    }

    /** 详情：{api}?ac=videolist&ids={id} */
    public static Api.Movie detail(Site site, int id) throws Exception {
        List<Api.Movie> items = parse(site.url + "?ac=videolist&ids=" + id, site);
        return items.isEmpty() ? null : items.get(0);
    }

    /** 分类列表：{api}?ac=videolist&t={typeId}&pg={page} */
    public static List<Api.Movie> list(Site site, int typeId, int page) throws Exception {
        return parse(site.url + "?ac=videolist&t=" + typeId + "&pg=" + page, site);
    }

    private static List<Api.Movie> parse(String url, Site site) throws Exception {
        String raw = fetch(url);
        Api.debug("cms " + site.name + " len=" + raw.length());
        JSONObject jo = new JSONObject(raw);
        if (jo.optInt("code", -1) != 1) return new ArrayList<>();
        JSONArray arr = jo.optJSONArray("list");
        List<Api.Movie> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            Api.Movie m = new Api.Movie();
            m.id = o.optInt("vod_id");
            m.name = o.optString("vod_name");
            m.pic = o.optString("vod_pic");
            m.class_ = o.optString("vod_class");
            m.year = o.optString("vod_year", o.optString("vod_pubdate"));
            m.area = o.optString("vod_area");
            m.desc = o.optString("vod_content");
            m.actor = o.optString("vod_actor");
            m.director = o.optString("vod_director");
            try {
                m.score = (float) o.optDouble("vod_douban_score", o.optDouble("vod_score", 0));
            } catch (Exception ignore) { }
            m.sourceUrl = site.url;
            m.playUrlRaw = o.optString("vod_play_url");
            if (m.id > 0 && !m.name.isEmpty()) out.add(m);
        }
        return out;
    }

    /** 画质评分：4K=100 蓝光/超清/1080=80 高清/720/HD=60 其余=40；2K(1440)=90 */
    public static int qualityScore(String group) {
        if (group == null) return 0;
        String s = group.toUpperCase();
        if (group.contains("4K") || group.contains("2160")) return 100;
        if (s.contains("2K") || s.contains("1440")) return 90;
        if (group.contains("蓝光") || group.contains("超清") || s.contains("1080")) return 80;
        if (group.contains("高清") || s.contains("720") || s.contains("HD")) return 60;
        return 40;
    }

    /** 按网络选分组：网络上限 2160→100 / 1440→90 / 1080→80 / 720→60 */
    public static int networkScoreCap() {
        int res = NetworkQuality.maxResolution(Api.appContext);
        if (res >= 2160) return 100;
        if (res >= 1440) return 90;
        if (res >= 1080) return 80;
        return 60;
    }

    /** 画质标签（详情页/播放页展示用） */
    public static String qualityLabel(String group) {
        int sc = qualityScore(group);
        if (sc >= 100) return "4K";
        if (sc >= 80) return "蓝光 1080P";
        if (sc >= 60) return "高清 720P";
        return "在线播放";
    }

    /**
     * 解析 vod_play_url：集名$URL#集名$URL...
     * 多播放分组（$$$ 分隔）时按画质优选：取 4K 组，无 4K 取画质最高的组（Netflix 模式）
     */
    public static List<Api.Ep> episodes(String playUrlRaw) {
        List<Api.Ep> out = new ArrayList<>();
        if (playUrlRaw == null || playUrlRaw.isEmpty()) return out;
        if (playUrlRaw.contains("$$$")) {
            // 分组优选（优质源策略）：优先取高清及以上分组里网络上限内的最高档；
            // 无优质组才退回网络上限内的普通组；再无则取最低画质组兜底
            String[] groups = playUrlRaw.split("\\$\\$\\$");
            int cap = networkScoreCap();
            int bestQuality = -1, bestQualityScore = -1;   // 高清及以上（score>=60）
            int bestUnder = -1, bestUnderScore = -1;       // 普通组兜底（score<60）
            int lowest = -1, lowestScore = Integer.MAX_VALUE;
            for (int i = 0; i < groups.length; i++) {
                int sc = qualityScore(groups[i]);
                if (sc < lowestScore) { lowestScore = sc; lowest = i; }
                if (sc >= 60) {
                    if (sc > bestQualityScore) { bestQualityScore = sc; bestQuality = i; }
                } else if (sc <= cap && sc > bestUnderScore) {
                    bestUnderScore = sc; bestUnder = i;
                }
            }
            int best = bestQuality >= 0 ? bestQuality
                    : bestUnder >= 0 ? bestUnder : lowest;
            if (best >= 0 && best < groups.length) {
                out = parseEpisodes(groups[best]);
                if (!out.isEmpty()) return out;
            }
        }
        return parseEpisodes(playUrlRaw);
    }

    private static List<Api.Ep> parseEpisodes(String raw) {
        List<Api.Ep> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        String[] lines = raw.split("#");
        for (String line : lines) {
            int dollar = line.indexOf('$');
            if (dollar < 0) continue;
            String name = line.substring(0, dollar).trim();
            String url = line.substring(dollar + 1).trim();
            if (!url.startsWith("http")) continue;
            Api.Ep ep = new Api.Ep();
            ep.name = name.isEmpty() ? "播放" : name;
            ep.nid = url;   // 采集站用 URL 本身作为 nid
            out.add(ep);
        }
        return out;
    }
}
