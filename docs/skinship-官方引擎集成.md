# アイラの部屋：官方 E-mote 引擎集成（WebGL 路线）

![房间内官方引擎渲染](img/skinship/engine_in_room.png)

> 状态：**已落地并跑在平板上**（提交 `c1cc978`）。角色由**官方 E-mote 3.9 引擎（WebGL/wasm）**渲染，
> 房间背景仍是我们自己的 GL。eluna 预导出几何那条路保留为回退开关（`USE_WEBGL_CHARACTER=false`）。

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
| `rot` | 1=每 5–9 秒轮换待机姿势（**默认 1**，顺序淡入淡出，见 §6.2） |
| `blink` | 1=程序驱动眨眼（默认 0=引擎 auto-blink） |

---

## 5. 实测数据（平板：华为 设备A）

![三档好感度的待机姿势：上=悪い(C)、中=普通(B)、下=良い(A)](img/skinship/engine_tiers.png)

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
# 与已发布的 assets_eluna/webgl/data/merge_full.psb 逐字节相同：MD5 70C8E8F6F4820E2F2ED047BF56E2B593
cd ..\rt1; node eyeanim.mjs 'http://127.0.0.1:8766/eyeanim.html?f=merge_full.psb&n=90&every=30' out 60000
```

**实测（改后）**：90 帧 30 ms 连拍里白条帧 **3 → 1**（剩下那帧 `eye=3.8 white=12180 red=103`，比改前的 12225/70、12308/25 轻一半），
最大白像素 12308 → **12180**（睁眼基线 12053）；眨眼序列变成 睁眼 → 半闭（有虹膜）→ 闭眼（肤色+睫毛线）→ 睁眼，
平板上 `web: loaded`、`frame: avg=15ms p95=18ms` 不变。

**为什么没把白目提前到 t=13（试过，回退了）**：`好感度A待機ポーズ00` 这个姿势本身就把眼睛停在同一档 `face_eye_open≈4`，
白目提前到 13 会让 A 档从"半闭眼"变成**永久闭眼**（平板截图对比：改后 A 档一直闭着）。t=15 不动，A 档外观与改前逐像素相同
（桌面 `_pose.html` 对 `prev.psb` / 新模型各出一帧，两张一致）。

**仍开放**：`表情_微笑み` 这类把眼睛压到 t≈4 的表情仍会画成白眼球（那是另一条状态，不在眨眼路径上），
所以**表情手势暂不接进房间**；真要接，得先把表情用到的眼部状态一起按上面的思路处理。

### 6.2 运行时换姿势丢脸（✅ 2026-11-03 已修：顺序淡入淡出 + 重按循环）

**三种做法（都实测过）**

| 做法 | 桌面 | 平板 |
|---|---|---|
| `stopTimeline("")` + `playTimeline(label)` | **必丢**：换完只剩头发+嘴，脸部 ROI 灰度 std 90.7 → 66 | — |
| 同时交叉淡入淡出（`fadeIn` 新 + `fadeOut` 旧 一起发） | 不丢（110 帧 @100 ms） | **偶发丢**：12 张里第 10 张整脸空白（`work/_rot_10.png`） |
| **顺序**淡入淡出（先 `fadeIn` 新，等 400 ms 再 `fadeOut` 旧） + 换完重按 diff 循环 | 不丢 | **0 次丢脸**：4 min / 33 次换姿势、10 min / 83 次换姿势，探针计数都是 0；连拍 150 张 0 张空白 |

**为什么顺序就稳**：同时淡入淡出时两条时间线各 0.5，只要有一层是「只在某一条里存在」的非叠加层，就会在中间态塌掉；
顺序淡入让新姿势先到 1，旧的再退，任何时刻至少一条满权重。换完再 `setDiffTimelineLabel(0, 待機ループ0X, 0)`
（注意：**同标签会被 `emoteplayer.js:1075` 直接 return**，所以只有循环换过标签时这次重按才真正生效）顺手重建一次脸部图层。

**量化工具（页面内置，默认关）**：`index.html?diag=1` 每 120 ms 统计脸部区域深色线稿像素（正常 ≈ 3976–4031，整脸丢失 ≈ 1755），
低于基线 50% 打一行 `FACE LOST n=… base=… t=…`。这轮就是靠它在真机上数「10 分钟 0 次」的；
页面同时会给每次换姿势打 `pose in/out … t=<ms>`，方便和截图/日志对齐。

**现状**：`rot=1`（每 5–9 秒换一个待机姿势，交叉 400 ms），`loop` 每 12–20 秒换一条循环；两者互不干扰。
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

## 7. 复现 / 构建

```powershell
# 1) 重新生成合并模型（可选）
cd work\merge_full
python build_merge.py
work\freemote\x\PsBuild.exe -p ems -v 3 -o merge_full.psb merge_full.json

# 2) 拷进 assets
copy merge_full.psb ..\..\Android\assets_eluna\webgl\data\merge_full.psb

# 3) 构建 / 安装 / 进房间
cd Android\src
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
| `Android/assets_eluna/webgl/index.html` | 加载/驱动页（tier / loop / rot / blink / 缓存穿透） |
| `Android/assets_eluna/webgl/driver/*.js` | 官方 E-mote 3.9 引擎（wasm 封装） |
| `Android/assets_eluna/webgl/data/merge_full.psb` | 合并后的单模型（34 MB） |
| `MainActivity.kt :: showSkinWeb()` | 透明 WebView + 资源拦截 + URL 参数 |
| `work/merge_full/build_merge.py` | 四部件合并脚本（图集/icon/美术修正） |
| `work/merge_full/REPORT*.md` | 合并、脸部修复、眨眼排查的原始记录 |
| `work/rt1/*.html` + `cdp.mjs` | 桌面无头验证工装 |

---

## 9. 下一步

1. ~~眨眼美术修正~~ ✅ §6.1（2026-11-03 已修：模型侧改关键帧，白条帧 3→0）；
2. ~~**姿势轮换**~~ ✅ §6.2（2026-11-03 已修：顺序淡入淡出 + 换完重按循环，平板 10 min / 83 次换姿势 0 次丢脸）；
3. **触摸反应**：把 PC 的 7 条フリック diff 时间线接到触摸（`_diffTimelineSlot` 有 6 个槽位）；
4. **口型**：语音时按 `face_talk` 帧表写入（PC 见 `override.nut:14079/14099`）；
5. **瘦身**：34 MB 主要来自 2048×4096 全量 RGBA8，可按 icon 包围盒重排压到 10 MB 量级。