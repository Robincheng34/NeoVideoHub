package com.sourcehub.tv;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import java.util.ArrayList;
import java.util.List;

/** 搜索历史：本地保存关键词，最多 12 条，时间倒序去重 */
public class SearchHistoryStorage {

    private static final String PREF = "sourcehub_search";
    private static final String KEY = "words";
    private static final int MAX = 12;

    /** 记录关键词，已有的置顶 */
    public static void save(Context ctx, String word) {
        if (word == null || word.trim().isEmpty()) return;
        String kw = word.trim();
        SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        List<String> words = list(ctx);
        JSONArray arr = new JSONArray();
        arr.put(kw);
        for (String w : words) {
            if (w.equals(kw)) continue;
            arr.put(w);
            if (arr.length() >= MAX) break;
        }
        p.edit().putString(KEY, arr.toString()).apply();
    }

    /** 按时间倒序返回关键词 */
    public static List<String> list(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(p.getString(KEY, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String w = arr.optString(i);
                if (!w.isEmpty()) out.add(w);
            }
        } catch (JSONException ignore) { }
        return out;
    }

    /** 清空全部关键词 */
    public static void clear(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        p.edit().putString(KEY, "[]").apply();
    }
}
