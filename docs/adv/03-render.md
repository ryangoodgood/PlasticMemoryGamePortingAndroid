# ADV 画面构成：与 PC 语义逐条核对（背景 / 立绘 / CG / 表情 / 相机 / 字形）

> **范围**：ADV 主线一屏画面的**构图**语义（不覆盖文本推进、不覆盖 EXTRA/小屋的 UI 细节）。
> **口径**：每条都带证据 —— `脚本.nut:行号` / `数据片段` / `Kotlin:行号`；分三栏 **✅已对齐 / ⚠️不一致·存疑 / ❓待证**，并在每节末尾标"我们代码里在哪实现的"。
> **只读**：本轮没有改任何 Kotlin / docs / 数据；本文件是本轮唯一产物。
> **旁证**：`work/pc_side_report.md`（PC 侧只读探索，§6 情绪符号、§8 未解）、`docs/剧本命令与参数参考.md` §11.1（图层顺序）、`docs/未解决问题与工具位置.md` §1.1 #21/#22。

---

## 0. 一页结论

| # | 主题 | 结论 | 状态 |
|---|---|---|---|
| 1 | 图层顺序 | bg → 立绘 → 情绪符号 → CG → 消息窗 → 系统菜单/面板 → 弹窗；PC 用「类级 level + absoluteBase + priority」三层机制，我们用一条手写流水线，**顺序等价** | ✅（1 处细节：HELP 与弹窗相对次序反了） |
| 2 | 舞台 960×544 | PC `init.psb` 的 `SCWIDTH/SCHEIGHT` 与 ours 的 `uStage(960,544)` 一致 | ✅ |
| 3 | 立绘坐标/zoom | PC 公式 `sc = camScale(zpos)×(100/resolution)×(zoomx/100)`，在**烘焙期**算好；ours 完全照抄（`bake_script.js`） | ✅ |
| 4 | 相机（双轨） | PC 有全局 env.camera + 每类 `cameraMode` 位掩码；**剧本数据里 0 处相机动作**（只 zpos/zoomx/rotate），所以 ADV 不实现相机在语义上是安全的；但 `zoomx/zoomy` 的 SinAction 颤动（**70 个对象 / 140 个键对**）与 `rotate`（**3 个对象**）被丢了 | ⚠️ |
| 5 | bg 的 parallax | PC 的"视差"= 透视除法 + `zorder2/zorder` 补偿；bg **不入** z 缩放（bit8 缺），ours 恒 1:1 **语义相同** | ✅（未逐像素验证） |
| 6 | CG 960×544 全屏铺 | 55/57 张 CG 是 960×544；**另有 10 张 CG + 5 张 bg 高 583~1188**，ours 把整张 uv 拉进 960×544 ⇒ 纵向压扁；PC 是 1:1 居中 + 舞台裁剪 | ⚠️ **本轮新发现的实质差异** |
| 7 | 情绪符号（class=layer，emotion.mtn） | 触发条件 = `redraw.imageFile.file` 以 `.mtn` 结尾 + `showmode&1`；8 个 label，一次播完停住；ours 用 `emo.json` 逐帧采样 | ✅（两处口径待标定：0.75 vs 0.7556、flipy 原点） |
| 8 | type=4 粒子 | ADV 的 motion 包（pm_main/pm_dialog/pm_backlog/pm_help/pm_saveload/pm_select）**一个发射器都没有**；只有 pm_title（2）与 pm_skinship（6）有。ADV 分支不驱动粒子 = 自洽 | ✅ |
| 9 | 字形 | 图集选型、字号 24/16、行高 36、字距取 `width` 字段、颜色取 motioninfo —— 全部对齐；但 PC 的 `findFont` 实际会**用 textfont32 缩到 24**（反直觉），且我们**没有禁则（kinsoku）** | ⚠️ |
| 10 | 混合 | ADV 里只出现 `bm=17`（2 个对象、MSGWIN/show 的 0015）与 `bm=21`（18 处环）；**`bm=19` 与 `color` 在 ADV 出现 0 次** | ✅ |
| 11 | keywait 子层角度 | 数据里 7 个独立层（keywait02..07），`angle:179` 只写在第 7 层 t=30；**层与层之间没有继承**（`mask` 是"本帧写了哪些属性"位）。ours 逐帧读 `angle`（缺省 0）。真正没定的是"同层内缺字段要不要沿用上一帧" | ❓ |
| 12 | blacktrans | PC = `BackLayer(10000000)` 盖死 + 抓屏淡出 + 等 time + 撤黑；ours = 三角 alpha 淡入淡出 + 重画旧舞台。"淡到黑"vs"瞬黑 hold"两者观感差别大 | ❓ |

---

## 1. 图层顺序

### 1.1 PC 的层级从**三条**独立机制来（别只看其中一条）

**(a) 类级 `level`** —— `GUI/资源/scenario/classlist.scn.m.json`：

| 类 | `initProps.level` | `cameraMode` | 其它 |
|---|---|---|---|
| `stage`（bg） | 无 | 71 | zorderMove 1 / zorderZoom 0 |
| `character`（立绘） | 无 | 79 | zorderMove 1 / zorderZoom 1 |
| `emotion` | 无（但 `initProps.order = 3`、`parent = character`） | 79 | — |
| `event`（CG） | **4** | 67 | — |
| `effect` / `movie` | **5** | 65 / 67 | — |
| `layer`（剧本里的 emotion.mtn / layer=0/1） | 无 | 65 | — |
| `msgwin` | 无 | 80 | `absoluteBase=1000001`、`exclusive=1`、`resetProps.zoom=70` |

⇒ `event.level=4` > 默认层 ⇒ **CG 恒在立绘之上**；`msgwin.absoluteBase=1000001` ⇒ **消息窗恒最上**。
（同结论见 `docs/剧本命令与参数参考.md:722-736`，出处同为 classlist。）

**(b) 屏幕层的 `priority`**（引擎 LayerFolder 的 z 序）—— `work/script_src/envsystem.nut`：

| 层 | priority | 出处 |
|---|---|---|
| 转场时旧舞台 `transbase` | 1 | `envsystem.nut:347` |
| 抓屏 `transcapture` | 2 | `envsystem.nut:366` |
| 背景底色 `BackLayer` | 3 | `envsystem.nut:99` |
| 舞台容器 `base`（960×544，clip） | 5 | `envsystem.nut:101, 350` |
| 残影 `afterfolder` / `capture` | 9 / 10 | `envsystem.nut:195, 208` |
| 抓屏绘制 `transcaptured` | 10 | `envsystem.nut:370` |
| **消息窗** `MotionPanelLayer` | **11** | `envplayer.nut:161-164 getMsgPriority()=11` → `envplayer.nut:1254-1259` |
| `infobase` | 19 | `override.nut:160` |
| 系统菜单底 / 标题上层 | 21 | `override.nut:2219, 6489` |
| 面板（config/help/extra） | 22（标题上的 help 为 23） | `override.nut:1794, 2153, 2934, 6902` |
| 菜单面板 menupanel | 26 | `application.nut:337` |
| **确认框** `ConfirmDialog` | **29** | `confirmdialog.nut:4, 92-104` |
| 文本框 textbase | 32 | `application.nut:215` |
| loading | 100 | `motionpanel.nut:5577` |
| **blacktrans 黑幕** `btLayer` | **10000000** | `envsystem.nut:266` |

**(c) 同层内的 `order` / `zpos`**：立绘按 `order↑` 再 `zpos↑`，bg/CG 按 `zpos↓`（`bake_script.js:85-86, 151`）。

### 1.2 ours 的绘制顺序（唯一入口 `StageRenderer.drawFrameInner`）

| 步 | 画什么 | 行号 |
|---|---|---|
| 清屏（纯黑） | `glClearColor(0,0,0,1)` + `uStage=960×544` | `StageRenderer.kt:631-634` |
| ① 背景 | 旧图 `(1-bgT)` 垫底 → `bgFiles` 逐层 | `728-737` |
| ② 立绘 | 先 `goneChars`（退场），再 `chars` | `739-740` |
| ②' 情绪符号 | `drawEmos()`（class=layer，画在立绘之后） | `742` |
| ③ CG | 旧图 `(1-cgT)` → `cgFiles` | `744-751` |
| ③'' blacktrans 前半段 | 旧舞台整幅重画（盖住新画面） | `752-760` |
| ③' 整帧转场 | 旧舞台按 `globalAlpha=1-t` + 可选遮罩 | `762-786` |
| ④ 消息窗 | `drawMsgWin()`（无纹理时退化为色块） | `788-790` |
| ④' 系统菜单 | `drawSysMenu()` | `792` |
| ④'' CONFIG/HELP 叠在 ADV 上 | `drawTitlePanel()` | `795` |
| ④''' 从系统菜单开的 SAVE/LOAD | `drawScreen()` | `797-801` |
| ④'''' 游戏内确认框 | `drawDialog()` | `806-808` |
| ④''''' 游戏内 HELP（type=7 揭幕） | `drawAdvHelp()` | `810` |
| ③''' blacktrans 黑幕 | `drawSolid` 全屏三角 alpha | `812-815` |

### ✅ 已对齐

1. **bg → 立绘 → CG → 消息窗** 四段与 PC 的 `stage(level 默认) < character < event(4) < msgwin(absoluteBase)` 等价；类注释就是这么写的（`StageRenderer.kt:42-50`）。
2. 消息窗之上依次是系统菜单(21) → 面板(22/26) → 弹窗(29) → 黑幕(10000000)，与 `envsystem/override` 的 priority 单调递增一致（ours `788→792→795/797→806→812`）。
3. blacktrans 黑幕盖在消息窗之上 —— PC 的 `btLayer` 是 10000000 且挂在 base 内，同样盖住 msgwin(11)；`envenv.nut:659-693` 里 `msgoff=1` 与黑幕同时出现，ours `812-815` 在黑幕前不撤窗，口径一致。
4. 情绪符号画在立绘之后 —— 剧本里它挂 `class:"layer"`（`work/pc_side_report.md:272`），与立绘同为默认 level，靠"后创建/后插入"压在角色上；ours 固定画在 `chars` 之后，效果相同。

### ⚠️ 不一致 / 存疑

1. **游戏内 HELP 与确认框相对次序反了**：ours 先画 `drawDialog()`（`806-808`）再画 `drawAdvHelp()`（`810`）⇒ HELP 盖在 YESNO 之上；PC 是 HELP = 22、ConfirmDialog = 29 ⇒ **框在 HELP 之上**。
   影响面：只在"HELP 揭幕/收起期间又弹确认框"这一拍可见（用户路径：游戏内 CONFIG/HELP）。
2. **`goneChars` 是自造概念**：PC 没有"gone 列表"，退场立绘是同一对象继续跑自己的 `dispTrans/trans`（`classlist.scn.m.json` character.`trans.time=300`），且 `visvalue` 是 0→100 的动画。ours 用"上一行快照 + `(1-ease)` 淡出"近似（烘焙 `bake_script.js:147-151` 排序、`MainActivity.kt:3679-3696` 组 gone），**位置不跟随后续 xpos 动画**。
3. **`msgwin` 的 `resetProps.zoom=70` 我们没解释也没用**（`classlist.scn.m.json`）：`EnvMessage` 自己的 `getMsgScale()` 是 1.0（`envplayer.nut:166-169`），两者谁生效未查到。ours 按数据 1:1 画（`ui_meta.json → msg {120,430,720,96}`，与 `pm_main` 的 type=1 层 `coord[0,206] zx45 zy6` × 16px 完全吻合），**实测多轮截图对得上**，所以这个 70 大概率是别的语义；但没有证据。

### ❓ 需要什么证据才能定

| 问题 | 缺什么 | 怎么取 |
|---|---|---|
| HELP(22) / 弹窗(29) 次序 | 一张 PC 截图：游戏内 HELP 揭幕中弹 YESNO | PC 实机跑到那一拍截屏；或反汇编 `MotionPanelLayer::setPriority` 的排序函数确认是升序 |
| 退场立绘的动画曲线 | PC 录屏逐帧：一个 `visvalue 0←100` 的退场立绘 | PC 录 60fps，量 alpha 曲线（线性 or ease） |
| `msgwin.zoom=70` | `EnvMessage` 构造函数实际传给 `MotionPanelLayer` 的 scale | Ghidra 断点 `MotionPanelLayer::setScale`，看调用者传的参数 |

---

## 2. 位置 / 缩放 / 舞台 / 相机 / CG

### 2.1 舞台 960×544

- PC：`GUI/资源/config/init.psb.m.json → root.constant = {SCWIDTH:960, SCHEIGHT:544, TARGET_SYSTEM:"VITA"}`；
  舞台容器 `EnvLayerFolder` 也把 `width=960, height=544` 写死（`envsystem.nut:26-27`）并按它做 clip（`43-51`）。
- ours：`GLES20.glUniform2f(uStage, 960f, 544f)`（`StageRenderer.kt:634`）；`EnvLayerFolder` 对应的就是 FBO 960×544（`onDrawFrame` 里 `fboOn` 分支，`598-616`）。

### 2.2 立绘落位与 zoom（PC 公式 → ours 烘焙）

PC 侧没有"像素矩形"，只有 `xpos/ypos/zpos/order/zoomx/afy/resolution`；落位由引擎矩阵算（`world.nut:268-425`）。
ours 在**烘焙期**按同一套公式一次性算成矩形（`Android/tools/bake_script.js`）：

```js
// bake_script.js:16
const camScale = d => { const den = -100 - d; return den === 0 ? 1 : (-100 / den); };
// bake_script.js:94-107
const s  = camScale(zof(o)) * (100 / res) * (zoom / 100);   // res=resolution 缺省 100
const sw = cutW * s, sh = fullH * s;
const bot = 272 + (ch - anchorY) * s + by * s;              // by = ypos，anchorY = afy（缺省 ch/2）
const dx  = 480 + bx * s - sw / 2;                          // bx = xpos
const dy  = bot - sh;
```

- `camScale(d) = -100/(-100-d)` 与 PC `getZorder() = cameraoffsetz / (cameraoffsetz + cameraz − (calczpos+offsetz)) × 100`（`world.nut:209-212`）+ `mtx.scale(zorder/100)`（`world.nut:420-424`）**逐项同源**；`cameraoffsetz=-100`（`envplayer.nut:1120`）。
- 实例：`pm01_01` 的 `ザック` `zpos=51.515…` ⇒ `camScale=0.660`，烘出来 `sw=232, sh=376`（`Android/assets/script/pm01_01.txt__start.json` 第 100 行 `["ザック_…","目_笑顔:口_笑顔",364,223,232,376,232,376,"ザック",0,500,349,0,[0,-15,0,-15,500,0]]`）。

### 2.3 相机：PC 是**双轨**，不是一条

**轨 A —— 全局 `env.camera`**（`world.nut:719-1075`）：`camerax/cameray/cameraz/camerazoom/camerarotate/zoomx/zoomy/zcenterx/zcentery/shiftx/shifty/cameraoffsetx/y/z`，默认全部 0 / 100（`world.nut:740-763`）。

**轨 B —— 每个图层的 `cameraMode` 位掩码**（`world.nut:268-425`，取值见 classlist）：

| 位 | 含义 | 代码 |
|---|---|---|
| 1 | 吃 `shiftx/shifty` + `zoomx/zoomy`（绕 zcenter 缩放） | `world.nut:292-301, 314-324` |
| 2 | 吃 `camerax/cameray`（+ `cameraox/oy`） | `world.nut:278-287, 331-390` |
| 4 | 走**透视**分支（`initPerspective` + `translate(...,z)`），并受 `cameraok` 可见性裁剪 | `world.nut:326-371` |
| 8 | 按 `zorder/100` 直接缩放（真·近大远小） | `world.nut:420-424` |
| 16 | 吃 `msglayoffx/offy`，且随消息窗显隐 | `world.nut:303-307, 437-440` |
| 32 | 吃地震 `qx/qy` | `world.nut:309-311` |
| 64 | `flipy`（Y 轴取反） | `world.nut:393-405` |

关键推论（**这是"bg 不动、角色动"的真正机制**）：

- `stage`=`71`=64|4|2|1（无 bit8）⇒ 透视把它推远后，又用 `mtx.scale(zorder2/zorder)` **抵消**（`world.nut:407-419`）⇒ **bg 不随 zpos 缩放**；
- `character`=`79`=64|8|4|2|1 ⇒ 那一步 `if (!(cameraMode & 8))` 不成立 ⇒ 净效果 = `1/z` = `camScale`；
- `event/layer`=`67/65` ⇒ 既无 bit4 也无 bit8 ⇒ **CG 与情绪符号是 1:1，不缩放**（与 `work/pc_side_report.md:273` 的实测一致）。

### 2.4 bg 的 parallax

- PC 没有独立"parallax 系数"：视差来自 `cameraMode` 的 z 通道 —— 远层在透视里被除以 z、近层不除，相机平移量于是被"分层"。`zpos` 只做 z（`bake_script.js:19` / `world.nut:211`）。
- ours：ADV 分支**完全不碰相机**，bg 恒 `0,0,960,544` 满铺（`StageRenderer.kt:732-737`）。因为剧本数据里根本没有相机动作（见下），这是**语义等价的省略**，不是 bug。

**数据侧的硬证据（本轮全库扫描 109 个 `.scn.m.json`、77,654 个带 class 的对象）**：

```
action 键只出现：zpos:71695  $lip:30743  xpos:26562  order:21823  ypos:3875
                visvalue:2077  leveloffset:965  zoomx:317  zoomy:317  flipx:87  rotate:3
```

> 细分：`zoomx` 317 处（**70 个是 SinAction 数组**、247 个是常数 100）、`zoomy` 317 处（同样 70 个数组）、`rotate` 3 处。

⇒ **camerax / cameray / cameraz / shiftx / zoomx(camera) / resolution / afx / afy / absoluteBase 一次都没出现**；`leveloffset` 全为空串（`docs/Android渲染与剧本执行内核.md:474` 已定为死字段）。
⇒ 相机在 ADV 里是**恒等变换**，我们不实现它是正确的。

**但 `zoomx/zoomy/rotate` 是有内容的**：

```json
["zoomx", [{"cycle":400,"delay":null,"handler":"SinAction","time":200,"vibration":10}]]
["zoomy", [{"cycle":400,"delay":null,"handler":"SinAction","time":200,"vibration":10}]]
```

`bake_script.js:96` 读的是 `Number(o.action.zoomx ?? 100)` —— 碰上对象是 `NaN` ⇒ `|| 100` ⇒ **恒 100**，这个"颤动"被丢掉了（`docs/Android交接.md:186` 已知项）；`rotate`（全库 3 处）**完全没人读**。

### 2.5 CG 的"960×544 全屏铺"

- ours：`drawTex(f, 0,0, 1,1, 0,0, 960,544, …)` —— **整张 uv 拉伸到 960×544**（`StageRenderer.kt:745-751`）。
- PC：event 层 1:1（cameraMode 67 无缩放位），图像按 `afy/afx`（缺省 center）居中，**舞台容器裁剪**到 960×544（`envsystem.nut:43-51`）。
- 数据（`Android/assets/image_meta.json`，`iw×ih` = 解出的原图尺寸）里有 **10 张 CG + 5 张 bg 高度 ≠ 544**：

```
pm_ev011a 960x909   pm_ev030a 960x1188  pm_ev037a/b 960x583  pm_ev042a 960x636
pm_ev061a..e 960x836（5 张）          pm_ev072a/b 960x879    pm_ev081a 960x1020
pmbg0007aa/ea 960x691  pmbg0109na 960x672  pmbg0327aa 960x1145
```

⇒ 这些图在 ours 上是**纵向压扁**的（最惨 `pm_ev030a` 1188/544 = 2.18×）。这不是"差一点"的量级，是明显的形变。
（对照：`pm_ev030a` 的场景对象无 `afy/ypos`，见 `pm01_08.txt.scn.m.json` 里 `{"action":[["leveloffset",""],["zpos",-60],null],"class":"event","name":"ev","redraw":{"imageFile":{"file":"pm_ev030a"}},"showmode":1}` —— 默认居中、只能裁。）

### ✅ 已对齐

1. 舞台 960×544（`StageRenderer.kt:634` / `init.psb.m.json`）。
2. 立绘落位 + `camScale(zpos) × 100/resolution × zoomx/100` 的合式（`bake_script.js:16, 94-107` ↔ `world.nut:209-212, 420-424`）。
3. `order↑ → zpos↑` 的立绘排序、`zpos↓` 的 bg/CG 排序（`bake_script.js:85-86, 151`）。
4. bg/CG 不随 zpos 缩放（PC 靠 cameraMode 缺 bit8；ours 干脆不缩）。
5. 55/57 张 960×544 的 CG、全部 960×544 的 bg：满铺 = 正确。

### ⚠️ 不一致 / 存疑

1. **高身材 CG / bg 被拉伸**（见 2.5）—— 影响 15 张图，覆盖 `pm01_03#19-27`、`pm01_08#21-25`、`pm2-19`、`pm3-10`、`pm3-24` 等成段剧情。
2. **`zoomx/zoomy` 的 SinAction 颤动被丢**（**70 个对象、140 个键对**；另有 247 个对象的 `zoomx` 是常数 100，烘成静态缩放没问题）：紧张/发抖演出变静。公式在 `action.nut:1699 SinAction`（`docs/lines元素格式与枚举.md:899`），振幅未取证。
3. **`rotate`（3 个对象）未实现**：立绘倾斜完全丢失。
4. 相机本身不实现（安全，但一旦哪天剧本补上 `camerax`，就是整屏对不上）。

### ❓ 需要什么证据才能定

| 问题 | 缺什么 | 怎么取 |
|---|---|---|
| 高身材图该"裁"还是"缩" | 一张 PC 截图：`pm_ev030a`（1188 高）那一段 | PC 实机跑到 `pm01_08` 该行截屏，比对上/中/下哪一段可见 |
| SinAction 的振幅 | `vibration:10`、`cycle:400`、`time:200` 到像素的换算 | 反汇编 `VibrateAction/TrigonoAction`（`action.nut:1509, 1647, 1699` 是脚本壳，实现在 exe）；或 PC 逐帧量头部抖动幅度 |
| rotate 的单位 | `docs/Android渲染与剧本执行内核.md:129` 说"编辑器按度、引擎矩阵用弧度" | 3 处 rotate 的数值 + 一张 PC 截图反推 |

---

## 3. 表情 / emoji（class=layer 情绪符号 + type=4 粒子）

### 3.1 class=layer 的情绪符号（`emotion.mtn`）

**PC 触发条件（三层判据）**

1. 场景对象 `redraw.imageFile.file` 以 `.mtn` 结尾（不是图片，是 motion 包条目）→ `envenv.nut:434` 的 `ext == "mtn"` 走 MotionData 分支；
2. 该帧 `showmode & 1`（`world.nut:1435 this.visible = (elm.showmode & 1) != 0`）；
3. `class` 是 `layer`/`stage`（**不是** `event`）——`work/pc_side_report.md:272` 给了实物：

```json
{"action":[null,["zpos",-33.3333],["order",0],["ypos",180],["leveloffset",""],null],
 "class":"layer","name":"layer=0",
 "redraw":{"disp":2,"imageFile":{"file":"emotion.mtn","options":{"chara":"エモーション画像","motion":"PM_EM002"}},"posName":"手前"},
 "showmode":1}
```

全库 22 处，label 用量 PM_EM002×7 / 007×6 / 008×3 / 004×3 / 003×2 / 006×1（001、005 剧本 0 次）。

**ours 的实现链**

- 烘焙：`bake_script.js:73-80` —— `/.mtn$/i` ⇒ 收 `[options.motion, xpos, ypos]` 进 `emo` 数组；`MainActivity.kt:3697-3703` 转 `EmoSpec`。
- 运行：`StageRenderer.drawEmos()`（`856-916`）：
  - 帧号 = `(now - emoStart) * 60 / 1000`（`867`），超过 `last` 锁在最后一帧（`870-871`）；
  - 每层取"≤t 的最后一个关键帧"（`878-882`）；
  - 落点 `px = 480 + (x + cx − ox·zx)·0.75`、`py = 272 − (y + cy − oy·zy)·0.75`（`894-895`）；
  - `angle` 绕图标中心旋转（`899-906`）。
  - 数据：`Android/assets/emo.json`（`atlas=emotion.psb.m/tex-texture.webp 256×128`、`srcW=1280 srcH=720`、8 label、`icons` 8 个 `[left,top,w,h,ox,oy]`）。

### 3.2 type=4 粒子

- `MotionDoc.kt:242-264`：`type=4` = 粒子发射器；`prt.mask` 的 bit0..bit5 = `trigger/f/v/a/z/range`（`MotionDoc.kt:1296-1319`）。
- 全库扫描（按 JSON 解析 `type == 4` 的层，而不是正则）：**只有 `pm_title`（2 个发射器层 / 3 条 particleMotionList）与 `pm_skinship`（6 个 / 21 条）有粒子**；`pm_main / pm_dialog / pm_backlog / pm_help / pm_saveload / pm_select / pm_systemmenu` 全是 **0**。
- ours 的粒子只在 `steady()`（标题/菜单）里驱动：`updateParticles(...)` 唯一调用点 `StageRenderer.kt:14198`；ADV 分支 `drawFrameInner` 里没有任何粒子代码。⇒ **ADV 不画粒子与数据一致**。

### 3.3 立绘"表情"（差分 face）

- 数据：`c` 数组第 2 项 `"目_笑顔:口_笑顔"`（`pm01_01#100`），走 `drawChar → drawDiff`（`StageRenderer.kt:1462-1513, 1534-1548`），格子 = `diff.w+2 / diff.h+2`、列优先、源 +1（注释指 `basicpicture.nut:1805-1811`）。
- 口型替换：`lipFace()`（`1514-1531`）按 `vols` 三态换嘴型 —— 只在"本条语音的角色"或"场上只有一个角色"时生效（`1519`）。

### ✅ 已对齐

1. 触发条件（`.mtn` + showmode&1）与 ours 的烘焙判据一致。
2. 播放语义：60fps 帧号、播一次停住（`loopTime=-1`）、取 ≤t 的最后关键帧 —— 与 `work/pc_side_report.md:302-310` 的口径一致。
3. 落位基准 `(480+xpos, 272+ypos)` 与 `class=layer` 不吃 zpos 缩放（cameraMode 65 无 bit8）。
4. type=4 粒子不在 ADV 出现，ours 不在 ADV 画 —— 无差异面。
5. 立绘表情差分格子算法有脚本出处。

### ⚠️ 不一致 / 存疑

1. **`EMO_SCALE = 0.75` 的来源是"宽比"**：`960/1280 = 0.75`，但 `544/720 = 0.7556`（`emo.json: srcW=1280, srcH=720`）。均匀缩放取 0.75 会让 y 方向累计偏 4px（720×0.0056）。`work/pc_side_report.md:355` 把这条列为未解 #1（当时建议用"47×64 还是 35×48"的 bbox 判），我们现在选了 0.75 且**没留下 A/B 证据**。
2. **`y` 取反的依据是 `cameraMode & 64 = flipy`**（`world.nut:393-405`），但 PC 的 flip 是相对**相机空间**（`mtx.flipy()` 在 multiply 前后各一次），不是相对舞台中心 y=272。ours 用 `272 − y` 是"绕舞台中心翻"，两者只在相机无平移时等价。
3. `ox/oy` 的缺省：ours 取 `icon.originX/originY`（`889-890`，数据 `icon 0000 = [113,1,55,58,28,32]`），PC 的 `originX/originY` 语义是"图集格内的图形原点"，`pc_side_report.md:306` 支持，但没有逐像素验证。

### ❓ 需要什么证据才能定

| 问题 | 缺什么 | 怎么取 |
|---|---|---|
| 0.75 还是 0.7556 | 一次 PC 截图量 bbox | `pm01_07 *start` 的 PM_EM002（报告给的 bbox 47×64）→ 量出 35×48 就是 0.75 |
| flipy 的原点 | PC 内一处 ypos≠0 的情绪符号截图 | 同上场景，量相对头部/相对舞台中心哪个对 |
| 情绪符号与立绘的 z 序 | 一张"符号在角色后面"的 PC 图 | 找一帧符号和头发重叠的截图 |

---

## 4. 字形（图集 / 字号 / 行高 / 字距 / 颜色 / 汉化）

### 4.1 图集选择：PC 的 `findFont` 是"取最大够用的"，不是"取最接近的"

- `init.psb.m.json → root.fontList = ["textfont32","textfont24","textfont16","textfont12","textfont8"]`（注意：**没有 textfont48**，48 只在资源目录里存在）。
- `init.nut:430-444`：有 `init.root.fontList` 就用它，否则退回 24/16/8 三档；`FontInfo.entryFont` 按**降序**插入（`fontinfo.nut:29-41`）。
- `FontInfo.findFont(size)`（`fontinfo.nut:44-72`）：遍历降序表，**第一个 `value[0] >= size` 就 break** ⇒ 请求 24 拿到的是 **32**。

⇒ 推论：PC 的 24px 正文是用 **textfont32 图集缩放 0.75** 画的，不是 textfont24。ours 用 `textfont24` **1:1**（`MainActivity.kt:182-189`；`StageRenderer.drawTextRun`）。

实测两套表的度量差（`Android/assets/font_meta.json`，格式 `[x,y,w,h,advance,a,b,page]`）：

| 字 | textfont24 | textfont32 |
|---|---|---|
| A | w19 h24 adv**20** | w25 h32 adv**27** |
| あ | w23 h24 adv**25** | w31 h32 adv**34** |
| 0 | w17 h24 adv**19** | w23 h32 adv**25** |

`27 × 0.75 = 20.25` vs `20` ⇒ 每字差 0.25px；30 字一行差 7.5px。**这正是"折行位置偶尔和 PC 差一个字"的候选原因**。

### 4.2 字号 / 行高 / 字距

- 字号与行高**来自数据**，不是猜的：`pm_main.json → motioninfo` 里
  `{"name":"name","shape":"name","fontSize":16}` / `{"name":"message","shape":"message","fontSize":24,"lineHeight":36}`；
  ours 对应 `StageRenderer.kt:158-160 bodySize=24 / nameSize=16` 与 `ui_meta.json msgLineH=36`（`1088` 读它）。
- PC 的换算：`BasicRender` 构造里 `fontsize = toint(size*scale)`、`linespacing = toint((lineheight − size)*scale)`（`basicrender.nut:30-34`），本例 `linespacing = 36−24 = 12`；面板 scale = `getMsgScale() = 1.0`（`envplayer.nut:166-169`）。
- 文本区矩形也来自数据（不是写死）：`pm_main` 的 `message` 是 **type=1 层**，`coord[0,206], zx=45, zy=6`，type=1 的 1 单位 = 16px（`MotionDoc.kt:1459`）⇒ **720×96**，中心 `(480+0, 272+206)=(480,478)` ⇒ 左上 `(120,430)`；`name` 层 `coord[-302,130], zx=14, zy=1` ⇒ 224×16 @ `(66,394)`。二者与 `ui_meta.json` 的 `msg{120,430,720,96}` / `nm{66,394,224,16}` **逐像素一致**。
  ⇒ 行数上限 `floor(96/36)=2`（`StageRenderer.kt:1122`），即**这句对话最多两行**，是数据事实。
- 字距：取字形表的 **`width`（advance）**，不是 `w`（墨迹宽）：`advOf()`（`1288-1295`）、`drawTextRun`（`1344, 1401`）。PC 侧同一字段来自引擎 `::TextRender`（脚本层只给 option，无逐字 API）——**结论靠数据自证**：`"A" w=19 width=20`、`"," w=7 width=8`、`"あ" w=23 width=25` 这种 `w≠width` 就是字距与墨迹分离的证据（`width` 才是笔位增量）。
- 中文/日文全角字在 24px 表的 advance = **25**（`あ/記/中/国` 全是 25）× `720/25 = 28.8` ⇒ **每行 28 字**；16px 表 = 17，12px 表 = 13。

### 4.3 颜色

- 正文 `color = -131844` = `0xFFFDFCFC`（rgb 253,252,252，近白）；人名 `-9542556` = `0xFF6E6464`（rgb 110,100,100，灰）。
  ours：`StageRenderer.kt:1084-1095` 把 ARGB 拆成 `mr/mg/mbl` 交给 `drawTextRun`，最终进 `uColor`（`drawGlyph:1757`）。
- **没有 shadowColor**：`pm_main` 的 `message/name` 两个 shape 都没有 `shadowColor` 键，而 PC 支持它（`envplayer.nut:419-461` 的 `readedColor/readedShadowColor/shadowColor`）。⇒ 我们不加阴影是**对的**。
- `readedColor` 也不存在 ⇒ "已读/未读不同色"这套在本作**没有**（PC 的 `_setDefaultColor` 会 fallback 到 `color`）。

### 4.4 中文替换（汉化）对 PC 语义的影响

数据口径（本轮实测 `Android/assets/script/*.json`，716 个场景 / 23,082 行）：

| 项 | 数量 | 影响 |
|---|---|---|
| 含汉字 | **22,228 行（96.3%）** | 字库必须覆盖简体；22p 版 `font_body.bin` 共 **10,788** 个码位（`font_meta.json` 六个字号都是 10,788），只缺「吖」「囧」（`docs/字库版本对比.md` §5.1） |
| 含**字面** `\n` | **215 行** | 汉化用 `\n` 当换行标记；ours `setLine` 里 `body = text.replace("\\n","\n")`（`StageRenderer.kt:194`）。若 PC 不这么解释，那 215 行会画出反斜杠+n —— 反证：PC 实机跑了这套数据 |
| 含内联标记 `%NN/%C/%L/%R/%;` | 2 行（正文） | 正文几乎不用；系统文本（`pm_dialog` 等）才是主战场，已有 `stripSizeTag/splitAlignTag`（`StageRenderer.kt:2743-2775`） |
| 全角 advance 25 ≠ 字号 24 | — | 折行按 25 算，一行 28 字；换成日文原文同理，所以**汉化本身不改变折行规则**，只改变每行字数 |

**汉化真正带来的语义缺口是两条**：

1. **没有禁则（kinsoku）**：PC 的 TextRender 有 `kinsoku_max` / `word_break` 选项（exe 选项名表，见 `docs/未解决问题与工具位置.md` #20；`pm_dialog` 的 text shape 明确写了 `"textOption":{"word_break":true}`）。ours 的 `wrapText()`（`1297-1314`）纯按宽度硬断，标点会落在行首。
2. **缺字回退到 `？`**：`drawTextRun`（`1336-1341`）缺字时退 `？` 或 `?`。

### ✅ 已对齐

1. 字号 24 / 16、行高 36，全部来自 `pm_main.motioninfo`，不是经验值。
2. 文本区 720×96 @ (120,430) 与 224×16 @ (66,394) 由 type=1 层 × 16px 推出，与 `ui_meta.json` 完全一致。
3. 字距取 `width` 字段（`w≠width` 有数据自证）。
4. 正文只有一种颜色、没有阴影、没有"已读变色"。
5. 字库 22p 版 = 游戏内实际运行的 `font_body.bin`（SHA-256 三处相同，`docs/字库版本对比.md` §0）。

### ⚠️ 不一致 / 存疑

1. **图集选型**：PC 的 `findFont` 会把 24px 文本落到 **textfont32** 上（缩放 0.75），ours 用 textfont24 1:1。视觉相似但 advance 差 0.25px/字。
2. **无禁则**：标点可以在行首；PC 有 `kinsoku_max`。
3. `drawTextRun` 的纵向基准用字形表第 6 字段 `a`（`-gl[5]`，`1349`）：24px 表全员 `a=-2`、16px `-1`、12px `0` ⇒ 24→2、16→1、12→0（大致是「字号每大 8px 多沉 1px」，但 12px 是 0 ⇒ **不是严格线性**）。这**不是** PC 的基线语义（PSB 里 `b=22=d−2` 更像基线），但效果是个常数偏移，所以只是"1~2px 的行内位置"问题。
4. `drawMsgWin` 的行起点 `by + 1f + idx*lineH`（`1126`）里那个 `+1` 与 `dyG` 叠加 = 每行共 +3px，PC 无从对照。

### ❓ 需要什么证据才能定

| 问题 | 缺什么 | 怎么取 |
|---|---|---|
| textfont32 缩 24 是否成立 | 一张 PC 1:1 截图量一行墨迹宽 | PC 窗口设 960×544，量 28 个汉字的笔位总宽：700（25×28）还是 708？ |
| 禁则规则 | PC 的断行结果 | 取 20 行含标点的中长句，逐行比 PC/ours 的断点 |
| `a` 字段的真实语义 | `b=22` 是什么 | 反汇编 TextRender 的 BmpFont 解析（`work/_fc_fontA` 有全套 psb，可对照 FreeMote 的 BmpFont 规格） |

---

## 5. 混合 / blend

### 5.1 `bm` 在全库的实际分布（`Android/assets/motion/*.json`，正则 `"bm": N`）

```
pm_main.json          {"17":2, "21":18}      ← ADV 消息窗
pm_dialog.json        {"0":21}
pm_extra_memory.json  {"0":92}
pm_select.json        {"0":5}
pm_title.json         {"0":6, "17":28, "19":6}
pm_skinship.json      {"0":3, "17":21, "19":2}
其余（pm_saveload/pm_help/pm_backlog/pm_systemmenu/…）  无 bm
```

⇒ **ADV 里 `bm` 只有两种值**：`17`（加法）与 `21`（环）。`bm=19` 只在 `pm_title`(6) 与 `pm_skinship`(2)，**ADV 完全没有**。

`pm_main` 里 `bm` 的精确落点：

| 位置 | bm | icon | 语义 |
|---|---|---|---|
| `object.MSGWIN.motion.show.layer[1].frameList[0].content` | **17** | `0015` | 开窗那一下的白色加法层（`MSGWIN_org` 里同款 1 处） |
| `object.MSGWIN.motion.mes_ring1/2.layer[0].frameList[*].content` | **21** | `0012`/`0013` | 消息窗两条长循环装饰环（各 4/5 帧，共 18 处） |

### 5.2 `color` / MODULATE2X

- `pm_main.json` **没有任何 `color` 键**（本轮全树扫描：0 处）。
- `color` 只出现在 CONFIG / 四个 EXTRA 面板的 press/cursor（全库 132 帧，其中 110 个是 `color:-1` 纯白、22 个是 `0x666666FF/0x999999FF` tint）—— 注释里有完整统计：`StageRenderer.kt:14240-14245`。
- 语义：`bm` 的高 4 位 `0x10` = **MODULATE2X**，顶点色中性值 0x80，有效倍数 `2×c/255`（出处 `third_party/eluna/crates/eluna/src/emote.rs:3495-3504`，已在 `StageRenderer.kt:14248-14255` 引用）。ours 只对 CONFIG 行文字开这条（`isCfgRowOn()`，`14256-14261`），其它 `color:-1` 走 `bm=17` 加法（`blendFor()`，`14263-14271`）。
- ⇒ **对 ADV 无影响**（ADV 里没有 color 位）。

### 5.3 加法层（发光）在 ADV 的实际使用点

只有一处：**`MSGWIN/show` 的第 2 层（icon 0015、bm=17）**，即消息窗"滑上来"那一瞬间的白色高光，22 帧内消失。ours 通过 `blendFor → 17 → glBlendFunc(SRC_ALPHA, ONE)`（`14324`）实现，画在 `drawMsgWin` 的 `drawMotionParts` 里。

### ✅ 已对齐

1. `bm=17` → 加法（`StageRenderer.kt:14324`），与两次 A/B 吻合（注释 `14298-14299`）。
2. `bm=21` → 专门分支（`14306-14323`），有 `--ei bm21 0/1/2` 三档 A/B；默认"按 alpha 压暗"（`GL_ZERO/GL_ONE_MINUS_SRC_ALPHA`）。
3. 默认 `bm=16`（FreeMote `MmoBuilder.cs` 的 `DefaultFrameListContent`）→ `16&0x0F=0` → 走 alpha（`MotionDoc.kt:645-648`）。
4. `bm` 只有"帧上写了才生效"（`mask & 0x20000`），否则用默认 16 —— 与 `MotionDoc.kt:648-652` 一致。
5. `color` 也按 `mask & 0x200` 判定存在（`MotionDoc.kt:653-654`），不会把"没写"误当白副本。

### ⚠️ 不一致 / 存疑

1. `bm=21` 的方程**仍是猜的**（族实现，默认 `dst×(1−a)`）—— 见 §6.2 与 `docs/未解决问题与工具位置.md` #21。
2. `blendFor` 对"任意 `color:-1`"一律当加法（`14268`），只有 CONFIG 行文字被排除（`14267`）。这是**经验规则**，不是引擎规则（引擎看的是 `bm` 的高 4 位）。目前没在 ADV 出事，因为 ADV 无 color。

### ❓ 需要什么证据才能定

| 问题 | 缺什么 | 怎么取 |
|---|---|---|
| `bm` → 8 条混合表的索引换算 | 运行期 `[edi+0x19C]/[edi+0x1A0]` 的值 | 断点 `0x50A5C3 / 0x50A5DA`（`docs/未解决问题与工具位置.md` #21 已给地址） |
| `bm=21` 真正方程 | 同上 | 同上；另可 PC 截图量环的暗度 |

---

## 6. 已知未解（三件）+ 本轮新增

### 6.1 keywait 子层角度继承

**数据事实**（`pm_main.json → object.MSGWIN.motion.key_wait`，7 个 **独立** layer，各自一条时间线）：

```
keywait07  t=0  {acc:2, icon:"0008", mask:4096}          ← 沙漏出现
keywait07  t=30 {angle:179, coord:[1,-1,0], icon:"0008", mask:18}
keywait07  t=31 (无 content) → 这一层到此为止
keywait02  t=35 {coord:[1,0,0], icon:"0003", mask:2}
keywait03  t=39 … keywait04 43 / 05 47 / 06 51
keywait07  t=55 {icon:"0008", mask:0}                    ← 又回到 0008
```

⇒ `angle:179` 只属于 **keywait07 这一层**；keywait02..06 是**另外的层**，它们自己的帧里没有 angle。**层与层之间不存在继承**（引擎的层是独立播放器，见 `MotionDoc.kt:1164` 注释与 `pm_main` 的 `layer` 结构）。

**真正没定的是"同一层内，某帧没写 angle 时要不要沿用上一帧"**：ours `contentOf()` 读 `c.optDouble("angle", 0.0)`（`MotionDoc.kt:644`）⇒ **没写就归 0**，不沿用。PC 的 `mask` 是"本帧写了哪些属性"的位域（`MotionDoc.kt:637-638` 也这么认为），但"没写的属性是保持还是清零"没有源码证据。

**需要什么证据**：PC 逐帧截图/录屏，取 keywait07 在 t=30..31 这两帧 —— 若 t=31 之后 0008 仍保持 179°（画面上是上下颠倒）就说明"沿用"；若立刻正过来就是"清零"。因为 t=31 之后这层就没了，更实操的判据是找**别的**对象里"先转再停"的层（`pm_title` / `pm_skinship` 里更多）。

ours 现状：`drawMsgWait()`（`1223-1259`）自己不打 angle，靠 `MotionDoc.parts()` 给的 `p.angle`。

### 6.2 `bm=19` 的读法

- 逆向给的 8 条混合表、索引 = `(flags & 0x0F)`：idx0=SrcAlpha/InvSrcAlpha、idx1=SrcAlpha/One（加法）、**idx3=DESTCOLOR/InvSrcAlpha（乘算族）**。
- 但 2026-10-20 的 1:1 A/B（`wm size 960x670`）**推翻**了 `19→idx3`：alpha 版标题卡 MAE 2.384、乘算版 3.095（更差），且全幅变**亮**（与"乘算应更暗"相反）。
- 结论悬着 ⇒ ours 默认 `bm19Multiply=false`（走普通 alpha），`--ei bm19 1` 可切乘算（`StageRenderer.kt:14272-14300`）。
- **对 ADV 无影响**：`pm_main` 里 `bm=19` 出现 0 次；只有 `pm_title`(6) 与 `pm_skinship`(2)。
- **需要什么证据**：同 §5 的断点，抓一次 `bm=19` 时真正下发的 `{BLENDOP, DESTBLEND, SRCBLEND}` 三元组；或者在 PC 上把同一张贴图用 alpha/乘算/加法各渲染一次做像素直方图比对。

### 6.3 粒子 `range`

- `prt.mask` 的位定义：bit0 trigger / bit1 f / bit2 v / bit3 a / bit4 z / **bit5 range**（`MotionDoc.kt:1296-1319`）。
- `prt.range` = **出生散布半径**（不是间隔）：`MotionDoc.kt:248, 263-264, 1319`；缺省 **0**（`emotedriver_d` 零化后写死，注释 `MotionDoc.kt:248`）。
- 我们的数据：`pm_title` 的 `TITLE_MENU_BASE/cursor/レイヤ1` `prt.mask=22`（0b10110）**没有 range 位** ⇒ 半径 0 ⇒ 出生点就是发射器（`StageRenderer.kt:13736-13744`）；`pm_skinship` 的 `touch_effect` `mask=31`（0b11111）**也没有 range**（`StageRenderer.kt:9826`）。
- ⇒ "range 未解"目前**不影响任何可见画面**（两个包都不带这一位），属于"将来有数据才需要"。
- **需要什么证据**：一份 `mask & 32` 的粒子数据（本作 0 处）；或反汇编 `+0x4C` 的用法确认它是"半径"还是"半径比例"。

### 6.4 本轮新增的 4 条待证

| # | 问题 | 现状 | 需要的证据 |
|---|---|---|---|
| N1 | **高身材 CG/bg 的呈现方式** | ours 拉伸到 960×544（15 张图受影响，最夸张 1188→544） | PC 截图：`pm_ev030a` 那一段显示的是**中段 544 行**（居中裁）还是别的 |
| N2 | **blacktrans 到底是"瞬黑+hold"还是"淡到黑"** | PC：`btLayer = BackLayer(base, color)` 优先级 **10000000**、全不透明（`envsystem.nut:262-269`）；随后 `startTransition` 只淡 `transcaptured`（旧抓屏，被黑幕盖住，`469-492`）。照字面读 = **瞬黑→等 time→瞬切**。ours 是三角 alpha 淡入淡出 + 前半段重画旧舞台（`StageRenderer.kt:752-760, 812-815`） | PC 录屏一行 `bt:1000` 的台词（如 `pm01_01` 第 64 行 `"bt":1000`），看是硬切还是渐变 |
| N3 | **`msgwin.resetProps.zoom = 70`** | 未使用（我们 1:1 画，多轮截图对得上） | Ghidra 断点 `MotionPanelLayer::setScale`，看 `EnvMessage` 传的 scale |
| N4 | **`trans.bgcolor`** | 数据里常见 `"bgcolor":-1`（`pm01_08` 的 ev 对象）⇒ `4278190080` 按位或 `-1` ⇒ `0xFFFFFFFF`（**白**）。ours 黑幕恒黑（`drawSolid(...,0,0,0,a)`） | PC 截图：带 `bgcolor:-1` 的 blacktrans 是白闪还是黑？ |

---

## 7. 汇总待证清单

| # | 问题 | 现在知道什么 | 还需要什么 | 优先级 |
|---|---|---|---|---|
| 1 | 高身材 CG/bg 拉伸 | 15 张图 >544 高；ours 全图压缩 | PC 截图 1 张（`pm_ev030a`） | **高**（影响成段剧情） |
| 2 | blacktrans 形态 | PC 脚本读出来是"瞬黑" | PC 录屏 1 行 | **高**（12 行 bt + 486 处 data，观感差很大） |
| 3 | textfont32 缩 24 | findFont 取最大够用 | PC 1:1 截图量笔位总宽 | 中 |
| 4 | 禁则 kinsoku | ours 硬断 | 20 行断点对比 | 中 |
| 5 | zoomx SinAction / rotate | zoom 颤动 70 对象（140 键对）/ rotate 3 对象，全丢 | PC 逐帧量幅度 | 中 |
| 6 | EMO_SCALE 0.75 vs 0.7556 | 宽度比 0.75 已用 | PC 量 bbox | 中 |
| 7 | keywait 同级层 angle 继承 | 逐帧读到 0 | 别的对象里"先转再停"的层 | 低 |
| 8 | bm=19 / bm=21 方程 | 开关就位 | 断点 0x50A5C3/0x50A5DA | 低（ADV 不涉及 19） |
| 9 | 粒子 range | 数据不带该位 | 有 range 的数据或反汇编 +0x4C | 低 |
| 10 | msgwin zoom=70 | 未用 | setScale 断点 | 低 |

---

## 8. 本轮可复跑的探针

```bash
# ① 动作键全量分布（109 个 scn / 77,654 个带 class 对象）
#   遍历 GUI/资源/scenario/*.txt.scn.m.json，取 o.action 的键对（action 是 [[k,v],…]）
node -e "..."

# ② 各 motion 包的 bm 分布
grep -o '"bm": *[0-9]*' Android/assets/motion/*.json | sort | uniq -c

# ③ textfontN 的度量对照（含 advance 与 page）
node -e "const j=require('./Android/assets/font_meta.json');console.log(j.textfont24.codes['A'],j.textfont32.codes['A'])"

# ④ 高身材图清单
node -e "const m=require('./Android/assets/image_meta.json');Object.entries(m).filter(([k,v])=>v.ih>544).forEach(([k,v])=>console.log(k,v.iw+'x'+v.ih))"
```

**关键数据文件索引**

| 文件 | 用途 |
|---|---|
| `GUI/资源/scenario/classlist.scn.m.json` | 16 个类的 `level / cameraMode / absoluteBase / msgwinMode / resetProps` |
| `GUI/资源/config/init.psb.m.json` | `SCWIDTH/SCHEIGHT`、`fontList` |
| `Android/assets/motion/pm_main.json` | 消息窗 3 个对象（MSGWIN/MSGWIN_org/NAMEWIN）、`motioninfo` 字号行高、`bm` 落点 |
| `Android/assets/ui_meta.json` | 由 pm_main 推出的 `msg/nm/tiers/win` 矩形 |
| `Android/assets/font_meta.json` | 六套图集的 `[x,y,w,h,adv,a,b,page]` |
| `Android/assets/emo.json` + `webp/motion/emotion.psb.m/tex-texture.webp` | 情绪符号 8 label + 图集 |
| `work/script_src/{envsystem,envenv,world,envplayer,fontinfo,init,basicrender}.nut` | 层序/相机/字体/黑场 |
| `work/pc_side_report.md` | 情绪符号、blacktrans、未解清单（§6/§8） |
