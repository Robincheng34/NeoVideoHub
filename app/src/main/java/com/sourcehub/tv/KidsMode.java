package com.sourcehub.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 少儿模式：PIN 锁、每日时长限额与当日已用时长（SharedPreferences） */
public final class KidsMode {

    private static final String PREF = "sourcehub_kids";
    private static final String KEY_ON = "on";
    private static final String KEY_PIN = "pin";
    private static final String KEY_LIMIT = "limit_min";
    private static final String KEY_DAY = "day";
    private static final String KEY_USED = "used_ms";
    private static final int DEFAULT_LIMIT = 60;

    private KidsMode() { }

    private static SharedPreferences p(Context ctx) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 是否已开启少儿模式 */
    public static boolean isOn(Context ctx) {
        return p(ctx).getBoolean(KEY_ON, false);
    }

    /** 开启/关闭少儿模式 */
    public static void setOn(Context ctx, boolean on) {
        p(ctx).edit().putBoolean(KEY_ON, on).apply();
    }

    /** 是否已设置 PIN */
    public static boolean hasPin(Context ctx) {
        return !p(ctx).getString(KEY_PIN, "").isEmpty();
    }

    /** 设置 PIN */
    public static void setPin(Context ctx, String pin) {
        p(ctx).edit().putString(KEY_PIN, pin).apply();
    }

    /** 校验 PIN */
    public static boolean checkPin(Context ctx, String pin) {
        return pin != null && pin.equals(p(ctx).getString(KEY_PIN, ""));
    }

    /** 每日时长限额（分钟） */
    public static int limitMin(Context ctx) {
        return p(ctx).getInt(KEY_LIMIT, DEFAULT_LIMIT);
    }

    /** 设置每日时长限额（分钟） */
    public static void setLimitMin(Context ctx, int min) {
        p(ctx).edit().putInt(KEY_LIMIT, min).apply();
    }

    private static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
    }

    /** 当日已用时长（毫秒），跨天自动清零 */
    public static long usedMs(Context ctx) {
        SharedPreferences sp = p(ctx);
        if (!today().equals(sp.getString(KEY_DAY, ""))) return 0;
        return sp.getLong(KEY_USED, 0);
    }

    /** 累加观看时长（毫秒） */
    public static void addUsedMs(Context ctx, long delta) {
        SharedPreferences sp = p(ctx);
        SharedPreferences.Editor e = sp.edit();
        if (!today().equals(sp.getString(KEY_DAY, ""))) {
            e.putString(KEY_DAY, today()).putLong(KEY_USED, delta);
        } else {
            e.putLong(KEY_USED, sp.getLong(KEY_USED, 0) + delta);
        }
        e.apply();
    }

    /** 今日是否已达时长上限 */
    public static boolean isTimeUp(Context ctx) {
        return usedMs(ctx) >= (long) limitMin(ctx) * 60 * 1000;
    }

    /** 今日剩余分钟 */
    public static int remainMin(Context ctx) {
        long left = (long) limitMin(ctx) * 60 * 1000 - usedMs(ctx);
        return (int) Math.max(0, left / 60000);
    }
}
