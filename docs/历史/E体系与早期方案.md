# E 体系施工与早期方案

> 由以下文档合并（原文见 git 历史）：
- 历史/E0_基线.md
- 历史/E1_JNI接入.md
- 历史/E2_软件光栅与拼装.md
- 历史/E2b_skinship接入.md
- 历史/E-mote路线定案与E0.md
- 历史/E-mote原生层施工方案.md
- 历史/E-mote多部件组装与原生参照.md
- 历史/E-mote驱动脱壳方案.md
- 历史/E-mote与授权分析.md
- 历史/A方案-几何渲染与动感.md
- 历史/Android移植计划.md

> 合并日期 2026-11-29；总目录见 [../README.md](../README.md)。

## 来源：历史/E0_基线.md

> 2026-10-29。E0 闸门 = 「eluna 能解析本作 3.8 模型」（[E-mote路线定案与E0.md](E体系与早期方案.md) §四）。
> 本文冻结一组可对照的数字，并记录 **eluna 实测对账结果**。
> **状态（2026-10-29 收尾）**：
> - **数据侧 ✅**：解包 84/84、JSON 与仓库既有**逐字节相同**（第三节）；
> - **运行时侧 ✅**：eluna 解析同一 PSB，层数/帧/mesh/类型分布/控制器**逐项一致**，`RUNTIME LOAD = OK`（第六节）；
> - **代价**：必须打 1 个补丁（`transplant/Android/patches/eluna-psb-size0-array.patch`）+ 64 MB 栈（第六节）。

---

## 一、结论（三条）

1. `motion_body.bin`（24,674,645 B）+ `motion_info.psb.m`（5,374 B）→ `info-psb` 解出 **84 / 84** 条 raw PSB；文件头 `50 53 42 00 03 00 00 00` = `PSB\0` v3 ⇒ **已是解密后的纯 PSB，eluna 可直接吃**，不需要再过 EmtConvert。
2. `pm_emt_isl_aa_体のみ.psb.m`（9,015,376 B）→ JSON（3,487,384 B），**SHA256 前 16 位 `652EEFC11FB9FFBA`，与 `GUI/资源/motion/` 里既有的同名 json 完全一致** ⇒ FreeMote 通道可复现，本文第三节的数字可以当基准。
3. 纹理侧齐：`tex-texture.png` 348,028 B；`source.tex.texture = 2048×1024 RGBA8`；另有 **29** 个 icon 条目。

---

## 二、可复跑命令

```powershell
$root = '<工作区>'
$sc   = "$root\work\_e0\motion"
New-Item -ItemType Directory -Force -Path $sc, "$root\work\_e0\info", "$root\work\_e0\json" | Out-Null

# 1) 把 index 与 body 复制到隔离目录（必须在同一目录）
Copy-Item -LiteralPath "$root\game\Plastic Memories\windata\motion_info.psb.m" -Destination $sc -Force
Copy-Item -LiteralPath "$root\game\Plastic Memories\windata\motion_body.bin"   -Destination $sc -Force

# 2) 解出 84 条条目
Push-Location $sc
& "$root\test\FreeMote\PsbDecompile.exe" info-psb -k 38757621acf82 -l 131 -o "$root\work\_e0\info" 'motion_info.psb.m'
Pop-Location

# 3) 单条模型 → JSON
& "$root\test\FreeMote\PsbDecompile.exe" psb -o "$root\work\_e0\json" "$root\work\_e0\info\motion\pm_emt_isl_aa_体のみ.psb.m"
```

**四个坑（都踩过）**：

| 坑 | 现象 | 做法 |
|---|---|---|
| 不给 `-o` | 84 个文件写在输入旁边（此前污染过 `windata`，已复原） | 永远带 `-o` |
| body 与 index 不同目录 | `Assume Body FilePath` 找不到 body | 两个文件先复制到同一目录 |
| 把 `-LiteralPath` 传给 exe | `Exception.ToString() 失败` / 参数被当文件名 | PowerShell 的 `-LiteralPath` 只给自己 cmdlet；exe 用变量传路径 |
| 以为 `GUI/资源/motion/*.psb.m` 是模型二进制 | 它们其实是**目录**（装 `tex-texture.png`），`Length` 为空 | 模型只在 `motion_body.bin` 里，只有解出来才有 PSB |

---

## 三、E0 对照数字（eluna 必须逐项对上）

以 `pm_emt_isl_aa_体のみ` 为准（除非另注）：

| 项 | 实测 | 说明 / 判据 |
|---|---|---|
| PSB 版本 | `3.03`，`spec = win` | 本作是 E-mote **3.8** 数据；解析器不能只认 3.9 |
| `screenSize` | **800×1080**（`originX/originY = 0`） | ⚠ 不是游戏的 960×544 ⇒ 渲染前必须做坐标换算，不能直接用舞台坐标 |
| 层数 | **364** | 递归 `children`；`layerIndexMap` 只索引 22 个具名层 |
| 最大嵌套深度 | **29** | `all_parts/全体構造` 一条链 |
| layer `type` 分布 | `{0:285, 1:9, 2:60, 3:8, 12:2}` | 3 = 模型引用层，12 = 模板/遮罩（stencil） |
| 帧总数 | 1444 | `frameList` 元素合计 |
| **带 `mesh` 的帧** | **795** | 网格变形就在帧的 `content.mesh` 里，不是独立表 |
| content 键次数 | mask 1071 / icon 805 / src 805 / **mesh 795** / coord 46 / color 42 / bm 29 / zx,zy 7 / angle 6 / opa 4 / motion 8 | 解析器要覆盖这些键才有意义 |
| `variableList` | **35** | `move_UD`/`move_LR`/`body_UD`/`body_LR`/`bust_*`/`face_*` 等，带 -30..30 帧标签 |
| `instantVariableList` | 4 | `face_eye_open` / `face_eyebrow` / `face_mouth` … |
| `timelineControl` | **187**（其中 **178** 非「`-----` 分隔注释」条） | 表情/动作时间线；样本：`表情_微笑み` / `表情_笑顔` / `表情_真剣` |
| `transitionControl` | 23 | 过渡参数白名单 |
| `clampControl` | 6 | 头/瞳/身体等 ±30 夹取 |
| `eyeControl` | 1 | `blinkFrameCount=16`、`blinkIntervalMin/Max=30/180` |
| `eyebrowControl` | 1 | 5 档 `edge` |
| `mouthControl` | 1 | 口型 `face_mouth`（talk 层 `face_talk`） |
| `hairControl` | 4 | 前髪/横髪…（含 `length:[64,48]`） |
| `bustControl` | 2 | `friction=0.125`、`gravity=0.3`、`spring=0.03125` |
| `partsControl` | 2 | 饰品摇摆 |
| `selectorControl` | 1 | `arm_type`，5 个选项 `fade_a..fade_e` |
| `loopControl` | 0 | 该模型无循环控制 |
| `mirrorControl` | 1 | 仅 `variableMatchList` |
| `customPartsOrder` | 43 | 换装部件顺序 |
| 纹理 | `2048×1024 RGBA8`、`pixel:"#resource#0"` | 对应 `tex-texture.png` |
| icon 条目 | 29 | `0000..0011` 等 |
| `タイムラインのみ` 变体 | 层 **1**（`type=3` 模型引用）、`timelineControl` 187、无纹理 | 时间线与身体/头部是**分文件**的，eluna 要能合并加载 |

> **没有出现的控制器**：`graphControl` / `windControl` 在该模型的 `metadata` 里**不存在**。
> 所以 E0 只要求「列出实际存在的控制器」；wind 是否只存在于别的变体，**本轮未核（不知道）**。

---

## 四、这批数字怎么用

1. eluna 的 `sdk.rs::emote_runtime_parity_report` 输出按第三节逐项对照；**任一项对不上就记下具体项**，不要笼统写"不支持"。
2. 层数与 mesh 帧数是**最容易暴露解析缺陷**的两项（364 层 / 795 帧），优先核这两个。
3. `screenSize=800×1080` 与游戏舞台 960×544 不一致，是渲染阶段（E2）必须先解决的换算，不是 E0 的判据，但要提前记着。

---

## 五、产物与清理

| 路径 | 内容 |
|---|---|
| `work/_archive/probes/_e0/motion/` | 复制的 `motion_info.psb.m`（5,374 B）+ `motion_body.bin`（24,674,645 B） |
| `work/_archive/probes/_e0/info/motion/` | 84 条 raw PSB（最大 `pm_title.psb.m` 29,988,256 B） |
| `work/_archive/probes/_e0/json/` | `pm_emt_isl_aa_体のみ` + `_タイムラインのみ` 的 JSON 与 `tex-texture.png` |
| `work/_archive/probes/_e0/baseline2.js` | 第三节数字的计算脚本（`node work/_archive/probes/_e0/baseline2.js <json...>`） |

**未污染原始资源**：`game/Plastic Memories/windata/` 只有复制、没有写入；`GUI/资源/motion/` 未改动（`-o` 全程显式指定）。
---

## 六、运行时侧：E0 通过（2026-10-29）

用 **eluna**（`xmoezzz/eluna` 的 `main`，2026-10-29 取）解析同一份 PSB，结果与第三节**逐项相同**。

### 6.1 对账表

| 项 | FreeMote 基线（第三节） | eluna 实测 | 结论 |
|---|---|---|---|
| 解析 | JSON 导出成功 | `PsbFile::parse` + `EmoteRuntime` 加载成功 | ✅ |
| 层数 | 364 | **364** | ✅ |
| 最大深度 | 29 | **29** | ✅ |
| 帧总数 | 1444 | **1444** | ✅ |
| mesh 帧 | 795 | **795** | ✅ |
| layer type 分布 | `{0:285, 1:9, 2:60, 3:8, 12:2}` | **完全一致** | ✅ |
| content 键 | mask 1071 / icon 805 / src 805 / mesh 795 / coord 46 / color 42 / bm 29 / zx,zy 7 / angle 6 / opa 4 / motion 8 | **完全一致** | ✅ |
| 时间线 | 187（178 条非注释） | 187（179 条非注释，见 6.4） | ✅ 等价 |
| 控制器 | selector 1 / clamp 6 / loop 0 / mirror 1 / stereovision 1 / transition 23 / eye 1 / eyebrow 1 / mouth 1 / bust 2 / hair 4 / parts 2 | selector 1 / clamp 6 / loop 0 / mirror ✓ / stereovision ✓ / transition 23 / eye 1 / eyebrow 1 / mouth 1 / physics 8 / parts 2 | ✅ |
| `unsupported_fields` | — | **空** | ✅ |
| 运行时状态 | — | `RUNTIME LOAD = OK`，`state head_UD = 0` | ✅ |

**六个 PSB 全部通过**（不只是模型）：`pm_emt_isl_aa_体のみ`、`..._タイムラインのみ`、`pm_skinship_bg`(16 MB)、`pm_extra_album`(19 MB)、`pm_extra_diary`(25 MB)、`pm_title`(28.6 MB)、`pm_saveload`(5 MB)。

### 6.2 必须打的补丁（eluna 原版解析全部失败）

原版对**全部 5 个实测 PSB** 都报同一个错：

```text
psb parse: InvalidArrayType(12)   ← offset 28260（pm_emt_isl_aa_体のみ）
```

**成因**：本作 PSB 里有 `0d 00 0c` 这样的数组头 —— 长度类型 `0x0D`（1 字节）、长度 `0`、元素类型 `0x0C`。
eluna 把长度/元素类型码的合法范围写成 `0x0C+1 ..= 0x0C+8`（1..8 字节），**排除了 0 字节**；而 `0x0C` 正是它自己的 `PSB_TYPE_INTEGER_ARRAY_N`（= 0 字节），与 int 的 `0x04..0x0C`（0..8 字节）同一套「基址 + 字节数」编码。

**补丁**：`transplant/Android/patches/eluna-psb-size0-array.patch`（4 处下界 `0x0D → 0x0C` + `read_partial_u64` 的 `size == 0` 分支）。打完补丁即全部通过。
**上游状态**：未提交上游，本仓库只留补丁与说明；补丁头写了复现方式。

### 6.3 栈需求（会咬人的地方）

层树深度 29（`全身変形基礎` 一条链 320 层），`EmoteRuntime::from_path` 在 **debug / 默认 1 MB 栈**下直接：

```text
thread 'main' has overflowed its stack
```

开 **64 MB** 栈的线程再调就正常（探针即这么做的）。E1 起在 Android 上要注意：**JNI 线程栈默认只有 1–2 MB**，必须自己 `pthread_attr_setstacksize` 或把加载放到大栈工作线程，否则真机会直接崩。

### 6.4 两处口径差异（不是错误）

- **变量数 60 vs 35**：第三节的 35 是 `metadata.variableList` 的长度；eluna 的 `variables` 是**播放器变量表**（含各层 `parameterize` 带出的变量），所以是 60。两者都对，对账时别混。
- **时间线注释条 178 vs 179**：FreeMote 侧我只按 `-----` 前缀数；eluna 侧第一条是纯 `--------------`。相差 1 条是过滤器差异，不是数据差异。

### 6.5 环境（本机实测）

| 项 | 值 |
|---|---|
| rustc / cargo | **1.99.1**（`58cf8f9c3 2026-10-13`），rustup **1.29.2** |
| 安装位置 | `RUSTUP_HOME=D:\rust\rustup`、`CARGO_HOME=D:\rust\cargo`（用户要求装 D 盘） |
| 下载源 | **USTC 镜像**（`RUSTUP_DIST_SERVER=https://mirrors.ustc.edu.cn/rust-static`，4.8 MB/s）。官方站仅 45 KB/s；清华 `rustup` 目录对 GET 返 403（只放行 HEAD） |
| crates 源 | rsproxy 稀疏索引（`D:\rust\cargo\config.toml`） |
| Android NDK | `30.0.16248370`（`%LOCALAPPDATA%\transplant\Android\Sdk\ndk`），供 E1 用 |
| eluna | `D:\dev\eluna`（tar 包解出，**无 .git**，故无法记 commit）；workspace：`crates/{eluna,eluna_player,psb_extract}`；包名 `eluna_rs`、lib 名 `eluna`、**MPL-2.0** |
| GitHub 直连 | **不通**（`Recv failure: Connection was reset`）；用 `gh-proxy.com` 下的 tarball |
| 探针 | `D:\dev\e0probe`（`cargo run` 打印上面全部数字；E0 的复现入口） |

### 6.6 E1 之前还缺

- `cargo-ndk` **未装完**（安装到一半被停掉：两个 cargo 抢 `CARGO_HOME` 的 pack 锁，先保 E0 编译）。装它才能 `cargo ndk -t arm64-v8a build`。
- JNI 外壳、`SurfaceView`/共享纹理、Android 侧大栈线程 —— 都还没开始。


## 来源：历史/E1_JNI接入.md

> 2026-10-29。前置：**E0 已通过**（[E0_基线.md](E体系与早期方案.md)）——同一条 PSB，eluna 与 FreeMote 的层数/帧/mesh/控制器逐项一致。
> 本文只讲 **怎么在 Android 上跑起来**；渲染（wgpu / Surface）与控制器接线属于 E2 之后。

---

## 一、这一层做了什么

```text
Kotlin: EmoteNative.parseModel(path)          ← 只有两个方法：parseModel / abi
   │  JNI（符号 Java_com_plamemo_player_EmoteNative_parseModel）
   ▼
Rust:   transplant/Android/eluna-jni（cdylib: libeluna_jni.so）
   │  ① 开 64 MB 栈的线程（必须，见 §四）
   │  ② catch_unwind，panic 不带崩 App
   ▼
eluna:  transplant/Android/third_party/eluna/crates/eluna（上游副本 + 1 个补丁）
```

**刻意不做的事**：不渲染、不建 Surface、不碰 `StageRenderer`；这一层只回答「设备上能不能解析、数字对不对」。

## 二、文件清单

| 路径 | 作用 |
|---|---|
| `transplant/Android/third_party/eluna/` | eluna 源码副本（只 `crates/eluna`，654 KB，MPL-2.0），含 `NOTES.md` 记来源与改动 |
| `transplant/Android/patches/eluna-psb-size0-array.patch` | 让 eluna 接受「0 字节数组」编码；**副本里已应用** |
| `transplant/Android/eluna-jni/` | JNI 薄壳 crate：`src/model.rs`（解析摘要，JNI 与 CLI 共用）、`src/lib.rs`（JNI 导出）、`src/bin/e0probe.rs`（设备上直接跑的命令行探针） |
| `transplant/Android/src/app/src/main/jniLibs/arm64-v8a/libeluna_jni.so` | 构建产物（1.6 MB），打包进 APK |
| `transplant/Android/src/app/src/main/java/com/plamemo/player/EmoteNative.kt` | Kotlin 侧：`System.loadLibrary("eluna_jni")` + 两个 external 方法 |
| `MainActivity.kt` 的 `emoteparse` 分支 | 调试入口：`--es emoteparse <psb 路径>` → 后台线程解析 → `logcat -s PMEmote` |
| `transplant/Android/tools/emote_e1_probe.ps1` | 设备验证 A：推 arm64 二进制 + PSB，`adb shell` 直接跑（不用装 APK） |
| `transplant/Android/tools/emote_e1_jni.ps1` | 设备验证 B：装 APK → 推 PSB → `am start --es emoteparse` → 抓 logcat |

## 三、构建

```powershell
$env:RUSTUP_HOME='D:\rust\rustup'; $env:CARGO_HOME='D:\rust\cargo'
$env:ANDROID_NDK_HOME='<用户目录>\AppData\Local\transplant\Android\Sdk\ndk\30.0.16248370'
$env:PATH='D:\rust\cargo\bin;' + $env:PATH

# 1) .so（同时产出设备用命令行探针）
cd transplant\Android\eluna-jni
cargo ndk -t arm64-v8a -o jniLibs build --release
#   → jniLibs/arm64-v8a/libeluna_jni.so
#   → target/aarch64-linux-android/release/e0probe

# 2) 拷进 APK 的 jniLibs
Copy-Item jniLibs\arm64-v8a\libeluna_jni.so ..\src\app\src\main\jniLibs\arm64-v8a\ -Force

# 3) 打 lite 包（JNI 验证不需要 1.2 GB 全量资产）
cd ..\src
.\gradlew.bat assembleDebug -Plite=1
```

实测耗时：`cargo ndk` **18.4 s**（release）；产物 `ELF64 / AArch64 / DYN`，1,638 KB。

> **一键脚本**：`powershell -ExecutionPolicy Bypass -File transplant\Android\tools\build_eluna_jni.ps1`（arm64-v8a + x86_64 都编，自动拷进 jniLibs）。
> `.so` 与 `libatrac9dec.so` 同约定：**被 `.gitignore` 的 `*.so` 忽略**，由构建生成，不入库。

## 四、两个必须记住的约束

1. **64 MB 栈**。层树深度 29，`EmoteRuntime::from_path` 在 1 MB 栈直接 `has overflowed its stack`。
   Android 的 JNI 线程栈更小 ⇒ 所以 `model::summarize_here()` **自己开 64 MB 栈的线程**再解析，调用方不用管。
   **不要**在别的线程直接调 `summarize()`。
2. **补丁必须在**。未打补丁的 eluna 对本作**全部** PSB 报 `InvalidArrayType(12)`（原因见 [E0_基线.md](E体系与早期方案.md) §6.2）。

## 五、设备验证（两条路，互为对照）

### A｜命令行探针（快，不需要装 APK）

```powershell
powershell -ExecutionPolicy Bypass -File transplant\Android\tools\emote_e1_probe.ps1
```

推到 `/data/local/tmp` 后直接 `./e0probe model.psb`，末尾会打 `RESULT=PASS`。
判据：`layers=364` / `depth=29` / `mesh_frames=795` / `timelines=187` / `RUNTIME_LOAD=OK`。

### B｜APK 里的 JNI

```powershell
powershell -ExecutionPolicy Bypass -File transplant\Android\tools\emote_e1_jni.ps1
```

等价于：

```text
adb install -r app-debug.apk
adb shell mkdir -p /sdcard/transplant/Android/data/com.plamemo.player/files/e0
adb push model.psb /sdcard/transplant/Android/data/com.plamemo.player/files/e0/model.psb
adb logcat -c
adb shell am start -n com.plamemo.player/.MainActivity --es emoteparse /sdcard/transplant/Android/data/com.plamemo.player/files/e0/model.psb
adb logcat -d -s PMEmote:*
```

判据：logcat 里先有 `abi=arch=aarch64 os=android big_stack_mb=64`，再有 E0 那组数字，最后 `parse done in N ms`。

> 说明：两个脚本都是**纯 ASCII + `$PSScriptRoot` 推导路径**。仓库路径含中文，若把中文写进 `.ps1`，
> PowerShell 5.1 会按 ANSI 读文件、路径直接坏掉（本轮已踩过一次）。

## 六、结果（2026-10-30 实测）

### 6.1 模拟器（x86_64，API 37）—— A/B 两条都过

平板当时不在线，先补了 **x86_64** 目标（`rustup target add x86_64-linux-android`），在 `Medium_Phone_API_37.0` 上把两条路都验掉：

**B｜APK 里的 JNI**（`adb logcat -s PMEmote`，原始日志）：

```text
I PMEmote : abi=arch=x86_64 os=android big_stack_mb=64
I PMEmote : psb_version=3 encrypted=false names=277 strings=539 resources=1
I PMEmote : layers=364
I PMEmote : depth=29
I PMEmote : frames=1444
I PMEmote : mesh_frames=795
I PMEmote : types={"0": 285, "1": 9, "12": 2, "2": 60, "3": 8}
I PMEmote : timelines=187 timelines_real=179
I PMEmote : variables=60
I PMEmote : controls: selector=1 clamp=6 loop=0 mirror=true stereovision=true transition=23 physics=8 parts=2 eye=1 eyebrow=1 mouth=1 unsupported=[]
I PMEmote : runtime motions=1 ["全体構造"]
I PMEmote : runtime timelines=187
I PMEmote : runtime vars=60
I PMEmote : state head_UD=0
I PMEmote : RUNTIME_LOAD=OK
I PMEmote : parse done in 1242 ms
```

**A｜命令行探针**（`/data/local/tmp/e0probe`）：

```text
layers=364  depth=29  mesh_frames=795  timelines=187  RUNTIME_LOAD=OK  RESULT=PASS
```

⇒ **与 E0 基线完全一致**；JNI 符号名、Kotlin 侧 loadLibrary、64 MB 栈线程、panic 保护全部走通。

> 说明：这条是 **x86_64** 的验证；**arm64 真机（平板）仍需插上再跑一遍**（下面 6.2）。

### 6.2 状态表

| 项 | 状态 | 证据 |
|---|---|---|
| arm64 交叉编译（.so + 探针） | ✅ | `ELF64 / AArch64 / DYN`，`libeluna_jni.so` 1,638 KB；探针 1,636 KB |
| APK 打包两个 ABI | ✅ | `lib/arm64-v8a/libeluna_jni.so` + `lib/x86_64/libeluna_jni.so`（`unzip -l`） |
| JNI 符号导出 | ✅ | `llvm-nm -D`：`Java_com_plamemo_player_EmoteNative_parseModel` / `_abi` |
| 设备 A｜命令行探针（x86_64 模拟器） | ✅ | `RESULT=PASS` |
| 设备 B｜APK JNI（x86_64 模拟器） | ✅ | 上面 1242 ms 的 logcat |
| 设备 A/B｜**arm64 平板** | ⏳ 待插上 | 脚本已就绪，一条命令 |

### 6.3 构建期踩的两个坑

| 坑 | 现象 | 解法 |
|---|---|---|
| **`%TEMP%` 不可写** | `compileDebugKotlin` 失败：`AccessDeniedException: ...\Temp\kotlin-compiler-in-lamemondroid-*.alive` | 构建时把 `TMP/TEMP` 与 `-Djava.io.tmpdir` 指到工作区 `transplant/.tmp-gradle`（已进 `.gitignore`） |
| **模拟器是 x86_64** | 只有 arm64 的 so 时，模拟器上 `loadLibrary` 必失败 | 加 `x86_64-linux-android` 目标并打进 APK；`EmoteNative` 用 `try/catch` + `loadError()` 兜底，不崩 |


## 来源：历史/E2_软件光栅与拼装.md

> **现状看 [`skinship渲染现状.md`](skinship.md)**（§四列的「位姿/mesh/stencil 三个下一步」已部分结案：位姿已用数据挂点解决，mesh 待攻，stencil 未做）。

> 前置：E1 已把 eluna 编进 Android（[E1_JNI接入.md](E体系与早期方案.md)），E0 已对账（[E0_基线.md](E体系与早期方案.md)）。
> 本文是**"角色真的能被画出来"**的第一步。

---

## 一、为什么先做软件光栅（决策）

真机渲染有两条路：wgpu（eluna 自带）/ 复用项目现有 GLES2。两条都要接 Surface、纹理、混合态，
而且都**没法先证明「数据→顶点→像素」这一步是对的**（画错了分不清是数据错还是管线错）。

所以先写一个**纯 CPU 的最小光栅器**（`transplant/Android/eluna-jni/src/render.rs`，约 300 行）：

- 输入：PSB + PNG 纹理 + 输出 PNG；
- 只做四件事：读 `EmoteStaticScene` 的 sprite → 算四角（center/scale/rotation/世界矩阵）→ 三角形光栅 → src-over 混合；
- 不依赖任何 GPU、任何 Android API ⇒ **桌面（Windows）、模拟器、平板跑出同一张图**。

这一步同时也是 E2 后半段的"参考实现"：GLES 版接上后，逐像素对这张图即可。

## 二、做成了什么

| 能力 | 状态 | 依据 |
|---|---|---|
| 解析 + 取出 sprite 列表 | ✅ | 体のみ **29** 个、頭のみ **45** 个可见 sprite |
| 纹理（2048×1024 / 2048×2048） | ✅ | `tex-texture.png` 由 FreeMote 从 PSB 资源区解出 |
| 变换（center/size/scale/rotation/世界矩阵） | ✅ | 与上游 player 的 `sprite_vertices` 同口径 |
| 四角颜色 × 层透明度、src-over | ✅ | `corner_colors` + `opacity` |
| 画家算法（按 z 升序） | ✅ | `scene.sprites` 按 `z` 排序 |
| **桌面与设备逐字节一致** | ✅ | 同一帧 PNG：桌面 `703755E6…0BE5` = 模拟器（x86_64）`703755E6…0BE5`，**466,922 B** |
| **mesh 贝塞尔变形** | ✅ 已做（2026-10-30 晚） | 按 `mesh.division_x/y` 网格细分，每格 2 三角；顶点位置 = `mesh.sample(u,v)` × sprite 尺寸 + 变换，UV/四角颜色按 (u,v) 插值（与上游 `mesh_sprite_vertices` 同口径）。**这是"头歪折"的真因**：45/45 头部 sprite 都带 mesh，按矩形画必然错位 |
| **遮罩（parent_mask / stencil）** | ✅ 已做（2026-10-30 深夜） | 按 `composite_mask_owners` 找 owner 的 composite 源层（脸的遮罩 = `■輪郭 + ■耳L + ■耳R`），先把这些层用同一条光栅管线渲成 alpha 图，再给带 `parent_mask_path` 的层逐像素乘 alpha。**这是额头那条深色带的真因**：3 个 `髪揺れ_前髪` 影子层本该被脸轮廓裁掉 |
| 粒子 / feedback 历史帧 | ❌ 未做 | —— |

### 出图

| 文件 | 内容 |
|---|---|
| `docs/img/e2/body.png` | **身体**（`体のみ`）：制服、领带、工牌、裙子、靴子，比例与配色都对 |
| `docs/img/e2/character.png` | **完整角色**（身体 + 头，mesh 变形 + `fit` 对齐）："歪折"已消失 |
| `docs/img/e2/character_device.png` | 与上一张**逐字节相同**的模拟器产物（mesh 路径同样跨平台一致，424,336 B，SHA256 `034406BD…26F53`） |

![完整角色](../img/e2/character.png)

![与上游参考帧对照（左=我们，右=eluna_player 软件合成）](../img/e2/ref_compare.png)

![身体](../img/e2/body.png)

![完整角色](../img/e2/character.png)

## 三、为了画出头，又给 eluna 补了一刀

头/脸是**独立的 PSB**，其对象名不是 `all_parts` 而是 `head_parts` / `face_parts`。
上游 `find_base_object` 先信 `metadata.base.chara`（这些部件包里是模板值 `all_parts`，存在但 **motion 为空**），
拿不到 motion ⇒ `cannot determine base Emote object`。

**补丁**：`transplant/Android/patches/eluna-base-object.patch` —— 改成「对象必须真有非空 motion 才算基对象」，
顺序 `chara → all_parts/body_parts/head_parts/face_parts → 任意有 motion 的对象 → 原兜底`。
对 `体のみ` 无副作用（它的 chara=all_parts 且 motion 非空）。

实测该补丁前后：`頭のみ` 从「0 条 motion」变成 `head_parts/頭部変形基礎`（380 层）+ `頭部全体変形`（13 层），能出图。

## 四、头的位姿：已对齐（`fit`，推理值）

**结论**：头不需要缩放（`輪郭` 190×227、`前髪` 236×186，与身体 `胴体` 247×497 同一量级），
差的只是**平移** —— 头模型有自己的局部原点（脸中心在 `y≈+276`），身体脖子在 `y≈-432`。

**做法**：给部件加显式仿射 `%sx,sy,dx,dy`（先绕原点缩放再平移），并用**骨骼点对位**推出来：

| 参照 | 身体 `体のみ` | 头 `頭のみ` | 用法 |
|---|---|---|---|
| 脖子 / 脸中心 | `■首` wt = `(-143.3, -431.8)` | `■輪郭` wt = `(-13.1, 276.1)` | `dx = -143.3 - (-13.1) ≈ -130` |
| 纵向 | 脖子顶 ≈ `-483` | 脸中心 `276.1` | `dy` 试 `-800 / -820 / -845`，取 **-800** |

- `-820` 时下巴与领口之间还露出一小块**身体的黑色头占位**；`-800` 正好被下巴盖住；`-845` 头会浮起来。
- 命令：`e0probe parts out.png 1.0 <body.psb> <bodyTex> "<head.psb>%1,1,-130,-800" <headTex>`

> ⚠ **这是推理值**（由骨骼点 + 三次试画定出来），**没有和 PC 逐像素对照过**。
> 若以后在数据里找到头/身体之间的父级变换，应当用数据替换这组常数 —— 见 §七。

### 4.1 mesh 变形（已做，"歪折"的真因）

第一版按矩形画，而头的 45/45 个 sprite 全是 mesh 的 ⇒ 脸/发整体错位，看起来就是"头是歪折的"。

改成按网格细分后（每条边 `division_x × division_y` 格，每格 2 个三角）：

```text
顶点位置 = (left + mesh.sample(u,v).x * width, top + mesh.sample(u,v).y * height) → 再过 sprite 变换
UV       = lerp(uv_left..uv_right, u), lerp(uv_top..uv_bottom, v)
四角颜色 = 按 (u,v) 双线性插值
```

与上游 `mesh_sprite_vertices` 逐句同口径。效果：头不再歪折，脸/发的轮廓跟着控制点走。
桌面与模拟器仍然**逐字节相同**（424,336 B / SHA256 `034406BD…26F53`）。

### 4.2 遮罩（stencil / parent_mask）

头里 `stencil_type` 全是 0，但有 **7 个 sprite 带 `parent_mask_path`**（pass=`Filtered`）：3 个前髪影子挂在 `■輪郭/stencil`，眼/高光挂在各自的 `ステンシル(shirome)`。

自建流程（`render.rs` 的 mask pre-pass）：

```text
对每个被引用的 owner：
  sources = scene.composite_mask_owners[owner]        # 脸的：■輪郭 + ■耳L + ■耳R
  把 path == source（或以 source/ 开头）的 sprite 用同一管线画进 buffer
  取 alpha 通道存成 mask
画带 parent_mask 的 sprite 时：alpha *= mask[x,y]/255
```

效果：额头那条横贯全脸的深色带消失（见 `character.png`）。

### 4.3 与上游软件合成帧对照（**仅粗对照，不是权威**）

上游 `eluna_player` 自带 **软件合成导出**（不需要 GPU）：

```powershell
eluna_player.exe --input <model.psb> --dump-frames <dir>     # 导出 30 帧 PNG
```

> ⚠ **2026-10-30 更正**：这张对照**不能当判据**。读 `eluna_player` 的 `write_scene_png`（`--dump-frames` 的实现）可见它是**简化合成器**：
> 只跳过 `MaskGeneration` pass，**完全不应用 `parent_mask`/`stencil`**；**不按 z 排序**（直接按 scene 顺序）；画布固定 900×1400；
> 而且它建场景时灌了 `default_value` 变量（我们试过，头会被拉歪）。两边世界坐标也不同（它 `bounds=(-493,61,493,909)`，我们 `(-672,-21,688,957)`）。
> ⇒ 差异**不能**推出"我们错"或"它错"。

我们做的并排图（`docs/img/e2/ref_compare.png`，左＝我们，右＝上游）只说明"大体轮廓/配色接近"，**不构成正确性证据**。已知差异：

1. 我们的**刘海偏短**（露出更多额头），上游刘海垂到眼睛；
2. 我们额头仍有一层**偏暗的阴影**，上游更接近正常肤色；
3. 上游那 30 帧是"建场景后**跑 30 帧播放器**（含物理）"，我们只建**静态第 0 帧**。

> 试过给 `build_motion_scene_at_with_resources_and_variables` 灌 `default_value`（与上游 `default_variable_values` 一样）：
> 结果是头被 `head_slant` 之类的默认值**拉歪**，比空表更差 ⇒ 已回退成空变量表，并在代码里写了原因。

**真值从哪来**：按 [Android移植计划.md](E体系与早期方案.md) 与 [eluna审计报告.md](审计与巡检.md) §五，
唯一被认可的保真基线是**在 ExaGear 里跑真游戏**逐帧对照（或直接在本机跑 PC 版 `game/Plastic Memories/Plastic Memories.exe`）。
在此之前，我们的渲染只能做到"**与模型数据自洽**"（层序、遮罩、mesh、纹理都对得上），**不能声称与游戏一致**。

**还没解决的两项**：

1. **身体里的黑色头占位**：`体のみ` 自带的"头槽"底色，正常应由头完全盖住；现在靠 `dy=-800` 勉强盖住，是 `fit` 的间接后果。
3. **实时**：把 CPU 版换成 GLES2（项目已有 `drawMeshQuad` 通路），目标 60fps；CPU 版留作逐像素回归基准。

## 五、怎么跑

```powershell
# 一次性：编 .so + 探针
powershell -ExecutionPolicy Bypass -File transplant\Android\tools\build_eluna_jni.ps1

# 桌面出图（注意：exe 要放在工作区外，见 §六 的坑）
# 单部件：parts <out> 1.0 <psb> <tex>
# 拼角色：头带 "%1,1,-130,-800" 的 fit（见 §四）
D:\rust\e0probe.exe parts D:\rust\character.png 1.0 body.psb body.png "head.psb%1,1,-130,-800" head.png

# 设备出图
adb push .../e0probe /data/local/tmp/e2/e0probe
adb shell 'cd /data/local/tmp/e2 && ./e0probe parts out.png 1.0 body.psb body.png head.psb head.png'
adb pull /data/local/tmp/e2/out.png
```

## 六、两个环境坑（都踩过）

| 坑 | 现象 | 解法 |
|---|---|---|
| **exe 放工作区内时子进程写文件被拒** | `create ...png: 拒绝访问。 (os error 5)`；同一条命令把 exe 拷到 `D:\rust\` 就能写 | 出图时把探针拷到工作区外运行（与 DSH 的路径策略有关，不是代码问题） |
| **vendored 源码时间戳比产物旧 ⇒ cargo 不重编** | 改了 `third_party/eluna` 的 .rs，`cargo build` 却说 `Finished` 且行为不变 | 先 `(Get-Item *.rs).LastWriteTime = Get-Date` 再编（tarball 保留了旧时间戳） |


## 来源：历史/E2b_skinship接入.md

> **现状看 [`skinship渲染现状.md`](skinship.md)**（本文只记录接入过程与当时的坑；结论以现状页为准）。

> 2026-10-30。前置：[E2_软件光栅与拼装.md](E体系与早期方案.md)（CPU 光栅能出图）、[E1_JNI接入.md](E体系与早期方案.md)（JNI 通路）。
> 本轮把**角色本体**接进平板上的 skinship 界面。

---

## 一、结果

| 画面 | 证据 |
|---|---|
| アイラの部屋（房间 + 角色 + R 按钮） | `docs/img/skinship/skinship_room.png` |
| COSTUME 换装面板（15 格 + L） | `docs/img/skinship/skinship_costume.png` |
| 第一版（角色偏小、位置偏低） | `docs/img/skinship/skinship_first.png` |

**设备实测**：平板 `BAH3-W59`（arm64 / Android 10），角色 PNG 渲染 **211–225 ms**（681×839，scale 0.5）。

## 二、做法（一条链）

```text
assets_eluna/eluna/{body.psb 8.6MB, head.psb 16.7MB, body_tex.png, head_tex.png}
   ↓ 首次进 skinship 拷到 filesDir/eluna（26 MB，之后复用）
JNI EmoteNative.renderCharacter(body, head, bodyTex, headTex, outPng, scale=0.5)
   ↓ eluna CPU 光栅：body 29 sprite + head 45 sprite（mesh/遮罩/合成 fit 全在其中）
filesDir/eluna/char.png（681×839 RGBA）
   ↓ BitmapFactory.decodeFile
GL 线程 GLUtils.texImage2D → 纹理
   ↓ StageRenderer.drawSkinshipCharacter()
drawQuad(...) 画在「背景之后、模式 UI 之前」
```

绘制顺序（与 PC 一致）：**背景 → curtain（前景剪影）→ 角色 → skinship_mode/COSTUME UI → 关闭按钮**。

## 三、位置与缩放：PC 的数字 + 一次校准

PC 的 `config/skinship_param.psb`：

| 键 | 值 |
|---|---|
| `ZoomDef` | `[0.70, 1.0]`（角色 0.70、背景 1.0） |
| `StartOffsetX` / `StartOffsetY` | `[-130, -52]` / `[224, 79.08]` |
| `MeshDivRatio` | 0.5 |

再乘**投影系数** `544/1280`（`override.nut:9250 screenProj.setZoom(544.0/1280.0)`）。

照这个算出来角色偏小、偏下（见 `skinship_first.png`），于是加了一个**经验校准**：

```kotlin
val proj = 544f / 1280f          // 模型空间 → 屏幕
val charScale = 1.10f            // 经验值（PC 观感是全身入画）
val zoom = 0.70f * proj * charScale
val cx = 480f + (-130f)          // 省却的 X
val cy = 272f + 224f * 0.70f * charScale - 160f   // -160 是上移校准
```

> ⚠ `charScale` / `-160` 是**看截图调出来的**，不是 PC 原始数值。和 §五 一起，等真机 PC 对照后再定。

## 四、踩的坑

| 坑 | 现象 | 解法 |
|---|---|---|
| **lite 包没有 motion json** | `motion load fail pm_skinship: FileNotFoundException` → 整屏黑 | skinship 必须用**全量包**（`assembleDebug` 不带 `-Plite=1`） |
| 资源重复 | `Duplicate resources: eluna/body.psb` | 全量包的 `assets` 已含 `eluna/`，删掉重复那份；统一放 `assets_eluna/`（两个 flavor 都包含） |
| `drawQuad` 签名 | 编译报 `No value passed` | 它是 `(tex, texW, texH, sx, sy, sw, sh, x, y, w, h, r, g, b, a)`，要先给源矩形 |
| 角色被剪影盖住 | 只看到背景，看不到人 | `curtain` 必须在角色**之前**画 |

## 五、待机动画（2026-10-30 第二轮）

**问题**：第一版渲染 10 帧，帧帧字节相同 —— 因为模型的 motion `全体構造` 是 **HOLD**（t=0 与 t=61 同姿态），光改 `time_ticks` 不会动。

**做法**：改走 `EmoteRuntime` 播时间线（PC 的 `StandbyTimeline`，名字 **待機ループ02**，body/head 两个包里都有）：

```rust
let mut rt = EmoteRuntime::from_path(psb, EmoteLoadOptions::default())?;
rt.play_timeline("待機ループ02", TimelinePlayMode::LOOP)?;
rt.progress_ticks(t)?;            // t = 帧序号 × 6.1
let scene = rt.scene().clone();   // 再交给光栅器
```

JNI 的 `renderCharacter` 加了 `ticks` 与 `timeline` 两个参数；Kotlin 侧一次预渲染 **10 帧**（每帧 ~166 ms，合计 **1659 ms**），按 **120 ms/帧** 轮播。

**还必须自驱重绘**：skinship 打开后渲染模式常被切回 `WHEN_DIRTY`，画面会冻住（两张截图 diff = 0）。加了 90 ms 的 `requestRender` 循环（`skinTick`），退出时停。

**验证**：相隔 350 ms 两张截图 diff bbox `(339,231)-(870,1167)`、变化像素 **3886** ⇒ 角色确实在动。证据：`docs/img/skinship/skinship_anim_a.png` / `_b.png`。

## 六、触摸反应（2026-10-30 第三轮）

PC 的 `touchList`（`hit_arm_l` / `hit_arm_r` …）+ 好感度是一整套系统；这里先做**最小可感知的一步**：

| 项 | 实现 |
|---|---|
| 命中 | `skinshipCharacterHit(stageX, stageY)`：按角色在舞台上的矩形（含 10%/90% 收敛，避免点到长发边缘） |
| 反应 | 点中 → `playSkinshipReaction()` → 播 **8 帧**反应帧（身体 `びっくり（小）`、头 `表情_びっくり`），960 ms 后自动回待机 |
| 数据 | 反应帧与待机帧**分开两套**，各自记画布原点/尺寸（反应画布 494×848、待机 681×839，混用会错位） |
| 音效 | 触摸时播 `skinship touch` 的 cursor SE |

验证（平板）：`logcat` 有 `react play: idle=10 react=8 meta=[idle, react]` → `skinship: touch character → react`；
抽 `react_0` / `react_4` 两帧对比可见**头发与头部姿态变化**（`docs/img/skinship/skinship_react.png`）。

> 注意：反应幅度本身很小（`びっくり（小）`），截图对比时差异只有几千像素，不是没生效。

## 七、好感度分档姿势（2026-10-30 第四轮）

PC 的 `skinship_param.psb` 里写着 `StandbyTimeline`：

```text
bad    : [好感度C待機ポーズ00..04, 待機ループ02]
normal : [好感度B待機ポーズ00..04, 待機ループ02]
good   : [好感度A待機ポーズ00..04, 待機ループ02]
```

这些姿势**不在** body/head 包里（那两个包只有 `待機ループ00/01/02`），而在**主时间线包**：

| 包 | 大小 | 时间线数 | 含 `好感度X待機ポーズ` |
|---|---|---|---|
| `pm_emt_isl_aa_タイムラインのみ` | 376 KB | 187 | ❌ |
| **`pm_emt_isl_timeline_タイムラインのみ`** | **468 KB** | **239** | ✅ A/B/C 各 00..04 |

**做法**：把它当**驱动包**（`driver.psb`，随 APK 走）：

```rust
let mut rt = EmoteRuntime::from_path(driver)?;
rt.play_timeline("好感度B待機ポーズ00", LOOP)?;
rt.progress_ticks(t)?;
let vars = rt.variable_names().map(|n| (n, rt.variable_value(n)));  // 60 个
// 再把 vars 灌给 body/head 的 schema 建场景
```

**实测**：`driver vars=60 (timeline=好感度B待機ポーズ00)`；sprites 从 `29/45` 变成 **`27/42`**（姿势切换会隐藏/显示部件）⇒ 姿势真的换了。
证据：`docs/img/skinship/skinship_poseB.png`。

> 注意：PC 是「先播姿势、再叠 `待機ループ02` 循环」，我们目前只播姿势本身（LOOP），**没有叠循环层**。

## 八、按部位反应 + 命中区调研（2026-10-30 第五轮）

**先说没走通的一条**：PC 用 `emt.contains("hit_head", x, y)` 判定（`override.nut:12285`），
模型里确实有这些隐藏层 —— body：`hit_body` / `hit_arm_la/lb` / `hit_arm_ra/rb` / `hit_legs_l/r`，head：`hit_head`。
但用 eluna 建场景后，**这些层不会作为 sprite 输出**（`hit_zones <psb>` 返回 `NONE`），拿不到它们的几何。
⇒ 这条路暂搁置（要拿几何得改 eluna 的 schema 层，代价大）。

**改用的近似**：按角色在舞台上的矩形分三段（`skinshipCharacterZone`）：

| 相对 Y | 区域 | 反应（预渲染两套之外再加一套） |
|---|---|---|
| < 0.26 | `head` | body `はじらい` + head `表情_照れ` |
| 0.26–0.55 | `arm` | body `びっくり（小）` + head `表情_びっくり` |
| ≥ 0.55 | `body` | 同上（身体那套） |

**实测**（平板 logcat）：

```text
react play: zone=arm  set=8 (idle=10 body=8 head=8)
skinship: touch character → arm
react play: zone=body set=8 (idle=10 body=8 head=8)
react play: zone=head set=8 (idle=10 body=8 head=8)
```

预渲染成本涨到 **26 帧 ≈ 5.9 s**（idle 10 + body 8 + head 8，进页面一次性）。
证据：`docs/img/skinship/skinship_touch_head.png`。

## 九、端到端验收（2026-10-30 第六轮）

平板 `BAH3-W59` 上从冷启动走完整条链，logcat 逐条核对：

| 步骤 | 操作 | 结果 |
|---|---|---|
| 1 | 启动 → 点 START → 点「アイラの部屋」徽章 | 进 skinship；`idle: driver vars=60 (timeline=好感度B待機ポーズ00)`；26 帧预渲染 **5880 ms** |
| 2 | 点角色头部 (735,300) | `skinship: touch character → head` |
| 3 | 点手臂 (735,560) | `→ arm` |
| 4 | 点身体 (735,800) | `→ body` |
| 5 | 点 R | `skinship tap 772,320 → costume` + `se: ok @skinship costume` |
| 6 | 点左侧 L | `skinship tap 43,320 → skinship` |
| 7 | 系统返回键 | `skinship: back → title menu`，回到标题菜单（BGM 恢复） |

截图：`e2e_1_room.png`（房间+角色）、`e2e_2_costume.png`（15 格 COSTUME）、`e2e_3_back_to_title.png`（回到标题）。

### 与 PC 的差异（诚实清单）

| 项 | PC | 本移植 |
|---|---|---|
| 角色渲染 | E-mote 引擎实时 | eluna CPU 光栅**预渲染 26 帧**后轮播（进页面 ~5.9 s） |
| 待机动作 | 姿势 + `待機ループ02` 叠加循环 | 只播姿势（LOOP），**没叠循环层** |
| 触摸命中 | `emt.contains("hit_*")` 精确到部件 | 按角色矩形**分三段**近似 |
| 换装 | 15 套各自独立 PSB（`aa..ao`），选中即换 | 面板可开可关，**选中不换衣**（缺各套 PSB，15×25 MB） |
| 角色尺寸/站位 | `ZoomDef 0.70` × 投影 `544/1280` | 同公式 **+ 经验校准 `charScale 1.10`、`cy-160`**（无 PC 真值可对） |
| 好感度 | 影响姿势档位与台词 | 固定 B 档 |

## 十、还没做（下一步）

1. **好感度分档的待机姿势**：PC 按好感度选 `好感度A/B/C待機ポーズ00..04` 再叠 `待機ループ02`；我们只播了后者（基础待机）。
2. **触摸交互**：PC 的 `touchList`（`hit_arm_l` / `hit_arm_r` 等）+ 好感度。目前只有 R 换装、L 返回、关闭。
3. **PC 逐像素对照**：`charScale`/`-160` 需要真值校准（ExaGear 或 PC 版）。
4. 换装选中后**换衣服**：现在点 15 格只播 SE + 日志，角色不变（PC 是 `costume` 变量驱动模型）。


## 来源：历史/E-mote路线定案与E0.md

> 状态：**路线已定；运行时实现 = 唯一主线**。**E0 已于 2026-10-29 通过**（数据侧 84/84 + 运行时侧逐项对账一致，需 1 个 eluna 补丁 + 64 MB 栈）⇒ 下一步 **E1（cargo-ndk / arm64）**。全部数字与补丁见 [E0_基线.md](E体系与早期方案.md)。  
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
4. 工作区的 `transplant/Android/FreeMote-SDK-3.8-beta.1` 实际是 **Windows-DX9** 示例（`iemote.h` / `main.cpp`），不是 Android 库。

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
transplant/Android/assets/webp/motion/pm_emt_isl_*   44 个目录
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

两个必须先知道的代价：① eluna 原版**解析不了**本作 PSB（`InvalidArrayType(12)`，缺「0 字节数组」编码），要打 `transplant/Android/patches/eluna-psb-size0-array.patch`；② 深度 29 的递归在默认 1 MB 栈会溢出，需 **64 MB 栈**（Android 上 JNI 线程默认更小，E1 必踩）。细节见 [E0_基线.md](E体系与早期方案.md) §六。

## 五、当前阻塞

```text
rustc/cargo/cargo-ndk : 未安装
eluna                 : 未克隆
```

需要先装 Rust + cargo-ndk，再拉 eluna。**环境实测与逐步开工顺序见 §七**。

**2026-10-29 实测补正**：「FreeMote 工具已在本机」成立，但**位置不是** `transplant/Android/FreeMote-SDK-3.8-beta.1`（那里面只有 Windows-DX9 示例，**没有** exe）。真正的 CLI 在 **`test\FreeMote\`**：

```text
test\FreeMote\PsbDecompile.exe   ← psb.m → json（解包/校验）
test\FreeMote\EmtConvert.exe     ← E-mote 模型转换
test\FreeMote\PsBuild.exe        ← json → psb
test\FreeMote\lib\FreeMote*.dll  ← 库本体
```

⇒ **E0 的「解出模型 / 转 pure PSB / 读层数」这一段，工具链已经齐了；唯一缺的是 Rust（`rustc`/`cargo`/`cargo-ndk`）。**

## 六、相关文档

- [E-mote原生层施工方案.md](E体系与早期方案.md)：eluna 架构、11 接口、E0–E7 工期
- [E-mote与授权分析.md](E体系与早期方案.md)：skinship 23 场景、3.x 控制器、四条路径
- [Android交接.md](../参考/14-工具与旧现状.md)：`motion_body.bin` 24 MB、服装在 E-mote 里
- [Android资产清单.md](../参考/14-工具与旧现状.md)：motion 294 文件 / 168 json / 126 png
- [eluna审计报告.md](审计与巡检.md)：网格变形风险、许可证缺口

---

## 七、当前主线：运行时实现（2026-10-29 起）

> 2026-10-29 定：**EXTRA 右侧滚动条不做**（[进度总览.md](进度总览.md) §二 第 14 行），主线程转到 **E-mote 运行时实现**。
> 本节只写「先做什么、拿什么判通过」；架构、11 个接口、E0–E7 工期仍看 [E-mote原生层施工方案.md](E体系与早期方案.md)。

### 7.1 环境实测（2026-10-29，本机）

| 项 | 实测 | 影响 |
|---|---|---|
| `rustc` / `cargo` | **已装**：1.99.1，`D:\rust\{rustup,cargo}`（用户要求装 D 盘）；源用 **USTC 镜像**（官方站 45 KB/s，清华 GET 403） | E0 用上了；E1 直接复用 |
| `cargo-ndk` | **已装 4.1.2**（`cargo ndk --version` 可用；注意它只能经 `cargo ndk` 调用，直接跑 exe 会提示） | E1 可直接开跑 |
| Android NDK | `<用户目录>\AppData\Local\transplant\Android\Sdk\ndk\30.0.16248370` | **已就绪**，不用另装 |
| `git` | `D:\Git\cmd\git.exe` | 可 clone |
| eluna 源码 | `D:\dev\eluna`（`main` tarball 解出，**无 .git**）；包名 `eluna_rs`、lib `eluna`、**MPL-2.0**；需打 `transplant/Android/patches/eluna-psb-size0-array.patch` | E0 已用它跑通 |
| GitHub 直连 | **不通**（`Connection was reset`）；走 `gh-proxy.com` 的 tarball 拿到源码 | 后续更新 eluna 也得走代理 |
| `cmake` | 不在 PATH | 只影响既有 ATRAC9 原生库：Gradle 自 EX53 起**跳过 CMake 任务、复用现成 `.so`**，不是新故障 |
| FreeMote CLI | **在位**：`test\FreeMote\PsbDecompile.exe` / `EmtConvert.exe` / `PsBuild.exe` | E0 的「解 PSB / 校验」不用另装工具 |
| 模型数据 | `GUI\资源\motion` 共 166 条：**44 个 `.psb.m` + 61 个 `.psb.m.json` + 61 个 `.resx.json`**；`pm_emt_isl_aa_体のみ.psb.m.json` **存在**（可作 E0 的比对基准） | §四 的对比对象成立，无需先跑解包 |

### 7.2 开工顺序（E0 ✅ → **E1 下一站**）

> 1–6 是 E0 的步骤，**已在 2026-10-29 全部完成并通过**（结果见 §四 表格与 [E0_基线.md](E体系与早期方案.md) §六）；以下是留档 + E1 起点。

1. **装工具链**：rustup → `rustup target add aarch64-linux-android` → `cargo install cargo-ndk`；`ANDROID_NDK_HOME` 指向上表那个 NDK。
2. **取代码**：`git clone` `xmoezzz/eluna`（来源见 [eluna审计报告.md](审计与巡检.md) §一；作者未补 LICENSE —— 记为风险，不阻塞 E0）。
2b. **FreeMote 已齐**，不用装：直接用 `test\FreeMote\PsbDecompile.exe` 把 `pm_emt_isl_aa_体のみ.psb.m` 解成 json 做比对，或 `EmtConvert.exe` 转 pure PSB。
3. **E0 数据闸门**（即 §四 那张表）：`motion_body.bin` → 解出 1 个 `pm_emt_isl_aa_体のみ` → pure PSB → eluna `psb::parse` → `emote_runtime_parity_report`。
   **实测补充**：本作 PSB 必须先打 `transplant/Android/patches/eluna-psb-size0-array.patch`（原版对全部 5 个 PSB 报 `InvalidArrayType(12)`）；且 `EmoteRuntime` 加载要 **64 MB 栈**（深度 29 的递归在 1 MB 栈溢出）。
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


## 来源：历史/E-mote原生层施工方案.md

> 2026-10-16。前置结论见 `docs/eluna审计报告.md`、`docs/E-mote与授权分析.md`。
> 本方案替代原 `Android移植计划.md` 中的 M6/M7 两节。

> **2026-10-29 定案**：运行期 eluna，FreeMote 只做离线解包/PSB 校验。  
> 真实资产已确认：`motion_body.bin` 24,674,645 B；`GUI/资源/motion/pm_emt_isl_*` 166 条 / 122 JSON / 15 变体；Android 侧只有 44 个 `tex-texture.webp`。  
> 当前未装 Rust/cargo-ndk，eluna 未克隆；先做 E0，不要先写 JNI。  
> 现行状态与验收见 **[E-mote路线定案与E0.md](E体系与早期方案.md)**。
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


## 来源：历史/E-mote多部件组装与原生参照.md

> 状态：**调查完成，结论明确**（本轮无代码提交；所有结论均来自实测日志/脚本行号/文件）。
> 一句话：房间里的角色是 **4 个 PSB 一起加载**（时间线根 + 身体 + 头 + 头部差分），
> 游戏在脚本里拼名字后一次性交给引擎；我们之前只加载 3 件，**缺"时间线根"**，这就是原包三件渲染空白的根因。

> **2026-11-04 更正（重要）**：上面这句「我们之前只加载 3 件，缺时间线根」**只适用于原生 SDK 的三件对照**。
> 实际合并包 `merge_full` 以 `driver.json` 为基底，而 `driver.json` 与根包 JSON **逐字节相同**
> （SHA256 `E2EA…DC94`，2,276,421 B）⇒ **合并包已经含时间线根**，不要再按「补根 / 重新合并 4 件」排期。
> 详见 [下一阶段施工计划.md](施工计划合集.md) §一。

---

## 1. 组装层：游戏代码里写得明明白白

| 证据 | 位置 |
|---|---|
| 角色由哪几件组成 | `override.nut:10515` `cosPsbPartList = ["体のみ", "頭のみ", "頭部差分aのみ"]` |
| 拼名字 + 一次性加载 | `override.nut:12304` `createEmtObj()`：`_name = "pm_emt_isl_timeline_タイムラインのみ.psb"`，再 `+= ":" + format("pm_emt_isl_%s_%s.psb", cosSuf, part)` |
| 加载即摆姿势 | `override.nut:12319` `loadImage({ storage = _name, options = { timeline = _tlTbl[0] } })` |
| 引擎侧的"数组"入口 | `basicpicture.nut:1578-1582` `::Emote(owner, this._motion.data.data)`（单个/数组两个重载） |
| 服装 15 套 | `cosSufList = ["aa".."an"]`，每套都是这 4 件 |

**拼接顺序（游戏实际顺序）**：

```
pm_emt_isl_timeline_タイムラインのみ.psb      ← 时间线根（我们以前没有！）
pm_emt_isl_aa_体のみ.psb                      ← 身体
pm_emt_isl_aa_頭のみ.psb                      ← 头
pm_emt_isl_aa_頭部差分aのみ.psb                ← 头部差分（表情/眼）
```

## 2. 原始文件在哪

| 文件 | 路径 | 大小 |
|---|---|---|
| 时间线根 | `work\_e0\info\motion\pm_emt_isl_timeline_タイムラインのみ.psb.m` | 468,176 |
| 身体 aa | `work\_e0\info\motion\pm_emt_isl_aa_体のみ.psb.m` | 9,015,376 |
| 头 aa | `work\_e0\info\motion\pm_emt_isl_aa_頭のみ.psb.m` | 17,503,344 |
| 头部差分 a | `work\_e0\info\motion\pm_emt_isl_aa_頭部差分aのみ.psb.m` | 1,479,088 |

后三件与 `work/rt1/data/{body,head,diff}.psb` 尺寸完全一致（我们早已有），**只缺第一件**。

## 3. 时间线事实（推翻了两个旧假设）

- 原版 4 件合并后：**main 115 条**（`表情_*` 全系列 + `motion_00..05` + `sample_*`）+ **diff 72 条**（含 `待機ループ00/01/02`、`歩行ループ`、`走行ループ`）。
- **2026-11-04 更正**（原写："根包里没有 `好感度X待機ポーズNN`；我们合并包里的 19 条是自造的，
  把 `face_eye_open` 推到 4.5，是眼睛消失/脸拉长的来源"）：根包 JSON 里**就有** 19 条
  （A/B/C × 00..04；`timelineControl` 共 **239 条**），`driver.json` 与根包 JSON 逐字节相同
  （SHA256 `E2EA…DC94`）⇒ 这 19 条是**原数据，不是自造**；A00/B00/C00 的 `face_eye_open`=4.5/2/0 也是原值。
  "眼睛消失/脸拉长"要按 §6.1 的眼部状态与渲染路径查，不能归因于"自造姿势"。
- **权威参数**（`GUI/资源/config/skinship_param.psb.m.json`）：

```json
"StandbyTimeline": { "good": [["好感度A待機ポーズ00","待機ループ02"], ...], ... },
"StandbyWait": [300, 420, 540],
"ZoomDef": [0.70, 1.00], "ZoomMin": [0.505,0.955], "ZoomMax": [1.0,1.07],
"StartOffsetX": [-130.0,-52.0], "StartOffsetY": [224.0,79.08],
"MeshDivRatio": 0.5
```

- 模型的 `screenSize` 是 **800×1080**，所以 `ZoomDef 0.70` 的实际观感是"头到腰出画"的半身。

## 4. 三条渲染路线（实测结论）

### 4.1 原生 SDK 3.9.7p3（PC）— ✅ 完全可用
- 驱动：`FreeMote.NET`（托管封装）+ 自建 D3D9 窗口；`EmoteCreate` → `CreatePlayer(4 files)` → `Update/Draw`。
- **D3D9 虚表索引（实测）**：`Present=17`、`GetBackBuffer=18`、`StretchRect=34`、`SetRenderTarget=37`、`GetRenderTarget=38`、`Clear=43`。
- **交换链固定 640×480**：窗口比它大就会被拉伸/裁切 —— 之前"脸拉长、眼睛消失"就是 900×800 窗口放大了 640×480 画面。
- **颜色**：PSB 的平台标记决定纹理字节序（`ems` vs `win`）。给原生喂 `ems` 包会 R/B 互换；用 `PsBuild -p win` 重打包即正确。
- 结果：4 件原版数据 → 完整、睁眼、可动画（`motion_00..05` + `待機ループ00/01/02`，逐帧差 2–5%）。

### 4.2 eluna（平板）— ⚠️ 能解析、能渲染单件，缺 graft
- `e0probe` 解析原版：**239 时间线 / 60 变量 / controls 里 physics=8 / RUNTIME_LOAD=OK**。
- 单件渲染正确（body 244×688、head 494×424）。
- **多件合成缺 graft 变换**：头部需要整体上移约 **200–260 模型单位**；而`頭部同期UD/SL/LR`、`全身変形基礎` 等锚点在静止姿态下的世界坐标**全是 (-5,29)**，数据里取不到这个位移——它是引擎"合并对象树"时生成的。

### 4.3 WebView（wasm 3.9）— ✅ 2026-11-04 已跑通（原 `❌` 结论作废）
- ~~4 件用 `PsBuild port -p ems` 与 `PsbDecompile -raw + PsBuild -p ems` 两条路都转过；仍 abort `template ... [win]`。~~
  **2026-11-04 更正**：不是"吃不了"——4 件各自 `PsbDecompile -t Motion` + `PsBuild -p ems` 后可以加载；
  之前 abort 是喂了未转 spec 的原件。多文件玩家默认只注册 115+72，把根的 **239 条 `timelineControl`**
  按 label **并集**补进 body/head/diff 后注册 **150+89**；引擎自己装配、脸随头俯仰。见 [skinship-官方引擎集成.md](skinship.md) §11。

## 5. 待办（按优先级）

1. **量出 graft**：用原生 SDK 渲染"4 件合并"与"单件"同 scale 两帧，测差值 → 得到引擎真实的每部件挂载变换（测出来的数，不是估的）；
2. 把 graft 写进 eluna（或在 eluna 里实现对象树合并），交叉编译 aarch64 验证**零偏移**；
3. ~~若 Android 端要改用原版数据：先解决 wasm 的 `template` spec，或直接走 eluna 路径。~~
   **2026-11-04：wasm 已直载原版 4 件跑通，不需要 eluna。**

> **2026-11-04 口径**：以上三条**只在切回原版 4 件、或做「真实换装按套加载 4 件」时才需要**；
> **当前 Android 已走原版 4 件**（见 integration §11），graft 只对 eluna 单文件渲染有意义。
>
> **2026-11-04 结论（wasm 已跑通，graft 不需要量）**：wasm 引擎在
> `promiseLoadDataFromURL([driver, body, head, diff])` 时会**自己装配**；4 件各自 `PsBuild -p ems` 后即可加载。
> 之前 abort 是 spec=win；之后只注册 187 条是**多文件取交集** —— 把根的 239 条 `timelineControl` 补到
> body/head/diff 后注册 **150+89=239**，脸/眼/嘴随头俯仰、`フリック`/待机姿势全可用。
> 所以「量 graft / 写进 eluna」只对 **eluna 单文件渲染**有意义，Android 的 wasm 路线不需要。
> 细节见 [skinship-官方引擎集成.md](skinship.md) §11。

## 6. 环境与备份

- Rust **1.99.1** + `aarch64-linux-android` target 已装；`cargo` 在 `<用户目录>\.cargo\bin`。
- 合并包相关产物备份：`E:\emotework\backup_20261103_2300\`（merge_full.json / resx / merge_full.psb / merge_win.psb / build_merge.py）。
- 平板（设备A）：测试结束已 `force-stop com.plamemo.player` 并熄屏（`mWakefulness=Asleep`）。


## 来源：历史/E-mote驱动脱壳方案.md

> 起因：需要确定 `IEmotePlayer::SetCoord(x, y)` 的锚点语义（图片左上 / 中心），
> 才能把 アイラの部屋 的角色取景从实测值换成代码推导。本文记录查到哪一步、以及三条可行路线。

## 一、已经查清的事实

| 事实 | 证据 |
|---|---|
| 脚本 `setCoord` 只是转发 | exe `0x40DC00`：`if (this+0x54) return; ecx=this+0x70; call *0x1c(vtable)`，arg 原样传，无轴翻转 |
| `setLeft/setTop` 是读-改-写 | exe `0x40DC40` / `0x40DC80`：vtable`+0x20` 读回当前 coord 再加 |
| 绑定表 | exe `.rdata` 里 `0x69AB50`→`0x40DC00`、`0x69AB5C`→`0x40DC40`、`0x69AB6C`→`0x40DC80` |
| 导出符号 | `emotedriver.dll`：`EmoteCreate`、`??_7IEmotePlayer@@6B@`(RVA 0x7c8a8)、`??_7IEmoteDevice@@6B@` |
| `emotedriver_v.dll` 的代码段叫 `.textbss`（文件里 rawsize=0） | **这不是壳**：`/INCREMENTAL` 增量链接产物，真正的代码在 `.text`（VA 0x1019b000 起），每个函数是 5 字节 `jmp` 跳板（ILT） |
| `IEmotePlayer` 虚表槽**全部指向同一个转发器** | `emotedriver_v.dll` 0x10503534 起 20 个槽 = `0x101a6c2a` → `jmp 0x1043c3b0`；`emotedriver.dll` 0x1007c8a8 同理 → `0x1005c6c3` |

结论：**文件里没有加密的代码**，所以「静态脱壳」拿不到新东西；卡点是 `IEmotePlayer` 只是个转发层
（虚表所有方法都进同一个 dispatcher，由它再去取真正的实现），要拿语义只能**运行时**看。

## 二、三条路线

### 路线 A：运行时内存 dump（传统脱壳）

1. 起游戏（或写个只 `LoadLibrary("emotedriver.dll")` + `EmoteCreate` 的最小 loader）；
2. 等模块初始化完（转发器把实现对象建好）；
3. `VirtualQuery` 遍历模块地址范围 → `ReadProcessMemory` 整块 dump → 按节表重建 PE（`SizeOfImage`、节 RVA 对齐）；
4. 用 Scylla/PEBear 修 IAT（dump 时的导入表通常被改写过）。

**对本例收益低**：dump 出来的代码和文件里一致（没有解压/解密），仍然是转发器；只有「实现对象」在堆里，
而它没有符号，只能靠特征找。

### 路线 B：运行时 hook（推荐）

1. 进程内把 `IEmotePlayer` 虚表的 `+0x1c` 槽换成自己的记录函数（MinHook/Detours，或直接改内存页属性写指针）；
2. 记录 `(this, x, y)`，同时记录 `this+0x??` 里那些「是不是中心」的关键常量；
3. 更直接：**试探法**——把同一姿势用 `(x, y)` 和 `(x − 半宽·zoom, y − 半高·zoom)` 两组值各画一次，
   看哪一组与预期位置吻合 ⇒ 一次实验就能判定锚点；
4. 同理可确认 `SetScale` 是否乘了内部基准缩放（我们实测 0.659 vs 代码 0.70，差 6%）。

成本：写一个 20~40 行的注入 DLL + 一次游戏运行。

### 路线 C：改 config 做行为对照（不需要注入）

`config/skinship_param.psb` 里的 `StartOffsetY`、`ZoomDef` 是明文可改的（FreeMote 能重新打包）：
把 `StartOffsetY` 改成一个极端值（例如 0 和 720），在 PC 上截两张图，比较角色位移是否等于 `Δy×zoom`、
以及位移方向是否与「中心」假设一致。缺点：要能重打包 PSB，且只对 y 一个维度给结论。

## 三、当前决定

- 取景仍用实测值 `zoom 0.494 / cy 299`（按中心假设算出的 0.525/310.1 会把发梢裁掉，平板截图 `_z1`）；
- 等有 PC 运行环境时走**路线 B**，一次实验即可定死锚点与内部基准缩放。


## 四、本机环境现状（2026-11-02 实测）

| 项 | 结果 |
|---|---|
| PC 版游戏 | ✅ 能跑（`game/Plastic Memories`，标题菜单出图） |
| 截图 | ✅ `CopyFromScreen` 全屏 1707×1067 可用；**`PrintWindow` 对 D3D9 只出黑图** |
| 存档 | ✅ 已从备份拷入 `save/0000`(system) + `save/0001`(slots 00/10-19)；`pcsave.js` 可解，槽位都是剧情场景，**没有一个在 アイラの部屋** |
| 备份里的 dinput8.dll | ❌ **不是 E-mote 钩子**：那是 DxWrapper 兼容层（d3d9/dsound/version/FAudio/XAudio2_7 + dxwrapper.dll/ini），dinput8 只是 5–10 KB 的转发桩 |
| C++ 编译器 | ❌ 没有：VS 18 Community 未装 VC 工具（无 `VC\Tools\MSVC`），也没 MinGW/LLVM/zig |

**结论**：路线 B 现在缺工具链（要装 VS C++ 或塞一个便携 MinGW）；路线 C 不依赖编译器，但游戏数据是打包的
（`windata/config_body.bin` + `config_info.psb.m`），要做「就地改 double」得先在里面定位 `skinship_param` 的 PSB。

两条路都还卡在同一件事上：**怎么在 PC 上进 アイラの部屋**（现有存档都不在里面，标题菜单被截断）。


## 来源：历史/E-mote与授权分析.md

> 2026-10-16。用于回答「不裁剪功能」前提下 E-mote 怎么办。
> 官方站点 emote.mtwo.co.jp 在本环境不可直接访问，以下结论来自 CGWORLD / gamebiz / 窓の杜 / Vector 的公开报道与商品页，**签约前请以官方页面为准**。

---

## 一、这个游戏里 E-mote 用在哪

| 用途 | 规模 | 是否可省 |
|---|---|---|
| **情绪符号**（emotion.mtn → PM_EM00x） | 被 **460 个剧本文件**引用 | 主线观感依赖，建议做 |
| **skinship（亲密接触）** | **23 个场景** | 不裁剪就必须做 |
| 主线立绘 | 剧本里 psb 引用 **0 处** | **不用 E-mote**，是静态差分图 |

模型资产：motion 包 24.7 MB、166 个条目，其中 `pm_emt_isl_*` 系列按「全身 / 头 / 体 / 头部差分 / 时间线」拆分。

---

## 二、技术问题分四层

| 层 | 要做什么 | 现成可借 |
|---|---|---|
| 1 数据层 | PSB 解析 + MDF/LZ4 归一化 + key 解密 | FreeMote（C#）、eluna（Rust，含 key 暴力破解）、钥匙已知 |
| 2 渲染层 | 顶点变形 / 三角带 / 蒙皮 / 混合 / 遮罩 | eluna 已有「D3D9 兼容的 Emote 顶点布局与三角带助手」 |
| 3 **控制器层** | 眼 / 口 / 眉 / 胸 / 摇摆 / 旋转 / 风 / 选择器 / 转场 / 循环 共 10 个 | 需自研或看 FreeMote-SDK 覆盖度 |
| 4 集成层 | 时间线与标签、与静态立绘混用、触摸交互 | 自研 |

**关键利好**：本作是 2016 年的 E-mote 3.x 数据，用的是**经典控制器**；
而 2019 TGS 展示、v4.0 引入的「ベルベット物理エンジン」（Position Based Dynamics）是**之后才有的**。
⇒ 我们**不需要实现新版物理**，难度降一档。

---

## 三、四条实现路径

| 路径 | 做法 | 成本 | 授权 | 风险 |
|---|---|---|---|---|
| **A 官方 SDK** | 用 M2 的 E-mote SDK（有 Android NDK / NativeActivity 版） | 集成中 | 见第四节 | 要先拿到授权；且只解决 E-mote，其余引擎仍自研 |
| **B FreeMote-SDK** | 开源，对应 E-mote 3.9，**有 WebGL 版**；源码 LGPLv3 / 二进制 CC BY-NC-SA 4.0 | 低–中（WebGL 接进 WebView） | **非商用** | Unity-Android 一栏未完成；经典控制器覆盖度需实测 |
| **C eluna（Rust）** | 二元兼容的独立运行时，控制器元数据最完整；播放器用 wgpu | 中（wgpu 可跑 transplant/Android/Vulkan） | **未见许可证文件**，需澄清 | 新项目、成熟度未知 |
| **D 自研** | 从零实现渲染 + 控制器 | 高 | 自有 | 最慢但最可控 |

推荐：**先 B（FreeMote-SDK WebGL）打通，C 作为备选**；只有当需要商业化时才考虑 A。

---

## 四、收费与授权（已查实）

| 事实 | 来源 |
|---|---|
| **E-mote 独立开发者计划（インディーズプラン）自 2018-11（3.9.5A）起免费**；此前为**每年 10 万日元（税別）** | gamebiz 2018.11.05 / CGWORLD 2018.11.06 |
| 免费对象：**年收 1000 万日元未满的小规模企业・个人** | 同上 |
| **支持平台：Windows、iOS、Android、浏览器（WebGL）** | 同上 |
| **v4.0（2022-09 发表）起料金プラン本身免费**；仅第 2 台以后的编辑器收费 | 窓の杜 2022.09.16 |
| **学术计划 5,093 日元（含税）**，面向学生・教职员，需身份证明 | Vector PC Shop 商品页 SR361240 |
| FreeMote（UlyssesWu） | **CC BY-NC-SA 4.0**（非商用） |
| FreeMote-SDK（Project AZUSA） | 源码 **LGPLv3** / 二进制 **CC BY-NC-SA 4.0**；平台表：Windows DX9 ✅、.NET ✅、WebGL ✅、**Unity Android 未完成** |

### 对项目的三点影响

1. **走官方运行时这条路，对「个人 / 小规模 + 非商业」是免费且合法的**（符合年收条件即可）。
2. **但免费的是「运行时与工具的使用许可」，不是素材。** 游戏里的 E-mote 模型版权属 MAGES./Project PM；
   即使 E-mote 免费，**APK 依然不能内置游戏资源**。
3. **一旦商业化 / 上架，免费资格失效**：官方 SDK 要按付费计划授权；
   FreeMote / FreeMote-SDK 的 **NC 条款禁止商用**；eluna 许可证不明。⇒ 存在「商业化时推倒重来」的风险。

---

## 五、联系方式（要申请时）

官方窗口在 emote.mtwo.co.jp（现不可达时可经 Vector PC Shop 商品页 / エムツー官网）。
申请インディーズプラン需说明：个人/小规模身份、年收状况、目标平台（要写 **Android**）、作品性质。


## 来源：历史/A方案-几何渲染与动感.md

> 面向维护者的设计说明：记录为什么这么做、踩过哪些坑、怎么验证，以及还差什么。
> 当前状态见 [skinship渲染现状.md](skinship.md)，历史排查见 [skinship迭代日志.md](skinship.md)。

## 一、整体链路

eluna（Rust，vendored）→ 解析 PSB（body 9 MB / head 17.5 MB / diff 1.5 MB）→ 建场 → 导出几何（EMG2）
→ JNI → Kotlin `EmoteGeometry` 解析 → `StageRenderer` VBO → GLES 逐三角形。

## 二、关键决策与理由

| 决策 | 理由 |
|---|---|
| 几何 + GLES，而不是抽帧 PNG | 分辨率无关；PNG 抽帧在 0.75 倍下仍糊，且每帧要 300+ ms 光栅 |
| 预乘 alpha 混合 | 图集是预乘的，普通 alpha 混合会把腮红/阴影压成灰褐色块（曾误判为遮罩问题） |
| 只同步导第 0 帧，其余后台 | 可交互从 9.4 s 降到 1.6 s |
| 变量扫相位替代时间线动画 | 模型自带待机时间线几乎不产生位移（三条采样路径实测都 ≈0） |
| 常驻 4 线程大栈池 | 每次 spawn 新线程会让 PSS 每次进房 +139 MB（thread_local 缓存 + malloc arena 不归还） |

## 三、踩过的坑（按代价排序）

1. glVertexAttribPointer 只吃 native-order direct buffer —— heap FloatBuffer.wrap 直接抛 IllegalArgumentException。
2. FBO 没切 viewport —— 绑了 960x544 的 FBO 但 viewport 还是屏幕尺寸，遮罩覆盖率永远是空的。
3. E0_VARS 只对 render_parts 生效 —— 用它测 export_geometry 的变量会得出「变量无效」的错误结论。
4. PNG 下线带出的回归 —— skinshipCharRect() 以 skinIdle.isEmpty() 提前返回、playSkinshipReaction() 的状态设置在 if (set.isNotEmpty()) 里，两个都让触摸失灵。
5. on_big_stack 每次 spawn 线程 —— 内存泄漏，反复进出房间能把 PSS 翻倍。

## 四、验证方法（可复用）

- 帧间位移：把两帧 EMG2 拉回桌面逐顶点算 maxDelta（>0.5 px 记一次）。比看截图可靠（截图会受菜单背景动画干扰）。
- CPU 参考图：e0probe parts 渲同姿势 PNG，作为颜色/遮罩是否正确 的基准。
- 覆盖率 dump：glReadPixels 把遮罩 FBO 读回 PNG（mask_dump_0.png）。
- 内存：dumpsys meminfo <pid>，进出房间多次看 TOTAL 是否稳定。
- 调试命令：e0probe vars / geomseq / geom / parts。

## 五、已知限制（都卡在 eluna 层）

| 限制 | 证据 | 下一步 |
|---|---|---|
| 自动眨眼不触发 | 60 帧 x 10 tick 序列里 UV 变化 = 0；blink_enabled 默认 1、逻辑存在 | 给 evaluate_eye_control 打点，看 blink_timer 是否真的在减 |
| runtime 步进在 Android 上不推动场景 | 桌面 60 帧 11.21 px / 设备 40 帧 0.04 px；reuse=22 fresh=2 证明复用成立 | 对比两个 target 的 eluna 编译特性，或在 progress_ticks 内部打点 |
| 待机时间线本身位移极小 | 三条采样路径（序列/逐帧 timeline/schema+ticks）设备端都 ≈0 | 同上；当前用变量驱动绕开 |

## 六、当前参数（可直接调）

待机 16 帧，一个正弦周期：
head_UD = 8.0*sin(ph), head_LR = 3.5*sin(2ph), body_UD = 7.5 + 2.0*sin(ph+0.6)
hair_LR = 6.0*sin(ph-0.9), hair_UD = 3.0*sin(ph-1.2)   （相位滞后 = 惯性）

反应 6 帧（k: 1→0 衰减）：被吓到 head_UD = -13k / hair_LR = 9k；害羞 head_UD = 6k / head_LR = -7k。

合成层（舞台像素）：body dy=0.30*bob，head dy=0.60*bob，head dx=0.40*sway，倾角=0.004*sway。


## 来源：历史/Android移植计划.md

> 2026-10-16 制定。目标：**不依赖 ExaGear / Winlator，产出可独立安装的 Android 应用**。
> 路线：**C1（WebView + 编辑器 JS 内核 + 原生热点）**，M3 结束设决策点，必要时转 C2 / Godot。
>
> **2026-10-16 修订**：E-mote 运行时定为 **eluna（Rust / MPL-2.0 / 逆向实现）**，不再用 FreeMote-SDK（它再分发 M2 的专有二进制）。
> M6/M7 已被 `E-mote原生层施工方案.md` 取代；三份施工图见 `Android宿主接口清单.md`、`Android资产清单.md`、`Android流程清单.md`；
> 选型依据见 `eluna审计报告.md`、`E-mote与授权分析.md`。
>
> **2026-10-18 架构定案（用户决定）**：走「**方案 2 · JS 逻辑 + 原生 GLES 渲染**」，失败则退「**方案 3 · 纯原生 Kotlin**」。
> 两条方案的**渲染层完全共用**，差别只在「逻辑层用 JS 还是 Kotlin」⇒ 先建原生渲染器，逻辑层可后换，Plan B 成本低。
> ⚠ 连带影响：**FreeMote-SDK 的 WebGL 版在方案 2/3 下用不上**（渲染在原生），E-mote 改回 eluna 原生层或自研。`E-mote原生层施工方案.md` 重新生效。
> 参考实现：用户手机上已用 **ExaGear** 跑通（作为逐帧对照基线）。
> 本计划的所有「难点」都有实测依据，见 docs/引擎原生层反汇编笔记.md、work/native_api.tsv、docs/现状总览.md。

---

## 0. 交付分层

| 层 | 内容 | 里程碑 |
|---|---|---|
| **D1 能玩** | 能从标题开始，把主线从头读到尾（含选项、路线分支、语音、口型、转场、存档） | M0–M3 |
| **D2 完整** | 加标题/设置/读档界面、图鉴/日记/勋章、影片、回想、快进已读 | M4–M5 |
| **D3 全功能** | E-mote 情绪符号、换装、日程、skinship | M6–M7 |

> **法律前提**：APK 不含游戏资源。资源由用户自备并导入（或走小体积补丁包，见 工作记录.md 变更 46）。

---

## 1. 已确认的事实（不再需要验证）

| 事实 | 证据 |
|---|---|
| 主线立绘是**静态差分图**，不是 E-mote 网格 | 剧本里 psb 引用 **0 处**；编辑器差分合成已逐像素对齐 |
| 影片全部是 **H.264 + AAC 的 MP4** | 读 MP4 box：avc1 + mp4a，Android 原生可播 |
| 流程层极小：**7 种语句形状 + 6 条条件表达式** | 716 场景 / 215 条 evals 全量统计 |
| 选项是数据驱动的 | 163 个场景有 selects，且**文本已是中文** |
| 引擎指令**只有 8 种** | envupdate 12026 / delayrun 876 / msgoff 649 / wait 235 / meswinload 179 / stopaction 54 / sysmovie 25 / l 1 |
| 属性分发只有**两行** | action.nut:1-19，美元符前缀走 setVariable，其余是成员赋值 |
| 屏幕适配有官方答案 | init.nut：scale = min(w/960, h/544)；spec_win.nut：baseScreen.setZoom(scale) |
| 宿主接口只有 **249 个**被测脚本调用 | work/native_api.tsv 中 780 个标识符 API × 33 个 .nut 交叉 |
| 6 个「反编译失败」的脚本**本来就是空函数** | startup / title / include = function main(...) {} |
| 输入接口与 Android 天然对应 | getTouching / getTouched / getReleased / getAnalogStickX / rumble —— 原版是 Vita 触摸移植 |
| E-mote 接口面只有 11 个 | setMotion / getLayerMotion / playTimeline / setBustScale / setHairScale / startWind |

---

## 2. 架构（C1）

     ┌─ Android 外壳（Kotlin）────────────────────────────┐
     │  MainActivity · AssetImporter(SAF) · GameView(WebView) │
     │  ── JSBridge ──▶ 原生热点：大图解码/音频/影片/存档/振动 │
     └──────────────────────────────┬──────────────────────┘
                                    │
     ┌─ JS 运行时（复用 GUI/剧本编辑器.html 内核）────────────┐
     │  Resource  资产索引 + 按需加载（分章预载 + LRU）        │
     │  Scenario  lines 四形态 / 节点 / 快照 / envupdate       │
     │  Stage     buildStage + renderStage（图层顺序已定案）   │
     │  Text      位图字库排版（width 字距/行高36/底板9档）    │
     │  Flow      迷你求值器 + nexts / selects / evals         │
     │  Audio / Video / Save / Menu                            │
     └─────────────────────────────────────────────────────────┘

**设计原则**

1. 编辑器的解析与渲染代码**原样复用**，只加「时间轴 + 流程」两件事。
2. 属性系统**不写原生函数** —— 按 action.nut 的两行规则，翻译脚本类即可。
3. 热点（解码/音频/影片/存档）下沉原生，JS 只管逻辑与合成。

---

## 3. 分阶段计划

### M0 · 准备与基线（3–5 人日）

| 项 | 内容 |
|---|---|
| 交付 | 可编译的空 APK；ExaGear 基线素材库；三份施工图 |
| 内容 | ① 确认机型能力（AArch32 / Vulkan / 内存）② 用 ExaGear 录屏+截图，逐功能记录「正确表现」作验收基准 ③ 装 Android SDK/NDK/Gradle/JDK17 ④ 产出 docs/Android宿主接口清单.md（249 API × 模块/次数/impl VA/MVP 标记）、资产清单、流程清单 |
| 验收 | APK 能在真机启动并显示一张测试图 |
| 依赖 | — |

### M1 · 资产管线（5–8 人日）

| 项 | 内容 |
|---|---|
| 交付 | Android 可直读的 assets/ + 索引 + 体积报告 |
| 内容 | ① 8 个包解密解包（密钥已知）② image 470 MB → PNG/WebP（**预计降到 120–180 MB**）+ 差分/锚点索引 ③ font → 位图字库索引 ④ **sound+voice 420 MB xWMA → Opus/OGG（预计 80–120 MB）** ⑤ scenario/config/script/motion → JSON 或纯 PSB ⑥ movie 原样 |
| 验收 | 随机抽 20 个条目，与编辑器/原版逐项比对一致 |
| 依赖 | M0 |

### M2 · 引擎核心：场景解释 + 舞台渲染（10–15 人日）

| 项 | 内容 |
|---|---|
| 交付 | 能加载剧本 → 显示**任意一行**的完整画面 |
| 内容 | ① 移植解析层（lines 四形态/节点元组/快照三载体/envupdate 文法）② 渲染管线：背景 → 立绘差分 → CG → 消息窗 ③ 文本排版（字距 width/行高 36/名字底板 9 档/换行/BOM 与零宽字符）④ 屏幕适配（照抄 setZoom 等比缩放 + 居中）⑤ 补 getCalczpos 的 link 链递归 |
| 验收 | 与编辑器同帧比对，抽 30 行**像素级一致** |
| 依赖 | M1 |

### M3 · 流程引擎 + 可玩 ★（10–15 人日）

| 项 | 内容 |
|---|---|
| 交付 | **APK 能从头读到尾** |
| 内容 | ① 迷你求值器（7 种语句 + 6 条条件 + getRelative 的井号/at 规则）② nexts（含 eval 链）/ selects / preevals / postevals ③ 播放循环与动画插值（**内部时钟统一毫秒**）④ 转场 crossfade / universal ⑤ 推进：点击/自动/快进/wait ⑥ 语音 + 口型 ⑦ 存档读档（自定容器） |
| 验收 | 抽 3 章全流程走通；与 ExaGear 基线逐章对照；低端机 30 分钟不 OOM |
| 依赖 | M2 |
| **决策点 A** | 若帧率或内存不达标 → 转 C2（原生渲染）或 Godot |

### M4 · 菜单与外壳（10–15 人日）

| 项 | 内容 |
|---|---|
| 交付 | 可正常「玩」的 APK |
| 内容 | ① 标题/继续/新游戏/设置/存档读档界面 ② CG 图鉴/BGM 一览/影片一览/日记/勋章（**复用编辑器已有判定逻辑**）③ 回想 backlog ④ 快进已读（需 system flag + 已读表）⑤ 触摸布局、返回键、暂停、音量 |
| 验收 | 与基线的菜单行为逐项对照 |
| 依赖 | M3 |

### M5 · 影片与音频完整（5–8 人日）

| 项 | 内容 |
|---|---|
| 交付 | OP/ED/结局影片、完整音频 |
| 内容 | ① 影片播放（原生 player + 自己实现透明度/暂停）② 音频分组音量/loopse 延迟/state 切换/淡入淡出 ③ 存档缩略图（对应原生 storeThumbnail） |
| 依赖 | M3 |

### M6 · E-mote 情绪符号（10–20 人日）

| 项 | 内容 |
|---|---|
| 交付 | emotion.mtn 的 PM_EM00x 可播 |
| 内容 | 接入 FreeMote-SDK 的 WebGL 版；与立绘对位 |
| 降级 | 静态图替代（视觉损失小） |
| 依赖 | M3 |

### M7 · 换装 / 日程 / skinship（15–30 人日，可裁剪）

| 项 | 内容 |
|---|---|
| 内容 | 换装 23 场景、日程 23 场景、**skinship 23 场景（E-mote 全身 + 物理 + 触摸）** |
| 风险 | skinship 是**唯一真天花板**；可能需要原生渲染或换引擎 |
| 降级 | skinship 直接砍 |

---

## 4. 工期汇总

| 阶段 | 人日 | 单人日历（5 人日/周） |
|---|---|---|
| M0 准备与基线 | 3–5 | 1 周 |
| M1 资产管线 | 5–8 | 1–1.5 周 |
| M2 核心渲染 | 10–15 | 2–3 周 |
| M3 流程 + 可玩 | 10–15 | 2–3 周 |
| **D1 小计** | **28–43** | **6–9 周** |
| M4 菜单外壳 | 10–15 | 2–3 周 |
| M5 影片音频 | 5–8 | 1–1.5 周 |
| **D2 小计** | **43–66** | **9–13 周** |
| M6 E-mote | 10–20 | 2–4 周 |
| M7 换装/日程/skinship | 15–30 | 3–6 周 |
| **D3 小计** | **68–116** | **14–23 周** |

> 含 30% 风险余量后的现实估计：**D1 = 8–12 周，D2 = 12–17 周，D3 = 18–30 周**（单人）。
> M0/M1 可并行；M4/M5 与 M6 可并行。

---

## 5. 具体难点（按严重度）

### S 级 —— 决定成败

**D1 · 内存与资源体量**
- 事实：image 470 MB + movie 350 MB + voice 366 MB + sound 54 MB ≈ 1.24 GB；引擎自己的资源缓存上限是 **500 MB**（spec_win.nut）。
- 难在哪：WebView 若一次性加载纹理，中低端机必被系统杀进程。
- 对策：WebP/降采样（image 目标 120–180 MB）、按章预载、LRU 纹理缓存、原生解码后上传、大图分块。
- 验收：6 GB RAM 机型连续跑 30 分钟不 OOM。

**D2 · WebView 的性能天花板**
- 事实：每帧要合成多层大图 + E-mote；编辑器原本是「静态预览」而非 60fps 播放器。
- 对策：Canvas 2D → WebGL；热点下沉原生；M7 若仍不够则换 Godot/原生。
- **决策点在 M3 结束**：帧率 < 30 或内存不达标 ⇒ 换 C2。

**D3 · E-mote（唯一真天花板）**
- 事实：情绪符号被 **460 个剧本文件**引用；skinship **23 个场景**用全身模型 + 物理（setBustScale / setHairScale / startWind）。
- 难在哪：官方 SDK 收费；FreeMote-SDK 的 **Unity-Android 一栏是空的**，只有 WebGL v3.9 可用。
- 对策：情绪符号走 WebGL（可接受）；skinship 做不了就砍 —— 不影响主线。

### A 级 —— 工作量大但路径清楚

**D4 · 存档与「已读/回放」状态**
- 事实：savesystem.nut 82 KB；存档只存 storage/target/point/flags/history/playTime/start/cur/arg；**CG 图鉴、日记解锁、快进已读全靠 system flag + 已读表**。
- 难在哪：只存「位置」会导致**图鉴空白、已读快进失效**。
- 对策：先定义自己的存档模型（flags + history + point + playTime + 已读集），再对齐语义。
- 备注：原版存档模板是 %s%04d 目录下的 savedata_%02d.bin（原文用反斜杠）+ serialize/unserialize；**要不要兼容原版进度是产品选择**，不做可以省一大块。

**D5 · 迷你求值器 + 动态属性派发**
- 事实：7 种语句形状 + 6 条条件表达式（已量化）；setProperty 两行分发；getRelative 有井号/at 规则；setScnEnd → isIslaRouteEnd → 标题菜单第 5 项这类**隐式联动**。
- 对策：函数白名单 + 显式联动表；**遇到未识别语句必须报错，不许静默**（编辑器在这上面栽过）。

**D6 · 「返回」语义**
- 事实：**138 条** nexts 的 storage 为空（日记场景，如 *diary_PM1-01 → 空目标）。
- 难在哪：需要维护「从哪进来的」返回栈，否则日记读完回不去。
- 对策：显式的场景调用栈。

**D7 · 时序**
- 事实：引擎动画 time 是**毫秒**，播放头曾按帧比 ⇒ 慢 16.67 倍（编辑器踩过）；delayrun 876 次需把播放头喂进状态机。
- 对策：内部时钟统一毫秒，帧只在口型处换算。

**D8 · 影片控制**
- 事实：MP4 原生可播，但引擎有透明度、暂停、与消息窗的联动（自带 DirectShow 滤镜）。
- 对策：原生 player + SurfaceTexture，自己控 alpha 与生命周期。

**D9 · 音频转码与调度**
- 事实：xWMA 420 MB；loopse、state 0/1 切换、分组音量、淡入淡出。
- 对策：离线转 Opus；注意**循环点**与转码一致性。

### B 级 —— 工程细节

**D10 · 文字排版**：位图字库、字距取 width、行高 36、名字底板 9 档、BOM/零宽不画、缺字回退 —— 编辑器已解决并实测，属移植。

**D11 · z 与 link 链**：getCalczpos 是「自身 z + 父 calczpos」的递归 ⇒ 编辑器（和播放器）只读自身 zpos 会算错纵深。

**D12 · 坐标映射**：缩放后的触摸坐标换算 + 安全区 0.95。

**D13 · 工具链与验证条件**：本机**无 Android SDK/NDK/Gradle/JDK17，也无设备/模拟器**；需先装工具链，验证靠真机 + ExaGear 基线。

**D14 · 法律与分发**：资源不能内置，走「用户自备导入」或补丁包。

**D15 · 剩余未知**：delayrun / sysmovie / l 未实现；反汇编待解（SSE 变换数学、lip 通道细节、meta 存档模板）。

---

## 6. 明确不做（省工）

- 网络相关：WINHTTP / TUS 云存档 / 在线排行 / 在线帮助
- 平台残留：奖杯（M_SPEC=win 下奖杯系统根本不初始化）、DLC
- 平台分叉的非 win 分支（ps3 / vita / psp / x360）
- 原版存档的二进制兼容（除非明确要求带进度过来）

---

## 7. 决策点

| 点 | 时机 | 判据 | 分支 |
|---|---|---|---|
| **A** | M3 结束 | 帧率 / 内存 | 达标 → 继续 C1；不达标 → C2 或 Godot |
| **B** | M5 结束 | 情绪符号对观感影响 | 值得 → 做 M6；不值得 → 静态图 |
| **C** | M6 结束 | skinship 的价值 vs 成本 | 做 → 可能需原生渲染；不做 → 交付 D2 |

---

## 8. 立刻可做的第一步（不依赖 Android 工具链）

1. 产出三份施工图：
   - docs/Android宿主接口清单.md —— 249 个 API × 模块 / 调用次数 / impl VA / MVP 标记
   - docs/Android资产清单.md —— 8 个包的条目数、体积、目标格式、转码预算
   - docs/Android流程清单.md —— 716 场景的图 + 6 条条件 + 7 种语句 + 函数白名单
2. 用户侧：确认机型能力 + 用 ExaGear 录制基线素材（每功能一段短录屏/截图）。
3. 在 Node 里把**流程引擎原型**跑起来：从 pm00_01 *start 走到任意结局，验证 6 条条件表达式与原版一致 —— 这就是 M3 的前置验证。

