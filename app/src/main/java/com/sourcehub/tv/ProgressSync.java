package com.sourcehub.tv;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.List;

/** 跨设备进度同步：观看历史与追剧列表的 JSON 导入导出（文件经 SAF 选择，零后端） */
public final class ProgressSync {

    private static final String VER = "1";

    private ProgressSync() { }

    /** 导出为 JSON 文本 */
    public static String exportJson(Context ctx) {
        try {
            JSONObject root = new JSONObject();
            root.put("ver", VER);
            root.put("ts", System.currentTimeMillis());
            JSONArray hist = new JSONArray();
            for (HistoryStorage.Entry e : HistoryStorage.list(ctx)) {
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("name", e.name);
                o.put("pic", e.pic);
                o.put("ep", e.ep);
                o.put("pos", e.positionMs);
                o.put("dur", e.durationMs);
                hist.put(o);
            }
            JSONArray fav = new JSONArray();
            for (FavoritesStorage.Entry e : FavoritesStorage.list(ctx)) {
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("name", e.name);
                o.put("pic", e.pic);
                o.put("ep", e.ep);
                o.put("epCount", e.epCount);
                fav.put(o);
            }
            root.put("history", hist);
            root.put("favorites", fav);
            return root.toString();
        } catch (JSONException e) {
            return "";
        }
    }

    /** 导入 JSON：同 id 保留进度更大/集数更多的记录，返回导入条数 */
    public static int importJson(Context ctx, String json) {
        int count = 0;
        try {
            JSONObject root = new JSONObject(json);
            JSONArray hist = root.optJSONArray("history");
            if (hist != null) {
                for (int i = 0; i < hist.length(); i++) {
                    JSONObject o = hist.optJSONObject(i);
                    if (o == null) continue;
                    int id = o.optInt("id");
                    if (id <= 0) continue;
                    HistoryStorage.Entry old = findHistory(ctx, id);
                    long pos = o.optLong("pos");
                    if (old != null && old.positionMs >= pos) continue;
                    HistoryStorage.save(ctx, id, o.optString("name"), o.optString("pic"),
                            o.optString("ep"), pos, o.optLong("dur"));
                    count++;
                }
            }
            JSONArray fav = root.optJSONArray("favorites");
            if (fav != null) {
                for (int i = 0; i < fav.length(); i++) {
                    JSONObject o = fav.optJSONObject(i);
                    if (o == null) continue;
                    int id = o.optInt("id");
                    if (id <= 0) continue;
                    FavoritesStorage.Entry old = FavoritesStorage.get(ctx, id);
                    int epCount = o.optInt("epCount");
                    if (old != null && old.epCount >= epCount) continue;
                    FavoritesStorage.save(ctx, id, o.optString("name"), o.optString("pic"),
                            o.optString("ep"), epCount);
                    count++;
                }
            }
        } catch (JSONException ignore) {
            return -1;
        }
        return count;
    }

    private static HistoryStorage.Entry findHistory(Context ctx, int id) {
        for (HistoryStorage.Entry e : HistoryStorage.list(ctx)) {
            if (e.id == id) return e;
        }
        return null;
    }
}
