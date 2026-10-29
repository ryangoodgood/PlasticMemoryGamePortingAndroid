# ALBUM（CG）与 MUSIC（音乐）EXTRA 面板 —— 只读取证规格

> 取证对象：`work/script_src/override.nut`（反编译 Squirrel）、`work/script_src/system.nut`、`work/script_src/motionpanel.nut`、`work/script_src/application.nut`、`work/script_src/util.nut`
> 数据包：`Android/assets/motion/pm_extra_album/pm_extra_album.json`、`.../pm_extra_music/pm_extra_music.json`、`.../pm_extra_panel/pm_extra_panel.json`、`.../pm_extra_cgview/pm_extra_cgview.json`、`Android/assets/config/cgmode.json`、`musicmode.json`
> 说明：脚本里的 `::loadData("config/cgmode.psb")` / `openMenuPanel("motion/pm_extra_album.psb", …)` 与磁盘上的 `*.json` 是同一逻辑资源的两种形态（提取目录里只有 json，没有任何 `.psb`：`Android/assets/config/` 仅 4 个 json，`Android/assets/motion/` 无 `pm_extra*.psb`）。下文凡引用 json 均指该包。
> 约定：**不知道（脚本里没有）** 表示脚本与数据都没有表达该行为，不含推测。

---

## 0. 结论速览

| 问题 | 结论 | 依据 |
|---|---|---|
| 面板对象 | `MyCgModeFunction` / `MyMusicModeFunction`（`this.Object` 子类） | override.nut:3123 / override.nut:4282 |
| 打开入口 | `title_extra_album` / `title_extra_music` | override.nut:6679 / override.nut:6712 |
| motion 包 | `motion/pm_extra_album.psb` chara=`album`；`motion/pm_extra_music.psb` chara=`music` | override.nut:6684-6688 / override.nut:6717-6721 |
| 初始 label | 两个都是 `motion = "show"` | 同上 |
| 15 帧等待 | **不存在**。只有 13 帧 `::sync()`（点 CG / 点歌各一处） | override.nut:3562-3565 / override.nut:4602-4605 |
| 左侧四行 select | 写的是 `item_01..item_04::select`，**不是** `bt_album::select`；值 0/1/2/3 = off/on/over/out | override.nut:3031-3043、2958-2961 |
| 格子变量 | ALBUM：`no`/`new`/`disable`；MUSIC：`no`（+ 引擎写 `select`/`playing`），**没有** `comment` | override.nut:3266-3285 / 4354-4360，pm_extra_album.json / pm_extra_music.json 的 `parameter` |
| 翻页 | ALBUM 左右（720px/30 帧）；MUSIC 上下（80px/20 帧），拖动版 `*_scroll`（80px/30 帧） | override.nut:3462-3474 / 4571-4583，json `lastTime` |
| 点格子 | ALBUM → `playCg(n)` → `MyCGViewFunction`（`pm_extra_cgview.psb`）；MUSIC → `playPlayMusic(n)` | json `motioninfo`，override.nut:3550 / 4585 |
| 曲名 | 不是文字层，是 `bt_panel/on_parts/base` 的**帧图像序列**；位置由层 `coord` 决定 | pm_extra_music.json `bt_panel`/`on_parts` |

---

## 1. 打开流程

### 1.1 EXTRA 菜单里点一行 → 面板出现的完整调用链

1. EXTRA 菜单面板由 `title_extra` 打开：`ExtraMenuUI().open("motion/pm_extra_panel.psb", {chara="PANEL", motion="normal", focus=m_extra_status.mode}, ExtraMenuFunction(this))`。依据：override.nut:6656-6661
2. 同时加载背景层：`m_extraBg.loadImage({storage="pm_extra_panel.psb", options={chara="BG", motion="show"（spec=="xxx" 时 "show_win"）}})`，优先级 5。依据：override.nut:2976-2996
3. 四行按钮的 `exp` 在数据里：`goExtra("extra_album")` / `goExtra("extra_music")` / `extra_movie` / `extra_memory`。依据：pm_extra_panel.json `motioninfo`（rows=4, columns=1）
4. `goExtra` 记 `m_extra_status.mode`（album=0, music=1, movie=2, memory=3），album/memory 额外把 `page=-1`，然后 `_panel.onProcess(_result)` 结束本面板。依据：override.nut:3048-3090
5. `onProcess` 里 `playMotion("hide", 8)` + `lockMotion()` + `endMotionWork()`，`open()` 的 `do…while(_motionWork || getMotionPlaying())` 退出，返回 `result`。依据：motionpanel.nut:5553-5564、5615-5645
6. 返回值走字符串派发：`titleCommand` 用 `"title_" + cur` 反射调用（application.nut:578-590），`titleLoop` 循环（application.nut:601-639）。`title_extra` 返回 `"extra_album"` → 下一轮调用 `title_extra_album`。依据：override.nut:6689、application.nut:580
7. `title_extra_album`：`::MyCgModeFunction(::loadData("config/cgmode.psb").root, this)` → `setDelegate(this)` → `openMenuPanel("motion/pm_extra_album.psb", {chara="album", motion="show", forcus=0}, _func)` → 返回 `"extra"`。依据：override.nut:6679-6690
8. `title_extra_music`：先 `stopBGM()`，再 `::MyMusicModeFunction(::loadData("config/musicmode.psb").root, this)` → `openMenuPanel("motion/pm_extra_music.psb", {chara="music", motion="show", forcus=0}, _func)` → 返回 `"extra"`。依据：override.nut:6712-6723
9. `openMenuPanel` 只做 `checkOpen` 判断与异常包裹，真正打开是 `menupanel.open(e, storage, context)`（menupanel 在 `setup()` 里建立，优先级 26）。依据：application.nut:340-396、333-338

### 1.2 motion 层是怎么被 "play" 的

- `MotionPanelLayer.open`（override.nut:2946 的包装）→ `::MotionPanelLayer.open`（motionpanel.nut:5983）→ `MotionPanel.open`（motionpanel.nut:5615）→ `_show`（motionpanel.nut:5566-5613）→ `openMotion(storage, context, elm)` 载入包 → `setMotion(elm, true)` → `checkInit()`。
- 真正播 label 的一行：`this.mplayer.play(elm.motion, this.getMotionFlags(elm, elm.motion))`。依据：motionpanel.nut:4991
- 所以"播放哪个 label"= `elm.motion`，ALBUM/MUSIC 都是 `"show"`。依据：override.nut:6686 / 6719
- 脚本里**没有** `openMode`、`seekToLabel`、`stage` 这些调用（全仓 grep 无命中）。
- 数据里 label 集合：ALBUM = `show / show2 / normal / hide / left / right`；MUSIC = `show / normal / hide / up / down / up_scroll / down_scroll`。依据：两 json 的 `object.<chara>.motion` 键
- motioninfo 把 label 事件接回脚本：`onInit→Init()`、`onStop→Init2()`、`onMain→MainLoop()`、`onFocusChange→ForcusChange(old,focus)`（ALBUM）/`FocusChange(old,focus)`（MUSIC）。依据：pm_extra_album.json `motioninfo`、pm_extra_music.json `motioninfo`；执行点在 motionpanel.nut:3561-3641（`checkInit`）与 `_work`（motionpanel.nut:5412-5470）

### 1.3 帧循环与延时（"15 帧"问题）

| 计时点 | 实际值 | 依据 |
|---|---|---|
| 面板主循环 | `do { work() } while(_motionWork \|\| getMotionPlaying())`，`work()` = `sync()` + `_work()`，即**每帧 1 次** | motionpanel.nut:5472-5476、5625-5629 |
| 点开 CG 前 | `for(i=0;i<13;i++) ::sync();`（**13 帧，不是 15**） | override.nut:3562-3565 |
| 点歌播放前 | 同上 13 帧 | override.nut:4602-4605 |
| 打开面板开场动画 | `show` label `lastTime=31`（31 帧） | pm_extra_album.json / pm_extra_music.json `show.lastTime` |
| 关闭动画 | `hide` `lastTime=31` | 同上 |
| 奖章发放 | `giveWait(8)`：`for(_wait=8; _wait>0; _wait-=getPassedFrame()) sync()` | override.nut:7223-7229（被 3228/3234/3240 调用） |
| 退出音乐面板 | `while(isMusicPlaying()) ::sync();`（等淡出） | override.nut:4869-4872 |
| CG 查看器淡入/淡出 | 每帧 ±`(256.0/30.0).tointeger()`（约 8~9 帧满） | override.nut:3839-3871 |
| 系统级 | `setVariableFrame(1)`、`setDrawLatency(2)` | override.nut:11-12 |

- 该路径**没有** `sleep`/`timer`/`s_` 型计时常量；`s_` 前缀只有防误触阈值：`s_swipe_limit=10`、`s_flick_limit=60`。依据：override.nut:6019、6253

### 1.4 关于 `forcus` 拼写

- 打开参数写的是 `forcus = 0`（override.nut:6687、6720），而引擎只认 `focus`：`if (("focus" in elm) && elm.focus != null) this.initMotionFocus(elm.focus);`。依据：motionpanel.nut:5022-5026
- 影响：`initMotionFocus` 不会被调用；但脚本在 `Init()` 里自己 `setMotionFocus(m_focus)`，所以初始焦点仍由脚本决定。依据：override.nut:3291-3292、4365

---

## 2. 左侧四行的选中（select）

### 2.1 是 `item_0N::select`，不是 `bt_album::select`

- 脚本全文**没有** `bt_album::select` 这种写法；唯一的 select 写入是 `item_%02d::select`（`i+1`，i<4）与全局 `comment`。依据：override.nut:3031-3043
- 写入目标是背景层 `m_extraBg`（`pm_extra_panel.psb` 的 `BG` chara），而 `BG/normal`、`BG/show` 里的节点名正是 `item_01..item_04`（各自引用 `bt_album/bt`、`bt_music/bt`、`bt_movie/bt`、`bt_diary/bt`）。依据：override.nut:3027-3045；pm_extra_panel.json `object.BG.motion.normal.layer`
- 注意 `BG/hide`、`BG/show_win` 里同位置节点名是 `Album/Music/Movie/Diary`（数据不一致）。依据：pm_extra_panel.json `object.BG.motion.hide.layer`

### 2.2 值的含义（0/1/2/3，以及引擎用的 4）

| 值 | 常量 | 依据 |
|---|---|---|
| 0 | `m_select_off` = off | override.nut:2958 |
| 1 | `m_select_on` = on | override.nut:2959 |
| 2 | `m_select_over` = over（当前焦点） | override.nut:2960 |
| 3 | `m_select_out` = out（离开） | override.nut:2961 |
| 4 | press（引擎内部按下态，`onPress` 里 `setSelect(4,1)`） | motionpanel.nut:1208 |

- 参数声明：`/object/bt_album/motion/select/parameter[0]` = `{discretization:1, division:4, id:"select", rangeBegin:0, rangeEnd:4}`，`bt_music/bt_movie/bt_diary` 同构。依据：pm_extra_panel.json
- 节点实现：`bt_album/select` 的子节点 `bt` 有 5 帧，依次引用 `off / on / over / out / press` 五个 label。依据：pm_extra_panel.json `object.bt_album.motion.select.layer[0].frameList`

### 2.3 什么时机改

| 时机 | 动作 | 依据 |
|---|---|---|
| 面板 `Init2`（open 结束） | `setMotionFocus(m_focus)` + `changeCursor()` | override.nut:3000-3004 |
| 引擎焦点变化 | `FocusChange(old,focus)` → `m_focus=focus` → `changeCursor()` | override.nut:3006-3011 |
| `changeCursor` 内部 | ① 把之前为 1 或 2 的项改成 3（out）② 当前项设 2（over）③ `comment = m_focus` | override.nut:3029-3044 |
| `goExtra` 后 | `changeCursor(m_extra_status.mode)`（保持上次所在行高亮） | override.nut:3083、3057-3074 |

- 脚本**从不**写 0 或 1：只写 2（over）和 3（out）。0/1 由运动数据初始帧与引擎 `setSelect` 决定。依据：override.nut:3034-3043

### 2.4 面板内部格子/行的选中（ALBUM 3×3、MUSIC 5 行）

- 由引擎统一处理，脚本不写这些 `select`：`MotionParts.onInit → setSelect(enterFlag?1:0)`、`onEnter → setSelect(2)`、`onLeave → setSelect(3)`、`onPress → setSelect(4,1)`，`setSelect(n)` 就是 `setVariable("select", n)`。依据：motionpanel.nut:849-910、1206-1217
- 网格光标移动：方向键 64/32/128/16 → `owner.moveCursor(this, input)`（按 motioninfo 的 `columns`/`rows`）。依据：motionpanel.nut:916-921；album `columns:3, rows:3`，music `columns:1, rows:8`

---

## 3. 格子绑定（变量与值的算法）

### 3.1 ALBUM：`bt_00`..`bt_08`（3 列 × 3 行，每页 9 格）

**每格写入的变量**（只在 `_val < getCgCount()` 时"解锁"）：

| 变量 | 写入值 | 依据 |
|---|---|---|
| `bt_NN::disable` | 先统一 `1`；若 `_val < 总数` 则 `0` | override.nut:3262-3268 |
| `bt_NN::no` | 默认 `0`；若 `isCgOpen(_val)` 则 `_val + 1` | override.nut:3266、3275 |
| `bt_NN::new` | 默认 `0`；若已开放且 `!getArraySystemFlag("album",_val,1)` 则 `1` | override.nut:3267、3277-3284 |

**下标公式**：`_val = _col + _row * 3 + m_page * 9`，节点名 `format("bt_%02d", _col + _row*3)`（即 bt_00…bt_08，行优先）。依据：override.nut:3260-3261
**页码公式**：`m_page_size = m_rows * m_colmuns = 9`；`m_page_max = 总数/9 + (总数%9 ? 1 : 0)`。依据：override.nut:3157-3158
- 数据总数：`config/cgmode.json` 的 `"0".list` 长度 **89**（`caption` 为空数组）→ `m_page_max = 9 + 1 = 10` 页。依据：override.nut:3156-3158 + cgmode.json
- 未读/已读位图：`setArraySystemFlag("album", n, 1, 1)` / `getArraySystemFlag("album", n, 1)`，`bits=1` → 每 32 个 CG 压进一个系统标志 `album_%02d`，1 位/CG。依据：override.nut:7245-7263、3576、3277
- `no` 的真实语义 = **帧号**（不是数字文本）：`thumbnail/on_parts/tumbs` 有 91 帧，帧 0 = 空图 `album_movie_bank`，帧 1..89 = 各 CG 缩略图（`pm_ev001a`…`pm_ev094a`，纹理 `Thumnail#000`）；参数 `no` = `{division:89, rangeBegin:0, rangeEnd:89}`，`no = 下标+1` 正好对齐帧号。依据：pm_extra_album.json `object.thumbnail.motion.on_parts`、`object.thumbnail.motion.on_parts.parameter[0]`
- 锁定判定：`isCgOpen(n)` = 列表项非空 && `isExistDlc(n)` && (`::allSeen` || `isCgView(list)`)。`isCgView` = 该 CG 的任一文件 `getFileReaded`。依据：override.nut:3608-3616、system.nut:1155-1168
- DLC：`dlcCgIdList = [87, 88]`，`isExistDlc(v)` 命中则 `check_dlc(序号+1)`（vita 查 `dlc%03d` 是否在 DLC 名单，其它平台恒 true）。依据：override.nut:14-17、3618-3641、7231-7243
- **注**：DLC 槽位被关掉时 `disable` 仍是 0（可点、`no` 保持 0），因为 `setDisable(_name,0)` 在 DLC 判断之前执行；`isCgOpen` 会再拦一次。依据：override.nut:3262-3285、3571-3574

### 3.2 MUSIC：`bt_01`..`bt_05`（1 列 × 5 行可见）

| 变量 | 写入值 | 依据 |
|---|---|---|
| `bt_0N::no` | 先 `0`；若 `isMusicOpen(_val)` 则 `_val + 1` | override.nut:4354-4360 |
| `bt_0N::playing` | 播放中且该行是当前曲 → `1`，否则 `0`（先全部清 0） | override.nut:4638-4672 |
| `bt_0N::select` | 引擎按焦点写 0/1/2/3/4 | motionpanel.nut:849-910 |

- **MUSIC 没有 `disable`、没有 `new`、没有 `comment`**：`param` 声明只有 `no`（`bt_panel/on_parts`）、`playing`（`bt_panel/playing`）、`select`（`bt_panel/select`）、`disable`（`bt_panel/bt`，脚本未使用）、`scroll`、`slider`、`repeat`。依据：override.nut:4349-4362；pm_extra_music.json 全部 `parameter`
- **下标公式**：`_val = _col + _row*m_colmuns + m_pos*m_colmuns`（`m_colmuns=1` ⇒ `= row + m_pos`），节点名 `format("bt_%02d", row+1)`。依据：override.nut:4288-4289、4353-4354
- 滚动上限：`m_pos_max = getMusicCount() - m_rows` = 52 − 5 = **47**（`musicmode.json` 长度 52）。依据：override.nut:4304；musicmode.json
- 滑块：`slider = m_pos / m_pos_max`（float）。依据：override.nut:4366-4367
- 未开放判定：`isMusicOpen(n)` = `musicAllSeen||allSeen`，否则按条目类型 `getFileReaded(storage)` / `getSystemFlag(flag)`（数据是纯字符串数组）。依据：system.nut:1490-1529；musicmode.json（`["PM_BGM001" …]` 52 条）
- `no` 同样是帧号：`bt_panel/on_parts/base` 共 54 帧，帧 0 空、帧 1..52 = 52 首曲名预渲染图、帧 53 结束；参数 `no` = `{division:52, rangeBegin:0, rangeEnd:52}`（同包另有备份 label `on_partsのオリジナル`，`division:53`，未被引用）。依据：pm_extra_music.json

### 3.3 翻页时的"预填槽"（ALBUM）

- 翻页动画需要下一页/上一页的 9 格数据，脚本把它们写进 **bt_09..bt_17**（= 槽位 + `m_page_size`）：
  - 向左翻（`move<0`）：`_page = m_page+1`（越界回 0），写 `bt_(slot+9)::no` / `::disable`。依据：override.nut:3295-3328
  - 向右翻（`move>0`）：`_page = m_page-1`（越界回 `m_page_max-1`）。依据：override.nut:3329-3362
- 数据侧对应：`left`/`right` label 里 `clip` 下有 `scroll_lay`（bt_00..08）+ `dummy_lay`（bt_09..17）。依据：pm_extra_album.json `object.album.motion.left|right`
- 注意：预填分支**只写 `no`/`disable`，不写 `new`**（NEW 角标在翻页动画里不更新）。依据：override.nut:3312-3325、3346-3359

---

## 4. 翻页 / 滚动

### 4.1 ALBUM：左右翻页（无上下滚动）

| 触发 | 条件 | 结果 | 依据 |
|---|---|---|---|
| 键 512（左） | 任意 | `m_page--`（<0 → `m_page_max-1`）→ `pageLeft()` | override.nut:3375-3388 |
| 键 256（右） | 任意 | `m_page++`（≥max → 0）→ `pageRight()` | override.nut:3390-3403 |
| 横向 flick | `!key`（同帧无方向键）且 `_flick≠0` | `_flick>0` → 上一页；`<0` → 下一页 | override.nut:3407-3442 |
| `pageLeft/pageRight` | — | `setMotion("left"/"right", true)` + `setupPanel(∓1)` | override.nut:3462-3474 |

- 动画数据：`left`/`right` 的 `scroll_lay` 位移 **720px / 30 帧**（`lastTime=31`，起点 `[-720,0]`/`[720,0]`，终点 0）。依据：pm_extra_album.json `album.motion.left|right`、`scroll_lay.frameList`
- 页码数字：`update_counter()` 写 `cur_x0::count=(page+1)/10`、`cur_0x::count=(page+1)%10`、`max_x0::count=page_max/10`、`max_0x::count=page_max%10`；`counter/digit` 的 `count` 参数是 0..9 的离散帧（10 个数字图）。依据：override.nut:3597-3606；pm_extra_album.json `object.counter.motion.digit`
- 翻页后焦点不重置，`setupPanel` 末尾 `m_focus=m_fcs; setMotionFocus(m_focus)`。依据：override.nut:3291-3292

### 4.2 MUSIC：上下滚动（无左右翻页）

| 触发 | 条件 | 结果 | 依据 |
|---|---|---|---|
| 键 64（上） | `m_focus < m_colmuns*1`（焦点在第 1 行） | `m_pos--`，>0 时 `pageUp()` | override.nut:4433-4448 |
| 键 128（下） | `m_focus >= m_colmuns*(m_rows-1)`（第 5 行） | `m_pos++`，≤max 时 `pageDown()` | override.nut:4450-4465 |
| 拖动 | `SwipeControl` 松手时按位移换行 | `up_scroll`/`down_scroll` | override.nut:6190-6230 |
| `pageUp/pageDown` | — | `setMotion("up"/"down", true)` + `setupPanel(∓1)` + `setPlayingIcon()` | override.nut:4571-4583 |

- 动画数据：`up`/`down` 的 `scroll` 位移 **80px / 20 帧**（`lastTime=21`）；`up_scroll`/`down_scroll` **80px / 30 帧**（`lastTime=31`）。行距 80px 与数据一致：`down` 的 bt_01..bt_06 的 y = −60,20,100,180,260,−140。依据：pm_extra_music.json `music.motion.up|down|up_scroll|down_scroll`
- 滚动时的预填槽：`bt_06`（唯一一个窗口外槽）
  - `move<0`（向上）：`_pos=m_pos+1`，`_val=_row(=4)+_pos+1` → `bt_06::no=_val`（= 滚动前最底行 +1）。依据：override.nut:4370-4395
  - `move>0`（向下）：`_pos=m_pos-1`，`_val=_pos+1` → `bt_06::no=_val`（= 滚动前最顶行 +1）。依据：override.nut:4396-4421
  - 两分支的 `_val` 写法不对称（下行分支里 `_row=-1` 声明后未使用）。依据：override.nut:4399、4403
- 自动跟随（单曲/随机循环换曲时）**每 30 帧最多滚 1 行**：`m_count = m_count % 30; if (m_count==0) { m_pos++; pageDown(); }`。依据：override.nut:4477、4485-4494；随机模式用 `while(m_update_random){ ::sync(); … }` 直接同步循环。依据：override.nut:4508-4529

### 4.3 无限速 / 防误触

| 机制 | 数值 / 行为 | 依据 |
|---|---|---|
| `FlickControl`（ALBUM） | `s_flick_limit=60`：按住 >60 帧不算 flick；松手位移 `\|Δx\| ≥ m_scale(=120px)` 才算翻页；`playCg` 在 `checkFlick()≠0` 或 `checkFlickRunning()` 时直接 return | override.nut:6251-6348、3171、3552-3560 |
| `SwipeControl`（MUSIC） | `s_swipe_limit=10`：按住 >10 帧才置 `m_swipe=true`；`playPlayMusic` 在 `checkSwipe()` 为真时 return（滑动中点击无效） | override.nut:6017-6097、4587-4593 |
| 滑动区限制 | 起点或当前点 `x > 432` 直接放弃（右侧滑块区） | override.nut:6104 |
| 拖动防点击 | `dragdiff=5`：按键/触摸移动 >5px 即进入 drag，`onMouseUp` 走 `onMotionDrag` 而**不**执行按钮 `exp` | motionpanel.nut:1111、1181-1204 |
| 一帧一个方向键 | `getPadKey` 按固定优先级返回第一个命中的键：`1,2,1024,2048,4,8,512,256,65536,131072,64,128,32,16`（左右优先于上下） | util.nut:448-475 |
| 键与 flick 互斥 | `if (!key) { …flick… }` | override.nut:3411 |
| 拖动节流 | `scroll` 变量每帧只 +1/14，走完一格约 14 帧，期间不接受新的一格 | override.nut:6192-6206 |
| 播放中禁点 | `isMusicOpen` 不通过则 return（13 帧 sync 已先执行，锁住的格子也会白等） | override.nut:4597-4600 |

---

## 5. 点击格子

### 5.1 ALBUM

1. 按钮 `exp` = `playCg(0..8)`（槽位号，不含页偏移）。依据：pm_extra_album.json `motioninfo` 的 8 个 button 项
2. `MyCgModeFunction.playCg(n)`：flick 检查 → 13 帧 `::sync()` → `m_focus=m_fcs=n` → `n = n + m_page*9` → `isCgOpen(n)` 否则 return。依据：override.nut:3550-3574
3. 记已读：`setArraySystemFlag("album", n, 1, 1)`；`m_update=true`；`setMotionFocus(null)`；`::CgModeFunction.playCg(n)`。依据：override.nut:3576-3579
4. 基类 `CgModeFunction.playCg` → `execCg(n, cgmodelist[n])` → 过滤出已读文件 → `callAppFunc("execCgView", vlist, n)`。依据：system.nut:1244-1250、1170-1242；override.nut:3476-3548
5. `Application.execCgView`：建 `MyCGViewPanel` + `::MyCGViewFunction(cgmode数据, n, _info, this)`，打开 `motion/pm_extra_cgview.psb`（chara=`cgview`，motion=`show`），设 `m_next_func="extra_album"`，返回 `m_extra_status.focus`。依据：override.nut:6692-6710
6. CG 查看器 = `this.MyCGViewFunction`（override.nut:3737），面板 = `this.MyCGViewPanel`（override.nut:3713）。操作：A=`next()`、B=`done()`、X=`zoomin()`、Y=`zoomout()`、R=`forword()`、L=`backword()`、START=`initialize()`。依据：pm_extra_cgview.json `motioninfo`
   - 缩放 0.1 步进，范围 0.1~5.0；平移每按键 10px，边界由 `checkPosition()` 夹住。依据：override.nut:3916-3942、3899-3914、3979-4021
   - **`createPicture` 是反编译损坏代码**（`return result;` 后接 `OP_POPTRAP` 伪码与 `this.printException($[stack offset 4]);`）→ 图片如何创建/加载：**不知道（脚本里没有）**。依据：override.nut:3781-3796
7. 回到列表：`done()` 里 `m_extra_status.focus = m_no`（全局 CG 号）→ `m_hide=true` → `setMotion("hide")`。依据：override.nut:3888-3897
8. `playCg` 返回后 `m_update=true`，`MainLoop` 用全局号反算：`m_page = focus/9; m_focus = m_fcs = focus%9; setupPanel(); setMotionFocus(m_focus)`。依据：override.nut:3444-3453

### 5.2 MUSIC

1. 按钮 `exp` = `playPlayMusic(0..4)`（注意 `bt_04` 的 `name` 在数据里被写成 `"bt"`，`layer` 仍是 `bt_04`）。依据：pm_extra_music.json `motioninfo`
2. `playPlayMusic(n)`：滑动中 return → `n = n + m_pos` → `isMusicOpen(n)` 否则 return → 13 帧 `::sync()` → `selectMusic(n)` → `m_no=n` → `playMusic()`。依据：override.nut:4585-4620
3. `playMusic()`：同一首且正在播 → 停；否则 `startMusic()`（基类，需要 `isMusicOpen(selMusic)`）。依据：override.nut:4622-4636；system.nut:1612-1618
4. `_startMusic`：按条目类型取 storage → `musicObj.play(name)` → `redraw()` → `m_loop_count = m_loop_list[currentMusic]`（表来自 `config/musicdata.psb`）。依据：override.nut:4764-4793
   - **`config/musicdata.psb` 在提取目录里不存在**（`Android/assets/config/` 只有 4 个 json）→ 每首曲子的循环帧数 `m_loop_list[]` 具体值 **不知道（脚本里没有 / 数据缺失）**。依据：override.nut:4328-4331
5. 播放图标：`setPlayingIcon()` 先清 `bt_01..bt_06::playing=0`，再给 `m_no-m_pos` 行置 1。依据：override.nut:4638-4672
6. 循环模式键 **2048** → `changeMusicRepeat()`：`musicRepeat = (musicRepeat+1) % 4`（基类是 `%3`，被此 override 覆盖），写 `repeat` 变量。依据：override.nut:4467-4474、4678-4685；system.nut:1455-1460

---

## 6. 关闭

| 项 | ALBUM | MUSIC |
|---|---|---|
| 取消键绑定 | `{bind:"B", motion:"hide", result:"cancel"}` | `{bind:"B", exp:"shutDown()"}` |
| 依据 | pm_extra_album.json `motioninfo` | pm_extra_music.json `motioninfo` |
| 实际动作 | 引擎 `playWait("hide",8)` → `setMotion` → `onProcess("cancel")` | `MyMusicModeFunction.shutDown()`：`stopMusic()` → `while(isMusicPlaying()) ::sync()` → `onProcess("cancel")` → `setMotion("hide")` |
| 依据 | motionpanel.nut:4437-4450、5553-5564 | override.nut:4865-4878 |
| 关闭动画 | `hide` label 31 帧 | 同 |
| 返回值 | `"cancel"`，但 `title_extra_album` 无视返回值统一 `return "extra"` | 同左，`title_extra_music` 也统一 `return "extra"` |
| 依据 | override.nut:6688-6689 | override.nut:6721-6722 |

- 注：MUSIC 的 `while(this.isMusicPlaying()) ::sync();` 实际不会循环——`stopMusic()` 已把 `currentMusic = null`，而 `isMusicPlaying()` 的判据正是 `currentMusic != null`。依据：override.nut:4866-4872、system.nut:1555-1565、1620-1625

### 6.1 选中是否保持

| 状态 | 行为 | 依据 |
|---|---|---|
| ALBUM 焦点/页码读取 | 构造时从 `m_extra_status.focus/page` 读（`m_fcs`/`m_page`），`m_focus=m_fcs` | override.nut:3141-3154 |
| ALBUM 焦点/页码回写 | 析构时写回 `m_extra_status.focus/page` | override.nut:3183-3194 |
| 但进入前会被清 | `goExtra("extra_album")` 把 `page=-1`；`MyCgModeFunction` 把 `m_page<0` 夹成 0 | override.nut:3058、3165-3168 |
| 焦点也会被清 | `title_extra` 每次进菜单 `m_extra_status.focus=0; pos=0` | override.nut:6645-6646 |
| 结论（ALBUM） | **面板关闭后不保持**：重进 EXTRA→ALBUM 时 page=0、focus=0。仅在同一次面板存活期内（看完 CG 返回）焦点靠 `m_extra_status.focus + m_update` 恢复 | override.nut:6645-6646、3058、3888-3897、3444-3453 |
| MUSIC 位置读取 | 构造里**不读** `m_extra_status`（只有 `m_pos=0`） | override.nut:4284-4307 |
| MUSIC 位置回写 | 析构里**不写** `m_extra_status.pos` | override.nut:4309-4319 |
| 结论（MUSIC） | **完全不保持**：重进必回到第 1 行、无上次播放记忆（`m_no/m_pos` 都是实例内变量） | 同上 |
| 菜单行高亮 | `m_extra_status.mode` 跨开关保持（`title_extra` 只重置 focus/pos，不清 mode；mode<0 才归 0） | override.nut:6644-6654、3083 |

---

## 7. MUSIC 曲名的层与位置（确切字段）

### 7.1 是"帧图像"，不是文字

- 曲名所在层：`bt_panel` 这个 parts 的 `on_parts` label → 唯一子节点 `base`（type 0 图片，**54 帧**）。
  - 帧 0 = 空；帧 1..52 = 52 首曲名的**预渲染图**（`tex#001` 里的 icon `0027`…`0078`）；帧 53 = 结束。
  - 依据：pm_extra_music.json `object.bt_panel.motion.on_parts.layer[0].frameList`、`object.bt_panel.motion.on_parts.base`
- 帧号就是参数 `no`：`bt_panel/on_parts.parameter[0]` = `{discretization:1, division:52, id:"no", rangeBegin:0, rangeEnd:52}`；脚本写 `no = 曲目下标 + 1`（帧 0 = 未开放/空白）。依据：pm_extra_music.json；override.nut:4359
- 所以"曲名文字"**不受任何文本/字体系统控制**；`_startMusic` 里的 `this.redraw()` 只是 `MotionPanel.redraw()`（重绘），不改文字。依据：override.nut:4786、motionpanel.nut:5928-5931

### 7.2 层引用链（从按钮到曲名图）

```
music/<label>/list_lay/bt_lay/clip/scroll/bt_0N
  └─ parts bt_panel / label "bt"
       ├─ node "disable" → parts bt_panel / label "select"   （select 变量：帧 0..4 → off/on/over/out/press）
       │                    └─ node "bt" → parts bt_panel / label "off|on|over|out|press"
       │                         └─ node "name"  ← 曲名就在这里
       │                              └─ parts bt_panel / label "on_parts" → node "base"（54 帧曲名图）
       └─ node "area"（type 1，命中区）
```
依据：pm_extra_music.json `object.bt_panel.motion.bt|select|off|on|over|out|press|on_parts`

### 7.3 位置：确切字段与换算

**曲名节点自己的偏移**（五个状态 label 里完全一致）：

| label | `name` 节点 coord | 依据 |
|---|---|---|
| `off` | `[-280.0, 0.0, 0]` | pm_extra_music.json `bt_panel.off.layer[1]` |
| `on` | `[-280, 0, 0]` | `bt_panel.on.layer[1]` |
| `over` | `[-280, 0, 0]` | `bt_panel.over.layer[2]` |
| `out` | `[-280, 0, 0]` | `bt_panel.out.layer[2]` |
| `press` | `[-280, 0, 0]` | `bt_panel.press.layer[2]` |

**父链坐标（工程坐标，逐级相对；不同 label 的值不同，必须逐 label 取）**：

| 层 | 值 | 依据 |
|---|---|---|
| `list_lay` | `[108, -16, 0]`（`show` 为 `[880, -16, 0]`） | `music.<label>.list_lay` |
| `bt_lay` | `[-12, 0, 0]`（`show` 为 `[-16, 0, 0]`） | `music.<label>.bt_lay` |
| `clip`（type 7 裁剪层） | `[0, 20, 0]` —— **只在 `up`/`down`/`up_scroll`/`down_scroll` 里存在** | `music.down\|up\|*_scroll` |
| `scroll` | 无 coord（=0），动画改的是它：`up` +80、`down` −80（20 帧）；`up_scroll` +80、`down_scroll` −80（30 帧） | `music.*.scroll.frameList` |
| `bt_0N`（N=1..5，间距固定 80） | `normal/hide/show`: `-140, -60, 20, 100, 180`<br>`down/down_scroll`: `-60, 20, 100, 180, 260`，另有 `bt_06=-140`<br>`up/up_scroll`: `-220, -140, -60, 20, 100`，另有 `bt_06=180` | `music.<label>.bt_0N` |
| `name` | `[-280, 0, 0]`（所有状态 label 一致） | 见上表 |

**换算公式**（第 N 行，N=1..5，只累加该 label 实际存在的层）：

```
x     = list_lay.x + bt_lay.x + scroll/clip.x(0) + bt_0N.x(0) + name.x(-280)
      = 108 + (-12) - 280 = -184            （show 为 880 + (-16) - 280 = 584）
y(N)  = list_lay.y + bt_lay.y + (clip.y) + (scroll.y) + bt_0N.y(N) + name.y(0)
```
代入各 label：

| label | y(1) | y(2) | y(3) | y(4) | y(5) | 备注 |
|---|---|---|---|---|---|---|
| `normal`.`hide`.`show` | −156 | −76 | 4 | 84 | 164 | 无 clip/scroll，静止态 |
| `down`/`down_scroll` 起点(t=0) | −56 | 24 | 104 | 184 | 264 | clip.y=20、scroll.y=0 |
| `down`/`down_scroll` 终点(t=20/30) | −136 | −56 | 24 | 104 | 184 | scroll.y=−80 |
| `up`/`up_scroll` 起点 | −216 | −136 | −56 | 24 | 104 | clip.y=20、scroll.y=0 |
| `up`/`up_scroll` 终点 | −136 | −56 | 24 | 104 | 184 | scroll.y=+80 |

- 行距恒为 **80px**；`bt_06`（翻页临时槽）在 `down` 族为 −140、在 `up` 族为 180，终点分别为 −220 / 260（移出可见区）。
- **数据内部差分**：`normal/hide/show` 算出的静止 y 比滚动族终点整体高 20px（差值恰等于 `clip` 的 y=20）。两者哪个是最终屏幕位置，取决于引擎在 label 切换时是否保留 clip 层的偏移——**不知道（脚本/JSON 里没有）**。依据：pm_extra_music.json 各 label 的 `clip.coord` 与 `scroll.frameList`


- 开场动画差异：`show` label 里 `list_lay = [880,-16]`、`bt_lay = [-16,0]` → 曲名起点 x = 880−16−280 = **584**，滑入后才是 −184。依据：pm_extra_music.json `music.show.list_lay|bt_lay`
- 曲名图自身尺寸/锚点（每帧不同，必须逐帧取）：

| 图 icon | width×height | originX | originY | 依据 |
|---|---|---|---|---|
| `0027` | 219×42 | −2 | 21 | `source.tex#001.icon.0027` |
| `0028` | 236×42 | −2 | 21 | 同上 |
| `0079` | 341×43 | −2 | 22 | 同上 |

  → 图幅与 `originY≈height/2`、`originX=−2` 说明锚点在"左中"、向左外扩 2px；**引擎如何把 `originX/originY` 与 `coord` 合成最终像素位置：不知道（JSON/脚本里没有该规则）**。
- 工程坐标到屏幕像素的映射（原点/缩放）：**不知道（脚本里没有）**；可确定的只有 `screenSize = {width:960, height:544, originX:0, originY:0}` 与 `spec:"win"`（pm_extra_music.json 顶层字段）。

### 7.4 容易搞错的三点（澄清）

1. `bt_panel` 里 `name` 不是文本节点，而是 **parts 引用**（`type:3`，`src:"bt_panel"`, `icon:"on_parts"`）。依据：`bt_panel.off.layer[1]` 的 `frameList[0].content`
2. `bt_panel` 的 `bt` label 里还有一个 `disable` 节点（参数 `disable` 0..1），MUSIC 脚本**从不设置**它。依据：`bt_panel.bt.parameter[0]`；override.nut:4338-4422（无 `disable` 写入）
3. `on_parts` 有个同名备份 `on_partsのオリジナル`（`no` 范围 0..53），当前引用链用的是 `on_parts`（0..52）。依据：pm_extra_music.json

---

## 8. 明确"不知道"的部分

| 项 | 原因 |
|---|---|
| `MyCGViewFunction.createPicture` 的图片创建逻辑 | 反编译损坏（override.nut:3781-3796） |
| 每首 BGM 的循环长度 `m_loop_list[]` | `config/musicdata.psb` 不在提取目录（override.nut:4328） |
| 工程坐标 → 屏幕像素的映射、`originX/originY` 的合成规则 | 脚本/JSON 未表达（第 7.3 节） |
| 键盘/手柄位值 16/32/64/128/256/512/2048 对应哪个物理键 | 脚本只有原始位值；`getPadKey` 只给优先级（util.nut:448-463）。唯一数据侧线索：`cancel` 的 `bind:"B"` |
| EXTRA 菜单里 PANEL 层与 BG 层的按钮是否重叠绘制 | 两层都从 `pm_extra_panel.psb` 加载（override.nut:6657、2988），PANEL 按钮在 `panel_lay[-352,-108]`+`[-6,-72]`、BG 的 `item_01` 在 `bt_01_lay[-360,-210]`+`[-64,36]`，两者 x 相差约 66px；哪一层可见由渲染决定，脚本未说明 |
| 战斗/主线里的 `cgmode`（`this.CgModeFunction` 原始路径）与本 EXTRA 路径的差异 | 额外证据：主线用 `motion/cgmode.psb` chara=`cgmode`（override.nut:6790-6814），与 EXTRA 的 `pm_extra_album` 完全不同资产 |

---

## 附录 A：变量 / 参数速查（均由数据包声明）

| 包 / label | 参数 | 类型 | 依据 |
|---|---|---|---|
| `pm_extra_album` `thumbnail/on_parts` | `no` 0..89（division 89，离散） | 缩略图帧号 | pm_extra_album.json |
| `pm_extra_album` `thumbnail/new` | `new` 0..1 | NEW 角标 | 同上 |
| `pm_extra_album` `thumbnail/bt` | `select` 0..4 | 行状态（off/on/over/out/press） | 同上 |
| `pm_extra_album` `thumbnail/disable` | `disable` 0..1 | 锁定 | 同上 |
| `pm_extra_album` `counter/digit` | `count` 0..9 | 页码数字帧 | 同上 |
| `pm_extra_music` `bt_panel/on_parts` | `no` 0..52 | 曲名帧号 | pm_extra_music.json |
| `pm_extra_music` `bt_panel/bt` | `disable` 0..1 | （脚本未用） | 同上 |
| `pm_extra_music` `bt_panel/playing` | `playing` 0..1 | 播放中图标 | 同上 |
| `pm_extra_music` `bt_panel/select` | `select` 0..4 | 行状态 | 同上 |
| `pm_extra_music` `music/up_scroll\|down_scroll` | `scroll` 0..1（连续，division 30） | 拖动滚动进度 | 同上 |
| `pm_extra_music` `base_slider/slider` | `slider` 0..1（连续） | 滚动条位置 | 同上 |
| `pm_extra_music` `repeat/repeat` | `repeat` 0..3 | 循环模式图标 | 同上 |
| `pm_extra_panel` `BG/comment` | `comment` 0..3 | 当前行说明文字 | pm_extra_panel.json |
| `pm_extra_panel` `bt_album\|bt_music\|bt_movie\|bt_diary` `select` | `select` 0..4 | 左四行状态 | 同上 |

## 附录 B：关键行号索引

| 主题 | 位置 |
|---|---|
| EXTRA 菜单打开 / 背景层 / 取消 / 左四行 / goExtra | override.nut:6656-6677、2974-2998、3092-3119、3000-3046、3048-3090 |
| ALBUM 构造·析构·Init·Init2 | override.nut:3136-3213 |
| ALBUM 格子绑定 / 翻页预填 / MainLoop | override.nut:3245-3454 |
| ALBUM playCg / counter / isCgOpen / DLC | override.nut:3550-3641 |
| CG 查看器（含损坏的 createPicture） | override.nut:3713-3796、3899-4021、4048-4131、4249-4278 |
| MUSIC 构造 / Init / 格子绑定 / 滚动预填 | override.nut:4301-4422 |
| MUSIC MainLoop / pageUpDown / playPlayMusic / 图标 | override.nut:4424-4672 |
| MUSIC 循环模式 / _startMusic / shutDown | override.nut:4678-4793、4865-4878 |
| SwipeControl / FlickControl | override.nut:6017-6350 |
| 入口 4 个 title_* / execCgView | override.nut:6641-6723 |
| dlc / 位图标志 / giveWait / check_dlc | override.nut:14-23、7223-7263 |
| 面板 open 循环 / onProcess / hide / setMotion / 焦点 | motionpanel.nut:5553-5645、5667-5685、4866、4991、5022-5028 |
| 引擎 select 状态机 | motionpanel.nut:849-910、1206-1217 |
| 基类 CgModeFunction / MusicModeFunction | system.nut:999-1276、1342-1659 |
| 字符串派发 / 按键优先级 | application.nut:578-590、601-639；util.nut:448-475 |
