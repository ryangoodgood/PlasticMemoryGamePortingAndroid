# MOVIE / MEMORY / DIARY 三个 EXTRA 面板 — 原版实现规格（只读取证）

> 取证范围：`work/script_src/*.nut`（反编译脚本）+ `Android/assets/config/{moviemode,replaymode}.json` + `Android/assets/motion/pm_extra_{movie,memory,diary}/*.json`（psb 转出的 json）。
> 引用格式 `依据：override.nut:L1234` / `依据：pm_extra_memory.json › bt_memory/ontype.parameter`。
> 脚本里查不到的，一律写「不知道（脚本里没有）」，不做推测。
> 本文档只读产出，未修改任何源码/数据。

---

## 0. 一次结论表

| 项目 | MOVIE | MEMORY | DIARY（正文页） |
|---|---|---|---|
| 包 | `motion/pm_extra_movie.psb` | `motion/pm_extra_memory.psb` | `motion/pm_extra_diary.psb` |
| chara / motion | `movie` / `show` | `memory` / `show` | `diary` / `show` |
| 脚本类 | `MyMovieModeFunction` | `MyMemoryModeFunction` | `MyDiaryModeFunction` |
| 网格 | 3×3=9 格（8 部片） | 7×3=21 格（81 条） | 单页 |
| 每格变量 | `no` / `new` / `disable` | `type` / `comment` / `unread` / `disable` | `text_base`（页码） |
| 隐藏多余格 | `setDisable(bt_09,1)` → 完全透明 | 只有不足 21 条时才 disable → 占位图 0000 | — |
| 滚动 | 无 | 有（键 64/128 + 拖动） | 翻页（键 512/256 + flick） |

---

## 1. 打开流程

### 1.1 入口链路
1. EXTRA 顶层菜单：`ExtraMenuUI` 打开 `motion/pm_extra_panel.psb`（chara `PANEL`, motion `normal`），焦点=`m_extra_status.mode`。依据：override.nut:L6656-L6661
2. 点 item 后 `ExtraMenuFunction.goExtra(_to)` 只做三件事：写 `m_extra_status.mode`、写 `page=-1`（仅 album/memory）、`_panel.onProcess(_to)` 把结果字符串交给上层状态机。依据：override.nut:L3048-L3090（mode：album=0 / music=1 / movie=2 / memory=3，L3055-L3081；memory 额外 `page=-1`，L3074）
3. 面板关闭后，`openMenuPanel` 返回该字符串，`MyApplication.title_extra()` 把它当作下一个场景名返回。依据：override.nut:L6641-L6677（`ret == "cancel"` 时回 `main_menu` 并 `mode=-1`，L6663-L6674）
4. 三个面板的创建点（本次取证核心）：
   - `title_extra_movie`：`::MyMovieModeFunction(::loadData("config/moviemode.psb").root, this)` → `openMenuPanel("motion/pm_extra_movie.psb", {chara="movie", motion="show", forcus=0}, _func)`，返回 `"extra"`。依据：override.nut:L6725-L6736
   - `title_extra_memory`：`::MyMemoryModeFunction(::loadData("config/replaymode.psb").root, this)` → `openMenuPanel("motion/pm_extra_memory.psb", {chara="memory", motion="show", forcus=0}, _func)`；返回值是整数则把该整数写进 `m_extra_status.page` 并返回 `"extra_diary"`。依据：override.nut:L6738-L6755
   - `title_extra_diary`：`::MyDiaryModeFunction(::loadData("config/replaymode.psb").root, this)` → `openMenuPanel("motion/pm_extra_diary.psb", {chara="diary", motion="show", forcus=0}, _func)`；返回整数则写 `page` 并返回 `"extra_memory"`。依据：override.nut:L6757-L6774
   - 注意：键名 `forcus` 是原文拼写错误，引擎只读 `focus`，所以「打开时的初始焦点」实际没生效；焦点由各函数 `Init()` 里的 `setMotionFocus()` 自己设。依据：override.nut:L6733 / L6745 / L6764 + motionpanel.nut:L5022-L5026 + override.nut:L5193 / L5423
   - MOVIE 打开前 `stopBGM()`，MEMORY/DIARY 不关 BGM。依据：override.nut:L6728（movie 有，L6741、L6760 无）

### 1.2 面板生命周期（脚本层可见的全部顺序）
1. `openMenuPanel(storage, chara, context, checkConfig)` → `menupanel.open(e, storage, context)`。依据：application.nut:L340-L396
2. `MotionPanelLayer.open` → `MotionPanel.open`，内部是**阻塞循环**：`_show()` → `startMotionWork()` → `do { work() } while (_motionWork || getMotionPlaying())` → `closeMotion()` → `doneMotion()`，最后 `return this.result`。依据：motionpanel.nut:L5983-L6009、L5615-L5645
3. `_show()`：`openMotion(psb)` 载入 → `setMotion(elm, true)`（强制播 elm.motion，默认 `show`）→ `checkInit()`。依据：motionpanel.nut:L5566-L5613、L4898-L4998
4. `checkInit()` → `execMotionFunc("onInit")` → 调用面板 motioninfo 里的 `Init()`。依据：motionpanel.nut:L3561-L3641（L3629）
5. 面板 motion 播完 → `checkStopMotion()` → `execMotionFunc("onStop")` → `Init2()`。依据：motionpanel.nut:L3643-L3670
6. 每帧 `work()` = `sync()` + `_work()`，`_work()` 里 `_execFunc(this.mmain)` 调 `onMain` → `MainLoop()`；`onFocusChange` → `FocusChange(old,focus)`。依据：motionpanel.nut:L5472-L5476、L5412-L5419、L4976、L3489-L3508
7. 这三个面板的 motioninfo 绑定（数据侧，逐字）：
   - movie：`onInit→Init()`、`onStop→Init2()`、`onMain→MainLoop()`、`onFocusChange→FocusChange(old,focus)`、`columns=3`、`rows=3`、`noLoop=false`、9 个按钮 `bt_01..bt_09`（`exp:"startMovie(0..8)"`，row/col 0-based，`seid:"ok"`，`drag:1`）、`cancel`（`bind:"B"`，`exp:"shutDown()"`）。依据：pm_extra_movie.json › motioninfo
   - memory：同上但 `columns=7`、`rows=3`、21 个按钮 `bt_00..bt_20`（`exp:"showDiary(0..20)"`）、`cancel`（`bind:"B"`、`motion:"hide"`、`result:"cancel"`、`seid:"cancel"`，无 exp）。依据：pm_extra_memory.json › motioninfo
   - diary：只有 `onInit/onStop/onMain` + `cancel`（`bind:"B"`，`exp:"shutDown()"`）。依据：pm_extra_diary.json › motioninfo

### 1.3 有无延时/等待（这是移植最容易漏的地方）
- **无 loading 动画**：`elm` 里没有 `loading` 键，`_show` 不会创建 nowloading。依据：motionpanel.nut:L5570-L5579 + override.nut:L6730-L6734
- **点格子到真正切画面之前，脚本强制跑 13 帧**：
  - MOVIE：`for (i=0;i<13;i++) ::sync();` → `m_thread_prepare=false` → `setMotion("hide2")` → `setBtnDisable(true)` → 起播线程。依据：override.nut:L5219-L5230
  - DIARY：同样 13×`::sync()` 后才 `_panel.onProcess(n)` + `setMotion("hide")`。依据：override.nut:L5619-L5622、L5648-L5650
  - 为什么正好 13：**不知道（脚本里没有）**
- **影片真正开播被 `m_thread_prepare` 门闩挡住**：线程里 `while(!m_thread_prepare) wait(0);` 然后才 `playMovie()`。依据：override.nut:L5061-L5067、L4886（初值 true）、L5224（置 false）、L5140-L5147（`Init2()` 里置 true）。即：**"hide2" 面板滑出动画播完 → onStop → Init2 → 门闩打开 → 视频才开播**。依据：motionpanel.nut:L3643-L3670 + override.nut:L5140-L5147
- 影片时长/是否可跳过：`MOVIECANCELKEY = 2|8` 定义了但**全脚本没有任何引用**（死常量）。依据：override.nut:L6506 + 全文 grep 无引用
- 播放中屏蔽输入：`Init()`、`startMovie()` 里都有 `if (this.isMoviePlaying()) return;`。依据：override.nut:L5125-L5128、L5209-L5212

---

## 2. 格子数量与隐藏

### 2.1 MOVIE：面板 9 格，数据 8 条
- 网格常量写死：`m_colmuns = 3; m_rows = 3;`（注意 `m_colmuns` 原文拼写错误）。依据：override.nut:L5080-L5081
- 数据只有 8 条：`["op","PM_MV001","PM_MV002","PM_MV003","PM_MV004","PM_MV012","PM_MV010","PM_MV011"]`。依据：Android/assets/config/moviemode.json（数组本身即 `movielist`，见 override.nut:L4889-L4893 的构造）
- 处理多出来的第 9 格（**双重保险**）：
  1. 循环开始先把 9 格全部禁用：`this.setDisable(_name, 1)`，`_name = format("bt_%02d", _col + _row*3 + 1)` → `bt_01..bt_09`。依据：override.nut:L5160-L5166
  2. 只有 `_val < this.getMovieCount()` 才 `setDisable(_name, 0)` 重新启用。依据：override.nut:L5168-L5172
  3. 因为 8 条数据，`_val=8` 的第 9 格永远进不了 if ⇒ `bt_09` 的 `disable` 保持 1。依据：override.nut:L5164-L5187 + moviemode.json
- `setDisable` 落到引擎的路径：`MotionPanelLayer.setDisable(name,v)` → `MotionPanel.setDisable` → `MotionButton.setDisable` → `MotionBase.setDisable` → `setVariable("disable", v?1:0)`。依据：motionpanel.nut:L5963-L5966、L4051-L4060、L391-L395
- **隐藏后那一格显示什么（精确到 motion/状态）**：
  - `bt_XX` 的默认部件就是 `thumbnail/disable`（`icon:"disable", src:"thumbnail"`）。依据：pm_extra_movie.json › movie/show › bt_lay › bt_01..bt_09
  - `thumbnail/disable` 自己带参数 `disable`（`rangeBegin 0, rangeEnd 1, division 1`，共 2 帧）。依据：pm_extra_movie.json › thumbnail/disable.parameter
    - 帧 0（disable=0）：子部件 `bt`（→ `thumbnail/bt` → 正常格子）
    - 帧 1（disable=1）：子部件 `bt` 但 **`opa=0`**（`motion.timeOffset=1`）⇒ 按数据就是**整格全透明，什么都不显示**（没有缩略图、没有 NEW、也没有问号占位图）。依据：pm_extra_movie.json › thumbnail/disable.frameList（未跑模拟器，此为数据直读）
  - 另外不可点：`getPressEnable()` = `!this.getDisable()`。依据：motionpanel.nut:L824-L827
  - 该格在布局上仍占位（bt_09 坐标 `[350,140]`，与 bt_03/bt_06 同列）。依据：pm_extra_movie.json › movie/show › bt_lay › bt_09
  - `bt_09` 的 `no`/`new` 变量从未被设置（赋值语句都在 `_val < getMovieCount()` 分支内）⇒ 保持数据默认 0。依据：override.nut:L5168-L5187
- 播放中另一条"全禁用"路径：`setBtnDisable(_stat)` **忽略入参**，永远把 `bt_01..bt_0N` 全设 `disable=1`（`N = panel._motionParts.len()`），靠播完后 `setupPanel()` 重新点亮。依据：override.nut:L5272-L5283、L5229、L5261-L5265

### 2.2 MEMORY：面板 21 格，数据 81 条（下标公式）
- 网格常量：`m_columns = 7; m_rows = 3;` ⇒ 一页 21 格。依据：override.nut:L5294-L5295
- 数据 81 条（`replaymode.json` 的 `"0".list`，每条 `[编号, "场景.txt", "*diary_标签"]`，全部 3 元素）。依据：Android/assets/config/replaymode.json
- **下标公式（三层，务必分清）**：
  - 格内局部下标（0..20，DOM 顺序）：`_k = _col + _row * 7`，`_col∈[0,6]`，`_row∈[0,2]`。依据：override.nut:L5393-L5396
  - 按钮/layer 名：`format("bt_%02d", _k)` ⇒ `bt_00..bt_20`（**与 MOVIE 的 1-based 恰好相反**）。依据：override.nut:L5396 + pm_extra_memory.json › layerIndexMap
  - 全局条目下标：`_val = _col + _row * 7 + m_pos * 7`，其中 `m_pos` 是**首个可见行号**（不是页号）。依据：override.nut:L5395
  - 焦点→全局：`n = m_focus + m_pos * m_columns`（标题与点开都用这个）。依据：override.nut:L5425-L5426、L5592、L5624
- `m_pos` 上限：`m_pos_max = ceil(81/7) - 3 = 12-3 = 9`（总 12 行，可见 3 行）。依据：override.nut:L5331-L5338；81 条来自 replaymode.json
- 恢复现场时会把"全局 focus"折回"页内 focus + 行偏移"：先 `m_focus -= 7*m_pos`，再 `for(...; m_focus >= 21; m_focus -= 7) m_pos++`，再 `while(m_focus<0){ m_pos--; m_focus += 7; }`。依据：override.nut:L5317-L5328
- 不足 21 条的槽：81 条 = 11 个满行（77 条）+ 第 12 行 4 条；最后一屏（`m_pos=9`，可见行 9/10/11）对应 `_val` 63..83，其中 81/82/83 越界 ⇒ 末尾 3 格走 `setDisable(1)`，因为 `_val < getCgCount()` 不成立。依据：override.nut:L5397-L5404 + L5331-L5332 + replaymode.json（81 条）
  - **MEMORY 空槽显示什么**：`bt_memory/bt` 参数 `disable` 帧 1 → 子部件 `disable` motion → 单层 icon `0000`（tex#000，rect 892,1,88×88）⇒ 显示一张占位/空白图标（不是全透明）。依据：pm_extra_memory.json › bt_memory/bt.frameList、bt_memory/disable、source.tex#000.icon.0000
- **`bt_21..bt_27` 这 7 个备用格**（移植必须知道）：psb 的 `up/down/up_scroll/down_scroll` 里存在 `bt_21..bt_27`（layerIndexMap 有 28 个 bt_*），脚本在换页时只重绘"新进入的那一行"到这些备用格上：
  - 上滚（`setupPanel(-1)`）：`_pos = m_pos+1`，`_row = m_rows-1`，`_name = format("bt_%02d", _col + m_rows*m_columns)` ⇒ `bt_21..bt_27`。依据：override.nut:L5430-L5452
  - 下滚（`setupPanel(1)`）：`_pos = m_pos-1`，`_row = -1`，同样写 `bt_21..bt_27`。依据：override.nut:L5453-L5475
  - 这两段也顺手写 `_name + "::disable"`（`setVariable` 而非 `setDisable`）。依据：override.nut:L5439、L5462

---

## 3. 每格绑定（变量 → 数据参数 → 帧 → 图标）

### 3.1 MOVIE 每格
| 变量 | 写入行 | 值 | 落到哪个参数 | 帧效果 |
|---|---|---|---|---|
| `bt_XX::no` | L5170（初始 0）、L5176（打开则 `_val+1`） | 0 或 1..8 | `thumbnail/on_parts` 的 `no`（0..8，division 8） | 帧 0 → icon `0001`（tex#001，212×120 占位）；帧 1..8 → icon `0010,0011,0012,0013,0014,0017,0015,0016`（tex#002，216×120 真缩略图） |
| `bt_XX::new` | L5171（0）、L5180（1）、L5184（0） | 0/1 | `thumbnail/new` 的 `new`（0..1） | 帧 0 → `new` 角标 `opa=0`（隐藏）；帧 1 → 显示，coord `(2,2)`，icon `0003`（tex#003，41×17） |
| `bt_XX::disable` | L5166（1）/L5172（0）/L5281（1） | 0/1 | `thumbnail/disable` 的 `disable`（0..1） | 帧 0 正常；帧 1 整格 `opa=0` |

依据：override.nut:L5160-L5189、L5272-L5283；pm_extra_movie.json › thumbnail/{on_parts,new,disable}.{parameter,frameList}、source.tex#001/002/003.icon
- 打开判定 `isMovieOpen(_val)`：条目是字符串 ⇒ `getFileReaded(条目名)`（如 `"PM_MV001"` → `pm_mv001`）。依据：override.nut:L4986-L5025（case "string" L4999-L5000）
- 「已解锁」这个 rdfile 位唯一的脚本侧写入路径：`setSystemFlag("movie_XXX")` 时特判前缀 `movie_` → `setFileReaded(name.substr(6))`。依据：override.nut:L7304、L7329-L7333
- 缩略图灰化：`thumbnail/off` 里的 `thumbnail` 子部件带 `color=1717987071`（= 0x666666FF，40% 灰）＝"已看过但未选中"；`thumbnail/on` 无该色值＝高亮。依据：pm_extra_movie.json › thumbnail/{off,on}

### 3.2 MEMORY 每格
| 变量 | 写入行 | 值怎么算 | 数据参数 | 帧效果 |
|---|---|---|---|---|
| `bt_XX::type` | L5401（初值 0）+ L5487（`setupPanelInfo`→`selectType`） | `cgmodelist[_val][0] / 1000`（整数除） | `bt_memory/ontype` 的 `type`（0..4，division 4） | 0→`0000`、1→`0005`、2→`0001`、3→`0003`、4→`0004`（全在 tex#000，86×86/88×88） |
| `bt_XX::comment` | L5402（0）+ L5488（`selectComment`） | `cgmodelist[_val][0] % 1000` | `bt_memory/oncomment` 的 `comment`（0..81，division 81） | 0 空；1..81 = 该条的**短标题图**（tex#002/tex#004，尺寸逐条不同，如 72×12 / 43×13 / 323×173） |
| `bt_XX::unread` | L5403（0）、L5412（1）、L5416（0） | `!getArraySystemFlag("diary", _val, 1)` | `bt_memory/onunread` 的 `unread`（0..1） | 帧 0 → 无内容；帧 1 → 挂 `NEW` 子部件（`NEW` motion，121 帧动画，icon `0009` tex#000 55×20） |
| `bt_XX::disable` | L5397 | `_val >= getCgCount()` 或由面板设 | `bt_memory/bt` 的 `disable`（0..1） | 帧 0 → `select`；帧 1 → `disable`（占位 icon `0000`） |

依据：override.nut:L5391-L5421、L5478-L5489、L5510-L5522；pm_extra_memory.json › bt_memory/{ontype,oncomment,onunread,bt}.{parameter,frameList}、bt_memory/disable、source.tex#000.icon
- **`type` 的 0..4 各代表什么**：脚本只给出"`编号/1000`"，**不知道每个数字的美术含义（脚本里没有）**；从数据能确定的只有：本作 81 条里 `type ∈ {1,2,3,4}`（1=PM1 系列、2=PM2、3=PM3、4=PM5 与 A 系列外传），`0` 只在"未解锁/空槽"时出现（因为初值 0 且未走 `setupPanelInfo`）。依据：replaymode.json 全部 81 条的 `[0]` 位（4001→4、1002→1、2018→2、3043→3、4068..4081→4）+ override.nut:L5401/L5406-L5408
- **`comment` = 条目序号**（可验证）：81 条的 `[0] % 1000` 恰好是 1..81 且等于"条目下标+1"，与 `bt_memory/oncomment` 参数范围 1..81 完全对应。依据：replaymode.json + pm_extra_memory.json › bt_memory/oncomment.parameter
- **未读判定**：`getArraySystemFlag(name, index, bits=1)` = 系统标志 `diary_%02d`（每 32 条一个标志、1 bit/条）里该位为 0 ⇒ 未读。依据：override.nut:L7245-L7263、L5410-L5417
- 未读位何时被置 1（=变成已读）：进正文页 `checkAllRead()` 立刻 `setArraySystemFlag("diary", m_page, 1, 1)`。依据：override.nut:L5946-L5966（L5950）
- 「格子是否解锁」和「NEW」是两件事：
  - 解锁：`isCgOpen(_val)` → `cgmodelist[_val] != null && (::allSeen || isCgView(...)) && isExistDlc(_val)`；`ReplayModeFunction.isCgView` 的判据是 `isSceneReaded(场景名 + 标签)`，场景名取 `info[1].tolower()`（如 `pm1-01.txt`），标签取 `info[2]`（如 `*diary_PM1-01`）。依据：override.nut:L5653-L5661、system.nut:L1279-L1318
  - DLC 追加判定：`isExistDlc` 用 `dlcStorageList` 与 `check_dlc(idx)`。依据：override.nut:L5663-L5694
- **正文 `.txt` 名从哪来**：`replaymode.json` 每条 `[1]` 就是场景 txt 名（`PM1-01.txt` … `PM_A04_01.txt`），`[2]` 是 `*diary_*` 标签；脚本只用它们做"解锁查询"，不读文件内容。依据：replaymode.json + system.nut:L1309-L1317
- 面板头/滑条（不是格子）：
  - `title` = `isCgOpen(n) ? n+1 : 0`（n = `m_focus + m_pos*7`），落到 `memory/title` 的 `title`（0..81）→ 大标题图（tex#002，如 341×19 / 316×20）。依据：override.nut:L5491-L5508、L5425-L5426；pm_extra_memory.json › memory/title
  - `slider` = `m_pos / m_pos_max`（0..1），落到 `base_slider/slider` 的 `slider`（连续，0..1）→ knob 的 y 从 -170 到 +170。依据：override.nut:L5427-L5428；pm_extra_memory.json › base_slider/slider
- 变量是怎么写进子部件的（引擎侧，脚本只调 API）：`MotionPanel.setVariable(name,v)` → `mplayer.setVariable`。依据：motionpanel.nut:L3847-L3860；按层写时走 `MotionBase.__setVariable`（layer.type==3 直接 `layer.motion.setVariable`）与 `_setVariable` 的 `"层名::变量名"` 回退。依据：motionpanel.nut:L289-L305、L321-L335

---

## 4. 日记正文页

### 4.1 打开哪个类/哪个 motion
- 类：`MyDiaryModeFunction extends ReplayModeFunction`。依据：override.nut:L5698
- 包/对象/状态：`motion/pm_extra_diary.psb`，chara `diary`，motion `show`。依据：override.nut:L6761-L6765
- 传入的页码：`title_extra_diary` 把 `openMenuPanel` 的返回值写进 `m_extra_status.page`（L6767-L6769），构造函数再读回 `m_page`（L5713-L5719）。依据：override.nut:L5713-L5719、L6767-L6771
- 面板已有的 motion 标签：`diary/{show,hide,normal,next,prev}` + `page/{text_base,text}`。依据：pm_extra_diary.json

### 4.2 正文文字从哪里读 —— 脚本不读任何文件
- 脚本对正文只做一件事：`_panel.setVariable("text_base", this.m_page + 1)`。依据：override.nut:L5775（另 L5755 `Init2` 同样一句）
- 数据侧：`page/text_base` 带参数 `text_base`（0..81，division 81，82 帧），帧 N 就是**第 N 页的正文图**（每页 1 张：`tex#002` 66 张 + `tex#004` 15 张 = 81 张，正好等于 81 条/81 页；单张尺寸逐页不同，如 289×18 / 323×173 / 326×173 / 320×147），另有 `capa01_02` 图层（`tex#003` 81 张 146×17 小标注，1..81 帧）。依据：pm_extra_diary.json › page/text_base.{parameter,frameList}、source.tex#002/003/004（icon 数 66/81/15）
- 页面底图：`diary/*` 的 `base` = icon `0000`（tex#000，960×544）。依据：pm_extra_diary.json › diary/show › base、source.tex#000.icon.0000
- ⇒ **正文不是文本，是 psb 里预渲染的 81 张图**；`config/` 下没有 `diary.json`（只有 cgmode/moviemode/musicmode/replaymode），脚本里也没有任何读 `diary.json` / `scenario/*.txt` 正文的代码。依据：Android/assets/config 目录清单 + 全脚本 grep（只有 L6761 一处出现 `pm_extra_diary.psb`）
- `m_page_max = getCgCount()` = 81（条目总数）。依据：override.nut:L5721

### 4.3 翻页 / 返回
- 按键翻页（`MainLoop`）：
  - `512`（左）→ `m_page--`，跳过未解锁/黑名单，命中则 `toPrev()`。依据：override.nut:L5790-L5814
  - `256`（右）→ `m_page++`，到 `m_page_max` 时回退到 `m_page_old`，命中则 `toNext()`。依据：override.nut:L5816-L5848
  - 键值语义证据：`util.nut` 的 `_inputkeys`（L448-L463）与 `getPadKey`（L464-L475）；同一套键在 CG 页里直接叫 `pageLeft/pageRight`（override.nut:L3375-L3403）
- 抬手 flick 翻页：`FlickControl(this, 120)`；按下到抬起 `m_touch_count > 60` 不算 flick，位移 `|Δx| >= 120` 才算，`Δx<0`→`-1`、`Δx>0`→`+1`；脚本里 `_flick>0` 翻上一页、`_flick<0` 翻下一页。依据：override.nut:L5722、L5790-L5804、L6251-L6348、L5851-L5904
- 翻页动画：`setMotion("prev"/"next")` + `m_playing = true`；动画期间 `Init2()` 写 `text_base`、`setMotion("normal")`、`m_playing=false`。依据：override.nut:L5907-L5935、L5750-L5758；pm_extra_diary.json › diary/{prev,next,normal}（各 16 帧 / 1 帧）
- **原文变量名 bug（照抄时勿"修"成自己的实现）**：
  - `toPrev` 写 `"text_base"` 和 `"text"`（正确名字）。依据：override.nut:L5916-L5917
  - `toNext` 写成 `"textbase"` 和 `"rext"`（两处拼错）。依据：override.nut:L5931-L5932
  - 数据里 `page/text` 的参数 id 也被拼成 `test`。依据：pm_extra_diary.json › page/text.parameter
- 返回：`cancel` 按钮（motioninfo `exp:"shutDown()"`）→ `shutDown()` 把 `m_extra_status.focus = m_page`、`m_next_func = "extra_diary"`、`_panel.onProcess(m_page)`、`setMotion("hide")`。依据：override.nut:L5937-L5944；pm_extra_diary.json › motioninfo
  - 返回值是整数 ⇒ `title_extra_diary` 返回 `"extra_memory"` ⇒ **回到 MEMORY 面板（不是回 EXTRA 菜单）**。依据：override.nut:L6767-L6771
- 全读完的奖励：`giveMedal("md29")`（一次）。依据：override.nut:L5963-L5964

---

## 5. 关闭（取消键）与选中保持

| 面板 | 取消触发 | 脚本动作 | 结果 | 回到 |
|---|---|---|---|---|
| MOVIE | motioninfo `cancel`（`bind:"B"`, `exp:"shutDown()"`） | `shutDown()`：若**不在播放**才 `_panel.onProcess("cancel")` + `setMotion("hide")` | `"cancel"` | `title_extra_movie` 恒返回 `"extra"` |
| MEMORY | motioninfo `cancel`（`bind:"B"`, `motion:"hide"`, `result:"cancel"`, 无 exp） | 面板自己播 `hide` 并 `onProcess("cancel")`（脚本无 `shutDown`） | `"cancel"` | `title_extra_memory` 返回 `"extra"` |
| DIARY | motioninfo `cancel`（`exp:"shutDown()"`） | `shutDown()` 带上页码 `onProcess(m_page)` | 整数（页码） | `"extra_memory"` |

依据：override.nut:L5242-L5251（movie shutDown）、L6754（memory 返回 "extra"）、L6735（movie 返回 "extra"）、L6767-L6771（diary 返回 "extra_memory"）、三个 psb 的 motioninfo
- MOVIE 播放中按取消：`shutDown()` 直接 return，什么都不做（只能等片子放完）。依据：override.nut:L5244-L5246
- 面板统一收尾：`onProcess(result)` 先存 `this.result`，再 `playMotion("hide", 8)`（8 = 混合帧）、`lockMotion()`、`endMotionWork()`；`open()` 的 do-while 因此退出，`closeMotion()` 等所有 motion 播完再 `onClose`。依据：motionpanel.nut:L5553-L5564、L5538-L5550、L5625-L5631
- **选中是否保持（关键差异）**：
  - MOVIE/MEMORY：构造函数从 `m_owner.m_extra_status.{focus,pos}` 恢复（MOVIE 还额外用 `m_fcs`），析构函数写回。依据：override.nut:L5089-L5100、L5107-L5118、L5304-L5328、L5351-L5362
  - 但每次重新进 EXTRA 顶层菜单都会把 `focus/pos` 清零：`title_extra` 里 `m_extra_status.focus=0; m_extra_status.pos=0;`。仅当"面板→面板"直接跳（memory↔diary）时才保留。依据：override.nut:L6645-L6646
  - MEMORY→DIARY 的衔接靠 `m_extra_status.page`：点格子时写 `focus/pos` 与 `m_next_func = "extra_diary"`。依据：override.nut:L5633-L5646
  - 面板 mode/page 初值：`m_extra_status = {mode=-1, focus=0, pos=0, page=0, flags=[]}`。依据：override.nut:L6512-L6518

---

## 6. 滚动

### 6.1 MOVIE：完全没有滚动
- `MainLoop` 只有一句 `this.m_fcs = this.m_focus;`，没有按键分支、没有 SwipeControl。依据：override.nut:L5196-L5199
- 数据侧也没有 scroll 参数（`movie/*` 全部 `param=[]`）。依据：pm_extra_movie.json › movie/*
- `m_pos` 只会从 `m_extra_status.pos` 恢复、并被析构写回，运行期没有任何地方改它 ⇒ 实际恒为 0。依据：override.nut:L5094-L5097、L5114-L5117
- `m_pos_max` 两处算法不一致（ctor `8/3-3+1=0`、`Init` `8/9+1=1`），因无滚动所以都未被使用。依据：override.nut:L5102、L5130-L5135

### 6.2 MEMORY 按键滚动（up/down）
- 触发条件（`MainLoop`，每帧取一次 `getPadKey`）：
  - `case 64`（上）：仅当 `m_focus < m_columns * 1`（焦点在**顶行**）才 `m_pos--`；`m_pos` 已为 0 则夹住不动，否则 `pageUp()`。依据：override.nut:L5533-L5548
  - `case 128`（下）：仅当 `m_focus >= m_columns * (m_rows-1)`（焦点在**底行**）才 `m_pos++`，超过 `m_pos_max` 则夹住，否则 `pageDown()`。依据：override.nut:L5550-L5565
- `pageUp/pageDown`：`setMotion("up"/"down", true)`（force 重播）+ `setupPanel(∓1)` 只重绘新进入的那一行。依据：override.nut:L5597-L5607、L5430-L5475
- 动画长度：`memory/up`、`memory/down` 都是 31 帧。依据：pm_extra_memory.json › memory/{up,down}.lastTime
- **限速：脚本里没有节流逻辑**（没有计时器/冷却），按住方向键时每帧都会 `setMotion(..., true)` 重播。依据：override.nut:L5524-L5567（无计时判断）
- 焦点跟随：滚动后 `this.setMotionFocus(this.m_focus)`（`setupPanel` 末尾）。依据：override.nut:L5423

### 6.3 MEMORY 拖动滚动（up_scroll / down_scroll）
- 设备：`m_swipe_control = this.SwipeControl(this, 80)`（缩放系数 80），每帧 `poll()`。依据：override.nut:L5345、L5569-L5577
- 手势判定：按下后需 `m_touch_count > s_swipe_limit(=10)` 才算 swipe；起手或终点 x 坐标 > 432 的一律不算（`m_touch_base_x > 432 || m_touch_x > 432` 直接 return）。依据：override.nut:L6019、L6094-L6097、L6104-L6108
- 位移→目标行：`_pos = (touch_current - touch_base) / scale`；`_pos == 0` 但 `|_pos_adjust / (scale/4)| > 0` 时补成 ±1；`m_target = m_pos - _pos`，并夹到 `[0, m_pos_max]`；两端撞墙直接 return（不重播）。依据：override.nut:L6110-L6161
- **`up_scroll` / `down_scroll` 的唯一触发点**（按键不触发这两个）：
  - `m_target - m_pos < 0` ⇒ `m_pos--`、`setMotion("up_scroll", true)`、`setupPanel(-1)`。依据：override.nut:L6207-L6218
  - `m_target - m_pos > 0` ⇒ `m_pos++`、`setMotion("down_scroll", true)`、`setupPanel(1)`。依据：override.nut:L6219-L6230
  - 到位 ⇒ `setMotion("normal", true)` + 还原焦点。依据：override.nut:L6231-L6241
- **逐行限速（真正的限速点）**：每次滚动后 `m_swipe_scroll = true`，之后每帧 `m_swipe_val += 1.0/14.0` 并写 `panel.scroll`，满 1.0 才允许下一行 ⇒ **一行 ≈ 14 帧**。依据：override.nut:L6190-L6206
- 速度/加速度/下限三个变量：`m_scroll_speed = |Δ|/scale/√SCHEIGHT`（上限 0.5）、`m_scroll_accel = scale/SCHEIGHT`、`m_scroll_min = 1/√SCHEIGHT`，每滚完一行 `m_scroll_speed -= accel` 并夹到 min——但**脚本里没有任何判断用到它们**（只赋值/递减）⇒ 实际上没有"按速度决定行数"的节流，行数完全由 `m_target` 决定、节奏完全由 1/14 决定。依据：override.nut:L6163-L6176、L6199-L6204
- `scroll` 变量 → 数据：`memory/up_scroll`、`memory/down_scroll` 都带参数 `scroll`（连续 0..1，division 30），并有 `clip`(type 7) 做裁剪。依据：pm_extra_memory.json › memory/{up_scroll,down_scroll}.parameter 与 up 的 layer tree（clip zx=21 zy=9）

---

## 7. ★ DIARY/MEMORY 格子三元素：标题 + 类型图标 + NEW（移植缺失处，精确定位）

### 7.1 结论：三者是**一个合成状态内部的三个嵌套部件**，不是面板级叠加
`bt_memory` 的 6 个可视状态 `off / on / over / out / press` 用的是**同一套子树**（以 `off` 为例，坐标为局部坐标）：

| 元素 | 层名 | 类型 | 内容（src/icon） | 局部 coord | 参数 |
|---|---|---|---|---|---|
| 类型图标 | `base` | t=3 | `src=bt_memory`, `icon=ontype` | `(0, 0)` | `type` 0..4 |
| 标题 | `comment_lay` → `comment` | t=2 → t=3 | `src=bt_memory`, `icon=oncomment` | 容器 `(0,-30)`，子层 `(0,+3)` ⇒ 合成 `(0,-27)` | `comment` 1..81 |
| NEW 角标 | `onunread` | t=3 | `src=bt_memory`, `icon=onunread` | `(0, +25)` | `unread` 0..1 |

依据：pm_extra_memory.json › bt_memory/off（另 `bt_memory/on` 多一个 `cursor` 层、`press` 多 `waku_b` 层，三元素的层名与坐标不变）

### 7.2 外层还有两跳状态选择（移植时必须先走完这两跳）
1. `bt_memory/bt`：参数 `disable`（0..1，division 1）
   - `disable=0` → 子部件 `select`
   - `disable=1` → 子部件 `disable`（占位 icon `0000`）
   依据：pm_extra_memory.json › bt_memory/bt
2. `bt_memory/select`：参数 `select`（0..4，division 4）
   - 0→`off`、1→`on`、2→`over`、3→`out`、4→`press`（帧顺序就是这 5 个）
   依据：pm_extra_memory.json › bt_memory/select
   - `select` 由引擎按控件状态写入：`onInit→1/0`、`onEnter→2`、`onLeave→3`、`onPress→4`。依据：motionpanel.nut:L849-L875、L892-L910、L1206-L1217

### 7.3 三元素各自的参数→帧→图标
- `type`（`bt_memory/ontype`，0..4，5 帧）：0→`0000`、1→`0005`、2→`0001`、3→`0003`、4→`0004`，全部 `tex#000`（1024×128 图集）；rect：0000=(892,1,88×88)、0005=(265,25,86×86)、0001=(1,25,86×86)、0003=(89,25,86×86)、0004=(177,25,86×86)，原点均在图标中心。依据：pm_extra_memory.json › bt_memory/ontype.frameList + source.tex#000.icon
- `comment`（`bt_memory/oncomment`，0..81，82 帧）：帧 N 的 icon 取自 `tex#002`（1024²）或 `tex#004`；例：帧 1→`0144`(72×12)、2→`0159`(43×13)、3→`0160`(45×13)……每条尺寸不同，必须逐帧查 rect。依据：pm_extra_memory.json › bt_memory/oncomment.frameList + source.*.icon
- `unread`（`bt_memory/onunread`，0..1，2 帧）：帧 0 = 无内容；帧 1 = 挂 `NEW` 子部件。`NEW` motion = 121 帧、单层 icon `0009`（`tex#000`，rect (353,25,55×20)）= "NEW" 角标。依据：pm_extra_memory.json › bt_memory/onunread.frameList、bt_memory/NEW
- 头标题与格子标题**不是同一套图**：`memory/title`（参数 `title` 1..81）用大图（如 `0013`=341×19、`0014`=316×20），格子用 `oncomment` 的小图（如 `0144`=72×12）。`tex#002` 共 162 个 icon = 81（格子标题）+ 81（头标题）。依据：pm_extra_memory.json › memory/title.frameList vs bt_memory/oncomment.frameList + source.tex#002.icon（162 个）

### 7.4 脚本写入点（每格逐条，值各不相同）
```
// MyMemoryModeFunction.setupPanel  (override.nut:L5391-L5421)
_button_name = format("bt_%02d", _col + _row*7)     // L5396  (0-based!)
_val  = _col + _row*7 + m_pos*7                     // L5395
setDisable(_button_name, 1);                        // L5397
if (_val < getCgCount()) {
   setVariable(_button_name+"::type", 0);           // L5401
   setVariable(_button_name+"::comment", 0);        // L5402
   setVariable(_button_name+"::unread", 0);         // L5403
   setDisable(_button_name, 0);                     // L5404
   if (isCgOpen(_val)) {
      setupPanelInfo(_button_name,_val)             // L5408 → L5478-L5489
        → setVariable(_button_name+"::type", selectType(_val))      // L5487 / L5510-L5515
        → setVariable(_button_name+"::comment", selectComment(_val))// L5488 / L5517-L5522
      setVariable(_button_name+"::unread", !getArraySystemFlag("diary",_val,1) ? 1 : 0) // L5410-L5417
   }
}
```

### 7.5 为什么当前移植接不上（按数据给的可执行结论）
1. 三元素**不是**面板级参数：面板 `memory/show|normal` 的 `parameter` 是 `[]`，除 `up_scroll/down_scroll` 的 `scroll`、`title` 的 `title`、`slider` 的 `slider` 外没有任何可复用参数。依据：pm_extra_memory.json › memory/show.parameter / memory/normal.parameter / memory/title.parameter / base_slider/slider.parameter
2. 三元素参数只在**格子实例**上：引擎靠 `Motion.setVariable("bt_XX::<var>", v)` 逐控件绑参（脚本 L5401-L5417 就是这么写的），面板级递归求值拿不到。依据：override.nut:L5401-L5417 + motionpanel.nut:L3847-L3860、L289-L305
3. 若要"一次画整格"，正确顺序是：`bt`(disable) → `select` → `off/on/...` → 画 `base(ontype)` + `comment_lay/comment(oncomment)` + `onunread`，并且**保留相对偏移**：`comment` 相对 `off` 是 `(0,-27)`、`onunread` 是 `(0,+25)`，`base` 是 `(0,0)`。依据：pm_extra_memory.json › bt_memory/off（不要把三者各自归一化到格心，否则相对位置会被抹掉）
4. 单元格几何（psb 局部坐标，容器链累加）：`list_lay (108,-16)` → `bt_lay (-12,12)` → `bt_00..bt_20`；列 x = -290,-194,-98,-4,94,194,292（≈96 间距），行 y = -120,-20,80（100 间距）；`title` 在 `list_lay` 下 `(4,194)`。依据：pm_extra_memory.json › memory/show layer tree
5. MOVIE 侧对应关系（同构，便于复用同一套绘制代码）：`bt_01..bt_09` 默认 `thumbnail/disable` → `disable=0` 走 `thumbnail/bt`（`select` → `off/on/over/out/press`）→ `off` = `base`(icon `0002` tex#002 212×120) + `thumbnail`(→`on_parts`，`off` 带 `color=0x666666FF`) + `new`(→`thumbnail/new`)。依据：pm_extra_movie.json › thumbnail/*

---

## 8. 移植检查清单（按上文证据可逐条实现）
1. 三个包/对象/状态名与 `forcus` 拼写错误（不设初焦点，自己 `setMotionFocus`）。依据：override.nut:L6730-L6734/L6742-L6746/L6761-L6765
2. MOVIE：先全禁 9 格、再按 `_val < 8` 启用；第 9 格要保持 `disable=1` ⇒ 整格 `opa=0`（不是画问号）。依据：L5166-L5172 + pm_extra_movie.json › thumbnail/disable
3. MEMORY：`bt_00..bt_20`（0-based）与 `_val = col + row*7 + m_pos*7`；换页只重绘新进入的一行到 `bt_21..bt_27`。依据：L5395-L5396、L5430-L5475
4. 每格四变量：`type`=`no/1000`、`comment`=`no%1000`、`unread`=`!diary 位`、`disable`。依据：L5487-L5488、L5410-L5417、L5397
5. 未读位是 `diary_%02d` 每 32 条 1bit；进正文页即置位；全读完给 `md29`。依据：L7245-L7263、L5950、L5963
6. 解锁判据：MEMORY=`isSceneReaded("pm1-01.txt*diary_PM1-01")`+DLC；MOVIE=`getFileReaded("PM_MV001")`（由 `setSystemFlag("movie_…")` 写入）。依据：system.nut:L1286-L1318、override.nut:L4986-L5025、L7329-L7333
7. MOVIE 播放时序：13 帧 sync → `hide2` → 面板动画播完(onStop/Init2) 才 `playMovie`；播完置 `movie` 未读位 + `setupPanel` + `show2`。依据：L5219-L5230、L5140-L5147、L5253-L5270
8. MEMORY 滚动：键 64/128 只在顶/底行触发；拖动时 `Δy/80` 取整得行数、`|Δy|≥20` 但不足 80 补 1 行、目标夹在 `[0,9]`、每行 14 帧；`up_scroll/down_scroll` 只由拖动触发。依据：L5533-L5565、L6110-L6128、L6190-L6230
9. DIARY：正文=预渲染图（`page/text_base` 帧 1..81），不需要渲染文本；`toNext` 的两个变量名是拼写错误（`textbase`/`rext`），数据参数名是 `test`。依据：L5775、L5916-L5917、L5931-L5932、pm_extra_diary.json
10. 取消：MOVIE 播片中不可取消；MEMORY 由面板自身 `result:"cancel"`；DIARY 取消回 MEMORY（带页码）。依据：L5244-L5246、pm_extra_memory.json › motioninfo、L5937-L5944、L6767-L6771

---

## 9. 不知道（脚本里没有）
1. `for(i<13) ::sync()` 为什么是 13 帧 —— 无注释、无常量名。依据：override.nut:L5219-L5222、L5619-L5622
2. `playMovie()` 的实现（视频怎么播、可否跳过、取消键处理）——`playMovie` 是引擎方法，脚本只调用。依据：override.nut:L5067、L6497、L7289
3. `MOVIECANCELKEY = 2|8` 的用途 —— 定义后全脚本无引用。依据：override.nut:L6506
4. 各 motion 的 `seid`（`"ok"`/`"cancel"`）对应哪个音效 —— 引擎侧映射，脚本里没有。依据：三个 psb 的 motioninfo
5. `type` 0..4 的美术语义（书/咖啡杯等）—— 脚本只给 `no/1000`；本文档只证明了取值集合 {1,2,3,4} 与帧→icon 的对应。依据：override.nut:L5510-L5515 + replaymode.json
6. `op` 这条 MOVIE 记录（第 0 条）的解锁位由谁写 —— 脚本只证明 `movie_` 前缀路径；`op` 是否总是已读，脚本里没有。依据：override.nut:L7329-L7333 + moviemode.json
7. 面板 motion 的 `noLoop=false` / `drag=1` 等 motioninfo 字段如何被引擎消费 —— 脚本里没有解释（属引擎）。依据：三个 psb 的 motioninfo
