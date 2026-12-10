# MP2 无声源 FFmpeg 软解接入报告

日期：2026-12-10
设备：Hisense VIDAA_TV / mt5877 / Android 14（192.168.0.22:5555）
状态：**根因已定位，FFmpeg 软解已完整接入并真机验证通过**

---

## 一、问题与目标

直播中部分频道"有画面没声音"。阶段 3 的 D6 只是做"检测无声源后换源跳过"，属于绕过，未根治。
本次目标：**让 MP2（audio/mpeg-L2）音轨真正出声**，而不是换源。

## 二、根因（真机证据）

系统 Codec 列表（`dumpsys media.player`）：

| 音轨 | 本机解码器 | 结果 |
|---|---|---|
| `audio/mpeg-L2`（MP2） | **仅** `c2.mtk.mpeg.decoder`（vendor 硬解，rank 8，无软解） | 声明支持但输出静音（MTK 固件缺陷） |
| `audio/mpeg`（MP3） | `c2.android.mp3.decoder`（软解） | 正常 |
| `audio/mp4a-latm`（AAC） | `c2.android.aac.decoder`（软解） | 正常 |

结论：MP2 在本机**没有任何软解兜底**，唯一解码器是输出静音的坏硬解。App 层再怎么调 MediaCodec 选择顺序都无效——候选只有一个。这是阶段 3 只能"换源跳过"的根本原因。

## 三、方案可行性验证（本机 + 源码双重确认）

1. **Media3 官方 FFmpeg 扩展源码**（`FfmpegLibrary.getCodecName()`，v1.5.1）：
   `AUDIO_MPEG_L1` / `AUDIO_MPEG_L2` / `AUDIO_MPEG` 全部映射到 FFmpeg 的 `"mp3"` decoder。
2. **本机 FFmpeg 实测**：用 mp3 decoder 解 MP2，输出与 mp2 decoder **逐字节一致**，`mean_volume=-24dB`（非静音）。
   证明 FFmpeg 的 "mp3" decoder 可正确解 MPEG-1 Layer II。
3. **构建环境**：NDK 27（含 make/clang）、cmake+ninja、arm64-v8a，项目已有 native so 先例。

方案成立：引入 FFmpeg 软解，让 MP2 走 FFmpeg 的 mp3 decoder 出 PCM。

## 四、接入方案

架构（核心是让 MediaCodec 判定"不支持 MP2"，从而把该音轨让给 FFmpeg）：

```
MP2 音轨 → TvSelector 对 audio/mpeg-L2 返回空列表
         → MediaCodecAudioRenderer 判定不支持 → 跳过
         → FfmpegAudioRenderer 接管（EXTENSION_RENDERER_MODE_ON）
         → FFmpeg mp2 软解 → PCM → AudioTrack 出声
```

AAC / MP3 等核心解码器支持的格式仍走系统，完全不受影响。

### 改动清单

**Native（新编译）**
- FFmpeg 6.0，LGPL 2.1+，最小配置：`mp1/mp2/mp3/mp3float` decoder + `swresample`
- 产出 `libffmpegJNI.so`（2.4MB，ELF64 AArch64），导出 9 个 JNI 符号
- 位置：`app/src/main/jniLibs/arm64-v8a/libffmpegJNI.so`

**Java（新增，官方 Apache 2.0 源码）**
- `app/src/main/java/androidx/media3/decoder/ffmpeg/` 下 4 个类：
  `FfmpegLibrary` / `FfmpegAudioDecoder` / `FfmpegAudioRenderer` / `FfmpegDecoderException`
- 保留官方包名（DefaultRenderersFactory 以反射类名 `androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer` 加载）
- 仅移除 checkerframework 注解依赖（项目未引入该 annotation）

**修改**
- `TvCodec.java`
  - `renderersFactory()`：`setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)`
  - `TvSelector.getDecoderInfos()`：对 `audio/mpeg-L1/L2` 返回空列表，委派 FFmpeg
  - 新增 `isSoftDecodedByFfmpeg(mime)`：判断某 MIME 是否已由 FFmpeg 接管
- `PlaybackActivity.java`
  - `inspectAudioTracks()`：FFmpeg 已接管的 MP2/L1 **不再判为无声源**（否则会"刚解出声就换源"）

**兼容与兜底**：若 FFmpeg so 加载失败，`FfmpegAudioRenderer` 同样判不支持，最终由既有 silent 检测 + 换源逻辑兜底，不会崩、不会卡死。

## 五、真机验证（决定性证据）

测试源：CCTV4美洲 `http://39.77.159.206:4002/rtp/239.253.254.187:8000`（MP2 音轨）

```
TvCodec select audio/mpeg-L2 -> empty (delegate to FFmpeg)       ← MP2 交给 FFmpeg
audio tracks[{sample=audio/mpeg-L2 ch=2 sel=true}] silent=false  ← 不再误判无声
live first frame rendered in 1336ms                              ← 画面正常
playback ready in 1377ms                                         ← 无崩溃、无换源
```

系统级"真的出声"证据（`dumpsys audio`）：
```
AudioPlaybackConfiguration ... u/pid:10080/29486 state:started
  attr: usage=USAGE_MEDIA ... channelMask=0x3 sampleRate=48000
```
app 进程存在 **state:started** 的 AudioTrack，48kHz 双声道 PCM 输出——即 FFmpeg 解出的音频正在播放。

- 持续播放 20+ 秒稳定，无音频错误、无自动换源，进程存活
- 画面正常（截图：`p2_debug/ffmpeg_mp2_verify.png`，CCTV4美洲电视剧画面带字幕）
- AAC 回归正常（CCTV1/CCTV2 首帧 1.5~2.6s，走系统解码不受影响）

## 六、回归

- `gradlew testDebugUnitTest assembleDebug`：**BUILD SUCCESSFUL**
- 单测 24 项全过（LiveMetrics 6 + LivePlayLogic 15 + VendorFeatureLogic 3），0 失败
- APK 38MB（含 libffmpegJNI.so 2.4MB），安装正常
- 最终版（移除临时诊断、恢复 Manifest）再次真机验证：CCTV4K（MP2）同样 `silent=false` + 首帧 1714ms + AudioTrack started

## 七、其他软解格式评估

对 1091 个直播源批量探测音轨编码（已响应样本）：

| 编码 | 数量 | 本机解码器 | 结论 |
|---|---|---|---|
| **mp2** | 118 | 仅坏硬解 | ✅ 本次已接入 FFmpeg 软解 |
| aac | 118 | `c2.android.aac.decoder` 软解 | ✅ 正常，无需处理 |
| ac3 | 3 | `c2.mtk.ac3.decoder`（厂商硬解，无软解兜底） | ⚠️ 潜在风险，暂不接入 |

**关于 AC3/E-AC3**：同样只有 MTK 厂商硬解、无软解兜底，理论上存在与 MP2 相同的静音风险。但：
- 直播源中仅 3 个（占比极小），且**尚无真机静音证据**（不像 MP2 有明确日志）
- 当前 FFmpeg so 未编译 ac3/eac3 decoder

**后续如需接入 AC3**：重新 configure 时加 `--enable-decoder=ac3 --enable-decoder=eac3`，重编 so；再在 `TvSelector` 增加对 `audio/ac3`/`audio/eac3` 返回空列表，`FfmpegLibrary` 已原生支持这两个 MIME 的映射。工作量约等于本次的一半（无需改 Java 层）。建议先真机确认那 3 个 AC3 源确实无声再动手。

## 八、构建复现（FFmpeg so）

若要重编 so，关键步骤（避免踩坑）：
1. FFmpeg 6.0 源码；用 `--target-os=android --arch=aarch64 --cpu=armv8-a`
2. `--disable-everything` + `--enable-decoder=mp1/mp2/mp3/mp3float` + `--enable-swresample`
3. Windows 下 configure 需 `TMPDIR` 指向可写目录 + `uname` 包装脚本返回 Linux（否则误判 host=mingw 去找 windows.h）
4. 头文件目录需剔除根目录的 `version` 文件（否则与 C++ `<version>` 冲突），只保留 `libavcodec/libavutil/libswresample`
5. JNI 用 Media3 v1.5.1 的 `ffmpeg_jni.cc` + 改造后的 `CMakeLists.txt`，cmake 用 `-G Ninja` + NDK toolchain
6. 产物 `libffmpegJNI.so` 放入 `app/src/main/jniLibs/arm64-v8a/`
