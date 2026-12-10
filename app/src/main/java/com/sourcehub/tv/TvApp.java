package com.sourcehub.tv;

import android.app.Application;

/** 应用入口：尽早安装崩溃捕获并初始化全局上下文 */
public class TvApp extends Application {

    @Override public void onCreate() {
        super.onCreate();
        Api.appContext = getApplicationContext();
        CrashHandler.install(this);
        // 防篡改体检：重签名 release 包强制退出，调试/注入/root 仅记录告警
        SecurityGuard.install(this);
    }
}
