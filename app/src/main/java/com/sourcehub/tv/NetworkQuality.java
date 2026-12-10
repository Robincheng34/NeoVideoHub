package com.sourcehub.tv;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Build;

/**
 * 按当前网络状况决定画质上限（4K → 2K → 1080 → 720）。
 *
 * 规则：
 *   - TV（以太网/Wi-Fi）：4K / 2K 全开（TV 网络稳定、屏幕大）
 *   - 手机 Wi-Fi：4K（有能力就上 4K）
 *   - 手机 5G：2K；4G/LTE：1080；3G/2G/其他：720
 *   - 无网络：720（保守，先能播）
 */
public final class NetworkQuality {
    private NetworkQuality() {}

    /** 画质上限（垂直像素）：2160 / 1440 / 1080 / 720 */
    public static int maxResolution(Context ctx) {
        if (ctx == null) return 1080;
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return 1080;
            NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (nc == null) return 720;
            boolean wifi = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
            boolean ethernet = nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
            if (wifi || ethernet) return 2160;
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_CONGESTED)
                            && nc.getLinkDownstreamBandwidthKbps() >= 20000) return 1440; // 5G 2K
                }
                return 1080;   // 4G/LTE
            }
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return 1080;
            return 720;
        } catch (Exception e) {
            return 1080;
        }
    }

    /** 是否有可用的互联网连接（S3 断网自愈判据）：比 maxResolution 更直接 */
    public static boolean isOnline(Context ctx) {
        if (ctx == null) return false;
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (nc == null) return false;
            return nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return false;
        }
    }

    /** 画质档位标签：4K / 2K / 1080P / 720P */
    public static String label(int res) {
        if (res >= 2160) return "4K";
        if (res >= 1440) return "2K";
        if (res >= 1080) return "1080P";
        return "720P";
    }

    /** 按分辨率值选最合适源：优先不超过网络上限的最高画质；都超上限则取最低画质兜底 */
    public static Api.Source pick(java.util.List<Api.Source> sources, int maxRes) {
        if (sources == null || sources.isEmpty()) return null;
        Api.Source bestUnder = null;
        Api.Source lowest = null;
        for (Api.Source s : sources) {
            if (s == null || s.url == null) continue;
            if (lowest == null || s.resolution < lowest.resolution) lowest = s;
            if (s.resolution <= maxRes && (bestUnder == null || s.resolution > bestUnder.resolution)) {
                bestUnder = s;
            }
        }
        return bestUnder != null ? bestUnder : lowest;
    }
}
