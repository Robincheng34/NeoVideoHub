package com.sourcehub.tv;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;

/** 崩溃捕获：未捕获异常写入 crash.log 后交还系统默认处理器 */
public final class CrashHandler implements Thread.UncaughtExceptionHandler {

    private static final String LOG_FILE = "crash.log";
    private static final String SEP = "======== crash ========";

    private final Context mContext;
    private final Thread.UncaughtExceptionHandler mDefault;

    private CrashHandler(Context ctx) {
        mContext = ctx.getApplicationContext();
        mDefault = Thread.getDefaultUncaughtExceptionHandler();
    }

    /** 安装崩溃捕获（仅安装一次） */
    public static void install(Context ctx) {
        Thread.UncaughtExceptionHandler cur = Thread.getDefaultUncaughtExceptionHandler();
        if (cur instanceof CrashHandler) return;
        Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(ctx));
    }

    @Override public void uncaughtException(Thread t, Throwable e) {
        try {
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            String body = SEP + "\n" + now()
                    + "\nthread=" + t.getName()
                    + "\nmodel=" + Build.MODEL + " " + Build.VERSION.RELEASE
                    + "\napp=" + versionName()
                    + "\n" + sw;
            FileOutputStream f = mContext.openFileOutput(LOG_FILE, Context.MODE_APPEND);
            f.write(body.getBytes("UTF-8"));
            f.close();
        } catch (IOException ignore) { }
        if (mDefault != null) mDefault.uncaughtException(t, e);
    }

    /** 读取崩溃日志，无日志返回空串 */
    public static String read(Context ctx) {
        StringBuilder sb = new StringBuilder();
        try {
            FileInputStream in = ctx.openFileInput(LOG_FILE);
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
        } catch (IOException ignore) { }
        return sb.toString();
    }

    /** 清空崩溃日志 */
    public static void clear(Context ctx) {
        try {
            FileOutputStream f = ctx.openFileOutput(LOG_FILE, Context.MODE_PRIVATE);
            f.close();
        } catch (IOException ignore) { }
    }

    private String versionName() {
        try {
            return mContext.getPackageManager()
                    .getPackageInfo(mContext.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    private static String now() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA)
                .format(new java.util.Date());
    }
}
