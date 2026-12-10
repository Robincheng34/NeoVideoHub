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

target_link_libraries(ncnn_ai
        ncnn
        android
        jnigraphics
        log)
