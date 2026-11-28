# EXTRA 系统（总览：面板移植 / 完成度 / 剩余任务）

> **本文是 EXTRA 相关内容的唯一入口**（2026-10-31 由三份文档合并而成）。
> 原 [EXTRA面板移植.md](EXTRA面板移植.md) / [EXTRA移植完成度.md](EXTRA移植完成度.md) / [EXTRA_未完成任务与进度.md](EXTRA_未完成任务与进度.md) 已改为跳转页。
> 规格细节见 spec/：[CONFIG_HELP_规格.md](spec/CONFIG_HELP_规格.md)、[EXTRA_ALBUM_MUSIC_规格.md](spec/EXTRA_ALBUM_MUSIC_规格.md)、[EXTRA_MOVIE_MEMORY_规格.md](spec/EXTRA_MOVIE_MEMORY_规格.md)。

## 导航

| 部分 | 内容 | 什么时候看 |
|---|---|---|
| [A. 四面板移植](#a-四面板移植数据驱动无手写坐标) | 数据来源、渲染配方、标签列合成 | 改面板渲染时 |
| [B. 完成度清单](#b-移植完成度清单逐项对照) | 35 项逐条状态 | 判断"这块到底做完没" |
| [C. 未完成任务](#c-未完成任务与进度) | 剩余项与边界 | 接手/收尾时 |


## A. 四面板移植（数据驱动，无手写坐标）

> 源文件原题：四面板移植（数据驱动，无手写坐标）（EXTRA面板移植.md）　数据来源、每页渲染配方、左侧标签列合成、页码算法

> 状态：**面板本体已可用**（ALBUM / MUSIC / MOVIE / DIARY 四个页面板 + 左侧标签列合成）。
> 未完成：点击交互、进场/出场动画、组内变体翻页、正在播放高亮 —— 见 §七。
> 相关提交：`7cc6691`（面板接入）、本轮（页码/九格/五行/合成）。
> 取证记录：`work/_ex2_notes.md`、`work/_ex2_geom_*.txt`、`work/_ex_spec.md`（若有）。

### 一、它替代了什么

之前 EXTRA 的五个子页（CG 图鉴 / BGM / 影片 / 日记 / 回想）是 `GalleryActivity` 里的
**Kotlin 自绘网格**（行列坐标写在代码里）。现在改成**原版 motion 面板**：由 `MotionDoc`
解释 `pm_extra_*` 的 PSB，几何全部来自 JSON 的 layer 树 + `source.<page>.icon`。

### 二、数据来源（唯一来源，不含猜测）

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

### 三、四个面板的渲染配方

所有面板：`screenSize` 960×544、底板状态 `normal`（`lastTime=1`，取 t=0）。

#### 3.1 ALBUM（`pm_extra_album`）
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

#### 3.2 MUSIC（`pm_extra_music`）
- 底板 `music/normal`；5 行 `panel` **674×58** @x=239、y=**87/167/247/327/407**（间距 80）；
- 行标题：`bt_panel/on_parts` 的 `no`（顺序 = `musicmode` 的 52 首，含 `PM_BGM044a/044b`、`PM_BGM048` 的原始次序）；
- 表头：`base1/base2/base3` @x=266/395/485, y=39（REPEAT ALL / REPEAT / RANDOM 三态）；
- 滑块：`knob` 12×54 @(930,77)；两端取自数据（slider=0/1 → y=102/442），中间按索引**线性插值**（推导，非数据）。

#### 3.3 MOVIE（`pm_extra_movie`）
- 底板 `movie/normal`；9 格 `base`+`tumbs` **212×120**，x0=252/482/712、y0=84/214/344；
- 顺序 = `moviemode` 的 8 项（`op`,`PM_MV001`,`PM_MV002`,`PM_MV003`,`PM_MV004`,`PM_MV012`,`PM_MV010`,`PM_MV011`）；
- 聚焦框 `waku_b`：`thumbnail/on` 里 label=`waku_b` 的部件（`album#000` 的 234×128 `album_movie_active`）。

#### 3.4 DIARY（`pm_extra_memory`）
- 底板 `memory/normal`；**21 格 7×3**，底部滑块；
- 格子内容是**条目标题图**：`bt_memory/oncomment`（"ストーリー01 / 仕事01… / 休息01…"），
  **不是 CG 缩略图**（任务书里"有 CG 的场景用缩略图"在数据里没有对应参数，故未实现）。

### 四、左侧标签列必须与该页面板**合成**画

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

### 五、代码入口

| 位置 | 作用 |
|---|---|
| `StageRenderer.EXTRA_PANEL_OBJ` | 包名 → 底板对象名（album/music/movie/memory），**不含坐标** |
| `StageRenderer.drawScreen()` | 四个页面板分支 + `mbase` 合成分支 |
| `StageRenderer.setScreenParam(i)` | 面板自己的离散参数（`--ei mparam`），与标题菜单的 `param` 无关 |
| `StageRenderer.setGeomDump(true)` | `--ei mparts 1` 打印 `GEOM` 几何表（label/icon/x/y/w/h/中心/zx/zy/opa/bm） |
| `MainActivity` | `--es mscreen <pkg> --es mstate <state> [--ei mparam N] [--ei mbase 1] [--ei mparts 1]` |

### 六、验证方法

```powershell
adb shell wm size 960x670
adb shell am start -n com.plamemo.player/.MainActivity --es mscreen pm_extra_album --es mstate normal --ei mbase 1 --ei mparam 0
adb shell screencap -p /sdcard/a.png; adb pull /sdcard/a.png work/_smoke/a.png
adb shell wm size reset
```

标题/菜单/存档页回归：`python tools/verify_start.py` → 应在 **2.384 / 0.77x / 1.89x** 附近。

### 七、行为规格（脚本层取证，接线时的唯一依据）

> 出处：`work/_sc_extra.md`（70 KB，逐条 `文件:行` + 原文），脚本在 `work/script_src/*.nut`。
> 标记：`【脚本】` = 直接读出的；`【数据】` = 回查已解包 motion/config JSON 得到的。

#### 7.1 四行入口与页面

| 左侧行 | 入口函数【脚本】 | 页面板 | 内容 |
|---|---|---|---|
| ALBUM | `title_extra_album` | `pm_extra_album`（`motion="show"`、`forcus=0`） | `cgmode` 89 组 |
| MUSIC | `title_extra_music` | `pm_extra_music` | `musicmode` 52 首 |
| MOVIE | `title_extra_movie` | `pm_extra_movie` | `moviemode` 8 部 |
| **DIARY** | `title_extra_memory` | **`pm_extra_memory`（21 格）** | `replaymode` 81 条；**点格子才进 `pm_extra_diary` 正文页** |

⇒ **没有"第四个页面板"**：DIARY 行先开 memory 页，再由格子进 `pm_extra_diary` 的正文页（一页一条，`m_page_max = getCgCount() = 81`）。

#### 7.2 各页交互（脚本原文要点）

| 页面 | 点一格 | 翻页 / 滚动 | 返回 |
|---|---|---|---|
| ALBUM | `playCg(n)` → `execCg` → `checkAppFunc("execCgView")` | **L/R（key 512/256）→ `setMotion("left"/"right", true)`** + `setupPanel(∓1)`；另有 `FlickControl(120)` 横甩 | cancel → `onProcess("cancel")` → 回 EXTRA hub |
| MUSIC | `selectMusic(n)` + `playMusic()` → `musicObj.play(name, loop)` | **行滚动**：5 行 ×1 列，`m_pos_max = 52-5 = 47`；Up/Down（key 64/128）→ `setMotion("up"/"down", true)`；`SwipeControl(60)`；repeat 键（2048）→ 4 态（无/全曲/单曲/随机），写变量 `repeat` | 同上 |
| MOVIE | `startMovie(n)` → `setMotion("hide2")` → 播；结束时 `setMotion("show2")` + 打已读 | **没有翻页**（8 部塞 3×3=9 格，`m_pos_max = 0`） | 同上 |
| MEMORY | `showDiary(n)`（`n += m_pos*m_columns`）→ 写 `focus/pos` + `m_next_func="extra_diary"` | **行滚动**：7 列 ×3 行 = 21 格、共 12 行、`m_pos_max = 12-3 = 9`；`slider` + `SwipeControl(80)` | 同上 |
| DIARY 正文 | — | Prev/Next（key 512/256）→ `setMotion("prev"/"next")` + 变量 `text`/`text_base` | `shutDown()` → `onProcess(m_page)` → **回 memory 页** |

#### 7.3 左侧标签列

- 点一行**不发任何 motion**，只改变量 `item_%02d::select`（0=off / 1=on / 2=over / 3=out；当前项 = 2，旧的 on/over 退 3）【脚本】；
- 选中态的**动画由数据承担**：`pm_extra_panel` 的 `bt_album|bt_music|bt_movie|bt_diary` 的 `select` 子状态（0..4）【数据】；
- **没有左右方向**：点一行 = `hide`(31 帧) 关当前页 + 重开目标页 `show`【脚本+数据】；
- 这解释了 §四 的"选中圈"为什么每包写死在自己那行 —— 它跟 `select` 变量是两套并行的视觉，不互相驱动。

#### 7.4 MEMORY 格子的三态变量

`bt_XX::type = [0]/1000`、`bt_XX::comment = [0]%1000`、`bt_XX::unread = !getArraySystemFlag("diary",n,1)`、`setDisable(bt_XX, …)`【脚本】。
⇒ 21 格的内容/角标**全部由这三个变量驱动**，不是由参数扫出来的 —— 这是 Android 端接 MEMORY 格子的正确入口。

#### 7.5 comment 栏（底部蓝带 + 箭头）

`pm_extra_panel` 的 `BG/comment_album|music|movie|diary`（各 20 帧）负责，脚本侧只在进页/选格时把当前的"说明文本"交给面板（详见 `_sc_extra.md` §四）。

#### 7.6 三个容易做错的细节（都是脚本原文）

1. **左侧标签列的"可视块"在背景层，`PANEL` 层是透明热区**：可见的底图 + 4 行 Tab + comment 带画在 `m_extraBg`（`::BasicLayer`，priority 5，**在面板之下**）；
   而 `PANEL` 里的 `bt_01..04` 全是 **`opa:0` 的透明热区**（priority 22，只用于点击命中）。
   ⇒ Android 端**命中检测要用 `PANEL` 的 `area`/`bt_*` 矩形，但视觉要从 `BG/normal` + `bt_*` 的 select 子状态来**，两者父坐标系可能差 16 px/单位，需换算后实测对齐。
2. **点格子后 13 帧 `::sync()` 防误触**（`override.nut` 3562 / 4602 / 5219 / 5619，≈0.22 s）——数据里查不到，只能从脚本读出来；不照抄会出现"连点两下跳两页"。
3. **`toNext()` 的变量名是错的**（`override.nut:5931-5932` 写 `textbase`/`rext`，正确应是 `text_base`/`text`）⇒ 日记"下一页"方向其实没设变量。要 1:1 就得照抄这个 bug（`toPrev()` 是对的）。

另外两条与资源有关：
- **CG 全屏查看器是独立面板** `pm_extra_cgview.psb`（`MyApplication.execCgView` 打开，priority 26）——**已进 assets**（`fetch_motion_assets.ps1` 已加）；实测点 ALBUM 第一格能显示 `pm_ev001a.webp`（960×544）。
- **DIARY 正文不是文本而是图**：`pm_extra_diary` 的 `page` 对象 `text`/`text_base` 各 **83 帧（t=0 空，t=1..81 = 81 篇）**，每帧 `content.src/icon` 指向图集（例 t=1 `tex#002/0003`、t=2 `tex#004/0014`）⇒ 实现是"第 N 篇 = 画 `page/text` 于 **t = N+1**"，不是自己排版文字；`replaymode` 的 `.txt` 只用于解锁判定。

#### 7.8 手势已实测通过（2026-10-21）

用 `adb shell input swipe` 在模拟器上实测（`wm size 960x670`、`--ei extra 1 --ei extratab N`）：

| 手势 | 实测日志 | 结果 |
|---|---|---|
| MUSIC 竖滑 240 px / 400 ms | `extra: swipe dy=-239.7 scale=60.0 steps=3 hold=24f tab=1` → `pos 0→1→2→3`，`moved=3`；面板变成 `first=4 drawn=5 names=PM_BGM004..008` | ✅ 按 `abs(dy)/60` 走 3 行（脚本是**整数截断** `tointeger()/m_scale`，239.7/60=3.99 → 3，不是 4） |
| MEMORY 竖滑 240 px / 400 ms | 画面从「ストーリー01 / 仕事01…」滚到「仕事14…休息18」，底部 comment 变「仕事13 サラの回収」 | ✅ 按行滚动（7 列 × 3 行，一行 7 格） |
| ALBUM 横甩 | `extra: album flick prev/next page 1→2 / 2→1`（含 wrap `1→10`） | ✅ |
| DIARY 横甩 | `diary flick next → idx=1 frame=t=2` / `prev → idx=0 frame=t=1` | ✅ |
| 快速竖滑 150 ms（≈9 帧） | `extra: swipe ignored (hold=9f <= 10f, 脚本 s_swipe_limit)` | ✅ **符合脚本**（`s_swipe_limit = 10`），不是 bug |

⇒ 之前"只走 1 行"是**测试用的甩动太短**（dy≈60），不是实现问题；**手势这块可以结案**。

#### 7.9 页翻转没有按钮（重要，别再猜矩形）

`pm_extra_album` 的 `motioninfo` 里**只有 9 个格子按钮（`bt_00..08` → `playCg(n)`）和一个 `cancel`**，**没有任何 prev/next 按钮**；
`album/normal` 渲染出的 28 个部件里也没有 L/R 箭头 —— 画面上那个 `L ◀ 01/10 ▶ R` 是**底板图集 `album#001/album_win` 里烘死的装饰/键盘提示**。

⇒ 手机端正确的翻页输入是：**横甩**（ALBUM/DIARY，脚本 `FlickControl(120)`）、**竖滑**（MUSIC/MEMORY，`SwipeControl(60/80)`）；
键盘语义是 key 512/256（左右）与 64/128（上下）。**不要给 pager 造点击矩形**（早期版本那样做，实测 `extra tap 414,45 → miss`）。

#### 7.10 CG 查看器：组内变体（2026-10-21 实测通过）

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
### 七点五、按 PC 录屏（`Android/屏幕录制 2026-10-21 125150.mp4`）修的四处

用户提供了一段**原版 PC 录屏**作为正确行为参考，逐条对照后：

| # | 现象（我们） | PC 录屏里的正确样子 | 处理 |
|---|---|---|---|
| 1 | 切页时面板窗口滑进来、**CG 缩略图留在原地** | 缩略图随窗口一起滑（窗口内容跟着 `list_lay` 走） | ✅ 已修：过渡态取 `list_lay` 的位移（「当前帧 − 末帧」）加到 9 格与页码上 |
| 2 | MUSIC 曲名**居中** | 曲名紧贴播放键**左对齐**（PC 帧：文字起点 ≈297、行左 ≈232） | ✅ 已修：左边缘放到「行左 + 65 px」（65 是从录屏量出来的） |
| 3 | MOVIE 有**第 9 个格子**（占位图） | 只有 **8 格**（3+3+2），第 9 格是空背景 | ✅ 已修：把落在"超出 `moviemode` 条目数"的格子矩形里的面板部件滤掉（矩形来自 `areaBoxes`） |
| 4 | DIARY 格子只有标题，**类型图标与 NEW 角标缺失** | 每格 = 标题（上）+ 类型图标（中，书/咖啡杯）+ **NEW**（下，未读） | ⛔ **未修**：三子状态（`ontype`/`oncomment`/`onunread`）合成时参数与偏移仍不对（实测出现"标题全一样 + 全部 NEW"），已回退 |

### 七点九、按脚本规格重写：四页面板改为"面板自绘"（2026-10-22，EX7）

依据：`docs/spec/EXTRA_ALBUM_MUSIC_规格.md`、`docs/spec/EXTRA_MOVIE_MEMORY_规格.md`（每条结论都带 `override.nut` 行号）。

#### 机制
- 引擎侧只有一种写法：`setVariable("<层名>::<变量>", v)`；`setDisable(name,v)` **就是** `setVariable("name::disable", v)`
  （motionpanel.nut:391-395）。渲染器不再手画格子，只负责把变量喂给数据。
- 变量表：ALBUM `bt_00..08` 的 `disable/no/new` + 翻页预填 `bt_09..17` + 页码 `cur_x0/cur_0x/max_x0/max_0x::count`；
  MUSIC `bt_01..05` 的 `no/playing/select` + 滚动槽 `bt_06`；MOVIE `bt_01..09` 的 `disable/no/new/select`；
  MEMORY `bt_00..20` 的 `disable/type/comment/unread`。

#### 三个必须从数据定出来的实现细节（都踩过）
1. **绑参必须对所有深度生效**：格子是 `list_lay → bt_lay → bt_NN` 的孙子层，走 `sampleLayers()` 递归；
   旧实现只在 `sample()` 里调 `varsFor`，导致 `bt_01::no` 从未进入 `on_parts`（`no` 恒 0 = 空帧）——
   这就是"MUSIC 曲名不出现 / ALBUM 九格同图"的真根因。现在统一走 `emitLayer()`。
2. **递归深度上限 6 → 12**：MEMORY 三元素链最深 9 跳（`off → base(:ontype) → comment_lay → comment → oncomment`），
   旧上限把"小标题 + NEW"整段砍掉。
3. **没传的参数取数据里的 `rangeBegin`**，不能让它跟实例时钟自由播 —— 否则 ALBUM 翻页时
   `bt_09..17` 的 `new` 会从 0 播到 1，凭空多出 9 个 NEW 角标。
4. **type=7 裁剪窗 `zx/zy` 单位 = 32 px**（不是 16）：按 memory/music/album 三个滚动区几何反推，
   21×32=672 正好等于 7 列×96；×16 只有一半宽。

#### 已删除（不是留开关）
`albumSelfDraw`、`cellStagePos`、`drawAlbumDigits/putDigit`、`drawSlotPart/slotPart/slotCount`、
`drawThumbNew`、`drawMusicSlider`、整个 `drawExtraContent`、`MotionDoc.layerOffset/layerClip`。

#### 状态
- 默认（全新存档、无已读数据）：四页都只显示格子底板 —— 与"什么都没解锁"一致；
- `--ei allseen 1`（等价脚本全局 `::allSeen`）下：四页与 PC 录屏一致
  （`work/_shots_extra/diary_allseen.png` 对照 `work/_ux30b/n026.png`）。

#### 七点九·补充（2026-10-22 实机复核）

| 项 | 结果 | 证据 |
|---|---|---|
| ALBUM 翻页（`left`/`right`） | ✅ **两组 9 格同时在场**滑动，页码同步 | `work/_ux/t9/t017.png`（过渡帧：左=旧页 9 格、右=新页 9 格带 NEW，计数已变 03/10） |
| DIARY 正文页 | ✅ 打开正常（需先修工具条，见下） | `work/_shots_extra/diary_page4.png`（记事本底 + `text:tex#002/0003` 预渲染正文 + 页脚 + 翻页键） |
| 新存档四页全空 | ⏳ 待确认是否为原版行为 | 规格 §2 记了 `isCgOpen/isMusicOpen/isMovieOpen` 的判据；`--ei allseen 1` 下与 PC 一致 |

**顺手修掉一个移植缺陷**：顶部工具条（AUTO/跳过/回想/图鉴/存档）只在 ADV 正文显示。
原版标题卡/主菜单/EXTRA 界面上没有这条 bar（EXTRA 是整屏 psb 面板），而我们的工具条会在点格子时弹出并**吃掉点击**
（实测：点 DIARY 第 1 格弹出工具条、正文页打不开）。

### 八、未完成 / 不知道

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
6. ~~**MEMORY 格子的"类型图标 + 未读角标"未接**~~ **（2026-11-13 实机复核：三块都已画，本条作废）**（2026-10-21 曾试过并回退）：数据上它们是 `bt_memory/off` 的三个子状态
   ——`ontype`(param `type` 0..4)、`oncomment`(param `comment` 0..81)、`onunread`(param `unread` 0..1，内部再嵌 `NEW`)；
   而 `off` 自身 `parameter=[]`。**同一帧叠三个子状态会算错位置**：各子状态部件自带 `cx/cy`，本渲染器按"槽心"定位格子
   （`drawSlotPart` 不吃部件自身 cx/cy），实测出现"格子空白 + NEW 跑到面板外"，故回退成只画 `oncomment`（现状正确）。
   要接这两个，得先统一"子状态部件坐标 → 槽心"的换算。

   > **2026-11-13 实机复核**：现在的构建里 MEMORY 页（面板标题 DIARY）**三块都画出来了** ——
   > 每格有类型卡（绿色 ストーリー / 蓝色 SAI / 橙色咖啡）、上方 `oncomment` 小字标题、以及 NEW 角标，
   > 底部说明条也正常。证据：`_shots/ex281/memory_panel.png`。所以上面"只画 oncomment"的现状描述
   > 已经过期，本条不再是待做项。
   **2026-10-21 第二轮诊断（加到 `MotionDoc.sample()` 的临时日志）得到更根本的原因**：
   面板 `memory/normal` 的 `bt_lay` 下**已经嵌了 21 个 `bt_XX` 细胞层**，它们会在面板级
   `parts()` 里被递归求值，而那时传下去的是**面板级 prm**（`select/disable/repeat/param/count/title`），
   不含 `comment`/`type`；日志实测 `prmDbg ontype params={select..title} range={type=4.0}`。
   ⇒ **一个 `params` map 表达不了"每格不同的 `comment`/`type`"**（引擎是按 UI 控件逐格绑参的），
   所以只能像现在这样**逐格单独调 `parts()` 再手工定位**；而 `off` 里三个子状态的嵌套偏移
   ``（`comment` (0,48)、`onunread` (0,400)）与槽心之间的**尺度换算没有数据可依**（细胞层是否带 zx/zy 缩放没查到），
   这就是"类型图标/未读角标"至今没接的真正原因。

   > **2026-11-13 更正（子代理核查，`work/_scale_report.md` §3.2）**：上面那组 "(0,48)/(0,400)" 在
   > `Android/assets` 与 `Android/assets_lite` **两份数据里都不存在**，是笔误。真实嵌套偏移是
   > `base`(0,0) → `ontype`、`comment_lay`(0,−30) + `comment`(0,3) = **(0,−27)**、`onunread` **(0,+25)**；
   > 格子 80×80，三块中心落在 (286,148)/(286,121)/(286,173) **全在格内**。当年回退的真因是
   > **`drawSlotPart` 不吃部件自身 `cx/cy`** + 这组偏移记错，**不是缺"父容器缩放"**（EXTRA 四包命中 0 条）。
7. 滑块中间位置是**推导**（线性插值），非数据。
8. ``**MUSIC 的"正在播放"（`bt_panel/nowplaying`）未接**`` **（2026-11-13 更正：坐标从来不是"面板局部空间"，且开关早已接好）**：
   `4384..6288 / −4480` 是 **coord × 16** 的换算笔误（`4384 = 274×16`、`−4480 = −280×16`）；真实 `coord` 是
   `music_playing_1..11` 的 **274..408**（跨度 134）、`bt_panel` 的 `name` 文本层 **−280**；
   全库 4944 个 content 帧 `max|coord| = 960`，不存在几千像素的局部空间。
   静态复算落点 **x 744..892 / y 103..124**，稳稳在 674×58 的行底板 `[239,87]` 内；
   `bt_panel/playing` 的 `parameter playing` 早已由 `StageRenderer.kt:4844-4845` 喂入（EX44）。
   附注：竖条部件是 22 个（`bt_panel/select` 同时挂 `bt→off→playing` 与 `playing` 两条链，各实例化一次，无害）。

以上每一条都写明了"缺什么"，没有用猜测填补。

## B. 移植完成度清单（逐项对照）

> 源文件原题：移植完成度清单（逐项对照）（EXTRA移植完成度.md）　A/M/V/D/G 共 35 项可判定清单

> 目的：把"EXTRA UI 移植完成"拆成**可判定**的条目，每条都指向脚本依据与可复跑证据。
> 判定口径：**行为/位置/取值必须能回到 `override.nut` 行号或 psb/json 字段**；拿不到就标"不知道"，不算完成。
> 最近更新：2026-10-22（第 5 轮）

### 一、面板：ALBUM（`pm_extra_album` / `album`）

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| A1 | 9 格缩略图由 `bt_00..08` 的 `no`(=CG下标+1) 决定 | L3260-3286 | ✅ | `work/_shots_extra/album.png` |
| A2 | 未读才显示 NEW（`::new`） | L3277-3284 | ✅ | 同上（红 NEW 在格左上） |
| A3 | 页码四位由 `cur_x0/cur_0x/max_x0/max_0x::count` | L3597-3606 | ✅ | 同上（01/10） |
| A4 | 超出条目数的格子隐藏（`setDisable`=1） | L3262/L3268 | ✅ | 89 条 / 10 页，末页余格不显示 |
| A5 | 翻页：另一组 `bt_09..17` 预填 + `left`/`right` | L3295-3362 | ✅ | `work/_ux/t9/t017.png`（两组 9 格同帧） |
| A6 | 左右键 512/256 与横向 flick(120px) | L3375-3404 / L3413-3440 | ✅ | `tools/accept_start.py` 翻页项 |
| A7 | 点格子 → CG 查看器（13 帧防误触） | L3562 / L3545-3570 | ✅ | 验收「ALBUM 格 1 → 打开 CG」 |

### 二、面板：MUSIC（`pm_extra_music` / `music`）

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| M1 | 5 行曲名来自 `bt_01..05::no`（帧号） | L4349-4362 | ✅ | `work/_shots_extra/music.png` |
| M2 | 正在播放行 `::playing`=1（‖ 图标 + `♪NOW PLAYING`，同一个参数连带） | L4638-4672 | ✅ | `work/_archive/shots/_ex8_shots/music1/m2_row3.png` |
| M3 | 选中行 = **格内焦点** `select`（≠在播行）；打开面板即焦点在第 1 行 | motionpanel L849-910 / L4365 | ✅ | `work/_archive/shots/_ex8_shots/music2/m0_before.png`、`music1/m2_row3.png` |
| M4 | `♪NOW PLAYING`（`bt_panel/nowplaying`，**`lastTime=81`**，121 是 MEMORY 的 NEW） | 数据 | ✅ | 同 M2 截图 |
| M5 | 拖动只走 `*_scroll`、键盘只走 `up/down`；`dy=-240 → rows=4` | L4370-4421 | ✅ | `work/_archive/shots/_ex8_shots/music3/m3_swiped.png` |
| M6 | 滑块位置由连续参数 `slider`(=pos/max) | L4366-4367 | ✅ | 截图中滑块随滚动移动 |
| M7 | 点行 → 播 BGM | L4602 / L4638 | ✅ | **全量包验收 21/21**：`bgm start pcm=15708160 sr=48000 ch=2` |
| M8 | 4 态循环：off/all/single/random；PC Y(2048) 循环，手机三图标直选 + 点当前图标回 0 | L4424-4474 / L4678-4725 | ⚠️ EX60 构建通过，未实机 | `docs/EXTRA音乐播放模式.md` |
| M9 | 播完切曲用 `musicdata` 的 52 个帧数（不是 AudioTrack 回调）；模式 2 同曲、1 下一首、3 随机、0 停 | L4531-4550 / L4727-4762 | ⚠️ EX60 构建通过，未实机 | 同上；`assets/config/musicdata.json` |

### 三、面板：MOVIE（`pm_extra_movie` / `movie`）

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| V1 | 8 格缩略图（`no`=下标+1） | L5160-5187 | ✅ | `work/_shots_extra/movie.png` |
| V2 | 第 9 格整格不可见（`disable`=1 ⇒ 数据里 opa=0） | L5166/L5172 | ✅ | 同上（右下为空） |
| V3 | 未读 NEW | L5178-5185 | ✅ | 同上 |
| V4 | 聚焦框 `waku_b`（`select`=2 ⇒ `thumbnail/over`） | 数据 + motionpanel | ✅ | 同上（第 1 格蓝框） |
| V5 | 点格 → 播影片（13 帧防误触 + 等 `hide2` 播完） | L5219-5222 / L5061-5067 | ✅ | 全量包实测：`extra cell tab=2 i=0 idx=0 name=op` → `boot movie: op` |
| V6 | cancel 收起（播片中不可用） | L5242-5251 | ✅ | 验收返回栈项 |

### 四、面板：MEMORY / DIARY（`pm_extra_memory` / `memory`、`pm_extra_diary` / `diary`）

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| D1 | 21 格（7×3，`bt_00..20` 0 基） | L5391-5396 | ✅ | `work/_shots_extra/diary_allseen.png` |
| D2 | 类型图标 `type`（`ontype` 帧 0..4） | L5510-5515 | ✅ | 同上（书/咖啡杯） |
| D3 | 小标题 `comment`（`oncomment` 帧 1..81） | L5517-5522 | ✅ | 同上 |
| D4 | 未读 NEW（`unread` ⇒ `onunread`） | L5410 | ✅ | 同上 |
| D5 | 三元素相对偏移来自嵌套 coord（-27 / +25），未归一化 | 数据 `bt_memory/off` | ✅ | 同上 |
| D6 | 滚动：键 64/128 顶/底行门槛、`Δy/80` 向零取整 + `m_scale/4` 补 ±1、夹 `[0,9]`、`*_scroll` 仅拖动 | L5533-5565 / L6207-6230 | ✅ | `work/_ex8_notes.md` §2 + 日志 |
| D7 | 点格 → 正文页（13 帧防误触） | L5619-5622 | ✅ | `work/_shots_extra/diary_page4.png` |
| D8 | 正文 = 81 张预渲染图，按 `page/text_base` 选帧 | L5775 | ✅ | 同上（`text:tex#002/0003`） |
| D9 | 正文翻页 512/256 + flick，`prev`/`next` 16 帧 | L5750-5816 | ✅ | 页脚 L/R 键 + 日志 |
| D10 | 返回 → 回 MEMORY（不回 EXTRA 菜单） | L6767-6771 | ✅ | 验收返回栈项 |

### 五、EXTRA 菜单与全局

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| G1 | 进 EXTRA 不选中任何一行 | L6645-6646 | ✅ | `work/_ux/hub2.png` |
| G2 | 点一行即选中并展开该页 | L6645 起 | ✅ | 验收标签项 |
| G3 | 收起后选中保持（由 `m_extra_status.mode` 决定） | L3058 / L6645 | ⚠️ | 与规格 §6 记录有出入，见 §七 |
| G4 | 面板 `show`/`hide` 过渡（31 帧，无跳帧） | motionpanel L4991 | ✅ | 逐帧录屏 `work/_ux/ent6` |
| G5 | 顶部工具条只属于 ADV，不在 EXTRA/标题出现 | 原版无此 UI | ✅ | `work/_shots_extra/diary_page4.png`（无 bar） |
| G6 | 新存档四页全空 = 原版行为（初值出自 `config/backup.psb` 的 `titledata0`，全零） | system.nut L217/224、1055-1066 | ✅ | `work/_archive/shots/_ex8_shots/fresh5/sheet.png` |

| G7 | 标题界面"白送"两条已读：`playTitleBgm()`→`setFileReaded(pm_bgm048)`、`titleMovie()`→`pm_bgm046` | application.nut:592-599、override.nut:7285-7292 | ✅ | 代码两处补 `Flow.readed.add` |
| G8 | 拖动滚动节流：`m_swipe_val += 1/14` 每帧 ⇒ 一行 ≈14 帧 ≈233 ms | L6190-6206 | ✅ | `lastDragScrollMs` 门槛 + 日志 `拖动节流 Nms < 233ms` |
| G9 | 按下闪烁：格子/行的 `press` 保持数据里的 **13 帧**，其中「白色副本」（`{color:-1, mask:512}`、不写 `bm`）按**加法**画 | motionpanel L1206-1217 + 数据 `thumbnail/press`·`bt_panel/press`·`bt_memory/press` | ✅ | 四类逐帧均值 4亮/4暗/4亮/1暗、相位串 `1111000011110`、加法相位 +3.0~+8.0（`work/_r26_press_bgm.md`） |
| G10 | 退出 CG = 进入的反向**两拍**：贴图 `fade_out` 32 帧到全黑（黑 = `cgview/show` 终态 255）→ `cgview/hide` 31 帧把黑撤掉露出面板；面板不重播 show、页码/焦点/选中不变 | override.nut:3888-3897 / 3854-3871 + `pm_extra_cgview` 的 `show`·`hide` | ✅ | 录屏：132.2 → 单调降 32 帧 → 全黑（0.013/255）→ 单调升 31 帧 → 186.5；63 帧/1124 ms（`work/_r26_cgclose.md`） |
| G11 | 看过之后 **NEW 角标消失**：`setArraySystemFlag(name, index, 1, 1)`（32 条压一个 int，位序从低到高） | override.nut:7255-7263 + 三处调用 `:3576`(ALBUM 开 CG) `:5263`(MOVIE 起播) `:5950`(DIARY 开正文) | ✅ | 点第 1 格看 CG → 该格 NEW 红像素 91→0，其余格 91/91 不变（`work/_r27_new_badge.md`、`_r26ev/_r27/`） |

### 六、可复跑命令

```powershell
python tools/accept_start.py     # 21 项行为（瘦包固定 1 项 FAIL: BGM 无音频）
python tools/verify_start.py     # 1:1 逐像素（标题卡/菜单）
python tools/shot_extra.py       # 四页截图 + 2x2 对照图
```

### 七、已知差异 / 不知道（不算完成，但不阻塞）

1. **收起后"红色选中是否保持"**：规格 §6 说脚本把 `page=-1`、每次进菜单 `focus` 清零；但用户实机观察"取消后红色选中不变"。
   两者可以同时成立（**菜单行高亮**由 `m_extra_status.mode` 保持，**面板内焦点/页码**被清零）。我们按用户观察实现菜单行保持，面板状态重置 —— 与脚本不冲突，待逐帧再核。
2. **MEMORY 逐行限速**（`m_swipe_val += 1/14`，≈14 帧/行，L6190-6206）未做：终态一致、过程瞬时。
3. **标题界面"白送"的两条已读**：`playTitleBgm()` 标 `pm_bgm048`（musicmode 第 44）、`titleMovie()` 标 `pm_bgm046`（第 48，
   application.nut:592-599 / override.nut:7285-7292）。我们**没写**这两句 ⇒ 全新存档比原版少这两条。
4. **BGM 循环长度**：`config/musicdata.psb` 不在提取目录。
5. **键位数值 ↔ 物理键**：脚本只有位值，无名字（`cancel` 例外：`bind:"B"`）。
6. **反编译坑（MEMORY 拖动）**：`L6112 _pos_adjust = _pos;` 把 L6116-6123 变成死代码；
   现按 `m_scale/4` 因子的结构用原始位移判 —— 本轮唯一"按意图而非字面"的地方，已在 `work/_ex8_notes.md` §2.1 单列。

## C. 未完成任务与进度

> 源文件原题：未完成任务与进度（EXTRA_未完成任务与进度.md）　收尾清单、边界、改代码前必读约定

> 最后更新：**2026-10-27（HEAD `8466080` / EX52）** —— 原稿写于 2026-10-23 晚（EX26–EX27）。
> 本轮只做两件事：① 给 §一 的"没有已知的未完成项"补上 EX28–EX52 的边界（左列/UI 音效/容差/存档）；② 修 §三 那行自相矛盾的"CG 关闭缺反向逐帧"。
> 这份文档只记「还没做 / 做到哪」，历史实现细节见 `docs/EXTRA面板移植.md`、`docs/EXTRA移植完成度.md`、
> `docs/spec/EXTRA_ALBUM_MUSIC_规格.md`、`docs/spec/EXTRA_MOVIE_MEMORY_规格.md`、`docs/spec/CONFIG_HELP_规格.md`
> （若文件名不同，以 `docs/spec/` 目录实际文件为准），以及各轮工作笔记 `work/_ex*_notes.md`。

---

### 一、当前一句话状态

**EXTRA 六个面板、CONFIG、HELP 的界面本体与主要交互已完成并通过验收（21 项里仅「瘦包无音频的 BGM 出声」失败）。
最后那 4 项过渡/生命周期细节也已在 EX26 全部做完**（press 闪烁、蓝框先移、MUSIC 关容器停播、退 CG 反向两拍），
逐项证据写在第二节每条的「结果」里。**EXTRA 面板本身没有已知的未完成项**；剩下的是「不知道」级别的机制
（胶囊闪光"每秒重复"的来源、粒子回收、`zcc` 未接、父容器缩放未建模），记在 `docs/开始流程现状.md` §六、[`源码结论.md`](源码结论.md) §六 与 `工作记录.md`。

> **2026-10-27 补充（EX28–EX52，HEAD `8466080`）** —— 本节原写"没有已知的未完成项"，范围只到 **EXTRA 面板本体（EX27）**。
> 之后 25 个提交又修了三类，并暴露了新的边界，**都不属于面板本体**：
> ① **左列交互**：EX46–EX48 曾改成"点另一行直接换页"，EX50 `953235b` 按用户要求**回退**成"先收起容器（`hide` 31 帧）再 open"；
>    EX52 `8466080` 给左列加 **12 舞台 px 滑动容差**（引擎 `dragdiff=5` 是 PC 鼠标判据，真机抖动 6.8 px 就会把点击吞掉）。
> ② **UI 音效**：EX50 接入 cursor/ok/cancel，EX51 `deab4b8` 换成 **PSV 原始 HE-VAG** 解出的 WAV（不是 ATRAC9）。
> ③ **BGM 状态机**：EX43 → EX47 → EX48 收敛成"按目标页判"，并修掉 MUSIC 停止的 `ConcurrentModificationException`。
> ④ **不属于 EXTRA 的线**：存档（EX49 PC 格式落地）与它未接的 `history`/`medal`/`quickdata`/原版存档 UI —— 见
>    [`存档PC格式与Android落地.md`](存档PC格式与Android落地.md) 与 [`进度总览.md`](进度总览.md) §二。

---

> **2026-10-29 决定**：EXTRA 的**右侧滚动条（DIARY/MEMORY 滑块拖动）不做** —— 列表本身已可纵向拖动/甩动（EX24 `2042a66`、EX33 `032183d`、EX34 `12b8bc3`），滑块只剩视觉冗余，不记为缺项。
> 出处记在 [`进度总览.md`](进度总览.md) §二 第 14 行与 `工作记录` 252。**除这一条外，本文的未做项没有变化**（同一天的另一定案是主线转到 E-mote 运行时，见 [`E-mote路线定案与E0.md`](E-mote路线定案与E0.md) §七）。

---

### 二、本轮收尾清单（4 项，**已全部完成**）

#### ① 点 CG 时先把蓝色焦点框移到该格，再打开 【✅ 已解决（EX26，随 ② 一起）】

> **结果**：press 一旦能看见，蓝框天然先在该格出现 13 帧。实测（ALBUM 60 fps 录屏）：press 窗口 = 第 114..126 帧，
> 整屏均值 153.9~154.4 **全程不降**，变黑从第 143 帧才开始 ⇒ 蓝框可见 13 帧、**比变黑早 17 帧**。没有加任何延迟代码。
- **期望**：点 ALBUM 的某个格子 → **蓝框先落到该格**（可见一帧以上）→ 再开始淡出到黑、显示 CG。
- **现状**：`MainActivity.dispatchExtra` 里已经调了 `renderer.extraSetPageFocus(i)`，但**同一帧**就启动转场，
  蓝框来不及被看见（视觉上等于"没移动"）。
- **落点**：`Android/.../MainActivity.kt` 的 `dispatchExtra`（`when (tab)` 的 `0 ->` 分支）；`StageRenderer.extraSetPageFocus`。
- **做法建议**：`extraSetPageFocus(i)` 之后延迟 N 帧（用 GL 帧计数，`frameCount` 差，**不要用毫秒**）再 `startFade { … }`；
  N 的取值从数据里 `cursor_*`/`over` 的关键帧推（不要拍脑袋），推不出就先用 1 帧并注明"暂定"。
- **验收**：逐帧像素证明"蓝框在该格出现 ≥1 帧 → 才变黑"。

#### ② 四个面板格子的「按下闪一下」（press）不可见 【✅ 已修（EX26）】

> **结果**：四类 press 的 13 帧逐帧均值全部是 **4 亮 / 4 暗 / 4 亮 / 1 暗**，加法相位比中间亮 **+3.0~+8.0**，
> 日志相位串四类都是 `1111000011110`：ALBUM 165.90/157.93/164.66/159.04（+7.96/+6.72）、
> MUSIC 245.01/237.39/245.02/237.38（+7.62/+7.63）、MOVIE 210.74/205.06/210.72/205.66（+5.68/+5.66）、
> DIARY 231.98/228.35/231.31/228.62（+3.63/+2.97，+2.97 与 EX25 参考值同）。笔记 `work/_r26_press_bgm.md`。
- **期望**：点格子/行时，该格先闪一下（原版 `MotionButton.onPress`，`motionpanel.nut:1206-1217`：`setSelect(4)`）。
- **现状**：`StageRenderer.extraPressCell()` / `tickPress()` / `extraPanelVars` 里 `"bt_NN::select" = 4f` 都已实现，
  三个根因（`work/_ex25_notes.md` §1.3–1.5 已逐条实测）：
  ① **`color` 位从来没实现**（决定性）：press 的 13 帧里唯一在变的是"白色副本"层的 `color` 位
     （`{"color":-1,"mask":512}`，`0x200` = color 位），渲染器只解析出 `hasColor/bmExplicit` 却**不拿它算混合**
     ⇒ 13 帧逐帧像素完全一样（实测整行均值 225.73 恒定，`work/_archive/shots/_ex25_shots/bug_before_row1_seq.png`）。
  ② **"13 帧"数的是墙钟**：`framesSince()`（`StageRenderer.kt:1342`）= `ms/16.7`，60 fps 下 13 帧 = **217 ms**
     （**不是 13 ms** —— 旧文档「≈13 毫秒」是误判）；掉到 45 fps 时这 217 ms 只画得出约 9 帧，
     数据里第 3 段（t=8..11 的第二次闪）被截掉（实测相位串 `1111 0000 1`）。
  ③ **首帧差一帧**：`extraPressCell` 在 UI 线程写值，可能落在 GL「算完 vars、还没采样」之间 ⇒ 多一帧 `press=1 add=0`。
- **修法**（`9b651d8` 里已做过、随后被 revert，可用 `git show 9b651d8` 整段搬回；细节 `work/_ex25_notes.md` §1.4–1.5）：
  - `MotionDoc.Content`/`Part` 补 `color: Int`（只在 `mask` 的 0x200 位存在时读；**不插值**，整段沿用段首帧判定，
    这正是"4 帧亮 / 4 帧灭"的节拍）；
  - `StageRenderer.blendFor()`：`!bmExplicit && hasColor && color == -1` → **17（加法）**；
    22 个灰色 tint 帧（`0x666666FF`/`0x999999FF`）**不在此列**，保持原样；
  - press 的 13 帧改成**数渲染帧**（`pressFrame0 = frameCount` 在 GL 线程锁存，`tickPress` 比 `frameCount`）；
    锁存只发生在 `extraPanelVars` 调用的那个函数里，探针只读不锁（根因 ③）；
  - 新增 `--ei celldbg 1` 按格取证探针（打印该格真进部件表的部件 + `blendFor()` 后的实际混合）。
- **数据依据**：album/movie 的 `thumbnail/press`、music 的 `bt_panel/press`、memory 的 `bt_memory/press`；
  闪层只在前 **13 帧**（`t=0..12`）；**不能用 `lastTime`**（album/movie 是 74，t=13 之后是 over 收尾）。
- **与 ① 的关系**：press 里的 `waku_b` 层就是蓝框本身（`album#000/album_movie_active`、`opa:200`、`t=0..12`），
  所以 press 一旦能看见，蓝框天然在该格出现 13 帧、之后才开始转场 ⇒ **① 与 ② 同源**，② 修好后只需确认
  `extraSetPageFocus(i)` 在 press 之前调用（顺序已在 `dispatchExtra` 里）。
- **验收**：四类格子各一次逐帧像素（ALBUM 格 / MOVIE 格 / DIARY 格 / MUSIC 行），
  判据是 13 帧分成 **4 亮 / 4 暗 / 4 亮 / 1 暗**、加法相位比中间亮 **+3.0 ~ +8.0**、日志相位串 `1111000011110`
  （EX25 已跑出这组数：ALBUM +7.97/+6.76、MUSIC +7.61/+7.62、MOVIE +4.99/+5.68、DIARY +3.63/+2.96）。

#### ③ MUSIC：关闭右侧容器后应暂停播放 【✅ 已做（EX26）】

> **结果**：`hide done page=pm_extra_music → musicSel=-1` + `music: 容器关闭完成 → 暂停 BGM（…stop(500)）`；
> 重开该页 5 行 `playing` 全 0、无 `‖`/`♪NOW PLAYING`。**只对 MUSIC 页生效**：脚本里 ALBUM(`:3092`)/MOVIE(`:5242`)/DIARY(`:5937`)
> 的 `shutDown()` 都不碰音乐，无条件停会把标题/EXTRA 自己的 BGM 一起掐掉（已实测：关那三页没有“暂停 BGM”日志）。
- **期望**：关闭容器**动画播完之后**暂停 BGM；**重新打开时该行显示"未播放"**。
- **现状（修复前，2026-10-23 记录）**：点 BGM 会播放，但收起容器后**继续放**。—— 已在 EX26 修掉，见上方「结果」。
- **已被回滚的实现**（在 `9b651d8` 里，可直接照搬）：
  - `StageRenderer` 的 `hideDone` 分支里（约 L2334-2346）设 `musicSel = -1`，并通过 `onExtraPageClosed` 回调宿主；
  - `MainActivity` 顶部接 `renderer.onExtraPageClosed = { pkg -> … }` → `AudioPlayer.stopBgm(500)`（500 ms 淡出）；
  - 出处：`override.nut:4867`（`stopMusic()` 在 `setMotion("hide")` 之前）+ `system.nut:1620-1625`（`musicObj.stop(500)`）。
- **我们与脚本的差异**：脚本是"淡出与 hide 同时开始"，用户要求"动画结束后才停"⇒ 挂在收尾那一拍，笔记需注明此差异。
- **验收**：日志 `music: 容器关闭完成 → 暂停 BGM`；重开截图该行不再显示播放态。

#### ④ 退出 CG 应为「进入 CG 的反向逐帧」 【✅ 已做（EX26，两拍）】

> **结果**（60 fps 录屏，338 帧）：打开稳态 132.2 → **严格单调下降 32 帧** → **全黑帧（0.013/255）** →
> **严格单调上升 31 帧** → 面板稳态 186.5；63 帧 / 1124 ms，与脚本 32+31 一致。连点三次只有第一下生效（幂等，仍 63 帧收尾）、
> 连按两次返回当场强制收尾、关闭中按 HOME 停摆后回前台 3518 ms 触发墙钟兜底强制收尾（不留在黑屏）。
> 面板页码/焦点/选中**不变**（页码区 diff = 0），没重播 show。笔记 `work/_r26_cgclose.md`。
- **期望**：关 CG 时 **CG 逐渐变黑（≈32 帧）→ 然后 EXTRA 面板逐渐出现**，与进入时镜像。
- **现状**：关闭只做贴图淡出（31 帧，`done()` override.nut:3888-3897），没有"黑 → 面板出现"这一段。
- **规格已查清（2026-10-23 只读取证，`work/_r26_spec_cgclose.md` §2–§4）**：
  - **黑不是新来的，它一直在**：`cgview/show` 把 `base`（32×32 全黑 icon × 30×17 × 32 px = **960×544 纯黑**）
    从 `opa:0` 拉到 **255 并保持**；关闭时是 `cgview/hide`（`lastTime=31`）把它 255→0，**面板就是这一段露出来的**。
  - **必须两拍顺序执行**（共 63 帧 ≈1.05 s @60fps）：
    A) 贴图 `fade_out` **32 帧**（每帧 −8，`override.nut:3854-3871`，`done()` :3888-3897），此时黑满；
    B) 再播 `cgview/hide` **31 帧**（t=0 黑 255 → t=30 黑 0）。
    **绝不能并行**——现在实现就是并行（`drawExtraCg` 里 `cgview/hide` 与贴图淡出同帧起播），所以面板提前透出。
  - **面板不重播 `show`**：`execCgView`（`override.nut:6692-6710`）只是 new 一个面板叠上去，
    ALBUM 被嵌套 `open()` 冻结在"点格子那一帧" ⇒ 关闭后**页码/焦点/选中都不变**，只有 `setupPanel()`
    刷掉 NEW 角标（`:3581-3594`）。重播 show 或重置状态都是错的。
- **⚠️ 已知坑（务必避免重犯）**：
  - 被回滚的 `9b651d8` 版本用"**黑保持到面板可画（判据）**"实现，结果**关闭 CG 直接卡死**：
    脚本里的等待**只有帧数驱动**（`fade_out` 的 `::sync()` 一帧一次；`open()` 的 `do{work()}while(_motionWork||getMotionPlaying)`
    等 hide 播完），**没有任何就绪回调**；而关闭时 ALBUM 的 `work()` 已被冻结 ⇒ 判据永不成立，
    安全超时又是帧计数、渲染停下来就永远等不到。重做时：**判据只用帧数**，超时用墙钟并带兜底放行。
  - **数据坑**：真正的 motion 数据在 `Android/assets/motion/pm_extra_cgview/pm_extra_cgview.json`；
    根目录同名 `assets/pm_extra_cgview.json` 是 `{w,h,states,textBoxes}` 另一套格式（只有 1 帧），别拿错。
- **验收**：进入/退出两条亮度曲线**对称**（同帧数、同方向）；关闭**两拍顺序**（先 32 帧图→黑、后 31 帧黑→面板）；
  关闭后**不得卡死**（连点两次返回也要当场收尾）；关闭后**页码/焦点/选中不变**（只有 NEW 角标被刷新）。

---

### 三、已确认完成（不需要再动）

| 模块 | 状态 | 备注 |
|---|---|---|
| EXTRA 菜单（左侧标签板 + 进出场 `BG/show`24 / `hide`31） | ✅ | 淡出到黑 → 菜单渐显 |
| ALBUM / MUSIC / MOVIE / DIARY 四个页面板 | ✅ | 含滚动、选中态、NEW 角标、翻页、未解锁门 |
| CG 查看器（打开 / 横甩换变体 / 关闭 / 进转场） | ✅ | 关闭 = 进入的反向两拍（32 帧到黑 + 31 帧撤黑），已做，见 ④ 与 `docs/EXTRA移植完成度.md` G10（**2026-10-27 更正**：原文此处还写"缺的是反向逐帧"，与 ④ 自相矛盾） |
| MOVIE 播放（点格子开播 / 单击停播） | ✅ | 淡出到黑 → 直接播放（不淡入） |
| CONFIG（四页签、四页条目、改值写回、YESNO_INIT 确认框、点按页签/行/滑条） | ✅ | 见 `docs/spec` 与 `work/_ex1*_notes.md` |
| HELP（`help_title` 单张预渲染图） | ✅ | 脚本里无分页、唯一按钮是 `bind:"B"` |
| 转场骨架（四阶段黑罩 32 帧 = 8/255 每帧，出处 override.nut:3835-3871） | ✅ | `startFade/hold/releaseFade`；CONFIG 停黑 48 帧实测 |
| 验收 `tools/accept_start.py` | ✅ 20/21 | 唯一失败：瘦包不含音频资源 ⇒ 「MUSIC 点第 1 行 → BGM 出声」 |

---

### 四、约定（改这块代码前必读）

1. **一切从脚本/数据来**：每条实现都要能指出行号或 JSON 字段；查不到就写"不知道"，不许编。
2. **帧数一律用 GL 帧计数**（`frameCount` 差），**不要**用 `uptimeMillis` 折算 —— ②就是因此失效的。
3. **转场超时必须用墙钟**，且必须有兜底放行，绝不能出现"永久黑屏/卡死"（④踩过）。
4. **素材改动由主代理统一做并入库**，子代理不许动 `Android/assets*`；`tools/`、`docs/` 也不许改。
5. 瘦包（`-Plite=1`）不含 `assets/movie/` 与音频 ⇒ BGM/MOVIE 只能验时序，画面要用全量包。
6. `assets_lite/` 与 `assets/` 是两份，素材改动要**同时**同步（否则瘦包看不到效果）。
