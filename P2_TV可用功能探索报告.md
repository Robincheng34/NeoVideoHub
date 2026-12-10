# P2 路线 A：TV 可用且能适配的功能探索报告（2026-12-10）

> 设备：VIDAA_TV / Hisense / mt5877(MT9655) / Android 14 / 1920×1080 / density 320
> 背景：用户拍板路线 A——TV 端不上 ncnn-Vulkan AI 超分/插帧（诊断见 `P2_ncnn卡死_诊断报告.md`），
> 转而探索 TV 硬件真实具备、App 能稳定落地的功能。

---

## 一、结论先行

| 方向 | 结论 | 依据 |
|---|---|---|
| AI 超分（ncnn-Vulkan） | ❌ 不可用 | load_model() 挂死，驱动 bug |
| AI 插帧 120 帧 | ❌ 无意义 | **屏幕物理只有 60Hz**，120 帧输出无处显示（新发现） |
| AI 插帧 60 帧 | ⚠️ 本轮不做 | 依赖 ncnn 推理，同驱动根因；且 60Hz 屏插帧收益有限 |
| GLSL 降噪（P0/P1） | ✅ 保留 | 已在 TV 验证通过，零推理开销 |
| HDR 能力展示 | ✅ 已落地 | 实测支持 HDR10/HDR10+/HLG/DV，峰值 500nit |
| 刷新率感知 | ✅ 已落地 | 插帧档位受物理刷新率约束，60Hz 屏隐藏 120 帧 |
| NNAPI/APU 推理 | 🔮 长期可选 | HAL 存在（`neuralnetworks_hal_service_shim_mtk` pid 610），但需模型转 TFLite+int8，不在本轮 |
| 系统 AI PQ（tv-mtktvaipq） | ❌ 第三方不可调用 | MTK 私有 HAL，无公开 API，仅系统应用可用 |

---

## 二、TV 硬件能力实测（adb 证据）

### 显示
```
DisplayDeviceInfo: 1920x1080, renderFrameRate 60.0,
  supportedModes [{fps=60.000004, alternativeRefreshRates=[],
  supportedHdrTypes=[1,2,3,4]}]
HdrCapabilities: HDR10/HDR10+/HLG/DV, maxLuminance=500.0nit
```
- **关键**：`alternativeRefreshRates=[]` → 单一 60Hz 模式，无 120Hz。
- 这从硬件层面判了 120 帧插帧"死刑"——即使 ncnn 能跑，120fps 也无法显示。

### AI / 画质 HAL
```
[init.svc.neuralnetworks_hal_service_shim_mtk]: [running]   pid 610
[init.svc.tv-mtktvaipq-1-0]: [running]                      pid 728  (MTK AI 画质引擎)
[init.svc.mtkimgdisp]: [running]  [init.svc.mtkimghwdec]: [running]
[ro.vendor.mtk_nn_support]: [1]  [ro.vendor.mtk_nn_quant_preferred]: [1]
[vendor.mtk.neuron.board.cfg_name]: [mt5877]
```
- NNAPI HAL 存在，APU 推理理论可用（走 NNAPI delegate，绕开 ncnn-Vulkan）。
- 电视系统自带 AI PQ 引擎（硬件级画质增强），但为 MTK 私有 HAL，第三方 App 无法调用。
- **启示**：电视厂商本身就用 APU 做画质，App 自跑 ncnn 是重复造轮子且跑不动；路线 A（只保留 GLSL + 让系统 PQ 处理）是正确选择。

### 音频 / 解码
```
AUDIO_FORMAT_AC3 / E_AC3 / E_AC3_JOC / DTS / DTS_HD   (杜比/DTS 硬解)
/vendor/lib64/libcodec2.MTK.so                          (MTK Codec2 硬解)
```
- App 现有 TvCodec 已做硬解检测，音频透传能力可作为后续增强点。

---

## 三、本轮落地的功能（提交见 git）

### 1. 刷新率感知（新 `TvDisplay.java`）
- `maxRefreshRate()` / `supports120Hz()`：读 `Display.getSupportedModes()`，取物理刷新率上限。
- `QualitySettings.frame()`：60Hz 屏强制把 120 帧档位降到 60 帧。
- `QualityActivity`：60Hz 屏插帧选项数组只显示「关闭/60帧」，隐藏 120 帧。
- 意义：从硬件事实层面避免"开了没用"的假功能，与埋点文档"插帧上限受屏幕刷新率约束"一致。

### 2. HDR 能力展示（新 `TvDisplay.hdrSummary()`）
- 读 `Display.getHdrCapabilities()`，展示真实支持的格式（HDR10/HDR10+/HLG/DV）+ 峰值亮度。
- 画质页设备信息行现显示：
  `高端 · Vulkan 1.1 · 60Hz · VIDAA 画质引擎 / MT9655 · HDR10 / HDR10+ / HLG / DV · 500nit`
- 意义：把电视的真实画质能力透明展示给用户，而非笼统的"支持 HDR"。

### 3. 全页面焦点遮挡修复（`Ui.java`）
- 用户反复反馈"左右两边遮挡选中内容"。根因：焦点卡片放大（1.02~1.07）时，
  父容器链若 `clipChildren=true` 会裁掉放大边缘；此前仅 MainActivity Shelf 处理，其余页面未处理。
- 修复：`Ui.setup()` 首帧布局后递归关闭整棵视图树的 `clipChildren`/`clipToPadding`，一次覆盖全部页面。
- 真机验证：首页 Shelf 卡片放大 1.06 后左右边缘完整、圆角清晰、无遮挡。

### 4. 清理 + 精简
- 移除全部 ncnn 诊断打点 / `p2selftest` / `forceCpuForTest`（选 A 后不再需要）。
- 画质页删除"当前设备不支持 AI 增强"提示行与底部操作提示行（用户要求）。

---

## 四、后续可选方向（不在本轮）

| 方向 | 前置条件 | 价值 |
|---|---|---|
| NNAPI/APU 超分 | 模型转 TFLite + int8 量化 + 算子可行性验证 | 绕开 Vulkan 驱动，用上 MTK APU |
| 音频透传设置 | 检测 AC3/DTS 能力 + 播放参数 | 杜比/DTS 音源更好体验 |
| HDR 片源标注 | 读片源 Format.colorInfo | 列表/详情页显示 HDR 标识 |
| 系统 PQ 联动 | 需厂商 SDK / 系统签名 | 不可用，仅记录 |

---

## 五、验证证据

- `shelf_small.png`：首页焦点卡片放大 1.06，左右边缘完整（焦点遮挡修复）
- `di2_small.png`：画质页设备信息行完整展示 60Hz + 4 种 HDR + 500nit
- `v_small.png`：画质页底部两行字已删除
- 单测：AiGuardLogic 17 passed、EnhanceMetrics 6 passed
- 编译：BUILD SUCCESSFUL
