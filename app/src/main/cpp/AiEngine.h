#ifndef SOURCEHUB_AI_ENGINE_H
#define SOURCEHUB_AI_ENGINE_H

#include <string>
#include <vector>
#include <mutex>
#include "ncnn/net.h"

/**
 * AI 推理引擎：持有池化的 ncnn Net 与 Vulkan 资源，供 JNI 层逐帧调用。
 * 一个进程单例，Net 只加载一次模型，Mat 缓冲区复用，避免逐帧分配。
 */
class AiEngine {
public:
    static AiEngine& instance();

    /** 从私有目录加载三档 CUGAN 模型；modelDir 为包含 param/bin 的目录 */
    int init(const std::string& modelDir, int gpuIndex);

    /** 是否已初始化 */
    bool isReady() const { return mReady; }

    /** 超分推理：src(BGR, w*h*3) → dst(BGR, w*scale*h*scale*3)，返回耗时 ms */
    int superRes(const unsigned char* src, int w, int h, int mode,
                 std::vector<unsigned char>& dst, int& outW, int& outH);

    /** 释放模型与 Vulkan 资源 */
    void release();

    /** 最近一次推理耗时（ms） */
    int lastCostMs() const { return mLastCost; }

private:
    AiEngine() = default;
    AiEngine(const AiEngine&) = delete;
    AiEngine& operator=(const AiEngine&) = delete;

    ncnn::Net mNets[3];
    bool mLoaded[3] = {false, false, false};
    bool mReady = false;
    int mLastCost = 0;
    std::mutex mMutex;

    /** 当前档位对应的 scale：mode 0=2x保守 1=2x不降噪 2=2x强降噪，均为 2 倍 */
    static int scaleOf(int mode) { return 2; }
};

#endif
