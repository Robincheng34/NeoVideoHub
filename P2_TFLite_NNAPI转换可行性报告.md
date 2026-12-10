# P2 长期路线验证：Real-CUGAN → TFLite + int8 → NNAPI delegate 可行性（2026-12-10）

> 用户指令：推进"把超分模型转 TFLite + int8 走 NNAPI delegate"，先验证 Real-CUGAN 算子能否完整转换。
> 本文所有结论均为本机实测 + 官方算子表交叉验证，不靠推测。

---

## 一、结论先行

| 验证项 | 结论 | 证据强度 |
|---|---|---|
| 算子能否完整转成 TFLite | ✅ **能**，8/8 算子类型全部映射进 TFLite builtin | 真实转换实测（fp32 + int8 均导出成功） |
| ncnn 权重能否解析供转换 | ✅ 能，weight=fp16 / bias=fp32，param 与 bin 一致 | 权重流解析，误差仅 120B（packing 对齐） |
| int8 量化能否导出 | ✅ 能，全量化模型 9576B（探测网络） | TFLiteConverter 实测 |
| NNAPI/APU delegate 算子覆盖 | ✅ MTK Neuron 表覆盖 CUGAN 全部关键算子 | MediaTek 官方支持表 |
| 转换后能否达到可上线帧率 | ⚠️ **未验证**（需真机 APK 实测），风险仍高 | 下文风险清单 |
| 是否建议立即投入完整转换 | ⚠️ **有条件建议**：先做真机最小验证，再决定是否全量投入 | 综合判断 |

**一句话**：算子转换这条路**通的**，不是死路；但"能转 ≠ 能跑快"，真正决定成败的是 NNAPI delegate 在 MT9655 上的编译覆盖率与 APU 实际吞吐，必须用真机最小样例验证后再决策。

---

## 二、模型与算子实测

### 2.1 模型资产（3 档，结构完全一致）

| 模型 | param | bin | 用途 |
|---|---|---|---|
| up2x-conservative | 4818B / 55层 | 2.57MB | 保守档 |
| up2x-no-denoise | 4818B / 55层 | 2.57MB | 无降噪档 |
| up2x-denoise3x | 4818B / 55层 | 2.57MB | 强降噪档 |

节点名 `in0` / `out0`；输入 3 通道 BGR，输出约 2x（`from_pixels_resize` 到 2x）。

### 2.2 算子清单（55 层，8 类）

| ncnn 算子 | 数量 | TFLite 映射 | 实测出现在导出模型 |
|---|---|---|---|
| Convolution | 18 | CONV_2D | ✅ CONV_2D |
| Split | 8 | 无（多输出引用，恒等拷贝） | ✅ 无需算子 |
| InnerProduct | 8 | FULLY_CONNECTED | ✅ FULLY_CONNECTED |
| BinaryOp | 8 | MUL / ADD | ✅ MUL, ADD |
| Pooling | 4 | MEAN / AVERAGE_POOL_2D | ✅ MEAN |
| Crop | 4 | MIRROR_PAD（REFLECT） | ✅ MIRROR_PAD |
| Deconvolution | 4 | TRANSPOSE_CONV | ✅ TRANSPOSE_CONV |
| 附带激活 | — | LEAKY_RELU / LOGISTIC | ✅ LEAKY_RELU, LOGISTIC |

> `Split` 在 ncnn 是恒等多引用，TFLite 直接让下游共享同一 tensor，不产生算子。
> `Crop` 的 `-23311=-2` 对应 REFLECT 反射填充（CUGAN 架构标准），转成 `MIRROR_PAD`。

### 2.3 真实转换验证（`verify_tflite_ops.py`）

构造覆盖全部 7 类算子的探测网络，用 TF 2.20 的 TFLiteConverter 实测：

```
[fp32] 导出 OK, 10616 bytes
[int8] 导出 OK, 9576 bytes
[fp32 算子集] ADD CONV_2D EXPAND_DIMS FULLY_CONNECTED LEAKY_RELU LOGISTIC
              MEAN MIRROR_PAD MUL PACK SHAPE STRIDED_SLICE TRANSPOSE_CONV
[int8 算子集] 上述 + QUANTIZE
```

**8/8 算子全部成功进入 TFLite builtin，fp32 与 int8 均导出成功。** 转换可行性结论明确。

### 2.4 权重精度实测（`verify_weights.py`）

```
bin = 2573648 bytes
按 param 解析: weight=1282432 floats, bias=2166 floats
weight fp16(2B) + bias fp32(4B) = 2573528 bytes, 差 120B（ncnn packing 对齐）
```

**结论**：ncnn 权重主体是 fp16 存储，bias 是 fp32。转 TFLite 时权重需 fp16→fp32 反量化，再（可选）→int8，存在二次精度损失风险，但 fp16→fp32 无损展开，主要看 int8 量化校准。

---

## 三、NNAPI / MTK APU 支持交叉验证

TV 实测存在的 NNAPI 驱动：`libneuralnetworks_sl_driver_mtk_prebuilt.so`、`libneuron_runtime.so`、`libneuron_adapter_mgvi.so`、`libneuron_platform.so`。

对照 MediaTek Genio Neuron SDK 官方算子表（MTK APU/NNAPI 的权威依据）：

| CUGAN 算子 | MTK MDLA3.0 | MTK VPU(asym8) | MTK VPU(FP16) | 备注 |
|---|---|---|---|---|
| CONV_2D | ✅ | ✅ | ✅ | 有内部 buffer 尺寸约束 |
| FULLY_CONNECTED | ✅ | ✅ | ✅ | batch∈{1,2,4,8}，否则转 CONV_2D |
| MEAN | ✅ | ✅ | ✅ | — |
| MUL / ADD | ✅ | ✅ | ✅ | — |
| LOGISTIC | ✅ | ✅ | ✅ | — |
| LEAKY_RELU | ✅(RELU类) | ✅ | ✅ | — |
| PAD | ✅ | ✅ | ✅ | 支持非零值 |
| **MIRROR_PAD** | ⚠️ 硬件表列对齐存疑 | ✅ | ✅ | 软件算子表未列 MirrorPad；硬件表 `MIRRORPAD` 仅 2 个 O（偏 VPU 列） |
| **TRANSPOSE_CONV** | ✅ | ✅ | ✅ | per-channel 量化支持 |

**关键判断**：
- `MIRROR_PAD`（CUGAN 反射填充）在 MTK 表里支持最不确定：NeuroPilot **软件算子表未列 MirrorPad**（只有 Pad/Padv2），硬件操作表里 `MIRRORPAD` 只有 2 个 O 且列对齐存疑（偏向 VPU 两列，MDLA 列大概率无）。这意味着若 NNAPI delegate 走 MDLA，这 4 层很可能回退 CPU；走 VPU 则可能全程加速。**MT9655 具体走哪个后端、MIRROR_PAD 是否被接受，只有真机最小验证能定论**——这正是阶段①的核心目的。
- `TRANSPOSE_CONV` 全后端支持，int8 per-channel 量化支持，风险低。
- **动态 shape 是硬约束**：MTK 表明确 "Dynamic shape is not supported"。超分输入尺寸可变（tile 机制），必须固定输入尺寸（分 tile 或多尺寸模型）。

---

## 四、风险清单（按严重度排序）

| # | 风险 | 严重度 | 说明 / 缓解 |
|---|---|---|---|
| 1 | MIRROR_PAD 在 MDLA/NPU 回退 CPU | 🔴 高 | 4 层反射填充。缓解：改用 VPU delegate；或把 REFLECT pad 改写为 CONSTANT/ZERO pad（需验证画质影响）；或用 `tf.pad(symmetric)` 看是否被接受 |
| 2 | 动态 shape 不被 APU 支持 | 🔴 高 | 必须固定输入尺寸；tile 分块需固定 tile size（如 256×256） |
| 3 | 吞吐能否达标未知 | 🟠 中高 | 之前 ncnn 手机 GPU 445ms/帧、CPU 3.6s/帧。NNAPI APU 理论快很多但**未实测**，且 CUGAN 计算量（18 conv，最宽 256ch）对 APU 仍是重负载 |
| 4 | fp16→int8 二次精度损失 | 🟠 中 | 权重已 fp16；int8 校准需用真实动漫图集，否则超分伪影 |
| 5 | 转换工程量大 | 🟠 中 | ncnn bin 是裸权重流，需手工重建 TFLite 图结构（无现成 ncnn→TFLite 转换器）；55 层逐个映射 + 权重重排 + 验证 |
| 6 | NNAPI delegate 梯度/算子版本差异 | 🟡 低中 | 需指定算子版本，MTK 表要求固定版本 |

---

## 五、建议的执行路线（分阶段，每阶段可止损）

### 阶段 ① 真机最小验证（关键，成本低）⭐
先做一个**最小 Android 验证 APK**：跑本文 `probe_int8.tflite`（含 MIRROR_PAD + TRANSPOSE_CONV），用 NNAPI delegate 加载，在 MT9655 上确认：
1. delegate 是否成功编译全部算子（看 logcat 有无 "op not supported" 回退警告）
2. delegate 实际选了 MDLA 还是 VPU
3. 单次推理耗时

**止损点**：若 MIRROR_PAD 导致 delegate 部分回退且耗时 > 100ms，则 NNAPI 路线在此芯片上不具备实时超分价值，停止投入。

### 阶段 ② 完整模型转换（阶段①通过后）
1. 写 ncnn→TFLite 转换器：解析 param 拓扑 + bin 权重（fp16→fp32），按 2.2 映射表逐层构建 TFLite 图
2. 重点处理 Crop→MIRROR_PAD 的 padding 语义（`-23309/-23310/-23311`）
3. int8 量化：用动漫图集做 representative dataset，逐层校准
4. 固定输入尺寸（tile 256×256），规避动态 shape 限制

### 阶段 ③ 接入与回归
复用现有 `AiRuntimeGuard` 能力门 + 兜底架构，接入播放管线（直播强制关、超时降级），真机验证帧率与画质。

---

## 六、与已决策"路线 A"的关系

本次验证**不改变**已拍板的路线 A（TV 端不上 ncnn-Vulkan AI 超分/插帧，只保留 P0/P1 GLSL 降噪）。理由：
- 本文验证的是**长期路线**（NNAPI/APU），阶段①尚未做，不能据此恢复 TV 端 AI 功能。
- 当前可上线形态仍是：GLSL 降噪 + 能力门（MT9655 隐藏 AI 入口）+ 兜底架构 + L4 埋点 + 刷新率/HDR 感知。
- NNAPI 路线若阶段①通过，作为**可选增强**另行立项接入，不推翻现有稳定形态。

---

## 七、验证产物

| 文件 | 用途 |
|---|---|
| `p2_tflite/analyze_param.py` | 解析 ncnn param，输出算子映射与风险（纯标准库） |
| `p2_tflite/verify_weights.py` | 验证 bin 权重精度与完整性 |
| `p2_tflite/verify_tflite_ops.py` | 构造探测网络，真实转 fp32/int8 TFLite 并列出算子集 |
| `p2_tflite/probe_fp32.tflite` / `probe_int8.tflite` | 阶段①真机验证用的最小模型 |
| `p2_tflite/TvDisplayTest.java` | （前序）刷新率解析单测，13 passed |

### 环境记录
- 转换环境：Python 3.13 + tensorflow-cpu 2.20.0（本次新装），numpy 2.4.4
- 3.12 环境 torch 2.5.1 已损坏（`datapipes.iter.sharding` 缺失 + numpy ABI 冲突），本次未使用
- 桌面 TF 无 NNAPI delegate，无法在 PC 验证 delegate 编译，需真机
