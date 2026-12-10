package com.sourcehub.tv;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** 观看历史：记住每次播放的内容与进度（SharedPreferences + JSON，最多 30 条） */
public class HistoryStorage {

    public static class Entry {
        public int id;
        public String name, pic, ep;
        public long positionMs, durationMs, ts;
        public int percent() {
            if (durationMs <= 0) return 0;
            return (int) Math.min(100, positionMs * 100 / durationMs);
        }
    }

    private static final String PREF = "sourcehub_history";
    private static final String KEY = "items";
    private static final int MAX = 30;

    /** 记录/刷新一条（同 id 去重置顶），看完（进度≥95%）自动清除 */
    public static void save(Context ctx, int id, String name, String pic,
                            String ep, long positionMs, long durationMs) {
        try {
            if (durationMs > 0 && positionMs * 100 / durationMs >= 95) {
                remove(ctx, id);
                return;
            }
            SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            List<Entry> items = list(ctx);
            JSONArray arr = new JSONArray();
            JSONObject self = new JSONObject();
            self.put("id", id);
            self.put("name", name == null ? "" : name);
            self.put("pic", pic == null ? "" : pic);
            self.put("ep", ep == null ? "" : ep);
            self.put("pos", positionMs);
            self.put("dur", durationMs);
            self.put("ts", System.currentTimeMillis());
            arr.put(self);
            for (Entry e : items) {
                if (e.id == id) continue;
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("name", e.name);
                o.put("pic", e.pic);
                o.put("ep", e.ep);
                o.put("pos", e.positionMs);
                o.put("dur", e.durationMs);
                o.put("ts", e.ts);
                arr.put(o);
                if (arr.length() >= MAX) break;
            }
            p.edit().putString(KEY, arr.toString()).apply();
        } catch (Exception ignore) { }
    }

    /** 按时间倒序返回 */
    public static List<Entry> list(Context ctx) {
        List<Entry> out = new ArrayList<>();
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(p.getString(KEY, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Entry e = new Entry();
                e.id = o.optInt("id");
                e.name = o.optString("name");
                e.pic = o.optString("pic");
                e.ep = o.optString("ep");
                e.positionMs = o.optLong("pos");
                e.durationMs = o.optLong("dur");
                e.ts = o.optLong("ts");
                out.add(e);
            }
        } catch (Exception ignore) { }
        return out;
    }

    public static Entry get(Context ctx, int id) {
        for (Entry e : list(ctx)) if (e.id == id) return e;
        return null;
    }

    public static void remove(Context ctx, int id) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray();
            for (Entry e : list(ctx)) {
                if (e.id == id) continue;
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("name", e.name);
                o.put("pic", e.pic);
                o.put("ep", e.ep);
                o.put("pos", e.positionMs);
                o.put("dur", e.durationMs);
                o.put("ts", e.ts);
                arr.put(o);
            }
            p.edit().putString(KEY, arr.toString()).apply();
        } catch (Exception ignore) { }
    }
}
