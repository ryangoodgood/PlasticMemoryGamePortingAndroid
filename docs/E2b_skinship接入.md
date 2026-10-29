# E2b｜アイラの部屋（skinship）接入真实角色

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

## 六、还没做（下一步）

1. **好感度分档的待机姿势**：PC 按好感度选 `好感度A/B/C待機ポーズ00..04` 再叠 `待機ループ02`；我们只播了后者（基础待机）。
2. **触摸交互**：PC 的 `touchList`（`hit_arm_l` / `hit_arm_r` 等）+ 好感度。目前只有 R 换装、L 返回、关闭。
3. **PC 逐像素对照**：`charScale`/`-160` 需要真值校准（ExaGear 或 PC 版）。
4. 换装选中后**换衣服**：现在点 15 格只播 SE + 日志，角色不变（PC 是 `costume` 变量驱动模型）。
