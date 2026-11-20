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

## F. 追加：PC 截图实测（`work/_pc_ring_ref.png`）+ 不透明度继承的反汇编

> 输入：`work/_pc_ring_ref.png`，961×561，繁体中文版第 003 行（"早上好！ 我是新入职的员工水柿司！"）。
> 探针 `work/_ringtmp/pc*.py`、`re*.py`；证据图 `work/_ringtmp/band_mid.png`、`overlay_rings.png`、
> `grid_left.png`、`grid_mid.png`、`tex0015_hp.png`、`blendfn.txt`。

### F.0 先定标：这张图与 960×544 舞台是 1:1，偏移 ≈ (+3, +6)

| 特征 | 数据/贴图 | 截图实测 | 推出 |
|---|---|---|---|
| 顶部白边 | — | 行 0..9 恒为 242（`row 0 [3,243,241]`…`row 9`），行 10 起才是画面 | 纵向偏移 d ≈ **+6…10** |
| 面板实体（`meswin` = stage 32,412,896,132） | 顶边 stage y=412 | `x=450/500/550` 三列的台阶都在 **y≈421-423** | d ≈ +9…11（含 0015 顶边 1 px 高光） |
| 正文起点（`message` 面积层 left/top=**120,430**，见 `override.nut:14638-14644 getMsgArea()`） | x=120 / y=430 | 首字"早"墨迹左沿 ≈ x=125、字顶 ≈ y=440 | b ≈ **+3…5**，d ≈ **+6…10** |
| 面板宽度 | 896 px | 实测 x 26…930 ≈ 904 px | 缩放 **1.00**（不是 0.75、不是 1.33） |

⇒ 截图 = 舞台 **1:1**（横向 +3~5 px、纵向 +6~10 px）。下面"应该在哪儿"都按这个变换算。

### F.1 【关键实测】这两条环在 PC 上**看不见**（可见贡献 ≤ 2/255）

**方法**（`work/_ringtmp/pc18.py`、`pc22.py`，可复核）：
1. 残差 `res = lum − median(lum,13)`（正值 = 比邻域暗）；另一路先按"相邻行取平均"消掉 2 px 周期网格；
2. 用环贴图（`tex#000/0012`、`0013`）的 **alpha 图**当模板，按 `k = Σ(a·res)/Σ(a²)` 最小二乘拟合
   "墨迹像素平均被压暗多少灰阶"；
3. 搜索 `scale 0.94…1.21`、`dx,dy ∈ ±16…24`；ROI 只取面板内**正文行以下**（y 466…542, x 44…920）避开文字；
4. 同一模板做 300 次随机落位的 **placebo**，用 p95/max 当噪声底。

| 模板 | 极性 | 最佳 k（灰阶） | placebo p95 | placebo max | n |
|---|---|---|---|---|---|
| 0012（ring1） | 压暗 | **+1.54** | +0.94 | +1.74 | 2986 |
| 0012（ring1） | 变亮 | +1.69 | +0.69 | +2.43 | 2783 |
| 0013（ring2） | 压暗 | **+1.40** | +1.12 | +1.80 | 2466 |
| 0013（ring2） | 变亮 | +1.29 | +0.57 | +1.58 | 2630 |

⇒ 最佳解全部落在噪声底（≈1 灰阶），**没有椭圆形的环状结构**。全屏搜索（不限面板、步长 6 px，`pc19.py`）
最大值也只有 0012 k=1.95、0013 k=4.97（后者落在 CG 顶部那个圆形吊顶结构上），远低于"环存在"应有的量级。

**代公式反解有效 alpha**（合成顺序见 F.3）：

```
Δ_ink = T · α_eff · (1 − a_textwin)
  T        = 环贴图 RGB ≈ 0.755（0012 强像素 alpha 234/255 = 0.918）
  a_textwin= 0015 主体 alpha ≈ 0.663
  α_eff=0.5（父层 opa 计入）   → Δ = 0.755·0.918·0.5·0.337 = 0.117 → 29.8/255
  α_eff=1.0（父层 opa 不计入） → Δ = 0.755·0.918·1.0·0.337 = 0.234 → 59.6/255
  实测 Δ ≤ 2/255              → α_eff ≤ 0.0078/0.234 ≈ 0.034
```

| 假设 | 预测 Δ_ink | 实测 | 结论 |
|---|---|---|---|
| 环 α_eff = 0.5（继承**含**父层 opa） | **29.8 / 255** | ≤2 | **否掉（差 15 倍）** |
| 环 α_eff = 1.0（继承**不含**父层 opa） | **59.6 / 255** | ≤2 | **否掉（差 30 倍）** |
| 环 α_eff ≤ 0.03（≈ 没画 / 被裁没） | ≤1.8 | ≈1 | **唯一与像素相容** |

> **所以"0.5 还是 1.0"对可见结果没有影响**：两种都预测一个清楚的深灰环，而 PC 上什么都没有。
> 真正要解释的是环**为什么没被画出来 / 被裁没了**（F.6 三个假设）。
> 用户说的"几条很淡的弧"若确实存在，幅度也只有 1–2/255（α_eff ≈ 0.01–0.03）——这个量级更可能是
> **CG 透过 ~30% 透明面板**（面板下正是黄色坡道与白色窗口的弧形结构）。

### F.2 面板总不透明度与 `テキストwin` 的 opa（用贴图网格的衰减反推）

0015 自带一层 **2 px 周期**的网格（`tex0015_hp.png`：只有网格 + 边缘高光，**没有任何弧线**）。
网格的颜色调制在合成后按"面板总覆盖率"衰减 ⇒ 比较贴图内与截图内的网格幅度即可反推覆盖率。

```
贴图 0015 主体 rows30..100 / x100..800：|g[y]−g[y+1]| 均值 = 19.17        （网格幅度基准）
截图 面板内 4 块（y470..540；x 120..300 / 470..610 / 620..900 / 760..915）
                                       = 13.85 / 15.80 / 13.88 / 13.21 → 中位 13.87
      面板外（x 936..960 / 0..24，纯 CG）= 6.34 / 0.86 → 中位 3.60
      正交扣掉 CG ⇒ panel-only = 13.39 → 衰减因子 = 13.39/19.17 = 0.699（CG 先按覆盖率折算则 ≈0.72）
```

| 假设 | `factor = a₁(1−a₂)+a₂`，`a=opa·0.663` | 与实测 0.70–0.72 之差 |
|---|---|---|
| 只有一份面板（0.663） | 0.663 | +0.04 |
| **`meswin` 0.5 + `テキストwin` 1.0** | **0.775** | **−0.06** |
| 两份都 0.5 | 0.553 | **+0.16（明显不符，排除）** |
| 两份都 1.0 | 0.886 | −0.17 |

⇒ **`テキストwin` 的 opa ≈ 1.0**（数据里确实没写 opa 字段 ⇒ 缺省 255），
且"兄弟链继承把上一层自身 opa 也算进来"这条被排除（否则会得到 0.553）。
面板总覆盖率定在 **0.70–0.78**。

### F.3 PC 的合成顺序与环的"二次衰减"

```
S（CG/背景）
 ├─ ① meswin      icon 0015  a₁ = 0.5·texA ≈ 0.331  → P₁ = S(1−a₁) + C·a₁
 ├─ ② ring1/ring2 bm=21 REVSUBTRACT, α_eff           → R  = P₁ − T·α_eff
 ├─ ③ テキストwin  icon 0015  a₂ = 1.0·texA ≈ 0.663  → OUT = R(1−a₂) + C·a₂
 └─ ④ fuchi×4 / triangle×2 / name / message / key_wait / show（不再影响环）
```

⇒ 环的可见量 = `T·α_eff·(1−a₂)`，只剩 **33.7%**（其余被 ③ 那层面板盖回去）。
这就是"环比数据算出来的暗得多"的原因 —— **不是** `opa` 小，而是**顺序 + 那层 1.0 的面板**。
（也解释了 EX288–292"REVSUBTRACT 太黑"：当时环画在最上层，既没有 ③ 的 0.66 覆盖、也没有 ① 的底衬。）

### F.4 `bm=21` 的高位：确实走 MODULATE2X，但**不影响行号**（反汇编实证）

`Android/emotedriver.dll`（ImageBase 0x10000000），混合函数入口 0x10056F50：

```
10056f54  8b5c2410        mov  ebx,[esp+0x10]        ; arg = bm（flags 字）
10056f5c  8bf3            mov  esi,ebx
10056f64  81e6f0000000    and  esi,0xF0              ; 高半字节（不右移）
10056f70  899f78020000    mov  [edi+0x278],ebx       ; bm 逐层存下来
10056f76  81e30fff0000    and  ebx,0xFF0F            ; ← 只清 bit4..7
10056f95  85f6            test esi,esi
10056f97  7433            je   0x10056FCC           ; 无高位 → 另一条路
10056f99  83fe10          cmp  esi,0x10
10056f9c  0f8585000000    jne  0x10057027
10056fa2  8b4704          mov  eax,[edi+4]           ; ← (bm&0xF0)==0x10：MODULATE2X 纹理级分支
10056fa5  6a07 / 6a01 / 6a00                       ; 三次 SetTextureStageState
10056fae  ff910c010000    call [ecx+0x10C]
…
1005716f  8d345b          lea  esi,[ebx+ebx*2]       ; esi = 3·(bm & 0xFF0F)
10057172  ff34b5f0dc0710  push [esi*4+0x1007DCF0]    ; BLENDOP  ← 行号 = bm & 0xFF0F
10057179  68ab000000      push 0xAB                  ; D3DRS_BLENDOP
1005718a  ff34b5f4dc0710  push [esi*4+0x1007DCF4]    ; DESTBLEND
10057191  6a14            push 0x14
1005719f  ff34b5f8dc0710  push [esi*4+0x1007DCF8]    ; SRCBLEND
100571a6  6a13            push 0x13
```

对 `bm = 21 = 0x15`：

| 量 | 值 | 后果 |
|---|---|---|
| `bm & 0xF0` | **0x10** | 走 MODULATE2X 纹理级分支 → 顶点色中性值取 **0x808080FF = 1.0×**（`emote.rs:2980-3007 / 3271`） |
| `bm & 0xFF0F` | **0x05** | 行号 = **5** → `(BLENDOP=REVSUBTRACT, DESTBLEND=ONE, SRCBLEND=SRCALPHA)` |
| 高位副作用 | 只改纹理级路径与中性色 | **不参与行号选择**（0x10 被 `and 0xFF0F` 清掉） |

⇒ 上一轮结论成立：`bm=21` = REVSUBTRACT，顶点色 **1.0×**。
（若哪天给这类层补 `color` 却按 `c/255` 直乘，会整体暗一半；环目前没写 `color`，还没踩到。）

### F.5 `inheritMask` 位解码：找到"0x400 → 内部 0x200"，但**消费者的写入点没定位**

**(a) 键名解析点**：`"inheritMask"`（VA 0x1007D624）被 `push` 于 **0x10035C66 / 0x10035C7B**
（与 `"opa"` 的解析点 0x10037532 同一族）。

**(b) 位重映射函数**（入口 0x1006ABF0；`edx`=inheritMask，`ecx`=内部标志字）：

```
1006abf4  f6c201          test dl,1     ; → ecx = 0x10
1006abfc  f6c204          test dl,4     ; → ecx |= 8
1006ac04  f6c208          test dl,8     ; → ecx |= 4
1006ac0c  f6c210          test dl,0x10  ; → ecx |= 2      ← 角度
1006ac14  f6c220          test dl,0x20  ; → ecx |= 1
1006ac1d  be000c0000      mov  esi,0xC00
1006ac24  23c6 / 3bc6     and eax,0xC00 ; cmp eax,0xC00
1006ac29  7508            jne  0x1006AC33
1006ac2b  81c900030000    or   ecx,0x300         ; 0x400 与 0x800 同时置位
1006ac33  f7c200080000    test edx,0x800
1006ac3b  81c900010000    or   ecx,0x100         ; 0x800 → 内部 0x100
1006ac43  f7c200040000    test edx,0x400
1006ac4b  81c900020000    or   ecx,0x200         ; ← 0x400 → 内部 0x200
1006ac51  8bc1            mov  eax,ecx
```

⇒ `inheritMask` bit10（0x400）在引擎内部是 **0x200**（同时置 0x800 则 0x300）。这确认了"bit10=不透明度继承"，
也给后续找消费者提供了抓手。

**(c) 不透明度的乘法点**（0x100443C0 起，与 `0x437F0000`=255.0 同段）：

```
100443ec  f30f5e0518e00710  divss xmm0,[0x1007E018]
100443fc  f30f100d18e00710  movss xmm1,[0x1007E018]
1004441c  f30f59c1          mulss xmm0,xmm1
10044420  f30f594214        mulss xmm0,[edx+0x14]      ; ← × 继承来的不透明度因子
10044425  0f2fc8            comiss xmm1,xmm0           ; 与 255 比较 + clamp（cmovbe）
```

⇒ 最终不透明度 = **本层 opa × [inherit+0x14]**。乘法点确实存在、且"乘一个继承因子"。
**但 `[edx+0x14]` 的写入点本轮没定位到**（0x10044160–0x10044460 内没有对 `[reg+0x14]` 的 `movss`；
写入点在调用者或另一函数里）⇒ **父层自身 opa 是否计入 = 未定**。

**需要什么证据**：① 对 `[obj+0x14]` 下内存写入断点（PC 侧动态）；
② 或找出调用 0x1006AB67 / 0x1006ABF0 的父函数，顺"内部标志 & 0x200"找到把本层最终不透明度写进
子层继承槽的那条 `movss`。

### F.6 环为什么在 PC 上不可见 —— 三个待证假设

| # | 假设 | 支持 | 反对 | 怎么证 |
|---|---|---|---|---|
| **H1** | **模板把环整片裁掉了**：写模板用 `FUNC=EQUAL ref`+`DECR`，施模板也用 `EQUAL ref`；两边 ref 相同 ⇒ 覆盖区 stencil=ref−1、测试失败 ⇒ 只有**未被覆盖**的像素能画 | 写/施两个函数的 ref 都来自同一个栈参数（0x10057BF5 与 0x10057D04 都是 `push [esp+0xC]`）；写函数把 `DECR` 同时放在 PASS **和** ZFAIL；begin 段设了 `ZENABLE=1 / ZFUNC=NEVER` ⇒ 实际走 ZFAIL 分支 | 若真是"反向"，环会画到面板**外面**（CG 上），实测全屏也没有 | 抓两次 `STENCILREF` 实参；或改包把 `meswin.stencilType` 改 0 看环是否出现 |
| **H2** | **`meswin` 下面的 `type=3` 嵌套播放器根本没被创建**（引擎限制/缺陷） | PC 的 `MSGWIN` 是引擎 `EnvMessage` 专用播放器，可能只注册了部分状态 | `waiton→key_wait` 也是 `type=3` 链且**可见**（截图里沙漏清楚，x≈830-850/y≈420-450） | 改包：把两条环从 `meswin.children` 挪到顶层再截一张 |
| **H3** | `bm=21` 实际落到"不画"的一行 | 历史上有过 `idx5=(ADD,ONE,ZERO)` 的读法 | 本轮用 exe 原始字节核对：row5=`03 02 05`（REVSUBTRACT/ONE/SRCALPHA），不是 ZERO | 动态抓 `[edi+0x19C]/[edi+0x1A0]`（0x50A5C3/0x50A5DA）实参 |

三者指向同一个实验：改包分别做 **①摘掉 children ②stencilType 改 0 ③挪到顶层**，各截一张 PC 图。
这是分辨 H1/H2 的唯一办法（静态已到极限）。

### F.7 窗的斜切形状 vs 0015 的 alpha 剪影（Q5）

0015 的剪影（`alpha>64` = 该写进模板的边界；texX/texY 为贴图内坐标，换到舞台要 +32 / +412）：

| texY | alpha>0 的 x | alpha≥128 的 x |
|---|---|---|
| 0 | 326…569 | 375…520 |
| 1 | 274…621 | 306…589 |
| 2 | 235…660 | 259…636 |
| 3 | 202…693 | 223…672 |
| 5 | 146…749 | 163…732 |
| 10 | 34…861 | 46…849 |
| 20 | 0…895 | 0…895 |
| 65（中线） | 4…891 | 4…891 |
| 120 | 16…879 | 26…869 |
| 125 | 120…775 | 135…760 |
| 130 | 274…621 | 306…589 |
| 131 | 326…569 | 375…520 |

⇒ 形状 = **上下各一条极浅的斜边**（中间 x≈448 最高，向两端在 20 px 内沉到底），左右两端是**尖角**；
不是矩形，也不是大圆角。斜率 ≈ 20/450 ≈ 0.044（**2.5°**）。

截图里量到的"面板上沿"在 x=60…720 一律 **y≈421-423**（±2 px），**看不到这 20 px 的下沉** ——
因为 0015 顶边那 1 px 高光 + 两条 `fuchi`（stage 6,401,307,23 与 646,401,307,23，正好覆盖 x 6…313 / 646…953）
把斜边遮住了，唯一露出的中段（x 313…646）本来就在最高点、下沉量 ≈ 0。
⇒ **这张图无法验证斜切**；但 0015 的轮廓数值是确定的：按 `alpha>64` 写模板 ≈ 比"可见边缘(alpha>0)"内缩 1–2 px。

### F.8 建议（给实现）

1. **别再调 `ringLight` 去"拟合 PC"**：这张 PC 图里环的可见贡献 ≤ 2/255，0.45 / 0.7 这类人工系数没有依据。
   若一定要一个与本图数值一致的系数：**`ringLight ≈ 0.03`（α_eff ≈ 0.03）**；
   更诚实的做法是 **默认不画（`msgWinRings=false`）**，等拿到"环确实可见"的 PC 帧再开。
2. **`テキストwin` 的 opa = 1.0**（F.2 实测）⇒ 面板是"0.5 一份 + 1.0 一份"，我们 `drawMsgWin` 用一个 `wt` 乘全窗
   没有区分，应按层各自 opa（数据：`meswin` opa=128，`テキストwin` 无 opa）。
3. **`bm=21` 固定 REVSUBTRACT + `glBlendFunc(SRC_ALPHA, ONE)`**（F.4 已钉死行号与方程），删掉 `bm21Mode=2` 默认。
4. **顶点色中性值 0x808080FF = 1.0×**（`bm&0xF0==0x10`），不要按 `c/255` 直乘。
5. 将来若要打开环：顺序必须 **`meswin`(0.5) → 环 → `テキストwin`(1.0)**，模板必须**逐像素**（`ALPHAREF=0x40`），
   不能是整四边形 —— 否则就是"环满窗全可见"，与本轮实测的 PC 图像差 30 倍。

### F.9 本轮新增产物

| 文件 | 内容 |
|---|---|
| `work/_ringtmp/band_mid.png` | 面板带 60..130 灰阶拉伸（2×），看结构与网格 |
| `work/_ringtmp/overlay_rings.png` | 把预测椭圆（r=0.875 / 0.96）叠在拉伸图上，人工核对"有没有弧" |
| `work/_ringtmp/grid_left.png` / `grid_mid.png` | 带坐标网格的放大（三角标、沙漏、正文位置） |
| `work/_ringtmp/tex0015_hp.png` | 0015 高通：**只有网格 + 边缘，没有弧**（排除"面板自带弧"） |
| `work/_ringtmp/blendfn.txt` | 0x10056F40–0x100571C0 反汇编（bm 分派 + 混合表取用） |
| `work/_ringtmp/pc*.py` | 截图测量探针（标定 / 拉伸 / 匹配滤波 / placebo / 网格衰减） |
| `work/_ringtmp/re*.py` | `inheritMask` 键与位重映射、不透明度乘法点的定位脚本 |

---

**更正声明（针对上一轮 F.1）**

> **F.1「环看不见」那条按【证据不足，不予采信】处理**：单张抓帧受半透明叠加、压缩与抓帧时机影响，
> 1–2/255 量级的东西不可据此下结论。F.1 只保留两条**可复用**的东西：
> ① 该图与 960×544 舞台的标定（b≈+3…5、d≈+6…10，缩放 1.00）；
> ② 面板网格衰减法（F.2）测出的"面板总覆盖率 0.70–0.72、`テキストwin` ≈ 1.0"。
> 环**是否可见**不作为结论；环怎么被画出来，见下面的 G 节（纯代码/数据）。

---

## G. type=3 子层 / 模板代数 / 顺序与混合（纯代码与数据）

> 本章只写 VA + 指令、文件:行号 + JSON 片段。凡静态到不了的，直接写"需要动态断点（地址 + 读什么）"。
>
> **PE 映射（本章所有 VA 换算都按它，别再用 `VA−IB−0xC00` 套 .rdata）**：
> `Android/emotedriver.dll` ImageBase 0x10000000，节表：
> `.text` VA 0x1000 / raw 0x400 / vsize 0x75B04｜`.rdata` **VA 0x77000 / raw 0x76000** / vsize 0x14E74｜
> `.data` VA 0x8C000 / raw 0x8B000｜`.gfids` VA 0x98000 / raw 0x96400｜`.reloc` VA 0x99000 / raw 0x96600。
> ⇒ `.text` 里 file = VA−0x100000C00；`.rdata` 里 file = VA−0x100001000。
> （上一版把 0x1007CBC8 读成 (33,106) 就是套错公式；正确读数是 **(1, 2, 0xFFFFFFFF …)**，见 G.2。）

### G.1 type=3（嵌套播放器）：创建 / 时钟 / 循环 / 坐标系 / 失效条件

#### G.1.1 数据：这条 type=3 挂在哪、带什么

`pm_main.json` → `object.MSGWIN.motion.normal`：

```json
1181: "layer": [{
1182:   "children": [{                                   ← 两条 type=3 是 meswin 的 children
1187:     "content": { "coord": [-229.0,-45.0,0.0], "icon": "mes_ring1",
1190:                 "mask": 524290,                       ← 0x80002 = coord(0x2) + motion(0x80000)
1191:                 "motion": { "mask": 0, "timeOffset": 0 },
1195:                 "src": "MSGWIN" },
1206:     "label": "mes_ring1",
1210:     "motionIndependentLayerInherit": 0,
1214:     "type": 3                                          ← 3 = 嵌套 MMotionPlayer
1215:   },{
1222:     "content": { ..., "icon": "mes_ring2", "mask": 524290,
1228:                 "src": "MSGWIN" },
1239:     "label": "mes_ring2",  1243: "motionIndependentLayerInherit": 0,
1247:     "type": 3
1248:   }],
1251:   "frameList": [{ "content": { "coord": [0,206,0.0], "icon": "0015",
1255:                  "mask": 1026, "opa": 128, "src": "tex" }, "time": 0, "type": 2 }],
1268:   "label": "meswin",  1274: "stencilType": 1,  1276: "type": 0
1277: },{
```

- 实例层自身**没有 `opa`、没有 `timeOffset` 以外的运动参数**（`mask` 只有 0x2|0x80000）。
- `motionIndependentLayerInherit = 0` ⇒ 走"继承父层变换"的那一支（见 G.1.4）。
- `stencilType=1` 只在 `meswin` 上（`:1274`）；两条环是 `stencilType=0`（`:1212`/`:1245`）。

#### G.1.2 引擎怎么认这条层：`type==3` 专用递归分支

`Android/third_party/eluna/crates/eluna/src/emote.rs`：

| 行 | 内容（原文） |
|---|---|
| 2676-2679 | `fn native_nested_motion_layer_type(layer_type: i64) -> bool { /* sub_103390C0 has a dedicated recursion branch only for type 3 */ layer_type == 3 }` |
| 2450-2477 | 静态展开时：`if native_nested_motion_layer_type(ctx.layer_type) { if let Some(rest) = src.strip_prefix("motion/") …}`（`src` 写成 `motion/<对象>/<状态>` 的写法） |
| 2506-2525 | **本数据用的写法**：`else if native_nested_motion_layer_type(ctx.layer_type) && object_table.field(src).is_some() { recurse_motion(object_table, src, icon_name, …) }` ⇒ `src="MSGWIN"` 当**对象名**、`icon="mes_ring1"` 当**状态名** |
| 2588-2638 | `recurse_motion`：取出 `object_table[obj].motion[state].layer`（2600-2610）；`ctx.native_draw_prefix = ctx.native_draw_key`（2618，**嵌套播放器在父的绘制槽位上展开**）；清 scope 路径（2619-2621）；按子状态自己的 `priority` 建 rank 表（2611-2613）；**逐个 child layer 递归 travel_layer**（2623-2637） |
| 5056-5079 | 运行期同一分支：`visible = draw_ctx.ready_to_draw && draw_ctx.base_visible && draw_ctx.opacity_multiplier > 0.0`（5057-5059），随后 `pending_nested.push(PendingNestedMotion{…, parent_local_time: local_time, state, …})`（5068-5075） |
| 6855-6930 | `resolve_pending_nested_motions`：把 pending 的嵌套 motion 真正跑一遍 |
| 5356-5380 | `apply_motion_layer_inherit`：注释明确 "Nested type-3 layers own a full MMotionPlayer. **sub_1033ED90** reads `motionIndependentLayerInherit` with a zero default, stores it at **+756**, and **copies the enclosing layer's coordinate/transformOrder into layer 0**" ⇒ 嵌套播放器的"合成根"= 外层这一层的当前变换 |

#### G.1.3 实例时钟与 `loopTime=0` 的循环

**（a）子播放器的时间基准**（eluna `emote.rs:5349-5354`，注释点名原生 `sub_10355BF0`）：

```rust
fn nested_motion_local_time(parent_local_time: f32, state: &DynamicFrameState) -> f32 {
    // sub_10355BF0: child_time = parent_time - currentFrame.time + motion.timeOffset.
    // recurse_motion_at performs the child player's own loop wrapping afterwards.
    // This is intentionally not global_time+offset.
    finite_or(parent_local_time - state.frame_start_ticks + state.time_offset_ticks, 0.0)
}
```
对 `normal` 的环实例：`frame_start_ticks = 0`（`:1197 time:0`）、`motion.timeOffset = 0`（`:1191`）
⇒ **child_t = parent_t**（父层 `normal` 的本地时间），随后由子播放器自己做回绕。

**（b）回绕：DLL 0x1003AEC0–0x1003AEFD**（`Plastic Memories.exe` 0x1387E0 的同构；见 `work/_rt3_host.md` §3.3 的 "回绕：t -= lastTime; t += loopTime; while (t >= lastTime)"）

```
1003aec0  f30f108e64010000  movss  xmm1,[esi+0x164]   ; lastTime
1003aec8  f30f108600010000  movss  xmm0,[esi+0x100]   ; t
1003aed0  0f2fc1            comiss xmm0,xmm1
1003aed3  7228              jb     0x1003AEFD          ; t < lastTime → 不回绕
1003aed5  f30f109660010000  movss  xmm2,[esi+0x160]   ; loopTime
1003aee0  f30f108600010000  movss  xmm0,[esi+0x100]   ; ← 循环头
1003aee8  f30f5cc1          subss  xmm0,xmm1           ;   t -= lastTime
1003aeec  f30f58c2          addss  xmm0,xmm2           ;   t += loopTime
1003aef0  0f2fc1            comiss xmm0,xmm1
1003aef3  f30f118600010000  movss  [esi+0x100],xmm0    ;   写回 t
1003aefb  73e3              jae    0x1003AEE0          ; while (t >= lastTime)
1003aefd  8b8600010000      mov    eax,[esi+0x100]     ; t
1003af05  898604010000      mov    [esi+0x104],eax     ; 采样时间 = t
```

⇒ 数学式：`while (t >= lastTime) t = t − lastTime + loopTime`。
把 `mes_ring1`（`lastTime=696, loopTime=0`，`:921/:982`）代进去就是 **t mod 696**；
`mes_ring2`（`lastTime=601, loopTime=0`，`:1008/:1081`）就是 **t mod 601**。
eluna 的等价式在 `emote.rs:3591-3622`（`effective_motion_time`，注释点名原生 `sub_10350870`，
字段 +280 累计时间 / +284 有效时间 / +380 loopTime / +384 lastTime）：

```rust
let span = last_time - loop_time;
loop_time + (time_ticks - loop_time).rem_euclid(span)   // loopTime=0 ⇒ t mod lastTime
```

⇒ 两条环**只要父状态在播就一直转**，不需要任何脚本/事件（`loopTime=0` 不是"停在 0 帧"，
是"从第 0 帧开始整段循环"）。

#### G.1.4 绘制用哪个坐标系：父变换

- **父变换**：`apply_motion_layer_inherit`（`emote.rs:5356-5380`）——`motionIndependentLayerInherit`（数据 `1210`/`1243` = **0**）
  ⇒ 嵌套播放器的合成根 = 外层层（`meswin`）的当前变换（`coord=[0,206]`，`:1253`）。
  所以环的中心 = `(480,272) + meswin.coord(0,206) + 实例coord`：
  ring1 = `(480−229, 272+206−45) = (251,433)`；ring2 = `(480−41, 272+206+110) = (439,588)`。
  这与 `motion_parts.js --recurse` 的实测矩形一致（`ring1 rect=36,245,430,376`；`ring2 rect=299,437,279,302`）。
- **旋转中心**：环层的 icon 原点 = 矩形正中（0012 `originX/Y=215/188`、0013 `140/151`，`pm_main.json` → `source.tex.icon`），
  即绕自身中心转。

#### G.1.5 什么条件下这条 type=3 子层不会被创建 / 不更新 / 不绘制（逐条都有代码依据）

| 条件 | 代码依据 | 本数据是否触发 |
|---|---|---|
| **槽位必须出现在 `priority.content` 里**，否则整个绘制循环不会轮到它 | `emote.rs:3638-3676`：`for (emit_rank, value) in priority_content.iter().rev().enumerate()` + 注释 3652-3655 "native: `layer = LayerInfo[priorityFrameList[N-i-1]+1]`" | 否：`[13..0]` 含 1/2（`:1630`） |
| **`layerIndexMap` 不参与这条绘制路径**（只做名字↔下标查表） | `emote.rs:3656-3661` 原文："**layerIndexMap is *not* consulted by this draw path**; it is retained by the native player for name/index lookups elsewhere" | — |
| `src` 必须能在对象表里找到（`src="MSGWIN"` → `object.MSGWIN` 必须存在），且 `icon` 必须是它 `motion` 下的状态名 | `emote.rs:2506-2513`（`object_table.field(src).is_some()`）、`2510`（`icon_name` 当 state） | 否：`object.MSGWIN.motion.mes_ring1/mes_ring2` 都在（`:914`/`:1001`） |
| `src`/`icon` 任一为空 ⇒ 不递归 | `emote.rs:2528-2530`、`5056` | 否 |
| **父/自身的累计不透明度必须 > 0** | `emote.rs:5057-5059` `visible = ready_to_draw && base_visible && opacity_multiplier > 0.0`；静态展开侧另有 `visible = base_visible && time <= 0 && opa_raw > 0.0`（`2447`） | 否：`meswin` opa=128 ⇒ 乘子 >0 |
| 帧必须是"有效帧"（`serialized_frame_type != 0`；HOLD 帧不产生新几何） | `emote.rs:5842-5846` | 否：实例帧 `type=2`（`:1198`） |
| ⚠️ eluna 自身有一处可疑闸门：`ready_to_draw` 在 `5860-5864` 要求 `stencil_type != 0`，却在 `5057` 被当作"可绘制"条件用 ⇒ 会让**所有 `stencilType=0` 的嵌套层**（含这两条环）在 eluna 里不被递归 | `emote.rs:5860-5864` vs `5057` | **是**（环 `stencilType=0`）——这条是 eluna 与原生语义的冲突点，**别拿它当原生行为**；原生见 G.2（stencil 只影响绘制区域，不影响是否递归） |

### G.2 模板（stencil）的完整代数

#### G.2.1 开始段的驱动 0x10057600：按 `[+0x270]` 分派（0=stencil / 1=离屏RT / 2=关）

```
10057610  8b8770020000    mov  eax,[edi+0x270]      ; ← 掩膜实现选择器
10057616  83e800          sub  eax,0
10057619  0f84d0010000    je   0x100577EF          ; ==0 → stencil 缓冲实现（下面的 Clear + 状态串）
1005761f  83e801          sub  eax,1
10057622  0f85a9020000    jne  0x100578D1          ; ==2（或其它）→ 0x100578D1 = 'pop edi; ret 4'（空操作）
10057628  ffb704020000    push [edi+0x204]          ; ==1 → 离屏掩膜实现
10057630  ffb700020000    push [edi+0x200]
10057636  e885f2ffff      call 0x100568C0           ; 试图建/取离屏缓冲
1005763b  84c0            test al,al
1005763d  750c            jne  0x1005764B
1005763f  c7877002000000000000  mov dword [edi+0x270],0   ; 建不出来 ⇒ 回落成 stencil 模式（回到 0x10057610）
10057649  ebc5            jmp  0x10057610
1005764b  8b4f04          mov  ecx,[edi+4]
1005764e  8d876c020000    lea  eax,[edi+0x26C]
10057656  66c787480200000101  mov word [edi+0x248],0x101
10057664  ff9298000000    call [edx+0x98]           ; 切换/创建渲染目标（槽位语义见下方注）
```

⇒ `[+0x270]` 是**掩膜实现选择器**：`0` = stencil 缓冲、`1` = 离屏 RT（**失败自动回落 0**）、`2` = 关。
**本游戏在 PC(win) 上到底取哪一支，静态没定**（该字段的写入点未定位）；需要动态读（G.4 #4）。

> **vtable 槽位注**：`IEmoteDevice` 的槽位是**引擎自定义**的，只有 `0xE4`（SetRenderState）/`0xE8`（GetRenderState）/`0xAC`（Clear）
> 能由参数形状证死（见下面的 push 序列）。`0x94`/`0x98`/`0x104` 的 API 语义**未证**，本章只按参数形状描述，不写成结论。

#### G.2.2 stencil 模式下的开始段：0x100577EF–0x100578D2（`ret 4`，1 个入参）

```
100577ef  ff742408            push [esp+8]                 ; ← 入参（下面作为 Stencil 清屏值）
100577f3  8b4704              mov  eax,[edi+4]             ; eax = device
100577f6  8b08                mov  ecx,[eax]               ; ecx = vtable
100577f8  51                  push ecx                     ; 压一个槽位（下一行覆盖）
100577f9  c704240000803f      mov  dword [esp],0x3F800000  ; Z = 1.0f
10057800  6a00                push 0                       ; Stencil
10057802  6a04                push 4                       ; Flags = D3DCLEAR_STENCIL
10057804  6a00                push 0                       ; Color
10057806  6a00                push 0                       ; pRects = NULL
10057808  50                  push eax                     ; this
10057809  ff91ac000000        call [ecx+0xAC]              ; IDirect3DDevice9::Clear
1005780f  8b4704              mov  eax,[edi+4]
10057812  6a01 / 6a34         push 1 / push 0x34           ; D3DRS_STENCILENABLE(52) = 1
10057819  ff91e4000000        call [ecx+0xE4]              ; SetRenderState
10057822  6a01 / 6a35         push 1 / push 0x35           ; D3DRS_STENCILFAIL(53) = 1 (KEEP)
10057832  68ff000000 / 6a3a   push 0xFF / push 0x3A        ; D3DRS_STENCILMASK(58) = 0xFF
10057845  6a01 / 6a07         push 1 / push 7              ; D3DRS_ZENABLE(7) = 1
10057855  6a01 / 6a17         push 1 / push 0x17           ; D3DRS_ZFUNC(23) = 1 (D3DCMP_NEVER)
1005786b  6a0f + call [edx+0xE8]   ; GetRenderState(0x0F ALPHATESTENABLE → [edi+0x38C])
10057881  6a19 + call [edx+0xE8]   ; GetRenderState(0x19 ALPHAFUNC      → [edi+0x390])
10057896  6a18 + call [edx+0xE8]   ; GetRenderState(0x18 ALPHAREF       → [edi+0x394])
100578a6  6a01 / 6a0f         push 1 / push 0x0F           ; ALPHATESTENABLE = 1
100578b4  6a05 / 6a19         push 5 / push 0x19           ; ALPHAFUNC = 5 (D3DCMP_GREATER)
100578c4  6a40 / 6a18         push 0x40 / push 0x18        ; ALPHAREF = 0x40 = 64
100578d1  5f / c20400         pop edi / ret 4
```

**Clear 的解码**（D3D9 `Clear(Count, pRects, Flags, Color, Z, Stencil)`，按压栈顺序反推）：
`Count=0`、`pRects=NULL`、`Flags=4 (D3DCLEAR_STENCIL)`、`Color=0`、`Z=1.0f`、**`Stencil=入参`**。
⇒ **整块模板缓冲被清成"函数入参"**（本游戏里该入参的实值需要动态读，见 G.4）。
**注意**：这个 Clear **只清 stencil**（Flags=4），不动颜色/深度；Z 传 1.0f 但 Flags 里没有 ZBUFFER。

本段**没有**设置：`STENCILFUNC(0x38)`、`STENCILREF(0x39)`、`STENCILPASS(0x37)`、`STENCILZFAIL(0x36)`、`STENCILWRITEMASK(0x3B)`。
`STENCILWRITEMASK` 在设备默认态初始化函数 **0x1008560** 里也没设（那里只设 ALPHAREF/ALPHATESTENABLE/ALPHAFUNC/SRCBLEND/DESTBLEND/ALPHABLENDENABLE/SEPARATEALPHABLENDENABLE）
⇒ WRITEMASK 保持设备缺省 `0xFFFFFFFF`。

#### G.2.3 三个"过一遍模板"的函数（都以 `[+0x270]` 分两支，都以 `push [esp+0xC]` = 自己的入参当 REF）

| 函数入口 | case | STENCILFUNC(0x38) | STENCILREF(0x39) | STENCILPASS(0x37) | STENCILZFAIL(0x36) | 其它 |
|---|---|---|---|---|---|---|
| **0x100578E0** | `[+0x270]==0` → 0x10057A96 | **3 = EQUAL** | `[esp+0xC]` | **7 = INCR**（0x10057ABD） | **7 = INCR**（0x10057ACD） | — |
| | `[+0x270]==1` → 0x100578FC | — | — | — | — | `SetTexture(1,NULL)`(`call [ecx+0x104]`) + 改混合 `(BLENDOP=1, SRCBLEND=1 ZERO, DESTBLEND=4 INVSRCALPHA)` |
| **0x10057AE0** | `[+0x270]==0` → 0x10057BDE | **3 = EQUAL** | `[esp+0xC]` | **8 = DECR**（0x10057C05） | **8 = DECR**（0x10057C15） | — |
| | `[+0x270]==1` → 0x10057AFC | — | — | — | — | `SetTexture(1,NULL)` + 还原 RT `[esi+0x230]` + 改混合 |
| **0x10057C30** | `[+0x270]==0` → 0x10057CCD | **3 = EQUAL** | `[esp+0xC]` | **1 = KEEP**（0x10057CD2） | **1 = KEEP**（0x10057CE2） | `ZENABLE(7)=0`（0x10057D14） |
| | `[+0x270]==1` → 0x10057C4C | — | — | — | — | `SetRenderTarget([esi+0x26C])` + `SetViewport` + `SetTexture(1,[esi+0x230])` + `call 0x10056F50([esi+0x278])`（= 用 bm 重新设混合） |

⇒ `[esi+0x270]==1` 那一支会切到**离屏渲染目标**并把缓冲当纹理绑定（`SetRenderTarget`+`SetTexture`），
即引擎有两条实现：**stencil 缓冲**（case 0）与**离屏 alpha 掩膜**（case 1）。哪一条生效取决于 `[esi+0x270]`，
该字段的写入点未定位 ⇒ 需要动态读（G.4）。

#### G.2.4 驱动逻辑：0x10004FF0–0x10005607（谁在什么顺序调用上面三个）

```
10004ff0  8b4168            mov  eax,[ecx+0x68]        ; 层的 stencilType
10004ff3  2403              and  al,3                  ; ← phase = stencilType & 3
10004ff5  3c02              cmp  al,2
10004ff7  7409              je   0x10005002           ; 出现 phase==2 的掩膜层 → dl=1
10004ff9  8b4978            mov  ecx,[ecx+0x78]        ; 沿链找下一个掩膜层
10004ffe  75f0              jne  0x10004ff0
10005002  b201              mov  dl,1 / mov [esp+0x16],dl
10005008  8b4f48            mov  ecx,[edi+0x48]        ; player
10005012  50                push eax                   ; 参数 = (dl!=0)
10005017  e8e4250500        call 0x10057600            ; ← 开始段（按 [+0x270] 分派；stencil 模式 → 0x100577EF 的 Clear+状态串）
1000501c  33d2              xor  edx,edx               ; edx = 趟号 0..1
10005022  8b0495c8cb0710    mov  eax,[edx*4+0x1007CBC8]; ← 相位表 = {1, 2}
10005034  83fa01            cmp  edx,1
10005039  807c241600        cmp  byte [esp+0x16],0
10005043  56                push esi                   ; REF = esi（见下）
10005044  e8972a0500        call 0x10057AE0            ; edx==1 且存在 phase2 → DECR 趟
10005060  8b4168            mov  eax,[ecx+0x68]
10005063  83e003            and  eax,3
10005066  3b842488000000    cmp  eax,[esp+0x88]        ; 层 phase == 表[edx] ?
1000506d  0f8566050000      jne  0x100055D9
10005073  85d2              test edx,edx
10005075  7511              jne  0x10005088
1000507a  56                push esi
1000507b  e860280500        call 0x100578E0            ; edx==0 → INCR 趟（phase==1 的层）
10005080  ff442434          inc  dword [esp+0x34]      ; ← REF 计数 ++
10005088  8b4168            mov  eax,[ecx+0x68]
1000508b  83e004            and  eax,4                 ; ← stencilType & 4 = 复合掩膜 owner
1000508e  0f8477030000      je   0x1000540B
...
100055fe  8b4f48            mov  ecx,[edi+0x48]
10005601  56                push esi
10005602  e829260500        call 0x10057C30            ; ← 应用段（EQUAL,M / KEEP）
```

`.rdata` 相位表 **VA 0x1007CBC8 = {1, 2, 0xFFFFFFFF, …}**（正确文件偏移 0x7BBC8；上一版的 (33,106) 是 PE 映射算错）。

**代数**（C = 清屏值，M = 应用段的 REF）：

1. `Clear(Flags=STENCIL, Stencil=C)` ⇒ 全屏 = C。
2. 对每个 `stencilType&3 == 1` 的掩膜层跑一次 **INCR 趟**（FUNC=EQUAL, REF=当前计数, PASS/ZFAIL=INCR）：
   只在 `stencil == REF` 的像素上 +1。
3. 对 `stencilType&3 == 2` 的层跑 **DECR 趟**（同 REF 规则，−1）。
4. **应用段**：FUNC=EQUAL, REF=M, PASS/ZFAIL=KEEP ⇒ **只在 `stencil == M` 的像素上画**（这一段不写模板）。

⇒ 模板不是"二值遮罩"，而是**覆盖计数**：像素值 = `C + (#phase1 覆盖) − (#phase2 覆盖)`。
对本作数据（全库只有 phase 1 与 1+0x4，**0 处 phase 2**，见 B.1 统计）：
- 面板内（`meswin` 的 alpha>64 像素）= `C + 1`；面板外 = `C`。
- **画环时能不能通过，取决于 M**：`M = C+1` ⇒ 只在面板内画（这就是"贴着对话框边缘"）；
  `M = C` ⇒ 只在面板外画（会满屏）；`M` 是别的值 ⇒ **永远不通过**。

**静态到不了的地方**：`C`（0x10057600 的入参）与 `M`（0x10057C30 的入参 `esi`）都不是常量，
来自 `[esp+0x34]` 的运行时计数。⇒ **需要动态断点**：
- `0x10005017`（call 0x10057600 前）读 `eax`（= `dl!=0`，决定走哪条实现）；
- `0x1000507A` / `0x10005043` / `0x10005601` 读 **`esi`** = 三个趟各自的 REF；
- `0x100577EF` **函数入口**读栈上第 1 个参数 = **stencil 清屏值 C**；
- `0x10057C30` 入口读 `[esp+0xC]` = **应用段 REF（M）**；
- 另需在读 `D3DRS_STENCILREF(0x39)` 的 `SetRenderState` 处（`0x10057AB2 / 0x10057BFA / 0x10057D09`）抓 3 次实际下发值。

### G.3 环的绘制顺序、混合、顶点色、父 opa

#### G.3.1 顺序（数据 + 引擎的 rank 规则）

`pm_main.json` → `MSGWIN/normal`：

```json
1609: "layerIndexMap": { "meswin": 0, "mes_ring1": 1, "mes_ring2": 2, "テキストwin": 3, … 共 14 键 }
1629: "priority": [{ "content": [13,12,11,10,9,8,7,6,5,4,3,2,1,0], "time": 0, "type": 1 }, …]
```

rank 规则（`emote.rs:3666` 原文 `for (emit_rank, value) in priority_content.iter().rev().enumerate()`）：
**`content` 的最后一个元素拿 emit_rank 0（最先画）**，第一个元素拿最大 rank（最后画）。
⇒ 绘制顺序 = `0(meswin) → 1(mes_ring1) → 2(mes_ring2) → 3(テキストwin) → 4..13`。
**两条环夹在 `meswin` 与 `テキストwin` 之间**，不是窗口最上层。
（`layerIndexMap` 不参与这条路径，见 G.1.5 第 2 行。）

#### G.3.2 `bm=21` 的两条通道（表项逐值）

`.rdata` 混合表 **VA 0x1007DCF0**（正确文件偏移 0x7CCF0），6 行 × 6 dword，**行距 24 字节**。第 5 行实测 = `(3, 2, 5, 1, 2, 1)`：

```
row5: BLENDOP=3(REVSUBTRACT)  DESTBLEND=2(ONE)  SRCBLEND=5(SRCALPHA)
      BLENDOPALPHA=1(ADD)     DESTBLENDALPHA=2(ONE)  SRCBLENDALPHA=1(ZERO)
```

- **颜色**：`C' = C_dst·ONE − C_src·SRCALPHA = C_dst − C_src·src.a`（减色）。
- **alpha**：`A' = A_src·ZERO + A_dst·ONE = **A_dst**` ⇒ **环完全不改目标 alpha**，只压暗 RGB。
  （**订正 F.1/F.3 里"alpha 行 = (ADD,ONE,ZERO)⇒dstA'=src.a"的写法**：SRCBLENDALPHA=**ZERO** ⇒ 源不参与，
  目标 alpha 原样保留。设备开着 `SEPARATEALPHABLENDENABLE(0xCE)=1`，见 0x1008560 的 `push 1 / push 0xCE`。）
- 顶点色：`bm & 0xF0 == 0x10` ⇒ MODULATE2X ⇒ 中性 `0x808080FF` = `2·0x80/255 ≈ 1.0×`
  （`emote.rs:2980-3007` 的 `frame_content_colors` + `3271` 的 `neutral`），**不是 0.5×**。
- 缺省值：`opa` 缺省 255（`emote.rs:2445`）；`color` 缺省见上（1.0×）。

#### G.3.3 父层 opa 到底乘不乘（指令序列）

1. `inheritMask` 的 bit10(0x400) 在引擎内部被重映射成 **0x200**（函数入口 **0x1006ABF0**）：
```
1006ac43  f7c200040000  test edx,0x400
1006ac49  7406          je   0x1006AC51
1006ac4b  81c900020000  or   ecx,0x200          ; ← 0x400 → 内部 0x200
1006ac51  8bc1          mov  eax,ecx
```
（`inheritMask` 键名解析点：VA 0x1007D624，`push` 于 **0x10035C66 / 0x10035C7B**。）

2. 不透明度的乘法点（**0x1004441C / 0x10044420**）：
```
100443ec  f30f5e0518e00710  divss xmm0,[0x1007E018]   ; = 255.0f（已按 .rdata 校验）
100443fc  f30f100d18e00710  movss xmm1,[0x1007E018]   ; 255.0f
1004441c  f30f59c1          mulss xmm0,xmm1
10044420  f30f594214        mulss xmm0,[edx+0x14]     ; ← × 继承因子
10044425  0f2fc8            comiss xmm1,xmm0          ; clamp 到 [0,255]
```
⇒ 最终不透明度 = **本层 opa × [inherit+0x14]**。

3. `[+0x14]` 的**写入点没找到**（0x10044160–0x10044460 区间内没有对 `[reg+0x14]` 的 `movss`）。
⇒ **父层自身 opa 是否计入继承值 = 仍未定**，且**这不是"看起来"的问题**：只能靠
**对"父层对象基址 + 0x14"下内存写断点**，或对 0x10044420 下执行断点后回读 `[edx+0x14]` 并与父层 opa/255 比。
（`edx` 在 0x10044408 处取自 `[esp+0x1C]`；同一函数里 `ecx` 是当前层对象。）

### G.4 需要动态断点（静态到此为止）清单

| # | 要定的事 | 断点地址（VA） | 读什么 |
|---|---|---|---|
| 1 | stencil 清屏值 C | 0x100577EF（入口） | 栈上第 1 个参数（`[esp+4]`） |
| 2 | 三个趟的 REF | 0x1000507A / 0x10005043 / 0x10005601 | **`esi`** |
| 3 | 实际下发的 STENCILREF | 0x10057AB2 / 0x10057BFA / 0x10057D09 | `SetRenderState` 的第 2 个参数 |
| 4 | 走 stencil 还是离屏掩膜 | 0x10005012–0x10005017 | `eax`（= `[esp+0x16]!=0`），以及 `[esi+0x270]` 的值 |
| 5 | 继承因子是否含父层自身 opa | 0x10044420（执行断点） | `[edx+0x14]`；另对"父层对象+0x14"下**写**断点 |
| 6 | 子播放器时间 | 0x1003AEEC（`addss`，回绕体内） | `xmm0`(t) / `xmm2`(`[esi+0x160]`=loopTime) / `xmm1`(`[esi+0x164]`=lastTime) |
| 7 | type=3 递归是否真发生 | 0x1003AEE0 之后、以及 G.1.2 的递归调用点 | 调用栈/被递归的对象名 |

---

## H. 未定清单（明确写"未定"）

| # | 未定项 | 现状 | 需要什么证据 |
|---|---|---|---|
| 1 | 父层自身 `opa` 是否进入"继承不透明度" | eluna 说**不**；我们 `MotionDoc` 说**是**（环 = 0.5） | 原生 `sub_10331060` 反汇编；或 PC 侧改 `meswin.opa` 看环暗度 |
| 2 | `stencilType` 的 phase **2 / 3** 语义 | 本作 4,069 层里 **0 处**使用（只有 1 和 5）⇒ 对 ADV 无影响 | 若将来接 `pm_skinship` 的 `stencilType=5`（复合遮罩）才需要 |
| 3 | 引擎 `[this+0x270]` 的 0/1 开关是什么 | 反汇编里两对 begin/end 函数按它分派；值来源未追 | 追 `mov [reg+0x270],imm` 写点；怀疑与 `System.setMaskMode(1)`（`override.nut:8`）有关 |
| 4 | 环在 PC 上的真实观感 | **F.1 的"≤2/255"按【证据不足，不予采信】作废**（单帧抓图不能判 1–2/255 级）。可见性重新变成未定；**代码侧已定的是模板代数**（G.2）：stencil 是覆盖计数 `C+k−j`，环能否通过取决于应用段 REF `M` 与清屏值 `C`（两者都需动态读，见 G.4） | 动态断点：0x100577EF 入口的 `[esp+4]`（C）、0x10005601 处的 `esi`（M）、0x10005012 处的 `eax`（走 stencil 还是离屏掩膜） |
| 5 | ~~`テキストwin` 的 opa~~ | **已由 F.2 结掉**：网格衰减实测 0.70–0.72，排除"两份都 0.5"(0.553)，与 `meswin 0.5 + テキストwin 1.0`(0.775) 相容 ⇒ **`テキストwin` ≈ 1.0** | — |
| 6 | 环是否也受 `System.setMaskMode` 影响（关闭时是否不裁） | 无证据 | 动态断点/改包实验 |

---

## I. 复现命令（本轮实际跑过的）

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

---

---

## J. 断点地址迁移：emotedriver.dll → Plastic Memories.exe

> 目标：把 G.4 的 7 条断点从 DLL 搬到 **游戏本体 exe**（ImageBase 0x400000）。
> 结论：**6 条能搬（其中 2 条给出的是"需要读哪个栈槽"而不是常量），1 条（type=3 递归）本轮没定位**。
> 全程只读；所有地址都用本轮反汇编实测，不是字节指纹硬套。

### J.0 三条前提先钉死

1. **exe 是本体、引擎静态链接**（复核父的判断）：`game/Plastic Memories/Plastic Memories.exe` 3,290,112 B，
   `ImageBase=0x400000`，节表：`.text` VA 0x401000/raw 0x400/vsize 0x24645C；`.rdata` VA 0x648000/raw 0x246A00；
   `.data` VA 0x6D2000/raw 0x2D0200；`.gfids` 0x708000；`.tls` 0x709000；`_RDATA` 0x70A000；`.rsrc` 0x70B000；`.reloc` 0x711000。
   文件里 **有** `d3d9.dll` / `d3dx9_43` 字符串、**没有** `emotedriver`。
2. **D3DRS 常量要纠正**（父给的 STENCILFUNC=0x35 那一组是错的）。D3D9 真值 + 本 exe 自己的 push 序列互证：

| 常量 | 值 | exe 内证据 |
|---|---|---|
| ZENABLE | **7** | 0x5097E3 `6a01 / 6a07` |
| ALPHATESTENABLE | **15 (0x0F)** | 0x50857F `6a01 / 6a0f` |
| ZFUNC | **23 (0x17)** | 0x5097F3 `6a01 / 6a17` |
| ALPHAREF | **24 (0x18)** | 0x50856F `6a00 / 6a18`（默认 0）、0x509803 `6a40 / 6a18`（模板段 64） |
| ALPHAFUNC | **25 (0x19)** | 0x50858F `6a05 / 6a19` |
| STENCILENABLE | **52 (0x34)** | 0x5097B0 |
| STENCILFAIL | **53 (0x35)** | 0x5097C0 |
| STENCILZFAIL | **54 (0x36)** | 0x509A5F / 0x509BDF / 0x509C89 |
| STENCILPASS | **55 (0x37)** | 0x509A4F / 0x509BD2 / 0x509C79 |
| STENCILFUNC | **56 (0x38)** | 0x509A2D / 0x509BB0 / 0x509C99 |
| STENCILREF | **57 (0x39)** | 0x509A3F / 0x509BC2 / 0x509CAB |
| STENCILMASK | **58 (0x3A)** | 0x5097D5 |
| STENCILWRITEMASK | **59 (0x3B)** | 本段未出现（全库也不在本段设，保持设备缺省 0xFFFFFFFF） |
| SEPARATEALPHABLENDENABLE | **206 (0xCE)** | 0x5085E3 |

3. **对象内偏移变了，不能跨构建搬**：device 从 DLL 的 `[edi+4]` 变成 exe 的 **`[esi+8]`**；
   掩膜实现选择器从 DLL 的 **`[+0x270]`** 变成 exe 的 **`[+0x6E0]`**。所以 G.4 里凡是"读某个对象字段"的，
   都必须在新构建里重新定偏移（本表已按 exe 实测给出）。

### J.1 映射表（G.4 的 7 条）

| # | 目的 | DLL VA（原） | **exe VA** | exe RVA | 判据（为什么等价） |
|---|---|---|---|---|---|
| ① | **stencil 清屏值** `Clear(Flags=4, Stencil=?)` | 0x100577EF | **0x50978D** | 0x10978D | 与 DLL 完全同形的压栈序列 + `call [ecx+0xAC]`；之后 0x5097B0/0x5097C0/0x5097D0/0x5097E3/0x5097F3/0x509803 依次设 STENCILENABLE=1 / STENCILFAIL=1 / STENCILMASK=0xFF / ZENABLE=1 / ZFUNC=NEVER / ALPHAREF=0x40 |
| ② | **三趟的 STENCILREF** | 0x100578E0 / 0x10057AE0 / 0x10057C30 | **0x509830**（INCR 趟）/ **0x509A80**（DECR 趟）/ **0x509C00**（应用趟） | 0x109830 / 0x109A80 / 0x109C00 | 每个函数体内 `push dword [esp+0x24]`（INCR/DECR）或 `push dword [esp+8]`（应用）紧接 `push 0x39`：INCR 在 **0x509A3B/0x509A3F**，DECR 在 **0x509BBE/0x509BC2**，应用在 **0x509CA7/0x509CAB** |
| ③ | **INCR / DECR / 应用段** | 0x10057A96 / 0x10057BDE / 0x10057CCD | **0x509A28 / 0x509BAB / 0x509C74** | 0x109A28 / 0x109BAB / 0x109C74 | FUNC=EQUAL(3) 分别在 0x509A2D / 0x509BB0 / 0x509C99；PASS/ZFAIL=**INCR(7)**（0x509A4F/0x509A5F）、**DECR(8)**（0x509BD2/0x509BDF）、**KEEP(1)**（0x509C79/0x509C89）；应用段另有 **ZENABLE=0**（0x509CB9）与 **ALPHAREF 复位 0**（0x509CC9） |
| ④ | **掩膜实现分派** `[+0x270]`→`[+0x6E0]` | 0x10057600 | **0x509842** | 0x109842 | `mov eax,[esi+0x6E0]` / `sub eax,0 / je 0x509A28`（==0 → stencil 趟）/ `sub eax,1 / jne 0x509A6A`（其它）/ ==1 → 0x50985A 起 `SetTexture(1,NULL)`+`call [ecx+0x1b4]` 的离屏路径 |
| ⑤ | **不透明度乘法** | 0x10044420（`mulss xmm0,[edx+0x14]`） | **未定位** | — | 见 J.3 特征码；已排除 2 个 255.0f 的误认（gamma 表生成器 0x4556D0、float→byte clamp 0x48F180） |
| ⑥ | **循环回绕** | 0x1003AEE0 | **0x5387E0** | 0x1387E0 | 指令逐条同形（含 `[esi+0x160]`=loopTime、`[esi+0x164]`=lastTime、`[esi+0x100]`=t、`[esi+0x104]`=采样 t，以及 `subss/addss/comiss/jae` 的回绕循环） |
| ⑦ | **type=3 递归调用点** | 未定位 | **未定位** | — | 见 J.3 特征码；已给同族 parser 锚点（`stencilType`/`motionIndependentLayerInherit` 的解析点） |

### J.2 关键片段（可直接对照）

**① exe 0x50978D–0x50981F（stencil 开始段，`ret 4`）**

```
0050978d  ff74241c            push dword [esp+0x1C]      ; ← Stencil 清屏值（来自调用者栈槽，见下注）
00509791  8b4608              mov  eax,[esi+8]           ; device
00509794  8b08                mov  ecx,[eax]             ; vtable
00509796  51                  push ecx                   ; 占位（下一行覆盖成 Z）
00509797  c704240000803f      mov  dword [esp],0x3F800000 ; Z = 1.0f
0050979e  6a00                push 0                     ; Stencil
005097a0  6a04                push 4                     ; Flags = D3DCLEAR_STENCIL
005097a2  6a00                push 0                     ; Color
005097a4  6a00                push 0                     ; pRects = NULL
005097a6  50                  push eax                   ; this
005097a7  ff91ac000000        call [ecx+0xAC]            ; Clear
005097ad  8b4608              mov  eax,[esi+8]           ; ---- 之后：
005097b0  6a01 / 6a34        STENCILENABLE = 1
005097c0  6a01 / 6a35        STENCILFAIL   = 1 (KEEP)
005097cd  68ff000000 / 6a3a  STENCILMASK   = 0xFF
005097e0  6a01 / 6a07        ZENABLE       = 1
005097f0  6a01 / 6a17        ZFUNC         = 1 (NEVER)
00509800  6a40 / 6a18        ALPHAREF      = 0x40 (64)
0050980a  call [ecx+0xE4]    （最后一条 SetRenderState）
0050981f  c20400             ret 4
```

> **注（重要）**：`push [esp+0x1C]` 取的是**调用者栈槽**，不是本函数的形参（本函数只有一个形参，`ret 4`）。
> DLL 版同样是 `push [esp+8]`（也是调用者栈槽）。所以"清屏值 C"**必须动态读**：
> 断在 **exe 0x5097A7**（`call [ecx+0xAC]`），此时栈上 6 个实参是
> `[esp+0]=this, [esp+4]=Count, [esp+8]=pRects, [esp+0xC]=Flags, [esp+0x10]=Color, [esp+0x14]=Z, [esp+0x18]=Stencil`
> ⇒ **读 `[esp+0x18]` 就是 C**（与 G.2.2 的 Clear 解码同构：Count=0, pRects=NULL, Flags=4, Color=0, Z=1.0f）。
> 这一条同时把 ① 和"清成什么"一起解决（Flags=4 ⇒ 只清 stencil；Stencil=读到的值）。

**③ 三个趟的判据（exe 指令）**

```
; ---- INCR 趟（0x509A28 起）----
00509a28  8b4608            mov  eax,[esi+8]
00509a2b  6a03 / 6a38       STENCILFUNC = 3 (EQUAL)
00509a3b  ff742424          push dword [esp+0x24]      ; REF
00509a3f  6a39              STENCILREF
00509a4d  6a07 / 6a37       STENCILPASS = 7 (INCR)
00509a5d  6a07 / 6a36       STENCILZFAIL = 7 (INCR)

; ---- DECR 趟（0x509BAB 起）----
00509bae  6a03 / 6a38       STENCILFUNC = 3 (EQUAL)
00509bbe  ff742424          push dword [esp+0x24]      ; REF
00509bc2  6a39              STENCILREF
00509bd0  6a08 / 6a37       STENCILPASS = 8 (DECR)
00509bdd  6a08 / 6a36       STENCILZFAIL = 8 (DECR)

; ---- 应用趟（0x509C74 起）----
00509c77  6a01 / 6a37       STENCILPASS = 1 (KEEP)
00509c87  6a01 / 6a36       STENCILZFAIL = 1 (KEEP)
00509c97  6a03 / 6a38       STENCILFUNC = 3 (EQUAL)
00509ca7  ff742408          push dword [esp+8]         ; REF = M
00509cab  6a39              STENCILREF
00509cb9  6a00 / 6a07       ZENABLE = 0
00509cc9  6a00 / 6a18       ALPHAREF = 0（复位成默认）
```

⇒ 代数与 G.2.4 完全一致（`C + #phase1 − #phase2`，应用段只画 `stencil == M`）。
**C 与 M 的取法**：C 读 `0x5097A7` 处的 `[esp+0x18]`；M 读 `0x509CAB` 前的 `[esp+8]`（即 `0x509CA7` 那条 push 的源）。
②③ 的 REF 都不是立即数，是栈槽 ⇒ 只能断点读。

**⑥ exe 0x5387E0–0x5387FB（回绕，与 DLL 0x1003AEE0 逐条同形）**

```
005387c0  f30f108e64010000  movss xmm1,[esi+0x164]   ; lastTime
005387c8  f30f108600010000  movss xmm0,[esi+0x100]   ; t
005387d0  0f2fc1            comiss xmm0,xmm1
005387d3  7228              jb 0x5387FD
005387d5  f30f109660010000  movss xmm2,[esi+0x160]   ; loopTime
005387e0  f30f108600010000  movss xmm0,[esi+0x100]
005387e8  f30f5cc1          subss xmm0,xmm1          ; t -= lastTime
005387ec  f30f58c2          addss xmm0,xmm2          ; t += loopTime
005387f0  0f2fc1            comiss xmm0,xmm1
005387f3  f30f118600010000  movss [esi+0x100],xmm0
005387fb  73e3              jae 0x5387E0             ; while (t>=lastTime)
005387fd  8b8600010000      mov eax,[esi+0x100]
00538805  898604010000      mov [esi+0x104],eax      ; 采样 t
```

### J.3 未定位的两条：给可搜的特征码（不要凑）

**⑤ 不透明度乘法（DLL 0x10044420 = `mulss xmm0,[edx+0x14]`）**

已排除的两个 255.0f 使用者（都是误认）：
- **0x4556D0**：0..255 的 **gamma/映射表生成器**（`movss xmm1,[0x6A62D0]` 后循环 `cmp esi,0x100` / `mov byte [esi+edi],al`）；
- **0x48F180**：**float→byte 的 clamp 助手**（`comiss xmm0,[0x6A62D0]` + `cmovbe/cmova` + `mov [ecx+0x88],eax`）。

已扫到 17 处 `mulss xmm?, [reg+0x14]`：0x41EFA3 / 0x41F08C / 0x41F157 / 0x4CCE82 / 0x4CCE87 / 0x4CCEDB /
0x4CD49E / 0x4CD4A3 / 0x4CD4F8 / 0x4FDE62 / 0x541B19 / 0x560288 / 0x560E2A / 0x5613DE / 0x561461 / 0x56148B / 0x56153B
——**没有一处**落在 255.0f 引用点（0x4556F5 / 0x455732 / 0x45579D / 0x45580D / 0x456C99 / 0x456CA1 / 0x456CF1 / 0x48F19E）附近
⇒ 证实 exe 里"继承不透明度"那个字段**不在 +0x14**（结构体整体变大）。

**特征码（推荐按语义走，别按字节）**：
1. `inheritMask` 的键字符串在 **0x6A49B8**，解析点 `push 0x6A49B8` 在 **exe 0x533A56**（同函数内 0x533A6C 还有一处）；
   顺着它后面的 `mov [reg+off], eax` 就能得到 **exe 里 inheritMask 的存储偏移 off**；
2. 然后搜 `f7 8? off 00 04 00 00`（`test [reg+off], 0x400`）或 `81 e? 00 04 00 00`（`and reg,0x400`）的消费点；
3. 该消费点所在函数里，找 `f3 0f 5e`/`f3 0f 59` 与 **255.0f（0x6A62D0）** 的配对 —— 那里就是"本层 opa 归一化"，
   附近的 `mulss xmm?, [reg+disp]` 就是继承乘法（disp 待定，不再是 0x14）。
（本轮预算用尽，没走完这条链。**这不是"大概"，是明确的下一步与停在哪里。**）

**⑦ type=3 递归调用点**

已给的同族锚点（都已用 `push <键VA>` 核实）：
- `stencilType` 键 **0x6A4A00** → 解析点 **exe 0x533B96**（`push 0x6A4A00`，函数内 0x533B7F 处 `call 0x4F3C60` = 取属性）；
- `motionIndependentLayerInherit` 键 **0x6A4A5C** → 解析点 **exe 0x53413C / 0x53414B**；
- `inheritMask` 键 0x6A49B8 → 0x533A56；`layerIndexMap` 键 0x6A4D14 → 0x537B48 / 0x537B7A；
- `priority` 键 0x6A238C → 0x4E11CF / 0x4E11E9 / 0x4EEC08 / 0x531F27 / 0x532280。

**特征码**：
- 先在 0x533xxx 这段 layer parser 里找 `"type"` 的 `push <键VA>`（`stencilType` 的解析点就在同一函数，偏移差 ≈0x100），
  其后 64 字节内应有 `83 f8 03`（`cmp eax,3`）/ `83 f9 03` / `83 fe 03`；
- 或搜 layer 结构里 type 字段的存储：`c7 8? <off> 03 00 00 00`（`mov dword [reg+off],3`）—— 由 parser 侧写常量 3 的地方反推 off，
  再搜 `83 b? <off> 03`（`cmp dword [reg+off],3`）的读点，读点所在函数即 draw 侧 dispatch，紧跟的 `call` 就是递归/子播放器构造。
- 本轮**没有**找到 `"motion/"` 字符串（exe 里不存在），所以"按 `motion/` 前缀分派"这条 eluna 经验在原生里不成立，
  别拿它当特征码。

### J.4 最省事的替代路径：**不打断点，改数据判"父层 opa 是否计入"**

判据为什么干净：环的颜色通道是 REVSUBTRACT（`C' = C_dst − C_src·src.a`），**减掉的是一个固定量**
`T·α_eff`（T=环贴图 RGB≈0.755，α_eff = 环的最终不透明度），它**与面板自身亮度无关**；
再看 ③ 的 0.663 覆盖后，观测到的压暗量 `Δ = T·α_eff·(1−0.663)`。
所以：**只改父层（`meswin`）的 opa，Δ 翻倍 ⇔ 继承计入；Δ 不变 ⇔ 不计入。**

- 目标字段：`pm_main.json` 里 `object.MSGWIN.motion.normal.layer[0].frameList[0].content.opa`
  —— **行 1256 `"opa": 128`**（normal 的 meswin）；show 状态同一层在 **行 1746**（`"opa": 128`，t=20）。
  改 `128 → 255`（0.5 → 1.0）。
- **只往大改**：往小改会被 stencil 的 `ALPHAREF=0x40` 混淆 —— mask 的 alpha = 0.663×opa/255，
  opa=64 时只有 0.166 < 0.25 ⇒ 模板整片失效、环直接消失，实验就废了。
- 现成工具链：`work/merge_full/_mkvar.py:1-45` 就是"改 motion JSON → `PsBuild.exe -p ems -v 3` 重打包"的脚本
  （它的 `stencil_off` 模式就是把 `stencilType` 改 0，正好也是 G.1.5/H1 的验证手段）。照抄加一个 `opa_up` 模式：
  ```python
  def fn(x):
      if isinstance(x.get('content'), dict) and x['content'].get('opa') == 128 and x['content'].get('icon') == '0015':
          x['content']['opa'] = 255
  walk(J['object']['MSGWIN']['motion']['normal'], fn)
  ```
  然后按现有流程塞回 `motion_info.psb.m`/`motion_body.bin`，截两张同场景图量 Δ。
- 若坚持动态：CE 里搜 float **0x3F008081**（= 128/255 = 0.5019608）——父层那一份若出现在
  "父对象的 +0x14"（DLL 语义的继承槽）里就是 0.5；若那个槽是 **0x3F800000（1.0）**，说明不含父层自身 opa。
  注意 exe 的结构体偏移与 DLL 不同（见 J.0-3），别按 +0x14 硬套。

### J.5 本轮新增的 exe 侧锚点（给后续接力）

| 用途 | exe VA |
|---|---|
| stencil 开始段（Clear + 6 个状态） | **0x50978D**（Clear 调用在 0x5097A7） |
| 三趟 | INCR **0x509A28** / DECR **0x509BAB** / 应用 **0x509C74** |
| 三趟的外层函数（含 [+0x6E0] 分派） | 0x509830 / 0x509A80 / 0x509C00 |
| 设备默认态（ALPHAREF=0/ALPHATEST=1/ALPHAFUNC=5/SRC=5/DST=6/ALPHABLEND=1/SEPARATE=1） | **0x508560** |
| 循环回绕 `while(t>=lastTime) t=t-lastTime+loopTime` | **0x5387E0** |
| 键字符串 | inheritMask 0x6A49B8 / stencilType 0x6A4A00 / motionIndependentLayerInherit 0x6A4A5C / stencilCompositeMaskLayerList 0x6A4BAC / layerIndexMap 0x6A4D14 / priority 0x6A238C |
| 键解析点 | inheritMask 0x533A56·0x533A6C / stencilType 0x533B96 / motionIndependentLayerInherit 0x53413C·0x53414B / layerIndexMap 0x537B48·0x537B7A / priority 0x4E11CF·0x4E11E9·0x4EEC08·0x531F27·0x532280 |
| 255.0f 常量池 | 0x6A62D0（附：0x6A6470/74 是 180.0/255.0 邻近常量） |
