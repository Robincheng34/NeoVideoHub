package com.sourcehub.tv;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** 站点接口封装：内置签名算法，直连 cj1nym.com，不依赖本地电脑。 */
public final class Api {
    private static final String TAG = "SourceHubApi";
    public static android.content.Context appContext;
    private static final long LOG_MAX = 512L * 1024;
    private static TvCodec.Device sDevice;

    public static void debug(String s) {
        if (appContext == null) return;
        try {
            java.io.File f = new java.io.File(appContext.getFilesDir(), "debug.log");
            if (f.length() > LOG_MAX) {
                java.io.FileOutputStream reset = appContext.openFileOutput("debug.log", android.content.Context.MODE_PRIVATE);
                reset.close();
            }
            java.io.FileOutputStream out = appContext.openFileOutput("debug.log", android.content.Context.MODE_APPEND);
            out.write((System.currentTimeMillis() + " " + s + "\n").getBytes("UTF-8"));
            out.close();
        } catch (Exception ignored) {}
    }

    /** 读取运行日志，无日志返回空串 */    public static String readLog() {
        if (appContext == null) return "";
        StringBuilder sb = new StringBuilder();
        try {
            java.io.FileInputStream in = appContext.openFileInput("debug.log");
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
        } catch (Exception ignore) { }
        return sb.toString();
    }

    /**
     * 存储紧张时自清理（TCL x32a0 内置 11GB 只剩 2.0GB 可用）。
     * 只删可再生物：诊断/崩溃日志、详情缓存。模型与收藏历史不动。
     */
    public static void trimStorageIfNeeded() {
        if (appContext == null) return;
        try {
            java.io.File files = appContext.getFilesDir();
            long free = files.getUsableSpace();
            if (free >= 400L * 1024 * 1024) return;
            long before = free;
            String[] logs = {"debug.log", "crash.log"};
            for (String n : logs) {
                java.io.File f = new java.io.File(files, n);
                if (f.length() > 64L * 1024) f.renameTo(new java.io.File(files, n + ".1"));
            }
            java.io.File[] prefs = new java.io.File(appContext.getApplicationInfo().dataDir, "shared_prefs").listFiles();
            if (prefs != null) {
                for (java.io.File p : prefs)
                    if (p.getName().contains("detail_cache")) p.delete();
            }
            debug("storage tight -> trim free=" + (before >> 20) + "MB->" + (files.getUsableSpace() >> 20) + "MB");
        } catch (Exception ignore) { }
    }

    /** 导出诊断日志（运行日志 + 崩溃日志）为系统分享意图 */
    public static android.content.Intent shareLogIntent(android.content.Context ctx) {
        String text = diagnosticLog(ctx);
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(android.content.Intent.EXTRA_SUBJECT, "Neo video Hub 诊断日志");
        i.putExtra(android.content.Intent.EXTRA_TEXT, text.length() > 60000 ? text.substring(0, 60000) : text);
        return i;
    }

    private static String diagnosticLog(android.content.Context ctx) {
        return "-- crash --\n" + CrashHandler.read(ctx) + "\n-- debug --\n" + readLog();
    }
    private static final String KEY = "cb808529bae6b6be45ecfab29a4889bc";
    private static final String BASE = "https://cj1nym.com/api/mw-movie";
    private static final String UA = "Mozilla/5.0 (Linux; Android 12; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36";

    public static final class Movie {
        public int id;
        public String name, category, class_, area, year, pic, desc, actor, director;
        public int typeId1;   // 源站父分类 ID：1电影 2电视剧 3综艺 4动漫 88短剧
        public String sourceUrl;    // Apple CMS 采集站来源（非空表示跨源内容）
        public String playUrlRaw;   // 采集站 vod_play_url 原文
        public float score;
        public List<Ep> episodes = new ArrayList<>();
        public String data; // 原始 JSON
    }

    public static final class Ep {
        public String nid;
        public String name;
    }

    public static final class Source {
        public String url, name;
        public int resolution;
    }

    public static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] b = md.digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    public static String sha1(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        byte[] b = md.digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    // ===== 并发闸门（提升到 16：首页 5 栏目 + 详情页并发拉源；60s 内存缓存）=====
    private static final java.util.concurrent.Semaphore GATE =
            new java.util.concurrent.Semaphore(24, true);
    private static final class CacheEntry {
        final String data; final long at;
        CacheEntry(String d) { data = d; at = System.currentTimeMillis(); }
    }
    private static final java.util.concurrent.ConcurrentHashMap<String, CacheEntry> CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long CACHE_TTL = 60_000L;

    /** 清除全部缓存：Tab 切换强制真实拉取最新资源（缓存上限 120 条，全清代价极小） */
    public static void clearCategoryCache(int categoryId) {
        CACHE.clear();
        debug("cache cleared (tab -> " + categoryId + ")");
    }

    /** 带压力控制与缓存的 GET（所有 API 调用的唯一入口） */
    private static String getCached(String path, String[][] params) throws Exception {
        StringBuilder key = new StringBuilder(path);
        if (params != null) {
            java.util.List<String> kv = new java.util.ArrayList<>();
            for (String[] p : params) if (p[1] != null) kv.add(p[0] + "=" + p[1]);
            java.util.Collections.sort(kv);
            for (String x : kv) key.append('|').append(x);
        }
        String k = key.toString();
        CacheEntry e = CACHE.get(k);
        if (e != null && System.currentTimeMillis() - e.at < CACHE_TTL) {
            debug("cache HIT " + path + " age=" + (System.currentTimeMillis() - e.at) + "ms");
            return e.data;
        }
        debug("cache MISS " + path);
        GATE.acquire();
        try {
            String data = get(path, params);
            CACHE.put(k, new CacheEntry(data));
            if (CACHE.size() > 120) {   // 简单容量控制
                java.util.Iterator<String> it = CACHE.keySet().iterator();
                while (it.hasNext() && CACHE.size() > 100) { it.next(); it.remove(); }
            }
            return data;
        } finally {
            GATE.release();
        }
    }

    private static String get(String path, String[][] params) throws Exception {
        long t = System.currentTimeMillis();
        List<String> parts = new ArrayList<>();
        if (params != null) {
            for (String[] p : params) if (p[1] != null) parts.add(p[0] + "=" + p[1]);
        }
        Collections.sort(parts);
        StringBuilder qs = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) qs.append('&');
            qs.append(parts.get(i));
        }
        String raw = (qs.length() > 0 ? qs + "&" : "") + "key=" + KEY + "&t=" + t;
        String sign = sha1(md5(raw));

        StringBuilder url = new StringBuilder(BASE + path);
        if (parts.size() > 0) {
            url.append('?');
            for (int i = 0; i < parts.size(); i++) {
                String[] kv = params[i];
                if (kv[1] == null) continue;
                if (url.charAt(url.length() - 1) != '?') url.append('&');
                url.append(kv[0]).append('=').append(URLEncoder.encode(kv[1], "UTF-8"));
            }
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(url.toString()).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(6000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("client-type", "1");
        conn.setRequestProperty("Referer", "https://cj1nym.com/");
        conn.setRequestProperty("sign", sign);
        conn.setRequestProperty("t", String.valueOf(t));
        conn.setRequestProperty("deviceId", UUID.randomUUID().toString());
        conn.setRequestProperty("authorization", "");
        int code = conn.getResponseCode();
        if (code != 200) throw new Exception("HTTP " + code);
        BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"), 65536);
        StringBuilder out = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) out.append(line);
        br.close();
        JSONObject json = new JSONObject(out.toString());
        if (json.optInt("code", -1) != 200) throw new Exception(json.optString("msg", "接口错误"));
        Object data = json.opt("data");
        return data != null ? data.toString() : "{}";
    }

    /** 分类影片列表。categoryId: 1电影 2电视剧 3综艺 4动漫 88短剧
     *  列表统一走原生 JSON 接口（/anonymous/video/list）。 */
    /** 主站搜索接口（swagger: /anonymous/video/searchByWord，返回 data.result.list） */
    private static final String SEARCH_PATH = "/anonymous/video/searchByWord";

    /** 关键词搜索：走主站官方接口（与首页同源，结果最可靠） */
    public static List<Movie> search(String kw) throws Exception {
        String data = getCached(SEARCH_PATH, new String[][]{
                {"keyword", kw}, {"pageNum", "1"}, {"pageSize", "30"}});
        List<Movie> out = new ArrayList<>();
        JSONObject jo = new JSONObject(data);
        // 兼容两种返回：{code,data:{result}} 与直接 {result}（不同版本/参数）
        JSONObject d = jo.optJSONObject("data");
        if (d == null) d = jo;
        if (d.optJSONObject("result") == null && d.optJSONArray("list") == null) {
            throw new Exception("search bad resp: " + data.substring(0, Math.min(160, data.length())));
        }
        JSONObject result = d.optJSONObject("result");
        JSONArray arr = result == null ? null : result.optJSONArray("list");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            Movie m = parseMovie(arr.optJSONObject(i));
            if (m != null) out.add(m);
        }
        debug("search ok kw=" + kw + " n=" + out.size());
        return out;
    }

    /** 主站热门搜索词（搜索页提示用，取热门影片名） */
    public static List<String> hotSearch() {
        List<String> out = new ArrayList<>();
        try {
            String data = getCached("/anonymous/home/hotSearch", null);
            JSONArray arr = new JSONArray(data);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String w = o.optString("vodName", o.optString("word", o.optString("name")));
                if (!w.isEmpty() && !out.contains(w)) out.add(w);
            }
        } catch (Exception ignore) { }
        return out;
    }

    /** 统一解析主站影片对象（list / search 共用） */
    private static Movie parseMovie(JSONObject o) {
        if (o == null) return null;
        Movie m = new Movie();
        m.id = o.optInt("vodId", o.optInt("id"));
        m.name = o.optString("vodName", o.optString("name"));
        m.category = o.optString("typeName");
        m.class_ = o.optString("vodClass");
        m.area = o.optString("vodArea");
        m.year = o.optString("vodYear");
        if (m.year == null || m.year.isEmpty()) {
            m.year = o.optString("vodPubdate");
        }
        m.pic = o.optString("vodPic");
        m.desc = o.optString("vodBlurb", o.optString("vodContent"));
        m.actor = o.optString("vodActor");
        m.director = o.optString("vodDirector");
        m.score = (float) o.optDouble("vodDoubanScore", o.optDouble("vodScore", 0));
        m.typeId1 = o.optInt("typeId1", -1);
        if (m.id <= 0 || m.name == null || m.name.isEmpty()) return null;
        return m;
    }

    /**
     * 首页栏目数据：走 JSON 列表接口（/anonymous/video/list）。
     * sort/sortBy 组合语义（实测）：
     *   1/1 最新上架 · 1/2 年份最老（怀旧） · 2/2 高分 · 3/1 热度
     * @param catId 一级分类 1电影 2电视剧 3综艺 4动漫 88短剧
     */
    public static List<Movie> shelf(int catId, String sort, String sortBy, int page, int size)
            throws Exception {
        String data = getCached("/anonymous/video/list", new String[][]{
                {"clientType", "1"}, {"pageNum", String.valueOf(page)},
                {"pageSize", String.valueOf(size)}, {"type1", String.valueOf(catId)},
                {"sort", sort}, {"sortBy", sortBy}});
        return parseMovieList(data);
    }

    /** 解析影片列表响应（兼容 data.list 与 data.result.list 两种结构） */
    private static List<Movie> parseMovieList(String data) throws Exception {
        List<Movie> out = new ArrayList<>();
        JSONObject jo = new JSONObject(data);
        JSONObject d = jo.optJSONObject("data");
        if (d == null) d = jo;
        JSONArray arr = d.optJSONArray("list");
        if (arr == null) {
            JSONObject result = d.optJSONObject("result");
            arr = result == null ? null : result.optJSONArray("list");
        }
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            Movie m = parseMovie(arr.optJSONObject(i));
            if (m != null) out.add(m);
        }
        return out;
    }

    /**
     * 分类列表（原生 JSON 接口，不再抓取网页 HTML）。
     * 等价旧实现 /vod/show/id/{cat}/page/{p}，但走 /anonymous/video/list JSON，稳定且更快。
     */
    public static List<Movie> list(int categoryId, int page) throws Exception {
        String data = getCached("/anonymous/video/list", new String[][]{
                {"clientType", "1"}, {"pageNum", String.valueOf(page)},
                {"pageSize", "30"}, {"type1", String.valueOf(categoryId)},
                {"sort", "1"}, {"sortBy", "1"}});
        List<Movie> out = parseMovieList(data);
        debug("list cat=" + categoryId + " page=" + page + " n=" + out.size());
        return out;
    }

    public static Movie detail(int id) throws Exception {
        String data = getCached("/anonymous/video/detail", new String[][]{{"id", String.valueOf(id)}});
        JSONObject o = new JSONObject(data);
        Movie m = new Movie();
        m.id = id;
        m.name = o.optString("vodName");
        m.class_ = o.optString("vodClass");
        m.area = o.optString("vodArea");
        m.year = o.optString("vodYear", o.optString("vodPubdate"));
        m.pic = o.optString("vodPic");
        m.desc = o.optString("vodContent");
        m.actor = o.optString("vodActor");
        m.director = o.optString("vodDirector");
        m.score = (float) o.optDouble("vodDoubanScore", o.optDouble("vodScore", 0));
        m.data = data;
        JSONArray eps = o.optJSONArray("episodeList");
        if (eps != null) {
            for (int i = 0; i < eps.length(); i++) {
                JSONObject e = eps.getJSONObject(i);
                Ep ep = new Ep();
                ep.nid = e.optString("nid");
                ep.name = e.optString("name", "1");
                m.episodes.add(ep);
            }
        }
        return m;
    }

    /** 取最高清晰度（蓝光 1080 优先） */
    public static Source bestUrl(int id, String nid) throws Exception {
        String data = get("/anonymous/v2/video/episode/url", new String[][]{
                {"clientType", "1"}, {"id", String.valueOf(id)}, {"nid", nid}
        });
        JSONArray arr = new JSONObject(data).optJSONArray("list");
        if (arr == null || arr.length() == 0) throw new Exception("无播放源");
        java.util.List<Source> all = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            String u = o.optString("url");
            if (u.isEmpty()) continue;
            Source s = new Source();
            s.url = u;
            s.resolution = o.optInt("resolution", 0);
            s.name = o.optString("resolutionName", "蓝光");
            // Netflix 模式：分辨率达到 2160 即标记 4K，展示层统一
            if (s.resolution >= 2160) s.name = "4K";
            all.add(s);
        }
        if (all.isEmpty()) throw new Exception("无可用地址");
        // 优质源策略：只保留高清(720P)及以上候选，标清/480P 直接踢出；
        // 影片只有标清时退回全量兜底，保证可播不空转
        java.util.List<Source> quality = new ArrayList<>();
        for (Source s : all) if (s.resolution >= 720) quality.add(s);
        if (!quality.isEmpty()) all = quality;
        // 按网络与设备解码能力选画质：软解兜底设备封顶 1080P，避免 4K 卡顿
        int netRes = NetworkQuality.maxResolution(appContext);
        if (sDevice == null && appContext != null) sDevice = TvCodec.detect(appContext);
        int maxRes = Math.min(netRes, TvCodec.maxResolution(sDevice));
        Source picked = NetworkQuality.pick(all, maxRes);
        debug("bestUrl net=" + netRes + " device=" + maxRes
                + " picked=" + picked.resolution + " candidates=" + all.size()
                + "(优质" + quality.size() + ")");
        return picked;
    }
}
