# skinship 角色渲染（迭代留档）

> 由以下文档合并（原文见 git 历史）：
- 历史/skinship迭代日志.md
- 历史/skinship-官方引擎集成.md
- 历史/skinship审查报告.md
- 历史/skinship渲染现状.md
- 历史/归档_skinship六项验收_2026-11-09.md

> 合并日期 2026-11-29；总目录见 [../README.md](../README.md)。

## 来源：历史/skinship迭代日志.md

> ⚠️ **归档（2026-11-12 标注）**：10-31 ~ 11-01 的排查过程，记录的是 EX223 之前的旧行为。
> 现行结论见 [进度总览.md](进度总览.md) / [README.md](../README.md)。**不要按本文改代码。**

> 这份是**历史记录**：2026-10-31 ~ 11-01 之间，从「PNG 抽帧」到「几何 + GLES + 变量驱动」的完整排查过程。
> 当前状态请看 [skinship渲染现状.md](skinship.md)，设计说明看 [A方案-几何渲染与动感.md](E体系与早期方案.md)。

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
两处都在 `transplant/Android/third_party/eluna/crates/eluna/src/emote.rs`，见 `NOTES.md` 的改动表。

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


## 来源：历史/skinship-官方引擎集成.md

![房间内官方引擎渲染](../img/skinship/engine_in_room.png)

> 状态：**已落地并跑在平板上**（提交 `c1cc978`）。角色由**官方 E-mote 3.9 引擎（WebGL/wasm）**渲染，
> 房间背景仍是我们自己的 GL。eluna 预导出几何那条路保留为回退开关（`USE_WEBGL_CHARACTER=false`）。
>
> **2026-11-04 路线更新（现行）**：角色改为**原版 4 件**（driver / body / head / diff，各自转 `ems` spec），
> 由引擎自己做多部件装配；**默认不再用合并包**。脸/眼/嘴随头俯仰正常、待机轮换与 7 条 `フリック` 跟手都在平板跑通。
> 细节与命令见 §11；合并包已移出 APK（34.4 MB），源码仍在 `work/merge_full`，桌面 A/B 用 `?model=`。

---

## 1. 为什么换路线

| 需求 | eluna 预导出 | 官方引擎（本文） |
|---|---|---|
| 待机循环微动 | ✅（要逐帧导出 61 帧/姿势） | ✅ 引擎原生 |
| 眨眼 | ❌ 差分部件无 runtime，`face_eye_open` 写进去 UV 不变 | ✅ `eyeControl` 原生 |
| 物理（发丝/胸） | ❌ 需连续 tick 累积 | ✅ 原生 |
| 表情/口型 | ❌ | ✅ 原生（`face_talk`） |
| 姿态轮换 | ✅（5 套几何，38 MB） | ⚠️ 见 §6 已知问题 |
| 体积 | 26 MB 模型 + 38 MB 几何缓存 | 34 MB 单 PSB |

结论：预导出在"动力学"上有天花板，官方引擎一次到位。

---

## 2. 架构

```
MainActivity (Kotlin)
 ├─ GLSurfaceView  ── 房间背景 / UI（原有渲染器，不变）
 └─ WebView(透明)  ── 官方 E-mote 3.9（assets_eluna/webgl/）
       index.html ─ driver/FreeMoteDriver.js + driver/emoteplayer.js
                  └ data/merge_full.psb （四部件合并后的单模型，34,355,840 B）

资源加载：WebViewClient.shouldInterceptRequest
  https://appassets.local/<path>  →  assets/<path>
  （不能用 file://：页面 fetch 会被 CORS 拦死
   "Cross origin requests are only supported for protocol schemes: http, https…"）
```

关键代码：`MainActivity.showSkinWeb()`
- `setBackgroundColor(TRANSPARENT)` + 页面 `body{background:transparent}` → 看见背后 GL；
- `settings.cacheMode = LOAD_NO_CACHE` + `clearCache(true)` + URL 带 `&cb=<毫秒>`；
- 页面与 psb 都要带 `cb`，否则 WebView 会吃 34 MB 的贴图缓存，改了模型也看不到变化。

---

## 3. 模型合并（4 PSB → 1）

引擎**只接受单个 PSB**（同一份示例传两次也会 `abort`），而角色是四个零件包，必须合并。

脚本：`work/merge_full/build_merge.py`，产物 `work/merge_full/merge_full.psb`。

| 步骤 | 内容 |
|---|---|
| 1 | 以 **driver.json** 为基底（`metadata` 全在里面：timelineControl / eyeControl / variableList …） |
| 2 | 并入 `body.object.body_parts`、`all_parts.全体構造`、`head.head_parts / face_parts`、`diff.ex_parts_a` |
| 3 | 图集 **2048×4096 竖直拼**：body(0,0)、head(0,+1026)、diff(0,+3076)，间隔 2px |
| 4 | icon 重映射：表键 body 原样 / head 加 `h` / diff 加 `d`；**内联坐标**（`"503:1:342:311"`）按 `src` 分流 |
| 5 | **`blank` 的内联坐标也要按部件平移**（+1026 / +3076），否则遮罩会采到 body 的图案 |
| 6 | 美术修正（`EYE_ART_FIX`，见 §6）与 `h0111` 处理 |
| 编译 | `PsBuild.exe -p ems -v 3 -o merge_full.psb merge_full.json` |

### 三个必须记住的坑

1. **必须给 JSON 配同名 `.resx.json`**（`{"Resources":{"0":"merge_full/tex-texture.png"}}`）。
   缺了它 PsBuild 会把贴图写成空资源槽 → 模型能加载但**画面全黑**
   （`Resource validation failed for [tex-texture]. Loaded content size = 0`）。
2. **`h0111` 是一块不透明的土黄色"刘海阴影"**。原版靠 App 的「追加パーツ」开关隐藏，
   合并成单 PSB 后没那个开关 → 脸上盖一块硬边矩形。已在图集里把它涂成透明。
3. **左右眼图标名不同**：目L 的 shirome 是 `h0074..h0079`、mabuta `h0046..h0053`；
   目R 是 `h0080..h0085` / `h0054..h0061`。任何"只改左眼"的修复都会时灵时不灵。

---

## 4. 驱动协议（最容易踩的一段）

引擎**只在 `loadData()` 内部**才 `PlayTimeline`：

```js
// emoteplayer.js loadData()
if (this._mainTimelineLabel != "")
    EmotePlayer_PlayTimeline(id, this._mainTimelineLabel, PARALLEL);
for (let val of this._diffTimelineSlot)
    if (val != "") EmotePlayer_PlayTimeline(id, val, PARALLEL | DIFFERENCE);
```

所以**加载之后**再调 `playTimeline()` 会被静默忽略（探针显示 `playing=0`、`body_UD` 恒 0）。
正确写法（对应 PC 的 main=姿势 / diff=待机循环）：

```js
player._mainTimelineLabel = "好感度C待機ポーズ00";       // 姿势 = main
player._diffTimelineSlot[0] = "待機ループ02";            // 循环 = diff
player.promiseLoadDataFromURL("data/merge_full.psb?cb=" + Date.now())
```

### 页面参数

| 参数 | 含义 |
|---|---|
| `s` / `dx` / `dy` | 角色缩放与偏移（当前 `0.36 / 0 / -70`） |
| `tier` | 好感度档位 0/1/2 → `好感度C/B/A待機ポーズ0N` |
| `loop` | 1=叠加待机循环（默认 1），并**每 12–20 秒在 `待機ループ00/01/02` 之间轮换**（diff 槽位 0） |
| `rot` | 1=每 5–9 秒轮换待机姿势（**默认 0**：`fadeInTimeline` 不生效、`stop+play` 丢脸，见 §6.2） |
| `blink` | 1=程序驱动眨眼（默认 0=引擎 auto-blink） |

---

## 5. 实测数据（平板：华为 设备A）

![三档好感度的待机姿势：上=悪い(C)、中=普通(B)、下=良い(A)](../img/skinship/engine_tiers.png)

| 项 | 数值 |
|---|---|
| 引擎帧率 | rAF 稳定 **60 fps**（`RAF 60/120/180…` 每秒 60 条） |
| 待机循环微动 | 相邻抓帧差 **1.0–1.8 %**（变化区域覆盖整个角色） |
| 眨眼 | 变化只在眼睑区域（如 `x 959..1042 / y 203..226`） |
| 三分之一档姿势 | C 低头冷淡 / B 正面 / A 歪头抬手 |
| wasm 堆 | 512 MB 可载入 34 MB 模型；1 GB 同样（逐像素相同） |
| APK 体积 | +34 MB（模型） |

**长跑（2026-11-03，连续 11 min，`--ei skinship 1`）**

| 项 | 结果 |
|---|---|
| 帧率 | 1722 条 `frame:`，首条 `avg=14ms`，末条（11 min 后）`avg=16ms p95=18ms max=37ms over32=1` |
| 应用 PSS | 245 → 242 → 258 → 246 → 243 MB（10 次采样，来回摆，无单调上升） |
| WebView 渲染进程 | 157 → 186 MB（前 4 min +29 MB，之后 178–186 平台期） |
| 画面是否还在动 | 第 1 min、第 9 min 各连拍 8 张，**相邻帧差 1.3–2.7 %**（呼吸/眨眼/发丝仍在跑） |
| 异常 | logcat 无 FATAL / ANR；只有 `W/PMEmote: asset miss: favicon.ico` |

采样办法：`adb shell dumpsys meminfo` + `screencap` 每 60 s 一次，结果落在 `work/_longrun/`
（`mem_N.txt` / `s_N.png` / `b_2_*.png` / `b_9_*.png` / `logcat.txt`）。

**最终构建复测（2026-11-03，7 min，三循环轮换 + 眨眼修复 + 触摸笑颜）**：每 45 s 采一次样、每次采样前点一下角色 ——
8 次触摸 8 次播完、24 次循环轮换；PSS 249→262→248 MB、WebView 174→184 MB；8 张整屏截图脸部虹膜 2238–2586（无空白脸）、
相邻差 0.6–2.8 %；1081 条 `frame:` 全 16 ms、无 FATAL/ANR。

**换模型后复测（2026-11-03，6 min，眨眼修复版 `70C8E8F6…`）**：应用 PSS 240 → 238 MB、WebView 174 → 179 MB、
相邻截图差 1.7–2.6 %（仍在动）、1020 条 `frame:` 全部 `avg=16ms p95=18ms`、logcat 无 FATAL/ANR —— 换模型没有带来回归。

---

## 6. 已知问题与结论

### 6.1 眨眼瞬间"白眼球"（✅ 2026-11-03 已修，改模型不动代码）

**现象（改前）**：桌面工装 `work/rt1/eyeanim.html` 每 30–40 ms 抓脸，一次眨眼有 **3 帧**白条：
`f006 eye=4.15 white=12225 red=70`、`f039 4.14/12225/70`、`f056 4.92/12308/25`；对照正常睁眼 `12053/351`、闭眼 `11900/0`。
白像素比睁眼还多 170–255、虹膜只剩几十像素 —— 画面上是"眼白满铺、瞳孔缩成一条"。

**根因（实测排除法）**：
1. 虹膜（`瞳L/瞳R`，type=3）是被 `白目L_le/shirome` 的 **stencil 遮罩**裁出来的；
2. 虹膜随 `face_eye_open` 从 t=10 起就在缩小，而白目 `h0074` 要到 t=15 才换 `h0075`、t=20 才整层隐藏；
3. **白目 `h0074` 是满铺的**，所以虹膜缩小时露出的是白 —— 不是 `h0075` 画的白；
4. 眼睑 `mabuta` 的 `h0046..h0053` 全是**纯黑线稿**（实测 meanRGB=(0,0,0)、不透明像素 270–390），从来不遮白目。
   推论：把 `h0075/h0081` 重画成肤色（实测逐像素无变化）、或只删 t=15 那帧（峰值 12308→12266）都不可能修好。

**修法（`work/merge_full/build_merge.py` §4b，默认开）**：
- ① 把 `shirome` 的 `h0075/h0081` 关键帧**清空内容**（保留 t=15 这个时间点）⇒ 白目从 t=15 起不画、t=20 整层隐藏；
- ② `mabuta` 在 t=15/19 的关键帧换成闭眼睫毛（目L `h0049` / 目R `h0057`）⇒ 眼睑在闭眼段接得上。
- 开关：`EYE_FIX_BLINK=2`（默认，两处都做）/ `=1`（旧实验，只做 ①，实测无效）/ `=0`（关）。

**验收（可复跑）**：
```powershell
cd work\merge_full
python build_merge.py            # [eye-fix] mode=2 hid 2 sclera keyframe(s), closed 4 lid keyframe(s)
work\freemote\x\PsBuild.exe -p ems -v 3 -o merge_full.psb merge_full.json
# 与已发布的 assets_eluna/webgl/data/merge_full.psb 逐字节相同：MD5 D4EAF3EFBC40A83B0A79B63C9F863889
cd ..\rt1; node eyeanim.mjs 'http://127.0.0.1:8766/eyeanim.html?f=merge_full.psb&n=90&every=30' out 60000
```

**实测（最终版：白目提前到 t=13）**：90 帧 30 ms 连拍里白条帧 **3 → 0**，最大白像素 12308 → 12112（睁眼基线 12053）；
眨眼序列变成 睁眼 → 半闭（有虹膜）→ **闭眼（肤色+睫毛线）** → 睁眼，平板上 `web: loaded`、`frame: avg=15ms p95=18ms` 不变。

**为什么 A 档必须用 t=13**：`好感度A待機ポーズ00` 这个姿势把眼睛停在 `face_eye_open≈4.5`（B 档 2、C 档 0），
t=15 版本在这个值上留一条白条 —— 平板/桌面都表现为"**眼睛像往下移了**、上眼睑一大块白"；
把白目提前到 13 后，A 档变成**闭眼带笑+腮红**（`work/_A3.png`：t=15 白条 / t=13 闭眼 / t=15+睫毛 白条），
C 档仍是睁眼、B 档不变（`work/_archive/probes/_c13_sheet.png` 里 10 张：睁眼 7 张、干净闭眼 3 张）。

**仍开放**：`表情_微笑み` 这类把眼睛压到 t≈4 的表情仍会画成白眼球（那是另一条状态，不在眨眼路径上），
所以**表情手势暂不接进房间**；真要接，得先把表情用到的眼部状态一起按上面的思路处理。

### 6.1b 渲染分辨率：以前是 1000×600 放大到 2000×1200（2026-11-03 已改）

- **症状**：呆毛/发丝边缘发糊、动起来像在抖；身体形变看着「不自然」。
- **根因**：页面 canvas 按 CSS px 建（1000×600），WebView 再把它放大到 2000×1200 显示 ⇒ 实际渲染分辨率只有屏幕的一半。
- **修法**：`index.html` 改成按设备像素比建画布（`canvas=2000x1200`，CSS 尺寸仍 1000×600），
  对外坐标（`bounds()` / `setFrame()` / `touch()`）统一除以 `PAGE_DPR`，原生侧接口不变。参数 `?hidpi=0/1/1.5` 可回退或折中。
- **实测（平板，同一姿势）**：

| 配置 | 页面 fps | 应用 PSS | 脸部锐度 | 呆毛锐度 |
|---|---|---|---|---|
| 1000×600（旧） | 58.2–58.6 | 243 MB | 13.01 | 14.58 |
| 1500×900（1.5×） | 59.0 | 287 MB | 15.41 | 18.86 |
| **2000×1200（1×，现默认）** | **57.7–59.0** | 330 MB | **20.13** | **26.82** |
| 2000×1200 + mesh=2 | 42.3–46.8 | 359 MB | — | — |

（锐度 = 灰度图横向+纵向平均梯度；`mesh=2` 把顶点数翻四倍，实测掉 12 fps，所以网格细分保持 1。）

### 6.1c 为什么「和 PC 版不一样」：数据里根本没有 physics 段

- 引擎是同一套官方 E-mote 3.9（wasm），差别在**喂进去的数据**：
  - 我们跑的是 `merge_full.psb`（四个部件合并、图集重排过），不是原包的 PSB；
  - 在 `body.psb` / `head.psb` / `diff.psb` / `merge_full.psb` 里都**搜不到** `physics` / `wind` / `physicsSetting` 这些键，
    `metadata` 里也没有 `physicsControl` ⇒ 这套数据本身就没有物理；PC 版的「发丝跟着动」也是关键帧动画 + `SetOuterForce` 的风效果，
    不是布料模拟。
- 所以现在能改的是**分辨率**（已改）与**网格细分**（代价 12 fps，没开）；再往上就不是页面能决定的了。
- 另：`rot` 仍为 0，`待機ポーズ01..04` 是低头/转头姿势（脸会被头发挡住），姿势轮换这条暂时不可用（§6.2）。
### 6.2 运行时换姿势：`fadeInTimeline` 不生效、`stop+play` 必丢脸（`rot` 回退为 0）

**三种做法（都实测过）**

**先纠正上一轮的结论**：`fadeInTimeline` **不会真的把新姿势放起来**。桌面实测（`work/rt1/_fade2.html`）：
`fadeInTimeline(P1,400)` 之后 `isTimelinePlaying(P1)` 仍是 **0**，画面与 P0 逐帧一致；`getTimelineBlendRatio` 返回的其实是
`GetTimelineTotalFrameCount`（=48，不是 0..1 的比例）。⇒ 上一轮"10 分钟 83 次换姿势 0 次丢脸"量的是**什么都没发生**。
`fadeOutTimeline` 倒是有副作用（会把正在播的主时间线淡出），所以那版 `rot=1` 反而可能把基础姿势弄丢。

| 做法 | 桌面 | 平板 |
|---|---|---|
| `stopTimeline("")` + `playTimeline(label)` | **必丢**：换完只剩头发+嘴，脸部 ROI 灰度 std 90.7 → 66 | — |
| `fadeInTimeline` 新 + `fadeOutTimeline` 旧（上一轮用的） | 新姿势**没起来**（`isTimelinePlaying`=0，画面不变） | 同样不生效 |
| 直接以目标姿势当 `_mainTimelineLabel` 加载 | 生效，但 `好感度C待機ポーズ01/02/03` 渲染出来**整张脸是空的**（头发盖住，`_ps4_01..03`） | — |

**结论**：这批 `待機ポーズ01..04` 在合并模型里就是**没有脸**的时间线（只有 00 有脸），所以"轮换姿势"这条路当前**不可用**；
`rot` 已回退成 **0**（`index.html` 里 `playPose` 保留但不再调用）。要真做姿势轮换，得先查清这几条时间线为什么缺 face_parts ——
大概率是合并时只并入了一份 `face_parts`，而 01..04 引用的是另一套。

> **2026-11-04 复测更正（重要）**：把姿势 01/02 的脸部放大 3× 后，**颊红仍在、眼/嘴不见** ⇒ 不是"没有 face_parts"。
> 真因是 **`face_parts`（眼/嘴）不随 `head_UD` 俯仰走**（头部件如颊红正常）。桌面实验把 `■表情セット` 挂进
> 头部网格（`輪郭_le/UD/LR`）再重打包，**无改善** ⇒ 不是简单挂接，属合并模型的 graft/对象变换问题。
> 因此：① 姿势轮换仍默认关（`rot=0`）；② 跟手フリック的**头部俯仰权重夹到 ±0.2**（水平/身体不夹），
> 否则大角度下眼/嘴会掉出脸；③ 真修法在模型侧（`face_parts` ↔ `head_parts` 的 graft），页面解决不了。

**量化工具（页面内置，默认关）**：`index.html?diag=1` 每 120 ms 统计脸部区域深色线稿像素（正常 ≈ 3976–4031，整脸丢失 ≈ 1755），
低于基线 50% 打 `FACE LOST`；换姿势时打 `pose in/out … t=<ms>`。这轮靠它在真机上区分了"真丢脸"和"没换"。

**现状**：`rot=0`（固定姿势 00，靠三档各不同姿势体现差异），`loop` 每 12–20 秒换 `待機ループ00/01/02`（diff 槽位，真实生效）。
历史坑：页面里 `setTimeout(nextPose, …)` 曾被写了两遍，导致 rot=0 也在轮换（`c1cc978` 修掉）。
---

### 6.3 触摸被 WebView 吃掉（2026-11-03 实测，当日已修）

- **现象**：房间里的 R/L、换装 15 格、摸角色**全部无响应**；点 R（屏 1531,479）后 logcat 里**没有** `skinship tap` 行
  —— 事件根本没到 `tapAt()`。现状：**房间内只能靠系统返回键退出**。
- **根因**：`MainActivity.kt:3481` 用 `addView(w, MATCH_PARENT)` 把 WebView 放在最上层；触摸从最上层开始派发，
  WebView 的 `onTouchEvent` 返回 true ⇒ 下面 GLSurfaceView 的 `OnTouchListener`（`MainActivity.kt:235-339`）永远收不到。
  页面本身也没有 touch 处理（`webgl/index.html` 全文无事件监听），所以不是"页面在转交"。
- **附带**：即使事件到了 GL，web 模式下 `skinshipCharRect()` 也返回 null（`StageRenderer.kt:5892`，此时 `skinIdle`/`skinGeoFrames` 都空）⇒ 摸角色仍判不中。
- **结论**：不要缩窗口（换装格 stage x 500..770 会被盖；改窗口尺寸要重载 34 MB 模型）。给 WebView 挂 `OnTouchListener` 把事件转给 GL，
  角色区再 `evaluateJavascript("__native.touch(...)")` 交给页面。
- **修复（当日）**：`w.setOnTouchListener { _, e -> view.dispatchTouchEvent(e); true }`；页面新增
  `__native.bounds()` / `__native.touch(x,y)`；合并模型没有 `charaProfile`（`bounds=null`），改用**可见画布 alpha 包围盒**兜底。
  平板实测：`tap 734,213 → costume`、`519,149 → uniform:1`、`95,223 → skinship`（L）、`480,272 → miss` 后
  `koukando 0→1` + `touch character → arm` + 页面 `native touch 500.0,300.0`。
  顺带用 `__native.setFrame(0.36,-101.6,-70)` 补了换装模式的人物左移（PC `kickEmtMove(1)` 的 -130×0.75 舞台 px）。
  仍开放：包围盒只在进房扫一次，换姿势/换档不自动更新（靠 0.10..0.90 命中带宽兜住）。

**6.3b 触摸反应（2026-11-03 补）**：页面 `__native.touch()` 现在会播一条**表情差分时间线** ——
`表情_笑顔`（`playTimeline(label, PARALLEL|DIFFERENCE)`），1.2 s 后 `stopTimeline` 并**补一条 `表情_通常` 复位**
（只 stop 不复位的话变量会留在笑脸上，实测 2.7 s 后仍闭眼）。平板实测：`tap 1000,300 → native touch 500.0,150.0`
→ `touch react -> 表情_笑顔` → 1.2 s 后 `touch react end` → 约 2 s 内回到常态；连点 8 次（每次间隔 2.5 s）逐次截图全部复位正常。

**为什么不用 うなずき / びっくり / 首ぶんぶん**：桌面 `_gesture.html` 逐个试过 —— うなずき 与 首ぶんぶん 会把头顶低/转到**整张脸被头发挡住**
（平板截图 `work/_tr/`、`work/_tr2/` 里各有一帧脸没了），びっくり（小） 也偏大；只有 `表情_笑顔` 是闭眼微笑、脸完整，
而且不动机位。`表情_照れ` / `表情_微笑み` 会白眼球（§6.1 的 -10 状态），不进池子。

## 7. 复现 / 构建

```powershell
# 1) 重新生成合并模型（可选）
cd work\merge_full
python build_merge.py
work\freemote\x\PsBuild.exe -p ems -v 3 -o merge_full.psb merge_full.json

# 2) 拷进 assets
copy merge_full.psb ..\..\transplant\Android\assets_eluna\webgl\data\merge_full.psb

# 3) 构建 / 安装 / 进房间
cd transplant\Android\src
.\gradlew.bat assembleDebug -Plite=1
adb install -r -t app\build\outputs\apk\debug\app-debug.apk
adb shell am force-stop com.plamemo.player
adb shell am start -n com.plamemo.player/.MainActivity --ei skinship 1 --ei like 0
```

桌面调试链路（不需要平板）：

```powershell
python -m http.server 8766 --directory work/rt1
node work\rt1\cdp.mjs "http://127.0.0.1:8766/m6.html?eye=5" out.png 12000
# m6.html：加载 data/merge_full.psb 并 setVariable('face_eye_open', eye)
# m7.html：可换文件（?f=head.psb），用于原版对照
```

---

## 8. 文件清单

| 文件 | 作用 |
|---|---|
| `transplant/Android/assets_eluna/webgl/index.html` | 加载/驱动页（tier / loop / rot / blink / 缓存穿透） |
| `transplant/Android/assets_eluna/webgl/driver/*.js` | 官方 E-mote 3.9 引擎（wasm 封装） |
| `transplant/Android/assets_eluna/webgl/data/ems4/{driver,body,head,diff}_ems.psb` | **原版 4 件**（spec 已转 ems；body/head/diff 的 `timelineControl` 补到根的 239 条） |
| `transplant/Android/assets_eluna/webgl/data/merge_full.psb` | 合并后的单模型（34 MB，**A/B 回退**，默认不再用） |
| `MainActivity.kt :: showSkinWeb()` | 透明 WebView + 资源拦截 + URL 参数 |
| `work/merge_full/build_merge.py` | 四部件合并脚本（图集/icon/美术修正） |
| `work/merge_full/REPORT*.md` | 合并、脸部修复、眨眼排查的原始记录 |
| `work/rt1/*.html` + `cdp.mjs` | 桌面无头验证工装 |

---

## 9. 下一步

1. ~~眨眼美术修正~~ ✅ §6.1（合并包 t=13；**4 件路线用原数据 + 引擎 auto-blink，不需要这个补丁**）；
2. **姿势轮换** ✅ **2026-11-04 原版 4 件路线跑通**：5 姿势不重复袋 + 5/7/9 s，平板 `pose -> 1/2`，脸正常；
   合并包仍 `rot=0`（其 face_parts 不随头俯仰，见 §6.2 更正）；
3. **触摸跟手** ✅ **2026-11-04**：7 条フリック × PC `tchMulList` 倍率，原生 `pointer` 透传；平板竖直满权重脸正常；
4. **真实换装** ✅ **aa/ab 已打通（2026-11-04）**：共用 driver + 按套 body/head/diff，换套 2–5 s；其余 13 套未打包，见 [下一阶段施工计划.md](施工计划合集.md) P0-1；
5. **口型/台词** ⬜ 语音按 `face_talk` 帧表写入（PC `override.nut:14079/14099`）；
6. **瘦身** 🟡 原版 4 件 **28.4 MB**（合并包 34.4 MB）；按套换装时只带当前套。

---

## 10. 重要更正：角色是 **4 个 PSB**（合并包已含时间线根，见下）

> 详见 [`E-mote多部件组装与原生参照.md`](E体系与早期方案.md)（脚本行号、文件路径、三条路线实测全在里面）。

- 游戏实际加载顺序（`override.nut:12304 createEmtObj`）：
  `pm_emt_isl_timeline_タイムラインのみ.psb` **+** `pm_emt_isl_aa_体のみ` **+** `..._頭のみ` **+** `..._頭部差分aのみ`，用 `:` 连接后交给 `loadImage({storage, options:{timeline}})`。
- ~~**我们此前只合并了 body/head/diff 三件**，缺的正是第一件（468 KB，在 `work\_e0\info\motion\`）。三件单独喂原生引擎渲染结果是 **0 像素**。~~
  **2026-11-04 更正**：三件出 0 像素只说明**原生多文件装配必须有根**；合并包 `merge_full` 以 `driver.json` 为基底，
  而它与根包 JSON **逐字节相同**（SHA256 `E2EA…DC94`，2,276,421 B）⇒ **合并包已经含根**，不需要补。
- ~~合并包里的 `好感度X待機ポーズNN`（19 条）是**自造**的……~~
  **2026-11-04 更正**：这 19 条就在根包里（`timelineControl` 共 239 条），A00/B00/C00 的 `face_eye_open`=4.5/2/0
  是原值；`config/skinship_param.psb` 的 `StandbyTimeline` 只是**运行时选择**用哪一条。
  A 档白条仍按 §6.1 处理，与"自造"无关。
- 权威参数：`ZoomDef 0.70`、`MeshDivRatio 0.5`、`StartOffset(-130,224)`；模型 `screenSize=800×1080`。
- 三条路线结论：**原生 SDK 3.9.7p3 ✅** / **eluna ⚠️**（能解析原版、含 physics=8，多件合成缺 graft）/ **wasm 3.9 ✅（2026-11-04 更正）**：4 件各自 `PsBuild -p ems` + `timelineControl` 按 label 并集后直载跑通（§11）。

---

## 11. 现行：原版 4 件直载（2026-11-04，替代合并包）

| 步骤 | 做法 / 证据 |
|---|---|
| 1. 转 spec | 每件 `PsbDecompile -t Motion` → `PsBuild -p ems -v 3`；输出 spec=`ems`（label 仍是 `template`，引擎可加载） |
| 2. 补 timeline | 多文件玩家默认只注册 115 main + 72 diff；把根的 **239 条 `timelineControl`** 同步到 body/head/diff 的 `metadata.timelineControl` 再编译 ⇒ **150 main + 89 diff = 239** |
| 3. 加载 | 页面 `?parts=ems4/driver_ems.psb,ems4/body_ems.psb,ems4/head_ems.psb,ems4/diff_ems.psb`（`promiseLoadDataFromURL([4 个])`），引擎自己装配 |
| 4. 结果 | 平板 `timelines main=150 diff=89`；`pose -> 1/2` 轮换；7 条 `フリック` `playing 1`；竖直满权重俯仰**脸完整**（3× 放大对照） |
| 5. 体积 | 打包 **7 套**：aa 4 件 28.4 + ab 18.5 + ac 18.6 + af 15.3 + ag 19.5 + ai 15.3 + ao 27.9 ≈ **135.9 MB**（`assets/webgl` 137 MB）。eluna 几何 29 MB 已删（只留 3 张背景 3.9 MB）；合并包已移出 |
| 6. 真实换装 | **7 套已打通**（aa/ab/ac/af/ag/ai/ao）：页面 `__dyn.suit(code)` 运行时 reload（`loadData` 重放 main/diff，保留 pose/scale/coord）；原生 `PACKAGED_SUITS` 命中才换，其余打「未打包」；换套 1–5 s + loading 遮罩。平板实测：ab 夏制服、af ワンピース、ag 浴衣；点击角色仍在（`native touch`） |
| 7. 时间线并集 | 三件的 `timelineControl` 不再整表覆盖成根的 239 条，而是**按 label 并集**：保留 aa 的 187 / ab 的 59 条自有条目，只追加根独有的 52 条（姿势/フリック/sample）⇒ 保住 `表情_強気` 的 `face_eye_UD/LR`、`わくわく` 的 loop 0–80 |
| 8. 命中/坐标 | CSS→屏幕用 `displayMetrics.density`（不再用页面 dpr）；`setFrame` 后清 bounds 缓存并重扫；包围盒轮询放宽到 60 s、复用分支也重扫。平板：换装模式 open 后 `stage` 从 324 移到 221，suit 后 226 |
| 8b. R/L 缓动 | PC 时序：面板 show 26 / hide 21 帧 → 等 16 帧 → 人物+背景 40 帧 easeOutSin。原生 `skinPanT0=+267ms`；页面 `setFrame(...,650ms)` 延迟 267ms 缓动。截图 r1→r4 / l1→l3 可见人物和背景逐帧移动，不再瞬移 |
| 8c. 缩放 | 双指 `ScaleGestureDetector` → 页面 `__dyn.zoom(scaleFactor)`；范围 **0.72..1.53**（PC ZoomMin 0.505 / ZoomMax 1.07 相对 ZoomDef 0.70）；缩放后重扫包围盒；单指才进 フリック。CDP 实测 1.3→scale 0.936、10→1.53、0.01→0.72 |
| 8d. 换装帘子 | 原版 `pm_skinship` 的 `curtain`（`tex#001` 左上 800×508 蓝色渐变+剪影）做成页面 `#curtain`：`changeSuit` 先 `translateY(0)` 0.5s 盖住 → 换模型 → 停 0.9s → `translateY(-102%)` 0.55s 拉开。PC 是 `show` 20 帧 / `hide` 21 帧 |
| 8e. 触摸气泡 | PC `fukidashi`（override.nut:12551-12627）：按好感度 bad/normal/good × 命中部位选 `{text,voice,vfrm}`；页面白色气泡 `#fuki`（带尾巴）+ `playVoice`。**EX91**：逐字显示；`@m→mien / @d→diff / @o→old`（`basicpicture.nut:1923` main flags1 / diff flags3+blend1）；`skinship_mouth[voice]` 逐帧 `face_talk` 口型。平板实测 `pmar_003` 5.1s，嘴型开/闭可见 |
| 8f. 抽选/8 区/滑动 | PC `lotReaction` 12184：`tbl_cmn` common / `tbl_sp` special / normal 三路；tap offset0、tier0 swipe 2、tier1/2 swipe 3。**EX92**：special 7 套（实测 `pmd_001`）；8 区近似（头/左臂/右臂/身体/腿，矩形分带）；>40 舞台 px 判 swipe（实测 `pmab_004`） |
| 8g. BGM/昼夜 | PC `bgmList`：mode0 `pm_bgm021`、mode2 `pm_bgm027`；`loadEmtBgData` 7–18 点 noon 否则夜。**EX92**：进房 `pm_bgm027`（`bgm start ... ch=2`）、R `pm_bgm021`、退房恢复标题；20 点实测夜背景（全量包；瘦包无 sound 包） |
| 8h. 光标/滑动特效 | PC `touch_cursor`/`updateTchCur` + `swipe_effect`/`motSwEff`。**EX93**：页面 DOM 白圈跟随 + 蓝色拖尾线（近似；GL 会被 WebView 角色盖住）。实测 down/move 截图有圈/线，up 后隐藏 |
| 8i. 关闭按钮 | PC `pollingExitButton` + `close_button/on`。**EX113**：默认隐藏；按住**左下角**才显示（X 固定 `86,452`，PC `setCoord(-388,180)`）；X 只按 `batsu_button` bbox 对齐，`setsumei` 文字出现不再推 X；进度由页面 SVG **细线弧**（2px 白线 + 深色描边，圆心 X 86,452）从正上方顺时针走 1.72s，1.8s 后退出；松手立即隐藏。GL 只画 `batsu_button/setsumei`，不画数据 `ringmr` |
| 8j. 衣装计数 | PC `getUniformNo` 的 0→15 滚数 + `setCosCtVar("number")`。**EX95**：数字层图标是 0040–0055（0..5 滚数），变量接不进嵌套实例；改为按图标过滤掉数据数字层，按同包围盒自绘 **15**（allSeen；深灰字）。实测面板「獲得衣装数 15」 |
| 8l. 相机（B） | **EX98/EX100**：背景/角色共用 `skinCamScale` + `skinCamDy`；页面 `CAM_Y` + `__dyn.camera`；**双指** pinch/拖平移相机，UI 不参与；单指拖背景已在 EX100 删除（会吞滑动）。zoom clamp 0.92–1.53（背景 1.09× 防黑边），dy 按背景溢出量 clamp；`pm_skinship_bg` fallback 用 `shiftSkinParts`/`k2/dy2` 套同一矩阵 |
| 8m. 15 套衣服 | **EX99**：源 `work/_archive/probes/_e0/info/motion/pm_emt_isl_<suit>_*_のみ.psb.m`；补转 ad/ae/ah/aj/ak/al/am/an，`PACKAGED_SUITS` = aa..ao 全 15；APK 内 42 个带前缀 + aa 基础 3 个模型；实测 `suit -> ad` |
| 8n. 好感度三档 | **EX113**：左上角三张数据脸 `icon_warui/hutsuu/yoi`；B/A 按 `isla>=8/21` 解锁，未解锁 0.35 alpha；点脸 `tier:N` 切换，不再自绘 C/B/A |
| 8k. 帘子 SE | PC `sysse.play("curtain")` 在 changeCostume case3（帘子 hide）。**EX97（PSV）**：PSV `syssearc` 是 **VAGp / HE-VAG ADPCM**，用 `_ex51/psv_sysse2wav.py` 的 `decode_hevag()` 解 4 条 PSV WAV（cursor 4,916 / ok 36,388 / cancel 12,196 / curtain 75,812，48 kHz mono PCM16）；页面 hide 前 `console.log("curtain:se")`，native `onConsoleMessage` 调 `extraSe("curtain")`。实测 `se: curtain 48000Hz/1ch @page curtain hide`、`se: cancel 48000Hz/1ch @skinship close decide`；APK 内 4 个 wav + 4 个 vag 都在 |
| 9. 验收 | `transplant/Android/tools/accept_skinship.ps1`：4 件加载 / 2000×1200 / 239 条 / 包围盒 / 姿势切换 / 无页面报错；debug 包已开 WebView 远程调试 |
| 10. 全量包 | **EX113** `pm-player-full-EX113.apk` **1,513,467,808 B**，MD5 `3F39B208B248730BA7F5A76F6C0354F9`（含 15/15 套 + 相机 B + 左下细线弧退出 + 三张数据脸好感度 + PSV sysse）。EX98 是相机首版（MD5 `5320C3…`）。含 movie 603.7 MB / voice 331 MB / sound 97.7 MB / webgl 约 270 MB；平板实测 ad 换装、滑动、退出、好感度切换 |

> 合并包仍可用 `?model=merge_full.psb`（`rot=0`、头部俯仰夹 0.2）做 A/B；默认已切 4 件。
> 这一步同时解释了 §6.2 的"缺脸"：不是缺 `face_parts`，是**合并包里 face_parts 不随 head_UD 俯仰**；4 件装配没有这个问题。


## 来源：历史/skinship审查报告.md

## 0. 结论先行（一句话）

**我们把 PC 里「一个 E-mote 播放器（4 个 psb 由引擎合成、只有一个 setCoord/setScale）」拆成了「3 个独立部件 + 手调像素常数」；
而这些常数又是在「变量表被清空（= 所有 parameterize 层取最小值）」的状态下标定的。
一旦驱动包把姿态变量灌进来，身体根节点 move_UD/move_LR/胴体回転中心 动了、头却不动 —— 头就整个脱开。
数据里本来写死了两处挂点：头 = 頭部全体変形(-183.6, -796.6, -6°)，diff = 首傾き設定(0, 348)。这两处都不该手填。**

同时第二条独立错误：**屏幕映射整体错**（缩放 0.44 应为 0.525；原点 (480,336) 应为「舞台中心 + 0.75×(coord + 0.7·model)」），
第三条：**背景用错了资源**（不是 960x544 的 pmbg0107aa，而是 1680x1196 的 ふれあい 大图按 1:1 取景）。

---

## 一、PC 原作的坐标链（问题 1）

### 1.1 模型层：所有部件共用同一张 800x1080 画布（**已证实**）

| psb | screenSize | 依据 |
|---|---|---|
| 体のみ | **800x1080**, origin(0,0) | `work/_archive/probes/_e0/json/pm_emt_isl_aa_体のみ.psb.m.json` → screenSize |
| 頭のみ | 800x1080 | `work/_archive/probes/_e0/tex_head/pm_emt_isl_aa_頭のみ.psb.m.json` |
| 頭部差分aのみ | 800x1080 | `work/_archive/probes/_e0/tex_diff/diff.json` |
| タイムラインのみ（master/driver） | 800x1080 | `work/_archive/probes/_e0/tlmaster/…json` |

⇒ 模型坐标 = psb 画布坐标，y 向下，原点在画布左上。**没有「每个部件自己的原点」这回事**。

### 1.2 合成层：PC 是「一个 player」，不是三个 picture（**已证实，关键**）

- `override.nut:10515-10519` `cosPsbPartList = ["体のみ","頭のみ","頭部差分aのみ"]`；
- `override.nut:12304-12314` `createEmtObj()` 把名字拼成
  `pm_emt_isl_timeline_タイムラインのみ.psb:pm_emt_isl_aa_体のみ.psb:pm_emt_isl_aa_頭のみ.psb:pm_emt_isl_aa_頭部差分aのみ.psb`，
  然后 **一次** `objEmt.loadImage({storage=_name,...})`（12319-12324）；
- 由于是一个 picture，全角色只有 **一次** `emt.setScale()`（12328）与 **一次** `_emt.setCoord()`（12513）。
- 官方头文件 `transplant/Android/iemote.h:75-76`：`CreatePlayer(emote_uint32_t emoteObjectNum, const emote_image_ptr_t* images, …)`
  —— 引擎层就是「多 psb 合成一个 player」，player 只有一对 `SetCoord/SetScale`（iemote.h:140-144）。

**部件挂在哪里，是写在数据里的**（这才是真值）：

| 挂点 | 宿主 psb | 位置（已实测） | 依据 |
|---|---|---|---|
| `頭部全体変形`（type=3, src=head_parts） | 体のみ | `pos=(-183.6,-796.6) xf=[0.995,0.105,-0.105,0.995]`（= 回転 **-6°**） | `e0probe layers body.psb` → `■全体レイアウト/move_UD/move_LR/□下半身配置_le/胴体回転中心/全身調整/頭部全体変形` |
| `頭部差分A`（type=3, src=ex_parts_a） | 頭のみ | head 空间 `(0,348)`（父层 首傾き設定） | head json 层级 `…/首傾き設定/頭部差分A`；`e0probe layers head.psb` → `…/首傾き設定/頭部変形基礎 pos=(0.0,348.0)` |
| `■輪郭`（脸） | 頭のみ | head 空间 `(-13.1,276.1)` | `e0probe layers head.psb` |
| `■首`（脖子） | 体のみ | `(-143.3,-431.8)` | `e0probe layers body.psb` |
| `頭部差分パーツA_le`（diff 自身根） | diff | diff 空间 `(0,-167)` | `e0probe layers diff.psb` |

（顺带纠正一个传播很广的误读：`-800` 不是「头相对身体的位移」，它是体のみ骨架里 `全身調整` 的 `coord=[0,-800,0]`
（`work/_archive/probes/_e0/json/…体のみ…json` → all_parts/全体構造）。合成后 `全身調整` 世界坐标 = (-183.6,-796.6)，
因为 (-800) 被 胴体回転中心 的 -6° 转过：(-800)·sin6° = -83.6，再加 move_LR 的 -100。手填的 -800 只是**碰巧**接近。）

### 1.3 屏幕层：三个数的真实作用（**已证实 + 已证实其误用**）

```
override.nut:10792-10843  initParams(): ZoomDef=[0.70,1.0]、StartOffsetX=[-130,-52]、StartOffsetY=[224,79.08]、MoveMin=[-392,-155]、MoveMax=[336,122]
override.nut:12503-12521  updateEmtPos(): coord = ( ofs.x , ofs.y*ofs.zoom )     ← 注意乘了 zoom
override.nut:12328        emt.setScale(listOfsBase[0].zoom = 0.70)
override.nut:12411-12418  pollingEmtMove(): 每帧 _emt.setScale(ofs.zoom); _bg.setZoom(ofs.zoom,ofs.zoom)
override.nut:10845-10849  if (mode==2) { listOfs[0].x = 0; listOfs[1].x = 0 }   ← skinship 里 x 恒为 0
```

- **`setScale(0.70)`**：作用在「合成后整个角色 picture」上，**唯一**的缩放。`StartOffsetY[0]=224` 必须落在 `[-392,336]` 里，`79.08` 落在 `[-155,122]` 里 —— 说明 ofs 是**模型单位**的位置量。
- **`setCoord(x,y)`**：上表 12508 的 `ofs.y*zoom` 说明它是「picture 的放置位移」，随 zoom 一起缩 —— 即 **stage = 基准点 + baseScale·(ofs + zoom·model)**。
- **`screenProj.setZoom(544/1280)`**：**是死代码，与 skinship 无关**。
  `override.nut:9248-9256`：`if (0) { this.screenProj.setZoom(544.0/1280.0); while(1){ wait(); } }`，
  所在函数属于**スケジュール（日程）画面的 PRE_RENDER 分支**（9201-9263），整段被 `if (0)` 关掉；
  `screenProj` 全部出现点只有 8014 / 8478 / 8954 / 9241-9250，全部在日程画面，skinship 一次都没碰。
  ⇒ **我们代码和 docs/E2b 里的「×544/1280」是拿死代码算出来的，必须删掉**（它让角色被多缩了 0.75 倍）。

### 1.4 实测的屏幕映射（用 PC 参考帧反解，**已证实**）

用 `docs/img/skinship/pc_reference.png`（窗口 964x591，客户端 960x544 @ (2,45)）反解：

- 角色缩放：领带在模型里 84x198，在 PC 帧里 44x104 → **1.905 模型单位/像素 ⇒ zoom_total = 0.525**（两个方向 1.91/1.90 一致）。
  0.525 = **0.70 × 0.75**（0.75 = 960/1280，也 ≈ 544/720），即 **player 的基准屏是 1280x720，再缩到 960x544**；motion/picture 层不做这步。
- 交叉验证（三处刚性特征，同一组常数）：领带质心、胸牌(±13px)、左右肩橙条(±3~6px)。
- 残差分析：我们的 no-driver 渲染与 PC 帧差 (dx≈+141, dy≈+34) 模型单位，
  而「move_LR 由 -100→0（+100） + 胴体回転中心 由 -6°→0（+44）」= **+144**，与实测 +141 吻合
  ⇒ 残差**正是「变量表空 ⇒ 所有 parameterize 层取最小值」造成的**，不是映射公式错。

**推荐公式（替换现在 (480,336,0.44) 三处常数）**：
```
stage = (480, 272) + 0.75 * ( coord + 0.70 * model )      coord = (0, ofs.y * 0.70)
     ⇒ zoom_total = 0.525 ； C(默认 ofs.y=224) = (480, 389.6)
```

---

## 二、背景到底怎么画（问题 2）

### 2.1 PC：一整张大图 + 取景框（**已证实，用户的两条提示都对**）

- `pm_skinship_bg(.noon).json`：`screenSize = 1280x720`，唯一图层 `main`，`coord=[80,-156,0]`，
  icon `pmbg0107naforふれあい[a]`：**1680x1196，pivot (840,600)**（`source.新規スクラップブック.icon`）。
- 资源确实在：`GUI/资源/motion/pm_skinship_bg.psb.m/新規スクラップブック-texture.png`（2048x2048），
  裁 (1,1,1681,1197) 即得 1680x1196 的 ふれあい 图（我裁出来了：`D:\rust\bg_icon_noon.png`）。
- 缩放：`ZoomDef[1] = 1.0`（背景不动缩放），亮度版选择在 `override.nut:10766-10769`（7:00–19:00 用 noon）。
- **实测**：把 PC 帧与 ふれあい 图做多尺度 NCC，三个独立小patch（蓝椅/盆栽/小桌）都在 **s=1.00** 出尖峰
  （NCC 0.940 / 0.958 / 0.992，中位数 0.05），且偏移一致：
  ```
图像素 (264..280, 468..484) ↔ 舞台 (0,0)   ⇒ 视窗 = 大图里的一块 960x544 的裁切，1:1
```
⇒ **PC 不是把 1280x720 铺满，而是把 1680x1196 的大图 1:1 摆在 1280x720 画布上（图心在画布 (80,-156)），
画布原点对齐舞台中心，于是舞台看到的是图里以 (280,484) 为左上的一块。**

**推荐实现**：`stage = image_px - (280, 484) + (0, ofs.y)`（见 1.3 的 coord）。

### 2.2 相机移动作用在谁身上（**已证实**）

```
override.nut:12436-12464 islaMoveKey(): 只改 _ofs.y（两个 listOfs 都改）；x 从不改
override.nut:10845-10849 skinship(mode2) 把 listOfs[0].x = listOfs[1].x = 0
override.nut:12503-12521 updateEmtPos(): 角色 y = ofs.y*0.70 ；背景 y = ofs.y*1.00
```
- **只有纵向平移**，范围：角色 ofs.y∈[-392,336]，背景 ofs.y∈[-155,122]（`MoveMin/MoveMax`）。
- 屏幕位移：角色 0.70·(728)=**±255 px**，背景 1.00·(277)=**±138 px** ⇒ 视差（角色动得比背景快），
  **不是「相机推着背景跑」，而是两张 picture 各自位移、增益不同**。
- 水平方向在 skinship 里没有（用户说的「上下左右」：左右只存在于 ADV 的 camerax/cameray 与日程画面；
  skinship 里「左右」的观感来自 `pollingTracking()` 播的 `前部フリック左右/上下/傾き` 时间线，override.nut:11972-11974，它只动头不动相机）。

### 2.3 我们现在画的是什么（**已证实，是错的**）

- `StageRenderer.kt:5425-5443 / 5610-5616`：`skinBgBmp` 来自 `assets_eluna/eluna/skinship_bg.png`，
  **960x544**，md5 `03ad909c32effc7aa0d49247edf29c04` —— 与 `GUI/资源/image/pmbg0107aa.psb.m/pmbg0107aa.png` **逐字节相同**，
  即**普通 ADV 背景**，不是 skinship 的 ふれあい 大图；
- 还额外 `bs=1.09` 放大 + 左移 3px（5612-5616）—— 用「放大一张小图」去凑「大图取景」，边界永远对不上（左边盆栽/马桶会露出来）。
- 结论：背景必须换成 **pm_skinship_bg(_noon) 的 1680x1196 纹理** + 1:1 + 取景原点 (280,484) + ofs.y 平移。

---

## 三、头部为什么不对（问题 3）

### 3.1 数据给的正确答案 vs 我们做的（**已证实**）

| | 数据真值 | 现在的代码 |
|---|---|---|
| body | 恒等（自己就是宿主骨架） | `fit: None` ✓ |
| head | **attach = `頭部全体変形`** = 平移(-183.6,-796.6) ∘ 旋转(-6°) | `fit=[1,1,-130,-800]`，attach=None ❌ |
| diff | **attach = `頭部全体変形` ∘ head 空间 +348** | `fit=[1,1,-130,-800]`，attach=None ❌ |

- `transplant/Android/eluna-jni/src/lib.rs:110-130`：body `fit:None`、head `fit:Some([1,1,-130,-800])`、diff 同样 —— 三处 `attach` 全是 `None`。
- `transplant/Android/eluna-jni/src/render.rs:667-710`：`attach` 整套机制**写好了但从未被调用**（`parts.iter().find_map(|p| p.attach.clone())` 永远 None）。
- `render.rs:723-733`：`fit` 用 `compose(fit, attach)` 合成 —— 即 fit **作用在 attach 之后**，语义是「屏幕空间平移」，对 diff 的 +348 是错的（还要先过 -6°）。

### 3.2 错在哪（按重要性）

1. **头完全跟着身体走这件事丢掉了**（最致命）。body 的根层是**参数化层**，由 master 时间线的变量驱动：
   ```
   体のみ/all_parts/全体構造: move_UD  parameterize=0  keyframes coord(0,-100)@t0 → (0,+100)@t60   （±100）
                            move_LR  parameterize=1  keyframes coord(-100,0)@t0 → (+100,0)@t60   （±100）
                            胴体回転中心 parameterize=2 angle -6@t0 → +6@t60                        （±6°）
   ```
   而 `MainActivity.kt:3122` `renderSet("idle", 10, "", "", "好感度B待機ポーズ00")` → JNI → `render.rs:577-604` 把这 60 个变量**同时**灌给 body 和 head。
   身体的根随之平移/旋转，**头的 -130/-800 是常数，不动** ⇒ 头脱开。位移量级：move_LR 100 + 旋转 44 ≈ **144 模型单位 = 76 屏幕像素(0.525)**，正是用户看到的「头整个跑掉」。
2. **横向差 53.6、少了 -6°**：手填 (-130,-800) 与真值 (-183.6,-796.6,-6°) 差 53.6 模型单位（≈28 px）+ 面部再被 -6° 转过 ≈25 模型单位（≈13 px）⇒ 合计 ≈40 px，且**脸是歪的**（头没跟身体一起倾）。
   对照实拍：现在 `x_fit`(手填) 渲染 vs `x_att`(attach) 渲染，脸中心从 (-143,-524) → (-167.8,-520.6)。
3. **diff 差了 348 模型单位（≈183 px）**：diff 该挂在 head 空间 `(0,348)`，我们按头的 -800 平移 ⇒ 落到 `-300..-33`（头顶上方），
   `e0probe parts` 日志实测 diff bbox `(-258,-1100.5)-(-2,-833.5)`（在头的 bbox 顶 -821 之上）
   ⇒ 现在脸上没有腮红/皮肤补片，而头顶上方飘着一个小色块（x_fit.png 顶部那点灰斑就是它）。`docs/E2b §七「白带消失、腮红出现」的结论站不住`。
4. **常数散落三份**：`skinshipCharRect()`(5545/5546/5547) 与 `drawSkinshipCharacter()`(5582/5583/5584) 各一份 `zoom=0.44f, cx=480f, cy=336f`（工作记录 267 已记一次同类事故）。
   只要两份不一致，命中框与画面就会互相骗人。
5. **attach 没进画布 union**（`render.rs:625-633`）：`bb` 只按 `fit` 变换，不按 attach。所以就算现在把 attach 打开，头也会被裁掉 —— 我实测 `x_att.png` 的头顶被切（canvas=1361x1477 origin=(-672.3,-519.2)，头顶在 -747）。

---

## 四、最小修复方案（问题 4，按优先级）

> 原则：**能不写常数就不写常数**。能让数据（挂点）决定的，绝不手调像素。

### P0（必须，改 3 处小地方就能让头对准）

**① `transplant/Android/eluna-jni/src/render.rs`：把 attach 算进画布 union（否则头被裁）**
`render.rs:625-633` 里，`let bb = match spec.fit {...}` 之后补一层：若有 attach，则用 attach 矩阵变换 bb 的四角取 min/max。
（attach 矩阵在 667-710 已经算好，只是算在 union 之后 —— 把 attach 解析提前到 bbox 循环之前即可。）

**② `render.rs:723-733`：把 fit 改成「作用在 attach 之前」**
`compose(fit, attach)` → `compose(attach, fit)`（即 attach∘fit）。这样 `fit` 变成**部件自身空间里的预位移**，diff 的 +348 才是对的。

**③ `transplant/Android/eluna-jni/src/lib.rs:110-130`：改成数据挂点**
```rust
body: attach=None,            fit=None
head: attach=Some("頭部全体変形"), fit=None
diff: attach=Some("頭部全体変形"), fit=Some([1.0,1.0,0.0,348.0])   // head 空间 首傾き設定
```
验收：`e0probe parts out.png 1.0 body.psb body_tex.png "head.psb#頭部全体変形" head_tex.png "diff.psb#頭部全体変形%1,1,0,348" diff_tex.png`
→ 日志 `attach '頭部全体変形' -> pos=(-183.6,-796.6) xf=[0.995,0.105,-0.105,0.995]`，
且 canvas 顶边 ≤ -810（头不再被裁），肉眼：下巴压在领口、脸不歪、腮红在脸上而不是头顶。

### P1（屏幕映射：让整体位置/大小对）

**④ 统一成一份常数 + 用 PC 公式**（`StageRenderer.kt` 的 `skinshipCharRect()` 与 `drawSkinshipCharacter()` 共用）
```kotlin
// PC: override.nut:12328/12503  —— zoom_total = 0.70 * 0.75 = 0.525
private const val SKIN_ZOOM = 0.525f
// stage = (480,272) + 0.75*(coord + 0.70*model) ; coord=(0, ofs.y*0.70); 默认 ofs.y=224
private const val SKIN_CX = 480f
private const val SKIN_CY = 389.6f
// 画: dstX = SKIN_CX + meta[0]*SKIN_ZOOM ; dstY = SKIN_CY + meta[1]*SKIN_ZOOM ; 宽高 = mw/h*SKIN_ZOOM
```
验收：与 `docs/img/skinship/pc_reference.png` 并排，领带长宽 = 44x104 px（±2），胸牌/肩条同位。

**⑤ 删掉「×544/1280」的一切痕迹**（代码注释 `StageRenderer.kt:5578`、`docs/E2b_skinship接入.md:44`、`docs/E2_软件光栅与拼装.md` 里的 `-130,-800` 说明）
并在文档里写死：`override.nut:9248-9256` 是 `if(0)` 死代码、属于日程画面。

### P2（背景与视差）

**⑥ 换资源 + 1:1 取景**：从 `GUI/资源/motion/pm_skinship_bg(_noon).psb.m/新規スクラップブック-texture.png` 裁 `(1,1,1681,1197)` 得 1680x1196；
按 `override.nut:10766-10769` 选 noon/night；绘制 `stage = image_px - (280,484) + (0, ofs.y)`，去掉 1.09 放大。
验收：与 PC 帧比对，左边盆栽被切、马桶不可见、窗框竖线位置一致（NCC ≥ 0.9）。
（若不想立刻改渲染，最小降级：至少把 `bs` 从 1.09 改成 1.0 并去掉 -3 偏移。）

**⑦ 实现纵向视差平移**：`ofs.y` 随按键/边缘光标 ±`KeyMoveStep`（角色 5.0/帧、背景 1.9/帧，`skinship_param.psb.m.json`），
钳到 `MoveMin/MoveMax`；角色 y 偏移 `0.525*ofs.y`、背景 `1.0*ofs.y`（`override.nut:12436-12464 / 12503-12521`）。
验收：按住「上」到边界，角色上移 0.525*336=176 px、背景上移 122 px，画面不露底。

### P3（可选，但建议一起）

**⑧ 让变量状态一致（根治「常数只在某个姿势下成立」）**
现在 `render.rs:492-498` **故意传空变量表**（注释说 default_value 会把头拉歪）⇒ 所有 parameterize 层取 t=0 最小值（move=(-100,-100)、angle=-6°，
`e0probe layers` 实测 `move_UD pos=(0,-100)` / `move_LR pos=(-100,-100)`）。这与 PC 的中性状态不同，也是我测出的 (dx≈+141) 残差的来源。
做法：给 schema 灌 **显式中性值**（body_LR/body_UD/head_LR/head_UD/head_slant = 0，其余按 master 的 default），
再重跑 ④ 的标定（此时 C 应回到 (480, 389.6)）。验收：同一驱动时间线下，A/B/C 三档姿势里头的世界 bbox 与 body 的 `頭部全体変形` 同步移动（打印两者差值恒为常数）。

---

## 五、已证实 / 推测 清单

**已证实**
1. 四个模型 psb 全为 800x1080 同原点（json screenSize）。
2. PC 用「一个 player」合成 4 个 psb（`cosPsbPartList`+colon 拼接+iemote.h CreatePlayer 数组版），全角色只有一对 setCoord/setScale。
3. 挂点写在数据里：body 的 `頭部全体変形`(-183.6,-796.6,-6°)；head 的 `頭部差分A` 在 `首傾き設定`(0,348)。
4. `screenProj.setZoom(544/1280)` 是 `if(0)` 死代码（override.nut:9248-9256），skinship 不用 screenProj。
5. `updateEmtPos` 的 coord = (`ofs.x`,`ofs.y`*`zoom`)；skinship 里 ofs.x 恒 0；只平移 y。
6. 背景是 1680x1196 大图 1:1 取景（NCC 0.94–0.99 三 patch 一致）；我们的 `skinship_bg.png` 是 960x544 的 `pmbg0107aa`（md5 相同）。
7. 角色屏幕缩放 = 0.525（领带两维 1.90/1.91）。
8. `attach` 机制在 render.rs 里已实现但从未启用；`fill/bbox` 不包含 attach（导致裁剪）。

**推测（附验证方法）**
- 「player 基准屏 = 1280x720，故 zoom 要再乘 0.75（960/1280）」：数值上 0.70×0.75=0.525 与实测一致，但 544/720=0.7556 也落在误差内。
  验证：用 FreeMote 官方 driver（`D:\rust\fmrender`，`Emote.CreatePlayer(name, psb[])` + `SetScale/SetCoord`）以 960x544 + scale0.7 渲一帧，
  量领带尺寸是否 44x104（我这次用屏幕抓取失败，窗口没被截到，需要改成 OffscreenRenderTarget / `IEmoteDevice::OnRenderTarget`）。
- 背景取景原点 (280,484)：由「画布原点=舞台中心 + 图心(80,-156)」推得，与实测 (264,468)±16 吻合；16px 疑为我手选 patch 的偏差。
  验证：截一张「不含角色」的 PC skinship 帧做整帧 NCC。
- 用户说的「上下左右」：skinship 只有上下（12436-12644 只改 y），左右来自头跟随时间线（11972-11974）。验证：PC 里按住左右键看角色是否横移。

---

## 六、8 步修复清单（含验收）

| # | 改动 | 验收 |
|---|---|---|
| 1 | render.rs：attach 解析提前，union bbox 用 attach 变换后四角（修裁剪） | e0probe parts 日志 canvas 顶 ≤ -810；输出 PNG 头顶完整 |
| 2 | render.rs：`compose(fit,attach)` → `compose(attach,fit)`（fit = 部件空间预位移） | diff 的 +348 生效，diff bbox 落在 head 空间 y≈48..315 |
| 3 | lib.rs：head `attach="頭部全体変形", fit=None`；diff `attach="頭部全体変形", fit=[1,1,0,348]` | 与手填版并排：脸中心右移≈25 模型单位、头随身体倾 6°、无浮空色块 |
| 4 | StageRenderer：两份常数合并成一份，改 `SKIN_ZOOM=0.525, C=(480,389.6)` | 与 pc_reference 并排：领带 44x104±2、肩条/胸牌同位 |
| 5 | 删掉所有 `544/1280` 的说法，文档标注 override.nut:9248 是死代码 | grep 不到 544f/1280f 参与缩放；docs 无该公式 |
| 6 | 背景换 1680x1196 ふれあい 纹理（noon/night 按时段），1:1，原点 (280,484)，去 1.09 放大 | 与 PC 帧 NCC≥0.9；左盆栽被切、马桶不可见 |
| 7 | 纵向视差：角色 0.525*ofs.y、背景 1.0*ofs.y；钳 [-392,336]/[-155,122]；步长 5.0/1.9 | 按上到边界：角色 -176px、背景 -122px，不露底 |
| 8 | 变量状态中性化（body_LR/UD 等 = 0）后重标 C；打印 body 挂点与头 bbox 的差 | A/B/C 三档姿势下「头-挂点」差值恒定（<1px 漂移） |

> 只要 1–4 做完，用户报的「头完全不对」就会消失（头靠挂点、整体靠 0.525 映射）；5–8 是把「为什么以前怎么调都不对」的根子拔掉。


## 来源：历史/skinship渲染现状.md

> ⚠️ **2026-11-04 起：角色改走「原版 4 件（driver/body/head/diff）+ 官方引擎自己装配」**，见
> [skinship-官方引擎集成.md](skinship.md) §11；本文的合并包/几何导出描述只对回退有意义。
>
> ⚠️ **2026-11-03 起：角色渲染已改走「官方 E-mote 3.9 引擎（WebGL/wasm）+ 透明 WebView」**
> 路线，见 [skinship-官方引擎集成.md](skinship.md)。本文描述的 **eluna 预导出几何**
> 那条路作为回退保留（`MainActivity.USE_WEBGL_CHARACTER = false`），内容仍有效，但不再默认启用。
>
> **状态型文档**：只写「现在是什么样」。历史排查与证据在 [skinship迭代日志.md](skinship.md)，
> 设计取舍在 [A方案-几何渲染与动感.md](E体系与早期方案.md)。
> **最后更新：2026-11-01（第 341 轮：好感度条改成「点阵 + 脸做刻度针」，平板实测；底条看不见的根因＝数据自带的 type=7 裁剪窗在 limit=0 时为空）**

## 一、一句话结论

角色的动态效果已经跑通，且**全部由模型变量驱动真实形变**（不是贴图位移）：
待机会呼吸起伏、发丝带滞后拖尾；被触摸会仰头缩身（惊讶）或低头偏头（害羞），1.2 s 后自动回待机。
渲染走 eluna 导出几何 + GLES 逐三角形，**分辨率无关**，进房间 1.6 s 可交互，反复进出内存稳定在 ~70 MB。

## 二、当前能力（逐项可验证）

| 能力 | 状态 | 依据 |
|---|---|---|
| 身体 + 头 + 差分的合成 | ✅ | 三个 PSB 按 z 交错导出，单帧 64 批次 / 5546 三角 |
| 几何 → GLES 绘制 | ✅ | logcat `geometry: parts=3 masks=3 draws=64 tris=5546` |
| 预乘 alpha 混合 | ✅ | 修之前脸颊是灰褐色块，修之后是淡粉腮红（与 CPU 参考图一致） |
| 帧间顶点插值 | ✅ | 16 帧 → 60 fps；`frame: avg=14ms p95=16ms` |
| 待机真形变 | ✅ | 帧 0 vs 帧 4：`moved=27/64 maxDelta=10.91 px` |
| 触摸反应（分区） | ✅ | `react play: zone=head / arm`，连点不卡 |
| 反应形体变形 | ✅ | `react` 帧 0 vs 帧 4：`moved=29/64 maxDelta=14.50 px` |
| 自动复位 | ✅ | 反应后 1.2 s 截图回到待机（闭嘴微笑） |
| 进房间耗时 | ✅ | `idle10 用时 1613~1653 ms`（只等第 0 帧） |
| 内存 | ✅ | 进出 4 次后 `TOTAL 69,999 KB`（修泄漏前 283 MB → 561 MB） |
| 反复进出 | ✅ | 无残留状态、无 FATAL |
| 手臂只画一套 | ✅ | `selector_defaults`：`fade_a..fade_e` 按 `arm_type` 选（默认 0 号） |
| 头部网格变形 | ✅ | `use_mesh` 默认对 part>0 开；关掉就是尖刺头发 |
| 左眼对称 | ✅ | eluna icon-pivot 补 `+w/2,+h/2`（只有 `shirome(0074)` 与 `目影L` 命中该分支） |
| 身体网格 | ❌ 默认关 | `combined_with` 把同一处形变叠加两次（`act_sp`+`ARM_L` ≈ 97 px 横移）；官方 t=0 真值也是袖子笔直 |
| **好感度条**（PC 左上角 `好感度調節`） | ✅ 平板实测（limit 0 与 2 都看过） | 底条是 **limit+1 个点的点阵**（点距 54，按 limit 裁切），**脸做刻度针**停在当前值那一点上（数据 `normal` 的 icon_warui 层 t=0/1/2 → coord −54/0/+54），脸同时换 `icon_warui/hutsuu/yoi`。上限 = 存档 `isla`（>=21→2、>=8→1），当前值摸一下 +1（PC 由键盘 Z/X 改，override.nut:11077-11109） |
| **触摸特效**（`touch_effect`） | ✅ 模拟器可见 | 闪光（数据里 3 个加法图标）+ **12 颗星屑**（`touch_effect/star`，寿命取数据 lastTime=21）；证据 ui_touch_fx_emulator.png（触点一团白光） |
| **换装名**（`cursor/uniform_name`） | 🟡 上屏、位置是移动端适配 | 点格子后 2.6 s 显示在换装面板下沿（数据按参数 `costume=0..14` 选层）。证据 ui_costume_name_emulator.png |
| **待机动态** | ✅ 平板实测 | 逐帧导出 + **每 4 帧发布**（不再等 15 帧全好）；16 帧几何缓存在 `files/eluna/geo_cache`（key=资产长度+姿势）⇒ 重进房 `geometry cache hit: frames=16`，1698 ms 就是全帧 |
| **待机姿势按档位** | ✅ | skinship_param.psb 的 `StandbyTimeline`：bad→好感度C、normal→好感度B、good→好感度A 的 `待機ポーズ0N`（原先写死 B） |
| **换装名气泡（外壳+名字）** | ✅ 平板实测 | 画 `cursor/normal`：光标层 + `popup`(0016 壳) + `uniform_name` 实例(−109,+12)；锚在点击的格子上（顶排放下方） |
| **换装模式开合动画** | ✅ 平板实测 | 面板：数据 `costume_select_mode/show`（26 帧，selectwindow 668→292）与 `hide`（21 帧）；平移：PC `kickEmtMove` → 人物 x 0→StartOffsetX[0]=−130、背景 −52（40 帧 easeOutSin，×0.75 到舞台）⇒ 实测红瞳质心 −97 舞台px |
| **lite 包能进房间** | ✅ 修好 | `-Plite=1` 原来不带 `motion/pm_skinship*` ⇒ 进房间**全黑**（日志 `motion load fail pm_skinship`）；已把 6 项资源加进 `transplant/Android/assets_lite/motion/`（+4.8 MB） |

## 三、管线（一句话版）

```
eluna 求值 → 导出 EMG2 几何 → JNI → Kotlin 解析 → GLES 逐三角形
                                   ├─ 预乘混合（GL_ONE, GL_ONE_MINUS_SRC_ALPHA）
                                   ├─ 帧间顶点插值（16 帧 → 60 fps）
                                   └─ 合成呼吸/摆动/头滞后惯性
```

逐帧产出：待机 16 帧、`react` 6 帧、`react_head` 6 帧，全部后台并行导出（3 线程）。
细节与取舍见 [A方案-几何渲染与动感.md](E体系与早期方案.md)。

## 四、动感参数（可直接调）

```kotlin
// 待机 16 帧，一个正弦周期（gi/16*2π）
head_UD = 8.0·sin(ph)            head_LR = 3.5·sin(2ph)
body_UD = 7.5 + 2.0·sin(ph+0.6)
hair_LR = 6.0·sin(ph-0.9)        hair_UD = 3.0·sin(ph-1.2)   // 相位滞后 = 惯性拖尾

// 反应 6 帧（k 从 1 衰减到 0）
被吓到: head_UD = -13k, head_LR = 2k,  hair_LR = 9k,  hair_UD = -5k
害羞:   head_UD =  6k, head_LR = -7k, hair_LR = -6k

// 合成层（舞台像素，叠在几何之上）
body dy = 0.30·bob,  head dy = 0.60·bob,  head dx = 0.40·sway,  倾角 = 0.004·sway
// 头部比身体滞后 130 ms；触摸反应期间幅度 ×(1 + 2.2·衰减)
```

> ⚠ 不要给部件设 `face_eye_open`：`set_variable_immediate()` 会触发 0-delta 管线求值，把眼控输出覆盖掉。

## 五、已知限制（都定位到了具体函数）

| 限制 | 证据 | 卡在哪 |
|---|---|---|
| 自动眨眼不可见 | 状态机在跑（`E0_BLINKDGB` 打出 `state=closing`、`blink_frame 0→3.59`），但 16 帧几何的虹膜红像素恒定 `154~169`；细步长序列（62 帧×3 tick）也无骤降 | 眼控输出没有被场景重建消费（eluna 内部数据流） |
| 真 physics 不生效 | 桌面 60 帧序列位移 11.21 px；设备 40 帧仅 0.04 px（`reuse=22 fresh=2` 证明 runtime 复用成立） | Android target 上 runtime 按时间推进的状态不生效 |
| 待机时间线本身位移极小 | 序列 / 逐帧 timeline / schema+ticks 三条路径设备端都 ≈0 | 同上；当前用变量驱动绕开 |
| 遮罩覆盖率错位 | `mask_dump_0.png` 修 viewport 后从全空变成额头上方一个小方块 | 覆盖率几何位置不对；当前 `maskTex=0`（不影响观感） |
| 脖子/衣领接缝偏厚 | 未逐层核 | 待查 |
| **cx 已从代码推**（480 = PC 的 x=0 中心）+ 换装平移；**cy=299 / zoom=0.494 仍是实测值** | 反汇编已查（工作记录 345）：脚本 `setCoord`（exe 0x40DC00）只是把 (x,y) 原样转给 `IEmotePlayer` vtable+0x1c，**无轴翻转**；但 driver 的实现拿不到（`emotedriver_v.dll` 代码段是 .textbss、加载时才解压；另一份的虚表槽全指向 CRT 桩）。按「中心」假设算得 cy=310.1/zoom=0.525，眼位与 PC 实测只差 5 px，但上平板会把**头顶裁得更多** ⇒ 回退，6% zoom 差与 11 px cy 差记为未解 | 需要引擎真实实现（脱壳后的 driver）或 PC 实机同一姿势的精确坐标 |
| ~~好感度底条画不出来~~ **已修（341）** | 之前`koukandobase`(0101) 有 part 但屏幕上没有 | 根因：数据给底条挂了 type=7 裁剪窗，limit=0 时窗口为空 ⇒ 整条被裁光。修法：清掉数据自带 clip、自己按 `limit+1` 个点裁切；脸按 `(cur − limit/2)·54` 挪到当前点（平板实测 limit=0 → 只有脸，limit=2 → 脸在最左 +2 点，摸一下脸到中间变黄）。**坑**：裁剪必须挂在 part 自己的 `clip` 上，外面套 `applyClip` 会被 drawMotionParts 里逐部件的 `applyClip(p.clip)` 立刻取消 |
| 星屑不用数据的加法混合 | 数据里 star 的 t=0 帧是 `bm=17`（加法） | 加法画在白制服上等于看不见（第一次接通时日志有 parts、屏幕没东西），移动端改成 alpha 混合；闪光那 3 个图标仍按数据的 bm |
| 特效/名字的**图层位置**是我们补的 | 三个对象（`好感度調節`/`touch_effect`/`cursor`）在 `pm_skinship.json` 里**没有 pos**（PC 由宿主面板摆位） | 用 `placeSkinParts()` 按包围盒自行摆放：好感度条按 PC 截图对位（x4/y52/宽146），换装名放面板下沿，特效放触点 |

## 六、验证方法（复用这几招）

| 目的 | 做法 |
|---|---|
| 判断到底动没动 | 把两帧 EMG2 拉回桌面逐顶点算 `maxDelta`（>0.5 px 记一次）。比截图可靠——截图会被菜单背景动画骗 |
| 颜色/遮罩是否正确 | `e0probe parts` 渲同姿势 PNG 当 CPU 参考图 |
| 遮罩覆盖率 | `glReadPixels` 把 FBO 读回 `mask_dump_0.png` |
| 内存 | `dumpsys meminfo <pid>`，反复进出看 TOTAL 是否稳定 |
| 眨眼 | 光栅化几何后统计眼部虹膜红像素（闭眼会骤降） |

## 七、调试开关

| 开关 | 作用 |
|---|---|
| `E0_MESH=1` / `E0_NO_MESH=1` | 网格全开（会压坏袖子，仅供对照）/ 全关 |
| `E0_SELECTOR=n` | selectorControl 选第 n 个选项 |
| `E0_KEEPADDS=1` | 头部也不跳过 `■追加パーツ` |
| `E0_MESH_NEAREST=1` | 子层只继承最近一层 mesh（反证累加问题用） |
| `E0_MESHDBG=1` + `E0_MESHDBG_PATH=<片段>` | 逐层打印 mesh patch（eluna 侧） |
| `E0_NOMASK=1` / `E0_NO_EYE_MASK=1` / `E0_EYE_DILATE=N` | 遮罩相关对照 |
| `E0_ONLY=<label>` / `E0_SKIP=<labels>` | 只画 / 跳过某些层 |
| `E0_VARS=k=v;…` / `E0_TICKS=n` | 覆盖变量 / 指定时间（**只对 `render_parts` 生效**）|
| `E0_PROF=1` | 打印建场 / 光栅耗时 |
| `E0_BLINKDGB=1` | 打印眼控 blink 状态机（eluna 侧） |

> ⚠ `E0_*` 没有 `cfg` 门禁，正式包也编入；部分在逐 sprite 循环里读环境变量。

## 八、复现命令

```powershell
cargo build --release --bin e0probe      # 在 transplant/Android/eluna-jni
# exe 放工作区内写 PNG 会被拒（os error 5），先拷到工作区外
D:\dev\e3\e0probe.exe parts out.png 0.75 body.psb body_tex.png head.psb head_tex.png
# 其它子命令：vars / geom / geomseq / geomcheck / sprites / icons / hits
```

## 九、下一步（按价值排序）

1. **眨眼**：在 eluna 里给「眼控输出 → 场景重建」这段加打点，确认 `blink_frame` 写到哪个变量、场景有没有读；
2. **physics**：对比 Android / 桌面两个 target 的 eluna 编译特性，或给 `progress_ticks` 内部打点；
3. **遮罩**：dump 覆盖率与 CPU 侧 mask buffer 逐像素比，判断是画歪还是没画；
4. **脖子接缝**：`■首` z=19 与头部 z≥20 的重叠区逐层核；
5. **清理**：`E0_*` 加 `cfg` 门禁、删 PNG 抽帧死代码。


## 来源：历史/归档_skinship六项验收_2026-11-09.md

> 从 [未解决问题与工具位置.md](../参考/14-工具与旧现状.md) §1.0 迁出。全部已收口，保留证据引用供追溯。
> 状态以 [未解决问题与工具位置.md](../参考/14-工具与旧现状.md) §1.0 的现行表为准。

| # | 项 | 用户验收 | 已知情况 / 已做的改动 | 下一步（缺什么） |
|---|---|---|---|---|
| 8 | 按 L 取消后「面板还在」 | **✅ 已修（EX194）** | 实机 5 轮复现不出“永久不消失”，但代码上确有一条可复现路径：收起动画那 350ms 里 `skinCostume` 已 false，右侧点击会被判成 `costume`（再开一次）；另 280ms 延迟 + 350ms 收起 = 630ms 面板都在，像没反应。已：`skinshipHit` 在 `skinCostumeAnim==1` 时返回 null、开/关意图串行（`requestCostumeMode`）、收起期也摘掉数据滚数层（计数不再掉 0） | 若仍能看到“点了没反应”，记录按 L 后 1s 内的 logcat（`costume close/open anim start`、`tap → costume`） |
| 9 | 下半身被裁 / 拖动后“变一次位置” | **✅ 已修（EX195）** | ①`s=0.72` 时角色总高 ~1115 CSS（屏 600）⇒ 永远只到裙摆；默认改全身取景 `0.38/-52`（`--ei frame 1` 回特写）。②拖动偏移被 `applyFrame` 清零又被 `applyCharOffset` 按 FRAME 重算 ⇒ 松手后弹一次；已统一公式、不再清零 | 若觉得全身太小，可用 `--ei frame 1` 换回特写 |
| 7 | 拖动时人物被裁 / 拖完再点不准 | **✅ 已修（EX193）** | ①`#stageclip` 把画布裁到 16:9 舞台（上下各 2.7778vh）⇒ 拖出即切线；②8 区命中用的 `transform()` 只在进房取一次，拖动/换装后是旧变换。改：`__native.setClip()` + `--ei charclip`（默认 0 = 整屏绘制）；拖动结束/换装结束/缩放结束都重取 bounds+transform | 证据 `img/skinship/charclip_off_top.png` |
| 5 | L 退出面板时 R/好感度重绘两次 | **✅ 通过** | 去掉退出后重播 `skinship_mode/show`（`setSkinshipCostume(false)` 不再设 `skinEnterT0=now+400`） | 已收口 |
| 6a | 退出环走满后的**黑方框** | **✅ 已修（EX192）** | `close_button/decide` 的 `hilight`(0092) 是 `attr=2`、没有 alpha 通道的黑底光晕贴图；overlay 是透明层，加法混合会把黑底加成整块不透明黑。改成「亮度→alpha」预转换再按普通混合画 | 截图 `img/skinship/close_decide_box_bug.png`（修前）/`close_decide_fixed.png`（修后） |
| 6b | 长按取消键人物瞬移 | **✅ 已修（EX203）** | 根因：命中退出键时 WebView 监听器在 DOWN 就 `return true`，事件不再 dispatch 给 GL ⇒ GL 的 `downX/downY/skinDownOnClose` 全是旧值，UP 又被 `closeHolding` 吞掉 ⇒ 下一次拖动用退出键位置当基准，一次算出 **510 CSS px** 位移 | 工作记录 472 |
| 3 | 游戏素材气泡 | **✅ 文字位置已修（EX192）** | 真 bug：`drawFukiCanvas` 里 `left = 480-76-203+26` 把 `fukiPos` 的 -76 重复减了一次 ⇒ 文字在壳左外侧 ~46 舞台 px。改成用壳实际包围盒算文字区 + 垂直居中 | 证据 `img/skinship/fuki_text_fixed.png` |
| 4 | R 键按下特效（光晕镜像） | **✅ 已修（EX192）** | 根因：`MotionDoc.contentOf()` 构造 `Content` 时从没传 `fx/fy` ⇒ `Part.flipX` 恒 false，数据里 R 的 `fx:1` 从未生效。现按数据：光晕镜像、`icon1` 不镜像 | `--ei overdbg 1` 可让光晕常驻对照 |
| 1 | 平移卡顿 | **✅ 已修（EX192）** | 根因是 EX149 引入的 overlay 每帧无条件重绘（2000×1200 硬件 Canvas + `evaluateJavascript` 抢线程，evalJs avg 858µs）。改为静态层离屏缓存 + 变化驱动重绘 | camstress：52.1→59.7Hz、p95 20→16ms、janky 5.3%→0.4%、evalJs 858→150µs |
| 2 | 缩放卡顿 | **✅ 已修（EX192，同①）** | 与①同一处开销量级；overlay 现在≈零成本 | `--ei uioverlay 0` 对照组 janky 0.0% |

**已归档的历史结论**：~~A UI 被角色挡住~~（EX149/165/167）、~~B 双指缩放 66ms 节流~~（EX148）、~~D 粒子发射器~~（EX171/173）、~~E 气泡按 PC 参数~~（EX186）。

