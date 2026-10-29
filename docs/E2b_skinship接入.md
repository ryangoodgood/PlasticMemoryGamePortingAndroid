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

## 五、还没做（下一步）

1. **待机动画**：PC 走 `StandbyTimeline`（`好感度A/B/C待機ポーズ00..04` + `待機ループ02`）。我们只渲染了**一张静态帧**。
2. **触摸交互**：PC 的 `touchList`（`hit_arm_l` / `hit_arm_r` 等）+ 好感度。目前只有 R 换装、L 返回、关闭。
3. **PC 逐像素对照**：`charScale`/`-160` 需要真值校准（ExaGear 或 PC 版）。
4. 换装选中后**换衣服**：现在点 15 格只播 SE + 日志，角色不变（PC 是 `costume` 变量驱动模型）。
