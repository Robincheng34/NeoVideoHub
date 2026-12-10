package com.sourcehub.tv;

import android.app.Application;

/** 应用入口：尽早安装崩溃捕获并初始化全局上下文 */
public class TvApp extends Application {

    @Override public void onCreate() {
        super.onCreate();
        Api.appContext = getApplicationContext();
        CrashHandler.install(this);
    }
}
