package com.sourcehub.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import java.util.Locale;
import java.util.UUID;

/**
 * 投屏配置：本机设备名、配对码与已配对手机 token。
 * 配对码仅存内存，软件本次启动内有效，进程重启自动失效；token 持久化。
 *
 * @author AI-Generated
 */
public final class CastConfig {
    private static final String PREF = "sourcehub_cast";
    private static final String KEY_NAME = "device_name";
    private static final String KEY_TOKEN = "pair_token";
    private static volatile String sCode = genCode();

    private CastConfig() { }

    private static String genCode() {
        return String.format(Locale.CHINA, "%06d", (int) (Math.random() * 1000000));
    }

    /** 获取本机设备名，首次生成并持久化 */
    public static String deviceName(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String name = sp.getString(KEY_NAME, "");
        if (!TextUtils.isEmpty(name)) return name;
        name = "Neo TV-" + android.os.Build.MODEL.replaceAll("\\s+", "");
        if (name.length() > 24) name = name.substring(0, 24);
        sp.edit().putString(KEY_NAME, name).apply();
        return name;
    }

    /** 获取已配对的 token，未配对返回空串 */
    public static String token(Context ctx) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_TOKEN, "");
    }

    /** 保存配对成功的 token */
    public static void setToken(Context ctx, String token) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_TOKEN, token).apply();
    }

    /** 清除配对 */
    public static void clearToken(Context ctx) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().remove(KEY_TOKEN).apply();
    }

    /** 当前配对码（内存态，重启应用自动更换） */
    public static String code() {
        return sCode;
    }

    /** 刷新配对码 */
    public static String newCode(Context ctx) {
        sCode = genCode();
        return sCode;
    }

    /** 校验配对码：仅比对本次启动内的内存码 */
    public static boolean checkCode(Context ctx, String code) {
        return !TextUtils.isEmpty(code) && code.equals(sCode);
    }

    /** 配对成功后换取长期 token */
    public static String issueToken(Context ctx) {
        String token = UUID.randomUUID().toString().replace("-", "");
        setToken(ctx, token);
        return token;
    }
}
