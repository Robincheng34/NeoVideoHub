cmake_minimum_required(VERSION 3.22.1)
project(ncnn_ai)

set(CMAKE_CXX_STANDARD 17)
set(NCNN_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/third_party/ncnn)

add_library(ncnn SHARED IMPORTED)
set_target_properties(ncnn PROPERTIES
        IMPORTED_LOCATION ${NCNN_ROOT}/lib/${ANDROID_ABI}/libncnn.so)

add_library(ncnn_ai SHARED
        ncnn_ai.cpp
        AiEngine.cpp)

target_include_directories(ncnn_ai PRIVATE ${NCNN_ROOT}/include)

# Android 15+/16KB 页设备要求：so 的 LOAD 段必须 16KB(0x4000) 对齐，
# 否则 16KB 页机型（如骁龙8至尊/Android 17）报「ELF 文件对齐检查失败」。
# max-page-size 让链接器按 16KB 排段，common-page-size 配合避免内部页混杂。
target_compile_options(ncnn_ai PRIVATE -ffunction-sections -fdata-sections)
target_link_options(ncnn_ai PRIVATE
        -Wl,-z,max-page-size=16384
        -Wl,-z,common-page-size=16384)

target_link_libraries(ncnn_ai
        ncnn
        android
        jnigraphics
        log)
