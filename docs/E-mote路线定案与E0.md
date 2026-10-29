# E-mote 路线定案与 E0（2026-10-29）

> 状态：**路线已定，运行时未接**。  
> 结论：运行期用 **eluna**；FreeMote 只做离线解包/PSB 校验。  
> 本文替代此前"用 `StageRenderer` 的 2D MotionDoc 播 skinship"的误解。

## 一、定案

| 项 | 决定 |
|---|---|
| 运行期 | **eluna**（Rust，JNI，原生 SurfaceView/共享纹理） |
| 构建期 | **FreeMote** 工具：`PsbDecompile` / `EmtConvert`，只做离线数据 |
| Android 外壳 | 现有 Kotlin + GLES2 结构不动 |
| skinship | 只有 E-mote 运行层接上后才算完成 |
| 当前 EX83 | 只是 **UI 壳**：背景 + `pm_skinship` overlay + 换装格，不是角色 |

## 二、为什么不选 FreeMote SDK 作为运行期

1. FreeMote SDK 主体是 **C#/.NET**；WebGL 版要 WebView/Unity，和当前原生 GLES 结构冲突。
2. 它**再分发 M2 专有二进制**（`emotedriver.dll`），授权风险高。
3. 本作 E-mote 是 **3.8**，FreeMote SDK 对应 3.9，版本不保证。
4. 工作区的 `Android/FreeMote-SDK-3.8-beta.1` 实际是 **Windows-DX9** 示例（`iemote.h` / `main.cpp`），不是 Android 库。

## 三、资产事实

### 3.1 原始包

```text
game/Plastic Memories/windata/motion_body.bin   24,674,645 B
game/Plastic Memories/windata/motion_info.psb.m      5,374 B
```

### 3.2 已解包的 E-mote 模型

```text
GUI/资源/motion/pm_emt_isl_*
```

- 166 个条目
- 122 个 JSON
- 15 个变体：`aa..ao`（`timeline` 另算）
- 每个变体大致是：
  - `体のみ`
  - `頭のみ`
  - `頭部差分aのみ`
  - `タイムラインのみ`

JSON 里的对象是：

```text
all_parts / body_parts / parts_add / test
```

状态如：

```text
all_parts/全体構造
body_parts/下半身変形基礎
body_parts/全身変形基礎
```

这是 **E-mote 的部件/网格/参数数据**，不是普通 UI motion；现在的 `MotionDoc` 不能直接拿它当 2D 面板画。

### 3.3 Android 侧现有

```text
Android/assets/webp/motion/pm_emt_isl_*   44 个目录
  仅 tex-texture.webp
```

只有纹理，没有把模型 PSB/JSON 接到 APK 渲染器里。

### 3.4 `pm_skinship` 是什么

`pm_skinship` 是 **UI overlay**：

- `skinship_mode`：按钮/好感度/换装入口
- `costume_select_mode`：15 格衣装选择
- `curtain` / `fukidashi` / `close_button`

它不是角色本体。  
PC 的角色是 E-mote 全身模型 + 物理 + 触摸。

## 四、E0 数据闸门（下一步）

目标：证明 eluna 能解析本作 3.8 模型。

```text
motion_body.bin
  → 解出 1 个 pm_emt_isl_aa_体のみ
  → pure PSB
  → eluna psb::parse
  → emote_runtime_parity_report
```

验收：

| 项 | 通过标准 |
|---|---|
| 层数 | 与 `pm_emt_isl_aa_体のみ.psb.m.json` 的 `all_parts/body_parts` 对得上 |
| 时间线 | `タイムラインのみ` 可枚举标签 |
| 变量/控制器 | 10 个经典控制器能列出 |
| 网格 | 至少能解析顶点/三角带（形变可后验） |
| 纹理 | `tex-texture.webp` 能绑定 |

E0 不通过，再退回 FreeMote WebGL 或自研网格渲染；不要先写 JNI。

## 五、当前阻塞

```text
rustc/cargo/cargo-ndk : 未安装
eluna                 : 未克隆
```

需要先装 Rust + cargo-ndk，再拉 eluna；FreeMote 工具已在本机。

## 六、相关文档

- [E-mote原生层施工方案.md](E-mote原生层施工方案.md)：eluna 架构、11 接口、E0–E7 工期
- [E-mote与授权分析.md](E-mote与授权分析.md)：skinship 23 场景、3.x 控制器、四条路径
- [Android交接.md](Android交接.md)：`motion_body.bin` 24 MB、服装在 E-mote 里
- [Android资产清单.md](Android资产清单.md)：motion 294 文件 / 168 json / 126 png
- [eluna审计报告.md](eluna审计报告.md)：网格变形风险、许可证缺口
