package com.sourcehub.tv;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;

/**
 * 音频输出与解码能力探测。
 *
 * @author AI-Generated
 */
public final class AudioInfo {
    private static final String[] MIME_LABELS = {
            "audio/eac3-joc", "E-AC-3 JOC",
            "audio/eac3", "E-AC-3",
            "audio/ac3", "AC-3",
            "audio/vnd.dts.uhd", "DTS:X",
            "audio/vnd.dts.hd", "DTS-HD",
            "audio/vnd.dts", "DTS",
            "audio/flac", "FLAC",
            "audio/opus", "Opus",
            "audio/mpeg", "MP3",
            "audio/mp4a-latm", "AAC"
    };

    private AudioInfo() {}

    /**
     * 生成音频能力摘要。
     *
     * @param ctx 上下文
     * @return 音频摘要
     */
    public static String summary(Context ctx) {
        return VendorFeatureLogic.join(outputName(ctx), codecSummary(), vendorSummary());
    }

    /**
     * 生成音频能力详情。
     *
     * @param ctx 上下文
     * @return 音频详情
     */
    public static String detail(Context ctx) {
        String codec = codecSummary();
        String vendor = vendorSummary();
        return "输出：" + outputName(ctx)
                + "\n解码：" + (codec.isEmpty() ? "PCM" : codec)
                + "\n系统：" + (vendor.isEmpty() ? "标准音频" : vendor);
    }

    private static String outputName(Context ctx) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return fallbackOutput();
        AudioDeviceInfo[] devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        if (devices == null || devices.length == 0) return fallbackOutput();
        for (int type : new int[]{AudioDeviceInfo.TYPE_HDMI_EARC,
                AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI,
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_LINE_ANALOG,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER}) {
            for (AudioDeviceInfo device : devices) {
                if (device.getType() != type) continue;
                String name = device.getProductName() == null ? "" : device.getProductName().toString();
                return name.isEmpty() ? deviceLabel(type) : name;
            }
        }
        return fallbackOutput();
    }

    private static String fallbackOutput() {
        String value = SystemProps.get("persist.tv.sound_output");
        return value.isEmpty() ? "扬声器" : value;
    }

    private static String deviceLabel(int type) {
        if (type == AudioDeviceInfo.TYPE_HDMI_EARC) return "eARC";
        if (type == AudioDeviceInfo.TYPE_HDMI_ARC) return "HDMI ARC";
        if (type == AudioDeviceInfo.TYPE_HDMI) return "HDMI";
        if (type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET) {
            return "USB 音频";
        }
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            return "蓝牙音频";
        }
        if (type == AudioDeviceInfo.TYPE_LINE_DIGITAL || type == AudioDeviceInfo.TYPE_LINE_ANALOG) {
            return "线路输出";
        }
        return "扬声器";
    }

    private static String codecSummary() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < MIME_LABELS.length; i += 2) {
            if (!hasDecoder(MIME_LABELS[i])) continue;
            if (sb.length() > 0) sb.append(" / ");
            sb.append(MIME_LABELS[i + 1]);
        }
        return sb.toString();
    }

    private static boolean hasDecoder(String mime) {
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.ALL_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) continue;
                for (String type : info.getSupportedTypes()) {
                    if (mime.equalsIgnoreCase(type)) return true;
                }
            }
        } catch (SecurityException | IllegalStateException ignored) {
            return false;
        }
        return false;
    }

    private static String vendorSummary() {
        boolean passthrough = VendorFeatureLogic.isAnyOn(
                SystemProps.get("ro.his.audio.passthrough"),
                SystemProps.get("sys.his.mm.hspaudio_passthrough_support"));
        boolean dolby = VendorFeatureLogic.isAnyOn(
                SystemProps.get("ro.his.tv.dolby_support"),
                SystemProps.get("ro.his.tv.dolby_iq"));
        boolean atmos = "atmos".equalsIgnoreCase(SystemProps.get("ro.tv.soundsuround.mode"));
        boolean dtsx = VendorFeatureLogic.isOn(SystemProps.get("ro.tv.dtsx_certification"));
        boolean arc = VendorFeatureLogic.isOn(SystemProps.get("ro.tv.sound_output.support"))
                && !SystemProps.get("ro.his.arc_showname").isEmpty();
        return VendorFeatureLogic.join(
                passthrough ? "直通" : "",
                dolby ? "Dolby" : "",
                atmos ? "Atmos" : "",
                dtsx ? "DTS:X" : "",
                arc ? "eARC" : "");
    }
}
