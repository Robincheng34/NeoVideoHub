package com.sourcehub.tv;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * AI 超分桥接层：加载 ncnn 原生库，把 assets 模型解压到私有目录，提供 Bitmap 超分接口。
 * 模型只解压一次，Net 在 native 层池化，逐帧调用零重复加载。
 */
public final class AiSuperRes {
    private static final String LIB = "ncnn_ai";
    private static final String MODEL_DIR = "models/cugan";
    private static final String[] MODEL_FILES = {
            "up2x-conservative.param", "up2x-conservative.bin",
            "up2x-no-denoise.param", "up2x-no-denoise.bin",
            "up2x-denoise3x.param", "up2x-denoise3x.bin"
    };
    private static boolean sLoaded;
    private static boolean sForceCpu;

    private AiSuperRes() {}

    /** 自检用：强制 CPU 推理，绕过 Vulkan 兼容性问题 */
    public static void forceCpuForTest() {
        sForceCpu = true;
    }

    /** 初始化：加载 so + 解压模型 + native 加载，返回 0 成功 */
    public static int init(Context ctx) {
        if (!sLoaded) {
            try {
                System.loadLibrary(LIB);
                sLoaded = true;
            } catch (UnsatisfiedLinkError e) {
                Api.debug("AiSuperRes loadLibrary fail " + e.getMessage());
                return -1;
            }
        }
        if (nativeIsReady()) return 0;
        File dir = extractModels(ctx);
        if (dir == null) return -2;
        int rc = nativeInit(dir.getAbsolutePath(),
                (!sForceCpu && QualitySettings.vulkanCompute(ctx)) ? 0 : -1);
        Api.debug("AiSuperRes init rc=" + rc + " dir=" + dir.getAbsolutePath());
        return rc;
    }

    /** 超分：src ARGB_8888，返回放大后的新 Bitmap（尺寸由模型决定）；失败返回 null */
    public static Bitmap superRes(Bitmap src, int mode) {
        if (src == null || !nativeIsReady()) return null;
        return nativeSuperRes(src, mode);
    }

    public static boolean isReady() {
        return sLoaded && nativeIsReady();
    }

    public static int lastCostMs() {
        return nativeLastCostMs();
    }

    public static void release() {
        nativeRelease();
    }

    private static File extractModels(Context ctx) {
        File dir = new File(ctx.getFilesDir(), MODEL_DIR);
        boolean complete = dir.isDirectory();
        if (complete) {
            for (String name : MODEL_FILES) {
                if (!new File(dir, name).exists()) {
                    complete = false;
                    break;
                }
            }
        }
        if (complete) return dir;
        if (!dir.exists() && !dir.mkdirs()) return null;

        try {
            for (String name : MODEL_FILES) {
                String asset = "models/cugan/" + name;
                try (InputStream in = ctx.getAssets().open(asset);
                     OutputStream out = new FileOutputStream(new File(dir, name))) {
                    byte[] buf = new byte[16 * 1024];
                    int len;
                    while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
                }
            }
            return dir;
        } catch (IOException e) {
            Api.debug("AiSuperRes extract fail " + e.getMessage());
            return null;
        }
    }

    private static native int nativeInit(String modelDir, int gpuIndex);
    private static native boolean nativeIsReady();
    private static native Bitmap nativeSuperRes(Bitmap src, int mode);
    private static native int nativeLastCostMs();
    private static native void nativeRelease();
}
