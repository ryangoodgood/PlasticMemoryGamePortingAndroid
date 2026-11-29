# skinship 迭代日志与技术依据（归档）

> ⚠️ **归档（2026-11-12 标注）**：10-31 ~ 11-01 的排查过程，记录的是 EX223 之前的旧行为。
> 现行结论见 [进度总览.md](进度总览.md) / [README.md](../README.md)。**不要按本文改代码。**

> 这份是**历史记录**：2026-10-31 ~ 11-01 之间，从「PNG 抽帧」到「几何 + GLES + 变量驱动」的完整排查过程。
> 当前状态请看 [skinship渲染现状.md](skinship渲染现状.md)，设计说明看 [A方案-几何渲染与动感.md](A方案-几何渲染与动感.md)。

> 阅读提示：下面的小节是**按轮次追加**的，同一主题可能散落在多处；结论以现状文档为准，这里的价值在**证据与踩坑**。

---
## 三之二、**拿到官方驱动真值了**（2026-10-31 第 292 轮）

`test\FreeMote\FreeMoteViewer.exe` 之前「启动即退出」是**误判**：它是 GUI，`Start-Process` 不带重定向时
把 pwsh 的管道挂住，看起来像卡死。改成 `-RedirectStandardOutput/-RedirectStandardError` 后正常起来，
标题栏 `[body_view] FreeMote Viewer by Ulysses - Center: 0.00,0.00`，用 Win32 `PrintWindow` 截窗口即可。

**这条通道以后一律优先用**：官方 `emotedriver.dll` 渲单个 PSB，是我们能拿到的最硬的真值。

| 对照 | 官方（FreeMoteViewer） | 我们 | 结论 |
|---|---|---|---|
| 身体（t=0，无时间线） | 袖子笔直垂到手腕、黑袖口、**没有任何外翻变形** | 关掉网格时一致；开网格/链式 warp 都会外翻 | **身体网格关掉是对的** |
| 头（t=0） | 脸宽、两眼分开、眼上方一道**横向阴影带**、刘海上缘 | 开网格时结构一致（同样的阴影带、同样的眼位）；关网格时脸被压窄 | **头部网格开着是对的** |

![官方身体](../img/skinship/official_body.png)
![官方头](../img/skinship/official_head.png)
![脸：官方 vs 我们](../img/skinship/face_official_vs_ours.png)

（左＝官方，右＝我们；两张都是 t=0 静态帧。差异是阴影带偏厚、脸侧一缕发丝压到脸颊，属细节。）

> 注意：FreeMoteViewer **一次只吃一个 PSB**（试过 `a.psb:b.psb:c.psb` → `No file specified`），
> 所以「4 个 PSB 合成一个角色」这件事它给不了真值，只能分部件对。
## 四、网格（mesh）现状 —— 累加把同一处形变算了两遍（2026-10-31 第 289 轮）

**结论先说**：`combined_with`（`dst += src - identity`）在**同一条深层链上会把同一处形变叠加两次**，
这才是身体开 mesh 就把袖子压没的原因；头部因为累积量小（|x| ≤ 0.2）看不出来。

**证据（给 eluna 加了 `E0_MESHDBG` 逐层打印）** —— `■腕LA` 的链，t=0：

| 层 | combine | syncShape | 自身 patch 第3行 x | 累积 patch 第3行 x |
|---|---|---|---|---|
| `腕LA_le` | false | false | — | 恒等 |
| `act_sp` | false | true | `0.289 0.574 0.858 1.140` | 同左 |
| `SL`/`UD`/`LR`/`BUD` | true | true | 恒等 | 不变 |
| `BSL` | true | true | `0.024 0.358 0.691 1.024` | `0.313 …` |
| `BLR` | true | true | `0.046 0.379 0.713 1.046` | `0.359 …` |
| `ARM_L` | true | true | `0.285 0.618 0.951 1.285` | **`0.644 0.929 1.213 1.495`** |
| `fade_a` | true | true | 恒等（t=0 是 HOLD） | 不变 |

⇒ `act_sp`(+0.289) 与 `ARM_L`(+0.285) 是**同一处形变**在两层的表示，相加后 0.644×151 px ≈ **97 px 横移**。

**对照实验**：新增 `E0_MESH_NEAREST=1`（子层只继承最近一层，覆盖而非累加）后，身体渲染与**关掉 mesh 几乎一致**
（`bo_none.png` 487×1376 vs `bo_near.png` 485×1370）；头部两种规则差别只在头发张开的幅度。
所以「累加」是错误来源，但「只取最近一层」也不是引擎语义（外层的身体摆动会丢），**身体网格仍默认关**。

**开关**：`E0_MESHDBG=1` + `E0_MESHDBG_PATH=腕LA`（逐层打印）、`E0_MESH_NEAREST=1`（覆盖式继承）。
两处都在 `Android/third_party/eluna/crates/eluna/src/emote.rs`，见 `NOTES.md` 的改动表。

**下一步（要真值）**：引擎把 `meshTransform` 链按 `MeshChainEntry`（patch + 该层世界矩阵）在世界空间**逐层**应用；
要复现它需要 (a) eluna 暴露每层的链式条目，或 (b) 在渲染器里按 `layer_states` 逐层 warp。
在此之前，身体保持四边形绘制。

---

## 四之二、链式 warp 已实现并实测：**也压坏袖子**（2026-10-31 第 290 轮）

按 `MeshChainEntry`（patch + 该层世界矩阵）实现了渲染器侧逐层 warp，并让 eluna 把链暴露出来：

- eluna：`EmoteStaticSprite.mesh_chain: Vec<MeshChainEntry>`（已 `pub` 并导出）；`build_sprite` 里取 `ctx.mesh_chain`。
- 渲染器：`warp_chain_entry()`（世界→层局部→按 domain 归一化→采样→回世界）+ `draw_sprite` 的链式分支，开关 `E0_MESH_CHAIN=1`。

**结果：仍然不对**。世界空间逐层 warp 后手臂照样外翻（`chain_body.png`），与「累积 patch」同向、同量级。
原因很清楚：这些 patch 都是近似平移，**逐层 warp ≈ 位移相加**；`act_sp`(+0.289) 与 `ARM_L`(+0.285) 相加就是 ~0.57×151 px。

⇒ 问题不在「怎么叠」，而在**哪些层该叠到 sprite 的四边形上**。当前证据指向：
引擎只把 mesh 链作用到 **type 1/5（Shape/Camera）层的坐标**（`apply_mesh_chain_specialized_pass` 的守卫 `native_mesh_chain_position_consumer`），
而 sprite 四边形只吃**自己那一层**的 patch。按这个模型，身体手臂（type 0，自身无 patch）根本不该有形变 ——
与「NEAREST 后身体 ≈ 关掉 mesh」的实测一致。

## 四之三、脸的差异来自 `Filtered` 层，不是网格

头部 z=27–29 的 `■髪揺れ_前髪`（icon 0112/0113/0114）是 `pass=Filtered` + 带 parent_mask 的层，
它们既提供刘海、又带一层阴影。我们的 `Filtered` = 「按遮罩裁剪后普通 src-over」，
所以额头上会出现一块硬边棕色块；**跳过它们则连刘海一起没了**（`f_noshadow.png`）。
实测 `E0_NOMASK=1` 与默认输出**逐字节相同**（`f_nomaskall.png` 的 sha256 = `f_nomask.png`），
说明目前遮罩对脸没有实际影响 —— 差异来自该层的**混合语义**（`bm` 我们完全没实现）。

眼睛同理：`E0_EYE_MASK=1` 只换回「左眼被眼白模板裁成一条缝」（`f_eyemask.png`），

### 眼睛：换图 + 遮罩都做对了还是不对称（第 290 轮实测）

- 先修了工具链的坑：`E0_ICON` 原来**只作用于主绘制、不作用于遮罩 pre-pass**，而且只换 UV 不改四边形尺寸 ⇒ 之前「0074→0081 看着没用」。
  现在 `apply_icon_override()` 两处共用，并按新 icon 重设 `width/height`。
- 再试「0074→0081 + 眼白遮罩」：左眼从一条缝变成**半睁（上眼睑压住虹膜上缘）**，仍与右眼不对称（`f_fix3.png`）。
- 结论：左眼的开合是 `metadata.eyeControl`（`face_eye_open` → 帧号）在选帧，不是贴图能补的；
  现状（关眼部遮罩）两只眼都完整，只是眼白露出一圈，属于**已知差异**。
关掉则是「眼白露出整圈」（`f_nomask.png`）。正解应当是按 `metadata.eyeControl` 选帧 / 按眼睑开口裁剪，两条都还没实现。
## 四之一、原始记录（2026-10-31 上一轮）

- 身体 **18 个**、头部 **59 个** sprite 带 mesh。
- 头部：45/45 sprite 都带 mesh，**开启后头发/脸型正确**，已设为默认。
- 身体：开启后袖子被压没。实测数据：`■腕LA` 的累积 patch 第 3 行 x 从 0.644 到 1.495（identity 是 0→1），
  即底部横移约 0.64×151 ≈ **97 px**；这是 6 层 patch（`act_sp`+`BSL`+`BLR`+`ARM_L`+…）**按位移相加**的结果。
  `fade_a` 那一层有反向 -0.633 的补偿，但它在 t=0 是 `type=3`（HOLD，无 mesh）⇒ 没有参与叠加。
- 结论：**先不动身体网格**。要开就得先定清楚两件事：
  1. `combined_with`（`dst += src - identity`）是否应按 `domain` 换算后再加（老版本试过两种 domain 映射都失败）；
  2. `meshCombine` 的折叠范围（`act_sp` 是 0、后面 6 层是 1，引擎可能只折叠连续为 1 的那一段）。

## 四之五、左眼不对称的真正根因：eluna 的 icon-pivot 少加了半个宽高（2026-10-31 第 294 轮）

子代理排查（报告 `work/_eye_report.md`）**否掉了我们之前的两个猜测**（遮罩取源错 / 左眼数据本身就小），根因在 eluna：

```rust
// 修改前（emote.rs:3034-3044）
let center_x = if ctx.mesh_transform == 0 { ox - icon.origin_x } else { ox };
// 修改后
let center_x = if ctx.mesh_transform == 0 { ox - icon.origin_x + width * 0.5 } else { ox };
```

- 语义：icon 的 `(origin_x, origin_y)` 是 **pivot**（图标里那个像素对齐层坐标），所以四边形中心 = `ox - origin + w/2`。
  原来少了 `+w/2`，整块往左上偏半个尺寸。
- **全模型 head 45 + body 29 + diff 2 个 sprite 里只有 2 个命中该分支**：左眼白 `shirome(0074)` 与 `目影L`
  —— 它们的 `meshTransform == 0`，而 `eye_L` 与右眼白 `0080` 都不是，所以只有左眼歪。
- 实证：修前 `shirome(0074)` 的 bbox 在 `(-98.7,250.7)-(-53.3,289.1)`，修后在 `(-77.5,261.4)-(-32.1,299.8)`，
  与左虹膜 `eye_L (-102.1,238.3)-(-20.7,319.7)` 同心；官方驱动里两眼也是同心的。

**订正（同日，用户实机反馈后）**：把眼部遮罩默认打开是错的。stencil 的源就是「眼白」自己，
而**左眼白只有 39×27**（0074），拿它当模板等于把虹膜裁成一个 39×27 的横条 —— 屏幕上就是
「眼睛上下各有一条直线」。引擎那边模板里还包含 `add_mask`（72×72 的 blank 层），
但 eluna 不为 blank 层产出 sprite（`build_sprite` 拿不到贴图就返回 None），我们拿不到它的四边形。
⇒ **眼部遮罩改回默认关**（`E0_EYE_MASK=1` 才开），左右眼完整；真正的引擎行为要等能画出 blank 模板层。

![遮罩关（默认）](../img/skinship/eyes_mask_off.png)
![遮罩开（会把左眼裁成横条）](../img/skinship/eyes_mask_on.png)
**连带修第二条**：既然眼白不再错位，眼部遮罩就按引擎语义（stencil 把虹膜裁进眼白）默认打开——
`render.rs` 去掉了「眼部默认不套遮罩」的特例，改成 `E0_NO_EYE_MASK=1` 才退回旧行为。
实测 mask on/off 现在只差 **73/635544 采样点（0.011%）**，而修之前开遮罩会把左眼裁成一条缝。

**验证**：修复后整角色待机帧的两眼对称、虹膜/眼白/睫毛结构与官方驱动一致（`docs/img/skinship/eye_fixed.png`）；
几何导出回读与直接渲染仍 **逐字节相同**（抽样 99,541 点差异 0）。
## 四之四、清晰度（C 方案，2026-10-31 第 293 轮）与「几何导出」（A 方案的地基）

**为什么 PC 更清楚**（都是代码可查的）：

```
模型 800×1080
  ↓ renderCharacter(scale=0.5)            MainActivity.kt:3092（旧值）
位图 494×805
  ↓ 舞台 ×zoom 0.494 → 舞台 960×544 → 屏幕 2000×1200（×2.08）
屏幕 ~1017 px   ← 从 494 px 放大 ~2.06 倍（GL_LINEAR，StageRenderer.kt:5437）
```
光栅器取纹理还是**最近邻**（`render.rs` 的 `(u*tex.w) as usize`），所以先锯齿再糊。

**C 方案（已实施）**：

| 改动 | 值 | 依据 |
|---|---|---|
| `renderScale` | 0.5 → **0.75** | 位图 741×1208 → 屏幕放大降到 ~1.37 倍 |
| 网格细分上限 | 20×20 → **8×8**（`E0_MESH_DIV`，默认 8） | 单帧 377→134 ms（桌面），画质几乎无差（0.75 倍下抽样逐像素差异 19/10 万点） |
| 帧数 | 26 帧不变 | 省下来的时间用于提分辨率，整体仍比原来快 |

预估设备端：10 帧 idle×~172 ms + 16 帧 react×~139 ms ≈ **3.9 s**（原来 8.4 s）。
⚠ 平板此刻**未连接**（`adb devices` 为空），所以这条**还没实机复核**。

**实机复核（2026-11-01 00:51，BAH3-W59）**：

| 项 | 实测 |
|---|---|
| 帧耗时 | `skinship char frames=idle10+react8 用时 **9433 ms**`（0.5 时是 8358 ms）|
| 清晰度 | 脸部平均拉普拉斯（同区 280×240）：**13.77 → 18.79（+36%）** |
| 眼 | 修掉 icon-pivot + 关掉眼部遮罩后，两只眼对称、无「上下两条线」（`img/skinship/aa_device_075_face.png`）|

⚠ 之前估的「≈3.9 s」**不对**：设备比按桌面比例外推的慢 ~2.4 倍。

**进页面耗时优化（同日第 298 轮）—— 最终 1.2 s 可交互**：

| 方案 | 用时 |
|---|---|
| 0.5 倍 / 串行（旧） | 8358 ms |
| 0.75 倍 / 串行 | 9433 ms |
| 0.75 / 6 线程 / 22 帧（同步等全部） | 3642 ms |
| **0.75 / 6 线程 / 先出待机、反应后台补** | **idle 1217 ms 可交互** + react 2461 ms 后台 |
| 7 线程 | 3982 ms（**反而更慢**，带宽饱和）|

**第 299 轮：定位到真正的瓶颈，并做了缓存**

| 阶段 | 桌面耗时 | 占比 |
|---|---|---|
| 建场（读 28 MB + normalize + parse + schema + 求值） | **294 ms** | ~82% |
| 光栅（0.75 倍、细分 8） | 64 ms | ~18% |

⇒ 关键不是线程数，而是**每帧都在重解 PSB**。做的两件事：

1. `renderCharacterRange(prefix, from, to, step, scale, …)`：一次 JNI 调用渲一段**连续**帧，
   同一线程里连着跑，`parsed_psb` 的**线程内 Rc 缓存**才能命中（逐帧单独调 JNI 时每次都是新线程、缓存恒空 —— 这就是上一版缓存没效果的原因）。
2. 并行度 6→3：每个 worker 分到 3~4 帧，命中率更高。

实测：`range 0..4 worst=344 ms`（首帧冷、后续都走缓存），
**idle 10 帧 1036 ms 可交互**（6 线程时 1112 ms，串行 9.4 s），react 后台补帧 2427 ms。
三套帧与串行版仍逐字节相同。

结论：PNG 抽帧这条路已经接近它的上限（首帧解析 + 每帧求值，压不动了）；
要真正「PC 那种连续动态」，只剩 **A 方案（几何 + GL）**：几何导出与回读验证已完成（§四之四）。
三套帧的输出与串行版**逐字节相同**（`4f5a381b…`），触摸反应在后台补帧完成后正常（`react play: zone=arm set=6`）。
**A 方案地基（几何导出，已跑通）**：

- `render.rs` 新增 `export_geometry()` / `rasterize_geometry()`，JNI 新增 `EmoteNative.exportGeometry`。
- 每帧导出**三角形**（世界坐标 + uv + 四角色），格式 `EMG2`：画布并集 + 遮罩批次 + 绘制批次（按 `z<11` 两遍、部件间全局交错，与直接渲染同序）。
- **回读验证**：`e0probe geomcheck` 把二进制重新光栅化，与直接渲染 **SHA256 完全相同**（`fec51fb7…`），抽样 99,541 点差异 **0**。
- 一帧 668 KB / 64 个绘制批次 / 3 个遮罩批次 / 5,546 三角形（细分 8）。
- 下一步（A 主体）：Kotlin 侧读这批几何 → VBO → GLES 绘制（遮罩走 stencil），即可**分辨率无关**地实时画。
## 四之六、A 方案落地第一步：几何 → GLES 上屏（2026-11-01 第 300 轮）

- **数据通路已通**：`EmoteGeometry`（Kotlin）解析 `EMG2`，`StageRenderer.drawSkinshipGeometry()` 用新着色器
  （aPos/aUV/aColor + uStage）按批次画三角形；三张图集（body/head/diff）上传一次。
- **实机结果**：logcat `geometry: parts=3 masks=3 draws=62 tris=5290` → 角色由 **GLES 逐三角形**画出，不再是 PNG 贴图。
- **踩的坑**：`glVertexAttribPointer` 只吃 **native-order direct buffer**，heap `FloatBuffer.wrap` 直接抛
  `IllegalArgumentException: Must use a native order direct Buffer`（已改成 `allocateDirect(...).order(nativeOrder())`）。
- **播放/插值**：代码已按 `t/90ms % n` 选相邻两帧做顶点插值，日志确认 `fpos` 在推进（7.58→8.87→0.06…），
  **但连续 4 张截图逐字节相同** ⇒ 待机动作在本作这套时间线里位移很小，或者插值没有真正反映到像素上，**待查**。
**第 301 轮：待机动画的根因（一直没动）**

- 原来 idle 传的是 `tlBody="" / tlHead=""`，只有 driver 摆一个**静态姿势** ⇒ 导出的 `idle_1..9` 逐字节相同，
  **屏幕上从来没有待机动画**。改成 `待機ループ02` 后 `idle_0/3/7` 的 md5 各不相同 ⇒ 真的动了。
- 代价：带时间线走 `EmoteRuntime` 建场很贵（10 帧 9176 ms）。改「同步只渲第 0 帧 + 后台补其余」后
  **1824 ms 可交互**，后台补齐 12.3 s（偏慢，待优化）。
- `runtime_template` 换成 **thread_local**（全局 Mutex 会把 worker 串行化）。

**第 302 轮：采样步长是「看起来不动」的第二个原因 —— 现在屏幕上真的在动**

- 原来 `step=6.1 tick`，而 `待機ループ02` 的姿势大约每 ~30 tick 才变一次 ⇒ 12 帧全落在同一个姿势里，
  导出的 `geo_*` / `idle_*` 自然逐字节相同。改成 **step=20 tick、12 帧**后：
  `geo_0/3/7` 三份 md5 各不相同，`idle_2 ≠ idle_6`。
- 实机采样（每 0.5 s 一张，6 张）：`016C… 016C… 96A0… 96A0… 016C… 31B6…` ⇒ **屏幕上确实在动**（3 种不同画面）。
- GL 播放：`frame: n=256 avg=14ms p95=16ms`，`geo play fpos` 按 `t/90ms % 12` 循环推进。
- 后台补帧从 13.3 s 降到 **5.3 s**（PNG 只留 3 帧兜底，几何接管播放）。可交互仍是 **1.79 s**（首帧要建带时间线的场）。

**第 303 轮：遮罩（FBO）机制写完，但实测会让阴影更脏 → 先关掉**

- 实现：按 `maskOwner` 分槽建 **离屏 FBO（960×544）**，先把该 owner 的 mask 批次画成白色覆盖率，
  主绘制时在片段着色器里 `a *= texture2D(uMask, vStage).a`；`EMG2` 里 draw 批次的 owner 分布是
  `{-1: 59, 0: 3}`、mask 批次是 `{owner 0: 768 tri, 1: 128, 2: 128}`。
- 实机：开启后 **眼周/太阳穴出现深色斑块**（比不裁更难看），说明遮罩覆盖率或采样坐标系不对；
  已把 `maskTex` 强制 0（机制保留、默认关），画面回到干净状态（截图 sha 与关前一致 `016c8996…`）。
- 顺带修掉一个崩溃：遮罩批次和绘制批次共用 scratch，长度只按 draw 批次算 ⇒ `ArrayIndexOutOfBounds 3072`。

**第 307 轮：触摸反应也走几何了（整个房间统一 GL 管线）**

- 反应两套（`びっくり（小）`+`表情_びっくり`、`はじらい`+`表情_照れ`）各导 6 帧几何（步长 8.13 tick，与 PNG 反应帧同一时间跨度），
  渲染器新增 `setSkinshipGeometryReact(which, frames)`；`playSkinshipReaction()` 记录起始时刻，
  绘制时若 `now - start < 540 ms` 就用反应几何帧，否则回待机。
- **验证**：实机 logcat `geo react set=react frames=6`、`geo react set=react_head frames=6`；
  点身体后截图里角色变成**惊讶表情（张嘴）**，且这帧是 GLES 画的 ⇒ 反应帧现在也吃同样的呼吸/惯性摆动。
**第 306 轮：摆动加了惯性；顺手确认「眨眼做不了」**

- **惯性**：头部改成**滞后身体 130 ms** 再取相位，并给呼吸/摆动各加一个弱二次谐波（避免纯正弦的机械感）：
  `bobHead = sin((t-0.13)*1.45) + 0.22 sin((t-0.13)*2.9+0.7)`、`swayHead = sin((t-0.13)*0.9) + 0.3 sin((t-0.13)*0.37+1.2)`；
  幅度 `body dy=0.55`、`head dy=1.7 / dx=1.0`（舞台像素）。
- **验证**：房间里连拍 4 张 `42A367DB / 31FCE68F / EABCAD9E / F811BFFB` **全不同**，画面无头身分离。

- **眨眼这条路走不通**（本轮实测）：`face_eye_open` 不是连续量 —— 0/0.25/0.5/0.75/1 渲染**完全相同**，
  ≥36 之后又全部相同（只比 0 稍微垂一点）。也就是 eluna 只把眼控当**开关**，拿不到半闭的中间态，
  所以做不了「缓缓闭眼→睁开」的眨眼。要做真眨眼得另找路径（例如直接替换眼部图层贴图）。
**第 305 轮：加了一层「呼吸/摆动」，屏幕上终于有持续动感**

既然模型自带的待机几乎不动（上一轮：62 批次只 1 个位移 > 0.5 px），就在 **GL 绘制阶段**按部件加正弦位移：

```kotlin
val phase = tms / 1000f
val bob  = sin(phase * 1.45)   // 呼吸
val sway = sin(phase * 0.90)   // 摆动
body  : dy = bob * 0.6   dx = sway * 0.25
head  : dy = bob * 1.6   dx = sway * 0.90
diff  : 跟 head 同步（表情跟着头走）
```

单位是**舞台像素**（960×544），在 `toStage` 之后叠加，不动几何数据本身。

**验证**：房间里连拍 4 张（间隔 0.4 s）——`65C4A3B2 / 61FE66D1 / 2220C750 / F32E95FB`，**4 张全不同**。
注意菜单画面的背景本来就在动，所以必须进房间后采样才算数（这轮先踩过一次这个假阳性）。

这层是**合成运动**，不是模型自带动画；好处是 60fps 连续、零额外成本，代价是动作语义与 PC 的 physics 不同。
**第 304 轮：待机动作本身几乎没有位移（数据层结论）**

把设备上导出的两帧几何拉回桌面逐顶点比：`geo_0` vs `geo_6`（step=20 tick）——

```
batches: 62   moved(>0.5px): 1   max delta: 181.50
```

**62 个批次里只有 1 个动了**，其余 61 个位移 < 0.5 px。这解释了为什么连拍 4 张截图逐字节相同：
不是渲染没跑（`frame: avg=14ms`、`fpos` 一直在推进），而是**这一版数据里待机本来就不怎么动**。

PC 上的「活人感」主要来自 **physics（8 个物理控制）+ 自动眨眼 + 参数随时间变化**，
而我们现在只做「时间线采样」，eluna 也不会自动跑物理。要接近 PC，需要：

1. 接 eluna 的 physics 步进（`controls: physics=8`）；
2. 或有意识地驱动变量（呼吸/摆动/眨眼）并逐帧求值；
3. 采样密度按实际位移自适应（现在 12 帧里绝大多数重复）。
**第 321 轮：触摸→反应→回待机 状态机实机走查**

| 动作 | 日志 / 画面 |
|---|---|
| 点头部 | `react play: zone=head`，画面切到惊讶/害羞表情 |
| 点手臂 | `react play: zone=arm` |
| 快速连点两次 | 两次都触发（`head` / `head`），无卡死 |
| 反应结束后 1.2 s | **回到待机**（闭嘴、微笑），状态机自动复位 |

- 顺带确认 `はじらい` / `表情_照れ` 两条时间线在桌面可正常导出（`GEOM=OK`，62 批次）。
- ✅ **已核对**：桌面导出两套后逐顶点比 —— `matched=62 posDiffVerts=0 uvDiffVerts=384 maxPos=0.00`；
  设备上拉回的两套完全一致（`uvDiff=384 posDiff=0`）。
  也就是说：**两套的反应差异全部在 UV（表情图集区域）上，身体姿势一模一样**。
  ⇒ 表情确实换了，只是这两张表情（びっくり / 照れ）都带张嘴，看上去像。
  想更明显，得挑差异更大的表情层（如眯眼/闭眼类），或叠加 `face_mouth` 变量。
**第 320 轮：修掉「PNG 下线」带出的两个回归 —— 触摸又灵了**

| 回归 | 现象 | 修法 |
|---|---|---|
| `skinshipCharRect()` 以 `skinIdle.isEmpty()` 提前返回 | 几何模式下命中区恒为 null ⇒ **点角色完全没反应** | 改成 `skinIdle.isEmpty() && skinGeoFrames == null` 才返回 null |
| `playSkinshipReaction()` 把状态设置放在 `if (set.isNotEmpty())` 里 | PNG 反应帧不再加载（`skinReact` 空）⇒ 反应从未触发 | 状态设置改成**无条件执行** |
| `skinMeta` 只有 PNG 路径写 | 命中区缺数据 | `setSkinshipGeometry()` 里用几何 `union` 补写 `skinMeta["idle"]` |

- 另外给触摸加了**反馈抖动**：反应 540 ms 内摆动幅度 ×(1+2.2·衰减)，松手后自然收敛。
- 实机：`react play: zone=arm set=0 (idle=0 body=0 head=0)` + 截图里是**惊讶表情**（张嘴、睁眼），
  证明几何反应帧正常触发（`set=0` 是 PNG 计数，几何模式下本来就该是 0）。
**第 319 轮：头部加了微旋转（绕脖子）**

- 之前头只有平移（dx/dy）。这轮补上**绕脖子的微旋转**：`tilt = swayHead * 0.010`（≈0.57°），
  旋转中心 `(484, 232)`（舞台坐标的脖子位置），只作用于 head / diff 两个部件，身体不转。
- 实机：连拍 4 张 `1CBB81BB / 704AB551 / DE8CDDA4 / 9597E317` **全不同**，头身连接正常、无分离。
- 观感上比纯平移自然：呼吸时头会轻微侧倾，接近 PC 的次像素级摆动。
**第 316 轮：physics 连续性打通（桌面验证成立）**

- 之前每帧都是「新 clone 一个 runtime、一次大跳 ticks」⇒ physics 只有一次跳变，发丝永远不会累积惯性。
- 新增**序列模式**：`seq_begin(step)` 后，`build_part_scene` 从 `SEQ_RT` 取回上一帧的 runtime，
  **只推进 step 个 tick**（eluna 内部 `PHYSICS_MAX_SUBSTEP_TICKS=1.0` 会自己细分），再放回去。
- 新命令 `e0probe geomseq <prefix> <count> <step> <scale> …`，桌面实测（12 帧、step=2）：

```
frame 5 : moved=20/62  maxDelta=3.49
frame 11: moved=22/62  maxDelta=6.62
```

对照此前「每帧新 runtime」的 1/62 位移 —— **physics 真的累积起来了**。

⚠ **设备侧仍不成立（第 318 轮已排除多个假设）**：

| 假设 | 结果 |
|---|---|
| diff 部件带偏 | ❌ 桌面加 diff（3 部件 64 批次）仍 `moved=20/64 maxDelta=4.51` |
| `face_eye_open` 变量 | ❌ 设备去掉 vars 仍是 4/64 |
| 序列代码没生效 | ❌ 日志确认 `seq start step=6 / SEQ=OK count=12` |
| 帧导出报错 | ❌ 加了 ERROR 回显，无任何 frame 错误 |

**第 336 轮：眨眼不可见的机制解释（采样太粗）**

`evaluate_eye_control` 最后是 `set_evaluated_variable(variables, &control.label, output)`，
`output` 由 `blink_frame` 在 `[begin=0, end=10]` 区间内插值得到。

关键在状态机步进速率：`blink_frame += (end-begin) * 2.5 * delta_ticks / blink_frame_count`。
我们**逐帧导出时一帧跳 20 tick**：

```
10 * 2.5 * 20 / 16 = 31  >  end(10)
```

⇒ 一次跳变就**走完整个眨眼并回到 Idle**，导出的帧永远落在睁眼状态。
这**本来**解释了为什么 `state=closing` 但 16 帧全是睁眼。

⚠ 但随后用**细步长序列**（62 帧 × 3 tick，覆盖 tick 156–186，正好跨过首次眨眼）验证：
虹膜红像素 `346/346/324/319/344` **没有骤降** ⇒ 细步长同样看不见眨眼，
**所以「采样太粗」不是全部原因**，更可能是眼控输出没有被场景重建消费。

要看见眨眼，必须用**小步长连续推进**（例如 40 帧 × 2 tick）—— 也就是序列路径；
而序列路径在 Android 上又不推进（第 332 轮），两者叠在一起导致当前平台拿不到眨眼。

**理论收敛**：Android 上「显式设置变量」有效（姿态/发丝都靠它），
而「runtime 内部按时间推进的状态」（physics、自动眨眼、时间线）不生效。
**第 335 轮：眨眼状态机在跑，但没进到几何里**

把设备导出的 16 帧几何逐一光栅化，统计眼部「虹膜红像素」数量（闭眼会骤降）：

```
f0..f15 red = 167,168,154,169,165,166,166,167,165,167,156,169,165,166,166,167
```

**几乎恒定（154~169）** ⇒ 没有一帧是闭眼的。

结合上一轮：`evaluate_eye_control` 里 `state=closing`、`blink_frame` 从 0 走到 3.59 ——
**状态机确实在推进，但输出没有体现在 `rt.scene()` 的几何里**。
最可能：`blink_frame` 写回的是眼控变量，而场景重建走的是我们那次 `evaluate_runtime_pipeline(0.0)` 的结果，
或者眼睑层在静态场景里用的是另一套可见性规则。

**结论**：眨眼要真正可见，得改 eluna 的「眼控输出 → 场景重建」这一段，属于引擎级改动。
**第 334 轮：眨眼查清了 —— 是我们自己把变量覆盖掉了**

给 eluna 的 `evaluate_eye_control` 加了 `E0_BLINKDGB` 打点，连续序列里看到：

```
state=idle    frame=0.00 timer=170.60 delta=1.10
state=idle    frame=0.00 timer=104.62 delta=1.10   <- 计时器确实在减
state=closing frame=1.72 timer=-1.10  delta=1.10   <- 真的进入眨眼
state=closing frame=3.59 ...
```

=> **eluna 的自动眨眼是好的**（blink_enabled=true、begin=0/end=10、interval=(30,180)）。

应用里看不到，根因是：我们每帧都给部件设 `face_eye_open=36`，
而 `set_variable_immediate()` 会触发 `evaluate_runtime_pipeline(0.0)` 并**覆盖眼控的输出**。

**处置**：去掉所有 `face_eye_open=36`（默认 0 = 睁眼），交给眼控自己驱动。
实机验证：帧间 `posDiffVerts=9428 maxPos=10.12`（动作正常）；眨眼是否肉眼可见待逐帧确认。
**第 332 轮：眨眼与序列的最终结论**

- **eluna 里其实有自动眨眼**：`EyeControlState` 有 `blink_state / blink_frame / blink_timer`，
  `blink_timer -= delta_ticks` 到 0 就进入 Closing。
- 但在这套模型上跑 **60 帧 × 10 tick（600 tick ≈ 5 s）**，逐帧比对 **UV 变化为 0**（`uvCount=0`）
  ⇒ 眨眼根本没有触发（可能 `blink_enabled` 为假，或条件 `blink_frame == begin_frame` 不成立）。
- 同一组序列里**位置变化最大 11.21 px** ⇒ 时间线/physics 在桌面是动的。
- 设备上同样 40 帧序列仍 `moved=0/64 maxDelta=0.04` ⇒ 再次确认 Android 上 runtime 步进不推动场景。

**处置**：回到「逐帧导出 + 变量扫相位」（设备实测 10.91 px 真形变），这是当前设备上最好的方案。
**第 331 轮：端到端复验（冷启动 → 进房间 → 触摸 → 回待机）**

```
idle10 用时 1613 ms（可交互）
geometry ready: frames=16 batches=64 tris=5546
geo react set=react / react_head frames=6
react play: zone=arm
```

三段截图哈希互不相同（待机 / 反应 / 回待机），配合前述内存稳定（~70 MB）与可重入验证，
整条链路（进房 → 呼吸动感 → 触摸反应 → 复位 → 退出重进）已闭环。
**第 330 轮：修掉一个内存泄漏（每次进房间 +139 MB）**

| 项 | 数据 |
|---|---|
| 修之前 | 空闲 283 MB → 进出 2 次 **561 MB**（约 +139 MB/次） |
| 修之后 | 进出 4 次后 **70–78 MB**（Java 19.6 / Native 14 / Graphics 2.4） |

**根因**：`on_big_stack()` 每次调用都 `spawn` 一个 64 MB 栈的新线程；线程里的 `thread_local` 解析缓存（PSB 9~17 MB）
和 glibc 给新线程分的 malloc arena 都不会及时归还 —— 每进一次房间要跑 16+12 次 JNI，线程数量爆炸。

**修法**：改成**常驻 4 线程大栈池**（`mpsc` 派活 + 结果回传，`catch_unwind` 兜 panic），
线程复用后 thread_local 缓存也跟着复用。
**第 329 轮：待机加密到 16 帧**

- `geoCount 12 → 16`，相位改成 `gi/16 * 2π`；一个正弦周期从 12 个采样点变成 16 个。
- 实机：**可交互仍 1653 ms**（只等第 0 帧，没变），后台 16 帧 + 两套反应约 16 s 就绪。
- 连拍（150 ms 间隔）`0C7988FE / 54D1D593 / C45E46C5 / 44D4048A / 39DBF444` **5 张全不同**，过渡更顺。
**第 328 轮：触摸反应也带上形体变形（被吓到会仰头）**

反应帧不再是只换表情，导出时按帧扫变量：

```kotlin
// react（びっくり）：头猛地一仰，逐帧回落，发丝甩起来
head_UD = -13 * k,  head_LR = 2 * k,  hair_LR = 9 * k,  hair_UD = -5 * k   // k = 1 - i/5

// react_head（はじらい）：头低下去并偏向一侧
head_UD =  6 * k,   head_LR = -7 * k, hair_LR = -6 * k
```

实测：react 帧 0 vs 帧 4 `moved=29/64 maxDelta=14.50 px`。
屏幕截图：点手臂后角色眼睛睁圆、头向后仰、身体微微一缩，比之前只是张嘴强烈得多。
**第 327 轮：发丝也挂上变量，相位比头滞后**

| 变量 | 是否影响几何 |
|---|---|
| `hair_LR` / `hair_UD` | ✅ 变化明显（哈希不同） |
| `bust_LR` | ❌ 与基线完全相同（这个角色没有胸物理） |

待机 12 帧再加两项：

```kotlin
hair_LR = 6.0 * sin(2πi/12 - 0.9)   // 比头滞后 ~0.9 rad
hair_UD = 3.0 * sin(2πi/12 - 1.2)
```

实机：帧 0 vs 帧 3 `moved=27/64 maxDelta=10.91 px`（加发丝前是 9.30）—— 头在动的同时发丝在拖尾，
观感上接近 PC 的 spring 效果（只不过是我们用相位差模拟的）。
**第 326 轮：★ 用变量驱动「真实形变」，待机终于不是平移了**

关键发现：**`head_UD` / `head_LR` / `body_UD` 这些变量是真的会改模型几何的**（早前试 `face_eye_open` 没反应，是测错在几何路径上 ——
`E0_VARS` 只对 `render_parts` 生效，`export_geometry` 不吃它，要走 JNI 的 `varsSpec`）。

验证（PNG 路径同一姿势只改 `head_UD`）：

```
v=0   F7F4ED5AAC
v=10  BA5B5589A5
v=-10 932BB4E26A
v=25  621F3A7484
```

于是把 12 帧待机改成**变量扫一个正弦周期**：

```kotlin
head_UD  = 8.0 * sin(2πi/12)
head_LR  = 3.5 * sin(4πi/12)
body_UD  = 7.5 + 2.0 * sin(2πi/12 + 0.6)
```

实机几何比对：**帧 0 vs 帧 3 `moved=27/64 maxDelta=9.30 px`**（帧 0/6 相同是正弦对称，符合预期）。
把合成平移相应调小（头 dy 1.7→0.6、dx 1.0→0.4、倾角 0.57°→0.23°），避免两种动感叠加。
屏幕上连拍 5 张全不同（`048E07B6 / 8EC40581 / 5E8DDFCF / C1F4C7C4 / AA8D21873D`）。
**第 325 轮：两条路径在设备上都不动，结论收敛**

| 路径 | 设备帧间位移 |
|---|---|
| 序列（runtime 复用 + `progress(step)`） | 0.17 px |
| 逐帧（新 runtime + `progress(ticks)`，timeline=待機ループ02） | **0.00 px** |
| 逐帧（schema + ticks，timeline 空） | **0.00 px** |

=> 这套模型的待机时间线本身几乎不产生位移；此前偶尔看到的 1 个批次 181 px 属于个例（差分图层）。
桌面 4.5 px 更可能是 driver 变量在帧间微变导致的形变。

**这块到此收束**：屏幕上的活动感来自**合成呼吸/摆动/惯性**，不是模型自带动画。
若将来要真正的物理摆动，需要先在 eluna 内给 `progress_ticks` 打点确认 hair 状态，而不是继续在调用方式上试探。
**第 324 轮：模型逐字节一致 —— 排除数据差异**

```
设备 files/eluna/body.psb  md5 = DB77D5E014DD166E23F8D9C369100ED7
桌面 assets_eluna/body.psb md5 = DB77D5E014DD166E23F8D9C369100ED7
```

⇒ 数据完全一致，`reuse=22/fresh=2` 证明 runtime 复用成立，无报错，但设备上帧间仍只差 0.17 px。
结合第 302 轮的现象（**PNG 路径按 ticks 建场时，设备上帧与帧是不同的**；只有 runtime+progress 这条路不动），
嫌疑收敛到：**Android target 上 `EmoteRuntime::progress_ticks` 对场景的影响没有体现出来**，
而 schema 路径（`build_motion_scene_at_...` + ticks）是正常的。

> 下一步若继续：把待机也改成 schema+ticks（放弃 physics 连续性，换取设备端真实的逐帧姿势变化），
> 或给 `progress_ticks` 打点确认它内部是否真的推进了 timeline 游标。
**第 323 轮：加了 reuse 计数，证明 runtime 确实在复用**

`SEQ=OK count=12 reuse=22 fresh=2`（12 帧 × 2 部件 = 24 次建场，只有 2 次是新建）。
⇒ 序列机制本身在设备上是成立的，`progress_ticks(6)` 也执行了、没有报错，
**但场景输出仍然几乎不动**；桌面同代码同步长是 4.5 px。
最干净的对比：设备上**序列内部的第 1 帧 vs 第 7 帧** `moved=0/64 maxDelta=0.17`、vs 第 11 帧 `0.20`，
即 runtime 复用成功、`progress_ticks(6)` 也执行了，但场景几乎不动。桌面同样代码同样步长是 4.5 px。
⇒ 剩下唯一可疑的是 **eluna 在 Android 目标上的 physics 行为**（同一 crate、不同 target），
下一步应加 `E0_SEQDBG` 打印每帧 runtime 内部的 hair 状态值来直接观察，而不是继续比几何。
桌面成立、设备不成立，说明平板上的调用路径还没真正复用 runtime（待查：JNI 线程/大栈包装里 `seq_begin` 的作用域）。
**第 315 轮：退出→重进复验（管线可重入）**

- BACK 退出 → 再点徽章进入：`idle10 用时 **1640 ms**`、`geometry ready: frames=12`、
  `geo react set=react / react_head frames=6` 依次重新就绪，画面正常、无 FATAL。
- 说明几何管线**没有残留状态**（每次进房间重新导帧、重启计时），可以反复开关。
**第 314 轮：skinship 彻底走几何，PNG 抽帧下线**

- 进房间时不再渲任何 PNG：**同步只导第 0 帧几何**（`exportGeoFrame(0, …)`）就交给 GL，
  后台再补满 12 帧待机 + 6+6 两套反应。
- 实机：**可交互 1665 ms**（此前 1774~1829 ms，且要先渲 PNG）；
  `geometry ready: frames=12`、`geo react set=react/react_head frames=6` 依次就绪。
- 好处：**后台工作量砍掉一截**（原来要多算 3 帧 PNG，约 5 s），且第一眼看到的就是最终渲染路径（无 PNG→GL 的观感跳变）。
**第 313 轮：阴影批次画回来了，预乘混合下不再发黑；反应帧也确认正常**

- 把上轮「跳过被遮罩 3 个批次」的临时改动撤掉（`if (b.maskOwner >= 0) continue` 删除），
  在**预乘混合**下这些阴影层渲染正常：脸颊是**淡粉腮红**、没有灰褐色块（`t1_face.png`）。
- 触摸反应（点手臂 → `react play: zone=arm`）截图确认：惊讶表情干净，无脏边（`t2.png`）。
- 结论：**遮罩对这层不是必需的**；真正的问题是混合模式，已经解决。
**第 312 轮：脸颊深色块的真凶是「混合模式」—— 图集是预乘 alpha**

- 把几何绘制的混合从 `SRC_ALPHA / ONE_MINUS_SRC_ALPHA` 改成 **`ONE / ONE_MINUS_SRC_ALPHA`（预乘）**，
  脸颊立刻从**灰褐色块**变成 **淡粉腮红**，与 CPU 参考一致；整张图（头发/衣服/眼睛）也都对上了。
- 结论：**图集是预乘 alpha 的**，用普通 alpha 混合会把半透明层压暗——这也解释了为什么之前一直怀疑遮罩。
- 这条同样解释了「眼角灰印」：那不是遮罩没裁，而是半透明阴影层被压暗。
**第 311 轮：viewport 修好，覆盖率不再是空的；但脸腮的深色块另有原因**

- 修 viewport 后重新 dump：`mask_dump_0.png` 从**全空**变成**一个位于额头上方的小方块**（960×544 里约 90×120）
  ⇒ 遮罩几何这时才真正画进 FBO，但**位置/尺寸不对**（不是脸轮廓）。
- 试着把「被遮罩的 3 个批次」整批跳过（`if (b.maskOwner >= 0) continue`）—— **脸颊的深色块依旧**，
  ⇒ 它不是这 3 个批次造成的。
- 与 CPU 参考逐块比：CPU 是**淡粉腮红**、GL 是**灰褐色块** ⇒ 这是**颜色/混合方式**的差异（不是遮罩）。
  下一步该查：这层腮红的 `bm`（混合模式）与顶点色在导出时是否被写成纯白。
**第 310 轮：dump 出覆盖率是「全空」⇒ 根因是 FBO 的 viewport 没切**

- 加了 `glReadPixels` 诊断（`mask_dump_0.png`，960×544），结果**整张空白**（2133 B、均匀色）⇒ 遮罩几何**根本没画进 FBO**。
- 根因：绑 FBO 后 **viewport 仍是屏幕尺寸**（2000×1200 之类），三角形全被裁到 FBO 外面。
- 修复：绑 FBO 时 `glViewport(0,0,960,544)`，画完 `glBindFramebuffer(0)` 再**恢复原 viewport**；同时重新打开遮罩采样。
- 已编译安装；**覆盖率 dump 的复验还差一次进房间**（本轮的自动点击时序没进去，见「踩坑」）。

> 踩坑：menu → アイラの部屋 的紫色徽章点击对时序敏感（约 1/3 概率没点中），自动脚本里要加「点完截图确认」再继续。
**第 309 轮：遮罩填充改成「不透明白」有改善，但仍与 CPU 参考不符**

- 发现：遮罩批次用的是数据自带顶点色，alpha 不满 ⇒ 覆盖率不是 0/1。改成**强制 (1,1,1,1)** 后，
  `a *= mask.a` 的斑块明显减轻（`q2b.png` / `q2_face.png`）。
- 但和 **CPU 光栅参考**（`cpu_ref_face.png`，同一姿势 1.0 倍）比：CPU 是**淡粉腮红**，
  GL 版是**两团深色阴影** ⇒ 仍不对。
- 结论：极性、填充色都不是根因；差异在**覆盖率的几何本身**（哪些 mask 批次、按什么顺序、是否要先铺底）。
  已恢复默认关（`maskTex = 0`），保留「不透明白填充」这一改进，等下次用 `glReadPixels` dump 覆盖率再定位。
**第 308 轮：遮罩两种极性都试了，都不对**

| 极性 | 结果 |
|---|---|
| `a *= mask.a`（把遮罩当「显示区」） | 眼周/太阳穴出**深色斑块** |
| `a *= 1 - mask.a`（把遮罩当「擦除区」） | 眼/口出现**更大片的灰色横带** |

两种都和 CPU 光栅的结果对不上，说明问题不在极性，而在**覆盖率本身画错了**（FBO 尺寸/坐标系/或 mask 批次根本没画进去）。
已恢复 `maskTex = 0`（默认关），画面回到已知干净状态。

下一步该做的：把 FBO 覆盖率**读回成 PNG**（`glReadPixels`），和 CPU 侧的 mask buffer 逐像素比 —— 这样才能判断是「画歪了」还是「根本没画」。
- **仍未做**：遮罩正确性（下一轮要么把 FBO dump 出来看覆盖率，要么按 CPU 路径的 alpha 规则重写）、
  触摸反应走几何、首帧 1.8 s 的优化。
