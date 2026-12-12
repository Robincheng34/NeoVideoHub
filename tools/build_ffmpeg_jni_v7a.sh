#!/bin/bash
# ============================================================================
# 为 armeabi-v7a（32 位）构建 libffmpegJNI.so
# ----------------------------------------------------------------------------
# 背景：项目原本只打 arm64-v8a，纯 32 位电视（Amlogic T962/T972 等
# abilist64 为空、zygote32）会 INSTALL_FAILED_NO_MATCHING_ABIS(res=-113)。
# 32 位化需要同 ABI 的 FFmpeg 软解库，否则 MP2/MP3 音频软解链路整条缺失。
#
# 复用 Media3 1.5.1 官方方案（与 arm64 版同一配方，仅换 arch/cpu）：
#   1) FFmpeg 6.0 源码 → configure --target-os=android --arch=arm --cpu=armv7-a
#      → 静态库 android-libs/armeabi-v7a/{libavcodec,libavutil,libswresample}.a
#   2) Media3 官方 ffmpeg_jni.cc + CMakeLists.txt → libffmpegJNI.so
#
# Windows/msys 注意点（arm64 那次已踩通，这里一并固化）：
#   - make 用 NDK 自带的 GNU Make（系统里没有 make）
#   - configure 里 uname 返回 MINGW64_NT 会被误判 host，用 shim 返回 Linux
#   - NDK 不提供 armv7a-...-cc 包装，只给 -clang，需显式 --cc
#   - 剔除源码根目录的 version 文件（与 C++ <version> 头冲突）
#
# 用法：SOURCEHUB_FFMPEG_DIR=/e/tmp32/ffbuild bash tools/build_ffmpeg_jni_v7a.sh [stage]
#   stage = ffmpeg | jni | all（默认 all）
# ============================================================================
set -euo pipefail

WORK="${SOURCEHUB_FFMPEG_DIR:-/e/tmp32/ffbuild}"
NDK="${SOURCEHUB_NDK:-/d/Android/Sdk/ndk/27.0.12077973}"
HOST=windows-x86_64
API=21
ABI=armeabi-v7a
DECODERS=(mp1 mp2 mp3 mp3adu mp3adufloat mp3float mp3on4 mp3on4float)
JOBS="${SOURCEHUB_JOBS:-8}"
SRC_TARBALL="${SOURCEHUB_FFMPEG_TARBALL:-/e/tmp32/ffmpeg-6.0.tar.xz}"
JNI_SRC="${SOURCEHUB_MEDIA3_JNI:-/e/tmp32/ff_ffmpeg_jni.cc}"
JNI_CMAKE="${SOURCEHUB_MEDIA3_CMAKE:-/e/tmp32/ff_CMakeLists.txt}"

export TMPDIR="$WORK/tmp"
mkdir -p "$TMPDIR" "$WORK/shims" "$WORK/jni/ffmpeg"

# ---- uname shim：让 configure 认为宿主是 Linux ----
if [ ! -x "$WORK/shims/uname" ]; then
  printf '#!/bin/sh\ncase "$1" in\n  -s|"") echo Linux;;\n  -m) echo armv7l;;\n  -r) echo 5.15.0;;\n  *) echo Linux;;\nesac\n' > "$WORK/shims/uname"
  chmod +x "$WORK/shims/uname"
fi
export PATH="$WORK/shims:$NDK/prebuilt/$HOST/bin:$PATH"

FF="$WORK/ffmpeg-6.0"
STAGE="${1:-all}"

# ============================ stage 1: 编 FFmpeg 静态库 ======================
build_ffmpeg() {
  if [ ! -d "$FF" ]; then
    echo "[ffmpeg] 解压源码 $SRC_TARBALL"
    python - "$SRC_TARBALL" "$WORK" <<'PY'
import tarfile, sys, os
src, dst = sys.argv[1], sys.argv[2]
with tarfile.open(src, "r:xz") as t:
    t.extractall(dst)
print("extracted ->", os.path.join(dst, "ffmpeg-6.0"))
PY
  fi
  cd "$FF"
  # C++ <version> 头冲突：根目录 version 文件改名
  [ -f version ] && mv -f version ffmpeg_version.txt || true

  local CC="$NDK/toolchains/llvm/prebuilt/$HOST/bin/armv7a-linux-androideabi${API}-clang"
  [ -e "$CC" ] || { echo "找不到 NDK clang 包装：$CC"; exit 1; }

  echo "[ffmpeg] configure ($ABI / api $API / -j$JOBS)"
  ./configure \
    --prefix="$WORK/jni/ffmpeg" \
    --libdir=android-libs/$ABI \
    --arch=arm \
    --cpu=armv7-a \
    --target-os=android \
    --cross-prefix="$NDK/toolchains/llvm/prebuilt/$HOST/bin/armv7a-linux-androideabi${API}-" \
    --cc="$CC" \
    --nm="$NDK/toolchains/llvm/prebuilt/$HOST/bin/llvm-nm" \
    --ar="$NDK/toolchains/llvm/prebuilt/$HOST/bin/llvm-ar" \
    --ranlib="$NDK/toolchains/llvm/prebuilt/$HOST/bin/llvm-ranlib" \
    --strip="$NDK/toolchains/llvm/prebuilt/$HOST/bin/llvm-strip" \
    --extra-cflags="-march=armv7-a -mfloat-abi=softfp -fPIC" \
    --extra-ldflags="-Wl,--fix-cortex-a8" \
    --enable-static --disable-shared --disable-doc --disable-programs \
    --disable-everything --disable-avdevice --disable-avformat --disable-swscale \
    --disable-postproc --disable-avfilter --disable-symver --enable-swresample \
    --extra-ldexeflags=-pie --disable-v4l2-m2m --disable-vulkan --disable-lzma \
    --disable-bzlib --disable-zlib --disable-iconv \
    $(for d in "${DECODERS[@]}"; do printf -- '--enable-decoder=%s ' "$d"; done) \
    > "$WORK/configure_v7a.log" 2>&1 || { tail -30 "$WORK/configure_v7a.log"; exit 1; }
  echo "[ffmpeg] configure OK"
  make -j"$JOBS" > "$WORK/make_v7a.log" 2>&1
  echo "[ffmpeg] make OK"
  make install-libs > "$WORK/install_v7a.log" 2>&1
  ls -la "$WORK/jni/ffmpeg/android-libs/$ABI"
}

# ============================ stage 2: 编 libffmpegJNI.so ===================
build_jni() {
  local J="$WORK/jni"
  # 官方 CMakeLists 期望：<jni>/ffmpeg/{libavcodec,libavutil,libswresample}/*.h
  #                        <jni>/ffmpeg/android-libs/<ABI>/lib*.a
  # 而 --libdir 是相对路径，install-libs 会把库落在源码树里，这里统一装配。
  mkdir -p "$J/ffmpeg/android-libs/$ABI"
  cp -f "$FF/android-libs/$ABI"/*.a "$J/ffmpeg/android-libs/$ABI/" 2>/dev/null \
    || cp -f "$WORK/jni/ffmpeg-6.0/android-libs/$ABI"/*.a "$J/ffmpeg/android-libs/$ABI/"
  for d in libavcodec libavutil libswresample; do
    rm -rf "$J/ffmpeg/$d"
    cp -r "$FF/$d" "$J/ffmpeg/$d"
  done
  # 剔除 ffmpeg 根目录 version 文件（与 C++ <version> 头冲突，arm64 那次踩过）
  rm -f "$J/ffmpeg/version"
  echo "[jni] 装配：$(ls "$J/ffmpeg/android-libs/$ABI" | tr '\n' ' ')"
  cp -f "$JNI_CMAKE" "$J/CMakeLists.txt"
  cp -f "$JNI_SRC" "$J/ffmpeg_jni.cc"
  rm -rf "$J/build_v7a"
  local CMAKE=/d/Android/Sdk/cmake/3.22.1/bin/cmake.exe
  local NINJA="$(command -v ninja)"
  "$CMAKE" -S "$J" -B "$J/build_v7a" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=$ABI -DANDROID_PLATFORM=android-$API -DANDROID_STL=c++_static \
    -DCMAKE_MAKE_PROGRAM="$NINJA" -DCMAKE_BUILD_TYPE=Release \
    > "$WORK/cmake_v7a.log" 2>&1
  "$CMAKE" --build "$J/build_v7a" --target ffmpegJNI -j "$JOBS" >> "$WORK/cmake_v7a.log" 2>&1
  local SO="$J/build_v7a/libffmpegJNI.so"
  [ -f "$SO" ] || { tail -30 "$WORK/cmake_v7a.log"; echo "没产出 so"; exit 1; }
  echo "[jni] libffmpegJNI.so ($ABI) = $(wc -c < "$SO") bytes"
  if [ -n "${SOURCEHUB_DST:-}" ]; then
    mkdir -p "$SOURCEHUB_DST"
    cp -f "$SO" "$SOURCEHUB_DST/libffmpegJNI.so"
    echo "[jni] -> $SOURCEHUB_DST/libffmpegJNI.so"
  fi
}

case "$STAGE" in
  ffmpeg) build_ffmpeg ;;
  jni)    build_jni ;;
  all)    build_ffmpeg; build_jni ;;
  *) echo "stage 参数应为 ffmpeg|jni|all"; exit 2 ;;
esac
echo "DONE $STAGE"
