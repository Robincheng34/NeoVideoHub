package com.sourcehub.tv;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

import java.util.Locale;

/**
 * 海信/VIDAA 画质能力探测。
 *
 * @author AI-Generated
 */
public final class TvVendorFeatures {
    private static final String KEY_PICTURE_MODE = "current_picture_mode";

    private TvVendorFeatures() {}

    /**
     * 判断是否为海信/VIDAA 平台。
     *
     * @return 命中返回 true
     */
    public static boolean isHisenseVidaa() {
        String value = (Build.BOARD + " " + Build.HARDWARE + " " + Build.MODEL
                + " " + TvCodec.chipName()).toLowerCase(Locale.US);
        return value.contains("hisense") || value.contains("vidaa")
                || value.contains("mt9655") || value.contains("mt5877")
                || value.contains("mt9952");
    }

    /**
     * 判断系统是否支持 MEMC。
     *
     * @return 支持返回 true
     */
    public static boolean supportsMemc() {
        return VendorFeatureLogic.isAnyOn(
                SystemProps.get("MEMC_MODE.Supported"),
                SystemProps.get("ro.his.memc_film_support"),
                SystemProps.get("ro.tv.game_memc_mode_support"),
                SystemProps.get("ro.vt.memc_auto_support"),
                SystemProps.get("ro.vt.memc_enable_req"));
    }

    /**
     * 判断系统是否提供 AI PQ 服务。
     *
     * @return 支持返回 true
     */
    public static boolean supportsAipq() {
        return VendorFeatureLogic.isAnyOn(
                SystemProps.get("ro.vendor.mtk.aipq.enable"),
                SystemProps.get("ro.his.ai_image_scene"))
                || "running".equals(SystemProps.get("init.svc.tv-mtktvaipq-1-0"));
    }

    /**
     * 判断系统是否支持 SDR 转 HDR。
     *
     * @return 支持返回 true
     */
    public static boolean supportsSdrToHdr() {
        return VendorFeatureLogic.isOn(SystemProps.get("ro.his.tv.sdr2hdr_supported"));
    }

    /**
     * 判断系统是否支持 Dolby IQ。
     *
     * @return 支持返回 true
     */
    public static boolean supportsDolbyVideo() {
        return VendorFeatureLogic.isAnyOn(
                SystemProps.get("ro.his.tv.dolby_iq"),
                SystemProps.get("ro.his.tv.dolby_support"));
    }

    /**
     * 读取系统图像模式。
     *
     * @param ctx 上下文
     * @return 图像模式文本，读取失败返回空串
     */
    public static String pictureMode(Context ctx) {
        String value = Settings.System.getString(ctx.getContentResolver(), KEY_PICTURE_MODE);
        return value == null ? "" : value.trim();
    }

    /**
     * 生成画质能力摘要。
     *
     * @param ctx 上下文
     * @return 能力摘要
     */
    public static String qualitySummary(Context ctx) {
        String mode = pictureMode(ctx);
        String modeText = mode.isEmpty() ? "" : "系统图像 " + mode;
        return VendorFeatureLogic.join(
                supportsMemc() ? "MEMC" : "",
                supportsAipq() ? "AI PQ" : "",
                supportsSdrToHdr() ? "SDR→HDR" : "",
                supportsDolbyVideo() ? "Dolby IQ" : "",
                modeText);
    }
}
