# E2b｜アイラの部屋（skinship）接入真实角色

> **现状看 [`skinship渲染现状.md`](skinship渲染现状.md)**（本文只记录接入过程与当时的坑；结论以现状页为准）。

> 2026-10-30。前置：[E2_软件光栅与拼装.md](E2_软件光栅与拼装.md)（CPU 光栅能出图）、[E1_JNI接入.md](E1_JNI接入.md)（JNI 通路）。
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
