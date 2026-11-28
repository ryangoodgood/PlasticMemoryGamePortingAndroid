# 「アイラの部屋 skinship」头/身体错位 —— 根因与最小修复（逆向 + 代码审查，不改代码）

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
- 官方头文件 `Android/iemote.h:75-76`：`CreatePlayer(emote_uint32_t emoteObjectNum, const emote_image_ptr_t* images, …)`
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

- `Android/eluna-jni/src/lib.rs:110-130`：body `fit:None`、head `fit:Some([1,1,-130,-800])`、diff 同样 —— 三处 `attach` 全是 `None`。
- `Android/eluna-jni/src/render.rs:667-710`：`attach` 整套机制**写好了但从未被调用**（`parts.iter().find_map(|p| p.attach.clone())` 永远 None）。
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

**① `Android/eluna-jni/src/render.rs`：把 attach 算进画布 union（否则头被裁）**
`render.rs:625-633` 里，`let bb = match spec.fit {...}` 之后补一层：若有 attach，则用 attach 矩阵变换 bb 的四角取 min/max。
（attach 矩阵在 667-710 已经算好，只是算在 union 之后 —— 把 attach 解析提前到 bbox 循环之前即可。）

**② `render.rs:723-733`：把 fit 改成「作用在 attach 之前」**
`compose(fit, attach)` → `compose(attach, fit)`（即 attach∘fit）。这样 `fit` 变成**部件自身空间里的预位移**，diff 的 +348 才是对的。

**③ `Android/eluna-jni/src/lib.rs:110-130`：改成数据挂点**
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