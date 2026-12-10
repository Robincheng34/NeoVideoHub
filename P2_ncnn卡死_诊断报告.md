# P2 ncnn 推理卡死 —— 诊断报告（2026-12-10）

> 目标设备：VIDAA_TV / Hisense / MT9655 平台 mt5877 / Android 14 (SDK 34) / arm64-v8a / 4 核 / 2.8GB
> 对照设备：OnePlus 7T Pro / HD1910 / Adreno / Android 11
> 诊断分支：`p2/ncnn-hang-diagnosis`（基线提交 `d514c00`）

---

## 一、结论（先看这里）

| 项 | 结论 |
|---|---|
| GPU 路径卡死根因 | **卡在第一档模型的 `load_model()`**，即 ncnn 在 MT9655 Vulkan 上初始化/上传权重阶段挂死，**根本没进推理** |
| CPU 路径"卡死"根因 | **不是卡死，是纯算力不足**——耗时与输出像素量严格线性，160×90→568×288 要 3.6s，320×180 要数十秒 |
| 任务单阶段 3（Option 逐组关闭） | **无效**——问题不在 shader 执行阶段，subgroup/fp16/int8 那些开关根本没机会生效 |
| 任务单"GPU/CPU 两个独立问题"前提 | 部分成立：GPU 是驱动 bug（load_model 挂死），CPU 是算力问题，两者确实要分开处理 |
| 是否继续调 Vulkan 驱动 | **否**。命中任务单第 9 节止损点，放弃 ncnn-Vulkan 超分路线 |
| 是否继续调 CPU | **否**。距 41ms 预算差 88 倍，任何 CPU 层优化都救不回来 |

**一句话**：这不是"推理太慢"，是 **MT9655 的 Vulkan 驱动跑不了 ncnn**；而 CPU 又慢到不可能实时。P2 的超分在 TV 上没有可行路径，必须换方向。

---

## 二、诊断方法（为什么不用 simpleperf）

任务单阶段 4 建议用 `simpleperf` / `debuggerd` 抓栈。在本机实测**不可用**：

- `debuggerd -b <pid>` → `debuggerd: root is required`
- `/proc/<tid>/stack` → `Permission denied`
- `logcat` 在 TV 上完全读不到任何 buffer（`logcat -c` 报 `failed to clear`）
- 该 TV 是 production build，`adb root` 返回 `adbd cannot run as root in production builds`

替代办法：**native 分阶段打点 + 输入尺寸二分**。
在 `AiEngine::init()` 和 `superRes()` 内插入阶段计时，因 TV logcat 不可读，打点直接写入 app 私有目录 `files/ai_diag.log`，用 `run-as` 读取。全程无需 root。

---

## 三、阶段 0 基线数据（CPU 路径，稳态单帧）

| 输入 | 输出 | native 耗时 | 像素量比 | 耗时/百万输出像素 |
|---|---|---|---|---|
| 64×36 | 184×72 | 546 ms | 1.0× | 41.2 ms |
| 96×54 | 312×144 | 1264 ms | 3.4× | 28.2 ms |
| 128×72 | 440×216 | 2420 ms | 7.2× | 25.5 ms |
| 160×90 | 568×288 | 3626 ms | 12.4× | 22.2 ms |
| 224×126 | 824×432 | 8685 ms | 26.9× | 24.4 ms |

结论：耗时与输出像素量线性相关，单帧≈24ms/百万像素（4 核 ARM A55）。1080p 输出（207 万像素）约需 5s/帧。**远超 41ms（24fps）预算 100 倍以上。**

补：32×18 输入时 `out=null`（输出异常），是模型对过小输入的下限保护，非卡死。

## 四、阶段 1 播放器隔离（已由现有 selftest 覆盖）

`runP2SelfTest()` 是纯推理线程：不播放视频、不建 Surface、不引入 Media3。TV 上照样复现卡死，因此**播放器抢算力已排除**，任务单阶段 1 可跳过。

## 五、阶段 4 GPU 卡点取证（native 打点）

GPU 模式（`gpu=0`）触发 64×36 单帧，`ai_diag.log` 内容：

```
INIT begin gpu=0
INIT net0 opt set
INIT net0 param ok
        ← 到此为止，再无输出，线程 R(running) / wchan=0
```

- `load_param` 成功（param 是文本，不涉及 GPU）
- **卡在 `load_model()`**（bin 权重加载 + Vulkan pipeline/shader 初始化）
- 连第一档模型都没加载完，`mReady` 永远 false，推理根本没开始
- 三档模型若继续，也都会在同样位置挂死

这解释了历史记录里"GPU init 成功"的误判：当时可能看的是手机（Adreno）日志，或只看 `load_param` 通过就以为 init 成功。

## 六、CPU 路径专项（任务单阶段 5）

| 检查项 | 实测 | 结论 |
|---|---|---|
| Cpus_allowed_list | 0-3 | 4 核全开，无限核 |
| /proc/cpuinfo processor | 4 | 4 核 |
| online | 0-3 | 全部在线 |
| 内存 | 2.8GB 总 / 887MB 可用 | 充足 |
| 温度 | 55℃ | 正常，未降频 |
| Net/Extractor 池化 | 全局单例 Net，每帧新建 Extractor | 实现正确，无逐帧重建 |

所有怀疑项排除。CPU 慢是模型算力本质问题。

## 七、设备 AI 加速能力（任务单退路 1 探查）

```
[ro.vendor.mtk_nn_support]: [1]
[ro.vendor.mtk_nn.option]: [B,E,F,Z]
[ro.vendor.mtk_nn_quant_preferred]: [1]
[init.svc.neuralnetworks_hal_service_shim_mtk]: [running]
[vendor.mtk.neuron.board.cfg_name]: [mt5877]
/vendor/lib64/hw/vulkan.mt5877.so
```

MediaTek APU / NNAPI HAL 可用。这是比 Vulkan 更契合该芯片的 AI 路径，但 Real-CUGAN 的算子（DepthwiseConv + PixelShuffle）转 TFLite/NNAPI 的可行性需单独验证，且 APU 通常只高效支持 int8 量化模型——当前是 fp32 CUGAN，需量化，画质损失需评估。

---

## 八、决策（按任务单第 9 节止损）

### 8.1 立即执行（无论后续如何）

1. **兜底架构必做**（任务单阶段 6）：推理不阻塞渲染线程、硬超时丢帧、连续失败永久关闭并持久化。见任务 #18。**AI 超分在任何设备上默认关闭，仅作为可选增强。**

### 8.2 TV 端超分路线（三选一，按推荐顺序）

| 方案 | 做法 | 代价 | 评价 |
|---|---|---|---|
| **A（推荐）TV 端不上 AI 超分** | TV 只保留 P0/P1 纯 GLSL 降噪（去块/双边/锐化），AI 超分仅在明确支持的机型开放 | 零推理开销，画质提升有限 | 最稳，命中任务单退路 3 |
| B | 换极小模型（scale=1 只修复不放大 + 减 IFBlock 层数）走 CPU | 需重训/重导模型，画质收益待评估 | 中间路线，仍难达实时 |
| C | 转 NNAPI/TFLite 用 APU | 模型转换 + int8 量化 + 算子可行性验证，工作量大 | 长期路线，不在本轮 |

### 8.3 手机端（HD1910 Adreno）

GPU 可用（稳态 39–133ms/帧 @ 64×36），但同样距实时预算有距离。手机端可保留超分作为"高质量可选档"，配合兜底架构的超时降级。

---

## 九、证据文件

- `p2_debug/ai_diag.log` 抓取脚本产物：GPU init 卡点
- `p2_debug/quality_ai_hidden.png`：TV 真机验证 AI 入口已隐藏（设备行显示 MT9655 / Vulkan 1.1）
- 尺寸阶梯实测数据：本报告第三节
- 诊断分支 `p2/ncnn-hang-diagnosis`，提交 `156567e`（诊断+兜底）、`54db43d`（埋点最小闭环）

## 九.5 埋点最小闭环（落地于提交 54db43d）

按《TV 端播放统计与埋点体系设计方案》评审后的裁剪结果，本轮只落地能直接服务于当前卡点的 L4 部分，不铺 36 个事件：

- `EnhanceMetrics.java`：按 `enhance_perf` 口径采集 render_path / module / engine / infer_ms_p50·p95 / skip_frames / degrade_reason，纯内存聚合 + P50/P95，`dump()` 输出到 `debug.log` 的 `[ENH-PERF]`；单帧路径只做 nanoTime 与整形累加，无 IO / 无 JSON（符合文档 0.1、10.3 原则）。
- 接入 `PlaybackActivity` 生命周期：进入播放页 reset + setModule，管线初始化写一次 render_path，onDestroy dump。
- 未做：远端上报、Room 落盘、L0~L6 全事件、服务端 5 张表——当前为纯本地自查场景，无服务端，且 P2 AI 层已禁用无推理数据可采。待 P2 换路线且确定服务端后再铺。

分位数口径单测 6 passed（空列表返回 -1、P50/P95 边界）。

## 十、待清理（交付前）

- `AiEngine.cpp` 中 `diag()` / `StageTimer` / `gDiagPath` 等诊断代码为临时产物
- `MainActivity.runP2SelfTest()` / `extraInt()` / `p2w/p2h/p2n` 参数化入口
- `AiSuperRes.forceCpuForTest()`
- 正式交付前统一移除或收敛到 BuildConfig.DEBUG
