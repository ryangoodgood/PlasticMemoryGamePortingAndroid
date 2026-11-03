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
| `loop` | 1=叠加待机循环（默认 1） |
| `rot` | 1=每 5–9 秒轮换待机姿势（**默认 0**，见 §6） |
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

---

## 6. 已知问题与结论

### 6.1 眨眼瞬间"白眼球"（模型自带缺陷，未解决）

- 现象：眨眼途中约 1 帧（<15 ms）出现**没有瞳孔的白眼球**；
- 根因：`face_eye_open` 映射到时间轴 `t ≈ v + 10`；`t=15..20` 时
  眼白换成半闭的 `h0075/h0081`，而虹膜还是张开的 `h0064`，被 `ステンシル(shirome)` 裁掉 → 白块；
- 已证明**不是合并的锅**：眼部八条 motion 归一化后与 `head.json` **逐字节相同**，图集矩形逐个相同，
  用原版 head 单独重建的模型渲染出**一样的眼形**；
- 六组数据层实验（删关键帧 / 清 mask / 改 eyeControl 区间 / 镜像虹膜帧）最好只能把窗口压到 1 帧；
- 我试的"把 `h0075/h0081` 涂透明"会**断开遮罩链**，真机上整只眼睛消失（已回滚）；
- 子代理的 `merge_eye2`（隐藏 t=15 白目 + 眼睑闭眼线）白眼球清零，但 **`face_eye_open=-10` 丢虹膜**，
  而 `表情_照れ`（害羞）正好用 -10。

**候选方案**：把 `h0075`(39×24) / `h0081`(72×72) 重画成"闭眼眼睑"形状（美术改图），或在 E-mote 编辑器里
把 `shirome` 的隐藏时间提前到 t=15 并让 `mabuta` 的闭眼线接上（需同时保住 -10）。

### 6.2 运行时轮换姿势会让整张脸消失

- 切换主时间线（`stopTimeline` + `playTimeline`）后 `face_parts` 引用失效，眼睛/嘴全没了；
  `EmotePlayer_Pass` 也救不回来；
- 因此 `rot` 默认 **0**：每个档位固定一个姿势，靠"三档 × 不同姿势"体现差异；
- 另有一个历史坑：页面里 `setTimeout(nextPose, …)` 曾被写了两遍，导致 rot=0 也在轮换，
  表现为"脸空白"（提交 `c1cc978` 重写页面时修掉）。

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

1. **眨眼美术修正**（§6.1）：重画 `h0075/h0081`，用 `eyeanim.html` 连拍验证无副作用后再换模型；
2. **姿势轮换**（§6.2）：需要找到"切换主时间线后重建脸部"的正确调用序列，否则只能保持固定姿势；
3. **触摸反应**：把 PC 的 7 条フリック diff 时间线接到触摸（`_diffTimelineSlot` 有 6 个槽位）；
4. **口型**：语音时按 `face_talk` 帧表写入（PC 见 `override.nut:14079/14099`）；
5. **瘦身**：34 MB 主要来自 2048×4096 全量 RGBA8，可按 icon 包围盒重排压到 10 MB 量级。