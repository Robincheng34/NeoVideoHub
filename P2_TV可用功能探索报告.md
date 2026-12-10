# P2 路线 A：TV 可用且能适配的功能探索报告（2026-12-10）

> 设备：VIDAA_TV / Hisense / mt5877(MT9655) / Android 14 / 1920×1080 / density 320
> 背景：用户拍板路线 A——TV 端不上 ncnn-Vulkan AI 超分/插帧（诊断见 `P2_ncnn卡死_诊断报告.md`），
> 转而探索 TV 硬件真实具备、App 能稳定落地的功能。

---

## 一、结论先行

| 方向 | 结论 | 依据 |
|---|---|---|
| AI 超分（ncnn-Vulkan） | ❌ 不可用 | load_model() 挂死，驱动 bug |
| AI 插帧 120 帧 | ⚠️ 屏幕支持但本轮不做 | **屏幕支持 240Hz 极速模式**（见修正说明），120 帧有显示环境；但依赖 ncnn 推理，同驱动根因不可用 |
| AI 插帧 60 帧 | ⚠️ 本轮不做 | 依赖 ncnn 推理，同驱动根因 |
| GLSL 降噪（P0/P1） | ✅ 保留 | 已在 TV 验证通过，零推理开销 |
| HDR 能力展示 | ✅ 已落地 | 实测支持 HDR10/HDR10+/HLG/DV，峰值 500nit |
| 刷新率感知 | ✅ 已落地（已修正） | 读厂商 prop 识别 240Hz 极速模式，仅真 60Hz 屏隐藏 120 帧 |
| NNAPI/APU 推理 | 🔮 长期可选 | HAL 存在（`neuralnetworks_hal_service_shim_mtk` pid 610），但需模型转 TFLite+int8，不在本轮 |
| 系统 AI PQ（tv-mtktvaipq） | ❌ 第三方不可调用 | MTK 私有 HAL，无公开 API，仅系统应用可用 |

---

## 二、TV 硬件能力实测（adb 证据）

### 显示（⚠️ 已修正：初版结论有误）
```
【标准 Android API —— 只报 60Hz，是厂商 HAL 屏蔽后的假象】
DisplayDeviceInfo: 1920x1080, renderFrameRate 60.0,
  supportedModes [{fps=60.000004, alternativeRefreshRates=[], ...}]

【厂商私有 prop —— 才是真实能力】
[ro.his.frame_rate_mode.support]: [1]
[ro.his.tv.screen.is120HZ]: [1]
[ro.his.tv.frame_rate_mode]: [144|165|180|240|288|330]
[ro.vt.highest_native_refresh_rate]: [3840_2160_180]
[ro.his.tv.VRR.support]: [1]   [ro.his.tv.FREESYNC.support]: [6]
HdrCapabilities: HDR10/HDR10+/HLG/DV, maxLuminance=500.0nit
```
- **修正说明**：初版仅凭 `alternativeRefreshRates=[]` 判断"物理只有 60Hz"，**这是错的**。
  VIDAA/海信高刷走**私有 HAL**，标准 `Display.getSupportedModes()` 被锁在 60Hz；
  真实能力在 vendor prop 里——`frame_rate_mode` 明确列出 144/165/180/**240**/288/330 极速模式，
  且 `is120HZ=1`（120Hz 物理面板）、4K 原生 180Hz。用户反馈"TV 有 240Hz 极速模式"属实。
- **影响**：120 帧插帧并非"无处显示"，屏幕具备显示环境；但 AI 插帧仍因 ncnn-Vulkan 驱动根因
  不可用（选 A），所以结论从"❌ 无意义"改为"⚠️ 屏幕支持但本轮不做"。
- `TvDisplay.maxRefreshRate()` 已修正为三层来源取最大值（标准 API + 厂商极速档位 + 4K 原生），
  真机验证设备行正确显示 `330Hz 极速`。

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

### 1. 刷新率感知（新 `TvDisplay.java`，已修正高刷漏判）
- `maxRefreshRate()`：三层来源取最大值——标准 `getSupportedModes()` + `ro.his.tv.frame_rate_mode`
  极速档位 + `ro.vt.highest_native_refresh_rate` 4K 原生 + `is120HZ` 保底。反射只读 prop，零开销、失败回退 60Hz。
- `supports120Hz()`：`maxRefreshRate >= 100`。修正后 VIDAA 识别为 240Hz+ 极速模式，`can120=true`，
  不再被误判成 60Hz 而砍掉 120 帧档位。
- `QualitySettings.frame()` / `QualityActivity`：仅真 60Hz 屏才隐藏 120 帧档位。
- 意义：避免"高刷屏被误判成 60Hz、功能被错误砍掉"，与埋点文档"插帧上限受屏幕刷新率约束"一致。
- 单测：13 passed（档位串取最大 / 4K_刷新率解析 / 空串非法值回退）。

### 2. HDR 能力展示（新 `TvDisplay.hdrSummary()`）
- 读 `Display.getHdrCapabilities()`，展示真实支持的格式（HDR10/HDR10+/HLG/DV）+ 峰值亮度。
- 画质页设备信息行现显示（真机验证）：
  `高端 · Vulkan 1.1 · 330Hz 极速 · VIDAA 画质引擎 / MT9655 · HDR10 / HDR10+ / HLG / DV · 500nit`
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
- `di2_small.png`：画质页设备信息行完整展示（初版 60Hz，修正后见 `hz_small.png`）
- `hz_small.png`：修正后设备行显示 `330Hz 极速` + 4 种 HDR + 500nit，识别出厂商极速模式
- `v_small.png`：画质页底部两行字已删除
- 单测：AiGuardLogic 17 passed、EnhanceMetrics 6 passed、TvDisplay 13 passed
- 编译：BUILD SUCCESSFUL
