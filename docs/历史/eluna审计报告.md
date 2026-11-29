# eluna 干净性审计报告

> 2026-10-16。审计对象：`xmoezzz/eluna`（Rust，E-mote/PSB 逆向实现）。
> 方法：拉取全部源码（jsDelivr 镜像）逐文件读模块文档、类型清单、函数清单、字符串痕迹。

---

## 一、结论（一句话）

**eluna 不含 M2 的任何二进制或源代码，是「基于逆向工程重新实现」的运行时 —— 这是目前可及范围内法律姿态最干净、且完整性最高的一条路；但它不是「零风险」，它的实现依据正是 M2 的 `emotedriver_v.dll`。**

---

## 二、证据

### 2.1 它明确自述是逆向实现

| 文件 | 原文 | 含义 |
|---|---|---|
| `lib.rs` | 「a small Rust crate for **Emote/PSB reverse engineering** work」 | 定性：逆向工程 |
| `reverse.rs` | 「anchors that are already confirmed from the provided **`emotedriver_v.dll`** and **sqlite decompilation database**」 | 依据：拿 M2 的 DLL + 反编译数据库 |
| `shader.rs` | 「math **recovered from the embedded D3D9 shader bytecode**」 | 着色器数学是从字节码里恢复的 |
| `runtime.rs` | 「the original mesh deformation path is **still being recovered from `StepFrameMeshChain`**」 | 网格变形路径**仍在恢复中** |
| `api.rs` | 「intentionally **mirrors the observed SDK usage shape**」 | 接口形态照观察到的 SDK 用法 |

### 2.2 它没有夹带 M2 的二进制

- 仓库文件树：只有 `.rs` / `.toml` / `.ttf` / `.png`，**没有任何 `.dll` / `.lib` / `.so` / `.exe`**。
- 源码里对 `m2lib` / `MotionEditor` / M2 版权串 / 原始构建路径（`F:\work\branches\...`）的命中 = **0**。
- 唯一的「M2 痕迹」是**类名沿用**（`EPBustControl` / `EPEyeControl` / `EPGraph` 等，出现在注释与类型命名里），这是命名约定，不是拷贝代码。

### 2.3 完整性出乎意料地高

| 文件 | 行数/规模 | 内容 |
|---|---|---|
| `runtime.rs` | **2801 行 / 46 个类型 / 138 函数** | 全部控制器 + 物理 |
| `emote.rs` | **2643 行 / 37 个类型 / 78 函数** | 层/帧遍历 + `StepFrameMeshChain` 绘制列表 + 粒子 |
| `sdk.rs` | 39.6 KB / 142 函数 | 对外门面（`drawFrameInfo` + 纹理）、`rebuild_scene_with_physics`、`emote_runtime_parity_report` |
| `psb/mod.rs` | 42.9 KB / 69 函数 | PSB 解析、MDF/LZ4 归一化、**key 暴力破解** |
| `vertex.rs` | 9.1 KB | D3D9 兼容顶点布局 + 三角带生成 |

**十个控制器全部有对应类型**：

```
WindState / WindPulse          （风）
BustPhysicsState               （胸）
HairPhysicsState               （发）
SelectorControl / SelectorOption / SelectorControlState
TransitionControl / LoopControl / LoopTransition / ClampControl
EyeControl / EyeBlinkState / EyeControlState
EyebrowControl
MouthControl / MouthControlState
GraphControlCommand / GraphControlState
MirrorControl / TimedControlCommand / ActiveScalarControl
```

物理关键词密度：`physics:91`、`wind:41`、`bust:34`、`force:27`、`velocity:3`。

---

## 三、法律性质：三种姿态的对比

| 姿态 | 例子 | 风险 | 说明 |
|---|---|---|---|
| **再分发专有二进制** | ❌ FreeMote-SDK（含 `emotedriver.dll`） | **最高** | 作者无权许可 M2 的东西，你等于无证使用 |
| **逆向重写（eluna）** | ✅ eluna | **中低** | 不拷贝源码、不夹带二进制，属「为互操作而重新实现」 |
| **从零自研** | 自己写 | 最低 | 成本最高 |

**判断**：eluna 属于中间那档，与「模拟器」是同一类法律姿态。日本/美国/EU 对「为互操作性逆向」的容忍度不同，但对**小圈子、非商业、不夹带原厂二进制**的项目，这是现实中最优选择。

⚠ 必须诚实记录：**风险不是零**。它的实现依据是 `emotedriver_v.dll`，严格说仍是「基于他人软件的再实现」。

---

## 四、兼容性判断：为什么它可能比 FreeMote-SDK 更配本作

| 项 | 本作 | eluna | FreeMote-SDK |
|---|---|---|---|
| E-mote 版本 | **3.8**（exe 与 DLL 路径均为 `emote_release_38`） | 逆向自 **`emotedriver_v.dll`** | 3.8-beta.1 / WebGL 3.9 |
| 控制器 | 经典 10 个（exe RTTI 确认） | **10 个全有** | 有 |
| 二进制来源 | — | 无 | **含 M2 DLL** |

**eluna 逆向的正是本作同版本（3.8）的驱动**，所以在数据兼容性上，它比 3.9 的 WebGL 方案更贴近。

---

## 五、尚未闭环的点（必须验证）

| # | 问题 | 影响 | 验证方法 |
|---|---|---|---|
| 1 | `runtime.rs` 自述**网格变形路径仍在恢复中** | skinship 的形变可能不完整 | 用真实 `pm_emt_isl_aa_*` 模型跑，肉眼看形变 |
| 2 | **无根 LICENSE 文件**，只在 `Cargo.toml` 写 `MPL-2.0` | 授权不够正式，分发时说不清 | 给作者提 issue 请补 LICENSE + NOTICE |
| 3 | **Android 后端未验证** | wgpu/Vulkan 在手机上能否跑通未知 | cargo-ndk 编一次 + 真机跑 |
| 4 | 无官方保真基线 | 物理手感是否＝原版未知 | 与 ExaGear 里的游戏逐帧对照 |

---

## 六、审计建议

1. **采用 eluna**，但以「独立第三方组件、不做修改」的方式引入（MPL-2.0 对未修改文件的义务最轻）。
2. **先补授权文件**：给作者提 issue，请他在仓库根放 `LICENSE`（MPL-2.0 全文）与 `NOTICE`（声明其为独立逆向实现）。这一步对你「怕律师函」的诉求价值很高 —— 有正式授权文件，你就能证明自己是善意的第三方使用者。
3. **保留审计痕迹**：本报告 + eluna 的 commit hash，存进项目仓库，作为「我们用的是开源独立实现」的证据。
4. **绝不把 `emotedriver*.dll` / `.chm` / 官方示例打进任何分发物**。
