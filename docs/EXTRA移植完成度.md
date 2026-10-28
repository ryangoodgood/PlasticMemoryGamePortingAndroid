# EXTRA 移植完成度清单（按脚本规格逐项对照）

> 目的：把"EXTRA UI 移植完成"拆成**可判定**的条目，每条都指向脚本依据与可复跑证据。
> 判定口径：**行为/位置/取值必须能回到 `override.nut` 行号或 psb/json 字段**；拿不到就标"不知道"，不算完成。
> 最近更新：2026-10-22（第 5 轮）

## 一、面板：ALBUM（`pm_extra_album` / `album`）

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| A1 | 9 格缩略图由 `bt_00..08` 的 `no`(=CG下标+1) 决定 | L3260-3286 | ✅ | `work/_shots_extra/album.png` |
| A2 | 未读才显示 NEW（`::new`） | L3277-3284 | ✅ | 同上（红 NEW 在格左上） |
| A3 | 页码四位由 `cur_x0/cur_0x/max_x0/max_0x::count` | L3597-3606 | ✅ | 同上（01/10） |
| A4 | 超出条目数的格子隐藏（`setDisable`=1） | L3262/L3268 | ✅ | 89 条 / 10 页，末页余格不显示 |
| A5 | 翻页：另一组 `bt_09..17` 预填 + `left`/`right` | L3295-3362 | ✅ | `work/_ux/t9/t017.png`（两组 9 格同帧） |
| A6 | 左右键 512/256 与横向 flick(120px) | L3375-3404 / L3413-3440 | ✅ | `tools/accept_start.py` 翻页项 |
| A7 | 点格子 → CG 查看器（13 帧防误触） | L3562 / L3545-3570 | ✅ | 验收「ALBUM 格 1 → 打开 CG」 |

## 二、面板：MUSIC（`pm_extra_music` / `music`）

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| M1 | 5 行曲名来自 `bt_01..05::no`（帧号） | L4349-4362 | ✅ | `work/_shots_extra/music.png` |
| M2 | 正在播放行 `::playing`=1（‖ 图标 + `♪NOW PLAYING`，同一个参数连带） | L4638-4672 | ✅ | `work/_ex8_shots/music1/m2_row3.png` |
| M3 | 选中行 = **格内焦点** `select`（≠在播行）；打开面板即焦点在第 1 行 | motionpanel L849-910 / L4365 | ✅ | `work/_ex8_shots/music2/m0_before.png`、`music1/m2_row3.png` |
| M4 | `♪NOW PLAYING`（`bt_panel/nowplaying`，**`lastTime=81`**，121 是 MEMORY 的 NEW） | 数据 | ✅ | 同 M2 截图 |
| M5 | 拖动只走 `*_scroll`、键盘只走 `up/down`；`dy=-240 → rows=4` | L4370-4421 | ✅ | `work/_ex8_shots/music3/m3_swiped.png` |
| M6 | 滑块位置由连续参数 `slider`(=pos/max) | L4366-4367 | ✅ | 截图中滑块随滚动移动 |
| M7 | 点行 → 播 BGM | L4602 / L4638 | ✅ | **全量包验收 21/21**：`bgm start pcm=15708160 sr=48000 ch=2` |
| M8 | 4 态循环：off/all/single/random；PC Y(2048) 循环，手机三图标直选 + 点当前图标回 0 | L4424-4474 / L4678-4725 | ⚠️ EX60 构建通过，未实机 | `docs/EXTRA音乐播放模式.md` |
| M9 | 播完切曲用 `musicdata` 的 52 个帧数（不是 AudioTrack 回调）；模式 2 同曲、1 下一首、3 随机、0 停 | L4531-4550 / L4727-4762 | ⚠️ EX60 构建通过，未实机 | 同上；`assets/config/musicdata.json` |

## 三、面板：MOVIE（`pm_extra_movie` / `movie`）

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| V1 | 8 格缩略图（`no`=下标+1） | L5160-5187 | ✅ | `work/_shots_extra/movie.png` |
| V2 | 第 9 格整格不可见（`disable`=1 ⇒ 数据里 opa=0） | L5166/L5172 | ✅ | 同上（右下为空） |
| V3 | 未读 NEW | L5178-5185 | ✅ | 同上 |
| V4 | 聚焦框 `waku_b`（`select`=2 ⇒ `thumbnail/over`） | 数据 + motionpanel | ✅ | 同上（第 1 格蓝框） |
| V5 | 点格 → 播影片（13 帧防误触 + 等 `hide2` 播完） | L5219-5222 / L5061-5067 | ✅ | 全量包实测：`extra cell tab=2 i=0 idx=0 name=op` → `boot movie: op` |
| V6 | cancel 收起（播片中不可用） | L5242-5251 | ✅ | 验收返回栈项 |

## 四、面板：MEMORY / DIARY（`pm_extra_memory` / `memory`、`pm_extra_diary` / `diary`）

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

## 五、EXTRA 菜单与全局

| # | 条目 | 脚本依据 | 状态 | 证据 |
|---|---|---|---|---|
| G1 | 进 EXTRA 不选中任何一行 | L6645-6646 | ✅ | `work/_ux/hub2.png` |
| G2 | 点一行即选中并展开该页 | L6645 起 | ✅ | 验收标签项 |
| G3 | 收起后选中保持（由 `m_extra_status.mode` 决定） | L3058 / L6645 | ⚠️ | 与规格 §6 记录有出入，见 §七 |
| G4 | 面板 `show`/`hide` 过渡（31 帧，无跳帧） | motionpanel L4991 | ✅ | 逐帧录屏 `work/_ux/ent6` |
| G5 | 顶部工具条只属于 ADV，不在 EXTRA/标题出现 | 原版无此 UI | ✅ | `work/_shots_extra/diary_page4.png`（无 bar） |
| G6 | 新存档四页全空 = 原版行为（初值出自 `config/backup.psb` 的 `titledata0`，全零） | system.nut L217/224、1055-1066 | ✅ | `work/_ex8_shots/fresh5/sheet.png` |

| G7 | 标题界面"白送"两条已读：`playTitleBgm()`→`setFileReaded(pm_bgm048)`、`titleMovie()`→`pm_bgm046` | application.nut:592-599、override.nut:7285-7292 | ✅ | 代码两处补 `Flow.readed.add` |
| G8 | 拖动滚动节流：`m_swipe_val += 1/14` 每帧 ⇒ 一行 ≈14 帧 ≈233 ms | L6190-6206 | ✅ | `lastDragScrollMs` 门槛 + 日志 `拖动节流 Nms < 233ms` |
| G9 | 按下闪烁：格子/行的 `press` 保持数据里的 **13 帧**，其中「白色副本」（`{color:-1, mask:512}`、不写 `bm`）按**加法**画 | motionpanel L1206-1217 + 数据 `thumbnail/press`·`bt_panel/press`·`bt_memory/press` | ✅ | 四类逐帧均值 4亮/4暗/4亮/1暗、相位串 `1111000011110`、加法相位 +3.0~+8.0（`work/_r26_press_bgm.md`） |
| G10 | 退出 CG = 进入的反向**两拍**：贴图 `fade_out` 32 帧到全黑（黑 = `cgview/show` 终态 255）→ `cgview/hide` 31 帧把黑撤掉露出面板；面板不重播 show、页码/焦点/选中不变 | override.nut:3888-3897 / 3854-3871 + `pm_extra_cgview` 的 `show`·`hide` | ✅ | 录屏：132.2 → 单调降 32 帧 → 全黑（0.013/255）→ 单调升 31 帧 → 186.5；63 帧/1124 ms（`work/_r26_cgclose.md`） |
| G11 | 看过之后 **NEW 角标消失**：`setArraySystemFlag(name, index, 1, 1)`（32 条压一个 int，位序从低到高） | override.nut:7255-7263 + 三处调用 `:3576`(ALBUM 开 CG) `:5263`(MOVIE 起播) `:5950`(DIARY 开正文) | ✅ | 点第 1 格看 CG → 该格 NEW 红像素 91→0，其余格 91/91 不变（`work/_r27_new_badge.md`、`_r26ev/_r27/`） |

## 六、可复跑命令

```powershell
python tools/accept_start.py     # 21 项行为（瘦包固定 1 项 FAIL: BGM 无音频）
python tools/verify_start.py     # 1:1 逐像素（标题卡/菜单）
python tools/shot_extra.py       # 四页截图 + 2x2 对照图
```

## 七、已知差异 / 不知道（不算完成，但不阻塞）

1. **收起后"红色选中是否保持"**：规格 §6 说脚本把 `page=-1`、每次进菜单 `focus` 清零；但用户实机观察"取消后红色选中不变"。
   两者可以同时成立（**菜单行高亮**由 `m_extra_status.mode` 保持，**面板内焦点/页码**被清零）。我们按用户观察实现菜单行保持，面板状态重置 —— 与脚本不冲突，待逐帧再核。
2. **MEMORY 逐行限速**（`m_swipe_val += 1/14`，≈14 帧/行，L6190-6206）未做：终态一致、过程瞬时。
3. **标题界面"白送"的两条已读**：`playTitleBgm()` 标 `pm_bgm048`（musicmode 第 44）、`titleMovie()` 标 `pm_bgm046`（第 48，
   application.nut:592-599 / override.nut:7285-7292）。我们**没写**这两句 ⇒ 全新存档比原版少这两条。
4. **BGM 循环长度**：`config/musicdata.psb` 不在提取目录。
5. **键位数值 ↔ 物理键**：脚本只有位值，无名字（`cancel` 例外：`bind:"B"`）。
6. **反编译坑（MEMORY 拖动）**：`L6112 _pos_adjust = _pos;` 把 L6116-6123 变成死代码；
   现按 `m_scale/4` 因子的结构用原始位移判 —— 本轮唯一"按意图而非字面"的地方，已在 `work/_ex8_notes.md` §2.1 单列。
