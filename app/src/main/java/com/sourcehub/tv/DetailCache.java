package com.sourcehub.tv;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** 详情离线缓存：保存影片详情与选集，网络失败时回退展示（SharedPreferences，最多 60 部） */
public final class DetailCache {

    private static final String PREF = "sourcehub_detail_cache";
    private static final int MAX = 60;

    private DetailCache() { }

    /** 保存详情（同 id 覆盖） */
    public static void save(Context ctx, Api.Movie m) {
        if (m == null) return;
        try {
            JSONObject o = new JSONObject();
            o.put("id", m.id);
            o.put("name", m.name);
            o.put("category", m.category);
            o.put("class", m.class_);
            o.put("area", m.area);
            o.put("year", m.year);
            o.put("pic", m.pic);
            o.put("desc", m.desc);
            o.put("actor", m.actor);
            o.put("director", m.director);
            o.put("typeId1", m.typeId1);
            o.put("sourceUrl", m.sourceUrl);
            o.put("playUrlRaw", m.playUrlRaw);
            o.put("score", m.score);
            o.put("ts", System.currentTimeMillis());
            JSONArray eps = new JSONArray();
            if (m.episodes != null) {
                for (Api.Ep e : m.episodes) {
                    JSONObject eo = new JSONObject();
                    eo.put("nid", e.nid);
                    eo.put("name", e.name);
                    eps.put(eo);
                }
            }
            o.put("episodes", eps);
            SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            p.edit().putString(String.valueOf(m.id), o.toString()).apply();
            trim(ctx, p);
        } catch (JSONException ignore) { }
    }

    /** 读取详情，无缓存返回 null */
    public static Api.Movie load(Context ctx, int id) {
        SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String raw = p.getString(String.valueOf(id), null);
        if (raw == null) return null;
        try {
            JSONObject o = new JSONObject(raw);
            Api.Movie m = new Api.Movie();
            m.id = o.optInt("id");
            m.name = o.optString("name");
            m.category = o.optString("category");
            m.class_ = o.optString("class");
            m.area = o.optString("area");
            m.year = o.optString("year");
            m.pic = o.optString("pic");
            m.desc = o.optString("desc");
            m.actor = o.optString("actor");
            m.director = o.optString("director");
            m.typeId1 = o.optInt("typeId1", -1);
            m.sourceUrl = o.optString("sourceUrl");
            m.playUrlRaw = o.optString("playUrlRaw");
            m.score = (float) o.optDouble("score");
            JSONArray eps = o.optJSONArray("episodes");
            if (eps != null) {
                for (int i = 0; i < eps.length(); i++) {
                    JSONObject eo = eps.optJSONObject(i);
                    if (eo == null) continue;
                    Api.Ep e = new Api.Ep();
                    e.nid = eo.optString("nid");
                    e.name = eo.optString("name");
                    m.episodes.add(e);
                }
            }
            return m;
        } catch (JSONException ignore) {
            return null;
        }
    }

    /** 超出上限时按时间删除最旧条目 */
    private static void trim(Context ctx, SharedPreferences p) {
        List<String> keys = new ArrayList<>(p.getAll().keySet());
        if (keys.size() <= MAX) return;
        long oldest = Long.MAX_VALUE;
        String oldestKey = null;
        for (String k : keys) {
            String raw = p.getString(k, null);
            if (raw == null) continue;
            try {
                long ts = new JSONObject(raw).optLong("ts");
                if (ts < oldest) { oldest = ts; oldestKey = k; }
            } catch (JSONException ignore) { }
        }
        if (oldestKey != null) p.edit().remove(oldestKey).apply();
    }
}
