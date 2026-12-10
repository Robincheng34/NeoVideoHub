package com.sourcehub.tv;

import android.app.Activity;
import android.app.AlertDialog;

/**
 * MEMC 冲突说明，只在用户主动点击时显示。
 *
 * @author AI-Generated
 */
public final class MemcConflictGuide {
    private MemcConflictGuide() {}

    /**
     * 显示 MEMC 说明。
     *
     * @param activity 画质设置页面
     */
    public static void show(Activity activity) {
        if (activity.isFinishing()) return;
        String mode = TvVendorFeatures.pictureMode(activity.getApplicationContext());
        String message = "本机电视系统提供 MEMC 运动补偿。应用已启用基础降噪，"
                + "建议到系统画质设置中检查 MEMC，避免双重处理。";
        if (!mode.isEmpty()) message += "\n当前系统图像模式：" + mode;
        new AlertDialog.Builder(activity)
                .setTitle("系统 MEMC 提示")
                .setMessage(message)
                .setPositiveButton("去系统画质", (dialog, which) ->
                        VendorSettings.openPictureSettings(activity))
                .setNegativeButton("知道了", null)
                .show();
    }
}
