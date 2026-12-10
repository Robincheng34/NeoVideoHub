package com.sourcehub.tv;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.widget.Toast;

/**
 * 系统画质与声音设置入口。
 *
 * @author AI-Generated
 */
public final class VendorSettings {
    private static final String SETTINGS_PKG = "com.android.tv.settings";
    private static final String PICTURE_ACTIVITY =
            "com.hisense.systemsettings.interf.imageCustomization.ImageCustomizationActivity";
    private static final String DISPLAY_ACTIVITY = "com.android.tv.settings.device.display.DisplayActivity";
    private static final String MAIN_ACTIVITY = "com.hisense.systemsettings.MainActivity";
    private static final String SOUND_ACTIVITY = "com.android.tv.settings.device.sound.SoundActivity";

    private VendorSettings() {}

    /**
     * 打开系统画质设置。
     *
     * @param ctx 上下文
     * @return 打开成功返回 true
     */
    public static boolean openPictureSettings(Context ctx) {
        Intent vendor = component(SETTINGS_PKG, PICTURE_ACTIVITY);
        Intent display = component(SETTINGS_PKG, DISPLAY_ACTIVITY);
        Intent action = new Intent(Settings.ACTION_DISPLAY_SETTINGS).setPackage(SETTINGS_PKG);
        Intent fallback = new Intent(Settings.ACTION_DISPLAY_SETTINGS);
        return startFirst(ctx, vendor, display, action, fallback);
    }

    /**
     * 打开系统声音设置。
     *
     * @param ctx 上下文
     * @return 打开成功返回 true
     */
    public static boolean openSoundSettings(Context ctx) {
        Intent vendor = new Intent("android.settings.TVSOUND_SETTINGS").setPackage(SETTINGS_PKG);
        Intent main = component(SETTINGS_PKG, MAIN_ACTIVITY);
        Intent standard = component(SETTINGS_PKG, SOUND_ACTIVITY);
        Intent fallback = new Intent(Settings.ACTION_SOUND_SETTINGS);
        return startFirst(ctx, vendor, main, standard, fallback);
    }

    private static Intent component(String pkg, String cls) {
        return new Intent().setComponent(new ComponentName(pkg, cls));
    }

    private static boolean startFirst(Context ctx, Intent... intents) {
        for (Intent intent : intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(intent);
                return true;
            } catch (ActivityNotFoundException | SecurityException ignored) {
                continue;
            }
        }
        Toast.makeText(ctx, "未找到系统设置入口", Toast.LENGTH_SHORT).show();
        return false;
    }
}
