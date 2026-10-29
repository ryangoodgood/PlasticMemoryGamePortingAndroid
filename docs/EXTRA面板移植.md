# EXTRA 内部四个面板的移植（数据驱动，无手写坐标）

> 状态：**面板本体已可用**（ALBUM / MUSIC / MOVIE / DIARY 四个页面板 + 左侧标签列合成）。
> 未完成：点击交互、进场/出场动画、组内变体翻页、正在播放高亮 —— 见 §七。
> 相关提交：`7cc6691`（面板接入）、本轮（页码/九格/五行/合成）。
> 取证记录：`work/_ex2_notes.md`、`work/_ex2_geom_*.txt`、`work/_ex_spec.md`（若有）。

## 一、它替代了什么

之前 EXTRA 的五个子页（CG 图鉴 / BGM / 影片 / 日记 / 回想）是 `GalleryActivity` 里的
**Kotlin 自绘网格**（行列坐标写在代码里）。现在改成**原版 motion 面板**：由 `MotionDoc`
解释 `pm_extra_*` 的 PSB，几何全部来自 JSON 的 layer 树 + `source.<page>.icon`。

## 二、数据来源（唯一来源，不含猜测）

| 用途 | 文件 | 说明 |
|---|---|---|
| 面板美术/几何 | `assets/motion/pm_extra_{album,music,movie,memory}/` | 4 个包，`screenSize` 全 960×544（k=1，无缩放） |
| 左侧标签列 | `assets/motion/pm_extra_panel/` | `BG/normal` 四行 + `PANEL/normal` |
| **条目顺序/条数/页数** | `assets/config/{cgmode,musicmode,moviemode,replaymode}.json` | 游戏配置包解出来的原文，**进仓库**（例外规则见 `.gitignore`） |
| 解锁状态 | `assets/unlocks.json` / `flow` 的 `readed` | 只用来查"解没解锁" |

获取/补齐资源：`Android/tools/fetch_motion_assets.ps1`（幂等，从外部解包树拷 8 个 motion 包 + 4 个 config json）。

配置包与面板的对照（`work/_ex2_notes.md` 日志原值）：

| 面板 | 配置包 | 条目 | 面板 slotCount | 每屏格数 | 结果 |
|---|---|---|---|---|---|
| ALBUM | `cgmode` 89 组 | 89 | 89 | 9 | **10 页**（`01/10`…`10/10`） |
| MUSIC | `musicmode` | 52 | 52 | 5 | 首屏 001–005 |
| MOVIE | `moviemode` | 8 | 8 | 9 | 8 填满 + 第 9 格占位 |
| DIARY | `replaymode` | 81 | 81 | 21 | 首屏 21 条 |

交叉校验：`cgmode` 89 组的**首变体小写名**与 `thumbnail/on_parts` 的 `tumbs` t=1..89 帧 icon **逐条相等且同序**；
`filelist.cg`=184，而 `cgmode` 组内变体合计 **185** —— 旧清单少 1 条，以配置包为准。

## 三、四个面板的渲染配方

所有面板：`screenSize` 960×544、底板状态 `normal`（`lastTime=1`，取 t=0）。

### 3.1 ALBUM（`pm_extra_album`）
- 底板：`album/normal` 的 `album#001/album_win` **745×471 @(215,20)**；
- 九格：`album_movie_base` + `album_movie_bank` **210×118**，中心 x=358/588/818、y=144/274/404；
  实际用 `areaBoxes()` 的 `bt_00..bt_08` 取矩形（中心 357/587/817 × 143/273/403）；
- 每格内容：`thumbnail/on_parts` 的 `no` 参数（t=1..89 → 216×120 缩略图；t=0 = `album_movie_bank` 占位）；
- 页码：`album/normal` 里 `counter_lay` 的 **4 个 `digit` 位**（中心 x=316/332/364/380, y=46）+ `slash`(348)，
  字形由 **`counter/digit` 的 `count` 0..9** 逐位取；左右分组按 slash 的 x 分（数据里 `cur_x0/cur_0x`、`max_x0/max_0x`）；
- 解锁判定：**组内任一变体已读**（用图标名判断会漏掉 B/C 已读的组）。

#### NEW 角标（2026-10-21 实测通过）

- 数据：角标是 `thumbnail/new` 这个**状态**（2 帧）——t=0 `{"opa":0,"mask":1024}`（淡入起点）、t=1 `{"coord":[2,2],"mask":2}`（没写 opa ⇒ 复位成默认 = 全不透明）；
  外层容器 `lay` 还有 `coord(-85,-51)` 的位移，部件是 41×17 的 `album_movie_new`。
- 位置：**格子中心 +（角标部件坐标 − 缩略图部件坐标）**，实测差 **(−83,−49) px** ⇒ 落在格子左上角。
- 判据：**组已解锁，但组内还有没读过的变体**（`Flow.readed` 不含该变体名的小写）。
- 数据侧统计（当前存档）：`cgmode` 89 组里 **67 组全读完 / 7 组一个没读 / 15 组部分读** ⇒ 角标会出现在那 15 组所在的页。
  第 1 页 `new=0`（1–9 组都读完），第 2 页 `new=1`（第 15 组 2/3），与统计一致。
- 注意：`thumbnail/off` 的组成是 **`base`(album_movie_base) + `thumbnail`(on_parts) + `new`(new)**，三者同锚点 (0,0)
  ⇒ 角标不是"外挂一层"，而是格子自身的第三个子状态。

### 3.2 MUSIC（`pm_extra_music`）
- 底板 `music/normal`；5 行 `panel` **674×58** @x=239、y=**87/167/247/327/407**（间距 80）；
- 行标题：`bt_panel/on_parts` 的 `no`（顺序 = `musicmode` 的 52 首，含 `PM_BGM044a/044b`、`PM_BGM048` 的原始次序）；
- 表头：`base1/base2/base3` @x=266/395/485, y=39（REPEAT ALL / REPEAT / RANDOM 三态）；
- 滑块：`knob` 12×54 @(930,77)；两端取自数据（slider=0/1 → y=102/442），中间按索引**线性插值**（推导，非数据）。

### 3.3 MOVIE（`pm_extra_movie`）
- 底板 `movie/normal`；9 格 `base`+`tumbs` **212×120**，x0=252/482/712、y0=84/214/344；
- 顺序 = `moviemode` 的 8 项（`op`,`PM_MV001`,`PM_MV002`,`PM_MV003`,`PM_MV004`,`PM_MV012`,`PM_MV010`,`PM_MV011`）；
- 聚焦框 `waku_b`：`thumbnail/on` 里 label=`waku_b` 的部件（`album#000` 的 234×128 `album_movie_active`）。

### 3.4 DIARY（`pm_extra_memory`）
- 底板 `memory/normal`；**21 格 7×3**，底部滑块；
- 格子内容是**条目标题图**：`bt_memory/oncomment`（"ストーリー01 / 仕事01… / 休息01…"），
  **不是 CG 缩略图**（任务书里"有 CG 的场景用缩略图"在数据里没有对应参数，故未实现）。

## 四、左侧标签列必须与该页面板**合成**画

`album/music/movie/memory` 各自的 `line_l/line_r/circle_l/circle_s` 落在 x=0..193 的左边缘，
它们不是面板装饰，而是**左侧标签列"选中那一行"的圈 + 下划线**。证据链（全部来自数据）：

1. 四个层的 `parameterize = null`，`album` 六个状态的 `parameter` 全为 `[]` ⇒ **没有参数能移动它们**；
2. 位置来自父容器：`circle_l` 自身无 coord、中心 (37,99) ⇒ 父级 `panel_lay` 的 coord = **(−443,−173)**；
3. `pm_extra_panel/BG/normal` 的四行 `外まる非選択` coord = **(−443,−173)(−443,−126)(−443,−79)(−443,−32)**，
   第一个正好等于 album 的 `panel_lay` 锚点；
4. 四张页面板同一组件的中心 y = album **99** / music **147** / movie **193** / memory **239**，与上面四行 y **一一对齐**
   ⇒ 每个包把自己的"选中圈"写死在自己那一行，**不需要参数**。

⇒ 结论："**无参数定位，但位置信息在数据里（各包容器 coord）**"，不是"数据里没有"。
叠放顺序：**`pm_extra_panel` 先、页面板后**（`BG` 是整屏底，若在上会盖掉窗口）。
调试开关：`--ei mbase 1`（默认 0，正式流程尚未改为默认——见 §七）。

## 五、代码入口

| 位置 | 作用 |
|---|---|
| `StageRenderer.EXTRA_PANEL_OBJ` | 包名 → 底板对象名（album/music/movie/memory），**不含坐标** |
| `StageRenderer.drawScreen()` | 四个页面板分支 + `mbase` 合成分支 |
| `StageRenderer.setScreenParam(i)` | 面板自己的离散参数（`--ei mparam`），与标题菜单的 `param` 无关 |
| `StageRenderer.setGeomDump(true)` | `--ei mparts 1` 打印 `GEOM` 几何表（label/icon/x/y/w/h/中心/zx/zy/opa/bm） |
| `MainActivity` | `--es mscreen <pkg> --es mstate <state> [--ei mparam N] [--ei mbase 1] [--ei mparts 1]` |

## 六、验证方法

```powershell
# 1:1 截图（960×670 = 960×544 舞台 + 顶部 65 px 状态栏 + 底部 61 px 导航栏）
adb shell wm size 960x670
adb shell am start -n com.plamemo.player/.MainActivity --es mscreen pm_extra_album --es mstate normal --ei mbase 1 --ei mparam 0
adb shell screencap -p /sdcard/a.png; adb pull /sdcard/a.png work/_smoke/a.png
adb shell wm size reset
```

标题/菜单/存档页回归：`python tools/verify_start.py` → 应在 **2.384 / 0.77x / 1.89x** 附近。

## 七、行为规格（脚本层取证，接线时的唯一依据）

> 出处：`work/_sc_extra.md`（70 KB，逐条 `文件:行` + 原文），脚本在 `work/script_src/*.nut`。
> 标记：`【脚本】` = 直接读出的；`【数据】` = 回查已解包 motion/config JSON 得到的。

### 7.1 四行入口与页面

| 左侧行 | 入口函数【脚本】 | 页面板 | 内容 |
|---|---|---|---|
| ALBUM | `title_extra_album` | `pm_extra_album`（`motion="show"`、`forcus=0`） | `cgmode` 89 组 |
| MUSIC | `title_extra_music` | `pm_extra_music` | `musicmode` 52 首 |
| MOVIE | `title_extra_movie` | `pm_extra_movie` | `moviemode` 8 部 |
| **DIARY** | `title_extra_memory` | **`pm_extra_memory`（21 格）** | `replaymode` 81 条；**点格子才进 `pm_extra_diary` 正文页** |

⇒ **没有"第四个页面板"**：DIARY 行先开 memory 页，再由格子进 `pm_extra_diary` 的正文页（一页一条，`m_page_max = getCgCount() = 81`）。

### 7.2 各页交互（脚本原文要点）

| 页面 | 点一格 | 翻页 / 滚动 | 返回 |
|---|---|---|---|
| ALBUM | `playCg(n)` → `execCg` → `checkAppFunc("execCgView")` | **L/R（key 512/256）→ `setMotion("left"/"right", true)`** + `setupPanel(∓1)`；另有 `FlickControl(120)` 横甩 | cancel → `onProcess("cancel")` → 回 EXTRA hub |
| MUSIC | `selectMusic(n)` + `playMusic()` → `musicObj.play(name, loop)` | **行滚动**：5 行 ×1 列，`m_pos_max = 52-5 = 47`；Up/Down（key 64/128）→ `setMotion("up"/"down", true)`；`SwipeControl(60)`；repeat 键（2048）→ 4 态（无/全曲/单曲/随机），写变量 `repeat` | 同上 |
| MOVIE | `startMovie(n)` → `setMotion("hide2")` → 播；结束时 `setMotion("show2")` + 打已读 | **没有翻页**（8 部塞 3×3=9 格，`m_pos_max = 0`） | 同上 |
| MEMORY | `showDiary(n)`（`n += m_pos*m_columns`）→ 写 `focus/pos` + `m_next_func="extra_diary"` | **行滚动**：7 列 ×3 行 = 21 格、共 12 行、`m_pos_max = 12-3 = 9`；`slider` + `SwipeControl(80)` | 同上 |
| DIARY 正文 | — | Prev/Next（key 512/256）→ `setMotion("prev"/"next")` + 变量 `text`/`text_base` | `shutDown()` → `onProcess(m_page)` → **回 memory 页** |

### 7.3 左侧标签列

- 点一行**不发任何 motion**，只改变量 `item_%02d::select`（0=off / 1=on / 2=over / 3=out；当前项 = 2，旧的 on/over 退 3）【脚本】；
- 选中态的**动画由数据承担**：`pm_extra_panel` 的 `bt_album|bt_music|bt_movie|bt_diary` 的 `select` 子状态（0..4）【数据】；
- **没有左右方向**：点一行 = `hide`(31 帧) 关当前页 + 重开目标页 `show`【脚本+数据】；
- 这解释了 §四 的"选中圈"为什么每包写死在自己那行 —— 它跟 `select` 变量是两套并行的视觉，不互相驱动。

### 7.4 MEMORY 格子的三态变量

`bt_XX::type = [0]/1000`、`bt_XX::comment = [0]%1000`、`bt_XX::unread = !getArraySystemFlag("diary",n,1)`、`setDisable(bt_XX, …)`【脚本】。
⇒ 21 格的内容/角标**全部由这三个变量驱动**，不是由参数扫出来的 —— 这是 Android 端接 MEMORY 格子的正确入口。

### 7.5 comment 栏（底部蓝带 + 箭头）

`pm_extra_panel` 的 `BG/comment_album|music|movie|diary`（各 20 帧）负责，脚本侧只在进页/选格时把当前的"说明文本"交给面板（详见 `_sc_extra.md` §四）。

### 7.6 三个容易做错的细节（都是脚本原文）

1. **左侧标签列的"可视块"在背景层，`PANEL` 层是透明热区**：可见的底图 + 4 行 Tab + comment 带画在 `m_extraBg`（`::BasicLayer`，priority 5，**在面板之下**）；
   而 `PANEL` 里的 `bt_01..04` 全是 **`opa:0` 的透明热区**（priority 22，只用于点击命中）。
   ⇒ Android 端**命中检测要用 `PANEL` 的 `area`/`bt_*` 矩形，但视觉要从 `BG/normal` + `bt_*` 的 select 子状态来**，两者父坐标系可能差 16 px/单位，需换算后实测对齐。
2. **点格子后 13 帧 `::sync()` 防误触**（`override.nut` 3562 / 4602 / 5219 / 5619，≈0.22 s）——数据里查不到，只能从脚本读出来；不照抄会出现"连点两下跳两页"。
3. **`toNext()` 的变量名是错的**（`override.nut:5931-5932` 写 `textbase`/`rext`，正确应是 `text_base`/`text`）⇒ 日记"下一页"方向其实没设变量。要 1:1 就得照抄这个 bug（`toPrev()` 是对的）。

另外两条与资源有关：
- **CG 全屏查看器是独立面板** `pm_extra_cgview.psb`（`MyApplication.execCgView` 打开，priority 26）——**已进 assets**（`fetch_motion_assets.ps1` 已加）；实测点 ALBUM 第一格能显示 `pm_ev001a.webp`（960×544）。
- **DIARY 正文不是文本而是图**：`pm_extra_diary` 的 `page` 对象 `text`/`text_base` 各 **83 帧（t=0 空，t=1..81 = 81 篇）**，每帧 `content.src/icon` 指向图集（例 t=1 `tex#002/0003`、t=2 `tex#004/0014`）⇒ 实现是"第 N 篇 = 画 `page/text` 于 **t = N+1**"，不是自己排版文字；`replaymode` 的 `.txt` 只用于解锁判定。

### 7.8 手势已实测通过（2026-10-21）

用 `adb shell input swipe` 在模拟器上实测（`wm size 960x670`、`--ei extra 1 --ei extratab N`）：

| 手势 | 实测日志 | 结果 |
|---|---|---|
| MUSIC 竖滑 240 px / 400 ms | `extra: swipe dy=-239.7 scale=60.0 steps=3 hold=24f tab=1` → `pos 0→1→2→3`，`moved=3`；面板变成 `first=4 drawn=5 names=PM_BGM004..008` | ✅ 按 `abs(dy)/60` 走 3 行（脚本是**整数截断** `tointeger()/m_scale`，239.7/60=3.99 → 3，不是 4） |
| MEMORY 竖滑 240 px / 400 ms | 画面从「ストーリー01 / 仕事01…」滚到「仕事14…休息18」，底部 comment 变「仕事13 サラの回収」 | ✅ 按行滚动（7 列 × 3 行，一行 7 格） |
| ALBUM 横甩 | `extra: album flick prev/next page 1→2 / 2→1`（含 wrap `1→10`） | ✅ |
| DIARY 横甩 | `diary flick next → idx=1 frame=t=2` / `prev → idx=0 frame=t=1` | ✅ |
| 快速竖滑 150 ms（≈9 帧） | `extra: swipe ignored (hold=9f <= 10f, 脚本 s_swipe_limit)` | ✅ **符合脚本**（`s_swipe_limit = 10`），不是 bug |

⇒ 之前"只走 1 行"是**测试用的甩动太短**（dy≈60），不是实现问题；**手势这块可以结案**。

### 7.9 页翻转没有按钮（重要，别再猜矩形）

`pm_extra_album` 的 `motioninfo` 里**只有 9 个格子按钮（`bt_00..08` → `playCg(n)`）和一个 `cancel`**，**没有任何 prev/next 按钮**；
`album/normal` 渲染出的 28 个部件里也没有 L/R 箭头 —— 画面上那个 `L ◀ 01/10 ▶ R` 是**底板图集 `album#001/album_win` 里烘死的装饰/键盘提示**。

⇒ 手机端正确的翻页输入是：**横甩**（ALBUM/DIARY，脚本 `FlickControl(120)`）、**竖滑**（MUSIC/MEMORY，`SwipeControl(60/80)`）；
键盘语义是 key 512/256（左右）与 64/128（上下）。**不要给 pager 造点击矩形**（早期版本那样做，实测 `extra tap 414,45 → miss`）。

### 7.10 CG 查看器：组内变体（2026-10-21 实测通过）

- 内容：`cgmode` 每行 = `[缩略图号, 变体1, 变体2…]`（行长 2..13）⇒ 点一格要把**整行**记住；
- 规则（脚本 `MyCGViewFunction.next()`，`override.nut:3873-3886`）：**只有 `len > idx+1` 才前进，不 wrap、没有 prev**；
  切换动作是 `fade_out(旧) → visible=false → idx++ → initialize() → visible=true → opa 0 → fade_in(新) → setPosition()`；
- 实测：点第 1 格 → `extra: cg group i=0 variants=PM_EV001A,PM_EV001B` → 加载 A；横甩 → `cgnext` → `cg next → idx=1/1 name=PM_EV001B` → 加载 B；
  再横甩 → **`cg next at edge idx=1/1`（不动）**，与脚本一致；
- 右甩无动作（脚本没有 prev，明确回 `cg-prev-none`）；
- 退出：脚本 `done()` 是"SE cancel → fade_out → `m_hide=true` → `setMotion("hide")`（31 帧）"；我们目前直接关闭（**差 hide 那 31 帧**，见 §八）。

- **UI 切换**（2026-10-21 接上）：看 CG 时点一下 = 切 `pm_extra_cgview` 的 `disp`（脚本 `changeDisp` 就是 `disp=1-disp`+播 show/hide）。
  该面板 `cgview/show` 里只有一个 **32×32 的 `base` @(0,0)**（canvas 1280×720 ⇒ k=0.75、dy=(544−720·0.75)/2=2），
  实测叠上去**肉眼看不出内容**（图集那一格基本透明）⇒ 视觉贡献≈0，但状态机与点击行为已按数据/脚本接好，日志 `extra: cgview disp=show|hide`。
  注：CG 的**关闭**仍由返回键直接关，脚本 `done()` 里那 31 帧 `hide` 动画未做（见 §八）。
## 七点五、按 PC 录屏（`Android/屏幕录制 2026-10-21 125150.mp4`）修的四处

用户提供了一段**原版 PC 录屏**作为正确行为参考，逐条对照后：

| # | 现象（我们） | PC 录屏里的正确样子 | 处理 |
|---|---|---|---|
| 1 | 切页时面板窗口滑进来、**CG 缩略图留在原地** | 缩略图随窗口一起滑（窗口内容跟着 `list_lay` 走） | ✅ 已修：过渡态取 `list_lay` 的位移（「当前帧 − 末帧」）加到 9 格与页码上 |
| 2 | MUSIC 曲名**居中** | 曲名紧贴播放键**左对齐**（PC 帧：文字起点 ≈297、行左 ≈232） | ✅ 已修：左边缘放到「行左 + 65 px」（65 是从录屏量出来的） |
| 3 | MOVIE 有**第 9 个格子**（占位图） | 只有 **8 格**（3+3+2），第 9 格是空背景 | ✅ 已修：把落在"超出 `moviemode` 条目数"的格子矩形里的面板部件滤掉（矩形来自 `areaBoxes`） |
| 4 | DIARY 格子只有标题，**类型图标与 NEW 角标缺失** | 每格 = 标题（上）+ 类型图标（中，书/咖啡杯）+ **NEW**（下，未读） | ⛔ **未修**：三子状态（`ontype`/`oncomment`/`onunread`）合成时参数与偏移仍不对（实测出现"标题全一样 + 全部 NEW"），已回退 |

## 七点九、按脚本规格重写：四页面板改为"面板自绘"（2026-10-22，EX7）

依据：`docs/spec/EXTRA_ALBUM_MUSIC_规格.md`、`docs/spec/EXTRA_MOVIE_MEMORY_规格.md`（每条结论都带 `override.nut` 行号）。

### 机制
- 引擎侧只有一种写法：`setVariable("<层名>::<变量>", v)`；`setDisable(name,v)` **就是** `setVariable("name::disable", v)`
  （motionpanel.nut:391-395）。渲染器不再手画格子，只负责把变量喂给数据。
- 变量表：ALBUM `bt_00..08` 的 `disable/no/new` + 翻页预填 `bt_09..17` + 页码 `cur_x0/cur_0x/max_x0/max_0x::count`；
  MUSIC `bt_01..05` 的 `no/playing/select` + 滚动槽 `bt_06`；MOVIE `bt_01..09` 的 `disable/no/new/select`；
  MEMORY `bt_00..20` 的 `disable/type/comment/unread`。

### 三个必须从数据定出来的实现细节（都踩过）
1. **绑参必须对所有深度生效**：格子是 `list_lay → bt_lay → bt_NN` 的孙子层，走 `sampleLayers()` 递归；
   旧实现只在 `sample()` 里调 `varsFor`，导致 `bt_01::no` 从未进入 `on_parts`（`no` 恒 0 = 空帧）——
   这就是"MUSIC 曲名不出现 / ALBUM 九格同图"的真根因。现在统一走 `emitLayer()`。
2. **递归深度上限 6 → 12**：MEMORY 三元素链最深 9 跳（`off → base(:ontype) → comment_lay → comment → oncomment`），
   旧上限把"小标题 + NEW"整段砍掉。
3. **没传的参数取数据里的 `rangeBegin`**，不能让它跟实例时钟自由播 —— 否则 ALBUM 翻页时
   `bt_09..17` 的 `new` 会从 0 播到 1，凭空多出 9 个 NEW 角标。
4. **type=7 裁剪窗 `zx/zy` 单位 = 32 px**（不是 16）：按 memory/music/album 三个滚动区几何反推，
   21×32=672 正好等于 7 列×96；×16 只有一半宽。

### 已删除（不是留开关）
`albumSelfDraw`、`cellStagePos`、`drawAlbumDigits/putDigit`、`drawSlotPart/slotPart/slotCount`、
`drawThumbNew`、`drawMusicSlider`、整个 `drawExtraContent`、`MotionDoc.layerOffset/layerClip`。

### 状态
- 默认（全新存档、无已读数据）：四页都只显示格子底板 —— 与"什么都没解锁"一致；
- `--ei allseen 1`（等价脚本全局 `::allSeen`）下：四页与 PC 录屏一致
  （`work/_shots_extra/diary_allseen.png` 对照 `work/_ux30b/n026.png`）。

### 七点九·补充（2026-10-22 实机复核）

| 项 | 结果 | 证据 |
|---|---|---|
| ALBUM 翻页（`left`/`right`） | ✅ **两组 9 格同时在场**滑动，页码同步 | `work/_ux/t9/t017.png`（过渡帧：左=旧页 9 格、右=新页 9 格带 NEW，计数已变 03/10） |
| DIARY 正文页 | ✅ 打开正常（需先修工具条，见下） | `work/_shots_extra/diary_page4.png`（记事本底 + `text:tex#002/0003` 预渲染正文 + 页脚 + 翻页键） |
| 新存档四页全空 | ⏳ 待确认是否为原版行为 | 规格 §2 记了 `isCgOpen/isMusicOpen/isMovieOpen` 的判据；`--ei allseen 1` 下与 PC 一致 |

**顺手修掉一个移植缺陷**：顶部工具条（AUTO/跳过/回想/图鉴/存档）只在 ADV 正文显示。
原版标题卡/主菜单/EXTRA 界面上没有这条 bar（EXTRA 是整屏 psb 面板），而我们的工具条会在点格子时弹出并**吃掉点击**
（实测：点 DIARY 第 1 格弹出工具条、正文页打不开）。

## 八、未完成 / 不知道

> **2026-10-27 状态更新（HEAD `8466080` / EX52）** —— 本节写于 2026-10-21/22，以下 5 条**已被后续提交结掉**，只作历史看：
> 第 1 条"翻页/滚动改为甩动正在做" → 已做完（`032183d` EX33 横甩只取 x、`12b8bc3` EX34 逻辑帧）；
> 第 3 条"组内变体翻页缺运行时状态源" → 已做（`d8affb0` EX31 / `c787532` EX32 / `817de2d` EX37，CG 查看器组内换变体）；
> 第 4 条"NEW / 未读 / 正在播放缺状态源" → 已做（`befdde6` EX27 写 seen 位；`work/_r27_new_badge.md`）；
> 第 6 条"MEMORY 类型图标 + 未读角标未接" → 已做（`docs/EXTRA移植完成度.md` D2 / D4，逐格绑参改由"逐格单独调 `parts()` + 手工定位"实现）；
> 第 8 条"MUSIC 正在播放未接" → 已做（同上 M2，`♪NOW PLAYING` + ‖）。
> **仍然成立的**：第 2 条里 `up/down_scroll` 未接、第 5 条 MOVIE 缩略图↔影片名无数据对应（未做解锁判定）、
> 第 7 条滑块位置是推导（线性插值）、以及"父容器缩放 `bt_lay/list_lay` 未建模"这个根因（它后来只被绕开、没有被实现）。
> 逐项现状见 [`进度总览.md`](进度总览.md)。

1. **点击交互**：格子点击已接（ALBUM→CG、MOVIE→播片、MUSIC→选中态、DIARY→正文页）；**翻页/滚动改为甩动** 正在做；~~滚动条拖动未接~~ **2026-10-29 决定：不做**（列表已可纵向拖动/甩动，滑块只是视觉冗余；`工作记录` 252）；
2. **进场/出场动画**：`show`(31 帧) 切页时播、**`hide`(31 帧) 出场时也播了**（2026-10-21：返回键从页面板回菜单时，
   先按数据时间轴播 `hide` 再切菜单，日志 `extra: page → menu (hide transition, pm_extra_xxx)` → 0.5 s 后 `extra: menu`）；
   `left`/`right` 与 type=7 **clip 裁剪窗**已接（2026-10-21：`MotionDoc` 给部件加 `clip` 矩形，来自 `clip` 层帧的
   `coord`+`zx/zy`（如 `{"coord":[120,10],"zx":23,"zy":13}` ⇒ 368×208 @(1920,160)）；渲染器按 `onSurfaceChanged`
   记下的 `viewS/viewX/viewY` 换算成 `glScissor`）。
   2026-10-21 已把"格子跟着容器滑"补上：`MotionDoc.layerOffset()` 取 `scroll_lay` 在过渡时刻的位移，
   `drawExtraContent` 把它加到 9 格的槽心上 ⇒ **翻页时胶片会从右边滑进来**（逐帧录屏可见：扫描行在过渡期间"无内容"，
   因为格子已滑到画面右侧，之后回到位）。同时修正两处**过渡态专属 bug**：槽位矩形与页码都必须取 `normal` 状态
   （过渡态的 area 是 21 个、`counter_lay` 排布也不同，直接用会把每页格数算成 21、总页数显示成 5）。
   **clip 已校准并启用**（2026-10-21）：关键是搞清 `coord` 的**单位是 px、原点是画布中心**
   （`contentOf` 里 `coord` 原样取、不乘 16），于是 `clip` 层的舞台矩形 = `(480,272) + 累积coord − 尺寸/2`
   ⇒ `album/right` 实测 **404,170 368×208**，正落在面板 9 格区域上；`glScissor` 生效后逐帧截图可见
   "格子从窗口右侧滑进来、在窗口边界被裁掉"。同时修正位移算法：`layerOffset` 会累加祖先 coord，
   必须取「当前帧 − 末帧」才是真正的滑动量。`up/down_scroll` 仍未接；
3. **组内变体翻页**（ALBUM 同组 A/B/C）缺运行时状态源；
4. **NEW 角标 / 未读角标 / 正在播放高亮 / 逐行置灰**缺运行时状态源；
5. ~~**BGM 音频资产缺失**~~ **→ 已更正（2026-10-21，子代理实测推翻）**：`sound` 包**不在** `Android/assets`，而在 **`Android/psv/`**（`sound_body.bin` 97.7 MB + `sound_info.psb.m.json`），由 `Android/src/app/build.gradle.kts:34` 的
   `sourceSets["main"].assets.srcDirs("src/main/assets", "../../assets", "../../psv")` 并进 APK 的 assets。
   `sound_info.psb.m.json` 的 `file_info` 给出 `pm_bgm001 → [offset, size]` 等 165 条；实机点 MUSIC 第 1 行日志为
   `decoded pm_bgm001 riff@540 bytes=2454568 pcm=15708160` / `bgm start pcm=15708160 sr=48000 ch=2` ⇒ **BGM 播放链路通**。
   ⚠️ 教训：只查 `Android/assets` 会得出"没有音频"的错结论，**必须看 `build.gradle.kts` 的 assets 目录合并**。
5. **MOVIE 缩略图 ↔ 影片名**：缩略图 icon 是 `tex#002/0010..0016`（无语义），配置包只有 8 个名字，对应关系数据里没写 ⇒ 影片格**未做解锁判定**（只能假定顺序 = `moviemode`）；
6. **MEMORY 格子的"类型图标 + 未读角标"未接**（2026-10-21 试过并回退）：数据上它们是 `bt_memory/off` 的三个子状态
   ——`ontype`(param `type` 0..4)、`oncomment`(param `comment` 0..81)、`onunread`(param `unread` 0..1，内部再嵌 `NEW`)；
   而 `off` 自身 `parameter=[]`。**同一帧叠三个子状态会算错位置**：各子状态部件自带 `cx/cy`，本渲染器按"槽心"定位格子
   （`drawSlotPart` 不吃部件自身 cx/cy），实测出现"格子空白 + NEW 跑到面板外"，故回退成只画 `oncomment`（现状正确）。
   要接这两个，得先统一"子状态部件坐标 → 槽心"的换算。
   **2026-10-21 第二轮诊断（加到 `MotionDoc.sample()` 的临时日志）得到更根本的原因**：
   面板 `memory/normal` 的 `bt_lay` 下**已经嵌了 21 个 `bt_XX` 细胞层**，它们会在面板级
   `parts()` 里被递归求值，而那时传下去的是**面板级 prm**（`select/disable/repeat/param/count/title`），
   不含 `comment`/`type`；日志实测 `prmDbg ontype params={select..title} range={type=4.0}`。
   ⇒ **一个 `params` map 表达不了"每格不同的 `comment`/`type`"**（引擎是按 UI 控件逐格绑参的），
   所以只能像现在这样**逐格单独调 `parts()` 再手工定位**；而 `off` 里三个子状态的嵌套偏移
   （`comment` (0,48)、`onunread` (0,400)）与槽心之间的**尺度换算没有数据可依**（细胞层是否带 zx/zy 缩放没查到），
   这就是"类型图标/未读角标"至今没接的真正原因。
7. 滑块中间位置是**推导**（线性插值），非数据。
8. **MUSIC 的"正在播放"（`bt_panel/nowplaying`）未接**（2026-10-21 试过并回退）：该状态是 **11 根均衡器竖条**
   （`music_playing_1..11`，tex#000 的 0012..0022），但它们的坐标是**面板局部空间**里的 4384..6288 px，
   跨度约 1900 px —— 说明父容器带一个我们**还没建模的缩放**（同一个 `bt_panel/on` 里 `name` 文本层也在 **−4480 px**）。
   试过两种锚点：按第一根竖条归一到行中心（竖条压在标题字上）、按 `playing` 图标中心（`on` 里其实没有 `playing`，
   只有 `off` 有）—— 都不成立，已回退。**要接它，得先给 `MotionDoc` 加"父容器缩放"语义**（`bt_lay`/`list_lay` 的 zx/zy）。

以上每一条都写明了"缺什么"，没有用猜测填补。
