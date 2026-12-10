package com.sourcehub.tv;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.view.Display;
import android.view.Display.HdrCapabilities;

/**
 * TV 显示能力探测：刷新率上限 + HDR 格式。
 *
 * 用途（选 A 后的 TV 适配落地）：
 *   1. 插帧档位上限受屏幕物理刷新率约束——60Hz 屏开 120 帧插帧无意义，必须在 UI 隐藏；
 *   2. 画质页展示真实 HDR 能力（HDR10/HLG/DV），而非笼统写"支持"。
 *
 * 纯系统查询，零开销、零推理，全设备可用。
 */
public final class TvDisplay {
    private TvDisplay() {}

    /** 屏幕最大刷新率（fps），取不到返回 60 */
    public static float maxRefreshRate(Context ctx) {
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return 60f;
            Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
            if (d == null) return 60f;
            float max = 0f;
            for (android.view.Display.Mode m : d.getSupportedModes()) {
                if (m.getRefreshRate() > max) max = m.getRefreshRate();
            }
            return max > 0 ? max : d.getRefreshRate();
        } catch (Throwable t) {
            return 60f;
        }
    }

    /** 是否支持 120Hz（插帧 120 档位的前提） */
    public static boolean supports120Hz(Context ctx) {
        return maxRefreshRate(ctx) >= 100f;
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

    /** 刷新率摘要，如 "60Hz" */
    public static String refreshSummary(Context ctx) {
        return Math.round(maxRefreshRate(ctx)) + "Hz";
    }
}
