package com.sourcehub.tv;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.view.Display;

import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 电视解码与画质适配：识别厂商/画质芯片、硬解/软解能力、HDR 与杜比视界片源及设备开关。
 * 统一给播放器提供「硬解优先、软解兜底」的渲染器工厂和片源调优结论。
 *
 * @author AI-Generated
 */
public final class TvCodec {
    private static final String TAG = "TvCodec";

    /** 厂商：小米 / 海信 / VIDAA / TCL / 雷鸟 / 其他 */
    public enum Vendor {
        XIAOMI("小米"), HISENSE("海信"), VIDAA("VIDAA"),
        TCL("TCL"), FFALCON("雷鸟"), OTHER("其他");

        private final String label;

        Vendor(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** 片源动态范围结论 */
    public static final class Source {
        public boolean hdr10;
        public boolean hlg;
        public boolean dolbyVision;
        public String label = "SDR";

        public boolean isHdr() {
            return hdr10 || hlg || dolbyVision;
        }
    }

    /** 设备侧能力结论 */
    public static final class Device {
        public Vendor vendor = Vendor.OTHER;
        public String model = "";
        public String chip = "";
        public boolean decoderHdr10;
        public boolean decoderDolbyVision;
        public boolean decoderAv1;
        public boolean decoderVp9;
        public int hardwareCount;
        public int softwareCount;
        public boolean panelHdr10;
        public boolean panelDolbyVision;
        public boolean hdrEnabled;
        public boolean dvEnabled;
        public String hardwareDesc = "";
    }

    /** 片源 + 设备 + 调优结论 */
    public static final class Decision {
        public String sourceLabel = "SDR";
        public String decoder = "自动";
        public String chip = "";
        public String tip = "";
        public boolean forceSoftware;
        public String summary() {
            return "source=" + sourceLabel + " decoder=" + decoder + " chip=" + chip + " tip=" + tip;
        }
    }

    private TvCodec() {}

    /** 探测厂商（VIDAA 归属海信体系但单独标注） */
    public static Vendor vendor() {
        String m = (Build.MANUFACTURER + " " + Build.BRAND + " " + Build.MODEL)
                .toLowerCase(Locale.US);
        if (m.contains("vidaa")) return Vendor.VIDAA;
        if (m.contains("hisense")) return Vendor.HISENSE;
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) return Vendor.XIAOMI;
        if (m.contains("ffalcon") || m.contains("falcon")) return Vendor.FFALCON;
        if (m.contains("tcl")) return Vendor.TCL;
        return Vendor.OTHER;
    }

    /** 探测厂商画质芯片/SoC 标签（用于型号级适配说明） */
    public static String chipName() {
        String board = (Build.BOARD + " " + Build.HARDWARE + " " + Build.MODEL)
                .toLowerCase(Locale.US);
        // 关键：高通骁龙必须优先判定。msmnile/qcom/sm8150 里的 "msm"/"sm" 会被
        // 后面的 TCL("ms") 误吃掉——之前骁龙855被错认成"TCL画质引擎"。
        if (board.contains("qcom") || board.contains("msm")
                || board.contains("sm8") || board.contains("sm7")
                || board.contains("sdm") || board.contains("adreno")) {
            return "高通 Snapdragon 显示引擎";
        }
        if (board.contains("vidaa") || board.contains("vx5") || board.contains("mt9655")) {
            return "VIDAA 画质引擎 / MT9655";
        }
        if (board.contains("mt9952")) return "海信 Hi-View 画质芯片 / MT9952";
        if (board.contains("hisense")) return "海信 Hi-View 画质芯片";
        if (board.contains("mt9") || board.contains("mediatek")) return "联发科 MTK 画质引擎";
        if (board.contains("amlogic") || board.contains("s9")) return "Amlogic 画质引擎";
        // "ms" 收紧为 mstar（电视主板），避免误吃高通 msm
        if (board.contains("tcl") || board.contains("mstar")) return "TCL 画质引擎";
        return "通用显示引擎";
    }

    /** 是否高通骁龙/Adreno 平台：这类 GPU 上 Media3 的 setVideoEffects(GLSL) 后处理
     *  开销大、易卡顿（真机实测 Janky 6~10%→关特效 2.7%），应走 surface_direct 直通。 */
    public static boolean isSnapdragon() {
        String b = (Build.BOARD + " " + Build.HARDWARE + " " + Build.BRAND)
                .toLowerCase(Locale.US);
        return b.contains("qcom") || b.contains("msm") || b.contains("sm8")
                || b.contains("sm7") || b.contains("sdm");
    }

    /** 枚举系统解码器，统计硬解/软解能力及 HDR / DV / AV1 / VP9 支持 */
    public static Device detect(Context ctx) {
        Device d = new Device();
        d.vendor = vendor();
        d.model = Build.MODEL;
        d.chip = chipName();
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.ALL_CODECS);
            MediaCodecInfo[] infos = list.getCodecInfos();
            for (MediaCodecInfo info : infos) {
                if (info.isEncoder()) continue;
                boolean hw = isHardware(info);
                if (hw) d.hardwareCount++;
                else d.softwareCount++;
                String name = info.getName();
                if (hw && (d.hardwareDesc == null || d.hardwareDesc.isEmpty())) {
                    d.hardwareDesc = name;
                }
                for (String type : info.getSupportedTypes()) {
                    if (!isVideo(type)) continue;
                    MediaCodecInfo.CodecCapabilities cap;
                    try { cap = info.getCapabilitiesForType(type); }
                    catch (IllegalArgumentException e) { continue; }
                    if (hasHdr10(cap)) d.decoderHdr10 = true;
                    if (isDolby(type)) d.decoderDolbyVision = true;
                    if (MimeTypes.VIDEO_AV1.equals(type)) d.decoderAv1 = true;
                    if (MimeTypes.VIDEO_VP9.equals(type)) d.decoderVp9 = true;
                }
            }
        } catch (SecurityException | IllegalStateException e) {
            Api.debug(TAG + " enumerate fail " + e.getMessage());
        }
        readPanel(ctx, d);
        Api.debug(TAG + " vendor=" + d.vendor.label() + " model=" + d.model + " chip=" + d.chip
                + " hw=" + d.hardwareCount + " sw=" + d.softwareCount
                + " hdr10=" + d.decoderHdr10 + " dv=" + d.decoderDolbyVision
                + " av1=" + d.decoderAv1 + " vp9=" + d.decoderVp9
                + " panelHdr10=" + d.panelHdr10 + " panelDv=" + d.panelDolbyVision
                + " hdrOn=" + d.hdrEnabled + " dvOn=" + d.dvEnabled);
        return d;
    }

    /** 读取屏幕 HDR / 杜比视界能力与实际开启状态 */
    private static void readPanel(Context ctx, Device d) {
        if (ctx == null) return;
        DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) return;
        Display[] displays = dm.getDisplays();
        if (displays == null || displays.length == 0) return;
        Display display = displays[0];
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Display.HdrCapabilities caps = display.getHdrCapabilities();
            if (caps != null) {
                int[] types = caps.getSupportedHdrTypes();
                if (types != null) {
                    for (int t : types) {
                        if (t == Display.HdrCapabilities.HDR_TYPE_HDR10
                                || t == Display.HdrCapabilities.HDR_TYPE_HLG) {
                            d.panelHdr10 = true;
                        } else if (t == Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) {
                            d.panelDolbyVision = true;
                        }
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            d.hdrEnabled = display.isHdr();
        }
        d.dvEnabled = d.panelDolbyVision && d.hdrEnabled;
    }

    /** 从播放格式识别 HDR10 / HLG / 杜比视界片源 */
    public static Source source(Format format) {
        Source s = new Source();
        if (format == null) return s;
        String mime = format.sampleMimeType == null ? "" : format.sampleMimeType;
        String codecs = format.codecs == null ? "" : format.codecs.toLowerCase(Locale.US);
        if (isDolby(mime) || codecs.contains("dvhe") || codecs.contains("dvh1")
                || codecs.contains("dolby")) {
            s.dolbyVision = true;
            s.label = "杜比视界";
        }
        ColorInfo ci = format.colorInfo;
        if (ci != null) {
            if (ci.colorTransfer == C.COLOR_TRANSFER_ST2084) {
                s.hdr10 = true;
                if (!s.dolbyVision) s.label = "HDR10";
            } else if (ci.colorTransfer == C.COLOR_TRANSFER_HLG) {
                s.hlg = true;
                if (!s.dolbyVision) s.label = "HLG HDR";
            }
        }
        return s;
    }

    /** 生成片源 + 设备 + 自动调优结论 */
    public static Decision decide(Context ctx, Format format, Device device) {
        Decision r = new Decision();
        Source src = source(format);
        Device d = device != null ? device : detect(ctx);
        r.sourceLabel = src.label;
        r.chip = d.chip;
        r.decoder = d.hardwareCount > 0 ? "硬解优先" : "软解";
        r.forceSoftware = d.hardwareCount == 0;
        if (src.dolbyVision) {
            if (d.decoderDolbyVision && d.dvEnabled) {
                r.tip = "杜比视界片源 · 硬解直通 · 设备已开启";
            } else if (d.decoderDolbyVision) {
                r.tip = "杜比视界片源 · 解码器支持 · 请在电视设置开启 HDR/DV";
            } else {
                r.tip = "杜比视界片源 · 本设备无 DV 硬解 · 以 HDR10 兼容播放";
            }
        } else if (src.isHdr()) {
            if (d.decoderHdr10 && d.panelHdr10 && d.hdrEnabled) {
                r.tip = src.label + " 片源 · 硬解 · HDR 已开启 · 画质最优";
            } else if (d.decoderHdr10 && d.panelHdr10) {
                r.tip = src.label + " 片源 · 支持硬解 · 请在电视设置开启 HDR";
            } else {
                r.tip = src.label + " 片源 · 设备不支持 HDR 硬解 · 自动 SDR 兼容";
            }
        } else {
            r.tip = "SDR 片源 · " + d.chip + " 自动调优";
        }
        Api.debug(TAG + " decide " + r.summary());
        return r;
    }

    /** 构建「硬解优先、软解兜底」的渲染器工厂；保留调用方的低缓冲配置 */
    public static DefaultRenderersFactory renderersFactory(Context ctx) {
        DefaultRenderersFactory f = new DefaultRenderersFactory(ctx);
        f.setEnableDecoderFallback(true);
        f.setMediaCodecSelector(new TvSelector(ctx));
        // 启用 FFmpeg 扩展渲染器（EXTENSION_MODE_ON：核心解码器不支持时才用 FFmpeg）。
        // 电视上 MP2(audio/mpeg-L2) 只有坏硬解 c2.mtk.mpeg.decoder（输出静音），
        // TvSelector 对该 MIME 返回空列表使 MediaCodec 判定不支持，从而交给 FFmpeg 软解出声。
        // AAC/MP3 等核心解码器支持的格式仍走系统，不受影响。
        f.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
        return f;
    }

    /**
     * 该 MIME 是否已交由 FFmpeg 软解（此时不应再判为「无声音频」而换源）。
     * 仅当 FFmpeg 原生库可用且声明支持该格式时返回 true。
     */
    public static boolean isSoftDecodedByFfmpeg(String mime) {
        if (mime == null) return false;
        if (!MimeTypes.AUDIO_MPEG_L2.equals(mime) && !MimeTypes.AUDIO_MPEG_L1.equals(mime)) {
            return false;
        }
        try {
            return androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable()
                    && androidx.media3.decoder.ffmpeg.FfmpegLibrary.supportsFormat(mime);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 是否支持 4K：软解兜底时限制到 1080P 保证流畅 */
    public static int maxResolution(Device d) {
        if (d == null) return 1080;
        if (d.decoderAv1 || d.decoderHdr10 || d.hardwareCount > 0) return 2160;
        return 1080;
    }

    /** 厂商定制选择器：硬解排前、软解兜底，主硬解失败由 ExoPlayer 自动降级 */
    private static final class TvSelector implements MediaCodecSelector {
        private final Vendor mVendor;

        TvSelector(Context ctx) {
            mVendor = ctx == null ? Vendor.OTHER : vendor();
        }

        @Override
        public List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> getDecoderInfos(
                String mimeType, boolean requiresSecureDecoder, boolean requiresTunnelingDecoder)
                throws androidx.media3.exoplayer.mediacodec.MediaCodecUtil.DecoderQueryException {
            // MP2/MPEG-1 Layer I/II：电视上只有坏硬解 c2.mtk.mpeg.decoder（声明支持但输出静音），
            // 且无软解兜底。这里让 MediaCodec 判定「不支持」，交给 FFmpegAudioRenderer 软解出声。
            // 若 FFmpeg so 加载失败，FfmpegAudioRenderer 同样判不支持，最终由上层 silent 检测换源兜底。
            if (MimeTypes.AUDIO_MPEG_L2.equals(mimeType)
                    || MimeTypes.AUDIO_MPEG_L1.equals(mimeType)) {
                Api.debug(TAG + " select " + mimeType + " -> empty (delegate to FFmpeg)");
                return new ArrayList<>();
            }
            List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> raw =
                    MediaCodecSelector.DEFAULT.getDecoderInfos(
                            mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
            if (raw == null || raw.isEmpty()) return raw;
            // 视频才做厂商硬解优先排序；音频必须交给系统默认顺序。
            // 否则对 MP2(audio/mpeg-L2) 会把电视上声明支持但输出无声的坏硬解（如 c2.mtk.mpeg.decoder）
            // 用「硬解+100 / 厂商名+40」顶到软解之前，导致「有画面没声音」。AAC 走默认顺序正常。
            if (!isVideo(mimeType)) {
                StringBuilder all = new StringBuilder();
                for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo ci : raw) {
                    all.append(ci.name).append(ci.hardwareAccelerated ? "[HW]" : "[SW]").append(",");
                }
                Api.debug(TAG + " select " + mimeType + " audio:default -> " + all);
                return raw;
            }
            Map<String, Integer> rank = preferredNames(mimeType);
            List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> sorted = new ArrayList<>(raw);
            sorted.sort((a, b) -> score(b, rank) - score(a, rank));
            Api.debug(TAG + " select " + mimeType + " -> "
                    + (sorted.isEmpty() ? "none" : sorted.get(0).name));
            return sorted;
        }

        private int score(androidx.media3.exoplayer.mediacodec.MediaCodecInfo info,
                          Map<String, Integer> rank) {
            int s = info.hardwareAccelerated ? 100 : 0;
            if (info.softwareOnly) s -= 30;
            String n = info.name.toLowerCase(Locale.US);
            for (Map.Entry<String, Integer> e : rank.entrySet()) {
                if (n.contains(e.getKey())) s += e.getValue();
            }
            return s;
        }

        /** 按厂商与片源给出首选解码器关键词，命中越多排名越前 */
        private Map<String, Integer> preferredNames(String mimeType) {
            Map<String, Integer> rank = new LinkedHashMap<>();
            if (isDolby(mimeType)) {
                rank.put("dolby", 60);
                rank.put("dv", 20);
            }
            switch (mVendor) {
                case VIDAA:
                case HISENSE:
                    rank.put("mtk", 40);
                    rank.put("mt", 24);
                    rank.put("hisi", 20);
                    break;
                case XIAOMI:
                    rank.put("qcom", 40);
                    rank.put("mtk", 32);
                    rank.put("amlogic", 24);
                    break;
                case TCL:
                case FFALCON:
                    rank.put("amlogic", 40);
                    rank.put("mtk", 28);
                    break;
                default:
                    rank.put("qcom", 20);
                    rank.put("mtk", 18);
                    break;
            }
            if (MimeTypes.VIDEO_H265.equals(mimeType)) rank.put("hevc", 20);
            if (MimeTypes.VIDEO_AV1.equals(mimeType)) rank.put("av1", 20);
            return rank;
        }
    }

    private static boolean isHardware(MediaCodecInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return info.isHardwareAccelerated();
        String n = info.getName().toLowerCase(Locale.US);
        return !n.startsWith("omx.google") && !n.startsWith("c2.android");
    }

    private static boolean isVideo(String mime) {
        return mime != null && mime.startsWith("video/");
    }

    private static boolean isDolby(String mime) {
        return mime != null && (mime.toLowerCase(Locale.US).contains("dolby")
                || MimeTypes.VIDEO_DOLBY_VISION.equals(mime));
    }

    private static boolean hasHdr10(MediaCodecInfo.CodecCapabilities cap) {
        MediaCodecInfo.CodecProfileLevel[] levels = cap.profileLevels;
        if (levels == null) return false;
        for (MediaCodecInfo.CodecProfileLevel p : levels) {
            if (p.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
                    || p.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10
                    || p.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
                    || p.profile == MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR
                    || p.profile == MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR10Plus) {
                return true;
            }
        }
        return false;
    }
}
