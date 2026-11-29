# E-mote 路线定案与 E0（2026-10-29）

> 状态：**路线已定；运行时实现 = 唯一主线**。**E0 已于 2026-10-29 通过**（数据侧 84/84 + 运行时侧逐项对账一致，需 1 个 eluna 补丁 + 64 MB 栈）⇒ 下一步 **E1（cargo-ndk / arm64）**。全部数字与补丁见 [E0_基线.md](E0_基线.md)。  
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

**2026-10-29 结果：E0 ✅ 通过**（两侧都过）。

| 判据 | 结果 |
|---|---|
| 层数 / 深度 29 / 帧 1444 / mesh 795 | eluna 与 FreeMote **逐项相同** |
| 类型分布 `{0:285,1:9,2:60,3:8,12:2}` | 相同 |
| 时间线 187 / 控制器 selector·clamp·transition·eye·eyebrow·mouth·physics·parts | 相同；`unsupported_fields` 为空 |
| 6 个 PSB（含 28.6 MB `pm_title`） | 全部 `RUNTIME LOAD = OK` |

两个必须先知道的代价：① eluna 原版**解析不了**本作 PSB（`InvalidArrayType(12)`，缺「0 字节数组」编码），要打 `Android/patches/eluna-psb-size0-array.patch`；② 深度 29 的递归在默认 1 MB 栈会溢出，需 **64 MB 栈**（Android 上 JNI 线程默认更小，E1 必踩）。细节见 [E0_基线.md](E0_基线.md) §六。

## 五、当前阻塞

```text
rustc/cargo/cargo-ndk : 未安装
eluna                 : 未克隆
```

需要先装 Rust + cargo-ndk，再拉 eluna。**环境实测与逐步开工顺序见 §七**。

**2026-10-29 实测补正**：「FreeMote 工具已在本机」成立，但**位置不是** `Android/FreeMote-SDK-3.8-beta.1`（那里面只有 Windows-DX9 示例，**没有** exe）。真正的 CLI 在 **`test\FreeMote\`**：

```text
test\FreeMote\PsbDecompile.exe   ← psb.m → json（解包/校验）
test\FreeMote\EmtConvert.exe     ← E-mote 模型转换
test\FreeMote\PsBuild.exe        ← json → psb
test\FreeMote\lib\FreeMote*.dll  ← 库本体
```

⇒ **E0 的「解出模型 / 转 pure PSB / 读层数」这一段，工具链已经齐了；唯一缺的是 Rust（`rustc`/`cargo`/`cargo-ndk`）。**

## 六、相关文档

- [E-mote原生层施工方案.md](E-mote原生层施工方案.md)：eluna 架构、11 接口、E0–E7 工期
- [E-mote与授权分析.md](E-mote与授权分析.md)：skinship 23 场景、3.x 控制器、四条路径
- [Android交接.md](../现状/06-构建验收与调试.md)：`motion_body.bin` 24 MB、服装在 E-mote 里
- [Android资产清单.md](../现状/06-构建验收与调试.md)：motion 294 文件 / 168 json / 126 png
- [eluna审计报告.md](eluna审计报告.md)：网格变形风险、许可证缺口

---

## 七、当前主线：运行时实现（2026-10-29 起）

> 2026-10-29 定：**EXTRA 右侧滚动条不做**（[进度总览.md](进度总览.md) §二 第 14 行），主线程转到 **E-mote 运行时实现**。
> 本节只写「先做什么、拿什么判通过」；架构、11 个接口、E0–E7 工期仍看 [E-mote原生层施工方案.md](E-mote原生层施工方案.md)。

### 7.1 环境实测（2026-10-29，本机）

| 项 | 实测 | 影响 |
|---|---|---|
| `rustc` / `cargo` | **已装**：1.99.1，`D:\rust\{rustup,cargo}`（用户要求装 D 盘）；源用 **USTC 镜像**（官方站 45 KB/s，清华 GET 403） | E0 用上了；E1 直接复用 |
| `cargo-ndk` | **已装 4.1.2**（`cargo ndk --version` 可用；注意它只能经 `cargo ndk` 调用，直接跑 exe 会提示） | E1 可直接开跑 |
| Android NDK | `<用户目录>\AppData\Local\Android\Sdk\ndk\30.0.16248370` | **已就绪**，不用另装 |
| `git` | `D:\Git\cmd\git.exe` | 可 clone |
| eluna 源码 | `D:\dev\eluna`（`main` tarball 解出，**无 .git**）；包名 `eluna_rs`、lib `eluna`、**MPL-2.0**；需打 `Android/patches/eluna-psb-size0-array.patch` | E0 已用它跑通 |
| GitHub 直连 | **不通**（`Connection was reset`）；走 `gh-proxy.com` 的 tarball 拿到源码 | 后续更新 eluna 也得走代理 |
| `cmake` | 不在 PATH | 只影响既有 ATRAC9 原生库：Gradle 自 EX53 起**跳过 CMake 任务、复用现成 `.so`**，不是新故障 |
| FreeMote CLI | **在位**：`test\FreeMote\PsbDecompile.exe` / `EmtConvert.exe` / `PsBuild.exe` | E0 的「解 PSB / 校验」不用另装工具 |
| 模型数据 | `GUI\资源\motion` 共 166 条：**44 个 `.psb.m` + 61 个 `.psb.m.json` + 61 个 `.resx.json`**；`pm_emt_isl_aa_体のみ.psb.m.json` **存在**（可作 E0 的比对基准） | §四 的对比对象成立，无需先跑解包 |

### 7.2 开工顺序（E0 ✅ → **E1 下一站**）

> 1–6 是 E0 的步骤，**已在 2026-10-29 全部完成并通过**（结果见 §四 表格与 [E0_基线.md](E0_基线.md) §六）；以下是留档 + E1 起点。

1. **装工具链**：rustup → `rustup target add aarch64-linux-android` → `cargo install cargo-ndk`；`ANDROID_NDK_HOME` 指向上表那个 NDK。
2. **取代码**：`git clone` `xmoezzz/eluna`（来源见 [eluna审计报告.md](eluna审计报告.md) §一；作者未补 LICENSE —— 记为风险，不阻塞 E0）。
2b. **FreeMote 已齐**，不用装：直接用 `test\FreeMote\PsbDecompile.exe` 把 `pm_emt_isl_aa_体のみ.psb.m` 解成 json 做比对，或 `EmtConvert.exe` 转 pure PSB。
3. **E0 数据闸门**（即 §四 那张表）：`motion_body.bin` → 解出 1 个 `pm_emt_isl_aa_体のみ` → pure PSB → eluna `psb::parse` → `emote_runtime_parity_report`。
   **实测补充**：本作 PSB 必须先打 `Android/patches/eluna-psb-size0-array.patch`（原版对全部 5 个 PSB 报 `InvalidArrayType(12)`）；且 `EmoteRuntime` 加载要 **64 MB 栈**（深度 29 的递归在 1 MB 栈溢出）。
4. **对比对象**：`GUI/资源/motion/pm_emt_isl_aa_体のみ.psb.m.json` 的 `all_parts` / `body_parts`。
5. **判通过**：层数对得上、`タイムラインのみ` 标签可枚举、10 个控制器可列出、网格能解析顶点/三角带、`tex-texture.webp` 能绑定。
6. **判不通过**：把**缺哪一项**写回本文（不写「大概不支持」），再按 §五 退路选 B 形态或自研网格；**结论出来之前不写 JNI**。

### 7.3 下一步：E1（Android 编译 + JNI 最小可调用）

| # | 事项 | 判据 |
|---|---|---|
| 1 | ~~装 `cargo-ndk`~~ **✅ 已装 4.1.2**（2026-10-29；一次只跑一个 cargo，否则抢 pack 锁） | `cargo ndk --version` → `cargo-ndk 4.1.2` |
| 2 | eluna 加 `crate-type = ["cdylib"]` 的薄壳 crate（不是改 eluna 本体），`cargo ndk -t arm64-v8a build` | 产出 `lib*.so`，`llvm-nm` 能看到 JNI 符号 |
| 3 | JNI 最小面：`nativeParse(path) -> String`（返回层数/时间线/控制器摘要） | 平板 `BAH3-W59` 上调一次，日志与 E0 数字一致（364/795/187） |
| 4 | **大栈**：JNI 侧自建 `pthread`（栈 ≥ 64 MB）或专用大栈工作线程 | 不崩、不 overflow；否则必踩 §六 6.3 |
| 5 | 携带补丁 | 未打补丁的 eluna ⇒ `InvalidArrayType(12)`，直接判失败 |

### 7.4 这一轮明确不做

- 不往 EX83 的 skinship UI 壳里再加交互（换装生效、好感度、触摸）—— 等运行时接上再回填，否则等于给假角色加假按钮。
- 不动 `StageRenderer` 的 2D 面板体系；`MotionDoc` 继续只做 UI。
- 不把 FreeMote 放进运行期（理由见 §二）。
