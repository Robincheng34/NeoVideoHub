package com.sourcehub.tv;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.view.Display;
import android.view.Display.HdrCapabilities;

/**
 * TV 显示能力探测：刷新率上限 + HDR 格式。
 *
 * 刷新率来源（取最大值，互补而非互斥）：
 *   1. 标准 Display.getSupportedModes()——通用设备；
 *   2. ro.his.tv.frame_rate_mode——海信/VIDAA 极速模式档位，如 "144|165|180|240|288|330"；
 *      该机型高刷走私有 HAL，标准 API 只报 60Hz，必须读 prop 才不漏判。
 *   3. ro.vt.highest_native_refresh_rate——4K 原生上限，如 "3840_2160_180"；
 *   4. ro.his.tv.screen.is120HZ=1——保底 120Hz 面板。
 *
 * HDR 走标准 Display.getHdrCapabilities()。
 * 纯系统查询 + 只读 prop，零推理开销，全设备可用；读不到一律安全回退 60Hz。
 */
public final class TvDisplay {
    private TvDisplay() {}

    private static Float sCachedMax;

    /** 屏幕最大刷新率（fps），全部来源取最大值，取不到回退 60 */
    public static float maxRefreshRate(Context ctx) {
        if (sCachedMax != null) return sCachedMax;
        float max = 0f;
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (d != null) {
                for (Display.Mode m : d.getSupportedModes()) {
                    if (m.getRefreshRate() > max) max = m.getRefreshRate();
                }
            }
        } catch (Throwable ignored) {
            // 标准 API 失败不影响厂商 prop 兜底
        }
        float vendor = parseMaxFromModes(sysProp("ro.his.tv.frame_rate_mode"));
        if (vendor > max) max = vendor;
        float nativeRate = parseRateFromResolution(sysProp("ro.vt.highest_native_refresh_rate"));
        if (nativeRate > max) max = nativeRate;
        if ("1".equals(sysProp("ro.his.tv.screen.is120HZ")) && max < 120f) max = 120f;
        if (max <= 0f) max = 60f;
        sCachedMax = max;
        return max;
    }

    /** 解析 "144|165|180|240|288|330" 这类档位串，取最大值；无有效值返回 0 */
    static float parseMaxFromModes(String s) {
        if (s == null || s.isEmpty()) return 0f;
        float max = 0f;
        for (String part : s.split("\\|")) {
            try {
                float v = Float.parseFloat(part.trim());
                if (v > max) max = v;
            } catch (NumberFormatException ignored) {
                // 跳过非法档位
            }
        }
        return max;
    }

    /** 解析 "3840_2160_180" 这类分辨率_刷新率串，取末段刷新率；无有效值返回 0 */
    static float parseRateFromResolution(String s) {
        if (s == null || s.isEmpty()) return 0f;
        String[] parts = s.trim().split("_");
        if (parts.length == 0) return 0f;
        try {
            return Float.parseFloat(parts[parts.length - 1]);
        } catch (NumberFormatException e) {
            return 0f;
        }
    }

    /** 只读系统属性，反射 SystemProperties.get；任何失败返回空串 */
    private static String sysProp(String key) {
        try {
            Class<?> clz = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = clz.getMethod("get", String.class);
            Object v = m.invoke(null, key);
            return v == null ? "" : v.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 是否支持 100Hz 以上（插帧 120 档位的前提） */
    public static boolean supports120Hz(Context ctx) {
        return maxRefreshRate(ctx) >= 100f;
    }

    /** 是否存在极速/高刷模式（>60Hz） */
    public static boolean hasTurboMode(Context ctx) {
        return maxRefreshRate(ctx) > 60f;
    }

    /** HDR 能力摘要，如 "HDR10 / HLG / DV · 500nit"；不支持返回空串 */
    public static String hdrSummary(Context ctx) {
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return "";
            Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (d == null) return "";
            HdrCapabilities hdr = d.getHdrCapabilities();
            if (hdr == null) return "";
            int[] types = hdr.getSupportedHdrTypes();
            if (types == null || types.length == 0) return "";
            StringBuilder sb = new StringBuilder();
            boolean dv = false, hdr10 = false, hdr10p = false, hlg = false;
            for (int t : types) {
                switch (t) {
                    case HdrCapabilities.HDR_TYPE_DOLBY_VISION: dv = true; break;
                    case HdrCapabilities.HDR_TYPE_HDR10: hdr10 = true; break;
                    case HdrCapabilities.HDR_TYPE_HDR10_PLUS: hdr10p = true; break;
                    case HdrCapabilities.HDR_TYPE_HLG: hlg = true; break;
                    default: break;
                }
            }
            if (hdr10) sb.append("HDR10");
            if (hdr10p) sb.append(sb.length() > 0 ? " / HDR10+" : "HDR10+");
            if (hlg) sb.append(sb.length() > 0 ? " / HLG" : "HLG");
            if (dv) sb.append(sb.length() > 0 ? " / DV" : "DV");
            if (sb.length() == 0) return "";
            float peak = hdr.getDesiredMaxLuminance();
            if (peak > 0) sb.append(" · ").append(Math.round(peak)).append("nit");
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 刷新率摘要，如 "330Hz 极速" 或 "60Hz" */
    public static String refreshSummary(Context ctx) {
        int r = Math.round(maxRefreshRate(ctx));
        return hasTurboMode(ctx) ? r + "Hz 极速" : r + "Hz";
    }
}
