package com.sourcehub.tv;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** 追剧收藏：记住片名/海报/收藏时集数，供详情页检测更新与收藏列表展示 */
public final class FavoritesStorage {
    private FavoritesStorage() {}

    public static final class Entry {
        public int id;
        public String name, pic, ep;
        public int epCount;      // 收藏时的集数（用于检测更新）
        public long ts;
    }

    private static final String PREF = "sourcehub_fav";
    private static final String KEY = "items";

    public static List<Entry> list(Context ctx) {
        List<Entry> out = new ArrayList<>();
        try {
            String raw = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Entry e = new Entry();
                e.id = o.optInt("id");
                e.name = o.optString("name");
                e.pic = o.optString("pic");
                e.ep = o.optString("ep");
                e.epCount = o.optInt("epCount");
                e.ts = o.optLong("ts");
                out.add(e);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static Entry get(Context ctx, int id) {
        for (Entry e : list(ctx)) if (e.id == id) return e;
        return null;
    }

    public static boolean has(Context ctx, int id) {
        return get(ctx, id) != null;
    }

    /** 收藏：同 id 去重置顶；epCount 为收藏时的集数，用于更新提醒 */
    public static void save(Context ctx, int id, String name, String pic, String ep, int epCount) {
        try {
            List<Entry> items = list(ctx);
            JSONArray arr = new JSONArray();
            JSONObject self = new JSONObject();
            self.put("id", id);
            self.put("name", name == null ? "" : name);
            self.put("pic", pic == null ? "" : pic);
            self.put("ep", ep == null ? "" : ep);
            self.put("epCount", epCount);
            self.put("ts", System.currentTimeMillis());
            arr.put(self);
            for (Entry e : items) {
                if (e.id == id) continue;
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("name", e.name);
                o.put("pic", e.pic);
                o.put("ep", e.ep);
                o.put("epCount", e.epCount);
                o.put("ts", e.ts);
                arr.put(o);
            }
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                    .putString(KEY, arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static void remove(Context ctx, int id) {
        try {
            List<Entry> items = list(ctx);
            JSONArray arr = new JSONArray();
            for (Entry e : items) {
                if (e.id == id) continue;
                JSONObject o = new JSONObject();
                o.put("id", e.id); o.put("name", e.name); o.put("pic", e.pic);
                o.put("ep", e.ep); o.put("epCount", e.epCount); o.put("ts", e.ts);
                arr.put(o);
            }
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                    .putString(KEY, arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    /** 更新已收藏条目的集数（追剧更新后消除提醒） */
    public static void touchEpCount(Context ctx, int id, int epCount) {
        Entry e = get(ctx, id);
        if (e != null) save(ctx, id, e.name, e.pic, e.ep, epCount);
    }
}
