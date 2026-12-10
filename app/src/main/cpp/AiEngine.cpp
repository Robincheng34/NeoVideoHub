#include "AiEngine.h"

#include <algorithm>
#include <chrono>
#include <cstring>

#include <android/log.h>
#include <cstdio>
#include <string>
#include "ncnn/platform.h"

namespace {

/**
 * 诊断打点开关：默认关闭（零性能开销）。定位 ncnn 卡死时置 1 重编，
 * 阶段日志写入 app 私有目录 files/ai_diag.log（TV 上 logcat 不可读）。
 * 详见 P2_ncnn卡死_诊断报告.md。
 */
constexpr bool kDiagnostics = false;

std::string gDiagPath;
void diag(const char* tag) {
    if (!kDiagnostics) return;
    __android_log_print(ANDROID_LOG_INFO, "NcnnAi", "%s", tag);
    if (gDiagPath.empty()) return;
    FILE* f = fopen(gDiagPath.c_str(), "a");
    if (!f) return;
    fprintf(f, "%s\n", tag);
    fclose(f);
}

/** 三档 CUGAN 模型文件名（models-se 目录） */
const char* kParamNames[3] = {
        "up2x-conservative.param",
        "up2x-no-denoise.param",
        "up2x-denoise3x.param"
};
const char* kBinNames[3] = {
        "up2x-conservative.bin",
        "up2x-no-denoise.bin",
        "up2x-denoise3x.bin"
};

/** 把 float 平面 BGR 转为交错 BGR 字节，值域从 [0,1] 映射到 [0,255] */
void floatPlanesToBgr(const ncnn::Mat& out, unsigned char* dst, int w, int h) {
    const int plane = w * h;
    for (int c = 0; c < 3; ++c) {
        const float* src = out.channel(c);
        for (int i = 0; i < plane; ++i) {
            float v = src[i] * 255.f;
            dst[i * 3 + c] = static_cast<unsigned char>(
                    v < 0.f ? 0 : (v > 255.f ? 255 : v));
        }
    }
}

/** 分阶段计时：把超分流程拆成若干打点，无需 root 即可定位卡在哪个阶段 */
struct StageTimer {
    std::chrono::steady_clock::time_point t0;
    int mode;
    int w;
    int h;
    StageTimer(int m, int ww, int hh)
        : t0(std::chrono::steady_clock::now()), mode(m), w(ww), h(hh) {}
    void mark(const char* name) const {
        if (!kDiagnostics) return;
        long us = static_cast<long>(std::chrono::duration_cast<std::chrono::microseconds>(
                std::chrono::steady_clock::now() - t0).count());
        char buf[128];
        snprintf(buf, sizeof(buf), "STG m=%d %dx%d %-20s +%ldus", mode, w, h, name, us);
        diag(buf);
    }
};

} // namespace

AiEngine& AiEngine::instance() {
    static AiEngine engine;
    return engine;
}

int AiEngine::init(const std::string& modelDir, int gpuIndex) {
    std::lock_guard<std::mutex> lock(mMutex);
    if (mReady) return 0;
    // modelDir 形如 /data/data/<pkg>/files/models/cugan，诊断文件写到同级 files/
    size_t pos = modelDir.find("/files/");
    if (pos != std::string::npos) {
        gDiagPath = modelDir.substr(0, pos + 7) + "ai_diag.log";
    }
    char buf[96];
    snprintf(buf, sizeof(buf), "INIT begin gpu=%d", gpuIndex);
    diag(buf);

    for (int i = 0; i < 3; ++i) {
        mNets[i].opt.use_vulkan_compute = gpuIndex >= 0;
        mNets[i].opt.use_fp16_storage = false;
        mNets[i].opt.use_fp16_arithmetic = false;
        mNets[i].opt.num_threads = 4;
        if (gpuIndex >= 0) {
            mNets[i].set_vulkan_device(gpuIndex);
        }
        snprintf(buf, sizeof(buf), "INIT net%d opt set", i);
        diag(buf);
        std::string param = modelDir + "/" + kParamNames[i];
        std::string bin = modelDir + "/" + kBinNames[i];
        if (mNets[i].load_param(param.c_str()) != 0) {
            snprintf(buf, sizeof(buf), "INIT net%d load_param FAIL", i);
            diag(buf);
            return -1;
        }
        snprintf(buf, sizeof(buf), "INIT net%d param ok", i);
        diag(buf);
        if (mNets[i].load_model(bin.c_str()) != 0) {
            snprintf(buf, sizeof(buf), "INIT net%d load_model FAIL", i);
            diag(buf);
            return -2;
        }
        snprintf(buf, sizeof(buf), "INIT net%d model ok", i);
        diag(buf);
        mLoaded[i] = true;
    }
    mReady = true;
    diag("INIT done");
    return 0;
}

int AiEngine::superRes(const unsigned char* src, int w, int h, int mode,
                       std::vector<unsigned char>& dst, int& outW, int& outH) {
    std::lock_guard<std::mutex> lock(mMutex);
    if (!mReady || mode < 0 || mode > 2) return -1;

    auto start = std::chrono::steady_clock::now();
    StageTimer st(mode, w, h);
    st.mark("enter");
    int scale = scaleOf(mode);
    int sw = w * scale;
    int sh = h * scale;

    ncnn::Mat out;
    ncnn::Mat in = ncnn::Mat::from_pixels_resize(src, ncnn::Mat::PIXEL_BGR,
                                                 w, h, sw, sh);
    st.mark("from_pixels_resize");
    const float norm[3] = {1.f / 255.f, 1.f / 255.f, 1.f / 255.f};
    in.substract_mean_normalize(0, norm);
    st.mark("normalize");

    ncnn::Extractor ex = mNets[mode].create_extractor();
    st.mark("create_extractor");
    ex.input("in0", in);
    st.mark("ex_input");

    if (ex.extract("out0", out) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, "NcnnAi", "extract out0 fail mode=%d", mode);
        return -3;
    }
    st.mark("ex_extract");

    if (out.c < 3 || out.w <= 0 || out.h <= 0) {
        __android_log_print(ANDROID_LOG_ERROR, "NcnnAi", "bad out dims c=%d w=%d h=%d",
                out.c, out.w, out.h);
        return -4;
    }
    outW = out.w;
    outH = out.h;

    dst.resize(static_cast<size_t>(outW) * outH * 3);
    floatPlanesToBgr(out, dst.data(), outW, outH);
    st.mark("write_bgr");

    auto end = std::chrono::steady_clock::now();
    mLastCost = static_cast<int>(std::chrono::duration_cast<std::chrono::milliseconds>(
            end - start).count());
    return 0;
}

void AiEngine::release() {
    std::lock_guard<std::mutex> lock(mMutex);
    for (int i = 0; i < 3; ++i) {
        if (mLoaded[i]) {
            mNets[i].clear();
            mLoaded[i] = false;
        }
    }
    mReady = false;
}
