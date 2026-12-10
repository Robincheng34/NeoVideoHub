#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>

#include <cstring>
#include <vector>

#include "AiEngine.h"

#define LOG_TAG "NcnnAi"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

extern "C" {

/** 初始化：modelDir 为模型私有目录绝对路径，gpuIndex 为 Vulkan 设备序号（-1=纯CPU） */
JNIEXPORT jint JNICALL
Java_com_sourcehub_tv_AiSuperRes_nativeInit(JNIEnv* env, jclass,
                                            jstring jModelDir, jint gpuIndex) {
    const char* dir = env->GetStringUTFChars(jModelDir, nullptr);
    if (dir == nullptr) return -9;
    int rc = AiEngine::instance().init(dir, gpuIndex);
    env->ReleaseStringUTFChars(jModelDir, dir);
    LOGI("nativeInit rc=%d gpu=%d", rc, gpuIndex);
    return rc;
}

JNIEXPORT jboolean JNICALL
Java_com_sourcehub_tv_AiSuperRes_nativeIsReady(JNIEnv*, jclass) {
    return AiEngine::instance().isReady() ? JNI_TRUE : JNI_FALSE;
}

/**
 * 超分：输入 ARGB_8888 Bitmap，返回新Bitmap（尺寸由模型实际输出决定）。
 * 通过 AndroidBitmap_lockPixels 直接访问像素，避免 JNI 数组往返拷贝。
 */
JNIEXPORT jobject JNICALL
Java_com_sourcehub_tv_AiSuperRes_nativeSuperRes(JNIEnv* env, jclass,
                                                jobject jSrc, jint mode) {
    AndroidBitmapInfo srcInfo;
    if (AndroidBitmap_getInfo(env, jSrc, &srcInfo) < 0) return nullptr;
    int w = static_cast<int>(srcInfo.width);
    int h = static_cast<int>(srcInfo.height);
    if (w <= 0 || h <= 0) return nullptr;

    void* srcPixels = nullptr;
    if (AndroidBitmap_lockPixels(env, jSrc, &srcPixels) < 0) return nullptr;
    std::vector<unsigned char> bgr(static_cast<size_t>(w) * h * 3);
    const unsigned char* src = static_cast<const unsigned char*>(srcPixels);
    for (int i = 0, j = 0; i < w * h; ++i, src += 4, j += 3) {
        bgr[j] = src[0];
        bgr[j + 1] = src[1];
        bgr[j + 2] = src[2];
    }
    AndroidBitmap_unlockPixels(env, jSrc);

    std::vector<unsigned char> out;
    int outW = 0;
    int outH = 0;
    if (AiEngine::instance().superRes(bgr.data(), w, h, mode, out, outW, outH) != 0) {
        return nullptr;
    }

    jclass bitmapClass = env->FindClass("android/graphics/Bitmap");
    jmethodID create = env->GetStaticMethodID(bitmapClass, "createBitmap",
            "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
    jclass configClass = env->FindClass("android/graphics/Bitmap$Config");
    jfieldID argb = env->GetStaticFieldID(configClass, "ARGB_8888",
            "Landroid/graphics/Bitmap$Config;");
    jobject config = env->GetStaticObjectField(configClass, argb);
    jobject jDst = env->CallStaticObjectMethod(bitmapClass, create, outW, outH, config);

    void* dstPixels = nullptr;
    if (AndroidBitmap_lockPixels(env, jDst, &dstPixels) < 0) return nullptr;
    unsigned char* dst = static_cast<unsigned char*>(dstPixels);
    for (int i = 0, j = 0; i < outW * outH; ++i, dst += 4, j += 3) {
        dst[0] = out[j];
        dst[1] = out[j + 1];
        dst[2] = out[j + 2];
        dst[3] = 255;
    }
    AndroidBitmap_unlockPixels(env, jDst);
    return jDst;
}

JNIEXPORT jint JNICALL
Java_com_sourcehub_tv_AiSuperRes_nativeLastCostMs(JNIEnv*, jclass) {
    return AiEngine::instance().lastCostMs();
}

JNIEXPORT void JNICALL
Java_com_sourcehub_tv_AiSuperRes_nativeRelease(JNIEnv*, jclass) {
    AiEngine::instance().release();
}

} // extern "C"
