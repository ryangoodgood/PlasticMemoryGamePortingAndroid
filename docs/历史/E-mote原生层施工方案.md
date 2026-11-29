# E-mote 原生层施工方案（eluna 路线）

> 2026-10-16。前置结论见 `docs/eluna审计报告.md`、`docs/E-mote与授权分析.md`。
> 本方案替代原 `Android移植计划.md` 中的 M6/M7 两节。

> **2026-10-29 定案**：运行期 eluna，FreeMote 只做离线解包/PSB 校验。  
> 真实资产已确认：`motion_body.bin` 24,674,645 B；`GUI/资源/motion/pm_emt_isl_*` 166 条 / 122 JSON / 15 变体；Android 侧只有 44 个 `tex-texture.webp`。  
> 当前未装 Rust/cargo-ndk，eluna 未克隆；先做 E0，不要先写 JNI。  
> 现行状态与验收见 **[E-mote路线定案与E0.md](E-mote路线定案与E0.md)**。
> **2026-10-29**：本方案进入执行阶段（**运行时实现 = 当前唯一主线**）；环境实测（Rust 缺 / NDK 30.0.16248370 已在）与第一步 E0 见该文 §七。

---

## 一、决定与代价

| 项 | 内容 |
|---|---|
| 运行时 | **eluna（Rust，MPL-2.0，逆向自 `emotedriver_v.dll`）** |
| 为什么不用 FreeMote-SDK | 它**再分发 M2 的专有二进制**，作者无权许可；且 Windows DLL 在 Android 上无用 |
| 代价 | E-mote 必须走**原生渲染**，不能待在 WebView 里 |
| 多花的成本 | 集成约 **+1–2 周**（cargo-ndk、JNI、独立 Surface、纹理共享） |
| 换来的 | 运行时不侵权、版本对应本作（3.8）、完整十个控制器与物理 |

---

## 二、架构

```
┌─ Android 外壳（Kotlin）──────────────────────────────────┐
│  MainActivity ── GameView(WebView)  ← ADV 画面/文字/UI    │
│               └─ EmoteView(SurfaceView, 透传) ← E-mote 层 │
│  JSBridge：坐标/可见性/参数/时间轴  ◀──▶  EmoteJNI        │
└───────────────────────────┬──────────────────────────────┘
                            │ JNI
┌─ Rust 原生层（eluna）───────▼──────────────────────────────┐
│  psb::parse  → 模型/时间线/变量                             │
│  runtime     → 10 个控制器 + Bust/Hair/Wind 物理            │
│  emote       → StepFrameMeshChain 绘制列表                  │
│  wgpu(Vulkan) → 渲染到 Surface                              │
└────────────────────────────────────────────────────────────┘
```

**分层原则**：ADV 的舞台/文字/消息窗仍由 WebView 里的 JS 渲染（复用编辑器内核）；
E-mote 只负责「会动的角色/情绪符号」，单独一层透明 Surface 叠加，用坐标与可见性对齐。

---

## 三、接口契约：游戏侧只需要 11 个调用

这 11 个正是 exe 里被脚本调用的原生 E-mote 接口，eluna 的 `api.rs` / `runtime.rs` 全部有对应：

| 游戏侧调用（原 exe） | eluna 对应 | 用途 |
|---|---|---|
| `setChara` | 模型装载 | 选择模型 |
| `setMotion` | `emote_motion` / `play_timeline` | 切动作 |
| `getLayerMotion` | `getPlayingTimelineLabelAt` | 查当前动作 |
| `registerMotionResource` | 资源注册 | 预载 |
| `getPlaying` | `is_playing` | 是否在播 |
| `getPlayingTimelineInfoList` | `playing_timeline_labels` | 播放列表 |
| `setBustScale` | `SetBustScale` 等价 | 胸部物理缩放 |
| `setHairScale` | `SetHairScale` 等价 | 头发物理缩放 |
| `setPartsScale` | `set_parts_scale` | 部件缩放 |
| `startWind` | `WindState` / `StartWind` | 风 |
| `playTimeline` | `play_timeline` | 时间线播放 |

另有 `SetOuterForce` / `SetOuterRot` / `SetVariable` / `SetVariableDiff` / `SetMeshDivisionRatio` 在 eluna 的 `api.rs` 里都有同名入口 —— 剧本里的 `$` 属性（`action.nut` 走 `setVariable`）也能直接对上。

---

## 四、三种集成形态（按顺序演进）

| 形态 | 做法 | 适合 | 难度 |
|---|---|---|---|
| **A 独立叠加层**（推荐起步） | E-mote 渲染到独立 `SurfaceView`，与 WebView 叠放；JS 只发指令与坐标 | skinship（全屏）、情绪符号（小区域） | 低 |
| **B 共享纹理** | E-mote 渲染到离屏纹理，用 `SurfaceTexture` 交给 WebView 合成 | 需要与 ADV 画面精确混排时 | 中 |
| **C 全原生渲染** | 整个舞台下沉 wgpu，JS 只跑逻辑 | 最终形态、性能最优 | 高（等于重写渲染） |

**建议**：先做 A（能最快让 skinship 动起来），性能不够再上 B/C。

---

## 五、数据准备（不需要 Android 工具链，现在就能做）

1. 从 `motion_body.bin` 用现有密钥解出 `pm_emt_isl_*` 系列；
2. 转成 **pure PSB**（eluna 的 `psb_extract` 原生支持 MDF/LZ4 + key，也可用 FreeMote 的 EmtConvert）；
3. 校验：用 `sdk.rs` 的 `emote_runtime_parity_report` 打印模型摘要（层数/时间线/变量/控制器）；
4. 与 `GUI/资源/motion/*.json` 交叉核对条目数（168 个 json / 126 个 png）。

---

## 六、里程碑拆解（替代原 M6/M7）

| 子项 | 内容 | 人日 |
|---|---|---|
| **E0 数据闸门** | 解出 1 个模型 → pure PSB → eluna 能解析并打印摘要 | 2–3 |
| **E1 Android 编译** | cargo-ndk 交叉编译 arm64-v8a；JNI 最小可调用 | 3–5 |
| **E2 渲染通路** | wgpu → SurfaceView；能画出静态姿势 | 4–6 |
| **E3 控制器** | 眼/口/眉/选择器/循环/转场；眨眼与口型 | 5–8 |
| **E4 物理** | 胸/发/风/摇摆；与 `setBustScale`/`setHairScale`/`startWind` 对齐 | 6–10 |
| **E5 时间线** | `playTimeline` / blend / fade；与剧本 `PM_EM00x` 对齐 | 4–6 |
| **E6 集成** | 与 WebView 的坐标/可见性/层级同步；skinship 触摸输入 | 4–6 |
| **E7 保真校准** | 与 ExaGear 基线逐帧对照，调参 | 5–10 |
| **合计** | | **33–54 人日** |

> 对比：原计划 M6（情绪符号 10–20）+ M7 skinship（20–40）= 30–60 人日。
> **结论：改用 eluna 的工期与原估算基本持平**，多出来的集成成本被「不必自己写控制器」抵掉了。

---

## 七、验证闸门（按顺序，不过就走下一方案）

| # | 闸门 | 判据 | 不过的退路 |
|---|---|---|---|
| ① | **数据**：eluna 能解析本作 3.8 模型 | 层数/时间线/变量数与 json 对得上 | 自己写 PSB 层（FreeMote 的 C# 可参考） |
| ② | **形变**：网格变形是否完整（`runtime.rs` 自述仍在恢复） | 模型能正确形变，不是硬图 | 退回 B 形态或自研渲染 |
| ③ | **物理**：胸/发/风是否动 | 调 `setBustScale`/`startWind` 有明显效果 | 简化物理（损失手感） |
| ④ | **性能**：真机 60fps | skinship 交互不掉帧 | 下沉更多到原生 / 降分辨率 |
| ⑤ | **保真**：与 ExaGear 对照 | 动作幅度/时序肉眼一致 | 逐项调参 |

---

## 八、风险

| 风险 | 等级 | 缓解 |
|---|---|---|
| 网格变形未完全恢复 → 形变错 | **高** | 闸门②先验；不通过就只把 eluna 当 PSB/控制器参考，渲染自研 |
| wgpu 在部分 GPU 上不稳 | 中 | 限定 Vulkan 1.1+；准备 GLES 回退 |
| 无根 LICENSE | 中 | 请作者补 LICENSE/NOTICE |
| 触摸坐标在缩放后偏移 | 中 | 用 `setZoom` 的同一变换矩阵做反算 |
