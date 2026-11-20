# 消息窗（MSGWIN）装饰环 mes_ring1 / mes_ring2 绘制机制调查报告

> 只读调查，未修改任何代码/文档。所有探针脚本与中间产物在 `work/_ringtmp/`。
> 数据源：`Android/assets/motion/pm_main.json`（8,420 行，UTF-8 无 BOM）、
> PC 脚本 `work/script_src/*.nut`（41 个）、引擎侧 `Android/emotedriver.dll`（x86，ImageBase 0x10000000）、
> `Plastic Memories.exe`（PE32，ImageBase 0x400000）、上游逆向实现 `Android/third_party/eluna/crates/eluna/src/emote.rs`。

---

## 0. 结论速览（先给答案，证据链在 A–D）

| 问题 | 结论 | 置信度 |
|---|---|---|
| 环是谁画的 | **引擎（`EnvMessage`）播 `MSGWIN/normal` 时，作为 `meswin` 层（`stencilType=1`）的 `type=3` 子层自动实例化并循环播放**。不是脚本叠的，也不是"normal 里没有环" | 高（数据 + 脚本 0 引用 + 引擎实例化语义） |
| "normal 12 层里没有 ring" 的说法 | **错的**。12 是**顶层 `layer[]` 的个数**；两条环是 `layer[0]=meswin` 的 `children`。该状态的**绘制槽位是 14 个**（`priority.content` 有 14 个下标、`layerIndexMap` 有 14 个键），环占 1、2 号 | 高（`pm_main.json:1609-1637`） |
| 裁剪怎么做 | **真正的 D3D9 模板缓冲（stencil buffer）**：`meswin`（`stencilType=1`）先用自己的贴图 + **alpha test（ALPHAREF=0x40，ALPHAFUNC=GREATER）** 把"窗形剪影"写进模板，其**后代**（两条环）再用 `FUNC=EQUAL` 只在模板内成像 | 高（详见 B：反汇编现场 + 数据 + eluna 语义） |
| 裁剪边界 | 是 `tex/0015` 的**像素级剪影**（上下各带大斜切角的六边形轮廓，alpha>64/255 处才进模板），所以边缘**贴着对话框的斜边**；不是矩形，也不是柔边 alpha 遮罩 | 高（贴图实测 alpha 轮廓 + ALPHAREF=64） |
| 混合 | `bm=21` = `0x15`：高半字节 `0x10`=MODULATE2X 纹理路径；低半字节 `5` → 混合表 **row5 = (BLENDOP=REVSUBTRACT, DESTBLEND=ONE, SRCBLEND=SRCALPHA)** ⇒ `dst' = dst − src·src.a`（**减色/压暗**），alpha 通道 row5 = (ADD, ONE, ZERO) | 高（表字节已本机核对，见 C.2） |
| 环的 color / opa | 帧上**都没写**：`color` → 因 `bm&0xF0==0x10` 取中性 `0x808080FF`（=1.0×）；`opa` → 默认 255（=1.0）。数据里没有 0.5 | 高（数据 + `emote.rs:2445/2980-3007`） |
| 环的 0.5 是哪来的 | 来自**不透明度继承**：`meswin` 写 `opa=128`，其 `inheritMask=0x20007FC` 含 **bit10（0x400）=继承不透明度**。但"父层自身 opa 是否计入继承值"**未定**（见 C.4） | 中 |
| 角度/时机 | 环**一进 normal 就一直转**，与 `key_wait` 无关（key_wait 是另一条独立的 70 帧实例层）。ring1 +360°/696 帧 ≈ **+31.03°/s**；ring2 −360°/600 帧 = **−36.00°/s**（反向） | 高 |

---

## A. 环由谁画（结论 + 证据链）

### A.1 数据：环是 `meswin` 的 `type=3` 子层

`Android/assets/motion/pm_main.json` → `object.MSGWIN.motion.normal`（块起 `:1173`）：

```
1173:         "normal": {
1180:           "lastTime": 1,
1181:           "layer": [{
1182:               "children": [{                        ← 环在这里（meswin 的 children）
1185:                   "frameList": [{
1187:                       "content": {
1188:                         "coord": [-229.0,-45.0,0.0],
1189:                         "icon": "mes_ring1",
1190:                         "mask": 524290,
1191:                         "motion": { "mask": 0, "timeOffset": 0 },
1195:                         "src": "MSGWIN"
1197:                       "time": 0, "type": 2
1206:                   "label": "mes_ring1",
1212:                   "stencilType": 0,
1214:                   "type": 3                          ← 3 = 嵌套另一个对象的某个状态
1215:                 },{
1222:                         "icon": "mes_ring2",
1223:                         "mask": 524290,
1239:                   "label": "mes_ring2",
1245:                   "stencilType": 0,
1247:                   "type": 3
1248:                 }],
1251:               "frameList": [{
1252:                   "content": {
1253:                     "coord": [0,206,0.0],
1254:                     "icon": "0015",
1255:                     "mask": 1026,
1256:                     "opa": 128,
1257:                     "src": "tex"
1268:               "label": "meswin",
1274:               "stencilType": 1,                      ← 模板写入者
1276:               "type": 0
1277:             },{
```

> 关键读法：`layer[]` 顶层确实是 **12** 条（meswin / テキストwin / fuchi×4 / triangle×2 / name / message / key_wait / show），
> 但绘制槽位是 **14**：

```
1609:           "layerIndexMap": {
1610:             "fuchi_down_left": 5,      1611: "fuchi_down_right": 7,
1612:             "fuchi_up_left": 4,        1613: "fuchi_up_right": 6,
1614:             "key_wait": 12,           1615: "mes_ring1": 1,       1616: "mes_ring2": 2,
1617:             "message": 11,            1618: "meswin": 0,
1619:             "name": 10,               1620: "show": 13,
1621:             "triangle_left": 8,       1622: "triangle_right": 9,
1623:             "テキストwin": 3
1624:           },
1629:           "priority": [{
1630:               "content": [13,12,11,10,9,8,7,6,5,4,3,2,1,0],   ← 14 个槽位
1631:               "time": 0, "type": 1
```

所以绘制顺序 = 0,1,…,13 = **meswin → ring1 → ring2 → テキストwin → fuchi(4…7) → triangle(8,9) → name → message → key_wait → show**。
环被夹在 `meswin`(opa=128) 与 `テキストwin`(同 `0015`、opa 缺省 255) 之间 —— 这一点对 C/E 很重要。

环的 `type=3` 目标状态就是同一个对象里的两个长循环状态：`pm_main.json:914-1000`（mes_ring1）、`:1001-1099`（mes_ring2），
两者 `loopTime=0`（`:982`、`:1081`）⇒ 只要父状态在播，环就无限循环。

### A.2 环在其它窗口状态里也在（同一挂法）

| 状态 | `layerIndexMap` 槽位 | 数据位置 |
|---|---|---|
| `hide` | meswin=1, **mes_ring1=2, mes_ring2=3** | `pm_main.json:567-568`；children 在 `:106-166` |
| `normal` | meswin=0, **1 / 2** | `:1615-1616` |
| `show` | **mes_ring1=8, mes_ring2=9** | `:2225-2226`；children 在 `:1663-1720` |
| `MSGWIN_org/hide` | **1 / 2**（同一个 meswin 挂法） | `:2657-2713`、`:2806-2807` |
| `MSGWIN_org/show` | **8 / 9** | `:3669-3722`、`:3805-3806` |

`show`（22 帧）里环在 **t=12** 才出现（`pm_main.json:1663` 一带），
同时 `meswin` 的 `opa` 从 t=12 的 0 走到 t=20 的 128 —— 这两件事同步，构成环的"淡入"。
`hide`（11 帧）里 `meswin` 在 t=5 换成 `icon 0009` 且 `opa=0`（`pm_main.json:201` 那个带环的 meswin 层：`t=5 icon=0009 opa=0`）。

### A.3 脚本：0 引用

- 41 个 `.nut` 全文搜 `ring`（不区分大小写）**没有一处**是指环（命中全是 `string`/`tostring`）。
- 脚本唯一按层名操作消息窗的地方是**等待三角**，不是环：
  - `work/script_src/override.nut:14604`：`local _mot = _panel.mplayer.getLayerMotion("key_wait");`
  - `override.nut:14608`：`_mot.setCoord(this.msgAreaLeft + _render.getRenderCurX(), this.msgAreaTop + _render.getRenderCurY());`
  - `override.nut:14666-14670`（`onMotionStop` 里再摆一次）。
- 消息窗的加载与状态切换全在引擎类 `EnvMessage`（脚本只继承）：
  - `work/script_src/envplayer.nut:2869`：`this.msg.openMotion("motion/pm_main.psb");`
  - `envplayer.nut:538-557`：`msgon()` → `local motion = time > 0 ? "show" : "normal"; this.playWait(motion) / this.play(motion)`
  - `envplayer.nut:560-585`：`msgoff()` → `play("hide")`
  ⇒ **进 normal/show 的那一刻起，引擎就把 `normal` 的整棵层树（含两条 `type=3` 环）实例化并推进时钟**，脚本不参与。
- `override.nut:8`：`this.System.setMaskMode(1);`（只在 `spec == "win"` 时）—— 可能是打开"模板遮罩"总开关，
  但**没有证据**把它和 `emotedriver.dll` 里的 `[this+0x270]` 开关对上（见 D/未定）。

### A.4 对象自己的脚本钩子也没有环

`pm_main.json:18-37` 的 `motioninfo`：

```
18:  "motioninfo": ["count",0,{ "cond": "mplayer.chara==\"MSGWIN\"" },
20:    "onStart","@function(motion){count=0;printf(\"start\\n\");setVariable(\"nameVisible\",getNameVisible());getMsgArea();}",
21:    { "color": -9542556, "filter": "nameFilter", "fontSize": 16, ... "name": "name", "shape": "name", "type": "text" },
28:    { "color": -131844, "filter": "textFilter", "fontSize": 24, ... "name": "message", "shape": "message", "type": "text" }],
```

只有名字/正文两块文本 + `getMsgArea()`，**没有任何环相关逻辑**。

> 几何复核（用 `motion-data-probe` 的 `motion_parts.js --recurse`）：
> `meswin rect=32,412,896,132` / `ring1 rect=36,245,430,376`（中心 251,433）/
> `ring2 rect=299,437,279,302`（中心 438,588）。
> ⇒ ring1 上沿在窗顶之上 167 px、下沿出屏 77 px；ring2 有 195 px 在屏外。
> **不加裁剪时两环必然大面积溢出窗口**（这也是我们历史上"环满屏"的来历）。

---

## B. 裁剪/模板的确切机制

### B.1 数据：只有 `meswin` 带 `stencilType=1`，环是它的后代

- `pm_main.json:1274` `meswin: "stencilType": 1`（同层 `type: 0`，图标 `tex/0015`，`opa=128`）。
- 两条环自身 `stencilType: 0`（`:1212`、`:1245`），但它们是 `meswin` 的 `children`（`:1182`）。
- 全库统计（我扫了 12 个 `pm_*.json` 的全部层，共 4,069 层）：
  `stencilType` 分布 = **{0: 4056, 1: 11, 5: 2}** —— 本作只用了 **phase 1** 和 **1+复合遮罩(0x4)**。
  11 处 = `pm_main` 的 7 个 `meswin`（normal 1 / show 1 / **hide 2（两层同名 `meswin`）** / MSGWIN_org.hide 2 / MSGWIN_org.show 1）+ `pm_skinship` 的 `close_button` 4 处
  （`ringmr`/`レイヤ1`，`type=12`，各带一个子环 `ring`/`ringl`）；2 处 = `curtain` 的 `mask`（`stencilType=5`）。

### B.2 `stencilType` 枚举（位域，出处逐条）

上游 `Android/third_party/eluna/crates/eluna/src/emote.rs`（对原生 `sub_103390C0` / `sub_10353CF0` 的复刻，带注释）：

| 位 | 含义 | 出处 |
|---|---|---|
| `stencilType & 0x3` | **phase**（模板阶段）；type-12 wipe 反向时 1↔2 互换 | `emote.rs:2293` `let stencil_phase = ctx.stencil_type & 0x3;`；`:5867-5880` `phase = match phase { 1 => 2, 2 => 1, ... }` |
| `stencilType & 0x4` | **复合遮罩 owner**（配 `stencilCompositeMaskLayerList`，按 alpha 纹理实现，是**另一条**通路） | `emote.rs:2294-2295`、`:2651-2662`、`:1464-1470` |
| `stencilType != 0` | 该层 **stencil-ready**：可作为后代的"模板祖先"（原生 `LayerInfo+717/+724`） | `emote.rs:5804-5814`（"\+724 points to the nearest stencil-ready ancestor"）、`:5860-5863` |
| 后代带 `parent_mask_path` 时 pass=`Filtered` | 被祖先的遮罩裁剪的分支 | `emote.rs:2301-2302` |

**关键语义（本项目最容易踩错的一条）**：裁剪**不是**靠"读取者自己写 `stencilType=2/3`"，
而是**"谁是谁的后代"**：`stencil_parent_path` 取**最近的 stencil-ready 祖先**（`emote.rs:5827-5834`）。
所以两条环 `stencilType=0` 依然被 `meswin` 裁 —— 因为它们在 `meswin.children` 里。

### B.3 引擎确实用 D3D9 模板缓冲（本机反汇编实证）

`Android/emotedriver.dll`（ImageBase 0x10000000，`.text` 文件偏移 0x400 ↔ RVA 0x1000）里
有一整套 `SetRenderState`（虚表 `+0xE4`）发 **D3DRS_STENCIL*** 的现场：

**① 开场/写模板前置（VA 0x100577EF 起）**

```
10057809  call [ecx+0xac]                 ; SetTextureStageState(...)
10057812  6a01   push 1
10057814  6a34   push 0x34                 ; D3DRS_STENCILENABLE = 1
10057819  ff91e4000000  call [ecx+0xe4]   ; SetRenderState
10057822  6a01   push 1
10057824  6a35   push 0x35                 ; D3DRS_STENCILFAIL  = 1 (KEEP)
10057832  68ff000000  push 0xff
10057837  6a3a   push 0x3a                 ; D3DRS_STENCILMASK  = 0xFF
10057845  6a01 / 6a07                    ; ZENABLE = 1
10057855  6a01 / 6a17                    ; ZFUNC   = 1 (NEVER)
1005786b  6a0f   push 0xf                 ; 读旧 ALPHATESTENABLE → [edi+0x38c]
10057881  6a19   push 0x19                ; 读旧 ALPHAFUNC       → [edi+0x390]
10057896  6a18   push 0x18                ; 读旧 ALPHAREF        → [edi+0x394]
100578a6  6a0f   push 0xf → 1             ; ALPHATESTENABLE = 1
100578b6  6a19   push 0x19 → 5            ; ALPHAFUNC = 5 (GREATER)
100578c4  6a40   push 0x40
100578c6  6a18   push 0x18                ; ALPHAREF = 0x40 = 64
```

⇒ **模板是"逐像素剪影"**：只有 `texAlpha × 层opa > 64/255` 的像素才会被写进模板。
`meswin` 平时 `opa=128`、`0015` 主体 `alpha≈160…181`，乘积 ≈ 0.31…0.36（79…92）> 64 ⇒ 主体全部进模板；
而 `0015` 的斜切角/边缘 alpha 掉到 0 ⇒ 不进模板。
`hide` 到 `opa=0` 时乘积 = 0 < 64 ⇒ **模板整片失效 ⇒ 环自动消失**（不需要另外做环的淡出）。

**② 施模板画（VA 0x10057C30 起的函数，`[this+0x270]==0` 分支）**

```
10057cd2  6a01   push 1 / push 0x37      ; STENCILPASS  = 1 (KEEP)
10057ce2  6a01   push 1 / push 0x36      ; STENCILZFAIL = 1 (KEEP)
10057cf2  6a03   push 3 / push 0x38      ; STENCILFUNC  = 3 (D3DCMP_EQUAL)
10057d04  push [esp+0xc] / push 0x39      ; STENCILREF   = 参数
10057d14  6a00   push 0 / push 7          ; ZENABLE = 0
```
同函数收尾处（0x10057D20-0x10057D5C）把 `ALPHATESTENABLE/ALPHAFUNC/ALPHAREF` 从 `[this+0x38c/0x390/0x394]` **还原**。

**③ 写模板（VA 0x10057AE0 起的函数，`[this+0x270]==0` 分支）**

```
10057be3  6a03   push 3 / push 0x38      ; STENCILFUNC  = 3 (EQUAL)
10057bf5  push [esp+0xc] / push 0x39      ; STENCILREF
10057c05  6a08   push 8 / push 0x37      ; STENCILPASS  = 8 (DECR)
10057c15  6a08   push 8 / push 0x36      ; STENCILZFAIL = 8 (DECR)
```
（`DECR` 计数式写入 = 支持"多层模板叠加去重"，这正是 `close_button` 里 `ringmr`+`レイヤ1` 两个模板层的用法。）

> 这条链使 B 的结论从"数据推测"升级为"引擎实证"：`stencilType` **就是** D3D9 模板缓冲流程，
> 而不是我们用 alpha 图近似的那套。

### B.4 我们现在的做法（对照）

`StageRenderer.kt`：

- `msgWinMaskTex()`（`:1339-1393`）：把 `MSGWIN/normal` 的部件（`EX484` 起只留 `meswin`，`:1351`）
  用 `Canvas` 烘成 960×544 的 **alpha 遮罩**，并且把 alpha 归一化：
  `na = if (a >= 102) 255 else (a * 5)`（`:1359`）—— 这是**柔边**遮罩，与引擎的"alpha>64 二值模板"不同。
- `drawMsgRings()`（`:1401-1438`）：`msgWinClip=true`（默认，`:3120`）时走 GL 模板：
  ```
  1424  glEnable(GL_STENCIL_TEST)
  1427  glColorMask(false,false,false,false)
  1428  glStencilFunc(GL_ALWAYS, 1, 0xFF)
  1429  glStencilOp(KEEP, KEEP, REPLACE)
  1430  glDisable(GL_BLEND)
  1431  drawMotionParts("pm_main", parts, 1f, dyOff, 1f)     ← 画 meswin 写模板
  1432  glColorMask(true,true,true,true)
  1433  glStencilFunc(GL_EQUAL, 1, 0xFF)
  1435  drawMotionParts("pm_main", rings, 1f, dyOff, alpha)  ← 画环
  ```
  **问题**：`:1431` 的 shader 没有开 alpha discard（`uCut` 默认 0，`StageRenderer.kt:352/360`：
  `if (uCut > 0.5 && c.a < 0.02) discard;`）⇒ 整个 `0015` 四边形都被 `REPLACE` 成 stencil=1
  ⇒ **模板是一个 896×132 的硬矩形**（正好 32,412-928,544），不是窗形。
  这就是用户看到的"裁剪边缘不像 PC 那样贴着对话框边缘"的直接原因。
- 另外 `uCut` 的阈值是 `0.02`，即便打开也和引擎的 `64/255≈0.251` 不同（差 12 倍），边界会往外多一圈。

---

## C. 混合与透明度

### C.1 环层的确切数值（数据原文）

`pm_main.json:922-965`（`MSGWIN/mes_ring1.ring1`）：

```
926:  {"content": {"bm": 21, "icon": "0012", "mask": 131072, "src": "tex"}, "time": 0, "type": 3}
935:  {"content": {"angle": 180, "bm": 21, "coord": [1,1,0.0], "icon": "0012",
                "mask": 131090, "src": "tex"}, "time": 348, "type": 3}
946:  {"content": {"angle": 360, "bm": 21, "icon": "0012", "mask": 131088, "src": "tex"}, "time": 695, "type": 3}
956:  {"content": {"bm": 21, "icon": "0012", "mask": 131072, "src": "tex"}, "time": 696, "type": 3}
```

| 项 | ring1 (0012) | ring2 (0013) |
|---|---|---|
| `bm` | **21**（每帧都写，`mask` 位 0x20000） | **21** |
| `color` | **无**（`mask` 无 0x200） | **无** |
| `opa` | **无**（`mask` 无 0x400） | **无** |
| `bp` | 无 | 无 |
| icon 矩形 / 锚点 | 430×376 @(1,1)，origin (215,188)（正中心） | 279×302 @(433,1)，origin (140,151)（正中心） |
| 贴图实测 | 着墨 12.4%，RGB≈(192,193,193)=0.755，着墨平均 alpha 178，强像素 234 | 着墨 15.1%，RGB≈(158,158,158)=0.62，平均 alpha 127，强像素 206 |

> `mask` 是**属性存在位**（我这轮把 12 个包 6,114 帧全统计了一遍，见 `work/_ringtmp/maskbits.js`）：
> `0x1=ox/oy, 0x2=coord, 0x4/0x8=fx/fy, 0x10=angle, 0x20/0x40=zx/zy, 0x200=color, 0x400=opa,
> 0x800=ccc, 0x1000=acc, 0x2000=zcc, 0x4000=scc, 0x8000=occ, 0x10000=cp, 0x20000=bm, 0x80000=motion`。
> ⇒ 环**没有写 color / opa**，这不是"写了但我们没读"。

### C.2 `bm=21` 到底是哪条方程（本机字节级核对）

混合表两份，我直接从文件里读字节验证过（`work/_ringtmp/blend.py`）：

- **PC 用的**（`Plastic Memories.exe`，6 行×6 dword @VA 0x6A3AC8 / RVA 0x2A3AC8 / 文件 0x2A24C8）：
  列序 `[BLENDOP, DESTBLEND, SRCBLEND, BLENDOPALPHA, DESTBLENDALPHA, SRCBLENDALPHA]`
  ```
  row0  (1, 6, 5,  1, 6, 2)   ADD / INVSRCALPHA / SRCALPHA   → 标准 alpha（无 bm 的缺省）
  row1  (1, 2, 5,  1, 2, 1)   ADD / ONE / SRCALPHA           → 加法（bm=17）
  row2  (3, 2, 5,  1, 2, 1)   REVSUBTRACT / ONE / SRCALPHA   → 减色
  row3  (1, 6, 9,  1, 2, 1)   ADD / INVSRCALPHA / DESTCOLOR  → 乘算族（bm=19）
  row4  (1, 2, 10, 1, 2, 1)   ADD / ONE / INVDESTCOLOR       → 滤色
  row5  (3, 2, 5,  1, 2, 1)   REVSUBTRACT / ONE / SRCALPHA   → 同 row2
  ```
- **emotedriver.dll 的 8×3 版**（VA 0x1007DCF0 / 文件 0x7CCF0）前 6 行 `(op,dst,src)` 与上表**逐值相同**
  （row5 = `03 02 05` = `REVSUBTRACT, ONE, SRCALPHA`）。

索引换算：`bm & 0xFF0F` 当行号 —— 依据 `work/_pc_re.md:60-62`：
DLL RVA `0x10056f64 and esi,0xF0`（高半字节 → 纹理级路径）、`0x10056f76 and ebx,0xFF0F`（低半字节 → 表索引）、
消费点 `0x1005716f lea esi,[ebx+ebx*2]`（行距 3 dword）。
本作所有 `bm` 都 < 0x100（实测全库分布 `{0:130, 17:51, 19:8, 21:18}`，缺省 16 一次都不写），所以 `bm & 0xFF0F == bm & 0x0F`：

| `bm` | 行 | 方程 | 对环的含义 |
|---|---|---|---|
| 16（缺省） | 0 | `src·a + dst·(1−a)` | 普通 alpha |
| 17（0x11） | 1 | `src·a + dst·1` | 加法（`MSGWIN/show` 的白闪用它，`pm_main.json:1773` `"bm":17`；`MSGWIN_org/show` 同，`:3351`） |
| 19（0x13） | 3 | `src·dst + dst·(1−a)` | 乘算族（标题网格线） |
| **21（0x15）** | **5** | `dst·1 − src·src.a` | **减色/压暗**，alpha 通道 `dstA' = src.a` |

⇒ `bm=21` 的环 = **"用环贴图把背景压暗"**（`src` 是 0.62~0.755 的灰线，`a` 是线自身的 alpha）：
一个"强像素"(a≈0.92, RGB 0.755) 在 0.5 不透明度下压暗约 **0.35**；
在 1.0 不透明度下压暗约 **0.69**（几乎全黑）。

### C.3 缺省值：`color` 不是 0，`opa` 是 255

`emote.rs:2980-3007`（`frame_content_colors`）：
```
let blend_mode = content.field_u32("bm").unwrap_or(0x10);
if no color: return if (blend_mode & 0xF0) == 0 { [0xFFFFFFFF;4] } else { [0x8080_80FF;4] };
```
`emote.rs:357-362`（`blend_mode`）："the low nibble selects the D3D blend equation; high nibble 0x10 selects MODULATE2X texture color"；
`emote.rs:3271`：`let neutral = if (frame.blend_mode & 0xF0) == 0x10 { 128.0 } else { 255.0 };`

⇒ 环（`bm=21`，含 0x10）的顶点色中性值是 **`0x808080FF`**，即 **1.0×（不是 0.5×）**；
若按"直接乘 color/255"实现会变成 0.502 倍 ⇒ 整体偏暗一半。我们目前没有给环上 color，所以这一条**暂时没踩到**，
但一旦给 `bm` 带 0x10 的层补色就会踩。
`opa` 缺省：`emote.rs:2445` `let opa_raw = content.field_f32("opa").unwrap_or(255.0);` ⇒ **255**。

### C.4 那个 0.5 从哪来 —— 「继承不透明度」，但**有一处未定**

- 数据：`meswin` 写 `opa=128`（`:1256`），`inheritMask = 33556476 = 0x20007FC`（`:1266`）。
  `0x7FC` 含 **bit10 (0x400) = 继承不透明度**：`emote.rs:2324` `inherit_opacity: (inherit_mask & (1 << 10)) != 0`、
  `emote.rs:2144-2154`（`sub_10331060`："A layer multiplies the selected inheritance source only when bit 0x400 is set"）。
- **未定**：这个"继承源"里是否已含**父层自身**的 `opa`。
  - `eluna` 的实现是**不含**：`prepare_child_inherit_source`（`emote.rs:2960-2978`）在**应用本层 opa 之前**
    就把 `ctx.opacity_multiplier` 存成源，本层 opa 只在 `build_sprite` 时乘上（`emote.rs:3082`）。
    ⇒ 按 eluna 语义，两条环的不透明度 = **1.0**。
  - 注意：`normal` 里两个**实例层**本身也没有 opa（`mask=0x80002` 只有 coord+motion，见 `:1190/1223`），
    所以 0.5 只可能来自 `meswin` 这一路的继承。
  - 我们的 `MotionDoc` 是**含**：`MotionDoc.kt:1083/1067` 把 `opaMul * (c.opa/255)` 传给子状态，
    `:1093` `p.opa = opaMul * (c.opa / 255f)` ⇒ 环的 `Part.opa = 0.5`。
    （这正是一批旧注释里"环 opa=0.5"的出处 —— 是我们自己的口径，不是数据。）
- **需要什么证据才能定**：原生 `sub_10331060`（`emote.rs` 注释点名）的反汇编，看它存进"继承源"的是
  `opa/255` 之后的值还是之前的值；或 PC 上把 `meswin` 的 `opa` 改一半（改包/内存）比环的暗度变化。
  一帧 PC 消息窗截图也能间接判：按 1.0 算环的压暗量 ≈0.69（近黑），按 0.5 算 ≈0.35（深灰）。

### C.5 还有一层"被面板二次衰减"（PC 的环为什么那么淡）

PC 的绘制顺序是 `meswin(0.5) → ring1 → ring2 → テキストwin(1.0，同一张 0015)`（见 A.1）。
`tex/0015` 主体 alpha ≈ 0.63…0.71 ⇒ 环压暗出来的效果**又被上面这层面板按 ~63~71% 的覆盖率盖回去**，
最终只剩下 **~30%** 的可见对比度。
我们现在是"整窗画完再补两条环"（`StageRenderer.kt:1267-1270`，EX438b 的结论）⇒ 环完全裸露在最上层，
所以"透明度感觉不对"是**顺序 + 混合 + 继承**三件事叠出来的，不是单一系数。

---

## D. 角度与时机

### D.1 关键帧（数据原文）

`MSGWIN/mes_ring1`：`lastTime=696`（`:921`）、`loopTime=0`（`:982`）、单层 `ring1`：

| 帧号 | 内容 | 说明 |
|---|---|---|
| 0 | `bm=21, icon=0012`（无 angle） | 采样时 angle 取缺省 **0** |
| 348 | `angle=180, coord=[1,1,0]`（`mask=0x20012`） | 顺带 1 px 平移 |
| 695 | `angle=360`（`mask=0x20010`） | |
| 696 | `bm=21`（无 angle） | 末帧；无 content 的 `:963` 之后是尾帧保持 |

`MSGWIN/mes_ring2`：`lastTime=601`（`:1008`）、`loopTime=0`（`:1081`）、单层 `ring2`：

| 帧号 | angle |
|---|---|
| 0 | （无）⇒ 0 |
| 150 | 270 |
| 300 | 180 |
| 450 | 90 |
| 600 | （无 ⇒ 0） |
| 601 | 无 content（保持） |

### D.2 角度插值规则（决定"转多快、往哪边"）

引擎按**最短路径**插角：`emote.rs:4312-4329`（`lerp_angle_degrees`，注明 recovered from `sub_103A4D10`）：

```rust
let delta = target - a;
if delta > 180.0 { target -= 360.0; } else if delta < -180.0 { target += 360.0; }
let value = lerp(a, target, t);
value.rem_euclid(360.0)
```

于是：
- **ring1**：0→180（差 = 180，不触发）→ 180→360（差 = 180）。
  两段斜率 180/348 = **0.5172°/帧** 与 180/347 = **0.5187°/帧**（几乎匀速），
  整周期 696 帧 ⇒ 平均 **+0.5172°/帧 = +31.03°/s**（60 fps；11.60 s 一圈）。
- **ring2**：0→270 的原始差 = **+270 > 180 ⇒ 目标改为 −90** ⇒ 0→−90；之后 270→180、180→90、90→0 各 −90。
  三段都是 −90/150 = **−0.6000°/帧 = −36.00°/s**（lastTime=601 ⇒ 10.02 s 一圈，**反向**，比 ring1 快约 1.16 倍）。
- 末帧没有 angle ⇒ 引擎 "next frame 无 content 就停下、不插值"（`emote.rs:3800-3812`），
  值停在 360 / 0（同余），**接环不跳**。
- 每一帧采样都是"从原生缺省重建"（`emote.rs:3756-3759`："Each serialized frame is decoded from native defaults;
  frame contents are not accumulated across history"）⇒ **没有跨帧粘滞**，环每圈都从同一相位开始。
  我们 `MotionDoc.kt:732-738` 的 `ma()` 已实现同样的 ±360 规则（EX419），这点是对上的。

### D.3 时机：一直转，而且**跟 key_wait 无关**

- 两条环状态 `loopTime=0`、`lastTime=696/601` ⇒ **只要 `MSGWIN` 在 `normal`/`show`/`hide`，环就在循环转动**。
  不是"只在等待输入时转"。
- `key_wait` 是**另一条实例层**：`normal` 的槽位 12，实例 `MSGWIN/waiton`（`pm_main.json:1542-1574`），
  `waiton.lastTime=2`，其内部 `wait` 再实例 `MSGWIN/key_wait`（`lastTime=70, loopTime=0`，7 个 `keywait01..07`）
  —— 即"沙漏翻面 + 7 格刻度"的等待标记，位置由脚本 `setCoord` 贴到当前笔位（`override.nut:14604-14609`）。
  它和环**没有数据关联**。
- 环的时钟起点 = 进入 `normal` 的那一刻（`type=3` 实例的 `motion.timeOffset=0`）。
  连续对话时窗口停在 `normal` 不动 ⇒ 环**跨台词连续转**，不会每句重置；
  只有走 `hide`（开菜单/收窗）再来 `show/normal` 才归零。
- `show` 里环到 **t=12** 才出现（`:1663` 一带），与 `meswin` 的 `opa` 从 0 起步同帧。

---

## E. 要和 PC 一致，需要改哪几处（具体到函数/字段）

> 按"改动收益 ÷ 风险"排序。全部只描述，未落码。

### E.1 `MotionDoc`：把 `stencilType` 读进来，并给后代挂"模板祖先"

1. 新增解析（`MotionDoc.kt` 的 `parts()`（`:1338`）→ `sample()`（`:912`）→ `emitLayer()`（`:978`）这条链里加字段）：
   ```kotlin
   data class Part(... , var stencilWriter: Boolean = false,   // 本层 stencilType != 0
                            var stencilPhase: Int = 0,          // stencilType and 3
                            var clipOwner: Int = -1)            // 最近 stencil-ready 祖先在 out 里的下标
   ```
   读 `L.optInt("stencilType", 0)`（数据键名就是 `stencilType`，见 `pm_main.json:1274`）。
2. `emitLayer(...)` 增加一个 `clipOwner: Int` 形参，语义与 `opaMul` 完全平行：
   本层 `stencilType != 0` 时，**本层自己**用上层 `clipOwner`（`meswin` 自己不被自己裁），
   **其 children / type=3 子树**用 `clipOwner = 新分配的下标`。
3. 判据出处：`emote.rs:5804-5830`（`+724` = 最近 stencil-ready 祖先；且父必须是 type 0/3/10/12 才有 DFI）、`:2322-2334`。

### E.2 `StageRenderer.drawMsgWin()`：环回到数据给的槽位，别再"整窗之后补画"

- 删掉 `:1267` 的 `if (p.label != "ring1" && p.label != "ring2")` 过滤，以及 `:1270` 的 `drawMsgRings(ringParts, ...)` 收尾补画。
- 改成"按 `Part.clipOwner` 分组 flush"：遍历 `baseParts`，遇到 `clipOwner >= 0` 且与当前不同就
  `flush(); stencilPass(ownerParts);` 再画这些环；一组画完 `glDisable(GL_STENCIL_TEST)`。
  对 `normal` 而言就是 **meswin → [stencil: ring1, ring2] → テキストwin → …**（= `priority` 0..13）。
- `:1215-1247` 那段"自己用 `msgRingT0`/`ringEl` 重算两个角度再覆盖 `p.angle`"可以删：
  `parts()` 里 `instanceClock()`（`MotionDoc.kt` `instanceClock`）已经给 `type=3` 子状态独立时钟，
  `ma()` 也已是 ±360 最短路径 ⇒ `p.angle` 本来就是对的（多算一次只是把相位换成另一个基准）。

### E.3 `StageRenderer.drawMsgRings()`：模板必须跟着贴图 alpha 走，并改用引擎阈值

```
现状 :1427-1431  glColorMask(false…); glStencilFunc(ALWAYS,1); glStencilOp(KEEP,KEEP,REPLACE);
                 glDisable(BLEND); drawMotionParts(parts /*=meswin*/, 1f, dyOff, 1f)
需要 :1427-1431  glColorMask(false…); glStencilFunc(ALWAYS,1); glStencilOp(KEEP,KEEP,REPLACE);
                 glDisable(BLEND); drawMotionParts(parts, 1f, dyOff, 1f, cut = 0.251f)
```
- `drawMotionParts`（`:13754`）目前没有 `cut` 形参，得加一个并透传到 `drawQuad(..., cut=…)`（`:1830` 已有 `uCut`）。
- `uCut` 的着色器判据在 `:360`：`if (uCut > 0.5 && c.a < 0.02) discard;` —— **阈值要能调**（建议改成 uniform
  `uCutThr`，写模板时传 **64.0/255.0 = 0.2509**，与 `emotedriver.dll` VA `0x100578c4` `ALPHAREF=0x40` 一致）。
  只把 `uCut=1` 打开、阈值仍是 0.02，边界会比 PC 大一圈（斜切角处尤其明显）。
- `glStencilFunc(GL_EQUAL, 1, 0xFF)` 与引擎一致（`0x10057cf2 push 3 / push 0x38`），保留；
  `glStencilOp(KEEP,KEEP,KEEP)` 与引擎一致（`0x10057cd2/0x10057ce2 push 1`），保留。
- 模板缓冲区有没有 8 bit：`:401-402` 已打印 `stencilBits`（历史日志 = 8），OK。

### E.4 `msgWinMaskTex()`：退居调试，别再进默认路径

- 引擎侧没有"alpha 遮罩乘算"这回事（`bm=21` 是 REVSUBTRACT，不是 dst·mask）。默认路径只走模板；
  `msgWinMaskTex()`（`:1339-1393`）与 `uMaskMul`（`:1826`）保留给 `--ei ringclip 0` 做对照即可。
- 顺带：`:1351` `msgWinMaskParts = parts.filter { it.label == "meswin" }` 的取值是**对的**
  （只有 `meswin` 是 `stencilType=1`，`テキストwin` 是 0），这条结论保留。

### E.5 `setBlend()`：`bm=21` 收敛成唯一一条方程

```
现状 :14588-14595  21 -> when(bm21Mode) { 1 -> REVERSE_SUBTRACT + (SRC_ALPHA, ONE)
                                       2 -> (ZERO, ONE_MINUS_SRC_ALPHA)   ← 默认，错
                                       else -> alpha }
需要 21 -> { glBlendEquation(GL_FUNC_REVERSE_SUBTRACT); glBlendFunc(GL_SRC_ALPHA, GL_ONE) }
```
- 这条 = D3D `(BLENDOP=REVSUBTRACT, DESTBLEND=ONE, SRCBLEND=SRCALPHA)` ⇒ `dst' = dst − src·src.a`。
  GL 的 `glBlendFunc(src, dst)` + `REVERSE_SUBTRACT` 算的是 `dst·dstFactor − src·srcFactor`，
  所以 `(SRC_ALPHA, ONE)` 正好对上（`bm21Mode=1` 就是它，只是历史上被判"太黑"）。
- `bm21Mode=2`（`dst·(1−a)`）**不是**表里的任何一行，应删除默认；它的暗度还取决于背景亮度
  （亮背景过暗、暗背景过浅），这正是"透明度不对"的一部分。
- "太黑"的正确解释与修法在 E.6/E.2：不是因为方程，而是因为 (a) 环画在了最上层没被 `テキストwin` 覆盖、
  (b) 0.5 继承被算了两次/一次的问题（C.4 未定）。**先按 E.2 改顺序再评估**，不要再用 `ringLight` 硬压。
- `ringLight`（`:14567`，现默认 1.0）建议删除或只在调试里保留：它是纯手调系数，没有引擎依据。

### E.6 透明度的口径：把"继承"这件事显式化

- `MotionDoc.kt:1067/1083/1093` 的 `opaMul * (c.opa/255f)` 现在把**父层自身 opa** 也传进子树，
  于是环拿到 0.5。C.4 说这是**未定**项，建议：
  - 加 `@Volatile var inheritSelfOpa = false`（默认按 eluna 语义 = 不含父层自身 opa）；
  - `sample()` 里按开关决定传给子树的 `opaMul`；
  - 用 `--ei inhopa 1` A/B，实测对比"环的暗度"，用 PC 截图定档。
- 若最终确证"含父层 opa"，则环的 `Part.opa` = 0.5，**其它层（`テキストwin`/`fuchi`/`triangle`）也会跟着变 0.5**
  —— 这会同时改变整个对话框的观感，必须一起回归（别只盯环）。

### E.7 清理：把"历史结论"里被推翻的两条注释改掉（**只改注释，不改行为**）

- `StageRenderer.kt:1410-1413`（EX453）称"PC 参照图里两个刻度环整片盖在场景上 ⇒ 原版不做窗内裁剪"。
  **该参照图 `_shots/ex423/ring9_cmp.png` 上下两半都是我们自己的两版**，`docs/adv/01-text.md:447` 已经自我更正。
  这条注释是现在默认 `msgWinClip` 要不要开的唯一"依据"，属于**误引**。
- `StageRenderer.kt:1265-1266`（EX438b）"环要画在面板之上、按加法画才是原版的浅色发光环" —— 与数据（`bm=21`=REVSUBTRACT）矛盾。

### E.8 验收（可量化的三张图）

1. **裁剪边界**：`--ei msgdbg 1` 抓一帧，把 `0015` 的 alpha>0.25 剪影与环的可见区域做 XOR 叠图，
   差异像素应只剩边缘 1~2 px（现在的硬矩形会差出一整条直角边）。
2. **混合**：在纯白底/纯黑底两种场景各取一点环的 RGB，与 `dst − src·a` 的预测对比（误差 < 3/255）。
   预测值可用 C.1 的贴图统计算：强像素 a≈0.92、src≈0.755。
3. **角度**：连拍 60 帧，量环上某刻度的角位移 = 0.517°/帧（ring1）/ −0.600°/帧（ring2），相位关系恒定。

---

## F. 未定清单（明确写"未定"）

| # | 未定项 | 现状 | 需要什么证据 |
|---|---|---|---|
| 1 | 父层自身 `opa` 是否进入"继承不透明度" | eluna 说**不**；我们 `MotionDoc` 说**是**（环 = 0.5） | 原生 `sub_10331060` 反汇编；或 PC 侧改 `meswin.opa` 看环暗度 |
| 2 | `stencilType` 的 phase **2 / 3** 语义 | 本作 4,069 层里 **0 处**使用（只有 1 和 5）⇒ 对 ADV 无影响 | 若将来接 `pm_skinship` 的 `stencilType=5`（复合遮罩）才需要 |
| 3 | 引擎 `[this+0x270]` 的 0/1 开关是什么 | 反汇编里两对 begin/end 函数按它分派；值来源未追 | 追 `mov [reg+0x270],imm` 写点；怀疑与 `System.setMaskMode(1)`（`override.nut:8`）有关 |
| 4 | 环在 PC 上的真实观感（多暗、边缘多贴） | **本轮没有可用的 PC 抓帧**：唯一被引用的"PC 参照"是我方两版 | 一张 PC 消息窗截图（960×544 或 1280×720 都行），或用户认可的录屏 |
| 5 | `テキストwin` 的 opa 到底几成 | 数据无 opa（=255），继承值同 #1 | 同 #1 |
| 6 | 环是否也受 `System.setMaskMode` 影响（关闭时是否不裁） | 无证据 | 动态断点/改包实验 |

---

## G. 复现命令（本轮实际跑过的）

```powershell
cd <工作区>
# 1) 展开 MSGWIN/normal（含 type=3 子层，出矩形）
node .dsh\skills\motion-data-probe\scripts\motion_parts.js Android\assets\motion\pm_main.json ^
     --obj MSGWIN --state "MSGWIN/normal" --recurse --frames 4
# 2) stencilType 全库分布（0:4056 / 1:11 / 5:2）
node work\_ringtmp\stencil_scan.js
# 3) 帧 mask 位 ↔ content 键 的对应（6114 帧）
node work\_ringtmp\maskbits.js
# 4) 混合表字节核对（exe @0x2A3AC8 / dll @0x7CCF0）
& "<bundled python>" work\_ringtmp\blend.py
# 5) D3D 状态扫描（找 DRSTATE 0x34..0x3B）
& "<bundled python>" work\_ringtmp\d3dscan2.py
# 6) 贴图实测（0012/0013 颜色与 alpha、0015 剪影）
& "<bundled python>" work\_ringtmp\probe1.py ; & "<bundled python>" work\_ringtmp\probe3.py
```

中间证据文件：`work/_ringtmp/icon_0012_2x.png`、`icon_0013_2x.png`、`panel_alpha2x.png`、
`dis_stencil.txt`（0x100577E0…0x10057D5C 反汇编）。
