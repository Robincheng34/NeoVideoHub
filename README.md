# Neo video Hub

> 一款面向 Android TV / 电视盒子的直播 + 点播客户端，采用 Leanback 风格设计，遥控器全程可操作，同时兼容手机触摸。
>
> 源码仓库：`Robincheng34/NeoVideoHub`（公开） · 下载镜像：`Robincheng34/NeoVideoHub-apk`（公开）

---

## 一、它能做什么

| 场景 | 能力 |
|---|---|
| **直播** | M3U 订阅解析、频道分组（央视/卫视/地方三级导航）、数字选台、记忆上次频道、多源冗余、秒开 |
| **点播** | 电影/电视剧/综艺/动漫/短剧分类、片库分区（蓝光片库 / 4K片库）、搜索、详情选集、播放历史与收藏 |
| **画质档位** | 详情组件条「蓝光 / 4K / 智能」三档实时切换：蓝光用普通源、4K 用实时 4K 源库、智能优先 4K 失败回退普通 |
| **画质增强** | 基础降噪（GLSL）、HDR/杜比视界识别与厂商调优、按设备档位自适应；AI 超分/插帧为可选探索项 |
| **投屏** | DLNA/自研投屏协议、扫码配对、手机与 TV 进度同步 |
| **电视适配** | 开机自启、遥控器焦点导航、厂商能力探测（VIDAA/TCL/MTK/晶晨等）、少儿模式 |

---

## 二、稳定性与自愈（本项目重点）

直播链路经过系统性工程化，问题能**自发现、自恢复**：

- **卡顿自愈**：播放中 position 停滞检测 + 分级恢复（原地重播 → 同频道换源 → 换台），带冷却防抖
- **卡顿根因治本**：选源优先 HLS、组播降权；「假活」震荡源（反复 READY↔BUFFERING）计数判死
- **网络自愈**：断网冻结卡顿检测避免误杀，网络恢复后自动重播当前频道
- **无声源处理**：MP2（audio/mpeg-L2）音轨走内置 FFmpeg 软解根治；检测豁免与坏硬解屏蔽
- **兜底体系**：动态兜底池（探活沉淀实测能播的源）+ 活源快照持久化 + 内置保底频道 + 全失败回到可播频道
- **可观测性**：`LiveMetrics` 埋点（首帧/卡顿/换源/断网/兜底），落 `files/debug.log` 与指标汇总
- **选源正确性**：稳定 key 记忆、失败频道退避、假活震荡判定、源质量可视化（面板可用源数/死链标记）

---

## 三、下载安装

**直接下载最新 APK（公开镜像，免登录）：**

| 设备 | 下载 |
| --- | --- |
| 32 位 SOC 电视（armeabi-v7a） | `NeoVideoHub-v1.1.0-32bit-armv7.apk` |
| 64 位 / 通用（arm64 + armv7） | `NeoVideoHub-v1.1.0-32bit-universal.apk` |

```
https://github.com/Robincheng34/NeoVideoHub-apk/releases/download/v1.1.0-32bit/NeoVideoHub-v1.1.0-32bit-armv7.apk
```

也可在 [NeoVideoHub-apk Releases](https://github.com/Robincheng34/NeoVideoHub-apk/releases) 页面下载。

- 当前版本：**v1.1.0**（versionCode 2，含 32 位 SOC 适配 + 遥控器整栏导航修复）
- 包名：`com.sourcehub.tv`（保持不变，可覆盖安装，本地数据不丢）
- 架构：`armeabi-v7a`（专版） / `arm64-v8a` + `armeabi-v7a`（通用版） · 最低 Android 8.0（API 26）
- 安装方式：电视浏览器打开链接下载后安装 / U 盘拷贝安装 / `adb install -r`

> 说明：应用图标名为 **Neo video Hub**；包名保留 `com.sourcehub.tv` 是为了覆盖升级不丢收藏、历史与直播源记忆。

---

## 四、从源码构建

环境要求：
- JDK 17
- Android SDK（compileSdk 36 / buildTools），NDK + CMake 3.22.1（原生 AI/降噪库）
- Gradle Wrapper 8.13（项目目录须为纯 ASCII 路径，AGP 拒绝中文路径）

```bash
# 1. 配置 local.properties（正斜杠）
sdk.dir=D:/Android/Sdk

# 2. 构建 debug 包
./gradlew assembleDebug

# 产物：app/build/outputs/apk/debug/app-debug.apk
```

release 签名构建见 `GitHub_Actions_配置说明.md` 与 `安全加固与密钥托管说明.md`（密钥由 CI Secrets 注入，仓库不含任何密钥）。

CI：打 `v*` 标签或 Actions 手动触发 `Release Build`，自动构建签名 release 包、验签并创建 Release。

---

## 五、技术栈与结构

- **语言/框架**：Java 17 · AndroidX · Android TV Leanback
- **播放器**：Media3 (ExoPlayer) 1.5.1，HLS / Progressive，硬解优先 + FFmpeg 软解兜底
- **原生层**：C++ / CMake（ncnn AI 推理、降噪），arm64-v8a + armeabi-v7a（32 位低配走直渲、关 AI 超分）
- **数据源**：私有签名 CMS 接口 + 公开 Apple CMS 采集站（实时检索，不落地片库）+ M3U 直播订阅

主要模块位于 `app/src/main/java/com/sourcehub/tv/`，核心类：

| 类 | 职责 |
|---|---|
| `MainActivity` | 主页/分类/片库分区 |
| `PlaybackActivity` | 播放器、自愈、画质档位、投屏 |
| `DetailActivity` | 详情、选集、三档画质切换组件条 |
| `LiveSource` / `LivePlayLogic` | 直播源加载、探活、兜底池、换源纯逻辑 |
| `CmsApi` / `Api` | 采集站与私有接口客户端 |
| `QualityController` / `QualitySettings` / `TvCodec` | 画质增强管线与设备适配 |
| `LiveMetrics` / `EnhanceMetrics` | 质量埋点 |

---

## 六、免责声明

本项目为**个人自用**工具，不内置任何版权内容，仅提供播放与聚合能力。播放源来自公开接口，内容合法性由对应数据源负责。请遵守当地法律法规，仅用于个人合法用途。

---

*最后更新：2026-12-12 · v1.1.0（源码开源 + 32 位适配）*
