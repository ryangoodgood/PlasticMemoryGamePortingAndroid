# E1｜eluna 接进 Android（arm64 + JNI）

> 2026-10-29。前置：**E0 已通过**（[E0_基线.md](E0_基线.md)）——同一条 PSB，eluna 与 FreeMote 的层数/帧/mesh/控制器逐项一致。
> 本文只讲 **怎么在 Android 上跑起来**；渲染（wgpu / Surface）与控制器接线属于 E2 之后。

---

## 一、这一层做了什么

```text
Kotlin: EmoteNative.parseModel(path)          ← 只有两个方法：parseModel / abi
   │  JNI（符号 Java_com_plamemo_player_EmoteNative_parseModel）
   ▼
Rust:   Android/eluna-jni（cdylib: libeluna_jni.so）
   │  ① 开 64 MB 栈的线程（必须，见 §四）
   │  ② catch_unwind，panic 不带崩 App
   ▼
eluna:  Android/third_party/eluna/crates/eluna（上游副本 + 1 个补丁）
```

**刻意不做的事**：不渲染、不建 Surface、不碰 `StageRenderer`；这一层只回答「设备上能不能解析、数字对不对」。

## 二、文件清单

| 路径 | 作用 |
|---|---|
| `Android/third_party/eluna/` | eluna 源码副本（只 `crates/eluna`，654 KB，MPL-2.0），含 `NOTES.md` 记来源与改动 |
| `Android/patches/eluna-psb-size0-array.patch` | 让 eluna 接受「0 字节数组」编码；**副本里已应用** |
| `Android/eluna-jni/` | JNI 薄壳 crate：`src/model.rs`（解析摘要，JNI 与 CLI 共用）、`src/lib.rs`（JNI 导出）、`src/bin/e0probe.rs`（设备上直接跑的命令行探针） |
| `Android/src/app/src/main/jniLibs/arm64-v8a/libeluna_jni.so` | 构建产物（1.6 MB），打包进 APK |
| `Android/src/app/src/main/java/com/plamemo/player/EmoteNative.kt` | Kotlin 侧：`System.loadLibrary("eluna_jni")` + 两个 external 方法 |
| `MainActivity.kt` 的 `emoteparse` 分支 | 调试入口：`--es emoteparse <psb 路径>` → 后台线程解析 → `logcat -s PMEmote` |
| `Android/tools/emote_e1_probe.ps1` | 设备验证 A：推 arm64 二进制 + PSB，`adb shell` 直接跑（不用装 APK） |
| `Android/tools/emote_e1_jni.ps1` | 设备验证 B：装 APK → 推 PSB → `am start --es emoteparse` → 抓 logcat |

## 三、构建

```powershell
$env:RUSTUP_HOME='D:\rust\rustup'; $env:CARGO_HOME='D:\rust\cargo'
$env:ANDROID_NDK_HOME='<用户目录>\AppData\Local\Android\Sdk\ndk\30.0.16248370'
$env:PATH='D:\rust\cargo\bin;' + $env:PATH

# 1) .so（同时产出设备用命令行探针）
cd Android\eluna-jni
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

> **一键脚本**：`powershell -ExecutionPolicy Bypass -File Android\tools\build_eluna_jni.ps1`（arm64-v8a + x86_64 都编，自动拷进 jniLibs）。
> `.so` 与 `libatrac9dec.so` 同约定：**被 `.gitignore` 的 `*.so` 忽略**，由构建生成，不入库。

## 四、两个必须记住的约束

1. **64 MB 栈**。层树深度 29，`EmoteRuntime::from_path` 在 1 MB 栈直接 `has overflowed its stack`。
   Android 的 JNI 线程栈更小 ⇒ 所以 `model::summarize_here()` **自己开 64 MB 栈的线程**再解析，调用方不用管。
   **不要**在别的线程直接调 `summarize()`。
2. **补丁必须在**。未打补丁的 eluna 对本作**全部** PSB 报 `InvalidArrayType(12)`（原因见 [E0_基线.md](E0_基线.md) §6.2）。

## 五、设备验证（两条路，互为对照）

### A｜命令行探针（快，不需要装 APK）

```powershell
powershell -ExecutionPolicy Bypass -File Android\tools\emote_e1_probe.ps1
```

推到 `/data/local/tmp` 后直接 `./e0probe model.psb`，末尾会打 `RESULT=PASS`。
判据：`layers=364` / `depth=29` / `mesh_frames=795` / `timelines=187` / `RUNTIME_LOAD=OK`。

### B｜APK 里的 JNI

```powershell
powershell -ExecutionPolicy Bypass -File Android\tools\emote_e1_jni.ps1
```

等价于：

```text
adb install -r app-debug.apk
adb shell mkdir -p /sdcard/Android/data/com.plamemo.player/files/e0
adb push model.psb /sdcard/Android/data/com.plamemo.player/files/e0/model.psb
adb logcat -c
adb shell am start -n com.plamemo.player/.MainActivity --es emoteparse /sdcard/Android/data/com.plamemo.player/files/e0/model.psb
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
| **`%TEMP%` 不可写** | `compileDebugKotlin` 失败：`AccessDeniedException: ...\Temp\kotlin-compiler-in-lamemondroid-*.alive` | 构建时把 `TMP/TEMP` 与 `-Djava.io.tmpdir` 指到工作区 `.tmp-gradle`（已进 `.gitignore`） |
| **模拟器是 x86_64** | 只有 arm64 的 so 时，模拟器上 `loadLibrary` 必失败 | 加 `x86_64-linux-android` 目标并打进 APK；`EmoteNative` 用 `try/catch` + `loadError()` 兜底，不崩 |
